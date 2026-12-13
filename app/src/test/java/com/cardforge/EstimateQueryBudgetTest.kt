package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決まり B（レビュー b6 第8回の F8-4・F8-6）：
 *  - 1つの読むだけの問い合わせ（光るカードの一覧など）が開く「もしも」の写しは、盤面の大きさによらず
 *    [MAX_QUERY_COPIES] まで（1つの見積もりの上限 [MAX_ESTIMATE_COPIES] は、尋ねた人の盤面で見積もりうる数で割った分）。
 *    それまでは見積もり1つごとに 128 枚までで、墓地30枚・3つずつの効果で 1回の activatableCards が 10,800 枚開いていた。
 *  - 写しを使い切った後、全部の道で通ることを求める分かれ道（見えないカードで分からない場合分け）は、最初の道だけで
 *    通すのでなく、最後まで処理できないとする。
 * どれも時計ではなく、数（[GameEngine.whatIfCopies]）で確かめる（混んだ機械で時計のテストが落ちた：F6-6）。
 */
class EstimateQueryBudgetTest {
    private fun pick(who: PlayerRef, zone: ZoneType) = CardScope(who = who, zone = zone, count = 1, selection = SelectionMode.RANDOM)

    /** 違うカードを [k] 枚ずつ（ランダムに取ると、1枚ごとに違う取り方になる）。 */
    private fun distinct(list: MutableList<CardInstance>, tag: String, owner: Int, k: Int) =
        repeat(k) { i -> list += testCard("$tag$i", CardKind.MONSTER, level = 1 + i % 8).also { it.ownerIndex = owner } }

    /** 墓地に [n] 枚、それぞれ墓地で発動する効果を [clauses] 個（ランダムに取る手順4つ）持つ盤面。 */
    private fun heavyGraveyard(n: Int, clauses: Int): Pair<GameEngine, GameState> {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        distinct(a.banished, "除外", 0, 12); distinct(a.hand, "手札", 0, 11)
        distinct(b.graveyard, "相手墓地", 1, 12); distinct(b.banished, "相手除外", 1, 12)
        repeat(30) { a.deck += testCard("山札$it", CardKind.MONSTER).also { it.ownerIndex = 0 } }
        val clause = EffectClause(locations = listOf(ActivationLocation.GRAVEYARD), actions = listOf(
            BanishAction(pick(PlayerRef.SELF, ZoneType.HAND)),
            BanishAction(pick(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)),
            ToDeckAction(pick(PlayerRef.OPPONENT, ZoneType.BANISHED)),
            ToGraveAction(pick(PlayerRef.SELF, ZoneType.BANISHED)),
            DrawAction(PlayerRef.SELF, 1)))
        repeat(n) { i ->
            a.graveyard += CardInstance(newId(), CardDef(id = "gy-$i", name = "墓守$i", kind = CardKind.MONSTER,
                effect = EffectText(clauses = List(clauses) { clause }))).also { it.ownerIndex = 0 }
        }
        return engine to state
    }

    private fun copies(engine: GameEngine, query: () -> Unit): Long {
        val before = engine.whatIfCopies
        query()
        return engine.whatIfCopies - before
    }

    @Test
    fun `one top-level query opens at most MAX_QUERY_COPIES copies however many cards and effects there are`() {
        val (engine, state) = heavyGraveyard(30, 3)
        val a = state.players[0]
        val listed = copies(engine) { engine.activatableCards(a) }
        val actionable = copies(engine) { engine.actionableCards(a) }
        val refusals = copies(engine) { engine.activationRefusals(a) }
        assertTrue("activatableCards opened $listed copies", listed <= MAX_QUERY_COPIES)
        assertTrue("actionableCards opened $actionable copies", actionable <= MAX_QUERY_COPIES)
        assertTrue("activationRefusals opened $refusals copies", refusals <= MAX_QUERY_COPIES)
    }

    @Test
    fun `a bigger board still stays within the bound`() {
        val (engine, state) = heavyGraveyard(40, 6)
        val a = state.players[0]
        val listed = copies(engine) { engine.activatableCards(a) }
        assertTrue("activatableCards opened $listed copies", listed <= MAX_QUERY_COPIES)
    }

    @Test
    fun `the list, the single check and the refusal text agree on a board that splits the budget`() {
        val (engine, state) = heavyGraveyard(30, 3)
        val a = state.players[0]
        val listed = engine.activatableCards(a).toSet()
        val refusals = engine.activationRefusals(a)
        for (card in a.graveyard + a.hand) {
            assertEquals("${card.card.name}: isActivatable", card in listed, engine.isActivatable(card, a))
            assertEquals("${card.card.name}: refusal", card in listed, refusals[card] == null)
        }
    }

    @Test
    fun `a small board keeps the whole budget of one estimate`() = runBlocking {
        // 見積もりうる数が少なければ（8つまで）、1つの見積もりは 128 枚まで使える：ランダムに取る手順2つ（11×11 通り）を
        // 全部確かめ、デッキが尽きる取り方があれば一覧に出さない。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        distinct(a.banished, "除外", 0, 11)
        distinct(a.graveyard, "墓地", 0, 11)
        a.deck += testCard("山札", CardKind.MONSTER).also { it.ownerIndex = 0 }
        val card = testSpell("掘り出す",
            ToHandAction(pick(PlayerRef.SELF, ZoneType.GRAVEYARD)),
            ToGraveAction(pick(PlayerRef.SELF, ZoneType.BANISHED)),
            DrawAction(PlayerRef.SELF, 1)
        ).also { it.ownerIndex = 0; a.hand += it }
        val used = copies(engine) { assertEquals(true, engine.isActivatable(card, a)) }
        assertTrue("used $used copies (the whole budget of one estimate is available)", used >= 100)
    }

    /**
     * F8-6：入れ子の「カードを発動する」が写しを使い切ったあと、見えないカードで分からない場合分け（「最初に当てはまる
     * もの」）は、当てはまる側だけで通さない。重い呪文（ランダムに取る手順4つ）でも軽い呪文でも、else の2枚ドロー
     * （デッキ1枚）で尽きるので、一覧に出ない。
     */
    @Test
    fun `past the cap a hidden-condition branch is not judged by its permissive side`() {
        fun play(heavy: Boolean): Pair<Boolean, Boolean> = runBlocking {
            val (state, _) = scriptedGame(Scripted())
            val engine = GameEngine(state, Scripted(), kotlin.random.Random(1))
            val a = state.players[0]
            val b = state.players[1]
            distinct(a.banished, "除外", 0, 12); distinct(a.graveyard, "墓地", 0, 12)
            distinct(b.graveyard, "相手墓地", 1, 12); distinct(b.banished, "相手除外", 1, 12)
            b.hand += testSpell("相手の魔法", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 1 }
            a.deck += testCard("山札", CardKind.MONSTER).also { it.ownerIndex = 0 }
            val steps: List<Action> = if (heavy) listOf(
                ToHandAction(pick(PlayerRef.SELF, ZoneType.GRAVEYARD)),
                ToGraveAction(pick(PlayerRef.SELF, ZoneType.BANISHED)),
                BanishAction(pick(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)),
                ToDeckAction(pick(PlayerRef.OPPONENT, ZoneType.BANISHED))
            ) else listOf(RecoverAction(PlayerRef.SELF, 100))
            a.hand += testSpell("重い呪文", *steps.toTypedArray()).also { it.ownerIndex = 0 }
            val card = testCard("賭けて唱える", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1))),
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))))),
                        actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                    EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 2)))
                ),
                branchMode = BranchMode.FIRST_MATCH
            )))).also { it.ownerIndex = 0; a.hand += it }
            val listed = engine.isActivatable(card, a)
            if (listed) engine.activateCard(card, a)
            listed to (state.outcome?.reason == DuelEndReason.DECK_OUT)
        }
        assertEquals("light nested spell", false to false, play(false))
        assertEquals("heavy nested spell", false to false, play(true))
    }

    @Test
    fun `past the cap a hidden-condition branch whose both ways resolve is still not proven, so it is not listed`() = runBlocking {
        // 写しが無いと、両方の道を確かめられない：「どちらでも通る」と言えないので出さない（出しすぎない側）。
        // 写しがあれば（重い呪文が無ければ）両方を確かめて出す。
        fun listed(heavy: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            distinct(a.banished, "除外", 0, 12); distinct(a.graveyard, "墓地", 0, 12)
            distinct(b.graveyard, "相手墓地", 1, 12); distinct(b.banished, "相手除外", 1, 12)
            b.hand += testSpell("相手の魔法", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 1 }
            repeat(5) { a.deck += testCard("山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
            val steps: List<Action> = if (heavy) listOf(
                ToHandAction(pick(PlayerRef.SELF, ZoneType.GRAVEYARD)),
                ToGraveAction(pick(PlayerRef.SELF, ZoneType.BANISHED)),
                BanishAction(pick(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)),
                ToDeckAction(pick(PlayerRef.OPPONENT, ZoneType.BANISHED))
            ) else listOf(RecoverAction(PlayerRef.SELF, 100))
            a.hand += testSpell("呪文", *steps.toTypedArray()).also { it.ownerIndex = 0 }
            val card = testCard("賭けて唱える", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1))),
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))))),
                        actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                    EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 2)))
                ),
                branchMode = BranchMode.FIRST_MATCH
            )))).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertEquals("both ways checked", true, listed(heavy = false))
        assertEquals("no copy left for the second way", false, listed(heavy = true))
    }
}
