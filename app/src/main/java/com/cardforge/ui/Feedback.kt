package com.cardforge.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import com.cardforge.audio.Sfx
import com.cardforge.audio.SoundLimiter
import com.cardforge.audio.SoundSynth
import com.cardforge.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicIntegerArray

// ===========================================================================
// 効果音と振動
//
// 画面は [Feedback]（LocalFeedback.current）だけを使う:
//   feedback.sound(Sfx.SAVE)          効果音
//   feedback.haptic(Haptic.TICK)      振動
//   feedback.both(Sfx.VICTORY, Haptic.CONFIRM)
// 設定で切ってあれば何もしない。音や振動の用意に失敗しても、黙るだけで落ちない。
// ===========================================================================

/** 音を鳴らす先。端末では [SoundEngine]。テストでは記録するだけのものに差し替える。 */
interface SoundOutput {
    /** 音を使えるようにする。何度呼んでもよい。 */
    fun prepare()

    /**
     * [volume] は 0〜1、[rate] は高さの倍率（0.5〜2.0）。
     * [limited] が false なら、立て続けでも間引かずに鳴らす（設定画面の試聴用）。
     * 鳴らしたら true。
     */
    fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean

    /** 音の用意が終わっていない間 true。 */
    val preparing: Boolean
}

/**
 * 効果音を鳴らす係。
 *
 * 音源ファイルは持たない。[SoundSynth] が計算で作った波形を、初回だけ
 * キャッシュフォルダーに WAV として書き出し、[SoundPool] に読ませて鳴らす。
 * 作るのも読むのも裏のスレッドで行い、用意ができる前の音は鳴らさずに捨てる
 * （遅れて鳴るより、鳴らない方がよい）。
 *
 * [prepare]・[play]・[pause]・[release] はメインスレッドから呼ぶ。
 */
class SoundEngine(context: Context) : SoundOutput {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val limiter = SoundLimiter { SystemClock.uptimeMillis() }

    /**
     * 用意した1組の音。[release] のあとで用意し直すと新しい組になるので、
     * 前の組を読み込んでいた裏の処理が、新しい組の番号を書き換えることは無い。
     */
    private class Bank(val pool: SoundPool) {
        val ids = AtomicIntegerArray(Sfx.entries.size)
        val loaded: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        /** 読み込みが済んだ（失敗も含む）音の数。 */
        val settled = mutableIntStateOf(0)
        var job: Job? = null

        fun settleOne() {
            // 裏のスレッドと、読み込み完了の知らせの両方から呼ばれる。
            synchronized(this) { settled.intValue += 1 }
        }
    }

    private val bank = mutableStateOf<Bank?>(null)

    /** 作るのに失敗した。同じ失敗を音のたびに繰り返さない。 */
    private var failed = false

    /** 最近鳴らした音。裏に回るときに止める。 */
    private val recentStreams = IntArray(MAX_STREAMS)
    private var streamCursor = 0

    override val preparing: Boolean
        get() = bank.value?.let { it.settled.intValue < Sfx.entries.size } ?: false

    /**
     * 音を使えるようにする。音を切っている間は呼ばれないので、
     * 鳴らさない人の端末では、合成もファイルの書き出しも起きない。
     */
    override fun prepare() {
        if (bank.value != null || failed) return
        val pool = runCatching {
            SoundPool.Builder()
                .setMaxStreams(MAX_STREAMS)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        // ゲームの音として扱う。音量はメディア音量に従い、流している音楽は止めない。
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
        }.getOrNull()
        if (pool == null) {
            failed = true
            return
        }
        val created = Bank(pool)
        runCatching {
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) created.loaded.add(sampleId)
                created.settleOne()
            }
        }
        bank.value = created
        created.job = scope.launch { load(created) }
    }

    /** 裏のスレッドで、無ければ作り、読み込む。 */
    private suspend fun load(target: Bank) {
        val dir = File(appContext.cacheDir, "sfx-v${SoundSynth.VERSION}")
        runCatching {
            // 作り方が変わる前の古いファイルを片付ける。
            appContext.cacheDir.listFiles { f -> f.name.startsWith("sfx-v") && f.name != dir.name }
                ?.forEach { it.deleteRecursively() }
            dir.mkdirs()
            // 書いている途中でアプリが止まったときの残り。
            val stale = System.currentTimeMillis() - 60_000
            dir.listFiles { f -> f.name.endsWith(".tmp") && f.lastModified() < stale }?.forEach { it.delete() }
        }
        // 画面の操作の音を先に、盤面の音を後に用意する。
        for (sfx in Sfx.entries.sortedBy { it.group.ordinal }) {
            // release() されたら、残りは作らない。
            kotlin.coroutines.coroutineContext.ensureActive()
            val id = runCatching {
                val file = File(dir, sfx.fileName)
                if (!file.exists() || file.length() <= WAV_HEADER) {
                    // 別名で書いてから置き換える。書きかけのファイルを読ませない。
                    val tmp = File.createTempFile(sfx.name.lowercase() + "-", ".tmp", dir)
                    tmp.writeBytes(SoundSynth.wav(SoundSynth.render(sfx)))
                    if (!tmp.renameTo(file)) tmp.delete()
                }
                target.pool.load(file.absolutePath, 1)
            }.getOrDefault(0)
            if (id != 0) target.ids.set(sfx.ordinal, id) else target.settleOne()
        }
    }

    override fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
        val current = bank.value ?: return false
        val id = current.ids.get(sfx.ordinal)
        if (id == 0 || id !in current.loaded) return false
        var v = volume
        var r = rate
        if (limited) {
            val decision = limiter.request(sfx) ?: return false
            v *= decision.volume
            r *= decision.rate
        }
        v = v.coerceIn(0f, 1f)
        if (v <= 0f) return false
        val stream = runCatching {
            current.pool.play(id, v, v, sfx.priority, 0, r.coerceIn(0.5f, 2f))
        }.getOrDefault(0)
        if (stream == 0) return false
        recentStreams[streamCursor] = stream
        streamCursor = (streamCursor + 1) % recentStreams.size
        return true
    }

    /**
     * アプリが裏に回ったとき。鳴っている音を止める。
     * 一時停止にはしない（止めたままの音が同時に鳴らせる数を使い続け、戻ったときに途中から鳴るため）。
     */
    fun pause() {
        val pool = bank.value?.pool ?: return
        for (i in recentStreams.indices) {
            val stream = recentStreams[i]
            if (stream != 0) runCatching { pool.stop(stream) }
            recentStreams[i] = 0
        }
    }

    /** 画面を閉じるとき。もう一度 [prepare] すれば、また使える。 */
    fun release() {
        val current = bank.value ?: return
        bank.value = null
        current.job?.cancel()
        recentStreams.fill(0)
        runCatching { current.pool.setOnLoadCompleteListener(null) }
        runCatching { current.pool.release() }
    }

    private companion object {
        /** 同時に鳴らす数。これを超えると、優先度の低い音から止まる。 */
        const val MAX_STREAMS = 6

        /** WAV の頭の大きさ。これ以下のファイルは中身が無い。 */
        const val WAV_HEADER = 44L
    }
}

/** 振動の種類。弱い順。 */
enum class Haptic {
    /** ごく軽い。切り替え、選択、自分のターンの始まり。 */
    TICK,

    /** 軽い。攻撃が当たった、破壊された、行動を決めた。 */
    TAP,

    /** はっきり。大きなダメージ、長押しが効いた、削除した。 */
    HEAVY,

    /** うまくいった（勝利・保存）。 */
    CONFIRM,

    /** だめだった（敗北・できない操作）。 */
    REJECT
}

/**
 * 振動が続けざまに起きて、うなりっぱなしになるのを防ぐ。
 * 時計を外から渡すので、端末なしでテストできる。
 *
 * 間が詰まっていても、直前より強い振動だけは通す。攻撃が当たった軽い手応えのすぐ後に
 * 大ダメージの強い振動が来るとき、強い方が落ちると「大きな一撃」が指に伝わらないため。
 */
internal class HapticLimiter(private val now: () -> Long) {
    private var lastAt = 0L
    private var last: Haptic? = null

    fun allow(kind: Haptic): Boolean {
        val t = now()
        val previous = last
        if (previous != null) {
            // 時計が巻き戻ったときは、十分に間が空いたものとして扱う。
            val since = (t - lastAt).let { if (it < 0) Long.MAX_VALUE else it }
            val result = kind == Haptic.CONFIRM || kind == Haptic.REJECT
            val afterResult = previous == Haptic.CONFIRM || previous == Haptic.REJECT
            when {
                // 結果を伝える振動は、直前に軽い振動があっても落とさない。
                result -> if (since < MIN_GAP_MS && afterResult) return false
                // 結果の振動が鳴っている間は、ほかの振動で濁さない。
                afterResult -> if (since < RESULT_HOLD_MS) return false
                else -> if (since < MIN_GAP_MS && kind <= previous) return false
            }
        }
        lastAt = t
        last = kind
        return true
    }

    companion object {
        const val MIN_GAP_MS = 80L
        const val RESULT_HOLD_MS = 300L
    }
}

/** [kind] を端末の振動の種類に直す。[sdk] が古い端末には無い種類は、近いもので代える。 */
internal fun hapticConstantOf(kind: Haptic, sdk: Int = Build.VERSION.SDK_INT): Int = when (kind) {
    Haptic.TICK -> HapticFeedbackConstants.CLOCK_TICK
    Haptic.TAP -> HapticFeedbackConstants.VIRTUAL_KEY
    Haptic.HEAVY -> HapticFeedbackConstants.LONG_PRESS
    Haptic.CONFIRM -> if (sdk >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
    Haptic.REJECT -> if (sdk >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
}

/**
 * 音と振動の窓口。画面はこれだけを知っていればよい。
 * 設定で切ってあれば何もしない。
 */
@Stable
class Feedback internal constructor(
    private val sounds: SoundOutput?,
    /** 振動させる。引数は HapticFeedbackConstants の値。 */
    private val vibrate: ((Int) -> Unit)?,
    private val settings: () -> AppSettings,
    now: () -> Long
) {
    /**
     * [view] は振動を出すのに使う（権限は要らない。端末の「タッチ操作時の振動」の設定に従う）。
     */
    constructor(sounds: SoundOutput?, view: View?, settings: () -> AppSettings) : this(
        sounds,
        view?.let { v -> { constant: Int -> v.performHapticFeedback(constant); Unit } },
        settings,
        { SystemClock.uptimeMillis() }
    )

    private val hapticLimiter = HapticLimiter(now)

    /** 効果音を鳴らす。[volume] は設定の音量に掛ける倍率、[rate] は高さの倍率。 */
    fun sound(sfx: Sfx, volume: Float = 1f, rate: Float = 1f) {
        play(sfx, volume, rate, limited = true)
    }

    /**
     * 試聴用。立て続けに押しても間引かずに鳴らす。鳴らせたら true
     * （音を切っている、まだ用意ができていない、などのときは false）。
     */
    fun preview(sfx: Sfx): Boolean = play(sfx, 1f, 1f, limited = false)

    private fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
        val out = sounds ?: return false
        val s = settings()
        if (!s.soundOn) return false
        return runCatching {
            // 切っていた音を入れた直後など、まだ用意していなければここで始める。
            out.prepare()
            out.play(sfx, s.soundVolume * volume, rate, limited)
        }.getOrDefault(false)
    }

    /** 音を入れた直後など、音の用意をしている間 true（試聴の案内に使う）。 */
    val soundPreparing: Boolean get() = sounds?.preparing ?: false

    /** 音を使う見込みのとき、先に用意を始めておく（設定で音を入れた瞬間など）。 */
    fun warmUp() {
        val out = sounds ?: return
        if (settings().soundOn) runCatching { out.prepare() }
    }

    fun haptic(kind: Haptic) {
        val out = vibrate ?: return
        if (!settings().hapticsOn) return
        if (!hapticLimiter.allow(kind)) return
        runCatching { out(hapticConstantOf(kind)) }
    }

    fun both(sfx: Sfx, kind: Haptic) {
        sound(sfx)
        haptic(kind)
    }

    companion object {
        /** 何もしない。プレビューや描画確認など、音の用意が無いところで使う。 */
        val Silent = Feedback(null, null, { AppSettings() }, { 0L })
    }
}

/** いまの画面で使う [Feedback]。MainActivity が本物を入れる。入っていなければ何もしない。 */
val LocalFeedback = staticCompositionLocalOf { Feedback.Silent }
