package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 替えの調べ（[BlindSwapProbe]）そのものの確かめ（レビュー b6 第8回の F8-7）。調べは見えないカードの中身だけを替え、
 * 場所に見えている状態（向き・表示形式・カウンター・耐性…）は場所に残す。以前は裏側のカードを替えるとき向きとターンの
 * 印だけを移し、カウンターを落としていたので、見えている状態が変わり、決まり K の破れでない違いを報告した。
 */
class BlindSwapProbeTest {
    private fun violations(setup: (GameState) -> Unit, outside: List<CardDef> = emptyList()): List<String> {
        val (state, engine) = scriptedGame(Scripted())
        setup(state)
        val found = ArrayList<String>()
        BlindSwapProbe.outside = outside
        try {
            BlindSwapProbe.check(engine, state, kotlin.random.Random(1), "test") { kind, detail -> found += "$kind $detail" }
        } finally {
            BlindSwapProbe.uninstall()
        }
        return found
    }

    /** B の裏側のモンスター（カウンター2つ）と、B の相手の場のカウンターの数だけ引く A の魔法（A のデッキは1枚）。 */
    private fun countersOnAFaceDownCard(s: GameState) {
        val a = s.players[0]
        val b = s.players[1]
        b.monsterZones[0] = testCard("伏せた兵", CardKind.MONSTER).also {
            it.ownerIndex = 1; it.faceDown = true; it.position = Position.DEFENSE; it.summonedOnTurn = 1
            it.counters["c"] = 2
        }
        repeat(3) { b.deck += testCard("相手の山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 1 } }
        a.deck += testCard("山札", CardKind.MONSTER).also { it.ownerIndex = 0 }
        a.hand += testSpell("数えて引く", DrawAction(PlayerRef.SELF, countValue = CounterValue(
            CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD, selection = SelectionMode.ALL), counterId = "c"
        ))).also { it.ownerIndex = 0 }
    }

    @Test
    fun `swapping a face-down card keeps its counters on the zone, so no false difference`() {
        assertEquals(emptyList<String>(), violations(::countersOnAFaceDownCard))
    }

    @Test
    fun `swapping with outside cards keeps the counters too`() {
        val outside = listOf(CardDef(id = "out-1", name = "外の兵", kind = CardKind.MONSTER))
        assertEquals(emptyList<String>(), violations(::countersOnAFaceDownCard, outside))
    }
}
