package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ReportProblem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.CardQuery
import com.cardforge.data.DeckComposition
import com.cardforge.data.DeckProblem
import com.cardforge.data.DeckProblemKind
import com.cardforge.data.DuelNames
import com.cardforge.data.LastSetup
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.data.SetupChoice
import com.cardforge.data.composition
import com.cardforge.data.copyName
import com.cardforge.data.deckProblems
import com.cardforge.data.deckSummary
import com.cardforge.data.duelReadyDecks
import com.cardforge.data.hasUnsavedChangesFrom
import com.cardforge.data.noUsableDeckHint
import com.cardforge.data.playablePart
import com.cardforge.data.resolveSetup
import com.cardforge.data.sortCards
import com.cardforge.data.whyCannotAdd
import com.cardforge.data.withOneLess
import com.cardforge.data.withOneMore
import com.cardforge.data.withinCopyLimit
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// ===========================================================================
// デッキの一覧
// ===========================================================================

/**
 * デッキの一覧。行に枚数と内訳、デュエルに使えるかどうかを出す（使えないデッキは、理由を短く添える）。
 * 行を押すと編集。右の「その他」から、対戦する・複製・書き出し・使えない理由・削除。
 *
 * [onDuel] は「このデッキで対戦する」（デュエル準備へ）。渡さなければ、その項目は出さない。
 */
@Composable
fun DeckListScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onCreate: () -> Unit,
    onDuel: (() -> Unit)? = null
) {
    val library = repository.library
    var pendingDelete by remember { mutableStateOf<Deck?>(null) }
    var exporting by remember { mutableStateOf<Deck?>(null) }
    /** デュエルに使えない理由を見ているデッキ。 */
    var explaining by remember { mutableStateOf<Deck?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val snack = remember { SnackbarHostState() }
    val undo = rememberUndoOffer(repository, snack)
    val listState = rememberLazyListState()

    // いま縁を光らせている行（保存して戻ったデッキ、複製したデッキ）。
    var flashId by remember { mutableStateOf<String?>(null) }
    val currentDecks by rememberUpdatedState(library.decks)
    suspend fun reveal(deckId: String) {
        val at = withTimeoutOrNull(1000) {
            snapshotFlow { currentDecks.indexOfFirst { it.id == deckId } }.first { it >= 0 }
        } ?: return
        flashId = deckId
        listState.animateScrollToItem(at)
        delay(1800)
        if (flashId == deckId) flashId = null
    }

    // 編集へ行く前に、何を開いたかを覚えておき、戻ってきたときに比べる（保存して戻ったなら、そう知らせる。lib-04）。
    var openedId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var lastIdBeforeCreate by rememberSaveable { mutableStateOf<String?>(null) }

    fun open(deck: Deck) {
        creating = false
        openedId = deck.id
        openedDraft = encodeDeckDraft(deck)
        onEdit(deck.id)
    }

    fun create() {
        openedId = null
        creating = true
        lastIdBeforeCreate = library.decks.lastOrNull()?.id
        onCreate()
    }

    LaunchedEffect(Unit) {
        val saved: Deck? = when {
            creating -> library.decks.lastOrNull()?.takeIf { it.id != lastIdBeforeCreate }
            openedId != null -> library.decks.firstOrNull { it.id == openedId }?.takeIf { encodeDeckDraft(it) != openedDraft }
            else -> null
        }
        creating = false
        openedId = null
        openedDraft = null
        if (saved != null) {
            val summary = library.deckSummary(saved)
            // 枚数と、デュエルに使えるかどうかも言う（20枚に足りないまま保存したとき、ここで気付ける）。
            launch { snack.showMessage("「${saved.name}」を保存しました（${saved.size}枚）。${summary.status}。", millis = 5000L) }
            reveal(saved.id)
        }
    }

    // デッキと、そのデッキが使っているカード（と、その効果で出すトークンなど）を書き出す。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val deck = exporting
        exporting = null
        if (uri == null || deck == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = repository.exportDeck(deck)
            // 書き出し先を開けなかったら（null）、何も書けていないので失敗として知らせる。
            val output = context.contentResolver.openOutputStream(uri) ?: error("書き出し先を開けない")
            output.use { it.write(text.toByteArray()) }
        }.fold(
            onSuccess = { scope.launch { snack.showMessage("「${deck.name}」を書き出しました。") } },
            onFailure = {
                feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                problem = SaveMessages.EXPORT_FAILED
            }
        )
    }

    fun duplicate(deck: Deck) {
        // 「名前（2）」のように、重ならない名前で一覧の最後に足す（カードの複製と同じ名前の付け方）。
        val copy = deck.copy(id = newId(), name = copyName(deck.name, library.decks.map { it.name }))
        repository.upsertDeck(copy)
        scope.launch { if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM) }
        scope.launch { snack.showMessage("「${copy.name}」を作りました。") }
        scope.launch { reveal(copy.id) }
    }

    ScreenScaffold(
        title = "デッキ",
        onBack = onBack,
        // 空の画面には「デッキを作る」があるので、丸いボタンは出さない（カードの一覧と同じ）。
        floatingAction = if (library.decks.isEmpty()) null else {
            {
                FloatingActionButton(onClick = ::create) {
                    Icon(Icons.Rounded.Add, contentDescription = "デッキを作成")
                }
            }
        },
        snackbarHost = { AppSnackbarHost(snack) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SaveFailedBanner(repository, Modifier.padding(start = Space.lg, end = Space.lg, top = Space.sm))
            if (library.decks.isEmpty()) {
                EmptyState(
                    kind = null,
                    title = "デッキがまだありません",
                    body = "作ったカードを${DeckRules.MIN_SIZE}〜${DeckRules.MAX_SIZE}枚選んで、デッキにします。" +
                        "同名カードは${DeckRules.MAX_COPIES}枚まで入れられます。",
                    actionLabel = "デッキを作る",
                    onAction = ::create
                )
                return@Column
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                items(library.decks, key = { rowKey("deck", it.id) }) { deck ->
                    DeckRow(
                        deck = deck,
                        library = library,
                        highlighted = deck.id == flashId,
                        onClick = { open(deck) },
                        onDuel = onDuel?.let { go ->
                            {
                                // デュエル準備は前回の設定から始まるので、1人目のデッキだけをこのデッキに替えておく。
                                repository.updateSettings { s ->
                                    s.copy(lastSetup = (s.lastSetup ?: LastSetup()).copy(deckAId = deck.id))
                                }
                                go()
                            }
                        },
                        onDuplicate = { duplicate(deck) },
                        onExport = {
                            exporting = deck
                            exportLauncher.launch("cardforge-${deck.name}.json")
                        },
                        onExplain = { explaining = deck },
                        onDelete = { pendingDelete = deck },
                        modifier = Modifier.animateItem()
                    )
                }
                item(key = "#end") { ListEnd(snack) }
            }
        }
    }

    explaining?.let { deck ->
        val current = library.decks.firstOrNull { it.id == deck.id }
        if (current == null) {
            explaining = null
        } else {
            AppSheet(
                onDismiss = { explaining = null },
                title = current.name.ifBlank { "名前なし" },
                subtitle = library.deckSummary(current).line,
                bottomAction = { close ->
                    OutlineButton("閉じる", Modifier.weight(1f)) { close() }
                    PrimaryButton("編集で開く", Modifier.weight(1f)) {
                        explaining = null
                        open(current)
                    }
                }
            ) {
                // 理由は、デッキを調べる側が作った文をそのまま並べる（data/DeckCheck.kt）。
                DeckCheckList(library.deckProblems(current))
            }
        }
    }

    problem?.let { text ->
        AppDialog(title = "書き出せませんでした", onDismiss = { problem = null }, dismissLabel = "閉じる") {
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }

    pendingDelete?.let { deck ->
        // デッキは、消すと組み直すのに手間がかかるので、いつも確かめる（消したあとに「元に戻す」も出る。C16）。
        ConfirmDialog(
            title = "デッキを削除",
            message = "「${deck.name}」（${deck.size}枚）を削除します。入っているカードは消えません。",
            confirmLabel = "削除",
            confirmSound = Sfx.DELETE,
            onConfirm = {
                pendingDelete = null
                repository.deleteDeck(deck.id)
                undo.offer()
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

/** デッキの1行。 */
@Composable
private fun DeckRow(
    deck: Deck,
    library: Library,
    highlighted: Boolean,
    onClick: () -> Unit,
    onDuel: (() -> Unit)?,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onExplain: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = remember(deck, library.cards) { library.deckSummary(deck) }
    val problems = remember(deck, library.cards) { library.deckProblems(deck) }
    // 行の絵は、このデッキでいちばん攻撃力の高いモンスター（無ければ最初のカード）。空のデッキはカードの裏。
    val face = remember(deck, library.cards) {
        val cards = deck.cardIds.distinct().mapNotNull { library.card(it) }
        cards.filter { it.kind == CardKind.MONSTER }.maxByOrNull { it.atk } ?: cards.firstOrNull()
    }
    ListRow(
        title = deck.name.ifBlank { "名前なし" },
        modifier = modifier,
        supporting = summary.line,
        leading = { if (face != null) CardThumb(face) else CardBackThumb() },
        tags = {
            if (summary.ready) {
                Tag("デュエルで使えます", color = Boost)
            } else {
                // 使えない理由の短い形（「あと1枚」「トークン入り」）。くわしい文は「使えない理由を見る」。
                problems.forEach { Tag(it.short, color = Danger) }
            }
        },
        trailing = {
            RowMenu(
                listOfNotNull(
                    onDuel?.let { MenuAction("このデッキで対戦する", Icons.Rounded.Bolt, enabled = summary.ready, onClick = it) },
                    MenuAction("使えない理由を見る", Icons.Rounded.ReportProblem, onClick = onExplain).takeIf { !summary.ready },
                    MenuAction("複製する", Icons.Rounded.ContentCopy, onClick = onDuplicate),
                    MenuAction("ファイルに書き出す", Icons.Rounded.FileUpload, onClick = onExport),
                    MenuAction("削除する", Icons.Rounded.Delete, danger = true, onClick = onDelete)
                ),
                description = "「${deck.name}」の操作"
            )
        },
        selected = highlighted,
        titleMaxLines = 2,
        onClickLabel = "編集",
        onClick = onClick
    )
}

// ===========================================================================
// デッキの編集
// ===========================================================================

/**
 * デッキの編集。カードの行を押すと1枚入り、右の − ＋ で枚数を変える。絵を押すか長押しでカードの内容。
 *
 * - デッキ名は上のバーに出し、鉛筆のボタンで変える。「保存」は下のバー。
 * - いまの枚数と、デュエルに使えるかどうかは、検索欄と一緒に上に固定する。内訳（種類・レベル・属性）は畳んでおける。
 * - 入れられないカードを入れようとしたら、その理由を知らせる（デッキは60枚まで・同名カードは3枚まで。data/DeckCheck.kt）。
 * - 検索・絞り込み・並び順は、カードの一覧と同じ。
 *
 * [onCreateCard] は「新しいカードを作る」（一覧のいちばん下と、カードが1枚も無いとき）。渡さなければ出さない。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeckEditScreen(
    repository: LibraryRepository,
    deckId: String?,
    onBack: () -> Unit,
    onCreateCard: (() -> Unit)? = null
) {
    val library = repository.library
    val master = library.master
    val original = remember(deckId) { deckId?.let { id -> library.decks.firstOrNull { it.id == id } } }

    // 書き換えたかどうかを見るための、開いたときの中身。下書きと同じく保存状態に残す
    // （新しいデッキの ID が作り直されて、何もしていないのに「保存していない変更があります」と聞かれないように）。
    // もう無いカードとトークンは、ここで外しておく（どちらも下の一覧に出ず、ほかに外す手段が無い。
    // 入ったままだとデュエルの設定で選べない。保存すると外れる。data/DeckCheck.kt）。
    // 同名カードが4枚以上入っているデッキ（ID で数えていた頃に、同じ名前のカードを2種類入れたもの）も、ここで
    // 3枚までにする（後から入れた分が外れる）。そのままではデュエルの設定で選べない（data/DeckCheck.kt withinCopyLimit）。
    val initial = rememberSaveable(deckId, saver = DeckDraftSaver) {
        original?.let { library.withinCopyLimit(library.playablePart(it)) } ?: Deck(id = newId(), name = "新しいデッキ")
    }
    // 編集中のデッキは、ほかの画面へ行って戻ったときや、アプリが裏で終了されたときにも残す（DraftSavers.kt）。
    var deck by rememberSaveable(deckId, stateSaver = DeckDraftSaver) { mutableStateOf(initial) }
    // 検索の文字と絞り込みも、下書きと同じく残す（カードの確認などで離れて戻ったとき）。
    var query by rememberSaveable(deckId) { mutableStateOf("") }
    var kindFilter by rememberSaveable(deckId) { mutableStateOf<CardKind?>(null) }
    var categoryFilter by rememberSaveable(deckId) { mutableStateOf<String?>(null) }
    /** デッキに入れたカードだけを並べるか（「デッキの中身」を見る。lib-03）。 */
    var onlyInDeck by rememberSaveable(deckId) { mutableStateOf(false) }
    var preview by remember { mutableStateOf<CardDef?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val sort = repository.settings.cardSort

    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val snack = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    val counts = remember(deck) { deck.cardIds.groupingBy { it }.eachCount() }
    // 名前ごとの枚数（同名カードは3枚まで。別に作った同じ名前のカードも合わせて数える）。
    val namedCounts = remember(deck, library.cards) {
        val names = library.cards.associate { it.id to it.name }
        deck.cardIds.mapNotNull { names[it] }.groupingBy { it }.eachCount()
    }
    val composition = remember(deck, library.cards, master) { library.composition(deck) }
    val problems = remember(deck, library.cards) { library.deckProblems(deck) }
    val summary = remember(deck, library.cards) { library.deckSummary(deck) }
    // 開いたときに外したもの（もう無いカード・トークン・同名カードの4枚目から）。保存するまで、元のデッキには残っている。
    val repaired = remember(original, library.cards) {
        original?.let { library.deckProblems(it) }.orEmpty().filter {
            it.kind == DeckProblemKind.MISSING_CARDS || it.kind == DeckProblemKind.TOKENS ||
                it.kind == DeckProblemKind.TOO_MANY_COPIES
        }
    }

    val category = categoryFilter?.takeIf { id -> master.categories.any { it.id == id } }
    val index = rememberCardSearchIndex(library.cards, master)
    // トークンはデッキに入れられない。
    val pool = remember(library.cards) { library.cards.filter { !it.isToken } }
    val visible = remember(pool, index, query, kindFilter, category, sort, onlyInDeck, if (onlyInDeck) counts.keys else null) {
        val parsed = CardQuery(query)
        sortCards(
            pool.filter { card ->
                (!onlyInDeck || card.id in counts) &&
                    (kindFilter == null || card.kind == kindFilter) &&
                    (category == null || category in card.categoryIds) &&
                    index.matches(card, parsed)
            },
            sort
        )
    }
    val filtered = query.isNotBlank() || kindFilter != null || category != null || onlyInDeck
    fun clearFilters() {
        query = ""
        kindFilter = null
        categoryFilter = null
        onlyInDeck = false
    }

    fun add(cardId: String) {
        // 入れられない理由（デッキは60枚まで・同じカードは3枚まで・同名の別のカードと合わせて3枚）は、調べる側の文をそのまま出す。
        val reason = library.whyCannotAdd(deck, cardId)
        if (reason != null) {
            feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
            scope.launch { snack.showMessage(reason) }
            return
        }
        deck = deck.withOneMore(cardId)
        // 2枚目・3枚目は、少しずつ高い音にする（何枚目かが耳でも分かる）。
        feedback.sound(Sfx.CARD_SELECT, rate = 1f + 0.12f * ((counts[cardId] ?: 0)))
    }

    fun remove(cardId: String) {
        if ((counts[cardId] ?: 0) == 0) return
        deck = deck.withOneLess(cardId)
        feedback.sound(Sfx.CARD_SELECT, rate = 0.84f)
    }

    fun save() {
        repository.upsertDeck(deck.copy(name = deck.name.trim()))
        // 端末に書けたのを確かめてから、保存の音を返す（この画面はすぐ閉じるが、書くのは数ミリ秒で済む）。
        scope.launch { if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM) }
        onBack()
    }

    // 保存していない書き換えがあるまま画面を離れようとしたら、一度確かめる（カード編集画面と同じ）。
    // 以前は「戻る」で何も聞かずに編集を捨てていた（lib-04）。比べるのは名前とカードごとの枚数（並びは見えないので比べない）。
    val unsaved = deck.hasUnsavedChangesFrom(initial)
    var confirmingLeave by remember { mutableStateOf(false) }
    fun leave() {
        if (unsaved) confirmingLeave = true else onBack()
    }
    BackHandler(enabled = unsaved) { confirmingLeave = true }

    ScreenScaffold(
        title = deck.name.ifBlank { "名前なし" },
        onBack = ::leave,
        actions = {
            IconButton(onClick = { renaming = true }) {
                Icon(Icons.Rounded.Edit, contentDescription = "デッキ名を変える")
            }
        },
        bottomBar = { PrimaryButton("保存", Modifier.weight(1f), onClick = ::save) },
        snackbarHost = { AppSnackbarHost(snack) }
    ) { padding ->
        if (pool.isEmpty()) {
            Box(Modifier.padding(padding)) {
                EmptyState(
                    kind = CardKind.MONSTER,
                    title = "カードがまだありません",
                    body = "デッキに入れるカードを、先に作りましょう。",
                    actionLabel = "カードを作る".takeIf { onCreateCard != null },
                    onAction = onCreateCard
                )
            }
            return@ScreenScaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            item(key = "#overview", contentType = "overview") {
                Column(
                    Modifier.padding(start = Space.lg, end = Space.lg, top = Space.md),
                    verticalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    if (repaired.isNotEmpty()) {
                        // 開いたときに外したものを言う（黙って直すと、枚数が合わない理由が分からない）。
                        InfoBanner(
                            "このデッキは、そのままではデュエルに使えません（${repaired.joinToString("・") { it.short }}）。" +
                                "開いたときに、その分を外してあります。保存すると、外した形で残ります。"
                        )
                    }
                    DeckBreakdown(composition, problems)
                }
            }
            stickyHeader(key = "#bar", contentType = "bar") {
                // 送っても残る帯: いまの枚数と状態、検索欄。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Ink)
                        .padding(horizontal = Space.lg, vertical = Space.sm),
                    verticalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${deck.size} / ${DeckRules.MAX_SIZE}枚",
                            style = MaterialTheme.typography.titleMedium.tabular(),
                            color = if (summary.ready) GoldBright else DangerText
                        )
                        Spacer(Modifier.width(Space.md))
                        EvenText(
                            summary.status,
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant,
                            maxLines = 2,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    SearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = CardSearchHint,
                        modifier = Modifier
                            .fillMaxWidth()
                            // 検索を始めたら、カードの行をこの帯のすぐ下まで送る（内訳・絞り込みのチップは上へ流れる）。
                            // キーボードが出ると縦が半分になり、送らないと当てはまった行が1つも見えない。
                            .onFocusChanged { focus ->
                                if (focus.isFocused) scope.launch {
                                    val bar = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "#bar" }?.size ?: 0
                                    listState.animateScrollToItem(FirstCardRow, scrollOffset = -bar)
                                }
                            }
                    )
                }
            }
            item(key = "#filters", contentType = "filters") {
                CardFilterChips(
                    kind = kindFilter,
                    onKind = { kindFilter = it },
                    categories = master.categories,
                    categoryId = category,
                    onCategory = { categoryFilter = it },
                    leading = {
                        ChoiceChip("入れたカードだけ", selected = onlyInDeck, color = Gold, multi = true) {
                            onlyInDeck = !onlyInDeck
                        }
                    }
                )
            }
            item(key = "#result", contentType = "result") {
                Column {
                    CardResultLine(
                        shown = visible.size,
                        total = pool.size,
                        filtered = filtered,
                        onClear = ::clearFilters,
                        sort = sort,
                        onSort = { chosen -> repository.updateSettings { it.copy(cardSort = chosen) } }
                    )
                    if (deck.cardIds.isEmpty()) {
                        // まだ1枚も入れていない人にだけ、入れ方を言う。
                        EvenText(
                            "行を押すと、そのカードが1枚入ります。絵を押すと、カードの内容を見られます。",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Space.lg)
                        )
                    }
                }
            }
            if (visible.isEmpty()) {
                item(key = "#empty", contentType = "empty") {
                    if (onlyInDeck && deck.cardIds.isEmpty()) {
                        EmptyState(
                            kind = null,
                            title = "まだ1枚も入れていません",
                            body = "カードの一覧から、デッキに入れるカードを選びます。",
                            actionLabel = "すべてのカードを見る",
                            onAction = { onlyInDeck = false }
                        )
                    } else {
                        EmptyState(
                            kind = null,
                            title = "当てはまるカードがありません",
                            body = "検索の文字や絞り込みを変えるか、解除してください。",
                            actionLabel = "絞り込みを解除",
                            onAction = ::clearFilters
                        )
                    }
                }
            }
            items(visible, key = { rowKey("card", it.id) }, contentType = { "card" }) { card ->
                val count = counts[card.id] ?: 0
                val named = namedCounts[card.name] ?: 0
                DeckCardRow(
                    card = card,
                    count = count,
                    sameName = named,
                    // 見た目の「まだ入る」。押したときの判定と理由は add()（whyCannotAdd）。
                    canAdd = deck.size < DeckRules.MAX_SIZE && named < DeckRules.MAX_COPIES,
                    summary = EffectTextRenderer.summary(card, master),
                    onAdd = { add(card.id) },
                    onRemove = { remove(card.id) },
                    onPreview = { preview = card },
                    modifier = Modifier
                        .padding(horizontal = Space.lg)
                        .animateItem()
                )
            }
            item(key = "#end", contentType = "end") {
                // 欲しいカードが無かったら、ここから作りに行ける（編集中のデッキは残る。lib-22）。
                Column(Modifier.padding(horizontal = Space.sm, vertical = Space.sm)) {
                    if (onCreateCard != null) {
                        TextAction("新しいカードを作る", icon = Icons.Rounded.Add, onClick = onCreateCard)
                    }
                    ListEnd(snack, base = 0.dp)
                }
            }
        }
    }

    preview?.let { card ->
        val count = counts[card.id] ?: 0
        val reason = library.whyCannotAdd(deck, card.id)
        AppSheet(
            onDismiss = { preview = null },
            bottomAction = { _ ->
                OutlineButton("1枚減らす", Modifier.weight(1f), enabled = count > 0) { remove(card.id) }
                PrimaryButton("1枚入れる", Modifier.weight(1f), enabled = reason == null) { add(card.id) }
            }
        ) {
            Text(
                "このデッキに ${count}枚" + if (reason != null) "　$reason" else "",
                style = MaterialTheme.typography.labelMedium,
                color = if (count > 0) GoldBright else OnSurfaceVariant
            )
            CardDetail(card, master)
        }
    }

    if (renaming) {
        NameInputDialog(
            title = "デッキ名を変える",
            initial = deck.name,
            label = "デッキ名",
            confirmLabel = "決定",
            onDismiss = { renaming = false },
            onConfirm = { name ->
                deck = deck.copy(name = name)
                renaming = false
            }
        )
    }

    if (confirmingLeave) {
        UnsavedChangesDialog(
            onSave = {
                confirmingLeave = false
                save()
            },
            onDiscard = {
                confirmingLeave = false
                onBack()
            },
            onKeepEditing = { confirmingLeave = false },
            message = if (original == null) "このデッキはまだ保存されていません。" +
                "このまま戻ると、入れたカードもデッキ名も残りません。"
            else "戻ると、このデッキへの変更は保存されません。"
        )
    }
}

/** デッキ編集の一覧で、カードの行が始まる位置（その前に、内訳・固定の帯・絞り込み・件数の4つ）。 */
private const val FirstCardRow = 4

/**
 * デッキの内訳と、デュエルに使えるかの確かめ（畳める）。畳んだままでも、種類ごとの枚数は見出しの下に出る
 * （使えるかどうかの短い文は、いつも見えている枚数の行にある）。
 * 開くと、使えない理由の一覧（data/DeckCheck.kt の deckProblems）、種類の帯、レベルごと・属性ごとの枚数（composition）。
 *
 * 最初は畳んでおく: 開いたままだと、縦の短い画面や文字の大きい端末で、カードの行が最初の画面に1つも出ない。
 */
@Composable
private fun DeckBreakdown(composition: DeckComposition, problems: List<DeckProblem>) {
    SectionCard(
        title = "内訳と確かめ",
        subtitle = composition.kindLine.ifEmpty { "まだカードが入っていません" },
        collapsible = true,
        initiallyExpanded = false
    ) {
        // 理由は、デッキを調べる側が作った文をそのまま並べる。問題が無ければ「デュエルで使えます。」。
        DeckCheckList(problems)
        KindBar(composition)
        if (composition.monsters > 0) {
            BreakdownGroup("モンスターのレベル") {
                composition.levels.forEach { Tag("★${it.level}　${it.count}枚") }
            }
            // リリースの要る枚数は、手札事故の目安になる。
            Text(
                "★4以下（リリース無し）${composition.lowLevel}枚・★5〜6（リリース1体）${composition.midLevel}枚・" +
                    "★7以上（リリース2体）${composition.highLevel}枚",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
            BreakdownGroup("モンスターの属性") {
                composition.attributes.forEach { Tag("${it.name}　${it.count}枚") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BreakdownGroup(label: String, tags: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = OnSurfaceVariant)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) { tags() }
    }
}

/**
 * 種類ごとの枚数の帯。全体の幅が上限の60枚で、モンスター・魔法・罠の順に色で塗る。
 * デュエルに要る20枚の位置に、細い印を立てる。飾りなので読み上げない（枚数は見出しの下の文にある）。
 */
@Composable
private fun KindBar(composition: DeckComposition) {
    val parts = listOf(
        composition.monsters to MonsterColor,
        composition.spells to SpellColor,
        composition.traps to TrapColor
    )
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(18.dp)
            .clearAndSetSemantics { }
    ) {
        val barHeight = 10.dp.toPx()
        val top = (size.height - barHeight) / 2f
        val radius = CornerRadius(barHeight / 2f, barHeight / 2f)
        drawRoundRect(Surface3, Offset(0f, top), Size(size.width, barHeight), radius)
        val unit = size.width / DeckRules.MAX_SIZE
        // 色の部分も、棒の丸い端に合わせて切る（左の端だけ四角く残らないように）。
        val bar = Path().apply { addRoundRect(RoundRect(Rect(Offset(0f, top), Size(size.width, barHeight)), radius)) }
        clipPath(bar) {
            var x = 0f
            parts.forEach { (count, color) ->
                if (count > 0) {
                    val w = (count * unit).coerceAtMost(size.width - x)
                    drawRect(color, Offset(x, top), Size(w, barHeight))
                    x += w
                }
            }
        }
        // 20枚の印。
        val mark = DeckRules.MIN_SIZE * unit
        drawRect(OnSurface, Offset(mark - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
    }
}

/**
 * デッキ編集のカードの1行。行を押すと1枚入る。絵を押すか長押しで内容。右に − 枚数 ＋。
 *
 * 枚数の下の3つの点は、同名カードの枠（3枚まで）。金＝このカード、灰色＝同じ名前の別のカード、輪＝空き。
 * 入れられないとき（[canAdd] が false）も ＋ は押せて、押すと理由が出る。
 */
@Composable
private fun DeckCardRow(
    card: CardDef,
    count: Int,
    /** このカードと同じ名前のカードが、デッキに合わせて何枚入っているか（このカード自身も含む）。 */
    sameName: Int,
    canAdd: Boolean,
    summary: String,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    ListCard(
        onClick = onAdd,
        modifier = modifier,
        onLongClick = onPreview,
        onClickLabel = "1枚入れる",
        onLongClickLabel = "内容を見る",
        selected = false,
        contentPadding = PaddingValues(start = Space.md, top = Space.sm, bottom = Space.sm, end = Space.xs)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardThumbButton(card, ThumbSize.S, onClick = onPreview)
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                EvenText(
                    card.name.ifBlank { "名前なし" },
                    style = MaterialTheme.typography.titleMedium,
                    color = OnSurface,
                    maxLines = 2
                )
                CardSummaryText(summary)
                if (sameName > count) {
                    // 同じ名前の別のカードが入っている（合わせて3枚まで、と数えられる）。
                    Tag("同名カード 計${sameName}枚")
                }
            }
            IconButton(onClick = onRemove, enabled = count > 0) {
                Icon(Icons.Rounded.Remove, contentDescription = "「${card.name}」を1枚減らす")
            }
            Column(
                Modifier
                    .widthIn(min = 28.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "${count}枚" },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.xs)
            ) {
                Text(
                    "$count",
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = if (count > 0) GoldBright else OnSurfaceMuted,
                    modifier = Modifier.clearAndSetSemantics { }
                )
                CopyPips(own = count, others = (sameName - count).coerceAtLeast(0))
            }
            IconButton(onClick = onAdd) {
                Icon(
                    Icons.Rounded.Add,
                    contentDescription = "「${card.name}」を1枚増やす",
                    // もう入らないときは薄くする（押すと理由が出るので、押せなくはしない）。
                    tint = if (canAdd) OnSurface else Disabled
                )
            }
        }
    }
}

/** 同名カードの3つの枠。金＝このカード、灰色＝同じ名前の別のカード、輪＝空き。 */
@Composable
private fun CopyPips(own: Int, others: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(DeckRules.MAX_COPIES) { i ->
            val fill = when {
                i < own -> GoldBright
                i < own + others -> OnSurfaceMuted
                else -> Color.Transparent
            }
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .then(if (fill == Color.Transparent) Modifier.border(1.dp, Outline, CircleShape) else Modifier)
            )
        }
    }
}

// ===========================================================================
// デュエルの準備
// ===========================================================================

/**
 * デュエルの準備。対戦形式・先攻・2人のデッキ（2人で交代するときは名前も）を決めて始める。
 *
 * 「デュエル開始」は下のバーに固定してある。以前は送れない列のいちばん下に置いていたので、縦の短い画面や
 * 文字を大きくした端末では、ほかの欄に押し出されて高さが 0 になり、デュエルを始められなかった（lib-01 / R2-1）。
 * 中身は縦に送れる。
 *
 * [onOpenDecks] は、使えるデッキが無いときの「デッキの一覧を開く」。渡さなければそのボタンは出さない。
 */
@Composable
fun DuelSetupScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onStart: (DuelConfig) -> Unit,
    onOpenDecks: (() -> Unit)? = null
) {
    val library = repository.library
    // デュエルに使えるデッキ（20〜60枚、同名カードは3枚まで、もう無いカードとトークンが入っていない）。
    val usable = library.duelReadyDecks()
    // 前回の設定から始める。消されたデッキや使えなくなったデッキは、使える最初のデッキにする（lib-09）。
    val start = remember { library.resolveSetup(repository.settings.lastSetup) }

    // 選んだ内容は、遊び方の画面などへ行って戻ったときにも残す。デッキは ID で覚え、いま使えるデッキの中から引き直す
    // （選んだ後でそのデッキが使えなくなっていたら、使える最初のデッキにする）。
    var deckAId by rememberSaveable { mutableStateOf(start.deckA?.id) }
    var deckBId by rememberSaveable { mutableStateOf(start.deckB?.id) }
    val deckA = usable.firstOrNull { it.id == deckAId } ?: usable.firstOrNull()
    val deckB = usable.firstOrNull { it.id == deckBId } ?: usable.firstOrNull()
    var versusAi by rememberSaveable { mutableStateOf(start.versusAi) }
    // 0 = プレイヤー1、1 = 相手、null = ランダム。
    var firstPlayer by rememberSaveable { mutableStateOf(start.firstPlayer) }
    // 2人で交代するときの名前（空なら「1P」「2P」。lib-21）。
    var nameA by rememberSaveable { mutableStateOf(start.nameA) }
    var nameB by rememberSaveable { mutableStateOf(start.nameB) }
    // デュエルで出る名前。AI との対戦は、入れてある名前を使わない（「あなた」「AI」）。
    val (shownA, shownB) = if (versusAi) DuelNames.defaults(true) else DuelNames.resolve(false, nameA, nameB)

    /** どちらのデッキを選んでいるか（0 = 1人目、1 = 2人目）。 */
    var picking by remember { mutableStateOf<Int?>(null) }
    val nav = LocalAppNav.current
    val feedback = LocalFeedback.current

    fun startDuel() {
        val a = deckA ?: return
        val b = deckB ?: return
        val choice = SetupChoice(versusAi, firstPlayer, a, b, nameA, nameB)
        // 次に開いたときのために覚えておく（名前は、AI との対戦で始めても残す）。
        repository.updateSettings { it.copy(lastSetup = choice.toLastSetup()) }
        feedback.both(Sfx.DUEL_START, Haptic.CONFIRM)
        onStart(
            DuelConfig(
                deckAId = a.id,
                deckBId = b.id,
                playerAName = shownA,
                playerBName = shownB,
                versusAi = versusAi,
                firstPlayer = firstPlayer
            )
        )
    }

    ScreenScaffold(
        title = "デュエル準備",
        onBack = onBack,
        bottomBar = if (usable.isEmpty()) null else {
            {
                GoldButton(
                    "デュエル開始",
                    Modifier.weight(1f),
                    enabled = deckA != null && deckB != null,
                    onClick = ::startDuel
                )
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.md)
        ) {
            if (usable.isEmpty()) {
                // デッキがあるのに使えないときは、デッキごとに理由を言う（data/DeckCheck.kt noUsableDeckHint）。
                EmptyHint(library.noUsableDeckHint())
                if (onOpenDecks != null) {
                    PrimaryButton("デッキの一覧を開く", Modifier.fillMaxWidth(), onClick = onOpenDecks)
                }
                RulesLink { nav.openHelp(HelpTopic.RULES) }
                return@Column
            }

            SectionCard(title = "対戦形式") {
                FlowRowSimple {
                    ChoiceChip("AIと対戦", selected = versusAi) { versusAi = true }
                    ChoiceChip("2人で交代（同じ端末）", selected = !versusAi) { versusAi = false }
                }
                Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                    EvenText(
                        if (versusAi) "相手の手番は自動で進みます。"
                        else "1台の端末を回して、お互いのターンを手動で操作します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                    if (versusAi) {
                        // 相手の AI がどう打つか（設定の「CPU の読み」と、「CPUを鍛える」の結果）。デュエルを作るときと同じ
                        // 決め方（duelCpu）で読む。読み直すのは、設定・鍛えた記録・カードやデッキが変わったときだけ。
                        // 設定を替えたことも鍛えたことも無い人には、何も出さない。
                        val trainingRevision by repository.training.revision.collectAsState()
                        val line = remember(repository.settings.cpuReading, trainingRevision, library) {
                            duelCpuLine(repository.duelCpu(), everTrained = repository.training.summary().trained)
                        }
                        if (line != null) EvenText(line, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                    }
                }
                if (!versusAi) {
                    // 名前は、デュエル画面の名前の欄に収まる長さまで（DuelNames.MAX_LENGTH）。
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                        AppTextField(
                            value = nameA,
                            onValueChange = { nameA = it.limitedTo(DuelNames.MAX_LENGTH) },
                            label = "1人目の名前",
                            placeholder = DuelNames.PLAYER_1,
                            modifier = Modifier.weight(1f)
                        )
                        AppTextField(
                            value = nameB,
                            onValueChange = { nameB = it.limitedTo(DuelNames.MAX_LENGTH) },
                            label = "2人目の名前",
                            placeholder = DuelNames.PLAYER_2,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            SectionCard(title = "先攻") {
                FlowRowSimple {
                    ChoiceChip(shownA, selected = firstPlayer == 0) { firstPlayer = 0 }
                    ChoiceChip(shownB, selected = firstPlayer == 1) { firstPlayer = 1 }
                    ChoiceChip("ランダム", selected = firstPlayer == null) { firstPlayer = null }
                }
            }

            SectionCard(title = "デッキ") {
                SetupDeckField("${shownA}のデッキ", deckA, library) { picking = 0 }
                SetupDeckField("${shownB}のデッキ", deckB, library) { picking = 1 }
            }

            RulesLink { nav.openHelp(HelpTopic.RULES) }
        }
    }

    picking?.let { who ->
        val current = if (who == 0) deckA else deckB
        AppSheet(
            onDismiss = { picking = null },
            title = "デッキを選ぶ",
            subtitle = "${if (who == 0) shownA else shownB}が使うデッキ",
            contentSpacing = Space.sm
        ) { close ->
            // 使えないデッキも並べ、理由を添える（黙って消えていると、なぜ選べないのか分からない。lib-09）。
            library.decks.forEach { deck ->
                val summary = library.deckSummary(deck)
                ListRow(
                    title = deck.name.ifBlank { "名前なし" },
                    supporting = if (summary.ready) summary.line else summary.status,
                    tags = if (summary.ready) null else {
                        { Tag("選べません", color = Danger) }
                    },
                    selected = deck.id == current?.id,
                    onClickLabel = "このデッキにする",
                    onClick = if (!summary.ready) null else {
                        {
                            if (who == 0) deckAId = deck.id else deckBId = deck.id
                            close()
                        }
                    }
                )
            }
        }
    }
}

/** デュエルの準備の、デッキの欄。押すとデッキの一覧が開く。下に枚数と内訳を出す。 */
@Composable
private fun SetupDeckField(label: String, deck: Deck?, library: Library, onClick: () -> Unit) {
    SelectField(
        label = label,
        valueText = deck?.name?.ifBlank { "名前なし" },
        supporting = deck?.let { library.deckSummary(it).line },
        onClick = onClick
    )
}

/** 遊び方の「ルール」の章への入口（以前は、この画面に6行のルールを書いていた）。 */
@Composable
private fun RulesLink(onClick: () -> Unit) {
    // 印の左の端を、上の箱の中身とそろえる。
    TextAction(
        "ルールを確かめる",
        Modifier
            .padding(start = Space.lg)
            .flushStart(),
        icon = Icons.AutoMirrored.Rounded.HelpOutline,
        onClick = onClick
    )
}

/** 先頭から [max] 文字まで（絵文字などを途中で切らない）。 */
private fun String.limitedTo(max: Int): String =
    if (codePointCount(0, length) <= max) this else substring(0, offsetByCodePoints(0, max))
