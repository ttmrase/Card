package com.cardforge.data

import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 属性・種族・カテゴリ・カウンターの使われ方、名前の重なり、使っている項目を消したときのカード（lib-18）。
 */
class MasterUsageTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private fun repoWith(library: Library, dir: File = folder.newFolder()): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private val dark = NamedEntry("attr-dark", "闇")
    private val light = NamedEntry("attr-light", "Light")
    private val dragon = NamedEntry("race-dragon", "ドラゴン族")
    private val araragi = NamedEntry("cat-araragi", "アララギ")
    private val magic = NamedEntry("ctr-magic", "魔力カウンター")

    private fun effect(vararg actions: Action) = EffectText(clauses = listOf(EffectClause(actions = actions.toList())))

    private fun sample(): Library {
        val a = CardDef(id = "a", name = "A", kind = CardKind.MONSTER, attributeId = dark.id, raceId = dragon.id, categoryIds = listOf(araragi.id))
        val b = CardDef(id = "b", name = "B", kind = CardKind.SPELL, effect = effect(DestroyAction(CardScope(filters = listOf(AttributeFilter(dark.id))))))
        val c = CardDef(
            id = "c", name = "C", kind = CardKind.MONSTER, attributeId = dark.id,
            effect = effect(AddCounterAction(CardScope(selfOnly = true), counterId = magic.id))
        )
        val d = CardDef(id = "d", name = "D", kind = CardKind.MONSTER, attributeId = light.id)
        // 与える効果の場合分けの中だけで指す。
        val e = CardDef(
            id = "e", name = "E", kind = CardKind.SPELL,
            effect = effect(
                GrantEffectAction(
                    CardScope(selfOnly = true),
                    EffectClause(branches = listOf(EffectBranch(actions = listOf(DestroyAction(CardScope(filters = listOf(CategoryFilter(araragi.id))))))))
                )
            ),
            categoryIds = listOf(araragi.id, araragi.id)
        )
        return Library(
            master = MasterData(listOf(dark, light), listOf(dragon), listOf(araragi), listOf(magic)),
            cards = listOf(a, b, c, d, e),
            effectPresets = listOf(EffectPreset("p", "闇を壊す", effect(DestroyAction(CardScope(filters = listOf(AttributeFilter(dark.id)))))))
        )
    }

    // -- 使われ方 ------------------------------------------------------------

    @Test
    fun `usage counts every card that uses an entry, as its own or inside an effect`() {
        val lib = sample()
        val attributes = lib.masterUsage(MasterKind.ATTRIBUTE)
        assertEquals(listOf("闇", "Light"), attributes.map { it.entry.name })
        val darkUse = attributes[0]
        assertEquals(listOf("A" to (true to false), "B" to (false to true), "C" to (true to false)),
            darkUse.cards.map { it.card.name to (it.asOwn to it.inEffect) })
        assertEquals(listOf("闇を壊す"), darkUse.presets.map { it.name })
        assertEquals("3枚で使用中", darkUse.label)
        assertEquals("1枚で使用中", attributes[1].label)

        val category = lib.masterUsage(MasterKind.CATEGORY, araragi.id)!!
        assertEquals(listOf("A" to (true to false), "E" to (true to true)), category.cards.map { it.card.name to (it.asOwn to it.inEffect) })
        val counter = lib.masterUsage(MasterKind.COUNTER, magic.id)!!
        assertEquals(listOf("C"), counter.cards.map { it.card.name })
        assertFalse(counter.cards.single().asOwn)

        val unused = lib.copy(cards = emptyList(), effectPresets = emptyList()).masterUsage(MasterKind.RACE).single()
        assertFalse(unused.inUse)
        assertEquals("使っているカードはありません", unused.label)
        assertEquals(emptyList<String>(), unused.deletionLines)
        assertNull(lib.masterUsage(MasterKind.RACE, "nope"))
    }

    @Test
    fun `usage of the starter data matches a plain count of the cards`() {
        val lib = DefaultData.seed()
        lib.masterUsage(MasterKind.ATTRIBUTE).forEach { usage ->
            val own = lib.cards.count { it.attributeId == usage.entry.id }
            assertEquals(usage.entry.name, own, usage.cards.count { it.asOwn })
        }
        lib.masterUsage(MasterKind.CATEGORY).forEach { usage ->
            assertTrue(usage.entry.name, usage.cards.count { it.asOwn } == lib.cards.count { usage.entry.id in it.categoryIds })
            assertTrue("each starter category is used", usage.inUse)
        }
    }

    // -- 名前の重なり ----------------------------------------------------------

    @Test
    fun `a duplicate name is refused, ignoring outer spaces, width and case`() {
        val master = sample().master
        assertEquals("同じ名前の属性「闇」がすでにあります。", master.checkName(MasterKind.ATTRIBUTE, "闇"))
        assertEquals("同じ名前の属性「闇」がすでにあります。", master.checkName(MasterKind.ATTRIBUTE, "　闇 "))
        assertEquals(
            "同じ名前の属性「Light」がすでにあります。全角と半角、大文字と小文字の違いは同じ名前として扱います。",
            master.checkName(MasterKind.ATTRIBUTE, "ＬＩＧＨＴ")
        )
        assertEquals(
            "同じ名前の種族「ドラゴン族」がすでにあります。全角と半角、大文字と小文字の違いは同じ名前として扱います。",
            master.checkName(MasterKind.RACE, "ﾄﾞﾗｺﾞﾝ族")
        )
        assertEquals("名前を入れてください。", master.checkName(MasterKind.RACE, " 　"))
        // ひらがなとカタカナ、途中の空白は区別する。違う種類どうしは重なってよい。
        assertNull(master.checkName(MasterKind.RACE, "どらごん族"))
        assertNull(master.checkName(MasterKind.RACE, "ドラゴン 族"))
        assertNull(master.checkName(MasterKind.CATEGORY, "闇"))
        // 名前を変えるとき、自分自身とは比べない（大文字小文字だけ直せる）。ほかの項目とは比べる。
        assertNull(master.checkName(MasterKind.ATTRIBUTE, "LIGHT", renaming = light.id))
        assertTrue(master.checkName(MasterKind.ATTRIBUTE, "light", renaming = dark.id) != null)
    }

    @Test
    fun `adding and renaming go through the same check and keep the name tidy`() {
        val repo = repoWith(sample())
        val before = repo.library
        assertEquals("同じ名前の属性「闇」がすでにあります。", repo.addMasterEntry(MasterKind.ATTRIBUTE, " 闇").exceptionOrNull()!!.message)
        assertTrue(repo.renameMasterEntry(MasterKind.ATTRIBUTE, dark.id, "light").isFailure)
        assertTrue(repo.renameMasterEntry(MasterKind.ATTRIBUTE, "gone", "何か").isFailure)
        assertSame("a refused name changes nothing", before, repo.library)

        val added = repo.addMasterEntry(MasterKind.ATTRIBUTE, "　風 ").getOrThrow()
        assertEquals("風", added.name)
        assertEquals(listOf("闇", "Light", "風"), repo.library.master.attributes.map { it.name })
        repo.renameMasterEntry(MasterKind.ATTRIBUTE, dark.id, "暗黒").getOrThrow()
        assertEquals(listOf("暗黒", "Light", "風"), repo.library.master.attributes.map { it.name })
        // カードは ID で指しているので、名前の変更がそのまま届く。
        assertEquals("暗黒", repo.library.master.attributeName(repo.library.card("a")!!.attributeId))
        runBlocking { repo.awaitWrites() }
    }

    // -- 使っている項目を消す ------------------------------------------------------

    @Test
    fun `deleting an attribute in use clears the cards' own attribute and keeps effect references`() {
        val repo = repoWith(sample())
        val usage = repo.library.masterUsage(MasterKind.ATTRIBUTE, dark.id)!!
        assertEquals(
            listOf(
                "2枚のカードの属性が「なし」になります（「A」「C」）",
                "1枚のカードの効果の中で使われています（「B」）。効果の文では「－」と表示され、その条件に当てはまるカードは無くなります",
                "保存した効果1個の中でも使われています"
            ),
            usage.deletionLines
        )
        val before = repo.library
        repo.deleteMasterEntry(MasterKind.ATTRIBUTE, dark.id)
        val after = repo.library
        assertNull(after.card("a")!!.attributeId)
        assertNull(after.card("c")!!.attributeId)
        // 効果の中の参照は残す（消すと条件が無くなり「どのカードでも」に広がる）。
        assertEquals(before.card("b"), after.card("b"))
        assertEquals(before.effectPresets, after.effectPresets)
        // そのカードはそのまま保存でき（壊れていない）、編集画面では「消した属性」と知らせが出る。
        assertTrue(checkBeforeSave(after.card("b")!!, after).canSave)
        assertTrue(validateCard(after.card("b")!!, after.master, after).any { !it.blocksSaving && "削除された属性" in it.message })
        assertTrue(EffectTextRenderer.render(after.card("b")!!, after.master).contains("－属性"))
        // ほかの項目・カードは同じオブジェクトのまま。
        assertSame(before.card("d"), after.card("d"))
        assertEquals(listOf(light), after.master.attributes)
    }

    @Test
    fun `a category listed twice on a card is removed completely`() {
        // 以前は `categoryIds - id` で1つしか外れず、消したカテゴリを指したまま残った。
        val repo = repoWith(sample())
        repo.deleteMasterEntry(MasterKind.CATEGORY, araragi.id)
        assertEquals(emptyList<String>(), repo.library.card("e")!!.categoryIds)
        assertEquals(emptyList<String>(), repo.library.card("a")!!.categoryIds)
        assertTrue(repo.undo())
        assertEquals(listOf(araragi.id, araragi.id), repo.library.card("e")!!.categoryIds)
    }

    @Test
    fun `deleting a counter kind changes no card`() {
        val repo = repoWith(sample())
        val usage = repo.library.masterUsage(MasterKind.COUNTER, magic.id)!!
        assertEquals(
            listOf("1枚のカードの効果がこのカウンターを使っています（「C」）。動きは変わりませんが、名前が「カウンター」と表示されます"),
            usage.deletionLines
        )
        val before = repo.library
        repo.deleteMasterEntry(MasterKind.COUNTER, magic.id)
        before.cards.forEachIndexed { i, card -> assertSame(card, repo.library.cards[i]) }
        assertEquals("カウンター「魔力カウンター」を削除しました。", repo.undoMessage)
    }

    @Test
    fun `entries that share an id after an old import are split on load without changing any card`() {
        val dir = folder.newFolder()
        val doubled = sample().let { it.copy(master = it.master.copy(attributes = listOf(dark, NamedEntry(dark.id, "暗黒"), light))) }
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), doubled))
        val bytes = File(dir, "library.json").readBytes()
        val repo = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
        runBlocking { repo.awaitWrites() }
        val attributes = repo.library.master.attributes
        assertEquals(listOf("闇", "暗黒", "Light"), attributes.map { it.name })
        assertEquals(3, attributes.map { it.id }.toSet().size)
        assertEquals(dark.id, attributes[0].id)
        assertEquals(doubled.cards, repo.library.cards)
        // 読み込んだだけでは書き直さない。
        assertArrayEquals(bytes, File(dir, "library.json").readBytes())
        // 2つ目を消しても、1つ目とカードは残る（以前は ID が同じなので両方消えた）。
        repo.deleteMasterEntry(MasterKind.ATTRIBUTE, attributes[1].id)
        assertEquals(listOf("闇", "Light"), repo.library.master.attributes.map { it.name })
        assertEquals(dark.id, repo.library.card("a")!!.attributeId)
        // 重なりの無いものは、同じオブジェクトのまま。
        val plain = sample().master
        assertSame(plain, plain.withUniqueIds())
    }

    @Test
    fun `split ids are the same on every launch, so drafts and exports keep pointing at the entry`() {
        // r-data-03: 2つ目以降に起動のたびに別の乱数の ID を振っていたので、アプリが裏で終了されて戻ってきた
        // カード編集の下書き（選んだ属性の ID を持っている）が「選んでいた属性は削除されています」になっていた。
        val dir = folder.newFolder()
        val card = CardDef(id = "x", name = "X", kind = CardKind.MONSTER, attributeId = "same")
        val doubled = Library(
            master = MasterData(attributes = listOf(NamedEntry("same", "闇"), NamedEntry("same", "光"))),
            cards = listOf(card)
        )
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), doubled))
        fun launch() = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also {
            it.load()
            runBlocking { it.awaitWrites() }
        }
        val first = launch()
        val lightId = first.library.master.attributes[1].id
        val draft = CardDef(id = "new", name = "新", kind = CardKind.MONSTER, attributeId = lightId)
        // 読み込んだだけでは書き直さない（ファイルの ID は重なったまま）。
        assertEquals(listOf("same", "same"), fileJson.decodeFromString(Library.serializer(), File(dir, "library.json").readText())
            .master.attributes.map { it.id })

        val second = launch()
        assertEquals(first.library.master, second.library.master)
        assertEquals("光", second.library.master.attributes.first { it.id == lightId }.name)
        assertTrue(validateCard(draft, second.library.master, second.library).none { it.message.startsWith("選んでいた属性は削除されています") })
    }

    @Test
    fun `split ids never collide with another entry of any kind`() {
        val master = MasterData(
            attributes = listOf(NamedEntry("a", "闇"), NamedEntry("a", "光"), NamedEntry("a", "風")),
            races = listOf(NamedEntry("a~2", "ドラゴン族")),
            categories = listOf(NamedEntry("c", "X"), NamedEntry("c", "Y"))
        )
        val fixed = master.withUniqueIds()
        assertEquals(fixed, master.withUniqueIds())
        val all = fixed.attributes + fixed.races + fixed.categories + fixed.counters
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals("a", fixed.attributes[0].id)
        assertEquals(listOf("闇", "光", "風"), fixed.attributes.map { it.name })
        assertEquals("a~2", fixed.races.single().id)
        assertEquals("c", fixed.categories[0].id)
    }
}
