package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuMemoryRule
import com.cardforge.game.CpuTuning
import com.cardforge.game.GameState
import com.cardforge.learn.CpuLearningFile
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.LearnedCpu
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlayObserver
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.ui.applyTo
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 速い CPU（f1：対戦の中の覚え・このターンに勝てるかの確かめ）の実験。ふだんの組では動かない（環境変数 F_EXP で動かす）。
 *
 *   F_EXP=eval F_LIB=<ライブラリ> F_A=<席> [F_B=plain] [F_GAMES=1008] [F_SEED=…] F_OUT=<ファイル> [F_SHADOW=1] [F_READS=1]
 *       … 鏡の対戦（16 局で1組：席 × 先攻 × デッキの組 A–B・B–A・A–A・B–B）。<ファイル>.log に1行の要約と、席ごとの自分の
 *       ターンの手間（「もしも」の数・盤面の状態を読んだ数・本物のエンジンへの問い合わせの数）と時間、<ファイル>.games に1局
 *       ずつ（組・番号・A の席・先攻・組・W/L/D/U・ターン・ログの要約）、<ファイル>.times にターンごとの値。
 *       F_SHADOW=1 なら、A の席の覚えの影の確かめ（覚えが手を外した判断で、外さなければ何を選んだか）を <ファイル>.shadow に。
 *       F_READS=1 なら、盤面の状態を読んだ数を数える（両方の席で。時間には、どちらの席にも同じだけ見張りの手間が入る）。
 *
 * F_WARMUP=<n>（既定 1）：測る前に数えない対戦を n 局（JIT の温まりを、最初の局の A の席だけに負わせない）。
 *
 * 席：plain（いまの CPU）、mem=3（c1 で測った覚え）、mem=3+fin+own+low+gap4（決まりの守り。[rule]。数の守りは count）、depth=BATTLE、
 * values=<学んだ値のファイル>、product（製品の決まり）、race=<重さ>（デッキの残りの差。t1。0 で切る）、
 * turn=<1ターンの読みの手間>（ターンの山場の攻撃だけを読む：CLOSE の印、CpuDepth.BATTLE の読み、1つの判断と1ターンの手間の
 * 固い上限をこの値に。t1 の手順 A は turn=200000）、reading=FAST|NORMAL|BATTLE（設定の「CPU の読み」の段を当てる：ui の applyTo。
 * 段の中身は game/CpuProduct.kt の READING_*）、cand=<F|A|AALL|B|BALL|CHARD|S>[@<1ターンの手間の上限>]（d2 の読みの候補
 * （game/CpuReadingPlans.kt）を当てる。@ で上限を小さくしたもの：CpuReadingPlan.withTurnWork）。
 * lethal=<上限>|off（このターンに勝てるかの確かめ。[lethalRule]。製品の上で切るなら product,lethal=off）。
 * 「,」で左から重ねる。製品の上の候補は「product,cand=B」。
 */
class FastExperimentTest {
    private fun env(name: String) = System.getenv(name)
    private val out: File by lazy { File(env("F_OUT") ?: "build/f1-out.txt").also { it.parentFile?.mkdirs() } }
    private fun line(s: String) { println(s); File(out.path + ".log").appendText(s + "\n") }
    private fun load(): String = runCatching { File("/proc/loadavg").readText().split(" ").take(3).joinToString("/") }.getOrDefault("?")

    @Test
    fun experiment() {
        val exp = env("F_EXP")
        assumeTrue("F_EXP not set", exp != null)
        when (exp) {
            "eval" -> eval()
            else -> error("F_EXP=$exp")
        }
    }

    private fun lib(): LearnLibraries.Lib = FastLibraries.byName(env("F_LIB")!!)

    private fun model(f: File): LearnedCpu {
        val text = f.readText()
        return if (text.contains("\"trainer\"") || text.contains("\"enabled\"")) CpuLearningFile.decode(text).model else LearnedCpu.decode(text)
    }

    /** 席の CPU。 */
    class Spec(val label: String, val tuning: CpuTuning)

    private fun spec(text: String, lib: LearnLibraries.Lib): Spec {
        var t = CpuTuning.NEUTRAL
        for (part in text.split(",").map { it.trim() }.filter { it.isNotEmpty() }) {
            if (part == "plain") continue
            val k = part.substringBefore('=')
            val v = part.substringAfter('=', "")
            t = when (k) {
                "values" -> model(File(v)).tuningFor(lib.library).let { m -> t.copy(weights = m.weights, cards = m.cards) }
                "mem" -> t.copy(memory = rule(v))
                "lethal" -> t.copy(lethal = lethalRule(v))
                "product" -> com.cardforge.game.CpuProduct.compose(t)
                "race" -> t.copy(focus = t.focus.copy(deckRace = v.toDouble()))
                "depth" -> t.copy(depth = when (v) { "BATTLE" -> CpuDepth.BATTLE; "LIGHT" -> CpuDepth.LIGHT; "OFF" -> CpuDepth.OFF; else -> error(v) })
                "turn" -> t.copy(focus = t.focus.copy(turning = com.cardforge.game.CpuTurning(setOf(com.cardforge.game.TurningSign.CLOSE),
                    CpuDepth.BATTLE.copy(turnWork = v.toLong(), decisionWork = v.toLong()))))
                "reading" -> com.cardforge.data.CpuReading.valueOf(v).applyTo(t)
                "cand" -> {
                    val plan = com.cardforge.game.CpuReadingPlans.byId(v.substringBefore('@'))
                    (if ('@' in v) plan.withTurnWork(v.substringAfter('@').toLong()) else plan).applyTo(t)
                }
                else -> error("seat $k")
            }
        }
        return Spec(text, t)
    }

    companion object {
        /** このターンに勝てるかの確かめの決まり：「off」「2」「2+w200000+beat」（上限、状態を読む回数の上限、倒せる相手だけの足し算の上限）。 */
        fun lethalRule(v: String): com.cardforge.game.CpuLethalRule? {
            if (v == "off") return null
            val parts = v.split("+")
            var r = com.cardforge.game.CpuLethalRule(cap = parts[0].toInt())
            for (p in parts.drop(1)) r = when {
                p == "beat" -> r.copy(beatable = true)
                p.startsWith("w") -> r.copy(work = p.removePrefix("w").toLong())
                else -> error("lethal $p")
            }
            return r
        }

        /** 覚えの決まり：「3」「3+fin+own+low+gap4」。 */
        fun rule(v: String): CpuMemoryRule {
            val parts = v.split("+")
            var r = CpuMemoryRule(tries = parts[0].toInt())
            for (p in parts.drop(1)) r = when {
                p == "fin" -> r.copy(finisher = true)
                p == "own" -> r.copy(ownMonsters = true)
                p == "low" -> r.copy(lowLife = true)
                p.startsWith("gap") -> r.copy(retryGap = p.removePrefix("gap").toInt())
                p == "threat" -> r.copy(threat = true)
                p.startsWith("turn") -> r.copy(turningLife = p.removePrefix("turn").toInt())
                p == "count" -> r.copy(counts = true)
                p == "drop" -> r.copy(threatDrop = true)
                p == "reach" -> r.copy(reach = true)
                p == "choice" -> r.copy(choices = true)
                else -> error("rule $p")
            }
            return r
        }
    }

    /** 1つの席の手間と時間。自分のターンの考え（判断・候補の問い合わせ・自分のターンの答え）と、相手のターンの答え。 */
    class Probe {
        val think = ArrayList<Long>()     // 自分のターンの考え（µs）：判断＋答え＋手の候補の一覧の問い合わせ
        val wall = ArrayList<Long>()      // 自分のターンの全部（µs。エンジンの処理を含む。間は 0）
        val sims = ArrayList<Long>()      // 自分のターンの「もしも」の数
        val reads = ArrayList<Long>()     // 自分のターンの、「もしも」の中で盤面の状態を読んだ数（F_READS のときだけ）
        val queries = ArrayList<Long>()   // 自分のターンの、本物のエンジンへの問い合わせの数
        val list = ArrayList<Long>()      // 自分のターンの、手の候補の一覧を作る問い合わせの時間（µs）
        val answer = ArrayList<Long>()    // 相手のターンの答え1つの時間（µs）
        val lethal = ArrayList<Long>()    // 自分のターンの、このターンに勝てるかの確かめの「もしも」の数
        val lethalReads = ArrayList<Long>() // その「もしも」の中で盤面の状態を読んだ数
        val group = ArrayList<Long>()     // 自分のターンの、16 局の組の番号（組ごとの区間・組を引き直す p99 の幅のため）
        val deep = ArrayList<Long>()      // 自分のターンの、深い読み（d1 の読み・ターンの山場の読み）の手間（盤面の状態を読んだ数。reads にも入っている）
        val deepUs = ArrayList<Long>()    // 自分のターンの、深い読みの時間（µs。think にも入っている）
        val deepDec = ArrayList<Long>()   // 自分のターンの、深く読んだ判断の数
        val decs = ArrayList<Long>()      // 自分のターンの、CPU の判断の数（メインフェイズの手と攻撃。深く読んだ判断の割合のため）
        var deepStopped = 0L              // 手間の上限で使えなかった深い読み（判断の数）
        var lethalCut = 0L                // 勝てるかの確かめで、上限のために試さなかった手順が残った判断
        var lethalChecked = 0L            // 勝てるかを確かめた盤面
        var lethalReached = 0L            // そのうち、足し算の見込みが届いた盤面
        var lethalSpent = 0L              // 状態を読む回数の上限で、手順の途中でやめた判断
        var currentGroup = 0L
        var plans = 0L; var planGames = 0L
        private var lf = 0L; private var lr = 0L; private var gamePlans = 0L
        var skipped = 0L
        var worst = ""
        private var worstUs = -1L
        var c: AiController? = null
        var a: AiInteraction? = null
        private var cDec = 0; private var aDec = 0; private var runs = 0L; private var rd = 0L; private var q = 0L; private var ln = 0L; private var qn = 0L; private var t0 = 0L
        private var cSkip = 0L
        private var dw = 0L; private var dn = 0L; private var dd = 0L

        fun begin(c: AiController, a: AiInteraction) {
            this.c = c; this.a = a; cDec = 0; aDec = 0; runs = 0L; rd = 0L; q = 0L; ln = 0L; qn = 0L; lf = 0L; lr = 0L; t0 = System.nanoTime()
            dw = 0L; dn = 0L; dd = 0L
        }

        fun turn(own: Boolean, tag: String) {
            val c = c ?: return
            val a = a ?: return
            val now = System.nanoTime()
            val cNew = c.work.perDecision.drop(cDec)
            val aNew = a.work.perDecision.drop(aDec)
            val r = c.sandbox.runs + a.sandbox.runs
            val sr = c.sandbox.stateReads + a.sandbox.stateReads
            val qq = c.work.queries + a.work.queries
            if (own) {
                // 判断の時間（攻撃の判断は、攻撃の見通しの問い合わせを含む）＋答え＋手の候補の一覧（判断の外の問い合わせ）。
                val th = cNew.sumOf { it.micros } + aNew.sumOf { it.micros } + (c.listNanos - ln) / 1000
                think += th
                wall += (now - t0) / 1000
                sims += r - runs
                reads += sr - rd
                queries += qq - q
                list += (c.listNanos - ln) / 1000
                lethal += c.lethalStats[2] - lf
                lethalReads += c.lethalReads - lr
                group += currentGroup
                deep += c.deepStats.work - dw
                deepUs += (c.deepStats.nanos - dn) / 1000
                deepDec += c.deepStats.decisions - dd
                decs += cNew.size.toLong()
                if (th > worstUs) { worstUs = th; worst = "$tag thinkMs=${th / 1000}" }
            } else {
                for (d in aNew) answer += d.micros
            }
            cDec = c.work.perDecision.size; aDec = a.work.perDecision.size; runs = r; rd = sr; q = qq; ln = c.listNanos; lf = c.lethalStats[2]; lr = c.lethalReads; t0 = now
            dw = c.deepStats.work; dn = c.deepStats.nanos; dd = c.deepStats.decisions
        }

        /** 終わった対戦で、このターンに勝てる手順を見つけたか。 */
        var lastGamePlans = 0L

        fun end() {
            c?.let {
                skipped += it.memorySkipped
                deepStopped += it.deepStats.exhausted
                lethalCut += it.lethalStats[5]
                lethalChecked += it.lethalStats[0]
                lethalReached += it.lethalStats[1]
                lethalSpent += it.lethalStats[6]
                lastGamePlans = it.lethalStats[3]
                plans += it.lethalStats[3]
                if (it.lethalStats[3] > 0) planGames++
            }
            c = null; a = null
        }

        fun summary(): String {
            fun pct(l: List<Long>, p: Int, div: Double = 1.0): String {
                if (l.isEmpty()) return "-"
                val s = l.sorted()
                return "%.1f".format(s[minOf(s.size - 1, (s.size * p) / 100)] / div)
            }
            fun mx(l: List<Long>, div: Double = 1.0) = if (l.isEmpty()) "-" else "%.1f".format(l.max() / div)
            fun mean(l: List<Long>) = if (l.isEmpty()) "-" else "%.2f".format(l.average())
            fun dist(name: String, l: List<Long>, div: Double = 1.0) =
                "$name[mean=${mean(l.map { (it / div).toLong() })} med=${pct(l, 50, div)} p90=${pct(l, 90, div)} p99=${pct(l, 99, div)} max=${mx(l, div)}]"
            return "turns=${think.size} " + dist("simsPerTurn", sims) + " " + dist("readsPerTurn", reads) + " " + dist("queriesPerTurn", queries) + " " +
                dist("thinkMs", think, 1000.0) + " thinkSum=${"%.1f".format(think.sum() / 1e6)}s " + dist("listMs", list, 1000.0) +
                " listSum=${"%.1f".format(list.sum() / 1e6)}s " + dist("wallMs", wall, 1000.0) +
                " answers=${answer.size} " + dist("answerMs", answer, 1000.0) + " memSkipped=$skipped " +
                dist("lethalPerTurn", lethal) + " " + dist("lethalReadsPerTurn", lethalReads) + " lethalPlans=$plans planGames=$planGames " +
                dist("deepReadsPerTurn", deep) + " " + dist("deepMs", deepUs, 1000.0) + " deepDecisions=${deepDec.sum()} decisions=${decs.sum()} deepStopped=$deepStopped " +
                "lethalChecked=$lethalChecked lethalReached=$lethalReached lethalCut=$lethalCut lethalSpent=$lethalSpent worst={$worst}"
        }
    }

    private class ShadowLog(val file: File) {
        var decisions = 0L
        var differ = 0L
        var fullPickedSkipped = 0L
        var missedWin = 0L
        var gainLost = 0.0
        val lines = ArrayList<String>()
        fun add(tag: String, s: AiController.MemoryShadow) {
            decisions++
            if (s.memKey != s.fullKey) {
                differ++
                if (s.fullWasSkipped) fullPickedSkipped++
                if (s.fullGain >= 500_000.0 && s.memGain < 500_000.0) missedWin++
                gainLost += s.fullGain - s.memGain
                lines += "$tag T${s.turn} ${s.phase} opp=${s.oppLife} me=${s.myLife} skipped=${s.skipped} mem=${s.memKey}(${"%.0f".format(s.memGain)}) " +
                    "full=${s.fullKey}(${"%.0f".format(s.fullGain)}) fullWasSkipped=${s.fullWasSkipped} card=${s.fullCardName}"
            }
        }
        fun flush() { if (lines.isNotEmpty()) file.appendText(lines.joinToString("") { it + "\n" }); lines.clear() }
        fun summary() = "shadow decisions=$decisions differ=$differ fullPickedSkipped=$fullPickedSkipped missedWin=$missedWin gainLostSum=${"%.0f".format(gainLost)}"
    }

    private fun factory(spec: Spec, probe: Probe, countReads: Boolean, shadow: ShadowLog?, tag: () -> String): SeatFactory = SeatFactory { engine, state, seat, _ ->
        val c = AiController(engine, seat, tuning = spec.tuning)
        val a = AiInteraction(state, seat, spec.tuning)
        if (countReads) { c.sandbox.countReads = true; a.sandbox.countReads = true }
        if (shadow != null) c.shadow = { s -> shadow.add(tag(), s) }
        probe.begin(c, a)
        SelfPlaySeat(c, a)
    }

    private fun eval() {
        val lib = lib()
        val games = env("F_GAMES")?.toInt() ?: 1008
        val seedBase = env("F_SEED")?.toLong() ?: error("F_SEED")
        val aSpec = spec(env("F_A")!!, lib)
        val bSpec = spec(env("F_B") ?: "plain", lib)
        val countReads = env("F_READS") == "1"
        val shadow = if (env("F_SHADOW") == "1") ShadowLog(File(out.path + ".shadow")) else null
        // F_PAIR=<席>：A がこのターンに勝てる手順を見つけた局（と、16 局に1局の見つけなかった局）を、A をこの席にして打ち直す。
        // 見つけなかった局は同じ対戦になるはず（ログの要約で確かめる）。<ファイル>.pairs に1局ずつ。
        val pairSpec = env("F_PAIR")?.let { spec(it, lib) }
        val pairs = ArrayList<String>()
        val label = "${lib.name} A=${aSpec.label} B=${bSpec.label}"
        val res = LearnEval.Result(label)
        val pa = Probe(); val pb = Probe()
        val (dA, dB) = lib.trainDecks[0] to lib.trainDecks[1]
        // F_WARMUP（既定 1）：測る前に、数えない対戦を打つ（両方の席で。JIT の温まりを最初の局の A の席に負わせない）。
        val warmups = env("F_WARMUP")?.toInt() ?: 1
        for (w in 0 until warmups) {
            val first = w % 2
            val duel = SelfPlayDuel(lib.library, dA, dB, 7_000_000L + w, first)
            val fa = factory(aSpec, Probe(), countReads, null) { "warmup" }
            val fb = factory(bSpec, Probe(), countReads, null) { "warmup" }
            if (w % 2 == 0) CpuSelfPlay.play(duel, fa, fb, null) else CpuSelfPlay.play(duel, fb, fa, null)
        }
        val t0 = System.nanoTime()
        for (g in 0 until games) {
            val group = g / 16
            val j = g % 16
            val aSeat = j % 2
            val first = (j / 2) % 2
            val pairing = (j / 4) % 4
            val mine = if (pairing == 0 || pairing == 2) dA else dB
            val theirs = when (pairing) { 0 -> dB; 1 -> dA; 2 -> dA; else -> dB }
            val seed = seedBase + group
            val duel = if (aSeat == 0) SelfPlayDuel(lib.library, mine, theirs, seed, first) else SelfPlayDuel(lib.library, theirs, mine, seed, first)
            val tag = "${lib.name} seed=$seed j=$j"
            pa.currentGroup = group.toLong(); pb.currentGroup = group.toLong()
            val fa = factory(aSpec, pa, countReads, shadow) { tag }
            val fb = factory(bSpec, pb, countReads, null) { tag }
            val obs = object : SelfPlayObserver {
                override fun started(state: GameState) {}
                override fun turnEnded(state: GameState, turn: Int, player: Int) {
                    pa.turn(player == aSeat, "$tag T$turn"); pb.turn(player != aSeat, "$tag T$turn")
                }
            }
            val r = if (aSeat == 0) CpuSelfPlay.play(duel, fa, fb, obs) else CpuSelfPlay.play(duel, fb, fa, obs)
            pa.end(); pb.end()
            shadow?.flush()
            res.games++
            res.turns += r.turns
            if (!r.finished) res.unfinished++
            val won = r.winner == aSeat
            when {
                r.winner == null && r.finished -> res.draws++
                r.winner == null -> {}
                won -> res.wins++
                else -> res.losses++
            }
            val gr = res.byGroup.getOrPut(group) { IntArray(2) }
            if (r.winner != null) { gr[1]++; if (won) gr[0]++ }
            val mark = when { r.winner == null && r.finished -> "D"; r.winner == null -> "U"; won -> "W"; else -> "L" }
            res.perGame += "$group\t$j\t$aSeat\t$first\t$pairing\t$mark\t${r.turns}\t${r.digest}"
            if (pairSpec != null && (pa.lastGamePlans > 0 || j == 5)) {
                val duel2 = if (aSeat == 0) SelfPlayDuel(lib.library, mine, theirs, seed, first) else SelfPlayDuel(lib.library, theirs, mine, seed, first)
                val fa2 = factory(pairSpec, Probe(), false, null) { tag }
                val fb2 = factory(bSpec, Probe(), false, null) { tag }
                val r2 = if (aSeat == 0) CpuSelfPlay.play(duel2, fa2, fb2, null) else CpuSelfPlay.play(duel2, fb2, fa2, null)
                val mark2 = when { r2.winner == null && r2.finished -> "D"; r2.winner == null -> "U"; r2.winner == aSeat -> "W"; else -> "L" }
                pairs += "$label seed=$seedBase\t$group\t$j\t$aSeat\t${pa.lastGamePlans}\t$mark\t$mark2\t${r.digest}\t${r2.digest}"
            }
            if (r.winner != null) {
                val w = if (won) 1 else 0
                res.bySeat[aSeat][0] += w; res.bySeat[aSeat][1]++
                res.byFirst[if (first == aSeat) 1 else 0][0] += w; res.byFirst[if (first == aSeat) 1 else 0][1]++
                val d = res.byDeck.getOrPut(mine.name) { IntArray(2) }
                d[0] += w; d[1]++
            }
        }
        val sec = (System.nanoTime() - t0) / 1e9
        line(res.line() + " seed=$seedBase sec=${"%.0f".format(sec)} load=${load()}")
        line("  A: ${pa.summary()}")
        line("  B: ${pb.summary()}")
        shadow?.let { line("  " + it.summary()) }
        File(out.path + ".games").appendText(res.perGame.joinToString("") { "$label seed=$seedBase\t$it\n" })
        if (pairSpec != null) File(out.path + ".pairs").appendText(pairs.joinToString("") { it + "\n" })
        val tl = StringBuilder()
        for ((who, p) in listOf("A" to pa, "B" to pb)) {
            tl.append("$label $who think ${p.think.joinToString(",")}\n")
            tl.append("$label $who sims ${p.sims.joinToString(",")}\n")
            tl.append("$label $who reads ${p.reads.joinToString(",")}\n")
            tl.append("$label $who queries ${p.queries.joinToString(",")}\n")
            tl.append("$label $who list ${p.list.joinToString(",")}\n")
            tl.append("$label $who answer ${p.answer.joinToString(",")}\n")
            tl.append("$label $who lethal ${p.lethal.joinToString(",")}\n")
            tl.append("$label $who lethalReads ${p.lethalReads.joinToString(",")}\n")
            tl.append("$label $who group ${p.group.joinToString(",")}\n")
            tl.append("$label $who deep ${p.deep.joinToString(",")}\n")
            tl.append("$label $who deepUs ${p.deepUs.joinToString(",")}\n")
            tl.append("$label $who deepDec ${p.deepDec.joinToString(",")}\n")
            tl.append("$label $who decisions ${p.decs.joinToString(",")}\n")
        }
        File(out.path + ".times").appendText(tl.toString())
    }
}
