package com.cardforge.game

import com.cardforge.model.Action
import com.cardforge.model.Phase

/** その問い合わせが何のためのものか。画面が見出しや並べ方を決めるのに使う。 */
enum class PromptPurpose {
    /** 効果の対象を選ぶなど、ふつうの問い合わせ。 */
    GENERAL,

    /** 発動のコストとして払うカードを選ぶ。 */
    COST,

    /** 通常召喚のためにリリースするモンスターを選ぶ。 */
    TRIBUTE,

    /** コストを払う前に、特殊召喚するモンスターを先に選ぶ。 */
    SUMMON_TARGET,

    /**
     * 相手の行動（発動・召喚・攻撃）に対して発動するかどうか。
     * カードを1枚まで選ぶ問い合わせで、選ばなければ「発動しない」。
     * 何に対するものかは [PromptInfo.trigger] に入っている。
     */
    RESPONSE,

    /** フェイズの切れ目で、いま使える効果を発動するかどうか。 */
    PHASE_ACTIVATION,

    /** 「〜できる」と書かれた誘発効果を使うかどうか。 */
    OPTIONAL_TRIGGER,

    /** 効果の途中の「〜できる」処理を行うかどうか。 */
    OPTIONAL_STEP,

    /** 1枚のカードの、どの効果を発動するか。 */
    CHOOSE_EFFECT,

    /** 「次の中から1つを選ぶ」効果の選択。 */
    CHOOSE_BRANCH,

    /** 出すときの表示形式の選択。 */
    CHOOSE_POSITION,

    /** エンドフェイズに、手札の上限を超えた分を捨てる。 */
    HAND_LIMIT
}

/** 応答の問い合わせが、どの種類の行動に対するものか。 */
enum class PromptTriggerKind(val label: String) {
    ACTIVATION("発動"),
    SUMMON("召喚"),
    ATTACK("攻撃"),
    PHASE("フェイズ"),

    /** 破壊された、ドローした、など、上のどれでもない出来事。 */
    EVENT("出来事")
}

/**
 * 応答の問い合わせのきっかけになった行動。
 *
 * 「何に対して発動するのか」を、文章ではなくデータで渡す。
 * 画面はここから「相手の〇〇の発動」「〇〇が△△を攻撃」と組み立てて見せられる。
 * 相手から中身が見えていないカードは入れない（[card] も [target] も null にする）。
 */
data class PromptTrigger(
    val kind: PromptTriggerKind,
    /** その行動をしたプレイヤー。 */
    val playerIndex: Int,
    /** 発動されたカード・召喚されたモンスター・攻撃するモンスター。 */
    val card: CardInstance? = null,
    /** 攻撃の対象。直接攻撃や、攻撃以外では null。 */
    val target: CardInstance? = null,
    /** 直接攻撃かどうか。 */
    val directAttack: Boolean = false,
    /** フェイズの切れ目での問い合わせなら、そのフェイズ。 */
    val phase: Phase? = null,
    /** 「〇〇の発動」のような、そのまま読める短い説明。 */
    val summary: String = ""
)

/**
 * 問い合わせに付ける、画面のための説明。
 *
 * 文面（prompt）だけでは「何のカードの、何のための選択か」「やめられるのか」が伝わらないので、
 * それらをデータで渡す。受け取らない実装（AI やテスト）は無視してよい。
 */
data class PromptInfo(
    val purpose: PromptPurpose = PromptPurpose.GENERAL,
    /** その問い合わせのもとになったカード。 */
    val subject: CardInstance? = null,
    /**
     * プレイヤーがこの選択をやめられるか。
     * やめるときは、カードの選択なら空のリスト、選択肢なら [Interaction.OPTION_CANCELLED] を返す。
     * エンジンは、まだ何も払っていない・何も動かしていない場面でだけ true にする。
     */
    val cancellable: Boolean = false,
    /** 応答の問い合わせなら、何に対するものか。 */
    val trigger: PromptTrigger? = null,
    /** 選択肢ごとの効果の文。選択肢と同じ並び。無ければ空。 */
    val optionTexts: List<String> = emptyList(),
    /**
     * カードを選ぶ問い合わせで、答える人が「何のカードか」を知ってはいけない候補（決定14）。
     * 相手の手札や裏側のカード、相手のデッキのカードなど。画面はこれをカードの裏で見せ、名前も詳細も出さない。
     * エンジンが問い合わせのたびに Visibility.kt の決まりで埋める。[subject] も同じ決まりで、見せられなければ null。
     */
    val hiddenCandidates: List<CardInstance> = emptyList(),
    /**
     * この問い合わせを出した効果のカード（いま処理している効果・コストを払っている効果の持ち主）。画面には出さない
     * （画面が問い合わせに添えて見せるカードは [subject]）：AI が、選んだカードに何が起きるかを文面から推し量らずに済む
     * よう、データで渡す。答える人から見えないカードなら null（[subject] と同じ決まり）。
     */
    val source: CardInstance? = null,
    /**
     * いま処理している手順（効果の対象・儀式召喚の素材や出すモンスターを選ぶとき）、または「〜できる」まとまりの最初の
     * 手順（[PromptPurpose.OPTIONAL_STEP]）。選んだカードがどうなるか（破壊・除外・攻撃力の増減…）は、ここから読める。
     * 無い問い合わせでは null。
     */
    val action: Action? = null,
    /**
     * [PromptPurpose.CHOOSE_BRANCH] の選択肢ごとの、効果の場合分けの番号（[com.cardforge.model.EffectClause.branches] の
     * 何番目か）。選択肢と同じ並び。ほかの問い合わせでは空。
     */
    val branchIndices: List<Int> = emptyList()
) {
    /** [card] が、答える人から見えない候補か。 */
    fun hides(card: CardInstance): Boolean = hiddenCandidates.any { it === card }
}

/**
 * エンジンがプレイヤーに選択を求めるための窓口。
 *
 * UI 側は suspend 関数を画面のダイアログに、AI 側は自動選択に対応付ける。
 * これによりエンジンは「誰が操作しているか」を意識せずに効果を解決できる。
 */
interface Interaction {

    /**
     * [candidates] から [min]〜[max] 枚を選ばせる。
     * [min] が 0 の場合はキャンセル（空リスト）を許す。
     */
    suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance>

    /** 空きゾーンの番号を選ばせる。キャンセルなら null。 */
    suspend fun chooseZone(
        playerIndex: Int,
        prompt: String,
        freeZones: List<Int>
    ): Int?

    suspend fun confirm(playerIndex: Int, prompt: String): Boolean

    /**
     * [subject] は、その問い合わせのきっかけになったカード。
     * 画面側で「何が発動されたのか」を確かめられるようにするために渡す。
     */
    suspend fun confirm(playerIndex: Int, prompt: String, subject: CardInstance?): Boolean =
        confirm(playerIndex, prompt)

    /** [subject] 付きの [chooseCards]。 */
    suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        subject: CardInstance?
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max)

    /** [options] から1つ選ばせる。返り値はインデックス。 */
    suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>
    ): Int

    /** 情報を伝えるだけのメッセージ（AI 実装では何もしない）。 */
    suspend fun notify(playerIndex: Int, message: String) {}

    // -- 説明付きの問い合わせ ------------------------------------------------
    //
    // エンジンはこちらを呼ぶ。受け取らない実装は、説明を捨ててこれまでの関数へ流す。
    // そのため、すでにある実装（AI・テスト）は何も変えなくてよい。

    /**
     * [info] 付きの [chooseCards]。
     * [PromptInfo.cancellable] のとき、空のリストを返すと「やめる」になる。
     */
    suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, info.subject)

    /** [info] 付きの [confirm]。 */
    suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean =
        confirm(playerIndex, prompt, info.subject)

    /**
     * [info] 付きの [chooseOption]。
     * [PromptInfo.cancellable] のとき、[OPTION_CANCELLED] を返すと「やめる」になる。
     */
    suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>,
        info: PromptInfo
    ): Int = chooseOption(playerIndex, prompt, options)

    /**
     * このプレイヤーが「このターンは、相手の行動に対して発動するかを聞かないでほしい」と
     * しているか。true の間、エンジンは相手の行動への応答と、相手のターン中のフェイズの
     * 問い合わせを出さない。
     * 強制の効果（フェイズの強制の効果も聞かずに必ず起きる）、「〜できる」誘発効果の確認、
     * 自分から発動する操作、自分のターンのフェイズの問い合わせには影響しない。
     */
    fun skipsResponses(playerIndex: Int): Boolean = false

    /**
     * [playerIndex] が選べたかもしれないところに来たが、選べるものが無い。エンジンは、持っているカードに関わらず、
     * 選べたかもしれないところでは必ずこれか本物の問い合わせのどちらかを呼ぶ（決定 D3）：
     * - 相手の行動への応答の窓（[PromptPurpose.RESPONSE]）と、相手のターンのフェイズの窓（[PromptPurpose.PHASE_ACTIVATION]）。
     *   選べるカードがあれば [chooseCards] で聞くところ。[prompt] と [info] も同じもの。
     * - ターンプレイヤーでない人が、出来事1つへの誘発を何も聞かれなかったとき（[PromptPurpose.OPTIONAL_TRIGGER]。
     *   [PromptInfo.trigger] がその出来事）。手札・伏せたカードの「〜できる」誘発は、聞かれたかどうかで持っていることが分かる。
     *
     * 2人で1台を使う画面は、厳しい窓（設定 hotseatStrictWindows、既定は切）のときだけ、選べるものがあるときと同じように
     * その人に端末を渡してもらう：覆いが出るかどうかから、相手の伏せたカード・手札・デッキの中身が分からない（レビュー
     * b6 の F8-5・第9回の F9-1）。切のときは、これまでどおり聞かずに進む（覆いは本当に選べるときだけ出る：相手が
     * いま応答できることは分かる。決定 D3 で受け入れた性質）。既定では何もしない（AI・テスト・受け渡しの無い画面）。
     * 返ると、エンジンは「発動しない」と答えたものとして進む。
     */
    suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) {}

    companion object {
        /** やめられる選択肢の問い合わせで「やめる」を選んだときの返り値。 */
        const val OPTION_CANCELLED = -1
    }
}
