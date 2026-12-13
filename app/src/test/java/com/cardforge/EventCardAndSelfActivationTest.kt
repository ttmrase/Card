package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * b11 の2つの注意（model/CardEngineRules.kt）を、本物のエンジンで確かめる。
 *
 * - [IssueCode.EVENT_CARD_OUTSIDE_TRIGGER]：「その出来事の〜」を、出来事で誘発しない効果で使う（レビュー b5 の F5-9 のあと、
 *   応答に誘発の出来事は見えない）。自分で発動したときは指すカードが無い。必ず数える処理・払えないコスト・満たされない【条件】
 *   なら、その効果は自分では発動できない。ほかのカードの誘発が「カードを発動する」で発動すると指すカードがあるので、添え書き。
 * - [IssueCode.ACTIVATE_SELF]：「このカードを発動する」。処理している最中のカードは、もう一度は発動できないので、何もしない。
 *   ほかに発動の道が無く、必ず数える処理なら、効果ごと発動できない。
 *
 * どれも、注意が出るカードがエンジンで本当にそうなることと、いちばん近い働く書き方に注意が出ないことを、組で見る。
 */
class EventCardAndSelfActivationTest {

    private val master = MasterData()

    private fun issues(card: CardDef, vararg others: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card) + others))

    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun one(
        vararg actions: Action,
        mode: ActivationMode = ActivationMode.OPTIONAL,
        costs: List<Cost> = emptyList(),
        conditions: List<Condition> = emptyList(),
        optionalSteps: List<Int> = emptyList(),
        quick: Boolean = false
    ) = EffectClause(
        mode = mode, costs = costs, conditions = conditions, actions = actions.toList(), optionalSteps = optionalSteps, quick = quick
    )

    private fun effect(vararg clauses: EffectClause) = EffectText(clauses = clauses.toList())

    private fun inst(def: CardDef, owner: Int = 0) = CardInstance(newId(), def).also { it.ownerIndex = owner }

    private fun plain(name: String, owner: Int = 0) = inst(monsterDef(name), owner)

    private val eventCard = CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.EVENT_CARD)
    private val sourceCard = CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.SOURCE_CARD)
    private val self = CardScope(selfOnly = true)

    /** 1つだけの注意を返す（場所・保存を止めない・効果ごととは言わない・直し方がある）。 */
    private fun single(found: List<CardIssue>, target: IssueTarget): CardIssue {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one issue at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse("a warning must not block saving", issue!!.blocksSaving)
        assertFalse("never effectNeverRuns: another card can still activate it: ${issue.text}", issue.effectNeverRuns)
        assertTrue("says what to change: ${issue.message}", issue.message.endsWith("ください。"))
        return issue
    }

    private fun deck(p: PlayerState, n: Int = 5) {
        p.deck += List(n) { plain("${p.name}の山札$it", p.index) }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 「その出来事の〜」：注意が出て、自分では発動できない
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an ignition effect that destroys the event card is warned and can never be activated by its owner`() = runBlocking {
        val def = monsterDef("出来事を壊す兵", effect(one(DestroyAction(eventCard))))
        val issue = single(coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertFalse(issue.neverWorks)
        assertTrue(issue.message, issue.message.startsWith("「その出来事の対象になったカード」は、出来事で誘発する効果（「〜した場合」）の中でだけ指せます。"))
        assertTrue(issue.message, issue.message.contains("この効果は自分では発動できません。"))
        assertEquals(setOf(0), ownActivationBlocks(def).eventCard)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def).also { a.monsterZones[0] = it }
        b.monsterZones[0] = plain("Bの兵", 1)
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertTrue(b.monsterZones[0] != null)
    }

    @Test
    fun `a quick effect on the event's other card is warned, never offered as a response and not activatable`() = runBlocking {
        val def = monsterDef("割り込む兵", effect(one(DestroyAction(sourceCard), quick = true)))
        val issue = single(coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(issue.message, issue.message.startsWith("「その出来事の相手側のカード」は"))
        // 隣：相手のモンスターを選んで破壊する誘発即時の効果は、応答に並ぶ（見張りが応答を見ていることの確かめ）。
        val near = monsterDef("割り込む隣", effect(one(DestroyAction(CardScope(who = PlayerRef.OPPONENT, count = 1)), quick = true)))
        assertTrue(coded(near, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).isEmpty())

        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        deck(a); deck(b)
        val warned = inst(def, 1).also { b.monsterZones[0] = it; it.summonedOnTurn = 1 }
        val other = inst(near, 1).also { b.monsterZones[1] = it; it.summonedOnTurn = 1 }
        assertFalse(engine.isActivatable(warned, b))
        // A がモンスターを召喚し、その誘発（100ダメージ）が発動する。B に応答の問い合わせが出る。
        val s = inst(monsterDef("召喚で焼く", effect(one(DamageAction(PlayerRef.OPPONENT, 100), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, selfOnly = true)))))).also { a.hand += it }
        engine.normalSummon(s, a, false)
        val offered = ui.of(PromptPurpose.RESPONSE).filter { it.playerIndex == 1 }.flatMap { it.candidates }
        assertTrue("the near quick effect is offered: ${offered.map { it.card.name }}", offered.any { it === other })
        assertTrue("the warned one is not: ${offered.map { it.card.name }}", offered.none { it === warned })
        assertTrue(a.monsterZones.any { it === s })
    }

    @Test
    fun `a spell's on-activation effect on the event card is warned and the card cannot be activated`() = runBlocking {
        val def = spellDef("出来事を払う術", effect(one(DestroyAction(eventCard), mode = ActivationMode.ON_ACTIVATION)))
        val issue = single(coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(issue.message, issue.message.contains("カードを自分で発動しても、この効果は処理されません。"))
        assertEquals(setOf(ACTIVATE_SELF_CARD), ownActivationBlocks(def).eventCard)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(def).also { a.hand += it }
        state.players[1].monsterZones[0] = plain("Bの兵", 1)
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.canActivateCardItself(card, a))
        assertEquals(listOf(card), a.hand.toList())
    }

    @Test
    fun `costs and conditions that need the event card are warned and stop the owner's activation, their neighbours work`() = runBlocking {
        val draw = DrawAction(PlayerRef.SELF, 1)
        val blocking = listOf(
            "移す" to one(draw, costs = listOf(MoveCost(eventCard, MoveDestination.GRAVEYARD))) to EffectPart.COST,
            "見せる" to one(draw, costs = listOf(RevealCost(eventCard))) to EffectPart.COST,
            "数える" to one(draw, costs = listOf(CounterCost(eventCard, amount = 1))) to EffectPart.COST,
            "ある" to one(draw, conditions = listOf(CardExistsCondition(eventCard))) to EffectPart.CONDITION,
            "乗っている" to one(draw, conditions = listOf(CounterCondition(eventCard, cmp = Cmp.GE, value = 1))) to EffectPart.CONDITION,
            // 「〜したターン」は誘発ではない（出来事は起きていても、指すカードは無い）。
            "このターン" to one(DestroyAction(eventCard), conditions = listOf(
                EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.BOTH, window = EventWindow.THIS_TURN)
            )) to EffectPart.STEP
        )
        for ((pair, part) in blocking) {
            val (name, clause) = pair
            val def = monsterDef(name, effect(clause))
            val issue = single(coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(0, part, 0))
            val why = when (part) {
                EffectPart.COST -> "指すカードが無く、このコストは払えません。"
                EffectPart.CONDITION -> "指すカードが無く、この【条件】は満たされません。"
                else -> "指すカードがありません。"
            }
            assertTrue("$name: ${issue.message}", issue.message.contains(why + "そのため、この効果は自分では発動できません。"))
            assertEquals(name, setOf(0), ownActivationBlocks(def).eventCard)
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            deck(a)
            val card = inst(def).also { a.monsterZones[0] = it }
            // 出来事のカードがありそうな盤面：カウンターの乗ったモンスター、このターンの召喚。
            val summoned = plain("召喚された兵").also { a.hand += it }
            engine.normalSummon(summoned, a, false)
            summoned.counters["counter"] = 2
            assertFalse(name, engine.isActivatable(card, a))
            assertTrue(name, a.hand.isEmpty())
        }
        // 隣：「〜まで」のコスト、「無い」を求める【条件】、0個以下を求める【条件】は払える・いつも満たされる（発動できる）。
        val works = listOf(
            one(draw, costs = listOf(MoveCost(eventCard.copy(upTo = true), MoveDestination.GRAVEYARD))) to "指すカードがありません。",
            one(draw, conditions = listOf(CardExistsCondition(eventCard, negate = true))) to "この条件はいつも満たされます。",
            one(draw, conditions = listOf(CounterCondition(eventCard, cmp = Cmp.LE, value = 0))) to "この条件はいつも満たされます。"
        )
        for ((clause, says) in works) {
            val def = monsterDef("働く隣", effect(clause))
            val found = coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER)
            assertTrue(found.map { it.message }.toString(), found.single().message.contains(says) && !found.single().message.contains("発動できません"))
            assertEquals(emptySet<Int>(), ownActivationBlocks(def).eventCard)
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            deck(a)
            val card = inst(def).also { a.monsterZones[0] = it }
            assertTrue(clause.toString(), engine.activateCard(card, a))
            assertEquals(1, a.hand.size)
        }
    }

    @Test
    fun `an optional step on the event card and a level of the event card do nothing when the owner activates them`() = runBlocking {
        val def = monsterDef("ついでに壊す兵", effect(
            one(DrawAction(PlayerRef.SELF, 1), DestroyAction(eventCard), optionalSteps = listOf(1)),
            one(DamageAction(PlayerRef.OPPONENT, amountValue = LevelValue(LevelSource.EVENT_CARD, multiplier = 100)))
        ))
        val found = coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER)
        val step = single(found, IssueTarget.Clause(0, EffectPart.STEP, 1))
        assertTrue(step.message, step.message.contains("自分で発動したときは指すカードが無く、この処理は何もしません。"))
        val level = single(found, IssueTarget.Clause(1, EffectPart.STEP, 0))
        assertTrue(level.message, level.message.startsWith("「その出来事の対象になったモンスター」のレベルは") &&
            level.message.contains("そのレベルを0として数えます。"))
        assertEquals(emptySet<Int>(), ownActivationBlocks(def).eventCard)

        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        val victim = plain("Bの兵", 1).also { b.monsterZones[0] = it }
        assertTrue(engine.activateClauseForTest(card, 0, a))
        assertEquals(1, a.hand.size)
        assertTrue("nothing destroyed", b.monsterZones[0] === victim)
        assertTrue(engine.activateClauseForTest(card, 1, a))
        assertEquals(8000, b.life)
    }

    @Test
    fun `a continuous effect and a given effect on the event card are warned, and do nothing at rest`() = runBlocking {
        val def = monsterDef("出来事を支える兵", effect(
            one(ModifyStatAction(eventCard, StatKind.ATK, 500), mode = ActivationMode.CONTINUOUS),
            one(GrantEffectAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), one(DestroyAction(eventCard))),
                mode = ActivationMode.CONTINUOUS)
        ))
        val found = coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER)
        val cont = single(found, IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(cont.message, cont.message.contains("永続の効果は出来事を待たないので、ふだんは指すカードがありません。"))
        val given = single(found, IssueTarget.Clause(1, EffectPart.STEP, 0))
        assertTrue(given.inGrantedEffect)
        assertTrue(given.message, given.message.startsWith("与える効果の1つ目の処理：") && given.message.contains("与える効果は自分では発動できません。"))

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(def).also { a.monsterZones[0] = it }
        val mate = plain("味方").also { a.monsterZones[1] = it }
        state.players[1].monsterZones[0] = plain("Bの兵", 1)
        assertEquals(1000, engine.atkOf(card))
        assertEquals(1000, engine.atkOf(mate))
        // 与えられた効果は、受け取ったカードの効果の最後の番号。出来事が無いので発動できない。
        val givenIndex = engine.effectOf(mate)!!.clauses.size - 1
        assertTrue(givenIndex >= 0 && engine.effectOf(mate)!!.clauses[givenIndex].actions.single() is DestroyAction)
        assertFalse(givenIndex in engine.activatableClauses(mate, a))
    }

    @Test
    fun `a common cost on the event card is warned at the common cost and names the effects it stops`() = runBlocking {
        val def = monsterDef("共通の札", EffectText(
            costs = listOf(MoveCost(eventCard, MoveDestination.GRAVEYARD)),
            clauses = listOf(
                one(DrawAction(PlayerRef.SELF, 1)),
                one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.MANDATORY,
                    conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.BOTH)))
            )
        ))
        val issue = single(coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Common(EffectPart.COST, 0))
        assertTrue(issue.message, issue.message.contains("「〜した場合」の無い効果（①）では、指すカードがありません。このコストは払えないので、その効果は自分では発動できません。"))
        assertEquals(setOf(0), ownActivationBlocks(def).eventCard)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        assertFalse(0 in engine.activatableClauses(card, a))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 「その出来事の〜」：誘発する効果では注意が出ず、働く
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `triggered effects may name the event card and are not warned`() = runBlocking {
        val summoned = EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.OPPONENT)
        val triggers = listOf(
            "誘発" to effect(one(DestroyAction(eventCard), mode = ActivationMode.MANDATORY, conditions = listOf(summoned))),
            // 「または」の中の出来事も誘発（出来事のときだけ発動する：F3-7）。
            "または" to effect(one(DestroyAction(eventCard), mode = ActivationMode.MANDATORY,
                conditions = listOf(AnyOfCondition(listOf(summoned, LifeCondition(PlayerRef.SELF, Cmp.LE, 100)))))),
            // 共通の【条件】の出来事は、どの効果にも掛かる。
            "共通" to EffectText(conditions = listOf(summoned),
                clauses = listOf(one(DestroyAction(eventCard), mode = ActivationMode.MANDATORY)))
        )
        for ((name, e) in triggers) {
            val def = monsterDef(name, e)
            assertTrue(name, coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).isEmpty())
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            inst(def, 1).also { b.monsterZones[0] = it; it.summonedOnTurn = 1 }
            val s = plain("召喚される札").also { a.hand += it }
            engine.normalSummon(s, a, false)
            assertTrue("$name destroyed the summoned monster: ${state.log.takeLast(4)}", a.graveyard.any { it === s })
        }
        // 古いデータの timing（召喚されたとき）も誘発。「直前の効果で扱ったカード」は出来事ではない。
        val legacy = monsterDef("古い誘発", effect(EffectClause(timing = EffectTiming.ON_SUMMON, actions = listOf(DestroyAction(eventCard)))))
        assertTrue(coded(legacy, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).isEmpty())
        val handled = monsterDef("扱った札", effect(one(DestroyAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED)),
            DamageAction(PlayerRef.OPPONENT, amountValue = LevelValue(LevelSource.LAST_HANDLED, 100)))))
        assertTrue(coded(handled, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).isEmpty())
        // 【発動時】の効果に「〜した場合」があるものは、出来事を待つつもりの書き方。ここでは言わない。
        val waiting = spellDef("待つ罠", effect(one(DestroyAction(eventCard), mode = ActivationMode.ON_ACTIVATION,
            conditions = listOf(summoned))), CardKind.TRAP)
        assertTrue(coded(waiting, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).isEmpty())
    }

    /**
     * 注意が「決して働かない」と言わない理由：ほかのカードの誘発した効果が「カードを発動する」でこのカードを発動すると、エンジンは
     * その誘発の出来事を見せたまま処理する。このテストが落ちる（指すカードが無くなる）ようにエンジンが変わったら、
     * EVENT_CARD_OUTSIDE_TRIGGER を neverWorks = true にし、自分では発動できない効果に effectNeverRuns を付けられる。
     */
    @Test
    fun `a card activated by another card's triggered activate-card step still sees that trigger's event`() = runBlocking {
        val def = spellDef("出来事を払う術", effect(one(DestroyAction(eventCard), mode = ActivationMode.ON_ACTIVATION)))
        assertEquals(1, coded(def, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER).size)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        inst(monsterDef("呼び水", effect(one(
            ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)))),
            mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.BOTH))
        )))).also { a.monsterZones[0] = it; it.summonedOnTurn = 1 }
        val spell = inst(def).also { a.hand += it }
        assertFalse(engine.isActivatable(spell, a))
        val s = plain("召喚される札").also { a.hand += it }
        engine.normalSummon(s, a, false)
        assertTrue(a.graveyard.any { it === spell })
        assertTrue("the trigger's event card was destroyed: ${state.log.takeLast(5)}", a.graveyard.any { it === s })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 「このカードを発動する」
    // ---------------------------------------------------------------------------------------------------------------

    private fun activatedBy(state: GameState, card: CardInstance) =
        state.eventsThisTurn.filter { it.type == GameEventType.ACTIVATED && it.card === card && it.sourceCard === card }

    @Test
    fun `activating itself with no other way to be activated is warned and the effect can never be activated`() = runBlocking {
        val def = monsterDef("自分を呼ぶ兵", effect(one(DrawAction(PlayerRef.SELF, 1), ActivateCardAction(self))))
        val issue = single(coded(def, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(0, EffectPart.STEP, 1))
        assertTrue(issue.neverWorks)
        assertTrue(issue.message, issue.message.startsWith("自分自身を「カードを発動する」ことはできません"))
        assertTrue(issue.message, issue.message.contains("ほかに自分から発動できる効果も無いので、この効果は発動できません。"))
        assertEquals(setOf(0), ownActivationBlocks(def).selfActivation)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertEquals(0, a.hand.size)

        // 魔法の【発動時】：カードの発動ごとできない。
        val spell = spellDef("自分を唱える術", effect(one(ActivateCardAction(self), mode = ActivationMode.ON_ACTIVATION)))
        val spellIssue = single(coded(spell, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(spellIssue.message, spellIssue.message.contains("カードを発動しても、この効果は処理されません。"))
        assertEquals(setOf(ACTIVATE_SELF_CARD), ownActivationBlocks(spell).selfActivation)
        val s = inst(spell).also { a.hand += it }
        assertFalse(engine.isActivatable(s, a))
        assertFalse(engine.canActivateCardItself(s, a))
    }

    @Test
    fun `activating itself with another effect to use is warned, the effect can be activated and the step does nothing`() = runBlocking {
        val def = monsterDef("二つの顔", effect(
            one(ActivateCardAction(self)),
            one(DrawAction(PlayerRef.SELF, 1))
        ))
        val issue = single(coded(def, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(issue.message, issue.message.contains("この処理は何もしません。") && !issue.message.contains("発動できません。"))
        assertEquals(emptySet<Int>(), ownActivationBlocks(def).selfActivation)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        assertEquals(listOf(0, 1), engine.activatableClauses(card, a))
        assertTrue(engine.activateClauseForTest(card, 0, a))
        assertEquals("the draw effect was not activated by the step", 0, a.hand.size)
        assertEquals(listOf(0), a.activationsThisTurn.map { it.clauseIndex })
        assertTrue(activatedBy(state, card).isEmpty())
    }

    /**
     * レビュー b6 の W-1：①も②も「ドローし、このカードを発動する」。お互いを「ほかの発動の道」と数えると、どちらの注意も
     * 「この処理は何もしません」になるが、エンジンは「カードを発動する」の見積もりの中で同じカードをもう一度は見積もらないので、
     * どちらの効果も発動できない。②の「このカードを発動する」が「〜できる」なら、②は発動でき、①の道になる。
     */
    @Test
    fun `two effects that both activate the card itself are no way for each other and neither can be activated`() = runBlocking {
        fun twin() = one(DrawAction(PlayerRef.SELF, 1), ActivateCardAction(self))
        val def = monsterDef("鏡の双子", effect(twin(), twin()))
        for (index in 0..1) {
            val issue = single(coded(def, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(index, EffectPart.STEP, 1))
            assertTrue(issue.message, issue.message.contains("ほかに自分から発動できる効果も無いので、この効果は発動できません。"))
            assertTrue(issue.neverWorks)
        }
        assertEquals(setOf(0, 1), ownActivationBlocks(def).selfActivation)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        assertFalse(engine.isActivatable(card, a))
        assertEquals(emptyList<Int>(), engine.activatableClauses(card, a))

        // ②の「このカードを発動する」は「〜できる」：②は発動でき、①の道になる。①の注意は「この処理は何もしません」。
        val mixed = monsterDef("鏡の片割れ", effect(twin(), one(DrawAction(PlayerRef.SELF, 1), ActivateCardAction(self), optionalSteps = listOf(1))))
        val first = single(coded(mixed, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(0, EffectPart.STEP, 1))
        assertTrue(first.message, first.message.contains("この処理は何もしません。") && !first.message.contains("発動できません。"))
        assertEquals(emptySet<Int>(), ownActivationBlocks(mixed).selfActivation)
        val other = inst(mixed).also { a.monsterZones[1] = it }
        assertEquals(listOf(0, 1), engine.activatableClauses(other, a))
    }

    @Test
    fun `a triggered, an optional, a branch and a given self-activation step are warned and never activate the card`() = runBlocking {
        val summonedSelf = EventCondition(GameEventType.NORMAL_SUMMONED, selfOnly = true)
        val def = monsterDef("呼び返す兵", effect(
            one(ActivateCardAction(self), mode = ActivationMode.MANDATORY, conditions = listOf(summonedSelf)),
            one(DrawAction(PlayerRef.SELF, 1)),
            one(RecoverAction(PlayerRef.SELF, 100), ActivateCardAction(self), optionalSteps = listOf(1)),
            EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 200)),
                branches = listOf(EffectBranch(conditions = emptyList(), actions = listOf(ActivateCardAction(self)))))
        ))
        val found = coded(def, IssueCode.ACTIVATE_SELF)
        listOf(IssueTarget.Clause(0, EffectPart.STEP, 0), IssueTarget.Clause(2, EffectPart.STEP, 1), IssueTarget.Clause(3, EffectPart.STEP, 0, 0))
            .forEach { t -> assertTrue(t.label, single(found, t).message.contains("この処理は何もしません。")) }

        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.hand += it }
        engine.normalSummon(card, a, false)
        assertEquals("the trigger fired", 1, a.activationsThisTurn.count { it.clauseIndex == 0 })
        assertEquals("the step activated nothing", 0, a.activationsThisTurn.count { it.clauseIndex != 0 })
        assertTrue(engine.activateClauseForTest(card, 2, a))
        assertTrue(engine.activateClauseForTest(card, 3, a))
        assertEquals(8300, a.life)
        assertEquals(listOf(0, 2, 3), a.activationsThisTurn.map { it.clauseIndex })
        assertTrue(activatedBy(state, card).isEmpty())

        // 与える効果の「このカード」は受け取ったカード。受け取ったカードも、処理の最中なので発動しない。
        val giver = monsterDef("与える兵", effect(one(
            GrantEffectAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL, excludeSelf = true),
                one(RecoverAction(PlayerRef.SELF, 100), ActivateCardAction(self))),
            mode = ActivationMode.CONTINUOUS
        )))
        val given = single(coded(giver, IssueCode.ACTIVATE_SELF), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(given.inGrantedEffect)
        assertTrue(given.message, given.message.startsWith("与える効果の2つ目の処理：") && given.message.contains("この処理は何もしません。"))
        val (state2, engine2) = scriptedGame(Scripted())
        val p = state2.players[0]
        inst(giver).also { p.monsterZones[0] = it }
        val receiver = inst(monsterDef("受け取る兵", effect(one(DrawAction(PlayerRef.SELF, 1))))).also { p.monsterZones[1] = it }
        deck(p)
        val givenIndex = engine2.effectOf(receiver)!!.clauses.size - 1
        assertEquals(1, givenIndex)
        assertTrue(engine2.activateClauseForTest(receiver, givenIndex, p))
        assertEquals(8100, p.life)
        assertEquals(0, p.hand.size)
        assertEquals(listOf(1), p.activationsThisTurn.map { it.clauseIndex })
        assertTrue(activatedBy(state2, receiver).isEmpty())
    }

    @Test
    fun `activating another card from the graveyard is not warned and works`() = runBlocking {
        val def = monsterDef("呼び起こす兵", effect(one(ActivateCardAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.SPELL)))
        ))))
        assertTrue(coded(def, IssueCode.ACTIVATE_SELF).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        deck(a)
        val card = inst(def).also { a.monsterZones[0] = it }
        val spell = inst(spellDef("墓地の恵み", effect(one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.ON_ACTIVATION)))).also { a.graveyard += it }
        assertTrue(engine.activateCard(card, a))
        assertEquals(1, a.hand.size)
        assertTrue(a.graveyard.any { it === spell })
        assertEquals(1, state.eventsThisTurn.count { it.type == GameEventType.ACTIVATED && it.card === spell && it.sourceCard === card })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 決着がつくダメージ（b5 の F6-1 からのエンジン：見積もりは、ライフが0になる手順で止まり、残りを見ない）
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a damage step before an impossible step can end the duel first, so the effect is not called never-activatable`() = runBlocking {
        val burn = DamageAction(PlayerRef.OPPONENT, 500)
        val graveStat = ModifyStatAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, count = 1), StatKind.ATK, 100)
        val before = listOf(
            // b9 の注意（場の外への攻撃力の変化）、b11 の2つ。
            Triple("焼いて墓地を強める", effect(one(burn, graveStat)), IssueCode.OFF_FIELD_TARGET),
            Triple("焼いて出来事を壊す", effect(one(burn, DestroyAction(eventCard))), IssueCode.EVENT_CARD_OUTSIDE_TRIGGER),
            Triple("焼いて自分を呼ぶ", effect(one(burn, ActivateCardAction(self))), IssueCode.ACTIVATE_SELF)
        )
        for ((name, e, code) in before) {
            val def = monsterDef(name, e)
            val issue = single(issues(def).filter { it.code == code }, IssueTarget.Clause(0, EffectPart.STEP, 1))
            assertFalse("$name: ${issue.message}", issue.message.contains("発動できません。"))
            assertEquals(name, emptySet<Int>(), ownActivationBlocks(def).eventCard + ownActivationBlocks(def).selfActivation)
            // 相手のライフが500以下なら、ダメージで決着がつくので発動できる（発動すると勝つ）。
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.graveyard += plain("Bの墓地", 1)
            val card = inst(def).also { a.monsterZones[0] = it }
            assertFalse("$name at 8000", engine.isActivatable(card, a))
            b.life = 500
            assertTrue("$name at 500", engine.isActivatable(card, a))
            assertTrue(engine.activateCard(card, a))
            assertTrue(state.finished)
        }
        // 後ろのダメージは見積もりを止めない：これまでどおり、決して発動できない。
        val after = monsterDef("壊して焼く", effect(one(DestroyAction(eventCard), burn)))
        assertTrue(single(coded(after, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(0, EffectPart.STEP, 0))
            .message.contains("この効果は自分では発動できません。"))
        val (state, engine) = scriptedGame(Scripted())
        state.players[1].life = 500
        val card = inst(after).also { state.players[0].monsterZones[0] = it }
        assertFalse(engine.isActivatable(card, state.players[0]))

        // 魔法：手札から発動するとカードの発動になり、先に【発動時】の効果（ダメージ）を処理する。
        val spell = spellDef("焼いてから壊す術", effect(one(burn, mode = ActivationMode.ON_ACTIVATION), one(DestroyAction(eventCard))))
        val spellIssue = single(coded(spell, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER), IssueTarget.Clause(1, EffectPart.STEP, 0))
        assertFalse(spellIssue.message, spellIssue.message.contains("発動できません。"))
        val (state2, engine2) = scriptedGame(Scripted())
        val a2 = state2.players[0]
        val s = inst(spell).also { a2.hand += it }
        assertFalse(1 in engine2.activatableClauses(s, a2))
        state2.players[1].life = 500
        assertTrue(1 in engine2.activatableClauses(s, a2))
    }

    @Test
    fun `starter and golden library cards get neither warning`() {
        val seed = DefaultData.seed()
        val golden = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(Library.serializer(), javaClass.classLoader!!.getResource("library-golden.json")!!.readText())
        for (lib in listOf(seed, golden)) {
            lib.cards.forEach { card ->
                val found = validateCard(card, lib.master, lib)
                    .filter { it.code == IssueCode.EVENT_CARD_OUTSIDE_TRIGGER || it.code == IssueCode.ACTIVATE_SELF }
                assertTrue("${card.name}: ${found.map { it.text }}", found.isEmpty())
            }
        }
    }
}
