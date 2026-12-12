package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.data.LegacyMigration
import com.cardforge.model.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random

/**
 * 効果の型を全部使って、ランダムな（形の整った）カードを作る。レビュー b3（r-engine-generated）の道具。
 *
 * 述語・条件・コスト・数の指定・フィルタ（と旧データの永続効果）の全ての型と、エンジンが読む列挙値から選ぶ。
 * 絡み合う組み合わせを多めにする：自分を指す誘発、処理中のカードを動かす効果、発動したカードに触れるコスト、
 * フェイズ・ターン・デュエルを終える効果、両方のターンに働く効果。`validateCard` が止めないカード（編集画面が
 * 保存できるもの）だけを返す。[GeneratedCardFuzzTest] が使う。
 */
internal class RgCardGen(seed: Long, val master: MasterData, private val tokenIds: List<String>) {
    val r = Random(seed)
    private var serial = 0

    /** Cards the validator blocked, with the first blocking message (for the report). */
    val rejected = ArrayList<Pair<CardDef, String>>()

    private fun <T> pick(list: List<T>): T = list[r.nextInt(list.size)]
    private fun chance(p: Double) = r.nextDouble() < p
    private fun <T> some(list: List<T>, max: Int = 2): List<T> = List(r.nextInt(0, max + 1)) { pick(list) }.distinct()

    // ---- small values ------------------------------------------------------------------------------------------

    /** Usually small; sometimes 0, negative or huge (the editor's number field has no bounds). */
    private fun num(small: Int = 3, scale: Int = 1): Int = when {
        chance(0.02) -> -r.nextInt(1, 3) * scale
        chance(0.02) -> 0
        chance(0.01) -> 1_000_000_000
        else -> r.nextInt(1, small + 1) * scale
    }

    private fun counterId(): String? = if (chance(0.2)) null else pick(master.counters).id

    // ---- filters -----------------------------------------------------------------------------------------------

    fun filter(depth: Int = 0): CardFilter = when (r.nextInt(if (depth > 1) 12 else 14)) {
        0 -> KindFilter(pick(CardKind.entries))
        1 -> AttributeFilter(pick(master.attributes).id)
        2 -> RaceFilter(pick(master.races).id)
        3 -> CategoryFilter(pick(master.categories).id)
        4 -> LevelFilter(pick(Cmp.entries), r.nextInt(1, 9))
        5 -> AtkFilter(pick(Cmp.entries), r.nextInt(0, 30) * 100)
        6 -> DefFilter(pick(Cmp.entries), r.nextInt(0, 30) * 100)
        7 -> PositionFilter(pick(Position.entries))
        8 -> NameFilter(if (chance(0.5)) "rg" else "G" + r.nextInt(0, 4))
        9 -> HasEffectFilter(r.nextBoolean())
        10 -> AffectedNameFilter(r.nextBoolean())
        11 -> SummonedByThisFilter(r.nextBoolean())
        12 -> NotFilter(filter(depth + 1))
        else -> AnyFilter(List(r.nextInt(1, 3)) { filter(depth + 1) })
    }

    private fun filters(max: Int = 2): List<CardFilter> = if (chance(0.45)) emptyList() else List(r.nextInt(1, max + 1)) { filter() }

    // ---- scopes ------------------------------------------------------------------------------------------------

    private val anyZones = ZoneType.entries

    fun scope(
        zones: List<ZoneType> = anyZones,
        allowSelf: Boolean = true,
        who: PlayerRef? = null,
        selfBias: Double = 0.15,
        depth: Int = 0
    ): CardScope {
        if (allowSelf && chance(selfBias)) return CardScope(selfOnly = true)
        if (chance(0.08)) return CardScope(triggerCard = pick(TriggerCardRef.entries), filters = if (chance(0.3)) listOf(filter()) else emptyList())
        val zs = if (chance(0.2)) List(r.nextInt(1, 3)) { pick(zones) }.distinct() else listOf(pick(zones))
        val selection = pick(SelectionMode.entries)
        return CardScope(
            who = who ?: pick(PlayerRef.entries),
            zone = zs.first(),
            zones = if (zs.size > 1) zs else emptyList(),
            filters = filters(),
            count = r.nextInt(1, 4),
            selection = selection,
            countSpec = if (selection != SelectionMode.ALL && depth == 0 && chance(0.1)) value(depth + 1, countLike = true) else null,
            upTo = selection != SelectionMode.ALL && chance(0.25),
            excludeSelf = chance(0.15)
        )
    }

    // ---- values ------------------------------------------------------------------------------------------------

    fun value(depth: Int = 0, scale: Int = 1, countLike: Boolean = false): ValueSpec = when (if (depth > 1) 0 else r.nextInt(10)) {
        in 0..4 -> FixedValue(num(3, scale))
        5, 6 -> CountValue(scope(depth = depth + 1, allowSelf = false), multiplier = if (countLike) 1 else pick(listOf(1, 100, 300, 500)), base = if (chance(0.2)) num(2, scale) else 0)
        7 -> AffectedCountValue(multiplier = if (countLike) 1 else pick(listOf(1, 200, 500)), base = if (chance(0.2)) 1 else 0)
        8 -> CounterValue(scope(depth = depth + 1), counterId(), multiplier = if (countLike) 1 else pick(listOf(1, 100, 300)), base = 0)
        else -> LevelValue(pick(LevelSource.entries), multiplier = if (countLike) 1 else pick(listOf(1, 100, 200)), base = 0)
    }

    // ---- actions -----------------------------------------------------------------------------------------------

    private val monsterish = listOf(KindFilter(CardKind.MONSTER))

    /** One action. [continuous] biases toward actions that mean something in a continuous clause. */
    fun action(continuous: Boolean = false, granted: Boolean = false, kind: CardKind = CardKind.MONSTER): Action {
        val n = if (continuous && chance(0.8)) pick(listOf(5, 13, 14, 21, 22, 26, 27, 28)) else r.nextInt(31)
        return when (n) {
            0 -> DestroyAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD, ZoneType.HAND), selfBias = 0.25))
            1 -> BanishAction(scope(selfBias = 0.2))
            2 -> ToHandAction(scope(selfBias = 0.25))
            3 -> ToGraveAction(scope(selfBias = 0.25))
            4 -> ToDeckAction(scope(selfBias = 0.2), toBottom = r.nextBoolean())
            5 -> ModifyStatAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD)), pick(StatKind.entries), deltaValue = value(scale = 100).let { if (it is FixedValue && chance(0.3)) FixedValue(-it.value) else it })
            6 -> SpecialSummonAction(
                scope(listOf(ZoneType.HAND, ZoneType.GRAVEYARD, ZoneType.DECK, ZoneType.BANISHED, ZoneType.MONSTER_ZONE), selfBias = 0.3)
                    .let { if (!it.selfOnly && it.triggerCard == null && chance(0.6)) it.copy(filters = it.filters + monsterish) else it },
                controller = if (chance(0.15)) PlayerRef.OPPONENT else PlayerRef.SELF,
                positionChoices = some(Position.entries, 3)
            )
            7 -> ChangePositionAction(scope(listOf(ZoneType.MONSTER_ZONE)), pick(Position.entries))
            8 -> DrawAction(pick(PlayerRef.entries), countValue = value(countLike = true))
            9 -> DamageAction(pick(PlayerRef.entries), amountValue = value(scale = 300))
            10 -> RecoverAction(pick(PlayerRef.entries), amountValue = value(scale = 300))
            11 -> DiscardAction(pick(PlayerRef.entries), random = r.nextBoolean(), countValue = value(countLike = true))
            12 -> MillAction(pick(PlayerRef.entries), countValue = value(countLike = true))
            13 -> GrantProtectionAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD, ZoneType.SPELL_TRAP_ZONE)), pick(ProtectionKind.entries), pick(PlayerRef.entries))
            14 -> PreventAttackAction(scope(listOf(ZoneType.MONSTER_ZONE)))
            15 -> SetSpellTrapAction(scope(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD, ZoneType.SPELL_TRAP_ZONE), selfBias = 0.25))
            16 -> PlaceSpellTrapAction(scope(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD), selfBias = 0.2))
            17 -> ActivateCardAction(scope(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD, ZoneType.SPELL_TRAP_ZONE), selfBias = 0.15))
            18 -> AddCounterAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD, ZoneType.SPELL_TRAP_ZONE), selfBias = 0.5), counterId(), amountValue = value(countLike = true))
            19 -> RemoveCounterAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD), selfBias = 0.5), counterId(), amountValue = value(countLike = true))
            20 -> CreateTokenAction(pick(tokenIds), controller = if (chance(0.2)) PlayerRef.OPPONENT else PlayerRef.SELF, positionChoices = some(Position.entries, 3).ifEmpty { listOf(Position.ATTACK) }, countValue = value(countLike = true))
            21 -> ReplaceDestinationAction(scope(), pick(MoveDestination.entries))
            22 -> if (granted) RestrictAction(pick(PlayerRef.entries), pick(RestrictionKind.entries), filters(), r.nextBoolean(), pick(RestrictionDuration.entries))
            else GrantEffectAction(scope(listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD, ZoneType.HAND, ZoneType.GRAVEYARD)), grantedClause())
            23 -> AdvancePhaseAction(pick(PhaseAdvance.entries))
            24 -> RevealAction(scope(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE)), pick(RevealDuration.entries))
            25 -> NegateAction
            26 -> RestrictAction(pick(PlayerRef.entries), pick(RestrictionKind.entries), filters(), r.nextBoolean(), pick(RestrictionDuration.entries))
            27 -> PermitAction(pick(PlayerRef.entries), pick(PermissionKind.entries), filters(), r.nextBoolean(), pick(RestrictionDuration.entries))
            28 -> ExtraSummonAction(pick(PlayerRef.entries), r.nextInt(1, 3))
            29 -> MaterialSummonAction(
                summon = CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.GRAVEYARD, ZoneType.DECK)), filters = monsterish + filters(1), count = 1),
                material = CardScope(who = pick(listOf(PlayerRef.SELF, PlayerRef.SELF, PlayerRef.BOTH)), zone = pick(listOf(ZoneType.FIELD, ZoneType.MONSTER_ZONE, ZoneType.HAND, ZoneType.GRAVEYARD)), filters = monsterish + filters(1), selection = SelectionMode.CHOOSE),
                destination = pick(MoveDestination.entries),
                requirement = pick(MaterialRequirement.entries),
                count = r.nextInt(1, 3),
                countValue = if (chance(0.15)) value(countLike = true) else null,
                positionChoices = some(Position.entries, 3).ifEmpty { listOf(Position.ATTACK) }
            )
            else -> DestroyAction(CardScope(selfOnly = true))
        }
    }

    // ---- conditions --------------------------------------------------------------------------------------------

    fun event(selfOnly: Boolean = chance(0.4)): EventCondition = EventCondition(
        event = pick(GameEventType.entries),
        who = pick(PlayerRef.entries),
        selfOnly = selfOnly,
        filters = if (selfOnly) emptyList() else filters(1),
        cause = if (chance(0.25)) pick(CauseFilter.entries) else CauseFilter.ANY,
        window = EventWindow.IMMEDIATE,
        sourceFilters = if (chance(0.1)) filters(1) else emptyList()
    )

    fun condition(depth: Int = 0, allowImmediate: Boolean = true): Condition = when (r.nextInt(if (depth > 0) 7 else 8)) {
        0 -> CardExistsCondition(scope(allowSelf = false, depth = 1), atLeast = r.nextInt(1, 3), negate = chance(0.3))
        1 -> LifeCondition(pick(PlayerRef.entries), pick(Cmp.entries), r.nextInt(1, 9) * 1000)
        2 -> if (allowImmediate) event() else event().copy(window = EventWindow.THIS_TURN)
        3 -> SelfZoneCondition(some(ZoneType.entries, 2).ifEmpty { listOf(ZoneType.MONSTER_ZONE) })
        4 -> CounterCondition(scope(selfBias = 0.6, depth = 1), counterId(), pick(Cmp.entries), r.nextInt(0, 4))
        5 -> PhaseCondition(some(Phase.entries, 2).ifEmpty { listOf(pick(Phase.entries)) }, if (chance(0.3)) null else pick(PlayerRef.entries))
        6 -> ZoneCountCondition(pick(PlayerRef.entries), pick(ZoneType.entries), pick(Cmp.entries), r.nextInt(0, 6))
        else -> AnyOfCondition(List(r.nextInt(1, 3)) { condition(depth + 1, allowImmediate) })
    }

    // ---- costs -------------------------------------------------------------------------------------------------

    fun cost(): Cost = when (r.nextInt(9)) {
        0 -> PayLifeCost(r.nextInt(1, 11) * 100, amountValue = if (chance(0.2)) value(scale = 100) else null)
        1 -> DiscardCost(r.nextInt(1, 3), filters(1))
        2 -> TributeCost(r.nextInt(1, 3), filters(1), countValue = if (chance(0.1)) value(countLike = true) else null)
        3 -> BanishFromGraveCost(r.nextInt(1, 3), filters(1))
        4 -> MillCost(r.nextInt(1, 4))
        5 -> MoveCost(scope(selfBias = 0.3, who = if (chance(0.85)) PlayerRef.SELF else null), pick(MoveDestination.entries))
        6 -> DiscardSelfCost(r.nextBoolean())
        7 -> CounterCost(scope(selfBias = 0.6), counterId(), r.nextInt(1, 3), amountValue = if (chance(0.15)) value(countLike = true) else null)
        else -> RevealCost(scope(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE), selfBias = 0.4, who = PlayerRef.SELF), pick(RevealDuration.entries))
    }

    // ---- limits / locks ----------------------------------------------------------------------------------------

    fun limit(clauseCount: Int, cardWide: Boolean): UsageLimit {
        val scope = pick(LimitScope.entries)
        return UsageLimit(
            scope = scope,
            times = r.nextInt(1, 3),
            categoryId = if (scope == LimitScope.CATEGORY && chance(0.6)) pick(master.categories).id else null,
            clauseIndices = if (cardWide && clauseCount > 1 && chance(0.4)) (0 until clauseCount).filter { r.nextBoolean() } else emptyList(),
            applies = pick(LimitApplies.entries)
        )
    }

    fun playLock(): PlayLock = PlayLock(pick(PlayerRef.entries), pick(RestrictionKind.entries), filters(1), r.nextBoolean())

    // ---- clauses -----------------------------------------------------------------------------------------------

    private fun steps(n: Int): Pair<List<Int>, List<Int>> {
        val optional = (0 until n).filter { chance(0.2) }
        val linked = (1 until n).filter { chance(0.25) }
        return optional to linked
    }

    fun grantedClause(): EffectClause {
        val mode = pick(listOf(ActivationMode.OPTIONAL, ActivationMode.MANDATORY, ActivationMode.CONTINUOUS))
        val continuous = mode == ActivationMode.CONTINUOUS
        val acts = List(r.nextInt(1, 3)) { action(continuous, granted = true) }
        return EffectClause(
            mode = mode,
            conditions = if (!continuous && chance(0.5)) listOf(event()) else emptyList(),
            costs = if (!continuous && chance(0.3)) listOf(cost()) else emptyList(),
            actions = acts,
            quick = !continuous && chance(0.3),
            limits = if (!continuous && chance(0.3)) listOf(limit(1, false)) else emptyList()
        )
    }

    fun clause(kind: CardKind, clauseCount: Int): EffectClause {
        val modes = buildList {
            repeat(7) { add(ActivationMode.OPTIONAL) }
            repeat(4) { add(ActivationMode.MANDATORY) }
            repeat(5) { add(ActivationMode.CONTINUOUS) }
            if (kind != CardKind.MONSTER) repeat(4) { add(ActivationMode.ON_ACTIVATION) }
        }
        val mode = pick(modes)
        val continuous = mode == ActivationMode.CONTINUOUS
        val standalone = mode.isStandalone
        val conditions = buildList {
            if (standalone && chance(0.55)) add(event())
            if (chance(0.35)) add(condition(allowImmediate = standalone))
        }
        val n = r.nextInt(1, 4)
        val acts = List(n) { action(continuous, kind = kind) }
        val (optional, linked) = steps(n)
        val branches = if (!continuous && chance(0.15)) List(r.nextInt(1, 3)) {
            val bn = r.nextInt(1, 3)
            val (bo, bl) = steps(bn)
            EffectBranch(
                conditions = if (chance(0.7)) listOf(condition(allowImmediate = false)) else emptyList(),
                actions = List(bn) { action(kind = kind) },
                optionalSteps = bo, linkedSteps = bl
            )
        } else emptyList()
        return EffectClause(
            mode = mode,
            locations = if (chance(0.3)) some(ActivationLocation.entries, 2) else emptyList(),
            conditions = conditions,
            costs = if (!continuous && chance(0.4)) List(r.nextInt(1, 3)) { cost() } else emptyList(),
            actions = acts,
            branches = branches,
            branchMode = pick(BranchMode.entries),
            limits = if (!continuous && chance(0.3)) listOf(limit(clauseCount, false)) else emptyList(),
            afterActivation = if (!continuous && chance(0.12)) pick(AfterActivation.entries) else null,
            quick = standalone && chance(0.25),
            optionalSteps = if (continuous) emptyList() else optional,
            linkedSteps = linked,
            playLocks = if (!continuous && chance(0.08)) listOf(playLock()) else emptyList(),
            noResponseFrom = if (!continuous && chance(0.08)) pick(PlayerRef.entries) else null,
            // legacy fields the engine still reads
            timing = if (chance(0.04)) pick(EffectTiming.entries) else EffectTiming.ON_ACTIVATE,
            oncePerTurn = chance(0.04)
        )
    }

    fun effect(kind: CardKind): EffectText {
        val count = r.nextInt(1, 4)
        val clauses = List(count) { clause(kind, count) }
        return EffectText(
            locations = if (chance(0.15)) some(ActivationLocation.entries, 2) else emptyList(),
            conditions = if (chance(0.08)) listOf(condition(allowImmediate = false)) else emptyList(),
            costs = if (chance(0.15)) listOf(cost()) else emptyList(),
            limits = if (chance(0.2)) listOf(limit(count, true)) else emptyList(),
            playLocks = if (chance(0.05)) listOf(playLock()) else emptyList(),
            noResponseFrom = if (chance(0.05)) pick(PlayerRef.entries) else null,
            afterActivation = if (chance(0.25)) pick(AfterActivation.entries) else null,
            clauses = clauses
        )
    }

    // ---- cards -------------------------------------------------------------------------------------------------

    fun rawCard(): CardDef {
        val id = "rg-${serial++}"
        val kind = pick(listOf(CardKind.MONSTER, CardKind.MONSTER, CardKind.MONSTER, CardKind.SPELL, CardKind.SPELL, CardKind.TRAP, CardKind.TRAP))
        val monster = kind == CardKind.MONSTER
        val legacy = if (monster && chance(0.04)) List(r.nextInt(1, 3)) {
            when (r.nextInt(3)) {
                0 -> StatBuffEffect(if (chance(0.5)) null else scope(listOf(ZoneType.MONSTER_ZONE)), pick(StatKind.entries), 300)
                1 -> ProtectionEffect(if (chance(0.5)) null else scope(listOf(ZoneType.MONSTER_ZONE)), pick(ProtectionKind.entries))
                else -> CannotAttackEffect(if (chance(0.5)) null else scope(listOf(ZoneType.MONSTER_ZONE)))
            }
        } else emptyList()
        return CardDef(
            id = id,
            name = "RG$serial",
            kind = kind,
            categoryIds = some(master.categories.map { it.id }, 1),
            level = if (monster) r.nextInt(1, 9) else 4,
            attributeId = if (monster) pick(master.attributes).id else null,
            raceId = if (monster) pick(master.races).id else null,
            atk = if (monster) r.nextInt(0, 31) * 100 else 0,
            def = if (monster) r.nextInt(0, 31) * 100 else 0,
            cannotNormalSummon = monster && chance(0.05),
            cannotSpecialSummon = monster && chance(0.05),
            uniqueOnField = if (chance(0.05)) pick(UniqueScope.entries) else null,
            specialSummonOnlyBy = if (monster && chance(0.04)) listOf(filter()) else emptyList(),
            selfRestrictions = if (monster && chance(0.08)) some(RestrictionKind.entries, 2) else emptyList(),
            selfPermissions = if (monster && chance(0.05)) some(PermissionKind.entries, 1) else emptyList(),
            effect = if (!monster || chance(0.9)) effect(kind) else null,
            continuous = legacy
        )
    }

    /** A card the editor would let the player save (no blocking issue), after the load-time migration. */
    fun card(library: Library): CardDef {
        repeat(200) {
            val raw = LegacyMigration.migrate(rawCard())
            val blocking = validateCard(raw, master, library).firstOrNull { it.blocksSaving }
            if (blocking == null) return raw
            rejected += raw to blocking.text
        }
        error("validator blocked 200 cards in a row")
    }

    companion object {
        /** Base library: the starter cards plus tokens (one vanilla, one with an effect). Master data gets counters. */
        fun base(): Library {
            val seed = DefaultData.seed()
            val master = seed.master.copy(
                counters = seed.master.counters.ifEmpty { listOf(NamedEntry("ctr-a", "魔力カウンター"), NamedEntry("ctr-b", "楔カウンター")) }
            )
            val tokens = listOf(
                CardDef(id = "tok-plain", name = "RGトークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true),
                CardDef(
                    id = "tok-fx", name = "RG効果トークン", kind = CardKind.MONSTER, level = 2, atk = 500, def = 500, isToken = true,
                    effect = EffectText(clauses = listOf(
                        EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.LEFT_FIELD, selfOnly = true)),
                            actions = listOf(DamageAction(PlayerRef.SELF, 300))),
                        EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 100)))
                    ))
                )
            )
            return seed.copy(master = master, cards = seed.cards + tokens)
        }
    }
}

/** Which types / enum values a set of cards contains. */
internal object RgCoverage {
    private val json = Json { encodeDefaults = true }

    /** Enum-valued keys worth reporting (key -> enum values). */
    val enumKeys: Map<String, List<String>> = mapOf(
        "event" to GameEventType.entries.map { it.name },
        "mode" to ActivationMode.entries.map { it.name },
        "afterActivation" to AfterActivation.entries.map { it.name },
        "applies" to LimitApplies.entries.map { it.name },
        "triggerCard" to TriggerCardRef.entries.map { it.name },
        "destination" to MoveDestination.entries.map { it.name },
        "to" to MoveDestination.entries.map { it.name },
        "requirement" to MaterialRequirement.entries.map { it.name },
        "cause" to CauseFilter.entries.map { it.name },
        "window" to EventWindow.entries.map { it.name },
        "branchMode" to BranchMode.entries.map { it.name },
        "selection" to SelectionMode.entries.map { it.name },
        "uniqueOnField" to UniqueScope.entries.map { it.name },
        "noResponseFrom" to PlayerRef.entries.map { it.name }
    )

    fun typesIn(card: CardDef, out: MutableSet<String> = HashSet()): Set<String> {
        walk(json.encodeToJsonElement(CardDef.serializer(), card), null, out)
        if (card.effect?.clauses?.any { it.quick } == true) out += "flag:quick"
        if (card.uniqueOnField != null) out += "flag:unique"
        if (card.cannotNormalSummon) out += "flag:cannotNormalSummon"
        if (card.cannotSpecialSummon) out += "flag:cannotSpecialSummon"
        if (card.specialSummonOnlyBy.isNotEmpty()) out += "flag:specialSummonOnlyBy"
        card.selfRestrictions.forEach { out += "selfRestriction:$it" }
        card.selfPermissions.forEach { out += "selfPermission:$it" }
        return out
    }

    private val clauseCache = java.util.IdentityHashMap<Any, Set<String>>()

    fun typesIn(clause: EffectClause, out: MutableSet<String>) {
        out += synchronized(clauseCache) { clauseCache.getOrPut(clause) { HashSet<String>().also { walk(json.encodeToJsonElement(EffectClause.serializer(), clause), null, it) } } }
    }

    fun typesIn(cost: Cost, out: MutableSet<String>) {
        out += synchronized(clauseCache) { clauseCache.getOrPut(cost) { HashSet<String>().also { walk(json.encodeToJsonElement(Cost.serializer(), cost), null, it) } } }
    }

    private fun walk(e: JsonElement, key: String?, out: MutableSet<String>) {
        when (e) {
            is JsonObject -> {
                (e["type"] as? JsonPrimitive)?.let { out += "type:" + it.content }
                e.forEach { (k, v) -> walk(v, k, out) }
            }
            is JsonArray -> e.forEach { walk(it, key, out) }
            is JsonPrimitive -> if (key != null && e.isString && enumKeys[key]?.contains(e.content) == true) out += "$key:${e.content}"
        }
        // kinds of restriction / permission / protection / phase advance / reveal / level source appear under "kind"/"source"/"duration"
        if (e is JsonPrimitive && e.isString && key in setOf("kind", "source", "duration", "scope", "position", "stat", "who", "zone")) {
            out += "$key:${e.content}"
        }
    }

    /** Every type the model has (sealed subclasses), as "type:<serialName>". */
    fun universe(): Set<String> {
        fun subs(d: kotlinx.serialization.descriptors.SerialDescriptor): List<String> {
            val sub = d.getElementDescriptor(1)
            return (0 until sub.elementsCount).map { sub.getElementDescriptor(it).serialName }
        }
        return listOf(Action.serializer(), Condition.serializer(), Cost.serializer(), ValueSpec.serializer(), CardFilter.serializer(), ContinuousEffect.serializer())
            .flatMap { subs(it.descriptor) }.map { "type:$it" }.toSet() +
            enumKeys.flatMap { (k, v) -> v.map { "$k:$it" } }.toSet() +
            GameEventType.entries.map { "event:${it.name}" } +
            PhaseAdvance.entries.map { "kind:${it.name}" } +
            RestrictionKind.entries.map { "kind:${it.name}" } +
            PermissionKind.entries.map { "kind:${it.name}" } +
            ProtectionKind.entries.map { "kind:${it.name}" } +
            LevelSource.entries.map { "source:${it.name}" } +
            RevealDuration.entries.map { "duration:${it.name}" } +
            RestrictionDuration.entries.map { "duration:${it.name}" } +
            LimitScope.entries.map { "scope:${it.name}" }
    }
}
