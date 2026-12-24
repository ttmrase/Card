package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuDecisionWork
import com.cardforge.game.CpuKnowledge
import com.cardforge.game.CpuKnowledgeLevel
import com.cardforge.game.CpuTuning
import com.cardforge.game.GameEngine
import com.cardforge.game.GameSetup
import com.cardforge.game.Interaction
import com.cardforge.game.PromptInfo
import com.cardforge.learn.CpuLearningFile
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.CpuTrainer
import com.cardforge.learn.LearnedCpu
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.learn.TrainConfig
import com.cardforge.learn.TrainMethod
import com.cardforge.learn.knowing
import com.cardforge.model.Deck
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 情報を増やした CPU で学習が伸びるかの実験（a2）。ふだんの組では動かない（環境変数 A2_EXP で動かす）。
 *
 *   A2_EXP=cell   A2_LIB=starter A2_LEVEL=K2 [A2_TRAIN_SEED=1 A2_TRAIN_GAMES=1600 A2_EVAL_GAMES=1008 A2_EVAL_SEED=8200001
 *                 A2_CELLS=ii,iii,i A2_MODELS=<dir>]   … 段階 K で学び（両方の席が K）、(i)(ii)(iii) を鏡の対戦で比べる
 *   A2_EXP=eval   A2_LIB A2_T=<席> A2_B=<席> A2_EVAL_GAMES A2_EVAL_SEED   … 2つの CPU を鏡の対戦で比べる
 *   A2_EXP=share  A2_LIB A2_LEVELS=K1,K2,K3 A2_GAMES=24                   … 本物の対戦の局面で、K0 と違う手を選ぶ割合
 *   A2_EXP=timing A2_LIB A2_LEVELS=K0,K1,K2,K3 A2_GAMES=40                … 段階ごとの1回の判断の手間と時間
 *
 * 席の書き方：plain（いまの CPU）、K0〜K3（学ぶ前の CPU を段階 K で）、<学んだことのファイル>@K2（学んだ CPU を段階 K で。
 * ファイルは LearnedCpu の JSON か cpu-learning.json）。結果は A2_OUT に1行ずつ足していく。
 *
 * 種：確かめ 8,200,001〜（もう1組は 8,300,001〜）、局面 8,400,001〜、手間 8,500,001〜。学習の種は TrainConfig のとおり
 * 10 億以上（a1・レビューの種とは重ならない：a1 は 200,001・210,001・300,001・400,001・500,000・800,001・900,001、レビューは
 * 7,300,001〜7,900,001）。
 */
class KnowledgeExperimentTest {

    private fun env(name: String) = System.getenv(name)
    private val out by lazy { File(env("A2_OUT") ?: "build/a2-${env("A2_EXP")}.txt").also { it.parentFile?.mkdirs() } }
    private fun line(s: String) { println(s); out.appendText(s + "\n") }

    @Test
    fun experiment() {
        val exp = env("A2_EXP")
        assumeTrue("A2_EXP not set", exp != null)
        when (exp) {
            "cell" -> cell()
            "eval" -> {
                val lib = LearnLibraries.byName(env("A2_LIB")!!)
                val t = env("A2_T")!!; val b = env("A2_B") ?: "plain"
                eval("eval ${lib.name} T=$t B=$b", lib, seat(t, lib), seat(b, lib))
            }
            "share" -> share()
            "timing" -> timing()
            else -> error("A2_EXP=$exp")
        }
    }

    private fun level(s: String) = CpuKnowledgeLevel.valueOf(s.trim().uppercase())

    /** 席の書き方（このクラスの頭）。 */
    private fun seat(spec: String, lib: LearnLibraries.Lib): SeatFactory {
        if (spec == "plain") return CpuSelfPlay.PLAIN
        val at = spec.lastIndexOf('@')
        val k = level(if (at >= 0) spec.substring(at + 1) else spec)
        val tuning = if (at >= 0) model(File(spec.substring(0, at))).tuningFor(lib.library) else CpuTuning.NEUTRAL
        return CpuSelfPlay.knowing(tuning, k)
    }

    private fun model(f: File): LearnedCpu {
        val text = f.readText()
        return if (text.contains("\"trainer\"") || text.contains("\"enabled\"")) CpuLearningFile.decode(text).model else LearnedCpu.decode(text)
    }

    private fun eval(label: String, lib: LearnLibraries.Lib, t: SeatFactory, b: SeatFactory): LearnEval.Result {
        val games = env("A2_EVAL_GAMES")?.toInt() ?: 1008
        val seed = env("A2_EVAL_SEED")?.toLong() ?: 8_200_001L
        val t0 = System.nanoTime()
        val r = LearnEval.mirrored(label, lib.library, lib.trainDecks, t, b, games, seed)
        line(r.line() + " seed=$seed sec=${"%.0f".format((System.nanoTime() - t0) / 1e9)} load=${load()}")
        // 1局ずつの結果（組を単位にした幅・2つの組の差の幅を、あとで計算し直せるように）：A2_OUT に .games を付けたファイル。
        File(out.path + ".games").appendText(r.perGame.joinToString("") { "$label seed=$seed\t$it\n" })
        return r
    }

    private fun load(): String = runCatching { File("/proc/loadavg").readText().split(" ").take(3).joinToString("/") }.getOrDefault("?")

    // ---- (i)(ii)(iii) の1つの組 ------------------------------------------------------------------------------------

    private fun cell() {
        val lib = LearnLibraries.byName(env("A2_LIB")!!)
        val k = level(env("A2_LEVEL")!!)
        val seed = env("A2_TRAIN_SEED")?.toLong() ?: 1L
        val budget = env("A2_TRAIN_GAMES")?.toInt() ?: 1600
        val dir = File(env("A2_MODELS") ?: "build/a2-models").also { it.mkdirs() }
        val cells = (env("A2_CELLS") ?: "ii,iii,i").split(",").map { it.trim() }
        val file = File(dir, "${lib.name}-$k-s$seed-$budget.json")
        if (cells.any { it != "i" } && !file.exists()) {
            // 学習の設定は、レビューが正した方法（CpuLearning の既定）：SPSA、重みとカードの値、王者の確かめ 24 局、40 組ごと。
            val cfg = TrainConfig(method = TrainMethod.SPSA, seed = seed, gateGames = 24, learnWeights = true, learnCards = true, spsaGateEvery = 40)
            val trainer = CpuTrainer(lib.library, lib.trainDecks, cfg, knowledge = k)
            val t0 = System.nanoTime()
            var done = 0
            while (done < budget) {
                done += trainer.step(minOf(100, budget - trainer.state.games))
                println("  train ${lib.name} $k s$seed games=${trainer.state.games} accepted=${trainer.state.accepted} rejected=${trainer.state.rejected}")
                if (trainer.state.games >= budget) break
            }
            val sec = (System.nanoTime() - t0) / 1e9
            file.writeText(LearnedCpu.encode(trainer.model))
            val m = trainer.model
            line("train ${lib.name} $k seed=$seed games=${trainer.state.games} accepted=${trainer.state.accepted} rejected=${trainer.state.rejected} " +
                "sec=${"%.0f".format(sec)} games/s=${"%.2f".format(trainer.state.games / sec)} load=${load()} cards=${m.cards.size} " +
                "weights=${m.weights.entries.joinToString(",") { "${it.key}:${"%.3f".format(it.value)}" }}")
        }
        val trained = if (file.exists()) CpuSelfPlay.knowing(model(file).tuningFor(lib.library), k) else null
        val untrainedK = CpuSelfPlay.knowing(CpuTuning.NEUTRAL, k)
        for (c in cells) when (c) {
            "i" -> eval("cell ${lib.name} $k (i) untrained-$k vs untrained-K0", lib, untrainedK, CpuSelfPlay.PLAIN)
            "ii" -> eval("cell ${lib.name} $k (ii) trained-$k-s$seed vs untrained-$k", lib, trained!!, untrainedK)
            "iii" -> eval("cell ${lib.name} $k (iii) trained-$k-s$seed vs untrained-K0", lib, trained!!, CpuSelfPlay.PLAIN)
            else -> error("cell $c")
        }
    }

    // ---- 手が変わる割合 --------------------------------------------------------------------------------------------

    /** 席1の CPU の答え（問い合わせ）を [log] に記録する。[before] は答える前に呼ぶ（K1 の覚えを、本物の CPU と同じ時に改める）。 */
    private class Recording(val inner: Interaction, var log: MutableList<String>, val before: () -> Unit) : Interaction {
        private fun ids(l: List<CardInstance>) = l.joinToString(",") { if (it.card.isToken) "token:" + it.card.name else it.uid }
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            before(); val a = inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
            log += "cards ${info.purpose} [${ids(a)}]"; return a
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? {
            val a = inner.chooseZone(playerIndex, prompt, freeZones); log += "zone $a"; return a
        }
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            before(); val a = inner.confirm(playerIndex, prompt, info); log += "confirm ${info.purpose} $a"; return a
        }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            before(); val a = inner.chooseOption(playerIndex, prompt, options, info); log += "option ${info.purpose} $a"; return a
        }
        override suspend fun notify(playerIndex: Int, message: String) = inner.notify(playerIndex, message)
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
        override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) = inner.noChoiceWindow(playerIndex, prompt, info)
    }

    private class Router : Interaction {
        val seats = arrayOfNulls<Interaction>(2)
        private fun of(p: Int) = seats[if (p == 1) 1 else 0]!!
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = of(playerIndex).chooseOption(playerIndex, prompt, options, info)
        override suspend fun notify(playerIndex: Int, message: String) = of(playerIndex).notify(playerIndex, message)
        override fun skipsResponses(playerIndex: Int) = of(playerIndex).skipsResponses(playerIndex)
        override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).noChoiceWindow(playerIndex, prompt, info)
    }

    /**
     * 1局を、席0・席1とも K0 の CPU で打つ（[CpuSelfPlay.play] と同じ作り方なので、同じ対戦になる）。[switchAt] のターン
     * （そのターンだけ）は、席1を段階 [level] の CPU にして打ち、そのターンの終わりで止める。席1の決めたこと（メインフェイズの手・
     * 攻撃・伏せ・問い合わせの答え）をターンごとに返す。K1 以上の覚えは、席1の K0 の CPU が考えるたびに改めておく（切り替えた
     * CPU が、それまでの対戦を見ていたのと同じに）。段階を盤面に覚えさせる（[CpuSight.register]）のは切り替えたときだけなので、
     * それまでの K0 の CPU の手は変わらない。
     */
    private fun playRecorded(
        lib: LearnLibraries.Lib, d0: Deck, d1: Deck, seed: Long, first: Int, switchAt: Int = -1,
        level: CpuKnowledgeLevel = CpuKnowledgeLevel.K0,
        /** 両方の席の CPU の調整値（学んだ CPU の局面で比べるとき。既定は学ぶ前の CPU）。 */
        base: CpuTuning = CpuTuning.NEUTRAL
    ): Map<Int, List<String>> {
        val state = GameSetup.build(
            lib.library, d0, "A", d1, "B", firstPlayer = first, random = kotlin.random.Random(seed),
            newUid = run { var n = 0; { "c" + (n++).toString().padStart(3, '0') } }
        )
        val perTurn = java.util.TreeMap<Int, MutableList<String>>()
        var current: MutableList<String> = ArrayList()
        val knowledge = if (switchAt >= 0) CpuKnowledge.forDuel(level, state, 1) else CpuKnowledge.STRICT
        val observe = { knowledge.observe(state, 1) }
        val router = Router()
        val engine = GameEngine(state, router, kotlin.random.Random(seed * 31 + 7))
        val c0 = AiController(engine, 0, tuning = base)
        val c1 = AiController(engine, 1, tuning = base)
        c1.onDecision = { what, cards -> observe(); current += "cpu $what " + cards.joinToString(",") { it?.uid ?: "direct" } }
        val a1 = Recording(AiInteraction(state, 1, base), current, observe)
        router.seats[0] = AiInteraction(state, 0, base)
        router.seats[1] = a1
        runBlocking {
            var stuck = 0
            while (!state.finished && state.turn <= SelfPlayDuel.DEFAULT_MAX_TURNS) {
                val turn = state.turn
                val player = state.turnPlayerIndex
                current = perTurn.getOrPut(turn) { ArrayList() }
                a1.log = current
                if (turn == switchAt) {
                    // この1ターンだけ、席1を段階 [level] の CPU にする。
                    val t = base.withKnowledge(knowledge)
                    val kc = AiController(engine, 1, tuning = t)
                    kc.onDecision = { what, cards -> current += "cpu $what " + cards.joinToString(",") { it?.uid ?: "direct" } }
                    router.seats[1] = Recording(AiInteraction(state, 1, t), current) {}
                    if (player == 1) kc.playTurn() else c0.playTurn()
                    break
                }
                if (player == 1) c1.playTurn() else c0.playTurn()
                if (!state.finished && state.turn == turn && state.turnPlayerIndex == player) {
                    if (++stuck > 2) break
                } else stuck = 0
            }
        }
        state.listener = null
        return perTurn
    }

    private fun share() {
        val lib = LearnLibraries.byName(env("A2_LIB")!!)
        val levels = (env("A2_LEVELS") ?: "K1,K2,K3").split(",").map { level(it) }
        val games = env("A2_GAMES")?.toInt() ?: 24
        val seed0 = env("A2_SHARE_SEED")?.toLong() ?: 8_400_001L
        // A2_SHARE_MODEL：学んだ CPU（ファイル）。両方の席がそれを K0 で打つ対戦の局面で、席1を段階 K にしたときの違い。
        val modelFile = env("A2_SHARE_MODEL")
        val baseTuning = modelFile?.let { model(File(it)).tuningFor(lib.library) } ?: CpuTuning.NEUTRAL
        val tag = modelFile?.let { " model=" + File(it).name } ?: ""
        val (dA, dB) = lib.trainDecks
        // 局面：K0 どうしの本物の対戦（デッキの組 A-B・B-A・A-A・B-B と先攻2通り）。
        val base = (0 until games).map { g ->
            val pairing = (g / 2) % 4
            val d0 = if (pairing == 0 || pairing == 2) dA else dB
            val d1 = when (pairing) { 0 -> dB; 1 -> dA; 2 -> dA; else -> dB }
            val duel = Triple(d0, d1, g % 2)
            duel to playRecorded(lib, d0, d1, seed0 + g, g % 2, base = baseTuning)
        }
        for (k in levels) {
            var decisions = 0; var differ = 0; var turns = 0; var turnsDiffer = 0
            val kinds = java.util.TreeMap<String, IntArray>()
            val t0 = System.nanoTime()
            for ((g, pair) in base.withIndex()) {
                val (duel, rec) = pair
                for ((turn, seq) in rec) {
                    if (seq.isEmpty()) continue
                    val other = playRecorded(lib, duel.first, duel.second, seed0 + g, duel.third, switchAt = turn, level = k, base = baseTuning)[turn].orEmpty()
                    turns++
                    val n = minOf(seq.size, other.size)
                    val at = (0 until n).firstOrNull { seq[it] != other[it] } ?: if (seq.size != other.size) n else null
                    val compared = if (at == null) seq.size else minOf(at + 1, seq.size)
                    decisions += compared
                    for (i in 0 until compared) {
                        val kind = seq[i].split(" ").take(2).joinToString(" ")
                        kinds.getOrPut(kind) { IntArray(2) }[0]++
                    }
                    if (at != null) {
                        differ++; turnsDiffer++
                        val kind = (seq.getOrNull(at) ?: other[at]).split(" ").take(2).joinToString(" ")
                        kinds.getOrPut(kind) { IntArray(2) }[1]++
                        if (differ <= 6) println("  differ ${lib.name} $k game=$g turn=$turn at=$at K0='${seq.getOrNull(at)}' $k='${other.getOrNull(at)}'")
                    }
                }
            }
            line("share ${lib.name} $k$tag games=$games turns=$turns turnsDiffer=$turnsDiffer decisions=$decisions differ=$differ " +
                "rate=${"%.4f".format(differ.toDouble() / maxOf(1, decisions))} sec=${"%.0f".format((System.nanoTime() - t0) / 1e9)} load=${load()} " +
                "byKind=" + kinds.entries.joinToString(";") { "${it.key.replace(' ', '_')}:${it.value[1]}/${it.value[0]}" })
        }
    }

    // ---- 1回の判断の手間 ------------------------------------------------------------------------------------------

    private fun timing() {
        val lib = LearnLibraries.byName(env("A2_LIB")!!)
        val levels = (env("A2_LEVELS") ?: "K0,K1,K2,K3").split(",").map { level(it) }
        val games = env("A2_GAMES")?.toInt() ?: 40
        val seed0 = env("A2_TIMING_SEED")?.toLong() ?: 8_500_001L
        val (dA, dB) = lib.trainDecks
        val works = levels.associateWith { ArrayList<CpuDecisionWork>() }
        val secs = HashMap<CpuKnowledgeLevel, Double>()
        // 段階ごとに同じ種の対戦を交互に打つ（順番で時間が偏らないように）。
        for (g in 0 until games) {
            val order = if (g % 2 == 0) levels else levels.reversed()
            for (k in order) {
                val made = ArrayList<Pair<AiController, AiInteraction>>()
                val seat = SeatFactory { engine, state, s, _ ->
                    val t = CpuTuning.NEUTRAL.withKnowledge(CpuKnowledge.forDuel(k, state, s))
                    val c = AiController(engine, s, tuning = t); val a = AiInteraction(state, s, t)
                    made += c to a
                    SelfPlaySeat(c, a)
                }
                val t0 = System.nanoTime()
                CpuSelfPlay.play(SelfPlayDuel(lib.library, if (g % 4 < 2) dA else dB, if (g % 4 == 1 || g % 4 == 2) dA else dB, seed0 + g, g % 2), seat, seat)
                secs[k] = (secs[k] ?: 0.0) + (System.nanoTime() - t0) / 1e9
                for ((c, a) in made) { works[k]!!.addAll(c.work.perDecision); works[k]!!.addAll(a.work.perDecision) }
            }
        }
        for (k in levels) {
            val w = works[k]!!
            fun <T : Comparable<T>> pct(l: List<T>, p: Int) = l.sorted()[minOf(l.size - 1, l.size * p / 100)]
            val ms = w.map { it.micros / 1000.0 }
            line("timing ${lib.name} $k games=$games decisions=${w.size} games/s=${"%.2f".format(games / secs[k]!!)} load=${load()} " +
                "ms median=${"%.3f".format(pct(ms, 50))} p90=${"%.2f".format(pct(ms, 90))} p99=${"%.1f".format(pct(ms, 99))} max=${"%.1f".format(ms.maxOrNull() ?: 0.0)} " +
                "whatIfs p99=${pct(w.map { it.sims }, 99)} max=${w.maxOfOrNull { it.sims }} queries p99=${pct(w.map { it.queries }, 99)} max=${w.maxOfOrNull { it.queries }} " +
                "whatIfWork p99=${pct(w.map { it.whatIfWork }, 99)} max=${w.maxOfOrNull { it.whatIfWork }} scoreReads p99=${pct(w.map { it.scoreReads }, 99)} " +
                "scoreUnits p99=${pct(w.map { it.scoreUnits }, 99)}")
        }
    }

}
