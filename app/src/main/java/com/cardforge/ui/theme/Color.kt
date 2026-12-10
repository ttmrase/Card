package com.cardforge.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// ===========================================================================
// 色のトークン（Arcane Forge）
//
// 役割の決まり: 金＝価値（自分の番・大事なもの・見出し）、紫＝触れるもの、
// 種類の色（モンスター/魔法/罠）はカードを見分けるためだけに使う。
// 文字と背景の組み合わせは、コントラスト比を計算済みのものだけを使う（各行の数値）。
// ===========================================================================

// ---- 下地（暗い順）。影ではなく、色の段差で奥行きを出す。 ----

/** いちばん深い色。デュエルのマットの縁など。 */
val Ink0 = Color(0xFF0C0A12)

/** アプリの背景。 */
val Ink = Color(0xFF12101A)

/** 段1: セクション・一覧の行・上下のバー・シート。 */
val Surface1 = Color(0xFF1C1930)

/** 段2: ダイアログ・メニュー・段1の中のブロック・選ばれた行。縁に OutlineVariant を1dp引く。 */
val Surface2 = Color(0xFF262140)

/** 段3: 入力欄の塗り・押している間・無効なボタンの下地。 */
val Surface3 = Color(0xFF322B54)

/** 触れる要素の縁（入力欄・縁だけのボタン・未選択のチップ）。Surface1 上で 4.3、Surface2 上で 3.9。 */
val Outline = Color(0xFF8479B0)

/** 区切り線・カードの細い縁（飾り。文字や触れる縁には使わない）。 */
val OutlineVariant = Color(0xFF3F3862)

/** 本文。Surface1 上で 14.3。 */
val OnSurface = Color(0xFFEDE9F7)

/** 補助の文。Surface1 上で 9.4、Surface3 上で 7.2。 */
val OnSurfaceVariant = Color(0xFFC4BCE0)

/** 注記・ヒント。Surface1 上で 5.8、Surface2 上で 5.2。Surface3 の上では使わない（4.46 で不足）。 */
val OnSurfaceMuted = Color(0xFF9A92B8)

/** 無効な文字・アイコン。Surface1 上で 4.1、Surface3 上で 3.1（読める必要のない状態専用）。 */
val Disabled = Color(0xFF7E779C)

// ---- 紫（触れるもの） ----

/** 主要な塗り・リンク。Ink/Surface1/Surface2 の上の文字として 6.4 / 5.8 / 5.2。 */
val Accent = Color(0xFF9B87F5)

/** Accent で塗った上の文字（6.4）。 */
val OnAccent = Color(0xFF130E24)

/** 色付きの下地や Surface3 の上で紫の文字を出すとき。選択中のチップの文字。 */
val AccentBright = Color(0xFFB9A9FF)

/** グラデーションの始点（白文字で 6.8）。 */
val AccentDeep = Color(0xFF5B49B8)

/** 控えめな塗り（副ボタン・FAB・選ばれた行）。 */
val AccentContainer = Color(0xFF3A2F78)

/** AccentContainer の上の文字（8.8）。 */
val OnAccentContainer = Color(0xFFE6DFFF)

// ---- 金（価値） ----

/** 見出し・自分の番・使えるカードの輪。Surface1 上で 7.1。 */
val Gold = Color(0xFFC9A227)

/** 金で塗った上の文字（Gold 上 7.2、GoldBright 上 10.1、GoldDeep 上 5.0）。 */
val OnGold = Color(0xFF201A05)

/** 金のハイライト・選択中の金チップの文字。 */
val GoldBright = Color(0xFFE8C24A)

/** 金のグラデーションの下端。 */
val GoldDeep = Color(0xFFA8861C)

/** 金がかった帯（案内）。 */
val GoldContainer = Color(0xFF3D3210)

/** GoldContainer の上の文字（9.3）。 */
val OnGoldContainer = Color(0xFFF3DC8C)

// ---- 赤（取り返しのつかない操作・エラー） ----

/** 赤い「塗り」と「アイコン」用（Surface1 上 4.8）。文字には [DangerText] を使う。 */
val Danger = Color(0xFFE05C5C)

/** Danger で塗った上の文字（5.1）。白は 3.6 で不足するので使わない。 */
val OnDanger = Color(0xFF2A0A0A)

/** 赤い「文字」用。Surface1 上 7.5、Surface2 上 6.7。 */
val DangerText = Color(0xFFFF8A8A)

/** エラーの帯。 */
val DangerContainer = Color(0xFF5A1E26)

/** DangerContainer の上の文字（9.9）。 */
val OnDangerContainer = Color(0xFFFFDADA)

// ---- 緑（上昇・成功） ----

/** 効果による上昇（攻撃力アップなど）・成功を示す色。 */
val Boost = Color(0xFF5BD6A0)

/** 緑がかった帯。Boost の文字で 6.7。 */
val BoostContainer = Color(0xFF143D30)

/** BoostContainer の上の本文。 */
val OnBoostContainer = Color(0xFFA9F0D0)

// ---- カードの種類。塗り（枠・グラデーション・薄い下地）と、文字用の2つずつ。 ----
// 塗りの色は文字や縁には使わない（罠の色は暗い背景で 3:1 に届かない）。読ませるものは *Text を使う。

val MonsterColor = Color(0xFFB08A4A)
val SpellColor = Color(0xFF1F8A70)
val TrapColor = Color(0xFF9B3B7A)

/** モンスターの文字・縁用。自分の色を 24% 敷いた Surface1 の上で 6.8。 */
val MonsterText = Color(0xFFE3BE7C)

/** 魔法の文字・縁用（同 6.9）。 */
val SpellText = Color(0xFF5FD0B0)

/** 罠の文字・縁用（同 6.4）。 */
val TrapText = Color(0xFFEE8FCB)

// ---- カードの絵の中で使う色 ----

/** カードの表の、名前や数値の帯。 */
val CardInk = Color(0xFF15122A)

/** カードの絵の紋様の線。 */
val Glyph = Color(0xFFF3EEFF)

/** カードの裏のグラデーション（上→下）。 */
val CardBackTop = Color(0xFF2E2658)
val CardBackBottom = Color(0xFF141126)

/** ダイアログやシートの後ろに敷く幕。 */
val Scrim = Color(0x99000000)

// ---- 意味の別名（盤面）。色を変えるときは、ここだけ直せばよい。 ----

val TurnMine = Gold
val TurnOpponent = DangerText
val MarkUsable = Gold
val MarkTarget = Danger
val LpHigh = Boost
val LpMid = Gold
val LpLow = Danger

// ---- グラデーション ----

/** 金のボタン・今のフェイズ・勝敗の題字。上から下へ。 */
val BrushGold: Brush = Brush.verticalGradient(listOf(GoldBright, Gold, GoldDeep))

/** ホームの「デュエルを始める」。左から右へ。縁は Gold の 60%。 */
val BrushDuelCta: Brush = Brush.horizontalGradient(listOf(AccentDeep, TrapColor))

/** ヒーローやシートの見出しの、うっすらした照り。上から下へ。 */
val BrushSheen: Brush = Brush.verticalGradient(listOf(Surface2, Surface1))

/**
 * 塗りに使う色から、その色みの「文字・縁用」の色を返す。
 *
 * チップやタグは「色を薄く敷いた上に同じ色みの文字」を置くが、塗りの色のままだと暗すぎて読めない。
 * 対応が決まっている色は計算済みの明るい色に、それ以外はそのまま返す。
 */
fun textVariantOf(color: Color): Color = when (color) {
    Accent, AccentDeep, AccentContainer -> AccentBright
    Gold, GoldDeep -> GoldBright
    Danger -> DangerText
    MonsterColor -> MonsterText
    SpellColor -> SpellText
    TrapColor -> TrapText
    else -> color
}
