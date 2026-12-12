package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.IdentityHashMap
import java.util.Random

/**
 * 生成したカードでの、もっと広い自己対戦（[rg2Play]）。レビュー b3 の2回目（r-engine-generated-2）の道具を、
 * そのまま組の中に入れたもの（[rgPlay] の写しに、確かめることを足してある）。
 *
 * [rgPlay] に足したこと：
 * - CPU（AiController と AiInteraction）が、どちらか一方か両方を受け持つ。
 * - 絞ったデッキ（生成したカード数種を3枚ずつ。同じ組み合わせが何度も出会う）と、長い対戦。
 * - 持ち主：デッキ・手札・墓地・除外ゾーンのカードが、持ち主の領域にある。
 * - 見せたカード：公開の印が付いたカードは、同じ1手の間に「見せた」ログに出ている。見せた領域から動いたら、
 *   印は残っていない（reveal-carried）。
 * - 発動できる一覧（activatableCards）にあったカードの発動が、やめていないのに断られない（listed-but-refused）。
 * - 「カードを発動する」で置いて戻したこと（activate-card-put-back）は、記録だけ（発動できない候補を選んだ）。
 *
 * 1戦は [rg2Game]（組と何戦目か。種は set*1000 + game）、まとめて回すのは [runRg2]。
 */
class Rg2Config(
    val maxTurns: Int = 40,
    val maxActionsPerTurn: Int = 25,
    val hiddenScan: Boolean = false,
    val aiIndices: Set<Int> = emptySet(),
    val cancelChance: Double = 0.3
)

private class Rg2Move(val label: String, val weight: Int, val listed: Boolean, val run: suspend (GameEngine) -> Any?)

/** Routes each player's prompts to the AI when that player is AI-controlled; checks the AI's answers. */
private class AiBoth(
    private val fuzz: FuzzInteraction,
    private val ais: Map<Int, Interaction>
) : Interaction {
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        val ai = ais[playerIndex] ?: return fuzz.chooseCards(playerIndex, prompt, candidates, min, max, info)
        val answer = ai.chooseCards(playerIndex, prompt, candidates, min, max, info)
        fuzz.trace += "    ? AI$playerIndex cards [${info.purpose}${if (info.cancellable) ",cancellable" else ""}] $prompt min=$min max=$max of ${candidates.map { it.card.name }} = ${answer.map { it.card.name }}"
        val distinct = IdentityHashMap<CardInstance, Boolean>().also { m -> answer.forEach { m[it] = true } }.size
        if (answer.size > max || distinct != answer.size || answer.any { a -> candidates.none { it === a } }) {
            fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min max=$max, ${candidates.size} offered, AI answered ${answer.map { it.card.name }}")
        }
        if (answer.size < min && candidates.size >= min) fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min, AI answered only ${answer.size}")
        if (min > candidates.size && !info.cancellable) fuzz.violate("prompt-unsatisfiable", "AI '$prompt' (${info.purpose}) wants min=$min but offers ${candidates.size}")
        val ids = IdentityHashMap<CardInstance, Boolean>()
        candidates.forEach { if (ids.put(it, true) != null) fuzz.violate("prompt-duplicate", "AI '$prompt' lists ${it.card.name} twice") }
        return answer
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        val ai = ais[playerIndex] ?: return fuzz.confirm(playerIndex, prompt, info)
        return ai.confirm(playerIndex, prompt, info).also { fuzz.trace += "    ? AI$playerIndex confirm [${info.purpose}] $prompt = $it" }
    }

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        val ai = ais[playerIndex] ?: return fuzz.chooseOption(playerIndex, prompt, options, info)
        val answer = ai.chooseOption(playerIndex, prompt, options, info)
        if (answer !in options.indices) fuzz.violate("ai-illegal-answer", "'$prompt' ${options.size} options, AI answered $answer")
        return answer
    }

    override suspend fun notify(playerIndex: Int, message: String) {
        if (ais.containsKey(playerIndex)) fuzz.trace += "    ! AI$playerIndex $message" else fuzz.notify(playerIndex, message)
    }

    override fun skipsResponses(playerIndex: Int) = !ais.containsKey(playerIndex) && fuzz.skipsResponses(playerIndex)
}

private object Rg2Probe {
    private val cls = GameEngine::class.java
    private fun field(name: String) = runCatching { cls.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()
    private val fields = listOf(
        "resolvingCards", "activationDepth", "triggerDepth", "responseDepth", "pendingAdvance", "summonReserve",
        "levelContext", "respondingWith", "noResponseFrom", "turnStartDepth", "currentTrigger", "causeKind",
        "negationRequested", "resolvingContinuous", "queryDepth", "locateMemo", "memoOwnContinuous", "memoActiveContinuous",
        "heldCostEvents", "heldCostSignals", "placedToActivate"
    ).associateWith { field(it) }

    fun leftovers(engine: GameEngine): List<String> = fields.mapNotNull { (name, f) ->
        if (f == null) return@mapNotNull null
        val v = f.get(engine)
        val bad = when (name) {
            "resolvingCards", "placedToActivate" -> (v as Collection<*>).isNotEmpty()
            "activationDepth", "triggerDepth", "responseDepth", "turnStartDepth", "queryDepth" -> v != 0
            "pendingAdvance", "summonReserve", "levelContext", "respondingWith", "noResponseFrom", "currentTrigger",
            "locateMemo", "memoOwnContinuous", "memoActiveContinuous", "heldCostEvents", "heldCostSignals" -> v != null
            "causeKind" -> v != EventCause.UNKNOWN
            "negationRequested", "resolvingContinuous" -> v == true
            else -> false
        }
        if (bad) "$name=$v" else null
    }
}

fun rg2Play(seed: Long, library: Library, deckA: Deck, deckB: Deck, cfg: Rg2Config = Rg2Config()): RgResult {
    val rng = Random(seed)
    val state = GameSetup.build(library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
    val fcfg = FuzzConfig(cancelChance = cfg.cancelChance, maxTurns = cfg.maxTurns, maxActionsPerTurn = cfg.maxActionsPerTurn)
    val fuzz = FuzzInteraction(rng, state, fcfg)
    val ais = cfg.aiIndices.associateWith { AiInteraction(state, it) as Interaction }
    val routed = if (ais.isNotEmpty()) AiBoth(fuzz, ais) else null
    val hidden = if (cfg.hiddenScan) RgHiddenWatch(state) else null
    val watched = WatchedInteraction(
        routed ?: fuzz,
        onPrompt = { p, prompt, info ->
            if (state.finished) fuzz.violate("prompt-after-finish", "P$p '$prompt' (${info.purpose}) after the duel ended")
        },
        onNotify = { _, _ -> }
    )
    val inner = hidden?.wrap(watched) ?: watched
    var promptNanos = 0L
    val timed = object : Interaction {
        private inline fun <T> t(block: () -> T): T { val s = System.nanoTime(); try { return block() } finally { promptNanos += System.nanoTime() - s } }
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = t { inner.chooseCards(playerIndex, prompt, candidates, min, max, info) }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = t { inner.confirm(playerIndex, prompt, info) }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = t { inner.chooseOption(playerIndex, prompt, options, info) }
        override suspend fun notify(playerIndex: Int, message: String) = t { inner.notify(playerIndex, message) }
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }

    // ---- reveal bookkeeping ----
    val engineRef = arrayOfNulls<GameEngine>(1)
    /** card -> (player index, zone) where it was last named in a REVEAL log line */
    val revealedAt = IdentityHashMap<CardInstance, Pair<Int, ZoneType>>()
    val revealLoggedThisMove = IdentityHashMap<CardInstance, Boolean>()
    var logLinesThisMove = 0
    val putBacks = ArrayList<String>()
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) {
            logLinesThisMove++
            if (logLinesThisMove == 5000) throw IllegalStateException("runaway: 5000 log lines in one move")
            if (entry.kind == LogKind.REVEAL) entry.cards.forEach { ref ->
                revealLoggedThisMove[ref.card] = true
                state.locationOf(ref.card)?.let { revealedAt[ref.card] = it.player.index to it.zone }
            }
            if (entry.text.contains("元の場所に戻した")) putBacks += entry.text
            if (System.getenv("RP_LOG") != null) fuzz.trace += "      log[${entry.kind}]: ${entry.text} refs=${entry.cards.map { it.card.card.name + it.hiddenFrom }}"
            val t = System.nanoTime()
            hidden?.logged(entry)
            promptNanos += System.nanoTime() - t
        }
        override fun signalled(signal: BoardSignal) {
            val t = System.nanoTime()
            hidden?.signalled(signal)
            promptNanos += System.nanoTime() - t
        }
    }
    val engine = GameEngine(state, timed, kotlin.random.Random(seed * 31 + 7))
    engineRef[0] = engine
    hidden?.engine = engine
    val aiPlayers = cfg.aiIndices.associateWith { AiController(engine, it) }

    val original = IdentityHashMap<CardInstance, Boolean>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { original[it] = true } }
    val ownerOf = IdentityHashMap<CardInstance, Int>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { ownerOf[it] = p.index } }
    val staticTypes = HashSet<String>()
    library.cards.filter { c -> (deckA.cardIds + deckB.cardIds).contains(c.id) || c.isToken }.forEach { RgCoverage.typesIn(it, staticTypes) }
    val usedTypes = HashSet<String>()
    val seenRecords = HashSet<String>()
    val revealBefore = IdentityHashMap<CardInstance, Int>()
    fun snapReveals() {
        revealBefore.clear()
        state.players.forEach { p -> (p.deck + p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished).forEach { revealBefore[it] = it.revealedUntilTurn } }
        revealLoggedThisMove.clear()
    }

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
                    if (ownerOf[c] != null && ownerOf[c] != p.index) fuzz.violate("owner-violated", "$where: P${ownerOf[c]}'s ${c.card.name} is in P${p.index}'s $n")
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
        // reveal checks
        for (p in state.players) for (c in p.deck + p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished) {
            if (c.revealedUntilTurn == -1) continue
            val before = revealBefore[c] ?: -1
            if (before == -1 && revealLoggedThisMove[c] != true) {
                fuzz.violate("revealed-without-reveal", "$where: ${c.card.name} became revealed (${c.revealedUntilTurn}) at P${p.index} without a reveal log line")
            }
            val at = revealedAt[c]
            val zone = state.locationOf(c)?.zone
            if (at != null && zone != null && (at.first != p.index || at.second != zone)) {
                fuzz.violate("reveal-carried", "$where: ${c.card.name} revealed at P${at.first}.${at.second} is still revealed (${c.revealedUntilTurn}) in P${p.index}.$zone")
            }
        }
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
        val left = Rg2Probe.leftovers(engine)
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
        grow("log", state.log.size)
        grow("logEntries", state.logEntries.size)
        grow("signals", state.signals.size)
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
    var cancelsBefore = 0
    try {
        runBlocking {
            snapReveals()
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
                val ai = aiPlayers[me.index]
                if (ai != null) {
                    val turnBefore = state.turn
                    fuzz.beginAttempt("AI turn")
                    snapReveals()
                    promptNanos = 0
                    logLinesThisMove = 0
                    val t = System.nanoTime()
                    ai.playTurn()
                    val ms = (System.nanoTime() - t - promptNanos) / 1e6
                    if (ms > (slowest["ai.playTurn"]?.first ?: -1.0)) slowest["ai.playTurn"] = ms to where()
                    fuzz.endAttempt()
                    actions++
                    checkAtRest("after the AI's turn $turnBefore")
                    if (!state.finished && state.turn == turnBefore) {
                        // the screen would end the turn for it after a failed turn; here it is a stuck turn
                        fuzz.violate("ai-turn-stuck", "turn $turnBefore phase ${state.phase}"); break
                    }
                    if (fuzz.hard > 20) break
                    continue
                }
                val moves = ArrayList<Rg2Move>()
                if (actionsThisTurn >= cfg.maxActionsPerTurn) {
                    moves += Rg2Move("endTurn(forced)", 1, false) { it.endTurnImmediately() }
                } else {
                    query("activatableCards", where) { engine.activatableCards(me) }.forEach { c ->
                        moves += Rg2Move("activate ${c.card.name}#${c.uid.take(4)}", 5, true) { it.activateCard(c, me) }
                    }
                    query("respondableCards(opp)", where) { engine.respondableCards(state.opponentOf(me)) }
                    query("endTurnCheck", where) { engine.endTurnCheck(me) }
                    query("actionableCards", where) { engine.actionableCards(me) }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, false) }) moves += Rg2Move("summon ${c.card.name}#${c.uid.take(4)}", 4, false) { it.normalSummon(c, me, false) }
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, true) }) moves += Rg2Move("setMonster ${c.card.name}#${c.uid.take(4)}", 2, false) { it.normalSummon(c, me, true) }
                    }
                    me.hand.filter { query("canSetSpellTrap", where) { engine.canSetSpellTrap(it, me) } }.forEach { c ->
                        moves += Rg2Move("setST ${c.card.name}#${c.uid.take(4)}", 2, false) { it.setSpellTrap(c, me) }
                    }
                    me.monsters.filter { query("canChangePosition", where) { engine.canChangePosition(it, me) } }.forEach { c ->
                        moves += Rg2Move("changePos ${c.card.name}#${c.uid.take(4)}", 1, false) { it.changePosition(c, me) }
                    }
                    me.monsters.filter { query("canAttack", where) { engine.canAttack(it) } }.forEach { a ->
                        query("attackTargets", where) { engine.attackTargets() }.forEach { t ->
                            query("previewAttack", where) { engine.previewAttack(a, t) }
                            moves += Rg2Move("attack ${a.card.name} -> ${t.card.name}", 4, false) { it.declareAttack(a, t) }
                        }
                        if (engine.canAttackDirectlyWith(a)) moves += Rg2Move("attack ${a.card.name} -> direct", 6, false) { it.declareAttack(a, null) }
                    }
                    if (rng.nextDouble() < 0.03) {
                        val any = (me.hand + me.monsters + me.spellsAndTraps + me.graveyard)
                        if (any.isNotEmpty()) {
                            val c = any[rng.nextInt(any.size)]
                            moves += Rg2Move("activate(unchecked) ${c.card.name}#${c.uid.take(4)}", 3, false) { it.activateCard(c, me) }
                        }
                    }
                    moves += Rg2Move("nextPhase", 5, false) { it.advancePhase() }
                    moves += Rg2Move("endTurn", 2, false) { it.endTurnImmediately() }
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
                snapReveals()
                cancelsBefore = fuzz.stats["cancel"] ?: 0
                val putBacksBefore = putBacks.size
                promptNanos = 0
                logLinesThisMove = 0
                val t0 = System.nanoTime()
                val result = move.run(engine)
                val ms = (System.nanoTime() - t0 - promptNanos) / 1e6
                moveTimes += ms
                val kind = move.label.substringBefore(' ')
                if (ms > (slowest["move.$kind"]?.first ?: -1.0)) slowest["move.$kind"] = ms to "${where()} '${move.label}' log=$logLinesThisMove"
                fuzz.endAttempt()
                val cancelled = (fuzz.stats["cancel"] ?: 0) != cancelsBefore
                if (move.listed && result == false && !cancelled && !state.finished) {
                    fuzz.violate("listed-but-refused", "'${move.label}' was in activatableCards but returned false without a cancel; log: ${state.log.takeLast(4)}")
                }
                if (putBacks.size > putBacksBefore) fuzz.soft("activate-card-put-back", "${state.turn}/${move.label}", "'${move.label}': ${putBacks.last()}")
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

/** Decks for the wider run. */
internal object Rg2Decks {
    /** A focused deck: [distinct] generated cards, three copies each, plus starter cards up to 30. */
    fun focused(rng: kotlin.random.Random, lib: Library, generated: List<CardDef>, distinct: Int, name: String): Deck {
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val ids = ArrayList<String>()
        generated.shuffled(rng).take(distinct).forEach { c -> repeat(3) { ids += c.id } }
        while (ids.size < 30) ids += starters[rng.nextInt(starters.size)].id
        val capped = ids.groupBy { it }.flatMap { (_, v) -> v.take(3) }.toMutableList()
        while (capped.size < 20) capped += starters[rng.nextInt(starters.size)].id
        return Deck(id = "deck-$name", name = name, cardIds = capped.shuffled(rng))
    }
}

/**
 * 広い自己対戦の1戦（組 [set] の [g] 戦目。種は set*1000 + g）。[runRg2] と同じ山・同じ設定で、その1戦だけを行う。
 * 報告の (set, game) や seed から、同じ対戦を再現するのに使う。
 */
internal fun rg2Game(
    set: Long,
    g: Int,
    maxTurns: Int = 40,
    longTurns: Int = 150,
    scanEvery: Int = 3,
    pool: Pair<Library, List<CardDef>> = RgDecks.pool(set, RgCardGen.base(), 40)
): Pair<String, RgResult> {
    val (lib0, made) = pool
    val seed = set * 1000 + g
    val rng = kotlin.random.Random(seed)
    val mode = g % 5
    val focused = mode == 1 || mode == 2 || mode == 4
    val deckA = if (focused) Rg2Decks.focused(rng, lib0, made, rng.nextInt(3, 7), "A$seed") else RgDecks.deck(rng, lib0, made, 14, "A$seed")
    val deckB0 = if (focused) Rg2Decks.focused(rng, lib0, made, rng.nextInt(3, 7), "B$seed") else RgDecks.deck(rng, lib0, made, 14, "B$seed")
    val lib1 = lib0.copy(decks = listOf(deckA, deckB0))
    val scan = scanEvery > 0 && g % scanEvery == 0
    val (lib, dA, dB) = if (scan) {
        val two = twoSided(lib1, deckB0)
        Triple(two.first, deckA, two.third)
    } else Triple(lib1, deckA, deckB0)
    val ais = when (mode) { 1 -> setOf(1); 2 -> setOf(0, 1); 3 -> setOf(0); else -> emptySet() }
    val turns = if (mode == 4) longTurns else maxTurns
    val res = rg2Play(seed, lib, dA, dB, Rg2Config(maxTurns = turns, hiddenScan = scan, aiIndices = ais))
    return "set=$set game=$g mode=$mode scan=$scan ai=$ais" to res
}

/**
 * Runs the wider fuzz. mode per game g:
 *  0: random vs random, mixed decks; 1: random vs CPU, focused decks; 2: CPU vs CPU, focused decks;
 *  3: CPU vs random (CPU first seat), mixed decks; 4: random vs random, focused decks, long game.
 */
internal fun runRg2(firstSet: Long, sets: Int, games: Int, maxTurns: Int, longTurns: Int, scanEvery: Int, out: File?): List<Pair<String, RgResult>> {
    val base = RgCardGen.base()
    val results = ArrayList<Pair<String, RgResult>>()
    val univ = RgCoverage.universe()
    val staticAll = HashSet<String>()
    val usedAll = HashSet<String>()
    val start = System.currentTimeMillis()
    for (set in firstSet until firstSet + sets) {
        val pool = RgDecks.pool(set, base, 40)
        for (g in 0 until games) {
            val (label, res) = rg2Game(set, g, maxTurns, longTurns, scanEvery, pool)
            results += label to res
            staticAll += res.staticTypes
            usedAll += res.usedTypes
        }
    }
    if (out == null) return results
    val elapsed = (System.currentTimeMillis() - start) / 1000
    out.parentFile?.mkdirs()
    out.printWriter().use { w ->
        w.println("games=${results.size} elapsed=${elapsed}s")
        val finished = results.count { it.second.finished }
        w.println("finished=$finished limit=${results.size - finished}")
        w.println("reasons=" + results.groupingBy { it.second.reason?.name ?: "none" }.eachCount())
        w.println("turns: max=${results.maxOf { it.second.turns }} mean=${results.map { it.second.turns }.average()}")
        val stagnant = results.filter { !it.second.finished && it.second.stagnantTurns >= 6 }
        w.println("stagnant-at-limit=${stagnant.size}: " + stagnant.take(20).joinToString { "${it.second.seed}(${it.second.stagnantTurns})" })
        val kinds = results.flatMap { (k, r) -> r.violations.map { it.kind to (k + " seed=" + r.seed) } }
        w.println("== violations by kind")
        kinds.groupBy { it.first }.forEach { (kind, list) -> w.println("$kind: ${list.size} in ${list.map { it.second }.distinct().size} games, e.g. ${list.map { it.second }.distinct().take(8)}") }
        w.println("== slowest calls (ms)")
        val slow = HashMap<String, Pair<Double, String>>()
        results.forEach { (_, r) -> r.slowest.forEach { (k, v) -> if (v.first > (slow[k]?.first ?: -1.0)) slow[k] = v } }
        slow.entries.sortedByDescending { it.value.first }.forEach { w.println("${it.key}: %.1f at ${it.value.second}".format(it.value.first)) }
        val moves = results.flatMap { it.second.moveTimes }.sorted()
        val queries = results.flatMap { it.second.queryTimes }.sorted()
        fun p(list: List<Double>, q: Double) = if (list.isEmpty()) 0.0 else list[((list.size - 1) * q).toInt()]
        w.println("moves n=${moves.size} p50=%.2f p99=%.2f p999=%.2f max=%.2f over50=${moves.count { it > 50 }}".format(p(moves, .5), p(moves, .99), p(moves, .999), moves.lastOrNull() ?: 0.0))
        w.println("queries n=${queries.size} p50=%.3f p99=%.2f p999=%.2f max=%.2f over50=${queries.count { it > 50 }}".format(p(queries, .5), p(queries, .99), p(queries, .999), queries.lastOrNull() ?: 0.0))
        w.println("== growth (max over games)")
        val growth = HashMap<String, Int>()
        results.forEach { (_, r) -> r.growth.forEach { (k, v) -> if (v > (growth[k] ?: Int.MIN_VALUE)) growth[k] = v } }
        growth.toSortedMap().forEach { (k, v) -> w.println("$k: $v") }
        w.println("== coverage")
        val typeUniv = univ.filter { it.startsWith("type:") }
        w.println("types in decks: ${typeUniv.count { it in staticAll }}/${typeUniv.size}; missing ${typeUniv.filter { it !in staticAll }}")
        w.println("types in activated/in-force clauses: ${typeUniv.count { it in usedAll }}/${typeUniv.size}; missing ${typeUniv.filter { it !in usedAll }}")
        val enumUniv = univ.filter { !it.startsWith("type:") }
        w.println("enum values in decks: ${enumUniv.count { it in staticAll }}/${enumUniv.size}; missing ${enumUniv.filter { it !in staticAll }}")
        w.println("enum values in activated clauses: ${enumUniv.count { it in usedAll }}/${enumUniv.size}; missing ${enumUniv.filter { it !in usedAll }}")
        w.println("events fired: ${usedAll.filter { it.startsWith("fired:") }.sorted()}")
        w.println("== failures")
        for ((k, r) in results.filter { it.second.violations.isNotEmpty() }) {
            w.println("-- $k seed=${r.seed} turns=${r.turns} actions=${r.actions} finished=${r.finished}")
            r.violations.distinctBy { it.kind }.forEach { w.println("   ${it.kind}: ${it.detail.take(600)}") }
            val first = r.violations.first().kind
            val at = r.trace.indexOfFirst { it.startsWith("!! VIOLATION $first") }.coerceAtLeast(0)
            r.trace.subList(maxOf(0, at - 30), minOf(r.trace.size, at + 1)).forEach { w.println("   | $it") }
        }
    }
    return results
}
