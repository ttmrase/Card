package com.cardforge.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

// 共通部品の置き場所:
//   Common.kt               … 画面の枠（ScreenScaffold・下のバー・お知らせ）、細かな道具
//   ComponentsButtons.kt    … ボタン
//   ComponentsChips.kt      … チップ・タグ（従来の Chip もここ）
//   ComponentsFields.kt     … チェック・スイッチ・入力欄・選択欄・数値（従来の Dropdown / NumberField もここ）
//   ComponentsContainers.kt … ダイアログ・下から出るシート・全画面のダイアログ（使い分けはそのファイルの先頭）。
//                             確認・名前の入力・保存していない変更の確認も、ここ
//   ComponentsLists.kt      … セクション・案内の帯・空の状態・一覧の行と行のメニュー
//   ComponentsCards.kt      … カードの詳細（CardDetail・CardPreviewDialog・CardDetailSheet）
//   CardVisuals.kt          … カードの絵（CardFace・CardThumb・CardBack・CardArt）

// ---------------------------------------------------------------------------
// イラストの読み込み
// ---------------------------------------------------------------------------

/**
 * 内部ストレージのイラストを、使う大きさに合わせて縮小しつつ読み込む。
 *
 * 一度読んだ絵は [CardImageCache] に置いておき、同じ絵をもう一度出すとき（一覧を送って戻ったとき、
 * 同じカードが何枚も並ぶとき、盤面が組み直されたとき）は読み直さない。
 * [maxPx] は絵を出す大きさの目安（px）。小さな絵では小さく渡すと、読み込みが速くメモリも少なくて済む。
 */
@Composable
fun rememberCardImage(path: String?, maxPx: Int = 640): ImageBitmap? {
    val file = path?.takeIf { it.isNotBlank() }
    val size = CardImageCache.sizeFor(maxPx)
    // すでに読んであれば、最初のコマからその絵を出す（送って戻ったときに、いったん紋様に戻ってちらつかない）。
    val state = remember(file, size) {
        mutableStateOf(if (file == null) null else CardImageCache.peek(file, size))
    }
    LaunchedEffect(file, size) {
        if (file != null) {
            // ファイルの確かめと読み込みは、画面を止めないよう裏で行う。
            val loaded = withContext(Dispatchers.IO) { CardImageCache.load(file, size) }
            if (state.value !== loaded) state.value = loaded
        }
    }
    return state.value
}

/**
 * 読み込んだイラストの置き場。合計のメモリに上限があり、最後に使ったのが古いものから捨てる。
 *
 * 鍵は「読み込む大きさ＋ファイルの場所」。置いたときのファイルの更新時刻を覚えておき、同じ場所の
 * ファイルが差し替えられていたら読み直す（イラストを入れ替えた直後に、古い絵が出たままにならない）。
 * なお、取り込みや切り抜きのたびに新しい名前のファイルが作られるので、ふつうは場所そのものが変わる。
 */
internal object CardImageCache {
    private class Entry(val image: ImageBitmap, val stamp: Long, val bytes: Long)

    /** 合計の上限。アプリが使えるメモリの 1/8、ただし 32MB まで。 */
    private val maxBytes: Long = minOf(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)

    // 第3引数の true で「最後に使った順」に並ぶ（先頭がいちばん古い）。読むだけでも順番が動くので、必ず錠を掛けて触る。
    private val entries = LinkedHashMap<String, Entry>(32, 0.75f, true)
    private var totalBytes = 0L

    // 同じ絵を、同時に何か所からも読み込まないための錠（鍵のハッシュで振り分ける）。
    private val gates = Array(8) { Any() }

    /** 出す大きさの目安を、3段階の読み込む大きさに丸める（少しずつ違う大きさごとに読み直さないように）。 */
    fun sizeFor(maxPx: Int): Int = when {
        maxPx <= 160 -> 160
        maxPx <= 320 -> 320
        else -> 640
    }

    private fun keyOf(path: String, size: Int): String = "$size|$path"

    /** すでに置いてあれば、その絵。ファイルが変わっていないかは確かめない（画面を組むときに呼ぶので、ファイルには触らない）。 */
    fun peek(path: String, size: Int): ImageBitmap? =
        synchronized(entries) { entries[keyOf(path, size)]?.image }

    /**
     * 絵を返す。置いてあってファイルが変わっていなければそれを返し、そうでなければ読み込んで置く。
     * ファイルが無くなっていれば null（置いてあった絵も捨てる）。裏のスレッドで呼ぶこと。
     */
    fun load(path: String, size: Int): ImageBitmap? {
        val key = keyOf(path, size)
        val file = File(path)
        // 無いファイルは 0 が返る。
        val stamp = file.lastModified()
        synchronized(gates[(key.hashCode() and Int.MAX_VALUE) % gates.size]) {
            val kept = synchronized(entries) { entries[key] }
            if (kept != null && kept.stamp == stamp) return kept.image
            val image = if (stamp == 0L && !file.exists()) null else decode(path, size)
            synchronized(entries) {
                entries.remove(key)?.let { totalBytes -= it.bytes }
                if (image != null) {
                    val bytes = image.width.toLong() * image.height * 4
                    entries[key] = Entry(image, stamp, bytes)
                    totalBytes += bytes
                    trim()
                }
            }
            return image
        }
    }

    /** 上限に収まるまで、古いものから捨てる。いま入れた1枚（いちばん最後）だけは必ず残す。 */
    private fun trim() {
        val each = entries.entries.iterator()
        while (totalBytes > maxBytes && each.hasNext()) {
            val eldest = each.next()
            if (!each.hasNext()) break
            totalBytes -= eldest.value.bytes
            each.remove()
        }
    }

    /** 短い辺が [size] px を下回らない範囲で、できるだけ小さく読み込む。 */
    private fun decode(path: String, size: Int): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val widthSample = bounds.outWidth / size
        val heightSample = bounds.outHeight / size
        val options = BitmapFactory.Options().apply {
            inSampleSize = maxOf(1, minOf(widthSample, heightSample))
        }
        BitmapFactory.decodeFile(path, options)?.asImageBitmap()
    }.getOrNull()

    /** 置いてある絵を全部捨てる。 */
    fun clear() {
        synchronized(entries) {
            entries.clear()
            totalBytes = 0L
        }
    }
}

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

/**
 * タップと長押しを両方受ける修飾子。
 * どの画面でも「長押しでカードの効果を確認できる」ようにするために使う。
 *
 * [onClickLabel] [onLongClickLabel] は画面の読み上げ用で、「ダブルタップで〜」「ダブルタップして長押しで〜」の
 * 「〜」に入る言い方。何も渡さなければ「選択」と「詳細を表示」になる。
 * タップが別の意味を持つ場所では onClickLabel を渡す（「編集」「1枚追加」など）。
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tapOrHold(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickLabel: String? = "選択",
    onLongClickLabel: String? = "詳細を表示"
): Modifier = this.combinedClickable(
    onClickLabel = onClickLabel,
    onLongClickLabel = onLongClickLabel,
    onLongClick = onLongClick,
    onClick = onClick
)

/**
 * 縦に送れる領域の上下の端を、地の色 [color] へぼかす。まだ続きがある側だけに出るので、
 * 「この先にも中身がある」ことが分かる。verticalScroll より前（外側）に付ける。
 *
 * 送った位置は描くときにだけ読む（送るたびに組み直さない）。
 */
fun Modifier.scrollEdgeFade(state: ScrollState, color: Color, height: Dp = 16.dp): Modifier =
    drawWithCache {
        val h = height.toPx()
        val clear = color.copy(alpha = 0f)
        val top = Brush.verticalGradient(listOf(color, clear), startY = 0f, endY = h)
        val bottom = Brush.verticalGradient(listOf(clear, color), startY = size.height - h, endY = size.height)
        onDrawWithContent {
            drawContent()
            if (state.value > 0) drawRect(top, size = Size(size.width, h))
            if (state.value < state.maxValue) {
                drawRect(bottom, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
            }
        }
    }

/**
 * 折り返しながらチップを並べるための薄いラッパー。
 *
 * この中のチップは「何段にも並ぶ群」として、高さ 40dp・間隔 8dp で詰めて並ぶ
 * （1つずつ 48dp を確保すると段の間が空きすぎ、チップの多い画面が長くなる）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRowSimple(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // FlowRowScope を公開シグネチャに出さないので、呼び出し側は opt-in 不要。
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        CompositionLocalProvider(LocalChipGroup provides true) {
            content()
        }
    }
}
