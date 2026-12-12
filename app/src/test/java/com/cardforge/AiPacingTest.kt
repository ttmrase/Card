package com.cardforge

import com.cardforge.TestBoard.monster
import com.cardforge.data.FxSpeed
import com.cardforge.game.*
import com.cardforge.model.Phase
import com.cardforge.ui.DuelFx
import com.cardforge.ui.FxPlay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

/**
 * CPU のターンの間（duel-ux-16、duel-fx-05、y1 の依頼）。何が見えたかと演出の速さだけで決まり、
 * 何も起きなかった手のあとは待たず、最速でも短すぎず、負にもならないこと。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AiPacingTest {

    private val base = 350L

    @Test
    fun `nothing visible means no wait at all`() {
        for (step in AiStep.entries) for (speed in FxSpeed.entries) {
            val quiet = AiStepOutcome(step, signals = 0, phaseChanged = false)
            assertFalse(AiPacing.waitsForPresentation(quiet))
            assertEquals(0L, AiPacing.pauseAfter(quiet, base, speed.factor))
        }
    }

    @Test
    fun `a visible step waits its share of the base pause divided by the effect speed`() {
        for (step in AiStep.entries) {
            for (speed in FxSpeed.entries) {
                val seen = AiStepOutcome(step, signals = 2, phaseChanged = false)
                assertTrue(AiPacing.waitsForPresentation(seen))
                val expected = (base * step.weight / speed.factor).roundToLong()
                assertEquals("$step $speed", expected, AiPacing.pauseAfter(seen, base, speed.factor))
            }
            // 速くするほど短く（同じか短く）なる。
            val pauses = FxSpeed.entries.map { AiPacing.pauseAfter(AiStepOutcome(step, 1, false), base, it.factor) }
            assertEquals(pauses.sortedDescending(), pauses)
        }
        // フェイズが変わっただけでも、見えたことになる。
        assertEquals(140L, AiPacing.pauseAfter(AiStepOutcome(AiStep.PHASE, 0, phaseChanged = true), base, 1f))
    }

    @Test
    fun `the fastest setting keeps a real pause and odd speeds never give a negative or huge one`() {
        for (step in AiStep.entries) {
            val seen = AiStepOutcome(step, 1, false)
            // 設定の「最速」でも、見届ける間は残る（いちばん短いフェイズの手で 56ms）。
            assertTrue(AiPacing.pauseAfter(seen, base, FxSpeed.FASTEST.factor) >= 56)
            for (odd in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -3f, 0.0001f, 1000f, 10_000f)) {
                val pause = AiPacing.pauseAfter(seen, base, odd)
                assertTrue("$step $odd -> $pause", pause in 0..base * 2)
            }
            // テストの AI（基本の間 0、または大きな倍率）は待たない。
            assertEquals(0L, AiPacing.pauseAfter(seen, 0, 1f))
            assertEquals(0L, AiPacing.pauseAfter(seen, -5, 1f))
            assertEquals(0L, AiPacing.pauseAfter(seen, base, 10_000f))
            assertEquals(0L, AiPacing.pauseAfter(seen, base, Float.POSITIVE_INFINITY))
            // 遅すぎる倍率でも、基本の間の2倍まで。
            assertEquals(base * 2, AiPacing.pauseAfter(AiStepOutcome(AiStep.TURN_START, 1, true), base, 0.0001f))
        }
        assertEquals(1f, AiPacing.sanitizedSpeed(Float.NaN))
        assertEquals(1f, AiPacing.sanitizedSpeed(-2f))
        assertEquals(0.25f, AiPacing.sanitizedSpeed(0.01f))
    }

    // --- CPU が実際に置く間（コルーチンの仮の時計で計る） ----------------------

    /** CPU（B）の番の盤面。A はデッキに1枚だけ持つ（ターンが回ってきても負けない）。 */
    private fun aiTurn(): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "CPU")))
        state.turnPlayerIndex = 1
        state.turn = 2
        state.phase = Phase.MAIN1
        state.players[0].deck += monster("山札")
        return state to GameEngine(state, AiInteraction(state, 1))
    }

    @Test
    fun `a turn where the cpu does nothing waits only for the turn start and the phase changes`() = runTest {
        for (speed in FxSpeed.entries) {
            val (state, engine) = aiTurn()
            var waits = 0
            val ai = AiController(engine, 1, base, pacer = { waits++ }, pauseScale = { speed.factor })
            val start = currentTime

            ai.playTurn()

            // ターンの始まり、メインフェイズ1 → バトルフェイズ、バトルフェイズ → メインフェイズ2（とセット）。
            // 召喚できるモンスターがいない「召喚」の手では、待ちも間も無い。
            assertEquals("$speed: 演出を待った回数", 3, waits)
            val expected = listOf(AiStep.TURN_START, AiStep.PHASE, AiStep.SET_CARDS)
                .sumOf { AiPacing.pauseAfter(AiStepOutcome(it, 1, true), base, speed.factor) }
            assertEquals("$speed: 置いた間の合計", expected, currentTime - start)
            assertEquals("ターンを終えている", 0, state.turnPlayerIndex)
        }
    }

    @Test
    fun `each visible move gets its own pause`() = runTest {
        val (state, engine) = aiTurn()
        state.players[1].hand += monster("突撃兵", atk = 1500, def = 1000)
        var waits = 0
        val ai = AiController(engine, 1, base, pacer = { waits++ }, pauseScale = { 1f })
        val start = currentTime

        ai.playTurn()

        // ターンの始まり、召喚、フェイズ、直接攻撃、終わりのセット。
        assertEquals(5, waits)
        assertEquals(350L + 245L + 140L + 280L + 175L, currentTime - start)
        assertEquals("直接攻撃が通っている", 6500, state.players[0].life)
        assertEquals("ターンは A に移っている", 0, state.turnPlayerIndex)
    }

    // --- 演出の「追いついた」 -------------------------------------------------

    @Test
    fun `the cpu resumes once every effect is past its climax and nothing is queued`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        val fx = DuelFx(state)
        assertTrue("何も無ければ追いついている", fx.caughtUp)

        state.signal(BoardSignalKind.DRAW, "A", playerIndex = 0, amount = 1)
        assertFalse("待ち行列に残っている", fx.caughtUp)
        val signal = state.signals.removeAt(0)
        val play = FxPlay(signal, 460, null, null, null)
        fx.playing += play
        assertFalse(fx.caughtUp)
        play.progress.snapTo(DuelFx.SETTLE_AT)
        assertFalse("操作を受け付ける所（0.6）ではまだ", fx.caughtUp)
        play.progress.snapTo(DuelFx.AI_RESUME_AT)
        assertTrue(fx.caughtUp)
        assertFalse("最後まで済んだわけではない", fx.idle)
    }
}
