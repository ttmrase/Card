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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.cardforge.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.ceil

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
    val tick = rememberTick()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimens.touchMin)
            .pressMargin()
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                // 切り替えには軽い振動だけを返す（音は付けない）。
                onValueChange = { tick(); onCheckedChange(it) }
            )
            .padding(horizontal = PressMargin, vertical = 6.dp),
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
    val tick = rememberTick()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimens.touchMin)
            .pressMargin()
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                // 切り替えには軽い振動だけを返す（音は付けない）。先に返すので、「振動」の設定を切る操作にも手応えがある。
                onValueChange = { tick(); onCheckedChange(it) }
            )
            .padding(horizontal = PressMargin, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ToggleTexts(text, supporting, enabled, Modifier.weight(1f))
        Spacer(Modifier.width(Space.md))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** 行全体を押せる部品（チェック・スイッチ）の、押した跡が文字の左右にはみ出す幅。 */
internal val PressMargin: Dp = 8.dp

/**
 * 置く場所の幅はそのままに、中身だけを左右へ [PressMargin] ずつ広げる。
 * 押した跡の端が文字の端とぴったり重なると、切れているように見えるため。文字の位置は、中の余白で元へ戻す。
 */
internal fun Modifier.pressMargin(): Modifier = layout { measurable, constraints ->
    val margin = PressMargin.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = margin * 2))
    layout(placeable.width - margin * 2, placeable.height) { placeable.place(-margin, 0) }
}

@Composable
private fun ToggleTexts(text: String, supporting: String?, enabled: Boolean, modifier: Modifier) {
    Column(modifier) {
        EvenText(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) OnSurface else Disabled
        )
        if (supporting != null) {
            EvenText(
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
    EvenText(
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

/** 入力欄の中の左右の余白。選択欄（SelectField）と同じにして、縦に並んだ欄の値の頭をそろえる。 */
private val FieldPaddingHorizontal: Dp = Space.md
internal val FieldPaddingVertical: Dp = 10.dp

/** 両端が半円の検索欄は、丸みの分だけ余白を広く取る。 */
private val SearchPaddingHorizontal: Dp = 14.dp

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
        // エラーは、文として読まれるだけでなく「入力の誤り」として伝える（読み上げが、欄に来たときに知らせる）。
        modifier = if (error != null) modifier.semantics { error(error) } else modifier,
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
        // エラーは、文として読まれるだけでなく「入力の誤り」として伝える（読み上げが、欄に来たときに知らせる）。
        modifier = if (error != null) modifier.semantics { error(error) } else modifier,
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
        // 欄の名前。入力が入ると案内の文（placeholder）は消えるので、何の欄かは別に名乗らせる。
        modifier = modifier.semantics { contentDescription = placeholder },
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
                    .padding(start = SearchPaddingHorizontal),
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
                    Spacer(Modifier.width(SearchPaddingHorizontal))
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
        modifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.DropdownList,
                onClickLabel = "選ぶ",
                onClick = onClick
            )
            .semantics {
                if (expanded) stateDescription = "開いています"
                if (error != null) error(error)
            }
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
                    // 右の余白は矢印の分だけ詰める。属性と種族を1行に並べるような狭い欄で、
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
    val tick = rememberTick()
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
                    // 選び直したときだけ、軽い手応えを返す。
                    if (item != selected) tick()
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
 *
 * 文字の入力欄（BasicTextField）の飾りの中には置かないこと。入力欄は自分の中で始まった押しっぱなしを
 * 「文字を選ぶ長押し」として受け取り、指が少しでも動くとこのボタンの押下を取り消してしまう
 * （連続で進まず、代わりに欄にカーソルが入ってキーボードが開く）。入力欄の隣に並べる。
 */
@Composable
private fun StepButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier
        .fillMaxHeight()
        .width(Dimens.touchMin),
    onStep: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    // 1回押して1つ進んだときは、軽い振動を返す。押し続けて連続で進む間は返さない（うなりっぱなしになる）。
    val tick = rememberTick()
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
        modifier = modifier
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (repeated) repeated = false
                    else {
                        tick()
                        step()
                    }
                }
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
private fun stepUp(value: Int, step: Int): Long = (Math.floorDiv(value, step) + 1L) * step

private fun stepDown(value: Int, step: Int): Long =
    if (Math.floorMod(value, step) == 0) value.toLong() - step else Math.floorDiv(value, step).toLong() * step

/** 入力欄に入れられる数字の桁数の上限（Int に入る最大の桁数）。これより長くは打てない。 */
private const val NumberMaxDigits = 10

/**
 * 打たれた文字から、数値として使える部分だけを残す: 先頭の「-」（負の数を許す欄だけ）と数字。
 * 全角の数字は半角に直す。数字は [NumberMaxDigits] 桁まで（指が乗ったままでも際限なく伸びない）。
 *
 * マイナスは、ASCII の「-」のほかに、全角の「－」、数学の「−」、日本語入力がマイナスのつもりで出す長音「ー」「ｰ」や、その
 * 変換候補の「―」、ハイフンやダッシュの仲間（[MinusSigns]）も読む。数字より前にあるときだけで、負の数を許す欄だけ。
 * 以前は ASCII の「-」しか読まず、全角で打った「－５００」が「500」になり、攻撃力を下げるつもりの効果が上げる効果として
 * 保存されていた（数字だけ全角を半角に直していたため）。
 *
 * 負の数を許す欄で、数字より前のマイナスの前に、空白とマイナスのほかの文字がある（貼り付けた「攻撃力-500」「(-500)」
 * 「+-500」）なら、符号が読めないので空にする（欄は「数値を入力」になり、値は変わらない）。それまではマイナスを落として
 * 500 にしていた（変化量 -500 が +500 として保存される）。目に見えない書式の文字（左右の向きの印・幅の無い空白・
 * ソフトハイフンなど、Unicode の Cf）は、はじめに取り除く。
 *
 * 小数点（「.」「．」）のあとに数字が続く、または数字の間に「e」「E」（指数。「1e+9」のような符号付きも）がある文字
 * （貼り付けた「1.5」「1e9」「1E+09」）は、整数として読めないので空にする。以前は記号だけを落として数字をつなげ、
 * 「1.5」を 15、「1e9」を 19、「1E+09」を 109 にしていた。数字の後ろの「.」（打っている途中）や、桁区切りの「,」は、
 * これまでどおり落とす。「100」に「.」を打ち足した「1.00」も空になる（貼り付けた 1.00 と見分けられないので、100 にも
 * 1 にもしない）。
 */
internal fun filterNumber(raw: String, allowNegative: Boolean): String {
    val text = raw.filterNot { Character.getType(it) == Character.FORMAT.toInt() }
    if (looksDecimalOrExponent(text)) return ""
    var minus = false
    // 数字より前に、空白とマイナスのほかの文字があったか。
    var prefix = false
    val digits = StringBuilder()
    for (c in text) {
        when {
            c.isDigit() -> if (digits.length < NumberMaxDigits) digits.append('0' + Character.digit(c, 10))
            // 数字のあとの文字は落とす（桁区切りの「,」、打っている途中の「.」、「5-3」の「-」）。
            digits.isNotEmpty() -> Unit
            // 先頭の空白は飛ばす（貼り付けた「 -500」の符号を落とさない）。
            c.isWhitespace() -> Unit
            c in MinusSigns -> {
                // ほかの文字のあとのマイナスは、マイナスとして読むことも、落として正の数にすることもできない。
                if (prefix && allowNegative) return ""
                minus = true
            }
            else -> prefix = true
        }
    }
    return (if (minus && allowNegative) "-" else "") + digits
}

/**
 * [typed] が、[shown]（いま欄に出ている数字）に小数点（「.」「．」）を1つ打ち足しただけのものか。
 *
 * 数字の途中に点を打つと（「100」→「1.00」）、[filterNumber] には貼り付けた「1.00」と見分けがつかず、欄を空にする。
 * 空になった欄で次の数字を打つと、それまでの値が置き換わってしまう（100 に 5 を足したつもりが 5 になる）。
 * 整数の欄で点のキーに触れただけなので、欄はそのままにする。貼り付けた小数（「1.5」）は、打ち足しではないので
 * これまでどおり空になる。
 */
internal fun isOneDotTypedInto(shown: String, typed: String): Boolean {
    if (shown.isEmpty() || typed.length != shown.length + 1) return false
    val at = typed.indices.firstOrNull { it >= shown.length || typed[it] != shown[it] } ?: return false
    return (typed[at] == '.' || typed[at] == '．') && typed.removeRange(at, at + 1) == shown
}

/**
 * マイナスとして読む文字。ASCII「-」、全角「－」(U+FF0D)、数学の「−」(U+2212)、長音「ー」(U+30FC)・半角の長音「ｰ」(U+FF70)、
 * ハイフン「‐」(U+2010)・「‑」(U+2011)、ダッシュ「‒」(U+2012)・「–」(U+2013)・「―」(U+2015。「ー」の変換候補)、
 * 小さいハイフンマイナス「﹣」(U+FE63)・小さいダッシュ「﹘」(U+FE58)、修飾のマイナス「˗」(U+02D7)、上付き・下付きの
 * マイナス「⁻」(U+207B)・「₋」(U+208B)、絵文字のマイナス「➖」(U+2796)。長い横棒「—」(U+2014)・波線・プラスは読まない。
 */
private const val MinusSigns = "-－−ーｰ‐‑‒–―﹣﹘˗⁻₋➖"

/** 符号付きの指数の符号として読む文字（「1e+9」「2e-3」）。 */
private const val ExponentSigns = "+＋$MinusSigns"

/** 小数点の後に数字が続くか、数字と数字の間に指数の「e」（符号が付いてもよい）がある（整数ではない数を貼り付けた）。 */
private fun looksDecimalOrExponent(raw: String): Boolean {
    for (i in raw.indices) {
        val c = raw[i]
        val next = raw.getOrNull(i + 1)
        if ((c == '.' || c == '．') && next != null && next.isDigit()) return true
        if (c in "eEｅＥ" && raw.getOrNull(i - 1)?.isDigit() == true) {
            val afterSign = if (next != null && next in ExponentSigns) raw.getOrNull(i + 2) else next
            if (afterSign != null && afterSign.isDigit()) return true
        }
    }
    return false
}

/**
 * − ＋ 付きの欄で、数字のために空けておく幅を測る見本の文字列。
 * いまの文字数と、[max] の桁数（無ければ5桁）の多いほうだけ「0」を並べる。攻撃力と守備力のように
 * 同じ幅の欄を並べたとき、片方だけ桁が多くても同じ並べ方・同じ大きさになるようにするため。
 */
private fun numberSample(text: String, max: Int?): String =
    "0".repeat(maxOf(text.length, max?.toString()?.length ?: 5))

/** − ＋ 付きの欄で、数字をこの倍率（16sp → 13sp）まで縮めれば横に並ぶなら、縮めて1段に収める。 */
private const val NumberInlineMinScale = 13f / 16f

/**
 * 数値専用の入力欄。入力途中の状態を壊さないよう、表示文字列を自前で保持する。
 *
 * - [step] を 1 以上にすると、左右に − ＋ のボタンが付く（攻撃力・守備力・ライフは 100、枚数は 1）。
 *   押し続けると連続で進む。幅が狭くて数字が入りきらないときは、数字を少し縮め、それでも入らなければ
 *   数字を上の段・ボタンを下の段に分ける（数字は決して欠けさせない）。
 * - [min] / [max] を渡すと、その範囲に収めた値を [onValueChange] に渡す
 *   （打っている途中の表示はそのまま残し、欄を離れたときに収めた値に直す）。
 *   Int に入らないほど長い数字も「大きすぎる数」として同じように扱う。
 * - 空のままでは値が変わらないので、「数値を入力」と赤く知らせる。欄を離れると元の値に戻る。
 * - キーボードの確定キーは「完了」で、押すとキーボードが閉じる。続けて次の欄へ進ませたいときは
 *   [imeAction] に ImeAction.Next を渡す（進む先の欄が無ければ、そのときもキーボードを閉じる）。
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
    imeAction: ImeAction = ImeAction.Done,
    onValueChange: (Int) -> Unit
) {
    val low = (min ?: Int.MIN_VALUE).toLong()
    val high = (max ?: Int.MAX_VALUE).toLong()
    fun clamp(n: Long): Int = n.coerceIn(low, high).toInt()

    var text by remember { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }
    // 外側で値が変わったときだけ表示を追従させる（打っている途中の文字と同じ値なら触らない）。
    LaunchedEffect(value) {
        if (text.toLongOrNull()?.let(::clamp) != value) text = value.toString()
    }
    // 桁数を絞ってあるので、数字が1つでもあれば必ず数として読める。読めないのは空と「-」だけ。
    val invalid = text.toLongOrNull() == null
    val allowNegative = min == null || min < 0
    val steppers = step > 0
    val focusManager = LocalFocusManager.current

    val style = MaterialTheme.typography.bodyLarge.tabular().copy(
        color = OnSurface,
        // 中央寄せにするのは − ＋ 付きのときだけ。そのときは、下の並べ方が「数字が必ず入る幅」を欄に渡す
        // （入りきらない1行の欄を中央寄せにすると、数字が見える範囲の外へずれて消える）。
        textAlign = if (steppers) TextAlign.Center else TextAlign.Start
    )
    val innerPadding = if (steppers) Space.xs else FieldPaddingHorizontal
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // 数字を欠けずに出すのに要る欄の幅（左右の余白と、カーソルぶんのゆとりを含む）。
    val neededWidthPx = if (!steppers) 0 else remember(text, max, style, density, measurer) {
        val widest = maxOf(
            measurer.measure(numberSample(text, max), style, softWrap = false, maxLines = 1).size.width,
            measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
        )
        with(density) { widest + (innerPadding * 2 + NumberCursorRoom).roundToPx() }
    }
    val policy = remember(steppers, neededWidthPx) { NumberBoxPolicy(steppers, neededWidthPx) }

    Column(modifier) {
        // 見えるラベルは箱の外（上）に置く。読み上げでは、下の入力欄がラベルも一緒に名乗る。
        Box(Modifier.clearAndSetSemantics { }) { FieldLabel(label, error = invalid) }
        Layout(
            content = {
                BasicTextField(
                    value = text,
                    onValueChange = { raw ->
                        // 数字の途中に点を1つ打ち足しただけなら、その点は無かったことにする（下の説明を参照）。
                        val typed = if (isOneDotTypedInto(text, raw)) text else raw
                        val filtered = filterNumber(typed, allowNegative)
                        text = filtered
                        filtered.toLongOrNull()?.let { onValueChange(clamp(it)) }
                    },
                    modifier = Modifier
                        .onFocusChanged { state ->
                            // 欄を離れたら、表示を実際の値にそろえる（空や範囲外のまま残さない）。
                            if (focused && !state.isFocused) text = value.toString()
                            focused = state.isFocused
                        }
                        .semantics {
                            // 入力欄の名前。ラベルを飾りの中に置いていたときと同じく、欄と一緒に読まれる。
                            if (label.isNotBlank()) this.text = AnnotatedString(label)
                            if (invalid) error(NumberEmptyMessage)
                        },
                    textStyle = style,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
                    keyboardActions = KeyboardActions(
                        onDone = { focusManager.clearFocus() },
                        onNext = {
                            // 進む先の欄が無いと、「次へ」を押しても何も起きず、キーボードが出たままになる。
                            // 動かしてもまだこの欄にいるなら、キーボードを閉じる。
                            if (!focusManager.moveFocus(FocusDirection.Next) || focused) focusManager.clearFocus()
                        }
                    ),
                    singleLine = true,
                    cursorBrush = SolidColor(Accent),
                    decorationBox = { inner ->
                        Box(
                            Modifier.padding(horizontal = innerPadding, vertical = FieldPaddingVertical),
                            contentAlignment = if (steppers) Alignment.Center else Alignment.CenterStart
                        ) { inner() }
                    }
                )
                if (steppers) {
                    // − ＋ は入力欄の「隣」に置く（中に置くと、押しっぱなしを入力欄に取られる。StepButton の説明を参照）。
                    StepButton(
                        Icons.Rounded.Remove, "${label}を${step}減らす",
                        enabled = min == null || value > min, modifier = Modifier
                    ) {
                        val next = clamp(stepDown(value, step))
                        text = next.toString()
                        onValueChange(next)
                    }
                    StepButton(
                        Icons.Rounded.Add, "${label}を${step}増やす",
                        enabled = max == null || value < max, modifier = Modifier
                    ) {
                        val next = clamp(stepUp(value, step))
                        text = next.toString()
                        onValueChange(next)
                    }
                    // 2段に分けたときの、数字の段とボタンの段の境目。
                    Box(Modifier.background(OutlineVariant))
                }
            },
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .fieldBorder(focused, invalid, enabled = true),
            measurePolicy = policy
        )
        FieldSupport(supporting, if (invalid) NumberEmptyMessage else null)
    }
}

private const val NumberEmptyMessage = "数値を入力"

/** 数字の右に、カーソルのために空けておく幅。 */
private val NumberCursorRoom: Dp = 3.dp

/**
 * [NumberField] の箱の中の並べ方。子は順に: 入力欄、（− ＋ 付きなら）−、＋、段の境目の線。
 *
 * − ＋ 付きのとき:
 * - ふつうは1段（− 数字 ＋）。数字が入りきらなければ、[NumberInlineMinScale] まで全体を縮めて収める。
 * - それでも入らない幅なら2段にする（上に数字、下に − と ＋ を半分ずつ）。
 * どちらの場合も、入力欄には「数字が必ず入る幅」を渡してから、見える幅に合わせて縮めて置く。
 * 欄の中で数字が入りきらない状態を作らないので、中央寄せの数字が欠けたり消えたりしない。
 */
private class NumberBoxPolicy(private val steppers: Boolean, private val neededWidthPx: Int) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val minHeight = Dimens.field.roundToPx()
        val field = measurables[0]
        if (!steppers) {
            // 幅いっぱいの、左寄せの欄。長すぎる数字は欄の中で横に送られる。
            val placeable = field.measure(
                Constraints(
                    minWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth,
                    maxWidth = constraints.maxWidth,
                    minHeight = minHeight
                )
            )
            return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        }

        val button = Dimens.touchMin.roundToPx()
        val need = neededWidthPx.coerceAtLeast(1)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth
        else (button * 2 + need).coerceAtLeast(constraints.minWidth)
        val inlineRoom = width - button * 2
        val stacked = inlineRoom < need * NumberInlineMinScale
        // 数字に使える見た目の幅。1段なら − と ＋ の間、2段なら箱の幅いっぱい。
        val room = (if (stacked) width else inlineRoom).coerceAtLeast(1)
        val scale = minOf(1f, room.toFloat() / need)
        // 縮めて置くぶん、欄そのものは広く（高く）測る。見た目では room × 段の高さ にちょうど収まる。
        val fieldWidth = maxOf(need, ceil(room / scale).toInt())
        val fieldPlaceable = field.measure(
            Constraints(minWidth = fieldWidth, maxWidth = fieldWidth, minHeight = ceil(minHeight / scale).toInt())
        )
        val valueHeight = maxOf(minHeight, ceil(fieldPlaceable.height * scale).toInt())
        val minus: Placeable
        val plus: Placeable
        val divider: Placeable
        val height: Int
        if (stacked) {
            val line = Dimens.hairline.roundToPx()
            divider = measurables[3].measure(Constraints.fixed(width, line))
            minus = measurables[1].measure(Constraints.fixed(width / 2, button))
            plus = measurables[2].measure(Constraints.fixed(width - width / 2, button))
            height = valueHeight + line + button
        } else {
            divider = measurables[3].measure(Constraints.fixed(0, 0))
            minus = measurables[1].measure(Constraints.fixed(button, valueHeight))
            plus = measurables[2].measure(Constraints.fixed(button, valueHeight))
            height = valueHeight
        }
        return layout(width, height) {
            val roomLeft = if (stacked) 0 else button
            // 欄の中心を、数字に使える範囲の中心に合わせる（縮めるときは中心を軸に縮む）。
            val x = roomLeft + (room - fieldPlaceable.width) / 2
            val y = (valueHeight - fieldPlaceable.height) / 2
            if (scale == 1f) {
                fieldPlaceable.placeRelative(x, y)
            } else {
                fieldPlaceable.placeRelativeWithLayer(x, y) {
                    scaleX = scale
                    scaleY = scale
                }
            }
            if (stacked) {
                divider.placeRelative(0, valueHeight)
                minus.placeRelative(0, valueHeight + divider.height)
                plus.placeRelative(width / 2, valueHeight + divider.height)
            } else {
                minus.placeRelative(0, 0)
                plus.placeRelative(width - button, 0)
            }
        }
    }
}

/**
 * 小さな範囲の数を − ＋ で選ぶ（レベル 1〜12 など）。キーボードは出ない。
 * [valueText] で表示を変えられる（例: { "★$it" }）。
 * [compact] を true にすると、数字の欄を文字の幅まで詰める（一覧の行の右に置く枚数の ± など、横幅を取れない所で使う。
 * − と ＋ の押せる幅 48dp は変わらない）。
 */
@Composable
fun Stepper(
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    label: String = "",
    step: Int = 1,
    valueText: (Int) -> String = { it.toString() },
    compact: Boolean = false,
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
                    .widthIn(min = if (compact) 28.dp else 64.dp)
                    .padding(horizontal = if (compact) Space.xxs else Space.sm)
                    // 値が変わったら読み上げる。
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            StepButton(Icons.Rounded.Add, "${name}を増やす", enabled = value < range.last) {
                onValueChange((value + step).coerceIn(range.first, range.last))
            }
        }
    }
}
