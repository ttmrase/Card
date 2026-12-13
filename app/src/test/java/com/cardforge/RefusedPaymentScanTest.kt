package com.cardforge

import com.cardforge.game.*
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review b2 (R4-08, r5-03): seeded self-play with one more invariant: an activation that was refused because its cost
 * could not be paid leaves the board as it was when it was declared (apart from the card going back), and the screen got
 * no signal from it. Payments kept on purpose (an event happened while paying: FAILED_AFTER_PAYING) are counted, not failed.
 *
 * The reviewer's run (270 games) found the leak only in the review deck, seed 49: 「危うい取引」 adds a card from the
 * graveyard to the hand, then cannot pay 900 x (cards in hand) life, and the payment is rolled back. This keeps that game.
 * Since review b4 (R3-1: a draw or discard the deck or hand cannot cover is no longer offered) seed 49 plays differently
 * and no longer reaches a refused payment; seeds 3, 26 and 48 (seeds 1-80 scanned) do, so they are played as well.
 *
 * Since review b5 (F5-2: the list pays the costs in order on a what-if board, so a later cost is read after the earlier
 * ones, as the payment reads it), no listed activation is refused and rolled back any more in these games (seeds 1-120
 * scanned: none; the only refusals left were kept on purpose after a 「見せた場合」 trigger, seeds 4, 16, 57, and those are
 * gone too since F5-8 holds REVEALED until the payment ends). The scan now asserts exactly that: no rolled-back refusal
 * of a listed card, and, for any refusal that does happen, nothing left behind. The rollback itself is forced in
 * [CostSignalTest] through the clause entry, which does not ask the list.
 */
class RefusedPaymentScanTest {

    private class Decl(val card: CardInstance, val board: Map<String, String>, val signals: Int, val events: Int)

    private fun board(state: GameState, without: CardInstance): Map<String, String> {
        val out = linkedMapOf<String, String>()
        fun c(x: CardInstance?): String = when {
            x == null || x === without -> "-"
            else -> "${x.card.name}#${x.uid.take(4)} fd=${x.faceDown} ${x.position} mod=${x.atkMod}/${x.defMod} ctr=${x.counters.toSortedMap()} " +
                "rev=${x.revealedUntilTurn} set=${x.setOnTurn} sum=${x.summonedOnTurn} att=${x.hasAttacked} pos=${x.positionChangedThisTurn} " +
                "lock=${x.attackLockedThisTurn} prot=${x.turnProtections.toList()} by=${x.summonedByUid?.take(4)} sc=${x.statChanges.size}"
        }
        for (p in state.players) {
            out["p${p.index}.life"] = p.life.toString()
            out["p${p.index}.ns"] = "${p.normalSummonsUsed}/${p.normalSummonLimit}"
            out["p${p.index}.act"] = p.activationsThisTurn.joinToString { "${it.instanceUid.take(4)}:${it.clauseIndex}" }
            out["p${p.index}.restr"] = p.restrictions.size.toString()
            out["p${p.index}.deck"] = p.deck.filter { it !== without }.joinToString { c(it) }
            out["p${p.index}.hand"] = p.hand.filter { it !== without }.joinToString { c(it) }
            out["p${p.index}.grave"] = p.graveyard.filter { it !== without }.joinToString { c(it) }
            out["p${p.index}.ban"] = p.banished.filter { it !== without }.joinToString { c(it) }
            p.monsterZones.forEachIndexed { i, x -> out["p${p.index}.mz$i"] = c(x) }
            p.spellTrapZones.forEachIndexed { i, x -> out["p${p.index}.st$i"] = c(x) }
        }
        out["turn"] = "${state.turn}/${state.phase}"
        return out
    }

    @Test
    fun `a refused payment leaves nothing behind, not even a signal`() {
        val (r4Lib, r4Deck) = ReviewLibrary.build()
        val report = StringBuilder()
        var refused = 0
        var keptOnPurpose = 0
        var problems = 0
        val games = listOf(
            Triple("review", r4Lib to r4Deck, listOf(3L, 4L, 16L, 26L, 48L, 49L, 57L))
        )
        for ((name, libDeck, seeds) in games) for (seed in seeds) {
            val (lib, deck) = libDeck
            val stack = ArrayList<Decl>()
            var stateRef: GameState? = null
            var signals = 0
            val run = playWatchedFuzzGame(
                seed, lib, deck, deck,
                FuzzConfig(maxTurns = 24, cancelChance = 0.6),
                hook = { state, _, _ ->
                    stateRef = state
                    state.listener = object : GameStateListener {
                        override fun logged(entry: LogEntry) {
                            if (entry.kind == LogKind.ACTIVATE && entry.text.endsWith("を発動。") && entry.cards.isNotEmpty()) {
                                val card = entry.cards.first().card
                                stack += Decl(card, board(state, card), signals, state.eventsThisTurn.size)
                            }
                        }

                        override fun signalled(signal: BoardSignal) {
                            signals++
                        }
                    }
                },
                onNotice = { _, message ->
                    val state = stateRef ?: return@playWatchedFuzzGame
                    if (!message.endsWith("：【コスト】を支払えなかった。")) return@playWatchedFuzzGame
                    val decl = stack.lastOrNull { message.startsWith("「${it.card.card.name}」") } ?: return@playWatchedFuzzGame
                    stack.remove(decl)
                    refused++
                    if (state.eventsThisTurn.size != decl.events) {
                        keptOnPurpose++
                        return@playWatchedFuzzGame
                    }
                    val now = board(state, decl.card)
                    val diff = (now.keys + decl.board.keys).distinct().filter { now[it] != decl.board[it] }
                        .map { "$it: [${decl.board[it]}] -> [${now[it]}]" }
                    if (diff.isNotEmpty() || signals != decl.signals) {
                        problems++
                        report.appendLine("$name seed $seed turn ${state.turn}: $message")
                        report.appendLine("   signals since declaration: ${signals - decl.signals}; " +
                            "last: ${state.signals.takeLast(signals - decl.signals).map { "${it.kind} ${it.text}" }}")
                        diff.forEach { report.appendLine("   $it") }
                    }
                }
            )
            val hard = run.result.violations.filter { it.kind != "state-off-field" && it.kind != "spent-card-on-field" }
            if (hard.isNotEmpty()) {
                report.appendLine("$name seed $seed: violations ${hard.map { it.kind }.distinct()}")
                hard.distinctBy { it.kind }.forEach { report.appendLine("   ${it.kind}: ${it.detail.take(300)}") }
                problems++
            }
        }
        val summary = "refused payments: $refused (kept on purpose after an event: $keptOnPurpose), problems: $problems\n$report"
        // A listed activation is never refused with a rolled-back payment: the list and the payment read the costs the same way.
        assertTrue(summary, refused - keptOnPurpose == 0)
        assertTrue(summary.take(6000), problems == 0)
    }
}
