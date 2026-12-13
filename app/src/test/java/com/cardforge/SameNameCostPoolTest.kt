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
}
