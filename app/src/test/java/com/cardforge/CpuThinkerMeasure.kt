package com.cardforge

import com.cardforge.game.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/**
 * 計測（p）：CPU の番の間に、デュエルを動かす糸（画面では描画の糸）がいちばん長く止まる時間を、考えを呼んだ糸のまま動かす
 * ときと別の糸で動かすときで比べる。ふだんの組では動かない（環境変数 CPU_THINK_MEASURE で動かす）。
 *
 * デュエルを動かす糸は1本の糸（画面と同じく、仕事を1つずつ動かす）。その糸が仕事1つ（中断から次の中断まで）に使った時間を
 * 全部記録する。CPU は画面と同じく間を置く設定（基本の間 350 ms：「もしも」の合間とフェイズの前に画面へ順番を譲る）で、
 * 待ちだけを 0 にする（[CPU_THINK_PACE] を渡すと、基本の間をその倍率で縮めて本当に待ち、1局の長さも比べる）。
 *
 *   CPU_THINK_MEASURE=<out> CPU_THINK_LIBS=starter,effects,burn CPU_THINK_GAMES=6 [CPU_THINK_PACE=7]
 */
class CpuThinkerMeasure {

    /** 1本の糸。渡された仕事1つごとの時間（ナノ秒）を残す。 */
    private class Timed(name: String) : AutoCloseable {
        private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, name).also { it.isDaemon = true } }
        val runs = ArrayList<Long>()
        var busy = 0L
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                executor.execute {
                    val t0 = System.nanoTime()
                    try {
                        block.run()
                    } finally {
                        val d = System.nanoTime() - t0
                        runs += d
                        busy += d
                    }
                }
            }
        }
        fun reset() { runs.clear(); busy = 0L }
        override fun close() { executor.shutdown(); executor.awaitTermination(10, TimeUnit.SECONDS) }
    }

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

    private class Game(val digest: Long, val turns: Int, val wallMs: Double, val blocks: List<Long>, val busyNs: Long,
                       val thoughts: Int, val thinkNs: Long, val ahead: Int, val queryNs: Long, val slowestQueryNs: Long)

    private fun play(lib: LearnLibraries.Lib, seed: Long, g: Int, tuning: CpuTuning, background: Boolean, scale: Float,
                     driver: Timed, thinkPool: Timed): Game {
        val duel = DeepGoldenDigest.duel(lib, seed, g)
        val state = GameSetup.build(
            duel.library, duel.deck0, "A", duel.deck1, "B", firstPlayer = duel.first,
            random = kotlin.random.Random(duel.seed),
            newUid = run { var n = 0; { "c" + (n++).toString().padStart(3, '0') } }
        )
        val thinker = if (background) CpuThinker.on(thinkPool.dispatcher) else CpuThinker.INLINE
        val router = Router()
        val engine = GameEngine(state, router, kotlin.random.Random(duel.seed * 31 + 7))
        val cpus = Array(2) { AiController(engine, it, 350L, pacer = {}, pauseScale = { scale }, tuning = tuning, thinker = thinker) }
        router.seats = Array(2) { AiInteraction(state, it, tuning, thinker) }
        driver.reset()
        thinkPool.reset()
        val t0 = System.nanoTime()
        runBlocking(driver.dispatcher) {
            var stuck = 0
            while (!state.finished && state.turn <= duel.maxTurns) {
                val turn = state.turn
                val player = state.turnPlayerIndex
                cpus[player].playTurn()
                if (!state.finished && state.turn == turn && state.turnPlayerIndex == player) {
                    if (++stuck > 2) break
                } else stuck = 0
            }
        }
        val wall = (System.nanoTime() - t0) / 1e6
        return Game(com.cardforge.learn.CpuSelfPlay.logDigest(state), state.turn, wall, driver.runs.toList(), driver.busy,
            thinkPool.runs.size, thinkPool.busy, cpus.sumOf { it.aheadUsed },
            cpus.sumOf { it.queryNanos }, cpus.maxOf { it.slowestQueryNanos })
    }

    private fun pct(sorted: List<Long>, p: Double): Long = if (sorted.isEmpty()) 0 else sorted[((sorted.size - 1) * p).toInt()]
    private fun ms(ns: Long) = "%.1f".format(ns / 1e6)

    @Test
    fun measure() {
        val out = System.getenv("CPU_THINK_MEASURE")
        assumeTrue("CPU_THINK_MEASURE not set", out != null)
        val libs = (System.getenv("CPU_THINK_LIBS") ?: "starter,effects,burn").split(",")
        val games = System.getenv("CPU_THINK_GAMES")?.toInt() ?: 6
        val pace = System.getenv("CPU_THINK_PACE")?.toFloat()
        val scale = pace ?: 1e9f
        val seed = System.getenv("CPU_THINK_SEED")?.toLong() ?: 9_700_001L
        val text = StringBuilder()
        fun line(s: String) { println(s); text.appendLine(s); File(out!!).writeText(text.toString()) }
        line("# driving-thread blocks during CPU turns (ms). pauseMillis 350, pauseScale $scale, seeds $seed.., $games games per cell")
        line("# lib depth mode | games turns | block max (worst game) / median of game max / p99 / p999 of all blocks | driver busy per turn | thoughts per turn, think per turn | game wall s | ahead | cpu real-engine queries per turn, slowest | digests")
        Timed("duel-driver").use { driver ->
            Timed("cpu-thinker").use { pool ->
                // 温め（数えない）。
                play(LearnLibraries.byName("starter"), seed, 0, CpuTuning.NEUTRAL, false, scale, driver, pool)
                play(LearnLibraries.byName("starter"), seed, 0, CpuTuning.NEUTRAL, true, scale, driver, pool)
                for (name in libs) {
                    val lib = DeepLibraries.byName(name)
                    for ((label, depth) in listOf("OFF" to CpuDepth.OFF, "BATTLE" to CpuDepth.BATTLE)) {
                        val digests = HashMap<Boolean, List<Long>>()
                        for (background in listOf(false, true)) {
                            val results = (0 until games).map { g -> play(lib, seed + g, g, CpuTuning(depth = depth), background, scale, driver, pool) }
                            digests[background] = results.map { it.digest }
                            val all = results.flatMap { it.blocks }.sorted()
                            val gameMax = results.map { it.blocks.maxOrNull() ?: 0L }.sorted()
                            val turns = results.sumOf { it.turns }
                            line("$name $label ${if (background) "background" else "inline"} | ${results.size} $turns | " +
                                "${ms(gameMax.last())} / ${ms(gameMax[gameMax.size / 2])} / ${ms(pct(all, 0.99))} / ${ms(pct(all, 0.999))} | " +
                                "${ms(results.sumOf { it.busyNs } / turns)} | " +
                                "${"%.1f".format(results.sumOf { it.thoughts }.toDouble() / turns)}, ${ms(results.sumOf { it.thinkNs } / turns)} | " +
                                "${"%.2f".format(results.sumOf { it.wallMs } / 1000)} | ${results.sumOf { it.ahead }} | " +
                                "${ms(results.sumOf { it.queryNs } / turns)}, ${ms(results.maxOf { it.slowestQueryNs })} | " +
                                (if (background) (if (digests[true] == digests[false]) "same as inline" else "DIFFERENT") else ""))
                        }
                    }
                }
            }
        }
    }
}
