package com.cardforge.ui

import com.cardforge.TestBoard
import com.cardforge.model.Phase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 盤面の中央の帯の「〇〇へ」（次のフェイズ）のボタンに書く行き先が、エンジンが実際に進む先と同じであること。
 * 行き先は画面が自分で並べている（nextPhaseOf）ので、エンジンの進め方（advancePhase）と食い違わないことを確かめる。
 */
class DuelStripTest {

    @Test
    fun `the button names the phase the engine really moves to`() {
        // エンドフェイズの次は相手のターン。それ以外のフェイズを、最初のターンとそれ以降で確かめる。
        for (turn in listOf(1, 2, 7)) {
            for (phase in Phase.all.filter { it != Phase.END }) {
                val (state, engine) = TestBoard.game(turn = turn, phase = phase)
                runBlocking { engine.advancePhase() }
                assertEquals("ターン$turn の ${phase.label} の次", state.phase, nextPhaseOf(phase, turn))
                assertEquals("同じターンのまま", turn, state.turn)
            }
        }
    }

    @Test
    fun `the first turn has no battle phase`() {
        assertEquals(Phase.MAIN2, nextPhaseOf(Phase.MAIN1, 1))
        assertEquals("メイン2へ", nextPhaseLabel(Phase.MAIN1, 1))
        assertEquals(Phase.BATTLE, nextPhaseOf(Phase.MAIN1, 2))
        assertEquals("バトルへ", nextPhaseLabel(Phase.MAIN1, 2))
    }

    @Test
    fun `the end phase has no next button`() {
        // エンドフェイズで「次へ」を出すと、「ターン終了」と同じことをするボタンが2つ並ぶ。
        assertNull(nextPhaseOf(Phase.END, 3))
        assertNull(nextPhaseLabel(Phase.END, 3))
    }

    @Test
    fun `every phase has a short name on the strip`() {
        // どのフェイズへ進むときも、ボタンの文言が作れる（名前の表に抜けが無い）。
        for (phase in Phase.all) {
            for (turn in 1..2) {
                val next = nextPhaseOf(phase, turn) ?: continue
                assertEquals(nextPhaseLabel(phase, turn)!!.endsWith("へ"), true)
                assertEquals(true, next.ordinal > phase.ordinal)
            }
        }
    }
}
