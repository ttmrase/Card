package com.cardforge.ui

import com.cardforge.data.DuelNames
import com.cardforge.game.CardInstance
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.TestBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * プレイヤーの欄の名前の出し方（[fitName]）と、裏面で描くカードの読み上げ用の呼び名（[hiddenSlotName]）。
 *
 * 名前は8文字まで付けられる（[DuelNames.MAX_LENGTH]）。幅 360dp の画面では、名前の場所は4文字ぶんほどしか無いので、
 * 1行に入らない名前は小さい字で2行に分け、最後の文字まで出す（レビュー RY-5：「もう…」「なが…」と切れていた）。
 */
class DuelNameFitTest {

    /** 全角1文字を、ふつうの字で 16、小さい字で 12 の幅とする。半角はその半分。 */
    private val widthOf: (String, Boolean) -> Int = { text, small ->
        text.sumOf { ch -> (if (small) 12 else 16) / (if (ch.code < 0x80) 2 else 1) }
    }

    @Test
    fun `a name that fits keeps the normal size on one line`() {
        assertEquals(NameFit("あなた", small = false, lines = 1), fitName("あなた", 56, widthOf))
        assertEquals(NameFit("CPU", small = false, lines = 1), fitName("CPU", 56, widthOf))
    }

    @Test
    fun `a name a little too wide is shown smaller on one line`() {
        // 4文字：ふつうの字で 64、小さい字で 48。
        assertEquals(NameFit("たろうさ", small = true, lines = 1), fitName("たろうさ", 56, widthOf))
    }

    @Test
    fun `the longest allowed name is split into two lines and nothing is dropped`() {
        val name = "ながいなまえの人"
        assertEquals(DuelNames.MAX_LENGTH, name.length)
        // 幅 56：小さい字で4文字（48）まで。8文字は、4文字ずつの2行に入る。
        val fit = fitName(name, 56, widthOf)
        assertEquals(NameFit("ながいな\nまえの人", small = true, lines = 2), fit)
        assertEquals("分けても、文字は1つも減らない", name, fit.text.replace("\n", ""))
        assertTrue("どちらの行も幅に入る", fit.text.split("\n").all { widthOf(it, true) <= 56 })
    }

    @Test
    fun `an odd number of characters puts the longer half first`() {
        assertEquals("たろう\nくん", fitName("たろうくん", 40, widthOf).text)
        assertEquals("ながいな\nまえの", fitName("ながいなまえの", 50, widthOf).text)
    }

    @Test
    fun `the split balances the widths, not the character counts`() {
        // 半角は幅が半分：「ABCDEFあい」は、小さい字で 36 + 24。字数の半分（4文字目の後ろ：24 と 36）ではなく、
        // 幅が同じになる所（5文字目の後ろ：30 と 30）で分ける。
        assertEquals(NameFit("ABCDE\nFあい", small = true, lines = 2), fitName("ABCDEFあい", 40, widthOf))
    }

    @Test
    fun `a space at the split is not carried to the start of the second line`() {
        val fit = fitName("やまだ たろう", 40, widthOf)
        assertEquals("やまだ\nたろう", fit.text)
    }

    @Test
    fun `surrogate pairs are never split`() {
        val name = "😀😀😀😀"
        // 絵文字1つは2文字ぶん（小さい字で 24）。幅 50 には、2つずつの2行で入る。
        val fit = fitName(name, 50, widthOf)
        assertEquals(2, fit.lines)
        fit.text.split("\n").forEach { line ->
            assertEquals("行は、絵文字まるごとの並び", 0, line.length % 2)
            assertFalse(line.first().isLowSurrogate())
        }
    }

    @Test
    fun `when two lines are not enough the name may wrap to three`() {
        // ライフが5桁になって、名前の場所が3文字ぶん（幅 40）しか無いとき。8文字は2行（4文字ずつ：48）に入らない。
        assertEquals(NameFit("ながいなまえの人", small = true, lines = 3), fitName("ながいなまえの人", 40, widthOf))
    }

    @Test
    fun `a single character that does not fit is left to the caller`() {
        assertEquals(NameFit("あ", small = true, lines = 1), fitName("あ", 4, widthOf))
    }

    // ---- 裏面で描くカードの呼び名（RY-7） ----

    @Test
    fun `a face-down card is named by its owner and its slot, never by its content`() {
        val (state, _) = TestBoard.game()
        val owner = state.players[1]
        val secret = CardInstance("secret-1", CardDef(id = "d1", name = "秘密の門番", kind = CardKind.MONSTER, level = 4))
            .also { it.faceDown = true; it.ownerIndex = 1 }
        val trap = CardInstance("secret-2", CardDef(id = "d2", name = "秘密の結界", kind = CardKind.TRAP))
            .also { it.faceDown = true; it.ownerIndex = 1 }
        owner.monsterZones[3] = secret
        owner.spellTrapZones[0] = trap

        assertEquals("${owner.name}の裏側のカード　モンスター 4列目", state.hiddenSlotName(secret))
        assertEquals("${owner.name}の裏側のカード　魔法・罠 1列目", state.hiddenSlotName(trap))
        for (spoken in listOf(state.hiddenSlotName(secret), state.hiddenSlotName(trap))) {
            assertFalse("名前は入らない", spoken.contains("秘密"))
        }
        // 場に無いカードには、枠の言い方は無い。
        val inHand = CardInstance("h", CardDef(id = "d3", name = "手札の札", kind = CardKind.SPELL)).also { owner.hand.add(it) }
        assertNull(state.slotPlace(inHand))
        assertEquals("${owner.name}の手札のカード", state.hiddenSlotName(inHand))
    }
}
