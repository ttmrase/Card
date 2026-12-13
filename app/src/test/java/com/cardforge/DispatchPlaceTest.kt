package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 出来事に答える誘発効果は、出来事が起きたときにいた場所にまだあるカードだけ（レビュー b5 の F5-5）。それまでは、各プレイヤーの
 * 番が来たときの場所で判定していて、ターンプレイヤーの誘発が相手の場から動かしたカードが、まだ場にいたときの出来事に、
 * 動いた先（墓地・手札）から答えていた。自分自身が場を離れた・召喚された出来事は、これまでどおり離れる前・召喚された場所で見る。
 */
class DispatchPlaceTest {
    private fun monster(name: String, owner: Int = 0) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 【場所】墓地：相手が通常召喚した場合、相手に700ダメージ（【強制】）。 */
    private fun graveWatcher() = testCard("墓地で目覚める", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        locations = listOf(ActivationLocation.GRAVEYARD),
        conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.OPPONENT)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 700))
    ))))

    /** 通常召喚された場合、相手のモンスターを全て破壊する（【強制】）。 */
    private fun summonDestroyer() = testCard("召喚で破壊", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, selfOnly = true)),
        actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
    ))))

    @Test
    fun `a graveyard trigger does not answer a summon that happened while it was on the field`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val r = onField(graveWatcher(), b, 0)
        val s = summonDestroyer().also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        engine.normalSummon(s, a, false)
        assertTrue(b.graveyard.any { it === r })
        assertEquals("r was on the field when A summoned: ${state.log.takeLast(5)}", 8000, a.life)
    }

    @Test
    fun `a graveyard trigger already in the graveyard at the summon answers it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        b.graveyard += graveWatcher().also { it.ownerIndex = 1 }
        val s = summonDestroyer().also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        engine.normalSummon(s, a, false)
        assertEquals(7300, a.life)
    }

    /** 初期カードの警告の妖精（【場所】手札、「相手がモンスターを特殊召喚した場合」）。 */
    @Test
    fun `the starter Warning Fairy bounced by the summon's own trigger does not answer that summon from the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        onField(CardInstance(newId(), DefaultData.seed().cards.first { it.name == "警告の妖精" }), b, 0)
        val bouncer = testCard("呼ばれて戻す", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, selfOnly = true)),
            actions = listOf(ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        )))).also { it.ownerIndex = 0; a.graveyard += it }
        val revive = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(revive, a))
        val asked = ui.asked.filter { it.playerIndex == 1 && it.prompt.contains("警告の妖精") }
        assertTrue("B was asked ${asked.map { it.prompt }}; log=${state.log.takeLast(7)}", asked.isEmpty())
        assertTrue(a.monsterZones.any { it === bouncer })
    }

    @Test
    fun `the Warning Fairy in the hand at the summon still answers it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val fairy = CardInstance(newId(), DefaultData.seed().cards.first { it.name == "警告の妖精" }).also { it.ownerIndex = 1; b.hand += it }
        val summoned = monster("呼ばれる札").also { a.graveyard += it }
        val revive = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(revive, a))
        assertTrue("asked: ${ui.asked.map { it.prompt }}", ui.asked.any { it.playerIndex == 1 && it.prompt.contains("警告の妖精") })
        assertTrue("the fairy destroyed the summoned monster: ${state.log.takeLast(6)}", a.graveyard.any { it === summoned })
        assertTrue(b.graveyard.any { it === fairy })
    }

    @Test
    fun `a card's own leave-field trigger is still judged where it left`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // B：このカードが破壊された場合、相手に500ダメージ。A の召喚の誘発で破壊される。
        onField(testCard("置き土産", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
        )))), b, 0)
        val s = summonDestroyer().also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        engine.normalSummon(s, a, false)
        assertEquals(7500, a.life)
    }
}
