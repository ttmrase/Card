package com.cardforge.ui

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

// ===========================================================================
// イラストの置き場（CardImageCache）の、端末に頼らない部分（lib-24）。
//
// どの大きさで読むか・何分の1に間引くか・どれから捨てるか・ファイルが差し替わったか、を決める。
// 画像の読み込み（BitmapFactory）は外から渡す（CardImageDecoder）ので、ユニットテストで確かめられる。
// 端末での読み込みと、画面での使い方は Common.kt の CardImageCache / rememberCardImage。
// ===========================================================================

/** 画像の縦横（px）。 */
internal data class ImageSize(val width: Int, val height: Int)

/** 画像の読み込み。端末では BitmapFactory、テストでは作り物を使う。 */
internal interface CardImageDecoder<T> {
    /** ファイルの画像の縦横。読めなければ null。 */
    fun sizeOf(path: String): ImageSize?

    /** [sampleSize] 分の1に間引いて読む（[sampleSize] は2の累乗）。読めなければ null。 */
    fun decode(path: String, sampleSize: Int): T?

    /** 読んだ絵が使うメモリ（バイト）。 */
    fun bytesOf(image: T): Long
}

internal object CardImageSizing {
    /** 読み込む大きさの段階（px）。少しずつ違う大きさごとに読み直さないよう、この3つに丸める。 */
    val BUCKETS = listOf(160, 320, 640)

    /** 出す大きさの目安 [maxPx] を、読み込む大きさに丸める（それ以上の最小の段階。640 より大きければ 640）。 */
    fun bucketFor(maxPx: Int): Int = BUCKETS.firstOrNull { maxPx <= it } ?: BUCKETS.last()

    /**
     * 短い辺が [target] px を下回らない範囲で、いちばん大きな間引き率（2の累乗）。
     *
     * BitmapFactory は間引き率を2の累乗に切り下げて使うので、以前の「短い辺 ÷ target（切り捨て）」を
     * そのまま渡していたときと、実際に読み込まれる大きさは同じ（表示は変わらない）。
     */
    fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
        if (width <= 0 || height <= 0 || target <= 0) return 1
        val shortSide = minOf(width, height)
        var sample = 1
        while (shortSide / (sample * 2) >= target) sample *= 2
        return sample
    }
}

/**
 * ファイルの印。中身が差し替わると変わる。ファイルが無ければ 0。
 *
 * 更新時刻だけだと、同じ秒の中で同じ名前に書き直したとき（時刻が秒までしか無い端末もある）に気づけないので、
 * 細かい時刻（取れればナノ秒）とファイルの大きさを混ぜる。
 */
internal fun fileStamp(path: String): Long {
    val file = File(path)
    if (!file.isFile) return 0L
    val modified = runCatching { Files.getLastModifiedTime(file.toPath()).to(TimeUnit.NANOSECONDS) }
        .getOrElse { file.lastModified() * 1_000_000L }
    val stamp = modified * 31 + file.length()
    return if (stamp == 0L) 1L else stamp
}

/**
 * 読み込んだイラストの置き場。合計のメモリに上限があり、最後に使ったのが古いものから捨てる。
 *
 * - 鍵は「読み込む大きさ＋ファイルの場所」。同じ絵を2つの大きさで頼まれたら、別々に読んで別々に置く
 *   （小さく出す所で大きな絵を抱えないため）。
 * - 置いたときのファイルの印（[fileStamp]）を覚え、頼まれるたびに比べる。差し替わっていたら読み直し、
 *   ほかの大きさで置いてあった古い絵も捨てる。ファイルが無くなっていたら null（置いてあった絵も捨てる）。
 * - 置いた絵の合計が [maxBytes] を超えたら、最後に使ったのが古いものから捨てる。いま置いた1枚は必ず残す。
 *
 * [entries] は外から渡せる（CardImageCache は自分の欄として持つ。描画ハーネスがそこへ直接絵を入れるため）。
 * 第3引数 true の LinkedHashMap（使った順）であること。
 */
internal class CardImageStore<T>(
    val maxBytes: Long,
    private val decoder: CardImageDecoder<T>,
    private val stampOf: (String) -> Long = ::fileStamp,
    private val entries: LinkedHashMap<String, CardImageCache.Entry<T>> = LinkedHashMap(32, 0.75f, true)
) {
    // 同じ絵を、同時に何か所からも読み込まないための錠（鍵のハッシュで振り分ける）。
    private val gates = Array(8) { Any() }

    private fun keyOf(path: String, size: Int): String = "$size|$path"

    /** すでに置いてあれば、その絵。ファイルには触らない（画面を組むときに呼ぶ）。使った順も新しくなる。 */
    fun peek(path: String, size: Int): T? = synchronized(entries) { entries[keyOf(path, size)]?.image }

    /**
     * 絵を返す。置いてあってファイルが変わっていなければそれを返し、そうでなければ読み込んで置く。
     * ファイルが無ければ null。裏のスレッドで呼ぶこと。
     */
    fun load(path: String, size: Int): T? {
        val key = keyOf(path, size)
        val stamp = stampOf(path)
        synchronized(gates[(key.hashCode() and Int.MAX_VALUE) % gates.size]) {
            val kept = synchronized(entries) { entries[key] }
            if (kept != null && kept.stamp == stamp) return kept.image
            val image = if (stamp == 0L) null else decode(path, size)
            synchronized(entries) {
                entries.remove(key)
                // 同じファイルのほかの大きさも、印が違えば古い絵なので捨てる。
                val siblings = CardImageSizing.BUCKETS.map { keyOf(path, it) }.toSet()
                entries.entries.removeAll { (k, v) -> k in siblings && v.stamp != stamp }
                if (image != null) {
                    entries[key] = CardImageCache.Entry(image, stamp, decoder.bytesOf(image))
                    trim()
                }
            }
            return image
        }
    }

    private fun decode(path: String, size: Int): T? = runCatching {
        val bounds = decoder.sizeOf(path)
        val sample = if (bounds == null) 1 else CardImageSizing.sampleSizeFor(bounds.width, bounds.height, size)
        decoder.decode(path, sample)
    }.getOrNull()

    /** 上限に収まるまで、古いものから捨てる。いま入れた1枚（いちばん最後）だけは必ず残す。 */
    private fun trim() {
        var total = entries.values.sumOf { it.bytes }
        val each = entries.entries.iterator()
        while (total > maxBytes && each.hasNext()) {
            val eldest = each.next()
            if (!each.hasNext()) break
            total -= eldest.value.bytes
            each.remove()
        }
    }

    /** 置いてある絵を全部捨てる。 */
    fun clear() = synchronized(entries) { entries.clear() }

    /** 置いてある鍵（「大きさ|場所」）を、最後に使ったのが古い順に。テストと調べ物用。 */
    fun keys(): List<String> = synchronized(entries) { entries.keys.toList() }

    /** 置いてある絵の合計（バイト）。 */
    fun totalBytes(): Long = synchronized(entries) { entries.values.sumOf { it.bytes } }
}
