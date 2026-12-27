package com.cardforge.game

// ===========================================================================
// 読みの組み立て（d2）：設定の「CPU の読み」の段が、製品の CPU の上に載せる読み
//
// 1つの組み立て（[CpuReadingPlan]）は、いつも読む深さ（[CpuTuning.depth]：d1 の深い CPU）と、ターンの山場の読み
// （[CpuFocus.turning]：t1・o1）の組。設定の3つの段（はやい・ふつう・じっくり）がどの組み立てを使うかは、
// [CpuProduct.READING_FAST]・[CpuProduct.READING_NORMAL]・[CpuProduct.READING_DEEP] の1行ずつで決める（ui/DuelController.kt の
// CpuReading.applyTo は、段をそれに振り分けるだけ）。
//
// [CpuReadingPlans] は、測る候補の全部（d2 の覚え書き「候補」）。どの候補も、深く読むのは山場の読みだけで、その上限は固い
// （[DeepBudget.hard]：上限に届いたら、エンジンの処理の途中でもその場で打ち切り、その判断はいつもの CPU の手にする）。
//
// 既定の調整値（[CpuTuning.NEUTRAL]）と、決めた深さの設定（[CpuDepth.LIGHT]・[CpuDepth.BATTLE]・[CpuDepth.STRONG]。柔らかい
// 上限のまま）は、ここでは何も変わらない。
//
// 公平さ：山場の読みは、いつも読む CPU の読みと同じ写しの盤面（相手の見えないカードは中身の無い代わりのカード）だけで打つ。
// 印は CPU 自身の1手先読みの点数と攻撃の値だけから決める。
// ===========================================================================

/**
 * 読みの組み立て1つ。[depth] はいつも読む深さ（候補はどれも [CpuDepth.OFF]：深く読むのは山場の読みだけ）、[turning] は山場の読み
 * （null なら読まない）。
 *
 * [name] は、「CPUを鍛える」の記録で、確かめをどの読みで打ったかを呼ぶ名前（保存の名前。learn の確かめの記録の、読みの深さの名前の
 * 欄に入る。16 文字まで）。中身を替えたら、名前も替える：前の中身で確かめた結果を、新しい中身のものと言わないため。
 */
data class CpuReadingPlan(val name: String, val depth: CpuDepth = CpuDepth.OFF, val turning: CpuTurning? = null) {
    init {
        require(name.isNotEmpty() && name.length <= 16) { "name $name" }
    }

    /**
     * [tuning] の読み（いつも読む深さと山場の読み）だけを、この組み立てにする。重み・カードの値・製品の決まり（覚え・確かめ・
     * デッキの残りの差）・知ってよいことの段階はそのまま。もうそうなっていれば、同じ物を返す。
     */
    fun applyTo(tuning: CpuTuning): CpuTuning =
        if (tuning.depth == depth && tuning.focus.turning == turning) tuning
        else tuning.copy(depth = depth, focus = tuning.focus.copy(turning = turning))

    /**
     * 山場の読みの1ターンの手間の上限を [turnWork] にしたもの（1つの判断の上限は、いまの上限と [turnWork] の小さいほう）。
     * 名前は候補の名前（「-」の前）に上限を付けたもの（例：B-400K）。時間の上限だけに外れた候補を、小さな上限でもう一度
     * 試すためのもの（d2 の覚え書き「選び方」）。
     */
    fun withTurnWork(turnWork: Long): CpuReadingPlan {
        val t = requireNotNull(turning) { "$name reads nothing" }
        require(turnWork > 0) { "turnWork $turnWork" }
        val d = t.depth.copy(turnWork = turnWork, decisionWork = minOf(t.depth.decisionWork, turnWork))
        return CpuReadingPlan(name.substringBefore('-') + "-" + CpuReadingPlans.short(turnWork), depth, t.copy(depth = d))
    }
}

/**
 * 測る候補の全部（d2）。どれも製品の組み立て（[CpuProduct.compose]）の上に載せる。手間の上限は、盤面の状態を読んだ回数
 * （[CpuDepth.decisionWork]・[CpuDepth.turnWork]）で、固い。
 */
object CpuReadingPlans {
    /** F：深く読まない（設定の「はやい」。d2 の前の「ふつう」）。名前は、深く読まない確かめの前からの名前（learn の DepthNames.OFF）。 */
    val F = CpuReadingPlan("OFF")

    /** A：迷う攻撃だけを [CpuDepth.BATTLE] で読む。1つの判断・1ターンの上限 20 万回（t1 の手順 A、o1 で持ってきたもの）。 */
    val A = CpuReadingPlan("A-200K", turning = CpuTurning(setOf(TurningSign.CLOSE), CpuDepth.BATTLE.capped(200_000L)))

    /** A-all：攻撃の判断をいつも、決めた設定 [CpuDepth.BATTLE] と同じに読む。上限は A と同じ 20 万回で、固い。 */
    val A_ALL = CpuReadingPlan("AALL-200K", turning = CpuTurning(setOf(TurningSign.EVERY_ATTACK), CpuDepth.BATTLE.capped(200_000L)))

    /** B：迷うメインフェイズの判断と攻撃を [CpuDepth.LIGHT] で読む。上限 80 万回（t1 の手順 B）。設定の「ふつう」（既定）。 */
    val B = CpuReadingPlan("B-800K", turning = CpuTurning(setOf(TurningSign.CLOSE), CpuDepth.LIGHT.capped(800_000L)))

    /** B-all：攻撃の判断はいつも、メインフェイズは迷うときだけ、[CpuDepth.LIGHT] で読む。上限は B と同じ 80 万回。 */
    val B_ALL = CpuReadingPlan("BALL-800K",
        turning = CpuTurning(setOf(TurningSign.CLOSE, TurningSign.EVERY_ATTACK), CpuDepth.LIGHT.capped(800_000L)))

    /**
     * C-hard：どの判断も、決めた設定 [CpuDepth.LIGHT] と同じに読む。上限は [CpuDepth.LIGHT] のもの（1つの判断 200 万回・1ターン
     * 600 万回）で、固い（決めた設定 [CpuDepth.LIGHT] そのものは柔らかい上限のまま）。
     */
    val C_HARD = CpuReadingPlan("CHARD-6M",
        turning = CpuTurning(setOf(TurningSign.EVERY_MAIN, TurningSign.EVERY_ATTACK), CpuDepth.LIGHT))

    /**
     * S：山場をもっと深く読む：迷うメインフェイズの判断と攻撃（B と同じ印）を [CpuDepth.STRONG]（読みの中の CPU も1つの判断で2手まで
     * 試す）で読む。上限は [CpuDepth.STRONG] のもの（1つの判断 200 万回・1ターン 600 万回）で、固い。設定の「じっくり」（d2 のあとの
     * 持ち主の決め。測った値と、決まりを替えたことは [CpuProduct.READING_DEEP]）。
     */
    val S = CpuReadingPlan("S-6M", turning = CpuTurning(setOf(TurningSign.CLOSE), CpuDepth.STRONG))

    /** 候補の全部（F が先頭）。 */
    val ALL: List<CpuReadingPlan> = listOf(F, A, A_ALL, B, B_ALL, C_HARD, S)

    /** 実験の席の名前（F・A・AALL・B・BALL・CHARD・S）から候補を引く。 */
    fun byId(id: String): CpuReadingPlan = when (id.uppercase()) {
        "F" -> F
        "A" -> A
        "AALL", "A-ALL" -> A_ALL
        "B" -> B
        "BALL", "B-ALL" -> B_ALL
        "CHARD", "C-HARD" -> C_HARD
        "S" -> S
        else -> throw IllegalArgumentException("candidate $id")
    }

    /** 1つの判断・1ターンの手間の上限をどちらも [work] にした深さ。 */
    private fun CpuDepth.capped(work: Long): CpuDepth = copy(turnWork = work, decisionWork = work)

    /** 手間の数の短い書き方（名前に使う）：600 万 → 6M、80 万 → 800K、ほかはそのまま。 */
    internal fun short(work: Long): String = when {
        work % 1_000_000L == 0L -> "${work / 1_000_000L}M"
        work % 1_000L == 0L -> "${work / 1_000L}K"
        else -> work.toString()
    }
}
