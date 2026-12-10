package com.cardforge.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

// ===========================================================================
// 余白・大きさ・動きの決まり（4dp の升目）
// ===========================================================================

/**
 * 余白。画面のコードでは数値を直接書かず、ここから選ぶ。
 *
 * 目安: 画面の左右 lg(16)（盤面は sm(8)）／セクション同士 lg(16)／セクションの内側 lg(16)／
 * セクションの中の要素同士 md(12)／一覧の行同士 sm(8)・行の内側 md(12)／チップ同士 sm(8)／
 * ラベルと入力欄の間 xs(4)／アイコンと文字の間 sm(8)（行の中では md(12)）。
 */
object Space {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
    val xxxl: Dp = 48.dp
}

/**
 * 部品の大きさ。
 *
 * （設計書では Size という名前だが、盤面のファイルが androidx.compose.ui.geometry.Size を
 *  名指しで import していて取り違えるので、Dimens にしてある。）
 */
object Dimens {
    /** 指で押す要素の最小の大きさ。 */
    val touchMin: Dp = 48.dp

    /** ふつうのボタンの高さ。 */
    val button: Dp = 48.dp

    /** 画面やシートの主役のボタンの高さ。 */
    val buttonPrimary: Dp = 52.dp

    /** 盤面の中の小さなボタンの高さと最小の幅。 */
    val buttonCompact: Dp = 40.dp
    val buttonCompactMinWidth: Dp = 72.dp

    /** チップの見た目の高さ。1列に並ぶときは、これに加えて押せる範囲 48dp を確保する。 */
    val chip: Dp = 36.dp

    /** 何段にも折り返して並ぶチップの高さ（段ごとに 48dp を取ると画面が長くなるので、40dp で詰める）。 */
    val chipInGroup: Dp = 40.dp

    /** タグ（押せない札）の高さ。 */
    val tag: Dp = 22.dp

    /** 入力欄・選択欄の箱の高さ。 */
    val field: Dp = 48.dp

    /** アイコン。ボタンやチップの中は iconSmall、タグの中は iconTag。 */
    val icon: Dp = 24.dp
    val iconSmall: Dp = 20.dp
    val iconTag: Dp = 18.dp

    /** 上のバーの高さ（ステータスバーの分は別）。 */
    val topBar: Dp = 56.dp

    /** 一覧の行の最小の高さ。 */
    val listRowMin: Dp = 72.dp

    /** 細い線（区切り・縁）。 */
    val hairline: Dp = 1.dp

    /** カードのサムネイル（縦横比はどれも 0.72）。 */
    val thumbS: DpSize = DpSize(36.dp, 50.dp)
    val thumbM: DpSize = DpSize(48.dp, 66.dp)
    val thumbL: DpSize = DpSize(96.dp, 133.dp)

    /** 本文の最大の幅（横に広い端末で間延びしないように）。盤面は boardMaxWidth。 */
    val contentMaxWidth: Dp = 600.dp
    val boardMaxWidth: Dp = 520.dp
}

/**
 * 動きの決まり（デュエルの演出以外）。
 *
 * 入ってくるもの＝フェード＋8dp せり上がり、出ていくもの＝フェードだけで速く。
 * デュエルの外では、300ms を超えて操作を止めない。
 */
object Motion {
    /** 押した反応・チップやスイッチの色・消えるときのフェード（ミリ秒）。 */
    const val Fast: Int = 120

    /** 要素の出入り・開閉・戻る遷移。 */
    const val Base: Int = 220

    /** 進む遷移。 */
    const val Slow: Int = 280

    /** カードの回転など、いちばん長い動き。 */
    const val Slowest: Int = 380

    /** 入ってくるものの緩急。 */
    val Enter: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 出ていくものの緩急。 */
    val Exit: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    /** 押している間の縮み（[PressScale] 倍）に使うばね。 */
    val Press: SpringSpec<Float> = spring(dampingRatio = 0.7f, stiffness = 500f)

    const val PressScale: Float = 0.97f
}
