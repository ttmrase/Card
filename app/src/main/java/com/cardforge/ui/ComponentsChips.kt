package com.cardforge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.ui.theme.*

// ===========================================================================
// チップとタグ
//
// 役割ごとに部品を分ける（1つの見た目を5つの役割に使い回さない）。
//   ChoiceChip … 選ぶもの（絞り込み・1つ選ぶ・いくつも選ぶ）。未選択は縁だけ、選択は色の下地＋太い縁。
//   ActionChip … 押すと何かが起きるもの（「条件を追加」）。小さな塗りのボタン。
//   Tag        … 押せない札（「魔法」「効果」「永続」）。
//   InputChip  … 追加済みの項目。右の ✕ で外す。
//
// 高さ: 1列に並ぶ・単独で置くチップは見た目 36dp で、押せる範囲として 48dp を確保する。
//       FlowRowSimple の中（何段にも折り返す群）では 40dp で、48dp は確保しない
//       （確保すると段の間隔が 40dp から 56dp に広がり、チップの多い編集画面が長くなる）。
//
// 幅: ラベルには weight を付けない。横に送れる行（LazyRow・horizontalScroll）の中では幅の上限が無く、
//     weight を付けた子は「最小の幅の残り」しかもらえないので、ラベルが消えてしまう。
//     ラベルを行の最後に置けば、幅に上限があるときは残りの幅で省略・折り返しがされ、無いときは文字の幅になる。
// ===========================================================================

/** 何段にも折り返すチップの群の中かどうか。[FlowRowSimple] が true にする。 */
val LocalChipGroup = compositionLocalOf { false }

/** チップが読み上げでどう扱われるか。 */
private enum class ChipRole { Single, Multi, Plain }

/**
 * 選ぶためのチップ。
 *
 * [color] は選んだときの色み（既定は紫。カードの種類なら kindColor(kind)、カテゴリなら Gold）。
 * 文字と縁は、その色みの明るい方（読める方）に自動で置き換わる。
 * [multi] を true にすると「いくつも選べる」群として、選んだ印にチェックが付く。
 * [leading] には種類の紋章などを置ける（14dp ほど）。
 */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Accent,
    multi: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) = ChoiceChipBody(
    text, selected, modifier, color, showCheck = multi, enabled = enabled, leading = leading,
    role = if (multi) ChipRole.Multi else ChipRole.Single, onClick = onClick
)

/**
 * 少ない選択肢（4つくらいまで）から1つ選ぶ、チップの並び。ドロップダウンの代わりに使う。
 * [label] を渡すと上に小さな見出しが付く。
 */
@Composable
fun <T> ChoiceChipRow(
    items: List<T>,
    selected: T?,
    itemLabel: (T) -> String,
    modifier: Modifier = Modifier,
    label: String = "",
    color: Color = Accent,
    onSelect: (T) -> Unit
) {
    Column(modifier) {
        if (label.isNotBlank()) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = OnSurfaceVariant,
                modifier = Modifier.padding(bottom = Space.xs)
            )
        }
        FlowRowSimple(Modifier.selectableGroup()) {
            items.forEach { item ->
                ChoiceChip(itemLabel(item), selected = item == selected, color = color) { onSelect(item) }
            }
        }
    }
}

/** 押すと何かが起きるチップ（「条件を追加」など）。小さな塗りのボタンとして見せる。 */
@Composable
fun ActionChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = Icons.Rounded.Add,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val inGroup = LocalChipGroup.current
    val content = if (enabled) OnAccentContainer else Disabled
    Row(
        modifier = modifier
            .then(if (inGroup) Modifier else Modifier.minimumInteractiveComponentSize())
            .defaultMinSize(minHeight = Dimens.chipInGroup)
            .clip(Pill)
            .background(if (enabled) AccentContainer else Surface3)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = if (icon != null) 10.dp else 14.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(Dimens.iconTag))
            Spacer(Modifier.width(Space.xs))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 押せない札。一覧の行の「魔法」「効果」「永続」など。
 * [color] を渡すとその色み（種類なら kindColor(kind)）、省くと目立たない灰紫になる。
 */
@Composable
fun Tag(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    leading: (@Composable () -> Unit)? = null
) {
    val neutral = color == Color.Unspecified
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = Dimens.tag)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(if (neutral) Surface3 else color.copy(alpha = 0.20f))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Space.xs))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (neutral) OnSurfaceVariant else textVariantOf(color),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 追加済みの項目のチップ。右の ✕ を押すと [onRemove]。
 * [onClick] を渡すと、本体を押したときの動き（編集を開くなど）も付けられる。
 *
 * 中身はプレイヤーが決めた条件や名前で、長さが分からない。幅に入りきらなければ折り返して全部見せる
 * （「〜を除く」のような文の終わりが切れると、意味が逆に読めてしまうため、省略はしない）。
 */
@Composable
fun InputChip(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Accent,
    onClick: (() -> Unit)? = null,
    onRemove: () -> Unit
) = InputChipBody(text, modifier, color, onBodyClick = onClick, onRemove = onRemove, wholeChipRemoves = false)

// ---------------------------------------------------------------------------
// 従来の Chip（呼び出しが70か所ある）。引数から役割を見分けて、上の4つの見た目に振り分ける。
// 新しく書くコードでは ChoiceChip / ActionChip / Tag / InputChip を直接使う。
// ---------------------------------------------------------------------------

/**
 * 従来のチップ。引数から役割を見分ける:
 * - [onClick] が無い → [Tag]（[selected] なら [color] の色み、そうでなければ目立たない色）
 * - 「＋ 」（全角の＋と空白）で始まり、選択中でない → [ActionChip]
 * - 「 ✕」（空白と✕）で終わる → [InputChip]（従来どおり、どこを押しても外れる）
 * - それ以外 → [ChoiceChip] の見た目（1つ選ぶ群か、いくつも選ぶ群かは分からないので、チェックは付けない）
 *
 * 見分けるのは、アプリ自身が書く形（「＋ 条件を追加」「闇属性 ✕」）だけ。空白まで含めて見るのは、
 * プレイヤーが付けた名前（カテゴリ「＋強化」「封印✕」など）を、追加や削除のチップと取り違えないため。
 */
@Composable
fun Chip(
    text: String,
    selected: Boolean = false,
    color: Color = Accent,
    onClick: (() -> Unit)? = null
) {
    when {
        onClick == null ->
            Tag(text, color = if (selected) color else Color.Unspecified)

        !selected && text.startsWith(LegacyAddPrefix) ->
            ActionChip(text.removePrefix(LegacyAddPrefix).trim(), onClick = onClick)

        text.endsWith(LegacyRemoveSuffix) ->
            InputChipBody(
                text.removeSuffix(LegacyRemoveSuffix).trim(), Modifier, color,
                onBodyClick = null, onRemove = onClick, wholeChipRemoves = true
            )

        else ->
            ChoiceChipBody(
                text, selected, Modifier, color, showCheck = false, enabled = true, leading = null,
                role = ChipRole.Plain, onClick = onClick,
                // 1列に並べた従来の行（一覧の絞り込みなど）は折り返せないので、以前と同じ幅で収まるようにする。
                legacyRow = !LocalChipGroup.current
            )
    }
}

/** 従来の Chip で「追加」を表す書き出しと、「外す」を表す終わり。どちらも空白を含む。 */
private const val LegacyAddPrefix = "＋ "
private const val LegacyRemoveSuffix = " ✕"

// ---------------------------------------------------------------------------
// 実体
// ---------------------------------------------------------------------------

private val ChipMinWidth: Dp = 48.dp

/**
 * 文字が折り返すことのあるチップの形。1行のとき（高さ 40dp まで）は両端が半円になり、[Pill] と同じに見える。
 * 何行にも折り返して背が高くなったときは、角の丸みが 20dp のまま大きくならない
 * （[Pill] は高さの半分まで丸くなるので、3行を超えると左上の文字が角で欠ける）。
 */
private val ChipShape = RoundedCornerShape(20.dp)

@Composable
private fun ChoiceChipBody(
    text: String,
    selected: Boolean,
    modifier: Modifier,
    color: Color,
    showCheck: Boolean,
    enabled: Boolean,
    leading: (@Composable () -> Unit)?,
    role: ChipRole,
    onClick: () -> Unit,
    /**
     * 従来の Chip を折り返さない行に並べた場合。文字 12sp・横の余白 10dp・最小の幅なしにして、
     * 以前と同じ幅に収める（新しい寸法のままだと、幅 360dp の端末で5つ並べた行の最後が画面からはみ出す）。
     * 高さ 48dp ぶんの場所は確保する。
     */
    legacyRow: Boolean = false
) {
    val inGroup = LocalChipGroup.current
    val bright = textVariantOf(color)
    // 選ぶチップは、押すと必ず何かが切り替わる。軽い振動だけ返す（音は付けない）。
    val tick = rememberTick()
    val press = { tick(); onClick() }
    val spec = tween<Color>(Motion.Fast)
    val container by animateColorAsState(
        if (selected) color.copy(alpha = if (enabled) 0.24f else 0.12f) else Color.Transparent, spec, label = "chipFill"
    )
    val edge by animateColorAsState(
        when {
            !enabled -> OutlineVariant
            selected -> bright
            else -> Outline
        },
        spec, label = "chipEdge"
    )
    val content by animateColorAsState(
        when {
            !enabled -> Disabled
            selected -> bright
            else -> OnSurfaceVariant
        },
        spec, label = "chipText"
    )
    val click = when (role) {
        // 1つ選ぶ群: 「選択中／未選択」と読まれる。
        ChipRole.Single -> Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = press)
        // いくつも選ぶ群: 「チェックあり／なし」と読まれる。
        ChipRole.Multi -> Modifier.toggleable(selected, enabled = enabled, role = Role.Checkbox) { press() }
        // 従来の Chip: 群の種類が分からないので、ボタンとして読ませ、選択中だけを伝える。
        ChipRole.Plain -> Modifier.selectable(selected, enabled = enabled, role = Role.Button, onClick = press)
    }
    val reserve = when {
        // 何段にも並ぶ群では場所を確保しない（段の間が空きすぎるため）。
        inGroup -> Modifier
        // 高さだけ 48dp を確保し、見た目のチップはその中央に置く。幅は広げない。
        legacyRow -> Modifier
            .defaultMinSize(minHeight = Dimens.touchMin)
            .wrapContentHeight(Alignment.CenterVertically)
        else -> Modifier.minimumInteractiveComponentSize()
    }
    // 従来の Chip は以前と同じく文字を折り返す（狭い行に押し込まれても文字が欠けない）。
    // 何段にも並ぶ群のチップも、1段の幅いっぱいでも入らない長い言い方（文字を大きくした狭い画面での
    // 「相手モンスターがいても直接攻撃できる」）は折り返す。「…」で切ると、どの選択肢なのかが分からない。
    val wraps = role == ChipRole.Plain || inGroup
    Row(
        modifier = modifier
            .then(reserve)
            .defaultMinSize(
                minWidth = if (legacyRow) 0.dp else ChipMinWidth,
                minHeight = if (inGroup) Dimens.chipInGroup else Dimens.chip
            )
            .clip(ChipShape)
            .background(container)
            // 色だけに頼らないよう、選んだチップは縁も太くする。
            .border(if (selected) 1.5.dp else 1.dp, edge, ChipShape)
            .then(click)
            .padding(horizontal = if (legacyRow) 10.dp else 12.dp, vertical = Space.xs),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showCheck && selected) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(Space.xs))
        }
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Space.xs))
        }
        val style = if (legacyRow) {
            MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp)
        } else {
            MaterialTheme.typography.labelMedium
        }
        if (wraps) EvenText(text, style = style, color = content, maxLines = if (role == ChipRole.Plain) Int.MAX_VALUE else 3)
        else Text(text, style = style, color = content, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InputChipBody(
    text: String,
    modifier: Modifier,
    color: Color,
    onBodyClick: (() -> Unit)?,
    onRemove: () -> Unit,
    /** 従来の「… ✕」チップと同じく、どこを押しても外れる（押す先は1つだけになる）。 */
    wholeChipRemoves: Boolean
) {
    val inGroup = LocalChipGroup.current
    val bright = textVariantOf(color)
    // 外すと中身が1つ減る。軽い振動だけ返す（本体を押して編集を開くほうは、画面が移るだけなので何も返さない）。
    val tick = rememberTick()
    val remove = { tick(); onRemove() }
    val whole = when {
        wholeChipRemoves -> Modifier.clickable(onClickLabel = "外す", role = Role.Button, onClick = remove)
        onBodyClick != null -> Modifier.clickable(role = Role.Button, onClick = onBodyClick)
        else -> Modifier
    }
    val minHeight = if (inGroup) Dimens.chipInGroup else Dimens.chip
    // ラベルと ✕ を自前で並べる。Row + weight では、横に送れる行（幅の上限なし）でラベルの幅が 0 になり、
    // weight を外すと今度は長いラベルが ✕ を押し出してしまう。ここでは ✕ の幅を先に引いた残りをラベルに渡す。
    Layout(
        content = {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                color = bright
                // 行数は絞らない（中身は条件の文。終わりが切れると意味が変わる）。
            )
            // ✕ は自分の押せる範囲を持つ。見た目は 18dp だが、押せる範囲は幅 40dp × チップの高さ。
            // （群の中では 48dp を確保しない決まりなので、チップの中で取れる最大にしている）
            Box(
                modifier = if (wholeChipRemoves) Modifier
                else Modifier.clickable(onClickLabel = "外す", role = Role.Button, onClick = remove),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = if (wholeChipRemoves) null else "「$text」を外す",
                    tint = bright,
                    modifier = Modifier.size(Dimens.iconTag)
                )
            }
        },
        modifier = modifier
            .then(if (inGroup) Modifier else Modifier.minimumInteractiveComponentSize())
            .clip(ChipShape)
            .background(color.copy(alpha = 0.24f))
            .border(1.5.dp, bright, ChipShape)
            .then(whole)
    ) { measurables, constraints ->
        val start = InputChipStart.roundToPx()
        val closeWidth = InputChipClose.roundToPx()
        val pad = Space.xs.roundToPx()
        val labelMax = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - start - closeWidth).coerceAtLeast(0)
        } else Constraints.Infinity
        val label = measurables[0].measure(Constraints(maxWidth = labelMax))
        val height = maxOf(minHeight.roundToPx(), label.height + pad * 2, constraints.minHeight)
            .coerceAtMost(constraints.maxHeight)
        val close = measurables[1].measure(Constraints.fixed(closeWidth, height))
        val width = (start + label.width + closeWidth).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, height) {
            label.placeRelative(start, (height - label.height) / 2)
            close.placeRelative(width - closeWidth, 0)
        }
    }
}

/** [InputChip] の左の余白と、✕ の押せる範囲の幅。 */
private val InputChipStart: Dp = 12.dp
private val InputChipClose: Dp = 40.dp
