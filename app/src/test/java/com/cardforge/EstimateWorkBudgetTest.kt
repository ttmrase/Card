package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * バッチ6（決まり B）：1つの見積もりが開く「もしも」の写しは、合わせて [MAX_ESTIMATE_COPIES] 枚まで。
 * 分かれ道ごとに数を抑えても、続けば掛け算になった：12通りのランダムな取り方が4つ続くと 12^4 通りで、1度の
 * isActivatable に3〜4秒かかった（レビュー b5 第7回の F7-3）。手間は時間ではなく、開いた写しの数
 * （[GameEngine.whatIfCopies]）で測る（時間で測るテストは、混んだ機械で落ちた：F6-6）。
 *
 * どのカードも、写しが掛け算で増えるように作る。上限が無かったとき（af05fa2）は、4つ続くランダムな取り方の
 * カード1枚で 22,000 枚を超えた。
 */
class EstimateWorkBudgetTest {
    private fun monster(name: String, owner: Int = 0, level: Int = 4) =
        testCard(name, CardKind.MONSTER, level = level).also { it.ownerIndex = owner }

    /** 12枚の違うカード。ランダムな取り方が、1枚ずつ別の道になる（[MAX_RANDOM_OUTCOMES] いっぱい）。 */
    private fun distinct(list: MutableList<CardInstance>, tag: String, owner: Int, n: Int = 12) =
        repeat(n) { i -> list += testCard("$tag$i", CardKind.MONSTER, level = 1 + i % 8).also { it.ownerIndex = owner } }

    private fun pick(who: PlayerRef, zone: ZoneType) = CardScope(who = who, zone = zone, count = 1, selection = SelectionMode.RANDOM)

    /** ランダムに1枚ずつ動かす手順（どれも12通り）を [steps] 個並べ、最後に [last] を足した魔法。 */
    private fun randomPicks(steps: Int, vararg last: Action): Array<Action> {
        val moves = listOf(
            ToHandAction(pick(PlayerRef.SELF, ZoneType.GRAVEYARD)),
            ToGraveAction(pick(PlayerRef.SELF, ZoneType.BANISHED)),
            BanishAction(pick(PlayerRef.SELF, ZoneType.HAND)),
            BanishAction(pick(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)),
            ToDeckAction(pick(PlayerRef.OPPONENT, ZoneType.BANISHED)),
            ToGraveAction(pick(PlayerRef.OPPONENT, ZoneType.HAND))
        )
        return (moves.take(steps) + last).toTypedArray()
    }

    private class Board(val state: GameState, val engine: GameEngine) {
        val a get() = state.players[0]
        val b get() = state.players[1]

        /** [block] のあいだに開いた写しの数。 */
        fun copies(block: () -> Unit): Long {
            val before = engine.whatIfCopies
            block()
            return engine.whatIfCopies - before
        }
    }

    private fun board(): Board {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        distinct(a.graveyard, "墓地", 0); distinct(a.banished, "除外", 0); distinct(a.hand, "手札", 0, 11)
        distinct(b.graveyard, "相手墓地", 1); distinct(b.banished, "相手除外", 1)
        repeat(10) { a.deck += monster("山札$it") }
        return Board(state, engine)
    }

    @Test
    fun `random picks in a row open at most the cap`() = runBlocking {
        for (steps in 1..5) {
            val board = board()
            val card = testSpell("ばらばらに", *randomPicks(steps, DrawAction(PlayerRef.SELF, 1))).also { it.ownerIndex = 0; board.a.hand += it }
            val used = board.copies { board.engine.isActivatable(card, board.a) }
            // 効果は1つ：見積もりは1つ（効果の確かめ）。カードの発動の確かめは、写しを開く前に断られる。
            assertTrue("$steps random steps opened $used copies (cap $MAX_ESTIMATE_COPIES)", used <= MAX_ESTIMATE_COPIES)
            if (steps <= 1) assertTrue("one step is enumerated: $used", used >= 12)
        }
    }

    /** 上限に届いても、運だけで負ける発動は出さない（いちばん悪そうな取り方で見る：決まった1つの道）。 */
    @Test
    fun `past the cap a draw the deck cannot cover is still not listed`() = runBlocking {
        for (steps in listOf(1, 4, 6)) {
            val board = board()
            val draws = board.a.deck.size + 1
            val card = testSpell("ばらばらに", *randomPicks(steps, DrawAction(PlayerRef.SELF, draws))).also { it.ownerIndex = 0; board.a.hand += it }
            assertFalse("$steps steps", board.engine.isActivatable(card, board.a))
        }
    }

    /**
     * 上限に届いたあと、自分のデッキからランダムに取るカードは、どれになるかを確かめていない：身代わりにして、レベルは
     * デッキでいちばん高いものとして読む（引くのが多い方：運だけで負ける発動を出さない）。
     */
    @Test
    fun `past the cap a random pick from the own deck is read at the deck's highest level`() = runBlocking {
        fun listed(highLevel: Int): Boolean {
            val board = board()
            board.a.deck.clear()
            board.a.deck += listOf(monster("低い兵", level = 1), monster("中の兵", level = 1), monster("高い兵", level = highLevel))
            board.a.deck += (0 until 3).map { monster("山札$it", level = 1) }
            val card = testSpell("ばらばらに引く", *randomPicks(4,
                ToHandAction(pick(PlayerRef.SELF, ZoneType.DECK)),
                DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED))
            )).also { it.ownerIndex = 0; board.a.hand += it }
            return board.engine.isActivatable(card, board.a)
        }
        // デッキは6枚、1枚を手札に加えたあと5枚。レベル8が出ると引けない。
        assertFalse(listed(highLevel = 8))
        assertTrue(listed(highLevel = 1))
    }

    /** 「カードを発動する」で発動させるカードの見積もり（入れ子）も、同じ上限を分け合う。 */
    @Test
    fun `nested card activations share the cap`() = runBlocking {
        val board = board()
        // デッキの魔法は、どれも4つのランダムな取り方を持つ。発動させる候補を確かめるたびに、入れ子の見積もりが開く。
        board.a.deck.clear()
        repeat(8) { i -> board.a.deck += testSpell("山札の魔法$i", *randomPicks(4, DrawAction(PlayerRef.SELF, 0))).also { it.ownerIndex = 0 } }
        val card = testSpell("呼び出す儀",
            ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)),
            *randomPicks(2)
        ).also { it.ownerIndex = 0; board.a.hand += it }
        val used = board.copies { board.engine.isActivatable(card, board.a) }
        assertTrue("opened $used copies (cap $MAX_ESTIMATE_COPIES)", used <= MAX_ESTIMATE_COPIES)
    }

    /** 「1つ選ぶ」場合分けと儀式召喚の選び方も、同じ上限の中。 */
    @Test
    fun `chosen branches and material summons share the cap`() = runBlocking {
        val board = board()
        val ritual = MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.CHOOSE),
            destination = MoveDestination.GRAVEYARD
        )
        val branch = EffectBranch(conditions = emptyList(), actions = randomPicks(3, ritual).toList())
        val card = testCard("選んで呼ぶ", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = randomPicks(2).toList(),
            branches = listOf(branch, branch, branch),
            branchMode = BranchMode.CHOOSE
        )))).also { it.ownerIndex = 0; board.a.hand += it }
        val used = board.copies { board.engine.isActivatable(card, board.a) }
        assertTrue("opened $used copies (cap $MAX_ESTIMATE_COPIES)", used <= MAX_ESTIMATE_COPIES)
    }

    /** 光るカードの一覧は、カードと効果ごとに1つの見積もり：手札のどのカードも掛け算のカードでも、上限 × 効果の数まで。 */
    @Test
    fun `the glow of a whole hand is bounded by the cap per effect`() = runBlocking {
        val board = board()
        board.a.hand.clear()
        val cards = (0 until 6).map { i ->
            testSpell("ばらばらに$i", *randomPicks(5, DrawAction(PlayerRef.SELF, 1))).also { it.ownerIndex = 0; board.a.hand += it }
        }
        val used = board.copies {
            board.engine.activatableCards(board.a)
            board.engine.activationRefusals(board.a)
        }
        // 一覧と理由の文で、カードごとに効果の見積もりが2度ずつ。
        assertTrue("opened $used copies for ${cards.size} cards", used <= 2L * cards.size * MAX_ESTIMATE_COPIES)
    }
}
