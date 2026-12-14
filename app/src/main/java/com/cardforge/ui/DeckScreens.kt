package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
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
import com.cardforge.audio.Sfx
import com.cardforge.data.DuelNames
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.data.SetupChoice
import com.cardforge.data.deckSummary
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
import com.cardforge.ui.theme.OnSurfaceVariant
import com.cardforge.ui.theme.Space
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
                Text(
                    if (versusAi) "相手の手番は自動で進みます。"
                    else "1台の端末を回して、お互いのターンを手動で操作します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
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
    TextAction("ルールを確かめる", icon = Icons.AutoMirrored.Rounded.HelpOutline, onClick = onClick)
}

/** 先頭から [max] 文字まで（絵文字などを途中で切らない）。 */
private fun String.limitedTo(max: Int): String =
    if (codePointCount(0, length) <= max) this else substring(0, offsetByCodePoints(0, max))
