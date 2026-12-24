package com.cardforge

import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SelfPlayDuel
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * いまの CPU（既定のまま）の対戦ログの要約を書き出す（a2）。ふだんの組では動かない（環境変数 CPU_DIGEST_OUT で動かす）。
 *
 * 使うのは、どの版にもある口だけ（[CpuSelfPlay.PLAIN]・[CpuSelfPlay.play]・[LearnLibraries]）。変える前の版（cf31ac7）と
 * 変えたあとの版で同じものを動かし、書き出した要約を比べる：既定の CPU がまったく同じに打つことの確かめ（a2 の K0）。
 *
 *   CPU_DIGEST_OUT=<file> CPU_DIGEST_LIBS=starter,traps,… CPU_DIGEST_GAMES=200 CPU_DIGEST_SEED=8100001
 *
 * 1行に1局：ライブラリ・種・席0のデッキ・席1のデッキ・先攻・要約・勝った席・ターン数。デッキの組は3つのデッキの並べ方
 * 9通り × 先攻2通り（18 局で一回り）。
 */
class CpuReplayDigestTest {
    @Test
    fun digest() {
        val out = System.getenv("CPU_DIGEST_OUT")
        assumeTrue("CPU_DIGEST_OUT not set", out != null)
        val libs = (System.getenv("CPU_DIGEST_LIBS") ?: "starter,beatdown,traps,summon").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val games = System.getenv("CPU_DIGEST_GAMES")?.toInt() ?: 100
        val first = System.getenv("CPU_DIGEST_SEED")?.toLong() ?: 8_100_001L
        val text = StringBuilder()
        for (name in libs) {
            val lib = LearnLibraries.byName(name)
            for (g in 0 until games) {
                val k = g % 18
                val d0 = lib.decks[(k / 2) % 3]
                val d1 = lib.decks[(k / 6) % 3]
                val fp = k % 2
                val seed = first + g
                val r = CpuSelfPlay.play(SelfPlayDuel(lib.library, d0, d1, seed, fp))
                text.appendLine("$name $seed ${d0.id} ${d1.id} $fp ${r.digest} ${r.winner} ${r.turns}")
            }
            println("digest $name done")
        }
        File(out!!).writeText(text.toString())
    }
}
