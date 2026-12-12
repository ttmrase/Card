package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-07, r5-01): who may see a card of a log line (LogEntry.cards) is decided per card, not by finding
 * 「name」 in the text. Two cards with the same name on both sides are common (the same deck on both sides, several
 * copies per deck): the attack line names the attacker, and a face-down target with the same name stays hidden.
 */
class LogRefIdentityTest {

    private val script = Scripted()

    private fun negationTrap() = testCard(
        "打ち消しの罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(NegateAction))))
    )

    private fun attackNegated(attackerName: String, targetName: String): Triple<GameState, CardInstance, CardInstance> = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val (a, b) = state.players
        val attacker = testCard(attackerName, CardKind.MONSTER, atk = 1800).also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = attacker
        val hidden = testCard(targetName, CardKind.MONSTER, atk = 1800, def = 1000).also {
            it.faceDown = true
            it.position = Position.DEFENSE
            it.summonedOnTurn = 1
        }
        b.monsterZones[0] = hidden
        val trap = setTrap(b, negationTrap())
        // B negates the attack, so the target is never flipped.
        script.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }

        engine.declareAttack(attacker, hidden)

        assertTrue("the attack was negated; B's monster stays face-down", hidden.faceDown)
        assertFalse("A may not know B's face-down monster", state.mayKnow(hidden, 0))
        Triple(state, attacker, hidden)
    }

    private fun declaration(state: GameState) = state.logEntries.first { it.kind == LogKind.ATTACK && it.text.contains("攻撃宣言") }

    @Test
    fun `a face-down target with the attacker's name is not shown to the attacker in the attack line`() {
        val (state, attacker, hidden) = attackNegated("双子の竜", "双子の竜")

        val line = declaration(state)

        assertEquals(listOf(attacker), line.cardsShownTo(0))
        assertEquals(setOf(0), line.cards.first { it.card === hidden }.hiddenFrom)
        // B owns the target and saw the attacker: both are shown to B.
        assertEquals(2, line.cardsShownTo(1).size)
    }

    @Test
    fun `a face-down target with another name is not shown to the attacker either`() {
        val (state, attacker, hidden) = attackNegated("竜", "岩")

        val line = declaration(state)

        assertEquals(listOf(attacker), line.cardsShownTo(0))
        assertTrue(line.cardsShownTo(1).any { it === hidden })
    }

    @Test
    fun `a face-down card named in its destruction line is shown, because it goes to the graveyard`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val (a, b) = state.players
        val set = setTrap(b, testCard("伏せた罠", CardKind.TRAP))
        val breaker = testSpell("砕く", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE)))
        a.hand.add(breaker)

        assertTrue(engine.activateCard(breaker, a))

        val line = state.logEntries.first { it.text.endsWith("は破壊された。") }
        assertEquals("Bの「伏せた罠」は破壊された。", line.text)
        assertTrue(line.cardsShownTo(0).any { it === set })
    }

    @Test
    fun `addLog shows only the cards it is told it named, not every card whose name is in the text`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val (a, b) = state.players
        // A's face-up 「鏡の兵」 and B's face-down 「鏡の兵」 in one line that names only A's card.
        val mine = testCard("鏡の兵", CardKind.MONSTER).also { a.monsterZones[0] = it }
        val theirs = testCard("鏡の兵", CardKind.MONSTER).also {
            it.faceDown = true
            it.position = Position.DEFENSE
            b.monsterZones[0] = it
        }
        state.addLog("Aの「鏡の兵」の攻撃力が上がった。", LogKind.STAT, 0, listOf(mine, theirs), shown = listOf(mine))

        val line = state.logEntries.last()
        assertEquals(listOf(mine), line.cardsShownTo(0))
        assertTrue(line.cardsShownTo(1).any { it === theirs })
        assertTrue(engine.locate(theirs) != null)
    }
}
