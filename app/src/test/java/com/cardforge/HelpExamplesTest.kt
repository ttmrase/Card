package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.Interaction
import com.cardforge.game.PlayerState
import com.cardforge.model.ActivationMode
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DamageAction
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.Phase
import com.cardforge.model.PlayerRef
import com.cardforge.model.newId
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.HelpExamples
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 遊び方の決まりを確かめる対戦で、問い合わせにはいつも「はい」、選ぶときは最低限だけ選ぶ。 */
private class GuideAnswers : Interaction {
    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = candidates.take(min)

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
}

/**
 * 遊び方（HelpScreen）に載せているカードテキストの例が、いまの書き出し方と同じであること。
 * あわせて、遊び方が書いている決まりのうち間違えやすいものを、エンジンの動きと突き合わせる。
 *
 * 例は手で書き写したものなので、テキストの書式や最初から入っているカードを変えると食い違う。
 * ここが落ちたら、HelpExamples の文や遊び方の文を新しい動きに合わせて直す（テストを弱めない）。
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

    // -- 遊び方の文が言っている決まり ------------------------------------------------
    // （査読 r7 の HelpClaimsTest を元にしたもの。以前の文はどれもエンジンの動きと食い違っていた）

    private fun game(phase: Phase = Phase.MAIN1): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), library.master)
        state.turnPlayerIndex = 0
        state.turn = 3
        state.phase = phase
        repeat(5) { state.players[0].deck += starter("岩石の門番") }
        return state to GameEngine(state, GuideAnswers())
    }

    private fun starter(name: String) = CardInstance(newId(), library.cards.first { it.name == name })

    private fun drawer(mode: ActivationMode = ActivationMode.OPTIONAL) = CardInstance(
        newId(),
        CardDef(
            id = newId(), name = "引き手", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
            effect = EffectText(clauses = listOf(EffectClause(mode = mode, actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
    )

    @Test
    fun aContinuousSpellWorksOnlyOnceActivatedAndFaceUp() {
        // ルールの章「〜限り」と、効果の書き方の章の「アララギの旗印」の説明:
        // 表になって場にある間は働く。魔法は、伏せたままでは働かず、カードを発動して表にしておく。
        val (state, engine) = game()
        val me = state.players[0]
        val maiden = starter("アララギの巫女")
        me.monsterZones[0] = maiden
        assertEquals(1200, engine.atkOf(maiden))

        val set = starter("アララギの旗印")
        me.hand += set
        assertTrue(engine.setSpellTrap(set, me))
        assertEquals("a set continuous spell grants nothing", 1200, engine.atkOf(maiden))

        val activated = starter("アララギの旗印")
        me.hand += activated
        assertTrue(runBlocking { engine.activateCard(activated, me) })
        assertFalse(activated.faceDown)
        assertEquals("once activated and face-up it works the whole time", 1700, engine.atkOf(maiden))
    }

    @Test
    fun anEffectWithoutAConditionIsStillOnlyForTheOwnMainPhase() {
        // 効果の書き方の章「5つの欄」の【条件】と「いつ働く」: 条件を書かなくても、自分で使う効果は自分のメインフェイズだけ。
        val card = drawer()
        assertEquals("①：自分はカードを1枚ドローする。", EffectTextRenderer.render(card.card, library.master))
        val (main, mainEngine) = game(Phase.MAIN1)
        main.players[0].monsterZones[0] = card
        assertTrue(mainEngine.activatableClauses(card, main.players[0]).isNotEmpty())
        val (battle, battleEngine) = game(Phase.BATTLE)
        battle.players[0].monsterZones[0] = card
        assertTrue("not in the battle phase", battleEngine.activatableClauses(card, battle.players[0]).isEmpty())
    }

    @Test
    fun aMandatoryEffectWithoutAnEventHasNoMarkButIsUsedLikeAQuickEffect() {
        // 効果の書き方の章「いつ働く」のただし書き。印の無い効果はふつう自分のメインフェイズだけだが、
        // 発動タイプを「強制」にした出来事の無い効果は、印が付かないのに誘発即時と同じに使える。
        // テキストに印が出るようになったら（このテストの1つ目が落ちる）、ただし書きを消すこと。
        val card = drawer(ActivationMode.MANDATORY)
        val text = EffectTextRenderer.render(card.card, library.master)
        assertTrue("no mark in [$text]", listOf("【強制】", "【任意】", "【誘発即時】").none { it in text })
        val (battle, engine) = game(Phase.BATTLE)
        battle.players[0].monsterZones[0] = card
        assertTrue("usable in the battle phase", engine.activatableClauses(card, battle.players[0]).isNotEmpty())
    }

    @Test
    fun theStepFormsTheGuideNamesAreTheOnesTheRendererWrites() {
        // 効果の書き方の章「文」。以前は書き出しに無い「〜し、その後〜する」を挙げていた。
        val steps = listOf(DrawAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 500))
        fun text(linked: List<Int>) = EffectTextRenderer.render(
            CardDef(
                id = "x", name = "x", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(actions = steps, linkedSteps = linked)))
            ),
            library.master
        )
        // 形の「〜」と「〜」の間が、つなぎの言葉。
        fun joint(form: String) = form.split("〜")[1]
        val linked = text(listOf(1))
        val sequential = text(emptyList())
        assertTrue("[$linked] joins with 「${joint(HelpExamples.LINKED_STEPS)}」", linked.contains(joint(HelpExamples.LINKED_STEPS)))
        assertTrue(
            "[$sequential] joins with 「${joint(HelpExamples.SEQUENTIAL_STEPS)}」",
            sequential.contains(joint(HelpExamples.SEQUENTIAL_STEPS))
        )
        assertFalse("the linked form must not read as the sequential one", linked.contains(joint(HelpExamples.SEQUENTIAL_STEPS)))
    }
}
