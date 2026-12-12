package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 発動したカードは、手札で発動したものでも相手に見せている（ログにも名前が出る）。
 * 応答や誘発の問い合わせに付ける「何に対してか」（PromptTrigger.card）にも入れる。
 */
class ActivationIsPublicTest {

    private val script = Scripted()

    /** 手札で①を発動できるモンスター（1枚ドロー）。 */
    private fun handHerald() = testCard(
        "手札の伝令", CardKind.MONSTER,
        EffectText(
            locations = listOf(ActivationLocation.HAND),
            clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        )
    )

    private fun fillDecks(state: GameState) =
        state.players.forEach { p -> repeat(3) { p.deck.add(testCard("${p.name}の山$it", CardKind.SPELL)) } }

    @Test
    fun `a monster effect activated from the hand is named in the response trigger`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        fillDecks(state)
        val herald = handHerald()
        a.hand.add(herald)
        setTrap(b, testCard("待ち伏せ", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))

        assertTrue(engine.activateCard(herald, a))

        val response = script.of(PromptPurpose.RESPONSE).firstOrNull()
        assertNotNull("B は応答を聞かれる", response)
        assertTrue(state.log.any { it.contains("手札の伝令") })
        assertSame(herald, response!!.info.subject)
        assertSame("ログや文面と同じく、発動したカードを伝える", herald, response.info.trigger?.card)
    }

    @Test
    fun `an optional trigger on an activation from the hand names the activated card`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        fillDecks(state)
        val herald = handHerald()
        a.hand.add(herald)
        // B のモンスター：相手がカードの効果を発動した場合、1枚ドローできる。
        b.monsterZones[0] = testCard(
            "聞き耳", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.OPPONENT)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        ).also { it.summonedOnTurn = 1 }

        assertTrue(engine.activateCard(herald, a))

        val asked = script.of(PromptPurpose.OPTIONAL_TRIGGER).single()
        assertSame(herald, asked.info.trigger?.card)
    }
}
