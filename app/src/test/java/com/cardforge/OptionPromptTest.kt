package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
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

/** 選択肢の問い合わせに付いてきた説明を覚え、決めた番号を返す相手。 */
private class Chooser : Interaction {
    class Asked(val prompt: String, val options: List<String>, val info: PromptInfo)

    val asked = mutableListOf<Asked>()
    val notices = mutableListOf<String>()

    /** 返す番号。 */
    var answer = 0

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> =
        if (min == 0) emptyList() else candidates.take(min.coerceAtMost(max))

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = true

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
        chooseOption(playerIndex, prompt, options, PromptInfo())

    override suspend fun chooseOption(
        playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo
    ): Int {
        asked += Asked(prompt, options, info)
        return answer
    }

    override suspend fun notify(playerIndex: Int, message: String) {
        notices += message
    }
}

/**
 * 選択肢の問い合わせは、何のカードの、どんな中身の選択かを伝えること。
 * また、選ばずに閉じたときに、勝手に1つ目が選ばれないこと。
 */
class OptionPromptTest {

    private val interaction = Chooser()

    private fun game(): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = 2
        state.phase = Phase.MAIN1
        return state to GameEngine(state, interaction)
    }

    private fun card(name: String, kind: CardKind, effect: EffectText? = null) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = kind, level = 4, atk = 1200, def = 800, effect = effect)
    )

    /** ①「1枚ドローする」②「相手に500ダメージを与える」を持つモンスター。 */
    private fun twoEffects() = card(
        "二つの顔", CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)), limits = listOf(UsageLimit())),
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
            )
        )
    )

    // --- どの効果を発動するか -----------------------------------------------

    @Test
    fun `choosing which effect to activate shows the card and each effect's text`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val inst = twoEffects()
        me.monsterZones[0] = inst
        me.deck.add(card("山札", CardKind.MONSTER))

        interaction.answer = 1
        assertTrue(engine.activateCard(inst, me))

        val asked = interaction.asked.single()
        assertEquals("発動する内容を選択", asked.prompt)
        assertEquals(PromptPurpose.CHOOSE_EFFECT, asked.info.purpose)
        assertSame("どのカードの選択かが分かる", inst, asked.info.subject)
        assertEquals(asked.options.size, asked.info.optionTexts.size)
        assertTrue("①の中身：${asked.info.optionTexts[0]}", asked.info.optionTexts[0].contains("ドロー"))
        assertTrue("②の中身：${asked.info.optionTexts[1]}", asked.info.optionTexts[1].contains("500"))
        assertFalse("番号は選択肢の側にあるので、文には付けない", asked.info.optionTexts[0].startsWith("①"))
        assertEquals("選んだ②が処理される", 7500, state.players[1].life)
    }

    @Test
    fun `backing out of the choice activates nothing`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val inst = twoEffects()
        me.monsterZones[0] = inst
        me.deck.add(card("山札", CardKind.MONSTER))
        val logBefore = state.log.toList()

        interaction.answer = Interaction.OPTION_CANCELLED
        assertFalse(engine.activateCard(inst, me))

        assertTrue("発動する前なので、やめられる", interaction.asked.single().info.cancellable)
        assertEquals("1つ目が勝手に処理されていない", 0, me.hand.size)
        assertEquals(8000, state.players[1].life)
        assertEquals(logBefore, state.log.toList())
        assertEquals(listOf("発動をやめた。"), interaction.notices)

        // 「1ターンに1度」の①も使っていない。
        interaction.answer = 0
        assertTrue(engine.activateCard(inst, me))
        assertEquals(1, me.hand.size)
    }

    @Test
    fun `the texts of the choices come from the effect numbers`() {
        val (state, engine) = game()
        val inst = card(
            "場合分けの書", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2))),
                    EffectClause(
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)),
                        branches = listOf(
                            EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                            EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 700)))
                        ),
                        branchMode = BranchMode.CHOOSE
                    )
                )
            )
        )
        state.players[0].hand.add(inst)

        val texts = engine.clauseTexts(inst)

        assertEquals(setOf(0, 1), texts.keys)
        assertTrue(texts.getValue(0).contains("2枚ドロー"))
        assertFalse("【場所】などの共通の欄は入れない", texts.getValue(0).contains("【場所】"))
        val second = texts.getValue(1)
        assertTrue(second.contains("300"))
        assertEquals("場合分けの行も同じ効果に入る", 2, second.lines().count { it.startsWith("●") })
        assertTrue(second.contains("700"))
    }

    // --- 「次の中から1つを選ぶ」効果 ----------------------------------------

    private fun chooseOne() = card(
        "二者択一", CardKind.SPELL,
        EffectText(
            clauses = listOf(
                EffectClause(
                    branches = listOf(
                        EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                        EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 700)))
                    ),
                    branchMode = BranchMode.CHOOSE
                )
            )
        )
    )

    @Test
    fun `a choose-one effect describes each choice`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val spell = chooseOne()
        me.hand.add(spell)
        me.deck.add(card("山札", CardKind.MONSTER))

        interaction.answer = 1
        assertTrue(engine.activateCard(spell, me))

        val asked = interaction.asked.single()
        assertEquals("適用する効果を選択", asked.prompt)
        assertEquals(listOf("1つ目の効果", "2つ目の効果"), asked.options)
        assertEquals(PromptPurpose.CHOOSE_BRANCH, asked.info.purpose)
        assertSame(spell, asked.info.subject)
        assertTrue(asked.info.optionTexts[0].contains("ドロー"))
        assertTrue(asked.info.optionTexts[1].contains("700"))
        assertFalse("もう発動しているので、やめられない", asked.info.cancellable)
        assertEquals(7300, state.players[1].life)
        assertEquals(0, me.hand.size)
    }

    @Test
    fun `an answer outside the choices falls back to the first instead of crashing`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val spell = chooseOne()
        me.hand.add(spell)
        me.deck.add(card("山札", CardKind.MONSTER))

        // やめられない問い合わせに「やめる」が返ってきても、効果は止めない。
        interaction.answer = Interaction.OPTION_CANCELLED
        assertTrue(engine.activateCard(spell, me))

        assertEquals("1つ目が処理される", 1, me.hand.size)
        assertEquals(8000, state.players[1].life)
    }

    // --- 表示形式 -----------------------------------------------------------

    @Test
    fun `the position choice says which monster it is for`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val hero = card("呼ばれる者", CardKind.MONSTER)
        me.deck.add(hero)
        val caller = card(
            "呼び声", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        actions = listOf(
                            SpecialSummonAction(
                                scope = CardScope(
                                    who = PlayerRef.SELF, zone = ZoneType.DECK,
                                    filters = listOf(KindFilter(CardKind.MONSTER))
                                ),
                                positionChoices = listOf(Position.ATTACK, Position.DEFENSE)
                            )
                        )
                    )
                )
            )
        )
        me.hand.add(caller)

        interaction.answer = 1
        assertTrue(engine.activateCard(caller, me))

        val asked = interaction.asked.single()
        assertEquals(PromptPurpose.CHOOSE_POSITION, asked.info.purpose)
        assertSame(hero, asked.info.subject)
        assertFalse(asked.info.cancellable)
        assertEquals(Position.DEFENSE, hero.position)
    }

    // --- 画面側の入口 -------------------------------------------------------

    private fun controller(): DuelController {
        val library = DefaultData.seed()
        val deck = library.decks.first()
        return DuelController(
            library,
            DuelConfig(deck.id, deck.id, "あなた", "相手", versusAi = false, firstPlayer = 0)
        )
    }

    private suspend fun untilPromptOrIdle(c: DuelController) {
        yield()
        var guard = 0
        while (c.busy && c.pendingPrompt == null && guard++ < 100_000) yield()
    }

    @Test
    fun `the screen gets the subject and the texts and can cancel the choice`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        c.state.phase = Phase.MAIN1
        val inst = twoEffects()
        me.monsterZones[0] = inst
        val handBefore = me.hand.size

        assertTrue(c.act { activateCard(inst, me) })
        untilPromptOrIdle(c)

        val prompt = c.pendingPrompt as DuelPrompt.Options
        assertSame(inst, prompt.subject)
        assertTrue(prompt.cancellable)
        assertTrue(prompt.textOf(0)!!.contains("ドロー"))
        assertTrue(prompt.textOf(1)!!.contains("500"))
        assertNull("範囲の外は null", prompt.textOf(2))

        assertTrue(c.cancelPrompt(prompt))
        untilPromptOrIdle(c)

        assertFalse(c.busy)
        assertNull(c.pendingPrompt)
        assertEquals("1つ目が勝手に処理されていない", handBefore, me.hand.size)
        assertTrue(c.toasts.any { it.text == "発動をやめた。" })
    }

    @Test
    fun `a choice that cannot be cancelled stays up until an option is picked`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        val foe = c.state.players[1]
        c.state.phase = Phase.MAIN1
        // 相手が割り込めるカードを持っていると別の問い合わせが挟まるので、手札を空にしておく。
        foe.hand.clear()
        val spell = chooseOne()
        me.hand.add(0, spell)

        assertTrue(c.act { activateCard(spell, me) })
        untilPromptOrIdle(c)

        val prompt = c.pendingPrompt as DuelPrompt.Options
        assertFalse(prompt.cancellable)
        assertFalse("閉じようとしても何も選ばれない", c.cancelPrompt(prompt))
        assertSame(prompt, c.pendingPrompt)
        assertEquals(8000, foe.life)

        c.resolveOption(1, prompt)
        untilPromptOrIdle(c)

        assertFalse(c.busy)
        assertEquals(7300, foe.life)
    }
}
