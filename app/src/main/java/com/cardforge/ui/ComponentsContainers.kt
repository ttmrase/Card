package com.cardforge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cardforge.audio.Sfx
import com.cardforge.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ===========================================================================
// 重ねて出す入れ物（ダイアログ・シート・全画面）
//
// 使い分け:
//   AppDialog        … はい／いいえの確認や、入力欄1つまで。本文は3行くらいまで。
//                      （削除の確認、保存せずに戻る確認、名前の入力）
//   AppSheet         … 後ろの画面を見ながら、選ぶ・確かめる。
//                      （カードの詳細、デッキや属性を選ぶ一覧、書き出すカードの選択、墓地の中身、ログ）
//                      一覧から1つ選ぶだけなら PickerSheet がそのまま使える。
//   FullScreenDialog … 入力欄がいくつもある編集。
//                      （効果の文・条件・コストの編集）
//   メニュー（OverflowMenu / Dropdown）… 押した場所のそばで、6個までの短い選択肢。
//
// どれも「戻る」ボタンで閉じる（＝やめる）。入力の途中で外側を触っても消えないようにするには、
// AppDialog / AppSheet に dismissOnOutsideTap = false を渡す（FullScreenDialog は外側が無い）。
// デュエル中の「行動を選ぶ」「対象を選ぶ」は、盤面を隠さないよう画面の中のパネルで出す（ここの部品は使わない）。
// ===========================================================================

// ---------------------------------------------------------------------------
// ダイアログ
// ---------------------------------------------------------------------------

/** ダイアログの高さの上限（画面に対する割合）。 */
private const val DialogMaxHeightFraction = 0.9f

/**
 * 小さなダイアログ。段2の色に細い縁、角は 20dp。
 *
 * - [confirmLabel] を渡すと、右下に塗りのボタンが出る（[danger] なら赤）。押すと [onConfirm]。
 *   閉じるのは呼ぶ側の仕事（[onConfirm] の中で状態を戻す）。
 * - [dismissLabel] は文字だけのボタン。押すと [onDismiss]。null なら出さない。
 *   確認するだけのダイアログは confirmLabel を渡さず dismissLabel = "閉じる" にする。
 * - ボタンが1行に並ばないとき（長いラベル・大きな文字）は、決定を上にして縦に積む。
 * - [buttons] を渡すと、既定のボタンの代わりにその中身を縦に積む（3択など）。
 * - [dismissOnOutsideTap] が false なら、外側を触っても閉じない。入力のあるダイアログで、
 *   入力が消えてしまうときに使う。「戻る」ボタンではどちらでも [onDismiss] が呼ばれる。
 * - 本文が長くて入りきらないときは、本文だけが送れる（ボタンは常に見える）。
 * - [title] が空なら題の行を出さない。中身が自分で名乗るとき（カードの詳細は札に名前がある）だけ使う。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    confirmLabel: String? = null,
    onConfirm: () -> Unit = {},
    confirmEnabled: Boolean = true,
    danger: Boolean = false,
    dismissLabel: String? = "キャンセル",
    dismissOnOutsideTap: Boolean = true,
    buttons: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    BasicAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = dismissOnOutsideTap
        )
    ) {
        Surface(
            // 画面の端まで届かせない（上下に後ろの画面が少し見えるように）。
            modifier = Modifier.maxHeightFraction(DialogMaxHeightFraction),
            shape = MaterialTheme.shapes.large,
            color = Surface2,
            contentColor = OnSurface,
            border = BorderStroke(Dimens.hairline, OutlineVariant)
        ) {
            val scroll = rememberScrollState()
            Column(Modifier.padding(start = Space.xl, end = Space.xl, top = Space.xl, bottom = Space.lg)) {
                // 題が空なら、題の行ごと出さない（中身が自分で名乗る場合。カードの詳細など）。
                if (title.isNotEmpty()) {
                    EvenText(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        color = OnSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                // 本文。入りきらないときはここだけ送る。
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .padding(top = if (title.isNotEmpty()) Space.md else 0.dp)
                        .scrollEdgeFade(scroll, Surface2)
                        .verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(Space.md)
                ) {
                    CompositionLocalProvider(LocalContentColor provides OnSurfaceVariant) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) { content() }
                    }
                }
                Spacer(Modifier.height(Space.lg))
                if (buttons != null) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                        content = buttons
                    )
                } else {
                    DialogButtons {
                        if (dismissLabel != null) TextAction(dismissLabel, onClick = onDismiss)
                        if (confirmLabel != null) {
                            // ダイアログの中では主ボタンも 48dp にそろえる（52dp は画面の下のバー用）。
                            val size = Modifier.heightIn(min = Dimens.button)
                            if (danger) DangerButton(confirmLabel, size, enabled = confirmEnabled, onClick = onConfirm)
                            else PrimaryButton(confirmLabel, size, enabled = confirmEnabled, onClick = onConfirm)
                        }
                    }
                }
            }
        }
    }
}

/**
 * ダイアログの下のボタンの並べ方。
 *
 * 1行に収まるなら右寄せで横に並べる（左が「やめる」、右が「決定」）。
 * 収まらないときは、ラベルを途中で折らずに縦に積む（決定が上、やめるが下。どちらも幅いっぱい）。
 */
@Composable
private fun DialogButtons(content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = Space.sm.roundToPx()
        val maxWidth = constraints.maxWidth
        val natural = measurables.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } +
            gap * (measurables.size - 1).coerceAtLeast(0)
        if (natural <= maxWidth) {
            val placeables = measurables.map { it.measure(Constraints(maxWidth = maxWidth)) }
            val height = placeables.maxOfOrNull { it.height } ?: 0
            layout(maxWidth, height) {
                var x = maxWidth
                for (i in placeables.indices.reversed()) {
                    val p = placeables[i]
                    x -= p.width
                    p.placeRelative(x, (height - p.height) / 2)
                    x -= gap
                }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(maxWidth)) }
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1).coerceAtLeast(0)
            layout(maxWidth, height) {
                var y = 0
                for (i in placeables.indices.reversed()) {
                    placeables[i].placeRelative(0, y)
                    y += placeables[i].height + gap
                }
            }
        }
    }
}

/**
 * 「本当に実行しますか」の確認。取り返しのつかない操作（削除・終了）を想定して、決定は赤いボタンになる。
 * 取り返しのつく確認に使うときは [danger] を false にする（紫のボタンになる）。
 *
 * 押した手応えは、ここで返す（呼ぶ側は鳴らさなくてよい）:
 * - 決定 … [confirmSound] の音と振動（[danger] ならはっきり、そうでなければ軽く）。
 *   削除の確認では confirmSound = Sfx.DELETE を渡す。決定のあと呼ぶ側が自分で結果の音（保存できた・できなかった）を
 *   鳴らすときは null を渡す（2つの音が重ならないように）。
 * - やめる（キャンセルのボタン・外側を触る・「戻る」）… 取り消しの音。
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "OK",
    danger: Boolean = true,
    confirmSound: Sfx? = Sfx.UI_CONFIRM,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val feedback = LocalFeedback.current
    AppDialog(
        title = title,
        onDismiss = {
            feedback.sound(Sfx.UI_CANCEL)
            onDismiss()
        },
        confirmLabel = confirmLabel,
        onConfirm = {
            if (confirmSound != null) feedback.sound(confirmSound)
            feedback.haptic(if (danger) Haptic.HEAVY else Haptic.TAP)
            onConfirm()
        },
        danger = danger
    ) {
        EvenText(message)
    }
}

/**
 * 保存していない変更があるまま画面を離れようとしたときの確認。
 *
 * 選択肢は強い順に3つを縦に並べる: 保存して戻る（塗り）／編集を続ける（縁）／保存せずに戻る（赤い文字）。
 * 縦に積むので、文字が大きくても折れ方がそろう。
 * 外側を触る・「戻る」ボタンは「編集を続ける」と同じ扱い（何も失わない）。
 *
 * そのままでは保存できないとき（名前が空など）は [saveEnabled] を false にし、
 * [saveBlockedReason] にその理由を書く（ボタンの上に案内として出る）。
 */
@Composable
fun UnsavedChangesDialog(
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    title: String = "保存していない変更があります",
    message: String = "このまま戻ると、変更は保存されません。",
    saveLabel: String = "保存して戻る",
    saveEnabled: Boolean = true,
    saveBlockedReason: String? = null,
    keepLabel: String = "編集を続ける",
    discardLabel: String = "保存せずに戻る"
) {
    AppDialog(
        title = title,
        onDismiss = onKeepEditing,
        buttons = {
            val wide = Modifier.fillMaxWidth()
            PrimaryButton(saveLabel, wide.heightIn(min = Dimens.button), enabled = saveEnabled, onClick = onSave)
            OutlineButton(keepLabel, wide, onClick = onKeepEditing)
            DangerTextAction(discardLabel, wide, onClick = onDiscard)
        }
    ) {
        EvenText(message)
        if (!saveEnabled && saveBlockedReason != null) {
            InfoBanner(saveBlockedReason, tone = BannerTone.Notice)
        }
    }
}

/**
 * 名前を1つ入力するダイアログ（追加・名前の変更）。
 *
 * - 開くとすぐ入力でき（キーボードが出る）、いまの名前は全部選ばれている（そのまま打てば置き換わる）。
 * - キーボードの「完了」でも保存できる。
 * - [existingNames] を渡すと、同じ名前がすでにあるときに欄の下へその旨を出し、保存できなくする
 *   （名前を変えていないとき＝自分自身は数えない）。
 * - [validate] を渡すと、打った名前を確かめる。付けられない名前なら理由の文を返す（欄の下に赤く出て、保存できなくなる）。
 *   付けてよければ null。全角と半角・大文字と小文字だけが違う名前のように、[existingNames] では見つけられない
 *   重なりを、保存する側と同じ決まりで先に知らせるのに使う（`{ master.checkName(kind, it, renaming = entry?.id) }`）。
 *   空のままの欄には理由を出さない（保存のボタンが押せないだけ）。
 * - 入力を始めたあとは、外側を触っても閉じない（打った文字を失わないように）。
 *
 * [onConfirm] には前後の空白を除いた名前が渡る。
 */
@Composable
fun NameInputDialog(
    title: String,
    initial: String,
    label: String = "名前",
    existingNames: Collection<String> = emptyList(),
    confirmLabel: String = "保存",
    validate: ((String) -> String?)? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val name = field.text.trim()
    val duplicate = name.isNotEmpty() && name != initial.trim() && existingNames.any { it.trim() == name }
    val problem = when {
        duplicate -> "同じ名前がすでにあります"
        name.isEmpty() -> null
        else -> validate?.invoke(field.text)
    }
    val canSave = name.isNotEmpty() && problem == null
    val submit = { if (canSave) onConfirm(name) }
    val focus = remember { FocusRequester() }
    AppDialog(
        title = title,
        onDismiss = onDismiss,
        confirmLabel = confirmLabel,
        onConfirm = submit,
        confirmEnabled = canSave,
        dismissOnOutsideTap = field.text == initial
    ) {
        AppTextField(
            value = field,
            onValueChange = { field = it },
            label = label,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus),
            error = problem,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() })
        )
        LaunchedEffect(Unit) {
            // ダイアログの窓が前に出てから求める（出る前に求めると、キーボードが開かない端末がある）。
            delay(100)
            focus.requestFocus()
        }
    }
}

// ---------------------------------------------------------------------------
// 下から出るシート
// ---------------------------------------------------------------------------

/** シートの高さの上限（画面に対する割合）。上に後ろの画面が少し見えるようにする。 */
private const val SheetMaxHeightFraction = 0.9f

/**
 * 下から出るシート。段1の色、上の角は 28dp、高さは中身に合わせて画面の 90% まで。
 *
 * - [title] [subtitle] は上に固定される見出し。無ければ中身だけになる。
 * - [content] は見出しの下で送れる（[scrollable] が true のとき）。自前の LazyColumn を置くときは
 *   scrollable = false にして、その LazyColumn に Modifier.weight(1f, fill = false) を付ける。
 *   左右と下の余白は [contentPadding]、要素同士の間は [contentSpacing]
 *   （行を端まで広げて詰めたい一覧では PaddingValues(0.dp) と 0.dp を渡す）。
 * - [bottomAction] は下に固定されるボタンの行（[PrimaryButton] を1つ、必要なら [OutlineButton] をもう1つ。
 *   幅いっぱいに広げるには Modifier.weight(1f)）。
 * - [content] と [bottomAction] に渡される close を呼ぶと、シートが下へ下がってから [onDismiss] が呼ばれる
 *   （項目を選んだあとに閉じる、など。呼ぶ側で状態を消すだけだと、動きなしで消える）。
 * - 閉じ方: 下へ引く・外側を触る・「戻る」ボタン。どれも [onDismiss] が呼ばれる。
 *   [dismissOnOutsideTap] を false にすると、引く・外側を触るでは閉じなくなり、代わりに右上に ✕ が出る
 *   （選んだ内容や入力が消えてしまうシートで使う）。「戻る」ボタンと ✕ では閉じる。
 *
 * デュエル中の「行動を選ぶ」「対象を選ぶ」には使わない（盤面が隠れるため）。デュエルで使うのは
 * 墓地などの中身を見るときとログだけ。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    dismissOnOutsideTap: Boolean = true,
    scrollable: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.lg),
    contentSpacing: Dp = Space.md,
    bottomAction: (@Composable RowScope.(close: () -> Unit) -> Unit)? = null,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit
) {
    val locked by rememberUpdatedState(!dismissOnOutsideTap)
    var closing by remember { mutableStateOf(false) }
    // 「隠す」への変化を断ると、引いても外側を触っても閉じなくなる。close() で閉じるときだけ通す。
    // （このラムダはシートの状態を作り直す鍵になっているので、作り直さないよう remember しておく。）
    val confirmChange = remember { { value: SheetValue -> value != SheetValue.Hidden || !locked || closing } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = confirmChange)
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = remember {
        {
            if (!closing) {
                closing = true
                scope.launch {
                    try {
                        sheetState.hide()
                        currentOnDismiss()
                    } finally {
                        closing = false
                    }
                }
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = sheetState,
        shape = SheetShape,
        containerColor = Surface1,
        contentColor = OnSurface,
        tonalElevation = 0.dp,
        scrimColor = Scrim,
        // 引いて閉じられないシートには、つまみを出さない（引けそうに見えてしまうため）。
        dragHandle = if (dismissOnOutsideTap) {
            { SheetHandle() }
        } else null
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .maxHeightFraction(SheetMaxHeightFraction)
        ) {
            val showClose = !dismissOnOutsideTap
            if (title != null || showClose) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = Space.lg,
                            end = if (showClose) Space.xs else Space.lg,
                            top = if (dismissOnOutsideTap) 0.dp else Space.sm,
                            bottom = Space.sm
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        if (title != null) {
                            EvenText(
                                title,
                                style = MaterialTheme.typography.headlineSmall,
                                maxLines = 2,
                                modifier = Modifier.semantics { heading() }
                            )
                        }
                        if (subtitle != null) {
                            EvenText(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = OnSurfaceVariant
                            )
                        }
                    }
                    if (showClose) {
                        IconButton(onClick = close) {
                            Icon(Icons.Rounded.Close, contentDescription = "閉じる", tint = OnSurfaceVariant)
                        }
                    }
                }
            }
            // シートの地は段1なので、中の一覧の行は1段明るくして、箱だと分かるようにする。
            CompositionLocalProvider(LocalRowFill provides Surface2) {
                if (scrollable) {
                    val scroll = rememberScrollState()
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .scrollEdgeFade(scroll, Surface1)
                            .verticalScroll(scroll)
                            .padding(contentPadding),
                        verticalArrangement = Arrangement.spacedBy(contentSpacing)
                    ) { content(close) }
                } else {
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .padding(contentPadding)
                    ) { content(close) }
                }
            }
            if (bottomAction != null) {
                BottomActionBar { bottomAction(close) }
            }
        }
    }
}

/** シートの上の「つまみ」。引いて閉じられることを示す。 */
@Composable
private fun SheetHandle() {
    Box(
        Modifier
            .padding(top = Space.md, bottom = Space.md)
            .size(width = 36.dp, height = 4.dp)
            .background(Outline.copy(alpha = 0.6f), Pill)
    )
}

/** 親が許す高さの [fraction] 倍までに抑える（中身が少なければ、その分だけの高さになる）。 */
private fun Modifier.maxHeightFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val limit =
        if (constraints.hasBoundedHeight) (constraints.maxHeight * fraction).toInt() else constraints.maxHeight
    val placeable = measurable.measure(
        constraints.copy(minHeight = minOf(constraints.minHeight, limit), maxHeight = limit)
    )
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * 一覧から1つ選ぶシート。選択肢が7つ以上あるとき、メニュー（[Dropdown]）の代わりに使う。
 * 入口は [SelectField] にして、押されたらこのシートを出す。
 *
 * 今の項目（[selected]）に印が付く。項目を選ぶと [onSelect] が呼ばれ、シートが下がってから [onDismiss] が呼ばれる。
 * 行をそのまま全部組むので、数十個までの一覧向け（カード全部のような長い一覧は、AppSheet に自前の
 * LazyColumn を置く）。
 */
@Composable
fun <T> PickerSheet(
    title: String,
    items: List<T>,
    selected: T?,
    itemLabel: (T) -> String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    onSelect: (T) -> Unit
) {
    AppSheet(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        contentPadding = PaddingValues(bottom = Space.sm),
        contentSpacing = 0.dp
    ) { close ->
        val tick = rememberTick()
        if (items.isEmpty()) {
            AppMenuItem("項目がありません", enabled = false) { }
        }
        items.forEach { item ->
            AppMenuItem(itemLabel(item), selected = item == selected) {
                // 選び直したときだけ、軽い手応えを返す（同じ項目を押して閉じただけなら何も変わっていない）。
                if (item != selected) tick()
                onSelect(item)
                close()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 全画面のダイアログ
// ---------------------------------------------------------------------------

/** 全画面のダイアログで、上に固定する見本（[FullScreenDialog] の preview）の高さの上限（画面に対する割合）。 */
private const val PreviewMaxHeightFraction = 0.28f

/**
 * 全画面のダイアログを「詰めた形」にする高さ（文字が標準の大きさのとき。文字を大きくしている端末では、その倍率を掛ける）。
 * キーボードが出ると、使える高さはこれを下回る（360x640 の端末で 290dp ほど）。
 */
private val FullScreenCompactHeight: Dp = 460.dp

/** 詰めた形のとき、見本に見せる行数（本文の行の高さで数える）。残りは見本の中で送れる。 */
private const val CompactPreviewLines = 2

/**
 * 全画面のダイアログの窓の指定。
 *
 * decorFitsSystemWindows = false で、窓を画面の端まで広げ、上下のバーとキーボードの寸法を中身に渡してもらう。
 * これが無い（既定の true の）ままだと、寸法は窓の側で使い切られて中身には 0 が届く。imePadding や
 * statusBarsPadding が効かず、キーボードが出たときは窓ごと上へずらされて、下の決定のボタンがキーボードの下に、
 * 上の ✕ が画面の外に出る。Android 11 以前では、この指定で窓が「キーボードの分だけ縮む」動きにもなる。
 */
internal val FullScreenDialogProperties = DialogProperties(
    dismissOnBackPress = true,
    dismissOnClickOutside = false,
    usePlatformDefaultWidth = false,
    decorFitsSystemWindows = false
)

/**
 * 画面いっぱいに開く編集用のダイアログ。入力欄がいくつもある編集（効果の文・条件・コスト）に使う。
 *
 * 上から順に: ✕ と題（[breadcrumb] があれば題の上に小さく「効果① › 効果の文」のように出す）、
 * [preview]（常に見えている見本。編集中の文など。長いときは中で送れる）、送れる本文 [content]、
 * 下に固定された決定のボタン。
 *
 * - ✕ と「戻る」ボタンは [onCancel]（やめる）。外側が無いので、触って消えることはない。
 *   入力を捨ててよいか確かめたいときは、[onCancel] の中で [UnsavedChangesDialog] などを出す。
 * - 決定のボタンは [confirmEnabled] が false の間は押せない。そのとき [confirmHint] に理由を書くと
 *   ボタンの上に出る（「カード名を入力してください」など）。
 * - キーボードが出ると、その分だけ全体が縮む（決定のボタンはキーボードのすぐ上に残る）。
 *   縮んで高さが足りなくなったら、上下の固定の部分を詰めて、入力欄の見える場所を空ける:
 *   題は小さく1行（[breadcrumb] は出さない）、見本は2行分まで（中で送れる）、決定は小さなボタンにして、
 *   押せない理由はその左に2行まで。
 */
@Composable
fun FullScreenDialog(
    title: String,
    breadcrumb: String? = null,
    preview: (@Composable () -> Unit)? = null,
    confirmLabel: String = "決定",
    confirmEnabled: Boolean = true,
    confirmHint: String? = null,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = FullScreenDialogProperties
    ) {
        Surface(color = Ink, contentColor = OnSurface, modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .imePadding()
            ) {
                val density = LocalDensity.current
                // キーボードが出ているなどで高さが足りないとき。固定の部分をそのままにすると、文字の大きい端末では
                // 本文（入力欄）の見える高さが無くなる。
                val compact = maxHeight < FullScreenCompactHeight * maxOf(1f, density.fontScale)
                val previewMax = if (compact) {
                    with(density) { (MaterialTheme.typography.bodyMedium.lineHeight * CompactPreviewLines).toDp() } + Space.xs * 2
                } else {
                    maxHeight * PreviewMaxHeightFraction
                }
                Column(Modifier.fillMaxSize()) {
                    // ---- 上のバー ----
                    Surface(color = Surface1) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .heightIn(min = if (compact) Dimens.touchMin else Dimens.topBar)
                                    .padding(horizontal = Space.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = onCancel) {
                                    Icon(Icons.Rounded.Close, contentDescription = "閉じる")
                                }
                                Spacer(Modifier.width(Space.xs))
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .padding(vertical = if (compact) 0.dp else Space.xs)
                                ) {
                                    if (breadcrumb != null && !compact) {
                                        Text(
                                            breadcrumb,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = OnSurfaceMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        title,
                                        style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.semantics { heading() }
                                    )
                                }
                                Spacer(Modifier.width(Space.md))
                            }
                            HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                        }
                    }
                    // ---- 常に見えている見本 ----
                    if (preview != null) {
                        Surface(color = Surface2, contentColor = OnSurface) {
                            Column {
                                val previewScroll = rememberScrollState()
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = previewMax)
                                        .scrollEdgeFade(previewScroll, Surface2)
                                        .verticalScroll(previewScroll)
                                        .padding(horizontal = Space.lg, vertical = if (compact) Space.xs else Space.md),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    Box(
                                        Modifier
                                            .widthIn(max = Dimens.contentMaxWidth)
                                            .fillMaxWidth()
                                    ) { preview() }
                                }
                                HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                            }
                        }
                    }
                    // ---- 本文 ----
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        val bodyScroll = rememberScrollState()
                        Column(
                            Modifier
                                .widthIn(max = Dimens.contentMaxWidth)
                                .fillMaxSize()
                                .scrollEdgeFade(bodyScroll, Ink)
                                .verticalScroll(bodyScroll)
                                .padding(Space.lg),
                            verticalArrangement = Arrangement.spacedBy(Space.lg),
                            content = content
                        )
                    }
                    // ---- 下のバー（押せない理由があれば、ボタンのすぐ上に出す。詰めた形ではボタンの左） ----
                    Surface(color = Surface1) {
                        Column {
                            HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                val hint = confirmHint?.takeIf { !confirmEnabled }
                                // 押せない理由は、決定のボタンの状態としても読ませる（ボタンに来たときに、なぜ押せないかが分かる）。
                                val reason = if (hint != null) Modifier.semantics { stateDescription = hint } else Modifier
                                if (compact) {
                                    Row(
                                        Modifier
                                            .widthIn(max = Dimens.contentMaxWidth)
                                            .fillMaxWidth()
                                            .padding(horizontal = Space.lg, vertical = Space.sm),
                                        horizontalArrangement = Arrangement.spacedBy(Space.md),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (hint != null) {
                                            Text(
                                                hint,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = OnSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        PrimaryButton(
                                            confirmLabel,
                                            // 理由が無ければ幅いっぱい。あれば、理由に幅を譲る。
                                            (if (hint == null) Modifier.weight(1f) else Modifier)
                                                .heightIn(min = Dimens.buttonCompact)
                                                .then(reason),
                                            enabled = confirmEnabled,
                                            onClick = onConfirm
                                        )
                                    }
                                } else {
                                    Column(
                                        Modifier
                                            .widthIn(max = Dimens.contentMaxWidth)
                                            .fillMaxWidth()
                                            .padding(horizontal = Space.lg, vertical = Space.md),
                                        verticalArrangement = Arrangement.spacedBy(Space.sm)
                                    ) {
                                        if (hint != null) {
                                            Text(
                                                hint,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = OnSurfaceVariant
                                            )
                                        }
                                        PrimaryButton(
                                            confirmLabel,
                                            Modifier.fillMaxWidth().then(reason),
                                            enabled = confirmEnabled,
                                            onClick = onConfirm
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
