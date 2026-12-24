package com.cardforge

import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.tuned
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.learn.CpuTrainer
import com.cardforge.learn.TrainConfig
import com.cardforge.learn.TrainMethod
import com.cardforge.learn.LearnedCpu
import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDecisionWork
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * CPU の学習の大きな実験（a1）。ふだんの組では動かない（環境変数 LEARN_EXP で動かす。生成カードの自己対戦と同じ）。
 *
 *   LEARN_EXP=speed   LEARN_LIBS=starter,beatdown LEARN_GAMES=200 ./gradlew :app:testDebugUnitTest --tests com.cardforge.LearnExperimentTest
 *   LEARN_EXP=digest  LEARN_GAMES=300 LEARN_OUT=<file>      … 学んだことの無い CPU の対戦ログの要約を書き出す（変更の前後で比べる）
 *
 * 結果は LEARN_OUT（既定 build/learn-<exp>.txt）に書く。
 */
class LearnExperimentTest {

    private fun env(name: String) = System.getenv(name)

    @Test
    fun experiment() {
        val exp = env("LEARN_EXP")
        assumeTrue("LEARN_EXP not set", exp != null)
        val libs = (env("LEARN_LIBS") ?: LearnLibraries.NAMES.joinToString(",")).split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val games = env("LEARN_GAMES")?.toInt() ?: 100
        val out = File(env("LEARN_OUT") ?: "build/learn-$exp.txt")
        val report = StringBuilder()
        fun line(s: String) { report.appendLine(s); println(s) }
        when (exp) {
            "speed" -> for (name in libs) {
                val lib = LearnLibraries.byName(name)
                val t0 = System.nanoTime()
                var turns = 0L
                var unfinished = 0
                var w0 = 0
                for (g in 0 until games) {
                    val d = duel(lib, g.toLong() + 900_001L, g)
                    val r = CpuSelfPlay.play(d)
                    turns += r.turns
                    if (!r.finished) unfinished++
                    if (r.winner == 0) w0++
                }
                val s = (System.nanoTime() - t0) / 1e9
                line("$name games=$games sec=${"%.1f".format(s)} games/s=${"%.2f".format(games / s)} avgTurns=${"%.1f".format(turns.toDouble() / games)} unfinished=$unfinished seat0wins=$w0")
            }
            "digest" -> for (name in libs) {
                val lib = LearnLibraries.byName(name)
                // LEARN_TUNING：plain（いまの CPU の作り方）、default（既定の重みを別に作って渡す）、unrelated（デッキに無いカードの
                // 値だけを持つ調整値：カードの値を読む道を通るが、どのカードにも値は付かない）。どれも同じ要約になるはず。
                val seat = when (env("LEARN_TUNING") ?: "plain") {
                    "plain" -> CpuSelfPlay.PLAIN
                    "default" -> CpuSelfPlay.tuned(CpuTuning(CpuWeights(), emptyMap()))
                    "unrelated" -> CpuSelfPlay.tuned(CpuTuning(CpuWeights(), mapOf("no-such-card" to CpuCardValue(500.0, 500.0))))
                    else -> error("LEARN_TUNING")
                }
                for (g in 0 until games) {
                    val d = duel(lib, g.toLong() + 800_001L, g)
                    val r = CpuSelfPlay.play(d, seat, seat)
                    line("$name ${d.seed} ${r.digest} ${r.winner} ${r.turns}")
                }
            }
            "neutral" -> {
                // 学んだことの無い CPU が、いまの CPU と同じに打つことの確かめ：同じ種の対戦を、いまの作り方の CPU と、
                // 調整値を通す CPU（デッキに無いカードの値だけを持つ：値を読む道を通るが、どのカードにも値は付かない。重みは
                // 既定を別に作ったもの）で打ち、ログの要約を比べる。いまの作り方の要約は LEARN_OUT に書く（変更前のコードの
                // 要約と比べる）。
                val odd = CpuSelfPlay.tuned(CpuTuning(CpuWeights(), mapOf("no-such-card" to CpuCardValue(500.0, 500.0))))
                var differ = 0
                var n = 0
                for (name in libs) {
                    val lib = LearnLibraries.byName(name)
                    for (g in 0 until games) {
                        val d = duel(lib, g.toLong() + 800_001L, g)
                        val a = CpuSelfPlay.play(d)
                        val b = CpuSelfPlay.play(d, odd, odd)
                        n++
                        if (a.digest != b.digest) { differ++; println("neutral differ $name ${d.seed}") }
                        line("$name ${d.seed} ${a.digest} ${a.winner} ${a.turns}")
                    }
                }
                println("neutral games=$n differ=$differ")
                File(out.path + ".summary").writeText("neutral games=$n differ=$differ\n")
            }
            "repeat" -> for (name in libs) {
                // 同じ種の対戦を同じ JVM の中で2回打ち、ログの要約が同じかを数える（決まった打ち方の確かめ）。
                val lib = LearnLibraries.byName(name)
                var differ = 0
                for (g in 0 until games) {
                    val d = duel(lib, g.toLong() + 800_001L, g)
                    val a = CpuSelfPlay.play(d)
                    val b = CpuSelfPlay.play(d)
                    if (a.digest != b.digest) { differ++; line("$name differ seed=${d.seed}") }
                }
                line("$name repeat games=$games differ=$differ")
            }
            "trace" -> for (name in libs) {
                // 1局のログ全体を書き出す（LEARN_TRACE_SEED の局。2つの JVM の結果を比べて、食い違う最初の行を探す）。
                val lib = LearnLibraries.byName(name)
                val target = env("LEARN_TRACE_SEED")!!.toLong()
                for (g in 0 until games) {
                    val d = duel(lib, g.toLong() + 800_001L, g)
                    if (d.seed != target) { if (env("LEARN_TRACE_ALL") == "1") CpuSelfPlay.play(d); continue }
                    val obs = object : com.cardforge.learn.SelfPlayObserver {
                        override fun ended(state: com.cardforge.game.GameState) {
                            state.logEntries.forEach { e -> line("T${e.turn} ${e.actor} ${e.kind} ${e.text}") }
                        }
                    }
                    val seat = SeatFactory { engine, state, seat, _ ->
                        val c = AiController(engine, seat)
                        c.onDecision = { what, cards ->
                            val w = c.work.perDecision.lastOrNull()
                            line("decision T${state.turn} P$seat $what ${cards.joinToString(",") { it?.card?.name ?: "-" }} sims=${w?.sims} work=${w?.whatIfWork} reads=${w?.scoreReads} units=${w?.scoreUnits} snap=${androidx.compose.runtime.snapshots.Snapshot.current.id}")
                        }
                        SelfPlaySeat(c, AiInteraction(state, seat))
                    }
                    CpuSelfPlay.play(d, seat, seat, observer = obs)
                }
            }
            "train" -> for (name in libs) train(LearnLibraries.byName(name), ::line)
            "timing" -> for (name in libs) timing(LearnLibraries.byName(name), games, ::line)
            "concurrent" -> for (name in libs) {
                // 学習を別のスレッドで回しながら対戦すると、対戦の CPU の手が変わるか（「もしも」の手間をスナップショットの
                // 番号で数えているため、ほかのスレッドのスナップショットが数に入る）。同じ局を、1人で打ったときと、別のスレッドで
                // 対戦を回しながら打ったときで比べる。
                val lib = LearnLibraries.byName(name)
                val alone = (0 until games).map { g -> CpuSelfPlay.play(duel(lib, g.toLong() + 800_001L, g)).digest }
                val stop = java.util.concurrent.atomic.AtomicBoolean(false)
                val other = Thread {
                    var g = 0
                    while (!stop.get()) { CpuSelfPlay.play(duel(lib, 5_000_000L + g, g)); g++ }
                }
                other.start()
                val together = (0 until games).map { g -> CpuSelfPlay.play(duel(lib, g.toLong() + 800_001L, g)).digest }
                stop.set(true); other.join()
                line("$name concurrent games=$games differ=${alone.indices.count { alone[it] != together[it] }}")
            }
            "lookahead" -> for (name in libs) {
                // 先読みの幅だけを変えた CPU（学習なし）と、学ぶ前の CPU。広げる：試す手 16・発動の候補 10・手間の上限 2 倍。
                // 狭める：試す手 4・発動の候補 3。
                val lib = LearnLibraries.byName(name)
                val wide = CpuSelfPlay.tuned(CpuTuning(lookAhead = 16, activationSims = 10, workScale = 2))
                val narrow = CpuSelfPlay.tuned(CpuTuning(lookAhead = 4, activationSims = 3))
                line(LearnEval.mirrored("$name lookahead-wide", lib.library, lib.trainDecks, wide, CpuSelfPlay.PLAIN, games, 200_001L).line())
                line(LearnEval.mirrored("$name lookahead-narrow", lib.library, lib.trainDecks, narrow, CpuSelfPlay.PLAIN, games, 200_001L).line())
            }
            "variants" -> for (name in libs) {
                // 重みを大きく変えた CPU（学習なし）と、学ぶ前の CPU。重みでどれだけ強さが動くか（学習で動かせる幅の目安）。
                val lib = LearnLibraries.byName(name)
                val variants = listOf(
                    "aggressive" to CpuWeights(turnDamage = 1.3, incoming = 0.2, minGain = 0.0, trapHold = 300.0, negateAt = 450.0, lastNegateAt = 600.0),
                    "defensive" to CpuWeights(turnDamage = 0.5, incoming = 1.0, minGain = 60.0),
                    "cardsCheap" to CpuWeights(handCard = 150.0, zoneCard = 150.0),
                    "monstersDear" to CpuWeights(monster = 1.5, oppLife = 0.8)
                )
                for ((label, w) in variants) {
                    val seat = CpuSelfPlay.tuned(CpuTuning(w))
                    line(LearnEval.mirrored("$name variant-$label", lib.library, lib.trainDecks, seat, CpuSelfPlay.PLAIN, games, 200_001L).line())
                }
            }
            "evalmodel" -> for (name in libs) {
                // 保存した学んだこと（LEARN_MODELS/<lib>-<LEARN_MODEL_TAG>.json）を、新しい種（LEARN_EVAL_SEED、既定 210001）で
                // もう一度比べる（幅の広い結果を確かめる）。
                val lib = LearnLibraries.byName(name)
                val model = LearnedCpu.decode(File(env("LEARN_MODELS")!!, "$name-${env("LEARN_MODEL_TAG")}.json").readText())
                val seat = CpuSelfPlay.tuned(model.tuningFor(lib.library))
                val seed = env("LEARN_EVAL_SEED")?.toLong() ?: 210_001L
                if (env("LEARN_OTHER") == "1") {
                    // 合わない相手：学んだ CPU（または学ぶ前の CPU）は A・B、相手はいつも学ぶ前の CPU でデッキ C（同じ種）。
                    line(LearnEval.mirrored("$name evalmodel mismatchC trained", lib.library, lib.trainDecks, seat, CpuSelfPlay.PLAIN, games, 300_001L, other = lib.otherDeck).line())
                    line(LearnEval.mirrored("$name evalmodel mismatchC untrained", lib.library, lib.trainDecks, CpuSelfPlay.PLAIN, CpuSelfPlay.PLAIN, games, 300_001L, other = lib.otherDeck).line())
                } else {
                    line(LearnEval.mirrored("$name evalmodel ${env("LEARN_MODEL_TAG")} seed=$seed", lib.library, lib.trainDecks, seat, CpuSelfPlay.PLAIN, games, seed).line())
                }
            }
            "guess" -> for (name in libs) {
                // デッキを知っている型だけ（学習なし）：見えないモンスターの攻守を、相手のデッキ（学習の2つ）の中身から見込む。
                val lib = LearnLibraries.byName(name)
                val g = com.cardforge.learn.LearnedGuess.fromDecks(lib.library, lib.trainDecks)!!
                val seat = CpuSelfPlay.tuned(CpuTuning(guess = com.cardforge.game.CpuGuess(g.atk, g.def, g.attacker)))
                line(LearnEval.mirrored("$name guessOnly $g", lib.library, lib.trainDecks, seat, CpuSelfPlay.PLAIN, games, 200_001L).line())
            }
            else -> error("unknown LEARN_EXP=$exp")
        }
        out.parentFile?.mkdirs()
        out.writeText(report.toString())
    }

    /**
     * 学習して、学習の対戦数ごとに学ぶ前の CPU と鏡の対戦で比べる。
     *   LEARN_METHOD=value|spsa|exploit  LEARN_BUDGETS=25,50,…  LEARN_CURVE_GAMES（途中の確かめの局数）
     *   LEARN_FINAL_GAMES（最後の確かめの局数）  LEARN_MISMATCH_GAMES（デッキ C を相手にした確かめ。0 で打たない）
     *   LEARN_GATE（王者を替える前の確かめの局数）  LEARN_WEIGHTS=1（重みも学ぶ）  LEARN_CARDS=0（カードの値を学ばない）
     *   LEARN_SEED  LEARN_MODELS（学んだことを書き出すディレクトリ）
     */
    private fun train(lib: LearnLibraries.Lib, line: (String) -> Unit) {
        val method = TrainMethod.valueOf((env("LEARN_METHOD") ?: "value").uppercase())
        val budgets = (env("LEARN_BUDGETS") ?: "25,50,100,200,400,800").split(",").map { it.trim().toInt() }
        val curveGames = env("LEARN_CURVE_GAMES")?.toInt() ?: 200
        val finalGames = env("LEARN_FINAL_GAMES")?.toInt() ?: 1000
        val mismatchGames = env("LEARN_MISMATCH_GAMES")?.toInt() ?: 0
        val cfg = TrainConfig(
            method = method,
            seed = env("LEARN_SEED")?.toLong() ?: 1L,
            gateGames = env("LEARN_GATE")?.toInt() ?: 0,
            learnWeights = env("LEARN_WEIGHTS") == "1",
            learnCards = env("LEARN_CARDS") != "0",
            refreshEvery = env("LEARN_REFRESH")?.toInt() ?: 20,
            deckKnowledge = env("LEARN_DECKS_KNOWN") == "1",
            spsaGateEvery = env("LEARN_GATE_EVERY")?.toInt() ?: 40
        )
        val models = env("LEARN_MODELS")?.let { File(it).also { d -> d.mkdirs() } }
        val tag = "${lib.name} ${method.name.lowercase()} decksKnown=${if (cfg.deckKnowledge) 1 else 0} gate=${cfg.gateGames} w=${if (cfg.learnWeights) 1 else 0} c=${if (cfg.learnCards) 1 else 0} seed=${cfg.seed}"
        // LEARN_OPPONENT：ユーザーの代わりの決まった相手（(c) の確かめ）。aggressive は攻めに偏った CPU（このターンの打点を重く、
        // 受ける損を軽く、得の小さい手も打つ）。学んだ CPU の強さは、この相手との勝率で、学ぶ前の CPU と比べる。
        val standIn = when (env("LEARN_OPPONENT")) {
            null, "" -> null
            "aggressive" -> CpuSelfPlay.tuned(CpuTuning(CpuWeights(turnDamage = 1.3, incoming = 0.2, minGain = 0.0, trapHold = 300.0, negateAt = 450.0, lastNegateAt = 600.0)))
            "lookahead" -> CpuSelfPlay.tuned(CpuTuning(lookAhead = 16, activationSims = 10, workScale = 2))
            else -> error("LEARN_OPPONENT")
        }
        val trainer = CpuTrainer(lib.library, lib.trainDecks, cfg, opponent = standIn)
        var trainNanos = 0L
        val evalSeed = 200_001L
        for (b in budgets) {
            val t0 = System.nanoTime()
            trainer.step(b - trainer.state.games)
            trainNanos += System.nanoTime() - t0
            val model = trainer.model
            models?.let { File(it, "${lib.name}-${method.name.lowercase()}-${cfg.seed}-$b.json").writeText(LearnedCpu.encode(model)) }
            val n = if (b == budgets.last()) finalGames else curveGames
            if (n <= 0) continue
            val tuned = CpuSelfPlay.tuned(model.tuningFor(lib.library))
            val r = LearnEval.mirrored("$tag train=${trainer.state.games}", lib.library, lib.trainDecks, tuned, standIn ?: CpuSelfPlay.PLAIN, n, evalSeed)
            line(r.line() + " accepted=${trainer.state.accepted} rejected=${trainer.state.rejected} cards=${model.cards.size} " +
                "weights=${model.weights.entries.joinToString(",") { "${it.key}:${"%.2f".format(it.value)}" }} " +
                "trainGamesPerSec=${"%.2f".format(trainer.state.games / (trainNanos / 1e9))}")
        }
        if (standIn != null) {
            val u = LearnEval.mirrored("$tag untrained vs standIn", lib.library, lib.trainDecks, CpuSelfPlay.PLAIN, standIn, finalGames, evalSeed)
            line(u.line())
        }
        if (mismatchGames > 0) {
            val tuned = CpuSelfPlay.tuned(trainer.model.tuningFor(lib.library))
            val t = LearnEval.mirrored("$tag mismatchC trained", lib.library, lib.trainDecks, tuned, CpuSelfPlay.PLAIN, mismatchGames, 300_001L, other = lib.otherDeck)
            val u = LearnEval.mirrored("$tag mismatchC untrained", lib.library, lib.trainDecks, CpuSelfPlay.PLAIN, CpuSelfPlay.PLAIN, mismatchGames, 300_001L, other = lib.otherDeck)
            line(t.line())
            line(u.line())
        }
        val top = trainer.model.cards.sortedByDescending { kotlin.math.abs(it.field) + kotlin.math.abs(it.hand) }.take(8)
        line("$tag top cards: " + top.joinToString("; ") { c ->
            val d = lib.library.card(c.id)
            "${d?.name}(${d?.kind} ${d?.atk}/${d?.def}) field=${"%.0f".format(c.field)} hand=${"%.0f".format(c.hand)} seen=${c.seen}"
        })
    }

    /**
     * 1回の判断の手間と時間（学んだ CPU と学ぶ前の CPU）。LEARN_MODEL（学んだことのファイル）が無ければ、カードの値を
     * でたらめに付けた CPU（値を読む道の重さだけを見る）。
     */
    private fun timing(lib: LearnLibraries.Lib, games: Int, line: (String) -> Unit) {
        val model = env("LEARN_MODEL")?.let { LearnedCpu.decode(File(it).readText()) }
        val tuning = model?.tuningFor(lib.library) ?: run {
            val rng = kotlin.random.Random(5)
            CpuTuning(CpuWeights(), lib.library.cards.associate { it.id to CpuCardValue(rng.nextDouble(-500.0, 500.0), rng.nextDouble(-300.0, 300.0)) })
        }
        for ((label, t) in listOf("untrained" to CpuTuning.NEUTRAL, "trained" to tuning)) {
            val works = ArrayList<CpuDecisionWork>()
            val seat = SeatFactory { engine, state, seat, _ ->
                val c = AiController(engine, seat, tuning = t)
                val a = AiInteraction(state, seat, t)
                holder += c to a
                SelfPlaySeat(c, a)
            }
            val t0 = System.nanoTime()
            for (g in 0 until games) {
                holder.clear()
                CpuSelfPlay.play(duel(lib, g.toLong() + 400_001L, g), seat, seat)
                for ((c, a) in holder) { works += c.work.perDecision; works += a.work.perDecision }
            }
            val sec = (System.nanoTime() - t0) / 1e9
            val micros = works.map { it.micros }.sorted()
            val sims = works.map { it.sims }.sorted()
            val queries = works.map { it.queries }.sorted()
            fun <T> pct(l: List<T>, p: Int) = l[minOf(l.size - 1, l.size * p / 100)]
            line("${lib.name} $label games=$games decisions=${works.size} games/s=${"%.2f".format(games / sec)} " +
                "ms median=${"%.3f".format(pct(micros, 50) / 1000.0)} p99=${"%.1f".format(pct(micros, 99) / 1000.0)} max=${"%.1f".format(micros.last() / 1000.0)} " +
                "whatIfs p99=${pct(sims, 99)} max=${sims.last()} queries p99=${pct(queries, 99)} max=${queries.last()}")
        }
    }

    private val holder = ArrayList<Pair<AiController, AiInteraction>>()

    /** 種 [seed] の1局：デッキは学習用の2つ（A と B）を、[g] で席を入れ替えて。先攻も [g] で入れ替える。 */
    private fun duel(lib: LearnLibraries.Lib, seed: Long, g: Int): SelfPlayDuel {
        val (a, b) = lib.trainDecks
        val swap = g % 2 == 1
        return SelfPlayDuel(lib.library, if (swap) b else a, if (swap) a else b, seed, first = (g / 2) % 2)
    }
}
