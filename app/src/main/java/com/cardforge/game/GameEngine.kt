package com.cardforge.game

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlin.math.min

data class CardLocation(val player: PlayerState, val zone: ZoneType, val index: Int)

/**
 * 盤面で起きた出来事。【条件】のイベント条件（「〜した場合」）の判定に使う。
 * [card] はその出来事の対象になったカード、[playerIndex] はその持ち主
 * （プレイヤーに対する出来事ならそのプレイヤー）。
 */
data class GameEvent(
    val type: GameEventType,
    val playerIndex: Int,
    val card: CardInstance? = null,
    /** 何がこの出来事を起こしたか。[GameEngine.emit] が解決中の原因を書き込む。 */
    val cause: EventCause = EventCause.UNKNOWN,
    /** [EventCause.EFFECT] のとき、その効果を発動したプレイヤー。 */
    val causePlayer: Int? = null,
    /** その出来事を起こしたカード。「罠カードの対象に取られた」などの判定に使う。 */
    val sourceCard: CardInstance? = null,
    /** ダメージ・回復の量やドローした枚数。演出で数字を見せるのに使う。 */
    val amount: Int = 0,
    /**
     * [card] が、この出来事で動く前に相手から見えていなかったか（手札・デッキ・裏側）。
     * 見えないまま別の見えない場所へ動いた（伏せカードが手札へ戻った、など）なら、字幕に名前を出さない。
     */
    val cardHidden: Boolean = false,
    /** ドローで引いたカード（引いた順）。画面の合図に添える。 */
    val cards: List<CardInstance> = emptyList(),
    /**
     * カードが動いた出来事で、[card] が動く前にあった領域。「このカードが破壊された場合」のような、場を離れた
     * カード自身の誘発を、動く前の場所（フィールド）で判定するのに使う（[GameEngine] の isTriggeredBy）。
     */
    val from: ZoneType? = null,
    /**
     * 画面への合図を出さない出来事。誘発と「〜したターン」の記録には使う。発動を終えた魔法・罠が墓地へ行くこと
     * （[BoardSignalKind] の決まりで合図にしない）に使う。
     */
    val quiet: Boolean = false,
    /**
     * 発動の出来事（[GameEventType.ACTIVATED]）で、発動した効果の番号（カードの発動なら [CARD_ACTIVATION]）。
     * 効果は、自分自身の発動には誘発しない（「カードが発動した場合」の効果が、自分の発動に答えて
     * 発動し続けることを止める）。ほかの出来事では null。
     */
    val clauseIndex: Int? = null
)

/**
 * デュエルのルール処理と効果解決を行うエンジン。
 *
 * プレイヤーへの問い合わせは全て [Interaction] 経由なので、同じコードで
 * 手動操作の対戦と AI の思考の両方を動かせる。
 */
class GameEngine(
    val state: GameState,
    private val interaction: Interaction,
    /**
     * シャッフルやランダムな選択に使う乱数。テストで種を決めると、同じデュエルを何度でも再現できる。
     */
    private val random: kotlin.random.Random = kotlin.random.Random.Default
) {

    // -----------------------------------------------------------------------
    // 出来事の原因
    // -----------------------------------------------------------------------

    /** いま処理している出来事の原因。[emit] が出来事に書き込む。 */
    private var causeKind = EventCause.UNKNOWN
    private var causePlayer: Int? = null
    private var causeSource: CardInstance? = null

    /** [block] の中で起きた出来事に、この原因を付ける。 */
    private inline fun <R> withCause(
        kind: EventCause,
        player: Int?,
        source: CardInstance?,
        block: () -> R
    ): R {
        val prevKind = causeKind
        val prevPlayer = causePlayer
        val prevSource = causeSource
        causeKind = kind
        causePlayer = player
        causeSource = source
        try {
            return block()
        } finally {
            causeKind = prevKind
            causePlayer = prevPlayer
            causeSource = prevSource
        }
    }

    /** いま処理している誘発のきっかけ。対象の指定「そのカード」に使う。 */
    private var currentTrigger: GameEvent? = null

    /**
     * 直前の処理で扱ったカード。
     * 「破壊した数だけ」「同名カードを」のような、前の処理を受けた指定に使う。
     * 効果ごとに数え直すので、1つの効果の中だけで見る。
     */
    private var affected: List<CardInstance> = emptyList()

    /**
     * 直前に効果が扱ったカード。[affected] と違い、効果をまたいで残る。
     * 「カードAで相手の手札を確認し、その後カードBでそれを破壊する」と
     * 書けるようにするためのもので、ターンが変わると忘れる。
     */
    private var lastHandled: List<CardInstance> = emptyList()
        // 1枚は1度だけ覚える（CardInstance の等しさは同一性）。同じカードが2度入ると、「直前に扱ったカード」から選ぶ
        // 問い合わせに同じカードが2枚並び（画面の一覧はカードごとに1行なので、落ちる）、レベルや枚数も2度数える。
        set(value) {
            field = if (value.size < 2) value else value.distinct()
        }

    private var lastAffected: List<CardInstance>
        get() = affected
        set(value) {
            affected = value
            // 空にするのは効果の数え直しなので、覚えている方は消さない。
            if (value.isNotEmpty()) lastHandled = value
        }

    /** 効果の処理が終わってから適用する、フェイズの進め方の変更。 */
    private var pendingAdvance: PhaseAdvance? = null

    /** 発動の入れ子の深さ。0 に戻ったときに [pendingAdvance] を適用する。 */
    private var activationDepth = 0

    /**
     * いま途中にある、ターンの始まり（[startNextTurn] のドローフェイズからメインフェイズ1に入るまで）の数。
     * 始まったばかりのターンを効果が終わらせると、その中で次のターンが始まって増えていく。
     */
    private var turnStartDepth = 0

    /** 始まったばかりのターンを、効果だけで続けて終わらせられる回数（両方のプレイヤーに1回ずつ）。 */
    private val MAX_TURNS_ENDED_AT_START = 2

    /**
     * いま発動を処理している最中のカード。
     * 解決の途中で同じカードをもう一度発動できてしまうのを防ぐ。
     */
    private val resolvingCards = mutableSetOf<String>()

    /**
     * 「カードを発動する」（[ActivateCardAction]）が、発動させるために手札・デッキから魔法・罠ゾーンへ表で置いたカード。
     * 表で場にあるカードはふつう「もう発動を終えた」ものなので、カードの発動（[canActivateCardItself]）を断る。
     * ここにあるカードはまだ発動していないので、断らない（伏せた次のターンから、の罠の決まりも、効果が発動させるので見ない）。
     * 番号の効果を発動したときも、それがそのカードの発動になる（発動時の効果も処理する）。
     */
    private val placedToActivate = mutableListOf<CardInstance>()

    private fun isPlacedToActivate(inst: CardInstance): Boolean = placedToActivate.any { it === inst }

    /**
     * 「この効果の発動に対して〜はカードの効果を発動できない」が働いている間、
     * 割り込めなくなる側。
     */
    private var noResponseFrom: PlayerRef? = null
    private var noResponseActivator: PlayerState? = null

    /** [player] が、いま起きている発動に割り込めるか。 */
    private fun canRespondNow(player: PlayerState): Boolean {
        val blocked = noResponseFrom ?: return true
        val activator = noResponseActivator ?: return true
        return when (blocked) {
            PlayerRef.BOTH -> false
            PlayerRef.SELF -> player !== activator
            PlayerRef.OPPONENT -> player === activator
        }
    }

    /** [block] の間、この発動に対して割り込めなくする。 */
    private inline fun <R> withoutResponses(
        from: PlayerRef?,
        activator: PlayerState,
        block: () -> R
    ): R {
        val prevFrom = noResponseFrom
        val prevActivator = noResponseActivator
        noResponseFrom = from
        noResponseActivator = activator
        try {
            return block()
        } finally {
            noResponseFrom = prevFrom
            noResponseActivator = prevActivator
        }
    }

    /** 種類を指定しなかったカウンターの置き場。 */
    private val DEFAULT_COUNTER = "counter"

    /**
     * 効果の数（ダメージ・回復・枚数・個数・トークンの数）の上限。編集画面の数の欄には上限が無いので、
     * エンジンの側で、ありえる範囲に収める（[resolveValue]）。ライフ8000のゲームでは十分に大きい。
     */
    private val MAX_VALUE = 1_000_000

    /** 発動した効果による攻撃力・守備力の増減の合計（[CardInstance.atkMod]）の上限。 */
    private val MAX_STAT_MOD = 2 * MAX_VALUE

    /** 効果が効果を呼ぶ連鎖の暴走を防ぐための深さ制限。 */
    private var triggerDepth = 0
    private val MAX_TRIGGER_DEPTH = 4

    /**
     * 1つの操作（カードの発動・召喚・攻撃・フェイズの移り変わりなど、外から始めた1つの処理）の中で、誘発して発動した
     * 効果と、効果が発動させたカードと、応答の発動の数（[activationBudgetLeft]）。深さの上限（[MAX_TRIGGER_DEPTH]）だけでは、同じ出来事に答える効果が N 枚あると、1つの操作で
     * N + N² + N³ + N⁴ 回の発動になり、画面が止まったように見え、プレイヤーに何百回も問い合わせていた。
     * 1つの操作の中では [MAX_TRIGGERS_PER_OPERATION] 回までにする。
     */
    private var triggersInOperation = 0
    private val MAX_TRIGGERS_PER_OPERATION = 32

    /** この操作で、誘発の数の上限で打ち切ったことを、もうログに書いたか。 */
    private var triggerBudgetNoted = false

    /**
     * この操作の中で、プレイヤーが「発動しない」と答えた任意の誘発効果（カードの uid と効果番号：[declineKey]）。同じ操作の
     * 中では、もう聞かない。発動した効果だけを数えていた（[triggersInOperation]）ので、断り続けると、1枚動くたびに、
     * 答えるカード全部について聞き直していた（5枚が「墓地へ送られた場合」に答える盤面で39枚を墓地へ送ると200回、2人対戦では
     * そのたびに端末を渡し合う）。同時に起きた出来事への任意の誘発は、まとめて1度だけ聞くのと同じにする。
     */
    private val declinedInOperation = HashSet<String>()

    private fun declineKey(inst: CardInstance, index: Int) = "${inst.uid}#${clauseKeyOf(inst, index)}"

    /**
     * いちばん外側の処理が始まるなら（発動の入れ子も誘発の途中でもない）、ここから新しい操作として数え直す。
     * 発動・召喚・攻撃（[activationDepth] を上げる入口）と、出来事を起こす入口（[emitEach]）で呼ぶ。
     */
    private fun startOperationIfOutermost() {
        if (activationDepth == 0 && triggerDepth == 0) {
            triggersInOperation = 0
            triggerBudgetNoted = false
            declinedInOperation.clear()
            reservedMoves.clear()
        }
    }

    /**
     * この操作で、まだ効果を発動できるか。できないなら、打ち切ったことを1度だけログに書く。
     *
     * 数えるのは、操作の中で起きた発動の全部：誘発した効果（[triggered]）と、効果が発動させたカード（「カードを発動する」）と、
     * 応答の発動。誘発だけを数えていたので、誘発した効果が「手札のカード3枚をランダムに発動する」と、発動したカードが手札に
     * 戻ってはまた発動され、1手で86回の発動と42回の問い合わせ（2人対戦では端末の受け渡し）になり、数秒止まった
     * （レビュー b5 の F5-10、生成したカードの対戦 61226003）。
     */
    private fun activationBudgetLeft(triggered: Boolean): Boolean {
        if (triggersInOperation < MAX_TRIGGERS_PER_OPERATION) return true
        if (!triggerBudgetNoted) {
            triggerBudgetNoted = true
            log(
                if (triggered) "誘発した効果が多すぎるため、この処理の中では、これ以上の誘発効果は発動しない。"
                else "発動した効果が多すぎるため、この処理の中では、これ以上の効果は発動しない。",
                LogKind.RULE
            )
        }
        return false
    }

    /** コストのカードの組み合わせを選び直してもらう回数の上限。 */
    private val MAX_COST_PICKS = 3

    /** 応答の発動をやめたときに、問い合わせへ戻る回数の上限。 */
    private val MAX_RESPONSE_REOFFERS = 3
    private var responseDepth = 0

    /** いま応答として発動しているカード。この効果の「無効にする」だけが、相手の行動を無効にする。 */
    private var respondingWith: CardInstance? = null

    /** 応答として発動したカードの「無効にする」が、実際に処理されたか。 */
    private var negationRequested = false

    /** いちばん最近、相手の行動を無効にした応答のカード。画面の合図（NEGATED）に添える。 */
    private var lastNegator: CardInstance? = null

    /** これまでにログへ書いた行数。やめた発動の行を取り下げるために数える。 */
    private var logCount = 0L

    /**
     * ログに1行書く。[kind] は行の種類、[actor] は主語のプレイヤー、[cards] は文に出てくるカード
     * （名前を伏せたカードも入れる。誰が知ってよいかは [GameState.addLog] が決める）。
     *
     * [shown] は、文に本当の名前を書いたカードのうち、書いた時点ではまだ見えていないもの（動く直前に書く
     * 「「X」は破壊された。」の裏側のカード、表から裏にした直後のカード）。名前を書くなら必ず渡す。
     * 渡さないカードは、書いた時点の決まりのまま伏せられる（同じ名前の別のカードを書いた行でも）。
     */
    private fun log(
        message: String,
        kind: LogKind = LogKind.NOTE,
        actor: PlayerState? = null,
        vararg cards: CardInstance?,
        shown: List<CardInstance?> = emptyList()
    ) {
        // 見積もりの「もしも」の盤面で動かしたカード（トークンが取り除かれた、など）は、本当には起きていない。
        if (estimateDepth > 0) return
        logCount++
        state.addLog(message, kind, actor?.index, cards.filterNotNull(), shown.filterNotNull())
    }

    /**
     * [mark] の時点より後に書いたログを取り下げる。
     *
     * プレイヤーが発動をやめたとき、「〇〇を発動。」の行だけが残ると、
     * 手札や伏せカードの名前が相手に知られてしまう。何も起きなかったことにするために消す。
     */
    private fun rollbackLog(mark: Long) {
        val extra = (logCount - mark).coerceAtLeast(0L)
        state.withdrawLog(extra.toInt())
        logCount = mark
    }

    /** コストの支払いがどう終わったか。 */
    private enum class CostOutcome {
        PAID,

        /** 払えなかった。途中まで払った分は元に戻してあり、盤面は払う前のまま。 */
        FAILED,

        /**
         * 払えなかったが、途中で払った分を戻せなかった（カードを見せた、など、
         * 出来事を起こしたあとで足りなくなった）。めったに起きない。
         */
        FAILED_AFTER_PAYING,

        /** 何も払わないうちに、プレイヤーがやめた。 */
        CANCELLED
    }

    /**
     * 盤面の写し。コストを払っている途中で足りなくなったとき、払う前へ戻すのに使う。
     * カードの置き場所とライフ、それにカードごとの状態（表裏・増減・カウンターなど）を覚える。
     */
    private class BoardSnapshot(private val state: GameState) {
        private class Seat(
            val life: Int,
            val deck: List<CardInstance>,
            val hand: List<CardInstance>,
            val graveyard: List<CardInstance>,
            val banished: List<CardInstance>,
            val monsterZones: List<CardInstance?>,
            val spellTrapZones: List<CardInstance?>
        )

        private class Look(card: CardInstance) {
            val position = card.position
            val faceDown = card.faceDown
            val atkMod = card.atkMod
            val defMod = card.defMod
            val setOnTurn = card.setOnTurn
            val summonedOnTurn = card.summonedOnTurn
            val hasAttacked = card.hasAttacked
            val positionChangedThisTurn = card.positionChangedThisTurn
            val turnProtections = card.turnProtections.toList()
            val counters = card.counters.toMap()
            val attackLockedThisTurn = card.attackLockedThisTurn
            val summonedByUid = card.summonedByUid
            val revealedUntilTurn = card.revealedUntilTurn
            val statChanges = card.statChanges.toList()
            val turnProtectionOrigins = card.turnProtectionOrigins.toMap()
            val attackLockOrigin = card.attackLockOrigin
            val placedFaceUpOnTurn = card.placedFaceUpOnTurn
            val timesMoved = card.timesMoved

            fun putBack(card: CardInstance) {
                card.position = position
                card.faceDown = faceDown
                card.atkMod = atkMod
                card.defMod = defMod
                card.setOnTurn = setOnTurn
                card.summonedOnTurn = summonedOnTurn
                card.hasAttacked = hasAttacked
                card.positionChangedThisTurn = positionChangedThisTurn
                card.turnProtections.clear()
                card.turnProtections.addAll(turnProtections)
                card.counters.clear()
                card.counters.putAll(counters)
                card.attackLockedThisTurn = attackLockedThisTurn
                card.summonedByUid = summonedByUid
                card.revealedUntilTurn = revealedUntilTurn
                card.statChanges.clear()
                card.statChanges.addAll(statChanges)
                card.turnProtectionOrigins.clear()
                card.turnProtectionOrigins.putAll(turnProtectionOrigins)
                card.attackLockOrigin = attackLockOrigin
                card.placedFaceUpOnTurn = placedFaceUpOnTurn
                // 払う前へ戻したカードは、動かなかったことになる（選んだカード・出来事のときの場所の印と食い違わない）。
                card.timesMoved = timesMoved
            }
        }

        private val seats = state.players.map {
            Seat(
                it.life, it.deck.toList(), it.hand.toList(), it.graveyard.toList(), it.banished.toList(),
                it.monsterZones.toList(), it.spellTrapZones.toList()
            )
        }

        private val looks = java.util.IdentityHashMap<CardInstance, Look>().also { map ->
            state.players.forEach { p ->
                (p.deck + p.hand + p.graveyard + p.banished + p.monsters + p.spellsAndTraps)
                    .forEach { map[it] = Look(it) }
            }
        }

        fun restore() {
            state.players.forEachIndexed { i, p ->
                val seat = seats[i]
                p.life = seat.life
                fun MutableList<CardInstance>.refill(cards: List<CardInstance>) {
                    clear()
                    addAll(cards)
                }
                p.deck.refill(seat.deck)
                p.hand.refill(seat.hand)
                p.graveyard.refill(seat.graveyard)
                p.banished.refill(seat.banished)
                seat.monsterZones.forEachIndexed { zone, card -> p.monsterZones[zone] = card }
                seat.spellTrapZones.forEachIndexed { zone, card -> p.spellTrapZones[zone] = card }
            }
            looks.forEach { (card, look) -> look.putBack(card) }
        }
    }

    /** 発動を試みた結果。 */
    private enum class Activation {
        /** 発動した（無効にされた場合も含む）。 */
        DONE,

        /** 発動できなかった。 */
        REFUSED,

        /** プレイヤーが途中でやめた。何も払っておらず、カードも元の場所にある。 */
        CANCELLED
    }

    /**
     * どちらかのプレイヤーから中身が見えていないカードか（[GameState.isPublic] の逆）。
     * 手札（公開中を除く）とデッキのカード、それに伏せてあるカードが当てはまる。
     * 決まりは Visibility.kt の1か所だけにある。
     */
    private fun isHidden(inst: CardInstance): Boolean = !state.isPublic(inst)

    /** [viewer] がそのカードの中身を見てよいか（[GameState.mayKnow]）。 */
    private fun shownTo(viewer: PlayerState, inst: CardInstance): Boolean =
        state.mayKnow(inst, viewer.index)

    // -----------------------------------------------------------------------
    // 問い合わせの窓口
    //
    // エンジンからプレイヤーへの問い合わせは、すべてここを通す。答える人に見えないカード（決定14）を
    // 候補ごとに印を付け（[PromptInfo.hiddenCandidates]）、見えないきっかけのカード（subject）は外す。
    // -----------------------------------------------------------------------

    /** 答える人 [playerIndex] 向けに、問い合わせの説明を整える。 */
    private fun forAnswerer(info: PromptInfo, playerIndex: Int, candidates: List<CardInstance>): PromptInfo =
        info.copy(
            subject = info.subject?.takeIf { state.mayKnow(it, playerIndex) },
            source = info.source?.takeIf { state.mayKnow(it, playerIndex) },
            hiddenCandidates = candidates.filter { !state.mayKnow(it, playerIndex) }
        )

    // 決着がついたあとは、何も聞かない（結果の画面の上に問い合わせを出さない）。聞かずに、何も選ばない・
    // 「いいえ」・「やめる」の答えを返す。呼んだ側は、決着を見て続きをやめる（[GameState.finished]）。

    private suspend fun askCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo = PromptInfo()
    ): List<CardInstance> =
        if (state.finished) emptyList()
        else {
            if (candidates.isNotEmpty()) countPrompt(playerIndex)
            interaction.chooseCards(playerIndex, prompt, candidates, min, max, forAnswerer(info, playerIndex, candidates))
        }

    private suspend fun askConfirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean =
        if (state.finished) false
        else {
            countPrompt(playerIndex)
            interaction.confirm(playerIndex, prompt, forAnswerer(info, playerIndex, emptyList()))
        }

    private suspend fun askOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>,
        info: PromptInfo = PromptInfo()
    ): Int =
        if (state.finished) Interaction.OPTION_CANCELLED
        else {
            if (options.size > 1 || (options.isNotEmpty() && info.cancellable)) countPrompt(playerIndex)
            interaction.chooseOption(playerIndex, prompt, options, forAnswerer(info, playerIndex, emptyList()))
        }

    /**
     * これまでに出した問い合わせの通し番号（選べるものの無い窓 [noChoiceWindow] も）。画面が聞かずに答えるもの（候補の
     * 無いカードの選択、やめられない1つだけの選択肢）は数えない。
     */
    private var promptSeq = 0

    /**
     * プレイヤーごとの、最後に出した問い合わせの通し番号（[promptSeq]）。出来事ごとの窓（[emitEach]）が、その出来事の
     * 処理の最後に聞かれたのがその人かを見る。
     */
    private val lastPromptSeq = IntArray(2)

    private fun countPrompt(playerIndex: Int) {
        promptSeq++
        if (playerIndex in lastPromptSeq.indices) lastPromptSeq[playerIndex] = promptSeq
    }

    /**
     * [playerIndex] に、選べるものの無い窓を知らせる（[Interaction.noChoiceWindow]）。持っているカードに関わらず、
     * 選べたかもしれないところでは必ず呼ぶ（決定 D3：出すかどうかは画面が決める。2人で1台の「厳しい窓」のときだけ
     * 端末を渡してもらう）。持っているカードで呼び分けていたので、相手から見えない自分のデッキの中身が、覆いが出る
     * かどうかで分かった（レビュー b6 第9回の F9-1）。
     */
    private suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) {
        if (state.finished) return
        countPrompt(playerIndex)
        interaction.noChoiceWindow(playerIndex, prompt, forAnswerer(info, playerIndex, emptyList()))
    }

    /** プレイヤーにだけ伝えるお知らせ。決着がついたあとは出さない（結果の画面に、終わった操作の話を重ねない）。 */
    private suspend fun tell(playerIndex: Int, message: String) {
        if (state.finished) return
        interaction.notify(playerIndex, message)
    }

    /**
     * 誘発効果のきっかけになった出来事を、問い合わせに添える形にする。
     * [viewer] から見えないカードは入れない（相手が引いたカードなど）。
     */
    private fun triggerOf(event: GameEvent, viewer: PlayerState): PromptTrigger {
        val kind = when (event.type) {
            GameEventType.ACTIVATED -> PromptTriggerKind.ACTIVATION
            GameEventType.SUMMONED,
            GameEventType.NORMAL_SUMMONED,
            GameEventType.SPECIAL_SUMMONED -> PromptTriggerKind.SUMMON
            GameEventType.ATTACK_DECLARED,
            GameEventType.ATTACK_TARGETED -> PromptTriggerKind.ATTACK
            else -> PromptTriggerKind.EVENT
        }
        // 攻撃の出来事は「攻撃した側」と「攻撃された側」の2通りで届く。向きをそろえる。
        val attacked = event.type == GameEventType.ATTACK_TARGETED
        // 発動したカードは、発動したことで相手にも見せている（ログにも名前が出る）。
        // 手札で発動したモンスター効果のように、まだ手札にあるカードでも伏せない。
        val card = (if (attacked) event.sourceCard else event.card)
            ?.takeIf { event.type == GameEventType.ACTIVATED || shownTo(viewer, it) }
        // 攻撃宣言の出来事では、攻撃の対象が sourceCard に入っている（直接攻撃なら対象は無い）。
        val attackTarget = when (event.type) {
            GameEventType.ATTACK_DECLARED -> event.sourceCard?.takeIf {
                it !== event.card && locate(it)?.zone == ZoneType.MONSTER_ZONE
            }
            GameEventType.ATTACK_TARGETED -> event.card
            else -> null
        }
        return PromptTrigger(
            kind = kind,
            playerIndex = if (attacked) 1 - event.playerIndex else event.playerIndex,
            card = card,
            target = attackTarget?.takeIf { shownTo(viewer, it) },
            directAttack = event.type == GameEventType.ATTACK_DECLARED && attackTarget == null,
            summary = event.type.label
        )
    }

    /**
     * 発動できなかったことをログに残す。
     *
     * ログはどちらのプレイヤーも読めるので、相手から見えていないカードは名前も理由も書かない
     * （理由にカード名や中身が入ることがある）。本人には [Interaction.notify] で詳しく伝える。
     */
    private fun logFailedActivation(inst: CardInstance, controller: PlayerState, reason: String) {
        // コストが足りない理由の詳しい説明（「（候補でいちばん低いのは「X」…）」）には、発動した人のデッキや手札の
        // カードの名前が入ることがある。ログには「【コスト】を支払えない。」までを書き、詳しくは本人にだけ伝える。
        val public = if (reason.startsWith(COST_UNPAYABLE)) COST_UNPAYABLE else reason
        if (isHidden(inst)) log("${controller.name}はカードを発動できなかった。", LogKind.ACTIVATE, controller, inst)
        else log("「${inst.card.name}」は発動できなかった：$public", LogKind.ACTIVATE, controller, inst, shown = listOf(inst))
    }

    /** 発動できない理由のうち、コストが足りないもの。後ろに本人向けの詳しい説明（[costShortfall]）が付く。 */
    private val COST_UNPAYABLE = "【コスト】を支払えない。"

    /**
     * ログに書く、いまの場所のままのカードの呼び名。
     * 相手から見えていないカードなら名前を書かず、「Bの裏側のカード」「Bの手札のカード」のように書く。
     * ログはどちらのプレイヤーも読むため（決定14）。
     */
    private fun logName(inst: CardInstance): String = state.publicName(inst)

    /** 名前を伏せるときの呼び名。どこにある、誰のカードかだけを書く（[GameState.hiddenLabel]）。 */
    private fun hiddenName(inst: CardInstance): String = state.hiddenLabel(inst)

    /** 墓地へ送ると、見えない場所（手札・デッキ）へ差し替えられるか。 */
    private fun staysHiddenWhenSentToGrave(inst: CardInstance): Boolean =
        when (replacedDestination(inst)) {
            MoveDestination.HAND, MoveDestination.DECK_TOP, MoveDestination.DECK_BOTTOM -> true
            else -> false
        }

    /**
     * 墓地へ送るカードの呼び名。見えないカードが、差し替えで見えない場所へ行くなら名前を伏せる。
     * 墓地や除外ゾーンへ行くなら、表向きになるので名前を書いてよい。
     */
    private fun graveboundName(inst: CardInstance): String =
        if (isHidden(inst) && staysHiddenWhenSentToGrave(inst)) hiddenName(inst) else "「${inst.card.name}」"

    /** [graveboundName] が本当の名前を書くなら、そのカード（ログの [log] の shown に渡す）。 */
    private fun graveboundShown(inst: CardInstance): List<CardInstance> =
        if (isHidden(inst) && staysHiddenWhenSentToGrave(inst)) emptyList() else listOf(inst)

    // =======================================================================
    // 位置の特定と移動
    // =======================================================================

    fun zoneCards(player: PlayerState, zone: ZoneType): List<CardInstance> = when (zone) {
        ZoneType.MONSTER_ZONE -> player.monsterZones.filterNotNull()
        ZoneType.SPELL_TRAP_ZONE -> player.spellTrapZones.filterNotNull()
        ZoneType.FIELD -> player.monsterZones.filterNotNull() + player.spellTrapZones.filterNotNull()
        ZoneType.HAND -> player.hand.toList()
        ZoneType.DECK -> player.deck.toList()
        ZoneType.GRAVEYARD -> player.graveyard.toList()
        ZoneType.BANISHED -> player.banished.toList()
    }

    fun locate(inst: CardInstance): CardLocation? {
        val memo = locateMemo ?: return state.locationOf(inst)
        if (memo.containsKey(inst)) return memo[inst]
        return state.locationOf(inst).also { memo[inst] = it }
    }

    // -----------------------------------------------------------------------
    // 読むだけの問い合わせの間の覚え書き
    //
    // 「いま働いている永続効果」（[activeContinuous]）を出すには、全てのカードの永続効果の【条件】を調べ直す。
    // 発動できるカードの一覧のような問い合わせは、その中でこれを何百回も求めていた（カードごと・候補ごとに）。
    // 盤面を変えない問い合わせ（[query]）の間は、盤面は変わらないので、1度求めた結果とカードの場所を覚えて使い回す。
    // いちばん外側の問い合わせが終わると捨てる（次の問い合わせは、そのときの盤面で求め直す）。
    // 「もしも」の盤面（[whatIf]）に入る・出るとき、その中で盤面を書き換えたときも捨てる（[forgetQueryMemo]）。
    // -----------------------------------------------------------------------

    private var queryDepth = 0
    private var memoOwnContinuous: List<Triple<CardInstance, PlayerState, EffectClause>>? = null
    private var memoActiveContinuous: List<Triple<CardInstance, PlayerState, EffectClause>>? = null
    private var locateMemo: java.util.IdentityHashMap<CardInstance, CardLocation?>? = null

    /** 盤面を変えない問い合わせとして [block] を動かす。中では永続効果とカードの場所を覚えて使い回す。 */
    private inline fun <R> query(block: () -> R): R {
        if (queryDepth++ == 0) locateMemo = java.util.IdentityHashMap()
        try {
            return block()
        } finally {
            if (--queryDepth == 0) {
                forgetQueryMemo()
                locateMemo = null
            }
        }
    }

    /** 覚えた永続効果とカードの場所を捨てる。問い合わせの途中で盤面を（「もしも」で）書き換えたときに呼ぶ。 */
    private fun forgetQueryMemo() {
        memoOwnContinuous = null
        memoActiveContinuous = null
        locateMemo?.clear()
        inForceUnknown.fill(null)
    }

    fun isOnField(inst: CardInstance): Boolean {
        val zone = locate(inst)?.zone ?: return false
        return zone == ZoneType.MONSTER_ZONE || zone == ZoneType.SPELL_TRAP_ZONE
    }

    private fun removeFromCurrent(inst: CardInstance): CardLocation? {
        val loc = locate(inst) ?: return null
        // 持ち主がまだ決まっていなければ、いまある場所のプレイヤー（テストで直接置いたカード）。
        if (inst.ownerIndex !in state.players.indices) inst.ownerIndex = loc.player.index
        // 「その領域にある限り」見せていたカードは、領域を移ると見えなくなる（デッキで見せたカードを引いても、手札では伏せる）。
        inst.revealedUntilTurn = -1
        inst.timesMoved++
        // 表側で置かれた印は、その場所にある間だけ。
        inst.placedFaceUpOnTurn = -1
        when (loc.zone) {
            ZoneType.MONSTER_ZONE -> loc.player.monsterZones[loc.index] = null
            ZoneType.SPELL_TRAP_ZONE -> loc.player.spellTrapZones[loc.index] = null
            ZoneType.HAND -> loc.player.hand.remove(inst)
            ZoneType.DECK -> loc.player.deck.remove(inst)
            ZoneType.GRAVEYARD -> loc.player.graveyard.remove(inst)
            ZoneType.BANISHED -> loc.player.banished.remove(inst)
            ZoneType.FIELD -> Unit
        }
        return loc
    }

    /** フィールドを離れたカードの一時的な状態をリセットする。 */
    private fun resetInstance(inst: CardInstance) {
        inst.atkMod = 0
        inst.defMod = 0
        inst.faceDown = false
        inst.position = Position.ATTACK
        inst.hasAttacked = false
        inst.positionChangedThisTurn = false
        inst.summonedOnTurn = -1
        inst.setOnTurn = -1
        inst.turnProtections.clear()
        inst.attackLockedThisTurn = false
        inst.revealedUntilTurn = -1
        inst.summonedByUid = null
        inst.counters.clear()
        inst.statChanges.clear()
        inst.turnProtectionOrigins.clear()
        inst.attackLockOrigin = null
        inst.placedFaceUpOnTurn = -1
    }

    fun applyPosition(inst: CardInstance, position: Position) {
        when (position) {
            Position.ATTACK -> {
                inst.faceDown = false
                inst.position = Position.ATTACK
            }

            Position.DEFENSE -> {
                inst.faceDown = false
                inst.position = Position.DEFENSE
            }

            Position.FACE_DOWN_DEFENSE -> {
                inst.faceDown = true
                inst.position = Position.DEFENSE
            }
        }
    }

    /**
     * 墓地へ送る。
     *
     * トークンはゲームから取り除かれる。
     * 「墓地へ送られる代わりに」の永続効果があれば、その行き先に差し替える。
     */
    fun sendToGraveyard(inst: CardInstance) {
        val replacement = replacedDestination(inst)
        if (replacement != null) {
            log("${graveboundName(inst)}は墓地へ送られる代わりに${replacement.label}。", LogKind.MOVE, null, inst, shown = graveboundShown(inst))
            moveForCost(inst, replacement)
            return
        }
        removeFromCurrent(inst) ?: return
        resetInstance(inst)
        if (inst.card.isToken) {
            log("トークン「${inst.card.name}」はゲームから取り除かれた。", LogKind.MOVE, null, inst, shown = listOf(inst))
            return
        }
        ownerOf(inst).graveyard.add(inst)
    }

    /**
     * カードの持ち主（[CardInstance.ownerIndex]）。場を離れるカードは持ち主の領域へ行く。
     * [removeFromCurrent] のあとに呼ぶ（そこで、まだ決まっていなければ決める）。
     */
    private fun ownerOf(inst: CardInstance): PlayerState =
        state.players.getOrNull(inst.ownerIndex) ?: locate(inst)?.player ?: state.turnPlayer

    /** 「墓地へ送られる代わりに」の永続効果があれば、その行き先。 */
    private fun replacedDestination(inst: CardInstance): MoveDestination? =
        withoutRecursion<MoveDestination?>(null) {
            activeContinuous().firstNotNullOfOrNull { (source, owner, clause) ->
                clause.actions
                    .filterIsInstance<ReplaceDestinationAction>()
                    .firstOrNull { affects(it.scope, source, owner, inst) }
                    ?.to
            }
            // 墓地へ送るへの差し替えは何も変わらないので無視する。
            ?.takeIf { it != MoveDestination.GRAVEYARD }
        }

    fun banish(inst: CardInstance) {
        removeFromCurrent(inst) ?: return
        resetInstance(inst)
        if (inst.card.isToken) {
            log("トークン「${inst.card.name}」はゲームから取り除かれた。", LogKind.MOVE, null, inst, shown = listOf(inst))
            return
        }
        ownerOf(inst).banished.add(inst)
    }

    fun returnToHand(inst: CardInstance) {
        removeFromCurrent(inst) ?: return
        resetInstance(inst)
        if (inst.card.isToken) {
            log("トークン「${inst.card.name}」はゲームから取り除かれた。", LogKind.MOVE, null, inst, shown = listOf(inst))
            return
        }
        ownerOf(inst).hand.add(inst)
    }

    fun returnToDeck(inst: CardInstance, toBottom: Boolean) {
        removeFromCurrent(inst) ?: return
        resetInstance(inst)
        if (inst.card.isToken) {
            log("トークン「${inst.card.name}」はゲームから取り除かれた。", LogKind.MOVE, null, inst, shown = listOf(inst))
            return
        }
        val deck = ownerOf(inst).deck
        if (toBottom) deck.add(inst) else deck.add(0, inst)
    }

    /**
     * [byBattle] が true なら戦闘破壊。永続効果の破壊耐性はここで見る。
     * 戦闘で破壊されるのはモンスターゾーンにいるモンスターだけ。ほかの場所へ動いたカードは何もしない。
     */
    suspend fun destroy(inst: CardInstance, byBattle: Boolean = false) {
        val loc = locate(inst) ?: return
        if (byBattle && loc.zone != ZoneType.MONSTER_ZONE) return
        // 墓地・除外ゾーンのカードは破壊できない（「破壊された」と書いたり、墓地の並びを変えたり、除外ゾーンから墓地へ
        // 動かしたりしない）。破壊の効果もこれらを候補にしない（[canHandle]）。
        if (loc.zone == ZoneType.GRAVEYARD || loc.zone == ZoneType.BANISHED) return
        val wasOnField = loc.zone == ZoneType.MONSTER_ZONE || loc.zone == ZoneType.SPELL_TRAP_ZONE

        if (survivesDestruction(inst, byBattle)) {
            // 場に残ったままなので、裏側のカードなら名前は伏せる。
            val kind = if (byBattle) ProtectionKind.BATTLE_DESTRUCTION else ProtectionKind.EFFECT_DESTRUCTION
            log("${logName(inst)}は${kind.label}。", LogKind.RULE, null, inst)
            return
        }

        val hidden = isHidden(inst)
        val keepsName = hidden && staysHiddenWhenSentToGrave(inst)
        log(
            if (keepsName) "${hiddenName(inst)}は破壊された。"
            else "${loc.player.name}の「${inst.card.name}」は破壊された。",
            LogKind.MOVE, loc.player, inst, shown = if (keepsName) emptyList() else listOf(inst)
        )
        // 墓地へ送る。「代わりに」で手札・デッキ・除外へ行ったなら、出来事も実際に行った先のもの
        // （墓地へ送られた、は起こさない）。手札やデッキで破壊されたカードも、墓地へ送られたことは起こす。
        val moved = relocate(inst, MoveDestination.GRAVEYARD)
        val cause = if (byBattle) EventCause.BATTLE else causeKind
        val by = if (byBattle) null else causePlayer
        val from = if (byBattle) null else causeSource
        if (!wasOnField && moved.isEmpty()) return
        val events = listOf(GameEvent(GameEventType.DESTROYED, loc.player.index, inst, cardHidden = hidden, from = loc.zone)) + moved
        emit(*events.map { it.copy(cause = cause, causePlayer = by, sourceCard = from) }.toTypedArray())
    }

    /** 破壊しようとしても場に残るか（場のカードの「破壊されない」耐性）。見積もり（[estimateStep]）も同じ決まりで見る。 */
    private fun survivesDestruction(inst: CardInstance, byBattle: Boolean): Boolean {
        val zone = locate(inst)?.zone
        if (zone != ZoneType.MONSTER_ZONE && zone != ZoneType.SPELL_TRAP_ZONE) return false
        return hasProtection(inst, if (byBattle) ProtectionKind.BATTLE_DESTRUCTION else ProtectionKind.EFFECT_DESTRUCTION)
    }

    /**
     * [target] を [destination] のモンスターゾーン [zone] に出す（特殊召喚の、カードを置くところだけ）。元の場所を返す。
     * 表示形式は呼ぶ側が決める。効果の処理（[applyAction]・[runMaterialSummon]）も見積もり（[estimateStep]）もここで置く。
     */
    private fun putIntoMonsterZone(
        target: CardInstance,
        destination: PlayerState,
        zone: Int,
        source: CardInstance?
    ): CardLocation? {
        val from = removeFromCurrent(target)
        resetInstance(target)
        destination.monsterZones[zone] = target
        target.summonedOnTurn = state.turn
        // 「このカードの効果によって特殊召喚された」の判定に使う。
        target.summonedByUid = source?.uid
        return from
    }

    /**
     * [target] を [controller] の魔法・罠ゾーン [zone] に置く（セット・表側で置く、の置くところだけ）。元の領域を返す。
     * 表側で置いたカードは、まだ発動していない（[CardInstance.placedFaceUpOnTurn]）。
     */
    private fun putIntoSpellTrapZone(
        target: CardInstance,
        controller: PlayerState,
        zone: Int,
        faceDown: Boolean
    ): ZoneType? {
        val origin = removeFromCurrent(target)?.zone
        resetInstance(target)
        controller.spellTrapZones[zone] = target
        target.faceDown = faceDown
        if (faceDown) target.setOnTurn = state.turn else target.placedFaceUpOnTurn = state.turn
        return origin
    }

    /**
     * [inst] を [to] へ動かし、それで起きた出来事（墓地へ送られた・除外された・場を離れた）を返す。出来事は
     * まだ起こさない（呼んだ側が [emit] する。コストなら払い終えてから）。
     *
     * 出来事は、動く前の場所と実際に着いた先から決める。墓地へ送るカードが「代わりに」の差し替えで手札・デッキ・
     * 除外ゾーンへ行ったなら、墓地へ送られた、は起こさない。ゲームから取り除かれたトークンは、場を離れた、だけ。
     * 捨てる・デッキから墓地へ送る・リリース・コスト・素材・手札の上限・【発動後】の片付け、のどの移動もここを通す。
     * これまでは破壊と一部の効果だけが出来事を起こしていて、捨てたカードの「墓地へ送られた場合」が起きなかった。
     *
     * [quiet] は画面に合図を出さない出来事にする（発動を終えた魔法・罠が墓地へ行くとき）。
     */
    private fun relocate(inst: CardInstance, to: MoveDestination, quiet: Boolean = false): List<GameEvent> {
        val loc = locate(inst) ?: return emptyList()
        val hidden = isHidden(inst)
        val wasOnField = loc.zone == ZoneType.MONSTER_ZONE || loc.zone == ZoneType.SPELL_TRAP_ZONE
        moveForCost(inst, to)
        val now = locate(inst)?.zone
        if (now == loc.zone && locate(inst)?.player === loc.player) return emptyList()
        fun event(type: GameEventType) =
            GameEvent(type, loc.player.index, inst, cardHidden = hidden, from = loc.zone, quiet = quiet)
        return listOfNotNull(
            event(GameEventType.SENT_TO_GRAVEYARD).takeIf { now == ZoneType.GRAVEYARD },
            event(GameEventType.BANISHED).takeIf { now == ZoneType.BANISHED },
            event(GameEventType.LEFT_FIELD).takeIf {
                wasOnField && now != ZoneType.MONSTER_ZONE && now != ZoneType.SPELL_TRAP_ZONE
            }
        )
    }

    /** [relocate] で動かし、その出来事をすぐに起こす。 */
    private suspend fun relocateNow(inst: CardInstance, to: MoveDestination, quiet: Boolean = false) {
        val events = relocate(inst, to, quiet)
        if (events.isNotEmpty()) emit(*events.toTypedArray())
    }

    // =======================================================================
    // 永続の効果（【発動タイプ】が「永続」の効果）
    // =======================================================================

    /**
     * 永続の効果を調べている最中かどうか。
     * 適用範囲の絞り込みがまた永続の効果を参照して堂々巡りになるのを防ぐ。
     */
    private var resolvingContinuous = false

    /**
     * いま適用されている永続の効果を、持ち主とセットで集める。
     *
     * 自前の効果を先に集めてから、そこで与えられた効果の中の永続効果を足す。
     * 与えられた効果はさらに効果を与えられないので、2段で打ち止めになる。
     */
    private fun activeContinuous(): List<Triple<CardInstance, PlayerState, EffectClause>> {
        val memo = queryDepth > 0 && resolvingContinuous
        if (memo) memoActiveContinuous?.let { return it }
        val own = ownContinuous()
        // 効果を与える永続効果が1つも働いていなければ、与えられた効果を探すまでもない。
        val granted = if (own.none { (_, _, clause) -> clause.actions.any { it is GrantEffectAction } }) emptyList()
        else continuousFrom { inst -> grantsFor(own, inst) }
        val result = own + granted
        if (memo) memoActiveContinuous = result
        return result
    }

    /** カード自身に書かれた永続効果のうち、いま働いているもの（与えられた効果は含まない）。 */
    private fun ownContinuous(): List<Triple<CardInstance, PlayerState, EffectClause>> {
        val memo = queryDepth > 0 && resolvingContinuous
        if (memo) memoOwnContinuous?.let { return it }
        val result = continuousFrom(own = true) { it.card.effect }
        if (memo) memoOwnContinuous = result
        return result
    }

    private fun continuousFrom(
        /** カード自身に書かれた効果を集めるか（与えられた効果なら false）。 */
        own: Boolean = false,
        effectFor: (CardInstance) -> EffectText?
    ): List<Triple<CardInstance, PlayerState, EffectClause>> {
        val result = mutableListOf<Triple<CardInstance, PlayerState, EffectClause>>()
        for (player in state.players) {
            // 領域ごとに見る。どこにあるかが分かっているので、カードごとに場所を探し直さない（盤面が大きいと重い）。
            fun scan(cards: List<CardInstance?>, zone: ZoneType) {
                for (inst in cards) {
                    if (inst == null) continue
                    // 裏側のカードの効果は働かない。
                    if (inst.faceDown && (zone == ZoneType.MONSTER_ZONE || zone == ZoneType.SPELL_TRAP_ZONE)) continue
                    // 見えないカードの自前の効果は、問い合わせを始めたときに働いていたものだけ（【条件】は読み直さない：
                    // [blindClausesInForce]）。与えられた効果は、まだ動いていない手札のカードのものだけ（与える効果は見えている）。
                    if (isBlind(inst)) {
                        if (own) {
                            blindClausesInForce(inst, zone).forEach { result += Triple(inst, player, it) }
                            continue
                        }
                        if (zone != ZoneType.HAND || knowledge?.blind?.get(inst) != inst.timesMoved) continue
                    }
                    val effect = effectFor(inst) ?: continue
                    effect.clauses.forEachIndexed { index, clause ->
                        if (!effect.isContinuous(index)) return@forEachIndexed
                        if (!zoneIsIn(zone, effectiveLocations(effect, index))) return@forEachIndexed
                        // 【条件】は常に見張る。イベント条件は永続では成立しない。効果を操る人の知っているカードだけで読む（決定 D2）。
                        if (!inForce(player.index) { conditionsMet(effect.conditionsFor(index), player, inst) }) return@forEachIndexed
                        result += Triple(inst, player, clause)
                    }
                }
            }
            scan(player.monsterZones, ZoneType.MONSTER_ZONE)
            scan(player.spellTrapZones, ZoneType.SPELL_TRAP_ZONE)
            scan(player.graveyard, ZoneType.GRAVEYARD)
            scan(player.hand, ZoneType.HAND)
            // 【場所】に除外ゾーンを書いた永続効果は、除外されている間だけ働く。
            scan(player.banished, ZoneType.BANISHED)
        }
        return result
    }

    /** [sources] の永続効果によって [target] に与えられている効果。 */
    private fun grantsFor(
        sources: List<Triple<CardInstance, PlayerState, EffectClause>>,
        target: CardInstance
    ): EffectText? {
        val clauses = grantsWithKeys(sources, target).map { it.second }
        return if (clauses.isEmpty()) null else EffectText(clauses = clauses)
    }

    /**
     * [sources] の永続効果によって [target] に与えられている効果と、それぞれの出どころの印（与えるカードの uid・その効果の
     * 番号・付与の番号：[clauseKeyOf]）。並びは [effectOfNow] が自前の効果の後ろに足す順。
     */
    private fun grantsWithKeys(
        sources: List<Triple<CardInstance, PlayerState, EffectClause>>,
        target: CardInstance
    ): List<Pair<String, EffectClause>> = sources.flatMap { (source, owner, clause) ->
        val clauseIndex = source.card.effect?.clauses?.indexOfFirst { it === clause } ?: -1
        clause.actions.mapIndexedNotNull { actionIndex, action ->
            if (action !is GrantEffectAction || !affects(action.scope, source, owner, target)) return@mapIndexedNotNull null
            val given = action.granted
            // 与えられた効果がさらに効果を与えることはできない。
            if (!given.hasWork || given.actions.any { it is GrantEffectAction }) return@mapIndexedNotNull null
            "g:${source.uid}:$clauseIndex:$actionIndex" to given
        }
    }

    /**
     * [target] が今持っている効果。自前の効果に、与えられた効果を足したもの。
     *
     * 与えられた効果は自前の効果の後ろに並ぶので、自前の効果の番号はずれない。
     * 「効果を与える効果」を与えることはできない（無限に増えるのを避けるため）。
     */
    fun effectOf(target: CardInstance): EffectText? = query { effectOfNow(target) }

    private fun effectOfNow(target: CardInstance): EffectText? {
        val own = target.card.effect
        val granted = grantedClauses(target)
        if (granted.isEmpty()) return own
        val base = own ?: EffectText()
        return base.copy(clauses = base.clauses + granted)
    }

    /** [target] が今与えられている効果。 */
    private fun grantedClauses(target: CardInstance): List<EffectClause> = grantedWithKeys(target).map { it.second }

    /** [target] が今与えられている効果と、その出どころの印（[grantsWithKeys]）。 */
    private fun grantedWithKeys(target: CardInstance): List<Pair<String, EffectClause>> =
        withoutRecursion(emptyList()) { grantsWithKeys(ownContinuous(), target) }

    /**
     * [inst] のいまの効果（[effectOf]）の [index] 番目を、与える効果が増えても消えても変わらない印で表したもの。自前の効果は
     * その番号、与えられた効果は出どころ（与えるカード・その効果・付与の番号）。与えられた効果は自前の効果の後ろに並ぶので、
     * 番号は与えるカードが場に出たり離れたりするとずれる。回数の【制限】・「発動しない」と答えた記録・フェイズの【強制】の
     * 記録・誘発の順番は、番号ではなくこの印で覚える。番号で覚えていたので、先の与える効果が消えると、1ターンに1度の
     * 与えられた効果がもう一度使え、与えられた誘発が、先の誘発が与えるカードを消したところで消えていた（レビュー b5 の F5-7）。
     */
    private fun clauseKeyOf(inst: CardInstance, index: Int): String {
        val own = inst.card.effect?.clauses?.size ?: 0
        if (index < own) return index.toString()
        return grantedWithKeys(inst).getOrNull(index - own)?.first ?: index.toString()
    }

    /**
     * [inst] の効果 [listed]（並べた時のもの）を順に見ていく間の、効果の番号の引き直し。並べた時の [slot] 番目の効果が、いまの
     * 効果の何番目か（与える効果が消えていれば null）。自前の効果はそのまま、与えられた効果は印（[clauseKeyOf]）で引く。
     * 印は、発動で盤面が変わったとき（[boardChanged]）だけ求め直す（1枚動くたびの出来事で、毎回求めると重い）。
     */
    private inner class ClauseSlots(private val inst: CardInstance, private val listed: EffectText) {
        private var changed = false
        private val own = inst.card.effect?.clauses?.size ?: 0
        // 与えられた効果が1つまでなら、番号はずれない（消えれば、その番号に効果が無くなるだけ）。印は2つ以上のときだけ求める。
        private val keys: List<String>? =
            if (listed.clauses.size - own < 2) null else query { listed.clauses.indices.map { clauseKeyOf(inst, it) } }
        private var current: List<String>? = keys

        fun indexNow(slot: Int): Int? {
            val listedKeys = keys ?: return slot
            if (slot < own) return slot
            val now = current ?: query {
                effectOf(inst)?.clauses?.indices?.map { clauseKeyOf(inst, it) }.orEmpty()
            }.also { current = it }
            return now.indexOf(listedKeys[slot]).takeIf { it >= 0 }
        }

        fun boardChanged() {
            current = null
            changed = true
        }

        /** いまの効果。並べてから何も発動していなければ、並べた時のもの（求め直さない：与えられた効果を求めるのは重い）。 */
        fun effectNow(): EffectText? = if (changed) effectOf(inst) else listed
    }



    /** 永続の効果の [scope] に [target] が入っているか。 */
    private fun affects(
        scope: CardScope,
        source: CardInstance,
        owner: PlayerState,
        target: CardInstance
    ): Boolean {
        if (scope.selfOnly) return target === source
        // 見えないカードには、中身を読む範囲の永続効果は届かない（制限・耐性・差し替え・増減：[BlindRead.ABSENT]）。
        // 効果を操る人が知らないカードにも届かない（決定 D2：[inForce]）。
        return inForce(owner.index) {
            readingBlind(BlindRead.ABSENT) { candidates(scope, owner, source, respectProtection = false).any { it === target } }
        }
    }

    private fun <T> withoutRecursion(fallback: T, block: () -> T): T {
        if (resolvingContinuous) return fallback
        resolvingContinuous = true
        return try {
            block()
        } finally {
            resolvingContinuous = false
        }
    }

    /** 永続の効果による攻撃力・守備力の増減。 */
    private fun statBonus(target: CardInstance, stat: StatKind): Int =
        // 永続の効果がとても多くても桁あふれしないよう、大きな数で足して収める。
        continuousStatParts(target, stat).sumOf { it.second.toLong() }
            .coerceIn(-4L * MAX_VALUE, 4L * MAX_VALUE).toInt()

    /**
     * 永続の効果による攻撃力・守備力の増減を、出どころのカードごとに（効いている順に）。
     * [statBonus] はこの合計なので、内訳（[statBreakdown]）と盤面の値が食い違うことは無い。
     */
    private fun continuousStatParts(target: CardInstance, stat: StatKind): List<Pair<CardInstance, Int>> =
        withoutRecursion(emptyList()) {
            activeContinuous().flatMap { (source, owner, clause) ->
                clause.actions
                    .filterIsInstance<ModifyStatAction>()
                    .filter { it.stat == stat && affects(it.scope, source, owner, target) }
                    .map { source to inForce(owner.index) { resolveValue(it.amountSpec, owner, source) } }
            }
        }

    /** 永続の効果込みの攻撃力。表示や戦闘の計算はこちらを使う。 */
    fun atkOf(inst: CardInstance): Int = query {
        (inst.atkValue.toLong() + statBonus(inst, StatKind.ATK)).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /** 永続の効果込みの守備力。 */
    fun defOf(inst: CardInstance): Int = query {
        (inst.defValue.toLong() + statBonus(inst, StatKind.DEF)).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /** [target] が [kind] の耐性を持っているか。そのターンだけの耐性も含む。 */
    /**
     * [target] が [kind] の耐性を持っているか。
     *
     * [against] を渡すと「その相手の効果に対して」の耐性だけを見る。
     * null なら誰の効果でも構わない。
     */
    fun hasProtection(
        target: CardInstance,
        kind: ProtectionKind,
        against: PlayerState? = null
    ): Boolean = query { hasProtectionNow(target, kind, against) }

    private fun hasProtectionNow(target: CardInstance, kind: ProtectionKind, against: PlayerState?): Boolean {
        if (kind in target.turnProtections) return true
        val owner = locate(target)?.player
        return withoutRecursion(false) {
            activeContinuous().any { (source, ownerOfSource, clause) ->
                clause.actions
                    .filterIsInstance<GrantProtectionAction>()
                    .any { protection ->
                        protection.kind == kind &&
                            affects(protection.scope, source, ownerOfSource, target) &&
                            sideMatches(protection, owner, against)
                    }
            }
        }
    }

    /** 「自分の／相手の／お互いの効果を受けない」の判定。 */
    private fun sideMatches(
        protection: GrantProtectionAction,
        owner: PlayerState?,
        against: PlayerState?
    ): Boolean {
        if (!protection.kind.usesSide) return true
        if (against == null || owner == null) return true
        return when (protection.from) {
            PlayerRef.BOTH -> true
            PlayerRef.SELF -> against === owner
            PlayerRef.OPPONENT -> against !== owner
        }
    }

    /** 攻撃を封じられているか。 */
    fun isAttackLocked(target: CardInstance): Boolean = query { isAttackLockedNow(target) }

    private fun isAttackLockedNow(target: CardInstance): Boolean {
        if (target.attackLockedThisTurn) return true
        return withoutRecursion(false) {
            activeContinuous().any { (source, owner, clause) ->
                clause.actions
                    .filterIsInstance<PreventAttackAction>()
                    .any { affects(it.scope, source, owner, target) }
            }
        }
    }

    /** 「相手の効果を受けない」カードは、相手の効果の対象に選べない。 */
    private fun isUntouchableBy(target: CardInstance, actingPlayer: PlayerState): Boolean =
        hasProtection(target, ProtectionKind.OPPONENT_EFFECTS, against = actingPlayer)

    // =======================================================================
    // 対象の絞り込み
    // =======================================================================

    private fun playersFor(ref: PlayerRef, controller: PlayerState): List<PlayerState> =
        when (ref) {
            PlayerRef.SELF -> listOf(controller)
            PlayerRef.OPPONENT -> listOf(state.opponentOf(controller))
            PlayerRef.BOTH -> state.players
        }

    private fun primaryPlayer(ref: PlayerRef, controller: PlayerState): PlayerState =
        playersFor(ref, controller).first()

    /**
     * カードの中身を見ないと判定できないフィルタが含まれているか。
     * 「効果モンスター」かどうかや、前の処理で扱ったカードと同じ名前かどうかも、中身を見る判定。
     *
     * [kindHidden] が true なら、カードの種類（[KindFilter]：モンスター・魔法・罠）も中身として扱う。
     * 魔法・罠ゾーンの裏側のカードが魔法か罠かは、持ち主にしか分からない。モンスターゾーンのカードは
     * どれもモンスターなので、種類を見ても何も分からない（false のまま）。
     */
    private fun needsCardInfo(filters: List<CardFilter>, kindHidden: Boolean = false): Boolean = filters.any {
        it is AttributeFilter || it is RaceFilter || it is CategoryFilter ||
            it is LevelFilter || it is AtkFilter || it is DefFilter || it is NameFilter ||
            it is HasEffectFilter || it is AffectedNameFilter ||
            (kindHidden && it is KindFilter) ||
            (it is AnyFilter && needsCardInfo(it.filters, kindHidden)) ||
            (it is NotFilter && needsCardInfo(listOf(it.filter), kindHidden))
    }

    /**
     * [filters] で [inst] を判定すると、伏せてあるカードの中身が分かってしまうか（決定14）。
     * そうなら、そのカードはどのフィルタにも当てはまらないものとして扱う（選べない・数えない・誘発しない）。
     * 誰が判定するかは問わない。選んだ・誘発したことは両方に見えるので、持ち主の効果でも同じ。
     *
     * 伏せてあるのは、場の裏側のカードと、[cardHidden]（見えないまま動いた出来事のカード）で今も
     * 公開されていないもの。種類は、モンスターゾーン以外にあるときだけ中身になる（[needsCardInfo]）。
     */
    private fun filtersWouldReveal(inst: CardInstance, filters: List<CardFilter>, cardHidden: Boolean = false): Boolean {
        if (!inst.faceDown && !(cardHidden && isHidden(inst))) return false
        return needsCardInfo(filters, kindHidden = locate(inst)?.zone != ZoneType.MONSTER_ZONE)
    }

    fun matches(inst: CardInstance, filter: CardFilter): Boolean = when (filter) {
        // 中身の分からないカードの種類は、見えている場所から分かる分だけ（[seenKind]）。ここへ来るのは種類が分かるときだけ。
        is KindFilter -> (seenKind(inst) ?: inst.card.kind) == filter.kind
        is AttributeFilter -> inst.card.attributeId == filter.attributeId
        is RaceFilter -> inst.card.raceId == filter.raceId
        is CategoryFilter -> filter.categoryId in inst.card.categoryIds
        is LevelFilter ->
            inst.card.kind == CardKind.MONSTER && filter.cmp.test(inst.card.level, filter.value)

        is AtkFilter ->
            inst.card.kind == CardKind.MONSTER && filter.cmp.test(atkOf(inst), filter.value)

        is DefFilter ->
            inst.card.kind == CardKind.MONSTER && filter.cmp.test(defOf(inst), filter.value)

        is PositionFilter -> inst.displayPosition == filter.position
        is NameFilter -> inst.card.name.contains(filter.text, ignoreCase = true)
        // 「このカードの効果によって特殊召喚された」は、誰の効果かが要るので
        // matchesAll でしか判定できない。単独では常に満たすものとして扱う。
        is SummonedByThisFilter -> true
        is HasEffectFilter -> inst.card.hasEffect == filter.hasEffect
        is AnyFilter ->
            filter.filters.isEmpty() || filter.filters.any { matches(inst, it) }

        is NotFilter -> !matchesNegated(inst, filter.filter, negated = true)

        is AffectedNameFilter -> sameNameAsHandled(inst, filter, negated = false)
    }

    /** [matches] を「ではない」の中で読む（[negated]：[sameNameAsHandled] の答えの向き）。 */
    private fun matchesNegated(inst: CardInstance, filter: CardFilter, negated: Boolean): Boolean = when (filter) {
        is AnyFilter -> filter.filters.isEmpty() || filter.filters.any { matchesNegated(inst, it, negated) }
        is NotFilter -> !matchesNegated(inst, filter.filter, !negated)
        is AffectedNameFilter -> sameNameAsHandled(inst, filter, negated)
        else -> matches(inst, filter)
    }

    /**
     * 「直前に扱ったカードと同じ名前」。直前に扱ったカードに中身の分からないもの（見えないカード・身代わり）があれば、
     * その名前は読まず、見えないカードの決まり（[unknownAnswer]）で答える：対象として見るなら同じ名前でありうる
     * （「ではない」も当てはまりうる）、【条件】・コストとして見るなら当てはまるとは言えない。読んでいたので、相手の
     * 手札から除外したカードと同じ名前の自分の墓地のカードを数える効果の光り方で、相手の手札が分かった（F8-1 c）。
     *
     * 決まりの答えは、フィルタ全体への答え。「ではない」（[NotFilter]）の中で読むなら（[negated]）、逆向きに答えて、
     * 外の「ではない」が決まりの向きに戻す。そうしていなかったので、コストの候補（当てはまるとは言えない）で
     * 「直前に扱ったカードと同名」が「同名ではない」とされ、「ではない」がそれを裏返して「どのカードも同名ではない」に
     * なり、払うときに本物の名前で断られた（レビュー b7 第10回の R10-4）。
     */
    private fun sameNameAsHandled(inst: CardInstance, filter: AffectedNameFilter, negated: Boolean): Boolean {
        val unknownRefs = lastAffected.mapNotNull { refAnswer(it)?.let { answer -> answer != negated } }
        if (readingAmount && unknownRefs.isNotEmpty()) amountDependsOnUnknown()
        val names = lastAffected.filter { refAnswer(it) == null }.map { it.card.name }.toSet()
        val same = inst.card.name in names
        return if (filter.exclude) !same && unknownRefs.all { it } else same || unknownRefs.any { it }
    }

    /**
     * [inst] が [filters] に全て当てはまるか。中身の分からないカード（見えないカード・身代わり：[unknownAnswer]）は、
     * 中身を読むフィルタに、決まりの表（[BlindRead]）のとおりに答える。中身を読まないフィルタ（表示形式など）は、
     * そのまま見る。
     */
    fun matchesAll(
        inst: CardInstance,
        filters: List<CardFilter>,
        source: CardInstance? = null
    ): Boolean = matchesAllIn(inst, filters, source, negated = false)

    /** [matchesAll]。[negated] なら「ではない」（[NotFilter]）の中で読んでいる（奇数回）：[sameNameAsHandled]。 */
    private fun matchesAllIn(
        inst: CardInstance,
        filters: List<CardFilter>,
        source: CardInstance?,
        negated: Boolean
    ): Boolean {
        val unknown = unknownAnswer(inst) ?: return matchesKnown(inst, filters, source, negated)
        // 種類は、モンスターゾーンにあればモンスターと分かる（[seenKind]）。身代わりは種類も分からない。
        val kindHidden = seenKind(inst) == null
        if (readingAmount && needsCardInfo(filters, kindHidden)) amountDependsOnUnknown()
        if (!unknown) return !needsCardInfo(filters, kindHidden) && matchesKnown(inst, filters, source, negated)
        // どんなカードでもありうる：中身を読むフィルタ（「ではない」も）には当てはまる。
        return filters.all { needsCardInfo(listOf(it), kindHidden) || matchesKnown(inst, listOf(it), source, negated) }
    }

    private fun matchesKnown(
        inst: CardInstance,
        filters: List<CardFilter>,
        source: CardInstance?,
        negated: Boolean
    ): Boolean = filters.all { filter ->
        when (filter) {
            is SummonedByThisFilter -> {
                // 「このカードの効果によって特殊召喚された」かどうか。
                val matched = source != null && inst.summonedByUid == source.uid
                if (filter.enabled) matched else !matched
            }

            // 「または」は、どれか1つに当てはまればよい。
            is AnyFilter -> filter.filters.isEmpty() ||
                filter.filters.any { matchesAllIn(inst, listOf(it), source, negated) }

            // 中の「直前に扱ったカードと同名」は、決まりの答えを逆向きに読む（[sameNameAsHandled]）。
            is NotFilter -> !matchesAllIn(inst, listOf(filter.filter), source, !negated)

            is AffectedNameFilter -> sameNameAsHandled(inst, filter, negated)

            else -> matches(inst, filter)
        }
    }

    /**
     * [controller] が選ぶ手順 [scope] で、中身を知らない領域（相手の手札・デッキ）から、中身を読まずに出すカード（決定 D1）。
     * 中身を読むフィルタと、処理できるかの見極め（種類などを読む）を外した候補のうち、[controller] が何のカードか知らない
     * 手札・デッキのカード。フィルタで出し分けると、選ぶ一覧の枚数で相手の手札の中身が分かった（レビュー b6 第9回の F9-3 a）。
     * どれを選んでも、処理するときに本物を見る（[resolveTargets]）。裏側の場のカードは、これまでどおり中身を読むフィルタに
     * 当てはまらない（決定14：[filtersWouldReveal]）。
     *
     * 出すかどうかは [unseenUsable] で決める。
     */
    private fun unseenChoices(scope: CardScope, controller: PlayerState, source: CardInstance?): List<CardInstance> {
        if (scope.triggerCard != null || scope.zoneList.none { it == ZoneType.HAND || it == ZoneType.DECK }) return emptyList()
        return openCandidates(scope, controller, source).filter { c ->
            val zone = locate(c)?.zone
            (zone == ZoneType.HAND || zone == ZoneType.DECK) && !state.mayKnow(c, controller.index)
        }
    }

    /**
     * [unseen]（[unseenChoices]）のうち、処理できるかの見極め [usable] を、[controller] が知ってよいことだけで通るもの
     * （[knownTo]：中身を読むところは「ありうる」[BlindRead.TARGET]）。見えている理由で決して処理できないカード（「カードを
     * 発動する」の相手のカード、攻撃力を変える手札のカード、どのモンスターにも掛かる特殊召喚の制限）は出さない。本物で
     * 見極めた候補（[resolveTargets] の pool）は、見えないカードについては使わない：使うと、出す一覧で本物が分かる。
     * 見極めを全部外していたので、「自分か相手の手札のカード1枚を発動する」が、発動できない相手の手札を全部並べ、
     * 選ぶと何もしなかった（レビュー b7 第10回の R10-5）。
     */
    private fun unseenUsable(
        unseen: List<CardInstance>,
        controller: PlayerState,
        usable: (CardInstance) -> Boolean
    ): List<CardInstance> =
        if (unseen.isEmpty()) unseen
        else query { knownTo(controller) { readingBlind(BlindRead.TARGET) { unseen.filter(usable) } } }

    /** [scope] から中身を読むフィルタを外した候補（[unseenChoices]）。 */
    private fun openCandidates(scope: CardScope, controller: PlayerState, source: CardInstance?): List<CardInstance> =
        candidates(scope.copy(filters = scope.filters.filter { !needsCardInfo(listOf(it), kindHidden = true) }), controller, source)

    /** [scope] が指す候補カードを列挙する。裏側のカードは中身を見るフィルタでは選べない。 */
    fun candidates(
        scope: CardScope,
        controller: PlayerState,
        source: CardInstance? = null,
        respectProtection: Boolean = true
    ): List<CardInstance> = query { candidatesNow(scope, controller, source, respectProtection) }

    private fun candidatesNow(scope: CardScope, controller: PlayerState, source: CardInstance?, respectProtection: Boolean): List<CardInstance> {
        // 「このカード自身」を指しているときは、他の指定を見ない。
        if (scope.selfOnly) return listOfNotNull(source)

        // 誘発のきっかけになったカードを指しているとき。
        scope.triggerCard?.let { ref ->
            val picked = when (ref) {
                TriggerCardRef.EVENT_CARD -> listOfNotNull(currentTrigger?.card)
                TriggerCardRef.SOURCE_CARD -> listOfNotNull(currentTrigger?.sourceCard)
                // どこかに残っているカードだけを指す。
                TriggerCardRef.LAST_HANDLED -> lastHandled.filter { locate(it) != null }
            }
            return picked.filter {
                !filtersWouldReveal(it, scope.filters) && !(ref == TriggerCardRef.LAST_HANDLED && hiddenRefContent(it, scope.filters)) &&
                    matchesAll(it, scope.filters, source)
            }
        }

        // どれか分からないカードが抜けた自分のデッキ（[ownDeckRemoval]）の中身を読んだ。
        if (uncertainDecks.isNotEmpty() && ZoneType.DECK in scope.zoneList &&
            playersFor(scope.who, controller).any { it in uncertainDecks }
        ) uncertainDeckReads++
        return playersFor(scope.who, controller)
            .flatMap { player -> scope.zoneList.flatMap { zoneCards(player, it) } }
            // 「フィールド」と「モンスターゾーン」を両方書いた指定では、同じカードが2度並ぶ。1枚は1度だけ数える
            // （2度強化する・2枚と数える・同じカードを2度選ばせる、を起こさない）。CardInstance の等しさは同一性。
            .distinct()
            .filter { !filtersWouldReveal(it, scope.filters) }
            // 「このカードを除く」。
            .filter { !(scope.excludeSelf && it === source) }
            .filter { !(respectProtection && isUntouchableBy(it, controller)) }
            // 「選んで」対象を取る指定では、対象にならない耐性を持つカードを外す。
            .filter {
                !(respectProtection && scope.selection == SelectionMode.CHOOSE &&
                    hasProtection(it, ProtectionKind.NOT_TARGETED, against = controller))
            }
            .filter { matchesAll(it, scope.filters, source) }
    }

    /**
     * 効果が選んだカード（[cards]）と、選んだ時にそれぞれがあった場所（プレイヤーと領域）。
     *
     * 選んでから処理するまでの間に、カードが動くことがある：「対象になった場合、このカードを手札に戻す」の誘発や、
     * 先に処理したカードの誘発が、後のカードを動かす。動いたカードを、動いた先で処理してはいけない
     * （手札に逃げたカードを手札から「破壊」して墓地へ送る、など）。戦闘の破壊（[declareAttackInner]）と同じく、
     * 選んだ時の場所にまだあるカードだけを処理する（[forEachLive]）。
     */
    private inner class Targets(val cards: List<CardInstance>) {
        private val chosen = cards.map { Chosen(it) }

        /** [index] 番目のカードが、選んだ時の場所に、動かずにまだあるか（[Chosen.stillSame]）。 */
        fun stillThere(index: Int): Boolean = chosen[index].stillSame()

        /** まだ選んだ時の場所にあるカード。 */
        fun live(): List<CardInstance> = cards.filterIndexed { i, _ -> stillThere(i) }

        /**
         * まだ選んだ時の場所にあるカードだけを、1枚ずつ [block] で処理する。動いたカードは飛ばし、最後に1行だけ
         * ログに残す（どのカードかは書かない。手札やデッキへ動いたカードの名前を出さないため）。決着がついたら止める。
         */
        suspend fun forEachLive(controller: PlayerState, block: suspend (CardInstance) -> Unit) {
            var moved = false
            for (i in cards.indices) {
                if (state.finished) return
                if (!stillThere(i)) {
                    moved = true
                    continue
                }
                block(cards[i])
            }
            if (moved && !state.finished) log("対象のカードが移動したため、処理できなかった。", LogKind.NOTE, controller)
        }
    }

    /**
     * 選んだカード（対象・攻撃するモンスター・攻撃対象・特殊召喚するために選んだモンスター）と、選んだ時の
     * [CardInstance.timesMoved]。選んでから処理するまでの間に、誘発や応答でカードが動くことがある。動いたカードは、もう
     * 選んだカードではない：場を離れて戻ってきたカード（除外されて特殊召喚し直されたモンスター）も、場では新しいカード。
     * 「同じプレイヤーの同じ領域にあるか」で見ていたので、対象に取られて除外され、特殊召喚し直されたモンスターが、
     * 前の効果に破壊され、攻撃され続けていた（レビュー b5 の F5-6）。効果の片付け（[disposeAfterActivation]）と同じ決まり。
     */
    private inner class Chosen(val card: CardInstance) {
        private val moves = card.timesMoved
        private val located = locate(card) != null

        /** 選んだ時の場所に、動かずにまだあるか。 */
        fun stillSame(): Boolean = located && card.timesMoved == moves && locate(card) != null
    }

    private suspend fun resolveTargets(
        scope: CardScope,
        controller: PlayerState,
        prompt: String,
        source: CardInstance? = null,
        /** 処理している手順（問い合わせの説明 [PromptInfo.action] に入れる）。 */
        action: Action? = null,
        /** 候補をさらに絞る条件。処理できない相手を選ばせないために使う。 */
        usable: (CardInstance) -> Boolean = { true }
    ): Targets {
        val pool = candidates(scope, controller, source).filter(usable)
        if (scope.selfOnly) return Targets(pool)
        // 選ぶ人が中身を知らない領域（相手の手札・デッキ）から選ぶなら、そこのカードは中身を読まずに出す（決定 D1）。
        // 出すかどうかは、選ぶ人が知ってよいことだけで決める（[unseenUsable]）。ほかのカードは本物で見極めたもの。
        val unseen = if (scope.selection == SelectionMode.CHOOSE) unseenChoices(scope, controller, source) else emptyList()
        val offered = if (unseen.isEmpty()) pool else {
            val usableUnseen = unseenUsable(unseen, controller, usable)
            openCandidates(scope, controller, source).filter { c ->
                if (unseen.any { it === c }) usableUnseen.any { it === c } else pool.any { it === c }
            }
        }
        if (offered.isEmpty()) return Targets(emptyList())
        val want = effectiveCount(scope, controller, source)
        var chosen = when (scope.selection) {
            SelectionMode.ALL -> pool
            SelectionMode.RANDOM -> pool.shuffled(random).take(want)
            SelectionMode.CHOOSE -> {
                val n = min(want, offered.size)
                if (n <= 0) return Targets(emptyList())
                // 「〜まで」なら選ばない選択も許す。
                val least = if (scope.upTo) 0 else n
                // 候補に無いカードや、同じカードを2度返されても、候補の中の別々のカードだけを使う。
                askCards(controller.index, prompt, offered, least, n, PromptInfo(source = source, action = action))
                    .filter { picked -> offered.any { it === picked } }
                    .distinct()
                    .take(n)
            }
        }
        // 中身を読まずに出したカードは、選んだあとで本物を見る。当てはまらなければ、そのカードには何もしない（そこに残る）。
        // どのカードかは書かない（決定 D1）。
        val misfit = chosen.filter { c -> pool.none { it === c } }
        if (misfit.isNotEmpty()) {
            chosen = chosen.filter { c -> pool.any { it === c } }
            log(
                if (misfit.size == 1) "選んだカードは条件に合わなかったため、そのカードには何もしなかった。"
                else "選んだカードのうち${misfit.size}枚は条件に合わなかったため、それらには何もしなかった。",
                LogKind.NOTE, controller
            )
        }
        // 場所は、対象に取ったことを知らせる（誘発が動かすかもしれない）前に覚える。
        val targets = Targets(chosen)

        // 「選んで」＝対象を取る。選ばれたカードに知らせる。
        if (scope.selection == SelectionMode.CHOOSE && chosen.isNotEmpty()) {
            emit(
                *chosen.map { target ->
                    val owner = state.players.firstOrNull { locate(target)?.player === it }
                    GameEvent(GameEventType.TARGETED, owner?.index ?: controller.index, target)
                }.toTypedArray()
            )
        }
        return targets
    }

    /** デッキから選んだ後はデッキをシャッフルする。 */
    private fun shuffleIfDeck(scope: CardScope, controller: PlayerState) {
        if (ZoneType.DECK !in scope.zoneList) return
        playersFor(scope.who, controller).forEach { player ->
            val shuffled = player.deck.toList().shuffled(random)
            // シャッフルすると、見せていたカードがどこにあるかは分からなくなる。見せたのはその並びの間だけ。
            shuffled.forEach { it.revealedUntilTurn = -1 }
            player.deck.clear()
            player.deck.addAll(shuffled)
        }
    }

    /**
     * 数値の指定を実際の値にする。
     * 「条件を満たすカードの枚数×100」のような書き方に対応する。
     */
    fun resolveValue(
        spec: ValueSpec,
        controller: PlayerState,
        source: CardInstance? = null
    ): Int {
        // 編集画面の数の欄には上限が無い。10億のトークンやドロー、桁あふれした回復で止まったり壊れたりしないよう、
        // 計算は桁の大きい数で行い、ありえる範囲（±[MAX_VALUE]）に収める。
        val raw: Long = when (spec) {
            is FixedValue -> spec.value.toLong()
            // 中身の分からないカードは、数を読む側（[AmountWorld]）のとおりに数える（[amountRead]）。
            is CountValue ->
                spec.base + amountRead { withoutMaybeMoved(candidates(spec.scope, controller, source, respectProtection = false)) }.size.toLong() *
                    spec.multiplier

            is AffectedCountValue -> spec.base + affectedCount().toLong() * spec.multiplier

            is CounterValue ->
                spec.base + amountRead { withoutMaybeMoved(candidates(spec.scope, controller, source, respectProtection = false)) }
                    .sumOf { it.counterCount(spec.counterId).toLong() } * spec.multiplier

            is LevelValue ->
                spec.base + levelCards(spec.source, source).sumOf { levelRead(it, spec.source).toLong() } * spec.multiplier
        }
        return raw.coerceIn(-MAX_VALUE.toLong(), MAX_VALUE.toLong()).toInt()
    }

    /** レベルを数えるモンスター。 */
    private fun levelCards(from: LevelSource, source: CardInstance?): List<CardInstance> = when (from) {
        LevelSource.EVENT_CARD -> listOfNotNull(currentTrigger?.card)
        LevelSource.EVENT_SOURCE -> listOfNotNull(currentTrigger?.sourceCard)
        LevelSource.LAST_HANDLED -> lastHandled
        LevelSource.SELF -> listOfNotNull(source)
        LevelSource.SUMMON_TARGET -> listOfNotNull(levelContext ?: summonReserve)
    }

    // -----------------------------------------------------------------------
    // 「この効果で特殊召喚するモンスター」を先に選ぶコスト
    // -----------------------------------------------------------------------

    /** コストを見積もっているあいだ、仮に「特殊召喚するモンスター」とするカード。 */
    private var levelContext: CardInstance? = null

    /** コストを払うときに選んだ、この効果で特殊召喚するモンスター。 */
    private var summonReserve: CardInstance? = null

    /** 特殊召喚するために選んだモンスターの、選んだ時の [CardInstance.timesMoved]（[Chosen] と同じ決まり）。操作ごとに忘れる。 */
    private val reservedMoves = java.util.IdentityHashMap<CardInstance, Int>()

    /** 効果番号 [index] の最初の特殊召喚の対象指定。 */
    private fun summonScopeOf(effect: EffectText, index: Int): CardScope? =
        effect.clauses.getOrNull(index)?.actions
            ?.firstNotNullOfOrNull { (it as? SpecialSummonAction)?.scope }

    /** カードの発動（発動時の効果）で特殊召喚する対象指定。 */
    private fun cardSummonScopeOf(effect: EffectText): CardScope? =
        effect.onActivationClauses().firstNotNullOfOrNull { summonScopeOf(effect, it) }

    private fun usesSummonTarget(spec: ValueSpec?): Boolean =
        spec is LevelValue && spec.source == LevelSource.SUMMON_TARGET

    private fun needsSummonTarget(costs: List<Cost>): Boolean = costs.any { cost ->
        when (cost) {
            is PayLifeCost -> usesSummonTarget(cost.amountValue)
            is TributeCost -> usesSummonTarget(cost.countValue)
            is CounterCost -> usesSummonTarget(cost.amountValue)
            is MoveCost -> usesSummonTarget(cost.scope.countSpec)
            else -> false
        }
    }

    /**
     * コストのどこが足りないかの説明。「【コスト】を支払えない」の後ろに付ける。
     * カウンターの種類違いのように、盤面を見ても分かりにくい原因を示す。
     */
    private fun costShortfall(
        costs: List<Cost>,
        controller: PlayerState,
        inst: CardInstance,
        summonScope: CardScope?
    ): String {
        val lines = mutableListOf<String>()
        // 出すモンスターのレベルで払う量が決まる場合は、いちばん安い候補で見る。
        var target: CardInstance? = null
        if (summonScope != null && needsSummonTarget(costs)) {
            val all = candidates(summonScope, controller, inst)
            val summonable = costPool { all.filter { canBeSpecialSummoned(it, controller, inst) } }
            // 理由は発動しようとした人 [controller] が読む。その人が知ってよいカードだけ名前を書き、
            // 見えないカード（相手の手札・デッキ・裏側）は名前もレベルも書かない（決定14）。
            when {
                all.isEmpty() -> return "（特殊召喚できる候補のモンスターがいない）"
                summonable.isEmpty() ->
                    return "（候補の" + all.joinToString("、") { state.nameFor(it, controller.index) } +
                        "は今は特殊召喚できない）"
            }
            target = summonable.minByOrNull { levelOf(it) }
            if (state.mayKnow(target!!, controller.index)) {
                lines += "候補でいちばん低いのは「${target.card.name}」（レベル${levelOf(target)}）"
            }
        }
        val previousContext = levelContext
        levelContext = target
        try {
            for (cost in costs) {
                if (canPayCostsPlain(listOf(cost), controller, inst)) continue
                when (cost) {
                    is CounterCost -> {
                        val key = cost.counterId ?: DEFAULT_COUNTER
                        val cards = costPool { candidates(cost.scope, controller, inst, respectProtection = false) }
                        val have = cards.sumOf { it.counterCount(key) }
                        val need = resolveValue(cost.amountSpec, controller, inst)
                        val name = state.master.counterName(cost.counterId)
                        var line = "${name}が${have}個しかない（${need}個必要）"
                        val others = cards.flatMap { card ->
                            card.counters.filter { it.key != key && it.value > 0 }.map { it.key to it.value }
                        }
                        if (others.isNotEmpty()) {
                            line += "。乗っているのは別の種類：" + others.joinToString("、") { (id, n) ->
                                "${state.master.counterName(id.takeIf { it != DEFAULT_COUNTER })}×$n"
                            }
                        }
                        lines += line
                    }

                    is PayLifeCost ->
                        lines += "ライフが足りない（${resolveValue(cost.amountSpec, controller, inst)}より多く必要）"

                    is TributeCost ->
                        lines += "リリースできるモンスターが足りない（" +
                            "${resolveValue(cost.countSpec, controller, inst)}体必要）"

                    else -> Unit
                }
            }
            // 1つずつなら払えるのに、同じ手札や墓地を取り合って、合わせると足りない場合。
            if (costs.all { canPayCostsPlain(listOf(it), controller, inst) } &&
                !canPayCostsPlain(costs, controller, inst)
            ) {
                val short = costs.indices.first { !canPayCostsPlain(costs.take(it + 1), controller, inst) }
                lines += "${costResourceName(costs[short])}が、ほかのコストと合わせると足りない"
            }
        } finally {
            levelContext = previousContext
        }
        return if (lines.isEmpty()) "" else "（" + lines.joinToString("。") + "）"
    }

    /** そのコストで使うものの呼び名。足りない理由の文に使う。 */
    private fun costResourceName(cost: Cost): String = when (cost) {
        is PayLifeCost -> "ライフ"
        is DiscardCost -> "捨てられる手札"
        is TributeCost -> "リリースできるモンスター"
        is BanishFromGraveCost -> "除外できる墓地のカード"
        is MillCost -> "デッキのカード"
        is DiscardSelfCost -> "このカード"
        is MoveCost -> "コストにできるカード"
        is RevealCost -> "見せるカード"
        is CounterCost -> state.master.counterName(cost.counterId)
    }

    /** コストの量が釣り合う、特殊召喚できるモンスターの候補。 */
    private fun affordableSummons(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        summonScope: CardScope
    ): List<CardInstance> =
        // 出すモンスターのレベルで量が決まるので、レベルの分からない見えないカードは候補にしない（[costPool]）。
        costPool { candidates(summonScope, controller, excluding).filter { canBeSpecialSummoned(it, controller, excluding) } }
            .filter { target ->
                // 出すモンスターそのものは、コストには使えないものとして見積もる。
                val previous = levelContext
                levelContext = target
                try {
                    canPayCostsPlain(costs, controller, excluding)
                } finally {
                    levelContext = previous
                }
            }

    /** レベルを持つのはモンスターだけ。魔法・罠は 0 として数える。 */
    private fun levelOf(inst: CardInstance): Int =
        if (inst.card.kind == CardKind.MONSTER) inst.card.level else 0

    /** 前の処理の結果を見る数値の指定か。 */
    private fun usesPreviousStep(spec: ValueSpec?): Boolean =
        spec is AffectedCountValue || (spec is LevelValue && spec.source == LevelSource.LAST_HANDLED)

    // =======================================================================
    // 条件とコスト
    // =======================================================================

    /**
     * 状態の条件を判定する。イベント条件は [event] が与えられ、かつ一致した
     * ときだけ満たされる。[event] が null なら誘発効果は発動できない
     * （＝手動では発動できない）。
     */
    fun conditionsMet(
        conditions: List<Condition>,
        controller: PlayerState,
        holder: CardInstance? = null,
        event: GameEvent? = null
    ): Boolean = query { conditionsMetNow(conditions, controller, holder, event) }

    private fun conditionsMetNow(
        conditions: List<Condition>,
        controller: PlayerState,
        holder: CardInstance?,
        event: GameEvent?
    ): Boolean =
        conditions.all { condition ->
            when (condition) {
                is AnyOfCondition -> condition.conditions.isEmpty() ||
                    condition.conditions.any {
                        conditionsMet(listOf(it), controller, holder, event)
                    }

                is EventCondition -> when {
                    holder == null -> false
                    // 「〜したターン」は、このターンに起きていれば満たす。
                    condition.window == EventWindow.THIS_TURN -> {
                        // 見積もりの盤面で起きた出来事（問い合わせを始めた後のもの）のカードは、見えないカードの決まりで読む
                        // （[eventReadings]）。
                        state.eventsThisTurn.withIndex().any { (i, it) ->
                            matchesEvent(condition, it, holder, controller, estimated = estimatedEvent(i))
                        }
                    }

                    else -> event != null && matchesEvent(condition, event, holder, controller)
                }

                // 見えないカードは、【条件】を満たすと言えるときだけ数える（[BlindRead.ABSENT]）：「ある」は見えないカードを
                // 数えずに、「無い」は数えて満たすときだけ。見えないカードが何であっても、満たすかどうかは変わらない。
                // 「満たすかもしれないか」（[conditionsPossibly]）は、その逆の数え方。
                is CardExistsCondition -> {
                    val count = readingBlind(if (condition.negate != conditionsPossibly) BlindRead.TARGET else BlindRead.ABSENT) {
                        conditionCards(candidates(condition.scope, controller, holder)).size
                    }
                    if (condition.negate) count == 0 else count >= condition.atLeast
                }

                is LifeCondition -> playersFor(condition.who, controller).all {
                    condition.cmp.test(it.life, condition.value)
                }

                // 「このカードがフィールドに存在する場合」：カードのある場所はモンスターゾーンか魔法・罠ゾーンで、フィールドとは
                // 書かれない（[locate]）。フィールドを、その2つのどちらかとして見る（b9 の依頼：決して満たされなかった）。
                is SelfZoneCondition -> {
                    val zone = holder?.let { locate(it)?.zone }
                    zone != null && (condition.zones.isEmpty() || condition.zones.any { zoneCovers(it, zone) })
                }

                is PhaseCondition -> {
                    val phaseOk = condition.phases.isEmpty() || state.phase in condition.phases
                    phaseOk && turnSideMatches(condition.who, controller)
                }

                // 見えないカードを数えても数えなくても満たすときだけ（多い・少ないのどちらを比べても同じ決まり）。
                is CounterCondition -> {
                    fun total() = conditionCards(candidates(condition.scope, controller, holder, false))
                        .sumOf { it.counterCount(condition.counterId ?: DEFAULT_COUNTER) }
                    if (knowledge == null) condition.cmp.test(total(), condition.value)
                    else {
                        val fewest = condition.cmp.test(readingBlind(BlindRead.ABSENT) { total() }, condition.value)
                        val most = condition.cmp.test(readingBlind(BlindRead.TARGET) { total() }, condition.value)
                        if (conditionsPossibly) fewest || most else fewest && most
                    }
                }

                // 見積もりが動かしたかもしれないだけのカード（[maybeMoved]）は、いてもいなくても：満たすと言えるのは
                // どちらでも満たすとき、満たすかもしれないのはどちらかで満たすとき。
                is ZoneCountCondition -> playersFor(condition.who, controller).all {
                    val cards = zoneCards(it, condition.zone)
                    val maybe = if (maybeMoved.isEmpty()) 0 else cards.count { c -> c in maybeMoved }
                    val counts = (cards.size - maybe)..cards.size
                    if (conditionsPossibly) counts.any { n -> condition.cmp.test(n, condition.value) }
                    else counts.all { n -> condition.cmp.test(n, condition.value) }
                }
            }
        }

    /**
     * 【条件】が数えるカード [cards]。満たすと言える側の読み方（[BlindRead.ABSENT]）では、見積もりが動かしたかもしれない
     * だけのカード（[maybeMoved]：本物によっては手順が動かさない）を数えない。数え方の向きは見えないカードと同じ：
     * 「ある」は数えずに、「無い」は数えて満たすときだけ満たすと言える。数えていたので、「相手の手札のモンスター1体を
     * 相手の場に特殊召喚する。その後、フィールドにモンスターがいなければ6枚ドロー、いれば1枚」が、出したカードを確かに
     * モンスターとして読んで1枚の方だけを見て、デッキ5枚で一覧に出た（レビュー b7 第10回の R10-2）。
     */
    private fun conditionCards(cards: List<CardInstance>): List<CardInstance> =
        if (maybeMoved.isEmpty() || blindRead != BlindRead.ABSENT) cards else cards.filter { it !in maybeMoved }

    /**
     * 【条件】を「見えないカードによっては満たすかもしれないか」で判定している最中（[conditionHolds]）。ふだんは
     * 「見えないカードが何であっても満たすか」で判定する。
     */
    private var conditionsPossibly = false

    /** 【条件】が、見えないカードが何であっても満たす（[Holds.SURE]）か、満たすかもしれない（[Holds.MAYBE]）か、満たさないか。 */
    private enum class Holds { SURE, MAYBE, NO }

    private fun conditionHolds(conditions: List<Condition>, controller: PlayerState, holder: CardInstance?): Holds {
        if (conditionsMet(conditions, controller, holder)) return Holds.SURE
        if (knowledge == null) return Holds.NO
        val outer = conditionsPossibly
        conditionsPossibly = true
        try {
            return if (conditionsMet(conditions, controller, holder)) Holds.MAYBE else Holds.NO
        } finally {
            conditionsPossibly = outer
        }
    }

    /** 指定の領域 [listed] に、カードのある領域 [located] が入るか。フィールドはモンスターゾーンと魔法・罠ゾーンの両方。 */
    private fun zoneCovers(listed: ZoneType, located: ZoneType): Boolean =
        listed == located ||
            (listed == ZoneType.FIELD && (located == ZoneType.MONSTER_ZONE || located == ZoneType.SPELL_TRAP_ZONE))

    /** 「自分のターン」「相手のターン」の判定。未指定なら問わない。 */
    private fun turnSideMatches(who: PlayerRef?, controller: PlayerState): Boolean = when (who) {
        null, PlayerRef.BOTH -> true
        PlayerRef.SELF -> state.turnPlayer === controller
        PlayerRef.OPPONENT -> state.turnPlayer !== controller
    }

    private fun matchesEvent(
        condition: EventCondition,
        event: GameEvent,
        holder: CardInstance,
        controller: PlayerState,
        /** 見積もりの盤面で起きた出来事か。そうなら見えないカードは【条件】の決まり（[BlindRead.ABSENT]）で読む。 */
        estimated: Boolean = false
    ): Boolean = readingBlind(
        when {
            !estimated -> BlindRead.EVENT
            conditionsPossibly -> BlindRead.TARGET
            else -> BlindRead.ABSENT
        }
    ) {
        // 見積もりが動かしたかもしれないだけのカード（[maybeMoved]）の出来事は、起きなかったかもしれない：満たすと言える
        // ときには数えない（[conditionCards] と同じ。レビュー b7 第10回の R10-2）。
        if (estimated && !conditionsPossibly && event.card?.let { it in maybeMoved } == true) false
        else matchesEventNow(condition, event, holder, controller)
    }

    /**
     * もう起きた出来事のカードは、出来事のときの見え方で読む：出来事のときに見えなかったカード（[GameEvent.cardHidden]・
     * 裏側）は中身で当てはまらず（[filtersWouldReveal]）、見えていたカードは、いま相手の手札に戻っていても中身で読む
     * （出来事を見た人は知っている）。
     */
    private fun matchesEventNow(
        condition: EventCondition,
        event: GameEvent,
        holder: CardInstance,
        controller: PlayerState
    ): Boolean {
        if (condition.event != event.type) return false
        if (!matchesCause(condition.cause, event, controller)) return false
        // 「罠カードの対象に取られた」のように、出来事を起こしたカードを限定する。
        if (condition.sourceFilters.isNotEmpty()) {
            val from = event.sourceCard ?: return false
            if (filtersWouldReveal(from, condition.sourceFilters)) return false
            if (!matchesAll(from, condition.sourceFilters)) return false
        }
        val ownerMatches = when (condition.who) {
            PlayerRef.SELF -> event.playerIndex == controller.index
            PlayerRef.OPPONENT -> event.playerIndex != controller.index
            PlayerRef.BOTH -> true
        }

        if (condition.selfOnly) {
            if (event.card !== holder) return false
            // プレイヤーへの出来事は「このカードによって誰が」まで見る。
            return !condition.event.isPlayerEvent || ownerMatches
        }

        if (!ownerMatches) return false
        if (condition.event.isPlayerEvent) return true

        val card = event.card ?: return false
        // 伏せたままのカードの中身で誘発すると、誘発したことで中身が分かってしまう。
        if (filtersWouldReveal(card, condition.filters, event.cardHidden)) return false
        return matchesAll(card, condition.filters)
    }

    /** 「相手の効果によって」のような原因の指定を判定する。 */
    private fun matchesCause(
        filter: CauseFilter,
        event: GameEvent,
        controller: PlayerState
    ): Boolean = when (filter) {
        CauseFilter.ANY -> true
        CauseFilter.BY_BATTLE -> event.cause == EventCause.BATTLE
        CauseFilter.BY_EFFECT -> event.cause == EventCause.EFFECT
        CauseFilter.BY_SELF_EFFECT ->
            event.cause == EventCause.EFFECT && event.causePlayer == controller.index

        CauseFilter.BY_OPPONENT_EFFECT ->
            event.cause == EventCause.EFFECT &&
                event.causePlayer != null && event.causePlayer != controller.index
    }

    fun canPayCosts(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance? = null,
        /** この効果で特殊召喚する対象指定。レベルで量が決まるコストに使う。 */
        summonScope: CardScope? = null
    ): Boolean = query { estimateScope({ it }) { canPayCostsNow(costs, controller, excluding, summonScope) } }

    private fun canPayCostsNow(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        summonScope: CardScope?
    ): Boolean =
        // 出すモンスターは、どのコストにも使わない：デッキの上から取るコスト（[MillCost]）も、それを飛ばして次のカードを取る
        // （[payCostsInner]）。なので、払える候補が1体でもあれば発動できる（デッキの並びは見ない）。
        if (summonScope != null && needsSummonTarget(costs)) affordableSummons(costs, controller, excluding, summonScope).isNotEmpty()
        else canPayCostsPlain(costs, controller, excluding)

    private fun canPayCostsPlain(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?
    ): Boolean {
        // 出すモンスターを仮に決めて見積もっているなら、それはコストに使えない。
        val reserved = listOfNotNull(levelContext)
        // 1つだけなら、いまの盤面で読めばよい（後に読むコストが無い）。2つ以上は、前のコストを払った「もしも」の盤面で次を読む。
        if (costs.size <= 1) return simulateCosts(costs, controller, excluding, reserved, move = false)
        // 写しの上限（決まり B）に届いていれば、払えるとは言わない。
        if (!takeCopies(1)) return false
        return estimating { whatIf { simulateCosts(costs, controller, excluding, reserved) } }
    }

    // -----------------------------------------------------------------------
    // コストの見積もり
    // -----------------------------------------------------------------------
    //
    // コストは書いてある順に払い、前のコストで使ったカードは後のコストに使えない。
    // 「手札を1枚捨て、さらに手札を2枚捨てる」を、手札1枚ずつではなく合わせて数える。
    // 1つずつ別々に数えると、発動できる扱いなのに途中で払えなくなり、
    // 取り消せない選択で足りない枚数を求めることになる（画面が先へ進めなくなる）。
    //
    // 見積もりは「もしも」の盤面（[whatIf]）で、払うとき（[payCostsInner]）と同じ順に払い、カードは払うときと同じ関数
    // （[moveForCost]）で動かす（[simulateCosts]）。後のコストの量（「墓地のカードの数×1000」）と候補は、前のコストを払った
    // 盤面で読む。払う前の盤面で全部の量を読んでいたので、「1枚捨て、墓地の数×1000のライフを払う」が一覧に出て、払う
    // ときに断られていた（レビュー b5 の F5-2）。

    /** コストを、盤面から何を取るかの手順に直したもの。 */
    private sealed interface CostStep {
        /**
         * カードを取る。[need] 枚に満たなければ払えない。
         * [all] なら候補を全部、[inOrder] なら並びの先頭から（デッキの上から）取る。
         * [upTo]（「〜まで」）なら、選ぶものは1枚以上（候補が無ければ0枚）。
         * 取ったカードは [destination] へ行く（[keeps] のときは動かない）。
         */
        class Cards(
            val pool: List<CardInstance>,
            val need: Int,
            val all: Boolean = false,
            val inOrder: Boolean = false,
            val upTo: Boolean = false,
            val random: Boolean = false,
            /** 「〜まで」の上限。 */
            val count: Int = need,
            /** 見せるだけで、カードは取らない（後の手順でも使える）。 */
            val keeps: Boolean = false,
            val destination: MoveDestination = MoveDestination.GRAVEYARD
        ) : CostStep

        class Life(val amount: Int) : CostStep

        class Counters(val cards: List<CardInstance>, val key: String, val amount: Int) : CostStep
    }

    /** 何も取らないコスト（見せるだけ、など）。 */
    private val NO_STEP: CostStep = CostStep.Life(0)

    /** いまの盤面で、コスト [cost] を手順に直す。払えないことが決まっているなら null。 */
    private fun costStep(cost: Cost, controller: PlayerState, excluding: CardInstance?): CostStep? =
        when (cost) {
            is PayLifeCost ->
                CostStep.Life(resolveValue(cost.amountSpec, controller, excluding).coerceAtLeast(0))

            is DiscardCost -> CostStep.Cards(discardPool(cost, controller, excluding), cost.count)

            is TributeCost -> CostStep.Cards(
                tributePool(cost, controller, excluding),
                resolveValue(cost.countSpec, controller, excluding).coerceAtLeast(0)
            )

            is BanishFromGraveCost ->
                CostStep.Cards(banishPool(cost, controller), cost.count, destination = MoveDestination.BANISHED)

            is MillCost -> CostStep.Cards(controller.deck.toList(), cost.count, inOrder = true)

            is DiscardSelfCost -> if (excluding == null) null else CostStep.Cards(
                listOf(excluding), 1,
                destination = if (cost.banish) MoveDestination.BANISHED else MoveDestination.GRAVEYARD
            )

            is MoveCost -> {
                val needed = effectiveCount(cost.scope, controller, excluding)
                val pool = movePool(cost, controller, excluding)
                when {
                    // 自身を指す指定は、コストでは選べない（これまでどおり払えない扱い）。
                    cost.scope.selfOnly -> null
                    needed <= 0 -> NO_STEP
                    cost.scope.selection == SelectionMode.ALL ->
                        CostStep.Cards(pool, if (cost.scope.upTo) 0 else 1, all = true, destination = cost.destination)

                    cost.scope.upTo -> CostStep.Cards(
                        pool, 0, upTo = true,
                        random = cost.scope.selection == SelectionMode.RANDOM, count = needed,
                        destination = cost.destination
                    )

                    else -> CostStep.Cards(
                        pool, needed, random = cost.scope.selection == SelectionMode.RANDOM,
                        destination = cost.destination
                    )
                }
            }

            // 見せるだけ。「全て」「〜まで」や自分自身を見せるなら、いつでも払える。枚数を決めて選ぶ・ランダムに見せるなら、
            // その枚数が要る（見せても手元に残るので、後のコストにも使える）。発動するカード自身は数えない
            // （[revealPool]。捨てる・リリースのコストと同じ）。
            is RevealCost -> {
                val scope = cost.scope
                if (scope.selfOnly || scope.upTo || scope.selection == SelectionMode.ALL) NO_STEP
                else CostStep.Cards(
                    revealPool(scope, controller, excluding, forCost = true),
                    effectiveCount(scope, controller, excluding), keeps = true
                )
            }

            is CounterCost -> CostStep.Counters(
                costPool { candidates(cost.scope, controller, excluding, respectProtection = false) },
                cost.counterId ?: DEFAULT_COUNTER,
                resolveValue(cost.amountSpec, controller, excluding)
            )
        }

    // 捨てる・リリース・墓地から除外するコストも、ほかのコストと同じく [costPool] で読む：自分のカードでも、フィルタが
    // 見えないカードを指すこと（「直前に扱ったカードと同名」で、直前に扱ったのが相手の見えないカード）があり、[BlindRead.TARGET]
    // で読むと「同名かもしれない」で全部が当てはまって一覧に出て、本物の名前で払えずに断られた（レビュー b6 第9回の F9-5）。
    private fun discardPool(cost: DiscardCost, controller: PlayerState, excluding: CardInstance?) =
        costPool { controller.hand.filter { it !== excluding && matchesAll(it, cost.filters) } }

    private fun tributePool(cost: TributeCost, controller: PlayerState, excluding: CardInstance?) = costPool {
        controller.monsters.filter {
            it !== excluding && matchesAll(it, cost.filters) && allowed(controller, RestrictionKind.TRIBUTE, it)
        }
    }

    private fun banishPool(cost: BanishFromGraveCost, controller: PlayerState) =
        costPool { controller.graveyard.filter { matchesAll(it, cost.filters) } }

    private fun movePool(cost: MoveCost, controller: PlayerState, excluding: CardInstance?) =
        costPool { candidates(cost.scope, controller, excluding) }.filter { it !== excluding }

    /**
     * コストの候補。払うときは本物のカードで払うので、見えないカードは候補に数えない（[BlindRead.ABSENT]）：数えると、
     * 一覧に出たのに払えずに断られる。量（「〜の数×500」）は手順と同じく、見えないカードも数えた多い方で読む。
     */
    private inline fun costPool(block: () -> List<CardInstance>): List<CardInstance> = readingBlind(BlindRead.ABSENT, block)

    /**
     * [costs] を書いてある順に払えるか。1つずつ、いまの盤面で量と候補を読み（[costStep]）、払う。[move] なら払った分を盤面に
     * 映す（カードを [moveForCost] で動かし、ライフとカウンターを減らす）ので、呼ぶ側が「もしも」の盤面（[whatIf]）に入れて
     * おくこと。後のコストの量と候補は、前のコストを払った盤面で読む（[payCostsInner] と同じ）。[move] が false なのは、
     * コストが1つだけのとき（後に読むものが無い）。
     *
     * 自分で選ぶカードは「後のコストでも使えるカード」をなるべく残すように取る（[pickForStep]）。ランダムに取るカードは
     * 選べないので、どれを取っても（後のコストを払えなくなる取り方は、払うときも取らない：[randomCostCards]）続きが通る
     * ことを求める（[simulateRandomCost]）。
     * [reserved] は最初から使えないカード（特殊召喚するために選んであるモンスター）。払い終えたら [then]（続く効果の
     * 見積もり）を見る。
     */
    private fun simulateCosts(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        move: Boolean = true,
        /** 後の効果の手順が使うカード（[wantedByEffect]）。選べるなら、コストではこれを取らない。 */
        wanted: Set<CardInstance> = emptySet(),
        then: () -> Boolean = { true }
    ): Boolean = simulateCostsFrom(costs, 0, controller, excluding, reserved, move, wanted, emptyList(), then)

    private fun simulateCostsFrom(
        costs: List<Cost>,
        from: Int,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        move: Boolean,
        wanted: Set<CardInstance>,
        /** ここまでのコストで見せたカード。払い終えたら「直前に扱ったカード」になる（[payCostsShown]）。 */
        shown: List<CardInstance>,
        then: () -> Boolean
    ): Boolean {
        for (position in from until costs.size) {
            val cost = costs[position]
            if (cost is RevealCost && move) {
                return simulateReveal(cost, controller, excluding) { more ->
                    simulateCostsFrom(costs, position + 1, controller, excluding, reserved, true, wanted, shown + more, then)
                }
            }
            val step = costStep(cost, controller, excluding) ?: return false
            if (step === NO_STEP) continue
            val later = costs.subList(position + 1, costs.size)
            when (step) {
                is CostStep.Life -> {
                    if (step.amount == 0) continue
                    if (controller.life <= step.amount) return false
                    if (move) controller.life -= step.amount
                }

                is CostStep.Cards -> {
                    if (step.random && move && !step.keeps) {
                        return simulateRandomCost(step, controller, excluding, reserved, { done ->
                            simulateCostsFrom(costs, position + 1, controller, excluding, reserved, true, wanted, shown, done)
                        }, then)
                    }
                    val picked = pickForStep(step, controller, excluding, reserved, later, wanted) ?: return false
                    // 自分のデッキの上から取るカードは、どれか分からない：どれが抜けたかは [ownDeckRemoval] が見る（続きのコストと効果
                    // ごと）。特殊召喚するために選んであるモンスターは取らない（[pickForStep]）。
                    if (move && step.inOrder && picked.isNotEmpty() && knowsDeckContent(controller)) {
                        val pool = step.pool.filter { c -> reserved.none { it === c } }
                        return ownDeckRemoval(pool, picked.size, controller, excluding, { chosen ->
                            estimateMove {
                                (chosen ?: picked).forEach { estimateMoveCard(it, step.destination, controller, blind = true, source = excluding) }
                            }
                        }) { simulateCostsFrom(costs, position + 1, controller, excluding, reserved, true, wanted, shown, then) }
                    }
                    // デッキの上から取るカードと、何のカードか発動する人が知らないカードは、身代わりにして動かす（[estimateMoveCard]）。
                    if (move && picked.isNotEmpty()) {
                        estimateMove {
                            picked.forEach { estimateMoveCard(it, step.destination, controller, blind = step.inOrder, source = excluding) }
                        }
                    }
                }

                is CostStep.Counters -> {
                    var left = step.amount
                    for (card in step.cards) {
                        if (left <= 0) break
                        val have = card.counterCount(step.key)
                        if (have <= 0) continue
                        val take = minOf(have, left)
                        if (move) {
                            if (have == take) card.counters.remove(step.key) else card.counters[step.key] = have - take
                        }
                        left -= take
                    }
                    if (left > 0) return false
                }
            }
        }
        // 見せたカードは、払い終えてから「直前に扱ったカード」になる。効果が「見せたカード」を指せるように（[payCostsShown]）。
        if (move && shown.isNotEmpty()) lastHandled = shown
        return then()
    }

    /**
     * 見せるコスト [cost] の見積もり。見せるカードを決めて、[rest] にそのカードを渡す。「全て」・自分自身はその全部。
     * ランダムなら、どれを見せても続きが通ること（[randomOutcomes]）。選ぶなら、見せる人が選べるので、どれか1つで通ればよい
     * （1枚ずつ、[MAX_ESTIMATED_CHOICES] 通りまで）。見せたカードの出来事（見せた）も、このターンの出来事に足す。
     */
    private fun simulateReveal(
        cost: RevealCost,
        controller: PlayerState,
        excluding: CardInstance?,
        rest: (List<CardInstance>) -> Boolean
    ): Boolean {
        val scope = cost.scope
        val pool = revealPool(scope, controller, excluding, forCost = true)
        fun show(cards: List<CardInstance>): Boolean {
            estimateEvents(cards.map { GameEvent(GameEventType.REVEALED, locate(it)?.player?.index ?: controller.index, it) }, controller, excluding)
            return rest(cards)
        }
        if (scope.selfOnly || scope.selection == SelectionMode.ALL) return show(pool)
        val want = effectiveCount(scope, controller, excluding)
        if (!scope.upTo && pool.size < want) return false
        val n = minOf(want, pool.size)
        if (n <= 0) return rest(emptyList())
        if (scope.selection == SelectionMode.RANDOM) {
            // 1つずつ確かめられないときは、いちばん悪そうな取り方を、自分のデッキのカードを身代わりにして見る（[blindly]）。
            val worst = worstRandomPick(pool, n, controller) to true
            val outcomes = randomOutcomes(pool, n, controller, excluding)?.map { it to false } ?: listOf(worst)
            return branches(outcomes, all = true, fallback = worst) { (picked, unchecked) ->
                if (!unchecked) show(picked)
                else {
                    var standIns: List<CardInstance> = emptyList()
                    blindly(picked, { standIns = picked.map { if (pickedBlindly(it)) standInFor(it) else it }; true }) { show(standIns) }
                }
            }
        }
        val options: List<List<CardInstance>> =
            // 「〜まで」は1枚以上（[reveal]）。
            if (scope.upTo || n == 1) estimateOrder(pool, controller).take(MAX_ESTIMATED_CHOICES).map { listOf(it) }
            else listOf(estimateOrder(pool, controller).take(n))
        return branches(options, all = false) { picked -> show(picked) }
    }

    /**
     * ランダムに取るコスト [step] の見積もり。取り方（[randomOutcomes]）ごとに「もしも」の盤面で取り、後のコストを払えない
     * 取り方は飛ばす（払うときも取らない：[randomCostCards]）。払える取り方が1つ以上あり、そのどれでも続き（[rest] に
     * [then] を渡したもの：後のコストと効果）が通れば、払えて最後まで処理できる。
     */
    private fun simulateRandomCost(
        step: CostStep.Cards,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        rest: (() -> Boolean) -> Boolean,
        then: () -> Boolean
    ): Boolean {
        val avail = step.pool.filter { c -> reserved.none { it === c } }
        val want = if (step.upTo) minOf(step.count, avail.size) else step.need
        if (avail.size < want) return false
        fun take(picked: List<CardInstance>, blindly: Boolean = false) = estimateMove {
            picked.forEach { estimateMoveCard(it, step.destination, controller, blind = blindly && pickedBlindly(it), source = excluding) }
        }
        val worst = worstRandomPick(avail, want, controller)
        val outcomes = randomOutcomes(avail, want, controller, excluding)
        if (outcomes == null) return blindly(worst, { take(worst, blindly = true); true }) { rest(then) }
        // 取り方が1つなら、その盤面のまま続ける（後のコストを払えなければ、払えない）。いくつもあれば、取り方ごとに、取る
        // 写しと、後のコストを払えるかを確かめる写し。開けなければ（決まり B）、いちばん悪そうな取り方だけを、確かめずに
        // 取って見る（後のコストを払えなければ、払えないことになる：発動を出しすぎない側）。
        if (outcomes.size == 1) {
            take(outcomes[0])
            return rest(then)
        }
        if (!takeCopies(2 * outcomes.size)) return blindly(worst, { take(worst, blindly = true); true }) { rest(then) }
        var payable = false
        for (picked in outcomes) {
            val result = whatIf {
                take(picked)
                // 後のコストを払えなくなる取り方は、払うときも取らない。
                if (!whatIf { rest { true } }) null else rest(then)
            } ?: continue
            payable = true
            if (!result) return false
        }
        return payable
    }

    /**
     * カードを取るコスト [step] で取るカード。足りなければ null。見せるだけ（[CostStep.Cards.keeps]）なら空。
     * デッキの上から取るなら上から、選ぶなら、後のコスト（[later]）が使いたがらないカード、効果の手順が使わないカード
     * （[wanted] に無いもの。手札から特殊召喚するモンスターを、手札を捨てるコストで捨てない）、自分のデッキ・手札に無いカード
     * （後の効果のドロー・捨てる分を残す）から取る。プレイヤーもそう選べる。
     */
    private fun pickForStep(
        step: CostStep.Cards,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        later: List<Cost>,
        wanted: Set<CardInstance> = emptySet()
    ): List<CardInstance>? {
        if (step.inOrder) {
            // デッキの上から、選ばずに取る。特殊召喚するために選んであるモンスターは取らずに飛ばす（[payCostsInner]）。
            // 取るカードも並びでは決めず、決まった順の分にする（何のカードかは分からない：[simulateCosts] が身代わりにして
            // 送る）。
            val others = step.pool.filter { c -> reserved.none { it === c } }
            if (others.size < step.need) return null
            return others.sortedWith(FIXED_ORDER).take(step.need)
        }
        val avail = estimateOrder(step.pool.filter { c -> reserved.none { it === c } }, controller)
        if (avail.size < step.need) return null
        if (step.keeps) return emptyList()
        val take = when {
            step.all -> avail.size
            step.upTo -> if (step.random) minOf(step.count, avail.size) else minOf(1, avail.size)
            else -> step.need
        }
        if (step.all) return avail.take(take)
        val laterSteps = later.mapNotNull { costStep(it, controller, excluding) }.filter { it !== NO_STEP }
        fun kept(card: CardInstance) = when (locate(card)?.takeIf { it.player === controller }?.zone) {
            ZoneType.DECK -> 2
            ZoneType.HAND -> 1
            else -> 0
        }
        return avail.sortedWith(compareBy({ demandOf(it, laterSteps) }, { if (it in wanted) 1 else 0 }, { kept(it) })).take(take)
    }

    /** [card] を、後の手順のいくつが使いたがっているか。少ないものから先に取る。 */
    private fun demandOf(card: CardInstance, later: List<CostStep>): Int = later.count { step ->
        when (step) {
            is CostStep.Cards -> step.pool.any { it === card }
            is CostStep.Counters -> step.cards.any { it === card } && card.counterCount(step.key) > 0
            is CostStep.Life -> false
        }
    }

    /** その対象指定で必要な枚数。「全て」なら最低1枚。 */
    /** その指定が実際に何枚を指すか。「〜の数だけ」はここで数える。 */
    fun effectiveCount(
        scope: CardScope,
        controller: PlayerState,
        source: CardInstance? = null
    ): Int = resolveValue(scope.countValue, controller, source).coerceAtLeast(0)

    /**
     * 発動できるかを見るときに、最低これだけ対象が要るという枚数。
     * 「〜まで」を付けた指定は足りなくてもよいので 0。
     */
    private fun requiredCount(
        scope: CardScope,
        controller: PlayerState,
        source: CardInstance? = null
    ): Int = when {
        scope.selfOnly -> 1
        scope.upTo -> 0
        scope.selection == SelectionMode.ALL -> 1
        else -> effectiveCount(scope, controller, source)
    }

    /**
     * コストを支払う。
     *
     * [cancellable] が true なら、まだ何も払っていない間の選択を、プレイヤーがやめられる。
     * やめたときは [CostOutcome.CANCELLED] を返し、盤面は呼ばれる前のままになっている。
     * 1つでも払ったあとの選択はやめられない。その代わり、払っている途中で足りなくなったら
     * 払った分を元に戻して [CostOutcome.FAILED] を返す（[costsFeasible] で先に見積もるので、ふつうは起きない）。
     */
    private suspend fun payCosts(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        summonScope: CardScope? = null,
        cancellable: Boolean = false
    ): CostOutcome {
        // 払っている間の合図（コストで手札に加えたカード）は、払い終わるまで画面に出さない。足りなくなって
        // 元に戻したら、そのカードは手札に来なかったことになる（墓地に戻っている）ので、合図ごと捨てる。
        val outer = heldCostSignals
        val held = mutableListOf<() -> Unit>()
        heldCostSignals = held
        // コストで動かしたカードの出来事（「墓地へ送られた場合」など）も、払い終えてから起こす。途中で足りなくなって
        // 元に戻したら、そのカードは動かなかったことになるので、出来事ごと捨てる。
        val outerEvents = heldCostEvents
        val heldEvents = mutableListOf<GameEvent>()
        heldCostEvents = heldEvents
        val outcome = try {
            payCostsHeld(costs, controller, excluding, summonScope, cancellable)
        } finally {
            heldCostSignals = outer
            heldCostEvents = outerEvents
        }
        if (outcome == CostOutcome.PAID || outcome == CostOutcome.FAILED_AFTER_PAYING) {
            // 外側でもまだ払っている最中なら、そちらと一緒に出す（順番を崩さない）。
            if (outer != null) outer += held else held.forEach { it() }
            // コストの出来事の原因は、そのコストを払った効果。
            if (heldEvents.isNotEmpty()) {
                // 払えたなら、次に処理するのはこの効果。コストの出来事への誘発（「見せた場合」「捨てられた場合」）が扱ったカードで、
                // この効果の「直前に扱ったカード」（見せたカード：[payCostsShown]）を書き換えない。払っている最中の出来事は
                // [dispatch] が守っていたが、見せた出来事も払い終えてから起こすようにした（F5-8）ので、守られずに書き換わり、
                // 「見せたカードを特殊召喚する」が、誘発の破壊した相手のモンスターを相手の墓地から出していた（レビュー b5 の F6-4）。
                val handled = lastHandled
                withCause(EventCause.EFFECT, controller.index, excluding) { emit(*heldEvents.toTypedArray()) }
                if (outcome == CostOutcome.PAID) lastHandled = handled
            }
        }
        return outcome
    }

    /** 払っている最中のコストで動かしたカードの出来事（[payCosts]）。null なら払っている最中ではない。 */
    private var heldCostEvents: MutableList<GameEvent>? = null

    /**
     * コストとしてカードを動かす（[relocate]）。出来事は払い終えるまで溜めておく（[heldCostEvents]）。
     * 手札に着いたカードの合図も溜める（[moveForCostShown] と同じ）。
     */
    private fun moveAsCost(inst: CardInstance, destination: MoveDestination) {
        val origin = locate(inst)?.zone
        val wasPublic = !isHidden(inst)
        val events = relocate(inst, destination)
        heldCostEvents?.addAll(events)
        if (destination != MoveDestination.HAND) return
        val send = addedToHandSignal(inst, origin, wasPublic) ?: return
        heldCostSignals?.add(send) ?: send()
    }

    /**
     * 払っている最中のコストが出した合図（[payCosts]）。null なら払っている最中ではない。
     * 払っている間に出来事が起きたら、もう元に戻さないので、その場で出す（[emit]）。
     */
    private var heldCostSignals: MutableList<() -> Unit>? = null

    /** 溜めておいたコストの合図を、いま出す。 */
    private fun releaseCostSignals() {
        val held = heldCostSignals ?: return
        if (held.isEmpty()) return
        val pending = held.toList()
        held.clear()
        pending.forEach { it() }
    }

    private suspend fun payCostsHeld(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        summonScope: CardScope?,
        cancellable: Boolean
    ): CostOutcome = withCause(EventCause.EFFECT, controller.index, excluding) {
        val before = BoardSnapshot(state)
        val eventsBefore = state.eventsThisTurn.size
        // この支払いでコストとして見せたカードと、見せる前の公開の印（[reveal]）。
        val outerShown = costShown
        val shownHere = mutableListOf<Pair<CardInstance, Int>>()
        costShown = shownHere
        try {
            payCostsShown(costs, controller, excluding, summonScope, cancellable, before, eventsBefore, shownHere)
        } finally {
            costShown = outerShown
        }
    }

    /**
     * コストとして見せたカードと、見せる前の [CardInstance.revealedUntilTurn]（払っている最中だけ。[payCostsHeld]）。
     *
     * コストで見せたカードは「直前に扱ったカード」にしない（[lastAffected] を変えない）。発動できるかの見積もりは、見せる前の
     * 「直前に扱ったカード」で後のコスト（「直前に扱ったカードの数だけライフを払う」「同じ名前ではないカードを捨てる」）を
     * 数える。払うときに見せたカードで数えると、一覧に出たのに、見せたあとで払えずに断られていた。見せたカードは、払い終えて
     * から「直前に扱ったカード」の覚え（[lastHandled]）にする（効果が「見せたカード」を指せるように）。
     * 払えずに断ったら、見せた印は見せる前に戻す（発動しなかったのに、手札とデッキがそのターン見えたままにしない）。
     */
    private var costShown: MutableList<Pair<CardInstance, Int>>? = null

    private suspend fun payCostsShown(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        summonScope: CardScope?,
        cancellable: Boolean,
        before: BoardSnapshot,
        eventsBefore: Int,
        shownHere: List<Pair<CardInstance, Int>>
    ): CostOutcome {
        if (summonScope != null && needsSummonTarget(costs)) {
            // 払う量が出すモンスターで決まるので、先にそのモンスターを選ぶ。
            val pool = affordableSummons(costs, controller, excluding, summonScope)
            if (pool.isEmpty()) return CostOutcome.FAILED
            val chosen = askCards(
                controller.index, "特殊召喚するモンスターを選択", pool, 1, 1,
                PromptInfo(PromptPurpose.SUMMON_TARGET, excluding, cancellable, source = excluding)
            ).firstOrNull { picked -> pool.any { it === picked } }
                ?: return if (cancellable) CostOutcome.CANCELLED else CostOutcome.FAILED
            summonReserve = chosen
            reservedMoves[chosen] = chosen.timesMoved
            // 手札やデッキから選んだモンスターは、出すまで相手には見えない（決定14）。
            log(
                if (isHidden(chosen)) "${controller.name}は特殊召喚するモンスターを選んだ。"
                else "${controller.name}は特殊召喚するモンスターとして「${chosen.card.name}」を選んだ。",
                LogKind.COST, controller, chosen, shown = if (isHidden(chosen)) emptyList() else listOf(chosen)
            )
        }
        return when (val outcome = payCostsInner(costs, controller, excluding, cancellable)) {
            CostOutcome.PAID -> {
                // 見せたカードを、効果が「直前に扱ったカード」として指せるようにする（コストの間は変えない）。
                if (shownHere.isNotEmpty()) lastHandled = shownHere.map { it.first }
                outcome
            }
            CostOutcome.CANCELLED -> {
                summonReserve = null
                outcome
            }

            else -> {
                summonReserve = null
                // 払った分を戻す。出来事を起こしていたら、カードを見せたあとなら（見せたことは無かったことにできない）、戻せない。
                if (state.eventsThisTurn.size == eventsBefore && shownHere.isEmpty()) {
                    before.restore()
                    CostOutcome.FAILED
                } else {
                    // 見せたことは無かったことにできないが、公開の印（「このターン見せたまま」）は戻す。見せた場所に
                    // まだあるカードだけ（動いたカードの印は、動いたときに外れている）。
                    shownHere.asReversed().forEach { (card, was) -> if (card.revealedUntilTurn != -1) card.revealedUntilTurn = was }
                    CostOutcome.FAILED_AFTER_PAYING
                }
            }
        }
    }

    private suspend fun payCostsInner(
        costs: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        cancellable: Boolean
    ): CostOutcome {
        // まだ何も払っていない間だけ、選択をやめられる。
        var untouched = cancellable
        fun info() = PromptInfo(PromptPurpose.COST, excluding, untouched)
        // 特殊召喚するために選んでおいたモンスターは、コストに使わせない（コストで動かすと、出す場所から消える）。
        val reserved = listOfNotNull(summonReserve)

        for ((position, cost) in costs.withIndex()) {
            // 前のコストで起きた出来事（「見せた場合」の誘発など）で決着がついたら、そこで止める。
            // 次のコストの選択を、結果の画面の上に出さない。もう出来事が起きているので、払った分は戻さない。
            if (state.finished) return CostOutcome.FAILED_AFTER_PAYING
            val later = costs.drop(position + 1)
            when (cost) {
                is PayLifeCost -> {
                    val amount = resolveValue(cost.amountSpec, controller, excluding).coerceAtLeast(0)
                    // 前のコストで量が変わっていることがある。払うとライフが残らないなら払えない。
                    if (amount > 0 && controller.life <= amount) return CostOutcome.FAILED
                    controller.life -= amount
                    log("${controller.name}はライフを${amount}払った。（残り${controller.life}）", LogKind.COST, controller)
                    untouched = false
                }

                is DiscardCost -> {
                    val chosen = when (
                        val pick = pickCostCards(
                            controller, "コスト：捨てる手札を${cost.count}枚選択",
                            discardPool(cost, controller, excluding), cost.count, cost.count,
                            later, excluding, reserved, info(), MoveDestination.GRAVEYARD
                        )
                    ) {
                        is CostPick.Picked -> pick.cards
                        CostPick.Cancelled -> return CostOutcome.CANCELLED
                        CostPick.Short -> return CostOutcome.FAILED
                    }
                    untouched = false
                    chosen.forEach { moveAsCost(it, MoveDestination.GRAVEYARD) }
                    log("${controller.name}は手札を${cost.count}枚捨てた。", LogKind.COST, controller, *chosen.toTypedArray())
                }

                is TributeCost -> {
                    val need = resolveValue(cost.countSpec, controller, excluding).coerceAtLeast(0)
                    if (need > 0) {
                        val chosen = when (
                            val pick = pickCostCards(
                                controller, "コスト：リリースするモンスターを${need}体選択",
                                tributePool(cost, controller, excluding), need, need,
                                later, excluding, reserved, info(), MoveDestination.GRAVEYARD
                            )
                        ) {
                            is CostPick.Picked -> pick.cards
                            CostPick.Cancelled -> return CostOutcome.CANCELLED
                            CostPick.Short -> return CostOutcome.FAILED
                        }
                        untouched = false
                        chosen.forEach { moveAsCost(it, MoveDestination.GRAVEYARD) }
                        log("${controller.name}はモンスター${need}体をリリースした。", LogKind.COST, controller, *chosen.toTypedArray())
                    }
                }

                is BanishFromGraveCost -> {
                    val chosen = when (
                        val pick = pickCostCards(
                            controller, "コスト：墓地から除外するカードを${cost.count}枚選択",
                            banishPool(cost, controller), cost.count, cost.count,
                            later, excluding, reserved, info(), MoveDestination.BANISHED
                        )
                    ) {
                        is CostPick.Picked -> pick.cards
                        CostPick.Cancelled -> return CostOutcome.CANCELLED
                        CostPick.Short -> return CostOutcome.FAILED
                    }
                    untouched = false
                    chosen.forEach { moveAsCost(it, MoveDestination.BANISHED) }
                    log("${controller.name}は墓地のカード${cost.count}枚を除外した。", LogKind.COST, controller, *chosen.toTypedArray())
                }

                is MillCost -> {
                    // 特殊召喚するために選んでおいたモンスターは、上から取る分に入っていても取らずに飛ばし、次のカードを取る
                    // （出すモンスターは、どのコストにも使わない）。それまでは、上から取る分にあるモンスターを、選ぶ候補から
                    // 外していた。候補に出ないモンスターで、デッキの上にどのモンスターがあるかが分かった（引き継ぎメモ 14.6、K-2）。
                    val milled = controller.deck.filter { c -> reserved.none { it === c } }.take(cost.count)
                    if (milled.size < cost.count) return CostOutcome.FAILED
                    untouched = false
                    milled.forEach { moveAsCost(it, MoveDestination.GRAVEYARD) }
                    log("${controller.name}はデッキの上から${cost.count}枚を墓地へ送った。", LogKind.COST, controller)
                }

                is MoveCost -> {
                    val needed = effectiveCount(cost.scope, controller, excluding)
                    if (needed > 0) {
                        val scope = cost.scope
                        val pool = movePool(cost, controller, excluding).filter { c -> reserved.none { it === c } }
                        val chosen: List<CardInstance> = when {
                            scope.selection == SelectionMode.ALL -> {
                                if (pool.isEmpty() && !scope.upTo) return CostOutcome.FAILED
                                pool
                            }

                            scope.selection == SelectionMode.RANDOM -> {
                                val want = if (scope.upTo) minOf(needed, pool.size) else needed
                                randomCostCards(pool, want, later, controller, excluding, reserved, cost.destination)
                                    ?: return CostOutcome.FAILED
                            }

                            // 「〜まで」で、コストにできるカードが1枚も無いなら、何も払わない。
                            scope.upTo && pool.isEmpty() -> emptyList()

                            else -> {
                                // 「〜まで」なら1枚以上を選ぶ。足りない枚数を求めることはしない。
                                val least = if (scope.upTo) 1 else needed
                                val many = if (scope.upTo) "${needed}枚まで" else "${needed}枚"
                                when (
                                    val pick = pickCostCards(
                                        controller, "コスト：${cost.destination.label}カードを${many}選択",
                                        pool, least, needed, later, excluding, reserved, info(), cost.destination
                                    )
                                ) {
                                    is CostPick.Picked -> pick.cards
                                    CostPick.Cancelled -> return CostOutcome.CANCELLED
                                    CostPick.Short -> return CostOutcome.FAILED
                                }
                            }
                        }
                        if (chosen.isNotEmpty()) {
                            untouched = false
                            chosen.forEach { moveAsCost(it, cost.destination) }
                            log(
                                "${controller.name}はコストとして" +
                                    "${chosen.size}枚を${cost.destination.label}。",
                                    LogKind.COST, controller, *chosen.toTypedArray()
                            )
                        }
                    }
                }

                is DiscardSelfCost -> {
                    val self = excluding ?: return CostOutcome.FAILED
                    untouched = false
                    if (cost.banish) {
                        moveAsCost(self, MoveDestination.BANISHED)
                        log("${controller.name}はコストとして「${self.card.name}」を除外した。", LogKind.COST, controller, self, shown = listOf(self))
                    } else {
                        moveAsCost(self, MoveDestination.GRAVEYARD)
                        log("${controller.name}はコストとして「${self.card.name}」を墓地へ送った。", LogKind.COST, controller, self, shown = listOf(self))
                    }
                }

                is RevealCost -> {
                    // 見せるカードを選ぶところまでは、まだ何も払っていなければやめられる。
                    // 見せたものは無かったことにできないので、見せたあとはやめられない。
                    when (reveal(cost.scope, cost.duration, controller, excluding, forCost = true, cancellable = untouched)) {
                        RevealOutcome.CANCELLED -> return CostOutcome.CANCELLED
                        RevealOutcome.SHORT -> return CostOutcome.FAILED
                        RevealOutcome.DONE -> untouched = false
                    }
                }

                is CounterCost -> {
                    val key = cost.counterId ?: DEFAULT_COUNTER
                    val amount = resolveValue(cost.amountSpec, controller, excluding).coerceAtLeast(0)
                    var left = amount
                    val pool = candidates(cost.scope, controller, excluding, respectProtection = false)
                    untouched = false
                    for (card in pool) {
                        if (left <= 0) break
                        val have = card.counterCount(key)
                        if (have <= 0) continue
                        val used = minOf(have, left)
                        val rest = have - used
                        if (rest == 0) card.counters.remove(key) else card.counters[key] = rest
                        left -= used
                    }
                    if (left > 0) return CostOutcome.FAILED
                    log(
                        "${controller.name}はコストとして" +
                            "${state.master.counterName(cost.counterId)}を${amount}個取り除いた。",
                            LogKind.COST, controller
                    )
                }
            }
        }
        return CostOutcome.PAID
    }

    /** コストのカードを選ばせた結果。 */
    private sealed interface CostPick {
        class Picked(val cards: List<CardInstance>) : CostPick

        /** プレイヤーがやめた（やめられる問い合わせで、何も選ばなかった）。 */
        object Cancelled : CostPick

        /** 払えるだけのカードが無い。 */
        object Short : CostPick
    }

    /**
     * コストとして取るカードを、[pool] から [min]〜[max] 枚選ばせる。
     *
     * 取ると後のコスト（[later]）が払えなくなるカードは、はじめから候補に出さない。
     * 候補が [min] 枚に満たないなら、聞かずに [CostPick.Short] を返す。
     * やめられない問い合わせで、選べる枚数より多くを求めることはしない（画面が先へ進めなくなる）。
     * 1枚ずつなら払えても、選んだ組み合わせでは後のコストが足りないときは、選び直してもらう。
     */
    private suspend fun pickCostCards(
        controller: PlayerState,
        prompt: String,
        pool: List<CardInstance>,
        min: Int,
        max: Int,
        later: List<Cost>,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        info: PromptInfo,
        /** 取ったカードの行き先。後のコストは、これを動かしたあとの盤面で読む。 */
        destination: MoveDestination
    ): CostPick {
        val open = pool.filter { card -> reserved.none { it === card } }
        /** [taken] を取り、さらに [open] から [stillNeeded] 枚を取ったら、後のコストを払えるか（「もしも」の盤面で見る）。 */
        fun restFine(taken: List<CardInstance>, stillNeeded: Int): Boolean =
            restPayable(taken, open, stillNeeded, destination, later, controller, excluding, reserved)

        val safe = open.filter { restFine(listOf(it), min - 1) }
        if (safe.size < min) return CostPick.Short
        val most = minOf(max, safe.size)
        repeat(MAX_COST_PICKS) {
            val answer = askCards(controller.index, prompt, safe, min, most, info)
            if (answer.isEmpty() && info.cancellable) return CostPick.Cancelled
            val chosen = answer.filter { a -> safe.any { it === a } }.distinct().take(most)
            if (chosen.size < min) return CostPick.Short
            if (restFine(chosen, 0)) return CostPick.Picked(chosen)
            tell(controller.index, "その組み合わせでは、残りのコストを払えない。選び直してください。")
        }
        return CostPick.Short
    }

    /**
     * ランダムに取るコストのカード。後のコストが払えなくなるカードは取らない。足りなければ null。
     * カードはでたらめな順に見て、残りの枚数をどう取っても後のコストを払えなくなるカードだけを飛ばす（[restPayable] の
     * anyWay：残りの取り方を [randomOutcomes] で1つずつ見る）。残りを決まった1つ（[pickForStep]）で埋めて確かめていた
     * ので、後のコストがこのコストで送るカードを使うとき（「手札からランダムに2枚を墓地へ送り、墓地の○○カテゴリ2枚を
     * 除外」で、手札にそのカテゴリが2枚）、どのカードも飛ばされ、見積もりは払えると言うのに、払うときに毎回断られた
     * （レビュー b6 第9回の F9-7）。見積もり（[simulateRandomCost]）と同じく、後のコストを払える取り方の中から取る。
     */
    private fun randomCostCards(
        pool: List<CardInstance>,
        want: Int,
        later: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        destination: MoveDestination
    ): List<CardInstance>? {
        val open = pool.filter { card -> reserved.none { it === card } }
        val picked = mutableListOf<CardInstance>()
        for (card in pool.shuffled(random)) {
            if (picked.size >= want) break
            if (restPayable(picked + card, open, want - picked.size - 1, destination, later, controller, excluding, reserved, anyWay = true)) {
                picked += card
            }
        }
        return picked.takeIf { it.size >= want }
    }

    /**
     * 払っている最中のコストで [taken] を [destination] へ動かし、さらに [open] の残りから [stillNeeded] 枚を動かしたら、
     * 後のコスト [later] を払えるか。「もしも」の盤面で、後のコストの量と候補を、動かしたあとの盤面で読む（[simulateCosts]）。
     */
    private fun restPayable(
        taken: List<CardInstance>,
        open: List<CardInstance>,
        stillNeeded: Int,
        destination: MoveDestination,
        later: List<Cost>,
        controller: PlayerState,
        excluding: CardInstance?,
        reserved: List<CardInstance>,
        /** 残りの [stillNeeded] 枚を、どれか1つの取り方で取れればよい（ランダムに取るコスト：[randomCostCards]）。 */
        anyWay: Boolean = false
    ): Boolean = estimating {
        if (anyWay && stillNeeded > 0) {
            val ways = randomOutcomes(open.filter { c -> taken.none { it === c } }, stillNeeded, controller, excluding)
            if (ways != null) {
                return@estimating ways.any { more -> restPayable(taken + more, open, 0, destination, later, controller, excluding, reserved) }
            }
        }
        whatIf {
            estimateMove { taken.forEach { moveForCost(it, destination) } }
            if (stillNeeded > 0) {
                val rest = CostStep.Cards(open.filter { c -> taken.none { it === c } }, stillNeeded, destination = destination)
                val more = pickForStep(rest, controller, excluding, reserved, later) ?: return@whatIf false
                estimateMove { more.forEach { moveForCost(it, destination) } }
            }
            simulateCosts(later, controller, excluding, reserved)
        }
    }

    /** 見せた結果。 */
    private enum class RevealOutcome {
        /** 見せた（見せるカードが無かった場合も含む）。 */
        DONE,

        /** 見せるカードを選ぶところで、プレイヤーがやめた（何も見せていない）。 */
        CANCELLED,

        /** コストとして見せる枚数に足りない。 */
        SHORT
    }

    /**
     * 見せるカードの候補。コストとして見せるなら、発動するカード自身（[source]）は入れない（「このカードを見せる」
     * 自身の指定は別）。手札で発動する魔法はコストを払う時にはもう場にあるので、見積もりで数えると、発動できる一覧に
     * 出たのに払う時には1枚足りない、が起きていた。その場で発動する手札のモンスターも、発動を宣言した時点で両方に
     * 見えているので、見せる1枚には数えない（捨てる・リリースのコストが自身を使わないのと同じ）。
     */
    private fun revealPool(
        scope: CardScope,
        controller: PlayerState,
        source: CardInstance?,
        forCost: Boolean
    ): List<CardInstance> {
        // コストで見せるカードは、払うときに本物で見せる。見えないカードは候補に数えない（[BlindRead.ABSENT]）。
        val pool = readingBlind(if (forCost) BlindRead.ABSENT else blindRead) {
            candidates(scope, controller, source, respectProtection = false)
        }
        return if (forCost && !scope.selfOnly) pool.filter { it !== source } else pool
    }

    /**
     * カードを相手に見せる。指定した長さのあいだ公開したままにもできる。
     *
     * 見せるカードは、指定の選び方と枚数のとおりに決める（「全て」なら当てはまる全部、「ランダム」ならその枚数、
     * 「選んで」なら見せる人がその枚数を選ぶ。「〜まで」なら少なくてよい）。当てはまるカードを全部見せると、
     * 「手札のドラゴン族1体を見せる」で手札のドラゴン族が全部相手に知られてしまう。
     *
     * [forCost] ならコストとして見せる。枚数に足りなければ何も見せずに [RevealOutcome.SHORT]。
     * [cancellable] なら、選ぶところでやめられる（何も選ばなければ [RevealOutcome.CANCELLED]）。
     */
    private suspend fun reveal(
        scope: CardScope,
        duration: RevealDuration,
        controller: PlayerState,
        source: CardInstance?,
        forCost: Boolean = false,
        cancellable: Boolean = false
    ): RevealOutcome {
        val pool = revealPool(scope, controller, source, forCost)
        val want = if (scope.selfOnly || scope.selection == SelectionMode.ALL) pool.size
        else effectiveCount(scope, controller, source)
        if (forCost && !scope.upTo && !scope.selfOnly && scope.selection != SelectionMode.ALL && pool.size < want) {
            return RevealOutcome.SHORT
        }
        val n = min(want, pool.size)
        val shown: List<CardInstance> = when {
            scope.selfOnly || scope.selection == SelectionMode.ALL -> pool
            n <= 0 -> emptyList()
            scope.selection == SelectionMode.RANDOM -> pool.shuffled(random).take(n)
            else -> {
                // コストの「〜まで」は1枚以上を選ぶ（[pickCostCards] と同じ）。0枚を許すと、やめられる問い合わせで
                // 「何も選ばない」と「やめる」の区別がつかない。
                val least = if (scope.upTo) (if (forCost) 1 else 0) else n
                val answer = askCards(
                    controller.index,
                    (if (forCost) "コスト：" else "") + "相手に見せるカードを" + (if (scope.upTo) "${n}枚まで" else "${n}枚") + "選択",
                    pool, least, n,
                    PromptInfo(if (forCost) PromptPurpose.COST else PromptPurpose.GENERAL, source, cancellable)
                )
                if (answer.isEmpty() && cancellable) return RevealOutcome.CANCELLED
                answer.filter { picked -> pool.any { it === picked } }.distinct().take(n)
            }
        }
        if (shown.isEmpty()) {
            log("${controller.name}は見せるカードを持っていない。", LogKind.REVEAL, controller)
            return RevealOutcome.DONE
        }
        val names = shown.joinToString("、") { "「${it.card.name}」" }
        // 見せている間（ログ・お知らせ・「見せた場合」の誘発の間）は、両方に公開されている（Visibility.kt）。
        val added = shown.filter { c -> state.revealing.none { it === c } }
        state.revealing += added
        try {
            log("${controller.name}は${names}を相手に見せた。", LogKind.REVEAL, controller, *shown.toTypedArray(), shown = shown)
            // 「そのカードを破壊する」と後から書けるように、扱ったカードとして覚える。コストで見せたカードは、払い終えてから
            // 覚える（[costShown]。後のコストを、見積もりと同じ「直前に扱ったカード」で数えるため）。
            // 同じカードを2つのコストで見せても（「このカードを見せ、このカードを見せる」）、覚えるのは1度だけ。2度入れると、
            // 「直前に扱ったカード」から選ぶ問い合わせに同じカードが2枚並び、レベルも2度数えていた。公開の印は、最初に
            // 見せる前のものを残す（払えずに断ったときは、そこまで戻す）。
            val payment = costShown
            if (forCost && payment != null) {
                shown.forEach { card -> if (payment.none { it.first === card }) payment += card to card.revealedUntilTurn }
            } else lastAffected = shown
            // 公開の印は、「見せた場合」の誘発を起こす前に付ける。誘発がカードを動かせば（見せた罠が自分を手札に戻す）、
            // 動いたところで印は消える（[removeFromCurrent]）。誘発のあとで付けると、動いた先（手札）で印が付き、
            // 相手にずっと見えたままになっていた。見せた領域にある間だけ公開、の決まりどおりにする。
            // もっと長く公開しているカードを、短い長さで見せ直しても短くはしない。
            when (duration) {
                RevealDuration.MOMENT -> Unit
                RevealDuration.TURN -> shown.forEach { it.revealedUntilTurn = maxOf(it.revealedUntilTurn, state.turn) }
                RevealDuration.PERMANENT ->
                    shown.forEach { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
            }
            // コストとして見せたなら、「見せた場合」の誘発は、ほかのコストの出来事と同じく払い終えてから起こす（[heldCostEvents]）。
            // その場で起こしていたので、誘発がライフ・手札・場を変え、見積もりが数えていた次のコストを払えなくして、
            // 誘発は済んだのに発動は断られていた（レビュー b5 の F5-8）。
            shown.forEach { card ->
                val owner = locate(card)?.player?.index ?: controller.index
                val event = GameEvent(GameEventType.REVEALED, owner, card)
                val held = heldCostEvents
                if (forCost && held != null) held += event else emit(event)
            }
            tell(
                state.opponentOf(controller).index,
                "${controller.name}が公開：$names"
            )
        } finally {
            added.forEach { c -> state.revealing.removeAll { it === c } }
        }
        return RevealOutcome.DONE
    }

    /**
     * 場以外（デッキ・墓地・除外ゾーン）からカードが手札に着いたことを画面に知らせる
     * （[BoardSignalKind.ADDED_TO_HAND]）。手札に入れたあとに呼ぶ。場から戻ったのなら RETURNED が出るので何もしない。
     * 字幕の文は、動く前に両方に見えていたカード（[wasPublic]）なら名前、そうでなければ「カード」。
     */
    private fun signalAddedToHand(inst: CardInstance, origin: ZoneType?, wasPublic: Boolean) {
        addedToHandSignal(inst, origin, wasPublic)?.invoke()
    }

    /**
     * 手札に加えた合図を、いまの盤面で作る（出すのは返した関数を呼んだとき）。出さないなら null。
     * 動く前に見えていたカードは、字幕に名前を書き、誰にでも表を見せてよい（相手もいまそのカードを見ていた）。
     */
    private fun addedToHandSignal(inst: CardInstance, origin: ZoneType?, wasPublic: Boolean): (() -> Unit)? {
        if (origin == null || origin == ZoneType.MONSTER_ZONE || origin == ZoneType.SPELL_TRAP_ZONE) return null
        if (origin == ZoneType.HAND) return null
        val hand = locate(inst)?.takeIf { it.zone == ZoneType.HAND } ?: return null
        val what = if (wasPublic) "「${inst.card.name}」" else "カード"
        val whence = when (origin) {
            ZoneType.DECK -> "デッキ"
            ZoneType.GRAVEYARD -> "墓地"
            ZoneType.BANISHED -> "除外ゾーン"
            else -> null
        }
        val text = if (whence != null) "$what（${whence}から）" else what
        val hiddenFrom = if (wasPublic) emptySet() else state.hiddenFrom(inst)
        val player = hand.player.index
        return {
            state.signal(
                BoardSignalKind.ADDED_TO_HAND, text,
                card = inst, playerIndex = player, from = origin, to = ZoneType.HAND,
                cardHiddenFrom = hiddenFrom
            )
        }
    }

    /**
     * [moveForCost] で動かし、手札に着いたものを画面に知らせる。コストを払っている最中なら、
     * 払い終わるまで合図を溜めておく（[heldCostSignals]）。
     */
    private fun moveForCostShown(inst: CardInstance, destination: MoveDestination) {
        val origin = locate(inst)?.zone
        val wasPublic = !isHidden(inst)
        moveForCost(inst, destination)
        if (destination != MoveDestination.HAND) return
        val send = addedToHandSignal(inst, origin, wasPublic) ?: return
        heldCostSignals?.add(send) ?: send()
    }

    private fun moveForCost(inst: CardInstance, destination: MoveDestination) {
        when (destination) {
            MoveDestination.GRAVEYARD -> sendToGraveyard(inst)
            MoveDestination.BANISHED -> banish(inst)
            MoveDestination.HAND -> returnToHand(inst)
            MoveDestination.DECK_TOP -> returnToDeck(inst, toBottom = false)
            MoveDestination.DECK_BOTTOM -> returnToDeck(inst, toBottom = true)
        }
    }

    // =======================================================================
    // ライフとドロー
    // =======================================================================

    /**
     * [source] は、そのダメージの元になったカード。
     * 「このカードの戦闘によって〜がダメージを受けた場合」の判定に使う。
     */
    suspend fun dealDamage(
        player: PlayerState,
        amount: Int,
        source: CardInstance? = null
    ) {
        if (amount <= 0) return
        player.life -= amount
        log("${player.name}は${amount}ダメージを受けた。（残り${player.life.coerceAtLeast(0)}）", LogKind.DAMAGE, player)
        val event = GameEvent(GameEventType.DAMAGE_TAKEN, player.index, source, amount = amount)
        if (player.life <= 0) {
            // 決着の一撃は誘発を起こさないが、画面には見せる。
            announce(event)
            player.life = 0
            finish(state.opponentOf(player).index, "${player.name}のライフが0になった", DuelEndReason.LIFE_ZERO, player.index)
            return
        }
        emit(event)
    }

    suspend fun recoverLife(player: PlayerState, amount: Int) {
        if (amount <= 0) return
        gainLife(player, amount)
        log("${player.name}はライフを${amount}回復した。（${player.life}）", LogKind.RECOVER, player)
        emit(GameEvent(GameEventType.LIFE_RECOVERED, player.index, amount = amount))
    }

    /** カードをドローする。デッキが尽きていたらそのプレイヤーの負け。 */
    suspend fun draw(player: PlayerState, count: Int) {
        val drawn = mutableListOf<CardInstance>()
        repeat(count) {
            if (state.finished) return
            if (player.deck.isEmpty()) {
                finish(state.opponentOf(player).index, "${player.name}のデッキが尽きた", DuelEndReason.DECK_OUT, player.index)
                return
            }
            drawn += takeTopToHand(player)
        }
        log("${player.name}はカードを${count}枚ドローした。", LogKind.DRAW, player, *drawn.toTypedArray())
        emit(GameEvent(GameEventType.CARD_DRAWN, player.index, amount = count, cards = drawn))
    }

    /**
     * デッキの上から1枚を手札に加える（ドローの、カードを動かすところだけ）。デッキが空でないときに呼ぶ。
     * 見積もり（[estimateStep]）も同じ関数で引く。
     */
    private fun takeTopToHand(player: PlayerState): CardInstance {
        val card = player.deck.removeAt(0)
        // デッキで見せていたカードも、手札に入れば相手からは見えない（見せたのは「その領域にある限り」）。
        card.revealedUntilTurn = -1
        card.timesMoved++
        if (card.ownerIndex !in state.players.indices) card.ownerIndex = player.index
        player.hand.add(card)
        return card
    }

    /**
     * 決着をつける。[reason] は理由の文（ログと [GameState.outcome] に入る）、[cause] はその種類、
     * [loserIndex] は負けた側。もう決着がついていれば何もしない。
     */
    fun finish(
        winnerIndex: Int?,
        reason: String,
        cause: DuelEndReason = DuelEndReason.OTHER,
        loserIndex: Int? = null
    ) {
        if (state.finished) return
        state.finished = true
        state.winnerIndex = winnerIndex
        state.outcome = DuelOutcome(winnerIndex, cause, loserIndex, reason)
        val winner = winnerIndex?.let { state.players[it].name } ?: "引き分け"
        log("$reason。勝者: $winner", LogKind.RESULT, winnerIndex?.let { state.players[it] })
    }

    // =======================================================================
    // 効果（述語）の実行
    // =======================================================================

    private suspend fun applyAction(
        action: Action,
        controller: PlayerState,
        source: CardInstance? = null
    ) {
        if (state.finished) return
        when (action) {
            is DestroyAction -> {
                val targets = resolveTargets(action.scope, controller, "破壊するカードを選択", source, action) {
                    canHandle(action, it, controller)
                }
                // 「破壊した数だけ」「同名カードを」に使うので、扱った分を覚えておく。
                lastAffected = targets.cards
                targets.forEachLive(controller) { destroy(it) }
                shuffleIfDeck(action.scope, controller)
            }

            is BanishAction -> {
                val targets = resolveTargets(action.scope, controller, "除外するカードを選択", source, action)
                lastAffected = targets.cards
                targets.forEachLive(controller) {
                    log("「${it.card.name}」を除外した。", LogKind.MOVE, controller, it, shown = listOf(it))
                    relocateNow(it, MoveDestination.BANISHED)
                }
                shuffleIfDeck(action.scope, controller)
            }

            is ToHandAction -> {
                val targets = resolveTargets(action.scope, controller, "手札に加えるカードを選択", source, action)
                lastAffected = targets.cards
                targets.forEachLive(controller) {
                    val leftField = isOnField(it)
                    val origin = locate(it)?.zone
                    // 手札は相手から見えない。見えていなかったカード（デッキ・裏側）は、名前を伏せたまま加える。
                    // デッキから手札に加えたカードも公開しない（エンジンは公開扱いにしていない）。
                    val hidden = isHidden(it)
                    log(
                        "${if (hidden) hiddenName(it) else "「${it.card.name}」"}を手札に加えた。", LogKind.MOVE, controller, it,
                        shown = if (hidden) emptyList() else listOf(it)
                    )
                    val moved = relocate(it, MoveDestination.HAND)
                    if (!leftField) signalAddedToHand(it, origin, wasPublic = !hidden)
                    if (moved.isNotEmpty()) emit(*moved.toTypedArray())
                }
                shuffleIfDeck(action.scope, controller)
            }

            is ToGraveAction -> {
                val targets = resolveTargets(action.scope, controller, "墓地へ送るカードを選択", source, action)
                lastAffected = targets.cards
                targets.forEachLive(controller) {
                    log("${graveboundName(it)}を墓地へ送った。", LogKind.MOVE, controller, it, shown = graveboundShown(it))
                    relocateNow(it, MoveDestination.GRAVEYARD)
                }
                shuffleIfDeck(action.scope, controller)
            }

            is ToDeckAction -> {
                val targets = resolveTargets(action.scope, controller, "デッキに戻すカードを選択", source, action)
                lastAffected = targets.cards
                targets.forEachLive(controller) {
                    // デッキは見えないので、見えていなかったカードは名前を伏せたまま戻す。
                    val hidden = isHidden(it)
                    log(
                        "${if (hidden) hiddenName(it) else "「${it.card.name}」"}をデッキに戻した。", LogKind.MOVE, controller, it,
                        shown = if (hidden) emptyList() else listOf(it)
                    )
                    // 手札に戻す場合と同じく、場から離れたことを知らせる。
                    relocateNow(it, if (action.toBottom) MoveDestination.DECK_BOTTOM else MoveDestination.DECK_TOP)
                }
                shuffleIfDeck(action.scope, controller)
            }

            is SpecialSummonAction -> {
                val destination = primaryPlayer(action.controller, controller)
                // コストを払うときに選んでおいたモンスターがいれば、それを出す。
                val reserved = summonReserve
                summonReserve = null
                val targets = when {
                    // 出せないモンスターは、そもそも候補に出さない。
                    reserved == null -> resolveTargets(
                        action.scope, controller, "特殊召喚するモンスターを選択", source, action
                    ) { canBeSpecialSummoned(it, destination, source) }

                    // 選んだ時と同じく、この効果が出せる場所に、動かずにまだいるときだけ出す。応答などで別の場所へ動いていたら
                    // （動いて戻ってきたら）、そこからは出さない（払ったのは、そのモンスターの分）。
                    candidates(action.scope, controller, source).any { it === reserved } &&
                        reservedMoves[reserved] == reserved.timesMoved -> Targets(listOf(reserved))

                    else -> {
                        log("選んでおいたモンスターが、特殊召喚できる場所にいないため、特殊召喚できない。", LogKind.SUMMON, controller)
                        Targets(emptyList())
                    }
                }
                val summoned = mutableListOf<CardInstance>()
                var movedAway = false
                for ((i, target) in targets.cards.withIndex()) {
                    // 前の1体の誘発で決着がついたら、続きの問い合わせや召喚はしない。
                    if (state.finished) break
                    // 選んだあとに動いたモンスター（対象に取られて手札へ戻った、など）は、動いた先からは出さない。
                    if (!targets.stillThere(i)) {
                        movedAway = true
                        continue
                    }
                    if (!summonAllowed(target, destination, SummonKind.SPECIAL)) {
                        log("召喚の制限により${logName(target)}は特殊召喚できない。", LogKind.SUMMON, destination, target)
                        continue
                    }
                    if (!specialSummonSourceAllowed(target, source)) {
                        log("${logName(target)}はこの効果では特殊召喚できない。", LogKind.SUMMON, destination, target)
                        continue
                    }
                    val zone = destination.freeMonsterZones().firstOrNull()
                    if (zone == null) {
                        log("モンスターゾーンに空きが無いため特殊召喚できない。", LogKind.SUMMON, destination)
                        break
                    }
                    val choices = action.choices
                    val position = if (choices.size <= 1) {
                        choices.first()
                    } else {
                        val picked = askOption(
                            controller.index,
                            "${state.nameFor(target, controller.index)}を出す表示形式を選択",
                            choices.map { it.label },
                            PromptInfo(PromptPurpose.CHOOSE_POSITION, target)
                        )
                        choices[picked.coerceIn(choices.indices)]
                    }
                    if (state.finished) break
                    val from = putIntoMonsterZone(target, destination, zone, source)
                    applyPosition(target, position)
                    summoned += target
                    // 裏側で出したモンスターの名前は、相手にも見えるログには書かない。
                    log(
                        if (target.faceDown) "${destination.name}はモンスターを1体、裏側守備表示で特殊召喚した。"
                        else "${destination.name}は「${target.card.name}」を特殊召喚した。",
                        LogKind.SUMMON, destination, target, shown = if (target.faceDown) emptyList() else listOf(target)
                    )
                    // 裏側で出したなら、出来事のカードは見えないまま（[summonEvents]）。
                    emit(*summonEvents(target, destination.index, from?.zone).toTypedArray())
                }
                if (movedAway && !state.finished) log("対象のカードが移動したため、処理できなかった。", LogKind.NOTE, controller)
                lastAffected = summoned
                shuffleIfDeck(action.scope, controller)
            }

            is ModifyStatAction -> {
                val targets = resolveTargets(action.scope, controller, "効果の対象を選択", source, action) {
                    canHandle(action, it, controller)
                }
                val delta = resolveValue(action.amountSpec, controller, source)
                val origin = originOf(source, controller)
                targets.forEachLive(controller) { target ->
                    changeStat(target, action.stat, delta, origin)
                    log("${logName(target)}の${action.stat.label}が${delta}変化した。", LogKind.STAT, controller, target)
                }
            }

            is ChangePositionAction -> {
                val targets = resolveTargets(action.scope, controller, "表示形式を変えるカードを選択", source, action) {
                    canHandle(action, it, controller)
                }
                targets.forEachLive(controller) {
                    val hidden = isHidden(it)
                    val wasFaceDown = it.faceDown
                    applyPosition(it, action.position)
                    // 裏側のまま向きだけ変えたのなら、名前は伏せたまま。
                    val keepsName = hidden && isHidden(it)
                    log(
                        "${if (keepsName) hiddenName(it) else "「${it.card.name}」"}を${action.position.label}にした。", LogKind.POSITION, controller, it,
                        shown = if (keepsName) emptyList() else listOf(it)
                    )
                    val owner = locate(it)?.player
                    if (owner != null && wasFaceDown != it.faceDown) {
                        if (wasFaceDown) signalFlipped(it, owner, FlipCause.EFFECT)
                        else signalSet(it, owner, ZoneType.MONSTER_ZONE, ZoneType.MONSTER_ZONE)
                    }
                }
            }

            is DrawAction -> {
                val count = resolveValue(action.countSpec, controller, source).coerceAtLeast(0)
                playersFor(action.who, controller).forEach { draw(it, count) }
            }

            is DamageAction -> {
                val amount = resolveValue(action.amountSpec, controller, source)
                playersFor(action.who, controller).forEach { dealDamage(it, amount) }
            }

            is RecoverAction -> {
                val amount = resolveValue(action.amountSpec, controller, source)
                playersFor(action.who, controller).forEach { recoverLife(it, amount) }
            }

            is DiscardAction -> {
                val want = resolveValue(action.countSpec, controller, source).coerceAtLeast(0)
                for (player in playersFor(action.who, controller)) {
                    if (state.finished) break
                    val n = min(want, player.hand.size)
                    if (n == 0) continue
                    val hand = player.hand.toList()
                    val discarded = if (action.random) {
                        hand.shuffled(random).take(n)
                    } else {
                        askCards(player.index, "捨てる手札を${n}枚選択", hand, n, n)
                            .filter { picked -> hand.any { it === picked } }.distinct().take(n)
                    }
                    // 全部を捨ててから、捨てたことの出来事を起こす（「墓地へ送られた場合」）。1枚ずつ起こすと、
                    // 先の1枚の誘発が、まだ捨てていない手札を動かしてしまう。
                    val events = discarded.flatMap { relocate(it, MoveDestination.GRAVEYARD) }
                    log("${player.name}は手札を${discarded.size}枚捨てた。", LogKind.MOVE, player, *discarded.toTypedArray())
                    if (events.isNotEmpty()) emit(*events.toTypedArray())
                }
            }

            is MillAction -> {
                val want = resolveValue(action.countSpec, controller, source).coerceAtLeast(0)
                for (player in playersFor(action.who, controller)) {
                    if (state.finished) break
                    val n = min(want, player.deck.size)
                    val events = player.deck.take(n).flatMap { relocate(it, MoveDestination.GRAVEYARD) }
                    log("${player.name}はデッキの上から${n}枚を墓地へ送った。", LogKind.MOVE, player)
                    if (events.isNotEmpty()) emit(*events.toTypedArray())
                }
            }

            is SetSpellTrapAction -> {
                val targets = resolveTargets(action.scope, controller, "セットするカードを選択", source, action)
                placeIntoSpellTrapZone(targets.live(), controller, faceDown = true)
                shuffleIfDeck(action.scope, controller)
            }

            is PlaceSpellTrapAction -> {
                val targets = resolveTargets(action.scope, controller, "置くカードを選択", source, action)
                placeIntoSpellTrapZone(targets.live(), controller, faceDown = false)
                shuffleIfDeck(action.scope, controller)
            }

            is ActivateCardAction -> {
                // 発動できるのは自分のカードだけ。相手の手札・デッキのカードは候補にしない（選んでも発動できず、
                // 断りのお知らせが、相手の見えないカードの名前を発動した人に教えてしまう）。
                val targets = resolveTargets(action.scope, controller, "発動するカードを選択", source, action) {
                    canHandle(action, it, controller)
                }
                for ((i, target) in targets.cards.withIndex()) {
                    if (state.finished) break
                    // 選んだあとに動いたカードは、動いた先からは発動しない。
                    if (!targets.stillThere(i)) continue
                    // 効果が発動させるカードも、この操作の発動の数に入れる（誘発と同じ上限：[activationBudgetLeft]）。
                    if (!activationBudgetLeft(triggered = false)) break
                    triggersInOperation++
                    // その場で発動できないカード（デッキの魔法・罠、伏せずに発動させる罠、【場所】が合わない墓地の魔法）は、
                    // 一度ゾーンに表で置いてから発動する。その場で発動できるカード（【場所】に墓地・除外ゾーン・手札と
                    // 書いた効果、手札の魔法）は置かない。墓地で使う魔法を場へ動かすと、「この場所からは発動できない」に
                    // なって戻すだけだった。手札の魔法は、発動すれば自分で場に出る。
                    val origin = locate(target)
                    val placed = !isOnField(target) && target.card.kind != CardKind.MONSTER &&
                        !activatableInPlace(target, controller)
                    if (placed) {
                        if (!placeIntoSpellTrapZone(listOf(target), controller, faceDown = false)) {
                            break
                        }
                    }
                    // 効果の処理として発動させるので、途中でやめることはできない。
                    // 置いたカードは表になっているが、まだ発動していない。「カードの発動」（発動時・永続の効果だけの魔法・罠）も
                    // できるものとして扱う（[placedToActivate]）。
                    if (placed) placedToActivate += target
                    val outcome = try {
                        tryActivate(target, controller, cancellable = false)
                    } finally {
                        if (placed) placedToActivate.removeAll { it === target }
                    }
                    // 発動できなかったカードを、表のまま魔法・罠ゾーンに残さない（何もしないまま場を埋め続ける）。
                    if (placed && outcome != Activation.DONE && origin != null && isOnField(target)) {
                        // 表で置いて見せたカードなので名前を書いてよい。戻す前（見えているうち）に書く。
                        log("「${target.card.name}」は発動できなかったため、元の場所に戻した。", LogKind.ACTIVATE, controller, target, shown = listOf(target))
                        putBack(target, origin)
                    }
                }
                shuffleIfDeck(action.scope, controller)
            }

            is GrantProtectionAction -> {
                // 発動して与えた耐性は、そのターンの間だけ続く。
                val targets = resolveTargets(action.scope, controller, "耐性を与える対象を選択", source, action) {
                    canHandle(action, it, controller)
                }
                val origin = originOf(source, controller)
                targets.forEachLive(controller) {
                    grantTurnProtection(it, action.kind, origin)
                    log("${logName(it)}はこのターン${action.kind.label}。", LogKind.RULE, controller, it)
                }
            }

            is PreventAttackAction -> {
                val targets = resolveTargets(action.scope, controller, "攻撃を封じる対象を選択", source, action) {
                    canHandle(action, it, controller)
                }
                val origin = originOf(source, controller)
                targets.forEachLive(controller) {
                    lockAttack(it, origin)
                    log("${logName(it)}はこのターン攻撃できない。", LogKind.RULE, controller, it)
                }
            }

            is RestrictSummonAction -> Unit // 【制限】へ移した。旧データのために残してある。

            // 効果の付与は【発動タイプ】が「永続」のときだけ働く。
            is GrantEffectAction -> log("効果の付与は「永続」の効果に書いてください。", LogKind.NOTE, controller)

            is MaterialSummonAction -> runMaterialSummon(action, controller, source)

            is RestrictAction -> {
                val until = when (action.duration) {
                    RestrictionDuration.THIS_TURN -> state.turn
                    RestrictionDuration.NEXT_TURN -> state.turn + 1
                }
                playersFor(action.who, controller).forEach { player ->
                    addRestriction(player, action.kind, action.filters, action.except, until, originOf(source, controller))
                }
            }

            is PermitAction -> {
                val until = when (action.duration) {
                    RestrictionDuration.THIS_TURN -> state.turn
                    RestrictionDuration.NEXT_TURN -> state.turn + 1
                }
                playersFor(action.who, controller).forEach { player ->
                    player.permissions.add(
                        PlayPermission(action.kind, action.filters, action.except, until, originOf(source, controller))
                    )
                    log(
                        EffectTextRenderer.permissionSentence(
                            player.name, action.kind, action.filters, action.except, state.master
                        ) + "。",
                        LogKind.RULE, player
                    )
                }
            }

            is ExtraSummonAction -> {
                playersFor(action.who, controller).forEach { player ->
                    addNormalSummons(player, action.count, originOf(source, controller))
                    log("${player.name}はこのターン、通常召喚をもう${action.count}回できる。", LogKind.RULE, player)
                }
            }

            is AddCounterAction -> {
                val targets = resolveTargets(
                    action.scope, controller, "カウンターを乗せるカードを選択", source, action
                ) { canHandle(action, it, controller) }
                val name = state.master.counterName(action.counterId)
                // 乗せる数は、この処理で扱ったカードを覚え直す前に決める。
                val amount = resolveValue(action.amountSpec, controller, source).coerceAtLeast(0)
                targets.forEachLive(controller) { target ->
                    addCounters(target, action.counterId, amount)
                    log("${logName(target)}に${name}を${amount}個乗せた。", LogKind.COUNTER, controller, target)
                }
                lastAffected = targets.cards
            }

            is RemoveCounterAction -> {
                val targets = resolveTargets(
                    action.scope, controller, "カウンターを取り除くカードを選択", source, action
                ) { canHandle(action, it, controller) }
                val name = state.master.counterName(action.counterId)
                val amount = resolveValue(action.amountSpec, controller, source).coerceAtLeast(0)
                targets.forEachLive(controller) { target ->
                    removeCounters(target, action.counterId, amount)
                    log("${logName(target)}から${name}を取り除いた。", LogKind.COUNTER, controller, target)
                }
                lastAffected = targets.cards
            }

            is CreateTokenAction -> runCreateToken(action, controller, source)

            // 処理の差し替えは【発動タイプ】が「永続」のときだけ働く。
            is ReplaceDestinationAction ->
                log("処理の差し替えは「永続」の効果に書いてください。", LogKind.NOTE, controller)

            is AdvancePhaseAction -> {
                // 効果の処理の途中でフェイズを動かすと壊れるので、
                // 全ての処理が終わってから適用する。
                pendingAdvance = action.kind
                log("この効果の処理のあと、${action.kind.label}。", LogKind.PHASE, controller)
            }

            is RevealAction -> reveal(action.scope, action.duration, controller, source)

            NegateAction -> {
                // 実際の無効化は、応答を聞いた側（offerResponse）が行う。ここでは、応答として発動した
                // カードの効果が、無効にする処理まで本当に進んだことを知らせる。
                // 別の効果（「②：ドローする」など）を選んだ場合や、途中で止まった場合は無効にしない。
                if (source != null && source === respondingWith) {
                    negationRequested = true
                    log("発動を無効にした。", LogKind.NEGATE, controller, source)
                } else {
                    log("無効にするものが無かった。", LogKind.NEGATE, controller, source)
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // 手順が盤面に残すもの（効果の処理 [applyAction] と見積もり [estimateStep] が同じ関数で変える）
    // -----------------------------------------------------------------------

    /** [target] の攻撃力・守備力を [delta] 変える（発動した効果による増減）。 */
    private fun changeStat(target: CardInstance, stat: StatKind, delta: Int, origin: EffectOrigin?) {
        // 1回の増減は ±[MAX_VALUE] に収めてあるが、重ねると桁あふれしていた（-1,000,000 を 2,148 回で、
        // 攻撃力が約 21 億に跳ねた）。増減の合計も [MAX_STAT_MOD] に収める。
        val before = if (stat == StatKind.ATK) target.atkMod else target.defMod
        val after = (before.toLong() + delta).coerceIn(-MAX_STAT_MOD.toLong(), MAX_STAT_MOD.toLong()).toInt()
        when (stat) {
            StatKind.ATK -> target.atkMod = after
            StatKind.DEF -> target.defMod = after
        }
        // どの効果でいくつ変わったかを残す（「いま何が効いているか」の出どころ）。収めた分を引いた、実際の増減。
        target.statChanges += StatChange(stat, after - before, origin)
    }

    /** [target] に、そのターンだけの耐性 [kind] を与える。 */
    private fun grantTurnProtection(target: CardInstance, kind: ProtectionKind, origin: EffectOrigin?) {
        if (kind in target.turnProtections) return
        target.turnProtections.add(kind)
        origin?.let { target.turnProtectionOrigins[kind] = it }
    }

    /** [target] の攻撃を、そのターン封じる。 */
    private fun lockAttack(target: CardInstance, origin: EffectOrigin?) {
        if (!target.attackLockedThisTurn) target.attackLockOrigin = origin
        target.attackLockedThisTurn = true
    }

    /** [target] にカウンター（[counterId]。null なら種類なし）を [amount] 個乗せる。 */
    private fun addCounters(target: CardInstance, counterId: String?, amount: Int) {
        val key = counterId ?: DEFAULT_COUNTER
        if (amount > 0) target.counters[key] = (target.counterCount(key) + amount).coerceAtMost(MAX_VALUE)
    }

    /** [target] からカウンターを [amount] 個取り除く。 */
    private fun removeCounters(target: CardInstance, counterId: String?, amount: Int) {
        val key = counterId ?: DEFAULT_COUNTER
        val left = (target.counterCount(key) - amount).coerceAtLeast(0)
        if (left == 0) target.counters.remove(key) else target.counters[key] = left
    }

    /** [player] の、このターンの通常召喚の回数を [count] 回増やす。 */
    private fun addNormalSummons(player: PlayerState, count: Int, origin: EffectOrigin?) {
        player.normalSummonLimit = (player.normalSummonLimit + count.coerceIn(1, MAX_VALUE)).coerceAtMost(MAX_VALUE)
        origin?.let { player.extraSummonOrigins += it }
    }

    /** [player] のライフを [amount] 回復する（桁あふれしない）。 */
    private fun gainLife(player: PlayerState, amount: Int) {
        // 何度も大きく回復しても桁あふれ（マイナスのライフ）にならないようにする。
        player.life = (player.life.toLong() + amount).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    // =======================================================================
    // 効果の発動
    // =======================================================================

    /** 【場所】が省略されている場合は「フィールドで発動」。 */
    private fun effectiveLocations(effect: EffectText, index: Int): List<ActivationLocation> =
        effect.locationsFor(index).ifEmpty { listOf(ActivationLocation.FIELD) }

    /**
     * いまカードがある領域から、[locations] の指定で発動できるか。
     *
     * 魔法・罠の「フィールドで発動」は、手札から魔法・罠ゾーンに出して発動する
     * 場合と、伏せてあるカードを表にして発動する場合の両方を含む。
     * 【場所】に『手札』と書いた場合だけ、手札に置いたまま発動する。
     */
    private fun canActivateFrom(
        inst: CardInstance,
        locations: List<ActivationLocation>
    ): Boolean = when (locate(inst)?.zone) {
        // 罠は必ずセットしてから発動する。手札から直接出せるのは魔法だけ。
        ZoneType.HAND ->
            ActivationLocation.HAND in locations ||
                (inst.card.kind == CardKind.SPELL && ActivationLocation.FIELD in locations)

        ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE ->
            ActivationLocation.FIELD in locations

        ZoneType.GRAVEYARD -> ActivationLocation.GRAVEYARD in locations

        ZoneType.BANISHED -> ActivationLocation.BANISHED in locations

        else -> false
    }

    /**
     * カードが実際にその場所にあるか。
     * 永続の効果は「そこから発動できるか」ではなく、そこに置かれていることが条件。
     */
    private fun isInLocation(
        inst: CardInstance,
        locations: List<ActivationLocation>
    ): Boolean = zoneIsIn(locate(inst)?.zone, locations)

    /** 領域 [zone] が、【場所】の指定 [locations] に入っているか。 */
    private fun zoneIsIn(zone: ZoneType?, locations: List<ActivationLocation>): Boolean = when (zone) {
        ZoneType.HAND -> ActivationLocation.HAND in locations
        ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> ActivationLocation.FIELD in locations
        ZoneType.GRAVEYARD -> ActivationLocation.GRAVEYARD in locations
        ZoneType.BANISHED -> ActivationLocation.BANISHED in locations
        else -> false
    }

    /** 手札から発動するとき、魔法・罠ゾーンに置いてから発動する必要があるか。 */
    private fun needsFieldPlacement(
        inst: CardInstance,
        locations: List<ActivationLocation>
    ): Boolean =
        inst.card.kind == CardKind.SPELL &&
            locate(inst)?.zone == ZoneType.HAND &&
            ActivationLocation.HAND !in locations

    /**
     * いま発動できる効果番号の一覧。
     * 【場所】【条件】【コスト】は共通指定と番号ごとの指定を合成して判定する。
     */
    fun activatableClauses(inst: CardInstance, controller: PlayerState): List<Int> =
        query { knownTo(controller) { activatableClausesNow(inst, controller) } }

    private fun activatableClausesNow(inst: CardInstance, controller: PlayerState): List<Int> {
        val effect = effectOf(inst) ?: return emptyList()
        val passed = effect.clauses.indices.filter { gateBefore(inst, effect, it, controller, GateEntry.CLAUSE, null) == null }
        // コストと処理の見積もりは、発動を宣言したあとの盤面で行う（[gate] と同じ）。「もしも」の盤面は、置き方ごとに1度だけ作る。
        // カードの発動になる番号（まだ表になっていない魔法・罠）かどうかは、表にする「もしも」の前に決める。
        val asCard = passed.filter { activatesCard(inst, effect, it) }.toSet()
        // 番号ごとに1つの見積もり（写しの上限：[estimateScope]）。入れ子の確かめなら、外の見積もりの残りを使う。発動を宣言した
        // あとの盤面（[asIfPlaced]）の写しも、その見積もりの写しに入れる（[gate] と同じ。番号ごとに置き直す）。
        return passed.filter { index ->
            costsVerdict(inst, index, controller, false, index in asCard, gatePlaces(inst, effect, index, GateEntry.CLAUSE, null)) {
                gateCosts(inst, effect, index, controller, GateEntry.CLAUSE, index in asCard)
            } == null
        }
    }

    // -----------------------------------------------------------------------
    // 発動してよいか（4つの入口に共通の1つの決まり）
    //
    // 自分から発動する効果（[activatableClauses]）、誘発した効果（[isTriggeredBy]）、フェイズの【強制】の効果
    // （[phaseMandatoryReady]）、カードの発動（[canActivateCardItself]）、発動できない理由の文（[activationProblem]）は、
    // それぞれが同じ確かめを別々に書いていて、書き足すたびに1つずつ漏れていた：誘発は「モンスターの効果を発動できない」
    // を見ず（発動できないと書いた次の行で発動した）、フェイズの【強制】は「このカードを発動するターン、〜できない」と
    // 表側で置かれた罠の待ちを見なかった（レビュー b5 の F5-3）。確かめは全部 [gateBefore] と [gateCosts] の1か所に置き、
    // 入口ごとに違うのは「どの効果か」（[GateEntry]）を決める部分と、出来事・置き方の扱いだけにする。
    // -----------------------------------------------------------------------

    /** 発動してよいかを見る入口。どの入口も [gate] の同じ確かめを通る。 */
    private enum class GateEntry {
        /** プレイヤーが自分から発動する番号の効果（起動効果・誘発即時効果）。 */
        CLAUSE,

        /** 出来事で誘発した効果。 */
        TRIGGER,

        /** フェイズを【条件】に書いた【強制】の効果。 */
        PHASE,

        /** カードの発動（番号は [CARD_ACTIVATION]）。カード全体の【場所】【条件】【コスト】で見る。 */
        CARD,

        /** 発動できない理由を探す（[activationProblem]）。[CLAUSE] から、効果の種類とフェイズ・ターンの決まりを除いたもの。 */
        REASON
    }

    /** [gate] が発動を止めた理由。最初に当たったもの。 */
    private enum class GateRefusal {
        NO_EFFECT, NO_WORK, KIND, PHASE_MANDATORY, RESOLVING, OTHERS, FACE_DOWN, PLACED_TRAP, NOT_ALLOWED,
        LOCATION, TIMING, LIMIT, PLAY_LOCK, CONDITIONS, ZONE_FULL, COSTS, UNRESOLVABLE
    }

    /**
     * [inst] の効果 [index]（[GateEntry.CARD] なら [CARD_ACTIVATION]）を、入口 [entry] から、いま発動してよいか。
     * よければ null、だめなら最初に当たった理由。誘発なら、その出来事 [event] と、出来事のとき場で裏側だったか（[wasFaceDown]）を渡す。
     */
    private fun gate(
        inst: CardInstance,
        index: Int,
        controller: PlayerState,
        entry: GateEntry,
        event: GameEvent? = null,
        wasFaceDown: Boolean = false
    ): GateRefusal? = knownTo(controller) { gateKnown(inst, index, controller, entry, event, wasFaceDown) }

    /** [gate] の中身。発動する人 [controller]（か、外の問い合わせを尋ねた人）が知ってよいことだけで答える（[knownTo]）。 */
    private fun gateKnown(
        inst: CardInstance,
        index: Int,
        controller: PlayerState,
        entry: GateEntry,
        event: GameEvent?,
        wasFaceDown: Boolean
    ): GateRefusal? {
        // 尋ねた人に見えないカード（ターンを終える前の確かめ [endTurnCheck] が、相手の裏側・手札のカードのフェイズの【強制】を
        // 見るとき）の効果は読まない：起きるかどうかで、そのカードに何が書いてあるかが分かる（決まり K）。
        if (isBlind(inst)) return GateRefusal.NO_EFFECT
        // カードの発動は、カードに書いてある効果だけで行う（与えられた効果では、カードの発動にならない）。
        val effect = (if (entry == GateEntry.CARD) inst.card.effect else effectOf(inst)) ?: return GateRefusal.NO_EFFECT
        gateBefore(inst, effect, index, controller, entry, event, wasFaceDown)?.let { return it }
        val asCard = entry != GateEntry.CARD && activatesCard(inst, effect, index, lastKnown = gateLastKnown(inst, effect, index, entry, event))
        return costsVerdict(inst, index, controller, entry == GateEntry.CARD, asCard, gatePlaces(inst, effect, index, entry, event)) {
            gateCosts(inst, effect, index, controller, entry, asCard)
        }
    }

    /**
     * 発動を宣言したあとの盤面（[asIfPlaced]）で、コストと効果を最後まで通せるかの見積もり（[gateCosts]：1つの見積もり
     * [estimateScope]）。入れ子の確かめで写しの上限（決まり B）に届いていれば、最後まで処理できるとは言わない。
     *
     * いちばん外側の問い合わせの中で、本物の盤面から見積もるときは、答えを覚えて使い回す（[Knowledge.verdicts]）：断る理由の
     * 文（[activationRefusals]）は、発動できるかの確かめ（効果ごと）と、理由を探す確かめ（[GateEntry.REASON]）で同じ効果を
     * 2度見積もり、1つの問い合わせの写しが [MAX_QUERY_COPIES] を超えていた（生成カードの対戦、与えられた効果の多い盤面で
     * 1,543 枚・685 ms）。
     */
    private fun costsVerdict(
        inst: CardInstance,
        index: Int,
        controller: PlayerState,
        card: Boolean,
        asCard: Boolean,
        places: Boolean,
        costs: () -> GateRefusal?
    ): GateRefusal? {
        val known = knowledge
        val key = if (known == null || inEstimate || whatIfDepth > 0) null
        else VerdictKey(inst, index, controller.index, card, asCard, places)
        if (key != null && known!!.verdicts.containsKey(key)) return known.verdicts[key]
        val verdict = estimateScope({ it == null }) {
            asIfPlaced(inst, controller, places, noCopy = { GateRefusal.UNRESOLVABLE }) { costs() }
        }
        if (key != null) known!!.verdicts[key] = verdict
        return verdict
    }

    /** [costsVerdict] の覚え書きの鍵。カードは同一性で比べる。 */
    private class VerdictKey(
        val inst: CardInstance,
        val index: Int,
        val controller: Int,
        val card: Boolean,
        val asCard: Boolean,
        val places: Boolean
    ) {
        override fun equals(other: Any?): Boolean = other is VerdictKey && other.inst === inst && other.index == index &&
            other.controller == controller && other.card == card && other.asCard == asCard && other.places == places

        override fun hashCode(): Int = ((System.identityHashCode(inst) * 31 + index) * 31 + controller) * 8 +
            (if (card) 4 else 0) + (if (asCard) 2 else 0) + (if (places) 1 else 0)
    }

    /** 【場所】の指定。カードの発動はカード全体のもの、番号の効果はその番号のもの（書かなければフィールド）。 */
    private fun gateLocations(effect: EffectText, index: Int, entry: GateEntry): List<ActivationLocation> =
        if (entry == GateEntry.CARD) effect.locations.ifEmpty { listOf(ActivationLocation.FIELD) }
        else effectiveLocations(effect, index)

    /** 誘発が、場を離れた・召喚されたカード自身のもので、離れた先で処理するか（[leftFrom]・[summonedSelf]）。 */
    private fun gateLastKnown(inst: CardInstance, effect: EffectText, index: Int, entry: GateEntry, event: GameEvent?): Boolean {
        if (entry != GateEntry.TRIGGER || event == null) return false
        val locations = effectiveLocations(effect, index)
        return leftFrom(inst, locations, event) || summonedSelf(inst, locations, event)
    }

    /** 発動を宣言すると、手札から魔法・罠ゾーンへ出るか（[beginActivation]）。場を離れたカード自身の誘発は、置き直さない。 */
    private fun gatePlaces(inst: CardInstance, effect: EffectText, index: Int, entry: GateEntry, event: GameEvent?): Boolean {
        val locations = gateLocations(effect, index, entry)
        return needsFieldPlacement(inst, locations) &&
            !(entry == GateEntry.TRIGGER && event != null && leftFrom(inst, locations, event))
    }

    /** [gate] のうち、コストと処理の見積もりより前の確かめ。軽いものから見る。 */
    private fun gateBefore(
        inst: CardInstance,
        effect: EffectText,
        index: Int,
        controller: PlayerState,
        entry: GateEntry,
        event: GameEvent?,
        /** 誘発で、出来事のとき場で裏側だったか（その後に表になっていても、裏側のカードとして判定する）。 */
        wasFaceDown: Boolean = false
    ): GateRefusal? {
        // どの効果か。入口ごとに違うのはここだけ。
        if (entry == GateEntry.CARD) {
            // 永続魔法のように、【発動時】か永続の効果しか持たない魔法・罠を場に出す操作。表側で場に出ているカードは、もう
            // 発動を終えている（「カードを発動する」効果が置いたばかりのカードと、効果で表側で置かれただけのカードは別）。
            if (inst.card.kind == CardKind.MONSTER || !effect.supportsCardActivation()) return GateRefusal.KIND
            if (isOnField(inst) && !inst.faceDown && !isPlacedToActivate(inst) && !placedFaceUpUnactivated(inst)) {
                return GateRefusal.KIND
            }
        } else {
            val clause = effect.clauses.getOrNull(index) ?: return GateRefusal.NO_WORK
            if (!clause.hasWork) return GateRefusal.NO_WORK
            when (entry) {
                // 永続と【発動時】はそれ自体を発動できない。出来事の条件を持つ効果は誘発効果なので、自分からは発動できない。
                GateEntry.CLAUSE -> if (!clause.mode.isStandalone || effect.isTriggered(index)) return GateRefusal.KIND
                GateEntry.TRIGGER -> {
                    if (!clause.mode.isStandalone || !effect.isTriggered(index) || event == null) return GateRefusal.KIND
                    // 誘発するのは、【条件】の出来事（「〜した場合」）のどれかが、いま起きた出来事に当てはまるときだけ。
                    // 「自分のライフが8000以下である、またはこのカードが除外された場合」のように、状態と出来事を「または」で
                    // つないだ条件は、状態が当てはまるだけでは誘発しない（状態が続く間、どの出来事にも答えて発動し続ける）。
                    if (effect.triggersFor(index).none { matchesEvent(it, event, inst, controller) }) return GateRefusal.KIND
                    // 効果は、自分自身の発動には答えない（「カードが発動した場合」の効果が、その発動でまた誘発しない）。
                    if (event.type == GameEventType.ACTIVATED && event.card === inst && event.clauseIndex == index) {
                        return GateRefusal.KIND
                    }
                }
                // 1つの効果は、1つのフェイズに1度だけ起きる（[phaseMandatoryFired]）。
                GateEntry.PHASE -> if (!isPhaseMandatory(effect, index) || state.phase !in effect.phasesFor(index) ||
                    phaseMandatoryKey(inst, index) in phaseMandatoryFired
                ) {
                    return GateRefusal.KIND
                }
                else -> Unit
            }
            // フェイズを書いた【強制】の効果は、そのフェイズになると聞かずに起きる。自分から発動させると、断ったり何度も
            // 起こしたりできてしまう。
            if ((entry == GateEntry.CLAUSE || entry == GateEntry.REASON) && isPhaseMandatory(effect, index)) {
                return GateRefusal.PHASE_MANDATORY
            }
        }

        // 発動の処理中のカードは、その解決が終わるまで発動し直せない。誘発は別（効果が効果を呼ぶ嵐は、操作ごとの上限で止める）。
        if (entry != GateEntry.TRIGGER && inst.uid in resolvingCards) return GateRefusal.RESOLVING
        // 相手のカードは発動できない。
        if (isOthersCard(inst, controller)) return GateRefusal.OTHERS
        // 伏せてあるカードの決まり：裏側のモンスターの効果は発動できず、伏せた罠は次のターンから。伏せた魔法は、自分から
        // 表にして発動できるが、誘発・フェイズの【強制】では起きない。誘発は、出来事のときの向きでも判定する（[EventPlaces]）。
        // 出来事のとき裏側だったカードは、その後に場を離れていても裏側のカードとして判定する（F9-8）。
        if ((isOnField(inst) && inst.faceDown) || wasFaceDown) {
            val waits = when (inst.card.kind) {
                CardKind.MONSTER -> true
                CardKind.TRAP -> inst.setOnTurn !in 0 until state.turn
                CardKind.SPELL -> entry == GateEntry.TRIGGER || entry == GateEntry.PHASE
            }
            if (waits) return GateRefusal.FACE_DOWN
        }
        // 効果で表側で置かれた罠も、置いた次のターンから。
        if (trapPlacedThisTurn(inst)) return GateRefusal.PLACED_TRAP
        // 「相手はモンスターの効果を発動できない」「魔法カードを発動できない」のような制限と、フィールドに1枚だけのカード。
        if (!activationAllowed(inst, controller)) return GateRefusal.NOT_ALLOWED

        val locations = gateLocations(effect, index, entry)
        val located = when (entry) {
            // 場を離れた・召喚されたカード自身の出来事は、離れる前・召喚された場所で判定する。
            GateEntry.TRIGGER -> canActivateFrom(inst, locations) || gateLastKnown(inst, effect, index, entry, event)
            // フェイズの【強制】の効果は、カードが【場所】に実際にあるときだけ起きる（手札の魔法を場に出してまでは起こさない）。
            GateEntry.PHASE -> isInLocation(inst, locations)
            else -> canActivateFrom(inst, locations)
        }
        if (!located) return GateRefusal.LOCATION

        // フェイズとターンの決まり。
        when (entry) {
            GateEntry.CLAUSE -> if (!phaseAllows(inst, effect, index, controller)) return GateRefusal.TIMING
            GateEntry.CARD -> {
                val declaredPhases = effect.clauses.indices
                    .filter { effect.isOnActivation(it) || effect.isContinuous(it) }
                    .flatMap { effect.phasesFor(it) }
                val phaseOk = if (declaredPhases.isEmpty()) state.phase.isMain else state.phase in declaredPhases
                when (inst.card.kind) {
                    CardKind.SPELL -> if (state.turnPlayer !== controller || !phaseOk) return GateRefusal.TIMING
                    CardKind.TRAP -> {
                        // 罠は伏せた（表側で置かれた）次のターン以降。効果が発動させる罠は、伏せずに発動する。
                        val setBefore = if (placedFaceUpUnactivated(inst)) inst.placedFaceUpOnTurn in 0 until state.turn
                        else inst.faceDown && inst.setOnTurn in 0 until state.turn
                        if (!isPlacedToActivate(inst) && !setBefore) return GateRefusal.TIMING
                    }
                    CardKind.MONSTER -> return GateRefusal.KIND
                }
            }
            else -> Unit
        }

        if (!limitsAllow(inst, index, controller)) return GateRefusal.LIMIT
        // 「このカードを発動するターン、〜できない」は、発動する前にこのターンもうしたことにも当たる。
        val locks = if (entry == GateEntry.CARD) effect.playLocks else effect.playLocksFor(index)
        if (brokenPlayLock(locks, controller) != null) return GateRefusal.PLAY_LOCK
        // holder を渡さないと「このカードが〜」の条件が常に不成立になる。
        val conditions = if (entry == GateEntry.CARD) effect.conditions else effect.conditionsFor(index)
        if (!conditionsMet(conditions, controller, inst, event)) return GateRefusal.CONDITIONS
        // 手札から場に出して発動するなら、置ける空きが要る（無ければ「魔法・罠ゾーンに空きが無い」で断られるだけ）。
        if (gatePlaces(inst, effect, index, entry, event) && controller.freeSpellTrapZones().isEmpty()) return GateRefusal.ZONE_FULL
        return null
    }

    /**
     * [gate] のうち、コストを払えるかと、効果を最後まで処理できるか。発動を宣言したあとの盤面（[asIfPlaced] の中）で呼ぶ。
     * [asCard] は、その発動がカードの発動になるか（[activatesCard]。表にする「もしも」の前に決めたもの）。
     */
    private fun gateCosts(
        inst: CardInstance,
        effect: EffectText,
        index: Int,
        controller: PlayerState,
        entry: GateEntry,
        asCard: Boolean
    ): GateRefusal? {
        if (entry == GateEntry.CARD) {
            if (!canPayCosts(effect.costs, controller, inst, cardSummonScopeOf(effect))) return GateRefusal.COSTS
            // 【発動時】の効果があるなら、それを全部、順に最後まで通せること。
            if (!canResolveOnActivation(inst, effect, controller)) return GateRefusal.UNRESOLVABLE
            return null
        }
        if (!canPayCosts(effect.costsFor(index), controller, inst, summonScopeOf(effect, index))) return GateRefusal.COSTS
        if (!canResolveClauseActivation(inst, effect, index, controller, asCard)) return GateRefusal.UNRESOLVABLE
        return null
    }

    /**
     * 発動を宣言したあとの「もしも」の盤面（[whatIf]）で [block] を動かす。発動を宣言すると、払う前に、手札の魔法は
     * 魔法・罠ゾーンに出て（[place] のとき）、伏せてあった魔法・罠は表になる（[beginActivation]）。コストや処理が場の
     * カードを数える（「フィールドのカードの数だけ」）と、手札にあるままの見積もりでは1枚少なく数え、発動できる一覧に
     * 出たのに払えずに断られていた。セットする・置く効果の空きも、出たカードの分だけ減る。伏せたカードは、表になると
     * 自分の永続の効果（「フィールドのカードは対象にならない」など）が働き出し、コストの候補が変わる。
     * 手札に無い・空きが無い・伏せてもいないなら、いまの盤面のまま。
     */
    private fun <R> asIfPlaced(
        inst: CardInstance,
        controller: PlayerState,
        place: Boolean,
        /** 「もしも」の写しを開けない（見積もりの上限：[takeCopies]）ときの答え。 */
        noCopy: () -> R,
        block: () -> R
    ): R {
        val loc = locate(inst) ?: return block()
        if (place && loc.zone == ZoneType.HAND) {
            val zone = controller.freeSpellTrapZones().firstOrNull() ?: return block()
            if (!takeCopies(1)) return noCopy()
            return whatIf {
                loc.player.hand.remove(inst)
                controller.spellTrapZones[zone] = inst
                inst.faceDown = false
                // 盤面を書き換えたので、覚えたカードの場所と永続効果を捨てる。
                forgetQueryMemo()
                block()
            }
        }
        if (loc.zone == ZoneType.SPELL_TRAP_ZONE && inst.faceDown && inst.card.kind != CardKind.MONSTER) {
            if (!takeCopies(1)) return noCopy()
            return whatIf {
                inst.faceDown = false
                forgetQueryMemo()
                block()
            }
        }
        return block()
    }

    /** その述語が対象にするカードの範囲。プレイヤーが対象なら null。 */
    private fun scopeOf(action: Action): CardScope? = when (action) {
        is DestroyAction -> action.scope
        is BanishAction -> action.scope
        is ToHandAction -> action.scope
        is ToGraveAction -> action.scope
        is ToDeckAction -> action.scope
        is SpecialSummonAction -> action.scope
        is ModifyStatAction -> action.scope
        is ChangePositionAction -> action.scope
        is SetSpellTrapAction -> action.scope
        is PlaceSpellTrapAction -> action.scope
        is ActivateCardAction -> action.scope
        is GrantProtectionAction -> action.scope
        is PreventAttackAction -> action.scope
        // 見せる対象や召喚制限は、対象が無くても発動できてよいので数えない。
        else -> null
    }

    /**
     * その述語が [card] を処理できるか。できないカードは候補に出さず（選ばせない）、発動できるかの見積もりでも数えない。
     *
     * 攻撃力・守備力の増減、表示形式、攻撃の封じは、モンスターゾーンのモンスターにだけ。カウンターと耐性は場のカードにだけ
     * （手札や墓地のカードに付けると、召喚したときにそのまま持ち込んだり、墓地で裏側になったりする）。
     * カードを発動させるのは、自分のカードだけ（相手のカードは発動できない）。
     */
    private fun canHandle(action: Action, card: CardInstance, controller: PlayerState): Boolean = when (action) {
        is ModifyStatAction, is PreventAttackAction -> locate(card)?.zone == ZoneType.MONSTER_ZONE
        is ChangePositionAction ->
            seenKind(card) == CardKind.MONSTER && locate(card)?.zone == ZoneType.MONSTER_ZONE
        is AddCounterAction, is RemoveCounterAction, is GrantProtectionAction -> isOnField(card)
        is ActivateCardAction -> activatableByEffect(card, controller)
        // 墓地・除外ゾーンのカードは破壊できない（[destroy]）。
        is DestroyAction -> locate(card)?.zone.let { it != ZoneType.GRAVEYARD && it != ZoneType.BANISHED }
        // 魔法・罠ゾーンにセットする・置けるのは魔法・罠だけ（[placeIntoSpellTrapZone] はモンスターを飛ばす）。
        // 見積もりの身代わり（何のカードか分からない）は、魔法・罠かどうかも分からないので置かない。
        // 見えないカードは、対象として見るなら魔法・罠でありうる（[unknownAnswer]）。モンスターゾーンにあればモンスター（[seenKind]）。
        is SetSpellTrapAction, is PlaceSpellTrapAction -> seenKind(card)?.let { it != CardKind.MONSTER } ?: (unknownAnswer(card) == true)
        else -> true
    }

    /**
     * 「カードを発動する」（[ActivateCardAction]）で、[card] を発動できるか。発動できないカードは候補に出さず、発動できる
     * 候補が無ければ、その効果も発動できない。それまでは、相手のターンの手札の魔法やコストを払えない魔法も候補に並び、
     * 選ぶと場に置いて断られ、元の場所へ戻すだけで効果を使い切っていた（CPU は攻撃力で並べるので、魔法どうしなら
     * 発動できない方を選ぶこともあった）。
     *
     * その場で発動できるならそれでよい（[activatableInPlace]。手札の魔法は、発動すれば自分で場に出る）。そうでなければ、
     * 効果が魔法・罠ゾーンに表で置いた「もしも」の盤面（[whatIf]）で確かめる（デッキ・墓地の魔法、伏せずに発動させる罠）。
     * 相手のカードは発動できない。候補がまた「カードを発動する」を持っていても、同じカードを確かめ直して回り続けないよう、
     * 確かめている最中のカードは発動できないものとして扱う。
     */
    private fun activatableByEffect(card: CardInstance, controller: PlayerState): Boolean {
        if (isOthersCard(card, controller)) return false
        // 中身の分からないカード（見積もりが自分の場に出した見えないカード・身代わり）の効果は読まない（[gate] も読まない）。
        if (unknownCard(card)) return false
        if (effectOf(card) == null) return false
        if (activateByEffectChecks.any { it === card }) return false
        // 候補を確かめている最中に、その候補がまた「カードを発動する」を持っていたら、その先の候補までは「もしも」で
        // 確かめない（発動できるものとして数える）。全部を確かめると、効果を与えられた場のカードとデッキの全部で
        // 何十万回にもなった（生成したカードの対戦、種 30028003 で1手1秒）。選んだあとで発動できなければ、元の場所へ戻す。
        if (activateByEffectChecks.size >= MAX_ACTIVATE_BY_EFFECT_NESTING) return true
        activateByEffectChecks += card
        try {
            if (activatableInPlace(card, controller)) return true
            if (card.card.kind == CardKind.MONSTER || isOnField(card)) return false
            val zone = controller.freeSpellTrapZones().firstOrNull() ?: return false
            // 写しの上限（決まり B）に届いていれば、発動できるとは言わない。
            if (!takeCopies(1)) return false
            return whatIf {
                // [placeIntoSpellTrapZone] と同じく置く（ログ・合図は出さない）。
                removeFromCurrent(card)
                resetInstance(card)
                controller.spellTrapZones[zone] = card
                placedToActivate += card
                forgetQueryMemo()
                try {
                    activatableInPlace(card, controller)
                } finally {
                    placedToActivate.removeAll { it === card }
                }
            }
        } finally {
            activateByEffectChecks.removeAll { it === card }
        }
    }

    /** [activatableByEffect] で確かめている最中のカード。 */
    private val activateByEffectChecks = mutableListOf<CardInstance>()

    /** 「カードを発動する」の候補が、また「カードを発動する」を持っているときに、「もしも」で確かめる深さの上限。 */
    private val MAX_ACTIVATE_BY_EFFECT_NESTING = 1

    /** [card] を、置き直さずにいまの場所のまま発動できるか（[tryActivate] が選ぶのと同じ：番号の効果か、カードの発動）。 */
    private fun activatableInPlace(card: CardInstance, controller: PlayerState): Boolean =
        activatableClauses(card, controller).isNotEmpty() || canActivateCardItself(card, controller)

    /**
     * その指定が「直前の処理で扱ったカード」を見ているか。
     *
     * こういう指定は、発動する時点ではまだ結果が分からないので、
     * 「最後まで処理できるか」の判定では見ない。
     */
    private fun dependsOnPreviousStep(scope: CardScope?): Boolean {
        if (scope == null) return false
        if (usesPreviousStep(scope.countSpec)) return true
        if (scope.triggerCard == TriggerCardRef.LAST_HANDLED) return true
        fun uses(filters: List<CardFilter>): Boolean = filters.any {
            it is AffectedNameFilter ||
                (it is AnyFilter && uses(it.filters)) ||
                (it is NotFilter && uses(listOf(it.filter)))
        }
        return uses(scope.filters)
    }

    /** その述語がカードを別の場所へ動かすか。 */
    private fun movesCards(action: Action): Boolean = when (action) {
        is DestroyAction, is BanishAction, is ToHandAction, is ToGraveAction,
        is ToDeckAction, is SpecialSummonAction, is SetSpellTrapAction,
        is PlaceSpellTrapAction -> true

        else -> false
    }

    /** 場合分けを含めて、効果をひととおり処理する。 */
    private suspend fun runClause(
        clause: EffectClause,
        controller: PlayerState,
        source: CardInstance?
    ) = withCause(EventCause.EFFECT, controller.index, source) {
        try {
            runClauseInner(clause, controller, source)
        } finally {
            // 先に選んでおいた特殊召喚のモンスターは、この効果の中だけで使う。
            summonReserve = null
        }
    }

    private suspend fun runClauseInner(
        clause: EffectClause,
        controller: PlayerState,
        source: CardInstance?
    ) {
        // 「直前の処理で扱ったカード」は、効果ごとに数え直す。
        lastAffected = emptyList()
        if (!runSteps(clause.actions, clause.optionalSteps, clause.linkedSteps, controller, source)) {
            return
        }
        if (clause.branches.isEmpty() || state.finished) return

        val matching = clause.branches.filter {
            conditionsMet(it.conditions, controller, source) && it.actions.isNotEmpty()
        }
        if (matching.isEmpty()) {
            log("当てはまる場合が無かった。", LogKind.NOTE, controller, source)
            return
        }

        val applied = when (clause.branchMode) {
            BranchMode.FIRST_MATCH -> listOf(matching.first())
            BranchMode.ALL_MATCHING -> matching
            BranchMode.CHOOSE -> {
                // 効果はもう発動しているので、ここではやめられない。
                // 「1つ目」だけでは選べないので、それぞれの中身の文を添える。
                val index = askOption(
                    controller.index, "適用する効果を選択",
                    matching.indices.map { "${it + 1}つ目の効果" },
                    PromptInfo(
                        PromptPurpose.CHOOSE_BRANCH, source,
                        optionTexts = matching.map { branchText(it) },
                        source = source,
                        // 選択肢ごとの、効果の場合分けの番号（[EffectClause.branches] の何番目か）。
                        branchIndices = matching.map { b -> clause.branches.indexOfFirst { it === b } }
                    )
                )
                listOf(matching[index.coerceIn(matching.indices)])
            }
        }

        for (branch in applied) {
            if (!runSteps(
                    branch.actions, branch.optionalSteps, branch.linkedSteps, controller, source
                )
            ) {
                return
            }
        }
    }

    /**
     * 処理をまとまりごとに行う。決着がついたら false を返して打ち切る。
     *
     * まとまりが「任意」なら、まとめて行うかどうかを一度だけ確認する。
     * 「手札を見せ、デッキから墓地へ送ることができる」のような、
     * 片方だけを行えない処理をひとまとまりで扱うための仕組み。
     */
    private suspend fun runSteps(
        actions: List<Action>,
        optionalSteps: List<Int>,
        linkedSteps: List<Int>,
        controller: PlayerState,
        source: CardInstance?
    ): Boolean {
        for (unit in stepUnits(actions.size, optionalSteps, linkedSteps)) {
            if (state.finished) return false
            if (unit.optional && !askOptionalStep(actions, unit, controller, source)) continue
            for (position in unit.indices) {
                if (state.finished) return false
                applyAction(actions[position], controller, source)
            }
        }
        return true
    }

    /** 「〜することができる」と書かれたまとまりを行うか確認する。 */
    private suspend fun askOptionalStep(
        actions: List<Action>,
        unit: StepUnit,
        controller: PlayerState,
        source: CardInstance?
    ): Boolean {
        val what = EffectTextRenderer.joinLinked(
            unit.indices.map { EffectTextRenderer.actionToText(actions[it], state.master) }
        )
        return askConfirm(
            controller.index, "${what}か？（任意）",
            PromptInfo(PromptPurpose.OPTIONAL_STEP, source, source = source, action = unit.indices.firstOrNull()?.let { actions[it] })
        )
    }

    /**
     * その効果を、書いてある順に最後まで処理できるか。
     *
     * 途中で対象が足りなくなる効果は発動できない。[costs] は、その前に払うコスト。前のコスト・手順が動かすカードは、
     * 実際に動かした「もしも」の盤面で数える（[estimateResolution]）。
     */
    fun canResolveActions(
        clause: EffectClause,
        controller: PlayerState,
        source: CardInstance?,
        /** その発動で先に払うコスト。リリースなどで空くモンスターゾーンを数えるのに使う。 */
        costs: List<Cost> = emptyList()
    ): Boolean = query { knownTo(controller) { estimateScope({ it }) { estimateResolution(costs, listOf(EstimateUnit(clause)), controller, source) } } }

    /**
     * 魔法・罠の効果番号 [index] を発動することが、そのままカードの発動になるか（[activateClauseInner] と同じ決まり）。
     * まだ表になっていない（手札にある・伏せてある・効果で表側で置かれただけの）カードなら、そう。そのときは
     * 【発動時】の効果も、番号の効果より先に処理する。場を離れたあとの誘発（[lastKnown]）は、離れた先で処理するので違う。
     * 見積もりの「もしも」（[asIfPlaced]：場に出して表にする）の外で、いまの盤面のまま呼ぶ。
     */
    private fun activatesCard(inst: CardInstance, effect: EffectText, index: Int, lastKnown: Boolean = false): Boolean =
        !lastKnown && inst.card.kind != CardKind.MONSTER && (
            needsFieldPlacement(inst, effectiveLocations(effect, index)) || inst.faceDown ||
                locate(inst)?.zone == ZoneType.HAND || isPlacedToActivate(inst) || placedFaceUpUnactivated(inst)
            )

    /**
     * 効果番号 [index] を発動して、最後まで処理できるか。その発動がカードの発動になる（[asCard]：[activatesCard]）なら、
     * 先に処理する【発動時】の効果も、処理する順（[activateClauseInner]）に見る。番号の効果だけを見ていたので、【発動時】の
     * 「2枚ドローする」がデッキ1枚のまま②の発動で通り、そのプレイヤーが負けていた（カードの発動だけなら断られるのに）。
     */
    private fun canResolveClauseActivation(
        inst: CardInstance,
        effect: EffectText,
        index: Int,
        controller: PlayerState,
        asCard: Boolean
    ): Boolean {
        val onActivation = if (asCard) effect.onActivationClauses().filter { it != index } else emptyList()
        val units = onActivation.map { onActivationUnit(effect, it) } + EstimateUnit(effect.clauses[index])
        return query { estimateResolution(effect.costsFor(index), units, controller, inst, summonScopeOf(effect, index)) }
    }

    /** カードの発動（[canActivateCardItselfNow]）で、【発動時】の効果を全部、順に最後まで処理できるか。 */
    private fun canResolveOnActivation(inst: CardInstance, effect: EffectText, controller: PlayerState): Boolean {
        val onActivation = effect.onActivationClauses()
        if (onActivation.isEmpty()) return true
        return query { estimateResolution(effect.costs, onActivation.map { onActivationUnit(effect, it) }, controller, inst, cardSummonScopeOf(effect)) }
    }

    // -----------------------------------------------------------------------
    // 「最後まで処理できるか」の見積もり
    //
    // 見積もりは、払う・処理するときと同じ関数でカードを動かした「もしも」の盤面（[whatIf]）で行う。コストは書いてある順に
    // 払い（[simulateCosts]）、効果の手順は1つずつ動かして（[estimateStep]）、後のコストの量・後の手順の数・場合分けの
    // 【条件】は、前のコスト・手順を済ませた盤面で読む。カードの行き先（トークンは消える・持ち主の手札やデッキへ・
    // 「墓地へ送られる代わりに」）も、動かす関数（[moveForCost]・[putIntoMonsterZone]・[putIntoSpellTrapZone]・
    // [takeTopToHand]）が決める。それまでは、デッキ・手札・空きの数だけを別に数えるもう1つの決まり（ResolveTally）が
    // 手順ごとに書かれていて、実際の処理と食い違っていた：「カードを発動する」で発動したカードがデッキ・手札から出ることと、
    // そのカードの効果のドロー、儀式召喚でデッキ・手札から出るモンスター、デッキに戻すトークン（実際には消える）を数えず、
    // 発動できる一覧に出たあとでデッキを引き切って負けていた（レビュー b5 の F5-1）。コストの量・手順の数・場合分けの
    // 【条件】は払う前・処理する前の盤面で読んでいて、「1枚捨て、墓地の数×1000のライフを払う」が一覧に出て断られ、
    // 「除外して、除外されている数だけドロー」で負けていた（F5-2）。特殊召喚したモンスターを後の手順が数えられず、
    // 「特殊召喚し、その攻撃力を上げる」は決して発動できなかった（b9 の依頼）。
    //
    // 選ぶのがプレイヤーの手順は、発動を断りすぎないように選んで見る：「〜できる」の手順はしない、「〜まで」は選ばない、
    // 「1つ選ぶ」場合分け・発動させたカードの効果の選び方・儀式召喚で出すモンスターは、どれか1つで最後まで処理できればよい。
    // 誘発した効果と相手の応答は見込まない（それで後からデッキが尽きるのは、相手か自分の誘発のせいで、これまでと同じ）。
    // -----------------------------------------------------------------------

    /**
     * 見積もる効果の1つ。【発動時】の効果のように、処理する時にその効果だけの【条件】（[conditions]）とコスト（[costs]）を
     * 見て、満たせなければ飛ばすもの（[runOnActivationClauses]）は [skippable]。
     */
    private class EstimateUnit(
        val clause: EffectClause,
        val skippable: Boolean = false,
        val conditions: List<Condition> = emptyList(),
        val costs: List<Cost> = emptyList()
    )

    /** カードの発動で処理する【発動時】の効果 [index]（[runOnActivationClauses] と同じ【条件】とコスト）。 */
    private fun onActivationUnit(effect: EffectText, index: Int) = EstimateUnit(
        effect.clauses[index], skippable = true,
        conditions = effect.conditionsFor(index).drop(effect.conditions.size),
        costs = effect.clauses[index].costs
    )

    /** いま見積もりの「もしも」の盤面でカードを動かしている最中（[log] を書かない）。 */
    private var estimateDepth = 0

    /** 見積もりで、「カードを発動する」が発動させるカードの効果を見ている深さ（[estimateActivatedCard]）。 */
    private var nestedEstimateDepth = 0

    private inline fun <R> estimating(block: () -> R): R {
        estimateDepth++
        try {
            return block()
        } finally {
            estimateDepth--
        }
    }

    /** 見積もりの盤面でカードを動かす。動かしたら、覚えたカードの場所と永続効果を捨てる。 */
    private inline fun estimateMove(block: () -> Unit) {
        block()
        forgetQueryMemo()
    }

    // -----------------------------------------------------------------------
    // 尋ねた人が知ってよいことだけで答える（決まり K）
    //
    // 読むだけの問い合わせ（光るカード：isActivatable・activatableCards・actionableCards・respondableCards、断る理由の文、
    // フェイズの【強制】の確かめ、ターンを終える前の確かめ、CPU が選ぶ発動）の答えは、尋ねた人が問い合わせを始めた
    // ときに知ってよいことだけで決まらなければならない（決定14）。見積もりのたびに、見えないカードの扱いを手順ごとに
    // 足してきたが、足すたびに抜けが見つかった：本物の見えないカードを動かして読んだ（レビュー b5 の F6-0）、相手の裏側の
    // モンスターを表にしてから読んだ（F7-1）、相手の手札の中身で候補の数が決まった（引き継ぎメモ 14.6）。
    //
    // 決まり：問い合わせを始めたときに、尋ねた人が中身を知らないカード（見えないカード：相手の手札・デッキ、見せられて
    // いない裏側のカード）を1度だけ決める（[Knowledge]）。見積もりがそのカードを表にしても、動かしても、見せても、
    // 出しても、カウンターを乗せても、問い合わせが終わるまで見えないカードのまま。中身を読むところ（フィルタ・数・
    // 【条件】・レベル・カードに書かれた決まり）は、見えないカードに1つの表（[BlindRead]・[unknownAnswer]・
    // [levelForValue]。引き継ぎメモ 15 章）で答える。並び（両方のデッキの上から何枚目か）は誰にも見えないので、見積もりは
    // デッキのカードを並びではなく決まった順（[FIXED_ORDER]）で取る。自分のデッキの中身は知っている（並びだけ知らない）。
    // -----------------------------------------------------------------------

    /**
     * 読むだけの問い合わせを尋ねた人 [viewer] と、始めたときにその人が中身を知らなかったカード（[blind]：始めたときの
     * [CardInstance.timesMoved] と一緒に）。[deckHighest]・[deckLowest] は [viewer] の自分のデッキのカードの、数として読む
     * レベル（[levelOf]：モンスター以外は0）のいちばん高いもの・低いもの（デッキから取った身代わりのレベル：[levelForValue]）。[eventsBefore] は、始めたときにもう起きていたこのターンの出来事の数
     * （それより後ろは見積もりの盤面で起きたもの）。[handInForce] は、始めたときに手札で働いていた見えないカードの
     * 自前の永続効果（[blindEffectsInForce]）。[estimateCopies] は、この問い合わせの中の1つの見積もりが開いてよい写しの数
     * （決まり B：[estimateCopiesFor]）。
     */
    private class Knowledge(
        val viewer: Int,
        val blind: java.util.IdentityHashMap<CardInstance, Int>,
        val deckHighest: Int,
        val deckLowest: Int,
        val eventsBefore: Int,
        val handInForce: java.util.IdentityHashMap<CardInstance, List<EffectClause>>,
        estimateCopies: () -> Int
    ) {
        /** 1つの見積もりの写しの上限。見積もりを始めるときに初めて求める（多くの問い合わせは見積もらずに終わる）。 */
        val estimateCopies: Int by lazy(LazyThreadSafetyMode.NONE, estimateCopies)

        /** この問い合わせの中で、本物の盤面から見積もった答え（[costsVerdict]）。 */
        val verdicts = HashMap<VerdictKey, GateRefusal?>()

        /**
         * この問い合わせ全体で、まだ開いてよい写しの数（決まり B）。中の見積もり全部（見直し・相手の効果の見積もりも）が
         * 分け合う（[takeCopies]）。使い切ったら、残りの見積もりは写しを開かずに決まった1つの道で見る（発動を出しすぎない側）。
         */
        var queryCopiesLeft = MAX_QUERY_COPIES
    }

    private var knowledge: Knowledge? = null

    /**
     * [viewer] が尋ねた読むだけの問い合わせとして [block] を動かす。見えないカードは、ここで1度だけ決める（いちばん外側の
     * 問い合わせが決めたものを、中の問い合わせもそのまま使う：中で「もしも」の盤面を動かしても、決め直さない）。
     */
    private inline fun <R> knownTo(viewer: PlayerState, block: () -> R): R {
        if (knowledge != null) return block()
        val deckLevels = viewer.deck.map { levelOf(it) }
        val blind = java.util.IdentityHashMap<CardInstance, Int>()
        state.unknownTo(viewer.index).forEach { blind[it] = it.timesMoved }
        // 働いている効果は、見えないカードを決める前の盤面で求める（状態の一覧 [playerStatus] と同じ答え）。
        val inForce = blindEffectsInForce(blind)
        knowledge = Knowledge(
            viewer.index, blind, deckLevels.maxOrNull() ?: 0, deckLevels.minOrNull() ?: 0, state.eventsThisTurn.size, inForce
        ) { estimateCopiesFor(viewer) }
        try {
            return block()
        } finally {
            knowledge = null
        }
    }

    /** [inst] が、いまの問い合わせを尋ねた人にとって見えないカードか（[Knowledge.blind]）。 */
    private fun isBlind(inst: CardInstance): Boolean = knowledge?.blind?.containsKey(inst) == true

    /**
     * 問い合わせを始めたときに、見えない手札のカード（[blind] のうち手札にあるもの）の自前の永続効果のうち、働いていたもの。
     * 手札で働く永続効果は、出どころの名前を伏せて状態の一覧に出る（[playerStatus]）ので、働いていることは見えている。
     * 見積もりの中では、これだけを読む（[continuousFrom]）。見積もりの盤面でその【条件】を読み直すと、始めたときに働いて
     * いなかった効果が働き出したことで、そのカードに何が書いてあるかが分かる（レビュー b6 の F8-1 e：相手の手札の
     * 「自分の墓地にモンスターがいれば、相手は特殊召喚できない」が、破壊してから特殊召喚する効果の光り方で分かった）。
     */
    private fun blindEffectsInForce(
        blind: java.util.IdentityHashMap<CardInstance, Int>
    ): java.util.IdentityHashMap<CardInstance, List<EffectClause>> {
        val result = java.util.IdentityHashMap<CardInstance, List<EffectClause>>()
        for (player in state.players) {
            for (inst in player.hand) {
                if (!blind.containsKey(inst)) continue
                val effect = inst.card.effect ?: continue
                val clauses = effect.clauses.filterIndexed { index, _ ->
                    effect.isContinuous(index) && zoneIsIn(ZoneType.HAND, effectiveLocations(effect, index)) &&
                        inForce(player.index) { conditionsMet(effect.conditionsFor(index), player, inst) }
                }
                if (clauses.isNotEmpty()) result[inst] = clauses
            }
        }
        return result
    }

    /**
     * 見えないカード [inst] の自前の永続効果のうち、見積もりの盤面でも働いているもの。働くのは、始めたときに手札で
     * 働いていて（[Knowledge.handInForce]）、まだ動いていないものだけ。【条件】は読み直さない。見積もりが表にした・
     * 動かした見えないカードの効果は読まない（読むと、働き出した効果で中身が分かる）。
     */
    private fun blindClausesInForce(inst: CardInstance, zone: ZoneType): List<EffectClause> {
        val known = knowledge ?: return emptyList()
        if (zone != ZoneType.HAND || known.blind[inst] != inst.timesMoved) return emptyList()
        return known.handInForce[inst].orEmpty()
    }

    /**
     * 見えないカードを中身で読むときの答え方。どこでどれを使うかは引き継ぎメモ 15 章の表。読むところが、自分の目的に
     * 合わせて選ぶ（[readingBlind]）。決まっているのは次の3つ：
     * 相手の見えないカードを見る効果は、それだけで使えなくはならない（「相手の手札のモンスター1体を除外する」は、相手に
     * 手札があれば中身が何でも発動できる。処理するときに本物が当てはまらなければ、その手順は何もしない）。
     * 自分の分からないカードとランダムな取り方は、運だけで自分の負けになる発動を出さない（14.2 の 1〜3）。
     * 見えないカードを別のカードに替えても、答えは変わらない。
     */
    private enum class BlindRead {
        /** どんなカードでもありうる：中身を読むフィルタ（「ではない」も）に当てはまる。手順の対象、数える枚数。 */
        TARGET,

        /**
         * 当てはまらない：コストの候補（払うときは本物で払う）、【条件】（満たすと言えるのは、見えないカードが何でも
         * 満たすとき）、永続効果の範囲（制限・耐性・差し替えは見えないカードに届かない）。
         */
        ABSENT,

        /** 本物を読む：もう起きた出来事のカード。出来事のときに見えなかったものは、元から中身で当てはまらない（[matchesEvent]）。 */
        EVENT
    }

    private var blindRead = BlindRead.TARGET

    private inline fun <R> readingBlind(how: BlindRead, block: () -> R): R {
        val outer = blindRead
        blindRead = how
        try {
            return block()
        } finally {
            blindRead = outer
        }
    }

    /**
     * [inst] の中身を読むフィルタへの答え。読めるカードなら null。見えないカードは [blindRead] のとおり。身代わり（自分の
     * デッキから取った、どれか分からないカード）は、手順の対象・コストの候補としては当てはまらない（14.2 の 1）。
     * 数として数える（[readingAmount]）ときは、どちらも見積もりの側（[AmountWorld]）のとおり：多い側では当てはまり、
     * 少ない側では当てはまらない。
     */
    private fun unknownAnswer(inst: CardInstance): Boolean? = when {
        isStandIn(inst) -> readingAmount && amountWorld == AmountWorld.MOST
        // 働いている効果は、それを操る人が知らないカードを読まない（決定 D2）。
        hiddenInForce(inst) -> false
        !isBlind(inst) -> null
        readingAmount && blindRead != BlindRead.EVENT -> amountWorld == AmountWorld.MOST
        else -> when (blindRead) {
            BlindRead.TARGET -> true
            BlindRead.ABSENT -> false
            BlindRead.EVENT -> null
        }
    }

    // -----------------------------------------------------------------------
    // 働いている効果が読むカード（決定 D2、レビュー b6 第9回の F9-3 b・c、F9-4）
    //
    // 1度処理するのではなく働き続ける・盤面に出ているもの（永続効果の範囲・【条件】・増減の量、掛かっている制限・許可）は、
    // その効果を操る人が知っているカードの中身だけを読む。知らないカード（相手の手札・デッキ・見えていない裏側のカード）は
    // 中身を読むフィルタに当てはまらず（[unknownAnswer]）、レベルは0（[levelRead]）。「直前に扱ったカード」は、どちらかの
    // プレイヤーに見えていなければ、名前もレベルも分からないものとして読む（[refAnswer]・[levelRead]）：その効果の結果は
    // 両方に見える（攻撃力・ボタン）。読んでいたので、盤面の攻撃力・攻撃の見通し・召喚のボタンから、相手の手札・デッキの
    // 中身や、相手が手札に加えたカードの名前が分かった。決定14の裏側のカードの決まり（[filtersWouldReveal]）を広げたもの。
    // 効果の処理（手順の対象・処理の途中の【条件】）は、これまでどおり本物を読む。
    // -----------------------------------------------------------------------

    /** いま読んでいる、働いている効果を操るプレイヤーの番号（[inForce]）。読んでいなければ -1。 */
    private var inForceReader = -1

    /** 読む人が知らなくても読んでよいカード：制限・許可で調べている、行う人のカード（行う人は知っている）。 */
    private var inForceExempt: CardInstance? = null

    /** プレイヤーごとの、その人が中身を知らないカード（[unknownTo]）。問い合わせの間だけ覚える（[forgetQueryMemo] で捨てる）。 */
    private val inForceUnknown = arrayOfNulls<Set<CardInstance>>(2)

    private inline fun <R> inForce(reader: Int, exempt: CardInstance? = null, block: () -> R): R {
        val outerReader = inForceReader
        val outerExempt = inForceExempt
        inForceReader = reader
        inForceExempt = exempt
        try {
            return block()
        } finally {
            inForceReader = outerReader
            inForceExempt = outerExempt
        }
    }

    private fun unknownSet(viewer: Int): Set<CardInstance> {
        val cached = queryDepth > 0 && viewer in inForceUnknown.indices
        if (cached) inForceUnknown[viewer]?.let { return it }
        val set = state.unknownTo(viewer)
        if (cached) inForceUnknown[viewer] = set
        return set
    }

    /** 働いている効果を読んでいる最中で、[inst] がその効果を操る人の知らないカードか。 */
    private fun hiddenInForce(inst: CardInstance): Boolean =
        inForceReader >= 0 && inst !== inForceExempt && inst in unknownSet(inForceReader)

    /** 働いている効果を読んでいる最中で、「直前に扱ったカード」[ref] がどちらかのプレイヤーに見えていないか。 */
    private fun hiddenRefInForce(ref: CardInstance): Boolean =
        inForceReader >= 0 && state.players.any { ref in unknownSet(it.index) }

    /**
     * 「直前に扱ったカード」[ref] の名前への答え（[AffectedNameFilter]）。読めるなら null。働いている効果では、どちらかに
     * 見えていなければ分からない（当てはまらない）。発動できるかの問い合わせが起きた出来事を読むとき（[BlindRead.EVENT]：
     * 「このカードを発動するターン」の記録・「〜したターン」の【条件】）も、尋ねた人に見えないカードの名前は読まない
     * （決定 D2：処理ではなく、光るかどうかに出る）。ほかは [unknownAnswer] のとおり。
     */
    private fun refAnswer(ref: CardInstance): Boolean? = when {
        hiddenRefInForce(ref) -> false
        isBlind(ref) && blindRead == BlindRead.EVENT -> false
        else -> unknownAnswer(ref)
    }

    /**
     * 働いている効果が「直前に扱ったカード」（[TriggerCardRef.LAST_HANDLED] の指定）を中身を読むフィルタ [filters] で
     * 読むとき、[ref] がどちらかのプレイヤーに見えていなければ、当てはまらない（「ではない」も当てはまらない）。名前
     * （[refAnswer]）・レベル（[levelRead]）と同じ決まり（決定 D2、17.3 の (b)）。扱った数は、ログに出るので読む。
     * 種類は、モンスターゾーンの外にあるときだけ中身（[filtersWouldReveal] と同じ）。これが無かったので、A が手札に加えた
     * カード（B には見えない）の種類が、A の「直前に扱ったカードのうちモンスターの数×500アップ」の攻撃力で分かった
     * （レビュー b7 第10回の R10-3）。
     */
    private fun hiddenRefContent(ref: CardInstance, filters: List<CardFilter>): Boolean =
        hiddenRefInForce(ref) && needsCardInfo(filters, kindHidden = locate(ref)?.zone != ZoneType.MONSTER_ZONE)

    /** 数として読むレベル（[LevelValue]）。働いている効果では、知らないカード・見えていない「直前に扱ったカード」は0。 */
    private fun levelRead(inst: CardInstance, from: LevelSource): Int = when {
        hiddenInForce(inst) -> 0
        from == LevelSource.LAST_HANDLED && hiddenRefInForce(inst) -> 0
        else -> levelForValue(inst)
    }

    // -----------------------------------------------------------------------
    // 中身の分からないカードから読む数（レビュー b6 第8回の F8-3・F8-2）
    //
    // 数（「相手の手札のモンスターの数だけ」「そのレベルの数だけ」「直前に扱った数だけ」）を中身の分からないカード（見えない
    // カード・自分のデッキから取った身代わり）から読むと、本当の数は分からない。それまでは、見えないカードはいちばん多く
    // （全部を数え、レベルは12）、身代わりはいちばん少なく（数えない）読んでいた。多く読むのが「最後まで処理しにくい」側
    // なのは、数が引く・送る枚数に正の向きで効くときだけ：編集画面は負の倍率も書ける（「5−相手の手札のモンスターの数だけ
    // ドロー」）ので、多く読むと引く枚数が少なくなり、一覧に出て、本当の数が少なければデッキが尽きた。身代わりを数えない
    // 読み方は、「デッキの上から3枚墓地へ送り、墓地のモンスターの数だけドロー」をデッキが5枚のモンスターで一覧に出した
    // （送るのは必ずモンスター3枚で、3枚引いて尽きる）。
    //
    // 決まり：1つの見積もり（[estimateScope]）は、数を多い側（[AmountWorld.MOST]：中身の分からないカードは数えるフィルタに
    // 当てはまり、レベルはありうるいちばん高いもの）で見て、数が中身の分からないカードで変わったなら（[amountWorldMattered]）、
    // 少ない側（[AmountWorld.FEWEST]：当てはまらず、レベルはいちばん低いもの、直前に扱った数は確かに扱ったものだけ）でも
    // 見る。両方で最後まで処理できるときだけ通す。手順の対象（どのカードを扱えるか）は、どちらの側でも決まり K の
    // とおり（見えないカードはどれでもありうる）：本物が当てはまらなければ、その手順はそのカードに何もしない。
    // -----------------------------------------------------------------------

    /** 数を読む側。[MOST] は中身の分からないカードを数え、レベルを高く読む。[FEWEST] は数えず、低く読む。 */
    private enum class AmountWorld { MOST, FEWEST }

    private var amountWorld = AmountWorld.MOST

    /** いまの見積もりで、数が中身の分からないカードで変わった（少ない側でも見る）か。 */
    private var amountWorldMattered = false

    /** いま数（[resolveValue]）を読んでいる最中か。 */
    private var readingAmount = false

    private inline fun <R> amountRead(block: () -> R): R {
        val outer = readingAmount
        readingAmount = true
        try {
            return block()
        } finally {
            readingAmount = outer
        }
    }

    /** 数が中身の分からないカードの読み方で変わった。見積もりは少ない側でも見る（[estimateScope]）。 */
    private fun amountDependsOnUnknown() {
        if (inEstimate) amountWorldMattered = true
    }

    /**
     * 見積もりで「直前に扱ったカード」にしたもののうち、中身を読むフィルタに見えないカードとして当てはまっただけのもの
     * （本物が当てはまらなければ、その手順は扱わない）。数の少ない側（[AmountWorld.FEWEST]）では、直前に扱った数に入れない。
     */
    private var maybeAffected: Set<CardInstance> = emptySet()

    /**
     * 手順（対象の指定 [scope]）が取った [picked] のうち、本物によっては手順が扱わないかもしれない中身の分からないカード：
     * 中身を読むフィルタに見えないカードとして当てはまっただけのものと、手順 [action] が扱えるかの見極めが中身を読む
     * もの（[handlingReadsContent]：特殊召喚・セットするのは、本物がモンスター・魔法か罠のときだけ）。動かす前の場所で
     * 求める（相手の手札から出したカードは、出した先では種類が分かってしまう：[seenKind]）。
     * 見極めの分を見ていなかったので、決定 D1 で見ずに選んだカードが魔法なら何もしないのに、「相手の手札1枚を相手の場に
     * 特殊召喚し、（6 − 場のモンスターの数）枚ドロー」がデッキ5枚で一覧に出て、6枚引いて負けた（レビュー b7 第10回の R10-2）。
     */
    private fun maybeOf(picked: List<CardInstance>, scope: CardScope?, source: CardInstance?, action: Action? = null): Set<CardInstance> {
        if (scope == null || picked.none { unknownCard(it) }) return emptySet()
        val handling = action != null && handlingReadsContent(action)
        val set = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        picked.filter {
            unknownCard(it) && (handling || !readingBlind(BlindRead.ABSENT) { matchesAll(it, scope.filters, source) })
        }.forEach { set += it }
        return set
    }

    /**
     * 手順 [action] が、取ったカードを扱えるかをカードの中身で決めるか（処理するときの見極め [resolveTargets] の `usable`、
     * [placeIntoSpellTrapZone]）。特殊召喚はモンスターで、出せない決まりの無いものだけ（[canBeSpecialSummoned]）、
     * セットする・表で置くのは魔法・罠だけ。見積もりは中身の分からないカードを扱えるものとして見る（[BlindRead.TARGET]）。
     */
    private fun handlingReadsContent(action: Action): Boolean =
        action is SpecialSummonAction || action is SetSpellTrapAction || action is PlaceSpellTrapAction

    /** 見積もりで、手順が [cards] を扱った。「直前に扱ったカード」にし、当てはまったか分からないもの（[maybe]）を覚える。 */
    private fun estimatedAffected(cards: List<CardInstance>, maybe: Set<CardInstance> = emptySet()) {
        lastAffected = cards
        maybeAffected = maybe
        if (maybe.isNotEmpty()) maybeMoved = maybeMoved + maybe
    }

    /**
     * この見積もりの道で、手順が中身を読むフィルタに見えないカードとして当てはまっただけで動かしたカード（[maybeOf] の
     * 和。[whatIf] が戻す）。本物が当てはまらなければ、その手順はそのカードを動かさない。後の数（[CountValue]・
     * [CounterValue]）は、少ない側（[AmountWorld.FEWEST]）ではこれを数えない：数えていたので、「相手の手札のモンスター
     * 1体を相手の場に特殊召喚し、（6 − 場のモンスターの数）枚ドロー」が、出したカードを確かにモンスターとして数えて
     * デッキ5枚で一覧に出て、相手がモンスターを持っていないと6枚引いて負けた（レビュー b6 第9回の F9-9）。
     */
    private var maybeMoved: Set<CardInstance> = emptySet()

    /** 数として読む候補 [cards] から、少ない側では [maybeMoved] を外す。入っていれば、数は中身の分からないカードで変わる。 */
    private fun withoutMaybeMoved(cards: List<CardInstance>): List<CardInstance> {
        if (maybeMoved.isEmpty() || cards.none { it in maybeMoved }) return cards
        amountDependsOnUnknown()
        return if (amountWorld == AmountWorld.FEWEST) cards.filter { it !in maybeMoved } else cards
    }

    /** 「直前に扱った数」（[AffectedCountValue]）。少ない側では、当てはまったか分からないものを数えない。 */
    private fun affectedCount(): Int {
        if (maybeAffected.isEmpty()) return lastAffected.size
        val maybe = lastAffected.count { it in maybeAffected }
        if (maybe > 0) amountDependsOnUnknown()
        return if (amountWorld == AmountWorld.FEWEST) lastAffected.size - maybe else lastAffected.size
    }

    /** 中身の分からないカード（見えないカード・身代わり）か。見積もりは、これを中身で選ばない（[estimateOrder]）。 */
    private fun unknownCard(inst: CardInstance): Boolean = isStandIn(inst) || isBlind(inst)

    /**
     * [inst] の種類として読んでよいもの。中身の読めるカードは書いてある種類。中身の分からないカード（[unknownAnswer]）は、
     * いまモンスターゾーンにあればモンスター（そこにあるのはモンスターだけ：見積もりが出した見えないカードも、本当に
     * 出たならモンスター）、ほかは分からない（null）。いまの場所で決めるが、書いてある種類は読まない：読んでいたので、
     * 見積もりが相手の手札から出したカードの本当の種類が数・表示形式の変更に出て、相手の手札が分かった（F8-1 a）。
     */
    private fun seenKind(inst: CardInstance): CardKind? = when {
        unknownAnswer(inst) == null -> inst.card.kind
        !isStandIn(inst) && locate(inst)?.zone == ZoneType.MONSTER_ZONE -> CardKind.MONSTER
        else -> null
    }

    /** モンスターのレベルの上限（カードの検査 [validateCard] と同じ 1〜12）。 */
    private val MAX_MONSTER_LEVEL = 12

    /**
     * 数として読むレベル（[LevelValue]）。中身の分からないカードは、数を読む側（[AmountWorld]）のとおり：見えないカードは
     * ありうるいちばん高いレベル（12）といちばん低いもの（0：魔法・罠かもしれない）、身代わりは自分のデッキのカードの
     * いちばん高いレベルと低いもの（[Knowledge.deckHighest]・[Knowledge.deckLowest]）。
     */
    private fun levelForValue(inst: CardInstance): Int {
        val most = amountWorld == AmountWorld.MOST
        return when {
            isStandIn(inst) -> {
                amountDependsOnUnknown()
                if (most) knowledge?.deckHighest ?: MAX_MONSTER_LEVEL else knowledge?.deckLowest ?: 0
            }
            isBlind(inst) && blindRead != BlindRead.EVENT -> {
                amountDependsOnUnknown()
                if (most) MAX_MONSTER_LEVEL else 0
            }
            else -> levelOf(inst)
        }
    }

    // -----------------------------------------------------------------------
    // 見積もりの手間の上限（決まり B）
    //
    // 見積もりは、分かれ道（ランダムな取り方・プレイヤーの選び方・「1つ選ぶ」場合分け・「カードを発動する」で発動させる
    // カードの効果・儀式召喚で出すモンスター・見せるカード）ごとに、それぞれを「もしも」の写し（[whatIf]）で最後まで
    // 見る。分かれ道ごとに数を抑えても、続けば掛け算になる：12通りのランダムな取り方が4つ続くと 12^4 通りで、1度の
    // isActivatable に3〜4秒かかった（レビュー b5 の F7-3）。光るカードは画面を描き直すたびに全部のカードを見積もる。
    //
    // 決まり：1つの見積もり（[estimateScope]：発動の確かめ [gate] 1回、その中の入れ子の確かめも全部）が開いてよい写しは、
    // 合わせて [MAX_ESTIMATE_COPIES] 枚まで。写しを開くところは、開く前に [takeCopies] で取っておく。分かれ道は、全部の
    // 道の分を先に取る。取れなければ写しを開かず、決まった1つの道だけを見る（[branches]）：ランダムな取り方なら
    // いちばん悪そうな取り方（[worstRandomPick]。自分のデッキから取るカードは身代わり）、プレイヤーが選ぶなら見積もりの
    // 順の最初の1つ、入れ子の確かめ（「カードを発動する」の候補）は「発動できない」。どれも、発動を出しすぎない側。
    // 「全部の道で通る」ことを求める分かれ道に決まった1つの道が無ければ（見えないカードで分からない場合分けなど）、
    // 最後まで処理できるとは言わない（[branches]：レビュー b6 の F8-6）。
    // 開いた写しの数は [whatIfCopies] で数える（テストが読む。時間で測るテストは、混んだ機械で落ちた：F6-6）。
    //
    // 1つの見積もりの上限だけでは、光るカードの一覧のような問い合わせ（カードごと・効果ごとに見積もる）の手間は、
    // カードの数×効果の数×上限まで増えた：墓地に30枚・3つずつの効果で、1回の activatableCards が 10,800 枚の写しを
    // 開いた（レビュー b6 の F8-4）。いちばん外側の問い合わせ（[knownTo]）は、尋ねた人の盤面で見積もりうる数
    // （[estimatesOf]）で [MAX_QUERY_COPIES] を割った分を、1つの見積もりの上限にする（[Knowledge.estimateCopies]。
    // [MAX_ESTIMATE_COPIES] より多くはしない）。割り当ては尋ねた人の盤面だけで決まり、ほかのカードの重さでは変わらない
    // ので、一覧と1枚ずつの問い合わせ（isActivatable）と断る理由の文は同じ答えになる。
    // -----------------------------------------------------------------------

    /** いま開いている「もしも」の写しの深さ（[whatIf]）。0 なら本物の盤面。 */
    private var whatIfDepth = 0

    /** これまでに開いた「もしも」の写しの数（[whatIf]）。テストが、見積もりの手間の上限を確かめるのに読む。 */
    internal var whatIfCopies: Long = 0L
        private set

    /** いま見積もりの中か（[estimateScope]）。 */
    private var inEstimate = false

    /** いまの見積もりで、まだ開いてよい写しの数。 */
    private var copiesLeft = 0

    /**
     * 1つの見積もりとして [block] を動かす。中の写しは、いまの問い合わせの1つの見積もりの上限（[Knowledge.estimateCopies]。
     * 問い合わせの外なら [MAX_ESTIMATE_COPIES]）まで。入れ子なら外の見積もりの残りを使う。
     *
     * 1度目は、数を多い側で読み（[AmountWorld.MOST]）、自分のデッキから抜けるどれか分からないカードは決まった順の分として
     * 見る（[DeckRemovals.FIXED]）。通ったら（[passed]）、答えがそれで変わりえたときだけ見直す（それぞれ同じ写しの上限で、
     * 合わせて3回まで：[MAX_ESTIMATE_RUNS]）：抜けたあとのデッキを読んだなら、抜けるカードの組み合わせを1つずつ確かめて
     * （[DeckRemovals.EACH]）、数が中身の分からないカードで変わったなら、少ない側（[AmountWorld.FEWEST]）でも見る。
     * 見直しは、答えがその読み方で変わりうるときだけ（ほとんどの見積もりは1度で終わる）。
     */
    private inline fun <R> estimateScope(passed: (R) -> Boolean = { false }, block: () -> R): R {
        if (inEstimate) return block()
        inEstimate = true
        val copies = knowledge?.estimateCopies ?: MAX_ESTIMATE_COPIES
        amountWorldMattered = false
        deckRemovalMattered = false
        try {
            amountWorld = AmountWorld.MOST
            deckRemovals = DeckRemovals.FIXED
            copiesLeft = copies
            var result = block()
            if (!passed(result)) return result
            if (deckRemovalMattered) {
                deckRemovals = DeckRemovals.EACH
                copiesLeft = copies
                result = block()
                if (!passed(result)) return result
            }
            if (!amountWorldMattered) return result
            amountWorld = AmountWorld.FEWEST
            deckRemovalMattered = false
            copiesLeft = copies
            result = block()
            // 少ない側で初めて、抜けたあとのデッキを読んだ：抜けるカードの組み合わせごとにも確かめる。
            if (deckRemovals == DeckRemovals.FIXED && deckRemovalMattered && passed(result)) {
                deckRemovals = DeckRemovals.EACH
                copiesLeft = copies
                result = block()
            }
            return result
        } finally {
            inEstimate = false
            amountWorld = AmountWorld.MOST
            deckRemovals = DeckRemovals.FIXED
            amountWorldMattered = false
            deckRemovalMattered = false
        }
    }

    /**
     * [player] の盤面で、読むだけの問い合わせが見積もりうる数：手札・場・墓地・除外ゾーンのカードの、いまの場所で発動できる
     * 効果の数（与えられた効果も）と、カードの発動（魔法・罠）の数。
     */
    private fun estimatesOf(player: PlayerState): Int {
        var n = 0
        fun count(card: CardInstance?, zone: ZoneType) {
            val effect = card?.let { effectOf(it) } ?: return
            for (index in effect.clauses.indices) {
                if (zoneIsIn(zone, effectiveLocations(effect, index)) || (zone == ZoneType.HAND && card.card.kind == CardKind.SPELL)) n++
            }
            if (card.card.kind != CardKind.MONSTER && effect.supportsCardActivation()) n++
        }
        player.hand.forEach { count(it, ZoneType.HAND) }
        player.monsterZones.forEach { count(it, ZoneType.MONSTER_ZONE) }
        player.spellTrapZones.forEach { count(it, ZoneType.SPELL_TRAP_ZONE) }
        player.graveyard.forEach { count(it, ZoneType.GRAVEYARD) }
        player.banished.forEach { count(it, ZoneType.BANISHED) }
        return n
    }

    /** [player] が尋ねる問い合わせの、1つの見積もりの写しの上限（[MAX_QUERY_COPIES] を見積もりうる数で割った分）。 */
    private fun estimateCopiesFor(player: PlayerState): Int =
        (MAX_QUERY_COPIES / estimatesOf(player).coerceAtLeast(1)).coerceIn(MIN_ESTIMATE_COPIES, MAX_ESTIMATE_COPIES)

    /**
     * 写しを [n] 枚開いてよければ、その分を取って true。上限に届いていれば false（呼んだ側は写しを開かない）。上限は2つ：
     * いまの見積もりの分（[copiesLeft]）と、いちばん外側の問い合わせ全体の分（[Knowledge.queryCopiesLeft]）。全体の分は、
     * 問い合わせの中の見積もりの全部が分け合う：1つの見積もりの分は尋ねた人の盤面で割るが、見直し（[estimateScope]）と、
     * ターン終了の確かめが見積もる相手の【強制】の効果（[endTurnCheck]）はその外だったので、相手の墓地に重い効果のカードが
     * 40枚あると、1回の endTurnCheck が 4,217 枚の写しを開いた（レビュー b6 第9回の F9-2）。
     */
    private fun takeCopies(n: Int): Boolean {
        if (!inEstimate) return true
        if (n > copiesAvailable()) return false
        copiesLeft -= n
        knowledge?.let { it.queryCopiesLeft -= n }
        return true
    }

    /** いま開いてよい写しの数（[takeCopies] の2つの上限の小さい方）。 */
    private fun copiesAvailable(): Int = minOf(copiesLeft, knowledge?.queryCopiesLeft ?: Int.MAX_VALUE)

    /**
     * 見積もりの分かれ道 [options] を、それぞれ「もしも」の写しで見る。[all] なら全部、そうでなければどれか1つで [run] が
     * 通ればよい。道が1つなら写しは要らない。どれも、分かれ道が見積もりの最後（続きは [run] の中）であるところで使う。
     *
     * 写しの上限に届いていれば（決まり B）、写しを開かずに1つの道だけを見る。どれか1つでよい分かれ道（プレイヤーが選ぶ）は
     * 最初の道（通れば、プレイヤーはそれを選べる）。全部で通ることを求める分かれ道は、決まった道 [fallback]（ランダムな
     * 取り方の [worstRandomPick]）があるときだけそれを見て、無ければ最後まで処理できないとする。最初の道を見ていたので、
     * 見えないカードで分からない場合分け（「相手の手札にモンスターがいれば100回復、いなければ2枚ドロー」）が、
     * 写しを使い切った後では当てはまる側だけで一覧に出て、2枚ドローでデッキが尽きた（レビュー b6 の F8-6）。
     */
    private fun <T> branches(options: List<T>, all: Boolean, fallback: T? = null, run: (T) -> Boolean): Boolean {
        if (options.isEmpty()) return all
        if (options.size == 1) return run(options[0])
        if (!takeCopies(options.size)) {
            if (!all) return run(options[0])
            return if (fallback != null) run(fallback) else false
        }
        return if (all) options.all { whatIf { run(it) } } else options.any { whatIf { run(it) } }
    }

    // -----------------------------------------------------------------------
    // 見積もりの身代わり
    //
    // 自分のデッキの上から取るカード（ドロー・デッキの上から墓地へ送る・そのコスト）と、手間の上限（決まり B）で1つずつ
    // 確かめられなかったランダムな取り方で自分のデッキから取るカードは、どれになるか分からない。着いた先では「分からない
    // カード」の身代わり（[standInFor]）にする。身代わりは1枚のカードとして数えるが、中身を読むフィルタ（種類も）には
    // 当てはまらず、特殊召喚・セット・発動もできず、レベルはデッキでいちばん高いものとして読む（14.2 の 1）。
    // -----------------------------------------------------------------------

    /** 身代わりの中身。名前も効果も無い（[isStandIn]）。 */
    private val STAND_IN = CardDef(id = "\u0000stand-in", name = "", kind = CardKind.SPELL, level = 0)

    /** 見積もりの「もしも」の盤面に置いた、何のカードか分からない身代わりか。 */
    private fun isStandIn(inst: CardInstance): Boolean = inst.card === STAND_IN

    private var standInCount = 0L

    /**
     * 見積もりの盤面で、[card] を同じ場所の身代わりに替え、身代わりを返す。替えたカードは盤面から消える（「もしも」が
     * 終われば戻る）。持ち主は同じ。
     */
    private fun standInFor(card: CardInstance): CardInstance {
        // 覚えた場所（[locate]）は、同じ動かし方の中で前のカードが動くとずれるので、いまの場所を求める。
        val loc = state.locationOf(card) ?: return card
        val stand = CardInstance("\u0000stand-in-${++standInCount}", STAND_IN)
        stand.ownerIndex = if (card.ownerIndex in state.players.indices) card.ownerIndex else loc.player.index
        // デッキのカードを身代わりにすると、そのデッキに何が残っているかは分からない（[ownDeckRemoval]）。
        if (loc.zone == ZoneType.DECK) uncertainDecks = uncertainDecks + loc.player
        when (loc.zone) {
            ZoneType.MONSTER_ZONE -> loc.player.monsterZones[loc.index] = stand
            ZoneType.SPELL_TRAP_ZONE -> loc.player.spellTrapZones[loc.index] = stand
            ZoneType.HAND -> loc.player.hand[loc.index] = stand
            ZoneType.DECK -> loc.player.deck[loc.index] = stand
            ZoneType.GRAVEYARD -> loc.player.graveyard[loc.index] = stand
            ZoneType.BANISHED -> loc.player.banished[loc.index] = stand
            ZoneType.FIELD -> return card
        }
        forgetQueryMemo()
        return stand
    }

    /** デッキ（並びの分からない場所）にあるか。 */
    private fun inDeck(card: CardInstance): Boolean = locate(card)?.zone == ZoneType.DECK

    /**
     * ランダムな取り方を1つずつ確かめられないとき（取り方が [MAX_RANDOM_OUTCOMES] より多い、写しの上限：決まり B）に、
     * いちばん悪そうな取り方（[worstRandomPick]）で身代わりにして動かすカード：自分のデッキのカード（どれになるかを
     * 確かめていない）。見えないカードは見えないカードのまま動かす。
     */
    private fun pickedBlindly(card: CardInstance): Boolean = inDeck(card) && !isBlind(card)

    /**
     * 見積もりでカードを選ぶ順。中身の分からないカード（[unknownCard]）とデッキのカードは、並び（デッキの上から）や
     * 中身ではなく、決まった順（[FIXED_ORDER]）で後ろに並べる。ほかのカードは今の並びのまま（自分の手札・場・墓地は、発動する
     * 人が見て選べる）。
     */
    private fun estimateOrder(pool: List<CardInstance>, controller: PlayerState): List<CardInstance> {
        fun known(card: CardInstance) = !unknownCard(card) && !inDeck(card)
        if (pool.all { known(it) }) return pool
        val (known, rest) = pool.partition { known(it) }
        return known + rest.sortedWith(FIXED_ORDER)
    }

    /**
     * 並びを読まずにカードを選ぶ、決まった順：中身の分かるカード（自分のデッキ）はカードの中身（[contentKey]）の順、中身の
     * 分からないカード（見えないカード・身代わり）はその後ろで、いる場所（プレイヤー・領域・何枚目か：見えている）の順。
     * 同じ種類どうしは入れ替えても答えが変わらないので、uid（でたらめな文字列）で並べる。分からないカードを uid で
     * 並べると、見えないカードを別のカードに替えたとき（uid も替わる）に、場所や乗っているカウンターの違う見えない
     * カードのどれを取るかが変わり、答えが変わりうる（決まり K の3つ目）。uid だけで並べると、自分のデッキのどの
     * カードを取るかが uid で決まり、同じ種（シード）の対戦でも一覧が変わった（生成カードの対戦が再現しなかった）。
     */
    private val FIXED_ORDER: Comparator<CardInstance> = compareBy<CardInstance>(
        { if (unknownCard(it)) 1 else 0 },
        { if (unknownCard(it)) "" else contentKey(it.card) },
        { if (unknownCard(it)) placeOrder(it) else 0L },
        { it.uid }
    )

    private val contentKeys = java.util.IdentityHashMap<CardDef, String>()

    /**
     * カードの中身だけで決まる並びの鍵（名前・種類・レベル・効果…。id・イラスト・説明文は入れない）。カードの id は
     * ライブラリごとにでたらめな文字列なので、id で並べると、同じ中身のデッキでも見積もりが取るカード（決まった順の
     * 1枚・選ぶカードの1つ目）がライブラリごとに変わり、光り方が変わった（レビュー b6 の F8-2：生成カードの対戦が再現
     * しなかった）。
     */
    private fun contentKey(def: CardDef): String = contentKeys.getOrPut(def) {
        def.copy(id = "", imagePath = null, flavor = "", textOverride = null).toString()
    }

    /** カードの、誰にでも見えている状態（中身ではないもの）。同じなら、中身の分からないカードどうしは入れ替えられる。 */
    private fun publicState(card: CardInstance): List<Any?> = listOf(
        card.faceDown, card.position, card.counters.toSortedMap(), card.turnProtections.toSet(), card.atkMod, card.defMod,
        card.attackLockedThisTurn, card.summonedByUid, card.setOnTurn, card.summonedOnTurn, card.placedFaceUpOnTurn,
        card.revealedUntilTurn, card.hasAttacked, card.positionChangedThisTurn
    )

    /** 盤面のどこにあるかの順（プレイヤー・領域・何枚目か）。どこにも無ければ最後。 */
    private fun placeOrder(card: CardInstance): Long {
        val loc = locate(card) ?: return Long.MAX_VALUE
        return (loc.player.index * 16L + loc.zone.ordinal) * 1_000_000L + loc.index
    }

    /**
     * 見積もりの盤面で [card] を [to] へ動かす（[relocate]）。[blind] なら（自分のデッキのどれになるか分からないカード）、
     * 身代わりにしてから動かす。見えないカードは、そのまま動かしても見えないカードのまま（[Knowledge]）。動いた出来事は、
     * このターンの出来事に足す（[estimateEvents]）。動かしたカード（身代わりなら身代わり）を返す。
     */
    private fun estimateMoveCard(
        card: CardInstance,
        to: MoveDestination,
        controller: PlayerState,
        blind: Boolean = false,
        source: CardInstance? = null
    ): CardInstance {
        val moving = if (blind) standInFor(card) else card
        estimateEvents(relocate(moving, to), controller, source)
        return moving
    }

    /**
     * 見積もりの盤面で起きた出来事を、このターンの出来事（[GameState.eventsThisTurn]）に足す。後の手順・場合分けの
     * 「〜したターン」の【条件】が読む（効果の処理では [emitEach] が足す）。原因は、その効果（[runClause] と同じ）。
     * 「もしも」を出ると消える（[whatIf]）。
     */
    private fun estimateEvents(events: List<GameEvent>, controller: PlayerState, source: CardInstance?) {
        if (events.isEmpty()) return
        state.eventsThisTurn += events.map {
            if (it.cause != EventCause.UNKNOWN) it
            else it.copy(cause = EventCause.EFFECT, causePlayer = controller.index, sourceCard = it.sourceCard ?: source)
        }
    }

    /**
     * 見積もりで、[player] のデッキの上から1枚を手札に加える（[takeTopToHand]）。デッキの並びは誰にも見えないので、
     * デッキから抜けるのは [victim]（null なら決まった順：[FIXED_ORDER] の1枚）。自分のデッキなら、どれを引くか分からないので
     * 身代わりにする（14.2 の 1。どのカードが抜けたかは [ownDeckRemoval] が見る）。相手のデッキのカードは見えないカード
     * なので、そのまま引く（見えないカードのまま）。引いたカードを返す。
     */
    private fun estimateDrawOne(player: PlayerState, victim: CardInstance? = null): CardInstance? {
        val card = victim ?: player.deck.minWithOrNull(FIXED_ORDER) ?: return null
        val drawn = if (isBlind(card)) card else standInFor(card)
        player.deck.remove(drawn)
        player.deck.add(0, drawn)
        return takeTopToHand(player)
    }

    /** 見積もりで、[player] のデッキから [n] 枚を引く（[picked] があればそのカード、無ければ決まった順）。引いた出来事も足す。 */
    private fun estimateDraw(player: PlayerState, n: Int, picked: List<CardInstance>?, controller: PlayerState, source: CardInstance?) {
        val drawn = if (picked == null) (0 until n).mapNotNull { estimateDrawOne(player) } else picked.mapNotNull { estimateDrawOne(player, it) }
        estimateEvents(listOf(GameEvent(GameEventType.CARD_DRAWN, player.index, amount = n, cards = drawn)), controller, source)
    }

    /** 見積もりで、[player] のデッキの上から [n] 枚を墓地へ送る（[picked] があればそのカード、無ければ決まった順）。 */
    private fun estimateMill(player: PlayerState, n: Int, controller: PlayerState, source: CardInstance?, picked: List<CardInstance>? = null) {
        (picked ?: player.deck.sortedWith(FIXED_ORDER).take(n)).forEach {
            estimateMoveCard(it, MoveDestination.GRAVEYARD, controller, blind = !isBlind(it), source = source)
        }
    }

    // -----------------------------------------------------------------------
    // 自分のデッキから、どれか分からないカードが抜けたあと（レビュー b6 第8回の F8-2）
    //
    // ドロー・デッキの上から送る・そのコストで自分のデッキから抜けるカードは、どれか分からない（並びは誰にも見えない）。
    // 抜けたカードは身代わり（[standInFor]）になるが、デッキに残るカードは、どれが抜けたかで変わる。それまでは決まった
    // 1枚（カードの id の順）が抜けたものとして見ていたので、後でデッキを読む手順（デッキのモンスターの数・デッキから
    // ランダムに1枚）が、そのカードが残っている場合を見ずに一覧に出し、デッキが尽きた。カードの id はライブラリごとに
    // でたらめなので、同じ盤面でも光り方が変わり、生成カードの対戦が再現しなかった。
    //
    // 決まり：見積もりは、まず決まった順の分が抜けたものとして続きを見る（[DeckRemovals.FIXED]：写しは使わない）。続きが
    // そのデッキの中身を読まなければ（[uncertainDeckReads]）、どれが抜けても答えは同じ。読んだなら、見積もりをもう1度
    // （[estimateScope]）、抜けるカードの組み合わせ（違うカードごと：[randomOutcomes]）を1つずつ確かめて見る
    // （[DeckRemovals.EACH]）。どれでも通るときだけ通す。確かめきれなければ（組み合わせが写しの残りより多い）、最後まで
    // 処理できるとは言わない。
    // -----------------------------------------------------------------------

    /** 自分のデッキから抜けるどれか分からないカードの見方。[FIXED] は決まった順の分、[EACH] は組み合わせごと。 */
    private enum class DeckRemovals { FIXED, EACH }

    private var deckRemovals = DeckRemovals.FIXED

    /** いまの見積もりで、どれか分からないカードが抜けたあとのデッキを読んだ（組み合わせごとに見直す）か。 */
    private var deckRemovalMattered = false

    /** 見積もりの盤面で、どれか分からないカードが抜けた（身代わりになった）デッキの持ち主。「もしも」を出ると戻る。 */
    private var uncertainDecks: Set<PlayerState> = emptySet()

    /** [uncertainDecks] のデッキの中身を、見積もりが読んだ回数（[candidates]）。 */
    private var uncertainDeckReads = 0L

    /** [player] のデッキの中身を、いまの問い合わせを尋ねた人が知っているか（自分のデッキ。並びは知らない）。 */
    private fun knowsDeckContent(player: PlayerState): Boolean = player.deck.none { isBlind(it) }

    /**
     * 自分のデッキ [pool] から、どれか分からない [count] 枚が抜ける手順を見積もる。[take] は抜く（null なら決まった順の分、
     * そうでなければそのカード）。続き [rest] がそのデッキの中身を読んだら、抜けるカードの組み合わせごとに確かめる。
     */
    private fun ownDeckRemoval(
        pool: List<CardInstance>,
        count: Int,
        controller: PlayerState,
        source: CardInstance?,
        take: (List<CardInstance>?) -> Unit,
        rest: () -> Boolean
    ): Boolean {
        val reads = uncertainDeckReads
        // 組み合わせごとに見直せるのは、1つの効果の道の上で最初の取り方だけ：「カードを発動する」で発動させたカードの中の
        // 取り方、ほかの取り方の続きの中の取り方、組み合わせが [MAX_DECK_REMOVAL_WAYS] より多い取り方は見直さない（続きが重いと、
        // 組み合わせが掛け算で増えて、1つの問い合わせが数百 ms になった：生成カードの対戦、デッキから送るコストのあとに
        // デッキのカードを読む効果）。見直せない取り方のあとでデッキを読んだなら、確かめきれないので通さない。
        val eachPossible = removalDepth == 0 && nestedEstimateDepth == 0 && activateByEffectChecks.isEmpty() &&
            randomOutcomes(pool, count, controller, source, limit = MAX_DECK_REMOVAL_WAYS) != null
        fun afterRemoval(): Boolean {
            removalDepth++
            try {
                return rest()
            } finally {
                removalDepth--
            }
        }
        if (deckRemovals == DeckRemovals.FIXED || !eachPossible) {
            take(null)
            val ok = afterRemoval()
            if (uncertainDeckReads == reads) return ok
            if (!eachPossible) return false
            // 読んだ：組み合わせごとに見直す（[estimateScope]）。
            deckRemovalMattered = true
            return ok
        }
        // 組み合わせごと：決まった順の分で見て、デッキを読まなければそれで決まる。読んだなら、組み合わせを1つずつ。
        if (!takeCopies(1)) {
            take(null)
            return afterRemoval() && uncertainDeckReads == reads
        }
        var read = false
        val first = whatIf {
            take(null)
            afterRemoval().also { read = uncertainDeckReads != reads }
        }
        if (!first || !read) return first
        val outcomes = randomOutcomes(pool, count, controller, source, limit = minOf(copiesAvailable(), MAX_DECK_REMOVAL_WAYS)) ?: return false
        return branches(outcomes, all = true) { picked -> take(picked); afterRemoval() }
    }

    /** いま [ownDeckRemoval] の続きの中にいる深さ。続きの中の取り方は組み合わせごとには見直さない。 */
    private var removalDepth = 0

    /**
     * 決まった道（決まり B：ランダムな取り方を確かめきれず、いちばん悪そうな取り方 [worst] を身代わりで見る）を見る。
     * 自分のデッキのカードを身代わりで取ったなら、続きがそのデッキの中身を読むと、どれが抜けたかで答えが変わりうるので、
     * 最後まで処理できるとは言わない。
     */
    private fun blindly(worst: List<CardInstance>, apply: () -> Boolean, rest: () -> Boolean): Boolean {
        val fromDeck = worst.any { pickedBlindly(it) }
        val reads = uncertainDeckReads
        val ok = apply() && rest()
        if (!fromDeck || uncertainDeckReads == reads) return ok
        // 決まった順の分で見ている間は、見直しを頼む（[estimateScope]）。組み合わせごとに見ているときは、確かめきれない。
        if (deckRemovals == DeckRemovals.FIXED) {
            deckRemovalMattered = true
            return ok
        }
        return false
    }

    /** コスト [costs] を払い、[units] を順に処理したら、最後まで処理できるか（「もしも」の盤面で見る）。 */
    private fun estimateResolution(
        costs: List<Cost>,
        units: List<EstimateUnit>,
        controller: PlayerState,
        source: CardInstance?,
        /** この効果で特殊召喚する対象指定。払う量が出すモンスターで決まるコストなら、払うときと同じく先に選ぶ。 */
        summonScope: CardScope? = null
    ): Boolean = estimating {
        // 払うコストが無く、手順が1つだけの効果（多くのカード）は、動かさずに確かめるだけでよい。
        val single = units.singleOrNull()?.takeIf { costs.isEmpty() && !it.skippable && it.clause.branches.isEmpty() }?.clause
        val only = single?.actions?.singleOrNull()
        if (single != null && only != null && only !is ActivateCardAction && only !is MaterialSummonAction) {
            if (optionalPositions(1, single.optionalSteps, single.linkedSteps).isNotEmpty()) return@estimating true
            return@estimating estimateStep(only, 0, controller, source, move = false) != null
        }
        // 写しの上限（決まり B）に届いていれば（入れ子の確かめ）、最後まで処理できるとは言わない。
        if (!takeCopies(1)) return@estimating false
        whatIf {
            val wanted = if (costs.isEmpty()) emptySet() else wantedByEffect(units, controller, source)
            fun pay(reserved: CardInstance?) =
                simulateCosts(costs, controller, source, listOfNotNull(reserved), wanted = wanted) {
                    estimateUnits(units, 0, controller, source) { true }
                }
            // 払う量が出すモンスターで決まるなら、払うとき（[payCostsShown]）と同じく、先にそのモンスターを選んで取っておく：
            // どのコストにも使わず（デッキの上から取るコストも飛ばす）、効果はそのモンスターを出す（[summonReserve]）。
            // 選ぶのはプレイヤーなので、払える候補のどれか1つ（[MAX_ESTIMATED_CHOICES] まで）で通ればよい。取っておかずに
            // 見積もると、デッキの上から取るコストが決まった順（uid）で出すモンスターを取ってしまい、カードの uid しだいで
            // 一覧に出たり出なかったりした（K-2 を直すときに見つけた）。
            // 外で選んでおいたモンスター（払っている最中・処理する前の誘発の見積もり）を、この見積もりの手順が出さないように、
            // 見積もりの間は預かる。
            val outerReserve = summonReserve
            summonReserve = null
            try {
                if (summonScope == null || !needsSummonTarget(costs)) return@whatIf pay(levelContext)
                val targets = estimateOrder(affordableSummons(costs, controller, source, summonScope), controller).take(MAX_ESTIMATED_CHOICES)
                branches(targets, all = false) { target ->
                    summonReserve = target
                    pay(target)
                }
            } finally {
                summonReserve = outerReserve
            }
        }
    }

    /**
     * 効果 [units] の手順が対象にできるカード（払う前の盤面で）。コストの見積もりでは、選べるならこれを取らない：払うとき、
     * 特殊召喚するモンスターを先に選び（[payCostsShown]）、プレイヤーも、これから使うカードをコストにはしない。
     */
    private fun wantedByEffect(units: List<EstimateUnit>, controller: PlayerState, source: CardInstance?): Set<CardInstance> {
        val wanted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        fun scan(actions: List<Action>) = actions.forEach { action ->
            val scopes = if (action is MaterialSummonAction) listOf(action.summon, action.material) else listOfNotNull(scopeOf(action))
            scopes.filter { !it.selfOnly && it.triggerCard == null }.forEach { wanted += candidates(it, controller, source) }
        }
        units.forEach { unit -> scan(unit.clause.actions); unit.clause.branches.forEach { scan(it.actions) } }
        return wanted
    }

    /** [units] の [from] 番目から順に処理し、済んだら [then]（後に続く分）を見る。 */
    private fun estimateUnits(
        units: List<EstimateUnit>,
        from: Int,
        controller: PlayerState,
        source: CardInstance?,
        then: () -> Boolean
    ): Boolean {
        if (from == units.size) return then()
        val unit = units[from]
        val next = { estimateUnits(units, from + 1, controller, source, then) }
        if (!unit.skippable) return estimateClause(unit.clause, controller, source, next)
        fun runUnit(): Boolean {
            if (unit.costs.isEmpty()) return estimateClause(unit.clause, controller, source, next)
            // 払えなければ飛ばす（[runOnActivationClauses]）。払えるかを確かめる写しを開けなければ、確かめずに払って
            // 見る（払えなければ、最後まで処理できないことになる：発動を出しすぎない側）。
            if (takeCopies(1) && !whatIf { simulateCosts(unit.costs, controller, source, emptyList()) }) return next()
            return simulateCosts(unit.costs, controller, source, emptyList()) { estimateClause(unit.clause, controller, source, next) }
        }
        // 【条件】が見えないカードで分からなければ、処理する場合と飛ばす場合のどちらでも通ることを求める（[estimateBranches]）。
        return when (conditionHolds(unit.conditions, controller, source)) {
            Holds.SURE -> runUnit()
            Holds.NO -> next()
            Holds.MAYBE -> branches(listOf(true, false), all = true) { runs -> if (runs) runUnit() else next() }
        }
    }

    /** 1つの効果：手順を順に、それから場合分け（[runClauseInner] と同じ順）。 */
    private fun estimateClause(
        clause: EffectClause,
        controller: PlayerState,
        source: CardInstance?,
        then: () -> Boolean
    ): Boolean {
        // 「直前の処理で扱ったカード」は、効果ごとに数え直す（[runClauseInner] と同じ。いつも「もしも」の盤面の中）。
        estimatedAffected(emptyList())
        return estimateSteps(
            clause.actions, optionalPositions(clause.actions.size, clause.optionalSteps, clause.linkedSteps), 0, controller, source
        ) { estimateBranches(clause, controller, source, then) }
    }

    /** 「〜することができる」と書かれた手順の番号。見積もりでは、しないものとして見る（足りなくても発動できる）。 */
    private fun optionalPositions(size: Int, optionalSteps: List<Int>, linkedSteps: List<Int>): Set<Int> =
        stepUnits(size, optionalSteps, linkedSteps).filter { it.optional }.flatMap { it.indices }.toSet()

    /**
     * 場合分けを、処理するとおりに見る（[runClauseInner]）：前の手順を済ませた盤面で当てはまるものを選び、「最初に当てはまる
     * もの」はその1つ、「当てはまるものを全て」は全部を順に、「1つ選ぶ」は最後まで処理できるものが1つあればよい。
     * どれも当てはまらなければ、何もせずに終わる効果なので発動できない。
     *
     * 見えないカードを読む【条件】は、見積もりでは満たすかどうか分からないことがある（[conditionHolds]：MAYBE）。処理する
     * ときは本物で決まるので、ランダムな取り方と同じく、どちらになっても最後まで処理できることを求める：「最初に
     * 当てはまるもの」は、分からない場合ごとに「それになる」と、最後に「必ず当てはまる最初のもの」（無ければ発動できない）。
     * 「全て」は、分からないものも全部と、必ず当てはまるものだけ、の両方。「1つ選ぶ」は、必ず当てはまるものから選ぶ。
     * 分からない場合を当てはまらないとだけ見ると、「相手の手札にモンスターがいれば2枚ドロー、いなければ100回復」が、
     * 2枚ドローでデッキが尽きる場合を見ずに一覧に出た。
     */
    private fun estimateBranches(
        clause: EffectClause,
        controller: PlayerState,
        source: CardInstance?,
        then: () -> Boolean
    ): Boolean {
        if (clause.branches.isEmpty()) return then()
        val judged = clause.branches.filter { it.actions.isNotEmpty() }
            .map { it to conditionHolds(it.conditions, controller, source) }
            .filter { it.second != Holds.NO }
        val sure = judged.filter { it.second == Holds.SURE }.map { it.first }
        fun run(branch: EffectBranch, k: () -> Boolean) = estimateSteps(
            branch.actions, optionalPositions(branch.actions.size, branch.optionalSteps, branch.linkedSteps), 0,
            controller, source, k
        )
        fun runAll(list: List<EffectBranch>, i: Int = 0): Boolean = if (i == list.size) then() else run(list[i]) { runAll(list, i + 1) }
        return when (clause.branchMode) {
            BranchMode.FIRST_MATCH -> {
                val firstSure = judged.indexOfFirst { it.second == Holds.SURE }
                if (firstSure < 0) return false
                val ways = judged.take(firstSure + 1).map { it.first }
                branches(ways, all = true) { branch -> run(branch, then) }
            }
            BranchMode.ALL_MATCHING -> {
                if (sure.isEmpty()) return false
                val ways = if (sure.size == judged.size) listOf(sure) else listOf(judged.map { it.first }, sure)
                branches(ways, all = true) { list -> runAll(list) }
            }
            BranchMode.CHOOSE -> branches(sure, all = false) { branch -> run(branch, then) }
        }
    }

    /**
     * 手順を1つ見た結果：もう済ませた（[Done]）か、プレイヤーの選び方で分かれる（[Choices]：どれか1つで続きが通ればよい）か、
     * ランダムに分かれる（[AllOf]：どれになっても続きが通らなければならない）。
     */
    private sealed interface EstimateStep {
        object Done : EstimateStep

        /** 選び方ごとの続け方。それぞれ、盤面を動かしてから、受け取った続き（後の手順）を見る。 */
        class Choices(val options: List<(() -> Boolean) -> Boolean>) : EstimateStep

        /**
         * ランダムな取り方ごとの続け方（[randomOutcomes]）。写しの上限（決まり B）に届けば、[fallback]（いちばん悪そうな
         * 取り方：[worstRandomPick]）だけを見る。
         */
        class AllOf(val options: List<(() -> Boolean) -> Boolean>, val fallback: ((() -> Boolean) -> Boolean)? = null) : EstimateStep

        /** 決着がつく（ライフが0になる）。残りの手順は処理しないので、そこで最後まで処理できたことになる。 */
        object Finished : EstimateStep

        /**
         * 自分のデッキ [pool] から、どれか分からない [count] 枚が抜ける（ドロー・デッキの上から送る）。[take] で抜く
         * （null なら決まった順の分）。続きと一緒に [ownDeckRemoval] で見る。
         */
        class OwnDeck(val pool: List<CardInstance>, val count: Int, val take: (List<CardInstance>?) -> Unit) : EstimateStep
    }

    // -----------------------------------------------------------------------
    // ランダムに取るカードの見積もり
    //
    // ランダムに取る（コスト・手順・ランダムに捨てる）カードは、誰も選ばない。払う・処理するときは本当にランダムに取るので、
    // 見積もりは「どれを取っても最後まで処理できる」ことを求める。それまでは、選ぶときと同じく都合のよい1つ（デッキ・手札を
    // 残す取り方）で見ていたので、手札1枚・デッキ1枚で「手札・デッキからランダムに1枚墓地へ送り、1枚ドローする」が
    // いつも一覧に出て、半分ほどデッキが尽きて負けていた（レビュー b5 の F6-2）。
    // -----------------------------------------------------------------------

    /** ランダムな取り方を、いくつまで1つずつ確かめるか。多ければ、いちばん悪そうな1つ（[worstRandomPick]）で見る。 */
    private val MAX_RANDOM_OUTCOMES = 12

    /** 自分のデッキから抜けるどれか分からないカードの組み合わせを、いくつまで1つずつ確かめるか（[ownDeckRemoval]）。 */
    private val MAX_DECK_REMOVAL_WAYS = 24

    /**
     * [pool] からランダムに [want] 枚を取る取り方（見積もりは、どれでも通ることを求める）。入れ替えても見積もりの変わらない
     * カードは1つにまとめる：何のカードか分からないもの（[unknownCard]：同じプレイヤーの同じ領域）と、
     * 手札・デッキ・墓地・除外ゾーンにある同じカード（カウンターも無く、「直前に扱ったカード」などで指されていないもの）。
     * 自分のデッキは、何が入っているかを知っている（並びだけ知らない）ので、違うカードごとに1つの取り方になる。
     * それまでは自分のデッキの全部を1つにまとめ、決まった1枚で見ていたので、「デッキからランダムに1枚墓地へ送り、
     * そのレベルの数だけドローする」が、レベルの高いカードでデッキが尽きる場合を見ずに一覧に出ていた（F7-2）。
     * 取り方が [MAX_RANDOM_OUTCOMES] より多ければ null。
     */
    private fun randomOutcomes(
        pool: List<CardInstance>,
        want: Int,
        controller: PlayerState,
        source: CardInstance?,
        /** いくつまで取り方を並べるか。多ければ null。 */
        limit: Int = MAX_RANDOM_OUTCOMES
    ): List<List<CardInstance>>? {
        if (want <= 0) return listOf(emptyList())
        if (want >= pool.size) return listOf(pool)
        val named = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>()).also { set ->
            set += lastHandled
            set += affected
            listOfNotNull(source, levelContext, summonReserve, currentTrigger?.card, currentTrigger?.sourceCard).forEach { set += it }
        }
        val classes = LinkedHashMap<Any, MutableList<CardInstance>>()
        // デッキのカードは並び（デッキの上から）ではなく決まった順（[estimateOrder]）でまとめる。取り方は並んだ順に確かめ、
        // 写しの上限では先の取り方が写しを使い、後の取り方は決まった1つで見るので、並びで答えが変わった：自分のデッキの
        // 並び（誰も知らない）で光り方が変わった（レビュー b6 第9回の F9-6）。
        for (card in estimateOrder(pool, controller)) {
            val loc = locate(card)
            val key: Any = when {
                loc == null || card in named -> card
                // 分からないカードは、同じ領域で見えている状態（向き・表示形式・カウンター・耐性など：[publicState]）が
                // 同じものどうしなら、入れ替えても見積もりが変わらない。見えている状態の違うものを1つにまとめると、
                // どれを取るかが並び（uid）で決まり、見えないカードを替えると答えが変わりうる（決まり K の3つ目）。
                unknownCard(card) -> listOf("blind", loc.player.index, loc.zone, publicState(card))
                card.counters.isNotEmpty() || loc.zone == ZoneType.MONSTER_ZONE || loc.zone == ZoneType.SPELL_TRAP_ZONE -> card
                else -> listOf("same", loc.player.index, loc.zone, card.card.id, card.card.name)
            }
            classes.getOrPut(key) { mutableListOf() } += card
        }
        val groups = classes.entries.map { (key, members) ->
            if (key is List<*> && key.firstOrNull() == "blind") members.sortedWith(FIXED_ORDER) else members
        }
        // 各まとまりから何枚取るか（合計 [want]）の組み合わせ。
        val outcomes = mutableListOf<List<CardInstance>>()
        fun walk(i: Int, left: Int, taken: List<CardInstance>): Boolean {
            if (left == 0) {
                outcomes += taken
                return outcomes.size <= limit
            }
            if (i == groups.size) return true
            val room = groups.drop(i + 1).sumOf { it.size }
            for (k in minOf(left, groups[i].size) downTo maxOf(0, left - room)) {
                if (!walk(i + 1, left - k, taken + groups[i].take(k))) return false
            }
            return true
        }
        return if (walk(0, want, emptyList())) outcomes else null
    }

    /**
     * 取り方が多すぎるとき（写しの上限に届いたときも）の、いちばん悪そうな取り方：デッキと何のカードか分からないものから、
     * 次に手札から取る（後のドロー・捨てる分を残すとは見込まない）。自分のデッキから取るカードは身代わりにして動かす
     * （[pickedBlindly]：何にも当てはまらず、レベルはデッキでいちばん高いもの）。
     */
    private fun worstRandomPick(pool: List<CardInstance>, want: Int, controller: PlayerState): List<CardInstance> {
        fun rank(card: CardInstance) = when {
            unknownCard(card) || inDeck(card) -> 0
            locate(card)?.zone == ZoneType.HAND -> 1
            else -> 2
        }
        return estimateOrder(pool, controller).sortedBy { rank(it) }.take(want)
    }

    /**
     * ランダムに [want] 枚を [pool] から取る手順の見積もり。取り方が1つなら [apply] して [Done]、いくつもあれば
     * それぞれを続きと一緒に見る [AllOf]。[apply] が false なら最後まで処理できない（null）。1つずつ確かめられない
     * ときは、いちばん悪そうな取り方を、自分のデッキのカードを身代わりにして（[apply] の2つ目が true）見る。
     */
    private fun estimateRandom(
        pool: List<CardInstance>,
        want: Int,
        controller: PlayerState,
        source: CardInstance?,
        apply: (picked: List<CardInstance>, blindly: Boolean) -> Boolean
    ): EstimateStep? {
        val worst = worstRandomPick(pool, want, controller)
        val fallback = { rest: () -> Boolean -> blindly(worst, { apply(worst, true) }, rest) }
        val outcomes = randomOutcomes(pool, want, controller, source)
            ?: return EstimateStep.AllOf(listOf(fallback), fallback)
        if (outcomes.size == 1) return if (apply(outcomes[0], false)) EstimateStep.Done else null
        return EstimateStep.AllOf(
            outcomes.map { picked -> { rest: () -> Boolean -> apply(picked, false) && rest() } },
            fallback = fallback
        )
    }

    /** 手順 [actions] を [from] 番目から順に見積もり、済んだら [then] を見る。 */
    private fun estimateSteps(
        actions: List<Action>,
        optional: Set<Int>,
        from: Int,
        controller: PlayerState,
        source: CardInstance?,
        then: () -> Boolean
    ): Boolean {
        for (position in from until actions.size) {
            if (position in optional) continue
            val action = actions[position]
            // 前の処理の結果を見る指定は、発動時点では確かめようがないので飛ばす。
            if (position > 0 && dependsOnPreviousStep(scopeOf(action))) continue
            when (val step = estimateStep(action, position, controller, source)) {
                null -> return false
                EstimateStep.Done -> Unit
                EstimateStep.Finished -> return true
                is EstimateStep.Choices -> {
                    val rest = { estimateSteps(actions, optional, position + 1, controller, source, then) }
                    return branches(step.options, all = false) { option -> option(rest) }
                }
                is EstimateStep.AllOf -> {
                    val rest = { estimateSteps(actions, optional, position + 1, controller, source, then) }
                    return branches(step.options, all = true, fallback = step.fallback) { option -> option(rest) }
                }
                is EstimateStep.OwnDeck -> {
                    val rest = { estimateSteps(actions, optional, position + 1, controller, source, then) }
                    return ownDeckRemoval(step.pool, step.count, controller, source, step.take, rest)
                }
            }
        }
        return then()
    }

    /**
     * 手順 [action] を、見積もりの盤面で済ませる。最後まで処理できないことが決まったら null（引く・捨てる・送る枚数がデッキ・
     * 手札に足りない、対象が足りない、出す・置く空きが無い、無効にするものが無い）。
     */
    private fun estimateStep(
        action: Action,
        position: Int,
        controller: PlayerState,
        source: CardInstance?,
        /** 盤面を動かすか。後に何も続かない1つだけの手順なら、確かめるだけで動かさない（「もしも」の盤面も要らない）。 */
        move: Boolean = true
    ): EstimateStep? {
        fun moved(block: () -> Unit) {
            if (move) estimateMove(block)
        }
        /**
         * 手順の数。前の手順の結果を見る数（「破壊した数だけ」）も、前の手順を済ませた「もしも」の盤面の「直前に扱ったカード」
         * で読む（見積もりも手順ごとに覚え直す：[estimatePicked]。選ぶ手順は見積もりの選び方、「〜まで」は0枚で数える）。
         * 発動時点では分からないとして飛ばしていたので、「破壊し、破壊した数×500ダメージ。自分の効果でダメージを与えたターン
         * なら2枚ドロー」が、ダメージの出来事を見ずに一覧に出て、デッキが尽きた（レビュー b5 の F6-1、86330001）。
         */
        fun count(spec: ValueSpec): Int = resolveValue(spec, controller, source).coerceAtLeast(0)
        when (action) {
            // 引く・捨てる・デッキから送る枚数は、そのプレイヤーのデッキ・手札に足りなければ最後まで処理できない
            // （デッキが1枚で「2枚ドローする」を発動して負ける、手札が無いのに「捨て、〜する」が発動できる、を起こさない）。
            // 引くカードは何のカードか分からない（[estimateDrawOne]）。
            is DrawAction -> {
                val n = count(action.countSpec)
                val players = playersFor(action.who, controller)
                if (players.any { n > it.deck.size }) return null
                if (!move || n <= 0) return EstimateStep.Done
                // 自分のデッキ（中身を知っている）から引くカードは、どれか分からない：どれが抜けたかは [ownDeckRemoval] が見る。
                // 相手のデッキのカードは見えないカードのまま引く。
                val own = players.firstOrNull { knowsDeckContent(it) }
                estimateMove { players.filter { it !== own }.forEach { estimateDraw(it, n, null, controller, source) } }
                if (own == null) return EstimateStep.Done
                return EstimateStep.OwnDeck(own.deck.toList(), n) { picked -> estimateMove { estimateDraw(own, n, picked, controller, source) } }
            }

            is DiscardAction -> {
                val n = count(action.countSpec)
                val players = playersFor(action.who, controller)
                if (players.any { n > it.hand.size }) return null
                if (!move) return EstimateStep.Done
                // ランダムに捨てる手札は誰も選ばない：どれを捨てても通ることを求める（[randomOutcomes]）。2人とも捨てるなら、
                // それぞれの取り方の組み合わせ。
                if (action.random) {
                    val perPlayer = players.map { p ->
                        randomOutcomes(p.hand.toList(), n, controller, source) ?: listOf(worstRandomPick(p.hand.toList(), n, controller))
                    }
                    var combos: List<List<CardInstance>> = listOf(emptyList())
                    for (outcomes in perPlayer) combos = combos.flatMap { taken -> outcomes.map { taken + it } }
                    val worst = players.flatMap { p -> worstRandomPick(p.hand.toList(), n, controller) }
                    if (combos.size > MAX_RANDOM_OUTCOMES) combos = listOf(worst)
                    fun discard(picked: List<CardInstance>): Boolean {
                        estimateMove {
                            picked.forEach { estimateMoveCard(it, MoveDestination.GRAVEYARD, controller, source = source) }
                        }
                        return true
                    }
                    if (combos.size == 1) return if (discard(combos[0])) EstimateStep.Done else null
                    return EstimateStep.AllOf(
                        combos.map { picked -> { rest: () -> Boolean -> discard(picked) && rest() } },
                        fallback = { rest -> discard(worst) && rest() }
                    )
                }
                // 選んで捨てる手札。自分が選ぶなら、発動するカード自身は、ほかが無いときだけ。相手が選ぶ・相手の手札なら、
                // 何を捨てたかは分からない（[estimateMoveCard]）。
                moved {
                    players.forEach { p ->
                        val order = if (p === controller) p.hand.filter { it !== source }.asReversed() + p.hand.filter { it === source }
                        else estimateOrder(p.hand.toList(), controller)
                        order.take(n).forEach { estimateMoveCard(it, MoveDestination.GRAVEYARD, controller, source = source) }
                    }
                }
                return EstimateStep.Done
            }

            // デッキの上から送るカードも、何のカードか分からない（[estimateMill]）。
            is MillAction -> {
                val n = count(action.countSpec)
                val players = playersFor(action.who, controller)
                if (players.any { n > it.deck.size }) return null
                if (!move || n <= 0) return EstimateStep.Done
                val own = players.firstOrNull { knowsDeckContent(it) }
                estimateMove { players.filter { it !== own }.forEach { estimateMill(it, n, controller, source) } }
                if (own == null) return EstimateStep.Done
                return EstimateStep.OwnDeck(own.deck.toList(), n) { picked -> estimateMove { estimateMill(own, n, controller, source, picked) } }
            }

            // トークンを出すなら、少なくとも1体分のモンスターゾーンの空きが要り、召喚の制限で止められていてもいけない（空きが
            // 無い・出せないのに発動して、何も出さずに終わる、を起こさない）。出せるだけ出して空きが無くなれば止める決まり
            // （[runCreateToken]）はそのまま。
            is CreateTokenAction -> {
                val n = count(action.countSpec)
                if (n <= 0) return EstimateStep.Done
                val destination = primaryPlayer(action.controller, controller)
                if (destination.freeMonsterZones().isEmpty()) return null
                val def = state.tokenDefs.firstOrNull { it.id == action.tokenCardId } ?: return EstimateStep.Done
                fun token() = CardInstance(newId(), def).also { it.ownerIndex = destination.index }
                // 同じトークンなら、制限は次の1体にも同じように掛かる（[runCreateToken] も1度で止める）。
                if (!summonAllowed(token(), destination, SummonKind.SPECIAL)) return null
                moved {
                    // 出すのは空きの数まで。数だけ回していたので、999,999 体のトークンは、見積もりのたびに100万回まわり、
                    // 1回の問い合わせに 40〜800 ms かかっていた（レビュー b5 の F6-3）。
                    val created = (0 until minOf(n, destination.freeMonsterZones().size)).mapNotNull {
                        val zone = destination.freeMonsterZones().firstOrNull() ?: return@mapNotNull null
                        token().also {
                            destination.monsterZones[zone] = it
                            it.summonedOnTurn = state.turn
                        }
                    }
                    estimatedAffected(created)
                    estimateEvents(created.flatMap {
                        listOf(GameEvent(GameEventType.SPECIAL_SUMMONED, destination.index, it), GameEvent(GameEventType.SUMMONED, destination.index, it))
                    }, controller, source)
                }
                return EstimateStep.Done
            }

            // 「無効にする」は、相手の行動に応答しているときにだけ処理できる。それ以外で発動しても、何も無効にせず
            // カードを使い切るだけ（自分のターンの伏せた静寂の結界が、使えるカードとして光っていた）。
            NegateAction -> return if (negationPossible()) EstimateStep.Done else null

            is SpecialSummonAction -> {
                val destination = primaryPlayer(action.controller, controller)
                val pool = candidates(action.scope, controller, source).filter { canBeSpecialSummoned(it, destination, source) }
                val needed = requiredCount(action.scope, controller, source)
                if (pool.size < needed) return null
                // 出す数だけ、出す側のモンスターゾーンの空きが要る（儀式で、空きが無いのにライフを払って何も出さない、を起こさない）。
                if (needed > destination.freeMonsterZones().size) return null
                if (!move) return EstimateStep.Done
                fun summon(picked: List<CardInstance>, blindly: Boolean = false): Boolean {
                    val maybe = maybeOf(picked, action.scope, source, action)
                    estimateMove {
                        val summoned = mutableListOf<CardInstance>()
                        picked.forEach { card ->
                            val zone = destination.freeMonsterZones().firstOrNull() ?: return@forEach
                            val target = if (blindly && pickedBlindly(card)) standInFor(card) else card
                            val from = putIntoMonsterZone(target, destination, zone, source)
                            summoned += target
                            estimateEvents(listOf(
                                GameEvent(GameEventType.SPECIAL_SUMMONED, destination.index, target, from = from?.zone),
                                GameEvent(GameEventType.SUMMONED, destination.index, target, from = from?.zone)
                            ), controller, source)
                        }
                        estimatedAffected(summoned, maybe)
                    }
                    return true
                }
                // コストを払うときに選んでおいたモンスターがいれば、それを出す（[applyAction] と同じ。見積もりでは
                // [estimateResolution] が選んでおく）。
                val reserved = summonReserve
                if (reserved != null) {
                    summonReserve = null
                    if (pool.any { it === reserved }) summon(listOf(reserved))
                    return EstimateStep.Done
                }
                val handled = handledCount(action.scope, pool.size, controller, source)
                // ランダムに出すモンスターは、どれを出しても通ることを求める（[estimateRandom]）。
                if (action.scope.selection == SelectionMode.RANDOM) return estimateRandom(pool, handled, controller, source, ::summon)
                // デッキから選ぶモンスターは、デッキの並び（上から）ではなく決まった順で選ぶ（[estimateOrder]）。
                summon(estimateOrder(pool, controller).take(handled))
                return EstimateStep.Done
            }

            // 素材依存の特殊召喚は、出すモンスターと素材の組み合わせの両方を見る。出すモンスターはプレイヤーが選ぶ。
            is MaterialSummonAction -> {
                if (!canMaterialSummon(action, controller, source)) return null
                val targets = estimateOrder(materialTargets(action, controller, source), controller).take(MAX_ESTIMATED_CHOICES)
                return EstimateStep.Choices(targets.map { target ->
                    { rest: () -> Boolean -> estimateMaterialSummon(action, target, controller, source) && rest() }
                })
            }

            is ActivateCardAction -> {
                val needed = requiredCount(action.scope, controller, source)
                // 候補1枚ごとに発動できるかを「もしも」で確かめるので重い。要る数だけ見つかれば止める。
                val found = estimateOrder(candidates(action.scope, controller, source), controller).asSequence()
                    .filter { canHandle(action, it, controller) }
                    .take(needed).toList()
                if (found.size < needed) return null
                // 発動させたカードの効果も、この盤面で見る（デッキ・手札から出る・引く・送る分を、後の手順に残さない）。
                // 確かめている最中のカードの中の「カードを発動する」までは追わない（[activatableByEffect] と同じ深さ）。
                if (found.isEmpty() || nestedEstimateDepth >= MAX_ACTIVATE_BY_EFFECT_NESTING || activateByEffectChecks.isNotEmpty()) {
                    return EstimateStep.Done
                }
                fun activateFrom(i: Int, rest: () -> Boolean): Boolean =
                    if (i == found.size) rest() else estimateActivatedCard(found[i], controller) { activateFrom(i + 1, rest) }
                return EstimateStep.Choices(listOf { rest: () -> Boolean -> activateFrom(0, rest) })
            }

            // ここからは、カードを動かさない手順。後の手順の数・場合分けの【条件】は、これを済ませた盤面で読む（ライフ・
            // カウンター・攻撃力・表示形式・耐性・制限・このターンの出来事・「直前に扱ったカード」）。カードを動かす手順しか
            // 盤面に映していなかったので、「カウンターを2つ乗せ、その数だけドロー」「1000ダメージを受け、ライフ1000以下なら
            // 3枚ドロー」が一覧に出てデッキが尽き、「見せたカードを特殊召喚する」は一覧に出なかった（レビュー b5 の F6-1）。
            // 変え方は、効果の処理と同じ関数（[changeStat]・[addCounters] など）。

            // ライフが0になれば、そこで決着がつき、残りの手順は処理しない（[dealDamage]）。
            is DamageAction -> {
                if (!move) return EstimateStep.Done
                val amount = count(action.amountSpec)
                if (amount <= 0) return EstimateStep.Done
                var ended = false
                estimateMove {
                    for (p in playersFor(action.who, controller)) {
                        p.life -= amount
                        if (p.life <= 0) {
                            ended = true
                            break
                        }
                        estimateEvents(listOf(GameEvent(GameEventType.DAMAGE_TAKEN, p.index, null, amount = amount)), controller, source)
                    }
                }
                return if (ended) EstimateStep.Finished else EstimateStep.Done
            }

            is RecoverAction -> {
                if (!move) return EstimateStep.Done
                val amount = count(action.amountSpec)
                if (amount <= 0) return EstimateStep.Done
                estimateMove {
                    playersFor(action.who, controller).forEach { p ->
                        gainLife(p, amount)
                        estimateEvents(listOf(GameEvent(GameEventType.LIFE_RECOVERED, p.index, amount = amount)), controller, source)
                    }
                }
                return EstimateStep.Done
            }

            // カウンターは、乗せる・取り除く相手がいなくても発動できる（対象の数は求めない）。
            is AddCounterAction, is RemoveCounterAction -> {
                if (!move) return EstimateStep.Done
                val scope = if (action is AddCounterAction) action.scope else (action as RemoveCounterAction).scope
                val pool = candidates(scope, controller, source).filter { canHandle(action, it, controller) }
                val handled = handledCount(scope, pool.size, controller, source)
                // 乗せる・取り除くのは場のカードだけ（[canHandle]）：デッキのカードを身代わりにすることは無い。
                fun apply(picked: List<CardInstance>, @Suppress("UNUSED_PARAMETER") blindly: Boolean = false): Boolean {
                    // 乗せる数は、この処理で扱ったカードを覚え直す前に決める（[applyAction] と同じ）。
                    val amount = when (action) {
                        is AddCounterAction -> count(action.amountSpec)
                        is RemoveCounterAction -> count(action.amountSpec)
                        else -> return true
                    }
                    estimateMove {
                        picked.forEach {
                            if (action is AddCounterAction) addCounters(it, action.counterId, amount)
                            else removeCounters(it, (action as RemoveCounterAction).counterId, amount)
                        }
                    }
                    estimatedAffected(picked, maybeOf(picked, scope, source))
                    return true
                }
                if (scope.selection == SelectionMode.RANDOM) return estimateRandom(pool, handled, controller, source, ::apply)
                apply(estimateOrder(pool, controller).take(handled))
                return EstimateStep.Done
            }

            is RevealAction -> {
                if (!move) return EstimateStep.Done
                val scope = action.scope
                val pool = revealPool(scope, controller, source, forCost = false)
                val all = scope.selfOnly || scope.selection == SelectionMode.ALL
                val n = minOf(if (all) pool.size else effectiveCount(scope, controller, source), pool.size)
                fun show(picked: List<CardInstance>, blindly: Boolean = false): Boolean {
                    // 見せるカードが無ければ、「直前に扱ったカード」は変わらない（[reveal]）。
                    if (picked.isEmpty()) return true
                    estimateMove {
                        // 見えないカード（相手の手札など）は、見せたあとも見えないカードのまま（[Knowledge]）。ランダムに見せる
                        // 自分のデッキのカードは、違うカードごとに確かめる。確かめられないときだけ身代わり（動かす手順と同じ）。
                        val shown = picked.map { if (blindly && pickedBlindly(it)) standInFor(it) else it }
                        when (action.duration) {
                            RevealDuration.MOMENT -> Unit
                            RevealDuration.TURN -> shown.forEach { it.revealedUntilTurn = maxOf(it.revealedUntilTurn, state.turn) }
                            RevealDuration.PERMANENT -> shown.forEach { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
                        }
                        estimatedAffected(shown, maybeOf(picked, scope, source))
                        estimateEvents(shown.map { card ->
                            GameEvent(GameEventType.REVEALED, locate(card)?.player?.index ?: controller.index, card)
                        }, controller, source)
                    }
                    return true
                }
                when {
                    all -> show(pool)
                    n <= 0 -> Unit
                    scope.selection == SelectionMode.RANDOM -> return estimateRandom(pool, n, controller, source, ::show)
                    else -> show(estimateOrder(pool, controller).take(n))
                }
                return EstimateStep.Done
            }

            is RestrictAction -> {
                val until = when (action.duration) {
                    RestrictionDuration.THIS_TURN -> state.turn
                    RestrictionDuration.NEXT_TURN -> state.turn + 1
                }
                moved {
                    playersFor(action.who, controller).forEach { player ->
                        addRestriction(player, action.kind, action.filters, action.except, until, originOf(source, controller))
                    }
                }
                return EstimateStep.Done
            }

            is PermitAction -> {
                val until = when (action.duration) {
                    RestrictionDuration.THIS_TURN -> state.turn
                    RestrictionDuration.NEXT_TURN -> state.turn + 1
                }
                moved {
                    playersFor(action.who, controller).forEach { player ->
                        player.permissions.add(PlayPermission(action.kind, action.filters, action.except, until, originOf(source, controller)))
                    }
                }
                return EstimateStep.Done
            }

            is ExtraSummonAction -> {
                moved { playersFor(action.who, controller).forEach { addNormalSummons(it, action.count, originOf(source, controller)) } }
                return EstimateStep.Done
            }

            else -> Unit
        }
        val scope = scopeOf(action) ?: return EstimateStep.Done
        val needed = requiredCount(scope, controller, source)
        val pool = candidates(scope, controller, source).filter { canHandle(action, it, controller) }
        if (pool.size < needed) return null
        // セットする・表で置くなら、その数だけ自分の魔法・罠ゾーンの空きが要る。
        if ((action is SetSpellTrapAction || action is PlaceSpellTrapAction) && needed > controller.freeSpellTrapZones().size) return null
        if (!move) return EstimateStep.Done
        val handled = handledCount(scope, pool.size, controller, source)
        // ランダムに取るカードは、どれを取っても通ることを求める（[estimateRandom]）。取ったカードがデッキのものなら、
        // 何のカードかは分からない（着いた先で身代わり）。
        if (scope.selection == SelectionMode.RANDOM) {
            return estimateRandom(pool, handled, controller, source) { picked, blindly ->
                estimatePicked(action, picked, controller, source, blindly = blindly)
            }
        }
        // 選ぶ順は [estimateOrder]（デッキ・見えないカードは並びや中身で選ばない）。何のカードか分からないものは、
        // 着いた先で身代わりになる（[estimateMoveCard]）。
        estimatePicked(action, estimateOrder(pool, controller).take(handled), controller, source, blindly = false)
        return EstimateStep.Done
    }

    /**
     * 対象を取る手順 [action] で取ったカード [picked] を、見積もりの盤面で処理する（[applyAction] と同じ変え方・同じ
     * 「直前に扱ったカード」）。[blindly] なら（ランダムな取り方を1つずつ確かめられなかった）、自分のデッキのカードは
     * 身代わりにして動かす（[pickedBlindly]）。見えないカードは、表にしても動かしても見えないカードのまま（[Knowledge]）。
     */
    private fun estimatePicked(
        action: Action,
        picked: List<CardInstance>,
        controller: PlayerState,
        source: CardInstance?,
        blindly: Boolean
    ): Boolean {
        fun blind(card: CardInstance) = blindly && pickedBlindly(card)
        val maybe = maybeOf(picked, scopeOf(action), source, action)
        fun move(to: MoveDestination) {
            estimatedAffected(picked.map { estimateMoveCard(it, to, controller, blind(it), source) }, maybe)
        }
        estimateMove {
            when (action) {
                is SetSpellTrapAction, is PlaceSpellTrapAction -> {
                    picked.forEach { card ->
                        val zone = controller.freeSpellTrapZones().firstOrNull() ?: return@forEach
                        putIntoSpellTrapZone(card, controller, zone, faceDown = action is SetSpellTrapAction)
                    }
                    // 「直前に扱ったカード」は変えない（[applyAction] と同じ）。置かなかったかもしれないカードだけ覚える。
                    if (maybe.isNotEmpty()) maybeMoved = maybeMoved + maybe
                }
                is DestroyAction -> estimatedAffected(picked.map {
                    val card = if (blind(it)) standInFor(it) else it
                    val loc = locate(card)
                    if (loc != null && !survivesDestruction(card, byBattle = false)) {
                        val wasOnField = loc.zone == ZoneType.MONSTER_ZONE || loc.zone == ZoneType.SPELL_TRAP_ZONE
                        val hidden = isHidden(card)
                        val moved = relocate(card, MoveDestination.GRAVEYARD)
                        if (wasOnField || moved.isNotEmpty()) {
                            estimateEvents(listOf(GameEvent(GameEventType.DESTROYED, loc.player.index, card, cardHidden = hidden, from = loc.zone)) + moved, controller, source)
                        }
                    }
                    card
                }, maybe)
                is BanishAction -> move(MoveDestination.BANISHED)
                is ToHandAction -> move(MoveDestination.HAND)
                is ToGraveAction -> move(MoveDestination.GRAVEYARD)
                is ToDeckAction -> move(if (action.toBottom) MoveDestination.DECK_BOTTOM else MoveDestination.DECK_TOP)
                is ModifyStatAction -> {
                    val delta = resolveValue(action.amountSpec, controller, source)
                    picked.forEach { changeStat(it, action.stat, delta, originOf(source, controller)) }
                }
                is ChangePositionAction -> picked.forEach { applyPosition(it, action.position) }
                is GrantProtectionAction -> picked.forEach { grantTurnProtection(it, action.kind, originOf(source, controller)) }
                is PreventAttackAction -> picked.forEach { lockAttack(it, originOf(source, controller)) }
                else -> Unit
            }
        }
        return true
    }

    /** 見積もりで、プレイヤーの選び方で分かれる手順の選び方を、いくつまで調べるか。 */
    private val MAX_ESTIMATED_CHOICES = 4

    /**
     * 対象を選ぶ手順が、実際に処理する枚数（[resolveTargets] と同じ）：「全て」は候補の全部、「ランダム」はその数、
     * 「選んで」はその数。「〜まで」は選ばないこともできるので、見積もりでは最低の0枚。
     */
    private fun handledCount(scope: CardScope, poolSize: Int, controller: PlayerState, source: CardInstance?): Int = when {
        scope.selfOnly || scope.selection == SelectionMode.ALL -> poolSize
        scope.selection == SelectionMode.RANDOM -> minOf(effectiveCount(scope, controller, source), poolSize)
        scope.upTo -> 0
        else -> minOf(effectiveCount(scope, controller, source), poolSize)
    }

    /** 儀式召喚を見積もりの盤面で済ませる：[target] に合う素材を順に選んで送り、[target] を出す（[runMaterialSummon] と同じ順）。 */
    private fun estimateMaterialSummon(
        action: MaterialSummonAction,
        target: CardInstance,
        controller: PlayerState,
        source: CardInstance?
    ): Boolean {
        val need = materialNeed(action, target, controller, source)
        val chosen = mutableListOf<CardInstance>()
        // デッキの素材は並びではなく決まった順で選ぶ（[estimateOrder]：F9-6。並びで選んでいたので、デッキの並びで光り方が変わった）。
        var remaining = estimateOrder(materialPool(action, target, controller, source), controller)
        while (!meetsMaterial(action, chosen, need)) {
            val pick = materialChoices(action, chosen, remaining, need).firstOrNull() ?: break
            chosen += pick
            remaining = remaining.filter { it !== pick }
        }
        // 満たせなければ何も起きずに効果が続く（[runMaterialSummon]）。
        if (!meetsMaterial(action, chosen, need)) return true
        estimateMove {
            chosen.forEach { estimateMoveCard(it, action.destination, controller, source = source) }
            controller.freeMonsterZones().firstOrNull()?.let { zone ->
                val from = putIntoMonsterZone(target, controller, zone, source)
                estimateEvents(listOf(
                    GameEvent(GameEventType.SPECIAL_SUMMONED, controller.index, target, from = from?.zone),
                    GameEvent(GameEventType.SUMMONED, controller.index, target, from = from?.zone)
                ), controller, source)
            }
        }
        return true
    }

    /**
     * 「カードを発動する」が [card] を発動したあとの盤面で、続き [rest] を見る（[applyAction] の ActivateCardAction と同じ順：
     * その場で発動できない魔法・罠は表で置き、選べる効果のどれかを発動して、コストを払い、効果を処理し、片付ける）。
     * どの効果を発動するかはプレイヤーが選ぶので、どれか1つで最後まで処理できればよい。
     */
    private fun estimateActivatedCard(card: CardInstance, controller: PlayerState, rest: () -> Boolean): Boolean {
        // この中（選べるものを求める・発動したカードの効果を見る）では、さらに「カードを発動する」の先までは追わない
        // （[estimateStep]）。追うと、互いを発動するカードどうしで見積もりが終わらなかった。続き（[rest]）は外の深さで見る。
        val outer = {
            nestedEstimateDepth--
            try {
                rest()
            } finally {
                nestedEstimateDepth++
            }
        }
        nestedEstimateDepth++
        try {
            return estimateActivatedCardInner(card, controller, outer)
        } finally {
            nestedEstimateDepth--
        }
    }

    private fun estimateActivatedCardInner(card: CardInstance, controller: PlayerState, rest: () -> Boolean): Boolean {
        val placed = !isOnField(card) && card.card.kind != CardKind.MONSTER && !activatableInPlace(card, controller)
        if (placed) {
            val zone = controller.freeSpellTrapZones().firstOrNull() ?: return rest()
            estimateMove { putIntoSpellTrapZone(card, controller, zone, faceDown = false) }
        }
        // 選べるもの（[tryActivate] と同じ）。置いたカードは、発動させるカードとして見る。
        if (placed) placedToActivate += card
        val choices: List<Pair<Int, Boolean>> = try {
            val effect = effectOf(card)
            activationChoices(card, controller, responding = false).map { choice ->
                choice to (choice == CARD_ACTIVATION || (effect != null && activatesCard(card, effect, choice)))
            }
        } finally {
            if (placed) placedToActivate.removeAll { it === card }
        }
        // 発動できなければ、元の場所へ戻して続ける（[applyAction]）。盤面の数は置く前と同じなので、そのまま続きを見る。
        if (choices.isEmpty()) return rest()
        val options = choices.take(MAX_ESTIMATED_CHOICES)
        fun option(choice: Int, asCard: Boolean): Boolean {
            val effect = (if (choice == CARD_ACTIVATION) card.card.effect else effectOf(card)) ?: return rest()
            // 発動を宣言すると、手札の魔法・罠は魔法・罠ゾーンへ出て、伏せてあれば表になる（[beginActivation]）。
            if (card.card.kind != CardKind.MONSTER && !isOnField(card) &&
                needsFieldPlacement(card, gateLocations(effect, choice, if (choice == CARD_ACTIVATION) GateEntry.CARD else GateEntry.CLAUSE))
            ) {
                val zone = controller.freeSpellTrapZones().firstOrNull() ?: return rest()
                estimateMove { putIntoSpellTrapZone(card, controller, zone, faceDown = false) }
            }
            if (isOnField(card) && card.faceDown) estimateMove { card.faceDown = false }
            val costs = if (choice == CARD_ACTIVATION) effect.costs else effect.costsFor(choice)
            // 払えなければ発動は断られ、カードは戻る（払っていない）。続きはそのまま。確かめる写しを開けなければ（決まり B）、
            // 確かめずに払って見る（払えなければ最後まで処理できないことになる）。
            if (takeCopies(1) && !whatIf { simulateCosts(costs, controller, card, emptyList()) }) return rest()
            val onActivation = if (choice == CARD_ACTIVATION || asCard) effect.onActivationClauses().filter { it != choice } else emptyList()
            val units = onActivation.map { onActivationUnit(effect, it) } +
                listOfNotNull(effect.clauses.getOrNull(choice)?.let { EstimateUnit(it) })
            return simulateCosts(costs, controller, card, emptyList()) {
                val movesBefore = card.timesMoved
                estimateUnits(units, 0, controller, card) {
                    // 効果自身がカードを動かしていなければ、【発動後】のとおりに片付ける（[disposeAfterActivation]）。
                    if (card.timesMoved == movesBefore) estimateDispose(card, effect, choice)
                    rest()
                }
            }
        }
        return branches(options, all = false) { (choice, asCard) -> option(choice, asCard) }
    }

    /** 発動し終えたカードを、【発動後】のとおりに見積もりの盤面で片付ける（[disposeAfterActivation] の場・手札の場合）。 */
    private fun estimateDispose(card: CardInstance, effect: EffectText, choice: Int) {
        val zone = locate(card)?.zone ?: return
        if (zone != ZoneType.SPELL_TRAP_ZONE && zone != ZoneType.MONSTER_ZONE && zone != ZoneType.HAND) return
        val after = if (choice == CARD_ACTIVATION) effect.afterActivationForCard(card.card.kind)
        else effect.afterActivationFor(choice, card.card.kind)
        val to = when (after) {
            AfterActivation.TO_GRAVE -> MoveDestination.GRAVEYARD
            AfterActivation.BANISH -> MoveDestination.BANISHED
            AfterActivation.TO_HAND -> MoveDestination.HAND
            AfterActivation.TO_DECK -> MoveDestination.DECK_TOP
            AfterActivation.STAY_ON_FIELD ->
                MoveDestination.GRAVEYARD.takeIf { zone == ZoneType.HAND && card.card.kind != CardKind.MONSTER }
        } ?: return
        estimateMove { moveForCost(card, to) }
    }

    /** いま、相手の行動への応答を選んでいる・発動しているところか。「無効にする」は、そのときにだけ処理できる。 */
    private fun negationPossible(): Boolean = offeringResponse > 0 || responseDepth > 0

    /** [offerResponse] の中（応答できるカードを並べ、選ばせている間）。 */
    private var offeringResponse = 0

    /**
     * いまのフェイズで発動できるか。
     *
     * 【条件】でフェイズを指定していればそれに従う。指定が無い場合、
     * 魔法とモンスターの起動効果はメインフェイズのみ。罠はフェイズを問わない。
     */
    private fun phaseAllows(
        inst: CardInstance,
        effect: EffectText,
        index: Int,
        controller: PlayerState
    ): Boolean {
        val phases = effect.phasesFor(index)
        if (phases.isNotEmpty()) {
            if (state.phase !in phases) return false
            if (isQuickEffect(inst, effect, index)) return true
            // どちらのターンかを書いてあれば、その指定に従う。
            val sides = effect.phaseConditionsFor(index).mapNotNull { it.who }
            if (sides.any { it != PlayerRef.SELF }) return true
            if (sides.isNotEmpty()) return state.turnPlayer === controller
            // 指定がなければ、魔法とモンスターの効果は自分のターンのまま。
            if (inst.card.kind != CardKind.TRAP && state.turnPlayer !== controller) return false
            return true
        }
        if (inst.card.kind == CardKind.TRAP) return true
        // 誘発即時効果は、どのフェイズでも、相手のターンでも発動できる。
        if (isQuickEffect(inst, effect, index)) return true
        return state.phase.isMain && state.turnPlayer === controller
    }

    /**
     * 誘発即時効果（相手のターンや、相手の行動への割り込みでも発動できる効果）か。
     *
     * 【誘発即時】に印を付けた効果と、罠カードだけが割り込める。
     * 【場所】に手札などを書いただけでは割り込めない
     * （手札誘発は【条件】に出来事を書けば、印が無くてもその瞬間に発動する）。
     */
    fun isQuickEffect(inst: CardInstance, effect: EffectText, index: Int): Boolean {
        // 罠はセットしてから発動するものなので、もともと割り込める。
        if (inst.card.kind == CardKind.TRAP) return true
        if (effect.isQuick(index)) return true
        // 【強制】の効果は、相手のターンでも起きるものとして扱う。
        return effect.clauses.getOrNull(index)?.mode == ActivationMode.MANDATORY
    }

    /**
     * フェイズを【条件】に書いた【強制】の効果か（出来事で誘発するものは除く）。
     * 「エンドフェイズに、自分は500ダメージを受ける」のような効果で、そのフェイズになると
     * 聞かずに必ず発動する（[offerPhaseActivations]）。プレイヤーが自分から発動するものではない。
     */
    private fun isPhaseMandatory(effect: EffectText, index: Int): Boolean {
        val clause = effect.clauses.getOrNull(index) ?: return false
        return clause.mode == ActivationMode.MANDATORY && !effect.isTriggered(index) &&
            effect.phasesFor(index).isNotEmpty()
    }

    /**
     * フェイズの【強制】の効果が、いま起きる状態か。
     *
     * 誘発効果（[isTriggeredBy]）と同じ決まりで見る。カードは【場所】に実際に置かれている
     * 必要があり（手札の魔法を場に出してまでは起こさない）、裏側のモンスターの効果は起きない。
     */
    /**
     * このターンにもう起きた、フェイズの【強制】の効果（[phaseMandatoryKey]）。ターンが変わると忘れる。
     * 「エンドフェイズに、ターンを終了する」のような効果が、同じフェイズにもう一度入ったときに
     * また起きて、終わらなくなるのを防ぐ。1つの効果は、1つのフェイズに1度だけ起きる。
     */
    private val phaseMandatoryFired = mutableSetOf<String>()

    private fun phaseMandatoryKey(inst: CardInstance, index: Int) = "${inst.uid}#${clauseKeyOf(inst, index)}@${state.phase}"

    private fun phaseMandatoryReady(inst: CardInstance, index: Int, controller: PlayerState): Boolean =
        query { gate(inst, index, controller, GateEntry.PHASE) == null }

    // -----------------------------------------------------------------------
    // 【制限】発動回数
    // -----------------------------------------------------------------------

    /**
     * 制限の「枠」を表す文字列。同じ枠を持つ発動どうしが回数を数え合う。
     *
     * 効果番号より前に書いた制限はカード全体で1つの枠、番号の直後に書いた
     * 制限はその番号ごとに別の枠になる。
     */
    private fun limitKey(limit: UsageLimit, inst: CardInstance, clauseIndex: Int?): String {
        val scopePart = when (limit.scope) {
            LimitScope.THIS_CARD -> "card:${inst.uid}"
            LimitScope.SAME_NAME -> "name:${inst.card.name}"
            LimitScope.CATEGORY ->
                "category:" + (
                    limit.categoryId
                        ?: inst.card.categoryIds.sorted().joinToString("+")
                    )
        }
        // 効果ごとの枠は、効果の印で分ける（与えられた効果の番号は、与える効果が増減するとずれる：[clauseKeyOf]）。
        return if (clauseIndex == null) scopePart else "$scopePart#${clauseKeyOf(inst, clauseIndex)}"
    }

    /** 効果番号より前に書いた制限の枠。適用範囲の指定によって分かれる。 */
    private fun cardWideLimitKey(
        limit: UsageLimit,
        inst: CardInstance,
        clauseIndex: Int
    ): String {
        val group =
            if (limit.clauseIndices.isEmpty()) "all"
            else limit.clauseIndices.sorted().joinToString(",")
        return when (limit.applies) {
            LimitApplies.EACH -> limitKey(limit, inst, clauseIndex) + "@$group"
            LimitApplies.TOGETHER,
            LimitApplies.ONLY_ONE_KIND -> limitKey(limit, inst, null) + "@$group"
        }
    }

    /** この発動が消費する制限の枠と、その上限の一覧。 */
    private fun applicableLimits(
        inst: CardInstance,
        clauseIndex: Int
    ): List<Pair<String, Int>> {
        val effect = effectOf(inst) ?: return emptyList()
        val cardWide = effect.limits
            .filter { it.coversClause(clauseIndex) }
            .map { cardWideLimitKey(it, inst, clauseIndex) to it.times.coerceAtLeast(1) }
        val perClause = effect.clauseLimitsFor(clauseIndex)
            .map { limitKey(it, inst, clauseIndex) to it.times.coerceAtLeast(1) }
        return cardWide + perClause
    }

    /** 【制限】の残り発動回数。制限が無ければ null。 */
    fun remainingActivations(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState
    ): Int? {
        val limits = applicableLimits(inst, clauseIndex)
        if (limits.isEmpty()) return null
        if (lockedToAnotherClause(inst, clauseIndex, controller)) return 0
        return limits.minOf { (key, times) ->
            times - controller.activationsThisTurn.count { key in it.limitKeys }
        }.coerceAtLeast(0)
    }

    fun limitsAllow(inst: CardInstance, clauseIndex: Int, controller: PlayerState): Boolean {
        val withinCount = applicableLimits(inst, clauseIndex).all { (key, times) ->
            controller.activationsThisTurn.count { key in it.limitKeys } < times
        }
        return withinCount && !lockedToAnotherClause(inst, clauseIndex, controller)
    }

    /**
     * 「いずれか1つだけ」の制限で、このターンは別の効果を選んでしまっているか。
     *
     * 同じ枠の記録に、違う効果番号の発動があれば、この効果はもう使えない。
     */
    private fun lockedToAnotherClause(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState
    ): Boolean {
        val effect = effectOf(inst) ?: return false
        return effect.limits.any { limit ->
            if (limit.applies != LimitApplies.ONLY_ONE_KIND) return@any false
            if (!limit.coversClause(clauseIndex)) return@any false
            val key = cardWideLimitKey(limit, inst, clauseIndex)
            val mine = clauseKeyOf(inst, clauseIndex)
            controller.activationsThisTurn.any {
                key in it.limitKeys && it.clauseKey != mine
            }
        }
    }

    private fun recordActivation(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState
    ) {
        controller.activationsThisTurn.add(
            ActivationRecord(
                instanceUid = inst.uid,
                cardName = inst.card.name,
                categoryIds = inst.card.categoryIds,
                clauseIndex = clauseIndex,
                limitKeys = applicableLimits(inst, clauseIndex).map { it.first },
                clauseKey = clauseKeyOf(inst, clauseIndex)
            )
        )
    }

    /**
     * 発動できない理由を日本語で返す。発動できるなら null。
     * 画面や不具合報告で「なぜ出来ないのか」が分かるようにするためのもの。
     */
    fun whyCannotActivate(inst: CardInstance, controller: PlayerState): String? =
        query { knownTo(controller) { whyCannotActivateNow(inst, controller) } }

    private fun whyCannotActivateNow(inst: CardInstance, controller: PlayerState): String? {
        // null になるのは、発動できる一覧に入っているときだけ（[activationRefusal] と同じ）。
        // 文はこれまでどおり、誤りではない場合も含めて「できない理由」で書く。
        if (isActivatable(inst, controller)) return null
        return activationProblem(inst, controller)?.text ?: "今はこのカードを発動できない。"
    }

    /** [whyCannotActivate] の中身。理由の文に、その種類を付けて返す。 */
    private fun activationProblem(inst: CardInstance, controller: PlayerState): ActionRefusal? =
        knownTo(controller) { activationProblemKnown(inst, controller) }

    private fun activationProblemKnown(inst: CardInstance, controller: PlayerState): ActionRefusal? {
        if (isOthersCard(inst, controller)) return notAllowed(OTHERS_CARD)
        val effect = effectOf(inst)
        if (effect == null || effect.isEmpty) {
            return ActionRefusal("このカードは効果を持っていない。", RefusalKind.NOT_NEEDED)
        }
        if (activatableClauses(inst, controller).isNotEmpty()) return null

        val isOwnTurn = state.turnPlayer === controller
        val inMainPhase = state.phase == Phase.MAIN1 || state.phase == Phase.MAIN2

        if (inst.card.kind != CardKind.MONSTER && !(isOnField(inst) && !inst.faceDown) &&
            uniqueBlocks(inst, controller)
        ) {
            return notAllowed("「${inst.card.name}」は${inst.card.uniqueOnField?.sentence}。")
        }
        if (!activationAllowed(inst, controller)) {
            return notAllowed("【制限】により、このカードの効果は発動できない。")
        }
        if (inst.card.kind == CardKind.SPELL && !isOwnTurn) {
            return notNow("魔法カードは自分のターンにしか発動できない。")
        }
        if (inst.card.kind != CardKind.TRAP && !inMainPhase) {
            return notNow("メインフェイズにしか発動できない。")
        }
        if (inst.card.kind == CardKind.TRAP && locate(inst)?.zone == ZoneType.SPELL_TRAP_ZONE &&
            inst.faceDown && inst.setOnTurn >= state.turn
        ) {
            return notNow("伏せたターンには発動できない。")
        }
        if (trapPlacedThisTurn(inst)) return notNow("表側で置かれたターンには発動できない。")
        if (isFaceDownMonster(inst)) return notNow(FACE_DOWN_MONSTER)

        // 効果ごとの理由は、発動できる一覧と同じ確かめ（[gate]）の、最初に当たったもの。
        val reasons = effect.clauses.indices.mapNotNull { index ->
            when (gate(inst, index, controller, GateEntry.REASON)) {
                GateRefusal.PHASE_MANDATORY -> "【強制】の効果は、そのフェイズになると自動で発動する。"
                GateRefusal.LOCATION -> "この場所からは発動できない。"
                GateRefusal.LIMIT -> "【制限】により、このターンはもう発動できない。"
                GateRefusal.PLAY_LOCK ->
                    brokenPlayLock(effect.playLocksFor(index), controller)?.let { playLockText(it, controller) }
                GateRefusal.CONDITIONS -> "【条件】を満たしていない。"
                GateRefusal.ZONE_FULL -> "魔法・罠ゾーンに空きが無い。"
                // 足りないものの説明も、払うときと同じ、場に出した盤面で見る（[asIfPlaced]）。
                GateRefusal.COSTS -> estimateScope {
                    asIfPlaced(inst, controller, gatePlaces(inst, effect, index, GateEntry.REASON, null), noCopy = { COST_UNPAYABLE }) {
                        COST_UNPAYABLE + costShortfall(effect.costsFor(index), controller, inst, summonScopeOf(effect, index))
                    }
                }
                GateRefusal.UNRESOLVABLE -> "効果を最後まで処理できる対象がそろっていない。"
                // 効果の無い番号、カード全体の決まり（上で理由にした）、発動できる番号。
                else -> null
            }
        }
        // 場所・回数・条件・コスト・対象・空きは、どれも「今は」できないだけ。
        return notNow(reasons.firstOrNull() ?: "今はこのカードを発動できない。")
    }

    /**
     * 発動できない理由を、種類つきで返す。発動できるなら null。
     *
     * [whyCannotActivate] と違い、誤りではない場合を分けて伝える：
     * 手札の罠（セットしてから使う）、場に出ている永続効果（発動は要らない）、
     * 誘発効果（条件を満たすと聞かれる）は [RefusalKind.NOT_NEEDED] になる。
     * 画面はこれを赤い警告ではなく、ふつうの説明として出せる。
     */
    fun activationRefusal(inst: CardInstance, controller: PlayerState): ActionRefusal? =
        query { knownTo(controller) { activationRefusalNow(inst, controller) } }

    private fun activationRefusalNow(inst: CardInstance, controller: PlayerState): ActionRefusal? {
        if (isActivatable(inst, controller)) return null
        val problem = activationProblem(inst, controller)
        val effect = effectOf(inst)
        if (effect == null || effect.isEmpty) return problem
        // 決まりで止められているなら、それがいちばん大事な理由。
        if (problem?.kind == RefusalKind.NOT_ALLOWED) return problem
        // 裏側のモンスターは、誘発効果も永続効果も働かない。表にすれば使える。
        if (isFaceDownMonster(inst)) return notNow(FACE_DOWN_MONSTER)

        val working = effect.clauses.indices.filter { effect.clauses[it].hasWork }
        val zone = locate(inst)?.zone
        val faceUpOnField = isOnField(inst) && !inst.faceDown

        if (inst.card.kind == CardKind.TRAP && zone == ZoneType.HAND &&
            working.none { canActivateFrom(inst, effectiveLocations(effect, it)) }
        ) {
            return notNeeded("罠カード：セットして、次のターンから発動できる。")
        }
        if (faceUpOnField && working.isNotEmpty() && working.all { effect.isContinuous(it) }) {
            return notNeeded("永続効果：発動は不要。フィールドにある間、ずっと適用されている。")
        }
        if (inst.card.kind == CardKind.TRAP && zone == ZoneType.SPELL_TRAP_ZONE &&
            inst.faceDown && inst.setOnTurn >= state.turn
        ) {
            return notNow("伏せたターンには発動できない。")
        }
        if (trapPlacedThisTurn(inst)) return notNow("表側で置かれたターンには発動できない。")
        // 自分から発動する効果を持たず、誘発効果（フェイズの【強制】の効果を含む）だけのカード。
        val standalone = working.filterNot { effect.isContinuous(it) || effect.isOnActivation(it) }
        if (standalone.isNotEmpty() &&
            standalone.all { effect.isTriggered(it) || isPhaseMandatory(effect, it) }
        ) {
            val mandatory = standalone.all { effect.clauses[it].mode == ActivationMode.MANDATORY }
            return notNeeded(
                if (mandatory) "誘発効果：条件を満たすと、自動で発動する。"
                else "誘発効果：条件を満たすと、発動するか確認される。"
            )
        }
        return problem ?: notNow("今はこのカードを発動できない。")
    }

    /**
     * [controller] の手札・フィールド・墓地・除外ゾーンのカードごとの、発動できない理由（[activationRefusal]）。
     * 発動できるカードは null。全てのカードの理由を1度の問い合わせで出すので、カードごとに [activationRefusal] を
     * 呼ぶより速い（永続効果を1度だけ調べる）。画面が押せないボタンに理由を添えるときに使う。
     */
    fun activationRefusals(controller: PlayerState): Map<CardInstance, ActionRefusal?> = query {
        knownTo(controller) { activationRefusalsNow(controller) }
    }

    private fun activationRefusalsNow(controller: PlayerState): Map<CardInstance, ActionRefusal?> {
        val cards = controller.hand + controller.monsters + controller.spellsAndTraps +
            controller.graveyard + controller.banished
        val result = java.util.IdentityHashMap<CardInstance, ActionRefusal?>()
        cards.forEach { result[it] = activationRefusalNow(it, controller) }
        return result
    }

    /**
     * [player] がいま使えるカード：発動できるもの（[activatableCards]）、メインフェイズなら通常召喚できる手札の
     * モンスター（[canNormalSummon]）、バトルフェイズなら攻撃を始められるモンスター（[canStartAttack]）。
     * 1度の問い合わせで出すので、カードごとに聞くより速い。画面が「使えるカード」を光らせるのに使う。
     */
    fun actionableCards(player: PlayerState): Set<CardInstance> = query { knownTo(player) { actionableCardsNow(player) } }

    private fun actionableCardsNow(player: PlayerState): Set<CardInstance> {
        val result = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        result += activatableCards(player)
        if (state.phase.isMain) {
            result += player.hand.filter { it.card.kind == CardKind.MONSTER && canNormalSummon(it, player) }
        }
        if (state.phase == Phase.BATTLE) {
            result += player.monsters.filter { canStartAttack(it) }
        }
        return result
    }

    /**
     * [inst] がいま [controller] の発動できるカードか（[activatableCards] に入るか）。1枚だけを調べるので、
     * カードごとに聞いても一覧を毎回作り直さない。決まりは [activatableCards] と同じ（テストで突き合わせている）。
     */
    fun isActivatable(inst: CardInstance, controller: PlayerState): Boolean = query {
        knownTo(controller) { isActivatableNow(inst, controller) }
    }

    private fun isActivatableNow(inst: CardInstance, controller: PlayerState): Boolean {
        val loc = locate(inst) ?: return false
        if (loc.player !== controller) return false
        val own = state.turnPlayer === controller
        fun clauses() = activatableClauses(inst, controller).isNotEmpty()
        // 相手のターンには、誘発即時効果だけ。
        fun quick(): Boolean {
            val effect = effectOf(inst) ?: return false
            return activatableClauses(inst, controller).any { isQuickEffect(inst, effect, it) }
        }
        fun itself() = canActivateCardItself(inst, controller)
        return when (loc.zone) {
            ZoneType.HAND -> when (inst.card.kind) {
                CardKind.SPELL -> if (own) clauses() || itself() else quick()
                CardKind.MONSTER -> if (own) clauses() else quick()
                // 【場所】に『手札』と書いた罠は、どちらのターンでも手札から発動できる。
                CardKind.TRAP -> clauses() || (own && itself())
            }

            ZoneType.SPELL_TRAP_ZONE -> when (inst.card.kind) {
                CardKind.SPELL -> if (own) clauses() || itself() else quick()
                // 罠は伏せた次のターンから、どちらのターンでも。表側で残っている罠の効果も同じ。
                CardKind.TRAP -> canActivateTrap(inst, controller) || (!inst.faceDown && clauses()) || itself()
                CardKind.MONSTER -> !own && quick()
            }

            ZoneType.MONSTER_ZONE -> !inst.faceDown && (if (own) clauses() else quick())
            ZoneType.GRAVEYARD, ZoneType.BANISHED -> if (own) clauses() else quick()
            else -> false
        }
    }

    /** いまこのプレイヤーが発動できるカードを、手札・フィールド・墓地から集める。 */
    fun activatableCards(controller: PlayerState): List<CardInstance> = query { knownTo(controller) { activatableCardsNow(controller) } }

    private fun activatableCardsNow(controller: PlayerState): List<CardInstance> {
        val result = mutableListOf<CardInstance>()
        val isOwnTurn = state.turnPlayer === controller

        if (isOwnTurn) {
            // 魔法カードは自分のターンのみ。手札からも、伏せた状態からも発動できる。
            result += controller.hand.filter {
                it.card.kind == CardKind.SPELL && activatableClauses(it, controller).isNotEmpty()
            }
            result += controller.spellsAndTraps.filter {
                it.card.kind == CardKind.SPELL && activatableClauses(it, controller).isNotEmpty()
            }
            // 永続魔法のように、発動時処理か永続の効果しか持たないカードの発動。
            result += (controller.hand + controller.spellsAndTraps).filter {
                canActivateCardItself(it, controller)
            }
            // モンスターの起動効果。【場所】次第で手札・墓地からも発動できる。
            result += controller.monsters.filter {
                !it.faceDown && activatableClauses(it, controller).isNotEmpty()
            }
            result += controller.hand.filter {
                it.card.kind == CardKind.MONSTER && activatableClauses(it, controller).isNotEmpty()
            }
            result += (controller.graveyard + controller.banished).filter {
                activatableClauses(it, controller).isNotEmpty()
            }
        }

        // 誘発即時効果は、相手のターンでも発動できる。
        if (!isOwnTurn) {
            val pool = controller.monsters.filter { !it.faceDown } +
                controller.spellsAndTraps.filter { it.card.kind != CardKind.TRAP } +
                controller.hand + controller.graveyard + controller.banished
            result += pool.filter { inst ->
                val effect = effectOf(inst) ?: return@filter false
                activatableClauses(inst, controller).any { isQuickEffect(inst, effect, it) }
            }
        }

        // 罠は伏せた次のターン以降なら、どちらのターンでも発動できる。
        result += controller.spellsAndTraps.filter { canActivateTrap(it, controller) }
        // 表側で場に残っている罠（【発動後】が「場に残す」もの、効果で表側で置かれたもの）の効果も、
        // 罠の効果なので、どちらのターンでも発動できる（応答の一覧 [respondableCards] と同じ）。
        result += controller.spellsAndTraps.filter {
            it.card.kind == CardKind.TRAP && !it.faceDown && activatableClauses(it, controller).isNotEmpty()
        }
        result += controller.spellsAndTraps.filter {
            it.card.kind == CardKind.TRAP && canActivateCardItself(it, controller)
        }

        // 【場所】に『手札』と書いた罠だけは、手札から直接発動できる。
        result += controller.hand.filter {
            it.card.kind == CardKind.TRAP && activatableClauses(it, controller).isNotEmpty()
        }

        return result.distinct()
    }

    fun canActivateTrap(inst: CardInstance, controller: PlayerState): Boolean =
        inst.card.kind == CardKind.TRAP &&
            inst.faceDown &&
            inst.setOnTurn in 0 until state.turn &&
            (activatableClauses(inst, controller).isNotEmpty() ||
                canActivateCardItself(inst, controller))

    /**
     * 「カードの発動」ができるか。
     *
     * 永続魔法のように、発動時処理か永続の効果しか持たない魔法・罠を
     * フィールドに出すための操作。
     */
    fun canActivateCardItself(inst: CardInstance, controller: PlayerState): Boolean = query { canActivateCardItselfNow(inst, controller) }

    /**
     * 効果で魔法・罠ゾーンに表側で置かれ（[CardInstance.placedFaceUpOnTurn]）、まだ発動していない、永続の効果を持たない
     * 魔法・罠か。表側でセットしたカードとして、カードの発動ができる（罠は置いた次のターンから）。
     */
    private fun placedFaceUpUnactivated(inst: CardInstance): Boolean {
        if (inst.card.kind == CardKind.MONSTER || inst.faceDown || inst.placedFaceUpOnTurn < 0) return false
        if (locate(inst)?.zone != ZoneType.SPELL_TRAP_ZONE) return false
        val effect = inst.card.effect ?: return false
        return effect.clauses.indices.none { effect.isContinuous(it) }
    }

    /** 効果で表側で置かれた罠を、置いたターンのうちは発動できない（伏せた罠と同じ）。 */
    private fun trapPlacedThisTurn(inst: CardInstance): Boolean =
        inst.card.kind == CardKind.TRAP && !inst.faceDown && inst.placedFaceUpOnTurn >= state.turn &&
            locate(inst)?.zone == ZoneType.SPELL_TRAP_ZONE && !isPlacedToActivate(inst)

    /** 決まりは [gate]（[GateEntry.CARD]）。コストと【発動時】の効果は、手札から場に出した盤面で見積もる。 */
    private fun canActivateCardItselfNow(inst: CardInstance, controller: PlayerState): Boolean =
        gate(inst, CARD_ACTIVATION, controller, GateEntry.CARD) == null

    /**
     * カードそのものを発動する。魔法・罠ゾーンに出し、【発動タイプ】が
     * 「発動時」の効果をまとめて処理してから【発動後】の処理を行う。
     */
    private suspend fun activateCardItself(
        inst: CardInstance,
        controller: PlayerState,
        cancellable: Boolean
    ): Activation {
        startOperationIfOutermost()
        activationDepth++
        val fresh = resolvingCards.add(inst.uid)
        // 発動を宣言すると（[declareActivation]）、終わるまでそのカードは両方に公開される。ここで外す。
        val wasPublic = state.activating.any { it === inst }
        val outerReserve = holdOuterReserve()
        try {
            return activateCardItselfInner(inst, controller, cancellable)
        } finally {
            summonReserve = outerReserve
            if (fresh) resolvingCards.remove(inst.uid)
            if (!wasPublic) state.activating.removeAll { it === inst }
            activationDepth--
            if (activationDepth == 0) flushPendingAdvance()
        }
    }

    /**
     * 発動を宣言した。ここから発動の処理が終わるまで、そのカードは両方のプレイヤーに公開される
     * （Visibility.kt）。手札で発動した効果でも、ログ・字幕・相手の応答の問い合わせに名前が出る。
     * 宣言を取り下げたら（やめた・コストを払えなかった）、[withdrawActivation] で公開もやめる。
     */
    private fun declareActivation(inst: CardInstance) {
        if (state.activating.none { it === inst }) state.activating += inst
    }

    /** 取り下げた発動。宣言の行もログから消すので、カードは発動する前と同じく見えないものに戻る。 */
    private fun withdrawActivation(inst: CardInstance) {
        state.activating.removeAll { it === inst }
    }

    /**
     * 外側の発動が特殊召喚するために選んでおいたモンスターを預かる。発動が終わったら戻す。
     *
     * 効果の処理の途中（ドローなど）で別の効果が誘発して発動しても、その発動がコストをやめたり
     * 払ったりしたことで、外側の選択が消えたり、横取りされたりしないようにする。
     */
    private fun holdOuterReserve(): CardInstance? {
        val outer = summonReserve
        summonReserve = null
        return outer
    }

    /**
     * 発動を宣言する前の状態。プレイヤーがコストの選択をやめたときに、ここへ戻す。
     */
    private class ActivationStart(
        val logMark: Long,
        val wasFaceDown: Boolean,
        /** 手札から魔法・罠ゾーンへ出した場合の、手札での元の位置。出していなければ -1。 */
        val handIndex: Int,
        /** 手札で見せていた印（[CardInstance.revealedUntilTurn]）。発動をやめて手札へ戻すときに戻す。 */
        val revealedUntilTurn: Int = -1,
        /** 効果で表側で置かれた印（[CardInstance.placedFaceUpOnTurn]）。発動をやめたら戻す。 */
        val placedFaceUpOnTurn: Int = -1
    )

    /**
     * 発動の宣言：手札の魔法・罠をゾーンへ出し、伏せてあれば表にする。
     * ゾーンに空きが無くて出せなかったときは null。
     */
    private fun beginActivation(
        inst: CardInstance,
        controller: PlayerState,
        placeOnField: Boolean
    ): ActivationStart? {
        val start = ActivationStart(
            logMark = logCount,
            wasFaceDown = inst.faceDown,
            handIndex = if (placeOnField) controller.hand.indexOfFirst { it === inst } else -1,
            revealedUntilTurn = inst.revealedUntilTurn,
            placedFaceUpOnTurn = inst.placedFaceUpOnTurn
        )
        // 発動したので、もう「表側で置かれただけ」のカードではない。
        inst.placedFaceUpOnTurn = -1
        if (placeOnField) {
            val zone = controller.freeSpellTrapZones().firstOrNull() ?: return null
            controller.hand.remove(inst)
            inst.timesMoved++
            // 手札で見せていた印は、手札にある間だけのもの。ゾーンへ出たら外す（[removeFromCurrent] と同じ決まり）。
            // 付けたままだと、あとで伏せ直されたときに、裏側のまま相手に見えてしまう。
            inst.revealedUntilTurn = -1
            controller.spellTrapZones[zone] = inst
        }
        if (isOnField(inst)) inst.faceDown = false
        return start
    }

    /**
     * プレイヤーが発動をやめたので、宣言の前へ戻す。
     *
     * カードは元の場所（手札なら元の位置、伏せていたなら伏せたまま）に戻り、
     * 「〇〇を発動。」のログも取り下げる。相手には、何を発動しかけたのかが残らない。
     */
    private suspend fun cancelActivation(
        inst: CardInstance,
        controller: PlayerState,
        start: ActivationStart
    ) {
        restoreActivationStart(inst, controller, start)
        withdrawActivation(inst)
        rollbackLog(start.logMark)
        tell(controller.index, "発動をやめた。")
    }

    /**
     * 宣言の前の場所へカードを戻す。手札から出していたなら手札の元の位置へ、伏せていたなら伏せたままに。
     * コストで別の場所へ動いていたら（自身を墓地へ送るコストなど）、そのままにする。
     */
    private fun restoreActivationStart(inst: CardInstance, controller: PlayerState, start: ActivationStart) {
        if (start.handIndex >= 0) {
            val zone = controller.spellTrapZones.indexOfFirst { it === inst }
            if (zone >= 0) {
                controller.spellTrapZones[zone] = null
                inst.timesMoved++
                // 発動しなかったことにするので、手札で見せていた印も元に戻す。
                inst.revealedUntilTurn = start.revealedUntilTurn
                controller.hand.add(start.handIndex.coerceAtMost(controller.hand.size), inst)
            }
        }
        if (isOnField(inst)) {
            inst.faceDown = start.wasFaceDown
            inst.placedFaceUpOnTurn = start.placedFaceUpOnTurn
        }
    }

    /**
     * コストを払う（[pay]）。払っている途中で処理ごと打ち切られたら（コストの選択中に降参した、画面を離れた）、
     * 発動を宣言する前の場所へカードを戻してから打ち切りを伝える。発動は済んでいないので、手札から出した魔法を
     * 表のまま魔法・罠ゾーンに残さない。ログの「〜を発動。」は残す（降参の行より後ろにあるので、取り下げると
     * 決着の行まで消える。宣言したことは相手も見ている）。
     */
    private suspend inline fun payCostsOrUndo(
        inst: CardInstance,
        controller: PlayerState,
        start: ActivationStart,
        pay: () -> CostOutcome
    ): CostOutcome = try {
        pay()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        restoreActivationStart(inst, controller, start)
        withdrawActivation(inst)
        throw e
    }

    /**
     * コストが払えなかったので、発動を取りやめる。カードは宣言の前の場所へ戻す。
     *
     * 払った分を戻せたなら（[CostOutcome.FAILED]）、「〇〇を発動。」からのログも取り下げ、
     * 何も起きなかったことにする。伏せてあったカードや手札のカードの名前は、相手に残さない。
     */
    private suspend fun refuseForCost(
        inst: CardInstance,
        controller: PlayerState,
        start: ActivationStart,
        outcome: CostOutcome
    ) {
        restoreActivationStart(inst, controller, start)
        withdrawActivation(inst)
        if (outcome == CostOutcome.FAILED) rollbackLog(start.logMark)
        // 払っている途中で決着がついた。発動できなかった、と結果の後ろに書き足すことはしない。
        if (state.finished) return
        val reason = "【コスト】を支払えなかった。"
        logFailedActivation(inst, controller, reason)
        tell(controller.index, "${state.nameFor(inst, controller.index)}：$reason")
    }

    private suspend fun activateCardItselfInner(
        inst: CardInstance,
        controller: PlayerState,
        cancellable: Boolean
    ): Activation {
        val effect = inst.card.effect ?: return Activation.REFUSED
        if (!limitsAllow(inst, CARD_ACTIVATION, controller)) {
            val reason = "【制限】により、このターンはもう発動できない。"
            logFailedActivation(inst, controller, reason)
            tell(controller.index, "${state.nameFor(inst, controller.index)}：$reason")
            return Activation.REFUSED
        }
        val locations = effect.locations.ifEmpty { listOf(ActivationLocation.FIELD) }
        val placeOnField = needsFieldPlacement(inst, locations)
        val start = beginActivation(inst, controller, placeOnField) ?: return Activation.REFUSED

        declareActivation(inst)
        log("${controller.name}は「${inst.card.name}」を発動。", LogKind.ACTIVATE, controller, inst, shown = listOf(inst))

        when (val paid = payCostsOrUndo(inst, controller, start) {
            payCosts(effect.costs, controller, inst, cardSummonScopeOf(effect), cancellable)
        }) {
            CostOutcome.PAID -> Unit

            CostOutcome.CANCELLED -> {
                cancelActivation(inst, controller, start)
                return Activation.CANCELLED
            }

            CostOutcome.FAILED, CostOutcome.FAILED_AFTER_PAYING -> {
                refuseForCost(inst, controller, start, paid)
                return Activation.REFUSED
            }
        }

        val reserved = summonReserve
        summonReserve = null
        recordActivation(inst, CARD_ACTIVATION, controller)
        applyPlayLocks(effect.playLocks, controller, inst)

        // 発動を宣言した時点で数える。ここから先（発動への誘発・相手の応答・効果そのもの）でカードが動いたら
        // （手札に戻された・伏せ直した…）、動いた先から片付けない（[CardInstance.timesMoved]）。
        val movesBefore = inst.timesMoved
        val blocked = withoutResponses(effect.noResponseFrom, controller) {
            emit(GameEvent(GameEventType.ACTIVATED, controller.index, inst, clauseIndex = CARD_ACTIVATION))
            offerResponse(controller, "「${inst.card.name}」の発動", inst)
        }
        if (blocked) {
            log("「${inst.card.name}」の発動は無効になった。", LogKind.NEGATE, controller, inst, shown = listOf(inst))
            signalNegated(inst, controller, NegatedAction.ACTIVATION)
            disposeNegated(inst, movesBefore)
            return Activation.DONE
        }

        // 発動時の効果処理。カードの【コスト】で選んだモンスターは最初の効果で出す。
        summonReserve = reserved
        runOnActivationClauses(effect, controller, inst)
        summonReserve = null

        // 効果自身がカードを動かしていたら（手札に戻した・セットし直した…）、そのままにしておく。領域の種類だけを
        // 比べると、魔法・罠ゾーンに伏せ直したカードを動かなかったものとして墓地へ送ってしまう（[CardInstance.timesMoved]）。
        if (inst.timesMoved == movesBefore) {
            disposeAfterActivation(inst, effect.afterActivationForCard(inst.card.kind), written = effect.afterActivation != null)
        }
        return Activation.DONE
    }

    /** 【発動タイプ】が「発動時」の効果をまとめて処理する。 */
    private suspend fun runOnActivationClauses(
        effect: EffectText,
        controller: PlayerState,
        inst: CardInstance
    ) {
        for (index in effect.onActivationClauses()) {
            if (state.finished) break
            val clause = effect.clauses[index]
            // カード全体の【条件】【コスト】は、発動を宣言したときに確かめ、払ってある。ここで見るのは、この効果だけのもの。
            // 全体のものも見直していたので、払ったあとの盤面で2度目を払えない（ライフ1500で「ライフ1000を払って発動」、
            // 手札1枚を捨てるコストでその1枚を捨てた）と、コストを払ってカードを使ったのに、何も起きずに終わっていた。
            val own = effect.conditionsFor(index).drop(effect.conditions.size)
            if (!conditionsMet(own, controller, inst)) continue
            if (!canPayCosts(clause.costs, controller, inst, summonScopeOf(effect, index))) continue
            // カードはもう発動しているので、ここのコストはやめられない。
            if (payCosts(clause.costs, controller, inst, summonScopeOf(effect, index)) != CostOutcome.PAID) {
                continue
            }
            runClause(clause, controller, inst)
        }
    }

    /**
     * カードを発動する。効果が複数ある場合はどの番号を使うか選ばせる。
     */
    suspend fun activateCard(inst: CardInstance, controller: PlayerState): Boolean {
        // 画面や AI から発動できるのは、発動できる一覧（[activatableCards]）に入っているカードだけ。
        // 理由の説明（[activationRefusal]）と、エンジンが実際に行うことを食い違わせない。
        if (!isActivatable(inst, controller)) {
            val reason = activationRefusal(inst, controller)?.text ?: "今は発動できない。"
            logFailedActivation(inst, controller, reason)
            tell(controller.index, "${state.nameFor(inst, controller.index)}：$reason")
            return false
        }
        return tryActivate(inst, controller, cancellable = true) == Activation.DONE
    }

    /**
     * [activateCard] の中身。
     *
     * [cancellable] が true なら、何も払わないうちはプレイヤーが途中でやめられる。
     * 効果の処理として発動させる場面（「そのカードを発動する」）では false にする。
     */
    private suspend fun tryActivate(
        inst: CardInstance,
        controller: PlayerState,
        cancellable: Boolean,
        /** 相手の行動への応答として発動するか（[offerResponse]）。選べるのは割り込める効果だけ（[activationChoices]）。 */
        responding: Boolean = false
    ): Activation {
        // 「カードの発動」と、個々の起動効果を並べて選ばせる。
        val choices = activationChoices(inst, controller, responding)

        if (choices.isEmpty()) {
            val reason = activationProblem(inst, controller)?.text ?: "今は発動できない。"
            logFailedActivation(inst, controller, reason)
            tell(controller.index, "${state.nameFor(inst, controller.index)}：$reason")
            return Activation.REFUSED
        }

        val picked = if (choices.size == 1) {
            choices.first()
        } else {
            val labels = choices.map {
                if (it == CARD_ACTIVATION) "このカードを発動する"
                else "${EffectNumbers.circled(it)} の効果"
            }
            // 番号だけでは中身が分からないので、それぞれの効果の文を添える。
            val texts = choices.map { activationChoiceText(inst, it) }
            val index = askOption(
                controller.index, "発動する内容を選択", labels,
                PromptInfo(PromptPurpose.CHOOSE_EFFECT, inst, cancellable, optionTexts = texts)
            )
            if (index !in choices.indices && cancellable) {
                // まだ何も始めていないので、そのままやめられる。
                tell(controller.index, "発動をやめた。")
                return Activation.CANCELLED
            }
            choices[index.coerceIn(choices.indices)]
        }

        return if (picked == CARD_ACTIVATION) activateCardItself(inst, controller, cancellable)
        else activateClause(inst, picked, controller, cancellable)
    }

    /**
     * [inst] を発動するときに選べるもの（[tryActivate] が並べる）：発動できる番号の効果と、カードの発動（[CARD_ACTIVATION]）。
     * 番号の効果を発動できるなら、それがそのまま「カードの発動」になるので、「このカードを発動する」を別に並べない。
     *
     * [responding]（相手の行動への応答）なら、割り込める効果（[isQuickEffect]：罠・【誘発即時】・【強制】）と、罠のカードの
     * 発動だけ。応答できるカードの一覧（[respondableCards]）も、ここが空でないカード。一覧は割り込める効果で選び、選んだ
     * あとは全部の効果を並べていたので、自分のメインフェイズに相手の誘発へ応答すると、起動効果や手札の魔法の発動まで
     * 応答として使えていた（レビュー b5 の F5-4）。
     */
    private fun activationChoices(inst: CardInstance, controller: PlayerState, responding: Boolean): List<Int> =
        query { knownTo(controller) { activationChoicesKnown(inst, controller, responding) } }

    private fun activationChoicesKnown(inst: CardInstance, controller: PlayerState, responding: Boolean): List<Int> {
        // 裏側のカードで応答できるのは、セットした次のターン以降の罠だけ（伏せた魔法は、自分のターンに自分から表にする）。
        if (responding && isOnField(inst) && inst.faceDown &&
            (inst.card.kind != CardKind.TRAP || inst.setOnTurn !in 0 until state.turn)
        ) {
            return emptyList()
        }
        val clauses = activatableClauses(inst, controller)
        val effect = effectOf(inst)
        val allowed = if (responding && effect != null) clauses.filter { isQuickEffect(inst, effect, it) } else clauses
        val cardActivation = allowed.isEmpty() && canActivateCardItself(inst, controller) &&
            (!responding || cardActivationIsQuick(inst))
        return buildList {
            if (cardActivation) add(CARD_ACTIVATION)
            addAll(allowed)
        }
    }

    /** カードの発動が割り込めるか：罠か、【発動時】の効果が全部【誘発即時】の魔法。 */
    private fun cardActivationIsQuick(inst: CardInstance): Boolean {
        if (inst.card.kind == CardKind.TRAP) return true
        val effect = inst.card.effect ?: return false
        val onActivation = effect.onActivationClauses()
        return onActivation.isNotEmpty() && onActivation.all { effect.isQuick(it) }
    }

    /**
     * 「発動する内容を選択」の選択肢に添える、その効果の文。
     * カードの発動なら「このカードの発動時に〜」の効果をまとめて返す。
     */
    private fun activationChoiceText(inst: CardInstance, choice: Int): String {
        val effect = effectOf(inst) ?: return ""
        val texts = clauseTexts(inst)
        return if (choice == CARD_ACTIVATION) {
            effect.onActivationClauses().mapNotNull { texts[it] }.joinToString("\n")
        } else {
            texts[choice].orEmpty()
        }
    }

    /**
     * [inst] の効果の文を、効果番号ごとに分けて返す（番号 → 文。先頭の「①：」は外す）。
     *
     * 与えられた効果も含めた、いま実際に働く中身から組み立てる。
     * 画面が「①の効果」という選択肢に中身を添えたり、盤面で説明を出したりするのに使う。
     */
    fun clauseTexts(inst: CardInstance): Map<Int, String> = query { clauseTextsNow(inst) }

    private fun clauseTextsNow(inst: CardInstance): Map<Int, String> {
        val effect = effectOf(inst) ?: return emptyMap()
        val full = EffectTextRenderer.renderGenerated(
            inst.card.copy(effect = effect, textOverride = null), state.master
        )
        val heads = effect.clauses.indices.associateBy { EffectTextRenderer.circledNumber(it) + "：" }
        val result = linkedMapOf<Int, StringBuilder>()
        var current: StringBuilder? = null
        for (line in full.lines()) {
            val head = heads.keys.firstOrNull { line.startsWith(it) }
            if (head != null) {
                current = StringBuilder(line.removePrefix(head))
                result[heads.getValue(head)] = current
            } else if (line.startsWith("●")) {
                // 場合分けの行は、直前の効果の続き。
                current?.append("\n")?.append(line)
            } else {
                // 【場所】など、効果番号より前の共通の欄。
                current = null
            }
        }
        return result.mapValues { it.value.toString() }
    }

    /** 場合分けの1つを、選択肢に添える文にする。 */
    private fun branchText(branch: EffectBranch): String = EffectTextRenderer.grantedClauseToText(
        EffectClause(
            conditions = branch.conditions,
            actions = branch.actions,
            optionalSteps = branch.optionalSteps,
            linkedSteps = branch.linkedSteps
        ),
        state.master
    )

    /** 効果番号を指定して発動する。選択を挟まずに試したいときに使う。 */
    suspend fun activateClauseForTest(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState
    ): Boolean = activateClause(inst, clauseIndex, controller, cancellable = true) == Activation.DONE

    private suspend fun activateClause(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState,
        cancellable: Boolean,
        /**
         * 場を離れたカード自身の誘発を、離れる前の場所（[leftFrom]）で発動するか。そのカードはもう発動した
         * 場所に無いので、魔法・罠ゾーンへ置き直したり、【発動後】の片付けをしたりしない。
         */
        lastKnown: Boolean = false
    ): Activation {
        startOperationIfOutermost()
        activationDepth++
        val fresh = resolvingCards.add(inst.uid)
        // 発動を宣言すると（[declareActivation]）、終わるまでそのカードは両方に公開される。ここで外す。
        val wasPublic = state.activating.any { it === inst }
        val outerReserve = holdOuterReserve()
        try {
            return activateClauseInner(inst, clauseIndex, controller, cancellable, lastKnown)
        } finally {
            summonReserve = outerReserve
            if (fresh) resolvingCards.remove(inst.uid)
            if (!wasPublic) state.activating.removeAll { it === inst }
            activationDepth--
            if (activationDepth == 0) flushPendingAdvance()
        }
    }

    /**
     * 溜めておいたフェイズの進め方の変更を適用する。
     * 効果の処理の途中で盤面の進行を動かさないための仕組み。
     */
    private suspend fun flushPendingAdvance() {
        val kind = pendingAdvance ?: return
        pendingAdvance = null
        if (state.finished) return
        // 始まったばかりのターンが効果で終わり、次のターンもまた始まるところで終わる、が続いている。
        // 両方のプレイヤーの「ドローフェイズに、ターンを終了する」（【強制】）のような組み合わせで、誰も何もできないまま
        // ターンだけが進み続けるのを、ここで止める。そのターンは普通に続く。
        if (turnStartDepth > MAX_TURNS_ENDED_AT_START) {
            log("効果だけでターンが続けて終わったため、このターンはフェイズを進めない。", LogKind.PHASE, state.turnPlayer)
            return
        }
        when (kind) {
            PhaseAdvance.SKIP_PHASE -> {
                log("${state.phase.label}をスキップした。", LogKind.PHASE, state.turnPlayer)
                advancePhase()
            }

            PhaseAdvance.TO_END_PHASE -> {
                if (state.phase != Phase.END) {
                    log("エンドフェイズになった。", LogKind.PHASE, state.turnPlayer)
                    // 途中のフェイズの効果がターンを終えたら、そこで止める。新しいターンまでエンドフェイズへ進めない。
                    val turn = state.turn
                    var guard = 0
                    while (state.phase != Phase.END && !state.finished && state.turn == turn && guard++ < 5) {
                        advancePhase()
                    }
                }
            }

            PhaseAdvance.END_TURN -> {
                log("ターンを終了した。", LogKind.PHASE, state.turnPlayer)
                endTurnImmediately()
            }
        }
    }

    private suspend fun activateClauseInner(
        inst: CardInstance,
        clauseIndex: Int,
        controller: PlayerState,
        cancellable: Boolean,
        lastKnown: Boolean = false
    ): Activation {
        val effect = effectOf(inst) ?: return Activation.REFUSED
        val clause = effect.clauses.getOrNull(clauseIndex) ?: return Activation.REFUSED
        // 発動の直前にもう一度確かめる。どの入口から来ても回数を超えないようにする。
        if (!limitsAllow(inst, clauseIndex, controller)) {
            val reason = "【制限】により、このターンはもう発動できない。"
            logFailedActivation(inst, controller, reason)
            tell(controller.index, "${state.nameFor(inst, controller.index)}：$reason")
            return Activation.REFUSED
        }
        val isSpellOrTrap = inst.card.kind != CardKind.MONSTER
        val locations = effectiveLocations(effect, clauseIndex)

        // 手札の魔法・罠を「フィールドで発動」する場合は、魔法・罠ゾーンへ置く。
        // 場を離れたカードの誘発（[lastKnown]）は、離れた先で処理する。置き直さない。
        val placeOnField = !lastKnown && needsFieldPlacement(inst, locations)
        // 魔法・罠は、番号の効果を発動することがそのまま「カードの発動」になる。
        // まだ表になっていなければ、これがそのカードの発動（見積もりも同じ決まりで見る：[activatesCard]）。
        val isCardActivation = isSpellOrTrap && activatesCard(inst, effect, clauseIndex, lastKnown)
        val start = beginActivation(inst, controller, placeOnField)
        if (start == null) {
            tell(controller.index, "魔法・罠ゾーンに空きが無い。")
            return Activation.REFUSED
        }

        declareActivation(inst)
        log("${controller.name}は「${inst.card.name}」の${EffectNumbers.circled(clauseIndex)}を発動。", LogKind.ACTIVATE, controller, inst, shown = listOf(inst))

        // コストは発動宣言時に支払う。払えなければ発動そのものを取り消す。
        when (
            val paid = payCostsOrUndo(inst, controller, start) {
                payCosts(
                    effect.costsFor(clauseIndex), controller, inst,
                    summonScopeOf(effect, clauseIndex), cancellable
                )
            }
        ) {
            CostOutcome.PAID -> Unit

            CostOutcome.CANCELLED -> {
                cancelActivation(inst, controller, start)
                return Activation.CANCELLED
            }

            CostOutcome.FAILED, CostOutcome.FAILED_AFTER_PAYING -> {
                // 伏せてあった罠は伏せたまま、手札から出した魔法は手札の元の位置へ戻す。
                refuseForCost(inst, controller, start, paid)
                return Activation.REFUSED
            }
        }

        // 割り込みの効果がコストを払っても上書きされないよう、選んだモンスターを取っておく。
        val reserved = summonReserve
        summonReserve = null

        recordActivation(inst, clauseIndex, controller)
        // 【制限】の召喚制限は、発動した時点で掛かる（無効にされても残る）。
        applyPlayLocks(effect.playLocksFor(clauseIndex), controller, inst)

        // 発動を宣言した時点で数える。ここから先（発動への誘発・相手の応答・効果そのもの）でカードが動いたら
        // （手札に戻された・伏せ直した…）、動いた先から片付けない（[CardInstance.timesMoved]）。応答の後で数えると、
        // 応答が手札に戻した魔法を、手札から墓地へ送っていた。
        val movesBefore = inst.timesMoved
        // 「この発動に対して効果を発動できない」は、発動を知らせる前から働く。
        val negated = withoutResponses(effect.noResponseFor(clauseIndex), controller) {
            emit(GameEvent(GameEventType.ACTIVATED, controller.index, inst, clauseIndex = clauseIndex))
            offerResponse(controller, "「${inst.card.name}」の発動", inst)
        }
        if (negated) {
            log("「${inst.card.name}」の発動は無効になった。", LogKind.NEGATE, controller, inst, shown = listOf(inst))
            signalNegated(inst, controller, NegatedAction.ACTIVATION)
            // 場を離れたあとの誘発なら、カードはもう離れた先にある。片付けない。
            if (!lastKnown) disposeNegated(inst, movesBefore)
            return Activation.DONE
        }

        // 「このカードの発動時に」処理する効果は、番号の効果より先に処理する。
        if (isCardActivation) runOnActivationClauses(effect, controller, inst)
        summonReserve = reserved
        runClause(clause, controller, inst)

        // 【発動後】の処理。省略時は魔法・罠なら墓地へ、モンスターならそのまま。
        // 効果自身がカードを動かしていたら（手札に戻した・セットし直した…）、そのままにしておく（[CardInstance.timesMoved]）。
        // 場を離れたあとの誘発（[lastKnown]）は、離れた先が墓地・除外ゾーンのときだけ、書いてある行き先へ動かす
        // （「破壊された場合…【発動後】除外する」）。手札・デッキへ離れたカードは、そこで片付けない。
        val after = effect.afterActivationFor(clauseIndex, inst.card.kind)
        val written = (clause.afterActivation ?: effect.afterActivation) != null
        val landed = locate(inst)?.zone
        val disposable = !lastKnown || landed == ZoneType.GRAVEYARD || landed == ZoneType.BANISHED
        if (disposable && inst.timesMoved == movesBefore) {
            disposeAfterActivation(inst, after, written, lastKnown)
        }
        return Activation.DONE
    }

    // =======================================================================
    // 儀式召喚
    // =======================================================================

    /** 儀式召喚で1体出すのに必要な数（レベルの合計、または体数）。 */
    private fun materialNeed(
        action: MaterialSummonAction,
        target: CardInstance,
        controller: PlayerState,
        source: CardInstance?
    ): Int =
        when (action.requirement) {
            MaterialRequirement.COUNT ->
                resolveValue(action.countValue ?: FixedValue(action.count), controller, source)
                    .coerceAtLeast(1)
            else -> target.card.level.coerceAtLeast(1)
        }

    /** [pool] から [need] を満たす組み合わせが作れるか。 */
    private fun canMeetMaterial(
        action: MaterialSummonAction,
        pool: List<CardInstance>,
        need: Int
    ): Boolean = when (action.requirement) {
        MaterialRequirement.COUNT -> pool.size >= need
        MaterialRequirement.LEVEL_OR_MORE -> pool.sumOf { it.card.level } >= need
        MaterialRequirement.LEVEL_EXACT -> exactLevelReachable(pool, need)
    }

    /** [pool] のいくつかのレベルの合計で、ちょうど [need] にできるか（0 ならできる）。小さな盤面向けに素直に調べる。 */
    private fun exactLevelReachable(pool: List<CardInstance>, need: Int): Boolean {
        if (need < 0) return false
        val reachable = BooleanArray(need + 1).also { it[0] = true }
        for (card in pool) {
            val level = card.card.level.coerceAtLeast(0)
            if (level == 0 || level > need) continue
            for (total in need downTo level) {
                if (reachable[total - level]) reachable[total] = true
            }
        }
        return reachable[need]
    }

    /**
     * 素材を1体ずつ選ばせるときの候補。[chosen] を選んだあとで、[pick] を加えても、残り（[rest]）から条件を
     * 満たせるものだけを出す。「レベルの合計がぴったり」で、合計を超えるものや、ぴったりにできなくなるものを
     * 選ばせない（選ぶと、発動もコストも済んだあとで「満たせなかった」になる。問い合わせはやめられない）。
     */
    private fun materialChoices(
        action: MaterialSummonAction,
        chosen: List<CardInstance>,
        remaining: List<CardInstance>,
        need: Int
    ): List<CardInstance> = when (action.requirement) {
        MaterialRequirement.COUNT -> remaining
        MaterialRequirement.LEVEL_OR_MORE -> remaining
        MaterialRequirement.LEVEL_EXACT -> {
            val left = need - chosen.sumOf { it.card.level }
            remaining.filter { pick ->
                val level = pick.card.level
                level in 1..left && exactLevelReachable(remaining.filter { it !== pick }, left - level)
            }
        }
    }

    /**
     * レベルを数える条件（「レベルの合計が〜以上／ちょうど」）か。そうなら、素材も出すモンスターも、
     * 発動する人が中身を知ってよいカード（[GameState.mayKnow]）でなければ使えない（[knownForMaterial]）。
     */
    private fun readsLevels(action: MaterialSummonAction): Boolean =
        action.requirement != MaterialRequirement.COUNT

    /**
     * [card] を、[controller] の儀式召喚の素材・出すモンスターとして数えてよいか。
     *
     * 体数だけの条件なら、どのカードでもよい（中身を読まない）。レベルを数える条件では、相手の裏側のモンスター・
     * 手札・デッキのような、発動する人が中身を知らないカードは使えない。使えるとすると、どのカードを候補に出すか
     * （「ぴったり」にできる素材だけを出す）や、発動できるかどうかが、見えないカードのレベルで変わり、それを見た
     * 人に裏側のカードのレベルが分かってしまう（決定14。攻撃できる相手を裏側の中身で変えないのと同じ）。
     */
    private fun knownForMaterial(action: MaterialSummonAction, card: CardInstance, controller: PlayerState): Boolean =
        !readsLevels(action) || (state.mayKnow(card, controller.index) && !unknownCard(card))

    /** [target] を出すときの素材の候補（出すモンスター自身は除く）。 */
    private fun materialPool(
        action: MaterialSummonAction,
        target: CardInstance,
        controller: PlayerState,
        source: CardInstance?
    ): List<CardInstance> =
        candidates(action.material, controller, source)
            .filter { it !== target && knownForMaterial(action, it, controller) }

    /** 出すモンスターの候補。素材の組み合わせが作れるものだけ。 */
    private fun materialTargets(
        action: MaterialSummonAction,
        controller: PlayerState,
        source: CardInstance?
    ): List<CardInstance> =
        candidates(action.summon, controller, source)
            .filter { knownForMaterial(action, it, controller) }
            .filter { canBeSpecialSummoned(it, controller, source) }
            .filter { target ->
                canMeetMaterial(action, materialPool(action, target, controller, source), materialNeed(action, target, controller, source))
            }

    /** 儀式召喚できる状態か。発動できるかの判定に使う。 */
    fun canMaterialSummon(
        action: MaterialSummonAction,
        controller: PlayerState,
        source: CardInstance?
    ): Boolean = query { canMaterialSummonNow(action, controller, source) }

    private fun canMaterialSummonNow(action: MaterialSummonAction, controller: PlayerState, source: CardInstance?): Boolean {
        if (controller.freeMonsterZones().isEmpty()) return false
        return materialTargets(action, controller, source).isNotEmpty()
    }

    private suspend fun runMaterialSummon(
        action: MaterialSummonAction,
        controller: PlayerState,
        source: CardInstance?
    ) {
        if (controller.freeMonsterZones().isEmpty()) {
            log("モンスターゾーンに空きが無いため特殊召喚できない。", LogKind.SUMMON, controller)
            return
        }
        val targets = materialTargets(action, controller, source)
        if (targets.isEmpty()) {
            log("特殊召喚できるモンスターがいない。", LogKind.SUMMON, controller)
            return
        }

        // 出すモンスターを先に選び、そのモンスターに合わせて素材の候補を絞る。
        val target = askCards(controller.index, "特殊召喚するモンスターを選択", targets, 1, 1, PromptInfo(source = source, action = action))
            .firstOrNull { picked -> targets.any { it === picked } } ?: return
        if (state.finished) return

        val need = materialNeed(action, target, controller, source)
        val chosen = mutableListOf<CardInstance>()
        var remaining = materialPool(action, target, controller, source)

        // 条件を満たすまで1体ずつ選ばせる。AI もこの形なら順に選べる。毎回、まだ条件を満たせる候補だけを出す。
        // 1回ごとに候補が1枚減るので、選べる回数は最初の候補の数まで。上限は最初に決めておく（ループの中で
        // remaining.size を見ると、選ぶたびに上限も減り、3体全部が要る召喚が2回で打ち切られていた）。
        val limit = remaining.size
        var guard = 0
        while (guard++ < limit && !meetsMaterial(action, chosen, need)) {
            val offered = materialChoices(action, chosen, remaining, need)
            if (offered.isEmpty()) break
            val label = when (action.requirement) {
                MaterialRequirement.COUNT ->
                    "素材にするカードを選択（あと${need - chosen.size}枚）"

                else -> {
                    val short = need - chosen.sumOf { it.card.level }
                    "素材にするカードを選択（レベル合計あと$short）"
                }
            }
            val picked = askCards(controller.index, label, offered, 1, 1, PromptInfo(source = source, action = action))
                .firstOrNull { p -> offered.any { it === p } } ?: break
            chosen += picked
            remaining = remaining.filter { it !== picked }
        }
        if (state.finished) return

        if (!meetsMaterial(action, chosen, need)) {
            log("素材の条件を満たせなかったため特殊召喚できない。", LogKind.SUMMON, controller, target)
            return
        }

        // 素材の出来事（墓地へ送られた・除外された・場を離れた）は、召喚し終えてから起こす。
        val materialEvents = chosen.flatMap { material ->
            val origin = locate(material)?.zone
            val wasPublic = !isHidden(material)
            val events = relocate(material, action.destination)
            if (action.destination == MoveDestination.HAND) signalAddedToHand(material, origin, wasPublic)
            events
        }

        val zone = controller.freeMonsterZones().firstOrNull()
        if (zone == null) {
            log(
                "${controller.name}は${chosen.size}体を${action.destination.label}が、" +
                    "モンスターゾーンに空きが無いため特殊召喚できない。",
                    LogKind.SUMMON, controller, *chosen.toTypedArray()
            )
            if (materialEvents.isNotEmpty()) emit(*materialEvents.toTypedArray())
            return
        }
        val choices = action.choices
        val position = if (choices.size <= 1) {
            choices.first()
        } else {
            val picked = askOption(
                controller.index,
                "${state.nameFor(target, controller.index)}を出す表示形式を選択",
                choices.map { it.label },
                PromptInfo(PromptPurpose.CHOOSE_POSITION, target)
            )
            choices[picked.coerceIn(choices.indices)]
        }

        val from = putIntoMonsterZone(target, controller, zone, source)
        applyPosition(target, position)
        // 表示形式が決まってから書く。裏側で出したなら、名前は書かない。
        log(
            "${controller.name}は${chosen.size}体を${action.destination.label}、" +
                if (target.faceDown) "モンスターを裏側守備表示で特殊召喚した。"
                else "「${target.card.name}」を特殊召喚した。",
            LogKind.SUMMON, controller, target, *chosen.toTypedArray(),
            // 名前を書くのは出したモンスターだけ。素材は、同じ名前でも行き先の決まりどおりに伏せる。
            shown = if (target.faceDown) emptyList() else listOf(target)
        )
        emit(*(materialEvents + summonEvents(target, controller.index, from?.zone)).toTypedArray())
    }

    /**
     * 特殊召喚した [target] の出来事（特殊召喚された・召喚された）。裏側で出したなら、出来事のカードは見えないまま
     * （[GameEvent.cardHidden]）：同じ出来事の前の誘発（素材の「墓地へ送られた場合」など）がそのモンスターを手札・デッキへ
     * 戻すと、場に無いので字幕が名前を出し、自分の「特殊召喚された場合」が戻った先から発動して名前が出た（レビュー b6
     * 第9回の F9-8）。字幕は見えない出来事のカードを伏せ（[announce]）、誘発は裏側だったカードとして判定する（[dispatchInner]）。
     */
    private fun summonEvents(target: CardInstance, playerIndex: Int, from: ZoneType?): List<GameEvent> {
        val hidden = target.faceDown
        return listOf(
            GameEvent(GameEventType.SPECIAL_SUMMONED, playerIndex, target, from = from, cardHidden = hidden),
            GameEvent(GameEventType.SUMMONED, playerIndex, target, from = from, cardHidden = hidden)
        )
    }

    /** トークンを特殊召喚する。 */
    private suspend fun runCreateToken(
        action: CreateTokenAction,
        controller: PlayerState,
        source: CardInstance?
    ) {
        val def = state.tokenDefs.firstOrNull { it.id == action.tokenCardId }
        if (def == null) {
            log("出すトークンが見つからない。", LogKind.SUMMON, controller)
            return
        }
        val destination = primaryPlayer(action.controller, controller)
        val created = mutableListOf<CardInstance>()
        val howMany = resolveValue(action.countSpec, controller, source).coerceAtLeast(0)
        // 空きが無くなったら、そこで終える（1体ごとに「空きが無い」を書き続けると、大きな数で止まらなくなる）。
        // 召喚の制限も、同じトークンなら次の1体にも同じように掛かるので、1度で終える。
        for (made in 0 until howMany) {
            if (state.finished) break
            val zone = destination.freeMonsterZones().firstOrNull()
            if (zone == null) {
                log("モンスターゾーンに空きが無いためトークンを出せない。", LogKind.SUMMON, destination)
                break
            }
            val token = CardInstance(newId(), def)
            token.ownerIndex = destination.index
            if (!summonAllowed(token, destination, SummonKind.SPECIAL)) {
                log("召喚の制限によりトークンを出せない。", LogKind.SUMMON, destination, token)
                break
            }
            destination.monsterZones[zone] = token
            val choices = action.choices
            val position = if (choices.size <= 1) {
                choices.first()
            } else {
                val picked = askOption(
                    controller.index,
                    "「${def.name}」を出す表示形式を選択",
                    choices.map { it.label },
                    PromptInfo(PromptPurpose.CHOOSE_POSITION, token)
                )
                choices[picked.coerceIn(choices.indices)]
            }
            applyPosition(token, position)
            token.summonedOnTurn = state.turn
            created += token
            log("${destination.name}は「${def.name}」を特殊召喚した。", LogKind.SUMMON, destination, token)
        }
        lastAffected = created
        created.forEach {
            emit(
                GameEvent(GameEventType.SPECIAL_SUMMONED, destination.index, it),
                GameEvent(GameEventType.SUMMONED, destination.index, it)
            )
        }
    }

    private fun meetsMaterial(
        action: MaterialSummonAction,
        chosen: List<CardInstance>,
        need: Int
    ): Boolean = when (action.requirement) {
        MaterialRequirement.COUNT -> chosen.size >= need
        MaterialRequirement.LEVEL_OR_MORE -> chosen.sumOf { it.card.level } >= need
        MaterialRequirement.LEVEL_EXACT -> chosen.sumOf { it.card.level } == need
    }

    /**
     * 魔法・罠ゾーンにカードを置く。置けた枚数分だけ true を返す。
     */
    private fun placeIntoSpellTrapZone(
        targets: List<CardInstance>,
        controller: PlayerState,
        faceDown: Boolean
    ): Boolean {
        var placedAny = false
        for (target in targets) {
            if (target.card.kind == CardKind.MONSTER) continue
            val zone = controller.freeSpellTrapZones().firstOrNull()
            if (zone == null) {
                log("魔法・罠ゾーンに空きが無い。", LogKind.NOTE, controller)
                break
            }
            val origin = putIntoSpellTrapZone(target, controller, zone, faceDown)
            // 伏せたカードの名前は、相手にも見えるログには書かない（手札から伏せるときと同じ文にする）。
            log(
                if (faceDown) "${controller.name}はカードを1枚セットした。"
                else "${controller.name}は「${target.card.name}」を魔法・罠ゾーンに表側で置いた。",
                if (faceDown) LogKind.SET else LogKind.MOVE, controller, target,
                shown = if (faceDown) emptyList() else listOf(target)
            )
            if (faceDown) signalSet(target, controller, origin, ZoneType.SPELL_TRAP_ZONE)
            placedAny = true
        }
        return placedAny
    }

    /**
     * カードを裏向きで置いたことを画面に知らせる（[BoardSignalKind.SET]）。置いたあとに呼ぶ。
     * 字幕の文はプレイヤーの名前だけ（カードの名前は書かない）。
     */
    private fun signalSet(inst: CardInstance, controller: PlayerState, from: ZoneType?, to: ZoneType) {
        state.signal(
            BoardSignalKind.SET, controller.name,
            card = inst, playerIndex = controller.index, from = from, to = to
        )
    }

    /** 置いたカードを、置く前の場所（[origin] の領域の同じ位置）へ戻す。 */
    private fun putBack(inst: CardInstance, origin: CardLocation) {
        removeFromCurrent(inst) ?: return
        inst.faceDown = false
        val list = when (origin.zone) {
            ZoneType.HAND -> origin.player.hand
            ZoneType.DECK -> origin.player.deck
            ZoneType.GRAVEYARD -> origin.player.graveyard
            ZoneType.BANISHED -> origin.player.banished
            else -> null
        }
        if (list != null) list.add(origin.index.coerceIn(0, list.size), inst)
        else origin.player.graveyard.add(inst)
    }

    /**
     * 【発動後】の指定に従って、発動し終えたカードを片付ける。
     *
     * 動かしたら出来事も起こす（「このカードが墓地へ送られた場合」が、発動を終えた魔法でも起きる）。墓地へ行くのは
     * 魔法・罠のいつもの片付けなので、画面への合図は出さない（[BoardSignalKind] の決まり）。手札・デッキへ戻る・
     * 除外されるのは、いつもと違う行き先なので合図を出す。
     *
     * 墓地・除外ゾーンで使ったカードも、書いてある行き先（除外する・手札に戻す・デッキに戻す）へ動かす。ヘルプの
     * 【発動後】は「使ったあと、そのカードをどうするか」で、墓地の効果に「除外する」と書けば、使うたびに墓地に残って
     * 毎ターン使える、にはならない。省略時の決まり（魔法・罠は墓地へ、モンスターはそのまま）も同じ：除外ゾーンで使った
     * 魔法・罠は墓地へ行く（墓地で使ったものは、もう墓地にある）。除外ゾーンで「除外されたことへの誘発」を処理しただけの
     * カード（[lastKnown]）を墓地へ送るのは、「墓地へ送る」と書いてあるとき（[written]）だけ。
     */
    private suspend fun disposeAfterActivation(
        inst: CardInstance,
        after: AfterActivation,
        written: Boolean = false,
        /** 場を離れたカード自身の誘発を、離れた先で処理したのか（[GameEngine.leftFrom]）。そこで使ったのではない。 */
        lastKnown: Boolean = false
    ) {
        val zone = locate(inst)?.zone ?: return
        if (zone == ZoneType.GRAVEYARD || zone == ZoneType.BANISHED) {
            val to = when (after) {
                AfterActivation.BANISH -> MoveDestination.BANISHED
                AfterActivation.TO_HAND -> MoveDestination.HAND
                AfterActivation.TO_DECK -> MoveDestination.DECK_TOP
                // 除外ゾーンで使った魔法・罠は、書かなくても墓地へ（ヘルプ「書かなければ、魔法・罠は墓地へ」。レビュー b4 の
                // R3-5：書かないと除外ゾーンに残り、【制限】が無ければ1ターンに何度でも使えた）。除外されたことへの誘発を
                // 除外ゾーンで処理したカード（[lastKnown]）は、そこで使ったのではないので、書いてあるときだけ。
                AfterActivation.TO_GRAVE -> MoveDestination.GRAVEYARD.takeIf {
                    written || (!lastKnown && inst.card.kind != CardKind.MONSTER)
                }
                AfterActivation.STAY_ON_FIELD -> null
            } ?: return
            // もう行き先にある（除外ゾーンで使ったカードを「除外する」）。
            val already = (to == MoveDestination.BANISHED && zone == ZoneType.BANISHED) ||
                (to == MoveDestination.GRAVEYARD && zone == ZoneType.GRAVEYARD)
            if (already) return
            val events = relocate(inst, to)
            // 墓地・除外ゾーンのカードは誰にでも見えていたので、手札に加えた合図に名前を出してよい。
            if (to == MoveDestination.HAND) signalAddedToHand(inst, zone, wasPublic = true)
            if (events.isNotEmpty()) emit(*events.toTypedArray())
            return
        }
        val onFieldOrHand =
            zone == ZoneType.SPELL_TRAP_ZONE || zone == ZoneType.MONSTER_ZONE || zone == ZoneType.HAND
        if (!onFieldOrHand) return

        when (after) {
            AfterActivation.TO_GRAVE -> relocateNow(inst, MoveDestination.GRAVEYARD, quiet = true)
            AfterActivation.BANISH -> relocateNow(inst, MoveDestination.BANISHED)
            AfterActivation.TO_HAND -> relocateNow(inst, MoveDestination.HAND)
            AfterActivation.TO_DECK -> relocateNow(inst, MoveDestination.DECK_TOP)
            AfterActivation.STAY_ON_FIELD ->
                // 手札で発動した魔法・罠は場に残れない（手札にも残せない）ので、その場合だけ墓地へ送る。
                // モンスターは、手札で発動した効果でも「そのまま」手札に残る（ヘルプの「書かなければ…モンスターはそのまま」）。
                if (zone == ZoneType.HAND && inst.card.kind != CardKind.MONSTER) {
                    relocateNow(inst, MoveDestination.GRAVEYARD, quiet = true)
                }
        }
    }

    /**
     * 発動を無効にされたカードの片付け。「無効にし、そのカードを破壊する」（[NegateAction]）の「破壊する」。
     *
     * 場か手札にあるカードは、魔法・罠でもモンスターでも破壊する（「破壊された場合」が起き、「効果では破壊されない」が
     * 働く）。墓地・除外ゾーンで使った効果のカードは、そこでは破壊できないので動かさない。発動を宣言してから
     * （[movesBefore]）応答などがカードを動かしていたら（手札に戻した…）、動いた先では何もしない。
     * 破壊されずに場に残った魔法・罠（破壊されない耐性）は、発動を終えたカードとしていつものように墓地へ送る。
     */
    private suspend fun disposeNegated(inst: CardInstance, movesBefore: Int) {
        if (inst.timesMoved != movesBefore) return
        when (locate(inst)?.zone) {
            ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.HAND -> destroy(inst)
            else -> Unit
        }
        if (inst.card.kind != CardKind.MONSTER && inst.timesMoved == movesBefore) {
            disposeAfterActivation(inst, AfterActivation.TO_GRAVE)
        }
    }

    /**
     * 相手に伏せ罠での応答を許す。無効化する罠が発動されたら true を返す。
     */
    private suspend fun offerResponse(
        activator: PlayerState,
        description: String,
        subject: CardInstance? = null,
        kind: PromptTriggerKind = PromptTriggerKind.ACTIVATION,
        target: CardInstance? = null,
        directAttack: Boolean = false
    ): Boolean {
        if (responseDepth > 0 || state.finished) return false
        val responder = state.opponentOf(activator)
        if (!canRespondNow(responder)) {
            log("この発動に対しては効果を発動できない。", LogKind.RULE, responder)
            return false
        }
        // 「このターンは応答しない」としているプレイヤーには、聞かずに先へ進む。
        if (interaction.skipsResponses(responder.index)) return false
        // 何に対する応答かを、文面とは別にデータでも渡す。
        val info = PromptInfo(
            purpose = PromptPurpose.RESPONSE,
            subject = subject,
            trigger = PromptTrigger(
                kind = kind,
                playerIndex = activator.index,
                // 発動は公開されている（手札で発動したカードも）。召喚・攻撃のカードは見えるものだけ。
                card = subject?.takeIf { kind == PromptTriggerKind.ACTIVATION || shownTo(responder, it) },
                target = target?.takeIf { shownTo(responder, it) },
                directAttack = directAttack,
                summary = description
            )
        )
        // 応答の発動も、この操作の発動の数に入れる。上限まで発動したら、もう聞かない（[activationBudgetLeft]）。打ち切りの
        // 1行は、次に発動しようとした誘発・効果が書く（いま発動している効果への応答だけを、黙って飛ばす）。
        if (triggersInOperation >= MAX_TRIGGERS_PER_OPERATION) return false
        // コストの選択でやめたら、もう一度この問い合わせに戻る（別のカードを選び直せる）。
        // 同じ答えを返し続ける相手で回り続けないよう、戻る回数には上限を置く。
        var reoffers = 0
        offeringResponse++
        // 応答は誘発ではないので、いま処理している誘発の出来事（[currentTrigger]）は見せない。応答できるカードの一覧も、
        // 応答の発動も、出来事の無い盤面で見る。見せていたので、ふだんは発動できない「その出来事のカードを破壊する」罠が、
        // 相手の誘発への応答のときだけ発動でき、その誘発の出来事のカード（召喚されたばかりのモンスター）を破壊していた
        // （レビュー b5 の F5-9）。外の効果の「直前の処理で扱ったカード」も、応答の処理で変えさせない。
        val outerTrigger = currentTrigger
        val outerAffected = affected
        currentTrigger = null
        try {
            val prompt = "$description に対してカードを発動しますか？（発動しない場合はそのまま決定）"
            while (true) {
                val cards = respondableCards(responder)
                if (cards.isEmpty()) {
                    // 応答できるカードが無くても、窓が来たことは知らせる（持っているカードに関わらず：決定 D3）。
                    if (reoffers == 0) noChoiceWindow(responder.index, prompt, info)
                    return false
                }

                val chosen = askCards(responder.index, prompt, cards, 0, 1, info)
                val card = chosen.firstOrNull() ?: return false

                // 無効にするかどうかは、カードに書いてあるかではなく、選ばれた効果が
                // 「無効にする」を実際に処理したかで決める（[NegateAction] の処理が知らせる）。
                responseDepth++
                respondingWith = card
                negationRequested = false
                val outcome = try {
                    tryActivate(card, responder, cancellable = true, responding = true)
                } finally {
                    responseDepth--
                    respondingWith = null
                }
                val negated = negationRequested
                negationRequested = false
                if (outcome != Activation.CANCELLED) triggersInOperation++
                if (outcome == Activation.CANCELLED && reoffers++ < MAX_RESPONSE_REOFFERS) continue
                // 発動しなかったのなら、相手の行動は無効にならない。
                val result = outcome == Activation.DONE && negated
                // 画面の「無効」の合図に、無効にしたカードを添えるため。
                lastNegator = if (result) card else null
                return result
            }
        } finally {
            offeringResponse--
            currentTrigger = outerTrigger
            affected = outerAffected
        }
    }

    /**
     * 相手の行動に割り込んで発動できるカードの一覧。
     *
     * セットしてある罠と、【場所】にフィールド以外を書いた効果
     * （手札誘発や、墓地・除外ゾーンから発動する効果）が対象になる。
     */
    fun respondableCards(responder: PlayerState): List<CardInstance> = query { knownTo(responder) { respondableCardsNow(responder) } }

    private fun respondableCardsNow(responder: PlayerState): List<CardInstance> {
        val pool = responder.spellsAndTraps + responder.hand +
            responder.monsters + responder.graveyard + responder.banished

        // 選べるものは、応答として発動するときと同じ（[activationChoices]）。
        return pool.filter { inst -> activationChoices(inst, responder, responding = true).isNotEmpty() }
    }

    // =======================================================================
    // 誘発効果（イベント条件を持つ効果）
    // =======================================================================

    /**
     * 出来事を盤面に知らせ、条件が一致した誘発効果を発動させる。
     *
     * 任意（発動できる）の効果は確認を取り、強制（発動する）の効果はそのまま
     * 発動する。効果が効果を呼ぶ連鎖は [triggerDepth] で打ち切る。
     */
    private suspend fun emit(vararg events: GameEvent) {
        // コストを払っている最中に出来事が起きたら、その支払いはもう元に戻さない。溜めておいた合図を先に出す。
        releaseCostSignals()
        // 同じく、溜めておいたコストの出来事（先に払ったコストで動いたカード）を、起きた順に先に起こす。
        heldCostEvents?.takeIf { it.isNotEmpty() }?.let { held ->
            val pending = held.toList()
            held.clear()
            emitEach(pending)
        }
        emitEach(events.asList())
    }

    private suspend fun emitEach(events: List<GameEvent>) {
        startOperationIfOutermost()
        // いちばん外側の出来事から数え直す（打ち切りのログは、1つの操作の中で1度だけ書く）。
        if (triggerDepth == 0) chainCutNoted = false
        // 「破壊された・墓地へ送られた・場を離れた」のように1枚の移動で重なる出来事は、
        // 画面には最初の1つだけ見せる。
        val shownLeaving = mutableSetOf<CardInstance>()
        // 同時に起きた出来事（特殊召喚された・召喚された、など）に答えるのは、そのときにいた場所にまだあるカード。
        val places = placesNow()
        for (raw in events) {
            if (state.finished) return
            // 出来事の側で原因を指定していなければ、いま処理中の原因を付ける。
            val event =
                if (raw.cause != EventCause.UNKNOWN) raw
                else raw.copy(
                    cause = causeKind,
                    causePlayer = causePlayer,
                    sourceCard = raw.sourceCard ?: causeSource
                )
            // 出来事そのものは、連鎖の深さに関係なく必ず残し、画面にも見せる。打ち切るのは、それで起きる誘発だけ
            // （カードは実際に動いたので、音も演出も「〜したターン」の記録も要る）。
            state.eventsThisTurn += event
            announce(event, shownLeaving)
            if (triggerDepth >= MAX_TRIGGER_DEPTH) {
                if (!chainCutNoted) {
                    chainCutNoted = true
                    log("効果が続けて起きすぎたため、ここから先の誘発効果は発動しない。", LogKind.RULE)
                }
                continue
            }
            // ターンプレイヤーでない人は、この出来事への誘発（手札・伏せたカードの「〜できる」効果も）を聞かれたかも
            // しれない。その誘発は、出来事の処理のいちばん最後に（ターンプレイヤーの誘発とその中の問い合わせの後に）
            // 聞かれる。最後に聞かれたのがその人でなければ、選べるものの無い窓を知らせる（決定 D3：2人で1台の厳しい窓では、
            // 誘発を聞かれたときと同じく端末を渡すので、覆いで手札の誘発が分からない）。「処理の間に1度でも聞かれたか」で
            // 見ていたので、ターンプレイヤーの誘発の中の窓（その発動への応答）で聞かれた後に、ターンプレイヤーが
            // 「〜することができる」を聞かれると、手札に誘発があるときだけ、その後にもう1度端末が渡った（レビュー b7
            // 第10回の R10-1）。
            val other = state.nonTurnPlayer
            val mover = state.turnPlayer
            val seqBefore = promptSeq
            val turn = state.turn
            triggerDepth++
            try {
                dispatch(event, places)
            } finally {
                triggerDepth--
            }
            val otherLast = lastPromptSeq[other.index]
            val askedLast = otherLast > seqBefore && otherLast > lastPromptSeq[mover.index]
            if (!askedLast && state.turn == turn && couldTrigger(other, event)) {
                noChoiceWindow(
                    other.index, "ここで発動できる効果はありません。",
                    PromptInfo(purpose = PromptPurpose.OPTIONAL_TRIGGER, trigger = triggerOf(event, other))
                )
            }
        }
    }

    /**
     * [player] が [event] への誘発を聞かれえたか。見えている決まりだけで決める（持っているカードは見ない）：「この発動に
     * 対して効果を発動できない」の間の発動や、この操作で誘発を使い切った後は、誰も聞かれない。
     */
    private fun couldTrigger(player: PlayerState, event: GameEvent): Boolean =
        !state.finished && triggersInOperation < MAX_TRIGGERS_PER_OPERATION &&
            !(event.type == GameEventType.ACTIVATED && !canRespondNow(player))

    /** 連鎖の深さの上限で誘発を打ち切ったことを、この操作の中でもうログに書いたか。 */
    private var chainCutNoted = false

    /**
     * 出来事を画面向けの合図に変える。演出と音はこれを見て出す。
     *
     * [shownLeaving] は同じ移動で重なる出来事を1つにまとめるためのもの。
     */
    private fun announce(event: GameEvent, shownLeaving: MutableSet<CardInstance>? = null) {
        // 合図にしない出来事（発動を終えた魔法・罠が墓地へ行く）。
        if (event.quiet) return
        val card = event.card
        val kind = when (event.type) {
            GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED ->
                BoardSignalKind.SUMMONED

            GameEventType.ACTIVATED -> BoardSignalKind.ACTIVATED
            GameEventType.ATTACK_DECLARED -> BoardSignalKind.ATTACK
            GameEventType.TARGETED -> BoardSignalKind.TARGETED
            // 破壊されたカードが「墓地へ送られる代わりに」で手札・デッキ・除外ゾーンへ行ったなら、画面には実際に
            // 行った先を見せる（墓地へ飛ぶ演出で、手札にあるカードを見せない）。
            GameEventType.DESTROYED -> when (card?.let { locate(it)?.zone }) {
                ZoneType.HAND, ZoneType.DECK -> BoardSignalKind.RETURNED
                ZoneType.BANISHED -> BoardSignalKind.BANISHED
                else -> BoardSignalKind.DESTROYED
            }
            GameEventType.SENT_TO_GRAVEYARD -> BoardSignalKind.SENT_TO_GRAVEYARD
            GameEventType.BANISHED -> BoardSignalKind.BANISHED
            // 手札・デッキへ戻ったときは、これだけが来る。行き先で見せ方を変える。
            GameEventType.LEFT_FIELD -> when (card?.let { locate(it)?.zone }) {
                ZoneType.GRAVEYARD -> BoardSignalKind.SENT_TO_GRAVEYARD
                ZoneType.BANISHED -> BoardSignalKind.BANISHED
                ZoneType.HAND, ZoneType.DECK -> BoardSignalKind.RETURNED
                null -> BoardSignalKind.VANISHED
                else -> return
            }

            GameEventType.DAMAGE_TAKEN -> BoardSignalKind.DAMAGE
            GameEventType.LIFE_RECOVERED -> BoardSignalKind.RECOVER
            GameEventType.CARD_DRAWN -> BoardSignalKind.DRAW
            // 「召喚・特殊召喚された」は上の2つと重なるので出さない。
            else -> return
        }
        if (kind.isLeaving && card != null && shownLeaving != null) {
            if (!shownLeaving.add(card)) return
        }
        val who = state.players.getOrNull(event.playerIndex)?.name.orEmpty()
        // 字幕に出る文なので、伏せてあるカードの名前は入れない（裏側で特殊召喚したときなど）。
        // 見えないまま見えない場所へ動いたカード（伏せカードが手札・デッキへ戻った）や、
        // 手札・デッキで対象になったカードも同じ。発動したカードは発動を見せているので名前を出す。
        // 決まりは Visibility.kt（[GameState.isPublic]）。動いた出来事では、動く前に見えていたカードなら名前を出してよい。
        val masked = card != null && event.type != GameEventType.ACTIVATED && isHidden(card) &&
            (isOnField(card) || event.cardHidden || kind == BoardSignalKind.TARGETED)
        val what = card?.let { if (masked) maskedCaption(it, kind) else "「${it.card.name}」" } ?: who
        // 攻撃宣言では、攻撃された側のモンスターを添える（直接攻撃なら無し）。
        val target = if (event.type == GameEventType.ATTACK_DECLARED) {
            event.sourceCard?.takeIf { it !== card && state.nonTurnPlayer.monsters.any { m -> m === it } }
        } else null
        val player = state.players.getOrNull(event.playerIndex)
        val lifeBefore = when (kind) {
            BoardSignalKind.DAMAGE -> player?.let { it.life + event.amount }
            BoardSignalKind.RECOVER -> player?.let { it.life - event.amount }
            else -> null
        }
        val detail = when (kind) {
            BoardSignalKind.RETURNED ->
                if (card?.let { locate(it)?.zone } == ZoneType.DECK) "$what（デッキへ）"
                else "$what（手札へ）"

            else -> what
        }
        state.signal(
            kind = kind,
            text = detail,
            card = card,
            playerIndex = event.playerIndex,
            amount = event.amount,
            target = target,
            lifeBefore = lifeBefore,
            // 戻った先。演出は文を読まずにこれで飛ばす先を決める。
            to = if (kind == BoardSignalKind.RETURNED) card?.let { locate(it)?.zone } else null,
            cards = event.cards,
            // 字幕に名前を書いたカード（表のまま手札へ戻ったものなど、動く前に見えていたもの）は、誰に見せてもよい。
            // 印と字幕が食い違うと、名前は出ているのに表を描かない、が起きる。
            cardHiddenFrom = if (card != null && !masked) emptySet() else null
        )
    }

    /**
     * 字幕で名前を伏せるときの呼び名。場の裏側のカード（伏せたまま手札・デッキへ戻ったものも）は
     * 「裏側のカード」、手札やデッキで対象になったカードは「手札のカード」「デッキのカード」。
     */
    private fun maskedCaption(card: CardInstance, kind: BoardSignalKind): String =
        if (kind != BoardSignalKind.TARGETED) "裏側のカード"
        else when (locate(card)?.zone) {
            ZoneType.HAND -> "手札のカード"
            ZoneType.DECK -> "デッキのカード"
            else -> "裏側のカード"
        }

    /**
     * 出来事が起きたときの、各カードの場所の印（そのときの [CardInstance.timesMoved]）と、場で裏側だったカード。
     * 誘発の候補を、そのときにそこにあって、まだ動いていないカードに絞り（[dispatchInner]）、裏側だったカードは、その後
     * 表になっても、裏側のカードとして判定する（[gateBefore]）。
     */
    private class EventPlaces(
        private val moves: java.util.IdentityHashMap<CardInstance, Int>,
        private val faceDown: Set<CardInstance>
    ) {
        /** [card] が、出来事のときにいた場所に、動かずにまだあるか。 */
        fun stillThere(card: CardInstance): Boolean = moves[card] == card.timesMoved

        /** [card] が、出来事のとき場で裏側だったか。 */
        fun wasFaceDown(card: CardInstance): Boolean = card in faceDown
    }

    /**
     * いま、各カードがどこにあるか・場で裏側か（[EventPlaces]）。デッキは見ない（デッキのカードは自分自身の出来事にしか
     * 答えない）。出来事が起きたときに取る。
     */
    private fun placesNow(): EventPlaces {
        val moves = java.util.IdentityHashMap<CardInstance, Int>()
        val faceDown = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        for (player in state.players) {
            for (card in player.monsterZones) if (card != null) {
                moves[card] = card.timesMoved
                if (card.faceDown) faceDown += card
            }
            for (card in player.spellTrapZones) if (card != null) {
                moves[card] = card.timesMoved
                if (card.faceDown) faceDown += card
            }
            for (card in player.hand) moves[card] = card.timesMoved
            for (card in player.graveyard) moves[card] = card.timesMoved
            for (card in player.banished) moves[card] = card.timesMoved
        }
        return EventPlaces(moves, faceDown)
    }

    private suspend fun dispatch(event: GameEvent, places: EventPlaces) {
        val previousTrigger = currentTrigger
        // 誘発した効果は、自分の「直前の処理で扱ったカード」を数え直す（[runClauseInner]）。誘発が終わったら、外側の分に
        // 戻す（それは「1つの効果の中だけで見る」もの）。戻さないと、「破壊し、破壊した数だけ〜」の途中で破壊されたカードの
        // 誘発が起きると、後の手順がその誘発の扱ったカードを数え、コストの「見せた場合」の誘発が起きると、後のコストが
        // 見積もりと違うカードを数えて断られていた（F4-8）。払っている最中なら、効果をまたいで残る方（[lastHandled]）も、
        // 見積もりと同じに保つ（払い終えたら、見せたカードになる：[payCostsShown]）。
        val outerAffected = affected
        val outerHandled = if (costShown != null) lastHandled else null
        currentTrigger = event
        try {
            dispatchInner(event, places)
        } finally {
            currentTrigger = previousTrigger
            affected = outerAffected
            if (outerHandled != null) lastHandled = outerHandled
        }
    }

    /**
     * [event] に答える誘発効果を、ターンプレイヤー側から順に発動させる。[places] は出来事が起きたときのカードの場所（[placesNow]）。
     *
     * 答えるのは、出来事が起きたときにいた場所にまだあるカード（自分自身が場を離れた・召喚された出来事は、離れる前・召喚された
     * 場所で判定する：[leftFrom]・[summonedSelf]）。いまの場所で判定していたので、ターンプレイヤーの誘発が相手の場から墓地・
     * 手札へ動かしたカードが、まだ場にいたときの出来事に、動いた先から答えていた（手札に戻された警告の妖精が、その特殊召喚に
     * 手札から答えて、召喚されたモンスターを破壊した。レビュー b5 の F5-5）。
     */
    private suspend fun dispatchInner(event: GameEvent, places: EventPlaces) {
        // ターンプレイヤー側から順に見る。解決中に盤面が変わるので控えを取る。
        val order = listOf(state.turnPlayer, state.nonTurnPlayer)
        // 誘発の処理の中でターンが進んだら、その出来事への残りの誘発は聞かない（前のターンの出来事の誘発を、
        // 次のプレイヤーのターンに起こさない）。
        val turn = state.turn
        // 与えられた効果の下調べ（[GrantHint]）。発動で盤面が変わったら作り直す。
        var grants: GrantHint? = null
        for (player in order) {
            // 「この発動に対して効果を発動できない」の間は、発動への誘発も止める。
            if (event.type == GameEventType.ACTIVATED && !canRespondNow(player)) continue
            // 除外ゾーンのカードも見る（「除外された場合」や、【場所】に除外ゾーンを書いた誘発効果）。
            // 場を離れてどこにも無くなったカード（ゲームから取り除かれたトークン）は、その出来事のときに操っていた
            // プレイヤーのカードとして、自分自身が離れたことへの誘発だけを見る（「このカードがフィールドを離れた場合」）。
            // 離れる前の場所で判定するのは、ほかのカードと同じ（[leftFrom]）。
            // 自分自身の出来事（場を離れた・召喚された）なら、どこへ行ったカードも見る。召喚されたトークンがその出来事の
            // 前に取り除かれた場合も同じ（「このカードが召喚された場合」）。
            val ownEvent = event.type in LEAVING_EVENTS || event.type in SUMMON_EVENTS
            val vanished = event.card?.takeIf {
                ownEvent && event.playerIndex == player.index && locate(it) == null
            }
            // デッキへ戻ったカードも、自分自身の出来事にだけは答える（[leftFrom]・[summonedSelf] が、離れる前の場所で
            // 判定し、戻った先で処理する）。手札へ戻ったカードは誘発するのに、デッキへ戻すと「このカードがフィールドを
            // 離れた場合」も、応答で戻された「このカードが召喚された場合」も起きなかった。デッキのほかのカードは見ない。
            val inDeck = event.card?.takeIf { card -> ownEvent && player.deck.any { it === card } }
            val candidates = (
                player.monsters + player.spellsAndTraps + player.hand + player.graveyard + player.banished +
                    listOfNotNull(vanished, inDeck)
                ).toList()

            for (inst in candidates) {
                // 自分自身の出来事でなければ、出来事のときにいた場所にまだあるカードだけ。
                val selfEvent = ownEvent && event.card === inst
                fun stillThere() = selfEvent || places.stillThere(inst)
                if (!stillThere()) continue
                // 下調べ：書いてある中身だけで、この種類の出来事に誘発しようがないカードは調べない。1枚動くたびに
                // 出来事が起きるので、デッキを墓地へ送るような大きな移動では、ここが重かった（カードごと・効果ごとに
                // いま働く永続効果を求め直していた）。
                val hint = grants ?: grantHint(event.type).also { grants = it }
                if (!mayTriggerOn(inst, event.type, hint)) continue
                listenersChecked++
                val listed = effectOf(inst) ?: continue
                // 与えられた効果は印で順に見る（[clauseKeyOf]）。前の効果が与える効果を増やしたり消したりすると、番号がずれる。
                // 自前の効果は前に並ぶので、番号のまま。
                val slots = ClauseSlots(inst, listed)
                for (slot in listed.clauses.indices) {
                    if (state.finished || state.turn != turn) return
                    // 前の効果（同じカードの別の番号も）が、このカードを動かしたなら、もう答えない。
                    if (!stillThere()) break
                    // 与える効果が消えていれば、その与えられた効果はもう無い。
                    val index = slots.indexNow(slot) ?: continue
                    val effect = slots.effectNow() ?: break
                    val clause = effect.clauses.getOrNull(index) ?: continue
                    // この操作の中で一度「発動しない」と答えた任意の効果は、もう聞かない（[declinedInOperation]）。
                    val optional = clause.mode == ActivationMode.OPTIONAL
                    if (optional && declineKey(inst, index) in declinedInOperation) continue
                    // 出来事のとき場で裏側だったカードは、前の誘発で表になっていても、裏側のカードとして判定する（レビュー b5 の
                    // F6-5：裏側で答えられなかったモンスターが、同じ出来事に答える前の誘発で表にされ、その出来事に答えていた）。
                    // 裏側で出した自分自身の召喚の出来事も、裏側のカードとして判定する（場を離れていても：F9-8）。
                    val faceDownThen = if (selfEvent) event.type in SUMMON_EVENTS && event.cardHidden else places.wasFaceDown(inst)
                    if (!isTriggeredBy(inst, index, player, event, wasFaceDown = faceDownThen)) continue

                    // この操作の中で誘発できる数を使い切った（[MAX_TRIGGERS_PER_OPERATION]）。聞きもしない。
                    if (!activationBudgetLeft(triggered = true)) return
                    if (optional) {
                        val label = "「${inst.card.name}」の" +
                            "${EffectNumbers.circled(index)}を発動しますか？"
                        // 何が起きたから聞いているのかと、その効果の中身を添える。
                        val info = PromptInfo(
                            purpose = PromptPurpose.OPTIONAL_TRIGGER,
                            subject = inst,
                            trigger = triggerOf(event, player),
                            optionTexts = listOfNotNull(clauseTexts(inst)[index])
                        )
                        if (!askConfirm(player.index, label, info)) {
                            declinedInOperation += declineKey(inst, index)
                            continue
                        }
                    }
                    triggersInOperation++
                    // 「〜できる」効果は、コストを選ぶところでやめてもよい。強制の効果はやめられない。
                    activateClause(
                        inst, index, player,
                        cancellable = clause.mode == ActivationMode.OPTIONAL,
                        // 自分が場を離れたことへの誘発は、離れた先で処理する（手札へ戻った魔法を、置き直して発動しない）。
                        // 召喚されてすぐ場を離れたモンスター自身の「召喚された場合」も同じ（[summonedSelf]）。
                        lastKnown = leftFrom(inst, effectiveLocations(effect, index), event) ||
                            summonedSelf(inst, effectiveLocations(effect, index), event)
                    )
                    // 発動で盤面が変わった（効果を与えるカードが出た・消えた）かもしれない。下調べと効果の番号を作り直す。
                    grants = null
                    slots.boardChanged()
                }
            }
        }
    }

    /**
     * 出来事ごとに、下調べ（[mayTriggerOn]）を通って効果を1つずつ調べたカードの数の合計。このデュエルの始めから数える。
     * 調べる量のものさし：テストが、下調べが働いているか（大きな移動で全部のカードを調べ直していないか）を、混み具合で揺れる
     * 時計ではなく、これで確かめる（レビュー b5 の F6-6）。
     */
    internal var listenersChecked = 0L
        private set

    /**
     * 効果を与える永続効果（[GrantEffectAction]）についての下調べ。いま効果を与えられているカード（[any]）と、そのうち
     * 出来事の種類に誘発する効果を与えられているカード（[forType]）。与えられた効果（[effectOfNow]）と同じ決まりで求める。
     * [unknown] なら求められなかった（永続効果を求めている途中）ので、どのカードも与えられうるものとして扱う。
     */
    private class GrantHint(
        val any: Set<CardInstance> = emptySet(),
        val forType: Set<CardInstance> = emptySet(),
        val unknown: Boolean = false
    ) {
        companion object {
            val NONE = GrantHint()
            val UNKNOWN = GrantHint(unknown = true)
        }
    }

    /**
     * 出来事 [type] についての [GrantHint]。効果を与える効果が1つも書かれていなければ、盤面を見ずに [GrantHint.NONE]。
     * 書かれていれば、いま働いている与える効果ごとに、受け取るカードを数える。それまでは「どこかに1枚でも、この種類に
     * 誘発する効果を与えるカードがあれば、全部のカードを調べる」だったので、条件も相手も合わない与える効果が1枚あるだけで
     * 下調べが止まり、24枚を墓地へ送るのが 40 ms から 0.9 秒に戻っていた。
     */
    private fun grantHint(type: GameEventType): GrantHint {
        val written = state.players.any { player ->
            (player.monsters + player.spellsAndTraps + player.hand + player.graveyard + player.banished).any { inst ->
                inst.card.effect?.clauses?.any { clause ->
                    clause.mode.isContinuous && clause.actions.any { it is GrantEffectAction }
                } == true
            }
        }
        if (!written) return GrantHint.NONE
        return query {
            withoutRecursion(GrantHint.UNKNOWN) {
                val any = HashSet<CardInstance>()
                val forType = HashSet<CardInstance>()
                for ((source, owner, clause) in ownContinuous()) {
                    for (action in clause.actions) {
                        if (action !is GrantEffectAction) continue
                        val given = action.granted
                        // 与えられない効果（[grantsFor] と同じ）。
                        if (!given.hasWork || given.actions.any { it is GrantEffectAction }) continue
                        // 受け取るカードは [affects] と同じ。
                        val receivers = if (action.scope.selfOnly) listOf(source)
                        else candidates(action.scope, owner, source, respectProtection = false)
                        any += receivers
                        // 旧データの「タイミング」も出来事の条件として読む（[EffectText.conditionsFor]）。
                        if (given.mode.isStandalone && flatten(EffectText(clauses = listOf(given)).conditionsFor(0)).any {
                                it is EventCondition && it.window == EventWindow.IMMEDIATE && it.event == type
                            }
                        ) {
                            forType += receivers
                        }
                    }
                }
                GrantHint(any, forType)
            }
        }
    }

    /**
     * [inst] が、出来事 [type] に誘発しうるか。書いてある中身（自前の効果）と、いま与えられている効果（[hint]）だけで決める。
     * false なら決して誘発しない（[isTriggeredByNow] は、効果の【条件】の出来事が当てはまることを求める）。
     */
    private fun mayTriggerOn(inst: CardInstance, type: GameEventType, hint: GrantHint): Boolean {
        if (hint.unknown || inst in hint.forType) return true
        val own = inst.card.effect ?: return false
        fun triggersOn(conditions: List<Condition>) = flatten(conditions).any {
            it is EventCondition && it.window == EventWindow.IMMEDIATE && it.event == type
        }
        // カード全体の【条件】は、与えられた効果にも掛かる（[effectOfNow] は自前の効果に足すので）。
        if (inst in hint.any && triggersOn(own.conditions)) return true
        return own.clauses.indices.any { i ->
            own.clauses[i].mode.isStandalone && triggersOn(own.conditionsFor(i))
        }
    }

    /**
     * [event] が、[inst] 自身が【場所】[locations] から離れた出来事か（破壊された・墓地へ送られた・除外された・場を離れた）。
     *
     * 「このカードが破壊された場合」は、出来事が起きたときにはもう墓地にある。【場所】を書かない（＝フィールド）と、
     * いまの場所では決して発動できなかった。離れる前の場所（[GameEvent.from]）で判定する。
     */
    private fun leftFrom(inst: CardInstance, locations: List<ActivationLocation>, event: GameEvent): Boolean =
        event.card === inst && event.type in LEAVING_EVENTS && zoneIsIn(event.from, locations)

    /**
     * [event] が [inst] 自身の召喚の出来事で、[inst] がもう召喚された場所（モンスターゾーン）に無いか。
     *
     * 特殊召喚は「特殊召喚された」「召喚・特殊召喚された」の2つを順に知らせ、1つずつ誘発を処理する。最初の出来事への
     * 相手の誘発（警告の妖精）がそのモンスターを破壊すると、2つ目の出来事のときにはもう墓地にあり、「このカードが
     * 召喚・特殊召喚された場合」が決して起きなかった（ヘルプの例のアララギの巫女）。通常召喚でも、相手の応答で
     * 破壊されると同じだった（召喚は無効になっていないのに）。自分の召喚の出来事は、自分が場を離れた出来事
     * （[leftFrom]）と同じく、召喚された場所で判定し、離れた先で処理する。
     */
    private fun summonedSelf(inst: CardInstance, locations: List<ActivationLocation>, event: GameEvent): Boolean =
        event.card === inst && event.type in SUMMON_EVENTS && zoneIsIn(ZoneType.MONSTER_ZONE, locations) &&
            locate(inst)?.zone != ZoneType.MONSTER_ZONE

    private val SUMMON_EVENTS = setOf(
        GameEventType.SUMMONED, GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED
    )

    private val LEAVING_EVENTS = setOf(
        GameEventType.DESTROYED, GameEventType.SENT_TO_GRAVEYARD, GameEventType.BANISHED, GameEventType.LEFT_FIELD
    )

    /** [inst] の [index] 番目の効果が、この出来事で発動できる状態かどうか。 */
    private fun isTriggeredBy(
        inst: CardInstance,
        index: Int,
        controller: PlayerState,
        event: GameEvent,
        /** 出来事のとき場で裏側だったか（[EventPlaces.wasFaceDown]）。 */
        wasFaceDown: Boolean = false
    ): Boolean = query { isTriggeredByNow(inst, index, controller, event, wasFaceDown) }

    /**
     * 決まりは [gate]（[GateEntry.TRIGGER]）：自分から発動する効果と同じ確かめに、出来事が【条件】に当てはまることを足したもの。
     * 「相手はモンスターの効果を発動できない」のような制限も、誘発に掛かる（レビュー b5 の F5-3）。
     */
    private fun isTriggeredByNow(
        inst: CardInstance,
        index: Int,
        controller: PlayerState,
        event: GameEvent,
        wasFaceDown: Boolean = false
    ): Boolean = gate(inst, index, controller, GateEntry.TRIGGER, event, wasFaceDown) == null

    // =======================================================================
    // 召喚とセット
    // =======================================================================

    /**
     * 【制限】に書かれた召喚の制限を掛ける。
     *
     * 効果ではなく発動そのものに付く制限なので、効果を無効にされても掛かったまま。
     */
    private fun applyPlayLocks(locks: List<PlayLock>, controller: PlayerState, inst: CardInstance) {
        for (lock in locks) {
            playersFor(lock.who, controller).forEach { player ->
                addRestriction(player, lock.kind, lock.filters, lock.except, state.turn, originOf(inst, controller))
            }
        }
    }

    /**
     * 【制限】の「このカードを発動するターン、〜できない」（[locks]）のうち、このターンにもう破っているもの。無ければ null。
     *
     * 「発動するターン」は、発動する前にしたことにも当たる（このターンもう「アララギ」以外を特殊召喚していれば、
     * アララギの号令は発動できない）。それまでは、発動した後のことにしか掛からなかった。このターンの出来事
     * （[GameState.eventsThisTurn]）から、制限が止める行動（通常召喚・特殊召喚・攻撃・カードの発動）をしたかを見る。
     */
    private fun brokenPlayLock(locks: List<PlayLock>, controller: PlayerState): PlayLock? {
        if (locks.isEmpty()) return null
        return locks.firstOrNull { lock ->
            val covered = playersFor(lock.who, controller).map { it.index }
            state.eventsThisTurn.withIndex().any { (index, event) ->
                if (event.playerIndex !in covered) return@any false
                // 読み方（[eventReadings]）：もう起きた出来事は出来事のときの見え方、見積もりの盤面で起きた出来事は
                // 見えないカードの決まり。破ったと言えるのは、どちらかの読み方で破ったとき（破っていないと言えるのは、
                // 見えないカードが何であっても破っていないとき：【条件】と同じ）。
                eventReadings(index).any { reading -> readingBlind(reading) { breaksLock(lock, event) } }
            }
        }
    }

    /** 出来事 [event] が、「このカードを発動するターン、〜できない」の [lock] を破っているか（いまの読み方 [blindRead] で）。 */
    private fun breaksLock(lock: PlayLock, event: GameEvent): Boolean {
        val asked = when (event.type) {
            GameEventType.NORMAL_SUMMONED -> listOf(RestrictionKind.NORMAL_SUMMON)
            GameEventType.SPECIAL_SUMMONED -> listOf(RestrictionKind.SPECIAL_SUMMON)
            GameEventType.ATTACK_DECLARED ->
                listOf(if (event.sourceCard == null) RestrictionKind.DIRECT_ATTACK else RestrictionKind.ATTACK)
            // 発動したカードの種類。中身の分からないカードで種類も分からなければ、どの種類でもありうる。
            GameEventType.ACTIVATED -> when (seenKind(event.card ?: return false)) {
                CardKind.SPELL -> listOf(RestrictionKind.ACTIVATE_SPELL)
                CardKind.TRAP -> listOf(RestrictionKind.ACTIVATE_TRAP)
                CardKind.MONSTER -> listOf(RestrictionKind.ACTIVATE_MONSTER_EFFECT)
                null -> listOf(RestrictionKind.ACTIVATE_SPELL, RestrictionKind.ACTIVATE_TRAP, RestrictionKind.ACTIVATE_MONSTER_EFFECT)
            }
            else -> return false
        }
        // 「攻撃できない」は直接攻撃にも当たる（[coversKind]）。
        if (asked.none { coversKind(lock.kind, it) }) return false
        val card = event.card ?: return true
        // 中身が見えないカードは、中身を見るフィルタには当てはまらないものとして扱う（決定14）。
        val matches = !filtersWouldReveal(card, lock.filters, event.cardHidden) && matchesAll(card, lock.filters)
        return if (lock.except) !matches else matches
    }

    /**
     * このターンの [index] 番目の出来事を、読むだけの問い合わせの中で読むときの読み方（決まり K）。問い合わせを始める前に
     * 起きた出来事は、出来事のときの見え方で読む（[BlindRead.EVENT]：見えていたカードは、いま相手の手札にあっても読む）。
     * 見積もりの盤面で起きた出来事（[Knowledge.eventsBefore] から後ろ）のカードは、見えないカードの決まりで読む。
     * 【条件】（[matchesEvent]）は満たすと言えるかで1つの読み方を選び、「〜できない」を破ったか（[brokenPlayLock]）は
     * 両方の読み方を見る。「このカードを発動するターン」の確かめが、見積もりが特殊召喚した相手の手札のカードの属性を
     * 出来事のときの見え方（＝本物）で読んでいたので、入れ子の「カードを発動する」の光り方で相手の手札が分かった（F8-1 d）。
     */
    private fun eventReadings(index: Int): List<BlindRead> =
        if (estimatedEvent(index)) listOf(BlindRead.TARGET, BlindRead.ABSENT) else listOf(BlindRead.EVENT)

    /** このターンの [index] 番目の出来事が、見積もりの盤面で起きたもの（問い合わせを始めた後のもの）か。 */
    private fun estimatedEvent(index: Int): Boolean = index >= (knowledge?.eventsBefore ?: Int.MAX_VALUE)

    /** [brokenPlayLock] の理由の文。 */
    private fun playLockText(lock: PlayLock, controller: PlayerState): String {
        val player = playersFor(lock.who, controller).first()
        val sentence = EffectTextRenderer.restrictionSentence(player.name, lock.kind, lock.filters, lock.except, state.master)
        return "このカードを発動するターンは「${sentence}」。このターンにもうそれをしているので、発動できない。"
    }

    /**
     * [source] の効果が盤面に残すものの出どころ。効果の処理中は、その発動は両方に公開されている
     * （発動の宣言で名前を出している）ので、名前をそのまま残す。
     */
    private fun originOf(source: CardInstance?, controller: PlayerState): EffectOrigin? =
        source?.let { EffectOrigin(it, it.card.name, state.turn, controller.index) }

    private fun addRestriction(
        player: PlayerState,
        kind: RestrictionKind,
        filters: List<CardFilter>,
        except: Boolean,
        untilTurn: Int,
        origin: EffectOrigin? = null
    ) {
        val restriction = PlayRestriction(kind, filters, except, untilTurn, origin)
        player.restrictions.add(restriction)
        log(
            EffectTextRenderer.restrictionSentence(
                player.name, kind, filters, except, state.master
            ) + "。",
            LogKind.RULE, player
        )
    }

    /**
     * [player] が [kind] の行動を [card] について行えるか。
     *
     * 発動して掛けた制限（期限付き）と、永続の効果で掛かっている制限の両方を見る。
     */
    fun allowed(
        player: PlayerState,
        kind: RestrictionKind,
        card: CardInstance?,
        /**
         * 伏せてあるカードを、中身を見ずに判定するか（[attackTargets]）。true なら、裏側のカードに書かれた制限は働かず
         * （裏側のカードの効果は働かない）、中身を見るフィルタ（属性など）は当てはまらないものとして扱う。
         * そうしないと、攻撃できる相手の一覧から、裏側のモンスターの中身が分かってしまう（決定14）。
         */
        hideFaceDown: Boolean = false
    ): Boolean = query { allowedNow(player, kind, card, hideFaceDown) }

    private fun allowedNow(player: PlayerState, kind: RestrictionKind, card: CardInstance?, hideFaceDown: Boolean): Boolean {
        val unseen = card != null && unseenFor(card, hideFaceDown)
        fun blocks(
            restrictionKind: RestrictionKind,
            filters: List<CardFilter>,
            except: Boolean
        ): Boolean {
            if (!coversKind(restrictionKind, kind)) return false
            if (card == null) return true
            val matches = !(unseen && unseenContent(card, filters)) && matchesAll(card, filters)
            return if (except) !matches else matches
        }

        // カード自身にずっと掛かっている制限。裏側のカードのものは働かない（[hideFaceDown] のとき）。
        if (card != null && !unseen && card.card.selfRestrictions.any { coversKind(it, kind) }) return false

        // 掛かっている制限は、掛けた人の知っているカードだけで読む（決定 D2。調べたいカード [card] 自身は、行う人が読む）。
        val stored = player.restrictions.any {
            it.untilTurn >= state.turn &&
                inForce(it.origin?.playerIndex ?: player.index, exempt = card) { blocks(it.kind, it.filters, it.except) }
        }
        if (stored) return false

        return withoutRecursion(true) {
            activeContinuous().none { (source, owner, clause) ->
                clause.actions.filterIsInstance<RestrictAction>().any { action ->
                    playersFor(action.who, owner).any { it === player } &&
                        inForce(owner.index, exempt = card) { blocks(action.kind, action.filters, action.except) }
                }
            }
        }
    }

    /** [player] が [kind] の許可を持っているか。 */
    fun permitted(
        player: PlayerState,
        kind: PermissionKind,
        card: CardInstance?,
        /** [allowed] と同じ。伏せてあるカードを、中身を見ずに判定する。 */
        hideFaceDown: Boolean = false
    ): Boolean = query { permittedNow(player, kind, card, hideFaceDown) }

    private fun permittedNow(player: PlayerState, kind: PermissionKind, card: CardInstance?, hideFaceDown: Boolean): Boolean {
        val unseen = card != null && unseenFor(card, hideFaceDown)
        if (card != null && !unseen && kind in card.card.selfPermissions) return true

        fun grants(
            permissionKind: PermissionKind,
            filters: List<CardFilter>,
            except: Boolean
        ): Boolean {
            if (permissionKind != kind) return false
            if (card == null) return true
            val matches = !(unseen && unseenContent(card, filters)) && matchesAll(card, filters)
            return if (except) !matches else matches
        }

        // 与えられた許可も、与えた人の知っているカードだけで読む（決定 D2）。
        val stored = player.permissions.any {
            it.untilTurn >= state.turn &&
                inForce(it.origin?.playerIndex ?: player.index, exempt = card) { grants(it.kind, it.filters, it.except) }
        }
        if (stored) return true

        return withoutRecursion(false) {
            activeContinuous().any { (source, owner, clause) ->
                clause.actions.filterIsInstance<PermitAction>().any { action ->
                    playersFor(action.who, owner).any { it === player } &&
                        inForce(owner.index, exempt = card) { grants(action.kind, action.filters, action.except) }
                }
            }
        }
    }

    /**
     * 制限・許可を見るとき、[card] を中身を見ずに判定するか：裏側のカードを [hideFaceDown] で見るときと、見えない
     * カード・身代わり（[unknownAnswer]）。カード自身に書かれた制限・許可は働かず、中身を読むフィルタ（モンスター
     * ゾーンの外では種類も）には当てはまらない（[unseenContent]）。
     */
    private fun unseenFor(card: CardInstance, hideFaceDown: Boolean): Boolean =
        (hideFaceDown && card.faceDown) || unknownAnswer(card) != null

    private fun unseenContent(card: CardInstance, filters: List<CardFilter>): Boolean =
        filtersWouldReveal(card, filters) ||
            (unknownAnswer(card) != null && needsCardInfo(filters, kindHidden = seenKind(card) == null))

    /** 掛かっている制限が、いま調べたい行動を含むか。 */
    private fun coversKind(restriction: RestrictionKind, asked: RestrictionKind): Boolean = when {
        restriction == asked -> true
        restriction == RestrictionKind.ANY_SUMMON && asked.isSummon -> true
        // 「攻撃できない」は直接攻撃も含む。
        restriction == RestrictionKind.ATTACK && asked == RestrictionKind.DIRECT_ATTACK -> true
        // 「カードの効果を発動できない」は全ての発動を含む。
        restriction == RestrictionKind.ACTIVATE_ANY && asked in ACTIVATION_KINDS -> true
        else -> false
    }

    private val ACTIVATION_KINDS = setOf(
        RestrictionKind.ACTIVATE_SPELL,
        RestrictionKind.ACTIVATE_TRAP,
        RestrictionKind.ACTIVATE_MONSTER_EFFECT,
        RestrictionKind.ACTIVATE_ANY
    )

    /** [inst] を発動しようとしたとき、それを禁じる制限が掛かっていないか。 */
    private fun activationAllowed(inst: CardInstance, controller: PlayerState): Boolean {
        // 魔法・罠は発動すると表になるので、同じ名前の表側のカードがあれば発動できない。
        val faceUpOnField = isOnField(inst) && !inst.faceDown
        if (inst.card.kind != CardKind.MONSTER && !faceUpOnField && uniqueBlocks(inst, controller)) {
            return false
        }
        val kind = when (inst.card.kind) {
            CardKind.SPELL -> RestrictionKind.ACTIVATE_SPELL
            CardKind.TRAP -> RestrictionKind.ACTIVATE_TRAP
            CardKind.MONSTER -> RestrictionKind.ACTIVATE_MONSTER_EFFECT
        }
        return allowed(controller, kind, inst)
    }

    /** [inst] を [kind] の方法で出せるか。掛かっている召喚制限を見る。 */
    /** [inst] を [destination] のフィールドに、[by] の効果で特殊召喚できるか。 */
    fun canBeSpecialSummoned(
        inst: CardInstance,
        destination: PlayerState,
        by: CardInstance?
    ): Boolean {
        // 中身の分からないカード：見えないカードは、対象として見るなら（[BlindRead.TARGET]）どんなモンスターでもありうる
        // （種類もカードに書かれた召喚の決まりも読まない）。身代わりは出せない。
        val unknown = unknownAnswer(inst)
        if (unknown != null) return unknown && summonAllowed(inst, destination, SummonKind.SPECIAL)
        return inst.card.kind == CardKind.MONSTER && summonAllowed(inst, destination, SummonKind.SPECIAL) &&
            specialSummonSourceAllowed(inst, by)
    }

    /**
     * 「〜の効果によってのみ特殊召喚できる」を満たしているか。
     * [by] はそのカードを出そうとしている効果の持ち主。
     */
    fun specialSummonSourceAllowed(inst: CardInstance, by: CardInstance?): Boolean {
        if (inst.card.cannotSpecialSummon) return false
        val required = inst.card.specialSummonOnlyBy
        if (required.isEmpty()) return true
        val from = by ?: return false
        return matchesAll(from, required)
    }

    fun summonAllowed(
        inst: CardInstance,
        controller: PlayerState,
        kind: SummonKind
    ): Boolean = allowed(
        controller,
        when (kind) {
            SummonKind.NORMAL -> RestrictionKind.NORMAL_SUMMON
            SummonKind.SPECIAL -> RestrictionKind.SPECIAL_SUMMON
            SummonKind.ANY -> RestrictionKind.ANY_SUMMON
        },
        inst
    ) && (kind == SummonKind.NORMAL || !uniqueBlocks(inst, controller))

    /**
     * 「フィールドに1枚しか表側表示で存在できない」により、[inst] を
     * [controller] のフィールドに表側で出せないか。同じ名前の表側のカードがあれば出せない。
     */
    fun uniqueBlocks(inst: CardInstance, controller: PlayerState): Boolean {
        // 中身の分からないカードに書かれた決まりは読まない。
        if (unknownAnswer(inst) != null) return false
        val scope = inst.card.uniqueOnField ?: return false
        val players = when (scope) {
            UniqueScope.OWN_FIELD -> listOf(controller)
            UniqueScope.WHOLE_FIELD -> state.players
        }
        // 中身の分からない表側のカード（見積もりが表にした・出した見えないカード）の名前は読まない：見えないカードは、
        // 止めもせず読まれもしない（永続効果の範囲が届かないのと同じ）。読んでいたので、相手の裏側のモンスターを表にしてから
        // 「1枚しか存在できない」カードを出す効果の光り方で、裏側のカードの名前が分かった（F8-1 b）。
        return players.any { player ->
            (player.monsters + player.spellsAndTraps).any {
                it !== inst && !it.faceDown && !unknownCard(it) && it.card.name == inst.card.name
            }
        }
    }

    fun canNormalSummon(
        inst: CardInstance,
        controller: PlayerState,
        /** 裏側守備でのセットか。セットなら「1枚しか存在できない」は掛からない。 */
        asSet: Boolean = false
    ): Boolean = query { canNormalSummonNow(inst, controller, asSet) }

    private fun canNormalSummonNow(inst: CardInstance, controller: PlayerState, asSet: Boolean): Boolean {
        if (inst.card.kind != CardKind.MONSTER) return false
        if (!asSet && uniqueBlocks(inst, controller)) return false
        // トークンと「通常召喚できない」カードは通常召喚できない。
        if (inst.card.isToken || inst.card.cannotNormalSummon) return false
        if (state.turnPlayer !== controller) return false
        if (!summonAllowed(inst, controller, SummonKind.NORMAL)) return false
        if (state.phase != Phase.MAIN1 && state.phase != Phase.MAIN2) return false
        if (controller.normalSummonUsed) return false
        if (locate(inst)?.zone != ZoneType.HAND) return false
        if (isOthersCard(inst, controller)) return false

        val need = inst.card.tributesRequired
        if (controller.monsters.count { allowed(controller, RestrictionKind.TRIBUTE, it) } < need) {
            return false
        }
        // リリース後に空くゾーンも数に入れる。
        return controller.freeMonsterZones().size + need > 0
    }

    /**
     * 通常召喚。[asSet] が true なら裏側守備表示でセットする。
     * レベル5〜6は1体、7以上は2体のリリースが必要。
     */
    suspend fun normalSummon(
        inst: CardInstance,
        controller: PlayerState,
        asSet: Boolean
    ): Boolean {
        if (!canNormalSummon(inst, controller, asSet)) {
            tell(controller.index, "そのモンスターは今は通常召喚できない。")
            return false
        }

        val need = inst.card.tributesRequired
        // リリースしたモンスターの出来事（墓地へ送られた・場を離れた）。召喚し終えてから起こす（先に起こすと、
        // その誘発が召喚する場所を埋めたりして、リリースだけが済んだまま召喚できなくなる）。
        val tributeEvents = mutableListOf<GameEvent>()
        if (need > 0) {
            val tributable = controller.monsters.filter {
                allowed(controller, RestrictionKind.TRIBUTE, it)
            }
            if (tributable.size < need) {
                tell(controller.index, "リリースできるモンスターが足りない。")
                return false
            }
            // まだ何も動かしていないので、ここではやめられる。
            val chosen = askCards(
                controller.index,
                "リリースするモンスターを${need}体選択",
                tributable, need, need,
                PromptInfo(PromptPurpose.TRIBUTE, inst, cancellable = true)
            )
            if (chosen.size < need) {
                tell(controller.index, if (asSet) "セットをやめた。" else "召喚をやめた。")
                return false
            }
            chosen.forEach {
                // 裏側のモンスターが「代わりに」でデッキ・手札へ行くなら、見えないまま見えない場所へ行くので名前は伏せる。
                log("${controller.name}は${graveboundName(it)}をリリースした。", LogKind.COST, controller, it, shown = graveboundShown(it))
                // 画面には、リリースしたその場で見せる（召喚の合図より先）。誘発と記録は召喚し終えてから（下）。
                val moved = relocate(it, MoveDestination.GRAVEYARD)
                val shownLeaving = mutableSetOf<CardInstance>()
                moved.forEach { event -> announce(event, shownLeaving) }
                tributeEvents += moved.map { event -> event.copy(quiet = true) }
            }
        }

        val zone = controller.freeMonsterZones().firstOrNull()
        if (zone == null) {
            tell(controller.index, "モンスターゾーンに空きが無い。")
            return false
        }

        controller.hand.remove(inst)
        // 手札で見せていたカードでも、裏側でセットしたら相手からは見えない（見せたのは手札にある間だけ）。
        inst.revealedUntilTurn = -1
        inst.timesMoved++
        controller.monsterZones[zone] = inst
        controller.normalSummonsUsed += 1
        inst.summonedOnTurn = state.turn

        if (asSet) {
            applyPosition(inst, Position.FACE_DOWN_DEFENSE)
            inst.setOnTurn = state.turn
            log("${controller.name}はモンスターを1体セットした。", LogKind.SET, controller, inst)
            signalSet(inst, controller, ZoneType.HAND, ZoneType.MONSTER_ZONE)
            if (tributeEvents.isNotEmpty()) withPhaseHeld { emit(*tributeEvents.toTypedArray()) }
            return true
        }

        applyPosition(inst, Position.ATTACK)
        log("${controller.name}は「${inst.card.name}」を召喚した。", LogKind.SUMMON, controller, inst, shown = listOf(inst))

        // 応答の効果がターンを終わらせることになっても、この召喚の出来事を知らせ終えてから進める。
        withPhaseHeld {
            if (offerResponse(controller, "「${inst.card.name}」の召喚", inst, PromptTriggerKind.SUMMON)) {
                log("召喚は無効になった。", LogKind.NEGATE, controller, inst)
                signalNegated(inst, controller, NegatedAction.SUMMON)
                // 無効になっても、リリースは済んでいる。
                if (tributeEvents.isNotEmpty()) emit(*tributeEvents.toTypedArray())
                destroy(inst)
            } else {
                // リリースされたモンスターの出来事と、召喚の出来事。どちらも召喚し終えた盤面で起こす。
                emit(
                    *(tributeEvents + listOf(
                        GameEvent(GameEventType.NORMAL_SUMMONED, controller.index, inst, from = ZoneType.HAND),
                        GameEvent(GameEventType.SUMMONED, controller.index, inst, from = ZoneType.HAND)
                    )).toTypedArray()
                )
            }
        }
        return true
    }

    fun canSetSpellTrap(inst: CardInstance, controller: PlayerState): Boolean =
        inst.card.kind != CardKind.MONSTER &&
            state.turnPlayer === controller &&
            (state.phase == Phase.MAIN1 || state.phase == Phase.MAIN2) &&
            locate(inst)?.zone == ZoneType.HAND &&
            !isOthersCard(inst, controller) &&
            controller.freeSpellTrapZones().isNotEmpty()

    fun setSpellTrap(inst: CardInstance, controller: PlayerState): Boolean {
        if (!canSetSpellTrap(inst, controller)) return false
        val zone = controller.freeSpellTrapZones().first()
        controller.hand.remove(inst)
        // 手札で見せていたカードでも、伏せたら相手からは見えない。
        inst.revealedUntilTurn = -1
        inst.timesMoved++
        controller.spellTrapZones[zone] = inst
        inst.faceDown = true
        inst.setOnTurn = state.turn
        log("${controller.name}はカードを1枚セットした。", LogKind.SET, controller, inst)
        signalSet(inst, controller, ZoneType.HAND, ZoneType.SPELL_TRAP_ZONE)
        return true
    }

    /** 表側攻撃表示 ⇔ 表側守備表示の変更。1ターンに1度、召喚したターンは不可。 */
    fun canChangePosition(inst: CardInstance, controller: PlayerState): Boolean =
        allowed(controller, RestrictionKind.CHANGE_POSITION, inst) &&
            // 裏側から表にするときは「1枚しか存在できない」に掛かる。
            !(inst.faceDown && uniqueBlocks(inst, controller)) &&
            state.turnPlayer === controller &&
            (state.phase == Phase.MAIN1 || state.phase == Phase.MAIN2) &&
            locate(inst)?.zone == ZoneType.MONSTER_ZONE &&
            !isOthersCard(inst, controller) &&
            !inst.positionChangedThisTurn &&
            !inst.hasAttacked &&
            inst.summonedOnTurn != state.turn

    fun changePosition(inst: CardInstance, controller: PlayerState): Boolean {
        if (!canChangePosition(inst, controller)) return false
        val flipped = inst.faceDown
        applyPosition(
            inst,
            if (inst.faceDown || inst.position == Position.DEFENSE) Position.ATTACK
            else Position.DEFENSE
        )
        inst.positionChangedThisTurn = true
        log("${controller.name}は「${inst.card.name}」を${inst.displayPosition.label}にした。", LogKind.POSITION, controller, inst, shown = listOf(inst))
        if (flipped) signalFlipped(inst, controller, FlipCause.FLIP_SUMMON)
        return true
    }

    /** 裏側のカードが表になったことを画面に知らせる（[BoardSignalKind.FLIPPED]）。表にしたあとに呼ぶ。 */
    private fun signalFlipped(inst: CardInstance, owner: PlayerState, cause: FlipCause) {
        state.signal(
            BoardSignalKind.FLIPPED, "「${inst.card.name}」",
            card = inst, playerIndex = owner.index, from = locate(inst)?.zone, flip = cause
        )
    }

    // =======================================================================
    // バトル
    // =======================================================================

    /**
     * [inst] 自身が攻撃宣言できる状態か（相手のことは見ない）。
     * 攻撃できる相手がいるかまで見るなら [canStartAttack]。
     */
    fun canAttack(inst: CardInstance): Boolean = query { canAttackNow(inst) }

    private fun canAttackNow(inst: CardInstance): Boolean {
        if (state.phase != Phase.BATTLE || state.finished) return false
        val loc = locate(inst) ?: return false
        if (loc.zone != ZoneType.MONSTER_ZONE) return false
        if (loc.player !== state.turnPlayer) return false
        if (isAttackLocked(inst)) return false
        if (!allowed(loc.player, RestrictionKind.ATTACK, inst)) return false
        return !inst.faceDown && inst.position == Position.ATTACK && !inst.hasAttacked
    }

    /**
     * 攻撃対象の一覧。相手フィールドにモンスターがいる限り
     * プレイヤーへの直接攻撃はできない（空リスト＝直接攻撃のみ）。
     *
     * 「攻撃対象にできない」カードは外し、
     * 「相手はこのカードしか攻撃できない」カードがいればそれだけに絞る。
     */
    fun attackTargets(): List<CardInstance> = query { attackTargetsNow() }

    private fun attackTargetsNow(): List<CardInstance> {
        val defender = state.nonTurnPlayer
        // 裏側のモンスターは、中身を見ずに判定する（攻撃できる相手の一覧から、中身が分からないように）。
        val open = defender.monsters.filter {
            allowed(state.turnPlayer, RestrictionKind.BE_ATTACKED, it, hideFaceDown = true)
        }
        val forced = open.filter {
            permitted(defender, PermissionKind.MUST_BE_ATTACKED, it, hideFaceDown = true)
        }
        return forced.ifEmpty { open }
    }

    fun canAttackDirectly(): Boolean = !state.nonTurnPlayer.hasMonsters

    /**
     * 戦闘ダメージを与える。
     *
     * 「戦闘ダメージを与えられない」「戦闘ダメージを受けない」の制限をここで見る。
     */
    private suspend fun dealBattleDamage(
        source: CardInstance,
        from: PlayerState,
        to: PlayerState,
        amount: Int
    ) {
        if (amount <= 0) return
        if (!allowed(from, RestrictionKind.DEAL_BATTLE_DAMAGE, source)) {
            log("「${source.card.name}」は戦闘ダメージを与えられない。", LogKind.BATTLE, from, source, shown = listOf(source))
            return
        }
        if (!allowed(to, RestrictionKind.TAKE_BATTLE_DAMAGE, source)) {
            log("${to.name}は戦闘ダメージを受けない。", LogKind.BATTLE, to, source)
            return
        }
        // 「このカードの戦闘によって〜がダメージを受けた場合」を書けるように、
        // 戦っていたモンスターと「戦闘が原因」を出来事に添える。
        withCause(EventCause.BATTLE, null, source) { dealDamage(to, amount, source) }
    }

    /**
     * [inst] が直接攻撃できるか。
     *
     * 相手にモンスターがいても、「相手モンスターがいても直接攻撃できる」の
     * 許可を持っていれば通す。制限が掛かっていれば false。
     */
    fun canAttackDirectlyWith(inst: CardInstance): Boolean {
        val player = locate(inst)?.player ?: state.turnPlayer
        if (!allowed(player, RestrictionKind.DIRECT_ATTACK, inst)) return false
        return canAttackDirectly() ||
            permitted(player, PermissionKind.DIRECT_ATTACK, inst)
    }

    suspend fun declareAttack(attacker: CardInstance, target: CardInstance?) {
        if (!canAttack(attacker)) return
        // 攻撃を処理しきるまで、効果による「ターンを終了する」などは待たせる。
        // 途中でターンが移ると、終わったはずのターンの攻撃が、相手のターンにダメージを与えてしまう。
        withPhaseHeld { declareAttackInner(attacker, target) }
    }

    /**
     * [block] の間に効果がフェイズやターンを進めようとしても、[block] が終わるまで待たせる。
     * 発動の入れ子と同じ数え方を使う（0 に戻ったところで [flushPendingAdvance] が適用する）。
     */
    private suspend fun <R> withPhaseHeld(block: suspend () -> R): R {
        startOperationIfOutermost()
        activationDepth++
        try {
            return block()
        } finally {
            activationDepth--
            if (activationDepth == 0) flushPendingAdvance()
        }
    }

    /** [card] が、いま [player] のモンスターゾーンにあるか。 */
    private fun inMonsterZoneOf(card: CardInstance, player: PlayerState): Boolean {
        val at = locate(card) ?: return false
        return at.zone == ZoneType.MONSTER_ZONE && at.player === player
    }

    /** 効果がフェイズかターンを進めることになっていて、いまの攻撃や召喚の続きをしてはいけないか。 */
    private val phaseEnding: Boolean get() = pendingAdvance != null

    private suspend fun declareAttackInner(attacker: CardInstance, target: CardInstance?) {
        val attackingPlayer = state.turnPlayer
        val defendingPlayer = state.nonTurnPlayer

        attacker.hasAttacked = true
        // 攻撃宣言した時の攻撃モンスターと攻撃対象（[Chosen]）。宣言のあとで場を離れて戻ってきたモンスターは、もう別のカード。
        val attackerRef = Chosen(attacker)
        val targetRef = target?.let { Chosen(it) }
        // 名前を書くのは攻撃したモンスターだけ。攻撃対象は、裏側なら決まりどおり伏せる（同じ名前でも）。
        log("${attackingPlayer.name}の「${attacker.card.name}」が攻撃宣言。", LogKind.ATTACK, attackingPlayer, attacker, target, shown = listOf(attacker))

        emit(
            GameEvent(
                GameEventType.ATTACK_DECLARED,
                attackingPlayer.index,
                attacker,
                sourceCard = target
            )
        )
        if (target != null) {
            // 攻撃された側のカードにも知らせる。誰に攻撃されたかも一緒に渡す。
            emit(
                GameEvent(
                    GameEventType.ATTACK_TARGETED,
                    defendingPlayer.index,
                    target,
                    sourceCard = attacker
                )
            )
        }
        if (state.finished) return
        if (phaseEnding) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }
        // 攻撃宣言への誘発（攻撃したモンスター自身の「攻撃宣言した場合、このカードを手札に戻す」など）で、攻撃モンスターが
        // 場を離れた・裏側や守備表示になった・相手のものになったなら、攻撃はここで終わる。もう無い攻撃への応答を、
        // 相手に聞かない（聞くと、相手は無駄に罠を使い、伏せられたモンスターの名前が問い合わせに出ていた）。
        val declaredAt = locate(attacker)
        if (declaredAt?.zone != ZoneType.MONSTER_ZONE || declaredAt.player !== attackingPlayer ||
            attacker.faceDown || attacker.position != Position.ATTACK || !attackerRef.stillSame()
        ) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }
        // 攻撃対象も同じ。対象自身の「攻撃対象に選択された場合、このカードを手札に戻す」などで、対象が相手のモンスターゾーンに
        // もういないなら、攻撃はここで終わる。聞くと、相手は無駄に罠を使い、そのあと攻撃は何も言わずに消えていた。
        if (target != null && (!inMonsterZoneOf(target, defendingPlayer) || targetRef?.stillSame() != true)) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }

        if (offerResponse(
                attackingPlayer, "「${attacker.card.name}」の攻撃", attacker,
                PromptTriggerKind.ATTACK, target = target, directAttack = target == null
            )
        ) {
            log("攻撃は無効になった。", LogKind.NEGATE, attackingPlayer, attacker)
            signalNegated(attacker, attackingPlayer, NegatedAction.ATTACK, target)
            return
        }
        if (state.finished) return
        // 応答の効果が、バトルフェイズやターンを終わらせることになった。
        if (phaseEnding) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }
        // 応答で攻撃モンスターが場を離れた（離れて戻ってきた）場合は攻撃が消える。
        val attackerAt = locate(attacker)
        if (attackerAt?.zone != ZoneType.MONSTER_ZONE || !attackerRef.stillSame()) return
        // 応答で裏側にされた・守備表示にされた・相手のものになったモンスターも、もう攻撃できない（[canAttack] と同じ決まり）。
        // 裏側の攻撃モンスターが戦闘を続けると、伏せてあるはずのカードの名前が合図に出てしまう。
        if (attacker.faceDown || attacker.position != Position.ATTACK || attackerAt.player !== attackingPlayer) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }

        if (target == null) {
            if (!allowed(attackingPlayer, RestrictionKind.DIRECT_ATTACK, attacker)) {
                log("制限により直接攻撃はできない。", LogKind.ATTACK, attackingPlayer, attacker)
                return
            }
            if (defendingPlayer.hasMonsters &&
                !permitted(attackingPlayer, PermissionKind.DIRECT_ATTACK, attacker)
            ) {
                log("相手フィールドにモンスターがいるため直接攻撃はできない。", LogKind.ATTACK, attackingPlayer, attacker)
                return
            }
            log("${defendingPlayer.name}への直接攻撃！", LogKind.ATTACK, attackingPlayer, attacker)
            signalStrike(battleResult(attacker, null, attackingPlayer, defendingPlayer))
            dealBattleDamage(attacker, attackingPlayer, defendingPlayer, atkOf(attacker))
            return
        }

        // 応答で攻撃対象が場を離れた（相手のものでなくなった・離れて戻ってきた）なら、攻撃は終わる。黙って消さずに、そう書く。
        if (!inMonsterZoneOf(target, defendingPlayer) || targetRef?.stillSame() != true) {
            log("攻撃は中断された。", LogKind.ATTACK, attackingPlayer, attacker)
            return
        }
        if (attackTargets().none { it === target }) {
            log("${logName(target)}は攻撃対象にできない。", LogKind.ATTACK, attackingPlayer, attacker, target)
            return
        }

        if (target.faceDown) {
            target.faceDown = false
            target.position = Position.DEFENSE
            log("「${target.card.name}」が反転した。", LogKind.BATTLE, defendingPlayer, target, shown = listOf(target))
            signalFlipped(target, defendingPlayer, FlipCause.ATTACKED)
        }

        // 当たった瞬間。結果は下の処理と同じ判定で先に計算して添える（盤面は変えない）。
        signalStrike(battleResult(attacker, target, attackingPlayer, defendingPlayer))

        // 戦闘ダメージや先の破壊で起きた効果が、もう一方のモンスターを場から動かしたり（「ダメージを受けた場合、
        // このカードを手札に戻す」）、決着をつけたりしたら、そのモンスターはもう戦闘では破壊しない。
        // 確かめずに破壊すると、手札に戻ったカードを手札から墓地へ送ってしまう。
        suspend fun destroyByBattle(loser: CardInstance, owner: PlayerState) {
            if (state.finished) return
            val loc = locate(loser) ?: return
            if (loc.zone != ZoneType.MONSTER_ZONE || loc.player !== owner) return
            // 戦闘の途中で離れて戻ってきたモンスターは、もうこの戦闘のモンスターではない。
            val ref = if (loser === attacker) attackerRef else targetRef
            if (ref?.stillSame() != true) return
            destroy(loser, byBattle = true)
        }

        val attack = atkOf(attacker)
        if (target.position == Position.ATTACK) {
            val defenderAttack = atkOf(target)
            when {
                attack > defenderAttack -> {
                    dealBattleDamage(
                        attacker, attackingPlayer, defendingPlayer, attack - defenderAttack
                    )
                    destroyByBattle(target, defendingPlayer)
                }

                attack < defenderAttack -> {
                    dealBattleDamage(
                        target, defendingPlayer, attackingPlayer, defenderAttack - attack
                    )
                    destroyByBattle(attacker, attackingPlayer)
                }

                else -> {
                    destroyByBattle(target, defendingPlayer)
                    destroyByBattle(attacker, attackingPlayer)
                }
            }
        } else {
            val defense = defOf(target)
            when {
                attack > defense -> destroyByBattle(target, defendingPlayer)
                attack < defense ->
                    dealBattleDamage(target, defendingPlayer, attackingPlayer, defense - attack)
                else -> log("戦闘は相殺された。", LogKind.BATTLE, attackingPlayer, attacker, target)
            }
        }
    }

    /**
     * 当たった瞬間の戦闘の結果。[declareAttackInner] の戦闘の処理と同じ判定（攻守の比べ方・
     * 戦闘破壊の耐性・「戦闘ダメージを与えられない／受けない」）を、処理の前に行う。盤面は変えない。
     */
    private fun battleResult(
        attacker: CardInstance,
        target: CardInstance?,
        attackingPlayer: PlayerState,
        defendingPlayer: PlayerState
    ): BattleResult {
        val attack = atkOf(attacker)
        // [dealBattleDamage] と同じ順で、ダメージが止められるかを見る。
        fun damage(source: CardInstance, from: PlayerState, to: PlayerState, amount: Int): Pair<Int, Boolean> {
            if (amount <= 0) return 0 to false
            val prevented = !allowed(from, RestrictionKind.DEAL_BATTLE_DAMAGE, source) ||
                !allowed(to, RestrictionKind.TAKE_BATTLE_DAMAGE, source)
            return (if (prevented) 0 else amount) to prevented
        }

        fun result(
            outcome: BattleOutcome,
            defense: Int?,
            losers: List<CardInstance>,
            hit: Pair<Int, Boolean>,
            damaged: PlayerState?
        ): BattleResult {
            val survived = losers.filter { hasProtection(it, ProtectionKind.BATTLE_DESTRUCTION) }
            return BattleResult(
                outcome = outcome,
                attacker = attacker,
                defender = target,
                attackerPlayer = attackingPlayer.index,
                defenderPlayer = defendingPlayer.index,
                attack = attack,
                defense = defense,
                defenderInDefense = target != null && target.position == Position.DEFENSE,
                destroyed = losers.filter { l -> survived.none { it === l } },
                survived = survived,
                damage = hit.first,
                damagedPlayer = damaged?.index?.takeIf { hit.first > 0 },
                damagePrevented = hit.second
            )
        }

        if (target == null) {
            return result(
                BattleOutcome.DIRECT, null, emptyList(),
                damage(attacker, attackingPlayer, defendingPlayer, attack), defendingPlayer
            )
        }
        val none = 0 to false
        return if (target.position == Position.ATTACK) {
            val other = atkOf(target)
            when {
                attack > other -> result(
                    BattleOutcome.ATTACKER_WINS, other, listOf(target),
                    damage(attacker, attackingPlayer, defendingPlayer, attack - other), defendingPlayer
                )

                attack < other -> result(
                    BattleOutcome.DEFENDER_WINS, other, listOf(attacker),
                    damage(target, defendingPlayer, attackingPlayer, other - attack), attackingPlayer
                )

                else -> result(BattleOutcome.BOTH_DESTROYED, other, listOf(target, attacker), none, null)
            }
        } else {
            val defense = defOf(target)
            when {
                attack > defense -> result(BattleOutcome.ATTACKER_WINS, defense, listOf(target), none, null)
                attack < defense -> result(
                    BattleOutcome.BLOCKED, defense, emptyList(),
                    damage(target, defendingPlayer, attackingPlayer, defense - attack), attackingPlayer
                )

                else -> result(BattleOutcome.STANDOFF, defense, emptyList(), none, null)
            }
        }
    }

    /** 攻撃が当たったことを画面に知らせる（[BoardSignalKind.STRIKE]）。ダメージと破壊の前に呼ぶ。 */
    private fun signalStrike(result: BattleResult) {
        val attackerName = "「${result.attacker.card.name}」"
        val text = result.defender?.let { "$attackerName→「${it.card.name}」" }
            ?: "$attackerName→${state.players[result.defenderPlayer].name}"
        state.signal(
            BoardSignalKind.STRIKE, text,
            card = result.attacker, playerIndex = result.attackerPlayer,
            amount = result.damage, target = result.defender, battle = result
        )
    }

    /**
     * 発動・召喚・攻撃が無効になったことを画面に知らせる（[BoardSignalKind.NEGATED]）。
     * 無効になったと決まった直後、そのカードの後片付け（墓地へ送る・破壊する）の前に呼ぶ。
     */
    private fun signalNegated(
        inst: CardInstance,
        owner: PlayerState,
        what: NegatedAction,
        target: CardInstance? = null
    ) {
        state.signal(
            BoardSignalKind.NEGATED, "「${inst.card.name}」の${what.label}",
            card = inst, playerIndex = owner.index, target = target, negated = what, by = lastNegator
        )
    }

    // =======================================================================
    // 攻撃の見通し
    // =======================================================================

    /**
     * [block] を「もしも」の盤面で動かす。中で書き換えたカードや盤面の状態（Compose の状態）は、
     * 終わると全て元に戻る（入れ子のスナップショットに書き、反映せずに捨てる）。
     * スナップショットの外にあるもののうち、このターンの出来事の記録（[GameState.eventsThisTurn]。足した分を捨てる）と
     * 「直前に扱ったカード」の覚え（[affected]・[lastHandled]）は、ここで戻す（見積もりが手順ごとに書き換える）。
     * ほかのものは、[block] の側で戻すこと。
     *
     * 描画中のように読むだけのスナップショットの中からは入れ子の書き込みが作れないので、その場合は外へ出て行う。
     */
    private fun <R> whatIf(block: () -> R): R {
        if (Snapshot.current.readOnly) return Snapshot.global { whatIf(block) }
        // CPU が画面の外の糸で考えている最中で、考えが止められていれば、ここで打ち切る（CpuThinker.kt。考えの外では何もしない）。
        CpuThought.poll(state)
        whatIfCopies++
        whatIfDepth++
        val parent = Snapshot.current
        val sandbox = Snapshot.takeMutableSnapshot()
        // CPU の「もしも」の手間は、この糸が作ったスナップショットで数える（WhatIfWork）。
        WhatIfWork.made(parent)
        val eventsBefore = state.eventsThisTurn.size
        val outerAffected = affected
        val outerHandled = lastHandled
        val outerMaybe = maybeAffected
        val outerMaybeMoved = maybeMoved
        val outerUncertain = uncertainDecks
        // 「もしも」の盤面は、外で覚えた永続効果と同じとは限らない。入るときも出るときも覚え直す。
        forgetQueryMemo()
        try {
            return sandbox.enter(block)
        } finally {
            sandbox.dispose()
            while (state.eventsThisTurn.size > eventsBefore) state.eventsThisTurn.removeAt(state.eventsThisTurn.lastIndex)
            affected = outerAffected
            lastHandled = outerHandled
            maybeAffected = outerMaybe
            maybeMoved = outerMaybeMoved
            uncertainDecks = outerUncertain
            whatIfDepth--
            forgetQueryMemo()
        }
    }

    /**
     * [attacker] で [target]（null なら直接攻撃）を攻撃したら、誰も応答しなければどうなるか。盤面は変えない。
     *
     * 戦闘の処理（[declareAttackInner]）と同じ判定を、同じ順に行う：攻撃宣言できるか、宣言で変わること
     * （攻撃した印・「攻撃宣言したターン」の条件）、直接攻撃の制限と許可、攻撃対象にできるか、
     * 裏側の相手が表になること（表になると永続効果が働き出す）、いまの攻撃力・守備力（永続効果・発動した効果の増減込み）、
     * 表示形式、戦闘破壊の耐性、「戦闘ダメージを与えられない／受けない」。
     * 攻撃宣言や戦闘ダメージに反応して発動する効果（誘発・応答）は見込まない。
     *
     * [viewer] は見る人。その人に中身が見えない裏側のモンスターが相手なら [AttackPreview.Unknown] を返し、
     * 中身から決まる値は何も出さない（決定14）。null なら隠さずに全て計算する（AI やテスト向け）。
     * 文の中のカードの呼び名も、[viewer] に見せてよい名前にする。
     */
    fun previewAttack(attacker: CardInstance, target: CardInstance?, viewer: Int? = null): AttackPreview = query { previewAttackNow(attacker, target, viewer) }

    private fun previewAttackNow(attacker: CardInstance, target: CardInstance?, viewer: Int?): AttackPreview {
        // 理由は見る人に合わせる（相手の手札で働く効果の名前は出さない）。
        whyCannotAttack(attacker, viewer?.let { state.players[it] })?.let { return AttackPreview.CannotAttack(attacker, target, it) }
        if (target != null && viewer != null && !state.mayKnow(target, viewer)) {
            return AttackPreview.Unknown(attacker, target, atkOf(attacker))
        }
        val attackingPlayer = state.turnPlayer
        val defendingPlayer = state.nonTurnPlayer
        // 呼び名は、裏側の相手を表にする前に決める（表にしたあとでは、誰にでも名前を出してしまう）。
        val names = listOfNotNull(attacker, target).associateWith { card ->
            if (viewer == null) "「${card.card.name}」" else state.nameFor(card, viewer)
        }
        fun nameOf(card: CardInstance): String = names[card] ?: "「${card.card.name}」"

        return whatIf {
            // 宣言で変わること。攻撃した印と、このターンに起きた出来事（「〜したターン」の条件が見る）。
            // 出来事の記録は Compose の状態ではないので、最後に自分で取り除く。
            val declared = listOfNotNull(
                GameEvent(GameEventType.ATTACK_DECLARED, attackingPlayer.index, attacker, sourceCard = target),
                target?.let { GameEvent(GameEventType.ATTACK_TARGETED, defendingPlayer.index, it, sourceCard = attacker) }
            )
            state.eventsThisTurn += declared
            try {
                attacker.hasAttacked = true
                foreseeBattle(attacker, target, attackingPlayer, defendingPlayer, ::nameOf)
            } finally {
                repeat(declared.size) { state.eventsThisTurn.removeAt(state.eventsThisTurn.lastIndex) }
            }
        }
    }

    /** [previewAttack] の、宣言のあとの部分。[declareAttackInner] の応答より後と同じ順に見る。 */
    private fun foreseeBattle(
        attacker: CardInstance,
        target: CardInstance?,
        attackingPlayer: PlayerState,
        defendingPlayer: PlayerState,
        nameOf: (CardInstance) -> String
    ): AttackPreview {
        if (target == null) {
            if (!allowed(attackingPlayer, RestrictionKind.DIRECT_ATTACK, attacker)) {
                return AttackPreview.NoBattle(attacker, null, "制限により直接攻撃はできない。")
            }
            if (defendingPlayer.hasMonsters &&
                !permitted(attackingPlayer, PermissionKind.DIRECT_ATTACK, attacker)
            ) {
                return AttackPreview.NoBattle(attacker, null, "相手フィールドにモンスターがいるため直接攻撃はできない。")
            }
            return battlePreview(battleResult(attacker, null, attackingPlayer, defendingPlayer), nameOf)
        }
        if (locate(target)?.zone != ZoneType.MONSTER_ZONE || attackTargets().none { it === target }) {
            return AttackPreview.NoBattle(attacker, target, "${nameOf(target)}は攻撃対象にできない。")
        }
        // 攻撃された裏側のモンスターは、表の守備表示になってから戦う。
        if (target.faceDown) {
            target.faceDown = false
            target.position = Position.DEFENSE
            // 表になると、そのモンスターの永続効果が働き出す。覚えた永続効果を捨てて求め直す。
            forgetQueryMemo()
        }
        return battlePreview(battleResult(attacker, target, attackingPlayer, defendingPlayer), nameOf)
    }

    /** 戦闘の結果を、見通しの文にする。 */
    private fun battlePreview(result: BattleResult, nameOf: (CardInstance) -> String): AttackPreview.Battle {
        val damaged = result.damagedPlayer?.let { state.players[it] }
        val lethal = damaged != null && result.damage >= damaged.life
        val sentences = mutableListOf<String>()
        if (result.destroyed.isNotEmpty()) {
            sentences += result.destroyed.joinToString("と") { nameOf(it) } + "が破壊される"
        }
        result.survived.forEach { sentences += "${nameOf(it)}は戦闘では破壊されない" }
        if (result.destroyed.isEmpty() && result.survived.isEmpty() && result.defender != null) {
            sentences += "どちらも破壊されない"
        }
        sentences += when {
            damaged != null -> "${damaged.name}に${result.damage}ダメージ"
            result.damagePrevented -> "戦闘ダメージは0になる（制限による）"
            else -> "ダメージは無い"
        }
        if (lethal && damaged != null) sentences += "${damaged.name}のライフが0になり、決着がつく"
        return AttackPreview.Battle(result, lethal, sentences.joinToString("") { "$it。" })
    }

    // =======================================================================
    // ターン進行
    // =======================================================================

    suspend fun advancePhase() {
        if (state.finished) return
        when (state.phase) {
            Phase.DRAW -> {
                state.phase = Phase.MAIN1
                offerPhaseActivations()
            }

            // 最初のターンにバトルフェイズは無い。
            Phase.MAIN1 -> {
                state.phase = if (state.turn == 1) Phase.MAIN2 else Phase.BATTLE
                offerPhaseActivations()
            }

            Phase.BATTLE -> {
                state.phase = Phase.MAIN2
                offerPhaseActivations()
            }

            Phase.MAIN2 -> {
                state.phase = Phase.END
                // エンドフェイズの効果がフェイズやターンを進めたら、手札の上限はもうこのターンのものではない。
                if (offerPhaseActivations()) runEndPhase()
            }

            Phase.END -> startNextTurn()
        }
    }

    /**
     * そのフェイズを指定した効果があれば、発動するか確認する。
     *
     * エンドフェイズのように手が出せないフェイズでも、
     * 「エンドフェイズに発動できる」効果を使えるようにするための窓口。
     *
     * 終わったときにまだ同じターンの同じフェイズにいれば true。効果がフェイズやターンを進めた
     * （その先の処理はもう済んでいる）か、決着がついたら false。呼んだ側は false なら自分の続き
     * （ドロー・手札の上限・次のターン）をしてはいけない。新しいフェイズの分を2度することになる。
     */
    private suspend fun offerPhaseActivations(): Boolean {
        if (state.finished) return false
        val turn = state.turn
        val phase = state.phase
        // 発動した効果がフェイズやターンを進めたら、そこから先は新しいフェイズの側で聞く。
        fun samePhase() = !state.finished && state.turn == turn && state.phase == phase
        val order = listOf(state.turnPlayer, state.nonTurnPlayer)

        // 【強制】の効果は、聞かずに必ず発動する。断れないし、「このターンは応答しない」でも消えない。
        for (player in order) {
            if (!samePhase()) return false
            runPhaseMandatoryEffects(player, ::samePhase)
        }

        for (player in order) {
            var guard = 0
            while (guard++ < 5 && samePhase()) {
                // 相手のターン中の問い合わせは、応答と同じ扱い。「このターンは応答しない」なら聞かない。
                // 自分のターンの分は、自分から使う場面なので聞く。
                if (player !== state.turnPlayer && interaction.skipsResponses(player.index)) break
                val candidates = activatableCards(player).filter { declaresCurrentPhase(it) }
                val prompt = "${state.phase.label}に発動できるカードがあります"
                val info = PromptInfo(
                    purpose = PromptPurpose.PHASE_ACTIVATION,
                    trigger = PromptTrigger(
                        kind = PromptTriggerKind.PHASE,
                        playerIndex = state.turnPlayerIndex,
                        phase = state.phase,
                        summary = "${state.turnPlayer.name}の${state.phase.label}"
                    )
                )
                if (candidates.isEmpty()) {
                    // 相手のターンの窓は、発動できるカードが無くても知らせる（[offerResponse] と同じ：決定 D3）。
                    if (guard == 1 && player !== state.turnPlayer) noChoiceWindow(player.index, prompt, info)
                    break
                }

                val chosen = askCards(player.index, prompt, candidates, 0, 1, info)
                val card = chosen.firstOrNull() ?: break
                activateCard(card, player)
            }
        }
        return samePhase()
    }

    /**
     * [player] のカードの、いまのフェイズの【強制】の効果をすべて発動する。
     * 1つの効果は、このフェイズに1度だけ（[phaseMandatoryFired]）。強制なので、コストの選択もやめられない。
     */
    private suspend fun runPhaseMandatoryEffects(player: PlayerState, samePhase: () -> Boolean) {
        val cards = (
            player.monsters + player.spellsAndTraps + player.hand + player.graveyard + player.banished
            ).toList()
        for (inst in cards) {
            val listed = effectOf(inst) ?: continue
            // 与えられた効果は印で順に見る（[ClauseSlots]。前の効果が与える効果を増減させると、番号がずれる）。
            val slots = ClauseSlots(inst, listed)
            for (slot in listed.clauses.indices) {
                if (!samePhase()) return
                // 前の効果で動いたカードもあるので、1つずつその場で確かめる。
                if (locate(inst)?.player !== player) break
                val index = slots.indexNow(slot) ?: continue
                if (!phaseMandatoryReady(inst, index, player)) continue
                phaseMandatoryFired += phaseMandatoryKey(inst, index)
                activateClause(inst, index, player, cancellable = false)
                slots.boardChanged()
            }
        }
    }

    /** いまのフェイズを【条件】で名指ししている、自分から発動する効果を持つか。 */
    private fun declaresCurrentPhase(inst: CardInstance): Boolean {
        val effect = effectOf(inst) ?: return false
        return effect.clauses.indices.any {
            !isPhaseMandatory(effect, it) && state.phase in effect.phasesFor(it)
        }
    }

    /** エンドフェイズの手札上限（6枚）処理。決着がついた後は何も聞かない。 */
    private suspend fun runEndPhase() {
        if (state.finished) return
        val player = state.turnPlayer
        val excess = player.hand.size - 6
        if (excess > 0) {
            val hand = player.hand.toList()
            val chosen = askCards(
                player.index, "手札が上限を超えています。捨てるカードを${excess}枚選択",
                hand, excess, excess,
                PromptInfo(PromptPurpose.HAND_LIMIT)
            ).filter { picked -> hand.any { it === picked } }.distinct().take(excess)
            // 捨てたカードの「墓地へ送られた場合」も起こす（決まりによる移動なので、原因は効果ではない）。
            val events = chosen.flatMap { relocate(it, MoveDestination.GRAVEYARD) }
            log("${player.name}は手札上限のためカードを${excess}枚捨てた。", LogKind.MOVE, player, *chosen.toTypedArray())
            if (events.isNotEmpty()) emit(*events.toTypedArray())
        }
    }

    private suspend fun startNextTurn() {
        if (state.finished) return
        state.turnPlayerIndex = 1 - state.turnPlayerIndex
        state.turn += 1
        val turn = state.turn

        state.eventsThisTurn.clear()
        lastHandled = emptyList()
        phaseMandatoryFired.clear()
        state.players.forEach { player ->
            player.normalSummonsUsed = 0
            player.normalSummonLimit = 1
            player.extraSummonOrigins.clear()
            player.activationsThisTurn.clear()
            player.restrictions.removeAll { it.untilTurn < state.turn }
            player.permissions.removeAll { it.untilTurn < state.turn }
            (player.monsters + player.spellsAndTraps).forEach { it.resetForNewTurn() }
        }

        val player = state.turnPlayer
        state.phase = Phase.DRAW
        log("── ターン${state.turn}：${player.name}のターン ──", LogKind.TURN, player)
        state.signal(
            BoardSignalKind.TURN_START,
            "${player.name}のターン",
            playerIndex = player.index,
            amount = state.turn
        )
        turnStartDepth++
        try {
            // ドローフェイズの効果がフェイズを飛ばしたりターンを終えたりしたら、ドローもメインフェイズ1も
            // もうその効果の側で済んでいる（または飛ばされた）。ここで続けると、相手のターンにドローしてしまう。
            if (!offerPhaseActivations()) return
            // ドローで起きた誘発をすべて処理し終えてから、効果による「ターンを終了する」などを適用する（通常召喚と同じ）。
            // すぐに適用すると、まだ聞いていない同じドローの誘発が、次のプレイヤーのターンに起きてしまう。
            withPhaseHeld { draw(player, 1) }
            // ドローで起きた効果がターンを進めた場合も同じ。
            if (state.finished || state.turn != turn || state.phase != Phase.DRAW) return
            state.phase = Phase.MAIN1
            offerPhaseActivations()
        } finally {
            turnStartDepth--
        }
    }

    /**
     * [player] がいまターンを終えると逃すもの（[EndTurnCheck]）。盤面は変えない。
     *
     * 攻撃：バトルフェイズなら、いま攻撃を始められるモンスター（[canStartAttack]）。バトルフェイズの前
     * （2ターン目以降のメインフェイズ1）なら、バトルフェイズに入ったとして同じ判定をしたもの。
     * 通常召喚：この先にメインフェイズがあれば、そのフェイズで通常召喚かセットができる手札のモンスターがあるか
     * （[canNormalSummon]）。どちらも「もしも」の盤面でフェイズだけを進めて、エンジンの判定をそのまま使う。
     * ターンプレイヤーでない・決着がついているなら、何も逃さない。
     *
     * 先のフェイズに、入ると聞かずに起きる【強制】の効果（どちらのプレイヤーのものでも）があれば、そのフェイズの分は
     * 何も逃さないことにする（攻撃なら確認を出さない）。その効果は「もしも」の盤面では起こせず、攻撃を封じたり
     * フェイズを飛ばしたりすることがあるため。
     */
    fun endTurnCheck(player: PlayerState): EndTurnCheck = query { knownTo(player) { endTurnCheckNow(player) } }

    private fun endTurnCheckNow(player: PlayerState): EndTurnCheck {
        if (state.finished || player !== state.turnPlayer) return EndTurnCheck()
        val phase = state.phase
        // この先にバトルフェイズがあるか（最初のターンには無い。advancePhase と同じ決まり）。
        val battleAhead = phase == Phase.BATTLE ||
            ((phase == Phase.DRAW || phase == Phase.MAIN1) && state.turn > 1)
        val mainAhead: Phase? = when (phase) {
            Phase.DRAW -> Phase.MAIN1
            Phase.MAIN1, Phase.MAIN2 -> phase
            Phase.BATTLE -> Phase.MAIN2
            Phase.END -> null
        }
        fun attackers() = player.monsters.filter { canStartAttack(it) }
        // 先のフェイズに入ると、聞かずに起きる【強制】の効果がある（攻撃を封じる・フェイズを飛ばす・攻撃力を変える
        // ことがある）。「もしも」の盤面ではそれを起こせないので、そのフェイズでできるかは言わない。
        // 攻撃できないモンスターを「まだ攻撃できる」と言って確認を出すより、確認を出さない方がよい。
        val attackers = when {
            !battleAhead -> emptyList()
            phase == Phase.BATTLE -> attackers()
            else -> whatIf {
                state.phase = Phase.BATTLE
                if (phaseMandatoryPending()) emptyList() else attackers()
            }
        }
        val summon = mainAhead != null && whatIf {
            state.phase = mainAhead
            if (mainAhead != phase && phaseMandatoryPending()) return@whatIf false
            player.hand.any {
                it.card.kind == CardKind.MONSTER &&
                    (canNormalSummon(it, player) || canNormalSummon(it, player, asSet = true))
            }
        }
        return EndTurnCheck(attackers, summon)
    }

    /**
     * いまのフェイズで、どちらかのプレイヤーのカードに、まだ起きていない【強制】のフェイズの効果があるか
     * （[runPhaseMandatoryEffects] が起こすもの）。盤面は変えない。
     */
    private fun phaseMandatoryPending(): Boolean = state.players.any { player ->
        (player.monsters + player.spellsAndTraps + player.hand + player.graveyard + player.banished).any { inst ->
            val effect = effectOf(inst)
            effect != null && effect.clauses.indices.any { phaseMandatoryReady(inst, it, player) }
        }
    }

    /**
     * バトルフェイズを飛ばしてターンを終える。
     *
     * すでにエンドフェイズなら、そのフェイズの効果はもう聞いてある（エンドフェイズの効果が「ターンを終了する」
     * を使ったときもここに来る）。もう一度聞くと、同じ【強制】の効果が起きてはまたここに来て、終わらなくなる。
     * エンドフェイズの効果や手札を捨てたことで起きた効果がターンを進めたら、次のターンはもう始まっている。
     */
    suspend fun endTurnImmediately() {
        if (state.finished) return
        val turn = state.turn
        if (state.phase != Phase.END) {
            state.phase = Phase.END
            if (!offerPhaseActivations()) return
        }
        runEndPhase()
        if (state.finished || state.turn != turn || state.phase != Phase.END) return
        startNextTurn()
    }

    /**
     * [playerIndex] が降参する。相手の勝ちで決着し、[GameState.outcome] に降参した人が残る。
     * 盤面には触らない（処理の途中で降参したときに、続きを打ち切るのは画面の入口 [com.cardforge.ui.DuelController.concede] の役目）。
     */
    fun surrender(playerIndex: Int) {
        finish(1 - playerIndex, "${state.players[playerIndex].name}が降参した", DuelEndReason.SURRENDER, playerIndex)
    }

    // =======================================================================
    // 「なぜできないのか」
    // =======================================================================
    //
    // 画面の押せないボタンに理由を添えるためのもの。どれも盤面を変えない。
    // できるときは null を返す（canNormalSummon などの判定と必ず一致する）。
    // 決まりで止められている理由を先に、「今はできない」だけの理由を後に見る。
    // 制限が掛かっているのに「バトルフェイズになればできる」と読める文を出さないため。

    /** [inst] が、[controller] ではないプレイヤーの場所にあるか。どこにも無いカードは誰のものでもない。 */
    private fun isOthersCard(inst: CardInstance, controller: PlayerState): Boolean =
        locate(inst)?.let { it.player !== controller } == true

    /** 場の裏側のモンスターか。効果を発動できない。 */
    private fun isFaceDownMonster(inst: CardInstance): Boolean =
        inst.card.kind == CardKind.MONSTER && inst.faceDown && locate(inst)?.zone == ZoneType.MONSTER_ZONE

    private val OTHERS_CARD = "相手のカードは操作できない。"
    private val FACE_DOWN_MONSTER = "裏側表示のモンスターの効果は発動できない。表にすると使える。"

    private fun notNow(text: String) = ActionRefusal(text, RefusalKind.NOT_NOW)
    private fun notAllowed(text: String) = ActionRefusal(text, RefusalKind.NOT_ALLOWED)
    private fun notNeeded(text: String) = ActionRefusal(text, RefusalKind.NOT_NEEDED)

    /** [untilTurn] まで続く制限・許可が、あとどれだけ続くか。 */
    private fun durationUntil(untilTurn: Int): StatusDuration =
        if (untilTurn <= state.turn) StatusDuration.THIS_TURN else StatusDuration.NEXT_TURN

    /**
     * [player] の [kind] の行動を [card] について止めている制限を1つ、言葉にして返す。
     * 止めているものが無ければ null。[allowed] と同じ順に見る。
     *
     * [reader] は理由を読む人（ふつうは制限を受けている本人）。その人に見えないカード（相手の手札で働く
     * 永続の効果など）は、出どころとして名前を出さない（決定14。[statusOf] と同じ [sourceFor] の決まり）。
     */
    private fun blockingRestriction(
        player: PlayerState,
        kind: RestrictionKind,
        card: CardInstance?,
        reader: PlayerState? = player
    ): StatusLine? {
        fun blocks(restrictionKind: RestrictionKind, filters: List<CardFilter>, except: Boolean): Boolean {
            if (!coversKind(restrictionKind, kind)) return false
            if (card == null) return true
            val matches = matchesAll(card, filters)
            return if (except) !matches else matches
        }

        card?.card?.selfRestrictions?.firstOrNull { coversKind(it, kind) }?.let {
            return StatusLine(
                StatusKind.RESTRICTION, EffectTextRenderer.selfRestrictionSentence(it),
                source = card, intrinsic = true
            )
        }
        player.restrictions
            .firstOrNull { it.untilTurn >= state.turn && blocks(it.kind, it.filters, it.except) }
            ?.let {
                return StatusLine(
                    StatusKind.RESTRICTION,
                    EffectTextRenderer.restrictionSentence(
                        player.name, it.kind, it.filters, it.except, state.master
                    ),
                    // 理由は制限を受けている本人が読む。その人に見えないカードなら名前を出さない。
                    source = originSource(reader, it.origin),
                    duration = durationUntil(it.untilTurn)
                )
            }
        return withoutRecursion<StatusLine?>(null) {
            activeContinuous().firstNotNullOfOrNull { (source, owner, clause) ->
                clause.actions.filterIsInstance<RestrictAction>()
                    .firstOrNull { action ->
                        playersFor(action.who, owner).any { it === player } &&
                            blocks(action.kind, action.filters, action.except)
                    }
                    ?.let { action ->
                        StatusLine(
                            StatusKind.RESTRICTION,
                            EffectTextRenderer.restrictionSentence(
                                player.name, action.kind, action.filters, action.except, state.master
                            ),
                            source = sourceFor(reader, source), duration = StatusDuration.WHILE_SOURCE
                        )
                    }
            }
        }
    }

    /**
     * [inst] の攻撃を封じているものを言葉にして返す。封じられていなければ null。
     * [reader]（ふつうはそのモンスターを持つプレイヤー）に見えないカードは、出どころとして名前を出さない。
     */
    private fun attackLockLine(inst: CardInstance, reader: PlayerState? = locate(inst)?.player): StatusLine? {
        if (inst.attackLockedThisTurn) {
            return StatusLine(
                StatusKind.ATTACK_LOCK, "攻撃できない",
                source = originSource(reader, inst.attackLockOrigin),
                duration = StatusDuration.THIS_TURN
            )
        }
        return withoutRecursion<StatusLine?>(null) {
            activeContinuous().firstNotNullOfOrNull { (source, owner, clause) ->
                val locks = clause.actions
                    .filterIsInstance<PreventAttackAction>()
                    .any { affects(it.scope, source, owner, inst) }
                if (!locks) null
                else StatusLine(
                    StatusKind.ATTACK_LOCK, "攻撃できない", source = sourceFor(reader, source),
                    duration = StatusDuration.WHILE_SOURCE, intrinsic = source === inst
                )
            }
        }
    }

    /**
     * 通常召喚（[asSet] が true ならセット）できない理由。できるなら null。
     * 「このターンはもう通常召喚した」「リリースが2体必要（リリースできるのは1体）」など。
     */
    fun whyCannotNormalSummon(
        inst: CardInstance,
        controller: PlayerState,
        asSet: Boolean = false
    ): ActionRefusal? = query { whyCannotNormalSummonNow(inst, controller, asSet) }

    private fun whyCannotNormalSummonNow(inst: CardInstance, controller: PlayerState, asSet: Boolean): ActionRefusal? {
        if (canNormalSummon(inst, controller, asSet)) return null
        if (isOthersCard(inst, controller)) return notAllowed(OTHERS_CARD)
        val verb = if (asSet) "セット" else "通常召喚"

        if (inst.card.kind != CardKind.MONSTER) return notAllowed("モンスターカードではない。")
        if (inst.card.isToken || inst.card.cannotNormalSummon) {
            return notAllowed("このカードは通常召喚できない。")
        }
        if (locate(inst)?.zone != ZoneType.HAND) {
            return notAllowed("${verb}できるのは、手札のモンスターだけ。")
        }
        blockingRestriction(controller, RestrictionKind.NORMAL_SUMMON, inst)
            ?.let { return notAllowed(it.sentence + "。") }
        if (!asSet && uniqueBlocks(inst, controller)) {
            return notAllowed("「${inst.card.name}」は${inst.card.uniqueOnField?.sentence}。")
        }

        if (state.turnPlayer !== controller) return notNow("自分のターンにしか${verb}できない。")
        if (!state.phase.isMain) return notNow("メインフェイズにしか${verb}できない。")
        if (controller.normalSummonUsed) {
            return notNow(
                if (controller.normalSummonLimit <= 1) "このターンは、もう通常召喚（セット）を行った。"
                else "このターンの通常召喚（セット）は、${controller.normalSummonLimit}回とも行った。"
            )
        }
        val need = inst.card.tributesRequired
        val have = controller.monsters.count { allowed(controller, RestrictionKind.TRIBUTE, it) }
        if (have < need) {
            return notNow("リリースが${need}体必要（リリースできるモンスターは${have}体）。")
        }
        if (controller.freeMonsterZones().size + need <= 0) {
            return notNow("モンスターゾーンに空きが無い。")
        }
        return notNow("今は${verb}できない。")
    }

    /** 魔法・罠をセットできない理由。できるなら null。 */
    fun whyCannotSetSpellTrap(inst: CardInstance, controller: PlayerState): ActionRefusal? = query { whyCannotSetSpellTrapNow(inst, controller) }

    private fun whyCannotSetSpellTrapNow(inst: CardInstance, controller: PlayerState): ActionRefusal? {
        if (canSetSpellTrap(inst, controller)) return null
        if (isOthersCard(inst, controller)) return notAllowed(OTHERS_CARD)
        if (inst.card.kind == CardKind.MONSTER) return notAllowed("魔法・罠カードではない。")
        if (locate(inst)?.zone != ZoneType.HAND) {
            return notAllowed("セットできるのは、手札のカードだけ。")
        }
        if (state.turnPlayer !== controller) return notNow("自分のターンにしかセットできない。")
        if (!state.phase.isMain) return notNow("メインフェイズにしかセットできない。")
        if (controller.freeSpellTrapZones().isEmpty()) return notNow("魔法・罠ゾーンに空きが無い。")
        return notNow("今はセットできない。")
    }

    /**
     * 表示形式を変更できない理由。できるなら null。
     * 裏側のモンスターを表にする（反転召喚）場合も、これで分かる。
     */
    fun whyCannotChangePosition(inst: CardInstance, controller: PlayerState): ActionRefusal? = query { whyCannotChangePositionNow(inst, controller) }

    private fun whyCannotChangePositionNow(inst: CardInstance, controller: PlayerState): ActionRefusal? {
        if (canChangePosition(inst, controller)) return null
        if (isOthersCard(inst, controller)) return notAllowed(OTHERS_CARD)
        if (locate(inst)?.zone != ZoneType.MONSTER_ZONE) {
            return notAllowed("表示形式を変更できるのは、フィールドのモンスターだけ。")
        }
        blockingRestriction(controller, RestrictionKind.CHANGE_POSITION, inst)
            ?.let { return notAllowed(it.sentence + "。") }
        if (inst.faceDown && uniqueBlocks(inst, controller)) {
            return notAllowed("「${inst.card.name}」は${inst.card.uniqueOnField?.sentence}。")
        }

        if (state.turnPlayer !== controller) {
            return notNow("自分のターンにしか表示形式を変更できない。")
        }
        if (!state.phase.isMain) return notNow("メインフェイズにしか表示形式を変更できない。")
        if (inst.summonedOnTurn == state.turn) {
            return notNow(
                if (inst.faceDown) "セットしたターンには、表にできない。"
                else "召喚したターンには、表示形式を変更できない。"
            )
        }
        if (inst.hasAttacked) return notNow("攻撃したモンスターは、このターン表示形式を変更できない。")
        if (inst.positionChangedThisTurn) return notNow("このターンは、もう表示形式を変更した。")
        return notNow("今は表示形式を変更できない。")
    }

    /** 裏側守備表示のモンスターを表にする（反転召喚）ができない理由。できるなら null。 */
    fun whyCannotFlipSummon(inst: CardInstance, controller: PlayerState): ActionRefusal? = query { whyCannotFlipSummonNow(inst, controller) }

    private fun whyCannotFlipSummonNow(inst: CardInstance, controller: PlayerState): ActionRefusal? {
        if (isOthersCard(inst, controller)) return notAllowed(OTHERS_CARD)
        if (!inst.faceDown || locate(inst)?.zone != ZoneType.MONSTER_ZONE) {
            return notAllowed("裏側守備表示のモンスターではない。")
        }
        return whyCannotChangePosition(inst, controller)
    }

    /**
     * 攻撃できない理由。できるなら null。
     * 「最初のターンは攻撃できない」「このターンは、もう攻撃した」など。
     * 理由を読むのは [viewer]（省くとそのモンスターを持つプレイヤー）。その人に見えないカードの名前は出さない。
     */
    fun whyCannotAttack(inst: CardInstance, viewer: PlayerState? = null): ActionRefusal? = query { whyCannotAttackNow(inst, viewer) }

    private fun whyCannotAttackNow(inst: CardInstance, viewer: PlayerState?): ActionRefusal? {
        if (canAttack(inst)) return null
        if (state.finished) return notNow("デュエルは終わっている。")
        val loc = locate(inst)
        if (loc == null || loc.zone != ZoneType.MONSTER_ZONE) {
            return notAllowed("攻撃できるのは、フィールドのモンスターだけ。")
        }
        val reader = viewer ?: loc.player
        attackLockLine(inst, reader)?.let { return notAllowed(it.sentence + "。") }
        blockingRestriction(loc.player, RestrictionKind.ATTACK, inst, reader)
            ?.let { return notAllowed(it.sentence + "。") }

        if (loc.player !== state.turnPlayer) return notNow("自分のターンにしか攻撃できない。")
        if (state.turn == 1) return notNow("最初のターンは攻撃できない。")
        if (inst.faceDown) return notNow("裏側表示のモンスターは攻撃できない。")
        if (inst.position != Position.ATTACK) return notNow("守備表示のモンスターは攻撃できない。")
        if (state.phase != Phase.BATTLE) {
            return notNow(
                if (state.phase == Phase.MAIN2 || state.phase == Phase.END) {
                    "このターンのバトルフェイズは終わった。"
                } else {
                    "攻撃できるのはバトルフェイズ。"
                }
            )
        }
        if (inst.hasAttacked) return notNow("このターンは、もう攻撃した。")
        return notNow("今は攻撃できない。")
    }

    /**
     * 直接攻撃できない理由。できるなら null。
     * そもそも攻撃できないなら、[whyCannotAttack] の理由を返す。
     */
    fun whyCannotAttackDirectly(inst: CardInstance): ActionRefusal? = query { whyCannotAttackDirectlyNow(inst) }

    private fun whyCannotAttackDirectlyNow(inst: CardInstance): ActionRefusal? {
        whyCannotAttack(inst)?.let { return it }
        if (canAttackDirectlyWith(inst)) return null
        val player = locate(inst)?.player ?: state.turnPlayer
        blockingRestriction(player, RestrictionKind.DIRECT_ATTACK, inst)
            ?.let { return notAllowed(it.sentence + "。") }
        return notNow("相手フィールドにモンスターがいる間は、直接攻撃できない。")
    }

    /**
     * 「攻撃する」を始められるか。[inst] が攻撃宣言でき（[canAttack]）、しかも攻撃できる相手
     * （攻撃対象にできるモンスターか、直接攻撃）がいる。
     *
     * 相手のモンスターがどれも攻撃対象にできず、直接攻撃もできないときは false。
     * 画面の「攻撃する」はこれで押せるかを決める（押しても選べる相手がいない、を避ける）。
     */
    fun canStartAttack(inst: CardInstance): Boolean =
        canAttack(inst) && (attackTargets().isNotEmpty() || canAttackDirectlyWith(inst))

    /** [canStartAttack] が false の理由。始められるなら null。 */
    fun whyCannotStartAttack(inst: CardInstance): ActionRefusal? = query { whyCannotStartAttackNow(inst) }

    private fun whyCannotStartAttackNow(inst: CardInstance): ActionRefusal? {
        if (canStartAttack(inst)) return null
        whyCannotAttack(inst)?.let { return it }
        // 自分は攻撃できるが、どのモンスターも攻撃対象にできず、直接攻撃もできない。
        return notNow("攻撃できる相手がいない。")
    }

    // =======================================================================
    // 「いま何が効いているか」
    // =======================================================================
    //
    // 盤面のカードやプレイヤーに、いま効いているものを言葉にして返す。どれも盤面を変えない。
    // 判定そのもの（hasProtection・isAttackLocked・atkOf・allowed・permitted）と同じ材料を
    // 同じ順に見るので、ここに出たものは実際に効いている。
    // 文はカードの効果テキストと同じ雛形（EffectTextRenderer）から作る。

    /** 「攻撃力 +500」「守備力 -300」。 */
    private fun statText(stat: StatKind, amount: Int): String =
        "${stat.label} ${if (amount >= 0) "+" else "-"}${kotlin.math.abs(amount)}"

    /** 出どころのカードを [viewer] に見せてよいか。見せられないなら出どころは伏せる。 */
    private fun sourceFor(viewer: PlayerState?, source: CardInstance): CardInstance? =
        if (viewer == null || shownTo(viewer, source)) source else null

    /**
     * 発動した効果が残したものの出どころを、[viewer] に見せる形で。記録が無い・見せられないなら null。
     * 出どころのカードは、効果を発動した時には公開されていたが、そのあと手札に戻ったり裏側になったりしていれば、
     * いまの決まり（Visibility.kt）に従って伏せる。
     */
    private fun originSource(viewer: PlayerState?, origin: EffectOrigin?): CardInstance? =
        origin?.let { sourceFor(viewer, it.card) }

    /**
     * [kind] の制限が、[inst] の今の場所で意味を持つか。
     *
     * [hidden]（見ている人に中身が見えない）なら、モンスターゾーンのカードについての制限だけを通す。
     * 魔法か罠か、効果を持つかどうかで出る・出ないが変わると、伏せたカードの中身が分かってしまうため。
     */
    private fun concerns(
        kind: RestrictionKind,
        inst: CardInstance,
        zone: ZoneType?,
        hidden: Boolean
    ): Boolean {
        val monster = inst.card.kind == CardKind.MONSTER
        if (hidden && (zone != ZoneType.MONSTER_ZONE || kind in ACTIVATION_KINDS)) return false
        return when (kind) {
            RestrictionKind.NORMAL_SUMMON -> monster && zone == ZoneType.HAND
            RestrictionKind.SPECIAL_SUMMON,
            RestrictionKind.ANY_SUMMON -> monster && zone != ZoneType.MONSTER_ZONE

            RestrictionKind.ATTACK,
            RestrictionKind.DIRECT_ATTACK,
            RestrictionKind.CHANGE_POSITION,
            RestrictionKind.TRIBUTE,
            RestrictionKind.DEAL_BATTLE_DAMAGE,
            RestrictionKind.TAKE_BATTLE_DAMAGE,
            RestrictionKind.BE_ATTACKED -> monster && zone == ZoneType.MONSTER_ZONE

            RestrictionKind.ACTIVATE_SPELL -> inst.card.kind == CardKind.SPELL
            RestrictionKind.ACTIVATE_TRAP -> inst.card.kind == CardKind.TRAP
            RestrictionKind.ACTIVATE_MONSTER_EFFECT -> monster && effectOf(inst) != null
            RestrictionKind.ACTIVATE_ANY -> inst.card.kind != CardKind.MONSTER || effectOf(inst) != null
        }
    }

    /**
     * その制限を課されているのが、カードの持ち主の相手側か。
     * 「相手はこのカードを攻撃対象にできない」「このカードとの戦闘では相手はダメージを受けない」は、
     * 相手に掛かった制限がこのカードに当たっている。
     */
    private fun onOpponentSide(kind: RestrictionKind): Boolean =
        kind == RestrictionKind.BE_ATTACKED || kind == RestrictionKind.TAKE_BATTLE_DAMAGE

    /**
     * [inst] にいま効いているものを並べる。耐性、攻撃の封じ、攻撃力・守備力の増減、
     * このカードに当たっている制限と許可、処理の差し替え、与えられた効果の順。何も無ければ空。
     *
     * [viewer] を渡すと、その人に見えないカード（相手の裏側のカードや手札）については、
     * 中身を知らなければ分からないもの（カード自身の決まり、属性や名前で絞った効果）を出さない。
     * 出どころが見えないカードのときは、出どころも伏せる。null なら全て出す。
     */
    fun statusOf(inst: CardInstance, viewer: PlayerState? = null): List<StatusLine> = query { statusOfNow(inst, viewer) }

    private fun statusOfNow(inst: CardInstance, viewer: PlayerState?): List<StatusLine> {
        val loc = locate(inst) ?: return emptyList()
        val controller = loc.player
        val opponent = state.opponentOf(controller)
        val hidden = viewer != null && !shownTo(viewer, inst)
        val lines = mutableListOf<StatusLine>()

        // 中身で絞った効果が当たっていると伝えると、伏せたカードの中身が分かってしまう。
        // 見えないカードでは、モンスターゾーンにあって、中身を見ずに決まるものだけを伝える。
        fun tellable(filters: List<CardFilter>): Boolean =
            !hidden || (loc.zone == ZoneType.MONSTER_ZONE && !needsCardInfo(filters))
        fun tellableScope(scope: CardScope): Boolean =
            !hidden || (!scope.selfOnly && tellable(scope.filters))

        // 永続の効果は1度だけ集める。
        val continuous = withoutRecursion(emptyList()) { activeContinuous() }
        fun line(
            kind: StatusKind, text: String, source: CardInstance, amount: Int = 0
        ): StatusLine {
            val own = source === inst
            return StatusLine(
                kind, text,
                source = if (own) inst else sourceFor(viewer, source),
                // 自分自身の効果なら「そのカードがある間」は書かない。
                duration = if (own) StatusDuration.PERMANENT else StatusDuration.WHILE_SOURCE,
                intrinsic = own, amount = amount
            )
        }

        // ---- 耐性 ----
        inst.turnProtections.forEach {
            lines += StatusLine(
                StatusKind.PROTECTION, it.label,
                source = originSource(viewer, inst.turnProtectionOrigins[it]), duration = StatusDuration.THIS_TURN
            )
        }
        withoutRecursion(Unit) {
            continuous.forEach { (source, owner, clause) ->
                clause.actions.filterIsInstance<GrantProtectionAction>()
                    .filter { tellableScope(it.scope) && affects(it.scope, source, owner, inst) }
                    .forEach {
                        lines += line(StatusKind.PROTECTION, EffectTextRenderer.protectionLabel(it), source)
                    }
            }
        }

        // ---- 攻撃の封じ ----
        if (inst.attackLockedThisTurn) {
            lines += StatusLine(
                StatusKind.ATTACK_LOCK, "攻撃できない",
                source = originSource(viewer, inst.attackLockOrigin), duration = StatusDuration.THIS_TURN
            )
        }
        withoutRecursion(Unit) {
            continuous.forEach { (source, owner, clause) ->
                val locks = clause.actions.filterIsInstance<PreventAttackAction>()
                    .any { tellableScope(it.scope) && affects(it.scope, source, owner, inst) }
                if (locks) lines += line(StatusKind.ATTACK_LOCK, "攻撃できない", source)
            }
        }

        // ---- 攻撃力・守備力 ----
        if (inst.card.kind == CardKind.MONSTER) {
            // 発動した効果による増減。フィールドを離れると消える。1回ずつ、出どころ付きで並べる。
            // 増減を直接書き換えた分（記録の無い分）は、出どころ無しの1行にまとめる。
            effectStatChanges(inst, viewer).forEach { part ->
                lines += StatusLine(
                    StatusKind.STAT, statText(part.stat, part.amount),
                    source = part.source, duration = StatusDuration.WHILE_ON_FIELD, amount = part.amount
                )
            }
            withoutRecursion(Unit) {
                continuous.forEach { (source, owner, clause) ->
                    clause.actions.filterIsInstance<ModifyStatAction>()
                        .filter { tellableScope(it.scope) && affects(it.scope, source, owner, inst) }
                        .forEach {
                            val amount = resolveValue(it.amountSpec, owner, source)
                            if (amount != 0) {
                                lines += line(StatusKind.STAT, statText(it.stat, amount), source, amount)
                            }
                        }
                }
            }
        }

        // ---- 制限 ----
        if (!hidden) {
            inst.card.selfRestrictions.forEach {
                lines += StatusLine(
                    StatusKind.RESTRICTION, EffectTextRenderer.selfRestrictionSentence(it),
                    source = inst, intrinsic = true
                )
            }
        }
        fun hits(filters: List<CardFilter>, except: Boolean): Boolean {
            if (!tellable(filters)) return false
            val matches = matchesAll(inst, filters)
            return if (except) !matches else matches
        }
        fun restricted(kind: RestrictionKind): PlayerState = if (onOpponentSide(kind)) opponent else controller
        state.players.forEach { player ->
            player.restrictions
                .filter {
                    it.untilTurn >= state.turn && concerns(it.kind, inst, loc.zone, hidden) &&
                        restricted(it.kind) === player && hits(it.filters, it.except)
                }
                .forEach {
                    lines += StatusLine(
                        StatusKind.RESTRICTION,
                        EffectTextRenderer.restrictionSentence(
                            player.name, it.kind, it.filters, it.except, state.master
                        ),
                        source = originSource(viewer, it.origin),
                        duration = durationUntil(it.untilTurn)
                    )
                }
        }
        withoutRecursion(Unit) {
            continuous.forEach { (source, owner, clause) ->
                clause.actions.filterIsInstance<RestrictAction>()
                    .filter { concerns(it.kind, inst, loc.zone, hidden) && hits(it.filters, it.except) }
                    .forEach { action ->
                        val player = restricted(action.kind)
                        if (playersFor(action.who, owner).any { it === player }) {
                            lines += StatusLine(
                                StatusKind.RESTRICTION,
                                EffectTextRenderer.restrictionSentence(
                                    player.name, action.kind, action.filters, action.except, state.master
                                ),
                                source = sourceFor(viewer, source), duration = StatusDuration.WHILE_SOURCE
                            )
                        }
                    }
            }
        }

        // ---- 許可 ----
        // どちらの許可も、フィールドのモンスターについてのもの。
        if (inst.card.kind == CardKind.MONSTER && loc.zone == ZoneType.MONSTER_ZONE) {
            if (!hidden) {
                inst.card.selfPermissions.forEach {
                    lines += StatusLine(
                        StatusKind.PERMISSION, EffectTextRenderer.selfPermissionSentence(it),
                        source = inst, intrinsic = true
                    )
                }
            }
            controller.permissions
                .filter { it.untilTurn >= state.turn && hits(it.filters, it.except) }
                .forEach {
                    lines += StatusLine(
                        StatusKind.PERMISSION,
                        EffectTextRenderer.permissionSentence(
                            controller.name, it.kind, it.filters, it.except, state.master
                        ),
                        source = originSource(viewer, it.origin),
                        duration = durationUntil(it.untilTurn)
                    )
                }
            withoutRecursion(Unit) {
                continuous.forEach { (source, owner, clause) ->
                    clause.actions.filterIsInstance<PermitAction>()
                        .filter {
                            hits(it.filters, it.except) &&
                                playersFor(it.who, owner).any { p -> p === controller }
                        }
                        .forEach { action ->
                            lines += StatusLine(
                                StatusKind.PERMISSION,
                                EffectTextRenderer.permissionSentence(
                                    controller.name, action.kind, action.filters, action.except, state.master
                                ),
                                source = sourceFor(viewer, source), duration = StatusDuration.WHILE_SOURCE
                            )
                        }
                }
            }
        }

        // ---- 処理の差し替え ----
        // 「墓地へ送られる代わりに除外される」。いちばん先に見つかったものが働く（[replacedDestination] と同じ）。
        withoutRecursion(Unit) {
            continuous.firstNotNullOfOrNull { (source, owner, clause) ->
                clause.actions.filterIsInstance<ReplaceDestinationAction>()
                    .firstOrNull { tellableScope(it.scope) && affects(it.scope, source, owner, inst) }
                    ?.let { source to it }
            }?.takeIf { it.second.to != MoveDestination.GRAVEYARD }?.let { (source, action) ->
                lines += line(StatusKind.REPLACEMENT, "墓地へ送られる代わりに${arrivalLabel(action.to)}", source)
            }
        }

        // ---- 与えられた効果 ----
        // 見ている人に見えないカードでは出さない（中身を知らないうえ、裏側の間は使えない）。
        if (!hidden) {
            withoutRecursion(Unit) {
                continuous.forEach { (source, owner, clause) ->
                    clause.actions.filterIsInstance<GrantEffectAction>()
                        .filter { grant ->
                            grant.granted.hasWork && grant.granted.actions.none { it is GrantEffectAction } &&
                                affects(grant.scope, source, owner, inst)
                        }
                        .forEach { grant ->
                            val body = EffectTextRenderer.grantedClauseToText(grant.granted, state.master)
                            lines += line(StatusKind.GRANTED_EFFECT, "次の効果を得ている「$body」", source)
                        }
                }
            }
        }
        return lines
    }

    /**
     * 発動した効果による増減（[CardInstance.statChanges]）を、[viewer] に見せる形で並べる。攻撃力、守備力の順。
     * 記録の無い分（増減を直接書き換えた分）は、種類ごとに出どころ無しの1つにまとめる。量が0のものは出さない。
     */
    private fun effectStatChanges(inst: CardInstance, viewer: PlayerState?): List<StatPart> =
        StatKind.entries.flatMap { stat ->
            val total = if (stat == StatKind.ATK) inst.atkMod else inst.defMod
            val recorded = inst.statChanges.filter { it.stat == stat && it.amount != 0 }
            val rest = total - recorded.sumOf { it.amount }
            recorded.map {
                StatPart(
                    StatPartKind.EFFECT, stat, it.amount, originSource(viewer, it.origin),
                    StatusDuration.WHILE_ON_FIELD
                )
            } + listOfNotNull(
                StatPart(StatPartKind.EFFECT, stat, rest, duration = StatusDuration.WHILE_ON_FIELD).takeIf { rest != 0 }
            )
        }

    /**
     * [inst] の攻撃力か守備力（[stat]）の内訳。元々の値と、いま効いている増減を1つずつ、出どころと期間付きで並べる
     * （発動した効果による増減、永続の効果による増減、0 未満にならないよう切り上げた分）。
     * 元々の値に増減を全部足すと、必ずいまの値（[atkOf]・[defOf]、盤面に出る値）になる。計算は [atkOf] と同じ順：
     * 元々の値＋発動した効果の増減を 0 で止め、そこへ永続の効果の増減を足して、もう一度 0 で止める。
     *
     * モンスターでなければ null。[viewer] を渡すと、その人に中身が見えないカード（相手の裏側のモンスターなど）では
     * null（元々の値から中身が分かってしまうため）。出どころがその人に見えないカードなら、出どころは伏せる（null）。
     */
    fun statBreakdown(inst: CardInstance, stat: StatKind, viewer: PlayerState? = null): StatBreakdown? = query { statBreakdownNow(inst, stat, viewer) }

    private fun statBreakdownNow(inst: CardInstance, stat: StatKind, viewer: PlayerState?): StatBreakdown? {
        if (inst.card.kind != CardKind.MONSTER) return null
        if (viewer != null && !shownTo(viewer, inst)) return null
        val base = if (stat == StatKind.ATK) inst.card.atk else inst.card.def
        val parts = effectStatChanges(inst, viewer).filter { it.stat == stat }.toMutableList()
        val printed = base + parts.sumOf { it.amount }
        if (printed < 0) parts += StatPart(StatPartKind.FLOOR, stat, -printed)
        val continuous = continuousStatParts(inst, stat).filter { it.second != 0 }
        continuous.forEach { (source, amount) ->
            val own = source === inst
            parts += StatPart(
                StatPartKind.CONTINUOUS, stat, amount,
                source = if (own) inst else sourceFor(viewer, source),
                duration = if (own) StatusDuration.PERMANENT else StatusDuration.WHILE_SOURCE,
                intrinsic = own
            )
        }
        val withBonus = printed.coerceAtLeast(0) + continuous.sumOf { it.second }
        if (withBonus < 0) parts += StatPart(StatPartKind.FLOOR, stat, -withBonus)
        val value = if (stat == StatKind.ATK) atkOf(inst) else defOf(inst)
        return StatBreakdown(stat, base, parts, value)
    }

    /** 差し替えた行き先に着いたことを表す言い方。「除外される」「手札に戻る」など。 */
    private fun arrivalLabel(to: MoveDestination): String = when (to) {
        MoveDestination.GRAVEYARD -> "墓地へ送られる"
        MoveDestination.BANISHED -> "除外される"
        MoveDestination.HAND -> "手札に戻る"
        MoveDestination.DECK_TOP -> "デッキの一番上に戻る"
        MoveDestination.DECK_BOTTOM -> "デッキの一番下に戻る"
    }

    /**
     * [player] にいま掛かっている制限と、与えられている許可を並べる。何も無ければ空。
     * 「CPUはモンスターを特殊召喚できない（このターンの間）」のように、期間と出どころが付く。
     *
     * 発動した効果で掛けたものは、どのカードの効果かが残っていないので出どころは null。
     * [viewer] を渡すと、その人に見えないカードが出どころのときは出どころを伏せる。
     */
    fun playerStatus(player: PlayerState, viewer: PlayerState? = null): List<StatusLine> = query { playerStatusNow(player, viewer) }

    private fun playerStatusNow(player: PlayerState, viewer: PlayerState?): List<StatusLine> {
        val lines = mutableListOf<StatusLine>()
        val continuous = withoutRecursion(emptyList()) { activeContinuous() }

        // ---- 制限 ----
        player.restrictions.filter { it.untilTurn >= state.turn }.forEach {
            lines += StatusLine(
                StatusKind.RESTRICTION,
                EffectTextRenderer.restrictionSentence(player.name, it.kind, it.filters, it.except, state.master),
                source = originSource(viewer, it.origin),
                duration = durationUntil(it.untilTurn)
            )
        }
        withoutRecursion(Unit) {
            continuous.forEach { (source, owner, clause) ->
                clause.actions.filterIsInstance<RestrictAction>()
                    .filter { action -> playersFor(action.who, owner).any { it === player } }
                    .forEach { action ->
                        lines += StatusLine(
                            StatusKind.RESTRICTION,
                            EffectTextRenderer.restrictionSentence(
                                player.name, action.kind, action.filters, action.except, state.master
                            ),
                            source = sourceFor(viewer, source), duration = StatusDuration.WHILE_SOURCE
                        )
                    }
            }
        }

        // ---- 許可 ----
        // 追加の通常召喚。ターンの終わりに1回へ戻る。
        if (player.normalSummonLimit > 1) {
            val left = (player.normalSummonLimit - player.normalSummonsUsed).coerceAtLeast(0)
            // 増やした効果が1枚のカードだけなら、それを出どころにする（何枚もあれば1行にまとめて出どころは書かない）。
            val from = player.extraSummonOrigins.map { it.card }.distinct().singleOrNull()
            lines += StatusLine(
                StatusKind.PERMISSION,
                "${player.name}は通常召喚（セット）を${player.normalSummonLimit}回まで行える（あと${left}回）",
                source = from?.let { sourceFor(viewer, it) },
                duration = StatusDuration.THIS_TURN, amount = left
            )
        }
        player.permissions.filter { it.untilTurn >= state.turn }.forEach {
            lines += StatusLine(
                StatusKind.PERMISSION,
                EffectTextRenderer.permissionSentence(player.name, it.kind, it.filters, it.except, state.master),
                source = originSource(viewer, it.origin),
                duration = durationUntil(it.untilTurn)
            )
        }
        withoutRecursion(Unit) {
            continuous.forEach { (source, owner, clause) ->
                clause.actions.filterIsInstance<PermitAction>()
                    .filter { action -> playersFor(action.who, owner).any { it === player } }
                    .forEach { action ->
                        lines += StatusLine(
                            StatusKind.PERMISSION,
                            EffectTextRenderer.permissionSentence(
                                player.name, action.kind, action.filters, action.except, state.master
                            ),
                            source = sourceFor(viewer, source), duration = StatusDuration.WHILE_SOURCE
                        )
                    }
            }
        }
        return lines
    }
}

/** 効果番号のかわりに「カードの発動そのもの」を表す番号。 */
const val CARD_ACTIVATION = -1

/**
 * 1つの見積もり（発動できるかの確かめ1回と、その中の入れ子の確かめの全部）が開いてよい「もしも」の写しの数（決まり B：
 * [GameEngine.whatIfCopies]）。12通りのランダムな取り方1つなら全部、2つ続けば（12 + 12×12 = 156 枚）その4分の3ほどを
 * 1つずつ確かめ、残りはいちばん悪そうな取り方で見る。1枚の写しは、残りの手順を動かす手間（デスクトップで 0.1 ms 前後）
 * なので、1つの見積もりは十数 ms までで終わる（上限が無かったときは、4つ続くランダムな取り方で 22,000 枚・3〜4 秒）。
 */
internal const val MAX_ESTIMATE_COPIES = 128

/**
 * 1つの読むだけの問い合わせ（光るカードの一覧・使えるカード・断る理由の文・1枚の確かめ）が開いてよい「もしも」の写しの
 * 合計の目安（決まり B：レビュー b6 の F8-4）。問い合わせは、尋ねた人の盤面で見積もりうる数でこれを割った分を、1つの
 * 見積もりの上限にする（多くても [MAX_ESTIMATE_COPIES]、少なくても [MIN_ESTIMATE_COPIES]）。見積もりうる数が
 * MAX_QUERY_COPIES / MIN_ESTIMATE_COPIES（512）を超える盤面だけ、合計は MIN_ESTIMATE_COPIES × その数までになる。
 */
internal const val MAX_QUERY_COPIES = 8 * MAX_ESTIMATE_COPIES

/** 盤面が大きくても、1つの見積もりが開いてよい写しの数（効果の盤面に1枚と、置き直す・表にする1枚）。 */
internal const val MIN_ESTIMATE_COPIES = 2

/**
 * 1つの見積もりを、多くて何回動かすか（決まり B）。1度目で通り、答えが中身の分からないカードの読み方で変わりえたときだけ
 * 見直す（デッキから抜けるカードの組み合わせごと・数の少ない側）。それぞれ同じ写しの上限なので、1つの見積もりが開く写しは
 * 多くても MAX_ESTIMATE_RUNS × その上限。
 */
internal const val MAX_ESTIMATE_RUNS = 3

/** ある行動ができない理由の、種類。画面は種類で見せ方（色や言い回し）を変えられる。 */
enum class RefusalKind {
    /** 今はできない。フェイズが違う、もう行った、場所が空いていない、など。時が来ればできる。 */
    NOT_NOW,

    /** できない決まりになっている。カードの性質や、掛かっている制限によるもの。 */
    NOT_ALLOWED,

    /**
     * そもそも自分から行う操作ではない。永続効果、条件を満たすと聞かれる誘発効果、
     * セットしてから使う罠など。誤りではないので、赤い警告にはしない。
     */
    NOT_NEEDED
}

/** できない行動の理由。[text] はそのまま画面に出せる文。 */
data class ActionRefusal(val text: String, val kind: RefusalKind)

/** いま効いているものの種類。 */
enum class StatusKind {
    /** 「戦闘では破壊されない」などの耐性。 */
    PROTECTION,

    /** 攻撃を封じられている。 */
    ATTACK_LOCK,

    /** 攻撃力・守備力の増減。 */
    STAT,

    /** 「〜できない」という制限。 */
    RESTRICTION,

    /** 「〜できる」という許可。 */
    PERMISSION,

    /** 「墓地へ送られる代わりに除外される」のような、行き先の差し替え。 */
    REPLACEMENT,

    /** 別のカードの永続効果で与えられている効果。[StatusLine.text] にその効果の文が入る。 */
    GRANTED_EFFECT
}

/** いつまで続くか。 */
enum class StatusDuration(val label: String) {
    THIS_TURN("このターンの間"),
    NEXT_TURN("次のターンの終わりまで"),

    /** 出どころのカードが、その場所にある間。 */
    WHILE_SOURCE("そのカードがある間"),

    /** カード自身の決まりなど、ずっと。 */
    PERMANENT(""),

    /** フィールドにある間（発動した効果による増減）。 */
    WHILE_ON_FIELD("フィールドにある間")
}

/**
 * 盤面でいま効いているもの1つ。[GameEngine.statusOf] と [GameEngine.playerStatus] が返す。
 *
 * [text] は「戦闘では破壊されない」「攻撃力 +500」のような、そのまま出せる文。
 * [source] はそれを与えているカード（発動した効果によるものなど、分からなければ null）。
 */
data class StatusLine(
    val kind: StatusKind,
    val text: String,
    val source: CardInstance? = null,
    val duration: StatusDuration = StatusDuration.PERMANENT,
    /** カード自身に書かれている決まりか。そのときは出どころを書かない。 */
    val intrinsic: Boolean = false,
    /** 攻撃力・守備力の増減なら、その量。 */
    val amount: Int = 0
) {
    /** 出どころと期間を添えた1行。例：「守りの旗」の効果：戦闘では破壊されない（そのカードがある間） */
    val sentence: String
        get() = buildString {
            if (source != null && !intrinsic) append("「${source.card.name}」の効果：")
            append(text)
            if (duration.label.isNotEmpty()) append("（${duration.label}）")
        }
}

object EffectNumbers {
    private val CIRCLED = listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩")
    fun circled(index: Int): String = CIRCLED.getOrElse(index) { "(${index + 1})" }
}
