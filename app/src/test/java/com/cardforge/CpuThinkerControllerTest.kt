package com.cardforge

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.data.CpuReading
import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.applyTo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/**
 * 画面のデュエルの道（DuelController に別の糸で考える CPU を渡す：DuelScreen と同じ）と、考えの打ち切り（p）。
 *
 * - 別の糸で考える CPU が、コントローラの CPU の番を最後まで打つ。設定の「CPU の読み」のふつう・じっくり（[CpuReading.NORMAL]・
 *   [CpuReading.BATTLE]）を当てると、本当に読んで打つ（深く読まない「はやい」が外す局面で勝つ）。別の糸で考えても、呼んだ糸のまま
 *   考えても同じ手。
 * - 考えの途中の打ち切り：降参・コントローラを閉じる・CPU の番の仕事を止める。どれも、その後は盤面が変わらず（止めた考えは
 *   何も残さない）、スナップショットも残らない。止めたあと、同じ CPU で次の番を打てる。
 */
class CpuThinkerControllerTest {

    private class ThinkPool : AutoCloseable {
        private val made = AtomicReference<Thread?>()
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "cpu-thinker-test").also { it.isDaemon = true; made.set(it) }
        }
        val dispatched = AtomicInteger()
        val thread: Thread? get() = made.get()
        val thinker = CpuThinker.on(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatched.incrementAndGet()
                executor.execute(block)
            }
        })
        override fun close() {
            executor.shutdownNow()
        }
    }

    private val lib = DefaultData.seed()
    private var n = 0

    /** いま開いているスナップショットの数（考えがスナップショットを残していないかを見る）。 */
    @OptIn(androidx.compose.runtime.InternalComposeApi::class)
    private fun openSnapshots(): Int = Snapshot.openSnapshotCount()

    private fun controller(tuning: CpuTuning, thinker: CpuThinker): DuelController {
        val deck = lib.decks.first()
        return DuelController(
            lib, DuelConfig(deck.id, deck.id, "あなた", "CPU", versusAi = true, firstPlayer = 0),
            tuning = tuning, thinker = thinker
        ).also { it.aiPauseScale = 10_000f }
    }

    private fun monster(name: String, atk: Int, def: Int, owner: Int) =
        CardInstance("p-${n++}", CardDef(id = "p-def-${n++}", name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = def))
            .also { it.ownerIndex = owner }

    /**
     * CpuDepthTest の「2回の攻撃で勝つには、先に弱いほうで壁を倒す」を、コントローラの盤面に置く：相手（人）のライフ 1500、
     * 守備表示の壁（守備 1000）。CPU は攻撃力 1600 と 1100。いまの CPU は 1600 で壁を攻撃して勝ち切れず、BATTLE は勝つ。
     */
    private fun blocker(c: DuelController) {
        val s = c.state
        for (p in s.players) {
            p.hand.clear()
            for (i in p.monsterZones.indices) p.monsterZones[i] = null
            for (i in p.spellTrapZones.indices) p.spellTrapZones[i] = null
        }
        s.turnPlayerIndex = 1; s.turn = 4; s.phase = Phase.DRAW
        val you = s.players[0]
        val cpu = s.players[1]
        you.life = 1500
        fun put(owner: PlayerState, m: CardInstance, position: Position) {
            owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
            c.engine.applyPosition(m, position)
            m.summonedOnTurn = 2
        }
        put(you, monster("壁", 0, 1000, 0), Position.DEFENSE)
        put(cpu, monster("強い剣士", 1600, 1000, 1), Position.ATTACK)
        put(cpu, monster("弱い剣士", 1100, 1000, 1), Position.ATTACK)
    }

    /** CPU の番を打たせて、人の番に戻る（か決着がつく）まで進める。人への問い合わせには控えめに答える。 */
    private suspend fun cpuTurn(c: DuelController) {
        assertTrue(c.startAiTurn())
        var guard = 0
        while ((c.busy || (c.state.turnPlayerIndex == 1 && !c.state.finished)) && guard++ < 200_000) {
            settleModestly(c)
            yield()
        }
    }

    @Test
    fun `with the normal and the deep level the duel screen's cpu reads ahead, on its own thread and inline alike`() {
        ThinkPool().use { pool ->
            val logs = HashMap<String, List<String>>()
            for ((label, reading, thinker) in listOf(
                Triple("fast", CpuReading.FAST, CpuThinker.INLINE),
                Triple("normal-inline", CpuReading.NORMAL, CpuThinker.INLINE),
                Triple("normal-background", CpuReading.NORMAL, pool.thinker),
                Triple("deep-inline", CpuReading.BATTLE, CpuThinker.INLINE),
                Triple("deep-background", CpuReading.BATTLE, pool.thinker)
            )) {
                // 製品の決まりは載せない：このターンに勝てるかの確かめ（[CpuProduct.LETHAL]）も、この盤面の勝ちを見つける。ここで
                // 見るのは段の読みだけ。
                val c = controller(reading.applyTo(), thinker)
                blocker(c)
                val from = c.state.log.size
                runBlocking {
                    c.attach(this)
                    cpuTurn(c)
                    c.close()
                }
                val you = c.state.players[0]
                logs[label] = c.state.log.drop(from)
                if (reading == CpuReading.FAST) {
                    assertTrue("the cpu that does not read ahead was expected to miss the kill: LP ${you.life}\n${logs[label]}", you.life > 0)
                } else {
                    assertTrue("$label: the reading cpu was expected to win: LP ${you.life}\n${logs[label]}", you.life <= 0)
                    assertTrue(c.state.finished)
                }
            }
            assertEquals("the same moves on another thread (normal)", logs["normal-inline"], logs["normal-background"])
            assertEquals("the same moves on another thread (deep)", logs["deep-inline"], logs["deep-background"])
            assertTrue("no thought ran on the thinking thread", pool.dispatched.get() > 0)
        }
    }

    /** 盤面の全部（Compose の状態と、スナップショットの外の値）を1つの文にする。 */
    private fun fingerprint(s: GameState): String = buildString {
        for (p in s.players) {
            append("P${p.index} life=${p.life} ns=${p.normalSummonsUsed}/${p.normalSummonLimit}\n")
            append(" deck=${p.deck.map { it.uid }}\n hand=${p.hand.map { it.uid }}\n grave=${p.graveyard.map { it.uid }}\n")
            append(" banished=${p.banished.map { it.uid }}\n")
            append(" monsters=${p.monsterZones.map { it?.let { m -> "${m.uid}:${m.position}:${m.faceDown}:${m.atkMod}:${m.hasAttacked}" } }}\n")
            append(" st=${p.spellTrapZones.map { it?.let { c -> "${c.uid}:${c.faceDown}" } }}\n")
            append(" activations=${p.activationsThisTurn.size} restrictions=${p.restrictions.size}\n")
        }
        append("turn=${s.turn} player=${s.turnPlayerIndex} phase=${s.phase} finished=${s.finished} winner=${s.winnerIndex}\n")
        append("log=${s.log.size}/${s.logEntries.size} last=${s.log.lastOrNull()}\n")
        append("signals=${s.signalCount} queued=${s.signals.size}\n")
        append("activating=${s.activating.map { it.uid }} revealing=${s.revealing.map { it.uid }} events=${s.eventsThisTurn.size}\n")
        append("listener=${s.listener}\n")
    }

    /**
     * 考えの途中で止める仕掛け：[arm] のあと、考える糸で「もしも」が1つ終わったところで止まり（[entered]）、[release] まで待つ。
     * 考えを始める直前（デュエルを動かす糸）の盤面を [before] に残す。
     */
    private class MidThought {
        @Volatile var armed = false
        @Volatile var blocked = false
        @Volatile var before: String? = null
        @Volatile var openBefore = -1
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        /** 止めたあとに、考える糸で終わった「もしも」の数（打ち切りが効いていれば 0：次の「もしも」の入口で止まる）。 */
        val afterRelease = AtomicInteger()
    }

    private fun hook(m: MidThought, thinkingThread: () -> Thread?, print: (GameState) -> String) {
        CpuThought.onStart = { st ->
            if (m.armed && !m.blocked) {
                m.before = print(st)
                m.openBefore = openSnapshots()
            }
        }
        CpuSandbox.onWork = { _, _ ->
            if (Thread.currentThread() === thinkingThread()) {
                if (m.armed && !m.blocked) {
                    m.blocked = true
                    m.entered.countDown()
                    m.release.await(30, TimeUnit.SECONDS)
                } else if (m.blocked && m.armed) {
                    m.afterRelease.incrementAndGet()
                }
            }
        }
    }

    private fun unhook() {
        CpuThought.onStart = null
        CpuSandbox.onWork = null
    }

    /**
     * 人がターンを終え、CPU の番にする。CPU の手札は決まった2体（配り方で手札が変わると、試す手が無くて考えが始まらない
     * ことがある）。CPU はメインフェイズに、召喚を「もしも」で試す。
     */
    private suspend fun handToCpu(c: DuelController) {
        assertTrue(c.act { endTurnImmediately() })
        settleModestly(c)
        assertEquals(1, c.state.turnPlayerIndex)
        val cpu = c.state.players[1]
        cpu.hand.clear()
        cpu.hand += monster("決まった剣士", 1500, 1000, 1)
        cpu.hand += monster("決まった盾", 800, 1800, 1)
    }

    /** 考えが途中で止まるまで待つ（[seconds] 秒で諦めて失敗にする：待ち続けて組を止めない）。 */
    private suspend fun awaitBlocked(m: MidThought, seconds: Int = 20) {
        val until = System.nanoTime() + seconds * 1_000_000_000L
        while (m.entered.count > 0L) {
            check(System.nanoTime() < until) { "no thought ran on the thinking thread within $seconds s" }
            yield()
            Thread.sleep(1)
        }
    }

    @Test
    fun `conceding in the middle of a thought stops it and nothing changes the duel afterwards`() {
        val m = MidThought()
        ThinkPool().use { pool ->
            hook(m, { pool.thread }, ::fingerprint)
            try {
                val c = controller(CpuTuning.NEUTRAL, pool.thinker)
                runBlocking {
                    c.attach(this)
                    handToCpu(c)
                    m.armed = true
                    assertTrue(c.startAiTurn())
                    awaitBlocked(m)
                    assertTrue("the cpu is thinking", c.aiThinking && c.busy)
                    // 考えている間の盤面：考え始める直前と同じ（考えは本物の盤面に書かない）。
                    assertEquals(m.before, fingerprint(c.state))
                    assertTrue(c.concede(0))
                    val conceded = fingerprint(c.state)
                    val logAfterConcede = c.state.log.toList()
                    val t0 = System.nanoTime()
                    m.release.countDown()
                    var guard = 0
                    while (c.busy && guard++ < 100_000) yield()
                    val stopMs = (System.nanoTime() - t0) / 1e6
                    println("CpuThinkerControllerTest: concede → turn stopped in %.1f ms".format(stopMs))
                    assertFalse(c.busy)
                    assertFalse(c.aiThinking)
                    assertTrue(c.state.finished)
                    assertEquals(DuelEndReason.SURRENDER, c.state.outcome?.reason)
                    assertEquals("nothing changed the duel after the concession", conceded, fingerprint(c.state))
                    assertEquals("what-ifs finished after the concession", 0, m.afterRelease.get())
                    assertEquals(logAfterConcede, c.state.log.toList())
                    assertEquals("a snapshot was left open", m.openBefore, openSnapshots())
                    c.close()
                    assertTrue(c.closed)
                }
            } finally {
                unhook()
            }
        }
    }

    @Test
    fun `closing the controller in the middle of a thought stops it and leaves nothing`() {
        val m = MidThought()
        ThinkPool().use { pool ->
            hook(m, { pool.thread }, ::fingerprint)
            try {
                val c = controller(CpuTuning.NEUTRAL, pool.thinker)
                runBlocking {
                    c.attach(this)
                    handToCpu(c)
                    m.armed = true
                    assertTrue(c.startAiTurn())
                    awaitBlocked(m)
                    c.close()
                    m.release.countDown()
                    var guard = 0
                    while ((c.busy || c.aiThinking) && guard++ < 100_000) yield()
                    assertFalse(c.busy)
                    assertFalse(c.aiThinking)
                    assertEquals("the closed duel changed", m.before, fingerprint(c.state))
                    assertEquals("what-ifs finished after closing", 0, m.afterRelease.get())
                    assertEquals("a snapshot was left open", m.openBefore, openSnapshots())
                    assertFalse(c.startAiTurn())
                }
            } finally {
                unhook()
            }
        }
    }

    /**
     * CPU の番の仕事を考えの途中で止める（AiController.playTurn を動かすコルーチンを取り消す）。盤面は考え始める直前のまま、
     * スナップショットは残らず、同じ CPU でその番の続きを打てる（考えの写しも、盤面の「考えている糸」の印も残っていない：残って
     * いれば、次の考えが始められない）。
     */
    @Test
    fun `a cancelled thought leaves no trace and the cpu can play the turn again`() {
        val m = MidThought()
        ThinkPool().use { pool ->
            val lib = DeepLibraries.byName("effects")
            val duel = DeepGoldenDigest.duel(lib, 9_600_001L, 0)
            val state = GameSetup.build(
                duel.library, duel.deck0, "A", duel.deck1, "B", firstPlayer = duel.first,
                random = kotlin.random.Random(duel.seed),
                newUid = run { var k = 0; { "c" + (k++).toString().padStart(3, '0') } }
            )
            val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(duel.seed * 31 + 7))
            val cpus = Array(2) { AiController(engine, it, thinker = pool.thinker) }
            val listener = object : GameStateListener {}
            state.listener = listener
            runBlocking {
                // 盤面に札が並ぶまで、ふつうに打つ。
                while (state.turn < 5 && !state.finished) cpus[state.turnPlayerIndex].playTurn()
            }
            assertFalse("the game ended too early", state.finished)
            hook(m, { pool.thread }, ::fingerprint)
            var stopMs = 0.0
            try {
                runBlocking {
                    m.armed = true
                    val player = state.turnPlayerIndex
                    val turn = launch { cpus[player].playTurn() }
                    awaitBlocked(m)
                    turn.cancel()
                    val t0 = System.nanoTime()
                    m.release.countDown()
                    turn.join()
                    stopMs = (System.nanoTime() - t0) / 1e6
                }
            } finally {
                unhook()
            }
            println("CpuThinkerControllerTest: cancelled thought stopped in %.1f ms".format(stopMs))
            assertNotNull("no thought was stopped", m.before)
            assertEquals("the cancelled thought changed the duel", m.before, fingerprint(state))
            assertEquals("a snapshot was left open", m.openBefore, openSnapshots())
            assertEquals("what-ifs finished after the cancel", 0, m.afterRelease.get())
            assertTrue(state.listener === listener)
            // 同じ CPU で、その番の続きと、対戦の終わりまで打てる。
            val thoughts = pool.dispatched.get()
            runBlocking {
                var guard = 0
                while (!state.finished && state.turn <= 40 && guard++ < 200) cpus[state.turnPlayerIndex].playTurn()
            }
            assertTrue("no thought ran after the cancel", pool.dispatched.get() > thoughts)
            assertTrue("the game did not go on", state.turn > 5 || state.finished)
        }
    }

    /**
     * 読みの段と候補（d2）：山場の深い読みの途中で止めた考えも、何も残さない。読みのある候補ごとに（段のふつう・じっくりは候補の
     * どれか）、beatdown の対戦（S は effects）をふつうに打ち、深い読み1本の中（考えの糸の積み上げに AiController の rollout がある「もしも」）で
     * 考えを止め、CPU の番の仕事を取り消す。読みの中の CPU が「もしも」を試す候補（S：[CpuDepth.STRONG] の読みの中の CPU は1つの
     * 判断で2手まで試す）では、読み1本の中の、さらに内側の「もしも」で止める。盤面は考え始める直前のまま、スナップショットは
     * 残らず、止めたあとに新しく終わった「もしも」は無い（止めた「もしも」を包む写しが片付くときの数だけ：包む写しの数 − 1 まで）。
     * 同じ CPU で対戦の終わりまで打てる。
     */
    @Test
    fun `a thought stopped inside a deep reading leaves no trace at every reading candidate`() {
        val rows = ArrayList<String>()
        for (plan in CpuReadingPlans.ALL.filter { it.turning != null }) {
            val m = MidThought()
            var frames = 0
            // 読みの中の CPU が「もしも」を試すなら、その内側（写しが2段以上）で止める。
            val inner = if (plan.turning!!.depth.policySims > 0) 2 else 1
            ThinkPool().use { pool ->
                // 内側の「もしも」は、手札の効果の多いライブラリのほうが読み1本の中に出る。
                val lib = DeepLibraries.byName(if (inner > 1) "effects" else "beatdown")
                val duel = DeepGoldenDigest.duel(lib, 97_400_001L, 0)
                val state = GameSetup.build(
                    duel.library, duel.deck0, "A", duel.deck1, "B", firstPlayer = duel.first,
                    random = kotlin.random.Random(duel.seed),
                    newUid = run { var k = 0; { "c" + (k++).toString().padStart(3, '0') } }
                )
                val tuning = CpuProduct.compose(plan.applyTo(CpuTuning.NEUTRAL))
                val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(duel.seed * 31 + 7))
                val cpus = Array(2) { AiController(engine, it, tuning = tuning, thinker = pool.thinker) }
                val listener = object : GameStateListener {}
                state.listener = listener
                runBlocking { while (state.turn < 3 && !state.finished) cpus[state.turnPlayerIndex].playTurn() }
                // 深い読み1本の中の「もしも」で止める（考えの糸で、積み上げに rollout がある）。
                CpuThought.onStart = { st ->
                    if (m.armed && !m.blocked) {
                        m.before = fingerprint(st)
                        m.openBefore = openSnapshots()
                    }
                }
                CpuSandbox.onWork = { _, _ ->
                    if (Thread.currentThread() === pool.thread) {
                        if (m.armed && !m.blocked) {
                            val stack = Thread.currentThread().stackTrace
                            val nested = stack.count { it.className.endsWith("CpuSandbox") && it.methodName == "sandboxed" }
                            if (nested >= inner && stack.any { it.className.endsWith("AiController") && it.methodName.startsWith("rollout") }) {
                                frames = nested
                                m.blocked = true
                                m.entered.countDown()
                                m.release.await(30, TimeUnit.SECONDS)
                            }
                        } else if (m.blocked && m.armed) {
                            m.afterRelease.incrementAndGet()
                        }
                    }
                }
                var stopped = false
                var stopTurn = -1
                try {
                    runBlocking {
                        m.armed = true
                        var guard = 0
                        while (!stopped && !state.finished && guard++ < 60) {
                            val player = state.turnPlayerIndex
                            val turn = launch { cpus[player].playTurn() }
                            while (m.entered.count > 0L && turn.isActive) { yield(); Thread.sleep(1) }
                            if (m.entered.count == 0L) {
                                stopTurn = state.turn
                                turn.cancel()
                                m.release.countDown()
                                turn.join()
                                stopped = true
                            } else turn.join()
                        }
                    }
                } finally {
                    CpuThought.onStart = null
                    CpuSandbox.onWork = null
                }
                assertTrue("${plan.name}: no deep reading was stopped in the middle", stopped)
                assertEquals("${plan.name}: the stopped thought changed the duel", m.before, fingerprint(state))
                assertEquals("${plan.name}: a snapshot was left open", m.openBefore, openSnapshots())
                assertTrue("${plan.name}: what-ifs finished after the stop: ${m.afterRelease.get()} (enclosing what-ifs ${frames - 1})",
                    m.afterRelease.get() <= frames - 1)
                assertTrue(state.listener === listener)
                // 同じ CPU で、対戦の終わりまで打てる。
                val thoughts = pool.dispatched.get()
                runBlocking {
                    var guard = 0
                    while (!state.finished && state.turn <= 60 && guard++ < 200) cpus[state.turnPlayerIndex].playTurn()
                }
                assertTrue("${plan.name}: no thought ran after the stop", pool.dispatched.get() > thoughts)
                rows += "${plan.name} (${lib.name}): stopped inside a deep reading at turn $stopTurn (what-if nesting $frames), ${m.afterRelease.get()} enclosing what-ifs closed after"
            }
        }
        println("CpuThinkerControllerTest (deep readings stopped in the middle):\n  " + rows.joinToString("\n  "))
    }
}
