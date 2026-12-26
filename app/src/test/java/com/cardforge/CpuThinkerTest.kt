package com.cardforge

import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.game.*
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlaySeat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/**
 * CPU の考えを画面の外の糸へ（p：CpuThinker.kt）。
 *
 * - 別の糸で考えても、手は同じ：いくつものライブラリの CPU どうしの対戦で、ログの要約が、呼んだ糸のまま考えたときと1局も
 *   違わない（深く読まない CPU と、攻撃を先まで読む CPU（BATTLE））。cf31ac7 の要約（cpu-digests-cf31ac7.txt）とも同じ。
 * - 考えている間に画面が盤面を読んでよい：別の糸が読むだけのスナップショットを取り続けて盤面の決まりを確かめ、デュエルを動かす
 *   糸（画面と同じ糸）も、考えの合間に本物のエンジンに問い合わせ（画面がするように）、スナップショットの外の値を読む。
 * - 本物の盤面を書くのは、デュエルを動かす糸だけ。
 * - 「もしも」の手間は糸ごとに数える：1つの糸だけで打つ対戦では、いままでの数え方（スナップショットの番号の差）と同じ数。
 *
 * 局の数は環境変数 CPU_THINK_GAMES（既定 2）、ライブラリは CPU_THINK_LIBS（既定 starter,effects,burn,traps）で変えられる。
 */
class CpuThinkerTest {

    /** 考える糸：決まった1本の糸。渡された仕事の数を数える。 */
    private class ThinkPool : AutoCloseable {
        private val made = AtomicReference<Thread?>()
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "cpu-thinker-test").also { it.isDaemon = true; made.set(it) }
        }
        val dispatched = AtomicInteger()
        val thread: Thread? get() = made.get()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatched.incrementAndGet()
                executor.execute(block)
            }
        }
        val thinker = CpuThinker.on(dispatcher)
        override fun close() {
            executor.shutdownNow()
        }
    }

    private fun seats(tuning: CpuTuning, thinker: CpuThinker, made: MutableList<AiController>? = null) = SeatFactory { engine, state, seat, _ ->
        val c = AiController(engine, seat, tuning = tuning, thinker = thinker).also { made?.add(it) }
        SelfPlaySeat(c, AiInteraction(state, seat, tuning, thinker))
    }

    private fun digest(lib: LearnLibraries.Lib, g: Int, tuning: CpuTuning, thinker: CpuThinker, made: MutableList<AiController>? = null): Long {
        val seat = seats(tuning, thinker, made)
        return CpuSelfPlay.play(DeepGoldenDigest.duel(lib, SEED + g, g), seat, seat).digest
    }

    private val games = System.getenv("CPU_THINK_GAMES")?.toInt() ?: 2
    private val libs = (System.getenv("CPU_THINK_LIBS") ?: "starter,effects,burn,traps").split(",").map { it.trim() }.filter { it.isNotEmpty() }
    private val depths = listOf("OFF" to CpuDepth.OFF, "BATTLE" to CpuDepth.BATTLE)

    // -----------------------------------------------------------------------------------------------------------------
    // 同じ手
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `background thinking plays the same games as inline thinking`() {
        ThinkPool().use { pool ->
            var compared = 0
            val made = ArrayList<AiController>()
            for (name in libs) {
                val lib = DeepLibraries.byName(name)
                for ((label, depth) in depths) for (g in 0 until games) {
                    val tuning = CpuTuning(depth = depth)
                    val inline = digest(lib, g, tuning, CpuThinker.INLINE)
                    val before = pool.dispatched.get()
                    val background = digest(lib, g, tuning, pool.thinker, made)
                    assertEquals("$name $label game $g: background thinking played another game", inline, background)
                    assertTrue("$name $label game $g: no thought ran on the thinking thread", pool.dispatched.get() > before)
                    compared++
                }
            }
            // 手の間の待ちと重ねて先に考えた判断（AiController の ahead）：使われ、捨てたものは無い。
            val used = made.sumOf { it.aheadUsed }
            val missed = made.sumOf { it.aheadMissed }
            println("CpuThinkerTest: $compared games identical, ${pool.dispatched.get()} thoughts on the thinking thread, " +
                "$used decisions thought during the pause, $missed thrown away")
            assertEquals("decisions thought ahead and thrown away", 0, missed)
            assertTrue("no decision was thought during the pause", used > 0)
        }
    }

    /**
     * 対戦の中の覚え（CpuMoveMemory.kt）と、このターンに勝てるかの確かめ（CpuLethal.kt）を入れた CPU も、別の糸で考えて同じ
     * 対戦になる（覚えを書くのは判断を本物で使うときだけ、確かめに渡すものは呼んだ糸で作るので、手の間の待ちに先に考えても同じ）。
     * 製品の組み立て（[CpuProduct.compose]）と、全部の守りを入れた覚え（デッキの残りの差（t1）も入れる）・c1 で測った覚え。
     */
    @Test
    fun `with the memory and the win-this-turn check background thinking plays the same games as inline thinking`() {
        val tunings = listOf(
            "product" to { d: CpuDepth -> CpuProduct.compose(CpuTuning(depth = d)) },
            "all guards" to { d: CpuDepth ->
                CpuTuning(depth = d, memory = CpuMemoryRule(tries = 2, finisher = true, ownMonsters = true, lowLife = true, threat = true, threatDrop = true, counts = true, turningLife = 3000, retryGap = 3,
                    reach = true, choices = true),
                    lethal = CpuLethalRule(cap = 6, work = 60_000L), focus = CpuFocus(deckRace = 600.0))
            },
            "measured memory" to { d: CpuDepth -> CpuTuning(depth = d, memory = MEASURED_MEMORY) }
        )
        ThinkPool().use { pool ->
            var compared = 0
            val made = ArrayList<AiController>()
            for (name in libs) {
                val lib = DeepLibraries.byName(name)
                for ((label, depth) in depths) for ((what, make) in tunings) for (g in 0 until games) {
                    val tuning = make(depth)
                    val inline = digest(lib, g, tuning, CpuThinker.INLINE)
                    val background = digest(lib, g, tuning, pool.thinker, made)
                    assertEquals("$name $label $what game $g: background thinking played another game", inline, background)
                    compared++
                }
            }
            val used = made.sumOf { it.aheadUsed }
            val missed = made.sumOf { it.aheadMissed }
            println("CpuThinkerTest (memory, check): $compared games identical, $used decisions thought during the pause, $missed thrown away, " +
                "${made.sumOf { it.memorySkipped }} moves skipped by the memory, ${made.sumOf { it.lethalStats[2] }} win-this-turn what-ifs, " +
                "${made.sumOf { it.lethalStats[6] }} of them stopped at the work cap")
            assertEquals("decisions thought ahead and thrown away", 0, missed)
            assertTrue(used > 0)
            assertTrue("the memory never skipped a move", made.sumOf { it.memorySkipped } > 0)
            assertTrue("the win-this-turn check never read a what-if", made.sumOf { it.lethalStats[2] } > 0)
            assertTrue("the check's hard work cap never stopped a what-if on the worker thread", made.sumOf { it.lethalStats[6] } > 0)
        }
    }

    /**
     * 製品の CPU のデッキの残りの差（t1・j1：CpuFocus.deckRace）も、別の糸で考えて同じ対戦になる。上の確かめの対戦は短く、デッキが
     * 減る前に終わる（差の項が手を変えない）ので、効果ダメージと除去の多い 20 枚のデッキ（FastLibraries の burn20）で打ち、差の項を
     * 切った CPU と対戦が違う局があること（項が効いていること）も確かめる。
     */
    @Test
    fun `with the deck race term background thinking plays the same games, and the term changes some of them`() {
        val lib = FastLibraries.byName("burn20")
        val product = CpuProduct.compose(CpuTuning.NEUTRAL)
        val noRace = product.copy(focus = CpuFocus.OFF)
        val n = System.getenv("CPU_THINK_RACE_GAMES")?.toInt() ?: 12
        ThinkPool().use { pool ->
            var changed = 0
            val made = ArrayList<AiController>()
            for (g in 0 until n) {
                val inline = digest(lib, g, product, CpuThinker.INLINE)
                assertEquals("burn20 game $g: background thinking played another game", inline, digest(lib, g, product, pool.thinker, made))
                if (inline != digest(lib, g, noRace, CpuThinker.INLINE)) changed++
            }
            println("CpuThinkerTest (deck race): $n games identical, $changed of them changed by the deck race term, " +
                "${made.sumOf { it.aheadUsed }} decisions thought during the pause, ${made.sumOf { it.aheadMissed }} thrown away")
            assertEquals("decisions thought ahead and thrown away", 0, made.sumOf { it.aheadMissed })
            assertTrue("the deck race term changed no game", changed > 0)
        }
    }

    /**
     * 製品の CPU のこのターンに勝てるかの確かめ（[CpuProduct.LETHAL]、o1 で入れた）も、別の糸で考えて同じ対戦になる：設定の
     * 「CPU の読み」のどちらでも（深さ OFF・BATTLE）。確かめが勝つ手順を見つけた局があること、確かめを切った製品の CPU と対戦が
     * 違う局があること（確かめが手を変えていること）も確かめる。
     */
    @Test
    fun `with the product's win-this-turn check background thinking plays the same games, and the check changes some of them`() {
        val rule = CpuProduct.LETHAL
        org.junit.Assume.assumeTrue("the product cpu does not use the check", rule != null)
        ThinkPool().use { pool ->
            var compared = 0
            var changed = 0
            val made = ArrayList<AiController>()
            for (name in listOf("starter", "tokens", "removal", "traps")) {
                val lib = DeepLibraries.byName(name)
                for ((label, depth) in depths) for (g in 0 until games) {
                    val product = CpuProduct.compose(CpuTuning(depth = depth))
                    assertEquals(rule, product.lethal)
                    val inline = digest(lib, g, product, CpuThinker.INLINE)
                    assertEquals("$name $label game $g: background thinking played another game", inline, digest(lib, g, product, pool.thinker, made))
                    if (inline != digest(lib, g, product.copy(lethal = null), CpuThinker.INLINE)) changed++
                    compared++
                }
            }
            val plans = made.sumOf { it.lethalStats[3] }
            println("CpuThinkerTest (the product's win-this-turn check): $compared games identical, $changed of them changed by the check, " +
                "${made.sumOf { it.lethalStats[2] }} win-this-turn what-ifs, $plans winning plans, ${made.sumOf { it.aheadUsed }} decisions thought " +
                "during the pause, ${made.sumOf { it.aheadMissed }} thrown away")
            assertEquals("decisions thought ahead and thrown away", 0, made.sumOf { it.aheadMissed })
            assertTrue("the check found no winning plan", plans > 0)
            assertTrue("the check changed no game", changed > 0)
        }
    }

    /**
     * ターンの山場だけ深く読む CPU（t1 の T3、o1：[CpuFocus.turning]）も、別の糸で考えて同じ対戦になる。印は呼んだ糸で決め
     * （攻撃の印はエンジンの攻撃の見通しから、メインフェイズの印は考えの中の1手先読みの点数から）、読みは考えの糸の中で打つ。
     * 製品の組み立てに t1 の手順 A（迷う攻撃だけ、[CpuDepth.BATTLE]、固い上限 20 万回）と、固い上限がよく掛かる小さな手間で
     * メインフェイズも読むもの（打ち切りが考えの糸の中で起きる）と、それに覚えの守り・確かめ・デッキの残りの差を全部入れたもの。
     */
    @Test
    fun `with turning-point reading background thinking plays the same games as inline thinking`() {
        val product = CpuProduct.compose(CpuTuning.NEUTRAL)
        val tunings = listOf(
            "close attacks" to product.copy(focus = product.focus.copy(turning = CpuTurning(setOf(TurningSign.CLOSE),
                CpuDepth.BATTLE.copy(turnWork = 200_000L, decisionWork = 200_000L)))),
            "tight" to product.copy(focus = product.focus.copy(turning = CpuTurning(setOf(TurningSign.CLOSE),
                CpuDepth.LIGHT.copy(turnWork = 50_000L, decisionWork = 50_000L), closeMargin = 400.0))),
            // スイッチを全部：覚えの守りを全部入れていちばん効きやすくし、このターンに勝てるかの確かめ（上限 6、固い手間の上限 6 万回）とデッキの残りの差、
            // 上の tight の読み。
            "all switches" to CpuTuning(
                memory = CpuMemoryRule(tries = 2, finisher = true, ownMonsters = true, lowLife = true, threat = true, threatDrop = true, counts = true, turningLife = 3000, retryGap = 3),
                lethal = CpuLethalRule(cap = 6, work = 60_000L),
                focus = CpuFocus(deckRace = 600.0, turning = CpuTurning(setOf(TurningSign.CLOSE),
                    CpuDepth.LIGHT.copy(turnWork = 50_000L, decisionWork = 50_000L), closeMargin = 400.0))
            )
        )
        ThinkPool().use { pool ->
            var compared = 0
            val made = ArrayList<AiController>()
            for (name in libs + "beatdown") {
                val lib = DeepLibraries.byName(name)
                for ((what, tuning) in tunings) for (g in 0 until games) {
                    val inline = digest(lib, g, tuning, CpuThinker.INLINE)
                    val background = digest(lib, g, tuning, pool.thinker, made)
                    assertEquals("$name $what game $g: background thinking with turning-point reading played another game", inline, background)
                    compared++
                }
            }
            val read = made.sumOf { it.deepStats.decisions }
            val stopped = made.sumOf { it.deepStats.exhausted }
            println("CpuThinkerTest (turning points): $compared games identical, $read turning points read on the worker thread, " +
                "$stopped stopped at the cap, ${made.sumOf { it.aheadUsed }} decisions thought during the pause, ${made.sumOf { it.aheadMissed }} thrown away")
            assertTrue("no turning point was read", read > 0)
            assertTrue("the hard cap never stopped a read on the worker thread", stopped > 0)
            assertEquals("decisions thought ahead and thrown away", 0, made.sumOf { it.aheadMissed })
        }
    }

    /**
     * 設定の「CPU の読み」の3つの段と、読みの候補の全部（d2：game/CpuReadingPlans.kt。段は候補のどれか）も、製品の組み立ての上で、
     * 別の糸で考えて同じ対戦になる。局の数は CPU_THINK_PLAN_GAMES（既定 1。重い候補は1局が長い）、ライブラリは既定の4つと beatdown。
     * 候補の深い読みが考えの糸で読まれ、どれかの読みが固い上限で止まり、先に考えて捨てた判断が無いことも確かめる。
     */
    @Test
    fun `at every reading level and with every reading candidate background thinking plays the same games`() {
        val levels = listOf(CpuProduct.READING_FAST, CpuProduct.READING_NORMAL, CpuProduct.READING_DEEP)
        for (level in levels) assertTrue(level.name, level in CpuReadingPlans.ALL)
        val n = System.getenv("CPU_THINK_PLAN_GAMES")?.toInt() ?: 1
        ThinkPool().use { pool ->
            var compared = 0
            val rows = ArrayList<String>()
            var stoppedAll = 0L
            var missed = 0
            for (plan in CpuReadingPlans.ALL) {
                val tuning = CpuProduct.compose(plan.applyTo(CpuTuning.NEUTRAL))
                val made = ArrayList<AiController>()
                val t0 = System.nanoTime()
                for (name in libs + "beatdown") {
                    val lib = DeepLibraries.byName(name)
                    for (g in 0 until n) {
                        val inline = digest(lib, g, tuning, CpuThinker.INLINE)
                        val background = digest(lib, g, tuning, pool.thinker, made)
                        assertEquals("${plan.name} $name game $g: background thinking played another game", inline, background)
                        compared++
                    }
                }
                val read = made.sumOf { it.deepStats.decisions }
                val stopped = made.sumOf { it.deepStats.exhausted }
                stoppedAll += stopped
                missed += made.sumOf { it.aheadMissed }
                rows += "${plan.name}${if (plan in levels) " (level)" else ""}: $read decisions read on the worker thread, $stopped stopped by a limit, " +
                    "${made.sumOf { it.aheadUsed }} thought during the pause, ${"%.1f".format((System.nanoTime() - t0) / 1e9)} s"
                if (plan.turning != null) assertTrue("${plan.name}: nothing was read on the worker thread", read > 0)
                else assertEquals("${plan.name}: a plan without reading read", 0L, read)
            }
            println("CpuThinkerTest (reading levels and candidates): $compared games identical\n  " + rows.joinToString("\n  "))
            assertEquals("decisions thought ahead and thrown away", 0, missed)
            assertTrue("no reading was stopped by a limit on the worker thread", stoppedAll > 0)
        }
    }

    /**
     * 先に考えて捨てた判断は、覚えにも何も残さない：手の間の待ちに先に考えた判断を、いつも捨てて考え直す CPU
     * （[AiController.discardAhead]）も、同じ対戦になる。考えの中で覚えを書いていれば、捨てた分が二重に数えられて対戦が変わる。
     */
    @Test
    fun `thoughts thrown away leave no trace in the memory`() {
        val product = CpuProduct.compose(CpuTuning.NEUTRAL)
        // 捨てた考えが覚えに残れば必ず分かるように、2回で忘れる決まりでも打つ（覚えが早く効き、対戦がよく変わる）。
        val quick = product.copy(memory = CpuMemoryRule(tries = 2))
        ThinkPool().use { pool ->
            val made = ArrayList<AiController>()
            for (name in listOf("effects", "starter")) for ((label, tuning) in listOf("product" to product, "quick" to quick)) for (g in 0 until 2) {
                val lib = DeepLibraries.byName(name)
                val seat = SeatFactory { engine, state, seat, _ ->
                    SelfPlaySeat(AiController(engine, seat, tuning = tuning, thinker = pool.thinker).also { it.discardAhead = true; made += it },
                        AiInteraction(state, seat, tuning, pool.thinker))
                }
                assertEquals("$name $label game $g: a discarded thought changed the game", digest(lib, g, tuning, CpuThinker.INLINE),
                    CpuSelfPlay.play(DeepGoldenDigest.duel(lib, SEED + g, g), seat, seat).digest)
            }
            println("CpuThinkerTest (discarded thoughts): ${made.sumOf { it.aheadMissed }} thoughts thrown away, ${made.sumOf { it.memorySkipped }} moves skipped")
            assertTrue("no thought was thrown away", made.sumOf { it.aheadMissed } > 50)
            assertEquals(0, made.sumOf { it.aheadUsed })
        }
    }

    /** cf31ac7 の CPU の対戦の要約（a2 が書き出した 32 局）を、別の糸で考える CPU が同じに打つ。 */
    @Test
    fun `background thinking plays the base commit's games`() {
        val rows = javaClass.classLoader!!.getResource("cpu-digests-cf31ac7.txt")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
        ThinkPool().use { pool ->
            val seat = seats(CpuTuning.NEUTRAL, pool.thinker)
            for (row in rows) {
                val f = row.split(" ")
                val lib = LearnLibraries.byName(f[0])
                val d0 = lib.decks.first { it.id == f[2] }
                val d1 = lib.decks.first { it.id == f[3] }
                val r = CpuSelfPlay.play(SelfPlayDuel(lib.library, d0, d1, f[1].toLong(), f[4].toInt()), seat, seat)
                assertEquals(row, "${f[0]} ${f[1]} ${f[2]} ${f[3]} ${f[4]} ${r.digest} ${r.winner} ${r.turns}")
            }
            assertTrue(pool.dispatched.get() > rows.size)
        }
    }

    /**
     * 1局を、ターンごとに本物の盤面の通し番号を書き留めながら打つ（[CpuSelfPlay.play] と同じ盤面・同じ打ち方）。
     * 書き留めるのは、CPU のターンが終わるごとの合図の数（signalCount）・最後の合図の番号・最後のログの行の番号と、
     * 終わったときのログの全部の行の番号。
     */
    private fun turnMarks(lib: LearnLibraries.Lib, g: Int, tuning: CpuTuning, thinker: CpuThinker): List<String> {
        val duel = DeepGoldenDigest.duel(lib, SEED + g, g)
        val state = GameSetup.build(
            duel.library, duel.deck0, "A", duel.deck1, "B",
            firstPlayer = duel.first,
            random = kotlin.random.Random(duel.seed),
            newUid = run { var n = 0; { "c" + (n++).toString().padStart(3, '0') } }
        )
        val router = Router()
        val engine = GameEngine(state, router, kotlin.random.Random(duel.seed * 31 + 7))
        val controllers = Array(2) { AiController(engine, it, tuning = tuning, thinker = thinker) }
        router.seats = Array(2) { AiInteraction(state, it, tuning, thinker) }
        val marks = ArrayList<String>()
        runBlocking {
            var stuck = 0
            while (!state.finished && state.turn <= duel.maxTurns) {
                val turn = state.turn
                val player = state.turnPlayerIndex
                controllers[player].playTurn()
                marks += "turn $turn: signals ${state.signalCount}, last signal ${state.signals.lastOrNull()?.id}, " +
                    "last log ${state.logEntries.lastOrNull()?.seq}"
                if (!state.finished && state.turn == turn && state.turnPlayerIndex == player) {
                    if (++stuck > 2) break
                } else stuck = 0
            }
        }
        marks += "log numbers " + state.logEntries.joinToString(",") { it.seq.toString() }
        return marks
    }

    /**
     * 別の糸で考えても、本物の盤面の通し番号（合図の数・合図とログの行の番号）は、呼んだ糸のまま考えたときとターンごとに同じ。
     * 呼んだ糸のまま考えると「もしも」も本物の通し番号を進める。別の糸の考えは写しの番号を進め、答えを受け取ったときにその進みを
     * 本物に足す（CpuThought.commit）。足し忘れると、画面が使う番号（演出の合図・ログの行）がずれる（独立の確かめ pc の PC-4）。
     */
    @Test
    fun `background thinking advances the real signal and log numbers exactly as inline thinking`() {
        ThinkPool().use { pool ->
            var turns = 0
            for (name in listOf("starter", "effects", "burn")) for ((label, depth) in depths) {
                val lib = DeepLibraries.byName(name)
                val tuning = CpuTuning(depth = depth)
                val inline = turnMarks(lib, 0, tuning, CpuThinker.INLINE)
                val before = pool.dispatched.get()
                val background = turnMarks(lib, 0, tuning, pool.thinker)
                assertTrue("$name $label: no thought ran on the thinking thread", pool.dispatched.get() > before)
                val first = inline.indices.firstOrNull { inline[it] != background.getOrNull(it) }
                assertEquals("$name $label: first difference at ${first?.let { inline[it] }} vs ${first?.let { background.getOrNull(it) }}", inline, background)
                turns += inline.size - 1
            }
            println("CpuThinkerTest: $turns turns with the same signal and log numbers inline and in the background")
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 手間の数え方
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 「もしも」の手間（[CpuSandbox.work]）を、この糸が作ったスナップショットで数えても（WhatIfWork）、1つの糸だけで打つ対戦では
     * いままでの数え方（スナップショットの番号の差）とすべての「もしも」で同じ。だから、呼んだ糸のまま考える CPU の手は変わらない。
     */
    @Test
    fun `each what-if counts the same work as the snapshot ids when one thread plays`() {
        val total = AtomicLong()
        val differ = AtomicLong()
        val sum = AtomicLong()
        val first = AtomicReference<String?>()
        CpuSandbox.onWork = { counted, ids ->
            total.incrementAndGet()
            sum.addAndGet(ids)
            if (counted != ids) {
                differ.incrementAndGet()
                first.compareAndSet(null, "counted $counted, ids $ids")
            }
        }
        try {
            for (name in listOf("starter", "effects", "burn")) for ((_, depth) in depths) for (g in 0 until 2) {
                digest(DeepLibraries.byName(name), g, CpuTuning(depth = depth), CpuThinker.INLINE)
            }
        } finally {
            CpuSandbox.onWork = null
        }
        println("CpuThinkerTest: ${total.get()} what-ifs, id delta total ${sum.get()}, ${differ.get()} differ")
        assertEquals("what-ifs whose count differs from the id delta (first: ${first.get()})", 0L, differ.get())
        assertTrue("too few what-ifs: ${total.get()}", total.get() > 1000)
        assertTrue("the what-ifs made no nested snapshots", sum.get() > 1000)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 考えている間に、画面が盤面を読む
    // -----------------------------------------------------------------------------------------------------------------

    /** 本物の盤面にあってはいけないカード（「もしも」の代わりのカード・身代わり）。 */
    private fun standIn(card: CardInstance): Boolean =
        card.uid.startsWith("cpu-blind-") || card.uid.startsWith("cpu-guessed") || card.uid.startsWith("\u0000stand-in") ||
            CpuStandIns.isStandIn(card)

    /**
     * 盤面の決まりを確かめる。破れていれば、その説明。[strict] でなければ、デュエルを動かす糸が本物の盤面を書いている途中の
     * 盤面でも成り立つものだけ（別の糸は、カードを動かす途中・ログを1行書く途中の盤面も読む：カードがどこにも無い・ログの
     * 文とデータが1行ずれる。これはエンジンの操作の途中の姿で、考えとは関係が無い）。
     */
    private fun boardProblem(state: GameState, cards: Set<CardInstance>, strict: Boolean): String? {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        for (p in state.players) {
            if (p.monsterZones.size != 5 || p.spellTrapZones.size != 5) return "zone count of ${p.index}"
            val all = p.deck + p.hand + p.graveyard + p.banished + p.monsterZones.filterNotNull() + p.spellTrapZones.filterNotNull()
            for (c in all) {
                if (standIn(c)) return "a what-if card on the real board: ${c.uid}"
                if (!seen.add(c)) return "a card in two places: ${c.uid}"
                if (!c.card.isToken && c !in cards) return "a card that is not in the duel: ${c.uid}"
            }
        }
        val counted = seen.count { !it.card.isToken }
        if (counted > cards.size || (strict && counted != cards.size)) return "cards on the board $counted, in the duel ${cards.size}"
        if (state.log.any { "（見えない" in it || "（相手が出しそうな" in it }) return "a what-if log line in the real log"
        if (strict && state.log.size != state.logEntries.size) return "log ${state.log.size} vs entries ${state.logEntries.size}"
        return null
    }

    /**
     * 画面と同じ糸（デュエルを動かす糸）で、考えの合間に読むもの。考えている間は、デュエルを動かす糸は止まっているので、ここが
     * 動く。画面がするように本物のエンジンに尋ね、スナップショットの外の値も読む。破れていれば、その説明。
     */
    private fun screenProblem(state: GameState, engine: GameEngine, listener: GameStateListener, cards: Set<CardInstance>, heavy: Boolean): String? {
        // 考えている間は、デュエルを動かす糸は止まっている：盤面は書きかけではない。
        boardProblem(state, cards, strict = true)?.let { return it }
        if (state.listener !== listener) return "the screen sees another listener: ${state.listener}"
        if (state.activating.any { standIn(it) } || state.revealing.any { standIn(it) }) return "a what-if card in activating/revealing"
        for (e in state.eventsThisTurn) {
            if ((e.card?.let { standIn(it) } == true) || (e.sourceCard?.let { standIn(it) } == true) || e.cards.any { standIn(it) }) {
                return "a what-if card in this turn's events"
            }
        }
        for (p in state.players) {
            for (m in p.monsters) {
                engine.atkOf(m); engine.defOf(m)
                engine.statusOf(m, state.players[0])
                engine.canStartAttack(m)
            }
            // 重い問い合わせ（発動できるカードの見積もり）は、ときどき（毎回では、考えの答えを受け取るのが遅れる）。
            if (heavy) {
                engine.actionableCards(p)
                engine.playerStatus(p, state.players[0])
            }
        }
        return null
    }

    /** 2つの CPU と、問い合わせを聞かれた席へ渡す口（CpuSelfPlay と同じ打ち方を、画面の読み手を足して打つため）。 */
    private class Router : Interaction {
        lateinit var seats: Array<Interaction>
        private fun of(i: Int) = seats[if (i == 1) 1 else 0]
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, subject: CardInstance?) =
            of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, subject)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) =
            of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, subject: CardInstance?) = of(playerIndex).confirm(playerIndex, prompt, subject)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) =
            of(playerIndex).chooseOption(playerIndex, prompt, options, info)
        override suspend fun notify(playerIndex: Int, message: String) = of(playerIndex).notify(playerIndex, message)
        override fun skipsResponses(playerIndex: Int) = of(playerIndex).skipsResponses(playerIndex)
        override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).noChoiceWindow(playerIndex, prompt, info)
    }

    /** 画面の読み手を付けて1局打つ（[CpuSelfPlay.play] と同じ盤面・同じ打ち方）。結果は、ログの要約と、読み手の数え。 */
    private class Watched(val digest: Long, val reads: Long, val screenReads: Long, val problems: List<String>)

    private fun watchedGame(lib: LearnLibraries.Lib, g: Int, tuning: CpuTuning, thinker: CpuThinker, offThreadWrites: AtomicLong? = null): Watched {
        val duel = DeepGoldenDigest.duel(lib, SEED + g, g)
        val state = GameSetup.build(
            duel.library, duel.deck0, "A", duel.deck1, "B",
            firstPlayer = duel.first,
            random = kotlin.random.Random(duel.seed),
            newUid = run { var n = 0; { "c" + (n++).toString().padStart(3, '0') } }
        )
        val router = Router()
        val engine = GameEngine(state, router, kotlin.random.Random(duel.seed * 31 + 7))
        val controllers = Array(2) { AiController(engine, it, tuning = tuning, thinker = thinker) }
        router.seats = Array(2) { AiInteraction(state, it, tuning, thinker) }
        val listener = object : GameStateListener {}
        state.listener = listener
        val cards: Set<CardInstance> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>()).also { set ->
            state.players.forEach { p -> set.addAll(p.deck + p.hand + p.graveyard + p.banished + p.monsters + p.spellsAndTraps) }
        }
        val problems = java.util.Collections.synchronizedList(ArrayList<String>())
        val reads = AtomicLong()
        val screenReads = AtomicLong()
        val playing = java.util.concurrent.atomic.AtomicBoolean(true)
        // 別の糸：読むだけのスナップショットを取り続けて、盤面の決まりを確かめる（Compose の状態だけを読む）。
        val reader = Thread {
            while (playing.get()) {
                val s = Snapshot.takeSnapshot()
                try {
                    s.enter { boardProblem(state, cards, strict = false) }?.let { problems += "reader: $it" }
                } catch (t: Throwable) {
                    problems += "reader threw ${t::class.simpleName}: ${t.message}"
                } finally {
                    s.dispose()
                }
                reads.incrementAndGet()
                // 間を置かずに取り続けると、開いたスナップショットが古い記録を残させ続け（デュエルを動かす糸の書き込みが
                // 記録を積み増す）、対戦が何十倍も遅くなる。画面の1コマ（16 ms）よりずっと短い間を置く。
                java.util.concurrent.locks.LockSupport.parkNanos(300_000)
            }
        }.also { it.isDaemon = true; it.start() }
        val driver = Thread.currentThread()
        val handle = offThreadWrites?.let { count ->
            Snapshot.registerGlobalWriteObserver { if (Thread.currentThread() !== driver) count.incrementAndGet() }
        }
        try {
            runBlocking {
                // デュエルを動かす糸（この糸）で、考えている間だけ動く読み手（画面と同じ糸）。
                val screen = launch {
                    var n = 0L
                    while (true) {
                        try {
                            screenProblem(state, engine, listener, cards, heavy = n++ % 16 == 0L)?.let { problems += "screen: $it" }
                        } catch (t: Throwable) {
                            problems += "screen threw ${t::class.simpleName}: ${t.message}"
                        }
                        screenReads.incrementAndGet()
                        yield()
                    }
                }
                var stuck = 0
                while (!state.finished && state.turn <= duel.maxTurns) {
                    val turn = state.turn
                    val player = state.turnPlayerIndex
                    controllers[player].playTurn()
                    if (!state.finished && state.turn == turn && state.turnPlayerIndex == player) {
                        if (++stuck > 2) break
                    } else stuck = 0
                }
                screen.cancel()
            }
        } finally {
            playing.set(false)
            reader.join(5_000)
            handle?.dispose()
        }
        state.listener = null
        return Watched(CpuSelfPlay.logDigest(state), reads.get(), screenReads.get(), problems.toList())
    }

    /**
     * 考えている間、別の糸が読むだけのスナップショットを取り続けても、盤面の決まりはいつも保たれ（「もしも」のカードが本物の
     * 盤面に出ない・カードは1か所にだけある）、例外は出ない。デュエルを動かす糸の読み手（画面と同じ糸）は、考えの合間に本物の
     * エンジンに尋ね、受け口が本物のまま、発動中・このターンの出来事に「もしも」のカードが入らないことを確かめる。
     * 対戦は、読み手の無い、呼んだ糸のまま考える対戦と同じ。
     */
    @Test
    fun `the screen reads the duel while the cpu thinks on another thread`() {
        ThinkPool().use { pool ->
            for (name in listOf("effects", "burn")) for ((label, depth) in depths) {
                val lib = DeepLibraries.byName(name)
                val tuning = CpuTuning(depth = depth)
                val inline = digest(lib, 0, tuning, CpuThinker.INLINE)
                val w = watchedGame(lib, 0, tuning, pool.thinker)
                assertTrue("$name $label: ${w.problems.take(5)}", w.problems.isEmpty())
                assertEquals("$name $label: the game changed while the screen read it", inline, w.digest)
                assertTrue("$name $label: the reader thread read only ${w.reads} times", w.reads > 50)
                assertTrue("$name $label: the screen read only ${w.screenReads} times", w.screenReads > 20)
                println("CpuThinkerTest: $name $label reader ${w.reads} snapshots, screen ${w.screenReads} reads")
            }
        }
    }

    /**
     * 本物の盤面（Compose の状態）を書くのは、デュエルを動かす糸だけ：別の糸で考える対戦で、全体の書き込みを見張る口
     * （registerGlobalWriteObserver）が、ほかの糸の書き込みを1つも見ない。考えが考えの土台（本物の盤面のスナップショット）
     * そのものに書き込もうとした回数も 0（考えは「もしも」の盤面の中でだけ書く）。
     */
    @Test
    fun `no real state is written off the driving thread`() {
        val direct = AtomicLong()
        CpuThought.watchWrites = true
        CpuThought.onDirectWrites = { direct.addAndGet(it.toLong()) }
        try {
            ThinkPool().use { pool ->
                for (name in listOf("starter", "effects")) for ((label, depth) in depths) {
                    val off = AtomicLong()
                    val w = watchedGame(DeepLibraries.byName(name), 1, CpuTuning(depth = depth), pool.thinker, off)
                    assertTrue("$name $label: ${w.problems.take(5)}", w.problems.isEmpty())
                    assertEquals("$name $label: writes to the real state from another thread", 0L, off.get())
                }
                assertTrue(pool.dispatched.get() > 10)
            }
        } finally {
            CpuThought.watchWrites = false
            CpuThought.onDirectWrites = null
        }
        assertEquals("a thought wrote to the real board", 0L, direct.get())
    }

    private companion object {
        const val SEED = 9_500_001L
    }
}
