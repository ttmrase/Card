package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuReadingPlan
import com.cardforge.game.CpuReadingPlans
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuTurning
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.game.TurningSign
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 読みの候補（d2：game/CpuReadingPlans.kt）。
 *
 * - 候補は覚え書きのとおりの組み立て（印・深さ・固い上限・名前）。
 * - 「いつも読む」印（[TurningSign.EVERY_ATTACK]・[TurningSign.EVERY_MAIN]）は、上限に届かなければ、同じ深さのいつも読む CPU
 *   （d1 の [CpuTuning.depth]）と同じ対戦になる：いまある仕組みの組み合わせで、新しい読み方ではない。
 * - どの候補の上限も、重い盤面（攻撃するモンスターと攻撃される相手が多い盤面、伏せた罠で埋まった盤面）のターンで固い：1ターンの
 *   深い読みは上限を、上限に届いた判断ごとに状態の読み1回しか超えず、1つの判断も1つの判断の上限を1回しか超えない。
 */
class CpuReadingPlansTest {

    // ---- 候補の組み立て ------------------------------------------------------------------------------------------------

    @Test
    fun `the candidates are built as the note says`() {
        val p = CpuReadingPlans
        assertNull(p.F.turning)
        assertEquals(CpuDepth.OFF, p.F.depth)
        fun t(plan: CpuReadingPlan): CpuTurning = plan.turning!!
        assertEquals(setOf(TurningSign.CLOSE), t(p.A).signs)
        assertEquals(CpuDepth.BATTLE.copy(turnWork = 200_000L, decisionWork = 200_000L), t(p.A).depth)
        assertEquals(setOf(TurningSign.EVERY_ATTACK), t(p.A_ALL).signs)
        assertEquals(t(p.A).depth, t(p.A_ALL).depth)
        assertEquals(setOf(TurningSign.CLOSE), t(p.B).signs)
        assertEquals(CpuDepth.LIGHT.copy(turnWork = 800_000L, decisionWork = 800_000L), t(p.B).depth)
        assertEquals(setOf(TurningSign.CLOSE, TurningSign.EVERY_ATTACK), t(p.B_ALL).signs)
        assertEquals(t(p.B).depth, t(p.B_ALL).depth)
        assertEquals(setOf(TurningSign.EVERY_MAIN, TurningSign.EVERY_ATTACK), t(p.C_HARD).signs)
        assertEquals(CpuDepth.LIGHT, t(p.C_HARD).depth)
        assertEquals(setOf(TurningSign.CLOSE), t(p.S).signs)
        assertEquals(CpuDepth.STRONG, t(p.S).depth)
        // どれも、いつも読む深さは使わない（深く読むのは山場の読みだけで、その上限は固い）。差の幅は t1 のまま 150。
        for (plan in p.ALL) {
            assertEquals(plan.name, CpuDepth.OFF, plan.depth)
            plan.turning?.let { assertEquals(plan.name, 150.0, it.closeMargin, 0.0) }
            assertTrue(plan.name, plan.name.length in 1..16)
        }
        assertEquals(p.ALL.size, p.ALL.map { it.name }.toSet().size)
        // 決めた設定の深さそのものは、柔らかい上限のまま（替えていない）。
        assertEquals(CpuDepth.PRESET_DECISION_WORK, CpuDepth.LIGHT.decisionWork)
        assertEquals(CpuDepth.PRESET_TURN_WORK, CpuDepth.LIGHT.turnWork)
        // 小さな上限で試し直すもの：上限と名前だけが替わる。
        val b4 = p.B.withTurnWork(400_000L)
        assertEquals("B-400K", b4.name)
        assertEquals(t(p.B).copy(depth = t(p.B).depth.copy(turnWork = 400_000L, decisionWork = 400_000L)), b4.turning)
        val c3 = p.C_HARD.withTurnWork(3_000_000L)
        assertEquals("CHARD-3M", c3.name)
        assertEquals(2_000_000L, c3.turning!!.depth.decisionWork)
        assertEquals(3_000_000L, c3.turning!!.depth.turnWork)
        for (id in listOf("F", "A", "AALL", "B", "BALL", "CHARD", "S")) assertTrue(id, CpuReadingPlans.byId(id) in p.ALL)
        // 設定の3つの段は、候補のどれか：はやい F、ふつう B、じっくり S（d2 のあとの持ち主の決め）。
        for (level in listOf(CpuProduct.READING_FAST, CpuProduct.READING_NORMAL, CpuProduct.READING_DEEP)) assertTrue(level.name, level in p.ALL)
        assertEquals(listOf(p.F, p.B, p.S), listOf(CpuProduct.READING_FAST, CpuProduct.READING_NORMAL, CpuProduct.READING_DEEP))
    }

    // ---- いつも読む印は、いつも読む CPU と同じ読み ----------------------------------------------------------------------

    /** 席 0 を [t]、席 1 を製品の CPU にした [games] 局のログの要約（[libName]、種 [seedBase] から）と、席 0 の深く読んだ判断の数。 */
    private fun digests(t: CpuTuning, games: Int, libName: String, seedBase: Long): Pair<List<Long>, Long> {
        val lib = DeepLibraries.byName(libName)
        val other = CpuProduct.compose(CpuTuning.NEUTRAL)
        val out = ArrayList<Long>()
        var deep = 0L
        for (g in 0 until games) {
            val f0 = SeatFactory { engine, state, seat, _ ->
                val c = AiController(engine, seat, tuning = t)
                SelfPlaySeat(c, AiInteraction(state, seat, t)).also { lastMade = c }
            }
            val f1 = SeatFactory { engine, state, seat, _ -> SelfPlaySeat(AiController(engine, seat, tuning = other), AiInteraction(state, seat, other)) }
            val duel = SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g / 2) % 2], seedBase + g, g % 2)
            out += CpuSelfPlay.play(duel, f0, f1, null).digest
            deep += lastMade?.deepStats?.decisions ?: 0L
        }
        return out to deep
    }

    private var lastMade: AiController? = null

    /**
     * 上限の無い深さで比べる：攻撃をいつも読む印（[TurningSign.EVERY_ATTACK]）と [CpuDepth.BATTLE]、どの判断も読む印と
     * [CpuDepth.LIGHT] は、上限に届かなければ、その深さをいつも読む CPU と同じ判断を同じだけ読み、同じ対戦になる。候補 A-all・
     * B-all・C-hard は、この読みに固い上限を付けたもの。
     */
    @Test
    fun `reading every attack or every decision plays the deeper cpu's games when no cap is reached`() {
        val product = CpuProduct.compose(CpuTuning.NEUTRAL)
        val cases = listOf(
            Triple("every attack", setOf(TurningSign.EVERY_ATTACK), CpuDepth.BATTLE),
            Triple("every decision", setOf(TurningSign.EVERY_MAIN, TurningSign.EVERY_ATTACK), CpuDepth.LIGHT)
        )
        for ((what, signs, preset) in cases) {
            val free = preset.copy(decisionWork = Long.MAX_VALUE, turnWork = Long.MAX_VALUE)
            val turning = product.copy(focus = product.focus.copy(turning = CpuTurning(signs, free)))
            val always = product.copy(depth = free)
            for ((name, seed) in listOf("beatdown" to 97_100_001L, "starter" to 97_100_101L)) {
                val (a, readA) = digests(turning, 2, name, seed)
                val (b, readB) = digests(always, 2, name, seed)
                println("CpuReadingPlansTest: $what on $name: ${a.size} games, deep decisions turning $readA, always $readB")
                assertEquals("$what on $name: the turning-point reading played another game than the deeper cpu", b, a)
                assertEquals("$what on $name: read another number of decisions", readB, readA)
                assertTrue("$what on $name: nothing was read", readA > 0)
            }
        }
    }

    /**
     * 調べもの（D2_PROBE=<ライブラリ>,<手札の枚数> のときだけ。下の盤面を選ぶのに使った）：C-hard と S の1ターンの深い読み。
     * d2 で試したのは summon・effects・punish・burn（手札 8 枚）。600 万回に届いたのは effects の攻め合いの盤面の C-hard だけ。
     */
    @Test
    fun probe() {
        val spec = System.getenv("D2_PROBE")
        org.junit.Assume.assumeTrue("D2_PROBE not set", spec != null)
        spec!!
        val (libName, hand) = spec.split(",").let { it[0] to it[1].toInt() }
        for (plan in listOf(CpuReadingPlans.C_HARD, CpuReadingPlans.S)) for (hostile in listOf(true, false)) {
            val r = turn(position(libName, hostile, hand), plan)
            println("probe ${plan.name} $libName hand=$hand hostile=$hostile: deep ${r.deep}, heaviest ${r.heaviest}, stopped ${r.stopped} of ${r.decisions}, ${r.ms} ms")
        }
    }

    // ---- 上限は、重い盤面のターンでも固い -------------------------------------------------------------------------------

    private class Pos(val state: GameState, val engine: GameEngine)

    /**
     * 重い盤面。席 1 が CPU のターン（ターン 6 のドロー）。カードは生成のライブラリ [libName] のものを、id の順に決まった数だけ。
     * [hostile] なら：CPU の攻撃表示のモンスター5体、相手のモンスター5体（表側の攻撃表示3・表側の守備表示1・裏側1）、相手の伏せ3枚、
     * CPU の手札6枚（魔法・罠5枚とモンスター1体）と伏せ2枚。でなければ（罠で埋まった盤面）：どちらの魔法・罠ゾーンも伏せた罠で
     * 埋め、CPU の攻撃表示のモンスター3体、相手の表側の攻撃表示3体、CPU の手札5枚。どちらのデッキも 10 枚。
     */
    private fun position(libName: String, hostile: Boolean, hand: Int = 5): Pos {
        val lib = DeepLibraries.byName(libName)
        val cards = lib.library.cards.filter { !it.isToken }.sortedBy { it.id }
        val monsters = cards.filter { it.kind == CardKind.MONSTER && it.level <= 4 }
        val traps = cards.filter { it.kind == CardKind.TRAP }
        val spells = cards.filter { it.kind != CardKind.MONSTER }
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.library.master)
        state.tokenDefs = lib.library.cards.filter { it.isToken }
        state.turnPlayerIndex = 1; state.turn = 6; state.phase = Phase.DRAW
        val you = state.players[0]; val cpu = state.players[1]
        var k = 0
        fun inst(def: CardDef, p: PlayerState) = CardInstance("d2-${p.index}-${k++}", def).also { it.ownerIndex = p.index }
        fun pick(from: List<CardDef>, i: Int) = from[i % from.size]
        fun monster(p: PlayerState, zone: Int, def: CardDef, position: Position) {
            val m = inst(def, p)
            p.monsterZones[zone] = m
            if (position == Position.FACE_DOWN_DEFENSE) { m.faceDown = true; m.setOnTurn = 3 }
            m.position = position
            m.summonedOnTurn = 3
        }
        fun set(p: PlayerState, zone: Int, def: CardDef) {
            p.spellTrapZones[zone] = inst(def, p).also { it.faceDown = true; it.setOnTurn = 3 }
        }
        if (hostile) {
            for (i in 0 until 5) monster(cpu, i, pick(monsters, 2 * i), Position.ATTACK)
            val yours = listOf(Position.ATTACK, Position.ATTACK, Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)
            for ((i, pos) in yours.withIndex()) monster(you, i, pick(monsters, 2 * i + 1), pos)
            for (i in 0 until 3) set(you, i, pick(traps.ifEmpty { spells }, i))
            for (i in 0 until 2) set(cpu, i, pick(traps.ifEmpty { spells }, i + 3))
            for (i in 0 until hand) cpu.hand += inst(pick(spells, i + 5), cpu)
            cpu.hand += inst(pick(monsters, 11), cpu)
        } else {
            for (i in 0 until 5) { set(cpu, i, pick(traps, i)); set(you, i, pick(traps, i + 5)) }
            for (i in 0 until 3) { monster(cpu, i, pick(monsters, 2 * i), Position.ATTACK); monster(you, i, pick(monsters, 2 * i + 1), Position.ATTACK) }
            for (i in 0 until 5) cpu.hand += inst(pick(if (i % 2 == 0) traps else spells, i + 10), cpu)
        }
        for (p in state.players) repeat(10) { p.deck += inst(pick(cards, 3 * it + p.index), p) }
        you.hand += inst(pick(cards, 7), you)
        you.hand += inst(pick(cards, 8), you)
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(97_200_001L))
        return Pos(state, engine)
    }

    /** 1ターンの深い読み（状態の読み）、いちばん重い1つの判断、上限で止めた判断、深く読んだ判断、ターンの時間（ms）。 */
    private class Turn(val deep: Long, val heaviest: Long, val stopped: Long, val decisions: Long, val ms: Long, val ended: Boolean)

    private fun turn(pos: Pos, plan: CpuReadingPlan): Turn {
        val tuning = CpuProduct.compose(plan.applyTo(CpuTuning.NEUTRAL))
        val ai = AiController(pos.engine, 1, tuning = tuning)
        val t0 = System.nanoTime()
        runBlocking { ai.playTurn() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val s = ai.deepStats
        return Turn(s.work, s.workPerDecision.maxOrNull() ?: 0L, s.exhausted, s.decisions, ms,
            pos.state.finished || pos.state.turnPlayerIndex == 0)
    }

    /**
     * どの候補の上限も、重い盤面のターンで固い：1ターンの深い読みは上限 + 上限に届いた判断の数（その判断の最後の読み1回ずつ）
     * まで、1つの判断は1つの判断の上限 + 1 まで。3つの盤面（[position]）：攻撃する・される相手の多い盤面（punish のカード、手札
     * 5 枚）、罠で埋まった盤面（traps）、効果の多い攻め合いの盤面（effects、手札 8 枚：C-hard が1ターン 600 万回に届く盤面）。
     * どの候補も、どれかの盤面で手間の上限（1つの判断か1ターンの）に届く（届かなければ、この確かめはその上限について何も言わない
     * ので失敗にする）。1ターン 600 万回の候補（C-hard・S）は、1ターンの上限を 30 万回にしたもの（同じ印と深さ）でも確かめる
     * （S は、どの盤面でも1つの判断の上限 200 万回のほうに先に届く）。
     */
    @Test
    fun `every candidate's cap is hard at the worst turn`() {
        val heavy = listOf(
            "hostile" to { position("punish", hostile = true) },
            "traps" to { position("traps", hostile = false) },
            "effects" to { position("effects", hostile = true, hand = 8) }
        )
        val rows = ArrayList<String>()
        val unreached = ArrayList<String>()
        for (plan in CpuReadingPlans.ALL.filter { it.turning != null }) {
            val tried = ArrayList(listOf(plan))
            // 1ターンの上限の大きい候補は、小さな上限でも（同じ印と深さで、1ターンの固い上限の効き方を見る）。
            if (plan.turning!!.depth.turnWork > 1_000_000L) tried += plan.withTurnWork(300_000L)
            for (p in tried) {
                val d = p.turning!!.depth
                var reached = false
                for ((where, make) in heavy) {
                    val r = turn(make(), p)
                    val hit = r.deep > d.turnWork || r.heaviest > d.decisionWork
                    rows += "${p.name} $where: deep reads ${r.deep} of ${d.turnWork}, heaviest decision ${r.heaviest} of ${d.decisionWork}, " +
                        "${r.stopped} of ${r.decisions} read decisions stopped by a limit, work cap ${if (hit) "reached" else "not reached"}, ${r.ms} ms"
                    assertTrue("${p.name} $where: the turn did not end", r.ended)
                    assertTrue("${p.name} $where: deep reads ${r.deep} over the turn's cap ${d.turnWork} + ${r.stopped}", r.deep <= d.turnWork + r.stopped)
                    assertTrue("${p.name} $where: a decision read ${r.heaviest}, over its cap ${d.decisionWork} + 1", r.heaviest <= d.decisionWork + 1)
                    if (hit) reached = true
                }
                if (!reached) unreached += p.name
            }
        }
        println("CpuReadingPlansTest (hard caps):\n  " + rows.joinToString("\n  ") + "\n  work cap not reached on any board: $unreached")
        assertTrue("work caps never reached: $unreached", unreached.isEmpty())
    }
}
