package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深く読む CPU（d1：CpuDepth）と、知ってよいことの段階（a2：CpuKnowledge）を1つの木にしたときの確かめ。
 * - 調整値の写し（shallow・withKnowledge・seeing）は、替える値のほかは全部そのまま写す。
 * - 「もしも」の盤面の中では、どの席の段階も覚えも変わらない（深い読みは写しの盤面で CPU にターンの残りを打たせ、その CPU は
 *   手の前に覚えを改めようとする）。
 * 入れ替えの確かめ（深い読みに段階を足しても、その段階が知ってよくないものに反応しない）は CpuFairnessSwapTest にある。
 */
class CpuDepthKnowledgeTest {

    private val lib = DefaultData.seed()

    /** 写しで比べる値（データクラスの値と、そこから決まる値）。 */
    private val fields = CpuTuning::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }

    private fun differing(a: CpuTuning, b: CpuTuning): Set<String> =
        fields.filter { f -> f.get(a) != f.get(b) }.map { it.name }.toSet()

    @Test
    fun `copies of the tuning keep every field they do not change`() {
        val original = CpuTuning(
            weights = CpuWeights(incoming = 0.3),
            cards = mapOf("a2-card" to CpuCardValue(120.0, -40.0)),
            guess = CpuGuess(1200, 1300, 1400),
            lookAhead = 7,
            activationSims = 3,
            workScale = 2L,
            depth = CpuDepth.BATTLE,
            knowledge = CpuKnowledge(CpuKnowledgeLevel.K2),
            unseen = CpuUnseen(CpuGuess(1, 2, 3), 4.0, 5.0, emptyList()),
            memory = CpuMemoryRule(tries = 2, finisher = true),
            lethal = CpuLethalRule(cap = 3),
            focus = CpuFocus(deckRace = 1.0)
        )
        // どの値も既定と違う（あとで値を足したら、ここにも入れないと、この確かめが通らない）。
        assertEquals(fields.map { it.name }.toSet(), differing(original, CpuTuning.NEUTRAL))

        val shallow = original.shallow()
        assertEquals(setOf("lookAhead", "depth"), differing(original, shallow))
        assertEquals(CpuDepth.BATTLE.policySims, shallow.lookAhead)
        assertEquals(CpuDepth.OFF, shallow.depth)
        assertSame(original.knowledge, shallow.knowledge)
        assertSame(original.unseen, shallow.unseen)
        // 対戦の中の覚えと、このターンに勝てるかの確かめ（f1）：読みの中の CPU にも同じ決まりが渡る（読みの中では、覚えは読むだけ、
        // 確かめはしない）。
        assertSame(original.memory, shallow.memory)
        assertSame(original.lethal, shallow.lethal)
        // 時間を延ばさない強さのスイッチ（t1：デッキの残りの差）も、読みの中の CPU に渡る。
        assertSame(original.focus, shallow.focus)

        // 製品の組み立て（f1・j1）：替えるのは覚えと確かめの決まりと、デッキの残りの差の重さだけ。
        val product = CpuProduct.compose(original)
        assertTrue(differing(original, product).all { it == "memory" || it == "lethal" || it == "focus" })
        assertEquals(CpuProduct.MEMORY, product.memory)
        assertEquals(CpuProduct.LETHAL, product.lethal)
        assertEquals(original.focus.copy(deckRace = CpuProduct.DECK_RACE), product.focus)
        assertSame(product, CpuProduct.compose(product))

        val k1 = CpuKnowledge(CpuKnowledgeLevel.K1)
        val knowing = original.withKnowledge(k1)
        assertEquals(setOf("knowledge"), differing(original, knowing))
        assertSame(k1, knowing.knowledge)
        assertEquals(CpuDepth.BATTLE, knowing.depth)

        val u = CpuUnseen(CpuGuess(900, 800, 700), 6.0, 7.0, emptyList())
        val seeing = original.seeing(u)
        assertEquals(setOf("guess", "unseen"), differing(original, seeing))
        assertSame(u, seeing.unseen)
        assertEquals(u.guess, seeing.guess)
        assertEquals(CpuDepth.BATTLE, seeing.depth)
        assertSame(original.knowledge, seeing.knowledge)
    }

    private fun monster(name: String, owner: Int) =
        CardInstance(newId(), CardDef(id = "dk-$name", name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000))
            .also { it.ownerIndex = owner }

    /**
     * K1 の覚え（見せられたカードを、動くまで覚えている）は、写しの盤面の中では変わらない。写しで表側のモンスターが手札に戻り
     * （1回動く）、そこで覚えを改めると、本物の盤面に戻ったあとも「手札に戻った」と覚えたままになり、本物ではそのモンスターが
     * デッキに戻ったとき、デッキのどこにあるかを知ってしまう（2系統を1つにしたときに見つけた：深い読みの中の CPU が、写しの
     * 盤面で覚えを改めていた）。写しの中で別の段階を入れようとしても、入らない。
     */
    @Test
    fun `a what-if board changes no seat's knowledge`() {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 3; state.phase = Phase.MAIN1
        val you = state.players[0]
        val shown = monster("表側", 0).also { it.position = Position.ATTACK; you.monsterZones[0] = it }
        repeat(3) { you.deck += monster("山$it", 0) }
        val k1 = CpuKnowledge.forDuel(CpuKnowledgeLevel.K1, state, 1)
        val tuning = CpuTuning.NEUTRAL.withKnowledge(k1)
        AiInteraction(state, 1, tuning)
        CpuSight.observe(state, 1)
        assertTrue(k1.remembers(shown))
        assertFalse(CpuSandbox.inside)

        val inside = CpuSandbox(state, 1).look({ st -> AiInteraction(st, 1, tuning) }, {
            you.monsterZones[0] = null
            you.hand += shown
            shown.timesMoved++
            CpuSight.observe(state, 1)
            CpuSight.register(state, 1, CpuKnowledge(CpuKnowledgeLevel.K3))
        }) { CpuSandbox.inside }
        assertEquals(true, inside)
        assertFalse(CpuSandbox.inside)
        assertSame(k1, CpuSight.of(state, 1))
        assertEquals(CpuKnowledgeLevel.K0, CpuSight.of(state, 0).level)
        // 本物の盤面は写しの前のまま（表側で、動いていない）なので、まだ覚えている。
        assertSame(shown, you.monsterZones[0])
        assertEquals(0, shown.timesMoved)
        assertTrue(k1.remembers(shown))

        // 本物では、表側のモンスターがデッキに戻る（1回動く）。デッキのどこにあるかは知らない：忘れる。
        you.monsterZones[0] = null
        you.deck.add(1, shown)
        shown.timesMoved++
        CpuSight.observe(state, 1)
        assertFalse(CpuSight.knows(state, shown, 1))
        assertNotEquals(true, k1.remembers(shown))
    }
}
