package com.cardforge.audio

import android.view.HapticFeedbackConstants
import com.cardforge.data.AppSettings
import com.cardforge.ui.Feedback
import com.cardforge.ui.Haptic
import com.cardforge.ui.HapticLimiter
import com.cardforge.ui.SoundOutput
import com.cardforge.ui.hapticConstantOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音と振動の窓口が、設定に従い、失敗しても黙るだけであることを確かめる。 */
class FeedbackTest {

    private class FakeOutput : SoundOutput {
        var prepared = 0
        val played = ArrayList<String>()
        var failing = false
        override fun prepare() {
            if (failing) throw IllegalStateException("no audio")
            prepared++
        }

        override fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
            played += "$sfx %.2f %.2f $limited".format(volume, rate)
            return true
        }

        override val preparing: Boolean get() = false
    }

    private var settings = AppSettings()
    private var clock = 1_000L
    private val output = FakeOutput()
    private val vibrations = ArrayList<Int>()
    private val feedback = Feedback(output, { vibrations += it }, { settings }, { clock })

    @Test
    fun soundUsesTheVolumeFromSettings() {
        settings = AppSettings(soundVolume = 0.5f)
        feedback.sound(Sfx.SUMMON)
        feedback.sound(Sfx.DRAW, volume = 0.5f, rate = 1.15f)
        assertEquals(listOf("SUMMON 0.50 1.00 true", "DRAW 0.25 1.15 true"), output.played)
    }

    @Test
    fun soundOffPlaysNothingAndNeverPreparesTheEngine() {
        settings = AppSettings(soundOn = false)
        feedback.sound(Sfx.SUMMON)
        feedback.both(Sfx.VICTORY, Haptic.CONFIRM)
        feedback.warmUp()
        assertFalse(feedback.preview(Sfx.SUMMON))
        assertEquals(0, output.prepared)
        assertTrue(output.played.isEmpty())
        // 振動は音とは別の設定。
        assertEquals(1, vibrations.size)
    }

    @Test
    fun turningSoundOnPreparesTheEngineOnFirstUse() {
        settings = AppSettings(soundOn = false)
        feedback.sound(Sfx.UI_TAP)
        settings = AppSettings(soundOn = true)
        feedback.sound(Sfx.UI_TAP)
        assertEquals(1, output.prepared)
        assertEquals(1, output.played.size)
    }

    @Test
    fun previewBypassesTheLimiter() {
        assertTrue(feedback.preview(Sfx.VICTORY))
        assertEquals(listOf("VICTORY 0.70 1.00 false"), output.played)
    }

    @Test
    fun audioFailureStaysSilent() {
        output.failing = true
        feedback.sound(Sfx.SUMMON)
        assertFalse(feedback.preview(Sfx.SUMMON))
        feedback.warmUp()
        val broken = Feedback(output, { throw IllegalStateException("no vibrator") }, { settings }, { clock })
        broken.haptic(Haptic.TAP)
        assertTrue(output.played.isEmpty())
    }

    @Test
    fun hapticsOffDoesNothing() {
        settings = AppSettings(hapticsOn = false)
        feedback.haptic(Haptic.HEAVY)
        feedback.both(Sfx.DEFEAT, Haptic.REJECT)
        assertTrue(vibrations.isEmpty())
        // 音は振動とは別の設定。
        assertEquals(1, output.played.size)
    }

    @Test
    fun silentFeedbackDoesNothing() {
        Feedback.Silent.sound(Sfx.SUMMON)
        Feedback.Silent.haptic(Haptic.TAP)
        Feedback.Silent.both(Sfx.VICTORY, Haptic.CONFIRM)
        assertFalse(Feedback.Silent.preview(Sfx.SUMMON))
        assertFalse(Feedback.Silent.soundPreparing)
    }

    @Test
    fun hapticsAreAtMostOnePer80Ms() {
        feedback.haptic(Haptic.TAP)
        clock += 30
        feedback.haptic(Haptic.TAP)
        feedback.haptic(Haptic.TICK)
        clock += 49
        feedback.haptic(Haptic.TICK)
        assertEquals(1, vibrations.size)
        clock += 1
        feedback.haptic(Haptic.TICK)
        assertEquals(listOf(HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.CLOCK_TICK), vibrations)
    }

    @Test
    fun aStrongerHapticIsNotLostBehindAWeakerOne() {
        // 攻撃が当たった手応え（TAP）の 32ms 後に、大ダメージ（HEAVY）が来る。強い方は落とさない。
        feedback.haptic(Haptic.TAP)
        clock += 32
        feedback.haptic(Haptic.HEAVY)
        assertEquals(listOf(HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.LONG_PRESS), vibrations)
        // 強い振動の後は、同じ強さも弱いものも、間が空くまで出さない。
        clock += 40
        feedback.haptic(Haptic.HEAVY)
        feedback.haptic(Haptic.TAP)
        feedback.haptic(Haptic.TICK)
        assertEquals(2, vibrations.size)
        clock += 40
        feedback.haptic(Haptic.TICK)
        assertEquals(3, vibrations.size)

        // 弱い順に続けて来ても、80ms の間に通るのは強くなっていく分だけ（最大で3回）。
        val limiter = HapticLimiter { clock }
        clock += 1000
        assertTrue(limiter.allow(Haptic.TICK))
        assertTrue(limiter.allow(Haptic.TAP))
        assertTrue(limiter.allow(Haptic.HEAVY))
        assertFalse(limiter.allow(Haptic.HEAVY))
        assertFalse(limiter.allow(Haptic.TICK))
    }

    @Test
    fun resultHapticIsNeverLostAndIsNotBlurredByOthers() {
        val limiter = HapticLimiter { clock }
        assertTrue(limiter.allow(Haptic.TICK))
        clock += 10
        // 直前に軽い振動があっても、勝敗の振動は出す。
        assertTrue(limiter.allow(Haptic.CONFIRM))
        clock += 10
        assertFalse(limiter.allow(Haptic.CONFIRM))
        clock += 200
        // 勝敗の振動が鳴っている間は、盤面の残りの振動を出さない。
        assertFalse(limiter.allow(Haptic.TAP))
        assertFalse(limiter.allow(Haptic.HEAVY))
        clock += 100
        assertTrue(limiter.allow(Haptic.TAP))
    }

    @Test
    fun hapticLimiterSurvivesAClockThatJumpsBack() {
        val limiter = HapticLimiter { clock }
        clock = 50_000
        assertTrue(limiter.allow(Haptic.TAP))
        clock = 100
        assertTrue(limiter.allow(Haptic.TAP))
    }

    @Test
    fun hapticKindsMapToPlatformConstants() {
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, hapticConstantOf(Haptic.TICK, 34))
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, hapticConstantOf(Haptic.TAP, 34))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, hapticConstantOf(Haptic.HEAVY, 34))
        assertEquals(HapticFeedbackConstants.CONFIRM, hapticConstantOf(Haptic.CONFIRM, 30))
        assertEquals(HapticFeedbackConstants.REJECT, hapticConstantOf(Haptic.REJECT, 30))
        // Android 10 以前には CONFIRM / REJECT が無いので、近いもので代える。
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, hapticConstantOf(Haptic.CONFIRM, 29))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, hapticConstantOf(Haptic.REJECT, 26))
    }
}
