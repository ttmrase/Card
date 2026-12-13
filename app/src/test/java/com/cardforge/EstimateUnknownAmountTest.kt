package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 中身の分からないカードから読む数と、自分のデッキからどれか分からないカードが抜けたあと（レビュー b6 第8回の F8-2・F8-3）。
 *  - 数（数える・レベル・直前に扱った数）が中身の分からないカード（相手の見えないカード・自分のデッキから引いた身代わり）で
 *    変わるなら、多い側と少ない側の両方で最後まで処理できるときだけ一覧に出す。それまでは見えないカードを多い側だけで、
 *    身代わりを少ない側（数えない）だけで読んでいたので、負の倍率や「送った枚数だけ引く」で、一覧に出てデッキが尽きた。
 *  - 引いた・送ったあとにデッキの中身を読むなら、どのカードが抜けたかの組み合わせごとに確かめる。それまでは決まった1枚
 *    （カードの id の順）が抜けたものとして見ていたので、答えがカードの id で変わり、デッキが尽きる場合を見落とした。
 * どれも、一覧に出たら発動してみて、デッキが尽きない（効果で負けない）ことも確かめる。
 */
class EstimateUnknownAmountTest {
    private fun monster(name: String, owner: Int, level: Int = 4, id: String = newId()) =
        CardInstance(newId(), CardDef(id = id, name = name, kind = CardKind.MONSTER, level = level, atk = 1200, def = 800))
            .also { it.ownerIndex = owner }

    private fun spell(name: String, owner: Int, id: String = newId()) =
        CardInstance(newId(), CardDef(id = id, name = name, kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))))
            .also { it.ownerIndex = owner }

    private fun all(who: PlayerRef, zone: ZoneType, vararg filters: CardFilter) =
        CardScope(who = who, zone = zone, filters = filters.toList(), selection = SelectionMode.ALL)

    /** A の魔法 [actions] を、[setup] した盤面（A のデッキは [seed] で混ぜる）で：一覧に出たか、発動してデッキ切れで負けたか。 */
    private fun play(seed: Int, setup: (GameState) -> Unit, vararg actions: Action): Pair<Boolean, Boolean> = runBlocking {
        val (state, _) = scriptedGame(Scripted())
        val engine = GameEngine(state, Scripted(), kotlin.random.Random(seed))
        val a = state.players[0]
        setup(state)
        a.deck.shuffle(kotlin.random.Random(seed))
        val card = testSpell("試しの一手", *actions).also { it.ownerIndex = 0; a.hand += it }
        val listed = engine.isActivatable(card, a)
        if (listed) engine.activateCard(card, a)
        listed to (state.outcome?.reason == DuelEndReason.DECK_OUT)
    }

    // ---- 見えないカードの数（F8-3）

    @Test
    fun `a negative multiplier on the opponent's hidden hand is judged at the fewest too`() {
        fun run(handIsMonsters: Boolean) = play(0, { s ->
            s.players[1].hand += (0 until 3).map { if (handIsMonsters) monster("相手の兵$it", 1) else spell("相手の魔法$it", 1) }
            s.players[0].deck += (0 until 2).map { monster("山札$it", 0) }
        }, DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.OPPONENT, ZoneType.HAND, KindFilter(CardKind.MONSTER)), multiplier = -1, base = 5)))
        // 相手の手札が魔法なら5枚引く（デッキ2枚）。見えないので、どちらでも一覧に出さない。
        assertEquals(false to false, run(handIsMonsters = false))
        assertEquals(false to false, run(handIsMonsters = true))
    }

    @Test
    fun `a negative multiplier on a hidden card's level is judged at the lowest level too`() {
        val r = play(0, { s ->
            s.players[1].hand += monster("相手の兵", 1, level = 3)
            s.players[0].deck += (0 until 2).map { monster("山札$it", 0) }
        }, ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.RANDOM)),
            DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = -1, base = 13)))
        assertEquals(false to false, r)
    }

    @Test
    fun `a positive multiplier on hidden cards is still listed when the deck covers the most`() {
        // 数は多い側（3枚）で引ける：少ない側（0枚）も通るので、一覧に出る（数え方を変えても、出しすぎない側にしただけ）。
        val r = play(0, { s ->
            s.players[1].hand += (0 until 3).map { spell("相手の魔法$it", 1) }
            s.players[0].deck += (0 until 3).map { monster("山札$it", 0) }
        }, DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.OPPONENT, ZoneType.HAND, KindFilter(CardKind.MONSTER)), multiplier = 1)))
        assertEquals(true to false, r)
    }

    @Test
    fun `a handled count after a hidden match is read at the fewest too`() {
        // 相手の手札のモンスターを全部除外し、「5−除外した数」だけ引く：除外したか分からないので、少ない側（0枚）も見る。
        val r = play(0, { s ->
            s.players[1].hand += (0 until 3).map { spell("相手の魔法$it", 1) }
            s.players[0].deck += (0 until 3).map { monster("山札$it", 0) }
        }, BanishAction(all(PlayerRef.OPPONENT, ZoneType.HAND, KindFilter(CardKind.MONSTER))),
            DrawAction(PlayerRef.SELF, countValue = AffectedCountValue(multiplier = -1, base = 5)))
        assertEquals(false to false, r)
    }

    @Test
    fun `a handled count without a content filter is sure`() {
        // フィルタの無い除外は、見えないカードでも必ず扱う：直前に扱った数は2枚で、引くのは3枚（デッキ3枚）。
        val r = play(0, { s ->
            s.players[1].hand += (0 until 2).map { spell("相手の魔法$it", 1) }
            s.players[0].deck += (0 until 3).map { monster("山札$it", 0) }
        }, BanishAction(all(PlayerRef.OPPONENT, ZoneType.HAND)),
            DrawAction(PlayerRef.SELF, countValue = AffectedCountValue(multiplier = -1, base = 5)))
        assertEquals(true to false, r)
    }

    // ---- 自分のデッキから引いた・送ったカード（F8-2）

    @Test
    fun `cards milled from the own deck are counted at the most`() {
        val r = play(0, { s -> s.players[0].deck += (0 until 5).map { monster("山札の兵$it", 0) } },
            MillAction(PlayerRef.SELF, 3),
            DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.GRAVEYARD, KindFilter(CardKind.MONSTER)), multiplier = 1)))
        assertEquals(false to false, r)
    }

    @Test
    fun `cards drawn from the own deck are counted at the most`() {
        val r = play(0, { s -> s.players[0].deck += (0 until 3).map { monster("山札の兵$it", 0) } },
            DrawAction(PlayerRef.SELF, 2),
            DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.HAND, KindFilter(CardKind.MONSTER)), multiplier = 1)))
        assertEquals(false to false, r)
    }

    @Test
    fun `a drawn card still matches no later target filter`() {
        // 14.2 の 1 のまま：引いたカードは手順の対象の候補には入らない（手札にモンスターが無ければ出さない）。
        val r = play(0, { s -> s.players[0].deck += (0 until 3).map { monster("山札の兵$it", 0) } },
            DrawAction(PlayerRef.SELF, 1),
            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        assertEquals(false, r.first)
    }

    @Test
    fun `a deck read after a draw is checked for every card that can leave, whatever the card ids are`() {
        fun run(monsterId: String) = (0 until 8).map { seed ->
            play(seed, { s ->
                s.players[0].deck += monster("山札の兵", 0, id = monsterId)
                s.players[0].deck += spell("山札の魔法", 0, id = "b-spell")
            }, DrawAction(PlayerRef.SELF, 1),
                DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.DECK, KindFilter(CardKind.MONSTER)), multiplier = 2)))
        }
        val low = run("a-monster")
        val high = run("z-monster")
        assertEquals(listOf(false), (low + high).map { it.first }.distinct())
        assertEquals(0, (low + high).count { it.second })
    }

    @Test
    fun `a random deck pick after a draw sees the cards the draw may have left`() {
        val r = (0 until 12).map { seed ->
            play(seed, { s ->
                val d = s.players[0].deck
                d += monster("小さな兵", 0, level = 1, id = "m-small")
                d += monster("大きな竜", 0, level = 4, id = "a-big")
                d += spell("山札の魔法1", 0, id = "s-1")
                d += spell("山札の魔法2", 0, id = "s-2")
            }, DrawAction(PlayerRef.SELF, 1),
                ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, selection = SelectionMode.RANDOM)),
                DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED)))
        }
        assertEquals("decked out in ${r.count { it.second }}", 0, r.count { it.first && it.second })
        assertEquals(listOf(false), r.map { it.first }.distinct())
    }

    @Test
    fun `a deck read after a draw is listed when every card that can leave works`() {
        // デッキに大きな竜（レベル4）が2枚：1枚引いても、もう1枚はデッキにある。どれを引いても、デッキからランダムに
        // 送るモンスターは大きな竜で、4枚引く（デッキは引いた後で5枚、送った後で4枚）。
        val r = (0 until 6).map { seed ->
            play(seed, { s ->
                val d = s.players[0].deck
                repeat(2) { d += monster("大きな竜", 0, level = 4, id = "a-big") }
                repeat(4) { i -> d += spell("山札の魔法$i", 0, id = "s-$i") }
            }, DrawAction(PlayerRef.SELF, 1),
                ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, selection = SelectionMode.RANDOM)),
                DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED)))
        }
        assertEquals(listOf(true to false), r.distinct())
    }

    @Test
    fun `past the cap a stand-in's level is read at the deck's lowest too`() {
        val r = (0 until 12).map { seed ->
            play(seed, { s ->
                val d = s.players[0].deck
                d += monster("重い竜", 0, level = 8, id = "n-big")
                repeat(12) { i -> d += spell("山札の魔法$i", 0, id = "n-spell$i") }
            }, ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, selection = SelectionMode.RANDOM)),
                DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = -1, base = 20)))
        }
        assertEquals(0, r.count { it.first && it.second })
        assertEquals(listOf(false), r.map { it.first }.distinct())
    }

    @Test
    fun `a mill cost followed by a deck search checks every card the mill can take`() = runBlocking {
        // コスト「デッキの上から1枚墓地へ」、効果「デッキの『竜』を手札に加える」。竜が1枚だけなら、送られることがあるので
        // 一覧に出さない。2枚あれば、どれが送られても1枚残るので出す。
        fun listed(dragons: Int): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            repeat(dragons) { a.deck += monster("竜", 0, id = "dragon") }
            repeat(3) { i -> a.deck += spell("山札の魔法$i", 0, id = "s-$i") }
            val card = testSpell("掘り当てる",
                ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜")), count = 1)),
                costs = listOf(MillCost(1))
            ).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertEquals(false, listed(1))
        assertEquals(true, listed(2))
    }

    @Test
    fun `a search after a draw from a deck of many different cards is checked card by card`() = runBlocking {
        // デッキは20種類（12通りより多い）。1枚引いたあと「デッキの竜を手札に加える」：竜が2枚なら、どれを引いても1枚残る
        // ので一覧に出る。1枚なら、引くことがあるので出さない。写しの残りの分まで、抜けるカードを1つずつ確かめる。
        fun listed(dragons: Int): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            repeat(dragons) { a.deck += monster("竜", 0, id = "dragon") }
            repeat(19) { i -> a.deck += spell("山札の魔法$i", 0, id = "s-$i") }
            val card = testSpell("引いて掘る",
                DrawAction(PlayerRef.SELF, 1),
                ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜")), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertEquals(true, listed(2))
        assertEquals(false, listed(1))
    }

    @Test
    fun `the answer does not depend on the order of the deck or on card ids`() {
        // 同じ中身のデッキを、id と並びを変えて何度も作る。答えはいつも同じ。
        val answers = (0 until 10).map { seed ->
            val rng = kotlin.random.Random(seed)
            play(seed, { s ->
                val d = s.players[0].deck
                listOf(1, 1, 4, 4, 7).forEach { lv -> d += monster("兵$lv", 0, level = lv, id = "x${rng.nextInt()}") }
                repeat(2) { d += spell("山札の魔法", 0, id = "y${rng.nextInt()}") }
                d.shuffle(rng)
            }, MillAction(PlayerRef.SELF, 1),
                DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.DECK, LevelFilter(Cmp.GE, 4)), multiplier = 1))).first
        }
        assertEquals(1, answers.distinct().size)
        assertTrue(answers.first())
    }
}
