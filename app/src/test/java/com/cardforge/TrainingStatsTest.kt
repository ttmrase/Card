package com.cardforge

import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.TrainingStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「CPUを鍛える」の確かめの数え方（[CheckTally]・[TrainingStats]）。組を単位にした幅（a2 の A2R-1）が、テストの LearnEval と
 * 同じ値になること、t 分布の点、作った結果での3つの判定、回を重ねるときの α。
 */
class TrainingStatsTest {

    private fun tally(groups: List<Pair<Int, Int>>, games: Int = 16): CheckTally =
        groups.fold(CheckTally()) { t, (w, n) -> t.plusGroup(w, n, games) }

    @Test
    fun `t quantiles match the table`() {
        assertEquals(12.7062, TrainingStats.tQuantile(0.975, 1), 1e-3)
        assertEquals(2.262157, TrainingStats.tQuantile(0.975, 9), 1e-5)
        assertEquals(2.228139, TrainingStats.tQuantile(0.975, 10), 1e-5)
        assertEquals(2.042272, TrainingStats.tQuantile(0.975, 30), 1e-5)
        assertEquals(1.998972, TrainingStats.tQuantile(0.975, 62), 1e-5)
        assertEquals(2.997952, TrainingStats.tQuantile(0.99, 7), 1e-5)
        assertEquals(3.169273, TrainingStats.tQuantile(0.995, 10), 1e-5)
        assertEquals(1.644854, TrainingStats.tQuantile(0.95, 100_000), 1e-4)
        // テストの近似（LearnEval：97.5 % 点だけ）と、自由度 10 以上で合う。
        for (df in listOf(10, 20, 62, 200)) assertEquals(LearnEval.tQuantile975(df), TrainingStats.tQuantile(0.975, df), 1e-4)
    }

    @Test
    fun `the group interval is the one of the mirrored evaluation`() {
        val w = listOf(10, 6, 8, 8, 9, 7, 8, 8, 12, 4)
        val t = tally(w.map { it to 16 })
        val (lo, hi) = t.interval(0.05)
        // LearnEvalIntervalTest の手計算：se = sqrt(10/9 · 42) / 160 = 0.042696、t(9) = 2.262157 → ±0.09659。
        assertEquals(0.5 - 0.09659, lo, 2e-4)
        assertEquals(0.5 + 0.09659, hi, 2e-4)
        val r = LearnEval.Result("x").apply {
            for ((g, x) in w.withIndex()) { byGroup[g] = intArrayOf(x, 16); wins += x; losses += 16 - x; games += 16 }
        }
        val (elo, ehi) = r.groupInterval()
        assertEquals(elo, lo, 2e-4)
        assertEquals(ehi, hi, 2e-4)
    }

    @Test
    fun `made-up results give each of the three verdicts`() {
        // 20 組。鍛えた CPU がいつも 10 勝 6 敗：0.625、組ごとの差が無いので幅は 0（強い）。
        val strong = tally(List(20) { 10 to 16 }).looked()
        assertEquals(CheckVerdict.STRONGER, strong.verdict())
        // いつも 6 勝 10 敗（弱い）。
        val weak = tally(List(20) { 6 to 16 }).looked()
        assertEquals(CheckVerdict.WEAKER, weak.verdict())
        // 8 勝 8 敗の組と、上下にぶれる組（差なし）。
        val even = tally(List(20) { if (it % 2 == 0) 11 to 16 else 5 to 16 }).looked()
        assertEquals(CheckVerdict.NO_DIFFERENCE, even.verdict())
        // 同じ CPU どうし（どの組もちょうど半分）：幅は [0.5, 0.5]、「差なし」。
        val same = tally(List(20) { 8 to 16 }).looked()
        assertEquals(CheckVerdict.NO_DIFFERENCE, same.verdict())
        assertEquals(0.5 to 0.5, same.interval(same.alpha()))
        // 0.55 ほどの勝ち（ぶれあり）：多くの組があれば強い、少なければ分からない。
        val noisy = List(200) { listOf(12, 6, 9, 10, 7, 9, 11, 8)[it % 8] to 16 }
        assertEquals(CheckVerdict.STRONGER, tally(noisy).looked().verdict())
        assertEquals(CheckVerdict.NO_DIFFERENCE, tally(noisy.take(16)).looked().verdict())
    }

    @Test
    fun `too few groups give no verdict`() {
        val t = tally(List(TrainingStats.MIN_GROUPS - 1) { 16 to 16 }).looked()
        assertEquals(0, t.looks)
        assertNull(t.verdict())
        val u = tally(List(TrainingStats.MIN_GROUPS) { 16 to 16 }).looked()
        assertEquals(CheckVerdict.STRONGER, u.verdict())
    }

    @Test
    fun `pooling across sessions spends the error rate once`() {
        var sum = 0.0
        for (k in 1..100_000) sum += TrainingStats.alphaForLook(k)
        assertTrue(sum < 0.05)
        assertEquals(0.025, TrainingStats.alphaForLook(1), 1e-12)
        // 同じ組でも、何回目の判定かで幅が広がる（足すたびに判定し直しても、言い過ぎない）。
        val t = tally(List(30) { listOf(11, 7, 9, 10)[it % 4] to 16 })
        val w1 = t.interval(TrainingStats.alphaForLook(1)).let { it.second - it.first }
        val w5 = t.interval(TrainingStats.alphaForLook(5)).let { it.second - it.first }
        assertTrue("$w1 $w5", w5 > w1)
        // 足し算は組ごとの足し算と同じ。
        val a = tally(List(9) { 9 to 16 })
        val b = tally(List(7) { 7 to 15 }, games = 16)
        val both = tally(List(9) { 9 to 16 } + List(7) { 7 to 15 })
        assertEquals(both.copy(looks = 0), (a + b).copy(looks = 0))
    }

    @Test
    fun `inconsistent tallies are caught`() {
        val ok = tally(List(10) { 9 to 15 }).looked()
        assertTrue(ok.isConsistent())
        assertFalse(ok.copy(wins = ok.wins + 1).isConsistent())
        assertFalse(ok.copy(sww = 1).isConsistent())
        assertFalse(ok.copy(games = 16 * 10 + 1, undecided = ok.undecided + 1).isConsistent())
        // 判定の番号は、判定できる数（8 組以上）にだけ付く。番号がファイルの通しの数を超えないかはファイルの確かめ（TrainingStoreTest）。
        assertFalse(tally(List(TrainingStats.MIN_GROUPS - 1) { 9 to 15 }).copy(looks = 1).isConsistent())
        assertFalse(ok.copy(looks = TrainingStats.MAX_LOOKS + 1).isConsistent())
        assertFalse(ok.copy(swn = ok.swn * 10).isConsistent())
    }
}
