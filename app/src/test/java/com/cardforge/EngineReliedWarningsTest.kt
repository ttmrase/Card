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
 * エンジンの最近の決まり（レビュー b4 の修正）を前提にした注意（model/CardEngineRelied.kt）を、本物のエンジンで確かめる。
 *
 * 1つの決まりにつき少なくとも2つ：注意が出るカードは、エンジンで本当にそうなる（続けて誘発する・発動できない・何も
 * 起きない）。いちばん近い、働く書き方のカードには、その注意が出ず、エンジンで働く。注意は保存を止めない。
 */
class EngineReliedWarningsTest {

    private val master = MasterData()

    private fun issues(card: CardDef, vararg others: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card) + others))

    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null, atk: Int = 1000) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun one(
        vararg actions: Action,
        mode: ActivationMode = ActivationMode.OPTIONAL,
        costs: List<Cost> = emptyList(),
        conditions: List<Condition> = emptyList(),
        locations: List<ActivationLocation> = emptyList(),
        limits: List<UsageLimit> = emptyList(),
        optionalSteps: List<Int> = emptyList(),
        quick: Boolean = false
    ) = EffectClause(
        mode = mode, costs = costs, conditions = conditions, locations = locations, actions = actions.toList(),
        limits = limits, optionalSteps = optionalSteps, quick = quick
    )

    private fun effect(vararg clauses: EffectClause) = EffectText(clauses = clauses.toList())

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    private fun plain(name: String, atk: Int = 1000) = inst(monsterDef(name, atk = atk))

    private fun activations(player: PlayerState, card: CardInstance, clause: Int = 0) =
        player.activationsThisTurn.count { it.instanceUid == card.uid && it.clauseIndex == clause }

    private fun assertWarns(found: List<CardIssue>, target: IssueTarget, effectNeverRuns: Boolean): CardIssue {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one issue at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse("the warning must not block saving", issue!!.blocksSaving)
        assertEquals("effectNeverRuns of ${issue.text}", effectNeverRuns, issue.effectNeverRuns)
        assertTrue("message says what to change: ${issue.message}", issue.message.contains("ください"))
        assertTrue("message ends with a full stop: ${issue.message}", issue.message.endsWith("。"))
        return issue
    }

    private val oncePerTurn = listOf(UsageLimit(LimitScope.THIS_CARD, 1))

    // ---------------------------------------------------------------------------------------------------------------
    // F3-6 自分の処理にまた誘発する【強制】の効果
    // ---------------------------------------------------------------------------------------------------------------

    private fun feeder(name: String, event: GameEventType, who: PlayerRef, vararg actions: Action,
                       limits: List<UsageLimit> = emptyList(), costs: List<Cost> = emptyList()) =
        monsterDef(name, effect(one(*actions, mode = ActivationMode.MANDATORY, costs = costs, limits = limits,
            conditions = listOf(EventCondition(event, who = who)))))

    @Test
    fun `a mandatory recovery that answers its own recovery is warned and fires again and again`() = runBlocking {
        val def = feeder("癒やしの泉", GameEventType.LIFE_RECOVERED, PlayerRef.SELF, RecoverAction(PlayerRef.SELF, 500))
        val issue = assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("【効果】の1つ目の処理") && issue.message.contains("「ライフを回復した」"))
        assertFalse(issue.neverWorks)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(def)
        a.monsterZones[0] = card
        engine.recoverLife(a, 100)
        val fired = activations(a, card)
        assertTrue("one outside recovery set it off $fired times", fired >= 2)
        assertEquals(8100 + 500 * fired, a.life)
    }

    @Test
    fun `the same recovery with a once-per-turn limit, or for the other player, is not warned and fires once`() = runBlocking {
        val limited = feeder("癒やしの泉", GameEventType.LIFE_RECOVERED, PlayerRef.SELF, RecoverAction(PlayerRef.SELF, 500), limits = oncePerTurn)
        val other = feeder("施しの泉", GameEventType.LIFE_RECOVERED, PlayerRef.SELF, RecoverAction(PlayerRef.OPPONENT, 500))
        for (def in listOf(limited, other)) {
            assertTrue(def.name, coded(def, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val card = inst(def)
            a.monsterZones[0] = card
            engine.recoverLife(a, 100)
            assertEquals(def.name, 1, activations(a, card))
        }
    }

    @Test
    fun `a mandatory draw that answers its own draw is warned and keeps drawing`() = runBlocking {
        val def = feeder("渇望の書", GameEventType.CARD_DRAWN, PlayerRef.BOTH, DrawAction(PlayerRef.SELF, 1))
        assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(20) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        engine.draw(a, 1)
        val fired = activations(a, card)
        assertTrue("one draw set it off $fired times", fired >= 2)
        assertEquals(1 + fired, a.hand.size)
    }

    @Test
    fun `a mandatory destruction that answers destruction is warned and keeps destroying`() = runBlocking {
        val destroyOne = DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1))
        val def = feeder("連鎖の雷", GameEventType.DESTROYED, PlayerRef.BOTH, destroyOne)
        assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        repeat(5) { b.monsterZones[it] = plain("Bの兵$it") }
        engine.destroy(b.monsterZones[0]!!)
        val fired = activations(a, card)
        assertTrue("one destruction set it off $fired times", fired >= 2)
        assertEquals(1 + fired, b.graveyard.size)

        // 相手の効果（または戦闘）での破壊だけに答えるなら、自分の破壊には誘発しないので注意しない。
        val byOpponent = monsterDef("返しの雷", effect(one(destroyOne, mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DESTROYED, who = PlayerRef.BOTH, cause = CauseFilter.BY_OPPONENT_EFFECT)))))
        assertTrue(coded(byOpponent, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
    }

    @Test
    fun `a cost that sends a card to the graveyard feeds a graveyard trigger and is named in the warning`() = runBlocking {
        val def = feeder("墓守の呪い", GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF, DamageAction(PlayerRef.OPPONENT, 100),
            costs = listOf(MillCost(1)))
        val issue = assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("【コスト】の1つ目"))
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(20) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        a.hand += plain("手札の兵")
        val discard = inst(spellDef("捨て札の術", effect(one(DiscardAction(PlayerRef.SELF, 1)))))
        a.hand += discard
        assertTrue(engine.activateCard(discard, a))
        val fired = activations(a, card)
        assertTrue("one discard set it off $fired times", fired >= 2)
        assertEquals(8000 - 100 * fired, b.life)
    }

    @Test
    fun `a storm fed by its own cost is not told to add a count limit, because a limit does not stop it`() = runBlocking {
        // b13：コストの出来事は、発動を回数に数える前に起きる（GameEngine payCosts → recordActivation の順）。回数の【制限】を
        // 付けても、コストへの誘発はこの発動の中でまた通るので、その直し方は勧めない。
        val def = feeder("墓守の呪い", GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF, DamageAction(PlayerRef.OPPONENT, 100),
            costs = listOf(MillCost(1)))
        val message = assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false).message
        assertFalse(message, message.contains("【制限】に「1ターンに1度」"))
        assertTrue(message, message.contains("回数の【制限】（「1ターンに1度」など）を付けても止まりません。"))
        assertTrue(message, message.contains("【任意】") && message.contains("「相手の効果によって」"))
        // 付けても止まらないことを、エンジンで：1ターンに1度の同じ効果が、1枚の手札を捨てただけで2回以上発動する。
        val limited = feeder("墓守の呪い", GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF, DamageAction(PlayerRef.OPPONENT, 100),
            costs = listOf(MillCost(1)), limits = oncePerTurn)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(20) { plain("山札$it") }
        val card = inst(limited)
        a.monsterZones[0] = card
        a.hand += plain("手札の兵")
        val discard = inst(spellDef("捨て札の術", effect(one(DiscardAction(PlayerRef.SELF, 1)))))
        a.hand += discard
        assertTrue(engine.activateCard(discard, a))
        assertTrue("a once-per-turn limit let it fire ${activations(a, card)} times", activations(a, card) >= 2)
        // 処理で起きる出来事への誘発は、これまでどおり【制限】を勧める（回数の【制限】で止まる：上の「1ターンに1度」のテスト）。
        val byStep = feeder("癒やしの泉", GameEventType.LIFE_RECOVERED, PlayerRef.SELF, RecoverAction(PlayerRef.SELF, 500))
        assertTrue(coded(byStep, IssueCode.SELF_FEEDING_TRIGGER).single().message.contains("【制限】に「1ターンに1度」"))
    }

    @Test
    fun `an activation trigger feeds on another copy, not on itself, and the warning says so`() = runBlocking {
        val answer = monsterDef("呼応の鐘", effect(one(RecoverAction(PlayerRef.SELF, 100), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.SELF)))))
        val issue = assertWarns(coded(answer, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("2枚以上"))
        val spark = spellDef("火種", effect(one(DrawAction(PlayerRef.SELF, 1))))

        // 1枚だけなら、自分の発動には答えないので1度だけ。
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += List(5) { plain("山札$it") }
            val bell = inst(answer)
            a.monsterZones[0] = bell
            val s = inst(spark)
            a.hand += s
            assertTrue(engine.activateCard(s, a))
            assertEquals(1, activations(a, bell))
        }
        // 2枚あると、互いの発動に答えて続けて発動する。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(5) { plain("山札$it") }
        val bells = List(2) { inst(answer).also { b -> a.monsterZones[it] = b } }
        val s = inst(spark)
        a.hand += s
        assertTrue(engine.activateCard(s, a))
        val fired = bells.sumOf { activations(a, it) }
        assertTrue("two copies fired $fired times", fired >= 4)

        // 【制限】があれば、2枚でもそれぞれ1度だけ。注意も出ない。
        val limited = answer.copy(effect = effect(answer.effect!!.clauses[0].copy(limits = oncePerTurn)))
        assertTrue(coded(limited, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        val (state2, engine2) = scriptedGame(Scripted())
        val a2 = state2.players[0]
        a2.deck += List(5) { plain("山札$it") }
        val bells2 = List(2) { inst(limited).also { b -> a2.monsterZones[it] = b } }
        val s2 = inst(spark)
        a2.hand += s2
        assertTrue(engine2.activateCard(s2, a2))
        assertEquals(2, bells2.sumOf { activations(a2, it) })
    }

    @Test
    fun `optional steps, optional triggers, filtered events and this-card events are not warned as self-feeding`() {
        val recover = RecoverAction(PlayerRef.SELF, 500)
        val onRecover = EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)
        val cases = listOf(
            "任意" to monsterDef("任意の泉", effect(one(recover, conditions = listOf(onRecover)))),
            "することができる" to monsterDef("選べる泉", effect(one(recover, mode = ActivationMode.MANDATORY, conditions = listOf(onRecover), optionalSteps = listOf(0)))),
            "共通の【制限】" to monsterDef("共通の泉", EffectText(limits = oncePerTurn, clauses = listOf(one(recover, mode = ActivationMode.MANDATORY, conditions = listOf(onRecover))))),
            "カードの指定" to monsterDef("選ぶ雷", effect(one(DestroyAction(CardScope(who = PlayerRef.OPPONENT, count = 1)), mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.DESTROYED, who = PlayerRef.BOTH, filters = listOf(KindFilter(CardKind.SPELL))))))),
            "このカードが" to monsterDef("自分の雷", effect(one(DestroyAction(CardScope(who = PlayerRef.OPPONENT, count = 1)), mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true))))),
            "別の種類の出来事" to monsterDef("別の泉", effect(one(recover, mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF))))),
            "数が決まっていない" to monsterDef("数の泉", effect(one(RecoverAction(PlayerRef.SELF, amountValue = AffectedCountValue(100)),
                mode = ActivationMode.MANDATORY, conditions = listOf(onRecover)))),
            "発動の出来事がモンスターだけ" to spellDef("魔法の鐘", effect(one(recover, mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.BOTH, filters = listOf(KindFilter(CardKind.MONSTER)))))))
        )
        cases.forEach { (why, def) -> assertTrue(why, coded(def, IssueCode.SELF_FEEDING_TRIGGER).isEmpty()) }
    }

    @Test
    fun `a given mandatory effect that feeds itself is warned at the grant`() {
        val given = one(RecoverAction(PlayerRef.SELF, 300), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)))
        val grant = GrantEffectAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), given)
        val def = monsterDef("泉の守り手", effect(one(grant, mode = ActivationMode.CONTINUOUS)))
        val issue = assertWarns(coded(def, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        assertTrue(issue.inGrantedEffect)
        assertTrue(issue.message, issue.message.startsWith("与える効果："))
        val limited = monsterDef("泉の守り手", effect(one(grant.copy(granted = given.copy(limits = oncePerTurn)), mode = ActivationMode.CONTINUOUS)))
        assertTrue(coded(limited, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------------
    // レビュー b5 F1・F2：また誘発すると言えないもの（このカードが【場所】を離れる・状態が変わる・応答できない）と、文
    // ---------------------------------------------------------------------------------------------------------------

    private val onOwnRecovery = EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)

    @Test
    fun `a field monster that returns itself to the hand before recovering fires once and is not warned`() = runBlocking {
        val def = monsterDef("帰り花", effect(one(ToHandAction(CardScope(selfOnly = true)), RecoverAction(PlayerRef.SELF, 500),
            mode = ActivationMode.MANDATORY, conditions = listOf(onOwnRecovery))))
        assertTrue(coded(def, IssueCode.SELF_FEEDING_TRIGGER).map { it.message }.toString(), coded(def, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(def)
        a.monsterZones[0] = card
        engine.recoverLife(a, 100)
        assertEquals(1, activations(a, card))
        assertEquals(8600, a.life)
        assertTrue(a.hand.any { it === card })

        // 手札に戻っても【場所】（手札）の中なら、そこからまた誘発する。こちらは注意する。
        val stays = monsterDef("帰り花", effect(one(ToHandAction(CardScope(selfOnly = true)), RecoverAction(PlayerRef.SELF, 500),
            mode = ActivationMode.MANDATORY, conditions = listOf(onOwnRecovery), locations = listOf(ActivationLocation.HAND))))
        assertWarns(coded(stays, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        val (state2, engine2) = scriptedGame(Scripted())
        val a2 = state2.players[0]
        val inHand = inst(stays)
        a2.hand += inHand
        engine2.recoverLife(a2, 100)
        assertTrue("fired ${activations(a2, inHand)} times", activations(a2, inHand) >= 2)
    }

    @Test
    fun `a hand card that discards itself as its cost fires once and is not warned - the classic hand trap too`() = runBlocking {
        val healer = monsterDef("癒やしの雫", effect(one(RecoverAction(PlayerRef.SELF, 500), mode = ActivationMode.MANDATORY,
            conditions = listOf(onOwnRecovery), locations = listOf(ActivationLocation.HAND), costs = listOf(DiscardSelfCost()))))
        // 「相手がダメージを受けた場合（手札・強制）【コスト】このカードを捨てる：相手に500ダメージ」
        val imp = monsterDef("追い打ちの小鬼", effect(one(DamageAction(PlayerRef.OPPONENT, 500), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DAMAGE_TAKEN, who = PlayerRef.OPPONENT)),
            locations = listOf(ActivationLocation.HAND), costs = listOf(DiscardSelfCost()))))
        for (def in listOf(healer, imp)) {
            assertTrue(def.name, coded(def, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        }
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val card = inst(healer)
            a.hand += card
            engine.recoverLife(a, 100)
            assertEquals(1, activations(a, card))
            assertTrue(a.graveyard.any { it === card })
        }
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(imp)
        a.hand += card
        engine.dealDamage(b, 100)
        assertEquals(1, activations(a, card))
        assertEquals(7400, b.life)

        // 捨てた先（墓地）も【場所】なら、墓地からまた誘発する。こちらは注意する。
        val again = imp.copy(effect = effect(imp.effect!!.clauses[0].copy(locations = listOf(ActivationLocation.HAND, ActivationLocation.GRAVEYARD))))
        assertWarns(coded(again, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        val (state2, engine2) = scriptedGame(Scripted())
        val a2 = state2.players[0]
        val b2 = state2.players[1]
        val card2 = inst(again)
        a2.hand += card2
        engine2.dealDamage(b2, 100)
        assertTrue("fired ${activations(a2, card2)} times", activations(a2, card2) >= 2)
    }

    @Test
    fun `a state condition that the effect's own step makes false stops it, and is not warned`() = runBlocking {
        val token = CardDef(id = newId(), name = "兵トークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true)
        val def = monsterDef("見張りの兵", effect(one(CreateTokenAction(tokenCardId = token.id, count = 1), mode = ActivationMode.MANDATORY,
            conditions = listOf(
                EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.BOTH),
                ZoneCountCondition(PlayerRef.SELF, ZoneType.MONSTER_ZONE, Cmp.LE, 1)
            ))))
        assertTrue(issues(def, token).filter { it.code == IssueCode.SELF_FEEDING_TRIGGER }.isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        state.tokenDefs = listOf(token)
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        b.hand += plain("Bの兵")
        val call = inst(spellDef("呼び声", effect(one(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))))))
        b.hand += call
        state.turnPlayerIndex = 1
        assertTrue(engine.activateCard(call, b))
        assertEquals("its own token makes the field condition false", 1, activations(a, card))

        // 回復で「自分のライフが1000以上」は崩れない（増えるだけ）。また誘発するので注意する。
        val kept = monsterDef("満ちる泉", effect(one(RecoverAction(PlayerRef.SELF, 500), mode = ActivationMode.MANDATORY,
            conditions = listOf(onOwnRecovery, LifeCondition(PlayerRef.SELF, Cmp.GE, 1000)))))
        assertWarns(coded(kept, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        // 「ライフが8500以下」は回復で崩れる：8100 → 8600 で止まる。注意しない。
        val capped = monsterDef("控えの泉", effect(one(RecoverAction(PlayerRef.SELF, 500), mode = ActivationMode.MANDATORY,
            conditions = listOf(onOwnRecovery, LifeCondition(PlayerRef.SELF, Cmp.LE, 8500)))))
        assertTrue(coded(capped, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        for ((def2, expectMany) in listOf(kept to true, capped to false)) {
            val (s, e) = scriptedGame(Scripted())
            val p = s.players[0]
            val c = inst(def2)
            p.monsterZones[0] = c
            e.recoverLife(p, 100)
            if (expectMany) assertTrue("${def2.name} fired ${activations(p, c)}", activations(p, c) >= 2)
            else assertEquals(def2.name, 1, activations(p, c))
        }
    }

    @Test
    fun `copies that block responses to their activation do not answer each other and are not warned`() = runBlocking {
        val spark = spellDef("火種", effect(one(DrawAction(PlayerRef.SELF, 1))))
        fun bell(who: PlayerRef, blocked: PlayerRef?) = monsterDef("呼応の鐘", effect(one(RecoverAction(PlayerRef.SELF, 100),
            mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = who))).copy(noResponseFrom = blocked)))
        // 「この発動に対して、お互いに効果を発動できない」：2枚あっても、それぞれ火種に1度ずつ。
        val both = bell(PlayerRef.SELF, PlayerRef.BOTH)
        val selfSide = bell(PlayerRef.SELF, PlayerRef.SELF)
        assertTrue(coded(both, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        assertTrue(coded(selfSide, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        for (def in listOf(both, selfSide)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += List(5) { plain("山札$it") }
            val bells = List(2) { inst(def).also { b -> a.monsterZones[it] = b } }
            val s = inst(spark)
            a.hand += s
            assertTrue(engine.activateCard(s, a))
            assertEquals(2, bells.sumOf { activations(a, it) })
        }

        // 「お互いの発動に」答え、自分の側だけを止めるなら、相手の同じカードとは答え合う。文はそれを言う。
        val crossing = bell(PlayerRef.BOTH, PlayerRef.SELF)
        val issue = assertWarns(coded(crossing, IssueCode.SELF_FEEDING_TRIGGER), IssueTarget.Clause(0, EffectPart.LIMIT), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("相手も同じカードを使っていると"))
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("山札$it") }
        val mine = inst(crossing).also { a.monsterZones[0] = it }
        val theirs = inst(crossing).also { b.monsterZones[0] = it }
        val s = inst(spark)
        a.hand += s
        assertTrue(engine.activateCard(s, a))
        val fired = activations(a, mine) + activations(b, theirs)
        assertTrue("one copy on each side fired $fired times", fired >= 4)
    }

    @Test
    fun `one card with two clauses that answer activations feeds itself, and the warning says one card is enough`() = runBlocking {
        val onAct = EventCondition(GameEventType.ACTIVATED, who = PlayerRef.SELF)
        val def = monsterDef("双つの鐘", effect(
            one(RecoverAction(PlayerRef.SELF, 100), mode = ActivationMode.MANDATORY, conditions = listOf(onAct)),
            one(RecoverAction(PlayerRef.SELF, 100), mode = ActivationMode.MANDATORY, conditions = listOf(onAct))
        ))
        val found = coded(def, IssueCode.SELF_FEEDING_TRIGGER)
        assertEquals(found.map { it.message }.toString(), 2, found.size)
        assertTrue(found[0].message, found[0].message.contains("このカード1枚でも、この効果と効果②が"))
        assertTrue(found[1].message, found[1].message.contains("このカード1枚でも、この効果と効果①が"))
        assertTrue(found.none { it.message.contains("2枚以上") })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(5) { plain("山札$it") }
        val bell = inst(def)
        a.monsterZones[0] = bell
        val s = inst(spellDef("火種", effect(one(DrawAction(PlayerRef.SELF, 1)))))
        a.hand += s
        assertTrue(engine.activateCard(s, a))
        assertTrue("one copy fired ${activations(a, bell, 0) + activations(a, bell, 1)} times", activations(a, bell, 0) + activations(a, bell, 1) >= 4)
    }

    @Test
    fun `the self-feeding text names the count limit and offers optional and a cause first, and both fixes work`() = runBlocking {
        val def = feeder("癒やしの泉", GameEventType.LIFE_RECOVERED, PlayerRef.SELF, RecoverAction(PlayerRef.SELF, 500))
        val message = coded(def, IssueCode.SELF_FEEDING_TRIGGER).single().message
        // 【制限】の欄には「この発動に対して〜」なども書けるので、足りないのは回数の【制限】だと言う。
        assertTrue(message, message.contains("回数の【制限】（「1ターンに1度」など）が無い"))
        assertFalse(message, message.contains("【制限】が無い") && !message.contains("回数の【制限】"))
        val optional = message.indexOf("【任意】")
        val cause = message.indexOf("「相手の効果によって」")
        val limit = message.indexOf("【制限】に「1ターンに1度」")
        assertTrue(message, optional in 0 until cause && cause < limit)
        // 文のとおり【任意】にする：注意は消え、断ればその操作の中ではもう聞かれない。
        val asOptional = def.copy(effect = effect(def.effect!!.clauses[0].copy(mode = ActivationMode.OPTIONAL)))
        assertTrue(coded(asOptional, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        // 文のとおり原因を「相手の効果によって」に絞る：注意は消え、相手の効果での回復には（自分の回復でなく）1度だけ答える。
        val byOpponent = def.copy(effect = effect(def.effect!!.clauses[0].copy(conditions = listOf(onOwnRecovery.copy(cause = CauseFilter.BY_OPPONENT_EFFECT)))))
        assertTrue(coded(byOpponent, IssueCode.SELF_FEEDING_TRIGGER).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(byOpponent)
        a.monsterZones[0] = card
        val gift = inst(spellDef("施し", effect(one(RecoverAction(PlayerRef.OPPONENT, 100)))))
        b.hand += gift
        state.turnPlayerIndex = 1
        assertTrue(engine.activateCard(gift, b))
        assertEquals(1, activations(a, card))
        assertEquals(8600, a.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F3-7 「または」で出来事と状態をつないだ【条件】
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an either-or of a draw and a life state fires only on the draw, and the warning says the state is unused`() = runBlocking {
        val either = AnyOfCondition(listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF), LifeCondition(PlayerRef.SELF, Cmp.GE, 0)))
        val def = monsterDef("気まぐれの風", effect(one(DamageAction(PlayerRef.OPPONENT, 100), mode = ActivationMode.MANDATORY,
            conditions = listOf(either), limits = oncePerTurn)))
        val issue = assertWarns(coded(def, IssueCode.EVENT_OR_STATE), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("状態の側は使われません"))
        assertFalse(issue.neverWorks)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        // 状態（ライフ0以上）はずっと満たしているのに、自分では発動できず、ほかの出来事でも誘発しない。
        assertFalse(engine.isActivatable(card, a))
        engine.recoverLife(a, 500)
        engine.destroy(inst(monsterDef("通りすがり")).also { a.monsterZones[1] = it })
        assertEquals(8000, b.life)
        assertEquals(0, activations(a, card))
        // ドローしたときだけ発動する。
        engine.draw(a, 1)
        assertEquals(7900, b.life)
    }

    @Test
    fun `the draw trigger alone behaves the same and is not warned, and a split state effect can be used by itself`() = runBlocking {
        val drawOnly = monsterDef("気まぐれの風", effect(one(DamageAction(PlayerRef.OPPONENT, 100), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)), limits = oncePerTurn)))
        assertTrue(issues(drawOnly).none { it.code != null })
        // 状態のときにも使いたいなら、出来事の無い別の効果に分ける（直し方の文のとおり）。
        val split = monsterDef("気まぐれの風", effect(
            drawOnly.effect!!.clauses[0],
            one(DamageAction(PlayerRef.OPPONENT, 100), conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.GE, 0)), limits = oncePerTurn)
        ))
        assertTrue(issues(split).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("山札$it") }
        val card = inst(split)
        a.monsterZones[0] = card
        assertEquals(listOf(1), engine.activatableClauses(card, a))
        engine.recoverLife(a, 500)
        assertEquals(8000, b.life)
        engine.draw(a, 1)
        assertEquals(7900, b.life)
        assertTrue(engine.activateCard(card, a))
        assertEquals(7800, b.life)
    }

    @Test
    fun `an either-or next to another trigger is warned without saying the state is unused, because it is used there`() = runBlocking {
        val either = AnyOfCondition(listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF), LifeCondition(PlayerRef.SELF, Cmp.LE, 4000)))
        val def = monsterDef("二つの風", effect(one(DamageAction(PlayerRef.OPPONENT, 100), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF), either))))
        val issue = assertWarns(coded(def, IssueCode.EVENT_OR_STATE), IssueTarget.Clause(0, EffectPart.CONDITION, 1), effectNeverRuns = false)
        assertFalse(issue.message, issue.message.contains("使われません"))
        // 回復したときは「または」の状態の側が要る：ライフ4000以下なら発動し、そうでなければ発動しない。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        engine.recoverLife(a, 100)
        assertEquals(8000, b.life)
        a.life = 3000
        engine.recoverLife(a, 100)
        assertEquals(7900, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F3-2 墓地・除外ゾーンのカードは破壊できない
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `destroying a graveyard card is warned and the spell can never be activated`() = runBlocking {
        val def = spellDef("墓暴き", effect(one(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, count = 1)))))
        val issue = assertWarns(coded(def, IssueCode.DESTROY_UNREACHABLE), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
        assertTrue(issue.neverWorks)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.graveyard += List(3) { plain("Bの墓地$it") }
        val card = inst(def)
        a.hand += card
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertEquals(3, b.graveyard.size)
        assertTrue(a.hand.any { it === card })
    }

    @Test
    fun `banishing the graveyard card instead works and is not warned`() = runBlocking {
        val def = spellDef("墓暴き", effect(one(BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, count = 1)))))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.graveyard += List(3) { plain("Bの墓地$it") }
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertEquals(2, b.graveyard.size)
        assertEquals(1, b.banished.size)
    }

    @Test
    fun `an optional destruction of a banished card is warned on the step only and destroys nothing`() = runBlocking {
        val def = spellDef("払いの術", effect(one(DrawAction(PlayerRef.SELF, 1),
            DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.BANISHED, count = 1)), optionalSteps = listOf(1))))
        assertWarns(coded(def, IssueCode.DESTROY_UNREACHABLE), IssueTarget.Clause(0, EffectPart.STEP, 1), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { plain("山札$it") }
        b.banished += plain("除外の兵")
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertEquals(1, a.hand.size)
        assertEquals(1, b.banished.size)
        assertTrue(state.eventsThisTurn.none { it.type == GameEventType.DESTROYED })
    }

    @Test
    fun `destroying this card from the graveyard is warned and never activatable, from the hand it works`() = runBlocking {
        val inGrave = monsterDef("墓の残り火", effect(one(DestroyAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.GRAVEYARD))))
        assertWarns(coded(inGrave, IssueCode.DESTROY_UNREACHABLE), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
        val inHand = monsterDef("手の残り火", effect(one(DestroyAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.HAND))))
        assertTrue(issues(inHand).none { it.code != null })

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val g = inst(inGrave)
        a.graveyard += g
        assertFalse(engine.isActivatable(g, a))
        val h = inst(inHand)
        a.hand += h
        assertTrue(engine.activateCard(h, a))
        assertTrue(a.graveyard.any { it === h })
        assertEquals(1, a.hand.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // R3-1 (a) 応答に使えないカードの「無効にする」
    // ---------------------------------------------------------------------------------------------------------------

    private fun negator(quick: Boolean) = monsterDef("封じの番人", effect(one(NegateAction, quick = quick)))

    private val reply = spellDef("返しの罠", effect(one(DamageAction(PlayerRef.OPPONENT, 500))), CardKind.TRAP)

    @Test
    fun `a negation on a monster's ordinary effect is warned, cannot be activated and cannot answer the opponent`() = runBlocking {
        val def = negator(quick = false)
        val issue = assertWarns(coded(def, IssueCode.NEGATE_OUTSIDE_RESPONSE), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        assertTrue(issue.neverWorks)
        assertTrue(issue.message, issue.message.contains("誘発即時"))
        val scripted = Scripted()
        scripted.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE) asked.candidates.take(1) else null }
        val (state, engine) = scriptedGame(scripted)
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        // 相手が自分のメインフェイズに罠を発動しても、応答の候補に出ず、罠はそのまま処理される。
        val trap = setTrap(b, inst(reply))
        assertTrue(engine.activateCard(trap, b))
        assertTrue(scripted.of(PromptPurpose.RESPONSE).none { asked -> asked.candidates.any { it === card } })
        assertEquals(7500, a.life)
        assertEquals(0, activations(a, card))
    }

    @Test
    fun `the same negation marked quick is not warned and negates the opponent's trap`() = runBlocking {
        val def = negator(quick = true)
        assertTrue(issues(def).none { it.code != null })
        val scripted = Scripted()
        scripted.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE) asked.candidates.take(1) else null }
        val (state, engine) = scriptedGame(scripted)
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        // 自分のメインフェイズに、応答なしでは発動できない（無効にするものが無い）。
        assertFalse(engine.isActivatable(card, a))
        val trap = setTrap(b, inst(reply))
        assertTrue(engine.activateCard(trap, b))
        assertTrue(scripted.of(PromptPurpose.RESPONSE).any { asked -> asked.candidates.any { it === card } })
        assertEquals(8000, a.life)
        assertEquals(1, activations(a, card))
    }

    @Test
    fun `negations on traps, on cards with a quick effect, in triggers and in optional steps are judged as written`() = runBlocking {
        // 罠・誘発即時の効果を持つカード・誘発する効果は、応答（またはその処理の途中）で処理できるので注意しない。
        assertTrue(coded(spellDef("封じの罠", effect(one(NegateAction)), CardKind.TRAP), IssueCode.NEGATE_OUTSIDE_RESPONSE).isEmpty())
        assertTrue(coded(monsterDef("二つの番人", effect(one(NegateAction), one(DrawAction(PlayerRef.SELF, 1), quick = true))), IssueCode.NEGATE_OUTSIDE_RESPONSE).isEmpty())
        assertTrue(coded(monsterDef("応えの番人", effect(one(NegateAction, conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.OPPONENT))))), IssueCode.NEGATE_OUTSIDE_RESPONSE).isEmpty())
        assertTrue(coded(spellDef("封じの魔法", EffectText(clauses = listOf(one(NegateAction), one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.ON_ACTIVATION)))), IssueCode.NEGATE_OUTSIDE_RESPONSE).isEmpty())

        // 「〜することができる」の「無効にする」：発動はできるが、何も無効にしない。
        val def = monsterDef("気まぐれの番人", effect(one(DrawAction(PlayerRef.SELF, 1), NegateAction, optionalSteps = listOf(1))))
        val issue = assertWarns(coded(def, IssueCode.NEGATE_OUTSIDE_RESPONSE), IssueTarget.Clause(0, EffectPart.STEP, 1), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("何も無効にしません"))
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        assertTrue(engine.activateCard(card, a))
        assertEquals(1, a.hand.size)
        assertTrue(state.log.any { it.contains("無効にするものが無かった") })
    }

    @Test
    fun `a negation next to only a mandatory trigger can never be used and is warned like the plain monster`() = runBlocking {
        // レビュー b5 F3：【強制】でも誘発する効果・フェイズの【強制】の効果は、自分から発動できる効果ではないので、応答にも使えない。
        val onSummon = EventCondition(GameEventType.SUMMONED, selfOnly = true)
        val withTrigger = monsterDef("封じの番人", effect(one(NegateAction),
            one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.MANDATORY, conditions = listOf(onSummon))))
        val withQuickTrigger = monsterDef("封じの番人", effect(one(NegateAction),
            one(DrawAction(PlayerRef.SELF, 1), quick = true, conditions = listOf(onSummon))))
        val withPhase = monsterDef("封じの番人", effect(one(NegateAction),
            one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.MANDATORY, conditions = listOf(PhaseCondition(listOf(Phase.END))))))
        for (def in listOf(withTrigger, withQuickTrigger, withPhase)) {
            assertWarns(coded(def, IssueCode.NEGATE_OUTSIDE_RESPONSE), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        }
        val scripted = Scripted()
        scripted.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE) asked.candidates.take(1) else null }
        val (state, engine) = scriptedGame(scripted)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("山札$it") }
        val cards = listOf(withTrigger, withQuickTrigger).mapIndexed { i, def -> inst(def).also { a.monsterZones[i] = it } }
        cards.forEach { assertFalse(engine.isActivatable(it, a)) }
        val trap = setTrap(b, inst(reply))
        assertTrue(engine.activateCard(trap, b))
        assertTrue(scripted.of(PromptPurpose.RESPONSE).none { asked -> asked.candidates.any { c -> cards.any { it === c } } })
        assertEquals(7500, a.life)
        // 自分から発動できる【強制】の効果（出来事もフェイズも書かない）がある番人は、応答に使えるので注意しない。
        val withMandatory = monsterDef("封じの番人", effect(one(NegateAction), one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.MANDATORY)))
        assertTrue(coded(withMandatory, IssueCode.NEGATE_OUTSIDE_RESPONSE).isEmpty())
    }

    @Test
    fun `the destroy texts read once and never offer banishing a card that is already banished`() = runBlocking {
        // レビュー b5 F5 (a)：「〜なので、〜無いので」と2つ続いていた。
        val grave = spellDef("墓暴き", effect(one(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, count = 1)))))
        val graveMessage = coded(grave, IssueCode.DESTROY_UNREACHABLE).single().message
        assertFalse(graveMessage, graveMessage.contains("なので、当てはまるカードが無いので"))
        assertTrue(graveMessage, graveMessage.contains("対象の場所が「墓地」で、当てはまるカードが無いので、この効果は発動できません。"))
        assertTrue(graveMessage, graveMessage.contains("「除外する」"))
        // (b)：【場所】・対象の場所が除外ゾーンだけなら、「除外する」は勧めない（除外ゾーンのカードを除外しても、その場に残る）。
        val banishedSelf = monsterDef("除外の残り火", effect(one(DestroyAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.BANISHED))))
        val selfMessage = coded(banishedSelf, IssueCode.DESTROY_UNREACHABLE).single().message
        assertFalse(selfMessage, selfMessage.contains("「除外する」"))
        assertTrue(selfMessage, selfMessage.contains("「デッキに戻す」「手札に加える」"))
        val banishedScope = spellDef("払いの術", effect(one(DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.BANISHED, count = 1)))))
        val scopeMessage = coded(banishedScope, IssueCode.DESTROY_UNREACHABLE).single().message
        assertFalse(scopeMessage, scopeMessage.contains("「除外する」"))
        val graveSelf = monsterDef("墓の残り火", effect(one(DestroyAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.GRAVEYARD))))
        assertTrue(coded(graveSelf, IssueCode.DESTROY_UNREACHABLE).single().message.contains("「除外する」"))

        // 文のとおり「手札に加える」にすると、除外ゾーンから発動して手札に戻り、1枚ドローする。「除外する」はその場に残るだけ。
        val toHand = banishedSelf.copy(effect = effect(one(ToHandAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.BANISHED))))
        val reBanish = banishedSelf.copy(effect = effect(one(BanishAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1),
            locations = listOf(ActivationLocation.BANISHED))))
        assertTrue(issues(toHand).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val back = inst(toHand)
        val stays = inst(reBanish)
        a.banished += back
        a.banished += stays
        assertTrue(engine.activateCard(back, a))
        assertTrue(a.hand.any { it === back })
        assertTrue(engine.activateCard(stays, a))
        assertTrue("「除外する」 leaves the card where it was", a.banished.any { it === stays })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // R3-1 (b) デッキより多いドロー・デッキから送る・捨てる
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `drawing 61 cards is warned and can never be activated, even with a full 60-card deck`() = runBlocking {
        for (step in listOf(DrawAction(PlayerRef.SELF, 61), MillAction(PlayerRef.OPPONENT, 61), DiscardAction(PlayerRef.OPPONENT, 61))) {
            val def = spellDef("欲張りの壺", effect(one(step)))
            val issue = assertWarns(coded(def, IssueCode.COUNT_OVER_DECK), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
            assertTrue(issue.message, issue.message.contains("60"))
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(60) { plain("Aの山札$it") }
            b.deck += List(60) { plain("Bの山札$it") }
            b.hand += List(60) { plain("Bの手札$it") }
            val card = inst(def)
            a.hand += card
            assertFalse("${step::class.simpleName}", engine.isActivatable(card, a))
            assertFalse(engine.activateCard(card, a))
            assertEquals(60, a.deck.size)
            assertEquals(60, b.deck.size)
            assertEquals(60, b.hand.size)
        }
    }

    @Test
    fun `steps after a damage that can end the duel are not said to stop the effect, and it glows when the damage would end it`() = runBlocking {
        // b13（b11 の依頼）：見積もりは、ライフを0にするダメージで止まり、残りの手順を見ない（GameEngine estimateStep）。
        val drawAfter = spellDef("決着の壺", effect(one(DamageAction(PlayerRef.OPPONENT, 500), DrawAction(PlayerRef.SELF, 61))))
        assertTrue("no COUNT_OVER_DECK after the damage", coded(drawAfter, IssueCode.COUNT_OVER_DECK).isEmpty())
        val negateAfter = monsterDef("決着の番人", effect(one(DamageAction(PlayerRef.OPPONENT, 500), NegateAction)))
        val negate = coded(negateAfter, IssueCode.NEGATE_OUTSIDE_RESPONSE).single().message
        assertTrue(negate, negate.contains("この「無効にする」は、何も無効にしません。"))
        assertFalse(negate, negate.contains("自分で発動することもできません"))
        // 【発動時】のダメージが先に処理される魔法の、自分から発動する効果の置けない手順。
        val setAfter = spellDef("決着の術", EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))),
            one(SetSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        )))
        val set = coded(setAfter, IssueCode.SET_MONSTER).single()
        assertFalse(set.effectNeverRuns)
        assertTrue(set.message, set.message.contains("この処理は何もしません。"))
        for (def in listOf(drawAfter, negateAfter)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(5) { plain("山札$it") }
            b.life = 500
            val card = inst(def)
            if (def.kind == CardKind.MONSTER) a.monsterZones[0] = card else a.hand += card
            assertTrue("${def.name}: the damage ends the duel first", engine.isActivatable(card, a))
            b.life = 8000
            assertFalse("${def.name}: otherwise the later step cannot be resolved", engine.isActivatable(card, a))
        }
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.hand += plain("手札の兵")
        b.life = 500
        val card = inst(setAfter)
        a.hand += card
        assertTrue(engine.isActivatable(card, a))
    }

    @Test
    fun `drawing 60, or 61 as an optional step, is not warned and works`() = runBlocking {
        val sixty = spellDef("欲張りの壺", effect(one(DrawAction(PlayerRef.SELF, 60))))
        assertTrue(issues(sixty).none { it.code != null })
        val optional = spellDef("賭けの壺", effect(one(DamageAction(PlayerRef.OPPONENT, 100), MillAction(PlayerRef.OPPONENT, 61), optionalSteps = listOf(1))))
        assertTrue(issues(optional).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(60) { plain("Aの山札$it") }
        b.deck += List(30) { plain("Bの山札$it") }
        val card = inst(sixty)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertEquals(60, a.hand.size)
        val bet = inst(optional)
        a.hand += bet
        assertTrue(engine.activateCard(bet, a))
        assertEquals(7900, b.life)
        assertEquals(0, b.deck.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // R3-1 (c) モンスターを魔法・罠ゾーンに置く処理
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `setting a monster from the hand is warned and the spell can never be activated`() = runBlocking {
        val monsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)
        for (step in listOf(SetSpellTrapAction(monsters), PlaceSpellTrapAction(monsters))) {
            val def = spellDef("伏せの術", effect(one(step)))
            assertWarns(coded(def, IssueCode.SET_MONSTER), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.hand += List(3) { plain("手札の兵$it") }
            val card = inst(def)
            a.hand += card
            assertFalse(engine.isActivatable(card, a))
            assertFalse(engine.activateCard(card, a))
            assertTrue(a.spellTrapZones.all { it == null })
        }
        // モンスターの「このカードをセットする」も同じ。
        val self = monsterDef("伏せる兵", effect(one(SetSpellTrapAction(CardScope(selfOnly = true)), locations = listOf(ActivationLocation.HAND))))
        assertWarns(coded(self, IssueCode.SET_MONSTER), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(self)
        a.hand += card
        assertFalse(engine.isActivatable(card, a))
    }

    @Test
    fun `setting the opponent's field monster is told to change its position, and that keeps the monster on their field`() = runBlocking {
        val oppMonsters = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)
        val warned = spellDef("月の書", effect(one(SetSpellTrapAction(oppMonsters))))
        val message = coded(warned, IssueCode.SET_MONSTER).single().message
        assertTrue(message, message.contains("「表示形式を変更する」（裏側守備表示）"))
        // 「特殊召喚する」は自分の場に出すので、相手のモンスターを奪う。勧めない（レビュー b5 F4）。
        assertFalse(message, message.contains("特殊召喚"))
        val advised = warned.copy(effect = effect(one(ChangePositionAction(oppMonsters, Position.FACE_DOWN_DEFENSE))))
        assertTrue(issues(advised).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val target = plain("Bの兵")
        b.monsterZones[0] = target
        val card = inst(advised)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertTrue("the monster stays on the opponent's field", b.monsters.any { it === target })
        assertTrue(target.faceDown)
        assertTrue(a.monsters.isEmpty())

        // 相手の手札などのモンスターにも、「特殊召喚する」は勧めない。自分の手札のモンスターなら勧める。
        val oppHand = spellDef("伏せの術", effect(one(SetSpellTrapAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))))
        val oppMessage = coded(oppHand, IssueCode.SET_MONSTER).single().message
        assertFalse(oppMessage, oppMessage.contains("特殊召喚"))
        val ownHand = spellDef("伏せの術", effect(one(SetSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))))
        val ownMessage = coded(ownHand, IssueCode.SET_MONSTER).single().message
        assertTrue(ownMessage, ownMessage.contains("「特殊召喚する」（裏側守備表示）"))
        // 「このカードをセットする」：フィールドで発動するなら表示形式、手札で発動するなら特殊召喚。
        val selfOnField = monsterDef("伏せる兵", effect(one(SetSpellTrapAction(CardScope(selfOnly = true)))))
        val selfInHand = monsterDef("伏せる兵", effect(one(SetSpellTrapAction(CardScope(selfOnly = true)), locations = listOf(ActivationLocation.HAND))))
        val fieldMessage = coded(selfOnField, IssueCode.SET_MONSTER).single().message
        val handMessage = coded(selfInHand, IssueCode.SET_MONSTER).single().message
        assertTrue(fieldMessage, fieldMessage.contains("「表示形式を変更する」") && !fieldMessage.contains("特殊召喚"))
        assertTrue(handMessage, handMessage.contains("「特殊召喚する」（裏側守備表示）") && !handMessage.contains("表示形式"))
    }

    @Test
    fun `setting monsters from the opponent's hidden hand or deck can be activated and places nothing`() = runBlocking {
        // 決まり K・決定 D1（b13）：相手の手札・デッキのカードは、公開されていなければ「どんなカードでもありうる」ので、モンスターに
        // 絞った対象にも当てはまるものとして数え、効果は発動できる。処理すると、本物のモンスターは置けず、魔法・罠は当てはまらない。
        val hand = spellDef("伏せの術", effect(one(SetSpellTrapAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))))
        val deck = spellDef("置きの術", effect(one(PlaceSpellTrapAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.DECK,
            filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL)))))
        for (def in listOf(hand, deck)) {
            val issue = coded(def, IssueCode.SET_MONSTER).single()
            assertFalse(issue.text, issue.effectNeverRuns)
            assertTrue(issue.message, issue.message.contains("この処理は何も置きません"))
            assertTrue(issue.message, issue.message.contains("この効果は発動できることがあります"))
            assertFalse(issue.message, issue.message.contains("この効果は発動できません"))
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { plain("Aの山札$it") }
            b.deck += List(3) { plain("Bの山札$it") }
            b.hand += plain("Bの兵")
            b.hand += inst(reply)
            val card = inst(def)
            a.hand += card
            assertTrue(def.name, engine.isActivatable(card, a))
            assertTrue(def.name, engine.activateCard(card, a))
            assertTrue(def.name, state.players.all { p -> p.spellTrapZones.all { it == null } })
            assertEquals(2, b.hand.size)
            assertEquals(3, b.deck.size)
        }
        // 自分の手札だけなら、これまでどおり発動できない。
        val own = spellDef("伏せの術", effect(one(SetSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))))
        assertTrue(coded(own, IssueCode.SET_MONSTER).single().effectNeverRuns)
    }

    @Test
    fun `setting a trap from the hand is not warned and works`() = runBlocking {
        val traps = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.TRAP)), count = 1)
        val def = spellDef("伏せの術", effect(one(SetSpellTrapAction(traps))))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val trap = inst(reply)
        a.hand += trap
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.spellTrapZones.any { it === trap && it.faceDown })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 全体
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `starter and golden library cards get none of these warnings`() {
        val seed = DefaultData.seed()
        val golden = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(Library.serializer(), javaClass.classLoader!!.getResource("library-golden.json")!!.readText())
        val codes = setOf(
            IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER, IssueCode.COUNT_OVER_DECK, IssueCode.NEGATE_OUTSIDE_RESPONSE,
            IssueCode.SELF_FEEDING_TRIGGER, IssueCode.EVENT_OR_STATE
        )
        for (lib in listOf(seed, golden)) {
            lib.cards.forEach { card ->
                val found = validateCard(card, lib.master, lib).filter { it.code in codes }
                assertTrue("${card.name}: ${found.map { it.text }}", found.isEmpty())
            }
        }
    }
}
