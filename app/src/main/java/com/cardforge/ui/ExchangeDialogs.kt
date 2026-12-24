package com.cardforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.cardforge.data.AddedForExport
import com.cardforge.data.CardImport
import com.cardforge.data.ConflictChoice
import com.cardforge.data.DeckImport
import com.cardforge.data.ImportChoices
import com.cardforge.data.ImportPlan
import com.cardforge.data.ImportStatus
import com.cardforge.data.masterAfter
import com.cardforge.data.outcome
import com.cardforge.model.CardDef
import com.cardforge.model.Deck
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

/** 書き出しで選んだ範囲。 */
data class ExchangeSelection(val cardIds: Set<String>, val deckIds: Set<String>)

/**
 * 書き出すカードとデッキを選ぶシート。最初は全部が選ばれている。
 * デッキを選ぶと、そのデッキが使っているカードも選ばれる。
 *
 * [autoAdded] は、選んだもののほかに自動で入るカード（効果で出すトークンなど）を調べる関数
 * （`{ cards, decks -> repository.exportContents(cards, decks).added }`）。渡すと、その枚数と理由をボタンの上に出す。
 * [effectsCarried] は、その選び方で一緒に入る保存した効果の数を調べる関数
 * （`{ cards, decks -> repository.effectsInExport(cards, decks).size }`。全部を選んだときだけ入る）。渡すと、その数も出す。
 */
@Composable
fun ExchangeSelectionDialog(
    title: String,
    confirmLabel: String,
    cards: List<CardDef>,
    decks: List<Deck>,
    master: MasterData,
    onDismiss: () -> Unit,
    onConfirm: (ExchangeSelection) -> Unit,
    autoAdded: ((List<CardDef>, List<Deck>) -> List<AddedForExport>)? = null,
    effectsCarried: ((List<CardDef>, List<Deck>) -> Int)? = null
) {
    val selectedCards = remember { mutableStateListOf<String>().apply { addAll(cards.map { it.id }) } }
    val selectedDecks = remember { mutableStateListOf<String>().apply { addAll(decks.map { it.id }) } }
    var preview by remember { mutableStateOf<CardDef?>(null) }

    fun toggleDeck(deck: Deck) {
        if (deck.id in selectedDecks) {
            selectedDecks.remove(deck.id)
        } else {
            selectedDecks.add(deck.id)
            // デッキに入っているカードは一緒に選んでおく。
            deck.cardIds.distinct().forEach { if (it !in selectedCards) selectedCards.add(it) }
        }
    }

    fun toggleCard(card: CardDef) {
        if (card.id in selectedCards) selectedCards.remove(card.id) else selectedCards.add(card.id)
    }

    val all = selectedCards.size == cards.size && selectedDecks.size == decks.size
    // 選んでいなくても一緒に入るカード（効果で出すトークン、選んだデッキのカードなど）。
    val added = remember(autoAdded, selectedCards.toList(), selectedDecks.toList()) {
        val chosenCards = cards.filter { it.id in selectedCards }
        val chosenDecks = decks.filter { it.id in selectedDecks }
        autoAdded?.invoke(chosenCards, chosenDecks).orEmpty()
    }
    // 一緒に入る保存した効果の数（カードとデッキを全部選んだときだけ）。
    val carriedEffects = remember(effectsCarried, selectedCards.toList(), selectedDecks.toList()) {
        val chosenCards = cards.filter { it.id in selectedCards }
        val chosenDecks = decks.filter { it.id in selectedDecks }
        effectsCarried?.invoke(chosenCards, chosenDecks) ?: 0
    }

    AppSheet(
        onDismiss = onDismiss,
        title = title,
        dismissOnOutsideTap = false,
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        bottomAction = { close ->
            OutlineButton("やめる") { close() }
            PrimaryButton(
                confirmLabel,
                Modifier.weight(1f),
                enabled = selectedCards.isNotEmpty() || selectedDecks.isNotEmpty()
            ) { onConfirm(ExchangeSelection(selectedCards.toSet(), selectedDecks.toSet())) }
        }
    ) { _ ->
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                // 題の下・固定した行の上で、箱が横一文字に切れて見えないように。
                .scrollEdgeFade(listState, Surface1),
            state = listState,
            contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            if (decks.isNotEmpty()) {
                item(key = "#decks") {
                    ImportGroupTitle("デッキ", decks.size, "デッキを選ぶと、入っているカードも選ばれます。")
                }
                items(decks, key = { rowKey("deck", it.id) }) { deck ->
                    ImportCheckRow(
                        title = deck.name.ifBlank { "名前なし" },
                        supporting = "${deck.size}枚",
                        checked = deck.id in selectedDecks,
                        leading = null,
                        onLabel = "書き出す",
                        offLabel = "書き出さない",
                        onToggle = { toggleDeck(deck) }
                    )
                }
            }
            item(key = "#cards") {
                ImportGroupTitle("カード", cards.size, "絵を押すと、カードの内容を見られます。") {
                    TextAction(if (all) "すべて外す" else "すべて選ぶ", Modifier.flushEnd()) {
                        selectedCards.clear()
                        selectedDecks.clear()
                        if (!all) {
                            selectedCards.addAll(cards.map { it.id })
                            selectedDecks.addAll(decks.map { it.id })
                        }
                    }
                }
            }
            items(cards, key = { rowKey("card", it.id) }) { card ->
                ImportCheckRow(
                    title = card.name.ifBlank { "名前なし" },
                    supporting = null,
                    supportingContent = { CardSummaryText(EffectTextRenderer.summary(card, master)) },
                    checked = card.id in selectedCards,
                    leading = { CardThumbButton(card, ThumbSize.S, master) { preview = card } },
                    onLabel = "書き出す",
                    offLabel = "書き出さない",
                    onToggle = { toggleCard(card) }
                )
            }
        }

        // 書き出されるものの数。一覧を送っても見えるよう、ボタンのすぐ上に固定する。
        HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.sm),
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            Text(
                "カード ${selectedCards.size} / ${cards.size}　デッキ ${selectedDecks.size} / ${decks.size}",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = GoldBright
            )
            if (added.isNotEmpty()) {
                // 理由は、書き出す中身を決める側の文（「「石ころ遊び」の効果で出すトークン」など）。
                val first = added.first()
                EvenText(
                    "ほかに${added.size}枚が自動で入ります（「${first.card.name}」：${first.reason}" +
                        (if (added.size > 1) " など" else "") + "）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            }
            if (carriedEffects > 0) {
                EvenText(
                    "全部を選んでいるので、保存した効果${carriedEffects}個も入ります。",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            }
        }
    }

    preview?.let { card ->
        CardPreviewDialog(card = card, master = master, onDismiss = { preview = null })
    }
}

// ===========================================================================
// 取り込み: 下見 → 選ぶ → 結果
//
// ファイルを読んだら、書く前に下見（[ImportPlan]）を見せる。新しいカードは取り込むかどうかを、
// 上書きになるカード（手元に同じカードの、中身の違うものがある）は「上書き／両方残す／飛ばす」を、1枚ずつ選べる。
// 数え方・文・取り込みの中身は data/ImportPlan.kt と data/ImportPreview.kt（画面は選んだ内容を渡すだけ）。
// ===========================================================================

/** 3つの扱いの呼び名（チップに出す）。 */
private val ConflictChoice.label: String
    get() = when (this) {
        ConflictChoice.OVERWRITE -> "上書き"
        ConflictChoice.KEEP_BOTH -> "両方残す"
        ConflictChoice.SKIP -> "飛ばす"
    }

/** チップに並べる順（よく使う順）。 */
private val ConflictOrder = listOf(ConflictChoice.OVERWRITE, ConflictChoice.KEEP_BOTH, ConflictChoice.SKIP)

/**
 * 取り込みの下見のシート。[plan] の中身を、新しい・上書きになる・同じ、に分けて見せ、1枚ずつ扱いを選ばせる。
 * 「取り込む」を押すと、選んだ内容（[ImportChoices]）で [onConfirm] が呼ばれる。ここでは何も書かない。
 *
 * 途中で外側を触っても閉じない（選んだ内容が消えるので）。やめるときは「やめる」か右上の ✕。
 */
@Composable
fun ImportPreviewSheet(
    plan: ImportPlan,
    onDismiss: () -> Unit,
    onConfirm: (ImportChoices) -> Unit
) {
    // ファイルのカードの絵と要約は、取り込んだ後の属性・種族の一覧で引く（ID は貼り替え済み）。
    val names = remember(plan) { plan.masterAfter }
    val newCards = remember(plan) { plan.newCards }
    val conflictCards = remember(plan) { plan.conflictCards }
    val sameCards = remember(plan) { plan.sameCards }
    val newDecks = remember(plan) { plan.newDecks }
    val conflictDecks = remember(plan) { plan.conflictDecks }
    val sameDecks = remember(plan) { plan.decks.filter { it.status == ImportStatus.SAME } }
    // 足す属性などと、名前の書き方が違う手元の項目に合わせるもの（まったく同じ名前のものは、言うまでもないので出さない）。
    val masterLines = remember(plan) {
        plan.master.filter { it.existing == null || it.existing.name != it.incoming.name }.map { it.text }
    }

    // ファイルに入っている保存した効果のうち、取り込むと足されるもの（手元と同じものは除く）。
    val effectNames = remember(plan) { plan.effects.filter { it.status != ImportStatus.SAME }.map { it.incoming.name } }

    // 選んだ内容。新しいものは「取り込む」、上書きになるものは「上書き」から始める（これまでの取り込みと同じ動き）。
    val skippedNewCards = remember(plan) { mutableStateListOf<String>() }
    val skippedNewDecks = remember(plan) { mutableStateListOf<String>() }
    val cardChoices = remember(plan) { mutableStateMapOf<String, ConflictChoice>() }
    val deckChoices = remember(plan) { mutableStateMapOf<String, ConflictChoice>() }
    var preview by remember { mutableStateOf<CardDef?>(null) }

    val choices = ImportChoices(
        selectedCards = plan.cards.map { it.incoming.id }.filterNot { it in skippedNewCards }.toSet(),
        selectedDecks = plan.decks.map { it.incoming.id }.filterNot { it in skippedNewDecks }.toSet(),
        cards = cardChoices.toMap(),
        decks = deckChoices.toMap()
    )
    // この内容で取り込むと何が起きるか（本番と同じ計算を、何も書かずに通す）。
    val outcome = remember(plan, choices) { plan.outcome(choices) }

    AppSheet(
        onDismiss = onDismiss,
        title = "取り込む内容を選ぶ",
        dismissOnOutsideTap = false,
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        bottomAction = { close ->
            OutlineButton("やめる") { close() }
            PrimaryButton("取り込む", Modifier.weight(1f), enabled = outcome.changesSomething) { onConfirm(choices) }
        }
    ) { _ ->
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                // 題の下・固定した行の上で、箱が横一文字に切れて見えないように。
                .scrollEdgeFade(listState, Surface1),
            state = listState,
            contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            item(key = "#summary") {
                // ファイルの中身のまとめ（下見の側が作った文）。
                EvenText(
                    "このファイルには：${plan.summary}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurface
                )
            }
            // 鍵は番号にする。知らせの文は、同じものが2つあることがある（同じ名前のデッキが2つあり、どちらにも無いカードが
            // 入っている、など。文そのものを鍵にすると、同じ鍵が2つになって一覧が例外を投げる。レビュー RX-2）。
            items(plan.notes.size, key = { "#note-$it" }) { i ->
                InfoBanner(plan.notes[i], tone = BannerTone.Notice)
            }

            if (conflictCards.isNotEmpty()) {
                item(key = "#conflict-head") {
                    ImportGroupTitle(
                        "上書きになるカード",
                        conflictCards.size,
                        "手元に同じカードがあり、中身が違います。上書き＝ファイルの内容に替える／両方残す＝手元は残し、" +
                            "ファイルのカードを別の名前で足す／飛ばす＝取り込まない。"
                    )
                }
                if (conflictCards.size > 1) {
                    item(key = "#conflict-all") {
                        // まとめて同じ扱いにする。
                        FlowRowSimple {
                            ConflictOrder.forEach { choice ->
                                ActionChip("すべて${choice.label}", icon = null) {
                                    conflictCards.forEach { cardChoices[it.incoming.id] = choice }
                                }
                            }
                        }
                    }
                }
                items(conflictCards, key = { rowKey("card", it.incoming.id) }) { item ->
                    ConflictCardRow(
                        item = item,
                        names = names,
                        choice = cardChoices[item.incoming.id] ?: ConflictChoice.OVERWRITE,
                        onChoice = { cardChoices[item.incoming.id] = it },
                        onPreview = { preview = item.incoming }
                    )
                }
            }

            if (newCards.isNotEmpty()) {
                item(key = "#new-head") {
                    ImportGroupTitle("新しいカード", newCards.size, "手元に無いカードです。取り込まないものは、チェックを外します。") {
                        val allIn = skippedNewCards.isEmpty()
                        TextAction(if (allIn) "すべて外す" else "すべて選ぶ", Modifier.flushEnd()) {
                            skippedNewCards.clear()
                            if (allIn) skippedNewCards.addAll(newCards.map { it.incoming.id })
                        }
                    }
                }
                items(newCards, key = { rowKey("card", it.incoming.id) }) { item ->
                    val id = item.incoming.id
                    val taken = id !in skippedNewCards
                    ImportCheckRow(
                        title = item.incoming.name.ifBlank { "名前なし" },
                        // 同じ名前の別のカードが手元にあるときは、そう言う（同名カードは、デッキで合わせて3枚までと数える）。
                        supporting = null,
                        supportingContent = {
                            CardSummaryText(EffectTextRenderer.summary(item.incoming, names))
                            if (item.sameNameAs != null) {
                                EvenText(
                                    "手元に、同じ名前の別のカードがあります。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OnSurfaceVariant
                                )
                            }
                        },
                        checked = taken,
                        leading = { CardThumbButton(item.incoming, ThumbSize.S, names) { preview = item.incoming } },
                        onToggle = { if (taken) skippedNewCards.add(id) else skippedNewCards.remove(id) }
                    )
                }
            }

            if (conflictDecks.isNotEmpty()) {
                item(key = "#deck-conflict-head") {
                    ImportGroupTitle("上書きになるデッキ", conflictDecks.size, "手元に同じデッキがあり、中身が違います。")
                }
                items(conflictDecks, key = { rowKey("deck", it.incoming.id) }) { item ->
                    ConflictDeckRow(
                        item = item,
                        choice = deckChoices[item.incoming.id] ?: ConflictChoice.OVERWRITE,
                        onChoice = { deckChoices[item.incoming.id] = it }
                    )
                }
            }

            if (newDecks.isNotEmpty()) {
                item(key = "#deck-new-head") { ImportGroupTitle("新しいデッキ", newDecks.size, null) }
                items(newDecks, key = { rowKey("deck", it.incoming.id) }) { item ->
                    val id = item.incoming.id
                    val taken = id !in skippedNewDecks
                    ImportCheckRow(
                        title = item.incoming.name.ifBlank { "名前なし" },
                        supporting = "${item.incoming.size}枚",
                        checked = taken,
                        leading = null,
                        onToggle = { if (taken) skippedNewDecks.add(id) else skippedNewDecks.remove(id) }
                    )
                }
            }

            if (effectNames.isNotEmpty()) {
                // 全部を書き出したファイルには、保存した効果も入っている。ここでは1つずつは選ばせず、決まった扱いを言う
                // （1つずつ選ぶなら、「保存した効果」の画面の取り込みに、同じファイルを渡せる）。
                item(key = "#effects") {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ImportGroupTitle(
                            "保存した効果", effectNames.size,
                            "新しい効果は足します。同じ名前で中身の違う効果は、手元を残して別の名前で足します。手元と同じ効果は、何もしません。"
                        )
                        Text(sameNames(effectNames), style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                    }
                }
            }

            if (masterLines.isNotEmpty()) {
                item(key = "#master") {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ImportGroupTitle("属性・種族など", masterLines.size, null)
                        masterLines.forEach { line ->
                            EvenText("・$line", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                        }
                    }
                }
            }

            if (sameCards.isNotEmpty() || sameDecks.isNotEmpty()) {
                item(key = "#same") {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ImportGroupTitle("手元と同じなので、何もしないもの", sameCards.size + sameDecks.size, null)
                        Text(
                            sameNames(sameCards.map { it.incoming.name } + sameDecks.map { "デッキ「${it.incoming.name}」" }),
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }
            }
        }

        // これから起きること。一覧を送っても見えるよう、ボタンのすぐ上に固定する。
        HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.sm),
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            EvenText(
                outcome.line,
                style = MaterialTheme.typography.labelMedium,
                color = if (outcome.changesSomething) GoldBright else OnSurfaceVariant
            )
            outcome.deckNotes.forEach { note ->
                EvenText(note, style = MaterialTheme.typography.bodySmall, color = DangerText)
            }
        }
    }

    preview?.let { card ->
        CardPreviewDialog(card = card, master = names, onDismiss = { preview = null })
    }
}

/** 「A」「B」「C」ほか2件、のように、並べすぎない。 */
private fun sameNames(names: List<String>, max: Int = 6): String =
    names.take(max).joinToString("、") { if (it.startsWith("デッキ")) it else "「$it」" } +
        if (names.size > max) " ほか${names.size - max}件" else ""

/** まとまりの見出し（金）と件数、その下の説明。右に操作を1つ置ける。保存した効果の書き出し・取り込みでも使う。 */
@Composable
internal fun ImportGroupTitle(
    title: String,
    count: Int,
    explanation: String?,
    trailing: (@Composable () -> Unit)? = null
) {
    Column(Modifier.padding(top = Space.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$title（$count）",
                style = MaterialTheme.typography.titleSmall,
                color = Gold,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            trailing?.invoke()
        }
        if (explanation != null) {
            EvenText(explanation, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        }
    }
}

/** チェックで選ぶ行（取り込む新しいカード・デッキ、書き出すカード・デッキ・保存した効果）。行のどこを押しても切り替わる。 */
@Composable
internal fun ImportCheckRow(
    title: String,
    supporting: String?,
    checked: Boolean,
    leading: (@Composable () -> Unit)?,
    /** チェックが入っているとき・いないときの言い方（読み上げ用）。 */
    onLabel: String = "取り込む",
    offLabel: String = "取り込まない",
    /** 補足に、文ではなく部品を置くとき（カードの要約）。 */
    supportingContent: (@Composable () -> Unit)? = null,
    onToggle: () -> Unit
) {
    val tick = rememberTick()
    ListRow(
        title = title,
        supporting = supporting,
        supportingContent = supportingContent,
        leading = leading,
        trailing = {
            // チェックの箱は見た目だけ。押す先は行ひとつにする（箱と行で別々に読み上げられないように）。
            Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = Space.md))
        },
        titleMaxLines = 2,
        onClickLabel = if (checked) offLabel else onLabel,
        onClick = {
            tick()
            onToggle()
        },
        modifier = Modifier.semantics { stateDescription = if (checked) onLabel else offLabel }
    )
}

/** 上書きになるカードの行。何が変わるかの文（下見の側が作ったもの）と、3つの扱い。 */
@Composable
private fun ConflictCardRow(
    item: CardImport,
    names: MasterData,
    choice: ConflictChoice,
    onChoice: (ConflictChoice) -> Unit,
    onPreview: () -> Unit
) {
    ListCard(onClick = null) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardThumbButton(item.incoming, ThumbSize.S, names, onClick = onPreview)
                Spacer(Modifier.width(Space.md))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.incoming.name.ifBlank { "名前なし" },
                        style = MaterialTheme.typography.titleMedium,
                        color = OnSurface
                    )
                    CardSummaryText(EffectTextRenderer.summary(item.incoming, names))
                }
            }
            ChangeLines("上書きすると：", item.differences)
            ChoiceChipRow(
                items = ConflictOrder,
                selected = choice,
                itemLabel = { it.label },
                onSelect = onChoice
            )
        }
    }
}

/** 上書きになるデッキの行。 */
@Composable
private fun ConflictDeckRow(
    item: DeckImport,
    choice: ConflictChoice,
    onChoice: (ConflictChoice) -> Unit
) {
    ListCard(onClick = null) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(
                "デッキ「${item.incoming.name.ifBlank { "名前なし" }}」（${item.incoming.size}枚）",
                style = MaterialTheme.typography.titleMedium,
                color = OnSurface
            )
            ChangeLines("上書きすると：", item.differences)
            ChoiceChipRow(
                items = ConflictOrder,
                selected = choice,
                itemLabel = { it.label },
                onSelect = onChoice
            )
        }
    }
}

/** 上書きで変わることの文を、1行ずつ並べる。 */
@Composable
private fun ChangeLines(lead: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Column {
        Text(lead, style = MaterialTheme.typography.labelMedium, color = OnSurfaceVariant)
        lines.forEach { line ->
            EvenText("・$line", style = MaterialTheme.typography.bodySmall, color = OnSurface)
        }
    }
}

/**
 * 取り込んだあとの結果。[text] の1行目が結果、2行目からが知らせ（読めなかったカード・付けなかった絵など）。
 * [undoable] なら「元に戻す」を出す。
 */
class ImportResult(val text: String, val undoable: Boolean)

/** 取り込みの結果の窓。「元に戻す」を出すのは、ここの1回だけ。 */
@Composable
fun ImportResultDialog(
    result: ImportResult,
    onUndo: () -> Unit,
    onDismiss: () -> Unit
) {
    val lines = result.text.lines().filter { it.isNotBlank() }
    AppDialog(
        title = "取り込みの結果",
        onDismiss = onDismiss,
        buttons = {
            PrimaryButton("OK", Modifier.fillMaxWidth(), onClick = onDismiss)
            if (result.undoable) {
                TextAction("この取り込みを元に戻す", Modifier.fillMaxWidth(), onClick = onUndo)
            }
        }
    ) {
        EvenText(lines.firstOrNull().orEmpty(), style = MaterialTheme.typography.bodyLarge, color = OnSurface)
        lines.drop(1).forEach { note ->
            EvenText("・$note", style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
        }
    }
}
