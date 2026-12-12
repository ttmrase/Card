package com.cardforge

import com.cardforge.game.CardInstance
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU の1ターンの中で手番が人を通り抜けて CPU へ戻ってきても、CPU が次のターンを打つ（レビュー b3 第2回 R2-01）。
 * a143743 では、画面が手番の番号の変化でしか CPU を動かさず、番号が 1→0→1 と1つの操作の中で戻ると、CPU のターンが
 * 始まったまま誰も動かなかった。
 */
class AiTurnPassThroughTest {

    // --- R2-01: CPU のターンが、CPU の操作の中で人を通り抜けて戻ってきた ----------------------------------

    @Test
    fun `the cpu plays a turn that started inside its own action`() = runBlocking {
        val c = testController(versusAi = true)
        c.attach(this)
        val me = c.state.players[0]
        // デッキの並びは毎回違う。CPU の引きがよいと、ターン4のうちに人のライフを削り切って決着し、ターン5が来ない
        // （このテストの前提が崩れる。49ded0d でも40回に6回ほど）。人のライフを多めにして、決着で終わらないようにする。
        me.life = 80_000
        // 人の墓地：「自分のドローフェイズに、このカードを除外してターンを終了する」（強制、1度だけ。誰も応答できない）。
        val sleeper = CardInstance(newId(), CardDef(id = newId(), name = "寝坊の兵", kind = CardKind.MONSTER, level = 4,
            effect = EffectText(locations = listOf(ActivationLocation.GRAVEYARD), noResponseFrom = PlayerRef.BOTH, clauses = listOf(EffectClause(
                mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.DRAW), PlayerRef.SELF)),
                actions = listOf(BanishAction(CardScope(selfOnly = true)), AdvancePhaseAction(PhaseAdvance.END_TURN)))))))
        me.graveyard += sleeper

        assertTrue(c.act { endTurnImmediately() })
        settle(c)
        assertEquals(1, c.state.turnPlayerIndex)
        // 画面は手番が CPU になったのを見て CPU を動かす。CPU はターン2を終え、人のターン3はドローフェイズで終わり、
        // CPU のターン4が CPU の操作の中で始まる（画面からは手番の番号が 1 のまま変わらない）。
        assertTrue(c.startAiTurn())
        var rounds = 0
        while (!(c.state.turnPlayerIndex == 0 && c.state.turn >= 5) && rounds++ < 200) settle(c)
        assertTrue("the human's turn 3 was ended by the effect: ${c.state.log}", c.state.log.any { it.contains("ターン3") })
        assertEquals("the CPU played turn 4 and handed over: turn=${c.state.turn} player=${c.state.turnPlayerIndex}\n" + c.state.log.joinToString("\n"), 5, c.state.turn)
        assertEquals(0, c.state.turnPlayerIndex)
        assertFalse(c.busy)
    }

    /** 出ている問い合わせに控えめに答えながら、操作が終わるのを待つ。 */
    private suspend fun settle(c: DuelController) {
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
    }
}
