package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*

/**
 * HiddenInfoScanTest の見張り（決定14）を、[rgPlay] から使える形にしたもの。決まりの写しも、許す範囲も同じ
 * （カードを公開にした移動の直前・直後に書いた名前は漏れではない）。加えて、その1手の間に（動く前に）一度でも
 * 両方に見えていたカードの名前も許す（まとめて動かしてから出す合図。エンジンの「動く前に見えていたカードは名前を
 * 出してよい」）。2人のデッキのカード名が別になっていること（twoSided）が要る。
 */
internal class RgHiddenWatch(val state: GameState) {
    lateinit var engine: GameEngine
    val leaks = mutableListOf<String>()
    var where = ""
    private val pending = mutableListOf<Pair<String, List<String>>>()
    private var publicBefore: Set<String> = emptySet()
    private var knownBefore: Set<Pair<Int, Int>> = emptySet()
    private val pendingRefs = mutableListOf<Triple<String, CardInstance, Int>>()
    private var rests = 0

    private class Seat(val card: CardInstance, val owner: Int, val zone: ZoneType)

    private fun seats(): List<Seat> = state.players.flatMap { p ->
        p.hand.map { Seat(it, p.index, ZoneType.HAND) } +
            p.deck.map { Seat(it, p.index, ZoneType.DECK) } +
            p.monsterZones.filterNotNull().map { Seat(it, p.index, ZoneType.MONSTER_ZONE) } +
            p.spellTrapZones.filterNotNull().map { Seat(it, p.index, ZoneType.SPELL_TRAP_ZONE) } +
            p.graveyard.map { Seat(it, p.index, ZoneType.GRAVEYARD) } +
            p.banished.map { Seat(it, p.index, ZoneType.BANISHED) }
    }

    private fun knows(seat: Seat, viewer: Int): Boolean {
        val c = seat.card
        if (c.card.isToken || seat.owner == viewer) return true
        if (state.activating.any { it === c } || state.revealing.any { it === c }) return true
        return when (seat.zone) {
            ZoneType.HAND, ZoneType.DECK -> c.isRevealed(state.turn)
            ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> !c.faceDown || c.isRevealed(state.turn)
            else -> true
        }
    }

    private fun forbiddenNames(viewer: Int?): Set<String> {
        val all = seats()
        val viewers = if (viewer == null) listOf(0, 1) else listOf(viewer)
        val hidden = all.filter { s -> viewers.any { !knows(s, it) } }.map { it.card.card.name }.toSet()
        val known = all.filter { s -> viewers.all { knows(s, it) } }.map { it.card.card.name }.toSet()
        return hidden - known
    }

    private fun leaked(text: String, names: Set<String>): List<String> = names.filter { text.contains("「$it」") }
    private fun publicNames(): Set<String> = seats().filter { s -> knows(s, 0) && knows(s, 1) }.map { it.card.card.name }.toSet()
    private fun knownCards(): Set<Pair<Int, Int>> =
        seats().flatMap { s -> (0..1).filter { knows(s, it) }.map { System.identityHashCode(s.card) to it } }.toSet()

    private fun remember() {
        publicBefore = publicNames()
        knownBefore = knownCards()
    }

    /**
     * まだ決めていない名前（[pending]・[pendingRefs]）のうち、いま見えるようになったものを許す。書いた行のあと、1歩の終わり
     * までのどこかで一度でも見えるようになれば漏れではない（そのカードは公開になる途中だった）。1歩の終わりだけで
     * 判定すると、裏側でリリースされて墓地で公開になったカードが、同じ1歩の中で相手の効果でデッキへ戻されると、
     * リリースの行が漏れに数えられていた（レビュー b4 第4回の F4-W、コントローラの自己対戦の種 47300000）。
     * 次のログ行・合図・問い合わせ・お知らせ・休みのたびに呼ぶ。
     */
    private fun settle() {
        if (pendingRefs.isNotEmpty()) {
            val known = knownCards()
            pendingRefs.removeAll { (_, card, viewer) -> (System.identityHashCode(card) to viewer) in known }
        }
        if (pending.isNotEmpty()) {
            val forbidden = forbiddenNames(null)
            val iter = pending.listIterator()
            while (iter.hasNext()) {
                val (what, names) = iter.next()
                val still = names.filter { it in forbidden }
                if (still.isEmpty()) iter.remove() else if (still.size < names.size) iter.set(what to still)
            }
        }
    }

    private fun recheck() {
        settle()
        pendingRefs.forEach { (what, _, _) -> leaks += "$what: shown but still hidden from them" }
        pendingRefs.clear()
        pending.forEach { (what, names) -> leaks += "$what $names" }
        pending.clear()
    }

    private fun shared(what: String, text: String) {
        // 書いた名前が見えるようになったかは、次のログ行ではなく、その1歩の終わり（次の問い合わせ・お知らせ・休み）で
        // 確かめる（[recheck]）。「伏せカードが破壊された」と書いてから、「墓地へ送られる代わりに除外する」と書き、
        // そのあとで表向きに除外する、のように、名前を書いた行と、カードが公開になる移動の間に別の行が入ることがある
        // （レビュー b4 の F3-W、種 1004000。エンジンは決まりどおりで、見張りが早すぎた）。
        // 名前を書いてよいのは、書く直前に公開されていたカードと、この1手の間に（動く前に）一度でも両方に見えていたカード。
        // まとめて動かしたあとで合図を出す（コストで場から手札へ戻した数枚の「手札へ」）と、2枚目からは直前には見えて
        // いないが、どれも動く前は場の表側にあった（エンジンの決まり：動く前に見えていたカードは名前を出してよい）。
        val names = leaked(text, forbiddenNames(null)).filter { it !in publicBefore && it !in publicThisMove }
        if (names.isNotEmpty()) pending += "$where $what {log: ${state.log.takeLast(8).joinToString(" / ")}}" to names
        remember()
        publicThisMove += publicBefore
    }

    /** この1手（前の休み）から今までに、一度でも両方に見えていたカードの名前。 */
    private val publicThisMove = HashSet<String>()

    fun logged(entry: LogEntry) {
        // 前に書いた名前が、この行までに見えるようになったか（この行を書いたときの盤面で）。
        settle()
        val before = knownBefore
        shared("log: ${entry.text}", entry.text)
        val seatOf = seats().associateBy { System.identityHashCode(it.card) }
        for (ref in entry.cards) {
            val seat = seatOf[System.identityHashCode(ref.card)] ?: continue
            for (viewer in 0..1) {
                val rule = knows(seat, viewer)
                val shown = ref.shownTo(viewer)
                when {
                    shown == rule -> Unit
                    shown && (System.identityHashCode(ref.card) to viewer) in before -> Unit
                    shown -> pendingRefs += Triple("$where log ref ${ref.card.card.name} for P$viewer ('${entry.text}')", ref.card, viewer)
                    else -> Unit // hidden but known: the safe direction, not a leak
                }
            }
        }
    }

    fun signalled(signal: BoardSignal) {
        settle()
        shared("signal ${signal.kind}: ${signal.text}", signal.text)
    }

    private fun checkPrompt(kind: String, playerIndex: Int, prompt: String, info: PromptInfo, candidates: List<CardInstance>) {
        recheck()
        remember()
        val names = forbiddenNames(playerIndex)
        leaked(prompt, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where $kind to P$playerIndex: '$prompt' $it" }
        val seatOf = seats().associateBy { System.identityHashCode(it.card) }
        fun knownBy(c: CardInstance) = seatOf[System.identityHashCode(c)]?.let { knows(it, playerIndex) } ?: true
        info.subject?.let { s -> if (!knownBy(s)) leaks += "$where $kind to P$playerIndex: subject ${s.card.name} is hidden ('$prompt')" }
        info.trigger?.let { t ->
            listOfNotNull(t.card, t.target).forEach { c -> if (!knownBy(c)) leaks += "$where $kind to P$playerIndex: trigger card ${c.card.name} is hidden" }
        }
        info.optionTexts.forEach { text ->
            leaked(text, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where $kind option text to P$playerIndex: '$text' $it" }
        }
        candidates.forEach { c ->
            if (info.hides(c) == knownBy(c)) {
                leaks += "$where $kind to P$playerIndex: candidate ${c.card.name} hidden flag ${info.hides(c)} but the rule says known=${knownBy(c)} ('$prompt')"
            }
        }
    }

    fun wrap(inner: Interaction): Interaction = object : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            checkPrompt("cards", playerIndex, prompt, info, candidates)
            return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            checkPrompt("confirm", playerIndex, prompt, info, emptyList())
            return inner.confirm(playerIndex, prompt, info)
        }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            checkPrompt("option", playerIndex, prompt, info, emptyList())
            return inner.chooseOption(playerIndex, prompt, options, info)
        }
        override suspend fun notify(playerIndex: Int, message: String) {
            recheck()
            remember()
            leaked(message, forbiddenNames(playerIndex)).takeIf { it.isNotEmpty() }?.let { leaks += "$where notice to P$playerIndex: '$message' $it" }
            inner.notify(playerIndex, message)
        }
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }

    fun atRest(at: String) {
        publicThisMove.clear()
        publicThisMove += publicNames()
        if (rests++ % 2 == 0) {
            recheck()
            remember()
            for (viewer in 0..1) {
                val names = forbiddenNames(viewer)
                val me = state.players[viewer]
                for (seat in seats().filter { it.zone != ZoneType.DECK }) {
                    engine.statusOf(seat.card, me).forEach { line ->
                        leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where status of ${seat.card.card.name} for P$viewer: ${line.sentence} $it" }
                    }
                }
                state.players.forEach { p ->
                    engine.playerStatus(p, me).forEach { line ->
                        leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where player status of P${p.index} for P$viewer: ${line.sentence} $it" }
                    }
                }
                val own = me.hand + me.monsters + me.spellsAndTraps + me.graveyard + me.banished
                for (c in own) {
                    listOfNotNull(
                        engine.activationRefusal(c, me)?.text,
                        engine.whyCannotNormalSummon(c, me)?.text,
                        engine.whyCannotChangePosition(c, me)?.text,
                        engine.whyCannotAttackDirectly(c)?.text
                    ).forEach { text ->
                        leaked(text, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where reason for ${c.card.name} to P$viewer: $text $it" }
                    }
                }
                // clause texts a screen shows for the viewer's own cards
                for (c in own) engine.clauseTexts(c).values.forEach { text ->
                    leaked(text, names).takeIf { it.isNotEmpty() }?.let { leaks += "$where clause text of ${c.card.name} to P$viewer: $it" }
                }
            }
        } else recheck()
        where = "after $at"
    }

    fun finish() = recheck()
}
