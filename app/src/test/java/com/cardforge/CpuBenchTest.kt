package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import java.io.File
import java.util.IdentityHashMap
import java.util.Random

/**
 * CPU の対戦の記録（レビュー b6 の r-cpu-play が作ったものを、テストに移したもの）。本物の画面と同じ道筋（DuelController、
 * CPU は席 1 で startAiTurn から始める）でデュエルを最後まで打ち、CPU の打ち方を数える。席 0 を打つのは次のどれか：
 *  - CPU：同じ AiController / AiInteraction（`act` とコントローラの問い合わせを通す）
 *  - OLD：0a9aea8 の CPU（このファイルの下の [OldAiController] / [OldAiInteraction]。新旧を比べるため）
 *  - SUMMON：いちばん強いモンスターを召喚し、全部で攻撃する（直接攻撃できればそれ、できなければいちばん弱そうな相手）。
 *    問い合わせには最小の答え（応答しない、「〜できる」は断る）
 *  - RANDOM：出せる手からでたらめに1つ、問い合わせにもでたらめに答える（CtrlFuzz と同じ。降参はしない）
 *
 * 席は入れ替えて打つ：2k 番と 2k+1 番のデュエルは同じ2つのデッキを席を入れ替えて使い、先手も交互にする。
 * テストの中では [CpuBenchTest.seeded bench] が少ない数で数字を確かめる。大きく回すときは：
 * CPU_BENCH=1 CPU_OPP=cpu|old|summon|random CPU_DECKS=starter|gen CPU_GAMES=1000 CPU_FIRST=300001 CPU_OUT=… \
 *   ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.CpuBenchTest' --rerun
 */
enum class BenchOpp { CPU, OLD, SUMMON, RANDOM }

class BenchStats {
    val c = sortedMapOf<String, Long>()
    fun inc(key: String, by: Long = 1) { c[key] = (c[key] ?: 0) + by }
    val turnMillis = ArrayList<Long>()
    val promptMicros = ArrayList<Long>()
    val examples = LinkedHashMap<String, MutableList<String>>()
    fun ex(key: String, s: String) { val l = examples.getOrPut(key) { ArrayList() }; if (l.size < (if (key.startsWith("missed clean") || key.startsWith("cpu did not")) 40 else 6)) l += s }
    /** seat -> kind -> [held, activated] over (game, generated card) pairs. */
    val coverage = Array(2) { HashMap<String, IntArray>() }
    /** 席 1 の CPU の判断ごとの手間（ターンの手と問い合わせ）。 */
    internal val decisions = ArrayList<CpuDecisionWork>()
}

private object BenchReflect {
    val engineInteraction = GameEngine::class.java.getDeclaredField("interaction").also { it.isAccessible = true }
    val random = GameEngine::class.java.getDeclaredField("random").also { it.isAccessible = true }
    val aiController = DuelController::class.java.getDeclaredField("aiController").also { it.isAccessible = true }
}

/** Wraps the CPU's AiInteraction to record every answer. */
private class RecordingAi(
    private val inner: Interaction,
    private val state: GameState,
    private val engine: () -> GameEngine,
    private val st: BenchStats,
    private val tag: () -> String
) : Interaction {
    private val me = 1
    private fun owner(c: CardInstance) = state.ownerIndexOf(c)
    private fun known(c: CardInstance) = state.mayKnow(c, me)
    private fun atk(c: CardInstance) = if (known(c)) c.atkValue else -1

    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        val t0 = System.nanoTime()
        val answer = inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        st.promptMicros += (System.nanoTime() - t0) / 1000
        val p = info.purpose.name
        st.inc("prompt.$p")
        val ownCands = candidates.filter { owner(it) == me }
        val oppCands = candidates.filter { owner(it) != me }
        val src = info.subject ?: state.activating.lastOrNull()
        fun names(l: List<CardInstance>) = l.joinToString(",") { (if (known(it)) it.card.name else "?") + "(" + (if (known(it)) "${it.atkValue}/${it.defValue}" else "?") + ")P${owner(it)}" }
        val line = "${tag()} '$prompt' src=${src?.card?.name} cands=[${names(candidates)}] -> [${names(answer)}]"
        when (info.purpose) {
            PromptPurpose.RESPONSE -> {
                st.inc("resp.offered")
                if (answer.isNotEmpty()) {
                    st.inc("resp.answered")
                    val card = answer.first()
                    val negates = engine().effectOf(card)?.clauses?.any { cl -> cl.actions.any { it is NegateAction } || cl.branches.any { b -> b.actions.any { it is NegateAction } } } == true
                    val trig = info.trigger
                    st.inc("resp.answered.${trig?.kind}")
                    if (negates) {
                        st.inc("resp.negate.${trig?.kind}")
                        val subj = trig?.card
                        if (trig?.kind == PromptTriggerKind.SUMMON && subj != null && subj.card.atk < 1500) {
                            st.inc("resp.negate.weakSummon(<1500)"); st.ex("negate on weak summon", line + " trig=${trig.summary}")
                        }
                        if (trig?.kind == PromptTriggerKind.ACTIVATION && subj != null) {
                            val acts = engine().effectOf(subj)?.clauses?.flatMap { it.actions + it.branches.flatMap { b -> b.actions } }.orEmpty()
                            if (acts.isNotEmpty() && acts.all { it is RecoverAction || it is DrawAction }) {
                                st.inc("resp.negate.recoverOrDrawOnly"); st.ex("negate on recover/draw", line + " trig=${trig.summary}")
                            }
                        }
                    }
                }
            }
            PromptPurpose.PHASE_ACTIVATION -> { st.inc("phase.offered"); if (answer.isNotEmpty()) st.inc("phase.answered") }
            PromptPurpose.TRIBUTE -> {
                val summoned = src
                if (summoned != null) {
                    val lost = answer.sumOf { it.atkValue }
                    if (lost >= summoned.card.atk) { st.inc("tribute.lostMoreAtkThanGained"); st.ex("tribute loss", line + " summoning ${summoned.card.name}(${summoned.card.atk})") }
                    if (answer.any { a -> a.atkValue >= summoned.card.atk }) { st.inc("tribute.aTributeAtLeastAsStrongAsSummoned"); st.ex("tribute at least as strong", line + " summoning ${summoned.card.name}(${summoned.card.atk})") }
                }
            }
            PromptPurpose.COST -> {
                st.inc("cost.cards", answer.size.toLong())
                if (answer.any { owner(it) == me && state.locationOf(it)?.zone == ZoneType.MONSTER_ZONE }) st.inc("cost.ownFieldMonster")
            }
            PromptPurpose.HAND_LIMIT -> st.inc("handLimit.discarded", answer.size.toLong())
            PromptPurpose.GENERAL, PromptPurpose.SUMMON_TARGET -> classifyTarget(prompt, candidates, ownCands, oppCands, answer, src, line)
            else -> {}
        }
        return answer
    }

    private fun classifyTarget(prompt: String, cands: List<CardInstance>, own: List<CardInstance>, opp: List<CardInstance>, answer: List<CardInstance>, src: CardInstance?, line: String) {
        val removal = listOf("破壊する", "除外する", "墓地へ送る", "デッキに戻す").firstOrNull { prompt.startsWith(it) }
        val ownField = { c: CardInstance -> owner(c) == me && state.locationOf(c)?.zone.let { it == ZoneType.MONSTER_ZONE || it == ZoneType.SPELL_TRAP_ZONE } }
        if (removal != null) {
            st.inc("target.removal")
            val hitOwn = answer.filter(ownField)
            if (hitOwn.isNotEmpty()) {
                if (opp.any { state.locationOf(it)?.zone == ZoneType.MONSTER_ZONE || state.locationOf(it)?.zone == ZoneType.SPELL_TRAP_ZONE }) {
                    st.inc("target.removal.ownFieldWhileOppFieldOffered"); st.ex("removal on own while opp offered", line)
                } else {
                    st.inc("target.removal.ownFieldOnly"); st.ex("removal on own field card", line)
                }
                if (hitOwn.any { it.card.kind == CardKind.MONSTER && it.atkValue >= 1500 }) st.inc("target.removal.ownMonsterAtk1500+")
            }
        }
        if (prompt.startsWith("特殊召喚する")) {
            st.inc("target.ssummon")
            val choices = own.filter { known(it) }
            val best = choices.maxOfOrNull { it.card.atk } ?: -1
            val picked = answer.firstOrNull()
            if (picked != null && choices.map { it.card.atk }.distinct().size > 1) {
                st.inc("target.ssummon.hadChoice")
                if (picked.card.atk < best) { st.inc("target.ssummon.notStrongest"); st.inc("target.ssummon.atkGap", (best - picked.card.atk).toLong()); st.ex("special summon not the strongest", line) }
                if (picked.card.atk == choices.minOf { it.card.atk }) st.inc("target.ssummon.weakest")
            }
        }
        if (prompt.startsWith("手札に加える")) {
            st.inc("target.toHand")
            val choices = own.filter { known(it) && state.locationOf(it)?.zone.let { z -> z == ZoneType.DECK || z == ZoneType.GRAVEYARD || z == ZoneType.BANISHED } }
            val monsters = choices.filter { it.card.kind == CardKind.MONSTER }
            val picked = answer.firstOrNull()
            if (picked != null && monsters.map { it.card.atk }.distinct().size > 1 && picked.card.kind == CardKind.MONSTER && choices.all { it.card.kind == CardKind.MONSTER }) {
                st.inc("target.toHand.monsterChoice")
                if (picked.card.atk == monsters.minOf { it.card.atk }) { st.inc("target.toHand.weakestMonster"); st.ex("search weakest monster", line) }
            }
            if (answer.any { owner(it) != me }) st.inc("target.toHand.opponentCard")
            if (answer.any(ownField)) st.inc("target.toHand.ownFieldCard")
        }
        if (prompt.startsWith("効果の対象")) {
            val deltas = src?.let { engine().effectOf(it) }?.clauses?.flatMap { cl -> (cl.actions + cl.branches.flatMap { it.actions }) }
                ?.filterIsInstance<ModifyStatAction>()?.mapNotNull { (it.amountSpec as? FixedValue)?.value }.orEmpty()
            if (deltas.isNotEmpty()) {
                st.inc("target.stat")
                if (deltas.all { it > 0 } && answer.any { owner(it) != me }) {
                    st.inc("target.stat.buffedOpponent"); st.ex("buffed opponent", line)
                    if (own.isNotEmpty()) st.inc("target.stat.buffedOpponentWhileOwnOffered")
                }
                if (deltas.all { it < 0 } && answer.any { owner(it) == me }) {
                    st.inc("target.stat.debuffedSelf"); st.ex("debuffed own", line)
                    if (opp.isNotEmpty()) st.inc("target.stat.debuffedSelfWhileOppOffered")
                }
                if (deltas.all { it > 0 } && answer.all { owner(it) == me } && own.size > 1) {
                    st.inc("target.stat.buffOwnChoice")
                    if (answer.first().atkValue == own.minOf { it.atkValue } && own.map { it.atkValue }.distinct().size > 1) st.inc("target.stat.buffOwnWeakest")
                }
            }
        }
        if (prompt.startsWith("耐性を与える")) {
            st.inc("target.protect"); if (answer.any { owner(it) != me }) { st.inc("target.protect.opponent"); st.ex("protected opponent", line) }
        }
        if (prompt.startsWith("攻撃を封じる")) {
            st.inc("target.lock"); if (answer.any { owner(it) == me }) { st.inc("target.lock.own"); if (opp.isNotEmpty()) st.inc("target.lock.ownWhileOppOffered") }
        }
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        val a = inner.confirm(playerIndex, prompt, info)
        st.inc("confirm.${info.purpose}.${a}")
        return a
    }
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        val a = inner.chooseOption(playerIndex, prompt, options, info)
        st.inc("option.${info.purpose}")
        st.inc("option.${info.purpose}.n${options.size}.pick$a")
        if (info.purpose == PromptPurpose.CHOOSE_POSITION) {
            val s = info.subject
            val label = options.getOrNull(a) ?: "?"
            if (s != null) {
                if (label == Position.ATTACK.label && s.card.def > s.card.atk + 500) { st.inc("position.attackForWall"); st.ex("attack position for a wall", "${tag()} ${s.card.name} ${s.card.atk}/${s.card.def} options=$options") }
                if (label == Position.FACE_DOWN_DEFENSE.label && s.card.atk >= 1500) { st.inc("position.faceDownForBeater"); st.ex("face-down for a beater", "${tag()} ${s.card.name} ${s.card.atk}/${s.card.def} options=$options") }
            }
        }
        return a
    }
    override suspend fun notify(playerIndex: Int, message: String) = inner.notify(playerIndex, message)
    override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
}

class BenchResult(val winner: Int?, val turns: Int, val reason: String, val cpuTurns: Int)

/** Lower bound of the damage the CPU's seat [p] can deal this turn on an empty opposing field (what it knows: its own cards). */
private fun emptyBoardPotential(engine: GameEngine, state: GameState, p: PlayerState, includeSwitch: Boolean): Int {
    var sum = 0
    for (m in p.monsters) {
        if (engine.isAttackLocked(m) || !engine.allowed(p, RestrictionKind.ATTACK, m) || !engine.allowed(p, RestrictionKind.DIRECT_ATTACK, m)) continue
        if (!engine.allowed(p, RestrictionKind.DEAL_BATTLE_DAMAGE, m)) continue
        if (!m.faceDown && m.position == Position.ATTACK) sum += engine.atkOf(m)
        else if (includeSwitch && m.summonedOnTurn != state.turn && !m.positionChangedThisTurn &&
            engine.allowed(p, RestrictionKind.CHANGE_POSITION, m)) sum += if (m.faceDown) m.card.atk else engine.atkOf(m)
    }
    if (!p.normalSummonUsed && p.monsterZones.any { it == null }) {
        sum += p.hand.filter { it.card.kind == CardKind.MONSTER && it.card.tributesRequired == 0 && !it.card.cannotNormalSummon &&
            engine.summonAllowed(it, p, SummonKind.NORMAL) }.maxOfOrNull { it.card.atk } ?: 0
    }
    return sum
}

fun benchGame(seed: Long, lib: Library, deck0: Deck, deck1: Deck, opp: BenchOpp, st: BenchStats, maxTurns: Int = 60): BenchResult {
    val rng = Random(seed)
    val first = ((seed / 2) % 2).toInt()
    val c = DuelController(lib.copy(decks = listOf(deck0, deck1)), DuelConfig(deck0.id, deck1.id, "A", "B", versusAi = true, firstPlayer = first))
    c.aiPauseScale = 1_000_000f
    val state = c.state
    val engine = c.engine
    BenchReflect.random.set(engine, kotlin.random.Random(seed * 31 + 7))
    state.players.forEach { p ->
        val all = (p.hand + p.deck).sortedBy { it.card.name }.toMutableList()
        p.hand.clear(); p.deck.clear()
        p.deck.addAll(all.shuffled(Random(seed * 7 + p.index)))
        repeat(5) { p.hand.add(p.deck.removeAt(0)) }
    }
    // Wrap the CPU's answers.
    val routing = BenchReflect.engineInteraction.get(engine)
    val aiField = routing.javaClass.getDeclaredField("ai").also { it.isAccessible = true }
    val tagNow = { "seed=$seed T${state.turn} ${state.phase}" }
    val cpuAnswers = aiField.get(routing) as AiInteraction
    aiField.set(routing, RecordingAi(cpuAnswers, state, { engine }, st, tagNow))
    val cpuTurns = BenchReflect.aiController.get(c) as AiController

    val cpu = state.players[1]
    val you = state.players[0]
    // Activation log, per seat: generated card ids activated.
    val activated = Array(2) { HashSet<String>() }
    val held = Array(2) { HashSet<String>() }
    val activatedClauses = Array(2) { HashSet<String>() }
    val cpuFieldAtActivation = java.util.Collections.newSetFromMap(IdentityHashMap<CardInstance, Boolean>())
    var cpuActivationsThisTurn = 0
    var cpuFailedThisTurn = 0
    var cpuSetMonsterThisTurn = 0
    var tributesAtStart = 0L
    var unusedAtMain2 = false
    var ownRemovedAtStart = 0L
    var phaseSkippedByCpu = false
    val tracing = System.getenv("CPU_TRACE")?.split(",")?.mapNotNull { it.trim().toLongOrNull() }?.contains(seed) == true
    val fullLog = ArrayList<String>()
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) {
            if (tracing) fullLog += "[T${entry.turn} ${state.phase}] " + entry.text + "   | CPU hand=" + state.players[1].hand.map { it.card.name } + " field=" + state.players[1].monsters.map { it.card.name + "/" + it.displayPosition.short }
            if (entry.text.startsWith("処理中に問題が起きたため")) { st.inc("controller.exception"); st.ex("exception", "seed=$seed ${entry.text}") }
            if (entry.kind == LogKind.ACTIVATE && entry.actor != null) {
                val card = entry.cards.firstOrNull()?.card
                if (entry.text.contains("を発動。")) {
                    if (card != null) {
                        activated[entry.actor].add(card.card.id)
                        val m = Regex("」の(.)を発動。").find(entry.text)
                        val idx = m?.let { "①②③④⑤⑥⑦⑧⑨⑩".indexOf(it.groupValues[1]) } ?: -1
                        activatedClauses[entry.actor].add(card.card.id + "#" + idx)
                    }
                    if (entry.actor == 1) {
                        cpuActivationsThisTurn++
                        if (state.turnPlayerIndex == 1) { cpuFieldAtActivation.clear(); cpuFieldAtActivation.addAll(state.players[1].monsters) }
                        if (card != null && !card.card.id.startsWith("rg-")) st.inc("act.${card.card.name}")
                        if (card?.card?.name == "累なる怨嗟" && state.players[1].graveyard.none { it.card.kind == CardKind.MONSTER }) st.inc("act.累なる怨嗟.forZero")
                    }
                } else if (entry.text.contains("発動できなかった") && entry.actor == 1) cpuFailedThisTurn++
            }
            if (entry.actor == 1 && entry.text.contains("発動をやめた")) cpuFailedThisTurn++
            if (state.turnPlayerIndex == 1 && state.phase == Phase.MAIN1 && entry.kind == LogKind.PHASE && entry.actor == 1 && entry.text.startsWith("この効果の処理のあと") &&
                (entry.text.contains("スキップ") || entry.text.contains("ターンを終了") || entry.text.contains("エンドフェイズ"))) {
                if (!phaseSkippedByCpu) { st.inc("cpu.ownTurnPhaseSkippedOrEndedByOwnEffect"); st.ex("cpu skipped/ended its own phase", "seed=$seed T${state.turn} ${state.phase} ${entry.text} by ${state.activating.map { it.card.name }}") }
                phaseSkippedByCpu = true
            }
            if (entry.actor == 1 && entry.kind == LogKind.SET && entry.text.contains("モンスター")) cpuSetMonsterThisTurn++
            if (entry.actor == 1 && entry.kind == LogKind.SET && !entry.text.contains("モンスター")) {
                val set = entry.cards.firstOrNull()?.card
                val fx = set?.card?.effect
                if (set != null && set.card.kind == CardKind.SPELL && fx != null && fx.clauses.isNotEmpty() &&
                    fx.clauses.indices.all { i -> fx.locationsFor(i).let { it.isNotEmpty() && ActivationLocation.FIELD !in it } }) {
                    st.inc("cpu.setSpellUsableOnlyElsewhere"); st.ex("set a spell that cannot be activated from the field", "seed=$seed T${state.turn} ${set.card.name} locations=${fx.clauses.indices.map { fx.locationsFor(it) }}")
                }
            }
        }
        override fun signalled(signal: BoardSignal) {
            if (signal.kind in setOf(BoardSignalKind.DESTROYED, BoardSignalKind.SENT_TO_GRAVEYARD, BoardSignalKind.BANISHED, BoardSignalKind.RETURNED, BoardSignalKind.VANISHED) &&
                state.turnPlayerIndex == 1 && state.phase != Phase.BATTLE && signal.card != null && signal.card in cpuFieldAtActivation &&
                state.activating.any { state.ownerIndexOf(it) == 1 || it.ownerIndex == 1 }) {
                st.inc("cpu.ownMonsterRemovedByOwnActivation")
                st.ex("own monster removed by its own activation", "seed=$seed T${state.turn} ${signal.kind} ${signal.card.card.name}(${signal.card.card.atk}) while resolving ${state.activating.map { it.card.name }}")
            }
            val b = signal.battle ?: return
            if (signal.kind != BoardSignalKind.STRIKE) return
            if (b.attackerPlayer == 1) {
                st.inc("cpu.attack.${b.outcome}")
                val bad = b.outcome == BattleOutcome.DEFENDER_WINS || b.outcome == BattleOutcome.BLOCKED
                if (bad) st.ex("cpu attack lost", "seed=$seed T${state.turn} ${b.attacker.card.name}(${b.attack}) vs ${b.defender?.card?.name}(${b.defense}) inDef=${b.defenderInDefense} ${b.outcome}")
            } else st.inc("opp.attack.${b.outcome}")
        }
    }

    // What the CPU's seat sees at each start of its turn and at its MAIN2.
    var turnStart = 0L
    var startLife = 0
    var lethalSimple = false
    var lethalSwitch = false
    var oppSetAtStart = 0
    var main2Seen = -1
    var cpuTurnCount = 0

    fun noteHeld(seat: Int) {
        val p = state.players[seat]
        (p.hand + p.monsters + p.spellsAndTraps + p.graveyard).forEach { if (it.card.id.startsWith("rg-")) held[seat].add(it.card.id) }
    }

    fun main2Snapshot() {
        if (state.finished || state.turnPlayerIndex != 1 || state.phase != Phase.MAIN2 || main2Seen == state.turn) return
        main2Seen = state.turn
        st.inc("cpu.main2.turns")
        val playable = engine.activatableCards(cpu).filter { it.card.kind != CardKind.TRAP }
        unusedAtMain2 = playable.isNotEmpty()
        if (playable.isNotEmpty()) { st.inc("cpu.main2.unusedActivatable.turns"); st.inc("cpu.main2.unusedActivatable.cards", playable.size.toLong()); st.ex("unused activatable at MAIN2", "seed=$seed T${state.turn} ${playable.map { it.card.name }}") }
        val summonable = cpu.hand.filter { it.card.kind == CardKind.MONSTER && (engine.canNormalSummon(it, cpu, false) || engine.canNormalSummon(it, cpu, true)) }
        if (summonable.isNotEmpty()) { st.inc("cpu.main2.unusedSummon.turns"); st.ex("could still summon at MAIN2", "seed=$seed T${state.turn} ${summonable.map { "${it.card.name}(${it.card.atk})" }} field=${cpu.monsters.size}") }
        val stuck = cpu.monsters.filter { (it.faceDown || it.position == Position.DEFENSE) && engine.canChangePosition(it, cpu) }
        if (stuck.isNotEmpty()) {
            st.inc("cpu.main2.changeablePositionLeft.turns")
            if (!you.hasMonsters && stuck.any { (if (it.faceDown) it.card.atk else engine.atkOf(it)) > 0 }) { st.inc("cpu.main2.defenderCouldHaveHitEmptyBoard.turns"); st.ex("defender could have attacked an empty board", "seed=$seed T${state.turn} ${stuck.map { "${it.card.name}(${it.card.atk}/${it.card.def}) ${it.displayPosition}" }} youLP=${you.life}") }
        }
        // Left open: face-up attack-position monsters weaker than a face-up attack-position monster of the opponent.
        val threat = you.monsters.filter { !it.faceDown && it.position == Position.ATTACK }.maxOfOrNull { engine.atkOf(it) }
        if (threat != null) {
            val open = cpu.monsters.filter { !it.faceDown && it.position == Position.ATTACK && engine.atkOf(it) < threat }
            if (open.isNotEmpty()) {
                st.inc("cpu.main2.openToStrongerAttacker.turns")
                st.inc("cpu.main2.openToStrongerAttacker.monsters", open.size.toLong())
                val couldGuard = open.filter { engine.canChangePosition(it, cpu) }
                if (couldGuard.isNotEmpty()) st.inc("cpu.main2.openButCouldSwitchToDefence.turns")
                val freshly = open.filter { it.summonedOnTurn == state.turn }
                if (freshly.isNotEmpty()) {
                    st.inc("cpu.main2.summonedThisTurnIntoStronger.turns")
                    // Monsters without an effect that needs the summon (a "summoned" trigger): nothing gained by summoning face-up.
                    val pure = freshly.filter { m -> m.card.effect?.clauses?.indices?.none { i -> m.card.effect!!.triggersFor(i).any { it.event == GameEventType.SUMMONED || it.event == GameEventType.NORMAL_SUMMONED } } ?: true }
                    if (pure.isNotEmpty()) { st.inc("cpu.main2.summonedThisTurnIntoStronger.noSummonTrigger.turns"); st.ex("summoned into a stronger attacker (no summon trigger)", "seed=$seed T${state.turn} ${pure.map { "${it.card.name}(${engine.atkOf(it)}/${it.card.def})" }} vs $threat; could set=${pure.any { it.card.def >= threat }}") }
                    if (pure.any { it.card.def >= threat }) st.inc("cpu.main2.summonedThisTurnIntoStronger.setWouldHaveBlocked.turns")
                }
            }
        }
        // Monsters in attack position that did not attack this turn (held back or never offered).
        val idleAttackers = cpu.monsters.filter { !it.faceDown && it.position == Position.ATTACK && !it.hasAttacked && state.turn > 1 &&
            !engine.isAttackLocked(it) && engine.allowed(cpu, RestrictionKind.ATTACK, it) && engine.allowed(cpu, RestrictionKind.DIRECT_ATTACK, it) }
        if (idleAttackers.isNotEmpty()) {
            st.inc("cpu.main2.attackerDidNotAttack.turns")
            if (!you.hasMonsters) { st.inc("cpu.main2.attackerDidNotAttack.emptyBoard.turns"); st.ex("attacker idle on empty board", "seed=$seed T${state.turn} ${idleAttackers.map { it.card.name }}") }
            val idleDirect = idleAttackers.filter { it.card.selfPermissions.contains(PermissionKind.DIRECT_ATTACK) }
            if (idleDirect.isNotEmpty()) {
                st.inc("cpu.main2.directAttackerIdle.turns")
                st.ex("direct attacker idle", "seed=$seed T${state.turn} " + idleDirect.joinToString { m ->
                    "${m.card.name} atk=${engine.atkOf(m)} summoned=${m.summonedOnTurn} canDirect=${engine.canAttackDirectlyWith(m)} " +
                        "deal=${engine.allowed(cpu, RestrictionKind.DEAL_BATTLE_DAMAGE, m)}"
                })
            }
        }
        val setMonsters = cpu.monsters.filter { it.faceDown && it.summonedOnTurn == state.turn }
        if (setMonsters.isNotEmpty() && !you.hasMonsters) { st.inc("cpu.main2.setOntoEmptyBoard.turns"); st.ex("set a monster onto an empty board", "seed=$seed T${state.turn} ${setMonsters.map { "${it.card.name}(${it.card.atk}/${it.card.def})" }} youLP=${you.life}") }
    }

    c.awaitPresentation = { main2Snapshot() }

    fun endCpuTurn(turn: Int) {
        val ms = (System.nanoTime() - turnStart) / 1_000_000
        st.turnMillis += ms
        if (ms > 5000) st.ex("slow cpu turn", "seed=$seed T$turn ${ms}ms")
        val won = state.finished && state.winnerIndex == 1
        val why = buildList {
            if ((st.c["prompt.TRIBUTE"] ?: 0) > tributesAtStart) add("tributed")
            if (cpuSetMonsterThisTurn > 0) add("setMonster")
            if (unusedAtMain2) add("unusedActivatable")
            if ((st.c["cpu.ownMonsterRemovedByOwnActivation"] ?: 0) > ownRemovedAtStart) add("ownMonsterRemovedByOwnActivation")
            if (phaseSkippedByCpu) add("cpuSkippedOrEndedOwnPhase")
        }.ifEmpty { listOf("other") }.joinToString("+")
        if (lethalSimple && !won && oppSetAtStart == 0) st.inc("lethal.simple.missed.clean.cause.$why")
        if (lethalSwitch && !lethalSimple && !won && oppSetAtStart == 0) st.inc("lethal.switch.missed.clean.cause.$why")
        if (lethalSimple) { st.inc("lethal.simple.available"); if (!won) { st.inc("lethal.simple.missed"); if (oppSetAtStart == 0) { st.inc("lethal.simple.missed.noOppSetCards"); st.ex("missed clean lethal (simple)", "seed=$seed T$turn youLP=$startLife $why") }; st.ex("missed simple lethal", "seed=$seed T$turn youLP=$startLife") } }
        if (lethalSwitch && !lethalSimple) { st.inc("lethal.switch.available"); if (!won) { st.inc("lethal.switch.missed"); if (oppSetAtStart == 0) { st.inc("lethal.switch.missed.noOppSetCards"); st.ex("missed clean lethal (switch)", "seed=$seed T$turn youLP=$startLife") }; st.ex("missed lethal by switching position", "seed=$seed T$turn youLP=$startLife") } }
        st.inc("cpu.activations", cpuActivationsThisTurn.toLong())
        st.inc("cpu.failedActivations", cpuFailedThisTurn.toLong())
        if (cpuActivationsThisTurn >= 4) st.inc("cpu.turnsWith4Activations")
    }

    val ai0: Interaction = if (opp == BenchOpp.OLD) OldAiInteraction(state, 0) else AiInteraction(state, 0)
    var lastKey = -1 to -1
    var cpuTurnOpen = -1
    var idle = 0
    runBlocking {
        c.attach(this)
        var steps = 0
        while (!state.finished && state.turn <= maxTurns) {
            if (++steps > 300_000) { st.inc("driver.noProgress"); break }
            val key = state.turn to state.turnPlayerIndex
            if (key != lastKey) {
                if (cpuTurnOpen >= 0) { endCpuTurn(cpuTurnOpen); cpuTurnOpen = -1 }
                lastKey = key
                noteHeld(state.turnPlayerIndex)
                if (state.turnPlayerIndex == 1) {
                    cpuTurnCount++
                    cpuTurnOpen = state.turn
                    turnStart = System.nanoTime()
                    startLife = you.life
                    oppSetAtStart = you.spellsAndTraps.size
                    val canBattle = state.turn > 1
                    lethalSimple = canBattle && !you.hasMonsters && emptyBoardPotential(engine, state, cpu, includeSwitch = false) >= you.life
                    lethalSwitch = canBattle && !you.hasMonsters && emptyBoardPotential(engine, state, cpu, includeSwitch = true) >= you.life
                    cpuActivationsThisTurn = 0; cpuFailedThisTurn = 0; cpuSetMonsterThisTurn = 0; unusedAtMain2 = false
                    tributesAtStart = st.c["prompt.TRIBUTE"] ?: 0
                    ownRemovedAtStart = st.c["cpu.ownMonsterRemovedByOwnActivation"] ?: 0
                    phaseSkippedByCpu = false
                    c.startAiTurn()
                }
            }
            yield()
            val prompt = c.pendingPrompt
            if (prompt != null) {
                if (prompt.playerIndex == 1) { st.inc("driver.promptForCpu"); break }
                when (opp) {
                    BenchOpp.CPU, BenchOpp.OLD -> when (prompt) {
                        is DuelPrompt.CardSelection -> c.resolveSelection(ai0.chooseCards(0, prompt.message, prompt.candidates, prompt.min, prompt.max, prompt.info), prompt)
                        is DuelPrompt.Confirm -> c.resolveConfirm(ai0.confirm(0, prompt.message, prompt.info), prompt)
                        is DuelPrompt.Options -> c.resolveOption(ai0.chooseOption(0, prompt.message, prompt.options, prompt.info).coerceIn(prompt.options.indices), prompt)
                    }
                    BenchOpp.SUMMON -> when (prompt) {
                        is DuelPrompt.CardSelection -> c.resolveSelection(if (prompt.min == 0) emptyList() else prompt.candidates.sortedBy { it.atkValue }.take(prompt.min), prompt)
                        is DuelPrompt.Confirm -> c.resolveConfirm(false, prompt)
                        is DuelPrompt.Options -> c.resolveOption(0, prompt)
                    }
                    BenchOpp.RANDOM -> when (prompt) {
                        is DuelPrompt.CardSelection -> {
                            val upper = minOf(prompt.max, prompt.candidates.size)
                            val n = if (upper <= prompt.min) prompt.min else prompt.min + rng.nextInt(upper - prompt.min + 1)
                            c.resolveSelection(prompt.candidates.shuffled(rng).take(n), prompt)
                        }
                        is DuelPrompt.Confirm -> c.resolveConfirm(rng.nextBoolean(), prompt)
                        is DuelPrompt.Options -> c.resolveOption(rng.nextInt(prompt.options.size), prompt)
                    }
                }
                continue
            }
            if (c.busy) continue
            if (state.finished) break
            val me = state.turnPlayer
            if (me.index == 1) {
                if (++idle > 5) { st.inc("driver.cpuIdle"); st.ex("cpu idle", "seed=$seed T${state.turn} ${state.phase}"); break }
                continue
            }
            idle = 0
            when (opp) {
                BenchOpp.CPU -> c.act { AiController(this, 0).playTurn() }
                BenchOpp.OLD -> c.act { OldAiController(this, 0).playTurn() }
                BenchOpp.SUMMON -> {
                    val block: suspend GameEngine.() -> Unit = when (state.phase) {
                        Phase.DRAW -> { { advancePhase() } }
                        Phase.MAIN1 -> {
                            val m = me.hand.filter { it.card.kind == CardKind.MONSTER && engine.canNormalSummon(it, me, false) }.maxByOrNull { it.card.atk }
                            if (m != null) { { normalSummon(m, me, false) } } else { { advancePhase() } }
                        }
                        Phase.BATTLE -> {
                            val a = me.monsters.firstOrNull { engine.canStartAttack(it) }
                            if (a == null) { { advancePhase() } } else {
                                val targets = engine.attackTargets()
                                val t = if (targets.isEmpty()) null else targets.minByOrNull { d -> if (d.faceDown) 1000 else if (d.position == Position.ATTACK) engine.atkOf(d) else engine.defOf(d) }
                                ({ declareAttack(a, t) })
                            }
                        }
                        else -> { { endTurnImmediately() } }
                    }
                    c.act(block)
                }
                BenchOpp.RANDOM -> {
                    val moves = ArrayList<suspend GameEngine.() -> Unit>()
                    engine.activatableCards(me).forEach { x -> moves += { activateCard(x, me) } }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { x ->
                        if (engine.canNormalSummon(x, me, false)) moves += { normalSummon(x, me, false) }
                        if (engine.canNormalSummon(x, me, true)) moves += { normalSummon(x, me, true) }
                    }
                    me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { x -> moves += { setSpellTrap(x, me) } }
                    me.monsters.filter { engine.canChangePosition(it, me) }.forEach { x -> moves += { changePosition(x, me) } }
                    me.monsters.filter { engine.canStartAttack(it) }.forEach { a ->
                        engine.attackTargets().forEach { t -> moves += { declareAttack(a, t) } }
                        if (engine.canAttackDirectlyWith(a)) moves += { declareAttack(a, null) }
                    }
                    repeat(3) { moves += { advancePhase() } }
                    moves += { endTurnImmediately() }
                    c.act(moves[rng.nextInt(moves.size)])
                }
            }
            var g = 0
            while (c.busy && c.pendingPrompt == null && g++ < 100_000) yield()
        }
        if (cpuTurnOpen >= 0) endCpuTurn(cpuTurnOpen)
        c.detach(this)
        c.close()
        coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
    }
    state.listener = null
    if (tracing) File(System.getenv("CPU_TRACE_DIR") ?: "build", "trace-$seed.txt").writeText(fullLog.joinToString("\n"))
    // Coverage per clause of the generated cards held by each seat: was that clause activated at least once in the game.
    for (seat in 0..1) for (id in held[seat]) {
        val def = lib.card(id) ?: continue
        val fx = def.effect ?: continue
        for (i in fx.clauses.indices) {
            val cl = fx.clauses[i]
            if (!cl.hasWork || cl.mode.isContinuous) continue
            val used = (id + "#" + i) in activatedClauses[seat] || (cl.mode.isOnActivation && (id + "#-1") in activatedClauses[seat])
            val kinds = HashSet<String>()
            kinds += "card:${def.kind}"
            kinds += "mode:${cl.mode}"
            kinds += "card+mode:${def.kind}/${cl.mode}"
            if (fx.isQuick(i)) kinds += "quick"
            fx.locationsFor(i).ifEmpty { listOf(null) }.forEach { kinds += "loc:${it ?: "default"}" }
            (fx.costs + cl.costs).forEach { kinds += "cost:${it::class.simpleName}" }
            (cl.actions + cl.branches.flatMap { it.actions }).forEach { kinds += "action:${it::class.simpleName}" }
            fx.conditionsFor(i).forEach { kinds += "cond:${it::class.simpleName}" }
            fx.triggersFor(i).forEach { kinds += "trigger:${it.event}" + if (it.selfOnly) "/self" else "/${it.who}" }
            if (fx.triggersFor(i).isEmpty()) kinds += "trigger:none"
            fx.phasesFor(i).forEach { kinds += "phase:$it" }
            if (cl.branches.isNotEmpty()) kinds += "branchMode:${cl.branchMode}"
            if (fx.clauses.count { it.hasWork && !it.mode.isContinuous } > 1) kinds += "multiClause"
            for (k in kinds) {
                val a = st.coverage[seat].getOrPut(k) { IntArray(2) }
                a[0]++; if (used) a[1]++
            }
        }
    }
    state.outcome?.let { o -> if (o.reason == DuelEndReason.DECK_OUT) st.inc("deckout.loser${if (o.loserIndex == 1) "Cpu" else "Opp"}.${if (state.phase == Phase.DRAW && state.turnPlayerIndex == o.loserIndex) "ownDrawPhase" else "byEffect"}") }
    st.decisions += cpuTurns.work.perDecision
    st.decisions += cpuAnswers.work.perDecision
    val r = BenchResult(state.winnerIndex, state.turn, state.outcome?.reason?.name ?: if (state.finished) "draw" else "unfinished", cpuTurnCount)
    st.inc("games")
    st.inc("result.${when (r.winner) { 1 -> "cpuWins"; 0 -> "oppWins"; else -> "none" }}")
    if (r.winner != 1) st.ex("cpu did not win", "seed=$seed T${r.turns} ${r.reason} first=$first")
    st.inc("reason.${r.reason}")
    st.inc("turns.sum", r.turns.toLong())
    st.inc("cpuTurns.sum", cpuTurnCount.toLong())
    if (r.winner == 1) st.inc("turns.sumWhenCpuWins", r.turns.toLong())
    if (first == 1) { st.inc("cpuFirst.games"); if (r.winner == 1) st.inc("cpuFirst.wins") }
    return r
}

/** テストの中で打つ対戦の数（それぞれの相手・デッキごと）。 */
const val SEEDED_GAMES = 12

/** 1つの判断でエンジンに問い合わせる回数の上限（テストの確かめ）。 */
const val MAX_QUERIES_PER_DECISION = 120

/** 対戦を [games] 回打って数える（席・先手の入れ替えは [benchGame] の決まりどおり）。 */
fun runCpuBench(opp: BenchOpp, decks: String, games: Int, first: Long): BenchStats {
    val st = BenchStats()
    val starter = DefaultData.seed()
    val base = if (decks == "gen") RgCardGen.base() else starter
    var pool: Pair<Library, List<CardDef>>? = null
    var poolSet = -1L
    for (i in 0 until games) {
        val seed = first + i
        val pair = (seed - first) / 2
        val (lib, d0, d1) = if (decks == "gen") {
            val set = pair / 5 // 10 games per generated pool
            if (set != poolSet) { pool = RgDecks.pool(first * 10 + set, base, 40); poolSet = set }
            val (lib0, made) = pool!!
            val rng = kotlin.random.Random(first * 1000 + pair)
            val a = RgDecks.deck(rng, lib0, made, 14, "X$pair")
            val b = RgDecks.deck(rng, lib0, made, 14, "Y$pair")
            Triple(lib0, a, b)
        } else {
            val d = starter.decks.first()
            Triple(starter, d, d.copy(id = d.id + "-b"))
        }
        // Mirror: odd games swap the seats.
        val (s0, s1) = if (seed % 2 == 0L) d0 to d1 else d1 to d0
        try {
            benchGame(seed, lib, s0, s1, opp, st)
        } catch (t: Throwable) {
            st.inc("bench.exception"); st.ex("bench exception", "seed=$seed ${t::class.simpleName}: ${t.message}")
        }
    }
    return st
}

/** 判断ごとの手間の要約（もしもの回数・問い合わせの回数・時間）。 */
fun decisionSummary(st: BenchStats): String {
    if (st.decisions.isEmpty()) return "cpu decisions: none"
    fun <T : Comparable<T>> pct(l: List<T>, p: Int) = l[minOf(l.size - 1, (l.size * p) / 100)]
    val sims = st.decisions.map { it.sims }.sorted()
    val queries = st.decisions.map { it.queries }.sorted()
    val micros = st.decisions.map { it.micros }.sorted()
    val buckets = listOf(0..0, 1..4, 5..8, 9..99).joinToString("; ") { r ->
        val ms = st.decisions.filter { it.sims in r }.map { it.micros }.sorted()
        if (ms.isEmpty()) "sims $r: none"
        else "sims $r: n=${ms.size} ms median=${"%.2f".format(pct(ms, 50) / 1000.0)} p99=${"%.2f".format(pct(ms, 99) / 1000.0)}"
    }
    return "cpu decisions: n=${st.decisions.size} sims median=${pct(sims, 50)} p99=${pct(sims, 99)} max=${sims.last()}; " +
        "queries median=${pct(queries, 50)} p99=${pct(queries, 99)} max=${queries.last()}; " +
        "ms median=${"%.2f".format(pct(micros, 50) / 1000.0)} p99=${"%.2f".format(pct(micros, 99) / 1000.0)} max=${"%.2f".format(micros.last() / 1000.0)}" +
        "\n  by what-ifs: $buckets"
}

fun writeCpuBench(out: File, st: BenchStats, header: String, decks: String) {
    out.parentFile?.mkdirs()
    out.printWriter().use { w ->
        val g = st.c["games"] ?: 1
        w.println(header)
        w.println("cpu win rate=${"%.3f".format((st.c["result.cpuWins"] ?: 0).toDouble() / g)} opp wins=${st.c["result.oppWins"] ?: 0} none=${st.c["result.none"] ?: 0}")
        w.println("avg turns=${"%.2f".format((st.c["turns.sum"] ?: 0).toDouble() / g)} avg turns when CPU wins=${"%.2f".format((st.c["turns.sumWhenCpuWins"] ?: 0).toDouble() / maxOf(1, st.c["result.cpuWins"] ?: 0))}")
        val tm = st.turnMillis.sorted()
        if (tm.isNotEmpty()) w.println("cpu turn ms: n=${tm.size} median=${tm[tm.size / 2]} p99=${tm[(tm.size * 99) / 100]} max=${tm.last()} mean=${"%.1f".format(tm.average())}")
        val pm = st.promptMicros.sorted()
        if (pm.isNotEmpty()) w.println("cpu prompt answer us: n=${pm.size} median=${pm[pm.size / 2]} p99=${pm[(pm.size * 99) / 100]} max=${pm.last()}")
        w.println(decisionSummary(st))
        w.println("== counters (per 1000 games in brackets)")
        st.c.forEach { (k, v) -> w.println("$k=$v [${"%.1f".format(v * 1000.0 / g)}]") }
        w.println("== examples")
        st.examples.forEach { (k, l) -> w.println("-- $k"); l.forEach { w.println("   $it") } }
        if (decks == "gen") {
            w.println("== coverage per clause (non-continuous clauses of generated cards the seat held in a game -> that clause activated at least once in the game)")
            w.println("kind\tcpu held\tcpu used\tcpu rate\topp held\topp used\topp rate\tcpu/opp")
            val keys = (st.coverage[0].keys + st.coverage[1].keys).toSortedSet()
            for (k in keys) {
                val a = st.coverage[1][k] ?: IntArray(2); val b = st.coverage[0][k] ?: IntArray(2)
                val ra = a[1].toDouble() / maxOf(1, a[0]); val rb = b[1].toDouble() / maxOf(1, b[0])
                w.println("$k\t${a[0]}\t${a[1]}\t${"%.2f".format(ra)}\t${b[0]}\t${b[1]}\t${"%.2f".format(rb)}\t${if (rb > 0) "%.2f".format(ra / rb) else "-"}")
            }
        }
    }
}

class CpuBenchTest {

    /**
     * 決めた種の少ない数の対戦で、新しい CPU の数字を確かめる（レビュー b6 の対戦の記録の、テストの中の版）。
     * 相手は決まった打ち方の2つ（SUMMON：召喚して全部で攻撃する、RANDOM：でたらめ）。スターターデッキと、生成したカードの
     * デッキの両方。止まらないこと（CPU の番が進まない・CPU への問い合わせが画面に出る・例外）と、1つの判断の手間の
     * 上限（「もしも」の回数・問い合わせの回数。時間ではなく回数で見る）も確かめる。
     */
    @org.junit.Test
    fun `seeded bench`() {
        val runs = listOf(
            Triple(BenchOpp.SUMMON, "starter", 0.8),
            Triple(BenchOpp.RANDOM, "starter", 0.9),
            Triple(BenchOpp.SUMMON, "gen", 0.5),
            Triple(BenchOpp.RANDOM, "gen", 0.7)
        )
        val report = StringBuilder()
        for ((opp, decks, least) in runs) {
            val st = runCpuBench(opp, decks, SEEDED_GAMES, 300001L)
            val games = st.c["games"] ?: 0
            val wins = st.c["result.cpuWins"] ?: 0
            val line = "$decks vs $opp: games=$games cpu wins=$wins opp wins=${st.c["result.oppWins"] ?: 0} " +
                "unfinished=${st.c["result.none"] ?: 0}; ${decisionSummary(st)}"
            report.appendLine(line)
            org.junit.Assert.assertEquals(line, SEEDED_GAMES.toLong(), games)
            for (stall in listOf("driver.cpuIdle", "driver.noProgress", "driver.promptForCpu", "controller.exception", "bench.exception")) {
                org.junit.Assert.assertEquals("$line: $stall ${st.examples}", 0L, st.c[stall] ?: 0L)
            }
            org.junit.Assert.assertTrue("$line: win rate below $least", wins >= least * games)
            val worst = st.decisions.maxOfOrNull { it.sims } ?: 0
            org.junit.Assert.assertTrue("$line: a decision tried $worst what-ifs", worst <= MAX_SIMS_PER_DECISION + 1)
            val asked = st.decisions.maxOfOrNull { it.queries } ?: 0
            org.junit.Assert.assertTrue("$line: a decision asked the engine $asked times", asked <= MAX_QUERIES_PER_DECISION)
        }
        println(report)
    }

    @org.junit.Test
    fun bench() {
        fun env(n: String) = System.getenv(n)
        org.junit.Assume.assumeTrue("set CPU_BENCH to run", env("CPU_BENCH") != null)
        val opp = BenchOpp.valueOf((env("CPU_OPP") ?: "cpu").uppercase())
        val decks = env("CPU_DECKS") ?: "starter"
        val games = (env("CPU_GAMES") ?: "100").toInt()
        val first = (env("CPU_FIRST") ?: "300001").toLong()
        val out = File(env("CPU_OUT") ?: "build/cpu-bench-$decks-${opp.name.lowercase()}.txt")
        val start = System.currentTimeMillis()
        val st = runCpuBench(opp, decks, games, first)
        val secs = (System.currentTimeMillis() - start) / 1000
        writeCpuBench(out, st, "decks=$decks opp=$opp games=$games first=$first elapsed=${secs}s", decks)
        println("cpu bench: ${out.absolutePath}")
    }
}

// ===========================================================================
// 0a9aea8 の CPU（レビュー b6 の前）。新しい CPU と同じ条件で打ち比べるためだけに残す。
// ===========================================================================

/**
 * 0a9aea8 の CPU の問い合わせの答え（新旧を比べるために、そのまま残したもの。変えない）。
 * もとの説明：AI 側の選択を自動で行う [Interaction]。
 *
 * 「自分のカードなら弱いもの、相手のカードなら強いもの」を選ぶ、という
 * 単純だが大抵の効果で妥当に働くヒューリスティックで動く。
 */
class OldAiInteraction(
    private val state: GameState,
    private val aiIndex: Int
) : Interaction {

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    /**
     * 説明付きの選択。[PromptInfo.hiddenCandidates] のカード（AI からは中身が見えない、相手の裏側のカードや手札）は、
     * 攻撃力・守備力を見ずに並べる（強さは0とみなし、並んでいる順のまま）。本当の値で選ぶと、相手の裏側のカードや
     * 手札のうち、いちばん強いものだけをいつも狙えてしまう（人には見えないものを AI だけが見ている）。
     */
    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo
    ): List<CardInstance> {
        if (candidates.isEmpty()) return emptyList()

        val ranked = candidates.sortedWith(
            compareByDescending<CardInstance> { card ->
                val ownedByAi = state.ownerIndexOf(card) == aiIndex
                // 見えないカードの強さは分からない。見えているカードの値だけを使う。
                val known = !info.hides(card) && state.mayKnow(card, aiIndex)
                val power = if (known) maxOf(card.atkValue, card.defValue) else 0
                // 相手のカードは強いものから、自分のカードは弱いものから選ぶ。
                if (ownedByAi) -power else power + 100_000
            }
        )
        val take = if (min > 0) min else 1
        return ranked.take(take.coerceAtMost(max.coerceAtLeast(1)))
    }

    override suspend fun chooseZone(
        playerIndex: Int,
        prompt: String,
        freeZones: List<Int>
    ): Int? = freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean = true

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>
    ): Int = 0
}

/**
 * 0a9aea8 の CPU のターン（新旧を比べるために、そのまま残したもの。変えない）。
 */
class OldAiController(
    private val engine: GameEngine,
    private val aiIndex: Int,
    /**
     * 1手ごとの基本の間。0 だとテストが速く回り、実機では相手の動きを追える。
     * 実際の間は手の種類と演出の速さで変わる（[AiPacing.pauseAfter]）。
     */
    private val pauseMillis: Long = 0L,
    /** 1手ごとに、画面の演出が追いつくのを待つ。テストでは何もしない。 */
    private val pacer: suspend () -> Unit = {},
    /** 間を縮める倍率。設定の「演出の速さ」に合わせるためのもの。2 なら間は半分。 */
    private val pauseScale: () -> Float = { 1f }
) {

    private val state get() = engine.state
    private val me get() = state.players[aiIndex]

    /** いま打っているターンの番号。 */
    private var myTurn = -1

    /**
     * まだ自分のターンの続きか。
     *
     * 「ターンを終了する」効果（自分の魔法や、攻撃に応じた相手の罠）で、打っている途中に
     * 相手のターンへ移ることがある。そのあとも打ち続けると、相手のフェイズを進めたり、
     * 最後の「ターン終了」で相手のターンまで終わらせたりしてしまう。エンジンを呼ぶたびに確かめる。
     */
    private fun stillMine(): Boolean =
        !state.finished && state.turn == myTurn && state.turnPlayerIndex == aiIndex

    /**
     * 相手の行動が見えるように、1手のあとで待つ。何が見えたか（[outcome]）と演出の速さで、待ち方を決める
     * （[AiPacing]）。画面に何も起きなかった手のあとは、演出も待たず、間も置かない。
     */
    private suspend fun pause(outcome: AiStepOutcome) {
        if (!stillMine()) return
        if (!AiPacing.waitsForPresentation(outcome)) return
        pacer()
        val wait = AiPacing.pauseAfter(outcome, pauseMillis, pauseScale())
        if (wait > 0) delay(wait)
    }

    /** 1手（[block]）を打ち、その手で画面に何が起きたかを見て待つ。 */
    private suspend fun step(kind: AiStep, block: suspend () -> Unit) {
        val signals = state.signalCount
        val phase = state.phase
        val turn = state.turn
        block()
        pause(
            AiStepOutcome(
                kind,
                signals = (state.signalCount - signals).toInt(),
                phaseChanged = state.phase != phase || state.turn != turn
            )
        )
    }

    suspend fun playTurn() {
        if (state.finished || state.turnPlayerIndex != aiIndex) return
        myTurn = state.turn

        // メインフェイズ1。ターンの帯とドローは、この手番が回ってきたときに出ている。まずそれを見届ける。
        if (state.phase == Phase.DRAW) engine.advancePhase()
        if (!stillMine()) return
        pause(AiStepOutcome(AiStep.TURN_START, signals = 1, phaseChanged = true))
        playMainPhase()
        if (!stillMine()) return

        // バトルフェイズ。
        if (state.turn > 1) {
            while (state.phase != Phase.BATTLE && stillMine()) {
                if (state.phase == Phase.MAIN2 || state.phase == Phase.END) break
                step(AiStep.PHASE) { engine.advancePhase() }
            }
            if (stillMine() && state.phase == Phase.BATTLE) playBattlePhase()
        }
        if (!stillMine()) return

        // 残りの伏せカードを置いてターンを終える。
        step(AiStep.SET_CARDS) {
            if (state.phase == Phase.BATTLE) engine.advancePhase()
            if (stillMine()) setSpellsAndTraps()
        }
        if (stillMine()) engine.endTurnImmediately()
    }

    private suspend fun playMainPhase() {
        // 発動できる魔法・モンスター効果を順に使う（無限ループを避けるため回数を制限）。
        repeat(4) {
            if (!stillMine()) return
            val playable = engine.activatableCards(me)
                .filter { it.card.kind != CardKind.TRAP }
                .sortedByDescending { it.card.kind == CardKind.SPELL }
            val next = playable.firstOrNull() ?: return@repeat
            step(AiStep.ACTIVATE) { engine.activateCard(next, me) }
        }
        if (!stillMine()) return

        step(AiStep.SUMMON) { summonBestMonster() }
    }

    private suspend fun summonBestMonster() {
        val summonable = me.hand
            .filter { it.card.kind == CardKind.MONSTER && engine.canNormalSummon(it, me) }
            .sortedByDescending { it.card.atk }

        val best = summonable.firstOrNull() ?: return

        // リリースが必要な場合、盤面が薄くなりすぎるなら下級を優先する。
        val need = best.card.tributesRequired
        val choice = if (need > 0 && me.monsters.size <= need) {
            summonable.firstOrNull { it.card.tributesRequired == 0 } ?: best
        } else {
            best
        }

        // 攻撃力より守備力が高く、かつ攻撃力が低いモンスターはセットする。
        val shouldSet = choice.card.atk < 1500 && choice.card.def > choice.card.atk
        engine.normalSummon(choice, me, asSet = shouldSet)
    }

    private suspend fun playBattlePhase() {
        // 攻撃力の高い順に攻撃させる。盤面は攻撃ごとに変わるので毎回取り直す。
        var guard = 0
        // 攻撃を見送ったモンスター。「攻撃した」印（[CardInstance.hasAttacked]）は付けない：付けると、相手の画面では
        // 攻撃したモンスターとして薄く描かれ、「このターンは、もう攻撃した。」と読めてしまう（本当は攻撃していない）。
        val heldBack = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        while (stillMine() && state.phase == Phase.BATTLE && guard++ < MAX_ATTACK_ITERATIONS) {
            val attacker = me.monsters
                .filter { it !in heldBack && engine.canStartAttack(it) }
                .maxByOrNull { engine.atkOf(it) } ?: break

            val defenders = engine.attackTargets()
            if (defenders.isEmpty()) {
                step(AiStep.ATTACK) { engine.declareAttack(attacker, null) }
                continue
            }

            val target = pickTarget(attacker, defenders)
            if (target == null) {
                // 勝てる相手がいないので、この打点での攻撃は見送る。
                heldBack += attacker
                continue
            }
            step(AiStep.ATTACK) { engine.declareAttack(attacker, target) }
        }
    }

    /** 戦闘で損をしない相手を選ぶ。無ければ null。 */
    private fun pickTarget(
        attacker: CardInstance,
        defenders: List<CardInstance>
    ): CardInstance? {
        val attack = engine.atkOf(attacker)

        // 裏側のモンスターは中身が読めないので、そこそこの打点なら殴ってみる。
        val faceDown = defenders.filter { it.faceDown }
        val faceUp = defenders.filter { !it.faceDown }

        val beatable = faceUp.filter { defender ->
            if (defender.position == Position.ATTACK) attack > engine.atkOf(defender)
            else attack > engine.defOf(defender)
        }
        // 攻撃表示の相手を優先し、その中で一番打点が高いものを狙う。
        val best = beatable
            .sortedWith(
                compareByDescending<CardInstance> { it.position == Position.ATTACK }
                    .thenByDescending { engine.atkOf(it) }
            )
            .firstOrNull()
        if (best != null) return best

        if (faceDown.isNotEmpty() && attack >= 1800) return faceDown.first()
        return null
    }

    private fun setSpellsAndTraps() {
        val settable = me.hand.filter { it.card.kind != CardKind.MONSTER }
        for (card in settable) {
            if (!engine.canSetSpellTrap(card, me)) continue
            engine.setSpellTrap(card, me)
        }
    }

    private companion object {
        /** 攻撃の while ループが暴走しないための上限。 */
        const val MAX_ATTACK_ITERATIONS = 10
    }
}
