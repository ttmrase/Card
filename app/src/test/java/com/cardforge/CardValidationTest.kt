package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** カードの確認（model/CardValidation.kt）のテスト。 */
class CardValidationTest {

    private val seed = DefaultData.seed()
    private val master = seed.master.copy(counters = listOf(NamedEntry("counter-magic", "魔力カウンター")))
    private val library = seed.copy(master = master)

    private val token = CardDef("token-1", "羊トークン", CardKind.MONSTER, level = 1, isToken = true,
        attributeId = master.attributes[0].id, raceId = master.races[0].id)
    private val libraryWithToken = library.copy(cards = library.cards + token)

    private fun monster(effect: EffectText? = null) = CardDef(
        id = "m", name = "テストモンスター", kind = CardKind.MONSTER,
        attributeId = master.attributes[0].id, raceId = master.races[0].id, effect = effect
    )

    private fun spell(effect: EffectText? = null) = CardDef(id = "s", name = "テスト魔法", kind = CardKind.SPELL, effect = effect)

    private fun oneStep(action: Action, mode: ActivationMode = ActivationMode.OPTIONAL) =
        EffectText(clauses = listOf(EffectClause(mode = mode, actions = listOf(action))))

    private val draw = DrawAction(PlayerRef.SELF, 1)

    private fun issues(card: CardDef, lib: Library = libraryWithToken) = validateCard(card, lib.master, lib)

    private fun List<CardIssue>.blocking() = filter { it.blocksSaving }
    private fun List<CardIssue>.warnings() = filterNot { it.blocksSaving }

    @Test
    fun `none of the starter cards has a blocking problem or a warning`() {
        seed.cards.forEach { card ->
            val found = validateCard(card, seed.master, seed)
            assertTrue("${card.name}: ${found.map { it.text }}", found.blocking().isEmpty())
            assertTrue("${card.name}: ${found.map { it.text }}", found.isEmpty())
            assertTrue(checkBeforeSave(card, seed).canSave)
        }
    }

    @Test
    fun `an empty name blocks saving and points at the name field`() {
        val check = checkBeforeSave(monster().copy(name = "  "), library)
        assertFalse(check.canSave)
        assertEquals(IssueTarget.Field(CardField.NAME), check.first!!.target)
        assertEquals("カード名：カード名が空です。カード名を入力してください。", check.first!!.text)
    }

    @Test
    fun `a spell or trap without effect blocks saving, a plain monster does not`() {
        assertEquals(IssueTarget.Field(CardField.EFFECT), issues(spell()).blocking().single().target)
        assertEquals(IssueTarget.Field(CardField.EFFECT), issues(spell(EffectText())).blocking().single().target)
        val trap = spell().copy(kind = CardKind.TRAP, effect = EffectText(clauses = listOf(EffectClause())))
        assertTrue(issues(trap).blocking().any { it.target == IssueTarget.Field(CardField.EFFECT) })
        assertTrue(issues(monster()).isEmpty())
        // 効果欄を開いたが何も作っていないモンスターは、注意だけ。
        assertEquals(listOf(IssueTarget.Field(CardField.EFFECT)), issues(monster(EffectText())).warnings().map { it.target })
    }

    @Test
    fun `an effect number without any step blocks saving at that number`() {
        val effect = EffectText(clauses = listOf(EffectClause(actions = listOf(draw)), EffectClause()))
        val found = issues(monster(effect))
        assertEquals(IssueTarget.Clause(1), found.blocking().single().target)
        assertTrue(found.blocking().single().message.contains("効果②"))
        // 場合分けにだけ処理があれば、効果としては働く。
        val branchOnly = EffectText(clauses = listOf(EffectClause(branches = listOf(EffectBranch(actions = listOf(draw))))))
        assertTrue(issues(monster(branchOnly)).isEmpty())
    }

    @Test
    fun `a token step needs a token that exists and is a token`() {
        val target = IssueTarget.Clause(0, EffectPart.STEP, 0)
        val unchosen = issues(monster(oneStep(CreateTokenAction(tokenCardId = null))))
        assertEquals(target, unchosen.blocking().single().target)
        assertTrue(unchosen.single().message.contains("選ばれていません"))

        val deleted = issues(monster(oneStep(CreateTokenAction(tokenCardId = "gone"))))
        assertEquals(target, deleted.blocking().single().target)

        val notToken = issues(monster(oneStep(CreateTokenAction(tokenCardId = seed.cards[1].id))))
        assertTrue(notToken.blocking().single().message.contains(seed.cards[1].name))

        assertTrue(issues(monster(oneStep(CreateTokenAction(tokenCardId = token.id)))).isEmpty())
    }

    @Test
    fun `a step inside a branch is located by effect, branch and step`() {
        val effect = EffectText(
            clauses = listOf(
                EffectClause(actions = listOf(draw)),
                EffectClause(
                    actions = listOf(draw),
                    branches = listOf(
                        EffectBranch(actions = listOf(draw)),
                        EffectBranch(actions = listOf(draw, CreateTokenAction()))
                    )
                )
            )
        )
        val issue = issues(monster(effect)).single()
        assertEquals(IssueTarget.Clause(1, EffectPart.STEP, 1, branch = 1), issue.target)
        assertEquals("効果②・場合分けの2つ目・【効果】の2つ目", issue.target.label)
    }

    @Test
    fun `references to deleted master entries are warnings at the place they are used`() {
        val scope = CardScope(filters = listOf(AttributeFilter("gone-attr"), NotFilter(RaceFilter("gone-race"))))
        val effect = EffectText(
            conditions = listOf(CardExistsCondition(CardScope(filters = listOf(CategoryFilter("gone-cat"))))),
            clauses = listOf(EffectClause(actions = listOf(DestroyAction(scope))))
        )
        val found = issues(monster(effect))
        assertTrue(found.blocking().isEmpty())
        assertEquals(
            listOf(
                IssueTarget.Common(EffectPart.CONDITION, 0),
                IssueTarget.Clause(0, EffectPart.STEP, 0),
                IssueTarget.Clause(0, EffectPart.STEP, 0)
            ),
            found.map { it.target }
        )
        assertTrue(found[0].message.contains("カテゴリ"))
        assertTrue(found[1].message.contains("属性"))
        assertTrue(found[2].message.contains("種族"))
    }

    @Test
    fun `a monster whose own attribute, race or category is gone gets a warning on that field`() {
        val card = monster().copy(attributeId = null, raceId = "gone", categoryIds = listOf("gone"))
        assertEquals(
            setOf(CardField.ATTRIBUTE, CardField.RACE, CardField.CATEGORIES),
            issues(card).map { (it.target as IssueTarget.Field).field }.toSet()
        )
        assertTrue(issues(card).blocking().isEmpty())
    }

    @Test
    fun `counter kinds that are missing or deleted are warnings`() {
        val unspecified = issues(monster(oneStep(AddCounterAction(CardScope(selfOnly = true), counterId = null))))
        assertEquals(1, unspecified.warnings().size)
        val deleted = issues(monster(oneStep(AddCounterAction(CardScope(selfOnly = true), counterId = "gone"))))
        assertTrue(deleted.single().message.contains("削除"))
        val ok = issues(monster(oneStep(AddCounterAction(CardScope(selfOnly = true), counterId = "counter-magic"))))
        assertTrue(ok.isEmpty())
        // 種類を1つも作っていなければ、未指定でも何も言わない。
        val noKinds = library.copy(master = seed.master)
        assertTrue(validateCard(monster(oneStep(AddCounterAction(CardScope(selfOnly = true)))), seed.master, noKinds).isEmpty())
    }

    @Test
    fun `level and stats out of range block saving`() {
        assertEquals(CardField.LEVEL, (issues(monster().copy(level = 0)).blocking().single().target as IssueTarget.Field).field)
        assertEquals(CardField.LEVEL, (issues(monster().copy(level = 13)).blocking().single().target as IssueTarget.Field).field)
        assertEquals(CardField.ATK, (issues(monster().copy(atk = -1)).blocking().single().target as IssueTarget.Field).field)
        assertEquals(CardField.DEF, (issues(monster().copy(def = -100)).blocking().single().target as IssueTarget.Field).field)
        // 魔法・罠のレベルや攻撃力は使わないので見ない。
        assertTrue(issues(spell(oneStep(draw)).copy(level = 0, atk = -5)).isEmpty())
    }

    @Test
    fun `a limit naming an effect that does not exist blocks saving`() {
        val effect = EffectText(
            limits = listOf(UsageLimit(clauseIndices = listOf(0, 3))),
            clauses = listOf(EffectClause(actions = listOf(draw)))
        )
        val issue = issues(spell(effect)).single()
        assertTrue(issue.blocksSaving)
        assertEquals(IssueTarget.Common(EffectPart.LIMIT, 0), issue.target)
        assertTrue(issue.message.contains("④"))
    }

    @Test
    fun `settings that can never take effect say why`() {
        // 魔法に残ったモンスター用の設定。トークンの印はデッキに入れられなくなるので保存できない。
        val leftovers = spell(oneStep(draw)).copy(isToken = true, cannotNormalSummon = true, selfRestrictions = listOf(RestrictionKind.ATTACK))
        val found = issues(leftovers)
        assertEquals(IssueTarget.Field(CardField.TOKEN), found.blocking().single().target)
        assertTrue(found.warnings().single().message.contains("通常召喚できない"))
        assertTrue(issues(leftovers.withoutMonsterOnlySettings()).isEmpty())

        // モンスターの「発動時」は処理されない。
        val onActivation = issues(monster(oneStep(draw, ActivationMode.ON_ACTIVATION)))
        assertEquals(IssueTarget.Clause(0, EffectPart.MODE), onActivation.blocking().single().target)
        assertTrue(issues(spell(oneStep(draw, ActivationMode.ON_ACTIVATION))).isEmpty())

        // 永続の効果は「〜した場合」を待たない。発動しないのでコストも払われない。
        val continuous = EffectClause(
            mode = ActivationMode.CONTINUOUS,
            conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
            costs = listOf(PayLifeCost(500)),
            quick = true,
            actions = listOf(PreventAttackAction(CardScope(selfOnly = true)))
        )
        val c = issues(monster(EffectText(clauses = listOf(continuous))))
        assertEquals(IssueTarget.Clause(0, EffectPart.CONDITION), c.blocking().single().target)
        assertEquals(
            setOf(IssueTarget.Clause(0, EffectPart.COST), IssueTarget.Clause(0, EffectPart.QUICK)),
            c.warnings().map { it.target }.toSet()
        )
        // 「〜したターン」なら永続でも働く。
        val thisTurn = continuous.copy(
            conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true, window = EventWindow.THIS_TURN)),
            costs = emptyList(), quick = false
        )
        assertTrue(issues(monster(EffectText(clauses = listOf(thisTurn)))).isEmpty())
    }

    @Test
    fun `conditions and filters that always hold, empty branches and zero amounts are warnings`() {
        val effect = EffectText(
            conditions = listOf(AnyOfCondition(), PhaseCondition(), SelfZoneCondition()),
            clauses = listOf(
                EffectClause(
                    actions = listOf(
                        DamageAction(PlayerRef.OPPONENT, 0),
                        DestroyAction(CardScope(filters = listOf(NameFilter(" "), AnyFilter()))),
                        DestroyAction(CardScope(filters = listOf(NameFilter("どこにも無い名前")))),
                        ToHandAction(CardScope(count = 0))
                    ),
                    branches = listOf(EffectBranch(conditions = listOf(PhaseCondition(listOf(Phase.END)))))
                )
            )
        )
        val found = issues(monster(effect))
        assertTrue(found.blocking().isEmpty())
        assertEquals(
            listOf(
                IssueTarget.Common(EffectPart.CONDITION, 0),
                IssueTarget.Common(EffectPart.CONDITION, 1),
                IssueTarget.Common(EffectPart.CONDITION, 2),
                IssueTarget.Clause(0, EffectPart.STEP, 0),
                IssueTarget.Clause(0, EffectPart.STEP, 1),
                IssueTarget.Clause(0, EffectPart.STEP, 1),
                IssueTarget.Clause(0, EffectPart.STEP, 2),
                IssueTarget.Clause(0, EffectPart.STEP, 3),
                IssueTarget.Clause(0, EffectPart.BRANCH, 0)
            ),
            found.map { it.target }
        )
        // 自分の名前を含む指定は、まだライブラリに無い新しいカードでも当てはまる。
        val self = monster(oneStep(DestroyAction(CardScope(filters = listOf(NameFilter("テストモンスター"))))))
        assertTrue(issues(self).isEmpty())
        // 「自分のターンである」はフェイズを選ばなくても意味がある。
        assertTrue(issues(monster(EffectText(conditions = listOf(PhaseCondition(who = PlayerRef.SELF)), clauses = listOf(EffectClause(actions = listOf(draw)))))).isEmpty())
    }

    @Test
    fun `a name shared with another card is a warning`() {
        val copy = seed.cards[2].copy(id = "other")
        val found = issues(copy, seed)
        assertEquals(IssueTarget.Field(CardField.NAME), found.single().target)
        assertFalse(found.single().blocksSaving)
        // 保存済みの自分自身とは比べない。
        assertTrue(issues(seed.cards[2], seed).isEmpty())
    }

    @Test
    fun `blocking problems come first and every message is plain japanese ending with a full stop`() {
        val card = spell(EffectText(conditions = listOf(PhaseCondition()), clauses = listOf(EffectClause()))).copy(name = "")
        val check = checkBeforeSave(card, library)
        assertFalse(check.canSave)
        assertTrue(check.issues.first().blocksSaving)
        assertEquals(check.blocking + check.warnings, check.issues)
        assertEquals(IssueTarget.Field(CardField.NAME), check.first!!.target)
        check.issues.forEach {
            assertTrue(it.message, it.message.endsWith("。"))
            assertTrue(it.message, it.message.none { ch -> ch in 'a'..'z' || ch in 'A'..'Z' })
        }
    }

    @Test
    fun `target labels name the place in words`() {
        assertEquals("カード名", IssueTarget.Field(CardField.NAME).label)
        assertEquals("共通の【条件】の2つ目", IssueTarget.Common(EffectPart.CONDITION, 1).label)
        assertEquals("効果③", IssueTarget.Clause(2).label)
        assertEquals("効果①・発動タイプ", IssueTarget.Clause(0, EffectPart.MODE).label)
        assertEquals("効果①・場合分けの3つ目", IssueTarget.Clause(0, EffectPart.BRANCH, 2).label)
    }
}
