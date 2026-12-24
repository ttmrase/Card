package com.cardforge.data

import com.cardforge.model.*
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
 * 消す操作の「元に戻す」（lib-10 の中身の部分）。本物のファイルに書いて確かめる。
 */
class UndoTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private lateinit var dir: File
    private val libraryFile: File get() = File(dir, "library.json")
    private val imageDir: File get() = File(dir, "images").apply { mkdirs() }

    private fun open(): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    /** [library] を置いて開き、いまの版の書き方で一度書かせる（比べる元のファイルを、この版が書いたものにする）。 */
    private fun repoWith(library: Library): LibraryRepository {
        dir = folder.newFolder()
        libraryFile.writeText(fileJson.encodeToString(Library.serializer(), library))
        val repo = open()
        repo.upsertDeck(repo.library.decks.first())
        repo.flush()
        repo.forgetUndo()
        return repo
    }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }
    private fun LibraryRepository.saved() = runBlocking { awaitSaved() }

    /** 次の書き込みで一時ファイルを作れなくする（端末の空きが無いときの代わり）。戻す関数を返す。 */
    private fun blockWrites(): () -> Unit {
        val tmp = File(dir, "library.json.tmp")
        tmp.mkdirs()
        File(tmp, "x").writeText("x")
        return { tmp.deleteRecursively() }
    }

    private fun onDisk(): Library = fileJson.decodeFromString(Library.serializer(), libraryFile.readText())

    private val dark = NamedEntry("attr-dark", "闇")
    private val light = NamedEntry("attr-light", "光")

    /** カード4枚（B はトークンで、M が出す。A は闇属性で、M の効果も闇属性を指す）とデッキ2つ。 */
    private fun sample(image: File? = null): Library {
        val a = CardDef(id = "a", name = "A", kind = CardKind.MONSTER, attributeId = dark.id)
        val b = CardDef(id = "b", name = "B", kind = CardKind.MONSTER, isToken = true, imagePath = image?.absolutePath)
        val c = CardDef(id = "c", name = "C", kind = CardKind.SPELL, attributeId = light.id)
        val m = CardDef(
            id = "m", name = "M", kind = CardKind.SPELL, attributeId = dark.id,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
                CreateTokenAction(tokenCardId = "b"),
                DestroyAction(CardScope(filters = listOf(AttributeFilter(dark.id))))
            ))))
        )
        return Library(
            master = MasterData(attributes = listOf(dark, light)),
            cards = listOf(a, b, c, m),
            decks = listOf(Deck("d1", "一つ目", listOf("a", "b", "a", "c", "b")), Deck("d2", "二つ目", listOf("c", "a"))),
            effectPresets = listOf(EffectPreset("p", "よく使う効果", EffectText()))
        )
    }

    @Test
    fun `a deleted card comes back exactly, in memory and on disk`() {
        val image = File(folder.newFolder(), "b.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val repo = repoWith(sample(image))
        val before = repo.library
        val original = libraryFile.readBytes()

        repo.deleteCard("b")
        assertEquals("カード「B」を削除しました（デッキ1個から合わせて2枚外しました）。", repo.undoMessage)
        assertTrue(repo.saved())
        assertFalse(onDisk().cards.any { it.id == "b" })
        assertEquals(listOf("a", "a", "c"), onDisk().decks[0].cardIds)

        assertTrue(repo.undo())
        assertSame(before, repo.library)
        assertTrue(repo.saved())
        // 保存の後でも、ファイルは消す前とまったく同じ中身に戻る（デッキの中の位置、M のトークンの指し先も）。
        assertArrayEquals(original, libraryFile.readBytes())
        assertTrue("the image is never removed by a deletion", image.exists())
        assertNull(repo.undoMessage)
        assertFalse("only one step", repo.undo())
    }

    @Test
    fun `every destructive action says what it did and is undone exactly`() {
        val repo = repoWith(sample())
        val before = repo.library
        val actions: List<Pair<() -> Unit, String>> = listOf(
            { repo.deleteDeck("d1") } to "デッキ「一つ目」を削除しました。",
            { repo.clearDeck("d1") } to "デッキ「一つ目」を空にしました（5枚外しました）。",
            { repo.deleteMasterEntry(MasterKind.ATTRIBUTE, dark.id) } to "属性「闇」を削除しました（使っていたカード2枚から外しました）。",
            { repo.deleteMasterEntry(MasterKind.ATTRIBUTE, light.id) } to "属性「光」を削除しました（使っていたカード1枚から外しました）。",
            { repo.deleteEffectPreset("p") } to "保存した効果「よく使う効果」を削除しました。",
            { repo.deleteCard("c") } to "カード「C」を削除しました（デッキ2個から合わせて2枚外しました）。",
            { repo.deleteCard("m") } to "カード「M」を削除しました。"
        )
        actions.forEach { (act, message) ->
            act()
            assertEquals(message, repo.undoMessage)
            assertTrue(repo.library != before)
            assertTrue(message, repo.undo())
            assertSame(message, before, repo.library)
        }
        assertTrue(repo.saved())
        assertEquals(before, onDisk())
    }

    @Test
    fun `nothing to delete changes nothing and keeps the earlier undo`() {
        val repo = repoWith(sample())
        repo.deleteDeck("d2")
        val after = repo.library
        repo.deleteCard("nope")
        repo.deleteDeck("nope")
        repo.clearDeck("nope")
        repo.deleteMasterEntry(MasterKind.RACE, "nope")
        assertSame(after, repo.library)
        assertEquals("デッキ「二つ目」を削除しました。", repo.undoMessage)
        // 空のデッキを空にしても何もしない。
        repo.undo()
        repo.clearDeck("d1")
        repo.forgetUndo()
        val cleared = repo.library
        repo.clearDeck("d1")
        assertSame(cleared, repo.library)
        assertNull(repo.undoMessage)
    }

    @Test
    fun `another change ends the undo, so nothing later is lost`() {
        val repo = repoWith(sample())
        repo.deleteCard("a")
        repo.upsertDeck(Deck("d3", "あとで作ったデッキ"))
        assertNull(repo.undoMessage)
        assertFalse(repo.undo())
        assertNull(repo.library.card("a"))
        assertTrue(repo.library.decks.any { it.id == "d3" })
    }

    @Test
    fun `the undo does not survive a restart`() {
        val repo = repoWith(sample())
        repo.deleteCard("a")
        repo.flush()
        val again = open()
        assertNull(again.undoMessage)
        assertFalse(again.undo())
        assertNull(again.library.card("a"))
    }

    @Test
    fun `undoing a deletion whose save failed leaves the file as it was and clears the failure`() {
        val repo = repoWith(sample())
        val original = libraryFile.readBytes()
        val unblock = blockWrites()
        repo.deleteCard("a")
        assertFalse(repo.saved())
        assertTrue(repo.saveFailed)
        assertArrayEquals(original, libraryFile.readBytes())

        // 戻すと、画面の状態はファイルと同じになる。書き残しは無いので「書けなかった」も消える。
        assertTrue(repo.undo())
        assertTrue(repo.saved())
        assertFalse(repo.saveFailed)
        unblock()
        repo.flush()
        assertArrayEquals(original, libraryFile.readBytes())
    }

    @Test
    fun `an undo whose save fails is reported and written by the next save`() {
        val repo = repoWith(sample())
        val original = libraryFile.readBytes()
        repo.deleteCard("a")
        assertTrue(repo.saved())

        val unblock = blockWrites()
        assertTrue(repo.undo())
        assertFalse(repo.saved())
        assertTrue(repo.saveFailed)
        assertNull("the file still holds the deletion", onDisk().card("a"))

        unblock()
        repo.retrySave()
        assertTrue(repo.saved())
        assertFalse(repo.saveFailed)
        assertArrayEquals(original, libraryFile.readBytes())
        assertEquals(repo.library, open().library)
    }

    @Test
    fun `an import that overwrote is undone with its images`() {
        val oldArt = File(folder.newFolder(), "old.jpg").apply { writeBytes(byteArrayOf(5, 5, 5)) }
        val repo = repoWith(sample(oldArt))
        val before = repo.library
        val original = libraryFile.readBytes()
        val imagesBefore = imageDir.list()!!.toSet()

        val file = CardExchange(
            master = MasterData(attributes = listOf(dark)),
            cards = listOf(
                before.card("b")!!.copy(level = 3, imagePath = "/far/b.jpg"),
                CardDef(id = "n", name = "新入り", kind = CardKind.MONSTER, imagePath = "/far/n.jpg")
            ),
            decks = listOf(Deck("d9", "取り込んだデッキ", listOf("n", "a"))),
            // 本物の小さな絵（取り込みは描ける形式でない絵を書かない）。
            images = mapOf("/far/b.jpg" to encodeImage(tinyPng(7, 7)), "/far/n.jpg" to encodeImage(tinyPng(8, 8, 8)))
        )
        val summary = repo.importExchange(fileJson.encodeToString(CardExchange.serializer(), file)).getOrThrow()
        assertEquals("取り込みました：新しいカード1枚・上書きしたカード1枚・新しいデッキ1個。", summary.message)
        assertEquals(summary.message, repo.undoMessage)
        assertTrue(repo.saved())
        assertEquals(2, imageDir.list()!!.size - imagesBefore.size)

        assertTrue(repo.undo())
        assertSame(before, repo.library)
        assertTrue(repo.saved())
        assertArrayEquals(original, libraryFile.readBytes())
        // 取り込みで書いた絵は消え、上書きされていたカードの元の絵は残っている。
        assertEquals(imagesBefore, imageDir.list()!!.toSet())
        assertArrayEquals(byteArrayOf(5, 5, 5), File(repo.library.card("b")!!.imagePath!!).readBytes())
    }

    @Test
    fun `the image of a card that can still be brought back is not pruned`() {
        val repo = repoWith(sample())
        val art = File(imageDir, "b.png").apply { writeBytes(byteArrayOf(4, 4)) }
        repo.upsertCard(repo.library.card("b")!!.copy(imagePath = art.absolutePath))
        repo.flush()

        repo.deleteCard("b")
        repo.pruneUnusedImages()
        repo.flush()
        assertTrue(art.exists())
        assertTrue(repo.undo())
        assertEquals(art.absolutePath, repo.library.card("b")!!.imagePath)

        // 戻せなくなった後は、ふつうどおり片付けられる。
        repo.deleteCard("b")
        repo.forgetUndo()
        repo.pruneUnusedImages()
        repo.flush()
        assertFalse(art.exists())
    }

    @Test
    fun `the deletion impact names the decks and the cards that summon it`() {
        val library = sample().let { lib ->
            lib.copy(decks = lib.decks + Deck("big", "大きいデッキ", List(20) { "b" } + List(5) { "a" }))
        }
        val impact = library.cardDeletionImpact("b")!!
        assertEquals(
            listOf(
                "デッキ「一つ目」：2枚（5→3枚）",
                "デッキ「大きいデッキ」：20枚（25→5枚）。20枚を下回り、デュエルに使えなくなります",
                "「M」の効果は、このトークンを出せなくなります"
            ),
            impact.lines
        )
        assertEquals(emptyList<String>(), library.cardDeletionImpact("m")!!.lines)
        assertNull(library.cardDeletionImpact("nope"))
    }

    // -- 控えの札（undoToken）: 同じ文になる操作が続いても、知らせは自分の操作の控えだけを扱う（レビュー RX-5）----------

    /** 効果1つの、保存した効果の文。 */
    private fun effectText(name: String, draws: Int): String {
        val effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, draws)))))
        val library = Library(effectPresets = listOf(EffectPreset("x-$name", name, effect)))
        return exportEffectsText(library, library.effectPresets)
    }

    @Test
    fun `two imports with the same sentence have different undo tokens, and the first cannot drop the second`() {
        val repo = repoWith(sample())
        assertNull(repo.undoToken)

        val first = repo.applyEffectImport(repo.planEffectImport(effectText("Aさんの効果", 1)).getOrThrow())
        val firstToken = repo.undoToken
        assertTrue(firstToken != null)
        assertSame(firstToken, repo.undoToken)

        val afterFirst = repo.library
        val second = repo.applyEffectImport(repo.planEffectImport(effectText("Bさんの効果", 2)).getOrThrow())
        val secondToken = repo.undoToken
        // 知らせの文は同じ（以前は、この文で見分けていた）。
        assertEquals(first.message, second.message)
        assertEquals("保存した効果を取り込みました：新しい効果1個。", repo.undoMessage)
        assertTrue(secondToken != null && secondToken !== firstToken)

        // 1回目の知らせが閉じる（2回目の知らせに押し出される）: 2回目の控えは残る。
        assertFalse(repo.forgetUndo(firstToken))
        assertSame(secondToken, repo.undoToken)
        // 1回目の知らせの「元に戻す」は、もう効かない（2回目の取り込みを勝手に戻さない）。
        assertFalse(repo.undo(firstToken))
        assertEquals(listOf("よく使う効果", "Aさんの効果", "Bさんの効果"), repo.library.effectPresets.map { it.name })

        // 2回目の知らせの「元に戻す」は、2回目の取り込みだけを戻す。
        assertTrue(repo.undo(secondToken))
        assertSame(afterFirst, repo.library)
        assertNull(repo.undoToken)
        assertTrue(repo.saved())
        assertEquals(listOf("よく使う効果", "Aさんの効果"), onDisk().effectPresets.map { it.name })
    }

    @Test
    fun `forgetting by token drops only that record, and a stale or missing token does nothing`() {
        val repo = repoWith(sample())
        assertFalse(repo.forgetUndo(null))
        assertFalse(repo.undo(null))

        repo.deleteCard("a")
        val token = repo.undoToken
        assertEquals("カード「A」を削除しました（デッキ2個から合わせて3枚外しました）。", repo.undoMessage)
        assertTrue(repo.forgetUndo(token))
        assertNull(repo.undoMessage)
        assertNull(repo.undoToken)
        assertFalse(repo.forgetUndo(token))
        assertFalse(repo.undo(token))

        // ほかの変更が入ると、控えは戻せなくなる（札も無くなる）。前の札では、何も戻らない。
        repo.deleteCard("c")
        val stale = repo.undoToken
        repo.upsertCard(CardDef(id = "z", name = "Z", kind = CardKind.TRAP))
        assertNull(repo.undoToken)
        val now = repo.library
        assertFalse(repo.undo(stale))
        assertSame(now, repo.library)
    }
}
