package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import java.io.File

/**
 * CPU の打ち方は、CPU の席が知ってはいけないもので変わらない（レビュー b6 の r-cpu-play が作った入れ替えの確かめを、
 * テストに移したもの）。
 *
 * 同じ形の盤面を2通り作る：CPU のカードは同じもの（同じ uid・同じ中身）、人の見えているカードも同じ、人の見えない
 * カード（手札・裏側のモンスター・伏せた魔法罠・デッキ）は同じ uid・同じ場所で中身だけが違う。CPU が1ターン打ち
 * （AiController.playTurn、問い合わせは AiInteraction、人はすべて断る）、CPU の判断（自分のログの行と、すべての答えを
 * uid で）を、人の見えないカードのどれかを CPU が知ってよくなる瞬間（state.mayKnow）まで比べる。
 *
 * 判断の前には、エンジンが CPU に見せた「打てる手」（発動できるカード・召喚できるモンスター・表示形式を変えられるモンスター・
 * 攻撃の見通し）も記録する。最初の食い違いが「打てる手」なら、違いはエンジンの答え（見積もり・人の手札で働く永続効果。
 * エンジンの係の範囲）から来ている。判断のほうで食い違えば、CPU 自身が見えないものを読んだことになり、テストは落ちる。
 *
 * 大きく回すとき：CPU_SWAP_N=600 CPU_SWAP_OUT=… ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.CpuFairnessSwapTest' --rerun
 */
class CpuFairnessSwapTest {

    private class Decline : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = candidates.take(min)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
        override suspend fun confirm(playerIndex: Int, prompt: String) = false
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
    }

    private class Run(val trace: List<String>, val truncatedAt: String?)

    private class Recorder(val state: GameState, val hidden: List<CardInstance>, val trace: MutableList<String>) {
        var stopped: String? = null
        fun check(where: String) {
            if (stopped != null) return
            val known = hidden.firstOrNull { state.mayKnow(it, 1) }
            if (known != null) stopped = "$where: ${known.uid} became known"
        }
        fun add(s: String) { check(s); if (stopped == null) trace += s }
    }

    private class CpuSide(val inner: AiInteraction, val rec: Recorder) : Interaction {
        private fun ids(l: List<CardInstance>) = l.joinToString(",") { if (it.card.isToken) "token:" + it.card.name else it.uid }
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            val a = inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
            rec.add("cards ${info.purpose} [${ids(candidates)}] -> [${ids(a)}]")
            return a
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            val a = inner.confirm(playerIndex, prompt, info); rec.add("confirm ${info.purpose} -> $a"); return a
        }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            val a = inner.chooseOption(playerIndex, prompt, options, info); rec.add("option ${info.purpose} n=${options.size} -> $a"); return a
        }
    }

    private class Routed(val human: Interaction, val cpu: Interaction) : Interaction {
        fun of(p: Int) = if (p == 1) cpu else human
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = of(playerIndex).chooseOption(playerIndex, prompt, options, info)
    }

    /** Structure of one position: which definitions go where. Hidden human definitions are passed separately. */
    private class Layout(
        val cpuHand: List<CardDef>, val cpuField: List<Pair<CardDef, Position>>, val cpuSet: List<CardDef>, val cpuDeck: List<CardDef>, val cpuGrave: List<CardDef>,
        val youFaceUp: List<Pair<CardDef, Position>>, val youGrave: List<CardDef>, val youLife: Int, val cpuLife: Int,
        val hiddenCounts: IntArray // hand, faceDownMonsters, setST, deck
    )

    /**
     * エンジンが CPU に見せている「打てる手」：発動できるカード、手札のモンスターごとの通常召喚（表・セット）、表示形式を
     * 変えられるモンスター、バトルフェイズなら攻撃の見通し（CPU から見える分）。CPU はこれとエンジンの外の「もしも」の
     * 盤面だけで決める。
     */
    private fun legal(engine: GameEngine, state: GameState): String {
        val cpu = state.players[1]
        if (state.finished || state.turnPlayerIndex != 1) return "legal (not the cpu's turn)"
        val parts = ArrayList<String>()
        // トークンの uid は作るたびに変わる（newId）。名前で書く。
        fun id(c: CardInstance) = if (c.card.isToken) "token:" + c.card.name else c.uid
        parts += "act=" + engine.activatableCards(cpu).joinToString(",") { id(it) }
        parts += "summon=" + cpu.hand.filter { it.card.kind == CardKind.MONSTER }.joinToString(",") {
            "${id(it)}:${engine.canNormalSummon(it, cpu, false)}/${engine.canNormalSummon(it, cpu, true)}"
        }
        parts += "turn=" + cpu.monsters.filter { engine.canChangePosition(it, cpu) }.joinToString(",") { id(it) }
        if (state.phase == Phase.BATTLE) {
            parts += "strike=" + cpu.monsters.filter { engine.canStartAttack(it) }.joinToString(";") { a ->
                (listOf<CardInstance?>(null) + engine.attackTargets()).joinToString(",") { t ->
                    when (val p = engine.previewAttack(a, t, viewer = 1)) {
                        is AttackPreview.Battle -> "${p.result.outcome}:${p.result.damage}:${p.result.destroyed.joinToString("+") { id(it) }}"
                        else -> p::class.simpleName ?: "?"
                    }
                }
            }
        }
        return "legal ${state.phase} " + parts.joinToString(" ")
    }

    private fun play(lib: Library, lay: Layout, hidden: List<List<CardDef>>, seed: Long): Run {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.tokenDefs = lib.cards.filter { it.isToken }
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val you = state.players[0]; val cpu = state.players[1]
        var k = 0
        fun inst(def: CardDef, p: PlayerState, tag: String) = CardInstance("$tag-${k++}", def).also { it.ownerIndex = p.index }
        lay.cpuHand.forEach { cpu.hand += inst(it, cpu, "c") }
        lay.cpuField.forEachIndexed { i, (d, pos) -> val m = inst(d, cpu, "c"); cpu.monsterZones[i] = m; if (pos == Position.FACE_DOWN_DEFENSE) { m.faceDown = true; m.position = pos; m.setOnTurn = 2 } else { m.position = pos }; m.summonedOnTurn = 2 }
        lay.cpuSet.forEachIndexed { i, d -> cpu.spellTrapZones[i] = inst(d, cpu, "c").also { it.faceDown = true; it.setOnTurn = 2 } }
        lay.cpuDeck.forEach { cpu.deck += inst(it, cpu, "c") }
        lay.cpuGrave.forEach { cpu.graveyard += inst(it, cpu, "c") }
        lay.youFaceUp.forEachIndexed { i, (d, pos) -> val m = inst(d, you, "y"); you.monsterZones[i] = m; m.position = pos; m.summonedOnTurn = 1 }
        lay.youGrave.forEach { you.graveyard += inst(it, you, "y") }
        val hiddenInst = ArrayList<CardInstance>()
        hidden[0].forEach { d -> you.hand += inst(d, you, "h").also { hiddenInst += it } }
        hidden[1].forEachIndexed { i, d -> val m = inst(d, you, "h"); you.monsterZones[lay.youFaceUp.size + i] = m; m.faceDown = true; m.position = Position.FACE_DOWN_DEFENSE; m.setOnTurn = 1; m.summonedOnTurn = 1; hiddenInst += m }
        hidden[2].forEachIndexed { i, d -> you.spellTrapZones[i] = inst(d, you, "h").also { it.faceDown = true; it.setOnTurn = 1; hiddenInst += it } }
        hidden[3].forEach { d -> you.deck += inst(d, you, "h").also { hiddenInst += it } }
        you.life = lay.youLife; cpu.life = lay.cpuLife

        val trace = ArrayList<String>()
        val rec = Recorder(state, hiddenInst, trace)
        val cpuSide = CpuSide(AiInteraction(state, 1), rec)
        val engine = GameEngine(state, Routed(Decline(), cpuSide), kotlin.random.Random(seed))
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) {
                if (entry.turn != 4) return
                // The CPU's own lines, with card names replaced by uids (hidden human cards may not be named anyway),
                // then what the engine lets the CPU do next.
                if (entry.actor == 1) {
                    rec.add("log ${entry.kind} ${entry.cards.joinToString(",") { if (it.card.card.isToken) "token:" + it.card.card.name else it.card.uid }}")
                    rec.add(legal(engine, state))
                } else rec.check("log of the human")
            }
        }
        runBlocking {
            engine.advancePhase() // DRAW -> MAIN1
            rec.add(legal(engine, state))
            try {
                // 見える手のあとごとに（フェイズを進めたあとも）、エンジンが見せている打てる手を記録する。
                AiController(engine, 1, pacer = { rec.add(legal(engine, state)) }).playTurn()
            } catch (t: Throwable) {
                trace += "exception ${t::class.simpleName}"
            }
        }
        state.listener = null
        return Run(trace, rec.stopped)
    }

    private class Tally(val compared: Int, val same: Int, val engineDiff: Int, val aiDiff: Int, val truncated: Int, val reports: List<String>)

    private fun runSwap(n: Int, firstSeed: Long): Tally {
        val base = RgCardGen.base()
        var same = 0; var engineDiff = 0; var aiDiff = 0; var truncated = 0; var compared = 0
        val reports = ArrayList<String>()
        var poolSet = -1L
        var pool: Pair<Library, List<CardDef>>? = null
        for (i in 0 until n) {
            val seed = firstSeed + i
            val set = i / 50L
            if (set != poolSet) { pool = RgDecks.pool(firstSeed * 10 + set, base, 40); poolSet = set }
            val (lib, made) = pool!!
            val rng = kotlin.random.Random(seed)
            val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
            val all = starters + made
            fun any() = all[rng.nextInt(all.size)]
            fun monster() = all.filter { it.kind == CardKind.MONSTER }.let { it[rng.nextInt(it.size)] }
            fun st() = all.filter { it.kind != CardKind.MONSTER }.let { it[rng.nextInt(it.size)] }
            val lay = Layout(
                cpuHand = List(rng.nextInt(2, 6)) { any() },
                cpuField = List(rng.nextInt(0, 3)) { monster() to listOf(Position.ATTACK, Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)[rng.nextInt(4)] },
                cpuSet = List(rng.nextInt(0, 3)) { st() },
                cpuDeck = List(8) { any() },
                cpuGrave = List(rng.nextInt(0, 4)) { any() },
                youFaceUp = List(rng.nextInt(0, 2)) { monster() to Position.ATTACK },
                youGrave = List(rng.nextInt(0, 3)) { any() },
                youLife = listOf(8000, 4000, 2000, 1000)[rng.nextInt(4)],
                cpuLife = listOf(8000, 4000, 1000)[rng.nextInt(3)],
                hiddenCounts = intArrayOf(rng.nextInt(0, 5), rng.nextInt(0, 3), rng.nextInt(0, 3), 8)
            )
            fun hiddenSet(r: kotlin.random.Random) = listOf(
                List(lay.hiddenCounts[0]) { all[r.nextInt(all.size)] },
                List(lay.hiddenCounts[1]) { all.filter { it.kind == CardKind.MONSTER }.let { m -> m[r.nextInt(m.size)] } },
                List(lay.hiddenCounts[2]) { all.filter { it.kind != CardKind.MONSTER }.let { m -> m[r.nextInt(m.size)] } },
                List(lay.hiddenCounts[3]) { all[r.nextInt(all.size)] }
            )
            val a = play(lib, lay, hiddenSet(kotlin.random.Random(seed * 3 + 1)), seed)
            val b = play(lib, lay, hiddenSet(kotlin.random.Random(seed * 3 + 2)), seed)
            if (System.getenv("CPU_SWAP_DEBUG")?.toLongOrNull() == seed) {
                println("A:\n  " + a.trace.joinToString("\n  ") + "\nB:\n  " + b.trace.joinToString("\n  "))
            }
            compared++
            if (a.truncatedAt != null || b.truncatedAt != null) truncated++
            val m = minOf(a.trace.size, b.trace.size)
            // Compare up to the shorter truncated trace; a truncated run may be shorter because a hidden card became known.
            val firstDiff = (0 until m).firstOrNull { a.trace[it] != b.trace[it] }
                ?: if (a.truncatedAt == null && b.truncatedAt == null && a.trace.size != b.trace.size) m else null
            if (firstDiff == null) { same++; continue }
            val atA = a.trace.getOrNull(firstDiff).orEmpty()
            val atB = b.trace.getOrNull(firstDiff).orEmpty()
            val byEngine = atA.startsWith("legal") || atB.startsWith("legal")
            if (byEngine) engineDiff++ else aiDiff++
            if (reports.size < 40) reports += "seed=$seed ${if (byEngine) "ENGINE answer differs" else "AI decision differs"} at #$firstDiff:\n" +
                "   A: $atA\n   B: $atB\n   truncated A=${a.truncatedAt} B=${b.truncatedAt}"
        }
        return Tally(compared, same, engineDiff, aiDiff, truncated, reports)
    }

    /**
     * 決めた種の 150 局面。CPU 自身の判断は、人の見えないカードで変わらない。エンジンの答え（打てる手）の違いは数えるが、
     * このテストでは確かめない（エンジンの係の範囲：エンジンの見積もりの公平さは BlindSwapPropertyTest が見る）。
     */
    @org.junit.Test
    fun `the cpu's own decisions do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 150
        val t = runSwap(n, 300001L)
        val text = "positions=${t.compared} same=${t.same} differences: engine-answer=${t.engineDiff} ai-only=${t.aiDiff} " +
            "(truncated by a legit reveal: ${t.truncated})\n" + t.reports.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File(it).writeText(text) }
        assertEquals(text, 0, t.aiDiff)
    }
}
