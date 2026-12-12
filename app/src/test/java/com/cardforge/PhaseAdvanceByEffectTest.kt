package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-01, R4-02, R4-03): a mandatory phase effect that moves the turn on (END_TURN / SKIP_PHASE at the
 * End Phase or the Draw Phase), or that ends the duel, now fires by itself. The callers of
 * offerPhaseActivations (endTurnImmediately, advancePhase, startNextTurn) keep going after it.
 */
class PhaseAdvanceByEffectTest {

    private val script = Scripted()

    private fun mandatoryAt(name: String, phase: Phase, action: Action, limited: Boolean, who: PlayerRef = PlayerRef.SELF) =
        testCard(
            name, CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.MANDATORY,
                        conditions = listOf(PhaseCondition(listOf(phase), who)),
                        actions = listOf(action),
                        limits = if (limited) listOf(UsageLimit()) else emptyList()
                    )
                )
            )
        )

    private fun fillDecks(state: GameState, n: Int = 6) =
        state.players.forEach { p -> repeat(n) { p.deck.add(testCard("山札${p.index}", CardKind.MONSTER)) } }

    private fun where(state: GameState) =
        "turn=${state.turn} turnPlayer=${state.turnPlayerIndex} phase=${state.phase}\n" + state.log.joinToString("\n")

    @Test
    fun `an End Phase mandatory END_TURN with a once-per-turn limit does not skip the next player's turn`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        state.players[0].monsterZones[0] = mandatoryAt("終わりの鐘", Phase.END, AdvancePhaseAction(PhaseAdvance.END_TURN), limited = true)
        fillDecks(state)

        engine.endTurnImmediately()

        // A ends turn 2; B's turn 3 should now be running (Main Phase 1).
        assertEquals(where(state), 3, state.turn)
        assertEquals(where(state), 1, state.turnPlayerIndex)
    }

    @Test
    fun `an End Phase mandatory SKIP_PHASE does not skip the next player's turn`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        state.players[0].monsterZones[0] = mandatoryAt("飛ばしの鐘", Phase.END, AdvancePhaseAction(PhaseAdvance.SKIP_PHASE), limited = false)
        fillDecks(state)

        engine.endTurnImmediately()

        assertEquals(where(state), 3, state.turn)
        assertEquals(where(state), 1, state.turnPlayerIndex)
    }

    @Test
    fun `an End Phase mandatory SKIP_PHASE reached through advancePhase does not run the hand limit for the next player`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.MAIN2)
        state.players[0].monsterZones[0] = mandatoryAt("飛ばしの鐘", Phase.END, AdvancePhaseAction(PhaseAdvance.SKIP_PHASE), limited = false)
        fillDecks(state)
        // B holds 7 cards (one over the limit) going into its own turn: it must not be asked to discard in its Main Phase 1.
        repeat(7) { state.players[1].hand.add(testCard("B手札", CardKind.MONSTER)) }

        engine.advancePhase() // MAIN2 -> END

        val handLimitAsks = script.of(PromptPurpose.HAND_LIMIT)
        assertTrue(
            "hand limit asked of ${handLimitAsks.map { it.playerIndex }} during turn ${state.turn} ${state.phase}\n" + where(state),
            handLimitAsks.none { it.playerIndex == 1 }
        )
        assertEquals(where(state), 3, state.turn)
    }

    @Test(timeout = 20_000)
    fun `an End Phase mandatory END_TURN without a limit ends the turn once`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        state.players[0].monsterZones[0] = mandatoryAt("終わりの鐘", Phase.END, AdvancePhaseAction(PhaseAdvance.END_TURN), limited = false)
        fillDecks(state)

        val error = runCatching { engine.endTurnImmediately() }.exceptionOrNull()

        assertEquals("exception: $error", null, error)
        assertEquals(where(state).take(2000), 3, state.turn)
        assertEquals(1, state.turnPlayerIndex)
    }

    @Test
    fun `a Draw Phase mandatory END_TURN does not make the player draw during the next turn`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        // B's card: at B's own Draw Phase, end the turn (once per turn).
        state.players[1].monsterZones[0] = mandatoryAt("寝坊の兵", Phase.DRAW, AdvancePhaseAction(PhaseAdvance.END_TURN), limited = true)
        fillDecks(state)
        val bHand = state.players[1].hand.size

        engine.endTurnImmediately() // A ends turn 2 -> B's turn 3 starts and ends at its Draw Phase -> A's turn 4

        assertEquals(where(state), 4, state.turn)
        assertEquals(where(state), 0, state.turnPlayerIndex)
        assertEquals(where(state), Phase.MAIN1, state.phase)
        // B's turn ended in its Draw Phase, before the draw: B must not draw during A's turn 4.
        assertEquals(where(state), bHand, state.players[1].hand.size)
    }

    @Test
    fun `a mandatory skip of the Draw Phase skips the draw and runs Main Phase 1 once`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val b = state.players[1]
        // B: "skip your Draw Phase" (mandatory) and "at your Main Phase 1 you take 100 damage" (mandatory).
        b.monsterZones[0] = mandatoryAt("怠け者", Phase.DRAW, AdvancePhaseAction(PhaseAdvance.SKIP_PHASE), limited = false)
        b.monsterZones[1] = mandatoryAt("朝の税", Phase.MAIN1, DamageAction(PlayerRef.SELF, 100), limited = false)
        fillDecks(state)
        val bHand = b.hand.size

        engine.endTurnImmediately() // A ends turn 2 -> B's turn 3

        assertEquals(where(state), 3, state.turn)
        assertEquals(where(state), Phase.MAIN1, state.phase)
        assertEquals("B's Draw Phase was skipped, so B draws nothing\n" + where(state), bHand, b.hand.size)
        assertEquals("Main Phase 1 starts once\n" + where(state), 7900, b.life)
    }

    @Test
    fun `a mandatory TO_END_PHASE at the Draw Phase leaves the turn in its End Phase`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val b = state.players[1]
        b.monsterZones[0] = mandatoryAt("早寝の兵", Phase.DRAW, AdvancePhaseAction(PhaseAdvance.TO_END_PHASE), limited = true)
        fillDecks(state)

        engine.endTurnImmediately() // A ends turn 2 -> B's turn 3 goes to its End Phase

        assertEquals(where(state), 3, state.turn)
        assertEquals("the turn went to its End Phase and must not come back to Main Phase 1\n" + where(state), Phase.END, state.phase)
    }

    @Test
    fun `an End Phase mandatory effect that ends the duel does not ask for the hand limit afterwards`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        me.life = 500
        me.monsterZones[0] = mandatoryAt("維持費の悪魔", Phase.END, DamageAction(PlayerRef.SELF, 500), limited = true)
        repeat(7) { me.hand.add(testCard("手札", CardKind.MONSTER)) }
        fillDecks(state)

        engine.endTurnImmediately()

        assertTrue(state.finished)
        assertTrue(
            "asked after the duel ended: ${script.asked.map { it.prompt }}\n" + where(state),
            script.of(PromptPurpose.HAND_LIMIT).isEmpty()
        )
        assertEquals("cards discarded after the duel ended\n" + where(state), 7, me.hand.size)
    }

    @Test
    fun `entering the End Phase and then ending the turn fires an End Phase mandatory effect once`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.MAIN2)
        val me = state.players[0]
        me.monsterZones[0] = mandatoryAt("維持費の悪魔", Phase.END, DamageAction(PlayerRef.SELF, 300), limited = false)
        fillDecks(state)

        engine.advancePhase() // MAIN2 -> END: the upkeep fires
        assertEquals(where(state), 7700, me.life)
        engine.endTurnImmediately() // already in the End Phase: it is not entered again

        assertEquals(where(state), 7700, me.life)
        assertEquals(where(state), 3, state.turn)
    }

    @Test
    fun `a turn ended by an effect while going to the End Phase stops the walk to the End Phase`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val b = state.players[1]
        // B: "at your Draw Phase, go to the End Phase" and "at your Main Phase 1, end the turn".
        b.monsterZones[0] = mandatoryAt("早寝の兵", Phase.DRAW, AdvancePhaseAction(PhaseAdvance.TO_END_PHASE), limited = true)
        b.monsterZones[1] = mandatoryAt("寝坊の兵", Phase.MAIN1, AdvancePhaseAction(PhaseAdvance.END_TURN), limited = true)
        // A: "at your End Phase, take 300 damage" shows whether A's End Phase came.
        val a = state.players[0]
        a.monsterZones[0] = mandatoryAt("維持費の悪魔", Phase.END, DamageAction(PlayerRef.SELF, 300), limited = true)
        fillDecks(state)

        engine.endTurnImmediately() // A ends turn 2 -> B's turn 3 ends at its Main Phase 1 -> A's turn 4

        // A's turn 4 must not be walked on to its End Phase by B's "go to the End Phase".
        assertEquals("only the End Phase of turn 2 came\n" + where(state), 7700, a.life)
        assertEquals(where(state), 4, state.turn)
        assertEquals(where(state), 0, state.turnPlayerIndex)
        assertEquals(where(state), Phase.MAIN1, state.phase)
    }

    @Test(timeout = 20_000)
    fun `mandatory effects that end every turn at its Draw Phase stop after one turn of each player`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        // "At each player's Draw Phase, end the turn." (mandatory, no limit): nobody would ever get to play.
        state.players[0].monsterZones[0] =
            mandatoryAt("止まった時計", Phase.DRAW, AdvancePhaseAction(PhaseAdvance.END_TURN), limited = false, who = PlayerRef.BOTH)
        fillDecks(state)

        val error = runCatching { engine.endTurnImmediately() }.exceptionOrNull()

        assertEquals("exception: $error", null, error)
        // B's turn 3 and A's turn 4 were ended by the effect; B's turn 5 goes on and B gets to play.
        assertEquals(where(state), 5, state.turn)
        assertEquals(where(state), 1, state.turnPlayerIndex)
        assertEquals(where(state), Phase.MAIN1, state.phase)
        assertTrue(where(state), state.log.any { it.startsWith("効果だけでターンが続けて終わった") })
    }
}
