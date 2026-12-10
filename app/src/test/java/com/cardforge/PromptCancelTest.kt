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

/** 問い合わせの説明を覚えておき、決めた場面では「やめる」を返す相手。 */
private class Canceller : Interaction {
    class Asked(val prompt: String, val info: PromptInfo, val candidates: List<CardInstance>)

    val asked = mutableListOf<Asked>()
    val notices = mutableListOf<String>()

    /** これが true を返した問い合わせは、やめる（空のリストを返す）。 */
    var cancelWhen: (Asked) -> Boolean = { false }

    /** 相手の行動に対して発動するカード。1度使うと空になる。 */
    var respondWith: CardInstance? = null

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int,
        subject: CardInstance?
    ): List<CardInstance> =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo(subject = subject))

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int,
        info: PromptInfo
    ): List<CardInstance> {
        val entry = Asked(prompt, info, candidates)
        asked += entry
        if (cancelWhen(entry)) return emptyList()
        if (min == 0) {
            val card = respondWith?.takeIf { wanted -> candidates.any { it === wanted } }
            respondWith = null
            return listOfNotNull(card)
        }
        return candidates.take(min.coerceAtMost(max))
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
    override suspend fun notify(playerIndex: Int, message: String) {
        notices += message
    }

    fun of(purpose: PromptPurpose) = asked.filter { it.info.purpose == purpose }
}

/**
 * コストやリリースの選択は、まだ何も払っていない間ならやめられる。
 * やめたら何も払わず、カードは元の場所に戻り、相手に見えるログにも何も残らないこと。
 */
class PromptCancelTest {

    private val interaction = Canceller()

    private fun game(): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = 2
        state.phase = Phase.MAIN1
        return state to GameEngine(state, interaction)
    }

    private fun card(name: String, kind: CardKind, level: Int = 4, effect: EffectText? = null) =
        CardInstance(
            newId(),
            CardDef(id = newId(), name = name, kind = kind, level = level, atk = 1200, def = 800, effect = effect)
        )

    private fun filler(name: String) = card(name, CardKind.MONSTER)

    /** 「手札を1枚捨てて、1枚ドローする」魔法。1ターンに1度。 */
    private fun discardToDraw(name: String, vararg before: Cost) = card(
        name, CardKind.SPELL,
        effect = EffectText(
            clauses = listOf(
                EffectClause(
                    costs = before.toList() + DiscardCost(1),
                    actions = listOf(DrawAction(PlayerRef.SELF, 1)),
                    limits = listOf(UsageLimit())
                )
            )
        )
    )

    // --- 発動のコスト -------------------------------------------------------

    @Test
    fun `cancelling a discard cost pays nothing and puts the spell back where it was`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val left = filler("左の札")
        val spell = discardToDraw("取り替えの術")
        val right = filler("右の札")
        me.hand.addAll(listOf(left, spell, right))
        me.deck.addAll(listOf(filler("山札1"), filler("山札2")))
        val logBefore = state.log.toList()
        val signalsBefore = state.signals.size

        interaction.cancelWhen = { it.info.purpose == PromptPurpose.COST }
        assertFalse(engine.activateCard(spell, me))

        val cost = interaction.of(PromptPurpose.COST).single()
        assertTrue("最初のコストの選択はやめられる", cost.info.cancellable)
        assertSame("何のカードのコストかが分かる", spell, cost.info.subject)

        assertEquals("手札は元の並びのまま", listOf(left, spell, right), me.hand.toList())
        assertTrue("魔法・罠ゾーンに残っていない", me.spellsAndTraps.isEmpty())
        assertTrue(me.graveyard.isEmpty())
        assertEquals(2, me.deck.size)
        assertEquals(8000, me.life)
        assertEquals("ログには何も残らない", logBefore, state.log.toList())
        assertEquals("演出の合図も出ていない", signalsBefore, state.signals.size)
        assertEquals(listOf("発動をやめた。"), interaction.notices)

        // 「1ターンに1度」は使っていないので、あらためて発動できる。
        interaction.cancelWhen = { false }
        assertTrue(engine.activateCard(spell, me))
        assertEquals("1枚捨てて1枚引き、魔法は墓地へ", 2, me.hand.size)
        assertEquals(2, me.graveyard.size)
    }

    @Test
    fun `cancelling leaves a set card face-down and unnamed`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val spell = discardToDraw("伏せておいた術")
        spell.faceDown = true
        spell.setOnTurn = 1
        me.spellTrapZones[2] = spell
        me.hand.add(filler("手札"))
        me.deck.add(filler("山札"))
        val logBefore = state.log.toList()

        interaction.cancelWhen = { it.info.purpose == PromptPurpose.COST }
        assertFalse(engine.activateCard(spell, me))

        assertSame("同じゾーンにある", spell, me.spellTrapZones[2])
        assertTrue("伏せたままに戻る", spell.faceDown)
        assertEquals(1, me.hand.size)
        assertEquals(logBefore, state.log.toList())
        assertFalse("伏せカードの名前がログに残っている", state.log.any { it.contains("伏せておいた術") })
    }

    @Test
    fun `once something has been paid the next selection cannot be cancelled`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val spell = discardToDraw("血の取り替え", PayLifeCost(500))
        me.hand.addAll(listOf(spell, filler("手札")))
        me.deck.add(filler("山札"))

        assertTrue(engine.activateCard(spell, me))

        val cost = interaction.of(PromptPurpose.COST).single()
        assertFalse("ライフを払ったあとなので、やめられない", cost.info.cancellable)
        assertEquals(7500, me.life)
    }

    @Test
    fun `only the first of two selections can be cancelled`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val spell = card(
            "二重の代償", CardKind.SPELL,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(DiscardCost(1), TributeCost(1)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        )
        me.hand.addAll(listOf(spell, filler("手札")))
        me.monsterZones[0] = filler("場のモンスター")
        me.deck.add(filler("山札"))

        assertTrue(engine.activateCard(spell, me))

        val costs = interaction.of(PromptPurpose.COST)
        assertEquals(2, costs.size)
        assertTrue(costs[0].info.cancellable)
        assertFalse("手札を捨てたあとのリリースは、やめられない", costs[1].info.cancellable)
    }

    @Test
    fun `cancelling after choosing the monster to summon forgets that choice`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        // 「手札を1枚捨て、このカードのカウンターを、特殊召喚するモンスターのレベルの数だけ
        //   取り除いて、手札からモンスター1体を特殊召喚する」。
        val vessel = card(
            "器", CardKind.MONSTER, level = 1,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(
                            DiscardCost(1),
                            CounterCost(amountValue = LevelValue(LevelSource.SUMMON_TARGET))
                        ),
                        actions = listOf(
                            SpecialSummonAction(
                                CardScope(
                                    who = PlayerRef.SELF,
                                    zone = ZoneType.HAND,
                                    filters = listOf(KindFilter(CardKind.MONSTER)),
                                    count = 1
                                )
                            )
                        )
                    )
                )
            )
        )
        me.monsterZones[0] = vessel
        vessel.counters["counter"] = 5
        val four = card("四つ星", CardKind.MONSTER, level = 4)
        me.hand.addAll(listOf(four, card("捨て札", CardKind.SPELL)))
        val logBefore = state.log.toList()

        // 出すモンスターは選び、そのあとのコストの選択でやめる。
        interaction.cancelWhen = { it.info.purpose == PromptPurpose.COST }
        assertFalse(engine.activateCard(vessel, me))

        val target = interaction.of(PromptPurpose.SUMMON_TARGET).single()
        assertTrue(target.info.cancellable)
        assertTrue("まだ何も払っていないので、コストの選択もやめられる", interaction.of(PromptPurpose.COST).single().info.cancellable)
        assertEquals(5, vessel.counterCount(null))
        assertEquals(2, me.hand.size)
        assertEquals("選んだ手札の名前もログに残さない", logBefore, state.log.toList())

        // 出すモンスターを選ぶところでやめても同じ。
        interaction.cancelWhen = { it.info.purpose == PromptPurpose.SUMMON_TARGET }
        assertFalse(engine.activateCard(vessel, me))
        assertEquals(5, vessel.counterCount(null))
        assertEquals(logBefore, state.log.toList())
        assertTrue(me.monsters.none { it === four })
    }

    // --- 通常召喚のリリース -------------------------------------------------

    @Test
    fun `cancelling the tribute selection leaves the monster in hand`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val fodder = filler("リリース要員")
        me.monsterZones[1] = fodder
        val big = card("大きな竜", CardKind.MONSTER, level = 5)
        me.hand.add(big)
        val logBefore = state.log.toList()

        interaction.cancelWhen = { it.info.purpose == PromptPurpose.TRIBUTE }
        assertFalse(engine.normalSummon(big, me, asSet = false))

        val tribute = interaction.of(PromptPurpose.TRIBUTE).single()
        assertTrue(tribute.info.cancellable)
        assertSame("何を出すためのリリースかが分かる", big, tribute.info.subject)
        assertEquals(listOf(big), me.hand.toList())
        assertSame(fodder, me.monsterZones[1])
        assertTrue(me.graveyard.isEmpty())
        assertEquals("召喚の権利は使っていない", 0, me.normalSummonsUsed)
        assertEquals(logBefore, state.log.toList())
        assertEquals(listOf("召喚をやめた。"), interaction.notices)

        // やめたあとで、あらためて召喚できる。
        interaction.cancelWhen = { false }
        assertTrue(engine.normalSummon(big, me, asSet = false))
        assertTrue(me.monsters.any { it === big })
        assertTrue(me.graveyard.any { it === fodder })
    }

    @Test
    fun `cancelling the tribute for a set says so`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        me.monsterZones[0] = filler("リリース要員")
        val big = card("伏せたい竜", CardKind.MONSTER, level = 6)
        me.hand.add(big)

        interaction.cancelWhen = { it.info.purpose == PromptPurpose.TRIBUTE }
        assertFalse(engine.normalSummon(big, me, asSet = true))

        assertEquals(listOf("セットをやめた。"), interaction.notices)
        assertEquals(listOf(big), me.hand.toList())
    }

    // --- 相手の行動への応答 -------------------------------------------------

    @Test
    fun `a response cancelled at its cost does not negate and the question comes back`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val spell = card(
            "ただのドロー", CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        me.hand.add(spell)
        me.deck.add(filler("山札"))

        // 相手の伏せ罠：「手札を1枚捨てて、発動を無効にする」。
        val counter = card(
            "打ち消しの罠", CardKind.TRAP,
            effect = EffectText(
                clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(NegateAction)))
            )
        )
        counter.faceDown = true
        counter.setOnTurn = 1
        foe.spellTrapZones[0] = counter
        val kept = filler("相手の手札")
        foe.hand.add(kept)

        interaction.respondWith = counter
        interaction.cancelWhen = { it.info.purpose == PromptPurpose.COST }
        assertTrue(engine.activateCard(spell, me))

        assertEquals("魔法は無効にならず、1枚引けている", 1, me.hand.size)
        assertSame("罠は伏せたまま残る", counter, foe.spellTrapZones[0])
        assertTrue(counter.faceDown)
        assertEquals(listOf(kept), foe.hand.toList())
        assertFalse("伏せ罠の名前がログに残っている", state.log.any { it.contains("打ち消しの罠") })
        assertFalse(state.log.any { it.contains("無効") })
        val responses = interaction.asked.filter { it.prompt.contains("に対してカードを発動しますか") }
        assertEquals("やめたあと、もう一度聞かれる", 2, responses.size)
    }

    @Test
    fun `a response that keeps being cancelled does not ask forever`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val spell = card(
            "ただのドロー", CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        me.hand.add(spell)
        me.deck.add(filler("山札"))
        val counter = card(
            "打ち消しの罠", CardKind.TRAP,
            effect = EffectText(
                clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(NegateAction)))
            )
        )
        counter.faceDown = true
        counter.setOnTurn = 1
        foe.spellTrapZones[0] = counter
        foe.hand.add(filler("相手の手札"))

        // 何度聞かれても同じ罠を選び、コストでやめ続ける相手。
        val stubborn = object : Interaction by interaction {
            override suspend fun chooseCards(
                playerIndex: Int, prompt: String,
                candidates: List<CardInstance>, min: Int, max: Int,
                info: PromptInfo
            ): List<CardInstance> {
                interaction.asked += Canceller.Asked(prompt, info, candidates)
                return when {
                    info.purpose == PromptPurpose.COST -> emptyList()
                    min == 0 -> candidates.filter { it === counter }
                    else -> candidates.take(min)
                }
            }

            override suspend fun chooseCards(
                playerIndex: Int, prompt: String,
                candidates: List<CardInstance>, min: Int, max: Int,
                subject: CardInstance?
            ): List<CardInstance> =
                chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo(subject = subject))
        }
        val stubbornEngine = GameEngine(state, stubborn)

        assertTrue(stubbornEngine.activateCard(spell, me))

        assertEquals(1, me.hand.size)
        val responses = interaction.asked.count { it.prompt.contains("に対してカードを発動しますか") }
        assertTrue("聞き直しには上限がある（$responses 回）", responses in 2..5)
    }

    // --- 誘発効果 -----------------------------------------------------------

    private fun onSummon(name: String, mode: ActivationMode) = card(
        name, CardKind.MONSTER,
        effect = EffectText(
            clauses = listOf(
                EffectClause(
                    conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                    costs = listOf(DiscardCost(1)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 1)),
                    mode = mode
                )
            )
        )
    )

    @Test
    fun `the cost of an optional trigger can be cancelled`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = onSummon("気まぐれな斥候", ActivationMode.OPTIONAL)
        val kept = filler("手札")
        me.hand.addAll(listOf(scout, kept))
        me.deck.add(filler("山札"))

        interaction.cancelWhen = { it.info.purpose == PromptPurpose.COST }
        assertTrue(engine.normalSummon(scout, me, asSet = false))

        assertTrue(interaction.of(PromptPurpose.COST).single().info.cancellable)
        assertEquals("捨てても引いてもいない", listOf(kept), me.hand.toList())
        assertTrue(me.monsters.any { it === scout })
        assertFalse(state.log.any { it.contains("の①を発動") })
    }

    @Test
    fun `the cost of a mandatory trigger cannot be cancelled`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = onSummon("律儀な斥候", ActivationMode.MANDATORY)
        me.hand.addAll(listOf(scout, filler("手札")))
        me.deck.add(filler("山札"))

        assertTrue(engine.normalSummon(scout, me, asSet = false))

        assertFalse("強制の効果は、やめられない", interaction.of(PromptPurpose.COST).single().info.cancellable)
        assertEquals("1枚捨てて1枚引いた", 1, me.hand.size)
        assertEquals(1, me.graveyard.size)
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

    /** 問い合わせが出るか、操作が終わるまで待つ。 */
    private suspend fun untilPromptOrIdle(c: DuelController) {
        yield()
        var guard = 0
        while (c.busy && c.pendingPrompt == null && guard++ < 100_000) yield()
    }

    @Test
    fun `the screen can cancel a cancellable selection and the action ends cleanly`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        c.state.phase = Phase.MAIN1
        val spell = discardToDraw("取り替えの術")
        me.hand.add(0, spell)
        val handBefore = me.hand.toList()
        val logBefore = c.state.log.toList()

        assertTrue(c.act { activateCard(spell, me) })
        untilPromptOrIdle(c)

        val prompt = c.pendingPrompt as DuelPrompt.CardSelection
        assertTrue(prompt.cancellable)
        assertEquals(PromptPurpose.COST, prompt.info.purpose)
        assertSame(spell, prompt.subject)

        assertTrue(c.cancelPrompt(prompt))
        untilPromptOrIdle(c)

        assertFalse(c.busy)
        assertNull(c.pendingPrompt)
        assertEquals(handBefore, me.hand.toList())
        assertEquals(logBefore, c.state.log.toList())
        assertTrue(c.toasts.any { it.text == "発動をやめた。" })
    }

    @Test
    fun `a selection that is not cancellable stays up when cancel is asked`() = runBlocking {
        val c = controller()
        c.attach(this)
        val me = c.state.players[0]
        c.state.phase = Phase.MAIN1
        val spell = discardToDraw("血の取り替え", PayLifeCost(500))
        me.hand.add(0, spell)

        assertTrue(c.act { activateCard(spell, me) })
        untilPromptOrIdle(c)

        val prompt = c.pendingPrompt as DuelPrompt.CardSelection
        assertFalse(prompt.cancellable)
        assertFalse(c.cancelPrompt(prompt))
        assertSame("問い合わせは出たまま", prompt, c.pendingPrompt)

        c.resolveSelection(prompt.candidates.take(1), prompt)
        untilPromptOrIdle(c)
        // 相手の応答などが出ていれば、控えめに答えて終わらせる。
        var guard = 0
        while (c.busy && guard++ < 1000) {
            when (val p = c.pendingPrompt) {
                is DuelPrompt.CardSelection ->
                    c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min))
                is DuelPrompt.Confirm -> c.resolveConfirm(false)
                is DuelPrompt.Options -> c.resolveOption(0)
                null -> Unit
            }
            yield()
        }
        assertFalse(c.busy)
        assertEquals(7500, me.life)
    }
}
