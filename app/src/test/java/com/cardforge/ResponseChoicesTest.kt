package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 応答（相手の行動・誘発への割り込み）で選べるのは、割り込める効果（罠・【誘発即時】・【強制】）と罠のカードの発動だけ。
 * 応答できるカードの一覧と、選んだあとに並べる効果は、同じ1つの決まり（GameEngine の activationChoices）で決める
 * （レビュー b5 の F5-4）。それまでは一覧を割り込める効果で作り、選んだあとは全部の効果を並べていたので、自分のメインフェイズに
 * 相手の誘発へ応答すると、起動効果や手札の魔法の発動まで応答として使えていた。
 */
class ResponseChoicesTest {
    private fun monster(name: String, owner: Int = 0) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 相手が通常召喚した場合、相手に10ダメージ（【強制】）。A の召喚に B が答えるので、A がそれに応答できる。 */
    private fun opponentTrigger() = testCard("見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.OPPONENT)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 10))
    ))))

    /** ①【誘発即時】相手に100ダメージ ②（起動効果）相手に3000ダメージ。 */
    private fun twoFaced() = testCard("二つの顔", CardKind.MONSTER, EffectText(clauses = listOf(
        EffectClause(quick = true, actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
        EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 3000)))
    )))

    @Test
    fun `answering a trigger in my own main phase offers only the quick effect`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val m = onField(twoFaced(), a, 0)
        onField(opponentTrigger(), b, 0)
        val s = monster("召喚する札").also { a.hand += it }
        ui.cards = { q -> if (q.info.purpose == PromptPurpose.RESPONSE && q.playerIndex == 0) q.candidates.filter { it === m } else null }
        ui.option = { q, opts -> if (q.info.purpose == PromptPurpose.CHOOSE_EFFECT) opts.indexOfFirst { it.startsWith("②") }.coerceAtLeast(0) else 0 }
        engine.normalSummon(s, a, false)
        assertTrue("the response was offered", ui.asked.any { it.info.purpose == PromptPurpose.RESPONSE && it.playerIndex == 0 })
        assertTrue("only ① can be chosen, so nothing is asked", ui.of(PromptPurpose.CHOOSE_EFFECT).isEmpty())
        assertEquals("① (quick) resolved, not ② (ignition): ${state.log.takeLast(5)}", 7900, b.life)
    }

    @Test
    fun `the ignition effect is still activatable by hand in my main phase`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val m = onField(twoFaced(), a, 0)
        assertEquals(listOf(0, 1), engine.activatableClauses(m, a))
        assertTrue(engine.respondableCards(a).any { it === m })
    }

    @Test
    fun `a spell in the hand is not activated as a response`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val spell = testCard("発動時の魔法", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DamageAction(PlayerRef.OPPONENT, 3000)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue("activatable by hand in my main phase", engine.isActivatable(spell, a))
        assertFalse("but it is not a response", engine.respondableCards(a).any { it === spell })
        onField(opponentTrigger(), b, 0)
        val s = monster("召喚する札").also { a.hand += it }
        ui.cards = { q -> if (q.info.purpose == PromptPurpose.RESPONSE && q.playerIndex == 0) q.candidates.filter { it === spell } else null }
        engine.normalSummon(s, a, false)
        assertTrue(ui.asked.none { it.info.purpose == PromptPurpose.RESPONSE && it.playerIndex == 0 && it.candidates.any { c -> c === spell } })
        assertEquals(8000, b.life)
        assertTrue(a.hand.any { it === spell })
    }

    @Test
    fun `a spell whose on-activation effects are all quick can respond`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val spell = testCard("速攻の魔法", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, quick = true, actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.respondableCards(a).any { it === spell })
    }

    @Test
    fun `a trap set last turn responds with its card activation as before`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val trap = setTrap(b, testCard("落とし穴", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
        ))).also { it.ownerIndex = 1 })
        assertTrue(engine.respondableCards(b).any { it === trap })
        val s = monster("召喚する札").also { a.hand += it }
        ui.cards = { q -> if (q.info.purpose == PromptPurpose.RESPONSE && q.playerIndex == 1) q.candidates.filter { it === trap } else null }
        engine.normalSummon(s, a, false)
        assertEquals(7500, a.life)
    }

    @Test
    fun `a set spell does not respond even with a quick effect`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val spell = testCard("伏せた速攻", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(quick = true, actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        ))).also { it.ownerIndex = 0; it.faceDown = true; it.setOnTurn = 1; a.spellTrapZones[0] = it }
        assertTrue("activatable by hand", engine.isActivatable(spell, a))
        assertFalse(engine.respondableCards(a).any { it === spell })
    }
}
