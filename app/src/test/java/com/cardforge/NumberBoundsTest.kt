package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数の欄の上限（RG-14）。欄そのものの扱い（空・「-」・全角・貼り付けた長い数）は、描画ハーネスの editor-number-bounds が
 * 本物のダイアログで確かめる（16の欄 × 5通り）。ここでは範囲と、上限の数をエンジンがそのまま扱えることを見る。
 */
class NumberBoundsTest {

    @Test
    fun `typed numbers stop at 999,999 and only some fields take a minus`() {
        assertEquals(999_999, MAX_TYPED_NUMBER)
        assertEquals(0..999_999, typedNumberRange())
        assertEquals(-999_999..999_999, typedNumberRange(allowNegative = true))
    }

    @Test
    fun `the largest typed numbers resolve in the engine without being cut`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.life = 2_000_000
        a.life = 8000
        val spell = testSpell("大きな数", DamageAction(PlayerRef.OPPONENT, MAX_TYPED_NUMBER), RecoverAction(PlayerRef.SELF, MAX_TYPED_NUMBER))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertEquals(2_000_000 - MAX_TYPED_NUMBER, b.life)
        assertEquals(8000 + MAX_TYPED_NUMBER, a.life)
    }
}
