package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-05): the monster chosen for a level-priced special summon is never used as a cost.
 *
 * Batch 6 (K-2) changed how a mill cost keeps that rule: it used to take the top of the deck without asking, so a deck
 * monster among those top cards could not be chosen (it would be milled and the payment spent for nothing), and the
 * prompt offered only the monsters outside the top cards: which deck monsters were on top could be read from it. Now the
 * chosen monster is set aside: the mill skips it and takes the next cards. The prompt offers every affordable deck
 * monster whatever the order.
 */
class ReserveMillTest {

    private val script = Scripted()

    /** "Cost: send the top 2 cards of your deck to the graveyard and pay 100 x the level of the monster you summon.
     *  Effect: special summon 1 monster from your deck." */
    private fun abyssCall() = testCard(
        "深淵の呼び声", CardKind.SPELL,
        EffectText(
            clauses = listOf(
                EffectClause(
                    costs = listOf(
                        MillCost(2),
                        PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))
                    ),
                    actions = listOf(
                        SpecialSummonAction(
                            CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)))
                        )
                    )
                )
            )
        )
    )

    @Test
    fun `a deck monster on top can be chosen and the mill takes the cards after it`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = abyssCall()
        me.hand.add(spell)
        val dragon = testCard("山札の竜", CardKind.MONSTER, level = 7, atk = 2500)
        me.deck.add(dragon)
        val soldiers = (0 until 4).map { testCard("山札の兵$it", CardKind.MONSTER, level = 3) }
        me.deck.addAll(soldiers)
        var offered: List<CardInstance> = emptyList()
        script.cards = { asked ->
            if (asked.info.purpose == PromptPurpose.SUMMON_TARGET) {
                offered = asked.candidates
                listOf(soldiers[1])
            } else null
        }

        val done = engine.activateCard(spell, me)

        val log = state.log.joinToString("\n")
        // Every deck monster is offered, the top ones included (the order is hidden).
        assertEquals(log, listOf(dragon) + soldiers, offered)
        assertTrue(log, done)
        assertEquals(log, 8000 - 300, me.life)
        assertTrue(log, me.monsters.any { it === soldiers[1] })
        // The chosen soldier was second: the mill skipped it and took the dragon and the first soldier.
        assertEquals(log, listOf(dragon, soldiers[0]), me.graveyard.filter { it !== spell })
    }

    /** Every deck monster sits in the top two: the chosen one is set aside, the mill takes the other two cards. */
    @Test
    fun `the card can be activated when every deck monster sits in the milled cards`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = abyssCall()
        me.hand.add(spell)
        val dragon = testCard("山札の竜", CardKind.MONSTER, level = 7)
        val soldier = testCard("山札の兵", CardKind.MONSTER, level = 3)
        val magic = testCard("山札の魔法", CardKind.SPELL)
        me.deck.addAll(listOf(dragon, soldier, magic))
        script.cards = { asked -> if (asked.info.purpose == PromptPurpose.SUMMON_TARGET) listOf(dragon) else null }

        assertTrue(engine.activatableCards(me).any { it === spell })
        assertTrue(engine.activateCard(spell, me))
        assertTrue(me.monsters.any { it === dragon })
        assertEquals(listOf(soldier, magic), me.graveyard.filter { it !== spell })
        assertEquals(8000 - 700, me.life)
    }

    /** Not enough other cards to mill once the chosen monster is set aside: not listed. */
    @Test
    fun `the card cannot be activated when the deck has no other cards to mill`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = abyssCall()
        me.hand.add(spell)
        me.deck.add(testCard("山札の竜", CardKind.MONSTER, level = 7))
        me.deck.add(testCard("山札の兵", CardKind.MONSTER, level = 3))

        assertFalse(engine.activatableCards(me).any { it === spell })
    }
}
