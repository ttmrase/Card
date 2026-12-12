package com.cardforge.data

import com.cardforge.FuzzConfig
import com.cardforge.StressLibrary
import com.cardforge.model.*
import com.cardforge.playFuzzGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 書き出しが、それだけで遊べる中身になっていること（lib-20: デッキを書き出すとトークンが抜けていた）。
 */
class ExportContentsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fileJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    /** [library] を library.json に置いて読み込んだリポジトリ。 */
    private fun repoWith(library: Library, dir: File = folder.newFolder()): LibraryRepository {
        File(dir, "library.json").writeText(fileJson.encodeToString(Library.serializer(), library))
        return LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
    }

    private fun token(name: String, effect: EffectText? = null, attributeId: String? = null) = CardDef(
        id = newId(), name = name, kind = CardKind.MONSTER, level = 1, isToken = true,
        attributeId = attributeId, effect = effect
    )

    private fun makes(tokenId: String) = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction(tokenCardId = tokenId)))))

    private fun spell(name: String, effect: EffectText) = CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect)

    @Test
    fun `a deck export carries the token its cards summon`() {
        val (library, deck) = StressLibrary.build()
        val token = library.cards.single { it.isToken }
        val deckCards = library.cards.filter { it.id in deck.cardIds }
        assertFalse("the token itself is not in the deck", token.id in deck.cardIds)

        val contents = exportContents(library, deckCards, listOf(deck))
        assertTrue(contents.cards.any { it.id == token.id })
        val added = contents.added.single { it.card.id == token.id }
        assertEquals("「石ころ遊び」の効果で出すトークン", added.reason)
        // 選んだカードが先、加えたカードは後ろ。
        assertEquals(deckCards.map { it.id } + token.id, contents.cards.map { it.id })
    }

    @Test
    fun `tokens are followed transitively, also inside granted effects and branches`() {
        val last = token("最後のトークン")
        // トークンが、さらに別のトークンを出す。
        val middle = token("中のトークン", effect = makes(last.id))
        // 「効果を与える」で与える効果の、場合分けの中から出す。
        val granted = EffectClause(branches = listOf(EffectBranch(actions = listOf(CreateTokenAction(tokenCardId = middle.id)))))
        val maker = spell(
            "授けの術",
            EffectText(clauses = listOf(EffectClause(actions = listOf(GrantEffectAction(CardScope(selfOnly = true), granted)))))
        )
        val unrelated = token("関係ないトークン")
        val library = Library(cards = listOf(unrelated, last, maker, middle))

        val contents = exportContents(library, listOf(maker), emptyList())
        assertEquals(listOf("授けの術", "最後のトークン", "中のトークン"), contents.cards.map { it.name })
        assertEquals(
            listOf("「中のトークン」の効果で出すトークン", "「授けの術」の効果で出すトークン"),
            contents.added.map { it.reason }
        )
    }

    @Test
    fun `a card named exactly by an effect travels along, a name fragment does not`() {
        val egg = CardDef(id = newId(), name = "竜の卵", kind = CardKind.MONSTER)
        val other = CardDef(id = newId(), name = "竜の卵の殻", kind = CardKind.MONSTER)
        val search = spell(
            "卵探し",
            EffectText(clauses = listOf(EffectClause(actions = listOf(
                ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜の卵"))))
            ))))
        )
        val archetype = spell(
            "竜の号令",
            EffectText(clauses = listOf(EffectClause(actions = listOf(
                ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜"))))
            ))))
        )
        val library = Library(cards = listOf(egg, other, search, archetype))

        val named = exportContents(library, listOf(search), emptyList())
        assertEquals(listOf("卵探し", "竜の卵"), named.cards.map { it.name })
        assertEquals("「卵探し」の効果が名前で指しているカード", named.added.single().reason)

        // 名前の一部だけ（「竜」）では、何も加えない。
        assertEquals(listOf("竜の号令"), exportContents(library, listOf(archetype), emptyList()).cards.map { it.name })
    }

    @Test
    fun `a deck carries its cards even when they were not chosen`() {
        val a = CardDef(id = newId(), name = "A", kind = CardKind.MONSTER)
        val b = CardDef(id = newId(), name = "B", kind = CardKind.MONSTER)
        val deck = Deck(newId(), "デッキ", listOf(a.id, b.id, b.id, "消したカード"))
        val library = Library(cards = listOf(a, b), decks = listOf(deck))

        val contents = exportContents(library, listOf(a), listOf(deck))
        assertEquals(listOf("A", "B"), contents.cards.map { it.name })
        assertEquals("デッキ「デッキ」に入っているカード", contents.added.single().reason)
        // デッキそのものは変えない（無いカードの ID も、そのまま。取り込む側で取り除く）。
        assertEquals(deck, contents.decks.single())
    }

    @Test
    fun `the master entries of every exported card come along, and only those`() {
        val dark = NamedEntry(newId(), "闇")
        val light = NamedEntry(newId(), "光")
        val beast = NamedEntry(newId(), "獣族")
        val magic = NamedEntry(newId(), "魔力")
        val cat = NamedEntry(newId(), "使わないカテゴリ")
        // 属性はトークンだけが使い、カウンターは与える効果の中だけで使う。
        val tok = token("闇のトークン", attributeId = dark.id).copy(raceId = beast.id)
        val granted = EffectClause(actions = listOf(AddCounterAction(CardScope(selfOnly = true), counterId = magic.id)))
        val maker = spell(
            "呼び出し",
            EffectText(clauses = listOf(EffectClause(actions = listOf(
                CreateTokenAction(tokenCardId = tok.id),
                GrantEffectAction(CardScope(selfOnly = true), granted)
            ))))
        )
        val library = Library(
            master = MasterData(attributes = listOf(light, dark), races = listOf(beast), categories = listOf(cat), counters = listOf(magic)),
            cards = listOf(maker, tok)
        )
        val master = exportContents(library, listOf(maker), emptyList()).master
        assertEquals(listOf(dark), master.attributes)
        assertEquals(listOf(beast), master.races)
        assertEquals(emptyList<NamedEntry>(), master.categories)
        assertEquals(listOf(magic), master.counters)
    }

    @Test
    fun `references inside granted branches, limits and locks are remapped on import`() {
        // 以前の手書きの貼り替えは、与える効果の場合分け・【制限】・縛りを見ていなかった。
        val granted = EffectClause(
            branches = listOf(EffectBranch(actions = listOf(DestroyAction(CardScope(filters = listOf(CategoryFilter("cat-remote"))))))),
            limits = listOf(UsageLimit(LimitScope.CATEGORY, 1, "cat-remote")),
            playLocks = listOf(PlayLock(filters = listOf(RaceFilter("race-remote"))))
        )
        val card = spell(
            "授け",
            EffectText(clauses = listOf(EffectClause(actions = listOf(GrantEffectAction(CardScope(selfOnly = true), granted)))))
        )
        val ids = IdRemapper.referencedIds(card)
        assertEquals(setOf("cat-remote", "race-remote"), ids)

        val remapped = IdRemapper.remapCard(card, mapOf("cat-remote" to "cat-local", "race-remote" to "race-local"))
        assertEquals(setOf("cat-local", "race-local"), IdRemapper.referencedIds(remapped))
        val g = (remapped.effect!!.clauses.single().actions.single() as GrantEffectAction).granted
        assertEquals("cat-local", g.limits.single().categoryId)
        assertEquals(listOf(RaceFilter("race-local")), g.playLocks.single().filters)
        // ほかは何も変わらない。
        assertEquals(card, IdRemapper.remapCard(remapped, mapOf("cat-local" to "cat-remote", "race-local" to "race-remote")))
    }

    @Test
    fun `images are written in the same text form as before`() {
        // 以前は android.util.Base64（NO_WRAP）。標準の文字・詰め物あり・改行なし。
        val bytes = byteArrayOf(0, 1, 2, -1, -2, 77, 65)
        assertEquals("AAEC//5NQQ==", encodeImage(bytes))
        assertArrayEquals(bytes, decodeImage("AAEC//5NQQ=="))
        assertArrayEquals(bytes, decodeImage("AAEC\n//5N\r\nQQ=="))
        assertEquals(null, decodeImage(""))
    }

    @Test
    fun `a deck exported into an empty library duels the same`() {
        val (base, deck) = StressLibrary.build()
        // 絵の付いたカードとトークンも混ぜる。
        val images = folder.newFolder("pictures")
        // 本物の小さな絵（取り込みは描ける形式でない絵を書かない）。
        val picture = File(images, "maker.jpg").apply { writeBytes(tinyPng(*ByteArray(30) { (it * 7).toByte() })) }
        val tokenPicture = File(images, "token.png").apply { writeBytes(tinyPng(*ByteArray(9) { (it * 3 + 1).toByte() })) }
        val library = base.copy(cards = base.cards.map {
            when {
                it.name == "石ころ遊び" -> it.copy(imagePath = picture.absolutePath)
                it.isToken -> it.copy(imagePath = tokenPicture.absolutePath)
                else -> it
            }
        })
        val source = repoWith(library)
        val text = source.exportDeck(source.library.decks.single { it.id == deck.id })

        val target = repoWith(Library())
        assertTrue(target.library.cards.isEmpty())
        val summary = target.importExchange(text).getOrThrow()
        runBlocking { target.awaitWrites() }
        assertEquals(0, summary.updatedCards)

        val imported = target.library
        val importedDeck = imported.decks.single()
        assertEquals(deck.cardIds, importedDeck.cardIds)
        // デッキのカードと、出すトークンの定義が同じ（絵は新しい場所に置かれるので、場所でなく中身で比べる）。
        val needed = (deck.cardIds + library.cards.single { it.isToken }.id).toSet()
        needed.forEach { id ->
            val before = library.card(id)!!
            val after = imported.card(id)
            assertNotNull("missing after import: ${before.name}", after)
            assertEquals(before.copy(imagePath = null), after!!.copy(imagePath = null))
            if (before.imagePath != null) {
                assertArrayEquals(File(before.imagePath!!).readBytes(), File(after.imagePath!!).readBytes())
            } else assertEquals(null, after.imagePath)
        }
        // 使っている属性・種族・カテゴリ・カウンターも、名前ごとそろっている。
        val usedBefore = needed.flatMap { CardReferences.of(library.card(it)!!).masterIds }.toSet()
        val namesBefore = (library.master.attributes + library.master.races + library.master.categories + library.master.counters)
            .filter { it.id in usedBefore }.toSet()
        val namesAfter = (imported.master.attributes + imported.master.races + imported.master.categories + imported.master.counters).toSet()
        assertEquals(namesBefore, namesAfter)

        // 同じ種で打つと、同じデュエルになる（カードの uid だけは毎回違うので、その部分は伏せて比べる）。
        fun play(lib: Library, d: Deck) = playFuzzGame(41L, lib, d, d, FuzzConfig(maxTurns = 8)).trace
            .map { it.replace(Regex("#[0-9a-f]{4}"), "#") }
        val tracedBefore = play(library, deck)
        val tracedAfter = play(imported, importedDeck)
        // トークンが実際に出る種を選んである（トークンが抜けていれば、ここから先が食い違う）。
        assertTrue("the duel must summon the token", tracedBefore.any { "石ころトークン" in it })
        assertEquals(tracedBefore, tracedAfter)
        // 確かめ方そのものの確かめ: トークンが無い（以前の書き出し）と、同じデュエルにならない。
        val withoutToken = imported.copy(cards = imported.cards.filterNot { it.isToken })
        assertTrue(play(withoutToken, importedDeck) != tracedBefore)
    }
}
