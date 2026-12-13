package com.cardforge

import com.cardforge.model.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Review b6 pass 8's aimed pool (r-engine-fuzz-8, R8Aimed.kt; in the suite since batch 6's second pass: the blind-card
 * property test [BlindSwapPropertyTest] uses [f8Pool]). Effects that flip, move, summon, reveal or put counters on a blind
 * card (the opponent's hand, deck or face-down cards) and then read it in a later step, count, branch or nested activation;
 * unique cards; play locks under 「カードを発動する」; draws before deck counts; negative multipliers; the opponent's
 * mandatory phase effects that the end-turn check estimates.
 *
 * Self-play with every check of passes 3-7 (f3Game) and, with F8_HIDDEN set, the swap probe [BlindSwapProbe] on every
 * F8_EVERY-th rest (default 2) with cards from another set as outside cards. F8_FIRST=… F8_SETS=… F8_GAMES=… (report at
 * RG_OUT); replay: F8_SEED=….
 */
class F8FuzzRun {
    private fun env(name: String) = System.getenv(name)

    private fun probe(set: Long, base: Library) {
        if (env("F8_HIDDEN") == null) return
        BlindSwapProbe.install((env("F8_EVERY") ?: "2").toInt())
        BlindSwapProbe.outside = blindSwapOutside(f8Pool(set + 500_000, base))
    }

    @Test
    fun run() {
        assumeTrue("set F8_SETS", env("F8_SETS") != null)
        F5Hooks.install()
        val out = File(env("RG_OUT") ?: "build/f8-report.txt")
        val base = F3Kit.base()
        val first = (env("F8_FIRST") ?: "190001").toLong()
        val sets = env("F8_SETS")!!.toInt()
        val games = (env("F8_GAMES") ?: "5").toInt()
        val results = ArrayList<Pair<String, F3Game>>()
        val start = System.currentTimeMillis()
        try {
            for (set in first until first + sets) {
                val pool = f8Pool(set, base)
                probe(set, base)
                for (g in 0 until games) results += f3Game("regular", set, g, pool)
            }
        } finally {
            BlindSwapProbe.uninstall()
        }
        f3Report("aimed8", first, sets, results, start, out)
    }

    @Test
    fun replay() {
        assumeTrue("set F8_SEED", env("F8_SEED") != null)
        F5Hooks.install()
        val seed = env("F8_SEED")!!.toLong()
        val out = File(env("RG_OUT") ?: "build/f8-replay.txt")
        val set = seed / 1000
        val base = F3Kit.base()
        val pool = f8Pool(set, base)
        probe(set, base)
        try {
            val (label, r) = f3Game("regular", set, (seed % 1000).toInt(), pool, traceLog = true)
            out.printWriter().use { w ->
                w.println("$label seed=${r.res.seed} turns=${r.res.turns} finished=${r.res.finished}")
                r.res.violations.forEach { w.println("V ${it.kind}: ${it.detail}") }
                r.res.trace.forEach { w.println(it) }
                w.println("== cards")
                pool.second.forEach { c -> w.println("${c.name} ${c.kind} " + kotlinx.serialization.json.Json.encodeToString(CardDef.serializer(), c)) }
            }
        } finally {
            BlindSwapProbe.uninstall()
        }
    }
}

internal fun f8Pool(set: Long, base: Library): Pair<Library, List<CardDef>> {
    val (lib0, made0) = RgDecks.pool(set, base, 16)
    var lib = lib0
    val made = made0.toMutableList()
    val gen = RgCardGen(set * 13 + 7, lib0.master, F3Kit.tokenIds)
    val r = kotlin.random.Random(set * 23 + 17)
    var serial = (set * 100).toInt()
    var guard = 0
    while (made.size < 40 && guard++ < 800) {
        val c = F8Kit.card(gen, r, serial++, lib) ?: continue
        made += c; lib = lib.copy(cards = lib.cards + c)
    }
    return lib to made
}

internal object F8Kit {
    fun card(gen: RgCardGen, r: kotlin.random.Random, serial: Int, lib: Library): CardDef? {
        fun <T> pick(l: List<T>) = l[r.nextInt(l.size)]
        fun chance(p: Double) = r.nextDouble() < p
        val mon = listOf(KindFilter(CardKind.MONSTER))
        val attrs = lib.master.attributes.map { it.id }.ifEmpty { listOf("a") }
        val oppHidden = listOf(ZoneType.HAND, ZoneType.HAND, ZoneType.DECK, ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE)
        fun sel() = pick(listOf(SelectionMode.CHOOSE, SelectionMode.CHOOSE, SelectionMode.RANDOM, SelectionMode.ALL))
        fun mult() = if (chance(0.3)) -1 else r.nextInt(1, 3)
        fun drawBy(spec: ValueSpec): Action = if (chance(0.7)) DrawAction(PlayerRef.SELF, countValue = spec) else MillAction(PlayerRef.SELF, countValue = spec)
        val handleBlind: () -> Action = {
            val sc = CardScope(who = PlayerRef.OPPONENT, zone = pick(oppHidden), filters = if (chance(0.4)) mon else emptyList(), count = 1, selection = pick(listOf(SelectionMode.CHOOSE, SelectionMode.RANDOM)))
            pick(listOf(BanishAction(sc), ToGraveAction(sc), DestroyAction(sc), ToHandAction(sc), DiscardAction(PlayerRef.OPPONENT, 1, random = chance(0.5))))
        }
        val kind = pick(listOf(CardKind.SPELL, CardKind.SPELL, CardKind.TRAP, CardKind.MONSTER))
        val costs = mutableListOf<Cost>()
        var actions: List<Action>
        var branches: List<EffectBranch> = emptyList()
        var playLocks: List<PlayLock> = emptyList()
        var unique: UniqueScope? = null
        var mode = ActivationMode.OPTIONAL
        var conditions: List<Condition> = emptyList()
        when (r.nextInt(11)) {
            // a blind card into a monster zone, then a kind-filtered count / target / position change
            0 -> actions = listOf(
                SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK)), filters = if (chance(0.5)) mon else emptyList(), count = 1, selection = pick(listOf(SelectionMode.CHOOSE, SelectionMode.RANDOM))), controller = pick(listOf(PlayerRef.SELF, PlayerRef.OPPONENT))),
                pick(listOf(
                    drawBy(CountValue(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, filters = mon, selection = SelectionMode.ALL), multiplier = mult(), base = if (chance(0.3)) 6 else 0)),
                    ChangePositionAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1), Position.DEFENSE),
                    DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, filters = listOf(KindFilter(pick(CardKind.entries))), count = 1)))))
            // flip / summon a blind card face up, then summon a known card (unique cards are in the pool)
            1 -> {
                actions = listOf(
                    pick(listOf(
                        ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1, selection = sel()), Position.ATTACK),
                        SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = mon, count = 1), controller = PlayerRef.OPPONENT))),
                    SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.GRAVEYARD, ZoneType.DECK)), filters = mon, count = 1)))
                if (kind == CardKind.MONSTER || chance(0.5)) unique = pick(UniqueScope.entries)
            }
            // handle a blind card, then the same-name filter on known cards (step, count or branch)
            2 -> {
                val same = listOf(AffectedNameFilter())
                actions = listOf(handleBlind(), pick(listOf(
                    drawBy(CountValue(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.DECK, ZoneType.GRAVEYARD, ZoneType.HAND)), filters = same, selection = SelectionMode.ALL), multiplier = mult(), base = if (chance(0.3)) 4 else 0)),
                    ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = same, count = 1)))))
                if (chance(0.5)) branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.DECK, ZoneType.GRAVEYARD, ZoneType.HAND)), filters = same))), actions = listOf(DrawAction(PlayerRef.SELF, r.nextInt(1, 4)))),
                    EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 500))))
            }
            // a blind card summoned to my field, then a nested activation of a play-locked card
            3 -> actions = listOf(
                SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = mon, count = 1)),
                ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.SPELL_TRAP_ZONE)), count = 1)))
            // a play-locked card (target of the nested activations above)
            4 -> {
                actions = listOf(pick(listOf(DrawAction(PlayerRef.SELF, 1), RecoverAction(PlayerRef.SELF, 300), DamageAction(PlayerRef.OPPONENT, 300))))
                playLocks = listOf(PlayLock(PlayerRef.SELF, pick(listOf(RestrictionKind.SPECIAL_SUMMON, RestrictionKind.ANY_SUMMON)), listOf(AttributeFilter(pick(attrs))), except = chance(0.7)))
            }
            // an own draw / mill, then a deck count or a random deck pick read by level
            5 -> actions = listOf(
                pick(listOf(DrawAction(PlayerRef.SELF, r.nextInt(1, 3)), MillAction(PlayerRef.SELF, r.nextInt(1, 3)))),
                pick(listOf(
                    drawBy(CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(pick(listOf(KindFilter(CardKind.MONSTER), LevelFilter(Cmp.GE, r.nextInt(3, 8))))), selection = SelectionMode.ALL), multiplier = mult())),
                    ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = mon, count = 1, selection = SelectionMode.RANDOM)))),
                drawBy(LevelValue(LevelSource.LAST_HANDLED, multiplier = 1)))
            // negative multipliers on blind / unknown amounts
            6 -> actions = listOf(
                pick(listOf(handleBlind(), ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, selection = SelectionMode.RANDOM)), MillAction(PlayerRef.SELF, 1))),
                drawBy(pick(listOf(
                    LevelValue(LevelSource.LAST_HANDLED, multiplier = -1, base = r.nextInt(6, 14)),
                    AffectedCountValue(multiplier = -1, base = r.nextInt(2, 5)),
                    CountValue(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = mon, selection = SelectionMode.ALL), multiplier = -1, base = r.nextInt(3, 7))))))
            // reveal / counters on blind cards, then read them
            7 -> actions = listOf(
                pick(listOf(
                    RevealAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = pick(listOf(SelectionMode.RANDOM, SelectionMode.CHOOSE, SelectionMode.ALL)))),
                    AddCounterAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD, count = 1, selection = sel()), amount = r.nextInt(1, 3)))),
                pick(listOf(
                    drawBy(LevelValue(LevelSource.LAST_HANDLED, multiplier = 1)),
                    drawBy(CountValue(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL, filters = mon), multiplier = 1)),
                    drawBy(CounterValue(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD, selection = SelectionMode.ALL), multiplier = 1)),
                    BanishAction(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(LevelFilter(Cmp.GE, 5)), selection = SelectionMode.ALL)))))
            // a mandatory phase effect (the opponent's end-turn check estimates it)
            8 -> {
                mode = ActivationMode.MANDATORY
                conditions = listOf(PhaseCondition(listOf(pick(listOf(Phase.BATTLE, Phase.MAIN2, Phase.END)))))
                actions = listOf(handleBlind(), pick(listOf(
                    drawBy(CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(AffectedNameFilter()), selection = SelectionMode.ALL), multiplier = 1)),
                    PreventAttackAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL)))))
            }
            // a branch on the opponent's hidden cards
            9 -> {
                actions = listOf(handleBlind())
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL, filters = listOf(KindFilter(pick(CardKind.entries)))))), actions = listOf(DrawAction(PlayerRef.SELF, r.nextInt(1, 3)))),
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = pick(oppHidden), filters = listOf(LevelFilter(Cmp.GE, r.nextInt(3, 9)))), negate = chance(0.5))), actions = listOf(MillAction(PlayerRef.SELF, r.nextInt(1, 3)))))
            }
            else -> actions = listOf(gen.action(kind = kind), handleBlind())
        }
        var clause = EffectClause(quick = chance(0.3), costs = costs, actions = actions, branches = branches, branchMode = pick(BranchMode.entries),
            playLocks = playLocks, mode = mode, conditions = conditions)
        if (kind == CardKind.MONSTER && mode == ActivationMode.OPTIONAL && chance(0.5)) clause = clause.copy(locations = listOf(ActivationLocation.HAND))
        var effect = EffectText(clauses = listOf(clause))
        if (chance(0.2)) effect = effect.copy(clauses = effect.clauses + gen.clause(kind, 2))
        val card = CardDef(
            id = "rg-f8-$serial", name = "F8_$serial", kind = kind,
            level = if (kind == CardKind.MONSTER) r.nextInt(1, 9) else 4,
            attributeId = if (kind == CardKind.MONSTER) pick(attrs) else null,
            raceId = if (kind == CardKind.MONSTER) lib.master.races.firstOrNull()?.id else null,
            atk = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            def = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            uniqueOnField = unique,
            effect = effect
        )
        val blocking = validateCard(card, lib.master, lib).firstOrNull { it.blocksSaving }
        if (blocking != null) { F5Stats.rejected += blocking.text; return null }
        return card
    }
}
