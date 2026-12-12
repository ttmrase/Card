package com.cardforge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.data.reportWithNotes
import kotlinx.coroutines.launch
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import androidx.compose.ui.platform.LocalContext
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.Surface1
import com.cardforge.ui.theme.Gold

@Composable
fun CardListScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onCreate: () -> Unit
) {
    val library = repository.library
    // 検索の文字と絞り込みは、ほかの画面（カードの編集など）へ行って戻ったときや、アプリが裏で終了されたときにも残す。
    var query by rememberSaveable { mutableStateOf("") }
    var kindFilter by rememberSaveable { mutableStateOf<CardKind?>(null) }
    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var showTokens by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<CardDef?>(null) }
    var preview by remember { mutableStateOf<CardDef?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var exportSelection by remember { mutableStateOf<ExchangeSelection?>(null) }
    var choosingExport by remember { mutableStateOf(false) }
    // 取り込む前の下見（readImportFile → planImport）。選ぶダイアログにはそのファイルの中身を出す。
    var importPlan by remember { mutableStateOf<com.cardforge.data.ImportPlan?>(null) }
    var importSelection by remember { mutableStateOf<ExchangeSelection?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 書き出しは端末のファイルとして保存する。イラストも埋め込まれる。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val selection = exportSelection
        exportSelection = null
        if (uri == null || selection == null) return@rememberLauncherForActivityResult
        message = runCatching {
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
        }.getOrElse { SaveMessages.EXPORT_FAILED }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // まず中身を読んで（大きさ・入れ子の深さに上限のある読み方。上限を超えたらそう言う）、何を取り込むか選ばせる。
        runCatching {
            val read = context.contentResolver.openInputStream(uri)?.use { com.cardforge.data.readImportText(it) }
            val text = read?.getOrNull()
            if (text == null) {
                message = com.cardforge.data.importReadFailureMessage(read?.exceptionOrNull())
                return@runCatching
            }
            repository.planImport(text).fold(
                onSuccess = { importPlan = it },
                onFailure = { message = com.cardforge.data.importReadFailureMessage(it) }
            )
        }.onFailure { message = "取り込みに失敗しました。" }
    }

    // トークンは普段は伏せておき、「トークン」を選んだときだけ並べる。
    val visible = library.cards.filter { card ->
        card.isToken == showTokens &&
            (kindFilter == null || card.kind == kindFilter) &&
            (categoryFilter == null || categoryFilter in card.categoryIds) &&
            (query.isBlank() || card.name.contains(query, ignoreCase = true))
    }

    ScreenScaffold(
        title = "カード (${library.cards.size})",
        onBack = onBack,
        actions = {
            IconButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                Icon(Icons.Default.FileUpload, contentDescription = "インポート")
            }
            IconButton(onClick = { choosingExport = true }) {
                Icon(Icons.Default.FileDownload, contentDescription = "エクスポート")
            }
        },
        floatingAction = {
            FloatingActionButton(onClick = onCreate) {
                Icon(Icons.Default.Add, contentDescription = "カードを作成")
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("カード名で検索") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Chip("すべて", selected = kindFilter == null && !showTokens) {
                    kindFilter = null
                    showTokens = false
                }
                CardKind.all.forEach { kind ->
                    Chip(
                        text = kind.label,
                        selected = kindFilter == kind,
                        color = kindColor(kind)
                    ) {
                        kindFilter = if (kindFilter == kind) null else kind
                        showTokens = false
                    }
                }
                Chip("トークン", selected = showTokens, color = Gold) {
                    showTokens = !showTokens
                    kindFilter = null
                }
            }

            // カテゴリでの絞り込み。カテゴリを1つも作っていなければ出さない。
            if (library.master.categories.isNotEmpty()) {
                FlowRowSimple(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Chip("カテゴリ：すべて", selected = categoryFilter == null) {
                        categoryFilter = null
                    }
                    library.master.categories.forEach { entry ->
                        Chip(
                            text = "「${entry.name}」",
                            selected = categoryFilter == entry.id,
                            color = Gold
                        ) {
                            categoryFilter = if (categoryFilter == entry.id) null else entry.id
                        }
                    }
                }
            }

            if (showTokens) {
                Text(
                    "トークンはデッキに入れられません。" +
                        "効果の「トークンを特殊召喚する」から出して使います。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            if (visible.isEmpty()) {
                EmptyHint(
                    if (showTokens)
                        "トークンがありません。右下のボタンから作り、" +
                            "「召喚のしかた」で「トークンにする」を選んでください。"
                    else "カードがありません。右下のボタンから作成できます。"
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(visible, key = { it.id }) { card ->
                        CardRow(
                            card = card,
                            summary = EffectTextRenderer.summary(card, library.master),
                            onClick = { onEdit(card.id) },
                            onLongClick = { preview = card },
                            onDuplicate = { repository.duplicateCard(card.id) },
                            onDelete = { pendingDelete = card }
                        )
                    }
                    item { Spacer(Modifier.height(72.dp)) }
                }
            }
        }
    }

    if (choosingExport) {
        ExchangeSelectionDialog(
            title = "書き出す内容を選択",
            confirmLabel = "書き出す",
            cards = library.cards,
            decks = library.decks,
            master = library.master,
            onDismiss = { choosingExport = false },
            onConfirm = { selection ->
                choosingExport = false
                exportSelection = selection
                exportLauncher.launch("cardforge-cards.json")
            }
        )
    }

    importPlan?.let { plan ->
        ImportSelectionDialog(
            payload = plan.file.toExchange(),
            master = library.master,
            onDismiss = { importPlan = null },
            onConfirm = { selection ->
                importSelection = selection
                // 選んだものだけを、上書きで取り込む（これまでの importSelection と同じ扱い）。下見の後にライブラリが
                // 変わっていれば、applyImport が下見をやり直す。
                val summary = repository.applyImport(
                    plan,
                    com.cardforge.data.ImportChoices(selectedCards = selection.cardIds, selectedDecks = selection.deckIds)
                )
                importPlan = null
                // 端末のファイルに書けたのを確かめてから知らせる。取り込みをやめたとき（絵を書けなかった）はその理由を、
                // 取り込めたときは結果と下見の知らせ（読めなかったカード・付けなかった絵など）を出す。
                scope.launch {
                    message = summary.reportWithNotes(repository.awaitSaved(), plan.notes)
                }
            }
        )
    }

    preview?.let { card ->
        CardPreviewDialog(
            card = card,
            master = library.master,
            onDismiss = { preview = null }
        )
    }

    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            title = { Text("お知らせ") },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } }
        )
    }

    pendingDelete?.let { card ->
        ConfirmDialog(
            title = "カードを削除",
            message = "「${card.name}」を削除します。このカードを使っているデッキからも取り除かれます。",
            confirmLabel = "削除",
            onConfirm = {
                repository.deleteCard(card.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
private fun CardRow(
    card: CardDef,
    summary: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .tapOrHold(onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(containerColor = Surface1)
    ) {
        Row(
            Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArt(
                imagePath = card.imagePath,
                kind = card.kind,
                seed = card.id,
                modifier = Modifier.size(width = 48.dp, height = 64.dp)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(card.name, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(card.kind.label, selected = true, color = kindColor(card.kind))
                    if (card.hasEffect) Chip("効果")
                    if (card.hasContinuous) Chip("永続")
                }
            }
            IconButton(onClick = onDuplicate) {
                Icon(Icons.Default.ContentCopy, contentDescription = "複製")
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "削除",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
