package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 選んだカード（効果の対象・攻撃するモンスター・攻撃対象）は、選んでから動いたら、もう選んだカードではない。場を離れて
 * 戻ってきたカードも、場では新しいカード（レビュー b5 の F5-6）。「同じプレイヤーの同じ領域にあるか」で見ていたので、
 * 対象に取られて除外され、特殊召喚し直されたモンスターが、前の効果に破壊され、攻撃され続けていた。
 */
class ChosenCardTest {
    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 自分が [trigger] されたら、自分を除外する（【強制】）。 */
    private fun escaper(trigger: GameEventType) = testCard("逃げる札", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(trigger, selfOnly = true)),
        actions = listOf(BanishAction(CardScope(selfOnly = true)))
    ))), atk = 500)

    /** 自分のカードが除外された場合、そのカードを特殊召喚する（【強制】）。 */
    private fun recaller() = testCard("呼び戻す札", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(GameEventType.BANISHED, who = PlayerRef.SELF)),
        actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.BANISHED, triggerCard = TriggerCardRef.EVENT_CARD)))
    ))), atk = 3000)

    @Test
    fun `a target banished and summoned back before the effect resolves is not destroyed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val x = onField(escaper(GameEventType.TARGETED), b, 0)
        onField(recaller(), b, 1)
        val kill = testSpell("破壊", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        ui.cards = { q -> if (q.prompt.contains("破壊するカード")) q.candidates.filter { it === x } else null }
        assertTrue(engine.activateCard(kill, a))
        assertTrue("x left and came back (timesMoved=${x.timesMoved}): ${state.log.takeLast(6)}", x.timesMoved >= 2)
        assertTrue("the summoned-back x stays: ${state.log.takeLast(6)}", b.monsterZones.any { it === x })
        assertTrue(state.log.last().contains("対象のカードが移動したため"))
    }

    @Test
    fun `a target that left and stayed away is skipped as before`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val x = onField(escaper(GameEventType.TARGETED), b, 0)
        val kill = testSpell("破壊", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(kill, a))
        assertTrue(b.banished.any { it === x })
        assertTrue(state.log.last().contains("対象のカードが移動したため"))
    }

    @Test
    fun `a target that did not move is destroyed as before`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val x = onField(testCard("的", CardKind.MONSTER), b, 0)
        val kill = testSpell("破壊", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(kill, a))
        assertTrue(b.graveyard.any { it === x })
    }

    @Test
    fun `an attack target banished and summoned back stops the attack`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, turn = 3, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        val x = onField(escaper(GameEventType.ATTACK_TARGETED), b, 0)
        onField(recaller(), b, 1)
        val attacker = onField(testCard("攻撃する札", CardKind.MONSTER, atk = 1200), a, 0)
        ui.skipping += 1
        engine.declareAttack(attacker, x)
        assertTrue("x left and came back (timesMoved=${x.timesMoved})", x.timesMoved >= 2)
        assertEquals("「攻撃は中断された。」: ${state.log.takeLast(6)}", "攻撃は中断された。", state.log.last())
        assertTrue(b.monsterZones.any { it === x })
        assertEquals(8000, b.life)
    }

    @Test
    fun `an attack on a target that stays goes on as before`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, turn = 3, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        val x = onField(testCard("的", CardKind.MONSTER, atk = 500), b, 0)
        val attacker = onField(testCard("攻撃する札", CardKind.MONSTER, atk = 1200), a, 0)
        ui.skipping += 1
        engine.declareAttack(attacker, x)
        assertEquals(7300, b.life)
        assertTrue(b.graveyard.any { it === x })
    }
}
