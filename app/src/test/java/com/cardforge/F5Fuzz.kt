package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Review b5, r-engine-fuzz-5 (throwaway): the generated-card self-play of pass 3/4 (F3Fuzz's f3Play, all its checks), with a
 * pool aimed at the sites of the cause tables (A: estimate vs do, B: dispatch, C: references across windows) and one more check
 * (response-non-quick: the response window offers a non-quick clause or a spell's card activation).
 *
 * F5_KIND=regular5|wider5 F5_FIRST=… F5_SETS=… F5_GAMES=… (report at RG_OUT); replay: F5_KIND=… F5_SEED=….
 */
class F5FuzzRun {
    private fun env(name: String) = System.getenv(name)

    @Test
    fun run() {
        assumeTrue("set F5_SETS", env("F5_SETS") != null)
        F5Hooks.install()
        if (env("F7_HIDDEN") != null) BlindSwapProbe.install()
        val kind = env("F5_KIND") ?: "regular5"
        val out = File(env("RG_OUT") ?: "build/f5-report.txt")
        runF5(kind, (env("F5_FIRST") ?: "60001").toLong(), env("F5_SETS")!!.toInt(), (env("F5_GAMES") ?: "5").toInt(), out)
    }

    @Test
    fun replay() {
        assumeTrue("set F5_SEED", env("F5_SEED") != null)
        F5Hooks.install()
        if (env("F7_HIDDEN") != null) BlindSwapProbe.install()
        val seed = env("F5_SEED")!!.toLong()
        val kind = env("F5_KIND") ?: "regular5"
        val out = File(env("RG_OUT") ?: "build/f5-replay.txt")
        val base = F3Kit.base()
        val set = seed / 1000
        val pool = f5Pool(kind, set, base)
        val (label, r) = f3Game(if (kind == "regular5") "regular" else "wider", set, (seed % 1000).toInt(), pool, traceLog = true)
        out.printWriter().use { w ->
            w.println("$label seed=${r.res.seed} turns=${r.res.turns} finished=${r.res.finished}")
            r.res.violations.forEach { w.println("V ${it.kind}: ${it.detail}") }
            r.res.trace.forEach { w.println(it) }
            w.println("== cards")
            pool.second.forEach { c -> w.println("${c.name} ${c.kind} " + kotlinx.serialization.json.Json.encodeToString(CardDef.serializer(), c)) }
        }
    }
}

/** Extra check plugged into f3Play's interaction (see the F3Fuzz.kt hook). */
internal object F5Hooks {
    private val responseDepth = GameEngine::class.java.getDeclaredField("responseDepth").also { it.isAccessible = true }
    private val labels = (0 until 12).associateBy { "${EffectNumbers.circled(it)} の効果" }

    fun install() {
        F3Hook.option = { engine, fuzz, playerIndex, options, info ->
            // 応答の発動はやめられる問い合わせ（cancellable）。誘発の中の「カードを発動する」（やめられない）は応答ではない。
            if (engine != null && info.purpose == PromptPurpose.CHOOSE_EFFECT && info.cancellable && (responseDepth.get(engine) as Int) > 0) {
                val subject = info.subject
                val effect = subject?.let { engine.effectOf(it) }
                if (subject != null && effect != null) {
                    for (o in options) {
                        if (o == "このカードを発動する") {
                            if (subject.card.kind == CardKind.SPELL) fuzz.violate("response-non-quick", "P$playerIndex response offers the card activation of spell ${subject.card.name}: $options")
                            continue
                        }
                        val i = labels[o] ?: continue
                        if (!engine.isQuickEffect(subject, effect, i)) fuzz.violate("response-non-quick", "P$playerIndex response offers non-quick '$o' of ${subject.card.name}: $options")
                    }
                }
            }
        }
    }
}

/** regular5: RgCardGen 26 + F5Kit 14. wider5: RgCardGen 16 + F3Kit 10 + F5Kit 14. */
internal fun f5Pool(kind: String, set: Long, base: Library): Pair<Library, List<CardDef>> {
    val (lib0, made0) = RgDecks.pool(set, base, if (kind == "regular5") 26 else 16)
    var lib = lib0
    val made = made0.toMutableList()
    val gen = RgCardGen(set * 7 + 3, lib0.master, F3Kit.tokenIds)
    val r = kotlin.random.Random(set * 17 + 11)
    var serial = (set * 100).toInt()
    var guard = 0
    if (kind != "regular5") {
        while (made.size < 26 && guard++ < 300) {
            val c = F3Kit.card(gen, r, serial++, lib) ?: continue
            made += c; lib = lib.copy(cards = lib.cards + c)
        }
    }
    guard = 0
    while (made.size < 40 && guard++ < 600) {
        val c = F5Kit.card(gen, r, serial++, lib, made) ?: continue
        made += c; lib = lib.copy(cards = lib.cards + c)
    }
    return lib to made
}

internal fun runF5(kind: String, firstSet: Long, sets: Int, games: Int, out: File) {
    val base = F3Kit.base()
    val results = ArrayList<Pair<String, F3Game>>()
    val start = System.currentTimeMillis()
    for (set in firstSet until firstSet + sets) {
        val pool = f5Pool(kind, set, base)
        for (g in 0 until games) results += f3Game(if (kind == "regular5") "regular" else "wider", set, g, pool)
    }
    f3Report(kind, firstSet, sets, results, start, out)
}

internal object F5Stats { val rejected = java.util.Collections.synchronizedList(ArrayList<String>()) }

internal object F5Kit {
    private val gyAll = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL)
    private val events = listOf(GameEventType.SUMMONED, GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED,
        GameEventType.DESTROYED, GameEventType.SENT_TO_GRAVEYARD, GameEventType.CARD_DRAWN, GameEventType.ACTIVATED,
        GameEventType.DAMAGE_TAKEN, GameEventType.LEFT_FIELD, GameEventType.REVEALED)

    fun card(gen: RgCardGen, r: kotlin.random.Random, serial: Int, lib: Library, made: List<CardDef>): CardDef? {
        fun <T> pick(l: List<T>) = l[r.nextInt(l.size)]
        fun chance(p: Double) = r.nextDouble() < p
        val who = listOf(PlayerRef.SELF, PlayerRef.SELF, PlayerRef.OPPONENT, PlayerRef.BOTH)
        fun counted(): Action = when (r.nextInt(6)) {
            0, 1 -> DrawAction(pick(who), r.nextInt(1, 3))
            2 -> MillAction(pick(who), r.nextInt(1, 3))
            3 -> DiscardAction(pick(who), r.nextInt(1, 3))
            4 -> CreateTokenAction(pick(F3Kit.tokenIds), countValue = FixedValue(r.nextInt(1, 3)))
            else -> SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD)), filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
        }
        fun growingValue(scale: Int): ValueSpec = when (r.nextInt(3)) {
            0 -> CountValue(gyAll, multiplier = scale)
            1 -> CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, selection = SelectionMode.ALL), multiplier = scale)
            else -> CountValue(CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = scale)
        }
        val kind = pick(listOf(CardKind.MONSTER, CardKind.SPELL, CardKind.SPELL, CardKind.TRAP))
        var effect: EffectText
        when (r.nextInt(12)) {
            // A: activate a card, then a counted step
            0 -> effect = EffectText(clauses = listOf(EffectClause(quick = chance(0.3), actions = listOf(
                ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.DECK, ZoneType.HAND, ZoneType.GRAVEYARD)), count = 1,
                    filters = if (chance(0.5)) listOf(KindFilter(CardKind.SPELL)) else emptyList())),
                counted()))))
            // A: material summon from the deck / hand, then a counted step
            1 -> effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
                MaterialSummonAction(
                    summon = CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.DECK, ZoneType.HAND)), filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
                    material = CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.MONSTER_ZONE, ZoneType.HAND, ZoneType.FIELD)), filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
                    destination = pick(MoveDestination.entries),
                    requirement = pick(MaterialRequirement.entries), count = r.nextInt(1, 3)),
                counted()))))
            // A: return to hand/deck (tokens vanish), then a counted step
            2 -> effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
                if (chance(0.5)) ToDeckAction(CardScope(who = pick(who), zone = ZoneType.MONSTER_ZONE, count = 1, selection = pick(SelectionMode.entries)))
                else ToHandAction(CardScope(who = pick(who), zone = ZoneType.MONSTER_ZONE, count = 1, selection = pick(SelectionMode.entries))),
                counted()))))
            // A: a cost whose amount grows with an earlier cost
            3 -> effect = EffectText(clauses = listOf(EffectClause(quick = chance(0.3),
                costs = listOf(
                    when (r.nextInt(4)) { 0 -> DiscardCost(1); 1 -> MillCost(r.nextInt(1, 3)); 2 -> TributeCost(1); else -> MoveCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.FIELD)), count = 1), MoveDestination.GRAVEYARD) },
                    when (r.nextInt(4)) {
                        0, 1 -> PayLifeCost(0, amountValue = growingValue(pick(listOf(300, 500, 1000, 2000))))
                        2 -> TributeCost(0, countValue = growingValue(1))
                        else -> MoveCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.GRAVEYARD)), countSpec = growingValue(1)), pick(MoveDestination.entries))
                    }),
                actions = listOf(gen.action(kind = kind)))))
            // C: two kinds of grant on the same receivers (limits, triggers that remove a granter)
            4 -> effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(GrantEffectAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
                if (chance(0.5)) EffectClause(actions = listOf(pick(listOf(DamageAction(PlayerRef.OPPONENT, 300), DrawAction(PlayerRef.SELF, 1), DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.SPELL_TRAP_ZONE, count = 1))))),
                    limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1)))
                else EffectClause(mode = pick(listOf(ActivationMode.MANDATORY, ActivationMode.OPTIONAL)),
                    conditions = listOf(EventCondition(pick(events), who = pick(PlayerRef.entries))),
                    limits = if (chance(0.5)) listOf(UsageLimit(LimitScope.THIS_CARD, 1)) else emptyList(),
                    actions = listOf(pick(listOf(DamageAction(PlayerRef.OPPONENT, 200), DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, count = 1, selection = SelectionMode.RANDOM)), MillAction(PlayerRef.SELF, 1)))))
            )))))
            // B: a hand / graveyard / banished trigger on a general event
            5 -> effect = EffectText(clauses = listOf(EffectClause(
                mode = pick(listOf(ActivationMode.MANDATORY, ActivationMode.OPTIONAL)),
                locations = listOf(pick(listOf(ActivationLocation.HAND, ActivationLocation.GRAVEYARD, ActivationLocation.BANISHED))),
                conditions = listOf(EventCondition(pick(events), who = pick(PlayerRef.entries))),
                limits = if (chance(0.5)) listOf(UsageLimit(LimitScope.THIS_CARD, 1)) else emptyList(),
                costs = if (chance(0.3)) listOf(DiscardSelfCost(chance(0.5))) else emptyList(),
                actions = listOf(pick(listOf(DamageAction(PlayerRef.OPPONENT, 300), SpecialSummonAction(CardScope(selfOnly = true)), ToHandAction(CardScope(selfOnly = true)),
                    DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1))))))))
            // B: a summon trigger that moves the other side's monsters (sends them to the zones of 5)
            6 -> effect = EffectText(clauses = listOf(EffectClause(
                mode = pick(listOf(ActivationMode.MANDATORY, ActivationMode.OPTIONAL)),
                conditions = listOf(EventCondition(pick(listOf(GameEventType.SUMMONED, GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED, GameEventType.ACTIVATED, GameEventType.CARD_DRAWN)), selfOnly = chance(0.6), who = PlayerRef.SELF)),
                actions = listOf(pick(listOf(
                    DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)),
                    ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)),
                    BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD, count = 1)),
                    DiscardAction(PlayerRef.OPPONENT, 1, random = true)))))))
            // A: quick and ignition clauses on one card; a spell with only a card activation
            7 -> effect = if (kind == CardKind.MONSTER || chance(0.5)) EffectText(clauses = listOf(
                EffectClause(quick = true, actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
                EffectClause(actions = listOf(gen.action(kind = kind)))))
                else EffectText(clauses = listOf(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(gen.action(kind = kind))),
                    EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 100)))))
            // pass-4 variants: on-activation + numbered with counted steps; two reveal costs + last handled
            8 -> effect = EffectText(costs = if (chance(0.4)) listOf(pick(listOf(PayLifeCost(500), DiscardCost(1), MillCost(1)))) else emptyList(), clauses = listOf(
                EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(counted()), costs = if (chance(0.3)) listOf(MillCost(1)) else emptyList()),
                EffectClause(actions = listOf(counted()), conditions = if (chance(0.4)) listOf(EventCondition(pick(events), who = pick(PlayerRef.entries))) else emptyList())))
            9 -> effect = EffectText(clauses = listOf(EffectClause(
                costs = listOf(RevealCost(CardScope(selfOnly = true)), RevealCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.MONSTER_ZONE)), count = 1, selection = pick(listOf(SelectionMode.CHOOSE, SelectionMode.RANDOM))))),
                actions = listOf(pick(listOf(ToHandAction(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL)),
                    DamageAction(PlayerRef.OPPONENT, 0, amountValue = LevelValue(LevelSource.LAST_HANDLED, 100)),
                    DestroyAction(CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL))))),
                locations = if (kind == CardKind.MONSTER) listOf(ActivationLocation.HAND) else emptyList())))
            // pass-4 variants: own summon / leave triggers with moves to the deck; REVEALED triggers; play locks on triggers
            10 -> effect = EffectText(clauses = listOf(EffectClause(
                mode = pick(listOf(ActivationMode.MANDATORY, ActivationMode.OPTIONAL)),
                conditions = listOf(EventCondition(pick(listOf(GameEventType.SUMMONED, GameEventType.LEFT_FIELD, GameEventType.REVEALED, GameEventType.SPECIAL_SUMMONED)), selfOnly = true)),
                playLocks = if (chance(0.4)) listOf(gen.playLock()) else emptyList(),
                actions = listOf(pick(listOf(ToDeckAction(CardScope(selfOnly = true)), DrawAction(PlayerRef.SELF, 1), counted()))))))
            // A/C: damage by the number of last handled cards after a nested activation; branches
            else -> effect = EffectText(clauses = listOf(EffectClause(
                actions = listOf(pick(listOf(ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)), DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1)))),
                    DamageAction(PlayerRef.OPPONENT, 0, amountValue = AffectedCountValue(500))),
                branchMode = pick(BranchMode.entries),
                branches = listOf(EffectBranch(conditions = listOf(gen.condition(allowImmediate = false)), actions = listOf(counted())),
                    EffectBranch(conditions = listOf(gen.condition(allowImmediate = false)), actions = listOf(counted()))))))
        }
        if (kind == CardKind.MONSTER) {
            // monsters cannot have on-activation clauses
            effect = effect.copy(clauses = effect.clauses.map { if (it.mode == ActivationMode.ON_ACTIVATION) it.copy(mode = ActivationMode.OPTIONAL) else it })
        }
        if (chance(0.25)) effect = effect.copy(clauses = effect.clauses + gen.clause(kind, 2))
        val card = CardDef(
            id = "rg-f5-$serial", name = "F5_$serial", kind = kind,
            level = if (kind == CardKind.MONSTER) r.nextInt(1, 9) else 4,
            attributeId = if (kind == CardKind.MONSTER) lib.master.attributes.firstOrNull()?.id else null,
            raceId = if (kind == CardKind.MONSTER) lib.master.races.firstOrNull()?.id else null,
            atk = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            def = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            effect = effect.copy(afterActivation = if (chance(0.15)) pick(AfterActivation.entries) else null)
        )
        val blocking = validateCard(card, lib.master, lib).firstOrNull { it.blocksSaving }
        if (blocking != null) { F5Stats.rejected += blocking.text; return null }
        return card
    }
}
