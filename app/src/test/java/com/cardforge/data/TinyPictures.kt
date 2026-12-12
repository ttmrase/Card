package com.cardforge.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * 本物の小さな絵（PNG、幅は [seed] の数・高さ1・灰色）。取り込みは描ける形式でない絵を書かない（b9-validation 項目5）ので、
 * 絵を取り込むテストは、ただのバイト列ではなく本物の絵を使う。[seed] ごとに中身が違う（1つの値が1画素の明るさ）。
 * 同じ [seed] からはいつも同じバイト列になる。ユニットテストでは java.awt が使えないので、PNG の決まりどおりに組み立てる。
 */
internal fun tinyPng(vararg seed: Byte): ByteArray {
    val width = maxOf(1, seed.size)
    val out = ByteArrayOutputStream()
    val data = DataOutputStream(out)
    data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    fun chunk(type: String, body: ByteArray) {
        data.writeInt(body.size)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        data.write(typeBytes)
        data.write(body)
        val crc = CRC32().apply { update(typeBytes); update(body) }
        data.writeInt(crc.value.toInt())
    }
    val header = ByteArrayOutputStream().also { h ->
        DataOutputStream(h).apply {
            writeInt(width); writeInt(1)
            writeByte(8)  // 1画素8ビット
            writeByte(0)  // 灰色
            writeByte(0); writeByte(0); writeByte(0)
        }
    }.toByteArray()
    chunk("IHDR", header)
    val row = ByteArray(width + 1) // 先頭は行のフィルタ（0 = なし）
    seed.forEachIndexed { i, b -> row[i + 1] = b }
    val pixels = ByteArrayOutputStream().also { p -> DeflaterOutputStream(p).use { it.write(row) } }.toByteArray()
    chunk("IDAT", pixels)
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}
