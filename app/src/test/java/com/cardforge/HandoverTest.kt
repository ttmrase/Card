package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2人対戦の端末の受け渡し（duel-ux-08、duel-fx-08）。手番が替わったときと、手番の途中で相手に問い合わせが
 * 出たときに、見ているべき人を待ち、その人が端末を持つまで問い合わせを出さないこと。AI 戦では働かないこと。
 */
class HandoverTest {

    private fun hotseat(enabled: Boolean = true): DuelController =
        testController(versusAi = false).also { it.handoverEnabled = enabled }

    private fun trap(name: String, vararg actions: Action) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = CardKind.TRAP, effect = EffectText(clauses = listOf(EffectClause(actions = actions.toList()))))
    )

    /** 問い合わせが出る（そのまま止まる）か、操作が終わるまで進める。 */
    private suspend fun run(c: DuelController) {
        yield()
        var guard = 0
        while (c.busy && c.pendingPrompt == null && guard++ < 100_000) yield()
    }

    /** 受け渡しを確かめてから（待っていれば）、先へ進める。 */
    private suspend fun handOverTo(c: DuelController, player: Int) {
        assertEquals("待っている相手", player, c.waitingFor)
        assertNull("渡す前は問い合わせを見せない", c.shownPrompt)
        assertTrue(c.confirmHandover())
        assertEquals(player, c.holder)
        assertNull(c.waitingFor)
    }

    @Test
    fun `a new duel first waits for the first player, and nothing can be done before`() = runBlocking {
        val c = hotseat()
        c.attach(this)

        assertNull("誰が持っているかは、まだ分からない", c.holder)
        assertEquals(0, c.waitingFor)
        assertFalse("渡す前は操作を受け付けない", c.act { endTurnImmediately() })
        handOverTo(c, 0)
        assertTrue(c.act { endTurnImmediately() })
    }

    @Test
    fun `against the cpu or with the setting off nothing is ever withheld`() = runBlocking {
        val cpu = testController(versusAi = true).also { it.handoverEnabled = true }
        cpu.attach(this)
        assertFalse(cpu.handoverActive)
        assertNull(cpu.waitingFor)
        assertTrue(cpu.act { endTurnImmediately() })
        settleModestly(cpu)
        assertNull("AI の番になっても待たない", cpu.waitingFor)

        val off = hotseat(enabled = false)
        off.attach(this)
        assertNull(off.waitingFor)
        assertTrue(off.act { endTurnImmediately() })
        settleModestly(off)
        assertEquals(1, off.state.turnPlayerIndex)
        assertNull("設定を切っていれば、手番が替わっても待たない", off.waitingFor)
        assertSame(off.pendingPrompt, off.shownPrompt)
    }

    @Test
    fun `at the turn change the next player is awaited once the action is over`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        // 相手に見えない手札があると、相手のターンのフェイズの窓ごとにその人へ端末を渡す（レビュー b6 の F8-5：
        // HandoverWindowTest）。ここではターンの替わり目だけを見るので、始めの手札を持たせない（ドローしたカードは持つ）。
        c.state.players.forEach { it.hand.clear() }
        handOverTo(c, 0)

        assertTrue(c.act { endTurnImmediately() })
        // 処理の途中（問い合わせの無い間）は、いまの持ち主のまま。
        assertTrue(c.busy)
        assertNull(c.waitingFor)
        settleModestly(c)
        assertEquals(1, c.state.turnPlayerIndex)
        handOverTo(c, 1)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        handOverTo(c, 0)
    }

    @Test
    fun `a question for the next player during the turn change waits for them, a question for the holder does not`() =
        runBlocking {
            val c = hotseat()
            c.attach(this)
            val a = c.state.players[0]
            val b = c.state.players[1]
            // 相手に見えないカードがあると、相手のターンのフェイズの窓ごとにその人へ端末を渡す（レビュー b6 の F8-5：
            // HandoverWindowTest）。ここでは2つの問い合わせの宛先だけを見るので、見えないカードを持たせない：始めの手札は
            // 捨て、A の見張りは見せておく。
            a.hand.clear()
            b.hand.clear()
            // A の手札：相手（B）のドローフェイズに発動できる。A への問い合わせは、A が持っている間に出る。
            a.hand += CardInstance(
                newId(),
                CardDef(
                    id = newId(), name = "見張り", kind = CardKind.MONSTER,
                    effect = EffectText(
                        locations = listOf(ActivationLocation.HAND),
                        conditions = listOf(PhaseCondition(listOf(Phase.DRAW), PlayerRef.OPPONENT)),
                        clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 300)), quick = true))
                    )
                )
            ).also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
            // B の場：自分がドローしたとき「1枚引くか」を聞く【任意】の効果。B への問い合わせ。
            b.monsterZones[0] = CardInstance(
                newId(),
                CardDef(
                    id = newId(), name = "占い師", kind = CardKind.MONSTER,
                    effect = EffectText(
                        clauses = listOf(
                            EffectClause(
                                conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
                                actions = listOf(RecoverAction(PlayerRef.SELF, 100))
                            )
                        )
                    )
                )
            )
            handOverTo(c, 0)

            assertTrue(c.act { endTurnImmediately() })
            run(c)
            // B のドローフェイズの始め（ドローの前）に、A へ「発動できるカードがあります」。A が持っているので待たない。
            val forA = c.pendingPrompt
            assertTrue(forA is DuelPrompt.CardSelection && forA.playerIndex == 0)
            assertEquals(1, c.state.turnPlayerIndex)
            assertNull(c.waitingFor)
            assertSame(forA, c.shownPrompt)
            c.resolveSelection(emptyList(), forA)
            run(c)

            // B がドローして、B の【任意】の効果を聞く。B はまだ端末を持っていない。
            val forB = c.pendingPrompt
            assertTrue(forB is DuelPrompt.Confirm && forB.playerIndex == 1)
            assertEquals(1, c.waitingFor)
            assertNull(c.shownPrompt)
            c.resolveConfirm(true, forB)
            assertSame("渡す前の答えは受け付けない", forB, c.pendingPrompt)
            handOverTo(c, 1)
            assertSame(forB, c.shownPrompt)
            c.resolveConfirm(false, forB)
            settleModestly(c)

            // 操作が終わったとき、手番の B がもう持っているので、待たない。
            assertEquals(1, c.state.turnPlayerIndex)
            assertNull(c.waitingFor)
            assertEquals(1, c.holder)
        }

    @Test
    fun `a response question is withheld until the other player holds the phone, then it comes back`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        val a = c.state.players[0]
        setTrap(c.state.players[1], trap("待ち伏せ", DrawAction(PlayerRef.SELF, 1)), onTurn = 0)
        val recruit = testCard("新兵", CardKind.MONSTER)
        a.hand += recruit
        handOverTo(c, 0)

        assertTrue(c.act { normalSummon(recruit, a, asSet = false) })
        run(c)
        val response = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(1, response.playerIndex)
        assertFalse("A は B への問い合わせに答えられない", c.declineResponsesThisTurn(response))
        assertFalse(c.act { endTurnImmediately() })
        handOverTo(c, 1)
        c.resolveSelection(emptyList(), response)
        settleModestly(c)

        assertTrue("召喚は終わっている", a.monsters.contains(recruit))
        // 応答を断ったあと、操作が終わったら手番の A へ戻す。
        handOverTo(c, 0)
    }

    @Test
    fun `questions going back and forth in one action wait for each addressee in turn`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        val a = c.state.players[0]
        val b = c.state.players[1]
        // A：手札を1枚捨てて1枚引く魔法。捨てる札は A が選ぶ。
        val scroll = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引き換えの書", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        )
        a.hand += scroll
        // B：A に500ダメージの罠。A：ダメージを受けたら回復するか聞く【任意】の効果。
        val counter = setTrap(b, trap("反撃", DamageAction(PlayerRef.OPPONENT, 500)), onTurn = 0)
        a.monsterZones[0] = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "癒し手", kind = CardKind.MONSTER,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(GameEventType.DAMAGE_TAKEN, who = PlayerRef.SELF)),
                            actions = listOf(RecoverAction(PlayerRef.SELF, 200))
                        )
                    )
                )
            )
        )
        handOverTo(c, 0)
        val asked = mutableListOf<Int>()

        assertTrue(c.act { activateCard(scroll, a) })
        run(c)
        // 1. A がコストを選ぶ（A が持っているので、そのまま）。
        val cost = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(0, cost.playerIndex)
        assertNull(c.waitingFor)
        c.resolveSelection(cost.candidates.filter { it !== scroll }.take(1), cost)
        run(c)
        // 2. B に応答を聞く（B へ渡す）。B は罠を発動する。
        val response = c.pendingPrompt as DuelPrompt.CardSelection
        asked += c.waitingFor!!
        handOverTo(c, 1)
        c.resolveSelection(listOf(counter), response)
        run(c)
        // 3. 罠のダメージで、A の【任意】の効果を聞く（A へ渡し直す）。
        val heal = c.pendingPrompt as DuelPrompt.Confirm
        asked += c.waitingFor!!
        handOverTo(c, 0)
        c.resolveConfirm(true, heal)
        settleModestly(c)

        assertEquals(listOf(1, 0), asked)
        assertEquals("ダメージを受けて回復した", 8000 - 500 + 200, a.life)
        assertNull("最後は手番の A が持っているので、待たない", c.waitingFor)
    }

    @Test
    fun `conceding while a hand-over is awaited ends the wait`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        val a = c.state.players[0]
        setTrap(c.state.players[1], trap("待ち伏せ", DrawAction(PlayerRef.SELF, 1)), onTurn = 0)
        val recruit = testCard("新兵", CardKind.MONSTER)
        a.hand += recruit
        handOverTo(c, 0)
        assertTrue(c.act { normalSummon(recruit, a, asSet = false) })
        run(c)
        assertEquals(1, c.waitingFor)

        assertTrue(c.concede(0))
        repeat(100) { yield() }

        assertNull("決着がついたら、誰も待たない", c.waitingFor)
        assertNull(c.shownPrompt)
        assertFalse(c.busy)
        assertFalse(c.confirmHandover())
    }

    @Test
    fun `a duel that ends during the other player's question waits for nobody`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        val a = c.state.players[0]
        a.life = 500
        // B の罠は、A のライフを0にする。
        val blow = setTrap(c.state.players[1], trap("とどめ", DamageAction(PlayerRef.OPPONENT, 1000)), onTurn = 0)
        val recruit = testCard("新兵", CardKind.MONSTER)
        a.hand += recruit
        handOverTo(c, 0)
        assertTrue(c.act { normalSummon(recruit, a, asSet = false) })
        run(c)
        val response = c.pendingPrompt as DuelPrompt.CardSelection
        handOverTo(c, 1)

        c.resolveSelection(listOf(blow), response)
        settleModestly(c)

        assertTrue(c.state.finished)
        assertEquals(1, c.state.winnerIndex)
        assertEquals("B が持ったまま", 1, c.holder)
        assertNull("手番の A へ戻すのを待たない（結果は2人で見る）", c.waitingFor)
    }

    @Test
    fun `a rematch starts with nobody holding the phone again`() = runBlocking {
        val first = hotseat()
        first.attach(this)
        handOverTo(first, 0)
        first.concede(0)
        repeat(50) { yield() }

        // 「もう一度」は新しい DuelController を作る。画面は同じ設定を入れ直す。
        val again = hotseat()
        again.attach(this)
        assertNull(again.holder)
        assertEquals(again.state.turnPlayerIndex, again.waitingFor)
    }

    @Test
    fun `a notice for one player waits until that player holds the phone`() = runBlocking {
        val c = hotseat()
        c.attach(this)
        handOverTo(c, 0)
        c.toast("Aへのお知らせ", 0)
        c.toast("Bへのお知らせ", 1)
        c.toast("2人へのお知らせ")

        assertEquals(listOf("Aへのお知らせ", "2人へのお知らせ"), c.shownToasts.map { it.text })
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        handOverTo(c, 1)
        assertEquals(listOf("Bへのお知らせ", "2人へのお知らせ"), c.shownToasts.map { it.text })
        // 受け渡しを使わないときは、全部出す（これまでどおり）。
        c.handoverEnabled = false
        assertEquals(3, c.shownToasts.size)
    }
}
