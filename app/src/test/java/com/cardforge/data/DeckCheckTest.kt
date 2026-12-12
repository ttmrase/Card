package com.cardforge.data

import com.cardforge.game.GameSetup
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.DeckRules
import com.cardforge.model.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * デッキを調べる（data/DeckCheck.kt）と、デュエルの設定の初期値・名前（data/DuelSetupChoice.kt）。
 *
 * いちばん大事なのは「問題が無い」⇔「デュエルの設定画面がそのデッキを選ばせる」⇔
 * 「そのデッキで作ったデュエルの山札がルールどおり（20〜60枚、同じカードは3枚まで、トークンなし、何も落ちない）」。
 * ランダムなデッキで、デュエルの初期状態（GameSetup.build）を実際に作って確かめる。
 */
class DeckCheckTest {

    private val library: Library = DefaultData.seed()
    private val starter: Deck = library.decks.first()
    private fun card(name: String): CardDef = library.cards.first { it.name == name }
    private fun deckOf(vararg ids: String, name: String = "テスト") = Deck(id = "d-$name", name = name, cardIds = ids.toList())
    private fun copies(card: CardDef, n: Int) = List(n) { card.id }

    private val token = CardDef(id = "token-sheep", name = "羊トークン", kind = CardKind.MONSTER, isToken = true, level = 1)
    private val withToken = library.copy(cards = library.cards + token)

    // ---- 内訳 -------------------------------------------------------------

    @Test
    fun theStarterDeckComposition() {
        assertEquals(library.cards.map { it.id }.toSet(), starter.cardIds.toSet())
        assertTrue(starter.cardIds.groupingBy { it }.eachCount().values.all { it == 3 })
        val c = library.composition(starter)
        assertEquals(60, c.listed)
        assertEquals(60, c.playable)
        assertEquals(27, c.monsters)
        assertEquals(24, c.spells)
        assertEquals(9, c.traps)
        assertEquals(0, c.tokens)
        assertEquals(0, c.missing)
        assertEquals(
            listOf(LevelCount(2, 6), LevelCount(3, 3), LevelCount(4, 6), LevelCount(5, 3), LevelCount(6, 3), LevelCount(7, 3), LevelCount(10, 3)),
            c.levels
        )
        assertEquals(15, c.lowLevel)
        assertEquals(6, c.midLevel)
        assertEquals(6, c.highLevel)
        assertEquals(3, c.countAtLevel(7))
        assertEquals(0, c.countAtLevel(8))
        assertEquals(listOf("闇" to 9, "光" to 15, "地" to 3), c.attributes.map { it.name to it.count })
        assertEquals("モンスター27・魔法24・罠9", c.kindLine)
    }

    @Test
    fun missingCardsTokensAndAttributelessMonstersAreCountedApart() {
        val plain = CardDef(id = "plain", name = "無属性", kind = CardKind.MONSTER, level = 4)
        val lib = withToken.copy(cards = withToken.cards + plain)
        val deck = deckOf(*copies(card("岩石の門番"), 2).toTypedArray(), plain.id, token.id, "gone-1", "gone-2", "gone-1")
        val c = lib.composition(deck)
        assertEquals(7, c.listed)
        assertEquals(3, c.playable)
        assertEquals(3, c.monsters)
        assertEquals(1, c.tokens)
        assertEquals(3, c.missing)
        assertEquals(listOf("地" to 2, "属性なし" to 1), c.attributes.map { it.name to it.count })
        assertEquals("", lib.composition(deckOf()).kindLine)
    }

    // ---- 問題 -------------------------------------------------------------

    @Test
    fun theStarterDeckHasNoProblem() {
        assertEquals(emptyList<DeckProblem>(), library.deckProblems(starter))
        assertTrue(library.canDuelWith(starter))
        assertEquals(listOf(starter), library.duelReadyDecks())
    }

    @Test
    fun eachProblemSaysWhatIsWrongAndWhatToDo() {
        val nineteen = starter.copy(cardIds = starter.cardIds.take(19))
        assertEquals(
            listOf("デュエルには20枚以上必要です（いま19枚。あと1枚入れてください）。"),
            library.deckProblems(nineteen).map { it.message }
        )
        assertEquals("あと1枚", library.deckProblems(nineteen).single().short)

        val tooMany = starter.copy(cardIds = starter.cardIds + copies(card("知識の巻物"), 2))
        val problems = library.deckProblems(tooMany)
        assertEquals(listOf(DeckProblemKind.TOO_MANY, DeckProblemKind.TOO_MANY_COPIES), problems.map { it.kind })
        assertEquals("デッキは60枚までです（いま62枚。2枚減らしてください）。", problems[0].message)
        assertEquals("「知識の巻物」が5枚入っています。同じカードは3枚までです（2枚減らしてください）。", problems[1].message)
        assertEquals(listOf(card("知識の巻物").id), problems[1].cardIds)

        val gone = starter.copy(cardIds = starter.cardIds.dropLast(2) + listOf("gone", "gone"))
        val missing = library.deckProblems(gone)
        assertEquals(DeckProblemKind.MISSING_CARDS, missing.last().kind)
        assertEquals(
            "もう無いカードが2枚入っています（消したカードか、取り込まなかったカードです）。デッキ編集で開いて保存すると外れます。",
            missing.last().message
        )
        // 58枚は使えるので、枚数の問題は出ない。
        assertEquals(1, missing.size)

        val tokenDeck = starter.copy(cardIds = starter.cardIds.drop(1) + token.id)
        val tokens = withToken.deckProblems(tokenDeck)
        assertEquals(listOf(DeckProblemKind.TOKENS), tokens.map { it.kind })
        assertEquals(
            "トークン「羊トークン」が入っています。トークンはデッキに入れられず、効果で出すものです。デッキ編集で開いて保存すると外れます。",
            tokens.single().message
        )
        assertEquals(listOf(token.id), tokens.single().cardIds)
    }

    // ---- 「問題が無い」⇔「デュエルの設定が選ばせる」⇔「ルールどおりの山札」 ------------------

    /** デュエルの初期状態を作り、プレイヤー1の山札と手札が DeckRules どおりかを見る。 */
    private fun duelDeckIsLegal(lib: Library, deck: Deck): Boolean {
        val state = GameSetup.build(lib, deck, "1P", deck, "2P", random = Random(1))
        val cards = state.players[0].deck + state.players[0].hand
        val perCard = cards.groupingBy { it.card.id }.eachCount()
        return cards.size in DeckRules.MIN_SIZE..DeckRules.MAX_SIZE &&
            cards.none { it.card.isToken } &&
            perCard.values.all { it <= DeckRules.MAX_COPIES } &&
            cards.size == deck.cardIds.size // デッキに書いたものが1枚も落ちていない
    }

    @Test
    fun noProblemsMeansTheDuelSetupAcceptsTheDeckAndTheDuelIsLegal() {
        val r = Random(42)
        val pool = withToken.cards.map { it.id } + listOf("gone-a", "gone-b")
        var ready = 0
        var notReady = 0
        val normal = withToken.cards.filterNot { it.isToken }.map { it.id }
        repeat(400) { i ->
            val ids = mutableListOf<String>()
            if (r.nextBoolean()) {
                // ルールどおりのデッキ（20〜60枚、1種類3枚まで）を作り、半分は1か所だけ崩す。
                val target = r.nextInt(DeckRules.MIN_SIZE, DeckRules.MAX_SIZE + 1)
                val counts = normal.associateWith { 0 }.toMutableMap()
                while (ids.size < target) {
                    val id = normal.filter { counts.getValue(it) < DeckRules.MAX_COPIES }.random(r)
                    counts[id] = counts.getValue(id) + 1
                    ids += id
                }
                if (r.nextBoolean()) when (r.nextInt(5)) {
                    0 -> {
                        val id = counts.entries.first { it.value > 0 }.key
                        repeat(DeckRules.MAX_COPIES + 1 - counts.getValue(id)) { ids += id }
                    }
                    1 -> ids += token.id
                    2 -> ids += pool.last()
                    3 -> while (ids.size >= DeckRules.MIN_SIZE) ids.removeAt(0)
                    else -> while (ids.size <= DeckRules.MAX_SIZE) ids += ids[r.nextInt(ids.size)]
                }
            } else {
                // でたらめなデッキ: 枚数も、1種類の枚数も、もう無いカード・トークンも散らす。
                val size = when (r.nextInt(3)) {
                    0 -> r.nextInt(0, 25)
                    1 -> r.nextInt(55, 66)
                    else -> r.nextInt(18, 63)
                }
                while (ids.size < size) {
                    val id = if (r.nextInt(10) == 0) pool[r.nextInt(pool.size)] else normal.random(r)
                    repeat(minOf(size - ids.size, r.nextInt(1, 5))) { ids += id }
                }
            }
            val deck = Deck(id = "rand-$i", name = "ランダム$i", cardIds = ids.shuffled(r))
            val lib = withToken.copy(decks = listOf(starter, deck))
            val problems = lib.deckProblems(deck)
            val accepted = deck in lib.duelReadyDecks()
            assertEquals("${deck.name}: $problems", problems.isEmpty(), accepted)
            assertEquals("${deck.name}: $problems", problems.isEmpty(), duelDeckIsLegal(lib, deck))
            // 前回の設定がこのデッキでも、使えないならデュエルの設定はほかのデッキを選ぶ。
            val choice = lib.resolveSetup(LastSetup(deckAId = deck.id, deckBId = deck.id))
            assertEquals(if (accepted) deck else starter, choice.deckA)
            if (problems.isEmpty()) ready++ else notReady++
        }
        assertTrue("使えるデッキも使えないデッキも十分に試した: $ready / $notReady", ready > 40 && notReady > 40)
    }

    @Test
    fun theDeckEditorRepairsWhatItCannotShow() {
        val broken = starter.copy(cardIds = listOf("gone") + starter.cardIds.take(30) + token.id)
        val repaired = withToken.playablePart(broken)
        assertEquals(starter.cardIds.take(30), repaired.cardIds)
        assertEquals(broken.id, repaired.id)
        assertEquals(broken.name, repaired.name)
        assertTrue(withToken.deckProblems(repaired).isEmpty())
        assertSame(starter, library.playablePart(starter))
    }

    // ---- 1枚足せない理由 -----------------------------------------------------

    @Test
    fun whyOneMoreCopyCannotBeAdded() {
        val gate = card("岩石の門番")
        assertEquals("デッキは60枚までです。", library.whyCannotAdd(starter, gate.id))
        val oneLess = starter.copy(cardIds = starter.cardIds - gate.id)
        assertNull(library.whyCannotAdd(oneLess, gate.id))
        assertEquals("同じカードは3枚までです。", library.whyCannotAdd(oneLess, card("知識の巻物").id))
        assertEquals("トークンはデッキに入れられません。効果で出して使います。", withToken.whyCannotAdd(oneLess, token.id))
        assertEquals("このカードは、もうありません。", library.whyCannotAdd(oneLess, "gone"))
    }

    @Test
    fun theDeckEditorStillAddsExactlyWhenItDidBefore() {
        // 以前のデッキ編集画面: 同じカードが3枚、またはデッキが60枚なら足さない。もう無いカード・トークンの無いデッキでは同じ答え。
        val r = Random(5)
        val ids = library.cards.map { it.id }
        repeat(300) {
            val deck = Deck("d", "d", List(r.nextInt(0, 61)) { ids.random(r) })
            val id = ids.random(r)
            val before = deck.cardIds.count { it == id } >= DeckRules.MAX_COPIES || deck.size >= DeckRules.MAX_SIZE
            assertEquals(before, library.whyCannotAdd(deck, id) != null)
        }
    }

    // ---- 一覧の1行 -----------------------------------------------------------

    @Test
    fun aOneLineSummaryForADeckRow() {
        val s = library.deckSummary(starter)
        assertEquals("60枚（モンスター27・魔法24・罠9）", s.line)
        assertEquals("デュエルで使えます", s.status)
        assertTrue(s.ready)

        val spells = library.cards.filter { it.kind == CardKind.SPELL }
        val short = Deck("s", "魔法だけ", spells.flatMap { copies(it, 2) } + spells.take(3).map { it.id })
        assertEquals(19, short.size)
        val shortSummary = library.deckSummary(short)
        assertEquals("19枚（魔法19）", shortSummary.line)
        assertEquals("あと1枚でデュエルに使えます", shortSummary.status)
        assertFalse(shortSummary.ready)

        val mixed = starter.copy(cardIds = starter.cardIds.drop(1) + token.id + card("知識の巻物").id)
        assertEquals("デュエルに使えません（「知識の巻物」が4枚・トークン入り）", withToken.deckSummary(mixed).status)
        assertEquals("0枚", library.deckSummary(Deck("e", "空")).line)
        assertEquals("あと20枚でデュエルに使えます", library.deckSummary(Deck("e", "空")).status)
    }

    // ---- デュエルの設定の初期値 ----------------------------------------------

    @Test
    fun withoutALastSetupTheOldDefaultsApply() {
        val choice = library.resolveSetup(null)
        assertEquals(SetupChoice(versusAi = true, firstPlayer = 0, deckA = starter, deckB = starter), choice)
    }

    @Test
    fun aValidLastSetupIsKept() {
        val second = starter.copy(id = "second", name = "二つ目")
        val lib = library.copy(decks = listOf(starter, second))
        val last = LastSetup(versusAi = false, firstPlayer = null, deckAId = second.id, deckBId = starter.id, nameA = "太郎", nameB = "花子")
        val choice = lib.resolveSetup(last)
        assertEquals(SetupChoice(false, null, second, starter, "太郎", "花子"), choice)
        assertEquals(last, choice.toLastSetup())
    }

    @Test
    fun deletedOrNowInvalidDecksFallBackToTheFirstUsableDeck() {
        val second = starter.copy(id = "second", name = "二つ目")
        val shrunk = starter.copy(id = "shrunk", name = "減った", cardIds = starter.cardIds.take(19))
        val lib = library.copy(decks = listOf(shrunk, second, starter))
        val choice = lib.resolveSetup(LastSetup(deckAId = "deleted", deckBId = shrunk.id, firstPlayer = 1))
        assertEquals(second, choice.deckA)
        assertEquals(second, choice.deckB)
        assertEquals(1, choice.firstPlayer)
        // 使えるデッキが1つも無ければ、どちらも null（画面は「使用できるデッキがありません」を出す）。
        val none = library.copy(decks = listOf(shrunk)).resolveSetup(LastSetup(deckAId = shrunk.id))
        assertNull(none.deckA)
        assertNull(none.deckB)
        // 先攻の値が壊れていても（手で書き換えた settings.json など）、0 に直す。
        assertEquals(0, library.resolveSetup(LastSetup(firstPlayer = 5)).firstPlayer)
    }

    @Test
    fun theLastSetupSurvivesSettingsJson() {
        val second = starter.copy(id = "second", name = "二つ目")
        val lib = library.copy(decks = listOf(starter, second))
        val choice = SetupChoice(versusAi = false, firstPlayer = null, deckA = second, deckB = starter)
        val stored = decodeSettings(encodeSettings(AppSettings(lastSetup = choice.toLastSetup())))
        assertEquals(choice, lib.resolveSetup(stored.lastSetup))
    }

    // ---- 名前 ----------------------------------------------------------------

    @Test
    fun hotSeatDefaultNamesAreShortAndStartDifferently() {
        val (a, b) = DuelNames.defaults(versusAi = false)
        assertEquals("1P" to "2P", a to b)
        assertTrue(a.take(1) != b.take(1))
        assertTrue(a.length <= 3 && b.length <= 3)
        assertEquals("あなた" to "AI", DuelNames.defaults(versusAi = true))
        assertEquals("1P" to "2P", DuelNames.resolve(versusAi = false))
        assertEquals("あなた" to "AI", DuelNames.resolve(versusAi = true, "  ", "　"))
    }

    @Test
    fun typedNamesAreCleanedAndKeptApart() {
        assertEquals("太郎" to "2P", DuelNames.resolve(false, "　太郎 ", ""))
        assertEquals("とても長い名前で", DuelNames.resolve(false, "とても長い名前ですね", "").first)
        assertEquals("太郎" to "太郎2", DuelNames.resolve(false, "太郎", "太郎"))
        assertEquals("AI" to "ＡＩ2", DuelNames.resolve(true, "AI", "ＡＩ"))
        assertEquals("abcdefg2" to "abcdefg3", DuelNames.resolve(false, "abcdefg2", "abcdefg2"))
        assertEquals("1P" to "1P2", DuelNames.resolve(false, "", "1P"))
        assertEquals("a b", DuelNames.clean(" a \n  b "))
    }

    // -- デッキ編集の「保存していない変更」（r-data-05）---------------------------------

    @Test
    fun `taking a card out and putting it back is not an unsaved change`() {
        val initial = starter
        // 一覧のいちばん上のカードを「1枚減らす」→「1枚増やす」（デッキの最後のカードではない）。
        val first = initial.cardIds.first()
        assertTrue(initial.cardIds.last() != first)
        val after = initial.withOneLess(first).withOneMore(first)
        assertEquals(initial.cardIds.size, after.cardIds.size)
        assertTrue("only the order changed", after.cardIds != initial.cardIds)
        assertFalse(after.hasUnsavedChangesFrom(initial))
        // 戻る前に、ほかのカードを増やしたり減らしたりしたら、変更がある。
        assertTrue(initial.withOneLess(first).hasUnsavedChangesFrom(initial))
        val other = initial.cardIds.first { it != first }
        assertTrue(initial.withOneLess(first).withOneMore(other).hasUnsavedChangesFrom(initial))
        assertTrue(initial.copy(name = initial.name + "！").hasUnsavedChangesFrom(initial))
        assertFalse(initial.hasUnsavedChangesFrom(initial))
        // 入っていないカードを減らしても、何も変わらない。
        assertSame(initial, initial.withOneLess("nope"))
    }
}
