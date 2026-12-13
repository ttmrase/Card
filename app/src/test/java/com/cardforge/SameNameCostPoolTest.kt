package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b6 第9回の F9-5：捨てる・リリース・墓地から除外するコストの候補（[GameEngine] の discardPool / tributePool /
 * banishPool）は、ほかのコスト（MoveCost・RevealCost）と同じく見えないカードを「当てはまらない」で読む。
 * 「直前に扱ったカードと同名」で直前に扱ったのが相手の見えないカードのとき、「同名かもしれない」で全部の自分のカードが
 * 当てはまり、一覧に出て、本物の名前で払えずに「【コスト】を支払えなかった」で断られていた。
 * 直前に扱ったカードが見えているときは、これまでどおり名前を読んで払える（参照のテスト）。
 */
class SameNameCostPoolTest {
    private fun mon(name: String) = testCard(name, CardKind.MONSTER)

    /**
     * A の直前の効果が扱ったカード：[hidden] なら B の手札の「丙」（B のデッキに戻って見えない）、そうでなければ
     * A の手札の「甲」（A の墓地に送って見えている。A の墓地・手札・場にも「甲」がある）。
     */
    private fun board(cost: Cost, hidden: Boolean): Triple<GameEngine, PlayerState, CardInstance> {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += mon("丙").also { it.ownerIndex = 1 }
        a.graveyard += mon("甲").also { it.ownerIndex = 0 }
        a.hand += mon("甲").also { it.ownerIndex = 0 }
        a.monsterZones[0] = mon("甲").also { it.ownerIndex = 0 }
        val back = if (hidden) testSpell("戻し", ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL)))
        else {
            a.hand += mon("甲").also { it.ownerIndex = 0 }
            testSpell("送り", ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(NameFilter("甲")), count = 1)))
        }
        back.ownerIndex = 0
        a.hand += back
        runBlocking { engine.activateCard(back, a) }
        val card = testSpell("同名払い", RecoverAction(PlayerRef.SELF, 100), costs = listOf(cost)).also { it.ownerIndex = 0; a.hand += it }
        return Triple(engine, a, card)
    }

    private fun listedAndPaid(cost: Cost, hidden: Boolean): Pair<Boolean, Boolean> {
        val (engine, a, card) = board(cost, hidden)
        val listed = engine.isActivatable(card, a)
        val done = runBlocking { engine.activateCard(card, a) }
        return listed to done
    }

    private fun check(cost: Cost) {
        val (listed, done) = listedAndPaid(cost, hidden = true)
        assertEquals("listed=$listed must agree with the real activation", listed, done)
        assertFalse("no own card has the hidden card's name", listed)
        val (seenListed, seenDone) = listedAndPaid(cost, hidden = false)
        assertTrue("a visible handled card is read by name: listed", seenListed)
        assertTrue("a visible handled card is read by name: paid", seenDone)
    }

    @Test fun `banish from the graveyard a card of the same name`() = check(BanishFromGraveCost(1, listOf(AffectedNameFilter())))
    @Test fun `discard a card of the same name`() = check(DiscardCost(1, listOf(AffectedNameFilter())))
    @Test fun `tribute a monster of the same name`() = check(TributeCost(1, listOf(AffectedNameFilter())))

    /**
     * レビュー b7 第10回の R10-4：「直前に扱ったカードと同名ではない」を、編集画面の「ではない」で囲んだ形
     * （NotFilter(AffectedNameFilter())）。A の自分のカードは全部「竜」（墓地へ行く、扱うための魔法も）。A の直前の効果が扱ったのは [handled] という名前の
     * カード：[hidden] なら B の手札から B のデッキへ戻した（見えない）、そうでなければ A の手札から墓地へ送った（見える）。
     * 一覧に出たか・払えたかを返す。
     */
    private fun notSameName(cost: Cost, handled: String, hidden: Boolean): Pair<Boolean, Boolean> {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        a.hand += mon("竜").also { it.ownerIndex = 0 }
        a.graveyard += mon("竜").also { it.ownerIndex = 0 }
        a.monsterZones[0] = mon("竜").also { it.ownerIndex = 0 }
        val back = if (hidden) {
            b.hand += mon(handled).also { it.ownerIndex = 1 }
            testSpell("竜", ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL)))
        } else {
            a.hand += mon(handled).also { it.ownerIndex = 0 }
            testSpell("竜", ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(NameFilter(handled), KindFilter(CardKind.MONSTER)), count = 1)))
        }
        back.ownerIndex = 0
        a.hand += back
        runBlocking { engine.activateCard(back, a) }
        val card = testSpell("別名払い", RecoverAction(PlayerRef.SELF, 100), costs = listOf(cost)).also { it.ownerIndex = 0; a.hand += it }
        val listed = engine.isActivatable(card, a)
        val done = runBlocking { engine.activateCard(card, a) }
        return listed to done
    }

    private fun checkNotSame(make: (List<CardFilter>) -> Cost) {
        for (filters in listOf(listOf<CardFilter>(NotFilter(AffectedNameFilter())), listOf<CardFilter>(AffectedNameFilter(exclude = true)))) {
            val cost = make(filters)
            val hiddenSame = notSameName(cost, "竜", hidden = true)
            assertEquals("$filters: listed must agree with the real activation", hiddenSame.first, hiddenSame.second)
            assertFalse("$filters: a hidden handled card may have the own cards' name", hiddenSame.first)
            assertEquals("$filters: the answer does not depend on the hidden name", hiddenSame, notSameName(cost, "別", hidden = true))
            assertEquals("$filters: a visible handled card of the same name", false to false, notSameName(cost, "竜", hidden = false))
            assertEquals("$filters: a visible handled card of another name", true to true, notSameName(cost, "別", hidden = false))
        }
    }

    @Test fun `discard a card not of the same name, both spellings (R10-4)`() = checkNotSame { DiscardCost(1, it) }
    @Test fun `tribute a monster not of the same name, both spellings (R10-4)`() = checkNotSame { TributeCost(1, it) }
    @Test fun `banish from the graveyard a card not of the same name, both spellings (R10-4)`() = checkNotSame { BanishFromGraveCost(1, it) }
}
