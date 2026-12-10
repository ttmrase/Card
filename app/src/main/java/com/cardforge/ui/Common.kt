package com.cardforge.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp

// 共通部品の置き場所:
//   Common.kt            … 画面の枠（ScreenScaffold・下のバー・お知らせ）、セクション、ダイアログ、細かな道具
//   ComponentsButtons.kt … ボタン
//   ComponentsChips.kt   … チップ・タグ（従来の Chip もここ）
//   ComponentsFields.kt  … チェック・スイッチ・入力欄・選択欄・数値（従来の Dropdown / NumberField もここ）

/** 内部ストレージのイラストを、画面サイズに合わせて縮小しつつ読み込む。 */
@Composable
fun rememberCardImage(path: String?): ImageBitmap? =
    produceState<ImageBitmap?>(initialValue = null, path) {
        value = if (path.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                val widthSample = bounds.outWidth / 640
                val heightSample = bounds.outHeight / 640
                val options = BitmapFactory.Options().apply {
                    inSampleSize = maxOf(1, minOf(widthSample, heightSample))
                }
                BitmapFactory.decodeFile(path, options)?.asImageBitmap()
            }.getOrNull()
        }
    }.value

/** カードの種類の色（枠・グラデーション・薄い下地用）。文字や縁には [kindTextColor] を使う。 */
fun kindColor(kind: CardKind): Color = when (kind) {
    CardKind.MONSTER -> MonsterColor
    CardKind.SPELL -> SpellColor
    CardKind.TRAP -> TrapColor
}

/** カードの種類の、文字・縁用の色。暗い背景でも読める明るさにしてある。 */
fun kindTextColor(kind: CardKind): Color = when (kind) {
    CardKind.MONSTER -> MonsterText
    CardKind.SPELL -> SpellText
    CardKind.TRAP -> TrapText
}

/**
 * 全画面共通の枠。上に題のバー、下に（あれば）主なボタンのバーを置く。
 *
 * - [actions] はアイコンのボタンを2つまで。それ以上は「その他」のメニュー（[OverflowMenu]）にまとめる。
 *   その画面でいちばん大事な操作（保存・開始）は上のバーではなく [bottomBar] に置く（親指が届く場所）。
 * - [bottomBar] には [PrimaryButton] か [GoldButton] を1つ（必要なら [OutlineButton] をもう1つ）。
 *   幅いっぱいに広げるには Modifier.weight(1f) を付ける。バーの色・線・余白はこちらで付ける。
 * - [snackbarHost] には [AppSnackbarHost] を渡す。
 * - 本文は横に広い端末でも 600dp までにして中央に置く。
 */
@Composable
fun ScreenScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingAction: (@Composable () -> Unit)? = null,
    bottomBar: (@Composable RowScope.() -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        containerColor = Ink,
        topBar = {
            // 段差は色の上乗せではなく、細い線1本で示す。
            Surface(color = Surface1) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = Dimens.topBar)
                            .padding(horizontal = Space.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "戻る")
                            }
                            Spacer(Modifier.width(Space.xs))
                        } else {
                            Spacer(Modifier.width(Space.md))
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() }
                        )
                        actions()
                    }
                    HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                }
            }
        },
        bottomBar = { if (bottomBar != null) BottomActionBar(content = bottomBar) },
        snackbarHost = snackbarHost,
        floatingActionButton = { floatingAction?.invoke() }
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(
                Modifier
                    .widthIn(max = Dimens.contentMaxWidth)
                    .fillMaxSize()
            ) {
                content(padding)
            }
        }
    }
}

/**
 * 画面やシートの下に固定する、主なボタンのバー。
 * [ScreenScaffold] の bottomBar はこれで包まれる。全画面のダイアログなど、枠の外で使うときは直接呼ぶ。
 */
@Composable
fun BottomActionBar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Surface(color = Surface1, modifier = modifier.fillMaxWidth()) {
        Column {
            HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = Dimens.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(horizontal = Space.lg, vertical = Space.md),
                    horizontalArrangement = Arrangement.spacedBy(Space.md),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// お知らせ（スナックバー）
// ---------------------------------------------------------------------------

/** 表示する長さを自分で決めるお知らせ。長さは [AppSnackbarHost] が数える。 */
private class TimedSnackbar(
    override val message: String,
    override val actionLabel: String?,
    val millis: Long
) : SnackbarVisuals {
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
}

/**
 * お知らせを出す。前のお知らせが残っていれば消してから出す（連続で操作しても古い知らせが並ばないように）。
 *
 * [actionLabel] を付けると右にボタンが出る（「元に戻す」など）。押されたら true を返す。
 * 表示は、知らせだけなら3秒、ボタン付きなら5秒（画面読み上げを使っているときは端末の設定に合わせて延びる）。
 */
suspend fun SnackbarHostState.showMessage(
    message: String,
    actionLabel: String? = null,
    millis: Long = if (actionLabel == null) 3000L else 5000L
): Boolean {
    currentSnackbarData?.dismiss()
    return showSnackbar(TimedSnackbar(message, actionLabel, millis)) == SnackbarResult.ActionPerformed
}

/**
 * アプリの見た目に合わせたお知らせの置き場。[ScreenScaffold] の snackbarHost に渡す。
 *
 * M3 の既定のお知らせは白に近い色（inverseSurface）で出るので、色を明示している。
 */
@Composable
fun AppSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    val current = hostState.currentSnackbarData
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(current) {
        val timed = current?.visuals as? TimedSnackbar ?: return@LaunchedEffect
        val wait = accessibility?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = timed.millis,
            containsIcons = false,
            containsText = true,
            containsControls = timed.actionLabel != null
        ) ?: timed.millis
        delay(wait)
        current.dismiss()
    }
    SnackbarHost(hostState, modifier) { data -> AppSnackbar(data) }
}

/** お知らせ1つ分の見た目。段2の色に細い縁。 */
@Composable
fun AppSnackbar(data: SnackbarData, modifier: Modifier = Modifier) {
    val shape = MaterialTheme.shapes.small
    val actionLabel = data.visuals.actionLabel
    Snackbar(
        modifier = modifier
            .padding(horizontal = Space.lg, vertical = Space.md)
            .border(Dimens.hairline, Outline.copy(alpha = 0.4f), shape),
        action = actionLabel?.let { label ->
            { TextAction(label) { data.performAction() } }
        },
        shape = shape,
        containerColor = Surface2,
        contentColor = OnSurface
    ) {
        Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Surface1)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Gold,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

/**
 * タップと長押しを両方受ける修飾子。
 * どの画面でも「長押しでカードの効果を確認できる」ようにするために使う。
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tapOrHold(
    onClick: () -> Unit,
    onLongClick: () -> Unit
): Modifier = this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

/**
 * カードの内容を一覧できるダイアログ。
 * [statLine] にデュエル中の実際の攻守など、その場の値を渡せる。
 */
@Composable
fun CardPreviewDialog(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(card.name) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CardArt(
                    imagePath = card.imagePath,
                    kind = card.kind,
                    seed = card.id,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                )
                Text(statLine ?: EffectTextRenderer.summary(card, master), color = Gold)
                if (card.categoryIds.isNotEmpty()) {
                    Text(
                        "カテゴリ: " + card.categoryIds.joinToString("、") {
                            master.categoryName(it)
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                val text = EffectTextRenderer.render(card, master)
                if (text.isBlank()) {
                    Text(
                        card.flavor.ifBlank { "効果を持たないカード。" },
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    EffectTextView(text)
                }
                if (text.isNotBlank() && card.flavor.isNotBlank()) {
                    Text(
                        card.flavor,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    )
}

@Composable
fun EmptyHint(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "OK",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        // 赤い「塗り」の色は文字にすると暗くて読みにくいので、文字用の赤（DangerTextAction）を使う。
        confirmButton = { DangerTextAction(confirmLabel, onClick = onConfirm) },
        dismissButton = { TextAction("キャンセル", onClick = onDismiss) }
    )
}

/**
 * 汎用のドロップダウン。効果エディタの「主語」「述語」などを
 * 選択肢から選ばせるのに使う。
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
    Column(modifier) {
        if (label.isNotBlank()) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = selected?.let(itemLabel) ?: placeholder,
                    maxLines = 1
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (items.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("項目がありません") },
                        onClick = { expanded = false }
                    )
                }
                items.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(itemLabel(item)) },
                        onClick = {
                            onSelect(item)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

/** 数値専用の入力欄。入力途中の状態を壊さないよう、表示文字列を自前で保持する。 */
@Composable
fun NumberField(
    label: String,
    value: Int,
    modifier: Modifier = Modifier,
    onValueChange: (Int) -> Unit
) {
    var text by remember { mutableStateOf(value.toString()) }
    // 外側で値が変わったときだけ表示を追従させる。
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) text = value.toString()
    }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            val filtered = buildString {
                raw.forEachIndexed { index, c ->
                    if (c.isDigit() || (c == '-' && index == 0)) append(c)
                }
            }
            text = filtered
            filtered.toIntOrNull()?.let(onValueChange)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = KeyboardType.Number
        ),
        modifier = modifier
    )
}

@Composable
fun Chip(
    text: String,
    selected: Boolean = false,
    color: Color = Accent,
    onClick: (() -> Unit)? = null
) {
    val base = if (selected) color.copy(alpha = 0.28f) else Surface2
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(base)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) color else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text, fontSize = 12.sp, color = if (selected) color else Color(0xFFC4BCE0))
    }
}
