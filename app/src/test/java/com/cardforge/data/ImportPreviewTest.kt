package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 取り込みの下見の画面のための計算（ImportPreview.kt）。画面が出す「これから起きること」が、本当に取り込んだ結果と
 * 同じであること、取り込まないカードの入ったデッキの知らせが、取り込んだデッキの枚数と合うこと。
 */
class ImportPreviewTest {

    private val dark = NamedEntry("attr-dark", "闇")
    private val light = NamedEntry("attr-light", "光")
    private val dragon = NamedEntry("race-dragon", "ドラゴン族")

    private fun monster(id: String, name: String, atk: Int = 1500, attribute: NamedEntry = dark) = CardDef(
        id = id, name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000,
        attributeId = attribute.id, raceId = dragon.id
    )

    /** 手元: A・B・C とデッキ「手元」。ファイル: A（同じ）・B（攻撃力が違う）・D・E（新しい）と、デッキ2つ、新しい属性「光」。 */
    private val library = Library(
        master = MasterData(attributes = listOf(dark), races = listOf(dragon)),
        cards = listOf(monster("a", "A"), monster("b", "B"), monster("c", "C")),
        decks = listOf(Deck("deck-old", "手元", listOf("a", "b", "b")))
    )
    private val file = ImportFile.of(
        CardExchange(
            master = MasterData(attributes = listOf(dark, light), races = listOf(dragon)),
            cards = listOf(monster("a", "A"), monster("b", "B", atk = 1800), monster("d", "D", attribute = light), monster("e", "E")),
            decks = listOf(
                Deck("deck-new", "新しいデッキ", listOf("a", "b", "d", "d", "e")),
                Deck("deck-old", "手元", listOf("a", "b", "d"))
            )
        )
    )
    private val plan = planImport(library, file)

    private val allChoices: List<ImportChoices> = buildList {
        for (b in ConflictChoice.entries) for (deck in ConflictChoice.entries) {
            for (newCards in listOf(setOf("d", "e"), setOf("d"), setOf("e"), emptySet())) {
                for (newDeck in listOf(true, false)) {
                    add(
                        ImportChoices(
                            selectedCards = setOf("a", "b") + newCards,
                            selectedDecks = setOf("deck-old") + if (newDeck) setOf("deck-new") else emptySet(),
                            cards = mapOf("b" to b),
                            decks = mapOf("deck-old" to deck)
                        )
                    )
                }
            }
        }
    }

    @Test
    fun `the plan is what the test expects`() {
        assertEquals(listOf(ImportStatus.SAME, ImportStatus.CONFLICT, ImportStatus.NEW, ImportStatus.NEW), plan.cards.map { it.status })
        assertEquals(listOf(ImportStatus.NEW, ImportStatus.CONFLICT), plan.decks.map { it.status })
    }

    @Test
    fun `the outcome is the summary of the real import for every choice`() {
        assertEquals(72, allChoices.size)
        for (choices in allChoices) {
            val real = mergeImport(library, plan, choices)
            val outcome = plan.outcome(choices)
            assertEquals(choices.toString(), real.summary, outcome.summary)
            assertEquals(choices.toString(), real.library !== library, outcome.changesSomething)
        }
    }

    @Test
    fun `a deck note counts exactly the cards the imported deck does not get`() {
        for (choices in allChoices) {
            val outcome = plan.outcome(choices)
            val after = mergeImport(library, plan, choices).library
            for (item in plan.decks) {
                val incoming = item.incoming
                val taken = choices.deckSelected(incoming.id) &&
                    (item.status == ImportStatus.NEW || choices.forDeck(incoming.id) != ConflictChoice.SKIP)
                val note = outcome.deckNotes.firstOrNull { it.startsWith("デッキ「${incoming.name}」") }
                if (!taken) {
                    assertEquals("$choices ${incoming.name}", null, note)
                    continue
                }
                // 取り込んだデッキ（上書きなら同じ ID、両方残すなら最後に足されたもの）。
                val imported = when {
                    item.status == ImportStatus.CONFLICT && choices.forDeck(incoming.id) == ConflictChoice.KEEP_BOTH -> after.decks.last()
                    else -> after.decks.first { it.id == incoming.id }
                }
                val lost = incoming.cardIds.size - imported.cardIds.size
                if (lost == 0) assertEquals("$choices ${incoming.name}", null, note)
                else assertEquals("$choices", "デッキ「${incoming.name}」の${lost}枚は、取り込まないカードなので入りません。", note)
            }
        }
    }

    @Test
    fun `skipping or keeping both of an overwritten card leaves no hole in a deck`() {
        for (choice in ConflictChoice.entries) {
            val outcome = plan.outcome(ImportChoices(cards = mapOf("b" to choice)))
            assertTrue(choice.name, outcome.deckNotes.isEmpty())
        }
    }

    @Test
    fun `the line says what will happen in words`() {
        assertEquals(
            "新しいカード2枚・上書きするカード1枚・新しいデッキ1個・上書きするデッキ1個・新しい属性・種族など1個を取り込みます。",
            plan.outcome(ImportChoices()).line
        )
        assertEquals(
            "新しいカード1枚・別の名前で足すカード1枚・新しいデッキ2個・新しい属性・種族など1個を取り込みます。",
            plan.outcome(
                ImportChoices(
                    selectedCards = setOf("a", "b", "d"),
                    cards = mapOf("b" to ConflictChoice.KEEP_BOTH),
                    decks = mapOf("deck-old" to ConflictChoice.KEEP_BOTH)
                )
            ).line
        )
    }

    @Test
    fun `a file that is already here changes nothing and says so`() {
        val same = planImport(library, ImportFile.of(CardExchange(master = library.master, cards = library.cards, decks = library.decks)))
        val outcome = same.outcome(ImportChoices())
        assertFalse(outcome.changesSomething)
        assertEquals("この内容では、何も変わりません。", outcome.line)
        assertTrue(outcome.deckNotes.isEmpty())
    }

    @Test
    fun `a new master entry alone still counts as a change`() {
        // ファイルの属性などは、使うカードを取り込まなくても足される（ImportPlan.changesNothing と同じ決まり）。
        val outcome = plan.outcome(ImportChoices(selectedCards = emptySet(), selectedDecks = emptySet()))
        assertTrue(outcome.changesSomething)
        assertEquals("新しい属性・種族など1個を取り込みます。", outcome.line)
    }

    @Test
    fun `masterAfter is the master data the import leaves`() {
        assertEquals(mergeImport(library, plan).library.master, plan.masterAfter)
        assertEquals(listOf("闇", "光"), plan.masterAfter.attributes.map { it.name })
        // ファイルのカードの属性は、取り込んだ後の一覧で引ける。
        val d = plan.cards.first { it.incoming.name == "D" }.incoming
        assertEquals("光", plan.masterAfter.attributes.first { it.id == d.attributeId }.name)
    }

    @Test
    fun `the outcome writes nothing`() {
        val before = library.copy()
        plan.outcome(ImportChoices())
        assertEquals(before, library)
        assertTrue(plan.base === library)
    }
}
