package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2人で1台（端末の受け渡し）のとき、応答の窓で端末を渡す覆いが出るかは、相手に見えないカードの中身で決まらない
 * （レビュー b6 の F8-5、決定14）。それまでは、エンジンが応答できるカードのある人にだけ聞いていたので、覆い
 * （[DuelController.waitingFor]）が出たことで、相手の伏せたカードが応答できる罠だと分かった。いまは、相手に見えない
 * カード（手札・伏せたカード）を持つ人には、応答できなくても窓を知らせ（[Interaction.noChoiceWindow]）、画面は同じく
 * 端末を渡してもらう（候補の無い問い合わせ）。受け渡しの無いとき・AI 戦では、これまでどおり聞かずに進む。
 */
class HandoverWindowTest {
    private fun setCard(trap: Boolean) = CardInstance(newId(), CardDef(id = newId(), name = "伏せ札",
        kind = if (trap) CardKind.TRAP else CardKind.SPELL,
        effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))

    private suspend fun untilPrompt(c: DuelController) {
        yield()
        var guard = 0
        while (c.busy && c.pendingPrompt == null && guard++ < 100_000) yield()
    }

    /** B が前のターンから [trap]（罠か、同じ文の魔法）を1枚伏せ、A が通常召喚した直後に、A が見るもの。 */
    private fun afterSummon(trap: Boolean, handover: Boolean = true, emptyHand: Boolean = false): Pair<Int?, DuelPrompt?> = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = handover }
        c.attach(this)
        val a = c.state.players[0]
        val b = c.state.players[1]
        if (emptyHand) b.hand.clear()
        setTrap(b, setCard(trap).also { it.ownerIndex = 1 }, onTurn = 0)
        val recruit = testCard("新兵", CardKind.MONSTER).also { it.ownerIndex = 0 }
        a.hand += recruit
        if (handover) c.confirmHandover()
        c.act { normalSummon(recruit, a, asSet = false) }
        untilPrompt(c)
        val seen = c.waitingFor to c.pendingPrompt
        if (c.waitingFor != null) c.confirmHandover()
        settleModestly(c)
        c.detach(this)
        c.close()
        coroutineContext[Job]?.children?.forEach { it.cancel() }
        seen
    }

    @Test
    fun `the hand-over after a summon does not tell whether the set card can respond`() {
        val withTrap = afterSummon(trap = true)
        val withSpell = afterSummon(trap = false)
        assertEquals("罠なら応答できるので、B に渡す", 1, withTrap.first)
        assertEquals("同じ文の魔法でも、A から見ると同じ", withTrap.first, withSpell.first)
        val empty = withSpell.second as DuelPrompt.CardSelection
        assertEquals(1, empty.playerIndex)
        assertEquals(PromptPurpose.RESPONSE, empty.info.purpose)
        assertTrue("選べるカードは無い（「発動しない」で進む）", empty.candidates.isEmpty())
    }

    @Test
    fun `without hidden cards the window depends only on what both players see`() {
        // B の手札が無くても、伏せたカードが1枚あれば、A から見て応答できたかもしれない：窓は出る。
        // 手札も伏せたカードも無ければ、応答できるかは見えているカードだけで決まる（聞かない）。
        assertEquals(1, afterSummon(trap = false, emptyHand = true).first)
        val bare = runBlocking {
            val c = testController(versusAi = false).also { it.handoverEnabled = true }
            c.attach(this)
            val a = c.state.players[0]
            c.state.players[1].hand.clear()
            val recruit = testCard("新兵", CardKind.MONSTER).also { it.ownerIndex = 0 }
            a.hand += recruit
            c.confirmHandover()
            c.act { normalSummon(recruit, a, asSet = false) }
            untilPrompt(c)
            val w = c.waitingFor
            settleModestly(c)
            c.detach(this)
            c.close()
            coroutineContext[Job]?.children?.forEach { it.cancel() }
            w
        }
        assertNull("見えないカードを持たない相手には、窓を出さない", bare)
    }

    @Test
    fun `at each of the turn player's phases the other player with hidden cards gets the phone, until they decline for the turn`(): Unit = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true }
        c.attach(this)
        c.confirmHandover()
        assertEquals(0, c.holder)
        // A がフェイズを進める。B の手札は A に見えないので、B にフェイズの窓が来る（発動できるカードは無い）。
        c.act { advancePhase() }
        untilPrompt(c)
        assertEquals(1, c.waitingFor)
        assertTrue(c.confirmHandover())
        val window = c.shownPrompt as DuelPrompt.CardSelection
        assertEquals(PromptPurpose.PHASE_ACTIVATION, window.info.purpose)
        assertTrue(window.candidates.isEmpty())
        // 「このターンは応答しない」で、このターンの残りの窓は来ない（受け渡しも無い）。
        assertTrue(c.declineResponsesThisTurn(window))
        settleModestly(c)
        assertTrue(c.confirmHandover())
        assertEquals(0, c.holder)
        c.act { advancePhase() }
        untilPrompt(c)
        settleModestly(c)
        assertNull("B は断ったので、A のフェイズを進めても渡さない", c.waitingFor)
        c.detach(this)
        c.close()
        coroutineContext[Job]?.children?.forEach { it.cancel() }
    }

    @Test
    fun `without the hand-over an empty window asks nothing, as before`() {
        val (waiting, prompt) = afterSummon(trap = false, handover = false)
        assertNull(waiting)
        assertNull("受け渡しが無ければ、選べるカードの無い窓は聞かずに進む", prompt)
    }

    @Test
    fun `the engine tells the interaction about an empty response window only when the responder holds hidden cards`(): Unit = runBlocking {
        val windows = ArrayList<Pair<Int, PromptPurpose>>()
        val listener = object : Interaction by Scripted() {
            override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) {
                windows += playerIndex to info.purpose
            }
        }
        val (state, _) = scriptedGame(listener)
        val engine = GameEngine(state, listener)
        val a = state.players[0]
        val b = state.players[1]
        b.hand.clear()
        val recruit = testCard("新兵", CardKind.MONSTER).also { it.ownerIndex = 0; a.hand += it }
        engine.normalSummon(recruit, a, asSet = false)
        assertEquals("B に見えないカードが無い", emptyList<Pair<Int, PromptPurpose>>(), windows)

        setTrap(b, setCard(trap = false).also { it.ownerIndex = 1 }, onTurn = 0)
        val second = testCard("二の兵", CardKind.MONSTER).also { it.ownerIndex = 0; a.hand += it }
        a.normalSummonUsed = false
        engine.normalSummon(second, a, asSet = false)
        assertEquals("伏せた魔法（応答できない）でも、窓は知らせる", listOf(1 to PromptPurpose.RESPONSE), windows)
    }

}
