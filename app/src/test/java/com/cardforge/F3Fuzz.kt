package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.IdentityHashMap
import java.util.PriorityQueue
import java.util.Random

/**
 * 生成したカードの自己対戦、3回目（レビュー b4、r-engine-fuzz-3 の道具を、そのまま入れたもの）。
 *
 * [rg2Play] の確かめに加えて：
 *  - 隠れた情報を、ログのカード（refs）と画面の合図（BoardSignal の card・target・cards・by）の両方で、その1歩の終わり
 *    （次の問い合わせ・お知らせ・休み）で判定する（動いて公開になる直前に書いた名前は漏れではない）。休みのときに
 *    log と logEntries が合っているか。
 *  - 決着のあとの問い合わせ・お知らせ。
 *  - エンジンの呼び出しと読むだけの問い合わせの時間（遅いものを、ラベル・場所・盤面と一緒に残す）。
 *  - 誘発の嵐：1手ごとの発動の数・ログの行数・誘発の深さ。
 *  - 効果で表側で置かれたカードが、どれだけ場に残り、発動できるようになったか。
 *  - 広げたカード（[F3Kit]）：墓地・除外・場を離れた・発動の出来事に答える嵐の誘発、コストの重い誘発即時、与えられた効果、
 *    差し替え、効果を持つトークン、±1,000,000 の値、「カードを発動する」「表側で置く」。60枚と20枚のデッキ。
 *
 * いつも回るのは [GeneratedCardFuzzTest] の決まった種だけ。長く回すときは F3_KIND=regular|wider F3_FIRST=… F3_SETS=…
 * F3_GAMES=…（[F3FuzzRun.run]、報告は RG_OUT）、1戦を手順つきで再現するときは F3_KIND=… F3_SEED=…（[F3FuzzRun.replay]）。
 */
class F3FuzzRun {
    private fun env(name: String) = System.getenv(name)

    @Test
    fun run() {
        assumeTrue("set F3_SETS", env("F3_SETS") != null)
        val out = File(env("RG_OUT") ?: "build/f3-report.txt")
        runF3(
            kind = env("F3_KIND") ?: "regular",
            firstSet = (env("F3_FIRST") ?: "20001").toLong(),
            sets = env("F3_SETS")!!.toInt(),
            games = (env("F3_GAMES") ?: "5").toInt(),
            out = out
        )
    }

    @Test
    fun replay() {
        assumeTrue("set F3_SEED", env("F3_SEED") != null)
        val seed = env("F3_SEED")!!.toLong()
        val kind = env("F3_KIND") ?: "regular"
        val out = File(env("RG_OUT") ?: "build/f3-replay.txt")
        val base = F3Kit.base()
        val set = seed / 1000
        val pool = f3Pool(kind, set, base)
        val (label, r) = f3Game(kind, set, (seed % 1000).toInt(), pool, traceLog = true)
        out.printWriter().use { w ->
            w.println("$label seed=${r.res.seed} turns=${r.res.turns} finished=${r.res.finished}")
            r.res.violations.forEach { w.println("V ${it.kind}: ${it.detail}") }
            r.res.trace.forEach { w.println(it) }
            w.println("== cards")
            pool.second.forEach { c -> w.println("${c.name} ${c.kind} " + kotlinx.serialization.json.Json.encodeToString(CardDef.serializer(), c)) }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// widened card mix
// ---------------------------------------------------------------------------------------------------------------------

internal object F3Kit {
    private val bothGrave = CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL)

    /** Base library plus tokens with effects. */
    fun base(): Library {
        val b = RgCardGen.base()
        fun tok(id: String, name: String, vararg clauses: EffectClause) =
            CardDef(id = id, name = name, kind = CardKind.MONSTER, level = 1, atk = 300, def = 300, isToken = true,
                effect = EffectText(clauses = clauses.toList()))
        val tokens = listOf(
            // every card that is sent to a graveyard makes its controller mill 1 (a storm)
            tok("tok-storm", "RG嵐トークン", EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.BOTH)),
                actions = listOf(MillAction(PlayerRef.SELF, 1)))),
            // quick: send itself to the graveyard as a cost (removed), destroy one card on the field
            tok("tok-quick", "RG速攻トークン", EffectClause(mode = ActivationMode.OPTIONAL, quick = true,
                costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD)),
                actions = listOf(DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, count = 1))))),
            // continuous: cards sent to a graveyard are banished instead
            tok("tok-replace", "RG代替トークン", EffectClause(mode = ActivationMode.CONTINUOUS,
                actions = listOf(ReplaceDestinationAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), MoveDestination.BANISHED)))),
            // when it leaves the field: a huge burn to the opponent
            tok("tok-big", "RG巨額トークン", EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.LEFT_FIELD, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 0, amountValue = FixedValue(1_000_000))))),
        )
        return b.copy(cards = b.cards + tokens)
    }

    val tokenIds = listOf("tok-plain", "tok-fx", "tok-storm", "tok-quick", "tok-replace", "tok-big")

    /** One widened card, built from templates and the generator's own parts; null if the validator blocks it. */
    fun card(gen: RgCardGen, r: kotlin.random.Random, serial: Int, lib: Library): CardDef? {
        fun <T> pick(l: List<T>) = l[r.nextInt(l.size)]
        fun big(sign: Boolean = true) = FixedValue(if (sign && r.nextInt(4) == 0) -1_000_000 else 1_000_000)
        val events = listOf(GameEventType.SENT_TO_GRAVEYARD, GameEventType.BANISHED, GameEventType.LEFT_FIELD, GameEventType.DESTROYED,
            GameEventType.SENT_TO_GRAVEYARD, GameEventType.ACTIVATED, GameEventType.SUMMONED)
        fun stormAction(): Action = when (r.nextInt(12)) {
            0, 1 -> MillAction(pick(PlayerRef.entries), r.nextInt(1, 3))
            2 -> DiscardAction(pick(PlayerRef.entries), random = r.nextBoolean(), count = 1)
            3 -> DrawAction(pick(PlayerRef.entries), 1)
            4 -> ToGraveAction(CardScope(who = pick(PlayerRef.entries), zone = pick(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.FIELD, ZoneType.MONSTER_ZONE)), count = 1, selection = pick(SelectionMode.entries)))
            5 -> BanishAction(CardScope(who = pick(PlayerRef.entries), zone = ZoneType.GRAVEYARD, count = r.nextInt(1, 3), selection = pick(SelectionMode.entries)))
            6 -> SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            7 -> DamageAction(pick(PlayerRef.entries), 0, amountValue = if (r.nextBoolean()) big() else FixedValue(r.nextInt(1, 5) * 100))
            8 -> CreateTokenAction(pick(tokenIds), controller = pick(listOf(PlayerRef.SELF, PlayerRef.OPPONENT)), countValue = if (r.nextInt(6) == 0) big(false) else FixedValue(1))
            9 -> ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD, ZoneType.SPELL_TRAP_ZONE)), count = 1))
            10 -> ModifyStatAction(CardScope(who = pick(PlayerRef.entries), zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), pick(StatKind.entries), deltaValue = big())
            else -> gen.action()
        }
        val kind = pick(listOf(CardKind.MONSTER, CardKind.MONSTER, CardKind.SPELL, CardKind.TRAP))
        val template = r.nextInt(8)
        val clause: EffectClause = when (template) {
            // storm trigger: mandatory, no limit, on any graveyard/banish/leave event
            0, 1 -> EffectClause(mode = if (r.nextInt(3) == 0) ActivationMode.OPTIONAL else ActivationMode.MANDATORY,
                locations = if (r.nextBoolean()) listOf(pick(ActivationLocation.entries)) else emptyList(),
                conditions = listOf(EventCondition(pick(events), who = pick(PlayerRef.entries), selfOnly = r.nextInt(4) == 0)),
                actions = List(r.nextInt(1, 3)) { stormAction() })
            // cost-heavy quick effect (every cost moves a card and sends an event)
            2 -> EffectClause(mode = ActivationMode.OPTIONAL, quick = true,
                costs = List(r.nextInt(1, 3)) {
                    when (r.nextInt(6)) {
                        0 -> MillCost(r.nextInt(1, 4))
                        1 -> DiscardCost(1)
                        2 -> BanishFromGraveCost(1)
                        3 -> TributeCost(1)
                        4 -> MoveCost(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.FIELD, ZoneType.HAND, ZoneType.GRAVEYARD)), count = 1), pick(MoveDestination.entries))
                        else -> gen.cost()
                    }
                },
                actions = List(r.nextInt(1, 3)) { stormAction() })
            // continuous grant: own monsters / graveyard get a (often triggered) clause
            3 -> EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(GrantEffectAction(
                CardScope(who = pick(listOf(PlayerRef.SELF, PlayerRef.BOTH, PlayerRef.OPPONENT)), zone = pick(listOf(ZoneType.MONSTER_ZONE, ZoneType.GRAVEYARD, ZoneType.FIELD, ZoneType.HAND)), selection = SelectionMode.ALL),
                if (r.nextBoolean()) EffectClause(mode = ActivationMode.MANDATORY,
                    conditions = listOf(EventCondition(pick(events), who = pick(PlayerRef.entries), selfOnly = r.nextBoolean())),
                    actions = listOf(stormAction()))
                else gen.grantedClause())))
            // continuous replacement on generated cards
            4 -> EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ReplaceDestinationAction(
                CardScope(who = pick(PlayerRef.entries), zone = pick(listOf(ZoneType.FIELD, ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.HAND, ZoneType.DECK)), selection = SelectionMode.ALL,
                    filters = if (r.nextBoolean()) listOf(gen.filter()) else emptyList()),
                pick(MoveDestination.entries))))
            // extreme values
            5 -> EffectClause(mode = ActivationMode.OPTIONAL, quick = r.nextBoolean(), actions = listOf(
                when (r.nextInt(6)) {
                    0 -> DamageAction(pick(PlayerRef.entries), 0, amountValue = big())
                    1 -> RecoverAction(pick(PlayerRef.entries), 0, amountValue = big())
                    2 -> AddCounterAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), null, amountValue = big(false))
                    3 -> DrawAction(pick(PlayerRef.entries), 0, countValue = big(false))
                    4 -> MillAction(pick(PlayerRef.entries), 0, countValue = big(false))
                    else -> ModifyStatAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), pick(StatKind.entries),
                        deltaValue = CountValue(CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 1_000_000))
                }))
            // token makers (tokens with effects)
            6 -> EffectClause(mode = ActivationMode.OPTIONAL, actions = listOf(CreateTokenAction(pick(tokenIds),
                controller = pick(listOf(PlayerRef.SELF, PlayerRef.SELF, PlayerRef.OPPONENT)), countValue = FixedValue(r.nextInt(1, 4)),
                positionChoices = listOf(pick(Position.entries)))))
            // activate a card (placed face-up), or place one face-up
            else -> EffectClause(mode = ActivationMode.OPTIONAL, quick = r.nextBoolean(), actions = listOf(
                if (r.nextBoolean()) ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD)), count = 1))
                else PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = pick(listOf(ZoneType.HAND, ZoneType.DECK, ZoneType.GRAVEYARD)), count = 1))))
        }
        val extra = if (r.nextInt(3) == 0) listOf(gen.clause(kind, 2)) else emptyList()
        val fixedClause = if (kind == CardKind.MONSTER && clause.mode == ActivationMode.ON_ACTIVATION) clause.copy(mode = ActivationMode.OPTIONAL) else clause
        val card = CardDef(
            id = "f3-$serial", name = "F3_$serial", kind = kind,
            level = if (kind == CardKind.MONSTER) r.nextInt(1, 9) else 4,
            attributeId = if (kind == CardKind.MONSTER) lib.master.attributes.firstOrNull()?.id else null,
            raceId = if (kind == CardKind.MONSTER) lib.master.races.firstOrNull()?.id else null,
            atk = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            def = if (kind == CardKind.MONSTER) r.nextInt(0, 31) * 100 else 0,
            effect = EffectText(clauses = listOf(fixedClause) + extra,
                afterActivation = if (r.nextInt(5) == 0) pick(AfterActivation.entries) else null)
        )
        val blocking = validateCard(card, lib.master, lib).firstOrNull { it.blocksSaving }
        if (blocking != null) { F3Stats.rejected += blocking.text; return null }
        return card
    }
}

internal object F3Stats { val rejected = java.util.Collections.synchronizedList(ArrayList<String>()) }

/** A pool for one set: regular = RgCardGen only (40); wider = RgCardGen 25 + F3Kit 15. */
internal fun f3Pool(kind: String, set: Long, base: Library): Pair<Library, List<CardDef>> {
    if (kind == "regular") return RgDecks.pool(set, base, 40)
    val (lib0, made0) = RgDecks.pool(set, base, 25)
    val gen = RgCardGen(set * 7 + 3, lib0.master, F3Kit.tokenIds)
    val r = kotlin.random.Random(set * 13 + 5)
    var lib = lib0
    val made = made0.toMutableList()
    var serial = (set * 100).toInt()
    var guard = 0
    while (made.size < 40 && guard++ < 400) {
        val c = F3Kit.card(gen, r, serial++, lib) ?: continue
        made += c
        lib = lib.copy(cards = lib.cards + c)
    }
    return lib to made
}

internal class F3Game(val res: RgResult, val extra: F3Extra)

internal class F3Extra {
    /** (ms, what) of the slowest calls, kept bounded. */
    val slowMoves = ArrayList<Pair<Double, String>>()
    val slowQueries = ArrayList<Pair<Double, String>>()
    var maxActivationsInMove = 0
    var maxActivationsWhere = ""
    var maxLogInMove = 0
    var maxDepth = 0
    var depthCapHits = 0
    val activationsPerMove = ArrayList<Int>()
    /** spent cards: uid -> (first turn seen, last turn seen, ever activatable) */
    val spent = HashMap<String, IntArray>()
    var spentName = HashMap<String, String>()
}

internal fun f3Game(kind: String, set: Long, g: Int, pool: Pair<Library, List<CardDef>>, traceLog: Boolean = false): Pair<String, F3Game> {
    val (lib0, made) = pool
    val seed = set * 1000 + g
    val rng = kotlin.random.Random(seed)
    if (kind == "regular") {
        val deckA = RgDecks.deck(rng, lib0, made, 14, "A$seed")
        val deckB0 = RgDecks.deck(rng, lib0, made, 14, "B$seed")
        val lib1 = lib0.copy(decks = listOf(deckA, deckB0))
        val scan = g % 4 == 0
        val (lib, dA, dB) = if (scan) { val two = twoSided(lib1, deckB0); Triple(two.first, deckA, two.third) } else Triple(lib1, deckA, deckB0)
        val ai = if (g % 5 == 4) setOf(1) else emptySet()
        val r = f3Play(seed, lib, dA, dB, Rg2Config(maxTurns = 30, hiddenScan = scan, aiIndices = ai), traceLog)
        return "set=$set game=$g kind=regular scan=$scan ai=$ai" to r
    }
    // wider: modes 0..6
    val mode = g % 7
    fun deck(name: String): Deck = when (mode) {
        1, 2, 4 -> Rg2Decks.focused(rng, lib0, made, rng.nextInt(3, 7), name)
        5 -> sized(rng, lib0, made, 60, name)
        6 -> sized(rng, lib0, made, 20, name)
        else -> RgDecks.deck(rng, lib0, made, 14, name)
    }
    val deckA = deck("A$seed")
    val deckB0 = deck("B$seed")
    val lib1 = lib0.copy(decks = listOf(deckA, deckB0))
    val scan = g % 3 == 0
    val (lib, dA, dB) = if (scan) { val two = twoSided(lib1, deckB0); Triple(two.first, deckA, two.third) } else Triple(lib1, deckA, deckB0)
    val ais = when (mode) { 1 -> setOf(1); 2, 5 -> setOf(0, 1); 3 -> setOf(0); else -> emptySet() }
    val turns = when (mode) { 4 -> 150; 5 -> 120; else -> 40 }
    val r = f3Play(seed, lib, dA, dB, Rg2Config(maxTurns = turns, hiddenScan = scan, aiIndices = ais), traceLog)
    return "set=$set game=$g kind=wider mode=$mode scan=$scan ai=$ais" to r
}

/** A deck of exactly [size] cards: generated cards up to 3 copies each, the rest starters. */
internal fun sized(rng: kotlin.random.Random, lib: Library, generated: List<CardDef>, size: Int, name: String): Deck {
    val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") && !it.id.startsWith("f3-") }
    val ids = ArrayList<String>()
    generated.shuffled(rng).forEach { c -> if (ids.size < size * 2 / 3) repeat(rng.nextInt(1, 4)) { ids += c.id } }
    val capped = ids.groupBy { it }.flatMap { (_, v) -> v.take(3) }.take(size).toMutableList()
    var guard = 0
    while (capped.size < size && guard++ < 1000) {
        val id = starters[rng.nextInt(starters.size)].id
        if (capped.count { it == id } < 3) capped += id
    }
    return Deck(id = "deck-$name", name = name, cardIds = capped.shuffled(rng))
}

internal fun runF3(kind: String, firstSet: Long, sets: Int, games: Int, out: File) {
    val base = F3Kit.base()
    val results = ArrayList<Pair<String, F3Game>>()
    val start = System.currentTimeMillis()
    for (set in firstSet until firstSet + sets) {
        val pool = f3Pool(kind, set, base)
        for (g in 0 until games) results += f3Game(kind, set, g, pool)
    }
    f3Report(kind, firstSet, sets, results, start, out)
}

/** review b5 r-engine-fuzz-5: an extra check on option prompts (F5Fuzz.kt). */
internal object F3Hook {
    var option: ((GameEngine?, FuzzInteraction, Int, List<String>, PromptInfo) -> Unit)? = null

    /**
     * Extra check at rest (batch 6: the blind-card swap probe, [BlindSwapProbe]): (engine, state, rest number, where, violate).
     * Runs after the rest's own checks; must leave the game as it was.
     */
    var atRest: ((GameEngine, GameState, Int, String, (String, String) -> Unit) -> Unit)? = null
}

internal fun f3Report(kind: String, firstSet: Long, sets: Int, results: List<Pair<String, F3Game>>, start: Long, out: File) {
    val elapsed = (System.currentTimeMillis() - start) / 1000
    out.parentFile?.mkdirs()
    out.printWriter().use { w ->
        val rs = results.map { it.second.res }
        w.println("kind=$kind first=$firstSet sets=$sets games=${results.size} elapsed=${elapsed}s")
        w.println("finished=${rs.count { it.finished }} reasons=" + rs.groupingBy { it.reason?.name ?: "none" }.eachCount())
        w.println("turns: max=${rs.maxOf { it.turns }} mean=${"%.1f".format(rs.map { it.turns }.average())} actions=${rs.sumOf { it.actions }}")
        w.println("== violations by kind")
        results.flatMap { (k, r) -> r.res.violations.map { it.kind to (k + " seed=" + r.res.seed) } }
            .groupBy { it.first }.forEach { (kind2, list) -> w.println("$kind2: ${list.size} in ${list.map { it.second }.distinct().size} games, e.g. ${list.map { it.second }.distinct().take(8)}") }
        val moves = rs.flatMap { it.moveTimes }.sorted()
        val queries = rs.flatMap { it.queryTimes }.sorted()
        fun p(list: List<Double>, q: Double) = if (list.isEmpty()) 0.0 else list[((list.size - 1) * q).toInt()]
        w.println("== time")
        w.println(F3Copies.text())
        w.println("moves n=${moves.size} p50=%.2f p99=%.2f p999=%.2f max=%.2f over50=${moves.count { it > 50 }}".format(p(moves, .5), p(moves, .99), p(moves, .999), moves.lastOrNull() ?: 0.0))
        w.println("queries n=${queries.size} p50=%.3f p99=%.2f p999=%.2f max=%.2f over50=${queries.count { it > 50 }}".format(p(queries, .5), p(queries, .99), p(queries, .999), queries.lastOrNull() ?: 0.0))
        val mThr = p(moves, .999)
        val qThr = p(queries, .999)
        w.println("-- slowest 0.1%% moves (>= %.2f ms), up to 40:".format(mThr))
        results.flatMap { (_, r) -> r.extra.slowMoves }.filter { it.first >= mThr }.sortedByDescending { it.first }.take(40).forEach { w.println("  %.1f ms  ${it.second}".format(it.first)) }
        w.println("-- slowest 0.1%% queries (>= %.2f ms), up to 40:".format(qThr))
        results.flatMap { (_, r) -> r.extra.slowQueries }.filter { it.first >= qThr }.sortedByDescending { it.first }.take(40).forEach { w.println("  %.1f ms  ${it.second}".format(it.first)) }
        w.println("== slowest by call")
        val slow = HashMap<String, Pair<Double, String>>()
        rs.forEach { r -> r.slowest.forEach { (k, v) -> if (v.first > (slow[k]?.first ?: -1.0)) slow[k] = v } }
        slow.entries.sortedByDescending { it.value.first }.forEach { w.println("${it.key}: %.1f at ${it.value.second}".format(it.value.first)) }
        w.println("== trigger storms")
        val apm = results.flatMap { it.second.extra.activationsPerMove }.sorted()
        w.println("activations per move: p50=${p(apm.map { it.toDouble() }, .5)} p99=${p(apm.map { it.toDouble() }, .99)} p999=${p(apm.map { it.toDouble() }, .999)} max=${apm.lastOrNull()}")
        results.sortedByDescending { it.second.extra.maxActivationsInMove }.take(8).forEach { (k, r) -> w.println("  ${r.extra.maxActivationsInMove} activations, log ${r.extra.maxLogInMove}: $k seed=${r.res.seed} ${r.extra.maxActivationsWhere}") }
        w.println("max trigger depth seen=${results.maxOf { it.second.extra.maxDepth }}; depth-cap lines in ${results.count { it.second.extra.depthCapHits > 0 }} games (${results.sumOf { it.second.extra.depthCapHits }} lines)")
        w.println("max log lines in one move=${results.maxOf { it.second.extra.maxLogInMove }}")
        w.println("== spent cards on the field (face-up, no continuous/STAY)")
        val spent = results.flatMap { (k, r) -> r.extra.spent.map { (uid, v) -> Triple(k + " seed=" + r.res.seed, r.extra.spentName[uid] ?: uid, v) } }
        w.println("spent cards: ${spent.size} in ${spent.map { it.first }.distinct().size} games; never activatable while there: ${spent.count { it.third[2] == 0 }}; stayed >= 10 turns: ${spent.count { it.third[1] - it.third[0] >= 10 }}; never activatable and >= 10 turns: ${spent.count { it.third[2] == 0 && it.third[1] - it.third[0] >= 10 }}")
        spent.filter { it.third[2] == 0 }.sortedByDescending { it.third[1] - it.third[0] }.take(10).forEach { w.println("  ${it.second} turns ${it.third[0]}..${it.third[1]} at ${it.first}") }
        w.println("== growth (max over games)")
        val growth = HashMap<String, Int>()
        rs.forEach { r -> r.growth.forEach { (k, v) -> if (v > (growth[k] ?: Int.MIN_VALUE)) growth[k] = v } }
        growth.toSortedMap().forEach { (k, v) -> w.println("$k: $v") }
        val usedAll = rs.flatMap { it.usedTypes }.toSet()
        w.println("events fired: ${usedAll.filter { it.startsWith("fired:") }.sorted()}")
        w.println("validator rejections (kit): ${F3Stats.rejected.size}")
        w.println("== failures")
        for ((k, g) in results.filter { it.second.res.violations.isNotEmpty() }) {
            val r = g.res
            w.println("-- $k seed=${r.seed} turns=${r.turns} actions=${r.actions} finished=${r.finished}")
            r.violations.distinctBy { it.kind }.forEach { w.println("   ${it.kind}: ${it.detail.take(700)}") }
            val first = r.violations.first().kind
            val at = r.trace.indexOfFirst { it.startsWith("!! VIOLATION $first") }.coerceAtLeast(0)
            r.trace.subList(maxOf(0, at - 30), minOf(r.trace.size, at + 1)).forEach { w.println("   | $it") }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// the play loop (rg2Play + the checks above)
// ---------------------------------------------------------------------------------------------------------------------

private class F3Move(val label: String, val weight: Int, val listed: Boolean, val run: suspend (GameEngine) -> Any?)

private object F3Probe {
    private val cls = GameEngine::class.java
    private fun field(name: String) = runCatching { cls.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()
    private val fields = listOf(
        "resolvingCards", "activationDepth", "triggerDepth", "responseDepth", "pendingAdvance", "summonReserve",
        "levelContext", "respondingWith", "noResponseFrom", "turnStartDepth", "currentTrigger", "causeKind",
        "negationRequested", "resolvingContinuous", "queryDepth", "locateMemo", "memoOwnContinuous", "memoActiveContinuous",
        "heldCostEvents", "heldCostSignals", "placedToActivate"
    ).associateWith { field(it) }
    val triggerDepth = field("triggerDepth")

    fun leftovers(engine: GameEngine): List<String> = fields.mapNotNull { (name, f) ->
        if (f == null) return@mapNotNull null
        val v = f.get(engine)
        val bad = when (name) {
            "resolvingCards", "placedToActivate" -> (v as Collection<*>).isNotEmpty()
            "activationDepth", "triggerDepth", "responseDepth", "turnStartDepth", "queryDepth" -> v != 0
            "pendingAdvance", "summonReserve", "levelContext", "respondingWith", "noResponseFrom", "currentTrigger",
            "locateMemo", "memoOwnContinuous", "memoActiveContinuous", "heldCostEvents", "heldCostSignals" -> v != null
            "causeKind" -> v != EventCause.UNKNOWN
            "negationRequested", "resolvingContinuous" -> v == true
            else -> false
        }
        if (bad) "$name=$v" else null
    }
}

/** RgHiddenWatch, plus signal flags, with shown-card checks done at the end of the step. */
internal class F3HiddenWatch(val state: GameState, private val report: (String) -> Unit) {
    lateinit var engine: GameEngine
    var where = ""
    private class Seat(val card: CardInstance, val owner: Int, val zone: ZoneType)

    private fun seats(): List<Seat> = state.players.flatMap { p ->
        p.hand.map { Seat(it, p.index, ZoneType.HAND) } + p.deck.map { Seat(it, p.index, ZoneType.DECK) } +
            p.monsterZones.filterNotNull().map { Seat(it, p.index, ZoneType.MONSTER_ZONE) } +
            p.spellTrapZones.filterNotNull().map { Seat(it, p.index, ZoneType.SPELL_TRAP_ZONE) } +
            p.graveyard.map { Seat(it, p.index, ZoneType.GRAVEYARD) } + p.banished.map { Seat(it, p.index, ZoneType.BANISHED) }
    }

    private fun knows(seat: Seat, viewer: Int): Boolean {
        val c = seat.card
        if (c.card.isToken || seat.owner == viewer) return true
        if (state.activating.any { it === c } || state.revealing.any { it === c }) return true
        return when (seat.zone) {
            ZoneType.HAND, ZoneType.DECK -> c.isRevealed(state.turn)
            ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> !c.faceDown || c.isRevealed(state.turn)
            else -> true
        }
    }

    private fun knownPairs(): Set<Pair<Int, Int>> =
        seats().flatMap { s -> (0..1).filter { knows(s, it) }.map { System.identityHashCode(s.card) to it } }.toSet()

    /** (card, viewer) pairs that were known at any check point of this move. */
    private val knownThisMove = HashSet<Pair<Int, Int>>()
    private val pending = ArrayList<Triple<String, CardInstance, Int>>()
    private val pendingNames = ArrayList<Pair<String, List<String>>>()
    private var publicThisMove = HashSet<String>()

    private fun nowhere(c: CardInstance) = state.locationOf(c) == null

    private fun point() { knownThisMove += knownPairs() }

    private fun forbiddenNames(viewer: Int?): Set<String> {
        val all = seats()
        val viewers = if (viewer == null) listOf(0, 1) else listOf(viewer)
        val hidden = all.filter { s -> viewers.any { !knows(s, it) } }.map { it.card.card.name }.toSet()
        val known = all.filter { s -> viewers.all { knows(s, it) } }.map { it.card.card.name }.toSet()
        return hidden - known
    }
    private fun leaked(text: String, names: Set<String>): List<String> = names.filter { text.contains("「$it」") }
    private fun publicNames(): Set<String> = seats().filter { s -> knows(s, 0) && knows(s, 1) }.map { it.card.card.name }.toSet()

    /** End of a step: every card shown so far must be known now, or have been known at some point of this move. */
    fun settle() {
        if (pending.isNotEmpty()) {
            val now = knownPairs()
            pending.forEach { (what, card, viewer) ->
                val key = System.identityHashCode(card) to viewer
                if (key !in now && key !in knownThisMove && !nowhere(card)) report("$what: shown to P$viewer but hidden from them before, then and after")
            }
            pending.clear()
        }
        if (pendingNames.isNotEmpty()) {
            val forbidden = forbiddenNames(null)
            pendingNames.forEach { (what, names) ->
                val still = names.filter { it in forbidden && it !in publicThisMove }
                if (still.isNotEmpty()) report("$what $still")
            }
            pendingNames.clear()
        }
        point()
        publicThisMove += publicNames()
    }

    private fun shown(what: String, card: CardInstance?, shownTo: (Int) -> Boolean) {
        if (card == null) return
        for (viewer in 0..1) {
            if (!shownTo(viewer)) continue
            val key = System.identityHashCode(card) to viewer
            if (key in knownThisMove) continue
            val seat = seats().firstOrNull { it.card === card }
            if (seat != null && knows(seat, viewer)) continue
            pending += Triple("$where $what (${card.card.name})", card, viewer)
        }
    }

    fun logged(entry: LogEntry) {
        point()
        publicThisMove += publicNames()
        val names = leaked(entry.text, forbiddenNames(null)).filter { it !in publicThisMove }
        if (names.isNotEmpty()) pendingNames += "$where log '${entry.text}'" to names
        entry.cards.forEach { ref -> shown("log ref '${entry.text}'", ref.card) { ref.shownTo(it) } }
    }

    fun signalled(s: BoardSignal) {
        point()
        publicThisMove += publicNames()
        val names = leaked(s.text, forbiddenNames(null)).filter { it !in publicThisMove }
        if (names.isNotEmpty()) pendingNames += "$where signal ${s.kind} '${s.text}'" to names
        shown("signal ${s.kind} card", s.card) { s.cardKnownTo(it) }
        shown("signal ${s.kind} target", s.target) { it !in s.targetHiddenFrom }
        s.cards.forEach { c -> shown("signal ${s.kind} cards", c) { s.cardKnownTo(it) } }
        // `by` has no flag: the screen may draw it for both
        shown("signal ${s.kind} by", s.by) { true }
    }

    fun prompt(kind: String, playerIndex: Int, prompt: String, info: PromptInfo, candidates: List<CardInstance>) {
        settle()
        val names = forbiddenNames(playerIndex)
        leaked(prompt, names).takeIf { it.isNotEmpty() }?.let { report("$where $kind to P$playerIndex: '$prompt' $it") }
        val seatOf = seats().associateBy { System.identityHashCode(it.card) }
        fun knownBy(c: CardInstance) = seatOf[System.identityHashCode(c)]?.let { knows(it, playerIndex) } ?: true
        info.subject?.let { s -> if (!knownBy(s)) report("$where $kind to P$playerIndex: subject ${s.card.name} is hidden ('$prompt')") }
        info.trigger?.let { t -> listOfNotNull(t.card, t.target).forEach { c -> if (!knownBy(c)) report("$where $kind to P$playerIndex: trigger card ${c.card.name} is hidden") } }
        info.optionTexts.forEach { text -> leaked(text, names).takeIf { it.isNotEmpty() }?.let { report("$where $kind option text to P$playerIndex: '$text' $it") } }
        candidates.forEach { c ->
            if (info.hides(c) == knownBy(c)) report("$where $kind to P$playerIndex: candidate ${c.card.name} hidden flag ${info.hides(c)} but the rule says known=${knownBy(c)} ('$prompt')")
        }
    }

    fun notice(playerIndex: Int, message: String) {
        settle()
        leaked(message, forbiddenNames(playerIndex)).takeIf { it.isNotEmpty() }?.let { report("$where notice to P$playerIndex: '$message' $it") }
    }

    private var rests = 0
    fun atRest(at: String) {
        settle()
        knownThisMove.clear(); point()
        publicThisMove = HashSet(publicNames())
        // log and logEntries say the same
        if (state.log.size != state.logEntries.size || state.log.indices.any { state.log[it] != state.logEntries[it].text }) {
            report("$where log and logEntries differ: ${state.log.size} vs ${state.logEntries.size}")
        }
        if (rests++ % 2 == 0) {
            for (viewer in 0..1) {
                val names = forbiddenNames(viewer)
                val me = state.players[viewer]
                for (seat in seats().filter { it.zone != ZoneType.DECK }) {
                    engine.statusOf(seat.card, me).forEach { line ->
                        leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let { report("$where status of ${seat.card.card.name} for P$viewer: ${line.sentence} $it") }
                    }
                }
                state.players.forEach { p -> engine.playerStatus(p, me).forEach { line ->
                    leaked(line.sentence, names).takeIf { it.isNotEmpty() }?.let { report("$where player status of P${p.index} for P$viewer: ${line.sentence} $it") }
                } }
                val own = me.hand + me.monsters + me.spellsAndTraps + me.graveyard + me.banished
                for (c in own) listOfNotNull(engine.activationRefusal(c, me)?.text, engine.whyCannotNormalSummon(c, me)?.text,
                    engine.whyCannotChangePosition(c, me)?.text, engine.whyCannotAttackDirectly(c)?.text).forEach { text ->
                    leaked(text, names).takeIf { it.isNotEmpty() }?.let { report("$where reason for ${c.card.name} to P$viewer: $text $it") }
                }
            }
        }
        where = "after $at"
    }

    fun wrap(inner: Interaction): Interaction = object : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            prompt("cards", playerIndex, prompt, info, candidates); return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            prompt("confirm", playerIndex, prompt, info, emptyList()); return inner.confirm(playerIndex, prompt, info)
        }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            prompt("option", playerIndex, prompt, info, emptyList()); return inner.chooseOption(playerIndex, prompt, options, info)
        }
        override suspend fun notify(playerIndex: Int, message: String) { notice(playerIndex, message); inner.notify(playerIndex, message) }
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }
}

/** Routes prompts of AI-controlled players to their AiInteraction. */
private class F3AiBoth(private val fuzz: FuzzInteraction, private val ais: Map<Int, Interaction>) : Interaction {
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        val ai = ais[playerIndex] ?: return fuzz.chooseCards(playerIndex, prompt, candidates, min, max, info)
        val answer = ai.chooseCards(playerIndex, prompt, candidates, min, max, info)
        fuzz.trace += "    ? AI$playerIndex cards [${info.purpose}] $prompt min=$min max=$max of ${candidates.map { it.card.name }} = ${answer.map { it.card.name }}"
        val distinct = IdentityHashMap<CardInstance, Boolean>().also { m -> answer.forEach { m[it] = true } }.size
        if (answer.size > max || distinct != answer.size || answer.any { a -> candidates.none { it === a } }) fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min max=$max, AI answered ${answer.map { it.card.name }}")
        if (answer.size < min && candidates.size >= min) fuzz.violate("ai-illegal-answer", "'$prompt' (${info.purpose}) min=$min, AI answered only ${answer.size}")
        if (min > candidates.size && !info.cancellable) fuzz.violate("prompt-unsatisfiable", "AI '$prompt' (${info.purpose}) wants min=$min but offers ${candidates.size}")
        return answer
    }
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        val ai = ais[playerIndex] ?: return fuzz.confirm(playerIndex, prompt, info)
        return ai.confirm(playerIndex, prompt, info).also { fuzz.trace += "    ? AI$playerIndex confirm [${info.purpose}] $prompt = $it" }
    }
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        val ai = ais[playerIndex] ?: return fuzz.chooseOption(playerIndex, prompt, options, info)
        val answer = ai.chooseOption(playerIndex, prompt, options, info)
        if (answer !in options.indices) fuzz.violate("ai-illegal-answer", "'$prompt' ${options.size} options, AI answered $answer")
        return answer
    }
    override suspend fun notify(playerIndex: Int, message: String) {
        if (ais.containsKey(playerIndex)) fuzz.trace += "    ! AI$playerIndex $message" else fuzz.notify(playerIndex, message)
    }
    override fun skipsResponses(playerIndex: Int) = !ais.containsKey(playerIndex) && fuzz.skipsResponses(playerIndex)
}

internal fun f3Play(seed: Long, library: Library, deckA: Deck, deckB: Deck, cfg: Rg2Config, traceLog: Boolean = false): F3Game {
    val rng = Random(seed)
    val state = GameSetup.build(library, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
    val fcfg = FuzzConfig(cancelChance = cfg.cancelChance, maxTurns = cfg.maxTurns, maxActionsPerTurn = cfg.maxActionsPerTurn)
    val fuzz = FuzzInteraction(rng, state, fcfg)
    val extra = F3Extra()
    val ais = cfg.aiIndices.associateWith { AiInteraction(state, it) as Interaction }
    val routed = if (ais.isNotEmpty()) F3AiBoth(fuzz, ais) else null
    val leaks = ArrayList<String>()
    val hidden = if (cfg.hiddenScan) F3HiddenWatch(state) { leaks += it } else null
    val watched = WatchedInteraction(
        routed ?: fuzz,
        onPrompt = { p, prompt, info -> if (state.finished) fuzz.violate("prompt-after-finish", "P$p '$prompt' (${info.purpose}) after the duel ended") },
        onNotify = { p, m -> if (state.finished) fuzz.soft("notice-after-finish", m, "P$p '$m' after the duel ended") }
    )
    val inner = hidden?.wrap(watched) ?: watched
    var promptNanos = 0L
    val engineRef = arrayOfNulls<GameEngine>(1)
    val timed = object : Interaction {
        private inline fun <T> t(block: () -> T): T { val s = System.nanoTime(); try { return block() } finally { promptNanos += System.nanoTime() - s } }
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = t { inner.chooseCards(playerIndex, prompt, candidates, min, max, info) }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = inner.chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = t { inner.confirm(playerIndex, prompt, info) }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = t { F3Hook.option?.invoke(engineRef[0], fuzz, playerIndex, options, info); inner.chooseOption(playerIndex, prompt, options, info) }
        override suspend fun notify(playerIndex: Int, message: String) = t { inner.notify(playerIndex, message) }
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
    }

    val revealedAt = IdentityHashMap<CardInstance, Pair<Int, ZoneType>>()
    val revealLoggedThisMove = IdentityHashMap<CardInstance, Boolean>()
    var logLinesThisMove = 0
    var activationsThisMove = 0
    val putBacks = ArrayList<String>()
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) {
            logLinesThisMove++
            if (logLinesThisMove == (System.getenv("F3_RUNAWAY")?.toInt() ?: 5000)) throw IllegalStateException("runaway: 5000 log lines in one move")
            if (entry.kind == LogKind.ACTIVATE) {
                activationsThisMove++
                val d = engineRef[0]?.let { F3Probe.triggerDepth?.get(it) as? Int } ?: 0
                if (d > extra.maxDepth) extra.maxDepth = d
            }
            if (entry.text.contains("効果が続けて起きすぎた")) extra.depthCapHits++
            if (entry.kind == LogKind.REVEAL) entry.cards.forEach { ref ->
                revealLoggedThisMove[ref.card] = true
                state.locationOf(ref.card)?.let { revealedAt[ref.card] = it.player.index to it.zone }
            }
            if (entry.text.contains("元の場所に戻した")) putBacks += entry.text
            if (traceLog) fuzz.trace += "      log[${entry.kind}]: ${entry.text} refs=${entry.cards.map { it.card.card.name + it.hiddenFrom }}"
            val t = System.nanoTime()
            hidden?.logged(entry)
            promptNanos += System.nanoTime() - t
        }
        override fun signalled(signal: BoardSignal) {
            if (traceLog) fuzz.trace += "      sig[${signal.kind}]: ${signal.text} card=${signal.card?.card?.name}${signal.cardHiddenFrom} target=${signal.target?.card?.name}${signal.targetHiddenFrom}"
            val t = System.nanoTime()
            hidden?.signalled(signal)
            promptNanos += System.nanoTime() - t
        }
    }
    val engine = GameEngine(state, timed, kotlin.random.Random(seed * 31 + 7))
    engineRef[0] = engine
    hidden?.engine = engine
    val aiPlayers = cfg.aiIndices.associateWith { AiController(engine, it) }

    val original = IdentityHashMap<CardInstance, Boolean>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { original[it] = true } }
    val ownerOf = IdentityHashMap<CardInstance, Int>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { ownerOf[it] = p.index } }
    val usedTypes = HashSet<String>()
    val revealBefore = IdentityHashMap<CardInstance, Int>()
    fun snapReveals() {
        revealBefore.clear()
        state.players.forEach { p -> (p.deck + p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished).forEach { revealBefore[it] = it.revealedUntilTurn } }
        revealLoggedThisMove.clear()
    }

    fun checkBoard(where: String) {
        val seen = IdentityHashMap<CardInstance, String>()
        fun see(c: CardInstance, place: String) {
            val prev = seen.put(c, place)
            if (prev != null) fuzz.violate("card-in-two-places", "$where: ${c.card.name}#${c.uid.take(4)} in $prev and $place")
            if (!c.card.isToken && !original.containsKey(c)) fuzz.violate("unknown-card", "$where: ${c.card.name} in $place")
        }
        for (p in state.players) {
            if (p.monsterZones.size != DeckRules.ZONE_COUNT || p.spellTrapZones.size != DeckRules.ZONE_COUNT) fuzz.violate("zone-size", "$where: P${p.index}")
            p.monsterZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.mz$i")
                if (c.card.kind != CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: ${c.card.name} in monster zone")
                if (c.faceDown && c.position == Position.ATTACK) fuzz.violate("facedown-attack", "$where: ${c.card.name}")
            }
            p.spellTrapZones.forEachIndexed { i, c ->
                if (c == null) return@forEachIndexed
                see(c, "P${p.index}.st$i")
                if (c.card.kind == CardKind.MONSTER) fuzz.violate("wrong-zone", "$where: monster ${c.card.name} in spell/trap zone")
            }
            listOf("deck" to p.deck, "hand" to p.hand, "grave" to p.graveyard, "banished" to p.banished).forEach { (n, list) ->
                list.forEach { c ->
                    see(c, "P${p.index}.$n")
                    if (ownerOf[c] != null && ownerOf[c] != p.index) fuzz.violate("owner-violated", "$where: P${ownerOf[c]}'s ${c.card.name} is in P${p.index}'s $n")
                    if (c.card.isToken) fuzz.violate("token-off-field", "$where: token ${c.card.name} in $n")
                    if (c.faceDown) fuzz.violate("facedown-off-field", "$where: ${c.card.name} face-down in $n")
                    if (c.counters.isNotEmpty() || c.atkMod != 0 || c.defMod != 0) fuzz.soft("state-off-field", c.uid, "$where: ${c.card.name} in $n keeps counters/mods")
                }
            }
            (p.monsters + p.spellsAndTraps).forEach { c ->
                if (c.counters.values.any { it <= 0 }) fuzz.violate("counter-nonpositive", "$where: ${c.card.name} counters ${c.counters.toMap()}")
                if (c.counters.values.any { it > 1_000_000 }) fuzz.violate("counter-over-cap", "$where: ${c.card.name} counters ${c.counters.toMap()}")
                if (c.atkValue > 2_000_000 || c.defValue > 2_000_000) fuzz.soft("stat-over-cap", c.uid, "$where: ${c.card.name} atk ${c.atkValue} def ${c.defValue}")
            }
            if (p.life < 0) fuzz.violate("life-negative", "$where: P${p.index} life ${p.life}")
            if (p.normalSummonsUsed < 0 || p.normalSummonsUsed > p.normalSummonLimit) fuzz.violate("normal-summon-count", "$where: P${p.index} used ${p.normalSummonsUsed} of ${p.normalSummonLimit}")
        }
        original.keys.forEach { c -> if (!seen.containsKey(c)) fuzz.violate("card-lost", "$where: ${c.card.name}#${c.uid.take(4)} is nowhere") }
        if (state.turn == 1 && state.phase == Phase.BATTLE) fuzz.violate("phase", "$where: battle phase on turn 1")
        for (p in state.players) for (c in p.deck + p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished) {
            if (c.revealedUntilTurn == -1) continue
            val before = revealBefore[c] ?: -1
            if (before == -1 && revealLoggedThisMove[c] != true) fuzz.violate("revealed-without-reveal", "$where: ${c.card.name} became revealed (${c.revealedUntilTurn}) at P${p.index} without a reveal log line")
            val at = revealedAt[c]
            val zone = state.locationOf(c)?.zone
            if (at != null && zone != null && (at.first != p.index || at.second != zone)) fuzz.violate("reveal-carried", "$where: ${c.card.name} revealed at P${at.first}.${at.second} is still revealed (${c.revealedUntilTurn}) in P${p.index}.$zone")
        }
        state.eventsThisTurn.forEach { usedTypes += "fired:${it.type}" }
    }
    fuzz.checkBoard = { checkBoard(it) }

    val slowest = HashMap<String, Pair<Double, String>>()
    val moveTimes = ArrayList<Double>()
    val queryTimes = ArrayList<Double>()
    fun board(): String = state.players.joinToString(" | ") { p -> "P${p.index} f=" + (p.monsters + p.spellsAndTraps).joinToString(",") { it.card.name } + " g=${p.graveyard.size} h=${p.hand.size}" }
    fun keep(list: ArrayList<Pair<Double, String>>, ms: Double, what: () -> String) {
        if (list.size < 30) { list += ms to what(); return }
        val minI = list.indices.minByOrNull { list[it].first }!!
        if (ms > list[minI].first) list[minI] = ms to what()
    }
    fun <T> query(name: String, where: () -> String, block: () -> T): T {
        val t = System.nanoTime()
        val c0 = engine.whatIfCopies
        val r = block()
        val ms = (System.nanoTime() - t) / 1e6
        F3Copies.query(engine.whatIfCopies - c0) { "%.1f ms $name seed=$seed ${where()} board: ${board()}".format(ms) }
        queryTimes += ms
        if (ms > (slowest[name]?.first ?: -1.0)) slowest[name] = ms to where()
        keep(extra.slowQueries, ms) { "$name seed=$seed ${where()} board: ${board()}" }
        return r
    }

    val growth = HashMap<String, Int>()
    fun grow(key: String, v: Int) { if (v > (growth[key] ?: Int.MIN_VALUE)) growth[key] = v }

    var rests = 0
    fun checkAtRest(where: String) {
        checkBoard(where)
        val left = F3Probe.leftovers(engine)
        if (left.isNotEmpty()) fuzz.violate("engine-not-at-rest", "$where: $left")
        if (state.activating.isNotEmpty()) fuzz.violate("still-activating", "$where: ${state.activating}")
        if (state.revealing.isNotEmpty()) fuzz.violate("still-revealing", "$where: ${state.revealing}")
        for (p in state.players) {
            if (p.life <= 0 && !state.finished) fuzz.violate("life-zero-not-finished", "$where: P${p.index} life ${p.life}")
            p.spellsAndTraps.filter { !it.faceDown }.forEach { c ->
                val e = c.card.effect
                val stays = e != null && (e.clauses.any { it.mode.isContinuous } || e.afterActivation == AfterActivation.STAY_ON_FIELD ||
                    e.clauses.any { it.afterActivation == AfterActivation.STAY_ON_FIELD })
                if (!stays) {
                    val rec = extra.spent.getOrPut(c.uid) { intArrayOf(state.turn, state.turn, 0) }
                    extra.spentName[c.uid] = c.card.name
                    rec[1] = state.turn
                    if (!state.finished && engine.isActivatable(c, p)) rec[2] = 1
                }
            }
            grow("restrictions", p.restrictions.size)
            grow("permissions", p.permissions.size)
            grow("activationsThisTurn", p.activationsThisTurn.size)
            grow("extraSummonOrigins", p.extraSummonOrigins.size)
            (p.monsters + p.spellsAndTraps).forEach { grow("statChanges", it.statChanges.size) }
            if (p.restrictions.any { it.untilTurn < state.turn }) fuzz.violate("expired-restriction-kept", "$where: P${p.index} ${p.restrictions}")
        }
        grow("eventsThisTurn", state.eventsThisTurn.size)
        grow("logEntries", state.logEntries.size)
        grow("signals", state.signals.size)
        if (rests++ % 3 == 0 && !state.finished) {
            for (p in state.players) {
                val listed = query("activatableCards(rest)", { where }) { engine.activatableCards(p) }
                val refusals = query("activationRefusals", { where }) { engine.activationRefusals(p) }
                query("actionableCards(rest)", { where }) { engine.actionableCards(p) }
                for (c in p.hand + p.monsters + p.spellsAndTraps + p.graveyard + p.banished) {
                    val inList = listed.any { it === c }
                    if (engine.isActivatable(c, p) != inList || (refusals[c] == null) != inList) fuzz.violate("activatable-mismatch", "$where: P${p.index} ${c.card.name} listed=$inList single=${engine.isActivatable(c, p)} refusal=${refusals[c]?.text}")
                }
                for (c in p.monsters + p.spellsAndTraps + p.graveyard) {
                    query("statusOf", { where }) { engine.statusOf(c, p) }
                    query("clauseTexts", { where }) { engine.clauseTexts(c) }
                }
                query("playerStatus", { where }) { engine.playerStatus(p, p) }
            }
        }
        F3Hook.atRest?.let { check -> if (!state.finished) check(engine, state, rests, where) { k, d -> fuzz.violate(k, d) } }
        hidden?.atRest(where)
    }

    var actions = 0
    var actionsThisTurn = 0
    var lastTurn = state.turn
    var stagnant = 0
    var lastProgress = Triple(state.players.sumOf { it.life }, state.players.sumOf { it.deck.size }, state.turn)
    // デッキ切れの負けが、負けた人自身のドローフェイズ以外で起きた（レビュー b4 第4回の確かめ）。効果のドローで負けたなら、
    // 「最後まで処理できるか」（R3-1）が、その発動を出さないはずだったもの。相手の応答が間にデッキを減らした、任意の
    // ドローを自分で選んだ、のような正しい負けも入るので、手がかりで、判定ではない（[GeneratedCardFuzzTest] では、
    // 確かめた種でだけ決まり破りとして数える）。
    fun checkDeckOut(label: String) {
        val o = state.outcome ?: return
        if (o.reason != com.cardforge.game.DuelEndReason.DECK_OUT) return
        if (state.phase == Phase.DRAW && state.turnPlayerIndex == o.loserIndex) return
        fuzz.violate("deck-out-by-effect", "'$label' T${state.turn} ${state.phase} turnPlayer=${state.turnPlayerIndex}: ${o.text}; log: ${state.log.takeLast(10)}")
    }
    fun endMove(label: String) {
        checkDeckOut(label)
        extra.activationsPerMove += activationsThisMove
        if (activationsThisMove > extra.maxActivationsInMove) { extra.maxActivationsInMove = activationsThisMove; extra.maxActivationsWhere = "T${state.turn} '$label'" }
        if (logLinesThisMove > extra.maxLogInMove) extra.maxLogInMove = logLinesThisMove
    }
    try {
        runBlocking {
            snapReveals()
            checkAtRest("start")
            while (!state.finished && state.turn <= cfg.maxTurns) {
                if (state.turn != lastTurn) {
                    lastTurn = state.turn
                    actionsThisTurn = 0
                    val now = Triple(state.players.sumOf { it.life }, state.players.sumOf { it.deck.size }, state.turn)
                    if (now.first == lastProgress.first && now.second == lastProgress.second) stagnant++ else stagnant = 0
                    lastProgress = now
                }
                val me = state.turnPlayer
                val where = { "seed $seed T${state.turn} ${state.phase}" }
                val ai = aiPlayers[me.index]
                if (ai != null) {
                    val turnBefore = state.turn
                    fuzz.beginAttempt("AI turn")
                    snapReveals()
                    promptNanos = 0; logLinesThisMove = 0; activationsThisMove = 0
                    val t = System.nanoTime()
                    ai.playTurn()
                    val ms = (System.nanoTime() - t - promptNanos) / 1e6
                    if (ms > (slowest["ai.playTurn"]?.first ?: -1.0)) slowest["ai.playTurn"] = ms to where()
                    fuzz.endAttempt()
                    endMove("AI turn")
                    actions++
                    checkAtRest("after the AI's turn $turnBefore")
                    if (!state.finished && state.turn == turnBefore) { fuzz.violate("ai-turn-stuck", "turn $turnBefore phase ${state.phase}"); break }
                    if (fuzz.hard > 20) break
                    continue
                }
                val moves = ArrayList<F3Move>()
                if (actionsThisTurn >= cfg.maxActionsPerTurn) {
                    moves += F3Move("endTurn(forced)", 1, false) { it.endTurnImmediately() }
                } else {
                    query("activatableCards", where) { engine.activatableCards(me) }.forEach { c ->
                        moves += F3Move("activate ${c.card.name}#${c.uid.take(4)}", 5, true) { it.activateCard(c, me) }
                    }
                    query("respondableCards(opp)", where) { engine.respondableCards(state.opponentOf(me)) }
                    query("endTurnCheck", where) { engine.endTurnCheck(me) }
                    query("actionableCards", where) { engine.actionableCards(me) }
                    me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, false) }) moves += F3Move("summon ${c.card.name}#${c.uid.take(4)}", 4, false) { it.normalSummon(c, me, false) }
                        if (query("canNormalSummon", where) { engine.canNormalSummon(c, me, true) }) moves += F3Move("setMonster ${c.card.name}#${c.uid.take(4)}", 2, false) { it.normalSummon(c, me, true) }
                    }
                    me.hand.filter { query("canSetSpellTrap", where) { engine.canSetSpellTrap(it, me) } }.forEach { c ->
                        moves += F3Move("setST ${c.card.name}#${c.uid.take(4)}", 2, false) { it.setSpellTrap(c, me) }
                    }
                    me.monsters.filter { query("canChangePosition", where) { engine.canChangePosition(it, me) } }.forEach { c ->
                        moves += F3Move("changePos ${c.card.name}#${c.uid.take(4)}", 1, false) { it.changePosition(c, me) }
                    }
                    me.monsters.filter { query("canAttack", where) { engine.canAttack(it) } }.forEach { a ->
                        query("attackTargets", where) { engine.attackTargets() }.forEach { t ->
                            query("previewAttack", where) { engine.previewAttack(a, t) }
                            moves += F3Move("attack ${a.card.name} -> ${t.card.name}", 4, false) { it.declareAttack(a, t) }
                        }
                        if (engine.canAttackDirectlyWith(a)) moves += F3Move("attack ${a.card.name} -> direct", 6, false) { it.declareAttack(a, null) }
                    }
                    if (rng.nextDouble() < 0.03) {
                        val any = (me.hand + me.monsters + me.spellsAndTraps + me.graveyard)
                        if (any.isNotEmpty()) {
                            val c = any[rng.nextInt(any.size)]
                            moves += F3Move("activate(unchecked) ${c.card.name}#${c.uid.take(4)}", 3, false) { it.activateCard(c, me) }
                        }
                    }
                    moves += F3Move("nextPhase", 5, false) { it.advancePhase() }
                    moves += F3Move("endTurn", 2, false) { it.endTurnImmediately() }
                }
                val total = moves.sumOf { it.weight }
                var roll = rng.nextInt(total)
                val move = moves.first { roll -= it.weight; roll < 0 }
                actions++
                actionsThisTurn++
                val before = snapshot(state)
                val phaseBefore = state.phase
                val turnBefore = state.turn
                fuzz.beginAttempt(move.label)
                snapReveals()
                val cancelsBefore = fuzz.stats["cancel"] ?: 0
                val putBacksBefore = putBacks.size
                promptNanos = 0; logLinesThisMove = 0; activationsThisMove = 0
                val t0 = System.nanoTime()
                val result = move.run(engine)
                val ms = (System.nanoTime() - t0 - promptNanos) / 1e6
                moveTimes += ms
                if (traceLog) fuzz.trace += "   ~ move %.1f ms (log $logLinesThisMove, acts $activationsThisMove)".format(ms)
                keep(extra.slowMoves, ms) { "seed=$seed T$turnBefore '${move.label}' log=$logLinesThisMove acts=$activationsThisMove board: ${board()}" }
                val kind = move.label.substringBefore(' ')
                if (ms > (slowest["move.$kind"]?.first ?: -1.0)) slowest["move.$kind"] = ms to "${where()} '${move.label}' log=$logLinesThisMove"
                fuzz.endAttempt()
                endMove(move.label)
                val cancelled = (fuzz.stats["cancel"] ?: 0) != cancelsBefore
                if (move.listed && result == false && !cancelled && !state.finished) fuzz.violate("listed-but-refused", "'${move.label}' was in activatableCards but returned false without a cancel; log: ${state.log.takeLast(4)}")
                if (putBacks.size > putBacksBefore) fuzz.soft("activate-card-put-back", "${state.turn}/${move.label}", "'${move.label}': ${putBacks.last()}")
                if (move.label.startsWith("activate") && result == false && !state.finished) {
                    val d = diff(before, snapshot(state)).filterNot { it.startsWith("log.tail") || it.startsWith("signals") || it.startsWith("events") }
                    if (d.isNotEmpty()) fuzz.violate("refused-changed-state", "'${move.label}' returned false but: ${d.take(6)}")
                }
                if (move.label == "nextPhase" && !state.finished && state.phase == phaseBefore && state.turn == turnBefore) fuzz.violate("phase-stuck", "nextPhase left ${state.phase} of turn ${state.turn}")
                if (move.label.startsWith("endTurn") && !state.finished && state.turn == turnBefore) fuzz.violate("endturn-stuck", "'${move.label}' left turn ${state.turn} in ${state.phase}")
                if (logLinesThisMove > 600) fuzz.soft("long-move", "$turnBefore/${move.label}", "'${move.label}' wrote $logLinesThisMove log lines (turn $turnBefore)")
                checkAtRest("after '${move.label}' (turn ${state.turn})")
                if (fuzz.hard > 20) break
            }
        }
    } catch (t: Throwable) {
        val top = t.stackTrace.take(14).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
        fuzz.violate("exception", "${t::class.simpleName}: ${t.message} at $top")
    }
    hidden?.settle()
    leaks.distinct().take(10).forEach { fuzz.violate("hidden-leak", it) }
    state.listener = null
    val res = RgResult(seed, state.turn, actions, state.finished, state.outcome?.reason, fuzz.violations, fuzz.trace, slowest, moveTimes, queryTimes,
        growth, emptySet(), usedTypes, stagnant, state.log.takeLast(40))
    return F3Game(res, extra)
}

/**
 * Batch 6 second pass (Rule B, F8-4): what-if copies per top-level query in the generated self-play (GameEngine.whatIfCopies
 * around each timed query), from review b6 pass 8's R8Stats. Per JVM; printed in the report's time section.
 */
internal object F3Copies {
    private val lock = Any()
    private var queries = 0L
    private var max = 0L
    private var maxLabel = ""
    private val hist = java.util.TreeMap<Long, Int>()

    fun query(copies: Long, label: () -> String) = synchronized(lock) {
        queries++
        val bucket = if (copies <= 0) 0 else java.lang.Long.highestOneBit(copies)
        hist[bucket] = (hist[bucket] ?: 0) + 1
        if (copies > max) { max = copies; maxLabel = label() }
    }

    fun text(): String = synchronized(lock) {
        "copies per query: n=$queries max=$max at $maxLabel\ncopies histogram (power-of-two lower bound): $hist"
    }
}
