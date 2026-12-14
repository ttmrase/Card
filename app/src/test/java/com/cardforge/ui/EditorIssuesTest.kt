package com.cardforge.ui

import com.cardforge.data.DefaultData
import com.cardforge.model.CardDef
import com.cardforge.model.CardField
import com.cardforge.model.CardIssue
import com.cardforge.model.CardKind
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectPart
import com.cardforge.model.EffectText
import com.cardforge.model.IssueCode
import com.cardforge.model.IssueSeverity
import com.cardforge.model.IssueTarget
import com.cardforge.model.PlayerRef
import com.cardforge.model.checkBeforeSave
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * カード編集画面で、確かめの結果を「どこに出すか」「どこへ連れて行くか」（EditorIssues.kt）。
 * 文と重さは確かめる側のもの。ここで確かめるのは、画面の形に合わせた置き場所の決め方だけ。
 */
class EditorIssuesTest {

    private fun blocking(target: IssueTarget, message: String = "直してください。") =
        CardIssue(IssueSeverity.BLOCKING, target, message)

    private fun never(target: IssueTarget, message: String = "決して働きません。") =
        CardIssue(IssueSeverity.WARNING, target, message, IssueCode.SELF_MOVE_COST)

    private fun note(target: IssueTarget, message: String = "確かめてください。") =
        CardIssue(IssueSeverity.WARNING, target, message)

    /** 確かめが作りうる場所を、ひととおり。 */
    private val targets: List<IssueTarget> = buildList {
        CardField.entries.forEach { add(IssueTarget.Field(it)) }
        EffectPart.entries.forEach { part ->
            add(IssueTarget.Common(part))
            add(IssueTarget.Common(part, 0))
            add(IssueTarget.Common(part, 2))
            for (clause in 0..2) {
                add(IssueTarget.Clause(clause, part))
                add(IssueTarget.Clause(clause, part, 0))
                add(IssueTarget.Clause(clause, part, 1))
                if (part == EffectPart.CONDITION || part == EffectPart.STEP) {
                    add(IssueTarget.Clause(clause, part, 0, branch = 0))
                    add(IssueTarget.Clause(clause, part, 1, branch = 1))
                }
            }
        }
        for (clause in 0..2) add(IssueTarget.Clause(clause))
    }

    @Test
    fun everyPlaceHasATabAndItsOwnFirstAnchor() {
        val first = HashMap<String, IssueTarget>()
        targets.forEach { target ->
            val plan = jumpPlan(target)
            assertEquals(target.editorTab(), plan.tab)
            assertTrue("印が無い: $target", plan.anchors.isNotEmpty())
            assertEquals("同じ印が2回並ぶ: $target", plan.anchors.size, plan.anchors.toSet().size)
            val other = first.put(plan.anchors.first(), target)
            assertNull("別の場所が同じ印になる: $other と $target", other)
        }
    }

    @Test
    fun aRowFallsBackToItsSlotAndThenToItsBox() {
        assertEquals(
            listOf("clause:1:STEP:2", "clause:1:STEP", "clause:1"),
            anchorKeys(IssueTarget.Clause(1, EffectPart.STEP, 2))
        )
        // 【制限】の行がまだ無い効果を指す注意（強制の誘発が続く、など）: 欄、それも無ければ効果の箱。
        assertEquals(listOf("clause:0:LIMIT", "clause:0"), anchorKeys(IssueTarget.Clause(0, EffectPart.LIMIT)))
        assertEquals(listOf("clause:2"), anchorKeys(IssueTarget.Clause(2)))
        // 場合分けの中の処理: 行、場合分けの箱、効果の箱。
        assertEquals(
            listOf("clause:0:branch:2:STEP:1", "clause:0:branch:2", "clause:0"),
            anchorKeys(IssueTarget.Clause(0, EffectPart.STEP, 1, branch = 2))
        )
        assertEquals(
            listOf("clause:0:branch:1", "clause:0:BRANCH", "clause:0"),
            anchorKeys(IssueTarget.Clause(0, EffectPart.BRANCH, 1))
        )
        assertEquals(listOf("common:COST:1", "common:COST", "common"), anchorKeys(IssueTarget.Common(EffectPart.COST, 1)))
        assertEquals(listOf("common:LIMIT", "common"), anchorKeys(IssueTarget.Common(EffectPart.LIMIT)))
        assertEquals(listOf("field:NAME"), anchorKeys(IssueTarget.Field(CardField.NAME)))
    }

    @Test
    fun thePlanOpensWhatHidesThePlace() {
        // 効果の箱の中: 条件・コスト・回数の制限・処理はそのまま見える。縛り・場所・誘発即時・発動後・場合分けは「詳しい設定」の中。
        jumpPlan(IssueTarget.Clause(1, EffectPart.STEP, 0)).let {
            assertEquals(EditorTab.EFFECT, it.tab)
            assertEquals(1, it.openClause)
            assertFalse(it.openClauseDetail)
            assertFalse(it.openCommon)
        }
        listOf(
            IssueTarget.Clause(0, EffectPart.PLAY_LOCK, 0), IssueTarget.Clause(0, EffectPart.QUICK),
            IssueTarget.Clause(0, EffectPart.LOCATION), IssueTarget.Clause(0, EffectPart.AFTER_ACTIVATION),
            IssueTarget.Clause(0, EffectPart.NO_RESPONSE), IssueTarget.Clause(0, EffectPart.BRANCH, 0),
            IssueTarget.Clause(0, EffectPart.STEP, 0, branch = 0), IssueTarget.Clause(0, EffectPart.CONDITION, 0, branch = 1)
        ).forEach { assertTrue("詳しい設定を開かない: $it", jumpPlan(it).openClauseDetail) }

        // 共通の指定: 箱を開く。縛り・割り込めない側・発動後は、その中の「詳しい設定」。
        jumpPlan(IssueTarget.Common(EffectPart.COST, 0)).let {
            assertTrue(it.openCommon)
            assertFalse(it.openCommonDetail)
            assertNull(it.openClause)
        }
        assertTrue(jumpPlan(IssueTarget.Common(EffectPart.AFTER_ACTIVATION)).openCommonDetail)
        assertTrue(jumpPlan(IssueTarget.Common(EffectPart.PLAY_LOCK, 0)).openCommonDetail)

        // 効果の外の欄。
        assertEquals(EditorTab.BASIC, jumpPlan(IssueTarget.Field(CardField.NAME)).tab)
        assertFalse(jumpPlan(IssueTarget.Field(CardField.NAME)).openSummonRules)
        assertTrue(jumpPlan(IssueTarget.Field(CardField.TOKEN)).openSummonRules)
        assertTrue(jumpPlan(IssueTarget.Field(CardField.SUMMON_RULES)).openSummonRules)
        assertEquals(EditorTab.EFFECT, jumpPlan(IssueTarget.Field(CardField.EFFECT)).tab)
        assertEquals(EditorTab.TEXT, jumpPlan(IssueTarget.Field(CardField.TEXT_OVERRIDE)).tab)
    }

    @Test
    fun issuesAreFoundAtTheirPlaceAndCountedPerTab() {
        val name = blocking(IssueTarget.Field(CardField.NAME))
        val step = never(IssueTarget.Clause(0, EffectPart.STEP, 1))
        val limit = note(IssueTarget.Clause(1, EffectPart.LIMIT))
        val lock = note(IssueTarget.Clause(1, EffectPart.PLAY_LOCK, 0))
        val cost = never(IssueTarget.Common(EffectPart.COST, 0))
        val after = note(IssueTarget.Common(EffectPart.AFTER_ACTIVATION))
        val text = note(IssueTarget.Field(CardField.TEXT_OVERRIDE))
        val issues = EditorIssues(listOf(name, step, limit, lock, cost, after, text))

        assertEquals(listOf(step), issues.at(IssueTarget.Clause(0, EffectPart.STEP, 1)))
        assertTrue(issues.at(IssueTarget.Clause(0, EffectPart.STEP, 0)).isEmpty())
        assertEquals(listOf(name), issues.field(CardField.NAME))

        assertEquals(listOf(name), issues.inTab(EditorTab.BASIC))
        assertEquals(listOf(step, limit, lock, cost, after), issues.inTab(EditorTab.EFFECT))
        assertEquals(listOf(text), issues.inTab(EditorTab.TEXT))
        assertEquals(CheckLevel.Blocking, issues.worstIn(EditorTab.BASIC))
        assertEquals(CheckLevel.NeverWorks, issues.worstIn(EditorTab.EFFECT))
        assertEquals(CheckLevel.Note, issues.worstIn(EditorTab.TEXT))

        assertEquals(listOf(step), issues.inClause(0))
        assertEquals(listOf(limit, lock), issues.inClause(1))
        assertEquals(listOf(lock), issues.inClauseDetail(1))
        assertEquals(listOf(cost, after), issues.inCommon())
        assertEquals(listOf(after), issues.inCommonDetail())

        assertNull(EditorIssues.None.worstIn(EditorTab.BASIC))
        assertTrue(EditorIssues.None.inClause(0).isEmpty())
    }

    @Test
    fun onlyNotesNotSeenBeforeAreShownAgainOnSave() {
        val seen = note(IssueTarget.Clause(0, EffectPart.CONDITION, 0), "公開されている間だけ満たされます。")
        val same = note(IssueTarget.Clause(0, EffectPart.CONDITION, 0), "公開されている間だけ満たされます。")
        val elsewhere = note(IssueTarget.Clause(1, EffectPart.CONDITION, 0), "公開されている間だけ満たされます。")
        val other = note(IssueTarget.Clause(0, EffectPart.CONDITION, 0), "いつでも満たされます。")
        val acknowledged = setOf(issueKey(seen))
        assertTrue(unseenWarnings(listOf(same), acknowledged).isEmpty())
        // 同じ文でも、別の効果の話なら新しい注意。同じ場所でも、文が違えば新しい注意。
        assertEquals(listOf(elsewhere, other), unseenWarnings(listOf(same, elsewhere, other), acknowledged))
        assertEquals(listOf(same), unseenWarnings(listOf(same), emptySet()))
    }

    @Test
    fun everyIssueOfARealCheckLeadsSomewhere() {
        val library = DefaultData.seed()
        // 名前が空で、処理の無い効果①と、処理のある効果②を持つ魔法カード。
        val card = CardDef(
            id = "x", name = " ", kind = CardKind.SPELL, isToken = true,
            effect = EffectText(clauses = listOf(EffectClause(), EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 0)))))
        )
        val check = checkBeforeSave(card, library)
        assertTrue(check.issues.size >= 3)
        check.issues.forEach { issue ->
            val plan = jumpPlan(issue.target)
            assertTrue(plan.anchors.isNotEmpty())
            if (issue.target is IssueTarget.Clause) assertEquals((issue.target as IssueTarget.Clause).clause, plan.openClause)
        }
        val issues = EditorIssues(check.issues)
        assertEquals(check.issues.size, EditorTab.entries.sumOf { issues.inTab(it).size })
    }

    @Test
    fun theEffectBoxesHaveAPlaceForEveryIssueOfTheirRows() {
        val clause = EffectClause(
            conditions = listOf(com.cardforge.model.PhaseCondition()),
            actions = listOf(DrawAction(PlayerRef.SELF, 1), DrawAction(PlayerRef.SELF, 2)),
            branches = listOf(com.cardforge.model.EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        )
        // 行のある場所・欄そのもの・箱そのものには、置き場所がある。
        listOf(
            IssueTarget.Clause(0), IssueTarget.Clause(0, EffectPart.MODE), IssueTarget.Clause(0, EffectPart.QUICK),
            IssueTarget.Clause(0, EffectPart.CONDITION), IssueTarget.Clause(0, EffectPart.CONDITION, 0),
            IssueTarget.Clause(0, EffectPart.STEP, 1), IssueTarget.Clause(0, EffectPart.LIMIT),
            IssueTarget.Clause(0, EffectPart.COST), IssueTarget.Clause(0, EffectPart.PLAY_LOCK),
            IssueTarget.Clause(0, EffectPart.BRANCH, 0), IssueTarget.Clause(0, EffectPart.STEP, 0, branch = 0),
            IssueTarget.Clause(0, EffectPart.AFTER_ACTIVATION), IssueTarget.Clause(0, EffectPart.NO_RESPONSE),
            IssueTarget.Clause(0, EffectPart.LOCATION)
        ).forEach { assertTrue("置き場所が無い: $it", clause.hasPlaceFor(it)) }
        // 無い行・無い場合分けを指す問題には無い（箱の上にまとめて出す）。
        listOf(
            IssueTarget.Clause(0, EffectPart.CONDITION, 1), IssueTarget.Clause(0, EffectPart.STEP, 2),
            IssueTarget.Clause(0, EffectPart.COST, 0), IssueTarget.Clause(0, EffectPart.BRANCH, 1),
            IssueTarget.Clause(0, EffectPart.BRANCH), IssueTarget.Clause(0, EffectPart.STEP, 1, branch = 0),
            IssueTarget.Clause(0, EffectPart.STEP, 0, branch = 1), IssueTarget.Clause(0, EffectPart.LIMIT, 0, branch = 0)
        ).forEach { assertFalse("置き場所がある: $it", clause.hasPlaceFor(it)) }

        val effect = EffectText(conditions = listOf(com.cardforge.model.PhaseCondition()), clauses = listOf(clause))
        assertTrue(effect.hasPlaceFor(IssueTarget.Common(EffectPart.CONDITION, 0)))
        assertTrue(effect.hasPlaceFor(IssueTarget.Common(EffectPart.COST)))
        assertTrue(effect.hasPlaceFor(IssueTarget.Common(EffectPart.AFTER_ACTIVATION)))
        assertFalse(effect.hasPlaceFor(IssueTarget.Common(EffectPart.CONDITION, 1)))
        assertFalse(effect.hasPlaceFor(IssueTarget.Common(EffectPart.STEP, 0)))
    }

    @Test
    fun clauseLinesAreTheNumberedLinesOfTheCardText() {
        val library = DefaultData.seed()
        val master = library.master
        library.cards.filter { it.effect != null }.forEach { card ->
            val lines = clauseLines(card, master)
            val text = EffectTextRenderer.renderGenerated(card, master)
            card.effect!!.clauses.forEachIndexed { index, _ ->
                val head = EffectTextRenderer.circledNumber(index) + "："
                val expected = text.lines().firstOrNull { it.startsWith(head) }
                if (expected == null) assertNull(lines[index])
                else assertTrue("${card.name} $head", lines[index]!!.startsWith(expected))
            }
            // 取り出した行をつなぐと、番号の付いた行より後ろの文が全部そろう（場合分けの行も落とさない）。
            val numbered = text.lines().dropWhile { line -> card.effect!!.clauses.indices.none { line.startsWith(EffectTextRenderer.circledNumber(it) + "：") } }
            assertEquals(numbered.joinToString("\n"), card.effect!!.clauses.indices.mapNotNull { lines[it] }.joinToString("\n"))
        }
        // 処理の無い効果は、文に出ないので入らない。
        val card = CardDef(
            id = "y", name = "見本", kind = CardKind.MONSTER,
            effect = EffectText(clauses = listOf(EffectClause(), EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2)))))
        )
        val lines = clauseLines(card, master)
        assertNull(lines[0])
        assertTrue(lines[1]!!.startsWith("②："))
        assertTrue(clauseLines(card.copy(effect = null), master).isEmpty())
    }
}
