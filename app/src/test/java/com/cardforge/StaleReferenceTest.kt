package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b3 round 2: the engine keeps acting on a card it picked before a trigger or a response moved or changed that
 * card (siblings of R4-04, which only covered battle destruction after a damage trigger).
 */
class StaleReferenceTest {

    private val script = Scripted()

    private fun where(state: GameState) =
        "turn=${state.turn} turnPlayer=${state.turnPlayerIndex} phase=${state.phase} finished=${state.finished}\n" +
            state.log.joinToString("\n")

    /** "When this card is targeted by an effect: return it to the hand" (mandatory). */
    private fun dodger(name: String) = testCard(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    mode = ActivationMode.MANDATORY,
                    conditions = listOf(EventCondition(GameEventType.TARGETED, selfOnly = true)),
                    actions = listOf(ToHandAction(CardScope(selfOnly = true)))
                )
            )
        )
    )

    @Test
    fun `a target that its own TARGETED trigger returned to the hand is not destroyed in the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val x = dodger("逃げ足の兵")
        b.monsterZones[0] = x
        val spell = testSpell("破壊の札", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
        a.hand.add(spell)

        assertTrue(engine.activateCard(spell, a))

        // X left the field before the destruction: the effect has nothing left to destroy.
        assertTrue("X should be back in B's hand\n" + where(state), b.hand.any { it === x })
        assertFalse("X was destroyed out of B's hand\n" + where(state), b.graveyard.any { it === x })
    }

    @Test
    fun `destroying every opponent monster does not destroy one that an earlier destruction's trigger returned to the hand`() =
        runBlocking {
            val (state, engine) = scriptedGame(script)
            val a = state.players[0]
            val b = state.players[1]
            // B: "when this card is destroyed, return one of your monsters to your hand" (mandatory).
            val rescuer = testCard(
                "身代わりの兵", CardKind.MONSTER,
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.MANDATORY,
                            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
                            actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1)))
                        )
                    ),
                    locations = listOf(ActivationLocation.GRAVEYARD)
                )
            )
            val friend = testCard("仲間の兵", CardKind.MONSTER)
            b.monsterZones[0] = rescuer
            b.monsterZones[1] = friend
            val sweep = testSpell(
                "一掃の札",
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))
            )
            a.hand.add(sweep)

            assertTrue(engine.activateCard(sweep, a))

            assertTrue("precondition: the first destruction's trigger returned the friend to the hand\n" + where(state),
                state.log.any { it.contains("「仲間の兵」を手札に加えた") })
            assertTrue("the rescued friend was then destroyed out of the hand\n" + where(state), b.hand.any { it === friend })
        }

    @Test
    fun `an attacker that a response turned face-down does not go on to battle`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        val attacker = testCard("突撃兵", CardKind.MONSTER, atk = 1500)
        a.monsterZones[0] = attacker
        val defender = testCard("見張り", CardKind.MONSTER, atk = 1000)
        b.monsterZones[0] = defender
        // B's set trap: "set one opponent monster face-down".
        val trap = testCard(
            "月の帳", CardKind.TRAP,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        actions = listOf(
                            ChangePositionAction(
                                CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1),
                                Position.FACE_DOWN_DEFENSE
                            )
                        )
                    )
                )
            )
        )
        setTrap(b, trap)
        script.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) it.candidates.take(1) else null }

        engine.declareAttack(attacker, defender)

        assertTrue("the trap set the attacker face-down\n" + where(state), attacker.faceDown)
        assertTrue("a face-down defence-position monster went on to battle\n" + where(state), b.monsters.any { it === defender })
        assertEquals("damage from a face-down attacker\n" + where(state), 8000, b.life)
    }

    @Test
    fun `no question is asked after a special summon's trigger ended the duel`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        a.graveyard += testCard("眠る兵1", CardKind.MONSTER)
        a.graveyard += testCard("眠る兵2", CardKind.MONSTER)
        // B: "when the opponent special summons, they take 8000 damage" (mandatory).
        b.monsterZones[0] = testCard(
            "見張りの呪い", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.MANDATORY,
                        conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT)),
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 8000))
                    )
                )
            )
        )
        val raise = testSpell(
            "総員起こし",
            SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL),
                positionChoices = listOf(Position.ATTACK, Position.DEFENSE)
            )
        )
        a.hand.add(raise)
        val askedAfterEnd = mutableListOf<String>()
        script.option = { asked, _ ->
            if (state.finished) askedAfterEnd += asked.prompt
            0
        }

        engine.activateCard(raise, a)

        assertTrue(where(state), state.finished)
        assertEquals("asked after the duel ended\n" + where(state), emptyList<String>(), askedAfterEnd)
        assertEquals("monsters summoned after the duel ended\n" + where(state), 1, a.monsters.size)
    }

    @Test
    fun `no cost question is asked after a reveal cost's trigger ended the duel`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        a.hand += testCard("手札1", CardKind.MONSTER)
        a.hand += testCard("手札2", CardKind.MONSTER)
        // B: "when the opponent reveals a card, they take 8000 damage" (mandatory).
        b.monsterZones[0] = testCard(
            "覗き見の呪い", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.MANDATORY,
                        conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.OPPONENT)),
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 8000))
                    )
                )
            )
        )
        val spell = testSpell(
            "告白の札", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(RevealCost(), DiscardCost(1))
        )
        a.hand.add(spell)
        // 引く1枚（デッキが空だと、ドローの効果は発動できない。レビュー b4 の R3-1 から）。
        a.deck += testCard("山札", CardKind.MONSTER)
        val askedAfterEnd = mutableListOf<String>()
        script.cards = { asked ->
            if (state.finished) askedAfterEnd += asked.prompt
            null
        }

        engine.activateCard(spell, a)

        assertTrue(where(state), state.finished)
        assertEquals("asked after the duel ended\n" + where(state), emptyList<String>(), askedAfterEnd)
    }
}
