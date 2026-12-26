package com.cardforge

import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.LearnedCpu
import com.cardforge.learn.SELF_PLAY_RUNNER
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.playSpec
import com.cardforge.learn.tuned
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 「CPUを鍛える」の計り（環境変数 TRAIN_EXP があるときだけ動く。ふだんの組では飛ばす）。
 *
 *   TRAIN_EXP=speed  TRAIN_LIBS=starter,burn TRAIN_WORKERS=1,3 TRAIN_SECONDS=60
 *       製品の鍛える回を TRAIN_SECONDS 秒ずつ打ち（確かめなし）、1 分あたりの鍛えた局を測る。続けて、王者を入れたファイルで
 *       確かめだけを OFF と BATTLE で TRAIN_SECONDS / 2 秒ずつ打ち、1 分あたりの確かめの局を測る。
 *   TRAIN_EXP=depth  TRAIN_DEPTH_LIBS=starter,traps TRAIN_DEPTH_GAMES=640,480 TRAIN_DEPTHS=OFF,BATTLE TRAIN_MODEL_<lib>=<file>
 *       深さ OFF で学んだ値（a2 の starter K0 種1、a1 の traps）を、学ぶ前の CPU と同じ深さで鏡の対戦（種 9,600,001〜）。
 *   出力は TRAIN_OUT（無ければ標準出力）に1行ずつ足す。
 */
class TrainingExperimentTest {

    private val exp: String? = System.getenv("TRAIN_EXP")

    /** 製品の決まりを載せない打ち方（f1 より前の鍛え方。比べるためのもの）。 */
    private val plainRunner = DuelRunner { library, spec, guard -> playSpec(library, spec, guard) { it } }

    private fun out(line: String) {
        println(line)
        System.getenv("TRAIN_OUT")?.let { File(it).appendText(line + "\n") }
    }

    private fun load(): String = runCatching { File("/proc/loadavg").readText().trim().split(" ").take(3).joinToString(" ") }.getOrDefault("?")

    private fun list(name: String, default: String) = (System.getenv(name) ?: default).split(',').map { it.trim() }.filter { it.isNotEmpty() }

    @Test
    fun speed() {
        assumeTrue(exp == "speed")
        val seconds = (System.getenv("TRAIN_SECONDS") ?: "60").toLong()
        // TRAIN_RUNNERS=product,plain：製品の決まりを載せた打ち方と、載せない打ち方を交互に（f1。同じ JVM で、負荷を揃える）。
        val runners = list("TRAIN_RUNNERS", "product").map { it to (if (it == "plain") plainRunner else SELF_PLAY_RUNNER) }
        val repeats = (System.getenv("TRAIN_REPEATS") ?: "1").toInt()
        for (name in list("TRAIN_LIBS", "starter,burn")) {
            val lib = LearnLibraries.byName(name)
            val library = lib.library.copy(decks = lib.trainDecks)
            for (w in list("TRAIN_WORKERS", "1,3").map { it.toInt() }) for (rep in 0 until repeats) for ((rname, runner) in runners) {
                val store = CpuTrainingStore(Files.createTempDirectory("speed").toFile())
                val s = CpuTrainingSession(library, store, TrainingRequest(seconds * 1000, CpuDepth.OFF, check = false), w,
                    TrainingSettings.PRODUCT, runner, TrainingClock.SYSTEM, GameLimits())
                val before = load()
                val p = runBlocking { s.run() }
                val perMin = p.trainingGames * 60_000.0 / p.elapsedMillis
                out("speed lib=$name runner=$rname rep=$rep workers=$w seconds=$seconds training=${p.trainingGames} void=${p.voidGames} perMinute=${"%.1f".format(perMin)} " +
                    "rounds=${p.rounds} accepted=${p.accepted} phase=${p.phase} load=[$before]->[${load()}] bytes=${store.sizeBytes}")
            }
            if (System.getenv("TRAIN_NO_CHECK") == "1") continue
            // 確かめの速さ（王者に値を入れたファイルで、確かめだけ）。
            for (depth in listOf(CpuDepth.OFF, CpuDepth.BATTLE)) {
                val w = list("TRAIN_WORKERS", "1,3").map { it.toInt() }.max()
                val store = CpuTrainingStore(Files.createTempDirectory("speedc").toFile())
                val core = TrainingCore(library, library.decks, null, TrainingSettings.PRODUCT)
                val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.4 else 0.0 }
                store.update { CpuTrainingFile(trainer = core.snapshot.copy(current = x, champion = x, games = 1)) }
                val s = CpuTrainingSession(library, store, TrainingRequest(seconds * 500, depth, maxTrainingGames = 0), w,
                    TrainingSettings.PRODUCT, SELF_PLAY_RUNNER, TrainingClock.SYSTEM, GameLimits())
                val before = load()
                val p = runBlocking { s.run() }
                out("check-speed lib=$name depth=${if (depth == CpuDepth.OFF) "OFF" else "BATTLE"} workers=$w games=${p.checkGames} groups=${p.checkGroups} " +
                    "perMinute=${"%.1f".format(p.checkGames * 60_000.0 / p.elapsedMillis)} phase=${p.phase} load=[$before]->[${load()}]")
            }
        }
    }

    /** 同じ 12 局（製品の最初の SPSA の組）を、1 本の糸で順に、続けて 3 本の糸で並べて打ち、1局ごとの時間を比べる。 */
    @Test
    fun scale() {
        assumeTrue(exp == "scale")
        for (name in list("TRAIN_LIBS", "burn")) {
            val lib = LearnLibraries.byName(name)
            val library = lib.library.copy(decks = lib.trainDecks)
            val core = TrainingCore(library, library.decks, null, TrainingSettings.PRODUCT)
            val work = core.next()
            val digests = HashMap<Int, LongArray>()
            var maxPrompts = 0
            var turns = 0
            fun one(g: com.cardforge.learn.GameSpec, i: Int, threads: Int): Long {
                val t = System.nanoTime()
                var prompts = 0
                val r = CpuSelfPlay.play(
                    com.cardforge.learn.SelfPlayDuel(library, g.deck0, g.deck1, g.seed, g.first, g.maxTurns),
                    CpuSelfPlay.tuned(g.seat0), CpuSelfPlay.tuned(g.seat1), guard = { prompts++ }
                )
                synchronized(digests) {
                    digests.getOrPut(threads) { LongArray(work.games.size) }[i] = r.digest
                    maxPrompts = maxOf(maxPrompts, prompts)
                    turns = maxOf(turns, r.turns)
                }
                return (System.nanoTime() - t) / 1_000_000
            }
            for (threads in list("TRAIN_THREADS", "1,3,1").map { it.toInt() }) {
                val times = LongArray(work.games.size)
                val next = java.util.concurrent.atomic.AtomicInteger(0)
                val before = load()
                val t0 = System.nanoTime()
                val ts = List(threads) {
                    Thread {
                        while (true) {
                            val i = next.getAndIncrement()
                            if (i >= work.games.size) break
                            times[i] = one(work.games[i], i, threads)
                        }
                    }.also { it.start() }
                }
                ts.forEach { it.join() }
                val wall = (System.nanoTime() - t0) / 1_000_000
                out("scale lib=$name threads=$threads wall=${wall}ms sum=${times.sum()}ms perGame=${times.joinToString(",")} load=[$before]->[${load()}]")
            }
            out("scale-prompts lib=$name maxPromptsPerGame=$maxPrompts maxTurns=$turns")
            // 1 本の糸と 3 本の糸で、同じ対戦になったか（「もしも」の手間は、ほかの糸のスナップショットの番号も数える：A1 の注意）。
            val ref = digests[1]
            for ((th, d) in digests) {
                if (ref == null || th == 1) continue
                out("scale-digests lib=$name threads=$th differ=${d.indices.count { d[it] != ref[it] }} of ${d.size}")
            }
        }
    }

    @Test
    fun depth() {
        assumeTrue(exp == "depth")
        val libs = list("TRAIN_DEPTH_LIBS", "starter,traps")
        val games = list("TRAIN_DEPTH_GAMES", "640,480").map { it.toInt() }
        for ((i, name) in libs.withIndex()) {
            val lib = LearnLibraries.byName(name)
            // 学んだ CPU のファイル（LearnedCpu の JSON）。a2 の starter K0 種1、a1 の traps（手引き p-cpu-train.md の 6.4）。
            val path = System.getenv("TRAIN_MODEL_$name") ?: error("TRAIN_MODEL_$name: the learned model file for $name")
            val model = LearnedCpu.decode(File(path).readText())
            val learned = model.tuningFor(lib.library)
            check(learned !== CpuTuning.NEUTRAL) { "model did not apply to $name" }
            for (d in list("TRAIN_DEPTHS", "OFF,BATTLE")) {
                val depth = if (d == "BATTLE") CpuDepth.BATTLE else CpuDepth.OFF
                val trained = CpuSelfPlay.tuned(learned.copy(depth = depth))
                val base = if (depth == CpuDepth.OFF) CpuSelfPlay.PLAIN else CpuSelfPlay.tuned(CpuTuning(depth = depth))
                val n = games.getOrElse(i) { games.last() }
                val before = load()
                val t = System.nanoTime()
                val r = LearnEval.mirrored("depth-$name-$d", lib.library, lib.trainDecks, trained, base, n, 9_600_001L)
                val secs = (System.nanoTime() - t) / 1e9
                // 製品の数え方（CheckTally：組を単位にした幅、1回目の判定は 97.5 %）でも。
                val tally = r.byGroup.values.fold(CheckTally()) { acc, g -> acc.plusGroup(g[0], g[1], 16) }.looked()
                val (lo, hi) = tally.interval(tally.alpha())
                val (g95lo, g95hi) = tally.interval(0.05)
                out(r.line() + " | product: verdict=${tally.verdict()} 97.5%=[${"%.3f".format(lo)},${"%.3f".format(hi)}] " +
                    "95%=[${"%.3f".format(g95lo)},${"%.3f".format(g95hi)}] seconds=${"%.0f".format(secs)} load=[$before]->[${load()}]")
            }
        }
    }
}
