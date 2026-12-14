package com.cardforge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 属性の読み上げ方（カードの表の印・1枚の札）。 */
class SpokenAttributeTest {

    @Test
    fun aShortNameGetsTheWordAttribute() {
        assertEquals("闇属性", spokenAttribute("闇"))
        assertEquals("混沌属性", spokenAttribute("混沌"))
    }

    @Test
    fun aNameThatAlreadySaysSoIsNotDoubled() {
        assertEquals("闇属性", spokenAttribute("闇属性"))
    }
}
