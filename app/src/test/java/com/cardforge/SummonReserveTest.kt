package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「出すモンスターのレベル×100のライフを払う」のように、コストの前に選んだ特殊召喚のモンスターは、
 * 払った分のそのモンスターだけが出る。途中で誘発した別の効果がその選択を消したり横取りしたりせず、
 * 選んだ場所から動いていたら、ほかの場所からは出さない。
 */
class SummonReserveTest {

    private val script = Scripted()

    private val small = testCard("小さい方", CardKind.MONSTER, level = 1, atk = 100)
    private val big = testCard("大きい方", CardKind.MONSTER, level = 10, atk = 3000)

    /** ライフを「出すモンスターのレベル×100」払い、1枚ドローしてから、墓地のモンスターを特殊召喚する。 */
    private fun rankSpell() = testCard(
        "位階の術", CardKind.SPELL,
        EffectText(
            clauses = listOf(
                EffectClause(
                    costs = listOf(PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                    actions = listOf(
                        DrawAction(PlayerRef.SELF, 1),
                        SpecialSummonAction(
                            CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
                        )
                    )
                )
            )
        )
    )

    /** 「自分がドローした場合に発動できる」効果を持つモンスター。 */
    private fun drawWatcher(costs: List<Cost>, vararg actions: Action) = testCard(
        "見張り", CardKind.MONSTER,
        EffectText(
            clauses = listOf(
                EffectClause(
                    conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
                    costs = costs,
                    actions = actions.toList()
                )
            )
        )
    )

    private fun setUp(watcher: CardInstance): Pair<GameState, GameEngine> {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        me.graveyard.addAll(listOf(small, big))
        me.deck.addAll(listOf(testCard("山札1", CardKind.MONSTER), testCard("山札2", CardKind.MONSTER)))
        me.monsterZones[0] = watcher
        return state to engine
    }

    @Test
    fun `cancelling a nested optional trigger does not forget the monster the cost was paid for`() = runBlocking {
        val watcher = drawWatcher(listOf(DiscardCost(1)), RecoverAction(PlayerRef.SELF, 100))
        val (state, engine) = setUp(watcher)
        val me = state.players[0]
        val spell = rankSpell()
        me.hand.addAll(listOf(spell, testCard("手札", CardKind.MONSTER)))
        var askedAgain = 0
        script.cards = { asked ->
            when {
                asked.info.purpose == PromptPurpose.SUMMON_TARGET -> listOf(small)
                // 見張りのコストは、やめる。
                asked.info.purpose == PromptPurpose.COST && asked.info.subject === watcher -> emptyList()
                asked.prompt.contains("特殊召喚するモンスター") -> { askedAgain++; listOf(big) }
                else -> null
            }
        }

        assertTrue(engine.activateCard(spell, me))

        assertEquals("払ったのはレベル1の分", 7900, me.life)
        assertEquals("払ったあとで、出すモンスターを選び直させない", 0, askedAgain)
        assertSame(small, me.monsterZones.filterNotNull().first { it !== watcher })
        assertTrue(me.graveyard.any { it === big })
    }

    @Test
    fun `a nested optional trigger that is paid does not forget the monster the cost was paid for`() = runBlocking {
        val watcher = drawWatcher(listOf(DiscardCost(1)), RecoverAction(PlayerRef.SELF, 100))
        val (state, engine) = setUp(watcher)
        val me = state.players[0]
        val spell = rankSpell()
        me.hand.addAll(listOf(spell, testCard("手札", CardKind.MONSTER)))
        var askedAgain = 0
        script.cards = { asked ->
            when {
                asked.info.purpose == PromptPurpose.SUMMON_TARGET -> listOf(small)
                asked.prompt.contains("特殊召喚するモンスター") -> { askedAgain++; listOf(big) }
                else -> null
            }
        }

        assertTrue(engine.activateCard(spell, me))

        assertEquals("レベル1の分を払い、見張りで100回復", 8000, me.life)
        assertEquals(0, askedAgain)
        assertSame(small, me.monsterZones.filterNotNull().first { it !== watcher })
    }

    @Test
    fun `a nested special summon does not take over the outer choice`() = runBlocking {
        // 見張り：ドローしたら、墓地のモンスター1体を特殊召喚できる（こちらは選んで出す）。
        val watcher = drawWatcher(
            emptyList(),
            SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
            )
        )
        val (state, engine) = setUp(watcher)
        val me = state.players[0]
        val other = testCard("ほかの1体", CardKind.MONSTER, level = 4)
        me.graveyard.add(other)
        val spell = rankSpell()
        me.hand.add(spell)
        script.cards = { asked ->
            when {
                asked.info.purpose == PromptPurpose.SUMMON_TARGET -> listOf(small)
                asked.prompt.contains("特殊召喚するモンスター") -> listOf(other)
                else -> null
            }
        }

        assertTrue(engine.activateCard(spell, me))

        val field = me.monsterZones.filterNotNull()
        assertTrue("見張りは自分で選んだモンスターを出す: $field", field.any { it === other })
        assertTrue("術は払った分のモンスターを出す: $field", field.any { it === small })
        assertEquals("小さい方を出したのは術", spell.uid, small.summonedByUid)
        assertEquals("ほかの1体を出したのは見張り", watcher.uid, other.summonedByUid)
        assertTrue(me.graveyard.any { it === big })
        assertEquals(7900, me.life)
    }

    @Test
    fun `a reserved monster that left its zone is not summoned from where it went`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        me.graveyard.addAll(listOf(small, big))
        // B の罠：相手の墓地のカード1枚を除外する。
        val trap = setTrap(
            foe,
            testCard(
                "墓荒らし", CardKind.TRAP,
                EffectText(
                    clauses = listOf(
                        EffectClause(actions = listOf(BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD))))
                    )
                )
            )
        )
        val spell = testCard(
            "位階の術", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                        actions = listOf(
                            SpecialSummonAction(
                                CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
                            )
                        )
                    )
                )
            )
        )
        me.hand.add(spell)
        var askedAgain = 0
        script.cards = { asked ->
            when {
                asked.info.purpose == PromptPurpose.SUMMON_TARGET -> listOf(small)
                asked.info.purpose == PromptPurpose.RESPONSE -> listOf(trap)
                // B は A が選んだモンスターを除外する。
                asked.prompt.contains("除外する") -> listOf(small)
                asked.prompt.contains("特殊召喚するモンスター") -> { askedAgain++; listOf(big) }
                else -> null
            }
        }

        assertTrue(engine.activateCard(spell, me))

        assertTrue("除外された", me.banished.any { it === small })
        assertTrue("除外ゾーンから出てこない", me.monsterZones.all { it == null })
        assertEquals("ほかのモンスターを選び直させない", 0, askedAgain)
        assertFalse(state.log.none { it.contains("選んでおいたモンスター") })
    }
}
