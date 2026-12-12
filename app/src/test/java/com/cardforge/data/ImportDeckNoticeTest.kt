package com.cardforge.data

import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同名カードの数え方（b9-validation 項目6）で使えなくなるデッキを、黙って取り込まない・黙って隠さない（レビュー b4 F9）。
 *
 * - 取り込み: 取り込んだデッキが同名カードの数でデュエルに使えないなら、結果の知らせ（[ImportSummary.notes]、
 *   [reportWithNotes] が並べる）に、そのデッキと直し方を言う。選んだ扱い（上書き・両方残す）で取り込んだ後の名前で数える。
 * - デュエルの設定: 使えるデッキが無いとき、デッキがあるならデッキごとに理由を言う（以前は「20枚以上のデッキを作成して
 *   ください」だけだった）。
 */
class ImportDeckNoticeTest {

    private val seed: Library = DefaultData.seed()
    private val scroll: CardDef = seed.cards.first { it.name == "知識の巻物" }
    private val twin = scroll.copy(id = "twin-scroll")
    private val others = seed.cards.filter { it.id != scroll.id && !it.isToken }.map { it.id }
    private val twinDeck = Deck(id = "d-twin", name = "双子", cardIds = others + listOf(scroll.id, twin.id, scroll.id, twin.id))

    private fun file(cards: List<CardDef>, decks: List<Deck>) = ImportFile.of(CardExchange(master = seed.master, cards = cards, decks = decks))

    @Test
    fun `an imported deck over the name limit is reported with how to fix it, and the fix works`() {
        val target = Library(master = seed.master)
        val plan = planImport(target, file(seed.cards + twin, listOf(twinDeck)))
        val merged = mergeImport(target, plan)
        val note = "デッキ「双子」は、同名カードが3枚を超えているので（「知識の巻物」が4枚）、このままではデュエルに使えません。" +
            "デッキ編集で開いて保存すると、4枚目からが外れます。"
        assertEquals(listOf(note), merged.summary.notes)
        val report = merged.summary.reportWithNotes(saved = true, notes = plan.notes)
        assertEquals("取り込みました：新しいカード21枚・新しいデッキ1個。\n$note", report)

        // 知らせのとおり: そのままでは使えず、デッキ編集で開いて（withinCopyLimit）保存すると使える。
        val imported = merged.library.decks.single { it.id == twinDeck.id }
        assertFalse(merged.library.canDuelWith(imported))
        val repaired = merged.library.withinCopyLimit(merged.library.playablePart(imported))
        val saved = merged.library.copy(decks = listOf(repaired))
        assertTrue(saved.canDuelWith(repaired))
        assertEquals(listOf(repaired), saved.duelReadyDecks())
    }

    @Test
    fun `the notice follows the chosen handling - kept both under another name, nothing to say`() {
        // 手元の「知識の巻物」と同じ ID の、中身の違うカード（上書きになる）と、同じ名前の新しいカード。デッキは2枚ずつ。
        val changed = scroll.copy(flavor = "書き直した巻物")
        val deck = Deck(id = "d-mix", name = "混ぜた", cardIds = others + listOf(scroll.id, twin.id, scroll.id, twin.id))
        val plan = planImport(seed, file(listOf(changed, twin), listOf(deck)))
        assertEquals(ImportStatus.CONFLICT, plan.cards.single { it.incoming.id == scroll.id }.status)

        // 上書き: どちらも「知識の巻物」なので4枚。
        val overwritten = mergeImport(seed, plan, ImportChoices(cards = mapOf(scroll.id to ConflictChoice.OVERWRITE)))
        assertEquals(1, overwritten.summary.notes.size)
        assertTrue(overwritten.summary.notes.single().startsWith("デッキ「混ぜた」は、同名カードが3枚を超えているので（「知識の巻物」が4枚）"))

        // 両方残す: ファイルのカードは「知識の巻物（2）」になり、デッキはそれを入れるので、同じ名前は2枚ずつ。
        val keptBoth = mergeImport(seed, plan, ImportChoices(cards = mapOf(scroll.id to ConflictChoice.KEEP_BOTH)))
        assertEquals(emptyList<String>(), keptBoth.summary.notes)
        val imported = keptBoth.library.decks.single { it.name == "混ぜた" }
        assertTrue(keptBoth.library.deckProblems(imported).none { it.kind == DeckProblemKind.TOO_MANY_COPIES })
    }

    @Test
    fun `a usable or skipped deck gets no notice`() {
        val good = Deck(id = "d-good", name = "よいデッキ", cardIds = others + listOf(scroll.id, scroll.id, twin.id))
        val merged = mergeImport(Library(master = seed.master), planImport(Library(master = seed.master), file(seed.cards + twin, listOf(good))))
        assertEquals(emptyList<String>(), merged.summary.notes)
        // 選ばなかったデッキは取り込まないので、言わない。
        val plan = planImport(Library(master = seed.master), file(seed.cards + twin, listOf(twinDeck)))
        val skipped = mergeImport(Library(master = seed.master), plan, ImportChoices(selectedDecks = emptySet()))
        assertEquals(emptyList<String>(), skipped.summary.notes)
    }

    @Test
    fun `the duel setup says why each deck cannot be used, and asks for a deck only when there is none`() {
        assertEquals("使用できるデッキがありません。\n20枚以上のデッキを作成してください。", seed.copy(decks = emptyList()).noUsableDeckHint())

        val short = Deck(id = "d-short", name = "作りかけ", cardIds = others.take(19))
        val lib = seed.copy(cards = seed.cards + twin, decks = listOf(twinDeck, short))
        assertTrue(lib.duelReadyDecks().isEmpty())
        val hint = lib.noUsableDeckHint()
        assertEquals(
            "デュエルに使えるデッキがありません。\n" +
                "・「双子」：デュエルに使えません（「知識の巻物」が4枚）\n" +
                "・「作りかけ」：あと1枚でデュエルに使えます\n" +
                "デッキ編集で開いて直し、保存してください。",
            hint
        )
        assertFalse(hint.contains("作成してください"))

        val many = seed.copy(cards = seed.cards + twin, decks = List(7) { twinDeck.copy(id = "d$it", name = "双子$it") })
        val manyHint = many.noUsableDeckHint()
        assertTrue(manyHint, manyHint.contains("・「双子4」：") && !manyHint.contains("・「双子5」：") && manyHint.contains("（ほか2個）"))
    }
}
