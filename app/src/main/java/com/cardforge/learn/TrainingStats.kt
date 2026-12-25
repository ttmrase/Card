package com.cardforge.learn

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

// ===========================================================================
// 「CPUを鍛える」の確かめの数え方（鍛えた CPU と学ぶ前の CPU の鏡の対戦）。
//
// 16 局で1組。組の 16 局は 4 つの枠に分かれ、枠ごとに1つの種と1つのデッキの組で、鍛えた CPU の席（0/1）× 先攻の席（0/1）の
// 4 局を打つ。席を入れ替えた2局は同じ引きなので、組の中の局は独立ではない（a2 の A2R-1）。そこで幅は組を単位にして測る：
// 勝率 p = Σ勝ち / Σ決着した局、組ごとの残り e = 勝ち − p × 決着した局、分散 = G/(G−1) · Σe² / (Σ決着した局)²、
// 幅 = t 分布（自由度 G−1）の点 × 標準誤差（a2 の 4.1 と同じ式。テストの LearnEval にあったものを、製品のコードに移した）。
//
// 組の数を足していくだけで、組ごとの値は残さない（Σ勝ち・Σ決着・Σ勝ち²・Σ勝ち×決着・Σ決着² があれば同じ幅が出る）。
//
// いくつかの回（同じ鍛えた CPU の、別の回の確かめ）を足し合わせてよい。ただし、足すたびに判定し直すと、たまたま幅が 0.5 を
// 外れる機会が増える。そこで k 回目の判定（[CheckTally.looks]）は、両側 α_k = 0.05 / (k (k+1)) の幅で行う。α_k を全部足すと
// 0.05 なので、本当は差が無い CPU を、何回足しても一度でも「強い」「弱い」と言ってしまう見込みは、合わせて 5 % 以下
// （和の上限：いつ足すのをやめても、どの回の結果を見て次を決めても成り立つ）。1回目は 97.5 % の幅、2回目は 99.2 %、……。
// ===========================================================================

/** 確かめの判定。 */
enum class CheckVerdict {
    /** 幅が全部 0.5 より上：鍛えた CPU のほうが強い。 */
    STRONGER,

    /** 幅が 0.5 をまたぐ：差は見えない。 */
    NO_DIFFERENCE,

    /** 幅が全部 0.5 より下：鍛えた CPU のほうが弱い。 */
    WEAKER
}

/**
 * 確かめの数（組を単位に足していったもの）。[groups] は数えた組、[games] はその局の数、[wins]・[losses] は鍛えた CPU の勝ち・負け、
 * [undecided] は引き分けとターンの上限で終わった局、[voidGroups] は無効の局を含んだので数えなかった組。
 * [sww]・[swn]・[snn] は組ごとの 勝ち²・勝ち×決着した局・決着した局² の和。[looks] はこれまでに判定した回数。
 */
@Serializable
data class CheckTally(
    val groups: Int = 0,
    val games: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val undecided: Int = 0,
    val voidGroups: Int = 0,
    val sww: Long = 0,
    val swn: Long = 0,
    val snn: Long = 0,
    val looks: Int = 0
) {
    val decided: Int get() = wins + losses

    /** 決着した局の勝率（決着した局が無ければ 0.5）。 */
    val rate: Double get() = if (decided == 0) 0.5 else wins.toDouble() / decided

    /** 1つの組（[groupWins] 勝・[groupDecided] 局決着・[groupGames] 局）を足したもの。 */
    fun plusGroup(groupWins: Int, groupDecided: Int, groupGames: Int): CheckTally {
        require(groupWins in 0..groupDecided && groupDecided <= groupGames)
        val w = groupWins.toLong()
        val n = groupDecided.toLong()
        return copy(
            groups = groups + 1,
            games = games + groupGames,
            wins = wins + groupWins,
            losses = losses + (groupDecided - groupWins),
            undecided = undecided + (groupGames - groupDecided),
            sww = sww + w * w,
            swn = swn + w * n,
            snn = snn + n * n
        )
    }

    /** 無効の局を含んだ組を1つ数える（勝ち負けには足さない）。 */
    fun plusVoidGroup(): CheckTally = copy(voidGroups = voidGroups + 1)

    /** 2つを足したもの（同じ CPU・同じ読みの深さの、別の回の確かめ）。判定の回数は多いほう。 */
    operator fun plus(o: CheckTally): CheckTally = CheckTally(
        groups + o.groups, games + o.games, wins + o.wins, losses + o.losses, undecided + o.undecided,
        voidGroups + o.voidGroups, sww + o.sww, swn + o.swn, snn + o.snn, maxOf(looks, o.looks)
    )

    /** 勝率の標準誤差（組を単位に）。組が2つより少なければ null。 */
    fun standardError(): Double? {
        if (groups < 2 || decided == 0) return null
        val p = rate
        val n = decided.toDouble()
        val ss = (sww - 2 * p * swn + p * p * snn).coerceAtLeast(0.0)
        return sqrt(groups / (groups - 1.0) * ss) / n
    }

    /** 両側 [alpha] の幅（組を単位に）。組が2つより少なければ [0, 1]。 */
    fun interval(alpha: Double): Pair<Double, Double> {
        val se = standardError() ?: return 0.0 to 1.0
        val h = TrainingStats.tQuantile(1 - alpha / 2, groups - 1) * se
        return maxOf(0.0, rate - h) to minOf(1.0, rate + h)
    }

    /** [look] 回目の判定に使う両側の α（[TrainingStats.alphaForLook]）。 */
    fun alpha(look: Int = looks): Double = TrainingStats.alphaForLook(look)

    /** いまの判定（[looks] 回目の幅で）。組が [TrainingStats.MIN_GROUPS] より少なければ null（まだ分からない）。 */
    fun verdict(): CheckVerdict? = verdictAt(looks)

    fun verdictAt(look: Int): CheckVerdict? {
        if (look < 1 || groups < TrainingStats.MIN_GROUPS || decided == 0) return null
        val (lo, hi) = interval(alpha(look))
        return when {
            lo > 0.5 -> CheckVerdict.STRONGER
            hi < 0.5 -> CheckVerdict.WEAKER
            else -> CheckVerdict.NO_DIFFERENCE
        }
    }

    /** 判定を1回進めたもの（組が足りなければ進めない：足りないうちの判定は数えない）。 */
    fun looked(): CheckTally = if (groups < TrainingStats.MIN_GROUPS || decided == 0) this else copy(looks = looks + 1)

    /** 数の辻褄が合うか（読んだファイルの確かめ）。 */
    fun isConsistent(): Boolean {
        if (groups < 0 || games < 0 || wins < 0 || losses < 0 || undecided < 0 || voidGroups < 0 || looks < 0) return false
        if (wins + losses + undecided != games) return false
        if (games > 16L * groups) return false
        if (sww < 0 || swn < 0 || snn < 0) return false
        if (sww > 256L * groups || swn > 256L * groups || snn > 256L * groups) return false
        // 組ごとの値の和の辻褄：Σw² ≥ (Σw)²/G、Σn² ≥ (Σn)²/G、(Σwn)² ≤ Σw² Σn²、w ≤ n なので Σwn ≥ Σw²。
        if (groups > 0) {
            val g = groups.toDouble()
            if (sww + 1e-9 < wins.toDouble() * wins / g) return false
            if (snn + 1e-9 < decided.toDouble() * decided / g) return false
        } else if (games != 0 || wins != 0 || sww != 0L || snn != 0L) return false
        if (swn.toDouble() * swn > sww.toDouble() * snn * (1 + 1e-12)) return false
        if (swn < sww) return false
        if (looks > groups) return false
        return true
    }
}

/** 確かめの数え方の決めごとと、t 分布の点。 */
object TrainingStats {
    /** 1つの組の局の数（4 つの枠 × 鍛えた CPU の席 2 × 先攻の席 2）。 */
    const val GROUP_GAMES = 16

    /**
     * 判定する組の数の下限。これより少ない組では判定しない（「まだ分からない」）。8 組（128 局）では、幅の半分は
     * およそ ±7 ポイント（a2 の鏡の組の標準誤差は、1局ずつ独立とみたときの 0.6 倍ほど）：学ぶことで出る差（0〜5 ポイント）は
     * 見えず、大きく弱くなったときだけ「弱い」と言える。8 組より少ないと、t 分布の点が大きく（自由度 6 で 97.5 % の幅は 2.97 倍の
     * 標準誤差）、ほとんど何も言えない。
     */
    const val MIN_GROUPS = 8

    /** k 回目の判定の両側の α（k ≥ 1）。全部足すと 0.05。 */
    fun alphaForLook(k: Int): Double = 0.05 / (k.coerceAtLeast(1).toDouble() * (k.coerceAtLeast(1) + 1))

    /**
     * 自由度 [df] の t 分布の [p] 点（0 < p < 1）。分布の関数（正則化された不完全ベータ関数）を二分法で解く。
     * 自由度 1〜1000 で、表の値と小数第4位まで合う（TrainingStatsTest）。
     */
    fun tQuantile(p: Double, df: Int): Double {
        require(p > 0.0 && p < 1.0)
        if (df <= 0) return Double.POSITIVE_INFINITY
        if (p < 0.5) return -tQuantile(1 - p, df)
        if (p == 0.5) return 0.0
        var lo = 0.0
        var hi = 1.0
        while (tCdf(hi, df) < p) {
            hi *= 2
            if (hi > 1e8) return hi
        }
        repeat(200) {
            val mid = (lo + hi) / 2
            if (tCdf(mid, df) < p) lo = mid else hi = mid
            if (hi - lo < 1e-12 * maxOf(1.0, hi)) return (lo + hi) / 2
        }
        return (lo + hi) / 2
    }

    /** 自由度 [df] の t 分布の、[t] 以下の確率。 */
    fun tCdf(t: Double, df: Int): Double {
        val n = df.toDouble()
        val x = n / (n + t * t)
        val tail = 0.5 * regularizedBeta(x, n / 2, 0.5)
        return if (t >= 0) 1 - tail else tail
    }

    /** 正則化された不完全ベータ関数 I_x(a, b)（連分数。Lentz の方法）。 */
    private fun regularizedBeta(x: Double, a: Double, b: Double): Double {
        if (x <= 0.0) return 0.0
        if (x >= 1.0) return 1.0
        val front = exp(lnGamma(a + b) - lnGamma(a) - lnGamma(b) + a * ln(x) + b * ln(1 - x))
        return if (x < (a + 1) / (a + b + 2)) front * betaFraction(x, a, b) / a
        else 1 - front * betaFraction(1 - x, b, a) / b
    }

    private fun betaFraction(x: Double, a: Double, b: Double): Double {
        val tiny = 1e-300
        var c = 1.0
        var d = 1 - (a + b) * x / (a + 1)
        if (abs(d) < tiny) d = tiny
        d = 1 / d
        var h = d
        for (m in 1..500) {
            val mm = m.toDouble()
            var num = mm * (b - mm) * x / ((a + 2 * mm - 1) * (a + 2 * mm))
            d = 1 + num * d; if (abs(d) < tiny) d = tiny
            c = 1 + num / c; if (abs(c) < tiny) c = tiny
            d = 1 / d
            h *= d * c
            num = -(a + mm) * (a + b + mm) * x / ((a + 2 * mm) * (a + 2 * mm + 1))
            d = 1 + num * d; if (abs(d) < tiny) d = tiny
            c = 1 + num / c; if (abs(c) < tiny) c = tiny
            d = 1 / d
            val del = d * c
            h *= del
            if (abs(del - 1) < 1e-15) break
        }
        return h
    }

    /** ガンマ関数の対数（Lanczos の近似。正の引数）。 */
    private fun lnGamma(x: Double): Double {
        val g = 7.0
        val coef = doubleArrayOf(
            0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313,
            -176.61502916214059, 12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7
        )
        if (x < 0.5) return ln(Math.PI / kotlin.math.sin(Math.PI * x)) - lnGamma(1 - x)
        val xx = x - 1
        var a = coef[0]
        val t = xx + g + 0.5
        for (i in 1 until 9) a += coef[i] / (xx + i)
        return 0.5 * ln(2 * Math.PI) + (xx + 0.5) * ln(t) - t + ln(a)
    }
}
