package com.cardforge

import com.cardforge.learn.CpuSelfPlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 鏡の確かめ（[LearnEval.mirrored]）の、組を単位にした幅（a2 のレビュー A2R-1）。1つの組の 16 局は同じ種で打つので、1局ずつを
 * 独立とみる Wilson の幅は、組の中の局が逆に動くときは広すぎ、同じに動くときは狭すぎる。組を単位にした幅はどちらも正しく測る。
 */
class LearnEvalIntervalTest {

    private fun result(groups: List<Pair<Int, Int>>) = LearnEval.Result("test").apply {
        for ((g, wn) in groups.withIndex()) {
            byGroup[g] = intArrayOf(wn.first, wn.second)
            wins += wn.first; losses += wn.second - wn.first; games += wn.second
        }
    }

    @Test
    fun `t quantile matches the table`() {
        assertEquals(2.262157, LearnEval.tQuantile975(9), 2e-4)
        assertEquals(2.228139, LearnEval.tQuantile975(10), 1e-4)
        assertEquals(2.042272, LearnEval.tQuantile975(30), 1e-5)
        assertEquals(1.998972, LearnEval.tQuantile975(62), 1e-5)
    }

    @Test
    fun `groups that always split give a zero-width interval, wilson stays wide`() {
        // どの組も 8 勝 8 敗（席を入れ替えた2局で、いつも同じ席が勝つ）：勝率は組をどう選んでも 0.5。
        val r = result(List(63) { 8 to 16 })
        val (lo, hi) = r.groupInterval()
        assertEquals(0.5, lo, 1e-12); assertEquals(0.5, hi, 1e-12)
        val (wlo, whi) = r.interval()
        assertTrue("wilson [$wlo, $whi]", whi - wlo > 0.05)
    }

    @Test
    fun `groups that win or lose as a whole give a wider interval than wilson`() {
        val r = result(List(64) { if (it % 2 == 0) 16 to 16 else 0 to 16 })
        val (lo, hi) = r.groupInterval()
        val (wlo, whi) = r.interval()
        // se = sqrt(64/63 · 64 · 8²) / 1024 = 0.0630；× t(63) 1.998 = 0.126
        assertEquals(0.5 - 0.1259, lo, 1e-3); assertEquals(0.5 + 0.1259, hi, 1e-3)
        assertTrue(hi - lo > 3 * (whi - wlo))
    }

    @Test
    fun `a worked example by hand`() {
        // 10 組、どれも 16 局決着。勝率 80/160 = 0.5、残り e = 2,−2,0,0,1,−1,0,0,4,−4（Σe² = 42）。
        // se = sqrt(10/9 · 42) / 160 = 0.042696、t(9) = 2.262157 → 幅 ±0.09659。
        val w = listOf(10, 6, 8, 8, 9, 7, 8, 8, 12, 4)
        val r = result(w.map { it to 16 })
        val (lo, hi) = r.groupInterval()
        assertEquals(0.5 - 0.09659, lo, 2e-4); assertEquals(0.5 + 0.09659, hi, 2e-4)
    }

    @Test
    fun `the mirrored evaluation records every game in its group`() {
        val lib = LearnLibraries.byName("starter")
        val r = LearnEval.mirrored("t", lib.library, lib.trainDecks, CpuSelfPlay.PLAIN, CpuSelfPlay.PLAIN, 32, 8_900_001L)
        assertEquals(2, r.byGroup.size)
        assertEquals(r.wins, r.byGroup.values.sumOf { it[0] })
        assertEquals(r.decided, r.byGroup.values.sumOf { it[1] })
        assertEquals(32, r.perGame.size)
        assertEquals(r.wins, r.perGame.count { it.split('\t')[5] == "W" })
        // 同じ CPU どうし：同じ組の、席だけを入れ替えた2局は同じ対戦なので、学んだ CPU（席0と席1）の勝ちはちょうど半分。
        assertEquals(0.5, r.rate, 1e-12)
        val (lo, hi) = r.groupInterval()
        assertEquals(0.5, lo, 1e-12); assertEquals(0.5, hi, 1e-12)
    }
}
