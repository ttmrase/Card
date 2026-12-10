package com.cardforge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.ui.theme.*
import kotlinx.coroutines.delay

// ===========================================================================
// 選ぶ・入れるための部品
//
//   LabeledCheckbox / LabeledSwitch … 行のどこを押しても切り替わるチェック・スイッチ
//   AppTextField   … 文字の入力欄（ラベルは箱の上、補足やエラーは箱の下）
//   SearchField    … 検索の入力欄（丸い箱、虫めがね、消すボタン）
//   SelectField    … 「選ぶ」入力欄の見た目（押すと一覧を開く。開くものは呼ぶ側が用意する）
//   Dropdown       … 従来のドロップダウン（SelectField ＋ メニュー）
//   NumberField    … 数値の入力欄（− ＋ のボタンを付けられる）
//   Stepper        … 小さな範囲の数（レベル 1〜12 など）を − ＋ で選ぶ
//   OverflowMenu / AppMenuItem … 「その他」のメニュー
//
// 入力欄・選択欄は幅いっぱいに広がる。横に並べるときは Modifier.weight(1f) を付ける。
// ===========================================================================

// ---------------------------------------------------------------------------
// チェック・スイッチ
// ---------------------------------------------------------------------------

/**
 * ラベル付きのチェックボックス。行のどこを押しても切り替わり、読み上げでもラベルと一緒に読まれる。
 * [supporting] には、その設定の短い説明を書ける。
 */
@Composable
fun LabeledCheckbox(
    text: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimens.touchMin)
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 6.dp),
        verticalAlignment = if (supporting == null) Alignment.CenterVertically else Alignment.Top
    ) {
        // 箱そのものは押せなくして、行全体を1つの押す先にする。
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.padding(start = 2.dp, top = if (supporting == null) 0.dp else 3.dp)
        )
        Spacer(Modifier.width(Space.md))
        ToggleTexts(text, supporting, enabled, Modifier.weight(1f))
    }
}

/** ラベル付きのスイッチ。行のどこを押しても切り替わる。すぐに効く設定（音を鳴らす、など）に使う。 */
@Composable
fun LabeledSwitch(
    text: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimens.touchMin)
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ToggleTexts(text, supporting, enabled, Modifier.weight(1f))
        Spacer(Modifier.width(Space.md))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ToggleTexts(text: String, supporting: String?, enabled: Boolean, modifier: Modifier) {
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) OnSurface else Disabled
        )
        if (supporting != null) {
            Text(
                supporting,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) OnSurfaceVariant else Disabled
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 入力欄の共通の見た目
// ---------------------------------------------------------------------------

/** 入力欄の上の小さなラベル。 */
@Composable
private fun FieldLabel(label: String, error: Boolean = false, enabled: Boolean = true) {
    if (label.isBlank()) return
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = when {
            !enabled -> Disabled
            error -> DangerText
            else -> OnSurfaceVariant
        },
        modifier = Modifier.padding(bottom = Space.xs)
    )
}

/** 入力欄の下の補足。エラーがあればそちらを赤で出す。 */
@Composable
private fun FieldSupport(supporting: String?, error: String?) {
    val text = error ?: supporting ?: return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error != null) DangerText else OnSurfaceMuted,
        modifier = Modifier.padding(top = Space.xs)
    )
}

/** 入力欄の箱の縁。ふだんは細い線、入力中は紫の太い線、エラーは赤の太い線。 */
@Composable
private fun Modifier.fieldBorder(focused: Boolean, error: Boolean, enabled: Boolean): Modifier {
    val shape = MaterialTheme.shapes.small
    return this.border(
        width = if (focused || error) 2.dp else 1.dp,
        color = when {
            !enabled -> OutlineVariant
            error -> DangerText
            focused -> Accent
            else -> Outline
        },
        shape = shape
    )
}

private val FieldPaddingHorizontal: Dp = 14.dp
private val FieldPaddingVertical: Dp = 10.dp

// ---------------------------------------------------------------------------
// 文字の入力欄
// ---------------------------------------------------------------------------

/**
 * 文字の入力欄。ラベルは箱の上、[supporting]（補足）や [error]（エラー文。null でなければ赤くなる）は箱の下に出る。
 *
 * 1行の欄は、キーボードの確定キーが「完了」になり、押すとキーボードが閉じる。
 * 続けて次の欄へ進ませたいときは keyboardOptions に ImeAction.Next を渡す。
 */
@Composable
fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    supporting: String? = null,
    error: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(
        imeAction = if (singleLine) ImeAction.Done else ImeAction.Default
    ),
    keyboardActions: KeyboardActions? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) OnSurface else Disabled),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions ?: KeyboardActions(onDone = { focusManager.clearFocus() }),
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        interactionSource = interaction,
        cursorBrush = SolidColor(Accent),
        decorationBox = { inner ->
            TextFieldBox(
                label, value.isEmpty(), placeholder, supporting, error, singleLine, enabled, focused,
                leading, trailing, inner
            )
        }
    )
}

/**
 * [AppTextField] と同じ見た目で、カーソルの位置や選択範囲も呼ぶ側で持つ形。
 * 開いたときに中身を全部選んでおきたい入力（名前の変更など）に使う。
 */
@Composable
fun AppTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    supporting: String? = null,
    error: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(
        imeAction = if (singleLine) ImeAction.Done else ImeAction.Default
    ),
    keyboardActions: KeyboardActions? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) OnSurface else Disabled),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions ?: KeyboardActions(onDone = { focusManager.clearFocus() }),
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        interactionSource = interaction,
        cursorBrush = SolidColor(Accent),
        decorationBox = { inner ->
            TextFieldBox(
                label, value.text.isEmpty(), placeholder, supporting, error, singleLine, enabled, focused,
                leading, trailing, inner
            )
        }
    )
}

/**
 * 入力欄の箱。ラベルや補足も入力欄の一部として組む（ラベルを押しても入力でき、読み上げでも一緒に読まれる）。
 */
@Composable
private fun TextFieldBox(
    label: String,
    empty: Boolean,
    placeholder: String,
    supporting: String?,
    error: String?,
    singleLine: Boolean,
    enabled: Boolean,
    focused: Boolean,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    inner: @Composable () -> Unit
) {
    Column {
        FieldLabel(label, error = error != null, enabled = enabled)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = Dimens.field)
                .fieldBorder(focused, error != null, enabled)
                .padding(horizontal = FieldPaddingHorizontal, vertical = FieldPaddingVertical),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(Space.sm))
            }
            Box(Modifier.weight(1f)) {
                if (empty && placeholder.isNotEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyLarge,
                        color = OnSurfaceMuted,
                        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                inner()
            }
            if (trailing != null) {
                Spacer(Modifier.width(Space.sm))
                trailing()
            }
        }
        FieldSupport(supporting, error)
    }
}

/**
 * 検索の入力欄。虫めがねの印と、入力があるときだけ出る「消す」ボタンが付く。
 * キーボードの確定キーは「検索」になり、押すとキーボードが閉じる（[onSearch] があればそれも呼ぶ）。
 */
@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "検索",
    onSearch: (() -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = OnSurface),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            onSearch?.invoke()
            focusManager.clearFocus()
        }),
        singleLine = true,
        interactionSource = interaction,
        cursorBrush = SolidColor(Accent),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .defaultMinSize(minHeight = Dimens.field)
                    .clip(Pill)
                    .background(Surface3)
                    .then(if (focused) Modifier.border(2.dp, Accent, Pill) else Modifier)
                    .padding(start = FieldPaddingHorizontal),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    tint = OnSurfaceVariant,
                    modifier = Modifier.size(Dimens.iconSmall)
                )
                Spacer(Modifier.width(Space.sm))
                Box(
                    Modifier
                        .weight(1f)
                        .padding(vertical = FieldPaddingVertical)
                ) {
                    if (query.isEmpty()) {
                        // 段3の上なので、注記用の薄い色ではなく補助の文の色を使う（薄い方は 4.5 に届かない）。
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(Dimens.touchMin)
                            .clip(Pill)
                            .clickable(role = Role.Button) { onQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "入力を消す",
                            tint = OnSurfaceVariant,
                            modifier = Modifier.size(Dimens.iconSmall)
                        )
                    }
                } else {
                    Spacer(Modifier.width(FieldPaddingHorizontal))
                }
            }
        }
    )
}

// ---------------------------------------------------------------------------
// 選ぶ入力欄
// ---------------------------------------------------------------------------

/**
 * 「選ぶ」入力欄の見た目。押すと [onClick]（メニューやシートを開くのは呼ぶ側）。
 *
 * 値が長いときは「…」で省略し、右の矢印は必ず見える。[valueText] が null なら [placeholder] を薄く出す。
 * 開いている間は [expanded] を true にすると矢印が上を向く。
 * 選択肢が6つまでならメニュー（[Dropdown]）、それより多ければシートの一覧を開くのに使う。
 */
@Composable
fun SelectField(
    label: String,
    valueText: String?,
    modifier: Modifier = Modifier,
    placeholder: String = "未選択",
    enabled: Boolean = true,
    expanded: Boolean = false,
    supporting: String? = null,
    error: String? = null,
    onClick: () -> Unit
) = SelectFieldLayout(label, valueText, modifier, placeholder, enabled, expanded, supporting, error, onClick) {}

/**
 * [SelectField] の実体。[menu] は箱と同じ位置に組まれるので、ここに DropdownMenu を置くと箱の真下に開く。
 */
@Composable
private fun SelectFieldLayout(
    label: String,
    valueText: String?,
    modifier: Modifier,
    placeholder: String,
    enabled: Boolean,
    expanded: Boolean,
    supporting: String?,
    error: String?,
    onClick: () -> Unit,
    onBoxWidth: (Int) -> Unit = {},
    menu: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(Motion.Fast), label = "chevron")
    // ラベルも含めた全体を1つの押す先にする（読み上げは「ラベル、値、ドロップダウン」）。波紋は箱の中だけに出す。
    Column(
        modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.DropdownList,
            onClick = onClick
        )
    ) {
        FieldLabel(label, error = error != null, enabled = enabled)
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { onBoxWidth(it.width) }
                    .defaultMinSize(minHeight = Dimens.field)
                    .clip(MaterialTheme.shapes.small)
                    .fieldBorder(focused = expanded, error = error != null, enabled = enabled)
                    .indication(interaction, LocalIndication.current)
                    // 横の余白は入力欄より少し詰める。属性と種族を1行に並べるような狭い欄で、
                    // 値の文字に使える幅を少しでも残すため。
                    .padding(start = Space.md, end = Space.sm, top = FieldPaddingVertical, bottom = FieldPaddingVertical),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = valueText ?: placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = when {
                        !enabled -> Disabled
                        valueText == null -> OnSurfaceMuted
                        else -> OnSurface
                    },
                    // 幅の狭い欄（属性と種族を横に並べた行など）でも中身が読めるよう、2行までは折り返す。
                    // それでも入らないときだけ省略する。
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(Space.xxs))
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (enabled) OnSurfaceVariant else Disabled,
                    modifier = Modifier
                        .size(Dimens.iconSmall)
                        .graphicsLayer { rotationZ = turn }
                )
            }
            menu()
        }
        FieldSupport(supporting, error)
    }
}

/** メニューの1行の高さの目安（開いたときに今の項目まで送るのに使う）。 */
private val MenuRowHeight: Dp = 48.dp

/** メニューの高さの上限。これより長い一覧は中で送る（画面いっぱいのメニューにしない）。 */
private val MenuMaxHeight: Dp = 420.dp

/** メニューの縁。地（Surface1 のカードや Surface2 のダイアログ）と面の色が近くても境目が分かるようにする。 */
private val MenuBorder = BorderStroke(1.dp, OutlineVariant)

/**
 * 従来のドロップダウン。効果エディタの「主語」「述語」などを選択肢から選ばせるのに使う。
 *
 * 見た目は [SelectField]。メニューは箱の真下に箱と同じ幅で開き、今の項目に印が付き、長い一覧は
 * 今の項目が見える位置まで送って開く。
 */
@Composable
fun <T> Dropdown(
    label: String,
    items: List<T>,
    selected: T?,
    itemLabel: (T) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "未選択",
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var boxWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    SelectFieldLayout(
        label = label,
        valueText = selected?.let(itemLabel),
        modifier = modifier,
        placeholder = placeholder,
        enabled = true,
        expanded = expanded,
        supporting = null,
        error = null,
        onClick = { expanded = true },
        onBoxWidth = { boxWidth = it }
    ) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            scrollState = scroll,
            shape = MaterialTheme.shapes.small,
            containerColor = Surface2,
            border = MenuBorder,
            modifier = Modifier
                .widthIn(min = with(density) { boxWidth.toDp() })
                .heightIn(max = MenuMaxHeight)
        ) {
            ScrollToSelected(expanded, items.indexOf(selected), scroll)
            if (items.isEmpty()) {
                AppMenuItem("項目がありません", enabled = false) { expanded = false }
            }
            items.forEach { item ->
                AppMenuItem(itemLabel(item), selected = item == selected) {
                    onSelect(item)
                    expanded = false
                }
            }
        }
    }
}

/** メニューを開いたとき、今の項目が上から3行目あたりに来るように送る。 */
@Composable
private fun ScrollToSelected(expanded: Boolean, index: Int, scroll: ScrollState) {
    val rowPx = with(LocalDensity.current) { MenuRowHeight.roundToPx() }
    LaunchedEffect(expanded) {
        if (expanded && index > 3) scroll.scrollTo((index - 2) * rowPx)
    }
}

/**
 * メニューの1行。[selected] なら紫の文字とチェックで今の項目を示す。
 * 取り返しのつかない操作（削除）は [danger] で赤い文字にする。長い文は折り返す（途中で切らない）。
 */
@Composable
fun AppMenuItem(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    icon: ImageVector? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val color = when {
        !enabled -> Disabled
        danger -> DangerText
        selected -> AccentBright
        else -> OnSurface
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MenuRowHeight)
            .background(if (selected) Surface3 else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.lg, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(Dimens.icon))
            Spacer(Modifier.width(Space.md))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = color,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Spacer(Modifier.width(Space.md))
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = AccentBright,
                modifier = Modifier.size(Dimens.iconSmall)
            )
        }
    }
}

/**
 * 「その他」のメニュー（縦に3つの点のボタン）。上のバーや一覧の行で、アイコンに収まらない操作をまとめる。
 * 中身には [AppMenuItem] を並べる。渡される close を呼ぶとメニューが閉じる。
 */
@Composable
fun OverflowMenu(
    modifier: Modifier = Modifier,
    description: String = "その他の操作",
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { expanded = true }) {
            // 色は明示する（Surface の外に置かれると既定の黒になり、暗い地で見えなくなるため）。
            Icon(Icons.Rounded.MoreVert, contentDescription = description, tint = OnSurfaceVariant)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = MaterialTheme.shapes.small,
            containerColor = Surface2,
            border = MenuBorder,
            modifier = Modifier.widthIn(min = 180.dp)
        ) {
            content { expanded = false }
        }
    }
}

// ---------------------------------------------------------------------------
// 数値
// ---------------------------------------------------------------------------

/**
 * − ＋ のボタン。押し続けると連続で進む。
 */
@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onStep: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    // 押し続けて連続で進んだあと、指を離したときの1回分を数えないための印。
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, enabled) {
        if (pressed && enabled) {
            delay(450)
            repeated = true
            while (true) {
                step()
                delay(90)
            }
        } else if (!pressed) {
            repeated = false
        }
    }
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(Dimens.touchMin)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = { if (repeated) repeated = false else step() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) AccentBright else Disabled,
            modifier = Modifier.size(Dimens.iconSmall)
        )
    }
}

/** [step] 刻みで1つ上／下の値。刻みの途中の値（1550 など）は、まず刻みにそろえる（1600 / 1500）。 */
private fun stepUp(value: Int, step: Int): Int = (Math.floorDiv(value, step) + 1) * step

private fun stepDown(value: Int, step: Int): Int =
    if (Math.floorMod(value, step) == 0) value - step else Math.floorDiv(value, step) * step

/**
 * 数値専用の入力欄。入力途中の状態を壊さないよう、表示文字列を自前で保持する。
 *
 * - [step] を 1 以上にすると、左右に − ＋ のボタンが付く（攻撃力・守備力・ライフは 100、枚数は 1）。
 * - [min] / [max] を渡すと、その範囲に収めた値を [onValueChange] に渡す
 *   （打っている途中の表示はそのまま残し、欄を離れたときに収めた値に直す）。
 * - 空のままでは値が変わらないので、「数値を入力」と赤く知らせる。欄を離れると元の値に戻る。
 */
@Composable
fun NumberField(
    label: String,
    value: Int,
    modifier: Modifier = Modifier,
    step: Int = 0,
    min: Int? = null,
    max: Int? = null,
    supporting: String? = null,
    imeAction: ImeAction = ImeAction.Next,
    onValueChange: (Int) -> Unit
) {
    fun clamp(n: Int): Int = n.coerceIn(min ?: Int.MIN_VALUE, max ?: Int.MAX_VALUE)

    var text by remember { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }
    // 外側で値が変わったときだけ表示を追従させる（打っている途中の文字と同じ値なら触らない）。
    LaunchedEffect(value) {
        if (text.toIntOrNull()?.let(::clamp) != value) text = value.toString()
    }
    val invalid = text.toIntOrNull() == null
    val allowNegative = min == null || min < 0
    val focusManager = LocalFocusManager.current

    BasicTextField(
        value = text,
        onValueChange = { raw ->
            val filtered = buildString {
                raw.forEachIndexed { index, c ->
                    if (c.isDigit() || (c == '-' && index == 0 && allowNegative)) append(c)
                }
            }
            text = filtered
            filtered.toIntOrNull()?.let { onValueChange(clamp(it)) }
        },
        modifier = modifier.onFocusChanged { state ->
            // 欄を離れたら、表示を実際の値にそろえる（空や範囲外のまま残さない）。
            if (focused && !state.isFocused) text = value.toString()
            focused = state.isFocused
        },
        textStyle = MaterialTheme.typography.bodyLarge.tabular().copy(
            color = OnSurface,
            textAlign = if (step > 0) TextAlign.Center else TextAlign.Start
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        singleLine = true,
        cursorBrush = SolidColor(Accent),
        decorationBox = { inner ->
            Column {
                FieldLabel(label, error = invalid)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .defaultMinSize(minHeight = Dimens.field)
                        .clip(MaterialTheme.shapes.small)
                        .fieldBorder(focused, invalid, enabled = true),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (step > 0) {
                        StepButton(
                            Icons.Rounded.Remove, "${label}を${step}減らす",
                            enabled = min == null || value > min
                        ) {
                            val next = clamp(stepDown(value, step))
                            text = next.toString()
                            onValueChange(next)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(
                                horizontal = if (step > 0) Space.xs else FieldPaddingHorizontal,
                                vertical = FieldPaddingVertical
                            ),
                        contentAlignment = if (step > 0) Alignment.Center else Alignment.CenterStart
                    ) {
                        inner()
                    }
                    if (step > 0) {
                        StepButton(
                            Icons.Rounded.Add, "${label}を${step}増やす",
                            enabled = max == null || value < max
                        ) {
                            val next = clamp(stepUp(value, step))
                            text = next.toString()
                            onValueChange(next)
                        }
                    }
                }
                FieldSupport(supporting, if (invalid) "数値を入力" else null)
            }
        }
    )
}

/**
 * 小さな範囲の数を − ＋ で選ぶ（レベル 1〜12 など）。キーボードは出ない。
 * [valueText] で表示を変えられる（例: { "★$it" }）。
 */
@Composable
fun Stepper(
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    label: String = "",
    step: Int = 1,
    valueText: (Int) -> String = { it.toString() },
    onValueChange: (Int) -> Unit
) {
    val name = label.ifBlank { "値" }
    Column(modifier) {
        FieldLabel(label)
        Row(
            modifier = Modifier
                .height(IntrinsicSize.Min)
                .defaultMinSize(minHeight = Dimens.field)
                .clip(MaterialTheme.shapes.small)
                .fieldBorder(focused = false, error = false, enabled = true),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StepButton(Icons.Rounded.Remove, "${name}を減らす", enabled = value > range.first) {
                onValueChange((value - step).coerceIn(range.first, range.last))
            }
            Text(
                valueText(value),
                style = MaterialTheme.typography.titleMedium.tabular(),
                color = OnSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .widthIn(min = 64.dp)
                    .padding(horizontal = Space.sm)
                    // 値が変わったら読み上げる。
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            StepButton(Icons.Rounded.Add, "${name}を増やす", enabled = value < range.last) {
                onValueChange((value + step).coerceIn(range.first, range.last))
            }
        }
    }
}
