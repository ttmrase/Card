package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 裏側のカードは中身が分からないので、中身で絞る指定（属性・種族・レベル・名前、
 * それに「効果モンスター」かどうか）には当てはまらない。相手に見せる状態の説明も、中身で変わらない。
 */
class FaceDownContentsTest {

    private val script = Scripted()

    private val drawOne = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))

    private fun faceDown(name: String, effect: EffectText?) =
        testCard(name, CardKind.MONSTER, effect, atk = 1500, def = 1000).also {
            it.faceDown = true
            it.position = Position.DEFENSE
        }

    private val theirEffectMonsters = CardScope(
        who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE,
        filters = listOf(HasEffectFilter(true)), selection = SelectionMode.ALL
    )

    /** A の永続魔法：相手の効果モンスターは攻撃力が500下がり、攻撃できない。 */
    private fun sealOn(owner: PlayerState) {
        owner.spellTrapZones[0] = testCard(
            "賢者封じ", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.CONTINUOUS,
                        actions = listOf(
                            ModifyStatAction(theirEffectMonsters, StatKind.ATK, -500),
                            PreventAttackAction(theirEffectMonsters)
                        )
                    )
                )
            )
        )
    }

    @Test
    fun `the status of two face-down monsters of the other player does not differ by their contents`() {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val withEffect = faceDown("伏せた効果モンスター", drawOne)
        val vanilla = faceDown("伏せた通常モンスター", null)
        foe.monsterZones[0] = withEffect
        foe.monsterZones[1] = vanilla
        sealOn(me)
        foe.restrictions.add(PlayRestriction(RestrictionKind.CHANGE_POSITION, listOf(HasEffectFilter(true)), false, state.turn))

        val a = engine.statusOf(withEffect, viewer = me).map { it.text }
        val b = engine.statusOf(vanilla, viewer = me).map { it.text }
        assertEquals("相手から見て、2体の伏せモンスターは同じに見える", b, a)
    }

    @Test
    fun `an effect on effect monsters does not reach a face-down monster`() {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val hidden = faceDown("伏せた効果モンスター", drawOne)
        foe.monsterZones[0] = hidden
        sealOn(me)

        assertEquals("裏側の間は、効果モンスターとして扱われない", 1500, engine.atkOf(hidden))
        assertFalse(engine.isAttackLocked(hidden))

        // 表になれば当てはまる。
        hidden.faceDown = false
        hidden.position = Position.ATTACK
        assertEquals(1000, engine.atkOf(hidden))
        assertTrue(engine.isAttackLocked(hidden))
    }

    @Test
    fun `choosing an opponent's effect monster does not offer face-down monsters`() {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val hidden = faceDown("伏せた効果モンスター", drawOne)
        val shown = testCard("表の効果モンスター", CardKind.MONSTER, drawOne).also { it.summonedOnTurn = 1 }
        foe.monsterZones[0] = hidden
        foe.monsterZones[1] = shown

        val pool = engine.candidates(theirEffectMonsters.copy(selection = SelectionMode.CHOOSE), me)
        assertEquals(listOf(shown), pool)
    }
}
