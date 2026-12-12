package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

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
 * そこで B のデッキは、A と同じカードに「・改」を付けた別の名前で組む。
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
    }

    private inner class LogWatch(private val w: Watch) : GameStateListener {
        override fun logged(line: String) = shared(w, "log: $line", line)

        override fun signalled(signal: BoardSignal) = shared(w, "signal ${signal.kind}: ${signal.text}", signal.text)
    }

    /** 両方が読む文（ログ・合図）を確かめる。 */
    private fun shared(w: Watch, what: String, text: String) {
        recheck(w)
        val names = leaked(text, forbiddenNames(w.state, null)).filter { it !in w.publicBefore }
        if (names.isNotEmpty()) w.pending += "${w.where} $what" to names
        w.publicBefore = publicNames(w.state)
    }

    /** 書いたあとで公開された名前は許し、まだ見えない名前があれば漏れとして残す。 */
    private fun recheck(w: Watch) {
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
            w.publicBefore = publicNames(state)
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
            w.publicBefore = publicNames(w.state)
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
        w.publicBefore = publicNames(state)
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
                listOfNotNull(
                    engine.activationRefusal(c, me)?.text,
                    engine.whyCannotNormalSummon(c, me)?.text,
                    engine.whyCannotNormalSummon(c, me, asSet = true)?.text,
                    engine.whyCannotSetSpellTrap(c, me)?.text,
                    engine.whyCannotChangePosition(c, me)?.text,
                    engine.whyCannotFlipSummon(c, me)?.text,
                    engine.whyCannotAttack(c)?.text,
                    engine.whyCannotStartAttack(c)?.text,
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

    /** B のデッキを、A と同じカードに「・改」を付けた別名のカードで組んだライブラリ。トークンは共通。 */
    private fun twoSided(library: Library, deck: Deck): Triple<Library, Deck, Deck> {
        val renamed = HashMap<String, CardDef>()
        deck.cardIds.distinct().forEach { id ->
            val def = library.card(id) ?: return@forEach
            renamed[id] = def.copy(id = newId(), name = def.name + "・改")
        }
        val deckB = deck.copy(id = newId(), name = deck.name + "（B）", cardIds = deck.cardIds.map { renamed[it]?.id ?: it })
        return Triple(library.copy(cards = library.cards + renamed.values, decks = library.decks + deckB), deck, deckB)
    }

    private fun play(seed: Long, library: Library, deck: Deck, maxTurns: Int, aiIndex: Int? = null): List<String> {
        val (lib, deckA, deckB) = twoSided(library, deck)
        val rng = Random(seed)
        val state = GameSetup.build(lib, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
        val cfg = FuzzConfig(maxTurns = maxTurns, aiIndex = aiIndex)
        val fuzz = FuzzInteraction(rng, state, cfg)
        val answers: Interaction = aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) } ?: fuzz
        val w = Watch(state)
        state.listener = LogWatch(w)
        val engine = GameEngine(state, PromptWatch(w, answers), kotlin.random.Random(seed * 31 + 7))
        val ai = aiIndex?.let { AiController(engine, it) }

        runBlocking {
            var actions = 0
            while (!state.finished && state.turn <= maxTurns && actions < maxTurns * 40) {
                val me = state.turnPlayer
                if (ai != null && me.index == aiIndex) {
                    w.where = "T${state.turn} AI"
                    val turn = state.turn
                    ai.playTurn()
                    checkAtRest(w, engine)
                    if (!state.finished && state.turn == turn) break
                    continue
                }
                val moves = mutableListOf<Pair<String, suspend () -> Unit>>()
                engine.activatableCards(me).forEach { c -> moves += "activate ${c.card.name}" to { engine.activateCard(c, me) } }
                me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                    if (engine.canNormalSummon(c, me, false)) moves += "summon ${c.card.name}" to { engine.normalSummon(c, me, false) }
                    if (engine.canNormalSummon(c, me, true)) moves += "set ${c.card.name}" to { engine.normalSummon(c, me, true) }
                }
                me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c ->
                    moves += "setST ${c.card.name}" to { engine.setSpellTrap(c, me) }
                }
                me.monsters.filter { engine.canChangePosition(it, me) }.forEach { c ->
                    moves += "position ${c.card.name}" to { engine.changePosition(c, me) }
                }
                me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                    engine.attackTargets().forEach { t -> moves += "attack ${a.card.name}" to { engine.declareAttack(a, t) } }
                    if (engine.canAttackDirectlyWith(a)) moves += "direct ${a.card.name}" to { engine.declareAttack(a, null) }
                }
                // 動きを多く見るため、フェイズを進める・ターンを終えるは控えめに混ぜる。
                repeat(2) { moves += "nextPhase" to { engine.advancePhase() } }
                moves += "endTurn" to { engine.endTurnImmediately() }
                val (label, run) = moves[rng.nextInt(moves.size)]
                w.where = "seed $seed T${state.turn} P${me.index} '$label'"
                fuzz.beginAttempt(label)
                run()
                fuzz.endAttempt()
                actions++
                checkAtRest(w, engine)
            }
        }
        recheck(w)
        state.listener = null
        return w.leaks
    }

    private fun assertNoLeaks(leaks: List<String>) {
        assertTrue("見えないカードの名前が届いた (${leaks.size}):\n" + leaks.distinct().take(40).joinToString("\n"), leaks.isEmpty())
    }

    @Test
    fun `random play with the starter deck delivers no hidden name to anyone`() {
        val library = DefaultData.seed()
        val leaks = listOf(3L, 17L, 41L).flatMap { play(it, library, library.decks.first(), maxTurns = 12) }
        assertNoLeaks(leaks)
    }

    @Test
    fun `random play with cost, reveal and response cards delivers no hidden name to anyone`() {
        val (library, deck) = StressLibrary.build()
        val leaks = listOf(5L, 8L, 11L, 23L).flatMap { play(it, library, deck, maxTurns = 10) }
        assertNoLeaks(leaks)
    }

    @Test
    fun `the real AI against random play delivers no hidden name to anyone`() {
        val (library, deck) = StressLibrary.build()
        val leaks = listOf(7L, 19L).flatMap { play(it, library, deck, maxTurns = 10, aiIndex = 1) }
        assertNoLeaks(leaks)
    }
}
