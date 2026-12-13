package com.cardforge

import com.cardforge.game.CARD_ACTIVATION
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * b13 の注意（相手の手札・デッキのカードを中身で読む【条件】・永続の効果：[IssueCode.HIDDEN_CONDITION]・[IssueCode.HIDDEN_IN_FORCE]）の言い分が、生成したカードの
 * 自己対戦で破られないかを確かめる（[runNeverWorksSoundness] の見張りを使う）。
 *
 * 言い分（[NeverWorksClaims.hiddenGate]、[hiddenReadClaims]）：効果の【条件】・共通の【条件】・全ての場合分けが、相手の手札・
 * デッキのカードを中身で読むなら、そのカードが1枚も公開されていない間（「無い」を求めるなら、公開されていないカードが1枚でも
 * ある間）、その効果（カードの発動）は、手と手の間に発動できる一覧に入らず、発動の記録も付かない。
 * 決定 D2（[IssueCode.HIDDEN_IN_FORCE] と永続の効果の【条件】）：そのカードが1枚も公開されていない間、その【条件】の永続の効果の
 * 「〜できない」は状態の一覧に出ず（[NeverWorksClaims.hiddenForce]）、「相手の手札・デッキの〜の枚数×n」だけの増減は0で
 * （[NeverWorksClaims.hiddenZero]）、永続の効果の範囲は相手の手札・デッキの公開されていないカードに届かない
 * （[NeverWorksClaims.hiddenUnreached]：状態の一覧 [com.cardforge.game.GameEngine.statusOf] に出どころとして出ない）。
 *
 * 生成器（[RgCardGen]）はこういう【条件】をあまり作らないので、[HiddenReadMutations] で約半分のカードを書き換え、注意が出る
 * カードと、その隣の働くカード（自分の手札・相手の墓地・中身を読まない枚数・当てはまりうるほかの場合分け）を両方作る。
 *
 * - [`hidden-card warnings hold in seeded self-play`]：いつも回る小さな実行。
 * - [`hidden-card warnings hold over at least 3000 generated cards`]：環境変数 B13_SETS があるときだけ。
 *   例：`B13_SETS=75 B13_GAMES=4 ./gradlew :app:cleanTestDebugUnitTest :app:testDebugUnitTest --tests 'com.cardforge.HiddenReadSoundnessTest'`
 *   （B13_FIRST・B13_TURNS・B13_OUT・B13_CONTROL も読む。報告は既定で build/hidden-read-report.txt）。
 */
class HiddenReadSoundnessTest {

    @Test
    fun `the mutations make warned cards of every kind and near cards without the warning`() {
        val base = RgCardGen.base()
        val counts = HashMap<String, Int>()
        fun count(key: String) { counts[key] = (counts[key] ?: 0) + 1 }
        for (set in 9861L..9864L) {
            val (lib, made) = RgDecks.pool(set, base, 40)
            val rng = Random(set)
            made.forEach { card ->
                val next = HiddenReadMutations.mutate(card, rng)
                if (next === card) return@forEach
                val found = validateCard(next, lib.master, lib)
                if (found.any { it.blocksSaving }) return@forEach
                val claims = hiddenReadClaims(next)
                if (found.any { it.code == IssueCode.HIDDEN_CONDITION }) count("warned") else count("near")
                if (claims.gate.any { !it.negated }) count("claim")
                if (claims.gate.any { it.negated }) count("negated")
                if (claims.gate.any { CARD_ACTIVATION in it.effects }) count("card")
                if (claims.force.isNotEmpty()) count("force")
                if (claims.zeroCounts.isNotEmpty()) count("zero")
                if (claims.unreached) count("unreached")
                if (found.any { it.code == IssueCode.HIDDEN_IN_FORCE }) count("inForce")
                if (found.any { it.code == IssueCode.HIDDEN_CONDITION && it.target.isCost() }) count("cost")
            }
        }
        listOf("warned", "near", "claim", "negated", "card", "force", "zero", "unreached", "inForce", "cost").forEach { assertTrue("$it: $counts", (counts[it] ?: 0) > 0) }
    }

    private fun IssueTarget.isCost() =
        (this is IssueTarget.Clause && part == EffectPart.COST) || (this is IssueTarget.Common && part == EffectPart.COST)

    @Test
    fun `hidden-card warnings hold in seeded self-play`() {
        val run = runNeverWorksSoundness(firstSet = 9851, sets = 2, games = 3, maxTurns = 24, mutate = HiddenReadMutations::mutate)
        assertTrue("no claim was made: the check has no teeth", run.claims > 0)
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }

    @Test
    fun `hidden-card warnings hold over at least 3000 generated cards`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set B13_SETS to run", env("B13_SETS") != null)
        val out = File(env("B13_OUT") ?: "build/hidden-read-report.txt")
        val control = env("B13_CONTROL") != null
        val run = runNeverWorksSoundness(
            firstSet = (env("B13_FIRST") ?: "9901").toLong(),
            sets = env("B13_SETS")!!.toInt(),
            games = (env("B13_GAMES") ?: "4").toInt(),
            maxTurns = (env("B13_TURNS") ?: "30").toInt(),
            out = out,
            control = control,
            mutate = HiddenReadMutations::mutate,
            extraControl = HiddenReadMutations::control
        )
        println("hidden-read report: ${out.absolutePath}")
        if (control) {
            // 見張りが効くことの確かめ：隣のカード（注意の出ない書き方）に足した同じ言い分が破られる。
            assertTrue("activatable near cards were not seen", run.counterexamples.any { "is activatable while the opponent's" in it })
            assertTrue("activated near cards were not seen", run.counterexamples.any { "was activated while the opponent's" in it })
            assertTrue("restrictions in force were not seen", run.counterexamples.any { " restricts " in it })
            assertTrue("stat changes were not seen", run.counterexamples.any { " changes 「" in it })
            assertTrue("hidden cards reached were not seen", run.counterexamples.any { " reaches the hidden " in it })
            return
        }
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }
}

/**
 * 生成したカードを、b13 の注意が出る書き方（と、その隣の働く書き方）に書き換える。保存を止める問題が出る書き換えは、
 * [runNeverWorksSoundness] が使わない。
 */
internal object HiddenReadMutations {
    private val zoneChoices = listOf(listOf(ZoneType.HAND), listOf(ZoneType.DECK), listOf(ZoneType.HAND, ZoneType.DECK))

    /** 中身を読むフィルタ（種類・レベル・効果の有無）。 */
    private fun content(rng: Random): List<CardFilter> = when (rng.nextInt(4)) {
        0 -> listOf(KindFilter(CardKind.MONSTER))
        1 -> listOf(KindFilter(listOf(CardKind.SPELL, CardKind.TRAP)[rng.nextInt(2)]))
        2 -> listOf(LevelFilter(Cmp.GE, rng.nextInt(3, 8)))
        else -> listOf(HasEffectFilter(rng.nextBoolean()))
    }

    private fun hidden(rng: Random, negate: Boolean = false) = CardExistsCondition(
        CardScope(who = PlayerRef.OPPONENT, zones = zoneChoices[rng.nextInt(3)], filters = content(rng), selection = SelectionMode.ALL),
        atLeast = if (negate) 1 else rng.nextInt(1, 3), negate = negate
    )

    /** 注意の出ない隣：自分の手札・相手の墓地を中身で、または相手の手札の枚数（中身を読まない）。 */
    private fun near(rng: Random) = when (rng.nextInt(3)) {
        0 -> CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = content(rng), selection = SelectionMode.ALL))
        1 -> CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, filters = content(rng), selection = SelectionMode.ALL))
        else -> CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.ALL), atLeast = rng.nextInt(1, 3))
    }

    private val gain = RecoverAction(PlayerRef.SELF, 300)

    private val ownMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    /** 相手の手札・デッキを中身で読む範囲（[near] なら中身を読まない隣）。 */
    private fun hiddenScope(rng: Random, near: Boolean = false) = CardScope(
        who = PlayerRef.OPPONENT, zones = zoneChoices[rng.nextInt(3)], filters = if (near) emptyList() else content(rng), selection = SelectionMode.ALL
    )

    /** 永続の効果を1つ足す（決定 D2 の注意が出る書き方と、その隣）。 */
    private fun addContinuous(card: CardDef, rng: Random): CardDef {
        val effect = card.effect ?: EffectText()
        val isNear = rng.nextInt(4) == 0
        fun add(clause: EffectClause, others: List<EffectClause> = effect.clauses) =
            card.copy(effect = effect.copy(clauses = others + clause))
        return when (rng.nextInt(3)) {
            // 【条件】で読む。働いているかは「〜できない」が状態の一覧に出るかで見る。
            0 -> add(EffectClause(
                mode = ActivationMode.CONTINUOUS,
                conditions = listOf(if (isNear) near(rng) else hidden(rng, negate = rng.nextInt(4) == 0)),
                actions = listOf(RestrictAction(listOf(PlayerRef.OPPONENT, PlayerRef.SELF)[rng.nextInt(2)],
                    listOf(RestrictionKind.DIRECT_ATTACK, RestrictionKind.CHANGE_POSITION, RestrictionKind.TRIBUTE)[rng.nextInt(3)]))
            ))
            // 攻撃力の増減の量で読む。ほかの永続の増減は外す（出どころで見分けるため）。
            1 -> add(
                EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(ownMonsters, StatKind.ATK,
                    deltaValue = CountValue(hiddenScope(rng, isNear), multiplier = 300)))),
                effect.clauses.map { c ->
                    if (!c.mode.isContinuous) c else c.copy(actions = c.actions.filterNot { it is ModifyStatAction }.ifEmpty { listOf(RecoverAction(PlayerRef.SELF, 100)) })
                }
            )
            // 範囲で読む。
            else -> {
                val scope = hiddenScope(rng, isNear)
                val step = when (rng.nextInt(5)) {
                    0 -> ModifyStatAction(scope, StatKind.ATK, delta = -300)
                    1 -> GrantProtectionAction(scope, ProtectionKind.EFFECT_DESTRUCTION)
                    2 -> PreventAttackAction(scope)
                    3 -> ReplaceDestinationAction(scope, MoveDestination.BANISHED)
                    else -> GrantEffectAction(scope, EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
                }
                add(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(step)))
            }
        }
    }

    /**
     * 【コスト】で、相手の手札・デッキのカードを中身で選んで動かす・見せる（レビュー b7 の RF-3）。4つに1つは注意の出ない隣
     * （「〜まで」・自分の手札・中身を読まない）。4つに1つは共通の【コスト】。
     */
    private fun addCost(card: CardDef, which: Int, rng: Random): CardDef {
        val effect = card.effect ?: return card
        val zones = zoneChoices[rng.nextInt(3)]
        val scope = when (if (rng.nextInt(4) == 0) rng.nextInt(3) else -1) {
            0 -> CardScope(who = PlayerRef.OPPONENT, zones = zones, filters = content(rng), upTo = true)
            1 -> CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = content(rng))
            2 -> CardScope(who = PlayerRef.OPPONENT, zones = zones)
            else -> CardScope(who = PlayerRef.OPPONENT, zones = zones, filters = content(rng), count = rng.nextInt(1, 3))
        }
        val cost = if (rng.nextBoolean()) MoveCost(scope, listOf(MoveDestination.GRAVEYARD, MoveDestination.BANISHED)[rng.nextInt(2)])
        else RevealCost(scope)
        return if (rng.nextInt(4) == 0) card.copy(effect = effect.copy(costs = effect.costs + cost))
        else card.copy(effect = effect.copy(clauses = effect.clauses.mapIndexed { i, c -> if (i == which) c.copy(costs = c.costs + cost) else c }))
    }

    fun mutate(card: CardDef, rng: Random): CardDef {
        val effect = card.effect ?: return card
        if (effect.clauses.isEmpty() || rng.nextDouble() >= 0.5) return card
        // 4割は永続の効果（決定 D2）。
        if (rng.nextDouble() < 0.4) return addContinuous(card, rng)
        // 1割5分は【コスト】（RF-3）。
        if (rng.nextDouble() < 0.15) {
            val standalone = effect.clauses.indices.filter { effect.clauses[it].hasWork && effect.clauses[it].mode.isStandalone }
            if (standalone.isNotEmpty()) return addCost(card, standalone[rng.nextInt(standalone.size)], rng)
        }
        val which = rng.nextInt(effect.clauses.size)
        val clause = effect.clauses[which]
        if (clause.mode.isContinuous || !clause.hasWork) return card
        fun replace(changed: EffectClause) =
            card.copy(effect = effect.copy(clauses = effect.clauses.mapIndexed { i, c -> if (i == which) changed else c }))
        // 【発動時】の効果は、場合分けか共通の【条件】だけ（その効果だけの【条件】は本物を読む）。
        val kind = if (clause.mode.isOnActivation) listOf(4, 5, 5, 6)[rng.nextInt(4)] else rng.nextInt(7)
        return when (kind) {
            0 -> replace(clause.copy(conditions = clause.conditions + hidden(rng)))
            1 -> replace(clause.copy(conditions = clause.conditions + hidden(rng, negate = true)))
            2, 3 -> replace(clause.copy(conditions = clause.conditions + near(rng)))
            4 -> card.copy(effect = effect.copy(conditions = effect.conditions + hidden(rng, negate = rng.nextInt(3) == 0)))
            // 場合分けを、相手の手札・デッキを中身で読むものだけにする（「無い」も）。
            5 -> replace(clause.copy(
                actions = clause.actions.filterNot { it.mayEndDuel() }.ifEmpty { listOf(gain) },
                branches = listOf(EffectBranch(conditions = listOf(hidden(rng, negate = rng.nextInt(3) == 0)), actions = listOf(gain)))
            ))
            // 隣：当てはまりうる、ほかの場合分けもある。
            else -> replace(clause.copy(
                actions = clause.actions.filterNot { it.mayEndDuel() }.ifEmpty { listOf(gain) },
                branches = listOf(
                    EffectBranch(conditions = listOf(hidden(rng)), actions = listOf(gain)),
                    EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                )
            ))
        }
    }

    /**
     * 見張りが効くことの確かめ（B13_CONTROL）：注意の出ない隣の【条件】（自分の手札・相手の墓地・相手の手札の枚数）にも、
     * 「相手の手札が公開されていない間は発動しない」という間違った言い分を足す。隣は働くので、見張りが破られたと言えるはず。
     */
    fun control(card: CardDef, issues: List<CardIssue>, claims: NeverWorksClaims) {
        val effect = card.effect ?: return
        // 決定 D2 の隣：中身を読まない（または自分・墓地の）永続の効果にも、同じ言い分を足す。
        effect.clauses.forEachIndexed { i, clause ->
            if (!clause.mode.isContinuous || !clause.hasWork) return@forEachIndexed
            val restrictions = clause.actions.filterIsInstance<RestrictAction>()
            if (restrictions.isNotEmpty() && clause.conditions.any { it is CardExistsCondition && it.scope.hiddenReach() == HiddenReach.NONE }) {
                claims.hiddenForce += HiddenGate(setOf(i), setOf(ZoneType.HAND), negated = false) to restrictions
            }
            clause.actions.forEach { a ->
                val count = (a as? ModifyStatAction)?.amountSpec as? CountValue
                if (count != null && count.scope.who == PlayerRef.OPPONENT && count.scope.hiddenReach() == HiddenReach.NONE &&
                    count.scope.zoneList.any { it.isHidden }
                ) claims.hiddenZero = count.scope.hiddenZones()
                val scope = when (a) {
                    is ModifyStatAction -> a.scope
                    is GrantProtectionAction -> a.scope
                    is PreventAttackAction -> a.scope
                    is ReplaceDestinationAction -> a.scope
                    is GrantEffectAction -> a.scope
                    else -> null
                }
                if (scope != null && scope.who == PlayerRef.OPPONENT && scope.zoneList.any { it.isHidden } && scope.hiddenReach() == HiddenReach.NONE) {
                    claims.hiddenUnreached = true
                }
            }
        }
        effect.clauses.forEachIndexed { i, clause ->
            if (!clause.hasWork || !clause.mode.isStandalone) return@forEachIndexed
            if (clause.conditions.any { it is CardExistsCondition && it.scope.hiddenReach() == HiddenReach.NONE }) {
                claims.hiddenGate += HiddenGate(setOf(i), setOf(ZoneType.HAND), negated = false)
            }
        }
    }
}
