package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 応答で相手の行動が無効になるのは、応答として発動した効果が「無効にする」を実際に処理したときだけ。
 * カードのどこかに「無効にする」が書いてあるだけでは無効にならない。
 */
class ResponseNegationTest {

    private val script = Scripted()

    private fun drawSpell() = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))

    /** A がドローの魔法を発動し、B が [trap] で応答する盤面。 */
    private fun board(trap: CardInstance): Triple<GameState, GameEngine, CardInstance> {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        setTrap(foe, trap)
        foe.hand.add(testCard("捨て札", CardKind.MONSTER))
        foe.deck.add(testCard("相手の山札", CardKind.MONSTER))
        val spell = drawSpell()
        me.hand.add(spell)
        me.deck.add(testCard("山札", CardKind.MONSTER))
        script.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }
        return Triple(state, engine, spell)
    }

    /** ①：手札を1枚捨てて、その発動を無効にする ②：1枚ドローする。 */
    private fun twoWayTrap() = testCard(
        "二択の罠", CardKind.TRAP,
        EffectText(
            clauses = listOf(
                EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(NegateAction)),
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
            )
        )
    )

    @Test
    fun `answering with the effect that does not negate does not negate`() = runBlocking {
        val (state, engine, spell) = board(twoWayTrap())
        script.option = { _, options -> options.indexOfFirst { it.startsWith("②") } }

        engine.activateCard(spell, state.players[0])

        assertEquals("相手は②でドローした", 2, state.players[1].hand.size)
        assertTrue(state.log.none { it.contains("無効になった") || it.contains("無効にした") })
        assertEquals("A のドローは通る。ログ: ${state.log.takeLast(6)}", 1, state.players[0].hand.size)
    }

    @Test
    fun `answering with the negating effect negates`() = runBlocking {
        val (state, engine, spell) = board(twoWayTrap())
        script.option = { _, options -> options.indexOfFirst { it.startsWith("①") } }

        engine.activateCard(spell, state.players[0])

        assertTrue(state.log.any { it.contains("「ただのドロー」の発動は無効になった") })
        assertEquals("A はドローしていない", 0, state.players[0].hand.size)
    }

    @Test
    fun `a negation in an optional step that is declined does not negate`() = runBlocking {
        val trap = testCard(
            "迷う罠", CardKind.TRAP,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        actions = listOf(DrawAction(PlayerRef.SELF, 1), NegateAction),
                        optionalSteps = listOf(1)
                    )
                )
            )
        )
        val (state, engine, spell) = board(trap)
        script.yes = { it.info.purpose != PromptPurpose.OPTIONAL_STEP }

        engine.activateCard(spell, state.players[0])

        assertEquals("「無効にする」は行わなかったので、A のドローは通る", 1, state.players[0].hand.size)
    }

    @Test
    fun `a negation in the chosen branch negates and in the other branch does not`() = runBlocking {
        fun branchTrap() = testCard(
            "分かれ道の罠", CardKind.TRAP,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        branchMode = BranchMode.CHOOSE,
                        branches = listOf(
                            EffectBranch(actions = listOf(NegateAction)),
                            EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                        )
                    )
                )
            )
        )
        run {
            val (state, engine, spell) = board(branchTrap())
            script.option = { asked, _ -> if (asked.info.purpose == PromptPurpose.CHOOSE_BRANCH) 0 else 0 }
            engine.activateCard(spell, state.players[0])
            assertEquals("1つ目（無効にする）を選んだ", 0, state.players[0].hand.size)
        }
        run {
            val (state, engine, spell) = board(branchTrap())
            script.option = { asked, _ -> if (asked.info.purpose == PromptPurpose.CHOOSE_BRANCH) 1 else 0 }
            engine.activateCard(spell, state.players[0])
            assertEquals("2つ目（ドロー）を選んだ", 1, state.players[0].hand.size)
        }
    }

    @Test
    fun `a negation outside a response cannot be activated and negates nothing`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = testSpell("空振りの打ち消し", NegateAction)
        me.hand.add(spell)

        // レビュー b4 の R3-1 から：無効にするものが無いときの「無効にする」は、最後まで処理できない効果なので発動できない
        // （それまでは発動でき、「無効にするものが無かった。」と書いて、カードを使い切っていた）。
        assertFalse(engine.isActivatable(spell, me))
        engine.activateCard(spell, me)

        assertTrue(state.log.none { it == "発動を無効にした。" })
        assertTrue("not spent", me.hand.any { it === spell })
    }

    @Test
    fun `a negation that is not the response does nothing and says so`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        me.deck.add(testCard("山札", CardKind.MONSTER))
        foe.deck.add(testCard("相手の山札", CardKind.MONSTER))
        // 「1枚ドローし、無効にすることができる」（任意の手順）。任意の手順は足りなくても発動できるので、応答の外でも発動でき、
        // 「無効にする」まで進むと、無効にするものが無いことを書く。
        val spell = testCard("二つの札", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1), NegateAction), optionalSteps = listOf(1))
        )))
        me.hand.add(spell)

        engine.activateCard(spell, me)

        assertTrue(state.log.none { it == "発動を無効にした。" })
        assertTrue(state.log.contains("無効にするものが無かった。"))
    }
}
