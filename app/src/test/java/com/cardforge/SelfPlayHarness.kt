package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import java.util.IdentityHashMap
import java.util.Random

/**
 * 乱数で動く2人のプレイヤーに、本物のエンジンでデュエルを打たせる（自己対戦）。
 * 1手ごと・問い合わせごとに盤面の決まりを確かめ、破れたら種（seed）と直前の手順を残す。
 *
 * 種を決めると、配られる手札（[GameSetup.build] の乱数）、エンジンのシャッフル（[GameEngine] の乱数）、
 * プレイヤーの手と答えがすべて決まるので、同じデュエルを何度でも再現できる。[SelfPlayTest] から使う。
 * もとはエンジンの流れのレビュー（r4）で作られた道具。
 */

class FuzzConfig(
    val cancelChance: Double = 0.35,
    val declineChance: Double = 0.5,
    val skipFlagChance: Double = 0.1,
    val illegalChance: Double = 0.02,
    val maxTurns: Int = 400,
    val maxActionsPerTurn: Int = 30,
    /** 1 なら、プレイヤー1を本物の AI（AiController と AiInteraction）に打たせる。 */
    val aiIndex: Int? = null,
    /** 盤面を変えないはずの関数（理由・状態の説明）を、問い合わせのたびに呼んで確かめる。 */
    val readOnlyChecks: Boolean = false
)

class Violation(val kind: String, val detail: String)

private val CANCEL_NOTICES = setOf("発動をやめた。", "召喚をやめた。", "セットをやめた。")

/** 盤面を、比べられる形（項目名 → 値）に写す。 */
fun snapshot(state: GameState): Map<String, String> {
    val out = linkedMapOf<String, String>()
    fun inst(c: CardInstance?): String = if (c == null) "-" else buildString {
        append(c.card.name).append('#').append(c.uid.take(4))
        append(if (c.faceDown) " fd" else " fu").append(' ').append(c.position)
        if (c.atkMod != 0 || c.defMod != 0) append(" mod=").append(c.atkMod).append('/').append(c.defMod)
        if (c.counters.isNotEmpty()) append(" ctr=").append(c.counters.toSortedMap())
        if (c.revealedUntilTurn != -1) append(" rev=").append(c.revealedUntilTurn)
        if (c.setOnTurn != -1) append(" set=").append(c.setOnTurn)
        if (c.summonedOnTurn != -1) append(" sum=").append(c.summonedOnTurn)
        if (c.hasAttacked) append(" attacked")
        if (c.positionChangedThisTurn) append(" posChanged")
        if (c.attackLockedThisTurn) append(" locked")
        if (c.turnProtections.isNotEmpty()) append(" prot=").append(c.turnProtections.toList())
        if (c.summonedByUid != null) append(" by=").append(c.summonedByUid!!.take(4))
    }
    out["turn"] = "${state.turn}/${state.turnPlayerIndex}/${state.phase}/fin=${state.finished}/win=${state.winnerIndex}"
    for (p in state.players) {
        val k = "p${p.index}"
        out["$k.life"] = p.life.toString()
        out["$k.normalSummon"] = "${p.normalSummonsUsed}/${p.normalSummonLimit}"
        out["$k.activations"] = p.activationsThisTurn.joinToString(";") {
            "${it.cardName}#${it.instanceUid.take(4)}:${it.clauseIndex}:${it.limitKeys}"
        }
        out["$k.restrictions"] = p.restrictions.joinToString(";")
        out["$k.permissions"] = p.permissions.joinToString(";")
        out["$k.deck"] = p.deck.joinToString(",") { inst(it) }
        out["$k.hand"] = p.hand.joinToString(",") { inst(it) }
        out["$k.grave"] = p.graveyard.joinToString(",") { inst(it) }
        out["$k.banished"] = p.banished.joinToString(",") { inst(it) }
        p.monsterZones.forEachIndexed { i, c -> out["$k.mz$i"] = inst(c) }
        p.spellTrapZones.forEachIndexed { i, c -> out["$k.st$i"] = inst(c) }
    }
    out["log.tail"] = state.log.takeLast(60).joinToString(" | ")
    out["signals"] = state.signals.lastOrNull()?.id?.toString() ?: "none"
    out["events"] = state.eventsThisTurn.size.toString()
    return out
}

fun diff(a: Map<String, String>, b: Map<String, String>): List<String> =
    (a.keys + b.keys).distinct().filter { a[it] != b[it] }.map { "$it: [${a[it]}] -> [${b[it]}]" }

/** 乱数で答える相手。やめられる問い合わせは、ときどきやめる。 */
class FuzzInteraction(
    private val rng: Random,
    private val state: GameState,
    private val cfg: FuzzConfig
) : Interaction {

    val trace = ArrayList<String>()
    val violations = ArrayList<Violation>()
    val stats = sortedMapOf<String, Int>()

    /** いまの「試み」の前の盤面。 */
    private var base: Map<String, String> = emptyMap()
    private var baseLabel = ""

    private class PendingCancel(val base: Map<String, String>, val label: String, val what: String)

    private var pendingCancel: PendingCancel? = null

    /** 問い合わせのたびに呼ぶ盤面の検査。外から差し込む。 */
    var checkBoard: (String) -> Unit = {}

    private val skipTurn = IntArray(2) { -1 }

    var snapshotNanos = 0L

    private fun snap(): Map<String, String> {
        val t = System.nanoTime()
        val r = snapshot(state)
        snapshotNanos += System.nanoTime() - t
        return r
    }

    private fun count(key: String) {
        stats[key] = (stats[key] ?: 0) + 1
    }

    var hard = 0
    private val softSeen = HashSet<String>()

    fun violate(kind: String, detail: String) {
        hard++
        violations += Violation(kind, detail)
        trace += "!! VIOLATION $kind: $detail"
    }

    /** 今回の変更より前からある癖。1ゲームにつき、同じものは1度だけ記録し、打ち切りの数には入れない。 */
    fun soft(kind: String, key: String, detail: String) {
        if (!softSeen.add("$kind/$key")) return
        violations += Violation(kind, detail)
        trace += "!! VIOLATION $kind: $detail"
    }

    var lastMove = ""

    fun beginAttempt(label: String) {
        if (pendingCancel != null) {
            violate("cancel-not-acknowledged", "new action '$label' started while cancel of ${pendingCancel!!.what} was pending")
            pendingCancel = null
        }
        base = snap()
        baseLabel = label
        lastMove = label
        promptsInAttempt = 0
        trace += "T${state.turn} ${state.phase} P${state.turnPlayerIndex} >> $label"
    }

    fun endAttempt() {
        val p = pendingCancel
        if (p != null) {
            // 応答の問い合わせは、戻る回数の上限に達すると通知なしで終わる。それ以外は通知が要る。
            violate("cancel-not-acknowledged", "action '${p.label}' ended without a cancel notice after cancelling ${p.what}")
            val d = diff(p.base, snap())
            if (d.isNotEmpty()) violate("cancel-changed-state", "after cancelling ${p.what} in '${p.label}': $d")
            pendingCancel = null
        }
    }

    private var promptsInAttempt = 0

    private fun onPrompt(kind: String, playerIndex: Int, prompt: String, info: PromptInfo, extra: String) {
        if (++promptsInAttempt > 400) throw IllegalStateException("stuck: more than 400 prompts in one action ($baseLabel)")
        count("prompt.$kind.${info.purpose}${if (info.cancellable) ".cancellable" else ""}")
        val p = pendingCancel
        if (p != null) {
            violate(
                "cancel-ignored",
                "cancelled ${p.what} in '${p.label}', but the next thing was another prompt: $kind '$prompt' ${info.purpose}"
            )
            pendingCancel = null
        }
        if (playerIndex !in 0..1) violate("prompt-player", "$kind '$prompt' for player $playerIndex")
        if (info.purpose == PromptPurpose.RESPONSE && skipsResponses(playerIndex)) {
            violate("skip-flag-ignored", "RESPONSE prompt '$prompt' for P$playerIndex although the skip flag is set")
        }
        if (info.purpose == PromptPurpose.PHASE_ACTIVATION && playerIndex != state.turnPlayerIndex &&
            skipsResponses(playerIndex)
        ) {
            violate("skip-flag-ignored", "PHASE prompt '$prompt' for P$playerIndex although the skip flag is set")
        }
        if (info.purpose == PromptPurpose.RESPONSE || info.purpose == PromptPurpose.PHASE_ACTIVATION ||
            info.purpose == PromptPurpose.OPTIONAL_TRIGGER
        ) {
            base = snap()
            baseLabel = "$baseLabel / ${info.purpose} '$prompt'"
        }
        checkBoard("at prompt $kind '$prompt' (${info.purpose})")
        trace += "    ? P$playerIndex $kind [${info.purpose}${if (info.cancellable) ",cancellable" else ""}" +
            "${info.subject?.let { ",subj=" + it.card.name } ?: ""}] $prompt $extra"
    }

    private fun cancel(what: String) {
        count("cancel")
        pendingCancel = PendingCancel(base, baseLabel, what)
        trace += "      = CANCEL"
    }

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int,
        subject: CardInstance?
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo(subject = subject))

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int,
        info: PromptInfo
    ): List<CardInstance> {
        onPrompt(
            "cards", playerIndex, prompt, info,
            "min=$min max=$max of ${candidates.map { it.card.name }}"
        )
        if (min > max) violate("prompt-range", "'$prompt' min=$min > max=$max")
        if (min > candidates.size) {
            violate("prompt-unsatisfiable", "'$prompt' (${info.purpose}) wants min=$min but offers ${candidates.size} cards")
        }
        if (candidates.isEmpty()) violate("prompt-empty", "'$prompt' (${info.purpose}) offers no cards")
        val ids = IdentityHashMap<CardInstance, Boolean>()
        candidates.forEach { if (ids.put(it, true) != null) violate("prompt-duplicate", "'$prompt' lists ${it.card.name} twice") }

        if (info.cancellable && (candidates.isEmpty() || rng.nextDouble() < cfg.cancelChance)) {
            cancel("cards '$prompt' (${info.purpose}, subj=${info.subject?.card?.name})")
            return emptyList()
        }
        val isOffer = info.purpose == PromptPurpose.RESPONSE || info.purpose == PromptPurpose.PHASE_ACTIVATION
        if (isOffer && rng.nextDouble() < cfg.skipFlagChance) {
            skipTurn[playerIndex] = state.turn
            count("skipFlagSet")
            trace += "      = decline for this turn"
            return emptyList()
        }
        val upper = minOf(max, candidates.size)
        val lower = minOf(min, upper)
        val n = when {
            lower == 0 && rng.nextDouble() < cfg.declineChance -> 0
            upper <= lower -> lower
            else -> maxOf(lower, 1) + rng.nextInt(upper - maxOf(lower, 1) + 1)
        }
        val pool = candidates.toMutableList()
        val picked = ArrayList<CardInstance>()
        repeat(n) { picked += pool.removeAt(rng.nextInt(pool.size)) }
        trace += "      = ${picked.map { it.card.name }}"
        return picked
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean =
        confirm(playerIndex, prompt, PromptInfo())

    override suspend fun confirm(playerIndex: Int, prompt: String, subject: CardInstance?): Boolean =
        confirm(playerIndex, prompt, PromptInfo(subject = subject))

    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        onPrompt("confirm", playerIndex, prompt, info, "")
        val answer = rng.nextBoolean()
        trace += "      = $answer"
        return answer
    }

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>): Int =
        chooseOption(playerIndex, prompt, options, PromptInfo())

    override suspend fun chooseOption(
        playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo
    ): Int {
        onPrompt("option", playerIndex, prompt, info, "$options")
        if (options.isEmpty()) violate("prompt-empty", "'$prompt' (${info.purpose}) offers no options")
        if (info.optionTexts.isNotEmpty() && info.optionTexts.size != options.size) {
            violate("prompt-texts", "'$prompt' has ${options.size} options but ${info.optionTexts.size} texts")
        }
        if (info.cancellable && rng.nextDouble() < cfg.cancelChance) {
            cancel("option '$prompt' (${info.purpose}, subj=${info.subject?.card?.name})")
            return Interaction.OPTION_CANCELLED
        }
        val answer = if (options.isEmpty()) 0 else rng.nextInt(options.size)
        trace += "      = $answer"
        return answer
    }

    override suspend fun notify(playerIndex: Int, message: String) {
        trace += "    ! P$playerIndex $message"
        if (message in CANCEL_NOTICES) {
            val p = pendingCancel
            if (p == null) {
                violate("cancel-notice-unexpected", "'$message' without a cancel from the player")
                return
            }
            pendingCancel = null
            val d = diff(p.base, snap())
            if (d.isNotEmpty()) {
                violate("cancel-changed-state", "after cancelling ${p.what} in '${p.label}': $d")
            }
        }
    }

    override fun skipsResponses(playerIndex: Int): Boolean = skipTurn[playerIndex] == state.turn
}

/** プレイヤー [aiIndex] への問い合わせを本物の AI に答えさせ、その答えが問い合わせの範囲に収まっているかを見る。 */
class AiRouted(
    private val fuzz: FuzzInteraction,
    private val ai: Interaction,
    private val aiIndex: Int
) : Interaction {
    var aiPrompts = 0

    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
    ): List<CardInstance> {
        if (playerIndex != aiIndex) return fuzz.chooseCards(playerIndex, prompt, candidates, min, max, info)
        if (++aiPrompts > 3000) throw IllegalStateException("stuck: AI was asked more than 3000 times in one turn")
        val answer = ai.chooseCards(playerIndex, prompt, candidates, min, max, info)
        fuzz.trace += "    ? AI cards [${info.purpose}${if (info.cancellable) ",cancellable" else ""}] $prompt min=$min max=$max of ${candidates.map { it.card.name }} = ${answer.map { it.card.name }}"
        val distinct = java.util.IdentityHashMap<CardInstance, Boolean>().also { m -> answer.forEach { m[it] = true } }.size
        if (answer.size > max || distinct != answer.size || answer.any { a -> candidates.none { it === a } }) {
            fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min max=$max, ${candidates.size} offered, AI answered ${answer.map { it.card.name }}")
        }
        if (answer.size < min && candidates.size >= min) {
            fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min, AI answered only ${answer.size}")
        }
        return answer
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        if (playerIndex != aiIndex) return fuzz.confirm(playerIndex, prompt, info)
        aiPrompts++
        return ai.confirm(playerIndex, prompt, info)
    }

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
        chooseOption(playerIndex, prompt, options, PromptInfo())

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        if (playerIndex != aiIndex) return fuzz.chooseOption(playerIndex, prompt, options, info)
        aiPrompts++
        val answer = ai.chooseOption(playerIndex, prompt, options, info)
        if (answer !in options.indices) fuzz.violate("ai-illegal-answer", "'$prompt' ${options.size} options, AI answered $answer")
        return answer
    }

    override suspend fun notify(playerIndex: Int, message: String) {
        if (playerIndex != aiIndex) fuzz.notify(playerIndex, message) else fuzz.trace += "    ! AI $message"
    }

    override fun skipsResponses(playerIndex: Int) = playerIndex != aiIndex && fuzz.skipsResponses(playerIndex)
}

class GameResult(
    val seed: Long,
    val turns: Int,
    val actions: Int,
    val finished: Boolean,
    val violations: List<Violation>,
    val trace: List<String>,
    val stats: Map<String, Int>
)

private sealed interface Move {
    val label: String
}

private class M(override val label: String, val weight: Int, val run: suspend (GameEngine) -> Unit) : Move

/** 1ゲームを最後まで打つ。 */
fun playFuzzGame(
    seed: Long,
    library: Library,
    deckA: Deck,
    deckB: Deck,
    cfg: FuzzConfig = FuzzConfig()
): GameResult {
    val rng = Random(seed)
    val state = GameSetup.build(
        library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed)
    )
    val fuzz = FuzzInteraction(rng, state, cfg)
    val routed = cfg.aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) }
    val engine = GameEngine(state, routed ?: fuzz, kotlin.random.Random(seed * 31 + 7))
    val aiPlayer = cfg.aiIndex?.let { AiController(engine, it) }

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
            if (!c.card.isToken && !original.containsKey(c)) {
                fuzz.violate("unknown-card", "$where: ${c.card.name} in $place was not in either deck")
            }
        }
        for (p in state.players) {
            if (p.monsterZones.size != DeckRules.ZONE_COUNT || p.spellTrapZones.size != DeckRules.ZONE_COUNT) {
                fuzz.violate("zone-size", "$where: P${p.index} zones ${p.monsterZones.size}/${p.spellTrapZones.size}")
            }
            p.monsterZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.mz$i")
                if (c.card.kind != CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: ${c.card.name} (${c.card.kind}) in monster zone")
                if (c.faceDown && c.position == Position.ATTACK) fuzz.violate("facedown-attack", "$where: ${c.card.name} face-down in attack position")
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
    fun readOnlyChecks(where: String) {
        val before = snapshot(state)
        try {
            for (p in state.players) {
                val usable = engine.activatableCards(p)
                val all = p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished
                for (c in all) {
                    val refusal = engine.activationRefusal(c, p)
                    val can = usable.any { it === c }
                    if (can != (refusal == null)) {
                        fuzz.violate("refusal-mismatch", "$where: ${c.card.name} activatable=$can but activationRefusal=${refusal?.text}")
                    }
                    if (refusal != null && refusal.text.isBlank()) fuzz.violate("refusal-blank", "$where: ${c.card.name}")
                    for (asSet in listOf(false, true)) {
                        val why = engine.whyCannotNormalSummon(c, p, asSet)
                        if ((why == null) != engine.canNormalSummon(c, p, asSet)) {
                            fuzz.violate("refusal-mismatch", "$where: ${c.card.name} canNormalSummon(asSet=$asSet)=${why == null} disagrees")
                        }
                    }
                    if ((engine.whyCannotSetSpellTrap(c, p) == null) != engine.canSetSpellTrap(c, p)) {
                        fuzz.violate("refusal-mismatch", "$where: ${c.card.name} canSetSpellTrap disagrees")
                    }
                    if ((engine.whyCannotChangePosition(c, p) == null) != engine.canChangePosition(c, p)) {
                        fuzz.violate("refusal-mismatch", "$where: ${c.card.name} canChangePosition disagrees")
                    }
                    if ((engine.whyCannotAttack(c) == null) != engine.canAttack(c)) {
                        fuzz.violate("refusal-mismatch", "$where: ${c.card.name} canAttack disagrees")
                    }
                    engine.whyCannotAttackDirectly(c)
                    engine.whyCannotFlipSummon(c, p)
                    engine.clauseTexts(c)
                    for (viewer in listOf(null, state.players[0], state.players[1])) engine.statusOf(c, viewer)
                }
                for (viewer in listOf(null, state.players[0], state.players[1])) engine.playerStatus(p, viewer)
            }
        } catch (t: Throwable) {
            val top = t.stackTrace.take(8).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
            fuzz.violate("readonly-exception", "$where: ${t::class.simpleName}: ${t.message} at $top")
        }
        val d = diff(before, snapshot(state))
        if (d.isNotEmpty()) fuzz.violate("readonly-changed-state", "$where: $d")
    }
    fuzz.checkBoard = {
        checkBoard(it)
        if (cfg.readOnlyChecks) readOnlyChecks(it)
    }

    fun checkAtRest(where: String) {
        checkBoard(where)
        if (cfg.readOnlyChecks) readOnlyChecks(where)
        for (p in state.players) {
            if (p.life <= 0 && !state.finished) fuzz.violate("life-zero-not-finished", "$where: P${p.index} life ${p.life}")
            // 発動を終えた通常の魔法・罠が、表のまま場に残っていないか。
            p.spellsAndTraps.filter { !it.faceDown }.forEach { c ->
                val e = c.card.effect
                val stays = e != null && (
                    e.clauses.any { it.mode.isContinuous } ||
                        e.afterActivation == AfterActivation.STAY_ON_FIELD ||
                        e.clauses.any { it.afterActivation == AfterActivation.STAY_ON_FIELD }
                    )
                if (!stays) fuzz.soft("spent-card-on-field", c.uid, "$where: ${c.card.name} is face-up on the field with nothing keeping it there")
            }
        }
    }

    var tEnum = 0L
    var tRun = 0L
    var tCheck = 0L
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
                val t0 = System.nanoTime()
                val moves = ArrayList<M>()
                if (actionsThisTurn >= cfg.maxActionsPerTurn) {
                    moves += M("endTurn(forced)", 1) { it.endTurnImmediately() }
                } else {
                    engine.activatableCards(me).forEach { c ->
                        moves += M("activate ${c.card.name}#${c.uid.take(4)}", 4) { it.activateCard(c, me) }
                    }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (engine.canNormalSummon(c, me, false)) {
                            moves += M("summon ${c.card.name}#${c.uid.take(4)}", 4) { it.normalSummon(c, me, false) }
                        }
                        if (engine.canNormalSummon(c, me, true)) {
                            moves += M("setMonster ${c.card.name}#${c.uid.take(4)}", 2) { it.normalSummon(c, me, true) }
                        }
                    }
                    me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c ->
                        moves += M("setST ${c.card.name}#${c.uid.take(4)}", 2) { it.setSpellTrap(c, me) }
                    }
                    me.monsters.filter { engine.canChangePosition(it, me) }.forEach { c ->
                        moves += M("changePos ${c.card.name}#${c.uid.take(4)}", 1) { it.changePosition(c, me) }
                    }
                    me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                        engine.attackTargets().forEach { t ->
                            moves += M("attack ${a.card.name} -> ${t.card.name}", 4) { it.declareAttack(a, t) }
                        }
                        if (engine.canAttackDirectlyWith(a)) {
                            moves += M("attack ${a.card.name} -> direct", 6) { it.declareAttack(a, null) }
                        }
                    }
                    if (rng.nextDouble() < cfg.illegalChance) {
                        val any = (me.hand + me.monsters + me.spellsAndTraps + me.graveyard)
                        if (any.isNotEmpty()) {
                            val c = any[rng.nextInt(any.size)]
                            moves += M("activate(unchecked) ${c.card.name}#${c.uid.take(4)}", 3) { it.activateCard(c, me) }
                        }
                    }
                    moves += M("nextPhase", 5) { it.advancePhase() }
                    moves += M("endTurn", 2) { it.endTurnImmediately() }
                }
                val total = moves.sumOf { it.weight }
                var roll = rng.nextInt(total)
                val move = moves.first { roll -= it.weight; roll < 0 }
                actions++
                actionsThisTurn++
                val t1 = System.nanoTime()
                fuzz.beginAttempt(move.label)
                move.run(engine)
                fuzz.endAttempt()
                val t2 = System.nanoTime()
                checkAtRest("after '${move.label}' (turn ${state.turn})")
                tEnum += t1 - t0; tRun += t2 - t1; tCheck += System.nanoTime() - t2
                if (fuzz.hard > 20) break
            }
        }
    } catch (t: Throwable) {
        val top = t.stackTrace.take(12).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
        fuzz.violate("exception", "${t::class.simpleName}: ${t.message} at $top")
    }
    if (!state.finished && cfg.maxTurns >= 300 &&
        fuzz.violations.none { it.kind == "exception" } && fuzz.hard <= 20
    ) {
        fuzz.violate("no-termination", "not finished after turn ${state.turn}, $actions actions")
    }
    fuzz.stats["time.enumerate.ms"] = (tEnum / 1_000_000).toInt()
    fuzz.stats["time.run.ms"] = (tRun / 1_000_000).toInt()
    fuzz.stats["time.check.ms"] = (tCheck / 1_000_000).toInt()
    fuzz.stats["time.snapshot.ms"] = (fuzz.snapshotNanos / 1_000_000).toInt()
    return GameResult(seed, state.turn, actions, state.finished, fuzz.violations, fuzz.trace, fuzz.stats)
}

/** 破れた決まりを、種と直前の手順つきで読める形にする。テストの失敗の文に使う。 */
fun describeFailures(results: List<GameResult>, traceLines: Int = 30): String = buildString {
    for (r in results.filter { it.violations.isNotEmpty() }) {
        appendLine("== seed ${r.seed}: ${r.violations.size} violations (turn ${r.turns}, ${r.actions} actions)")
        r.violations.distinctBy { it.kind }.forEach { appendLine("   ${it.kind}: ${it.detail.take(300)}") }
        val first = r.violations.first().kind
        val at = r.trace.indexOfFirst { it.startsWith("!! VIOLATION $first") }.coerceAtLeast(0)
        appendLine("   -- trace before the first one")
        r.trace.subList(maxOf(0, at - traceLines), minOf(r.trace.size, at + 1)).forEach { appendLine("   $it") }
    }
}
