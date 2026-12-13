package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b6 第9回の F9-9：見積もりが、中身を読むフィルタに見えないカードとして当てはまっただけで動かしたカード
 * （相手の手札から「モンスター1体」として出したカード）は、本物が当てはまらなければ動かない。後の数の少ない側では
 * 数えない。数えていたので「相手の手札のモンスター1体を相手の場に特殊召喚し、（6 − 場のモンスターの数）枚ドロー」が
 * デッキ5枚で一覧に出て、相手がモンスターを持っていないと6枚引いて負けた。
 */
class MaybeMovedCountTest {
    private fun spell(name: String) =
        testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 1))))))

    /** A のデッキ [deck] 枚、B の手札 [bHand]。 */
    private fun play(deck: Int, bHand: List<CardInstance>, multiplier: Int = -1, base: Int = 6): Pair<Boolean, String?> = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(deck) { a.deck += testCard("A山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += testCard("B山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 1 } }
        bHand.forEach { it.ownerIndex = 1; b.hand += it }
        val card = testSpell("押しつけ召喚",
            SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1), controller = PlayerRef.OPPONENT),
            DrawAction(PlayerRef.SELF, countValue = CountValue(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = multiplier, base = base))
        ).also { it.ownerIndex = 0; a.hand += it }
        val listed = engine.isActivatable(card, a)
        if (listed) engine.activateCard(card, a)
        listed to state.outcome?.text
    }

    @Test
    fun `listed means it cannot deck the player out whatever the opponent holds`() {
        val noMonster = play(5, listOf(spell("Bの魔法")))
        val monster = play(5, listOf(testCard("Bのモンスター", CardKind.MONSTER)))
        assertNull("listed, then A lost: ${noMonster.second}", noMonster.second)
        assertNull("listed, then A lost: ${monster.second}", monster.second)
        assertFalse("6 cards may be drawn from 5 (the summon may do nothing)", noMonster.first)
        assertEquals("the answer does not depend on B's hidden hand", noMonster.first, monster.first)
    }

    @Test
    fun `with enough cards for the fewest side it is listed whatever the opponent holds`() {
        val noMonster = play(6, listOf(spell("Bの魔法")))
        val monster = play(6, listOf(testCard("Bのモンスター", CardKind.MONSTER)))
        assertTrue(noMonster.first)
        assertTrue(monster.first)
        assertNull(noMonster.second)
        assertNull(monster.second)
    }

    @Test
    fun `a positive count still reads the summoned card at the most side`() {
        // 「場のモンスターの数だけドロー」：出したカードを数える多い側（1枚）で見る。デッキ0枚なら一覧に出ない。
        val empty = play(0, listOf(testCard("Bのモンスター", CardKind.MONSTER)), multiplier = 1, base = 0)
        assertFalse(empty.first)
        val one = play(1, listOf(spell("Bの魔法")), multiplier = 1, base = 0)
        assertTrue(one.first)
        assertNull(one.second)
    }
}
