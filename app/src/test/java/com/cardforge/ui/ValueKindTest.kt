package com.cardforge.ui

import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 数の欄の「決め方」を選んだときに作る値（r6b-01）。
 * いま選ばれている決め方をもう一度選ぶ（メニューを開いて閉じるつもりで同じ項目を押す）のは、ふつうの操作。
 * それで組み立てた数え方（数えるカード・係数・カウンターの種類・どのモンスターのレベルか）が既定に戻ってはいけない。
 * ダイアログを通した確かめは、描画ハーネスの editor-dialog-values（「決め方を選び直す」）。
 */
class ValueKindTest {

    private val mana = "ctr-mana"

    /** 既定と違う値をできるだけ入れた、決め方ごとの見本。 */
    private val configured: List<ValueSpec> = listOf(
        FixedValue(3),
        FixedValue(-500),
        CountValue(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL,
                filters = listOf(KindFilter(CardKind.SPELL))),
            multiplier = 300, base = 100
        ),
        CounterValue(CardScope(who = PlayerRef.BOTH, selection = SelectionMode.ALL), mana, multiplier = 2, base = 1),
        CounterValue(counterId = null, multiplier = 5),
        LevelValue(LevelSource.SELF, multiplier = 100, base = 50),
        LevelValue(LevelSource.SUMMON_TARGET),
        AffectedCountValue(multiplier = 500, base = 100)
    )

    @Test
    fun `picking the kind that is already chosen keeps every value`() {
        configured.forEach { spec ->
            val kind = ValueKind.of(spec)
            assertSame("「${kind.label}」を選び直した: $spec", spec, kind.create(spec))
        }
    }

    @Test
    fun `every kind has a sample here`() {
        // 決め方が増えたら、上の見本にも足すこと。
        assertEquals(ValueKind.entries.toSet(), configured.map { ValueKind.of(it) }.toSet())
    }

    @Test
    fun `picking another kind starts that kind from its defaults`() {
        // 別の決め方に切り替えたときは、これまでどおり既定から始まる（欄が入れ替わるので、見て分かる）。
        val count = configured[2]
        assertEquals(FixedValue(0), ValueKind.FIXED.create(count))
        assertEquals(CounterValue(), ValueKind.COUNTER.create(count))
        assertEquals(LevelValue(), ValueKind.LEVEL.create(count))
        assertEquals(AffectedCountValue(), ValueKind.AFFECTED.create(count))
        assertEquals(CountValue(), ValueKind.CARD_COUNT.create(FixedValue(3)))
    }
}
