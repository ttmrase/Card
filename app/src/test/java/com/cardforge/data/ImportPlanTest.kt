package com.cardforge.data

import com.cardforge.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 取り込みの下見と、扱いを選んでの取り込み（lib-19 の中身の部分）。
 * 壊れたファイル・新しい版のファイル・空のファイル・同じファイルの2回目を含む。
 */
class ImportPlanTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private fun repoWith(library: Library, dir: File = folder.newFolder()): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    private fun exchangeText(exchange: CardExchange) = fileJson.encodeToString(CardExchange.serializer(), exchange)

    private val dark = NamedEntry("attr-dark", "闇")
    private val dragon = NamedEntry("race-dragon", "ドラゴン族")
    private val araragi = NamedEntry("cat-araragi", "アララギ")
    private val master = MasterData(attributes = listOf(dark), races = listOf(dragon), categories = listOf(araragi))

    private fun monster(id: String, name: String, atk: Int = 1500) = CardDef(
        id = id, name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000,
        attributeId = dark.id, raceId = dragon.id
    )

    // -- 読めないファイル -------------------------------------------------------

    @Test
    fun `an empty file is refused in plain words`() {
        for (text in listOf("", "   \n", "﻿")) {
            val error = readImportFile(text).exceptionOrNull()
            assertTrue(error is ImportReadError)
            assertEquals("ファイルが空です。", error!!.message)
        }
    }

    @Test
    fun `a corrupt file is refused and nothing is written`() {
        val repo = repoWith(Library(master = master, cards = listOf(monster("a", "A"))))
        repo.flush()
        val file = File(folder.root.listFiles()!!.single { it.isDirectory }, "library.json")
        val before = file.readBytes()
        val good = exchangeText(CardExchange(cards = listOf(monster("b", "B"))))
        for (text in listOf(good.take(good.length / 2), "これは JSON ではない", "[1, 2, 3]", """{"hello": 1}""")) {
            val result = repo.planImport(text)
            assertTrue(text, result.isFailure)
            assertEquals(
                "このファイルは読み込めませんでした。壊れているか、カードの書き出しファイルではありません。",
                result.exceptionOrNull()!!.message
            )
            assertTrue(repo.importExchange(text).isFailure)
        }
        repo.flush()
        assertEquals(listOf("A"), repo.library.cards.map { it.name })
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `a file from a newer version keeps what this version can read`() {
        val readable = fileJson.encodeToJsonElement(CardDef.serializer(), monster("new-1", "読めるカード")).jsonObject
        // 後の版で増えた欄（知らない欄は読み飛ばす）。
        val withExtraField = JsonObject(readable + ("sparkle" to JsonPrimitive(true)))
        // 後の版で増えた効果の種類と、カードの種類。
        val futureAction = JsonObject(
            fileJson.encodeToJsonElement(CardDef.serializer(), monster("new-2", "未来の効果")).jsonObject +
                ("effect" to Json.parseToJsonElement("""{"clauses":[{"actions":[{"type":"teleport","far":true}]}]}"""))
        )
        val futureKind = JsonObject(
            fileJson.encodeToJsonElement(CardDef.serializer(), monster("new-3", "未来の種類")).jsonObject +
                ("kind" to JsonPrimitive("RUNE"))
        )
        val text = JsonObject(
            mapOf(
                "formatVersion" to JsonPrimitive(3),
                "appName" to JsonPrimitive("CardForge"),
                "somethingNew" to JsonObject(mapOf("x" to JsonPrimitive(1))),
                "master" to JsonObject(
                    mapOf(
                        "attributes" to JsonArray(listOf(Json.parseToJsonElement("""{"id":"attr-dark","name":"闇","color":"#000"}"""))),
                        "planets" to JsonArray(emptyList())
                    )
                ),
                "cards" to JsonArray(listOf(withExtraField, futureAction, futureKind)),
                "decks" to JsonArray(listOf(fileJson.encodeToJsonElement(Deck.serializer(), Deck("d", "未来のデッキ", listOf("new-1", "new-2", "new-3"))))),
                "images" to JsonObject(emptyMap())
            )
        ).toString()

        val file = readImportFile(text).getOrThrow()
        assertEquals(3, file.formatVersion)
        assertEquals(listOf("読めるカード"), file.cards.map { it.name })
        assertEquals(listOf(dark), file.master.attributes)
        assertEquals(
            listOf(
                "新しい版のアプリで書き出したファイルです。この版で読めるところだけを取り込みます。",
                "この版では読めないカードが2枚ありました（「未来の効果」「未来の種類」）。それ以外を取り込みます。"
            ),
            file.notes
        )
        val plan = planImport(Library(master = master), file)
        assertEquals(2, plan.decks.single().missingCards)
        assertTrue(plan.notes.contains("デッキ「未来のデッキ」の2枚は、ファイルにも手元にも無いカードなので入りません。"))
        val merged = mergeImport(Library(master = master), plan).library
        assertEquals(listOf("new-1"), merged.decks.single().cardIds)
    }

    @Test
    fun `a file with nothing in it imports nothing`() {
        val text = exchangeText(CardExchange())
        val repo = repoWith(Library(master = master, cards = listOf(monster("a", "A"))))
        val before = repo.library
        val plan = repo.planImport(text).getOrThrow()
        assertEquals("取り込めるものがありません。", plan.summary)
        assertTrue(plan.changesNothing)
        val summary = repo.applyImport(plan)
        assertEquals("手元とまったく同じだったので、何も変わりませんでした。", summary.message)
        assertSame(before, repo.library)
    }

    // -- 同じファイルを2回 ------------------------------------------------------

    @Test
    fun `the same file imported twice changes nothing the second time`() {
        val pictures = folder.newFolder("pictures")
        val art = File(pictures, "a.jpg").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        val source = repoWith(
            Library(
                master = master,
                cards = listOf(monster("a", "A").copy(imagePath = art.absolutePath), monster("b", "B")),
                decks = listOf(Deck("deck", "デッキ", listOf("a", "a", "b")))
            )
        )
        val text = source.buildExport(source.library.cards, source.library.decks)

        val targetDir = folder.newFolder("target")
        val target = repoWith(Library(master = MasterData(attributes = listOf(NamedEntry("x", "闇")))), targetDir)
        val first = target.planImport(text).getOrThrow()
        // 書き出すのはカードが使う属性・種族だけ。「闇」は手元のものを使い、「ドラゴン族」を足す。
        assertEquals("新しいカード2枚・新しいデッキ1個・新しい属性・種族など1個", first.summary)
        assertEquals("取り込みました：新しいカード2枚・新しいデッキ1個・新しい属性・種族など1個。", target.applyImport(first).message)
        target.flush()
        val afterFirst = target.library
        val savedFirst = File(targetDir, "library.json").readBytes()
        val imagesFirst = File(targetDir, "images").list()!!.toSet()
        assertEquals(1, imagesFirst.size)
        // 手元の「闇」を使い、新しく作らない。
        assertEquals("x", afterFirst.card("a")!!.attributeId)

        val second = target.planImport(text).getOrThrow()
        assertTrue(second.changesNothing)
        assertEquals("同じなので飛ばすカード2枚・同じなので飛ばすデッキ1個", second.summary)
        assertEquals("手元とまったく同じだったので、何も変わりませんでした。", target.applyImport(second).message)
        target.flush()
        assertSame(afterFirst, target.library)
        assertArrayEquals(savedFirst, File(targetDir, "library.json").readBytes())
        assertEquals(imagesFirst, File(targetDir, "images").list()!!.toSet())
        // 前の版の呼び方（importSelection）でも同じ。
        target.importSelection(target.parseExchange(text).getOrThrow(), null, null)
        assertSame(afterFirst, target.library)
    }

    // -- 上書き ---------------------------------------------------------------

    @Test
    fun `an overwrite says in words what would change`() {
        val mine = monster("a", "炎の竜", atk = 1800).copy(categoryIds = listOf(araragi.id), flavor = "手元で書いた")
        val theirs = monster("a", "闇の竜", atk = 1500)
        val library = Library(master = master, cards = listOf(mine))
        val plan = planImport(library, ImportFile(master = master, cards = listOf(theirs)))
        val item = plan.cards.single()
        assertEquals(ImportStatus.CONFLICT, item.status)
        assertEquals(
            listOf(
                "名前が「炎の竜」から「闇の竜」に変わります",
                "攻撃力が1800から1500に変わります",
                "カテゴリが「アララギ」からなしに変わります",
                "フレーバーテキストが変わります"
            ),
            item.differences
        )
        assertEquals("上書きになるカード1枚", plan.summary)
    }

    @Test
    fun `an image that differs counts as a change, an equal one does not`() {
        val pictures = folder.newFolder("pics")
        val local = File(pictures, "here.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val card = monster("a", "A").copy(imagePath = local.absolutePath)
        val library = Library(master = master, cards = listOf(card))
        fun planWith(bytes: ByteArray) = planImport(
            library,
            ImportFile(master = master, cards = listOf(card.copy(imagePath = "/other/device.jpg")), images = mapOf("/other/device.jpg" to encodeImage(bytes))),
            localImage = { File(it).readBytes() }
        ).cards.single()
        assertEquals(ImportStatus.SAME, planWith(byteArrayOf(1, 2, 3)).status)
        val changed = planWith(byteArrayOf(9, 9))
        assertEquals(ImportStatus.CONFLICT, changed.status)
        assertEquals(listOf("イラストが変わります"), changed.differences)
    }

    @Test
    fun `skip, overwrite and keep both each do what they say`() {
        val a = monster("a", "A")
        val b = monster("b", "B")
        val c = monster("c", "C")
        val local = Library(master = master, cards = listOf(a, b, c), decks = listOf(Deck("deck", "デッキ", listOf("a"))))
        val file = ImportFile(
            master = master,
            cards = listOf(a.copy(atk = 1), b.copy(atk = 2), c.copy(atk = 3)),
            decks = listOf(Deck("deck", "デッキ", listOf("a", "b", "c")), Deck("deck2", "新デッキ", listOf("c", "c")))
        )
        val plan = planImport(local, file)
        assertEquals(listOf(ImportStatus.CONFLICT, ImportStatus.CONFLICT, ImportStatus.CONFLICT), plan.cards.map { it.status })
        assertEquals(listOf("中身が変わります（いま1枚 → 取り込むと3枚）"), plan.decks.first().differences)

        val result = mergeImport(
            local, plan,
            ImportChoices(
                cards = mapOf("a" to ConflictChoice.SKIP, "b" to ConflictChoice.OVERWRITE, "c" to ConflictChoice.KEEP_BOTH),
                decks = mapOf("deck" to ConflictChoice.KEEP_BOTH)
            )
        )
        val lib = result.library
        assertEquals(listOf("A", "B", "C", "C（2）"), lib.cards.map { it.name })
        assertEquals(1500, lib.card("a")!!.atk)         // 飛ばした
        assertEquals(2, lib.card("b")!!.atk)            // 同じ位置で上書き
        assertEquals(1500, lib.card("c")!!.atk)         // 手元のものは残る
        val copy = lib.cards.last()
        assertNotEquals("c", copy.id)
        assertEquals(3, copy.atk)
        // デッキは両方残す: 手元のデッキはそのまま、取り込んだデッキは、取り込んだ方の C を指す。
        assertEquals(listOf("デッキ", "デッキ（2）", "新デッキ"), lib.decks.map { it.name })
        assertEquals(listOf("a"), lib.decks[0].cardIds)
        assertEquals(listOf("a", "b", copy.id), lib.decks[1].cardIds)
        assertEquals(listOf(copy.id, copy.id), lib.decks[2].cardIds)
        assertEquals(1, result.summary.updatedCards)
        assertEquals(1, result.summary.keptBothCards)
        assertEquals(1, result.summary.skippedCards)
        assertEquals("取り込みました：上書きしたカード1枚・別の名前で足したカード1枚・新しいデッキ2個。", result.summary.message)
    }

    @Test
    fun `a kept-both card summons the kept-both copy of its token`() {
        val token = CardDef(id = "t", name = "トークン", kind = CardKind.MONSTER, isToken = true)
        val maker = CardDef(
            id = "m", name = "呼び手", kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction(tokenCardId = "t")))))
        )
        val local = Library(cards = listOf(token, maker))
        val file = ImportFile(cards = listOf(token.copy(level = 2), maker.copy(flavor = "別物")))
        val lib = mergeImport(local, planImport(local, file), ImportChoices(conflictDefault = ConflictChoice.KEEP_BOTH)).library
        val tokenCopy = lib.cards.single { it.name == "トークン（2）" }
        val makerCopy = lib.cards.single { it.name == "呼び手（2）" }
        assertEquals(setOf(tokenCopy.id), CardReferences.of(makerCopy).cards)
        // 手元のものは手元のトークンを出すまま。
        assertEquals(setOf("t"), CardReferences.of(lib.card("m")!!).cards)
    }

    @Test
    fun `master entries map by name ignoring width, case and outer spaces, and never reuse a taken id`() {
        val light = NamedEntry("attr-light", "Light")
        val local = Library(master = MasterData(attributes = listOf(dark, light), races = listOf(dragon)))
        val fileMaster = MasterData(
            attributes = listOf(NamedEntry("f-dark", "闇"), NamedEntry("f-light", "ＬＩＧＨＴ　")),
            // ID は手元の「ドラゴン族」と同じだが、名前が違う（別の端末で同じ初期データから作った、など）。
            races = listOf(NamedEntry(dragon.id, "新しい種族"))
        )
        val card = CardDef(
            id = "x", name = "X", kind = CardKind.MONSTER, attributeId = "f-light", raceId = dragon.id,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
                DestroyAction(CardScope(filters = listOf(AttributeFilter("f-dark"), RaceFilter(dragon.id))))
            ))))
        )
        val plan = planImport(local, ImportFile(master = fileMaster, cards = listOf(card)))
        assertEquals(
            listOf(
                "属性「闇」は、手元の「闇」を使います",
                "属性「ＬＩＧＨＴ　」は、名前の同じ手元の「Light」を使います",
                "種族「新しい種族」を新しく足します"
            ),
            plan.master.map { it.text }
        )
        val newRace = plan.master.last().addedAs!!
        assertNotEquals(dragon.id, newRace.id)
        val imported = mergeImport(local, plan).library
        assertEquals(listOf(dragon, newRace), imported.master.races)
        val x = imported.card("x")!!
        assertEquals(light.id, x.attributeId)
        assertEquals(newRace.id, x.raceId)
        assertEquals(
            listOf(AttributeFilter(dark.id), RaceFilter(newRace.id)),
            (x.effect!!.clauses.single().actions.single() as DestroyAction).scope.filters
        )
    }

    @Test
    fun `a missing token is pointed out before importing`() {
        val maker = CardDef(
            id = "m", name = "呼び手", kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction(tokenCardId = "gone")))))
        )
        val plan = planImport(Library(), ImportFile(cards = listOf(maker)))
        assertEquals(
            listOf("「呼び手」が出すトークンが、ファイルにも手元にもありません（その効果ではトークンを出せません）。"),
            plan.notes
        )
    }

    @Test
    fun `only the chosen cards and decks are imported`() {
        val repo = repoWith(Library(master = master))
        val text = exchangeText(
            CardExchange(master = master, cards = listOf(monster("a", "A"), monster("b", "B")), decks = listOf(Deck("d", "D", listOf("a", "b"))))
        )
        val summary = repo.importSelection(repo.parseExchange(text).getOrThrow(), setOf("a"), setOf("d"))
        assertEquals(1, summary.addedCards)
        assertEquals(listOf("A"), repo.library.cards.map { it.name })
        // 取り込まなかったカードは、デッキから外れる（以前と同じ）。
        assertEquals(listOf("a"), repo.library.decks.single().cardIds)
    }

    @Test
    fun `a file written by this version still opens in the older reader`() {
        val repo = repoWith(Library(master = master, cards = listOf(monster("a", "A")), decks = listOf(Deck("d", "D", listOf("a")))))
        val text = repo.buildExport(repo.library.cards, repo.library.decks)
        // 前の版の読み方: CardExchange をそのまま、知らない欄は読み飛ばして読む。
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(CardExchange.serializer(), text)
        assertEquals(1, old.formatVersion)
        assertEquals(listOf("A"), old.cards.map { it.name })
        assertEquals(
            setOf("formatVersion", "appName", "master", "cards", "decks", "images"),
            Json.parseToJsonElement(text).jsonObject.keys
        )
    }

    @Test
    fun `an old-style card in a file is converted like on load`() {
        val legacy = """{"cards":[{"id":"old","name":"古いカード","kind":"MONSTER",
            "continuous":[{"type":"statBuff","stat":"ATK","amount":300}]}]}"""
        val card = readImportFile(legacy).getOrThrow().cards.single()
        assertTrue(card.continuous.isEmpty())
        assertEquals(ActivationMode.CONTINUOUS, card.effect!!.clauses.single().mode)
        assertNull(readImportFile(legacy).getOrThrow().notes.firstOrNull())
        assertFalse(card.effect!!.isEmpty)
    }

    // -- 下見と取り込みが同じことを言う（r-data-04）-----------------------------------

    @Test
    fun `a file whose only news is an unused attribute does not claim to change nothing`() {
        val repo = repoWith(Library(master = master, cards = listOf(monster("a", "A"))))
        // 同じカードと、どのカードも使っていない属性「風」（library.json そのものや、手で書いたファイル）。
        val file = CardExchange(
            master = master.copy(attributes = listOf(dark, NamedEntry("attr-wind", "風"))),
            cards = listOf(monster("a", "A"))
        )
        val plan = repo.planImport(exchangeText(file)).getOrThrow()
        assertFalse("apply adds 風, so the plan must not say nothing changes", plan.changesNothing)
        assertEquals("同じなので飛ばすカード1枚・新しい属性・種族など1個", plan.summary)
        val before = repo.library
        val summary = repo.applyImport(plan)
        assertTrue(repo.library !== before)
        assertEquals(listOf("闇", "風"), repo.library.master.attributes.map { it.name })
        assertEquals("取り込みました：新しい属性・種族など1個。", summary.message)
    }

    @Test
    fun `changesNothing is true exactly when importing everything leaves the library as it is`() {
        val local = Library(master = master, cards = listOf(monster("a", "A"), monster("b", "B")), decks = listOf(Deck("d", "D", listOf("a", "b"))))
        val files = listOf(
            ImportFile(master = master, cards = local.cards, decks = local.decks),                          // まったく同じ
            ImportFile(master = master, cards = listOf(monster("a", "A"))),                                 // 一部だけ、同じ
            ImportFile(master = MasterData(attributes = listOf(NamedEntry("x", "ＬＩＧＨＴ")))),             // 属性だけ（新しい）
            ImportFile(master = MasterData(attributes = listOf(NamedEntry("x", "闇")))),                     // 属性だけ（手元にある）
            ImportFile(master = master, cards = listOf(monster("a", "A", atk = 1))),                        // 上書き
            ImportFile(master = master, cards = listOf(monster("c", "C"))),                                 // 新しいカード
            ImportFile(master = master, decks = listOf(Deck("d", "D", listOf("b", "a")))),                  // デッキの並びだけ
            ImportFile(master = master.copy(counters = listOf(NamedEntry("k", "魔力"))), cards = local.cards) // 使っていないカウンター
        )
        files.forEachIndexed { i, file ->
            val plan = planImport(local, file)
            val unchanged = mergeImport(local, plan).library === local
            assertEquals("file $i: ${plan.summary}", unchanged, plan.changesNothing)
        }
    }
}
