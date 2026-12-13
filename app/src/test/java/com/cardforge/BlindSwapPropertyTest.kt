package com.cardforge

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * バッチ6（決まり K）の受け入れの確かめ：生成したカードで対戦させ、盤面が落ち着くたびに（3回に1回）、見えないカードを
 * 別のカードに替えても、各プレイヤーが見る答え（発動できる一覧・使えるカード・断る理由の文・自分のカード1枚ずつの確かめ・
 * 応答できるカード・ターンを終える前の確かめ）が変わらないことを確かめる（[BlindSwapProbe]：替え方と、替えないものの
 * 決まり）。替えるカードには、この対戦に無いカード（別の種のプールのカードを付け替えたもの）も使う。
 *
 * 種は、レビュー b5 第7回の替えの調べ（F7Hidden）と、この確かめが de1fd84 で違いを見つけた対戦（通常の生成プール regular5・
 * 広い生成プール wider5・第7回のねらったプール aimed7：表にしてから読む・相手の手札を見る・ランダムに取る・見せるコスト）、
 * レビュー b6 第8回の調べ（R8Probe）が 07aa2ce で違いを見つけた対戦（regular5 150252001：相手の手札から特殊召喚して種類を
 * 読む、wider5 160215000：相手の手札から送ったカードと同じ名前、第8回のねらったプール aimed8：見えないカードを出す・表にする・
 * 扱ってから読む、1枚しか存在できないカード、「カードを発動する」の中の「〜できない」、負の倍率）。
 * どの種も、決まった種の対戦なので、毎回同じ盤面を確かめる。もっと多くの対戦で確かめるときは、F7_HIDDEN=1 を付けて
 * F5FuzzRun / F7FuzzRun を、F8_HIDDEN=1 を付けて F8FuzzRun を回す。
 */
class BlindSwapPropertyTest {
    private fun violations(kind: String, seeds: List<Long>): List<String> {
        BlindSwapProbe.install()
        try {
            val base = F3Kit.base()
            return seeds.flatMap { seed ->
                val set = seed / 1000
                val game = (seed % 1000).toInt()
                fun pool(s: Long) = when (kind) {
                    "aimed7" -> f7Pool(s, base)
                    "aimed8" -> f8Pool(s, base)
                    else -> f5Pool(kind, s, base)
                }
                BlindSwapProbe.outside = blindSwapOutside(pool(set + 500_000))
                val (label, r) = f3Game(if (kind == "wider5") "wider" else "regular", set, game, pool(set))
                r.res.violations.filter { it.kind.startsWith("blind-swap") }.map { "$label: ${it.kind} ${it.detail}" }
            }
        } finally {
            BlindSwapProbe.uninstall()
        }
    }

    @Test
    fun `regular pool - hidden cards never change what a player sees`() {
        assertEquals(emptyList<String>(), violations("regular5", REGULAR))
    }

    @Test
    fun `wider pool - hidden cards never change what a player sees`() {
        assertEquals(emptyList<String>(), violations("wider5", WIDER))
    }

    @Test
    fun `aimed pool - hidden cards never change what a player sees`() {
        assertEquals(emptyList<String>(), violations("aimed7", AIMED))
    }

    @Test
    fun `pass-8 aimed pool - hidden cards never change what a player sees`() {
        assertEquals(emptyList<String>(), violations("aimed8", AIMED8))
    }

    private companion object {
        // 102022002・102027003：相手の伏せた罠のフェイズの【強制】で、ターンを終える前の確かめが変わった（352a785 の後で直した）。
        // 150252001：レビュー b6 第8回（相手の手札から特殊召喚したカードの種類、F8-1 a）。
        val REGULAR = listOf(
            100010003L, 100018001L, 100048003L, 100063000L, 100087000L, 100406001L, 100002000L, 100005003L, 100022000L,
            102022002L, 102027003L, 150252001L
        )
        // 160215000：レビュー b6 第8回（相手の手札から送ったカードと同じ名前、F8-1 c）。
        val WIDER = listOf(110084004L, 110065000L, 110140000L, 110261000L, 110229001L, 160215000L)
        val AIMED = listOf(130010000L, 130014002L, 130016002L, 130021002L, 130021003L)
        // レビュー b6 第8回の aimed8 で、07aa2ce に違いが出た対戦（F8-1 a・c・d と、調べのカウンターの落とし：F8-7）。
        val AIMED8 = listOf(190002002L, 190003004L, 190005002L, 190007000L, 190013001L, 190036001L)
    }
}
