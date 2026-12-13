package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-0（ブロッカー）：発動できる一覧（光るカード・CPU が選ぶ発動・断る理由）は、発動する人が知ってよい
 * ことだけで決まる。見積もりの「もしも」の盤面が、デッキの上のカード・相手の手札から捨てさせたカードを本物のまま動かし、
 * 後の手順のフィルタでその中身を読んでいたので、光るかどうかで相手のデッキの上や手札、自分の次のドローが分かった。
 *
 * どのテストも、見えないカードだけを替えた同じ盤面を2つ作り、一覧と理由の文が同じことを確かめる。
 */
class EstimateHiddenCardsTest {
    private fun monster(name: String, owner: Int = 0, atk: Int = 1200) =
        testCard(name, CardKind.MONSTER, atk = atk).also { it.ownerIndex = owner }

    private fun spell(name: String, owner: Int = 0) =
        testSpell(name, DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = owner }

    /** [card] が A の一覧に出るか、と、A が見る一覧と理由の文（盤面ごとに比べる）。 */
    private fun look(engine: GameEngine, a: PlayerState, card: CardInstance): List<Any?> = listOf(
        engine.isActivatable(card, a),
        engine.activatableCards(a).map { it.card.name },
        engine.actionableCards(a).map { it.card.name }.sorted(),
        engine.activationRefusal(card, a)?.text
    )

    /** （相手／自分の）デッキの上から1枚を墓地へ送り、その墓地の魔法カード1枚を除外する。デッキの上だけを替える。 */
    private fun millThenBanishSpell(topIsSpell: Boolean, opponentDeck: Boolean): List<Any?> = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val deckOwner = if (opponentDeck) b else a
        deckOwner.deck += if (topIsSpell) spell("山札の魔法", deckOwner.index) else monster("山札の兵", deckOwner.index)
        deckOwner.deck += (0 until 4).map { monster("山札$it", deckOwner.index) }
        if (opponentDeck) a.deck += (0 until 4).map { monster("自分の山札$it") }
        val who = if (opponentDeck) PlayerRef.OPPONENT else PlayerRef.SELF
        val card = testSpell("覗く儀", MillAction(who, 1),
            BanishAction(CardScope(who = who, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.SPELL)), count = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        look(engine, a, card)
    }

    @Test
    fun `the list does not tell whether the opponent's top card is a spell`() {
        val withSpell = millThenBanishSpell(topIsSpell = true, opponentDeck = true)
        val withMonster = millThenBanishSpell(topIsSpell = false, opponentDeck = true)
        assertEquals(withSpell, withMonster)
        // バッチ6（決まり K）で変えた決まり：相手のデッキから送ったカードは、相手の見えないカード。相手の見えないカードを
        // 見る効果は、それだけで使えなくはならない（何のカードでもありうる）。処理するときに本物が魔法でなければ、
        // 除外する手順は何もしない。それまでは身代わり（何にも当てはまらない）にしていたので、一覧に出なかった。
        assertEquals(true, withSpell[0])
    }

    @Test
    fun `the list does not tell whether my own top card is a spell`() {
        val withSpell = millThenBanishSpell(topIsSpell = true, opponentDeck = false)
        assertEquals(withSpell, millThenBanishSpell(topIsSpell = false, opponentDeck = false))
        // 自分のデッキの上から送ったカードは、どれか分からないカード：後の手順のフィルタには当てはまらない（14.2 の 1）。
        assertEquals(false, withSpell[0])
    }

    /** よくある形「1枚ドローし、手札のモンスター1体を特殊召喚する」。光るかどうかで、次のドローがモンスターか分かっていた。 */
    @Test
    fun `the list does not tell whether my next draw is a monster`() {
        fun lookWith(topIsMonster: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += if (topIsMonster) monster("次の兵") else spell("次の魔法")
            a.deck += (0 until 4).map { monster("山札$it") }
            val card = testSpell("引いて呼ぶ", DrawAction(PlayerRef.SELF, 1),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        assertEquals(lookWith(true), lookWith(false))
    }

    /** 手札にモンスターがいれば、引くカードが何でも特殊召喚できる：見えないカードに頼らない発動は、これまでどおり光る。 */
    @Test
    fun `reference - a draw does not hide the cards already in hand`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += (0 until 3).map { spell("山札$it") }
        a.hand += monster("手札の兵")
        val card = testSpell("引いて呼ぶ", DrawAction(PlayerRef.SELF, 1),
            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertTrue(state.log.joinToString(), a.monsters.any { it.card.name == "手札の兵" })
    }

    /** 相手に捨てさせたカード（相手の見えない手札から）を、後の手順のフィルタで読んでいた。 */
    @Test
    fun `the list does not tell what is in the opponent's hand`() {
        fun lookWith(lastIsSpell: Boolean, random: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.hand += monster("相手の手札0", 1)
            b.hand += if (lastIsSpell) spell("相手の魔法", 1) else monster("相手の手札1", 1)
            val card = testSpell("捨てさせる儀", DiscardAction(PlayerRef.OPPONENT, 1, random = random),
                BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.SPELL)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        assertEquals("random", lookWith(lastIsSpell = true, random = true), lookWith(lastIsSpell = false, random = true))
        assertEquals("chosen by B", lookWith(lastIsSpell = true, random = false), lookWith(lastIsSpell = false, random = false))
    }

    /** 相手の手札から選んで墓地へ送る（中身は見えないまま選ぶ）。送ったカードの中身で、一覧も理由の文も変わらない。 */
    @Test
    fun `a card taken from the opponent's hidden hand is not read by a later step`() {
        fun lookWith(holdsMonster: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.hand += if (holdsMonster) monster("相手の兵", 1) else spell("相手の魔法", 1)
            val card = testSpell("抜き取る儀",
                ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1)),
                BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        assertEquals(lookWith(true), lookWith(false))
    }

    /**
     * デッキから選ぶモンスターを、見積もりはデッキの並び（上から）で選んでいた。同じカードで並びだけを替えても、一覧は
     * 変わらない（並びは誰にも見えない）。
     */
    @Test
    fun `the deck order does not decide which deck monster the estimate summons`() {
        val weak = monster("弱い兵", atk = 1000)
        val strong = monster("強い兵", atk = 2500)
        val fillers = (0 until 2).map { spell("山札の魔法$it") }

        fun lookWith(strongFirst: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += if (strongFirst) listOf(strong, weak) else listOf(weak, strong)
            a.deck += fillers
            // デッキからモンスター1体を特殊召喚する。その後、攻撃力2000以上の自分のモンスターがいれば4枚ドロー、いなければ100回復。
            val card = testCard("呼んで賭ける", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))),
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(Cmp.GE, 2000))))), actions = listOf(DrawAction(PlayerRef.SELF, 4))),
                    EffectBranch(conditions = emptyList(), actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
                )
            )))).also { it.ownerIndex = 0; a.hand += it }
            val seen = look(engine, a, card)
            a.deck.clear()
            seen
        }
        assertEquals(lookWith(strongFirst = true), lookWith(strongFirst = false))
    }

    /**
     * 「デッキの上から2枚を墓地へ送り、出すモンスターのレベル×100のライフを払う」：発動できるかは並びで決めない。
     * バッチ6（K-2）から、出すモンスターは取らずに飛ばすので、払える候補が1体いれば発動できる。
     */
    @Test
    fun `a mill cost with a level-priced summon is judged without the deck order`() {
        val monsters = (0 until 3).map { testCard("山札の兵$it", CardKind.MONSTER, level = 3) }
        val spells = (0 until 2).map { testCard("山札の魔法$it", CardKind.SPELL) }

        fun listed(monstersOnTop: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += if (monstersOnTop) monsters + spells else spells + monsters
            val card = testCard("深淵の呼び声", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                costs = listOf(MillCost(2), PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)))))
            )))).also { a.hand += it }
            val result = engine.isActivatable(card, a)
            a.deck.clear()
            result
        }
        assertEquals(listed(true), listed(false))
        assertTrue(listed(true))
    }

    /**
     * 2体とも上から取る2枚に入っているかもしれない。バッチ6（K-2）で変えた決まり：出すモンスターは取らずに飛ばし、次の
     * カードを取るので、並びに関係なく発動できる（それまでは、並びに関係なく発動できなかった）。
     */
    @Test
    fun `a mill cost that may take every deck monster is listed whatever the order`() {
        val monsters = (0 until 2).map { testCard("山札の兵$it", CardKind.MONSTER, level = 3) }
        val spells = (0 until 3).map { testCard("山札の魔法$it", CardKind.SPELL) }

        fun listed(monstersOnTop: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += if (monstersOnTop) monsters + spells else spells + monsters
            val card = testCard("深淵の呼び声", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                costs = listOf(MillCost(2), PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)))))
            )))).also { a.hand += it }
            val result = engine.isActivatable(card, a)
            a.deck.clear()
            result
        }
        assertTrue(listed(true))
        assertTrue(listed(false))
    }
}
