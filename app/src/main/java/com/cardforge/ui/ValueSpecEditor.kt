package com.cardforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.Space

/**
 * 数値の指定。固定値のほか「条件を満たすカードの枚数×係数」を組み立てられる。
 *
 * 数えるカードの指定（もう1組の「誰の・どこの…」）は、外側の対象指定と見分けられるよう箱に入れて出す。
 */
@Composable
fun ValueSpecEditor(
    label: String,
    spec: ValueSpec,
    master: MasterData,
    allowNegative: Boolean = false,
    /** 「決まった数」を選べるか。枚数の指定では別の欄で入れるので不要。 */
    allowFixed: Boolean = true,
    /** 何の数か。「カードの枚数で決める」の「1枚あたり」の始まり（枚数・個数は1、ポイントは100）を決める。 */
    meaning: ValueMeaning = ValueMeaning.COUNT,
    onChange: (ValueSpec) -> Unit
) {
    // 「決まった数」に最後に入っていた数。別の決め方に切り替えて「決まった数」へ戻したときに、その数から始める
    // （以前は 0 から始まり、「0枚ドローする」のようになった）。画面には出さないので、見張らない入れ物でよい。
    val lastFixed = remember { LastFixedValue() }.also { it.see(spec) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Dropdown(
            label = "決め方",
            items = if (allowFixed) ValueKind.all else ValueKind.all - ValueKind.FIXED,
            selected = ValueKind.of(spec),
            itemLabel = { it.label }
        ) { kind -> onChange(kind.create(spec, meaning, lastFixed.value)) }

        when (spec) {
            is FixedValue -> BoundedNumberField(
                label = label + if (allowNegative) "（マイナスで下げる）" else "",
                value = spec.value,
                allowNegative = allowNegative
            ) { onChange(FixedValue(it)) }

            is CountValue -> {
                NestedBox("数えるカード") {
                    CardScopeEditor(
                        scope = spec.scope,
                        master = master,
                        showCount = false
                    ) { onChange(spec.copy(scope = it)) }
                }
                MultiplierRow("1枚あたり", spec.multiplier, spec.base, { onChange(spec.copy(multiplier = it)) }) {
                    onChange(spec.copy(base = it))
                }
            }

            is AffectedCountValue -> {
                HelpLine(
                    "直前の処理（破壊した・墓地へ送った等）で扱ったカードの数を使います。" +
                        "「破壊した数だけ特殊召喚する」のような効果に使います。"
                )
                MultiplierRow("1枚あたり", spec.multiplier, spec.base, { onChange(spec.copy(multiplier = it)) }) {
                    onChange(spec.copy(base = it))
                }
            }

            is LevelValue -> {
                ChoiceField("どのモンスターのレベルか", LevelSource.all, spec.source, { it.label }) {
                    onChange(spec.copy(source = it))
                }
                HelpLine(
                    when (spec.source) {
                        LevelSource.EVENT_CARD ->
                            "【条件】に書いた出来事（召喚された・破壊された等）のモンスターのレベルです。"
                        LevelSource.EVENT_SOURCE ->
                            "出来事の相手側（攻撃してきたモンスター等）のレベルです。"
                        LevelSource.LAST_HANDLED ->
                            "直前の処理（破壊した・特殊召喚した等）で扱ったモンスターのレベルです。" +
                                "複数なら合計します。別のカードの効果で扱ったものも指せます。"
                        LevelSource.SELF -> "この効果を持つカード自身のレベルです。"
                        LevelSource.SUMMON_TARGET ->
                            "この効果で特殊召喚するモンスターのレベルです。【コスト】に使うと、" +
                                "コストを払うときに出すモンスターを先に選びます。" +
                                "足りるモンスターがいなければ発動できません。"
                    }
                )
                MultiplierRow("レベル1あたり", spec.multiplier, spec.base, { onChange(spec.copy(multiplier = it)) }) {
                    onChange(spec.copy(base = it))
                }
            }

            is CounterValue -> {
                NestedBox("カウンターが乗っているカード") {
                    CardScopeEditor(
                        scope = spec.scope,
                        master = master,
                        showCount = false
                    ) { onChange(spec.copy(scope = it)) }
                }
                CounterPicker(master, spec.counterId) { onChange(spec.copy(counterId = it)) }
                MultiplierRow("1個あたり", spec.multiplier, spec.base, { onChange(spec.copy(multiplier = it)) }) {
                    onChange(spec.copy(base = it))
                }
            }
        }

        // 数えて決める数は、どう読まれるかを文で確かめられるようにする（決まった数は、欄の数字がそのまま）。
        if (spec !is FixedValue) SentenceBox(EffectTextRenderer.valueToText(spec, master))
    }
}

/** 「1枚あたり」と「固定で足す」の2つの欄。どちらもマイナスを打てる。 */
@Composable
private fun MultiplierRow(
    perLabel: String,
    multiplier: Int,
    base: Int,
    onMultiplier: (Int) -> Unit,
    onBase: (Int) -> Unit
) {
    // 2つの欄の箱を、下でそろえる（ラベルの行の高さは、数字が混じるかどうかで少し変わる）。
    Row(horizontalArrangement = Arrangement.spacedBy(Space.md), verticalAlignment = Alignment.Bottom) {
        BoundedNumberField(perLabel, multiplier, Modifier.weight(1f), allowNegative = true, onValueChange = onMultiplier)
        BoundedNumberField("固定で足す", base, Modifier.weight(1f), allowNegative = true, onValueChange = onBase)
    }
}

/**
 * 「〜の数だけ」の枚数指定。数を数えるカードだけを組み立てる。
 *
 * [CardScopeEditor] を枚数なしで呼ぶので、ここから先は入れ子にならない。
 */
@Composable
fun CountSpecEditor(
    spec: ValueSpec,
    master: MasterData,
    onChange: (ValueSpec) -> Unit
) {
    ValueSpecEditor(
        label = "枚数",
        spec = spec,
        master = master,
        allowFixed = false,
        meaning = ValueMeaning.COUNT,
        onChange = onChange
    )
}

/**
 * 効果の編集で使う数の欄。打てる範囲を [typedNumberRange]（上限 [MAX_TYPED_NUMBER]、マイナスは [allowNegative] の欄だけ）
 * に収める。空の欄・全角の数字・貼り付けた長い数の扱いは [NumberField] のまま（空なら値は変わらず、全角は半角に、
 * 長い数は上限に）。見た目は [NumberField] と同じ。
 */
@Composable
internal fun BoundedNumberField(
    label: String,
    value: Int,
    modifier: Modifier = Modifier,
    allowNegative: Boolean = false,
    onValueChange: (Int) -> Unit
) {
    val range = typedNumberRange(allowNegative)
    NumberField(label, value, modifier, min = range.first, max = range.last, onValueChange = onValueChange)
}

/**
 * 数の欄の「決まった数」に最後に入っていた数（[ValueSpecEditor] が覚えておく）。[see] に欄のいまの値を渡す。
 * 別の決め方に切り替えてから「決まった数」に戻したときに [ValueKind.create] へ渡す。
 */
internal class LastFixedValue {
    var value: Int? = null
        private set

    fun see(spec: ValueSpec) {
        if (spec is FixedValue) value = spec.value
    }
}

/** 数値の決め方。 */
internal enum class ValueKind(val label: String) {
    FIXED("決まった数"),
    CARD_COUNT("カードの枚数で決める"),
    AFFECTED("直前の処理で扱った枚数で決める"),
    COUNTER("カウンターの数で決める"),
    LEVEL("モンスターのレベルで決める");

    /**
     * この決め方を選んだときの値。いま選ばれている決め方をもう一度選んだ（メニューを閉じるつもりで同じ項目を
     * 押した）ときは [current] をそのまま返す。作り直すと、数えるカード・係数・カウンターの種類などが
     * 表示の変わらないまま既定に戻ってしまう。別の決め方に切り替えたときは、その決め方の既定から始める。
     *
     * 数えて決める決め方（カードの枚数・直前の処理で扱った枚数・カウンターの数・レベル）の「1枚あたり」は、欄が何の数か
     * （[meaning]）で決める：枚数・個数なら 1、ポイントなら 100（「破壊した数×100ダメージ」）。以前は「カードの枚数」だけが
     * これに従い、ほかはポイントの欄でも ×1（「レベル×1ポイント攻撃力アップ」）だった。
     * [meaning] に既定は無い（以前は既定がポイントで、ValueSpecEditor の既定（枚数）と逆だった。呼ぶ側が必ず決める）。
     * 「決まった数」に戻したときは、その欄に最後に入っていた数 [lastFixed]、無ければ [ValueMeaning.startFixed] から。
     */
    fun create(current: ValueSpec, meaning: ValueMeaning, lastFixed: Int? = null): ValueSpec = if (of(current) == this) current else when (this) {
        FIXED -> FixedValue(lastFixed ?: meaning.startFixed)
        CARD_COUNT -> CountValue(multiplier = meaning.startMultiplier)
        AFFECTED -> AffectedCountValue(multiplier = meaning.startMultiplier)
        COUNTER -> CounterValue(multiplier = meaning.startMultiplier)
        LEVEL -> LevelValue(multiplier = meaning.startMultiplier)
    }

    companion object {
        val all: List<ValueKind> get() = entries

        fun of(spec: ValueSpec): ValueKind = when (spec) {
            is FixedValue -> FIXED
            is CountValue -> CARD_COUNT
            is AffectedCountValue -> AFFECTED
            is CounterValue -> COUNTER
            is LevelValue -> LEVEL
        }
    }
}
