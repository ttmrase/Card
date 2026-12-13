package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-08, r5-03): a cost that adds a card to the hand signals ADDED_TO_HAND only once the whole payment went
 * through. When a later cost runs short and the payment is rolled back, the card is back in the graveyard and the screen
 * gets no signal (no draw sound, no caption, no CPU pause for it).
 */
class CostSignalTest {

    private val script = Scripted()

    private val handCount = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL), multiplier = 1000)

    /** Costs: return 1 card from your graveyard to the hand, then pay 1000 x (cards in your hand) life. */
    private fun riskyDeal(): CardInstance = testSpell(
        "危うい取引", DrawAction(PlayerRef.SELF, 1),
        costs = listOf(
            MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD), MoveDestination.HAND),
            PayLifeCost(0, amountValue = handCount)
        )
    ).also {
        // Set the turn before, so activating it does not take a card out of the hand.
        it.faceDown = true
        it.setOnTurn = 1
    }

    @Test
    fun `a rolled-back payment leaves no ADDED_TO_HAND signal behind`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val me = state.players[0]
        val spell = riskyDeal()
        me.spellTrapZones[0] = spell
        // 7 cards in hand: 7000 < 8000 before paying; after the first cost 8 cards -> 8000, which leaves no life.
        repeat(7) { me.hand.add(testCard("手札$it", CardKind.MONSTER)) }
        val buried = testCard("墓地の兵", CardKind.MONSTER)
        me.graveyard.add(buried)
        me.deck.add(testCard("山札", CardKind.MONSTER))
        // Review b5 (F5-2): the list reads the life cost after the first cost, as the payment does, so this card is no
        // longer offered (before, it was listed and then refused). The payment is forced here through the clause entry,
        // which does not ask the list, to keep the rollback itself under test.
        assertFalse("not listed: the life cost is read after the first cost", engine.activatableCards(me).any { it === spell })
        state.signals.clear()
        val countBefore = state.signalCount

        val done = engine.activateClauseForTest(spell, 0, me)

        assertFalse(done)
        assertTrue("the board is rolled back", me.graveyard.any { it === buried })
        assertEquals(8000, me.life)
        assertEquals(7, me.hand.size)
        assertTrue(
            "signals of a payment that did not happen: ${state.signals.map { "${it.kind} ${it.text}" }}",
            state.signals.none { it.kind == BoardSignalKind.ADDED_TO_HAND }
        )
        assertEquals("nothing was signalled", countBefore, state.signalCount)
    }

    @Test
    fun `a payment that goes through signals the card added to the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val me = state.players[0]
        val spell = riskyDeal()
        me.spellTrapZones[0] = spell
        repeat(2) { me.hand.add(testCard("手札$it", CardKind.MONSTER)) }
        val buried = testCard("墓地の兵", CardKind.MONSTER)
        me.graveyard.add(buried)
        me.deck.add(testCard("山札", CardKind.MONSTER))
        state.signals.clear()

        assertTrue(engine.activateCard(spell, me))

        val added = state.signals.single { it.kind == BoardSignalKind.ADDED_TO_HAND }
        assertTrue(added.card === buried)
        assertEquals("「墓地の兵」（墓地から）", added.text)
        assertEquals(5000, me.life)
    }
}
