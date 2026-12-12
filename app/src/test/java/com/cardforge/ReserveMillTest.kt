package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-05): the monster chosen for a level-priced special summon is never used as a cost. A mill cost takes
 * the top of the deck without asking, so a deck monster among those top cards cannot be chosen: it would be milled and
 * the payment would be spent for nothing.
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
    fun `a deck monster among the cards a mill cost takes cannot be chosen for the summon`() = runBlocking {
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
        // The top two (the dragon and the first soldier) go to the graveyard: they are not offered.
        assertEquals(log, soldiers.drop(1), offered)
        assertTrue(log, done)
        assertEquals(log, 8000 - 300, me.life)
        assertTrue(log, me.monsters.any { it === soldiers[1] })
        assertTrue(log, me.graveyard.any { it === dragon })
    }

    @Test
    fun `the card cannot be activated when every deck monster sits in the milled cards`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = abyssCall()
        me.hand.add(spell)
        me.deck.add(testCard("山札の竜", CardKind.MONSTER, level = 7))
        me.deck.add(testCard("山札の兵", CardKind.MONSTER, level = 3))
        me.deck.add(testCard("山札の魔法", CardKind.SPELL))

        assertFalse(engine.activatableCards(me).any { it === spell })
    }
}
