package com.cardforge.data

import com.cardforge.model.Deck
import com.cardforge.model.Library
import com.cardforge.model.newId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 保存データを失わないことを確かめる。
 *
 *  - 続けて変えても、最後の状態がファイルに残る。
 *  - 読めないファイルは写しを取って残し、利用者が承知するまで上書きしない。
 *  - いまの版が書いた library.json（見本を src/test/resources に置いてある）を、これからも読める。
 */
class LibraryRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun repository(dir: File = folder.root): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    private val libraryFile: File get() = File(folder.root, "library.json")

    private fun backups(): List<File> =
        folder.root.listFiles { f -> f.name.startsWith("library.broken-") }!!.toList()

    private fun onDisk(): Library = json.decodeFromString(Library.serializer(), libraryFile.readText())

    private fun golden(): String =
        javaClass.classLoader!!.getResource("library-golden.json")!!.readText()

    // -- 書く順番 -------------------------------------------------------------

    @Test
    fun `the first start writes the starter data`() {
        val repo = repository()
        repo.flush()
        assertNull(repo.loadProblem)
        assertTrue(libraryFile.exists())
        assertEquals(repo.library.cards.size, onDisk().cards.size)
        assertTrue(backups().isEmpty())
    }

    @Test
    fun `quick successive changes leave the last one on disk`() {
        // 以前は、頼んだ時点の状態をそれぞれが書いていたので、順番が入れ替わると古い方が残った。
        repeat(40) { round ->
            val dir = folder.newFolder("race$round")
            val repo = repository(dir)
            val deck = Deck(newId(), "0")
            repeat(12) { i -> repo.upsertDeck(deck.copy(name = "$round-$i")) }
            repo.flush()
            val saved = json.decodeFromString(Library.serializer(), File(dir, "library.json").readText())
            assertEquals("round $round", "$round-11", saved.decks.first { it.id == deck.id }.name)
            assertEquals(repo.library.decks.size, saved.decks.size)
        }
    }

    @Test
    fun `a readable file is not rewritten just by loading it`() {
        libraryFile.writeText(golden())
        val before = libraryFile.readBytes()
        val repo = repository()
        repo.flush()
        assertNull(repo.loadProblem)
        assertArrayEquals(before, libraryFile.readBytes())
        assertFalse(File(folder.root, "library.json.tmp").exists())
    }

    // -- 読めないファイル -------------------------------------------------------

    @Test
    fun `an unreadable file is copied and left untouched until the user agrees`() {
        val broken = "{ \"cards\": [ { \"id\": \"x\", \"name\": 途中で切れた".toByteArray()
        libraryFile.writeBytes(broken)

        val repo = repository()
        val problem = repo.loadProblem
        assertNotNull("the repository must report the problem", problem)
        // 初期データで動き始めている。
        assertTrue(repo.library.cards.isNotEmpty())
        assertTrue(repo.library.decks.isNotEmpty())
        // 写しがあり、中身は元と同じ。
        val backup = File(folder.root, problem!!.backupFileName!!)
        assertTrue(backup.name.matches(Regex("""library\.broken-\d{8}-\d{6}(-\d+)?\.json""")))
        assertArrayEquals(broken, backup.readBytes())
        assertTrue(problem.detail.isNotBlank())

        // 承知する前の変更では、元のファイルは書き換わらない。
        val deck = Deck(newId(), "承知する前に作ったデッキ")
        repo.upsertDeck(deck)
        repo.deleteCard(repo.library.cards.first().id)
        repo.flush()
        assertArrayEquals(broken, libraryFile.readBytes())
        assertFalse(File(folder.root, "library.json.tmp").exists())

        // 承知したら、いまの状態（初期データ + その後の変更）が書かれる。写しは残る。
        repo.acknowledgeLoadProblem()
        repo.flush()
        assertNull(repo.loadProblem)
        val saved = onDisk()
        assertEquals(repo.library.cards.size, saved.cards.size)
        assertTrue(saved.decks.any { it.id == deck.id })
        assertArrayEquals(broken, backup.readBytes())

        // 次の起動では、もう問題は出ない。
        val again = repository()
        assertNull(again.loadProblem)
        assertTrue(again.library.decks.any { it.id == deck.id })
        assertEquals(1, backups().size)
    }

    @Test
    fun `restarting without agreeing keeps the file and does not pile up copies`() {
        libraryFile.writeText("これは JSON ではない")
        val before = libraryFile.readBytes()
        val first = repository()
        first.upsertDeck(Deck(newId(), "x"))
        first.flush()
        val second = repository()
        second.flush()
        val third = repository()
        third.flush()
        assertNotNull(third.loadProblem)
        assertArrayEquals(before, libraryFile.readBytes())
        assertEquals(1, backups().size)
        assertEquals(first.loadProblem!!.backupFileName, third.loadProblem!!.backupFileName)
    }

    @Test
    fun `a file this version cannot understand counts as unreadable`() {
        // 後の版で増えた種類のカードが入ったファイルなど。JSON としては正しい。
        val text = golden().replaceFirst("\"kind\": \"MONSTER\"", "\"kind\": \"KIND_FROM_THE_FUTURE\"")
        assertTrue("the sample must contain a monster", text != golden())
        libraryFile.writeText(text)
        val repo = repository()
        assertNotNull(repo.loadProblem)
        repo.upsertDeck(Deck(newId(), "x"))
        repo.flush()
        assertEquals(text, libraryFile.readText())
        assertEquals(text, File(folder.root, repo.loadProblem!!.backupFileName!!).readText())
    }

    @Test
    fun `an empty file counts as unreadable too`() {
        libraryFile.writeBytes(ByteArray(0))
        val repo = repository()
        assertNotNull(repo.loadProblem)
        repo.flush()
        assertEquals(0L, libraryFile.length())
    }

    // -- 書けなかったとき ---------------------------------------------------------

    /** 次の書き込みで一時ファイルを作れなくする（端末の空きが無いときの代わり）。戻す関数を返す。 */
    private fun blockWrites(dir: File = folder.root): () -> Unit {
        val tmp = File(dir, "library.json.tmp")
        tmp.mkdirs()
        File(tmp, "x").writeText("x")
        return { tmp.deleteRecursively() }
    }

    @Test
    fun `a save that cannot be written is reported and written by the next save`() {
        val repo = repository()
        repo.flush()
        val before = libraryFile.readText()
        assertFalse(repo.saveFailed)

        val unblock = blockWrites()
        val deck = Deck(newId(), "書けなかったデッキ")
        repo.upsertDeck(deck)
        // 以前は失敗が黙って捨てられ、画面からは保存できたように見えた。
        assertFalse("the save must not look done", runBlocking { repo.awaitSaved() })
        assertTrue(repo.saveFailed)
        assertEquals(before, libraryFile.readText())

        // 書けるようになったら、次の保存（ここでは「もう一度」）で、そのデッキもまとめて書かれる。
        unblock()
        repo.retrySave()
        assertTrue(runBlocking { repo.awaitSaved() })
        assertFalse(repo.saveFailed)
        assertTrue(onDisk().decks.any { it.id == deck.id })
        assertTrue(repository().library.decks.any { it.id == deck.id })
    }

    @Test
    fun `a save that worked is reported as saved`() {
        val repo = repository()
        repo.upsertDeck(Deck(newId(), "d"))
        assertTrue(runBlocking { repo.awaitSaved() })
        assertFalse(repo.saveFailed)
    }

    @Test
    fun `agreeing keeps the message until the starter data is really written`() {
        val broken = "これは JSON ではない"
        libraryFile.writeText(broken)
        val repo = repository()
        assertNotNull(repo.loadProblem)

        val unblock = blockWrites()
        repo.acknowledgeLoadProblem()
        repo.flush()
        // 以前は、書けなくても知らせが消え、次の起動でまた同じ知らせが出た。
        assertNotNull("the message must stay while nothing could be written", repo.loadProblem)
        assertTrue(repo.saveFailed)
        assertEquals(broken, libraryFile.readText())
        // 承知が通らなかったので、元のファイルは再び守られる。
        repo.upsertDeck(Deck(newId(), "x"))
        unblock()
        repo.flush()
        assertEquals(broken, libraryFile.readText())

        // もう一度押せば書かれ、知らせが消える。
        repo.acknowledgeLoadProblem()
        repo.flush()
        assertNull(repo.loadProblem)
        assertFalse(repo.saveFailed)
        assertEquals(repo.library.cards.size, onDisk().cards.size)
        assertNull(repository().loadProblem)
    }

    @Test
    fun `agreeing twice or with no problem does nothing`() {
        val repo = repository()
        repo.flush()
        val before = libraryFile.readBytes()
        repo.acknowledgeLoadProblem()
        repo.acknowledgeLoadProblem()
        repo.flush()
        assertArrayEquals(before, libraryFile.readBytes())
    }

    @Test
    fun `images are not pruned while the data is unreadable and the copy keeps its images`() {
        val images = File(folder.root, "images").apply { mkdirs() }
        val mine = File(images, "mine.jpg").apply { writeText("a") }
        val orphan = File(images, "orphan.jpg").apply { writeText("b") }
        // 読めないファイル。ただし、どの絵を使っていたかは文字として残っている。
        libraryFile.writeText("{ \"cards\": [ { \"imagePath\": \"${mine.absolutePath}\", 途中で切れた")

        val repo = repository()
        repo.pruneUnusedImages()
        repo.flush()
        assertTrue("nothing may be deleted before the user agrees", mine.exists() && orphan.exists())

        repo.acknowledgeLoadProblem()
        repo.pruneUnusedImages()
        repo.flush()
        assertTrue("the image named by the kept copy must survive", mine.exists())
        assertFalse("an image nobody names is still cleaned up", orphan.exists())
    }

    // -- いまの版が書いたファイル ------------------------------------------------

    /**
     * 見本（library-golden.json）は、この版の保存処理が書いたファイルそのもの。
     * 保存する型の名前や形を変えて読めなくなったら、ここで失敗する。
     * 見本を書き直して通すのではなく、古いファイルを読める形に直すこと。
     */
    @Test
    fun `a library saved by the current version still loads with everything in it`() {
        libraryFile.writeText(golden())
        val repo = repository()
        assertNull("the saved sample must load: ${repo.loadProblem?.detail}", repo.loadProblem)
        val lib = repo.library
        assertEquals(23, lib.cards.size)
        assertEquals(2, lib.decks.size)
        assertEquals(listOf(60, 36), lib.decks.map { it.cardIds.size })
        assertEquals(1, lib.effectPresets.size)
        assertEquals(7, lib.master.attributes.size)
        assertEquals(19, lib.master.races.size)
        assertEquals(2, lib.master.categories.size)
        assertEquals(1, lib.master.counters.size)
        // デッキの中身は、すべて一覧にあるカードを指している。
        val ids = lib.cards.map { it.id }.toSet()
        assertTrue(lib.decks.all { deck -> deck.cardIds.all { it in ids } })
    }

    @Test
    fun `nothing in the saved sample is dropped or changed by a load and save`() {
        libraryFile.writeText(golden())
        val repo = repository()
        // 何か1つ変えて、全体を書き直させる。
        val deck = Deck(newId(), "追加")
        repo.upsertDeck(deck)
        repo.flush()

        val before = Json.parseToJsonElement(golden())
        val after = Json.parseToJsonElement(libraryFile.readText())
        val lost = mutableListOf<String>()
        missing(before, after, "", lost)
        // 足したデッキ以外に違いは無いはず。項目の名前を変えたり型を変えたりすると、ここに出る。
        assertTrue("lost or changed after a round trip:\n" + lost.take(20).joinToString("\n"), lost.isEmpty())
    }

    /**
     * [before] にあるものが [after] にも同じ値であるかを調べ、無いものの場所を [out] に足す。
     * [after] に項目が増えているのは構わない（後から足した項目は既定値で書かれる）。
     */
    private fun missing(before: JsonElement, after: JsonElement?, path: String, out: MutableList<String>) {
        when (before) {
            is JsonObject -> {
                if (after !is JsonObject) { out += "$path: object became ${after?.let { it::class.simpleName }}"; return }
                before.forEach { (key, value) -> missing(value, after[key], "$path/$key", out) }
            }
            is JsonArray -> {
                if (after !is JsonArray) { out += "$path: array became ${after?.let { it::class.simpleName }}"; return }
                if (after.size < before.size) out += "$path: ${before.size} entries became ${after.size}"
                before.forEachIndexed { i, value -> missing(value, after.getOrNull(i), "$path[$i]", out) }
            }
            else -> if (before != after) out += "$path: $before became $after"
        }
    }

    @Test
    fun `the round trip check notices a renamed field`() {
        // 上の検査そのものが働くことの確かめ。
        val before = Json.parseToJsonElement("""{"a":{"name":"x","list":[1,2]}}""")
        val renamed = Json.parseToJsonElement("""{"a":{"title":"x","list":[1,2]}}""")
        val shorter = Json.parseToJsonElement("""{"a":{"name":"x","list":[1]}}""")
        val grown = Json.parseToJsonElement("""{"a":{"name":"x","list":[1,2],"added":true}}""")
        fun count(after: JsonElement) = mutableListOf<String>().also { missing(before, after, "", it) }.size
        assertEquals(1, count(renamed))
        assertTrue(count(shorter) >= 1)
        assertEquals(0, count(grown))
        if (count(before) != 0) fail()
    }
}
