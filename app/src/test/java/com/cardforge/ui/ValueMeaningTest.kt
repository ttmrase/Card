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

    // レビュー b4 F6 で決まりを変えた: 以前は「カードの枚数」だけが欄の意味に従い、ほかの数え方はポイントの欄でも ×1
    // （「破壊した数×1ダメージ」「レベル×1ポイント攻撃力アップ」）、「決まった数」に戻すと 0（「0枚ドローする」）だった。
    @Test
    fun `every way of counting starts like the card count, and a re-picked fixed number starts from the last one`() {
        val counted = CountValue(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), multiplier = 300, base = 2)
        ValueMeaning.entries.forEach { meaning ->
            assertSame(counted, ValueKind.CARD_COUNT.create(counted, meaning))
        }
        assertEquals(AffectedCountValue(multiplier = 1), ValueKind.AFFECTED.create(counted, ValueMeaning.COUNT))
        assertEquals(CounterValue(multiplier = 1), ValueKind.COUNTER.create(counted, ValueMeaning.COUNT))
        assertEquals(LevelValue(multiplier = 1), ValueKind.LEVEL.create(counted, ValueMeaning.COUNT))
        assertEquals(AffectedCountValue(multiplier = 100), ValueKind.AFFECTED.create(counted, ValueMeaning.POINTS))
        assertEquals(CounterValue(multiplier = 100), ValueKind.COUNTER.create(counted, ValueMeaning.POINTS))
        assertEquals(LevelValue(multiplier = 100), ValueKind.LEVEL.create(counted, ValueMeaning.POINTS))
        listOf<ValueSpec>(FixedValue(2), counted, CounterValue(), LevelValue()).forEach { from ->
            assertEquals(AffectedCountValue(multiplier = 100), ValueKind.AFFECTED.create(from, ValueMeaning.POINTS))
        }

        // 「決まった数」に戻すと、その欄に最後に入っていた数から。前の数が無ければ、枚数は 1、ポイントは 0。
        assertEquals(FixedValue(3), ValueKind.FIXED.create(counted, ValueMeaning.COUNT, lastFixed = 3))
        assertEquals(FixedValue(-500), ValueKind.FIXED.create(counted, ValueMeaning.POINTS, lastFixed = -500))
        assertEquals(FixedValue(1), ValueKind.FIXED.create(counted, ValueMeaning.COUNT))
        assertEquals(FixedValue(0), ValueKind.FIXED.create(counted, ValueMeaning.POINTS))
    }

    @Test
    fun `the editor remembers the last fixed number across other ways of counting`() {
        val memory = LastFixedValue()
        assertEquals(null, memory.value)
        memory.see(FixedValue(3))
        memory.see(ValueKind.CARD_COUNT.create(FixedValue(3), ValueMeaning.COUNT))
        assertEquals(3, memory.value)
        val back = ValueKind.FIXED.create(CountValue(multiplier = 1), ValueMeaning.COUNT, memory.value)
        assertEquals("「3枚ドロー」→ カードの枚数 →「決まった数」で 3 枚に戻る", FixedValue(3), back)
        memory.see(FixedValue(5))
        assertEquals(5, memory.value)
    }

    @Test
    fun `damage per destroyed card is a hundred points each`() {
        val spec = ValueKind.AFFECTED.create(FixedValue(500), ValueMeaning.POINTS) as AffectedCountValue
        val damage = DamageAction(PlayerRef.OPPONENT, amountValue = spec)
        val text = com.cardforge.text.EffectTextRenderer.actionToText(damage, MasterData())
        assertEquals(true, text.contains("100"))
    }

    @Test
    fun `a draw of one card per monster is one card per monster`() {
        val spec = ValueKind.CARD_COUNT.create(FixedValue(1), ValueMeaning.COUNT) as CountValue
        val draw = DrawAction(PlayerRef.SELF, countValue = spec.copy(scope = CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL)))
        val text = com.cardforge.text.EffectTextRenderer.actionToText(draw, MasterData())
        assertEquals(false, text.contains("100"))
    }
}
