package com.cardforge.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.cardforge.data.CpuReading
import com.cardforge.data.LibraryRepository
import com.cardforge.game.*
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** エンジンが待っているプレイヤーへの問い合わせ。 */
sealed interface DuelPrompt {
    val playerIndex: Int
    val message: String

    /** この問い合わせのきっかけになったカード。無い場合は null。 */
    val subject: CardInstance? get() = null

    /**
     * エンジンが付けた説明：何のための問い合わせか、やめられるか、何に対する応答か、
     * 選択肢それぞれの効果の文。画面はここを読んで見せ方を決める。
     */
    val info: PromptInfo get() = PromptInfo(subject = subject)

    /** 「やめる」を出してよいか。出せるときは [DuelController.cancelPrompt] で答える。 */
    val cancellable: Boolean get() = info.cancellable

    data class CardSelection(
        override val playerIndex: Int,
        override val message: String,
        val candidates: List<CardInstance>,
        val min: Int,
        val max: Int,
        val deferred: CompletableDeferred<List<CardInstance>>,
        /** この問い合わせのきっかけになったカード。中身を確かめられるようにする。 */
        override val subject: CardInstance? = null,
        override val info: PromptInfo = PromptInfo(subject = subject)
    ) : DuelPrompt {
        /**
         * 候補 [card] が、答える人から見えないカードか（決定14）。true なら、画面はカードの裏で見せ、
         * 名前・効果・詳細を出さない。
         */
        fun isHidden(card: CardInstance): Boolean = info.hides(card)
    }

    data class Confirm(
        override val playerIndex: Int,
        override val message: String,
        val deferred: CompletableDeferred<Boolean>,
        override val subject: CardInstance? = null,
        override val info: PromptInfo = PromptInfo(subject = subject)
    ) : DuelPrompt

    data class Options(
        override val playerIndex: Int,
        override val message: String,
        val options: List<String>,
        val deferred: CompletableDeferred<Int>,
        override val info: PromptInfo = PromptInfo()
    ) : DuelPrompt {
        /** どのカードについての選択か。 */
        override val subject: CardInstance? get() = info.subject

        /** [index] 番目の選択肢の効果の文。エンジンが付けていなければ null。 */
        fun textOf(index: Int): String? = info.optionTexts.getOrNull(index)?.takeIf { it.isNotBlank() }
    }
}

/**
 * デュエル画面の状態をまとめて持つ。
 *
 * エンジンは suspend 関数でプレイヤーの入力を待つので、UI 側は
 * [pendingPrompt] にダイアログを出し、結果を [CompletableDeferred] に流し込む。
 */
class DuelController(
    library: Library,
    val config: DuelConfig,
    /**
     * CPU が打つときの調整値（重み・カードの値・読みの深さ）。AI 戦の CPU（[AiController] と、問い合わせに答える [AiInteraction]）の
     * 両方に渡す。既定はいまの CPU（[CpuTuning.NEUTRAL]）。設定の「CPU の読み」は [applyTo] で当てる。
     */
    internal val tuning: CpuTuning = CpuTuning.NEUTRAL,
    /**
     * CPU の考えをどの糸で動かすか（CpuThinker.kt）。既定は、いままでどおりコントローラを動かす糸のまま（テストと描画ハーネス）。
     * 画面のデュエル（DuelScreen）だけが、画面の外の糸（[CpuThinker.background]）を渡す。どちらでも CPU の手は同じで、盤面を
     * 変えること・問い合わせ・画面への合図・手の間の待ちは、いつもコントローラを動かす糸で、同じ順に起きる。
     */
    private val thinker: CpuThinker = CpuThinker.INLINE
) {

    val state: GameState

    var pendingPrompt by mutableStateOf<DuelPrompt?>(null)
        private set

    /**
     * エンジンからのお知らせ。画面の上に順に出し、少しすると消える。
     * 操作を止めないよう、ダイアログにはしない。
     */
    val toasts: SnapshotStateList<DuelToast> = mutableStateListOf()
    private var toastSeq = 0L

    /**
     * お知らせを出す。[playerIndex] は宛先のプレイヤー（エンジンがそのプレイヤーにだけ伝えたもの）。
     * 2人で1台を使うときは、画面がこれを見て、宛先でない人に見せない工夫ができる。null は両方へ。
     */
    fun toast(message: String, playerIndex: Int? = null) {
        toasts.add(DuelToast(toastSeq++, message, playerIndex))
        while (toasts.size > 4) toasts.removeAt(0)
    }

    /**
     * 画面の演出が追いつくまで待つ。画面側が差し替える。
     * AI はこれを1手ごとに呼んで、相手の動きを見届けられるようにする。
     */
    var awaitPresentation: suspend () -> Unit = {}

    /** AI が思考中かどうか。UI の操作を止めるために使う。 */
    var aiThinking by mutableStateOf(false)
        private set

    /**
     * AI の1手ごとの間を縮める倍率。設定の「演出の速さ」に合わせて画面から入れる。
     * 2 なら間は半分になる。
     */
    var aiPauseScale: Float = 1f

    /**
     * エンジンが操作を処理している最中か。問い合わせの答えを待っている間も、AI の番の間も true。
     * 画面は、これが true の間は盤面の操作を止める。
     */
    var busy by mutableStateOf(false)
        private set

    /**
     * 操作が1つ終わるたびに進む番号。
     * 画面はこれを読んで描き、描き終えたら [markShown] で知らせる。
     */
    var revision by mutableIntStateOf(0)
        private set

    /** 画面が描き終えた [revision]。画面が付いていなければ null のまま。 */
    private var shownRevision: Int? = null

    /** いま動いている操作。終わると完了する。動いていなければ null。 */
    private var running: CompletableDeferred<Unit>? = null

    /** いま動いている操作のコルーチン（プレイヤーの操作か、AI の1ターン）。降参したときに打ち切る。 */
    private var runningJob: Job? = null

    /** 画面のコルーチンの置き場。画面が出ている間だけ入っている。操作はここの道具（ディスパッチャ）で動かす。 */
    private var scope: CoroutineScope? = null

    /**
     * 操作と AI の番の親。コントローラが持ち、画面の置き場（[scope]）は持たない。画面が離れても操作は打ち切られず、
     * 次に付いた画面が、待っている問い合わせ（[pendingPrompt]）をそのまま出して答えを受け取る。止めるのは [concede]
     * （その操作だけ）と [close]（全部）だけ。
     *
     * それまでは画面の置き場で動かしていたので、同じコントローラに画面が付け直されると、CPU の番の途中で離れた場合は
     * 「この番はもう始めた」と覚えたまま止まり（CPU の番なのに誰も動けない）、プレイヤーの操作の途中で離れた場合は、
     * 発動した魔法が処理されないまま場に残っていた（レビュー b5 の RC-1）。
     */
    private val actions = SupervisorJob()

    /** [close] したか。したら、もう何も動かさない。 */
    var closed: Boolean = false
        private set

    /** AI が画面の演出を待っている間の待ち（[pace]）。画面が離れたら、待つ相手がいないので打ち切る。 */
    private var presentationWait: Job? = null

    /** AI の番を始めたターン。同じターンを2度打たせないために覚える。 */
    private var aiTurnStarted = -1

    val humanIndex: Int = 0
    val aiIndex: Int? = if (config.versusAi) 1 else null

    /**
     * 画面を見ている人。AI 戦では人間、2人対戦では盤面の下側に出ているプレイヤー（[bottomIndex]）。
     * ログと字幕はどちらの遊び方でも両方が読むものなので、これではなく [isPublic] で決める。
     */
    fun screenViewer(bottomIndex: Int): Int = if (config.versusAi) humanIndex else bottomIndex

    /**
     * 画面を見ている人に、[card] の詳細（名前・効果）を開いてよいか（決定14）。
     * 相手の裏側のカード・手札・デッキのカードは false。画面はタップや長押しで詳細を開く前にこれを見る。
     */
    fun mayInspect(card: CardInstance, bottomIndex: Int): Boolean =
        state.mayKnow(card, screenViewer(bottomIndex))

    private val engineRef: GameEngine
    private val aiController: AiController?

    val engine: GameEngine get() = engineRef

    init {
        val deckA = library.decks.first { it.id == config.deckAId }
        val deckB = library.decks.first { it.id == config.deckBId }
        state = GameSetup.build(
            library = library,
            deckA = deckA,
            nameA = config.playerAName,
            deckB = deckB,
            nameB = config.playerBName,
            firstPlayer = config.firstPlayer ?: kotlin.random.Random.nextInt(2)
        )

        val ui = UiInteraction()
        val interaction = if (aiIndex != null) {
            RoutingInteraction(ui, AiInteraction(state, aiIndex, tuning, thinker), aiIndex)
        } else {
            ui
        }
        engineRef = GameEngine(state, interaction)
        // 1手ごとに少し間を置いて、相手の動きを追えるようにする。
        aiController = aiIndex?.let {
            AiController(
                engineRef, it, AI_PAUSE_MILLIS,
                pacer = { pace() },
                pauseScale = { aiPauseScale },
                tuning = tuning,
                thinker = thinker
            )
        }
    }

    // -- 操作の入口 ---------------------------------------------------------

    /**
     * 画面のコルーチンの置き場を渡す。[act] と [startAiTurn] は、この置き場の道具（ディスパッチャ）で動く。
     * 動き出した操作の寿命はコントローラが持つ（[actions]）。画面が離れても（置き場が止まっても）操作は続き、
     * 答えを待つ問い合わせは、次に付いた画面に出る。コントローラを捨てるときは [close] を呼ぶ。
     */
    fun attach(scope: CoroutineScope) {
        this.scope = scope
    }

    /** 画面が離れた。待っている演出の待ち（AI の1手ごとの間）は、待つ画面がもう無いので打ち切る。 */
    fun detach(scope: CoroutineScope) {
        if (this.scope === scope) {
            this.scope = null
            presentationWait?.cancel()
        }
    }

    /**
     * このコントローラを捨てる。動いている操作と AI の番を打ち切り、出ていた問い合わせを片付ける。そのあとは何も受け付けない
     * （[act]・[startAiTurn] は false）。コントローラを作った側が、それを捨てるときに呼ぶ（デュエルの画面を出るとき、
     * 「もう一度」で作り直すとき）。
     */
    fun close() {
        if (closed) return
        closed = true
        pendingPrompt = null
        actions.cancel(CancellationException("デュエルを閉じた"))
    }

    /** AI の1手ごとに、画面の演出が追いつくのを待つ（[awaitPresentation]）。画面が付いていなければ待たない。 */
    private suspend fun pace() {
        if (scope == null) return
        coroutineScope {
            val wait = launch { awaitPresentation() }
            presentationWait = wait
            try {
                wait.join()
            } finally {
                if (presentationWait === wait) presentationWait = null
            }
        }
    }

    /**
     * 画面が [revision] の時点の盤面を描き終えたことを知らせる。
     * これを呼ぶ画面では、描き直す前の古いボタンからの操作を [act] が受け付けなくなる。
     */
    fun markShown(revision: Int) {
        shownRevision = revision
    }

    /**
     * 画面からエンジンを動かす、ただ1つの入口。
     *
     * 次のときは何もせずに false を返す。
     * - 前の操作がまだ終わっていない（同じ瞬間に2回押された、問い合わせの答え待ち、AI の番）
     * - 前の操作が終わったあと、画面がまだ描き直されていない（古い画面のボタンが押された）
     *
     * 「ターン終了」を同じ瞬間に2回押すと相手のターンまで終わってしまう、という事故を防ぐ。
     * 押した時点で [busy] を立てるので、処理が動き出す前の2回目も弾ける。
     *
     * エンジンの中で例外が起きても、アプリは落とさない。お知らせとログに残して、その操作を打ち切る。
     */
    fun act(block: suspend GameEngine.() -> Unit): Boolean {
        if (closed) return false
        val scope = scope ?: return false
        val shown = shownRevision
        if (shown != null && shown != revision) return false
        // 2人対戦で端末を渡している途中なら、持っている人はまだ操作する人ではない。
        if (waitingFor != null) return false
        val ticket = begin() ?: return false
        // 親はコントローラ（[actions]）。画面の置き場からは道具だけを借りる。動き出す前に止められた場合でも、必ず後片付けをする。
        val job = scope.launch(actions) { guarded(block) }
        runningJob = job
        job.invokeOnCompletion { end(ticket) }
        return true
    }

    /** 動いている操作が終わるまで待つ。何も動いていなければすぐ戻る。 */
    suspend fun awaitIdle() {
        while (true) {
            val current = running ?: return
            current.await()
        }
    }

    private fun begin(): CompletableDeferred<Unit>? {
        if (running != null) return null
        val ticket = CompletableDeferred<Unit>()
        running = ticket
        busy = true
        return ticket
    }

    private fun end(ticket: CompletableDeferred<Unit>) {
        if (running !== ticket) return
        running = null
        runningJob = null
        // 答えを待つ処理はもう無いので、出たままの問い合わせがあれば片付ける。
        pendingPrompt = null
        revision++
        busy = false
        ticket.complete(Unit)
    }

    /** 例外を外へ出さずにエンジンを動かす。最後まで動けば true。 */
    private suspend fun guarded(block: suspend GameEngine.() -> Unit): Boolean =
        try {
            engineRef.block()
            true
        } catch (e: CancellationException) {
            // 画面を離れたときの打ち切り。問題ではないので、そのまま伝える。
            throw e
        } catch (t: Throwable) {
            report(t)
            false
        }

    private fun report(t: Throwable) {
        // 遊んでいる人には短く伝え、原因はログに残す（不具合を調べるときに使える）。
        toast(ACTION_FAILED_MESSAGE)
        val detail = listOfNotNull(
            t::class.simpleName,
            t.message?.lineSequence()?.firstOrNull()?.take(120)
        ).joinToString(": ")
        state.addLog("処理中に問題が起きたため、この操作を打ち切った。（$detail）")
        runCatching { t.printStackTrace() }
    }

    // -- プロンプトの解決 ---------------------------------------------------

    // 画面が出していた問い合わせを [of] に渡すと、それがもう別の問い合わせに
    // 入れ替わっていたときに、古い答えを新しい問い合わせへ入れてしまうのを防げる。

    // 答えを受け取ったら true、受け取らなかった（もう別の問い合わせ・端末の受け渡し待ち・ありえない答え）なら false。

    fun resolveSelection(selected: List<CardInstance>, of: DuelPrompt? = null): Boolean {
        val prompt = pendingPrompt as? DuelPrompt.CardSelection ?: return false
        if (of != null && of !== prompt) return false
        if (waitingFor != null) return false
        pendingPrompt = null
        prompt.deferred.complete(selected)
        return true
    }

    fun resolveConfirm(answer: Boolean, of: DuelPrompt? = null): Boolean {
        val prompt = pendingPrompt as? DuelPrompt.Confirm ?: return false
        if (of != null && of !== prompt) return false
        if (waitingFor != null) return false
        pendingPrompt = null
        prompt.deferred.complete(answer)
        return true
    }

    /**
     * 選択肢の [index] 番目を答える。選択肢に無い番号は受け取らない（false）。やめる（[Interaction.OPTION_CANCELLED]）は、
     * やめられる問い合わせのときだけ（[cancelPrompt] と同じ）。エンジンは範囲の外の答えを端に寄せるので、受け取ると
     * -1 が1つ目、7 が最後の選択肢になり、選んでいない効果（「1枚ドローする」など）が黙って処理されていた（レビュー b5 の RC-4）。
     */
    fun resolveOption(index: Int, of: DuelPrompt? = null): Boolean {
        val prompt = pendingPrompt as? DuelPrompt.Options ?: return false
        if (of != null && of !== prompt) return false
        if (waitingFor != null) return false
        val valid = index in prompt.options.indices || (index == Interaction.OPTION_CANCELLED && prompt.cancellable)
        if (!valid) return false
        pendingPrompt = null
        prompt.deferred.complete(index)
        return true
    }

    /**
     * いま出ている問い合わせを「やめる」。やめられる問い合わせ（[DuelPrompt.cancellable]）で
     * なければ何もせずに false を返す。
     *
     * やめると、エンジンは何も払わず、カードも元の場所に戻して、その操作を終える。
     */
    fun cancelPrompt(of: DuelPrompt? = null): Boolean {
        val prompt = pendingPrompt ?: return false
        if (of != null && of !== prompt) return false
        if (waitingFor != null) return false
        if (!prompt.cancellable) return false
        when (prompt) {
            is DuelPrompt.CardSelection -> {
                pendingPrompt = null
                prompt.deferred.complete(emptyList())
            }

            is DuelPrompt.Options -> {
                pendingPrompt = null
                prompt.deferred.complete(Interaction.OPTION_CANCELLED)
            }

            // はい／いいえの問い合わせは「いいえ」がやめることに当たるので、ここでは扱わない。
            is DuelPrompt.Confirm -> return false
        }
        return true
    }

    // -- 「このターンは応答しない」 -------------------------------------------

    /**
     * プレイヤーごとの、「このターンは応答しない」を選んだターンの番号。
     * ターンの番号と比べて判定するので、ターンが変わると自然に解ける。
     */
    private val skipResponsesTurn = mutableStateMapOf<Int, Int>()

    /**
     * [playerIndex] が、このターンの間「相手の行動に対して発動するか」を聞かれないようにしているか。
     * 次のターンになると false に戻る。
     */
    fun skipsResponses(playerIndex: Int): Boolean = skipResponsesTurn[playerIndex] == state.turn

    /**
     * 「このターンは応答しない」を入れる／外す。
     *
     * 入れている間、エンジンは相手の発動・召喚・攻撃への応答と、相手のターン中の
     * 「〇〇フェイズに発動できるカードがあります」を聞かずに進める。
     * 強制の効果（フェイズの強制の効果も、聞かずに必ず起きる）、「〜できる」誘発効果の確認、
     * 自分のターンの操作と、自分のターンの「〇〇フェイズに発動できる」には影響しない。
     */
    fun setSkipResponses(playerIndex: Int, skip: Boolean) {
        if (skip) skipResponsesTurn[playerIndex] = state.turn else skipResponsesTurn.remove(playerIndex)
    }

    /**
     * いま出ている応答の問い合わせに「発動しない」と答え、このターンの残りは聞かれないようにする。
     * [canDeclineResponsesThisTurn] が false の問い合わせなら、何もせずに false を返す。
     */
    fun declineResponsesThisTurn(of: DuelPrompt? = null): Boolean {
        val prompt = pendingPrompt as? DuelPrompt.CardSelection ?: return false
        if (of != null && of !== prompt) return false
        if (waitingFor != null) return false
        if (!canDeclineResponsesThisTurn(prompt)) return false
        setSkipResponses(prompt.playerIndex, true)
        resolveSelection(emptyList(), prompt)
        return true
    }

    /**
     * その問い合わせで「このターンは応答しない」を選べるか。画面はこれが true のときだけ、その操作を出す。
     *
     * 相手の行動への応答（[PromptPurpose.RESPONSE]）と、相手のターン中の
     * 「〇〇フェイズに発動できる」（[PromptPurpose.PHASE_ACTIVATION]）だけ。
     * 自分のターンのフェイズの問い合わせは、自分から使う場面なので、エンジンは止めずに聞き続ける。
     * そこで選べるようにすると「このターンは聞かれない」と言いながら次のフェイズでまた聞くことになる。
     */
    fun canDeclineResponsesThisTurn(prompt: DuelPrompt?): Boolean {
        val selection = prompt as? DuelPrompt.CardSelection ?: return false
        return when (selection.info.purpose) {
            PromptPurpose.RESPONSE -> true
            PromptPurpose.PHASE_ACTIVATION -> selection.playerIndex != state.turnPlayerIndex
            else -> false
        }
    }

    /**
     * AI の番を始める。画面から、手番が変わったときに呼ぶ。
     *
     * 画面の置き場で動かすので、手番が戻って呼び出し元の処理が止められても、
     * ターン終了に続く処理（こちらのドローや、そこでの問い合わせ）は最後まで進む。
     * 同じターンに何度呼んでも、打つのは1度だけ。
     */
    fun startAiTurn(): Boolean {
        if (closed) return false
        val scope = scope ?: return false
        if (aiController == null || state.finished || state.turnPlayerIndex != aiIndex) return false
        if (aiTurnStarted == state.turn) return false
        aiTurnStarted = state.turn
        // 親はコントローラ（[actions]）。画面が離れても、CPU の番は最後まで打つ。
        scope.launch(actions) { runAiTurn() }
        return true
    }

    /**
     * AI に1ターン打たせる。[act] と同じ入口を通るので、人の操作と同時には動かない。
     * 人の操作（ターン終了と、それに続くドローなど）が終わるのを待ってから始める。
     */
    suspend fun runAiTurn() {
        val ai = aiController ?: return
        awaitIdle()
        if (state.finished || state.turnPlayerIndex != aiIndex) return
        val ticket = begin() ?: return
        // このターンの分だけを打つ。効果で手番が移ったあとに、相手のターンを終わらせないため。
        val turn = state.turn
        aiThinking = true
        try {
            // AI の1ターンは子のコルーチンで打つ。降参（[concede]）はこれだけを打ち切り、呼び出し元は止めない。
            coroutineScope {
                runningJob = launch {
                    val completed = guarded { ai.playTurn() }
                    // 途中で打ち切られると、相手の番のまま進まなくなる。
                    // ターンだけは終わらせて、デュエルを続けられるようにする。
                    if (!completed && !state.finished && state.turnPlayerIndex == aiIndex && state.turn == turn) {
                        guarded { endTurnImmediately() }
                    }
                }
            }
        } finally {
            aiThinking = false
            // 打ち切られて、この番が終わらなかった（[close]）。同じコントローラでもう一度始められるよう、始めた印を外す。
            if (!state.finished && state.turn == turn && state.turnPlayerIndex == aiIndex) aiTurnStarted = -1
            end(ticket)
        }
        // AI の1ターンの中で、手番が人を通り抜けて AI へ戻ってきた（AI がターンを終え、人のターンが始まってすぐ
        // 効果で終わった、など）。画面は手番の番号の変化で AI を動かすが、番号が 1→0→1 と1つの操作の中で戻ると、
        // 画面からは何も変わっていないように見える。ここで次のターンを始める（同じターンには1度しか打たない）。
        if (state.turn != turn) startAiTurn()
    }

    // -- 2人対戦の端末の受け渡し ---------------------------------------------------
    //
    // 2人で1台を使うとき、画面を見てよいのは「いま答える人」だけ。手番が替わったときと、
    // 手番の途中で相手に問い合わせ（応答など）が出たときは、端末を渡してもらってから見せる。
    // ここでは「誰が見ているべきか」と「誰を待っているか」だけを決める。覆いを描くのは画面。

    /**
     * 端末の受け渡しを使うか。画面が設定（hotseatHandover）から入れる。AI 戦では入れても働かない。
     * 既定は使わない（この値を入れない画面やテストでは、これまでどおり）。
     */
    var handoverEnabled by mutableStateOf(false)

    /**
     * 2人で1台の「厳しい窓」。入れると、相手が選べたかもしれないところ（応答の窓・相手のターンのフェイズの窓・相手の
     * 誘発）では、選べるものが無くても相手に端末を渡す（[Interaction.noChoiceWindow]）：覆いが出るかどうかから、何も
     * 分からない。切（既定）なら、覆いは相手が本当に選べるときだけ出る（渡す回数が少ない代わりに、「相手はいま応答
     * できる」ことは分かる：決定 D3）。画面が設定（hotseatStrictWindows）から入れる。[handoverEnabled] のときだけ働く。
     */
    var hotseatStrictWindows by mutableStateOf(false)

    /** 受け渡しが働いているか。2人対戦で、[handoverEnabled] のとき。 */
    val handoverActive: Boolean get() = handoverEnabled && !config.versusAi

    /**
     * いま端末を持っている（画面を見ている）と確かめたプレイヤー。デュエルの始めは誰とも確かめていないので null。
     * 受け渡しが働いているとき、画面はこの人を下側に描く（この人の手札だけを表で見せる）。
     */
    var holder by mutableStateOf<Int?>(null)
        private set

    /**
     * いま画面を見ているべきプレイヤー。答えを待っている問い合わせがあればその宛先。
     * 無ければ、操作の途中（効果の処理中）は今の持ち主のまま（途中で行ったり来たりさせない）、
     * 操作が終わっていればターンプレイヤー。
     */
    val expectedViewer: Int
        get() = pendingPrompt?.playerIndex ?: holder?.takeIf { busy } ?: state.turnPlayerIndex

    /**
     * 端末を渡してもらうのを待っている相手。待っていなければ null。
     * 受け渡しが働いていて、決着がついておらず、見ているべき人がまだ持っていないとき。
     * 画面はこれが入っている間、盤面と手札を覆って「〇〇に渡してください」と出し、[confirmHandover] を待つ。
     * その間は問い合わせを出さず（[shownPrompt] は null）、操作も答えも受け付けない。
     */
    val waitingFor: Int?
        get() {
            if (!handoverActive || state.finished) return null
            return expectedViewer.takeIf { it != holder }
        }

    /** 画面に出してよい問い合わせ。端末を渡してもらうのを待っている間は null（宛先の人がまだ見ていない）。 */
    val shownPrompt: DuelPrompt?
        get() = if (waitingFor != null) null else pendingPrompt

    /**
     * 画面に出してよいお知らせ。受け渡しが働いているときは、宛先のあるお知らせ（[DuelToast.playerIndex]）は
     * その人が端末を持つまで残しておく（消さずに待たせる）。両方へのお知らせはいつでも出す。
     */
    val shownToasts: List<DuelToast>
        get() = if (!handoverActive) toasts.toList()
        else toasts.filter { it.playerIndex == null || it.playerIndex == holder }

    /**
     * [waitingFor] の人が端末を持ったことを知らせる（覆いの「タップして続ける」）。
     * 待っていなければ何もせずに false。
     */
    fun confirmHandover(): Boolean {
        val next = waitingFor ?: return false
        holder = next
        return true
    }

    // -- 降参 -----------------------------------------------------------------

    /**
     * [playerIndex] が降参する。相手の勝ちで決着する（[GameState.outcome] に降参した人が残る）。
     *
     * いつでもできる：問い合わせの答え待ちの最中でも、AI の番の途中でも。動いている操作はその場で打ち切る。
     * 出ていた問い合わせは消え、打ち切った操作の続き（効果の処理・AI の次の手・あとからの問い合わせ）は起きない。
     * 操作中の印（[busy]）は、打ち切った操作の後片付けで下りる（同じコルーチンの置き場が次に動いたとき）。
     *
     * もう決着がついていれば何もせずに false。
     */
    fun concede(playerIndex: Int): Boolean {
        if (state.finished || playerIndex !in state.players.indices) return false
        engineRef.surrender(playerIndex)
        // もう答えられない問い合わせは、すぐに片付ける。
        pendingPrompt = null
        val job = runningJob
        if (job != null) {
            job.cancel(CancellationException("降参した"))
        } else if (running == null) {
            // 何も動いていなければ、決着を描き直してもらうだけ。
            revision++
        }
        return true
    }

    companion object {
        /** AI の1手ごとの間（ミリ秒）。演出の終わりを待ったうえで、さらに置く間。 */
        private const val AI_PAUSE_MILLIS = 350L

        /** エンジンの中で例外が起きたときに出すお知らせ。 */
        const val ACTION_FAILED_MESSAGE = "処理中に問題が起きました"
    }

    private inner class UiInteraction : Interaction {

        override suspend fun chooseCards(
            playerIndex: Int,
            prompt: String,
            candidates: List<CardInstance>,
            min: Int,
            max: Int
        ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, null)

        override suspend fun chooseCards(
            playerIndex: Int,
            prompt: String,
            candidates: List<CardInstance>,
            min: Int,
            max: Int,
            subject: CardInstance?
        ): List<CardInstance> =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo(subject = subject))

        override suspend fun chooseCards(
            playerIndex: Int,
            prompt: String,
            candidates: List<CardInstance>,
            min: Int,
            max: Int,
            info: PromptInfo
        ): List<CardInstance> {
            // 同じカードは1度だけ並べる。画面の一覧はカードごとに1行（uid が行の鍵）なので、同じカードが2度来ると
            // 画面ごと落ちる。エンジンは並べないはずだが、出てしまっても遊びを止めない（CardInstance の等しさは同一性）。
            val unique = if (candidates.size < 2) candidates else candidates.distinct()
            if (unique.isEmpty()) return emptyList()
            val deferred = CompletableDeferred<List<CardInstance>>()
            // 画面の「決定」は min 枚選ぶまで押せない。候補より多くを求める問い合わせは
            // エンジンが出さないはずだが、出てしまっても先へ進めるよう、候補の枚数までに抑える。
            // 打ち切られた操作（降参など）からは、もう問い合わせを出さない。
            currentCoroutineContext().ensureActive()
            val least = min.coerceIn(0, unique.size)
            pendingPrompt = DuelPrompt.CardSelection(
                playerIndex, prompt, unique, least, max.coerceAtLeast(least), deferred, info.subject, info
            )
            return deferred.await()
        }

        override suspend fun chooseZone(
            playerIndex: Int,
            prompt: String,
            freeZones: List<Int>
        ): Int? = freeZones.firstOrNull()

        override suspend fun confirm(playerIndex: Int, prompt: String): Boolean =
            confirm(playerIndex, prompt, null)

        override suspend fun confirm(
            playerIndex: Int,
            prompt: String,
            subject: CardInstance?
        ): Boolean = confirm(playerIndex, prompt, PromptInfo(subject = subject))

        override suspend fun confirm(
            playerIndex: Int,
            prompt: String,
            info: PromptInfo
        ): Boolean {
            // 打ち切られた操作（降参など）からは、もう問い合わせを出さない。
            currentCoroutineContext().ensureActive()
            val deferred = CompletableDeferred<Boolean>()
            pendingPrompt = DuelPrompt.Confirm(playerIndex, prompt, deferred, info.subject, info)
            return deferred.await()
        }

        override suspend fun chooseOption(
            playerIndex: Int,
            prompt: String,
            options: List<String>
        ): Int = chooseOption(playerIndex, prompt, options, PromptInfo())

        override suspend fun chooseOption(
            playerIndex: Int,
            prompt: String,
            options: List<String>,
            info: PromptInfo
        ): Int {
            // 選ぶものが1つしかなくても、やめられる問い合わせなら聞く（やめる機会を残す）。
            if (options.isEmpty()) return 0
            if (options.size == 1 && !info.cancellable) return 0
            // 打ち切られた操作（降参など）からは、もう問い合わせを出さない。
            currentCoroutineContext().ensureActive()
            val deferred = CompletableDeferred<Int>()
            pendingPrompt = DuelPrompt.Options(playerIndex, prompt, options, deferred, info)
            return deferred.await()
        }

        override suspend fun notify(playerIndex: Int, message: String) {
            toast(message, playerIndex)
        }

        override fun skipsResponses(playerIndex: Int): Boolean =
            this@DuelController.skipsResponses(playerIndex)

        /**
         * 選べるものの無い窓（[Interaction.noChoiceWindow]）。厳しい窓（[hotseatStrictWindows]）で端末を受け渡すときだけ、
         * 選べるものがあるときと同じ問い合わせ（候補の無いカードの選択）を出す：渡す覆い（[waitingFor]）は、選べるかどうか
         * に関わらず、選べたかもしれないところで出る。出し分けると、覆いが出たことで相手の伏せたカードが応答できる罠だと
         * （レビュー b6 の F8-5）、相手のデッキに表の効果で取れるカードがあると（第9回の F9-1）分かった。もう端末を持って
         * いる人には出さない（覆いは出ないので何も変わらず、空の問い合わせを何度も閉じさせない）。厳しい窓でなければ、
         * 聞かずに進む（決定 D3）。
         */
        override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) {
            if (!handoverActive || !hotseatStrictWindows || holder == playerIndex) return
            currentCoroutineContext().ensureActive()
            val deferred = CompletableDeferred<List<CardInstance>>()
            pendingPrompt = DuelPrompt.CardSelection(playerIndex, prompt, emptyList(), 0, 1, deferred, info.subject, info)
            deferred.await()
        }
    }
}

/**
 * 画面の上に出すお知らせ1つ。同じ文面が続いても区別できるよう番号を持つ。
 * [playerIndex] は宛先（エンジンがそのプレイヤーに伝えたもの）。両方へのお知らせなら null。
 */
data class DuelToast(val id: Long, val text: String, val playerIndex: Int? = null)

/**
 * 設定の「CPU の読み」の段が載せる読みの組み立て（game/CpuProduct.kt の3つ：[CpuProduct.READING_FAST]・
 * [CpuProduct.READING_NORMAL]・[CpuProduct.READING_DEEP]）。段を組み立てに振り分けるだけで、中身はそちらで決める。
 */
val CpuReading.plan: CpuReadingPlan
    get() = when (this) {
        CpuReading.FAST -> CpuProduct.READING_FAST
        CpuReading.NORMAL -> CpuProduct.READING_NORMAL
        CpuReading.BATTLE -> CpuProduct.READING_DEEP
    }

/**
 * 設定の「CPU の読み」（[CpuReading]）を、調整値 [tuning] に当てる。重み・カードの値・知ってよいことの段階・製品の決まりは
 * [tuning] のまま、読み（いつも読む深さと、ターンの山場の読み）だけを段の組み立て（[plan]）にする。盤面にも設定にも触らない、
 * ただの関数。
 */
fun CpuReading.applyTo(tuning: CpuTuning = CpuTuning.NEUTRAL): CpuTuning = plan.applyTo(tuning)

/**
 * AI 戦で打つ CPU。[tuning] は [DuelController] に渡す調整値、[trained] は鍛えた CPU（「CPUを鍛える」）を使うか、
 * [reading] は設定の「CPU の読み」。デュエルの準備の画面が「どの CPU と戦うか」を言うのにも使える。
 */
data class DuelCpu(val tuning: CpuTuning, val trained: Boolean, val reading: CpuReading)

/**
 * いまの設定とファイルで、AI 戦の CPU を決める：鍛えた CPU があって使う設定ならその調整値、無ければいまの CPU
 * （[CpuTuning.NEUTRAL]）。その上に設定の「CPU の読み」の段の読みを [applyTo] で載せ、製品の CPU の決まり（[CpuProduct.compose]：対戦の
 * 中の覚え・このターンに勝てるかの確かめ・固まった盤面でのデッキの残りの差）を載せる。どちらを使うかも、切るときも、[CpuProduct] で
 * 決める。
 */
fun LibraryRepository.duelCpu(): DuelCpu {
    val trained = training.duelTuning(library)
    val reading = settings.cpuReading
    return DuelCpu(CpuProduct.compose(reading.applyTo(trained ?: CpuTuning.NEUTRAL)), trained != null, reading)
}

/** 画面のデュエルを作る。AI 戦なら [duelCpu] の調整値で、CPU は画面の外の糸で考える。2人で遊ぶなら調整値はいまのまま。 */
internal fun LibraryRepository.newDuel(config: DuelConfig): DuelController = DuelController(
    library, config,
    tuning = if (config.versusAi) duelCpu().tuning else CpuTuning.NEUTRAL,
    thinker = CpuThinker.background()
)

/** プレイヤーごとに、UI と AI のどちらに問い合わせるかを振り分ける。 */
private class RoutingInteraction(
    private val ui: Interaction,
    private val ai: Interaction,
    private val aiIndex: Int
) : Interaction {

    private fun of(playerIndex: Int): Interaction =
        if (playerIndex == aiIndex) ai else ui

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        subject: CardInstance?
    ): List<CardInstance> =
        of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, subject)

    override suspend fun chooseZone(
        playerIndex: Int,
        prompt: String,
        freeZones: List<Int>
    ): Int? = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean =
        of(playerIndex).confirm(playerIndex, prompt)

    override suspend fun confirm(
        playerIndex: Int,
        prompt: String,
        subject: CardInstance?
    ): Boolean = of(playerIndex).confirm(playerIndex, prompt, subject)

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>
    ): Int = of(playerIndex).chooseOption(playerIndex, prompt, options)

    // 説明付きの問い合わせも、そのまま相手先へ渡す（ここで落とすと画面に届かない）。

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo
    ): List<CardInstance> =
        of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)

    override suspend fun confirm(
        playerIndex: Int,
        prompt: String,
        info: PromptInfo
    ): Boolean = of(playerIndex).confirm(playerIndex, prompt, info)

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>,
        info: PromptInfo
    ): Int = of(playerIndex).chooseOption(playerIndex, prompt, options, info)

    override fun skipsResponses(playerIndex: Int): Boolean =
        of(playerIndex).skipsResponses(playerIndex)

    override suspend fun notify(playerIndex: Int, message: String) =
        of(playerIndex).notify(playerIndex, message)

    override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) =
        of(playerIndex).noChoiceWindow(playerIndex, prompt, info)
}
