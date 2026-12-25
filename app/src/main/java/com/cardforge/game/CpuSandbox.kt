package com.cardforge.game

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

// ===========================================================================
// CPU の1手先読み（レビュー b6 の CPU-3・CPU-4・CPU-5・CPU-6・CPU-8・CPU-9）
//
// CPU は「この手を打ったら盤面はどうなるか」を、本物の盤面を変えずに試してから打つ。試すのは「もしも」の盤面
// （Compose のスナップショット。抜けると全部元に戻る）の上で、そこに作った別のエンジンに、本物と同じ関数（発動・召喚）を
// 呼ばせる。効果の中身を CPU が読み解かなくても、プレイヤーが作ったどんなカードでも、エンジンが処理したとおりの結果が分かる。
//
// 公平さ（CPU の席が知ってよいことだけで決める）：
// - 相手の手札・デッキ・伏せたカードのうち、CPU が知ってはいけないもの（Visibility.kt の mayKnow）は、写しの中では
//   中身の無い代わりのカード（[CpuSandbox.standIns]）に置き換える。試した結果は、隠れたカードが何であっても同じになる。
//   （知ってよいかは CpuKnowledge.kt の CpuSight.knows で尋ねる。既定の K0 では mayKnow そのもの。a2 の K2・K3 では、相手の場の
//   裏側・手札も本物のまま写す。デッキはどの段階でも代わりのカード。）
// - 自分のデッキも、並びは知らない。写しの中ではカードの ID の順に並べ直す（中身の組み合わせは知ってよい：サーチで見る）。
// - 乱数は固定の種。同じ盤面なら、何度試しても同じ結果になる（テストで決めた種のまま再現できる）。
// - 写しの中の問い合わせには、CPU の側は [answers] が、相手の側は「何もしない」が答える（相手の伏せカードは代わりの
//   カードなので、もともと何もできない）。
//
// 写しの外に残るもの（スナップショットの外の値）は、ここで覚えて戻す：ログや合図の受け口（画面・記録に届けない）、
// 発動中・見せている最中のカードの並び、このターンの出来事の記録。合図とログの通し番号は進むだけで、困ることはない
// （CPU は合図の数を、試すのとは別の時に数える）。
// CPU が画面の外の糸で考えているときは（CpuThinker.kt）、これらはその糸から見える写しなので、本物は覚えて戻す前から
// 変わらない。「もしも」の手間（[CpuSandbox.work]）は、この糸が作ったスナップショットで数える（WhatIfWork）。
// ===========================================================================

/** 写しの中の、CPU から見えないカードの代わり。中身が無いので、何にも当てはまらず、何も起こさない。 */
internal object CpuStandIns {
    /** 相手の裏側のモンスター。表示形式だけは見えている。攻守は「よくある値」として 1500 とみなす。 */
    val faceDownMonster = CardDef(
        id = "cpu-blind-monster", name = "（見えないモンスター）", kind = CardKind.MONSTER,
        level = 4, atk = GUESSED_STAT, def = GUESSED_STAT
    )

    /** 相手の伏せた魔法・罠。魔法か罠かも見えない。 */
    val setCard = CardDef(id = "cpu-blind-set", name = "（見えない伏せカード）", kind = CardKind.TRAP)

    /** 相手の手札・デッキのカード。種類も見えない。 */
    val hiddenCard = CardDef(id = "cpu-blind-card", name = "（見えないカード）", kind = CardKind.SPELL)

    /** 見えない裏側のモンスターの攻撃力・守備力とみなす値。 */
    const val GUESSED_STAT = 1500

    /**
     * 深い読み（d1）で、相手が次のターンに出しそうなモンスター（[CpuJudge.incoming] の見込みと同じ攻撃力 [GUESSED_STAT]、
     * 効果なし）。相手の手札の代わりのカード1枚を、これとみなす。中身は決まった値なので、相手の本当の手札で変わらない。
     */
    val guessedMonster = CardDef(
        id = "cpu-guessed-monster", name = "（相手が出しそうなモンスター）", kind = CardKind.MONSTER,
        level = 4, atk = GUESSED_STAT, def = GUESSED_STAT
    )

    /** 代わりのカードか。 */
    fun isStandIn(card: CardInstance): Boolean =
        card.card === faceDownMonster || card.card === setCard || card.card === hiddenCard || card.card === guessedMonster

    /**
     * 写しの盤面（深い読み）で、[opponent] の手札の代わりのカードの最初の1枚を [guessedMonster] にする（相手の次のターンの
     * 召喚の見込み）。代わりのカードが無ければ何もしない。写しの中だけで呼ぶ。
     */
    fun guessSummon(opponent: PlayerState): CardInstance? {
        val i = opponent.hand.indexOfFirst { it.card === hiddenCard }
        if (i < 0) return null
        val blind = opponent.hand[i]
        val guess = CardInstance("cpu-guessed-${blind.uid}", guessedMonster).also { it.ownerIndex = blind.ownerIndex }
        opponent.hand[i] = guess
        return guess
    }
}

/**
 * CPU（[me] の席）の「もしも」の盤面。[look] で1手を試し、結果の盤面を読む。
 *
 * 試すたびに [runs] が1つ増える（1つの判断で何回試したかをテストが数える：時間ではなく回数で、重さの上限を確かめる）。
 * 写しの中でエンジンが見積もりに使った手間は [work] に足す。
 */
internal class CpuSandbox(private val state: GameState, private val me: Int) {

    /** これまでに試した回数（[look] と [read] の数）。 */
    var runs = 0L
        private set

    /**
     * これまでの「もしも」の中で、エンジンが自分の「もしも」（発動できるかの見積もりなど）に使った手間の合計。
     * 写しの中で進んだスナップショットの番号の数で数える：エンジンが写しの上に「もしも」を1回作るたびに、写しの番号は
     * 2つ進む（入れ子のスナップショットの番号と、写し自身の新しい番号）。時間ではなく数なので、同じ盤面なら同じ値になる。
     * 対戦の終わりのほうでは、墓地からランダムに選ぶコストのようなカードの見積もりが、1回の「もしも」で数千になる
     * （レビュー b6 の R2-6）。
     */
    var work = 0L
        private set

    /**
     * 計測用：これまでの「もしも」の中で、盤面の状態（Compose の状態）を読んだ回数。[countReads] が true のときだけ数える
     * （既定は数えない。数えても判断は変わらない：読みの見張りを付けるだけ）。入れ子の「もしも」の中の読みも入る。
     */
    var stateReads = 0L
        private set

    /** 計測用：[stateReads] を数えるか（テストと計測だけが入れる）。 */
    @Volatile
    internal var countReads = false

    /**
     * 「もしも」の盤面で [act] を打ち、そのあとの盤面を [read] で読む。本物の盤面は変わらない。
     *
     * [cpu] は写しの中の CPU の席の答え手（写しの [GameState] を受け取って作る）。相手の席には [CpuSandboxOpponent] が
     * 答える。答え手が途中で待つ（中断する）と、その手は試せなかったものとして null を返す。写しの中でエンジンが例外を
     * 出したときも null。
     */
    fun <R> look(
        cpu: (GameState) -> Interaction,
        act: suspend GameEngine.() -> Unit,
        /**
         * 相手の席の答え手（深い読み：d1）。null なら [CpuSandboxOpponent]（何もしない）。写しの中の相手の見えないカードは
         * 代わりのカードなので、どんな答え手でも、答えに使えるのは相手の見えているカードだけ。
         */
        opponent: ((GameState) -> Interaction)? = null,
        /**
         * false なら、相手の見えないカードを代わりのカードにしない（[AiController.peekInRollouts]：わざと不公平にした CPU を、
         * 入れ替えの確かめが見つけることを確かめる対照のためだけのもの）。
         */
        blind: Boolean = true,
        /**
         * 写しの中の状態の読み1回ごとに呼ぶ（深い読み：d1。読み1本の手間を、読んだ回数で数える）。写しの中の写しの読みも入る
         * （入れ子のスナップショットは、外の読みの見張りを受け継ぐ）。null なら見張らない（いまの CPU）。
         */
        reads: ((Any) -> Unit)? = null,
        read: GameEngine.() -> R
    ): R? = sandboxed(blind, reads) {
        val engine = GameEngine(state, Seats(cpu(state), me, opponent?.invoke(state) ?: CpuSandboxOpponent), kotlin.random.Random(SEED))
        fun deckOf(p: PlayerState) =
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>()).also { it.addAll(p.deck) }
        val mineBefore = deckOf(state.players[me])
        val theirsBefore = deckOf(state.players[1 - me])
        flow = DeckFlow.NONE
        if (!runNow { engine.act() }) null else {
            val mine = state.players[me]
            val theirs = state.players[1 - me]
            flow = DeckFlow(
                toMyHand = mine.hand.count { it in mineBefore },
                toMyField = (mine.monsters + mine.spellsAndTraps).count { it in mineBefore },
                // 相手のデッキのカードは中身の無い代わりのカードだが、同じ物のまま動くので、枚数は数えられる。
                toOpponent = (theirs.hand + theirs.monsters + theirs.spellsAndTraps).count { it in theirsBefore }
            )
            engine.read()
        }
    }

    /**
     * 試した手で、デッキから手札・場に来たカードの枚数（ドロー・サーチ・デッキからの特殊召喚やセット）：自分のデッキから
     * 自分の手札へ（[toMyHand]）・自分の場へ（[toMyField]）、相手のデッキから相手の手札・場へ（[toOpponent]）。
     * デッキから墓地・除外へ送っただけのカードは数えない（レビュー b6 の R2-1）。
     */
    class DeckFlow(val toMyHand: Int = 0, val toMyField: Int = 0, val toOpponent: Int = 0) {
        companion object {
            val NONE = DeckFlow()
        }
    }

    /** いま読んでいる「もしも」（[look]）の [DeckFlow]。[look] の読む関数の中でだけ意味がある。 */
    var flow = DeckFlow.NONE
        private set

    /** 写しの中の答え手の振り分け：CPU の席は [cpu]、相手の席は [other]（ふつうは [CpuSandboxOpponent]）。 */
    private class Seats(private val cpu: Interaction, private val me: Int, private val other: Interaction) : Interaction {
        private fun of(playerIndex: Int): Interaction = if (playerIndex == me) cpu else other
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(
            playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
        ) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
            of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) =
            of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
            of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) =
            of(playerIndex).chooseOption(playerIndex, prompt, options, info)
        override fun skipsResponses(playerIndex: Int) = of(playerIndex).skipsResponses(playerIndex)
    }

    /** 何も打たずに、写しの盤面（見えないカードを代わりのカードにしたもの）を読む。 */
    fun <R> read(read: GameEngine.() -> R): R? = sandboxed {
        GameEngine(state, Passive, kotlin.random.Random(SEED)).read()
    }

    private fun <R> sandboxed(blind: Boolean = true, reads: ((Any) -> Unit)? = null, block: () -> R?): R? {
        if (Snapshot.current.readOnly) return Snapshot.global { sandboxed(blind, reads, block) }
        // 別の糸で考えているときは、止められていればここで打ち切る（CpuThinker.kt）。
        CpuThought.poll(state)
        runs++
        // ここで覚えて戻す4つ（受け口・発動中・見せている最中・このターンの出来事）は、スナップショットの外の値。別の糸で
        // 考えているときは、その糸から見える写し（GameState の Loose）を覚えて戻すので、本物には触らない。
        val listener = state.listener
        val activating = state.activating.toList()
        val revealing = state.revealing.toList()
        val events = state.eventsThisTurn.toList()
        val parent = Snapshot.current
        // 計測用の読みの数え（[countReads]）：この糸でいちばん外の「もしも」だけに付ける（入れ子は外の見張りを受け継ぐ）。
        val observer: ((Any) -> Unit)? = if (countReads && nesting.get() == 0) {
            { x: Any -> stateReads++; reads?.invoke(x) }
        } else reads
        val sandbox = Snapshot.takeMutableSnapshot(readObserver = observer)
        WhatIfWork.made(parent)
        val firstId = sandbox.id
        val counting = WhatIfWork.open(sandbox)
        state.listener = null
        val outer = nesting.get()
        nesting.set(outer + 1)
        try {
            return sandbox.enter {
                if (blind) blindOut()
                try {
                    block()
                } finally {
                    // 手間は、この糸が作った入れ子のスナップショットで数える（WhatIfWork：ほかの糸が同じ間にスナップショットを
                    // 作っても変わらない）。1つの糸だけなら、スナップショットの番号の差（いままでの数え方）と同じ数になる。
                    val counted = WhatIfWork.close(counting)
                    work += counted
                    onWork?.invoke(counted, (Snapshot.current.id - firstId).coerceAtLeast(0).toLong())
                }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 写しの中のエンジンの不具合で、CPU の番を止めない。その手は試せなかったことにする。
            return null
        } finally {
            // 写しの中で例外が出て数え終えていなければ、ここで数えるのをやめる（数えた分は足さない：いままでと同じ）。
            WhatIfWork.close(counting)
            nesting.set(outer)
            sandbox.dispose()
            state.listener = listener
            state.activating.clear(); state.activating.addAll(activating)
            state.revealing.clear(); state.revealing.addAll(revealing)
            state.eventsThisTurn.clear(); state.eventsThisTurn.addAll(events)
        }
    }

    /**
     * 写しの中で、CPU が知ってはいけないカードを代わりのカードにし、自分のデッキを ID の順に並べる。
     * このターンの出来事の記録に出てくる見えないカードも、代わりのカードに差し替える（記録はスナップショットの外なので、
     * 呼んだ側が終わったあとに戻す）。
     */
    private fun blindOut() {
        val swapped = java.util.IdentityHashMap<CardInstance, CardInstance>()
        var n = 0
        fun standIn(original: CardInstance, def: CardDef): CardInstance =
            CardInstance("cpu-blind-${n++}", def).also { blind ->
                blind.ownerIndex = original.ownerIndex
                blind.position = original.position
                blind.faceDown = original.faceDown
                blind.setOnTurn = original.setOnTurn
                blind.summonedOnTurn = original.summonedOnTurn
                blind.positionChangedThisTurn = original.positionChangedThisTurn
                blind.hasAttacked = original.hasAttacked
                swapped[original] = blind
            }
        fun hidden(card: CardInstance) = !CpuSight.knows(state, card, me)

        for (player in state.players) {
            if (player.index == me) continue
            for (i in player.hand.indices) {
                val card = player.hand[i]
                if (hidden(card)) player.hand[i] = standIn(card, CpuStandIns.hiddenCard)
            }
            for (i in player.deck.indices) {
                val card = player.deck[i]
                if (hidden(card)) player.deck[i] = standIn(card, CpuStandIns.hiddenCard)
            }
            for (i in player.monsterZones.indices) {
                val card = player.monsterZones[i] ?: continue
                if (hidden(card)) player.monsterZones[i] = standIn(card, CpuStandIns.faceDownMonster)
            }
            for (i in player.spellTrapZones.indices) {
                val card = player.spellTrapZones[i] ?: continue
                if (hidden(card)) player.spellTrapZones[i] = standIn(card, CpuStandIns.setCard)
            }
        }
        // 自分のデッキの並びは知らない。知ってよいのは何が入っているかだけ。
        val mine = state.players[me]
        val ordered = mine.deck.sortedWith(compareBy<CardInstance>({ it.card.id }, { it.card.name }))
        mine.deck.clear()
        mine.deck.addAll(ordered)

        if (swapped.isNotEmpty()) {
            val events = state.eventsThisTurn.map { event ->
                event.copy(
                    card = event.card?.let { swapped[it] ?: it },
                    sourceCard = event.sourceCard?.let { swapped[it] ?: it },
                    cards = event.cards.map { swapped[it] ?: it }
                )
            }
            state.eventsThisTurn.clear()
            state.eventsThisTurn.addAll(events)
        }
    }

    /** [block] を最後まで動かす。答え手が待った（中断した）なら false。 */
    private fun runNow(block: suspend () -> Unit): Boolean {
        var finished = false
        var failure: Throwable? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
            finished = true
            failure = result.exceptionOrNull()
        })
        failure?.let { throw it }
        return finished
    }

    /** 何も聞かれない読むだけの写しの答え手。聞かれたら、何もしない答えを返す。 */
    private object Passive : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            candidates.take(min)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
        override suspend fun confirm(playerIndex: Int, prompt: String) = false
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
        override fun skipsResponses(playerIndex: Int) = true
    }

    companion object {
        /** 写しのエンジンの乱数の種。決めておくので、同じ盤面なら試した結果も同じ。 */
        const val SEED = 20261213L

        /** この糸（スレッド）で、いま入っている「もしも」の盤面の数（入れ子なら2以上）。写しは呼んだ糸の上で最後まで動く。 */
        private val nesting: ThreadLocal<Int> = ThreadLocal.withInitial { 0 }

        /**
         * いま「もしも」の盤面の中か（この糸で）。写しの盤面で、席ごとの知ってよいことの段階と覚え（CpuKnowledge.kt）を
         * 変えないために [CpuSight] が尋ねる：写しの中のカードの動きは、写しを捨てると元に戻るが、覚えはスナップショットの外にある。
         */
        val inside: Boolean get() = nesting.get() > 0

        /**
         * テスト用：「もしも」1回ごとに、数えた手間（[WhatIfWork]）と、スナップショットの番号の差（いままでの数え方）を受け取る。
         * 1つの糸だけで打つ対戦なら、2つはいつも同じ。null なら呼ばない。
         */
        @Volatile
        internal var onWork: ((counted: Long, idDelta: Long) -> Unit)? = null
    }
}

/**
 * 写しの中の相手の席の答え手：何もしない。応答せず（[skipsResponses]）、「〜できる」は断り、選ぶなら最少の枚数を
 * 並んだ順に選ぶ。相手の手札と伏せカードは代わりのカードなので、どう答えても見えない情報は使わない。
 */
internal object CpuSandboxOpponent : Interaction {
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        candidates.take(min)
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = false
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
    override fun skipsResponses(playerIndex: Int) = true
}
