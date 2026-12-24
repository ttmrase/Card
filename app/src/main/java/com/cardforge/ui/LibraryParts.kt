package com.cardforge.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.CardSearchIndex
import com.cardforge.data.CardSort
import com.cardforge.data.LibraryRepository
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import com.cardforge.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// ===========================================================================
// 一覧の画面（カード・デッキ・属性など）で共通に使うもの
//
//   UndoOffer             … 消した・取り込んだあとの「元に戻す」付きの知らせ
//   rememberCardSearchIndex … 検索の索引（名前・効果の文・属性・種族・カテゴリ・種類）
//   CardFilterChips       … 種類・トークン・カテゴリの絞り込み（横に送れる1行）
//   CardResultLine        … 「3枚 / 全20枚・解除」と、並び順
//   CardThumbButton       … 押すとカードの内容が出る、行の左の絵
// ===========================================================================

// ---------------------------------------------------------------------------
// 元に戻す
// ---------------------------------------------------------------------------

/**
 * 消す操作や取り込みのあとの「元に戻す」付きの知らせ。操作のすぐあとに [offer] を呼ぶ。
 *
 * 文は保存の側が作ったもの（[LibraryRepository.undoMessage]。「カード「X」を削除しました（デッキ1個から…）。」）。
 * 「元に戻す」を押すと、操作の前とまったく同じ状態に戻る（[LibraryRepository.undo]）。出すのは1回だけ:
 * 知らせが時間で消えたら、控えも捨てる（消したカードの絵は、そこで片付けてよくなる）。
 */
@Stable
class UndoOffer internal constructor(
    private val repository: LibraryRepository,
    private val snack: SnackbarHostState,
    private val scope: CoroutineScope,
    private val feedback: Feedback
) {
    /** いちばん新しい知らせの番号。前の知らせが後から「消えた」と言ってきても、新しい控えを捨てないために数える。 */
    private var latest = 0

    /** 直前の操作を知らせ、「元に戻す」を出す。戻せるものが無ければ何もしない。 */
    fun offer() {
        val message = repository.undoMessage ?: return
        // この知らせが戻す操作の控え。文ではなく、控えそのもので見分ける（同じ文になる操作が続いても取り違えない）。
        val record = repository.undoToken
        val mine = ++latest
        scope.launch {
            if (snack.showMessage(message, "元に戻す", UndoMillis)) {
                if (repository.undo(record)) {
                    feedback.sound(Sfx.UI_CONFIRM)
                    snack.showMessage("元に戻しました。")
                } else {
                    // 知らせが出ている間に、ほかの変更が入った（戻すと、その変更まで消えてしまう）。
                    snack.showMessage("ほかの変更をしたあとなので、元に戻せませんでした。")
                }
            } else if (mine == latest) {
                repository.forgetUndo(record)
            }
        }
    }

    private companion object {
        /** 「元に戻す」を出しておく長さ。消したものを思い直すには、ふつうの知らせ（5秒）では短い。 */
        const val UndoMillis = 8000L
    }
}

/** この画面の知らせの置き場 [snack] に「元に戻す」を出す係。 */
@Composable
fun rememberUndoOffer(repository: LibraryRepository, snack: SnackbarHostState): UndoOffer {
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    return remember(repository, snack, feedback) { UndoOffer(repository, snack, scope, feedback) }
}

// ---------------------------------------------------------------------------
// 検索と絞り込み
// ---------------------------------------------------------------------------

/**
 * カードの検索の索引（data/CardSearch.kt）。名前のほか、効果の文・属性・種族・カテゴリ・種類でも見つかる。
 * カードを1枚保存しただけなら、変わったカードの分だけを作り直す。
 * 使い方: `val index = rememberCardSearchIndex(library.cards, library.master)` → `index.matches(card, query)`
 */
@Composable
internal fun rememberCardSearchIndex(cards: List<CardDef>, master: MasterData): CardSearchIndex {
    val last = remember { arrayOfNulls<CardSearchIndex>(1) }
    return remember(cards, master) {
        (last[0]?.updated(cards, master) ?: CardSearchIndex(cards, master)).also { last[0] = it }
    }
}

/** 検索欄の案内の文。カード一覧とデッキ編集で同じ言い方にする。 */
internal const val CardSearchHint = "名前・効果・種族で検索"

/**
 * 種類・トークン・カテゴリの絞り込み。横に送れる1行に並べる（折り返して何段にもなると、一覧が下へ押し出される。lib-06）。
 *
 * - 「すべて」は種類とトークンの絞り込みを外す。種類のチップは、もう一度押すと外れる。
 * - [showTokens] が null でなければ「トークン」のチップを出す（トークンだけを並べる切り替え）。
 * - カテゴリは1つのチップにまとめ、押すと一覧のシートが開く（カテゴリが増えても行が伸びない）。
 * - [leading] は先頭に置く画面ごとのチップ（デッキ編集の「入れたカードだけ」）。
 */
@Composable
internal fun CardFilterChips(
    kind: CardKind?,
    onKind: (CardKind?) -> Unit,
    categories: List<NamedEntry>,
    categoryId: String?,
    onCategory: (String?) -> Unit,
    modifier: Modifier = Modifier,
    showTokens: Boolean? = null,
    onTokens: (Boolean) -> Unit = {},
    leading: (@Composable RowScope.() -> Unit)? = null
) {
    var pickingCategory by remember { mutableStateOf(false) }
    val category = categories.firstOrNull { it.id == categoryId }
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Space.lg),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leading?.invoke(this)
        ChoiceChip("すべて", selected = kind == null && showTokens != true) {
            onKind(null)
            onTokens(false)
        }
        CardKind.all.forEach { k ->
            ChoiceChip(k.label, selected = kind == k && showTokens != true, color = kindColor(k)) {
                onKind(if (kind == k) null else k)
                onTokens(false)
            }
        }
        if (showTokens != null) {
            ChoiceChip("トークン", selected = showTokens, color = Gold) {
                onTokens(!showTokens)
                onKind(null)
            }
        }
        // カテゴリを1つも作っていなければ出さない。
        if (categories.isNotEmpty()) {
            // 押すと一覧が開くことを、終わりの「▾」で示す。
            ChoiceChip(
                text = (category?.let { "「${it.name}」" } ?: "カテゴリ") + " ▾",
                selected = category != null,
                color = Gold
            ) { pickingCategory = true }
        }
    }
    if (pickingCategory) {
        PickerSheet(
            title = "カテゴリで絞り込む",
            items = listOf<NamedEntry?>(null) + categories,
            selected = category,
            itemLabel = { it?.let { entry -> "「${entry.name}」" } ?: "すべてのカテゴリ" },
            onDismiss = { pickingCategory = false }
        ) { onCategory(it?.id) }
    }
}

/**
 * 一覧の上の1行。左に「3枚 / 全20枚」と（絞り込んでいれば）「解除」、右に並び順。
 * 並び順を押すと選ぶシートが開く（[CardSort]。選んだ順は設定に残すのは呼ぶ側）。
 */
@Composable
internal fun CardResultLine(
    shown: Int,
    total: Int,
    filtered: Boolean,
    onClear: () -> Unit,
    sort: CardSort,
    onSort: (CardSort) -> Unit,
    modifier: Modifier = Modifier
) {
    var pickingSort by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = Space.lg, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (filtered) "${shown}枚 / 全${total}枚" else "${total}枚",
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = OnSurfaceVariant
        )
        if (filtered) TextAction("解除", onClick = onClear)
        Spacer(Modifier.weight(1f))
        TextAction(
            sort.label,
            Modifier.semantics { contentDescription = "並び順：${sort.label}" },
            icon = Icons.AutoMirrored.Rounded.Sort
        ) { pickingSort = true }
    }
    if (pickingSort) {
        PickerSheet(
            title = "並び順",
            items = CardSort.entries.toList(),
            selected = sort,
            itemLabel = { it.label },
            onDismiss = { pickingSort = false },
            onSelect = onSort
        )
    }
}

// ---------------------------------------------------------------------------
// 行の左の絵
// ---------------------------------------------------------------------------

/**
 * 行の左に置く小さなカードの絵。押すとカードの内容を確かめられる（行そのものを押したときの動きとは別。lib-15）。
 * 絵は飾りで読み上げないので、押す先としての名前（「〜の内容を見る」）をここで付ける。
 */
@Composable
internal fun CardThumbButton(
    card: CardDef,
    size: ThumbSize = ThumbSize.M,
    master: MasterData? = LocalMasterData.current,
    onClick: () -> Unit
) {
    Box(
        Modifier
            // 絵札と同じ角で切り抜く（これより丸いと、絵札の縁が四隅だけ欠ける）。
            .clip(ThumbShape)
            .clickable(role = Role.Button, onClickLabel = "内容を見る", onClick = onClick)
            .semantics { contentDescription = "「${card.name}」の内容を見る" }
    ) {
        CardThumb(card, size, master = master)
    }
}

/** 一覧のいちばん下の余白。右下の丸いボタンが、最後の行の操作に重ならないようにする。 */
internal val ListEndSpace = 88.dp

/**
 * 一覧のいちばん下に置く余白。ふだんは [base]。
 *
 * お知らせ（「元に戻す」など）が出ている間は、その高さの分だけ増やす。お知らせは一覧の上に重なるので、増やさないと、
 * いちばん下の行は、いっぱいまで送ってもお知らせの下に隠れたままになる。
 */
@Composable
internal fun ListEnd(snack: SnackbarHostState, base: Dp = ListEndSpace) {
    // お知らせの高さは、文の長さ（消したものの名前）と文字の大きさで、1行から6行分まで変わる。測った高さをそのまま使う。
    val room = with(LocalDensity.current) { LocalSnackbarHeight.current.intValue.toDp() }
    val extra by animateDpAsState(
        targetValue = if (snack.currentSnackbarData != null) room else 0.dp,
        animationSpec = tween(Motion.Base, easing = Motion.Enter),
        label = "listEnd"
    )
    Spacer(Modifier.height(base + extra))
}
