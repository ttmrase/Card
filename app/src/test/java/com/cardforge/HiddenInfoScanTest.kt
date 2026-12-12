package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定14の総当たり：種を決めた自己対戦を打ち、プレイヤーに届く文のどれにも、その人が知ってはいけない
 * カードの名前が入っていないことを確かめる。
 *
 * 届く文として見るもの（どれも「その人が読んだ瞬間の盤面」で判定する）:
 * - ログの各行と、画面への合図（BoardSignal）の文：両方のプレイヤーが読む。
 * - 問い合わせの見出し：答える人が読む。きっかけのカード（subject）と、応答のきっかけ（trigger）のカードも、
 *   答える人が知ってよいものだけ。候補の「見えない」印（hiddenCandidates）が決まりと合っているか。
 * - お知らせ（notify）：宛先の人が読む。
 * - 状態の説明（statusOf / playerStatus）と、できない理由（whyCannot* / activationRefusal）：1手ごとに、
 *   見る人ごとに。
 *
 * 2人のデッキに同じ名前のカードが入っていると、相手の手札の名前は自分のカードの名前でもあるので見分けられない。
 * そこで文を見るときは、B のデッキは A と同じカードに「・改」を付けた別の名前で組む。
 * ログのカード（LogEntry.cards）はカードそのもので確かめるので、同じデッキどうし（CPU 戦のふつうの形）でも見る。
 * 名前の字面で公開を決めると、裏側の攻撃対象が攻撃したモンスターと同じ名前のときに、それを相手に見せてしまう。
 *
 * ログと合図の文は、エンジンの決まりどおり「動く直前か直後に、両方に見えていた」カードの名前なら書いてよい:
 * - 書いた時点で見えていなくても、すぐ次の出来事までに公開される場所へ動いたなら漏れではない
 *   （「Bの「X」は破壊された。」は破壊の直前に書き、X はそのまま墓地へ行く）。次に何かが届いた時点で確かめ直す。
 * - 動いた直後の合図（表のモンスターが手札に戻った「「X」（手札へ）」）は、ひとつ前に何かが届いた時点で
 *   両方に見えていたなら漏れではない（相手はそのカードを見ていた）。
 */
class HiddenInfoScanTest {

    // -----------------------------------------------------------------------
    // 決まりの写し（エンジンの関数を使わずに書いておく。表は VisibilityRuleTest が確かめる）
    // -----------------------------------------------------------------------

    private class Seat(val card: CardInstance, val owner: Int, val zone: ZoneType)

    private fun seats(state: GameState): List<Seat> = state.players.flatMap { p ->
        p.hand.map { Seat(it, p.index, ZoneType.HAND) } +
            p.deck.map { Seat(it, p.index, ZoneType.DECK) } +
            p.monsterZones.filterNotNull().map { Seat(it, p.index, ZoneType.MONSTER_ZONE) } +
            p.spellTrapZones.filterNotNull().map { Seat(it, p.index, ZoneType.SPELL_TRAP_ZONE) } +
            p.graveyard.map { Seat(it, p.index, ZoneType.GRAVEYARD) } +
            p.banished.map { Seat(it, p.index, ZoneType.BANISHED) }
    }

    private fun knows(state: GameState, seat: Seat, viewer: Int): Boolean {
        val c = seat.card
        if (c.card.isToken || seat.owner == viewer) return true
        if (state.activating.any { it === c } || state.revealing.any { it === c }) return true
        return when (seat.zone) {
            ZoneType.HAND, ZoneType.DECK -> c.isRevealed(state.turn)
            ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> !c.faceDown || c.isRevealed(state.turn)
            else -> true
        }
    }

    /** [viewer] が知ってはいけない名前。null なら両方のプレイヤー（どちらかが知ってはいけない名前）。 */
    private fun forbiddenNames(state: GameState, viewer: Int?): Set<String> {
        val all = seats(state)
        val viewers = if (viewer == null) listOf(0, 1) else listOf(viewer)
        val hidden = all.filter { s -> viewers.any { !knows(state, s, it) } }.map { it.card.card.name }.toSet()
        val known = all.filter { s -> viewers.all { knows(state, s, it) } }.map { it.card.card.name }.toSet()
        return hidden - known
    }

    private fun leaked(text: String, names: Set<String>): List<String> = names.filter { text.contains("「$it」") }

    /** 両方のプレイヤーが知ってよい名前。 */
    private fun publicNames(state: GameState): Set<String> =
        seats(state).filter { s -> knows(state, s, 0) && knows(state, s, 1) }.map { it.card.card.name }.toSet()

    // -----------------------------------------------------------------------
    // 見張り
    // -----------------------------------------------------------------------

    private class Watch(val state: GameState) {
        val leaks = mutableListOf<String>()
        var where = ""

        /** 書いた時点では見えていなかった名前を含む文。次に何かが届いたときに確かめ直す。 */
        val pending = mutableListOf<Pair<String, List<String>>>()

        /** ひとつ前に何かが届いた時点で、両方に見えていた名前。 */
        var publicBefore: Set<String> = emptySet()

        /** ひとつ前に何かが届いた時点で、見る人ごとに知ってよかったカード（identityHashCode と見る人）。 */
        var knownBefore: Set<Pair<Int, Int>> = emptySet()

        /** 書いた時点では知ってはいけないのに、ログで見せてよいとしたカード。次に何かが届いたときに確かめ直す。 */
        val pendingRefs = mutableListOf<Triple<String, CardInstance, Int>>()
    }

    /** いま見る人ごとに知ってよいカード。 */
    private fun knownCards(state: GameState): Set<Pair<Int, Int>> =
        seats(state).flatMap { s -> (0..1).filter { knows(state, s, it) }.map { System.identityHashCode(s.card) to it } }.toSet()

    /** 何かが届いた時点の「見えていたもの」を覚える（次に届いたものの「直前」になる）。 */
    private fun remember(w: Watch) {
        w.publicBefore = publicNames(w.state)
        w.knownBefore = knownCards(w.state)
    }

    private inner class LogWatch(private val w: Watch) : GameStateListener {
        override fun logged(entry: LogEntry) {
            val before = w.knownBefore
            shared(w, "log: ${entry.text}", entry.text)
            // 構造化したログの「見せてよい」印も、同じ決まりに合っているか。カードそのもので確かめる（名前の字面は見ない）。
            // 決まりより多く見せてよいのは、文の決まりと同じく「動く直前か直後に、その人に見えていた」カードだけ:
            // ひとつ前に何かが届いた時点で見えていたか、次に何かが届くまでに見えるようになるか。
            val seatOf = seats(w.state).associateBy { System.identityHashCode(it.card) }
            for (ref in entry.cards) {
                val seat = seatOf[System.identityHashCode(ref.card)] ?: continue
                for (viewer in 0..1) {
                    val rule = knows(w.state, seat, viewer)
                    val shown = ref.shownTo(viewer)
                    when {
                        shown == rule -> Unit
                        shown && (System.identityHashCode(ref.card) to viewer) in before -> Unit
                        shown -> w.pendingRefs += Triple("${w.where} log ref ${ref.card.card.name} for P$viewer ('${entry.text}')", ref.card, viewer)
                        else -> w.leaks += "${w.where} log ref ${ref.card.card.name} for P$viewer: hidden but the rule says known ('${entry.text}')"
                    }
                }
            }
        }

        override fun signalled(signal: BoardSignal) = shared(w, "signal ${signal.kind}: ${signal.text}", signal.text)
    }

    /** 両方が読む文（ログ・合図）を確かめる。 */
    private fun shared(w: Watch, what: String, text: String) {
        recheck(w)
        val names = leaked(text, forbiddenNames(w.state, null)).filter { it !in w.publicBefore }
        if (names.isNotEmpty()) w.pending += "${w.where} $what" to names
        remember(w)
    }

    /** 書いたあとで公開された名前は許し、まだ見えない名前があれば漏れとして残す。 */
    private fun recheck(w: Watch) {
        if (w.pendingRefs.isNotEmpty()) {
            val known = knownCards(w.state)
            w.pendingRefs.forEach { (what, card, viewer) ->
                if ((System.identityHashCode(card) to viewer) !in known) w.leaks += "$what: shown but still hidden from them"
            }
            w.pendingRefs.clear()
        }
        if (w.pending.isEmpty()) return
        val forbidden = forbiddenNames(w.state, null)
        w.pending.forEach { (what, names) ->
            val still = names.filter { it in forbidden }
            if (still.isNotEmpty()) w.leaks += "$what $still"
        }
        w.pending.clear()
    }

    /** 問い合わせとお知らせを見張って、答えは [inner] に任せる。 */
    private inner class PromptWatch(private val w: Watch, private val inner: Interaction) : Interaction {

        private fun check(kind: String, playerIndex: Int, prompt: String, info: PromptInfo, candidates: List<CardInstance>) {
            recheck(w)
            val state = w.state
            remember(w)
            val names = forbiddenNames(state, playerIndex)
            leaked(prompt, names).takeIf { it.isNotEmpty() }?.let {
                w.leaks += "${w.where} $kind to P$playerIndex: '$prompt' $it"
            }
            val seatOf = seats(state).associateBy { System.identityHashCode(it.card) }
            fun knownBy(c: CardInstance) =
                seatOf[System.identityHashCode(c)]?.let { knows(state, it, playerIndex) } ?: true
            info.subject?.let { s ->
                if (!knownBy(s)) w.leaks += "${w.where} $kind to P$playerIndex: subject ${s.card.name} is hidden ('$prompt')"
            }
            info.trigger?.let { t ->
                // 発動は公開。召喚・攻撃のカードは見えるものだけ。
                listOfNotNull(t.card, t.target).forEach { c ->
                    if (!knownBy(c)) w.leaks += "${w.where} $kind to P$playerIndex: trigger card ${c.card.name} is hidden"
                }
            }
            candidates.forEach { c ->
                if (info.hides(c) == knownBy(c)) {
                    w.leaks += "${w.where} $kind to P$playerIndex: candidate ${c.card.name} hidden flag ${info.hides(c)} " +
                        "but the rule says known=${knownBy(c)} ('$prompt')"
                }
            }
        }

        override suspend fun chooseCards(
            playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
        ) = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

        override suspend fun chooseCards(
            playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
        ): List<CardInstance> {
            check("cards", playerIndex, prompt, info, candidates)
            return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        }

        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
            inner.chooseZone(playerIndex, prompt, freeZones)

        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())

        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            check("confirm", playerIndex, prompt, info, emptyList())
            return inner.confirm(playerIndex, prompt, info)
        }

        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
            chooseOption(playerIndex, prompt, options, PromptInfo())

        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            check("option", playerIndex, prompt, info, emptyList())
            return inner.chooseOption(playerIndex, prompt, options, info)
        }

        override suspend fun notify(playerIndex: Int, message: String) {
            recheck(w)
            remember(w)
            leaked(message, forbiddenNames(w.state, playerIndex)).takeIf { it.isNotEmpty() }?.let {
                w.leaks += "${w.where} notice to P$playerIndex: '$message' $it"
            }
            inner.notify(playerIndex, message)
        }

        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }

    /** 1手ごと：状態の説明と、できない理由を、見る人ごとに確かめる。 */
    private fun checkAtRest(w: Watch, engine: GameEngine) {
        recheck(w)
        val state = w.state
        remember(w)
        for (viewer in 0..1) {
            val names = forbiddenNames(state, viewer)
            val me = state.players[viewer]
            for (seat in seats(state).filter { it.zone != ZoneType.DECK }) {
                engine.statusOf(seat.card, me).forEach { line ->
                    leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let {
                        w.leaks += "${w.where} status of ${seat.card.card.name} for P$viewer: ${line.sentence} $it"
                    }
                }
            }
            state.players.forEach { p ->
                engine.playerStatus(p, me).forEach { line ->
                    leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let {
                        w.leaks += "${w.where} player status of P${p.index} for P$viewer: ${line.sentence} $it"
                    }
                }
            }
            // 理由は、自分のカードについて自分に見せる文。
            val own = me.hand + me.monsters + me.spellsAndTraps + me.graveyard + me.banished
            for (c in own) {
                // 名前が入りうる理由だけを見る（セットの理由や、ほかの理由を言い換えるだけのものは除く）。
                listOfNotNull(
                    engine.activationRefusal(c, me)?.text,
                    engine.whyCannotNormalSummon(c, me)?.text,
                    engine.whyCannotChangePosition(c, me)?.text,
                    engine.whyCannotAttackDirectly(c)?.text
                ).forEach { text ->
                    leaked(text, names).takeIf { it.isNotEmpty() }?.let {
                        w.leaks += "${w.where} reason for ${c.card.name} to P$viewer: $text $it"
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // デュエル
    // -----------------------------------------------------------------------

    private fun play(seed: Long, library: Library, deck: Deck, maxTurns: Int, aiIndex: Int? = null, mirror: Boolean = false): List<String> {
        var rests = 0
        var watch: Watch? = null
        playSeededDuel(
            seed, library, deck, maxTurns, aiIndex, mirror = mirror,
            wrap = { state, answers ->
                val w = watch ?: Watch(state).also { watch = it }
                PromptWatch(w, answers)
            },
            listener = { state -> LogWatch(watch ?: Watch(state).also { watch = it }) },
            atRest = { _, engine, where ->
                val w = watch!!
                // 状態の説明と理由は重いので、1手おきに見る（ログ・合図・問い合わせ・お知らせは毎回）。
                if (rests++ % 2 == 0) checkAtRest(w, engine) else recheck(w)
                w.where = "after $where"
            }
        )
        val w = watch!!
        recheck(w)
        return w.leaks
    }

    private fun assertNoLeaks(leaks: List<String>) {
        assertTrue("見えないカードの名前が届いた (${leaks.size}):\n" + leaks.distinct().take(40).joinToString("\n"), leaks.isEmpty())
    }

    @Test
    fun `random play with the starter deck delivers no hidden name to anyone`() {
        val library = DefaultData.seed()
        val leaks = listOf(3L, 41L).flatMap { play(it, library, library.decks.first(), maxTurns = 12) }
        assertNoLeaks(leaks)
    }

    @Test
    fun `random play with cost, reveal and response cards delivers no hidden name to anyone`() {
        val (library, deck) = StressLibrary.build()
        val leaks = listOf(5L, 8L, 23L).flatMap { play(it, library, deck, maxTurns = 10) }
        assertNoLeaks(leaks)
    }

    @Test
    fun `the real AI against random play delivers no hidden name to anyone`() {
        val (library, deck) = StressLibrary.build()
        val leaks = listOf(7L, 19L).flatMap { play(it, library, deck, maxTurns = 10, aiIndex = 1) }
        assertNoLeaks(leaks)
    }

    // 同じデッキどうし。文の名前は両方のカードの名前でもあるので見分けられないが、ログのカードはカードそのもので確かめる。
    // どの種も、裏側のモンスターへ同じ名前のモンスターが攻撃する場面を含む（レビュー b2 の r5-01。文の字面で
    // 公開を決めていたときは、その攻撃対象を攻撃した側に見せていた）。

    @Test
    fun `random play with mirror starter decks shows no face-down card in the structured log`() {
        val library = DefaultData.seed()
        val leaks = listOf(17L, 20L).flatMap { play(it, library, library.decks.first(), maxTurns = 14, mirror = true) }
        assertNoLeaks(leaks)
    }

    @Test
    fun `the real AI with mirror starter decks shows no face-down card in the structured log`() {
        val library = DefaultData.seed()
        val leaks = listOf(21L, 22L).flatMap { play(it, library, library.decks.first(), maxTurns = 14, aiIndex = 1, mirror = true) }
        assertNoLeaks(leaks)
    }

    /**
     * 手札で働く永続の効果（【場所】手札）の持ち主が、相手の手札にいる。相手が読む理由（攻撃・通常召喚・表示形式）は、
     * そのカードの名前を出さない（レビュー b2 の r5-02）。
     */
    private fun withHandLocks(): Pair<Library, Deck> {
        val (base, deck) = StressLibrary.build()
        fun lock(name: String, vararg actions: Action) = CardDef(
            id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(mode = ActivationMode.CONTINUOUS, locations = listOf(ActivationLocation.HAND), actions = actions.toList())
                )
            )
        )
        val locks = listOf(
            lock("封じの手", RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.DIRECT_ATTACK)),
            lock("見えざる檻", RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.CHANGE_POSITION))
        )
        val withLocks = deck.copy(cardIds = deck.cardIds + locks.flatMap { listOf(it.id, it.id, it.id) })
        return base.copy(cards = base.cards + locks, decks = base.decks + withLocks) to withLocks
    }

    @Test
    fun `reasons do not name a continuous source in the other player's hand`() {
        val (library, deck) = withHandLocks()
        val leaks = listOf(1L, 2L).flatMap { play(it, library, deck, maxTurns = 8) }
        assertNoLeaks(leaks)
    }
}
