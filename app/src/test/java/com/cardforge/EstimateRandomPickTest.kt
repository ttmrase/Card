package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-2：ランダムに取るカード（コスト・手順・ランダムに捨てる）は誰も選ばない。見積もりは都合のよい1つの
 * 取り方（デッキ・手札を残す）で見ていたので、手札1枚・デッキ1枚で「手札・デッキからランダムに1枚墓地へ送り、1枚ドロー
 * する」がいつも一覧に出て、半分ほどデッキが尽きて負けていた。どれを取っても最後まで処理できるときだけ一覧に出る。
 */
class EstimateRandomPickTest {
    private fun monster(name: String) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = 0 }

    /** 24回、手札1枚・デッキ1枚の盤面を作り、一覧に出た回数と、出て発動してデッキが尽きた回数。 */
    private suspend fun trials(make: (PlayerState) -> CardInstance): Pair<Int, Int> {
        var listed = 0
        var decked = 0
        repeat(24) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += monster("山札0")
            a.hand += monster("手札0")
            val card = make(a)
            if (engine.isActivatable(card, a)) {
                listed++
                engine.activateCard(card, a)
                if (state.finished) decked++
            }
        }
        return listed to decked
    }

    @Test
    fun `a random cost from hand or deck followed by a draw is not listed`() = runBlocking {
        // コスト：自分の手札・デッキからランダムに1枚墓地へ送る。効果：1枚ドロー。
        val (listed, decked) = trials { a ->
            testSpell("賭けの儀", DrawAction(PlayerRef.SELF, 1),
                costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.HAND, ZoneType.DECK), selection = SelectionMode.RANDOM, count = 1)))
            ).also { it.ownerIndex = 0; a.hand += it }
        }
        assertEquals("decked out", 0, decked)
        assertEquals("listed", 0, listed)
    }

    @Test
    fun `a random step from hand or deck followed by a draw is not listed`() = runBlocking {
        // 自分の手札・デッキからランダムに1枚墓地へ送り、1枚ドローする。
        val (listed, decked) = trials { a ->
            testSpell("賭けの儀", ToGraveAction(CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.HAND, ZoneType.DECK), selection = SelectionMode.RANDOM, count = 1)),
                DrawAction(PlayerRef.SELF, 1)
            ).also { it.ownerIndex = 0; a.hand += it }
        }
        assertEquals("decked out", 0, decked)
        assertEquals("listed", 0, listed)
    }

    /** デッキが2枚あれば、どちらを送っても1枚引ける：一覧に出て、負けない。 */
    @Test
    fun `reference - a random step that leaves enough cards whatever it takes is listed`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.deck += monster("山札1")
        a.hand += monster("手札0")
        val card = testSpell("賭けの儀", ToGraveAction(CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.HAND, ZoneType.DECK), selection = SelectionMode.RANDOM, count = 1)),
            DrawAction(PlayerRef.SELF, 1)
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertFalse(state.finished)
    }

    /** 「手札をランダムに1枚捨て、手札のモンスター1体を特殊召喚する」：捨てるのがモンスターかもしれないなら一覧に出ない。 */
    @Test
    fun `a random discard that may take the only monster is not listed`() = runBlocking {
        fun listed(secondIsMonster: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.hand += monster("手札の兵")
            a.hand += if (secondIsMonster) monster("手札の兵2") else testSpell("手札の魔法", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 0 }
            val card = testSpell("捨てて呼ぶ", DiscardAction(PlayerRef.SELF, 1, random = true),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertFalse("one monster and one spell: the monster may be discarded", listed(secondIsMonster = false))
        assertTrue("two monsters: one is always left", listed(secondIsMonster = true))
    }

    /** ランダムなコストの後のコストを払えなくなる取り方は、払うときも取らない。払える取り方のどれでも、効果が通ればよい。 */
    @Test
    fun `a random cost is judged over the picks that leave the later costs payable`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += (0 until 3).map { monster("山札$it") }
        a.hand += monster("手札の兵")
        a.hand += testSpell("手札の魔法", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 0 }
        // コスト：手札からランダムに1枚墓地へ送り、手札の魔法1枚を捨てる。効果：1枚ドロー。
        // 魔法を送る取り方では後のコスト（魔法を捨てる）を払えないので、払うときも取らない（モンスターを送る）。
        val card = testSpell("選べない儀", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(
                MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.RANDOM, count = 1)),
                DiscardCost(1, filters = listOf(KindFilter(CardKind.SPELL)))
            )
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activationRefusal(card, a)?.text, engine.isActivatable(card, a))
        assertTrue(state.log.joinToString(), engine.activateCard(card, a))
        assertTrue(a.graveyard.any { it.card.name == "手札の兵" } && a.graveyard.any { it.card.name == "手札の魔法" })
    }
}
