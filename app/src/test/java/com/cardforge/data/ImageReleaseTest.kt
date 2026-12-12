package com.cardforge.data

import androidx.compose.runtime.saveable.SaverScope
import com.cardforge.model.*
import com.cardforge.ui.ImagePathsSaver
import com.cardforge.ui.editorImagesToRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * イラストのファイルを消してよいのは、どこからも使われなくなったときだけ（r-data-01）。本物のファイルで確かめる。
 */
class ImageReleaseTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private lateinit var dir: File
    private val imageDir: File get() = File(dir, "images").apply { mkdirs() }

    /** 切り抜きの代わり: 元の中身の後ろに1バイト足して、新しいファイルに書く（端末では BitmapFactory を使う）。 */
    private val copyCropper = ImageCropper { source, _, _, _, _, target ->
        val bytes = File(source).takeIf { it.exists() }?.readBytes() ?: return@ImageCropper null
        File(target, newId() + ".jpg").also { it.writeBytes(bytes + 7) }.absolutePath
    }

    private fun open(): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO), copyCropper).also { it.load() }

    private fun repoWith(library: Library): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return open()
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

    /** [bytes] ごとに違う、本物の小さな絵（取り込みは描ける形式でない絵を書かない）。 */
    private fun picture(name: String, vararg bytes: Byte): File =
        File(imageDir, name).apply { writeBytes(tinyPng(*bytes)) }

    private fun monster(id: String, name: String, image: File? = null) =
        CardDef(id = id, name = name, kind = CardKind.MONSTER, imagePath = image?.absolutePath)

    @Test
    fun `cropping keeps the picture it was made from`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val repo = repoWith(Library(cards = listOf(monster("x", "X", p))))
        val cropped = repo.cropImage(p.absolutePath, 0f, 0f, 1f, 1f)
        assertNotNull(cropped)
        assertNotEquals(p.absolutePath, cropped)
        // 保存してあるカードは、まだ元の絵を指している（切り抜きは下書きにしか入っていない）。
        assertTrue("the saved card's picture survives a crop", p.exists())
        assertTrue(File(cropped!!).exists())
    }

    @Test
    fun `cropping a duplicate's picture and saving it leaves the original's picture alone`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val repo = repoWith(Library(cards = listOf(monster("x", "X", p))))
        val copy = repo.duplicateCard("x")!!
        assertEquals(p.absolutePath, copy.imagePath)

        // 複製を編集画面で開き、絵を切り抜いて保存する。
        val cropped = repo.cropImage(copy.imagePath!!, 0f, 0f, 0.5f, 0.5f)!!
        repo.upsertCard(copy.copy(imagePath = cropped))
        repo.flush()

        assertTrue("the original still has its picture", p.exists())
        val again = open()
        assertEquals(p.absolutePath, again.library.card("x")!!.imagePath)
        assertEquals(cropped, again.library.card(copy.id)!!.imagePath)
        assertTrue(File(cropped).exists())
    }

    @Test
    fun `discarding a crop of the saved card's own picture keeps that picture and removes the crop`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val x = monster("x", "X", p)
        val repo = repoWith(Library(cards = listOf(x)))
        // 編集画面: 切り抜いてから「破棄して戻る」。ライブラリには開いたときのカードが残る。
        val cropped = repo.cropImage(p.absolutePath, 0f, 0f, 1f, 1f)!!
        repo.releaseImages(editorImagesToRelease(listOf(cropped), kept = x))
        repo.flush()
        assertTrue(p.exists())
        assertFalse("the thrown-away crop is removed", File(cropped).exists())
        assertEquals(p.absolutePath, open().library.card("x")!!.imagePath)
    }

    @Test
    fun `a replaced picture is removed once the saved card is on disk and nothing else uses it`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val x = monster("x", "X", p)
        val repo = repoWith(Library(cards = listOf(x, monster("y", "Y"))))
        // 取り込み → 切り抜き → 保存（取り込んだ絵も、切り抜く前の元の絵も、もう使わない）。
        val picked = picture("picked.jpg", 9, 9).absolutePath
        val cropped = repo.cropImage(picked, 0f, 0f, 1f, 1f)!!
        val saved = x.copy(imagePath = cropped)
        repo.upsertCard(saved)
        repo.releaseImages(editorImagesToRelease(listOf(picked, cropped), kept = saved))
        assertTrue(repo.saved())
        repo.flush()
        assertFalse("the old picture of the saved card", p.exists())
        assertFalse("the picked picture that was cropped", File(picked).exists())
        assertTrue(File(cropped).exists())
        assertEquals(listOf(File(cropped).name), imageDir.list()!!.toList())
    }

    @Test
    fun `a replaced picture stays while the file on disk still names it`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val x = monster("x", "X", p)
        val repo = repoWith(Library(cards = listOf(x)))
        val cropped = repo.cropImage(p.absolutePath, 0f, 0f, 1f, 1f)!!
        val unblock = blockWrites()
        repo.upsertCard(x.copy(imagePath = cropped))
        assertFalse(repo.saved())
        // library.json はまだ元の絵を指している。アプリが落ちても、元の絵で開ける。
        assertTrue(p.exists())
        unblock()
        repo.retrySave()
        assertTrue(repo.saved())
        repo.flush()
        assertFalse(p.exists())
        assertEquals(cropped, open().library.card("x")!!.imagePath)
    }

    @Test
    fun `a deleted card's picture stays while the deletion can be undone`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val repo = repoWith(Library(cards = listOf(monster("x", "X", p), monster("y", "Y"))))
        repo.deleteCard("x")
        assertTrue(repo.saved())
        repo.flush()
        assertTrue(p.exists())
        assertTrue(repo.undo())
        assertTrue(repo.saved())
        repo.flush()
        assertTrue("the card came back with its picture", p.exists())

        // 消して、戻せなくなったら（知らせを閉じた・ほかの変更をした）、使うカードの無い絵は片付く。
        repo.deleteCard("x")
        repo.flush()
        assertTrue(p.exists())
        repo.upsertCard(monster("y", "Y2"))
        assertTrue(repo.saved())
        repo.flush()
        assertFalse(p.exists())
    }

    @Test
    fun `a picture shared by two cards stays while one of them uses it`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 1, 2, 3)
        val repo = repoWith(Library(cards = listOf(monster("x", "X", p))))
        val copy = repo.duplicateCard("x")!!
        repo.deleteCard("x")
        repo.forgetUndo()
        repo.flush()
        assertTrue(p.exists())
        // 複製の絵を外して保存すると、もう誰も使っていない。
        repo.upsertCard(copy.copy(imagePath = null))
        repo.flush()
        assertFalse(p.exists())
    }

    @Test
    fun `a new card thrown away takes its picked picture with it, and a picture in an open draft is left alone`() {
        dir = folder.newFolder()
        val repo = repoWith(Library(cards = listOf(monster("y", "Y"))))
        val picked = picture("picked.jpg", 4, 4).absolutePath
        // 下書きが指している間は、ほかの保存があっても消えない（片付けに回すのは編集画面を閉じるとき）。
        repo.upsertCard(monster("y", "Y2"))
        repo.flush()
        assertTrue(File(picked).exists())
        repo.releaseImages(editorImagesToRelease(listOf(picked), kept = null))
        repo.flush()
        assertFalse(File(picked).exists())
    }

    @Test
    fun `pictures outside the app's picture folder are never deleted`() {
        dir = folder.newFolder()
        val outside = File(folder.newFolder(), "phone.jpg").apply { writeBytes(byteArrayOf(1)) }
        val repo = repoWith(Library(cards = listOf(monster("x", "X", outside), monster("y", "Y"))))
        repo.deleteCard("x")
        repo.forgetUndo()
        repo.releaseImages(listOf(outside.absolutePath))
        repo.upsertCard(monster("y", "Y2"))
        repo.flush()
        assertTrue(outside.exists())
    }

    @Test
    fun `a picture named by an unreadable library file is kept`() {
        dir = folder.newFolder()
        val p = picture("mine.jpg", 1, 2, 3)
        // 読めなかった library.json の写しが、この絵を指している。
        File(dir, "library.broken-20260101-000000.json").writeText("{ \"imagePath\": \"${p.absolutePath}\", 途中で")
        val repo = repoWith(Library(cards = listOf(monster("y", "Y"))))
        repo.releaseImages(listOf(p.absolutePath))
        repo.flush()
        assertTrue(p.exists())
    }

    @Test
    fun `the editor hands over only the pictures the kept card does not use`() {
        val kept = monster("x", "X").copy(imagePath = "/files/images/b.jpg")
        assertEquals(listOf("/files/images/a.jpg"), editorImagesToRelease(listOf("/files/images/a.jpg", "/files/images/b.jpg"), kept))
        assertEquals(listOf("/files/images/a.jpg"), editorImagesToRelease(listOf("/files/images/a.jpg", "/files/images/a.jpg"), null))
        assertEquals(emptyList<String>(), editorImagesToRelease(emptyList(), kept))
        // 一覧は保存状態に入れて戻せる（アプリが裏で終了されても、閉じるときに片付けられる）。
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val list = listOf("/files/images/a.jpg", "/files/images/b c.png")
        assertEquals(list, ImagePathsSaver.restore(with(ImagePathsSaver) { scope.save(list) }!!))
        assertEquals(emptyList<String>(), ImagePathsSaver.restore(with(ImagePathsSaver) { scope.save(emptyList()) }!!))
    }

    // -- 取り込み（r-data-06）---------------------------------------------------

    @Test
    fun `re-importing a card whose picture did not change keeps the picture file it has`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 5, 6, 7)
        val x = monster("x", "X", p)
        val repo = repoWith(Library(cards = listOf(x)))
        val text = repo.exportAll()
        repo.upsertCard(x.copy(atk = 1))   // 手元で攻撃力だけ変えた
        repo.flush()
        val plan = repo.planImport(text).getOrThrow()
        assertEquals(ImportStatus.CONFLICT, plan.cards.single().status)
        assertEquals(listOf("攻撃力が1から0に変わります"), plan.cards.single().differences)
        repo.applyImport(plan)
        assertTrue(repo.saved())
        repo.flush()
        assertEquals(0, repo.library.card("x")!!.atk)
        assertEquals("the card keeps its own file", p.absolutePath, repo.library.card("x")!!.imagePath)
        assertEquals(listOf("p.jpg"), imageDir.list()!!.toList())
        // 戻しても、絵はそのまま。
        assertTrue(repo.undo())
        repo.flush()
        assertEquals(listOf("p.jpg"), imageDir.list()!!.toList())
        assertEquals(1, repo.library.card("x")!!.atk)
    }

    @Test
    fun `keep both still gives the imported copy its own file`() {
        dir = folder.newFolder()
        val p = picture("p.jpg", 5, 6, 7)
        val x = monster("x", "X", p)
        val repo = repoWith(Library(cards = listOf(x)))
        val text = repo.exportAll()
        repo.upsertCard(x.copy(atk = 1))
        val plan = repo.planImport(text).getOrThrow()
        repo.applyImport(plan, ImportChoices(cards = mapOf("x" to ConflictChoice.KEEP_BOTH)))
        repo.flush()
        val copy = repo.library.cards.last()
        assertEquals("X（2）", copy.name)
        assertNotEquals(p.absolutePath, copy.imagePath)
        assertEquals(p.readBytes().toList(), File(copy.imagePath!!).readBytes().toList())
        assertEquals(p.absolutePath, repo.library.card("x")!!.imagePath)
    }

    @Test
    fun `a picture replaced by an import is removed once the import can no longer be undone`() {
        dir = folder.newFolder()
        val old = picture("old.jpg", 9, 9, 9)
        val x = monster("x", "X", old)
        val repo = repoWith(Library(cards = listOf(x, monster("y", "Y"))))
        val file = CardExchange(
            cards = listOf(x.copy(atk = 2000, imagePath = "/other/device/p.jpg")),
            images = mapOf("/other/device/p.jpg" to encodeImage(tinyPng(1, 2, 3)))
        )
        repo.applyImport(repo.planImport(fileJson.encodeToString(CardExchange.serializer(), file)).getOrThrow())
        assertTrue(repo.saved())
        repo.flush()
        val now = repo.library.card("x")!!.imagePath!!
        assertTrue("kept while the import can be undone", old.exists())
        repo.forgetUndo()
        repo.flush()
        assertFalse(old.exists())
        assertEquals(listOf(File(now).name), imageDir.list()!!.toList())
    }
}
