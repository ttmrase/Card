package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「デッキの魔法を選んで発動する」効果（[ActivateCardAction]）。
 * 選んだ魔法を発動できなかったら、表のまま場に残さず、元の場所へ戻す。
 *
 * RGX-3（レビュー b3 の2回目）：置いたカードは表で場にあるので「もう発動を終えた」と見なされ、発動時・永続の効果
 * だけの魔法・罠（カードの発動）が決して発動できなかった。置いたばかりのカードは、まだ発動していないものとして扱う。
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

    // ---------------------------------------------------------------------------------------------------------
    // RGX-3
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `RGX-3 an activate-a-card effect activates the starter continuous spell from the deck`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val banner = DefaultData.seed().cards.first { it.name == "アララギの旗印" }
        val bannerCard = CardInstance(newId(), banner)
        a.deck += listOf(bannerCard, testCard("山札0", CardKind.MONSTER), testCard("山札1", CardKind.MONSTER))
        val copier = copier()
        a.hand += copier
        assertTrue("the copier is activatable (the banner is a candidate)", engine.activatableCards(a).any { it === copier })
        assertTrue(engine.activateCard(copier, a))
        assertTrue(
            "the banner was not activated: ${state.log.takeLast(3)}",
            a.spellTrapZones.any { it === bannerCard && !it.faceDown }
        )
        assertEquals("the banner's on-activation draw", 1, a.hand.size)
        assertFalse(state.log.any { it.contains("元の場所に戻した") })
        assertTrue("the copier is spent", a.graveyard.any { it === copier })
    }

    @Test
    fun `RGX-3 an activate-a-card effect activates a hand spell whose only clause is on-activation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(testCard("山札0", CardKind.MONSTER), testCard("山札1", CardKind.MONSTER))
        val pot = testCard("発動時の強欲", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 2)))
        )))
        a.hand += pot
        assertTrue("activatable from the hand by itself", engine.isActivatable(pot, a))
        val copier = testSpell("呼び水", ActivateCardAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)))
        ))
        a.hand += copier
        assertTrue(engine.activateCard(copier, a))
        assertEquals("drew 2 through the activated spell: ${state.log.takeLast(3)}", 0, a.deck.size)
        assertTrue("the activated spell went to the graveyard", a.graveyard.any { it === pot })
    }

    @Test
    fun `RGX-3 a spell with a numbered clause and an on-activation clause runs both when an effect activates it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += listOf(testCard("山札0", CardKind.MONSTER))
        val both = testCard("二段の書", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1))),
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        )))
        a.deck.add(0, both)
        val copier = copier()
        a.hand += copier
        assertTrue(engine.activateCard(copier, a))
        assertEquals("the numbered clause resolved", 7700, b.life)
        assertTrue("the on-activation draw resolved too: ${state.log.takeLast(4)}", a.hand.any { it.card.name == "山札0" })
    }

    @Test
    fun `RGX-3 an activate-a-card effect activates a continuous trap from the deck`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.monsterZones[0] = testCard("味方", CardKind.MONSTER, atk = 1000)
        val wall = testCard("鼓舞の罠", CardKind.TRAP, EffectText(
            afterActivation = AfterActivation.STAY_ON_FIELD,
            clauses = listOf(
                EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                    ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 500)
                ))
            )
        ))
        a.deck += listOf(wall, testCard("山札", CardKind.MONSTER))
        val trapCopier = testSpell("罠呼び", ActivateCardAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.TRAP)))
        ))
        a.hand += trapCopier
        assertTrue(engine.activateCard(trapCopier, a))
        assertTrue("the trap is face-up on the field: ${state.log.takeLast(4)}", a.spellTrapZones.any { it === wall && !it.faceDown })
        assertEquals(1500, engine.atkOf(a.monsterZones[0]!!))
    }

    @Test
    fun `RGX-3 a card that an effect activated cannot be activated again by hand afterwards`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val banner = DefaultData.seed().cards.first { it.name == "アララギの旗印" }
        val bannerCard = CardInstance(newId(), banner)
        a.deck += listOf(bannerCard, testCard("山札0", CardKind.MONSTER), testCard("山札1", CardKind.MONSTER))
        val copier = copier()
        a.hand += copier
        assertTrue(engine.activateCard(copier, a))
        assertTrue(a.spellTrapZones.any { it === bannerCard })
        assertFalse("face-up on the field: already activated", engine.isActivatable(bannerCard, a))
    }
}
