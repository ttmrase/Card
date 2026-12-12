package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Library
import com.cardforge.model.NamedEntry
import com.cardforge.model.newId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * カードの検索（data/CardSearch.kt）。
 * 初期データのカードで「何で当たるか」を確かめ、カード1,000枚で打つたびの絞り込みの速さを測る。
 */
class CardSearchTest {

    private val library: Library = DefaultData.seed()
    private val master = library.master
    private fun card(name: String): CardDef = library.cards.first { it.name == name }
    private fun names(query: String): Set<String> =
        library.cards.filter { cardMatches(it, query, master) }.map { it.name }.toSet()

    @Test
    fun theRaceNameFindsTheCard() {
        // 監査の例: 「ドラゴン」で探しても、名前だけの検索ではドラゴン族の「アララギの守護竜」が出なかった。
        assertFalse(cardNameMatches(card("アララギの守護竜"), "ドラゴン"))
        assertTrue("アララギの守護竜" in names("ドラゴン"))
        assertTrue("岩石の門番" in names("岩石族"))
        assertTrue("岩石の門番" in names("地"))
    }

    @Test
    fun widthCaseAndKanaDoNotMatter() {
        for (query in listOf("ドラゴン", "どらごん", "ﾄﾞﾗｺﾞﾝ", "ドラゴン族", "どらごん族")) {
            assertTrue(query, "アララギの守護竜" in names(query))
        }
        // 漢字の読みは知らないので、「族」を「ぞく」と打っても当たらない。
        assertFalse("アララギの守護竜" in names("どらごんぞく"))
        val english = library.copy(
            master = master.copy(attributes = master.attributes + NamedEntry("x", "DARK Ｍatter"))
        )
        val c = CardDef(id = newId(), name = "Shadow", kind = CardKind.MONSTER, attributeId = "x")
        for (query in listOf("dark", "ＤＡＲＫ", "matter", "Ｍａｔｔｅｒ", "shadow", "ＳＨＡＤＯＷ")) {
            assertTrue(query, cardMatches(c, query, english.master))
        }
    }

    @Test
    fun theGeneratedEffectTextIsSearched() {
        // 守護竜の効果は「…モンスター1体を選んで破壊する」。名前にも種族にも「破壊」は無い。
        assertTrue("アララギの守護竜" in names("破壊"))
        assertTrue("知識の巻物" in names("ドロー"))
        assertTrue("知識の巻物" in names("どろー"))
        assertFalse("岩石の門番" in names("破壊"))
    }

    @Test
    fun aHandWrittenTextIsSearchedToo() {
        val c = card("岩石の門番").copy(textOverride = "門を守る静かな番人。")
        assertTrue(cardMatches(c, "番人", master))
        assertFalse(cardMatches(card("岩石の門番"), "番人", master))
    }

    @Test
    fun kindAndCategoryNamesAreSearched() {
        val spells = library.cards.filter { it.kind == CardKind.SPELL }.map { it.name }.toSet()
        assertTrue(spells.all { it in names("魔法カード") })
        assertTrue(names("罠").containsAll(library.cards.filter { it.kind == CardKind.TRAP }.map { it.name }))
        val machine = library.cards.filter { c -> c.categoryIds.any { master.categoryName(it) == "機械騎士" } }.map { it.name }
        assertEquals(setOf("機械騎士アルマ", "機械騎士ヴェル"), machine.toSet())
        assertTrue(names("「機械騎士」").containsAll(machine))
        val token = CardDef(id = newId(), name = "羊", kind = CardKind.MONSTER, isToken = true)
        assertTrue(cardMatches(token, "トークン", master))
        assertFalse(cardMatches(card("岩石の門番"), "トークン", master))
    }

    @Test
    fun severalWordsMeanAllOfThem() {
        val both = names("アララギ 魔法")
        // アララギの魔法カードは全部入り、アララギでないカードと、効果の文にも「魔法」が無いアララギのモンスターは入らない。
        assertTrue(both.containsAll(listOf("アララギの儀式", "アララギの旗印", "アララギの号令")))
        assertFalse("アララギの守護竜" in both)
        assertFalse("知識の巻物" in both)
        // 全角の空白で区切っても同じ。
        assertEquals(both, names("アララギ　魔法"))
        assertEquals(both, names("  魔法   アララギ "))
    }

    @Test
    fun anEmptyQueryMatchesEverything() {
        for (query in listOf("", " ", "　", "\t")) {
            assertEquals(library.cards.size, names(query).size)
            assertTrue(cardNameMatches(card("岩石の門番"), query))
        }
    }

    @Test
    fun theOldNameOnlySearchIsKeptAsItWas() {
        assertTrue(cardNameMatches(card("岩石の門番"), "門番"))
        assertFalse(cardNameMatches(card("岩石の門番"), "岩石族"))
        val english = CardDef(id = newId(), name = "Rock Guard", kind = CardKind.MONSTER)
        assertTrue(cardNameMatches(english, "rock g"))
        // これまでの検索は全角・半角やかなの違いを無視しなかった。そのまま残す（名前だけで探したい画面用）。
        assertFalse(cardNameMatches(english, "ｒｏｃｋ"))
    }

    @Test
    fun theIndexAgreesWithTheOneOffCheck() {
        val index = CardSearchIndex(library.cards, master)
        for (query in listOf("ドラゴン", "破壊", "アララギ 魔法", "ﾄﾞﾛｰ", "罠カード", "", "存在しない言葉")) {
            assertEquals(query, names(query), index.filter(library.cards, query).map { it.name }.toSet())
        }
        // 索引に無いカード、索引を作った後で中身が変わったカードも、その場で正しく調べる。
        val edited = card("岩石の門番").copy(name = "岩石の大門番")
        assertTrue(index.matches(edited, "大門番"))
        val outsider = CardDef(id = newId(), name = "外のカード", kind = CardKind.TRAP)
        assertTrue(index.matches(outsider, "外の"))
    }

    @Test
    fun anUpdatedIndexReusesUnchangedCardsAndFollowsRenames() {
        val index = CardSearchIndex(library.cards, master)
        val edited = library.cards.map { if (it.name == "岩石の門番") it.copy(name = "砦の門番") else it }
        val next = index.updated(edited, master)
        assertTrue(next.matches(edited.first { it.name == "砦の門番" }, "砦"))
        assertEquals(index.keyOf(card("アララギの守護竜")), next.keyOf(card("アララギの守護竜")))
        // 種族の名前を変えたら、その種族のカードは新しい名前で当たる（作り置きを使い回さない）。
        val dragonId = master.races.first { it.name == "ドラゴン族" }.id
        val renamed = master.copy(races = master.races.map { if (it.id == dragonId) it.copy(name = "竜族") else it })
        val afterRename = next.updated(edited, renamed)
        assertTrue(afterRename.matches(card("アララギの守護竜"), "竜族"))
        assertFalse(afterRename.matches(card("アララギの守護竜"), "ドラゴン"))
    }

    @Test
    fun filteringAThousandCardsOnEveryKeystrokeIsFast() {
        // 初期データの20枚を、名前を変えて50回ずつ並べた1,000枚。効果の文はどれも本物の長さ。
        val cards = (0 until 50).flatMap { round ->
            library.cards.map { it.copy(id = newId(), name = it.name + round) }
        }
        assertEquals(1000, cards.size)

        val buildStart = System.nanoTime()
        val index = CardSearchIndex(cards, master)
        val buildMs = (System.nanoTime() - buildStart) / 1_000_000.0

        // 1文字ずつ打っていく（「アララギ 破壊」を打ち切るまで）。打つたびに1,000枚を絞り込む。
        val typed = "アララギ 破壊"
        val keystrokes = (1..typed.length).map { typed.substring(0, it) }
        repeat(3) { keystrokes.forEach { index.filter(cards, it) } } // JIT が温まるまで
        val rounds = 20
        val start = System.nanoTime()
        var last = emptyList<CardDef>()
        repeat(rounds) { keystrokes.forEach { last = index.filter(cards, it) } }
        val perKeystrokeMs = (System.nanoTime() - start) / 1_000_000.0 / (rounds * keystrokes.size)

        // 1枚を保存したあとの作り直し（変わった1枚だけ文を作る）。
        val oneEdited = cards.toMutableList().also { it[500] = it[500].copy(name = "書き換えた名前") }
        val rebuildStart = System.nanoTime()
        val rebuilt = index.updated(oneEdited, master)
        val rebuildMs = (System.nanoTime() - rebuildStart) / 1_000_000.0

        println("CardSearchTest: 1,000 cards: build %.1f ms, per keystroke %.3f ms, rebuild after one edit %.1f ms"
            .format(buildMs, perKeystrokeMs, rebuildMs))
        assertEquals(50, last.size) // アララギの守護竜 × 50
        assertTrue(rebuilt.matches(oneEdited[500], "書き換えた"))
        // 1コマ（16ms）に十分収まること。遅い CI でも落ちないよう、余裕を大きく取る。
        assertTrue("per keystroke $perKeystrokeMs ms", perKeystrokeMs < 16.0)
        assertTrue("rebuild after one edit $rebuildMs ms", rebuildMs < buildMs / 2 + 5)
    }
}
