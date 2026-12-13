package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-4：コストの出来事（見せた・捨てた）は払い終えてから起こす（F5-8）。その出来事への誘発がカードを扱うと、
 * 払った効果の「直前に扱ったカード」を書き換えていた：「手札のモンスターを見せて発動：見せたカードを特殊召喚する」が、
 * 「見せた場合」の誘発が破壊した相手のモンスターを、相手の墓地から自分の場に出していた。
 */
class CostEventLastHandledTest {
    private fun monster(name: String, owner: Int = 0) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 相手のモンスター1体を破壊する【強制】の誘発（出来事は [event]、【場所】は [location]）。 */
    private fun destroyerOn(event: GameEventType, location: ActivationLocation) = EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        locations = listOf(location),
        conditions = listOf(EventCondition(event, selfOnly = true)),
        actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
    )))

    @Test
    fun `the shown card is still the last handled card when the effect resolves`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val foe = onField(monster("相手の兵", 1), b, 0)
        // 手札：このカードが見せられた場合、相手のモンスター1体を破壊する（【強制】）。
        val shown = testCard("見せる兵", CardKind.MONSTER, destroyerOn(GameEventType.REVEALED, ActivationLocation.HAND))
            .also { it.ownerIndex = 0; a.hand += it }
        val s = testSpell("見せて呼ぶ", SpecialSummonAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(KindFilter(CardKind.MONSTER)))),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        ).also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue("listed: ${engine.activationRefusal(s, a)?.text}", engine.isActivatable(s, a))
        assertTrue("activated: ${state.log}", engine.activateCard(s, a))
        assertTrue("the foe was destroyed by the trigger: ${state.log}", b.graveyard.any { it === foe })
        assertTrue(
            "the shown card is summoned, not the foe's destroyed monster: ${state.log.takeLast(8)} A field=${a.monsters.map { it.card.name }}",
            a.monsters.any { it === shown } && a.monsters.none { it === foe }
        )
    }

    /** 捨てるコストの出来事への誘発も同じ：払う前に「直前に扱ったカード」だったものを、効果が扱う。 */
    @Test
    fun `a trigger on a discard cost does not replace the last handled card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val foe = onField(monster("相手の兵", 1), b, 0)
        // 先に、自分の墓地のモンスターを除外する効果で「直前に扱ったカード」を作る。
        val banished = monster("除外する兵").also { a.graveyard += it }
        val prep = testSpell("下準備", BanishAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(prep, a))
        // 手札：このカードが墓地へ送られた場合、相手のモンスター1体を破壊する（【強制】、墓地で）。
        val discarded = testCard("捨てられる兵", CardKind.MONSTER, destroyerOn(GameEventType.SENT_TO_GRAVEYARD, ActivationLocation.GRAVEYARD))
            .also { it.ownerIndex = 0; a.hand += it }
        // コスト：手札を1枚捨てる。効果：直前に扱ったカードを手札に加える。
        val s = testSpell("拾い直す", ToHandAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED)), costs = listOf(DiscardCost(1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue("listed: ${engine.activationRefusal(s, a)?.text}", engine.isActivatable(s, a))
        assertTrue("activated: ${state.log}", engine.activateCard(s, a))
        assertTrue("the discarded card's trigger destroyed the foe: ${state.log}", a.graveyard.any { it === discarded } && b.graveyard.any { it === foe })
        assertTrue(
            "the card banished before is returned, not the foe: ${state.log.takeLast(8)} A hand=${a.hand.map { it.card.name }} B hand=${b.hand.map { it.card.name }}",
            a.hand.any { it === banished } && b.hand.none { it === foe }
        )
    }
}
