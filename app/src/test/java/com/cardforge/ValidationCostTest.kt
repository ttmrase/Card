package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * カードの確かめ（[validateCard]・[checkBeforeSave]）の重さ。編集画面は、打つたびにこれを呼ぶ。
 *
 * スターターのカード全部と、生成器（[RgCardGen]）が作るうちでいちばん重いカード（文字にして最も長いものと、測って最も
 * 時間の掛かったもの）を、1,200枚あまりのライブラリ（名前の重なり・名前の指定は、ライブラリの全部のカードと比べる）で
 * 測る。手直しした文があるカードは、文の元の指紋（JSON にして数える）も作るので、それも測る。
 *
 * 1回 1 ms を超えるなら、軽くするか、カードの値ごとに答えを覚える、が決まり（b10 の 4.）。測った値はずっと下なので、
 * 覚えることはしない。ここでは、測った値を出し、真ん中の値が 1 ms 未満であることを確かめる（負荷の高い機械でも
 * 外れにくいよう、1回ずつの最大ではなく、何百回の真ん中で見る）。
 */
class ValidationCostTest {

    /** いまのスレッドが確保したバイト数（JDK の ThreadMXBean。Android の API には無いので、名前で呼ぶ）。取れなければ -1。 */
    private val allocated: () -> Long = runCatching {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val read = Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes")
        val f: () -> Long = { read.invoke(bean) as Long }
        f()
        f
    }.getOrElse { { -1L } }

    private class Cost(val medianMicros: Long, val p90Micros: Long, val bytesPerCall: Long)

    /** [block] を [runs] 回（暖めてから）測る。[perCall] 回の呼び出しをまとめた1回なら、1回あたりに直す。 */
    private fun measure(label: String, runs: Int, perCall: Int = 1, block: () -> Unit): Cost {
        repeat(runs / 4 + 50) { block() }
        val times = LongArray(runs)
        val a0 = allocated()
        for (i in 0 until runs) {
            val t = System.nanoTime()
            block()
            times[i] = System.nanoTime() - t
        }
        val bytes = if (a0 < 0) -1 else (allocated() - a0) / runs / perCall
        times.sort()
        val cost = Cost(times[runs / 2] / 1000 / perCall, times[runs * 9 / 10] / 1000 / perCall, bytes)
        println("COST $label: median ${cost.medianMicros} µs, p90 ${cost.p90Micros} µs, ${if (bytes < 0) "?" else "${bytes / 1024} KiB"} per call")
        return cost
    }

    private fun assertCheap(cost: Cost, label: String) {
        assertTrue("$label: median ${cost.medianMicros} µs per call", cost.medianMicros < 1000)
    }

    @Test
    fun `checking a card while typing stays well under a millisecond`() {
        val seed = DefaultData.seed()
        val perCard = seed.cards.size
        assertCheap(measure("starter card (20 cards, per card), validateCard", 400, perCard) {
            seed.cards.forEach { validateCard(it, seed.master, seed) }
        }, "starter validateCard")
        assertCheap(measure("starter card (20 cards, per card), checkBeforeSave", 400, perCard) {
            seed.cards.forEach { checkBeforeSave(it, seed) }
        }, "starter checkBeforeSave")

        // 生成したカード 1,200枚（30組）とスターターを1つのライブラリにする。
        val base = RgCardGen.base()
        val generated = (9501L..9530L).flatMap { set -> RgDecks.pool(set, base, 40).second.map { it.copy(id = "$set-${it.id}") } }
        val library = base.copy(cards = base.cards + generated)
        val json = Json { encodeDefaults = false }
        val longest = generated.maxBy { json.encodeToString(CardDef.serializer(), it).length }
        var slowest = generated.first()
        var worst = 0L
        for (card in generated) {
            repeat(2) { validateCard(card, library.master, library) }
            val t = System.nanoTime()
            repeat(3) { validateCard(card, library.master, library) }
            val dt = System.nanoTime() - t
            if (dt > worst) { worst = dt; slowest = card }
        }
        println("COST library ${library.cards.size} cards; longest ${longest.name} (${json.encodeToString(CardDef.serializer(), longest).length} chars), " +
            "slowest ${slowest.name} (${json.encodeToString(CardDef.serializer(), slowest).length} chars)")
        for ((what, card) in listOf("longest" to longest, "slowest" to slowest)) {
            assertCheap(measure("$what generated card, validateCard", 1000) { validateCard(card, library.master, library) }, what)
            assertCheap(measure("$what generated card, checkBeforeSave", 1000) { checkBeforeSave(card, library) }, what)
            // 手直しした文があると、文の元の指紋を作り直して比べる（古いかどうか）。
            val overridden = card.withTextOverride("手直しした文", library.master)
            assertCheap(measure("$what card with a text override, validateCard", 1000) { validateCard(overridden, library.master, library) }, "$what override")
        }
    }
}
