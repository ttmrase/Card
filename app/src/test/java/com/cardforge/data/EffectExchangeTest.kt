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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/**
 * 保存した効果の書き出しと取り込み（EffectExchange.kt）。形・書き出し・下見の状態・断る文・属性などの突き合わせ・
 * 3つの扱い・元に戻す・古い版と新しい版・よその人の文（挨拶・改行・書き換わった引用符）・全部の書き出し。
 */
class EffectExchangeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private fun repoWith(library: Library, dir: File = folder.newFolder()): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    private val day = LocalDate.of(2026, 12, 23)

    private val dark = NamedEntry("attr-dark", "闇")
    private val light = NamedEntry("attr-light", "光")
    private val dragon = NamedEntry("race-dragon", "ドラゴン族")
    private val araragi = NamedEntry("cat-araragi", "アララギ")
    private val mana = NamedEntry("ctr-mana", "魔力カウンター")
    private val master = MasterData(listOf(dark, light), listOf(dragon), listOf(araragi), listOf(mana))
    private val sheep = CardDef(id = "tok-sheep", name = "羊トークン", kind = CardKind.MONSTER, level = 1, isToken = true)

    /** 闇属性のドラゴン族を1体破壊する効果（属性・種族を指す）。 */
    private val destroyDarkDragon = EffectText(
        clauses = listOf(
            EffectClause(
                actions = listOf(
                    DestroyAction(CardScope(filters = listOf(AttributeFilter(dark.id), RaceFilter(dragon.id))))
                )
            )
        )
    )

    /** 1ターンに1度、2枚ドローする効果（何も指さない）。 */
    private val drawTwo = EffectText(
        limits = listOf(UsageLimit(times = 1)),
        clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2))))
    )

    /** 羊トークンを出し、魔力カウンターを置く効果。 */
    private val sheepAndMana = EffectText(
        clauses = listOf(
            EffectClause(
                actions = listOf(
                    CreateTokenAction(tokenCardId = sheep.id),
                    AddCounterAction(CardScope(), counterId = mana.id)
                )
            )
        )
    )

    private val presets = listOf(
        EffectPreset("p-destroy", "闇竜破壊", destroyDarkDragon),
        EffectPreset("p-draw", "2枚ドロー", drawTwo),
        EffectPreset("p-sheep", "羊と魔力", sheepAndMana)
    )

    private val source = Library(master = master, cards = listOf(sheep), effectPresets = presets)

    private fun plan(library: Library, text: String): EffectImportPlan =
        planEffectImport(library, readEffectFile(text).getOrThrow())

    private fun refusal(text: String): String = readEffectFile(text).exceptionOrNull()!!.let {
        assertTrue(it is ImportReadError)
        it.message!!
    }

    // -- 形 -------------------------------------------------------------------------------------------------

    @Test
    fun `the text is one compact line with a marker, a version and only the referenced entries`() {
        val text = exportEffectsText(source, listOf(presets[0]))
        assertFalse(text.contains('\n'))
        assertFalse(text.contains("  "))
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(EFFECT_FILE_MARK, (root["file"] as JsonPrimitive).content)
        assertEquals(CURRENT_EFFECT_FORMAT.toString(), (root["formatVersion"] as JsonPrimitive).content)
        assertEquals("CardForge", (root["appName"] as JsonPrimitive).content)
        // 指している闇とドラゴン族だけ。光・アララギ・魔力カウンターは入らない。
        val m = root["master"]!!.jsonObject
        assertEquals(setOf("attributes", "races"), m.keys)
        assertEquals("闇", m["attributes"]!!.jsonArray.single().jsonObject["name"]!!.let { (it as JsonPrimitive).content })
        assertNull(root["tokens"])
        // 既定の値は書かない（「1ターンに1度」の scope や、処理の既定の欄）。
        val draw = exportEffectsText(source, listOf(presets[1]))
        assertFalse(draw, draw.contains("\"scope\""))
        assertFalse(draw, draw.contains("\"timing\""))
        assertTrue(draw, draw.length < 220)
        // 印があるので、カードの書き出しファイルとは見分けられる（カードのファイルには "file" が無い）。
        assertFalse(Json.parseToJsonElement(repoWith(source).exportAll()).jsonObject.containsKey("file"))
    }

    @Test
    fun `tokens travel by name and counters as master entries`() {
        val text = exportEffectsText(source, listOf(presets[2]))
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(listOf("羊トークン"), root["tokens"]!!.jsonArray.map { (it.jsonObject["name"] as JsonPrimitive).content })
        assertEquals(setOf("counters"), root["master"]!!.jsonObject.keys)
    }

    @Test
    fun `quote-like and invisible characters in names are written as escapes`() {
        val odd = EffectPreset("p-odd", "“最強”\u00A0ドロー\u3000改\u200B", drawTwo)
        val text = exportEffectsText(source, listOf(odd))
        for (c in listOf('\u201C', '\u201D', '\u00A0', '\u3000', '\u200B')) assertFalse("$c", text.contains(c))
        assertTrue(text.contains("\\u201c"))
        // 読むと元の名前に戻る（目に見えない文字は、よその文から来た名前として除く）。
        val read = readEffectFile(text).getOrThrow().effects.single()
        assertEquals("“最強”\u00A0ドロー\u3000改", read.name)
        assertEquals(drawTwo, read.effect)
    }

    @Test
    fun `suggested file names carry the name or the count and the given date`() {
        assertEquals("cardforge-効果-闇竜破壊-20261223.json", effectExportFileName(listOf(presets[0]), day))
        assertEquals("cardforge-効果-3個-20261223.json", effectExportFileName(presets, day))
        assertEquals(
            "cardforge-効果-a_b_c_-20261223.json",
            effectExportFileName(listOf(presets[0].copy(name = "a/b:c?")), day)
        )
        val repo = repoWith(source)
        val one = repo.exportEffects(listOf("p-draw"), day)
        assertEquals(1, one.count)
        assertEquals("cardforge-効果-2枚ドロー-20261223.json", one.fileName)
        assertEquals(3, repo.exportEffects(date = day).count)
        assertEquals(2, repo.exportEffects(listOf("p-sheep", "p-destroy"), day).count)
        // 選んだものはライブラリの順に書く。
        val two = readEffectFile(repo.exportEffects(listOf("p-sheep", "p-destroy"), day).text).getOrThrow()
        assertEquals(listOf("闇竜破壊", "羊と魔力"), two.effects.map { it.name })
    }

    // -- 往復 -------------------------------------------------------------------------------------------------

    @Test
    fun `export then import into an empty library gives equal effects`() {
        val text = exportEffectsText(source, presets)
        val repo = repoWith(Library())
        val plan = repo.planEffectImport(text).getOrThrow()
        assertTrue(plan.effects.all { it.status == ImportStatus.NEW })
        val result = repo.applyEffectImport(plan)
        assertEquals(3, result.added)
        assertEquals(presets, repo.library.effectPresets)
        // 指していた属性など（闇・ドラゴン族・魔力カウンター）だけが足される。光とアララギは来ない。
        assertEquals(listOf(dark), repo.library.master.attributes)
        assertEquals(listOf(dragon), repo.library.master.races)
        assertEquals(emptyList<NamedEntry>(), repo.library.master.categories)
        assertEquals(listOf(mana), repo.library.master.counters)
        assertEquals("保存した効果を取り込みました：新しい効果3個・新しい属性・種族など3個。", result.message)
    }

    @Test
    fun `importing the same text twice changes nothing the second time`() {
        val repo = repoWith(Library())
        val text = exportEffectsText(source, presets)
        repo.applyEffectImport(repo.planEffectImport(text).getOrThrow())
        val before = repo.library
        val again = repo.planEffectImport(text).getOrThrow()
        assertTrue(again.effects.all { it.status == ImportStatus.SAME })
        assertTrue(again.changesNothing)
        val result = repo.applyEffectImport(again)
        assertSame(before, repo.library)
        assertFalse(result.changedLibrary)
        assertEquals("手元とまったく同じ効果だったので、何も変わりませんでした。", result.message)
    }

    // -- 状態 -------------------------------------------------------------------------------------------------

    @Test
    fun `each incoming effect is new, the same, or the same name with other content`() {
        val local = Library(
            master = master,
            cards = listOf(sheep),
            effectPresets = listOf(
                EffectPreset("mine-1", "ドロー2枚", drawTwo),                         // 中身が同じで名前が違う
                EffectPreset("mine-2", "闇竜破壊", drawTwo)                           // 名前が同じで中身が違う
            )
        )
        val p = plan(local, exportEffectsText(source, presets))
        val (destroy, draw, sheepItem) = p.effects
        assertEquals(ImportStatus.CONFLICT, destroy.status)
        assertEquals("mine-2", destroy.existing!!.id)
        assertEquals("同じ名前の「闇竜破壊」は、中身が違います", destroy.statusText)
        assertEquals(ImportStatus.SAME, draw.status)
        assertEquals("mine-1", draw.existing!!.id)
        assertEquals("同じ中身の効果を「ドロー2枚」という名前で持っています", draw.statusText)
        assertEquals(ImportStatus.NEW, sheepItem.status)
        assertEquals("新しい効果です", sheepItem.statusText)
        assertEquals("新しい効果1個・同じ名前で中身の違う効果1個・同じなので飛ばす効果1個", p.summary)
        assertFalse(p.changesNothing)
    }

    @Test
    fun `names are compared ignoring width and letter case`() {
        val local = Library(effectPresets = listOf(EffectPreset("mine", "ＤＲＡＷ ２", destroyDarkDragon)))
        val incoming = Library(effectPresets = listOf(EffectPreset("theirs", "draw 2", drawTwo)))
        val item = plan(local, exportEffectsText(incoming, incoming.effectPresets)).effects.single()
        assertEquals(ImportStatus.CONFLICT, item.status)
        assertEquals("mine", item.existing!!.id)
    }

    @Test
    fun `an incoming id already used here gets a new id`() {
        val local = Library(effectPresets = listOf(EffectPreset("p-draw", "まったく別", destroyDarkDragon)))
        val item = plan(local, exportEffectsText(source, listOf(presets[1]))).effects.single()
        assertEquals(ImportStatus.NEW, item.status)
        assertNotEquals("p-draw", item.incoming.id)
    }

    // -- 属性などの突き合わせ（カードの取り込みと同じ決まり）-----------------------------------------------------

    @Test
    fun `master entries are matched by name exactly as the card import matches them`() {
        // 手元: 「ＤＡＲＫ」（幅と大小が違う同じ名前）、ID が重なる別の種族。
        val localMaster = MasterData(
            attributes = listOf(NamedEntry("my-dark", "闇")),
            races = listOf(NamedEntry("attr-dark", "戦士族")),
            counters = listOf(NamedEntry("my-mana", "魔力カウンター "))
        )
        val local = Library(master = localMaster)
        val effectsPlan = plan(local, exportEffectsText(source, presets))
        // 同じ属性などを、カードの取り込みに渡したときの突き合わせ。
        val cardFile = ImportFile(master = MasterData(listOf(dark), listOf(dragon), emptyList(), listOf(mana)))
        val cardPlan = planImport(local, cardFile)
        fun shape(list: List<MasterImport>) = list.map { Triple(it.kind, it.incoming, it.existing) to (it.addedAs?.name) }
        assertEquals(shape(cardPlan.master), shape(effectsPlan.master))
        // 闇 → 手元の「闇」、魔力カウンター → 手元の「魔力カウンター 」、ドラゴン族は新しく（ID が重なるので新しい ID で）。
        val destroy = effectsPlan.effects[0].incoming.effect
        val scope = (destroy.clauses[0].actions[0] as DestroyAction).scope
        assertEquals(AttributeFilter("my-dark"), scope.filters[0])
        val newRace = effectsPlan.master.single { it.kind == MasterKind.RACE }.addedAs!!
        assertNotEquals("attr-dark", newRace.id)
        assertEquals(RaceFilter(newRace.id), scope.filters[1])
        val counter = (effectsPlan.effects[2].incoming.effect.clauses[0].actions[1] as AddCounterAction).counterId
        assertEquals("my-mana", counter)
        val repo = repoWith(local)
        repo.applyEffectImport(repo.planEffectImport(exportEffectsText(source, presets)).getOrThrow())
        assertEquals(listOf("戦士族", "ドラゴン族"), repo.library.master.races.map { it.name })
        assertEquals(1, repo.library.master.attributes.size)
        assertEquals(1, repo.library.master.counters.size)
    }

    @Test
    fun `only entries of effects that are really imported are added`() {
        val repo = repoWith(Library())
        val plan = repo.planEffectImport(exportEffectsText(source, presets)).getOrThrow()
        assertEquals(3, plan.master.count { it.addedAs != null })
        // 闇竜破壊だけを取り込む → 闇とドラゴン族だけ。
        val result = repo.applyEffectImport(plan, EffectImportChoices(selected = setOf(0)))
        assertEquals(1, result.added)
        assertEquals(2, result.addedMasterEntries)
        assertEquals(emptyList<NamedEntry>(), repo.library.master.counters)
        assertEquals("新しい効果1個・新しい属性・種族など2個を取り込みます。", plan.outcomeLine(EffectImportChoices(selected = setOf(0))))
        assertEquals("この内容では、何も変わりません。", plan.outcomeLine(EffectImportChoices(selected = emptySet())))
    }

    @Test
    fun `entries that exist nowhere are named in the notes`() {
        // 文の master に無い属性を指す効果（手で書いた文など）。
        val text = """{"file":"cardforge-effects","formatVersion":1,"appName":"x","effects":[{"id":"q","name":"謎",""" +
            """"effect":{"clauses":[{"actions":[{"type":"destroy","scope":{"filters":[{"type":"attribute","attributeId":"nowhere"}]}}]}]}}]}"""
        val p = plan(Library(), text)
        assertTrue(p.notes.toString(), p.notes.any { it.contains("「謎」の効果が、ファイルにも手元にも無い属性を指しています") })
    }

    @Test
    fun `a missing token is reported and a same-named token here is used`() {
        val text = exportEffectsText(source, listOf(presets[2]))
        val none = plan(Library(master = master), text).effects.single()
        assertTrue(none.notes.toString(), none.notes.contains("出すトークン「羊トークン」が手元にありません。カードに足したあと、出すトークンを選び直してください。"))
        assertTrue(none.checks.any { it.blocking && it.text.contains("トークン") })
        val mySheep = CardDef(id = "my-sheep", name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
        val here = plan(Library(master = master, cards = listOf(mySheep)), text).effects.single()
        assertEquals("my-sheep", (here.incoming.effect.clauses[0].actions[0] as CreateTokenAction).tokenCardId)
        assertTrue(here.notes.isEmpty())
        // 同じ ID の別のカードを指すことはしない（どれも指さない ID にする）。
        val other = CardDef(id = "tok-sheep", name = "犬", kind = CardKind.MONSTER)
        val clash = plan(Library(master = master, cards = listOf(other)), text).effects.single()
        val pointed = (clash.incoming.effect.clauses[0].actions[0] as CreateTokenAction).tokenCardId
        assertNotEquals("tok-sheep", pointed)
        assertNull(Library(cards = listOf(other)).card(pointed!!))
    }

    // -- 扱い・元に戻す -----------------------------------------------------------------------------------------

    private val conflictLocal = Library(
        master = master,
        cards = listOf(sheep),
        effectPresets = listOf(EffectPreset("mine-a", "前から", drawTwo), EffectPreset("mine-b", "闇竜破壊", drawTwo))
    )

    @Test
    fun `keep both is the default for a conflict and adds a copy under a free name`() {
        val repo = repoWith(conflictLocal)
        val result = repo.applyEffectImport(repo.planEffectImport(exportEffectsText(source, listOf(presets[0]))).getOrThrow())
        assertEquals(1, result.keptBoth)
        assertEquals(listOf("前から", "闇竜破壊", "闇竜破壊（2）"), repo.library.effectPresets.map { it.name })
        assertEquals(drawTwo, repo.library.effectPresets[1].effect)
        assertEquals("保存した効果を取り込みました：別の名前で足した効果1個。", result.message)
    }

    @Test
    fun `overwrite replaces the local effect in place and keeps its id`() {
        val repo = repoWith(conflictLocal)
        val plan = repo.planEffectImport(exportEffectsText(source, listOf(presets[0]))).getOrThrow()
        val result = repo.applyEffectImport(plan, EffectImportChoices().with(0, ConflictChoice.OVERWRITE))
        assertEquals(1, result.overwritten)
        val replaced = repo.library.effectPresets[1]
        assertEquals("mine-b", replaced.id)
        assertEquals("闇竜破壊", replaced.name)
        assertEquals(plan.effects[0].incoming.effect, replaced.effect)
        assertEquals(2, repo.library.effectPresets.size)
    }

    @Test
    fun `skip leaves everything as it was`() {
        val repo = repoWith(conflictLocal)
        val before = repo.library
        val plan = repo.planEffectImport(exportEffectsText(source, listOf(presets[0]))).getOrThrow()
        val result = repo.applyEffectImport(plan, EffectImportChoices().with(0, ConflictChoice.SKIP))
        assertSame(before, repo.library)
        assertEquals(1, result.skipped)
        assertEquals("何も取り込みませんでした。", result.message)
        assertNull(repo.undoMessage)
    }

    @Test
    fun `the bulk choice applies to every conflict and a single choice can override it`() {
        val local = conflictLocal.copy(effectPresets = conflictLocal.effectPresets + EffectPreset("mine-c", "羊と魔力", drawTwo))
        val repo = repoWith(local)
        val plan = repo.planEffectImport(exportEffectsText(source, presets)).getOrThrow()
        assertEquals(listOf(ImportStatus.CONFLICT, ImportStatus.SAME, ImportStatus.CONFLICT), plan.effects.map { it.status })
        val all = EffectImportChoices().withAllConflicts(ConflictChoice.OVERWRITE)
        assertEquals("上書きする効果2個を取り込みます。", plan.outcomeLine(all))
        val mixed = all.with(2, ConflictChoice.SKIP)
        val result = repo.applyEffectImport(plan, mixed)
        assertEquals(1, result.overwritten)
        assertEquals(2, result.skipped)
        assertEquals(listOf("前から", "闇竜破壊", "羊と魔力"), repo.library.effectPresets.map { it.name })
        assertEquals(drawTwo, repo.library.effectPresets[2].effect)
    }

    @Test
    fun `the same effect under another name can still be kept twice or renamed`() {
        val local = Library(effectPresets = listOf(EffectPreset("mine", "ドロー2枚", drawTwo)))
        val text = exportEffectsText(source, listOf(presets[1]))
        val keep = repoWith(local)
        keep.applyEffectImport(keep.planEffectImport(text).getOrThrow(), EffectImportChoices().with(0, ConflictChoice.KEEP_BOTH))
        assertEquals(listOf("ドロー2枚", "2枚ドロー"), keep.library.effectPresets.map { it.name })
        val rename = repoWith(local)
        val result = rename.applyEffectImport(rename.planEffectImport(text).getOrThrow(), EffectImportChoices().with(0, ConflictChoice.OVERWRITE))
        assertEquals(1, result.overwritten)
        assertEquals(listOf(EffectPreset("mine", "2枚ドロー", drawTwo)), rename.library.effectPresets)
    }

    @Test
    fun `one import is one undo step that restores the library and the file`() {
        val repo = repoWith(conflictLocal)
        repo.flush()
        val file = File(folder.root.listFiles()!!.single { it.isDirectory }, "library.json")
        val bytes = file.readBytes()
        val before = repo.library
        val result = repo.applyEffectImport(repo.planEffectImport(exportEffectsText(source, presets)).getOrThrow())
        assertTrue(result.changedLibrary)
        assertEquals(result.message, repo.undoMessage)
        repo.flush()
        assertTrue(repo.undo())
        assertSame(before, repo.library)
        repo.flush()
        assertTrue(bytes.contentEquals(file.readBytes()))
        assertNull(repo.undoMessage)
    }

    @Test
    fun `a library changed after planning is planned again before applying`() {
        val repo = repoWith(Library(master = master))
        val plan = repo.planEffectImport(exportEffectsText(source, listOf(presets[1]))).getOrThrow()
        assertEquals(ImportStatus.NEW, plan.effects.single().status)
        repo.saveEffectPreset("2枚ドロー", destroyDarkDragon)     // 同じ名前の、別の中身
        val result = repo.applyEffectImport(plan)
        assertEquals(1, result.keptBoth)
        assertEquals(listOf("2枚ドロー", "2枚ドロー（2）"), repo.library.effectPresets.map { it.name })
    }

    // -- 断る文 -------------------------------------------------------------------------------------------------

    @Test
    fun `every refusal says what is wrong in plain words`() {
        val good = exportEffectsText(source, presets)
        assertEquals(EffectImportMessages.EMPTY, refusal(""))
        assertEquals(EffectImportMessages.EMPTY, refusal(" \r\n\u200B\uFEFF"))
        assertEquals(EffectImportMessages.TOO_LARGE, refusal("x".repeat(MAX_EFFECT_IMPORT_CHARS + 1)))
        assertEquals(EffectImportMessages.NO_JSON, refusal("こんにちは。効果を送ります"))
        assertEquals(EffectImportMessages.DAMAGED, refusal(good.take(good.length / 2)))
        assertEquals(EffectImportMessages.DAMAGED, refusal(good.replace("\"effects\":[", "\"effects\":[,")))
        assertEquals(EffectImportMessages.TOO_DEEP, refusal("{\"a\":" + "[".repeat(2000) + "]".repeat(2000) + "}"))
        assertEquals(EffectImportMessages.NOT_OURS, refusal("""{"hello":"world"}"""))
        assertEquals(EffectImportMessages.NOT_OURS, refusal("""{"file":"something-else","effects":[]}"""))
        assertEquals(EffectImportMessages.NO_EFFECTS, refusal("""{"file":"cardforge-effects","formatVersion":1}"""))
        assertEquals(EffectImportMessages.NO_EFFECTS, refusal("""{"file":"cardforge-effects","formatVersion":1,"effects":[]}"""))
        assertEquals(EffectImportMessages.CARD_FILE, refusal(repoWith(Library(master = master)).buildExport(emptyList(), emptyList())))
        val none = refusal("""{"file":"cardforge-effects","formatVersion":2,"effects":[{"name":"未来","effect":{"clauses":[{"actions":[{"type":"timeTravel"}]}]}}]}""")
        assertTrue(none, none.startsWith(EffectImportMessages.NONE_READABLE))
        assertTrue(none, none.contains("「未来」"))
        // 画面の repository からも、例外ではなく失敗として返る。
        val repo = repoWith(Library())
        assertEquals(EffectImportMessages.NOT_OURS, repo.planEffectImport("[1,2,3] {\"x\":1}").exceptionOrNull()!!.message)
    }

    @Test
    fun `a saved-effect text given to the card import says where it belongs`() {
        val repo = repoWith(Library())
        val error = repo.planImport(exportEffectsText(source, presets)).exceptionOrNull()
        assertTrue(error is ImportReadError)
        assertEquals(EFFECT_FILE_IN_CARD_IMPORT, error!!.message)
        assertTrue(repo.importExchange(exportEffectsText(source, presets)).isFailure)
    }

    // -- 版・知らない欄・知らない値 ------------------------------------------------------------------------------

    @Test
    fun `a newer text keeps the effects this version can read and says so`() {
        val text = """{"file":"cardforge-effects","formatVersion":7,"appName":"CardForge","future":{"x":1},"effects":[""" +
            """{"id":"a","name":"読める","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":2}]}]}},""" +
            """{"id":"b","name":"新しい処理","effect":{"clauses":[{"actions":[{"type":"timeTravel","years":3}]}]}},""" +
            """{"id":"c","name":"新しい値","effect":{"clauses":[{"actions":[{"type":"draw","who":"EVERYONE"}]}]}},""" +
            """{"id":"d","name":"新しい欄","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":1,"glow":true}]}]}}]}"""
        val file = readEffectFile(text).getOrThrow()
        assertEquals(7, file.formatVersion)
        assertEquals(listOf("読める", "新しい欄"), file.effects.map { it.name })
        assertTrue(file.notes.contains(EffectImportMessages.NEWER))
        assertTrue(file.notes.toString(), file.notes.any { it.startsWith("この版では読めない効果が2個ありました（「新しい処理」「新しい値」）") })
        assertFalse(file.effects[0].unknownFields)
        assertTrue(file.effects[1].unknownFields)
        val item = planEffectImport(Library(), file).effects[1]
        assertTrue(item.unknownFields)
        assertTrue(item.notes.toString(), item.notes.any { it.startsWith("この版のアプリが知らない指定が入っていたので") })
    }

    @Test
    fun `an old text without version or ids still reads`() {
        val text = """{"file":"cardforge-effects","effects":[{"name":"古い","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":1}]}]}}]}"""
        val file = readEffectFile(text).getOrThrow()
        assertEquals(CURRENT_EFFECT_FORMAT, file.formatVersion)
        assertTrue(file.notes.isEmpty())
        val item = planEffectImport(Library(), file).effects.single()
        assertTrue(item.incoming.id.isNotBlank())
        assertEquals(EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))), item.incoming.effect)
    }

    // -- よその人の文 -------------------------------------------------------------------------------------------

    @Test
    fun `text around the json, CRLF, BOM, wrapped lines and replaced quotes are handled`() {
        val one = exportEffectsText(source, listOf(presets[0]))
        val variants = mapOf(
            "greeting and signature" to "こんにちは！作った効果です {笑}\n$one\n\nよろしく〜 }}",
            "CRLF and BOM" to "\uFEFF$one\r\n",
            "wrapped every 40 chars" to one.chunked(40).joinToString("\r\n"),
            "smart quotes" to one.replace("\"", if (one.length % 2 == 0) "“" else "”").replaceFirst("“", "”"),
            "full-width quotes" to one.replace('"', '＂'),
            "no-break spaces" to one.replace(",", ",\u00A0").replace(":", ":\u3000"),
            "zero-width spaces" to one.replace(",", ",\u200B"),
            "inside a quoted reply" to "> 前のメッセージ\n$one"
        )
        for ((label, text) in variants) {
            val file = readEffectFile(text).getOrElse { throw AssertionError("$label: ${it.message}") }
            assertEquals(label, listOf("闇竜破壊"), file.effects.map { it.name })
            assertEquals(label, destroyDarkDragon, file.effects.single().effect)
        }
        assertTrue(readEffectFile(variants.getValue("smart quotes")).getOrThrow().repaired)
        assertTrue(readEffectFile(variants.getValue("smart quotes")).getOrThrow().notes.contains(EffectImportMessages.REPAIRED))
        assertFalse(readEffectFile(variants.getValue("greeting and signature")).getOrThrow().repaired)
    }

    @Test
    fun `names from strangers are cleaned and cut`() {
        val long = "あ".repeat(500)
        val text = """{"file":"cardforge-effects","effects":[""" +
            """{"name":"$long","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF"}]}]}},""" +
            """{"name":"a\nb\t\u202Ec  d","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":2}]}]}},""" +
            """{"name":"   ","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":3}]}]}},""" +
            """{"effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":4}]}]}}]}"""
        val file = readEffectFile(text).getOrThrow()
        assertEquals(MAX_EFFECT_NAME_LENGTH, file.effects[0].name.length)
        assertTrue(file.effects[0].nameCut)
        assertEquals("a b c d", file.effects[1].name)
        assertEquals(UNNAMED_EFFECT, file.effects[2].name)
        assertEquals(UNNAMED_EFFECT, file.effects[3].name)
        val items = planEffectImport(Library(), file).effects
        assertTrue(items[0].notes.contains("名前が長すぎるので、初めの${MAX_EFFECT_NAME_LENGTH}文字にしました。"))
        // 名前の無い効果が2つ → 取り込むと重ならない名前になる。
        val merged = mergeEffectImport(Library(), planEffectImport(Library(), file)).library
        assertEquals(listOf(UNNAMED_EFFECT, "$UNNAMED_EFFECT（2）"), merged.effectPresets.drop(2).map { it.name })
    }

    @Test
    fun `caps on count, size and nesting drop only what is too much`() {
        fun item(i: Int) = """{"name":"e$i","effect":{"clauses":[{"actions":[{"type":"draw","who":"SELF","count":$i}]}]}}"""
        val many = """{"file":"cardforge-effects","effects":[""" + (1..MAX_EFFECTS_PER_FILE + 5).joinToString(",") { item(it) } + "]}"
        val file = readEffectFile(many).getOrThrow()
        assertEquals(MAX_EFFECTS_PER_FILE, file.effects.size)
        assertTrue(file.notes.toString(), file.notes.any { it.startsWith("効果が多すぎるので、初めの${MAX_EFFECTS_PER_FILE}個だけを読みました（残りの5個") })

        val deepFilter = (1..120).fold("""{"type":"kind","kind":"MONSTER"}""") { inner, _ -> """{"type":"not","filter":$inner}""" }
        val bigName = "x".repeat(MAX_EFFECT_SIZE)
        val text = """{"file":"cardforge-effects","effects":[${item(1)},""" +
            """{"name":"深い","effect":{"clauses":[{"actions":[{"type":"destroy","scope":{"filters":[$deepFilter]}}]}]}},""" +
            """{"name":"大きい","effect":{"clauses":[{"actions":[{"type":"destroy","scope":{"filters":[{"type":"name","text":"$bigName"}]}}]}]}},""" +
            """{"name":"空","effect":{"clauses":[{"actions":[]}]}},${item(1)}]}"""
        val read = readEffectFile(text).getOrThrow()
        assertEquals(listOf("e1"), read.effects.map { it.name })
        assertTrue(read.notes.toString(), read.notes.any { it.startsWith("大きすぎるか、入れ子が深すぎる効果が2個ありました（「深い」「大きい」）") })
        assertTrue(read.notes.toString(), read.notes.any { it.startsWith("処理の無い効果が1個ありました（「空」）") })
        assertTrue(read.notes.contains("同じ効果が重ねて入っていたので、1個分は1つにまとめました。"))
    }

    // -- 確かめ（手で作った効果と同じ）---------------------------------------------------------------------------

    @Test
    fun `the plan carries what validation and appending say about each effect`() {
        // 魔法・罠の「発動時」の効果（モンスターに足すと処理されない）と、効果の欄の問題（0枚ドロー）。
        val onActivate = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        val zero = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 0)))))
        val lib = Library(effectPresets = listOf(EffectPreset("a", "発動時ドロー", onActivate), EffectPreset("b", "0枚", zero)))
        val p = plan(Library(), exportEffectsText(lib, lib.effectPresets))
        val first = p.effects[0]
        val expected = CardDef(id = "x", name = "x", kind = CardKind.MONSTER).issueAfterAppending(onActivate, MasterData(), Library())
        assertNotNull(expected)
        assertEquals(listOf(CardKind.MONSTER), first.appendProblems.map { it.kind })
        assertEquals(expected!!.message, first.appendProblems.single().issue.message)
        assertEquals(listOf(CardKind.SPELL, CardKind.TRAP), first.usableOn)
        assertTrue(first.appendProblems.single().text.startsWith("モンスターのカードには足せません（"))
        val second = p.effects[1]
        val direct = validateCard(CardDef(id = "y", name = "0枚", kind = CardKind.SPELL, effect = zero), MasterData(), Library())
            .filter { it.target !is IssueTarget.Field }
        assertTrue(direct.isNotEmpty())
        assertEquals(direct.map { it.message }.toSet(), second.checks.map { it.issue.message }.toSet())
        assertTrue(second.checks.first().text.isNotBlank())
    }

    // -- 全部の書き出し -----------------------------------------------------------------------------------------

    @Test
    fun `the whole-library export carries the saved effects to a new phone`() {
        val old = repoWith(source.copy(cards = listOf(sheep), decks = listOf(Deck("d", "D"))))
        val text = old.exportAll()
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals("2", (root["formatVersion"] as JsonPrimitive).content)
        assertEquals(3, (root["effectPresets"] as JsonArray).size)
        // 保存した効果だけが使う属性など（闇・ドラゴン族・魔力カウンター）も入る。
        val names = root["master"]!!.jsonObject.values.flatMap { (it as JsonArray).map { e -> (e.jsonObject["name"] as JsonPrimitive).content } }
        assertTrue(names.toString(), names.containsAll(listOf("闇", "ドラゴン族", "魔力カウンター")))
        val phone = repoWith(Library())
        val plan = phone.planImport(text).getOrThrow()
        assertEquals(3, plan.effects.size)
        assertTrue(plan.summary, plan.summary.contains("新しい保存した効果3個"))
        val summary = phone.applyImport(plan)
        assertEquals(3, summary.addedEffects)
        assertTrue(summary.message, summary.message.contains("新しい保存した効果3個"))
        assertEquals(presets, phone.library.effectPresets)
        assertEquals(listOf(sheep), phone.library.cards)
        // 2回目は何も変わらない。
        val again = phone.planImport(text).getOrThrow()
        assertTrue(again.changesNothing)
        // 元に戻すと、保存した効果も消える。
        assertTrue(phone.undo())
        assertTrue(phone.library.effectPresets.isEmpty())
    }

    @Test
    fun `choosing every card and deck in the export dialog carries the saved effects`() {
        val other = CardDef(id = "c-other", name = "ほか", kind = CardKind.SPELL)
        val repo = repoWith(source.copy(cards = listOf(sheep, other), decks = listOf(Deck("d", "D", listOf("c-other")))))
        val lib = repo.library
        // カード一覧の「書き出す内容を選ぶ」で全部を選んだとき（buildExport を全部のカードとデッキで呼ぶ）。
        assertEquals(presets, repo.effectsInExport(lib.cards, lib.decks))
        val all = Json.parseToJsonElement(repo.buildExport(lib.cards, lib.decks)).jsonObject
        assertEquals(3, (all["effectPresets"] as JsonArray).size)
        // 一部だけなら入れない（前と同じファイル）。
        assertEquals(emptyList<EffectPreset>(), repo.effectsInExport(listOf(other), lib.decks))
        assertFalse(Json.parseToJsonElement(repo.buildExport(listOf(other), lib.decks)).jsonObject.containsKey("effectPresets"))
        assertFalse(Json.parseToJsonElement(repo.exportDeck(lib.decks.single())).jsonObject.containsKey("effectPresets"))
        // 入れるものを決めて渡すこともできる。
        val chosen = Json.parseToJsonElement(repo.buildExport(listOf(other), emptyList(), effects = listOf(presets[1]))).jsonObject
        assertEquals(1, (chosen["effectPresets"] as JsonArray).size)
    }

    @Test
    fun `an older app reads a new whole-library export and only drops the saved effects`() {
        val text = repoWith(source).exportAll()
        // 前の版の読み方（知らない欄を読み飛ばす CardExchange）。版は気にしない。
        val oldest = Json { ignoreUnknownKeys = true }.decodeFromString(CardExchange.serializer(), text)
        assertEquals(listOf(sheep), oldest.cards)
        // b6 以降の読み方: 新しい版と言い、カードは取り込む。
        val reader = readImportFile(text).getOrThrow()
        assertEquals(listOf(sheep.id), reader.cards.map { it.id })
        // この版で、版の 3 のファイル（もっと新しい版）を読むと、知らせが出る。
        val newer = readImportFile(text.replace("\"formatVersion\": 2", "\"formatVersion\": 3")).getOrThrow()
        assertTrue(newer.notes.any { it.startsWith("新しい版のアプリで書き出したファイルです") })
        // 保存した効果の無いライブラリの全部の書き出しは、前と同じ版 1 で、欄も増えない。
        val plain = repoWith(source.copy(effectPresets = emptyList())).exportAll()
        val keys = Json.parseToJsonElement(plain).jsonObject.keys
        assertEquals(setOf("formatVersion", "appName", "master", "cards", "decks", "images"), keys)
        assertEquals("1", (Json.parseToJsonElement(plain).jsonObject["formatVersion"] as JsonPrimitive).content)
    }

    @Test
    fun `a full export given to the effect import brings only the saved effects`() {
        val text = repoWith(source).exportAll()
        val file = readEffectFile(text).getOrThrow()
        assertTrue(file.fromCardFile)
        assertTrue(file.notes.contains(EffectImportMessages.FROM_CARD_FILE))
        val repo = repoWith(Library())
        val result = repo.applyEffectImport(planEffectImport(repo.library, file))
        assertEquals(3, result.added)
        assertEquals(presets, repo.library.effectPresets)
        assertTrue(repo.library.cards.isEmpty())
        // 光とアララギ（どの効果も指さない）は足さない。
        assertEquals(listOf(dark), repo.library.master.attributes)
        assertTrue(repo.library.master.categories.isEmpty())
    }

    @Test
    fun `a card import file without saved effects still behaves as before`() {
        val repo = repoWith(Library(master = master))
        val text = repo.buildExport(listOf(sheep), emptyList())
        val plan = repo.planImport(text).getOrThrow()
        assertTrue(plan.effects.isEmpty())
        assertEquals(1, readImportFile(text).getOrThrow().formatVersion)
        val summary = repo.applyImport(plan)
        assertEquals(0, summary.addedEffects)
        assertEquals("取り込みました：新しいカード1枚。", summary.message)
    }

    @Test
    fun `saved effects in a card import follow the effect choices`() {
        val text = repoWith(source).exportAll()
        val repo = repoWith(conflictLocal)
        val plan = repo.planImport(text).getOrThrow()
        assertEquals(ImportStatus.CONFLICT, plan.effects[0].status)
        val outcome = plan.outcome(ImportChoices(effects = EffectImportChoices().with(0, ConflictChoice.OVERWRITE)))
        assertTrue(outcome.line, outcome.line.contains("上書きする保存した効果1個"))
        val summary = repo.applyImport(plan, ImportChoices(effects = EffectImportChoices(selected = setOf(1, 2))))
        assertEquals(1, summary.addedEffects)    // 2枚ドロー は「前から」と同じ中身なので飛ばす。羊と魔力 は新しい。
        assertEquals(listOf("前から", "闇竜破壊", "羊と魔力"), repo.library.effectPresets.map { it.name })
    }

    @Test
    fun `the result sentence tells when the library could not be saved`() {
        val result = EffectImportResult(added = 1)
        assertEquals(result.message, result.reportAfterSave(true))
        assertTrue(result.reportAfterSave(false).startsWith("取り込みましたが、端末に保存できませんでした"))
        assertTrue(EffectImportResult(skipped = 1).reportAfterSave(false).startsWith("何も変わりませんでしたが、前の変更が"))
    }

    @Test
    fun `reading a file stream stops at the cap with the effect sentence`() {
        val big = java.io.ByteArrayInputStream(ByteArray(1024 + 1) { 'a'.code.toByte() })
        val error = readImportText(big, maxBytes = 1024, tooLarge = EffectImportMessages.TOO_LARGE).exceptionOrNull()
        assertEquals(EffectImportMessages.TOO_LARGE, error!!.message)
    }

    @Test
    fun `the preview text is rendered with the names after the import`() {
        val p = plan(Library(), exportEffectsText(source, listOf(presets[0])))
        val text = p.render(p.effects.single(), CardKind.SPELL)
        assertTrue(text, text.contains("闇属性"))
        assertTrue(text, text.contains("ドラゴン族"))
        assertTrue(JsonObject(emptyMap()).isEmpty())
    }
}
