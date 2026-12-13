package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 操作と CPU の番の寿命は、画面ではなくコントローラが持つ（レビュー b5 の RC-1）。画面の置き場で動かしていたので、同じ
 * コントローラに画面が付け直されると、CPU の番の途中で離れた場合は CPU が二度と動かず（誰も操作できない）、プレイヤーの
 * 操作の途中で離れた場合は、発動した魔法が処理されないまま場に残った。画面が離れても操作は続き、待っている問い合わせは
 * 次に付いた画面に出る。止めるのは降参と、コントローラを捨てるとき（close）だけ。
 */
class ControllerLifetimeTest {
    private suspend fun drain() = repeat(300) { yield() }

    @Test
    fun `the cpu turn goes on when the screen leaves during it and comes back`() = runBlocking {
        val c = testController(versusAi = true)
        val first = CoroutineScope(coroutineContext + Job())
        c.attach(first)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        assertEquals(1, c.state.turnPlayerIndex)

        // 画面の演出がいつまでも追いつかない（離れていく画面）。
        val never = CompletableDeferred<Unit>()
        c.awaitPresentation = { never.await() }
        assertTrue(c.startAiTurn())
        var guard = 0
        while (!c.aiThinking && guard++ < 10_000) yield()
        assertTrue(c.aiThinking)

        // 画面が離れ、同じコントローラに新しい画面が付く。
        first.cancel()
        c.detach(first)
        drain()
        val second = CoroutineScope(coroutineContext + Job())
        c.attach(second)
        c.awaitPresentation = {}
        c.startAiTurn()
        settleModestly(c)

        assertFalse(c.busy)
        assertEquals("the CPU finished its turn; it is the player's turn", 0, c.state.turnPlayerIndex)
        assertTrue("the player can act", c.act { advancePhase() })
        settleModestly(c)
        second.cancel()
    }

    @Test
    fun `a player's action waits for the next screen and resolves there`() = runBlocking {
        val c = testController(versusAi = false)
        val first = CoroutineScope(coroutineContext + Job())
        c.attach(first)
        val me = c.state.players[0]
        val foe = c.state.players[1]
        foe.hand.clear(); foe.spellTrapZones.indices.forEach { foe.spellTrapZones[it] = null }
        val a = testCard("的A", CardKind.MONSTER).also { it.ownerIndex = 1; foe.monsterZones[0] = it }
        foe.monsterZones[1] = testCard("的B", CardKind.MONSTER).also { it.ownerIndex = 1 }
        val breaker = testSpell("砕きの術", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD, count = 1)))
            .also { it.ownerIndex = 0; me.hand.add(it) }
        assertTrue(c.act { activateCard(breaker, me) })
        untilPromptOrIdle(c)
        val p = c.pendingPrompt as DuelPrompt.CardSelection

        first.cancel()
        c.detach(first)
        drain()
        assertTrue("still waiting for the target", c.busy)
        val second = CoroutineScope(coroutineContext + Job())
        c.attach(second)
        assertTrue("the same question is shown to the next screen", c.pendingPrompt === p)
        c.resolveSelection(listOf(a), p)
        settleModestly(c)

        assertFalse(c.busy)
        assertTrue("the spell resolved", foe.graveyard.any { it === a })
        assertTrue("and went to the graveyard", me.graveyard.any { it === breaker })
        second.cancel()
    }

    @Test
    fun `without a screen the cpu does not wait for presentation`() = runBlocking {
        val c = testController(versusAi = true)
        val screen = CoroutineScope(coroutineContext + Job())
        c.attach(screen)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        c.awaitPresentation = { CompletableDeferred<Unit>().await() }
        assertTrue(c.startAiTurn())
        yield()
        screen.cancel()
        c.detach(screen)
        drain()
        settleModestly(c)
        assertFalse(c.busy)
        assertEquals(0, c.state.turnPlayerIndex)
    }

    @Test
    fun `closing the controller stops the cpu turn and refuses later actions`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        val gate = CompletableDeferred<Unit>()
        c.awaitPresentation = { gate.await() }
        assertTrue(c.startAiTurn())
        var guard = 0
        while (!c.aiThinking && guard++ < 10_000) yield()
        c.close()
        drain()
        assertFalse(c.busy)
        assertFalse(c.aiThinking)
        assertTrue(c.closed)
        assertFalse(c.startAiTurn())
        assertFalse(c.act { advancePhase() })
    }
}
