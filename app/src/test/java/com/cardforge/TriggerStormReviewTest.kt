package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 誘発の嵐と、それを広げていた誘発の決まり。レビュー b4（r-engine-fuzz-3）の F3-6・F3-7・F3-12。
 *
 * - F3-6：深さ（4段）しか止めていなかったので、同じ出来事に答える効果が N 枚あると、1つの操作で N⁴ 回ほど発動した
 *   （生成したカードの対戦で、1回の発動が 87,392 回の発動と 39 万行のログになり、90 秒止まった）。1つの操作で誘発する
 *   効果は [MAX] 回まで。効果は、自分自身の発動には答えない。
 * - F3-7：「〜である、または〜した場合」のように状態と出来事を「または」でつないだ誘発が、状態が続く間はどの出来事にも
 *   答えて発動していた。誘発するのは、出来事のどれかが当てはまったときだけ。
 * - F3-12：1枚動くたびに出来事が起きるので、デッキを大きく墓地へ送ると、カードごと・効果ごとに永続効果を求め直して
 *   重かった（24枚で 0.4〜5 秒）。誘発しようがないカードは調べない。
 */
class TriggerStormReviewTest {

    /** エンジンの1つの操作で誘発できる数（GameEngine.MAX_TRIGGERS_PER_OPERATION）。 */
    private val MAX = 32

    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    private class Counter(state: GameState) {
        var lines = 0
        var activations = 0
        init {
            state.listener = object : GameStateListener {
                override fun logged(entry: LogEntry) {
                    lines++
                    if (entry.kind == LogKind.ACTIVATE) activations++
                }
            }
        }
    }

    private val budgetLine = "誘発した効果が多すぎるため"

    // ---------------------------------------------------------------------------------------------------------
    // F3-6
    // ---------------------------------------------------------------------------------------------------------

    /** 【強制】お互いのライフが回復した場合、自分は100回復する。 */
    private fun healer(name: String) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.BOTH)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))

    @Test
    fun `F3-6 one recovery through eight recover-on-recovery monsters stops at the per-operation budget`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        for (p in listOf(a, b)) for (z in 0 until 4) p.monsterZones[z] = healer("癒しの輪${p.index}$z")
        val heal = testSpell("ひと癒し", RecoverAction(PlayerRef.SELF, 100))
        a.hand += heal
        val count = Counter(state)
        assertTrue(engine.activateCard(heal, a))
        // 4b5c6ed：4,681 回の発動、9,363 行。
        assertEquals("the spell + at most $MAX triggered: ${state.log.takeLast(3)}", 1 + MAX, count.activations)
        assertEquals("one line says the rest was cut", 1, state.log.count { it.contains(budgetLine) })
        assertTrue("lines ${count.lines}", count.lines < 200)
    }

    @Test
    fun `F3-6 a granted activated-trigger on every card stops at the budget`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val granter = testCard("共鳴の場", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL),
                EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.BOTH)),
                    actions = listOf(DamageAction(PlayerRef.SELF, 1)))))))))
        a.monsterZones[4] = granter
        a.life = 1_000_000; b.life = 1_000_000
        for (p in listOf(a, b)) for (z in 0 until 4) p.monsterZones[z] = testCard("並ぶ者${p.index}$z", CardKind.MONSTER)
        a.deck += monster("山札0")
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        val count = Counter(state)
        val t = System.nanoTime()
        assertTrue(engine.activateCard(spell, a))
        val ms = (System.nanoTime() - t) / 1_000_000
        // 4b5c6ed：7,382 回の発動、14,765 行、2.5 秒。
        assertEquals(1 + MAX, count.activations)
        assertTrue("$ms ms", ms < 2_000)
        assertEquals("the draw still happened", 1, a.hand.size)
    }

    @Test
    fun `F3-6 the budget starts again with the next operation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        for (p in listOf(a, b)) for (z in 0 until 4) p.monsterZones[z] = healer("癒しの輪${p.index}$z")
        repeat(2) { a.hand += testSpell("ひと癒し$it", RecoverAction(PlayerRef.SELF, 100)) }
        val count = Counter(state)
        assertTrue(engine.activateCard(a.hand[0], a))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals("each spell gets its own budget", 2 * (1 + MAX), count.activations)
        assertEquals(2, state.log.count { it.contains(budgetLine) })
    }

    @Test
    fun `F3-6 a clause does not answer its own activation but answers another card's`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // ①：相手に100ダメージ。②：【強制】カードが発動した場合、相手に10ダメージ。
        val echo = testCard("こだま", CardKind.MONSTER, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
            EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.ACTIVATED, who = PlayerRef.BOTH)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 10))))))
        echo.summonedOnTurn = 1
        a.monsterZones[0] = echo
        // ①を発動：②は①の発動に答える（1回）。②の発動には②自身は答えない。
        assertTrue(engine.activateClauseForTest(echo, 0, a))
        assertEquals("① 100 + ② 10 once: ${state.log}", 8000 - 110, b.life)
        assertEquals(2, state.log.count { it.startsWith("Aは「こだま」の") })
        assertFalse(state.log.any { it.contains(budgetLine) || it.contains("続けて起きすぎた") })
    }

    @Test
    fun `F3-6 a 24-card mill with a graveyard trigger still fires once per card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // 【強制】相手のカードが墓地へ送られた場合、自分は100回復する。
        a.monsterZones[0] = testCard("墓守", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.OPPONENT)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))
        repeat(30) { b.deck += monster("B山札$it") }
        val mill = testSpell("大崩落", MillAction(PlayerRef.OPPONENT, 24))
        a.hand += mill
        assertTrue(engine.activateCard(mill, a))
        assertEquals(24, b.graveyard.size)
        assertEquals("24 recoveries", 8000 + 2400, a.life)
        assertFalse(state.log.any { it.contains(budgetLine) })
    }

    @Test
    fun `F3-6 the trigger-depth cap is unchanged`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        // 【強制】自分がライフを回復した場合、自分は100回復する（1枚だけ。深さの上限で止まる）。
        val one = testCard("ひとりの輪", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))
        a.monsterZones[0] = one
        a.hand += testSpell("ひと癒し", RecoverAction(PlayerRef.SELF, 100))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals("4 levels of triggers", 8000 + 100 + 4 * 100, a.life)
        assertEquals(1, state.log.count { it.contains("続けて起きすぎた") })
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-7
    // ---------------------------------------------------------------------------------------------------------

    /** 【強制】【条件】自分のライフが8000以下である、またはこのカードが除外された場合 ⇒ 自分は100回復する。 */
    private fun watcher() = testCard("見張りの像", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
        conditions = listOf(AnyOfCondition(listOf(
            LifeCondition(PlayerRef.SELF, Cmp.LE, 8000),
            EventCondition(GameEventType.BANISHED, selfOnly = true)))),
        actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))

    @Test
    fun `F3-7 an either-or condition with a state branch does not fire on a summon`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(5) { a.deck += monster("山札$it") }
        a.monsterZones[0] = watcher()
        val m = monster("ただのモンスター")
        a.hand += m
        assertTrue(engine.normalSummon(m, a, false))
        // 4b5c6ed：召喚と自分の発動に答えて8回発動した。
        assertEquals(state.log.toString(), 0, state.log.count { it.contains("「見張りの像」の①を発動") })
    }

    @Test
    fun `F3-7 the event branch of the either-or condition still fires`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val w = watcher()
        w.ownerIndex = 0
        a.monsterZones[0] = w
        // ライフは8000（状態も当てはまる）。除外されたら1回だけ発動する（「または」は出来事が当てはまったときに満たす）。
        val banish = testSpell("除外の術", BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        b.hand += banish
        state.turnPlayerIndex = 1
        assertTrue(engine.activateCard(banish, b))
        assertTrue(a.banished.any { it === w })
        assertEquals(state.log.toString(), 1, state.log.count { it.contains("「見張りの像」の①を発動") })
        assertEquals(8100, a.life)
    }

    @Test
    fun `F3-7 an either-or of two events fires on either`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(3) { a.deck += monster("山札$it") }
        // 【強制】自分がドローした場合、または自分がライフを回復した場合 ⇒ 相手に100ダメージ。
        a.monsterZones[0] = testCard("ふたつの耳", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(AnyOfCondition(listOf(
                EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF),
                EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)))),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))))))
        a.hand += testSpell("引いて癒す", DrawAction(PlayerRef.SELF, 1), RecoverAction(PlayerRef.SELF, 100))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals("one for the draw, one for the recovery", 7800, state.players[1].life)
    }

    @Test
    fun `F3-7 a state condition next to the event still qualifies it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(3) { a.deck += monster("山札$it") }
        // 【強制】自分がドローした場合で、自分のライフが5000以下なら ⇒ 相手に100ダメージ。
        a.monsterZones[0] = testCard("瀬戸際", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF), LifeCondition(PlayerRef.SELF, Cmp.LE, 5000)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))))))
        a.hand += testSpell("引く", DrawAction(PlayerRef.SELF, 1))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals("life 8000: no", 8000, state.players[1].life)
        a.life = 4000
        a.hand += testSpell("引く2", DrawAction(PlayerRef.SELF, 1))
        assertTrue(engine.activateCard(a.hand.last(), a))
        assertEquals(7900, state.players[1].life)
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-12
    // ---------------------------------------------------------------------------------------------------------

    /** 誘発する（特殊召喚に）けれど墓地へ送られた出来事には誘発しない、永続効果も持つカード（レビューの盤面と同じ）。 */
    private fun sleeper(name: String) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.OPTIONAL, locations = listOf(ActivationLocation.GRAVEYARD, ActivationLocation.FIELD, ActivationLocation.HAND),
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT)),
            costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1))),
        EffectClause(mode = ActivationMode.CONTINUOUS, conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), atLeast = 50)),
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)))
    )))

    private fun millOnce(): Long = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        for (p in listOf(a, b)) {
            repeat(30) { p.deck += sleeper("山札${p.index}$it") }
            repeat(12) { p.graveyard += sleeper("墓地${p.index}$it") }
            repeat(5) { p.hand += sleeper("手札${p.index}$it") }
            for (z in 0 until 4) p.monsterZones[z] = sleeper("場${p.index}$z")
        }
        val mill = testSpell("大崩落", MillAction(PlayerRef.OPPONENT, 24))
        a.hand += mill
        val t = System.nanoTime()
        engine.activateCard(mill, a)
        assertEquals(36, b.graveyard.size)
        (System.nanoTime() - t) / 1_000_000
    }

    @Test(timeout = 120_000)
    fun `F3-12 a 24-card mill on a mid-game board is fast once warm`() {
        val times = List(6) { millOnce() }
        // 4b5c6ed：[3204, 1189, 1319, 860, 787, 925] ms（負荷のある机上の JVM）。いま 10 ms 前後。余裕を見て 150 ms。
        assertTrue("24-card mill, ms per run (cold first): $times", times.drop(2).minOrNull()!! < 150)
    }

    @Test
    fun `F3-12 a granted graveyard trigger is still found after the speed-up`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // 自分のモンスターゾーンのカードに「相手のカードが墓地へ送られた場合、自分は100回復する」を与える。
        a.monsterZones[4] = testCard("授ける者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL, excludeSelf = true),
                EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.OPPONENT)),
                    actions = listOf(RecoverAction(PlayerRef.SELF, 100)))))))))
        a.monsterZones[0] = monster("受け取る者")
        repeat(5) { b.deck += monster("B山札$it") }
        a.hand += testSpell("崩落", MillAction(PlayerRef.OPPONENT, 3))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals(8300, a.life)
    }
}
