package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 【発動後】の片付け。レビュー b3 の2回目（r-engine-generated-2）の RGX-4・RGX-8。
 *
 * - RGX-4：効果がカード自身を動かしたかを、領域の種類だけで見ていた。「このカードをセットする」で魔法・罠ゾーンに
 *   伏せ直したカードが、動かなかったものとして墓地へ送られた（セットの合図とログは出たあとで、黙って消えた）。
 * - RGX-8：墓地・除外ゾーンで使ったカードには【発動後】が効かなかった。墓地の効果に「除外する」と書いても墓地に
 *   残り、毎ターン使えた。
 */
class AfterActivationReviewTest {

    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    // ---------------------------------------------------------------------------------------------------------
    // RGX-4
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `RGX-4 a spell whose effect sets itself stays set`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val reuse = testSpell("再起の札", DrawAction(PlayerRef.SELF, 1), SetSpellTrapAction(CardScope(selfOnly = true)))
        a.hand += reuse
        assertTrue(engine.activateCard(reuse, a))
        assertTrue("the SET signal was shown", state.signals.any { it.kind == BoardSignalKind.SET && it.card === reuse })
        assertFalse("set, then sent to the graveyard: ${state.log.takeLast(3)}", a.graveyard.any { it === reuse })
        assertTrue(a.spellTrapZones.any { it === reuse && it.faceDown })
    }

    @Test
    fun `RGX-4 a set trap whose effect sets itself again stays set`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val trap = setTrap(a, testCard("繰り返しの罠", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300), SetSpellTrapAction(CardScope(selfOnly = true))))
        ))))
        assertTrue(engine.activateCard(trap, a))
        assertEquals(7700, b.life)
        assertTrue("re-set, then sent to the graveyard: ${state.log.takeLast(3)}", a.spellTrapZones.any { it === trap && it.faceDown })
        // 伏せ直したので、使えるのは次のターンから。
        assertFalse(engine.isActivatable(trap, a))
    }

    @Test
    fun `RGX-4 a spell that only draws still goes to the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val plain = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += plain
        assertTrue(engine.activateCard(plain, a))
        assertTrue(a.graveyard.any { it === plain })
    }

    @Test
    fun `RGX-4 a continuous-style spell whose card activation sets itself stays set`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val reuse = testCard("巡りの札", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION,
                actions = listOf(DrawAction(PlayerRef.SELF, 1), SetSpellTrapAction(CardScope(selfOnly = true))))
        )))
        a.hand += reuse
        assertTrue(engine.activateCard(reuse, a))
        assertTrue("set again: ${state.log.takeLast(3)}", a.spellTrapZones.any { it === reuse && it.faceDown })
    }

    // ---------------------------------------------------------------------------------------------------------
    // RGX-8
    // ---------------------------------------------------------------------------------------------------------

    private fun graveDrawer(after: AfterActivation?, kind: CardKind = CardKind.MONSTER, where: ActivationLocation = ActivationLocation.GRAVEYARD) =
        testCard("墓地の亡霊", kind, EffectText(clauses = listOf(
            EffectClause(locations = listOf(where), afterActivation = after, actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        )))

    @Test
    fun `RGX-8 a graveyard effect whose after-activation is banish banishes the card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val ghost = graveDrawer(AfterActivation.BANISH)
        a.graveyard += ghost
        assertTrue(engine.activateCard(ghost, a))
        assertEquals("drew", 1, a.hand.size)
        assertTrue("【発動後】除外する was ignored: still in the graveyard", a.banished.any { it === ghost })
        assertTrue("the move is shown", state.signals.any { it.kind == BoardSignalKind.BANISHED && it.card === ghost })
        assertFalse("cannot be used again", engine.isActivatable(ghost, a))
    }

    @Test
    fun `RGX-8 a graveyard effect whose after-activation is to-hand returns it to the hand with a signal`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"))
        val ghost = graveDrawer(AfterActivation.TO_HAND)
        a.graveyard += ghost
        assertTrue(engine.activateCard(ghost, a))
        assertTrue(a.hand.any { it === ghost })
        assertTrue(state.signals.any { it.kind == BoardSignalKind.ADDED_TO_HAND && it.card === ghost })
    }

    @Test
    fun `RGX-8 a banished effect whose after-activation is to-deck returns it to the deck`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"))
        val ghost = graveDrawer(AfterActivation.TO_DECK, where = ActivationLocation.BANISHED)
        a.banished += ghost
        assertTrue(engine.activateCard(ghost, a))
        assertTrue(a.deck.any { it === ghost })
    }

    @Test
    fun `RGX-8 without an after-activation a graveyard monster effect leaves the card in the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"))
        val ghost = graveDrawer(null)
        a.graveyard += ghost
        assertTrue(engine.activateCard(ghost, a))
        assertTrue(a.graveyard.any { it === ghost })
    }

    @Test
    fun `RGX-8 a banished spell effect without an after-activation goes to the graveyard as the Help says`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"))
        // 魔法の省略時は「墓地へ」（ヘルプ「書かなければ、魔法・罠は墓地へ」）。除外ゾーンで使ったときも同じ。
        // レビュー b4 の R3-5 から：それまでは除外ゾーンに残り、【制限】が無ければ1ターンに何度でも使えた。
        val spell = graveDrawer(null, kind = CardKind.SPELL, where = ActivationLocation.BANISHED)
        a.banished += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(a.graveyard.any { it === spell })
        assertFalse("used once", engine.isActivatable(spell, a))
    }

    @Test
    fun `RGX-8 a banished effect that says send to the graveyard does`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"))
        val ghost = graveDrawer(AfterActivation.TO_GRAVE, where = ActivationLocation.BANISHED)
        a.banished += ghost
        assertTrue(engine.activateCard(ghost, a))
        assertTrue(a.graveyard.any { it === ghost })
    }

    @Test
    fun `RGX-8 a when-destroyed trigger whose after-activation is banish banishes the card from the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val echo = testCard("残響", CardKind.MONSTER, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
                afterActivation = AfterActivation.BANISH,
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
        )))
        a.monsterZones[0] = echo
        val breaker = testSpell("一掃", DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.hand += breaker
        assertTrue(engine.activateCard(breaker, a))
        assertEquals(7500, b.life)
        assertTrue("banished after its trigger: ${state.log.takeLast(4)}", a.banished.any { it === echo })
    }

    @Test
    fun `RGX-8 a spell returned to the hand keeps its when-it-leaves trigger from sending it to the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // 場を離れて手札へ戻った魔法の誘発は、手札で片付けない（これまでどおり）。
        val bounce = testCard("戻り札", CardKind.SPELL, EffectText(
            afterActivation = AfterActivation.STAY_ON_FIELD,
            clauses = listOf(
                EffectClause(mode = ActivationMode.MANDATORY,
                    conditions = listOf(EventCondition(GameEventType.LEFT_FIELD, selfOnly = true)),
                    actions = listOf(DamageAction(PlayerRef.OPPONENT, 200)))
            )
        ))
        a.spellTrapZones[0] = bounce
        val back = testSpell("呼び戻し", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, filters = listOf(NameFilter("戻り札")), selection = SelectionMode.ALL)))
        a.hand += back
        assertTrue(engine.activateCard(back, a))
        assertEquals(7800, b.life)
        assertTrue(a.hand.any { it === bounce })
    }
}
