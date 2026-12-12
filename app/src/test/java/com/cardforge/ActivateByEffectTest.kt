package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「デッキの魔法を選んで発動する」効果（[ActivateCardAction]）。
 * 選んだ魔法を発動できなかったら、表のまま場に残さず、元の場所へ戻す。
 */
class ActivateByEffectTest {

    private val script = Scripted()

    private fun copier() = testSpell(
        "写しの書",
        ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL))))
    )

    @Test
    fun `a spell that cannot be activated goes back to the deck instead of staying face-up`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        // 【コスト】自分のモンスター1体をリリース。自分の場にモンスターはいない。
        val needsTribute = testSpell("生贄の術", DestroyAction(CardScope()), costs = listOf(TributeCost(1)))
        val copier = copier()
        me.hand.add(copier)
        me.deck.add(needsTribute)
        state.players[1].monsterZones[0] = testCard("相手", CardKind.MONSTER)

        engine.activateCard(copier, me)

        val left = me.spellTrapZones.filterNotNull().map { "${it.card.name}(faceDown=${it.faceDown})" }
        assertTrue("表のまま場に残っている: $left ログ=${state.log.takeLast(4)}", me.spellTrapZones.none { it === needsTribute })
        assertTrue("デッキへ戻る", me.deck.any { it === needsTribute })
        assertTrue(state.log.any { it.contains("元の場所に戻した") })
    }

    @Test
    fun `a spell that can be activated is activated and sent to the graveyard`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val draw = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        val copier = copier()
        me.hand.add(copier)
        me.deck.addAll(listOf(draw, testCard("山札", CardKind.MONSTER)))

        engine.activateCard(copier, me)

        assertTrue(me.graveyard.any { it === draw })
        assertEquals("引いた1枚", 1, me.hand.size)
        assertTrue(me.spellTrapZones.all { it == null })
    }
}
