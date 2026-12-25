package com.cardforge

import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SelfPlayDuel
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * いまの CPU（既定の設定）どうしの対戦のログの要約を書き出す（d1）。ふだんの組では動かない（環境変数 DEEP_GOLDEN_OUT で動かす）。
 *
 * 基のコミット（cf31ac7）の本体のクラスと、このテストのクラスを並べて動かし（このクラスは、基のコミットにもある部品だけを使う）、
 * 書き出した要約を [DeepNeutralReplayTest] の表にする。深く読む設定を足したあとも、既定の CPU が基のコミットとまったく同じに
 * 打つ（同じ種なら同じログ）ことを、その表で確かめる。
 *
 *   DEEP_GOLDEN_OUT=<file> DEEP_GOLDEN_GAMES=6 DEEP_GOLDEN_SEED=6900001 DEEP_GOLDEN_LIBS=starter,…
 */
class DeepGoldenDigest {

    @Test
    fun write() {
        val out = System.getenv("DEEP_GOLDEN_OUT")
        assumeTrue("DEEP_GOLDEN_OUT not set", out != null)
        val games = System.getenv("DEEP_GOLDEN_GAMES")?.toInt() ?: 6
        val seed = System.getenv("DEEP_GOLDEN_SEED")?.toLong() ?: 6_900_001L
        val libs = (System.getenv("DEEP_GOLDEN_LIBS") ?: DeepLibraries.NAMES.joinToString(",")).split(",")
        val text = StringBuilder()
        for (name in libs) {
            val lib = DeepLibraries.byName(name)
            for (g in 0 until games) {
                val r = CpuSelfPlay.play(duel(lib, seed + g, g))
                text.appendLine("$name ${seed + g} ${r.digest} ${r.winner} ${r.turns}")
            }
            File(out!!).writeText(text.toString())
        }
    }

    companion object {
        /** 種 [seed] の1局：デッキ A と B を [g] で席を入れ替えて、先攻も [g] で入れ替える。 */
        internal fun duel(lib: LearnLibraries.Lib, seed: Long, g: Int): SelfPlayDuel {
            val (a, b) = lib.trainDecks
            val swap = g % 2 == 1
            return SelfPlayDuel(lib.library, if (swap) b else a, if (swap) a else b, seed, first = (g / 2) % 2)
        }
    }
}
