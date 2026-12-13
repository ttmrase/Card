package com.cardforge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 数値の入力欄が、打たれた文字から何を残すか（ComponentsFields.kt の filterNumber）。
 *
 * レビュー b4 の F7：全角で打った「－５００」や貼り付けた「−500」のマイナスを落とし、攻撃力を下げる効果が上げる効果として
 * 保存されていた。受け付ける文字と、受け付けない文字を1つずつ確かめる。
 */
class FilterNumberTest {

    private fun neg(raw: String) = filterNumber(raw, allowNegative = true)
    private fun pos(raw: String) = filterNumber(raw, allowNegative = false)

    @Test
    fun `ascii and full-width digits are read as digits`() {
        assertEquals("0123456789", neg("0123456789"))
        assertEquals("0123456789", neg("０１２３４５６７８９"))
        assertEquals("500", pos("５００"))
        assertEquals("1500", neg("1５0０"))
    }

    @Test
    fun `every minus sign at the start is read as a minus where negative numbers are allowed`() {
        for (minus in listOf('-', '－', '−', 'ー', 'ｰ', '‐', '‑', '–', '﹣')) {
            assertEquals("U+%04X".format(minus.code), "-500", neg("${minus}500"))
            assertEquals("U+%04X full-width digits".format(minus.code), "-500", neg("${minus}５００"))
            assertEquals("U+%04X alone".format(minus.code), "-", neg("$minus"))
        }
        // レビューの例そのもの。
        assertEquals("-500", neg("－５００"))
        assertEquals("-500", neg("−500"))
        // 前に空白しか無ければ先頭（貼り付けた「 -500」「　－５００」）。
        assertEquals("-500", neg(" -500"))
        assertEquals("-500", neg("　－５００"))
    }

    @Test
    fun `a minus is not taken where negative numbers are not allowed, nor after the first digit`() {
        for (minus in listOf('-', '－', '−', 'ー', 'ｰ', '‐', '‑', '–', '﹣')) {
            assertEquals("U+%04X".format(minus.code), "500", pos("${minus}500"))
            assertEquals("U+%04X in the middle".format(minus.code), "53", neg("5${minus}3"))
            assertEquals("U+%04X at the end".format(minus.code), "500", neg("500$minus"))
        }
        // 2つ目のマイナスは落とす。
        assertEquals("-5", neg("--5"))
        assertEquals("-5", neg("-－5"))
        // ほかの文字のあとのマイナスは先頭ではない。
        assertEquals("5", neg("a-5"))
        // 長い横棒・波線・プラスはマイナスではない。
        assertEquals("500", neg("—500"))
        assertEquals("500", neg("〜500"))
        assertEquals("500", neg("+500"))
        assertEquals("500", neg("＋500"))
    }

    @Test
    fun `letters, spaces, separators and other signs are dropped`() {
        assertEquals("1000", neg("1,000"))
        assertEquals("1000", neg("1，000"))
        assertEquals("1000", neg("1 000"))
        assertEquals("1000", neg("1　000"))
        assertEquals("1200", neg("ATK1200"))
        assertEquals("1200", neg("1200点"))
        assertEquals("", neg("abc"))
        assertEquals("", neg(""))
        assertEquals("", neg("   "))
        assertEquals("", neg("#*()"))
        assertEquals("9", neg("e9"))
        // 数字の後ろの小数点（打っている途中）は落とすだけ。
        assertEquals("1", neg("1."))
        assertEquals("1", neg("1．"))
        assertEquals("-1", neg("-1."))
    }

    @Test
    fun `a decimal or an exponent leaves the field empty instead of gluing digits`() {
        // 以前は「1.5」が 15、「1e9」が 19 になった。空にすれば値は変わらない（「数値を入力」）。
        for (raw in listOf("1.5", "1．5", "１．５", "0.5", ".5", "-.5", "-1.5", "－１.５", "3.14", "1e9", "1E9", "1ｅ9", "１Ｅ９", "2e10", "1,000.5")) {
            assertEquals(raw, "", neg(raw))
            assertEquals(raw, "", pos(raw))
        }
    }

    @Test
    fun `digits stop at ten, the minus does not count`() {
        assertEquals("1234567890", neg("123456789012345"))
        assertEquals("-1234567890", neg("-123456789012345"))
        assertEquals("-1234567890", neg("－１２３４５６７８９０１２"))
    }
}
