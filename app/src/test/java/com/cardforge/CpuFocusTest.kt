package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuFocus
import com.cardforge.game.CpuJudge
import com.cardforge.game.CpuTuning
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 時間を延ばさない強さ（t1）のスイッチ（[CpuFocus]）。
 * - デッキの残りの差（T1）：どちらが先にデッキ切れになるかを、デッキの枚数とターンの番だけで数える。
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
        assertTrue(CpuTuning.NEUTRAL.focus.off)
        assertTrue(CpuFocus.OFF.off)
        assertTrue(!CpuFocus(deckRace = 1.0).off)
    }

    @Test
    fun `the deck race term counts who runs out first`() {
        val me = 1
        // 自分のターン（引いたあと）で、どちらも 4 枚：次に引くのは相手なので、相手が先に尽きる（自分の勝ち）。
        val even = CpuJudge.deckRace(board(4, 4, turnOf = me), me, 600.0, open = false)
        assertTrue("even decks on my turn favour me: $even", even > 0.0)
        // 相手のほうが2枚多い：自分が先に尽きる。
        val st = board(4, 2, turnOf = me)
        val behind = CpuJudge.deckRace(st, me, 600.0, open = false)
        assertTrue("two cards behind is a loss: $behind", behind < 0.0)
        // 攻め合いで決まりそうな盤面では軽い。
        val open = CpuJudge.deckRace(st, me, 600.0, open = true)
        assertEquals(behind * CpuJudge.RACE_OPEN, open, 1e-9)
        // 相手から見ると逆（相手のターンではないので、相手にとっては次に引くのが自分＝相手）。
        assertTrue(CpuJudge.deckRace(st, 1 - me, 600.0, open = false) > 0.0)
        // 差は ±3 枚で切る。
        assertEquals(CpuJudge.deckRace(board(9, 0, turnOf = me), me, 600.0, open = false),
            CpuJudge.deckRace(board(5, 0, turnOf = me), me, 600.0, open = false), 1e-9)
        // どちらのデッキも残りが多ければ数えない。
        assertEquals(0.0, CpuJudge.deckRace(board(CpuJudge.RACE_HORIZON, 20, turnOf = me), me, 600.0, open = false), 0.0)
    }
}
