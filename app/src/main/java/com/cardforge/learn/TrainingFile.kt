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
// ライブラリ・設定とは別のファイル。版は [CpuTrainingFile.FORMAT]（いまは 2。版 1 は読み替えて読む）。中身：
//   trainer   …… 鍛えている途中（SPSA の値の並び・王者・リーグ・確かめの途中）。次の回はここから続ける。
//   play      …… 対戦で使う、確かめの済んだ CPU（学んだ重み・カードの値）と、その確かめの数（深さごとの池）。
//   candidate …… play より新しい王者で、まだ play に代われない（確かめ中か、差が見えない）もの。
//   use       …… 「鍛えた CPU を使う」をプレイヤーが選んだか（どの CPU について選んだか、と組で）。無ければ既定（強いと出たときだけ使う）。
//   totals    …… 鍛えた局の数・回の数・時刻・速さ。
//   looks     …… これまでに出した判定の数（どの CPU・どの深さでも通しで。判定の α を決める：TrainingStats.kt の頭）。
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

/**
 * 確かめの済んだ CPU。[depth] は最後に確かめた読みの深さの名前（[DepthNames]）、[tally] はその深さで足した確かめ（池）、
 * [verdict] はその判定。[checkedAt] は最後に確かめた時刻（ミリ秒）。同じ CPU をほかの深さで確かめた池は [otherDepths]
 * （深さの名前ごと。判定はその数の [CheckTally.verdict]）：設定の深さを替えて確かめても、前の深さの池は捨てない。
 */
@Serializable
data class CheckedModel(
    val model: TrainedModel,
    val depth: String = DepthNames.OFF,
    val tally: CheckTally = CheckTally(),
    /** 保存したときの判定（読むときに数から計算し直し、合わなければ壊れたファイルとみなす）。 */
    val verdict: CheckVerdict? = null,
    val checkedAt: Long = 0,
    val otherDepths: Map<String, CheckTally> = emptyMap()
) {
    /** 深さ [depthName] の池（無ければ null）。 */
    fun poolAt(depthName: String): CheckTally? = if (depthName == depth) tally else otherDepths[depthName]

    /** この CPU の、どの深さの池も（判定の番号を確かめるため）。 */
    val pools: List<CheckTally> get() = listOf(tally) + otherDepths.values
}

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
    val nextCheckGroup: Long = 0,
    /**
     * このファイルがこれまでに出した判定の数（どの CPU・どの深さの判定も通しで数える。減らない）。次の判定は looks + 1 番目で、
     * α = 0.05 / (k (k+1))（TrainingStats.kt の頭）。版 2 から。
     */
    val looks: Int = 0
) {
    /** 対戦で鍛えた CPU を使うか（プレイヤーが選んでいればそれ、選んでいなければ「強い」と出たときだけ）。 */
    val useTrained: Boolean
        get() {
            val p = play ?: return false
            if (p.model.isEmpty) return false
            val choice = use?.takeIf { it.model == p.model.key }
            return choice?.on ?: (p.verdict == CheckVerdict.STRONGER)
        }

    /** [model] の確かめ（使っている CPU か、確かめ中の王者。無ければ null）。 */
    fun checkedOf(model: TrainedModel): CheckedModel? = listOfNotNull(play, candidate).firstOrNull { it.model.key == model.key }

    /** [model] を深さ [depthName] で確かめた池（無ければ null）。 */
    fun poolOf(model: TrainedModel, depthName: String): CheckTally? = checkedOf(model)?.poolAt(depthName)

    /**
     * 時間いっぱいまで打った確かめ [tally]（王者 [champion]・深さ [depthName]）を記録したファイル。同じ CPU・同じ深さの池に足し、
     * 判定できる数なら、ファイルの通しの番号 [looks] + 1 番目の判定として α を決めて判定する（TrainingStats.kt の頭）。
     * ほかの深さの池は残す。対戦で使う CPU（[play]）は、新しく確かめた CPU に替える。ただし使っている CPU が「強い」と出ていて、
     * 新しい王者がまだそう出ていなければ替えず、新しい王者は [candidate] に置く（A1-R5）。
     */
    internal fun withCheck(champion: TrainedModel, depthName: String, tally: CheckTally, now: Long): CpuTrainingFile {
        if (tally.groups == 0) return this
        val existing = checkedOf(champion)
        val summed = (existing?.poolAt(depthName) ?: CheckTally()) + tally.copy(looks = 0)
        val look = if (summed.judgeable) looks + 1 else looks
        val pooled = if (summed.judgeable) summed.lookedAt(look) else summed
        val others = when {
            existing == null -> emptyMap()
            existing.depth == depthName -> existing.otherDepths
            else -> (existing.otherDepths - depthName) + (existing.depth to existing.tally)
        }
        val checked = CheckedModel(champion, depthName, pooled, pooled.verdict(), now, others)
        val p = play
        val next = copy(looks = look)
        return when {
            p == null || p.model.key == champion.key -> next.copy(play = checked, candidate = null)
            p.verdict == CheckVerdict.STRONGER && checked.verdict != CheckVerdict.STRONGER -> next.copy(candidate = checked)
            else -> next.copy(play = checked, candidate = null, use = null)
        }
    }

    /** 版 1 のファイルを版 2 に読み替える。版 1 では判定の番号が池ごとだったので、残っている池の判定の数を全部足して通しの数とする。 */
    internal fun upgraded(): CpuTrainingFile {
        if (format >= FORMAT) return this
        val spent = listOfNotNull(play, candidate).sumOf { c -> c.pools.sumOf { it.looks } }
        return copy(format = FORMAT, looks = maxOf(looks, spent))
    }

    companion object {
        const val KIND = "cardforge.cpu-training"

        /** 版 2：判定の番号をファイルの通しにした（[looks]）、深さごとの池（[CheckedModel.otherDepths]）。版 1 は読み替えて読む。 */
        const val FORMAT = 2
        const val FILE_NAME = "cpu-training.json"

        /** これより大きいファイルは読まない（ふつうは 10〜40 KB）。 */
        const val MAX_BYTES = 2_000_000

        internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun encode(file: CpuTrainingFile): String = json.encodeToString(serializer(), file)
    }
}

/**
 * 読みの深さの保存の名前（確かめの記録の [CheckedModel.depth]・[CheckedModel.otherDepths] の鍵）。d2 からは、確かめを打った読みの
 * 組み立ての名前（game/CpuReadingPlans.kt の [com.cardforge.game.CpuReadingPlan.name]）も入る。深く読まない読みは、どちらでも [OFF]。
 * 名前は 16 文字まで（[TrainingFileCheck]）。
 */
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
        if (f.looks < 0 || f.looks > TrainingStats.MAX_LOOKS) return "looks"
        f.trainer?.let { t -> trainer(t)?.let { return "trainer: $it" } }
        f.play?.let { c -> checked(c, f.looks)?.let { return "play: $it" } }
        f.candidate?.let { c -> checked(c, f.looks)?.let { return "candidate: $it" } }
        if (f.play != null && f.candidate != null && f.play.model.key == f.candidate.model.key) return "candidate equals play"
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

    private fun checked(c: CheckedModel, fileLooks: Int): String? {
        model(c.model)?.let { return it }
        if (c.depth.isEmpty() || c.depth.length > 16) return "depth"
        if (c.otherDepths.size > 8 || c.otherDepths.keys.any { it.isEmpty() || it.length > 16 || it == c.depth }) return "other depths"
        for (t in c.pools) {
            if (!t.isConsistent()) return "tally"
            // 判定の番号は、ファイルの通しの数を超えない（通しの数が減ったファイルは、判定を軽く使い直すことになる）。
            if (t.looks > fileLooks) return "look beyond the file's count"
        }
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
