package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-06): whether a face-down card in the spell/trap zone is a spell or a trap is hidden information
 * (decision 14). A card-kind filter must not tell them apart: such a card matches no kind filter (it cannot be chosen,
 * is not counted and does not make a trigger fire), the same rule as attribute, level or name filters. In the monster
 * zone every card is a monster, so a kind filter still sees face-down monsters there.
 */
class FaceDownKindTest {

    private val script = Scripted()

    private val foeTraps = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE, filters = listOf(KindFilter(CardKind.TRAP)))

    @Test
    fun `a kind filter does not tell a face-down trap from a face-down spell`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val setSpell = setTrap(foe, testCard("伏せた魔法", CardKind.SPELL), zone = 0)
        val setTrapCard = setTrap(foe, testCard("伏せた罠", CardKind.TRAP), zone = 1)
        val buster = testSpell("罠崩し", DestroyAction(foeTraps))
        me.hand.add(buster)

        val offered = engine.candidates(foeTraps, me, buster)

        assertTrue("offered ${offered.map { it.card.name }} of two face-down cards", offered.none { it === setTrapCard || it === setSpell })
        // Nothing it could destroy: the card cannot be activated (a set trap alone does not make it usable).
        assertFalse(engine.activatableCards(me).any { it === buster })
    }

    @Test
    fun `a face-up trap still matches a trap filter`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe, testCard("伏せた罠", CardKind.TRAP), zone = 0)
        val open = testCard("表の永続罠", CardKind.TRAP)
        foe.spellTrapZones[1] = open
        val buster = testSpell("罠崩し", DestroyAction(foeTraps))
        me.hand.add(buster)

        assertEquals(listOf(open), engine.candidates(foeTraps, me, buster))
        assertTrue(engine.activatableCards(me).any { it === buster })
    }

    @Test
    fun `a not-a-trap filter does not single out the face-down spell either`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe, testCard("伏せた魔法", CardKind.SPELL), zone = 0)
        setTrap(foe, testCard("伏せた罠", CardKind.TRAP), zone = 1)
        val notTrap = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE, filters = listOf(NotFilter(KindFilter(CardKind.TRAP))))

        assertEquals(emptyList<CardInstance>(), engine.candidates(notTrap, me))
    }

    @Test
    fun `a count of the opponent's traps counts only face-up ones`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe, testCard("伏せた罠", CardKind.TRAP), zone = 0)
        foe.spellTrapZones[1] = testCard("表の永続罠", CardKind.TRAP)
        // "Deal 500 damage for each trap card your opponent controls."
        val count = testSpell("罠の数え歌", DamageAction(PlayerRef.OPPONENT, 0, amountValue = CountValue(foeTraps, multiplier = 500)))
        me.hand.add(count)

        assertTrue(engine.activateCard(count, me))

        assertEquals(state.log.joinToString("\n"), 7500, foe.life)
    }

    @Test
    fun `a face-down monster still matches a monster filter in the monster zone`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val setMonster = testCard("裏の兵", CardKind.MONSTER).also {
            it.faceDown = true
            it.position = Position.DEFENSE
        }
        foe.monsterZones[0] = setMonster
        val scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(KindFilter(CardKind.MONSTER)))

        assertEquals(listOf(setMonster), engine.candidates(scope, me))
    }

    @Test
    fun `a trigger on a trap being targeted does not fire for a face-down trap`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val trap = setTrap(foe, testCard("伏せた罠", CardKind.TRAP), zone = 0)
        // A: "When an opponent's trap card is targeted by an effect, draw 1 card." (mandatory)
        me.monsterZones[0] = testCard(
            "罠の番人", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.MANDATORY,
                        conditions = listOf(
                            EventCondition(GameEventType.TARGETED, who = PlayerRef.OPPONENT, filters = listOf(KindFilter(CardKind.TRAP)))
                        ),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        )
        repeat(3) { me.deck.add(testCard("山札", CardKind.MONSTER)) }
        // A puts a counter on one of B's set cards (choosing it targets it; the card stays face-down).
        val marker = testSpell(
            "目印", AddCounterAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE), counterId = "mark")
        )
        me.hand.add(marker)
        val handBefore = me.hand.size

        assertTrue(engine.activateCard(marker, me))

        assertTrue(trap.faceDown)
        assertEquals("the trigger told A that the set card is a trap\n" + state.log.joinToString("\n"), handBefore - 1, me.hand.size)
    }
}
