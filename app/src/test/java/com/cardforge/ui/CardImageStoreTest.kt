package com.cardforge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * イラストの置き場の決め事（lib-24）: 読み込む大きさ・間引き率・捨てる順・同じ絵の2つの大きさ・差し替えたファイル。
 * 画像の読み込みは作り物（[FakeDecoder]）を渡す。
 */
class CardImageStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** 読んだ絵の代わり。どのファイルを・何分の1で・何回目に読んだか。 */
    private data class Picture(val path: String, val sample: Int, val version: Int, val bytes: Long)

    private class FakeDecoder(private val sizes: Map<String, ImageSize>) : CardImageDecoder<Picture> {
        val decoded = mutableListOf<Pair<String, Int>>()
        val versions = mutableMapOf<String, Int>()
        override fun sizeOf(path: String): ImageSize? = sizes[path]
        override fun decode(path: String, sampleSize: Int): Picture? {
            val size = sizes[path] ?: return null
            decoded += path to sampleSize
            val w = size.width / sampleSize
            val h = size.height / sampleSize
            return Picture(path, sampleSize, versions[path] ?: 0, w.toLong() * h * 4)
        }
        override fun bytesOf(image: Picture): Long = image.bytes
    }

    private class Files(initial: Map<String, Long>) {
        val stamps = initial.toMutableMap()
        fun stampOf(path: String): Long = stamps[path] ?: 0L
    }

    private fun store(
        decoder: FakeDecoder,
        files: Files,
        maxBytes: Long = Long.MAX_VALUE
    ) = CardImageStore(maxBytes, decoder, files::stampOf)

    // -- 大きさ ---------------------------------------------------------------

    @Test
    fun `the wanted size is rounded up to one of three loading sizes`() {
        assertEquals(listOf(160, 160, 320, 320, 640, 640, 640), listOf(1, 160, 161, 320, 321, 640, 5000).map(CardImageSizing::bucketFor))
    }

    @Test
    fun `the sample size keeps the short side at least the target and is a power of two`() {
        assertEquals(4, CardImageSizing.sampleSizeFor(4000, 3000, 640))   // 短い辺 3000 → 750px
        assertEquals(4, CardImageSizing.sampleSizeFor(1024, 1024, 160))   // 256px
        assertEquals(8, CardImageSizing.sampleSizeFor(1024, 1280, 128))
        assertEquals(1, CardImageSizing.sampleSizeFor(300, 200, 160))
        assertEquals(1, CardImageSizing.sampleSizeFor(100, 50, 160))
        assertEquals(1, CardImageSizing.sampleSizeFor(0, 100, 160))
        assertEquals(1, CardImageSizing.sampleSizeFor(-1, -1, 160))
        // 以前の渡し方（短い辺 ÷ 大きさ を切り捨て）を、BitmapFactory が2の累乗に切り下げたものと同じ。表示は変わらない。
        for (w in listOf(1, 90, 160, 161, 319, 320, 640, 641, 1023, 1024, 1280, 2048, 4000))
            for (h in listOf(1, 120, 160, 480, 640, 1000, 1024, 3000))
                for (target in CardImageSizing.BUCKETS) {
                    val old = Integer.highestOneBit(maxOf(1, minOf(w / target, h / target)))
                    val now = CardImageSizing.sampleSizeFor(w, h, target)
                    assertEquals("$w x $h @ $target", old, now)
                    assertEquals(0, now and (now - 1))
                    if (now > 1) org.junit.Assert.assertTrue(minOf(w, h) / now >= target)
                }
    }

    // -- 置き場 ---------------------------------------------------------------

    @Test
    fun `a picture is decoded once and then served from memory`() {
        val decoder = FakeDecoder(mapOf("/a.jpg" to ImageSize(1024, 1024)))
        val files = Files(mapOf("/a.jpg" to 11L))
        val cache = store(decoder, files)
        assertNull(cache.peek("/a.jpg", 160))
        val first = cache.load("/a.jpg", 160)!!
        assertSame(first, cache.load("/a.jpg", 160))
        assertSame(first, cache.peek("/a.jpg", 160))
        assertEquals(listOf("/a.jpg" to 4), decoder.decoded)
    }

    @Test
    fun `the same picture asked for at two sizes is kept twice, each at its own scale`() {
        val decoder = FakeDecoder(mapOf("/a.jpg" to ImageSize(1024, 1024)))
        val cache = store(decoder, Files(mapOf("/a.jpg" to 11L)))
        val small = cache.load("/a.jpg", 160)!!
        val large = cache.load("/a.jpg", 640)!!
        assertEquals(4, small.sample)
        assertEquals(1, large.sample)
        assertSame(small, cache.peek("/a.jpg", 160))
        assertSame(large, cache.peek("/a.jpg", 640))
        assertEquals(listOf("160|/a.jpg", "640|/a.jpg"), cache.keys())
        assertEquals(small.bytes + large.bytes, cache.totalBytes())
    }

    @Test
    fun `memory is bounded by bytes and the least recently used picture goes first`() {
        // 1枚 40 バイト（間引かずに読む大きさ）。上限 100 バイト。
        val sizes = listOf("/a", "/b", "/c", "/d").associateWith { ImageSize(10, 1) }
        val decoder = FakeDecoder(sizes)
        val cache = store(decoder, Files(sizes.mapValues { 1L }), maxBytes = 100)
        cache.load("/a", 160)
        cache.load("/b", 160)
        // a を使い直すと、いちばん古いのは b になる。
        cache.peek("/a", 160)
        cache.load("/c", 160)
        assertEquals(listOf("160|/a", "160|/c"), cache.keys())
        cache.load("/a", 160)
        cache.load("/d", 160)
        assertEquals(listOf("160|/a", "160|/d"), cache.keys())
        assertEquals(80, cache.totalBytes())
        // 上限より大きな1枚でも、いま読んだものは残す（出す絵が無くなるよりよい）。
        val huge = store(FakeDecoder(mapOf("/big" to ImageSize(100, 100), "/a" to ImageSize(10, 1))), Files(mapOf("/big" to 1L, "/a" to 1L)), maxBytes = 100)
        huge.load("/a", 160)
        huge.load("/big", 160)
        assertEquals(listOf("160|/big"), huge.keys())
    }

    @Test
    fun `a file replaced under the same name is decoded again at every size`() {
        val decoder = FakeDecoder(mapOf("/a.jpg" to ImageSize(1024, 1024)))
        val files = Files(mapOf("/a.jpg" to 11L))
        val cache = store(decoder, files)
        cache.load("/a.jpg", 160)
        cache.load("/a.jpg", 640)

        decoder.versions["/a.jpg"] = 1
        files.stamps["/a.jpg"] = 12L
        val fresh = cache.load("/a.jpg", 160)!!
        assertEquals(1, fresh.version)
        // ほかの大きさの古い絵も捨ててある（次の画面で一瞬でも古い絵を出さない）。
        assertNull(cache.peek("/a.jpg", 640))
        assertEquals(1, cache.load("/a.jpg", 640)!!.version)
        assertEquals(4, decoder.decoded.size)
    }

    @Test
    fun `a file that is gone gives no picture and leaves nothing behind`() {
        val decoder = FakeDecoder(mapOf("/a.jpg" to ImageSize(500, 500)))
        val files = Files(mapOf("/a.jpg" to 11L))
        val cache = store(decoder, files)
        cache.load("/a.jpg", 160)
        cache.load("/a.jpg", 320)
        files.stamps.remove("/a.jpg")
        assertNull(cache.load("/a.jpg", 160))
        assertEquals(emptyList<String>(), cache.keys())
        assertNull(cache.load("/nothing.jpg", 160))
        assertEquals(0, cache.totalBytes())
    }

    @Test
    fun `a picture placed directly with the mark of a missing file is served as it is`() {
        // 描画ハーネスは、無いファイルの場所に印 0 で絵を直接置いて「イラスト付きのカード」を描く。
        val entries = LinkedHashMap<String, CardImageCache.Entry<Picture>>(32, 0.75f, true)
        val photo = Picture("/harness/photo.png", 1, 0, 10)
        for (size in CardImageSizing.BUCKETS) entries["$size|/harness/photo.png"] = CardImageCache.Entry(photo, 0L, 320L * 320 * 4)
        val cache = CardImageStore(1000, FakeDecoder(emptyMap()), Files(emptyMap())::stampOf, entries)
        assertSame(photo, cache.load("/harness/photo.png", 160))
        assertSame(photo, cache.load("/harness/photo.png", 640))
        assertSame(photo, cache.peek("/harness/photo.png", 320))
    }

    @Test
    fun `the file mark changes when a file is replaced under the same name`() {
        val file = File(folder.root, "art.jpg").apply { writeBytes(ByteArray(10)) }
        file.setLastModified(1_700_000_000_000L)
        val first = fileStamp(file.absolutePath)
        assertNotEquals(0L, first)
        assertEquals(first, fileStamp(file.absolutePath))
        // 同じ時刻のまま、大きさだけ違う中身に（同じ秒の中で書き直した場合）。
        file.writeBytes(ByteArray(12))
        file.setLastModified(1_700_000_000_000L)
        assertNotEquals(first, fileStamp(file.absolutePath))
        // 同じ大きさで、時刻だけ違う。
        val second = fileStamp(file.absolutePath)
        file.setLastModified(1_700_000_001_000L)
        assertNotEquals(second, fileStamp(file.absolutePath))
        assertEquals(0L, fileStamp(File(folder.root, "none.jpg").absolutePath))
        assertEquals(0L, fileStamp(folder.root.absolutePath))
    }
}
