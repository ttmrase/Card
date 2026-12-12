package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (r5-04): a signal's per-viewer flag (cardKnownTo) agrees with what the signal shows: a DRAW hides the drawn
 * cards from the other player, and a card whose caption names it (it was public before it moved) is known to both.
 */
class SignalFlagTest {

    private val script = Scripted()

    @Test
    fun `a draw hides the drawn cards from the other player`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val b = state.players[1]
        val drawn = testCard("引いた札", CardKind.MONSTER)
        b.deck += drawn
        state.signals.clear()

        engine.draw(b, 1)

        val draw = state.signals.single { it.kind == BoardSignalKind.DRAW }
        assertEquals(listOf(drawn), draw.cards)
        assertFalse("A may not see B's drawn card", draw.cardKnownTo(0))
        assertTrue("B may see it", draw.cardKnownTo(1))
        assertFalse(draw.cardKnownTo(null))
    }

    @Test
    fun `a card added from the graveyard is named and known to both, one from the deck is neither`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val a = state.players[0]
        val back = testCard("拾う者", CardKind.MONSTER)
        a.graveyard += back
        val searched = testCard("探し物", CardKind.MONSTER)
        a.deck += searched
        a.deck += testCard("山札", CardKind.MONSTER)
        a.hand += testSpell("回収", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD)))
        a.hand += testSpell(
            "探索", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("探し物"))))
        )
        state.signals.clear()

        assertTrue(engine.activateCard(a.hand.first { it.card.name == "回収" }, a))
        assertTrue(engine.activateCard(a.hand.first { it.card.name == "探索" }, a))

        val added = state.signals.filter { it.kind == BoardSignalKind.ADDED_TO_HAND }
        val fromGrave = added.single { it.card === back }
        assertTrue(fromGrave.text, fromGrave.text.contains("拾う者"))
        assertTrue("B saw it in the graveyard", fromGrave.cardKnownTo(1))
        val fromDeck = added.single { it.card === searched }
        assertFalse(fromDeck.text, fromDeck.text.contains("探し物"))
        assertFalse(fromDeck.cardKnownTo(1))
        assertTrue(fromDeck.cardKnownTo(0))
    }

    @Test
    fun `a face-up monster returned to the hand is named and known to both`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val (a, b) = state.players
        val theirs = testCard("帰る兵", CardKind.MONSTER).also { b.monsterZones[0] = it }
        a.hand += testSpell("押し戻し", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        state.signals.clear()

        assertTrue(engine.activateCard(a.hand.first(), a))

        val returned = state.signals.single { it.kind == BoardSignalKind.RETURNED }
        assertTrue(returned.text, returned.text.contains("帰る兵"))
        assertTrue("A saw it on the field", returned.cardKnownTo(0))
        assertTrue(returned.cardKnownTo(null))
    }

    @Test
    fun `a face-down card returned to the hand stays hidden from the other player`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3)
        val (a, b) = state.players
        val set = setTrap(b, testCard("伏せ札", CardKind.TRAP))
        a.hand += testSpell("押し戻し", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE)))
        state.signals.clear()

        assertTrue(engine.activateCard(a.hand.first(), a))

        val returned = state.signals.single { it.kind == BoardSignalKind.RETURNED }
        assertTrue(returned.card === set)
        assertFalse(returned.text, returned.text.contains("伏せ札"))
        assertFalse(returned.cardKnownTo(0))
        assertTrue(returned.cardKnownTo(1))
    }
}
