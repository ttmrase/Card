package com.cardforge.data

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * デッキの「同名カードは3枚まで」を名前で数える（b9-validation 項目6）。エンジンの「同名カード」（【制限】の数え方）と同じく、
 * カード名がまったく同じなら別に作ったカードでも同じカード。以前は ID で数えたので、同じ名前のカードを2種類作ると6枚入った。
 * デュエルの設定（使えるデッキ）・1枚足せるか・デッキ編集で開いたときの直し方が、同じ数え方をする。
 */
class DeckNameLimitTest {

    private val seed: Library = DefaultData.seed()
    private val scroll: CardDef = seed.cards.first { it.name == "知識の巻物" }
    /** 同じ名前で別に作ったカード（ID が違う）。 */
    private val twin = scroll.copy(id = "twin-scroll")
    private val library = seed.copy(cards = seed.cards + twin)
    private val others = seed.cards.filter { it.id != scroll.id }.map { it.id }

    /** ほかのカードを1枚ずつ（19種類）と、知識の巻物2枚＋同じ名前の別のカード2枚。 */
    private val twinDeck = Deck(id = "d-twin", name = "双子", cardIds = others + listOf(scroll.id, twin.id, scroll.id, twin.id))

    private fun duelCopiesByName(lib: Library, deck: Deck): Map<String, Int> {
        val state = GameSetup.build(lib, deck, "1P", deck, "2P", random = Random(1))
        return (state.players[0].deck + state.players[0].hand).groupingBy { it.card.name }.eachCount()
    }

    @Test
    fun `two cards with one name count together and make the deck unusable`() {
        val problems = library.deckProblems(twinDeck)
        val copies = problems.single { it.kind == DeckProblemKind.TOO_MANY_COPIES }
        assertEquals(setOf(scroll.id, twin.id), copies.cardIds.toSet())
        assertEquals(
            "「知識の巻物」という名前のカードが、2種類合わせて4枚入っています。同名カードは3枚までです（1枚減らしてください）。",
            copies.message
        )
        assertEquals("「知識の巻物」が4枚", copies.short)
        val lib = library.copy(decks = listOf(seed.decks.first(), twinDeck))
        assertFalse(lib.canDuelWith(twinDeck))
        assertFalse(twinDeck in lib.duelReadyDecks())
        assertEquals("デュエルに使えません（「知識の巻物」が4枚）", lib.deckSummary(twinDeck).status)
        // 前回の設定がこのデッキでも、デュエルの設定はほかのデッキを選ぶ。
        assertEquals(seed.decks.first(), lib.resolveSetup(LastSetup(deckAId = twinDeck.id, deckBId = twinDeck.id)).deckA)
        // ID で数えると問題が無かった（2枚ずつ）。
        assertTrue(twinDeck.cardIds.groupingBy { it }.eachCount().values.all { it <= DeckRules.MAX_COPIES })
        assertEquals(4, duelCopiesByName(lib, twinDeck).getValue("知識の巻物"))
    }

    @Test
    fun `the deck editor's repair keeps the first three copies by name and the deck becomes usable`() {
        val repaired = library.withinCopyLimit(twinDeck)
        assertEquals(others + listOf(scroll.id, twin.id, scroll.id), repaired.cardIds)
        assertEquals(twinDeck.id, repaired.id)
        assertEquals(twinDeck.name, repaired.name)
        assertTrue(library.deckProblems(repaired).isEmpty())
        val lib = library.copy(decks = listOf(repaired))
        assertEquals(listOf(repaired), lib.duelReadyDecks())
        assertTrue(duelCopiesByName(lib, repaired).values.all { it <= DeckRules.MAX_COPIES })
        // 直すものが無ければそのもの。もう無いカード・トークンは数えない（それは playablePart が外す）。
        assertSame(seed.decks.first(), seed.withinCopyLimit(seed.decks.first()))
        val withGone = twinDeck.copy(cardIds = twinDeck.cardIds + "gone" + "gone" + "gone" + "gone")
        assertEquals(repaired.cardIds + List(4) { "gone" }, library.withinCopyLimit(withGone).cardIds)
        // 1種類で4枚以上（取り込んだデッキなど）も同じく3枚まで。
        val five = Deck("d5", "5枚", others + List(5) { scroll.id })
        assertEquals(others + List(3) { scroll.id }, library.withinCopyLimit(five).cardIds)
    }

    @Test
    fun `one more copy is refused once three cards of that name are in`() {
        val two = Deck("d", "d", others.take(10) + listOf(scroll.id, twin.id))
        assertNull(library.whyCannotAdd(two, scroll.id))
        assertNull(library.whyCannotAdd(two, twin.id))
        val three = two.withOneMore(twin.id)
        assertEquals(3, library.copiesNamed(three, "知識の巻物"))
        assertEquals(
            "同名カードは3枚までです（「知識の巻物」という名前の別のカードと合わせて3枚入っています）。",
            library.whyCannotAdd(three, scroll.id)
        )
        assertEquals(
            "同名カードは3枚までです（「知識の巻物」という名前の別のカードと合わせて3枚入っています）。",
            library.whyCannotAdd(three, twin.id)
        )
        // 同じカードが3枚なら、これまでどおりの文。同じ名前の別のカードは、同名カードの文。
        val threeSame = Deck("d", "d", List(3) { scroll.id })
        assertEquals("同じカードは3枚までです。", library.whyCannotAdd(threeSame, scroll.id))
        assertEquals(
            "同名カードは3枚までです（「知識の巻物」という名前の別のカードと合わせて3枚入っています）。",
            library.whyCannotAdd(threeSame, twin.id)
        )
    }

    @Test
    fun `names are compared exactly, as the engine does`() {
        // 前後の空白が違う名前は、エンジンの「同名カード」でも別のカード。カードの確かめ（validateCard）も同じ比べ方をする
        // （レビュー b4 F8: 以前は「同じ名前のカードが他に1枚あります。…同じカードとして数えられます」と注意していた）。
        val spaced = scroll.copy(id = "spaced", name = "知識の巻物 ")
        val lib = seed.copy(cards = seed.cards + spaced)
        val deck = Deck("d", "d", others + listOf(scroll.id, scroll.id, scroll.id, spaced.id))
        assertTrue(lib.deckProblems(deck).none { it.kind == DeckProblemKind.TOO_MANY_COPIES })
        assertNull(lib.whyCannotAdd(Deck("d", "d", List(3) { scroll.id }), spaced.id))
        assertTrue(validateCard(spaced, lib.master, lib).none { it.message.contains("同じ名前") })
        assertTrue(validateCard(scroll, lib.master, lib).none { it.message.contains("同じ名前") })
    }

    @Test
    fun `the editor's duplicate-name warning agrees with the deck count, for the name the editor saves`() {
        // 名前そのものが同じなら、注意が出て、デッキも2つを合わせて数える。
        val sameName = validateCard(twin, library.master, library).filter { it.target == IssueTarget.Field(CardField.NAME) }
        assertEquals(listOf("同じ名前のカードが他に1枚あります。「同名カード」の回数制限などで、同じカードとして数えられます。別のカードにするなら名前を変えてください。"),
            sameName.map { it.message })
        assertTrue(library.deckProblems(twinDeck).any { it.kind == DeckProblemKind.TOO_MANY_COPIES })

        // 編集画面で「知識の巻物 」と打って保存すると、前後の空白を除いた「知識の巻物」になる。保存前の確かめはその名前で注意し、
        // 保存したカードはデッキでも同じ名前として数えられる。
        val typed = scroll.copy(id = "typed", name = "知識の巻物 ")
        val check = checkBeforeSave(typed, seed)
        assertTrue(check.warnings.any { it.target == IssueTarget.Field(CardField.NAME) && it.message.contains("同じ名前のカードが他に1枚") })
        val saved = typed.asSaved()
        assertEquals("知識の巻物", saved.name)
        val afterSave = seed.copy(cards = seed.cards + saved)
        val deck = Deck("d", "d", others + listOf(scroll.id, scroll.id, saved.id, saved.id))
        assertTrue(afterSave.deckProblems(deck).any { it.kind == DeckProblemKind.TOO_MANY_COPIES })
        // 変える所の無いカードは、そのまま（同じオブジェクト）。
        assertSame(scroll, scroll.asSaved())
    }

    @Test
    fun `the engine's same-name limit treats the two cards as one card, which is why the deck counts them together`() = runBlocking {
        val once = EffectText(clauses = listOf(EffectClause(limits = listOf(UsageLimit(LimitScope.SAME_NAME, 1)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        val a = CardInstance(newId(), CardDef(id = "m1", name = "双子の兵", kind = CardKind.MONSTER, effect = once))
        val b = CardInstance(newId(), CardDef(id = "m2", name = "双子の兵", kind = CardKind.MONSTER, effect = once))
        val (state, engine) = com.cardforge.scriptedGame(com.cardforge.Scripted())
        val p = state.players[0]
        p.deck += List(3) { CardInstance(newId(), CardDef(id = newId(), name = "山札$it", kind = CardKind.MONSTER)) }
        p.monsterZones[0] = a
        p.monsterZones[1] = b
        assertTrue(engine.activateCard(a, p))
        assertFalse("the other card of the same name shares the limit", engine.isActivatable(b, p))
    }
}
