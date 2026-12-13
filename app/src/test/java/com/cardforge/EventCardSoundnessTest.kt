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
 * b11 の2つの注意（「その出来事の〜」を誘発しない効果で使う、「このカードを発動する」）の言い分が、生成したカードの自己対戦で
 * 破られないかを確かめる（[runNeverWorksSoundness] の見張りを使う）。
 *
 * 言い分（[NeverWorksClaims]）：
 * - 「その出来事の〜」のせいで自分では発動できない効果は、応答の外（手と手の間）で発動できる一覧に決して入らず、【発動時】の
 *   効果・共通の欄なら、カードの発動もできない（ほかのカードの誘発の「カードを発動する」で発動されることはあるので、発動の
 *   記録では見ない）。
 * - 「このカードを発動する」：どのカードも、自分の効果の処理の中で（誘発を除いて）自分を発動しない（ACTIVATED の出来事で、
 *   カードとその原因のカードが同じものが無い）。ほかに道の無い効果は、効果を与えられていない限り、発動の記録が付かず、
 *   発動できる一覧にも入らない。
 *
 * 生成器（[RgCardGen]）も「その出来事の〜」と「このカード」を作るが、誘発しない効果に入る数は少ない。そこで [EventCardMutations] で
 * 約45％のカードを書き換え、注意が出るカードと、その隣の働くカード（誘発する効果・「〜まで」・ほかに道のある自己発動・ほかの
 * カードを発動する処理）を両方作る。
 *
 * - [`b11 warnings hold in seeded self-play`]：いつも回る小さな実行。
 * - [`b11 warnings hold over at least 3000 generated cards`]：環境変数 B11_SETS があるときだけ。
 *   例：`B11_SETS=75 B11_GAMES=4 ./gradlew :app:cleanTestDebugUnitTest :app:testDebugUnitTest --tests 'com.cardforge.EventCardSoundnessTest'`
 *   （B11_FIRST・B11_TURNS・B11_OUT・B11_CONTROL も読む。報告は既定で build/event-card-report.txt）。
 */
class EventCardSoundnessTest {

    @Test
    fun `the mutations make cards with both warnings and effects their owner can never activate`() {
        val base = RgCardGen.base()
        var event = 0
        var self = 0
        var eventBlocked = 0
        var eventCardBlocked = 0
        var selfBlocked = 0
        var selfCardBlocked = 0
        var eventNear = 0
        var selfNear = 0
        for (set in 9601L..9604L) {
            val (lib, made) = RgDecks.pool(set, base, 40)
            val rng = Random(set)
            made.forEach { card ->
                val next = EventCardMutations.mutate(card, rng)
                val found = validateCard(next, lib.master, lib)
                if (found.any { it.blocksSaving }) return@forEach
                val blocks = ownActivationBlocks(next)
                if (found.any { it.code == IssueCode.EVENT_CARD_OUTSIDE_TRIGGER }) {
                    event++
                    if (blocks.eventCard.any { it >= 0 }) eventBlocked++
                    if (CARD_ACTIVATION in blocks.eventCard) eventCardBlocked++
                    if (blocks.eventCard.isEmpty()) eventNear++
                }
                if (found.any { it.code == IssueCode.ACTIVATE_SELF }) {
                    self++
                    if (blocks.selfActivation.any { it >= 0 }) selfBlocked++
                    if (CARD_ACTIVATION in blocks.selfActivation) selfCardBlocked++
                    if (blocks.selfActivation.isEmpty()) selfNear++
                }
            }
        }
        val counts = "event $event (blocked $eventBlocked, card $eventCardBlocked, near $eventNear), " +
            "self $self (blocked $selfBlocked, card $selfCardBlocked, near $selfNear)"
        listOf(event, self, eventBlocked, eventCardBlocked, selfBlocked, selfCardBlocked, eventNear, selfNear)
            .forEach { assertTrue(counts, it > 0) }
    }

    @Test
    fun `b11 warnings hold in seeded self-play`() {
        val run = runNeverWorksSoundness(firstSet = 9501, sets = 2, games = 3, maxTurns = 24, mutate = EventCardMutations::mutate)
        assertTrue("no claim was made: the check has no teeth", run.claims > 0)
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }

    @Test
    fun `b11 warnings hold over at least 3000 generated cards`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set B11_SETS to run", env("B11_SETS") != null)
        val out = File(env("B11_OUT") ?: "build/event-card-report.txt")
        val control = env("B11_CONTROL") != null
        val run = runNeverWorksSoundness(
            firstSet = (env("B11_FIRST") ?: "9701").toLong(),
            sets = env("B11_SETS")!!.toInt(),
            games = (env("B11_GAMES") ?: "4").toInt(),
            maxTurns = (env("B11_TURNS") ?: "30").toInt(),
            out = out,
            control = control,
            mutate = EventCardMutations::mutate,
            extraControl = EventCardMutations::control
        )
        println("event-card report: ${out.absolutePath}")
        if (control) {
            // 見張りが効くことの確かめ：隣のカードに足した間違った言い分が破られる。
            assertTrue("activations by effect were not seen", run.counterexamples.any { "(control claim)" in it })
            assertTrue("ungiven activations were not seen", run.counterexamples.any { "without given effects" in it })
            assertTrue("open effects were not seen", run.counterexamples.any { "EVENT_CARD_OUTSIDE_TRIGGER" in it && "outside a response" in it })
            assertTrue("card activations were not seen", run.counterexamples.any { "can be activated as a card" in it })
            return
        }
        assertEquals(run.counterexamples.joinToString("\n"), emptyList<String>(), run.counterexamples)
    }
}

/**
 * 生成したカードを、b11 の注意が出る書き方（と、その隣の働く書き方）に書き換える。保存を止める問題が出る書き換えは、
 * [runNeverWorksSoundness] が使わない。
 */
internal object EventCardMutations {
    private val eventRefs = listOf(TriggerCardRef.EVENT_CARD, TriggerCardRef.SOURCE_CARD)

    private fun refScope(rng: Random, upTo: Boolean = false) =
        CardScope(who = PlayerRef.BOTH, triggerCard = eventRefs[rng.nextInt(2)], upTo = upTo)

    /** 「〜した場合」を外す（半分は残し、誘発する隣にする）。 */
    private fun maybeUntrigger(clause: EffectClause, rng: Random): EffectClause =
        if (rng.nextBoolean()) clause.copy(conditions = clause.conditions.filter { !hasEvent(it) }, timing = EffectTiming.ON_ACTIVATE)
        else clause

    private fun hasEvent(c: Condition): Boolean = when (c) {
        is EventCondition -> c.window == EventWindow.IMMEDIATE
        is AnyOfCondition -> c.conditions.any { hasEvent(it) }
        else -> false
    }

    fun mutate(card: CardDef, rng: Random): CardDef {
        val effect = card.effect ?: return card
        if (effect.clauses.isEmpty() || rng.nextDouble() >= 0.45) return card
        val which = rng.nextInt(effect.clauses.size)
        val clause = effect.clauses[which]
        if (clause.mode.isContinuous) return card
        fun replace(changed: EffectClause) =
            card.copy(effect = effect.copy(clauses = effect.clauses.mapIndexed { i, c -> if (i == which) changed else c }))
        // 魔法・罠は少ないので、【発動時】の書き換え（7）を多めに選ぶ。
        val kind = if (card.kind != CardKind.MONSTER && rng.nextInt(4) == 0) 7 else rng.nextInt(10)
        return when (kind) {
            // 必ず数える処理の対象を「その出来事の〜」にする。
            0 -> replace(maybeUntrigger(clause, rng).let { it.copy(actions = it.actions + DestroyAction(refScope(rng))) })
            // 「〜することができる」の処理として足す（何もしない隣）。
            1 -> replace(clause.copy(actions = clause.actions + BanishAction(refScope(rng)), optionalSteps = clause.optionalSteps + clause.actions.size))
            // コスト（「〜まで」の隣も）。
            2 -> replace(maybeUntrigger(clause, rng).let {
                it.copy(costs = it.costs + when (rng.nextInt(3)) {
                    0 -> MoveCost(refScope(rng, upTo = rng.nextInt(3) == 0), MoveDestination.GRAVEYARD)
                    1 -> RevealCost(refScope(rng))
                    else -> CounterCost(refScope(rng), amount = 1)
                })
            })
            // 【条件】（「無い」を求める隣も）。
            3 -> replace(maybeUntrigger(clause, rng).let {
                it.copy(conditions = it.conditions + CardExistsCondition(refScope(rng), negate = rng.nextInt(3) == 0))
            })
            // そのモンスターのレベルの数だけ。
            4 -> replace(maybeUntrigger(clause, rng).let {
                it.copy(actions = it.actions + DamageAction(PlayerRef.OPPONENT, amountValue = LevelValue(LevelSource.EVENT_CARD, 100)))
            })
            // 「このカードを発動する」を足す（ときどき「〜することができる」）。
            5 -> replace(clause.copy(
                actions = clause.actions + ActivateCardAction(CardScope(selfOnly = true)),
                optionalSteps = if (rng.nextInt(3) == 0) clause.optionalSteps + clause.actions.size else clause.optionalSteps
            ))
            // ほかに道の無い「このカードを発動する」：効果を1つだけにする（魔法・罠なら【発動時】、半分は永続を残す隣）。
            6 -> {
                val step = listOf(DrawAction(PlayerRef.SELF, 1), ActivateCardAction(CardScope(selfOnly = true)))
                val only = if (card.kind == CardKind.MONSTER) EffectClause(actions = step)
                else EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = step)
                val keep = if (card.kind != CardKind.MONSTER && rng.nextBoolean()) effect.clauses.filter { it.mode.isContinuous } else emptyList()
                card.copy(effect = EffectText(clauses = listOf(only) + keep))
            }
            // 魔法・罠の【発動時】で「その出来事の〜」が要る（モンスターなら 0 と同じ）。
            7 -> if (card.kind == CardKind.MONSTER) replace(clause.copy(conditions = clause.conditions.filter { !hasEvent(it) },
                timing = EffectTiming.ON_ACTIVATE, actions = clause.actions + ToHandAction(refScope(rng))))
            else replace(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DestroyAction(refScope(rng)))))
            // ほかのカードを発動する処理（見張りの確かめの隣）。
            8 -> replace(clause.copy(actions = clause.actions + ActivateCardAction(CardScope(
                who = PlayerRef.SELF, zone = if (rng.nextBoolean()) ZoneType.GRAVEYARD else ZoneType.HAND,
                filters = listOf(KindFilter(CardKind.SPELL)), count = 1, upTo = rng.nextBoolean()
            ))))
            // 誘発する効果で「その出来事の〜」を使う（働く隣）。
            else -> replace(clause.copy(
                mode = ActivationMode.OPTIONAL,
                conditions = clause.conditions.filter { !hasEvent(it) } +
                    EventCondition(listOf(GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED, GameEventType.DESTROYED)[rng.nextInt(3)],
                        who = PlayerRef.BOTH),
                actions = clause.actions + ToHandAction(refScope(rng, upTo = true))
            ))
        }
    }

    /**
     * 見張りが効くことの確かめ（B11_CONTROL）：わざと間違った言い分を足し、見張りがそれを破られたと言えることを見る。
     * - ほかのカードを発動する処理を持つカード：その効果は、ほかのカードを決して発動させない（ACTIVATED の出来事の見張り）。
     * - どのカードも：自分から発動する効果（魔法・罠ならカードの発動も）は、効果を与えられていなければ発動の記録が付かず、
     *   発動できる一覧に入らない（「このカードを発動する」の言い分と同じ見張り）。
     * - 何もしないだけの「その出来事の〜」がある効果：応答の外で発動できる一覧に入らない。
     */
    fun control(card: CardDef, issues: List<CardIssue>, claims: NeverWorksClaims) {
        val effect = card.effect ?: return
        if (effect.clauses.any { c -> (c.actions + c.branches.flatMap { it.actions }).any { it is ActivateCardAction && !it.scope.selfOnly } }) {
            claims.controlActivatesNothing = true
        }
        // 「効果を与えられていない間は〜」の見張り：どのカードの、自分から発動する効果にも（魔法・罠ならカードの発動にも）足す。
        val standalone = effect.clauses.indices.filter { effect.clauses[it].mode.isStandalone }
        claims.neverActivatedUngiven += standalone
        claims.neverActivatableAtRestUngiven += standalone
        if (card.kind != CardKind.MONSTER) {
            claims.neverActivatedUngiven += CARD_ACTIVATION
            claims.neverActivatableAtRestUngiven += CARD_ACTIVATION
            claims.neverCardActivatableAtRest = true
        }
        // 「その出来事の〜」の隣（何もしないだけの処理）：応答の外で発動できる一覧に入らない、と足す。
        val blocks = ownActivationBlocks(card)
        issues.filter { it.code == IssueCode.EVENT_CARD_OUTSIDE_TRIGGER && !it.inGrantedEffect }.forEach { issue ->
            val i = (issue.target as? IssueTarget.Clause)?.clause ?: return@forEach
            if (i !in blocks.eventCard && effect.clauses[i].mode.isStandalone) claims.neverActivatableAtRest += i
        }
    }
}
