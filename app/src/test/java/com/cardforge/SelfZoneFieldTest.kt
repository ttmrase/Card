package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「このカードがフィールドに存在する場合」（SelfZoneCondition の FIELD）は、モンスターゾーンか魔法・罠ゾーンにあれば満たす
 * （b9 の依頼）。カードのある場所はその2つのどちらかとして見つかり、フィールドとは書かれないので、決して満たされなかった。
 */
class SelfZoneFieldTest {
    private fun drawer(name: String, kind: CardKind, zones: List<ZoneType>) = testCard(name, kind, EffectText(clauses = listOf(EffectClause(
        locations = listOf(ActivationLocation.FIELD, ActivationLocation.GRAVEYARD),
        conditions = listOf(SelfZoneCondition(zones)),
        actions = listOf(DrawAction(PlayerRef.SELF, 1))
    ))))

    @Test
    fun `a monster on the field meets the field condition`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += testCard("山札0", CardKind.MONSTER)
        val m = drawer("場の札", CardKind.MONSTER, listOf(ZoneType.FIELD)).also { it.ownerIndex = 0; it.summonedOnTurn = 1; a.monsterZones[0] = it }
        assertTrue(engine.isActivatable(m, a))
        assertTrue(engine.activateCard(m, a))
        assertEquals(1, a.hand.size)
    }

    @Test
    fun `a face-up spell on the field meets the field condition`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val s = drawer("場の魔法", CardKind.SPELL, listOf(ZoneType.FIELD)).also { it.ownerIndex = 0; a.spellTrapZones[0] = it }
        assertTrue(engine.conditionsMet(listOf(SelfZoneCondition(listOf(ZoneType.FIELD))), a, s))
    }

    @Test
    fun `the same card in the graveyard does not meet it`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += testCard("山札0", CardKind.MONSTER)
        val m = drawer("墓地の札", CardKind.MONSTER, listOf(ZoneType.FIELD)).also { it.ownerIndex = 0; a.graveyard += it }
        assertFalse(engine.isActivatable(m, a))
    }

    @Test
    fun `the monster zone and graveyard conditions work as before`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val m = testCard("場の札", CardKind.MONSTER).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        assertTrue(engine.conditionsMet(listOf(SelfZoneCondition(listOf(ZoneType.MONSTER_ZONE))), a, m))
        assertFalse(engine.conditionsMet(listOf(SelfZoneCondition(listOf(ZoneType.SPELL_TRAP_ZONE))), a, m))
        assertFalse(engine.conditionsMet(listOf(SelfZoneCondition(listOf(ZoneType.GRAVEYARD))), a, m))
        assertTrue(engine.conditionsMet(listOf(SelfZoneCondition(emptyList())), a, m))
    }
}
