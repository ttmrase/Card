package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.cardforge.audio.Sfx
import com.cardforge.game.CardInstance
import com.cardforge.game.PromptInfo
import com.cardforge.game.PromptPurpose
import com.cardforge.game.PromptTriggerKind
import com.cardforge.game.hiddenLabel
import com.cardforge.game.locationOf
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.model.ZoneType
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

// ===========================================================================
// エンジンからの問い合わせの欄
// ===========================================================================
//
// はい／いいえ・選択肢・カードの選択の3つを、盤面の下の欄（DuelPanel）で出す。
// - 何の問い合わせか（コスト・リリース・応答…）と、どのカードの話かを先に見せる。
// - 答える人から見えない候補（相手の手札・裏側のカード）は裏面で出し、名前も中身も出さない（決定14）。
// - 答えずに閉じることはできない。たためるだけ（「盤面を見る」）。端末の「戻る」は、出ている安全な側のボタンと
//   同じ答えになる（[backAnswer]）。
// - 文面はエンジンの文をそのまま出す。

/** 何のための問い合わせかの短い呼び名。ふつうの問い合わせ（対象を選ぶなど）は文面で分かるので付けない。 */
private fun purposeLabel(purpose: PromptPurpose): String? = when (purpose) {
    PromptPurpose.GENERAL -> null
    PromptPurpose.COST -> "コスト"
    PromptPurpose.TRIBUTE -> "リリース"
    PromptPurpose.SUMMON_TARGET -> "特殊召喚"
    PromptPurpose.RESPONSE -> "相手の行動への応答"
    PromptPurpose.PHASE_ACTIVATION -> "フェイズの効果"
    PromptPurpose.OPTIONAL_TRIGGER -> "誘発効果"
    PromptPurpose.OPTIONAL_STEP -> "効果の処理"
    PromptPurpose.CHOOSE_EFFECT -> "発動する効果"
    PromptPurpose.CHOOSE_BRANCH -> "効果の選択"
    PromptPurpose.CHOOSE_POSITION -> "表示形式"
    PromptPurpose.HAND_LIMIT -> "手札の上限"
}

/**
 * 応答の問い合わせの文の終わりに付いている、前の画面（ダイアログ）のボタンの案内。
 * いまの欄には「発動しない」のボタンがあるので、この案内だけを外して出す（残すと「そのまま決定」が何を指すのか分からない）。
 */
private const val OLD_BUTTON_HINT = "（発動しない場合はそのまま決定）"

/** 欄の見出しに出す文。エンジンの文から、前の画面のボタンの案内だけを外したもの。 */
internal fun promptTitle(prompt: DuelPrompt): String = prompt.message.removeSuffix(OLD_BUTTON_HINT).trim()

/** 選ばなくてよいカードの選択で、選ばずに進むボタンの文言。発動するかどうかの問い合わせなら「発動しない」。 */
internal fun declineLabel(prompt: DuelPrompt.CardSelection): String = when (prompt.info.purpose) {
    PromptPurpose.RESPONSE, PromptPurpose.PHASE_ACTIVATION, PromptPurpose.OPTIONAL_TRIGGER -> "発動しない"
    else -> "選ばない"
}

/**
 * 端末の「戻る」を、出ている問い合わせへの答えにする。出ている安全な側のボタンと同じ：
 * やめられるなら「やめる」、選ばなくてよいカードの選択なら「発動しない」（選ばない）、はい／いいえなら「いいえ」。
 * どれでもない（選ばないと先へ進めない）問い合わせでは何もしない。答えたら true。
 */
internal fun backAnswer(controller: DuelController, prompt: DuelPrompt): Boolean = when {
    prompt.cancellable -> controller.cancelPrompt(prompt)
    prompt is DuelPrompt.Confirm -> controller.resolveConfirm(false, prompt)
    prompt is DuelPrompt.CardSelection && prompt.min == 0 -> controller.resolveSelection(emptyList(), prompt)
    else -> false
}

/**
 * カードの選択で、候補 [card] を押したときの選び方。もう選んでいれば外す。1枚だけ選ぶ問い合わせでは、
 * 別の候補を押すと選び直しになる（外してから選び直す手間を無くす）。上限まで選んでいれば何もしない。
 */
internal fun togglePick(prompt: DuelPrompt.CardSelection, picks: SnapshotStateList<CardInstance>, card: CardInstance) {
    if (prompt.candidates.none { it === card }) return
    when {
        picks.any { it === card } -> picks.removeAll { it === card }
        prompt.max == 1 -> {
            picks.clear()
            picks.add(card)
        }

        picks.size < prompt.max -> picks.add(card)
    }
}

/**
 * 問い合わせの欄。[prompt] の種類で中身を変える。
 *
 * [picks] は、カードの選択でいま選んでいるカード（盤面のカードを押しても選べるよう、呼ぶ側が持つ）。
 * [onPreview] は、カードを大きく見るとき（答える人が見てよいカードにだけ呼ぶ）。
 * [notices] は、この問い合わせと一緒に届いたお知らせ（選び直しになった理由、相手が見せたカード、など）。
 * 見出しのすぐ下に出し、答えるまで出しておく。
 * [stretches] は、欄の上端が相手の欄や相手の手札の行を途中で切る高さ（[PanelStretch]）。
 */
@Composable
internal fun PromptPanel(
    prompt: DuelPrompt,
    controller: DuelController,
    master: MasterData,
    picks: SnapshotStateList<CardInstance>,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    maxHeight: Dp,
    notices: List<String> = emptyList(),
    stretches: List<PanelStretch> = emptyList(),
    onPreview: (CardInstance) -> Unit
) {
    // 問い合わせが出た瞬間に知らせる。相手のターン中に目を離していても気づけるように。
    val feedback = LocalFeedback.current
    LaunchedEffect(prompt) { feedback.both(Sfx.PROMPT, Haptic.TICK) }

    val who = controller.state.players[prompt.playerIndex].name
    val eyebrow = listOfNotNull(who, purposeLabel(prompt.info.purpose)).joinToString("：")

    when (prompt) {
        is DuelPrompt.Confirm -> DuelPanel(
            title = promptTitle(prompt),
            maxHeight = maxHeight,
            eyebrow = eyebrow,
            collapsed = collapsed,
            onToggleCollapsed = onToggleCollapsed,
            stretches = stretches,
            notices = notices,
            buttons = {
                ButtonPair { half ->
                    OutlineButton("いいえ", half) { controller.resolveConfirm(false, prompt) }
                    PrimaryButton("はい", half) { controller.resolveConfirm(true, prompt) }
                }
            }
        ) {
            PromptContext(prompt.info, master, onPreview)
            // 「①を発動しますか？」だけでは中身が分からないので、その効果の文を添える。
            prompt.info.optionTexts.firstOrNull()?.takeIf { it.isNotBlank() }?.let { EffectBox(it) }
            if (prompt.info.purpose == PromptPurpose.OPTIONAL_TRIGGER) {
                EvenText(
                    "「いいえ」を選ぶと、この処理が終わるまで、この効果はもう聞かれません。",
                    style = MaterialTheme.typography.labelSmall,
                    color = OnSurfaceMuted
                )
            }
        }

        is DuelPrompt.Options -> DuelPanel(
            title = promptTitle(prompt),
            maxHeight = maxHeight,
            eyebrow = eyebrow,
            collapsed = collapsed,
            onToggleCollapsed = onToggleCollapsed,
            stretches = stretches,
            notices = notices,
            buttons = if (!prompt.cancellable) null else {
                { OutlineButton("やめる", Modifier.fillMaxWidth()) { controller.cancelPrompt(prompt) } }
            }
        ) {
            PromptContext(prompt.info, master, onPreview)
            prompt.options.forEachIndexed { index, label ->
                OptionRow(label, prompt.textOf(index)) { controller.resolveOption(index, prompt) }
            }
        }

        is DuelPrompt.CardSelection -> SelectionPanel(
            prompt, controller, master, picks, eyebrow, collapsed, onToggleCollapsed, maxHeight, notices, stretches, onPreview
        )
    }
}

/** 選択肢1つ。番号だけでは選べないので、その効果の文をそのまま添える。 */
@Composable
private fun OptionRow(label: String, body: String?, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Column(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(shape)
            .background(AccentContainer)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.md, vertical = Space.sm),
        verticalArrangement = Arrangement.Center
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = OnAccentContainer)
        if (body != null) {
            EvenText(body, style = MaterialTheme.typography.bodySmall, color = OnAccentContainer)
        }
    }
}

/** 効果の文を、問い合わせの中で囲んで見せる。 */
@Composable
private fun EffectBox(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(Surface3.copy(alpha = 0.5f))
            .padding(horizontal = Space.sm, vertical = 6.dp)
    ) {
        EffectTextView(text, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * 問い合わせの背景：どのカードの話か、何に対する応答か、選んだカードがどうなるか。
 *
 * カードは、エンジンが答える人に見せてよいものだけを入れている（見せられないカードは null で来る）。
 * きっかけのカード（[PromptInfo.subject]）が無ければ、問い合わせを出した効果のカード（[PromptInfo.source]）を出す。
 */
@Composable
private fun PromptContext(info: PromptInfo, master: MasterData, onPreview: (CardInstance) -> Unit) {
    val about = info.subject ?: info.source
    if (about != null) AboutCard(about, master, onPreview)

    val trigger = info.trigger
    if (trigger != null) {
        when {
            // 攻撃への応答：文面は「〇〇の攻撃」までなので、だれが攻撃されるのかを添える。
            info.purpose == PromptPurpose.RESPONSE && trigger.kind == PromptTriggerKind.ATTACK -> {
                val target = trigger.target
                val line = when {
                    trigger.directAttack -> "攻撃の相手：プレイヤーへの直接攻撃"
                    target != null -> "攻撃の相手：「${target.card.name}」"
                    else -> null
                }
                if (line != null) EvenText(line, style = MaterialTheme.typography.bodySmall, color = DangerText)
            }

            // 誘発効果：何が起きたから聞かれているのか。
            info.purpose == PromptPurpose.OPTIONAL_TRIGGER && trigger.summary.isNotBlank() -> {
                val card = trigger.card?.takeIf { it !== about }?.let { "（「${it.card.name}」）" }.orEmpty()
                EvenText(
                    "きっかけ：${trigger.summary}$card",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            }
        }
    }
    // 選んだカードがどうなるか（効果の対象を選ぶとき）。
    val action = info.action
    if (action != null && info.purpose != PromptPurpose.OPTIONAL_STEP) {
        val text = EffectTextRenderer.actionToText(action, master)
        if (text.isNotBlank()) {
            EvenText("処理：$text", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        }
    }
}

/** 問い合わせのもとになったカード。押すと大きく見られる。 */
@Composable
private fun AboutCard(card: CardInstance, master: MasterData, onPreview: (CardInstance) -> Unit) {
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .background(Surface3.copy(alpha = 0.5f))
            .clickable(onClickLabel = "効果を見る", role = Role.Button) { onPreview(card) }
            .padding(horizontal = Space.sm, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        CardThumb(card.card, ThumbSize.S)
        Column(Modifier.weight(1f)) {
            Text(
                card.card.name,
                style = MaterialTheme.typography.labelLarge,
                color = OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            AboutSummary(EffectTextRenderer.summary(card.card, master))
        }
        Text("効果を見る", style = MaterialTheme.typography.labelMedium, color = AccentBright, maxLines = 1)
    }
}

/**
 * 問い合わせのもとになったカードの要約（「★4 光/戦士族 ATK 1800 / DEF 1500」）。1行に入らなければ、数字を切らずに、
 * 攻守だけを残す（カードの絵と同じ決まり）。「ATK 1000 / …」と、いつも守備力が消えていた。残りは「効果を見る」で読める。
 */
@Composable
private fun AboutSummary(summary: String) {
    val style = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    BoxWithConstraints {
        val room = constraints.maxWidth
        val shown = remember(summary, room, density, style) {
            val whole = measurer.measure(summary, style, maxLines = 1, softWrap = false, density = density).size.width
            if (whole <= room) summary else splitSummary(summary).second ?: summary
        }
        Text(shown, style = style, color = OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------------------
// カードの選択
// ---------------------------------------------------------------------------

@Composable
private fun SelectionPanel(
    prompt: DuelPrompt.CardSelection,
    controller: DuelController,
    master: MasterData,
    picks: SnapshotStateList<CardInstance>,
    eyebrow: String,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    maxHeight: Dp,
    notices: List<String>,
    stretches: List<PanelStretch>,
    onPreview: (CardInstance) -> Unit
) {
    val state = controller.state
    val engine = controller.engine
    // 選べるものの無い窓（2人で1台の「厳しい受け渡し」で来る）。答えは「進む」しか無い。
    val empty = prompt.candidates.isEmpty()
    val activation = prompt.info.purpose == PromptPurpose.RESPONSE ||
        prompt.info.purpose == PromptPurpose.PHASE_ACTIVATION ||
        prompt.info.purpose == PromptPurpose.OPTIONAL_TRIGGER
    val canSkipTurn = controller.canDeclineResponsesThisTurn(prompt)

    DuelPanel(
        title = promptTitle(prompt),
        maxHeight = maxHeight,
        eyebrow = eyebrow,
        collapsed = collapsed,
        onToggleCollapsed = onToggleCollapsed,
        stretches = stretches,
        scrollable = false,
        notices = notices,
        buttons = {
            if (empty) {
                PrimaryButton("進む", Modifier.fillMaxWidth()) { controller.resolveSelection(emptyList(), prompt) }
            } else {
                ButtonPair { half ->
                    // 安全な側のボタンを左に置く。やめられるなら「やめる」、選ばなくてよいなら「発動しない」。
                    if (prompt.cancellable) {
                        OutlineButton("やめる", half) { controller.cancelPrompt(prompt) }
                    } else if (prompt.min == 0) {
                        OutlineButton(declineLabel(prompt), half) {
                            controller.resolveSelection(emptyList(), prompt)
                        }
                    }
                    PrimaryButton(
                        if (activation) "発動する" else "決定",
                        half,
                        // 発動するかどうかの問い合わせは、選ばずに進むのは「発動しない」の役目。
                        enabled = picks.size >= prompt.min && (!activation || picks.isNotEmpty())
                    ) { controller.resolveSelection(picks.toList(), prompt) }
                }
            }
            if (canSkipTurn) {
                TextAction("このターンは応答しない", Modifier.fillMaxWidth()) {
                    controller.declineResponsesThisTurn(prompt)
                }
            }
        }
    ) {
        // いま何枚選んでいるかは、候補を送っても見えているよう、送れる一覧の外（見出しのすぐ下）に固定する。
        // 一覧の先頭に置いていたときは、候補を下へ送ると画面の外へ出て、あと何枚選ぶのかが分からなくなった
        // （360x640 の手札の上限）。
        if (!empty) {
            Text(
                buildAnnotatedString {
                    // 目に留まってほしいのは枚数。案内は控えめに。
                    withStyle(MaterialTheme.typography.labelMedium.toSpanStyle().copy(color = GoldBright, fontWeight = FontWeight.Bold)) {
                        append("選択 ${picks.size} / ${prompt.max}")
                    }
                    append("　（長押しで効果を確認）")
                },
                style = MaterialTheme.typography.labelSmall,
                color = OnSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        val grid = rememberLazyGridState()
        val small = MaterialTheme.typography.labelSmall
        val density = LocalDensity.current
        val em = with(density) { small.fontSize.toDp() }
        val measurer = rememberTextMeasurer(cacheSize = 0)
        BoxWithConstraints(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
        ) {
            // 札の幅は、1行に5文字は入るだけ取る。文字を大きくしている端末では、列を減らして札を広げる
            // （4列のままだと「モンスタ／ー 4列目」「先読みの／書」と、言葉の途中で折れた）。
            val narrowest = max(76.dp, em * 5.2f + TilePadding * 2)
            val columns = ((maxWidth + TileGap) / (narrowest + TileGap)).toInt().coerceAtLeast(1)
            // 答える人が知ってはいけない候補（相手の裏側のカードや手札）は、裏のまま名前を出さない（決定14）。
            val named = prompt.candidates.map { card ->
                val hidden = prompt.isHidden(card)
                (if (hidden) state.hiddenLabel(card) else card.card.name) to
                    candidateWhere(card, controller, prompt.playerIndex, hidden)
            }
            // 札の文（名前と場所）の高さは、同じ段のいちばん高い札にそろえる。名前が2行の札と1行の札が並ぶと、同じ段の
            // 札の下の端がでこぼこになった。全部の札を1つの高さにはしない：長い名前のカードが1枚あるだけで、どの段の下にも
            // 何も無い所ができ、画面に入る段が減った（名前はプレイヤーが付けるので、長い名前はふつうにある）。
            val textWidth = with(density) { ((maxWidth - TileGap * (columns - 1)) / columns - TilePadding * 2).roundToPx() }
            val textHeights = remember(named, textWidth, columns, density) {
                fun heightOf(text: String, lines: Int) = measurer.measure(
                    text, small, maxLines = lines, constraints = Constraints(maxWidth = textWidth), density = density
                ).size.height
                val gap = with(density) { TileTextGap.roundToPx() }
                val each = named.distinct().associateWith { (name, where) ->
                    heightOf(name, TileNameLines) + if (where != null) gap + heightOf(where, TileWhereLines) else 0
                }
                // 実際に組んだ行は、欧文と和文の混ざり方で 1px ほど高くなることがあるので、その分のゆとりを足す。
                named.chunked(columns).map { row -> with(density) { row.maxOf(each::getValue).toDp() } + 2.dp }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                modifier = Modifier
                    .fillMaxWidth()
                    .gridEdgeFade(grid, Surface2),
                horizontalArrangement = Arrangement.spacedBy(TileGap),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                // 誘発の空の窓は、見出しがもう「ここで発動できる効果はありません。」と言っている。
                val saysEmpty = empty && prompt.info.purpose != PromptPurpose.OPTIONAL_TRIGGER
                // 添えるものが何も無いときは、空の行を置かない（候補の上に、すき間だけが空く）。
                val info = prompt.info
                if (saysEmpty || info.subject != null || info.source != null || info.trigger != null || info.action != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                            PromptContext(info, master, onPreview)
                            if (saysEmpty) {
                                Text(
                                    "ここで選べるカードはありません。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OnSurfaceVariant
                                )
                            }
                        }
                    }
                }
                // 同じカードが2度来ても行の鍵が重ならないよう、並びの番号も鍵に入れる。
                itemsIndexed(prompt.candidates, key = { index, card -> "$index:${card.uid}" }) { index, card ->
                    val hidden = prompt.isHidden(card)
                    CandidateTile(
                        card = card,
                        hidden = hidden,
                        picked = picks.any { it === card },
                        label = named[index].first,
                        where = named[index].second,
                        textHeight = textHeights[index / columns],
                        atk = if (hidden || card.card.kind != CardKind.MONSTER) null else engine.atkOf(card),
                        def = if (hidden || card.card.kind != CardKind.MONSTER) null else engine.defOf(card),
                        onClick = { togglePick(prompt, picks, card) },
                        // 長押しの振動は、共通の部品（tapOrHold）が返す。
                        onLongClick = { if (!hidden) onPreview(card) }
                    )
                }
            }
        }
    }
}

/** 候補の札の間、札の内側の余白、名前と場所の間。 */
private val TileGap = 6.dp
private val TilePadding = Space.xs
private val TileTextGap = Space.xxs

/** 札の、名前と場所の行数の上限。 */
private const val TileNameLines = 3
private const val TileWhereLines = 2

/** [scrollEdgeFade] の、格子の一覧用。まだ続きがある側の端だけを、地の色 [color] へぼかす。 */
private fun Modifier.gridEdgeFade(state: LazyGridState, color: Color): Modifier = drawWithCache {
    val h = 16.dp.toPx()
    val clear = color.copy(alpha = 0f)
    val top = Brush.verticalGradient(listOf(color, clear), startY = 0f, endY = h)
    val bottom = Brush.verticalGradient(listOf(clear, color), startY = size.height - h, endY = size.height)
    onDrawWithContent {
        drawContent()
        if (state.canScrollBackward) drawRect(top, size = Size(size.width, h))
        if (state.canScrollForward) drawRect(bottom, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
    }
}

/** 候補のカード1枚。絵（見えない候補は裏面）、名前、どこにあるか。選んでいれば縁と印が付く。 */
@Composable
private fun CandidateTile(
    card: CardInstance,
    hidden: Boolean,
    picked: Boolean,
    label: String,
    where: String?,
    /** 名前と場所に、少なくとも空けておく高さ（同じ段の札の高さをそろえる）。 */
    textHeight: Dp,
    atk: Int?,
    def: Int?,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        Modifier
            .clip(shape)
            .background(if (picked) AccentContainer else Surface3.copy(alpha = 0.5f))
            .border(
                if (picked) 2.dp else Dimens.hairline,
                if (picked) AccentBright else OutlineVariant,
                shape
            )
            .semantics { selected = picked }
            .tapOrHold(
                onClick = onClick,
                onLongClick = onLongClick,
                onClickLabel = if (picked) "選択を外す" else "選ぶ",
                // 見えない候補は、長押ししても何も開かない。
                onLongClickLabel = if (hidden) null else "詳細を表示"
            )
            .padding(TilePadding)
    ) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.xxs)
        ) {
            val face = Modifier
                .width(60.dp)
                .aspectRatio(CARD_ASPECT)
            if (hidden) CardBack(face)
            // 名前は下に文字で出すので、絵の中の文字は読み上げない。
            else CardFace(card.card, face.clearAndSetSemantics { }, atk = atk, def = def)
            Column(
                Modifier.heightIn(min = textHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TileTextGap)
            ) {
                EvenText(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = OnSurface,
                    textAlign = TextAlign.Center,
                    // 「CPUの裏側のカード」が、文字の大きい端末でも最後まで入る行数。
                    maxLines = TileNameLines
                )
                if (where != null) {
                    EvenText(
                        where,
                        style = MaterialTheme.typography.labelSmall,
                        color = OnSurfaceMuted,
                        textAlign = TextAlign.Center,
                        // 「モンスター 4列目」の列の番号まで出す（1行で切ると、いちばん要る番号が消える）。
                        maxLines = TileWhereLines
                    )
                }
            }
        }
        if (picked) {
            // 札の角いっぱいに置く。カードの角に重ねると、属性の印と名前の終わりが隠れた。
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 3.dp, y = (-3).dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Accent)
                    .border(1.5.dp, AccentContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Check, contentDescription = "選択中", tint = OnAccent, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/**
 * 候補がどこにあるか（「手札」「墓地」「CPUの場」）。答える人のカードなら、持ち主は書かない。
 *
 * 見えない候補（[hidden]）は、名前の代わりに「〇〇の裏側のカード」と出ている。場の裏側のカードは、どの枠のカードか
 * （モンスターゾーンか魔法・罠ゾーンか、左から何番目か）だけを添える。枠は盤面を見れば分かることで、中身は読まない。
 * 手札・デッキの見えない候補には何も添えない（どれも同じに見えるのが正しい）。
 */
private fun candidateWhere(card: CardInstance, controller: DuelController, answerer: Int, hidden: Boolean): String? {
    val loc = controller.state.locationOf(card) ?: return null
    // 盤面の裏側のカードの読み上げ（[hiddenSlotName]）と同じ言い方。
    if (hidden) return controller.state.slotPlace(card)
    val where = when (loc.zone) {
        ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD -> "場"
        ZoneType.HAND -> "手札"
        ZoneType.DECK -> "デッキ"
        ZoneType.GRAVEYARD -> "墓地"
        ZoneType.BANISHED -> "除外"
    }
    return if (loc.player.index == answerer) where else "${loc.player.name}の$where"
}
