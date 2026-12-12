package com.cardforge.audio

import com.cardforge.data.AppSettings
import com.cardforge.ui.Feedback
import com.cardforge.ui.HeldSound
import com.cardforge.ui.SoundOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音を入れた瞬間の確かめの音が、音の用意の途中だというだけで消えないこと。
 *
 * 起動したときに音を切っていた人が音を入れると、その瞬間に音の用意（合成と読み込み）が始まる。
 * 以前は、すぐに頼んだ確かめの音（UI_CONFIRM）が、まだ読み込めていないので捨てられ、
 * 音を入れたのに何も鳴らなかった（端末では、読み込み完了の知らせが押した処理の後にしか来ないので、必ずそうなる）。
 */
class HeldSoundTest {

    /** 用意の途中の音の出口。読み込めた音だけ鳴らせる。取っておいた音は [loaded] のときに鳴らす。 */
    private class LoadingOutput : SoundOutput {
        val ready = HashSet<Sfx>()
        val played = ArrayList<String>()
        var clock = 0L
        val held = HeldSound { clock }
        var prepared = 0

        override fun prepare() {
            prepared++
        }

        override fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
            if (sfx !in ready) return false
            played += "$sfx"
            return true
        }

        override fun playWhenReady(sfx: Sfx, volume: Float, rate: Float): Boolean = playWhenReady(sfx, volume, rate) { true }

        override fun playWhenReady(sfx: Sfx, volume: Float, rate: Float, stillWanted: () -> Boolean): Boolean {
            if (play(sfx, volume, rate, limited = true)) return true
            held.hold(sfx, volume, rate, stillWanted)
            return true
        }

        /** [sfx] の読み込みが済んだ（SoundEngine では読み込み完了の知らせ）。 */
        fun loaded(sfx: Sfx) {
            ready += sfx
            held.take { it in ready }?.let { played += "${it.sfx} (held)" }
        }

        override val preparing: Boolean get() = true
    }

    @Test
    fun switchingSoundOnPlaysItsConfirmationOnceTheSoundIsLoaded() {
        var settings = AppSettings(soundOn = false)
        val out = LoadingOutput()
        val feedback = Feedback(out, null, { settings }, { 0L })
        // 設定のシートと、デュエルの上の帯の「効果音を出す」が行うこと。
        settings = settings.copy(soundOn = true)
        feedback.warmUp()
        feedback.sound(Sfx.UI_CONFIRM)
        assertTrue("nothing can be heard before loading", out.played.isEmpty())
        out.clock = 300
        out.loaded(Sfx.UI_CONFIRM)
        assertEquals(listOf("UI_CONFIRM (held)"), out.played)
        assertTrue(out.prepared >= 1)
    }

    @Test
    fun boardSoundsAskedWhileLoadingAreDroppedNotDelayed() {
        // 遅れて鳴る盤面の音は、絵とずれるので鳴らさない。
        val out = LoadingOutput()
        val feedback = Feedback(out, null, { AppSettings() }, { 0L })
        feedback.sound(Sfx.DAMAGE)
        out.loaded(Sfx.DAMAGE)
        assertTrue(out.played.isEmpty())
    }

    @Test
    fun theSoundTestDoesNotWait() {
        val out = LoadingOutput()
        val feedback = Feedback(out, null, { AppSettings() }, { 0L })
        feedback.preview(Sfx.UI_CONFIRM)
        out.loaded(Sfx.UI_CONFIRM)
        assertTrue(out.played.isEmpty())
    }

    @Test
    fun aHeldSoundIsTakenOnceAndOnlyWhenReady() {
        var now = 0L
        val held = HeldSound { now }
        held.hold(Sfx.UI_CONFIRM, 0.7f, 1f)
        assertNull("not loaded yet", held.take { false })
        val request = held.take { true }
        assertNotNull(request)
        assertEquals(Sfx.UI_CONFIRM, request!!.sfx)
        assertEquals(0.7f, request.volume, 0f)
        assertNull("only once", held.take { true })
    }

    @Test
    fun aHeldSoundThatWaitedTooLongIsDropped() {
        var now = 0L
        val held = HeldSound { now }
        held.hold(Sfx.UI_CONFIRM, 1f, 1f)
        now = HeldSound.WAIT_MS + 1
        assertNull(held.take { true })
        // 捨てたものは、後で読み込めても鳴らない。
        now = 0
        assertNull(held.take { true })
    }

    @Test
    fun onlyTheLastSoundIsHeld() {
        val held = HeldSound { 0L }
        held.hold(Sfx.UI_TAP, 1f, 1f)
        held.hold(Sfx.UI_CONFIRM, 1f, 1f)
        assertEquals(Sfx.UI_CONFIRM, held.take { true }?.sfx)
        assertNull(held.take { true })
        held.hold(Sfx.UI_TAP, 1f, 1f)
        held.clear()
        assertNull(held.take { true })
    }

    // レビュー b2（r5-05）：取っておいた音は、鳴らす直前にもう一度設定を見る。

    @Test
    fun switchingSoundOffBeforeTheHeldSoundIsLoadedKeepsItSilent() {
        var settings = AppSettings(soundOn = false)
        val out = LoadingOutput()
        val feedback = Feedback(out, null, { settings }, { 0L })
        // デュエルの上の帯の「効果音」を入れて（確かめの音を頼む）、読み込みが済む前にまた切る。
        settings = settings.copy(soundOn = true)
        feedback.sound(Sfx.UI_CONFIRM)
        settings = settings.copy(soundOn = false)
        out.clock = 300
        out.loaded(Sfx.UI_CONFIRM)
        assertTrue("played after the sound was switched off: ${out.played}", out.played.isEmpty())
    }

    @Test
    fun aHeldSoundNoLongerWantedIsDropped() {
        var wanted = true
        val held = HeldSound { 0L }
        held.hold(Sfx.UI_CONFIRM, 1f, 1f) { wanted }
        assertNull("not loaded yet", held.take { false })
        wanted = false
        assertNull(held.take { true })
        // 捨てたものは、また欲しくなっても鳴らない。
        wanted = true
        assertNull(held.take { true })
    }
}
