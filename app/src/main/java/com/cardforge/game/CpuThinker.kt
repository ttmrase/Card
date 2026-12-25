package com.cardforge.game

import androidx.compose.runtime.snapshots.MutableSnapshot
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

// ===========================================================================
// CPU の考えを、画面を描く糸（スレッド）の外で動かす（p）
//
// いままで CPU の考え（「もしも」の盤面・点数・深い読み・問い合わせへの答えを決める読み）は、デュエルを動かす糸の上で動いて
// いた。画面では、それは描画の糸なので、重い盤面では考えている間、画面が止まっていた。
//
// ここでは「考える」ところだけを別の糸に移す。本当に盤面を変えること（エンジンの操作・問い合わせの答えを返すこと・
// 画面への合図・手の間の待ち）は、いままでどおりデュエルを動かす糸で、同じ順に起きる。考えは純粋：同じ盤面なら同じ手を返し、
// 本物の盤面を何も変えない。
//
// 考え1つ（[CpuThought]）は、こう動く。
// 1. デュエルを動かす糸で、本物の盤面を写す：Compose の状態は、捨てるためのスナップショット（[CpuThought.view]）。
//    スナップショットの外の値（発動中・見せている最中のカード、このターンの出来事、ログと合図の通し番号）は写し
//    （[GameState.Loose]）。
// 2. 考える糸で、そのスナップショットに入り、写しの値が見える状態で考える。「もしも」の盤面は、そのスナップショットの中の
//    入れ子。考えの途中で中断（suspend）はしない（中断すると、スナップショットと写しが別の糸に取り残される）。
// 3. デュエルを動かす糸に戻って、答えを受け取る。写しの通し番号の進みだけを本物に足す（いままでも「もしも」は通し番号を
//    進めていたので、同じ考えなら同じ番号になる）。スナップショットは捨てる。
//
// 考えている間も、画面は本物の盤面を読んでよい（Compose の状態は、考えの中の書き込みが見えないスナップショットの外。
// スナップショットの外の値は、考える糸だけが写しを見る）。降参・コントローラを閉じると、考えは次の「もしも」の入口で
// 打ち切られ（[CpuThought.poll]）、何も残さない（答えは使われず、通し番号も足さない）。
//
// 考えるときに使わないもの：本物のエンジン（[GameEngine] の中の値は、画面の問い合わせと共有なので、考える糸からは
// 触らない）。本物のエンジンへの問い合わせ（発動できるカード・攻撃の見通しなど）は、デュエルを動かす糸に残る。
// ===========================================================================

/**
 * CPU の考えをどの糸で動かすか。既定の [INLINE] は、いままでどおり呼んだ糸のまま（テストも描画ハーネスも、いままでと同じに
 * 動く）。[background] は、考えるところだけを別の糸で動かす（画面のデュエルが使う）。どちらでも手は同じ。
 */
class CpuThinker private constructor(
    /** 考えを動かす道具（ディスパッチャ）。null なら呼んだ糸のまま。 */
    internal val dispatcher: CoroutineDispatcher?
) {
    /** 呼んだ糸のまま考えるか。 */
    val inline: Boolean get() = dispatcher == null

    /**
     * [block]（CPU の考え）を動かして、その答えを返す。[INLINE] なら、そのまま呼ぶ（いままでと同じ）。そうでなければ、[state] を
     * 写してから別の糸で動かし、答えをこの糸で返す（このファイルの頭）。「もしも」の盤面の中から呼ばれたとき、すでに考えている
     * 糸から呼ばれたとき、スナップショットの中から呼ばれたときは、呼んだ糸のまま動かす（入れ子の考えは作らない）。
     *
     * [block] は途中で中断してはいけない（中断しない `yield` は構わない：考える糸の上では、中断せずにすぐ戻る）。
     */
    internal suspend fun <R> think(state: GameState, block: suspend () -> R): R {
        val d = dispatcher
        if (d == null || CpuSandbox.inside || state.thinkingHere || Snapshot.isInSnapshot) return block()
        CpuThought.onStart?.invoke(state)
        val thought = CpuThought(state)
        try {
            val result = withContext(d) { thought.run(coroutineContext[Job], block) }
            thought.commit()
            return result
        } finally {
            thought.close()
        }
    }

    companion object {
        /** 呼んだ糸のまま考える（既定）。 */
        val INLINE = CpuThinker(null)

        /** 考えるところだけを、画面の外の糸（[Dispatchers.Default]）で動かす。 */
        fun background(): CpuThinker = CpuThinker(Dispatchers.Default)

        /** 考えるところだけを [dispatcher] で動かす（テストが、決まった糸を渡す）。 */
        fun on(dispatcher: CoroutineDispatcher): CpuThinker = CpuThinker(dispatcher)
    }
}

/**
 * 考え1つ（このファイルの頭）。作る・[commit]・[close] はデュエルを動かす糸で、[run] は考える糸で呼ぶ。
 */
internal class CpuThought(private val state: GameState) {

    /** 考える糸から見える、スナップショットの外の値の写し。 */
    private val loose = state.copyLooseForThought()
    private val logAtStart = loose.logSeq
    private val signalAtStart = loose.signalSeq

    /** 考えの中で、本物の盤面（このスナップショットそのもの）に書き込もうとした回数（[watchWrites] のときだけ数える）。 */
    private var directWrites = 0

    /** 考えの土台：本物の盤面のスナップショット。適用せずに捨てる。考えの中の「もしも」は、この中の入れ子。 */
    private val view: MutableSnapshot = run {
        var self: Snapshot? = null
        Snapshot.takeMutableSnapshot(
            writeObserver = if (watchWrites) ({ _: Any -> if (Snapshot.current === self) directWrites++ }) else null
        ).also { self = it }
    }

    /** 考えを止める合図を持つ仕事。止められたら、次の [poll] で打ち切る。 */
    @Volatile
    private var job: Job? = null

    /** 考える糸で [block] を最後まで動かす。途中で中断したら、それは考えの誤りとして例外にする。 */
    fun <R> run(job: Job?, block: suspend () -> R): R {
        this.job = job
        state.enterThought(loose)
        val outer = current.get()
        current.set(this)
        try {
            job?.ensureActive()
            return view.enter { runWhole(block) }
        } finally {
            current.set(outer)
            state.leaveThought()
        }
    }

    /** 止められていたら打ち切る（[poll]）。 */
    private fun stopIfCancelled() {
        job?.ensureActive()
    }

    /** 答えを受け取った。通し番号の進みを本物に足す（デュエルを動かす糸で）。 */
    fun commit() {
        state.commitThought(loose.logSeq - logAtStart, loose.signalSeq - signalAtStart)
        if (watchWrites) onDirectWrites?.invoke(directWrites)
    }

    /** スナップショットを捨てる（デュエルを動かす糸で。答えを受け取らなかったときも）。 */
    fun close() {
        view.dispose()
    }

    /** [block] を中断せずに最後まで動かし、答えを返す。中断したら例外。 */
    private fun <R> runWhole(block: suspend () -> R): R {
        var done = false
        var value: Result<R>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
            done = true
            value = result
        })
        check(done) { "CPU の考えが途中で止まった" }
        return value!!.getOrThrow()
    }

    companion object {
        /** この糸でいま動いている考え。 */
        private val current = ThreadLocal<CpuThought?>()

        /**
         * 考えの中なら、止められていないかを見て、止められていれば打ち切る（CancellationException）。考えの外では何もしない。
         * 「もしも」の盤面の入口（CpuSandbox・エンジンの「もしも」）と、考えの手を試す合間に呼ぶ。
         */
        fun poll(state: GameState) {
            if (!state.thinkingHere) return
            current.get()?.stopIfCancelled()
        }

        /**
         * テスト用：true なら、考えが本物の盤面（考えの土台のスナップショットそのもの）に書き込もうとした回数を数え、
         * [onDirectWrites] に渡す。考えは純粋なので、いつも 0 のはず。
         */
        @Volatile
        internal var watchWrites = false

        @Volatile
        internal var onDirectWrites: ((Int) -> Unit)? = null

        /** テスト用：別の糸での考えを1つ始める直前に、デュエルを動かす糸で呼ぶ（盤面はまだ写していない）。 */
        @Volatile
        internal var onStart: ((GameState) -> Unit)? = null
    }
}

/**
 * 「もしも」の盤面の手間（[CpuSandbox.work]）を、糸ごとに数える。
 *
 * 手間は、CPU の「もしも」1回の中で進んだスナップショットの番号の数（エンジンが写しの上に「もしも」を1回作るたびに2つ進む）。
 * いままでは、スナップショットの番号（どの糸のものも通しの番号）の差で数えていたので、ほかの糸（画面）が同じ間に
 * スナップショットを作ると数が増え、同じ盤面でも手が変わりえた。ここでは、この糸が作った入れ子のスナップショットを数えて、
 * 同じ数を出す：番号の差は、CPU の「もしも」の最後の直の子を作ったところまでに、その下で作ったスナップショットの数の2倍と、
 * 「もしも」を作ったときに親が進んだ1つ（直の子が1つも無ければ 0）。1つの糸だけが動いているときは、番号の差と同じになる
 * （テストが確かめる）。
 */
internal object WhatIfWork {

    private class Frame(val snapshot: Snapshot, val start: Long) {
        var lastChild = -1L
    }

    private class Tally {
        var made = 0L
        val frames = ArrayList<Frame>(4)
    }

    private val tally = ThreadLocal.withInitial { Tally() }

    /** いまのスナップショット [parent] の中に、入れ子のスナップショットを1つ作った（作った直後に呼ぶ）。 */
    fun made(parent: Snapshot) {
        val t = tally.get()
        t.made++
        val frames = t.frames
        for (i in frames.lastIndex downTo 0) {
            if (frames[i].snapshot === parent) {
                frames[i].lastChild = t.made
                return
            }
        }
    }

    /** CPU の「もしも」 [snapshot] の手間を数え始める（[made] のあと、入る前に呼ぶ）。 */
    fun open(snapshot: Snapshot): Any {
        val frame = Frame(snapshot, tally.get().made)
        tally.get().frames.add(frame)
        return frame
    }

    /** [open] した「もしも」の手間を数え終える。スナップショットの番号の差と同じ数を返す。2度目からは何もしない（0）。 */
    fun close(handle: Any): Long {
        val frame = handle as Frame
        if (!tally.get().frames.remove(frame)) return 0L
        return if (frame.lastChild < 0) 0L else 1L + 2L * (frame.lastChild - frame.start)
    }
}
