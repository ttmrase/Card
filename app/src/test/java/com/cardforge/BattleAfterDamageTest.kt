package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-04): battle damage is dealt before the battle destruction, and an effect triggered by the damage
 * (or by the first of two destructions) can move a monster first. The battle then must not destroy that monster
 * from wherever it went, and nothing is destroyed after lethal damage has ended the duel.
 */
class BattleAfterDamageTest {

    private val script = Scripted()

    private fun where(state: GameState) =
        "turn=${state.turn} turnPlayer=${state.turnPlayerIndex} phase=${state.phase}\n" + state.log.joinToString("\n")

    /** 「自分がダメージを受けた場合、このカードを手札に戻す」（強制）。 */
    private fun shyMonster(name: String, atk: Int) = testCard(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    mode = ActivationMode.MANDATORY,
                    conditions = listOf(EventCondition(GameEventType.DAMAGE_TAKEN, who = PlayerRef.SELF)),
                    actions = listOf(ToHandAction(CardScope(selfOnly = true)))
                )
            )
        ),
        atk = atk
    ).also { it.position = Position.ATTACK }

    private fun plain(name: String, atk: Int) = testCard(name, CardKind.MONSTER, atk = atk).also { it.position = Position.ATTACK }

    @Test
    fun `a defender that returned to the hand on battle damage is not then destroyed from the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val (a, b) = state.players
        val attacker = plain("剣士", atk = 2000).also { a.monsterZones[0] = it }
        val defender = shyMonster("臆病な兵", atk = 1000).also { b.monsterZones[0] = it }

        engine.declareAttack(attacker, defender)

        assertEquals(where(state), 7000, b.life)
        assertTrue("defender is in ${engine.locate(defender)?.zone}\n" + where(state), b.hand.any { it === defender })
        assertFalse(where(state), b.graveyard.any { it === defender })
        assertFalse(where(state), state.log.any { it.contains("は破壊された") })
    }

    @Test
    fun `an attacker that returned to the hand on battle damage is not then destroyed from the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val (a, b) = state.players
        val attacker = shyMonster("臆病な剣士", atk = 1000).also { a.monsterZones[0] = it }
        val defender = plain("壁", atk = 2000).also { b.monsterZones[0] = it }

        engine.declareAttack(attacker, defender)

        assertEquals(where(state), 7000, a.life)
        assertTrue("attacker is in ${engine.locate(attacker)?.zone}\n" + where(state), a.hand.any { it === attacker })
        assertTrue(where(state), b.monsters.any { it === defender })
    }

    @Test
    fun `lethal battle damage ends the duel before the destruction`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val (a, b) = state.players
        b.life = 500
        val attacker = plain("剣士", atk = 2000).also { a.monsterZones[0] = it }
        val defender = plain("兵", atk = 1000).also { b.monsterZones[0] = it }

        engine.declareAttack(attacker, defender)

        assertTrue(state.finished)
        assertTrue(where(state), state.log.last().contains("勝者"))
        assertTrue(where(state), b.monsters.any { it === defender })
    }

    @Test
    fun `when the first of two destructions moves the other monster, the battle does not destroy it again`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val (a, b) = state.players
        val attacker = plain("剣士", atk = 1500).also { a.monsterZones[0] = it }
        // B's monster: "when this card is destroyed, return all monsters on the field to the hand" (mandatory).
        val defender = testCard(
            "道連れの兵", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.MANDATORY,
                        locations = listOf(ActivationLocation.GRAVEYARD),
                        conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
                        actions = listOf(
                            ToHandAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))
                        )
                    )
                )
            ),
            atk = 1500
        ).also {
            it.position = Position.ATTACK
            b.monsterZones[0] = it
        }

        engine.declareAttack(attacker, defender)

        assertTrue("attacker is in ${engine.locate(attacker)?.zone}\n" + where(state), a.hand.any { it === attacker })
        assertTrue(where(state), b.graveyard.any { it === defender })
        assertEquals(where(state), 1, state.log.count { it.contains("は破壊された") })
    }
}
