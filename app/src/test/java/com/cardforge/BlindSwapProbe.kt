package com.cardforge

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.game.*
import com.cardforge.model.*
import kotlin.random.Random

/**
 * バッチ6（決まり K）の性質の確かめ：読むだけの問い合わせの答えは、見えないカードを別のカードに替えても変わらない。
 *
 * 盤面が落ち着いたところで、プレイヤーごとに、その人が見る答え（発動できる一覧・使えるカード・断る理由の文・
 * 自分のカード1枚ずつの isActivatable / activatableClauses / whyCannotActivate / canActivateCardItself・応答できるカード・
 * ターンを終える前の確かめ）を出し、捨てる「もしも」の盤面（Compose のスナップショット）の中で、その人に見えない
 * カード（[GameState.unknownTo]）だけを替えてもう一度出す。替え方は6つ（レビュー b6 第8回の R8Probe と同じ）：
 *  1. 両方のデッキの並びを変える（並びは誰にも見えない。自分のデッキの中身は替えない：知っているので）。
 *  2. 相手の見えない手札を、相手の見えないデッキのカードと入れ替える。
 *  3. 相手の見えない裏側のカードを、相手の見えないデッキの同じ種類（モンスターか、それ以外か）のカードと入れ替える。
 *  4. 相手の見えない手札を、この対戦に無いカード（[outside]）に替える。
 *  5. 相手の見えない裏側のカードを、この対戦に無い同じ種類のカードに替える。
 *  6. 相手の見えないデッキの全部を、この対戦に無いカードに替える。
 * 替えるのはカードの中身だけで、場所に見えている状態（向き・表示形式・カウンター・耐性・増減・ターンの印）は場所に残す
 * （[replaceLike]）。以前の替え方は裏側のカードの向きとターンの印だけを移し、カウンターや耐性を落としていたので、
 * 見えている状態が変わって、決まり K の破れでない違いを出すことがあった（レビュー b6 の F8-7）。
 *
 * 替えないもの（替えると、見えるものが変わる。見えないカードの入れ替えではない）：
 *  - 手札で働く永続効果を持つカード（働いている効果は、出どころの名前を伏せて状態の一覧に出る：playerStatus）。
 *    入れるカードにも、手札で働く永続効果を持つものは使わない。
 *  - 「直前に扱ったカード」やこのターンの出来事で指されているカード（どこにあるかを、尋ねた人は知っている）。
 */
internal object BlindSwapProbe {
    /** この対戦に無いカード（替え方 4〜6）。空なら 4〜6 はしない。走らせる側がプールごとに入れる。 */
    @Volatile var outside: List<CardDef> = emptyList()

    /** 盤面が落ち着くたび（[every] 回に1回）に確かめる（[F3Hook.atRest]）。外すときは [uninstall]。 */
    fun install(every: Int = 3) {
        F3Hook.atRest = { engine, state, rest, where, violate ->
            if (rest % every == 1) check(engine, state, Random(rest * 7919L + state.turn), where, violate)
        }
    }

    fun uninstall() {
        F3Hook.atRest = null
        outside = emptyList()
    }

    private data class View(
        val listed: Set<String>,
        val actionable: Set<String>,
        val refusals: Map<String, String>,
        val perCard: Map<String, String>,
        val respondable: Set<String>,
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

    private fun view(engine: GameEngine, state: GameState, p: PlayerState): View {
        val own = p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished
        return View(
            engine.activatableCards(p).map { it.uid }.toSet(),
            engine.actionableCards(p).map { it.uid }.toSet(),
            engine.activationRefusals(p).entries.associate { it.key.uid to (it.value?.text ?: "-") },
            own.associate { c ->
                c.uid to "act=${engine.isActivatable(c, p)} clauses=${engine.activatableClauses(c, p)} " +
                    "why=${engine.whyCannotActivate(c, p)} itself=${engine.canActivateCardItself(c, p)}"
            },
            engine.respondableCards(p).map { it.uid }.toSet(),
            if (state.turnPlayer === p) engine.endTurnCheck(p).let { "${it.attackers.map { a -> a.uid }} ${it.canNormalSummon}" } else ""
        )
    }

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
    private fun worksInHand(def: CardDef): Boolean {
        val effect = def.effect ?: return false
        return effect.clauses.indices.any { effect.isContinuous(it) && ActivationLocation.HAND in effect.locationsFor(it) }
    }

    /** [def] の新しいカードを、[like] の場所に見えている状態のまま作る（中身だけを替える）。 */
    private fun replaceLike(like: CardInstance, def: CardDef): CardInstance = CardInstance(newId(), def).also { n ->
        n.ownerIndex = like.ownerIndex
        n.position = like.position
        n.faceDown = like.faceDown
        n.atkMod = like.atkMod
        n.defMod = like.defMod
        n.setOnTurn = like.setOnTurn
        n.summonedOnTurn = like.summonedOnTurn
        n.hasAttacked = like.hasAttacked
        n.positionChangedThisTurn = like.positionChangedThisTurn
        n.turnProtections.addAll(like.turnProtections)
        n.turnProtectionOrigins.putAll(like.turnProtectionOrigins)
        like.counters.forEach { (k, v) -> n.counters[k] = v }
        n.attackLockedThisTurn = like.attackLockedThisTurn
        n.attackLockOrigin = like.attackLockOrigin
        n.statChanges.addAll(like.statChanges)
        n.summonedByUid = like.summonedByUid
        n.revealedUntilTurn = like.revealedUntilTurn
        n.timesMoved = like.timesMoved
        n.placedFaceUpOnTurn = like.placedFaceUpOnTurn
    }

    /** 違いを [violate] に渡す。種類は blind-swap-（deck-order / hand / facedown / hand-outside / facedown-outside / deck-outside）。 */
    fun check(engine: GameEngine, state: GameState, rng: Random, where: String, violate: (String, String) -> Unit) {
        if (state.finished) return
        val named = named(engine, state)
        val outsidePool = outside.filter { !it.isToken && !worksInHand(it) }
        for (p in state.players) {
            val opp = state.opponentOf(p)
            val blind = state.unknownTo(p.index)
            val base = view(engine, state, p)
            fun ok(c: CardInstance) = c in blind && c !in named && !worksInHand(c.card)

            // 1. 並び
            report("blind-swap-deck-order", state, p, base, within {
                listOf(p, opp).forEach { owner ->
                    val order = owner.deck.toList().shuffled(rng)
                    owner.deck.clear(); owner.deck.addAll(order)
                }
                view(engine, state, p)
            }, where, violate)

            // 2. 相手の見えない手札 ⇔ 相手の見えないデッキ
            val pairs = ArrayList<Pair<Int, Int>>()
            for (i in opp.hand.indices) {
                if (!ok(opp.hand[i])) continue
                val choices = opp.deck.indices.filter { j -> ok(opp.deck[j]) && pairs.none { it.second == j } }
                if (choices.isEmpty()) continue
                pairs += i to choices[rng.nextInt(choices.size)]
            }
            fun handView(use: List<Pair<Int, Int>>) = within {
                val hand = opp.hand.toList(); val deck = opp.deck.toList()
                for ((i, j) in use) {
                    opp.deck[j] = replaceLike(deck[j], hand[i].card)
                    opp.hand[i] = replaceLike(hand[i], deck[j].card)
                }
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

            // 3. 相手の見えない裏側 ⇔ 相手の見えないデッキの同じ種類（場所に見えている状態は場所に残す）
            val fd = ArrayList<Triple<Boolean, Int, Int>>()
            fun addFaceDown(zones: List<CardInstance?>, monster: Boolean) {
                for (i in zones.indices) {
                    val c = zones[i] ?: continue
                    if (!ok(c)) continue
                    val choices = opp.deck.indices.filter { j ->
                        val d = opp.deck[j]
                        ok(d) && (d.card.kind == CardKind.MONSTER) == monster && fd.none { it.third == j }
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
                    zones[i] = replaceLike(c, d.card)
                    opp.deck[j] = replaceLike(d, c.card)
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

            if (outsidePool.isEmpty()) continue
            // 4. 相手の見えない手札 → この対戦に無いカード
            val handOut = opp.hand.indices.filter { ok(opp.hand[it]) }.map { it to outsidePool[rng.nextInt(outsidePool.size)] }
            fun handOutView(use: List<Pair<Int, CardDef>>) = within {
                for ((i, def) in use) opp.hand[i] = replaceLike(opp.hand[i], def)
                view(engine, state, p)
            }
            if (handOut.isNotEmpty()) {
                val swapped = handOutView(handOut)
                if (swapped != base) {
                    val culprits = handOut.filter { handOutView(listOf(it)) != base }
                        .joinToString(";") { (i, def) -> "out=${opp.hand[i].card.name} in=${def.name}" }
                    report("blind-swap-hand-outside", state, p, base, swapped, "$where {culprit $culprits}", violate)
                }
            }
            // 5. 相手の見えない裏側 → この対戦に無い同じ種類のカード
            val fdOut = ArrayList<Triple<Boolean, Int, CardDef>>()
            for ((monster, zones) in listOf(true to opp.monsterZones, false to opp.spellTrapZones)) {
                for (i in zones.indices) {
                    val c = zones[i] ?: continue
                    if (!ok(c)) continue
                    val choices = outsidePool.filter { (it.kind == CardKind.MONSTER) == monster }
                    if (choices.isEmpty()) continue
                    fdOut += Triple(monster, i, choices[rng.nextInt(choices.size)])
                }
            }
            fun fdOutView(use: List<Triple<Boolean, Int, CardDef>>) = within {
                for ((monster, i, def) in use) {
                    val zones = if (monster) opp.monsterZones else opp.spellTrapZones
                    zones[i] = replaceLike(zones[i]!!, def)
                }
                view(engine, state, p)
            }
            if (fdOut.isNotEmpty()) {
                val swapped = fdOutView(fdOut)
                if (swapped != base) {
                    val culprits = fdOut.filter { fdOutView(listOf(it)) != base }.joinToString(";") { (monster, i, def) ->
                        "out=${(if (monster) opp.monsterZones else opp.spellTrapZones)[i]!!.card.name} in=${def.name}"
                    }
                    report("blind-swap-facedown-outside", state, p, base, swapped, "$where {culprit $culprits}", violate)
                }
            }
            // 6. 相手の見えないデッキの全部 → この対戦に無いカード
            val deckOut = opp.deck.indices.filter { ok(opp.deck[it]) }.map { it to outsidePool[rng.nextInt(outsidePool.size)] }
            if (deckOut.isNotEmpty()) {
                val swapped = within {
                    for ((j, def) in deckOut) opp.deck[j] = replaceLike(opp.deck[j], def)
                    view(engine, state, p)
                }
                report("blind-swap-deck-outside", state, p, base, swapped, where, violate)
            }
        }
    }

    private fun names(state: GameState, uids: Set<String>): List<String> {
        val all = state.players.flatMap { it.deck + it.hand + it.monsters + it.spellsAndTraps + it.graveyard + it.banished }
        return uids.map { u -> all.firstOrNull { it.uid == u }?.card?.name ?: u }
    }

    private fun report(kind: String, state: GameState, p: PlayerState, a: View, b: View, where: String, violate: (String, String) -> Unit) {
        fun diffMap(x: Map<String, *>, y: Map<String, *>) = (x.keys + y.keys).filter { x[it] != y[it] }
            .take(3).joinToString { u -> "${names(state, setOf(u))}: '${x[u]}' vs '${y[u]}'" }
        val what = when {
            a.listed != b.listed -> "listed only before: ${names(state, a.listed - b.listed)} only after: ${names(state, b.listed - a.listed)}"
            a.actionable != b.actionable -> "actionable only before: ${names(state, a.actionable - b.actionable)} only after: ${names(state, b.actionable - a.actionable)}"
            a.refusals != b.refusals -> "refusal differs: " + diffMap(a.refusals, b.refusals)
            a.perCard != b.perCard -> "per-card differs: " + diffMap(a.perCard, b.perCard)
            a.respondable != b.respondable -> "respondable only before: ${names(state, a.respondable - b.respondable)} only after: ${names(state, b.respondable - a.respondable)}"
            a.endTurn != b.endTurn -> "endTurnCheck '${a.endTurn}' vs '${b.endTurn}'"
            else -> return
        }
        val opp = state.opponentOf(p)
        fun n(l: List<CardInstance?>) = l.filterNotNull().joinToString(",") { it.card.name + (if (it.faceDown) "(fd)" else "") }
        val board = " || P${p.index} hand=[${n(p.hand)}] gy=[${n(p.graveyard)}] mz=[${n(p.monsterZones)}] st=[${n(p.spellTrapZones)}] deck=${p.deck.size}" +
            " | opp hand=[${n(opp.hand)}] mz=[${n(opp.monsterZones)}] st=[${n(opp.spellTrapZones)}] gy=[${n(opp.graveyard)}] deck=${opp.deck.size} phase=${state.phase} turn=${state.turn}"
        violate(kind, "$where P${p.index} $what$board")
    }
}

/** この対戦に無いカード（[BlindSwapProbe.outside]）：別の種のプールのカードを、id も名前も重ならないように付け替えたもの。 */
internal fun blindSwapOutside(pool: Pair<Library, List<CardDef>>): List<CardDef> =
    pool.second.filter { !it.isToken }.map { it.copy(id = "out-${it.id}", name = "外${it.name}") }
