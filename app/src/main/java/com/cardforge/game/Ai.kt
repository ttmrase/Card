package com.cardforge.game

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.PlayerRef
import com.cardforge.model.Position
import com.cardforge.model.RestrictionKind
import com.cardforge.model.SpecialSummonAction
import com.cardforge.model.ToHandAction
import com.cardforge.model.ZoneType
import com.cardforge.model.hasWork
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlin.math.ceil
import kotlin.math.max

/** [inst] を持っているプレイヤーの番号。どこにも無ければ null。 */
fun GameState.ownerIndexOf(inst: CardInstance): Int? {
    for (player in players) {
        val found = player.monsterZones.any { it === inst } ||
            player.spellTrapZones.any { it === inst } ||
            player.hand.any { it === inst } ||
            player.deck.any { it === inst } ||
            player.graveyard.any { it === inst } ||
            player.banished.any { it === inst }
        if (found) return player.index
    }
    return null
}

// ===========================================================================
// CPU の考え方（レビュー b6 の CPU-1〜CPU-12）
//
// CPU は、読みやすい決まりと、1手先読み（CpuSandbox.kt の「もしも」の盤面で試して、CpuJudge.kt の点数で比べる）で打つ。
// 探索の木は作らない。乱数も使わない（同じ盤面なら同じ手）。
//
// - メインフェイズ（1と2）：発動・通常召喚（表・セット）・表示形式の変更の候補を「もしも」で試し、点数がいちばん上がる手を
//   打つ。打つたびに盤面を見直し、上がる手が無くなるまで続ける（[AiController.playMainPhase]）。点数が下がる手・変わらない手は
//   打たない：自分のメインフェイズ1を飛ばす・ターンを終える・自分のモンスターを壊す・0ダメージの効果は、打たない。
// - 通常召喚のリリース：出すモンスターが、リリースするどのモンスターより十分に強いときだけ（[AiController.tributeWorthIt]）。
// - バトル：攻撃の見通し（previewAttack、CPU から見える分だけ）で、得になる攻撃を1つずつ選ぶ。直接攻撃できるモンスターは、
//   相手にモンスターがいても直接攻撃を比べる。
// - 問い合わせ（[AiInteraction]）：効果の対象は、その処理が選んだカードの得になるか損になるかで選ぶ（CpuEffectSense.kt）。
//   応答は、答えないと困るときだけ（致命の攻撃、強いモンスターの召喚、自分のカードを壊す発動）。「無効にする」の最後の
//   1枚は、もっと重いときのために残す。
//
// 公平さ：決めるのに使うのは、CPU の席が知ってよいことだけ（Visibility.kt の mayKnow。尋ねるのは CpuKnowledge.kt の
// CpuSight.knows：既定の K0 では mayKnow そのもの。a2 の実験の段階 K1〜K3 は画面からは選べない）。エンジンの一覧の問い合わせ
// （発動できるカード・召喚できるか・攻撃の見通し（見る人を CPU にして））と、相手の見えないカードを代わりのカードにした
// 「もしも」の盤面だけを読む。相手の手札・裏側のカード・デッキの並びは読まない（自分のデッキの並びも読まない）。
//
// 重さ：1つの判断（メインフェイズの1手、攻撃1回、問い合わせ1つ）で「もしも」を試すのは [MAX_SIMS_PER_DECISION] 回まで。
// 回数は [CpuWork] が数える（テストは時間ではなく回数で上限を確かめる）。「もしも」の中でエンジンが見積もりに使った手間
// （[CpuSandbox.work]）が [WHAT_IF_WORK_PER_DECISION] を超えたら、その判断ではもう試さない（レビュー b6 の R2-6：対戦の
// 終わりのほうでは、カードによっては1回の「もしも」に 100 ms を超える）。点数がエンジンに尋ねた手間（[CpuReadMeter]：
// 効果を与える永続効果の多い盤面では、問い合わせ1回が重い）が [SCORE_WORK_PER_DECISION] を超えたときも、その判断では
// もう試さない（レビュー b7 の RF-1）。手間も時間ではなく数で数えるので、同じ盤面なら同じ手になる。画面で打つときは、
// 「もしも」の合間と、エンジンにフェイズを進めさせる前に、画面へ順番を譲る（[AiController.decideMainMove]・breathe）。
// ===========================================================================

/** 1つの判断で「もしも」を試す回数の上限（何もしない盤面を読む1回は別）。 */
internal const val MAX_SIMS_PER_DECISION = 8

/**
 * 1つの判断で、「もしも」の中のエンジンの見積もりに使ってよい手間（[CpuSandbox.work]：スナップショットの番号の数。
 * エンジンの「もしも」1回で2つ進む）。これを超えたら、残りの手はその判断では試さない（次の判断に回る）。
 * ふつうの盤面の「もしも」は 1 回 0〜300 ほどで、この上限には届かない。
 */
internal const val WHAT_IF_WORK_PER_DECISION = 3000L

/**
 * 1つの判断で、点数（[CpuJudge.score]）がエンジンに尋ねてよい手間（[CpuReadMeter.units]：尋ねた回数 × 盤面の重さの2乗）。
 * これを超えたら、残りの手はその判断では試さない（次の判断に回る。レビュー b7 の RF-1）。
 *
 * 効果を与える永続効果が何枚もある盤面では、エンジンへの問い合わせ1回が 1 ms ほどになり、点数1回（問い合わせ 30 回ほど）と
 * 手1つの「もしも」で 60 ms ほどかかる。8手を試すと1つの判断が 0.5 秒になり、CPU の番が長くなっていた（スナップショットの番号で
 * 数える [WHAT_IF_WORK_PER_DECISION] には、この重さが出ない）。この上限で、そういう盤面では1つの判断で2〜3手まで（パソコン上で
 * 200 ms ほど）になる。ふつうの盤面（重さ 120 まで）の判断は、8手を試しても上限の半分に届かない。
 */
internal const val SCORE_WORK_PER_DECISION = 6_000_000L

/**
 * 1つの判断に使った手間：「もしも」の盤面を作った回数、エンジンへの問い合わせの回数、かかった時間（マイクロ秒）、
 * 「もしも」の中のエンジンの見積もりの手間（[CpuSandbox.work]）。
 */
internal data class CpuDecisionWork(
    val sims: Int,
    val queries: Int,
    val micros: Long,
    val whatIfWork: Long = 0,
    /** 点数がエンジンに尋ねた回数と、その重さの見積もり（[CpuReadMeter]。レビュー b7 の RF-1）。 */
    val scoreReads: Long = 0,
    val scoreUnits: Long = 0
)

/**
 * CPU が判断ごとに使った手間を数える。テストが「1つの判断でどれだけ使ったか」の上限を回数で確かめ（[perDecision]）、
 * 対戦の記録が時間を報告するのに使う。時間は数えるだけで、判断には使わない。
 */
internal class CpuWork {
    /** 判断ごとの手間。古いものから捨てる。 */
    val perDecision = ArrayDeque<CpuDecisionWork>()
    var queries = 0L
        private set
    private var simsAtStart = 0L
    private var queriesAtStart = 0L
    private var workAtStart = 0L
    private var readsAtStart = 0L
    private var unitsAtStart = 0L
    private var meter: CpuReadMeter? = null
    private var startedAt = 0L
    private var open = false

    fun query() {
        queries++
    }

    fun begin(sandbox: CpuSandbox, meter: CpuReadMeter? = null) {
        if (open) return
        open = true
        simsAtStart = sandbox.runs
        workAtStart = sandbox.work
        this.meter = meter
        readsAtStart = meter?.reads ?: 0L
        unitsAtStart = meter?.units ?: 0L
        queriesAtStart = queries
        startedAt = System.nanoTime()
    }

    fun end(sandbox: CpuSandbox) {
        if (!open) return
        open = false
        perDecision.addLast(
            CpuDecisionWork(
                (sandbox.runs - simsAtStart).toInt(), (queries - queriesAtStart).toInt(), (System.nanoTime() - startedAt) / 1000,
                sandbox.work - workAtStart,
                (meter?.reads ?: 0L) - readsAtStart,
                (meter?.units ?: 0L) - unitsAtStart
            )
        )
        while (perDecision.size > 10_000) perDecision.removeFirst()
    }
}

/**
 * 深い読み（d1）の1つの判断で使ってよい「もしも」の数（[limit]）と手間（[workLimit]）、使った数（[used]）と手間（[work]）。
 * 読みの1本ごと・読みの中の CPU の「もしも」ごとに1つ使う（[take]）。使い切ったら [exhausted]：読みの中の CPU は残りの手を
 * 打たず、その判断の深い読みは使われない（いまの CPU の手になる）。
 *
 * 手間は、読みの中で盤面の状態を読んだ回数（Compose の状態の読み1回が1。読みの中の「もしも」の中の読みも入る）。時間ではなく
 * 回数なので、同じ盤面なら同じ値になる。読みの時間のほとんどは、この読み（入れ子のスナップショットの記録をたどること）に
 * かかる（d1 の調べ：スナップショットの番号の数よりも、読みの時間とよく揃う）。
 *
 * 手間は、読みの1本の途中でも数える（[begin] から [end] まで、[read] で）。読みの中の CPU は、手を打つ前・攻撃の前・段階を
 * 進める前に [hasRoom] で確かめ、手間が上限に届いていれば、そこで打つのをやめる。だから読み1本も1つの判断も、上限を超えても、
 * エンジンの1つの処理（攻撃1回・発動1回と、その連鎖。「もしも」1回）の分しか超えない（レビュー d1 の D1-R2：数だけを数えて
 * いたので、重い盤面では読み1本が数秒になっていた）。
 *
 * [hard] なら（ターンの山場の読み：[CpuTurning]）、エンジンの1つの処理の途中でも止める：状態の読みが上限を1回でも超えたら、
 * その場で [DeepBudgetSpent] を投げて読み1本ごと打ち切る（[AiController] の rollout が受け止め、その写しを捨てて、その判断は
 * いまの CPU の手にする）。重い盤面では、1つの処理が上限の何倍もの読みになっていた（t1 のレビューの T1-R3：上限 20 万回で
 * 1ターン 113 万回）。決めた設定の深い読み（[CpuDepth.LIGHT]・[CpuDepth.BATTLE] など）は、いままでどおり柔らかい上限。
 */
internal class DeepBudget(val limit: Int, val workLimit: Long = Long.MAX_VALUE, val hard: Boolean = false) {
    var used = 0
        private set
    var exhausted = false
        private set

    /** 終わった読みの手間（状態を読んだ回数）。 */
    var work = 0L
        private set

    /** いま読んでいる読みの、ここまでの手間。 */
    private var live = 0L

    /** 読み1本を始める。 */
    fun begin() {
        live = 0L
    }

    /** 読みの中で、状態を1回読んだ（写しのスナップショットの読みの見張りが呼ぶ）。[hard] なら、上限を超えたところで打ち切る。 */
    fun read() {
        live++
        if (hard && work + live > workLimit) {
            exhausted = true
            throw DeepBudgetSpent
        }
    }

    /** 読み1本を終える（その読みの手間を足す）。その読みの手間を返す。 */
    fun end(): Long {
        val n = live
        work += n
        live = 0L
        return n
    }

    /** これまでの手間（いま読んでいる読みの、ここまでの分も）。 */
    fun spentNow(): Long = work + live

    /** 1つ使う。もう無ければ（数か手間が上限に届いていれば）false（[exhausted] になる）。 */
    fun take(): Boolean {
        if (used >= limit || spentNow() >= workLimit) {
            exhausted = true
            return false
        }
        used++
        return true
    }

    /** まだ打ってよいか（手間が上限に届いていないか）。届いていれば false（[exhausted] になる）。 */
    fun hasRoom(): Boolean {
        if (exhausted) return false
        if (spentNow() >= workLimit) exhausted = true
        return !exhausted
    }
}

/**
 * 固い上限の読み（[DeepBudget.hard]）が上限に届いた知らせ。読み1本（[AiController] の rollout）の中でだけ投げ、そこで受け止める。
 * Error にしてあるのは、写しの中の「例外ならその手は試せなかった」（CpuSandbox：Exception を受け止めて続ける）に掛からず、
 * 読み1本の外の写しまで、どの段の写しも片付けながら（finally）戻るため。中身は無い（積み上げの記録も作らない）。
 */
internal object DeepBudgetSpent : Error("deep reading budget spent", null, false, false)

/** 深い読み（d1）の記録：深く読んだ判断、読みの本数、1手先読みと違う手にした数、読みが使えなかった数（上限・例外）、時間。 */
internal class CpuDeepStats {
    var decisions = 0L
    var rollouts = 0L
    var switched = 0L
    var exhausted = 0L
    var failed = 0L
    var sims = 0L
    var work = 0L
    var nanos = 0L
    var slowestRolloutNanos = 0L
    /** 深く読んだ判断ごとの「もしも」の数と手間（古いものから捨てる）。 */
    val simsPerDecision = ArrayDeque<Int>()
    val workPerDecision = ArrayDeque<Long>()

    /** 調べもの用（判断には使わない）：深く読んだ判断ごとの [時間 ns, もしも, 手間, 盤面の重さ, 読みの本数]。null なら残さない。 */
    var samples: MutableList<LongArray>? = null

    /** 調べもの用（判断には使わない）：読み1本ごとの [時間 ns, スナップショットの番号の数, 上限に届いたか 0/1, 手間（読んだ回数）]。null なら残さない。 */
    var rolloutSamples: MutableList<LongArray>? = null

    /** いちばん重かった読み1本の手間（状態を読んだ回数。計測用）。 */
    var heaviestRolloutWork = 0L

    fun record(budget: DeepBudget) {
        sims += budget.used
        work += budget.work
        simsPerDecision.addLast(budget.used)
        workPerDecision.addLast(budget.work)
        while (simsPerDecision.size > 10_000) simsPerDecision.removeFirst()
        while (workPerDecision.size > 10_000) workPerDecision.removeFirst()
    }
}

/** 写しの中で、「発動する内容を選択」にこの答えを返す（そのカードのその選択肢を試すため）。 */
internal class ForcedEffect(val card: CardInstance, val label: String)

/**
 * 写しの中で [card] を発動したときに聞かれた「発動する内容を選択」の選択肢（[options]）と、答えた選択肢（[picked]）。
 * メインフェイズの判断（[AiController.decideMainMove]）が、選択肢ごとの手を作るために読む（レビュー b7 の E）。
 */
internal class EffectChoiceLog(val card: CardInstance) {
    var options: List<String> = emptyList()
    var picked: String? = null
}

/**
 * CPU のターンの手（[AiController]）が、これから本物の盤面で発動するカードについて決めた「発動する内容を選択」の答え。
 * 本物の答え手（[AiInteraction]。画面のコントローラが別に作る）は、同じ盤面（[GameState]）の分をここから読む
 * （レビュー b7 の E：本物の発動の途中で、選択肢ごとの「もしも」を、手間の上限も画面への譲りも無く試していた）。
 */
internal object CpuIntents {
    private val pending = java.util.WeakHashMap<GameState, ForcedEffect>()

    /** [state] の盤面で [effect] を決めた答えとして、[block]（本物の発動）を打つ。 */
    suspend fun <T> with(state: GameState, effect: ForcedEffect?, block: suspend () -> T): T {
        if (effect == null) return block()
        synchronized(pending) { pending[state] = effect }
        try {
            return block()
        } finally {
            synchronized(pending) { if (pending[state] === effect) pending.remove(state) }
        }
    }

    /** [state] の盤面で、[card] の「発動する内容を選択」に決めてある答え。1度読んだら消える。 */
    fun take(state: GameState, card: CardInstance): String? = synchronized(pending) {
        val effect = pending[state]?.takeIf { it.card === card } ?: return null
        pending.remove(state)
        effect.label
    }
}

/**
 * AI 側の選択を自動で行う [Interaction]。
 *
 * カードを選ぶ問い合わせでは、その処理が選んだカードの得になるか（特殊召喚・サーチ・攻撃力アップ・耐性）、損になるか
 * （破壊・除外・バウンス・攻撃力ダウン・攻撃封じ）を読み（CpuEffectSense）、得なら自分のいちばん良いカードを、損なら相手の
 * いちばん良いカードを選ぶ。「〜まで」は得になる分だけ選ぶ。どちらとも言えない処理では、これまでどおり
 * 「自分のカードなら弱いもの、相手のカードなら強いもの」を1枚以上選ぶ。
 */
class AiInteraction internal constructor(
    private val state: GameState,
    private val aiIndex: Int,
    /** 「もしも」の盤面の中で答えているか。中では、さらに「もしも」は作らない。 */
    private val nested: Boolean,
    /** 写しの中で、決めた選択肢を答える「発動する内容を選択」。 */
    private val forced: ForcedEffect?,
    /** 写しの中で、このカードの「発動する内容を選択」を聞かれたら、選択肢と答えを残す。 */
    private val choices: EffectChoiceLog? = null,
    /** 重み・判断の境目と学んだカードの値（a1）。既定はいまの定数そのまま。 */
    private val tuning: CpuTuning = CpuTuning.NEUTRAL,
    /**
     * 答えを決める読み（点数・「もしも」）をどの糸で動かすか（CpuThinker.kt）。既定は呼んだ糸のまま。答えを返すのは、
     * どちらでもエンジンが尋ねた糸。「もしも」の盤面の中で作る答え手は、いつも既定のまま。
     */
    private val thinker: CpuThinker = CpuThinker.INLINE
) : Interaction {

    constructor(state: GameState, aiIndex: Int) : this(state, aiIndex, false, null)

    /** 調整値（a1：学んだこと）を使う CPU。[tuning] が [CpuTuning.NEUTRAL] なら、上の作り方と同じ。 */
    constructor(state: GameState, aiIndex: Int, tuning: CpuTuning) : this(state, aiIndex, false, null, null, tuning)

    /** 調整値を使い、答えを決める読みを [thinker] の糸で動かす CPU（画面のデュエル）。手は上の作り方と同じ。 */
    constructor(state: GameState, aiIndex: Int, tuning: CpuTuning, thinker: CpuThinker) :
        this(state, aiIndex, false, null, null, tuning, thinker)

    init {
        CpuSight.register(state, aiIndex, tuning.knowledge)
    }

    /** 読むための「もしも」の盤面（攻撃力の読み・「発動する内容を選択」の試し）。 */
    internal val sandbox = CpuSandbox(state, aiIndex)

    /** 問い合わせごとの手間。 */
    internal val work = CpuWork()

    private val me: PlayerState get() = state.players[aiIndex]

    /**
     * ほかの席の問い合わせに答えるとき（テストが1つの答え手を両方の席に渡すとき）は、その席の目で答える。
     * CPU の席の得を、ほかの席の答えに使わない。
     */
    private val otherSeats = HashMap<Int, AiInteraction>()

    private fun seatOf(playerIndex: Int): AiInteraction? =
        if (playerIndex == aiIndex || playerIndex !in state.players.indices) null
        else otherSeats.getOrPut(playerIndex) { AiInteraction(state, playerIndex, nested, forced) }

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    /**
     * 説明付きの選択。[PromptInfo.hiddenCandidates] のカード（AI からは中身が見えない、相手の裏側のカードや手札）は、
     * 攻撃力・守備力を見ずに並べる（どれも同じ値とみなし、並んでいる順のまま）。本当の値で選ぶと、相手の裏側のカードや
     * 手札のうち、いちばん強いものだけをいつも狙えてしまう（人には見えないものを AI だけが見ている）。
     */
    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo
    ): List<CardInstance> {
        seatOf(playerIndex)?.let { return it.chooseCards(playerIndex, prompt, candidates, min, max, info) }
        if (!nested) CpuSight.observe(state, aiIndex)
        if (candidates.isEmpty()) return emptyList()
        // 読みは [thinker] の糸で（既定は、この糸のまま）。答えを返すのはこの糸。
        return thinker.think(state) { pickCards(prompt, candidates, min, max, info) }
    }

    /** [chooseCards] の読み：選ぶカード。盤面は変えない。 */
    private fun pickCards(prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
        work.begin(sandbox)
        try {
            val most = max.coerceAtLeast(0).coerceAtMost(candidates.size)
            val least = min.coerceIn(0, most)
            return when (info.purpose) {
                PromptPurpose.RESPONSE -> respond(candidates, info)
                PromptPurpose.PHASE_ACTIVATION -> phaseActivation(candidates)
                // 払う・捨てる・リリースするのは、自分のいちばん値の小さいカードから。
                PromptPurpose.TRIBUTE, PromptPurpose.HAND_LIMIT -> cheapestFirst(candidates, info).take(least)
                // コストは「やめる」にならないよう、少なくとも1枚は選ぶ（空は「やめる」になることがある）。
                PromptPurpose.COST -> cheapestFirst(candidates, info).take(max(least, 1).coerceAtMost(most))
                else -> byAim(prompt, candidates, least, most, info)
            }
        } finally {
            work.end(sandbox)
        }
    }

    /** CPU から見た値（見えないカードは決まった値）。 */
    private fun worth(card: CardInstance, info: PromptInfo): Double =
        if (tuning.noCards || CpuSight.hides(state, card, aiIndex, info)) CpuEffectSense.cardWorth(card, state, aiIndex, CpuSight.hides(state, card, aiIndex, info))
        else CpuEffectSense.cardWorth(card, state, aiIndex) + learnedWorth(card)

    /** 学んだカードの値（a1）：手札にあれば手札の値、ほかは場の値。知ってはいけないカードは 0（[CpuTuning.fieldValue]）。 */
    private fun learnedWorth(card: CardInstance): Double =
        if (state.locationOf(card)?.zone == com.cardforge.model.ZoneType.HAND) tuning.handValue(card, state, aiIndex)
        else tuning.fieldValue(card, state, aiIndex)

    /**
     * 手放すカードを選ぶときの、自分のカードの値。手札のカードは、手札に残しておく値（[CpuHandRules.keepWorth]：出せない
     * 上級モンスターは安く、相手のターンに手札から使う魔法は高い。レビュー b7 の D）。
     */
    private fun keepWorth(card: CardInstance, info: PromptInfo): Double =
        if (state.locationOf(card)?.zone == com.cardforge.model.ZoneType.HAND) CpuHandRules.keepWorth(card, state, aiIndex)
        else worth(card, info)

    private fun mine(card: CardInstance): Boolean = state.ownerIndexOf(card) == aiIndex

    /** 自分のカードは値の小さいものから。相手のカードはその後ろ（値の大きいものから）。 */
    private fun cheapestFirst(candidates: List<CardInstance>, info: PromptInfo): List<CardInstance> =
        candidates.sortedWith(compareBy<CardInstance> { !mine(it) }.thenBy { if (mine(it)) keepWorth(it, info) else -worth(it, info) })

    /**
     * 効果の対象などの選択（CPU-1・CPU-10）。選ぶことが CPU の得になる度合い（[benefit]）の大きい順に並べ、
     * 得になるカードを「〜まで」の数だけ選ぶ（最低の数には足りない分を、損の少ないものから足す）。
     * どちらとも言えない処理なら、これまでどおり（自分は弱いもの・相手は強いもの、1枚以上）。
     */
    private fun byAim(
        prompt: String,
        candidates: List<CardInstance>,
        least: Int,
        most: Int,
        info: PromptInfo
    ): List<CardInstance> {
        // 何の処理かは、エンジンが添えた手順（[PromptInfo.action]）と効果のカード（[PromptInfo.source]）で読む。無ければ
        // 問い合わせの文と、画面に出すカード・発動中のカードで読む（儀式召喚の2つの問い合わせは、手順が同じなので文で読む）。
        val action = info.action
        val source = info.source ?: info.subject ?: state.activating.lastOrNull()
        val summoning = action is SpecialSummonAction || prompt.startsWith(CpuEffectSense.PROMPT_SPECIAL_SUMMON)
        val toOpponent = when (action) {
            is SpecialSummonAction -> action.controller == PlayerRef.OPPONENT
            null -> summoning && CpuEffectSense.summonsToOpponent(source)
            else -> false
        }
        val toHand = action is ToHandAction || (action == null && prompt.startsWith(CpuEffectSense.PROMPT_TO_HAND))
        fun benefit(card: CardInstance): Double? {
            var value = worth(card, info)
            // 手札に加えるモンスターは、すぐ出せるものほど役に立つ。リリースが足りない上級モンスターは値を下げる
            // （出せないまま手札に残ると、場が空のまま攻められる）。
            if (toHand && mine(card) && card.card.kind == CardKind.MONSTER &&
                card.card.tributesRequired > me.monsters.size
            ) value *= 0.4
            return when (CpuEffectSense.aimOf(prompt, source, card, state, action)) {
                // 特殊召喚は、出す先（ふつうは自分）の得。ほかは、そのカードの持ち主の得。
                CpuEffectSense.Aim.HELP -> {
                    val forMe = if (summoning) !toOpponent else mine(card)
                    if (forMe) value else -value
                }
                CpuEffectSense.Aim.HARM -> if (mine(card)) -value else value
                CpuEffectSense.Aim.NEUTRAL -> null
            }
        }
        val benefits = candidates.map { benefit(it) }
        if (benefits.all { it == null }) {
            // 処理の向きが分からない。これまでどおり：相手のカードは強いものから、自分のカードは弱いものから、1枚以上。
            val ranked = candidates.sortedByDescending { card ->
                val value = worth(card, info)
                if (mine(card)) -value else value + 100_000
            }
            val take = if (least > 0) least else 1
            return ranked.take(take.coerceAtMost(most.coerceAtLeast(1)))
        }
        val ranked = candidates.indices.sortedByDescending { benefits[it] ?: 0.0 }.map { candidates[it] }
        val good = benefits.count { (it ?: 0.0) > 0.0 }
        return ranked.take(good.coerceIn(least, most))
    }

    // -----------------------------------------------------------------------
    // 応答（CPU-2）
    // -----------------------------------------------------------------------

    /**
     * 相手の行動に答えるか。ふだんは答えない。答えないと困るとき（[threatOf] が重いとき）だけ答える：
     * 「無効にする」カードは、重さが [NEGATE_AT] 以上（そのカードが最後の1枚なら [LAST_NEGATE_AT] 以上）のとき。ただし、
     * このターンの相手の見えている攻め手だけで自分のライフが尽きるとき（[inDanger]）は、致命の行動のために残す。
     * ほかの効果は、その効果の値が [OTHER_RESPONSE_AT] 以上で、答える相手の行動に重さがあるとき。
     */
    private fun respond(candidates: List<CardInstance>, info: PromptInfo): List<CardInstance> {
        val trigger = info.trigger ?: return emptyList()
        val threat = threatOf(trigger)
        if (threat <= 0.0) return emptyList()
        val negators = (me.spellsAndTraps + me.hand).count { CpuEffectSense.negates(it) }
        val keepForLethal = threat < CpuEffectSense.DECISIVE && inDanger()
        val best = candidates.map { card ->
            card to if (CpuEffectSense.negates(card)) {
                val need = if (negators <= 1) tuning.weights.lastNegateAt else tuning.weights.negateAt
                if (threat >= need && !keepForLethal) threat else 0.0
            } else {
                val effect = card.card.effect
                val value = effect?.clauses?.indices?.maxOfOrNull {
                    CpuEffectSense.clauseValue(effect, it, aiIndex, aiIndex, state)
                } ?: 0.0
                if (value >= tuning.weights.otherResponseAt) value else 0.0
            }
        }.filter { it.second > 0.0 }.maxByOrNull { it.second }
        return best?.let { listOf(it.first) } ?: emptyList()
    }

    /**
     * 相手のターンで、自分の場にモンスターがおらず、相手の見えている攻撃表示のまだ攻撃していないモンスターだけで、
     * このターンに自分のライフが尽きるか。そうなら「無効にする」は、その攻撃のために残す。
     */
    private fun inDanger(): Boolean {
        if (state.turnPlayerIndex == aiIndex || me.hasMonsters) return false
        if (state.phase != Phase.DRAW && state.phase != Phase.MAIN1 && state.phase != Phase.BATTLE) return false
        val reach = state.players[1 - aiIndex].monsters
            .filter { !it.faceDown && it.position == Position.ATTACK && !it.hasAttacked }
            .sumOf { it.atkValue }
        return reach >= me.life
    }

    /**
     * 相手の行動を通したときの、CPU の損の重さ（ライフ1ポイントを1とする。致命なら [CpuEffectSense.DECISIVE]）。
     * 読むのは見えているものだけ：発動中のカードの文（公開中）、召喚された表のモンスター、攻撃するモンスターの攻撃力。
     */
    private fun threatOf(trigger: PromptTrigger): Double {
        val card = trigger.card ?: return 0.0
        val actor = trigger.playerIndex
        return when (trigger.kind) {
            PromptTriggerKind.ACTIVATION -> {
                val effect = card.card.effect ?: return 0.0
                // どの効果を発動したかは分からない。いちばん重いものとみなす（コストは相手がもう払っている）。
                val worst = effect.clauses.indices.minOfOrNull { i ->
                    val clause = effect.clauses[i]
                    val branches = clause.branches.map { CpuEffectSense.value(it.actions, actor, aiIndex, state) }
                    CpuEffectSense.value(clause.actions, actor, aiIndex, state) + (branches.minOrNull() ?: 0.0)
                } ?: 0.0
                max(0.0, -worst)
            }

            PromptTriggerKind.SUMMON -> {
                if (!CpuSight.knows(state, card, aiIndex)) return 0.0
                val atk = card.atkValue
                val myBest = me.monsters.filter { !it.faceDown }.maxOfOrNull { it.atkValue }
                var t = CpuEffectSense.monsterWorth(atk, card.defValue)
                if (!tuning.noCards) t += tuning.fieldValue(card, state, aiIndex)
                if (card.card.effect?.isEmpty == false) t += 300.0
                if (myBest != null && atk > myBest) t += 0.5 * (atk - myBest)
                t
            }

            PromptTriggerKind.ATTACK -> sandbox.read { attackThreat(card, trigger.target, trigger.directAttack) } ?: 0.0
            PromptTriggerKind.PHASE, PromptTriggerKind.EVENT -> 0.0
        }
    }

    /** 攻撃を通したときの損（写しのエンジン [this] で、攻撃力・守備力を読む）。 */
    private fun GameEngine.attackThreat(attacker: CardInstance, target: CardInstance?, direct: Boolean): Double {
        val atk = atkOf(attacker)
        val life = state.players[aiIndex].life
        fun hit(damage: Int): Double =
            if (damage >= life) CpuEffectSense.DECISIVE else CpuJudge.lifeValue(life) - CpuJudge.lifeValue(life - damage) + 200.0
        if (target == null) return if (direct) hit(atk) else 0.0
        if (state.ownerIndexOf(target) != aiIndex) return 0.0
        val value = CpuJudge.worth(this, target, tuning, aiIndex)
        return if (!target.faceDown && target.position == Position.ATTACK) {
            val mine = atkOf(target)
            if (atk > mine) value + (if (atk - mine >= life) CpuEffectSense.DECISIVE else hit(atk - mine) - 200.0) else 0.0
        } else {
            if (atk > defOf(target)) value else 0.0
        }
    }

    /**
     * フェイズの切れ目で発動するか（CPU-2）。自分のメインフェイズの魔法・モンスター効果は、メインフェイズの手（試してから
     * 打つ）に任せて、ここでは発動しない。ほかは「無効にする」カードを残し、効果の値が [PHASE_ACTIVATION_AT] 以上の
     * いちばん良いカードを発動する。
     */
    private fun phaseActivation(candidates: List<CardInstance>): List<CardInstance> {
        val ownMain = state.turnPlayerIndex == aiIndex && (state.phase == Phase.MAIN1 || state.phase == Phase.MAIN2)
        val best = candidates
            .filter { !CpuEffectSense.negates(it) && !(ownMain && it.card.kind != CardKind.TRAP) }
            .map { card ->
                val effect = card.card.effect
                card to (effect?.clauses?.indices
                    ?.filter { state.phase in effect.phasesFor(it) }
                    ?.maxOfOrNull { CpuEffectSense.clauseValue(effect, it, aiIndex, aiIndex, state) } ?: 0.0)
            }
            .filter { it.second >= tuning.weights.phaseActivationAt }
            .maxByOrNull { it.second }
        return best?.let { listOf(it.first) } ?: emptyList()
    }

    // -----------------------------------------------------------------------
    // 確認と選択肢（CPU-8）
    // -----------------------------------------------------------------------

    override suspend fun chooseZone(
        playerIndex: Int,
        prompt: String,
        freeZones: List<Int>
    ): Int? = freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean = true

    /**
     * 「〜できる」の誘発効果・処理を行うか。効果の文から値を読み、損になるなら断る（自分のモンスターを壊すだけ、
     * 何も得ずに手札を見せる、など）。読めない確認には、これまでどおり「はい」。
     */
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        seatOf(playerIndex)?.let { return it.confirm(playerIndex, prompt, info) }
        if (!nested) CpuSight.observe(state, aiIndex)
        // 読むものが無い確認（いつも「はい」）は、糸を移さない。
        val reads = info.purpose == PromptPurpose.OPTIONAL_TRIGGER || info.purpose == PromptPurpose.OPTIONAL_STEP
        val value = if (reads) thinker.think(state) { confirmValue(prompt, info) } else null
        return value == null || value >= 0.0
    }

    /** [confirm] の読み：その処理の値（読めなければ null）。盤面は変えない。 */
    private fun confirmValue(prompt: String, info: PromptInfo): Double? {
        return when (info.purpose) {
            PromptPurpose.OPTIONAL_TRIGGER -> {
                val effect = info.subject?.card?.effect
                val index = CpuEffectSense.clauseOfTriggerPrompt(prompt)
                if (effect == null || index == null) null
                else CpuEffectSense.clauseValue(effect, index, aiIndex, aiIndex, state)
            }
            // どの「〜できる」のまとまりかは、エンジンが添えた最初の手順（[PromptInfo.action]）で見分ける（無ければ文で）。
            PromptPurpose.OPTIONAL_STEP -> CpuEffectSense.optionalStepValue(
                prompt, info.source ?: info.subject ?: state.activating.lastOrNull(), aiIndex, state, info.action
            )
            else -> null
        }
    }

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>
    ): Int = 0

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>,
        info: PromptInfo
    ): Int {
        seatOf(playerIndex)?.let { return it.chooseOption(playerIndex, prompt, options, info) }
        if (!nested) CpuSight.observe(state, aiIndex)
        if (options.isEmpty()) return 0
        return thinker.think(state) { pickOption(options, info) }
    }

    /** [chooseOption] の読み：選ぶ選択肢の番号。盤面は変えない。 */
    private fun pickOption(options: List<String>, info: PromptInfo): Int {
        work.begin(sandbox)
        try {
            return when (info.purpose) {
                PromptPurpose.CHOOSE_EFFECT -> chooseEffect(options, info)
                PromptPurpose.CHOOSE_BRANCH -> {
                    val values = CpuEffectSense.branchValues(
                        info.optionTexts, info.source ?: info.subject ?: state.activating.lastOrNull(), aiIndex, state, info.branchIndices
                    )
                    options.indices.maxByOrNull { values.getOrNull(it) ?: 0.0 } ?: 0
                }
                PromptPurpose.CHOOSE_POSITION -> positionFor(info.subject, options)
                else -> 0
            }
        } finally {
            work.end(sandbox)
        }
    }

    /**
     * 「発動する内容を選択」。自分のメインフェイズに自分から発動するカードなら、メインフェイズの判断が選択肢ごとに「もしも」で
     * 試して決めた答え（[CpuIntents]。写しの中では [forced]）を返す。ここでは「もしも」を試さない（レビュー b7 の E：本物の
     * 発動の途中で選択肢の数だけ試すと、判断の手間の上限にも、画面への譲りにも掛からなかった）。決めた答えが無い（効果の
     * 途中・応答・テストがエンジンを直に呼んだ）なら、効果の文から読んだ値で選ぶ。
     */
    private fun chooseEffect(options: List<String>, info: PromptInfo): Int {
        val subject = info.subject ?: return 0
        val decided = if (forced != null && forced.card === subject) forced.label
        else if (!nested) CpuIntents.take(state, subject) else null
        decided?.let { label -> options.indexOf(label).takeIf { it >= 0 }?.let { return record(subject, options, it) } }
        val effect = subject.card.effect ?: return record(subject, options, 0)
        val best = options.indices.maxByOrNull {
            CpuEffectSense.choiceValue(effect, options[it], aiIndex, aiIndex, state) ?: 0.0
        } ?: 0
        return record(subject, options, best)
    }

    /** 写しの中で、メインフェイズの判断が試しているカード（[choices]）の選択肢と答えを残す。 */
    private fun record(subject: CardInstance, options: List<String>, picked: Int): Int {
        val log = choices
        if (log != null && log.card === subject && log.options.isEmpty()) {
            log.options = options
            log.picked = options.getOrNull(picked)
        }
        return picked
    }

    /**
     * 出すときの表示形式（CPU-6・CPU-8）。このターンに攻撃できて、攻撃して得をする（相手の場が空、または見えている相手の
     * 攻撃表示のモンスターに負けない）なら攻撃表示。そうでなく、守備力のほうが頼れる（相手の見えている攻め手より攻撃力が
     * 低い、または守備力のほうが高い）なら守備表示（表が選べなければ裏側）。
     */
    private fun positionFor(subject: CardInstance?, options: List<String>): Int {
        val labels = options
        fun index(position: Position) = labels.indexOf(position.label).takeIf { it >= 0 }
        val attack = index(Position.ATTACK)
        val defense = index(Position.DEFENSE) ?: index(Position.FACE_DOWN_DEFENSE)
        if (subject == null || attack == null || defense == null) return attack ?: defense ?: 0
        val atk = subject.atkValue
        val def = subject.defValue
        val opp = state.players[1 - aiIndex]
        // 守備表示の相手モンスターも、次のターンに攻撃表示にして攻めてくる（レビュー b7 の C）。
        val threat = opp.monsters.filter { !CpuSight.blindFaceDown(state, it, aiIndex) }.maxOfOrNull { it.atkValue }
        val canStrike = state.turnPlayerIndex == aiIndex && state.turn > 1 &&
            (state.phase == Phase.DRAW || state.phase == Phase.MAIN1 || state.phase == Phase.BATTLE)
        val strikes = canStrike && atk > 0 && (!opp.hasMonsters || threat == null || atk >= threat)
        if (strikes) return attack
        val shaky = (threat != null && atk < threat) || def > atk
        return if (shaky) defense else attack
    }

    private companion object {
        /** 「無効にする」を使う、相手の行動の重さ。 */
        const val NEGATE_AT = 700.0

        /** 最後の1枚の「無効にする」を使う重さ（致命はいつでも）。 */
        const val LAST_NEGATE_AT = 1100.0

        /** 「無効にする」以外の効果で応答する、その効果の値。 */
        const val OTHER_RESPONSE_AT = 800.0

        /** フェイズの切れ目で発動する、その効果の値。 */
        const val PHASE_ACTIVATION_AT = 300.0
    }
}

/**
 * 対戦相手の思考ルーチン。1ターン分の行動をまとめて実行する。
 */
class AiController(
    private val engine: GameEngine,
    private val aiIndex: Int,
    /**
     * 1手ごとの基本の間。0 だとテストが速く回り、実機では相手の動きを追える。
     * 実際の間は手の種類と演出の速さで変わる（[AiPacing.pauseAfter]）。
     */
    private val pauseMillis: Long = 0L,
    /** 1手ごとに、画面の演出が追いつくのを待つ。テストでは何もしない。 */
    private val pacer: suspend () -> Unit = {},
    /** 間を縮める倍率。設定の「演出の速さ」に合わせるためのもの。2 なら間は半分。 */
    private val pauseScale: () -> Float = { 1f },
    /**
     * 1つの判断で、「もしも」の中のエンジンの見積もりに使ってよい手間。既定は [WHAT_IF_WORK_PER_DECISION]。
     * テストが、盤面の重さに頼らずに「予算を超えたら試すのをやめる」ことを確かめるために渡す。
     */
    private val whatIfWorkPerDecision: Long = WHAT_IF_WORK_PER_DECISION,
    /** 1つの判断で、点数がエンジンに尋ねてよい手間。既定は [SCORE_WORK_PER_DECISION]（テストが小さくして渡す）。 */
    private val scoreWorkPerDecision: Long = SCORE_WORK_PER_DECISION,
    /**
     * 重み・判断の境目と学んだカードの値（a1：CPU の学習）。既定はいまの定数そのまま（学んだことが無い CPU と同じ手）。
     * 問い合わせに答える側（[AiInteraction]）にも同じものを渡す。
     */
    private val tuning: CpuTuning = CpuTuning.NEUTRAL,
    /**
     * 考え（メインフェイズの「もしも」と点数、深い読み）をどの糸で動かすか（CpuThinker.kt）。既定は呼んだ糸のまま（いままでと
     * 同じ）。どちらでも手は同じで、エンジンを動かすこと（発動・召喚・攻撃・フェイズ）と手の間の待ちは、いつも呼んだ糸で同じ順に
     * 行う。本物のエンジンへの問い合わせ（打てる手の一覧・攻撃の見通し）も呼んだ糸に残る（画面の問い合わせとエンジンを共有するため）。
     */
    private val thinker: CpuThinker = CpuThinker.INLINE
) {

    private val state get() = engine.state
    private val me get() = state.players[aiIndex]
    private val opponent get() = state.players[1 - aiIndex]

    init {
        CpuSight.register(engine.state, aiIndex, tuning.knowledge)
    }

    /** メインフェイズの手を試す「もしも」の盤面。 */
    internal val sandbox = CpuSandbox(engine.state, aiIndex)

    /** 判断ごとの手間（テストが上限を確かめる）。 */
    internal val work = CpuWork()

    /** 点数がエンジンに尋ねた手間（[CpuReadMeter]）。判断の手間の上限に数える（レビュー b7 の RF-1）。 */
    internal val meter = CpuReadMeter()

    /**
     * CPU が決めたことを、決めたときに受け取る口（テスト用。画面は使わない）。メインフェイズの1手（「main activate」
     * 「main summon」「main set」「main position」、打つ手が無ければ「main none」）、攻撃（「strike」。相手が null なら直接
     * 攻撃、得な攻撃が無ければ「strike none」）、ターンの終わりに伏せるカード（「set at end」）と、その手のカードを渡す。
     * 入れ替えの確かめ（CpuFairnessSwapTest）が、「打つ」と「見送る」の違いを CPU の判断として比べるために読む
     * （レビュー b7 の RF-2：見送ったほうの世界ではエンジンの「打てる手」の行が先に来て、エンジンの違いと数えていた）。
     */
    internal var onDecision: ((what: String, cards: List<CardInstance?>) -> Unit)? = null

    /** いま打っているターンの番号。 */
    private var myTurn = -1

    /**
     * 深い読み（d1）の中で打つ CPU の「もしも」の上限（読みの外の CPU が渡す）。null なら上限なし（ふつうの CPU）。
     * 使い切ったら、残りの手は打たずにターンを進める（その読みは使われない）。
     */
    internal var budget: DeepBudget? = null

    /** 深い読み（d1）の記録（テストと計測が読む。判断には使わない）。 */
    internal val deepStats = CpuDeepStats()

    /**
     * 手の間の待ちと重ねて先に考えた判断を、使った数と、捨てて考え直した数（別の糸で考えるときだけ数える。テストが読む）。
     * 捨てるのは、先に考えたときとループの頭で、候補か残りの手数か数えが違ったとき。待ちの間に盤面は変わらないので、0 のはず。
     */
    internal var aheadUsed = 0
    internal var aheadMissed = 0

    /** テスト用（既定 false）：先に考えた判断を、いつも捨てて考え直す。捨てた考えが何も残さないこと（覚えなど）を確かめる。 */
    internal var discardAhead = false

    /**
     * 本物のエンジンに尋ねて手の候補を作るのに使った時間（打てる手の一覧・攻撃の見通し。計測用で、判断には使わない）。
     * これは別の糸で考えるときも、デュエルを動かす糸に残る（[ask]）。[queryNanos] は合計、[slowestQueryNanos] はいちばん長い1回。
     */
    internal var queryNanos = 0L
    internal var slowestQueryNanos = 0L

    /** [block]（本物のエンジンへの問い合わせ）の時間を [queryNanos] に足す。 */
    private inline fun <T> timedQuery(block: () -> T): T {
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            val d = System.nanoTime() - t0
            queryNanos += d
            if (d > slowestQueryNanos) slowestQueryNanos = d
        }
    }

    /** 手の候補の一覧（[mainMoves]）を本物のエンジンに尋ねて作るのに使った時間（計測用。[queryNanos] にも入る）。 */
    internal var listNanos = 0L

    /** 手の候補の一覧を、本物のエンジンに尋ねて作る（時間は [queryNanos] と [listNanos] に足す）。 */
    private fun listMoves(spent: Set<String>): Listed {
        val t0 = System.nanoTime()
        try {
            return timedQuery { mainMoves(spent) }
        } finally {
            listNanos += System.nanoTime() - t0
        }
    }

    /** このターンに同じ効果を打った回数（[playTurn] の数え。深い読みの写しに渡す）。 */
    private var turnPlayed: MutableMap<Any, Int> = HashMap()

    /** このターンに深い読みに使った「もしも」の数と手間（[CpuDepth.turnSims]・[CpuDepth.turnWork] まで）。 */
    private var deepUsedThisTurn = 0
    private var deepWorkThisTurn = 0L

    /**
     * 対照のためだけのずる（テスト用。既定 false）：true なら、深い読みの写しの盤面で、相手の見えないカードを代わりのカードに
     * しない（相手の本当の手札・伏せカードで読む）。入れ替えの確かめ（CpuFairnessSwapTest）が、深い読みの中のずるも見つける
     * ことを確かめる。画面の CPU は使わない。
     */
    internal var peekInRollouts = false

    /** 深い読み（d1）の中身を受け取る口（テストと調べもの用。判断には使わない）：候補ごとの読みの点数。 */
    internal var onDeep: ((String) -> Unit)? = null

    /**
     * 対戦の中の覚え（CpuMoveMemory.kt。[CpuTuning.memory] が null なら読みも書きもしない）。この CPU（1つの対戦・1つの席）
     * だけのもの。書くのは、読みの外の CPU（[budget] が無い）が判断を本物で使うときだけ。深い読みの中の自分の CPU は、外の CPU の
     * 覚えを読むだけ（[memoryShared]）。
     */
    private var moveMemory = CpuMoveMemory()
    private var memoryShared = false

    /** 覚えで「もしも」を試さずに済ませた手の数（計測用。判断には使わない）。 */
    internal var memorySkipped = 0L

    /**
     * このターンに勝てるかの確かめ（CpuLethal.kt。[CpuTuning.lethal] が null なら何もしない）。見つけた手順・確かめた盤面の印・
     * このターンに使った「もしも」の数と、その中で盤面の状態を読んだ数（[CpuLethalRule.work] があるときだけ数える）。どれも、
     * デュエルを動かす糸で、判断を本物で使うときにだけ書く。
     */
    private var lethalPlan: LethalPlan? = null
    private var lethalSig = ""
    private var lethalUsedThisTurn = 0
    private var lethalWorkThisTurn = 0L

    /**
     * 自分のモンスターが攻撃そのものをできないと分かっているか（[CpuLethalRule.lock]。対戦を通して覚える）。確かめの写しの盤面か、
     * 勝てる手順を打ったあとの本物のバトルフェイズで分かり、本物のバトルフェイズで1体でも攻撃を始められれば消える（[chooseStrike]）。
     */
    private var attackLock = false

    /**
     * 確かめの記録（計測用。判断には使わない）。順に：確かめた盤面の数・足し算の見込みが届いた数・「もしも」の数・見つけた手順の
     * 数・打った手順の手の数・上限で打ち切った数・そのうち状態を読む回数の上限（[CpuLethalRule.work]）で打ち切った数・攻撃そのものが
     * できないと分かった数・そのために確かめなかった判断の数。
     */
    internal val lethalStats = LongArray(9)

    /** 確かめの「もしも」の中で盤面の状態を読んだ数（計測用。[CpuSandbox.countReads] のときだけ数える）。 */
    internal var lethalReads = 0L

    /**
     * 調べもの用の口（覚えの影の確かめ。判断には使わない。null なら何もしない）：覚えが手を外した判断ごとに、外さずに全部を
     * 試したら何を選んだかも読み（そのための「もしも」は判断の後に、判断の上限とは別に試す）、両方を渡す。
     */
    internal var shadow: ((MemoryShadow) -> Unit)? = null

    /**
     * 覚えの影の確かめの1件：フェイズ・ターン・相手のライフ、覚えが選んだ手（鍵と上がり幅。打たないなら null と 0）、全部を
     * 試したときに選ぶ手、全部を試したときの手が覚えで外した手だったか、外した手の数。
     */
    internal class MemoryShadow(
        val phase: Phase, val turn: Int, val oppLife: Int, val myLife: Int,
        val memKey: String?, val memGain: Double, val fullKey: String?, val fullGain: Double,
        val fullWasSkipped: Boolean, val skipped: Int, val fullCardName: String?
    )

    /** 深く読むか（d1）。読みの中の CPU（[budget] がある）は深く読まない。 */
    private val deepOn: Boolean get() = tuning.depth.plies > 0 && budget == null

    /**
     * ターンの山場だけ深く読む設定（[CpuFocus.turning]）。いつも深く読む CPU（[deepOn]）と、読みの中の CPU は使わない（null）。
     */
    private val turning: CpuTurning? get() = tuning.focus.turning?.takeIf { budget == null && !deepOn }

    /**
     * まだ自分のターンの続きか。
     *
     * 「ターンを終了する」効果（自分の魔法や、攻撃に応じた相手の罠）で、打っている途中に
     * 相手のターンへ移ることがある。そのあとも打ち続けると、相手のフェイズを進めたり、
     * 最後の「ターン終了」で相手のターンまで終わらせたりしてしまう。エンジンを呼ぶたびに確かめる。
     */
    private fun stillMine(): Boolean =
        !state.finished && state.turn == myTurn && state.turnPlayerIndex == aiIndex

    /**
     * エンジンへの問い合わせ1回（[work] が数える）。別の糸で考えるときは、本物のエンジンには、考えの外（呼んだ糸）からだけ
     * 尋ねる（エンジンの中の覚え書きは、画面の問い合わせと共有なので）。考えの中から尋ねたら、それは誤り。
     */
    private inline fun <T> ask(block: GameEngine.() -> T): T {
        if (!thinker.inline) check(!state.thinkingHere) { "考えの中から本物のエンジンに尋ねた" }
        work.query()
        return engine.block()
    }

    /**
     * 相手の行動が見えるように、1手のあとで待つ。何が見えたか（[outcome]）と演出の速さで、待ち方を決める
     * （[AiPacing]）。画面に何も起きなかった手のあとは、演出も待たず、間も置かない。
     */
    private suspend fun pause(outcome: AiStepOutcome) {
        if (!stillMine()) return
        if (!AiPacing.waitsForPresentation(outcome)) return
        pacer()
        val wait = AiPacing.pauseAfter(outcome, pauseMillis, pauseScale())
        if (wait > 0) delay(wait)
    }

    /** 1手（[block]）を打ち、その手で画面に何が起きたかを見て待つ。何が起きたかを返す。 */
    private suspend fun step(kind: AiStep, block: suspend () -> Unit): AiStepOutcome {
        val outcome = act(kind, block)
        pause(outcome)
        return outcome
    }

    /** 1手（[block]）を打ち、その手で画面に何が起きたかを返す（待たない。待つのは呼ぶ側：[pause]）。 */
    private suspend fun act(kind: AiStep, block: suspend () -> Unit): AiStepOutcome {
        val signals = state.signalCount
        val phase = state.phase
        val turn = state.turn
        block()
        return AiStepOutcome(
            kind,
            signals = (state.signalCount - signals).toInt(),
            phaseChanged = state.phase != phase || state.turn != turn
        )
    }

    suspend fun playTurn() {
        if (state.finished || state.turnPlayerIndex != aiIndex) return
        myTurn = state.turn
        CpuSight.observe(state, aiIndex)
        // 同じ効果を、このターンに何回打ったか（メインフェイズ1と2を通して。[playMainPhase]）。
        val played = HashMap<Any, Int>()
        turnPlayed = played
        deepUsedThisTurn = 0
        deepWorkThisTurn = 0L
        lethalPlan = null
        lethalSig = ""
        lethalUsedThisTurn = 0
        lethalWorkThisTurn = 0L

        // メインフェイズ1。ターンの帯とドローは、この手番が回ってきたときに出ている。まずそれを見届ける。
        if (state.phase == Phase.DRAW) engine.advancePhase()
        if (!stillMine()) return
        pause(AiStepOutcome(AiStep.TURN_START, signals = 1, phaseChanged = true))
        if (state.phase == Phase.MAIN1) playMainPhase(played)
        if (!stillMine()) return

        // バトルフェイズ。
        if (state.turn > 1) {
            while (state.phase != Phase.BATTLE && stillMine()) {
                if (state.phase == Phase.MAIN2 || state.phase == Phase.END) break
                if (!breathe()) return
                step(AiStep.PHASE) { engine.advancePhase() }
            }
            if (stillMine() && state.phase == Phase.BATTLE) playBattlePhase()
            if (!stillMine()) return

            // メインフェイズ2。戦闘の結果を見て、もう一度メインフェイズの手を打つ（バトルフェイズを終えるのは、
            // ターンの終わりの片付けと同じ種類の手として間を置く）。
            if (state.phase == Phase.BATTLE) {
                if (!breathe()) return
                step(AiStep.SET_CARDS) { engine.advancePhase() }
            }
            if (stillMine() && state.phase == Phase.MAIN2) playMainPhase(played)
        }
        if (!stillMine()) return

        // 残りの伏せカードを置いてターンを終える。
        if (!breathe()) return
        step(AiStep.SET_CARDS) {
            if (state.phase == Phase.BATTLE) engine.advancePhase()
            if (stillMine()) setSpellsAndTraps()
        }
        if (stillMine()) engine.endTurnImmediately()
    }

    /**
     * 深い読み（d1）の中（写しの盤面）で、自分のターンの残りを、いまの CPU のやり方で最後まで打つ（[playTurn] と同じ流れを、
     * いまの段階から）。[skip] なら、いまの段階（メインフェイズ・バトルフェイズ）の手はもう打たずに次へ進む。[endTurn] なら
     * ターンを終える（相手のターンが始まったところで戻る）。写しの中なので、間も画面への譲りも無い。
     */
    internal suspend fun finishTurn(played: MutableMap<Any, Int>, skip: Boolean, endTurn: Boolean) {
        if (state.finished || state.turnPlayerIndex != aiIndex) return
        myTurn = state.turn
        turnPlayed = played
        var skipNow = skip
        // 読みの手間が上限に届いたら、そこでやめる（その読みは使われない。[DeepBudget.hasRoom]）。
        fun go(): Boolean = stillMine() && budget?.hasRoom() != false
        if (state.phase == Phase.DRAW) {
            engine.advancePhase()
            skipNow = false
        }
        if (!go()) return
        if (state.phase == Phase.MAIN1) {
            if (!skipNow) playMainPhase(played)
            skipNow = false
        }
        if (!go()) return
        if (state.turn > 1) {
            while (state.phase != Phase.BATTLE && go()) {
                if (state.phase == Phase.MAIN2 || state.phase == Phase.END) break
                engine.advancePhase()
            }
            if (go() && state.phase == Phase.BATTLE) {
                if (!skipNow) playBattlePhase()
                skipNow = false
            }
            if (!go()) return
            if (state.phase == Phase.BATTLE) engine.advancePhase()
            if (go() && state.phase == Phase.MAIN2 && !skipNow) playMainPhase(played)
        }
        if (!go()) return
        if (state.phase == Phase.BATTLE) engine.advancePhase()
        if (go()) setSpellsAndTraps()
        if (endTurn && go()) engine.endTurnImmediately()
    }

    /**
     * 画面で打つとき（間を置くとき）、エンジンにフェイズを進めさせる・ターンを終えさせる前に、画面へ順番を譲る（レビュー b7 の
     * RF-1）。フェイズの切り替わりでは、エンジンがフェイズの【強制】の効果と発動できるカードを調べ、効果の多い盤面では 200 ms
     * ほどかかる。譲らないと、直前の「もしも」（同じくらい重い）と1つの仕事になり、画面が 300 ms 以上止まっていた。
     * 譲っている間に自分の番でなくなったら（降参など）false。テスト（間を置かない CPU）では譲らない。
     */
    private suspend fun breathe(): Boolean {
        if (pauseMillis > 0) yield()
        return stillMine()
    }

    // -----------------------------------------------------------------------
    // メインフェイズ（CPU-3・CPU-4・CPU-5・CPU-6・CPU-7・CPU-9）
    // -----------------------------------------------------------------------

    /** メインフェイズの1手の候補。 */
    private class Move(
        val key: String,
        val kind: AiStep,
        /** これだけ点数が上がらなければ打たない。 */
        val minGain: Double,
        /** 表示形式を変えるモンスター。表示形式の変更は合図を出さないので、向きが変わったかで「見えた手」とする。 */
        val turns: CardInstance? = null,
        /** 点数が同じなら、ほかの手よりこちらを打つ（守備力が攻撃力より高いモンスターのセット。レビュー b6 の R2-3）。 */
        val winsTies: Boolean = false,
        /** 発動するカード（発動の手のとき）。 */
        val card: CardInstance? = null,
        /** 「発動する内容を選択」で選ぶ答え（決めてあれば）。null なら、聞かれたときに効果の文から読んだ値で選ぶ。 */
        val label: String? = null,
        /** 召喚・セットするモンスター（召喚の手のとき）。 */
        val summons: CardInstance? = null,
        val act: suspend GameEngine.(PlayerState) -> Unit
    ) {
        /** [card] の、選択肢 [label] を選んで発動する手（レビュー b7 の E）。 */
        fun choosing(label: String) = Move("$key@$label", kind, minGain, turns, winsTies, card, label, summons, act)

        /** この手のカード（発動するカード・召喚するモンスター・表示形式を変えるモンスター）。 */
        val subject: CardInstance? get() = card ?: summons ?: turns

        /** 攻め手を1体増やす手か（表で出す通常召喚と、メインフェイズ1の表示形式の変更：攻撃表示にするものだけが候補になる）。 */
        val readiesAttack: Boolean get() = turns != null || (summons != null && key.startsWith("summon:"))
    }

    /**
     * 1つの判断の結果：打つ手（無ければ null）、その手で選ぶ「発動する内容を選択」の答え（[label]）、試した手。
     * [discovered] は、試した発動で初めて分かった選択肢ごとの手（同じ盤面の次の判断でも試す）。[aborted] は、画面に順番を
     * 譲っている間に自分の番でなくなった（降参など）。
     */
    private class MainDecision(
        val move: Move?,
        val label: String? = null,
        val tried: List<String> = emptyList(),
        val discovered: List<Move> = emptyList(),
        val aborted: Boolean = false,
        /** 深い読み（d1）が、このメインフェイズではもう打たないほうがよいと読んだ。 */
        val stop: Boolean = false
    ) {
        /** 対戦の中の覚えのために、この判断で試した手（鍵・上がり幅・相手のライフが減った量）と、覚えで外した手の鍵。 */
        var seen: List<CpuMoveMemory.Tried> = emptyList()
        var skippedKeys: List<String> = emptyList()

        /** このターンに勝てるかの確かめ（[CpuTuning.lethal]）の結果（確かめなければ null）。 */
        var lethal: LethalLook? = null
    }

    /**
     * このターンに勝てるかの確かめを1つの判断でした結果：使った「もしも」の数 [forks]、その中で盤面の状態を読んだ数 [work]（上限
     * [CpuLethalRule.work] があるときだけ）、上限で手順の途中でやめたか [spent]、攻撃そのものができないと分かったか [locked]、
     * 見つけた手順 [plan]（無ければ null）。
     */
    private class LethalLook {
        var forks = 0
        var work = 0L
        var spent = false
        var locked = false
        var plan: List<LethalStep>? = null
    }

    /** このターンに勝てるかの確かめの手順の1手：通常召喚（表側攻撃表示）か、表示形式の変更（攻撃表示へ）。 */
    private class LethalStep(val summon: Boolean, val card: CardInstance)

    /** 見つけた手順（ターン [turn] の、まだ打っていない手）。[last] は最後に打った手（思ったとおりになったかを次に確かめる）。 */
    private class LethalPlan(val turn: Int, val steps: ArrayDeque<LethalStep>, var last: LethalStep?)

    /**
     * 確かめに渡すもの（デュエルを動かす糸で、本物のエンジンに尋ねて作る）：攻撃に関わる盤面の印（[sig]）、試す手順（少ない
     * 順。足し算の上限が相手のライフに届くものだけ）、このターンに残っている「もしも」の数と、状態を読む回数。
     */
    private class LethalInputs(val sig: String, val plans: List<List<LethalStep>>, val capLeft: Int, val workLeft: Long) {
        fun same(o: LethalInputs?): Boolean =
            o != null && o.sig == sig && o.capLeft == capLeft && o.workLeft == workLeft && o.plans.size == plans.size &&
                plans.indices.all { i -> plans[i].size == o.plans[i].size && plans[i].indices.all { j -> plans[i][j].summon == o.plans[i][j].summon && plans[i][j].card === o.plans[i][j].card } }
    }

    /** 手を順に試した結果（[searchMoves]）：選んだ手・その選択肢・上がり幅・試した手・分かった選択肢ごとの手。 */
    private class Found(val best: Move?, val label: String?, val gain: Double, val tried: List<String>, val discovered: List<Move>)

    /**
     * 対戦の中の覚えの守りが読む、いまの盤面の攻撃力（永続効果込み。本物のエンジンに尋ねるので、候補の一覧と一緒に作る）：
     * [threat] は相手の表側のモンスターのいちばん高い攻撃力（いなければ 0）、[reach] は自分の攻め手を全部出せば相手のライフに
     * 届きうるか（[CpuMemoryRule.reach]）。
     */
    private class MemoryBoard(val threat: Int, val reach: Boolean)

    /** 手の候補の一覧と、それを作った盤面の [MemoryBoard]（覚えの決まりが読まなければ null）。盤面が変わるまで同じものを使う。 */
    private class Listed(val moves: MutableList<Move>, val board: MemoryBoard?)

    /** 次のメインフェイズの判断に渡すもの：試す手の候補、残りの手数、このターンに打った手の数え（写し）、[board]（候補と同じ盤面のもの）。 */
    private class NextInputs(
        val pending: List<Move>, val left: Int, val played: Map<Any, Int>, val lethal: LethalInputs?, val board: MemoryBoard?
    ) {
        /** ループの頭で作ったものと同じか（候補は同じ手の物が同じ順、残りの手数と数えも同じ。このターンに勝てるかの確かめも同じ）。 */
        fun same(pending: List<Move>, left: Int, played: Map<Any, Int>, lethal: LethalInputs?): Boolean =
            left == this.left && played == this.played && pending.size == this.pending.size &&
                pending.indices.all { pending[it] === this.pending[it] } &&
                (if (lethal == null) this.lethal == null else lethal.same(this.lethal))
    }

    /** 手の間の待ちと重ねて先に考えた判断（別の糸で考えるときだけ）。 */
    private class Ahead(val inputs: NextInputs, val decision: MainDecision)

    /** 1手先読みで試した手と、その点数の上がり幅（[gain]）・打つのに要る上がり幅（[need]）。深い読み（d1）の候補になる。 */
    private class Scored(val move: Move, val label: String?, val gain: Double, val need: Double)

    /**
     * 同じ手を何回打ったかを数える鍵（レビュー b7 の F・H）。発動は、カードの効果の中身で数える：同じ効果のカードが2枚
     * あっても、1枚ずつ数えると2倍打ってしまう。選んだ選択肢（①・②…）も分けない：分けると、効果を8つ持つカードは
     * 1ターンに選択肢の数の何倍も打て、1回ごとに画面で間を置くことになる。ほかの手はその手そのもの。
     */
    private fun repeatKey(move: Move): Any = move.card?.card?.effect ?: move.key

    /**
     * いまのメインフェイズで、点数の上がる手を、上がらなくなるまで1つずつ打つ。手を打つたびに盤面を見直すので、召喚で
     * 対象ができた魔法も、何枚目の魔法も打てる。何も起きなかった手（発動できなかった、など）は、このフェイズではもう試さない。
     *
     * - 候補が1つの判断で試せる数（[MAX_SIMS_PER_DECISION]）より多いときは、前から順に試し、上がる手が無ければ、試した手を
     *   盤面が変わるまで外して、残りの候補を次の判断で試す（レビュー b6 の R2-2：手札に発動できるカードが5枚あると、表示形式の
     *   変更が一度も試されなかった）。候補の一覧は、盤面が変わるまで作り直さない（エンジンへの問い合わせを繰り返さない）。
     * - 同じ手（同じ効果。[repeatKey]）は、このターンに [REPEAT_FREE] 回までは点数が上がれば打つ。それより多くは、上がり幅が
     *   [REPEAT_GAIN] 以上のとき、[REPEAT_MAX] 回まで。繰り返せばこのターンの残りの手数（メインフェイズ1なら、メインフェイズ2の
     *   分も）のうちに相手のライフを0にできる手は、いつでも（レビュー b6 の R2-1：何度でも発動できる効果を、100 回復のような
     *   小さな得のために、1フェイズの上限まで繰り返していた。b7 の F・H：数えるのがカードごと・フェイズごとだったので、同じ効果の
     *   カード2枚・メインフェイズ1と2で4倍打っていた。数えるのをターンごとにしたので、相手のライフを0にできるかも、ターンの
     *   残りの手数で見る）。
     */
    private suspend fun playMainPhase(played: MutableMap<Any, Int>) {
        // 深い読みの中で、メインフェイズの手を試さない打ち方（[CpuDepth.policySims] が 0：攻撃と伏せだけを読む。d1）。
        if (budget != null && tuning.lookAhead <= 0) return
        val phase = state.phase
        val spent = HashSet<String>()
        val tried = HashSet<String>()
        var candidates: Listed? = null
        var moves = 0
        var decisions = 0
        // 別の糸で考えるときに、手の間の待ちと重ねて先に考えておいた、次の判断（[Ahead]）。
        var ahead: Ahead? = null

        /**
         * 次の判断に渡すもの（打てる手の候補と、残りの手数）。次の判断が無い（このフェイズを終える）なら null。下のループの頭と
         * 同じことを同じ順に確かめる（判断の数は数えない：数えるのはループの頭）。候補の一覧（[candidates]）が無ければ、ここで作る。
         */
        suspend fun nextInputs(): NextInputs? {
            if (!(stillMine() && state.phase == phase && moves < MAX_MAIN_MOVES && decisions < MAX_MAIN_DECISIONS)) return null
            if (budget != null) return null
            // 勝てる手順を打っている途中なら、次の手は手順で決まっている（考えない）。
            if (lethalPlan?.let { it.turn == state.turn && phase == Phase.MAIN1 } == true) return null
            val all = candidates ?: listMoves(spent).also { candidates = it }
            val pending = all.moves.filter { it.key !in spent && it.key !in tried }
            if (pending.isEmpty()) return null
            val later = if (phase == Phase.MAIN1 && state.turn > 1) MAX_MAIN_MOVES else 0
            CpuSight.observe(state, aiIndex)
            return NextInputs(pending, MAX_MAIN_MOVES - moves + later, HashMap(played), lethalInputs(null), all.board)
        }

        while (stillMine() && state.phase == phase && moves < MAX_MAIN_MOVES && decisions++ < MAX_MAIN_DECISIONS) {
            // 深い読みの中で、読みの「もしも」か手間を使い切った（d1）。残りの手は打たない（その読みは使われない）。
            if (budget?.hasRoom() == false) break
            // このターンに勝てる手順（[CpuTuning.lethal]）を打っている途中なら、手順の次の手（考えない）。手順を打ち終えたら、
            // メインフェイズ1を終えて攻撃する。手順が崩れたら（打つはずの手が打てない）、この盤面でもう一度確かめる（下へ）。
            val planned = lethalNext()
            val decision: MainDecision
            if (planned != null) {
                ahead = null
                val step = planned.move
                if (step == null) {
                    onDecision?.invoke("main stop", emptyList())
                    break
                }
                decision = MainDecision(step)
            } else {
                val all = candidates ?: listMoves(spent).also { candidates = it }
                val pending = all.moves.filter { it.key !in spent && it.key !in tried }
                if (pending.isEmpty()) break
                // このターンの残りの手数：メインフェイズ1なら、このあとのメインフェイズ2の分も。
                val later = if (phase == Phase.MAIN1 && state.turn > 1) MAX_MAIN_MOVES else 0
                CpuSight.observe(state, aiIndex)
                val left = MAX_MAIN_MOVES - moves + later
                // 先に考えておいた判断は、同じ候補・同じ残りの手数・同じ数えのときだけ使う（手の間の待ちの間に盤面は変わらないので、
                // いつも同じになる。違えば捨てて考え直す：[aheadMissed] が数える）。
                val early = ahead
                ahead = null
                val lethal = lethalInputs(early?.inputs?.lethal)
                decision = if (early != null && !discardAhead && early.inputs.same(pending, left, played, lethal)) {
                    aheadUsed++
                    early.decision
                } else {
                    if (early != null) aheadMissed++
                    decideMainMove(pending, played, left, lethal, all.board)
                }
                if (decision.aborted) return
                // このターンに勝てるかの確かめ：確かめた盤面の印と使った「もしも」を、本物で使う判断のときだけ書く。
                if (lethal != null) useLethal(lethal, decision)
                // 対戦の中の覚え：本物で使う判断の「もしも」だけを覚える（先に考えて捨てた判断は覚えない）。
                tuning.memory?.let { rule ->
                    if (!memoryShared && budget == null && (decision.seen.isNotEmpty() || decision.skippedKeys.isNotEmpty())) {
                        moveMemory.remember(decision.seen, decision.skippedKeys, rule)
                    }
                }
                if (decision.stop) {
                    onDecision?.invoke("main stop", emptyList())
                    break
                }
                // 試した発動で分かった選択肢ごとの手は、同じ盤面の次の判断でも試す。
                for (found in decision.discovered) if (all.moves.none { it.key == found.key }) all.moves += found
            }
            val move = decision.move
            onDecision?.invoke(
                "main " + (move?.let { it.key.substringBefore(':') + (decision.label?.let { label -> " @$label" } ?: "") } ?: "none"),
                listOfNotNull(move?.subject)
            )
            if (move == null) {
                // 試せる手が無かった（盤面を読めなかった）なら、このフェイズはここまで。
                if (decision.tried.isEmpty()) break
                tried += decision.tried
                continue
            }
            moves++
            val turned = move.turns
            val before = turned?.let { it.position to it.faceDown }
            val intent = move.card?.let { card -> decision.label?.let { ForcedEffect(card, it) } }
            val outcome = act(move.kind) { CpuIntents.with(state, intent) { move.act(engine, me) } }
            val changed = outcome.visible || (turned != null && (turned.position to turned.faceDown) != before)
            // 数えを改める（手の間の待ちより前に。待ちはこれを読まないので、いままでと同じ）。
            if (changed) {
                // 盤面が変わった。候補を作り直し、試して上がらなかった手ももう一度試す。
                candidates = null
                tried.clear()
                val key = repeatKey(move)
                played[key] = (played[key] ?: 0) + 1
            } else {
                spent += move.key
            }
            // 手の間の待ち。何も起きなかった手（[changed] が false）のあとは、待ちは無い。表示形式だけが変わった手（合図は無いが
            // 盤面で見える）は、ほかの手と同じだけ間を置く。
            suspend fun waits() {
                pause(outcome)
                if (changed && !outcome.visible) pause(AiStepOutcome(move.kind, signals = 1, phaseChanged = false))
            }
            if (thinker.inline || !changed) {
                waits()
            } else {
                // 別の糸で考えるときは、次の判断を、この待ちと重ねて考える（待ちの間に盤面は変わらない。考えの答えは、次の
                // ループの頭で、同じ候補のときだけ使う）。考える糸の仕事は、待ちが打ち切られれば一緒に打ち切られる。
                ahead = coroutineScope {
                    val next = nextInputs()
                    val thought = next?.let { inputs ->
                        async(start = CoroutineStart.UNDISPATCHED) { decideMainMove(inputs.pending, inputs.played, inputs.left, inputs.lethal, inputs.board) }
                    }
                    waits()
                    if (next != null && thought != null) Ahead(next, thought.await()) else null
                }
            }
        }
    }

    /**
     * [pending] を前から試して、いちばん点数の上がる手を選ぶ。試すのは [MAX_SIMS_PER_DECISION] 回まで、「もしも」の中の
     * エンジンの手間が [WHAT_IF_WORK_PER_DECISION] を超えるまで。このターンに [REPEAT_FREE] 回打った手（[played]）は、
     * 上がり幅が [REPEAT_GAIN] 以上のとき [REPEAT_MAX] 回まで、残りの手数（[movesLeft]）で相手のライフを0にできるならいつでも選ぶ。
     *
     * 発動を試して「発動する内容を選択」を聞かれたら（[EffectChoiceLog]）、ほかの選択肢を選ぶ手を、この判断の続きで試す
     * （レビュー b7 の E：選択肢ごとの「もしも」は、本物の発動の途中ではなく、この判断の中で、同じ上限と譲りのもとで試す）。
     * 選んだ手を本物で打つときは、試したときと同じ選択肢を答える（[MainDecision.label]、[CpuIntents]）。
     *
     * メインフェイズ1に攻撃表示にする手は、そのモンスターに得になる攻撃が無ければ（攻撃の見通しで読む）、そのモンスターの打点を
     * 数えずに比べる（レビュー b7 の B：点数の打点と本物の戦闘が食い違うと、攻撃しないのに攻撃表示にし、メインフェイズ2に
     * 守備表示へ戻していた）。
     *
     * 画面で打つとき（間を置くとき）は、「もしも」を1回試すごとに画面へ順番を譲る。CPU の番の間も画面が固まらない。
     */
    private suspend fun decideMainMove(pending: List<Move>, played: Map<Any, Int>, movesLeft: Int, lethal: LethalInputs?, board: MemoryBoard?): MainDecision =
        // 考えは [thinker] の糸で（既定は、この糸のまま）。別の糸では、合間の `yield` は中断せずにすぐ戻り、盤面は考え始めたときの
        // まま（降参などは、考えの打ち切りで伝わる：CpuThinker.kt）。
        thinker.think(state) { decideMainMoveNow(pending, played, movesLeft, lethal, board) }

    /**
     * [decideMainMove] の中身（考え）。本物の盤面は変えず、本物のエンジンにも尋ねない（候補 [pending]、このターンに勝てるかの
     * 確かめに渡すもの [lethal]、覚えの守りが読む盤面の攻撃力 [board] は、呼ぶ側が作る）。
     */
    private suspend fun decideMainMoveNow(
        pending: List<Move>, played: Map<Any, Int>, movesLeft: Int, lethal: LethalInputs?, board: MemoryBoard?
    ): MainDecision {
        work.begin(sandbox, meter)
        try {
            // 候補の一覧（エンジンの発動できるカードの見積もり）と、何もしない盤面の点数を、別の仕事にする（レビュー b7 の RF-1）。
            if (pauseMillis > 0) {
                yield()
                if (!stillMine()) return MainDecision(null, aborted = true)
            }
            // このターンに勝てるかの確かめ（CpuLethal.kt）：手順を少ない順に「もしも」で打ち、勝てる手順があれば、その最初の手
            // （手順が「何もしない」なら、このメインフェイズはここでやめて攻撃する）。
            val look = lethal?.let { LethalLook() }
            if (lethal != null && look != null) {
                // 状態を読む回数の固い上限（[CpuLethalRule.work]）。上限が無ければ数えない。
                val cost = if (lethal.workLeft == Long.MAX_VALUE) null else DeepBudget(Int.MAX_VALUE, lethal.workLeft, hard = true)
                for (plan in lethal.plans) {
                    if (look.forks >= lethal.capLeft || cost?.take() == false) break
                    if (pauseMillis > 0) {
                        yield()
                        if (!stillMine()) return MainDecision(null, aborted = true)
                    }
                    look.forks++
                    val readsBefore = sandbox.stateReads
                    val wins = tryLethal(plan, cost, look)
                    lethalReads += sandbox.stateReads - readsBefore
                    look.work = cost?.work ?: 0L
                    if (wins) {
                        look.plan = plan
                        return MainDecision(plan.firstOrNull()?.let { lethalMove(it) }, stop = plan.isEmpty()).also { it.lethal = look }
                    }
                    look.spent = cost?.exhausted == true
                    // 上限に届いたか、攻撃そのものができないと分かったら、残りの手順は試さない。
                    if (look.spent || look.locked) break
                }
            }
            val unitsAtStart = meter.units
            // 対戦の中の覚え（CpuMoveMemory.kt）：この対戦で何度試しても点数の上がらなかった手は、試さない（決まりが無ければ、
            // いまのまま。盤面を読むのも決まりがあるときだけ：深い読みの手間は盤面を読んだ回数で数えるので、既定では1回も増やさない）。
            val rule = tuning.memory
            val keys = rule?.let { MemoryKeys(it, board) }
            val skipped = ArrayList<String>()
            val skippedKeys = ArrayList<String>()
            var ordered: List<Move> = pending
            if (rule != null && keys != null) {
                // 勝負どころ（どちらかのライフが [CpuMemoryRule.turningLife] 以下）では、覚えで手を外さない。
                val turning = rule.turningLife > 0 && (opponent.life <= rule.turningLife || me.life <= rule.turningLife)
                if (!moveMemory.isEmpty && !turning) {
                    val oppLife = if (rule.finisher) opponent.life else 0
                    ordered = pending.filter { m ->
                        // 勝ちに届く守り（[CpuMemoryRule.reach]）。
                        if (board?.reach == true && m.readiesAttack) return@filter true
                        val k = keys.of(m)
                        val dead = moveMemory.skips(k, rule, oppLife, keys.threat, keys.counts(m))
                        if (dead) {
                            skipped += m.key
                            skippedKeys += k
                        }
                        !dead
                    }
                }
                memorySkipped += skipped.size
                // 試す手が1つも残らない：何もしない盤面を読むまでもなく、この判断では打たない（外した手は「試した」に数える）。
                if (ordered.isEmpty()) {
                    shadowCheck(pending, played, movesLeft, null, 0.0, skipped, board)
                    return MainDecision(null, tried = skipped).also { it.skippedKeys = skippedKeys; it.lethal = look }
                }
            }
            // 深い読みの中では、「もしも」1つを読みの上限に数える（d1。手間は読み1本が数える：[DeepBudget.spentNow]）。
            if (budget?.take() == false) return MainDecision(null)
            // デッキの残りの差を数える盤面か（[CpuJudge.RaceGate]）は、この何もしない盤面で決め、候補の手は全部それで数える。
            val race = raceGate()
            val baseline = sandbox.read { CpuJudge.score(this, aiIndex, meter = meter, tuning = tuning, race = race) to opponentLife() }
                ?: return MainDecision(null).also { it.lethal = look }
            // 対戦の中の覚えに渡す、試した手（覚えを書く、読みの外の CPU だけ）。
            val seen = if (keys != null && budget == null && !memoryShared) ArrayList<CpuMoveMemory.Tried>() else null
            // 深く読むときだけ、試した手を全部覚える（d1。ターンの山場の読みがメインフェイズも読むときも。覚えるのは点数だけで、
            // 「もしも」は増えない）。
            val turningMain = turning?.takeIf { it.depth.main }
            val scored = if ((deepOn && tuning.depth.main) || turningMain != null) ArrayList<Scored>() else null
            val found = searchMoves(pending, ordered, skipped, played, movesLeft, baseline, unitsAtStart, seen, scored, keys, race)
                ?: return MainDecision(null, aborted = true)
            if (skipped.isNotEmpty()) shadowCheck(pending, played, movesLeft, found.best?.let { keys?.of(it) }, found.gain, skipped, board)
            val oneMove = MainDecision(found.best, found.label, found.tried, found.discovered)
            val decided = when {
                scored == null -> oneMove
                turningMain != null -> turningMain(oneMove, scored, turningMain, race)
                else -> deepMain(oneMove, scored, race)
            }
            if (seen != null) decided.seen = seen
            decided.skippedKeys = skippedKeys
            decided.lethal = look
            return decided
        } finally {
            work.end(sandbox)
        }
    }

    /** デッキの残りの差を数えるかの決め（[CpuJudge.RaceGate]。まだ決めていないもの）。項を使わない CPU では null。 */
    private fun raceGate(): CpuJudge.RaceGate? = if (tuning.focus.deckRace > 0.0) CpuJudge.RaceGate() else null

    /** 対戦の中の覚えの鍵（[CpuMoveMemory.keyOf]）を、1つの判断の盤面で作る（盤面を読むのは、決まりの入れるものだけ）。 */
    private inner class MemoryKeys(rule: CpuMemoryRule, board: MemoryBoard?) {
        private val phase = state.phase
        private val oppMonsters = opponent.hasMonsters
        private val ownMonsters = if (rule.ownMonsters) me.hasMonsters else null
        private val lowLife = if (rule.lowLife) me.life <= LOW_LIFE else null

        /** 相手の場の表側のモンスターのいちばん高い攻撃力（永続効果込み。脅威の守り。決まりが使うときだけ読む：[mainMoves]）。 */
        val threat: Int = board?.threat ?: 0

        fun of(move: Move): String = keyWith(move, move.label ?: undecided(move))

        /**
         * 選択肢を決めた手 [move] の元の、選択肢を決めていない発動の鍵（選び方の守り：[CpuMemoryRule.choices]）。元の手を試すまで
         * 選択肢は分からないので、選択肢のどれかが上がれば、元の手も上がったと覚える。元が無ければ null。
         */
        fun parentOf(move: Move): String? = if (move.label == null) null else undecided(move)?.let { keyWith(move, it) }

        private val choicesOn = rule.choices

        /**
         * 選択肢を決めていない発動の、鍵の選択肢の欄（選び方の守り）：することが2つ以上ありうるカードなら、そのカードのある領域
         * （手札で発動する効果と、場で発動する効果を分ける）。ほかは null。
         */
        private fun undecided(move: Move): String? {
            val card = move.card ?: return null
            if (!choicesOn || !textOf(card.card).manyUses) return null
            return "?" + (state.locationOf(card)?.zone?.name ?: "")
        }

        private fun keyWith(move: Move, label: String?): String =
            CpuMoveMemory.keyOf(move.subject?.card?.id ?: "-", move.key.substringBefore(':'), label, phase, oppMonsters, ownMonsters, lowLife)

        private val countsOn = rule.counts

        /**
         * 数の守り（[CpuMemoryRule.counts]）：手のカード（自分のカード）の効果の文の数の元ごとの、いまの数（領域の枚数はどちらの
         * 席にも見えている。カウンターは、CPU が知ってよいカードの上のものだけ）。決まりが使わないとき・元が無いときは null。
         */
        fun counts(move: Move): IntArray? {
            if (!countsOn) return null
            // 発動の手だけ（召喚・セット・表示形式の変更は、カードの効果をいま処理しない）。
            val sources = textOf(move.card?.card ?: return null).sources
            if (sources.isEmpty()) return null
            return IntArray(sources.size) { i ->
                val src = sources[i]
                val p = if (src.self) me else opponent
                val kind = src.counters
                minOf(src.cap, src.zones.sumOf { z ->
                    val cards = zoneCards(p, z)
                    if (kind == null) cards.size else cards.sumOf { c -> if (CpuSight.knows(state, c, aiIndex)) kind.countOn(c) else 0 }
                })
            }
        }
    }

    /** 覚えの守りが読む、自分のカードの文（カードの定義ごと。この CPU、つまり1つの対戦の間だけ）。 */
    private val memoryTexts = java.util.IdentityHashMap<CardDef, CpuMemoryText>()

    private fun textOf(def: CardDef): CpuMemoryText = synchronized(memoryTexts) { memoryTexts.getOrPut(def) { CpuMemoryText(def) } }

    private fun zoneCards(p: PlayerState, zone: ZoneType): List<CardInstance> = when (zone) {
        ZoneType.MONSTER_ZONE -> p.monsterZones.filterNotNull()
        ZoneType.SPELL_TRAP_ZONE -> p.spellTrapZones.filterNotNull()
        ZoneType.FIELD -> p.monsterZones.filterNotNull() + p.spellTrapZones.filterNotNull()
        ZoneType.HAND -> p.hand
        ZoneType.DECK -> p.deck
        ZoneType.GRAVEYARD -> p.graveyard
        ZoneType.BANISHED -> p.banished
    }

    /**
     * [queue0] を前から試して、いちばん点数の上がる手を選ぶ（[decideMainMove] の中身）。[pre] は、試したことにする手（覚えで
     * 外した手。試す数の上限には数えない）。[base] は何もしない盤面の点数と相手のライフ。[seen] があれば、試した手を覚えの形で
     * 入れる（鍵は [keys]）。[scored] があれば、試した手を全部入れる（深い読み）。[race] は [base] を読んだときの決め。画面に順番を
     * 譲っている間に自分の番でなくなったら null。
     */
    private suspend fun searchMoves(
        pending: List<Move>, queue0: List<Move>, pre: List<String>, played: Map<Any, Int>, movesLeft: Int,
        base: Pair<Double, Int>, unitsAtStart: Long, seen: MutableList<CpuMoveMemory.Tried>?, scored: MutableList<Scored>?,
        keys: MemoryKeys?, race: CpuJudge.RaceGate?
    ): Found? {
        val (baseScore, baseLife) = base
        val tried = ArrayList<String>(pre)
        val discovered = ArrayList<Move>()
        val queue = ArrayDeque(queue0)
        var best: Move? = null
        var bestLabel: String? = null
        var bestGain = 0.0
        val workAtStart = sandbox.work
        while (queue.isNotEmpty()) {
            if (tried.size - pre.size >= tuning.lookAhead || sandbox.work - workAtStart >= whatIfWorkPerDecision * tuning.workScale ||
                meter.units - unitsAtStart >= scoreWorkPerDecision * tuning.workScale
            ) break
            if (budget?.take() == false) break
            val move = queue.removeFirst()
            if (pauseMillis > 0) {
                yield()
                if (!stillMine()) return null
            }
            tried += move.key
            val log = move.card?.takeIf { move.label == null }?.let { EffectChoiceLog(it) }
            val toAttack = move.turns?.takeIf { state.phase == Phase.MAIN1 }
            val result = sandbox.look(
                { st -> AiInteraction(st, aiIndex, nested = true, forced = move.card?.let { c -> move.label?.let { ForcedEffect(c, it) } }, choices = log, tuning = tuning) },
                { move.act(this, state.players[aiIndex]) }
            ) {
                val idle = toAttack?.takeIf { !it.faceDown && it.position == Position.ATTACK && !hasProfitableStrike(it) }
                CpuJudge.score(this, aiIndex, sandbox.flow, idle?.let { setOf(it) } ?: emptySet(), meter, tuning, race) to opponentLife()
            }
            if (log != null && log.options.size > 1) {
                // ほかの選択肢を選ぶ手。この判断の残りで、すぐ次に試す。
                val others = log.options.filter { it != log.picked }.map { move.choosing(it) }
                    .filter { found -> pending.none { it.key == found.key } && discovered.none { it.key == found.key } }
                discovered += others
                others.asReversed().forEach { queue.addFirst(it) }
            }
            if (result == null) continue
            val label = move.label ?: log?.picked
            val gain = result.first - baseScore
            val drop = baseLife - result.second
            var need = move.minGain
            val times = played[repeatKey(move)] ?: 0
            if (times >= REPEAT_FREE) {
                val finishes = drop > 0 && ceil(baseLife.toDouble() / drop) <= movesLeft
                if (!finishes) need = if (times >= REPEAT_MAX) Double.POSITIVE_INFINITY else max(need, REPEAT_GAIN)
            }
            if (seen != null && keys != null) for (key in listOfNotNull(keys.of(move), keys.parentOf(move))) {
                seen += CpuMoveMemory.Tried(key, gain, drop, keys.threat, keys.counts(move))
            }
            scored?.add(Scored(move, label, gain, need))
            if (gain < need) continue
            val better = best == null || gain > bestGain + TIE ||
                (gain >= bestGain - TIE && move.winsTies && !best.winsTies)
            if (better) {
                best = move
                bestLabel = label
                bestGain = gain
            }
        }
        return Found(best, bestLabel, bestGain, tried, discovered)
    }

    /**
     * 覚えの影の確かめ（[shadow] があるときだけ。調べもの用）：覚えが手を外した判断で、外さずに全部を試したら何を選ぶかを読み、
     * 覚えの選んだ手（[memKey]・[memGain]）と一緒に渡す。判断はもう決まっているので、ここで試す「もしも」は判断を変えない
     * （判断の上限は判断ごとに数え直す）。読みの中の CPU と、深い読みの判断では読まない。
     */
    private suspend fun shadowCheck(
        pending: List<Move>, played: Map<Any, Int>, movesLeft: Int, memKey: String?, memGain: Double, skipped: List<String>, board: MemoryBoard?
    ) {
        val hook = shadow ?: return
        if (budget != null || memoryShared || deepOn) return
        val keys = tuning.memory?.let { MemoryKeys(it, board) } ?: return
        val race = raceGate()
        val base = sandbox.read { CpuJudge.score(this, aiIndex, meter = meter, tuning = tuning, race = race) to opponentLife() } ?: return
        val full = searchMoves(pending, pending, emptyList(), played, movesLeft, base, meter.units, null, null, null, race) ?: return
        val fullKey = full.best?.let { keys.of(it) }
        hook(MemoryShadow(
            state.phase, state.turn, opponent.life, me.life, memKey, if (memKey == null) 0.0 else memGain, fullKey,
            if (fullKey == null) 0.0 else full.gain, full.best != null && full.best.key in skipped, skipped.size,
            full.best?.subject?.card?.name
        ))
    }

    // -----------------------------------------------------------------------
    // このターンに勝てるかの確かめ（CpuLethal.kt）
    // -----------------------------------------------------------------------

    /**
     * 攻撃だけの決着に関わる盤面の印：自分のモンスター（表示・攻撃力・攻撃したか・表示を変えたか）、手札のモンスター、通常召喚を
     * 使ったか、相手のモンスター（ゾーンごとの表示・裏側か。表側なら、どのカードかと攻撃力）、相手のライフ、両方の表側の魔法・罠。
     * 伏せたカードと、相手の裏側のカードが何かは入れない（相手は応答しないとして確かめるので、伏せが増えても答えは変わらない。
     * 裏側の中身は CPU は知らない）。
     */
    private fun lethalSignature(): String {
        fun mon(c: CardInstance) = c.uid + c.position + c.faceDown + c.atkValue + c.hasAttacked + c.positionChangedThisTurn
        val opp = opponent
        return listOf(
            me.monsters.joinToString(",") { mon(it) },
            me.hand.filter { it.card.kind == CardKind.MONSTER }.joinToString(",") { it.uid },
            me.normalSummonUsed.toString(),
            opp.monsterZones.indices.joinToString(",") { z ->
                val c = opp.monsterZones[z] ?: return@joinToString "-"
                "$z" + c.position + c.faceDown + (if (c.faceDown) "" else c.uid + c.atkValue)
            },
            opp.life.toString(),
            state.players.joinToString(";") { p -> p.spellsAndTraps.filter { !it.faceDown }.joinToString(",") { it.uid } },
            "${state.turn}/${state.phase}"
        ).joinToString("|")
    }

    /**
     * 確かめに渡すもの（デュエルを動かす糸で作る。本物のエンジンに、表示を変えられるか・通常召喚できるかを尋ねる）。確かめない
     * とき（決まりが無い・メインフェイズ1でない・最初のターン・読みの中・確かめた盤面のまま）は null。[reuse] が同じ盤面の印なら
     * それを使う（手の間の待ちに先に作ったもの。待ちの間に盤面は変わらない）。
     */
    private fun lethalInputs(reuse: LethalInputs?): LethalInputs? {
        val rule = tuning.lethal ?: return null
        if (budget != null || state.phase != Phase.MAIN1 || state.turn <= 1) return null
        // 自分のモンスターが攻撃そのものをできないと分かっている間は、確かめない（[CpuLethalRule.lock]）。
        if (rule.lock && attackLock) {
            lethalStats[8]++
            return null
        }
        val sig = lethalSignature()
        if (sig == lethalSig) return null
        val capLeft = rule.cap - lethalUsedThisTurn
        val workLeft = if (rule.work == Long.MAX_VALUE) Long.MAX_VALUE else rule.work - lethalWorkThisTurn
        if (reuse != null && reuse.sig == sig && reuse.capLeft == capLeft && reuse.workLeft == workLeft) return reuse
        val t0 = System.nanoTime()
        try {
            val my = me
            val opp = opponent
            val ready = my.monsters.filter { !it.faceDown && it.position == Position.ATTACK && !it.hasAttacked }
            val turnable = my.monsters.filter { (it.faceDown || it.position != Position.ATTACK) && ask { canChangePosition(it, my) } }
            val summonable = if (my.normalSummonUsed) emptyList() else
                my.hand.filter { it.card.kind == CardKind.MONSTER && ask { canNormalSummon(it, my, false) } }.sortedByDescending { it.card.atk }
            // 1：足し算だけの見込み。届かなければ「もしも」は使わない。
            val bound = ready.sumOf { it.atkValue.toLong() } + turnable.sumOf { it.atkValue.toLong() } + (summonable.firstOrNull()?.card?.atk?.toLong() ?: 0L)
            if (bound < opp.life || capLeft <= 0 || workLeft <= 0L) return LethalInputs(sig, emptyList(), capLeft, workLeft)
            // 2：手順を少ない順に。守りを崩さない順：何もしない → 通常召喚1回（攻撃力の高い順） → 表示の変更 → 召喚と表示の変更。
            val turns = turnable.map { LethalStep(false, it) }
            val plans = ArrayList<List<LethalStep>>()
            plans += emptyList<LethalStep>()
            for (m in summonable) plans += listOf(LethalStep(true, m))
            if (turns.isNotEmpty()) plans += turns
            if (turns.isNotEmpty()) for (m in summonable) plans += listOf(LethalStep(true, m)) + turns
            val life = opp.life.toLong()
            // 永続効果込みの攻撃力・守備力（[CpuLethalRule.beatable] の上限は、書かれている値と効果込みの値の大きいほうで比べる）。
            val atkNow = java.util.IdentityHashMap<CardInstance, Int>()
            val defNow = java.util.IdentityHashMap<CardInstance, Int>()
            if (rule.beatable) {
                for (m in ready + turnable) atkNow[m] = ask { atkOf(m) }
                for (m in opp.monsters) if (!m.faceDown) if (m.position == Position.ATTACK) atkNow[m] = ask { atkOf(m) } else defNow[m] = ask { defOf(m) }
            }
            val reach = plans.filter { plan ->
                fun attackers(atkOf: (CardInstance) -> Int): List<Long> =
                    ready.map { atkOf(it).toLong() } + plan.map { st -> if (st.summon) st.card.card.atk.toLong() else atkOf(st.card).toLong() }
                CpuLethal.damageBound(attackers { it.atkValue }, opp) >= life && (!rule.beatable ||
                    CpuLethal.beatableBound(attackers { it.atkValue }, opp) >= life ||
                    CpuLethal.beatableBound(attackers { atkNow[it] ?: it.atkValue }, opp, { atkNow[it] ?: it.atkValue }, { defNow[it] ?: it.defValue }) >= life)
            }
            return LethalInputs(sig, reach, capLeft, workLeft)
        } finally {
            val d = System.nanoTime() - t0
            listNanos += d
            queryNanos += d
        }
    }

    /**
     * 写しの盤面で手順 [plan] を打ち、勝てるか。[cost] があれば、状態の読みを数え、上限に届いたらその場でやめる（勝てないとする）。
     * 攻撃が1度も宣言できず、自分のモンスターが攻撃そのものをできないと分かったら、[look] に書く。
     */
    private fun tryLethal(plan: List<LethalStep>, cost: DeepBudget?, look: LethalLook): Boolean {
        cost?.begin()
        try {
            return sandbox.look(
                { st -> AiInteraction(st, aiIndex, nested = true, forced = null, tuning = tuning) },
                { if (!playLethal(plan) && tuning.lethal?.lock == true && CpuLethal.attackLocked(this, aiIndex)) look.locked = true },
                reads = cost?.let { c -> { _: Any -> c.read() } }
            ) { state.finished && state.winnerIndex == aiIndex } == true
        } catch (e: DeepBudgetSpent) {
            return false
        } finally {
            cost?.end()
        }
    }

    /** 確かめの結果を本物の判断で使う（デュエルを動かす糸で）：確かめた盤面の印・使った「もしも」と手間・見つけた手順を書く。 */
    private fun useLethal(lethal: LethalInputs, decision: MainDecision) {
        val look = decision.lethal ?: LethalLook()
        lethalSig = lethal.sig
        lethalUsedThisTurn += look.forks
        lethalWorkThisTurn += look.work
        lethalStats[0]++
        if (lethal.plans.isNotEmpty()) lethalStats[1]++
        lethalStats[2] += look.forks.toLong()
        if (look.plan == null && (look.spent || lethal.plans.size > look.forks)) lethalStats[5]++
        if (look.spent) lethalStats[6]++
        if (look.locked) {
            attackLock = true
            lethalStats[7]++
        }
        val plan = look.plan ?: return
        lethalStats[3]++
        lethalPlan = LethalPlan(state.turn, ArrayDeque(plan.drop(1)), plan.firstOrNull())
    }

    /** 手順の次の手（[move] が null なら、手順を打ち終えた：メインフェイズ1を終える）。 */
    private class LethalNext(val move: Move?)

    /**
     * 勝てる手順を打っている途中なら、その次の手。手順が無い・このターンのメインフェイズ1でないなら null。前に打った手が思った
     * とおりにならなかった（相手の応答など）か、次の手が打てないなら、手順を捨てて null（この盤面でもう一度確かめる）。
     */
    private fun lethalNext(): LethalNext? {
        val p = lethalPlan ?: return null
        if (p.turn != state.turn || state.phase != Phase.MAIN1 || budget != null) return null
        val last = p.last
        val my = me
        fun attacking(c: CardInstance) = my.monsters.any { it === c } && !c.faceDown && c.position == Position.ATTACK
        if (last != null && !attacking(last.card)) return lethalBroken()
        val step = p.steps.removeFirstOrNull() ?: return LethalNext(null)
        val legal = if (step.summon) !my.normalSummonUsed && my.hand.any { it === step.card } && ask { canNormalSummon(step.card, my, false) }
        else my.monsters.any { it === step.card } && ask { canChangePosition(step.card, my) }
        if (!legal) return lethalBroken()
        p.last = step
        lethalStats[4]++
        return LethalNext(lethalMove(step))
    }

    private fun lethalBroken(): LethalNext? {
        lethalPlan = null
        lethalSig = ""
        return null
    }

    /** 手順の1手を、メインフェイズの手にする（候補の一覧の手と同じ打ち方）。 */
    private fun lethalMove(step: LethalStep): Move = if (step.summon) {
        Move("summon:${step.card.uid}", AiStep.SUMMON, tuning.weights.minGain, summons = step.card) { p -> normalSummon(step.card, p, false) }
    } else {
        Move("position:${step.card.uid}", AiStep.SUMMON, tuning.weights.minGain, turns = step.card) { p -> changePosition(step.card, p) }
    }

    /**
     * 写しの盤面（[this]）で、手順 [plan] を打ち、バトルフェイズに進んで、決まった攻撃の決まりで攻撃する。攻撃を1度でも宣言したか
     * （バトルフェイズの前に終わったときも true：攻撃できないとは言えない）を返す。
     */
    private suspend fun GameEngine.playLethal(plan: List<LethalStep>): Boolean {
        val p = state.players[aiIndex]
        for (step in plan) {
            if (step.summon) normalSummon(step.card, p, false) else changePosition(step.card, p)
            if (state.finished || state.turnPlayerIndex != aiIndex) return true
        }
        var guard = 0
        while (!state.finished && state.turnPlayerIndex == aiIndex && state.phase != Phase.BATTLE && guard++ < 4) {
            if (state.phase == Phase.MAIN2 || state.phase == Phase.END) return true
            advancePhase()
        }
        guard = 0
        while (!state.finished && state.phase == Phase.BATTLE && state.turnPlayerIndex == aiIndex && guard++ < 12) {
            val (a, t) = CpuLethal.nextStrike(this, aiIndex) ?: return guard > 1
            declareAttack(a, t)
        }
        return true
    }

    // -----------------------------------------------------------------------
    // 深い読み（d1）
    // -----------------------------------------------------------------------

    /**
     * メインフェイズの深い読み（d1）。1手先読み（[decideMainMove]）で試した手のうち、点数の上がり幅の大きい
     * [CpuDepth.width] 手と「このメインフェイズはここでやめる」を、それぞれ写しの盤面で打ち、ターンの残りを打って
     * （[rollout]）、その先の点数で比べる。1手先読みが選んだ手（打つ手が無ければ「やめる」）より [CpuDepth.margin] 以上
     * 良い手があれば、その手にする。読みが1本でも使えなければ（例外・答え手が待った・上限に届いた）、1手先読みの手のまま。
     *
     * 候補にしない手：同じ効果を [REPEAT_MAX] 回打った手（もう打たない）、繰り返しの上がり幅が足りない手、
     * 罠（自分のメインフェイズに使う上がり幅 [CpuWeights.trapHold] に届かないもの）。ほかの手は、上がり幅が [CpuWeights.minGain]
     * に届かなくても読む（次の手の支度になる手）。
     */
    private suspend fun deepMain(
        oneMove: MainDecision, scored: List<Scored>, race: CpuJudge.RaceGate?,
        /** 読みの深さ（既定は [CpuTuning.depth]。ターンの山場の読みでは [CpuTurning.depth]）と、手間の上限が固いか（[DeepBudget.hard]）。 */
        d: CpuDepth = tuning.depth, hard: Boolean = false
    ): MainDecision {
        val left = minOf(d.decisionSims, d.turnSims - deepUsedThisTurn)
        val workLeft = minOf(d.decisionWork, d.turnWork - deepWorkThisTurn)
        if (left <= 0 || workLeft <= 0) return oneMove
        val eligible = scored.filter { s ->
            s.gain >= s.need || (s.need == s.move.minGain && s.move.minGain == tuning.weights.minGain)
        }
        val pool = eligible.sortedByDescending { it.gain }.take(d.width).toMutableList()
        oneMove.move?.let { chosen -> if (pool.none { it.move === chosen }) scored.firstOrNull { it.move === chosen }?.let { pool += it } }
        // 1手先読みに打つ手が無く、読む手も無い：読まない。
        if (pool.isEmpty()) return oneMove
        deepStats.decisions++
        val budget = DeepBudget(left, workLeft, hard)
        val startedAt = System.nanoTime()
        try {
            if (!breatheBeforeRollout()) return MainDecision(null, aborted = true)
            val stop = rollout(budget, race, d = d) { inner, end -> inner.finishTurn(HashMap(turnPlayed), skip = true, endTurn = end) }
                ?: return fallBack(oneMove, budget)
            var bestScore = stop
            var bestPick: Scored? = null
            var baseScore = if (oneMove.move == null) stop else Double.NaN
            for (s in pool) {
                if (!breatheBeforeRollout()) return MainDecision(null, aborted = true)
                val forced = s.move.card?.let { c -> s.label?.let { ForcedEffect(c, it) } }
                val played = HashMap(turnPlayed).also { m -> val k = repeatKey(s.move); m[k] = (m[k] ?: 0) + 1 }
                val value = rollout(budget, race, forced, d) { inner, end ->
                    s.move.act(this, state.players[aiIndex])
                    inner.finishTurn(played, skip = false, endTurn = end)
                } ?: return fallBack(oneMove, budget)
                if (s.move === oneMove.move) baseScore = value
                onDeep?.invoke("  rollout ${s.move.key} -> ${"%.0f".format(value)}")
                if (value > bestScore + TIE) {
                    bestScore = value
                    bestPick = s
                }
            }
            onDeep?.invoke("main ${state.phase} one=${oneMove.move?.key} stop=${"%.0f".format(stop)} " +
                pool.joinToString(" ") { "${it.move.key}(gain=${"%.0f".format(it.gain)})" } + " best=${bestPick?.move?.key} ${"%.0f".format(bestScore)} base=${"%.0f".format(baseScore)} used=${budget.used}")
            if (budget.exhausted) return fallBack(oneMove, budget)
            val base = if (baseScore.isNaN()) return fallBack(oneMove, budget) else baseScore
            val pickScore = bestScore
            if (pickScore <= base + d.margin) return oneMove
            val pick = bestPick
            if (pick == null) {
                // 「やめる」がいちばん良い。1手先読みが打つ手を選んでいたときだけ、このメインフェイズを終える。
                if (oneMove.move == null) return oneMove
                deepStats.switched++
                return MainDecision(null, tried = oneMove.tried, discovered = oneMove.discovered, stop = true)
            }
            if (pick.move === oneMove.move) return oneMove
            deepStats.switched++
            return MainDecision(pick.move, pick.label, oneMove.tried, oneMove.discovered)
        } finally {
            deepUsedThisTurn += budget.used
            deepWorkThisTurn += budget.work
            deepStats.record(budget)
            deepStats.nanos += System.nanoTime() - startedAt
            deepStats.samples?.add(longArrayOf(System.nanoTime() - startedAt, budget.used.toLong(), budget.work, CpuJudge.boardWeight(state).toLong(), deepStats.rollouts))
        }
    }

    // -----------------------------------------------------------------------
    // ターンの山場だけ深く読む（t1 の T3：[CpuFocus.turning]）
    // -----------------------------------------------------------------------

    /**
     * メインフェイズの判断の山場の印（[TurningSign]）を1手先読みの点数（[scored]）から読み、[t] の印が出ていれば、その判断を
     * [CpuTurning.depth] で固い上限のもとに深く読む（[deepMain]）。出ていなければ1手先読みの手のまま。
     */
    private suspend fun turningMain(oneMove: MainDecision, scored: List<Scored>, t: CpuTurning, race: CpuJudge.RaceGate?): MainDecision {
        // いちばん良い手と次の手（「やめる」は 0）。上がる見込みのある手（上がり幅が 0 より大きく、要る幅が有限）だけを並べる。
        val values = scored.filter { it.gain > 0.0 && it.need.isFinite() }.map { it.gain }.sortedDescending()
        val close = values.isNotEmpty() && values[0] - (values.getOrNull(1) ?: 0.0) <= t.closeMargin
        if (!(close && TurningSign.CLOSE in t.signs)) return oneMove
        return deepMain(oneMove, scored, race, t.depth, hard = true)
    }

    /**
     * 攻撃の判断の山場の印を、直前の [chooseStrike] が並べた攻撃の値から読み、[t] の印が出ていれば、その判断を [CpuTurning.depth] で
     * 固い上限のもとに深く読む（[deepStrike]）。出ていなければ1手先読みの攻撃のまま。画面に順番を譲っている間に自分の番で
     * なくなったら null。
     */
    private suspend fun turningStrike(one: Strike?, heldBack: Set<CardInstance>, t: CpuTurning): StrikePick? {
        // いちばん良い攻撃と次の攻撃（「もう攻撃しない」は 0）の差。相手のライフを0にできる攻撃があれば迷わない。
        val values = listOf(strikeBest, strikeSecond, 0.0).sortedDescending()
        val close = strikeCount > 0 && values[0] - values[1] <= t.closeMargin && strikeBest < CpuJudge.WIN
        if (!(close && TurningSign.CLOSE in t.signs)) return StrikePick(one)
        return deepStrike(one, heldBack, t.depth, hard = true)
    }

    /** 深い読みを使わず、1手先読みの手のままにする（読みが使えなかった）。 */
    private fun fallBack(oneMove: MainDecision, budget: DeepBudget): MainDecision {
        if (budget.exhausted) deepStats.exhausted++ else deepStats.failed++
        return oneMove
    }

    /** 画面で打つときは、読みの1本ごとに画面へ順番を譲る。譲っている間に自分の番でなくなったら false。 */
    private suspend fun breatheBeforeRollout(): Boolean {
        if (pauseMillis > 0) yield()
        return stillMine()
    }

    /**
     * 深い読みの1本（d1）：写しの盤面で [first]（最初の手と、ターンの残り）を打ち、[CpuDepth.plies] が 2 なら相手の次のターンを
     * 打って、自分の点数（[CpuJudge.score]）を返す。[first] は、ターンの残りを打つ CPU（いまの CPU のやり方、深く読まない）と、
     * ターンを終えるか（相手のターンまで読むか）を受け取る。
     *
     * 写しの中の相手の席は、いまの CPU のやり方で答え、打つ（相手の見えないカードは中身の無い代わりのカード）。相手の次のターンには、
     * 相手の手札の代わりのカード1枚を、出しそうなモンスター（[CpuStandIns.guessedMonster]：攻撃力 1500、効果なし）とみなす
     * （[CpuJudge.incoming] の見込みと同じ）。読めなかった（例外・答え手が待った）なら null。読みの途中で手間か「もしも」の上限に
     * 届いた（[DeepBudget.hasRoom]：読みの中の CPU はそこで打つのをやめる）とき、固い上限（[DeepBudget.hard]）に読みの途中で
     * 届いたときも null。
     *
     * [race] は、読む前の盤面で決めた、デッキの残りの差を数えるか（どの読みの終わりの点数にも同じものを使う）。
     */
    private fun rollout(
        budget: DeepBudget,
        race: CpuJudge.RaceGate?,
        forced: ForcedEffect? = null,
        /** 読みの深さ（既定は [CpuTuning.depth]。ターンの山場の読みでは [CpuTurning.depth]）。 */
        d: CpuDepth = tuning.depth,
        first: suspend GameEngine.(inner: AiController, endTurn: Boolean) -> Unit
    ): Double? {
        // 読みの中で残りの手を打つ CPU（深く読まない）。いつも深く読む CPU では [CpuTuning.shallow] そのもの。
        val shallow = if (d === tuning.depth) tuning.shallow() else tuning.copy(lookAhead = d.policySims, depth = CpuDepth.OFF)
        val reply = CpuTuning(lookAhead = d.replySims)
        val replies = d.plies >= 2
        if (!budget.take()) return null
        val startedAt = System.nanoTime()
        val workBefore = sandbox.work
        // 調べものの行には、読みの中で増えたログだけを出す（読みの前のログは見ない。D1-R8）。
        var logFrom = 0
        var rolloutWork = 0L
        budget.begin()
        val value = try {
            sandbox.look(
                { st -> AiInteraction(st, aiIndex, false, forced, null, shallow) },
                {
                    logFrom = state.log.size
                    val inner = AiController(this, aiIndex, tuning = shallow).also {
                        it.budget = budget
                        // 対戦の中の覚え：読みの中の自分の CPU は、外の CPU の覚えを読むだけ（書かない）。
                        it.moveMemory = this@AiController.moveMemory
                        it.memoryShared = true
                    }
                    first(inner, replies)
                    if (replies && !state.finished && state.turnPlayerIndex != aiIndex && budget.hasRoom()) {
                        val opp = state.players[1 - aiIndex]
                        val guess = CpuStandIns.guessSummon(opp)
                        // メインフェイズの手を試さない相手（[CpuDepth.replySims] が 0）は、見込みのモンスターをそのまま出す。
                        if (d.replySims <= 0 && guess != null) {
                            if (state.phase == Phase.DRAW) advancePhase()
                            if (state.phase == Phase.MAIN1 && state.turnPlayerIndex == opp.index && canNormalSummon(guess, opp, false)) {
                                normalSummon(guess, opp, false)
                            }
                        }
                        AiController(this, 1 - aiIndex, tuning = reply).also { it.budget = budget }.playTurn()
                    }
                },
                opponent = { st -> AiInteraction(st, 1 - aiIndex, false, null, null, reply) },
                blind = !peekInRollouts,
                reads = { budget.read() }
            ) {
                // 手間の上限に届いて途中でやめた読みは、点数を読まない（使わない）。
                if (budget.exhausted) null else {
                    onDeep?.let { it("    leaf: " + state.log.drop(logFrom).takeLast(14).joinToString(" | ")) }
                    CpuJudge.score(this, aiIndex, tuning = tuning, race = race)
                }
            }
        } catch (e: DeepBudgetSpent) {
            // 固い上限（[DeepBudget.hard]）に、エンジンの処理の途中で届いた。写しはどの段も片付いている（CpuSandbox の finally）。
            null
        } finally {
            // 読み1本の手間の全部（読みの中の CPU の「もしも」の中の読みも、見張りが数えている）。
            rolloutWork = budget.end()
        }
        val nanos = System.nanoTime() - startedAt
        deepStats.rollouts++
        deepStats.slowestRolloutNanos = max(deepStats.slowestRolloutNanos, nanos)
        deepStats.heaviestRolloutWork = max(deepStats.heaviestRolloutWork, rolloutWork)
        deepStats.rolloutSamples?.add(longArrayOf(nanos, sandbox.work - workBefore, if (budget.exhausted) 1L else 0L, rolloutWork))
        // 手間の上限に届いた読み（途中でやめた読み）は使わない。
        return if (budget.exhausted) null else value
    }

    /**
     * 写しの盤面（[this]）で、自分の [monster] に、いま攻撃するとして得になる攻撃があるか（バトルフェイズの [chooseStrike] と
     * 同じ値の付け方。盤面をバトルフェイズに見立てて読み、読み終えたら戻す）。
     */
    private fun GameEngine.hasProfitableStrike(monster: CardInstance): Boolean {
        val phase = state.phase
        try {
            state.phase = Phase.BATTLE
            val options = buildList {
                if (canAttackDirectlyWith(monster)) add(null)
                addAll(attackTargets())
            }
            return options.any { target -> (strikeValueOn(this, monster, target) ?: 0.0) > 0.0 }
        } finally {
            state.phase = phase
        }
    }

    /** 写しの盤面の、相手のライフ。 */
    private fun GameEngine.opponentLife(): Int = state.players[1 - aiIndex].life

    /**
     * 試す手の候補を、この順に並べる（1つの判断では前から [MAX_SIMS_PER_DECISION] 個まで試し、残りは次の判断で試す）：
     * 1. 発動（罠以外）：効果の文から読んだ値の大きいものから [MAX_ACTIVATION_SIMS] 枚まで。
     * 2. 通常召喚：リリースの要らない（またはリリースする価値のある）攻撃力の高いモンスター2体の表と、召喚されて働く
     *    効果を持つモンスターの表、それに守備力が攻撃力より高いか、相手の見えている攻め手に攻撃力で負けるモンスター1体の
     *    セット。
     * 3. 表示形式の変更：メインフェイズ1は守備表示・裏側のモンスターを攻撃表示に（このターンに攻撃するため）、
     *    メインフェイズ2は攻撃表示のモンスターのうち、相手の見えている攻め手に攻撃力で負けるもの、守備力のほうが高いもの、
     *    次のターンに相手が出しそうなモンスター（攻撃力 [CpuStandIns.GUESSED_STAT]）に負けるものを守備表示に
     *    （レビュー b6 の R2-3：見えている攻め手がいないと、攻撃力 0 の壁も攻撃表示のまま残していた）。
     * 4. 罠：自分のメインフェイズに使うのは、よほど得なときだけ（[TRAP_HOLD]）。1枚まで。
     *
     * 表示形式の変更は、点数が上がるかを試して決める（候補にするだけ）。
     *
     * 対戦の中の覚えを使う CPU なら、覚えの守りが読む盤面の攻撃力（[MemoryBoard]）も一緒に読む。
     */
    private fun mainMoves(spent: Set<String>): Listed {
        val moves = ArrayList<Move>()
        fun add(move: Move) {
            if (move.key !in spent && moves.none { it.key == move.key }) moves += move
        }
        val activatable = ask { activatableCards(me) }
        val (traps, others) = activatable.partition { it.card.kind == CardKind.TRAP }
        for (card in others.sortedByDescending { staticValue(it) }.take(tuning.activationSims)) {
            add(Move("activate:${card.uid}", AiStep.ACTIVATE, tuning.weights.minGain, card = card) { p -> activateCard(card, p) })
        }

        // 相手の表のモンスターのいちばん高い攻撃力。守備表示でも、次のターンに攻撃表示にして攻めてくる（レビュー b7 の C）。
        val foes = opponent.monsters.filter { !CpuSight.blindFaceDown(state, it, aiIndex) }.map { it to ask { atkOf(it) } }
        val threat = foes.maxOfOrNull { it.second }
        val monsters = me.hand.filter { it.card.kind == CardKind.MONSTER }
            .filter { it.card.tributesRequired == 0 || tributeWorthIt(it) }
        val faceUp = monsters.filter { ask { canNormalSummon(it, me, false) } }
        // リリースの要らないモンスターの強い2体と、リリースして出すモンスターのいちばん強い1体（レビュー b7 の A：攻撃力の
        // 高い順に2体だけだと、リリースの要る2体で埋まり、このターンの打点に数えているリリースの要らないモンスターを試さなかった）。
        val (plain, tributed) = faceUp.partition { it.card.tributesRequired == 0 }
        val chosen = plain.sortedByDescending { it.card.atk }.take(2) +
            tributed.sortedByDescending { it.card.atk }.take(1) + faceUp.filter { summonTrigger(it) }
        for (monster in chosen) {
            add(Move("summon:${monster.uid}", AiStep.SUMMON, tuning.weights.minGain, summons = monster) { p -> normalSummon(monster, p, false) })
        }
        monsters
            .filter { it.card.def > it.card.atk || (threat != null && threat > it.card.atk) || !ask { canNormalSummon(it, me, false) } }
            .filter { ask { canNormalSummon(it, me, true) } }
            .maxByOrNull { max(it.card.def, it.card.atk) }
            ?.let { monster ->
                add(Move("set:${monster.uid}", AiStep.SUMMON, tuning.weights.minGain, winsTies = monster.card.def > monster.card.atk, summons = monster) { p ->
                    normalSummon(monster, p, true)
                })
            }

        val turnable = ArrayList<CardInstance>()
        for (monster in me.monsters) {
            val faceUpAttack = !monster.faceDown && monster.position == Position.ATTACK
            val useful = when (state.phase) {
                Phase.MAIN1 -> !faceUpAttack && state.turn > 1
                else -> faceUpAttack && ask { atkOf(monster) }.let { atk ->
                    (threat != null && threat > atk) || atk < ask { defOf(monster) } || atk < CpuStandIns.GUESSED_STAT
                }
            }
            if (useful && ask { canChangePosition(monster, me) }) {
                // 表示形式の変更（裏側からは反転召喚）。見せ方は召喚と同じ種類の手。
                turnable += monster
                add(Move("position:${monster.uid}", AiStep.SUMMON, tuning.weights.minGain, turns = monster) { p -> changePosition(monster, p) })
            }
        }

        // 罠は相手のターンの応答に残しておく価値があるので、自分のメインフェイズにはよほど得なときだけ。
        traps.maxByOrNull { staticValue(it) }?.let { card ->
            add(Move("activate:${card.uid}", AiStep.ACTIVATE, tuning.weights.trapHold, card = card) { p -> activateCard(card, p) })
        }
        val board = tuning.memory?.let { rule ->
            MemoryBoard(
                threat = if (rule.threat || rule.threatDrop) foes.filter { !it.first.faceDown }.maxOfOrNull { it.second } ?: 0 else 0,
                // 忘れている攻め手の手が候補に無ければ、読むまでもない（どのみち何も外さない）。
                reach = rule.reach && state.phase == Phase.MAIN1 && state.turn > 1 &&
                    MemoryKeys(rule, null).let { keys -> moves.any { it.readiesAttack && moveMemory.isForgotten(keys.of(it), rule) } } &&
                    attacksReach(turnable, plain, foes)
            )
        }
        return Listed(moves, board)
    }

    /**
     * このターンに攻撃に出せる自分のモンスターを全部出せば、相手のライフに届きうるか（[CpuMemoryRule.reach]。足し算だけの上限：
     * [CpuLethal.damageBound]）。出せるのは、攻撃表示でまだ攻撃していないもの、攻撃表示にできるもの（[turnable]）、手札から通常召喚
     * できるリリースの要らないもの（[summonable]）のうちいちばん高い1体。[foes] は相手の見えているモンスターとその攻撃力。
     */
    private fun attacksReach(turnable: List<CardInstance>, summonable: List<CardInstance>, foes: List<Pair<CardInstance, Int>>): Boolean {
        val ready = me.monsters.filter { !it.faceDown && it.position == Position.ATTACK && !it.hasAttacked }
        val attackers = (ready + turnable).map { ask { atkOf(it) }.toLong() } + listOfNotNull(summonable.maxOfOrNull { it.card.atk }?.toLong())
        val bound = CpuLethal.damageBound(attackers, opponent, attacksFaceDown = true) { m -> foes.firstOrNull { it.first === m }?.second ?: m.atkValue }
        return bound >= opponent.life
    }

    /** 効果の文から読んだ、いちばん良い効果の値（試す順を決めるだけに使う）。 */
    private fun staticValue(card: CardInstance): Double {
        val effect = card.card.effect ?: return 0.0
        return effect.clauses.indices.maxOfOrNull { CpuEffectSense.clauseValue(effect, it, aiIndex, aiIndex, state) } ?: 0.0
    }

    /** 召喚されたときに働く効果（「召喚した場合」の誘発）を持つか。そのモンスターはセットせずに表で出す価値がある。 */
    private fun summonTrigger(monster: CardInstance): Boolean {
        val effect = monster.card.effect ?: return false
        return effect.clauses.indices.any { i ->
            effect.triggersFor(i).any {
                it.selfOnly && (it.event == com.cardforge.model.GameEventType.SUMMONED ||
                    it.event == com.cardforge.model.GameEventType.NORMAL_SUMMONED)
            }
        }
    }

    /**
     * リリースして出す価値があるか（CPU-5）。リリースするのは自分の値の小さいモンスターから（[AiInteraction] と同じ）。
     * 出すモンスターの攻撃力が、リリースするどのモンスター（攻撃力・守備力の大きいほう）よりも [TRIBUTE_MARGIN] 以上高く、
     * 2体以上をリリースするなら、その合計よりも高いときだけ。そのターンの打点が下がらないかは、試した点数で見る。
     * リリースするモンスターの攻撃力・守備力は、永続効果込みの値で読む（レビュー b7 の A：印刷された値で読むと、永続効果で
     * 強くなっているモンスターを、少し強いだけの上級モンスターのためにリリースする候補にしていた）。
     */
    private fun tributeWorthIt(monster: CardInstance): Boolean {
        val need = monster.card.tributesRequired
        val fodder = me.monsters
            .filter { ask { allowed(me, RestrictionKind.TRIBUTE, it) } }
            .sortedBy { CpuEffectSense.cardWorth(it, state, aiIndex) }
            .take(need)
        if (fodder.size < need) return false
        val atk = monster.card.atk
        val stats = fodder.map { ask { atkOf(it) } to ask { defOf(it) } }
        if (stats.any { (a, d) -> atk < max(a, d) + TRIBUTE_MARGIN }) return false
        if (need >= 2 && atk <= stats.sumOf { it.first }) return false
        return true
    }

    // -----------------------------------------------------------------------
    // バトル（CPU-11）
    // -----------------------------------------------------------------------

    private class Strike(val attacker: CardInstance, val target: CardInstance?, val value: Double)

    private suspend fun playBattlePhase() {
        var guard = 0
        // 攻撃を見送ったモンスター。「攻撃した」印（[CardInstance.hasAttacked]）は付けない：付けると、相手の画面では
        // 攻撃したモンスターとして薄く描かれ、「このターンは、もう攻撃した。」と読めてしまう（本当は攻撃していない）。
        val heldBack = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        var declared = 0
        while (stillMine() && state.phase == Phase.BATTLE && guard++ < MAX_ATTACK_ITERATIONS) {
            // 深い読みの中で、読みの「もしも」か手間を使い切った（d1）。残りの攻撃はしない（その読みは使われない）。
            if (budget?.hasRoom() == false) break
            CpuSight.observe(state, aiIndex)
            work.begin(sandbox)
            val chosen = try {
                if (lethalPlan?.turn == state.turn && budget == null) {
                    // このターンに勝てる手順を打っている：攻撃も手順と同じ決まりで（CpuLethal.kt）。
                    val next = timedQuery { CpuLethal.nextStrike(engine, aiIndex, heldBack) { work.query() } }
                    // 勝てるはずの手順なのに、攻撃を1度も始められない：写しに出ない「攻撃できない」がある（[CpuLethalRule.lock]）。
                    if (next == null && declared == 0 && tuning.lethal?.lock == true && timedQuery { CpuLethal.attackLocked(engine, aiIndex) { work.query() } }) {
                        attackLock = true
                        lethalStats[7]++
                    }
                    next?.let { (a, t) -> Strike(a, t, 0.0) }
                } else {
                    val one = timedQuery { chooseStrike(heldBack) }
                    val t = turning?.takeIf { it.depth.battle }
                    if (deepOn && tuning.depth.battle) (deepStrike(one, heldBack) ?: return).strike
                    else if (t != null) (turningStrike(one, heldBack, t) ?: return).strike else one
                }
            } finally {
                work.end(sandbox)
            }
            onDecision?.invoke(if (chosen == null) "strike none" else "strike", chosen?.let { listOf(it.attacker, it.target) } ?: emptyList())
            val strike = chosen ?: break
            declared++
            step(AiStep.ATTACK) { engine.declareAttack(strike.attacker, strike.target) }
            // 宣言できなかった（攻撃の印が付かなかった）モンスターは、もう選ばない。
            if (!strike.attacker.hasAttacked) heldBack += strike.attacker
        }
    }

    /**
     * いちばん得な攻撃。攻撃できるモンスターそれぞれについて、直接攻撃（できるなら：相手にモンスターがいても直接攻撃
     * できるモンスターを含む）と、攻撃できる相手のそれぞれを、攻撃の見通し（CPU から見える分だけ）で比べる。
     * 得になる攻撃が無ければ null（残りは攻撃を見送る）。
     */
    private fun chooseStrike(heldBack: Set<CardInstance>): Strike? {
        strikeBest = -Double.MAX_VALUE; strikeSecond = -Double.MAX_VALUE; strikeCount = 0
        val attackers = me.monsters.filter { it !in heldBack && ask { canStartAttack(it) } }
        if (attackers.isEmpty()) return null
        // 攻撃を始められるモンスターがいる：攻撃そのものができないという覚え（[CpuLethalRule.lock]）は、ここで消える。
        attackLock = false
        val targets = ask { attackTargets() }
        var best: Strike? = null
        for (attacker in attackers) {
            val options = buildList {
                if (ask { canAttackDirectlyWith(attacker) }) add(null)
                addAll(targets)
            }
            for (target in options) {
                val value = strikeValue(attacker, target) ?: continue
                // ターンの山場の印（[turningStrike]）のための数え（判断は変えない）。
                strikeCount++
                if (value > strikeBest) { strikeSecond = strikeBest; strikeBest = value } else if (value > strikeSecond) strikeSecond = value
                if (best == null || value > best.value) best = Strike(attacker, target, value)
            }
        }
        return best?.takeIf { it.value > 0.0 }
    }

    /** 直前の [chooseStrike] で読んだ攻撃の値のいちばん大きいもの・次のもの・読んだ数（ターンの山場の印：[turningStrike]）。 */
    private var strikeBest = -Double.MAX_VALUE
    private var strikeSecond = -Double.MAX_VALUE
    private var strikeCount = 0

    /** 深い読み（d1）で決めた攻撃（null なら、もう攻撃しない）。 */
    private class StrikePick(val strike: Strike?)

    /** 攻撃できるモンスターと相手の組の全部と、その値（[chooseStrike] と同じ値。深い読みの候補）。 */
    private fun allStrikes(heldBack: Set<CardInstance>): List<Strike> {
        val attackers = me.monsters.filter { it !in heldBack && ask { canStartAttack(it) } }
        if (attackers.isEmpty()) return emptyList()
        val targets = ask { attackTargets() }
        val all = ArrayList<Strike>()
        for (attacker in attackers) {
            val options = buildList {
                if (ask { canAttackDirectlyWith(attacker) }) add(null)
                addAll(targets)
            }
            for (target in options) all += Strike(attacker, target, strikeValue(attacker, target) ?: continue)
        }
        return all
    }

    /**
     * バトルフェイズの深い読み（d1）。攻撃の値（[chooseStrike]）の大きい [CpuDepth.width] 組と「もう攻撃しない」を、それぞれ
     * 写しの盤面で打ち、ターンの残りを打って（[rollout]）、その先の点数で比べる。1手先読みの選んだ攻撃（無ければ「もう攻撃
     * しない」）より [CpuDepth.margin] 以上良ければ、それにする。相手のライフを0にできる攻撃はそのまま打つ。読みが使えなければ
     * 1手先読みのまま。画面に順番を譲っている間に自分の番でなくなったら null。
     */
    private suspend fun deepStrike(
        oneMove: Strike?, heldBack: Set<CardInstance>,
        /** 読みの深さ（既定は [CpuTuning.depth]。ターンの山場の読みでは [CpuTurning.depth]）と、手間の上限が固いか（[DeepBudget.hard]）。 */
        d: CpuDepth = tuning.depth, hard: Boolean = false
    ): StrikePick? {
        if (oneMove != null && oneMove.value >= CpuJudge.WIN) return StrikePick(oneMove)
        val left = minOf(d.decisionSims, d.turnSims - deepUsedThisTurn)
        val workLeft = minOf(d.decisionWork, d.turnWork - deepWorkThisTurn)
        if (left <= 0 || workLeft <= 0) return StrikePick(oneMove)
        // 候補の組は、本物のエンジンの攻撃の見通しで作る（呼んだ糸で）。読み（[deepStrikeNow]）は [thinker] の糸で。
        val all = timedQuery { allStrikes(heldBack) }
        val pool = all.sortedByDescending { it.value }.take(d.width).toMutableList()
        if (oneMove != null && pool.none { it.attacker === oneMove.attacker && it.target === oneMove.target }) pool += oneMove
        if (pool.isEmpty()) return StrikePick(oneMove)
        return thinker.think(state) { deepStrikeNow(oneMove, pool, left, workLeft, d, hard) }
    }

    /** [deepStrike] の読み（考え）：候補 [pool] を写しの盤面で打って比べる。本物の盤面は変えず、本物のエンジンにも尋ねない。 */
    private suspend fun deepStrikeNow(oneMove: Strike?, pool: List<Strike>, left: Int, workLeft: Long, d: CpuDepth, hard: Boolean): StrikePick? {
        deepStats.decisions++
        val budget = DeepBudget(left, workLeft, hard)
        val startedAt = System.nanoTime()
        try {
            if (!breatheBeforeRollout()) return null
            // デッキの残りの差を数えるかは、読む前の盤面で決める（デッキの残りが多ければ、どのみち数えないので読まない）。
            val race = raceGate()
            if (race != null) {
                if (state.players.minOf { it.deck.size } >= CpuJudge.RACE_HORIZON) race.locked = false
                else sandbox.read { CpuJudge.score(this, aiIndex, tuning = tuning, race = race) }
            }
            val stop = rollout(budget, race, d = d) { inner, end -> inner.finishTurn(HashMap(turnPlayed), skip = true, endTurn = end) }
                ?: return StrikePick(fallBackStrike(oneMove, budget))
            var bestScore = stop
            var bestPick: Strike? = null
            var baseScore = if (oneMove == null) stop else Double.NaN
            // 相手の裏側のモンスターは、写しの中では代わりのカード：同じモンスターゾーンのカードを攻撃する。
            val opp = 1 - aiIndex
            for (s in pool) {
                if (!breatheBeforeRollout()) return null
                val zone = s.target?.let { t -> opponent.monsterZones.indexOfFirst { it === t } }
                val value = rollout(budget, race, d = d) { inner, end ->
                    val target = zone?.let { z -> if (z >= 0) state.players[opp].monsterZones[z] else s.target }
                    declareAttack(s.attacker, target)
                    inner.finishTurn(HashMap(turnPlayed), skip = false, endTurn = end)
                } ?: return StrikePick(fallBackStrike(oneMove, budget))
                if (oneMove != null && s.attacker === oneMove.attacker && s.target === oneMove.target) baseScore = value
                onDeep?.invoke("  rollout ${traceName(s.attacker)}->${traceName(s.target)}(value=${"%.0f".format(s.value)}) -> ${"%.0f".format(value)}")
                if (value > bestScore + TIE) {
                    bestScore = value
                    bestPick = s
                }
            }
            onDeep?.invoke("strike one=${oneMove?.let { "${traceName(it.attacker)}->${traceName(it.target)}" }} stop=${"%.0f".format(stop)} " +
                "best=${bestPick?.let { "${traceName(it.attacker)}->${traceName(it.target)}" }} ${"%.0f".format(bestScore)} base=${"%.0f".format(baseScore)}")
            if (budget.exhausted || baseScore.isNaN()) return StrikePick(fallBackStrike(oneMove, budget))
            if (bestScore <= baseScore + d.margin) return StrikePick(oneMove)
            if (bestPick === oneMove || (bestPick != null && oneMove != null && bestPick.attacker === oneMove.attacker && bestPick.target === oneMove.target)) {
                return StrikePick(oneMove)
            }
            deepStats.switched++
            return StrikePick(bestPick)
        } finally {
            deepUsedThisTurn += budget.used
            deepWorkThisTurn += budget.work
            deepStats.record(budget)
            deepStats.nanos += System.nanoTime() - startedAt
            deepStats.samples?.add(longArrayOf(System.nanoTime() - startedAt, budget.used.toLong(), budget.work, CpuJudge.boardWeight(state).toLong(), deepStats.rollouts))
        }
    }

    /**
     * 調べものの行（[onDeep]）に出すカードの名前。CPU が知ってよいカード（[CpuSight.knows]：K0 では mayKnow そのもの）だけ名前を
     * 出し、知ってはいけないカード（相手の裏側のモンスターなど）はゾーンの番号にする（レビュー d1 の D1-R8：裏側の攻撃の相手の
     * 本当の名前を出していた）。null は直接攻撃。
     */
    private fun traceName(card: CardInstance?): String = when {
        card == null -> "direct"
        CpuSight.knows(state, card, aiIndex) -> card.card.name
        else -> "face-down#" + opponent.monsterZones.indexOfFirst { it === card }
    }

    /** 深い読みを使わず、1手先読みの攻撃のままにする（読みが使えなかった）。 */
    private fun fallBackStrike(oneMove: Strike?, budget: DeepBudget): Strike? {
        if (budget.exhausted) deepStats.exhausted++ else deepStats.failed++
        return oneMove
    }

    /** 1回の攻撃の値。戦闘にならない（攻撃できない相手など）なら null。 */
    private fun strikeValue(attacker: CardInstance, target: CardInstance?): Double? =
        strikeValueOn(engine, attacker, target) { work.query() }

    /**
     * [engine] の盤面（本物か写し）で、自分の [attacker] が [target]（null なら直接攻撃）を攻撃する値：攻撃の見通し
     * （CPU から見える分だけ）で、与えるダメージ − 受けるダメージ（ライフの値で）＋ 倒すモンスターの値（自分のものは負）。
     * 相手のライフが0になるなら [CpuJudge.WIN]。戦闘にならないなら null。[asked] はエンジンへの問い合わせごとに呼ぶ。
     */
    private fun strikeValueOn(engine: GameEngine, attacker: CardInstance, target: CardInstance?, asked: () -> Unit = {}): Double? {
        val board = engine.state
        val mine = board.players[aiIndex]
        val theirs = board.players[1 - aiIndex]
        asked()
        return when (val preview = engine.previewAttack(attacker, target, viewer = CpuSight.viewerFor(board, target, aiIndex))) {
            is AttackPreview.Battle -> {
                val result = preview.result
                if (preview.lethal && result.damagedPlayer == theirs.index) return CpuJudge.WIN
                var value = 0.0
                when (result.damagedPlayer) {
                    theirs.index -> value += result.damage
                    aiIndex -> value -= CpuJudge.lifeValue(mine.life) - CpuJudge.lifeValue(mine.life - result.damage)
                }
                for (gone in result.destroyed) {
                    asked(); asked()
                    val worth = CpuEffectSense.monsterWorth(engine.atkOf(gone), engine.defOf(gone)) +
                        (if (tuning.noCards) 0.0 else tuning.fieldValue(gone, board, aiIndex))
                    value += if (board.ownerIndexOf(gone) == aiIndex) -worth else worth
                }
                value
            }
            // 中身の見えない裏側のモンスター。そこそこの打点なら攻撃して表にする（これまでどおり）。
            is AttackPreview.Unknown -> CpuSight.unseenStrikeValue(board, aiIndex, preview.attack, tuning.cards)
                ?: if (preview.attack >= FACE_DOWN_ATTACK_AT) UNKNOWN_TARGET_VALUE else -1.0
            is AttackPreview.CannotAttack, is AttackPreview.NoBattle -> null
        }
    }

    // -----------------------------------------------------------------------
    // ターンの終わり（CPU-12）
    // -----------------------------------------------------------------------

    /** 手札の魔法・罠のうち、伏せるもの（[CpuHandRules.setsAtTurnEnd]）を伏せる。 */
    private fun setSpellsAndTraps() {
        val settable = me.hand.filter { CpuHandRules.setsAtTurnEnd(it) }
        onDecision?.invoke("set at end", settable)
        for (card in settable) {
            if (!ask { canSetSpellTrap(card, me) }) continue
            engine.setSpellTrap(card, me)
        }
    }

    private companion object {
        /** 攻撃の while ループが暴走しないための上限。 */
        const val MAX_ATTACK_ITERATIONS = 10

        /** 1つのメインフェイズで打つ手の上限。 */
        const val MAX_MAIN_MOVES = 16

        /** 1つのメインフェイズの判断の数の上限（打たなかった判断も数える。候補を順に試しても、ここで止まる）。 */
        const val MAX_MAIN_DECISIONS = 40

        /** 同じ手（同じ効果）を、点数が少し上がるだけでも打つ回数（1つのターンで）。 */
        const val REPEAT_FREE = 2

        /** [REPEAT_FREE] 回打った手を、さらに打つのに要る点数の上がり幅。 */
        const val REPEAT_GAIN = 300.0

        /**
         * 同じ手を1つのターンに打つ回数の上限（相手のライフを0にできる手は別）。1回ごとに画面で間を置くので、大きく回復する
         * 効果でも、1ターンに何十回も繰り返さない（レビュー b7 の H）。
         */
        const val REPEAT_MAX = 4

        /** 点数が同じとみなす差。 */
        const val TIE = 1e-6

        /** 対戦の中の覚え（[CpuMemoryRule.lowLife]）で、ライフが少ないとみなす値（点数はこれより下のライフを重く見る）。 */
        const val LOW_LIFE = 4000

        /** 試す発動（罠以外）の数の上限。 */
        const val MAX_ACTIVATION_SIMS = 5

        /** これだけ点数が上がらなければ、その手は打たない（何も変わらない手を打たない）。 */
        const val MIN_GAIN = 25.0

        /** 自分のメインフェイズに罠を発動する、点数の上がり幅。 */
        const val TRAP_HOLD = 800.0

        /** リリースするモンスターより、出すモンスターがこれだけ強くなければリリースしない。 */
        const val TRIBUTE_MARGIN = 300

        /** 中身の見えない裏側のモンスターを攻撃する打点。 */
        const val FACE_DOWN_ATTACK_AT = 1800

        /** 中身の見えない裏側のモンスターを攻撃する値。 */
        const val UNKNOWN_TARGET_VALUE = 400.0
    }
}

/**
 * CPU が手札の魔法・罠をどう持つか（ターンの終わりに伏せるか、手札に残すか）。[AiController] の伏せる手と、
 * 盤面の点数の手札の値（[CpuJudge.handValue]：伏せるカードは手札上限で捨てない）が同じ決まりを使う。
 */
internal object CpuHandRules {

    /**
     * ターンの終わりに伏せるカードか。罠は伏せる。魔法は、場から発動できて（[worksWhenSet]）、手札にあれば相手のターンに
     * 応答として使えるもの（[answersFromHand]）でなければ伏せる。モンスターは伏せない（モンスターのセットは通常召喚）。
     */
    /**
     * 自分の手札の [card] を手札に残しておく値（手札上限で捨てる・コストで捨てるカードを選ぶとき。レビュー b7 の D）。
     * モンスターは攻撃力・守備力の値。ただし、いまの自分の場のモンスターではリリースが足りない上級モンスターは、すぐには
     * 出せないので値を [UNSUMMONABLE_FACTOR] 倍にする。相手のターンに手札から応答に使える魔法（[answersFromHand]）は、
     * 残すために手札に置いたものなので [ANSWER_WORTH]。ほかの魔法・罠は [PLAIN_WORTH]。
     */
    fun keepWorth(card: CardInstance, state: GameState, me: Int): Double = when (card.card.kind) {
        CardKind.MONSTER -> {
            val worth = CpuEffectSense.monsterWorth(card.atkValue, card.defValue)
            if (card.card.tributesRequired > state.players[me].monsters.size) worth * UNSUMMONABLE_FACTOR else worth
        }
        CardKind.SPELL -> if (answersFromHand(card)) ANSWER_WORTH else PLAIN_WORTH
        CardKind.TRAP -> PLAIN_WORTH
    }

    /** [keepWorth]：リリースが足りない上級モンスターの値の倍率。 */
    const val UNSUMMONABLE_FACTOR = 0.3

    /** [keepWorth]：相手のターンに手札から応答に使える魔法の値。 */
    const val ANSWER_WORTH = 900.0

    /** [keepWorth]：ほかの魔法・罠の値（[CpuEffectSense.cardWorth] と同じ）。 */
    const val PLAIN_WORTH = 500.0

    fun setsAtTurnEnd(card: CardInstance): Boolean = when (card.card.kind) {
        CardKind.MONSTER -> false
        CardKind.TRAP -> true
        CardKind.SPELL -> worksWhenSet(card) && !answersFromHand(card)
    }

    /**
     * 伏せた魔法が、場から発動できるか：どれかの効果の【場所】が指定なし（ふつうはフィールド）か、フィールドを含む。
     * 効果が無いカードは、これまでどおり伏せる。場からは発動できない魔法（どの効果も【場所】に手札・墓地・除外ゾーン
     * だけを書いたもの）は、伏せると、もう発動できない（レビュー b6 の CPU-12）。
     */
    fun worksWhenSet(card: CardInstance): Boolean {
        val effect = card.card.effect ?: return true
        if (effect.clauses.isEmpty()) return true
        return effect.clauses.indices.any { i ->
            val where = effect.locationsFor(i)
            where.isEmpty() || com.cardforge.model.ActivationLocation.FIELD in where
        }
    }

    /**
     * 手札にあれば、相手のターンに応答として発動できる魔法か（レビュー b6 の R2-5）：カードの発動が割り込める（発動時の効果が
     * 全部【誘発即時】。エンジンの cardActivationIsQuick と同じ決まり）か、手札から発動できる【誘発即時】の番号の効果を持つ
     * （【場所】が指定なし・フィールド・手札。魔法の「フィールドで発動」は、手札から出して発動することも含む）。
     * エンジンは、伏せた魔法では応答させない（伏せた魔法は、自分のターンに自分から表にする）。伏せると、相手の攻撃や
     * 効果に答えられなくなる。
     */
    fun answersFromHand(card: CardInstance): Boolean {
        if (card.card.kind != CardKind.SPELL) return false
        val effect = card.card.effect ?: return false
        val onActivation = effect.onActivationClauses()
        if (onActivation.isNotEmpty() && onActivation.all { effect.isQuick(it) }) return true
        return effect.clauses.indices.any { i ->
            val clause = effect.clauses[i]
            val where = effect.locationsFor(i).ifEmpty { listOf(com.cardforge.model.ActivationLocation.FIELD) }
            clause.quick && clause.mode.isStandalone && clause.hasWork &&
                (com.cardforge.model.ActivationLocation.HAND in where || com.cardforge.model.ActivationLocation.FIELD in where)
        }
    }
}
