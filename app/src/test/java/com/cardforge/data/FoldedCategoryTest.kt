package com.cardforge.data

import com.cardforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 名前の比べ方で同じになるファイルの2つのカテゴリ（r6b-02）。
 *
 * 以前の版では「Fire」と「FIRE」を両方作れた。そのライブラリを書き出して取り込むと、2つは手元の1つに対応する。
 * 両方を持っていたカードは、同じカテゴリを2回持たずに1回だけ持つこと（下見と取り込みで同じ）。
 * 2回入っているカード（この修正の前に取り込んだもの）でも、編集画面のチップ1回・項目の削除1回で全部外れること。
 */
class FoldedCategoryTest {

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun fileWith(master: MasterData, vararg cards: CardDef): ImportFile =
        readImportFile(json.encodeToString(CardExchange.serializer(), CardExchange(master = master, cards = cards.toList()))).getOrThrow()

    private val fileMaster = MasterData(categories = listOf(NamedEntry("F1", "Fire"), NamedEntry("F2", "FIRE")))
    private val both = CardDef(id = "x", name = "X", kind = CardKind.MONSTER, categoryIds = listOf("F1", "F2"))

    @Test
    fun `a card with both folded categories gets the category once, into an empty library`() {
        val file = fileWith(fileMaster, both, both.copy(id = "y", name = "Y", categoryIds = listOf("F2", "F1", "F2")))
        val plan = planImport(Library(), file)
        assertEquals(listOf("F1"), plan.cards[0].incoming.categoryIds)
        assertEquals(listOf("F1"), plan.cards[1].incoming.categoryIds)
        val merged = mergeImport(Library(), plan).library
        assertEquals(listOf(NamedEntry("F1", "Fire")), merged.master.categories)
        assertEquals(listOf("F1"), merged.card("x")!!.categoryIds)
        assertEquals(listOf("F1"), merged.card("y")!!.categoryIds)
        // 下見のカードと取り込んだカードが同じ。
        assertEquals(plan.cards.map { it.incoming }, merged.cards)
    }

    @Test
    fun `a card with both folded categories gets the local category once`() {
        val local = Library(master = MasterData(categories = listOf(NamedEntry("L", "fire"))))
        val keepsOthers = both.copy(categoryIds = listOf("F1", "K", "F2"))
        val file = fileWith(fileMaster.copy(categories = fileMaster.categories + NamedEntry("K", "Ice")), keepsOthers)
        val merged = mergeImport(local, planImport(local, file)).library
        // 順は最初に出てきた位置のまま。ほかのカテゴリは残る。
        assertEquals(listOf("L", "K"), merged.card("x")!!.categoryIds)
    }

    @Test
    fun `importing the same file again changes nothing`() {
        val file = fileWith(fileMaster, both)
        val once = mergeImport(Library(), planImport(Library(), file)).library
        val again = planImport(once, file)
        assertEquals(ImportStatus.SAME, again.cards.single().status)
        assertTrue(again.changesNothing)
    }

    @Test
    fun `a card that already lists a category twice is fixed by overwriting it`() {
        // この修正の前に取り込んだカードは [F1, F1] のまま手元にある。同じファイルをもう一度取り込むと、
        // 上書きでカテゴリが1つになる（下見はその違いを言う）。
        val damaged = Library(master = MasterData(categories = listOf(NamedEntry("F1", "Fire"))),
            cards = listOf(both.copy(categoryIds = listOf("F1", "F1"))))
        val plan = planImport(damaged, fileWith(fileMaster, both))
        val item = plan.cards.single()
        assertEquals(ImportStatus.CONFLICT, item.status)
        assertEquals(listOf("カテゴリが「Fire」「Fire」から「Fire」に変わります"), item.differences)
        assertEquals(listOf("F1"), mergeImport(damaged, plan).library.card("x")!!.categoryIds)
    }

    @Test
    fun `the category chip takes off every copy with one press`() {
        val twice = both.copy(categoryIds = listOf("A", "B", "A"))
        assertEquals(listOf("B"), twice.togglingCategory("A").categoryIds)
        assertEquals(listOf("A", "B", "A", "C"), twice.togglingCategory("C").categoryIds)
        assertEquals(listOf("A"), both.copy(categoryIds = emptyList()).togglingCategory("A").categoryIds)
    }

    @Test
    fun `deleting an entry takes it off the card in every place the card itself holds it`() {
        val card = CardDef(id = "c", name = "C", kind = CardKind.MONSTER, attributeId = "at", raceId = "ra",
            categoryIds = listOf("A", "B", "A"))
        assertEquals(listOf("B"), card.withoutOwnEntry(MasterKind.CATEGORY, "A").categoryIds)
        assertEquals(null, card.withoutOwnEntry(MasterKind.ATTRIBUTE, "at").attributeId)
        assertEquals(null, card.withoutOwnEntry(MasterKind.RACE, "ra").raceId)
        // 持っていなければ同じカード（ライブラリの削除は、変わったカードの数をこれで数える）。
        assertSame(card, card.withoutOwnEntry(MasterKind.CATEGORY, "Z"))
        assertSame(card, card.withoutOwnEntry(MasterKind.ATTRIBUTE, "ra"))
        assertSame(card, card.withoutOwnEntry(MasterKind.COUNTER, "A"))
    }
}
