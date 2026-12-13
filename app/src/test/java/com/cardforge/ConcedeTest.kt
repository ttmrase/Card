package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 降参（duel-ux-25）。いつでもできて、動いていた操作はきれいに終わること：
 * 操作中の印が残らない、あとから問い合わせが出ない、打ち切った効果の続きが処理されない。
 */
class ConcedeTest {

    /** 置き場を何度か回して、打ち切った操作の後片付けを済ませる。そのあと何も起きないことも見る。 */
    private suspend fun drain(c: DuelController) {
        repeat(200) { yield() }
    }

    /** 降参したあとの決まりごと。 */
    private suspend fun assertCleanlyEnded(c: DuelController, conceded: Int) {
        drain(c)
        val logSize = c.state.log.size
        val signals = c.state.signals.size
        val revision = c.revision
        drain(c)
        assertTrue(c.state.finished)
        assertEquals(1 - conceded, c.state.winnerIndex)
        val outcome = c.state.outcome!!
        assertEquals(DuelEndReason.SURRENDER, outcome.reason)
        assertEquals(conceded, outcome.concededBy)
        assertEquals("${c.state.players[conceded].name}が降参した", outcome.text)
        assertFalse("操作中のまま残らない", c.busy)
        assertFalse(c.aiThinking)
        assertNull("問い合わせが残らない・あとから出ない", c.pendingPrompt)
        assertEquals("打ち切った処理の続きが動かない（ログ）", logSize, c.state.log.size)
        assertEquals("打ち切った処理の続きが動かない（合図）", signals, c.state.signals.size)
        assertEquals(revision, c.revision)
        assertTrue("決着の行がログの最後", c.state.log.last().contains("降参した"))
        assertFalse("もう一度は降参できない", c.concede(conceded))
    }

    @Test
    fun `conceding on one's own turn with nothing running ends the duel at once`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        val revision = c.revision

        assertTrue(c.concede(0))

        assertTrue(c.state.finished)
        assertTrue("画面を描き直してもらう", c.revision > revision)
        assertCleanlyEnded(c, conceded = 0)
        assertFalse("決着のあと、AI は動かない", c.startAiTurn())
    }

    @Test
    fun `conceding while a cost selection is open stops the effect before it resolves`() = runBlocking {
        val c = testController(versusAi = false)
        c.attach(this)
        val me = c.state.players[0]
        val scroll = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引き換えの書", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 2)))
                    )
                )
            )
        )
        me.hand.add(scroll)
        val deck = me.deck.size

        assertTrue(c.act { activateCard(scroll, me) })
        untilPromptOrIdle(c)
        val prompt = c.pendingPrompt
        assertTrue("コストの選択で止まっている", prompt is DuelPrompt.CardSelection)

        assertTrue(c.concede(0))
        assertNull("問い合わせはすぐ消える", c.pendingPrompt)
        // 消えた問い合わせへの答えは、どこにも届かない。
        c.resolveSelection((prompt as DuelPrompt.CardSelection).candidates.take(1), prompt)

        assertCleanlyEnded(c, conceded = 0)
        assertEquals("ドローは起きない", deck, me.deck.size)
        assertFalse(c.state.log.any { it.contains("ドローした") && it.startsWith("あなた") && c.state.log.indexOf(it) > 0 })
    }

    @Test
    fun `the other player can concede while answering a response question`() = runBlocking {
        val c = testController(versusAi = false)
        c.attach(this)
        val me = c.state.players[0]
        val foe = c.state.players[1]
        // B の伏せた罠（前のターンから）。A の召喚に応答できるので、B に問い合わせが出る。
        setTrap(foe, testSpell("待ち伏せ", DrawAction(PlayerRef.SELF, 1)).let {
            CardInstance(it.uid, it.card.copy(kind = CardKind.TRAP))
        }, onTurn = 0)
        val recruit = testCard("新兵", CardKind.MONSTER)
        me.hand.add(recruit)

        assertTrue(c.act { normalSummon(recruit, me, asSet = false) })
        untilPromptOrIdle(c)
        val prompt = c.pendingPrompt
        assertTrue("B への応答の問い合わせ", prompt is DuelPrompt.CardSelection && prompt.playerIndex == 1)
        val signals = c.state.signals.size

        assertTrue(c.concede(1))

        assertCleanlyEnded(c, conceded = 1)
        assertEquals(0, c.state.winnerIndex)
        assertFalse(
            "召喚の続き（SUMMONED）は出ない",
            c.state.signals.drop(signals).any { it.kind == BoardSignalKind.SUMMONED }
        )
    }

    @Test
    fun `conceding during the cpu's turn stops the cpu where it is`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        assertEquals(1, c.state.turnPlayerIndex)

        // AI は1手ごとに演出を待つ。その待ちで止めておき、その間に降参する。
        val gate = CompletableDeferred<Unit>()
        var waits = 0
        c.awaitPresentation = { waits++; gate.await() }
        assertTrue(c.startAiTurn())
        var guard = 0
        while (waits == 0 && guard++ < 10_000) yield()
        assertTrue("AI が考え中", c.aiThinking && c.busy)
        val turn = c.state.turn

        assertTrue(c.concede(0))

        assertCleanlyEnded(c, conceded = 0)
        assertEquals("AI の番のまま終わる", 1, c.state.turnPlayerIndex)
        assertEquals(turn, c.state.turn)
        gate.complete(Unit)
        drain(c)
        assertEquals("待ちが解けても AI は動かない", 1, waits)
        assertFalse(c.startAiTurn())
    }

    @Test
    fun `conceding while the cpu waits for the player's response ends both`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        val me = c.state.players[0]
        // こちらの伏せた罠。CPU の召喚や発動に応答できるので、CPU の番の途中でこちらに問い合わせが出る。
        setTrap(me, CardInstance(newId(), CardDef(id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))))))
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        // CPU の手札の先頭に、表で召喚するモンスターを置く。山札の並び次第では、CPU が何も表に出さずに（小さなモンスターを
        // 伏せ、魔法・罠を伏せて）ターンを終え、問い合わせが一度も出なかった（およそ 0.55%、レビュー b5 の RC-3）。
        c.state.players[1].hand.add(0, testCard("突撃兵", CardKind.MONSTER, level = 4, atk = 1800, def = 1000))
        assertTrue(c.startAiTurn())

        var guard = 0
        while (c.pendingPrompt == null && c.state.turnPlayerIndex == 1 && guard++ < 100_000) yield()
        val prompt = c.pendingPrompt
        assertTrue("CPU の番の途中で、こちらへの問い合わせ", prompt != null && prompt.playerIndex == 0 && c.aiThinking)
        val deck = me.deck.size

        assertTrue(c.concede(0))

        assertCleanlyEnded(c, conceded = 0)
        assertEquals("罠の効果も、CPU の手の続きも起きない", deck, me.deck.size)
        assertFalse(c.startAiTurn())
    }

    @Test
    fun `a new duel after a concession starts clean`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        c.concede(0)
        drain(c)

        // 「もう一度」は新しいデュエル（新しい DuelController）を作る。
        val again = testController(versusAi = true)
        again.attach(this)
        assertFalse(again.state.finished)
        assertNull(again.state.outcome)
        assertTrue(again.act { endTurnImmediately() })
        settleModestly(again)
        assertEquals(2, again.state.turn)
    }

    @Test
    fun `a duel ended by life or deck says who lost and why`() {
        val (state, engine) = TestBoard.game()
        runBlocking { engine.dealDamage(state.players[1], 9000) }
        assertEquals(DuelOutcome(0, DuelEndReason.LIFE_ZERO, 1, "Bのライフが0になった"), state.outcome)
        assertNull(state.outcome!!.concededBy)

        val (state2, engine2) = TestBoard.game()
        runBlocking { engine2.draw(state2.players[0], 1) }
        assertEquals(DuelOutcome(1, DuelEndReason.DECK_OUT, 0, "Aのデッキが尽きた"), state2.outcome)
    }
}
