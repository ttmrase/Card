package com.cardforge

import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.DepthNames
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingStats
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 「CPUを鍛える」の判定の約束を、作った結果で何度も引いて確かめる（本当の対戦は打たない）。
 *
 * 鍛えた CPU は、どの王者も、どの深さでも、学ぶ前の CPU と差が無い。1組 16 局 = 8 対（同じ種・同じ先攻で席を入れ替えた2局）。
 * 対ごとに、確率 [SPLIT] で「分ける」（1勝1敗）、残りを半分ずつ「鍛えた CPU の2勝」「学ぶ前の CPU の2勝」。
 * 1つのファイルの一生（[SESSIONS] 回の確かめ）を、製品の記録の口（[CpuTrainingFile.withCheck]：池・通しの判定の番号・
 * 使う CPU の決め方）に通し、一度でも「強い」（既定で対戦に使う）と出る割合を数える。
 *
 * 途中で止めた確かめは判定も記録もしない（TrainingVerdictTest）ので、ここには出てこない。1回の確かめの組の数は、選んだ時間で
 * 決まる（5 分：13〜25 組、15 分：38〜75 組。p-cpu-train の 6.2 の見込み）。
 *
 * 場合：
 *  a. 同じ王者・同じ深さで足していく。
 *  b. 回ごとに新しい王者（前の作りでは、回ごとに α = 0.025 からやり直した：PC-1）。
 *  c. 同じ王者で、回ごとに確かめの深さを替える。
 *  d. 意地の悪い選び方：池の勝率が 0.5 より上なら、次は短く（5 分）同じ深さで。そうでなければ深さを替え、長く（15 分）。
 *     王者は回ごとに 3 割の見込みで替わる。前の判定を見てから大きさを選ぶので、和の上限の外（作った結果で見るだけ）。
 *
 * 和の上限：一生のうちに出す判定が K 個なら、「強い」は Σ α_k / 2 ≤ 0.025 以下。
 * 回数は環境変数 TRAINING_SIM_N（既定 3,000）。
 */
class TrainingVerdictGuaranteeTest {

    private val n = System.getenv("TRAINING_SIM_N")?.toInt() ?: 3_000

    private fun group(rng: Random): Int {
        var w = 0
        repeat(8) {
            val u = rng.nextDouble()
            w += when {
                u < SPLIT -> 1
                u < SPLIT + (1 - SPLIT) / 2 -> 2
                else -> 0
            }
        }
        return w
    }

    private fun check(rng: Random, groups: Int): CheckTally {
        var t = CheckTally()
        repeat(groups) { t = t.plusGroup(group(rng), 16, 16) }
        return t
    }

    private fun model(i: Int) = TrainedModel(cards = listOf(TrainedCard("c", "p", field = i + 1.0)), games = 100)

    private fun short(rng: Random) = 13 + rng.nextInt(13)
    private fun long(rng: Random) = 38 + rng.nextInt(38)

    private class Result(val stronger: Double, val any: Double, val looks: Double)

    /** [next]：回ごとに（いまのファイル、王者の番号、深さ）から（新しい王者の番号、深さ、組の数）を選ぶ。 */
    private fun run(seed: Long, next: (Random, CpuTrainingFile, Int, String) -> Triple<Int, String, Int>): Result {
        val rng = Random(seed)
        var stronger = 0
        var any = 0
        var looks = 0L
        repeat(n) {
            var f = CpuTrainingFile()
            var champion = 0
            var depth = DepthNames.OFF
            var hitS = false
            var hitAny = false
            repeat(SESSIONS) {
                val (c, d, m) = next(rng, f, champion, depth)
                champion = c
                depth = d
                f = f.withCheck(model(champion), depth, check(rng, m), 0L)
                val v = f.checkedOf(model(champion))?.verdict
                if (v == CheckVerdict.STRONGER || f.useTrained) hitS = true
                if (v == CheckVerdict.STRONGER || v == CheckVerdict.WEAKER) hitAny = true
            }
            if (hitS) stronger++
            if (hitAny) any++
            looks += f.looks
        }
        return Result(stronger.toDouble() / n, any.toDouble() / n, looks.toDouble() / n)
    }

    private fun other(d: String) = if (d == DepthNames.OFF) DepthNames.BATTLE else DepthNames.OFF

    @Test
    fun `a cpu that is no different is called stronger at most as often as the file's alpha allows`() {
        val bound = (1..SESSIONS).sumOf { TrainingStats.alphaForLook(it) } / 2
        // 作った結果のぶれ（3 標準偏差）を足した上限。
        val slack = 3 * Math.sqrt(bound * (1 - bound) / n)
        val cases = linkedMapOf(
            "a. one champion, one depth" to run(11) { r, _, c, d -> Triple(c, d, short(r)) },
            "b. a new champion every session" to run(12) { r, _, c, d -> Triple(c + 1, d, short(r)) },
            "c. the depth switched every session" to run(13) { r, _, c, d -> Triple(c, other(d), short(r)) },
            "d. sizes and depths chosen from the pooled rate, champions change" to run(14) { r, f, c, d ->
                val nc = if (r.nextDouble() < 0.3) c + 1 else c
                val pool = f.poolOf(model(nc), d)
                if (pool != null && pool.decided > 0 && pool.rate > 0.5) Triple(nc, d, short(r)) else Triple(nc, other(d), long(r))
            }
        )
        val lines = cases.map { (label, r) ->
            "$label: ever stronger ${"%.4f".format(r.stronger)}, ever stronger or weaker ${"%.4f".format(r.any)}, verdicts per file ${"%.1f".format(r.looks)}"
        }
        println("TrainingVerdictGuarantee ($n files x $SESSIONS sessions, split $SPLIT; bound for stronger ${"%.4f".format(bound)}):\n  " + lines.joinToString("\n  "))
        for ((label, r) in cases) {
            assertTrue("$label: ever stronger ${r.stronger} above ${bound + slack}", r.stronger <= bound + slack)
            assertTrue("$label: ever stronger or weaker ${r.any} above ${2 * bound + slack * 1.5}", r.any <= 2 * bound + slack * 1.5)
        }
    }

    private companion object {
        const val SESSIONS = 20
        val SPLIT = System.getenv("TRAINING_SIM_SPLIT")?.toDouble() ?: 0.8
    }
}
