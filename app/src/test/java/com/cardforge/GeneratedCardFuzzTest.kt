package com.cardforge

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 生成したカード（[RgCardGen]：効果の型を全部使う、編集画面が保存できるカード）での自己対戦（[rgPlay]）。
 * レビュー b3（r-engine-generated）の道具を、決まった種で毎回同じ対戦をするテストにしたもの。
 *
 * - [`generated cards in seeded self-play break no rule`]：いつも回る。決まった種で十数戦（10秒ほど）。
 *   決まりを破ったこと（[Violation]）が1つでもあれば失敗する。
 * - [`generated cards, larger run`]：環境変数 RG_SETS があるときだけ回る。種を増やして長く回し、報告を書く。
 *   例：`RG_FIRST=100 RG_SETS=50 RG_GAMES=6 ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.GeneratedCardFuzzTest'`
 *   （RG_TURNS・RG_SCAN・RG_AI・RG_OUT も読む。報告は既定で app/build/rg-report.txt）。
 *
 * 1組（set）= 生成したカード40枚の山。1戦（game）= その山とはじめのカードを混ぜた2つのデッキ。
 * 種は set*1000 + game なので、報告の (set, game) から同じ対戦を再現できる。
 */
class GeneratedCardFuzzTest {

    /**
     * 自己対戦で、どれも記録として残すだけの「癖」（[FuzzInteraction.soft]）。
     * spent-card-on-field：効果で表側で置いた魔法・罠（「魔法・罠ゾーンに表側で置く」）は、取り除かれるまで場に残る。
     * long-move：1手でログを600行より多く書いた（効果が効果を呼ぶ長い連鎖。止まらないのではない）。
     */
    private val tolerated = setOf("spent-card-on-field", "long-move")

    @Test
    fun `generated cards in seeded self-play break no rule`() {
        val results = runGeneratedCardFuzz(firstSet = 1, sets = 3, games = 4, maxTurns = 24, scanEvery = 2, aiEvery = 4)
        val broken = results.flatMap { (game, r) ->
            r.violations.filter { it.kind !in tolerated }.map { "$game seed=${r.seed}: ${it.kind}: ${it.detail.take(400)}" }
        }
        assertEquals(broken.joinToString("\n"), emptyList<String>(), broken)
    }

    /**
     * もっと広い自己対戦（[rg2Game]：CPU・絞ったデッキ・長い対戦、持ち主・見せたカード・一覧と発動の食い違いも見る）を、
     * レビュー b3 の2回目（r-engine-generated-2）が不具合を見つけた種で回す。どれも 49ded0d では決まりを破っていた：
     * 5191004・5119002・5237002・5333001・5493004（見せたカードの印が、動いた先に残る。RGX-6 と、手札で見せた魔法を
     * 発動して場へ出したとき）、5237001（「手札を2枚見せる」コストの魔法が、一覧に出たのに断られる。RGX-7）、
     * 5011001（「カードを発動する」が置いたカードを戻す。RGX-3 のきっかけ）。
     * activate-card-put-back は記録だけ（その場で発動できないカードを選べば、元の場所へ戻すのが決まり）。
     */
    @Test
    fun `wider self-play on the seeds that found review b3 second-pass bugs`() {
        val seeds = listOf(5191004L, 5237001L, 5119002L, 5237002L, 5333001L, 5493004L, 5011001L)
        val soft = tolerated + "activate-card-put-back"
        val broken = seeds.flatMap { seed ->
            val (game, r) = rg2Game(seed / 1000, (seed % 1000).toInt())
            r.violations.filter { it.kind !in soft }.map { "$game seed=${r.seed}: ${it.kind}: ${it.detail.take(400)}" }
        }
        assertEquals(broken.joinToString("\n"), emptyList<String>(), broken)
    }

    /**
     * もっと広い自己対戦を長く回す。環境変数 R2_SETS があるときだけ。報告は RG_OUT（既定 build/rg2-report.txt）。
     * 例：`R2_FIRST=5001 R2_SETS=300 R2_GAMES=5 ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.GeneratedCardFuzzTest'`
     * （R2_TURNS・R2_LONG・R2_SCAN も読む）。
     */
    @Test
    fun `wider generated-card run`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set R2_SETS to run", env("R2_SETS") != null)
        val out = File(env("RG_OUT") ?: "build/rg2-report.txt")
        runRg2(
            firstSet = (env("R2_FIRST") ?: "5001").toLong(),
            sets = env("R2_SETS")!!.toInt(),
            games = (env("R2_GAMES") ?: "5").toInt(),
            maxTurns = (env("R2_TURNS") ?: "40").toInt(),
            longTurns = (env("R2_LONG") ?: "150").toInt(),
            scanEvery = (env("R2_SCAN") ?: "3").toInt(),
            out = out
        )
        println("rg2 report: ${out.absolutePath}")
    }

    @Test
    fun `generated cards, larger run`() {
        fun env(name: String) = System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))
        assumeTrue("set RG_SETS to run", env("RG_SETS") != null)
        val out = File(env("RG_OUT") ?: "build/rg-report.txt")
        runGeneratedCardFuzz(
            firstSet = (env("RG_FIRST") ?: "1").toLong(),
            sets = env("RG_SETS")!!.toInt(),
            games = (env("RG_GAMES") ?: "5").toInt(),
            maxTurns = (env("RG_TURNS") ?: "30").toInt(),
            scanEvery = (env("RG_SCAN") ?: "4").toInt(),
            aiEvery = (env("RG_AI") ?: "5").toInt(),
            out = out
        )
        println("rg report: ${out.absolutePath}")
    }
}

/**
 * 生成したカードでの自己対戦を、[firstSet] から [sets] 組 × [games] 戦行う。[scanEvery] 戦ごとに隠れた情報の見張り
 * （[RgHiddenWatch]。B のカードには別の名前を付ける）、[aiEvery] 戦ごとに B を CPU にする（0 ならしない）。
 * [out] を渡すと、違反の種類・遅い呼び出し・網羅・違反の前後の手順を書いた報告を残す。
 */
internal fun runGeneratedCardFuzz(
    firstSet: Long,
    sets: Int,
    games: Int,
    maxTurns: Int = 30,
    scanEvery: Int = 4,
    aiEvery: Int = 5,
    out: File? = null
): List<Pair<String, RgResult>> {
    val base = RgCardGen.base()
    val results = ArrayList<Pair<String, RgResult>>()
    val univ = RgCoverage.universe()
    val staticAll = HashSet<String>()
    val usedAll = HashSet<String>()
    val start = System.currentTimeMillis()
    for (set in firstSet until firstSet + sets) {
        val (lib0, made) = RgDecks.pool(set, base, 40)
        for (g in 0 until games) {
            val seed = set * 1000 + g
            val rng = kotlin.random.Random(seed)
            val deckA = RgDecks.deck(rng, lib0, made, 14, "A$seed")
            val deckB0 = RgDecks.deck(rng, lib0, made, 14, "B$seed")
            val lib1 = lib0.copy(decks = listOf(deckA, deckB0))
            val scan = scanEvery > 0 && g % scanEvery == 0
            val (lib, dA, dB) = if (scan) {
                // B's cards get other names so the text checks can tell whose card a name is.
                val two = twoSided(lib1, deckB0)
                Triple(two.first, deckA, two.third)
            } else Triple(lib1, deckA, deckB0)
            val ai = if (aiEvery > 0 && g % aiEvery == aiEvery - 1) 1 else null
            val res = rgPlay(seed, lib, dA, dB, RgConfig(maxTurns = maxTurns, hiddenScan = scan, aiIndex = ai))
            results += "set=$set game=$g scan=$scan ai=$ai" to res
            staticAll += res.staticTypes
            usedAll += res.usedTypes
        }
    }
    if (out == null) return results
    val elapsed = (System.currentTimeMillis() - start) / 1000
        out.parentFile?.mkdirs()
        out.printWriter().use { w ->
            w.println("games=${results.size} elapsed=${elapsed}s")
            val finished = results.count { it.second.finished }
            w.println("finished=$finished limit=${results.size - finished}")
            w.println("reasons=" + results.groupingBy { it.second.reason?.name ?: "none" }.eachCount())
            val stagnant = results.filter { !it.second.finished && it.second.stagnantTurns >= 6 }
            w.println("stagnant-at-limit=${stagnant.size}: " + stagnant.take(20).joinToString { "${it.second.seed}(${it.second.stagnantTurns})" })
            val kinds = results.flatMap { (k, r) -> r.violations.map { it.kind to (k + " seed=" + r.seed) } }
            w.println("== violations by kind")
            kinds.groupBy { it.first }.forEach { (kind, list) -> w.println("$kind: ${list.size} in ${list.map { it.second }.distinct().size} games, e.g. ${list.map { it.second }.distinct().take(8)}") }
            w.println("== slowest calls (ms)")
            val slow = HashMap<String, Pair<Double, String>>()
            results.forEach { (_, r) -> r.slowest.forEach { (k, v) -> if (v.first > (slow[k]?.first ?: -1.0)) slow[k] = v } }
            slow.entries.sortedByDescending { it.value.first }.forEach { w.println("${it.key}: %.1f at ${it.value.second}".format(it.value.first)) }
            val moves = results.flatMap { it.second.moveTimes }.sorted()
            val queries = results.flatMap { it.second.queryTimes }.sorted()
            fun p(list: List<Double>, q: Double) = if (list.isEmpty()) 0.0 else list[((list.size - 1) * q).toInt()]
            w.println("moves n=${moves.size} p50=%.2f p99=%.2f p999=%.2f max=%.2f over50=${moves.count { it > 50 }}".format(p(moves, .5), p(moves, .99), p(moves, .999), moves.lastOrNull() ?: 0.0))
            w.println("queries n=${queries.size} p50=%.3f p99=%.2f p999=%.2f max=%.2f over50=${queries.count { it > 50 }}".format(p(queries, .5), p(queries, .99), p(queries, .999), queries.lastOrNull() ?: 0.0))
            w.println("== growth (max over games)")
            val growth = HashMap<String, Int>()
            results.forEach { (_, r) -> r.growth.forEach { (k, v) -> if (v > (growth[k] ?: Int.MIN_VALUE)) growth[k] = v } }
            growth.toSortedMap().forEach { (k, v) -> w.println("$k: $v") }
            w.println("== coverage")
            val typeUniv = univ.filter { it.startsWith("type:") }
            w.println("types in decks: ${typeUniv.count { it in staticAll }}/${typeUniv.size}; missing ${typeUniv.filter { it !in staticAll }}")
            w.println("types in activated/in-force clauses: ${typeUniv.count { it in usedAll }}/${typeUniv.size}; missing ${typeUniv.filter { it !in usedAll }}")
            val enumUniv = univ.filter { !it.startsWith("type:") }
            w.println("enum values in decks: ${enumUniv.count { it in staticAll }}/${enumUniv.size}; missing ${enumUniv.filter { it !in staticAll }}")
            w.println("enum values in activated clauses: ${enumUniv.count { it in usedAll }}/${enumUniv.size}; missing ${enumUniv.filter { it !in usedAll }}")
            w.println("events fired: ${usedAll.filter { it.startsWith("fired:") }.sorted()}")
            w.println("== validator rejections (${RgStats.rejected.size})")
            RgStats.rejected.groupingBy { it.second.substringAfter("：").take(60) }.eachCount().entries.sortedByDescending { it.value }.forEach { w.println("${it.value}  ${it.key}") }
            w.println("== failures")
            for ((k, r) in results.filter { it.second.violations.isNotEmpty() }) {
                w.println("-- $k seed=${r.seed} turns=${r.turns} actions=${r.actions} finished=${r.finished}")
                r.violations.distinctBy { it.kind }.forEach { w.println("   ${it.kind}: ${it.detail.take(600)}") }
                val first = r.violations.first().kind
                val at = r.trace.indexOfFirst { it.startsWith("!! VIOLATION $first") }.coerceAtLeast(0)
                r.trace.subList(maxOf(0, at - 25), minOf(r.trace.size, at + 1)).forEach { w.println("   | $it") }
            }
        }
    return results
}
