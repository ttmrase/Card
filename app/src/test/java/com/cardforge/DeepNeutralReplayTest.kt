package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlaySeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深く読む設定（d1：[CpuDepth]）を足しても、既定の CPU は基のコミット（cf31ac7）とまったく同じに打つ。
 *
 * 下の表（[GOLDEN]）は、基のコミットの本体のクラスで [DeepGoldenDigest] を動かして書き出した、CPU どうしの対戦のログの要約
 * （ライブラリ8つ × 6 局、種 6,900,001〜）。同じ対戦を、いまの本体の既定の CPU と、深さ 0 のままほかの深さの値を変えた CPU で
 * 打ち、要約（ログの全部の行の文・種類・席と、決着・ライフ・手札・デッキの枚数）が1局も違わないことを確かめる。
 * 大きな確かめ（ライブラリ8つ × 64 局）は、手引き（plan/handoff/d1-cpu-depth.md）に。
 *
 * 同じ表で、深く読む CPU も確かめる（レビュー d1）：決して手を替えない深い CPU は、いまの CPU と同じ対戦になる（読みの中の
 * ことが本物の対戦に漏れない）。読みが例外で終わっても、いまの CPU の手になる。同じ対戦は同じに打つ。
 */
class DeepNeutralReplayTest {

    /** [tuning] の CPU の席。作った CPU は [made] に入れ、[setUp] を呼ぶ（深い読みの記録を読む・調べものの口を付ける）。 */
    private fun seat(tuning: CpuTuning, made: MutableList<AiController>? = null, setUp: (AiController) -> Unit = {}) =
        SeatFactory { engine, state, seat, _ ->
            val c = AiController(engine, seat, tuning = tuning).also { setUp(it); made?.add(it) }
            SelfPlaySeat(c, AiInteraction(state, seat, tuning))
        }

    /** [GOLDEN] の行（ライブラリごとに先頭から [perLibrary] 局。[libs] があれば、そのライブラリだけ）。 */
    private fun golden(perLibrary: Int = Int.MAX_VALUE, libs: Set<String>? = null): List<String> =
        GOLDEN.trim().lines().map { it.trim() }.groupBy { it.substringBefore(' ') }
            .filterKeys { libs == null || it in libs }.values.flatMap { it.take(perLibrary) }

    private fun replay(seat: SeatFactory, perLibrary: Int = Int.MAX_VALUE, libs: Set<String>? = null): List<String> {
        val out = ArrayList<String>()
        val byLib = golden(perLibrary, libs).map { it.split(" ") }.groupBy { it[0] }
        for ((name, rows) in byLib) {
            val lib = DeepLibraries.byName(name)
            for ((g, row) in rows.withIndex()) {
                val seed = row[1].toLong()
                val r = CpuSelfPlay.play(DeepGoldenDigest.duel(lib, seed, g), seat, seat)
                out += "$name $seed ${r.digest} ${r.winner} ${r.turns}"
            }
        }
        return out
    }

    @Test
    fun `the default cpu plays exactly as the base commit`() {
        assertEquals(golden(), replay(CpuSelfPlay.PLAIN))
    }

    /**
     * 深さ 0 のまま、ほかの深さの値を、深く読めば対戦が変わる値にした CPU（ライブラリごとに 3 局：組の時間を抑える）。
     * メインフェイズも攻撃も読み（main・battle）、上限は広く、点数が下がっても手を替える（margin −10⁹）：深い読みが1つでも
     * 動けば手が変わる。深く読んだ判断が1つも無いことも確かめる（レビュー d1 の D1-R3：前の値は main と battle を切っていたので、
     * 深さ 0 を見ずに読む誤りがあっても通った）。
     */
    @Test
    fun `with plies 0 the depth settings change no game`() {
        val odd = CpuTuning(depth = CpuDepth(plies = 0, width = 7, decisionSims = 500, turnSims = 5000, margin = -1e9,
            policySims = 1, battle = true, main = true, replySims = 5))
        val made = ArrayList<AiController>()
        assertEquals(golden(3), replay(seat(odd, made), 3))
        assertEquals(0L, made.sumOf { it.deepStats.decisions + it.deepStats.rollouts })
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 深く読む CPU を、いまの CPU の対戦で確かめる（レビュー d1 の D1-R4・R5・R6）。安いライブラリ4つ、ライブラリごとに先頭の局。
    // -----------------------------------------------------------------------------------------------------------------

    /** 読む設定：決めた3つと、相手の次のターンまで読むもの。 */
    private val depths = listOf(
        "LIGHT" to CpuDepth.LIGHT, "BATTLE" to CpuDepth.BATTLE, "STRONG" to CpuDepth.STRONG,
        "plies2" to CpuDepth(plies = 2, policySims = 2, replySims = 2, decisionSims = 40, turnSims = 160, decisionWork = 4000, turnWork = 16000)
    )

    /**
     * 決して手を替えない深い CPU（margin +∞）は、読みをすべて打ってから、いまの CPU の手を打つ：読みの中のことが本物の対戦に
     * 漏れなければ（このターンに打った回数・カード・ログ・乱数など）、いまの CPU とまったく同じ対戦になる（D1-R4：読みが本物の
     * ターンの「打った回数」を書き換える誤りを、前の組のテストは見つけなかった）。両方の席が深い CPU。
     */
    @Test
    fun `a deep cpu that never switches plays exactly as today's cpu`() {
        for ((name, d) in depths) {
            val made = ArrayList<AiController>()
            val games = if (name == "plies2") 1 else 2
            assertEquals(name, golden(games, CHEAP), replay(seat(CpuTuning(depth = d.copy(margin = Double.POSITIVE_INFINITY)), made), games, CHEAP))
            assertTrue("$name: no look-ahead ran", made.sumOf { it.deepStats.rollouts } > 0)
        }
    }

    /**
     * 読みが例外で終わったら、その判断はいまの CPU の手になり、対戦は止まらない（D1-R5：例外のあとに読みを続けず、いまの CPU の
     * 手に戻ることを、前の組のテストは確かめていなかった）。点数を読むところ（[AiController.onDeep] の leaf の行）で例外を出す。
     * (a) どの読みも例外：深く読んだ判断は、どれも最初の読み（「やめる」）で、いまの CPU の手になる。いまの CPU と同じ対戦。
     * (b) 読み3本に1本だけ例外（数えて決めるので、判断の中のどの読みでも起こる）：例外の出た判断はいまの CPU の手になる。
     * ほかの判断も手を替えない（margin +∞）ので、いまの CPU と同じ対戦になる。
     */
    @Test
    fun `a look-ahead that throws falls back to today's move`() {
        fun fail(): Nothing = throw IllegalStateException("forced failure inside a look-ahead")
        for ((name, d) in depths.take(3)) {
            val every = ArrayList<AiController>()
            val throwing = seat(CpuTuning(depth = d), every) { c -> c.onDeep = { line -> if (line.startsWith("    leaf:")) fail() } }
            assertEquals("$name, every look-ahead throws", golden(2, CHEAP), replay(throwing, 2, CHEAP))
            val decisions = every.sumOf { it.deepStats.decisions }
            val failed = every.sumOf { it.deepStats.failed }
            assertTrue("$name: no look-ahead failed", failed > 0)
            assertEquals("$name: every deep decision fell back", decisions, failed + every.sumOf { it.deepStats.exhausted })

            val some = ArrayList<AiController>()
            var leaves = 0
            val third = seat(CpuTuning(depth = d.copy(margin = Double.POSITIVE_INFINITY)), some) { c ->
                c.onDeep = { line -> if (line.startsWith("    leaf:") && leaves++ % 3 == 2) fail() }
            }
            assertEquals("$name, one look-ahead in three throws", golden(2, CHEAP), replay(third, 2, CHEAP))
            assertTrue("$name: no look-ahead failed", some.sumOf { it.deepStats.failed } > 0)
        }
    }

    /**
     * 深く読む CPU は、同じ対戦を同じに打つ（D1-R6：前のテストは小さな局面3つだけで、読む手の並びが時計で変わる誤りを見つけ
     * なかった）。新しい CPU で、同じ対戦を2回打って、ログの要約を比べる。両方の席が深い CPU。
     */
    @Test
    fun `the deep cpu plays the same full games the same way`() {
        for ((name, d) in depths.take(3)) {
            val first = replay(seat(CpuTuning(depth = d)), 1, CHEAP)
            val again = replay(seat(CpuTuning(depth = d)), 1, CHEAP)
            assertEquals(name, first, again)
        }
    }

    private companion object {
        /** 深い CPU の確かめに使う、対戦の速いライブラリ。 */
        val CHEAP = setOf("starter", "beatdown", "tokens", "summon")

        /** 基のコミット cf31ac7 の本体で書き出したもの（[DeepGoldenDigest]、DEEP_GOLDEN_GAMES=6、DEEP_GOLDEN_SEED=6900001）。 */
        const val GOLDEN = """
starter 6900001 2594203365638066344 1 10
starter 6900002 -8275572772096934645 0 31
starter 6900003 -938046439656591735 1 19
starter 6900004 343949675285567672 1 5
starter 6900005 12194317811323268 0 7
starter 6900006 -7235935882577395044 1 8
beatdown 6900001 206815902384426297 0 7
beatdown 6900002 -678747052999680689 0 7
beatdown 6900003 3145696715230416641 1 15
beatdown 6900004 8092825228057698366 1 5
beatdown 6900005 22013478120410105 0 5
beatdown 6900006 8953608096462573122 0 5
effects 6900001 -1630689304384754642 1 31
effects 6900002 6458464319368394573 1 8
effects 6900003 -5642959982318921210 0 8
effects 6900004 4601537115014059824 1 5
effects 6900005 4675031841934611870 0 7
effects 6900006 768113508372659973 1 8
traps 6900001 2648760119646357270 1 10
traps 6900002 -7413464937432524848 1 20
traps 6900003 -3542708279294862377 0 24
traps 6900004 5433107015564426757 0 6
traps 6900005 -4381783696835437589 1 6
traps 6900006 -3968377357510654724 1 32
tokens 6900001 7465214981446393363 0 15
tokens 6900002 -8115259327058426221 1 10
tokens 6900003 -2693527951132039041 0 38
tokens 6900004 -1104703876136383588 1 15
tokens 6900005 3208672110262248926 0 58
tokens 6900006 2839298926684603983 0 11
removal 6900001 683980332823970539 0 42
removal 6900002 -6324693276165581819 0 42
removal 6900003 7600994493339704549 0 6
removal 6900004 -4351782666503842885 1 29
removal 6900005 -677774655133459001 1 43
removal 6900006 -5253107613815929659 1 4
summon 6900001 -2819706259094632914 0 7
summon 6900002 -2207462181719527565 0 7
summon 6900003 -2736563170127501547 1 7
summon 6900004 -1492500903063379212 0 14
summon 6900005 8212497408776175253 0 7
summon 6900006 7508504024803722948 1 8
burn 6900001 7035380637276566833 1 12
burn 6900002 2349277167184404558 0 7
burn 6900003 -6885858573825730894 1 11
burn 6900004 1179015987803039540 1 5
burn 6900005 -4209181019841972251 1 37
burn 6900006 -3232975132569320068 0 24
"""
    }
}
