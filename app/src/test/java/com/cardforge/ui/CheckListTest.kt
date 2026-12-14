package com.cardforge.ui

import com.cardforge.data.DeckProblemKind
import com.cardforge.data.DefaultData
import com.cardforge.data.deckProblems
import com.cardforge.model.CardDef
import com.cardforge.model.CardField
import com.cardforge.model.CardIssue
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.EffectPart
import com.cardforge.model.IssueCode
import com.cardforge.model.IssueSeverity
import com.cardforge.model.IssueTarget
import com.cardforge.model.checkBeforeSave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 確かめの一覧（ComponentsChecks.kt）に渡す形への直し方。
 * 画面に出す文と場所は、確かめる側（CardValidation.kt・DeckCheck.kt）が作ったものをそのまま使う。
 * ここで決めているのは、重さの分け方と、行き先を付ける行だけ。
 */
class CheckListTest {

    @Test
    fun aCardThatCannotBeSavedIsBlockingAndKeepsTheSentenceAndThePlace() {
        val library = DefaultData.seed()
        // 名前が空で、効果の無い魔法カード。
        val check = checkBeforeSave(CardDef(id = "x", name = " ", kind = CardKind.SPELL), library)
        val items = check.issues.map { it.toCheckItem() }
        assertTrue(items.isNotEmpty())
        check.issues.zip(items).forEach { (issue, item) ->
            assertEquals(issue.message, item.message)
            assertEquals(issue.target.label, item.place)
            assertEquals(if (issue.blocksSaving) CheckLevel.Blocking else item.level, item.level)
        }
        assertEquals(check.blocking.size, items.count { it.level == CheckLevel.Blocking })
        assertTrue("名前の問題が、保存できない問題として出る", items.any { it.level == CheckLevel.Blocking && it.place == CardField.NAME.label })
    }

    @Test
    fun warningsAreSplitIntoNeverWorksAndNotes() {
        val target = IssueTarget.Clause(0, EffectPart.COST, 0)
        val never = CardIssue(IssueSeverity.WARNING, target, "払えません。", IssueCode.SELF_MOVE_COST, effectNeverRuns = true)
        val note = CardIssue(IssueSeverity.WARNING, target, "公開されている間だけ満たされます。", IssueCode.HIDDEN_CONDITION)
        val plain = CardIssue(IssueSeverity.WARNING, target, "意味を持たない設定です。")
        assertEquals(CheckLevel.NeverWorks, never.toCheckItem().level)
        assertEquals(CheckLevel.Note, note.toCheckItem().level)
        assertEquals(CheckLevel.Note, plain.toCheckItem().level)
    }

    @Test
    fun aRowJumpsToItsOwnTargetOnlyWhenAskedTo() {
        val target = IssueTarget.Field(CardField.NAME)
        val issue = CardIssue(IssueSeverity.BLOCKING, target, "カード名が空です。")
        assertNull("行き先を渡さなければ、行は押せない", issue.toCheckItem().onAction)
        val seen = mutableListOf<IssueTarget>()
        val item = issue.toCheckItem { seen += it }
        assertNotNull(item.onAction)
        item.onAction!!.invoke()
        assertEquals(listOf<IssueTarget>(target), seen)
    }

    @Test
    fun deckProblemsAreBlockingAndOnlyTheCopyLimitRowLeadsSomewhere() {
        val seed = DefaultData.seed()
        val token = CardDef(id = "token", name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
        val library = seed.copy(cards = seed.cards + token)
        val twin = seed.cards.first { it.kind == CardKind.MONSTER }
        val deck = Deck(id = "d", name = "d", cardIds = List(4) { twin.id } + token.id + "gone")
        val problems = library.deckProblems(deck)
        assertEquals(
            setOf(DeckProblemKind.TOO_FEW, DeckProblemKind.TOO_MANY_COPIES, DeckProblemKind.MISSING_CARDS, DeckProblemKind.TOKENS),
            problems.map { it.kind }.toSet()
        )
        val shown = mutableListOf<DeckProblemKind>()
        val items = deckCheckItems(problems) { shown += it.kind }
        assertEquals(problems.map { it.message }, items.map { it.message })
        assertTrue(items.all { it.level == CheckLevel.Blocking })
        // もう無いカード・トークンは一覧に出ないので、行き先を付けない。
        problems.zip(items).forEach { (problem, item) ->
            assertEquals(problem.kind == DeckProblemKind.TOO_MANY_COPIES, item.onAction != null)
        }
        items.forEach { it.onAction?.invoke() }
        assertEquals(listOf(DeckProblemKind.TOO_MANY_COPIES), shown)
        assertTrue(deckCheckItems(problems, null).all { it.onAction == null })
    }

    @Test
    fun theSummaryNamesTheHeaviestGroupFirst() {
        fun item(level: CheckLevel) = CheckItem(level, "文")
        assertNull(checkSummaryText(emptyList()))
        assertEquals(
            "このままでは保存できません（2件）。ほかに、働かない設定 1件・確かめておきたいこと 3件。",
            checkSummaryText(
                List(2) { item(CheckLevel.Blocking) } + item(CheckLevel.NeverWorks) + List(3) { item(CheckLevel.Note) }
            )
        )
        assertEquals("このままでは保存できません（1件）。", checkSummaryText(listOf(item(CheckLevel.Blocking))))
        assertEquals(
            "デュエルでは働かない設定があります（1件）。ほかに、確かめておきたいこと 2件。",
            checkSummaryText(listOf(item(CheckLevel.NeverWorks), item(CheckLevel.Note), item(CheckLevel.Note)))
        )
        assertEquals("確かめておきたいことが2件あります。", checkSummaryText(List(2) { item(CheckLevel.Note) }))
        assertEquals(
            "このままではデュエルに使えません（3件）。",
            checkSummaryText(List(3) { item(CheckLevel.Blocking) }, CheckTitles.Deck)
        )
    }
}
