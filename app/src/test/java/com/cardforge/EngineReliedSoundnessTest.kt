package com.cardforge

import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * エンジンの最近の決まりに頼る注意（model/CardEngineRelied.kt）と決して満たされない【条件】（model/CardNeverHappens.kt）の
 * うち「決して働かない」もの（墓地・除外ゾーンの破壊、モンスターを魔法・罠ゾーンに置く、デッキより多い枚数、応答に使えない
 * 「無効にする」、「かつ」で並んだ種類の違う出来事、魔法・罠自身の召喚・攻撃の出来事、ありえない数）が、生成したカードの
 * 自己対戦で破られないかを確かめる（[runNeverWorksSoundness] の見張りを使う）。
 *
 * 生成器（[RgCardGen]）だけでは、こういう書き方はほとんど出ない（破壊の場所は場と手札だけ、など）。そこで、生成した
 * カードの一部を [EngineReliedMutations] で書き換え、注意が出るカードと、その隣の働くカードを両方作る。
 *
 * - [`engine-relied warnings hold in seeded self-play`]：いつも回る小さな実行。
 * - [`engine-relied warnings hold over at least 3000 generated cards`]：環境変数 B10_SETS があるときだけ。
 *   例：`B10_SETS=75 B10_GAMES=4 ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.EngineReliedSoundnessTest'`
 *   （B10_FIRST・B10_TURNS・B10_OUT・B10_CONTROL も読む。報告は既定で build/engine-relied-report.txt）。
 */
class EngineReliedSoundnessTest {

    private val newCodes = setOf(
        IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER, IssueCode.COUNT_OVER_DECK, IssueCode.NEGATE_OUTSIDE_RESPONSE,
        IssueCode.EVENTS_NEVER_TOGETHER, IssueCode.SELF_EVENT_IMPOSSIBLE, IssueCode.CONDITION_NEVER_MET
    )

    @Test
    fun `the mutations make cards with every new never-works warning`() {
        val base = RgCardGen.base()
        val seen = HashMap<IssueCode, Int>()
        for (set in 9301L..9304L) {
            val (lib, made) = RgDecks.pool(set, base, 40)
            val rng = Random(set)
            made.forEach { card ->
                val next = EngineReliedMutations.mutate(card, rng)
                validateCard(next, lib.master, lib).mapNotNull { it.code }.filter { it in newCodes }.distinct()
                    .forEach { seen[it] = (seen[it] ?: 0) + 1 }
            }
        }
        newCodes.forEach { assertTrue("no generated card got $it: $seen", (seen[it] ?: 0) > 0) }
    }

    @Test
    fun `engine-relied warnings hold in seeded self-play`() {
        val run = runNeverWorksSoundness(firstSet = 9201, sets = 2, games = 3, maxTurns = 24, mutate = EngineReliedMutations::mutate)
        assertTrue("no claim was made: the check has no teeth", run.claims > 0)
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }

    @Test
    fun `engine-relied warnings hold over at least 3000 generated cards`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set B10_SETS to run", env("B10_SETS") != null)
        val out = File(env("B10_OUT") ?: "build/engine-relied-report.txt")
        val run = runNeverWorksSoundness(
            firstSet = (env("B10_FIRST") ?: "9401").toLong(),
            sets = env("B10_SETS")!!.toInt(),
            games = (env("B10_GAMES") ?: "4").toInt(),
            maxTurns = (env("B10_TURNS") ?: "30").toInt(),
            out = out,
            control = env("B10_CONTROL") != null,
            mutate = EngineReliedMutations::mutate
        )
        println("engine-relied report: ${out.absolutePath}")
        if (env("B10_CONTROL") != null) {
            // 見張りが効くことの確かめ：わざと足した間違った言い分（応答の外で発動できない・応答に並ばない）が破られる。
            assertTrue("the control's false claims were not caught", run.counterexamples.any { "outside a response" in it })
            assertTrue("the control's false claims were not caught", run.counterexamples.any { "as a response" in it })
            return
        }
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }
}

/**
 * 生成したカードを、注意が出る書き方（と、その隣の働く書き方）に書き換える。どれも、カードの形はそのまま（保存を止める
 * 問題は出さない）。約4割のカードを書き換える。
 */
internal object EngineReliedMutations {
    fun mutate(card: CardDef, rng: Random): CardDef {
        val effect = card.effect ?: return card
        if (effect.clauses.isEmpty() || rng.nextDouble() >= 0.4) return card
        val which = rng.nextInt(effect.clauses.size)
        val clause = effect.clauses[which]
        if (clause.mode.isContinuous) return card
        val changed: EffectClause = when (rng.nextInt(9)) {
            // 破壊の対象の場所を、墓地・除外ゾーン（またはそれと場）にする。
            0 -> clause.copy(actions = clause.actions.map { a ->
                if (a is DestroyAction && !a.scope.selfOnly && a.scope.triggerCard == null) {
                    val zones = when (rng.nextInt(3)) {
                        0 -> listOf(ZoneType.GRAVEYARD)
                        1 -> listOf(ZoneType.BANISHED, ZoneType.GRAVEYARD)
                        else -> listOf(ZoneType.GRAVEYARD, ZoneType.MONSTER_ZONE)
                    }
                    DestroyAction(a.scope.copy(zone = zones.first(), zones = if (zones.size > 1) zones else emptyList()))
                } else a
            } + if (rng.nextBoolean()) listOf(DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, count = 1))) else emptyList())

            // 「無効にする」を足す。モンスターなら、応答に使える効果（誘発即時・強制）を外したものも作る。
            1 -> {
                val step = clause.copy(actions = clause.actions + NegateAction)
                if (card.kind == CardKind.MONSTER && rng.nextBoolean()) {
                    return card.copy(effect = effect.copy(clauses = effect.clauses.mapIndexed { i, c ->
                        val base = if (i == which) step else c
                        if (base.mode.isContinuous) base
                        else base.copy(quick = false, mode = ActivationMode.OPTIONAL)
                    }))
                }
                step
            }

            // ドロー・デッキから送る・捨てる枚数を、61〜（またはぴったり60）にする。
            2 -> {
                val n = if (rng.nextInt(4) == 0) DeckRules.MAX_SIZE else DeckRules.MAX_SIZE + 1 + rng.nextInt(200)
                val who = PlayerRef.entries[rng.nextInt(3)]
                clause.copy(actions = clause.actions + when (rng.nextInt(3)) {
                    0 -> DrawAction(who, n)
                    1 -> MillAction(who, n)
                    else -> DiscardAction(who, n)
                })
            }

            // 魔法・罠ゾーンにセットする・置く処理の対象を、モンスター（または罠）に絞る。
            3 -> {
                val kind = if (rng.nextInt(3) == 0) CardKind.TRAP else CardKind.MONSTER
                val scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(kind)), count = 1)
                clause.copy(actions = clause.actions + if (rng.nextBoolean()) SetSpellTrapAction(scope) else PlaceSpellTrapAction(scope))
            }

            // 自分の処理にまた誘発する【強制】の効果（注意は添え書きだが、エンジンの打ち切りも見張る）。
            4 -> if (clause.mode.isStandalone) clause.copy(
                mode = ActivationMode.MANDATORY, limits = emptyList(), oncePerTurn = false,
                conditions = listOf(EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)),
                actions = clause.actions + RecoverAction(PlayerRef.SELF, 100)
            ) else clause

            // b10 の 2.：種類の違う「〜した場合」を「かつ」で足す（またはそれを「または」でつないだ隣）。
            6 -> if (clause.mode.isStandalone) {
                val events = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.BOTH), EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.BOTH))
                clause.copy(conditions = clause.conditions + if (rng.nextBoolean()) events else listOf(AnyOfCondition(events)))
            } else clause

            // 「このカードが特殊召喚された・攻撃対象になった場合」（魔法・罠なら決して起きない。モンスターなら働く隣）。
            7 -> if (clause.mode.isStandalone) clause.copy(conditions = listOf(EventCondition(
                if (rng.nextBoolean()) GameEventType.SPECIAL_SUMMONED else GameEventType.ATTACK_TARGETED, selfOnly = true
            )) + clause.conditions.filter { it !is EventCondition }) else clause

            // 決して満たされない数（または、ぎりぎり満たされうる数）。
            8 -> clause.copy(conditions = clause.conditions + when (rng.nextInt(4)) {
                0 -> CounterCondition(CardScope(selfOnly = true), cmp = Cmp.LT, value = 0)
                1 -> ZoneCountCondition(PlayerRef.entries[rng.nextInt(3)], ZoneType.MONSTER_ZONE, Cmp.GT, 5)
                2 -> ZoneCountCondition(PlayerRef.SELF, ZoneType.HAND, Cmp.LT, 0)
                else -> ZoneCountCondition(PlayerRef.SELF, ZoneType.SPELL_TRAP_ZONE, Cmp.LE, 5)
            })

            // 「または」で出来事と状態をつなぐ。
            else -> if (clause.mode.isStandalone) clause.copy(
                conditions = clause.conditions + AnyOfCondition(listOf(
                    EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.BOTH), LifeCondition(PlayerRef.SELF, Cmp.GE, 0)
                ))
            ) else clause
        }
        if (changed == clause) return card
        return card.copy(effect = effect.copy(clauses = effect.clauses.mapIndexed { i, c -> if (i == which) changed else c }))
    }
}
