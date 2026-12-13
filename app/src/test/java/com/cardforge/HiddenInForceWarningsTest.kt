package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定 D2（引き継ぎメモ y2 の 17.3）の注意を、本物のエンジンで確かめる：働き続けるもの（永続の効果の【条件】・範囲・攻撃力と
 * 守備力の増減の量）は、その効果を操る人が知っているカードの中身しか読まない。相手の手札・デッキのカードは、公開されて
 * いなければ中身を読むフィルタに当てはまらない（「無い」を求める【条件】でも数えない）。
 * [IssueCode.HIDDEN_CONDITION]（永続の効果の【条件】）と [IssueCode.HIDDEN_IN_FORCE]（範囲・量）。
 */
class HiddenInForceWarningsTest {

    private val master = MasterData()

    private fun issues(card: CardDef) = validateCard(card, master, Library(master = master, cards = listOf(card)))
    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText, atk: Int = 1000) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText) = CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect)

    private fun inst(def: CardDef) = CardInstance(newId(), def)
    private fun mon(name: String, level: Int = 4, atk: Int = 1200) = testCard(name, CardKind.MONSTER, level = level, atk = atk)
    private fun spl(name: String) = testSpell(name, RecoverAction(PlayerRef.SELF, 1))
    private fun shown(card: CardInstance) = card.also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }

    private fun handOf(who: PlayerRef = PlayerRef.OPPONENT, filters: List<CardFilter> = listOf(KindFilter(CardKind.MONSTER)), zones: List<ZoneType> = listOf(ZoneType.HAND)) =
        CardScope(who = who, zones = zones, filters = filters, selection = SelectionMode.ALL)

    private val ownMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun assertNote(found: List<CardIssue>, target: IssueTarget): CardIssue {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one note at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse(issue!!.blocksSaving)
        assertFalse(issue.neverWorks)
        assertFalse(issue.effectNeverRuns)
        assertTrue(issue.message, issue.message.endsWith("。"))
        assertFalse("says what the card does: ${issue.message}", issue.message.contains("ください"))
        return issue
    }

    /** A の場に [def]（モンスターならモンスターゾーン、魔法なら魔法・罠ゾーン）と兵1体、B の手札に [bHand]。兵の攻撃力。 */
    private fun soldierAtk(def: CardDef, bHand: List<CardInstance>, aHand: List<CardInstance> = emptyList()): Int {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        bHand.forEach { it.ownerIndex = 1; b.hand += it }
        aHand.forEach { it.ownerIndex = 0; a.hand += it }
        val card = inst(def).also { it.ownerIndex = 0 }
        if (def.kind == CardKind.MONSTER) a.monsterZones[0] = card else a.spellTrapZones[0] = card
        val soldier = mon("兵", atk = 1000).also { it.ownerIndex = 0; a.monsterZones[1] = it }
        return engine.atkOf(soldier)
    }

    private fun boostIf(condition: Condition) = monsterDef("読心の守り手", EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.CONTINUOUS, conditions = listOf(condition),
        actions = listOf(ModifyStatAction(ownMonsters, StatKind.ATK, delta = 1000))
    ))))

    // ---------------------------------------------------------------------------------------------------------------
    // 永続の効果の【条件】
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a continuous effect that needs a monster in the opponent's hand works only while one is shown`() {
        val def = boostIf(CardExistsCondition(handOf()))
        val issue = assertNote(coded(def, IssueCode.HIDDEN_CONDITION), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この【条件】は、当てはまるカードが公開されている間しか" +
                "満たされません。それ以外のときは、この効果は働きません。",
            issue.message
        )
        assertEquals("B holds a monster, hidden", 1000, soldierAtk(def, listOf(mon("Bの兵"))))
        assertEquals(2000, soldierAtk(def, listOf(shown(mon("Bの兵")))))
    }

    @Test
    fun `a continuous effect that needs no monster in the opponent's hand counts no hidden card`() {
        val def = boostIf(CardExistsCondition(handOf(), negate = true))
        val issue = assertNote(coded(def, IssueCode.HIDDEN_CONDITION), IssueTarget.Clause(0, EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、「無い」を求めるこの【条件】は、相手の手札の" +
                "公開されていないカードを数えません。当てはまるカードが公開されていなければ、いつも満たされます。",
            issue.message
        )
        assertEquals("B's hidden monster is not counted", 2000, soldierAtk(def, listOf(mon("Bの兵"))))
        assertEquals(1000, soldierAtk(def, listOf(shown(mon("Bの兵")))))
        assertEquals(2000, soldierAtk(def, listOf(shown(spl("Bの魔法")))))
    }

    @Test
    fun `a common negated condition is told for activation and for the effect in force, which read it differently`() {
        val def = monsterDef("読心の双子", EffectText(
            conditions = listOf(CardExistsCondition(handOf(), negate = true)),
            clauses = listOf(
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(ownMonsters, StatKind.ATK, delta = 1000)))
            )
        ))
        val issue = assertNote(coded(def, IssueCode.HIDDEN_CONDITION), IssueTarget.Common(EffectPart.CONDITION, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、発動できるかを決めるときは、「無い」を求めるこの【条件】は、" +
                "相手の手札に公開されていないカードが1枚でもあると満たされません。この【条件】は共通なので、そのときは、このカードの効果は" +
                "どれも発動しません。働いている効果では、「無い」を求めるこの【条件】は、相手の手札の公開されていないカードを数えません。" +
                "当てはまるカードが公開されていなければ、いつも満たされます。",
            issue.message
        )
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { mon("Aの山札$it") }
        b.hand += spl("Bの魔法").also { it.ownerIndex = 1 }
        val card = inst(def).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        assertFalse("activation: a hidden card may be a monster", engine.isActivatable(card, a))
        assertEquals("in force: a hidden card is not counted", 2000, engine.atkOf(card))
        val common = monsterDef("読心の双子", def.effect!!.copy(conditions = listOf(CardExistsCondition(handOf()))))
        assertTrue(assertNote(coded(common, IssueCode.HIDDEN_CONDITION), IssueTarget.Common(EffectPart.CONDITION, 0)).message
            .endsWith("この【条件】は共通なので、それ以外のときは、このカードの効果はどれも発動・適用されません。"))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 攻撃力・守備力の増減の量
    // ---------------------------------------------------------------------------------------------------------------

    private fun countBoost(scope: CardScope, base: Int = 0) = spellDef("読心の加護", EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.CONTINUOUS,
        actions = listOf(ModifyStatAction(ownMonsters, StatKind.ATK, deltaValue = CountValue(scope, multiplier = 500, base = base)))
    ))))

    @Test
    fun `an ATK boost counting monsters in the opponent's hand counts only the shown ones`() {
        val def = countBoost(handOf())
        val issue = assertNote(coded(def, IssueCode.HIDDEN_IN_FORCE), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この増減の量を決めるカードの枚数は、公開されている" +
                "カードしか数えません。当てはまるカードが公開されていなければ、0枚として数えます。",
            issue.message
        )
        assertEquals(1000, soldierAtk(def, listOf(mon("B1"), mon("B2"))))
        assertEquals(1500, soldierAtk(def, listOf(shown(mon("B1")), mon("B2"))))
        // 「お互い」：自分の手札は数え、相手のは公開されたものだけ。
        val both = countBoost(handOf(who = PlayerRef.BOTH))
        assertTrue(assertNote(coded(both, IssueCode.HIDDEN_IN_FORCE), IssueTarget.Clause(0, EffectPart.STEP, 0)).message
            .endsWith("そのため、この増減の量を決めるカードの枚数は、相手の手札のカードを、公開されているものしか数えません。"))
        assertEquals(1500, soldierAtk(both, listOf(mon("B1")), aHand = listOf(mon("A1"))))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 永続の効果の範囲
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a replacement for the opponent's hand monsters does not reach a hidden one`() = runBlocking {
        val replace = spellDef("読心の結界", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(ReplaceDestinationAction(handOf(), MoveDestination.BANISHED))
        ))))
        val issue = assertNote(coded(replace, IssueCode.HIDDEN_IN_FORCE), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この処理は、公開されているカードにしか働きません。",
            issue.message
        )
        for (show in listOf(false, true)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            val bMonster = mon("Bの兵").also { it.ownerIndex = 1; if (show) shown(it); b.hand += it }
            a.spellTrapZones[0] = inst(replace).also { it.ownerIndex = 0 }
            val discard = testSpell("手札破壊", DiscardAction(PlayerRef.OPPONENT, 1)).also { it.ownerIndex = 0; a.hand += it }
            assertTrue(engine.activateCard(discard, a))
            assertEquals("shown=$show", show, b.banished.any { it === bMonster })
            assertEquals("shown=$show", !show, b.graveyard.any { it === bMonster })
        }
    }

    @Test
    fun `an ATK change and a scope of both hands reach own cards and only the opponent's shown ones`() {
        val weaken = spellDef("読心の呪い", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(handOf(who = PlayerRef.BOTH), StatKind.ATK, delta = -500))
        ))))
        val issue = assertNote(coded(weaken, IssueCode.HIDDEN_IN_FORCE), IssueTarget.Clause(0, EffectPart.STEP, 0))
        assertTrue(issue.message, issue.message.endsWith("そのため、この処理は、相手の手札のカードには、公開されているものにしか働きません。"))
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val bHidden = mon("B1").also { it.ownerIndex = 1; b.hand += it }
        val bShown = shown(mon("B2")).also { it.ownerIndex = 1; b.hand += it }
        val aOwn = mon("A1").also { it.ownerIndex = 0; a.hand += it }
        a.spellTrapZones[0] = inst(weaken).also { it.ownerIndex = 0 }
        assertEquals(1200, engine.atkOf(bHidden))
        assertEquals(700, engine.atkOf(bShown))
        assertEquals(700, engine.atkOf(aOwn))
    }

    @Test
    fun `a continuous effect given by a grant is told at the grant`() {
        val given = EffectClause(mode = ActivationMode.CONTINUOUS, conditions = listOf(CardExistsCondition(handOf())),
            actions = listOf(ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, deltaValue = CountValue(handOf(), multiplier = 100))))
        val giver = spellDef("読心の授け", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(GrantEffectAction(ownMonsters, given))
        ))))
        val condition = coded(giver, IssueCode.HIDDEN_CONDITION).single()
        assertTrue(condition.inGrantedEffect)
        assertTrue(condition.message, condition.message.startsWith("与える効果の【条件】：相手の手札のカードの中身は、"))
        assertTrue(condition.message, condition.message.endsWith("それ以外のときは、与える効果は働きません。"))
        val amount = coded(giver, IssueCode.HIDDEN_IN_FORCE).single()
        assertTrue(amount.inGrantedEffect)
        assertTrue(amount.message, amount.message.startsWith("与える効果の1つ目の処理：相手の手札のカードの中身は、"))
        assertFalse("given effects make no claim of the giver", hiddenReadClaims(giver).unreached)
    }

    /**
     * 攻撃の封じと「破壊されない」耐性は、手札・デッキのカードには、公開されていても働かない（レビュー b7 の RF-4：「公開されている
     * カードにしか働きません」と言っていた）。場所の注意（[IssueCode.OFF_FIELD_TARGET]・[IssueCode.OFF_FIELD_PARTLY]）が、何も
     * しないことを言う。「対象にならない」耐性は手札のカードを選ぶときにも効くので、これまでどおり公開されているカードの注意。
     */
    @Test
    fun `an attack lock or destruction protection on the opponent's hand is said to do nothing there, not to work on shown cards`() = runBlocking {
        val lock = monsterDef("読心の足止め", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(PreventAttackAction(handOf()))
        ))))
        val guard = monsterDef("読心の守り", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantProtectionAction(handOf(), ProtectionKind.EFFECT_DESTRUCTION, PlayerRef.BOTH))
        ))))
        val battle = monsterDef("読心の盾", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(GrantProtectionAction(handOf(), ProtectionKind.BATTLE_DESTRUCTION))
        ))))
        val texts = mapOf(
            lock to "「攻撃できなくする」はモンスターゾーンのモンスターにだけ働きます。対象の場所が「手札」なので、この処理は何もしません。" +
                "対象の場所にモンスターゾーンを選んでください。",
            guard to "「効果では破壊されない」耐性はフィールドのカードにだけ働きます。対象の場所が「手札」なので、この処理は何もしません。" +
                "対象の場所にフィールドを選んでください。",
            battle to "「戦闘では破壊されない」耐性はモンスターゾーンのモンスターにだけ働きます。対象の場所が「手札」なので、" +
                "この処理は何もしません。対象の場所にモンスターゾーンを選んでください。"
        )
        for ((def, text) in texts) {
            assertTrue("${def.name}: ${coded(def, IssueCode.HIDDEN_IN_FORCE).map { it.text }}", coded(def, IssueCode.HIDDEN_IN_FORCE).isEmpty())
            val off = coded(def, IssueCode.OFF_FIELD_TARGET).single()
            assertEquals(IssueTarget.Clause(0, EffectPart.STEP, 0), off.target)
            assertEquals(text, off.message)
            assertFalse("a continuous effect is never activated", off.effectNeverRuns)
        }
        // エンジン：耐性が届いている（公開されている）B の手札のモンスターも、効果で破壊される。
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.monsterZones[0] = inst(guard).also { it.ownerIndex = 0 }
            val victim = shown(mon("Bの兵")).also { it.ownerIndex = 1; b.hand += it }
            assertTrue("the protection reaches the shown card", engine.hasProtection(victim, ProtectionKind.EFFECT_DESTRUCTION))
            val breaker = testSpell("手札破壊", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.ALL)))
                .also { it.ownerIndex = 0; a.hand += it }
            assertTrue(engine.activateCard(breaker, a))
            assertTrue("the shown, 'protected' hand monster was destroyed anyway", b.graveyard.any { it === victim })
        }
        // エンジン：攻撃の封じは手札のカードに届くが、手札のカードは攻撃しない。場に出れば、もう範囲（相手の手札）の外。
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.monsterZones[0] = inst(lock).also { it.ownerIndex = 0 }
            val held = shown(mon("Bの兵")).also { it.ownerIndex = 1; b.hand += it }
            assertTrue(engine.isAttackLocked(held))
            b.hand.remove(held)
            b.monsterZones[0] = held
            assertFalse("on the field it is no longer in the locked scope", engine.isAttackLocked(held))
        }
        // 手札とモンスターゾーンの両方：場所の注意だけ（手札のカードには働かない）。
        val both = monsterDef("読心の封鎖", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            actions = listOf(PreventAttackAction(handOf(zones = listOf(ZoneType.HAND, ZoneType.MONSTER_ZONE))))
        ))))
        assertTrue(coded(both, IssueCode.HIDDEN_IN_FORCE).isEmpty())
        assertEquals(
            "「攻撃できなくする」はモンスターゾーンのモンスターにだけ働きます。対象の場所のうち、「手札」のカードには働きません。" +
                "フィールドのカードだけのつもりなら、対象の場所から「手札」を外してください。",
            coded(both, IssueCode.OFF_FIELD_PARTLY).single().message
        )
        // 自分の手札でも同じ（中身の読み方とは別の話）。
        val own = monsterDef("自縛", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(PreventAttackAction(handOf(who = PlayerRef.SELF)))
        ))))
        assertEquals(1, coded(own, IssueCode.OFF_FIELD_TARGET).size)
        // 与える効果の中の永続の処理も。
        val giver = spellDef("読心の授け2", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantEffectAction(ownMonsters, EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(PreventAttackAction(handOf())))))
        ))))
        val given = coded(giver, IssueCode.OFF_FIELD_TARGET).single()
        assertTrue(given.inGrantedEffect)
        assertTrue(given.message, given.message.startsWith("与える効果の1つ目の処理：「攻撃できなくする」は"))
        assertTrue(coded(giver, IssueCode.HIDDEN_IN_FORCE).isEmpty())

        // 「対象にならない」耐性は、手札のカードを選ぶときにも効く：公開されているカードの注意のまま、場所の注意は無い。
        val untargeted = monsterDef("読心の隠れ蓑", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, actions = listOf(GrantProtectionAction(handOf(), ProtectionKind.NOT_TARGETED, PlayerRef.BOTH))
        ))))
        assertEquals(
            "相手の手札のカードの中身は、公開されている間しか分かりません。そのため、この処理は、公開されているカードにしか働きません。",
            assertNote(coded(untargeted, IssueCode.HIDDEN_IN_FORCE), IssueTarget.Clause(0, EffectPart.STEP, 0)).message
        )
        assertTrue(issues(untargeted).none { it.code == IssueCode.OFF_FIELD_TARGET || it.code == IssueCode.OFF_FIELD_PARTLY })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.monsterZones[0] = inst(untargeted).also { it.ownerIndex = 0 }
        val hidden = mon("B1").also { it.ownerIndex = 1; b.hand += it }
        val open = shown(mon("B2")).also { it.ownerIndex = 1; b.hand += it }
        assertTrue(engine.hasProtection(open, ProtectionKind.NOT_TARGETED, against = a))
        assertFalse(engine.hasProtection(hidden, ProtectionKind.NOT_TARGETED, against = a))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 注意が出ない：自分のカード・枚数だけ・公開されている場所・制限と許可
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `own hand, a plain count, the graveyard and counters are read and not warned`() {
        val own = boostIf(CardExistsCondition(handOf(who = PlayerRef.SELF)))
        assertTrue(issues(own).none { it.code == IssueCode.HIDDEN_CONDITION })
        assertEquals(2000, soldierAtk(own, emptyList(), aHand = listOf(mon("A1"))))
        val plain = countBoost(handOf(filters = emptyList()))
        assertTrue(issues(plain).none { it.code == IssueCode.HIDDEN_IN_FORCE })
        assertEquals("the number of cards is public", 2000, soldierAtk(plain, listOf(mon("B1"), spl("B2"))))
        val grave = countBoost(handOf(zones = listOf(ZoneType.GRAVEYARD)))
        assertTrue(issues(grave).none { it.code == IssueCode.HIDDEN_IN_FORCE })
        val counters = spellDef("読心の数え", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(ownMonsters, StatKind.ATK, deltaValue = CounterValue(handOf(), multiplier = 100)))))))
        assertTrue(issues(counters).none { it.code == IssueCode.HIDDEN_IN_FORCE })
    }

    @Test
    fun `a restriction by content reads the card being played and is not warned`() {
        val lock = spellDef("重き封印", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.NORMAL_SUMMON, listOf(LevelFilter(Cmp.GE, 5))))))))
        assertTrue(issues(lock).none { it.code == IssueCode.HIDDEN_IN_FORCE || it.code == IssueCode.HIDDEN_CONDITION })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val big = mon("Bの大", level = 6).also { it.ownerIndex = 1; b.hand += it }
        val small = mon("Bの小", level = 4).also { it.ownerIndex = 1; b.hand += it }
        a.spellTrapZones[0] = inst(lock).also { it.ownerIndex = 0 }
        assertFalse("B's own card is read when B plays it", engine.allowed(b, RestrictionKind.NORMAL_SUMMON, big))
        assertTrue(engine.allowed(b, RestrictionKind.NORMAL_SUMMON, small))
    }
}
