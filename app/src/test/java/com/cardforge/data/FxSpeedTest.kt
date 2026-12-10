package com.cardforge.data

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.ui.DuelFx
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * 設定の「演出の速さ」が演出の長さ・間・山場に効くことと、
 * 端末の「アニメーションを無効にする」で演出が消えないことを確かめる。
 *
 * 画面は出さず、コマの時計を手で 16ms ずつ進めて、演出が始まってから終わるまでを計る。
 */
class FxSpeedTest {

    /** 計った結果。時刻はすべて、手で進めたコマの時刻（ms）。 */
    private class Timeline {
        val starts = mutableListOf<Pair<BoardSignalKind, Long>>()
        val cues = mutableListOf<Pair<BoardSignalKind, Long>>()
        val ends = mutableListOf<Long>()
    }

    private fun play(
        speed: Float,
        systemScale: Float? = null,
        frames: Int = 260,
        signals: GameState.() -> Unit
    ): Timeline = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        val fx = DuelFx(state)
        fx.speed = speed
        val clock = BroadcastFrameClock()
        var context: CoroutineContext = clock
        if (systemScale != null) {
            context += object : MotionDurationScale {
                override val scaleFactor: Float = systemScale
            }
        }
        val line = Timeline()
        var now = 0L
        state.signals()
        val job = launch(context) {
            fx.run(
                onStart = { line.starts += it.kind to now },
                onCue = { line.cues += it.kind to now }
            )
        }
        var playing = 0
        repeat(frames) {
            repeat(6) { yield() }
            now += 16
            clock.sendFrame(now * 1_000_000)
            repeat(6) { yield() }
            Snapshot.sendApplyNotifications()
            // 再生中の数が減ったコマを、演出の終わりとして記録する。
            val count = fx.playing.size
            if (count < playing) repeat(playing - count) { line.ends += now }
            playing = count
        }
        job.cancel()
        line
    }

    private fun damage(speed: Float, systemScale: Float? = null): Long {
        val line = play(speed, systemScale) {
            signal(BoardSignalKind.DAMAGE, "A", playerIndex = 0, amount = 300, lifeBefore = 8000)
        }
        assertEquals("the effect started once", 1, line.starts.size)
        assertEquals("the effect ended once", 1, line.ends.size)
        return line.ends[0] - line.starts[0].second
    }

    /** コマは 16ms 刻みなので、始まりと終わりで合わせて 3 コマまでのずれを認める。 */
    private fun assertAbout(expected: Int, actual: Long) {
        assertTrue("expected about $expected ms but was $actual ms", actual in expected..(expected + 48))
    }

    @Test
    fun `effect length follows the speed setting`() {
        val base = DuelFx.durationOf(BoardSignalKind.DAMAGE)
        assertAbout(base, damage(FxSpeed.NORMAL.factor))
        assertAbout((base / FxSpeed.FAST.factor).toInt(), damage(FxSpeed.FAST.factor))
        assertAbout((base / FxSpeed.FASTEST.factor).toInt(), damage(FxSpeed.FASTEST.factor))
    }

    @Test
    fun `system animations off does not erase the effect`() {
        val base = DuelFx.durationOf(BoardSignalKind.DAMAGE)
        // 端末側が 0 倍でも、演出は消えずに「最速」の長さで流れる。
        assertAbout((base / DuelFx.REDUCED_MOTION_SPEED).toInt(), damage(FxSpeed.NORMAL.factor, systemScale = 0f))
        assertAbout((base / DuelFx.REDUCED_MOTION_SPEED).toInt(), damage(FxSpeed.FASTEST.factor, systemScale = 0f))
    }

    @Test
    fun `a slower or faster system animation scale does not change the effect`() {
        val base = DuelFx.durationOf(BoardSignalKind.DAMAGE)
        assertAbout(base, damage(FxSpeed.NORMAL.factor, systemScale = 0.5f))
        assertAbout(base, damage(FxSpeed.NORMAL.factor, systemScale = 2f))
    }

    @Test
    fun `the gap to the next effect follows the speed setting`() {
        fun gap(speed: Float): Long {
            val line = play(speed) {
                repeat(2) { signal(BoardSignalKind.DRAW, "A", playerIndex = 0, amount = 1) }
            }
            assertEquals(2, line.starts.size)
            return line.starts[1].second - line.starts[0].second
        }
        // 次の演出は「間」のあと、盤面の並べ直しを待つ 2 コマを挟んで始まる。
        val base = DuelFx.gapOf(BoardSignalKind.DRAW)
        val normal = gap(FxSpeed.NORMAL.factor)
        val fastest = gap(FxSpeed.FASTEST.factor)
        assertTrue("normal gap was $normal ms", normal in base..(base + 80))
        val expected = (base / FxSpeed.FASTEST.factor).toInt()
        assertTrue("fastest gap was $fastest ms", fastest in expected..(expected + 80))
        assertTrue(fastest < normal)
    }

    @Test
    fun `the impact cue moves with the speed`() {
        fun cue(speed: Float): Long {
            val line = play(speed) { signal(BoardSignalKind.ATTACK, "A", playerIndex = 0) }
            assertEquals(1, line.cues.size)
            return line.cues[0].second - line.starts[0].second
        }
        val at = DuelFx.durationOf(BoardSignalKind.ATTACK) * DuelFx.cueOf(BoardSignalKind.ATTACK)
        assertAbout(at.toInt(), cue(FxSpeed.NORMAL.factor))
        assertAbout((at / FxSpeed.FASTEST.factor).toInt(), cue(FxSpeed.FASTEST.factor))
    }

    @Test
    fun `a broken speed value falls back to a sane one`() {
        // 0 や NaN が来ても、止まったり一瞬で終わったりしない。
        assertAbout(DuelFx.durationOf(BoardSignalKind.DAMAGE), damage(Float.NaN))
        val slowest = damage(0f)
        assertTrue("was $slowest ms", slowest in 1000..4100)
        assertTrue(damage(1000f) >= DuelFx.MIN_DURATION_MS)
    }
}
