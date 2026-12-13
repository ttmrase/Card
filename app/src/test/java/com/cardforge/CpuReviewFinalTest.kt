package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU の重さ（レビュー b7 の最後の見直し r-final の RF-1）。
 *
 * - 1つの判断は、点数（[CpuJudge.score]）がエンジンに尋ねた手間（[CpuReadMeter]：回数 × 盤面の重さの2乗）が
 *   [SCORE_WORK_PER_DECISION] を超えたら、残りの手を試さない。効果を与える永続効果が何枚もある盤面では、問い合わせ1回が重く、
 *   8手を試す判断が 0.5 秒かかっていた（スナップショットの番号で数える手間には出ない）。
 * - 画面で打つとき、エンジンにフェイズを進めさせる前に画面へ順番を譲る。最後の「もしも」とフェイズの切り替わりが1つの仕事に
 *   なり、画面が 300 ms 以上止まっていた。
 *
 * 席 0 が人、席 1 が CPU。両方の問い合わせを [AiInteraction] が答える（[CpuSeats]）。
 */
class CpuReviewFinalTest {
    private val lib = DefaultData.seed()

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    /** CPU のターン 4 のドローフェイズ。山札は打てない上級モンスター。 */
    private fun cpuTurn(block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(6) { p.deck += vanilla("山札${p.index}-$it", 2500, 2000, p, level = 7) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg clauses: EffectClause) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = clauses.toList())))
            .also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance) {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, Position.ATTACK)
        m.summonedOnTurn = 2
    }

    private fun Pos.playCpuTurn(ai: AiController) = runBlocking { ai.playTurn() }

    /**
     * 効果を与える永続の魔法が4枚表で置かれ、墓地にカードの多い盤面。エンジンは問い合わせのたびに、カードごとに与えられた効果を
     * 探す。CPU の手札には、試せる手（小さな回復の魔法と、召喚できるモンスター）が8つより多くある。
     */
    private fun heavyBoard() = cpuTurn {
        val everyone = CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
        repeat(4) { i ->
            val given = EffectClause(mode = ActivationMode.CONTINUOUS,
                actions = listOf(ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, delta = 100)))
            cpu.spellTrapZones[i] = spell("授けの陣$i", cpu, EffectClause(mode = ActivationMode.CONTINUOUS,
                actions = listOf(GrantEffectAction(everyone, given)))).also { it.setOnTurn = 2 }
        }
        repeat(15) { cpu.graveyard += vanilla("墓地C$it", 100 * it, 100, cpu); you.graveyard += vanilla("墓地Y$it", 100 * it, 100, you) }
        repeat(2) { field(cpu, vanilla("兵$it", 1200 + 100 * it, 1000, cpu)) }
        repeat(2) { field(you, vanilla("相手の兵$it", 1300 + 100 * it, 1000, you)) }
        repeat(6) { cpu.hand += spell("祈り$it", cpu, EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100 + it)))) }
        repeat(2) { cpu.hand += vanilla("新兵$it", 1000 + 100 * it, 800, cpu) }
    }

    /** 何もしない盤面の点数1回が尋ねる手間（この盤面の重さで）。 */
    private fun oneScore(p: Pos): Long {
        runBlocking { p.engine.advancePhase() }
        val meter = CpuReadMeter()
        CpuSandbox(p.state, 1).read { CpuJudge.score(this, 1, meter = meter) }
        return meter.units
    }

    @Test
    fun `RF-1 a decision stops trying moves once the score's engine reads pass the budget`() {
        val one = oneScore(heavyBoard())
        assertTrue("one score costs $one", one > 0)
        assertTrue("the board is heavy: one score costs $one of $SCORE_WORK_PER_DECISION", one * 4 > SCORE_WORK_PER_DECISION)

        // 上限なし：1つの判断で8手まで試す。
        val wide = heavyBoard()
        val wideAi = AiController(wide.engine, 1, scoreWorkPerDecision = Long.MAX_VALUE)
        wide.playCpuTurn(wideAi)
        val wideSims = wideAi.work.perDecision.map { it.sims }
        assertTrue("without the budget a decision tries many moves: $wideSims", wideSims.max() >= MAX_SIMS_PER_DECISION)

        // 既定の上限：何もしない盤面の1回と、上限に届くまでの手。上限を超えてから試すのは、超えた1手だけ。
        val p = heavyBoard()
        val ai = AiController(p.engine, 1)
        p.playCpuTurn(ai)
        val decisions = ai.work.perDecision.filter { it.sims > 0 }
        assertTrue(decisions.isNotEmpty())
        assertTrue("units per decision ${decisions.map { it.scoreUnits }} (one score $one)",
            decisions.all { it.scoreUnits < SCORE_WORK_PER_DECISION + 3 * one })
        assertTrue("the budget ends a decision earlier: ${decisions.map { it.sims }} vs $wideSims",
            decisions.maxOf { it.sims } < wideSims.max())

        // 小さい上限：何もしない盤面の1回で超えるので、1つの判断で試すのは1手だけ。
        val q = heavyBoard()
        val small = AiController(q.engine, 1, scoreWorkPerDecision = one / 2)
        q.playCpuTurn(small)
        assertTrue("${small.work.perDecision.map { it.sims }}", small.work.perDecision.all { it.sims <= 2 })
    }

    @Test
    fun `RF-1 on an ordinary board the budget changes no move`() {
        fun light() = cpuTurn {
            field(you, vanilla("相手の剣士", 1500, 1000, you))
            repeat(4) { cpu.hand += spell("祈り$it", cpu, EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100 + it)))) }
            cpu.hand += spell("火球", cpu, EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))))
            repeat(3) { cpu.hand += vanilla("新兵$it", 1000 + 300 * it, 800, cpu) }
        }
        val a = light()
        a.playCpuTurn(AiController(a.engine, 1))
        val b = light()
        b.playCpuTurn(AiController(b.engine, 1, scoreWorkPerDecision = Long.MAX_VALUE))
        fun moves(p: Pos) = p.state.logEntries.filter { it.actor == 1 }.map { it.kind to it.cards.map { c -> c.card.card.name } }
        assertTrue(moves(a).isNotEmpty())
        assertEquals(moves(b), moves(a))
    }

    /**
     * 画面で打つとき、最後の「もしも」のあと、エンジンがフェイズを進める前に、同じスレッドのほかの仕事（画面の描画）へ順番を
     * 譲る。メインフェイズ1・バトルフェイズ・メインフェイズ2の終わりで。
     */
    @Test
    fun `RF-1 the cpu yields after its last what-if, before the engine changes the phase`() {
        val p = cpuTurn {
            field(you, vanilla("相手の剣士", 1000, 1000, you))
            field(cpu, vanilla("突撃兵", 1800, 1000, cpu))
            repeat(3) { cpu.hand += spell("祈り$it", cpu, EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100 + it)))) }
            cpu.hand += vanilla("新兵", 1200, 800, cpu)
        }
        // 「もしも」の数を、フェイズが変わったときに覚える（間を置いたあとの合図 = pacer）。
        val runsWhenEntered = HashMap<Phase, Long>()
        lateinit var ai: AiController
        ai = AiController(p.engine, 1, pauseMillis = 1, pacer = {
            runsWhenEntered.putIfAbsent(p.state.phase, ai.sandbox.runs)
        }, pauseScale = { 1_000_000f })
        val ticks = ArrayList<Pair<Phase, Long>>()
        runBlocking {
            val ticker = launch { while (true) { ticks += p.state.phase to ai.sandbox.runs; yield() } }
            ai.playTurn()
            ticker.cancel()
        }
        val battle = runsWhenEntered[Phase.BATTLE]
        val main2 = runsWhenEntered[Phase.MAIN2]
        assertTrue("phases seen: $runsWhenEntered", battle != null && main2 != null)
        assertTrue("MAIN1 tried no move: $runsWhenEntered", battle!! > 0)
        // メインフェイズ1の最後の「もしも」のあとに、画面の番があった（それまでの番は、どれも「もしも」の前）。
        assertTrue("no turn for the screen after the last what-if of MAIN1: $ticks", ticks.any { it.first == Phase.MAIN1 && it.second == battle })
        // バトルフェイズを終える前にも。
        assertTrue("no turn for the screen in the battle phase: $ticks", ticks.any { it.first == Phase.BATTLE })
        // メインフェイズ2の最後の「もしも」のあと、ターンを終える前にも。
        val last = ai.sandbox.runs
        assertTrue("no turn for the screen after the last what-if of MAIN2: $ticks", ticks.any { it.first == Phase.MAIN2 && it.second == last })
    }
}
