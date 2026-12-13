package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.IdentityHashMap

/**
 * 「決して働かない」注意（[IssueCode.neverWorks]）が本当にそうかを、生成したカード（[RgCardGen]）の自己対戦で確かめる。
 *
 * 注意が出たカードを多めに入れたデッキで対戦し、注意が言うこと（下の [NeverWorksClaims]）が一度でも破られたら
 * 「間違った注意」として失敗する。破られ方は、対戦の中で見える形にしてある：
 * - 効果ごと発動しない（effectNeverRuns）：その効果の発動の記録（[ActivationRecord]、カードの発動は [CARD_ACTIVATION]）が付かない。
 * - 永続の効果の、発動したときにだけ行う処理・場合分け：その永続の効果に発動の記録が付かない（処理が行われるのは発動した効果だけ）。
 * - 効果の付与（永続でない効果の中・付与の中の付与）：その与える効果が、どのカードの効果（[GameEngine.effectOf]）にも現れない。
 * - 処理の差し替え（永続でない効果の中）：そのカードを出どころにする「代わりに」が、どのカードの状態（statusOf）にも出ない。
 * - フィールドにしか効かない処理・相手のカードを発動する処理（処理だけが何もしない場合）：場の外のカードに増減・カウンター・
 *   耐性・攻撃の封じ・裏側が残らない。「発動するカードを選択」に、選ぶ人のものでないカードが並ばない。
 * - 与える効果の中の問題：受け取ったカードの、その与えた効果に発動の記録が付かない。
 *
 * 逆向きの一覧（注意は出ないのに、どの対戦でも一度も働かなかった効果）も、報告に書く（大きな実行のとき）。
 *
 * - [`never-works warnings hold in seeded self-play`]：いつも回る小さな実行（2組・数戦）。
 * - [`never-works warnings hold over at least 3000 generated cards`]：環境変数 NW_SETS があるときだけ。
 *   例：`NW_SETS=75 NW_GAMES=4 ./gradlew :app:cleanTestDebugUnitTest :app:testDebugUnitTest --no-build-cache --tests 'com.cardforge.NeverWorksSoundnessTest'`
 *   （NW_FIRST・NW_TURNS・NW_OUT も読む。報告は既定で build/never-works-report.txt）。
 */
class NeverWorksSoundnessTest {

    @Test
    fun `never-works warnings hold in seeded self-play`() {
        val run = runNeverWorksSoundness(firstSet = 9001, sets = 2, games = 3, maxTurns = 24)
        assertTrue("no claim was made: the check has no teeth", run.claims > 0)
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }

    @Test
    fun `never-works warnings hold over at least 3000 generated cards`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set NW_SETS to run", env("NW_SETS") != null)
        val out = File(env("NW_OUT") ?: "build/never-works-report.txt")
        val run = runNeverWorksSoundness(
            firstSet = (env("NW_FIRST") ?: "9101").toLong(),
            sets = env("NW_SETS")!!.toInt(),
            games = (env("NW_GAMES") ?: "4").toInt(),
            maxTurns = (env("NW_TURNS") ?: "30").toInt(),
            out = out,
            control = env("NW_CONTROL") != null
        )
        println("never-works report: ${out.absolutePath}")
        if (env("NW_CONTROL") != null) {
            assertTrue("the control's false claims were not caught", run.counterexamples.isNotEmpty())
            return
        }
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }
}

/** 1枚のカードの注意から作った「対戦で破られてはいけないこと」。 */
internal class NeverWorksClaims(val card: CardDef, issues: List<CardIssue>) {
    /** 決して発動の記録が付かない効果番号（[CARD_ACTIVATION] も入る）。 */
    val neverActivated = HashSet<Int>()

    /** どのカードの効果にも現れない、与える効果（同じもの＝同一性で比べる）。 */
    val neverGiven = ArrayList<EffectClause>()

    /** 受け取ったカードで、決して発動の記録が付かない与える効果。 */
    val givenNeverActivated = ArrayList<EffectClause>()

    /** このカードを出どころにする「代わりに」が出てはいけない。 */
    var noReplacement = false

    /**
     * 応答の外（対戦の手と手の間）では、決して発動できる一覧（[GameEngine.activatableClauses]）に入らない効果番号
     * （[IssueCode.NEGATE_OUTSIDE_RESPONSE]：「無効にする」は応答の間しか処理できない）。
     */
    val neverActivatableAtRest = HashSet<Int>()

    /** 書いてあるとおり（ほかのカードに効果を与えられていない）なら、応答の候補に決して並ばない（[IssueCode.NEGATE_OUTSIDE_RESPONSE]）。 */
    var neverResponds = false

    /**
     * 場の外のカード・相手のカードを決して扱わない処理、墓地・除外ゾーンのカードを破壊しようとする処理、モンスターを
     * 魔法・罠ゾーンに置こうとする処理がある（全体の見張りで確かめる）。
     */
    var fieldOrOwnOnly = false

    /** 対戦では見分けられない注意の数（単体テストだけで確かめている）。 */
    var unobservable = 0

    val codes = issues.filter { it.neverWorks }.map { it.code!! }

    init {
        val effect = card.effect
        for (issue in issues.filter { it.neverWorks }) {
            if (effect == null) continue
            val target = issue.target
            val step = (target as? IssueTarget.Clause)?.let { t ->
                if (t.part != EffectPart.STEP || t.item == null) null
                else {
                    val clause = effect.clauses.getOrNull(t.clause)
                    if (t.branch == null) clause?.actions?.getOrNull(t.item)
                    else clause?.branches?.getOrNull(t.branch)?.actions?.getOrNull(t.item)
                }
            }
            if (issue.inGrantedEffect) {
                val granted = (step as? GrantEffectAction)?.granted
                when {
                    granted == null -> unobservable++
                    issue.effectNeverRuns || issue.code == IssueCode.CONTINUOUS_ONE_SHOT || issue.code == IssueCode.CONTINUOUS_BRANCH ->
                        givenNeverActivated += granted
                    issue.code in WATCHED_STEP_CODES -> fieldOrOwnOnly = true
                    else -> unobservable++
                }
                continue
            }
            when (issue.code) {
                IssueCode.GRANT_NOT_CONTINUOUS, IssueCode.GRANT_INSIDE_GRANT ->
                    (step as? GrantEffectAction)?.let { neverGiven += it.granted } ?: unobservable++

                IssueCode.REPLACE_NOT_CONTINUOUS -> {
                    val ownContinuousReplacement = effect.clauses.any { c ->
                        c.mode.isContinuous && c.actions.any { it is ReplaceDestinationAction }
                    }
                    if (ownContinuousReplacement) unobservable++ else noReplacement = true
                }

                IssueCode.CONTINUOUS_ONE_SHOT, IssueCode.CONTINUOUS_BRANCH ->
                    (target as? IssueTarget.Clause)?.let { neverActivated += it.clause } ?: unobservable++

                // 「無効にする」を必ず処理する効果は、応答の外では発動できる一覧に入らない。どの「無効にする」も、カードが
                // 応答の候補に並ばないことを言っている（応答の処理の途中で「カードを発動する」に選ばれることはある）。
                IssueCode.NEGATE_OUTSIDE_RESPONSE -> {
                    neverResponds = true
                    val t = target as? IssueTarget.Clause
                    val clause = t?.let { effect.clauses.getOrNull(it.clause) }
                    if (t != null && clause != null && t.branch == null && t.item != null &&
                        t.item in checkedSteps(clause.actions.size, clause.optionalSteps, clause.linkedSteps)
                    ) {
                        neverActivatableAtRest += t.clause
                    }
                }

                else -> when {
                    issue.effectNeverRuns && target is IssueTarget.Common -> {
                        effect.clauses.indices.filter { effect.clauses[it].mode.isStandalone }.forEach { neverActivated += it }
                        if (card.kind != CardKind.MONSTER) neverActivated += CARD_ACTIVATION
                    }

                    issue.effectNeverRuns && target is IssueTarget.Clause -> {
                        val mode = effect.clauses[target.clause].mode
                        when {
                            mode.isStandalone -> neverActivated += target.clause
                            // 発動時の効果で、最後まで処理できない処理があると、カードの発動ごとできない（canActivateCardItself）。
                            mode.isOnActivation && issue.code in ON_ACTIVATION_DEAD_CODES ->
                                neverActivated += CARD_ACTIVATION
                            else -> unobservable++
                        }
                    }

                    issue.code in WATCHED_STEP_CODES -> fieldOrOwnOnly = true
                    else -> unobservable++
                }
            }
        }
    }

    val claimCount: Int
        get() = neverActivated.size + neverGiven.size + givenNeverActivated.size + (if (noReplacement) 1 else 0) +
            (if (fieldOrOwnOnly) 1 else 0) + neverActivatableAtRest.size + (if (neverResponds) 1 else 0)

    private companion object {
        /**
         * 発動時の効果の処理が決して最後まで処理できない（effectNeverRuns）とき、カードの発動ごとできない印
         * （GameEngine canActivateCardItself の canResolveOnActivation。【発動時】の効果は全部を順に確かめる）。
         */
        /** 処理だけが何もしない（効果は発動できる）とき、全体の見張り（[fieldOrOwnOnly]）で確かめる印。 */
        val WATCHED_STEP_CODES = setOf(
            IssueCode.OFF_FIELD_TARGET, IssueCode.ACTIVATE_OTHERS_CARD, IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER
        )

        val ON_ACTIVATION_DEAD_CODES = setOf(
            IssueCode.OFF_FIELD_TARGET, IssueCode.ACTIVATE_OTHERS_CARD,
            IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER, IssueCode.COUNT_OVER_DECK
        )
    }
}

internal class NeverWorksRun(
    val claims: Int,
    val counterexamples: List<String>
)

/** 生成したカードの注意を集め、注意が出たカードを多めに入れた自己対戦で確かめる。 */
internal fun runNeverWorksSoundness(
    firstSet: Long,
    sets: Int,
    games: Int,
    maxTurns: Int,
    out: File? = null,
    /** true なら、わざと間違った言い分を足して、見張りが破れを見つけられることを確かめる。 */
    control: Boolean = false,
    /**
     * 生成したカードを書き換える（注意が出る書き方を多めに作る：[EngineReliedMutations]）。保存を止める問題が出る書き換えは
     * 使わない（元のカードのまま）。null なら書き換えない。
     */
    mutate: ((CardDef, kotlin.random.Random) -> CardDef)? = null
): NeverWorksRun {
    val base = RgCardGen.base()
    val counterexamples = ArrayList<String>()
    var cards = 0
    var claimTotal = 0
    var unobservable = 0
    // 生成したカードの ID は組（set）ごとに rg-0 から振り直すので、組と合わせた「set:ID」で数える。
    val claimCards = HashMap<String, NeverWorksClaims>()
    val exposedGames = HashMap<String, Int>()
    val codeCounts = sortedMapOf<String, Int>()
    val exposed = HashSet<String>()
    // 逆向きの一覧のため：生成したカードの、発動した効果番号。
    val ran = HashMap<String, MutableSet<Int>>()
    val inForce = HashSet<String>()
    val generated = ArrayList<Pair<Long, CardDef>>()
    var gamesPlayed = 0
    var turnsPlayed = 0
    var activations = 0
    var exceptions = 0

    for (set in firstSet until firstSet + sets) {
        val (lib, made) = RgDecks.pool(set, base, 40).let { (pooled, generated) ->
            if (mutate == null) return@let pooled to generated
            val rng = kotlin.random.Random(set * 7919 + 13)
            val changed = generated.map { card ->
                val next = mutate(card, rng)
                if (next !== card && validateCard(next, pooled.master, pooled).none { it.blocksSaving }) next else card
            }
            val byId = changed.associateBy { it.id }
            pooled.copy(cards = pooled.cards.map { byId[it.id] ?: it }) to changed
        }
        cards += made.size
        generated += made.map { set to it }
        val claims = made.associate { card ->
            val issues = validateCard(card, lib.master, lib)
            issues.filter { it.code != null }.forEach { codeCounts[it.code!!.name] = (codeCounts[it.code!!.name] ?: 0) + 1 }
            card.id to NeverWorksClaims(card, issues).also { c ->
                // 見張りが効くことの確かめ（NW_CONTROL）：わざと間違った言い分（どの効果①も発動しない）を足す。
                if (control) card.effect?.clauses?.indices?.filter { card.effect.clauses[it].mode.isStandalone }?.forEach { c.neverActivated += it }
                // 同じく、応答の外で発動できない・応答に並ばない、の見張り（b10）にも、わざと間違った言い分を足す。
                if (control) {
                    c.neverResponds = true
                    card.effect?.clauses?.indices?.filter { card.effect.clauses[it].mode.isStandalone }?.forEach { c.neverActivatableAtRest += it }
                }
            }
        }
        claims.values.forEach { c ->
            claimTotal += c.claimCount
            unobservable += c.unobservable
            if (c.claimCount > 0) claimCards["$set:${c.card.id}"] = c
        }
        val flagged = made.filter { (claims[it.id]?.claimCount ?: 0) > 0 }
        for (g in 0 until games) {
            val rng = kotlin.random.Random(set * 1000 + g)
            val deckA = soundnessDeck(rng, lib, flagged, made, "A")
            val deckB = soundnessDeck(rng, lib, flagged, made, "B")
            val seed = set * 1000 + g
            val result = playSoundnessGame(seed, lib, deckA, deckB, claims, maxTurns, aiIndex = if (g % 2 == 1) 1 else null)
            gamesPlayed++
            turnsPlayed += result.turns
            activations += result.ran.size
            counterexamples += result.counterexamples.map { "set $set game $g seed $seed: $it" }
            exposed += result.exposed.map { "$set:$it" }
            result.exposed.forEach { id -> exposedGames["$set:$id"] = (exposedGames["$set:$id"] ?: 0) + 1 }
            result.ran.forEach { (id, idx) -> ran.getOrPut("$set:$id") { HashSet() } += idx }
            inForce += result.inForce.map { "$set:$it" }
            if (result.exception != null) exceptions++
        }
    }

    out?.let { file ->
        file.parentFile?.mkdirs()
        file.writeText(buildString {
            appendLine("never-works soundness: sets $firstSet..${firstSet + sets - 1}, $gamesPlayed games, $cards generated cards")
            appendLine("cards with an observable never-works claim: ${claimCards.size}; claims: $claimTotal; unobservable warnings: $unobservable")
            appendLine("exposed (left the deck in some game): ${claimCards.keys.count { it in exposed }} of ${claimCards.size}; " +
                "games in which a flagged card left the deck: ${claimCards.keys.sumOf { exposedGames[it] ?: 0 }}")
            val byCode = sortedMapOf<String, Pair<Int, Int>>()
            claimCards.forEach { (key, c) ->
                c.codes.distinct().forEach { code ->
                    val (n, e) = byCode[code.name] ?: (0 to 0)
                    byCode[code.name] = (n + 1) to (e + if (key in exposed) 1 else 0)
                }
            }
            appendLine("flagged cards by code (cards / of them exposed): $byCode")
            appendLine("games that ended in an engine exception (not a claim failure): $exceptions; turns played: $turnsPlayed; activation records seen: $activations")
            appendLine("issue codes over all generated cards: $codeCounts")
            appendLine()
            appendLine("== counterexamples (${counterexamples.size})")
            counterexamples.forEach { appendLine(it) }
            appendLine()
            appendLine("== reverse list: effects of exposed generated cards without a never-works warning that never ran in any game")
            appendLine("   (standalone effects: no activation record; 発動時 effects: the card was never activated; continuous effects: never")
            appendLine("   face-up in their location at a resting point. Listed as data, not judged.)")
            val rows = reverseRows(generated, ran, inForce, exposed, claimCards)
            appendLine("   ${rows.size} effects; by kind:")
            rows.groupingBy { it.first }.eachCount().entries.sortedByDescending { it.value }.forEach { (k, n) -> appendLine("   $n  $k") }
            appendLine()
            rows.forEach { (k, line) -> appendLine("$k | $line") }
        })
    }
    return NeverWorksRun(claimTotal, counterexamples)
}

/** 注意が出たカードを多めに（3枚ずつ）入れ、ほかの生成したカードで20〜26枚にしたデッキ。 */
private fun soundnessDeck(rng: kotlin.random.Random, lib: Library, flagged: List<CardDef>, made: List<CardDef>, name: String): Deck {
    val ids = ArrayList<String>()
    flagged.shuffled(rng).take(5).forEach { c -> repeat(3) { ids += c.id } }
    val target = rng.nextInt(20, 27)
    val others = made.filter { it.id !in ids }.shuffled(rng)
    var i = 0
    while (ids.size < target && i < others.size) {
        repeat(rng.nextInt(1, 3)) { if (ids.size < target) ids += others[i].id }
        i++
    }
    val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
    while (ids.size < 20) ids += starters[rng.nextInt(starters.size)].id
    return Deck(id = "nw-$name", name = name, cardIds = ids.shuffled(rng))
}

private fun reverseRows(
    generated: List<Pair<Long, CardDef>>,
    ran: Map<String, Set<Int>>,
    inForce: Set<String>,
    exposed: Set<String>,
    claimCards: Map<String, NeverWorksClaims>
): List<Pair<String, String>> {
    val master = RgCardGen.base().master
    val rows = ArrayList<Pair<String, String>>()
    for ((set, card) in generated) {
        val key = "$set:${card.id}"
        if (key !in exposed) continue
        val effect = card.effect ?: continue
        val claims = claimCards[key]
        effect.clauses.forEachIndexed { i, clause ->
            if (!clause.hasWork) return@forEachIndexed
            if (claims != null && i in claims.neverActivated) return@forEachIndexed
            val did = when {
                clause.mode.isStandalone -> i in (ran[key] ?: emptySet())
                clause.mode.isOnActivation -> CARD_ACTIVATION in (ran[key] ?: emptySet())
                else -> "$key#$i" in inForce
            }
            if (did) return@forEachIndexed
            val triggers = effect.triggersFor(i).joinToString("+") { (if (it.selfOnly) "self:" else "") + it.event.name }
            val locations = effect.locationsFor(i).ifEmpty { listOf(ActivationLocation.FIELD) }.joinToString("/") { it.name }
            val kindKey = "${card.kind.name} ${clause.mode.name}" + (if (triggers.isNotEmpty()) " trigger=$triggers" else "") + " loc=$locations"
            val mark = com.cardforge.text.EffectTextRenderer.circledNumber(i) + "："
            val text = runCatching { com.cardforge.text.EffectTextRenderer.renderGenerated(card, master) }.getOrNull()
                ?.lines()?.firstOrNull { it.startsWith(mark) }?.take(200) ?: mark
            rows += kindKey to "set $set ${card.name} $text"
        }
    }
    return rows
}

private class SoundnessGame(
    val counterexamples: List<String>,
    val exposed: Set<String>,
    val ran: List<Pair<String, Int>>,
    val inForce: Set<String>,
    val exception: String?,
    val turns: Int
)

private class SoundnessMove(val label: String, val weight: Int, val run: suspend (GameEngine) -> Any?)

/** 1戦。乱数のプレイヤー（[FuzzInteraction]、ときどき CPU）が打ち、注意が言うことを見張る。 */
private fun playSoundnessGame(
    seed: Long,
    library: Library,
    deckA: Deck,
    deckB: Deck,
    claims: Map<String, NeverWorksClaims>,
    maxTurns: Int,
    aiIndex: Int?
): SoundnessGame {
    val rng = java.util.Random(seed)
    val state = GameSetup.build(library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
    val fuzz = FuzzInteraction(rng, state, FuzzConfig(cancelChance = 0.2, maxTurns = maxTurns, maxActionsPerTurn = 20, aiIndex = aiIndex))
    val routed = aiIndex?.let { AiRouted(fuzz, AiInteraction(state, it), it) }
    val inner: Interaction = routed ?: fuzz
    val found = ArrayList<String>()
    val exposed = HashSet<String>()
    val ran = ArrayList<Pair<String, Int>>()
    val inForce = HashSet<String>()
    lateinit var engine: GameEngine

    val neverGiven = IdentityHashMap<EffectClause, String>()
    val givenNeverActivated = IdentityHashMap<EffectClause, String>()
    claims.values.forEach { c ->
        c.neverGiven.forEach { neverGiven[it] = c.card.name }
        c.givenNeverActivated.forEach { givenNeverActivated[it] = c.card.name }
    }

    fun allCards(): List<CardInstance> = state.players.flatMap { p ->
        p.deck + p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished
    }

    // 発動の記録を、ターンが変わって消える前に読む。
    var recordTurn = -1
    val seenRecords = IntArray(2)
    fun scanRecords() {
        if (state.turn != recordTurn) {
            recordTurn = state.turn
            seenRecords.fill(0)
        }
        for (p in state.players) {
            val records = p.activationsThisTurn
            if (records.size < seenRecords[p.index]) seenRecords[p.index] = 0
            for (k in seenRecords[p.index] until records.size) {
                val rec = records[k]
                val inst = allCards().firstOrNull { it.uid == rec.instanceUid } ?: continue
                ran += inst.card.id to rec.clauseIndex
                val claim = claims[inst.card.id]
                if (claim != null && rec.clauseIndex in claim.neverActivated) {
                    found += "T${state.turn}: 「${inst.card.name}」 effect ${rec.clauseIndex} was activated (warned ${claim.codes})"
                }
                if (rec.clauseIndex >= 0) {
                    val clause = runCatching { engine.effectOf(inst)?.clauses?.getOrNull(rec.clauseIndex) }.getOrNull()
                    if (clause != null && givenNeverActivated.containsKey(clause)) {
                        found += "T${state.turn}: 「${inst.card.name}」 activated an effect given by 「${givenNeverActivated[clause]}」 that was warned never to run"
                    }
                }
            }
            seenRecords[p.index] = records.size
        }
    }

    val watched = object : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            scanRecords()
            // 応答に使えないと注意したカード（[NeverWorksClaims.neverResponds]）は、効果を与えられていなければ、応答の候補に並ばない。
            if (info.purpose == PromptPurpose.RESPONSE) {
                candidates.forEach { c ->
                    val claim = claims[c.card.id] ?: return@forEach
                    if (claim.neverResponds && runCatching { engine.effectOf(c) }.getOrNull() === c.card.effect) {
                        found += "T${state.turn}: 「${c.card.name}」 was offered as a response (warned ${claim.codes})"
                    }
                }
            }
            if (prompt == "発動するカードを選択") {
                candidates.filter { c -> state.locationOf(c)?.player?.index?.let { it != playerIndex } == true }.forEach {
                    found += "T${state.turn}: P$playerIndex was offered the other player's 「${it.card.name}」 to activate"
                }
            }
            return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        }

        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            scanRecords()
            return inner.confirm(playerIndex, prompt, info)
        }

        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            scanRecords()
            return inner.chooseOption(playerIndex, prompt, options, info)
        }

        override suspend fun notify(playerIndex: Int, message: String) = inner.notify(playerIndex, message)
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) = scanRecords()
        override fun signalled(signal: BoardSignal) = scanRecords()
    }
    engine = GameEngine(state, watched, kotlin.random.Random(seed * 31 + 7))
    val ai = aiIndex?.let { AiController(engine, it) }

    fun atRest(where: String) {
        scanRecords()
        // 墓地・除外ゾーンのカードは破壊されない（[IssueCode.DESTROY_UNREACHABLE] が頼る決まり）。
        state.eventsThisTurn.forEach { e ->
            if (e.type == GameEventType.DESTROYED && (e.from == ZoneType.GRAVEYARD || e.from == ZoneType.BANISHED)) {
                found += "T${state.turn}: 「${e.card?.card?.name}」 was destroyed in the ${e.from}"
            }
        }
        for (p in state.players) {
            // モンスターは魔法・罠ゾーンに置かれない（[IssueCode.SET_MONSTER] が頼る決まり）。
            p.spellTrapZones.filterNotNull().filter { it.card.kind == CardKind.MONSTER }.forEach {
                found += "$where: the monster 「${it.card.name}」 is in a spell/trap zone"
            }
            // 応答の外では、「無効にする」を必ず処理する効果を発動できない（[NeverWorksClaims.neverActivatableAtRest]）。
            for (c in p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished) {
                val dead = claims[c.card.id]?.neverActivatableAtRest?.takeIf { it.isNotEmpty() } ?: continue
                val open = runCatching { engine.activatableClauses(c, p) }.getOrNull().orEmpty().filter { it in dead }
                if (open.isNotEmpty()) found += "$where: 「${c.card.name}」 effect $open is activatable outside a response (warned NEGATE_OUTSIDE_RESPONSE)"
            }
        }
        for (p in state.players) {
            for (c in p.hand + p.graveyard + p.banished + p.monsters + p.spellsAndTraps) exposed += c.card.id
            // 場の外のカードに、場でしか付かないものが残っていない（フィールドにしか効かない処理は、場の外を扱わない）。
            for (c in p.hand + p.deck + p.graveyard + p.banished) {
                if (c.atkMod != 0 || c.defMod != 0 || c.counters.isNotEmpty() || c.turnProtections.isNotEmpty() || c.attackLockedThisTurn || c.faceDown) {
                    found += "$where: 「${c.card.name}」 off the field has atk ${c.atkMod} def ${c.defMod} counters ${c.counters.toMap()} " +
                        "protections ${c.turnProtections.toList()} locked ${c.attackLockedThisTurn} faceDown ${c.faceDown}"
                }
            }
            for (c in p.monsters + p.spellsAndTraps + p.graveyard + p.banished + p.hand) {
                val effect = runCatching { engine.effectOf(c) }.getOrNull() ?: continue
                effect.clauses.forEach { clause ->
                    neverGiven[clause]?.let { from -> found += "$where: 「${c.card.name}」 has an effect given by 「$from」 that was warned never to be given" }
                }
                // 逆向きの一覧のため：永続の効果が【場所】にある（表側）。
                val zone = state.locationOf(c)?.zone
                c.card.effect?.clauses?.forEachIndexed { i, clause ->
                    if (!clause.mode.isContinuous) return@forEachIndexed
                    val locations = c.card.effect!!.locationsFor(i).ifEmpty { listOf(ActivationLocation.FIELD) }
                    val inPlace = when (zone) {
                        ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> !c.faceDown && ActivationLocation.FIELD in locations
                        ZoneType.HAND -> ActivationLocation.HAND in locations
                        ZoneType.GRAVEYARD -> ActivationLocation.GRAVEYARD in locations
                        ZoneType.BANISHED -> ActivationLocation.BANISHED in locations
                        else -> false
                    }
                    if (inPlace) inForce += "${c.card.id}#$i"
                }
            }
            for (c in p.monsters + p.spellsAndTraps) {
                val lines = runCatching { engine.statusOf(c, null) }.getOrNull() ?: continue
                lines.filter { it.kind == StatusKind.REPLACEMENT }.forEach { line ->
                    val source = line.source ?: return@forEach
                    val claim = claims[source.card.id] ?: return@forEach
                    if (!claim.noReplacement) return@forEach
                    val stillOnlyActivated = engine.effectOf(source)?.clauses.orEmpty().none { cl ->
                        cl.mode.isContinuous && cl.actions.any { it is ReplaceDestinationAction }
                    }
                    if (stillOnlyActivated) found += "$where: 「${c.card.name}」 is under a replacement from 「${source.card.name}」 that was warned never to apply"
                }
            }
        }
    }

    var exception: String? = null
    try {
        runBlocking {
            atRest("start")
            var actionsThisTurn = 0
            var lastTurn = state.turn
            while (!state.finished && state.turn <= maxTurns) {
                if (state.turn != lastTurn) {
                    lastTurn = state.turn
                    actionsThisTurn = 0
                }
                val me = state.turnPlayer
                if (ai != null && me.index == aiIndex) {
                    val before = state.turn
                    routed!!.aiPrompts = 0
                    ai.playTurn()
                    atRest("after the CPU's turn $before")
                    if (!state.finished && state.turn == before) break
                    continue
                }
                val moves = ArrayList<SoundnessMove>()
                if (actionsThisTurn >= 20) {
                    moves += SoundnessMove("endTurn", 1) { it.endTurnImmediately() }
                } else {
                    engine.activatableCards(me).forEach { c -> moves += SoundnessMove("activate ${c.card.name}", 6) { it.activateCard(c, me) } }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (engine.canNormalSummon(c, me, false)) moves += SoundnessMove("summon ${c.card.name}", 4) { it.normalSummon(c, me, false) }
                        if (engine.canNormalSummon(c, me, true)) moves += SoundnessMove("set ${c.card.name}", 1) { it.normalSummon(c, me, true) }
                    }
                    me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c -> moves += SoundnessMove("setST ${c.card.name}", 2) { it.setSpellTrap(c, me) } }
                    me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                        engine.attackTargets().forEach { t -> moves += SoundnessMove("attack", 3) { it.declareAttack(a, t) } }
                        if (engine.canAttackDirectlyWith(a)) moves += SoundnessMove("attack direct", 4) { it.declareAttack(a, null) }
                    }
                    moves += SoundnessMove("nextPhase", 4) { it.advancePhase() }
                    moves += SoundnessMove("endTurn", 1) { it.endTurnImmediately() }
                }
                var roll = rng.nextInt(moves.sumOf { it.weight })
                val move = moves.first { roll -= it.weight; roll < 0 }
                actionsThisTurn++
                fuzz.beginAttempt(move.label)
                move.run(engine)
                fuzz.endAttempt()
                atRest("T${state.turn} after '${move.label}'")
            }
        }
    } catch (t: Throwable) {
        exception = "${t::class.simpleName}: ${t.message}"
    }
    state.listener = null
    return SoundnessGame(found.distinct(), exposed, ran, inForce, exception, state.turn)
}
