package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (r5-02): a continuous effect can work from the hand (【場所】手札). The reasons the restricted player reads
 * (whyCannotAttack / whyCannotStartAttack / whyCannotAttackDirectly / whyCannotNormalSummon, previewAttack's
 * CannotAttack) must not name such a source card: it is in the other player's hand (decision 14). statusOf and
 * playerStatus already hide it the same way. A source the reader can see is still named.
 */
class ReasonSourceVisibilityTest {

    private val script = Scripted()

    private fun handLock(name: String, vararg actions: Action) = testCard(
        name, CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(mode = ActivationMode.CONTINUOUS, locations = listOf(ActivationLocation.HAND), actions = actions.toList())
            )
        )
    )

    @Test
    fun `a reason does not name a card in the other player's hand`() {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val (a, b) = state.players
        val mine = testCard("突撃兵", CardKind.MONSTER, atk = 1500).also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = mine
        val secret = handLock("封じの手", RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK))
        b.hand += secret
        assertFalse(state.mayKnow(secret, 0))
        assertFalse("the restriction from B's hand works", engine.canAttack(mine))

        val reasons = listOfNotNull(
            engine.whyCannotAttack(mine)?.text,
            engine.whyCannotStartAttack(mine)?.text,
            engine.whyCannotAttackDirectly(mine)?.text,
            (engine.previewAttack(mine, null, viewer = 0) as? AttackPreview.CannotAttack)?.reason?.text
        )

        assertEquals(4, reasons.size)
        assertTrue("reasons to A name B's hand card: $reasons", reasons.none { it.contains("封じの手") })
        // The rule itself is still told, as statusOf / playerStatus tell it.
        assertTrue(reasons.toString(), reasons.all { it.contains("攻撃できない") })
        val status = engine.statusOf(mine, a).map { it.sentence } + engine.playerStatus(a, a).map { it.sentence }
        assertTrue("status to A names B's hand card: $status", status.none { it.contains("封じの手") })
    }

    @Test
    fun `attack-lock and summon reasons do not name a card in the other player's hand`() {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val (a, b) = state.players
        val mine = testCard("突撃兵", CardKind.MONSTER, atk = 1500).also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = mine
        val inHand = testCard("新兵", CardKind.MONSTER)
        a.hand += inHand
        b.hand += handLock(
            "見えざる檻",
            PreventAttackAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)),
            RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.NORMAL_SUMMON)
        )
        assertFalse(engine.canAttack(mine))
        val attackReason = engine.whyCannotAttack(mine)?.text
        state.phase = Phase.MAIN1
        assertFalse(engine.canNormalSummon(inHand, a, false))
        val summonReason = engine.whyCannotNormalSummon(inHand, a)?.text

        assertTrue("attack reason: $attackReason", attackReason != null && !attackReason.contains("見えざる檻"))
        assertTrue("summon reason: $summonReason", summonReason != null && !summonReason.contains("見えざる檻"))
    }

    @Test
    fun `a face-up source on the field is still named in the reason`() {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val (a, b) = state.players
        val mine = testCard("突撃兵", CardKind.MONSTER, atk = 1500).also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = mine
        b.monsterZones[0] = testCard(
            "番兵", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.CONTINUOUS,
                        actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK))
                    )
                )
            )
        )

        val reason = engine.whyCannotAttack(mine)?.text

        assertTrue("reason: $reason", reason != null && reason.contains("番兵"))
    }

    @Test
    fun `previewAttack hides the source from the viewer even when the monster's owner may know it`() {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val (a, b) = state.players
        // B's monster is locked by a continuous effect from B's own hand; A looks at the preview of B's attack.
        state.turnPlayerIndex = 1
        val theirs = testCard("敵の兵", CardKind.MONSTER, atk = 1500).also { it.summonedOnTurn = 1 }
        b.monsterZones[0] = theirs
        b.hand += handLock("自縛の札", RestrictAction(who = PlayerRef.SELF, kind = RestrictionKind.ATTACK))

        val toOwner = engine.whyCannotAttack(theirs)?.text
        val toA = (engine.previewAttack(theirs, null, viewer = 0) as? AttackPreview.CannotAttack)?.reason?.text

        assertTrue("to B: $toOwner", toOwner != null && toOwner.contains("自縛の札"))
        assertTrue("to A: $toA", toA != null && !toA.contains("自縛の札"))
    }
}
