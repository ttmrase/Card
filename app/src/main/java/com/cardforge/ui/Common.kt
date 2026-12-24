package com.cardforge.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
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

// 共通部品の置き場所:
//   Common.kt               … 画面の枠（ScreenScaffold・下のバー・お知らせ）、細かな道具
//   ComponentsButtons.kt    … ボタン
//   ComponentsChips.kt      … チップ・タグ（従来の Chip もここ）
//   ComponentsFields.kt     … チェック・スイッチ・入力欄・選択欄・数値（従来の Dropdown / NumberField もここ）
//   ComponentsContainers.kt … ダイアログ・下から出るシート・全画面のダイアログ（使い分けはそのファイルの先頭）。
//                             確認・名前の入力・保存していない変更の確認も、ここ
//   ComponentsLists.kt      … セクション・案内の帯・空の状態・一覧の行と行のメニュー
//   ComponentsCards.kt      … カードの詳細（CardDetail・CardPreviewDialog・CardDetailSheet）と要約の行（CardSummaryText）
//   ComponentsText.kt       … 折り返す短い文（EvenText）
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
 * 決め事（読み込む大きさ・間引き率・捨てる順・ファイルの差し替え）は [CardImageStore]（端末に頼らず、
 * ユニットテストで確かめてある）。ここは端末での読み込み（BitmapFactory）と、アプリに1つの置き場。
 */
internal object CardImageCache {
    /**
     * 置き場の1枚。描画ハーネス（ComponentScenes.seedImage）が、この名前・この引数の並び（絵・印・バイト数）で
     * [entries] へ直接入れて「イラスト付きのカード」を描くので、名前と並びは変えないこと。
     */
    class Entry<T>(val image: T, val stamp: Long, val bytes: Long)

    /** 合計の上限。アプリが使えるメモリの 1/8、ただし 32MB まで。 */
    private val maxBytes: Long = minOf(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)

    // 第3引数の true で「最後に使った順」に並ぶ（先頭がいちばん古い）。触るのは store だけ（錠も store が掛ける）。
    private val entries = LinkedHashMap<String, Entry<ImageBitmap>>(32, 0.75f, true)

    private val store = CardImageStore(maxBytes, BitmapDecoder, ::fileStamp, entries)

    /** 出す大きさの目安を、3段階の読み込む大きさに丸める（少しずつ違う大きさごとに読み直さないように）。 */
    fun sizeFor(maxPx: Int): Int = CardImageSizing.bucketFor(maxPx)

    /** すでに置いてあれば、その絵。ファイルが変わっていないかは確かめない（画面を組むときに呼ぶので、ファイルには触らない）。 */
    fun peek(path: String, size: Int): ImageBitmap? = store.peek(path, size)

    /**
     * 絵を返す。置いてあってファイルが変わっていなければそれを返し、そうでなければ読み込んで置く。
     * ファイルが無くなっていれば null（置いてあった絵も捨てる）。裏のスレッドで呼ぶこと。
     */
    fun load(path: String, size: Int): ImageBitmap? = store.load(path, size)

    /** 置いてある絵を全部捨てる。 */
    fun clear() = store.clear()

    /** 端末での読み込み。短い辺が読み込む大きさを下回らない範囲で、できるだけ小さく読む（間引き率は store が決める）。 */
    private object BitmapDecoder : CardImageDecoder<ImageBitmap> {
        override fun sizeOf(path: String): ImageSize? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            return if (bounds.outWidth > 0 && bounds.outHeight > 0) ImageSize(bounds.outWidth, bounds.outHeight) else null
        }

        override fun decode(path: String, sampleSize: Int): ImageBitmap? =
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sampleSize })?.asImageBitmap()

        override fun bytesOf(image: ImageBitmap): Long = image.width.toLong() * image.height * 4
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
    val snackHeight = remember { mutableIntStateOf(0) }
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
        snackbarHost = { Box(Modifier.onSizeChanged { snackHeight.intValue = it.height }) { snackbarHost() } },
        floatingActionButton = { floatingAction?.invoke() }
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(
                Modifier
                    .widthIn(max = Dimens.contentMaxWidth)
                    .fillMaxSize()
            ) {
                CompositionLocalProvider(LocalSnackbarHeight provides snackHeight) { content(padding) }
            }
        }
    }
}

/** いま出ているお知らせの高さ（px。まわりの余白を含む。出ていなければ 0）。[ScreenScaffold] が測って本文へ渡す。 */
internal val LocalSnackbarHeight = staticCompositionLocalOf<IntState> { mutableIntStateOf(0) }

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
        EvenText(data.visuals.message, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * タップと長押しを両方受ける修飾子。
 * どの画面でも「長押しでカードの効果を確認できる」ようにするために使う。
 *
 * 長押しが効いた瞬間に、はっきりした振動を1回返す（指を置いたまま、いつ効いたのかが分かるように。
 * 設定で振動を切っていれば何もしない）。タップには音も振動も付けない（何が起きるかは場所ごとに違うので、
 * 値が変わる操作の手応えは、それぞれの部品や画面が返す）。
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
): Modifier = composed {
    val feedback = LocalFeedback.current
    combinedClickable(
        onClickLabel = onClickLabel,
        onLongClickLabel = onLongClickLabel,
        onLongClick = {
            feedback.haptic(Haptic.HEAVY)
            onLongClick()
        },
        onClick = onClick
    )
}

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
 * [scrollEdgeFade] の、遅延リスト（LazyColumn）用。まだ続きがある側の端だけを、地の色 [color] へぼかす。
 * LazyColumn の Modifier に付ける。続きがあるかどうかは描くときにだけ読む（送るたびに組み直さない）。
 */
fun Modifier.scrollEdgeFade(state: LazyListState, color: Color, height: Dp = 16.dp): Modifier =
    drawWithCache {
        val h = height.toPx()
        val clear = color.copy(alpha = 0f)
        val top = Brush.verticalGradient(listOf(color, clear), startY = 0f, endY = h)
        val bottom = Brush.verticalGradient(listOf(clear, color), startY = size.height - h, endY = size.height)
        onDrawWithContent {
            drawContent()
            if (state.canScrollBackward) drawRect(top, size = Size(size.width, h))
            if (state.canScrollForward) {
                drawRect(bottom, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
            }
        }
    }

/**
 * 遅延リスト（LazyColumn・LazyVerticalGrid）の、データの行の鍵。「種類:ID」の形にする。
 *
 * 見出し・説明・終わりの余白のような固定の項目の鍵は「#名前」と書く。行の鍵を ID そのままにすると、ID が固定の項目の鍵と
 * 同じ文字のときに、同じ鍵が2つになって一覧が例外を投げる（アプリが落ちる）。ID は UUID とは限らない: 取り込みは、
 * ファイルの ID をそのまま手元に入れる（同じファイルを何度取り込んでも増えないよう、ID で突き合わせるので）。
 * よその人が作ったファイルなら "#end" のような ID もありうるし、その ID は library.json に残るので、開くたびに落ちる
 * （レビュー RX-1）。「種類:」を前に付けておけば、固定の項目の鍵（「#」で始まる）とも、同じ一覧に並ぶほかの種類の行
 * （カードとデッキなど）とも重ならない。同じ種類の中では、ID が重ならない（ライブラリの決まり）。
 *
 * 例: `items(cards, key = { rowKey("card", it.id) }, contentType = { "card" }) { card -> … }`
 */
internal fun rowKey(kind: String, id: String): String = "$kind:$id"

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
