package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 当たった瞬間の合図（STRIKE）に付ける戦闘の結果は、戦闘の処理より前に計算する。その計算が、
 * 実際に続く合図（DAMAGE・DESTROYED）と合っていることを、種を決めた自己対戦で確かめる。
 *
 * 当たったあとに効果が発動した（ACTIVATED が挟まった）ときは、効果が結果を変えてよいので、そこから先は比べない。
 * ダメージで決着がついたときも、破壊は起きないので比べない。
 */
class StrikeAgreementTest {

    private class Recorder : GameStateListener {
        val signals = mutableListOf<BoardSignal>()
        override fun signalled(signal: BoardSignal) {
            signals += signal
        }
    }

    /** 食い違いの説明と、比べた STRIKE の数。 */
    private fun check(signals: List<BoardSignal>): Pair<List<String>, Int> {
        val problems = mutableListOf<String>()
        var checked = 0
        signals.forEachIndexed { i, strike ->
            if (strike.kind != BoardSignalKind.STRIKE) return@forEachIndexed
            val result = strike.battle ?: run {
                problems += "STRIKE without a battle result: ${strike.text}"
                return@forEachIndexed
            }
            val window = signals.drop(i + 1)
                .takeWhile {
                    it.kind != BoardSignalKind.ACTIVATED && it.kind != BoardSignalKind.ATTACK &&
                        it.kind != BoardSignalKind.STRIKE && it.kind != BoardSignalKind.TURN_START
                }
            val damage = window.filter { it.kind == BoardSignalKind.DAMAGE }
            if (result.damage > 0) {
                val first = damage.firstOrNull()
                if (first == null || first.amount != result.damage || first.playerIndex != result.damagedPlayer) {
                    problems += "${strike.text}: expected ${result.damage} damage to P${result.damagedPlayer}, got " +
                        damage.map { "${it.amount} to P${it.playerIndex}" }
                }
            } else if (damage.isNotEmpty()) {
                problems += "${strike.text}: expected no battle damage, got ${damage.map { it.amount }}"
            }
            if (strike.amount != result.damage) problems += "${strike.text}: amount ${strike.amount} != damage ${result.damage}"
            val lethal = damage.any { d -> d.lifeBefore != null && d.lifeBefore!! - d.amount <= 0 }
            // 比べる範囲が、効果の発動で途切れたか（そこから先は効果が結果を変えてよい）。
            val interrupted = signals.getOrNull(i + 1 + window.size)?.kind == BoardSignalKind.ACTIVATED
            if (!lethal) {
                val destroyed = window.filter { it.kind == BoardSignalKind.DESTROYED }.mapNotNull { it.card }
                if (!interrupted) result.destroyed.forEach { c ->
                    if (destroyed.none { it === c }) problems += "${strike.text}: ${c.card.name} should be destroyed (${result.outcome})"
                }
                result.survived.forEach { c ->
                    if (destroyed.any { it === c }) problems += "${strike.text}: ${c.card.name} should survive"
                }
                destroyed.forEach { c ->
                    if (result.destroyed.none { it === c }) problems += "${strike.text}: ${c.card.name} was destroyed unexpectedly"
                }
            }
            checked++
        }
        return problems to checked
    }

    private fun run(
        seeds: List<Long>,
        library: com.cardforge.model.Library,
        deck: com.cardforge.model.Deck,
        aiIndex: Int? = null,
        maxTurns: Int = 14
    ) {
        val problems = mutableListOf<String>()
        var checked = 0
        val started = System.nanoTime()
        for (seed in seeds) {
            val recorder = Recorder()
            playSeededDuel(
                seed, library, deck, maxTurns = maxTurns, aiIndex = aiIndex, listener = { recorder }, attackBias = 6
            )
            val (p, n) = check(recorder.signals)
            problems += p.map { "seed $seed: $it" }
            checked += n
        }
        println("StrikeAgreementTest: compared $checked strikes in ${(System.nanoTime() - started) / 1_000_000} ms")
        assertTrue("比べた戦闘が少なすぎる: $checked", checked >= 10)
        assertTrue("STRIKE の結果と実際が食い違った:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `the strike result agrees with the damage and destruction that follow, starter deck`() {
        val library = DefaultData.seed()
        run(listOf(3L, 17L, 41L, 97L), library, library.decks.first(), maxTurns = 14)
    }

    @Test
    fun `the strike result agrees with the damage and destruction that follow, stress cards and the AI`() {
        val (library, deck) = StressLibrary.build()
        run(listOf(5L, 8L, 11L), library, deck)
        run(listOf(7L, 19L), library, deck, aiIndex = 1)
    }
}
