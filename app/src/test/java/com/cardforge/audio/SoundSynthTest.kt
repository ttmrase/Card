package com.cardforge.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 効果音の合成が、端末で鳴らしても困らない波形を返すことを確かめる。 */
class SoundSynthTest {

    private val rendered: Map<Sfx, FloatArray> = Sfx.entries.associateWith { SoundSynth.render(it) }

    @Test
    fun everySoundHasASensibleLength() {
        rendered.forEach { (sfx, x) ->
            val ms = x.size * 1000 / SoundSynth.SAMPLE_RATE
            assertTrue("$sfx is $ms ms", ms in 20..1250)
        }
        val total = rendered.values.sumOf { it.size } / SoundSynth.SAMPLE_RATE.toDouble()
        assertTrue("all sounds together are $total s", total < 20.0)
    }

    @Test
    fun samplesAreFiniteAndNeverClip() {
        rendered.forEach { (sfx, x) ->
            assertTrue("$sfx has NaN/Inf", x.all { it.isFinite() })
            val peak = x.maxOf { abs(it) }
            assertTrue("$sfx peak $peak", peak <= 0.96f)
            assertEquals("$sfx peak", sfx.peak, peak, 0.01f)
            val pcm = SoundSynth.pcm16(x)
            assertEquals("$sfx clipped samples", 0, pcm.count { abs(it.toInt()) >= 32767 })
        }
    }

    @Test
    fun startsAndEndsAtZeroSoNothingClicks() {
        rendered.forEach { (sfx, x) ->
            val pcm = SoundSynth.pcm16(x)
            assertEquals("$sfx first sample", 0, pcm.first().toInt())
            assertEquals("$sfx last sample", 0, pcm.last().toInt())
            val lastMs = pcm.takeLast(SoundSynth.SAMPLE_RATE / 1000).maxOf { abs(it.toInt()) }
            assertTrue("$sfx last 1 ms reaches $lastMs", lastMs <= 64)
            // 終わりに向かって下がっていること（最後の 12ms は、その前の 12ms より小さい）。
            val n = SoundSynth.SAMPLE_RATE * 12 / 1000
            val tail = rms(x, x.size - n, x.size)
            val before = rms(x, x.size - 2 * n, x.size - n)
            assertTrue("$sfx does not fade out", tail <= before + 1e-6)
        }
    }

    @Test
    fun noDcOffset() {
        rendered.forEach { (sfx, x) ->
            val mean = x.sumOf { it.toDouble() } / x.size
            assertTrue("$sfx DC $mean", abs(mean) < 0.002)
        }
    }

    @Test
    fun loudnessIsBalancedWithinEachTier() {
        val loud = rendered.mapValues { (_, x) -> db(maxWindowRms(x, 50)) }
        val mean = Sfx.Tier.entries.associateWith { tier ->
            loud.filterKeys { it.tier == tier && it != Sfx.UI_TAP }.values.average()
        }
        // 段どうしの順番: 大きな出来事ほど大きい。
        assertTrue(mean.toString(), mean.getValue(Sfx.Tier.MAJOR) > mean.getValue(Sfx.Tier.MID) + 1.0)
        assertTrue(mean.toString(), mean.getValue(Sfx.Tier.MID) > mean.getValue(Sfx.Tier.MINOR) + 1.5)
        assertTrue(mean.toString(), mean.getValue(Sfx.Tier.MINOR) > mean.getValue(Sfx.Tier.UI) + 0.5)
        // 段の中のばらつき。
        loud.forEach { (sfx, v) ->
            if (sfx == Sfx.UI_TAP) return@forEach
            assertTrue("$sfx is $v dB, tier mean ${mean.getValue(sfx.tier)}", abs(v - mean.getValue(sfx.tier)) <= 4.5)
        }
        // 絶対値の枠（50ms の実効値）。
        loud.forEach { (sfx, v) -> assertTrue("$sfx is $v dB", v in -28.0..-7.0) }
    }

    @Test
    fun energySitsWhereAPhoneSpeakerCanPlayIt() {
        rendered.forEach { (sfx, x) ->
            val s = Spectrum(x)
            assertTrue("$sfx centroid ${s.centroid}", s.centroid in 350.0..4500.0)
            assertTrue("$sfx has only ${s.share(300.0, 5000.0)} of its energy in 300-5000 Hz", s.share(300.0, 5000.0) >= 0.55)
            assertTrue("$sfx has ${s.share(5000.0, 22050.0)} above 5 kHz", s.share(5000.0, 22050.0) <= 0.35)
        }
    }

    @Test
    fun attacksAreImmediateAndSwellsAreSlow() {
        fun onsetMs(sfx: Sfx): Double {
            val x = rendered.getValue(sfx)
            val peak = x.maxOf { abs(it) }
            return x.indexOfFirst { abs(it) > peak * 0.1f } * 1000.0 / SoundSynth.SAMPLE_RATE
        }
        listOf(Sfx.ATTACK_HIT, Sfx.DESTROY, Sfx.DAMAGE, Sfx.DAMAGE_BIG, Sfx.UI_TAP, Sfx.CARD_SELECT, Sfx.SET).forEach {
            assertTrue("$it onset ${onsetMs(it)} ms", onsetMs(it) < 3.0)
        }
        listOf(Sfx.SUMMON, Sfx.ATTACK_SWING, Sfx.BANISH, Sfx.DUEL_START).forEach {
            assertTrue("$it onset ${onsetMs(it)} ms", onsetMs(it) > 30.0)
        }
    }

    @Test
    fun soundsAreDistinguishable() {
        val features = rendered.mapValues { (_, x) -> feature(x) }
        val list = Sfx.entries
        var closest = Double.MAX_VALUE
        var pair = ""
        for (a in list) for (b in list) {
            if (a.ordinal >= b.ordinal) continue
            val d = distance(features.getValue(a), features.getValue(b))
            if (d < closest) { closest = d; pair = "$a~$b" }
        }
        assertTrue("closest pair $pair at $closest", closest >= 4.0)
    }

    @Test
    fun renderingIsDeterministic() {
        Sfx.entries.forEach { sfx ->
            assertArrayEquals(sfx.name, rendered.getValue(sfx), SoundSynth.render(sfx), 0f)
        }
    }

    @Test
    fun goldenChecksumsGuardTheRecipes() {
        // 音の作り方を変えたら、この表と SoundSynth.VERSION を一緒に更新する。
        val actual = Sfx.entries.associate { it.name to crc(SoundSynth.pcm16(rendered.getValue(it))) }
        val expected = GOLDEN.trim().lines().associate { line ->
            val (name, value) = line.trim().split(" ")
            name to value
        }
        assertEquals(expected, actual)
    }

    @Test
    fun wavHeaderIsValid() {
        val x = rendered.getValue(Sfx.DRAW)
        val wav = SoundSynth.wav(x)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 8, b.getInt(4))
        assertEquals("WAVEfmt ", String(wav, 8, 8, Charsets.US_ASCII))
        assertEquals(1, b.getShort(20).toInt())      // PCM
        assertEquals(1, b.getShort(22).toInt())      // mono
        assertEquals(SoundSynth.SAMPLE_RATE, b.getInt(24))
        assertEquals(SoundSynth.SAMPLE_RATE * 2, b.getInt(28))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(x.size * 2, b.getInt(40))
        assertEquals(44 + x.size * 2, wav.size)
    }

    // -- 間引き ---------------------------------------------------------------

    @Test
    fun limiterDropsTheSameSoundInsideItsGap() {
        var t = 0L
        val limiter = SoundLimiter { t }
        assertNotNull(limiter.request(Sfx.DRAW))
        t += Sfx.DRAW.minGapMs - 1
        assertNull(limiter.request(Sfx.DRAW))
        t += 1
        assertNotNull(limiter.request(Sfx.DRAW))
    }

    @Test
    fun limiterSoftensAndRaisesARun() {
        var t = 0L
        val limiter = SoundLimiter { t }
        val plays = (0 until 5).map { limiter.request(Sfx.DRAW).also { t += 130 }!! }
        assertEquals(1f, plays[0].volume, 0f)
        assertTrue(plays.zipWithNext().all { (a, b) -> b.volume <= a.volume && b.rate >= a.rate })
        assertTrue(plays.last().volume >= SoundLimiter.MIN_VOLUME)
        // 間が空けば元に戻る。
        t += 1000
        val fresh = limiter.request(Sfx.DRAW)!!
        assertEquals(1f, fresh.volume, 0f)
        assertEquals(1f, fresh.rate, 0f)
    }

    @Test
    fun limiterKeepsImportantSoundsWhenBusy() {
        var t = 0L
        val limiter = SoundLimiter { t }
        listOf(Sfx.ACTIVATE, Sfx.TARGET, Sfx.SUMMON, Sfx.FLIP, Sfx.SET).forEach {
            assertNotNull(it.name, limiter.request(it)); t += 20
        }
        assertNull("minor sound while busy", limiter.request(Sfx.GRAVEYARD))
        assertNotNull("major sound while busy", limiter.request(Sfx.DESTROY))
        t += 500
        assertNotNull("minor sound once it calms down", limiter.request(Sfx.GRAVEYARD))
    }

    @Test
    fun limiterSilencesTheBoardDuringTheFinale() {
        var t = 0L
        val limiter = SoundLimiter { t }
        assertNotNull(limiter.request(Sfx.VICTORY))
        t += 300
        assertNull(limiter.request(Sfx.DESTROY))
        assertNotNull(limiter.request(Sfx.UI_TAP))
        t += SoundLimiter.FINALE_MS
        assertNotNull(limiter.request(Sfx.DRAW))
    }

    @Test
    fun limiterEndsTheFinaleWhenTheNextDuelStarts() {
        var t = 0L
        val limiter = SoundLimiter { t }
        assertNotNull(limiter.request(Sfx.DEFEAT))
        t += 400
        // 結果の画面ですぐ「もう一度」を押した。最初のターンの音と、その後の音は鳴る。
        assertNotNull(limiter.request(Sfx.TURN_MINE))
        t += 100
        assertNotNull(limiter.request(Sfx.DRAW))
    }

    @Test
    fun limiterSurvivesAClockThatJumpsBack() {
        var t = 50_000L
        val limiter = SoundLimiter { t }
        assertNotNull(limiter.request(Sfx.VICTORY))
        assertNotNull(limiter.request(Sfx.UI_TAP))
        t = 10L
        assertNotNull(limiter.request(Sfx.UI_TAP))
        assertNotNull(limiter.request(Sfx.DRAW))
    }

    // -- 道具 -----------------------------------------------------------------

    private fun rms(x: FloatArray, from: Int, to: Int): Double {
        var acc = 0.0
        for (i in from.coerceAtLeast(0) until to) acc += x[i] * x[i]
        return sqrt(acc / (to - from.coerceAtLeast(0)).coerceAtLeast(1))
    }

    private fun maxWindowRms(x: FloatArray, ms: Int): Double {
        val w = SoundSynth.SAMPLE_RATE * ms / 1000
        if (x.size <= w) return rms(x, 0, x.size)
        var acc = 0.0
        for (i in 0 until w) acc += x[i] * x[i]
        var best = acc
        for (i in w until x.size) {
            acc += x[i] * x[i] - x[i - w] * x[i - w]
            if (acc > best) best = acc
        }
        return sqrt(best / w)
    }

    private fun db(v: Double): Double = 20 * log10(v.coerceAtLeast(1e-9))

    private fun crc(pcm: ShortArray): String {
        val c = CRC32()
        pcm.forEach { c.update(it.toInt() and 0xff); c.update((it.toInt() shr 8) and 0xff) }
        return "%08x".format(c.value)
    }

    /** 全体のスペクトル（パワー）。 */
    private class Spectrum(x: FloatArray) {
        private val size: Int
        private val power: DoubleArray

        init {
            var n = 1
            while (n < x.size) n = n shl 1
            size = n
            val re = DoubleArray(n) { if (it < x.size) x[it].toDouble() else 0.0 }
            val im = DoubleArray(n)
            fft(re, im)
            power = DoubleArray(n / 2) { re[it] * re[it] + im[it] * im[it] }
        }

        private fun hz(k: Int) = k.toDouble() * SoundSynth.SAMPLE_RATE / size
        private val total = power.drop(1).sum()
        val centroid: Double get() = power.indices.drop(1).sumOf { power[it] * hz(it) } / total
        fun share(from: Double, to: Double): Double =
            power.indices.drop(1).filter { hz(it) >= from && hz(it) < to }.sumOf { power[it] } / total
    }

    /** 時間 6 区間 × 高さ 12 帯のエネルギー（いちばん大きい升を 0dB として -40dB まで）と、長さ。 */
    private fun feature(x: FloatArray): DoubleArray {
        val sr = SoundSynth.SAMPLE_RATE
        val peak = x.maxOf { abs(it) }
        val eff = maxOf(x.indexOfLast { abs(it) > peak * 0.00316f } + 1, sr / 50)
        val edges = DoubleArray(13) { 150.0 * (10000.0 / 150.0).pow(it / 12.0) }
        val cells = DoubleArray(72)
        val frame = 1024
        var pos = 0
        while (pos < eff) {
            val re = DoubleArray(frame) {
                val v = if (pos + it < x.size) x[pos + it].toDouble() else 0.0
                v * (0.5 - 0.5 * cos(2 * Math.PI * it / (frame - 1)))
            }
            val im = DoubleArray(frame)
            fft(re, im)
            val seg = minOf(5, ((pos + frame / 2).toLong() * 6 / eff).toInt())
            for (k in 1 until frame / 2) {
                val f = k.toDouble() * sr / frame
                if (f < edges[0] || f >= edges[12]) continue
                var b = 0
                while (f >= edges[b + 1]) b++
                cells[seg * 12 + b] += re[k] * re[k] + im[k] * im[k]
            }
            pos += 256
        }
        val max = cells.max().coerceAtLeast(1e-20)
        return DoubleArray(73) {
            if (it < 72) (10 * log10(cells[it] / max + 1e-12)).coerceAtLeast(-40.0) else eff * 1000.0 / sr
        }
    }

    private fun distance(a: DoubleArray, b: DoubleArray): Double {
        var d = 0.0
        for (i in 0 until 72) d += abs(a[i] - b[i])
        return d / 72 + abs(ln(a[72] / b[72])) / ln(1.12)
    }

    private companion object {
        fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * Math.PI / len
                val wr = cos(ang); val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val a = i + k; val b = a + len / 2
                        val vr = re[b] * cr - im[b] * ci
                        val vi = re[b] * ci + im[b] * cr
                        re[b] = re[a] - vr; im[b] = im[a] - vi
                        re[a] += vr; im[a] += vi
                        val ncr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = ncr
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        const val GOLDEN = """
TURN_MINE 80da5af1
TURN_OPP b12cf9f6
SUMMON a8f67958
ACTIVATE f62331b3
ACTIVATE_TRAP c5e5af58
ATTACK_SWING 2dfdbfff
ATTACK_HIT 071628f4
TARGET 00354d7a
DESTROY 6f79aba0
GRAVEYARD 96622093
BANISH 1a6d1b95
RETURN f3c758b4
VANISH 6ca7844c
DAMAGE 9fba094e
DAMAGE_BIG cbe3ecc1
RECOVER 56d9ac3a
DRAW 7dd9315d
SET d266dab3
FLIP d2257fd1
POSITION 247925ec
PHASE 234a6bda
PHASE_BATTLE 664c3eab
COUNTER ba5ab201
NEGATE e8768f55
PROMPT 3180f631
VICTORY bd0d6f7b
DEFEAT e154151d
UI_TAP f630deee
UI_CONFIRM af1c94ce
UI_CANCEL 734dd974
UI_ERROR b896900e
CARD_SELECT d73ddf23
SAVE 146fc428
DELETE 65ab1541
DUEL_START da5db0bb
"""
    }
}
