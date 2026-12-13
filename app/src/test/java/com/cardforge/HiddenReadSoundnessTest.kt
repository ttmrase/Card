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
 * b13 の注意（相手の手札・デッキのカードを中身で読む【条件】：[IssueCode.HIDDEN_CONDITION]）の言い分が、生成したカードの
 * 自己対戦で破られないかを確かめる（[runNeverWorksSoundness] の見張りを使う）。
 *
 * 言い分（[NeverWorksClaims.hiddenGate]、[hiddenReadClaims]）：効果の【条件】・共通の【条件】・全ての場合分けが、相手の手札・
 * デッキのカードを中身で読むなら、そのカードが1枚も公開されていない間（「無い」を求めるなら、公開されていないカードが1枚でも
 * ある間）、その効果（カードの発動）は、手と手の間に発動できる一覧に入らず、発動の記録も付かない。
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
            }
        }
        listOf("warned", "near", "claim", "negated", "card").forEach { assertTrue("$it: $counts", (counts[it] ?: 0) > 0) }
    }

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

    fun mutate(card: CardDef, rng: Random): CardDef {
        val effect = card.effect ?: return card
        if (effect.clauses.isEmpty() || rng.nextDouble() >= 0.5) return card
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
        effect.clauses.forEachIndexed { i, clause ->
            if (!clause.hasWork || !clause.mode.isStandalone) return@forEachIndexed
            if (clause.conditions.any { it is CardExistsCondition && it.scope.hiddenReach() == HiddenReach.NONE }) {
                claims.hiddenGate += HiddenGate(setOf(i), setOf(ZoneType.HAND), negated = false)
            }
        }
    }
}
