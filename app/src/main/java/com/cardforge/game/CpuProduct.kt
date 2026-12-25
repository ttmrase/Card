package com.cardforge.game

// ===========================================================================
// 製品の CPU：対戦で使う CPU の組み立て
//
// AI 戦の CPU は、鍛えた値（「CPUを鍛える」。無ければいまの値）と設定の「CPU の読み」（読みの深さ）の上に、ここの決まりを載せて
// 作る（ui/DuelController.kt の duelCpu）。CPU どうしの確かめ（「CPUを鍛える」の確かめの対戦）も、同じ決まりで打つ。
//
// 載せるのは、測って対戦に使うと決めたものだけ（f1：強さが下がらず、CPU の番の考えが長くならないもの）。どの決まりも CPU の
// 中のことで、対戦の前には何も測らず、何も保存しない。既定の調整値（[CpuTuning.NEUTRAL]）そのものは、いまの CPU のまま。
// ===========================================================================

object CpuProduct {
    /**
     * 対戦の中の覚え（CpuMoveMemory.kt）の、対戦で使う決まり。3回試して上がらなかった手は試さない。ただし、とどめになりうる手・
     * 強い相手が出たあとの手・自分の場やライフが変わったあとの手は別に試し、どちらかのライフが 2000 以下の勝負どころでは全部を
     * 試し、外した手も5回目ごとに試し直す（f1 の穴探しの局面と、影の確かめ）。
     */
    val MEMORY: CpuMemoryRule? = CpuMemoryRule(
        tries = 3, finisher = true, ownMonsters = true, lowLife = true, threat = true, turningLife = 2000, retryGap = 4
    )

    /**
     * このターンに勝てるかの確かめ（CpuLethal.kt）の、対戦で使う決まり。null なら使わない：**いまは使わない**。
     *
     * 測った値（f1 の F3・F4。上限は1ターンに「もしも」2回：罠の多いライブラリで、覚えと一緒に使って、いちばん重いターンもいまの
     * CPU のいちばん重いターンに収まる数）：罠・効果・効果ダメージのライブラリで勝ち負けが変わった局は、確かめの有利が 15、
     * 不利が 0（3,024 局）。ただしトークンの多いライブラリでは、自分のターンの盤面の状態を読んだ数の 99 % 点が、いまの CPU より
     * 4 % 多くなる（確かめの「もしも」が、ふだんのターンより重い）。「CPU の番を長くしない」に届かないので、入れるかは持ち主が
     * 決める（入れるなら、ここを [CpuLethalRule] にする）。
     */
    val LETHAL: CpuLethalRule? = null

    /** [tuning]（鍛えた値・読みの深さ）に、製品の決まりを載せる。もう載っていれば、そのまま返す。 */
    fun compose(tuning: CpuTuning): CpuTuning =
        if (tuning.memory == MEMORY && tuning.lethal == LETHAL) tuning else tuning.copy(memory = MEMORY, lethal = LETHAL)
}
