package com.cardforge.game

import com.cardforge.model.StatKind

// ===========================================================================
// 攻撃力・守備力の内訳（duel-ux-21、批評 G2）
//
// 「ATK 3500」だけでは、元がいくつで、どのカードのせいで、いつまで上がっているのかが分からない。
// GameEngine.statBreakdown が、元々の値と、いま効いている増減を1つずつ返す。
// 並べた増減を元々の値に足すと、必ず盤面に出ている値（atkOf・defOf）になる。
// ===========================================================================

/** 増減の種類。 */
enum class StatPartKind {
    /** 発動した効果による増減。フィールドを離れるまで続く。 */
    EFFECT,

    /** 永続の効果による増減。出どころのカードがその場所にある間だけ続く。 */
    CONTINUOUS,

    /** 0 未満にはならないので切り上げた分（エンジンの計算と同じ所で止める）。 */
    FLOOR
}

/**
 * 増減1つ。[amount] は符号付きの量、[source] はそれを与えているカード（分からない・見る人に見せられないなら null）、
 * [duration] はいつまで続くか、[intrinsic] はそのカード自身の永続効果か（そのときは出どころを書かない）。
 */
data class StatPart(
    val kind: StatPartKind,
    val stat: StatKind,
    val amount: Int,
    val source: CardInstance? = null,
    val duration: StatusDuration = StatusDuration.PERMANENT,
    val intrinsic: Boolean = false
) {
    /** 1行の説明。「「陣太鼓」の効果 +500（そのカードがある間）」「0未満にはならない分 +300」など。 */
    val text: String
        get() = buildString {
            append(
                when {
                    kind == StatPartKind.FLOOR -> "0未満にはならない分"
                    intrinsic -> "このカードの効果"
                    source != null -> "「${source.card.name}」の効果"
                    else -> "効果"
                }
            )
            append(' ').append(signed(amount))
            if (duration.label.isNotEmpty()) append("（${duration.label}）")
        }
}

/**
 * [GameEngine.statBreakdown] の答え。[base] は元々の値（カードに書かれた値）、[parts] はいま効いている増減、
 * [value] はいまの値。`base + parts の合計 == value` が必ず成り立つ。
 */
data class StatBreakdown(
    val stat: StatKind,
    val base: Int,
    val parts: List<StatPart>,
    val value: Int
) {
    /** 元々の値と増減の合計。[value] と同じ。 */
    val total: Int get() = base + parts.sumOf { it.amount }

    /** 元々の値からの変化。 */
    val change: Int get() = value - base

    /** 見出しの1行。「攻撃力 3500（元々の攻撃力 2500）」。増減が無ければ「攻撃力 2500」。 */
    val headline: String
        get() = if (parts.isEmpty()) "${stat.label} $value" else "${stat.label} $value（元々の${stat.label} $base）"
}

/** 「+500」「-300」「±0」。 */
internal fun signed(amount: Int): String = when {
    amount > 0 -> "+$amount"
    amount < 0 -> "-${-amount}"
    else -> "±0"
}
