package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b6 第9回の F9-8：裏側で特殊召喚したモンスターの出来事（特殊召喚された・召喚された）は、出来事のカードが見えない
 * まま（[GameEvent.cardHidden]）。同じ出来事の前の誘発（素材の「墓地へ送られた場合」）がそのモンスターを手札へ戻しても、
 * 字幕は名前を出さず、そのモンスター自身の「特殊召喚された場合」は裏側のカードとして発動しない。それまでは、場に無いので
 * 字幕が「秘密の儀式体」と書き、手札から誘発が発動して名前がもう一度出た。表側で出したときは、これまでどおり。
 */
class FaceDownSummonEventTest {
    private class Run(val named: List<String>, val logNamed: List<String>, val where: ZoneType?, val handSize: Int)

    private fun run(position: Position): Run = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += testCard("A山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += testCard("B山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 1 } }
        // 出すモンスター：「このカードが特殊召喚された場合、1枚ドローする」
        val secret = testCard("秘密の儀式体", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, selfOnly = true)), mode = ActivationMode.MANDATORY,
            actions = listOf(DrawAction(PlayerRef.SELF, 1)))))).also { it.ownerIndex = 0; a.hand += it }
        // 素材：「このカードが墓地へ送られた場合、自分の裏側守備表示モンスター1体を手札に戻す」
        a.monsterZones[0] = testCard("呼び戻しの素材", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, selfOnly = true)), mode = ActivationMode.MANDATORY,
            actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(PositionFilter(Position.FACE_DOWN_DEFENSE)), count = 1))))))).also { it.ownerIndex = 0 }
        val ritual = testSpell("伏せ儀式", MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1, positionChoices = listOf(position))).also { it.ownerIndex = 0; a.hand += it }
        val logStart = state.log.size
        engine.activateCard(ritual, a)
        Run(
            state.signals.filter { it.card === secret && it.text.contains(secret.card.name) }.map { "${it.kind}: ${it.text}" },
            state.log.drop(logStart).filter { it.contains(secret.card.name) },
            state.locationOf(secret)?.zone,
            a.hand.size
        )
    }

    @Test
    fun `a monster summoned face-down is not named after a material trigger returns it`() {
        val r = run(Position.FACE_DOWN_DEFENSE)
        assertEquals("returned to the hand by the material's trigger", ZoneType.HAND, r.where)
        assertTrue("B must not see the face-down summoned card's name: signals=${r.named} log=${r.logNamed}", r.named.isEmpty() && r.logNamed.isEmpty())
        assertEquals("its own summon trigger does not fire (no draw): only the returned monster is in hand", 1, r.handSize)
    }

    @Test
    fun `a monster summoned face-up is named and its trigger fires, as before`() {
        val r = run(Position.ATTACK)
        assertEquals("the material's trigger finds no face-down monster", ZoneType.MONSTER_ZONE, r.where)
        assertTrue(r.named.any { it.startsWith("SUMMONED") })
        assertEquals("drew one card", 1, r.handSize)
    }
}
