package com.cardforge.ui

import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 「決め方」を「カードの枚数で決める」にしたときの「1枚あたり」（b9-validation 項目4）。
 * 枚数・個数・体数の欄は ×1、ポイント（攻撃力・守備力・ライフ・ダメージ）の欄は ×100 から始まる。
 * 以前はどの欄も ×100 で、「モンスターの数だけドローする」が「1体につき100枚」になっていた。
 * ダイアログのどの欄がどちらかは、描画ハーネスの editor-count-start が本物のダイアログで確かめる。
 */
class ValueMeaningTest {

    @Test
    fun `counts start at one card each, points at a hundred`() {
        assertEquals(1, ValueMeaning.COUNT.startMultiplier)
        assertEquals(100, ValueMeaning.POINTS.startMultiplier)
        listOf<ValueSpec>(FixedValue(2), AffectedCountValue(), CounterValue(), LevelValue()).forEach { from ->
            assertEquals(CountValue(multiplier = 1), ValueKind.CARD_COUNT.create(from, ValueMeaning.COUNT))
            assertEquals(CountValue(multiplier = 100), ValueKind.CARD_COUNT.create(from, ValueMeaning.POINTS))
        }
    }

    @Test
    fun `the other kinds and a re-pick do not depend on the meaning`() {
        val counted = CountValue(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), multiplier = 300, base = 2)
        ValueMeaning.entries.forEach { meaning ->
            assertSame(counted, ValueKind.CARD_COUNT.create(counted, meaning))
            assertEquals(FixedValue(0), ValueKind.FIXED.create(counted, meaning))
            assertEquals(CounterValue(), ValueKind.COUNTER.create(counted, meaning))
            assertEquals(LevelValue(), ValueKind.LEVEL.create(counted, meaning))
            assertEquals(AffectedCountValue(), ValueKind.AFFECTED.create(counted, meaning))
        }
    }

    @Test
    fun `a draw of one card per monster is one card per monster`() {
        val spec = ValueKind.CARD_COUNT.create(FixedValue(1), ValueMeaning.COUNT) as CountValue
        val draw = DrawAction(PlayerRef.SELF, countValue = spec.copy(scope = CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL)))
        val text = com.cardforge.text.EffectTextRenderer.actionToText(draw, MasterData())
        assertEquals(false, text.contains("100"))
    }
}
