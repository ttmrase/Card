package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 問い合わせが何のためのものかをデータで渡す（CPU の依頼、requests/coordinator.md「batch 6 (CPU play)」1）：
 * [PromptInfo.source]（問い合わせを出した効果のカード）、[PromptInfo.action]（処理している手順）、
 * [PromptInfo.branchIndices]（「1つを選ぶ」場合分けの番号）。どれも既定値付きで、画面に出すカード（[PromptInfo.subject]）は
 * 変えない（見た目は変わらない）。CPU は文面（「破壊するカードを選択」…）を読まずに済む。
 */
class PromptActionInfoTest {
    private fun mon(name: String) = testCard(name, CardKind.MONSTER)

    @Test
    fun `a target prompt says the source card and the step`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]; val b = state.players[1]
        b.monsterZones[0] = mon("B兵1").also { it.ownerIndex = 1 }
        b.monsterZones[1] = mon("B兵2").also { it.ownerIndex = 1 }
        val destroy = DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1))
        val card = testSpell("破壊の札", destroy).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(card, a)
        val asked = s.asked.single { it.playerIndex == 0 && it.candidates.size == 2 }
        assertSame(card, asked.info.source)
        assertEquals(destroy, asked.info.action)
        assertNull("the card shown with the prompt is unchanged (no visible change)", asked.info.subject)
    }

    @Test
    fun `material prompts say the source card and the material summon`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        a.hand += mon("儀式体1").also { it.ownerIndex = 0 }
        a.hand += mon("儀式体2").also { it.ownerIndex = 0 }
        a.monsterZones[0] = mon("素材1").also { it.ownerIndex = 0 }
        a.monsterZones[1] = mon("素材2").also { it.ownerIndex = 0 }
        val action = MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1)
        val ritual = testSpell("儀式", action).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(ritual, a)
        val prompts = s.asked.filter { it.playerIndex == 0 && it.candidates.size >= 2 }
        assertEquals("the summoned monster and one material are chosen", 2, prompts.size)
        prompts.forEach {
            assertSame(ritual, it.info.source)
            assertEquals(action, it.info.action)
        }
    }

    @Test
    fun `a branch choice gives the branch indices and an optional step its first step`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        repeat(5) { a.deck += mon("山$it").also { c -> c.ownerIndex = 0 } }
        val never = CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), atLeast = 50)
        val draw = DrawAction(PlayerRef.SELF, 1)
        val clause = EffectClause(
            actions = listOf(RecoverAction(PlayerRef.SELF, 100), draw),
            optionalSteps = listOf(1),
            branchMode = BranchMode.CHOOSE,
            branches = listOf(
                EffectBranch(conditions = listOf(never), actions = listOf(RecoverAction(PlayerRef.SELF, 1))),
                EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 2))),
                EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 3)))
            )
        )
        val card = testCard("場合分け", CardKind.SPELL, EffectText(clauses = listOf(clause))).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(card, a)
        val step = s.of(PromptPurpose.OPTIONAL_STEP).single()
        assertEquals(draw, step.info.action)
        assertSame(card, step.info.source)
        val branch = s.of(PromptPurpose.CHOOSE_BRANCH).single()
        assertEquals("the matching branches are the 2nd and 3rd", listOf(1, 2), branch.info.branchIndices)
        assertSame(card, branch.info.source)
        assertTrue(branch.info.optionTexts.size == 2)
    }
}
