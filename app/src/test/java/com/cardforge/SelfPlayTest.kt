package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.Deck
import com.cardforge.model.Library
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自己対戦：でたらめに動く2人（片方を本物の AI にもする）に本物のエンジンで打たせ、
 * 1手ごと・問い合わせごとに盤面の決まりを確かめる（[playFuzzGame]）。
 *
 * - カードが2か所にある・消える、裏側のまま墓地にある、ライフが0なのに終わらない、など盤面の決まり
 * - 選べる枚数より多くを求める問い合わせ（画面が先へ進めなくなる）
 * - 「やめた」のに盤面が変わっている、やめたことが伝わらない
 * - 発動を終えた魔法・罠が、表のまま場に残る
 * - 理由の説明（whyCannot*・activationRefusal）とできること（can*）の食い違い
 *
 * 種を決めてあるので、毎回同じデュエルになる。破れたら、失敗の文に種と直前の手順が出る。
 * 時間がかからないよう、種の数とターン数は少しにしてある（手元で広く回すときは種を増やす）。
 */
class SelfPlayTest {

    private fun run(
        seeds: List<Long>, library: Library, deck: Deck, cfg: FuzzConfig
    ): List<GameResult> = seeds.map { playFuzzGame(it, library, deck, deck, cfg) }

    private fun assertLegal(results: List<GameResult>) {
        assertTrue(describeFailures(results), results.all { it.violations.isEmpty() })
        assertTrue("どのデュエルも動いた", results.all { it.actions > 0 })
    }

    @Test
    fun `random play with the starter deck keeps the board legal`() {
        val library = DefaultData.seed()
        val results = run(listOf(3L, 17L), library, library.decks.first(), FuzzConfig(maxTurns = 12))
        assertLegal(results)
    }

    @Test
    fun `the reasons agree with what can be done at every step`() {
        // 問い合わせのたびに、全てのカードについて理由と判定を比べる（重いので短く）。
        val library = DefaultData.seed()
        val results = run(listOf(29L), library, library.decks.first(), FuzzConfig(maxTurns = 5, readOnlyChecks = true))
        assertLegal(results)
    }

    @Test
    fun `random play with cost and response cards keeps the board legal`() {
        val (library, deck) = StressLibrary.build()
        // 種 8 は、効果で発動させた魔法が発動できずに表のまま残る不具合（レビュー F8）を、直す前なら捕まえる。
        val results = run(listOf(5L, 8L, 11L), library, deck, FuzzConfig(maxTurns = 8))
        assertLegal(results)
    }

    @Test
    fun `the real AI keeps the board legal against random play`() {
        val (library, deck) = StressLibrary.build()
        val results = run(listOf(7L), library, deck, FuzzConfig(maxTurns = 10, aiIndex = 1))
        assertLegal(results)
    }
}
