package com.cardforge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 短い文を折ってよい所（[phraseBreaks]）と、カードの要約の分け方（[splitSummary]）。
 * どちらも文字の並びだけで決まる。幅との組み合わせは描画ハーネスの絵で確かめる。
 */
class EvenTextTest {

    /** 折ってよい所に「|」を入れた形。 */
    private fun marked(text: String): String {
        val breaks = phraseBreaks(text)
        return buildString {
            text.forEachIndexed { i, c ->
                if (!breaks[i].isNaN()) append('|')
                append(c)
            }
        }
    }

    @Test
    fun aSentenceIsBrokenAfterParticlesAndPunctuation() {
        assertEquals("自分だけの|カードを|作って|戦う", marked("自分だけのカードを作って戦う"))
        assertEquals("モンスター・|魔法・|罠を|作る、|直す。", marked("モンスター・魔法・罠を作る、直す。"))
        assertEquals("あと|20枚で|デュエルに|使えます", marked("あと20枚でデュエルに使えます"))
    }

    @Test
    fun bracketsStayWithWhatTheyHold() {
        // 括弧の直後・閉じ括弧の直前では折らない。閉じ括弧のあとの助詞も離さない。
        assertEquals("「アララギ」の|カード", marked("「アララギ」のカード"))
        assertEquals("60枚|（モンスター27・|魔法24・|罠9）", marked("60枚（モンスター27・魔法24・罠9）"))
        assertEquals("お互いに|選ぶ", marked("お互いに選ぶ"))
    }

    @Test
    fun wordsAndNumbersAreNeverSplit() {
        for (word in listOf("機械騎士", "カテゴリ", "デュエル", "1200", "ァイゼン", "ッキ")) {
            assertTrue(word, phraseBreaks(word).all { it.isNaN() })
        }
        assertEquals("機械騎士|ヴェル", marked("機械騎士ヴェル"))
        // 前の言葉に付く記号は、行の頭に来ない。
        assertEquals("両方残す＝|手元は|残し、|足す／|飛ばす", marked("両方残す＝手元は残し、足す／飛ばす"))
        // 「〜」は行の頭に来られない（端末も折らない）。折れると見なすと、幅だけが狭くなって言葉の途中で切れる。
        assertEquals("名指し・|自身を|除く・〜の|数だけ・〜まで", marked("名指し・自身を除く・〜の数だけ・〜まで"))
        // 読点のあとは、助詞のあとより折りやすい。
        val breaks = phraseBreaks("見る、人に渡す")
        assertTrue(breaks[3] < breaks[5])
    }

    @Test
    fun aSummaryIsSplitBeforeTheStats() {
        val (head, stats) = splitSummary("★4 光/戦士族 ATK 1700 / DEF 1200")
        assertEquals("★4 光/戦士族", head)
        // 見出しと数字の間は切れない空白。「/」の後ろだけで折れる。
        assertEquals("ATK\u00A01700\u00A0/ DEF\u00A01200", stats)
        assertEquals("魔法カード" to null, splitSummary("魔法カード"))
    }
}
