package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1つの操作の中の発動の上限（GameEngine.MAX_TRIGGERS_PER_OPERATION）は、誘発した効果だけでなく、効果が発動させたカード
 * （「カードを発動する」）と応答の発動も数える（レビュー b5 の F5-10）。誘発だけを数えていたので、効果が発動させたカードと
 * それへの応答の問い合わせが、上限に届かないまま何十回も続いた（生成したカードの対戦 61226003：1手で86回の発動、42回の
 * 問い合わせ、2〜4秒）。
 */
class ActivationBudgetTest {
    private val max = 32

    @Test
    fun `an effect that activates every spell in the hand stops at the operation budget`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        repeat(40) { a.hand += testSpell("小さな火$it", DamageAction(PlayerRef.OPPONENT, 1)).also { s -> s.ownerIndex = 0 } }
        // B は伏せた罠を持ち、毎回応答を聞かれる（答えは「発動しない」）。
        setTrap(b, testCard("待つ罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 0)))))).also { it.ownerIndex = 1 })
        val all = testSpell("全部発動", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), selection = SelectionMode.ALL)))
            .also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(all, a))
        val activated = 8000 - b.life
        assertEquals("activated by the effect: at most the budget (was 40)", max, activated)
        assertEquals(1, state.log.count { it.startsWith("発動した効果が多すぎるため") })
        val questions = ui.asked.count { it.info.purpose == PromptPurpose.RESPONSE && it.playerIndex == 1 }
        assertTrue("response questions $questions", questions <= max + 1)
    }

    @Test
    fun `a few activations by an effect are all made`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        repeat(5) { a.hand += testSpell("小さな火$it", DamageAction(PlayerRef.OPPONENT, 1)).also { s -> s.ownerIndex = 0 } }
        val all = testSpell("全部発動", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), selection = SelectionMode.ALL)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(all, a))
        assertEquals(7995, b.life)
        assertTrue(state.log.none { it.contains("多すぎるため") })
    }

    @Test
    fun `once the operation budget is used no more responses are asked in that operation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // 【強制】お互いのライフが回復した場合、自分は100回復する（8枚で、1度の回復が上限まで誘発する）。
        fun healer(name: String) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.BOTH)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))
        for (p in listOf(a, b)) for (z in 0 until 4) p.monsterZones[z] = healer("癒しの輪${p.index}$z").also { it.ownerIndex = p.index }
        setTrap(b, testCard("待つ罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 0)))))).also { it.ownerIndex = 1 })
        // 回復し、それから手札の魔法を1枚発動する。回復の誘発で上限を使い切ったので、その魔法はもう発動しない。
        val tail = testSpell("後の火", DamageAction(PlayerRef.OPPONENT, 1000)).also { it.ownerIndex = 0; a.hand += it }
        val heal = testSpell("ひと癒し", RecoverAction(PlayerRef.SELF, 100),
            ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(heal, a))
        assertTrue("the spell after the storm is not activated: ${state.log.takeLast(4)}", a.hand.any { it === tail })
        assertEquals(1, state.log.count { it.contains("多すぎるため") })
    }
}
