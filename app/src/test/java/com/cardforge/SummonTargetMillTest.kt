package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K-2（引き継ぎメモ 14.6）：レベルで払う量が決まる特殊召喚にデッキの上から取るコストがあると、出すモンスターを選ぶ
 * 問い合わせ（SUMMON_TARGET）は、上から取る分にあるモンスターを出さなかった。出ないモンスターで、デッキの上にどの
 * モンスターがあるかが分かった。バッチ6で、選んだモンスターは取らずに飛ばす（次のカードを取る）ことにし、問い合わせは
 * 並びに関わらず、払える全部のモンスターを出す（[ReserveMillTest]）。
 */
class SummonTargetMillTest {
    private fun abyss(lifeFirst: Boolean): CardInstance {
        val life = PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))
        return testCard("深淵の呼び声", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            costs = if (lifeFirst) listOf(life, MillCost(2)) else listOf(MillCost(2), life),
            actions = listOf(SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)))
            ))
        ))))
    }

    /** デッキを [order] の順に並べて発動し、問い合わせに出たモンスターの名前（並べ替えたもの）と、発動できたか。 */
    private fun offered(order: List<Int>, lifeFirst: Boolean): Pair<List<String>, Boolean> = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val cards = listOf(
            testCard("山札の竜", CardKind.MONSTER, level = 7),
            testCard("山札の兵", CardKind.MONSTER, level = 3),
            testCard("山札の魔法", CardKind.SPELL),
            testCard("山札の罠", CardKind.TRAP)
        )
        me.deck.addAll(order.map { cards[it] })
        val spell = abyss(lifeFirst).also { me.hand += it }
        var seen: List<String> = emptyList()
        script.cards = { asked ->
            if (asked.info.purpose == PromptPurpose.SUMMON_TARGET) {
                seen = asked.candidates.map { it.card.name }.sorted()
                listOf(asked.candidates.first())
            } else null
        }
        val done = engine.activateCard(spell, me)
        seen to done
    }

    @Test
    fun `the summon prompt offers the same monsters whatever the deck order`() {
        for (lifeFirst in listOf(false, true)) {
            val answers = listOf(listOf(0, 1, 2, 3), listOf(2, 3, 0, 1), listOf(1, 0, 3, 2), listOf(2, 0, 3, 1)).map { offered(it, lifeFirst) }
            assertEquals("life first: $lifeFirst $answers", 1, answers.distinct().size)
            assertEquals(listOf("山札の竜", "山札の兵").sorted(), answers.first().first)
            assertTrue(answers.all { it.second })
        }
    }
}
