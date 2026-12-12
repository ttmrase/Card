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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 問い合わせに付いてきた説明を覚える相手。応答はしない。 */
private class Listener : Interaction {
    class Asked(val playerIndex: Int, val prompt: String, val info: PromptInfo)

    val asked = mutableListOf<Asked>()

    /** 「このターンは応答しない」にしているプレイヤー。 */
    val skipping = mutableSetOf<Int>()

    /** はい／いいえの問い合わせへの答え。 */
    var yes = false

    /** 1枚まで選ぶ問い合わせで、選んで発動するカード。1度使うと空になる。 */
    var activate: CardInstance? = null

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
        asked += Asked(playerIndex, prompt, info)
        if (min == 0) {
            val card = activate?.takeIf { wanted -> candidates.any { it === wanted } }
            if (card != null) activate = null
            return listOfNotNull(card)
        }
        return candidates.take(min.coerceAtMost(max))
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = yes

    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        asked += Asked(playerIndex, prompt, info)
        return yes
    }

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0

    override fun skipsResponses(playerIndex: Int) = playerIndex in skipping

    fun of(purpose: PromptPurpose) = asked.filter { it.info.purpose == purpose }
}

/**
 * 応答の問い合わせは「何に対するものか」をデータで伝えること。
 * 「このターンは応答しない」にしたプレイヤーには、任意の応答を聞かないこと。
 */
class ResponsePromptTest {

    private val interaction = Listener()

    private fun game(): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = 2
        state.phase = Phase.MAIN1
        return state to GameEngine(state, interaction)
    }

    private fun card(name: String, kind: CardKind, effect: EffectText? = null, atk: Int = 1200) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = kind, level = 4, atk = atk, def = 800, effect = effect)
    )

    /** 相手の場に伏せておく、いつでも応答できる罠（1枚ドロー）。 */
    private fun setTrap(owner: PlayerState, zone: Int = 0): CardInstance {
        val trap = card(
            "待ち伏せ", CardKind.TRAP,
            EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        trap.faceDown = true
        trap.setOnTurn = 1
        owner.spellTrapZones[zone] = trap
        // 引く1枚。デッキが空だと、1枚ドローする罠は最後まで処理できないので応答に出ない（レビュー b4 の R3-1 から）。
        owner.deck.add(card("引く札$zone", CardKind.MONSTER))
        return trap
    }

    // --- 何に対する応答か ---------------------------------------------------

    @Test
    fun `a response to an activation says which card was activated and by whom`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe)
        val spell = card(
            "ただのドロー", CardKind.SPELL,
            EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        me.hand.add(spell)
        me.deck.add(card("山札", CardKind.MONSTER))

        assertTrue(engine.activateCard(spell, me))

        val asked = interaction.of(PromptPurpose.RESPONSE).single()
        assertEquals("聞かれるのは相手", 1, asked.playerIndex)
        assertSame(spell, asked.info.subject)
        val trigger = asked.info.trigger!!
        assertEquals(PromptTriggerKind.ACTIVATION, trigger.kind)
        assertEquals("発動したのはA", 0, trigger.playerIndex)
        assertSame(spell, trigger.card)
        assertNull(trigger.target)
        assertEquals("「ただのドロー」の発動", trigger.summary)
        assertFalse("応答の問い合わせは「発動しない」で答えるので、やめる扱いにしない", asked.info.cancellable)
    }

    @Test
    fun `a response to an attack says who attacks whom`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe)
        state.phase = Phase.BATTLE
        val attacker = card("攻め手", CardKind.MONSTER, atk = 2000)
        val defender = card("受け手", CardKind.MONSTER, atk = 1000)
        me.monsterZones[0] = attacker
        foe.monsterZones[0] = defender

        engine.declareAttack(attacker, defender)

        val trigger = interaction.of(PromptPurpose.RESPONSE).single().info.trigger!!
        assertEquals(PromptTriggerKind.ATTACK, trigger.kind)
        assertEquals(0, trigger.playerIndex)
        assertSame(attacker, trigger.card)
        assertSame("攻撃されるモンスターが分かる", defender, trigger.target)
        assertFalse(trigger.directAttack)
    }

    @Test
    fun `a response to a direct attack says so`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe)
        state.phase = Phase.BATTLE
        val attacker = card("攻め手", CardKind.MONSTER, atk = 2000)
        me.monsterZones[0] = attacker

        engine.declareAttack(attacker, null)

        val trigger = interaction.of(PromptPurpose.RESPONSE).single().info.trigger!!
        assertEquals(PromptTriggerKind.ATTACK, trigger.kind)
        assertNull(trigger.target)
        assertTrue(trigger.directAttack)
        assertEquals(6000, foe.life)
    }

    @Test
    fun `a response to a summon names the summoned monster`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        setTrap(state.players[1])
        val scout = card("斥候", CardKind.MONSTER)
        me.hand.add(scout)

        assertTrue(engine.normalSummon(scout, me, asSet = false))

        val trigger = interaction.of(PromptPurpose.RESPONSE).single().info.trigger!!
        assertEquals(PromptTriggerKind.SUMMON, trigger.kind)
        assertSame(scout, trigger.card)
        assertEquals("「斥候」の召喚", trigger.summary)
    }

    // --- 「このターンは応答しない」 -----------------------------------------

    @Test
    fun `a player who skips responses is not asked and the action goes through`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val trap = setTrap(foe)
        state.phase = Phase.BATTLE
        val attacker = card("攻め手", CardKind.MONSTER, atk = 2000)
        me.monsterZones[0] = attacker
        interaction.skipping += 1
        interaction.activate = trap

        engine.declareAttack(attacker, null)

        assertTrue("応答を聞かれていない", interaction.of(PromptPurpose.RESPONSE).isEmpty())
        assertTrue("罠は伏せたまま", trap.faceDown)
        assertEquals(6000, foe.life)
    }

    @Test
    fun `skipping responses only silences the player who asked for it`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe)
        state.phase = Phase.BATTLE
        val attacker = card("攻め手", CardKind.MONSTER, atk = 2000)
        me.monsterZones[0] = attacker
        // 攻撃する側が「応答しない」にしていても、攻撃される側には聞く。
        interaction.skipping += 0

        engine.declareAttack(attacker, null)

        assertEquals(1, interaction.of(PromptPurpose.RESPONSE).single().playerIndex)
    }

    /** 召喚されたときに「1枚ドローできる」モンスター。 */
    private fun optionalOnSummon(name: String) = card(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 1))
                )
            )
        )
    )

    @Test
    fun `skipping responses does not silence one's own optional trigger`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = optionalOnSummon("引く斥候")
        me.hand.add(scout)
        me.deck.add(card("山札", CardKind.MONSTER))
        interaction.skipping += 0
        interaction.yes = true

        assertTrue(engine.normalSummon(scout, me, asSet = false))

        val asked = interaction.of(PromptPurpose.OPTIONAL_TRIGGER).single()
        assertSame(scout, asked.info.subject)
        assertEquals(PromptTriggerKind.SUMMON, asked.info.trigger!!.kind)
        assertSame(scout, asked.info.trigger!!.card)
        assertTrue("効果の中身が添えてある", asked.info.optionTexts.single().contains("ドロー"))
        assertEquals(1, me.hand.size)
    }

    /** 相手がドローしたときに「相手に300ダメージを与えられる」永続魔法。 */
    private fun watcher(owner: PlayerState): CardInstance {
        val inst = card(
            "見張り", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(
                            EventCondition(event = GameEventType.CARD_DRAWN, who = PlayerRef.OPPONENT)
                        ),
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)),
                        afterActivation = AfterActivation.STAY_ON_FIELD
                    )
                )
            )
        )
        owner.spellTrapZones[1] = inst
        return inst
    }

    @Test
    fun `the trigger of an optional effect never carries a card the asked player cannot see`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        watcher(foe)
        val secret = card("秘密の一枚", CardKind.MONSTER)
        me.deck.add(secret)
        val drawer = card(
            "ただのドロー", CardKind.SPELL,
            EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        )
        me.hand.add(drawer)

        assertTrue(engine.activateCard(drawer, me))

        assertTrue("引いたカードは手札にある", me.hand.any { it === secret })
        val asked = interaction.of(PromptPurpose.OPTIONAL_TRIGGER).single()
        assertEquals(1, asked.playerIndex)
        val trigger = asked.info.trigger!!
        assertEquals(PromptTriggerKind.EVENT, trigger.kind)
        assertEquals("カードをドローした", trigger.summary)
        assertNull("相手が引いたカードは渡さない", trigger.card)
    }

    /** ドローフェイズに「相手に200ダメージを与える」を発動できる、場の永続魔法。 */
    private fun drawPhaseCard(owner: PlayerState, whose: PlayerRef): CardInstance {
        val inst = card(
            "朝の合図", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(PhaseCondition(listOf(Phase.DRAW), whose)),
                        actions = listOf(DamageAction(PlayerRef.OPPONENT, 200)),
                        quick = true,
                        afterActivation = AfterActivation.STAY_ON_FIELD,
                        limits = listOf(UsageLimit())
                    )
                )
            )
        )
        owner.spellTrapZones[0] = inst
        return inst
    }

    @Test
    fun `a phase offer says whose phase it is and is skipped only on the opponent's turn`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        me.deck.addAll(listOf(card("山札1", CardKind.MONSTER), card("山札2", CardKind.MONSTER)))
        foe.deck.addAll(listOf(card("山札3", CardKind.MONSTER), card("山札4", CardKind.MONSTER)))
        // B のターンのドローフェイズに、A が発動できるカード。
        drawPhaseCard(me, PlayerRef.OPPONENT)

        // まずは何もしていない場合：A のターンを終えると、B のドローフェイズで A に聞かれる。
        engine.endTurnImmediately()
        val offer = interaction.of(PromptPurpose.PHASE_ACTIVATION).first { it.playerIndex == 0 }
        val trigger = offer.info.trigger!!
        assertEquals(PromptTriggerKind.PHASE, trigger.kind)
        assertEquals(Phase.DRAW, trigger.phase)
        assertEquals("B のターンのフェイズ", 1, trigger.playerIndex)

        // A が「このターンは応答しない」にしていると、相手のターンのフェイズでは聞かれない。
        engine.endTurnImmediately()
        interaction.asked.clear()
        interaction.skipping += 0
        engine.endTurnImmediately()
        assertEquals(1, state.turnPlayerIndex)
        assertTrue(interaction.of(PromptPurpose.PHASE_ACTIVATION).none { it.playerIndex == 0 })
    }

    @Test
    fun `one's own phase offer is still asked while skipping responses`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        me.deck.addAll(listOf(card("山札1", CardKind.MONSTER), card("山札2", CardKind.MONSTER)))
        foe.deck.addAll(listOf(card("山札3", CardKind.MONSTER), card("山札4", CardKind.MONSTER)))
        // B が、自分のドローフェイズに発動できるカード。
        drawPhaseCard(foe, PlayerRef.SELF)
        interaction.skipping += 1

        engine.endTurnImmediately()

        assertEquals(1, state.turnPlayerIndex)
        assertTrue(
            "自分のターンの分は聞く",
            interaction.of(PromptPurpose.PHASE_ACTIVATION).any { it.playerIndex == 1 }
        )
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
    fun `the skip flag lasts for the turn it was set in`() {
        val c = controller()
        assertFalse(c.skipsResponses(1))

        c.setSkipResponses(1, true)
        assertTrue(c.skipsResponses(1))
        assertFalse("もう一方のプレイヤーには掛からない", c.skipsResponses(0))

        c.state.turn += 1
        assertFalse("ターンが変わると解ける", c.skipsResponses(1))

        c.setSkipResponses(1, true)
        c.setSkipResponses(1, false)
        assertFalse("自分で外すこともできる", c.skipsResponses(1))
    }

    @Test
    fun `declining for the turn answers the prompt and stops later questions until the turn changes`() = runBlocking {
        val c = controller()
        c.attach(this)
        val s = c.state
        val me = s.players[0]
        val foe = s.players[1]
        s.turn = 2
        s.phase = Phase.BATTLE
        // 手札から割り込めるカードが混ざらないよう、相手の手札は空にしておく。
        foe.hand.clear()
        val trap = setTrap(foe)
        val first = card("一番手", CardKind.MONSTER, atk = 1000)
        val second = card("二番手", CardKind.MONSTER, atk = 500)
        me.monsterZones[0] = first
        me.monsterZones[1] = second

        assertTrue(c.act { declareAttack(first, null) })
        untilPromptOrIdle(c)
        val prompt = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(PromptPurpose.RESPONSE, prompt.info.purpose)
        assertEquals(1, prompt.playerIndex)
        assertNotNull(prompt.info.trigger)
        assertTrue(prompt.candidates.any { it === trap })

        assertTrue(c.declineResponsesThisTurn(prompt))
        untilPromptOrIdle(c)
        assertFalse(c.busy)
        assertTrue(c.skipsResponses(1))
        assertEquals(7000, foe.life)

        // 同じターンの次の攻撃では、もう聞かれない。
        assertTrue(c.act { declareAttack(second, null) })
        untilPromptOrIdle(c)
        assertFalse("問い合わせを挟まずに終わる", c.busy)
        assertNull(c.pendingPrompt)
        assertEquals(6500, foe.life)

        // 次のターンには、また聞かれる。
        s.turn += 2
        first.hasAttacked = false
        assertTrue(c.act { declareAttack(first, null) })
        untilPromptOrIdle(c)
        val again = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals(PromptPurpose.RESPONSE, again.info.purpose)
        c.resolveSelection(emptyList(), again)
        untilPromptOrIdle(c)
        assertFalse(c.busy)
    }

    @Test
    fun `declining for the turn does nothing on a prompt that is not a response`() = runBlocking {
        val c = controller()
        c.attach(this)
        val s = c.state
        val me = s.players[0]
        s.phase = Phase.MAIN1
        val spell = card(
            "取り替えの術", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                )
            )
        )
        me.hand.add(0, spell)

        assertTrue(c.act { activateCard(spell, me) })
        untilPromptOrIdle(c)
        val prompt = c.pendingPrompt as DuelPrompt.CardSelection

        assertFalse(c.declineResponsesThisTurn(prompt))
        assertSame(prompt, c.pendingPrompt)
        assertFalse(c.skipsResponses(0))

        assertTrue(c.cancelPrompt(prompt))
        untilPromptOrIdle(c)
        assertFalse(c.busy)
    }
}
