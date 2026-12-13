package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 応答は誘発ではないので、応答できるカードの一覧も応答の発動も、そのとき処理している誘発の出来事を見ない（レビュー b5 の F5-9）。
 * 見ていたので、ふだんは発動できない「その出来事のカードを破壊する」罠が、相手の誘発への応答のときだけ発動でき、その誘発の
 * 出来事のカードを破壊していた。誘発した効果自身は、これまでどおり出来事のカードを指せる。
 */
class ResponseEventTest {
    @Test
    fun `a trap naming the event card is not usable as a response to someone else's trigger`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val t = setTrap(b, testCard("その札を壊す", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DestroyAction(CardScope(triggerCard = TriggerCardRef.EVENT_CARD)))
        )))).also { it.ownerIndex = 1 })
        assertFalse("not activatable at rest (no event)", engine.isActivatable(t, b))
        val s = testCard("召喚で焼く", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, selfOnly = true)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))
        )))).also { it.ownerIndex = 0; a.hand += it }
        ui.cards = { q -> if (q.info.purpose == PromptPurpose.RESPONSE && q.playerIndex == 1) q.candidates.filter { it === t } else null }
        engine.normalSummon(s, a, false)
        val offered = ui.asked.filter { it.info.purpose == PromptPurpose.RESPONSE && it.playerIndex == 1 }.flatMap { it.candidates }
        assertTrue("not offered: ${offered.map { it.card.name }}", offered.none { it === t })
        assertTrue("the summoned monster stays: ${state.log.takeLast(5)}", a.monsterZones.any { it === s })
        assertEquals(7900, b.life)
    }

    @Test
    fun `a triggered effect still names its own event card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // B：相手がモンスターを召喚した場合、そのモンスターを破壊する（【強制】）。
        b.monsterZones[0] = testCard("見張りの罰", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.OPPONENT)),
            actions = listOf(DestroyAction(CardScope(triggerCard = TriggerCardRef.EVENT_CARD)))
        )))).also { it.ownerIndex = 1; it.summonedOnTurn = 1 }
        val s = testCard("召喚される札", CardKind.MONSTER).also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 0
        engine.normalSummon(s, a, false)
        assertTrue(a.graveyard.any { it === s })
    }
}
