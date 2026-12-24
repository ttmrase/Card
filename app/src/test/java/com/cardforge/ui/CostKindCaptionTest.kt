package com.cardforge.ui

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.CardScope
import com.cardforge.model.Cost
import com.cardforge.model.DiscardSelfCost
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.IssueCode
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.MoveCost
import com.cardforge.model.MoveDestination
import com.cardforge.model.PayLifeCost
import com.cardforge.model.PlayerRef
import com.cardforge.model.ZoneType
import com.cardforge.model.validateCard
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * コストの行に添える種類の一言（[costKindCaption]。レビュー RX-8）。
 * 「カードを動かす」で自身を対象にしたコストは、文が「このカードを墓地へ送る」のコストと同じになるのに、払えない。
 * 確かめの注意は「コストの種類を『このカードを墓地へ送る』に」と言うので、行に種類が出ていないと、直す所が分からない。
 */
class CostKindCaptionTest {
    private val master = MasterData()

    private fun cardWith(cost: Cost) = CardDef(
        id = "c", name = "番人", kind = CardKind.MONSTER,
        effect = EffectText(clauses = listOf(EffectClause(costs = listOf(cost), actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
    )

    private fun selfMoveNote(cost: Cost): String? =
        validateCard(cardWith(cost), master, Library()).firstOrNull { it.code == IssueCode.SELF_MOVE_COST }?.message

    @Test
    fun `a self-targeting move cost reads exactly like the dedicated cost kind, and only it gets the caption`() {
        val toGrave = MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD)
        val banish = MoveCost(CardScope(selfOnly = true), MoveDestination.BANISHED)
        // 文は、払える方のコストの種類と一字も違わない（だから、文だけでは見分けられない）。
        assertEquals(EffectTextRenderer.costToText(DiscardSelfCost(banish = false), master), EffectTextRenderer.costToText(toGrave, master))
        assertEquals(EffectTextRenderer.costToText(DiscardSelfCost(banish = true), master), EffectTextRenderer.costToText(banish, master))
        assertEquals(SELF_MOVE_COST_CAPTION, costKindCaption(toGrave))
        assertEquals(SELF_MOVE_COST_CAPTION, costKindCaption(banish))
        // 払える方には付けない（付けると、同じ行が2種類あるように見える）。
        assertNull(costKindCaption(DiscardSelfCost(banish = false)))
        assertNull(costKindCaption(DiscardSelfCost(banish = true)))
        assertNull(costKindCaption(PayLifeCost(500)))
        assertNull(costKindCaption(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1), MoveDestination.GRAVEYARD)))
    }

    @Test
    fun `the caption appears on the costs the check complains about, in the check's own words`() {
        val costs = listOf(
            MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD),
            MoveCost(CardScope(selfOnly = true), MoveDestination.BANISHED),
            MoveCost(CardScope(selfOnly = true), MoveDestination.HAND),
            DiscardSelfCost(banish = false),
            MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1), MoveDestination.GRAVEYARD)
        )
        for (cost in costs) {
            // 注意が出るコストと、種類の一言が付くコストは、同じ。
            assertEquals(cost.toString(), selfMoveNote(cost) != null, costKindCaption(cost) != null)
        }
        // 一言は、注意の文と同じ言葉で種類と対象を言う。
        val note = selfMoveNote(costs[0])!!
        for (word in listOf("カードを動かす", "この効果を持つカード自身")) {
            assertTrue(note, note.contains(word))
            assertTrue(SELF_MOVE_COST_CAPTION, SELF_MOVE_COST_CAPTION.contains(word))
        }
        // 注意が勧める種類の名前が、いまの行の文そのもの（この行き違いを、種類の一言が解く）。
        assertTrue(note, note.contains("「" + EffectTextRenderer.costToText(costs[0], master) + "」"))
    }
}
