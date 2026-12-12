package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「このターンは応答しない」は、相手の行動への応答と、相手のターン中のフェイズの問い合わせにだけ使える。
 * 自分のターンのフェイズの問い合わせでは選べない（選べると言いながら、次のフェイズでまた聞くことになる）。
 */
class DeclineThisTurnTest {

    /** 自分のターンのバトルフェイズとメインフェイズ2に、相手へ100ダメージを与えられる永続の魔法。 */
    private fun dayCard() = testCard(
        "昼の合図", CardKind.SPELL,
        EffectText(
            clauses = listOf(
                EffectClause(
                    conditions = listOf(PhaseCondition(listOf(Phase.BATTLE, Phase.MAIN2), PlayerRef.SELF)),
                    actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)),
                    quick = true,
                    afterActivation = AfterActivation.STAY_ON_FIELD
                )
            )
        )
    )

    @Test
    fun `one's own phase offer cannot be declined for the turn and keeps being asked`() = runBlocking {
        val c = testController()
        c.attach(this)
        val s = c.state
        val me = s.players[0]
        s.turn = 2
        s.phase = Phase.MAIN1
        s.players.forEach { it.hand.clear() }
        me.spellTrapZones[0] = dayCard()

        assertTrue(c.act { advancePhase() })
        untilPromptOrIdle(c)
        val offer = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(PromptPurpose.PHASE_ACTIVATION, offer.info.purpose)
        assertEquals("自分のターンの問い合わせ", 0, offer.playerIndex)

        assertFalse(c.canDeclineResponsesThisTurn(offer))
        assertFalse("断られ、何も答えていない", c.declineResponsesThisTurn(offer))
        assertTrue("問い合わせはそのまま", c.pendingPrompt === offer)
        assertFalse(c.skipsResponses(0))

        c.resolveSelection(emptyList(), offer)
        untilPromptOrIdle(c)
        assertFalse(c.busy)
        assertTrue(c.act { advancePhase() })
        untilPromptOrIdle(c)
        val again = c.pendingPrompt as? DuelPrompt.CardSelection
        assertEquals("次のフェイズでも聞かれる", PromptPurpose.PHASE_ACTIVATION, again?.info?.purpose)
        c.resolveSelection(emptyList(), again)
        untilPromptOrIdle(c)
    }

    @Test
    fun `a response and the opponent's phase offer can be declined for the turn`() = runBlocking {
        val c = testController()
        c.attach(this)
        val s = c.state
        s.turn = 2
        s.phase = Phase.MAIN1
        s.players.forEach { it.hand.clear() }
        // B（相手）のカード：相手（A）のターンのバトルフェイズとメインフェイズ2に発動できる。
        s.players[1].spellTrapZones[0] = testCard(
            "夜の合図", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(PhaseCondition(listOf(Phase.BATTLE, Phase.MAIN2), PlayerRef.OPPONENT)),
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)),
                        quick = true,
                        afterActivation = AfterActivation.STAY_ON_FIELD
                    )
                )
            )
        )

        assertTrue(c.act { advancePhase() })
        untilPromptOrIdle(c)
        val offer = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(PromptPurpose.PHASE_ACTIVATION, offer.info.purpose)
        assertEquals("相手のターン中の、B への問い合わせ", 1, offer.playerIndex)
        assertTrue(c.canDeclineResponsesThisTurn(offer))
        assertTrue(c.declineResponsesThisTurn(offer))
        untilPromptOrIdle(c)
        assertTrue(c.skipsResponses(1))

        assertTrue(c.act { advancePhase() })
        untilPromptOrIdle(c)
        assertEquals("このターンは、もう聞かれない", null, c.pendingPrompt)
    }
}
