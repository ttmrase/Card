package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import java.util.Random

/**
 * 種を決めた自己対戦を1つ打つ。でたらめな答えは [FuzzInteraction]（SelfPlayHarness.kt）に任せ、
 * 問い合わせの間に [wrap] で見張りを挟める。[listener] はログと合図を書いた瞬間に呼ばれる。
 * [atRest] は1手ごと（AI のターンなら1ターンごと）に呼ばれる。
 *
 * B のデッキは、A と同じカードに「・改」を付けた別の名前で組む（[twoSided]）。どちらのカードかが名前で分かる。
 */
fun playSeededDuel(
    seed: Long,
    library: Library,
    deck: Deck,
    maxTurns: Int,
    aiIndex: Int? = null,
    wrap: (GameState, Interaction) -> Interaction = { _, it -> it },
    listener: (GameState) -> GameStateListener? = { null },
    atRest: (GameState, GameEngine, String) -> Unit = { _, _, _ -> },
    /** 攻撃の手を何倍選ばれやすくするか。戦闘を多く見たいときに上げる。 */
    attackBias: Int = 1,
    /** true なら B も同じデッキ（同じ名前のカード）で戦う。CPU 戦のふつうの形。false なら B のカードは別の名前。 */
    mirror: Boolean = false
): GameState {
    val (lib, deckA, deckB) = if (mirror) Triple(library, deck, deck) else twoSided(library, deck)
    val rng = Random(seed)
    val state = GameSetup.build(lib, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
    val cfg = FuzzConfig(maxTurns = maxTurns, aiIndex = aiIndex)
    val fuzz = FuzzInteraction(rng, state, cfg)
    val answers: Interaction = aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) } ?: fuzz
    state.listener = listener(state)
    val engine = GameEngine(state, wrap(state, answers), kotlin.random.Random(seed * 31 + 7))
    val ai = aiIndex?.let { AiController(engine, it) }

    runBlocking {
        var actions = 0
        while (!state.finished && state.turn <= maxTurns && actions < maxTurns * 40) {
            val me = state.turnPlayer
            if (ai != null && me.index == aiIndex) {
                val turn = state.turn
                ai.playTurn()
                atRest(state, engine, "seed $seed T$turn AI")
                if (!state.finished && state.turn == turn) break
                continue
            }
            val moves = mutableListOf<Pair<String, suspend () -> Unit>>()
            engine.activatableCards(me).forEach { c -> moves += "activate ${c.card.name}" to { engine.activateCard(c, me) } }
            me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                if (engine.canNormalSummon(c, me, false)) moves += "summon ${c.card.name}" to { engine.normalSummon(c, me, false) }
                if (engine.canNormalSummon(c, me, true)) moves += "set ${c.card.name}" to { engine.normalSummon(c, me, true) }
            }
            me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c ->
                moves += "setST ${c.card.name}" to { engine.setSpellTrap(c, me) }
            }
            me.monsters.filter { engine.canChangePosition(it, me) }.forEach { c ->
                moves += "position ${c.card.name}" to { engine.changePosition(c, me) }
            }
            me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                repeat(attackBias) {
                    engine.attackTargets().forEach { t -> moves += "attack ${a.card.name}" to { engine.declareAttack(a, t) } }
                    if (engine.canAttackDirectlyWith(a)) moves += "direct ${a.card.name}" to { engine.declareAttack(a, null) }
                }
            }
            // 動きを多く見るため、フェイズを進める・ターンを終えるは控えめに混ぜる。
            repeat(2) { moves += "nextPhase" to { engine.advancePhase() } }
            moves += "endTurn" to { engine.endTurnImmediately() }
            val (label, run) = moves[rng.nextInt(moves.size)]
            fuzz.beginAttempt(label)
            run()
            fuzz.endAttempt()
            actions++
            atRest(state, engine, "seed $seed T${state.turn} P${me.index} '$label'")
        }
    }
    state.listener = null
    return state
}

/** B のデッキを、A と同じカードに「・改」を付けた別名のカードで組んだライブラリ。トークンは共通。 */
fun twoSided(library: Library, deck: Deck): Triple<Library, Deck, Deck> {
    val renamed = HashMap<String, CardDef>()
    deck.cardIds.distinct().forEach { id ->
        val def = library.card(id) ?: return@forEach
        renamed[id] = def.copy(id = newId(), name = def.name + "・改")
    }
    val deckB = deck.copy(id = newId(), name = deck.name + "（B）", cardIds = deck.cardIds.map { renamed[it]?.id ?: it })
    return Triple(library.copy(cards = library.cards + renamed.values, decks = library.decks + deckB), deck, deckB)
}
