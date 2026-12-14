package com.cardforge.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数値の欄で、数字の途中に点を打ち足したときの扱い（NumberField）。
 * 打ち足した点は無かったことにして、欄の数字を残す。貼り付けた小数は、これまでどおり filterNumber が空にする。
 */
class NumberFieldDotTest {

    @Test
    fun aDotTypedIntoTheShownDigitsIsRecognised() {
        assertTrue(isOneDotTypedInto("100", "1.00"))
        assertTrue(isOneDotTypedInto("100", ".100"))
        assertTrue(isOneDotTypedInto("100", "100."))
        assertTrue("全角の点も同じ", isOneDotTypedInto("100", "10．0"))
        assertTrue(isOneDotTypedInto("-500", "-5.00"))
    }

    @Test
    fun anythingElseIsLeftToTheFilter() {
        assertFalse("欄が空のときに点を打った", isOneDotTypedInto("", "."))
        assertFalse("数字を打ち足した", isOneDotTypedInto("100", "1000"))
        assertFalse("別の数を貼り付けた", isOneDotTypedInto("100", "2.50"))
        assertFalse("点のほかにも変わっている", isOneDotTypedInto("100", "1.01"))
        assertFalse("2文字増えた", isOneDotTypedInto("100", "1..00"))
        assertFalse("消した", isOneDotTypedInto("100", "10"))
        assertFalse("同じ", isOneDotTypedInto("100", "100"))
        assertFalse("桁区切りは点ではない", isOneDotTypedInto("1000", "1,000"))
    }

    @Test
    fun aPastedDecimalStillEmptiesTheField() {
        // 打ち足しではない小数（貼り付け）は、整数として読めないので空にする（値は変わらない）。
        assertFalse(isOneDotTypedInto("3", "1.5"))
        assertTrue(filterNumber("1.5", allowNegative = false).isEmpty())
        // 打ち足した点を無かったことにしたあとの文字は、そのまま数として読める。
        assertTrue(filterNumber("100", allowNegative = false) == "100")
    }
}
