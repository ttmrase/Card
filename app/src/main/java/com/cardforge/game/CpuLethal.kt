package com.cardforge.game

import com.cardforge.model.Phase
import com.cardforge.model.Position

// ===========================================================================
// このターンに勝てるかの確かめ（h1 の決着の確かめを、CPU の「もしも」の盤面に移したもの）
//
// いまの CPU は1手先しか読まないので、「通常召喚してから2回攻撃すれば勝てる」盤面で、壁を伏せて終わることがある（h1 の負け筋
// #1）。この確かめは、自分のメインフェイズ1の判断の前に、決まった手順だけを数え切る：
//
// 1. 足し算だけの見込み：いま攻撃表示で攻撃できる自分のモンスター、表示を変えられる自分のモンスター（守備表示・裏側）、手札から
//    通常召喚できるモンスターのうち攻撃力のいちばん高いもの、の攻撃力の和が相手のライフに届かなければ、ここで終わり（「もしも」は
//    使わない。ほとんどの判断はここで終わる）。
// 2. 手順を少ない順に：何もしない／通常召喚1回（攻撃力の高い順。壁はそのまま）／表示を全部攻撃表示に／召喚と表示の変更。
//    相手の見えているモンスターを数に入れた足し算の上限（[CpuLethal.damageBound]）が相手のライフに届く手順だけを、CPU の
//    「もしも」の盤面（相手の見えないカードは中身の無い代わりのカード。相手は応答しない）で打ち、バトルフェイズを決まった攻撃の
//    決まり（[CpuLethal.nextStrike]）で打って、相手のライフが0になるかを見る。
// 3. 勝てる手順があれば、本物の盤面でその手順を打ち、メインフェイズ1を終えて、同じ攻撃の決まりで攻撃する。相手の応答で手順が
//    崩れたら（打つはずの手が打てない・打った手が思ったとおりにならない）、その盤面でもう一度確かめる。
//
// 1ターンに使う「もしも」は [CpuLethalRule.cap] まで。1つの手順の重さは盤面で大きく違う（盤面の状態を読む回数で、2 万回から 200 万
// 回を超えるものまで）ので、状態を読む回数にも1ターンの固い上限 [CpuLethalRule.work] を付けられる：届いたら、手順の途中でもその場で
// やめて、いつもの手にする。確かめ直すのは、攻撃に関わる盤面（自分のモンスター・手札のモンスター・通常召喚・相手のモンスターの
// 見えていること・相手のライフ・表側の魔法と罠）が変わったときだけ。
//
// 攻撃そのものができないとき（[CpuLethalRule.lock]）：「攻撃できない」効果が出ていれば、どの手順も勝てない。写しの盤面で分かる
// もの（見えているカード）なら、手順を試すだけ無駄になる。相手の手札で働くもの（写しでは中身の無いカードになる）なら、確かめは
// 毎ターン「勝てる」と間違え、メインフェイズ1を切り上げて、攻撃を1度も宣言できない（o1 の独立の確かめで、18 ターン続いた対戦が
// あった）。そこで、攻撃表示でまだ攻撃していない自分のモンスターがいるのに、どれも攻撃を始められなかったら（写しの盤面でも、本物の
// バトルフェイズでも）、本物の自分のバトルフェイズで1体でも攻撃を始められると分かるまで、確かめない。読むのは、CPU が自分で
// 見た「攻撃を始められたか」だけ。
//
// 公平さ：読むのは、自分のカード、相手のライフ、相手の場の見えていること（表側のモンスターの攻撃力、裏側・守備表示のモンスターの
// 数）、それと CPU のいつもの「もしも」の盤面だけ。相手の見えないカード（手札・伏せ・裏側の中身）は使わない。応答が無いとして
// 確かめるのは、伏せたカードの中身が人にも分からないから（「応答が無ければ勝てる」で決める）。
//
// 既定（[CpuTuning.lethal] が null）では何もしない：いまの CPU とまったく同じに打つ。
// ===========================================================================

/**
 * このターンに勝てるかの確かめの決まり。
 *
 * - [cap]：1ターンに確かめに使ってよい「もしも」の数。
 * - [work]：1ターンに、その「もしも」の中で盤面の状態を読んでよい回数（固い上限。[DeepBudget.hard] と同じ数え方・止め方）。既定は
 *   上限なし。
 * - [beatable]：true なら、足し算の上限に [CpuLethal.beatableBound] も使う（倒す相手ごとに、それより強い自分のモンスターが1体ずつ
 *   要る）。試す手順が減る代わりに、効果で相手のモンスターをどかす・攻撃力を上げて勝つ手順は、ほとんど見落とす。
 * - [lock]：true なら、自分のモンスターが攻撃そのものをできないと分かっている間は確かめない（上の「攻撃そのものができないとき」）。
 */
data class CpuLethalRule(val cap: Int = 4, val work: Long = Long.MAX_VALUE, val beatable: Boolean = false, val lock: Boolean = false) {
    init {
        require(cap >= 1) { "cap $cap" }
        require(work >= 1L) { "work $work" }
    }
}

internal object CpuLethal {

    /**
     * 手順のあと、攻撃だけで相手に与えられる戦闘ダメージの上限（足し算だけ。効果による強化や、相手のモンスターがいても直接攻撃
     * できる効果は数えないので、それで勝てる手順は見落とす）。攻撃するモンスターの攻撃力の組を A として：
     * - 相手のモンスターを全部倒してから直接攻撃する：A の和 − 相手の表側攻撃表示のモンスターの攻撃力の和 − 表側守備表示の
     *   相手の数だけの A の小さいもの（その攻撃はダメージにならない）。相手に裏側のモンスターが1体でもいれば、この道は無い：
     *   攻撃の決まり（[nextStrike]）は中身の分からない裏側には攻撃しないので、裏側は残り、直接攻撃もできない（f1 の2回目：
     *   この道だけで通る手順は、勝てない「もしも」だった）。
     * - 全部は倒さない：表側攻撃表示の相手との戦闘だけ（1体に1回）で、高々 A の大きいものからその数だけの和。
     * [attackers] は手順のあとで攻撃に出る自分のモンスターの攻撃力。[attacksFaceDown] なら、裏側のモンスターも守備表示の相手と同じに
     * 倒せるものとして数える（いつもの攻撃の決め方は、攻撃力が高ければ裏側も攻撃する：対戦の中の覚えの守りが使う）。[atkOf] は
     * 相手の表側のモンスターの攻撃力の読み方。
     */
    fun damageBound(attackers: List<Long>, opp: PlayerState, attacksFaceDown: Boolean = false, atkOf: (CardInstance) -> Int = { it.atkValue }): Long {
        val sorted = attackers.sortedDescending()
        val shown = opp.monsters.filter { !it.faceDown && it.position == Position.ATTACK }
        val blockers = opp.monsters.size - shown.size
        val closed = !attacksFaceDown && opp.monsters.any { it.faceDown }
        val clear = if (!closed && sorted.size >= opp.monsters.size) sorted.sum() - shown.sumOf { atkOf(it).toLong() } - sorted.takeLast(blockers).sum() else Long.MIN_VALUE
        val partial = sorted.take(shown.size).sum()
        return maxOf(clear, partial)
    }

    /**
     * [damageBound] より狭い足し算の上限：モンスターとの戦闘は、相手より攻撃力の高い（表側守備表示の相手なら、守備力より攻撃力の
     * 高い）自分のモンスターでしか行わず（攻撃の決まり [nextStrike] は、残って倒せる相手だけを攻撃する）、1体のモンスターは1度しか
     * 攻撃しない。だから：
     * - 全部倒してから直接攻撃する道は、相手のモンスターの1体ずつに、それより強い別々の自分のモンスターがいるときだけ。ダメージは
     *   高々、A の和 − 表側攻撃表示の相手の攻撃力の和 − 表側守備表示の相手を倒すのに使う攻撃力の和（倒せるうちでいちばん弱いもの）。
     * - 全部は倒さない道は、表側攻撃表示の相手との攻撃力の差の和（強い自分のモンスターから、弱い相手へ）。
     * [attackers] は手順のあとで攻撃に出る自分のモンスターの攻撃力、[atkOf]・[defOf] は相手の表側のモンスターの攻撃力・守備力。
     * 足し算だけなので、相手がいても直接攻撃できる効果や、手順の途中の効果（モンスターを破壊する・攻撃力を上げる）は数えない。
     */
    fun beatableBound(attackers: List<Long>, opp: PlayerState, atkOf: (CardInstance) -> Int = { it.atkValue }, defOf: (CardInstance) -> Int = { it.defValue }): Long {
        val mine = attackers.sortedDescending()
        val shown = ArrayList<Long>()
        val walls = ArrayList<Long>()
        var closed = false
        for (m in opp.monsters) when {
            m.faceDown -> closed = true
            m.position == Position.ATTACK -> shown += atkOf(m).toLong()
            else -> walls += defOf(m).toLong()
        }
        shown.sort()
        walls.sort()
        var clear = Long.MIN_VALUE
        val need = (shown + walls).sortedDescending()
        if (!closed && mine.size >= need.size && need.indices.all { mine[it] > need[it] }) {
            // 壁を倒すのに使うもの：弱い壁から、それに勝てるいちばん弱いもの（表側攻撃表示の相手の分は考えない：上限なので、少なめでよい）。
            val rest = ArrayList(mine.asReversed())
            var spent = 0L
            for (w in walls) spent += rest.removeAt(rest.indexOfFirst { it > w })
            clear = mine.sum() - shown.sum() - spent
        }
        var partial = 0L
        var sum = 0L
        for (i in 0 until minOf(mine.size, shown.size)) {
            sum += mine[i] - shown[i]
            partial = maxOf(partial, sum)
        }
        return maxOf(clear, partial)
    }

    /**
     * [seat] のモンスターが、攻撃そのものをできないか：攻撃表示でまだ攻撃していないモンスターがいるのに、どれも攻撃を始められない
     * （[GameEngine.canStartAttack]）。自分のバトルフェイズで尋ねる。攻撃表示のモンスターがいなければ、分からないので false。
     */
    fun attackLocked(engine: GameEngine, seat: Int, asked: () -> Unit = {}): Boolean {
        val st = engine.state
        if (st.finished || st.phase != Phase.BATTLE || st.turnPlayerIndex != seat) return false
        val ready = st.players[seat].monsters.filter { !it.faceDown && it.position == Position.ATTACK && !it.hasAttacked }
        return ready.isNotEmpty() && ready.none { asked(); engine.canStartAttack(it) }
    }

    /**
     * 攻撃の決まり：直接攻撃できるモンスターがいれば、その中で攻撃力のいちばん高いもので直接攻撃。いなければ、見えている相手の
     * モンスターのうち、こちらが残って倒せる相手（攻撃の見通しで分かるもの。裏側で中身の分からない相手は選ばない）を、与える
     * ダメージの大きい順（同じなら攻撃力の低いこちらのモンスターで）。どれも無ければ null（もう攻撃しない）。見通しは [seat] から
     * 見たもの。[skip] のモンスターは選ばない（宣言できなかったもの）。[asked] はエンジンへの問い合わせごとに呼ぶ。
     */
    fun nextStrike(engine: GameEngine, seat: Int, skip: Set<CardInstance> = emptySet(), asked: () -> Unit = {}): Pair<CardInstance, CardInstance?>? {
        val st = engine.state
        if (st.phase != Phase.BATTLE || st.turnPlayerIndex != seat) return null
        // 攻撃力の高い順（同じなら場の順）に尋ね、直接攻撃できるものが見つかれば、残りは尋ねない（全部に尋ねてから選ぶのと同じ答え）。
        val able = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        for (a in st.players[seat].monsters.filter { it !in skip }.sortedByDescending { it.atkValue }) {
            asked()
            if (!engine.canStartAttack(a)) continue
            able += a
            asked()
            if (!engine.canAttackDirectlyWith(a)) continue
            asked()
            if (engine.previewAttack(a, null, viewer = seat) !is AttackPreview.CannotAttack) return a to null
        }
        if (able.isEmpty()) return null
        val attackers = st.players[seat].monsters.filter { it in able }
        var best: Triple<CardInstance, CardInstance, Int>? = null
        asked()
        for (t in engine.attackTargets()) for (a in attackers) {
            asked()
            val pv = engine.previewAttack(a, t, viewer = seat) as? AttackPreview.Battle ?: continue
            val r = pv.result
            if (t !in r.destroyed || a in r.destroyed) continue
            val dmg = if (r.damagedPlayer == 1 - seat) r.damage else 0
            val b = best
            if (b == null || dmg > b.third || (dmg == b.third && a.atkValue < b.first.atkValue)) best = Triple(a, t, dmg)
        }
        return best?.let { it.first to it.second }
    }
}
