package com.cardforge.data

import com.cardforge.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * 取り込みの残り（b9-validation 項目5）。
 * (a) 絵の書き込みが途中で失敗したら、書きかけのファイルを消す。
 * (b) 参照の貼り替え（CardReferences / IdRemapper）に、種類ごとの表の形がある。
 * (c) 読めても絵の形式でない絵は書かない（下見で知らせる）。
 * (d) 上書きで、ファイルの絵が使えなければ手元の絵を残す（「イラストはそのままです」）。
 * (e) 画面が出す文：読めなかった理由、取り込んだ結果と下見の知らせ。
 */
class ImportLeftoversTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private fun repoIn(
        dir: File,
        library: Library,
        writeImage: (File, ByteArray) -> Unit = { target, bytes -> target.writeBytes(bytes) }
    ): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO), writeImage = writeImage).also { it.load() }
    }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    private fun text(file: CardExchange) = fileJson.encodeToString(CardExchange.serializer(), file)

    private fun monster(id: String, name: String, imagePath: String? = null, atk: Int = 1000) =
        CardDef(id = id, name = name, kind = CardKind.MONSTER, atk = atk, imagePath = imagePath)

    // ---- (a) 書きかけの絵 -------------------------------------------------------------

    @Test
    fun `a picture whose write fails half way is deleted and nothing is imported`() {
        val dir = folder.newFolder()
        var calls = 0
        val repo = repoIn(dir, Library()) { target, bytes ->
            calls++
            // 1枚目は書ける。2枚目は半分まで書いたところで空きが無くなる。
            if (calls == 1) target.writeBytes(bytes)
            else {
                target.writeBytes(bytes.copyOf(bytes.size / 2))
                throw IOException("no space left on device")
            }
        }
        val file = CardExchange(
            cards = listOf(monster("a", "A", "/far/a.png"), monster("b", "B", "/far/b.png")),
            images = mapOf("/far/a.png" to encodeImage(tinyPng(1, 2)), "/far/b.png" to encodeImage(tinyPng(3, 4, 5)))
        )
        val summary = repo.applyImport(repo.planImport(text(file)).getOrThrow())
        repo.flush()
        assertEquals(2, calls)
        assertEquals(IMAGE_WRITE_FAILED, summary.failure)
        assertTrue(repo.library.cards.isEmpty())
        assertEquals("no picture file is left behind", emptyList<String>(), File(dir, "images").list()!!.toList())
    }

    // ---- (b) 種類ごとの貼り替え ---------------------------------------------------------

    private val shared = CardDef(
        id = "c", name = "C", kind = CardKind.MONSTER, attributeId = "x", raceId = "x", categoryIds = listOf("x"),
        effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
            CreateTokenAction("x"), AddCounterAction(CardScope(filters = listOf(AttributeFilter("x"))), counterId = "x")
        ))))
    )

    @Test
    fun `references are remapped kind by kind when the ids collide across kinds`() {
        val byKind = mapOf(
            RefKind.ATTRIBUTE to mapOf("x" to "attr-1"),
            RefKind.RACE to mapOf("x" to "race-1"),
            RefKind.CARD to mapOf("x" to "tok-1")
        )
        val moved = CardReferences.remapByKind(shared, byKind)
        assertEquals("attr-1", moved.attributeId)
        assertEquals("race-1", moved.raceId)
        assertEquals(listOf("x"), moved.categoryIds)
        val refs = CardReferences.of(moved)
        assertEquals(setOf("attr-1"), refs.attributes)
        assertEquals(setOf("tok-1"), refs.cards)
        assertEquals(setOf("x"), refs.counters)
        assertEquals(moved, IdRemapper.remapCardByKind(shared, byKind))
        assertEquals(moved, remapByKind(shared, byKind))
        // 表が空・当てはまらなければ同じカード。
        assertSame(shared, CardReferences.remapByKind(shared, emptyMap()))
        assertSame(shared, CardReferences.remapByKind(shared, mapOf(RefKind.COUNTER to mapOf("y" to "z"))))
        // 1つの表の形は、これまでどおり全ての種類を貼り替える（種類をまたいで同じ ID だと取り違える）。
        val all = IdRemapper.remapCard(shared, mapOf("x" to "attr-1"))
        assertEquals("attr-1", all.raceId)
        assertEquals(setOf("attr-1"), CardReferences.of(all).cards)
        assertEquals(CardReferences.fields, REF_FIELDS)
    }

    // ---- (c) 絵の形式でない絵 -------------------------------------------------------------

    @Test
    fun `only picture formats the app can draw count as pictures`() {
        assertTrue(isShowableImage(tinyPng(1)))
        assertTrue(isShowableImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10)))
        assertTrue(isShowableImage("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)))
        assertTrue(isShowableImage("GIF89a".toByteArray()))
        assertTrue(isShowableImage("BM\u0000\u0000".toByteArray()))
        listOf("これは絵ではない".toByteArray(), byteArrayOf(1, 2, 3), ByteArray(0), "RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(), byteArrayOf(0x89.toByte(), 0x50))
            .forEach { assertFalse(it.toList().toString(), isShowableImage(it)) }
    }

    @Test
    fun `picture data that decodes but is no picture is not written, and the plan says so`() {
        val file = CardExchange(
            cards = listOf(monster("a", "A", "/far/a.png"), monster("b", "B", "/far/b.png")),
            images = mapOf("/far/a.png" to encodeImage("絵ではない".toByteArray()), "/far/b.png" to encodeImage(tinyPng(7)))
        )
        val read = readImportFile(text(file)).getOrThrow()
        assertEquals(setOf("/far/b.png"), read.images.keys)
        assertTrue(read.notes.joinToString(), read.notes.any { "イラスト1枚" in it && "絵ではない" in it })
        // 前の版の呼び方（ファイルの中身をそのまま渡す importSelection）でも、絵でないものは書かない。
        for (viaSelection in listOf(false, true)) {
            val dir = folder.newFolder()
            val repo = repoIn(dir, Library())
            if (viaSelection) repo.importSelection(file, null, null) else repo.applyImport(repo.planImport(text(file)).getOrThrow())
            repo.flush()
            assertNull(repo.library.card("a")!!.imagePath)
            val written = File(dir, "images").listFiles()!!.map { it.readBytes() }
            assertEquals(1, written.size)
            assertTrue(written.single().contentEquals(tinyPng(7)))
        }
    }

    // ---- (d) 上書きで手元の絵を残す ----------------------------------------------------------

    @Test
    fun `an overwrite whose picture cannot be used keeps the local picture, and undo is exact`() {
        val dir = folder.newFolder()
        val mine = File(folder.newFolder(), "mine.png").apply { writeBytes(tinyPng(4, 4)) }
        val local = Library(cards = listOf(monster("x", "X", mine.absolutePath)))
        val repo = repoIn(dir, local)
        val before = repo.library
        val file = CardExchange(
            cards = listOf(monster("x", "X", "/far/x.png", atk = 2000)),
            images = mapOf("/far/x.png" to encodeImage("壊れた絵".toByteArray()))
        )
        val plan = repo.planImport(text(file)).getOrThrow()
        val item = plan.cards.single()
        assertEquals(ImportStatus.CONFLICT, item.status)
        assertEquals(listOf("攻撃力が1000から2000に変わります", KEPT_PICTURE), item.differences)
        val summary = repo.applyImport(plan)
        repo.flush()
        assertEquals(1, summary.updatedCards)
        val now = repo.library.card("x")!!
        assertEquals(2000, now.atk)
        assertEquals(mine.absolutePath, now.imagePath)
        assertTrue(mine.exists())
        assertEquals(emptyList<String>(), File(dir, "images").list().orEmpty().toList())
        assertTrue(repo.undo())
        assertEquals(before, repo.library)
    }

    // ---- (e) 画面に出す文 -----------------------------------------------------------------

    @Test
    fun `the import message carries the plan's notes, a refusal only its reason`() {
        val ok = ImportSummary(addedCards = 1, updatedCards = 0, addedDecks = 0, addedMasterEntries = 0)
        val notes = listOf("この版では読めないカードが1枚ありました（「Z」）。それ以外を取り込みます。", "イラスト1枚は…")
        assertEquals("取り込みました：新しいカード1枚。\n" + notes.joinToString("\n"), ok.reportWithNotes(true, notes))
        assertEquals(ok.reportAfterSave(false) + "\n" + notes.joinToString("\n"), ok.reportWithNotes(false, notes))
        assertEquals(ok.message, ok.reportWithNotes(true, emptyList()))
        val refused = ImportSummary(0, 0, 0, 0, failure = IMAGE_WRITE_FAILED)
        assertEquals(IMAGE_WRITE_FAILED, refused.reportWithNotes(true, notes))
    }

    @Test
    fun `a file that cannot be read gives the reader's reason`() {
        val big = readImportText(java.io.ByteArrayInputStream(ByteArray(2048) { 'a'.code.toByte() }), maxBytes = 1024)
        assertEquals(IMPORT_TOO_LARGE, importReadFailureMessage(big.exceptionOrNull()))
        assertEquals("ファイルが空です。", importReadFailureMessage(readImportFile("   ").exceptionOrNull()))
        assertEquals("ファイルを読み込めませんでした。", importReadFailureMessage(null))
        assertEquals("ファイルを読み込めませんでした。", importReadFailureMessage(IOException("broken pipe")))
    }
}
