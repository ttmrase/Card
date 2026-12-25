package com.cardforge.learn

import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlin.math.pow

// ===========================================================================
// 「CPUを鍛える」の中身：SPSA で、重みとカードの値を王者と挑戦者で鍛える（a1・a2 で測った方法。A1-R1：利くのはカードの値）。
//
// 1回の仕事（[Work]）は、いまの状態だけで決まる対戦の並び。結果を返すと次の状態になる。壁時計も、鍛える人手の数も読まない：
//   - SPSA：[TrainingSettings.batchPairs] 組（1組 2 局）。どの組も、仕事の初めの値の並び x から「少し上げた CPU」と「少し下げた
//     CPU」を作って戦わせる（同じ種で席を入れ替えた2局。デッキは席に付いたまま、CPU だけ入れ替える）。勝った向きへ x を動かす
//     （組ごとの歩幅で、組の順に足す）。a1 の SPSA は1組ずつ動かしたが、ここでは同時に打つ組の数を決めてあるので、何人で
//     打っても同じ結果になる（1組ずつと比べて、動かすのが最大 7 組遅れるだけ）。
//   - 王者の確かめ：[TrainingSettings.gateEvery] 組ごとに、いまの x を候補にする。候補は、王者・学ぶ前の CPU・リーグの新しい 2 つの
//     それぞれと [TrainingSettings.gateGames] 局打ち、どれにも [TrainingSettings.gateMin] 以上、合わせて勝ち越したときだけ王者になる。
//     途中で止めたら、先頭から打ち終えた局までを残し、続きから打つ。
//   - リーグ：[TrainingSettings.leagueEvery] 局ごとに、王者を残す（新しい [TrainingSettings.leagueSize] 個）。
// 仕事の途中で止めた SPSA の組は捨て、次の回に同じ種で打ち直す（同じ結果になる）。だから、何回に分けて鍛えても、局の数で数えて
// 同じところまで来れば同じ王者になる（A1-R6）。
//
// デッキの組：使えるデッキの、順序付きの組を全部（同じデッキどうしも）。種から決めた並びで順に回すので、どの組も同じ数ずつ
// 打つ（A1-R11）。対戦は両方の席とも K0（知ってよいことは人と同じ）、読みの深さは OFF。
// ===========================================================================

/** 対戦1局の頼み。席0・席1の CPU（調整値）とデッキ・種・先攻。 */
internal class GameSpec(
    val deck0: Deck,
    val deck1: Deck,
    val seed: Long,
    val first: Int,
    val maxTurns: Int,
    val seat0: CpuTuning,
    val seat1: CpuTuning
)

/** 対戦1局の結果。[VOID] は、例外・上限・CPU が進めない、のどれかで終わった局（数えない）。 */
internal enum class GameOutcome {
    SEAT0, SEAT1, UNDECIDED, VOID;

    /** 席 [seat] から見た点（勝ち 1、引き分け・決着なし 0.5、負け 0）。無効なら null。 */
    fun pointFor(seat: Int): Double? = when (this) {
        SEAT0 -> if (seat == 0) 1.0 else 0.0
        SEAT1 -> if (seat == 1) 1.0 else 0.0
        UNDECIDED -> 0.5
        VOID -> null
    }
}

/** 続きから鍛えるときに、前の状態をどう読み替えたか（画面の説明と確かめのため）。 */
data class ResumeNote(
    /** 前の値をそのまま続けるカード。 */
    val cardsKept: Int = 0,
    /** 直されたので 0 から学び直すカード。 */
    val cardsReset: Int = 0,
    /** 新しくデッキに入ったカード。 */
    val cardsNew: Int = 0,
    /** 消された・デッキから外れたので、鍛える並びから落ちたカード。 */
    val cardsDropped: Int = 0,
    /** 鍛え方の決めごと（アプリの版）が変わったので読み替えた（学んだ値は残す）。 */
    val settingsChanged: Boolean = false,
    /** 途中だった王者の確かめを、やり直すことにした。 */
    val gateDropped: Boolean = false,
    /** 前の状態が無く、はじめから。 */
    val fresh: Boolean = true
)

internal class TrainingCore(
    private val library: Library,
    decks: List<Deck>,
    stored: TrainerSnapshot?,
    private val settings: TrainingSettings = TrainingSettings.PRODUCT
) {
    init {
        require(decks.isNotEmpty()) { "decks" }
    }

    /** デッキは id の順（ライブラリの並べ替えで組の順が変わらないように）。 */
    private val decks: List<Deck> = decks.sortedBy { it.id }

    /** デッキの順序付きの組を全部（同じデッキどうしも）、種から決めた並びで。 */
    private val pairings: List<Pair<Int, Int>> = run {
        val all = ArrayList<Pair<Int, Int>>()
        for (i in this.decks.indices) for (j in this.decks.indices) all += i to j
        all.shuffled(kotlin.random.Random(settings.seed * 7_177L + all.size))
    }

    private val names: List<String> = WeightSpace.ALL.map { it.name }

    /** 鍛えるカード：使えるデッキに入っているトークンでないカード（id の順）と、いまの指紋。 */
    private val slots: List<TrainedSlot> = run {
        val byId = library.cards.associateBy { it.id }
        this.decks.flatMap { it.cardIds }.distinct().mapNotNull { id ->
            val c = byId[id] ?: return@mapNotNull null
            if (c.isToken) null else TrainedSlot(id, CpuCardPrint.of(c))
        }.sortedBy { it.id }
    }

    private val size = names.size + 2 * slots.size

    var snapshot: TrainerSnapshot
        private set

    val resume: ResumeNote

    init {
        val zero = List(size) { 0.0 }
        if (stored == null) {
            snapshot = TrainerSnapshot(settings, names, slots, zero, zero)
            resume = ResumeNote(cardsNew = slots.size, fresh = true)
        } else {
            val (map, note) = remap(stored)
            val same = stored.weights == names && stored.cards == slots
            val settingsChanged = stored.settings != settings
            val dropGate = stored.gate != null && (!same || settingsChanged)
            snapshot = stored.copy(
                settings = settings,
                weights = names,
                cards = slots,
                current = map(stored.current),
                champion = map(stored.champion),
                league = stored.league.map(map),
                gate = if (dropGate) null else stored.gate?.let { it.copy(candidate = map(it.candidate)) }
            )
            resume = note.copy(settingsChanged = settingsChanged, gateDropped = dropGate, fresh = false)
        }
    }

    /** 前の並びの値を、いまの並び（重みは名前、カードは id と指紋が合うもの）へ写す関数と、その数え。 */
    private fun remap(old: TrainerSnapshot): Pair<(List<Double>) -> List<Double>, ResumeNote> {
        val oldWeight = old.weights.withIndex().associate { (i, n) -> n to i }
        val oldCard = old.cards.withIndex().associate { (i, s) -> s.id to (i to s.print) }
        val from = IntArray(size) { -1 }
        for ((i, n) in names.withIndex()) from[i] = oldWeight[n] ?: -1
        var kept = 0
        var reset = 0
        var fresh = 0
        for ((j, s) in slots.withIndex()) {
            val o = oldCard[s.id]
            when {
                o == null -> fresh++
                o.second != s.print -> reset++
                else -> {
                    kept++
                    from[names.size + 2 * j] = old.weights.size + 2 * o.first
                    from[names.size + 2 * j + 1] = old.weights.size + 2 * o.first + 1
                }
            }
        }
        val now = slots.map { it.id }.toSet()
        val dropped = old.cards.count { it.id !in now }
        val f: (List<Double>) -> List<Double> = { x -> List(size) { k -> if (from[k] >= 0) x.getOrElse(from[k]) { 0.0 } else 0.0 } }
        return f to ResumeNote(cardsKept = kept, cardsReset = reset, cardsNew = fresh, cardsDropped = dropped)
    }

    // ---- 仕事 ----------------------------------------------------------------------------------------------------

    /** 次の仕事。 */
    sealed class Work(val games: List<GameSpec>) {
        /** SPSA の [pairs] 組（局は 2 × pairs）。 */
        class Spsa(games: List<GameSpec>, val pairs: Int, internal val deltas: List<DoubleArray>) : Work(games)

        /** 王者の確かめの、[from] 局目から最後まで。 */
        class Gate(games: List<GameSpec>, val from: Int) : Work(games)
    }

    fun next(): Work = snapshot.gate?.let { gateWork(it) } ?: spsaWork()

    private fun dimOn(i: Int): Boolean = if (i < names.size) settings.learnWeights else settings.learnCards

    private fun spsaWork(): Work.Spsa {
        val x = snapshot.current
        val games = ArrayList<GameSpec>()
        val deltas = ArrayList<DoubleArray>()
        for (b in 0 until settings.batchPairs) {
            val k = snapshot.iteration + b
            val rng = kotlin.random.Random(settings.seed * 7_919L + k)
            val delta = DoubleArray(size) { i -> if (dimOn(i)) (if (rng.nextBoolean()) 1.0 else -1.0) else 0.0 }
            deltas += delta
            val ck = ck(k)
            val plus = tuning(List(size) { x[it] + ck * delta[it] })
            val minus = tuning(List(size) { x[it] - ck * delta[it] })
            val (i, j) = pairings[k % pairings.size]
            val seed = TRAIN_SEED_BASE + settings.seed * 1_000_003L + k
            // デッキは席に付いたまま、CPU だけを入れ替える（上げた CPU が、組の両方のデッキを、先攻と後攻で1回ずつ打つ）。
            games += GameSpec(decks[i], decks[j], seed, 0, settings.maxTurns, plus, minus)
            games += GameSpec(decks[i], decks[j], seed, 0, settings.maxTurns, minus, plus)
        }
        return Work.Spsa(games, settings.batchPairs, deltas)
    }

    private fun ck(k: Int) = settings.spsaC / (k + 1.0).pow(0.101)
    private fun ak(k: Int) = settings.spsaA / (k + 1.0 + 10.0).pow(0.602)

    /** SPSA の仕事の結果（[outcomes] は仕事の局の順）。 */
    fun finishSpsa(work: Work.Spsa, outcomes: List<GameOutcome>) {
        require(outcomes.size == work.games.size)
        var x = snapshot.current.toDoubleArray()
        var voids = 0
        for (b in 0 until work.pairs) {
            val k = snapshot.iteration + b
            val a = outcomes[2 * b].pointFor(0)
            val c = outcomes[2 * b + 1].pointFor(1)
            if (a == null || c == null) {
                voids += listOf(outcomes[2 * b], outcomes[2 * b + 1]).count { it == GameOutcome.VOID }
                continue
            }
            val r = a + c - 1.0
            if (r == 0.0) continue
            val step = ak(k) * r / (2 * ck(k))
            val delta = work.deltas[b]
            x = DoubleArray(size) { quantize((x[it] + step * delta[it]).coerceIn(-X_LIMIT, X_LIMIT)) }
        }
        val before = snapshot.iteration
        val after = before + work.pairs
        snapshot = snapshot.copy(
            iteration = after,
            games = snapshot.games + work.games.size,
            voidGames = snapshot.voidGames + voids,
            current = x.toList()
        )
        if (after / settings.gateEvery > before / settings.gateEvery) propose(snapshot.current)
        addToLeague()
    }

    /** [candidate] を王者の候補にする（王者・学ぶ前の CPU・リーグの新しい 2 つと確かめる）。 */
    private fun propose(candidate: List<Double>) {
        if (candidate == snapshot.champion) return
        val codes = listOf(GateSnapshot.Opp.CHAMPION, GateSnapshot.Opp.UNTRAINED) +
            (snapshot.league.indices.toList().takeLast(2).map { it + 1 })
        val seen = HashSet<List<Double>>()
        val opponents = codes.filter { seen.add(opponent(it)) }
        snapshot = snapshot.copy(gate = GateSnapshot(candidate, opponents), gates = snapshot.gates + 1)
    }

    private fun opponent(code: Int): List<Double> = when (code) {
        GateSnapshot.Opp.UNTRAINED -> List(size) { 0.0 }
        GateSnapshot.Opp.CHAMPION -> snapshot.champion
        else -> snapshot.league[code - 1]
    }

    private fun gateWork(g: GateSnapshot): Work.Gate {
        val gateNo = snapshot.gates - 1
        val total = settings.gateGames * g.opponents.size
        val cand = tuning(g.candidate)
        val opps = g.opponents.map { tuning(opponent(it)) }
        val games = ArrayList<GameSpec>()
        for (idx in g.played until total) {
            val oi = idx / settings.gateGames
            val j = idx % settings.gateGames
            val pair = j / 2
            val (i, jj) = pairings[(gateNo + oi * (settings.gateGames / 2) + pair) % pairings.size]
            val seed = GATE_SEED_BASE + settings.seed * 1_000_003L + gateNo * 100_000L + oi * 1_000L + pair
            games += if (j % 2 == 0) GameSpec(decks[i], decks[jj], seed, 0, settings.maxTurns, cand, opps[oi])
            else GameSpec(decks[i], decks[jj], seed, 0, settings.maxTurns, opps[oi], cand)
        }
        return Work.Gate(games, g.played)
    }

    /**
     * 王者の確かめの結果。[outcomes] は [Work.Gate.from] 局目から、先頭から続けて打ち終えた局（全部でなくてよい：止めたときは
     * そこまで）。全部そろえば、候補を王者にするか決める。
     */
    fun finishGate(work: Work.Gate, outcomes: List<GameOutcome>) {
        val g = snapshot.gate ?: return
        require(work.from == g.played && outcomes.size <= work.games.size)
        val points = g.points.toMutableList()
        val counted = g.counted.toMutableList()
        while (points.size < g.opponents.size) points += 0.0
        while (counted.size < g.opponents.size) counted += 0
        var voids = 0
        for ((n, o) in outcomes.withIndex()) {
            val idx = work.from + n
            val oi = idx / settings.gateGames
            val candSeat = (idx % settings.gateGames) % 2
            val p = o.pointFor(candSeat)
            if (p == null) {
                voids++
                continue
            }
            points[oi] = points[oi] + p
            counted[oi] = counted[oi] + 1
        }
        val next = g.copy(played = g.played + outcomes.size, points = points, counted = counted, voids = g.voids + voids)
        snapshot = snapshot.copy(games = snapshot.games + outcomes.size, voidGames = snapshot.voidGames + voids)
        if (next.played < settings.gateGames * g.opponents.size) {
            snapshot = snapshot.copy(gate = next)
            return
        }
        // 王者・学ぶ前の CPU・リーグのどれにも負け越さず、合わせて勝ち越していれば王者にする。無効の局ばかりの相手がいれば替えない。
        val rates = points.indices.map { if (counted[it] == 0) null else points[it] / counted[it] }
        val ok = rates.all { it != null && it >= settings.gateMin } && rates.filterNotNull().average() > 0.5
        snapshot = if (ok) snapshot.copy(gate = null, champion = next.candidate, accepted = snapshot.accepted + 1)
        else snapshot.copy(gate = null, rejected = snapshot.rejected + 1)
    }

    private fun addToLeague() {
        val s = snapshot
        if (s.games < s.leagueMark + settings.leagueEvery) return
        snapshot = s.copy(leagueMark = s.games)
        if (s.champion.all { it == 0.0 } || s.league.lastOrNull() == s.champion || settings.leagueSize == 0) return
        snapshot = snapshot.copy(league = (s.league + listOf(s.champion)).takeLast(settings.leagueSize))
    }

    // ---- 値の並び ⇔ CPU ------------------------------------------------------------------------------------------

    /** 値の並び [x] の CPU（いまのライブラリのカードなので、指紋は確かめない）。 */
    fun tuning(x: List<Double>): CpuTuning {
        if (x.all { it == 0.0 }) return CpuTuning.NEUTRAL
        var w = CpuWeights()
        for ((i, n) in names.withIndex()) {
            if (x[i] == 0.0) continue
            val d = WeightSpace.byName(n) ?: continue
            w = d.set(w, d.get(CpuWeights()) + d.scale * x[i])
        }
        val cards = HashMap<String, CpuCardValue>()
        for ((j, s) in slots.withIndex()) {
            val f = x[names.size + 2 * j] * CARD_SCALE
            val h = x[names.size + 2 * j + 1] * CARD_SCALE
            if (f != 0.0 || h != 0.0) cards[s.id] = CpuCardValue(f, h)
        }
        return CpuTuning(weights = w, cards = cards)
    }

    /** 値の並び [x] を、保存して対戦で使う形にする（カードの指紋は、並びに入れたときのもの）。 */
    fun model(x: List<Double>): TrainedModel {
        val base = CpuWeights()
        val weights = LinkedHashMap<String, Double>()
        for ((i, n) in names.withIndex()) {
            if (x[i] == 0.0) continue
            val d = WeightSpace.byName(n) ?: continue
            weights[n] = d.get(base) + d.scale * x[i]
        }
        val cards = slots.mapIndexedNotNull { j, s ->
            val f = x[names.size + 2 * j] * CARD_SCALE
            val h = x[names.size + 2 * j + 1] * CARD_SCALE
            if (f == 0.0 && h == 0.0) null else TrainedCard(s.id, s.print, f, h)
        }
        return TrainedModel(weights, cards, snapshot.games)
    }

    /** いまの王者。 */
    val champion: TrainedModel get() = model(snapshot.champion)

    /** デッキの組の数（確かめの枠の並びに使う）。 */
    val pairingCount: Int get() = pairings.size

    /**
     * 確かめの組 [group] の 16 局。4 つの枠（枠ごとに1つの種と1つのデッキの組）× 鍛えた CPU の席 × 先攻の席。
     * 種は [CHECK_SEED_BASE] から（鍛える種とは重ならない）。
     */
    fun checkGroup(group: Long, trained: CpuTuning, untrained: CpuTuning): List<GameSpec> {
        val out = ArrayList<GameSpec>(TrainingStats.GROUP_GAMES)
        for (s in 0 until 4) {
            val slot = group * 4 + s
            val (i, j) = pairings[(slot % pairings.size).toInt()]
            val seed = CHECK_SEED_BASE + slot
            for (t in 0..1) for (f in 0..1) {
                out += if (t == 0) GameSpec(decks[i], decks[j], seed, f, settings.maxTurns, trained, untrained)
                else GameSpec(decks[i], decks[j], seed, f, settings.maxTurns, untrained, trained)
            }
        }
        return out
    }

    companion object {
        /** カードの値の並びの1単位（ライフのポイント）。 */
        const val CARD_SCALE = 150.0

        /** 値の並びの上限（重みは既定 ± 6 × 幅、カードの値は ± 900）。 */
        const val X_LIMIT = 6.0

        /** 鍛える対戦の種の始まり（確かめの種は、これより小さい）。 */
        const val TRAIN_SEED_BASE = 1_000_000_000L
        const val GATE_SEED_BASE = 1_500_000_000L

        /** 確かめの対戦の種の始まり（a1〜d1 の実験の種 20 万〜940 万とも重ならない）。 */
        const val CHECK_SEED_BASE = 600_000_000L

        /** 保存の大きさを抑え、続きから打っても同じ値になるように、値の並びは 100 万分の 1 に丸める。 */
        fun quantize(x: Double): Double = Math.round(x * 1e6) / 1e6
    }
}
