package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「ターンを終了する」効果で、行動の途中にターンが移ったとき。
 * 終わったターンの攻撃は続かず、CPU は相手（プレイヤー）のターンを打たない。
 */
class TurnEndedMidwayTest {

    private val script = Scripted()

    private fun endTurnSpell() = testSpell("早じまい", AdvancePhaseAction(PhaseAdvance.END_TURN))

    /** 相手の攻撃宣言に応じて、ターンを終了する罠。 */
    private fun curfewTrap() = testCard(
        "終幕の鐘", CardKind.TRAP,
        EffectText(
            clauses = listOf(
                EffectClause(
                    conditions = listOf(EventCondition(event = GameEventType.ATTACK_DECLARED, who = PlayerRef.OPPONENT)),
                    actions = listOf(AdvancePhaseAction(PhaseAdvance.END_TURN))
                )
            )
        )
    )

    private fun attacker() = testCard("突撃兵", CardKind.MONSTER, atk = 1800, def = 1000).also { it.summonedOnTurn = 0 }

    private fun fillDecks(state: GameState) = state.players.forEach { p ->
        repeat(5) { p.deck.add(testCard("${p.name}の山札$it", CardKind.SPELL)) }
    }

    // -----------------------------------------------------------------------
    // エンジン：攻撃
    // -----------------------------------------------------------------------

    @Test
    fun `an attack whose turn was ended by a trigger deals no damage in the next turn`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        fillDecks(state)
        val knight = attacker()
        a.monsterZones[0] = knight
        setTrap(b, curfewTrap())

        engine.declareAttack(knight, null)

        assertEquals("B の罠でターンが終わった", 3, state.turn)
        assertEquals(1, state.turnPlayerIndex)
        assertEquals("終わったターンの攻撃は、B のターンにダメージを与えない。ログ: ${state.log}", 8000, b.life)
        assertTrue(state.log.contains("攻撃は中断された。"))
        assertTrue("新しいターンは、攻撃の処理が終わってから始まる", state.log.indexOf("攻撃は中断された。") <
            state.log.indexOfFirst { it.startsWith("── ターン3") })
    }

    @Test
    fun `a response that ends the turn stops the attack too`() = runBlocking {
        val (state, engine) = scriptedGame(script, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        fillDecks(state)
        val knight = attacker()
        a.monsterZones[0] = knight
        // 応答で発動する罠：ターンを終了する。
        val trap = setTrap(b, testCard("時の砂", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(AdvancePhaseAction(PhaseAdvance.END_TURN)))))))
        script.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }

        engine.declareAttack(knight, null)

        assertEquals(3, state.turn)
        assertEquals(8000, b.life)
    }

    // -----------------------------------------------------------------------
    // CPU
    // -----------------------------------------------------------------------

    @Test
    fun `the cpu stops playing when its own effect ends its turn`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")))
        state.turnPlayerIndex = 1
        state.turn = 2
        state.phase = Phase.MAIN1
        val engine = GameEngine(state, AiInteraction(state, 1))
        fillDecks(state)
        state.players[1].hand.add(endTurnSpell())

        AiController(engine, 1).playTurn()

        assertEquals("ログ: ${state.log.takeLast(8)}", 3, state.turn)
        assertEquals("プレイヤーのターンのまま", 0, state.turnPlayerIndex)
        assertEquals(Phase.MAIN1, state.phase)
    }

    @Test
    fun `the cpu stops attacking when the player's trap ends its turn`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")))
        state.turnPlayerIndex = 1
        state.turn = 2
        state.phase = Phase.MAIN1
        val engine = GameEngine(state, AiInteraction(state, 1))
        fillDecks(state)
        state.players[1].monsterZones[0] = attacker()
        setTrap(state.players[0], curfewTrap())

        AiController(engine, 1).playTurn()

        assertEquals("ログ: ${state.log.takeLast(8)}", 3, state.turn)
        assertEquals(0, state.turnPlayerIndex)
        assertEquals("ダメージは入らない", 8000, state.players[0].life)
    }

    @Test
    fun `through the controller the player's turn is not ended by the cpu`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        assertEquals(2, c.state.turn)
        assertEquals(1, c.state.turnPlayerIndex)
        val cpu = c.state.players[1]
        cpu.hand.clear()
        cpu.hand.add(endTurnSpell())

        assertTrue(c.startAiTurn())
        settleModestly(c)

        assertFalse(c.busy)
        assertEquals("ログ: ${c.state.log.takeLast(10)}", 3, c.state.turn)
        assertEquals(0, c.state.turnPlayerIndex)
        assertEquals(Phase.MAIN1, c.state.phase)
    }

    @Test
    fun `through the controller the player's trap does not cost the player the next turn`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        val me = c.state.players[0]
        val cpu = c.state.players[1]
        setTrap(me, curfewTrap())
        me.hand.clear()
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        cpu.hand.clear()
        cpu.monsterZones[0] = attacker()
        val life = me.life

        assertTrue(c.startAiTurn())
        settleModestly(c, answerYes = true)

        assertEquals("ログ: ${c.state.log.takeLast(10)}", 3, c.state.turn)
        assertEquals(0, c.state.turnPlayerIndex)
        assertEquals(life, me.life)
    }
}
