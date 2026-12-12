package com.cardforge.model

// ===========================================================================
// 効果の編集ダイアログ（処理・条件・コスト・制限・縛り）が「決定」で返す値の組み立て。
//
// 決まりは3つ:
// 1. 何も触らずに「決定」したら、開いた値そのものを返す（[keepIfUntouched]）。
//    ダイアログの中の表し方（数を count に書くか countValue に書くか、など）が元と違っても、カードを書き換えない。
// 2. 数は、変えていなければ元の書き方のまま返す（[writeNumber]）。変えたときだけ新しい値を書き、
//    「1以上」などの範囲に収めるのも、利用者が打った値だけにする（保存してあった 0 を黙って 1 にしない）。
// 3. ダイアログに出ていない値は残す。消すのは、利用者がこの場で別の欄を変えて、その値を意味の無いものにしたとき
//    （「このカード自身が対象のときだけ」にチェックを入れたので「対象の条件」が使われなくなった、など）だけ。
//
// 以前は、何も触らずに「決定」しただけで、手札を捨てるコストが墓地へ送るコストに、種類の無いカウンターが
// 最初のカウンターの種類に、相手に出すトークンが自分に出すトークンに変わっていた。
// ===========================================================================

/**
 * 「決定」で返す値。何も変えていなければ（いまの組み立て [now] が開いたときの組み立て [opened] と同じなら）[initial]。
 * 新しく作るとき（[initial] が null）は [now]。
 * 例: `val opened = remember { build() }` …… `onConfirm(keepIfUntouched(initial, opened, build()))`
 */
fun <T : Any> keepIfUntouched(initial: T?, opened: T, now: T): T =
    if (initial != null && now == opened) initial else now

/**
 * 数を2つの欄に書いた形: 決まった数 [plain]（count / amount / delta）と、決め方 [spec]（countValue / amountValue /
 * deltaValue。null なら [plain] を使う）。
 */
data class NumberSlots(val plain: Int, val spec: ValueSpec?) {
    /** この数の意味（エンジンと文が読む値）。 */
    val effective: ValueSpec get() = spec ?: FixedValue(plain)
}

/**
 * ダイアログの数の欄の値 [now] を、2つの欄に書く。
 *
 * - [before]（開いた値の欄。新しく作るときや種類を変えたときは null）と同じ意味のままなら、[before] をそのまま返す
 *   （count = 2 を countValue = FixedValue(2) に書き換えない。使われていない方の欄の値も残す）。
 * - 変えた決まった数は [plain] に書き、[coerce] で範囲に収める（「1以上」など。打った値にだけ掛ける）。
 * - 変えた決め方（カードの枚数で決める等）は [spec] に書く。[plain] は使われないので、元の値（無ければ [default]）を残す。
 */
fun writeNumber(
    now: ValueSpec,
    before: NumberSlots?,
    default: Int,
    coerce: (Int) -> Int = { it }
): NumberSlots = when {
    before != null && now == before.effective -> before
    now is FixedValue -> NumberSlots(coerce(now.value), null)
    else -> NumberSlots(before?.plain ?: default, now)
}

/**
 * 数の欄に打てるいちばん大きい数（RG-14）。エンジンはどの値も ±1,000,000（GameEngine.MAX_VALUE）に収めるので、
 * その手前で止める。これより大きい数を打つ・貼り付けると、この数になる。
 */
const val MAX_TYPED_NUMBER = 999_999

/**
 * 数の欄に打てる範囲。マイナスに意味がある欄（攻撃力・守備力を下げる量、「固定で足す」など）だけ [allowNegative]。
 * ほかの欄では「-」を打てない（「-2枚ドロー」のような、エンジンが何もしない値を作らない）。
 */
fun typedNumberRange(allowNegative: Boolean = false): IntRange =
    (if (allowNegative) -MAX_TYPED_NUMBER else 0)..MAX_TYPED_NUMBER

/**
 * 数の欄が何の数か。「決め方」を「カードの枚数で決める」に切り替えたときの「1枚あたり」の始まりを決める。
 *
 * 以前はどの欄でも ×100 から始まったので、「モンスターの数だけドローする」が黙って「1体につき100枚」になっていた。
 */
enum class ValueMeaning(
    /** 数えて決める決め方（カードの枚数・直前の処理で扱った枚数・カウンターの数・レベル）に切り替えたときの「1枚あたり」。 */
    val startMultiplier: Int,
    /** 「決まった数」に切り替えたときの数（その欄に前の数が無いとき）。枚数は 1（0枚ドローは何もしない）、ポイントは以前どおり 0。 */
    val startFixed: Int
) {
    /** カード・トークン・カウンターの数、回数。1枚あたり 1 から。決まった数は 1 から。 */
    COUNT(1, 1),

    /** 攻撃力・守備力・ライフ・ダメージのポイント。1枚あたり 100 から。決まった数は 0 から。 */
    POINTS(100, 0)
}

/**
 * 打てる数の欄が1つだけのもの（回数・必要な数・削る枚数など）。変えていなければ [before] のまま、
 * 変えたときだけ [coerce] で範囲に収める。
 */
fun writeTyped(now: Int, before: Int?, coerce: (Int) -> Int): Int =
    if (before != null && now == before) before else coerce(now)

/**
 * 選べる表示形式を、表示形式の2つの欄（[position] と、2つ以上なら選ばせる [choices]）に書く。
 *
 * ダイアログは「選べる表示形式」を `choices.ifEmpty { listOf(position) }` で見せる。変えていなければ、
 * 元の2つの欄をそのまま返す（以前の形の「position だけ」も、「choices の先頭と違う position」も残す）。
 * 変えたときは、先頭を [position] に、全部を [choices] に書く（以前と同じ）。
 */
fun writePositions(
    now: List<Position>,
    beforePosition: Position?,
    beforeChoices: List<Position>?,
    fallback: Position = Position.ATTACK
): Pair<Position, List<Position>> {
    if (beforePosition != null && beforeChoices != null && now == beforeChoices.ifEmpty { listOf(beforePosition) }) {
        return beforePosition to beforeChoices
    }
    return (now.firstOrNull() ?: fallback) to now
}

/**
 * 表示形式の欄が [choices] だけのもの（トークン、素材を送って特殊召喚）。空なら攻撃表示として読まれる。
 * 変えていなければ元の欄をそのまま返す。
 */
fun writeChoices(now: List<Position>, beforeChoices: List<Position>?): List<Position> =
    if (beforeChoices != null && now == beforeChoices.ifEmpty { listOf(Position.ATTACK) }) beforeChoices else now

/**
 * 古い書き方の召喚の制限（RestrictSummonAction）の説明。読み込むときに【制限】へ移すのは効果の直下の処理だけなので、
 * 場合分けや「効果を与える」の中には残っていることがあり、エンジンはそれを何もしない（GameEngine）。
 * 処理のダイアログと、カードの確認（validateCard）で同じ文を出す。
 */
const val LEGACY_SUMMON_LOCK_NOTE =
    "古い書き方の召喚の制限です。この形のままではデュエルで働きません。【制限】の「発動に付く縛り」で作り直してください。"

/**
 * ダイアログで見せていない値を残すか。利用者がこの場で [control] を変えて（開いたときは [controlAtOpen]）、
 * その値を意味の無いものにしたときだけ消す（[meaningless] が true のとき [cleared]）。
 * 開いたときから意味が無かった値（読み込んだデータなど）は、そのまま残す。
 */
fun <C, V> keepHidden(value: V, control: C, controlAtOpen: C?, meaningless: Boolean, cleared: V): V =
    if (meaningless && control != controlAtOpen) cleared else value
