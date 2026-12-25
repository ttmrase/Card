package com.cardforge

import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlin.math.sqrt

/**
 * 学んだ CPU と学ぶ前の CPU の、鏡にした対戦（a1）。16 局で1組：同じ種で、学んだ CPU の席（0/1）× 先攻の席 × デッキの組
 * （学んだ CPU が A・相手が B、B と A、A と A、B と B）を全部打つ。同じデッキどうしも入れるのは、デッキの相性の差が大きい
 * ライブラリ（effects は A が B に 9 割勝つ）で、デッキで決まる局ばかりにならないようにするため。どの席・どのデッキ・先攻後攻にも偏らない。種は [seedBase] から（学習の種 [com.cardforge.learn.TrainConfig.TRAIN_SEED_BASE]
 * より小さい範囲だけを使う：学習と確かめの種は重ならない）。
 *
 * [mismatch] のときは、学んだ CPU は [decks] の2つを交互に使い、相手はいつも [other] を使う（デッキの入れ替えは無し）。
 */
internal object LearnEval {

    class Result(val label: String) {
        var games = 0
        var wins = 0
        var losses = 0
        var draws = 0
        var unfinished = 0
        var turns = 0L
        /** 学んだ CPU の席ごと、先攻・後攻ごと、デッキごとの [勝ち, 決着した局]。 */
        val bySeat = Array(2) { IntArray(2) }
        val byFirst = Array(2) { IntArray(2) }
        val byDeck = HashMap<String, IntArray>()

        val decided get() = wins + losses
        val rate get() = if (decided == 0) 0.5 else wins.toDouble() / decided

        /** 決着した局の勝率の 95 % の幅（Wilson）。 */
        fun interval(): Pair<Double, Double> {
            val n = decided.toDouble()
            if (n == 0.0) return 0.0 to 1.0
            val z = 1.96
            val p = rate
            val c = (p + z * z / (2 * n)) / (1 + z * z / n)
            val h = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / (1 + z * z / n)
            return (c - h) to (c + h)
        }

        /**
         * 組（同じ種の 16 局、[mirrored]）ごとの [勝ち, 決着した局]。1つの組の局は同じ種で打つので独立ではない：席を入れ替えた
         * 2局は、同じ引きの席が2回とも勝ちやすく、学んだ CPU から見ると勝ち負けが逆になりやすい（a2 のレビュー A2R-1）。
         */
        val byGroup = java.util.TreeMap<Int, IntArray>()

        /** 1局ずつの結果。タブ区切りで、組・組の中の番号・学んだ CPU の席・先攻の席・デッキの組・W/L/D/U・ターン数。 */
        val perGame = ArrayList<String>()

        /**
         * 組を単位にした勝率の 95 % の幅（[byGroup]）。勝率は組の勝ちの和 ÷ 組の決着した局の和（比の推定）なので、その分散を
         * 組ごとの残り e = 勝ち − 勝率 × 決着した局 で見積もる：分散 = G/(G−1) · Σe² / (Σ決着した局)²（G は組の数）。幅は
         * 自由度 G−1 の t 分布の 97.5 % 点を掛ける。1局ずつを独立とみる [interval] より、鏡の組では多くの場合に狭い。
         */
        fun groupInterval(): Pair<Double, Double> {
            val g = byGroup.size
            val n = byGroup.values.sumOf { it[1] }.toDouble()
            if (g < 2 || n == 0.0) return 0.0 to 1.0
            val p = byGroup.values.sumOf { it[0] } / n
            val ss = byGroup.values.sumOf { val e = it[0] - p * it[1]; e * e }
            val se = sqrt(g / (g - 1.0) * ss) / n
            val h = tQuantile975(g - 1) * se
            return maxOf(0.0, p - h) to minOf(1.0, p + h)
        }

        /** 決着しなかった局を半分の勝ちに数えたときの勝率（数え方で結論が変わらないかの確かめ）。 */
        val rateCountingUndecided get() = if (games == 0) 0.5 else (wins + 0.5 * (games - decided)) / games

        fun line(): String {
            val (lo, hi) = interval()
            val (glo, ghi) = groupInterval()
            fun r(a: IntArray) = if (a[1] == 0) "-" else "%.3f".format(a[0].toDouble() / a[1])
            return "$label games=$games wins=$wins losses=$losses draws=$draws unfinished=$unfinished " +
                "rate=${"%.3f".format(rate)} ci=[${"%.3f".format(lo)},${"%.3f".format(hi)}] " +
                "gci=[${"%.3f".format(glo)},${"%.3f".format(ghi)}] groups=${byGroup.size} " +
                "rateHalfUndecided=${"%.3f".format(rateCountingUndecided)} avgTurns=${"%.1f".format(turns.toDouble() / maxOf(1, games))} " +
                "seat0=${r(bySeat[0])} seat1=${r(bySeat[1])} first=${r(byFirst[1])} second=${r(byFirst[0])} " +
                byDeck.entries.sortedBy { it.key }.joinToString(" ") { "deck:${it.key}=${r(it.value)}" }
        }
    }

    fun mirrored(
        label: String,
        library: Library,
        decks: List<Deck>,
        trained: SeatFactory,
        base: SeatFactory,
        games: Int,
        seedBase: Long,
        other: Deck? = null,
        maxTurns: Int = SelfPlayDuel.DEFAULT_MAX_TURNS
    ): Result {
        val res = Result(label)
        val (dA, dB) = decks[0] to decks[1]
        for (g in 0 until games) {
            val group = g / 16
            val j = g % 16
            val trainedSeat = j % 2
            val first = (j / 2) % 2
            val pairing = (j / 4) % 4
            val mine = if (pairing == 0 || pairing == 2) dA else dB
            val theirs = other ?: when (pairing) {
                0 -> dB
                1 -> dA
                2 -> dA
                else -> dB
            }
            val seed = seedBase + group
            val duel = if (trainedSeat == 0) SelfPlayDuel(library, mine, theirs, seed, first, maxTurns)
            else SelfPlayDuel(library, theirs, mine, seed, first, maxTurns)
            val r = if (trainedSeat == 0) CpuSelfPlay.play(duel, trained, base) else CpuSelfPlay.play(duel, base, trained)
            res.games++
            res.turns += r.turns
            if (!r.finished) res.unfinished++
            val won = r.winner == trainedSeat
            when {
                r.winner == null && r.finished -> res.draws++
                r.winner == null -> {}
                won -> res.wins++
                else -> res.losses++
            }
            val gr = res.byGroup.getOrPut(group) { IntArray(2) }
            if (r.winner != null) { gr[1]++; if (won) gr[0]++ }
            val mark = when { r.winner == null && r.finished -> "D"; r.winner == null -> "U"; won -> "W"; else -> "L" }
            res.perGame += "$group\t$j\t$trainedSeat\t$first\t$pairing\t$mark\t${r.turns}"
            if (r.winner != null) {
                val w = if (won) 1 else 0
                res.bySeat[trainedSeat][0] += w; res.bySeat[trainedSeat][1]++
                val wentFirst = if (first == trainedSeat) 1 else 0
                res.byFirst[wentFirst][0] += w; res.byFirst[wentFirst][1]++
                val d = res.byDeck.getOrPut(mine.name) { IntArray(2) }
                d[0] += w; d[1]++
            }
        }
        return res
    }

    /**
     * 自由度 [df] の t 分布の 97.5 % 点（両側 95 %）。正規分布の点からの Cornish–Fisher の展開（4項）：自由度 10 以上なら
     * 誤差は 1e-5 より小さい（鏡の確かめは 63 組で、自由度 62）。自由度が小さいほど大きめに外れる（自由度 3 で 0.004 小さい）。
     */
    fun tQuantile975(df: Int): Double {
        val z = 1.959963984540054
        if (df <= 0) return Double.POSITIVE_INFINITY
        val n = df.toDouble()
        val z2 = z * z
        val g1 = (z2 * z + z) / 4
        val g2 = ((5 * z2 + 16) * z2 + 3) * z / 96
        val g3 = (((3 * z2 + 19) * z2 + 17) * z2 - 15) * z / 384
        val g4 = ((((79 * z2 + 776) * z2 + 1482) * z2 - 1920) * z2 - 945) * z / 92160
        return z + g1 / n + g2 / (n * n) + g3 / (n * n * n) + g4 / (n * n * n * n)
    }
}
