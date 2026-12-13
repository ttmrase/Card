package com.cardforge

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * バッチ6（決まり K）の受け入れの確かめ：生成したカードで対戦させ、盤面が落ち着くたびに（3回に1回）、見えないカードを
 * 別のカードに替えても、各プレイヤーが見る答え（発動できる一覧・使えるカード・断る理由の文・ターンを終える前の確かめ）が
 * 変わらないことを確かめる（[BlindSwapProbe]：替え方と、替えないものの決まり）。
 *
 * 種は、レビュー b5 第7回の替えの調べ（F7Hidden）と、この確かめが de1fd84 で違いを見つけた対戦：
 * 通常の生成プール（regular5）・広い生成プール（wider5）・第7回のねらったプール（aimed7：表にしてから読む・相手の手札を
 * 見る・ランダムに取る・見せるコスト）。どの種も、決まった種の対戦なので、毎回同じ盤面を確かめる。
 * もっと多くの対戦で確かめるときは、F7_HIDDEN=1 を付けて F5FuzzRun / F7FuzzRun を回す。
 */
class BlindSwapPropertyTest {
    private fun violations(kind: String, seeds: List<Long>): List<String> {
        BlindSwapProbe.install()
        try {
            val base = F3Kit.base()
            return seeds.flatMap { seed ->
                val set = seed / 1000
                val game = (seed % 1000).toInt()
                val pool = if (kind == "aimed7") f7Pool(set, base) else f5Pool(kind, set, base)
                val (label, r) = f3Game(if (kind == "wider5") "wider" else "regular", set, game, pool)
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

    private companion object {
        // 102022002・102027003：相手の伏せた罠のフェイズの【強制】で、ターンを終える前の確かめが変わった（352a785 の後で直した）。
        val REGULAR = listOf(
            100010003L, 100018001L, 100048003L, 100063000L, 100087000L, 100406001L, 100002000L, 100005003L, 100022000L,
            102022002L, 102027003L
        )
        val WIDER = listOf(110084004L, 110065000L, 110140000L, 110261000L, 110229001L)
        val AIMED = listOf(130010000L, 130014002L, 130016002L, 130021002L, 130021003L)
    }
}
