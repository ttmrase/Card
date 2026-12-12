package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import java.util.IdentityHashMap
import java.util.Random

// レビュー b2（r-duel-rules）が持ち込んだ自己対戦。playFuzzGame（SelfPlayHarness.kt）の写しで、最後の盤面も返し、
// 決着の後の問い合わせを違反として数え、テストが対局に口を挟める（hook / onNotice）。
// ReviewLibrary は、フェイズの【強制】の効果・「〜まで」のコスト・払っている途中で足りなくなるコスト・デッキを削るコストを足したもの。

class WatchedRun(val result: GameResult, val state: GameState, val notices: List<String>)

/** Extra cards for the review: phase-mandatory effects, "up to" costs, a cost that runs short while paying, mill. */
object ReviewLibrary {
    private val ownMonsterAll = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    fun build(): Pair<Library, Deck> {
        val (base, stress) = StressLibrary.build()
        fun mon(name: String, effect: EffectText, atk: Int = 1400) =
            CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1200, effect = effect)
        fun spell(name: String, effect: EffectText) =
            CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect)
        fun trap(name: String, effect: EffectText) =
            CardDef(id = newId(), name = name, kind = CardKind.TRAP, effect = effect)
        fun one(vararg actions: Action, costs: List<Cost> = emptyList(), mode: ActivationMode = ActivationMode.OPTIONAL,
                conditions: List<Condition> = emptyList(), limited: Boolean = false) =
            EffectText(clauses = listOf(EffectClause(mode = mode, conditions = conditions, costs = costs, actions = actions.toList(),
                limits = if (limited) listOf(UsageLimit()) else emptyList())))

        val extra = listOf(
            // Mandatory at your Main Phase 1, with a cost that may be unpayable.
            mon("徴税の兵", one(DrawAction(PlayerRef.SELF, 1), costs = listOf(DiscardCost(1)), mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.MAIN1), PlayerRef.SELF)))),
            // Mandatory at both End Phases.
            mon("維持費の悪魔", one(DamageAction(PlayerRef.SELF, 300), mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.END), PlayerRef.BOTH)), limited = true), atk = 2200),
            // Mandatory at your Battle Phase.
            mon("戦の太鼓", one(ModifyStatAction(ownMonsterAll, StatKind.ATK, 200), mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.BATTLE), PlayerRef.SELF)))),
            // Mandatory at the opponent's Main Phase 2 with a life cost.
            mon("夜の取り立て", one(DamageAction(PlayerRef.OPPONENT, 200), costs = listOf(PayLifeCost(100)), mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.MAIN2), PlayerRef.OPPONENT)))),
            // "Up to 3" cost.
            spell("あるだけの供物", one(DrawAction(PlayerRef.SELF, 1),
                costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 3, upTo = true), MoveDestination.DECK_BOTTOM)))),
            // A cost that runs short while paying: the first cost grows the second.
            spell("危うい取引", one(DrawAction(PlayerRef.SELF, 1),
                costs = listOf(
                    MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD), MoveDestination.HAND),
                    PayLifeCost(0, amountValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL), multiplier = 900))
                ))),
            // Mill cost.
            spell("山崩し", one(DamageAction(PlayerRef.OPPONENT, 300), costs = listOf(MillCost(2)))),
            // Reveal, then discard two (an opponent's trigger on the reveal can starve the discard).
            spell("見せ札二", one(DrawAction(PlayerRef.SELF, 2),
                costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL)), DiscardCost(2)))),
            trap("覗き見の罠", one(DiscardAction(PlayerRef.OPPONENT, 1, random = true),
                conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.OPPONENT)))),
            // When sent to the graveyard (optional).
            mon("墓守の霊", one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.OPTIONAL,
                conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, selfOnly = true)))),
        )
        val cards = base.cards + extra
        val deck = Deck(id = newId(), name = "review", cardIds = stress.cardIds + extra.flatMap { listOf(it.id, it.id) })
        return base.copy(cards = cards, decks = base.decks + deck) to deck
    }
}

/** Forwards every call, and tells [onPrompt] / [onNotify] first. */
class WatchedInteraction(
    private val inner: Interaction,
    private val onPrompt: (Int, String, PromptInfo) -> Unit,
    private val onNotify: (Int, String) -> Unit
) : Interaction {
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        onPrompt(playerIndex, prompt, info); return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
    }
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        onPrompt(playerIndex, prompt, info); return inner.confirm(playerIndex, prompt, info)
    }
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        onPrompt(playerIndex, prompt, info); return inner.chooseOption(playerIndex, prompt, options, info)
    }
    override suspend fun notify(playerIndex: Int, message: String) {
        onNotify(playerIndex, message); inner.notify(playerIndex, message)
    }
    override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
}

private class WatchedMove(val label: String, val weight: Int, val run: suspend (GameEngine) -> Unit)

fun playWatchedFuzzGame(
    seed: Long,
    library: Library,
    deckA: Deck,
    deckB: Deck,
    cfg: FuzzConfig = FuzzConfig(),
    hook: (GameState, GameEngine, FuzzInteraction) -> Unit = { _, _, _ -> },
    onNotice: (Int, String) -> Unit = { _, _ -> }
): WatchedRun {
    val rng = Random(seed)
    val state = GameSetup.build(
        library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed)
    )
    val fuzz = FuzzInteraction(rng, state, cfg)
    val routed = cfg.aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) }
    val notices = ArrayList<String>()
    val watched = WatchedInteraction(
        routed ?: fuzz,
        onPrompt = { p, prompt, info ->
            if (state.finished) fuzz.violate("prompt-after-finish", "P$p '$prompt' (${info.purpose}) after the duel ended")
        },
        onNotify = { p, m -> notices += "P$p $m"; onNotice(p, m) }
    )
    val engine = GameEngine(state, watched, kotlin.random.Random(seed * 31 + 7))
    val aiPlayer = cfg.aiIndex?.let { AiController(engine, it) }
    hook(state, engine, fuzz)

    val maxTimes = library.cards.flatMap { c ->
        val e = c.effect ?: return@flatMap emptyList<Int>()
        e.limits.map { it.times } + e.clauses.flatMap { cl -> cl.limits.map { it.times } }
    }.maxOrNull()?.coerceAtLeast(1) ?: 1

    val original = IdentityHashMap<CardInstance, Boolean>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { original[it] = true } }

    fun checkBoard(where: String) {
        val seen = IdentityHashMap<CardInstance, String>()
        fun see(c: CardInstance, place: String) {
            val prev = seen.put(c, place)
            if (prev != null) fuzz.violate("card-in-two-places", "$where: ${c.card.name}#${c.uid.take(4)} in $prev and $place")
            if (!c.card.isToken && !original.containsKey(c)) fuzz.violate("unknown-card", "$where: ${c.card.name} in $place")
        }
        for (p in state.players) {
            if (p.monsterZones.size != DeckRules.ZONE_COUNT || p.spellTrapZones.size != DeckRules.ZONE_COUNT) {
                fuzz.violate("zone-size", "$where: P${p.index} zones ${p.monsterZones.size}/${p.spellTrapZones.size}")
            }
            p.monsterZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.mz$i")
                if (c.card.kind != CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: ${c.card.name} in monster zone")
                if (c.faceDown && c.position == Position.ATTACK) fuzz.violate("facedown-attack", "$where: ${c.card.name}")
            }
            p.spellTrapZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.st$i")
                if (c.card.kind == CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: monster ${c.card.name} in spell/trap zone")
            }
            listOf("deck" to p.deck, "hand" to p.hand, "grave" to p.graveyard, "banished" to p.banished).forEach { (n, list) ->
                list.forEach { c ->
                    see(c, "P${p.index}.$n")
                    if (c.card.isToken) fuzz.violate("token-off-field", "$where: token ${c.card.name} in $n")
                    if (c.faceDown) fuzz.violate("facedown-off-field", "$where: ${c.card.name} face-down in $n")
                    if (c.counters.isNotEmpty() || c.atkMod != 0 || c.defMod != 0) {
                        fuzz.soft("state-off-field", c.uid, "$where: ${c.card.name} in $n keeps counters/mods")
                    }
                }
            }
            if (p.life < 0) fuzz.violate("life-negative", "$where: P${p.index} life ${p.life}")
            if (p.normalSummonsUsed < 0 || p.normalSummonsUsed > p.normalSummonLimit) {
                fuzz.violate("normal-summon-count", "$where: P${p.index} used ${p.normalSummonsUsed} of ${p.normalSummonLimit}")
            }
            val counts = HashMap<String, Int>()
            p.activationsThisTurn.forEach { r -> r.limitKeys.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
            counts.filterValues { it > maxTimes }.forEach { (key, n) ->
                fuzz.violate("limit-exceeded", "$where: P${p.index} limit '$key' used $n times (max $maxTimes)")
            }
        }
        original.keys.forEach { c ->
            if (!seen.containsKey(c)) fuzz.violate("card-lost", "$where: ${c.card.name}#${c.uid.take(4)} is nowhere")
        }
        if (state.turn == 1 && state.phase == Phase.BATTLE) fuzz.violate("phase", "$where: battle phase on turn 1")
    }
    fuzz.checkBoard = { checkBoard(it) }

    fun checkAtRest(where: String) {
        checkBoard(where)
        for (p in state.players) {
            if (p.life <= 0 && !state.finished) fuzz.violate("life-zero-not-finished", "$where: P${p.index} life ${p.life}")
            p.spellsAndTraps.filter { !it.faceDown }.forEach { c ->
                val e = c.card.effect
                val stays = e != null && (
                    e.clauses.any { it.mode.isContinuous } ||
                        e.afterActivation == AfterActivation.STAY_ON_FIELD ||
                        e.clauses.any { it.afterActivation == AfterActivation.STAY_ON_FIELD }
                    )
                if (!stays) fuzz.soft("spent-card-on-field", c.uid, "$where: ${c.card.name} is face-up on the field")
            }
        }
    }

    var actions = 0
    var actionsThisTurn = 0
    var lastTurn = state.turn
    try {
        runBlocking {
            checkAtRest("start")
            while (!state.finished && state.turn <= cfg.maxTurns) {
                if (state.turn != lastTurn) {
                    lastTurn = state.turn
                    actionsThisTurn = 0
                }
                val me = state.turnPlayer
                if (aiPlayer != null && me.index == cfg.aiIndex) {
                    val turnBefore = state.turn
                    routed!!.aiPrompts = 0
                    fuzz.beginAttempt("AI turn")
                    aiPlayer.playTurn()
                    fuzz.endAttempt()
                    actions++
                    checkAtRest("after the AI's turn $turnBefore")
                    if (!state.finished && state.turn == turnBefore) {
                        fuzz.violate("ai-turn-stuck", "the AI's turn $turnBefore did not end (phase ${state.phase})")
                        break
                    }
                    if (fuzz.hard > 20) break
                    continue
                }
                val moves = ArrayList<WatchedMove>()
                if (actionsThisTurn >= cfg.maxActionsPerTurn) {
                    moves += WatchedMove("endTurn(forced)", 1) { it.endTurnImmediately() }
                } else {
                    engine.activatableCards(me).forEach { c ->
                        moves += WatchedMove("activate ${c.card.name}#${c.uid.take(4)}", 4) { it.activateCard(c, me) }
                    }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (engine.canNormalSummon(c, me, false)) moves += WatchedMove("summon ${c.card.name}#${c.uid.take(4)}", 4) { it.normalSummon(c, me, false) }
                        if (engine.canNormalSummon(c, me, true)) moves += WatchedMove("setMonster ${c.card.name}#${c.uid.take(4)}", 2) { it.normalSummon(c, me, true) }
                    }
                    me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c ->
                        moves += WatchedMove("setST ${c.card.name}#${c.uid.take(4)}", 2) { it.setSpellTrap(c, me) }
                    }
                    me.monsters.filter { engine.canChangePosition(it, me) }.forEach { c ->
                        moves += WatchedMove("changePos ${c.card.name}#${c.uid.take(4)}", 1) { it.changePosition(c, me) }
                    }
                    me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                        engine.attackTargets().forEach { t ->
                            moves += WatchedMove("attack ${a.card.name} -> ${t.card.name}", 4) { it.declareAttack(a, t) }
                        }
                        if (engine.canAttackDirectlyWith(a)) moves += WatchedMove("attack ${a.card.name} -> direct", 6) { it.declareAttack(a, null) }
                    }
                    if (rng.nextDouble() < cfg.illegalChance) {
                        val any = (me.hand + me.monsters + me.spellsAndTraps + me.graveyard)
                        if (any.isNotEmpty()) {
                            val c = any[rng.nextInt(any.size)]
                            moves += WatchedMove("activate(unchecked) ${c.card.name}#${c.uid.take(4)}", 3) { it.activateCard(c, me) }
                        }
                    }
                    moves += WatchedMove("nextPhase", 5) { it.advancePhase() }
                    moves += WatchedMove("endTurn", 2) { it.endTurnImmediately() }
                }
                val total = moves.sumOf { it.weight }
                var roll = rng.nextInt(total)
                val move = moves.first { roll -= it.weight; roll < 0 }
                actions++
                actionsThisTurn++
                fuzz.beginAttempt(move.label)
                move.run(engine)
                fuzz.endAttempt()
                checkAtRest("after '${move.label}' (turn ${state.turn})")
                if (fuzz.hard > 20) break
            }
        }
    } catch (t: Throwable) {
        val top = t.stackTrace.take(12).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
        fuzz.violate("exception", "${t::class.simpleName}: ${t.message} at $top")
    }
    if (!state.finished && cfg.maxTurns >= 300 && fuzz.violations.none { it.kind == "exception" } && fuzz.hard <= 20) {
        fuzz.violate("no-termination", "not finished after turn ${state.turn}, $actions actions")
    }
    return WatchedRun(GameResult(seed, state.turn, actions, state.finished, fuzz.violations, fuzz.trace, fuzz.stats), state, notices)
}
