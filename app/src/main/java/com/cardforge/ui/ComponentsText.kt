package com.cardforge.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.ceil

// ===========================================================================
// 折り返す短い文
//
// 日本語の文は、幅いっぱいまで詰めて文字の途中で折り返す。2行になる短い文（一覧の行の補足・空の画面の案内・
// ボタンのラベル）では、最後の行に「す。」の1〜2文字だけが残ったり、言葉の途中で切れたりして、組みかけに見える。
// EvenText は、そういう文を「、」や助詞のあとで折り、2つの行の長さをそろえる。
//
// 文字の段階（Type.kt）の LineBreak.Heading にも同じ働きがあるが、効くのは Android 13 からで、
// 本文の段階（LineBreak.Paragraph）には無い。ここでは文を組む幅を狭めるだけなので、どの版でも同じように効く。
// ===========================================================================

/**
 * 2〜3行に折り返すことのある短い文。中身は [Text] そのもので、折り返す位置だけが違う（文の文字は変えない）。
 *
 * - 1行に収まる文は、ふつうの [Text] と同じ。
 * - 2行になる文は、言葉の切れ目（[phraseBreaks]）で折り、1行目を2行目より短くしない。
 * - 3行以上になる文は、最後の行に2〜3文字しか残らないときだけ、行の数を変えずに幅を狭める。
 * - 改行を含む文と、[maxLines] に収まらず「…」で終わる文は、そのまま。
 *
 * 使うのは、題・補足・案内・ボタンのラベルまで。長い本文や効果の文には使わない（行ごとの右の空きが目立つ）。
 */
@Composable
fun EvenText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE
) = Text(
    text,
    modifier = modifier.evenLines(remember(text) { AnnotatedString(text) }, style, maxLines),
    style = style,
    color = color,
    textAlign = textAlign,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis
)

/** 一部の色や太さを変えた文の [EvenText]。 */
@Composable
fun EvenText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE
) = Text(
    text,
    modifier = modifier.evenLines(text, style, maxLines),
    style = style,
    color = color,
    textAlign = textAlign,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis
)

/** Text に付ける、文を組む幅を決める修飾子。 */
@Composable
private fun Modifier.evenLines(text: AnnotatedString, style: TextStyle, maxLines: Int): Modifier {
    val fonts = LocalFontFamilyResolver.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val even = remember(text, style, maxLines, fonts, density, direction) {
        EvenLines(text, style, maxLines, fonts, density, direction)
    }
    return layout { measurable, constraints ->
        val whole = if (constraints.hasBoundedWidth) measurable.maxIntrinsicWidth(Constraints.Infinity) else 0
        val width = if (whole > constraints.maxWidth) even.widthFor(constraints.maxWidth) else constraints.maxWidth
        val placeable = measurable.measure(
            constraints.copy(minWidth = minOf(constraints.minWidth, width), maxWidth = width)
        )
        layout(constraints.constrainWidth(placeable.width), placeable.height) { placeable.placeRelative(0, 0) }
    }
}

/** [EvenText] の、文を組む幅を決める係。同じ幅で測り直されたときは、前の答えを返す。 */
private class EvenLines(
    private val text: AnnotatedString,
    private val style: TextStyle,
    private val maxLines: Int,
    private val fonts: FontFamily.Resolver,
    private val density: Density,
    private val direction: LayoutDirection
) {
    private var lastMax = -1
    private var lastWidth = -1

    /** 幅 [max] に収まらない文を、どの幅で組むか（[max] 以下）。 */
    fun widthFor(max: Int): Int {
        if (max != lastMax) {
            lastMax = max
            lastWidth = if (text.text.contains('\n')) max else choose(max)
        }
        return lastWidth
    }

    private fun choose(max: Int): Int {
        val measurer = TextMeasurer(fonts, density, direction, cacheSize = 0)
        // 1行に並べたときの、文字ごとの左端の位置。
        val line = measurer.measure(text, style, softWrap = false, maxLines = 1)
        val whole = line.size.width.toFloat()
        val em = with(density) { style.fontSize.toPx() }

        // ---- 2行に分ける。1行目が2行目より短いと、組んだ幅に2行目が収まらない。 ----
        val breaks = phraseBreaks(text.text)
        var best = -1f
        var bestCost = Float.MAX_VALUE
        for (i in 1 until text.length) {
            val strength = breaks[i]
            if (strength.isNaN()) continue
            val first = line.getHorizontalPosition(i, usePrimaryDirection = true)
            val second = whole - first
            if (first > max || second > first + em * 0.4f) continue
            val cost = first / whole + strength
            if (cost < bestCost) {
                bestCost = cost
                best = maxOf(first, second)
            }
        }
        if (best > 0f && maxLines >= 2) return ceil(best).toInt().plus(1).coerceAtMost(max)

        // ---- 3行以上になる文（か、よい切れ目の無い文）。最後の行が短すぎるときだけ、行の数を変えずに狭める。 ----
        fun lay(width: Int) = measurer.measure(text, style, constraints = Constraints(maxWidth = width))
        val full = lay(max)
        val lines = full.lineCount
        if (lines < 2 || lines > maxLines) return max
        if (full.getLineRight(lines - 1) - full.getLineLeft(lines - 1) >= em * ShortLine) return max
        var width = max
        var tooNarrow = max / 2
        while (width - tooNarrow > em / 2f) {
            val middle = (width + tooNarrow) / 2
            if (lay(middle).lineCount <= lines) width = middle else tooNarrow = middle
        }
        return width
    }

    private companion object {
        /** 最後の行がこれより短ければ「文字が取り残された」とみなす（文字の数）。 */
        const val ShortLine = 3.5f
    }
}

/**
 * [text] を折ってよい所。返す配列の [i] は、i 文字目の前で折るときの「折りにくさ」（小さいほどよい切れ目。折れない所は NaN）。
 *
 * 辞書は使わず、文字の種類の変わり目で見分ける: 読点・句点のあと、「・」や閉じ括弧のあと、開き括弧の前、
 * かなから漢字・カタカナ・数字へ変わる所（助詞のあと）、漢字からカタカナへ変わる所。
 * 漢字・カタカナ・数字の並びの途中では折らない。
 */
internal fun phraseBreaks(text: String): FloatArray = FloatArray(text.length) { i ->
    if (i == 0) Float.NaN else breakStrength(text[i - 1], text[i])
}

private fun breakStrength(before: Char, after: Char): Float = when {
    // 行の頭に来られない文字の前と、行の終わりに来られない文字の後ろ。
    after in "、。，．・：；？！」』）】〉》〕ー々…％／/)] 　" || after in "ぁぃぅぇぉっゃゅょァィゥェォッャュョヵヶ" -> Float.NaN
    before in "（「『【〈《〔([" -> Float.NaN
    before in "、。？！" -> 0f
    before == ' ' || before == '　' -> 0.04f
    // 閉じ括弧のあとの助詞は、括弧と離さない（「アララギ」の）。
    before in "・／" -> 0.06f
    before in "」』）】〉》〕" -> if (after.isHiragana()) Float.NaN else 0.06f
    after in "（「『【〈《〔" -> 0.06f
    before.isHiragana() && !after.isHiragana() -> when (before) {
        // 「お互い」「ご確認」。
        'お', 'ご' -> Float.NaN
        // 動詞の途中かもしれない（「取り込む」「書き出す」「組み立て」）。ほかに無ければ折る。
        'り', 'き', 'み', 'い', 'し', 'ち', 'え', 'け', 'め', 'れ' -> 0.2f
        else -> 0.1f
    }
    // 漢字の言葉とカタカナの言葉の間（「機械騎士/ヴェル」）。「魔法カード」のような1つの言葉も多いので、折りにくくしておく。
    before.isKanji() && after.isKatakana() -> 0.25f
    else -> Float.NaN
}

private fun Char.isHiragana(): Boolean = this in 'ぁ'..'ゟ'
private fun Char.isKatakana(): Boolean = this in 'ァ'..'ヺ'
private fun Char.isKanji(): Boolean = this in '一'..'鿿'
