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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import kotlin.random.Random

/**
 * カード一覧の並び順（data/CardOrder.kt）と、複製したカードの名前と場所。
 *
 * 並べ方は「全体の順序」でなければならない（そうでないと Java の並べ替えが
 * 「Comparison method violates its general contract」で落ちることがある）。ランダムなカードの3枚組で
 * 反対称・推移・「同じなら同じ側」を確かめ、同じ値の多い大きな一覧を並べ替えて、入れる順によらず同じ結果になることを見る。
 */
class CardOrderTest {

    private var seq = 0
    private fun card(
        name: String,
        kind: CardKind = CardKind.MONSTER,
        level: Int = 4,
        atk: Int = 1000,
        token: Boolean = false
    ) = CardDef(id = "c${seq++}", name = name, kind = kind, level = level, atk = atk, isToken = token)

    private fun names(cards: List<CardDef>) = cards.map { it.name }

    // ---- 決まった並び ----------------------------------------------------

    @Test
    fun newestAndOldestFollowTheLibraryOrder() {
        val cards = listOf(card("A"), card("B"), card("C"))
        assertEquals(listOf("C", "B", "A"), names(sortCards(cards, CardSort.NEWEST)))
        assertEquals(listOf("A", "B", "C"), names(sortCards(cards, CardSort.OLDEST)))
    }

    @Test
    fun namesIgnoreWidthCaseAndKana() {
        val cards = listOf(card("カード"), card("あいう"), card("ｱｲｴ"), card("Zeta"), card("alpha"), card("ＢＥＴＡ"))
        // 英字（大文字・小文字・全角を同じに見る）→ かな（ひらがな・カタカナ・半角カナを同じに見て五十音）。
        assertEquals(listOf("alpha", "ＢＥＴＡ", "Zeta", "あいう", "ｱｲｴ", "カード"), names(sortCards(cards, CardSort.NAME)))
    }

    @Test
    fun levelAndAttackPutMonstersFirstStrongestFirst() {
        val cards = listOf(
            card("罠", CardKind.TRAP),
            card("小", level = 2, atk = 800),
            card("魔法", CardKind.SPELL),
            card("大", level = 8, atk = 2800),
            card("中A", level = 4, atk = 1800),
            card("中B", level = 4, atk = 1900),
            card("強いが低い", level = 3, atk = 3000)
        )
        assertEquals(
            listOf("大", "中B", "中A", "強いが低い", "小", "魔法", "罠"),
            names(sortCards(cards, CardSort.LEVEL))
        )
        assertEquals(
            listOf("強いが低い", "大", "中B", "中A", "小", "魔法", "罠"),
            names(sortCards(cards, CardSort.ATK))
        )
    }

    @Test
    fun kindGroupsMonstersSpellsTrapsTokensEachByName() {
        val cards = listOf(
            card("う罠", CardKind.TRAP), card("トークンB", token = true), card("い魔法", CardKind.SPELL),
            card("あモンスター"), card("トークンA", token = true), card("か魔法", CardKind.SPELL)
        )
        assertEquals(
            listOf("あモンスター", "い魔法", "か魔法", "う罠", "トークンA", "トークンB"),
            names(sortCards(cards, CardSort.KIND))
        )
    }

    @Test
    fun equalValuesFallBackToNameThenToTheOlderCard() {
        val first = card("同じ", level = 4, atk = 1000)
        val second = card("同じ", level = 4, atk = 1000)
        val other = card("あ", level = 4, atk = 1000)
        val cards = listOf(first, second, other)
        for (sort in listOf(CardSort.NAME, CardSort.LEVEL, CardSort.ATK, CardSort.KIND)) {
            assertEquals(sort.name, listOf(other, first, second), sortCards(cards, sort))
        }
    }

    @Test
    fun sortingKeepsTheListAndDoesNotChangeTheInput() {
        val library = DefaultData.seed()
        for (sort in CardSort.entries) {
            val sorted = sortCards(library.cards, sort)
            assertEquals(library.cards.toSet(), sorted.toSet())
            assertEquals(library.cards.size, sorted.size)
        }
        assertEquals(DefaultData.seed().cards.map { it.name }, library.cards.map { it.name })
    }

    // ---- 比べ方の決まり（ランダム）----------------------------------------

    private val namePool = listOf(
        "ドラゴン", "どらごん", "ﾄﾞﾗｺﾞﾝ", "Dragon", "dragon", "ＤＲＡＧＯＮ", "竜", "竜（2）", "竜(2)", "",
        "アララギの守護竜", "あららぎの守護竜", "A", "a", "Ａ", "ー", "・", "ヴ", "ゔ", "ｳﾞ"
    )

    private fun randomCards(r: Random, n: Int): List<CardDef> = List(n) {
        val kind = CardKind.entries[r.nextInt(CardKind.entries.size)]
        card(
            name = namePool[r.nextInt(namePool.size)],
            kind = kind,
            level = r.nextInt(1, 5),
            atk = r.nextInt(0, 4) * 500,
            token = kind == CardKind.MONSTER && r.nextInt(4) == 0
        )
    }.let { list ->
        // 同じ ID が2回出る一覧（壊れたデータ）でも、比べ方は食い違わないこと。
        list + list.take(3).map { it.copy(name = it.name + "x") }
    }

    private fun sign(x: Int) = Integer.signum(x)

    /** 3枚組で比べ方の決まりを確かめる。破っていれば、その組の説明。守っていれば null。 */
    private fun violation(order: Comparator<CardDef>, cards: List<CardDef>, r: Random, triples: Int): String? {
        for (a in cards) if (order.compare(a, a) != 0) return "a≠a: ${a.name}"
        repeat(triples) {
            val a = cards[r.nextInt(cards.size)]
            val b = cards[r.nextInt(cards.size)]
            val c = cards[r.nextInt(cards.size)]
            val ab = order.compare(a, b)
            val bc = order.compare(b, c)
            val ac = order.compare(a, c)
            val what = "${a.name}(${a.kind},${a.atk})/${b.name}(${b.kind},${b.atk})/${c.name}(${c.kind},${c.atk})"
            if (sign(ab) != -sign(order.compare(b, a))) return "反対称でない: $what"
            if (ab > 0 && bc > 0 && ac <= 0) return "推移しない: $what"
            if (ab < 0 && bc < 0 && ac >= 0) return "推移しない: $what"
            if (ab == 0 && sign(ac) != sign(bc)) return "同じなのに側が違う: $what"
        }
        return null
    }

    @Test
    fun everyOrderIsATotalOrderOnRandomTriples() {
        val r = Random(20261212)
        repeat(20) { round ->
            val cards = randomCards(r, 60)
            for (sort in CardSort.entries) {
                assertNull("round $round $sort", violation(CardOrder(sort, cards), cards, r, triples = 4000))
            }
        }
    }

    @Test
    fun theTripleCheckCatchesABrokenOrder() {
        // 対照: 種類が同じなら攻撃力、違えば名前で比べる、という食い違う比べ方は見つかること。
        val broken = Comparator<CardDef> { a, b ->
            if (a.kind == b.kind) a.atk.compareTo(b.atk) else a.name.compareTo(b.name)
        }
        val r = Random(3)
        assertNotNull(violation(broken, randomCards(r, 60), r, triples = 4000))
    }

    @Test
    fun bigListsSortTheSameWhateverTheStartingOrder() {
        val r = Random(7)
        repeat(10) {
            val cards = randomCards(r, 2000)
            for (sort in CardSort.entries) {
                val order = CardOrder(sort, cards)
                val expected = cards.sortedWith(order)
                repeat(3) {
                    val shuffled = cards.shuffled(r).toMutableList()
                    // TimSort（Collections.sort）は、比べ方の食い違いを見つけると例外を投げる。
                    Collections.sort(shuffled, order)
                    // 全体の順序なので、同じ ID の2枚（同じと比べられる）以外は、入れる順によらず同じ並び。
                    assertEquals(sort.name, expected.map { it.id to it.name }, shuffled.map { it.id to it.name })
                }
            }
        }
    }

    // ---- 複製の名前と場所 --------------------------------------------------

    @Test
    fun copyNamesAreUnique() {
        assertEquals("竜（2）", copyName("竜", listOf("竜")))
        assertEquals("竜（3）", copyName("竜", listOf("竜", "竜（2）")))
        // 複製の複製は「（2）（2）」にしないで、続きの番号にする。
        assertEquals("竜（3）", copyName("竜（2）", listOf("竜", "竜（2）")))
        assertEquals("竜（4）", copyName("竜（3）", listOf("竜", "竜（2）", "竜（3）")))
        // 「（数字）」だけの名前は、そのまま元の名前として数える。
        assertEquals("（2）（2）", copyName("（2）", listOf("（2）")))
        // 半角の括弧は外さない（利用者が付けた名前かもしれない）。
        assertEquals("竜(2)（2）", copyName("竜(2)", listOf("竜(2)")))
    }

    @Test
    fun aDuplicateSitsRightAfterItsOriginalAndNextToItInEveryOrder() {
        val library = DefaultData.seed()
        for (source in library.cards) {
            val result = library.duplicateIn(source.id, newCardId = "copy-of-${source.id}")
            assertNotNull(source.name, result)
            result!!
            val list = result.library.cards
            val at = list.indexOfFirst { it.id == source.id }
            assertEquals(result.copy, list[at + 1])
            assertEquals("${source.name}（2）", result.copy.name)
            assertEquals(source.copy(id = result.copy.id, name = result.copy.name), result.copy)
            assertEquals(library.cards.size + 1, list.size)
            for (sort in CardSort.entries) {
                val sorted = sortCards(list, sort)
                val a = sorted.indexOfFirst { it.id == source.id }
                val b = sorted.indexOfFirst { it.id == result.copy.id }
                assertEquals("${source.name} $sort", 1, kotlin.math.abs(a - b))
            }
        }
        assertNull(library.duplicateIn("no-such-card"))
    }

    /**
     * r6b-04: 「竜騎士 ガイア」「勇者！」のように元の名前の続きの名前があっても、複製は元の隣に出る。
     * 以前は名前をそのまま比べ、NFKC で「（」が「(」(0x28) になるので、空白 (0x20) や「!」(0x21) で続く名前が
     * 元と複製の間に入った。初期データの全てのカードに、続きの名前のカードを足して確かめる。
     */
    @Test
    fun aDuplicateStaysNextToItsOriginalWhenAnotherNameContinuesIt() {
        val seed = DefaultData.seed()
        val continuations = listOf(" 改", "！", "!", "　弐", "-EX", "(2)", "＆", "#")
        val library = seed.copy(
            cards = seed.cards + listOf(card("竜騎士"), card("竜騎士 ガイア"), card("勇者"), card("勇者！")) +
                seed.cards.flatMap { source -> continuations.map { source.copy(id = "${source.id}$it", name = source.name + it) } }
        )
        val problems = mutableListOf<String>()
        for (source in library.cards) {
            val result = library.duplicateIn(source.id, newCardId = "copy-of-${source.id}")!!
            for (sort in CardSort.entries) {
                val sorted = sortCards(result.library.cards, sort)
                val a = sorted.indexOfFirst { it.id == source.id }
                val b = sorted.indexOfFirst { it.id == result.copy.id }
                if (kotlin.math.abs(a - b) != 1) problems += "${source.name} → ${result.copy.name} $sort"
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun copiesFollowTheirOriginalInNumberOrder() {
        val cards = listOf("竜騎士！", "竜騎士（10）", "竜騎士 ガイア", "竜騎士（2）", "竜騎士", "竜騎士（9）", "竜騎士(3)", "竜").map { card(it) }
        assertEquals(
            listOf("竜", "竜騎士", "竜騎士（2）", "竜騎士（9）", "竜騎士（10）", "竜騎士 ガイア", "竜騎士！", "竜騎士(3)"),
            names(sortCards(cards, CardSort.NAME))
        )
        // 名前の比べ方（全角・半角、かな）は複製の番号を外した名前にも同じに効く。
        val kana = listOf("ドラゴン（2）", "どらごん", "ﾄﾞﾗｺﾞﾝ 改").map { card(it) }
        assertEquals(listOf("どらごん", "ドラゴン（2）", "ﾄﾞﾗｺﾞﾝ 改"), names(sortCards(kana, CardSort.NAME)))
        // 比べる形が同じで書き方の違う名前は、書き方ごとに複製をまとめる（どの複製も元の隣）。
        val cased = listOf("dragon（2）", "Dragon（2）", "dragon", "Dragon", "勇者！（2）", "勇者!", "勇者！").map { card(it) }
        assertEquals(
            listOf("Dragon", "Dragon（2）", "dragon", "dragon（2）", "勇者!", "勇者！", "勇者！（2）"),
            names(sortCards(cased, CardSort.NAME))
        )
    }

    @Test
    fun copyNumbersKeepEveryOrderTotal() {
        val pool = listOf(
            "竜", "竜（2）", "竜（02）", "竜（10）", "竜（9）", "竜(2)", "竜 ガイア", "竜！", "竜（2）（3）", "（2）", "（2）（2）",
            "ドラゴン（2）", "どらごん（2）", "ﾄﾞﾗｺﾞﾝ", "竜（99999999999999999999）", "竜（100000000000000000000）", ""
        )
        val r = Random(4)
        repeat(20) { round ->
            val cards = List(60) {
                card(pool[r.nextInt(pool.size)], CardKind.entries[r.nextInt(3)], level = r.nextInt(1, 3), atk = r.nextInt(0, 2) * 500)
            }
            for (sort in CardSort.entries) {
                assertNull("round $round $sort", violation(CardOrder(sort, cards), cards, r, triples = 4000))
            }
        }
        // 桁がいくら多くても、番号は数の順。
        val big = listOf("竜（100000000000000000000）", "竜（99999999999999999999）", "竜（02）", "竜（10）").map { card(it) }
        assertEquals(
            listOf("竜（02）", "竜（10）", "竜（99999999999999999999）", "竜（100000000000000000000）"),
            names(sortCards(big, CardSort.NAME))
        )
    }

    @Test
    fun aNewCardComesFirstInNewestAndLastInOldest() {
        val library = DefaultData.seed()
        val created = card("できたての竜", level = 7, atk = 2400)
        val cards = library.cards + created
        assertEquals(created, sortCards(cards, CardSort.NEWEST).first())
        assertEquals(created, sortCards(cards, CardSort.OLDEST).last())
    }

    // ---- リポジトリ --------------------------------------------------------

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun theRepositoryDuplicatesNextToTheOriginalAndSavesIt() {
        val dir = folder.newFolder()
        val repo = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
        val source = repo.library.cards[3]
        val first = repo.duplicateCard(source.id)!!
        val second = repo.duplicateCard(source.id)!!
        assertEquals("${source.name}（2）", first.name)
        assertEquals("${source.name}（3）", second.name)
        val ids = repo.library.cards.map { it.id }
        assertEquals(listOf(source.id, second.id, first.id), ids.subList(3, 6))
        assertTrue(runBlocking { repo.awaitSaved() })
        val onDisk = Json { ignoreUnknownKeys = true }.decodeFromString(
            Library.serializer(), File(dir, "library.json").readText()
        )
        assertEquals(ids, onDisk.cards.map { it.id })
        assertNull(repo.duplicateCard("no-such-card"))
    }
}
