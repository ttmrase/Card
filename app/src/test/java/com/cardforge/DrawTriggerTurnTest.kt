package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ターンの始めのドローで起きた誘発は、そのターンのうちに全部処理する（レビュー b3 第2回 R2-02）。
 * a143743 では、ドローの誘発の1つがターンを終えると、その場で次のターンが始まり、同じドローの残りの誘発が
 * 次のプレイヤーのターンに起きていた（「ドローしたらターンを終了する」2枚で、相手のターンまで飛んだ）。
 */
class DrawTriggerTurnTest {

    private val script = Scripted()

    private fun onOwnDraw(name: String, mode: ActivationMode, vararg actions: Action) = testCard(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    mode = mode,
                    conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
                    actions = actions.toList()
                )
            )
        )
    )

    private fun fillDecks(state: GameState, n: Int = 8) =
        state.players.forEach { p -> repeat(n) { p.deck.add(testCard("山札${p.index}", CardKind.MONSTER)) } }

    private fun where(state: GameState) =
        "turn=${state.turn} turnPlayer=${state.turnPlayerIndex} phase=${state.phase}\n" + state.log.joinToString("\n")

    @Test
    fun `two draw triggers that end the turn do not also end the next player's turn`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val b = state.players[1]
        // B: two copies of "when you draw, end the turn" (mandatory).
        b.monsterZones[0] = onOwnDraw("寝坊の兵", ActivationMode.MANDATORY, AdvancePhaseAction(PhaseAdvance.END_TURN))
        b.monsterZones[1] = onOwnDraw("寝坊の兵", ActivationMode.MANDATORY, AdvancePhaseAction(PhaseAdvance.END_TURN))
        fillDecks(state)

        engine.endTurnImmediately() // A ends turn 2 -> B's turn 3: B draws, its turn ends -> A's turn 4

        // B's draw ended B's turn 3 (once). A's turn 4 must now be running, in its Main Phase 1.
        assertEquals(where(state), 4, state.turn)
        assertEquals(where(state), 0, state.turnPlayerIndex)
        assertEquals(where(state), Phase.MAIN1, state.phase)
    }

    @Test
    fun `an optional draw trigger left over from the last turn is not offered in the next player's turn`() = runBlocking {
        lateinit var game: GameState
        // 「〜できる」の確認が、どのターンに出たかを覚える。
        val askedOnTurn = mutableListOf<Int>()
        val ui = object : Interaction by script {
            override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
                if (info.purpose == PromptPurpose.OPTIONAL_TRIGGER) askedOnTurn += game.turn
                return script.confirm(playerIndex, prompt, info)
            }
        }
        val (state, engine) = scriptedGame(ui)
        game = state
        val b = state.players[1]
        b.monsterZones[0] = onOwnDraw("寝坊の兵", ActivationMode.MANDATORY, AdvancePhaseAction(PhaseAdvance.END_TURN))
        // B: "when you draw, you may deal 500 damage to the opponent".
        b.monsterZones[1] = onOwnDraw("朝の一撃", ActivationMode.OPTIONAL, DamageAction(PlayerRef.OPPONENT, 500))
        fillDecks(state)

        engine.endTurnImmediately()

        // B's draw is in B's turn 3: B is asked there (never in A's turn 4) and its damage resolves in turn 3.
        assertEquals("asked on turns $askedOnTurn\n" + where(state), listOf(3), askedOnTurn)
        assertEquals(where(state), 7500, state.players[0].life)
        val damage = state.log.indexOfFirst { it.startsWith("Aは500ダメージを受けた") }
        val turn4 = state.log.indexOfFirst { it.contains("ターン4") }
        assertTrue("the damage came after A's turn 4 started\n" + where(state), damage in 0 until turn4)
        assertEquals(where(state), 4, state.turn)
        assertEquals(where(state), Phase.MAIN1, state.phase)
    }
}
