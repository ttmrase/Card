package com.cardforge.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp

// ===========================================================================
// 文字の決まり（日本語に合わせた段階。フォントは端末のもの）
//
// - 本文の行の高さは文字の約1.55倍、見出しは約1.35倍。字間は 0（M3 の既定は欧文向けで、かなが間延びする）。
// - 日本語の太さは 400 / 500 / 700 だけ。Black(900) は数字だけに使う（[numeral]）。
// - 画面のコードで fontSize を直接書かない。大きさが足りなければ、ここに名前の付いた段階を足す。
// - 画面外の最小は 11sp（注記だけ）。読んで操作を決める文は 13sp 以上。
// ===========================================================================

/** 行の高さの中で文字を上下の中央に置く。上下を切り詰めない（かなの濁点や「g」の下が欠けないように）。 */
private val Centered = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None
)

private fun style(
    size: Int,
    line: Int,
    weight: FontWeight,
    lineBreak: LineBreak
) = TextStyle(
    fontFamily = FontFamily.Default,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
    lineHeightStyle = Centered,
    lineBreak = lineBreak
)

// 見出しや短いラベルは、行の長さをそろえて折る（「…戦/う」のように1文字だけ残さない）。
private val Head = LineBreak.Heading

// 説明文は、禁則を守って丁寧に折る。
private val Para = LineBreak.Paragraph

/**
 * アプリ全体の文字の段階。
 *
 * 使い分け:
 * displaySmall＝勝敗の題字、headlineSmall＝ホームやシートの大見出し、titleLarge＝上のバーの題、
 * titleMedium＝行の題（カード名・デッキ名）・ダイアログの題、titleSmall＝セクションの見出し（金）、
 * bodyLarge＝入力する文字・リード文、bodyMedium＝ふつうの本文・効果の文、bodySmall＝補足・要約、
 * labelLarge＝ボタン、labelMedium＝チップ・入力欄のラベル、labelSmall＝タグ・注記。
 */
val AppTypography = Typography(
    displayLarge = style(56, 64, FontWeight.Bold, Head),
    displayMedium = style(48, 56, FontWeight.Bold, Head),
    displaySmall = style(40, 48, FontWeight.Bold, Head),
    headlineLarge = style(30, 40, FontWeight.Bold, Head),
    headlineMedium = style(26, 34, FontWeight.Bold, Head),
    headlineSmall = style(22, 30, FontWeight.Bold, Head),
    titleLarge = style(20, 28, FontWeight.Bold, Head),
    titleMedium = style(16, 24, FontWeight.Bold, Head),
    titleSmall = style(14, 20, FontWeight.Bold, Head),
    // 入力欄の文字にも使われる。入力中に前の行の折り返しが動かないよう、単純な折り方にしておく。
    bodyLarge = style(16, 26, FontWeight.Normal, LineBreak.Simple),
    bodyMedium = style(14, 22, FontWeight.Normal, Para),
    bodySmall = style(13, 20, FontWeight.Normal, Para),
    labelLarge = style(14, 20, FontWeight.Bold, Head),
    labelMedium = style(13, 18, FontWeight.Medium, Head),
    labelSmall = style(11, 16, FontWeight.Medium, Head)
)

/** 桁がそろう数字にする（増減する数・縦に並ぶ数に使う）。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 数字だけを極太で見せる（ライフ・攻守・カウンター）。日本語には使わない（端末によっては擬似的な太字になる）。 */
fun TextStyle.numeral(): TextStyle = copy(fontWeight = FontWeight.Black, fontFeatureSettings = "tnum")

/**
 * デュエルの盤面の中だけで使う文字。盤面は [CappedFontScale] で拡大率を 1.15 までに抑えて使う。
 */
object DuelType {
    /** ライフの数字。 */
    val Lp: TextStyle = style(20, 24, FontWeight.Black, Head).tabular()

    /** 手番の表示・プレイヤー名・盤面の小さなボタン。 */
    val BoardTitle: TextStyle = style(14, 18, FontWeight.Bold, Head)

    /** デッキ・墓地・除外の枚数。 */
    val BoardCount: TextStyle = style(14, 18, FontWeight.Bold, Head).tabular()

    /** フェイズの札・小さな札・「LP」。盤面でいちばん小さい文字。 */
    val BoardLabel: TextStyle = style(11, 14, FontWeight.Medium, Head)

    /** 演出の説明の帯・お知らせ。 */
    val Caption: TextStyle = style(13, 18, FontWeight.Bold, Head)
}

/**
 * この中では、端末の「文字の大きさ」の設定を [max] 倍までに抑える。
 *
 * 盤面やカードの絵は決まった大きさの枠に文字を置くので、文字だけが大きくなると数字が欠ける
 * （「1700」が「170」に見える）。盤面は 1.15、カードの絵の中は 1.0 で囲む。
 * ダイアログやシートは囲まない（そちらは設定どおりに大きくなる）。
 */
@Composable
fun CappedFontScale(max: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    // 拡大率が上限以下でも同じ形で囲む（途中で設定が変わっても、中の状態が作り直されないように）。
    val capped = remember(density.density, density.fontScale, max) {
        Density(density.density, minOf(density.fontScale, max))
    }
    CompositionLocalProvider(LocalDensity provides capped, content = content)
}
