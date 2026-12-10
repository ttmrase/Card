package com.cardforge.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

// ===========================================================================
// 角の丸みの決まり
//
// extraSmall 6  : カードの絵・サムネイル・タグ・盤面の小さな札
// small      10 : 入力欄・選択欄・ブロックの中の箱・お知らせ・盤面のパネル
// medium     14 : セクションのカード・一覧の行・メニューのカード
// large      20 : ダイアログ・ヒーロー
// Pill          : ボタン・チップ・FAB・バッジ（両端が半円）
// SheetShape    : 下から出るシート（上の角だけ 28）
// ===========================================================================

/**
 * MaterialTheme に渡す形。
 *
 * extraLarge は M3 の AlertDialog が既定で使う。ダイアログの角は 20 と決めたので、ここも 20 にしてある
 * （22か所の AlertDialog を1つずつ直さなくても揃う）。シートの 28 は [SheetShape] を明示して使う。
 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

/** 両端が半円の形。ボタン・チップ・バッジ。 */
val Pill: Shape = RoundedCornerShape(50)

/** 下から出るシートの形（上の角だけ丸い）。 */
val SheetShape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
