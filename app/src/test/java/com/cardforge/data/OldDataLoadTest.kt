package com.cardforge.data

import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 以前の版が書いた本物のファイルを、いまのコードが失わずに読めるか（決定6「保存したデータは読み込めること」）。
 *
 * `src/test/resources/old-data/<コミット>/` のファイルは、そのコミットのコードそのもので作った（b10-validation-2。作り方は
 * plan/handoff/b10-validation-2.md の 5.）：アプリが最初に作るライブラリに、編集画面でできる変更（スターターのカードの
 * 書き換えと削除、属性・種族・カテゴリ・カウンターの追加、効果の多いカード・トークン・手直しした文のカード、デッキ2つ、
 * 保存した効果、設定の変更）を加え、保存された library.json・settings.json と、書き出しファイル（全部・デッキ1つ）、
 * そのコードの自動生成の文（texts.json）。
 *
 * 確かめること：どのカード・デッキ・マスターの項目・保存した効果・設定も、同じ意味のまま読める（以前の JSON の項目は
 * 全部、同じ値で残る。増えた項目は既定値だけ）。自動生成の文が同じ。保存できない問題が新しく出ない。書き出しファイルは、
 * 空のライブラリにも、いまのスターターのライブラリにも、何も失わずに取り込める。
 */
class OldDataLoadTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val commits = listOf("f45d860", "a143743", "4b5c6ed")

    private fun res(commit: String, name: String): String =
        javaClass.classLoader!!.getResource("old-data/$commit/$name")!!.readText()

    /** いまの保存の形（LibraryRepository と同じ設定）と、既定値を書かない形。 */
    private val full = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val sparse = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun repositoryWith(commit: String): LibraryRepository {
        val dir = folder.newFolder(commit)
        File(dir, "library.json").writeText(res(commit, "library.json"))
        File(dir, "settings.json").writeText(res(commit, "settings.json"))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private fun oldTexts(commit: String): Map<String, String> =
        Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), res(commit, "texts.json"))

    /**
     * [old] の項目が全部、同じ値で [now] にあるか。[now] にだけある項目は、既定値（[nowSparse] に無い）でなければならない。
     * 食い違いを [problems] に足す。
     */
    private fun compare(path: String, old: JsonElement?, now: JsonElement?, nowSparse: JsonElement?, problems: MutableList<String>) {
        when {
            old is JsonObject && now is JsonObject -> {
                for ((key, value) in old) {
                    if (key !in now) { problems += "$path.$key: gone (was $value)"; continue }
                    compare("$path.$key", value, now[key], (nowSparse as? JsonObject)?.get(key), problems)
                }
                for (key in now.keys - old.keys) {
                    if (nowSparse is JsonObject && key in nowSparse) problems += "$path.$key: new and not default (${now[key]})"
                }
            }
            old is JsonArray && now is JsonArray -> {
                if (old.size != now.size) { problems += "$path: ${old.size} items became ${now.size}"; return }
                old.indices.forEach { i -> compare("$path[$i]", old[i], now[i], (nowSparse as? JsonArray)?.getOrNull(i), problems) }
            }
            old != now -> problems += "$path: $old became $now"
        }
    }

    /** 属性・種族・カテゴリ・カウンターの ID を、[master] での名前に置き換える（取り込みは名前で手元の項目に結び直すので）。 */
    private fun JsonElement.byNames(master: MasterData): JsonElement = when (this) {
        is JsonObject -> JsonObject(mapValues { (key, value) ->
            val entries = when (key) {
                "attributeId" -> master.attributes
                "raceId" -> master.races
                "categoryId", "categoryIds" -> master.categories
                "counterId" -> master.counters
                else -> null
            }
            fun name(e: JsonElement) = if (entries != null && e is JsonPrimitive && e.isString) {
                JsonPrimitive("名前:" + (entries.firstOrNull { it.id == e.content }?.name ?: "（無い:${e.content}）"))
            } else e.byNames(master)
            if (value is JsonArray && entries != null) JsonArray(value.map { name(it) }) else name(value)
        })
        is JsonArray -> JsonArray(map { it.byNames(master) })
        else -> this
    }

    /** マスターの項目の名前（種類ごと、重なりは1つ）。 */
    private fun MasterData.names() = listOf(attributes, races, categories, counters).map { list -> list.map { it.name }.distinct() }

    @Test
    fun `each old library loads with every card, deck, master entry, preset and setting unchanged`() {
        for (commit in commits) {
            val repo = repositoryWith(commit)
            assertNull("$commit: load problem ${repo.loadProblem}", repo.loadProblem)
            val old = Json.parseToJsonElement(res(commit, "library.json")).jsonObject
            val now = full.encodeToJsonElement(Library.serializer(), repo.library)
            val nowSparse = sparse.encodeToJsonElement(Library.serializer(), repo.library)
            val problems = ArrayList<String>()
            compare(commit, old, now, nowSparse, problems)
            assertEquals("$commit:\n" + problems.joinToString("\n"), emptyList<String>(), problems)

            // 数でも確かめる（比べ方の取りこぼしが無いように）。
            assertEquals(25, repo.library.cards.size)
            assertEquals(listOf("スターターデッキ", "風のデッキ", "作りかけ"), repo.library.decks.map { it.name })
            assertEquals(1, repo.library.effectPresets.size)
            assertTrue(repo.library.master.attributes.any { it.id == "old-attr-wind" && it.name == "風" })
            assertTrue(repo.library.master.counters.any { it.id == "old-counter-mana" && it.name == "魔力カウンター" })

            val oldSettings = Json.parseToJsonElement(res(commit, "settings.json"))
            val settingsProblems = ArrayList<String>()
            compare("$commit settings", oldSettings, full.encodeToJsonElement(AppSettings.serializer(), repo.settings),
                sparse.encodeToJsonElement(AppSettings.serializer(), repo.settings), settingsProblems)
            assertEquals(settingsProblems.joinToString("\n"), emptyList<String>(), settingsProblems)
            assertEquals(false, repo.settings.soundOn)
            assertEquals(setOf("old-hint-a", "old-hint-b"), repo.settings.seenHints)
            assertEquals("はる", repo.settings.lastSetup?.nameB)
        }
    }

    @Test
    fun `each old library keeps the generated text of every card`() {
        for (commit in commits) {
            val repo = repositoryWith(commit)
            val texts = oldTexts(commit)
            assertEquals(repo.library.cards.map { it.id }.toSet(), texts.keys)
            val changed = repo.library.cards.mapNotNull { card ->
                val now = EffectTextRenderer.renderGenerated(card, repo.library.master)
                if (now == texts[card.id]) null else "${card.name}:\n  was ${texts[card.id]}\n  now $now"
            }
            assertEquals("$commit:\n" + changed.joinToString("\n"), emptyList<String>(), changed)
        }
    }

    @Test
    fun `no card of an old library gets a blocking issue, and the usable decks stay usable`() {
        for (commit in commits) {
            val repo = repositoryWith(commit)
            val lib = repo.library
            lib.cards.forEach { card ->
                val blocking = validateCard(card, lib.master, lib).filter { it.blocksSaving }
                assertTrue("$commit ${card.name}: ${blocking.map { it.text }}", blocking.isEmpty())
            }
            for (name in listOf("スターターデッキ", "風のデッキ")) {
                val deck = lib.decks.first { it.name == name }
                assertEquals("$commit $name: ${lib.deckProblems(deck).map { it.message }}", emptyList<DeckProblem>(), lib.deckProblems(deck))
            }
            assertTrue(lib.duelReadyDecks().map { it.name }.containsAll(listOf("スターターデッキ", "風のデッキ")))
        }
    }

    /** 書き出しファイル [name] を [target] に取り込んだ結果と、その下見。 */
    private fun import(commit: String, name: String, target: Library): Pair<ImportPlan, Library> {
        val file = readImportFile(res(commit, name)).getOrThrow()
        val plan = planImport(target, file)
        val merged = mergeImport(target, plan)
        assertTrue("$commit $name: ${merged.summary}", merged.summary.failure == null)
        return plan to merged.library
    }

    @Test
    fun `each old export imports into an empty library without loss`() {
        for (commit in commits) {
            val exported = Json.parseToJsonElement(res(commit, "export-all.json")).jsonObject
            val (plan, lib) = import(commit, "export-all.json", Library())
            assertTrue("$commit notes: ${plan.notes}", plan.notes.isEmpty())
            val oldCards = exported["cards"] as JsonArray
            assertEquals(oldCards.size, lib.cards.size)
            val oldMaster = Json.decodeFromJsonElement(MasterData.serializer(), exported["master"]!!)
            val problems = ArrayList<String>()
            for (oldCard in oldCards) {
                val id = (oldCard.jsonObject["id"] as JsonPrimitive).content
                val card = lib.card(id)
                if (card == null) { problems += "$commit: card $id missing"; continue }
                // 属性などは名前で結び直される（ファイルに同じ名前の項目が2つあれば1つになる。下の master を参照）。名前で比べる。
                compare("$commit card ${card.name}", oldCard.byNames(oldMaster),
                    full.encodeToJsonElement(CardDef.serializer(), card).byNames(lib.master),
                    sparse.encodeToJsonElement(CardDef.serializer(), card).byNames(lib.master), problems)
            }
            val oldDecks = exported["decks"] as JsonArray
            assertEquals(oldDecks.size, lib.decks.size)
            for (oldDeck in oldDecks) {
                val id = (oldDeck.jsonObject["id"] as JsonPrimitive).content
                val deck = lib.decks.firstOrNull { it.id == id }
                if (deck == null) { problems += "$commit: deck $id missing"; continue }
                compare("$commit deck ${deck.name}", oldDeck, full.encodeToJsonElement(Deck.serializer(), deck),
                    sparse.encodeToJsonElement(Deck.serializer(), deck), problems)
            }
            // 項目は名前で数える：ファイルの中で名前の重なる項目（この版までは作れた。f45d860 のファイルには「天使族」が2つ）は、
            // 取り込むと1つになる（planImport は名前で突き合わせる）。名前はどれも残る。
            assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
            assertEquals("$commit master names", oldMaster.names(), lib.master.names())
            // 文も同じ（書き出したカードは、ライブラリの同じ ID のカード）。
            val texts = oldTexts(commit)
            lib.cards.forEach { assertEquals("$commit ${it.name}", texts[it.id], EffectTextRenderer.renderGenerated(it, lib.master)) }
        }
    }

    @Test
    fun `each old export imports into today's starter library without loss`() {
        for (commit in commits) {
            val starter = DefaultData.seed()
            for (name in listOf("export-all.json", "export-deck.json")) {
                val exported = Json.parseToJsonElement(res(commit, name)).jsonObject
                val (plan, lib) = import(commit, name, starter)
                // スターターのカードと同じ名前のカードがある、という知らせだけ（ほかに失うものは無い）。
                val oldCards = (exported["cards"] as JsonArray).map { Json.decodeFromJsonElement(CardDef.serializer(), it) }
                val texts = oldTexts(commit)
                for (old in oldCards) {
                    val card = lib.card(old.id)
                    assertTrue("$commit $name: ${old.name} missing", card != null)
                    // 属性などは名前で手元の項目に結び直される。中身は、名前で書く文で比べる。
                    assertEquals("$commit $name ${old.name}", texts[old.id], EffectTextRenderer.renderGenerated(card!!, lib.master))
                    assertEquals(old.copy(attributeId = null, raceId = null, categoryIds = emptyList(), effect = null),
                        card.copy(attributeId = null, raceId = null, categoryIds = emptyList(), effect = null))
                    assertEquals(lib.master.attributeName(card.attributeId), oldName(exported, "attributes", old.attributeId))
                    assertEquals(lib.master.raceName(card.raceId), oldName(exported, "races", old.raceId))
                    assertEquals(card.categoryIds.map { lib.master.categoryName(it) }, old.categoryIds.map { oldName(exported, "categories", it) })
                }
                val oldDecks = (exported["decks"] as JsonArray).map { Json.decodeFromJsonElement(Deck.serializer(), it) }
                for (old in oldDecks) assertEquals("$commit $name", old, lib.decks.firstOrNull { it.id == old.id })
                assertTrue(lib.duelReadyDecks().any { it.name == "風のデッキ" })
                assertEquals(starter.cards.size + oldCards.size, lib.cards.size)
                // 保存できない問題は、トークンの入っていない f45d860 のデッキの書き出しで、トークンを出すカードに出るものだけ
                // （そのファイルのとおり。取り込みの知らせが先に言っている）。
                val blocking = oldCards.flatMap { old -> validateCard(lib.card(old.id)!!, lib.master, lib).filter { it.blocksSaving }.map { old.name to it.message } }
                val expected = if (commit == "f45d860" && name == "export-deck.json") {
                    listOf("風読みの天使" to "出すトークンのカードが削除されています。トークンを選び直してください。")
                } else emptyList()
                assertEquals("$commit $name", expected, blocking)
                // f45d860 のデッキの書き出しには、デッキのカードが出すトークンが入っていない（トークンを一緒に書き出すようになったのは
                // その後）。取り込みはそれを知らせ、カードはトークンの指定をそのまま持つ（何も書き換えない）。
                val tokenNote = plan.notes.filter { "トークン" in it }
                if (commit == "f45d860" && name == "export-deck.json") {
                    assertEquals(listOf("「風読みの天使」が出すトークンが、ファイルにも手元にもありません（その効果ではトークンを出せません）。"), tokenNote)
                    val action = lib.card("old-guardian")!!.effect!!.clauses[1].actions[0] as CreateTokenAction
                    assertEquals("old-token", action.tokenCardId)
                } else {
                    assertEquals("$commit $name notes: ${plan.notes}", emptyList<String>(), tokenNote)
                }
                assertTrue("$commit $name notes: ${plan.notes}", (plan.notes - tokenNote.toSet()).all { "同じ名前" in it || "同名" in it })
            }
        }
    }

    private fun oldName(exported: JsonObject, kind: String, id: String?): String {
        val entries = (exported["master"] as JsonObject)[kind] as JsonArray
        val hit = entries.firstOrNull { (it.jsonObject["id"] as JsonPrimitive).content == id } ?: return when (kind) {
            "attributes", "races", "categories" -> "－"
            else -> "カウンター"
        }
        return (hit.jsonObject["name"] as JsonPrimitive).content
    }

    @Test
    fun `the comparison notices a changed value, a lost item and a new value that is not the default`() {
        val old = Json.parseToJsonElement(res("4b5c6ed", "library.json")).jsonObject
        val lib = full.decodeFromString(Library.serializer(), res("4b5c6ed", "library.json"))
        val card = lib.cards.first { it.id == "old-guardian" }
        fun problemsFor(changed: Library): List<String> = ArrayList<String>().also {
            compare("x", old, full.encodeToJsonElement(Library.serializer(), changed), sparse.encodeToJsonElement(Library.serializer(), changed), it)
        }
        assertEquals(emptyList<String>(), problemsFor(lib))
        assertTrue(problemsFor(lib.copy(cards = lib.cards.map { if (it === card) it.copy(atk = 2400) else it })).any { "atk" in it })
        assertTrue(problemsFor(lib.copy(cards = lib.cards - card)).any { "items became" in it })
        assertTrue(problemsFor(lib.copy(cards = lib.cards.map { if (it === card) it.copy(textOverrideBasis = "0123") else it })).any { "textOverrideBasis" in it })
    }

    @Test
    fun `an old library saved again by today's code keeps loading the same`() = runBlocking {
        for (commit in commits) {
            val repo = repositoryWith(commit)
            // いまのコードで1度書き直す（カードを1枚変えて、また戻す）。
            val card = repo.library.cards.first()
            repo.upsertCard(card.copy(flavor = "書き直し"))
            repo.upsertCard(card)
            repo.awaitWrites()
            val again = LibraryRepository(File(folder.root, commit), null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
            assertNull(again.loadProblem)
            assertEquals(repo.library, again.library)
            assertEquals(repo.settings, again.settings)
        }
    }
}
