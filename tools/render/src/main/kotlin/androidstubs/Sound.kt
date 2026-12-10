// 効果音まわりの置き換え。鳴らす代わりに、いつ・何を鳴らしたかを SfxLog に記録する。
package android.media

/**
 * 鳴らした音と振動の記録。場面の中で「どのコマでどの音が鳴ったか」を確かめるのに使う。
 *
 * [now] は仮想の時刻（ミリ秒）。android.os.SystemClock.uptimeMillis() もこの値を返す。
 * 場面の側でコマごとに進める（SoundScenes.kt の WithFeedback を参照）。
 */
object SfxLog {
    @JvmField
    @Volatile
    var now: Long = 0
    private var base: Long = 0
    val lines: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    /** 記録を空にして、ここを 0ms として数え直す（時刻そのものは巻き戻さない）。 */
    fun reset() {
        base = now
        lines.clear()
    }

    val elapsed: Long get() = now - base

    fun add(what: String) {
        lines += "%5d ms  %s".format(now - base, what)
    }

    /** 記録の写し。 */
    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }
}

class AudioAttributes private constructor() {
    class Builder {
        fun setUsage(usage: Int): Builder = this
        fun setContentType(contentType: Int): Builder = this
        fun build(): AudioAttributes = AudioAttributes()
    }

    companion object {
        const val USAGE_GAME: Int = 14
        const val CONTENT_TYPE_SONIFICATION: Int = 4
    }
}

class SoundPool private constructor(@Suppress("unused") private val maxStreams: Int) {
    fun interface OnLoadCompleteListener {
        fun onLoadComplete(soundPool: SoundPool, sampleId: Int, status: Int)
    }

    class Builder {
        private var max = 1
        fun setMaxStreams(maxStreams: Int): Builder = apply { max = maxStreams }
        fun setAudioAttributes(attributes: AudioAttributes): Builder = this
        fun build(): SoundPool = SoundPool(max)
    }

    @Volatile
    private var listener: OnLoadCompleteListener? = null
    private val names = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val nextSample = java.util.concurrent.atomic.AtomicInteger(0)
    private val nextStream = java.util.concurrent.atomic.AtomicInteger(0)

    fun setOnLoadCompleteListener(listener: OnLoadCompleteListener?) {
        this.listener = listener
    }

    /** 本物と同じく、ファイルが読めなければ 0 を返す。読めたら、すぐに読み込み完了を知らせる。 */
    fun load(path: String, priority: Int): Int {
        val file = java.io.File(path)
        if (!file.isFile || file.length() <= 44) return 0
        val id = nextSample.incrementAndGet()
        names[id] = file.nameWithoutExtension.uppercase()
        listener?.onLoadComplete(this, id, 0)
        return id
    }

    fun play(soundID: Int, leftVolume: Float, rightVolume: Float, priority: Int, loop: Int, rate: Float): Int {
        SfxLog.add("play %-14s vol %.2f rate %.2f prio %d".format(names[soundID], leftVolume, rate, priority))
        return nextStream.incrementAndGet()
    }

    fun stop(streamID: Int) = Unit
    fun autoPause() = Unit
    fun autoResume() = Unit
    fun release() = Unit
}
