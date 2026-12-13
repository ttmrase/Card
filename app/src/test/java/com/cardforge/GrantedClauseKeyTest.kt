package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 与えられた効果は、番号ではなく出どころ（与えるカード・その効果・付与）で覚える（レビュー b5 の F5-7）。与えられた効果は
 * 自前の効果の後ろに並ぶので、与えるカードが場を離れると番号がずれる。番号で覚えていたので、1ターンに1度の与えられた効果が
 * もう一度使え、与えられた誘発が、先の誘発が与えるカードを消したところで消えていた。
 */
class GrantedClauseKeyTest {
    private fun granter(name: String, clause: EffectClause) = testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.CONTINUOUS,
        actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), clause))
    )))).also { it.ownerIndex = 0 }

    private fun receiver(owner: PlayerState) = testCard("受け手", CardKind.MONSTER).also {
        it.ownerIndex = owner.index; it.summonedOnTurn = 1; owner.monsterZones[0] = it
    }

    @Test
    fun `a once-per-turn granted effect is not offered again after an earlier grant leaves`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val t = receiver(a)
        val g1 = granter("与える一", EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)), limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1))))
        val g2 = granter("与える二", EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 200)), limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1))))
        a.spellTrapZones[0] = g1
        a.spellTrapZones[1] = g2
        assertTrue(engine.activateClauseForTest(t, 1, a))
        assertEquals(7800, b.life)
        engine.sendToGraveyard(g1)
        assertEquals("the 200 effect (now the first) was used this turn", emptyList<Int>(), engine.activatableClauses(t, a))
    }

    @Test
    fun `the other granted effect is still offered once`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val t = receiver(a)
        val g1 = granter("与える一", EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)), limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1))))
        val g2 = granter("与える二", EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 200)), limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1))))
        a.spellTrapZones[0] = g1
        a.spellTrapZones[1] = g2
        assertTrue(engine.activateClauseForTest(t, 1, a))
        assertEquals(listOf(0), engine.activatableClauses(t, a))
        assertTrue(engine.activateClauseForTest(t, 0, a))
        assertEquals(7700, b.life)
        assertEquals(emptyList<Int>(), engine.activatableClauses(t, a))
    }

    @Test
    fun `a granted trigger is not lost when an earlier granted trigger removes its own granter`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        receiver(a)
        val drawn = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF))
        a.spellTrapZones[0] = granter("与える一", EffectClause(mode = ActivationMode.MANDATORY, conditions = drawn,
            actions = listOf(DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, filters = listOf(NameFilter("与える一")), selection = SelectionMode.ALL)))))
        a.spellTrapZones[1] = granter("与える二", EffectClause(mode = ActivationMode.MANDATORY, conditions = drawn,
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 1000))))
        a.deck += testCard("山札0", CardKind.MONSTER).also { it.ownerIndex = 0 }
        ui.skipping += 1
        engine.draw(a, 1)
        assertEquals("与える二's trigger was there at the draw: ${state.log.takeLast(5)}", 7000, b.life)
    }

    @Test
    fun `an own once-per-turn effect keeps its limit as before`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val m = testCard("自前", CardKind.MONSTER, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)), limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1)))
        ))).also { it.ownerIndex = 0; it.summonedOnTurn = 1; a.monsterZones[0] = it }
        a.spellTrapZones[0] = granter("与える", EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))))
        assertTrue(engine.activateClauseForTest(m, 0, a))
        assertEquals(listOf(1), engine.activatableClauses(m, a))
        assertEquals(7900, b.life)
    }
}
