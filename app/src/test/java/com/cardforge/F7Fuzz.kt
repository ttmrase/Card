package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Review b5 pass 7's aimed pool (in the suite since batch 6; the blind-card property test [BlindSwapPropertyTest] uses
 * [f7Pool]): generated-card self-play (f3Game, every check of passes 3-6, plus the blind-card swap probe [BlindSwapProbe]
 * when F7_HIDDEN is set) with a pool aimed at what the second fix pass changed: non-moving steps before counts / branches,
 * flips before filtered steps, random reveals and picks, reveal costs naming the shown card, lethal damage before draws,
 * stand-ins (draw / mill / opponent's hand) before LAST_HANDLED counts, tokens under restrictions, random costs.
 *
 * F7_FIRST=… F7_SETS=… F7_GAMES=… (report at RG_OUT); replay: F7_SEED=….
 */
class F7FuzzRun {
    private fun env(name: String) = System.getenv(name)

    @Test
    fun run() {
        assumeTrue("set F7_SETS", env("F7_SETS") != null)
        F5Hooks.install()
        if (env("F7_HIDDEN") != null) BlindSwapProbe.install()
        val out = File(env("RG_OUT") ?: "build/f7-report.txt")
        val base = F3Kit.base()
        val first = (env("F7_FIRST") ?: "130001").toLong()
        val sets = env("F7_SETS")!!.toInt()
        val games = (env("F7_GAMES") ?: "5").toInt()
        val results = ArrayList<Pair<String, F3Game>>()
        val start = System.currentTimeMillis()
        for (set in first until first + sets) {
            val pool = f7Pool(set, base)
            for (g in 0 until games) results += f3Game("regular", set, g, pool)
        }
        f3Report("aimed7", first, sets, results, start, out)
    }

    @Test
    fun replay() {
        assumeTrue("set F7_SEED", env("F7_SEED") != null)
        F5Hooks.install()
        if (env("F7_HIDDEN") != null) BlindSwapProbe.install()
        val seed = env("F7_SEED")!!.toLong()
        val out = File(env("RG_OUT") ?: "build/f7-replay.txt")
        val set = seed / 1000
        val pool = f7Pool(set, F3Kit.base())
        val (label, r) = f3Game("regular", set, (seed % 1000).toInt(), pool, traceLog = true)
        out.printWriter().use { w ->
            w.println("$label seed=${r.res.seed} turns=${r.res.turns} finished=${r.res.finished}")
            r.res.violations.forEach { w.println("V ${it.kind}: ${it.detail}") }
            r.res.trace.forEach { w.println(it) }
            w.println("== cards")
            pool.second.forEach { c -> w.println("${c.name} ${c.kind} " + kotlinx.serialization.json.Json.encodeToString(CardDef.serializer(), c)) }
        }
    }
}

internal fun f7Pool(set: Long, base: Library): Pair<Library, List<CardDef>> {
    val (lib0, made0) = RgDecks.pool(set, base, 22)
    var lib = lib0
    val made = made0.toMutableList()
    val gen = RgCardGen(set * 11 + 5, lib0.master, F3Kit.tokenIds)
    val r = kotlin.random.Random(set * 19 + 13)
    var serial = (set * 100).toInt()
    var guard = 0
    while (made.size < 40 && guard++ < 600) {
        val c = F7Kit.card(gen, r, serial++, lib) ?: continue
        made += c; lib = lib.copy(cards = lib.cards + c)
    }
    return lib to made
}

internal object F7Kit {
    fun card(gen: RgCardGen, r: kotlin.random.Random, serial: Int, lib: Library): CardDef? {
        fun <T> pick(l: List<T>) = l[r.nextInt(l.size)]
        fun chance(p: Double) = r.nextDouble() < p
        val who = listOf(PlayerRef.SELF, PlayerRef.SELF, PlayerRef.OPPONENT, PlayerRef.BOTH)
        val mon = listOf(KindFilter(CardKind.MONSTER))
        fun lastHandledCount(): ValueSpec = pick(listOf(
            LevelValue(LevelSource.LAST_HANDLED), AffectedCountValue(1),
            CountValue(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL, filters = mon), multiplier = 1)))
        fun counted(spec: ValueSpec): Action = when (r.nextInt(4)) {
            0, 1 -> DrawAction(PlayerRef.SELF, countValue = spec)
            2 -> DiscardAction(pick(who), countValue = spec)
            else -> MillAction(PlayerRef.SELF, countValue = spec)
        }
        fun plainCounted(): Action = when (r.nextInt(4)) {
            0, 1 -> DrawAction(pick(who), r.nextInt(1, 4))
            2 -> MillAction(pick(who), r.nextInt(1, 3))
            else -> SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.GRAVEYARD, ZoneType.DECK)), filters = mon, count = 1))
        }
        val kind = pick(listOf(CardKind.SPELL, CardKind.SPELL, CardKind.TRAP, CardKind.MONSTER))
        val costs = mutableListOf<Cost>()
        val actions: List<Action>
        var branches: List<EffectBranch> = emptyList()
        when (r.nextInt(12)) {
            // flip the opponent's monster, then a step whose filter reads it
            0 -> actions = listOf(
                ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1, selection = pick(listOf(SelectionMode.CHOOSE, SelectionMode.ALL, SelectionMode.RANDOM))), pick(listOf(Position.ATTACK, Position.DEFENSE))),
                pick(listOf(
                    DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(pick(Cmp.entries), r.nextInt(0, 31) * 100)), count = 1)),
                    DrawAction(PlayerRef.SELF, countValue = CountValue(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(LevelFilter(Cmp.GE, r.nextInt(1, 9))), selection = SelectionMode.ALL), multiplier = 1)),
                    BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(LevelFilter(pick(Cmp.entries), r.nextInt(1, 9))), count = 1)))))
            // a non-moving step, then a count or a branch that reads it
            1 -> {
                actions = listOf(pick(listOf(
                    AddCounterAction(CardScope(selfOnly = true), amount = r.nextInt(1, 4)),
                    DamageAction(pick(who), r.nextInt(1, 40) * 100),
                    RecoverAction(pick(who), r.nextInt(1, 20) * 100),
                    ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, r.nextInt(-10, 11) * 100))),
                    counted(pick(listOf(CounterValue(CardScope(selfOnly = true), multiplier = 1), CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(Cmp.GE, 1500)), selection = SelectionMode.ALL), multiplier = 1)))))
                branches = listOf(EffectBranch(conditions = listOf(pick(listOf(LifeCondition(pick(PlayerRef.entries), Cmp.LE, r.nextInt(10, 80) * 100), CounterCondition(value = r.nextInt(1, 4)), gen.condition(allowImmediate = false)))), actions = listOf(plainCounted())))
            }
            // a random / chosen reveal from the own deck or hand, then a count of the shown card
            2 -> actions = listOf(
                RevealAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.DECK, ZoneType.HAND)), count = r.nextInt(1, 3), selection = pick(listOf(SelectionMode.RANDOM, SelectionMode.CHOOSE)))),
                counted(lastHandledCount()))
            // a reveal cost, then the shown card
            3 -> {
                costs += RevealCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK)), filters = if (chance(0.5)) mon else emptyList(), count = 1, selection = pick(listOf(SelectionMode.RANDOM, SelectionMode.CHOOSE))))
                actions = listOf(pick(listOf(
                    SpecialSummonAction(CardScope(who = PlayerRef.SELF, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL)),
                    counted(lastHandledCount()),
                    ToHandAction(CardScope(who = PlayerRef.SELF, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL)))))
            }
            // lethal-ish damage, then draws
            4 -> actions = listOf(DamageAction(pick(who), r.nextInt(10, 90) * 100), DrawAction(pick(who), r.nextInt(1, 4)))
            // a draw / mill / opponent's discard (stand-ins), then a count of the handled cards
            5 -> actions = listOf(
                pick(listOf(DrawAction(PlayerRef.SELF, r.nextInt(1, 3)), MillAction(pick(who), r.nextInt(1, 3)), DiscardAction(PlayerRef.OPPONENT, 1, random = chance(0.5)),
                    ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, selection = SelectionMode.RANDOM)))),
                counted(lastHandledCount()))
            // a random cost, then a counted step
            6 -> {
                costs += MoveCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.GRAVEYARD, ZoneType.DECK)), count = r.nextInt(1, 3), selection = SelectionMode.RANDOM, upTo = chance(0.3)), pick(MoveDestination.entries))
                if (chance(0.5)) costs += pick(listOf(DiscardCost(1), PayLifeCost(0, amountValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 500)), BanishFromGraveCost(1, filters = mon)))
                actions = listOf(pick(listOf(plainCounted(), counted(lastHandledCount()))))
            }
            // tokens (maybe under a summon restriction), then a count of the field
            7 -> actions = listOfNotNull(
                if (chance(0.4)) RestrictAction(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON) else null,
                CreateTokenAction(pick(F3Kit.tokenIds), countValue = FixedValue(r.nextInt(1, 4))),
                counted(pick(listOf(AffectedCountValue(1), CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), multiplier = 1)))))
            // a card to the top of the deck, then a draw, then the hand
            8 -> actions = listOf(
                ToDeckAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = if (chance(0.5)) mon else emptyList(), count = 1), toBottom = false),
                DrawAction(PlayerRef.SELF, 1),
                pick(listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = mon, count = 1)), DiscardAction(PlayerRef.SELF, 1))))
            // destroy the opponent's set card, then a branch on what it was
            9 -> {
                actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = pick(listOf(ZoneType.SPELL_TRAP_ZONE, ZoneType.MONSTER_ZONE, ZoneType.FIELD)), count = 1, selection = pick(listOf(SelectionMode.CHOOSE, SelectionMode.RANDOM)))))
                branches = listOf(EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL, filters = listOf(KindFilter(pick(CardKind.entries)))))), actions = listOf(plainCounted())))
            }
            // random pick from the own graveyard / hand, then the handled card
            10 -> actions = listOf(
                pick(listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1, selection = SelectionMode.RANDOM)),
                    SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.GRAVEYARD, ZoneType.HAND, ZoneType.DECK)), filters = mon, count = 1, selection = SelectionMode.RANDOM)),
                    DiscardAction(PlayerRef.SELF, 1, random = true))),
                counted(lastHandledCount()))
            // anything from the generator with a counted step after it
            else -> actions = listOf(gen.action(kind = kind), counted(pick(listOf(AffectedCountValue(1), LevelValue(LevelSource.LAST_HANDLED), FixedValue(r.nextInt(1, 3))))))
        }
        var clause = EffectClause(quick = chance(0.3), costs = costs, actions = actions, branches = branches,
            branchMode = pick(BranchMode.entries),
            optionalSteps = emptyList())
        if (kind == CardKind.MONSTER && chance(0.5)) clause = clause.copy(locations = listOf(ActivationLocation.HAND))
        var effect = EffectText(clauses = listOf(clause))
        if (chance(0.2)) effect = effect.copy(clauses = effect.clauses + gen.clause(kind, 2))
        val card = CardDef(
            id = "rg-f7-$serial", name = "F7_$serial", kind = kind,
            level = if (kind == CardKind.MONSTER) r.nextInt(1, 9) else 4,
            attributeId = if (kind == CardKind.MONSTER) lib.master.attributes.firstOrNull()?.id else null,
            raceId = if (kind == CardKind.MONSTER) lib.master.races.firstOrNull()?.id else null,
            atk = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            def = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            effect = effect
        )
        val blocking = validateCard(card, lib.master, lib).firstOrNull { it.blocksSaving }
        if (blocking != null) { F5Stats.rejected += blocking.text; return null }
        return card
    }
}
