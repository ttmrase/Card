package com.cardforge.game

import com.cardforge.model.Action
import com.cardforge.model.BanishAction
import com.cardforge.model.CardDef
import com.cardforge.model.CardExistsCondition
import com.cardforge.model.CardKind
import com.cardforge.model.CardScope
import com.cardforge.model.ChangePositionAction
import com.cardforge.model.Cmp
import com.cardforge.model.Condition
import com.cardforge.model.CounterCondition
import com.cardforge.model.CounterValue
import com.cardforge.model.CountValue
import com.cardforge.model.CreateTokenAction
import com.cardforge.model.DamageAction
import com.cardforge.model.DestroyAction
import com.cardforge.model.DiscardAction
import com.cardforge.model.DrawAction
import com.cardforge.model.MillAction
import com.cardforge.model.ModifyStatAction
import com.cardforge.model.AddCounterAction
import com.cardforge.model.RemoveCounterAction
import com.cardforge.model.RecoverAction
import com.cardforge.model.SpecialSummonAction
import com.cardforge.model.ToDeckAction
import com.cardforge.model.ToGraveAction
import com.cardforge.model.ToHandAction
import com.cardforge.model.Phase
import com.cardforge.model.PlayerRef
import com.cardforge.model.SelectionMode
import com.cardforge.model.ValueSpec
import com.cardforge.model.ZoneCountCondition
import com.cardforge.model.ZoneType

// ===========================================================================
// 対戦の中の覚え：この対戦で試しても役に立たなかった手を、また試さない
//
// CPU はメインフェイズの判断ごとに、手の候補を「もしも」の盤面で試す（Ai.kt）。いままでの CPU は判断と判断のあいだで何も
// 覚えていないので、点数の上がらない手（発動しても墓地へ行くだけの永続罠、戻ってくるだけの罠など）を、判断のたびに試し直して
// いた（c1 の調べ：生成したカードの対戦では、メインフェイズの「もしも」の 72〜82 % が、自分の点数を下げるか変えない手）。
//
// 覚えは、1つの対戦の、1つの席の CPU（[AiController]）だけのもの。対戦の前には何も測らず、何も保存しない。覚えるのは、CPU が
// 自分の手を「もしも」で試した結果（点数の上がり幅と、相手のライフが減った量）と、試したときの盤面の数（相手の表側のモンスターの
// いちばん高い攻撃力、手のカードの文が数えるものの数）。読む文は、手のカード（自分のカード）の文だけ（[CpuMemoryText]）。
//
// - 手の鍵（[CpuMoveMemory.keyOf]）：カードの id・手の種類（発動・召喚・セット・表示形式の変更）・「発動する内容を選択」で選ぶ
//   答え（まだ決めていなければ、カードのある領域）・フェイズ・相手の場にモンスターがいるか。決まり（[CpuMemoryRule]）によっては、自分の場にモンスターがいるかと、自分の
//   ライフが 4000 以下か、も入れる。同じカードの2枚目は同じ鍵。
// - 鍵ごとに、試した回数と上がり幅の最大を数える。[CpuMemoryRule.tries] 回以上試して、上がり幅が1度も 0 を超えなかった手は、
//   その対戦の残りでは試さない（決まりの守りが「試せ」と言うときを除く）。回数は判断ごとに1回：同じカードを2枚・3枚持っていて
//   1つの判断で全部を試しても（外しても）、1回と数える（同じ盤面で試したので、分かることは1回分）。
// - 覚えを書くのは、判断を本物で使うときだけ（デュエルを動かす糸で、判断を受け取った直後）。判断の中（考えの中）では読むだけ。
//   だから、考えを画面の外の糸で先にしても（CpuThinker.kt）、同じ対戦になる。深い読みの中の自分の CPU は、外の CPU の覚えを
//   読むだけ（書かない）。相手の代わりの CPU は覚えを持たない。
//
// 公平さ：使うのは、自分の手の候補（自分のカードとその文）と、その手の「もしも」の結果（もともと公平な「もしも」：相手の見えない
// カードは中身の無い代わりのカード）と、盤面の見えていること（フェイズ・場のモンスターの有無・ライフ・表側のモンスターの攻撃力・
// 領域の枚数・CPU が知ってよいカードの上のカウンター）だけ。相手の見えないカードが何かは使わない。
//
// 既定（[CpuTuning.memory] が null）では、覚えは読みも書きもしない：いまの CPU とまったく同じに打つ。
// ===========================================================================

/**
 * 対戦の中の覚えの決まり。[tries] 回以上「もしも」で試して、点数の上がり幅が1度も 0 を超えなかった手は、その対戦では
 * もう試さない。ほかは、試さない手にも、もう一度試す守り：
 *
 * - [finisher]（とどめの守り）：その手を試して相手のライフが減った量のいちばん大きいものが、いまの相手のライフに届くなら試す
 *   （早いうちは損だった小さな効果ダメージも、相手のライフが減ればとどめになる）。
 * - [ownMonsters]：鍵に「自分の場にモンスターがいるか」を入れる（自分のモンスターがいなければ役に立たない強化の魔法も、
 *   モンスターが出たあとは別の手として試す）。
 * - [lowLife]：鍵に「自分のライフが 4000 以下か」を入れる（点数はライフ 4000 より下を重く見るので、回復などの値が変わる）。
 * - [threat]（脅威の守り）：相手の場の表側のモンスターのいちばん高い攻撃力（永続効果込みの、盤面に見えている値）が、その手を
 *   試したどの判断のときよりも高ければ試す（弱い相手には損だった除去も、強いモンスターが出たあとは別の値になる）。
 * - [threatDrop]（脅威が下がったときの守り）：相手の場に表側のモンスターがいて、そのいちばん高い攻撃力が、その手を表側の相手の
 *   前で試したどの判断のときよりも低ければ試す（強い相手の前では損だった召喚も、相手が弱くなったあとは別の値になる。f1 の2回目
 *   の穴探し）。相手が裏側のモンスターだけのときは比べない（中身が分からず、伏せの多い対戦で試し直しが増えるだけだった）。
 * - [turningLife]（0 なら使わない。勝負どころの守り）：どちらかのライフがこれ以下なら、覚えで手を外さない（全部を試す。
 *   覚えには数える）。定跡の局面は速く、勝負どころはじっくり。
 * - [reach]（勝ちに届く守り）：メインフェイズ1に、このターンに攻撃に出せる自分のモンスター（攻撃表示・攻撃表示にできるもの・
 *   手札から通常召喚できるいちばん高い1体）を全部出せば、相手のモンスターを倒しながらでも相手のライフに届きうるなら（足し算だけの
 *   上限：[CpuLethal.damageBound]）、攻め手を増やす手（表で出す召喚・攻撃表示への変更）は外さない。攻め手を1体ずつそろえるターンでは、弱いモンスターを攻撃表示にする手は、ほかがそろうまで上がらない。3回試して
 *   外すと、届かせる最後の1体が抜けていた（p2）。発動の手はこの守りでは戻さない（「もしも」の
 *   重い手で、効果の多い対戦の節約がほとんど無くなった）。
 * - [choices]（選び方の守り）：カードの文を読んで、することが2つ以上ありうる発動（自分で発動する効果が2つ以上、など：
 *   [CpuMemoryText.manyUses]）では、選択肢をまだ決めていない手は、同じ判断で試した選択肢のどれかが上がれば、その手も上がったと
 *   覚え、鍵にはそのカードのある領域を入れる（手札で発動する効果を忘れても、場で発動する効果は忘れない）。そういう手は、試して
 *   初めてほかの選択肢が分かり、選択肢ごとの手になる。1つの鍵で、選んだ効果の結果だけを覚えていたころは、得なほうの選択肢ごと
 *   忘れていた（p2）。選択肢を決めた手は、選択肢ごとの鍵で覚える。いまどの番号の効果が打てるかをエンジンに尋ねて分ければもっと
 *   細かいが、手の候補を作るたびに尋ねることになり、軽い対戦では節約より高くついた（同じ領域の別の効果が後から打てるようになった
 *   ときは、[counts] か [retryGap] が拾う）。
 * - [retryGap]（0 なら使わない）：試さない手も、覚えで [retryGap] 回外したら、次に候補になったときに1回試し直す（盤面が
 *   どう変わっても、遅れはそこまで）。試し直して上がれば、もう外さない。鍵にはフェイズが入るので、数えるのも鍵（フェイズ）ごと。
 * - [counts]（数の守り）：発動の手で、そのカード（自分のカード）の効果の文が、数で値の決まるところ（「〜の数だけ」の数・「全部」を
 *   対象にする処理・「〜が N 枚以上あれば」の【条件】）を持つなら、その数の元（だれの・どの領域のカードの枚数、またはその上の
 *   カウンターの数。枚数はどちらの席にも見えている。カウンターは CPU が知ってよいカードの上のものだけ。【条件】は N で頭打ち）を
 *   数え、どれかがその手を試したどの判断のときよりも多ければ試す（墓地の数だけのダメージ・相手の手札の数だけのダメージ・全部を
 *   破壊する魔法のように、見えている数が増えると値の上がる手のため。f1 の2回目の穴探し）。召喚・セット・表示形式の変更の手は、
 *   効果をいま処理しないので数えない。
 */
data class CpuMemoryRule(
    val tries: Int = 3,
    val finisher: Boolean = false,
    val ownMonsters: Boolean = false,
    val lowLife: Boolean = false,
    val threat: Boolean = false,
    val turningLife: Int = 0,
    val retryGap: Int = 0,
    val counts: Boolean = false,
    val threatDrop: Boolean = false,
    val reach: Boolean = false,
    val choices: Boolean = false
) {
    init {
        require(tries >= 1) { "tries $tries" }
        require(retryGap >= 0) { "retryGap $retryGap" }
        require(turningLife >= 0) { "turningLife $turningLife" }
    }
}

/**
 * 1つの対戦・1つの席の CPU の覚え（[CpuMemoryRule]）。[skips] は読むだけ（判断の中で呼ぶ）。[remember] は判断を本物で
 * 使うときにだけ呼ぶ（デュエルを動かす糸で）。
 */
internal class CpuMoveMemory {
    /** 1つの鍵：試した判断の数、上がり幅の最大、相手のライフが減った量の最大、外した判断の数（試し直しのあと）。 */
    private class Seen {
        var tries = 0
        var maxGain = Double.NEGATIVE_INFINITY
        var maxDrop = Int.MIN_VALUE
        var maxThreat = Int.MIN_VALUE
        /** 表側の相手の前で試した判断のうち、相手の表側のいちばん高い攻撃力の最小（脅威が下がったときの守り）。 */
        var minThreat = Int.MAX_VALUE
        var skips = 0
        /** 数の守りの数（[CpuMemoryRule.counts]）の、試した判断ごとの最大（元ごと）。 */
        var maxCounts: IntArray? = null
    }

    private val seen = HashMap<String, Seen>()

    val isEmpty: Boolean get() = seen.isEmpty()

    /** 覚えで外した（もう試さないと決めている）手か。 */
    private fun Seen.forgotten(rule: CpuMemoryRule): Boolean = tries >= rule.tries && maxGain <= 0.0

    /** 手 [key] は、もう試さないと決めている手か（守り・試し直しは見ない）。 */
    fun isForgotten(key: String, rule: CpuMemoryRule): Boolean = seen[key]?.forgotten(rule) == true

    /**
     * 手 [key] を、この判断では試さなくてよいか（読むだけ）。[oppLife] は、いまの相手のライフ（とどめの守りに使う）。
     * [threat] は、いまの相手の表側のモンスターのいちばん高い攻撃力（脅威の守りに使う）。[counts] は、その手のカードの数の元の
     * いまの枚数（数の守りに使う。元が無ければ null）。
     */
    fun skips(key: String, rule: CpuMemoryRule, oppLife: Int, threat: Int = 0, counts: IntArray? = null): Boolean {
        val s = seen[key] ?: return false
        if (!s.forgotten(rule)) return false
        if (rule.finisher && s.maxDrop > 0 && s.maxDrop >= oppLife) return false
        if (rule.threat && threat > s.maxThreat) return false
        if (rule.threatDrop && threat > 0 && threat < s.minThreat) return false
        if (rule.counts && counts != null) {
            val m = s.maxCounts
            if (m != null && counts.indices.any { it < m.size && counts[it] > m[it] }) return false
        }
        if (rule.retryGap > 0 && s.skips >= rule.retryGap) return false
        return true
    }

    /**
     * 本物で使う1つの判断の「もしも」を覚える：[tried] は試した手の鍵・上がり幅・相手のライフが減った量、[skipped] は覚えで外した
     * 手の鍵。同じ鍵の手（同じカードの2枚目・3枚目）が何度出てきても、試した数・外した数は1つだけ進める（上がり幅などは全部を見る）。
     * 外していた手を試し直した（守りが「試せ」と言った）なら、外した数を 0 に戻す。
     */
    fun remember(tried: List<Tried>, skipped: List<String>, rule: CpuMemoryRule) {
        val counted = HashSet<String>()
        for (t in tried) {
            val s = seen.getOrPut(t.key) { Seen() }
            if (counted.add(t.key)) {
                if (s.forgotten(rule)) s.skips = 0
                s.tries++
            }
            if (t.gain > s.maxGain) s.maxGain = t.gain
            if (t.drop > s.maxDrop) s.maxDrop = t.drop
            if (t.threat > s.maxThreat) s.maxThreat = t.threat
            if (t.threat > 0 && t.threat < s.minThreat) s.minThreat = t.threat
            t.counts?.let { c ->
                val m = s.maxCounts
                s.maxCounts = if (m == null || m.size != c.size) c.copyOf() else IntArray(c.size) { maxOf(m[it], c[it]) }
            }
        }
        for (k in skipped.toSet()) seen[k]?.let { it.skips++ }
    }

    /**
     * 判断の中で試した手1つ：鍵、点数の上がり幅、相手のライフが減った量、そのときの相手の表側のモンスターの最大の攻撃力、その手の
     * カードの数の元の枚数（数の守り。無ければ null）。
     */
    class Tried(val key: String, val gain: Double, val drop: Int, val threat: Int = 0, val counts: IntArray? = null)

    companion object {
        /**
         * 手の鍵。[cardId] はカードの id、[kind] は手の種類（activate・summon・set・position）、[label] は「発動する内容を選択」で
         * 選ぶ答え（無ければ空）、[phase] はフェイズ、[oppMonsters] は相手の場にモンスターがいるか。[ownMonsters]・[lowLife] は
         * 決まりが入れるときだけ（null なら鍵に入れない）。
         */
        fun keyOf(cardId: String, kind: String, label: String?, phase: Phase, oppMonsters: Boolean, ownMonsters: Boolean? = null, lowLife: Boolean? = null): String {
            val base = "$cardId|$kind|${label.orEmpty()}|${phase.name}|${if (oppMonsters) 1 else 0}"
            if (ownMonsters == null && lowLife == null) return base
            return base + "|" + (ownMonsters?.let { if (it) "m1" else "m0" } ?: "") + (lowLife?.let { if (it) "l1" else "l0" } ?: "")
        }
    }
}

/** カウンターの種類（[id]。null なら、どの種類も合わせて）。 */
internal class CounterKind(val id: String?) {
    fun countOn(card: CardInstance): Int = card.counterCount(id)
}

/**
 * 数の守り（[CpuMemoryRule.counts]）の数の元：カードの効果の文のうち、数で値の決まるところが見る「だれの・どの領域」。
 * [self] なら、そのカードを使う自分の、でなければ相手の。数えるのは領域のカードの枚数、[counters] があれば、そのカードの上の
 * カウンターの数。[cap] で頭打ち。
 */
internal class CountSource(val self: Boolean, val zones: List<ZoneType>, val cap: Int = Int.MAX_VALUE, val counters: CounterKind? = null)

/**
 * 覚えの守りが、カードの文から読むもの（読むのは CPU の手のカード、つまり自分のカードの文だけ）。覚えと同じく1つの対戦の CPU が
 * 持つ（カードを作り直しても古い読みが残らない）。
 */
internal class CpuMemoryText(def: CardDef) {
    /** 数の守り（[CpuMemoryRule.counts]）の数の元。 */
    val sources: List<CountSource> = CpuCountSense.sources(def)

    /** 選び方の守り（[CpuMemoryRule.choices]）：「発動する」が2つ以上のことを指しうるか。 */
    val manyUses: Boolean = CpuCountSense.uses(def) >= 2
}

internal object CpuCountSense {
    /**
     * [def] を自分のメインフェイズに「発動する」とき、それが指しうることの数：自分で発動する番号の効果（出来事で誘発するものは
     * 除く）と、魔法・罠なら、カードの発動そのもの（発動時の処理か永続の効果があるとき）。いつどれが打てるかは見ない（同じ手の鍵が、
     * 違うときに違う効果を指すこともある：手札で発動する効果と、場で発動する効果）。
     */
    fun uses(def: CardDef): Int {
        val effect = def.effect ?: return 0
        val manual = effect.clauses.indices.count { effect.clauses[it].mode.isStandalone && !effect.isTriggered(it) }
        return manual + if (def.kind != CardKind.MONSTER && effect.supportsCardActivation()) 1 else 0
    }

    /**
     * [def] の効果の文の数の元：「〜の数だけ」（[CountValue] の対象の領域の枚数、[CounterValue] の対象の領域のカウンター）、「全部」を
     * 対象にする処理の対象の領域、【条件】の「〜があれば」の領域とカウンターの数（出来事のカードだけの指定は除く）。処理・場合分け・
     * 【条件】の中を読む。同じ元は1つ。
     */
    fun sources(def: CardDef): List<CountSource> {
        val effect = def.effect ?: return emptyList()
        val out = LinkedHashMap<String, CountSource>()
        fun add(who: PlayerRef, zones: List<ZoneType>, cap: Int = Int.MAX_VALUE, counters: CounterKind? = null) {
            val sides = when (who) { PlayerRef.SELF -> listOf(true); PlayerRef.OPPONENT -> listOf(false); PlayerRef.BOTH -> listOf(true, false) }
            for (side in sides) out.getOrPut("$side|$zones|$cap|${counters?.let { "c${it.id}" }}") { CountSource(side, zones, cap, counters) }
        }
        fun counters(sc: CardScope, id: String?, cap: Int = Int.MAX_VALUE) {
            if (sc.triggerCard != null) return
            // 「このカードの上のカウンター」は、このカードがどこにあっても、自分の場のカウンターが増えたかで見る（多めに試すだけ）。
            if (sc.selfOnly) add(PlayerRef.SELF, listOf(ZoneType.FIELD), cap, CounterKind(id)) else add(sc.who, sc.zoneList, cap, CounterKind(id))
        }
        fun value(v: ValueSpec?) {
            when (v) {
                is CountValue -> add(v.scope.who, v.scope.zoneList)
                is CounterValue -> counters(v.scope, v.counterId)
                else -> {}
            }
        }
        fun scope(sc: CardScope) {
            if (sc.selfOnly || sc.triggerCard != null) return
            if (sc.selection == SelectionMode.ALL) add(sc.who, sc.zoneList)
            value(sc.countSpec)
        }
        fun action(a: Action) {
            when (a) {
                is DestroyAction -> scope(a.scope)
                is BanishAction -> scope(a.scope)
                is ToHandAction -> scope(a.scope)
                is ToGraveAction -> scope(a.scope)
                is ToDeckAction -> scope(a.scope)
                is SpecialSummonAction -> scope(a.scope)
                is ChangePositionAction -> scope(a.scope)
                is ModifyStatAction -> { scope(a.scope); value(a.deltaValue) }
                is AddCounterAction -> { scope(a.scope); value(a.amountValue) }
                is RemoveCounterAction -> { scope(a.scope); value(a.amountValue) }
                is CreateTokenAction -> value(a.countValue)
                is DamageAction -> value(a.amountValue)
                is RecoverAction -> value(a.amountValue)
                is DrawAction -> value(a.countValue)
                is DiscardAction -> value(a.countValue)
                is MillAction -> value(a.countValue)
                else -> {}
            }
        }
        // 【条件】の「〜が N 枚以上（あれば）」「カウンターが N 個以上」は、N に届いたかだけが値を変える（N で頭打ちにして数える。N を
        // 超えて増えても試し直さない）。「N 以下」のように、減ると満たすものは数えない（この守りは増えたことだけを見る）。
        fun condition(c: Condition) {
            if (c is CardExistsCondition && !c.scope.selfOnly && c.scope.triggerCard == null) add(c.scope.who, c.scope.zoneList, cap = maxOf(1, c.atLeast))
            if (c is CounterCondition) when (c.cmp) {
                Cmp.GE, Cmp.EQ -> counters(c.scope, c.counterId, cap = maxOf(1, c.value))
                Cmp.GT -> counters(c.scope, c.counterId, cap = c.value.coerceIn(0, Int.MAX_VALUE - 1) + 1)
                Cmp.LE, Cmp.LT -> {}
            }
            if (c is ZoneCountCondition) when (c.cmp) {
                Cmp.GE, Cmp.EQ -> add(c.who, listOf(c.zone), cap = maxOf(1, c.value))
                Cmp.GT -> add(c.who, listOf(c.zone), cap = c.value.coerceIn(0, Int.MAX_VALUE - 1) + 1)
                Cmp.LE, Cmp.LT -> {}
            }
        }
        for (clause in effect.clauses) {
            clause.conditions.forEach { condition(it) }
            clause.actions.forEach { action(it) }
            for (b in clause.branches) {
                b.conditions.forEach { condition(it) }
                b.actions.forEach { action(it) }
            }
        }
        return out.values.toList()
    }
}
