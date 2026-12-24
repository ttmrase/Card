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
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.resolveDefaults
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
 * - 3〜5行になる文は、行の数を変えない範囲で幅を狭め、行が言葉の切れ目で終わる所を探す。最後の行に2〜3文字だけを残さない。
 *   割れる言葉が減らないなら、幅いっぱいのまま組む。
 * - それより長い文は、そのまま組む。
 * - 改行を含む文と、[maxLines] に収まらず「…」で終わる文は、そのまま。
 *
 * 使うのは、題・補足・案内・ボタンのラベルまで。長い本文や効果の文には使わない（行ごとの右の空きが目立つ）。
 * 何十もの文を一度に組む所（遊び方の本文）にも使わない（幅を決めるために、文ごとに2〜4回余分に組む）。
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
    modifier = modifier.evenLines(remember(text) { AnnotatedString(text) }, style, textAlign ?: style.textAlign, maxLines),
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
    modifier = modifier.evenLines(text, style, textAlign ?: style.textAlign, maxLines),
    style = style,
    color = color,
    textAlign = textAlign,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis
)

/** Text に付ける、文を組む幅を決める修飾子。 */
@Composable
private fun Modifier.evenLines(text: AnnotatedString, style: TextStyle, align: TextAlign, maxLines: Int): Modifier {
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
        val own = constraints.constrainWidth(placeable.width)
        // 幅いっぱいに広げて使われたとき（weight・fillMaxWidth）は、狭めて組んだ文を、そろえる側へ寄せる。
        val spare = own - placeable.width
        val start = when (align) {
            TextAlign.End, TextAlign.Right -> spare
            TextAlign.Center -> spare / 2
            else -> 0
        }
        layout(own, placeable.height) { placeable.placeRelative(start, 0) }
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
            lastWidth = if (maxLines < 2 || !style.fontSize.isSp || text.text.contains('\n')) max else choose(max)
        }
        return lastWidth
    }

    /**
     * 幅を決めるために文を組む回数は、2行の文で2回、3行以上の文で多くても4回（1行に並べる・幅いっぱい・選んだ幅を2つまで）。
     * 幅を1つずつ変えて組み直すと、文の多い画面（遊び方・一覧）を開くのが目に見えて遅くなる。
     */
    private fun choose(max: Int): Int {
        // 文字の形を調べるのは1回だけにして、幅を変えて組むときは使い回す。
        val shaped = MultiParagraphIntrinsics(text, resolveDefaults(style, direction), emptyList(), density, fonts)
        fun lay(width: Int) = MultiParagraph(shaped, Constraints(maxWidth = width))
        val whole = shaped.maxIntrinsicWidth
        // 幅いっぱいに組んでも [MostLines] 行を超える長さの文は、下でもそろえない。ここで先に返すのは、1行に並べて測る幅が
        // Constraints の表せる大きさを超えると落ちるため（取り込んだ効果には、数万文字の名前がありうる）。
        if (whole > max.toFloat() * (MostLines + 1)) return max
        val em = with(density) { style.fontSize.toPx() }
        val breaks = phraseBreaks(text.text)
        // 1行に並べたときの、折ってよい所の左端の位置（ほかの文字の所は、あとで間を埋める）。
        val line = lay(ceil(whole).toInt() + 1)
        val edges = FloatArray(text.length + 1) { i ->
            when {
                i == 0 -> 0f
                i == text.length -> whole
                breaks[i].isNaN() -> Float.NaN
                else -> line.getHorizontalPosition(i, usePrimaryDirection = true)
            }
        }

        // ---- 2行に分ける。1行目が2行目より短いと、組んだ幅に2行目が収まらない。 ----
        var best = -1f
        var bestCost = Float.MAX_VALUE
        for (i in 1 until text.length) {
            if (breaks[i].isNaN()) continue
            val first = edges[i]
            val second = whole - first
            if (first > max || second > first + em * 0.4f) continue
            val cost = first / whole + breaks[i]
            if (cost < bestCost) {
                bestCost = cost
                best = maxOf(first, second)
            }
        }
        if (best > 0f) {
            val width = ceil(best).toInt() + 1
            // 端末が、選んだ所では折らないことがある（Android 13 からの、文節で折る設定）。3行になるなら狭めない。
            // 狭めたせいで行が増えると、2行までの題は、入るはずの文の終わりが「…」になる。
            return if (width < max && lay(width).lineCount <= 2) width else max
        }

        // ---- 3行以上になる文（か、よい切れ目の無い文）。行の数を変えない幅の中から、行の終わりがいちばんよい幅を選ぶ。 ----
        val full = lay(max)
        val lines = full.lineCount
        if (lines < 2 || lines > minOf(maxLines, MostLines)) return max
        // 幅いっぱいで言葉が割れていなければ、そのまま。狭めるのは、割れる言葉がはっきり減るときだけ
        // （減らないのに狭めると、割れる所が移るだけで、右の空きが増える）。
        val torn = tornIn(full, breaks, em)
        if (torn == 0f) return max
        fillEdges(edges)
        // 広いほうから半文字ずつ狭めて、折れる所の見当を付ける（文は組まない）。
        var width = max
        var least = torn - 0.01f
        for (step in 1..MostSteps) {
            val candidate = max - (em * step / 2f).toInt()
            if (candidate < max / 2) break
            val cost = foresee(edges, candidate.toFloat(), lines, breaks, em)
            if (cost < least - 0.001f) {
                least = cost
                width = candidate
            }
        }
        if (width == max) return max
        // 見当どおりに折れるとは限らないので、組んで確かめる。わずかなずれで1文字先まで行に入ってしまうことがあるので、
        // 見当より割れていたら、もう半文字だけ狭めた幅も組んでみて、割れ方の少ないほうを採る。
        fun tornAt(candidate: Int): Float {
            val laid = lay(candidate)
            return if (laid.lineCount <= lines) tornIn(laid, breaks, em) else Float.MAX_VALUE
        }
        val first = tornAt(width)
        val inner = width - (em / 2f).toInt()
        val second = if (first > least + 0.01f) tornAt(inner) else Float.MAX_VALUE
        return when {
            minOf(first, second) >= torn - 0.01f -> max
            second < first -> inner
            else -> width
        }
    }

    /** 組んだ文の「言葉の割れ方」。言葉の途中で折れた行と、短く取り残された最後の行があるほど大きい（無ければ 0）。 */
    private fun tornIn(laid: MultiParagraph, breaks: FloatArray, em: Float): Float {
        val last = laid.lineCount - 1
        var cost = 0f
        for (i in 0 until last) {
            val next = laid.getLineEnd(i)
            if (next < text.length && breaks[next].isNaN()) cost += tearCost(text.text, next)
        }
        // 最後の行の長さは、短すぎないかどうかだけを見る。長いほうをよいとすると、どの幅でも言葉の途中で折れる文が、
        // 折れる所を移すためだけに狭くなる（「確かめておき/たいこと」が「確/かめておきたいこと」になる）。
        if (laid.getLineRight(last) - laid.getLineLeft(last) < em * ShortLine) cost += LoneTail
        return cost
    }

    /** 折ってよい所のほかの文字の左端（NaN のまま）を、前後の分かっている位置の間に、文字の幅の目安で割り振る。 */
    private fun fillEdges(edges: FloatArray) {
        var from = 0
        for (to in 1..text.length) {
            if (edges[to].isNaN()) continue
            var weight = 0f
            for (i in from until to) weight += widthHint(text[i])
            val unit = (edges[to] - edges[from]) / weight
            for (i in from + 1 until to) edges[i] = edges[i - 1] + widthHint(text[i - 1]) * unit
            from = to
        }
    }

    /**
     * 幅 [width] で組んだときの「言葉の割れ方」（[tornIn]）を、文字の位置（[edges]）だけから見積もる。[lines] 行に収まらなければ、
     * いちばん悪い値。割れ方が同じなら、折りやすい所（[phraseBreaks]）で折れるほうが小さくなるよう、その分もわずかに足す。
     */
    private fun foresee(edges: FloatArray, width: Float, lines: Int, breaks: FloatArray, em: Float): Float {
        val length = text.length
        var start = 0
        var cost = 0f
        for (row in 1..lines) {
            var next = start
            while (next < length && edges[next + 1] - edges[start] <= width) next++
            if (next == length) {
                return if (edges[length] - edges[start] < em * ShortLine) cost + LoneTail else cost
            }
            // 行の終わりの空白は、幅からはみ出してもよい。
            while (next < length && text[next] == ' ') next++
            while (next > start + 1 && next < length && !mayWrap(text[next - 1], text[next])) next--
            if (next == length || next <= start) return Float.MAX_VALUE
            cost += if (breaks[next].isNaN()) tearCost(text.text, next) else breaks[next] * 0.1f
            start = next
        }
        return Float.MAX_VALUE
    }

    private companion object {
        /**
         * 最後の行がこれより短ければ「文字が取り残された」とみなす（文字の数）。その「悪さ」が [LoneTail]。
         * 言葉が1つ割れるのより軽くしておく（取り残しを直すために、割れる言葉を2つに増やさない）。
         */
        const val ShortLine = 3.5f
        const val LoneTail = 0.5f

        /** これより長い文は、幅を選ばずにそのまま組む（本文は、行がそろっているほうが読みやすい）。 */
        const val MostLines = 5

        /** 幅の見当を付けるのは、半文字ずつ8文字ぶんまで。 */
        const val MostSteps = 16
    }
}

/** 文字のおおよその幅（全角の1文字を1とする）。 */
private fun widthHint(c: Char): Float = when {
    c == ' ' -> 0.32f
    c.code < 0x250 -> 0.6f
    else -> 1f
}

/**
 * 端末が [before] と [after] の間で行を折ることがあるか。日本語は、行の頭と終わりに来られない文字のほかは、どこでも折る。
 * 英数字と記号（①②③ や … も）どうしの間では、空白のあとでだけ折る。
 */
private fun mayWrap(before: Char, after: Char): Boolean = when {
    // 「／」「＝」の前は、ここでは切れ目と見なさないが（[NeverFirst]）、端末は折る。
    after in "／＝～" -> true
    after in NeverFirst || before in NeverLast || before == NoBreakSpace || after == NoBreakSpace -> false
    before.code < 0x2E80 && after.code < 0x2E80 -> before == ' '
    else -> true
}

/** 言葉の途中（[breakStrength] が NaN の所）で折れた行の「悪さ」。折ってよい所の「折りにくさ」は、この 1/10 で数える。 */
private fun tearCost(text: String, i: Int): Float = when {
    // 数字と、その単位・見出し（「1 / 枚」「ATK / 1200」）。知らせたい数が割れるので、いちばん悪い。
    text[i - 1].isDigit() || text[i - 1] == ' ' && text[i].isDigit() -> 2f
    // 「っ」「ッ」「ー」や「／」で始まる行。言葉が2つ割れるより、もっと目につく。
    text[i] in SmallKana || text[i] in NeverFirst -> 1.3f
    // 数字が、単位ごと次の行へ行く（「デッキ / 1個」）。
    text[i].isDigit() -> 0.3f
    // かなどうしでも、助詞や「て」のあとなら、言葉の切れ目のことが多い（「として / まとめて」）。
    text[i].isHiragana() && text[i - 1] in "てではがにともの" -> 0.35f
    else -> 0.6f
}

/**
 * [text] を折ってよい所。返す配列の [i] は、i 文字目の前で折るときの「折りにくさ」（小さいほどよい切れ目。折れない所は NaN）。
 *
 * 辞書は使わず、おもに文字の種類の変わり目で見分ける: 読点・句点・「：」のあと、「・」や閉じ括弧のあと、開き括弧の前、
 * かなから漢字・カタカナ・数字へ変わる所（助詞のあと）、漢字からカタカナへ変わる所。
 * 漢字・カタカナ・数字の並びの途中では折らない。
 * 「」の中（カードやカテゴリの名前）は、ほかに折れる所が無いときだけ折る。探している名前が2行に割れると、目に入らない。
 */
internal fun phraseBreaks(text: String): FloatArray {
    var depth = 0
    return FloatArray(text.length) { i ->
        if (i == 0) return@FloatArray Float.NaN
        if (text[i - 1] == '「') depth++
        if (text[i - 1] == '」' && depth > 0) depth--
        breakStrength(text, i) + if (depth > 0) InsideName else 0f
    }
}

/** 「」の中で折るときに足す「折りにくさ」。どの切れ目よりも折りにくく、言葉の途中（NaN の所）よりは折りやすい。 */
private const val InsideName = 0.35f

private fun breakStrength(text: String, i: Int): Float {
    val before = text[i - 1]
    val after = text[i]
    return when {
        // 行の頭に来られない文字の前と、行の終わりに来られない文字の後ろ。
        after in NeverFirst || after in SmallKana -> Float.NaN
        before in NeverLast -> Float.NaN
        // 空白の前の見出しと、後ろの数字は組（「ATK 1200」「カード 20」）。助詞のあとの空白は、ただの間なので折ってよい（「ライフは 8000」）。
        before == ' ' && after.isDigit() -> if (text.getOrNull(i - 2)?.isHiragana() == true) 0.1f else Float.NaN
        before in "、。？！：；" -> 0f
        before == ' ' || before == '　' -> 0.04f
        // 閉じ括弧のあとの助詞は、括弧と離さない（「アララギ」の）。
        before in "・／＝" -> 0.06f
        before in "」』）】〉》〕" -> if (after.isHiragana()) Float.NaN else 0.06f
        after in "（「『【〈《〔" -> 0.06f
        before.isHiragana() && !after.isHiragana() -> when {
            // 「お互い」「ご確認」。
            before == 'お' || before == 'ご' -> Float.NaN
            // 前の言葉に寄りかかる1文字の言葉（「攻撃力の分の」「いる間は」）。「分類」「時間」のような言葉の頭とは、次の文字で見分ける。
            after in LeaningNouns && (i + 1 == text.length || text[i + 1] in AfterLeaningNoun) -> 0.35f
            // 動詞の途中かもしれない（「取り込む」「書き出す」「組み立て」）。ほかに無ければ折る。
            before in "りきみいしちえけめれ" -> 0.2f
            else -> 0.1f
        }
        // 「を」のあとは、かなが続いても必ず切れ目（「名前を/つける」）。
        before == 'を' -> 0.1f
        // 「カードは/ありません」「カードが/あります」。ほかのかなどうしの切れ目は、文の種類の変わり目では見つからない。
        // 「では/ありません」とは分けない。
        (before == 'は' || before == 'が') && text.getOrNull(i - 2) != 'で' &&
            VerbsAfterTopic.any { text.startsWith(it, i) } -> 0.12f
        // 漢字の言葉とカタカナの言葉の間（「機械騎士/ヴェル」）。「魔法カード」のような1つの言葉も多いので、折りにくくしておく。
        before.isKanji() && after.isKatakana() -> 0.25f
        else -> Float.NaN
    }
}

/** 行の頭に来られない文字と、行の終わりに来られない文字。 */
private const val NeverFirst = "、。，．・：；？！」』）】〉》〕々…％＝=／/)] 　〜～"
private const val NeverLast = "（「『【〈《〔(["

private const val NoBreakSpace = '\u00A0'

private const val LeaningNouns = "分間時際方数前後上中"
private const val AfterLeaningNoun = "のはにをがでもだ、。"

/** 「は」「が」のすぐ後ろに続く、かなだけの動詞の頭。 */
private val VerbsAfterTopic = listOf("あり", "なり", "でき")

/** 前の文字と合わせて1つの音になる文字。行の頭に来ると、言葉が割れて見える。 */
private const val SmallKana = "ーぁぃぅぇぉっゃゅょァィゥェォッャュョヵヶ"

private fun Char.isHiragana(): Boolean = this in 'ぁ'..'ゟ'
private fun Char.isKatakana(): Boolean = this in 'ァ'..'ヺ'
private fun Char.isKanji(): Boolean = this in '一'..'鿿'
