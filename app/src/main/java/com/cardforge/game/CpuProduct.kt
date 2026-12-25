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
     * このターンに勝てるかの確かめ（CpuLethal.kt）の、対戦で使う決まり。null なら使わない。上限は1ターンに「もしも」2回：罠の多い
     * ライブラリで、覚えと一緒に使って、いちばん重いターンもいまの CPU のいちばん重いターンに収まる数（f1 の F3。確かめの
     * 「もしも」1回は、罠の多い盤面では状態の読み 150 万回ほどになる）。
     */
    val LETHAL: CpuLethalRule? = CpuLethalRule(cap = 2)

    /** [tuning]（鍛えた値・読みの深さ）に、製品の決まりを載せる。もう載っていれば、そのまま返す。 */
    fun compose(tuning: CpuTuning): CpuTuning =
        if (tuning.memory == MEMORY && tuning.lethal == LETHAL) tuning else tuning.copy(memory = MEMORY, lethal = LETHAL)
}
