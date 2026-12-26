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
// 1ターンに使う「もしも」は [CpuLethalRule.cap] まで（重い盤面でも CPU の番を長くしない）。確かめ直すのは、攻撃に関わる盤面
// （自分のモンスター・手札のモンスター・通常召喚・相手のモンスターの見えていること・相手のライフ・表側の魔法と罠）が変わったときだけ。
//
// 公平さ：読むのは、自分のカード、相手のライフ、相手の場の見えていること（表側のモンスターの攻撃力、裏側・守備表示のモンスターの
// 数）、それと CPU のいつもの「もしも」の盤面だけ。相手の見えないカード（手札・伏せ・裏側の中身）は使わない。応答が無いとして
// 確かめるのは、伏せたカードの中身が人にも分からないから（「応答が無ければ勝てる」で決める）。
//
// 既定（[CpuTuning.lethal] が null）では何もしない：いまの CPU とまったく同じに打つ。
// ===========================================================================

/** このターンに勝てるかの確かめの決まり。[cap] は、1ターンに確かめに使ってよい「もしも」の数。 */
data class CpuLethalRule(val cap: Int = 4) {
    init {
        require(cap >= 1) { "cap $cap" }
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
     * 攻撃の決まり：直接攻撃できるモンスターがいれば、その中で攻撃力のいちばん高いもので直接攻撃。いなければ、見えている相手の
     * モンスターのうち、こちらが残って倒せる相手（攻撃の見通しで分かるもの。裏側で中身の分からない相手は選ばない）を、与える
     * ダメージの大きい順（同じなら攻撃力の低いこちらのモンスターで）。どれも無ければ null（もう攻撃しない）。見通しは [seat] から
     * 見たもの。[skip] のモンスターは選ばない（宣言できなかったもの）。[asked] はエンジンへの問い合わせごとに呼ぶ。
     */
    fun nextStrike(engine: GameEngine, seat: Int, skip: Set<CardInstance> = emptySet(), asked: () -> Unit = {}): Pair<CardInstance, CardInstance?>? {
        val st = engine.state
        if (st.phase != Phase.BATTLE || st.turnPlayerIndex != seat) return null
        val me = st.players[seat]
        val attackers = me.monsters.filter { it !in skip && run { asked(); engine.canStartAttack(it) } }
        if (attackers.isEmpty()) return null
        val direct = attackers.filter {
            asked(); asked()
            engine.canAttackDirectlyWith(it) && engine.previewAttack(it, null, viewer = seat) !is AttackPreview.CannotAttack
        }
        direct.maxByOrNull { it.atkValue }?.let { return it to null }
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
