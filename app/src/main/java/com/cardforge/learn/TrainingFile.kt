package com.cardforge.learn

import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.model.Library
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

// ===========================================================================
// 「CPUを鍛える」の保存の形（cpu-training.json：[CpuTrainingStore] が読み書きする）。
//
// ライブラリ・設定とは別のファイル。版は [CpuTrainingFile.FORMAT]（いまは 1）。中身：
//   trainer   …… 鍛えている途中（SPSA の値の並び・王者・リーグ・確かめの途中）。次の回はここから続ける。
//   play      …… 対戦で使う、確かめの済んだ CPU（学んだ重み・カードの値）と、その確かめの数。
//   candidate …… play より新しい王者で、まだ play に代われない（確かめ中か、差が見えない）もの。
//   use       …… 「鍛えた CPU を使う」をプレイヤーが選んだか（どの CPU について選んだか、と組で）。無ければ既定（強いと出たときだけ使う）。
//   totals    …… 鍛えた局の数・回の数・時刻・速さ。
//
// カードの値は「カードの id ＋ 中身の指紋（[CpuCardPrint]）」で持つ。指紋は学んだときのもの：カードを直したら、その値は
// 対戦で使わず、鍛える続きでも 0 から学び直す（A1-R4）。消したカードの値は、鍛える続きの並びから落ちる。
//
// 読むときは値を全部確かめる（[TrainingFileCheck]）。数でない値・幅の外の値・辻褄の合わない数があれば、ファイルごと
// 使わない（A1-R7）。壊れた・新しすぎる版のファイルも使わず、上書きもしない（「忘れる」で消すまで残す）。
// ===========================================================================

/** 学んだカード1種の値（ライフのポイント）。[print] は学んだときのカードの指紋。 */
@Serializable
data class TrainedCard(val id: String, val print: String, val field: Double = 0.0, val hand: Double = 0.0)

/**
 * 鍛えた CPU（対戦で使うもの）。[weights] は既定から変えた重み（名前は [WeightSpace]）、[cards] はカードの値、[games] は
 * それまでに鍛えた局の数。
 */
@Serializable
data class TrainedModel(
    val weights: Map<String, Double> = emptyMap(),
    val cards: List<TrainedCard> = emptyList(),
    val games: Int = 0
) {
    /** 何も学んでいない（学ぶ前の CPU と同じ手）。 */
    val isEmpty: Boolean get() = weights.isEmpty() && cards.none { it.field != 0.0 || it.hand != 0.0 }

    /** 中身の指紋（重みとカードの値だけから。[games] は入れない）。確かめの数がどの CPU のものかを結ぶ。 */
    val key: String by lazy {
        val sb = StringBuilder()
        for ((k, v) in weights.entries.sortedBy { it.key }) sb.append(k).append('=').append(v.toBits()).append(';')
        for (c in cards.sortedBy { it.id }) {
            if (c.field == 0.0 && c.hand == 0.0) continue
            sb.append(c.id).append('/').append(c.print).append('=').append(c.field.toBits()).append(',').append(c.hand.toBits()).append(';')
        }
        var h = -0x340d631b7bdddcdbL
        for (ch in sb) h = (h xor ch.code.toLong()) * 0x100000001b3L
        java.lang.Long.toHexString(h)
    }

    /**
     * [library] の対戦で使う調整値と、使えなかったカードの数。カードの値は、いまのライブラリにある同じ id のカードの指紋が
     * 合うものだけ（直した・消したカードの値は使わない）。読みの深さは OFF、知ってよいことは K0（深さは別の段で上に載せる）。
     */
    fun tuningFor(library: Library): Pair<CpuTuning, Int> {
        val byId = library.cards.associateBy { it.id }
        val values = HashMap<String, CpuCardValue>()
        var dropped = 0
        for (c in cards) {
            if (c.field == 0.0 && c.hand == 0.0) continue
            val def = byId[c.id]
            if (def == null || def.isToken || CpuCardPrint.of(def) != c.print) {
                dropped++
                continue
            }
            values[c.id] = CpuCardValue(c.field, c.hand)
        }
        val w = WeightSpace.apply(CpuWeights(), weights)
        return CpuTuning(weights = w, cards = values) to dropped
    }

    companion object {
        val EMPTY = TrainedModel()
    }
}

/** 確かめの済んだ CPU。[depth] は確かめを打った読みの深さの名前（[DepthNames]）。[checkedAt] は最後に確かめた時刻（ミリ秒）。 */
@Serializable
data class CheckedModel(
    val model: TrainedModel,
    val depth: String = DepthNames.OFF,
    val tally: CheckTally = CheckTally(),
    /** 保存したときの判定（読むときに数から計算し直し、合わなければ壊れたファイルとみなす）。 */
    val verdict: CheckVerdict? = null,
    val checkedAt: Long = 0
)

/** プレイヤーの「鍛えた CPU を使う／使わない」。[model] はそのとき使っていた CPU の指紋（別の CPU に替わったら、既定に戻る）。 */
@Serializable
data class UseChoice(val on: Boolean, val model: String)

/** 鍛えた数のまとめ。時刻はミリ秒（端末の時計）。速さは最後の回の、鍛える局（確かめを除く）の 1 分あたりの数。 */
@Serializable
data class TrainingTotals(
    val games: Int = 0,
    val checkGames: Int = 0,
    val voidGames: Int = 0,
    val sessions: Int = 0,
    val firstAt: Long = 0,
    val lastAt: Long = 0,
    val gamesPerMinute: Double = 0.0,
    val workers: Int = 0
)

/** 鍛える途中の、確かめの途中（王者を替える前の確かめ）。相手は [opponents] の番号（[Opp]）。 */
@Serializable
data class GateSnapshot(
    val candidate: List<Double>,
    val opponents: List<Int>,
    /** 打ち終えた局の数（先頭から順に。並びの途中の局は数えない）。 */
    val played: Int = 0,
    /** 相手ごとの、点の和（勝ち 1、引き分け・決着なし 0.5）と、無効でなかった局の数。 */
    val points: List<Double> = emptyList(),
    val counted: List<Int> = emptyList(),
    val voids: Int = 0
) {
    object Opp {
        const val UNTRAINED = -1
        const val CHAMPION = 0
        /** 1 以上は、リーグの (n − 1) 番。 */
    }
}

/** 鍛える途中で動かすカードの1枚（id と、並びに入れたときの指紋）。 */
@Serializable
data class TrainedSlot(val id: String, val print: String)

/**
 * 鍛える途中（[TrainingCore] の状態）。値の並び x は、重み [weights]（名前の順）に「既定値 ＋ 幅 × x」、続いてカード [cards] ごとに
 * 場の値・手札の値（[TrainingCore.CARD_SCALE] × x のライフ）。どの x も ±[TrainingCore.X_LIMIT]。
 */
@Serializable
data class TrainerSnapshot(
    val settings: TrainingSettings,
    val weights: List<String>,
    val cards: List<TrainedSlot>,
    val current: List<Double>,
    val champion: List<Double>,
    val league: List<List<Double>> = emptyList(),
    /** SPSA の組（2局）の数。 */
    val iteration: Int = 0,
    /** 鍛えた局の数（SPSA と王者の確かめ。無効の局も入る）。 */
    val games: Int = 0,
    val gate: GateSnapshot? = null,
    /** これまでに始めた王者の確かめの数（確かめの種に使う）。 */
    val gates: Int = 0,
    val accepted: Int = 0,
    val rejected: Int = 0,
    val leagueMark: Int = 0,
    val voidGames: Int = 0
)

/**
 * 鍛え方の決めごと（[version] はこの組の版）。アプリの版で値を変えても、学んだことは捨てない（[TrainingCore] が読み替える：A1-R3）。
 * SPSA の組 [batchPairs] 個を、同じ値の並びから同時に打つ（鍛える人手が何人でも同じ結果になるように、組の数は人手の数で
 * 変えない）。[gateEvery] 組ごとに王者を確かめ、相手ごとに [gateGames] 局打つ（a1・a2 と同じ 40 組・24 局）。
 * 8 組（16 局）にしたのは、重いライブラリでは1局の長さのばらつきが大きく（burn：12 局のうち 1 局が 12 秒、半分は 0.2 秒以下）、
 * 組がそろうのを待つ間に人手が遊ぶため：組が大きいほど待ちが減る。
 */
@Serializable
data class TrainingSettings(
    val version: Int = 1,
    val seed: Long = 1,
    val batchPairs: Int = 8,
    val gateEvery: Int = 40,
    val gateGames: Int = 24,
    val gateMin: Double = 0.45,
    val spsaA: Double = 0.6,
    val spsaC: Double = 1.0,
    val leagueEvery: Int = 100,
    val leagueSize: Int = 4,
    val maxTurns: Int = SelfPlayDuel.DEFAULT_MAX_TURNS,
    val learnWeights: Boolean = true,
    val learnCards: Boolean = true
) {
    fun isSane(): Boolean = version in 1..1000 && batchPairs in 1..64 && gateEvery in 1..10_000 && gateGames in 2..1000 &&
        gateGames % 2 == 0 && gateMin in 0.0..1.0 && spsaA.isFinite() && spsaA > 0 && spsaA <= 100 && spsaC.isFinite() &&
        spsaC > 0 && spsaC <= 6 && leagueEvery in 1..100_000 && leagueSize in 0..16 && maxTurns in 4..1000

    companion object {
        /** 製品の決めごと（a1・a2 で測った方法：重みとカードの値、相手ごと 24 局の確かめ、リーグ）。 */
        val PRODUCT = TrainingSettings()
    }
}

/** cpu-training.json の中身。 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class CpuTrainingFile(
    /** ファイルの種類（いつも書く：ほかの JSON を取り違えて読まないように）。 */
    @kotlinx.serialization.EncodeDefault val kind: String = KIND,
    /** 保存の形の版（いつも書く）。 */
    @kotlinx.serialization.EncodeDefault val format: Int = FORMAT,
    val trainer: TrainerSnapshot? = null,
    val play: CheckedModel? = null,
    val candidate: CheckedModel? = null,
    val use: UseChoice? = null,
    val totals: TrainingTotals = TrainingTotals(),
    /** 次の確かめの組の番号（確かめの種。増えるだけで、同じ種は二度使わない）。 */
    val nextCheckGroup: Long = 0
) {
    /** 対戦で鍛えた CPU を使うか（プレイヤーが選んでいればそれ、選んでいなければ「強い」と出たときだけ）。 */
    val useTrained: Boolean
        get() {
            val p = play ?: return false
            if (p.model.isEmpty) return false
            val choice = use?.takeIf { it.model == p.model.key }
            return choice?.on ?: (p.verdict == CheckVerdict.STRONGER)
        }

    companion object {
        const val KIND = "cardforge.cpu-training"
        const val FORMAT = 1
        const val FILE_NAME = "cpu-training.json"

        /** これより大きいファイルは読まない（ふつうは 10〜40 KB）。 */
        const val MAX_BYTES = 2_000_000

        internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun encode(file: CpuTrainingFile): String = json.encodeToString(serializer(), file)
    }
}

/** 読みの深さの保存の名前。 */
object DepthNames {
    const val OFF = "OFF"
    const val BATTLE = "BATTLE"
    const val LIGHT = "LIGHT"
    const val STRONG = "STRONG"
    const val OTHER = "OTHER"

    fun of(depth: CpuDepth): String = when (depth) {
        CpuDepth.OFF -> OFF
        CpuDepth.BATTLE -> BATTLE
        CpuDepth.LIGHT -> LIGHT
        CpuDepth.STRONG -> STRONG
        else -> if (depth.plies == 0) OFF else OTHER
    }

    fun depth(name: String): CpuDepth? = when (name) {
        OFF -> CpuDepth.OFF
        BATTLE -> CpuDepth.BATTLE
        LIGHT -> CpuDepth.LIGHT
        STRONG -> CpuDepth.STRONG
        else -> null
    }
}

/** 読んだファイルの確かめ。どれか1つでも外れれば、ファイルごと使わない。 */
internal object TrainingFileCheck {
    private const val MAX_CARDS = 5_000
    private const val MAX_ID = 200
    private const val MAX_PRINT = 64
    private const val EPS = 1e-9

    /** 外れたところの説明（開発者向け）。null なら使ってよい。 */
    fun problem(f: CpuTrainingFile): String? {
        if (f.kind != CpuTrainingFile.KIND) return "kind ${f.kind.take(40)}"
        if (f.format < 1) return "format ${f.format}"
        if (f.nextCheckGroup < 0) return "nextCheckGroup"
        f.trainer?.let { t -> trainer(t)?.let { return "trainer: $it" } }
        f.play?.let { c -> checked(c)?.let { return "play: $it" } }
        f.candidate?.let { c -> checked(c)?.let { return "candidate: $it" } }
        f.use?.let { if (it.model.length > MAX_PRINT) return "use" }
        val t = f.totals
        if (t.games < 0 || t.checkGames < 0 || t.voidGames < 0 || t.sessions < 0 || t.firstAt < 0 || t.lastAt < 0 || t.workers < 0) return "totals"
        if (!t.gamesPerMinute.isFinite() || t.gamesPerMinute < 0 || t.gamesPerMinute > 1e6) return "totals speed"
        return null
    }

    fun model(m: TrainedModel): String? {
        if (m.games < 0) return "games"
        for ((name, v) in m.weights) {
            if (!v.isFinite()) return "weight $name"
            val d = WeightSpace.byName(name) ?: continue
            val base = d.get(CpuWeights())
            if (abs(v - base) > TrainingCore.X_LIMIT * d.scale * (1 + EPS) + EPS) return "weight $name out of range"
        }
        if (m.cards.size > MAX_CARDS) return "too many cards"
        val limit = TrainingCore.X_LIMIT * TrainingCore.CARD_SCALE * (1 + EPS)
        val ids = HashSet<String>()
        for (c in m.cards) {
            if (c.id.isEmpty() || c.id.length > MAX_ID || c.print.length > MAX_PRINT) return "card id"
            if (!ids.add(c.id)) return "card twice"
            if (!c.field.isFinite() || !c.hand.isFinite() || abs(c.field) > limit || abs(c.hand) > limit) return "card value ${c.id.take(40)}"
        }
        return null
    }

    private fun checked(c: CheckedModel): String? {
        model(c.model)?.let { return it }
        if (c.depth.length > 16) return "depth"
        if (!c.tally.isConsistent()) return "tally"
        if (c.checkedAt < 0) return "checkedAt"
        if (c.verdict != c.tally.verdict()) return "verdict does not follow from the tally"
        return null
    }

    private fun vector(x: List<Double>, size: Int): Boolean =
        x.size == size && x.all { it.isFinite() && abs(it) <= TrainingCore.X_LIMIT + EPS }

    private fun trainer(t: TrainerSnapshot): String? {
        if (!t.settings.isSane()) return "settings"
        if (t.weights.size > 200 || t.weights.toSet().size != t.weights.size) return "weight names"
        if (t.cards.size > MAX_CARDS) return "too many cards"
        val ids = HashSet<String>()
        for (s in t.cards) {
            if (s.id.isEmpty() || s.id.length > MAX_ID || s.print.length > MAX_PRINT) return "card id"
            if (!ids.add(s.id)) return "card twice"
        }
        val size = t.weights.size + 2 * t.cards.size
        if (!vector(t.current, size) || !vector(t.champion, size)) return "vectors"
        if (t.league.size > 16 || t.league.any { !vector(it, size) }) return "league"
        if (t.iteration < 0 || t.games < 0 || t.gates < 0 || t.accepted < 0 || t.rejected < 0 || t.leagueMark < 0 || t.voidGames < 0) return "counts"
        if (t.leagueMark > t.games || t.voidGames > t.games) return "counts"
        t.gate?.let { g ->
            if (!vector(g.candidate, size)) return "gate candidate"
            if (g.opponents.isEmpty() || g.opponents.size > 17) return "gate opponents"
            if (g.opponents.any { it < GateSnapshot.Opp.UNTRAINED || it > t.league.size }) return "gate opponent"
            val total = t.settings.gateGames * g.opponents.size
            if (g.played < 0 || g.played > total || g.voids < 0 || g.voids > g.played) return "gate counts"
            if (g.points.size > g.opponents.size || g.counted.size > g.opponents.size) return "gate points"
            if (g.points.any { !it.isFinite() || it < 0 || it > t.settings.gateGames }) return "gate points"
            if (g.counted.any { it < 0 || it > t.settings.gateGames }) return "gate points"
        }
        return null
    }
}
