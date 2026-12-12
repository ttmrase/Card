package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cardforge.data.DuelNames
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.data.duelReadyDecks
import com.cardforge.data.hasUnsavedChangesFrom
import com.cardforge.data.noUsableDeckHint
import com.cardforge.data.playablePart
import com.cardforge.data.resolveSetup
import com.cardforge.data.whyCannotAdd
import com.cardforge.data.withinCopyLimit
import com.cardforge.data.withOneLess
import com.cardforge.data.withOneMore
import com.cardforge.model.*
import androidx.compose.ui.platform.LocalContext
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.Danger
import com.cardforge.ui.theme.Gold
import com.cardforge.ui.theme.Surface1

@Composable
fun DeckListScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onCreate: () -> Unit
) {
    val library = repository.library
    var pendingDelete by remember { mutableStateOf<Deck?>(null) }
    var exporting by remember { mutableStateOf<Deck?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    // デッキと、そのデッキが使っているカードだけを書き出す。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val deck = exporting
        exporting = null
        if (uri == null || deck == null) return@rememberLauncherForActivityResult
        message = runCatching {
            val text = repository.exportDeck(deck)
            // 書き出し先を開けなかったら（null）、何も書けていないので失敗として知らせる。
            val output = context.contentResolver.openOutputStream(uri) ?: error("書き出し先を開けない")
            output.use { it.write(text.toByteArray()) }
            "「${deck.name}」を書き出しました。"
        }.getOrElse { SaveMessages.EXPORT_FAILED }
    }

    ScreenScaffold(
        title = "デッキ",
        onBack = onBack,
        floatingAction = {
            FloatingActionButton(onClick = onCreate) {
                Icon(Icons.Default.Add, contentDescription = "デッキを作成")
            }
        }
    ) { padding ->
        if (library.decks.isEmpty()) {
            Box(Modifier.padding(padding)) {
                EmptyHint("デッキがありません。右下のボタンから作成できます。")
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(library.decks, key = { it.id }) { deck ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onEdit(deck.id) },
                        colors = CardDefaults.cardColors(containerColor = Surface1)
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(deck.name, fontWeight = FontWeight.Bold)
                                Text(
                                    "${deck.size}枚" +
                                        if (deck.size < DeckRules.MIN_SIZE) "（${DeckRules.MIN_SIZE}枚以上必要）" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (deck.size < DeckRules.MIN_SIZE) Danger
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = {
                                exporting = deck
                                exportLauncher.launch("cardforge-${deck.name}.json")
                            }) {
                                Icon(Icons.Default.FileDownload, contentDescription = "書き出す")
                            }
                            IconButton(onClick = { pendingDelete = deck }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "削除",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }

    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            title = { Text("お知らせ") },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } }
        )
    }

    pendingDelete?.let { deck ->
        ConfirmDialog(
            title = "デッキを削除",
            message = "「${deck.name}」を削除します。",
            confirmLabel = "削除",
            onConfirm = {
                repository.deleteDeck(deck.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
fun DeckEditScreen(
    repository: LibraryRepository,
    deckId: String?,
    onBack: () -> Unit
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
    var preview by remember { mutableStateOf<CardDef?>(null) }

    val counts = deck.cardIds.groupingBy { it }.eachCount()
    // 名前ごとの枚数（同名カードは3枚まで。別に作った同じ名前のカードも合わせて数える）。
    val namedCounts = remember(deck, library.cards) {
        val names = library.cards.associate { it.id to it.name }
        deck.cardIds.mapNotNull { names[it] }.groupingBy { it }.eachCount()
    }
    // トークンはデッキに入れられない。
    val visible = library.cards.filter { card ->
        !card.isToken &&
            (kindFilter == null || card.kind == kindFilter) &&
            (categoryFilter == null || categoryFilter in card.categoryIds) &&
            (query.isBlank() || card.name.contains(query, ignoreCase = true))
    }

    fun add(cardId: String) {
        // 同じカードは3枚まで、デッキは60枚まで（入れられない理由は data/DeckCheck.kt の whyCannotAdd）。
        if (library.whyCannotAdd(deck, cardId) != null) return
        deck = deck.withOneMore(cardId)
    }

    fun remove(cardId: String) {
        deck = deck.withOneLess(cardId)
    }

    preview?.let { card ->
        CardPreviewDialog(card = card, master = master, onDismiss = { preview = null })
    }

    fun save() {
        repository.upsertDeck(deck)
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
        title = "デッキ編集",
        onBack = ::leave,
        actions = {
            IconButton(onClick = { save() }) {
                Icon(Icons.Default.Check, contentDescription = "保存", tint = Gold)
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = deck.name,
                    onValueChange = { deck = deck.copy(name = it) },
                    label = { Text("デッキ名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "${deck.size} / ${DeckRules.MAX_SIZE}枚" +
                        "（${DeckRules.MIN_SIZE}枚以上・同名カードは${DeckRules.MAX_COPIES}枚まで）",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (deck.size < DeckRules.MIN_SIZE) Danger else Gold
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("カードを検索") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRowSimple {
                    Chip("すべて", selected = kindFilter == null) { kindFilter = null }
                    CardKind.all.forEach { kind ->
                        Chip(kind.label, selected = kindFilter == kind, color = kindColor(kind)) {
                            kindFilter = if (kindFilter == kind) null else kind
                        }
                    }
                }
                // カテゴリでの絞り込み。カテゴリを1つも作っていなければ出さない。
                if (master.categories.isNotEmpty()) {
                    FlowRowSimple {
                        Chip("カテゴリ：すべて", selected = categoryFilter == null) {
                            categoryFilter = null
                        }
                        master.categories.forEach { entry ->
                            Chip(
                                text = "「${entry.name}」",
                                selected = categoryFilter == entry.id,
                                color = Gold
                            ) {
                                categoryFilter =
                                    if (categoryFilter == entry.id) null else entry.id
                            }
                        }
                    }
                }
            }

            if (library.cards.isEmpty()) {
                EmptyHint("カードがありません。先にカードを作成してください。")
            } else if (visible.isEmpty()) {
                EmptyHint("絞り込みに当てはまるカードがありません。")
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visible, key = { it.id }) { card ->
                        DeckCardRow(
                            card = card,
                            count = counts[card.id] ?: 0,
                            canAdd = (namedCounts[card.name] ?: 0) < DeckRules.MAX_COPIES,
                            summary = EffectTextRenderer.summary(card, master),
                            onAdd = { add(card.id) },
                            onRemove = { remove(card.id) },
                            onPreview = { preview = card }
                        )
                    }
                }
            }
        }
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

@Composable
private fun DeckCardRow(
    card: CardDef,
    count: Int,
    /** ＋ を押せるか（同名カードを合わせて3枚まで）。 */
    canAdd: Boolean = count < DeckRules.MAX_COPIES,
    summary: String,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    onPreview: () -> Unit
) {
    Card(
        // タップで1枚追加、長押しで効果を確認できる。
        modifier = Modifier
            .fillMaxWidth()
            .tapOrHold(onClick = onAdd, onLongClick = onPreview),
        colors = CardDefaults.cardColors(containerColor = Surface1)
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CardArt(
                imagePath = card.imagePath,
                kind = card.kind,
                seed = card.id,
                modifier = Modifier.size(width = 38.dp, height = 52.dp)
            )
            Column(Modifier.weight(1f)) {
                Text(card.name, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRemove, enabled = count > 0) {
                Icon(Icons.Default.Remove, contentDescription = "1枚減らす")
            }
            Text(
                "$count",
                fontWeight = FontWeight.Bold,
                color = if (count > 0) Gold else MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(onClick = onAdd, enabled = canAdd) {
                Icon(Icons.Default.Add, contentDescription = "1枚増やす")
            }
        }
    }
}

@Composable
fun DuelSetupScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onStart: (DuelConfig) -> Unit
) {
    val library = repository.library
    // デュエルに使えるデッキ（20〜60枚、同じカードは3枚まで、もう無いカードとトークンが入っていない）。
    val usable = library.duelReadyDecks()
    // 前回の設定から始める。消されたデッキや使えなくなったデッキは、使える最初のデッキにする（lib-09）。
    val start = remember { library.resolveSetup(repository.settings.lastSetup) }

    var deckA by remember { mutableStateOf(start.deckA) }
    var deckB by remember { mutableStateOf(start.deckB) }
    // 対戦相手と先攻は、遊び方の画面などへ行って戻ったときにも残す（デッキの選択は、デッキが変わりうるので前回の設定から選び直す）。
    var versusAi by rememberSaveable { mutableStateOf(start.versusAi) }
    // 0 = プレイヤー1、1 = 相手、null = ランダム。
    var firstPlayer by rememberSaveable { mutableStateOf(start.firstPlayer) }

    ScreenScaffold(title = "デュエル準備", onBack = onBack) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (usable.isEmpty()) {
                // デッキがあるのに使えないときは、デッキごとに理由を言う（data/DeckCheck.kt noUsableDeckHint）。
                EmptyHint(library.noUsableDeckHint())
                return@Column
            }

            SectionCard(title = "対戦形式") {
                FlowRowSimple {
                    Chip("AIと対戦", selected = versusAi) { versusAi = true }
                    Chip("2人で交代（同じ端末）", selected = !versusAi) { versusAi = false }
                }
                Text(
                    if (versusAi) "相手の手番は自動で進みます。"
                    else "1台の端末を回して、お互いのターンを手動で操作します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "先攻",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRowSimple {
                    Chip(if (versusAi) "自分" else "プレイヤー1", selected = firstPlayer == 0) { firstPlayer = 0 }
                    Chip(if (versusAi) "AI" else "プレイヤー2", selected = firstPlayer == 1) { firstPlayer = 1 }
                    Chip("ランダム", selected = firstPlayer == null) { firstPlayer = null }
                }
            }

            SectionCard(title = "デッキ選択") {
                Dropdown(
                    label = if (versusAi) "自分" else "プレイヤー1",
                    items = usable,
                    selected = deckA,
                    itemLabel = { "${it.name}（${it.size}枚）" }
                ) { deckA = it }

                Dropdown(
                    label = if (versusAi) "AI" else "プレイヤー2",
                    items = usable,
                    selected = deckB,
                    itemLabel = { "${it.name}（${it.size}枚）" }
                ) { deckB = it }
            }

            SectionCard(title = "ルール") {
                Text(
                    listOf(
                        "・お互いのライフは8000ポイント。",
                        "・相手フィールドにモンスターがいる限り直接攻撃はできない。",
                        "・レベル5〜6の召喚は1体、7以上は2体のリリースが必要。",
                        "・魔法カードは自分のターンのみ発動できる。",
                        "・罠カードは伏せたターンには発動できない。",
                        "・デッキが尽きたプレイヤーは敗北する。"
                    ).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.weight(1f))

            Button(
                onClick = {
                    val a = deckA ?: return@Button
                    val b = deckB ?: return@Button
                    val choice = start.copy(versusAi = versusAi, firstPlayer = firstPlayer, deckA = a, deckB = b)
                    // 次に開いたときのために覚えておく。
                    repository.updateSettings { it.copy(lastSetup = choice.toLastSetup()) }
                    // 2人で交代するときは「1P」「2P」（デュエル画面で見分けられる短い名前。lib-21）。
                    val (nameA, nameB) = DuelNames.resolve(versusAi, choice.nameA, choice.nameB)
                    onStart(
                        DuelConfig(
                            deckAId = a.id,
                            deckBId = b.id,
                            playerAName = nameA,
                            playerBName = nameB,
                            versusAi = versusAi,
                            firstPlayer = firstPlayer
                        )
                    )
                },
                enabled = deckA != null && deckB != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("デュエル開始")
            }
        }
    }
}
