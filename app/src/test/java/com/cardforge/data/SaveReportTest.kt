package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Library
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 保存できなかったことを「済んだ」と知らせない（取り込みの知らせ）。本物のファイルに書いて確かめる。
 */
class SaveReportTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun open(dir: File): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    private fun LibraryRepository.saved() = runBlocking { awaitSaved() }

    /** 次の書き込みで一時ファイルを作れなくする（端末の空きが無いときの代わり）。戻す関数を返す。 */
    private fun blockWrites(dir: File): () -> Unit {
        val tmp = File(dir, "library.json.tmp")
        tmp.mkdirs()
        File(tmp, "x").writeText("x")
        return { tmp.deleteRecursively() }
    }

    private fun onDisk(dir: File): Library =
        Json { ignoreUnknownKeys = true }.decodeFromString(Library.serializer(), File(dir, "library.json").readText())

    @Test
    fun theImportMessageSaysWhenNothingWasSaved() {
        val changed = ImportSummary(addedCards = 1, updatedCards = 0, addedDecks = 0, addedMasterEntries = 0)
        assertEquals(changed.message, changed.reportAfterSave(saved = true))
        assertEquals(
            "取り込みましたが、端末に保存できませんでした（空き容量が足りないなど）。" +
                "このままアプリを閉じると、保存できていない分は消えます。空き容量を空けてから、もう一度取り込んでください。",
            changed.reportAfterSave(saved = false)
        )
        val same = ImportSummary(addedCards = 0, updatedCards = 0, addedDecks = 0, addedMasterEntries = 0, skippedCards = 3)
        assertFalse(same.changedLibrary)
        assertEquals("手元とまったく同じだったので、何も変わりませんでした。", same.reportAfterSave(saved = true))
        assertTrue(same.reportAfterSave(saved = false).startsWith("手元とまったく同じでしたが、前の変更が端末に保存できませんでした"))
        assertTrue(ImportSummary(0, 0, 0, 0, overwrittenDecks = 1).changedLibrary)
        assertTrue(ImportSummary(0, 0, 0, 0, keptBothCards = 1).changedLibrary)
    }

    @Test
    fun importingAgainAfterAFailedWriteReallySavesIt() {
        // 書き出す側: 初期データに1枚足したライブラリ。
        val source = open(folder.newFolder())
        source.upsertCard(CardDef(id = "newcomer", name = "新入り", kind = CardKind.SPELL))
        val text = source.exportAll()

        val dir = folder.newFolder()
        val repo = open(dir)
        assertTrue(repo.saved())
        val unblock = blockWrites(dir)

        val first = repo.applyImport(repo.planImport(text).getOrThrow())
        assertTrue(first.changedLibrary)
        val firstSaved = repo.saved()
        assertFalse("書けなかった", firstSaved)
        assertTrue(repo.saveFailed)
        assertTrue(first.reportAfterSave(firstSaved).startsWith("取り込みましたが、端末に保存できませんでした"))
        assertFalse(onDisk(dir).cards.any { it.id == "newcomer" })

        // 空きができてから、同じファイルをもう一度取り込む: 中身は同じで何も変わらないが、書けなかった分を書き直す。
        unblock()
        val second = repo.applyImport(repo.planImport(text).getOrThrow())
        assertFalse(second.changedLibrary)
        val secondSaved = repo.saved()
        assertTrue("書き直せた", secondSaved)
        assertFalse(repo.saveFailed)
        assertEquals("手元とまったく同じだったので、何も変わりませんでした。", second.reportAfterSave(secondSaved))
        assertTrue(onDisk(dir).cards.any { it.id == "newcomer" })
    }

    @Test
    fun anImportThatChangesNothingDoesNotWriteWhenAllIsSaved() {
        // 自分の書き出しを自分に取り込む: 全部同じ。
        val dir = folder.newFolder()
        val repo = open(dir)
        assertTrue(repo.saved())
        val text = repo.exportAll()
        val stamp = File(dir, "library.json").lastModified()
        val bytes = File(dir, "library.json").readBytes()
        val summary = repo.applyImport(repo.planImport(text).getOrThrow())
        assertTrue(repo.saved())
        assertFalse(summary.changedLibrary)
        assertTrue(bytes.contentEquals(File(dir, "library.json").readBytes()))
        assertEquals(stamp, File(dir, "library.json").lastModified())
    }
}
