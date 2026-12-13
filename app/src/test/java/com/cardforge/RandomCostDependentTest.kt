package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b6 第9回の F9-7：ランダムに取るコストの後に、そのコストが送ったカードを使うコストがあるとき（「手札から
 * ランダムに2枚を墓地へ送り、墓地の○○カテゴリのカード2枚を除外して発動」）、払うとき（randomCostCards）は、残りを
 * どう取っても後のコストを払えなくなるカードだけを飛ばす。見積もりは後のコストを払える取り方があれば一覧に出すのに、
 * 払うときは残りを決まった1つで埋めて確かめたので、どのカードも飛ばされ、毎回断られた。
 */
class RandomCostDependentTest {
    private val cat = com.cardforge.data.DefaultData.seed().master.categories.first().id

    private fun eff() = EffectText(clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 1)))))

    /** A の手札：[plain] 枚のカテゴリ外と [inCategory] 枚のカテゴリの魔法。場の「払い手」の効果を一覧と実際の発動で見る。 */
    private fun run(plain: Int, inCategory: Int): Triple<Boolean, Boolean, List<String>> = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        repeat(5) { a.deck += testCard("山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        repeat(plain) { i -> a.hand += CardInstance(newId(), CardDef(id = "n$i", name = "無$i", kind = CardKind.SPELL, effect = eff())).also { it.ownerIndex = 0 } }
        repeat(inCategory) { i -> a.hand += CardInstance(newId(), CardDef(id = "c$i", name = "類$i", kind = CardKind.SPELL, categoryIds = listOf(cat), effect = eff())).also { it.ownerIndex = 0 } }
        val card = CardInstance(newId(), CardDef(id = "x", name = "払い手", kind = CardKind.MONSTER, effect = EffectText(clauses = listOf(EffectClause(
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 2, selection = SelectionMode.RANDOM, excludeSelf = true)),
                BanishFromGraveCost(2, listOf(CategoryFilter(cat)))),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        val listed = engine.isActivatable(card, a)
        val done = engine.activateCard(card, a)
        Triple(listed, done, a.banished.map { it.card.name }.sorted())
    }

    @Test
    fun `listed means the cost can be paid`() {
        val (listed, done, banished) = run(plain = 3, inCategory = 2)
        assertTrue("listed: the only payable way sends both category cards", listed)
        assertEquals("listed means paid", listed, done)
        assertEquals(listOf("類0", "類1"), banished)
    }

    @Test
    fun `with more category cards the random cost takes two of them`() {
        repeat(5) {
            val (listed, done, banished) = run(plain = 2, inCategory = 3)
            assertTrue(listed)
            assertTrue(done)
            assertEquals(2, banished.size)
            assertTrue(banished.all { it.startsWith("類") })
        }
    }

    @Test
    fun `with one category card it is neither listed nor paid`() {
        val (listed, done, _) = run(plain = 3, inCategory = 1)
        assertEquals(false to false, listed to done)
    }
}
