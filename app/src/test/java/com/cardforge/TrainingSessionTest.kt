package com.cardforge

import com.cardforge.data.duelReadyDecks
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.GameSpec
import com.cardforge.learn.SELF_PLAY_RUNNER
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.TrainerSnapshot
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingLoad
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingProgress
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.TrainingTexts
import com.cardforge.learn.tuned
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch

/**
 * 「CPUを鍛える」の1回（[CpuTrainingSession]）：使えるデッキが無いときの断り、止めても王者が残ること、何回に分けても1回で
 * 鍛えても同じこと、人手が1人でも3人でも同じこと、確かめの3つの判定と既定の「使う」、無効の局・終わらない対戦・
 * 壊れたカードのライブラリで止まらないこと、止めるとすぐ戻ること。
 */
class TrainingSessionTest {

    private val starter by lazy { LearnLibraries.byName("starter") }

    /** 小さな鍛え方（テストが数秒で、王者の確かめとリーグまで通るように）。 */
    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("cpu-training").toFile().also { it.deleteOnExit() }

    private fun library(): Library = starter.library.copy(decks = starter.trainDecks)

    private fun session(
        lib: Library,
        store: CpuTrainingStore,
        games: Int? = null,
        workers: Int = 1,
        budgetMillis: Long = 600_000,
        check: Boolean = false,
        checkGroups: Int? = null,
        runner: DuelRunner = SELF_PLAY_RUNNER,
        limits: GameLimits = GameLimits(),
        settings: TrainingSettings = small,
        depth: CpuDepth = CpuDepth.OFF
    ) = CpuTrainingSession(
        lib, store, TrainingRequest(budgetMillis, depth, games, checkGroups, check), workers, settings, runner,
        TrainingClock.SYSTEM, limits
    )

    private fun trainer(store: CpuTrainingStore): TrainerSnapshot = (store.load() as TrainingLoad.Ok).file.trainer!!

    private fun sameState(a: TrainerSnapshot, b: TrainerSnapshot) {
        assertEquals(a.games, b.games)
        assertEquals(a.iteration, b.iteration)
        assertEquals(a.current, b.current)
        assertEquals(a.champion, b.champion)
        assertEquals(a.league, b.league)
        assertEquals(a.gate, b.gate)
        assertEquals(a.accepted, b.accepted)
        assertEquals(a.rejected, b.rejected)
    }

    /**
     * 鍛える対戦の打ち方（[SELF_PLAY_RUNNER]）は、両方の席に製品の決まり（[CpuProduct]）を載せる：製品の決まりを載せた CPU どうしの
     * 同じ対戦と、問い合わせとターンの数（見張りの呼ばれる数）が同じで、載せない CPU どうしとは違う局がある。
     */
    @Test
    fun `the self-play games are played by two product cpus`() {
        val lib = DeepLibraries.byName("removal")
        val (a, b) = lib.trainDecks[0] to lib.trainDecks[1]
        fun calls(play: (() -> Unit) -> Unit): Int { var n = 0; play { n++ }; return n }
        var differs = 0
        for (g in 0 until 6) {
            val spec = GameSpec(a, b, 9_710_001L + g, g % 2, SelfPlayDuel.DEFAULT_MAX_TURNS, CpuTuning.NEUTRAL, CpuTuning.NEUTRAL)
            fun direct(t: CpuTuning) = calls { guard ->
                CpuSelfPlay.play(SelfPlayDuel(lib.library, a, b, spec.seed, spec.first, spec.maxTurns), CpuSelfPlay.tuned(t), CpuSelfPlay.tuned(t), null, guard)
            }
            val runner = calls { guard -> SELF_PLAY_RUNNER.play(lib.library, spec, guard) }
            assertEquals("game $g", direct(CpuProduct.compose(CpuTuning.NEUTRAL)), runner)
            if (runner != direct(CpuTuning.NEUTRAL)) differs++
        }
        assertTrue("the product's rules changed no game", differs > 0)
    }

    @Test
    fun `with no usable deck the session refuses with a reason`() {
        val noDecks = starter.library.copy(decks = emptyList())
        val tiny = starter.library.copy(decks = listOf(Deck("d3", "3枚", starter.trainDecks[0].cardIds.take(3))))
        for (lib in listOf(noDecks, tiny)) {
            val store = CpuTrainingStore(dir())
            assertNotNull(CpuTraining.refusal(lib))
            val p = runBlocking { session(lib, store).run() }
            assertEquals(TrainingPhase.FAILED, p.phase)
            assertTrue(p.reason!!, p.reason!!.startsWith("鍛えるには、デュエルに使えるデッキが1つ以上要ります。"))
            assertFalse(store.file.exists())
        }
        // デッキが1つなら、同じデッキどうしで鍛える（断らない）。
        val one = starter.library.copy(decks = listOf(starter.trainDecks[0]))
        assertNull(CpuTraining.refusal(one))
        val p = runBlocking { session(one, CpuTrainingStore(dir()), games = 4).run() }
        assertEquals(TrainingPhase.FINISHED, p.phase)
        assertEquals(TrainingTexts.ONE_DECK, p.reason)
    }

    @Test
    fun `three short sessions train the same model as one long one`() {
        val lib = library()
        val split = CpuTrainingStore(dir())
        repeat(3) {
            val p = runBlocking { session(lib, split, games = 24, workers = 3).run() }
            assertEquals(TrainingPhase.FINISHED, p.phase)
        }
        val a = trainer(split)
        val whole = CpuTrainingStore(dir())
        runBlocking { session(lib, whole, games = a.games, workers = 3).run() }
        val b = trainer(whole)
        println("split ${a.games} games, iteration ${a.iteration}, accepted ${a.accepted}, rejected ${a.rejected}, league ${a.league.size}")
        assertTrue("the gates must have run", a.accepted + a.rejected > 0)
        assertTrue("SPSA must have moved", a.current.any { it != 0.0 })
        sameState(a, b)
        val f = (split.load() as TrainingLoad.Ok).file
        assertEquals(3, f.totals.sessions)
        assertEquals(a.games, f.totals.games)
    }

    @Test
    fun `stopping keeps the best so far and the next session goes on from there`() {
        val lib = library()
        val whole = CpuTrainingStore(dir())
        runBlocking { session(lib, whole, games = 60, workers = 2).run() }
        val b = trainer(whole)

        val cut = CpuTrainingStore(dir())
        val s1 = session(lib, cut, games = 60, workers = 2)
        val p1 = runBlocking {
            val job = s1.start(CoroutineScope(Dispatchers.Default))
            s1.progress.first { it.trainingGames >= 14 || it.finished }
            s1.stop()
            job.join()
            s1.progress.value
        }
        assertEquals(TrainingPhase.STOPPED, p1.phase)
        assertEquals(TrainingTexts.STOPPED, p1.reason)
        val a1 = trainer(cut)
        assertEquals(p1.trainingGames, a1.games)
        assertTrue(a1.games in 1 until b.games)
        // 止めたときの王者がファイルにある（対戦で使うのは、確かめの済んだ CPU だけ）。
        val p2 = runBlocking { session(lib, cut, games = b.games - a1.games, workers = 2).run() }
        assertEquals(TrainingPhase.FINISHED, p2.phase)
        sameState(b, trainer(cut))
    }

    @Test
    fun `one worker and three workers train the same model`() {
        val lib = library()
        val one = CpuTrainingStore(dir())
        val three = CpuTrainingStore(dir())
        runBlocking { session(lib, one, games = 40, workers = 1).run() }
        runBlocking { session(lib, three, games = 40, workers = 3).run() }
        sameState(trainer(one), trainer(three))
    }

    /** 種と席の CPU だけで決まる、すぐ終わる対戦（待ち時間はでたらめ：終わる順が入れ替わる）。 */
    private val shuffledRunner = DuelRunner { _, spec, guard ->
        guard()
        Thread.sleep((spec.seed % 3))
        val h = (spec.seed * 31 + spec.seat0.hashCode() * 7 + spec.seat1.hashCode()) and 0xffff
        when (h % 5) { 0L, 1L -> GameOutcome.SEAT0; 2L, 3L -> GameOutcome.SEAT1; else -> GameOutcome.UNDECIDED }
    }

    @Test
    fun `results are added in game order whatever order they finish in`() {
        val lib = library()
        val settings = small.copy(batchPairs = 6, gateGames = 8)
        val states = listOf(1, 2, 3, 3).map { w ->
            val store = CpuTrainingStore(dir())
            val t = System.nanoTime()
            val ses = session(lib, store, games = 1_500, workers = w, runner = shuffledRunner, settings = settings)
            val p = runBlocking { ses.run() }
            ses.failure?.printStackTrace()
            val ms = (System.nanoTime() - t) / 1_000_000
            // 結果が1つでも失われると、その仕事は時間いっぱい（10 分）まで終わらない。
            assertTrue("$w workers: $ms ms", ms < 30_000)
            assertEquals("$w workers: ${p.reason} void ${p.voidGames} games ${p.trainingGames}", TrainingPhase.FINISHED, p.phase)
            trainer(store)
        }
        assertTrue(states[0].accepted + states[0].rejected > 3)
        for (s in states.drop(1)) sameState(states[0], s)
    }

    /** 鍛えた CPU（カードの値を持つ席）がいつも勝つ・いつも負ける・五分の、作った対戦。 */
    private fun rigged(trainedWins: Boolean?) = DuelRunner { _, spec, guard ->
        guard()
        val trainedSeat = if (spec.seat0.cards.isNotEmpty()) 0 else if (spec.seat1.cards.isNotEmpty()) 1 else -1
        when {
            trainedSeat < 0 -> GameOutcome.UNDECIDED
            trainedWins == null -> if (spec.first == 0) GameOutcome.SEAT0 else GameOutcome.SEAT1
            trainedWins -> if (trainedSeat == 0) GameOutcome.SEAT0 else GameOutcome.SEAT1
            else -> if (trainedSeat == 0) GameOutcome.SEAT1 else GameOutcome.SEAT0
        }
    }

    /** 王者が学んだ値を持つファイル（確かめだけを試すため）。 */
    private fun storeWithChampion(lib: Library): CpuTrainingStore {
        val store = CpuTrainingStore(dir())
        val core = TrainingCore(lib, lib.decks, null, small)
        val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 else 0.0 }
        store.update { CpuTrainingFile(trainer = core.snapshot.copy(current = x, champion = x, games = 100)) }
        return store
    }

    @Test
    fun `the check records the three verdicts and only a stronger one is used by default`() {
        val lib = library()
        val cases = listOf(true to CheckVerdict.STRONGER, false to CheckVerdict.WEAKER, null to CheckVerdict.NO_DIFFERENCE)
        for ((wins, verdict) in cases) {
            val store = storeWithChampion(lib)
            val p = runBlocking { session(lib, store, games = 0, workers = 3, check = true, checkGroups = 12, runner = rigged(wins)).run() }
            assertEquals(TrainingPhase.FINISHED, p.phase)
            assertEquals(12, p.checkGroups)
            val f = (store.load() as TrainingLoad.Ok).file
            val play = f.play!!
            assertEquals("$wins", verdict, play.verdict)
            assertEquals(12, play.tally.groups)
            assertEquals(12L, f.nextCheckGroup)
            assertEquals(verdict, p.result?.verdict)
            val t = CpuTraining.tuningFor(lib, store)
            if (verdict == CheckVerdict.STRONGER) assertNotNull(t) else assertNull(t)
            val s = CpuTraining.summary(lib, store)
            assertEquals(verdict == CheckVerdict.STRONGER, s.inUse)
            assertNotNull(s.recordLine)
            println("$verdict: ${s.lines}")
        }
        // 確かめは回をまたいで足す（同じ王者・新しい種）。
        val store = storeWithChampion(lib)
        repeat(2) { runBlocking { session(lib, store, games = 0, workers = 2, check = true, checkGroups = 5, runner = rigged(true)).run() } }
        val f = (store.load() as TrainingLoad.Ok).file
        assertEquals(10, f.play!!.tally.groups)
        assertEquals(10L, f.nextCheckGroup)
        assertEquals(1, f.play!!.tally.looks)
        assertEquals(CheckVerdict.STRONGER, f.play!!.verdict)
    }

    @Test
    fun `a stronger model in use is kept when a newer champion is not yet shown stronger`() {
        val lib = library()
        val store = storeWithChampion(lib)
        runBlocking { session(lib, store, games = 0, check = true, checkGroups = 10, runner = rigged(true)).run() }
        val first = (store.load() as TrainingLoad.Ok).file.play!!
        assertEquals(CheckVerdict.STRONGER, first.verdict)
        // 王者を替え、確かめで負ける。
        store.update { f ->
            val t = f.trainer!!
            val y = t.champion.map { if (it != 0.0) -0.5 else 0.0 }
            f.copy(trainer = t.copy(champion = y, current = y))
        }
        runBlocking { session(lib, store, games = 0, check = true, checkGroups = 10, runner = rigged(false)).run() }
        val f = (store.load() as TrainingLoad.Ok).file
        assertEquals(first.model.key, f.play!!.model.key)
        assertEquals(CheckVerdict.WEAKER, f.candidate!!.verdict)
        assertNotNull(CpuTraining.tuningFor(lib, store))
        assertNotNull(CpuTraining.summary(lib, store).candidate)
    }

    @Test
    fun `games that throw are void and too many end the session with a reason`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val throwing = DuelRunner { _, _, guard -> guard(); throw IllegalStateException("broken card") }
        val p = runBlocking { withTimeout(20_000) { session(lib, store, workers = 3, runner = throwing).run() } }
        assertEquals(TrainingPhase.FAILED, p.phase)
        assertTrue(p.reason!!, p.reason!!.contains("最後まで進まない対戦が多すぎました"))
        assertTrue(p.voidGames >= CpuTrainingSession.VOID_MIN)
        // 王者は変わらず、ファイルは読める。
        assertTrue(trainer(store).champion.all { it == 0.0 })
    }

    @Test
    fun `a game that never ends is cut by its limits`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        // 見張りには来るが、終わらない対戦（エンジンが同じことを繰り返す）。
        val endless = DuelRunner { _, _, guard -> while (true) { guard(); Thread.sleep(1) } ; @Suppress("UNREACHABLE_CODE") GameOutcome.VOID }
        val limits = GameLimits(maxNanos = 150_000_000L, abandonAfterNanos = 200_000_000L)
        val t = System.nanoTime()
        val p = runBlocking { withTimeout(30_000) { session(lib, store, workers = 3, runner = endless, limits = limits).run() } }
        assertEquals(TrainingPhase.FAILED, p.phase)
        assertTrue(p.reason!!.contains("最後まで進まない対戦が多すぎました"))
        println("endless games: ${(System.nanoTime() - t) / 1_000_000} ms to give up")
    }

    @Test
    fun `a game that never comes back is abandoned and the session does not hang`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val release = CountDownLatch(1)
        // 見張りに一度も来ない対戦（エンジンの中で止まった）。
        val stuck = DuelRunner { _, _, _ -> release.await(); GameOutcome.VOID }
        val limits = GameLimits(maxNanos = 100_000_000L, abandonAfterNanos = 100_000_000L, maxLostWorkers = 2)
        try {
            val p = runBlocking { withTimeout(30_000) { session(lib, store, workers = 1, runner = stuck, limits = limits).run() } }
            assertEquals(TrainingPhase.FAILED, p.phase)
            assertEquals(TrainingTexts.WORKERS_LOST, p.reason)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `stopping returns at once even in the middle of a game`() {
        val lib = library()
        val release = CountDownLatch(1)
        val runners = listOf(
            "guarded" to DuelRunner { _, _, guard -> while (true) { guard(); Thread.sleep(2) }; @Suppress("UNREACHABLE_CODE") GameOutcome.VOID },
            "stuck" to DuelRunner { _, _, _ -> release.await(); GameOutcome.VOID }
        )
        try {
            for ((label, runner) in runners) {
                val store = CpuTrainingStore(dir())
                val s = session(lib, store, workers = 3, runner = runner)
                val p = runBlocking {
                    val job = s.start(CoroutineScope(Dispatchers.Default))
                    s.progress.first { it.phase == TrainingPhase.TRAINING }
                    delay(300)
                    val t = System.nanoTime()
                    s.stop()
                    job.join()
                    val ms = (System.nanoTime() - t) / 1_000_000
                    println("$label: stopped after $ms ms")
                    assertTrue("$label $ms ms", ms < 1_000)
                    s.progress.value
                }
                assertEquals(label, TrainingPhase.STOPPED, p.phase)
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `cancelling the holder's scope stops and saves`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val s = session(lib, store, workers = 2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        runBlocking {
            val job = s.start(scope)
            s.progress.first { it.trainingGames >= 8 }
            job.cancelAndJoin()
        }
        assertEquals(TrainingPhase.STOPPED, s.progress.value.phase)
        assertTrue(trainer(store).games >= 8)
    }

    @Test
    fun `the time box is kept`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val t = System.nanoTime()
        val p = runBlocking { session(lib, store, workers = 2, budgetMillis = 4_000, check = true, settings = TrainingSettings.PRODUCT).run() }
        val ms = (System.nanoTime() - t) / 1_000_000
        println("4 s box: $ms ms, ${p.trainingGames} training games, ${p.checkGames} check games, phase ${p.phase}")
        assertEquals(TrainingPhase.FINISHED, p.phase)
        assertTrue("$ms", ms in 3_900..5_500)
        assertEquals(0, p.leftMillis)
        // 4 秒で1局も終わらないほど機械が混んでいるときは、「少しは学んだ」は確かめられない（落第ではなく、見送りにする）。
        // 時間の枠そのもの（上の3つ）は、混んでいても確かめる。
        org.junit.Assume.assumeTrue("no game finished inside the 4 s box on this machine", p.trainingGames > 0)
    }

    @Test
    fun `forgetting during a session stops it and nothing comes back`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val s = session(lib, store, workers = 2)
        val p = runBlocking {
            val job = s.start(CoroutineScope(Dispatchers.Default))
            s.progress.first { it.trainingGames >= 4 }
            CpuTraining.forget(store)
            job.join()
            s.progress.value
        }
        assertEquals(TrainingPhase.STOPPED, p.phase)
        assertEquals(TrainingTexts.FORGOTTEN, p.reason)
        assertFalse(store.file.exists())
    }

    @Test
    fun `a second session on the same file is turned away`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val release = CountDownLatch(1)
        val waiting = DuelRunner { _, _, guard -> release.await(); guard(); GameOutcome.UNDECIDED }
        val s1 = session(lib, store, runner = waiting)
        try {
            runBlocking {
                val job = s1.start(CoroutineScope(Dispatchers.Default))
                s1.progress.first { it.phase == TrainingPhase.TRAINING }
                val p2 = session(lib, CpuTrainingStore(store.dir), games = 2).run()
                assertEquals(TrainingPhase.FAILED, p2.phase)
                assertEquals(TrainingTexts.BUSY, p2.reason)
                s1.stop()
                release.countDown()
                job.join()
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a hostile library does not hang the session`() {
        val base = RgCardGen.base()
        val gen = RgCardGen(4_242, base.master, base.cards.filter { it.isToken }.map { it.id })
        var lib = base
        val made = ArrayList<com.cardforge.model.CardDef>()
        repeat(40) { val c = gen.card(lib); made += c; lib = lib.copy(cards = lib.cards + c) }
        val rng = kotlin.random.Random(9)
        val decks = List(3) { i ->
            val ids = ArrayList<String>()
            while (ids.size < 40) { val c = made[rng.nextInt(made.size)]; if (ids.count { it == c.id } < 3) ids += c.id }
            Deck("hostile-$i", "荒れたデッキ$i", ids)
        }
        lib = lib.copy(decks = decks)
        assertEquals("the hostile decks must pass the deck check", 3, lib.duelReadyDecks().size)
        val store = CpuTrainingStore(dir())
        val t = System.nanoTime()
        val p = runBlocking {
            withTimeout(60_000) { session(lib, store, workers = 3, budgetMillis = 12_000, check = true, settings = TrainingSettings.PRODUCT).run() }
        }
        val ms = (System.nanoTime() - t) / 1_000_000
        println("hostile: $ms ms, phase ${p.phase}, ${p.trainingGames} training, ${p.checkGames} check, ${p.voidGames} void, reason ${p.reason}")
        assertTrue(p.phase == TrainingPhase.FINISHED || (p.phase == TrainingPhase.FAILED && p.reason != null))
        assertTrue("$ms", ms < 16_000)
        assertTrue(store.load() is TrainingLoad.Ok)
    }

    @Test
    fun `the guard changes no game`() {
        val lib = starter
        for (g in 0 until 4) {
            val duel = SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g + 1) % 2], 812_001L + g, first = g % 2)
            val plain = CpuSelfPlay.play(duel)
            var calls = 0
            val watched = CpuSelfPlay.play(duel, guard = { calls++ })
            assertEquals(plain.digest, watched.digest)
            assertTrue(calls > 0)
        }
    }

    @Test
    fun `progress shows phase, games, time and the champion`() {
        val lib = library()
        val store = CpuTrainingStore(dir())
        val seen = java.util.concurrent.ConcurrentLinkedQueue<TrainingProgress>()
        val s = session(lib, store, games = 40, workers = 2)
        runBlocking {
            val job = s.start(CoroutineScope(Dispatchers.Default))
            val watch = launch(Dispatchers.Default) { s.progress.collect { seen += it } }
            job.join()
            delay(50)
            watch.cancel()
        }
        val last = s.progress.value
        assertEquals(TrainingPhase.FINISHED, last.phase)
        assertTrue(seen.any { it.phase == TrainingPhase.TRAINING })
        assertTrue(last.trainingGames >= 40)
        assertEquals(last.trainingGames, last.totalGames)
        assertEquals(last.championChanged, last.accepted > 0)
        assertTrue(last.rounds >= last.accepted)
        assertTrue(last.elapsedMillis > 0)
        assertTrue(seen.map { it.trainingGames }.zipWithNext().all { (a, b) -> b >= a })
    }

    @Suppress("unused")
    private val neutral = CpuTuning.NEUTRAL
}
