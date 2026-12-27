package com.cardforge.data

import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuFocus
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuReadingPlans
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.ui.applyTo
import com.cardforge.ui.plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 設定の「CPU の読み」（[AppSettings.cpuReading]）。3つの段（はやい・ふつう・じっくり）。この項目の無い古い設定ファイルも、知らない
 * 値も「ふつう」で読み、ほかの項目はそのまま残る。版 1.2 が書いた "NORMAL"・"BATTLE" も読めて、いまの「ふつう」・「じっくり」になる。
 * 調整値への当て方（applyTo）は、重み・カードの値・製品の決まりをそのままにして、読み（いつも読む深さと山場の読み）だけを決める。
 */
class CpuReadingSettingTest {

    @Test
    fun `the default is the normal level and the labels are the agreed ones`() {
        assertEquals(CpuReading.NORMAL, AppSettings().cpuReading)
        assertEquals(listOf("はやい", "ふつう", "じっくり"), CpuReading.entries.map { it.label })
        // 保存する名前は替えない（版 1.2 の名前のまま。はやいは足した名前）。
        assertEquals(listOf("FAST", "NORMAL", "BATTLE"), CpuReading.entries.map { it.name })
    }

    /**
     * 段ごとの読みは game/CpuProduct.kt の3つの値（1段に1行）で、applyTo はそれに振り分けるだけ。はやいは深く読まない（候補 F：d2 の
     * 前のふつうと同じ CPU）、ふつうはターンの山場を読む（候補 B）、じっくりは同じ山場をもっと深く読む（候補 S）。3つとも違う CPU で、
     * どの段もいつも読む深さ（d1）は使わない。
     */
    @Test
    fun `each level composes its value in the product and only the levels read`() {
        assertSame(CpuProduct.READING_FAST, CpuReading.FAST.plan)
        assertSame(CpuProduct.READING_NORMAL, CpuReading.NORMAL.plan)
        assertSame(CpuProduct.READING_DEEP, CpuReading.BATTLE.plan)
        assertSame(CpuReadingPlans.F, CpuProduct.READING_FAST)
        assertSame(CpuReadingPlans.B, CpuProduct.READING_NORMAL)
        assertSame(CpuReadingPlans.S, CpuProduct.READING_DEEP)
        assertNull(CpuProduct.READING_FAST.turning)
        assertEquals(CpuDepth.OFF, CpuProduct.READING_FAST.depth)
        assertNotNull(CpuProduct.READING_NORMAL.turning)
        assertNotNull(CpuProduct.READING_DEEP.turning)
        // じっくりは、ふつうと同じところ（同じ印・同じ差の幅）を、違う深さで読む：3つの段は、3つの違う CPU。
        assertEquals(CpuProduct.READING_NORMAL.turning!!.signs, CpuProduct.READING_DEEP.turning!!.signs)
        assertEquals(CpuProduct.READING_NORMAL.turning!!.closeMargin, CpuProduct.READING_DEEP.turning!!.closeMargin, 0.0)
        assertEquals(CpuDepth.STRONG, CpuProduct.READING_DEEP.turning!!.depth)
        assertEquals(3, CpuReading.entries.map { it.applyTo() }.toSet().size)
        assertEquals(listOf("OFF", "B-800K", "S-6M"), CpuReading.entries.map { it.plan.name })
        for (r in CpuReading.entries) {
            assertEquals(r.name, CpuDepth.OFF, r.plan.depth)
            assertTrue(r.name, r.plan in CpuReadingPlans.ALL)
            val t = r.applyTo()
            assertEquals(r.name, r.plan.turning, t.focus.turning)
            assertEquals(r.name, CpuTuning.NEUTRAL, t.copy(focus = CpuFocus.OFF))
        }
        // 読みの組み立ての名前（「CPUを鍛える」の記録の名前）は候補ごとに違い、16 文字まで。深く読まないものは前からの "OFF"。
        assertEquals(CpuReadingPlans.ALL.size, CpuReadingPlans.ALL.map { it.name }.toSet().size)
        assertEquals("OFF", CpuReadingPlans.F.name)
        // 既定の調整値は、どの段とも別のもの（いまの CPU そのもの：深さも山場の読みも無い）。
        assertNull(CpuTuning.NEUTRAL.focus.turning)
        assertEquals(CpuDepth.OFF, CpuTuning.NEUTRAL.depth)
    }

    /**
     * 版 1.2 が書いた設定ファイル（その版の項目と並び）：「ふつう」を選んでいた人は "NORMAL"、「攻撃を先まで読む（実験）」を
     * 選んでいた人は "BATTLE"、この項目の無い、もっと古い版のファイル。どれも読めて、ほかの項目は残り、言ったとおりの段になる：
     * NORMAL はいまの「ふつう」（山場の読み）、BATTLE は「じっくり」、項目が無ければ既定の「ふつう」。
     */
    @Test
    fun `settings written by version 1_2 still load and mean the levels said`() {
        fun v12(reading: String?) = """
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
                "seenHints": ["duel-first"]${if (reading == null) "" else ",\n    \"cpuReading\": \"$reading\""}
            }
        """.trimIndent()
        for ((stored, level) in listOf("NORMAL" to CpuReading.NORMAL, "BATTLE" to CpuReading.BATTLE, null to CpuReading.NORMAL)) {
            val text = v12(stored)
            if (stored != null) assertTrue(text, "\"cpuReading\": \"$stored\"" in text)
            val s = decodeSettings(text)
            assertEquals("stored $stored", level, s.cpuReading)
            assertEquals(false, s.soundOn)
            assertEquals(0.4f, s.soundVolume, 0f)
            assertEquals(FxSpeed.FAST, s.fxSpeed)
            assertEquals(CardSort.NAME, s.cardSort)
            assertEquals(setOf("duel-first"), s.seenHints)
        }
        // NORMAL はいまのふつう（山場の読み）、BATTLE はじっくりの読み（同じ山場を、もっと深く。ふつうとは違う CPU）。
        assertEquals(CpuProduct.READING_NORMAL.turning, decodeSettings(v12("NORMAL")).cpuReading.applyTo().focus.turning)
        assertEquals(CpuProduct.READING_DEEP.turning, decodeSettings(v12("BATTLE")).cpuReading.applyTo().focus.turning)
        assertEquals(CpuReadingPlans.S.turning, decodeSettings(v12("BATTLE")).cpuReading.applyTo().focus.turning)
        assertTrue(decodeSettings(v12("BATTLE")).cpuReading.applyTo() != decodeSettings(v12("NORMAL")).cpuReading.applyTo())
        assertEquals(CpuProduct.READING_NORMAL.turning, decodeSettings(v12(null)).cpuReading.applyTo().focus.turning)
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
    fun `every level is written and read back by its name`() {
        for (r in CpuReading.entries) {
            val text = encodeSettings(AppSettings(cpuReading = r))
            assertTrue(text, "\"cpuReading\": \"${r.name}\"" in text)
            assertEquals(r, decodeSettings(text).cpuReading)
        }
    }

    @Test
    fun `applying the reading keeps the weights, card values and product rules and sets only the reading`() {
        val trained = CpuProduct.compose(CpuTuning(
            weights = CpuWeights(minGain = 40.0, negateAt = 650.0),
            cards = mapOf("card-a" to CpuCardValue(field = 120.0, hand = -30.0)),
            lookAhead = 6,
            depth = CpuDepth.LIGHT
        ))
        for (r in CpuReading.entries) {
            val t = r.applyTo(trained)
            assertEquals(r.name, trained.copy(depth = r.plan.depth, focus = trained.focus.copy(turning = r.plan.turning)), t)
            assertEquals(r.name, CpuProduct.DECK_RACE, t.focus.deckRace, 0.0)
            assertEquals(r.name, CpuProduct.MEMORY, t.memory)
        }
        // いまの CPU に「はやい」を当てても、いまの CPU そのもの（同じ物）。
        assertSame(CpuTuning.NEUTRAL, CpuReading.FAST.applyTo(CpuTuning.NEUTRAL))
        assertSame(CpuTuning.NEUTRAL, CpuReading.FAST.applyTo())
        // 製品の組み立ての順は、どちらでも同じ CPU（製品の決まりは山場の読みを替えない）。
        for (r in CpuReading.entries) {
            assertEquals(r.name, CpuProduct.compose(r.applyTo(CpuTuning.NEUTRAL)), r.applyTo(CpuProduct.compose(CpuTuning.NEUTRAL)))
        }
    }
}
