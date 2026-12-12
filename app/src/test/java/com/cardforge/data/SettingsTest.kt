package com.cardforge.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 設定（settings.json）が保存され、古い版・新しい版のファイルも読めることを確かめる。 */
class SettingsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun repository(dir: File = folder.root): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    private val settingsFile: File get() = File(folder.root, "settings.json")

    @Test
    fun defaultsAreTheAgreedOnes() {
        val s = repository().settings
        assertTrue(s.soundOn)
        assertEquals(0.7f, s.soundVolume, 0f)
        assertTrue(s.hapticsOn)
        assertEquals(FxSpeed.NORMAL, s.fxSpeed)
        assertTrue(s.confirmEndTurn)
        assertTrue(s.hotseatHandover)
        assertNull(s.lastSetup)
        assertEquals(CardSort.NEWEST, s.cardSort)
        assertFalse(s.cardGrid)
        assertTrue(s.seenHints.isEmpty())
        assertEquals(listOf(1f, 1.6f, 2.5f), FxSpeed.entries.map { it.factor })
    }

    @Test
    fun nothingIsWrittenUntilASettingChanges() {
        val repo = repository()
        repo.updateSettings { it }
        repo.flush()
        assertFalse(settingsFile.exists())
    }

    @Test
    fun changesSurviveARestart() {
        val repo = repository()
        repo.updateSettings {
            it.copy(
                soundOn = false,
                soundVolume = 0.35f,
                hapticsOn = false,
                fxSpeed = FxSpeed.FASTEST,
                confirmEndTurn = false,
                hotseatHandover = false,
                lastSetup = LastSetup(versusAi = false, firstPlayer = null, deckAId = "a", deckBId = "b", nameA = "太郎", nameB = "花子"),
                cardSort = CardSort.ATK,
                cardGrid = true,
                seenHints = setOf("long-press", "tribute")
            )
        }
        repo.flush()
        val again = repository()
        assertEquals(repo.settings, again.settings)
        assertEquals(FxSpeed.FASTEST, again.settings.fxSpeed)
        assertNull(again.settings.lastSetup?.firstPlayer)
        assertEquals("花子", again.settings.lastSetup?.nameB)
    }

    @Test
    fun settingsAreKeptOutOfTheLibraryFile() {
        val repo = repository()
        repo.updateSettings { it.copy(soundOn = false) }
        repo.flush()
        assertFalse(File(folder.root, "library.json").readText().contains("soundOn"))
        assertTrue(settingsFile.readText().contains("soundOn"))
    }

    @Test
    fun aFileFromAnOlderVersionLoadsWithDefaultsForTheRest() {
        // 音の試作のころの形（3項目だけ）。
        settingsFile.writeText("""{"soundOn": false, "soundVolume": 0.8, "hapticsOn": true}""")
        val s = repository().settings
        assertFalse(s.soundOn)
        assertEquals(0.8f, s.soundVolume, 0f)
        assertEquals(FxSpeed.NORMAL, s.fxSpeed)
        assertTrue(s.confirmEndTurn)
    }

    @Test
    fun aFileFromANewerVersionLoadsAndKeepsWhatItKnows() {
        settingsFile.writeText(
            """{"soundOn": false, "fxSpeed": "LUDICROUS", "cardSort": "RARITY", "hapticsOn": null,
               "musicVolume": 0.3, "lastSetup": {"versusAi": false, "handicap": 2000, "nameA": "太郎"},
               "seenHints": ["a"]}"""
        )
        val s = repository().settings
        assertFalse(s.soundOn)
        // 知らない値は既定値に直す。設定全体を捨てない。
        assertEquals(FxSpeed.NORMAL, s.fxSpeed)
        assertEquals(CardSort.NEWEST, s.cardSort)
        assertTrue(s.hapticsOn)
        assertEquals("太郎", s.lastSetup?.nameA)
        assertEquals(false, s.lastSetup?.versusAi)
        assertEquals(setOf("a"), s.seenHints)
    }

    @Test
    fun oneValueOfTheWrongTypeKeepsTheOtherSettings() {
        // 後の版で型を変えた項目など。以前は1つでも型が違うと、全部が初期値に戻った
        // （音と振動を切っていた人の端末で、また鳴り、震えるようになった）。
        settingsFile.writeText(
            """{"soundOn": false, "soundVolume": "loud", "hapticsOn": false, "fxSpeed": 2,
               "seenHints": {"long-press": true}, "cardGrid": true, "cardSort": "ATK",
               "lastSetup": {"versusAi": false, "firstPlayer": "first", "nameA": "太郎", "deckAId": "d1"}}"""
        )
        val s = repository().settings
        assertFalse(s.soundOn)
        assertFalse(s.hapticsOn)
        assertTrue(s.cardGrid)
        assertEquals(CardSort.ATK, s.cardSort)
        // 読めなかった項目だけが既定値。
        assertEquals(0.7f, s.soundVolume, 0f)
        assertEquals(FxSpeed.NORMAL, s.fxSpeed)
        assertTrue(s.seenHints.isEmpty())
        // 入れ子（前回のデュエルの設定）も、読める中身は残る。
        assertEquals(false, s.lastSetup?.versusAi)
        assertEquals("太郎", s.lastSetup?.nameA)
        assertEquals("d1", s.lastSetup?.deckAId)
        assertEquals(0, s.lastSetup?.firstPlayer)
    }

    @Test
    fun aFirstPlayerOutsideTheTwoPlayersFallsBackToTheDefault() {
        settingsFile.writeText("""{"lastSetup": {"firstPlayer": 7, "nameB": "花子"}}""")
        val repo = repository()
        assertEquals(0, repo.settings.lastSetup?.firstPlayer)
        assertEquals("花子", repo.settings.lastSetup?.nameB)
        repo.updateSettings { it.copy(lastSetup = LastSetup(firstPlayer = -1)) }
        assertEquals(0, repo.settings.lastSetup?.firstPlayer)
        // 1 と null（毎回ランダム）はそのまま。
        repo.updateSettings { it.copy(lastSetup = LastSetup(firstPlayer = 1)) }
        assertEquals(1, repo.settings.lastSetup?.firstPlayer)
        repo.updateSettings { it.copy(lastSetup = LastSetup(firstPlayer = null)) }
        assertNotNull(repo.settings.lastSetup)
        assertNull(repo.settings.lastSetup?.firstPlayer)
    }

    @Test
    fun aDocumentThatIsNotAnObjectGivesTheDefaults() {
        for (text in listOf("", "null", "[]", "3", "\"x\"")) {
            settingsFile.writeText(text)
            assertEquals("for '$text'", AppSettings(), repository().settings)
        }
    }

    @Test
    fun aBrokenFileFallsBackToDefaultsWithoutCrashing() {
        settingsFile.writeText("{ this is not json")
        val repo = repository()
        assertEquals(AppSettings(), repo.settings)
        // そのあとの変更は普通に保存できる。
        repo.updateSettings { it.copy(hapticsOn = false) }
        repo.flush()
        assertFalse(repository().settings.hapticsOn)
    }

    @Test
    fun volumeIsKeptInRange() {
        settingsFile.writeText("""{"soundVolume": 7.5}""")
        val repo = repository()
        assertEquals(1f, repo.settings.soundVolume, 0f)
        repo.updateSettings { it.copy(soundVolume = -3f) }
        assertEquals(0f, repo.settings.soundVolume, 0f)
        repo.updateSettings { it.copy(soundVolume = Float.NaN) }
        assertEquals(0.7f, repo.settings.soundVolume, 0f)
    }

    @Test
    fun theLastOfManyQuickChangesIsWhatStaysOnDisk() {
        // 音量のつまみを動かすと、短い間に何度も保存が走る。古い値が最後に書かれてはいけない。
        repeat(40) { round ->
            val dir = folder.newFolder("round$round")
            val repo = repository(dir)
            repeat(25) { i -> repo.updateSettings { it.copy(soundVolume = i / 100f, cardGrid = i % 2 == 0) } }
            repo.updateSettings { it.copy(soundVolume = 0.99f, soundOn = false) }
            repo.flush()
            val onDisk = Json.parseToJsonElement(File(dir, "settings.json").readText()).jsonObject
            assertEquals("round $round", 0.99f, onDisk.getValue("soundVolume").jsonPrimitive.float, 0f)
            assertFalse("round $round", onDisk.getValue("soundOn").jsonPrimitive.boolean)
        }
    }
}
