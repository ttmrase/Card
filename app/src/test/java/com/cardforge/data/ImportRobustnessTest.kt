package com.cardforge.data

import com.cardforge.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * 取り込みの丈夫さ（b8 項目4）。壊れたファイル・形の違うファイル・深い入れ子・大きなファイル・1万枚・
 * ファイルの中で重なった ID・自分を出すトークン・ファイルに無いカードへの参照・絵でない絵・大きすぎる絵。
 *
 * どの入力でも: 読む（readImportFile）・下見（planImport）・取り込み（mergeImport / applyImport）が例外を外へ投げない、
 * 取り込みの一部だけを書かない（失敗したら何も変えず、書いた絵も消す）、時間と記憶が入力の大きさで抑えられる、
 * 下見と取り込みの結果が食い違わない。本物の書き出しファイルを種つきの乱数で壊して確かめる。
 */
class ImportRobustnessTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }
    private val libraryJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun repoWith(library: Library, dir: File = folder.newFolder()): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private fun LibraryRepository.flush() = runBlocking { awaitWrites() }

    /** PNG の頭を持つ小さな絵（中身は読めなくてよい。端末の無いテストでは絵として描かない）。 */
    private fun png(seed: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) +
            ByteArray(64) { (it * 31 + seed).toByte() }

    private val sheep = CardDef(id = "tok-sheep", name = "羊トークン", kind = CardKind.MONSTER, isToken = true, level = 1)

    /** 書き出す元のライブラリ: 初期データ＋トークンとそれを出すカード、絵の付いたカード。 */
    private fun sourceRepo(): LibraryRepository {
        val seed = DefaultData.seed()
        val maker = CardDef(
            id = "card-shepherd", name = "羊飼い", kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(CreateTokenAction(sheep.id, count = 2)))))
        )
        val repo = repoWith(seed.copy(cards = seed.cards + sheep + maker, decks = seed.decks))
        // 3枚に絵を付ける（本物の書き出しと同じく、絵は Base64 でファイルに入る）。
        val dir = File(folder.root, "pictures").apply { mkdirs() }
        repo.library.cards.take(3).forEachIndexed { i, card ->
            val file = File(dir, "p$i.png").apply { writeBytes(png(i)) }
            repo.upsertCard(card.copy(imagePath = file.absolutePath))
        }
        repo.flush()
        return repo
    }

    private val exportText: String by lazy { sourceRepo().exportAll() }

    // ---- 取り込みの結果が守るべきこと -----------------------------------------

    /** 取り込んだ後のライブラリと、下見との食い違い。無ければ空。 */
    private fun problems(library: Library, plan: ImportPlan, choices: ImportChoices, merged: ImportMerge, written: Map<String, String>): List<String> {
        val out = mutableListOf<String>()
        val result = merged.library
        val ids = result.cards.map { it.id }
        if (ids.size != ids.toSet().size) out += "カードの ID が重なった"
        if (result.decks.map { it.id }.let { it.size != it.toSet().size }) out += "デッキの ID が重なった"
        MasterKind.entries.forEach { kind ->
            val list = result.master.entries(kind).map { it.id }
            if (list.size != list.toSet().size) out += "${kind.label}の ID が重なった"
        }
        val known = ids.toSet()
        result.decks.filter { it !in library.decks }.forEach { deck ->
            if (!deck.cardIds.all { it in known }) out += "取り込んだデッキ「${deck.name}」に、無いカードが入っている"
        }
        // 手元のカードは、そのままか、上書きされたかのどちらか。
        library.cards.forEach { local ->
            val now = result.card(local.id)
            if (now == null) out += "手元のカード「${local.name}」が消えた"
        }
        // 数が下見と合う。
        val selected = plan.cards.filter { choices.cardSelected(it.incoming.id) }
        val expectAdded = selected.count { it.status == ImportStatus.NEW }
        val conflicts = selected.filter { it.status == ImportStatus.CONFLICT }
        val expectOverwrite = conflicts.count { choices.forCard(it.incoming.id) == ConflictChoice.OVERWRITE }
        val expectBoth = conflicts.count { choices.forCard(it.incoming.id) == ConflictChoice.KEEP_BOTH }
        val expectSkip = selected.count { it.status == ImportStatus.SAME } + conflicts.count { choices.forCard(it.incoming.id) == ConflictChoice.SKIP }
        val s = merged.summary
        if (s.failure == null) {
            if (s.addedCards != expectAdded) out += "新しいカードの数 ${s.addedCards} ≠ 下見 $expectAdded"
            if (s.updatedCards != expectOverwrite) out += "上書きの数 ${s.updatedCards} ≠ 下見 $expectOverwrite"
            if (s.keptBothCards != expectBoth) out += "両方残すの数 ${s.keptBothCards} ≠ 下見 $expectBoth"
            if (s.skippedCards != expectSkip) out += "飛ばすの数 ${s.skippedCards} ≠ 下見 $expectSkip"
            if (s.addedMasterEntries != plan.master.count { it.addedAs != null }) out += "足す属性などの数が下見と違う"
            val unchanged = result === library
            if (result.cards.size != library.cards.size + expectAdded + expectBoth) out += "カードの枚数が合わない"
            if (choices == ImportChoices() && plan.changesNothing != unchanged) out += "changesNothing=${plan.changesNothing} だが取り込むと変わる=${!unchanged}"
            // 新しいカードは、ファイルのカードそのもの（絵の場所だけ手元の場所）。
            selected.filter { it.status == ImportStatus.NEW }.forEach { item ->
                val card = result.card(item.incoming.id)
                if (card == null) out += "新しいカード「${item.incoming.name}」が無い"
                else if (card.copy(imagePath = null) != item.incoming.copy(imagePath = null)) out += "新しいカード「${item.incoming.name}」の中身が下見と違う"
            }
        } else if (result !== library) out += "失敗したのにライブラリが変わった"
        // 絵: カードが指す絵は、手元にあったものか、この取り込みで書いたもの。書いて使わなかったものは消す一覧にある。
        val localPaths = library.cards.mapNotNull { it.imagePath }.toSet()
        result.cards.mapNotNull { it.imagePath }.forEach { path ->
            if (path !in localPaths && path !in written.values) out += "どこにも無い絵を指している: $path"
        }
        val used = result.cards.mapNotNull { it.imagePath }.toSet()
        if ((written.values.toSet() - used) != merged.unusedImages.toSet()) out += "使わなかった絵の一覧が合わない"
        // 保存して読み直せる。
        val text = libraryJson.encodeToString(Library.serializer(), result)
        if (libraryJson.decodeFromString(Library.serializer(), text) != result) out += "保存して読み直すと変わる"
        return out
    }

    /** 書き出しファイルの文 [text] を [library] に取り込む（端末の書き込みは、鍵 → 場所の表で真似る）。 */
    private fun importInto(library: Library, text: String, choices: ImportChoices, label: String): List<String> {
        val read = try {
            readImportFile(text)
        } catch (t: Throwable) {
            return listOf("$label: 読むところで例外: $t")
        }
        val file = read.getOrNull() ?: return emptyList() // 読めないファイルは、読めないと答えれば十分
        return try {
            val plan = planImport(library, file)
            plan.summary
            plan.notes
            val written = plan.imageKeysToWrite(choices).filter { plan.file.imageBytes(it) != null }.associateWith { "/written/$it" }
            val merged = mergeImport(library, plan, choices, written)
            problems(library, plan, choices, merged, written).map { "$label: $it" }
        } catch (t: Throwable) {
            listOf("$label: 下見か取り込みで例外: $t")
        }
    }

    private fun randomChoices(r: Random, file: ImportFile?): ImportChoices {
        if (file == null || r.nextInt(3) == 0) return ImportChoices()
        val cards = file.cards.map { it.id }
        val decks = file.decks.map { it.id }
        return ImportChoices(
            selectedCards = if (r.nextBoolean()) null else cards.filter { r.nextBoolean() }.toSet(),
            selectedDecks = if (r.nextBoolean()) null else decks.filter { r.nextBoolean() }.toSet(),
            cards = cards.filter { r.nextInt(3) == 0 }.associateWith { ConflictChoice.entries[r.nextInt(3)] },
            conflictDefault = ConflictChoice.entries[r.nextInt(3)]
        )
    }

    /** 取り込む先: 空・書き出した元と同じ・少し変えたもの（上書きと両方残すが起きる）。 */
    private fun targets(): List<Pair<String, Library>> {
        val seed = DefaultData.seed()
        val edited = seed.copy(cards = seed.cards.mapIndexed { i, c -> if (i % 3 == 0) c.copy(atk = c.atk + 100, name = c.name + "改") else c })
        return listOf("空" to Library(), "初期データ" to seed, "変えた初期データ" to edited)
    }

    // ---- 文字のまま壊す ---------------------------------------------------------

    private fun mutateText(text: String, r: Random): String = when (r.nextInt(6)) {
        0 -> text.take(r.nextInt(text.length)) // 途中で切れた
        1 -> String(text.toByteArray().also { bytes -> repeat(1 + r.nextInt(20)) { bytes[r.nextInt(bytes.size)] = r.nextInt(256).toByte() } }, Charsets.UTF_8)
        2 -> StringBuilder(text).also { sb -> repeat(1 + r.nextInt(10)) { sb.insert(r.nextInt(sb.length), "{[\",:]}0-"[r.nextInt(9)]) } }.toString()
        3 -> StringBuilder(text).also { sb -> repeat(1 + r.nextInt(10)) { if (sb.isNotEmpty()) sb.deleteCharAt(r.nextInt(sb.length)) } }.toString()
        4 -> String(ByteArray(r.nextInt(1, 4000)) { r.nextInt(256).toByte() }, Charsets.ISO_8859_1) // ただのでたらめ
        else -> text.substring(r.nextInt(text.length / 2)) // 頭が欠けた
    }

    // ---- JSON の形のまま壊す ----------------------------------------------------

    private fun randomValue(r: Random, depth: Int = 0): JsonElement = when (r.nextInt(if (depth > 2) 9 else 12)) {
        0 -> JsonNull
        1 -> JsonPrimitive(r.nextInt())
        2 -> JsonPrimitive(Long.MAX_VALUE)
        3 -> JsonPrimitive(-1)
        4 -> JsonPrimitive("")
        5 -> JsonPrimitive("x".repeat(r.nextInt(1, 200)))
        6 -> JsonPrimitive(r.nextBoolean())
        7 -> JsonPrimitive(1.5)
        8 -> JsonPrimitive("MONSTER")
        9 -> JsonArray(List(r.nextInt(4)) { randomValue(r, depth + 1) })
        10 -> JsonObject(mapOf("type" to JsonPrimitive(listOf("destroy", "grantEffect", "anyFilter", "nope")[r.nextInt(4)]), "scope" to randomValue(r, depth + 1)))
        else -> deep(r.nextInt(1, 400))
    }

    /** [n] 段の入れ子（配列と、効果を与える効果の入れ子を混ぜる）。 */
    private fun deep(n: Int): JsonElement {
        var e: JsonElement = JsonPrimitive(1)
        repeat(n) { i ->
            e = if (i % 2 == 0) JsonArray(listOf(e))
            else JsonObject(mapOf("type" to JsonPrimitive("grantEffect"), "scope" to JsonObject(emptyMap()), "granted" to JsonObject(mapOf("actions" to JsonArray(listOf(e))))))
        }
        return e
    }

    /** 木の中の数え上げ順で [target] 番目の要素に [op] を施す。 */
    private fun JsonElement.rebuild(counter: IntArray, target: Int, op: (JsonElement) -> JsonElement?): JsonElement? {
        val me = counter[0]++
        if (me == target) return op(this)
        return when (this) {
            is JsonObject -> JsonObject(entries.mapNotNull { (k, v) -> v.rebuild(counter, target, op)?.let { k to it } }.toMap())
            is JsonArray -> JsonArray(mapNotNull { it.rebuild(counter, target, op) })
            else -> this
        }
    }

    private fun JsonElement.size(): Int = 1 + when (this) {
        is JsonObject -> values.sumOf { it.size() }
        is JsonArray -> sumOf { it.size() }
        else -> 0
    }

    private fun mutateTree(root: JsonElement, r: Random): JsonElement {
        var e = root
        repeat(1 + r.nextInt(4)) {
            val target = r.nextInt(e.size())
            e = e.rebuild(IntArray(1), target) { node ->
                when (r.nextInt(6)) {
                    0 -> null // 消す
                    1 -> randomValue(r)
                    2 -> if (node is JsonArray && node.isNotEmpty()) JsonArray(node + node[r.nextInt(node.size)]) else randomValue(r) // 重ねる
                    3 -> if (node is JsonObject) JsonObject(node + ("id" to JsonPrimitive("dup-${r.nextInt(3)}"))) else node
                    4 -> if (node is JsonPrimitive && node.isString) JsonPrimitive(node.content + node.content) else node
                    else -> if (node is JsonObject && node.isNotEmpty()) JsonObject(node - node.keys.elementAt(r.nextInt(node.size))) else node
                }
            } ?: JsonObject(emptyMap())
        }
        return e
    }

    // ---- テスト -------------------------------------------------------------------

    @Test
    fun `seeded text damage of a real export never escapes and never breaks the plan-apply agreement`() {
        val r = Random(20261212)
        val base = exportText
        val failures = mutableListOf<String>()
        repeat(400) { n ->
            val text = mutateText(base, r)
            val file = readImportFile(text).getOrNull()
            targets().forEach { (name, library) ->
                failures += importInto(library, text, randomChoices(r, file), "#$n→$name")
            }
        }
        assertEquals(failures.take(10).joinToString("\n"), 0, failures.size)
    }

    @Test
    fun `seeded structural damage of a real export never escapes and never breaks the plan-apply agreement`() {
        val r = Random(41)
        val root = Json.parseToJsonElement(exportText)
        val failures = mutableListOf<String>()
        var readable = 0
        repeat(400) { n ->
            val text = mutateTree(root, r).toString()
            val file = readImportFile(text).getOrNull()
            if (file != null) readable++
            targets().forEach { (name, library) ->
                failures += importInto(library, text, randomChoices(r, file), "#$n→$name")
            }
        }
        assertEquals(failures.take(10).joinToString("\n"), 0, failures.size)
        assertTrue("壊し方が強すぎて、ほとんど読めない: $readable", readable > 200)
    }

    // ---- 決まった形の入力 ---------------------------------------------------------

    private fun exchange(cards: List<CardDef>, decks: List<Deck> = emptyList(), master: MasterData = MasterData(), images: Map<String, String> = emptyMap()) =
        fileJson.encodeToString(CardExchange.serializer(), CardExchange(master = master, cards = cards, decks = decks, images = images))

    /** 「全てのモンスター」の条件を [depth] 段の「または」で包んだ破壊のカード（保存の形どおりなので、読めてしまう）。 */
    private fun nestedCardJson(id: String, depth: Int): String {
        val sb = StringBuilder()
        repeat(depth) { sb.append("{\"type\":\"anyFilter\",\"filters\":[") }
        sb.append("{\"type\":\"kind\",\"kind\":\"MONSTER\"}")
        repeat(depth) { sb.append("]}") }
        return "{\"id\":\"$id\",\"name\":\"深い$depth\",\"kind\":\"SPELL\",\"effect\":{\"clauses\":[{\"actions\":[{\"type\":\"destroy\",\"scope\":{\"filters\":[$sb]}}]}]}}"
    }

    @Test
    fun `deep nesting is refused card by card and never reaches the library`() {
        // 「または」1段は JSON の2段（{} と []）。30段（JSON で70段ほど）は読み、100段のカードは読まない（ほかのカードは読む）。
        // 300段（JSON で600段）より深いと、ファイルごと読まない（JSON として読む前に断る。3000段ではスタックが尽きていた）。
        for (depth in listOf(10, 30, 100, 300, 3_000, 30_000)) {
            val text = "{\"formatVersion\":1,\"cards\":[" + nestedCardJson("deep", depth) + "," +
                libraryJson.encodeToString(CardDef.serializer(), CardDef(id = "ok", name = "ふつう", kind = CardKind.SPELL)) + "]}"
            val read = readImportFile(text)
            if (depth >= 300) {
                assertTrue("$depth 段はファイルごと読まない", read.exceptionOrNull() is ImportReadError)
                val repo = repoWith(Library())
                assertTrue(repo.planImport(text).isFailure)
                continue
            }
            val file = read.getOrElse { throw AssertionError("$depth 段: ${it.message}", it) }
            val accepted = file.cards.any { it.id == "deep" }
            if (depth <= 30) {
                assertTrue("$depth 段は読める", accepted)
                // 読んだカードは、文の組み立て・確かめ・比べる処理（どれも入れ子をたどる）を通る。
                val card = file.cards.first { it.id == "deep" }
                com.cardforge.text.EffectTextRenderer.renderGenerated(card, MasterData())
                validateCard(card, MasterData(), Library(cards = file.cards))
                assertEquals(card, card.copy())
            }
            else {
                assertFalse("$depth 段は読まない", accepted)
                assertTrue(file.notes.joinToString(), file.notes.any { "深い$depth" in it })
            }
            assertTrue(file.cards.any { it.id == "ok" })
            // 下見・取り込み・保存・読み直しまで通る。
            val dir = folder.newFolder()
            val repo = repoWith(Library(), dir)
            val plan = repo.planImport(text).getOrThrow()
            repo.applyImport(plan)
            repo.flush()
            assertFalse(repo.saveFailed)
            val reread = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
            assertEquals(null, reread.loadProblem)
            assertEquals(repo.library, reread.library)
        }
        // ファイル全体が深いだけ（カードの外）でも、読むところで例外を投げない。
        val wrapped = "{\"cards\":[],\"x\":" + "[".repeat(200_000) + "]".repeat(200_000) + "}"
        readImportFile(wrapped)
        val bare = "[".repeat(200_000)
        assertTrue(readImportFile(bare).isFailure)
    }

    @Test
    fun `ten thousand cards are read, planned and merged in bounded time`() {
        val cards = (0 until 10_000).map { i ->
            CardDef(id = "c$i", name = "カード$i", kind = CardKind.MONSTER, level = 1 + i % 12, atk = i, attributeId = "a${i % 7}",
                effect = if (i % 2 == 0) null else EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, count = 1 + i % 3))))))
        }
        val master = MasterData(attributes = (0 until 7).map { NamedEntry("a$it", "属性$it") })
        val text = exchange(cards, listOf(Deck("d", "大きい", cards.take(60).map { it.id })), master)
        // 手元にも同じ ID のカードが半分ある（上書きの突き合わせ）。属性は名前が同じで ID が違う（貼り替え）。
        val local = Library(
            master = MasterData(attributes = (0 until 7).map { NamedEntry("local-a$it", "属性$it") }),
            cards = cards.filter { it.atk % 2 == 0 }.map { it.copy(atk = it.atk + 1) }
        )
        val start = System.nanoTime()
        val file = readImportFile(text).getOrThrow()
        val plan = planImport(local, file)
        val merged = mergeImport(local, plan)
        val seconds = (System.nanoTime() - start) / 1e9
        assertEquals(10_000, file.cards.size)
        assertEquals(5_000, plan.newCards.size)
        assertEquals(5_000, plan.conflictCards.size)
        assertEquals(10_000, merged.library.cards.size)
        assertTrue(merged.library.cards.all { it.attributeId?.startsWith("local-a") == true })
        assertTrue("1万枚で ${"%.1f".format(seconds)} 秒", seconds < 20)
        println("10,000 cards: ${"%.2f".format(seconds)} s")
    }

    @Test
    fun `a file over the size limit is refused before it is parsed`() {
        val text = "{\"cards\":[],\"pad\":\"" + "x".repeat(MAX_IMPORT_CHARS) + "\"}"
        val error = readImportFile(text).exceptionOrNull()
        assertTrue(error is ImportReadError)
        assertTrue(error!!.message!!, "大きすぎ" in error.message!!)
        // 上限を読む道具も、上限を超えたら読むのをやめる。
        val big = java.io.ByteArrayInputStream(ByteArray(MAX_IMPORT_BYTES + 10) { 'x'.code.toByte() })
        assertTrue(readImportText(big).exceptionOrNull() is ImportReadError)
        val small = java.io.ByteArrayInputStream("{\"cards\":[]}".toByteArray())
        assertEquals("{\"cards\":[]}", readImportText(small).getOrThrow())
    }

    @Test
    fun `duplicate ids inside one file keep the first and say so`() {
        val a = CardDef(id = "same", name = "一枚目", kind = CardKind.SPELL)
        val b = CardDef(id = "same", name = "二枚目", kind = CardKind.TRAP)
        val text = exchange(
            listOf(a, b),
            decks = listOf(Deck("d", "一つ目", listOf("same")), Deck("d", "二つ目")),
            master = MasterData(attributes = listOf(NamedEntry("x", "闇"), NamedEntry("x", "光")))
        )
        val file = readImportFile(text).getOrThrow()
        assertEquals(listOf(a), file.cards)
        assertEquals(listOf("一つ目"), file.decks.map { it.name })
        assertEquals(listOf("闇"), file.master.attributes.map { it.name })
        assertTrue(file.notes.joinToString(), file.notes.any { "重ねて" in it })
        assertTrue(file.notes.joinToString(), file.notes.any { "デッキ" in it && "重ねて" in it })
        val merged = mergeImport(Library(), planImport(Library(), file))
        assertEquals(1, merged.library.cards.size)
        assertEquals(1, merged.library.decks.size)
    }

    @Test
    fun `a token that summons itself imports, plans and exports again without looping`() {
        val loop = CardDef(
            id = "tok-loop", name = "増えるトークン", kind = CardKind.MONSTER, isToken = true,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction("tok-loop")))))
        )
        val repo = repoWith(Library())
        val plan = repo.planImport(exchange(listOf(loop))).getOrThrow()
        assertTrue(plan.notes.joinToString(), plan.notes.none { "トークン" in it })
        repo.applyImport(plan)
        assertEquals(listOf(loop), repo.library.cards)
        val again = repo.exportAll()
        assertTrue(readImportFile(again).getOrThrow().cards == listOf(loop))
    }

    @Test
    fun `references to cards that are not in the file are named in the plan and dropped from decks`() {
        val maker = CardDef(
            id = "maker", name = "呼ぶ者", kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction("tok-missing")))))
        )
        val text = exchange(listOf(maker), decks = listOf(Deck("d", "穴あき", listOf("maker", "nowhere", "nowhere"))))
        val plan = planImport(Library(), readImportFile(text).getOrThrow())
        assertTrue(plan.notes.joinToString(), plan.notes.any { "「呼ぶ者」が出すトークン" in it })
        assertTrue(plan.notes.joinToString(), plan.notes.any { "穴あき" in it && "2枚" in it })
        val merged = mergeImport(Library(), plan)
        assertEquals(listOf("maker"), merged.library.decks.single().cardIds)
        // 参照はカードの中にそのまま残る（消すと効果の意味が変わる）。確かめ（validateCard）が保存を止めて知らせる。
        val card = merged.library.card("maker")!!
        assertTrue(validateCard(card, merged.library.master, merged.library).any { it.blocksSaving })
    }

    @Test
    fun `pictures that are not pictures or are too large are left out and the plan says so`() {
        val cards = listOf(
            CardDef(id = "good", name = "よい絵", kind = CardKind.SPELL, imagePath = "/a/good.png"),
            CardDef(id = "text", name = "文字の絵", kind = CardKind.SPELL, imagePath = "/a/text.png"),
            CardDef(id = "big", name = "大きい絵", kind = CardKind.SPELL, imagePath = "/a/big.png"),
            CardDef(id = "broken", name = "壊れた絵", kind = CardKind.SPELL, imagePath = "/a/broken.png"),
            CardDef(id = "none", name = "絵の無い絵", kind = CardKind.SPELL, imagePath = "/a/missing.png")
        )
        val images = mapOf(
            "/a/good.png" to encodeImage(png(1)),
            "/a/text.png" to encodeImage("これは絵ではない".toByteArray()),
            "/a/big.png" to encodeImage(png(2) + ByteArray(MAX_IMPORT_IMAGE_BYTES)),
            "/a/broken.png" to "!!!!"
        )
        val file = readImportFile(exchange(cards, images = images)).getOrThrow()
        // 読めないもの・大きすぎるものは付けない。読めるが絵の形式でないものは以前どおり書く（端末で描けなければ絵の無いカード）。
        assertEquals(setOf("/a/good.png", "/a/text.png"), file.images.keys)
        assertTrue(file.notes.joinToString(), file.notes.any { "イラスト2枚" in it })
        val dir = folder.newFolder()
        val repo = repoWith(Library(), dir)
        val plan = repo.planImport(exchange(cards, images = images)).getOrThrow()
        val summary = repo.applyImport(plan)
        assertEquals(5, summary.addedCards)
        val stored = repo.library.cards.associateBy { it.id }
        assertNotNull(stored.getValue("good").imagePath)
        assertNotNull(stored.getValue("text").imagePath)
        listOf("big", "broken", "none").forEach { assertEquals(it, null, stored.getValue(it).imagePath) }
        repo.flush()
        val written = File(dir, "images").listFiles()!!.map { it.readBytes() }
        assertEquals(2, written.size)
        assertTrue(written.any { it.contentEquals(png(1)) })
    }

    @Test
    fun `an import whose pictures cannot be written changes nothing and leaves no file behind`() {
        val dir = folder.newFolder()
        val local = DefaultData.seed()
        val repo = repoWith(local, dir)
        repo.flush()
        val before = File(dir, "library.json").readBytes()
        // images がファイルになっていて、その中に絵を書けない（端末の空きが無いときと同じく、書き込みが失敗する）。
        File(dir, "images").apply { deleteRecursively(); writeText("not a folder") }
        val plan = repo.planImport(exportText).getOrThrow()
        val summary = repo.applyImport(plan)
        repo.flush()
        assertNotNull("取り込めなかったことを伝える", summary.failure)
        assertEquals(summary.failure, summary.message)
        assertFalse(summary.changedLibrary)
        assertEquals(local.cards.size, repo.library.cards.size)
        assertEquals(local.cards.map { it.id }, repo.library.cards.map { it.id })
        assertTrue(File(dir, "library.json").readBytes().contentEquals(before))
        assertTrue(dir.walkTopDown().filter { it.isFile }.map { it.name }.toSet().all { it == "library.json" || it == "images" || it == "settings.json" })
        assertEquals(null, repo.undoMessage)
    }

    @Test
    fun `damaged files applied through the repository never throw, save, reload and undo exactly`() {
        val r = Random(7)
        val root = Json.parseToJsonElement(exportText)
        var applied = 0
        repeat(60) { n ->
            val dir = folder.newFolder()
            val repo = repoWith(DefaultData.seed(), dir)
            repo.flush()
            val before = repo.library
            val text = if (n % 3 == 0) mutateText(exportText, r) else mutateTree(root, r).toString()
            val plan = repo.planImport(text).getOrNull() ?: return@repeat
            val summary = repo.applyImport(plan, randomChoices(r, plan.file))
            repo.flush()
            applied++
            assertFalse("#$n", repo.saveFailed)
            // 書いた絵は、取り込んだカードが使っているものだけ（使わなかったものは消してある）。
            val files = File(dir, "images").listFiles().orEmpty().map { it.absolutePath }.toSet()
            val used = repo.library.cards.mapNotNull { it.imagePath }.toSet()
            assertEquals("#$n 使われていない絵", emptySet<String>(), files - used)
            // 保存したものを読み直すと同じ。
            val reread = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
            assertEquals("#$n", null, reread.loadProblem)
            assertEquals("#$n", repo.library, reread.library)
            // 取り込んで何か変わったなら、元に戻すと取り込む前とまったく同じ。
            if (summary.changedLibrary) {
                assertTrue("#$n", repo.undo())
                assertEquals("#$n", before, repo.library)
            } else assertSame("#$n", before, repo.library)
        }
        assertTrue("取り込めたファイルが少なすぎる: $applied", applied > 20)
    }

    @Test
    fun `ids shared across kinds or with a card are remapped kind by kind`() {
        // 属性と種族が同じ ID「x」、属性の ID がトークンの ID「t」と同じ（手で書き換えたファイルなど）。
        val file = CardExchange(
            master = MasterData(attributes = listOf(NamedEntry("x", "闇"), NamedEntry("t", "光")), races = listOf(NamedEntry("x", "機械族"))),
            cards = listOf(
                CardDef(id = "t", name = "トークン", kind = CardKind.MONSTER, isToken = true),
                CardDef(id = "c", name = "C", kind = CardKind.MONSTER, attributeId = "x", raceId = "x"),
                CardDef(id = "m", name = "M", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction("t"))))))
            )
        )
        val local = Library(master = MasterData(
            attributes = listOf(NamedEntry("a1", "闇"), NamedEntry("a2", "光")), races = listOf(NamedEntry("r1", "機械族"))
        ))
        val plan = planImport(local, readImportFile(fileJson.encodeToString(CardExchange.serializer(), file)).getOrThrow())
        val merged = mergeImport(local, plan, ImportChoices(cards = mapOf()), emptyMap()).library
        val card = merged.card("c")!!
        assertEquals("a1", card.attributeId)
        assertEquals("r1", card.raceId)
        assertEquals("t", (merged.card("m")!!.effect!!.clauses[0].actions[0] as CreateTokenAction).tokenCardId)
        // 両方残すでトークンを写したら、写したトークンを指す（属性の欄は触らない）。
        val again = mergeImport(merged, planImport(merged, readImportFile(fileJson.encodeToString(CardExchange.serializer(),
            file.copy(cards = file.cards.map { if (it.id == "t") it.copy(level = 3) else if (it.id == "m") it.copy(flavor = "2") else it }))).getOrThrow()),
            ImportChoices(conflictDefault = ConflictChoice.KEEP_BOTH)).library
        val copyOfToken = again.cards.single { it.name == "トークン（2）" }
        val copyOfMaker = again.cards.single { it.name == "M（2）" }
        assertEquals(copyOfToken.id, (copyOfMaker.effect!!.clauses[0].actions[0] as CreateTokenAction).tokenCardId)
    }

    @Test
    fun `the import remapper knows every reference field the reference finder knows`() {
        // CardReferences.of が見つける参照と、REF_FIELDS で見つける参照が、全ての種類で同じ。
        val card = CardDef(
            id = "c", name = "C", kind = CardKind.MONSTER, attributeId = "A", raceId = "R", categoryIds = listOf("K"),
            specialSummonOnlyBy = listOf(CategoryFilter("K2")),
            effect = EffectText(clauses = listOf(EffectClause(
                conditions = listOf(CounterCondition(counterId = "N")),
                actions = listOf(
                    CreateTokenAction("T"), AddCounterAction(CardScope(filters = listOf(AttributeFilter("A2"), RaceFilter("R2"))), counterId = "N2"),
                    GrantEffectAction(CardScope(), EffectClause(actions = listOf(DestroyAction(CardScope(countSpec = CounterValue(counterId = "N3"))))))
                ),
                limits = listOf(UsageLimit(LimitScope.CATEGORY, categoryId = "K3"))
            )))
        )
        val refs = CardReferences.of(card)
        val all = (refs.masterIds + refs.cards).associateWith { "new-$it" }
        RefKind.entries.forEach { kind ->
            val moved = remapByKind(card, mapOf(kind to all))
            val before = CardReferences.of(card).ids(kind)
            assertEquals(kind.name, before.map { "new-$it" }.toSet(), CardReferences.of(moved).ids(kind))
            RefKind.entries.filter { it != kind }.forEach { other ->
                assertEquals("$kind が $other を変えた", CardReferences.of(card).ids(other), CardReferences.of(moved).ids(other))
            }
        }
    }
}
