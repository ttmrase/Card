package com.cardforge

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.game.*
import com.cardforge.model.*
import kotlin.random.Random

/**
 * バッチ6（決まり K）の性質の確かめ：読むだけの問い合わせの答えは、見えないカードを別のカードに替えても変わらない。
 *
 * 盤面が落ち着いたところで、プレイヤーごとに、その人が見る答え（発動できる一覧・使えるカード・断る理由の文・
 * ターンを終える前の確かめ）を出し、捨てる「もしも」の盤面（Compose のスナップショット）の中で、見えないカードだけを
 * 替えてもう一度出す。替え方は3つ（レビュー b5 第7回の F7Hidden と同じ）：
 *  1. 両方のデッキの並びを変える（並びは誰にも見えない。自分のデッキの中身は替えない：知っているので）。
 *  2. 相手の見えない手札を、相手のデッキのカードと入れ替える。
 *  3. 相手の見えない裏側のカードを、相手のデッキの同じ種類（モンスターか、それ以外か）のカードと入れ替える。
 *
 * 替えないもの（替えると、見えるものが変わる。見えないカードの入れ替えではない）：
 *  - 手札で働く永続効果を持つカード（働いている効果は、出どころの名前を伏せて状態の一覧に出る：playerStatus）。
 *  - 「直前に扱ったカード」やこのターンの出来事で指されているカード（どこにあるかを、尋ねた人は知っている）。
 *  - 公開中のカード（見えないカードではない）。
 */
internal object BlindSwapProbe {
    /** 盤面が落ち着くたび（3回に1回）に確かめる（[F3Hook.atRest]）。外すときは [uninstall]。 */
    fun install(every: Int = 3) {
        F3Hook.atRest = { engine, state, rest, where, violate ->
            if (rest % every == 1) check(engine, state, Random(rest * 7919L + state.turn), where, violate)
        }
    }

    fun uninstall() {
        F3Hook.atRest = null
    }

    private data class View(
        val listed: Set<String>,
        val actionable: Set<String>,
        val refusals: Map<String, String>,
        val endTurn: String
    )

    private fun <T> within(block: () -> T): T {
        val s = Snapshot.takeMutableSnapshot()
        try {
            return s.enter(block)
        } finally {
            s.dispose()
        }
    }

    private fun view(engine: GameEngine, state: GameState, p: PlayerState): View = View(
        engine.activatableCards(p).map { it.uid }.toSet(),
        engine.actionableCards(p).map { it.uid }.toSet(),
        engine.activationRefusals(p).entries.associate { it.key.uid to (it.value?.text ?: "-") },
        if (state.turnPlayer === p) engine.endTurnCheck(p).let { "${it.attackers.map { a -> a.uid }} ${it.canNormalSummon}" } else ""
    )

    private val engineField = { name: String -> GameEngine::class.java.getDeclaredField(name).also { it.isAccessible = true } }
    private val lastHandledField = engineField("lastHandled")
    private val affectedField = engineField("affected")

    /**
     * 尋ねた人が「どこにあるか」を知っているカード：「直前に扱ったカード」と、このターンの出来事のカード（発動した・
     * 送られた…カードがその後どこへ行ったかは見えている）。入れ替えると、見えていることが変わる。
     */
    @Suppress("UNCHECKED_CAST")
    private fun named(engine: GameEngine, state: GameState): Set<CardInstance> {
        val set = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        set += lastHandledField.get(engine) as List<CardInstance>
        set += affectedField.get(engine) as List<CardInstance>
        state.eventsThisTurn.forEach { e -> listOfNotNull(e.card, e.sourceCard).forEach { set += it }; set += e.cards }
        return set
    }

    /** 手札で働く永続効果を持つか（働いている効果は見える）。 */
    private fun worksInHand(card: CardInstance): Boolean {
        val effect = card.card.effect ?: return false
        return effect.clauses.indices.any { effect.isContinuous(it) && ActivationLocation.HAND in effect.locationsFor(it) }
    }

    /** 違いを [violate] に渡す。種類は blind-swap-deck-order / blind-swap-hand / blind-swap-facedown。 */
    fun check(engine: GameEngine, state: GameState, rng: Random, where: String, violate: (String, String) -> Unit) {
        if (state.finished) return
        val named = named(engine, state)
        for (p in state.players) {
            val opp = state.opponentOf(p)
            val base = view(engine, state, p)
            // 1. 並び
            val shuffled = within {
                listOf(p, opp).forEach { owner ->
                    val order = owner.deck.toList().shuffled(rng)
                    owner.deck.clear(); owner.deck.addAll(order)
                }
                view(engine, state, p)
            }
            report("blind-swap-deck-order", state, p, base, shuffled, where, violate)

            fun swappable(deckCard: CardInstance) = !state.mayKnow(deckCard, p.index) && deckCard !in named && !worksInHand(deckCard)
            // 2. 相手の見えない手札 ⇔ 相手のデッキ
            val pairs = ArrayList<Pair<Int, Int>>()
            for (i in opp.hand.indices) {
                val c = opp.hand[i]
                if (state.mayKnow(c, p.index) || c in named || worksInHand(c) || opp.deck.isEmpty()) continue
                val choices = opp.deck.indices.filter { j -> swappable(opp.deck[j]) && pairs.none { it.second == j } }
                if (choices.isEmpty()) continue
                pairs += i to choices[rng.nextInt(choices.size)]
            }
            fun handView(use: List<Pair<Int, Int>>) = within {
                val hand = opp.hand.toList(); val deck = opp.deck.toList()
                for ((i, j) in use) { opp.deck[j] = hand[i]; opp.hand[i] = deck[j] }
                view(engine, state, p)
            }
            if (pairs.isNotEmpty()) {
                val swapped = handView(pairs)
                if (swapped != base) {
                    val culprits = pairs.filter { handView(listOf(it)) != base }
                        .joinToString(";") { (i, j) -> "out=${opp.hand[i].card.name} in=${opp.deck[j].card.name}" }
                    report("blind-swap-hand", state, p, base, swapped, "$where {culprit $culprits}", violate)
                }
            }
            // 3. 相手の見えない裏側 ⇔ 相手のデッキの同じ種類
            val fd = ArrayList<Triple<Boolean, Int, Int>>()
            fun addFaceDown(zones: List<CardInstance?>, monster: Boolean) {
                for (i in zones.indices) {
                    val c = zones[i] ?: continue
                    if (state.mayKnow(c, p.index) || c in named) continue
                    val choices = opp.deck.indices.filter { j ->
                        val d = opp.deck[j]
                        swappable(d) && (d.card.kind == CardKind.MONSTER) == monster && fd.none { it.third == j }
                    }
                    if (choices.isEmpty()) continue
                    fd += Triple(monster, i, choices[rng.nextInt(choices.size)])
                }
            }
            addFaceDown(opp.monsterZones, true)
            addFaceDown(opp.spellTrapZones, false)
            fun faceDownView(use: List<Triple<Boolean, Int, Int>>) = within {
                val deck = opp.deck.toList()
                for ((monster, i, j) in use) {
                    val zones = if (monster) opp.monsterZones else opp.spellTrapZones
                    val c = zones[i]!!
                    val d = deck[j]
                    d.faceDown = true; d.position = c.position; d.setOnTurn = c.setOnTurn; d.summonedOnTurn = c.summonedOnTurn
                    // 持ち主（ownerIndex）は Compose の状態ではない（捨てる盤面の外に残る）ので触らない。
                    d.timesMoved = c.timesMoved
                    c.faceDown = false; c.position = Position.ATTACK; c.setOnTurn = -1
                    opp.deck[j] = c; zones[i] = d
                }
                view(engine, state, p)
            }
            if (fd.isNotEmpty()) {
                val swapped = faceDownView(fd)
                if (swapped != base) {
                    val culprits = fd.filter { faceDownView(listOf(it)) != base }.joinToString(";") { (monster, i, j) ->
                        "out=${(if (monster) opp.monsterZones else opp.spellTrapZones)[i]!!.card.name} in=${opp.deck[j].card.name}"
                    }
                    report("blind-swap-facedown", state, p, base, swapped, "$where {culprit $culprits}", violate)
                }
            }
        }
    }

    private fun names(state: GameState, uids: Set<String>): List<String> {
        val all = state.players.flatMap { it.deck + it.hand + it.monsters + it.spellsAndTraps + it.graveyard + it.banished }
        return uids.map { u -> all.firstOrNull { it.uid == u }?.card?.name ?: u }
    }

    private fun report(kind: String, state: GameState, p: PlayerState, a: View, b: View, where: String, violate: (String, String) -> Unit) {
        val what = when {
            a.listed != b.listed -> "listed only before: ${names(state, a.listed - b.listed)} only after: ${names(state, b.listed - a.listed)}"
            a.actionable != b.actionable -> "actionable only before: ${names(state, a.actionable - b.actionable)} only after: ${names(state, b.actionable - a.actionable)}"
            a.refusals != b.refusals -> "refusal differs: " + (a.refusals.keys + b.refusals.keys).filter { a.refusals[it] != b.refusals[it] }
                .take(3).joinToString { u -> "${names(state, setOf(u))}: '${a.refusals[u]}' vs '${b.refusals[u]}'" }
            a.endTurn != b.endTurn -> "endTurnCheck '${a.endTurn}' vs '${b.endTurn}'"
            else -> return
        }
        violate(kind, "$where P${p.index} $what")
    }
}
