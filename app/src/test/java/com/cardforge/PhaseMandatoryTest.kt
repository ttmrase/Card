package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * フェイズを【条件】に書いた【強制】の効果（「エンドフェイズに、自分は500ダメージを受ける」）は、
 * そのフェイズになると聞かずに必ず起きる。断れず、「このターンは応答しない」でも消えない。
 */
class PhaseMandatoryTest {

    private val script = Scripted()

    /** 「【強制】お互いのエンドフェイズに、自分は500ダメージを受ける」モンスター。 */
    private fun upkeepMonster(limited: Boolean = true) = testCard(
        "維持費の悪魔", CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    mode = ActivationMode.MANDATORY,
                    conditions = listOf(PhaseCondition(listOf(Phase.END), PlayerRef.BOTH)),
                    actions = listOf(DamageAction(PlayerRef.SELF, 500)),
                    limits = if (limited) listOf(UsageLimit()) else emptyList()
                )
            )
        ),
        atk = 2500
    )

    private fun fillDecks(state: GameState) =
        state.players.forEach { p -> repeat(3) { p.deck.add(testCard("山札", CardKind.MONSTER)) } }

    @Test
    fun `the skip flag does not silence a mandatory phase effect of the non-turn player`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val foe = state.players[1]
        foe.monsterZones[0] = upkeepMonster()
        fillDecks(state)
        script.skipping += 1

        engine.endTurnImmediately()

        assertEquals("ログ: ${state.log.takeLast(6)}", 7500, foe.life)
    }

    @Test
    fun `a mandatory phase effect is not asked and cannot be declined`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val foe = state.players[1]
        val upkeep = upkeepMonster()
        foe.monsterZones[0] = upkeep
        fillDecks(state)
        // 聞かれたら、どれも選ばない。
        script.cards = { if (it.info.purpose == PromptPurpose.PHASE_ACTIVATION) emptyList() else null }

        engine.endTurnImmediately()

        assertEquals("ログ: ${state.log.takeLast(6)}", 7500, foe.life)
        assertTrue(
            "【強制】の効果は、発動するかを聞く一覧に出さない",
            script.of(PromptPurpose.PHASE_ACTIVATION).none { asked -> asked.candidates.any { it === upkeep } }
        )
    }

    @Test
    fun `a mandatory phase effect fires once per phase even without a limit and for the turn player too`() =
        runBlocking {
            val (state, engine) = scriptedGame(script)
            val me = state.players[0]
            me.monsterZones[0] = upkeepMonster(limited = false)
            fillDecks(state)

            engine.endTurnImmediately()

            assertEquals("ログ: ${state.log.takeLast(6)}", 7500, me.life)
        }

    @Test
    fun `a mandatory phase effect cannot be activated by hand`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.END)
        val me = state.players[0]
        val upkeep = upkeepMonster(limited = false)
        me.monsterZones[0] = upkeep

        assertTrue(engine.activatableClauses(upkeep, me).isEmpty())
        assertTrue(engine.activatableCards(me).none { it === upkeep })
        val refusal = engine.activationRefusal(upkeep, me)
        assertNotNull(refusal)
        assertEquals(RefusalKind.NOT_NEEDED, refusal!!.kind)
        assertEquals(false, engine.activateCard(upkeep, me))
        assertEquals(8000, me.life)
    }

    @Test
    fun `a face-down monster's mandatory phase effect does not fire`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val upkeep = upkeepMonster()
        upkeep.faceDown = true
        upkeep.position = Position.DEFENSE
        me.monsterZones[0] = upkeep
        fillDecks(state)

        engine.endTurnImmediately()

        assertEquals(8000, me.life)
    }

    @Test
    fun `through the controller the skip flag does not silence the other player's mandatory end phase effect`() =
        runBlocking {
            val c = testController()
            c.attach(this)
            val s = c.state
            val foe = s.players[1]
            s.turn = 2
            s.phase = Phase.MAIN1
            foe.monsterZones[0] = upkeepMonster()
            // 配られた手札の誘発効果でライフが動かないよう、手札は空にしておく。
            s.players.forEach { it.hand.clear() }
            c.setSkipResponses(1, true)
            val before = foe.life

            assertTrue(c.act { endTurnImmediately() })
            var guard = 0
            while (guard++ < 20) {
                untilPromptOrIdle(c)
                val p = c.pendingPrompt ?: break
                when (p) {
                    is DuelPrompt.CardSelection -> c.resolveSelection(p.candidates.take(p.min), p)
                    is DuelPrompt.Confirm -> c.resolveConfirm(false, p)
                    is DuelPrompt.Options -> c.resolveOption(0, p)
                }
            }

            assertNull(c.pendingPrompt)
            assertEquals("ログ: ${s.log.takeLast(5)}", before - 500, foe.life)
        }
}
