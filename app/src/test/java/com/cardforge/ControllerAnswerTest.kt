package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 選択肢の問い合わせ（DuelPrompt.Options）に、選択肢に無い番号は答えられない（レビュー b5 の RC-4）。やめる（-1）は、
 * やめられる問い合わせのときだけ（cancelPrompt と同じ）。エンジンは範囲の外の答えを端に寄せるので、受け取っていたころは
 * -1 で1つ目、7 で最後の選択肢が、選んでいないのに処理されていた。
 */
class ControllerAnswerTest {
    private fun eitherOr() = CardInstance(newId(), CardDef(id = newId(), name = "二者択一", kind = CardKind.SPELL,
        effect = EffectText(clauses = listOf(EffectClause(
            branches = listOf(
                EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 700)))
            ),
            branchMode = BranchMode.CHOOSE
        )))))

    private suspend fun choiceOnTheTable(c: DuelController): DuelPrompt.Options {
        val me = c.state.players[0]
        val cpu = c.state.players[1]
        cpu.hand.clear()
        cpu.spellTrapZones.indices.forEach { cpu.spellTrapZones[it] = null }
        val card = eitherOr().also { me.hand.add(it) }
        assertTrue(c.act { activateCard(card, me) })
        untilPromptOrIdle(c)
        return c.pendingPrompt as DuelPrompt.Options
    }

    @Test
    fun `an answer outside the options is refused and the question stays`() = runBlocking {
        for (answer in listOf(Interaction.OPTION_CANCELLED, 2, 7)) {
            val c = testController(versusAi = true)
            c.attach(this)
            val p = choiceOnTheTable(c)
            assertFalse("precondition: not cancellable", p.cancellable)
            val log = c.state.log.size
            val hand = c.state.players[0].hand.size
            c.resolveOption(answer, p)
            assertTrue("answer $answer is refused: the question stays", c.pendingPrompt === p)
            assertEquals("nothing happened", log, c.state.log.size)
            assertEquals(hand, c.state.players[0].hand.size)
            // 選択肢の答えは受け取る。
            c.resolveOption(1, p)
            settleModestly(c)
            assertEquals(7300, c.state.players[1].life)
        }
    }

    @Test
    fun `cancelling is accepted on a cancellable choice`() = runBlocking {
        val c = testController(versusAi = false)
        c.attach(this)
        val me = c.state.players[0]
        // ①と②の2つの起動効果を持つ手札のモンスター：どちらを発動するかの問い合わせは、やめられる。
        val two = testCard("二つの技", CardKind.MONSTER, EffectText(locations = listOf(ActivationLocation.HAND), clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 200)))
        ))).also { it.ownerIndex = 0; me.hand.add(it) }
        assertTrue(c.act { activateCard(two, me) })
        untilPromptOrIdle(c)
        val p = c.pendingPrompt as DuelPrompt.Options
        assertTrue(p.cancellable)
        assertFalse("out of range", c.resolveOption(5, p))
        assertTrue(c.resolveOption(Interaction.OPTION_CANCELLED, p))
        settleModestly(c)
        assertEquals(8000, c.state.players[1].life)
        assertTrue(me.hand.any { it === two })
    }

    @Test
    fun `answers report whether they were taken`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        val p = choiceOnTheTable(c)
        assertFalse("a selection answer to a choice is not taken", c.resolveSelection(emptyList(), p))
        assertFalse(c.resolveConfirm(true, p))
        assertTrue(c.resolveOption(0, p))
        assertFalse("already answered", c.resolveOption(0, p))
        settleModestly(c)
    }
}
