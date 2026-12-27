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
import com.cardforge.model.Position
import com.cardforge.model.newId
import com.cardforge.model.ActivateCardAction
import com.cardforge.model.CardScope
import com.cardforge.model.EventCondition
import com.cardforge.model.GameEventType
import com.cardforge.model.KindFilter
import com.cardforge.model.MillAction
import com.cardforge.model.PhaseCondition
import com.cardforge.model.SelectionMode
import com.cardforge.model.SpecialSummonAction
import com.cardforge.model.ZoneType
import com.cardforge.game.PromptPurpose
import com.cardforge.text.EffectTextRenderer
import com.cardforge.data.AppSettings
import com.cardforge.data.CpuReading
import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuKnowledgeLevel
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuTuning
import com.cardforge.game.TurningSign
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.ui.plan
import com.cardforge.game.CpuCardPrint
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.UseChoice
import com.cardforge.ui.HelpCpu
import com.cardforge.ui.offeredMinutes
import com.cardforge.ui.TrainVerdict
import com.cardforge.ui.TrainWords
import com.cardforge.ui.applyTo
import com.cardforge.ui.shortLabel
import com.cardforge.ui.HelpExamples
import com.cardforge.ui.HelpRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    // -- レビュー b6 の H-1〜H-3：遊び方の文（HelpRules）が言っている決まり ------------------------------------

    private fun quickSpell(name: String) = CardInstance(
        newId(),
        CardDef(
            id = newId(), name = name, kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(quick = true, actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))))
        )
    ).also { it.ownerIndex = 0 }

    @Test
    fun aQuickSpellInTheHandAnswersInTheOpponentsTurnButASetOneDoesNot() {
        // 「魔法と罠」と「発動できないときは」の文（H-2）。
        assertTrue(HelpRules.SPELL_TIMING.startsWith("ふつうは"))
        assertTrue(HelpRules.QUICK_SPELL_IN_HAND.contains("手札にあれば、相手のターンにも応答として発動できる"))
        assertTrue(HelpRules.SET_SPELL_NO_RESPONSE.contains("伏せた魔法は、【誘発即時】の効果でも、相手の行動への応答には使えない"))
        val (state, engine) = game()
        val a = state.players[0]
        val inHand = quickSpell("早撃ち").also { a.hand += it }
        val set = quickSpell("伏せた早撃ち").also { it.faceDown = true; it.setOnTurn = 1; a.spellTrapZones[0] = it }
        // B のメインフェイズ1。A は手札の魔法でだけ応答できる。
        state.turnPlayerIndex = 1
        val respondable = engine.respondableCards(a)
        assertTrue("from the hand", inHand in respondable)
        assertFalse("set", set in respondable)
        // 自分のメインフェイズには、伏せた魔法も発動できる。
        state.turnPlayerIndex = 0
        assertTrue(engine.isActivatable(set, a))
    }

    @Test
    fun aMonstersQuickEffectIsUsableInTheOpponentsTurnAndAPlainOneIsNot() {
        // 「発動できないときは」：自分で発動する効果は自分のメインフェイズだけ。【誘発即時】は相手のターンにも（H-2）。
        assertTrue(HelpRules.MAIN_PHASE_ONLY.contains("【誘発即時】の効果は、相手のターンにも使える"))
        val (state, engine) = game()
        val a = state.players[0]
        val plain = drawer().also { a.monsterZones[0] = it }
        val quick = CardInstance(newId(), plain.card.copy(id = newId(), name = "早い引き手",
            effect = EffectText(clauses = listOf(EffectClause(quick = true, actions = listOf(DrawAction(PlayerRef.SELF, 1))))))).also { a.monsterZones[1] = it }
        state.turnPlayerIndex = 1
        assertTrue(engine.isActivatable(quick, a))
        assertFalse(engine.isActivatable(plain, a))
    }

    @Test
    fun aMandatoryEffectWithAPhaseConditionFiresByItselfAtEachMatchingPhaseAndIsNotUsedByHand() = runBlocking {
        // 「効果がいつ働くか」のただし書きと、フェイズの【強制】（H-1）。
        assertTrue(HelpRules.MANDATORY_NO_MARK.contains("【条件】に「〜した場合」もフェイズも書いていないもの"))
        assertTrue(HelpRules.MANDATORY_PHASE.contains("【条件】に合うフェイズになるたびに、自動で1回発動する"))
        assertTrue(HelpRules.MANDATORY_PHASE_NOT_BY_HAND.contains("自分からは発動できず、応答にも使えない"))
        fun keeper(side: PlayerRef?) = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "時の番人", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
                effect = EffectText(clauses = listOf(EffectClause(
                    mode = ActivationMode.MANDATORY,
                    conditions = listOf(PhaseCondition(listOf(Phase.MAIN1, Phase.END), who = side)),
                    actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))
                )))
            )
        ).also { it.ownerIndex = 0 }
        val both = keeper(null)
        val text = EffectTextRenderer.render(both.card, library.master)
        assertTrue("no mark in [$text]", listOf("【強制】", "【任意】", "【誘発即時】").none { it in text })

        for ((side, expected) in listOf<Pair<PlayerRef?, Int>>(null to 3, PlayerRef.SELF to 1)) {
            val (state, engine) = game(Phase.MAIN1)
            val a = state.players[0]
            val b = state.players[1]
            repeat(5) { b.deck += starter("岩石の門番") }
            val card = keeper(side).also { a.monsterZones[0] = it }
            // 自分のメインフェイズ1でも、手では発動できない。相手のメインフェイズ1でも、応答には出てこない。
            assertTrue(engine.activatableClauses(card, a).isEmpty())
            state.turnPlayerIndex = 1
            assertFalse(card in engine.respondableCards(a))
            state.turnPlayerIndex = 0
            // A のエンドフェイズ、B のメインフェイズ1、B のエンドフェイズへ進める（【条件】が「自分のターン」なら A のだけ）。
            var guard = 0
            while (!(state.turnPlayerIndex == 1 && state.phase == Phase.END) && !state.finished && guard++ < 20) engine.advancePhase()
            assertEquals("$side: fired ${(8000 - b.life) / 300} times", 8000 - 300 * expected, b.life)
        }
    }

    @Test
    fun cardsAnEarlierStepDrewAreNotCountedWhenDecidingWhetherAnEffectCanBeActivated() {
        // 「効果の文の組み立て」（H-3、y2 契約 14.2 の1）。
        assertTrue(HelpRules.HIDDEN_MOVES_NOT_COUNTED.contains("前の処理でデッキから引いたカードや、デッキから墓地へ送ったカードは"))
        assertTrue(HelpRules.HIDDEN_MOVES_EXAMPLE.contains("引く前から手札にモンスターがいるときだけ発動できる"))
        val (state, engine) = game()
        val a = state.players[0]
        // A のデッキの一番上はモンスター（岩石の門番）。
        val call = CardInstance(newId(), CardDef(id = newId(), name = "呼び込み", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(
            EffectClause(linkedSteps = listOf(0, 1), actions = listOf(
                DrawAction(PlayerRef.SELF, 1),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ))
        )))).also { it.ownerIndex = 0 }
        a.hand += call
        assertEquals(CardKind.MONSTER, a.deck.first().card.kind)
        assertFalse("the monster it would draw does not count", call in engine.activatableCards(a))
        a.hand += starter("岩石の門番")
        assertTrue("a monster already in the hand does", call in engine.activatableCards(a))
    }

    @Test
    fun anOptionalTriggerDeclinedOnceIsNotAskedAgainInTheSameOperation() = runBlocking {
        // 「効果の種類」の【任意】（H-3、y2 契約 12.2 の4）。
        assertTrue(HelpRules.OPTIONAL_DECLINED.contains("一度断ると、その操作の中ではもう聞かれない"))
        val ui = Scripted().also { it.yes = { asked -> asked.info.purpose != PromptPurpose.OPTIONAL_TRIGGER } }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(5) { a.deck += testCard("山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        val watcher = testCard("墓の見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.OPTIONAL,
            conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.SELF)),
            actions = listOf(DrawAction(PlayerRef.SELF, 1))
        )))).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        // 3枚を墓地へ送る魔法（魔法そのものも、あとで墓地へ行く）。墓地へ送られる出来事は何度も起きる。
        val mill = testSpell("三枚落とし", MillAction(PlayerRef.SELF, 3)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(mill, a))
        assertTrue("cards went to the graveyard: ${a.graveyard.size}", a.graveyard.size >= 4)
        assertEquals("asked once, declined, never asked again", 1, ui.of(PromptPurpose.OPTIONAL_TRIGGER).count { it.playerIndex == 0 })
        assertTrue(watcher in a.monsters)
    }

    @Test
    fun oneOperationActivatesAtMost32Effects() = runBlocking {
        // 「発動できないときは」（H-3、y2 契約 11.2 の1・13.2 の5）。ActivationBudgetTest と同じ盤面。
        assertTrue(HelpRules.PER_OPERATION.contains("合わせて32回まで"))
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        repeat(40) { a.hand += testSpell("小さな火$it", DamageAction(PlayerRef.OPPONENT, 1)).also { s -> s.ownerIndex = 0 } }
        val all = testSpell("全部発動", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.SPELL)), selection = SelectionMode.ALL))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(all, a))
        assertEquals(32, 8000 - b.life)
    }

    // ---- 「CPU と対戦する」（HelpCpu）：設定の「CPU の読み」と「CPUを鍛える」 ----

    /**
     * 設定の「CPU の読み」の3つの段（d2）：はやいは深く読まない。ふつう・じっくりはターンの山場の読みを持ち、どの段もいつも読む深さ
     * （d1 の CpuDepth）は使わない。名前は設定の選択肢と同じ。
     */
    @Test
    fun theReadingLevelsReadWhatTheirValuesSay() {
        org.junit.Assert.assertNull(CpuReading.FAST.applyTo().focus.turning)
        assertNotNull(CpuReading.NORMAL.applyTo().focus.turning)
        assertNotNull(CpuReading.BATTLE.applyTo().focus.turning)
        for (r in CpuReading.entries) {
            assertEquals(r.name, 0, r.applyTo().depth.plies)
            assertEquals(r.label, r.shortLabel)
        }
    }

    /**
     * 遊び方の「CPU の読み」の文（[HelpCpu.READING_WHERE]・[HelpCpu.READING_FAST]・[HelpCpu.READING_NORMAL]・[HelpCpu.READING_DEEP]）
     * は、段の読みの組み立て（game/CpuProduct.kt の READING_FAST・READING_NORMAL・READING_DEEP）がすることのとおり。手強さの文
     * （[HelpCpu.READING_EFFECT] と、じっくりの「少しだけ手強く」）は測った値（d2 の覚え書き）なので、ここでは約束しすぎない言い方だけを見る。
     */
    @Test
    fun theReadingSentencesSayWhatEachLevelReads() {
        // 「設定の「CPU の読み」で、「はやい」「ふつう」「じっくり」から選ぶ（はじめは「ふつう」）。次に始める AI との対戦から変わる」。
        val where = HelpCpu.READING_WHERE
        val at = CpuReading.entries.map { where.indexOf("「${it.shortLabel}」") }
        assertTrue("every level, in the settings' order: $where", at.all { it >= 0 } && at == at.sorted())
        for (r in CpuReading.entries) assertEquals(r.label, r.shortLabel)
        assertTrue(where, where.contains("はじめは「${AppSettings().cpuReading.shortLabel}」"))
        assertEquals(CpuReading.NORMAL, AppSettings().cpuReading)
        assertTrue(where, where.contains("次に始める AI との対戦から変わる"))

        // 「「はやい」の CPU は、先を読まずに、どの手もすぐに決める」：山場の読みも、いつも読む深さも無い（製品の CPU そのもの）。
        val fast = CpuReading.FAST.plan
        assertTrue(HelpCpu.READING_FAST, HelpCpu.READING_FAST.contains("「${CpuReading.FAST.shortLabel}」の CPU は、先を読まずに"))
        assertNull(fast.turning)
        assertEquals(0, fast.depth.plies)
        assertEquals(CpuProduct.compose(CpuTuning.NEUTRAL), CpuProduct.compose(CpuReading.FAST.applyTo()))

        // 「「ふつう」の CPU は、ふだんの手はすぐに決め、どの手がよいか迷うところ（山場）だけ、そのターンの終わりまで先を読んでから
        // 決める。カードを出す・発動する・攻撃する、のどれでも同じ」。
        val normal = CpuReading.NORMAL.plan
        val n = normal.turning!!
        assertTrue(HelpCpu.READING_NORMAL.contains("「${CpuReading.NORMAL.shortLabel}」の CPU は、ふだんの手はすぐに決め"))
        assertTrue(HelpCpu.READING_NORMAL.contains("迷うところ（山場）だけ"))
        assertTrue(HelpCpu.READING_NORMAL.contains("そのターンの終わりまで先を読んでから決める"))
        assertTrue(HelpCpu.READING_NORMAL.contains("カードを出す・発動する・攻撃する、のどれでも同じ"))
        assertEquals("only the close decisions (no always-read sign)", setOf(TurningSign.CLOSE), n.signs)
        assertEquals("to the end of the own turn", 1, n.depth.plies)
        assertTrue("main-phase moves (play, set, activate) are read", n.depth.main)
        assertTrue("attacks are read", n.depth.battle)
        assertEquals("no always-on reading", 0, normal.depth.plies)

        // 「「じっくり」の CPU は、同じ山場を、そのあとに出すカードや発動まで試しながら読む。「ふつう」より少しだけ手強く、CPU の番が
        // 長くなることがある」：同じ印・同じ差の幅で、読みの中の CPU が最初の手のあとの判断でも手を試す（ふつうの読みは試さない：
        // 最初の手のあとは攻撃と伏せだけ）。上限は、ふつうより大きい。
        val deep = CpuReading.BATTLE.plan
        val d = deep.turning!!
        assertTrue(HelpCpu.READING_DEEP.contains("「${CpuReading.BATTLE.shortLabel}」の CPU は、同じ山場を、そのあとに出すカードや発動まで試しながら読む"))
        assertEquals("the same turning points", n.signs, d.signs)
        assertEquals("the same turning points", n.closeMargin, d.closeMargin, 0.0)
        assertEquals("to the end of the own turn", 1, d.depth.plies)
        assertTrue(d.depth.main && d.depth.battle)
        assertEquals("the normal reading tries no main-phase move after the first one", 0, n.depth.policySims)
        assertTrue("the deep reading tries moves after the first one", d.depth.policySims >= 2)
        assertEquals("no always-on reading", 0, deep.depth.plies)
        assertTrue(HelpCpu.READING_DEEP.contains("CPU の番が長くなることがある"))
        assertTrue("the deep level may read more", d.depth.decisionWork > n.depth.decisionWork && d.depth.turnWork > n.depth.turnWork)
        assertTrue("the deep level may read more", d.depth.decisionSims > n.depth.decisionSims && d.depth.turnSims > n.depth.turnSims)

        // 強くなるとは約束しすぎない：じっくりは「少しだけ」、ふつうとはやいの差がほとんど出ないデッキもある、と言う。
        assertTrue(HelpCpu.READING_DEEP.contains("少しだけ手強く"))
        assertTrue(HelpCpu.READING_EFFECT.contains("「${CpuReading.NORMAL.shortLabel}」は「${CpuReading.FAST.shortLabel}」より手強い"))
        assertTrue(HelpCpu.READING_EFFECT.contains("ほとんど変わらない"))
    }

    /**
     * 「読む量には上限があり、届いたときは、読まずに決めた手を打つ。どの読みでも、CPU はあなたの伏せカードや手札の中身を見ていない」：
     * 読む段には、1つの判断と1ターンの、状態の読みの数と「もしも」の数の上限がある（固いことは CpuReadingPlansTest が重い盤面で
     * 確かめる）。読みがすぐ上限に届くようにすると（1ターンに状態の読み1回）、読みはどれも打ち切られ、はやいと同じ対戦になる。
     * 何本かを読み終えてから上限に届く読みは、次の試し（[aReadingThatReachesItsLimitAfterSomeLinesStillPlaysTheMoveDecidedWithoutReading]）。
     * どの段でも、知ってよいことは K0（相手の伏せたカード・手札は中身の無い代わり。CpuFairnessSwapTest がどの段でも確かめる）。
     */
    @Test
    fun aReadingThatReachesItsLimitPlaysTheMoveDecidedWithoutReading() {
        assertTrue(HelpCpu.READING_LIMIT.contains("読む量には上限があり、届いたときは、読まずに決めた手を打つ"))
        assertTrue(HelpCpu.READING_LIMIT.contains("どの読みでも、CPU はあなたの伏せカードや手札の中身を見ていない"))
        for (r in CpuReading.entries) {
            val composed = CpuProduct.compose(r.applyTo())
            assertEquals(r.name, CpuKnowledgeLevel.K0, composed.knowledge.level)
            val t = r.plan.turning ?: continue
            assertTrue(r.name, t.depth.decisionWork < Long.MAX_VALUE && t.depth.turnWork < Long.MAX_VALUE)
            assertTrue(r.name, t.depth.decisionSims < Int.MAX_VALUE && t.depth.turnSims < Int.MAX_VALUE)
        }
        val games = 2
        for ((pool, seed) in listOf("beatdown" to 93_100_001L, "starter" to 93_100_101L)) {
            val fast = selfPlay(CpuProduct.compose(CpuReading.FAST.applyTo()), games, pool, seed)
            for (r in listOf(CpuReading.NORMAL, CpuReading.BATTLE)) {
                val cut = r.plan.withTurnWork(1L)
                val played = selfPlay(CpuProduct.compose(cut.applyTo(CpuTuning.NEUTRAL)), games, pool, seed)
                assertTrue("$pool $r: some turning points were read", played.read > 0)
                assertEquals("$pool $r: every reading stopped at the limit", played.read, played.stopped)
                assertEquals("$pool $r: a reading stopped at the limit changed a game", fast.digests, played.digests)
            }
        }
    }

    /**
     * 同じ文の、読みの途中で上限に届くとき（上の試しは、どの読みも最初の1本で打ち切る：読み終えた分が無い）。何本かを読み終えてから
     * 上限に届いた判断も、読み終えた分を使わず、読まずに決めた手（はやいの手）を打つ。盤面は迷う攻撃で、ふつうもじっくりも読み、
     * 読めば勝つ（[wallDuel]）。勝つ読みは最後の読みではないので、勝つ読みを読み終えてから上限に届く上限がある。1つの判断の
     * 「もしも」の上限を、読み切るのに要る数より少ないどの数にしても、はやいと同じ対戦になる。
     * メインフェイズの判断が途中で上限に届くときは、CpuDepthTest の「an exhausted budget falls back to today's move」が確かめる。
     */
    @Test
    fun aReadingThatReachesItsLimitAfterSomeLinesStillPlaysTheMoveDecidedWithoutReading() {
        val today = wallDuel()
        today.cpuTurn(CpuReading.FAST.applyTo())
        assertTrue("the cpu that does not read was expected to miss the kill\n${today.log()}", today.state.players[0].life > 0)
        for (r in listOf(CpuReading.NORMAL, CpuReading.BATTLE)) {
            val full = wallDuel()
            val read = full.cpuTurn(r.applyTo()).deepStats
            assertTrue("$r: the reading cpu was expected to win\n${full.log()}", full.state.players[0].life <= 0)
            // 最初に読んだ判断（最初の攻撃）が読み切るのに使った「もしも」の数：読まずに終える線・3つの攻撃の線と、読みの中の CPU の分。
            val needed = read.simsPerDecision.first()
            assertTrue("$r: the first reading used $needed what-ifs", needed >= 4)
            val t = r.plan.turning!!
            for (cap in 1 until needed) {
                val cut = r.plan.copy(turning = t.copy(depth = t.depth.copy(decisionSims = cap)))
                val p = wallDuel()
                val stats = p.cpuTurn(cut.applyTo(CpuTuning.NEUTRAL)).deepStats
                assertEquals("$r cap $cap: the first reading reached its cap", cap, stats.simsPerDecision.first())
                assertEquals("$r cap $cap: a reading stopped at its cap changed the game\n${p.log()}", today.state.log.toList(), p.state.log.toList())
            }
        }
    }

    private class WallDuel(val state: GameState, val engine: GameEngine) {
        fun cpuTurn(t: CpuTuning): AiController = AiController(engine, 1, tuning = t).also { runBlocking { it.playTurn() } }
        fun log(): String = state.log.takeLast(20).joinToString("\n  ")
    }

    /**
     * 迷う攻撃の盤面（CpuDepthTest の「2回の攻撃で勝つには、先に弱いほうで壁を倒す」に、壁を倒せない3体目を足したもの）。相手（人）の
     * ライフ 2600、守備表示の壁（守備 1000）。CPU は攻撃力 1600・1100・1000。1100 で壁を倒せば、1600 と 1000 の直接攻撃で勝つ。
     * 読まない CPU は、壁を倒す2つの攻撃の値が同じなので先に並んだ 1600 で倒し、1100 と 1000 では 500 残す。1000 の攻撃は壁を倒せない
     * （値がいちばん低い）ので、読みの最後に読まれる。製品の決まりは載せずに打つ（このターンに勝てるかの確かめも、この勝ちを見つける）。
     * カードの id は毎回同じ（CPU は id の順にカードを読む）。
     */
    private fun wallDuel(): WallDuel {
        var n = 0
        fun monster(name: String, atk: Int, def: Int, owner: Int) =
            CardInstance("wall-${n++}", CardDef(id = "wall-def-${n++}", name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = def))
                .also { it.ownerIndex = owner }
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), library.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        state.players.forEach { p -> repeat(6) { p.deck += monster("山札${p.index}-$it", 100, 100, p.index) } }
        fun put(owner: PlayerState, m: CardInstance, position: Position) {
            owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
            engine.applyPosition(m, position)
            m.summonedOnTurn = 2
        }
        val you = state.players[0]
        val cpu = state.players[1]
        you.life = 2600
        put(you, monster("壁", 0, 1000, 0), Position.DEFENSE)
        put(cpu, monster("強い剣士", 1600, 1000, 1), Position.ATTACK)
        put(cpu, monster("弱い剣士", 1100, 1000, 1), Position.ATTACK)
        put(cpu, monster("見習い", 1000, 1000, 1), Position.ATTACK)
        return WallDuel(state, engine)
    }

    private class Played(val digests: List<Long>, val read: Long, val stopped: Long)

    /** 席 0 を [t]、席 1 を製品の CPU（はやい）にした [games] 局（[pool]、種 [seedBase] から）のログの要約と、席 0 の読み。 */
    private fun selfPlay(t: CpuTuning, games: Int, pool: String, seedBase: Long): Played {
        val lib = DeepLibraries.byName(pool)
        val other = CpuProduct.compose(CpuTuning.NEUTRAL)
        val digests = ArrayList<Long>()
        var read = 0L
        var stopped = 0L
        for (g in 0 until games) {
            var made: AiController? = null
            val f0 = SeatFactory { engine, state, seat, _ ->
                val c = AiController(engine, seat, tuning = t).also { made = it }
                SelfPlaySeat(c, AiInteraction(state, seat, t))
            }
            val f1 = SeatFactory { engine, state, seat, _ -> SelfPlaySeat(AiController(engine, seat, tuning = other), AiInteraction(state, seat, other)) }
            val duel = SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g / 2) % 2], seedBase + g, g % 2)
            digests += CpuSelfPlay.play(duel, f0, f1, null).digest
            read += made?.deepStats?.decisions ?: 0L
            stopped += made?.deepStats?.exhausted ?: 0L
        }
        return Played(digests, read, stopped)
    }

    /**
     * 「CPU は、自分の番のはじめに、…勝てる手順を探し、見つけたら、そうする（見つけられないこともある）。あなたの伏せカードで止め
     * られることもある」：このターンに勝てるかの確かめ（[CpuProduct.LETHAL]）は、どの段の CPU にも載り、1ターンに試す手順の数と
     * 手間に上限がある。盤面で本当にそうすることは、CpuLethalTest の「two-hit board」がどの段でも確かめる。
     */
    @Test
    fun theWinThisTurnCheckIsOnAtEveryLevel() {
        assertTrue(HelpCpu.WIN_NOW.contains("自分の番のはじめに"))
        assertTrue(HelpCpu.WIN_NOW.contains("どの読みでも（「${CpuReading.FAST.shortLabel}」でも）"))
        assertTrue(HelpCpu.WIN_NOW.contains("勝てる手順だけは探し、見つけたら、そうする（見つけられないこともある）"))
        assertTrue(HelpCpu.WIN_NOW.contains("あなたの伏せカードで止められることもある"))
        val rule = CpuProduct.LETHAL
        assertNotNull("the check is on in the product", rule)
        assertTrue(rule!!.cap >= 1 && rule.work < Long.MAX_VALUE)
        for (r in CpuReading.entries) assertEquals(r.name, rule, CpuProduct.compose(r.applyTo()).lethal)
    }

    @Test
    fun aTrainedCpuIsUsedOnlyWhenTheCheckSaysStrongerUnlessThePlayerChooses() {
        // 「使うのは「強くなった」と出たときだけ。スイッチで、自分で決めることもできる」。
        assertTrue(HelpCpu.TRAIN_USE.contains("「強くなった」と出たときだけ"))
        assertTrue(HelpCpu.TRAIN_USE.contains("「${TrainWords.USE_SWITCH}」"))
        val card = library.cards.first { !it.isToken }
        val model = TrainedModel(cards = listOf(TrainedCard(card.id, CpuCardPrint.of(card), field = 50.0)))
        fun file(verdict: CheckVerdict?, use: UseChoice? = null) = CpuTrainingFile(play = CheckedModel(model, verdict = verdict), use = use)
        assertTrue(file(CheckVerdict.STRONGER).useTrained)
        assertFalse(file(CheckVerdict.NO_DIFFERENCE).useTrained)
        assertFalse(file(CheckVerdict.WEAKER).useTrained)
        assertFalse("まだ分からないうちは使わない", file(null).useTrained)
        assertTrue(file(CheckVerdict.WEAKER, UseChoice(true, model.key)).useTrained)
        assertFalse(file(CheckVerdict.STRONGER, UseChoice(false, model.key)).useTrained)
        // 使うときは、覚えたカードの値が対戦の CPU に渡る。使わないときは、いまの CPU のまま（何も渡らない）。
        assertEquals(setOf(card.id), CpuTraining.tuningFor(library, file(CheckVerdict.STRONGER))!!.cards.keys)
        assertEquals(null, CpuTraining.tuningFor(library, file(CheckVerdict.NO_DIFFERENCE)))
        // 結果の3つの言い方は、画面と同じ。
        for (v in listOf(TrainVerdict.STRONGER, TrainVerdict.SAME, TrainVerdict.WEAKER)) assertTrue(HelpCpu.TRAIN_CHECK.contains("「${v.word}」"))
        assertTrue(HelpCpu.TRAIN_SMALL.contains("少しだけ") && HelpCpu.TRAIN_SMALL.contains("弱くなることもある"))
    }

    @Test
    fun theTrainingTimeInTheHelpIsTheOneOffered() {
        // 「1回に15〜60分かかる」：初めて鍛えるときに選べる時間のとおり。
        val offered = offeredMinutes(CpuTraining.summary(library, CpuTrainingFile()))
        assertTrue(HelpCpu.TRAIN_TIME, HelpCpu.TRAIN_TIME.contains("1回に${offered.first()}〜${offered.last()}分かかる"))
        // 画面を消しても止まる・確かめの途中で止めると数えない、も先に言う。
        assertTrue(HelpCpu.TRAIN_TIME, HelpCpu.TRAIN_TIME.contains("画面を消したり") && HelpCpu.TRAIN_TIME.contains("止まる"))
        assertTrue(HelpCpu.TRAIN_CHECK, HelpCpu.TRAIN_CHECK.contains("途中で止めると、その確かめは数えない"))
    }

    @Test
    fun theLearnedValueOfACardEditedAfterTrainingIsNotUsed() {
        // 「鍛えたあとで直した・消したカードについて、覚えたことは使わない」。
        assertTrue(HelpCpu.TRAIN_EDITED.contains("直した・消したカードについて、覚えたことは使わない"))
        val (kept, edited, deleted) = library.cards.filter { !it.isToken }.take(3)
        val model = TrainedModel(cards = listOf(kept, edited, deleted).map { TrainedCard(it.id, CpuCardPrint.of(it), field = 50.0) })
        assertEquals(0, model.tuningFor(library).second)
        val changed = library.copy(cards = library.cards.filter { it.id != deleted.id }.map { if (it.id == edited.id) it.copy(atk = it.atk + 100) else it })
        val (tuning, dropped) = model.tuningFor(changed)
        assertEquals(setOf(kept.id), tuning.cards.keys)
        assertEquals(2, dropped)
        // 絵や解説文を変えただけなら、覚えた値はそのまま使う（効果は変わっていない）。
        val repainted = library.copy(cards = library.cards.map { if (it.id == edited.id) it.copy(flavor = "新しい解説") else it })
        assertEquals(0, model.tuningFor(repainted).second)
    }
}
