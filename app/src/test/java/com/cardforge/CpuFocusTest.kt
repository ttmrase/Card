package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuFocus
import com.cardforge.game.CpuJudge
import com.cardforge.game.CpuTuning
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 時間を延ばさない強さ（t1）のスイッチ（[CpuFocus]）。
 * - デッキの残りの差（T1）：どちらが先にデッキ切れになるかを、デッキの枚数とターンの番だけで数える。数えるのは、固まった盤面の
 *   判断だけ（p2）。打ち方の局面は CpuProductPlayTest。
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
}
