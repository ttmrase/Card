package com.cardforge.audio

import com.cardforge.game.BoardSignal
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.ui.DuelFx
import com.cardforge.ui.Haptic
import com.cardforge.ui.cueHapticOf
import com.cardforge.ui.cueSoundOf
import com.cardforge.ui.startHapticOf
import com.cardforge.ui.startSoundOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 盤面の出来事が、決めたとおりの音・振動・長さに結び付いていることを確かめる。 */
class SignalSoundTest {

    private fun signal(
        kind: BoardSignalKind,
        player: Int? = 0,
        amount: Int = 0,
        lifeBefore: Int? = null,
        card: CardInstance? = null
    ) = BoardSignal(1, kind, "x", card, player, amount, null, lifeBefore)

    private fun card(kind: CardKind) = CardInstance("u", CardDef(id = "c", name = "n", kind = kind))

    @Test
    fun `every kind of event has a sound a length and a gap`() {
        BoardSignalKind.entries.forEach { kind ->
            assertNotNull("$kind has no sound", startSoundOf(signal(kind), viewer = 0))
            assertTrue("$kind duration", DuelFx.durationOf(kind) in 200..2000)
            assertTrue("$kind gap", DuelFx.gapOf(kind) in 100..1500)
            assertTrue("$kind cue", DuelFx.cueOf(kind) in 0f..0.9f)
        }
    }

    @Test
    fun `the events added for later effects are mapped`() {
        assertEquals(Sfx.SET, startSoundOf(signal(BoardSignalKind.SET), 0)!!.sfx)
        assertEquals(Sfx.FLIP, startSoundOf(signal(BoardSignalKind.FLIPPED), 0)!!.sfx)
        assertEquals(Sfx.NEGATE, startSoundOf(signal(BoardSignalKind.NEGATED), 0)!!.sfx)
        // 当たった瞬間の合図は、当たる音と手応えをその場で出す。
        assertEquals(Sfx.ATTACK_HIT, startSoundOf(signal(BoardSignalKind.STRIKE), 0)!!.sfx)
        assertEquals(Haptic.TAP, startHapticOf(signal(BoardSignalKind.STRIKE), 0))
        // 手札に加える音は、ドローと同じ音を少し高くしたもの。
        val added = startSoundOf(signal(BoardSignalKind.ADDED_TO_HAND), 0)!!
        assertEquals(Sfx.DRAW, added.sfx)
        assertTrue(added.rate > 1f)
        assertEquals(1f, startSoundOf(signal(BoardSignalKind.DRAW), 0)!!.rate, 0f)
        // 新しい出来事は、どれも「場を離れる」ものではない（残像を出さない）。
        listOf(
            BoardSignalKind.SET, BoardSignalKind.FLIPPED, BoardSignalKind.STRIKE,
            BoardSignalKind.NEGATED, BoardSignalKind.ADDED_TO_HAND
        ).forEach { assertTrue("$it", !it.isLeaving) }
    }

    @Test
    fun `the swing comes with the attack and the hit only with the strike`() {
        // エンジンが当たった瞬間（STRIKE）を出すようになったので、当たる音と手応えはそこだけで出す。
        // 攻撃（宣言）の山場でも出すと、1回の攻撃で当たる音が2度求められる（y1-sound の引き継ぎ §7）。
        assertEquals(Sfx.ATTACK_SWING, startSoundOf(signal(BoardSignalKind.ATTACK), 0)!!.sfx)
        assertNull(cueSoundOf(signal(BoardSignalKind.ATTACK)))
        assertNull(cueHapticOf(signal(BoardSignalKind.ATTACK)))
        assertEquals(Sfx.ATTACK_HIT, startSoundOf(signal(BoardSignalKind.STRIKE), 0)!!.sfx)
        assertEquals(Haptic.TAP, startHapticOf(signal(BoardSignalKind.STRIKE), 0))
        assertEquals("当たった瞬間は、始まりが山場", 0f, DuelFx.cueOf(BoardSignalKind.STRIKE), 0f)
        // 攻撃の山場（攻撃したカードが届く瞬間）は、STRIKE を待たせる区切りとして残る。
        assertTrue(DuelFx.cueOf(BoardSignalKind.ATTACK) > 0f)
        assertNull(cueSoundOf(signal(BoardSignalKind.DAMAGE)))
        // 当たる音を求めるのは、どの出来事のどの瞬間でも STRIKE の始まりの1か所だけ。
        val hits = BoardSignalKind.entries.flatMap { kind ->
            listOfNotNull(
                startSoundOf(signal(kind), 0)?.takeIf { it.sfx == Sfx.ATTACK_HIT }?.let { "$kind start" },
                cueSoundOf(signal(kind))?.takeIf { it.sfx == Sfx.ATTACK_HIT }?.let { "$kind cue" }
            )
        }
        assertEquals(listOf("STRIKE start"), hits)
    }

    @Test
    fun `turn sounds depend on whose turn it is and hot-seat treats both as mine`() {
        assertEquals(Sfx.TURN_MINE, startSoundOf(signal(BoardSignalKind.TURN_START, player = 0), viewer = 0)!!.sfx)
        assertEquals(Sfx.TURN_OPP, startSoundOf(signal(BoardSignalKind.TURN_START, player = 1), viewer = 0)!!.sfx)
        assertEquals(Sfx.TURN_MINE, startSoundOf(signal(BoardSignalKind.TURN_START, player = 1), viewer = null)!!.sfx)
        assertEquals(Haptic.TICK, startHapticOf(signal(BoardSignalKind.TURN_START, player = 0), viewer = 0))
        assertNull(startHapticOf(signal(BoardSignalKind.TURN_START, player = 1), viewer = 0))
    }

    @Test
    fun `big or lethal damage uses the big sound and the heavy haptic`() {
        val small = signal(BoardSignalKind.DAMAGE, player = 1, amount = 300, lifeBefore = 8000)
        val big = signal(BoardSignalKind.DAMAGE, player = 1, amount = DuelFx.BIG_HIT, lifeBefore = 8000)
        val lethal = signal(BoardSignalKind.DAMAGE, player = 1, amount = 300, lifeBefore = 300)
        assertEquals(Sfx.DAMAGE, startSoundOf(small, 0)!!.sfx)
        assertEquals(Sfx.DAMAGE_BIG, startSoundOf(big, 0)!!.sfx)
        assertEquals(Sfx.DAMAGE_BIG, startSoundOf(lethal, 0)!!.sfx)
        assertEquals(Haptic.TICK, startHapticOf(small, 0))
        assertEquals(Haptic.TAP, startHapticOf(small.copy(playerIndex = 0), 0))
        assertEquals(Haptic.HEAVY, startHapticOf(big, 0))
        assertEquals(Haptic.HEAVY, startHapticOf(lethal, 0))
    }

    @Test
    fun `a trap activation sounds different from a spell`() {
        assertEquals(Sfx.ACTIVATE_TRAP, startSoundOf(signal(BoardSignalKind.ACTIVATED, card = card(CardKind.TRAP)), 0)!!.sfx)
        assertEquals(Sfx.ACTIVATE, startSoundOf(signal(BoardSignalKind.ACTIVATED, card = card(CardKind.SPELL)), 0)!!.sfx)
        assertEquals(Sfx.ACTIVATE, startSoundOf(signal(BoardSignalKind.ACTIVATED), 0)!!.sfx)
    }
}
