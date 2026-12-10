package com.cardforge.audio

/**
 * 効果音の合成の部品。音源ファイルを持たず、すべて計算で作る。
 *
 * android.* に触れない純粋な Kotlin なので、JVM のユニットテストからそのまま使える。
 * 同じ入力からは、どの端末・どの JVM でも同じ PCM が出るようにしてある:
 *   ・正弦波は表引き（表は StrictMath で1度だけ作る）
 *   ・指数・べき乗・tan は StrictMath（fdlibm。結果が実装で変わらない）
 *   ・乱数は固定の種の線形合同法
 */
internal const val SR = 44100

internal object Sine {
    private const val SIZE = 4096
    private val table = FloatArray(SIZE + 1) { StrictMath.sin(2.0 * Math.PI * it / SIZE).toFloat() }

    /** [phase] は周期の数（1.0 で1周）。 */
    fun at(phase: Double): Float {
        val p = (phase - Math.floor(phase)) * SIZE
        val i = p.toInt()
        val f = (p - i).toFloat()
        return table[i] + (table[i + 1] - table[i]) * f
    }
}

/** 固定の種の白色雑音。-1〜1。 */
internal class Noise(seed: Int) {
    private var s = seed * 747796405 + 1442695041
    fun next(): Float {
        s = s * 1664525 + 1013904223
        return (s shr 8) * (1f / 8388608f)
    }

    /** 0〜1 の一様乱数（音の並べ方を決めるのに使う）。 */
    fun unit(): Double = (next() + 1f) * 0.5
}

/**
 * 音量の時間変化（ADSR）。単位はミリ秒。
 * [a] で立ち上がり、[d] かけて [s]（0〜1）へ減衰し、音の最後の [r] で 0 へ下りる。
 * [d] を音の長さ以上・[s] を 0 にすると、打楽器のような自然な減衰になる。
 */
internal class Env(val a: Double, val d: Double, val s: Double = 0.0, val r: Double = 20.0) {
    fun render(n: Int): FloatArray {
        val out = FloatArray(n)
        val aN = (a * SR / 1000.0).toInt().coerceIn(1, n)
        val rN = (r * SR / 1000.0).toInt().coerceIn(1, n)
        val dN = (d * SR / 1000.0).coerceAtLeast(1.0)
        val kd = StrictMath.exp(-4.6 / dN) // d ミリ秒で 1% まで
        var level = 1.0
        for (i in 0 until n) {
            var v = if (i < aN) smooth(i.toDouble() / aN) else {
                level = s + (level - s) * kd
                level
            }
            if (i >= n - rN) v *= smooth((n - 1 - i).toDouble() / rN)
            out[i] = v.toFloat()
        }
        return out
    }

    private fun smooth(x: Double): Double = x * x * (3.0 - 2.0 * x)
}

/** 倍音の重み（1倍音から）。帯域の外に出る倍音は鳴らさないので折り返しが出ない。 */
internal class Wave(vararg val harmonics: Float) {
    companion object {
        val SINE = Wave(1f)
        /** 三角波に近い、丸い音。 */
        val TRI = Wave(1f, 0f, -0.111f, 0f, 0.04f, 0f, -0.02f)
        /** 倍音が素直に並ぶ、温かい音。 */
        val WARM = Wave(1f, 0.42f, 0.22f, 0.13f, 0.08f, 0.05f)
        /** 奇数倍音だけの、うつろな音（クラリネット風）。 */
        val HOLLOW = Wave(1f, 0f, 0.36f, 0f, 0.2f, 0f, 0.1f)
        /** 笛に近い、ほぼ正弦波。 */
        val FLUTE = Wave(1f, 0.28f, 0.07f)
        /** 角笛のような、張りのある音。 */
        val HORN = Wave(1f, 0.62f, 0.46f, 0.3f, 0.18f, 0.1f, 0.05f)
        /** 打撃の胴鳴り。2・3倍音を足して、小さなスピーカーでも重さが伝わるようにする。 */
        val BODY = Wave(1f, 0.55f, 0.38f, 0.16f)
    }
}

/** 周波数変調。[ratio] は変調波の高さ（搬送波の何倍か）、[index] は深さ（ラジアン）。 */
internal class Fm(val ratio: Double, val index: Double, val decayMs: Double, val floor: Double = 0.0)

/** ゆっくりした揺れ。[depth] は 0〜1（音量なら揺れの深さ、高さなら割合）。 */
internal class Lfo(val hz: Double, val depth: Double)

internal enum class Band { LOW, BAND, HIGH }

/** 1つの効果音を組み立てる下書き。[lengthMs] が音の長さ。 */
internal class Mix(lengthMs: Int) {
    val buf = FloatArray(lengthMs * SR / 1000)

    private fun samples(ms: Double): Int = (ms * SR / 1000.0).toInt()

    /**
     * 音程のある音。[f0] から [f1] へ、音の長さいっぱいを使って滑らかに移る
     * （[curve] > 1 で後半に寄せ、< 1 で前半に寄せる）。
     */
    fun tone(
        at: Double,
        dur: Double,
        f0: Double,
        f1: Double = f0,
        gain: Double,
        env: Env,
        wave: Wave = Wave.SINE,
        fm: Fm? = null,
        trem: Lfo? = null,
        vib: Lfo? = null,
        drive: Double = 0.0,
        curve: Double = 1.0
    ) {
        val start = samples(at)
        val n = minOf(samples(dur), buf.size - start)
        if (n <= 0) return
        val e = env.render(n)
        val ratio = f1 / f0
        var phase = 0.0
        var modPhase = 0.0
        var index = fm?.index ?: 0.0
        val indexK = fm?.let { StrictMath.exp(-1.0 / (it.decayMs * SR / 1000.0)) } ?: 1.0
        val indexFloor = fm?.floor ?: 0.0
        var fA = f0
        var fB = f0
        val block = 32
        val nyquist = SR * 0.45
        val driveNorm = if (drive > 0.0) 1.0 / soft(drive) else 1.0
        for (i in 0 until n) {
            val k = i % block
            if (k == 0) {
                fA = if (i == 0) f0 else fB
                val x = minOf(1.0, (i + block).toDouble() / n)
                fB = if (ratio == 1.0) f0 else f0 * StrictMath.pow(ratio, if (curve == 1.0) x else StrictMath.pow(x, curve))
            }
            var f = fA + (fB - fA) * k / block
            val t = i.toDouble() / SR
            if (vib != null) f *= 1.0 + vib.depth * Sine.at(vib.hz * t)
            phase += f / SR
            var p = phase
            if (fm != null) {
                modPhase += f * fm.ratio / SR
                p += (index + indexFloor) * Sine.at(modPhase) / (2.0 * Math.PI)
                index *= indexK
            }
            var v = 0.0
            val hs = wave.harmonics
            for (h in hs.indices) {
                val amp = hs[h]
                if (amp == 0f || f * (h + 1) > nyquist) continue
                v += amp * Sine.at(p * (h + 1))
            }
            if (drive > 0.0) v = soft(v * drive) * driveNorm
            var amp = gain * e[i]
            if (trem != null) amp *= 1.0 - trem.depth * (0.5 + 0.5 * Sine.at(trem.hz * t))
            buf[start + i] += (v * amp).toFloat()
        }
    }

    /**
     * 雑音をフィルターに通した音。[c0] から [c1] へ通す高さを動かせる。
     * 風切り・破片・紙のこすれなど、音程の無い成分に使う。
     */
    fun noise(
        at: Double,
        dur: Double,
        gain: Double,
        env: Env,
        band: Band,
        c0: Double,
        c1: Double = c0,
        q: Double = 0.8,
        seed: Int,
        curve: Double = 1.0,
        trem: Lfo? = null
    ) {
        val start = samples(at)
        val n = minOf(samples(dur), buf.size - start)
        if (n <= 0) return
        val e = env.render(n)
        val rng = Noise(seed)
        val svf = Svf()
        val ratio = c1 / c0
        for (i in 0 until n) {
            if (i % 16 == 0) {
                val x = i.toDouble() / n
                val c = if (ratio == 1.0) c0 else c0 * StrictMath.pow(ratio, if (curve == 1.0) x else StrictMath.pow(x, curve))
                svf.set(c, q)
            }
            val v = svf.run(rng.next().toDouble(), band)
            var amp = gain * e[i]
            if (trem != null) amp *= 1.0 - trem.depth * (0.5 + 0.5 * Sine.at(trem.hz * i / SR))
            buf[start + i] += (v * amp).toFloat()
        }
    }

    // -- よく使う楽器 ---------------------------------------------------------

    /** ガラスの鐘。澄んだ余韻。 */
    fun bell(at: Double, f: Double, dur: Double, gain: Double, bright: Double = 1.0) {
        tone(at, dur, f, gain = gain, env = Env(2.0, dur, 0.0, 40.0), fm = Fm(3.5, 2.2 * bright, dur * 0.16))
        tone(at, dur * 0.5, f * 2.005, gain = gain * 0.22, env = Env(2.0, dur * 0.5, 0.0, 30.0))
    }

    /** チェレスタ風の、丸くて明るい音。少しずらした2本で揺らぎを出す。 */
    fun chime(at: Double, f: Double, dur: Double, gain: Double) {
        tone(at, dur, f, gain = gain, env = Env(3.0, dur, 0.0, 50.0), fm = Fm(4.0, 1.3, 28.0))
        tone(at, dur, f * 1.004, gain = gain * 0.5, env = Env(3.0, dur, 0.0, 50.0))
    }

    /** ハープ風の撥弦。高い倍音ほど早く消える。 */
    fun pluck(at: Double, f: Double, dur: Double, gain: Double) {
        for (h in 1..5) {
            val d = dur / StrictMath.pow(h.toDouble(), 0.7)
            tone(at, d, f * h, gain = gain / StrictMath.pow(h.toDouble(), 1.25), env = Env(2.0, d, 0.0, 25.0))
        }
    }

    /** ゆっくり立ち上がる、やわらかい持続音。 */
    fun pad(at: Double, f: Double, dur: Double, gain: Double, attack: Double, release: Double, wave: Wave = Wave.WARM) {
        val env = Env(attack, dur, 0.75, release)
        tone(at, dur, f * 0.9975, gain = gain * 0.5, env = env, wave = wave)
        tone(at, dur, f * 1.0025, gain = gain * 0.5, env = env, wave = wave)
    }

    /** 高さが落ちていく低い打撃。歪ませて倍音を足し、小さなスピーカーでも聞こえるようにする。 */
    fun thump(at: Double, f0: Double, f1: Double, dur: Double, gain: Double, drive: Double = 2.5) {
        tone(at, dur, f0, f1, gain = gain, env = Env(1.5, dur * 0.9, 0.0, dur * 0.25), wave = Wave.BODY, drive = drive, curve = 0.45)
    }

    /** ごく短い当たりの音。 */
    fun click(at: Double, gain: Double, fc: Double, seed: Int, ms: Double = 5.0) {
        noise(at, ms, gain, Env(0.3, ms, 0.0, ms * 0.6), Band.BAND, fc, q = 1.4, seed = seed)
    }

    /** 光の粒。[count] 個の短い高音を、決まった乱数でばらまく。 */
    fun sparkle(at: Double, span: Double, count: Int, fLow: Double, fHigh: Double, gain: Double, seed: Int) {
        val rng = Noise(seed)
        for (i in 0 until count) {
            val t = at + span * (i + rng.unit() * 0.8) / count
            val f = fLow * StrictMath.pow(fHigh / fLow, rng.unit())
            val d = 60.0 + 90.0 * rng.unit()
            val g = gain * (0.5 + 0.5 * rng.unit()) * (1.0 - 0.5 * i / count)
            tone(t, d, f, gain = g, env = Env(1.5, d, 0.0, 20.0), fm = Fm(2.0, 0.6, 20.0))
        }
    }

    // -- 仕上げ ---------------------------------------------------------------

    /** 短い残響。[wet] は混ぜる量、[seconds] は余韻の長さ（60dB 下がるまで）。 */
    fun reverb(wet: Double, seconds: Double = 0.45, damp: Double = 0.35) {
        val n = buf.size
        val acc = FloatArray(n)
        for (delay in intArrayOf(1116, 1277, 1422, 1557)) {
            val g = StrictMath.pow(10.0, -3.0 * delay / (SR * seconds)).toFloat()
            val line = FloatArray(delay)
            var pos = 0
            var low = 0f
            val dampF = damp.toFloat()
            for (i in 0 until n) {
                val y = line[pos]
                low = y * (1f - dampF) + low * dampF
                line[pos] = buf[i] + low * g
                acc[i] += y
                pos++
                if (pos == delay) pos = 0
            }
        }
        for (delay in intArrayOf(556, 441)) {
            val line = FloatArray(delay)
            var pos = 0
            for (i in 0 until n) {
                val delayed = line[pos]
                val x = acc[i]
                val y = delayed - 0.5f * x
                line[pos] = x + 0.5f * y
                acc[i] = y
                pos++
                if (pos == delay) pos = 0
            }
        }
        val w = (wet * 0.25).toFloat()
        for (i in 0 until n) buf[i] += acc[i] * w
    }

    /**
     * 仕上げて返す。
     *   1. [squash] > 0 なら山をなだらかに潰す（同じ最大音量でも大きく聞こえる）
     *   2. 140Hz より下を落とす（小さなスピーカーを無駄に揺らさない。直流も消える）
     *   3. 9.5kHz より上を落とす（耳に刺さる成分を丸める）
     *   4. 頭の 1ms と終わりの 12ms を滑らかにして、プチッという雑音を防ぐ
     *   5. いちばん大きいところが [peak] になるよう音量を合わせる
     */
    fun finish(peak: Float, squash: Double = 0.0): FloatArray {
        val n = buf.size
        if (squash > 0.0) {
            val pre = squash / maxAbs().coerceAtLeast(1e-9f)
            for (i in 0 until n) buf[i] = soft(buf[i] * pre).toFloat()
        }
        val hp = Svf().also { it.set(140.0, 0.707) }
        val lp = Svf().also { it.set(9500.0, 0.707) }
        for (i in 0 until n) buf[i] = lp.run(hp.run(buf[i].toDouble(), Band.HIGH), Band.LOW).toFloat()
        val fadeIn = SR / 1000
        val fadeOut = SR * 12 / 1000
        for (i in 0 until n) {
            if (i < fadeIn) buf[i] *= i.toFloat() / fadeIn
            if (i >= n - fadeOut) {
                val x = (n - 1 - i).toFloat() / fadeOut
                buf[i] *= x * x * (3f - 2f * x)
            }
        }
        val max = maxAbs()
        val scale = if (max > 0f) peak / max else 0f
        for (i in 0 until n) buf[i] *= scale
        return buf
    }

    private fun maxAbs(): Float {
        var max = 0f
        for (v in buf) {
            val a = if (v < 0) -v else v
            if (a > max) max = a
        }
        return max
    }
}

/** 状態変数フィルター（どの高さでも安定する形）。 */
internal class Svf {
    private var ic1 = 0.0
    private var ic2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var a3 = 0.0
    private var k = 1.0

    fun set(cutoff: Double, q: Double) {
        val g = StrictMath.tan(Math.PI * cutoff.coerceIn(20.0, SR * 0.45) / SR)
        k = 1.0 / q
        a1 = 1.0 / (1.0 + g * (g + k))
        a2 = g * a1
        a3 = g * a2
    }

    fun run(x: Double, band: Band): Double {
        val v3 = x - ic2
        val v1 = a1 * ic1 + a2 * v3
        val v2 = ic2 + a2 * ic1 + a3 * v3
        ic1 = 2.0 * v1 - ic1
        ic2 = 2.0 * v2 - ic2
        return when (band) {
            Band.LOW -> v2
            Band.BAND -> v1
            Band.HIGH -> x - k * v1 - v2
        }
    }
}

/** tanh に近い、なめらかな歪み。 */
internal fun soft(x: Double): Double {
    val c = x.coerceIn(-3.0, 3.0)
    return c * (27.0 + c * c) / (27.0 + 9.0 * c * c)
}

/** A4 = 440Hz から半音 [n] 個ぶん離れた高さ。 */
internal fun note(n: Int): Double = 440.0 * StrictMath.pow(2.0, n / 12.0)
