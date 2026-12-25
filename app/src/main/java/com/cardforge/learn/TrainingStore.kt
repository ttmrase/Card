package com.cardforge.learn

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// ===========================================================================
// 「CPUを鍛える」のファイル（[CpuTrainingFile]）の読み書き。渡されたフォルダーの cpu-training.json だけを使う
// （Android の部品は使わない：アプリは filesDir を渡す）。
//
// - 読む：大きすぎる・読めない・版が新しすぎる・値が幅の外、のどれでも「使わない」（[TrainingLoad.Refused]。理由つき）。
//   使わないファイルは書き換えない（「忘れる」[forget] で消すまで、そのまま残す）。
// - 書く：同じフォルダーの別の名前のファイルに書き切ってから（端末へ書き出してから）名前を替える。書く途中で落ちても、
//   元のファイルはそのまま読める（A1-R8）。
// - 二人で書く：書き換えはどれも [update]（いまのファイルを読み、変えて、書く）を通し、同じファイルには一度に一人だけ
//   （このアプリの中の錠と、ファイルの錠）。鍛える回の保存と、画面の「使う／使わない」が重なっても、どちらも消えない。
// - 忘れる：ファイルを消し、動いている鍛える回があれば、その回の書き込みを断る（消したものが戻らない）。
// ===========================================================================

/** ファイルを読んだ結果。 */
sealed class TrainingLoad {
    /** 読めた（ファイルが無ければ空の中身）。 */
    data class Ok(val file: CpuTrainingFile, val exists: Boolean) : TrainingLoad()

    /** 読めない・使えないファイル。[reason] は画面にそのまま出せる文、[detail] は開発者向け。 */
    data class Refused(val reason: String, val detail: String, val kind: Kind) : TrainingLoad() {
        enum class Kind { DAMAGED, NEWER, OUT_OF_RANGE, TOO_LARGE, UNREADABLE }
    }
}

/** 書き込みを断った（「忘れる」のあとの、前の回の書き込み）。 */
class TrainingStoreForgotten : IOException("forgotten")

class CpuTrainingStore internal constructor(
    /** 保存先のフォルダー。 */
    val dir: File,
    /** 一時ファイルに書く関数（テストが、途中で落ちる書き込みに差し替える）。 */
    private val writeBytes: (File, ByteArray) -> Unit
) {
    constructor(dir: File) : this(dir, DEFAULT_WRITE)

    val file: File = File(dir, CpuTrainingFile.FILE_NAME)

    private val shared: Shared = SHARED.computeIfAbsent(file.absoluteFile.normalize().path) { Shared() }

    /** いまの「忘れた回数」。鍛える回は始めにこれを覚え、書くたびに確かめる（[update] の [since]）。 */
    val generation: Long get() = shared.generation.get()

    /**
     * 読む。ファイルが無ければ空の中身を返し、フォルダーも錠のファイルも作らない（読むだけの画面が、鍛えたことの無い端末に
     * 何も残さないように。名前を替えて書くので、別の書き手の書きかけのファイルが見えることはない）。
     */
    fun load(): TrainingLoad = synchronized(shared.lock) {
        if (!file.exists()) TrainingLoad.Ok(CpuTrainingFile(), false) else withFileLock { read() }
    }

    /**
     * いまのファイルを読み、[change] で変えて書く（アプリの中でも、ほかの書き手とも、一度に一人）。読めないファイルなら
     * 書かずに [TrainingLoad.Refused] を返す。[since] を渡すと、その後に [forget] されていれば書かずに [TrainingStoreForgotten] を投げる。
     */
    fun update(since: Long? = null, change: (CpuTrainingFile) -> CpuTrainingFile): TrainingLoad = synchronized(shared.lock) {
        withFileLock {
            if (since != null && since != shared.generation.get()) throw TrainingStoreForgotten()
            when (val now = read()) {
                is TrainingLoad.Refused -> now
                is TrainingLoad.Ok -> {
                    val next = change(now.file)
                    if (next != now.file || !now.exists) write(next)
                    TrainingLoad.Ok(next, true)
                }
            }
        }
    }

    /** 学んだことを全部忘れる（ファイルを消す。壊れたファイルも消す）。動いている鍛える回の、この後の書き込みは断る。 */
    fun forget() {
        synchronized(shared.lock) {
            shared.generation.incrementAndGet()
            // 一度も書いていない（フォルダーが無い）なら、消すものも無い：フォルダーも錠のファイルも作らない。
            if (!dir.exists()) return
            withFileLock {
                if (file.exists() && !file.delete()) throw IOException("cannot delete ${file.name}")
                dir.listFiles()?.filter { it.name.startsWith(TMP_PREFIX) }?.forEach { it.delete() }
            }
        }
    }

    /** 鍛える回を1つだけにする札（同じファイルで二つ目は取れない）。 */
    internal fun tryBeginSession(): Boolean = shared.session.compareAndSet(false, true)
    internal fun endSession() = shared.session.set(false)

    /** ファイルの大きさ（バイト。無ければ 0）。 */
    val sizeBytes: Long get() = if (file.exists()) file.length() else 0L

    private fun read(): TrainingLoad {
        if (!file.exists()) return TrainingLoad.Ok(CpuTrainingFile(), false)
        if (file.length() > CpuTrainingFile.MAX_BYTES) {
            return TrainingLoad.Refused(TrainingTexts.FILE_TOO_LARGE, "size ${file.length()}", TrainingLoad.Refused.Kind.TOO_LARGE)
        }
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            return TrainingLoad.Refused(TrainingTexts.FILE_UNREADABLE, e.toString(), TrainingLoad.Refused.Kind.UNREADABLE)
        }
        return decode(text)
    }

    private fun write(f: CpuTrainingFile) {
        if (!dir.exists()) dir.mkdirs()
        val bytes = CpuTrainingFile.encode(f).toByteArray(Charsets.UTF_8)
        val tmp = File(dir, TMP_PREFIX + COUNTER.incrementAndGet() + "-" + System.nanoTime() + ".tmp")
        try {
            writeBytes(tmp, bytes)
            if (!tmp.renameTo(file)) throw IOException("cannot replace ${file.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** ファイルの錠（別のプロセスの書き手と重ならないように）。錠が取れない端末では、アプリの中の錠だけで守る。 */
    private inline fun <R> withFileLock(block: () -> R): R {
        if (!dir.exists()) dir.mkdirs()
        val raf = runCatching { RandomAccessFile(File(dir, LOCK_NAME), "rw") }.getOrNull() ?: return block()
        try {
            val lock = runCatching { raf.channel.lock() }.getOrNull()
            try {
                return block()
            } finally {
                runCatching { lock?.release() }
            }
        } finally {
            runCatching { raf.close() }
        }
    }

    private class Shared {
        val lock = Any()
        val generation = AtomicLong(0)
        val session = AtomicBoolean(false)
    }

    companion object {
        private const val TMP_PREFIX = "cpu-training.json.writing-"
        private const val LOCK_NAME = "cpu-training.json.lock"
        private val SHARED = ConcurrentHashMap<String, Shared>()
        private val COUNTER = AtomicLong(0)

        internal val DEFAULT_WRITE: (File, ByteArray) -> Unit = { target, bytes ->
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
                // 名前を替える前に端末へ書き切る（電源が落ちても、空や途中のファイルにならないように）。
                runCatching { out.fd.sync() }
            }
        }

        /** 文字列からの読み（ファイルの確かめも行う）。 */
        fun decode(text: String): TrainingLoad {
            val raw = try {
                CpuTrainingFile.json.parseToJsonElement(text)
            } catch (e: Exception) {
                return TrainingLoad.Refused(TrainingTexts.FILE_DAMAGED, e.toString().take(200), TrainingLoad.Refused.Kind.DAMAGED)
            }
            // 版を先に見る（新しい版の形は、この版では読めないことがある）。
            val obj = raw as? kotlinx.serialization.json.JsonObject
                ?: return TrainingLoad.Refused(TrainingTexts.FILE_DAMAGED, "not an object", TrainingLoad.Refused.Kind.DAMAGED)
            val kind = (obj["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val format = (obj["format"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            if (kind != CpuTrainingFile.KIND || format == null) {
                return TrainingLoad.Refused(TrainingTexts.FILE_DAMAGED, "kind/format", TrainingLoad.Refused.Kind.DAMAGED)
            }
            if (format > CpuTrainingFile.FORMAT) {
                return TrainingLoad.Refused(TrainingTexts.FILE_NEWER, "format $format", TrainingLoad.Refused.Kind.NEWER)
            }
            val f = try {
                CpuTrainingFile.json.decodeFromJsonElement(CpuTrainingFile.serializer(), raw)
            } catch (e: Exception) {
                return TrainingLoad.Refused(TrainingTexts.FILE_DAMAGED, e.toString().take(200), TrainingLoad.Refused.Kind.DAMAGED)
            }
            // 版 1 は、判定の番号を通しの数に読み替えてから確かめる（次に書くときは版 2 で書く）。
            val now = f.upgraded()
            TrainingFileCheck.problem(now)?.let {
                return TrainingLoad.Refused(TrainingTexts.FILE_OUT_OF_RANGE, it, TrainingLoad.Refused.Kind.OUT_OF_RANGE)
            }
            return TrainingLoad.Ok(now, true)
        }
    }
}
