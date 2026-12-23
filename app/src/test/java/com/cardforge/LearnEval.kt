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

        /** 決着しなかった局を半分の勝ちに数えたときの勝率（数え方で結論が変わらないかの確かめ）。 */
        val rateCountingUndecided get() = if (games == 0) 0.5 else (wins + 0.5 * (games - decided)) / games

        fun line(): String {
            val (lo, hi) = interval()
            fun r(a: IntArray) = if (a[1] == 0) "-" else "%.3f".format(a[0].toDouble() / a[1])
            return "$label games=$games wins=$wins losses=$losses draws=$draws unfinished=$unfinished " +
                "rate=${"%.3f".format(rate)} ci=[${"%.3f".format(lo)},${"%.3f".format(hi)}] " +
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
}
