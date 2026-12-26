package com.cardforge.learn

import com.cardforge.data.duelReadyDecks
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuReadingPlan
import com.cardforge.game.CpuReadingPlans
import com.cardforge.game.CpuTuning
import com.cardforge.model.Library
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// ===========================================================================
// 「CPUを鍛える」の1回（[CpuTrainingSession]）。画面の外の糸（スレッド）で、プレイヤーのデッキどうしで CPU を戦わせて鍛え、
// 最後に、鍛えた CPU を学ぶ前の CPU と鏡の対戦で確かめる。画面には依存しない：画面の回転より長く生きる持ち主（ViewModel など）が
// 持ち、[progress] を画面に出す（A1-R3）。
//
// 時間：プレイヤーが選んだ分（[TrainingRequest.minutes]）で終わる。そのうち [CHECK_SHARE]（3 割）を最後の確かめに取っておく。
// 王者がまだ学ぶ前の CPU のまま（何も学んでいない）なら確かめは要らないので、最後まで鍛える。[stop] でいつでも止められ、
// 止めたところまでの王者と、途中の値はファイルに残る（次の回はそこから続く：A1-R6）。
//
// 人手：対戦を打つ糸は、端末の芯の数 − 1（多くて 3、少なくて 1）。結果は対戦の番号の順に足すので、何人で打っても同じ結果。
//
// 安全：1局ごとに見張る（問い合わせの数・1局の時間・CPU が進めない・例外）。外れた局は無効として数え、無効が多すぎれば理由を
// 付けてやめる。止める・時間切れのときは、打っている対戦を待たない（次の問い合わせで、その対戦は打ち切られる）。
// 対戦がまったく返ってこない糸（エンジンが止まった）は見捨てて、代わりの糸を作る（2 本まで。それより多ければやめる）。
// ===========================================================================

/** 鍛える1回の頼み。 */
class TrainingRequest internal constructor(
    /** 鍛える時間（ミリ秒。確かめも含む）。 */
    val budgetMillis: Long,
    /**
     * 最後の確かめを打つ読み：プレイヤーが対戦で会う CPU の読み（設定の「CPU の読み」の段の組み立て。game/CpuProduct.kt）。
     * 確かめの両方の席（鍛えた CPU と学ぶ前の CPU）に載せる。記録には、この組み立ての名前（[CpuReadingPlan.name]）で残す。
     * 鍛える対戦そのものは、いつも深く読まずに打つ（学ぶ値は読みに依らない。p-cpu-train の §6.4）。
     */
    val checkReading: CpuReadingPlan = CpuReadingPlans.F,
    /** テスト用：鍛える局の数の上限（時間より先に届けば、確かめへ進む）。 */
    internal val maxTrainingGames: Int? = null,
    /** テスト用：確かめの組の数の上限。 */
    internal val maxCheckGroups: Int? = null,
    /** テスト用：確かめをしない。 */
    internal val check: Boolean = true
) {
    /**
     * 確かめを、いつも読む深さ [checkDepth]（d1 の [CpuDepth]、山場の読みなし）で打つ頼み（d2 の前の頼み方。テストと実験が使う）。
     * 記録の名前は、いままでの深さの名前（[DepthNames]）。
     */
    internal constructor(budgetMillis: Long, checkDepth: CpuDepth, maxTrainingGames: Int? = null, maxCheckGroups: Int? = null, check: Boolean = true) :
        this(budgetMillis, CpuReadingPlan(DepthNames.of(checkDepth), depth = checkDepth), maxTrainingGames, maxCheckGroups, check)

    val minutes: Int get() = ((budgetMillis + 59_999) / 60_000).toInt()

    companion object {
        /** 画面が出す時間（分）。 */
        val OFFERED_MINUTES = listOf(5, 15, 30, 60)

        /** [minutes] 分（1〜240）、確かめは読み [checkReading]（設定の段の組み立て）で。 */
        fun ofMinutes(minutes: Int, checkReading: CpuReadingPlan = CpuReadingPlans.F): TrainingRequest {
            require(minutes in 1..240) { "minutes" }
            return TrainingRequest(minutes * 60_000L, checkReading)
        }
    }
}

/** 鍛える1回の段階。 */
enum class TrainingPhase { PREPARING, TRAINING, CHECKING, FINISHED, STOPPED, FAILED }

/** 画面に出す進み具合。数はこの回のもの（[totalGames] だけはこれまでの全部）。 */
data class TrainingProgress(
    val phase: TrainingPhase = TrainingPhase.PREPARING,
    /** 止まった・断った・失敗した理由（そのまま出せる文）。ほかに知らせること（デッキが1つだけ など）も入る。 */
    val reason: String? = null,
    val elapsedMillis: Long = 0,
    val leftMillis: Long = 0,
    val budgetMillis: Long = 0,
    /** この回に打った局（鍛える局と確かめの局。無効の局も入る）。 */
    val games: Int = 0,
    val trainingGames: Int = 0,
    val checkGames: Int = 0,
    val voidGames: Int = 0,
    /** これまでに鍛えた局の全部（この回を含む。確かめの局は入れない）。 */
    val totalGames: Int = 0,
    /** この回に決着した王者の入れ替えの試し（挑戦者の回）。 */
    val rounds: Int = 0,
    /** そのうち、挑戦者が王者になった数。 */
    val accepted: Int = 0,
    /** この回に王者が替わった。 */
    val championChanged: Boolean = false,
    /** この回に打ち終えた確かめの組（打っている間も進む）。 */
    val checkGroups: Int = 0,
    /**
     * この回の確かめでの、鍛えた CPU の勝ち・負け。確かめが記録に数えられてから（時間いっぱいまで打って終わったとき）だけ入り、
     * それまでは 0：途中の勝ち負けを見て止めどきを選べないように（TrainingStats.kt の頭）。途中で止めた確かめは数えないので 0 のまま。
     */
    val checkWins: Int = 0,
    val checkLosses: Int = 0,
    /** 終わったとき：これまでの確かめを足した結果（この回に確かめなければ null）。 */
    val result: CheckedModel? = null,
    val workers: Int = 0,
    /** 前の回からの読み替え（直したカードの数など）。 */
    val resume: ResumeNote? = null
) {
    val finished: Boolean get() = phase == TrainingPhase.FINISHED || phase == TrainingPhase.STOPPED || phase == TrainingPhase.FAILED
}

/** 時計（テストが差し替える）。 */
fun interface TrainingClock {
    fun nanos(): Long

    companion object {
        val SYSTEM = TrainingClock { System.nanoTime() }
    }
}

/** 1局の見張りの上限。 */
internal class GameLimits(
    /**
     * 1局の問い合わせ（とターンの終わり）の数の上限。ふつうの対戦は数百〜数千（60 ターンの重い対戦でも 1 万に届かない見込み）。
     * 数で決まるので、同じ種なら同じ局が無効になる（何人で打っても同じ結果のまま）。
     */
    val maxPrompts: Int = 100_000,
    /**
     * 1局の時間の上限（ナノ秒。壁時計）。この机の上の重い対戦でも長くて 12 秒、スマホで（見込み）その 5〜10 倍。画面が
     * 忙しくて鍛える糸に手が回らないと、ふつうの対戦でもここに届きうるので、大きめにしてある（届いた局は無効）。
     */
    val maxNanos: Long = 300_000_000_000L,
    /** 上限を過ぎても見張りに一度も来ない対戦を、見捨てるまでの猶予。 */
    val abandonAfterNanos: Long = 60_000_000_000L,
    /** 見捨ててよい糸の数（それより多ければ、その回をやめる）。 */
    val maxLostWorkers: Int = 2
)

/** 1局を打つ口（テストが差し替える：例外を出す対戦、終わらない対戦）。[guard] を問い合わせごとに呼ぶこと。 */
internal fun interface DuelRunner {
    fun play(library: Library, spec: GameSpec, guard: () -> Unit): GameOutcome
}

/**
 * ふつうの打ち方（[CpuSelfPlay.play]）。両方の席に、対戦で使う CPU と同じ製品の決まり（[CpuProduct]：いまは対戦の中の覚えと、デッキの残りの差）を
 * 載せる：鍛える対戦も確かめの対戦も、プレイヤーが対戦で会う CPU どうしで打つ（f1）。
 */
internal val SELF_PLAY_RUNNER = DuelRunner { library, spec, guard -> playSpec(library, spec, guard, CpuProduct::compose) }

/** 製品の決まりを載せない打ち方（いままでの鍛え方。比べる実験のためのもの）。 */
internal val PLAIN_RUNNER = DuelRunner { library, spec, guard -> playSpec(library, spec, guard) { it } }

private fun playSpec(library: Library, spec: GameSpec, guard: () -> Unit, rules: (CpuTuning) -> CpuTuning): GameOutcome {
    val duel = SelfPlayDuel(library, spec.deck0, spec.deck1, spec.seed, spec.first, spec.maxTurns)
    val r = CpuSelfPlay.play(duel, CpuSelfPlay.tuned(rules(spec.seat0)), CpuSelfPlay.tuned(rules(spec.seat1)), null, guard)
    return when {
        r.stuck -> GameOutcome.VOID
        r.winner == 0 -> GameOutcome.SEAT0
        r.winner == 1 -> GameOutcome.SEAT1
        else -> GameOutcome.UNDECIDED
    }
}

/** 見張りが対戦を打ち切るときの合図（エンジンの中を通って [CpuSelfPlay.play] の外へ出る）。 */
internal class DuelAborted(val why: String) : CancellationException(why)

/** 対戦を打つ糸の組。頼んだ順に、空いた糸が打つ。 */
internal class GamePool(
    size: Int,
    private val library: Library,
    private val runner: DuelRunner,
    private val limits: GameLimits,
    private val clock: TrainingClock
) {
    inner class Task(val spec: GameSpec, val tag: Int) {
        @Volatile var startedAt = 0L
        @Volatile var running = false
        @Volatile var worker: Thread? = null
        val abort = AtomicBoolean(false)
        val outcome = AtomicReference<GameOutcome?>(null)
        val prompts = AtomicInteger(0)
        @Volatile var failure: Throwable? = null

        /** 結果を1回だけ決める（あとから来た結果は捨てる）。 */
        fun complete(o: GameOutcome) {
            if (outcome.compareAndSet(null, o) && !closed.get()) done.add(this)
        }
    }

    /**
     * 終わった対戦（結果が決まった順）。受け取る側は待たずに取り出す（[next]）。コルーチンの Channel を時間切れ付きで
     * 待つと、時間切れと受け取りが重なったときに結果が1つ失われる（そうなると、その仕事が時間いっぱいまで終わらない）。
     */
    private val done = LinkedBlockingQueue<Task>()

    /** 終わった対戦を1つ取り出す。無ければ少し待って null（取り消しにはすぐ応じる）。 */
    suspend fun next(): Task? = done.poll() ?: run {
        kotlinx.coroutines.delay(POLL_MILLIS)
        done.poll()
    }

    private val queue = LinkedBlockingQueue<Task>()
    /** 打っている対戦。ほかの糸が出し入れするので、読むときは写してから（toList は数えてから読むので、途中で減ると落ちる）。 */
    private val running = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Task, Boolean>())
    private val closed = AtomicBoolean(false)
    val lost = AtomicInteger(0)
    private val threadNo = AtomicInteger(0)

    init {
        repeat(size) { spawn() }
    }

    private fun spawn() {
        val t = Thread({ loop() }, "cpu-training-" + threadNo.incrementAndGet())
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    private fun loop() {
        while (!closed.get()) {
            val task = try {
                queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            } catch (e: InterruptedException) {
                return
            }
            if (task.abort.get() || task.outcome.get() != null) continue
            task.worker = Thread.currentThread()
            task.startedAt = clock.nanos()
            task.running = true
            running += task
            val o = try {
                runner.play(library, task.spec) { guard(task) }
            } catch (e: DuelAborted) {
                if (task.abort.get()) null else GameOutcome.VOID
            } catch (e: Throwable) {
                // カードの組み合わせによるエンジンの例外も、スタックのあふれも、その局を無効にするだけ。
                task.failure = e
                GameOutcome.VOID
            } finally {
                task.running = false
                running -= task
            }
            if (o != null) task.complete(o)
            // 見捨てられた糸は、ここで抜ける（代わりの糸がもう動いている）。
            if (task.worker !== Thread.currentThread()) return
        }
    }

    private fun guard(task: Task) {
        if (task.abort.get() || closed.get()) throw DuelAborted("stop")
        if (task.prompts.incrementAndGet() > limits.maxPrompts) throw DuelAborted("prompts")
        if (clock.nanos() - task.startedAt > limits.maxNanos) throw DuelAborted("time")
    }

    fun submit(spec: GameSpec, tag: Int): Task = Task(spec, tag).also { queue.add(it) }

    /**
     * 見張り：上限の時間を大きく過ぎても見張りに来ない対戦を無効にして、その糸を見捨て、代わりの糸を作る。
     * 見捨てた糸の数が上限を超えたら false。
     */
    fun watch(): Boolean {
        val now = clock.nanos()
        for (t in ArrayList(running)) {
            if (!t.running) continue
            if (now - t.startedAt > limits.maxNanos + limits.abandonAfterNanos) {
                t.abort.set(true)
                t.worker = null
                running -= t
                t.complete(GameOutcome.VOID)
                if (lost.incrementAndGet() > limits.maxLostWorkers) return false
                spawn()
            }
        }
        return true
    }

    /** まだ始まっていない対戦を取り下げ、打っている対戦に打ち切りを伝える（待たない）。 */
    fun abortAll() {
        val left = ArrayList<Task>()
        queue.drainTo(left)
        for (t in left) t.abort.set(true)
        for (t in ArrayList(running)) t.abort.set(true)
    }

    fun close() {
        abortAll()
        closed.set(true)
        done.clear()
    }

    private companion object {
        const val POLL_MILLIS = 15L
    }
}

/**
 * 「CPUを鍛える」の1回。作ってから [start]（または [run]）で始め、[progress] を見る。[stop] で止める。1回しか動かない
 * （次の回は新しく作る：前の回の続きはファイルから読む）。
 *
 *   val session = CpuTrainingSession(library, store, TrainingRequest.ofMinutes(15))
 *   session.start(holderScope)            // 画面の回転より長く生きるスコープ
 *   session.progress.collect { ... }      // 段階・局の数・残り時間・王者が替わったか
 *   session.stop()                        // いつでも。ここまでの王者は残る
 */
class CpuTrainingSession internal constructor(
    private val library: Library,
    private val store: CpuTrainingStore,
    val request: TrainingRequest,
    /** 対戦を打つ糸の数。 */
    val workers: Int,
    private val settings: TrainingSettings,
    private val runner: DuelRunner,
    private val clock: TrainingClock,
    private val limits: GameLimits,
    /** 端末の時計（記録の時刻。ミリ秒）。 */
    private val wallClock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(library: Library, store: CpuTrainingStore, request: TrainingRequest) :
        this(library, store, request, defaultWorkers(), TrainingSettings.PRODUCT, SELF_PLAY_RUNNER, TrainingClock.SYSTEM, GameLimits())

    private val state = MutableStateFlow(TrainingProgress(budgetMillis = request.budgetMillis, leftMillis = request.budgetMillis, workers = workers))

    /** 進み具合。 */
    val progress: StateFlow<TrainingProgress> = state

    /** 思わぬ不具合で止まったときの例外（テストと開発者向け）。 */
    @Volatile
    internal var failure: Throwable? = null
        private set

    private val stopRequested = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    /** 止める（すぐに戻る。打っている対戦は待たない）。ここまでの王者と途中の値は残る。 */
    fun stop() {
        stopRequested.set(true)
    }

    /** [scope] の中で始める（画面の外の糸で）。 */
    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) { run() }

    // ---- この回の数 ---------------------------------------------------------------------------------------------

    private var t0 = 0L
    private var trainingGames = 0
    private var checkGames = 0
    private var voidGames = 0
    private var rounds = 0
    private var accepted = 0
    private var checkTally = CheckTally()
    /** この回の確かめを記録に数えた（勝ち・負けを進み具合に出してよい）。 */
    private var checkCounted = false
    private var baseTotals = TrainingTotals()
    private var generation = 0L
    private var trainingNanos = 0L
    private var lastSave = 0L

    private fun elapsed(): Long = (clock.nanos() - t0) / 1_000_000

    private fun publish(phase: TrainingPhase? = null, change: (TrainingProgress) -> TrainingProgress = { it }) {
        val e = elapsed()
        state.value = change(state.value).copy(
            phase = phase ?: state.value.phase,
            elapsedMillis = e,
            leftMillis = (request.budgetMillis - e).coerceAtLeast(0),
            games = trainingGames + checkGames,
            trainingGames = trainingGames,
            checkGames = checkGames,
            voidGames = voidGames,
            totalGames = baseTotals.games + trainingGames,
            rounds = rounds,
            accepted = accepted,
            championChanged = accepted > 0,
            checkGroups = checkTally.groups,
            // 途中の勝ち負けは出さない（数えたあとだけ）。
            checkWins = if (checkCounted) checkTally.wins else 0,
            checkLosses = if (checkCounted) checkTally.losses else 0
        )
    }

    /**
     * 鍛える（終わるまで戻らない）。終わった進み具合を返す。2回目からは何もせず、いまの進み具合を返す。
     * 呼んだコルーチンを取り消すと、止めたのと同じ（ここまでを保存して STOPPED）。
     */
    suspend fun run(): TrainingProgress = withContext(Dispatchers.Default) {
        if (!started.compareAndSet(false, true)) return@withContext state.value
        t0 = clock.nanos()
        if (!store.tryBeginSession()) {
            publish(TrainingPhase.FAILED) { it.copy(reason = TrainingTexts.BUSY) }
            return@withContext state.value
        }
        var pool: GamePool? = null
        var core: TrainingCore? = null
        try {
            val decks = library.duelReadyDecks()
            if (decks.isEmpty()) {
                publish(TrainingPhase.FAILED) { it.copy(reason = TrainingTexts.noDeck(library)) }
                return@withContext state.value
            }
            generation = store.generation
            val loaded = store.load()
            if (loaded is TrainingLoad.Refused) {
                publish(TrainingPhase.FAILED) { it.copy(reason = loaded.reason) }
                return@withContext state.value
            }
            val file = (loaded as TrainingLoad.Ok).file
            baseTotals = file.totals
            val c = TrainingCore(library, decks, file.trainer, settings)
            core = c
            publish(TrainingPhase.PREPARING) {
                it.copy(resume = c.resume, reason = if (decks.size == 1) TrainingTexts.ONE_DECK else null)
            }
            save(c, final = false, force = true)
            pool = GamePool(workers, library, runner, limits, clock)

            val budget = request.budgetMillis * 1_000_000L
            val checkWanted = request.check
            val trainEnd = t0 + if (checkWanted) (budget * (1 - CHECK_SHARE)).toLong() else budget
            val end = t0 + budget
            publish(TrainingPhase.TRAINING)
            var outcome = train(c, pool, trainEnd)
            if (outcome == Stop.DONE) {
                val champion = c.champion
                val prior = priorTally(store.load(), champion)
                // 確かめが要らない：何も学んでいない・同じ深さの池が十分・組は足りているのに1局も決着しない（比べようがない）。
                val needCheck = checkWanted && !champion.isEmpty && (prior?.groups ?: 0) < MAX_POOLED_GROUPS &&
                    prior?.noneDecided != true
                outcome = if (needCheck) {
                    publish(TrainingPhase.CHECKING)
                    check(c, pool, end, champion)
                } else if (request.maxTrainingGames == null) {
                    // 確かめが要らない（何も学んでいない・確かめが十分）：残りの時間も鍛える。
                    train(c, pool, end)
                } else Stop.DONE
            }
            when (outcome) {
                Stop.DONE -> finish(c, TrainingPhase.FINISHED, null)
                Stop.STOPPED -> finish(c, TrainingPhase.STOPPED,
                    if (state.value.phase == TrainingPhase.CHECKING) TrainingTexts.STOPPED_WHILE_CHECKING else TrainingTexts.STOPPED)
                Stop.VOIDS -> finish(c, TrainingPhase.FAILED, TrainingTexts.tooManyVoids(trainingGames + checkGames, voidGames))
                Stop.LOST -> finish(c, TrainingPhase.FAILED, TrainingTexts.WORKERS_LOST)
            }
        } catch (e: TrainingStoreForgotten) {
            publish(TrainingPhase.STOPPED) { it.copy(reason = TrainingTexts.FORGOTTEN) }
        } catch (e: CancellationException) {
            pool?.abortAll()
            withContext(NonCancellable) {
                val why = if (state.value.phase == TrainingPhase.CHECKING) TrainingTexts.STOPPED_WHILE_CHECKING else TrainingTexts.STOPPED
                runCatching { core?.let { finish(it, TrainingPhase.STOPPED, why) } }
            }
            throw e
        } catch (e: Throwable) {
            failure = e
            pool?.abortAll()
            runCatching { core?.let { save(it, final = true, force = true) } }
            publish(TrainingPhase.FAILED) { it.copy(reason = if (e is java.io.IOException) TrainingTexts.SAVE_FAILED else TrainingTexts.BUG) }
        } finally {
            pool?.close()
            store.endSession()
        }
        state.value
    }

    private enum class Stop { DONE, STOPPED, VOIDS, LOST }

    /** 止めるか（[stop] が呼ばれた、または「忘れる」でファイルが消された）。 */
    private fun shouldStop(): Boolean = stopRequested.get() || store.generation != generation

    private fun tooManyVoids(): Boolean {
        val played = trainingGames + checkGames
        return voidGames >= VOID_MIN && voidGames.toDouble() / played >= VOID_SHARE
    }

    /** 鍛える（[until] まで、止められるまで、または局の上限まで）。 */
    private suspend fun train(core: TrainingCore, pool: GamePool, until: Long): Stop {
        val started = clock.nanos()
        try {
            while (true) {
                if (shouldStop()) return Stop.STOPPED
                if (clock.nanos() >= until) return Stop.DONE
                request.maxTrainingGames?.let { if (trainingGames >= it) return Stop.DONE }
                val work = core.next()
                val (results, why) = runAll(pool, work.games, until)
                when (work) {
                    is TrainingCore.Work.Spsa -> {
                        // SPSA の組は、全部そろったときだけ使う（そろわなければ捨てて、次の回に同じ種で打ち直す）。
                        if (results.all { it != null }) {
                            val r = results.map { it!! }
                            core.finishSpsa(work, r)
                            count(r)
                        }
                    }
                    is TrainingCore.Work.Gate -> {
                        // 王者の確かめは、先頭から続けて打ち終えた局までを残す。
                        val prefix = results.takeWhile { it != null }.map { it!! }
                        if (prefix.isNotEmpty()) {
                            val gatesBefore = core.snapshot.accepted + core.snapshot.rejected
                            val acceptedBefore = core.snapshot.accepted
                            core.finishGate(work, prefix)
                            count(prefix)
                            rounds += core.snapshot.accepted + core.snapshot.rejected - gatesBefore
                            accepted += core.snapshot.accepted - acceptedBefore
                        }
                    }
                }
                publish()
                save(core, final = false, force = false)
                if (why != null) return why
                if (tooManyVoids()) return Stop.VOIDS
            }
        } finally {
            trainingNanos += clock.nanos() - started
        }
    }

    private fun count(r: List<GameOutcome>) {
        trainingGames += r.size
        voidGames += r.count { it == GameOutcome.VOID }
    }

    /**
     * [games] を全部打つ（[until] まで、止められるまで）。結果は頼んだ順（打ち終えなかった局は null）と、途中でやめた理由
     * （最後まで打てたなら null。時間切れは [Stop.DONE]）。
     */
    private suspend fun runAll(pool: GamePool, games: List<GameSpec>, until: Long): Pair<List<GameOutcome?>, Stop?> {
        val out = arrayOfNulls<GameOutcome>(games.size)
        val tasks = games.mapIndexed { i, g -> pool.submit(g, i) }
        var left = games.size
        var why: Stop? = null
        while (left > 0) {
            val t = pool.next()
            if (t != null && t.tag < out.size && tasks[t.tag] === t) {
                out[t.tag] = t.outcome.get()
                left--
            }
            if (left == 0) break
            if (!pool.watch()) { why = Stop.LOST; break }
            if (shouldStop()) { why = Stop.STOPPED; break }
            if (clock.nanos() >= until) { why = Stop.DONE; break }
            publish()
        }
        if (why != null) pool.abortAll()
        return out.toList() to why
    }

    /**
     * 確かめ（[until] まで、止められるまで）。組は番号の順に、そろった組だけを数える。
     * 記録に数えて判定するのは、時間いっぱい（テストでは組の上限）まで打って終わった確かめだけ。止めた・無効が多すぎた・
     * 取り消された確かめは捨てる（判定もせず、池にも足さない。打ち始めた組の種は使ったものとして、二度は使わない）。
     */
    private suspend fun check(core: TrainingCore, pool: GamePool, until: Long, champion: TrainedModel): Stop {
        // 両方の席に、確かめる読み（プレイヤーの設定の段の組み立て）を載せる。製品の決まりは、打ち方（[SELF_PLAY_RUNNER]）が載せる。
        // 深く読まない読みなら、学ぶ前の CPU は [CpuTuning.NEUTRAL] そのもの（いままでと同じ）。
        val reading = request.checkReading
        val trained = reading.applyTo(champion.tuningFor(library).first)
        val untrained = reading.applyTo(CpuTuning.NEUTRAL)
        val firstGroup = store.load().let { (it as? TrainingLoad.Ok)?.file?.nextCheckGroup } ?: 0L
        var submitted = 0
        var recorded = false
        try {
            val why = checkGroups(core, pool, until, trained, untrained, firstGroup) { submitted = it }
            pool.abortAll()
            recorded = true
            if (submitted > 0) recordCheck(core, champion, firstGroup + submitted, judge = why == Stop.DONE)
            return why
        } finally {
            // 取り消された（持ち主のスコープが止まった）：数えずに、使った種だけを残す。
            if (!recorded && submitted > 0) {
                runCatching { recordCheck(core, champion, firstGroup + submitted, judge = false) }
            }
        }
    }

    /** 確かめの組を打ち、そろった組を [checkTally] に数える。やめた理由を返す（時間・組の上限なら [Stop.DONE]）。 */
    private suspend fun checkGroups(
        core: TrainingCore, pool: GamePool, until: Long, trained: CpuTuning, untrained: CpuTuning, firstGroup: Long,
        onSubmitted: (Int) -> Unit
    ): Stop {
        val groups = ArrayDeque<Array<GameOutcome?>>()
        val byTask = HashMap<GamePool.Task, Pair<Array<GameOutcome?>, Int>>()
        var submitted = 0
        var why: Stop? = null
        val maxGroups = request.maxCheckGroups ?: Int.MAX_VALUE
        val ahead = workers * 2 + TrainingStats.GROUP_GAMES
        fun queued() = byTask.size
        while (true) {
            while (why == null && submitted < maxGroups && queued() < ahead && !shouldStop() && clock.nanos() < until) {
                val specs = core.checkGroup(firstGroup + submitted, trained, untrained)
                val slot = arrayOfNulls<GameOutcome>(specs.size)
                groups.addLast(slot)
                for ((i, s) in specs.withIndex()) byTask[pool.submit(s, i)] = slot to i
                submitted++
                onSubmitted(submitted)
            }
            // 先頭からそろった組を数える。
            while (groups.isNotEmpty() && groups.first().all { it != null }) {
                val g = groups.removeFirst()
                checkGames += g.size
                val v = g.count { it == GameOutcome.VOID }
                voidGames += v
                checkTally = if (v > 0) checkTally.plusVoidGroup() else {
                    var w = 0
                    var n = 0
                    for ((i, o) in g.withIndex()) {
                        // 組の中の局 i：枠 i/4、鍛えた CPU の席 (i/2)%2（[TrainingCore.checkGroup] の並び）。
                        val seat = (i / 2) % 2
                        val p = o!!.pointFor(seat)!!
                        if (p != 0.5) { n++; if (p == 1.0) w++ }
                    }
                    checkTally.plusGroup(w, n, g.size)
                }
                publish()
                if (tooManyVoids()) { why = Stop.VOIDS }
            }
            if (why != null) break
            if (groups.isEmpty() && (submitted >= maxGroups || clock.nanos() >= until)) { why = Stop.DONE; break }
            if (shouldStop()) { why = Stop.STOPPED; break }
            if (clock.nanos() >= until) { why = Stop.DONE; break }
            val t = pool.next()
            if (t != null) {
                byTask.remove(t)?.let { (slot, i) -> slot[i] = t.outcome.get() }
            } else {
                if (!pool.watch()) { why = Stop.LOST; break }
                publish()
            }
        }
        return why ?: Stop.DONE
    }

    /**
     * この回の確かめを記録する。[judge] なら、同じ CPU・同じ深さのこれまでの確かめ（池）に足し、組が足りていればファイルの通しの
     * 番号で判定し、対戦で使う CPU を決めて保存する。[judge] でなければ（途中で止めた確かめ）、数えずに捨て、使った種
     * （[nextGroup] まで）だけを残す：使う CPU も、池も、判定の数も変えない。
     */
    private fun recordCheck(core: TrainingCore, champion: TrainedModel, nextGroup: Long, judge: Boolean) {
        val depthName = request.checkReading.name
        val now = wallClock()
        val r = store.update(generation) { f ->
            val used = f.copy(nextCheckGroup = maxOf(f.nextCheckGroup, nextGroup), trainer = core.snapshot, totals = totals(f, final = false))
            // 止めた確かめは捨てる。数えられる組が1つも無かった（無効の局を含む組だけ）ときも、池も判定も変えない。
            if (!judge) used else used.withCheck(champion, depthName, checkTally, now)
        }
        if (judge && r is TrainingLoad.Ok) {
            checkCounted = true
            publish { it.copy(result = r.file.checkedOf(champion)) }
        }
        lastSave = clock.nanos()
    }

    private fun totals(f: CpuTrainingFile, final: Boolean): TrainingTotals {
        val now = wallClock()
        val minutes = trainingNanos / 60e9
        val speed = if (minutes >= 0.5) trainingGames / minutes else baseTotals.gamesPerMinute
        return TrainingTotals(
            games = baseTotals.games + trainingGames,
            checkGames = baseTotals.checkGames + checkGames,
            voidGames = baseTotals.voidGames + voidGames,
            sessions = baseTotals.sessions + 1,
            firstAt = if (baseTotals.firstAt == 0L) now else baseTotals.firstAt,
            lastAt = now,
            gamesPerMinute = if (speed.isFinite()) speed else 0.0,
            workers = if (minutes >= 0.5) workers else baseTotals.workers
        )
    }

    private fun save(core: TrainingCore, final: Boolean, force: Boolean) {
        val now = clock.nanos()
        if (!force && now - lastSave < SAVE_EVERY_NANOS) return
        store.update(generation) { f -> f.copy(trainer = core.snapshot, totals = totals(f, final)) }
        lastSave = now
    }

    private suspend fun finish(core: TrainingCore, phase: TrainingPhase, reason: String?) {
        save(core, final = true, force = true)
        if (state.value.result == null) {
            val f = (store.load() as? TrainingLoad.Ok)?.file
            val champion = core.champion
            val result = f?.let { listOfNotNull(it.play, it.candidate).firstOrNull { c -> c.model.key == champion.key } }
            publish { it.copy(result = result) }
        }
        publish(phase) { it.copy(reason = reason ?: it.reason?.takeIf { r -> r == TrainingTexts.ONE_DECK }) }
    }

    /** 王者の、確かめる読みの池（無ければ null）。 */
    private fun priorTally(load: TrainingLoad, champion: TrainedModel): CheckTally? =
        (load as? TrainingLoad.Ok)?.file?.poolOf(champion, request.checkReading.name)

    companion object {
        /** 時間のうち、最後の確かめに取っておく割合。 */
        const val CHECK_SHARE = 0.3

        /** 同じ CPU の確かめをこれだけの組（4,000 局）足したら、それより先は確かめず、鍛えるのに使う（幅は ±1 ポイントほど）。 */
        const val MAX_POOLED_GROUPS = 250

        /** 無効の局がこの数以上、かつこの割合以上になったらやめる。 */
        const val VOID_MIN = 10
        const val VOID_SHARE = 0.2

        private const val SAVE_EVERY_NANOS = 3_000_000_000L

        /** 対戦を打つ糸の数：芯の数 − 1（多くて 3、少なくて 1）。 */
        fun defaultWorkers(cores: Int = Runtime.getRuntime().availableProcessors()): Int = (cores - 1).coerceIn(1, 3)
    }
}
