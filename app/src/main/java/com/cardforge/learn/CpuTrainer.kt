package com.cardforge.learn

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuKnowledge
import com.cardforge.game.CpuKnowledgeLevel
import com.cardforge.game.CpuSight
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.game.GameState
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

// ===========================================================================
// CPU の学習（a1）。ユーザーのライブラリとデッキで、CPU どうしを打たせて学ぶ。
//
// 方法は3つ（どれも同じ口：[CpuTrainer.step] で何局か進め、[CpuTrainer.model] が学んだこと）。
//   VALUE  …… 対戦の局面から、勝ち負けをよく当てるカードの値を学ぶ（局面の記録 → 勝ったかどうか、のロジスティック回帰）。
//             相手は、学ぶ前の CPU・いまの自分・前の自分（リーグ）を順に。1局ごとに全部の局面を使うので、少ない対戦で学べる。
//   SPSA   …… 重みとカードの値を、少し上げた CPU と少し下げた CPU を戦わせて、勝ったほうへ動かす（自己対戦の champion /
//             challenger）。勝ち負けしか使わないので、たくさんの対戦が要る。
//   EXPLOIT…… SPSA と同じ動かし方で、いまの王者（champion）を負かす方向を探す（相手は王者に固定）。
//   どの方法も、[TrainConfig.gateGames] > 0 なら、新しい値は「王者・前の王者・学ぶ前の CPU」に負け越さないときだけ王者になる
//   （行ったり来たり・忘れることを防ぐ）。
//
// 決まり：種と学んだことだけで決まる（壁時計を読まない）。1局ごとに止められ、[TrainerState] から続きを打てる（途中で止めても、
// 続けて打っても同じ結果）。覚えておくものは、値の並び（カードの数 × 2 ＋ 重みの数）と、いま進めている試しの途中経過だけ。
// ===========================================================================

enum class TrainMethod { VALUE, SPSA, EXPLOIT }

/** 学習の設定。[seed] から対戦の種を作る（確かめの対戦の種とは重ならない範囲：[TRAIN_SEED_BASE] 以上）。 */
@Serializable
data class TrainConfig(
    val method: TrainMethod = TrainMethod.VALUE,
    val seed: Long = 1,
    /** 王者を替える前の確かめの対戦数（相手ごと）。0 なら確かめずに替える。 */
    val gateGames: Int = 0,
    /** VALUE：学んだ値を CPU に入れ直す間隔（対戦数）。 */
    val refreshEvery: Int = 20,
    /** 重みも学ぶか（VALUE では回帰の比から、SPSA・EXPLOIT では動かす値に重みも入れる）。 */
    val learnWeights: Boolean = false,
    /** カードの値を学ぶか。 */
    val learnCards: Boolean = true,
    /** SPSA・EXPLOIT：何組ごとに王者を確かめるか。 */
    val spsaGateEvery: Int = 25,
    /** SPSA の歩幅（a）と試しの幅（c）。 */
    val spsaA: Double = 0.6,
    val spsaC: Double = 1.0,
    /** VALUE：回帰の学習率（AdaGrad）とカードの値の縮め（L2）。 */
    val rate: Double = 0.15,
    val l2: Double = 0.01,
    /** VALUE：カードの値の上限（ライフ）と、局面の数で信じる度合いの目安（この数の局面で半分信じる）。 */
    val cardClamp: Double = 600.0,
    val trustAt: Double = 300.0,
    /**
     * 相手のデッキの中身を知っている型（a1 の決めごと：見えないモンスターの攻守を、学習のデッキの中身から見込む）。
     * false なら、いまの CPU と同じく 1500 とみなす。
     */
    val deckKnowledge: Boolean = false,
    /** リーグに前の自分を入れる間隔（対戦数）と、残す数。 */
    val leagueEvery: Int = 100,
    val leagueSize: Int = 4,
    val maxTurns: Int = SelfPlayDuel.DEFAULT_MAX_TURNS
) {
    companion object {
        /** 学習の対戦の種の始まり（確かめの対戦は、これより小さい種を使う）。 */
        const val TRAIN_SEED_BASE = 1_000_000_000L
    }
}

/** 学習の途中の状態（保存して、あとで続きを打てる）。 */
@Serializable
data class TrainerState(
    val config: TrainConfig,
    /** 動かす値の並びのカード（id の順）。 */
    val cardIds: List<String>,
    val games: Int = 0,
    /** 王者の値（[ParamCodec] の並び）。 */
    val champion: List<Double>,
    /** 学んでいる途中の値（SPSA・EXPLOIT は動かしている値、VALUE は回帰から作った値）。 */
    val current: List<Double>,
    /** VALUE の回帰の係数と、AdaGrad の積み上げ。 */
    val beta: List<Double> = emptyList(),
    val grad2: List<Double> = emptyList(),
    val seen: List<Int> = emptyList(),
    val league: List<List<Double>> = emptyList(),
    val iteration: Int = 0,
    /** 進めている確かめ（無ければ null）。 */
    val gate: GateProgress? = null,
    val accepted: Int = 0,
    val rejected: Int = 0,
    /** 最後にリーグへ入れたときの対戦数。 */
    val leagueMark: Int = 0
)

/** 王者を替える前の確かめの途中経過。[opponents] の順に [TrainConfig.gateGames] 局ずつ打つ。 */
@Serializable
data class GateProgress(
    val candidate: List<Double>,
    val opponents: List<List<Double>>,
    val played: Int = 0,
    val points: List<Double> = emptyList()
)

/** 学習の途中の状態の保存の形（JSON）。読めないものは null（はじめから学び直す）。 */
object TrainerStates {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun encode(state: TrainerState): String = json.encodeToString(TrainerState.serializer(), state)

    fun decode(text: String): TrainerState? = runCatching { json.decodeFromString(TrainerState.serializer(), text) }.getOrNull()
}

/** 学習の進み具合（画面が出すもの）。 */
data class TrainProgress(val games: Int, val accepted: Int, val rejected: Int, val iteration: Int)

/**
 * 値の並び ⇔ 学んだこと。並びは [WeightSpace.ALL] の重み（「既定値 ＋ 幅 × x」の x）、続いてカードごとに場の値・手札の値
 * （[CARD_SCALE] × x のライフ）。
 */
class ParamCodec(val library: Library, val cardIds: List<String>, private val guess: LearnedGuess? = null) {
    val weightCount = WeightSpace.ALL.size
    val size = weightCount + 2 * cardIds.size
    private val prints = cardIds.map { id -> library.card(id)?.let { CpuCardPrint.of(it) } ?: "" }

    fun model(x: List<Double>, games: Int, seen: List<Int> = emptyList()): LearnedCpu {
        val base = CpuWeights()
        val weights = LinkedHashMap<String, Double>()
        for ((i, d) in WeightSpace.ALL.withIndex()) {
            if (x[i] != 0.0) weights[d.name] = d.get(base) + d.scale * x[i]
        }
        val cards = cardIds.mapIndexedNotNull { i, id ->
            val f = x[weightCount + 2 * i] * CARD_SCALE
            val h = x[weightCount + 2 * i + 1] * CARD_SCALE
            if (f == 0.0 && h == 0.0) null else LearnedCard(id, prints[i], f, h, seen.getOrElse(i) { 0 })
        }
        return LearnedCpu(weights = weights, cards = cards, games = games, guess = guess)
    }

    fun tuning(x: List<Double>): CpuTuning = model(x, 0).tuningFor(library)

    companion object {
        /** カードの値の並びの1単位（ライフのポイント）。 */
        const val CARD_SCALE = 150.0
    }
}

/**
 * 学習。[library] のカードで、[decks] のデッキどうしを打たせる。続きから打つときは [resume] を渡す。
 * 1局ずつ進む（[step]）。画面の外のスレッドで呼んでよい（このオブジェクトは1つのスレッドから使う）。
 */
class CpuTrainer(
    val library: Library,
    val decks: List<Deck>,
    config: TrainConfig = TrainConfig(),
    resume: TrainerState? = null,
    /**
     * 決まった相手（実験用：ユーザーの代わり）。あれば、VALUE はいつもこの相手と打ち、EXPLOIT はこの相手を負かす向きを探し、
     * 王者の確かめもこの相手と学ぶ前の CPU で行う。保存しない（続きから打つときも同じ相手を渡す）。
     */
    private val opponent: SeatFactory? = null,
    /**
     * CPU が知ってよいことの段階（a2 の実験。[CpuKnowledgeLevel]）。学習の対戦の両方の席と、確かめの「学ぶ前の CPU」が、
     * この段階で打つ。既定の K0 なら、いままでとまったく同じ学習。保存しない（続きから打つときも同じ段階を渡す）。
     */
    private val knowledge: CpuKnowledgeLevel = CpuKnowledgeLevel.K0
) {
    init {
        require(decks.isNotEmpty()) { "decks" }
    }

    private val cardIds: List<String> = resume?.cardIds ?: decks.flatMap { it.cardIds }.distinct()
        .filter { library.card(it)?.isToken == false }.sorted()
    private var st: TrainerState = resume ?: TrainerState(
        config = config,
        cardIds = cardIds,
        champion = List(WeightSpace.ALL.size + 2 * cardIds.size) { 0.0 },
        current = List(WeightSpace.ALL.size + 2 * cardIds.size) { 0.0 },
        beta = ValueFit.initial(cardIds.size),
        grad2 = List(ValueFit.featureCount(cardIds.size)) { 0.0 },
        seen = List(cardIds.size) { 0 }
    )
    private val cfg get() = st.config
    private val codec = ParamCodec(library, cardIds, if (st.config.deckKnowledge) LearnedGuess.fromDecks(library, decks) else null)

    /** いまの状態（保存して、あとで [CpuTrainer] の resume に渡す）。 */
    val state: TrainerState get() = st

    /** いまの王者が学んだこと（対戦で使うもの）。 */
    val model: LearnedCpu get() = codec.model(st.champion, st.games, st.seen)

    val progress: TrainProgress get() = TrainProgress(st.games, st.accepted, st.rejected, st.iteration)

    /**
     * 最大 [maxGames] 局進める。[shouldStop] が true を返したら、その局の終わりで止める。打った局数を返す。
     * SPSA の1組（2局）は分けない（[maxGames] を1つ超えることがある）。
     */
    fun step(maxGames: Int, shouldStop: () -> Boolean = { false }): Int {
        var played = 0
        while (played < maxGames && !shouldStop()) {
            played += when {
                st.gate != null -> gateGame()
                cfg.method == TrainMethod.VALUE -> valueGame()
                else -> spsaPair()
            }
        }
        return played
    }

    // ---- 対戦 ----------------------------------------------------------------------------------------------------

    /**
     * 学習の [n] 局目の対戦。2局で1組：同じデッキどうし（組ごとにデッキを替える）・同じ種で、席を入れ替える（先攻はいつも
     * 席0 なので、1局目と2局目で先攻・後攻が入れ替わる）。同じデッキどうしにするのは、デッキの相性の差が大きいライブラリで、
     * 勝ち負けがデッキで決まって、打ち方の差が見えなくなるのを避けるため（effects のデッキ A は B に 9 割勝つ）。
     */
    private fun duel(n: Int): SelfPlayDuel {
        val pair = n / 2
        val d = decks[pair % decks.size]
        val seed = TrainConfig.TRAIN_SEED_BASE + cfg.seed * 1_000_003L + pair
        return SelfPlayDuel(library, d, d, seed, 0, cfg.maxTurns)
    }

    /** 値の並び [x] の CPU。null・空の並びは学ぶ前の CPU（デッキの見込みも使わない）。どちらも段階 [knowledge] で打つ。 */
    private fun seat(x: List<Double>?): SeatFactory =
        if (knowledge != CpuKnowledgeLevel.K0) CpuSelfPlay.knowing(if (x.isNullOrEmpty()) CpuTuning.NEUTRAL else codec.tuning(x), knowledge)
        else if (x.isNullOrEmpty()) CpuSelfPlay.PLAIN else CpuSelfPlay.tuned(codec.tuning(x))

    /** 決まった相手（[opponent]）を表す並び。 */
    private val FIXED = listOf(1e9)

    /** [a] と [b] の1局。[a] から見た点（勝ち 1、引き分け・決着なし 0.5、負け 0）。 */
    private fun match(n: Int, a: List<Double>?, b: List<Double>?, observer: SelfPlayObserver? = null): Double {
        val swap = n % 2 == 1
        val d = duel(n)
        val sb = if (b == FIXED) opponent!! else seat(b)
        val r = if (!swap) CpuSelfPlay.play(d, seat(a), sb, observer) else CpuSelfPlay.play(d, sb, seat(a), observer)
        val aSeat = if (swap) 1 else 0
        return when (r.winner) {
            null -> 0.5
            aSeat -> 1.0
            else -> 0.0
        }
    }

    // ---- VALUE ---------------------------------------------------------------------------------------------------

    private fun valueGame(): Int {
        val n = st.games
        val me = st.current
        val opp: List<Double>? = if (opponent != null) FIXED else when (n % 3) {
            0 -> null
            1 -> me
            else -> st.league.getOrNull((n / 3) % max(1, st.league.size))
        }
        val rec = ValueFit.Recorder(library, cardIds)
        match(n, me, opp, rec)
        val fit = ValueFit(cardIds.size, st.beta, st.grad2, st.seen, cfg.rate, cfg.l2)
        fit.learn(rec.rows)
        st = st.copy(games = n + 1, beta = fit.beta.toList(), grad2 = fit.grad2.toList(), seen = fit.seen.toList())
        if ((n + 1) % cfg.refreshEvery == 0) {
            val next = fit.params(codec.weightCount, cfg.learnCards, cfg.learnWeights, cfg.cardClamp, cfg.trustAt)
            st = st.copy(current = next)
            propose(next)
        }
        addToLeague()
        return 1
    }

    // ---- SPSA / EXPLOIT ------------------------------------------------------------------------------------------

    private fun spsaPair(): Int {
        val k = st.iteration
        val x = st.current
        val rng = kotlin.random.Random(cfg.seed * 7_919L + k)
        val delta = DoubleArray(codec.size) { i -> if (dimOn(i)) (if (rng.nextBoolean()) 1.0 else -1.0) else 0.0 }
        val ck = cfg.spsaC / (k + 1.0).pow(0.101)
        val plus = List(codec.size) { x[it] + ck * delta[it] }
        val minus = List(codec.size) { x[it] - ck * delta[it] }
        val n = st.games
        val r = if (cfg.method == TrainMethod.SPSA) {
            // 上げた値と下げた値の直接対決（同じ種で席を入れ替えた2局）。
            (match(n, plus, minus) + match(n + 1, plus, minus)) - 1.0
        } else {
            // 王者を相手に、上げた値と下げた値のどちらがよく勝つか（同じ種・同じ席）。
            val champ = if (opponent != null) FIXED else st.champion
            (match(n, plus, champ) - match(n, minus, champ)) + (match(n + 1, plus, champ) - match(n + 1, minus, champ))
        }
        val played = if (cfg.method == TrainMethod.SPSA) 2 else 4
        val ak = cfg.spsaA / (k + 1.0 + 10.0).pow(0.602)
        val next = if (r == 0.0) x else List(codec.size) { (x[it] + ak * r / (2 * ck) * delta[it]).coerceIn(-6.0, 6.0) }
        st = st.copy(games = n + played, iteration = k + 1, current = next)
        if ((k + 1) % cfg.spsaGateEvery == 0) propose(next)
        addToLeague()
        return played
    }

    private fun dimOn(i: Int): Boolean = if (i < codec.weightCount) cfg.learnWeights else cfg.learnCards

    // ---- 王者の入れ替え --------------------------------------------------------------------------------------------

    /** [candidate] を王者の候補にする。確かめない設定なら、すぐ王者にする。 */
    private fun propose(candidate: List<Double>) {
        if (candidate == st.champion) return
        if (cfg.gateGames <= 0) {
            st = st.copy(champion = candidate, accepted = st.accepted + 1)
            return
        }
        // 相手：いまの王者、学ぶ前の CPU（空の並び）、リーグの新しい2つ。
        val opponents = if (opponent != null) listOf(FIXED, emptyList(), st.champion).distinct()
        else (listOf(st.champion, emptyList<Double>()) + st.league.takeLast(2)).distinct()
        st = st.copy(gate = GateProgress(candidate, opponents))
    }

    private fun gateGame(): Int {
        val g = st.gate!!
        val oi = g.played / cfg.gateGames
        val n = st.games
        val p = match(n, g.candidate, g.opponents[oi])
        val points = g.points.toMutableList()
        while (points.size <= oi) points += 0.0
        points[oi] = points[oi] + p
        val next = g.copy(played = g.played + 1, points = points)
        st = st.copy(games = n + 1)
        if (next.played < cfg.gateGames * g.opponents.size) {
            st = st.copy(gate = next)
            return 1
        }
        // 王者・学ぶ前の CPU・リーグのどれにも負け越さず、合わせて勝ち越していれば王者にする。
        val rates = points.map { it / cfg.gateGames }
        val ok = rates.all { it >= 0.45 } && rates.average() > 0.5
        st = if (ok) st.copy(gate = null, champion = g.candidate, accepted = st.accepted + 1)
        else st.copy(gate = null, rejected = st.rejected + 1)
        return 1
    }

    private fun addToLeague() {
        if (st.games < st.leagueMark + cfg.leagueEvery) return
        st = st.copy(leagueMark = st.games)
        if (st.champion.all { it == 0.0 } || st.league.lastOrNull() == st.champion) return
        st = st.copy(league = (st.league + listOf(st.champion)).takeLast(cfg.leagueSize))
    }
}

/**
 * VALUE の回帰：局面（ターンの終わり、そのターンの人から見て）の記録から、勝つ確率を当てるロジスティック回帰。
 * 説明の値は、ライフの差・モンスターの値の差（攻守からの値。CPU の点数と同じ式）・手札・魔法罠の枚数の差・デッキ切れの近さと、
 * カードごとの「場にある（自分 +1 / 相手 −1）」「自分の手札にある」。カードの係数をライフの差の係数で割ると、そのカードの
 * 値がライフのポイントで出る（攻守から見た値に上乗せする分）。読むのは、その席が知ってよいカードだけ（[CpuSight.knows]）。
 */
class ValueFit(
    private val cards: Int,
    beta: List<Double>,
    grad2: List<Double>,
    seen: List<Int>,
    private val rate: Double,
    private val l2: Double
) {
    val beta = beta.toDoubleArray()
    val grad2 = grad2.toDoubleArray()
    val seen = seen.toIntArray()

    /** 1局分の局面（疎な特徴量と、その席が勝ったか）。 */
    class Row(val index: IntArray, val value: DoubleArray, var target: Double = 0.5)

    /** 対戦を見て、ターンの終わりごとに局面を残す。 */
    class Recorder(private val library: Library, cardIds: List<String>) : SelfPlayObserver {
        private val slot = cardIds.withIndex().associate { (i, id) -> id to i }
        private val seats = ArrayList<Int>()
        val rows = ArrayList<Row>()

        override fun turnEnded(state: GameState, turn: Int, player: Int) {
            if (state.finished) return
            rows += rowFor(state, player)
            seats += player
        }

        override fun ended(state: GameState) {
            for ((i, r) in rows.withIndex()) {
                r.target = when (state.winnerIndex) {
                    null -> 0.5
                    seats[i] -> 1.0
                    else -> 0.0
                }.takeIf { state.finished } ?: 0.5
            }
        }

        private fun rowFor(state: GameState, me: Int): Row {
            val my = state.players[me]
            val opp = state.players[1 - me]
            val idx = ArrayList<Int>()
            val v = ArrayList<Double>()
            fun put(i: Int, x: Double) {
                if (x == 0.0) return
                val at = idx.indexOf(i)
                if (at >= 0) v[at] = v[at] + x else { idx += i; v += x }
            }
            put(0, 1.0)
            put(1, (my.life - opp.life) / 1000.0)
            var worth = 0.0
            for (m in my.monsters) worth += monsterWorth(m.atkValue, m.defValue)
            for (m in opp.monsters) worth -= if (CpuSight.knows(state, m, me)) monsterWorth(m.atkValue, m.defValue) else GUESSED
            put(2, worth / 1000.0)
            put(3, (my.hand.size - opp.hand.size).toDouble())
            put(4, (my.spellsAndTraps.size - opp.spellsAndTraps.size).toDouble())
            put(5, ((3 - my.deck.size).coerceAtLeast(0) - (3 - opp.deck.size).coerceAtLeast(0)).toDouble())
            for (c in my.monsters + my.spellsAndTraps) slot[c.card.id]?.let { put(CONTROLS + 2 * it, 1.0) }
            for (c in opp.monsters + opp.spellsAndTraps) {
                if (!CpuSight.knows(state, c, me)) continue
                slot[c.card.id]?.let { put(CONTROLS + 2 * it, -1.0) }
            }
            for (c in my.hand) slot[c.card.id]?.let { put(CONTROLS + 2 * it + 1, 1.0) }
            return Row(idx.toIntArray(), v.toDoubleArray())
        }
    }

    /** 1局分の局面で係数を動かす（AdaGrad。カードの係数には L2 の縮め）。 */
    fun learn(rows: List<Row>) {
        for (r in rows) {
            var z = 0.0
            for (k in r.index.indices) z += beta[r.index[k]] * r.value[k]
            val p = 1.0 / (1.0 + exp(-z.coerceIn(-30.0, 30.0)))
            val err = r.target - p
            for (k in r.index.indices) {
                val i = r.index[k]
                var g = err * r.value[k]
                if (i >= CONTROLS) {
                    g -= l2 * beta[i]
                    seen[(i - CONTROLS) / 2]++
                }
                grad2[i] += g * g
                beta[i] += rate * g / sqrt(grad2[i] + 1e-8)
            }
        }
    }

    /** 係数から、CPU に入れる値の並び（[ParamCodec]）。 */
    fun params(weightCount: Int, learnCards: Boolean, learnWeights: Boolean, clamp: Double = 600.0, trustAt: Double = 300.0): List<Double> {
        val out = DoubleArray(weightCount + 2 * cards)
        val life = max(beta[1], 0.05)
        if (learnCards) {
            for (c in 0 until cards) {
                // 局面の少ないカードは、0（学ぶ前の CPU）のほうへ縮める。
                val trust = seen[c] / (seen[c] + trustAt)
                for (j in 0..1) {
                    val lp = (1000.0 * beta[CONTROLS + 2 * c + j] / life * trust).coerceIn(-clamp, clamp)
                    out[weightCount + 2 * c + j] = lp / ParamCodec.CARD_SCALE
                }
            }
        }
        if (learnWeights) {
            val base = CpuWeights()
            fun set(name: String, value: Double) {
                val i = WeightSpace.ALL.indexOfFirst { it.name == name }
                val d = WeightSpace.ALL[i]
                out[i] = (value - d.get(base)) / d.scale
            }
            set("monster", (beta[2] / life).coerceIn(0.4, 2.5))
            set("handCard", (1000.0 * beta[3] / life).coerceIn(100.0, 1000.0))
            set("zoneCard", (1000.0 * beta[4] / life).coerceIn(100.0, 1000.0))
        }
        return out.toList()
    }

    companion object {
        /** カードの前の説明の値の数（定数項・ライフ・モンスター・手札・魔法罠・デッキ切れ）。 */
        const val CONTROLS = 6

        private const val GUESSED = 300.0 + 0.5 * 1500.0

        fun featureCount(cards: Int) = CONTROLS + 2 * cards

        /** はじめの係数：ライフ 1000 で 0.4、ほかはいまの点数の比（モンスターは 1 倍、手札・魔法罠は 1 枚 350）。 */
        fun initial(cards: Int): List<Double> = List(featureCount(cards)) { i ->
            when (i) {
                1 -> 0.4
                2 -> 0.4
                3, 4 -> 0.14
                else -> 0.0
            }
        }

        private fun monsterWorth(atk: Int, def: Int): Double = 300.0 + 0.5 * max(atk.toDouble(), 0.8 * def)
    }
}

/** [CpuSelfPlay] の、調整値を使う CPU の作り方。 */
fun CpuSelfPlay.tuned(tuning: CpuTuning): SeatFactory = SeatFactory { engine, state, seat, _ ->
    SelfPlaySeat(AiController(engine, seat, tuning = tuning), AiInteraction(state, seat, tuning))
}

/**
 * [CpuSelfPlay] の、調整値 [tuning] を使い、知ってよいことの段階 [level] で打つ CPU の作り方（a2）。段階（相手のデッキの一覧と
 * 見せられたカードの覚え）は対戦ごと・席ごとに、対戦の初めの盤面から作る（[CpuKnowledge.forDuel]）。K0 なら [tuned] と同じ。
 */
fun CpuSelfPlay.knowing(tuning: CpuTuning, level: CpuKnowledgeLevel): SeatFactory =
    if (level == CpuKnowledgeLevel.K0) tuned(tuning) else SeatFactory { engine, state, seat, _ ->
        val t = tuning.withKnowledge(CpuKnowledge.forDuel(level, state, seat))
        SelfPlaySeat(AiController(engine, seat, tuning = t), AiInteraction(state, seat, t))
    }
