package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuFocus
import com.cardforge.game.CpuJudge
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuTurning
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.game.TurningSign
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlayObserver
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 時間を延ばさない強さ（t1）のスイッチ（[CpuFocus]）。
 * - デッキの残りの差（T1）：どちらが先にデッキ切れになるかを、デッキの枚数とターンの番だけで数える。数えるのは、固まった盤面の
 *   判断だけ（p2）。打ち方の局面は CpuProductPlayTest。
 * - ターンの山場だけ深く読む（T3、o1）：印の出た判断だけを読み、1ターンの読みの手間は固い上限を超えない。印が出なければ、
 *   スイッチを入れても製品の CPU と同じ対戦。いつも深く読む CPU では使わない。
 * - 既定は切ってある。
 */
class CpuFocusTest {

    private val lib = DefaultData.seed()

    /** 席 [turnOf] のターンで、席 0 のデッキが [deck0] 枚、席 1 のデッキが [deck1] 枚の盤面（ほかは空）。 */
    private fun board(deck0: Int, deck1: Int, turnOf: Int): GameState {
        val st = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        st.turnPlayerIndex = turnOf
        for ((p, n) in listOf(0 to deck0, 1 to deck1)) repeat(n) {
            st.players[p].deck += CardInstance("t1-$p-$it", CardDef(id = "t1-def-$p-$it", name = "山札", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000))
                .also { c -> c.ownerIndex = p }
        }
        return st
    }

    @Test
    fun `the default tuning has every focus switch off`() {
        assertEquals(CpuFocus.OFF, CpuTuning.NEUTRAL.focus)
        assertEquals(0.0, CpuFocus.OFF.deckRace, 0.0)
        assertTrue(CpuTuning.NEUTRAL.focus.off)
        assertTrue(CpuFocus.OFF.off)
        assertTrue(!CpuFocus(deckRace = 1.0).off)
        assertTrue(!CpuFocus(turning = CpuTurning()).off)
        assertNull(CpuTuning.NEUTRAL.focus.turning)
        assertNull(CpuFocus.OFF.turning)
        assertNull(CpuProduct.compose(CpuTuning.NEUTRAL).focus.turning)
    }

    @Test
    fun `the deck race term counts who runs out first`() {
        val me = 1
        // 自分のターン（引いたあと）で、どちらも 4 枚：次に引くのは相手なので、相手が先に尽きる（自分の勝ち）。
        val even = CpuJudge.deckRace(board(4, 4, turnOf = me), me, 600.0)
        assertTrue("even decks on my turn favour me: $even", even > 0.0)
        // 相手のほうが2枚多い：自分が先に尽きる。
        val st = board(4, 2, turnOf = me)
        val behind = CpuJudge.deckRace(st, me, 600.0)
        assertTrue("two cards behind is a loss: $behind", behind < 0.0)
        // 相手から見ると逆（相手のターンではないので、相手にとっては次に引くのが自分＝相手）。
        assertTrue(CpuJudge.deckRace(st, 1 - me, 600.0) > 0.0)
        // 差は ±3 枚で切る。
        assertEquals(CpuJudge.deckRace(board(9, 0, turnOf = me), me, 600.0), CpuJudge.deckRace(board(5, 0, turnOf = me), me, 600.0), 1e-9)
        // どちらのデッキも残りが多ければ数えない。
        assertEquals(0.0, CpuJudge.deckRace(board(CpuJudge.RACE_HORIZON, 20, turnOf = me), me, 600.0), 0.0)
    }

    /**
     * 数えるかは、判断の前の盤面で1度だけ決める（[CpuJudge.RaceGate]）：何も無い盤面の点数が決め、同じ決めを渡した点数は、盤面が
     * どう変わってもそれを使う。どちらかに打点のある盤面では数えない。
     */
    @Test
    fun `the deck race counts on a locked board only, decided once per decision`() {
        val me = 1
        val on = CpuTuning(focus = CpuFocus(deckRace = 600.0))
        fun monster(owner: Int, atk: Int, def: Int, at: Position) =
            CardInstance("t1-m$owner-$atk", CardDef(id = "t1-m$owner-$atk", name = "兵$atk", kind = CardKind.MONSTER, level = 4, atk = atk, def = def))
                .also { it.ownerIndex = owner; it.position = at }
        fun score(st: GameState, t: CpuTuning, gate: CpuJudge.RaceGate?) = CpuJudge.score(GameEngine(st, CpuSeats(st)), me, tuning = t, race = gate)
        val st = board(4, 2, turnOf = me).also { it.turn = 20; it.phase = Phase.MAIN1 }
        val race = CpuJudge.deckRace(st, me, 600.0)
        // 壁の前：固まった盤面（相手が出しそうな攻撃力 1500 にも倒されない）。
        st.players[me].monsterZones[0] = monster(me, 0, 2500, Position.DEFENSE)
        val gate = CpuJudge.RaceGate()
        assertEquals(race, score(st, on, gate) - score(st, CpuTuning.NEUTRAL, null), 1e-9)
        assertEquals(true, gate.locked)
        // 同じ判断の途中で攻め手が出ても（自分の打点ができる）、同じ決めを使う。
        st.players[me].monsterZones[1] = monster(me, 1800, 1000, Position.ATTACK)
        assertEquals(race, score(st, on, gate) - score(st, CpuTuning.NEUTRAL, null), 1e-9)
        // 次の判断では決め直す：打点があるので数えない。
        val next = CpuJudge.RaceGate()
        assertEquals(0.0, score(st, on, next) - score(st, CpuTuning.NEUTRAL, null), 1e-9)
        assertEquals(false, next.locked)
    }

    // ---- ターンの山場だけ深く読む（t1 の T3、o1） -----------------------------------------------------------------------

    /** 製品の組み立てに、ターンの山場の読み [turning] を載せたもの（null なら製品の CPU そのもの）。 */
    private fun withTurning(turning: CpuTurning?, depth: CpuDepth = CpuDepth.OFF): CpuTuning =
        CpuProduct.compose(CpuTuning.NEUTRAL).let { t -> t.copy(depth = depth, focus = t.focus.copy(turning = turning)) }

    /** t1 の手順 A：迷う攻撃だけを [CpuDepth.BATTLE] で読む、1つの判断・1ターンの固い上限 [budget]。 */
    private fun closeAttacks(budget: Long = 200_000L) =
        CpuTurning(setOf(TurningSign.CLOSE), CpuDepth.BATTLE.copy(turnWork = budget, decisionWork = budget))

    /** 席 0 の CPU、自分のターンごとの深い読みの手間、局ごとのログの要約、席 0 の攻撃の判断の数。 */
    private class Played(val made: List<AiController>, val perTurn: List<Long>, val digests: List<Long>, val strikes: Int)

    /** 席 0 を [t]、席 1 を製品の CPU にした [games] 局（[libName] のライブラリ、種 [seedBase] から）。 */
    private fun play(t: CpuTuning, games: Int, libName: String, seedBase: Long): Played {
        val lib = DeepLibraries.byName(libName)
        val made = ArrayList<AiController>()
        val perTurn = ArrayList<Long>()
        val digests = ArrayList<Long>()
        var strikes = 0
        val other = CpuProduct.compose(CpuTuning.NEUTRAL)
        for (g in 0 until games) {
            var c0: AiController? = null
            var before = 0L
            val f0 = SeatFactory { engine, state, seat, _ ->
                val c = AiController(engine, seat, tuning = t).also { c0 = it; made += it }
                c.onDecision = { what, _ -> if (what.startsWith("strike")) strikes++ }
                SelfPlaySeat(c, AiInteraction(state, seat, t))
            }
            val f1 = SeatFactory { engine, state, seat, _ -> SelfPlaySeat(AiController(engine, seat, tuning = other), AiInteraction(state, seat, other)) }
            val obs = object : SelfPlayObserver {
                override fun turnEnded(state: GameState, turn: Int, player: Int) {
                    val c = c0 ?: return
                    if (player == 0) perTurn += c.deepStats.work - before
                    before = c.deepStats.work
                }
            }
            val duel = SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g / 2) % 2], seedBase + g, g % 2)
            digests += CpuSelfPlay.play(duel, f0, f1, obs).digest
        }
        return Played(made, perTurn, digests, strikes)
    }

    /** 印が1度も出ない山場の読み（差の幅が負）を入れても、製品の CPU と同じ対戦になる：スイッチは印の出た判断のほか何も変えない。 */
    @Test
    fun `a turning-point reading whose sign never fires plays the product cpu's games`() {
        for ((name, seed) in listOf("beatdown" to 96_700_001L, "summon" to 96_700_101L)) {
            val never = play(withTurning(closeAttacks().copy(closeMargin = -1.0)), 4, name, seed)
            val product = play(withTurning(null), 4, name, seed)
            assertEquals("$name: a reading that never fires changed a game", product.digests, never.digests)
            assertEquals(0L, never.made.sumOf { it.deepStats.decisions })
        }
    }

    /** いつも深く読む CPU（[CpuTuning.depth] が深い）は、山場の読みを使わない：同じ深さのいつもの読みと同じ対戦。 */
    @Test
    fun `a cpu that always reads deeply ignores the turning-point switch`() {
        val with = play(withTurning(closeAttacks(), CpuDepth.BATTLE), 2, "beatdown", 96_700_201L)
        val without = play(withTurning(null, CpuDepth.BATTLE), 2, "beatdown", 96_700_201L)
        assertEquals(without.digests, with.digests)
    }

    /**
     * 迷う攻撃だけを読む（t1 の手順 A）：印が出た攻撃の判断だけを読み（読まない判断もある）、1ターンの読みの手間は固い上限を
     * 超えない（超えるのは、上限に届いた判断ごとに状態の読みが数回まで：[SLACK]）。
     */
    @Test
    fun `the close-attack reading reads only where the sign fires and stays within its per-turn budget`() {
        val budget = 200_000L
        val p = play(withTurning(closeAttacks(budget)), 4, "beatdown", 96_700_301L)
        val read = p.made.sumOf { it.deepStats.decisions }
        assertTrue("some attack decisions were read: $read of ${p.strikes}", read in 1 until p.strikes)
        val max = p.perTurn.maxOrNull() ?: 0L
        assertTrue("deep reads per own turn stay within the budget: max $max of $budget", max <= budget + SLACK)
    }

    /**
     * 固い上限は、効果の多い盤面でも守られる（t1 のレビューの T1-R3：柔らかい上限では、summon で上限 20 万回に1ターン 113 万回、
     * traps で 115 万回）。summon と traps を 32 局ずつ、上限 10 万回で、メインフェイズと攻撃の両方を読む。
     */
    @Test
    fun `on effect-heavy pools the per-turn work cap is hard`() {
        val budget = 100_000L
        val tight = CpuTurning(setOf(TurningSign.CLOSE), CpuDepth.LIGHT.copy(turnWork = budget, decisionWork = budget))
        for ((name, seed) in listOf("summon" to 96_710_001L, "traps" to 96_711_001L)) {
            val p = play(withTurning(tight), 32, name, seed)
            val read = p.made.sumOf { it.deepStats.decisions }
            val spent = p.made.sumOf { it.deepStats.exhausted }
            val max = p.perTurn.maxOrNull() ?: 0L
            println("CpuFocusTest: $name ${p.perTurn.size} own turns, deep reads per turn max $max of $budget, $read read, $spent stopped at the cap")
            assertTrue("$name: some turning points were read: $read", read > 0)
            assertTrue("$name: the cap was reached at least once, so the test means something: $spent", spent > 0)
            assertTrue("$name: deep reads per own turn stay within the budget: max $max of $budget", max <= budget + SLACK)
        }
    }

    private companion object {
        /** 固い上限で、1ターンに上限を超えてよい読みの数（上限に届いた判断ごとに数回。1ターンの判断の数より多くとる）。 */
        const val SLACK = 64L
    }
}
