package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.CardInstance
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面からエンジンを動かす入口（[DuelController.act]）の決まりごと。
 *
 * 「ターン終了」を同じ瞬間に2回押すと相手のターンまで終わる、エンジンの例外でアプリが落ちる、
 * という2つの事故を防ぐためのもの。
 */
class DuelControllerTest {

    private fun controller(versusAi: Boolean = false): DuelController {
        val library = DefaultData.seed()
        val deck = library.decks.first()
        return DuelController(
            library,
            DuelConfig(deck.id, deck.id, "あなた", if (versusAi) "CPU" else "相手", versusAi, firstPlayer = 0)
        ).also { it.aiPauseScale = 10_000f }
    }

    private fun monster(name: String, level: Int = 4) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = 1500, def = 1000)
    )

    /** 出ている問い合わせに、いちばん控えめな答えを返しながら、操作が終わるのを待つ。 */
    private suspend fun settle(c: DuelController) {
        // 頼んだばかりの処理が動き出すのを待つ。
        yield()
        var guard = 0
        while (c.busy && guard++ < 100_000) {
            when (val prompt = c.pendingPrompt) {
                is DuelPrompt.CardSelection ->
                    c.resolveSelection(if (prompt.min == 0) emptyList() else prompt.candidates.take(prompt.min))

                is DuelPrompt.Confirm -> c.resolveConfirm(false)
                is DuelPrompt.Options -> c.resolveOption(0)
                null -> Unit
            }
            yield()
        }
        assertFalse("操作が終わらない", c.busy)
    }

    // --- 同じ瞬間の2回押し --------------------------------------------------

    @Test
    fun `two end-turn requests in the same moment end the turn only once`() = runBlocking {
        val c = controller()
        c.attach(this)
        assertEquals(1, c.state.turn)

        // 2回とも、最初の処理が動き出す前に届く（同じコマで2回押した状況）。
        val first = c.act { endTurnImmediately() }
        val second = c.act { endTurnImmediately() }

        assertTrue(first)
        assertFalse("2回目は受け付けない", second)
        assertTrue("押した時点で操作中になる", c.busy)
        settle(c)

        assertEquals("ターンは1つだけ進む", 2, c.state.turn)
        assertEquals(1, c.state.turnPlayerIndex)
    }

    @Test
    fun `a request from a screen that has not redrawn since the last action is refused`() {
        val c = controller()
        // 置き場がすぐに動かす場合。1回目は、2回目が届く前に最後まで終わる。
        val scope = CoroutineScope(Dispatchers.Unconfined)
        c.attach(scope)
        c.markShown(c.revision)

        assertTrue(c.act { endTurnImmediately() })
        assertFalse("1回目はもう終わっている", c.busy)
        assertEquals(2, c.state.turn)

        // 画面はまだ前の盤面のまま。そのボタンが押されても動かさない。
        assertFalse(c.act { endTurnImmediately() })
        assertEquals("相手のターンを飛ばさない", 2, c.state.turn)

        // 描き直したあとは、また受け付ける。
        c.markShown(c.revision)
        assertTrue(c.act { endTurnImmediately() })
        assertEquals(3, c.state.turn)
        scope.cancel()
    }

    @Test
    fun `nothing is accepted while no screen is attached`() {
        val c = controller()
        assertFalse(c.act { endTurnImmediately() })
        assertFalse(c.busy)
        assertEquals(1, c.state.turn)
    }

    // --- 問い合わせの答え待ち ------------------------------------------------

    @Test
    fun `other actions are refused while a prompt waits for its answer`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        val fodder = monster("リリースされる者")
        val boss = monster("上級モンスター", level = 5)
        me.monsterZones[0] = fodder
        me.hand.add(boss)

        assertTrue(c.act { normalSummon(boss, me, asSet = false) })
        yield()
        val prompt = c.pendingPrompt
        assertTrue("リリースの選択が出ている", prompt is DuelPrompt.CardSelection)
        assertTrue(c.busy)

        // 答えを待っている間に「ターン終了」が押されても、何も起きない。
        assertFalse(c.act { endTurnImmediately() })
        yield()
        assertEquals(1, c.state.turn)

        c.resolveSelection(listOf(fodder), of = prompt)
        settle(c)
        assertTrue("召喚は最後まで進む", me.monsters.any { it === boss })
        assertEquals(1, c.state.turn)
    }

    @Test
    fun `an answer meant for an earlier prompt does not reach the next one`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        val fodder = monster("リリースされる者")
        val boss = monster("上級モンスター", level = 5)
        me.monsterZones[0] = fodder
        me.hand.add(boss)

        c.act { normalSummon(boss, me, asSet = false) }
        yield()
        val shown = c.pendingPrompt as DuelPrompt.CardSelection

        // 画面が覚えていた別の問い合わせへの答えは捨てる。
        val stale = shown.copy(message = "前の問い合わせ")
        c.resolveSelection(listOf(fodder), of = stale)
        assertNotNull("いまの問い合わせは残る", c.pendingPrompt)

        c.resolveSelection(listOf(fodder), of = shown)
        assertNull(c.pendingPrompt)
        settle(c)
    }

    // --- 例外 ----------------------------------------------------------------

    @Test
    fun `an exception inside the engine becomes a notice and a log line instead of a crash`() = runBlocking {
        val c = controller()
        c.attach(this)

        assertTrue(c.act { error("壊れた効果") })
        settle(c)

        assertFalse("操作中のまま残らない", c.busy)
        assertEquals(DuelController.ACTION_FAILED_MESSAGE, c.toasts.last().text)
        assertEquals("処理中に問題が起きました", DuelController.ACTION_FAILED_MESSAGE)
        assertTrue(
            "ログに原因が残る",
            c.state.log.last().contains("処理中に問題が起きた") && c.state.log.last().contains("壊れた効果")
        )

        // そのあとも普通に操作できる。
        assertTrue(c.act { endTurnImmediately() })
        settle(c)
        assertEquals(2, c.state.turn)
    }

    @Test
    fun `stack overflow in an effect is also contained`() = runBlocking {
        val c = controller()
        c.attach(this)
        fun dive(n: Int): Int = dive(n + 1) + 1

        assertTrue(c.act { dive(0) })
        settle(c)

        assertFalse(c.busy)
        assertEquals(DuelController.ACTION_FAILED_MESSAGE, c.toasts.last().text)
    }

    /**
     * レビュー b5 の RC-1 で決まりを変えた：画面が離れても、操作は打ち切らない（寿命はコントローラが持つ）。待っている問い合わせは
     * 残り、次に付いた画面に出る。コントローラを捨てる（[DuelController.close]）と、打ち切って片付ける（それまでの、画面が
     * 離れたときと同じ片付け：操作中の印は下り、問い合わせは残さず、お知らせにもしない）。
     */
    @Test
    fun `leaving the screen while a prompt is open keeps it, closing the controller clears the busy state`() = runBlocking {
        val c = controller()
        val screen = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        c.attach(screen)
        val me = c.state.players[0]
        me.monsterZones[0] = monster("リリースされる者")
        val boss = monster("上級モンスター", level = 5)
        me.hand.add(boss)

        c.act { normalSummon(boss, me, asSet = false) }
        yield()
        assertNotNull(c.pendingPrompt)

        screen.cancel()
        c.detach(screen)
        yield()
        assertTrue("the summon still waits for its answer", c.busy)
        assertNotNull("the prompt waits for the next screen", c.pendingPrompt)

        c.close()
        yield()
        assertFalse(c.busy)
        assertNull("答える相手のいない問い合わせは残さない", c.pendingPrompt)
        assertTrue("打ち切りはお知らせにしない", c.toasts.isEmpty())
        assertFalse("a closed controller takes no more actions", c.act { endTurnImmediately() })
    }

    // --- AI の番 --------------------------------------------------------------

    @Test
    fun `the ai turn goes through the same gate and is started once per turn`() = runBlocking {
        val c = controller(versusAi = true)
        c.attach(this)

        assertFalse("自分の番には始まらない", c.startAiTurn())
        assertTrue(c.act { endTurnImmediately() })
        settle(c)
        assertEquals(1, c.state.turnPlayerIndex)

        assertTrue(c.startAiTurn())
        assertFalse("同じターンを2度打たせない", c.startAiTurn())
        settle(c)

        assertFalse(c.aiThinking)
        assertEquals("AI は自分でターンを終える", 0, c.state.turnPlayerIndex)
        assertEquals(3, c.state.turn)
    }

    @Test
    fun `the ai waits until the player's own action has finished`() = runBlocking {
        val c = controller(versusAi = true)
        c.attach(this)
        val me = c.state.players[0]

        // 相手のドローフェイズに使える効果を手札に持っておく。
        // 「ターン終了」の処理は、相手の番になったあと、この確認で止まる。
        val watcher = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "見張り", kind = CardKind.MONSTER,
                effect = EffectText(
                    locations = listOf(ActivationLocation.HAND),
                    conditions = listOf(PhaseCondition(listOf(Phase.DRAW), PlayerRef.OPPONENT)),
                    clauses = listOf(
                        EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 300)), quick = true)
                    )
                )
            )
        )
        me.hand.add(watcher)

        assertTrue(c.act { endTurnImmediately() })
        yield()
        assertEquals("もう相手の番", 1, c.state.turnPlayerIndex)
        val prompt = c.pendingPrompt
        assertTrue("こちらへの確認で止まっている", prompt is DuelPrompt.CardSelection)
        assertEquals(Phase.DRAW, c.state.phase)

        // 画面は手番が変わったのを見て AI を呼ぶ。だが、まだ前の処理が終わっていない。
        assertTrue(c.startAiTurn())
        repeat(5) { yield() }
        assertFalse("AI はまだ動かない", c.aiThinking)
        assertEquals(Phase.DRAW, c.state.phase)
        assertEquals(2, c.state.turn)

        c.resolveSelection(emptyList(), of = prompt)
        // こちらの処理が終わり、続けて AI が動き出して終わるまで待つ。
        var rounds = 0
        while (c.state.turnPlayerIndex != 0 && rounds++ < 50) settle(c)
        assertEquals("そのあとで AI が1ターン打つ", 3, c.state.turn)
        assertEquals(0, c.state.turnPlayerIndex)
    }

    @Test
    fun `an exception during the ai turn ends that turn instead of freezing the duel`() = runBlocking {
        val c = controller(versusAi = true)
        c.attach(this)
        c.act { endTurnImmediately() }
        settle(c)
        assertEquals(1, c.state.turnPlayerIndex)

        // AI が1手打つたびに通る場所で、必ず例外を起こす。
        c.awaitPresentation = { throw IllegalStateException("途中で壊れた") }

        assertTrue(c.startAiTurn())
        settle(c)

        assertTrue(c.toasts.any { it.text == DuelController.ACTION_FAILED_MESSAGE })
        assertTrue(c.state.log.any { it.contains("途中で壊れた") })
        assertFalse(c.aiThinking)
        assertFalse(c.busy)
        assertEquals("こちらの番に戻る", 0, c.state.turnPlayerIndex)
        assertEquals(3, c.state.turn)
    }
}
