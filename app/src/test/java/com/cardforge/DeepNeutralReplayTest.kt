package com.cardforge

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlaySeat
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 深く読む設定（d1：[CpuDepth]）を足しても、既定の CPU は基のコミット（cf31ac7）とまったく同じに打つ。
 *
 * 下の表（[GOLDEN]）は、基のコミットの本体のクラスで [DeepGoldenDigest] を動かして書き出した、CPU どうしの対戦のログの要約
 * （ライブラリ8つ × 6 局、種 6,900,001〜）。同じ対戦を、いまの本体の既定の CPU と、深さ 0 のままほかの深さの値を変えた CPU で
 * 打ち、要約（ログの全部の行の文・種類・席と、決着・ライフ・手札・デッキの枚数）が1局も違わないことを確かめる。
 * 大きな確かめ（ライブラリ8つ × 160 局）は、手引き（plan/handoff/d1-cpu-depth.md）に。
 */
class DeepNeutralReplayTest {

    private fun seat(tuning: CpuTuning) = SeatFactory { engine, state, seat, _ ->
        SelfPlaySeat(AiController(engine, seat, tuning = tuning), AiInteraction(state, seat, tuning))
    }

    /** [GOLDEN] の行（ライブラリごとに先頭から [perLibrary] 局）。 */
    private fun golden(perLibrary: Int = Int.MAX_VALUE): List<String> =
        GOLDEN.trim().lines().map { it.trim() }.groupBy { it.substringBefore(' ') }.values.flatMap { it.take(perLibrary) }

    private fun replay(seat: SeatFactory, perLibrary: Int = Int.MAX_VALUE): List<String> {
        val out = ArrayList<String>()
        val byLib = golden(perLibrary).map { it.split(" ") }.groupBy { it[0] }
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

    /** 深さ 0 のまま、ほかの深さの値を全部変えた CPU（ライブラリごとに 3 局：組の時間を抑える）。 */
    @Test
    fun `with plies 0 the depth settings change no game`() {
        val odd = CpuTuning(depth = CpuDepth(plies = 0, width = 7, decisionSims = 3, turnSims = 9, decisionWork = 1, turnWork = 1,
            margin = -500.0, policySims = 1, battle = false, main = false, replySims = 5))
        assertEquals(golden(3), replay(seat(odd), 3))
    }

    private companion object {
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
