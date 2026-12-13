package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決まり B（レビュー b6 第9回の F9-2）：いちばん外側の問い合わせは、中の見積もり全部（見直し・相手の効果の見積もりも）で
 * 1つの写しの残り（[MAX_QUERY_COPIES]）を分け合う。1つの見積もりの分は尋ねた人の盤面で割るので、ターン終了の確かめ
 * （[GameEngine.endTurnCheck]）が見積もる相手の【強制】のフェイズの効果は、その外だった：相手の墓地に重い効果のカードが
 * 40枚あると、1回で 4,217 枚の写しを開いた。使い切ったら、残りの見積もりは写しを開かずに決まった1つの道で見る。
 */
class QueryWideBudgetTest {
    private fun pickGy() = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1, selection = SelectionMode.RANDOM)

    /** B の墓地：[n] 枚（11種）の「【強制】相手のバトルフェイズ：自分の墓地からランダムに1枚除外×3、その後、手札にレベル5以上がいれば1枚ドロー、いなければ100回復」。 */
    private fun board(n: Int, phase: Phase = Phase.MAIN1): Pair<GameEngine, GameState> {
        val (state, engine) = scriptedGame(Scripted(), turn = 2, phase = phase)
        val a = state.players[0]
        val b = state.players[1]
        a.monsterZones[0] = testCard("Aの兵", CardKind.MONSTER).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        repeat(10) { a.deck += testCard("Aの山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        repeat(3) { b.hand += testCard("Bの手札$it", CardKind.MONSTER, level = 3 + it * 2).also { c -> c.ownerIndex = 1 } }
        repeat(10) { b.deck += testCard("Bの山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 1 } }
        val clause = EffectClause(
            mode = ActivationMode.MANDATORY,
            locations = listOf(ActivationLocation.GRAVEYARD),
            conditions = listOf(PhaseCondition(listOf(Phase.BATTLE), who = PlayerRef.OPPONENT)),
            actions = listOf(BanishAction(pickGy()), BanishAction(pickGy()), BanishAction(pickGy())),
            branchMode = BranchMode.FIRST_MATCH,
            branches = listOf(
                EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(LevelFilter(Cmp.GE, 5))))),
                    actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 100))))
        )
        val defs = List(11) { i -> CardDef(id = "bgy-$i", name = "墓の番人$i", kind = CardKind.MONSTER, level = 1 + i % 8, effect = EffectText(clauses = listOf(clause))) }
        repeat(n) { i -> b.graveyard += CardInstance(newId(), defs[i % defs.size]).also { it.ownerIndex = 1 } }
        return engine to state
    }

    private fun copies(engine: GameEngine, q: () -> Unit): Long { val c0 = engine.whatIfCopies; q(); return engine.whatIfCopies - c0 }

    @Test
    fun `one endTurnCheck stays within MAX_QUERY_COPIES whatever the opponent's graveyard holds`() {
        for (n in listOf(40, 60)) {
            val (engine, state) = board(n)
            val c = copies(engine) { engine.endTurnCheck(state.players[0]) }
            assertTrue("endTurnCheck opened $c copies with $n cards, bound $MAX_QUERY_COPIES", c <= MAX_QUERY_COPIES)
        }
    }

    @Test
    fun `from the draw phase too`() {
        val (engine, state) = board(40, Phase.DRAW)
        val c = copies(engine) { engine.endTurnCheck(state.players[0]) }
        assertTrue("endTurnCheck (draw phase) opened $c copies, bound $MAX_QUERY_COPIES", c <= MAX_QUERY_COPIES)
    }

    @Test
    fun `within the budget the answer is the same as before`() {
        // 盤面ごとの答えは、全体の写しを使い切らない盤面（ここでは8枚まで：986枚）では前と同じ（前の版で測った値）。
        // 3枚：相手の【強制】の効果は最後まで見積もれ、バトルフェイズに入ると起きるので、攻撃できるとは言わない。
        // 6枚：1つの見積もりの分（128枚）を超えて「最後まで処理できない」になり、攻撃できると言う（前から同じ）。
        for ((n, attackers) in listOf(0 to 1, 2 to 1, 3 to 0, 4 to 0, 6 to 1, 8 to 1)) {
            val (engine, state) = board(n)
            assertEquals("n=$n", attackers, engine.endTurnCheck(state.players[0]).attackers.size)
        }
    }
}
