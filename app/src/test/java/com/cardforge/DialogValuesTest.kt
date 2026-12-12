package com.cardforge

import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 効果の編集ダイアログが「決定」で返す値の決まり（model/DialogValues.kt）。
 * ダイアログそのものは描画ハーネスの場面 editor-dialog-values で、本物を開いて確かめている。
 */
class DialogValuesTest {

    @Test
    fun `an untouched dialog returns the very value it was opened with`() {
        val initial = DrawAction(PlayerRef.SELF, count = 2)
        // ダイアログの中では count = 1, countValue = FixedValue(2) と組み立てていても、変えていなければ元のもの。
        val opened = DrawAction(PlayerRef.SELF, countValue = FixedValue(2))
        assertSame(initial, keepIfUntouched(initial, opened, opened.copy()))
        // 変えたら、いまの組み立て。
        val changed = opened.copy(who = PlayerRef.OPPONENT)
        assertSame(changed, keepIfUntouched(initial, opened, changed))
        // 新しく作るときは、いまの組み立て。
        assertSame(changed, keepIfUntouched(null, opened, changed))
    }

    @Test
    fun `an unchanged number keeps how and where it was written`() {
        // 固定の数を count に書いた形。
        val plain = NumberSlots(2, null)
        assertSame(plain, writeNumber(FixedValue(2), plain, default = 1))
        // 以前のダイアログが書いた形（count = 1 と countValue = FixedValue(2)）も、そのまま。
        val old = NumberSlots(1, FixedValue(2))
        assertSame(old, writeNumber(FixedValue(2), old, default = 1))
        // 決め方で書いた形。使われていない count = 5 も残す。
        val counted = NumberSlots(5, CountValue(multiplier = 1))
        assertSame(counted, writeNumber(CountValue(multiplier = 1), counted, default = 1))
        // 保存してあった 0 は、範囲に収める決まりがあっても 0 のまま（打った値ではない）。
        val zero = NumberSlots(0, null)
        assertSame(zero, writeNumber(FixedValue(0), zero, default = 1) { it.coerceAtLeast(1) })
    }

    @Test
    fun `a changed number is written plainly and only a typed value is clamped`() {
        val old = NumberSlots(1, FixedValue(2))
        assertEquals(NumberSlots(3, null), writeNumber(FixedValue(3), old, default = 1))
        assertEquals(NumberSlots(1, null), writeNumber(FixedValue(0), old, default = 1) { it.coerceAtLeast(1) })
        // 決め方に変えたら、count は元の値のまま（使われない）。新しく作るときは既定の値。
        val spec = AffectedCountValue(multiplier = 2)
        assertEquals(NumberSlots(1, spec), writeNumber(spec, old, default = 7))
        assertEquals(NumberSlots(7, spec), writeNumber(spec, null, default = 7))
        // 決め方から固定の数に戻したら、固定の数だけ。
        assertEquals(NumberSlots(4, null), writeNumber(FixedValue(4), NumberSlots(9, spec), default = 1))
        // 意味（effective）はどの場合も、いまの値。
        listOf(FixedValue(3), FixedValue(0), spec).forEach { now ->
            listOf(null, old, NumberSlots(9, spec), NumberSlots(0, null)).forEach { before ->
                assertEquals(now, writeNumber(now, before, default = 1).effective)
            }
        }
    }

    @Test
    fun `a single typed number is clamped only when it was changed`() {
        assertEquals(0, writeTyped(0, before = 0) { it.coerceAtLeast(1) })
        assertEquals(1, writeTyped(0, before = 3) { it.coerceAtLeast(1) })
        assertEquals(1, writeTyped(0, before = null) { it.coerceAtLeast(1) })
        assertEquals(5, writeTyped(5, before = 3) { it.coerceAtLeast(1) })
    }

    @Test
    fun `unchanged positions keep both fields, changed ones are written as before`() {
        // 以前の形: position だけ（choices は空）。
        assertEquals(
            Position.DEFENSE to emptyList<Position>(),
            writePositions(listOf(Position.DEFENSE), Position.DEFENSE, emptyList())
        )
        // choices の先頭と違う position（choices があれば position は使われない）。
        val two = listOf(Position.DEFENSE, Position.ATTACK)
        assertEquals(Position.ATTACK to two, writePositions(two, Position.ATTACK, two))
        // 変えたら、先頭を position に、全部を choices に。
        assertEquals(
            Position.ATTACK to listOf(Position.ATTACK),
            writePositions(listOf(Position.ATTACK), Position.DEFENSE, emptyList())
        )
        // 新しく作るとき。
        assertEquals(Position.DEFENSE to two, writePositions(two, null, null))

        assertEquals(emptyList<Position>(), writeChoices(listOf(Position.ATTACK), emptyList()))
        assertEquals(listOf(Position.DEFENSE), writeChoices(listOf(Position.DEFENSE), emptyList()))
        assertEquals(two, writeChoices(two, two))
    }

    @Test
    fun `an old summon restriction left inside a branch is reported, since the engine does nothing with it`() {
        val legacy = RestrictSummonAction(who = PlayerRef.SELF, summon = SummonKind.SPECIAL)
        val card = CardDef(
            id = "c", name = "古いカード", kind = CardKind.SPELL,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        actions = listOf(DrawAction(PlayerRef.SELF)),
                        branches = listOf(EffectBranch(actions = listOf(legacy)))
                    )
                )
            )
        )
        val library = Library(cards = listOf(card))
        val issues = validateCard(card, library.master, library)
        val found = issues.filter { it.message == LEGACY_SUMMON_LOCK_NOTE }
        assertEquals(1, found.size)
        assertEquals(IssueSeverity.WARNING, found.single().severity)
        assertEquals(IssueTarget.Clause(0, EffectPart.STEP, item = 0, branch = 0), found.single().target)
    }

    @Test
    fun `a hidden value is dropped only when this edit made it meaningless`() {
        val filters = listOf<CardFilter>(KindFilter(CardKind.MONSTER))
        // 開いたときから「このカードだけ」だった（読み込んだデータ）: 見えない条件も残す。
        assertEquals(filters, keepHidden(filters, true, true, meaningless = true, cleared = emptyList()))
        // この場でチェックを入れた: 消す。
        assertEquals(emptyList<CardFilter>(), keepHidden(filters, true, false, meaningless = true, cleared = emptyList()))
        // 新しく作るとき（開いた値が無い）でチェックが入っている: 消す（以前と同じ）。
        assertEquals(emptyList<CardFilter>(), keepHidden(filters, true, null, meaningless = true, cleared = emptyList()))
        // 意味があるうちは残す。
        assertEquals(filters, keepHidden(filters, false, true, meaningless = false, cleared = emptyList()))
    }
}
