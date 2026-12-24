package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cardforge.data.DeckProblem
import com.cardforge.data.DeckProblemKind
import com.cardforge.model.CardIssue
import com.cardforge.model.IssueTarget
import com.cardforge.model.SaveCheck
import com.cardforge.ui.theme.*

// ===========================================================================
// 確かめの一覧（カードやデッキを調べて見つかったことを、重さごとにまとめて見せる）
//
//   CheckList          … 見つかったことの一覧。重さごとに見出しを付けて並べる。行を押すと、その場所へ行ける。
//   CheckSummaryBanner … 一覧を開く前の1行（「保存できない問題が2件あります」）。
//   CardCheckList      … カードの確かめ（checkBeforeSave / validateCard）の結果を、そのまま一覧にする。
//   DeckCheckList      … デッキの確かめ（library.deckProblems）の結果を、そのまま一覧にする。
//
// 文は、確かめる側（model/CardValidation.kt・data/DeckCheck.kt）が作ったものをそのまま出す。
// ここで足すのは、重さごとの見出しと件数だけ。
// ===========================================================================

/** 見つかったことの重さ。重い順。 */
enum class CheckLevel {
    /** このままでは先へ進めない（カードなら保存できない。デッキならデュエルに使えない）。赤。 */
    Blocking,

    /** 先へは進めるが、その部分は決して働かない（デュエルで何も起こさない設定）。金。 */
    NeverWorks,

    /** 働くが、思ったとおりではないかもしれないこと。目立たせない。 */
    Note
}

/**
 * 見つかったこと1つ。
 *
 * [message] は画面にそのまま出す文（何が起きるか、どうすればよいか）。
 * [place] は、どこの話か（「カード名」「効果②・【条件】の1つ目」）。文の上に小さく出す。
 * [onAction] を渡すと、行を押せるようになる（その欄まで送る・その欄を開く）。[actionLabel] は、行の右上に出す
 * 短い言い方と、読み上げの「〜するにはダブルタップ」の「〜」。
 */
class CheckItem(
    val level: CheckLevel,
    val message: String,
    val place: String? = null,
    val actionLabel: String = "その欄へ",
    val onAction: (() -> Unit)? = null
)

/** [CheckList] の見出し。確かめる相手（カード・デッキ）で言い方が違うので、まとめて渡す。 */
class CheckTitles(val blocking: String, val neverWorks: String, val note: String) {
    companion object {
        /** カードの確かめ。 */
        val Card = CheckTitles(
            blocking = "このままでは保存できません",
            neverWorks = "デュエルでは働かない設定があります",
            note = "保存はできます。確かめておきたいこと"
        )

        /** デッキの確かめ（デッキは保存はできる。使えないのはデュエル）。 */
        val Deck = CheckTitles(
            blocking = "このままではデュエルに使えません",
            neverWorks = "デュエルでは働かないカードがあります",
            note = "確かめておきたいこと"
        )
    }
}

/**
 * 見つかったことの一覧。重い順（進めない → 働かない → 確かめておきたい）にまとめ、まとまりごとに見出しと件数を付ける。
 *
 * - 行は文を全部見せる（長い文は折り返す。途中で切ると、直し方が読めなくなる）。
 * - [CheckItem.onAction] のある行は、行全体が押せる（右上に行き先の言い方と矢印が出る）。
 * - [items] が空なら、[okText] を渡したときだけ「問題なし」の帯を出す（渡さなければ何も出さない）。
 *
 * 自分では送らない。画面の送れる列や、シート（AppSheet）の中に置く。
 */
@Composable
fun CheckList(
    items: List<CheckItem>,
    modifier: Modifier = Modifier,
    titles: CheckTitles = CheckTitles.Card,
    okText: String? = null
) {
    if (items.isEmpty()) {
        if (okText != null) InfoBanner(okText, modifier, tone = BannerTone.Success)
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        CheckLevel.entries.forEach { level ->
            val group = items.filter { it.level == level }
            if (group.isNotEmpty()) CheckGroup(level, titleOf(level, titles), group)
        }
    }
}

private fun titleOf(level: CheckLevel, titles: CheckTitles): String = when (level) {
    CheckLevel.Blocking -> titles.blocking
    CheckLevel.NeverWorks -> titles.neverWorks
    CheckLevel.Note -> titles.note
}

/** 重さごとの見た目: 印、見出しと場所の文字の色、左の帯の色。 */
private class CheckLook(val icon: ImageVector, val text: Color, val bar: Color)

private fun lookOf(level: CheckLevel): CheckLook = when (level) {
    CheckLevel.Blocking -> CheckLook(Icons.Rounded.ErrorOutline, DangerText, Danger)
    CheckLevel.NeverWorks -> CheckLook(Icons.Rounded.Block, GoldBright, Gold)
    CheckLevel.Note -> CheckLook(Icons.Rounded.Info, OnSurfaceVariant, Outline)
}

/** 同じ重さのまとまり。見出し（印・言い方・件数）と、行を縦に並べた箱。 */
@Composable
private fun CheckGroup(level: CheckLevel, title: String, items: List<CheckItem>) {
    val look = lookOf(level)
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(
            // 「このままでは保存できません、2件」とひと続きで読ませる。
            Modifier.semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(look.icon, contentDescription = null, tint = look.text, modifier = Modifier.size(Dimens.iconSmall))
            Spacer(Modifier.width(Space.sm))
            EvenText(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = look.text)
            Spacer(Modifier.width(Space.sm))
            Text("${items.size}件", style = MaterialTheme.typography.labelMedium.tabular(), color = look.text)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(MaterialTheme.shapes.small)
                .background(Surface2)
        ) {
            // 左の帯。色だけに頼らないよう、重さは見出しの印と言い方でも伝えている。
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(look.bar)
            )
            Column(Modifier.weight(1f)) {
                items.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                    CheckRow(item, look)
                }
            }
        }
    }
}

/** 見つかったこと1つの行。上に場所（と、押せるなら行き先）、下に文。 */
@Composable
private fun CheckRow(item: CheckItem, look: CheckLook) {
    val action = item.onAction
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                // 行全体を1つの押す先にする。場所と文は、押す先の中身として一緒に読まれる。
                if (action != null) Modifier.clickable(role = Role.Button, onClickLabel = item.actionLabel, onClick = action)
                else Modifier.semantics(mergeDescendants = true) { }
            )
            .defaultMinSize(minHeight = if (action != null) Dimens.touchMin else 0.dp)
            .padding(horizontal = Space.md, vertical = Space.sm),
        verticalArrangement = Arrangement.spacedBy(Space.xxs)
    ) {
        if (item.place != null || action != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EvenText(
                    item.place.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = look.text,
                    modifier = Modifier.weight(1f)
                )
                if (action != null) {
                    Spacer(Modifier.width(Space.sm))
                    // 行き先は、押せることの目印。読み上げでは押す先の説明（onClickLabel）で伝わるので、ここは読ませない。
                    Row(Modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
                        Text(item.actionLabel, style = MaterialTheme.typography.labelMedium, color = AccentBright, maxLines = 1)
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = AccentBright,
                            modifier = Modifier.size(Dimens.iconTag)
                        )
                    }
                }
            }
        }
        EvenText(item.message, style = MaterialTheme.typography.bodyMedium, color = OnSurface)
    }
}

/**
 * 見つかったこと1つを、その欄のすぐそばに添える小さな帯（編集中の欄の下に出す）。
 *
 * 重さは、[CheckList] と同じ印・同じ色の左の帯で伝える。文は全部見せる（途中で切ると、直し方が読めなくなる）。
 * 読み上げでは、重さの言い方（「保存できない問題」など）に続けて文が読まれる。押せない。行き先が要るときは
 * [CheckList] を使う。
 */
@Composable
fun CheckNote(level: CheckLevel, message: String, modifier: Modifier = Modifier) {
    val look = lookOf(level)
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(MaterialTheme.shapes.extraSmall)
            // 地は、重さの色をごく薄く敷く（置かれる場所が段1でも段2でも、帯だと分かるように）。
            .background(look.bar.copy(alpha = 0.14f))
            .semantics(mergeDescendants = true) { }
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(look.bar)
        )
        Row(Modifier.padding(horizontal = Space.sm, vertical = Space.xs + Space.xxs)) {
            val style = MaterialTheme.typography.bodySmall
            // 印は、1行目の高さの真ん中に置く（文字を大きくした端末でも、文の頭とそろう）。
            Box(
                Modifier.height(with(LocalDensity.current) { style.lineHeight.toDp() }),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    look.icon,
                    contentDescription = spokenLevel(level),
                    tint = look.text,
                    modifier = Modifier.size(Dimens.iconTag)
                )
            }
            Spacer(Modifier.width(Space.sm))
            EvenText(message, style = style, color = OnSurface)
        }
    }
}

/** 重さの、読み上げでの言い方（色と印でしか伝えていないものを、言葉で添える）。 */
internal fun spokenLevel(level: CheckLevel): String = when (level) {
    CheckLevel.Blocking -> "保存できない問題"
    CheckLevel.NeverWorks -> "働かない設定"
    CheckLevel.Note -> "確かめておきたいこと"
}

/**
 * 一覧を開く前の1行。いちばん重いものの件数を言い、[onOpen] を渡すと右に「確かめる」が付く。
 * [items] が空なら何も出さない。
 *
 * 進めない問題があれば赤（出たときに読み上げられる）、働かない設定があれば金、あとは目立たせない帯。
 */
@Composable
fun CheckSummaryBanner(
    items: List<CheckItem>,
    modifier: Modifier = Modifier,
    titles: CheckTitles = CheckTitles.Card,
    openLabel: String = "確かめる",
    onOpen: (() -> Unit)? = null
) {
    val text = checkSummaryText(items, titles) ?: return
    val tone = when {
        items.any { it.level == CheckLevel.Blocking } -> BannerTone.Danger
        items.any { it.level == CheckLevel.NeverWorks } -> BannerTone.Notice
        else -> BannerTone.Info
    }
    InfoBanner(text, modifier, tone = tone, actionLabel = openLabel.takeIf { onOpen != null }, onAction = onOpen)
}

/**
 * 見つかったことの要約の1文。空なら null。
 * 「このままでは保存できません（2件）。ほかに、働かない設定 1件・確かめておきたいこと 3件。」
 */
internal fun checkSummaryText(items: List<CheckItem>, titles: CheckTitles = CheckTitles.Card): String? {
    if (items.isEmpty()) return null
    val blocking = items.count { it.level == CheckLevel.Blocking }
    val never = items.count { it.level == CheckLevel.NeverWorks }
    val notes = items.count { it.level == CheckLevel.Note }
    val rest = listOfNotNull(
        "働かない設定 ${never}件".takeIf { never > 0 },
        "確かめておきたいこと ${notes}件".takeIf { notes > 0 }
    )
    return when {
        blocking > 0 -> "${titles.blocking}（${blocking}件）。" +
            if (rest.isEmpty()) "" else "ほかに、${rest.joinToString("・")}。"
        never > 0 -> "${titles.neverWorks}（${never}件）。" +
            if (notes > 0) "ほかに、確かめておきたいこと ${notes}件。" else ""
        else -> "確かめておきたいことが${notes}件あります。"
    }
}

// ---------------------------------------------------------------------------
// カード・デッキの確かめを、一覧に出す形にする
// ---------------------------------------------------------------------------

/** カードの確かめで見つかった問題の重さ（保存できない → 決して働かない → 確かめておきたい）。 */
val CardIssue.checkLevel: CheckLevel
    get() = when {
        blocksSaving -> CheckLevel.Blocking
        neverWorks -> CheckLevel.NeverWorks
        else -> CheckLevel.Note
    }

/**
 * カードの確かめで見つかった問題を、一覧に出す形にする。
 * 保存できない問題は [CheckLevel.Blocking]、決して働かない欄は [CheckLevel.NeverWorks]、あとは [CheckLevel.Note]。
 * [onJump] を渡すと、行を押したときに、その問題の場所（[IssueTarget]）が渡される。
 */
fun CardIssue.toCheckItem(onJump: ((IssueTarget) -> Unit)? = null): CheckItem = CheckItem(
    level = checkLevel,
    message = message,
    place = target.label,
    onAction = onJump?.let { jump -> { jump(target) } }
)

/** デッキをデュエルに使えない理由を、一覧に出す形にする。[onShow] を渡すと、行を押したときにその理由が渡される。 */
fun DeckProblem.toCheckItem(onShow: ((DeckProblem) -> Unit)? = null): CheckItem = CheckItem(
    level = CheckLevel.Blocking,
    message = message,
    actionLabel = "カードを見る",
    onAction = onShow?.let { show -> { show(this) } }
)

/**
 * カードの確かめの結果の一覧。`CardCheckList(checkBeforeSave(card, repository.library)) { target -> その欄へ送る }`。
 * 問題が無ければ何も出さない。
 */
@Composable
fun CardCheckList(
    check: SaveCheck,
    modifier: Modifier = Modifier,
    onJump: ((IssueTarget) -> Unit)? = null
) {
    CheckList(check.issues.map { it.toCheckItem(onJump) }, modifier, CheckTitles.Card)
}

/**
 * デッキをデュエルに使えない理由の一覧。`DeckCheckList(library.deckProblems(deck))`。
 * 理由が無ければ、[okText]（省くと「デュエルで使えます。」）を緑の帯で出す。null を渡すと何も出さない。
 * [onShow] を渡すと、「同名カードが多い」の行が押せるようになる（[DeckProblem.cardIds] のカードを見せる・そこまで送る）。
 * もう無いカードとトークンは、デッキの一覧に出ない（開いて保存すれば外れる）ので、行き先を付けない。
 */
@Composable
fun DeckCheckList(
    problems: List<DeckProblem>,
    modifier: Modifier = Modifier,
    okText: String? = "デュエルで使えます。",
    onShow: ((DeckProblem) -> Unit)? = null
) {
    CheckList(deckCheckItems(problems, onShow), modifier, CheckTitles.Deck, okText)
}

/** [DeckCheckList] の行。行き先（[onShow]）を付けるのは「同名カードが多い」だけ。 */
internal fun deckCheckItems(problems: List<DeckProblem>, onShow: ((DeckProblem) -> Unit)?): List<CheckItem> =
    problems.map { problem -> problem.toCheckItem(onShow.takeIf { problem.kind == DeckProblemKind.TOO_MANY_COPIES }) }
