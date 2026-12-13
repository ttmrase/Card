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
     * レビュー b4（r-engine-fuzz-3）の3回目の自己対戦（[f3Game]。広げたカード [F3Kit]、CPU、60枚・20枚のデッキ、隠れた情報を
     * 1歩の終わりで判定）を、不具合を見つけた種で回す。どれも 4b5c6ed では決まりを破るか、止まったように長かった：
     * 30174004・30174006（与えられた「カードが発動した場合」の嵐で 87,392 回の発動・90 秒。F3-6、F3-9）、30083000（「状態、または
     * 除外された場合」がどの出来事にも誘発し、400 回を超える問い合わせ。F3-7）、30512003・20827004・20931004（攻撃モンスターが
     * 自分の誘発で場を離れても応答を聞いた。F3-11）、39902000・39902004（墓地で使う魔法を「カードを発動する」が場へ動かした。
     * F3-5）、20288002・20725003・20035002（見せるコストの後のコストが、見積もりと違うカードを読んだ。F3-8）、20525003（場を数える
     * コストを、手札にあるまま見積もった。F3-13）、21999001・21999004（伏せた罠が表になると自分の永続効果でコストの候補が
     * 消えた。F3-13 の続き）、21641003（一覧に出て断られた）、20538001・21110001（大きな移動が遅い。F3-12）。
     * 加えて、基本の自己対戦の種 1004000（伏せた罠が「代わりに除外」で表になる。見張りが早すぎた F3-W）。
     */
    @Test
    fun `third-pass self-play on the seeds that found review b4 bugs`() {
        val seeds = listOf(
            "wider" to 30174004L, "wider" to 30174006L, "wider" to 30083000L, "wider" to 30512003L,
            "wider" to 39902000L, "wider" to 39902004L,
            "regular" to 20288002L, "regular" to 20725003L, "regular" to 20035002L, "regular" to 20525003L,
            "regular" to 21999001L, "regular" to 21999004L, "regular" to 21641003L, "regular" to 20538001L,
            "regular" to 21110001L, "regular" to 20827004L, "regular" to 20931004L
        )
        // 記録だけの癖：表側で置いたカードが場に残る、1手のログが長い、選んだカードをその場で発動できず戻した、場を離れた
        // カードに残った増減（次に場へ出るときに消える）、大きな攻撃力、決着のあとのお知らせ（出していない）。
        val soft = tolerated + setOf("activate-card-put-back", "state-off-field", "stat-over-cap", "notice-after-finish")
        val base = F3Kit.base()
        val broken = seeds.flatMap { (kind, seed) ->
            val set = seed / 1000
            val (label, game) = f3Game(kind, set, (seed % 1000).toInt(), f3Pool(kind, set, base))
            game.res.violations.filter { it.kind !in soft }.map { "$label seed=$seed: ${it.kind}: ${it.detail.take(400)}" }
        } + runGeneratedCardFuzz(firstSet = 1004, sets = 1, games = 1).flatMap { (game, r) ->
            r.violations.filter { it.kind !in tolerated }.map { "$game seed=${r.seed}: ${it.kind}: ${it.detail.take(400)}" }
        }
        assertEquals(broken.joinToString("\n"), emptyList<String>(), broken)
    }

    /**
     * 同じ3回目の自己対戦（[f3Game]）を、レビュー b4 の4回目（r-engine-fuzz-4）が不具合を見つけた種で回す。どれも a447b3a では
     * 決まりを破っていた：41206003（2つのコストで見せた同じカードが「直前に扱ったカード」に2度入り、選ぶ一覧に2枚並んだ。
     * F4-11、prompt-duplicate）、50614004（「カードを発動する」で置いたカードの【発動時】が、デッキの上から3枚送るコストのあとに
     * 2枚ドローしてデッキ切れ。F4-1）、50881004（②の発動がカードの発動になり、【発動時】の「相手は2枚ドローする」で相手が
     * デッキ切れ。F4-10）。加えて、その修正の確かめで回した 41260003（「当てはまるものを全て適用」の場合分けの1つが
     * 「相手は1枚ドローする」で、相手のデッキが空でも発動でき、相手がデッキ切れ。どれか1つの場合を処理できれば足りるとして
     * いた）。この4つは見直したので、効果でのデッキ切れ（deck-out-by-effect）も決まり破りとして数える。
     */
    @Test
    fun `fourth-pass self-play on the seeds that found review b4 fourth-pass bugs`() {
        val seeds = listOf("regular" to 41206003L, "wider" to 50614004L, "wider" to 50881004L, "regular" to 41260003L)
        val soft = tolerated + setOf("activate-card-put-back", "state-off-field", "stat-over-cap", "notice-after-finish")
        val base = F3Kit.base()
        val broken = seeds.flatMap { (kind, seed) ->
            val set = seed / 1000
            val (label, game) = f3Game(kind, set, (seed % 1000).toInt(), f3Pool(kind, set, base))
            game.res.violations.filter { it.kind !in soft }.map { "$label seed=$seed: ${it.kind}: ${it.detail.take(400)}" }
        }
        assertEquals(broken.joinToString("\n"), emptyList<String>(), broken)
    }

    /**
     * レビュー b5（r-engine-fuzz-5）の、原因を狙って作ったカード（[f5Pool]：F5Fuzz.kt の F5Kit）での自己対戦を、不具合を見つけた
     * 種で回す。応答で割り込めない効果を選ばせていないかの見張り（[F5Hooks]：response-non-quick）も付ける。どれも b1a4290 では
     * 決まりを破っていた：
     * - 60062001・60331001（F5-1：「カードを発動する」で発動したカード・儀式召喚・トークンの行き先を数えず、デッキ切れ）、
     * - 60040002・60074004・60130001・60517003・60542002・60566001・70071006・70072003・70106000（F5-2：前のコストで増える
     *   後のコストの量を、払う前に読んで一覧に出し、払うときに断った）、70165004・70165006（F5-2：除外するコストのあとの
     *   「除外されている数だけドロー」でデッキ切れ）、
     * - 60434002・60484003・60526000（F5-4：応答で起動効果を選ばせた）、60285002（F5-8：見せたことへの誘発が払っている
     *   途中で盤面を変え、一覧に出た発動が断られた）、61226003（F5-10：1手で86回の発動。上限まで、を確かめる）、
     * - この修正の途中の自己対戦で見つけた 60048001・60048003・60061000（互いを発動し合うカードの見積もりが終わらない）。
     * 70165000（レビューは F5-2 に数えた）は、いまは自分の【強制】の誘発の嵐がデッキを送り切ったあとに相手の効果のドローが
     * 来る、決まりどおりのデッキ切れなので入れない。効果でのデッキ切れ（deck-out-by-effect）も、ここでは決まり破りに数える。
     */
    @Test
    fun `fifth-pass self-play on the seeds that found review b5 bugs`() {
        val seeds = listOf(
            "regular5" to 60062001L, "regular5" to 60331001L,
            "regular5" to 60040002L, "regular5" to 60074004L, "regular5" to 60130001L, "regular5" to 60517003L,
            "regular5" to 60542002L, "regular5" to 60566001L,
            "wider5" to 70071006L, "wider5" to 70072003L, "wider5" to 70106000L, "wider5" to 70165004L, "wider5" to 70165006L,
            "regular5" to 60434002L, "regular5" to 60484003L, "regular5" to 60526000L, "regular5" to 60285002L,
            "regular5" to 61226003L,
            "regular5" to 60048001L, "regular5" to 60048003L, "regular5" to 60061000L
        )
        val soft = tolerated + setOf("activate-card-put-back", "state-off-field", "stat-over-cap", "notice-after-finish")
        val base = F3Kit.base()
        F5Hooks.install()
        try {
            val broken = seeds.flatMap { (kind, seed) ->
                val set = seed / 1000
                val (label, game) = f3Game(if (kind == "regular5") "regular" else "wider", set, (seed % 1000).toInt(), f5Pool(kind, set, base))
                val violations = game.res.violations.filter { it.kind !in soft }.map { "$label seed=$seed: ${it.kind}: ${it.detail.take(400)}" }
                // 1手の発動は、操作ごとの上限（誘発・効果が発動させたカード・応答を合わせて32）に、手そのものの発動を足した程度まで。
                val bound = if (game.extra.maxActivationsInMove > 2 * 32) {
                    listOf("$label seed=$seed: ${game.extra.maxActivationsInMove} activations in one move")
                } else emptyList()
                violations + bound
            }
            assertEquals(broken.joinToString("\n"), emptyList<String>(), broken)
        } finally {
            F3Hook.option = null
        }
    }

    /**
     * レビュー b5 の6回目（r-engine-fuzz-6）が見つけた種。
     * - 狙ったカード（[f5Pool]）の自己対戦：90199004・90064001・90242000・90017006・80203000・80203003・90433004・90386004・
     *   90427000（F6-3：999,999 体のトークンを出すカードの見積もりが、問い合わせのたびに100万回まわり、1回の一覧に最大
     *   824 ms・ターンの終わりに 773 ms かかった。決まり破りは無く、遅さは EstimateTokenTest が確かめる。ここでは、空きの
     *   数までに減らした見積もりでも決まりを破らないことを見る）。
     * - 画面の入口を通した自己対戦（[ctrlGame]、狙ったカードの山）：86330001（F6-1：「…ダメージを与え、自分の効果でダメージを
     *   与えたターンなら2枚ドロー」が、ダメージの出来事を見ない見積もりで一覧に出て、デッキが尽きて負けた）。デッキ切れが
     *   負けた側のドローフェイズ以外で起きたら決まり破りに数える（deck-out-by-effect）。
     */
    @Test
    fun `sixth-pass self-play on the seeds that found review b5 sixth-pass bugs`() {
        val seeds = listOf(
            "wider5" to 90199004L, "wider5" to 90064001L, "wider5" to 90242000L, "wider5" to 90017006L,
            "regular5" to 80203000L, "regular5" to 80203003L, "wider5" to 90433004L, "wider5" to 90386004L, "wider5" to 90427000L
        )
        val soft = tolerated + setOf("activate-card-put-back", "state-off-field", "stat-over-cap", "notice-after-finish")
        val base = F3Kit.base()
        F5Hooks.install()
        val broken = try {
            seeds.flatMap { (kind, seed) ->
                val set = seed / 1000
                val (label, game) = f3Game(if (kind == "regular5") "regular" else "wider", set, (seed % 1000).toInt(), f5Pool(kind, set, base))
                game.res.violations.filter { it.kind !in soft }.map { "$label seed=$seed: ${it.kind}: ${it.detail.take(400)}" }
            }
        } finally {
            F3Hook.option = null
        }
        val ctrlSeed = 86330001L
        val (ctrlLabel, ctrl) = ctrlGame(ctrlSeed, base = RgCardGen.base(), pool = f5Pool("regular5", ctrlSeed / 1000, base))
        val ctrlBroken = ctrl.violations.map { "$ctrlLabel seed=$ctrlSeed: ${it.kind}: ${it.detail.take(400)}" }
        assertEquals((broken + ctrlBroken).joinToString("\n"), emptyList<String>(), broken + ctrlBroken)
    }

    /**
     * 画面の入口（DuelController）を通した自己対戦（[ctrlGame]）を、レビュー b4 の4回目が見つけた種で回す。
     * 47300000（CPU 戦、見張りつき）：裏側でリリースされて墓地で公開になったカードが、同じ1歩の中で相手の効果のコストで
     * デッキへ戻り、見張りがリリースの行を漏れに数えた（F4-W。見張りの誤り、エンジンは正しい）。
     * 同じ組の残りの3戦（2人対戦・絞ったデッキも通る）も一緒に回す。
     */
    @Test
    fun `controller self-play on the seeds that found review b4 fourth-pass bugs`() {
        val base = RgCardGen.base()
        val pool = RgDecks.pool(47300, base, 40)
        val broken = (47300000L..47300003L).flatMap { seed ->
            val (game, r) = ctrlGame(seed, base = base, pool = pool)
            r.violations.map { "$game seed=${r.seed}: ${it.kind}: ${it.detail.take(400)}" }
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
