package com.cardforge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.cardforge.audio.Sfx
import com.cardforge.data.CardQuery
import com.cardforge.data.ImportPlan
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.data.cardDeletionImpact
import com.cardforge.data.importReadFailureMessage
import com.cardforge.data.readImportText
import com.cardforge.data.reportWithNotes
import com.cardforge.data.sortCards
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.Accent
import com.cardforge.ui.theme.Gold
import com.cardforge.ui.theme.Space
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * カードの一覧。検索・絞り込み・並び順で探し、行を押すと編集、絵を押す（か長押し）と内容を確かめられる。
 *
 * - 検索は名前のほか、効果の文・属性・種族・カテゴリ・種類でも見つかる（data/CardSearch.kt）。
 * - 並び順は設定に残る（[com.cardforge.data.AppSettings.cardSort]）。
 * - 消したあと・取り込んだあとは、1回だけ「元に戻す」を出す。
 * - 編集や新規作成から戻ると、保存したカードまで送って、縁を光らせる。
 * - [onOpenEffects] を渡すと、右上のメニュー（取り込み・書き出し）に「保存した効果」への入口が出る
 *   （取り込み・書き出しを探してここを開いた人が、効果のほうにも行けるように）。
 */
@Composable
fun CardListScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onCreate: () -> Unit,
    onOpenEffects: (() -> Unit)? = null
) {
    val library = repository.library
    val master = library.master
    // 検索の文字と絞り込みは、ほかの画面（カードの編集など）へ行って戻ったときや、アプリが裏で終了されたときにも残す。
    var query by rememberSaveable { mutableStateOf("") }
    var kindFilter by rememberSaveable { mutableStateOf<CardKind?>(null) }
    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var showTokens by rememberSaveable { mutableStateOf(false) }
    val sort = repository.settings.cardSort
    /** 絵の格子で並べるか（false なら行の一覧）。 */
    val grid = repository.settings.cardGrid

    var pendingDelete by remember { mutableStateOf<CardDef?>(null) }
    var preview by remember { mutableStateOf<CardDef?>(null) }
    /** 読めなかった・書けなかったときの知らせ（題と文。長い文になりうるので、消えない窓で出す）。 */
    var problem by remember { mutableStateOf<Pair<String, String>?>(null) }
    var exportSelection by remember { mutableStateOf<ExchangeSelection?>(null) }
    var choosingExport by remember { mutableStateOf(false) }
    // 取り込む前の下見（何も書かない）。これがある間、下見のシートを出す。
    var importPlan by remember { mutableStateOf<ImportPlan?>(null) }
    var importResult by remember { mutableStateOf<ImportResult?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val snack = remember { SnackbarHostState() }
    val undo = rememberUndoOffer(repository, snack)
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()

    // 消されたカテゴリで絞り込んだままにしない。
    val category = categoryFilter?.takeIf { id -> master.categories.any { it.id == id } }
    val index = rememberCardSearchIndex(library.cards, master)
    // トークンは普段は伏せておき、「トークン」を選んだときだけ並べる。
    val pool = remember(library.cards, showTokens) { library.cards.filter { it.isToken == showTokens } }
    val visible = remember(pool, index, query, kindFilter, category, sort) {
        val parsed = CardQuery(query)
        sortCards(
            pool.filter { card ->
                (kindFilter == null || card.kind == kindFilter) &&
                    (category == null || category in card.categoryIds) &&
                    index.matches(card, parsed)
            },
            sort
        )
    }
    val filtered = query.isNotBlank() || kindFilter != null || category != null
    fun clearFilters() {
        query = ""
        kindFilter = null
        categoryFilter = null
    }

    // --- 保存したカード・増えたカードを見せる -------------------------------------
    // いま縁を光らせている行。
    var flashId by remember { mutableStateOf<String?>(null) }
    val currentVisible by rememberUpdatedState(visible)
    // トークンが1つも無いときは、空の画面の文がトークンの説明も兼ねる（小さな画面では、2つ並べると「カードを作る」が下に隠れる）。
    val withTokenNote = showTokens && pool.isNotEmpty()
    val headerRows by rememberUpdatedState(if (withTokenNote) 3 else 2)

    /** [cardId] の行まで送り、少しのあいだ縁を光らせる。絞り込みで隠れているカードなら何もしない。 */
    suspend fun reveal(cardId: String) {
        // 増えた直後に呼ばれたときは、一覧が組み直されてその行が現れるのを待つ（絞り込みで出てこないなら、やめる）。
        val at = withTimeoutOrNull(1000) {
            snapshotFlow { currentVisible.indexOfFirst { it.id == cardId } }.first { it >= 0 }
        } ?: return
        flashId = cardId
        if (repository.settings.cardGrid) gridState.animateScrollToItem(headerRows + at)
        else listState.animateScrollToItem(headerRows + at)
        delay(1800)
        if (flashId == cardId) flashId = null
    }

    // 編集・新規作成へ行く前に、何を開いたかを覚えておき、戻ってきたときに比べる
    // （保存して戻ったのか、何もせずに戻ったのかを、この画面だけで見分ける。カード編集の画面には何も頼まない）。
    var openedId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var lastIdBeforeCreate by rememberSaveable { mutableStateOf<String?>(null) }

    fun open(card: CardDef) {
        creating = false
        openedId = card.id
        openedDraft = encodeCardDraft(card)
        onEdit(card.id)
    }

    fun create() {
        openedId = null
        creating = true
        // 新しいカードは一覧の並びのいちばん後ろに足される（data/CardOrder.kt）。
        lastIdBeforeCreate = library.cards.lastOrNull()?.id
        onCreate()
    }

    LaunchedEffect(Unit) {
        val saved: CardDef? = when {
            creating -> library.cards.lastOrNull()?.takeIf { it.id != lastIdBeforeCreate }
            openedId != null -> library.card(openedId!!)?.takeIf { encodeCardDraft(it) != openedDraft }
            else -> null
        }
        creating = false
        openedId = null
        openedDraft = null
        if (saved != null) {
            launch { snack.showMessage("「${saved.name}」を保存しました。") }
            reveal(saved.id)
        }
    }

    // --- 書き出し・取り込み ------------------------------------------------------
    // 書き出しは端末のファイルとして保存する。イラストも埋め込まれる。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val selection = exportSelection
        exportSelection = null
        if (uri == null || selection == null) return@rememberLauncherForActivityResult
        val result = runCatching {
            val chosenCards = library.cards.filter { it.id in selection.cardIds }
            val chosenDecks = library.decks.filter { it.id in selection.deckIds }
            // 効果で出すトークンなど、選んでいなくても遊ぶのに要るカードは自動で加わる（lib-20）。
            val contents = repository.exportContents(chosenCards, chosenDecks)
            val text = repository.buildExport(chosenCards, chosenDecks)
            // 書き出し先を開けなかったら（null）、何も書けていないので失敗として知らせる。
            val output = context.contentResolver.openOutputStream(uri) ?: error("書き出し先を開けない")
            output.use { it.write(text.toByteArray()) }
            "カード${contents.cards.size}枚とデッキ${chosenDecks.size}個を書き出しました。" +
                if (contents.added.isEmpty()) ""
                else "（効果で出すトークンなど、必要なカード${contents.added.size}枚を自動で加えました）"
        }
        result.fold(
            onSuccess = { text -> scope.launch { snack.showMessage(text, millis = 6000L) } },
            onFailure = {
                feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                problem = "書き出せませんでした" to SaveMessages.EXPORT_FAILED
            }
        )
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // まず中身を読んで（大きさ・入れ子の深さに上限のある読み方。上限を超えたらそう言う）、下見を作る。ここでは何も書かない。
        runCatching {
            val read = context.contentResolver.openInputStream(uri)?.use { readImportText(it) }
            val text = read?.getOrNull()
            if (text == null) {
                problem = ImportFailedTitle to importReadFailureMessage(read?.exceptionOrNull())
                return@runCatching
            }
            repository.planImport(text).fold(
                onSuccess = { importPlan = it },
                onFailure = { problem = ImportFailedTitle to importReadFailureMessage(it) }
            )
        }.onFailure { problem = ImportFailedTitle to importReadFailureMessage(null) }
    }
    fun pickImportFile() = importLauncher.launch(arrayOf("application/json", "*/*"))

    // --- 複製・削除 --------------------------------------------------------------
    fun duplicate(card: CardDef) {
        val copy = repository.duplicateCard(card.id) ?: return
        scope.launch {
            // 端末に書けたのを確かめてから、できた音を返す（書けなければ、赤い帯がそう言う）。
            if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM)
        }
        scope.launch {
            if (snack.showMessage("「${copy.name}」を作りました。", "開く")) open(copy)
        }
        scope.launch { reveal(copy.id) }
    }

    fun delete(card: CardDef) {
        repository.deleteCard(card.id)
        undo.offer()
    }

    fun requestDelete(card: CardDef) {
        // デッキに入っている・ほかのカードの効果が指しているカードは、何が起きるかを見せてから消す。
        // どこにも使われていないカードは、聞かずに消す（どちらも、すぐあとに「元に戻す」が出る。C16）。
        val impact = library.cardDeletionImpact(card.id)
        if (impact != null && impact.lines.isNotEmpty()) {
            pendingDelete = card
        } else {
            feedback.both(Sfx.DELETE, Haptic.HEAVY)
            delete(card)
        }
    }

    ScreenScaffold(
        title = "カード",
        onBack = onBack,
        actions = {
            // 行で並べるか、絵で並べるか（設定に残る）。
            if (library.cards.isNotEmpty()) {
                IconButton(onClick = { repository.updateSettings { it.copy(cardGrid = !grid) } }) {
                    Icon(
                        if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                        contentDescription = if (grid) "行で並べる" else "絵で並べる"
                    )
                }
            }
            OverflowMenu(description = "取り込み・書き出し") { close ->
                AppMenuItem("ファイルから取り込む", icon = Icons.Rounded.FileDownload) {
                    close()
                    pickImportFile()
                }
                AppMenuItem("ファイルに書き出す", icon = Icons.Rounded.FileUpload, enabled = library.cards.isNotEmpty()) {
                    close()
                    choosingExport = true
                }
                if (onOpenEffects != null) {
                    AppMenuItem("保存した効果の取り込み・書き出し", icon = Icons.Rounded.Bookmarks) {
                        close()
                        onOpenEffects()
                    }
                }
            }
        },
        // 空の画面に「カードを作る」が出ている間は、丸いボタンを出さない（行き先が同じうえ、小さな画面では案内の文に重なる）。
        floatingAction = if (visible.isEmpty() && !filtered) null else {
            {
                FloatingActionButton(onClick = ::create) {
                    Icon(Icons.Rounded.Add, contentDescription = "カードを作成")
                }
            }
        },
        snackbarHost = { AppSnackbarHost(snack) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SaveFailedBanner(repository, Modifier.padding(start = Space.lg, end = Space.lg, top = Space.sm))

            if (library.cards.isEmpty()) {
                EmptyState(
                    kind = CardKind.MONSTER,
                    title = "カードがまだありません",
                    body = "最初の1枚を作りましょう。ほかの端末で書き出したファイルを取り込むこともできます。",
                    actionLabel = "カードを作る",
                    onAction = ::create,
                    secondaryLabel = "ファイルから取り込む",
                    onSecondary = ::pickImportFile
                )
                return@Column
            }

            // 検索欄は上に固定する。絞り込みのチップは一覧の先頭に置き、一覧と一緒に流れていく（C18）。
            SearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = CardSearchHint,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.sm)
            )

            // 一覧の頭に置くもの（行で並べても、絵で並べても同じ）。
            val filters: @Composable () -> Unit = {
                CardFilterChips(
                    kind = kindFilter,
                    onKind = { kindFilter = it },
                    categories = master.categories,
                    categoryId = category,
                    onCategory = { categoryFilter = it },
                    showTokens = showTokens,
                    onTokens = { showTokens = it }
                )
            }
            val result: @Composable () -> Unit = {
                CardResultLine(
                    shown = visible.size,
                    total = pool.size,
                    filtered = filtered,
                    onClear = ::clearFilters,
                    sort = sort,
                    onSort = { chosen -> repository.updateSettings { it.copy(cardSort = chosen) } }
                )
            }
            val tokenNote: @Composable () -> Unit = {
                InfoBanner(
                    "トークンはデッキに入れられません。効果の「トークンを特殊召喚する」から出して使います。",
                    Modifier.padding(horizontal = Space.lg),
                    tone = BannerTone.Info
                )
            }
            val empty: @Composable () -> Unit = {
                when {
                    filtered -> EmptyState(
                        kind = null,
                        title = if (showTokens) "当てはまるトークンがありません" else "当てはまるカードがありません",
                        body = "検索の文字や絞り込みを変えるか、解除してください。",
                        actionLabel = "絞り込みを解除",
                        onAction = ::clearFilters
                    )

                    showTokens -> EmptyState(
                        kind = CardKind.MONSTER,
                        title = "トークンがまだありません",
                        body = "デッキに入れず、効果で場に出すカードです。" +
                            "カードを作る画面の「召喚のしかた」で「トークンにする」を選ぶと作れます。",
                        actionLabel = "カードを作る",
                        onAction = ::create
                    )

                    // トークンだけがあるライブラリ（ふつうのカードは、まだ1枚も無い）。
                    else -> EmptyState(
                        kind = CardKind.MONSTER,
                        title = "カードがまだありません",
                        body = "いまあるのはトークンだけです（「トークン」を選ぶと並びます）。デッキに入れるカードを作りましょう。",
                        actionLabel = "カードを作る",
                        onAction = ::create
                    )
                }
            }

            if (grid) {
                // 絵で並べる: カードの表をそのまま、横に3枚ほど。押すと編集、長押しで内容（複製・削除はそこから）。
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = GridCardMinWidth),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = Space.lg),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    verticalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    // 頭の行は、横の余白を自分で持っている（チップの行は画面の端まで流す）ので、格子の余白の外へ広げる。
                    val wide = Modifier.layoutOutside(Space.lg)
                    item(key = "#filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") { Box(wide) { filters() } }
                    item(key = "#result", span = { GridItemSpan(maxLineSpan) }, contentType = "result") { Box(wide) { result() } }
                    if (withTokenNote) {
                        item(key = "#tokens", span = { GridItemSpan(maxLineSpan) }, contentType = "note") { Box(wide) { tokenNote() } }
                    }
                    if (visible.isEmpty()) {
                        item(key = "#empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") { empty() }
                    }
                    items(visible, key = { rowKey("card", it.id) }, contentType = { "card" }) { card ->
                        CardCell(
                            card = card,
                            highlighted = card.id == flashId,
                            onClick = { open(card) },
                            onPreview = { preview = card },
                            modifier = Modifier.animateItem()
                        )
                    }
                    item(key = "#end", span = { GridItemSpan(maxLineSpan) }, contentType = "end") {
                        ListEnd(snack)
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    item(key = "#filters", contentType = "filters") { filters() }
                    item(key = "#result", contentType = "result") { result() }
                    if (withTokenNote) item(key = "#tokens", contentType = "note") { tokenNote() }
                    if (visible.isEmpty()) item(key = "#empty", contentType = "empty") { empty() }
                    items(visible, key = { rowKey("card", it.id) }, contentType = { "card" }) { card ->
                        CardRow(
                            card = card,
                            summary = EffectTextRenderer.summary(card, master),
                            categories = master.categories.filter { it.id in card.categoryIds }.map { it.name },
                            highlighted = card.id == flashId,
                            onClick = { open(card) },
                            onPreview = { preview = card },
                            onDuplicate = { duplicate(card) },
                            onDelete = { requestDelete(card) },
                            modifier = Modifier
                                .padding(horizontal = Space.lg)
                                .animateItem()
                        )
                    }
                    item(key = "#end", contentType = "end") { ListEnd(snack) }
                }
            }
        }
    }

    if (choosingExport) {
        ExchangeSelectionDialog(
            title = "書き出す内容を選ぶ",
            confirmLabel = "書き出す",
            cards = library.cards,
            decks = library.decks,
            master = master,
            onDismiss = { choosingExport = false },
            onConfirm = { selection ->
                choosingExport = false
                exportSelection = selection
                exportLauncher.launch("cardforge-cards.json")
            },
            autoAdded = { cards, decks -> repository.exportContents(cards, decks).added },
            // カードとデッキを全部選んだ書き出し（機種変更など）には、保存した効果も全部入る。
            effectsCarried = { cards, decks -> repository.effectsInExport(cards, decks).size }
        )
    }

    importPlan?.let { plan ->
        ImportPreviewSheet(
            plan = plan,
            onDismiss = { importPlan = null },
            onConfirm = { choices ->
                // 下見の後にライブラリが変わっていれば、applyImport が下見をやり直す。
                val summary = repository.applyImport(plan, choices)
                importPlan = null
                // 端末のファイルに書けたのを確かめてから知らせる。取り込みをやめたとき（絵を書けなかった）はその理由を、
                // 取り込めたときは結果と下見の知らせ（読めなかったカード・付けなかった絵など）を出す。
                scope.launch {
                    val saved = repository.awaitSaved()
                    if (summary.failure != null || !saved) feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                    else if (summary.changedLibrary) feedback.both(Sfx.SAVE, Haptic.CONFIRM)
                    importResult = ImportResult(
                        text = summary.reportWithNotes(saved, plan.notes),
                        // 取り込みで何かが変わっていれば、元に戻せる（上書きしたカードも、取り込む前に戻る）。
                        undoable = summary.changedLibrary && repository.undoMessage != null
                    )
                }
            }
        )
    }

    importResult?.let { result ->
        ImportResultDialog(
            result = result,
            onUndo = {
                importResult = null
                val undone = repository.undo()
                scope.launch {
                    snack.showMessage(
                        if (undone) "取り込みを元に戻しました。" else "ほかの変更をしたあとなので、元に戻せませんでした。"
                    )
                }
            },
            onDismiss = {
                importResult = null
                // 「元に戻す」を出すのは、この結果の窓の1回だけ。
                if (result.undoable) repository.forgetUndo()
            }
        )
    }

    preview?.let { card ->
        // いまのカード（開いている間に消されたら閉じる）。
        val current = library.card(card.id)
        if (current == null) {
            preview = null
        } else {
            AppSheet(
                onDismiss = { preview = null },
                bottomAction = { close ->
                    OutlineButton("閉じる", Modifier.weight(1f)) { close() }
                    PrimaryButton("編集する", Modifier.weight(1f)) {
                        preview = null
                        open(current)
                    }
                }
            ) { close ->
                CardDetail(current, master)
                // 絵で並べているときは行のメニューが無いので、複製と削除はここから。
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    TextAction("複製する", Modifier.flushStart(), icon = Icons.Rounded.ContentCopy) {
                        close()
                        duplicate(current)
                    }
                    Spacer(Modifier.weight(1f))
                    DangerTextAction("削除する", Modifier.flushEnd(), icon = Icons.Rounded.Delete) {
                        close()
                        requestDelete(current)
                    }
                }
            }
        }
    }

    problem?.let { (title, text) ->
        AppDialog(title = title, onDismiss = { problem = null }, dismissLabel = "閉じる") {
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }

    pendingDelete?.let { card ->
        val lines = library.cardDeletionImpact(card.id)?.lines.orEmpty()
        ConfirmDialog(
            title = "カードを削除",
            // 何が起きるかは、消す側が調べた文をそのまま並べる（data/LibraryImpact.kt）。
            message = "「${card.name}」を削除します。\n" + lines.joinToString("\n") { "・$it" },
            confirmLabel = "削除",
            confirmSound = Sfx.DELETE,
            onConfirm = {
                pendingDelete = null
                delete(card)
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

private const val ImportFailedTitle = "取り込めませんでした"

/**
 * カードの1行。押すと編集、絵を押すか長押しで内容、右の「その他」から内容・複製・削除。
 * 種類は絵の枠の色、属性は絵の色で分かるので、種類のタグは置かない（要約の行と重なっていた。lib-05）。
 */
@Composable
private fun CardRow(
    card: CardDef,
    summary: String,
    categories: List<String>,
    highlighted: Boolean,
    onClick: () -> Unit,
    onPreview: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasTags = card.isToken || card.hasContinuous || (card.kind == CardKind.MONSTER && card.hasEffect) ||
        categories.isNotEmpty()
    ListRow(
        title = card.name.ifBlank { "名前なし" },
        modifier = modifier,
        supportingContent = { CardSummaryText(summary) },
        leading = { CardThumbButton(card, onClick = onPreview) },
        tags = if (!hasTags) null else {
            {
                if (card.isToken) Tag("トークン", color = Gold)
                // 魔法・罠は効果があるのがふつうなので、「効果」はモンスターにだけ付ける。
                if (card.kind == CardKind.MONSTER && card.hasEffect) Tag("効果")
                if (card.hasContinuous) Tag("永続")
                categories.forEach { Tag("「$it」", color = Gold) }
            }
        },
        trailing = {
            RowMenu(
                listOf(
                    MenuAction("内容を見る", Icons.Rounded.Visibility, onClick = onPreview),
                    MenuAction("複製する", Icons.Rounded.ContentCopy, onClick = onDuplicate),
                    MenuAction("削除する", Icons.Rounded.Delete, danger = true, onClick = onDelete)
                ),
                description = "「${card.name}」の操作"
            )
        },
        selected = highlighted,
        onClickLabel = "編集",
        onLongClick = onPreview,
        onLongClickLabel = "内容を見る",
        onClick = onClick
    )
}

/** 絵で並べるときの、カード1枚の最小の幅。幅 360dp の画面に3枚並ぶ。 */
private val GridCardMinWidth = 100.dp

/** 絵で並べたカードを光らせる縁の角。カードの角（5dp）＋カードとの間（3dp）。 */
private val CellFlashShape = RoundedCornerShape(8.dp)

/**
 * 絵で並べるときの1枚。カードの表（名前・レベル・攻守が読める大きさ）。押すと編集、長押しで内容。
 * 保存して戻ったカードは、少しのあいだ縁を光らせる。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CardCell(
    card: CardDef,
    highlighted: Boolean,
    onClick: () -> Unit,
    onPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val feedback = LocalFeedback.current
    // カードと同じ角で切り抜く（これより丸いと、カードの縁が四隅だけ欠ける）。光らせる縁は、カードの外側を同じ間隔で囲む。
    val shape = if (highlighted) CellFlashShape else FaceShape
    Box(
        modifier
            .clip(shape)
            .then(if (highlighted) Modifier.border(2.dp, Accent, shape) else Modifier)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "編集",
                onLongClickLabel = "内容を見る",
                onLongClick = {
                    feedback.haptic(Haptic.HEAVY)
                    onPreview()
                },
                onClick = onClick
            )
            .padding(if (highlighted) 3.dp else 0.dp)
    ) {
        CardFace(
            card,
            Modifier
                .fillMaxWidth()
                .aspectRatio(CARD_ASPECT)
        )
    }
}

/**
 * 親の横の余白 [inset] の外まで広げる（格子の中で、画面の端から端までを使う行のため）。
 */
private fun Modifier.layoutOutside(inset: Dp): Modifier = layout { measurable, constraints ->
    val extra = inset.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + extra, minWidth = constraints.minWidth + extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-inset.roundToPx(), 0) }
}
