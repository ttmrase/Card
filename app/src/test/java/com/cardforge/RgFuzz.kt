package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import java.util.IdentityHashMap
import java.util.Random

/**
 * 生成したカードでの、本物のエンジンを使った自己対戦（[rgPlay]）。レビュー b3（r-engine-generated）の道具。
 *
 * WatchedFuzz.kt の playWatchedFuzzGame の写しに、確かめることを足したもの：
 * - 手と手の間に、エンジンの処理中の状態が空に戻っている（解決中のカード・深さ・予約・待たせた進行・発動中）。
 * - 発動しなかった手は、ログのほかは何も変えていない。
 * - フェイズ・ターンを進める手で、本当に進む。1手が止まらなくならない（ログの行数・問い合わせ・時間）。
 * - エンジンの呼び出しごとの時間（問い合わせに答える時間を除いた手の時間と、画面が呼ぶ読むだけの問い合わせ）。
 * - 増え続けるもの（このターンの出来事・制限・許可・増減の記録・発動の記録）。
 * - 1枚ずつの判定（isActivatable・activationRefusals）と一覧（activatableCards）が食い違わない。
 * - 選べば、HiddenInfoScanTest の隠れた情報の見張り（2人のデッキのカード名を別にしておくこと）。
 */
class RgConfig(
    val maxTurns: Int = 40,
    val maxActionsPerTurn: Int = 25,
    val hiddenScan: Boolean = false,
    val aiIndex: Int? = null,
    val cancelChance: Double = 0.3
)

class RgResult(
    val seed: Long,
    val turns: Int,
    val actions: Int,
    val finished: Boolean,
    val reason: DuelEndReason?,
    val violations: List<Violation>,
    val trace: List<String>,
    /** method -> (max ms, where) */
    val slowest: Map<String, Pair<Double, String>>,
    val moveTimes: List<Double>,
    val queryTimes: List<Double>,
    val growth: Map<String, Int>,
    val staticTypes: Set<String>,
    val usedTypes: Set<String>,
    val stagnantTurns: Int,
    val lastLog: List<String>
)

private class RgMove(val label: String, val weight: Int, val run: suspend (GameEngine) -> Any?)

/** Measures the time spent inside prompts (so the engine time can exclude it) and counts prompts. */
private class TimedInteraction(private val inner: Interaction) : Interaction {
    var nanos = 0L
    var prompts = 0
    private inline fun <T> timed(block: () -> T): T {
        val t = System.nanoTime(); prompts++
        try { return block() } finally { nanos += System.nanoTime() - t }
    }
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        val t = System.nanoTime(); prompts++
        try { return inner.chooseCards(playerIndex, prompt, candidates, min, max, info) } finally { nanos += System.nanoTime() - t }
    }
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        val t = System.nanoTime(); prompts++
        try { return inner.confirm(playerIndex, prompt, info) } finally { nanos += System.nanoTime() - t }
    }
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        val t = System.nanoTime(); prompts++
        try { return inner.chooseOption(playerIndex, prompt, options, info) } finally { nanos += System.nanoTime() - t }
    }
    override suspend fun notify(playerIndex: Int, message: String) {
        val t = System.nanoTime()
        try { inner.notify(playerIndex, message) } finally { nanos += System.nanoTime() - t }
    }
    override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
}

/** Reads the engine's private in-flight fields (they must be back to rest between moves). */
private object EngineProbe {
    private val cls = GameEngine::class.java
    private fun field(name: String) = runCatching { cls.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()
    private val fields = listOf(
        "resolvingCards", "activationDepth", "triggerDepth", "responseDepth", "pendingAdvance", "summonReserve",
        "levelContext", "respondingWith", "noResponseFrom", "turnStartDepth", "currentTrigger", "causeKind",
        "phaseMandatoryFired", "negationRequested", "resolvingContinuous"
    ).associateWith { field(it) }

    fun leftovers(engine: GameEngine): List<String> = fields.mapNotNull { (name, f) ->
        if (f == null) return@mapNotNull null
        val v = f.get(engine)
        val bad = when (name) {
            "resolvingCards" -> (v as Collection<*>).isNotEmpty()
            "activationDepth", "triggerDepth", "responseDepth", "turnStartDepth" -> v != 0
            "pendingAdvance", "summonReserve", "levelContext", "respondingWith", "noResponseFrom", "currentTrigger" -> v != null
            "causeKind" -> v != EventCause.UNKNOWN
            "negationRequested", "resolvingContinuous" -> v == true
            else -> false
        }
        if (bad) "$name=$v" else null
    }

    fun size(engine: GameEngine, name: String): Int = (fields[name]?.get(engine) as? Collection<*>)?.size ?: -1
}

fun rgPlay(seed: Long, library: Library, deckA: Deck, deckB: Deck, cfg: RgConfig = RgConfig()): RgResult {
    val rng = Random(seed)
    val state = GameSetup.build(library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
    val fcfg = FuzzConfig(cancelChance = cfg.cancelChance, maxTurns = cfg.maxTurns, maxActionsPerTurn = cfg.maxActionsPerTurn, aiIndex = cfg.aiIndex)
    val fuzz = FuzzInteraction(rng, state, fcfg)
    val routed = cfg.aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) }
    val hidden = if (cfg.hiddenScan) RgHiddenWatch(state) else null
    val watched = WatchedInteraction(
        routed ?: fuzz,
        onPrompt = { p, prompt, info ->
            if (state.finished) fuzz.violate("prompt-after-finish", "P$p '$prompt' (${info.purpose}) after the duel ended")
        },
        onNotify = { _, _ -> }
    )
    val timed = TimedInteraction(hidden?.wrap(watched) ?: watched)
    var logLinesThisMove = 0
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) {
            logLinesThisMove++
            if (logLinesThisMove == 5000) throw IllegalStateException("runaway: 5000 log lines in one move")
            val t = System.nanoTime()
            hidden?.logged(entry)
            timed.nanos += System.nanoTime() - t
        }
        override fun signalled(signal: BoardSignal) {
            val t = System.nanoTime()
            hidden?.signalled(signal)
            timed.nanos += System.nanoTime() - t
        }
    }
    val engine = GameEngine(state, timed, kotlin.random.Random(seed * 31 + 7))
    hidden?.engine = engine
    val aiPlayer = cfg.aiIndex?.let { AiController(engine, it) }

    val original = IdentityHashMap<CardInstance, Boolean>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { original[it] = true } }
    val ownerOf = IdentityHashMap<CardInstance, Int>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { ownerOf[it] = p.index } }
    val staticTypes = HashSet<String>()
    library.cards.filter { c -> (deckA.cardIds + deckB.cardIds).contains(c.id) || c.isToken }.forEach { RgCoverage.typesIn(it, staticTypes) }
    val usedTypes = HashSet<String>()
    val seenRecords = HashSet<String>()

    fun recordUse() {
        for (p in state.players) for (rec in p.activationsThisTurn) {
            val key = "${state.turn}/${rec.instanceUid}/${rec.clauseIndex}/${p.activationsThisTurn.size}"
            if (!seenRecords.add(key)) continue
            val inst = state.players.flatMap { it.deck + it.hand + it.graveyard + it.banished + it.monsters + it.spellsAndTraps }
                .firstOrNull { it.uid == rec.instanceUid } ?: continue
            val effect = engine.effectOf(inst) ?: continue
            if (rec.clauseIndex == CARD_ACTIVATION) {
                effect.costs.forEach { RgCoverage.typesIn(it, usedTypes) }
                effect.clauses.filter { it.mode == ActivationMode.ON_ACTIVATION }.forEach { RgCoverage.typesIn(it, usedTypes) }
                usedTypes += "mode:ON_ACTIVATION"
            } else {
                effect.clauses.getOrNull(rec.clauseIndex)?.let { RgCoverage.typesIn(it, usedTypes) }
                effect.costs.forEach { RgCoverage.typesIn(it, usedTypes) }
            }
            if (effect.limits.isNotEmpty()) effect.limits.forEach { usedTypes += "applies:${it.applies}"; usedTypes += "scope:${it.scope}" }
            effect.afterActivation?.let { usedTypes += "afterActivation:$it" }
        }
        // continuous clauses in force: face-up on the field (or in a declared location)
        for (p in state.players) for (inst in p.monsters + p.spellsAndTraps) {
            if (inst.faceDown) continue
            val effect = engine.effectOf(inst) ?: continue
            effect.clauses.filter { it.mode == ActivationMode.CONTINUOUS }.forEach { RgCoverage.typesIn(it, usedTypes) }
        }
        state.eventsThisTurn.forEach { usedTypes += "fired:${it.type}" }
    }

    fun checkBoard(where: String) {
        val seen = IdentityHashMap<CardInstance, String>()
        fun see(c: CardInstance, place: String) {
            val prev = seen.put(c, place)
            if (prev != null) fuzz.violate("card-in-two-places", "$where: ${c.card.name}#${c.uid.take(4)} in $prev and $place")
            if (!c.card.isToken && !original.containsKey(c)) fuzz.violate("unknown-card", "$where: ${c.card.name} in $place")
        }
        for (p in state.players) {
            if (p.monsterZones.size != DeckRules.ZONE_COUNT || p.spellTrapZones.size != DeckRules.ZONE_COUNT) {
                fuzz.violate("zone-size", "$where: P${p.index} zones ${p.monsterZones.size}/${p.spellTrapZones.size}")
            }
            p.monsterZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.mz$i")
                if (c.card.kind != CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: ${c.card.name} in monster zone")
                if (c.faceDown && c.position == Position.ATTACK) fuzz.violate("facedown-attack", "$where: ${c.card.name}")
            }
            p.spellTrapZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.st$i")
                if (c.card.kind == CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: monster ${c.card.name} in spell/trap zone")
            }
            listOf("deck" to p.deck, "hand" to p.hand, "grave" to p.graveyard, "banished" to p.banished).forEach { (n, list) ->
                list.forEach { c ->
                    see(c, "P${p.index}.$n")
                    if (ownerOf[c] != null && ownerOf[c] != p.index) fuzz.soft("owner-changed", c.uid, "$where: P${ownerOf[c]}'s ${c.card.name} is in P${p.index}'s $n")
                    if (c.card.isToken) fuzz.violate("token-off-field", "$where: token ${c.card.name} in $n")
                    if (c.faceDown) fuzz.violate("facedown-off-field", "$where: ${c.card.name} face-down in $n")
                    if (c.counters.isNotEmpty() || c.atkMod != 0 || c.defMod != 0) fuzz.soft("state-off-field", c.uid, "$where: ${c.card.name} in $n keeps counters/mods")
                }
            }
            (p.monsters + p.spellsAndTraps).forEach { c ->
                if (c.counters.values.any { it <= 0 }) fuzz.violate("counter-nonpositive", "$where: ${c.card.name} counters ${c.counters.toMap()}")
            }
            if (p.life < 0) fuzz.violate("life-negative", "$where: P${p.index} life ${p.life}")
            if (p.normalSummonsUsed < 0 || p.normalSummonsUsed > p.normalSummonLimit) {
                fuzz.violate("normal-summon-count", "$where: P${p.index} used ${p.normalSummonsUsed} of ${p.normalSummonLimit}")
            }
        }
        original.keys.forEach { c -> if (!seen.containsKey(c)) fuzz.violate("card-lost", "$where: ${c.card.name}#${c.uid.take(4)} is nowhere") }
        if (state.turn == 1 && state.phase == Phase.BATTLE) fuzz.violate("phase", "$where: battle phase on turn 1")
        recordUse()
    }
    fuzz.checkBoard = { checkBoard(it) }

    val slowest = HashMap<String, Pair<Double, String>>()
    val moveTimes = ArrayList<Double>()
    val queryTimes = ArrayList<Double>()
    fun <T> query(name: String, where: () -> String, block: () -> T): T {
        val t = System.nanoTime()
        val r = block()
        val ms = (System.nanoTime() - t) / 1e6
        queryTimes += ms
        if (ms > (slowest[name]?.first ?: -1.0)) slowest[name] = ms to where()
        return r
    }

    val growth = HashMap<String, Int>()
    fun grow(key: String, v: Int) { if (v > (growth[key] ?: Int.MIN_VALUE)) growth[key] = v }

    var rests = 0
    fun checkAtRest(where: String) {
        checkBoard(where)
        val left = EngineProbe.leftovers(engine)
        if (left.isNotEmpty()) fuzz.violate("engine-not-at-rest", "$where: $left")
        if (state.activating.isNotEmpty()) fuzz.violate("still-activating", "$where: ${state.activating}")
        if (state.revealing.isNotEmpty()) fuzz.violate("still-revealing", "$where: ${state.revealing}")
        for (p in state.players) {
            if (p.life <= 0 && !state.finished) fuzz.violate("life-zero-not-finished", "$where: P${p.index} life ${p.life}")
            p.spellsAndTraps.filter { !it.faceDown }.forEach { c ->
                val e = c.card.effect
                val stays = e != null && (e.clauses.any { it.mode.isContinuous } || e.afterActivation == AfterActivation.STAY_ON_FIELD ||
                    e.clauses.any { it.afterActivation == AfterActivation.STAY_ON_FIELD })
                if (!stays) fuzz.soft("spent-card-on-field", c.uid, "$where: ${c.card.name} is face-up on the field")
            }
            grow("restrictions", p.restrictions.size)
            grow("permissions", p.permissions.size)
            grow("activationsThisTurn", p.activationsThisTurn.size)
            grow("extraSummonOrigins", p.extraSummonOrigins.size)
            (p.monsters + p.spellsAndTraps).forEach { grow("statChanges", it.statChanges.size) }
            if (p.restrictions.any { it.untilTurn < state.turn }) fuzz.violate("expired-restriction-kept", "$where: P${p.index} ${p.restrictions}")
        }
        grow("eventsThisTurn", state.eventsThisTurn.size)
        grow("phaseMandatoryFired", EngineProbe.size(engine, "phaseMandatoryFired"))
        // 1枚ずつの判定（画面がカードごとに聞く isActivatable・activationRefusals）が、一覧（activatableCards）と食い違わない。
        if (rests++ % 3 == 0 && !state.finished) {
            for (p in state.players) {
                val listed = engine.activatableCards(p)
                val refusals = engine.activationRefusals(p)
                for (c in p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished) {
                    val inList = listed.any { it === c }
                    if (engine.isActivatable(c, p) != inList || (refusals[c] == null) != inList) {
                        fuzz.violate("activatable-mismatch", "$where: P${p.index} ${c.card.name} listed=$inList single=${engine.isActivatable(c, p)} refusal=${refusals[c]?.text}")
                    }
                }
            }
        }
        hidden?.atRest(where)
    }

    var actions = 0
    var actionsThisTurn = 0
    var lastTurn = state.turn
    var stagnant = 0
    var lastProgress = Triple(state.players.sumOf { it.life }, state.players.sumOf { it.deck.size }, state.turn)
    try {
        runBlocking {
            checkAtRest("start")
            while (!state.finished && state.turn <= cfg.maxTurns) {
                if (state.turn != lastTurn) {
                    lastTurn = state.turn
                    actionsThisTurn = 0
                    val now = Triple(state.players.sumOf { it.life }, state.players.sumOf { it.deck.size }, state.turn)
                    if (now.first == lastProgress.first && now.second == lastProgress.second) stagnant++ else stagnant = 0
                    lastProgress = now
                }
                val me = state.turnPlayer
                val where = { "seed $seed T${state.turn} ${state.phase}" }
                if (aiPlayer != null && me.index == cfg.aiIndex) {
                    val turnBefore = state.turn
                    routed!!.aiPrompts = 0
                    fuzz.beginAttempt("AI turn")
                    timed.nanos = 0
                    logLinesThisMove = 0
                    val t = System.nanoTime()
                    aiPlayer.playTurn()
                    val ms = (System.nanoTime() - t - timed.nanos) / 1e6
                    if (ms > (slowest["ai.playTurn"]?.first ?: -1.0)) slowest["ai.playTurn"] = ms to where()
                    fuzz.endAttempt()
                    actions++
                    checkAtRest("after the AI's turn $turnBefore")
                    if (!state.finished && state.turn == turnBefore) { fuzz.violate("ai-turn-stuck", "turn $turnBefore phase ${state.phase}"); break }
                    if (fuzz.hard > 20) break
                    continue
                }
                val moves = ArrayList<RgMove>()
                if (actionsThisTurn >= cfg.maxActionsPerTurn) {
                    moves += RgMove("endTurn(forced)", 1) { it.endTurnImmediately() }
                } else {
                    query("activatableCards", where) { engine.activatableCards(me) }.forEach { c ->
                        moves += RgMove("activate ${c.card.name}#${c.uid.take(4)}", 5) { it.activateCard(c, me) }
                    }
                    query("respondableCards(opp)", where) { engine.respondableCards(state.opponentOf(me)) }
                    query("endTurnCheck", where) { engine.endTurnCheck(me) }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, false) }) moves += RgMove("summon ${c.card.name}#${c.uid.take(4)}", 4) { it.normalSummon(c, me, false) }
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, true) }) moves += RgMove("setMonster ${c.card.name}#${c.uid.take(4)}", 2) { it.normalSummon(c, me, true) }
                    }
                    me.hand.filter { query("canSetSpellTrap", where) { engine.canSetSpellTrap(it, me) } }.forEach { c ->
                        moves += RgMove("setST ${c.card.name}#${c.uid.take(4)}", 2) { it.setSpellTrap(c, me) }
                    }
                    me.monsters.filter { query("canChangePosition", where) { engine.canChangePosition(it, me) } }.forEach { c ->
                        moves += RgMove("changePos ${c.card.name}#${c.uid.take(4)}", 1) { it.changePosition(c, me) }
                    }
                    me.monsters.filter { query("canAttack", where) { engine.canAttack(it) } }.forEach { a ->
                        query("attackTargets", where) { engine.attackTargets() }.forEach { t ->
                            moves += RgMove("attack ${a.card.name} -> ${t.card.name}", 4) { it.declareAttack(a, t) }
                        }
                        if (engine.canAttackDirectlyWith(a)) moves += RgMove("attack ${a.card.name} -> direct", 6) { it.declareAttack(a, null) }
                    }
                    if (rng.nextDouble() < 0.03) {
                        val any = (me.hand + me.monsters + me.spellsAndTraps + me.graveyard)
                        if (any.isNotEmpty()) {
                            val c = any[rng.nextInt(any.size)]
                            moves += RgMove("activate(unchecked) ${c.card.name}#${c.uid.take(4)}", 3) { it.activateCard(c, me) }
                        }
                    }
                    moves += RgMove("nextPhase", 5) { it.advancePhase() }
                    moves += RgMove("endTurn", 2) { it.endTurnImmediately() }
                }
                val total = moves.sumOf { it.weight }
                var roll = rng.nextInt(total)
                val move = moves.first { roll -= it.weight; roll < 0 }
                actions++
                actionsThisTurn++
                val before = snapshot(state)
                val phaseBefore = state.phase
                val turnBefore = state.turn
                fuzz.beginAttempt(move.label)
                timed.nanos = 0
                timed.prompts = 0
                logLinesThisMove = 0
                val t0 = System.nanoTime()
                val result = move.run(engine)
                val ms = (System.nanoTime() - t0 - timed.nanos) / 1e6
                moveTimes += ms
                val kind = move.label.substringBefore(' ')
                if (ms > (slowest["move.$kind"]?.first ?: -1.0)) slowest["move.$kind"] = ms to "${where()} '${move.label}' prompts=${timed.prompts} log=$logLinesThisMove"
                fuzz.endAttempt()
                if (move.label.startsWith("activate") && result == false && !state.finished) {
                    val d = diff(before, snapshot(state)).filterNot { it.startsWith("log.tail") || it.startsWith("signals") || it.startsWith("events") }
                    if (d.isNotEmpty()) fuzz.violate("refused-changed-state", "'${move.label}' returned false but: ${d.take(6)}")
                }
                if (move.label == "nextPhase" && !state.finished && state.phase == phaseBefore && state.turn == turnBefore) {
                    fuzz.violate("phase-stuck", "nextPhase left ${state.phase} of turn ${state.turn}")
                }
                if (move.label.startsWith("endTurn") && !state.finished && state.turn == turnBefore) {
                    fuzz.violate("endturn-stuck", "'${move.label}' left turn ${state.turn} in ${state.phase}")
                }
                if (logLinesThisMove > 600) fuzz.soft("long-move", "$turnBefore/${move.label}", "'${move.label}' wrote $logLinesThisMove log lines (turn $turnBefore)")
                checkAtRest("after '${move.label}' (turn ${state.turn})")
                if (fuzz.hard > 20) break
            }
        }
    } catch (t: Throwable) {
        val top = t.stackTrace.take(14).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
        fuzz.violate("exception", "${t::class.simpleName}: ${t.message} at $top")
    }
    hidden?.finish()
    hidden?.leaks?.distinct()?.take(10)?.forEach { fuzz.violate("hidden-leak", it) }
    state.listener = null
    return RgResult(
        seed, state.turn, actions, state.finished, state.outcome?.reason, fuzz.violations, fuzz.trace, slowest, moveTimes, queryTimes,
        growth, staticTypes, usedTypes, stagnant, state.log.takeLast(40)
    )
}

/** Random decks of generated cards mixed with starter cards. */
internal object RgDecks {
    /** A pool of generated cards for one game set. */
    fun pool(seed: Long, base: Library, size: Int): Pair<Library, List<CardDef>> {
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        val gen = RgCardGen(seed, base.master, tokens)
        var lib = base
        val made = ArrayList<CardDef>()
        repeat(size) {
            val c = gen.card(lib)
            made += c
            lib = lib.copy(cards = lib.cards + c)
        }
        RgStats.rejected += gen.rejected
        return lib to made
    }

    /** A deck: [genCount] generated cards (1-3 copies each) plus starter cards up to 30-40. */
    fun deck(rng: kotlin.random.Random, lib: Library, generated: List<CardDef>, genCount: Int, name: String): Deck {
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val ids = ArrayList<String>()
        generated.shuffled(rng).take(genCount).forEach { c -> repeat(rng.nextInt(1, 4)) { ids += c.id } }
        val target = rng.nextInt(30, 41)
        while (ids.size < target) ids += starters[rng.nextInt(starters.size)].id
        // at most 3 copies per id (deck rule)
        val capped = ids.groupBy { it }.flatMap { (_, v) -> v.take(3) }
        val filled = capped.toMutableList()
        while (filled.size < 20) filled += starters[rng.nextInt(starters.size)].id
        return Deck(id = "deck-$name", name = name, cardIds = filled.shuffled(rng))
    }
}

internal object RgStats {
    val rejected = ArrayList<Pair<CardDef, String>>()
}
