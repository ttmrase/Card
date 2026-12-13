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
 * 2人で1台（端末の受け渡し）の窓（決定 D3）。エンジンは、選べたかもしれないところでは持っているカードに関わらず、
 * 本物の問い合わせか選べるものの無い窓（[Interaction.noChoiceWindow]）を知らせる。画面は「厳しい窓」
 * （[DuelController.hotseatStrictWindows]）のときだけ、選べるものが無くても端末を渡してもらう（候補の無い問い合わせ）：
 * 覆い（[DuelController.waitingFor]）が出るかは、相手の伏せたカード・手札・デッキの中身で決まらない（レビュー b6 の
 * F8-5・第9回の F9-1）。厳しい窓でなければ（既定）、覆いは本当に選べるときだけ出る（相手がいま応答できることは分かる：
 * D3 で受け入れた性質）。受け渡しの無いとき・AI 戦では、聞かずに進む。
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
    private fun afterSummon(trap: Boolean, handover: Boolean = true, emptyHand: Boolean = false, strict: Boolean = true): Pair<Int?, DuelPrompt?> = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = handover; it.hotseatStrictWindows = strict }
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
    fun `in strict mode the window opens whatever the other player holds`() {
        // B の手札が無く、伏せたカードが1枚だけでも窓は出る。手札も伏せたカードも無くても出る（決定 D3：持っているもので
        // 出し分けると、表の効果が読む自分のデッキの中身が分かった：F9-1）。
        assertEquals(1, afterSummon(trap = false, emptyHand = true).first)
        val bare = runBlocking {
            val c = testController(versusAi = false).also { it.handoverEnabled = true; it.hotseatStrictWindows = true }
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
        assertEquals("見えないカードを持たない相手にも、窓を出す", 1, bare)
    }

    @Test
    fun `without strict windows the cover comes up only for a real choice, as before batch 6`() {
        // 決定 D3：既定では、覆いは相手が本当に選べるときだけ出る（相手がいま応答できることは分かる：受け入れた性質）。
        assertEquals(1, afterSummon(trap = true, strict = false).first)
        val (waiting, prompt) = afterSummon(trap = false, strict = false)
        assertNull("同じ文の魔法（応答できない）なら渡さない", waiting)
        assertNull("選べるものの無い窓は聞かずに進む", prompt)
    }

    @Test
    fun `at each of the turn player's phases the other player with hidden cards gets the phone, until they decline for the turn`(): Unit = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true; it.hotseatStrictWindows = true }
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
    fun `the engine tells the interaction about an empty response window whatever the responder holds`(): Unit = runBlocking {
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
        // 応答の窓と、召喚の出来事2つ（召喚した・通常召喚した）への誘発の窓。B に見えないカードが無くても知らせる（決定 D3）。
        val once = listOf(1 to PromptPurpose.RESPONSE, 1 to PromptPurpose.OPTIONAL_TRIGGER, 1 to PromptPurpose.OPTIONAL_TRIGGER)
        assertEquals(once, windows)

        setTrap(b, setCard(trap = false).also { it.ownerIndex = 1 }, onTurn = 0)
        val second = testCard("二の兵", CardKind.MONSTER).also { it.ownerIndex = 0; a.hand += it }
        a.normalSummonUsed = false
        engine.normalSummon(second, a, asSet = false)
        assertEquals("伏せた魔法（応答できない）でも、同じ窓を知らせる", once + once, windows)
    }

}
