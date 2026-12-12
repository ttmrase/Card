package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-09): endTurnCheck predicts a later phase on a what-if board, but entering that phase fires mandatory
 * phase effects, which cannot run there (they may lock attacks, skip the phase, change ATK). When such an effect is
 * ready for the phase ahead, the check says nothing about that phase: no "still can attack" for monsters the engine
 * will not let attack.
 */
class EndTurnCheckMandatoryTest {

    private val script = Scripted()

    private fun mandatoryAt(name: String, phase: Phase, action: Action) = testCard(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    mode = ActivationMode.MANDATORY,
                    conditions = listOf(PhaseCondition(listOf(phase), PlayerRef.SELF)),
                    actions = listOf(action)
                )
            )
        ),
        atk = 0
    ).also { it.position = Position.DEFENSE }

    private val ownMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun knight(state: GameState) = testCard("騎士", CardKind.MONSTER, atk = 1800).also {
        it.position = Position.ATTACK
        state.players[0].monsterZones[0] = it
    }

    @Test
    fun `endTurnCheck agrees with what the Battle Phase really allows after its mandatory effects`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.MAIN1)
        val me = state.players[0]
        knight(state)
        // "At your Battle Phase, your monsters cannot attack this turn." (mandatory)
        me.monsterZones[1] = mandatoryAt("臆病風", Phase.BATTLE, PreventAttackAction(ownMonsters))

        val predicted = engine.endTurnCheck(me).attackers.map { it.card.name }
        engine.advancePhase() // MAIN1 -> BATTLE: the mandatory effect fires
        val real = me.monsters.filter { engine.canStartAttack(it) }.map { it.card.name }

        assertEquals("endTurnCheck said $predicted, the Battle Phase allows $real\n" + state.log.joinToString("\n"), real, predicted)
        assertEquals(emptyList<String>(), real)
    }

    @Test
    fun `with a mandatory Battle Phase effect ahead, the Main Phase 1 check does not ask about attacks`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.MAIN1)
        val me = state.players[0]
        knight(state)
        // A harmless one ("your monsters gain 200 ATK"): the check cannot know that, so it stays silent.
        me.monsterZones[1] = mandatoryAt("戦の太鼓", Phase.BATTLE, ModifyStatAction(ownMonsters, StatKind.ATK, 200))

        assertFalse(engine.endTurnCheck(me).needsConfirmation)
    }

    @Test
    fun `without a mandatory Battle Phase effect the Main Phase 1 check still names the attackers`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.MAIN1)
        val me = state.players[0]
        knight(state)
        // A mandatory effect of another phase does not matter.
        me.monsterZones[1] = mandatoryAt("夜の鐘", Phase.END, DamageAction(PlayerRef.SELF, 100))

        assertEquals(listOf("騎士"), engine.endTurnCheck(me).attackers.map { it.card.name })
    }

    @Test
    fun `in the Battle Phase a mandatory Main Phase 2 effect ahead leaves the summon part out`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val me = state.players[0]
        knight(state)
        me.hand.add(testCard("新兵", CardKind.MONSTER))
        assertTrue("control: a summon is predicted", engine.endTurnCheck(me).canNormalSummon)
        // "At your Main Phase 2, you cannot normal summon this turn." (mandatory)
        me.monsterZones[1] = mandatoryAt("足止め", Phase.MAIN2, RestrictAction(who = PlayerRef.SELF, kind = RestrictionKind.NORMAL_SUMMON))

        val check = engine.endTurnCheck(me)

        assertFalse(check.canNormalSummon)
        // The Battle Phase is now: its attackers are exact.
        assertEquals(listOf("騎士"), check.attackers.map { it.card.name })
    }
}
