package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-5（F5-5 の続き）：誘発は、出来事のときにいた場所で判定する。場所だけ（動いていないか）を比べていたので、
 * 出来事のとき裏側で答えられなかったモンスターが、同じ出来事に答える前の誘発で表にされると、その出来事に答えていた。
 * 出来事のとき場で裏側だったカードは、その後に表になっても、裏側のカードとして判定する。
 */
class DispatchFaceAtEventTest {
    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    private val drew = EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)

    /** 自分がドローした場合：相手に500ダメージ（【強制】）。 */
    private fun sleeper() = testCard("眠る者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        conditions = listOf(drew), mode = ActivationMode.MANDATORY,
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
    ))))

    /** 自分がドローした場合：自分のモンスターを全て [to] にする（【強制】）。 */
    private fun turner(to: Position, from: Position?) = testCard("向ける者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        conditions = listOf(drew), mode = ActivationMode.MANDATORY,
        actions = listOf(ChangePositionAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOfNotNull(from?.let { PositionFilter(it) }), selection = SelectionMode.ALL, excludeSelf = true),
            to
        ))
    ))))

    @Test
    fun `a monster face-down at the event does not answer it after an earlier trigger flips it`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += (0 until 3).map { testCard("山札$it", CardKind.MONSTER) }
        onField(turner(Position.ATTACK, Position.FACE_DOWN_DEFENSE), a, 0)
        val s = onField(sleeper(), a, 1)
        s.faceDown = true
        s.position = Position.DEFENSE
        val card = testSpell("一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertFalse("the sleeper was flipped: ${state.log}", s.faceDown)
        assertEquals("the sleeper was face-down when A drew: ${state.log.takeLast(6)}", 8000, b.life)
        // 表になったので、次のドローには答える。
        val again = testSpell("もう一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(again, a))
        assertEquals(state.log.takeLast(6).toString(), 7500, b.life)
    }

    /** 参照：裏側のままなら答えない。 */
    @Test
    fun `reference - a face-down monster does not answer`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += (0 until 3).map { testCard("山札$it", CardKind.MONSTER) }
        val s = onField(sleeper(), a, 1)
        s.faceDown = true
        s.position = Position.DEFENSE
        val card = testSpell("一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertEquals(8000, b.life)
    }

    /** 参照：出来事のとき表だったモンスターが、前の誘発で裏側にされたら、もう答えない（いまの向きでも判定する）。 */
    @Test
    fun `reference - a monster turned face-down by an earlier trigger does not answer`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += (0 until 3).map { testCard("山札$it", CardKind.MONSTER) }
        onField(turner(Position.FACE_DOWN_DEFENSE, null), a, 0)
        val s = onField(sleeper(), a, 1)
        val card = testSpell("一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertTrue("the sleeper was turned face-down: ${state.log}", s.faceDown)
        assertEquals(8000, b.life)
    }

    /** 参照：前のターンから伏せてある罠は、伏せたまま出来事に答えて表になる（伏せてあることは、罠の答えを止めない）。 */
    @Test
    fun `reference - a trap set before the event still answers it`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += (0 until 3).map { testCard("山札$it", CardKind.MONSTER) }
        val trap = testCard("待つ罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(
            conditions = listOf(drew), mode = ActivationMode.MANDATORY,
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))
        )))).also { it.ownerIndex = 0 }
        setTrap(a, trap)
        val card = testSpell("一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(card, a))
        assertEquals(state.log.takeLast(6).toString(), 7700, b.life)
    }
}
