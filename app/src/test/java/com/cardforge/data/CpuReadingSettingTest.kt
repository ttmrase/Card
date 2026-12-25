package com.cardforge.data

import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.ui.applyTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 設定の「CPU の読み」（[AppSettings.cpuReading]）。この項目の無い古い設定ファイルも、知らない値も「ふつう」で読み、ほかの項目は
 * そのまま残る。調整値への当て方（applyTo）は、重みとカードの値をそのままにして、読みの深さだけを決める。
 */
class CpuReadingSettingTest {

    @Test
    fun `the default is today's cpu and the labels are the agreed ones`() {
        assertEquals(CpuReading.NORMAL, AppSettings().cpuReading)
        assertEquals(listOf("ふつう", "攻撃を先まで読む（実験）"), CpuReading.entries.map { it.label })
    }

    @Test
    fun `an old settings file without the field loads with the default`() {
        // この項目を足す前の版が書いた形（項目の並びも、その版のまま）。
        val old = """
            {
                "soundOn": false,
                "soundVolume": 0.4,
                "hapticsOn": true,
                "fxSpeed": "FAST",
                "confirmEndTurn": false,
                "hotseatHandover": true,
                "hotseatStrictWindows": false,
                "lastSetup": null,
                "cardSort": "NAME",
                "cardGrid": true,
                "seenHints": ["duel-first"]
            }
        """.trimIndent()
        val s = decodeSettings(old)
        assertEquals(CpuReading.NORMAL, s.cpuReading)
        assertEquals(false, s.soundOn)
        assertEquals(0.4f, s.soundVolume, 0f)
        assertEquals(FxSpeed.FAST, s.fxSpeed)
        assertEquals(CardSort.NAME, s.cardSort)
        assertEquals(setOf("duel-first"), s.seenHints)
    }

    @Test
    fun `an unknown or broken value falls back to the default and keeps the rest`() {
        for (value in listOf("\"DEEPEST\"", "3", "null", "{}")) {
            val s = decodeSettings("""{ "soundOn": false, "cpuReading": $value, "cardGrid": true }""")
            assertEquals("value $value", CpuReading.NORMAL, s.cpuReading)
            assertEquals("value $value", false, s.soundOn)
            assertEquals("value $value", true, s.cardGrid)
        }
    }

    @Test
    fun `the experimental reading is written and read back`() {
        val text = encodeSettings(AppSettings(cpuReading = CpuReading.BATTLE))
        assertTrue(text, "\"cpuReading\": \"BATTLE\"" in text)
        assertEquals(CpuReading.BATTLE, decodeSettings(text).cpuReading)
    }

    @Test
    fun `applying the reading keeps the weights and card values and sets only the depth`() {
        val trained = CpuTuning(
            weights = CpuWeights(minGain = 40.0, negateAt = 650.0),
            cards = mapOf("card-a" to CpuCardValue(field = 120.0, hand = -30.0)),
            lookAhead = 6,
            depth = CpuDepth.LIGHT
        )
        val battle = CpuReading.BATTLE.applyTo(trained)
        assertEquals(CpuDepth.BATTLE, battle.depth)
        assertEquals(trained.copy(depth = CpuDepth.BATTLE), battle)
        val normal = CpuReading.NORMAL.applyTo(trained)
        assertEquals(CpuDepth.OFF, normal.depth)
        assertEquals(trained.copy(depth = CpuDepth.OFF), normal)
        // いまの CPU に「ふつう」を当てても、いまの CPU そのもの（同じ物）。
        assertSame(CpuTuning.NEUTRAL, CpuReading.NORMAL.applyTo(CpuTuning.NEUTRAL))
        assertSame(CpuTuning.NEUTRAL, CpuReading.NORMAL.applyTo())
        assertEquals(CpuTuning(depth = CpuDepth.BATTLE), CpuReading.BATTLE.applyTo())
    }
}
