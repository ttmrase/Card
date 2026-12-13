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

    /**
     * 応答の外では、カードの発動（[GameEngine.canActivateCardItself]）が決してできない（b11：【発動時】の効果か共通の欄で
     * 「その出来事の〜」が要る：[IssueCode.EVENT_CARD_OUTSIDE_TRIGGER]）。
     */
    var neverCardActivatableAtRest = false

    /**
     * ほかのカードに効果を与えられていない間は、決して発動の記録が付かない効果番号（[CARD_ACTIVATION] も入る）。b11：
     * 「このカードを発動する」しか道の無い効果（[IssueCode.ACTIVATE_SELF]、[ownActivationBlocks]）。
     */
    val neverActivatedUngiven = HashSet<Int>()

    /** 同じく、効果を与えられていない間は、応答の外で発動できる一覧に入らない効果番号（[CARD_ACTIVATION] はカードの発動）。 */
    val neverActivatableAtRestUngiven = HashSet<Int>()

    /** 「このカードを発動する」がある（b11）：どのカードも、自分の効果の処理で自分を発動しない（全体の見張りで確かめる）。 */
    var activatesNothingItself = false

    /** 見張りが効くことの確かめ（わざと間違った言い分）：このカードの効果は、ほかのカードを決して発動させない。 */
    var controlActivatesNothing = false

    /**
     * b13：相手の手札・デッキのカードを中身で読む【条件】（[IssueCode.HIDDEN_CONDITION]、[hiddenReadClaims]）。そのカードが
     * 公開されていない間（「無い」なら、公開されていないカードがある間）、その効果は発動できる一覧に入らず、発動の記録も付かない。
     */
    val hiddenGate = ArrayList<HiddenGate>()

    /**
     * b13（決定 D2）：永続の効果の【条件】（[HiddenReadClaims.force]）。相手の [HiddenGate.zones] のカードが1枚も公開されていない間、
     * その永続の効果は働かない：その効果の「〜できない」（[RestrictAction]）は、状態の一覧（[GameEngine.playerStatus]）に出ない。
     * 「〜できない」を持つ効果だけを見張る。
     */
    val hiddenForce = ArrayList<Pair<HiddenGate, List<RestrictAction>>>()

    /**
     * b13（決定 D2）：このカードの永続の攻撃力・守備力の増減は全て「相手の手札・デッキの〜の枚数×n」（足す数0）。その領域の
     * 相手のカードが1枚も公開されていない間、このカードを出どころにする永続の増減は無い。null なら言い分なし。
     */
    var hiddenZero: Set<ZoneType>? = null

    /** b13（決定 D2）：このカードの永続の効果は、相手の手札・デッキの公開されていないカードに届かない（[HiddenReadClaims.unreached]）。 */
    var hiddenUnreached = false

    val codes = issues.filter { it.neverWorks || it.code in NOTE_CODES }.map { it.code!! }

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
                    issue.code == IssueCode.ACTIVATE_SELF -> activatesNothingItself = true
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
                    // 注意と同じく、決着をつけうるダメージより後ろの「無効にする」は、必ず確かめるとは言わない（b13：[countedSteps]）。
                    if (t != null && clause != null && t.branch == null && t.item != null && !effect.mayEndBefore(card.kind, t.clause) &&
                        t.item in countedSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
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
                            // ただし、その効果だけの【条件】（古いデータの timing も）・コストがあると、エンジンはそれが満たせないときに
                            // その効果を飛ばしてカードの発動を通す（runOnActivationClauses と、b5 の F5-1 からの見積もり）。注意の言う
                            // 「その効果は処理されない」は変わらないが、「カードの発動が無い」とは言えないので、見張らない（b11 で直した）。
                            mode.isOnActivation && issue.code in ON_ACTIVATION_DEAD_CODES &&
                                effect.conditionsFor(target.clause).size == effect.conditions.size &&
                                effect.clauses[target.clause].costs.isEmpty() ->
                                neverActivated += CARD_ACTIVATION
                            else -> unobservable++
                        }
                    }

                    issue.code in WATCHED_STEP_CODES -> fieldOrOwnOnly = true
                    // 処理は決して何もしない（全体の見張り）。効果ごと発動できないかは、下で [ownActivationBlocks] から。
                    issue.code == IssueCode.ACTIVATE_SELF -> activatesNothingItself = true
                    else -> unobservable++
                }
            }
        }
        // b13：相手の手札・デッキのカードを中身で読む【条件】（注意と同じ調べ方：[hiddenReadClaims]）。
        if (effect != null && issues.any { it.code == IssueCode.HIDDEN_CONDITION || it.code == IssueCode.HIDDEN_IN_FORCE }) {
            val hidden = hiddenReadClaims(card)
            hiddenGate += hidden.gate
            hidden.force.forEach { g ->
                val restrictions = g.effects.flatMap { effect.clauses[it].actions.filterIsInstance<RestrictAction>() }
                if (restrictions.isNotEmpty()) hiddenForce += g to restrictions
            }
            // 永続の増減が全て「相手の手札・デッキの〜の枚数×n」（足す数0）なら、出どころがこのカードの永続の増減は、どれもそれ。
            val stats = effect.clauses.filter { it.mode.isContinuous }.flatMap { it.actions.filterIsInstance<ModifyStatAction>() }
            if (hidden.zeroCounts.isNotEmpty() && stats.all { m ->
                    (m.amountSpec as? CountValue)?.let { it.base == 0 && it.scope.hiddenReach() == HiddenReach.ONLY } == true
                }
            ) hiddenZero = stats.flatMap { (it.amountSpec as CountValue).scope.hiddenZones() }.toSet()
            hiddenUnreached = hidden.unreached
        }
        // b11：自分では決して発動できない効果（注意と同じ調べ方：[ownActivationBlocks]）。
        if (effect != null && issues.any { it.code == IssueCode.EVENT_CARD_OUTSIDE_TRIGGER || it.code == IssueCode.ACTIVATE_SELF }) {
            val blocks = ownActivationBlocks(card)
            if (issues.any { it.code == IssueCode.EVENT_CARD_OUTSIDE_TRIGGER }) {
                blocks.eventCard.forEach { if (it == CARD_ACTIVATION) neverCardActivatableAtRest = true else neverActivatableAtRest += it }
            }
            if (issues.any { it.code == IssueCode.ACTIVATE_SELF && !it.inGrantedEffect }) {
                neverActivatedUngiven += blocks.selfActivation
                neverActivatableAtRestUngiven += blocks.selfActivation
            }
        }
    }

    val claimCount: Int
        get() = neverActivated.size + neverGiven.size + givenNeverActivated.size + (if (noReplacement) 1 else 0) +
            (if (fieldOrOwnOnly) 1 else 0) + neverActivatableAtRest.size + (if (neverResponds) 1 else 0) +
            (if (neverCardActivatableAtRest) 1 else 0) + neverActivatedUngiven.size + neverActivatableAtRestUngiven.size +
            (if (activatesNothingItself) 1 else 0) + (if (controlActivatesNothing) 1 else 0) + hiddenGate.size +
            hiddenForce.size + (if (hiddenZero != null) 1 else 0) + (if (hiddenUnreached) 1 else 0)

    private companion object {
        /**
         * 発動時の効果の処理が決して最後まで処理できない（effectNeverRuns）とき、カードの発動ごとできない印
         * （GameEngine canActivateCardItself の canResolveOnActivation。【発動時】の効果は全部を順に確かめる）。
         */
        /** 処理だけが何もしない（効果は発動できる）とき、全体の見張り（[fieldOrOwnOnly]）で確かめる印。 */
        val WATCHED_STEP_CODES = setOf(
            IssueCode.OFF_FIELD_TARGET, IssueCode.ACTIVATE_OTHERS_CARD, IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER
        )

        /** 「決して」ではないが、対戦で確かめる言い分を持つ添え書き。 */
        val NOTE_CODES = setOf(IssueCode.EVENT_CARD_OUTSIDE_TRIGGER, IssueCode.HIDDEN_CONDITION, IssueCode.HIDDEN_IN_FORCE)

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
    mutate: ((CardDef, kotlin.random.Random) -> CardDef)? = null,
    /** [control] のとき、さらにわざと間違った言い分を足す（b11 の見張りの確かめ：[EventCardMutations.control]）。 */
    extraControl: ((CardDef, List<CardIssue>, NeverWorksClaims) -> Unit)? = null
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
                if (control) extraControl?.invoke(card, issues, c)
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
            // b11 の言い分の数（カード数）：応答の外で発動できない効果がある（「その出来事の〜」）・カードの発動ができない・
            // 効果を与えられていない間は発動しない・自分で自分を発動しない。
            fun count(p: (NeverWorksClaims) -> Boolean) = claimCards.values.count(p).let { n -> "$n (exposed ${claimCards.count { (k, c) -> p(c) && k in exposed }})" }
            appendLine("b11 claims (cards): event card never activatable at rest ${count { c -> c.codes.contains(IssueCode.EVENT_CARD_OUTSIDE_TRIGGER) && c.neverActivatableAtRest.isNotEmpty() }}, " +
                "card activation never at rest ${count { it.neverCardActivatableAtRest }}, never activated without given effects ${count { it.neverActivatedUngiven.isNotEmpty() }}, " +
                "never activates itself ${count { it.activatesNothingItself }}")
            appendLine("b13 claims (cards): hidden-card condition ${count { it.hiddenGate.isNotEmpty() }} " +
                "(not negated ${count { c -> c.hiddenGate.any { !it.negated } }}, negated ${count { c -> c.hiddenGate.any { it.negated } }}, " +
                "card activation ${count { c -> c.hiddenGate.any { CARD_ACTIVATION in it.effects } }}), " +
                "in force: condition ${count { it.hiddenForce.isNotEmpty() }}, zero count ${count { it.hiddenZero != null }}, " +
                "unreached ${count { it.hiddenUnreached }}")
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

/** 永続の効果の範囲が届いたことを表す状態の種類（[NeverWorksClaims.hiddenUnreached] の見張り）。 */
private val HIDDEN_SCOPE_KINDS = setOf(StatusKind.PROTECTION, StatusKind.ATTACK_LOCK, StatusKind.STAT, StatusKind.REPLACEMENT, StatusKind.GRANTED_EFFECT)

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

    // b11：効果を与えられていない間だけの言い分（[NeverWorksClaims.neverActivatedUngiven]）。見張るカードと、一度でも効果を
    // 与えられたのを見たカード（発動を宣言したときに与えられていて、払う途中で与えるカードが消えることがあるので、記録を読む
    // 時点だけでは決めない）。
    val watchedUngiven = allCards().filter { c ->
        claims[c.card.id]?.let { it.neverActivatedUngiven.isNotEmpty() || it.neverActivatableAtRestUngiven.isNotEmpty() } == true
    }
    val everGiven = HashSet<String>()
    // 分からない（エンジンを作る前）なら null。言い分は、与えられていないと分かったときだけ当てはめる。
    fun given(c: CardInstance): Boolean? = runCatching { engine.effectOf(c) !== c.card.effect }.getOrNull()

    // 出来事も、ターンが変わって消える前に読む（b11：カードは、自分の効果の処理で自分を発動しない）。
    var seenEvents = 0

    // b13：相手の手札・デッキのカードを中身で読む【条件】の言い分（[NeverWorksClaims.hiddenGate]）。言い分は「公開されていない間は
    // 発動しない」なので、このターンに一度でも見張りが「公開されている（「無い」なら、公開されていないカードが無い）」を見た
    // プレイヤーと領域では、発動の記録を責めない（発動を決めた時点と、記録を読む時点の間に、公開が終わることがある）。
    val hiddenSeenOpen = HashSet<String>()
    fun opposing(p: Int, zone: ZoneType): List<CardInstance> = state.players[1 - p].let { if (zone == ZoneType.HAND) it.hand else it.deck }
    /** [g] の言い分のとおり、いま [p] から見て「公開されていない間」か。 */
    fun hiddenNow(g: HiddenGate, p: Int): Boolean =
        if (!g.negated) g.zones.all { z -> opposing(p, z).none { state.mayKnow(it, p) } }
        else g.zones.any { z -> opposing(p, z).any { !state.mayKnow(it, p) } }
    fun noteHiddenOpen() {
        for (p in 0..1) for (z in listOf(ZoneType.HAND, ZoneType.DECK)) {
            val cards = opposing(p, z)
            if (cards.any { state.mayKnow(it, p) }) hiddenSeenOpen += "$p:$z:open"
            if (cards.none { !state.mayKnow(it, p) }) hiddenSeenOpen += "$p:$z:none"
        }
    }
    fun excused(g: HiddenGate, p: Int): Boolean =
        if (!g.negated) g.zones.any { "$p:$it:open" in hiddenSeenOpen } else g.zones.all { "$p:$it:none" in hiddenSeenOpen }

    // 発動の記録を、ターンが変わって消える前に読む。
    var recordTurn = -1
    val seenRecords = IntArray(2)
    fun scanRecords() {
        if (state.turn != recordTurn) {
            recordTurn = state.turn
            seenRecords.fill(0)
            seenEvents = 0
            hiddenSeenOpen.clear()
        }
        noteHiddenOpen()
        watchedUngiven.forEach { if (given(it) == true) everGiven += it.uid }
        val events = state.eventsThisTurn
        if (events.size < seenEvents) seenEvents = 0
        for (k in seenEvents until events.size) {
            val e = events[k]
            val card = e.card ?: continue
            val source = e.sourceCard ?: continue
            if (e.type != GameEventType.ACTIVATED || e.cause != EventCause.EFFECT) continue
            if (card === source) {
                // 自分の誘発は、自分の処理の途中でも起きてよい（「カードを発動する」は誘発させない）。誘発かどうかは、カードに
                // 書いてある効果（番号は与えられた効果より前）で決める。与えられた効果の番号は見ない：処理の途中の呼び出しから
                // effectOf を読むと、与えられた効果がいま発動したばかりでも並んでいないことがあった（set 9758 の RG16 ④）。
                val index = e.clauseIndex ?: CARD_ACTIVATION
                val own = card.card.effect
                val ownCount = own?.clauses?.size ?: 0
                val judged = index < ownCount
                val triggered = index >= 0 && own?.isTriggered(index) == true
                if (judged && !triggered) {
                    found += "T${state.turn}: 「${card.card.name}」 activated itself (effect ${e.clauseIndex}) by its own effect" +
                        (claims[card.card.id]?.let { " (warned ${it.codes})" } ?: "")
                }
            } else if (claims[source.card.id]?.controlActivatesNothing == true) {
                found += "T${state.turn}: 「${source.card.name}」 activated 「${card.card.name}」 by its effect (control claim)"
            }
        }
        seenEvents = events.size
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
                claim?.hiddenGate?.filter { rec.clauseIndex in it.effects }?.forEach { g ->
                    if (!excused(g, p.index) && hiddenNow(g, p.index)) {
                        found += "T${state.turn}: 「${inst.card.name}」 effect ${rec.clauseIndex} was activated while the opponent's " +
                            "${g.zones} cards were ${if (g.negated) "partly hidden" else "all hidden"} (warned ${claim.codes})"
                    }
                }
                if (claim != null && rec.clauseIndex in claim.neverActivatedUngiven && inst.uid !in everGiven && given(inst) == false) {
                    found += "T${state.turn}: 「${inst.card.name}」 effect ${rec.clauseIndex} was activated without given effects (warned ${claim.codes})"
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

    /** b13（決定 D2）：[c]（[p] の領域にある）の働いている効果の言い分を、いまの盤面で確かめる。 */
    fun checkHiddenInForce(where: String, c: CardInstance, p: PlayerState, claim: NeverWorksClaims) {
        val other = state.players[1 - p.index]
        fun allHidden(zones: Set<ZoneType>) = zones.all { z -> opposing(p.index, z).none { state.mayKnow(it, p.index) } }
        for ((g, restrictions) in claim.hiddenForce) {
            if (!allHidden(g.zones)) continue
            for (q in state.players) {
                val expected = restrictions.filter { r ->
                    when (r.who) { PlayerRef.SELF -> q === p; PlayerRef.OPPONENT -> q === other; PlayerRef.BOTH -> true }
                }.map { com.cardforge.text.EffectTextRenderer.restrictionSentence(q.name, it.kind, it.filters, it.except, state.master) }
                val lines = runCatching { engine.playerStatus(q) }.getOrNull().orEmpty()
                    .filter { it.source === c && it.duration == StatusDuration.WHILE_SOURCE && it.text in expected }
                if (lines.isNotEmpty()) found += "$where: 「${c.card.name}」 restricts ${q.name} (${lines.first().text}) while the opponent's ${g.zones} cards are hidden (warned ${claim.codes})"
            }
        }
        // 盤面の値（[GameEngine.atkOf]・[GameEngine.statBreakdown]：同じ計算）で見る。状態の一覧（statusOf）の増減の行は、量を
        // 本物のカードで読んでいる（エンジンへの依頼：requests/coordinator.md「From b13-validation-4」）。
        claim.hiddenZero?.let { zones ->
            if (allHidden(zones)) for (m in state.players.flatMap { it.monsters }) {
                val parts = StatKind.entries.flatMap { stat -> runCatching { engine.statBreakdown(m, stat) }.getOrNull()?.parts.orEmpty() }
                    .filter { it.kind == StatPartKind.CONTINUOUS && it.source === c && it.amount != 0 }
                if (parts.isNotEmpty()) found += "$where: 「${c.card.name}」 changes 「${m.card.name}」 by ${parts.first().amount} while the opponent's $zones cards are hidden (warned ${claim.codes})"
            }
        }
        if (claim.hiddenUnreached) {
            for (h in other.hand + other.deck.take(5)) {
                if (state.mayKnow(h, p.index)) continue
                val lines = runCatching { engine.statusOf(h) }.getOrNull().orEmpty().filter {
                    it.source === c && it.duration == StatusDuration.WHILE_SOURCE && it.kind in HIDDEN_SCOPE_KINDS
                }
                if (lines.isNotEmpty()) found += "$where: 「${c.card.name}」 reaches the hidden 「${h.card.name}」 (${lines.first().kind} ${lines.first().text}) (warned ${claim.codes})"
            }
        }
    }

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
                val claim = claims[c.card.id] ?: continue
                // b11：効果を与えられていなければ、「このカードを発動する」しか道の無い効果も入らない。
                val dead = claim.neverActivatableAtRest + (if (given(c) == false) claim.neverActivatableAtRestUngiven else emptySet())
                if (dead.isNotEmpty()) {
                    val open = runCatching { engine.activatableClauses(c, p) }.getOrNull().orEmpty().filter { it in dead }
                    if (open.isNotEmpty()) found += "$where: 「${c.card.name}」 effect $open is activatable outside a response (warned ${claim.codes})"
                }
                // b13：相手の手札・デッキのカードが公開されていない間は、中身で読む【条件】の効果は発動できる一覧に入らない。
                for (g in claim.hiddenGate) {
                    if (!hiddenNow(g, p.index)) continue
                    val open = runCatching { engine.activatableClauses(c, p) }.getOrNull().orEmpty().filter { it in g.effects }
                    if (open.isNotEmpty()) found += "$where: 「${c.card.name}」 effect $open is activatable while the opponent's ${g.zones} cards are hidden (warned ${claim.codes})"
                    if (CARD_ACTIVATION in g.effects && runCatching { engine.canActivateCardItself(c, p) }.getOrDefault(false)) {
                        found += "$where: 「${c.card.name}」 can be activated as a card while the opponent's ${g.zones} cards are hidden (warned ${claim.codes})"
                    }
                }
                // b13（決定 D2）：働いている効果の言い分。効果を与えられたカードは、与えられた永続の効果も出どころがそのカードになるので見ない。
                if (given(c) == false) checkHiddenInForce(where, c, p, claim)
                // b11：カードの発動（【発動時】の効果・共通の欄で「その出来事の〜」が要る、または「このカードを発動する」しか道が無い）。
                val cardDead = claim.neverCardActivatableAtRest ||
                    (CARD_ACTIVATION in claim.neverActivatableAtRestUngiven && given(c) == false)
                if (cardDead && runCatching { engine.canActivateCardItself(c, p) }.getOrDefault(false)) {
                    found += "$where: 「${c.card.name}」 can be activated as a card outside a response (warned ${claim.codes})"
                }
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
