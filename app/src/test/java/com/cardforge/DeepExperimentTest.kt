package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.game.GameState
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlayObserver
import com.cardforge.learn.SelfPlaySeat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

/**
 * 深く読む CPU（d1）の大きな実験。ふだんの組では動かない（環境変数 DEEP_EXP で動かす）。
 *
 *   DEEP_EXP=eval   DEEP_LIBS=starter,traps DEEP_GAMES=1008 DEEP_SEED=6200001 DEEP_SETTING=BATTLE（または plies=2,width=3 など）
 *       … 深く読む CPU と、いまの CPU の鏡の対戦（[LearnEval.mirrored] と同じ 16 局の組）。強さと、1つの判断・1ターンの時間。
 *   DEEP_EXP=digest DEEP_LIBS=… DEEP_GAMES=40 DEEP_SEED=800001 [DEEP_SETTING=…]
 *       … CPU どうしの対戦のログの要約（既定の CPU が基のコミットと同じに打つことの確かめに使う）。
 *   DEEP_EXP=timing … いまの CPU どうしの、1つの判断・1ターンの時間。
 *
 * 結果は DEEP_OUT（既定 build/deep-<exp>.txt）に書く。
 */
class DeepExperimentTest {

    private fun env(name: String) = System.getenv(name)

    @Test
    fun experiment() {
        val exp = env("DEEP_EXP")
        assumeTrue("DEEP_EXP not set", exp != null)
        val libs = (env("DEEP_LIBS") ?: DeepLibraries.NAMES.joinToString(",")).split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val games = env("DEEP_GAMES")?.toInt() ?: 160
        val seed = env("DEEP_SEED")?.toLong() ?: 5_100_001L
        val out = File(env("DEEP_OUT") ?: "build/deep-$exp.txt")
        out.parentFile?.mkdirs()
        val report = StringBuilder()
        fun line(s: String) {
            report.appendLine(s); println(s)
            out.writeText(report.toString())
        }
        line("# exp=$exp libs=$libs games=$games seed=$seed setting=${env("DEEP_SETTING")} start=${java.time.Instant.now()}")
        when (exp) {
            "eval" -> {
                val depth = parse(env("DEEP_SETTING") ?: "plies=1")
                for (name in libs) {
                    val lib = DeepLibraries.byName(name)
                    val t0 = System.nanoTime()
                    val r = mirrored(lib, depth, games, seed)
                    line(r.line("$name ${describe(depth)}") + " sec=${"%.0f".format((System.nanoTime() - t0) / 1e9)}")
                    samplesOut?.let { f ->
                        File(f).appendText(samples.joinToString("") { "$name " + it.joinToString(" ") + "\n" }); samples.clear()
                        File("$f.rollouts").appendText(rolloutSamples.joinToString("") { "$name " + it.joinToString(" ") + "\n" }); rolloutSamples.clear()
                    }
                }
            }
            "digest" -> {
                val setting = env("DEEP_SETTING")
                val seat = if (setting == null) CpuSelfPlay.PLAIN else seatOf(CpuTuning(depth = parse(setting)), Probe())
                for (name in libs) {
                    val lib = DeepLibraries.byName(name)
                    for (g in 0 until games) {
                        val d = duel(lib, seed + g, g)
                        val r = CpuSelfPlay.play(d, seat, seat)
                        line("$name ${d.seed} ${r.digest} ${r.winner} ${r.turns}")
                    }
                }
            }
            "repeat" -> {
                // 同じ種・同じ設定の対戦を同じ JVM の中で2回打ち、ログの要約が同じかを数える（深い CPU は両方の席）。
                val depth = parse(env("DEEP_SETTING") ?: "plies=1")
                val seat = seatOf(CpuTuning(depth = depth), Probe())
                for (name in libs) {
                    val lib = DeepLibraries.byName(name)
                    var differ = 0
                    for (g in 0 until games) {
                        val d = duel(lib, seed + g, g)
                        val a = CpuSelfPlay.play(d, seat, seat)
                        val b = CpuSelfPlay.play(d, seat, seat)
                        if (a.digest != b.digest) differ++
                        line("$name ${d.seed} ${a.digest} ${a.winner} ${a.turns}")
                    }
                    line("# $name repeat games=$games differ=$differ")
                }
            }
            "difflog" -> {
                // 調べもの：同じ対戦を、いまの CPU どうしと、DEEP_SETTING の CPU どうしで打ち、ログの最初の違いを書く。
                val depth = parse(env("DEEP_SETTING") ?: "plies=1")
                for (name in libs) {
                    val lib = DeepLibraries.byName(name)
                    for (g in 0 until games) {
                        val d = duel(lib, seed + g, g)
                        fun logOf(tuning: CpuTuning): List<String> {
                            var st: GameState? = null
                            val out = ArrayList<String>()
                            val seat = SeatFactory { engine, state, seat, _ ->
                                val inner = seatOf(tuning, Probe()).make(engine, state, seat) { error("unused") }
                                inner.controller.onDecision = { what, cards ->
                                    out += "T${state.turn} P$seat $what " + cards.joinToString(",") { c -> c?.let { "${it.uid}/${it.card.name}" } ?: "direct" }
                                    out += "STATE " + dump(state)
                                }
                                inner
                            }
                            CpuSelfPlay.play(d, seat, seat, object : SelfPlayObserver {
                                override fun started(state: GameState) { st = state }
                                override fun turnEnded(state: GameState, turn: Int, player: Int) {}
                            })
                            return out + st!!.log.toList().map { "LOG $it" }
                        }
                        val a = logOf(CpuTuning.NEUTRAL)
                        val b = logOf(CpuTuning(depth = depth))
                        val i = a.indices.firstOrNull { it >= b.size || a[it] != b[it] } ?: if (b.size > a.size) a.size else -1
                        line("$name ${d.seed} first difference at $i of ${a.size}/${b.size}")
                        if (i >= 0) {
                            for (k in maxOf(0, i - 12) until minOf(maxOf(a.size, b.size), i + 4)) line("  $k: ${a.getOrNull(k)?.take(300)}   ||   ${b.getOrNull(k)?.take(300)}")
                            // 違いが盤面の記録なら、違う部分を出す。
                            val x = a.getOrNull(i) ?: ""; val y = b.getOrNull(i) ?: ""
                            val j = x.indices.firstOrNull { it >= y.length || x[it] != y[it] } ?: x.length
                            line("  at char $j: ${x.substring(maxOf(0, j - 300), minOf(x.length, j + 300))}")
                            line("  vs       : ${y.substring(maxOf(0, j - 300), minOf(y.length, j + 300))}")
                        }
                    }
                }
            }
            "timing" -> for (name in libs) {
                val lib = DeepLibraries.byName(name)
                val probe = Probe()
                val seat = seatOf(CpuTuning.NEUTRAL, probe)
                val t0 = System.nanoTime()
                for (g in 0 until games) {
                    val d = duel(lib, seed + g, g)
                    probe.beginGame()
                    CpuSelfPlay.play(d, seat, seat, probe.observer(setOf(0, 1)))
                    probe.endGame()
                }
                line("$name plain-vs-plain games=$games sec=${"%.0f".format((System.nanoTime() - t0) / 1e9)} " + probe.summary())
            }
            else -> error("unknown DEEP_EXP=$exp")
        }

    }

    /** 調べもの：盤面の見えない値も含めた全部（difflog が、違いの出た判断の前の盤面を比べる）。 */
    private fun dump(state: GameState): String {
        fun c(x: com.cardforge.game.CardInstance?) = x?.let {
            "${it.uid}:${it.card.name}:${it.position}:${it.faceDown}:${it.atkMod}/${it.defMod}:${it.setOnTurn}:${it.summonedOnTurn}:${it.hasAttacked}:" +
                "${it.positionChangedThisTurn}:${it.turnProtections.toList()}:${it.counters.toMap()}:${it.attackLockedThisTurn}:${it.statChanges.toList()}:" +
                "${it.turnProtectionOrigins.toMap()}:${it.attackLockOrigin}:${it.summonedByUid}:${it.revealedUntilTurn}:${it.timesMoved}:${it.placedFaceUpOnTurn}:${it.ownerIndex}"
        } ?: "-"
        return "turn=${state.turn} phase=${state.phase} tp=${state.turnPlayerIndex} act=${state.activating.map { it.uid }} rev=${state.revealing.map { it.uid }} " +
            "events=${state.eventsThisTurn.toList()} " + state.players.joinToString(" || ") { p ->
                "P${p.index} life=${p.life} ns=${p.normalSummonsUsed}/${p.normalSummonLimit} extra=${p.extraSummonOrigins.toList()} acts=${p.activationsThisTurn.toList()} " +
                    "res=${p.restrictions.toList()} perm=${p.permissions.toList()} hand=${p.hand.map(::c)} mz=${p.monsterZones.map(::c)} st=${p.spellTrapZones.map(::c)} " +
                    "gy=${p.graveyard.map(::c)} ban=${p.banished.map(::c)} deck=${p.deck.map { it.uid }}"
            }
    }

    /** "plies=2,width=3,margin=50,dsims=240,tsims=1500,policy=8,battle=1" を読む。 */
    private fun parse(spec: String): CpuDepth {
        var d = CpuDepth()
        for (part in spec.split(",").map { it.trim() }.filter { it.isNotEmpty() }) {
            // 決めた設定（[CpuDepth.LIGHT]・攻撃だけの [CpuDepth.BATTLE]・[CpuDepth.STRONG]）から始めて、続く値で変える。
            when (part) {
                "LIGHT" -> { d = CpuDepth.LIGHT; continue }
                "BATTLE" -> { d = CpuDepth.BATTLE; continue }
                "STRONG" -> { d = CpuDepth.STRONG; continue }
            }
            val (k, v) = part.split("=").let { it[0] to it[1] }
            d = when (k) {
                "plies" -> d.copy(plies = v.toInt())
                "width" -> d.copy(width = v.toInt())
                "margin" -> d.copy(margin = if (v == "inf") Double.POSITIVE_INFINITY else v.toDouble())
                "dsims" -> d.copy(decisionSims = v.toInt())
                "tsims" -> d.copy(turnSims = v.toInt())
                "policy" -> d.copy(policySims = v.toInt())
                "battle" -> d.copy(battle = v == "1")
                "reply" -> d.copy(replySims = v.toInt())
                "main" -> d.copy(main = v == "1")
                "dwork" -> d.copy(decisionWork = v.toLong())
                "twork" -> d.copy(turnWork = v.toLong())
                else -> error("unknown key $k")
            }
        }
        return d
    }

    private fun describe(d: CpuDepth) =
        "plies=${d.plies},width=${d.width},margin=${d.margin.toInt()},dsims=${d.decisionSims},tsims=${d.turnSims},policy=${d.policySims},battle=${if (d.battle) 1 else 0},reply=${d.replySims},main=${if (d.main) 1 else 0},dwork=${d.decisionWork},twork=${d.turnWork}"

    /** 1つの席の CPU の手間と時間を集める（判断ごと・ターンごと・深い読み）。 */
    private class Probe {
        val decisionMicros = ArrayList<Long>()
        val turnMicros = ArrayList<Long>()
        val thinkMicros = ArrayList<Long>()
        var rollouts = 0L
        var deepDecisions = 0L
        var switched = 0L
        var exhausted = 0L
        var failed = 0L
        var sims = 0L
        var slowestRollout = 0L
        var heaviestRollout = 0L
        val deepSims = ArrayList<Long>()
        val deepWork = ArrayList<Long>()
        /** ターンごとの、深い読みの時間（マイクロ秒）・手間・読みの本数（その席のターンだけ）。 */
        val deepTurnMicros = ArrayList<Long>()
        val deepTurnWork = ArrayList<Long>()
        val deepTurnRollouts = ArrayList<Long>()
        /** いちばん長かったターン（考えた時間）の場所。 */
        var worstTurn = ""
        var worstTurnMicros = 0L
        private val controllers = ArrayList<Pair<AiController, AiInteraction>>()
        private var turnStart = 0L
        private var seats: Set<Int> = emptySet()

        fun add(c: AiController, a: AiInteraction) { controllers += c to a }
        fun beginGame() { controllers.clear() }

        fun observer(watch: Set<Int>): SelfPlayObserver {
            seats = watch
            return object : SelfPlayObserver {
                override fun started(state: GameState) {
                    turnStart = System.nanoTime()
                }
                override fun turnEnded(state: GameState, turn: Int, player: Int) {
                    val now = System.nanoTime()
                    // 席 [player] のターン：そのターンの時間と、そのターンの CPU の判断の時間の合計（その席の分だけ）。
                    if (player in seats) {
                        turnMicros += (now - turnStart) / 1000
                        val think = thinkOf(player) - thinkAt[player]
                        thinkMicros += think
                        val deep = deepOf(player)
                        deepTurnMicros += (deep[0] - deepAt[player][0]) / 1000
                        deepTurnWork += deep[1] - deepAt[player][1]
                        deepTurnRollouts += deep[2] - deepAt[player][2]
                        if (think > worstTurnMicros) {
                            worstTurnMicros = think
                            worstTurn = "$tag T$turn thinkMs=${think / 1000} deepMs=${(deep[0] - deepAt[player][0]) / 1_000_000} deepWork=${deep[1] - deepAt[player][1]}"
                        }
                    }
                    for (p in 0..1) { thinkAt[p] = thinkOf(p); deepAt[p] = deepOf(p) }
                    turnStart = System.nanoTime()
                }
            }
        }

        private val thinkAt = LongArray(2)
        private val deepAt = Array(2) { LongArray(3) }
        /** 記録の場所（いちばん長いターンを示すため）。 */
        var tag = ""
        private val seatOfController = HashMap<AiController, Int>()
        fun seatOf(c: AiController, seat: Int) { seatOfController[c] = seat }
        private fun thinkOf(seat: Int): Long = controllers.filter { seatOfController[it.first] == seat }
            .sumOf { (c, a) -> c.work.perDecision.sumOf { it.micros } + a.work.perDecision.sumOf { it.micros } }
        /** 席 [seat] の深い読みの [時間 ns, 手間, 読みの本数] の合計。 */
        private fun deepOf(seat: Int): LongArray {
            val out = LongArray(3)
            for ((c, _) in controllers) if (seatOfController[c] == seat) {
                out[0] += c.deepStats.nanos; out[1] += c.deepStats.work; out[2] += c.deepStats.rollouts
            }
            return out
        }

        fun endGame() {
            for ((c, a) in controllers) {
                if (seatOfController[c] !in seats) continue
                decisionMicros += c.work.perDecision.map { it.micros }
                decisionMicros += a.work.perDecision.map { it.micros }
                val s = c.deepStats
                rollouts += s.rollouts; deepDecisions += s.decisions; switched += s.switched
                exhausted += s.exhausted; failed += s.failed; sims += s.sims
                slowestRollout = maxOf(slowestRollout, s.slowestRolloutNanos / 1000)
                heaviestRollout = maxOf(heaviestRollout, s.heaviestRolloutWork)
                deepSims += s.simsPerDecision.map { it.toLong() }
                deepWork += s.workPerDecision
            }
            thinkAt.fill(0)
            for (a in deepAt) a.fill(0)
            seatOfController.keys.retainAll(controllers.map { it.first }.toSet())
        }

        private fun q(l: List<Long>, p: Int): Long = if (l.isEmpty()) 0 else l.sorted()[minOf(l.size - 1, l.size * p / 100)]

        fun summary(): String {
            fun pct(l: List<Long>, p: Int): String {
                if (l.isEmpty()) return "-"
                val s = l.sorted()
                return "%.1f".format(s[minOf(s.size - 1, s.size * p / 100)] / 1000.0)
            }
            fun mx(l: List<Long>) = if (l.isEmpty()) "-" else "%.0f".format(l.max() / 1000.0)
            return "decisions=${decisionMicros.size} decisionMs[med=${pct(decisionMicros, 50)} p99=${pct(decisionMicros, 99)} max=${mx(decisionMicros)}] " +
                "turns=${turnMicros.size} turnMs[med=${pct(turnMicros, 50)} p90=${pct(turnMicros, 90)} p99=${pct(turnMicros, 99)} max=${mx(turnMicros)}] " +
                "thinkMs[med=${pct(thinkMicros, 50)} p90=${pct(thinkMicros, 90)} p99=${pct(thinkMicros, 99)} max=${mx(thinkMicros)}] " +
                "deep[decisions=$deepDecisions rollouts=$rollouts switched=$switched exhausted=$exhausted failed=$failed sims=$sims " +
                "slowestRolloutMs=${"%.0f".format(slowestRollout / 1000.0)} heaviestRolloutWork=$heaviestRollout " +
                "simsPerDecision[med=${q(deepSims, 50)} p99=${q(deepSims, 99)} max=${deepSims.maxOrNull() ?: 0}] " +
                "workPerDecision[med=${q(deepWork, 50)} p99=${q(deepWork, 99)} max=${deepWork.maxOrNull() ?: 0}] " +
                "perTurn[deepMs med=${pct(deepTurnMicros, 50)} p99=${pct(deepTurnMicros, 99)} max=${mx(deepTurnMicros)} " +
                "work p99=${q(deepTurnWork, 99)} max=${deepTurnWork.maxOrNull() ?: 0} rollouts p99=${q(deepTurnRollouts, 99)} max=${deepTurnRollouts.maxOrNull() ?: 0}]] " +
                "worstTurn={$worstTurn}"
        }
    }

    /** DEEP_SAMPLES=<file>：深く読んだ判断ごとの時間・もしも・手間・盤面の重さを書き出す（手間の上限を決める調べもの用）。 */
    private val samplesOut = System.getenv("DEEP_SAMPLES")
    private val samples = ArrayList<LongArray>()
    /** 読み1本ごとの [時間 ns, 手間, 上限に届いたか]（DEEP_SAMPLES に「.rollouts」を付けたファイルへ）。 */
    private val rolloutSamples = ArrayList<LongArray>()

    private val throwEvery = System.getenv("DEEP_THROW")?.toInt()
    private var thrown = 0

    /** DEEP_TRACE=n：深い CPU が1手先読みと違う手にした判断を、最初の n 個まで書き出す（調べもの用）。 */
    private var traced = 0
    private val traceMax = System.getenv("DEEP_TRACE")?.toInt() ?: 0

    private fun seatOf(tuning: CpuTuning, probe: Probe): SeatFactory = SeatFactory { engine, state, seat, _ ->
        val c = AiController(engine, seat, tuning = tuning)
        samplesOut?.let { c.deepStats.samples = samples; c.deepStats.rolloutSamples = rolloutSamples }
        if (traceMax > 0 && tuning.depth.plies > 0) {
            val pending = ArrayList<String>()
            c.onDeep = { line ->
                if (line.startsWith("main") || line.startsWith("strike")) {
                    val switched = Regex("one=(\\S+).* best=(\\S+)").find(line)?.let { it.groupValues[1] != it.groupValues[2] } ?: false
                    if (switched && traced < traceMax) {
                        traced++
                        println("TRACE T${state.turn} P$seat lifes=${state.players[0].life}/${state.players[1].life} $line")
                        println("TRACE   board: " + state.players.joinToString(" || ") { p ->
                            "P${p.index} hand=${p.hand.size} mon=" + p.monsters.joinToString(",") { m -> "${m.card.name}(${m.card.atk}/${m.card.def}${if (m.faceDown) " fd" else ""} ${m.position})" } +
                                " st=" + p.spellsAndTraps.joinToString(",") { x -> if (x.faceDown) "set" else x.card.name }
                        })
                        println("TRACE   hand: " + state.players[seat].hand.joinToString(",") { it.card.name })
                        pending.forEach { println("TRACE   $it") }
                    }
                    pending.clear()
                } else pending += line
            }
        }
        // DEEP_THROW=k：読みの k 本に1本、点数を読むところで例外を出す（読みが使えないときの確かめ：いまの CPU と同じ対戦になる）。
        throwEvery?.let { k -> c.onDeep = { line -> if (line.startsWith("    leaf:") && thrown++ % k == k - 1) throw IllegalStateException("forced") } }
        val a = AiInteraction(state, seat, tuning)
        probe.add(c, a)
        probe.seatOf(c, seat)
        SelfPlaySeat(c, a)
    }

    private class Result {
        var games = 0; var wins = 0; var losses = 0; var draws = 0; var unfinished = 0; var turns = 0L
        val byDeck = HashMap<String, IntArray>()
        val decided get() = wins + losses
        val rate get() = if (decided == 0) 0.5 else wins.toDouble() / decided
        fun interval(): Pair<Double, Double> {
            val n = decided.toDouble()
            if (n == 0.0) return 0.0 to 1.0
            val z = 1.96
            val p = rate
            val c = (p + z * z / (2 * n)) / (1 + z * z / n)
            val h = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / (1 + z * z / n)
            return (c - h) to (c + h)
        }
        /** 同じ種・同じ組み合わせの2局（席を入れ替えたもの）の組で、深い CPU が両方勝った・両方負けた・分けた。 */
        var pairsBoth = 0; var pairsNone = 0; var pairsSplit = 0
        val deep = Probe()
        val plain = Probe()
        fun line(label: String): String {
            val (lo, hi) = interval()
            fun r(a: IntArray) = if (a[1] == 0) "-" else "%.3f".format(a[0].toDouble() / a[1])
            return "$label games=$games wins=$wins losses=$losses draws=$draws unfinished=$unfinished rate=${"%.3f".format(rate)} " +
                "ci=[${"%.3f".format(lo)},${"%.3f".format(hi)}] pairs[both=$pairsBoth split=$pairsSplit none=$pairsNone] " +
                "avgTurns=${"%.1f".format(turns.toDouble() / maxOf(1, games))} " +
                byDeck.entries.sortedBy { it.key }.joinToString(" ") { "deck:${it.key}=${r(it.value)}" } +
                "\n   deep: ${deep.summary()}\n   plain: ${plain.summary()}"
        }
    }

    /**
     * 鏡の対戦（[LearnEval.mirrored] と同じ組み方）：16 局で1組。同じ種で、深い CPU の席（0/1）× 先攻の席 × デッキの組
     * （A–B、B–A、A–A、B–B）を全部打つ。種は [seedBase] + 組の番号。
     */
    private fun mirrored(lib: LearnLibraries.Lib, depth: CpuDepth, games: Int, seedBase: Long): Result {
        val res = Result()
        val (dA, dB) = lib.trainDecks[0] to lib.trainDecks[1]
        var pending: Int? = null
        for (g in 0 until games) {
            val group = g / 16
            val j = g % 16
            val deepSeat = j % 2
            val first = (j / 2) % 2
            val pairing = (j / 4) % 4
            val mine = if (pairing == 0 || pairing == 2) dA else dB
            val theirs = when (pairing) { 0 -> dB; 1 -> dA; 2 -> dA; else -> dB }
            val seed = seedBase + group
            val duel = if (deepSeat == 0) SelfPlayDuel(lib.library, mine, theirs, seed, first)
            else SelfPlayDuel(lib.library, theirs, mine, seed, first)
            val deepProbe = res.deep
            val plainProbe = res.plain
            deepProbe.beginGame(); plainProbe.beginGame()
            deepProbe.tag = "${lib.name} seed=$seed j=$j"; plainProbe.tag = deepProbe.tag
            val deepSeatF = seatOf(CpuTuning(depth = depth), deepProbe)
            val plainSeatF = seatOf(CpuTuning.NEUTRAL, plainProbe)
            // 2つの記録の口を1つにまとめる（席ごとに、その席の記録へ）。
            val obsDeep = deepProbe.observer(setOf(deepSeat))
            val obsPlain = plainProbe.observer(setOf(1 - deepSeat))
            val both = object : SelfPlayObserver {
                override fun started(state: GameState) { obsDeep.started(state); obsPlain.started(state) }
                override fun turnEnded(state: GameState, turn: Int, player: Int) { obsDeep.turnEnded(state, turn, player); obsPlain.turnEnded(state, turn, player) }
            }
            val r = if (deepSeat == 0) CpuSelfPlay.play(duel, deepSeatF, plainSeatF, both) else CpuSelfPlay.play(duel, plainSeatF, deepSeatF, both)
            deepProbe.endGame(); plainProbe.endGame()
            res.games++
            res.turns += r.turns
            if (!r.finished) res.unfinished++
            val won = r.winner == deepSeat
            when {
                r.winner == null && r.finished -> res.draws++
                r.winner == null -> {}
                won -> res.wins++
                else -> res.losses++
            }
            if (r.winner != null) {
                val d = res.byDeck.getOrPut(mine.name) { IntArray(2) }
                d[0] += if (won) 1 else 0; d[1]++
            }
            // 席を入れ替えた2局（j が偶数・奇数）の組。
            val score = when { r.winner == null -> -1; won -> 1; else -> 0 }
            if (deepSeat == 0) pending = score else {
                val a = pending
                if (a != null && a >= 0 && score >= 0) when (a + score) { 2 -> res.pairsBoth++; 1 -> res.pairsSplit++; else -> res.pairsNone++ }
                pending = null
            }
        }
        return res
    }

    /** 種 [seed] の1局（[LearnExperimentTest] の digest と同じ組み方）：デッキ A と B を [g] で席を入れ替えて、先攻も [g] で入れ替える。 */
    private fun duel(lib: LearnLibraries.Lib, seed: Long, g: Int): SelfPlayDuel {
        val (a, b) = lib.trainDecks
        val swap = g % 2 == 1
        return SelfPlayDuel(lib.library, if (swap) b else a, if (swap) a else b, seed, first = (g / 2) % 2)
    }
}
