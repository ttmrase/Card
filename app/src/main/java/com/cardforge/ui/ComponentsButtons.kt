package com.cardforge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.ui.theme.*

// ===========================================================================
// ボタン
//
// 役割ごとに見た目を1つに決める。
//   PrimaryButton    … その画面・シートでいちばん大事な操作（保存・決定・発動する）。1画面に1つ。
//   GoldButton       … デュエルを始める系だけ（デュエル開始・もう一度）。
//   SecondaryButton  … 次に大事な操作（効果を追加・プリセットから読み込む）。
//   OutlineButton    … どちらでもよい別の選択（戻る・あとで）。
//   TextAction       … ダイアログの「キャンセル」や、文中のリンク。
//   DangerButton / DangerTextAction … 取り返しのつかない操作（削除・終了する）。
//   CompactButton    … デュエルの盤面の中だけ。
//
// どのボタンも、ラベルが長ければ2行まで折り返す（高さは最小値で、固定しない）。
// 無効のときは段3の色に沈み、押している間はわずかに縮む。
// ===========================================================================

/** ボタンの見た目の種類。[CompactButton] で指定する。 */
enum class ButtonVariant { Primary, Gold, Secondary, Outline, Danger }

/** 画面・シートの主役のボタン（52dp、紫の塗り）。[loading] の間は回る印を出して押せなくする。 */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, loading, icon,
    fill = SolidColor(Accent), content = OnAccent, border = null,
    minHeight = Dimens.buttonPrimary, minWidth = 64.dp
)

/** デュエルを始めるボタン（52dp、金のグラデーション）。ほかの用途には使わない。 */
@Composable
fun GoldButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, loading, icon,
    fill = BrushGold, content = OnGold, border = BorderStroke(1.dp, GoldBright.copy(alpha = 0.7f)),
    minHeight = Dimens.buttonPrimary, minWidth = 64.dp
)

/** 2番目に大事な操作のボタン（48dp、控えめな紫の塗り）。 */
@Composable
fun SecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, loading, icon,
    fill = SolidColor(AccentContainer), content = OnAccentContainer, border = null,
    minHeight = Dimens.button, minWidth = 64.dp
)

/** どちらでもよい別の選択のボタン（48dp、縁だけ）。 */
@Composable
fun OutlineButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, loading, icon,
    fill = null, content = AccentBright, border = BorderStroke(1.dp, Outline),
    minHeight = Dimens.button, minWidth = 64.dp
)

/** 文字だけのボタンの、左右の余白（押した跡が文字にくっつかないように）。 */
private val TextActionPadding = 12.dp

/**
 * 文字だけのボタン（[TextAction]・[DangerTextAction]）の、文字の左の端を、まわりの文の左の端とそろえる。
 * ボタンは自分の中に余白を持つので、そのまま文の下に置くと 12dp だけ右へずれて見える。
 */
fun Modifier.flushStart(): Modifier = offset(x = -TextActionPadding)

/** [flushStart] の右側版。文字の右の端を、まわりの中身の右の端とそろえる。 */
fun Modifier.flushEnd(): Modifier = offset(x = TextActionPadding)

/**
 * 文字だけのボタン。ダイアログの「キャンセル」や、文中の「追加・編集」など。
 * 文の下や、行の端に1つだけ置くときは、[flushStart]・[flushEnd] で文字の端をまわりとそろえられる。
 */
@Composable
fun TextAction(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, false, icon,
    fill = null, content = AccentBright, border = null,
    minHeight = Dimens.button, minWidth = Dimens.touchMin, horizontalPadding = TextActionPadding
)

/** 取り返しのつかない操作のボタン（48dp、赤の塗り）。ふつうのボタンのすぐ隣には並べない。 */
@Composable
fun DangerButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, false, icon,
    fill = SolidColor(Danger), content = OnDanger, border = null,
    minHeight = Dimens.button, minWidth = 64.dp
)

/** 取り返しのつかない操作の、文字だけのボタン（ダイアログの「削除」など）。 */
@Composable
fun DangerTextAction(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: () -> Unit
) = ButtonBody(
    text, onClick, modifier, enabled, false, icon,
    fill = null, content = DangerText, border = null,
    minHeight = Dimens.button, minWidth = Dimens.touchMin, horizontalPadding = TextActionPadding
)

/**
 * デュエルの盤面の中で使う小さなボタン（40dp、最小の幅 72dp、折り返さない）。
 *
 * [variant] は省略できない（DuelBoard.kt に残っている旧い CompactButton(label, enabled, filled, color) と
 * 引数で区別するため。旧い方が無くなったら既定値を付けてよい）。
 */
@Composable
fun CompactButton(
    text: String,
    variant: ButtonVariant,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val look = lookOf(variant)
    ButtonBody(
        text, onClick, modifier, enabled, false, null,
        fill = look.fill, content = look.content, border = look.border,
        minHeight = Dimens.buttonCompact, minWidth = Dimens.buttonCompactMinWidth,
        horizontalPadding = 14.dp, textStyle = DuelType.BoardTitle, maxLines = 1
    )
}

private class ButtonLook(val fill: Brush?, val content: Color, val border: BorderStroke?)

private fun lookOf(variant: ButtonVariant): ButtonLook = when (variant) {
    ButtonVariant.Primary -> ButtonLook(SolidColor(Accent), OnAccent, null)
    ButtonVariant.Gold -> ButtonLook(BrushGold, OnGold, BorderStroke(1.dp, GoldBright.copy(alpha = 0.7f)))
    ButtonVariant.Secondary -> ButtonLook(SolidColor(AccentContainer), OnAccentContainer, null)
    ButtonVariant.Outline -> ButtonLook(null, AccentBright, BorderStroke(1.dp, Outline))
    ButtonVariant.Danger -> ButtonLook(SolidColor(Danger), OnDanger, null)
}

/**
 * ボタンの実体。[fill] が null なら塗り無し（縁だけ・文字だけ）。
 *
 * M3 の Button を使わないのは、グラデーションの塗り・2行に折り返すラベル・押したときの縮みを
 * 1つの作りでそろえるため。
 */
@Composable
private fun ButtonBody(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    loading: Boolean,
    icon: ImageVector?,
    fill: Brush?,
    content: Color,
    border: BorderStroke?,
    minHeight: Dp,
    minWidth: Dp,
    horizontalPadding: Dp = 20.dp,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    maxLines: Int = 2
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !loading) Motion.PressScale else 1f,
        animationSpec = Motion.Press,
        label = "buttonPress"
    )
    val color = if (enabled) content else Disabled
    // 無効のとき: 塗りのあるボタンは段3の色に沈める。塗りの無いボタンは文字と縁だけ薄くする。
    val background: Brush? = when {
        fill == null -> null
        enabled -> fill
        else -> SolidColor(Surface3)
    }
    val edge: BorderStroke? = when {
        border == null -> null
        enabled -> border
        fill != null -> null
        else -> BorderStroke(border.width, OutlineVariant)
    }
    // 波紋（押した跡）はラベルの色で出す。
    CompositionLocalProvider(LocalContentColor provides color) {
        Row(
            modifier = modifier
                // 縮みは描画のときだけ読む（押すたびに組み直さない）。
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
                .clip(Pill)
                .then(if (background != null) Modifier.background(background) else Modifier)
                .then(if (edge != null) Modifier.border(edge, Pill) else Modifier)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    enabled = enabled && !loading,
                    role = Role.Button,
                    onClick = onClick
                )
                // 回る印は目にしか見えない。読み上げには「処理中」と伝える（ただの「無効」と区別がつくように）。
                .then(if (loading) Modifier.semantics { stateDescription = "処理中" } else Modifier)
                .padding(horizontal = horizontalPadding, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = color,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(Space.sm))
            } else if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(Dimens.iconSmall))
                Spacer(Modifier.width(Space.sm))
            }
            // ラベルは行の最後の子で、weight は付けない。幅に上限があれば残りの幅で折り返し・省略され、
            // 上限の無い行（横に送れる行）では文字の幅になる（weight を付けるとそこで幅が 0 になる）。
            if (maxLines > 1) {
                // 2行に折り返すラベルは、言葉の切れ目で折る（「変更を捨てて前の画/面に戻る」にしない）。
                EvenText(text, style = textStyle, color = color, textAlign = TextAlign.Center, maxLines = maxLines)
            } else {
                Text(
                    text = text,
                    style = textStyle,
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
