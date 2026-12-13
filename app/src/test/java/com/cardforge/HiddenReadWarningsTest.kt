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
 * 相手の手札・デッキのカードを中身で読む【条件】の注意（[IssueCode.HIDDEN_CONDITION]、model/CardEngineRules.kt の
 * HiddenReadChecker）を、本物のエンジンで確かめる。
 *
 * 決まり K（引き継ぎメモ y2 の 15.2・15.5 の2）：発動できるかを決めるとき、【条件】は発動する人が知ってよいことだけで読む。
 * 相手の手札・デッキのカードは、公開されていなければ中身を読むフィルタに当てはまらない（「無い」を求める【条件】では、
 * 当てはまるかもしれないカードとして数える）。注意が出るカードは本当にそう動き、いちばん近い働く書き方には注意が出ない。
 */
class HiddenReadWarningsTest {

    private val master = MasterData()

    private fun issues(card: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card)))

    private fun coded(card: CardDef, code: IssueCode = IssueCode.HIDDEN_CONDITION) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText) = CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect)

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    private fun mon(name: String) = testCard(name, CardKind.MONSTER)
    private fun spl(name: String) = testSpell(name, RecoverAction(PlayerRef.SELF, 1))

    private fun shown(card: CardInstance) = card.also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }

    /** 「相手の [zone] に [filters] のカードが [atLeast] 枚以上ある（[negate] なら無い）」。 */
    private fun oppHas(
        zone: ZoneType = ZoneType.HAND,
        filters: List<CardFilter> = listOf(KindFilter(CardKind.MONSTER)),
        who: PlayerRef = PlayerRef.OPPONENT,
        zones: List<ZoneType> = emptyList(),
        atLeast: Int = 1,
        negate: Boolean = false
    ) = CardExistsCondition(CardScope(who = who, zone = zone, zones = zones, filters = filters, selection = SelectionMode.ALL), atLeast, negate)

    /** 【条件】[conditions] で1枚ドローする、自分から発動する効果だけのモンスター。 */
    private fun drawer(vararg conditions: Condition) =
        monsterDef("読心の兵", EffectText(clauses = listOf(EffectClause(conditions = conditions.toList(), actions = listOf(DrawAction(PlayerRef.SELF, 1))))))

    private fun assertNote(found: List<CardIssue>, target: IssueTarget): CardIssue {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one note at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse("never blocks saving", issue!!.blocksSaving)
        assertFalse("a note, not never-works", issue.neverWorks)
        assertFalse("the effect can run once the cards are shown", issue.effectNeverRuns)
        assertTrue("ends with a full stop: ${issue.message}", issue.message.endsWith("。"))
        assertFalse("says what the card does, not what to change: ${issue.message}", issue.message.contains("ください"))
        return issue
    }

    /** A のモンスターゾーンに [def]、B の手札に [bHand]（B のデッキには3枚）。A がそれを発動できるか。 */
    private fun canActivate(def: CardDef, bHand: List<CardInstance>, aHand: List<CardInstance> = emptyList()): Boolean {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { mon("Aの山札$it") }
        b.deck += List(3) { mon("Bの山札$it") }
        bHand.forEach { it.ownerIndex = 1; b.hand += it }
        aHand.forEach { it.ownerIndex = 0; a.hand += it }
        val card = inst(def).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        return engine.isActivatable(card, a)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 注意が出る：発動する効果・誘発・フェイズの【強制】・カードの発動
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an ignition effect that needs a monster in the opponent's hand is warned and glows only while one is shown`() {
        val def = drawer(oppHas())
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この【条件】は、当てはまるカードが公開されている間しか" +
                "満たされません。それ以外のときは、この効果は発動できません。",
            issue.message
        )
        assertFalse("B holds a monster, but A cannot see it", canActivate(def, listOf(mon("Bの兵"), spl("Bの魔法"))))
        assertFalse(canActivate(def, listOf(spl("Bの魔法"))))
        assertTrue("the monster is shown", canActivate(def, listOf(shown(mon("Bの兵")), spl("Bの魔法"))))
        assertFalse("a shown spell does not fit", canActivate(def, listOf(shown(spl("Bの魔法")), mon("Bの兵"))))
    }

    @Test
    fun `the deck, two cards and a level filter are said and read the same way`() {
        val deck = drawer(oppHas(zone = ZoneType.DECK, filters = listOf(LevelFilter(Cmp.GE, 5))))
        assertTrue(assertNote(coded(deck), IssueTarget.Clause(0, EffectPart.CONDITION, 0)).message.startsWith("相手のデッキのカードの中身は、"))
        val both = drawer(oppHas(zones = listOf(ZoneType.HAND, ZoneType.DECK), atLeast = 2))
        val message = assertNote(coded(both), IssueTarget.Clause(0, EffectPart.CONDITION, 0)).message
        assertTrue(message, message.startsWith("相手の手札・デッキのカードの中身は、"))
        assertTrue(message, message.contains("当てはまるカードが2枚以上公開されている間しか満たされません。"))
        assertFalse(canActivate(both, listOf(mon("B1"), mon("B2"), mon("B3"))))
        assertFalse(canActivate(both, listOf(shown(mon("B1")), mon("B2"))))
        assertTrue(canActivate(both, listOf(shown(mon("B1")), shown(mon("B2")))))
    }

    @Test
    fun `a mandatory trigger that needs a monster in the opponent's hand does not fire while none is shown`() = runBlocking {
        val def = monsterDef("読心の番人", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF), oppHas()),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
        ))))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 1))
        assertTrue(issue.message, issue.message.endsWith("それ以外のときは、この効果は発動しません。"))
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.hand += mon("Bの兵").also { it.ownerIndex = 1; if (show) shown(it) }
            a.monsterZones[0] = inst(def).also { it.ownerIndex = 0 }
            val heal = testSpell("回復", RecoverAction(PlayerRef.SELF, 100)).also { it.ownerIndex = 0; a.hand += it }
            assertTrue(engine.activateCard(heal, a))
            assertEquals("shown=$show", if (show) 7500 else 8000, b.life)
        }
    }

    @Test
    fun `a mandatory phase effect that needs a monster in the opponent's deck does not fire while none is shown`() = runBlocking {
        val def = monsterDef("読心の鐘", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(PhaseCondition(listOf(Phase.END), PlayerRef.BOTH), oppHas(zone = ZoneType.DECK)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
        ))))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 1))
        assertTrue(issue.message, issue.message.endsWith("それ以外のときは、この効果は発動しません。"))
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { mon("Aの山札$it") }
            b.deck += List(3) { mon("Bの山札$it").also { c -> c.ownerIndex = 1; if (show) shown(c) } }
            a.monsterZones[0] = inst(def).also { it.ownerIndex = 0 }
            engine.endTurnImmediately()
            assertEquals("shown=$show: ${state.log.takeLast(5)}", if (show) 7500 else 8000, b.life)
        }
    }

    @Test
    fun `a common condition stops the card activation and every effect while the cards are hidden`() {
        val def = spellDef("読心の書", EffectText(
            conditions = listOf(oppHas()),
            clauses = listOf(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        ))
        val issue = assertNote(coded(def), IssueTarget.Common(EffectPart.CONDITION, 0))
        assertTrue(issue.message, issue.message.endsWith("この【条件】は共通なので、それ以外のときは、このカードの効果はどれも発動しません。"))
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { mon("Aの山札$it") }
            b.hand += mon("Bの兵").also { it.ownerIndex = 1; if (show) shown(it) }
            val card = inst(def).also { it.ownerIndex = 0; a.hand += it }
            assertEquals("shown=$show", show, engine.canActivateCardItself(card, a))
            assertEquals("shown=$show", show, engine.isActivatable(card, a))
        }
    }

    @Test
    fun `a negated condition on the opponent's hand holds only when no card there is hidden`() {
        val def = drawer(oppHas(negate = true))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、「無い」を求めるこの【条件】は、相手の手札に" +
                "公開されていないカードが1枚でもあると満たされません。そのときは、この効果は発動できません。",
            issue.message
        )
        assertFalse("B holds no monster, but A cannot see that", canActivate(def, listOf(spl("Bの魔法"))))
        assertTrue("B's hand is empty", canActivate(def, emptyList()))
        assertTrue("B's spell is shown", canActivate(def, listOf(shown(spl("Bの魔法")))))
        assertFalse("B's shown card fits", canActivate(def, listOf(shown(mon("Bの兵")))))
    }

    @Test
    fun `inside an either-or only that side is said, and the other side still works`() {
        val def = drawer(AnyOfCondition(listOf(oppHas(), LifeCondition(PlayerRef.SELF, Cmp.LE, 8000))))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、「または」の中のこの条件は、当てはまるカードが" +
                "公開されている間しか満たされません。「または」のほかの条件では満たせます。",
            issue.message
        )
        assertTrue("the life side holds", canActivate(def, listOf(mon("Bの兵"))))
        val lifeLow = drawer(AnyOfCondition(listOf(oppHas(), LifeCondition(PlayerRef.SELF, Cmp.LE, 100))))
        assertFalse(canActivate(lifeLow, listOf(mon("Bの兵"))))
        assertTrue(canActivate(lifeLow, listOf(shown(mon("Bの兵")))))
    }

    @Test
    fun `both players' hands count the own hand and only the shown cards of the opponent`() {
        val def = drawer(oppHas(who = PlayerRef.BOTH))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この【条件】は、相手の手札のカードを、" +
                "公開されているものしか数えません。",
            issue.message
        )
        assertTrue("A's own monster counts", canActivate(def, listOf(spl("Bの魔法")), aHand = listOf(mon("Aの兵"))))
        assertFalse("B's hidden monster does not", canActivate(def, listOf(mon("Bの兵")), aHand = listOf(spl("Aの魔法"))))
        // 手札と墓地：墓地のカードは数え、手札は公開されたものだけ。
        val withGrave = drawer(oppHas(zones = listOf(ZoneType.HAND, ZoneType.GRAVEYARD)))
        assertTrue(assertNote(coded(withGrave), IssueTarget.Clause(0, EffectPart.CONDITION, 0)).message.contains("公開されているものしか数えません"))
    }

    @Test
    fun `an effect given by a continuous grant is warned at the grant and does not glow while the cards are hidden`() {
        val given = EffectClause(conditions = listOf(oppHas()), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        val giver = spellDef("読心の加護", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), given))
        ))))
        val issue = assertNote(coded(giver), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(issue.inGrantedEffect)
        assertTrue(issue.message, issue.message.startsWith("与える効果の【条件】：相手の手札のカードの中身は、"))
        assertTrue(issue.message, issue.message.endsWith("それ以外のときは、与える効果は発動しません。"))
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { mon("Aの山札$it") }
            b.hand += mon("Bの兵").also { it.ownerIndex = 1; if (show) shown(it) }
            a.spellTrapZones[0] = inst(giver).also { it.ownerIndex = 0 }
            val receiver = mon("受け手").also { it.ownerIndex = 0; a.monsterZones[0] = it }
            assertEquals("shown=$show", show, engine.isActivatable(receiver, a))
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 注意が出ない：いちばん近い働く書き方
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `own hand, the opponent's graveyard and a plain card count are not warned and are read`() {
        val own = drawer(oppHas(who = PlayerRef.SELF))
        assertTrue(coded(own).isEmpty())
        assertTrue(canActivate(own, emptyList(), aHand = listOf(mon("Aの兵"))))
        val grave = drawer(oppHas(zone = ZoneType.GRAVEYARD))
        assertTrue(coded(grave).isEmpty())
        val count = drawer(oppHas(filters = emptyList()))
        assertTrue("a count of hidden cards reads no content", coded(count).isEmpty())
        assertTrue(canActivate(count, listOf(mon("Bの兵"))))
        val position = drawer(oppHas(filters = listOf(PositionFilter(Position.ATTACK))))
        assertTrue("the position is not content", coded(position).isEmpty())
        val counters = drawer(CounterCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), cmp = Cmp.GE, value = 1))
        assertTrue("cards in a hand carry no counters: the reading changes nothing", coded(counters).isEmpty())
        assertTrue(coded(drawer(oppHas(atLeast = 0))).isEmpty())
    }

    @Test
    fun `a negated condition with a filter that is not content is not warned`() {
        // 表示形式は本物を読むので、公開されていないカードを数えるとは言い切れない。
        val def = drawer(oppHas(filters = listOf(KindFilter(CardKind.MONSTER), PositionFilter(Position.ATTACK)), negate = true))
        assertTrue(coded(def).isEmpty())
    }

    @Test
    fun `an on-activation effect's own condition reads the real cards and is not warned`() = runBlocking {
        val onActivation = spellDef("読心の儀", EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1))),
            EffectClause(mode = ActivationMode.ON_ACTIVATION, conditions = listOf(oppHas()), actions = listOf(RecoverAction(PlayerRef.SELF, 500)))
        )))
        assertTrue(coded(onActivation).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { mon("Aの山札$it") }
        b.hand += mon("Bの兵").also { it.ownerIndex = 1 }
        val card = inst(onActivation).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertEquals("the resolution reads B's real monster", 8500, a.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 場合分け：見積もりは、どれかが必ず当てはまる場合分けを求める（GameEngine estimateBranches）
    // ---------------------------------------------------------------------------------------------------------------

    private fun branchEffect(vararg branches: EffectBranch, mode: ActivationMode = ActivationMode.OPTIONAL, first: Action = RecoverAction(PlayerRef.SELF, 1)) =
        EffectText(clauses = listOf(EffectClause(mode = mode, actions = listOf(first), branches = branches.toList())))

    private val ifMonster = EffectBranch(conditions = listOf(oppHas()), actions = listOf(RecoverAction(PlayerRef.SELF, 500)))

    @Test
    fun `an effect whose only branch reads the opponent's hidden hand glows only while the card is shown`() {
        val def = monsterDef("読心の占い", branchEffect(ifMonster))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、発動できるかを決めるときには、この場合分けは、" +
                "当てはまるカードが公開されている間しか、当てはまるとは数えません。この効果は、場合分けのどれかが当てはまると決まっている" +
                "ときにしか発動できません。効果を処理するときは、本物のカードで当てはまるかを決めます。",
            issue.message
        )
        assertFalse("B holds a monster, but A cannot see it", canActivate(def, listOf(mon("Bの兵"))))
        assertFalse(canActivate(def, emptyList()))
        assertTrue(canActivate(def, listOf(shown(mon("Bの兵")))))
        // 「無い」を求める場合分け：公開されていないカードがあれば、当てはまると決まらない。
        val none = monsterDef("読心の占い", branchEffect(EffectBranch(conditions = listOf(oppHas(negate = true)), actions = listOf(RecoverAction(PlayerRef.SELF, 500)))))
        assertTrue(assertNote(coded(none), IssueTarget.Clause(0, EffectPart.CONDITION, 0, 0)).message.contains("「無い」を求める【条件】なので、相手の手札に公開されていないカードが1枚でもあると"))
        assertFalse(canActivate(none, listOf(spl("Bの魔法"))))
        assertTrue(canActivate(none, emptyList()))
        // 2つとも：ほかの場合分けも同じ、と言う。
        val two = monsterDef("読心の占い", branchEffect(ifMonster, ifMonster.copy(conditions = listOf(oppHas(zone = ZoneType.DECK)))))
        coded(two).forEach { assertTrue(it.message, it.message.contains("ほかの場合分けも、相手のカードを中身で読むので同じです。")) }
        assertEquals(2, coded(two).size)
        assertFalse(canActivate(two, listOf(mon("Bの兵"))))
    }

    @Test
    fun `a spell whose on-activation branch reads the opponent's hidden hand cannot be activated while it is hidden`() {
        val def = spellDef("読心の書", branchEffect(ifMonster, mode = ActivationMode.ON_ACTIVATION))
        val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.CONDITION, 0, 0))
        assertTrue(issue.message, issue.message.contains("このカードは、場合分けのどれかが当てはまると決まっているときにしか発動できません。"))
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.hand += mon("Bの兵").also { it.ownerIndex = 1; if (show) shown(it) }
            val card = inst(def).also { it.ownerIndex = 0; a.hand += it }
            assertEquals("shown=$show", show, engine.canActivateCardItself(card, a))
        }
    }

    @Test
    fun `a branch after a step that returns seen cards to the opponent's hand is not warned, because the estimate counts them`() {
        // 生成カードの対戦で見つけた：見積もりは、場で見えていたカードを相手の手札へ戻したあとの場合分けで、それを中身の分かる
        // カードとして数える（見えないカードは問い合わせを始めたときに決まる）。B の手札が見えないままでも発動できる。
        val bounce = monsterDef("読心の返し", branchEffect(ifMonster, first = ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1))))
        assertTrue(coded(bounce).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.hand += mon("Bの手札").also { it.ownerIndex = 1 }
        b.monsterZones[0] = mon("Bの兵").also { it.ownerIndex = 1 }
        val card = inst(bounce).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        assertTrue("the returned monster counts as seen", engine.isActivatable(card, a))
        // 同じ場合分けで、前の手順が戻さない（回復する）なら、注意が出て、発動できない。
        assertFalse(canActivate(monsterDef("読心の占い", branchEffect(ifMonster)), listOf(mon("Bの兵"))))
    }

    @Test
    fun `a branch next to one that can apply, or after a damage step, is not warned, and the resolution reads the real cards`() = runBlocking {
        val withOther = spellDef("読心の占い", branchEffect(ifMonster, EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertTrue(coded(withOther).isEmpty())
        val afterDamage = spellDef("読心の雷", branchEffect(ifMonster, first = DamageAction(PlayerRef.OPPONENT, 100)))
        assertTrue("the estimate can stop at the damage", coded(afterDamage).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { mon("Aの山札$it") }
        b.hand += mon("Bの兵").also { it.ownerIndex = 1 }
        val card = inst(withOther).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertEquals("the first branch applies to B's real monster", 8501, a.life)
        assertEquals("the second branch did not run", 0, a.hand.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 決定 D1：相手の手札・デッキから選ぶ手順は、見えないカードを全部並べる。「選ばれません」と言う注意が、まだ本当か
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `under D1 the opponent's hidden hand is still not offered where a warning says it is not chosen`() = runBlocking {
        // OFF_FIELD_PARTLY：攻撃力を変える手順は、手札のカードを選ばない（見えないカードも、手札にあることは見えている：R10-5）。
        val weaken = spellDef("弱体の術", EffectText(clauses = listOf(EffectClause(actions = listOf(ModifyStatAction(
            CardScope(who = PlayerRef.OPPONENT, zones = listOf(ZoneType.MONSTER_ZONE, ZoneType.HAND), count = 1), StatKind.ATK, delta = -500))))))
        val partly = issues(weaken).single { it.code == IssueCode.OFF_FIELD_PARTLY }.message
        assertTrue(partly, partly.contains("「手札」のカードは選ばれません"))
        // ACTIVATE_BOTH_SIDES：「カードを発動する」は、相手のカードを選ばない。
        val wake = spellDef("呼び覚まし", EffectText(clauses = listOf(EffectClause(actions = listOf(ActivateCardAction(
            CardScope(who = PlayerRef.BOTH, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)))))))
        val both = issues(wake).single { it.code == IssueCode.ACTIVATE_BOTH_SIDES }.message
        assertTrue(both, both.contains("相手のカードは選ばれません"))
        for (def in listOf(weaken, wake)) {
            val scripted = Scripted()
            val (state, engine) = scriptedGame(scripted)
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { mon("Aの山札$it") }
            val bHand = listOf(mon("Bの兵"), spl("Bの魔法")).onEach { it.ownerIndex = 1; b.hand += it }
            b.monsterZones[0] = mon("Bの場の兵").also { it.ownerIndex = 1 }
            a.hand += testSpell("Aの回復", RecoverAction(PlayerRef.SELF, 300)).also { it.ownerIndex = 0 }
            val card = inst(def).also { it.ownerIndex = 0; a.hand += it }
            assertTrue(def.name, engine.activateCard(card, a))
            val offered = scripted.asked.flatMap { it.candidates + it.info.hiddenCandidates }
            assertTrue("${def.name}: ${scripted.asked.map { it.prompt }}", scripted.asked.any { it.candidates.isNotEmpty() })
            assertTrue("${def.name} offered B's hidden hand", offered.none { c -> bHand.any { it === c } })
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 【コスト】で相手の手札・デッキのカードを中身で選ぶ（レビュー b7 の RF-3）
    // ---------------------------------------------------------------------------------------------------------------

    /** A の手札の魔法 [def] を、B の手札が [bHand] のとき A が発動できるか（B のデッキには3枚）。 */
    private fun spellActivatable(def: CardDef, bHand: List<CardInstance>): Boolean {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { mon("Aの山札$it") }
        b.deck += List(3) { mon("Bの山札$it") }
        bHand.forEach { it.ownerIndex = 1; b.hand += it }
        val card = inst(def).also { it.ownerIndex = 0; a.hand += it }
        return engine.isActivatable(card, a)
    }

    private fun oppHandCost(
        selection: SelectionMode = SelectionMode.CHOOSE,
        count: Int = 1,
        upTo: Boolean = false,
        who: PlayerRef = PlayerRef.OPPONENT,
        zone: ZoneType = ZoneType.HAND,
        filters: List<CardFilter> = listOf(KindFilter(CardKind.MONSTER))
    ) = CardScope(who = who, zone = zone, filters = filters, selection = selection, count = count, upTo = upTo)

    /** 【コスト】[cost] を払って1枚ドローする、手札で発動する魔法（効果は「任意」）。 */
    private fun payer(cost: Cost) = spellDef("読心の代価", EffectText(clauses = listOf(EffectClause(
        costs = listOf(cost), actions = listOf(DrawAction(PlayerRef.SELF, 1))
    ))))

    @Test
    fun `a cost that sends or shows a monster of the opponent's hand by content is warned and payable only while one is shown`() {
        for (cost in listOf(MoveCost(oppHandCost(), MoveDestination.GRAVEYARD), RevealCost(oppHandCost()))) {
            val def = payer(cost)
            val issue = assertNote(coded(def), IssueTarget.Clause(0, EffectPart.COST, 0))
            assertEquals(
                "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この【コスト】は、当てはまるカードが公開されている" +
                    "間しか払えません。それ以外のときは、この効果は発動できません。",
                issue.message
            )
            assertFalse("$cost: B holds a monster, but A cannot see it", spellActivatable(def, listOf(mon("Bの兵"))))
            assertTrue("$cost: the monster is shown", spellActivatable(def, listOf(shown(mon("Bの兵")))))
            assertFalse("$cost: a shown spell does not fit", spellActivatable(def, listOf(shown(spl("Bの魔法")), mon("Bの兵"))))
            // 対戦で確かめる言い分：相手の手札が1枚も公開されていない間、この効果は発動しない。
            val gate = hiddenReadClaims(def).gate.single()
            assertEquals(setOf(0), gate.effects)
            assertEquals(setOf(ZoneType.HAND), gate.zones)
            assertFalse(gate.negated)
        }
        // 2枚・「全て」・デッキ。
        val two = payer(MoveCost(oppHandCost(count = 2), MoveDestination.BANISHED))
        assertTrue(assertNote(coded(two), IssueTarget.Clause(0, EffectPart.COST, 0)).message.contains("当てはまるカードが2枚以上公開されている間しか払えません。"))
        assertFalse(spellActivatable(two, listOf(shown(mon("B1")), mon("B2"))))
        assertTrue(spellActivatable(two, listOf(shown(mon("B1")), shown(mon("B2")))))
        val all = payer(MoveCost(oppHandCost(selection = SelectionMode.ALL), MoveDestination.GRAVEYARD))
        assertTrue(assertNote(coded(all), IssueTarget.Clause(0, EffectPart.COST, 0)).message.contains("当てはまるカードが公開されている間しか払えません。"))
        assertFalse(spellActivatable(all, listOf(mon("B1"), mon("B2"))))
        assertTrue(spellActivatable(all, listOf(shown(mon("B1")), mon("B2"))))
        val deck = payer(MoveCost(oppHandCost(zone = ZoneType.DECK), MoveDestination.GRAVEYARD))
        assertTrue(assertNote(coded(deck), IssueTarget.Clause(0, EffectPart.COST, 0)).message.startsWith("相手のデッキのカードの中身は、"))
        assertFalse("B's deck holds three monsters, all hidden", spellActivatable(deck, emptyList()))
    }

    @Test
    fun `a common cost and a cost on both hands are said the way the engine reads them`() {
        // 共通の【コスト】：掛かる効果（ここでは起動効果1つ）が発動できない。
        val common = monsterDef("読心の徴収", EffectText(
            costs = listOf(MoveCost(oppHandCost(), MoveDestination.GRAVEYARD)),
            clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        ))
        val issue = assertNote(coded(common), IssueTarget.Common(EffectPart.COST, 0))
        assertTrue(issue.message, issue.message.endsWith(
            "この【コスト】は共通なので、それ以外のときは、この【コスト】が掛かる効果は、どれも発動できません。"))
        assertFalse(canActivate(common, listOf(mon("Bの兵"))))
        assertTrue(canActivate(common, listOf(shown(mon("Bの兵")))))
        assertEquals(setOf(0), hiddenReadClaims(common).gate.single().effects)
        // お互いの手札：自分の手札は数え、相手の手札は公開されているものだけを数える。言い分は無い（自分のカードで払える）。
        val both = monsterDef("読心の両替", EffectText(clauses = listOf(EffectClause(
            costs = listOf(MoveCost(oppHandCost(who = PlayerRef.BOTH), MoveDestination.GRAVEYARD)),
            actions = listOf(DrawAction(PlayerRef.SELF, 1))
        ))))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、発動できるかを決めるときは、この【コスト】に使える" +
                "カードとして、相手の手札のカードは公開されているものしか数えません。",
            assertNote(coded(both), IssueTarget.Clause(0, EffectPart.COST, 0)).message
        )
        assertFalse(canActivate(both, listOf(mon("Bの兵"))))
        assertTrue("A's own monster pays", canActivate(both, listOf(mon("Bの兵")), aHand = listOf(mon("Aの兵"))))
        assertTrue(hiddenReadClaims(both).gate.isEmpty())
    }

    @Test
    fun `costs that never count the opponent's hidden cards are not warned, and they are paid`() {
        // 「〜まで」で動かすコストは、1枚も無ければ払わずに発動できる。「全て」を見せるコストは、いつでも払える。
        val upTo = payer(MoveCost(oppHandCost(upTo = true), MoveDestination.GRAVEYARD))
        val revealAll = payer(RevealCost(oppHandCost(selection = SelectionMode.ALL)))
        // 自分の手札・相手の墓地・中身を読まない枚数だけ。
        val own = payer(MoveCost(oppHandCost(who = PlayerRef.SELF), MoveDestination.GRAVEYARD))
        val grave = payer(MoveCost(oppHandCost(zone = ZoneType.GRAVEYARD), MoveDestination.BANISHED))
        val plain = payer(MoveCost(oppHandCost(filters = emptyList()), MoveDestination.GRAVEYARD))
        // 【発動時】の効果だけのコストは、払えなければその効果を飛ばして、カードの発動は通る。
        val onActivation = spellDef("読心の儀", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.ON_ACTIVATION, costs = listOf(MoveCost(oppHandCost(), MoveDestination.GRAVEYARD)),
            actions = listOf(DrawAction(PlayerRef.SELF, 1))
        ))))
        for (def in listOf(upTo, revealAll, own, grave, plain, onActivation)) {
            assertTrue("${def.effect}: ${coded(def).map { it.text }}", coded(def).isEmpty())
            assertTrue(hiddenReadClaims(def).gate.isEmpty())
        }
        assertTrue("pays nothing while B's monster is hidden", spellActivatable(upTo, listOf(mon("Bの兵"))))
        assertTrue(spellActivatable(revealAll, listOf(mon("Bの兵"))))
        assertTrue("the number of cards in B's hand is public", spellActivatable(plain, listOf(mon("Bの兵"))))
        assertTrue("the card activation does not wait for the cost", spellActivatable(onActivation, listOf(mon("Bの兵"))))
    }

    @Test
    fun `starter and golden library cards get no hidden-read note`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val golden = json.decodeFromString(Library.serializer(), javaClass.classLoader!!.getResource("library-golden.json")!!.readText())
        for (lib in listOf(DefaultData.seed(), golden)) {
            lib.cards.forEach { card ->
                val found = validateCard(card, lib.master, lib).filter { it.code == IssueCode.HIDDEN_CONDITION }
                assertTrue("${card.name}: ${found.map { it.text }}", found.isEmpty())
            }
        }
    }
}
