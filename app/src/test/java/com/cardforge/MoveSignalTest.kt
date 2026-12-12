package com.cardforge

import com.cardforge.TestBoard.monster
import com.cardforge.TestBoard.setFaceDown
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b3 round 2, part (b): items the lanes reported and left, checked against the code.
 */
class MoveSignalTest {

    private val script = Scripted()

    private fun where(state: GameState) =
        "turn=${state.turn} phase=${state.phase}\n" + state.log.joinToString("\n")

    private fun kinds(rec: SignalRecorder) = rec.signals.map { "${it.kind}${it.to?.let { t -> "->$t" } ?: ""}(${it.card?.card?.name})" }

    @Test
    fun `a spell that goes back to the hand after resolving is signalled`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        a.deck += testCard("山札", CardKind.MONSTER)
        val spell = testCard(
            "戻る札", CardKind.SPELL,
            EffectText(afterActivation = AfterActivation.TO_HAND, clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        a.hand += spell
        val rec = SignalRecorder()
        state.listener = rec

        assertTrue(engine.activateCard(spell, a))

        assertTrue("precondition: the spell is back in the hand\n" + where(state), a.hand.any { it === spell })
        assertTrue("no signal for the spell leaving the field: ${kinds(rec)}",
            rec.signals.any { it.card === spell && it.kind != BoardSignalKind.ACTIVATED })
    }

    @Test
    fun `a cost that returns a field monster to the hand is signalled`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val m = monster("戻される兵")
        a.monsterZones[0] = m
        a.deck += testCard("山札", CardKind.MONSTER)
        val spell = testSpell(
            "引き上げの札", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), MoveDestination.HAND))
        )
        a.hand += spell
        val rec = SignalRecorder()
        state.listener = rec

        assertTrue(engine.activateCard(spell, a))

        assertTrue("precondition\n" + where(state), a.hand.any { it === m })
        assertTrue("no signal for the monster the cost returned to the hand: ${kinds(rec)}", rec.signals.any { it.card === m })
    }

    @Test
    fun `a destroyed monster that a replacement sends to the hand is not signalled as sent to the graveyard`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        // B: "B's monsters go to the hand instead of the graveyard" (continuous).
        b.spellTrapZones[0] = testCard(
            "帰還の陣", CardKind.SPELL,
            EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                ReplaceDestinationAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), MoveDestination.HAND)
            ))))
        )
        val m = monster("帰る兵")
        b.monsterZones[0] = m
        val spell = testSpell("破壊の札", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
        a.hand += spell
        val rec = SignalRecorder()
        state.listener = rec
        val events = mutableListOf<GameEventType>()

        assertTrue(engine.activateCard(spell, a))
        state.eventsThisTurn.filter { it.card === m }.forEach { events += it.type }

        assertTrue("precondition\n" + where(state), b.hand.any { it === m })
        val about = rec.signals.filter { it.card === m }.map { it.kind }
        assertFalse("the card went to the hand but the screen is told: $about; events $events",
            BoardSignalKind.SENT_TO_GRAVEYARD in about || (about.isNotEmpty() && about.none { it == BoardSignalKind.RETURNED || it == BoardSignalKind.ADDED_TO_HAND }))
    }

    @Test
    fun `the monsters released for a tribute summon are signalled`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val t = monster("生贄の兵")
        a.monsterZones[0] = t
        val big = testCard("大物", CardKind.MONSTER, level = 6, atk = 2400)
        a.hand += big
        val rec = SignalRecorder()
        state.listener = rec

        assertTrue(engine.normalSummon(big, a, asSet = false))

        assertTrue("precondition\n" + where(state), a.graveyard.any { it === t })
        assertTrue("no signal for the released monster: ${kinds(rec)}", rec.signals.any { it.card === t })
    }

    @Test
    fun `releasing a face-down monster that a replacement sends to the deck does not name it in the log`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        // A's own continuous card: A's monsters go to the deck instead of the graveyard.
        a.spellTrapZones[0] = testCard(
            "輪廻の陣", CardKind.SPELL,
            EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                ReplaceDestinationAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), MoveDestination.DECK_BOTTOM)
            ))))
        )
        val secret = setFaceDown(monster("秘密の兵"))
        a.monsterZones[0] = secret
        val big = testCard("大物", CardKind.MONSTER, level = 6, atk = 2400)
        a.hand += big

        assertTrue(engine.normalSummon(big, a, asSet = false))

        assertTrue("precondition: the released card went into the deck\n" + where(state), a.deck.any { it === secret })
        assertFalse("B reads the name of a card that went face-down into A's deck\n" + where(state),
            state.log.any { it.contains("秘密の兵") })
    }
}

class ConcedeLeftoverTest {
    @Test
    fun `conceding during a cost selection leaves no half-activated spell on the field`() = runBlocking {
        val c = testController(versusAi = false)
        c.attach(this)
        val me = c.state.players[0]
        val scroll = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引き換えの書", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 2)))))
            )
        )
        me.hand.add(scroll)
        assertTrue(c.act { activateCard(scroll, me) })
        untilPromptOrIdle(c)
        assertTrue(c.concede(0))
        repeat(200) { kotlinx.coroutines.yield() }

        assertFalse("the spell stays face-up in the spell/trap zone after the concession: ${me.spellsAndTraps.map { it.card.name }}\n" +
            c.state.log.takeLast(4).joinToString("\n"), me.spellsAndTraps.any { it === scroll })
    }
}

class ReasonLeakTest {
    @Test
    fun `a refused activation's reason in the shared log does not name a card in the activator's deck`() = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val hidden = testCard("隠し玉", CardKind.MONSTER, level = 9, atk = 3000)
        a.deck += hidden
        // "Pay 1000 LP per level of the monster, special summon it from the deck": with 8000 LP a level-9 monster is unaffordable.
        val caller = testCard(
            "呼び水", CardKind.SPELL,
            EffectText(clauses = listOf(EffectClause(
                costs = listOf(PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 1000))),
                actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)))
            )))
        )
        // "Activate a 呼び水 from your hand" (an effect activating another card).
        val opener = testSpell("開門の札", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(NameFilter("呼び水")))))
        a.hand += caller
        a.hand += opener

        engine.activateCard(opener, a)

        assertFalse("B reads the name of a card in A's deck in the log:\n" + state.log.joinToString("\n"),
            state.log.any { it.contains("隠し玉") })
    }
}
