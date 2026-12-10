package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.CardKind
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.HelpExamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 遊び方（HelpScreen）に載せているカードテキストの例が、いまの書き出し方と同じであること。
 *
 * 例は手で書き写したものなので、テキストの書式や最初から入っているカードを変えると食い違う。
 * ここが落ちたら、HelpExamples の文を新しいテキストに合わせて直す（テストを弱めない）。
 */
class HelpExamplesTest {

    private val library = DefaultData.seed()

    private fun rendered(name: String): String {
        val card = library.cards.firstOrNull { it.name == name }
        assertNotNull("最初から入っているカードに「$name」が無い", card)
        return EffectTextRenderer.render(card!!, library.master)
    }

    @Test
    fun everyExampleIsTheTextOfTheStarterCardItNames() {
        HelpExamples.fromStarterCards.forEach { example ->
            assertEquals("「${example.card}」の例", rendered(example.card), example.text)
        }
    }

    @Test
    fun theQuickEffectExampleIsWhatTheRendererWritesForAQuickEffect() {
        // 守護竜の効果から【条件】と回数の制限を外し、【誘発即時】を付けたもの。
        val guardian = library.cards.first { it.name == HelpExamples.GUARDIAN.card }
        val clause = guardian.effect!!.clauses.single()
        val quick = guardian.copy(
            effect = guardian.effect!!.copy(
                clauses = listOf(clause.copy(quick = true, conditions = emptyList(), limits = emptyList()))
            )
        )
        assertEquals(HelpExamples.QUICK, EffectTextRenderer.render(quick, library.master))
    }

    @Test
    fun theSentenceBrokenIntoPartsIsTheBodyOfTheGuardianEffect() {
        val sentence = HelpExamples.SENTENCE_PARTS.joinToString("") { it.second }
        assertTrue(
            "「$sentence」が守護竜のテキストに無い",
            HelpExamples.GUARDIAN.text.contains(" ⇒ $sentence")
        )
    }

    @Test
    fun theCardsDrawnInTheHelpPicturesMatchTheStarterCards() {
        // 絵に使っている名前と数字（HelpScreen の HelpMonster / HelpDragon / HelpTrap）。
        val gatekeeper = library.cards.first { it.name == "岩石の門番" }
        assertEquals(listOf(4, 1800, 1500), listOf(gatekeeper.level, gatekeeper.atk, gatekeeper.def))
        val guardian = library.cards.first { it.name == "アララギの守護竜" }
        assertEquals(listOf(7, 2500, 2000), listOf(guardian.level, guardian.atk, guardian.def))
        assertEquals(CardKind.TRAP, library.cards.first { it.name == "静寂の結界" }.kind)
    }
}
