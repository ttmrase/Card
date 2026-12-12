package com.cardforge

import com.cardforge.TestBoard.monster
import com.cardforge.TestBoard.setFaceDown
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 伏せてあるカードの中身が、攻撃できる相手の一覧と CPU の選び方から分からないこと（決定14）。
 * レビュー b3 第2回の R2-03（attackTargets が裏側の守備側の中身を見ていた）と R2-09（CPU が見えない候補を本当の
 * 攻撃力・守備力で選んでいた）。
 */
class AttackTargetHiddenTest {

    private fun card(name: String, selfRestrictions: List<RestrictionKind> = emptyList(),
                     selfPermissions: List<PermissionKind> = emptyList(), attributeId: String? = null) =
        CardInstance(
            newId(),
            CardDef(
                id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
                selfRestrictions = selfRestrictions, selfPermissions = selfPermissions, attributeId = attributeId
            )
        )

    @Test
    fun `a face-down monster's printed 'the opponent can only attack this card' does not shape the attack targets`() {
        val (state, engine) = TestBoard.game()
        state.players[0].monsterZones[0] = monster("竜", atk = 1800)
        val decoy = setFaceDown(card("囮", selfPermissions = listOf(PermissionKind.MUST_BE_ATTACKED)))
        val plain = monster("兵")
        state.players[1].monsterZones[0] = decoy
        state.players[1].monsterZones[1] = plain

        // A cannot see the face-down card: the targets must be the same as for any face-down monster.
        assertEquals(listOf(decoy, plain), engine.attackTargets())
    }

    @Test
    fun `a face-down monster's printed 'cannot be attacked' does not shape the attack targets`() {
        val (state, engine) = TestBoard.game()
        state.players[0].monsterZones[0] = monster("竜", atk = 1800)
        val ghost = setFaceDown(card("幽霊", selfRestrictions = listOf(RestrictionKind.BE_ATTACKED)))
        state.players[1].monsterZones[0] = ghost

        assertEquals(listOf(ghost), engine.attackTargets())
    }

    @Test
    fun `an attribute-filtered 'cannot be attacked' does not tell which face-down monster has that attribute`() {
        val (state, engine) = TestBoard.game()
        state.players[0].monsterZones[0] = monster("竜", atk = 1800)
        val dark = setFaceDown(card("闇の兵", attributeId = "dark"))
        val light = setFaceDown(card("光の兵", attributeId = "light"))
        state.players[1].monsterZones[0] = dark
        state.players[1].monsterZones[1] = light
        // "A cannot attack dark monsters" this turn (an activated effect of B).
        state.players[0].restrictions += PlayRestriction(RestrictionKind.BE_ATTACKED, listOf(AttributeFilter("dark")), false, state.turn)

        // Both are face-down: A must not be able to tell them apart by which one is offered.
        assertEquals(listOf(dark, light), engine.attackTargets())
    }

    @Test
    fun `the CPU does not rank the other player's face-down candidates by their real stats`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "CPU")))
        val weak = setFaceDown(monster("小物", atk = 100, def = 100))
        val strong = setFaceDown(monster("切り札", atk = 3000, def = 3000))
        state.players[0].monsterZones[0] = weak
        state.players[0].monsterZones[1] = strong
        val ai = AiInteraction(state, 1)
        val info = PromptInfo(hiddenCandidates = listOf(weak, strong))

        // Swap the order: a choice that does not look inside picks by position, not by the hidden ATK/DEF.
        val first = ai.chooseCards(1, "破壊するカードを選択", listOf(weak, strong), 1, 1, info)
        val second = ai.chooseCards(1, "破壊するカードを選択", listOf(strong, weak), 1, 1, info)
        assertTrue("the CPU picked the hidden 3000/3000 both times: $first / $second",
            !(first.single() === strong && second.single() === strong))
    }
}
