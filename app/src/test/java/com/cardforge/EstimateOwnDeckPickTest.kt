package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 第7回の F7-2：自分のデッキからランダムに取るカードを、見積もりは決まった1枚で見ていた（デッキの全部を
 * 「分からないカード」1つにまとめていた）。後の手順がそのカードのレベルを数えると、レベルの高いカードが出たときに
 * デッキが尽きる場合を見ずに一覧に出た。自分のデッキは何が入っているかを知っている（並びだけ知らない）ので、
 * 違うカードごとに1つの取り方として確かめる（ランダムな取り方の上限・写しの上限の中で）。上限を超えれば、
 * いちばん悪そうな取り方で、取ったカードを身代わり（何にも当てはまらない・レベルはデッキでいちばん高い）にして見る。
 */
class EstimateOwnDeckPickTest {
    private val low = CardDef(id = "low", name = "低い兵", kind = CardKind.MONSTER, level = 1)
    private val mid = CardDef(id = "mid", name = "中の兵", kind = CardKind.MONSTER, level = 1)
    private val high = CardDef(id = "high", name = "高い兵", kind = CardKind.MONSTER, level = 8)
    private val magic = CardDef(id = "magic", name = "山札の魔法", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(
        EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
    )))

    private fun randomFromDeck() = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, selection = SelectionMode.RANDOM)

    private val drawLevel = DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED))

    /** A のデッキ [deck]（並びのまま）で、[card] を作って、一覧に出るかと、出たら発動して A が自分の効果で負けたか。 */
    private fun run(seed: Int, deck: List<CardDef>, makeCard: () -> CardInstance): Pair<Boolean, Boolean> = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = 2
        state.phase = Phase.MAIN1
        val engine = GameEngine(state, Scripted(), kotlin.random.Random(seed))
        val a = state.players[0]
        deck.forEachIndexed { i, def -> a.deck += CardInstance("$i-${def.id}", def).also { it.ownerIndex = 0 } }
        val card = makeCard().also { it.ownerIndex = 0; a.hand += it }
        val listed = engine.isActivatable(card, a)
        if (listed) engine.activateCard(card, a)
        listed to (state.outcome?.reason == DuelEndReason.DECK_OUT)
    }

    private fun neverDecksOut(makeCard: () -> CardInstance) {
        val results = (0 until 24).map { run(it, listOf(low, mid, high), makeCard) }
        val deckOuts = results.count { it.first && it.second }
        assertEquals("listed in ${results.count { it.first }} of 24 runs; decked out by its own effect in $deckOuts", 0, deckOuts)
    }

    @Test
    fun `a random reveal from the own deck is judged by every card it can show`() =
        neverDecksOut { testSpell("見せて引く", RevealAction(randomFromDeck()), drawLevel) }

    @Test
    fun `a random send from the own deck to the graveyard is judged by every card it can send`() =
        neverDecksOut { testSpell("送って引く", ToGraveAction(randomFromDeck()), drawLevel) }

    @Test
    fun `a random add from the own deck to the hand is judged by every card it can add`() =
        neverDecksOut { testSpell("拾って引く", ToHandAction(randomFromDeck()), drawLevel) }

    /** 見せるコスト（ランダムに自分のデッキから）で見せたカードのレベルも、同じく1枚ずつ。 */
    @Test
    fun `a random reveal cost from the own deck is judged by every card it can show`() = neverDecksOut {
        testSpell("見せて引く儀", drawLevel, costs = listOf(RevealCost(randomFromDeck())))
    }

    /**
     * 1枚ずつ確かめるので、どれが出ても通る発動は出る：デッキが全部モンスターなら「デッキからランダムに1枚を手札に加え、
     * 手札のモンスター1体を特殊召喚する」は、手札にモンスターがいなくても出る（それまでは、取ったカードを何にも
     * 当てはまらない身代わりにしていたので、出なかった）。魔法が1枚でも入っていれば、それが出たら出せないので出ない。
     */
    @Test
    fun `a random pick that works however it falls is listed`() {
        fun listed(deck: List<CardDef>) = run(0, deck) {
            testSpell("拾って呼ぶ", ToHandAction(randomFromDeck()),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        }.first
        assertTrue(listed(listOf(low, mid, high)))
        assertFalse(listed(listOf(low, magic, high)))
    }

    /** デッキの並びは誰にも見えない：同じカードを並べ替えても、答えは同じ。 */
    @Test
    fun `the deck order does not change the answer`() {
        val orders = listOf(listOf(low, mid, high), listOf(high, low, mid), listOf(mid, high, low))
        for (makeCard in listOf<() -> CardInstance>(
            { testSpell("見せて引く", RevealAction(randomFromDeck()), drawLevel) },
            { testSpell("拾って引く", ToHandAction(randomFromDeck()), drawLevel) }
        )) {
            val answers = orders.map { run(0, it, makeCard).first }
            assertEquals(answers.toString(), 1, answers.distinct().size)
        }
    }

    /**
     * 違うカードが多すぎれば（[MAX_RANDOM_OUTCOMES] の12通りを超える）、いちばん悪そうな取り方：取ったカードは身代わりで、
     * レベルはデッキでいちばん高いもの、フィルタには当てはまらない。
     */
    @Test
    fun `past the cap the pick is pessimistic`() {
        val many = (1..13).map { CardDef(id = "m$it", name = "兵$it", kind = CardKind.MONSTER, level = 1) }
        fun listed(deck: List<CardDef>, makeCard: () -> CardInstance) = run(0, deck, makeCard).first
        val summon = {
            testSpell("拾って呼ぶ", ToHandAction(randomFromDeck()),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        }
        // 12種類なら1枚ずつ確かめて出る。13種類では確かめきれず、身代わりは手札のモンスターに当てはまらない。
        assertTrue(listed(many.take(12), summon))
        assertFalse(listed(many, summon))
        // レベルの2倍を引くなら、デッキでいちばん高いレベル（ここでは全部1）で2枚：残り12枚で足りる。
        val drawTwice = DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = 2))
        assertTrue(listed(many) { testSpell("拾って引く", ToHandAction(randomFromDeck()), drawTwice) })
        // 1枚だけレベル12（12×2＝24枚）：それが出るかもしれないので、引けないものとして見る。
        val withHigh = many.dropLast(1) + CardDef(id = "top", name = "大きな兵", kind = CardKind.MONSTER, level = 12)
        assertFalse(listed(withHigh) { testSpell("拾って引く", ToHandAction(randomFromDeck()), drawTwice) })
    }
}
