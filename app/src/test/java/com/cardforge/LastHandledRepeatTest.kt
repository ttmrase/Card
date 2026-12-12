package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b4 第4回（F4-11）：2つのコストで同じカードを見せると、そのカードが「直前に扱ったカード」に2度入っていた
 * （F3-8 の修正から）。「直前に扱ったカード」から選ぶ問い合わせに同じカードが2枚並び、画面の一覧（カードごとに1行）が
 * 落ちる。レベルも2度数えていた。見つけたのは regular の種 41206003（GeneratedCardFuzzTest）。
 */
class LastHandledRepeatTest {
    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    /** 「このカードを見せ、このカードを見せる」をコストに、[actions] をする場のモンスター。 */
    private fun twiceShown(vararg actions: Action) = testCard(
        "二度見せの札", CardKind.MONSTER, level = 4, effect = EffectText(clauses = listOf(EffectClause(
            costs = listOf(RevealCost(CardScope(selfOnly = true)), RevealCost(CardScope(selfOnly = true))),
            actions = actions.toList()
        )))
    )

    private fun distinctCount(cards: List<CardInstance>) = cards.distinctBy { System.identityHashCode(it) }.size

    @Test
    fun `a choice among the last handled cards lists a card shown by two costs once`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val card = twiceShown(DamageAction(PlayerRef.OPPONENT, 100), ToHandAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED)))
            .also { it.ownerIndex = 0; it.summonedOnTurn = 1; a.monsterZones[0] = it }
        assertTrue(engine.activateCard(card, a))
        val choice = ui.asked.single { it.prompt.contains("手札に加える") }
        assertEquals("listed: ${choice.candidates.map { it.card.name }}", 1, choice.candidates.size)
        assertTrue("the card went to the hand", a.hand.any { it === card })
    }

    @Test
    fun `the level of a card shown by two costs is counted once`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = twiceShown(DamageAction(PlayerRef.OPPONENT, 0, amountValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = 100)))
            .also { it.ownerIndex = 0; it.summonedOnTurn = 1; a.monsterZones[0] = it }
        assertTrue(engine.activateCard(card, a))
        assertEquals("level 4 x 100 once: ${state.log.takeLast(4)}", 7600, b.life)
    }

    @Test
    fun `two hand reveals of the same card count it once`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val shownCard = monster("見せる札").also { it.ownerIndex = 0; a.hand += it }
        // 「手札を1枚見せ、手札を1枚見せる」：控えめな答えは2度とも先頭の同じカード。
        val handReveal = RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1, excludeSelf = true))
        val spell = testSpell(
            "二度の見せ", DamageAction(PlayerRef.OPPONENT, 0, amountValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = 100)),
            costs = listOf(handReveal, handReveal)
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(spell, a))
        assertEquals("the same card was shown by both costs", 2, state.log.count { it.contains("「見せる札」を相手に見せた") })
        assertEquals("level 4 x 100 once: ${state.log.takeLast(4)}", 7600, b.life)
        assertTrue(a.hand.any { it === shownCard })
    }

    @Test
    fun `a card shown by a cost and then handled by the effect is one last handled card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        // 見せたカードを、次の効果が「直前に扱ったカード」として選ぶ。並ぶのは1枚。
        val card = twiceShown(DamageAction(PlayerRef.OPPONENT, 100))
            .also { it.ownerIndex = 0; it.summonedOnTurn = 1; a.monsterZones[0] = it }
        assertTrue(engine.activateCard(card, a))
        val follow = testSpell("見たものを戻す", ToHandAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(follow, a))
        val choices = ui.asked.filter { it.prompt.contains("手札に加える") }
        assertTrue("no list with one card twice: ${choices.map { c -> c.candidates.map { it.card.name } }}",
            choices.all { distinctCount(it.candidates) == it.candidates.size })
        assertTrue(a.hand.any { it === card })
    }

    /** 画面の入口の守り：同じカードが2度来ても、一覧には1度だけ並べる（画面が落ちない）。 */
    @Test
    fun `the duel screen's selection never holds the same card twice`() = runBlocking {
        val c = testController(versusAi = false)
        c.attach(this)
        // 画面の問い合わせ係（UiInteraction）はエンジンの中にしか無いので、エンジンから取り出して直接呼ぶ。
        val field = GameEngine::class.java.getDeclaredField("interaction").apply { isAccessible = true }
        val ui = field.get(c.engine) as Interaction
        val card = c.state.players[0].hand.first()
        var answer: List<CardInstance>? = null
        val job = launch { answer = ui.chooseCards(0, "選択", listOf(card, card), 2, 2, PromptInfo()) }
        yield()
        val prompt = c.pendingPrompt as DuelPrompt.CardSelection
        assertEquals("one row per card", 1, prompt.candidates.size)
        assertEquals("the screen can still answer", 1, prompt.min)
        c.resolveSelection(listOf(card), prompt)
        job.join()
        assertEquals(listOf(card), answer)
    }
}
