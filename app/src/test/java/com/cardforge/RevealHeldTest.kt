package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * コストとして見せたことの出来事（REVEALED）も、ほかのコストの出来事と同じく、払い終えてから起こす（レビュー b5 の F5-8）。
 * その場で起こしていたので、「見せた場合」の誘発が払っている途中でライフや場を変え、一覧に出ていた発動が、誘発のあとで
 * 次のコストを払えずに断られていた（生成したカードの対戦 60285002 では、相手の誘発に唯一のモンスターを破壊され、発動もできなかった）。
 */
class RevealHeldTest {
    /** 【場所】手札：このカードが見せられた場合、自分は1000ダメージを受ける（【強制】）。 */
    private fun painfulToShow() = testCard("見せると痛む", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        locations = listOf(ActivationLocation.HAND),
        conditions = listOf(EventCondition(GameEventType.REVEALED, selfOnly = true)),
        actions = listOf(DamageAction(PlayerRef.SELF, 1000))
    ))))

    @Test
    fun `a reveal trigger waits until the payment ends, so the listed activation goes through`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.life = 1500
        a.hand += painfulToShow().also { it.ownerIndex = 0 }
        val s = testSpell("見せて払う", DamageAction(PlayerRef.OPPONENT, 100),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)), PayLifeCost(1000))
        ).also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.isActivatable(s, a))
        assertTrue("listed, so activated: ${state.log.takeLast(6)}", engine.activateCard(s, a))
        // 払ってから（1500 → 500）、見せた場合の誘発（500 → 0：決着）。
        val paid = state.log.indexOfFirst { it.startsWith("Aはライフを1000払った") }
        val trigger = state.log.indexOfFirst { it.startsWith("Aは「見せると痛む」の①を発動") }
        assertTrue("the trigger comes after the payment: ${state.log}", paid in 0 until trigger)
    }

    @Test
    fun `a reveal trigger still resolves after the payment`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.hand += painfulToShow().also { it.ownerIndex = 0 }
        val s = testSpell("見せて払う", DamageAction(PlayerRef.OPPONENT, 100),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)), PayLifeCost(1000))
        ).also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(s, a))
        assertEquals("1000 paid, 1000 by the trigger", 6000, a.life)
        assertEquals(7900, state.players[1].life)
    }

    @Test
    fun `an effect's reveal still triggers at once`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.hand += painfulToShow().also { it.ownerIndex = 0 }
        val s = testSpell("見せて焼く", RevealAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)), DamageAction(PlayerRef.OPPONENT, 100))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(s, a))
        val trigger = state.log.indexOfFirst { it.startsWith("Aは「見せると痛む」の①を発動") }
        val damage = state.log.indexOfFirst { it.startsWith("Bは100ダメージ") }
        assertTrue("the trigger resolves between the steps, as before: ${state.log}", trigger in 0 until damage)
    }
}
