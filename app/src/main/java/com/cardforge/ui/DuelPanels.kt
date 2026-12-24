package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.game.ActionRefusal
import com.cardforge.game.AttackPreview
import com.cardforge.game.CardInstance
import com.cardforge.game.PlayerState
import com.cardforge.game.RefusalKind
import com.cardforge.game.StatBreakdown
import com.cardforge.game.StatusKind
import com.cardforge.game.hiddenLabel
import com.cardforge.game.locationOf
import com.cardforge.game.mayKnow
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.model.Position
import com.cardforge.model.StatKind
import com.cardforge.model.ZoneType
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

// ===========================================================================
// デュエルの画面の中に出す欄（パネル）
// ===========================================================================
//
// カードの操作・攻撃の相手・エンジンからの問い合わせは、別の窓（ダイアログ）ではなく、盤面の下側に重ねる欄で出す
// （決定5）。窓は盤面を幕で覆ってしまうが、欄なら相手の場が見えたままで、ほかのカードも押せる。
// 欄は手札のすぐ上に置き、上へ伸びる。中身が多いときは欄の中だけが送れ、ボタンはいつも見える。
// 「盤面を見る」で欄をたたむと、下に隠れた自分の場も確かめられる。

/**
 * 欄の枠。見出し、送れる中身、下に固定するボタンの順に並べる。
 *
 * - [eyebrow] は見出しの上の小さな行（誰への問い合わせか、どのカードの話か）。
 * - [onToggleCollapsed] を渡すと、たたむボタンが付く。[collapsed] の間は見出しだけになり、見出しを押すと開く。
 * - [onClose] を渡すと ✕ が付く。エンジンからの問い合わせには付けない（答えずに閉じることはできない）。
 * - [scrollable] が false なら、中身を送る箱に入れない。自分で送れる一覧（遅延の格子など）を置くときに使い、
 *   その一覧には `Modifier.weight(1f, fill = false)` を付ける。
 * - [buttons] は下に固定される。中身がどれだけ長くても、押すものは画面の外へ出ない。
 * - [notices] は、この欄に添えるお知らせ（エンジンが「その組み合わせでは払えない。選び直してください。」と言って
 *   同じ問い合わせを出し直したとき、など）。見出しのすぐ下に、送れる中身の外へ出す。
 * - [titleLines] は見出しの行数の上限。低い画面のカードの欄では2行にして、読む所を残す。
 * - [stretches] は、欄の上端が盤面の行を途中で切る高さ。そこに来たら、行をすっかり覆うところまで伸ばす
 *   （[PanelStretch]。余った分は、中身とボタンの間に空く）。
 *
 * 出てくるときは、下から少しせり上がる（[LocalPanelEntrance]）。地は最初のコマから不透明で、濃くなっていくのは中身だけ。
 * 欄ごと薄く出すと、盤面のカードや数字の上に欄の文が重なって、どちらも読めないコマが続いた。
 */
@Composable
internal fun DuelPanel(
    title: String,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    collapsed: Boolean = false,
    onToggleCollapsed: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    scrollable: Boolean = true,
    notices: List<String> = emptyList(),
    titleLines: Int = 4,
    stretches: List<PanelStretch> = emptyList(),
    buttons: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = MaterialTheme.shapes.medium
    // 値は描くときにだけ読む。
    val entrance = LocalPanelEntrance.current
    Layout(
        contents = listOf(
            {
                PanelHead(title, eyebrow, titleLines, collapsed, onToggleCollapsed, onClose)
                if (!collapsed && notices.isNotEmpty()) PanelNotices(notices)
            },
            {
                if (!collapsed) {
                    val body = Modifier
                        .fillMaxWidth()
                        .padding(end = Space.sm)
                    if (scrollable) {
                        val scroll = rememberScrollState()
                        Column(
                            body
                                .scrollEdgeFade(scroll, Surface2)
                                .verticalScroll(scroll),
                            verticalArrangement = Arrangement.spacedBy(Space.sm),
                            content = content
                        )
                    } else {
                        Column(body, verticalArrangement = Arrangement.spacedBy(Space.sm), content = content)
                    }
                }
            },
            {
                if (!collapsed && buttons != null) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = Space.sm, end = Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                        content = buttons
                    )
                }
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = (1f - entrance()) * Space.sm.toPx() }
            .heightIn(max = maxHeight)
            .clip(shape)
            .background(Surface2)
            .border(Dimens.hairline, Outline.copy(alpha = 0.6f), shape)
            // 欄の上を押しても、下の盤面のカードが反応しないようにする。
            .pointerInput(Unit) { detectTapGestures { } }
            // 中身は、薄いところから濃くなる。何も書かれていない欄が見えるコマは作らない。
            .graphicsLayer { alpha = (0.4f + 1.2f * entrance()).coerceAtMost(1f) }
            .padding(start = Space.md, end = Space.xs, top = Space.xs, bottom = if (collapsed) Space.xs else Space.md)
    ) { (head, body, foot), constraints ->
        // 見出しとボタンの高さを先に取り、残りが中身の場所。
        val width = constraints.maxWidth
        fun room(taken: Int) = Constraints(
            minWidth = width, maxWidth = width,
            maxHeight = if (constraints.hasBoundedHeight) (constraints.maxHeight - taken).coerceAtLeast(0) else Constraints.Infinity
        )
        var taken = 0
        fun List<Measurable>.fit() = map { m -> m.measure(room(taken)).also { taken += it.height } }
        val heads = head.fit()
        val feet = foot.fit()
        val bodies = body.fit()
        // どこまで伸ばすかも、同じコマで決める（いちど描いてから伸ばすと、欄が1コマだけ低く見える）。
        val spare = if (constraints.hasBoundedHeight) constraints.maxHeight - taken else 0
        val whole = taken + if (collapsed) 0 else stretches.maxOfOrNull { stretch ->
            val short = spare - stretch.below.roundToPx()
            if (short > 0 && short < stretch.reach.roundToPx()) short else 0
        } ?: 0
        layout(width, whole) {
            var y = 0
            (heads + bodies).forEach { it.placeRelative(0, y); y += it.height }
            y = whole - feet.sumOf { it.height }
            feet.forEach { it.placeRelative(0, y); y += it.height }
        }
    }
}

/**
 * 欄の高さの、中途半端な所。欄の上端が盤面の行（相手の欄、相手の手札の行）の途中に来ると、名前や数字が、
 * 字の真ん中で切れて残る。そのときは行の上端まで伸ばし、行を丸ごと見せるか、丸ごと覆うかのどちらかにする。
 *
 * [below] は、行の上端が、いちばん高い欄（[DuelPanel] の maxHeight）の上端からどれだけ下にあるか。[reach] は行の高さ。
 */
internal data class PanelStretch(val below: Dp, val reach: Dp)

/** 欄が出てくる動きの進み（0〜1）。[PanelEntrance] が配る。 */
private val LocalPanelEntrance = staticCompositionLocalOf<() -> Float> { { 1f } }

/**
 * 盤面に重ねる欄の置き場。[standing] は、いま欄が1つ立っているか。
 *
 * 出てくる動きは、欄の無いところへ出てきたときだけ。欄から欄へ替わるとき（「発動する」を押してコストを選ぶ欄へ、
 * 攻撃の相手選びから「ほかの操作」へ）は、次の欄をその場に出す。欄ごとに動きを付けると、前の欄が消えて盤面が一瞬
 * 丸見えになり、そこへ次の欄が入ってきて、画面全体がちらついた。
 */
@Composable
internal fun PanelEntrance(standing: Boolean, content: @Composable () -> Unit) {
    val appear = remember(standing) { Animatable(0f) }
    LaunchedEffect(appear) { if (standing) appear.animateTo(1f, tween(Motion.Base, easing = Motion.Enter)) }
    CompositionLocalProvider(LocalPanelEntrance provides remember(appear) { { appear.value } }, content = content)
}

/** 欄の見出しの行。小さな行（[eyebrow]）と見出し、右にたたむボタンと ✕。 */
@Composable
private fun PanelHead(
    title: String,
    eyebrow: String?,
    titleLines: Int,
    collapsed: Boolean,
    onToggleCollapsed: (() -> Unit)?,
    onClose: (() -> Unit)?
) {
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .then(
                if (collapsed && onToggleCollapsed != null) {
                    Modifier.clickable(onClickLabel = "開く", role = Role.Button, onClick = onToggleCollapsed)
                } else Modifier
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = Space.xs)
        ) {
            if (eyebrow != null) {
                Text(
                    eyebrow,
                    style = MaterialTheme.typography.labelSmall,
                    color = GoldBright,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            EvenText(
                title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = OnSurface,
                maxLines = if (collapsed) 1 else titleLines
            )
        }
        if (onToggleCollapsed != null) {
            IconButton(onClick = onToggleCollapsed) {
                Icon(
                    if (collapsed) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (collapsed) "欄を開く" else "盤面を見る",
                    tint = AccentBright
                )
            }
        }
        if (onClose != null) {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "閉じる", tint = OnSurfaceVariant)
            }
        }
    }
}

/**
 * 欄に添えるお知らせ。盤面の上に浮かせると、上まで伸びた欄の下敷きになって読めない（レビュー RY-1）。
 * 欄の中の、見出しのすぐ下に置く。出たときに読み上げる。
 * 色は案内の帯（InfoBanner の Notice）と同じ金。帯そのものは使わない：印と余白のぶん文が3行になり、
 * 低い画面では、下の候補が1段しか見えなくなる。
 */
@Composable
private fun PanelNotices(notices: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(end = Space.sm, bottom = Space.sm)
            .clip(MaterialTheme.shapes.small)
            .background(GoldContainer)
            .padding(horizontal = Space.sm, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Space.xs)
    ) {
        notices.forEach { line ->
            EvenText(line, style = MaterialTheme.typography.bodySmall, color = OnGoldContainer)
        }
    }
}

/**
 * 横に並べる2つのボタンの行。[content] に渡す Modifier を、2つのボタンに付ける。
 *
 * 主役のボタン（52dp）と、隣の控えめなボタン（48dp）は高さが違う。そのまま並べると、上の端はそろうのに下の端が
 * 4dp ずれる。文言が2行に折れたときも、低い方を高い方にそろえる。
 */
@Composable
internal fun ButtonPair(content: @Composable (Modifier) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        content(
            Modifier
                .weight(1f)
                .fillMaxHeight()
        )
    }
}

// ---------------------------------------------------------------------------
// カードの欄：中身・いまの状態・できること／できない理由
// ---------------------------------------------------------------------------

/**
 * 横に2つ並べてよいボタンの文言の長さ。幅 360dp の画面の半分の幅のボタンに、1行で入るのは7文字まで
 * （8文字からは折り返して、ボタンが2行ぶんの高さになる）。
 */
private const val SHORT_LABEL = 7

/**
 * カードに対してできる操作1つ。[refusal] が入っていれば、いまはできない（その理由）。
 * [label] は、何をするかを言い切る文言（できない理由の見出しに使う）。[button] は、ボタンに書く文言
 * （横に2つ並べられるよう、短い言い方があればそれを渡す）。
 */
private class CardAction(
    val label: String,
    val refusal: ActionRefusal?,
    val button: String = label,
    val run: () -> Unit
)

/**
 * カード1枚の欄。押したカードの中身と、いまの状態、できることを出す。
 *
 * - だれのカードでも、見てよいカードなら開ける（相手の表のカード、墓地のカードなど）。操作のボタンは、
 *   自分のカードで自分の番のときだけ出る。処理の途中（[canOperate] が false）は、ボタンは出すが押せない。
 * - できない操作は、ボタンにせず理由を1行で出す（エンジンの `whyCannot…` の文そのまま）。
 *   「そもそも自分から使うものではない」（永続効果・誘発効果・手札の罠）は、誤りではないので赤くしない。
 * - モンスターは、いまの攻撃力・守備力と、元々の値から動いていればその内訳（どのカードの効果で、いつまで）を出す。
 *   カードに掛かっている耐性や制限も並べる。
 * - 左のカードの絵を押すと、カードを大きく見られる（盤面のカードの長押しと同じ）。
 */
@Composable
internal fun CardPanel(
    card: CardInstance,
    controller: DuelController,
    master: MasterData,
    bottomIndex: Int,
    canOperate: Boolean,
    maxHeight: Dp,
    onClose: () -> Unit,
    onShowFull: () -> Unit,
    onStartAttack: () -> Unit,
    /** 低い画面。カードの絵を小さくして、文とボタンの場所を空ける。 */
    compact: Boolean = false
) {
    val state = controller.state
    val engine = controller.engine
    // 開いている間に見てはいけないカードになったら（端末を渡した、手札に戻った、など）、すぐ閉じる。
    val visible = controller.mayInspect(card, bottomIndex)
    LaunchedEffect(visible) { if (!visible) onClose() }
    if (!visible) return

    val viewerIndex = controller.screenViewer(bottomIndex)
    val viewer = state.players[viewerIndex]
    val location = state.locationOf(card)
    val owner = location?.player
    val def = card.card
    val isMonster = def.kind == CardKind.MONSTER
    val onField = location?.zone == ZoneType.MONSTER_ZONE || location?.zone == ZoneType.SPELL_TRAP_ZONE
    val mine = owner === viewer
    // 操作を並べるのは、自分のカードで自分の番のときだけ。相手の番に「自分のターンにしか〜できない」を
    // 何行も並べても、役に立たない。
    val myTurn = mine && state.turnPlayerIndex == viewerIndex && !state.finished

    val revision = controller.revision
    val actions: List<CardAction> = if (!myTurn) emptyList() else remember(card, revision, state.phase, location) {
        buildList {
            val act: (suspend com.cardforge.game.GameEngine.() -> Unit) -> Unit = { block ->
                onClose()
                controller.act(block)
            }
            val zone = location?.zone
            if (zone == ZoneType.HAND && isMonster) {
                // ボタンは「裏側でセット」「通常召喚する」と短く書いて、横に並べる。長い文言（「裏側守備でセットする
                // （2体リリース）」）のままだと、ボタンが縦に2段になり、低い画面では、できない理由や効果の文を読む所が
                // 2行ほどしか残らなかった（レビュー RY-6）。リリースの数は、カードの札（「リリース2体が必要」）に出す。
                val need = def.tributesRequired
                val suffix = if (need > 0) "（${need}体リリース）" else ""
                add(CardAction("通常召喚する$suffix", engine.whyCannotNormalSummon(card, viewer), button = "通常召喚する") {
                    act { normalSummon(card, viewer, asSet = false) }
                })
                add(
                    CardAction(
                        "裏側守備でセットする$suffix",
                        engine.whyCannotNormalSummon(card, viewer, asSet = true),
                        button = "裏側でセット"
                    ) { act { normalSummon(card, viewer, asSet = true) } }
                )
                // 【場所】に手札を指定した効果（手札誘発や自己特殊召喚）は、召喚せずにここから発動する。
                if (def.hasEffect) {
                    add(CardAction("効果を発動する", engine.activationRefusal(card, viewer)) {
                        act { activateCard(card, viewer) }
                    })
                }
            }
            if (zone == ZoneType.HAND && !isMonster) {
                add(CardAction("発動する", engine.activationRefusal(card, viewer)) { act { activateCard(card, viewer) } })
                add(CardAction("セットする", engine.whyCannotSetSpellTrap(card, viewer)) { act { setSpellTrap(card, viewer) } })
            }
            // 場のカードの効果・伏せた魔法や罠・墓地で使う効果。伏せた魔法・罠は「発動する」。
            val effect = if (zone != ZoneType.HAND && zone != ZoneType.DECK && def.hasEffect) {
                val label = if (!isMonster && card.faceDown) "発動する" else "効果を発動する"
                CardAction(label, engine.activationRefusal(card, viewer)) { act { activateCard(card, viewer) } }
            } else null
            if (zone == ZoneType.MONSTER_ZONE && isMonster) {
                add(CardAction("攻撃する", engine.whyCannotStartAttack(card)) { onStartAttack() })
                if (effect != null) add(effect)
                // 何になるかを文言に書く（「表示形式を変更する」だけでは、裏側のカードが表の攻撃表示になることが分からない）。
                when {
                    card.faceDown -> add(
                        CardAction("反転召喚する（表側攻撃表示にする）", engine.whyCannotFlipSummon(card, viewer)) {
                            act { changePosition(card, viewer) }
                        }
                    )

                    card.position == Position.DEFENSE -> add(
                        CardAction("攻撃表示にする", engine.whyCannotChangePosition(card, viewer)) {
                            act { changePosition(card, viewer) }
                        }
                    )

                    else -> add(
                        CardAction("守備表示にする", engine.whyCannotChangePosition(card, viewer)) {
                            act { changePosition(card, viewer) }
                        }
                    )
                }
            }
            if (effect != null && effect !in this) add(effect)
        }
    }
    val possible = actions.filter { it.refusal == null }
    val refused = actions.filter { it.refusal != null }

    // 【制限】の残り回数。発動できる効果のうち、いちばん余裕のあるものを見せる。
    val remaining = if (!myTurn) null else remember(card, revision) {
        def.effect?.clauses?.indices?.mapNotNull { engine.remainingActivations(card, it, viewer) }?.maxOrNull()
    }

    DuelPanel(
        title = def.name,
        maxHeight = maxHeight,
        eyebrow = cardWhere(card, controller, viewerIndex),
        onClose = onClose,
        // 低い画面では、名前は2行まで（全部は、カードの絵を押した大きな表示で読める）。
        titleLines = if (compact) 2 else 4,
        buttons = if (possible.isEmpty()) null else {
            {
                // ボタンの文字だけ、拡大を抑える（低い画面では盤面と同じ 1.15 倍まで、ほかは 1.3 倍まで）。
                // 端末の文字を大きくしていると、半分の幅のボタンで「守備表示にす／る」と1文字だけ折り返し、
                // ボタンが2行ぶんの高さになって、上の読む所がさらに狭くなる。
                CappedFontScale(if (compact) 1.15f else 1.3f) {
                    val best = possible.first()
                    val rest = possible.drop(1)
                    if (rest.size == 1 && best.button.length <= SHORT_LABEL && rest[0].button.length <= SHORT_LABEL) {
                        // 短い文言の操作が2つだけなら、横に並べて欄を低くする（主役は右）。
                        ButtonPair { half ->
                            SecondaryButton(rest[0].button, half, enabled = canOperate, onClick = rest[0].run)
                            PrimaryButton(best.button, half, enabled = canOperate, onClick = best.run)
                        }
                    } else {
                        // いちばん上の操作を主役のボタンに、残りは2つずつ並べる。
                        PrimaryButton(best.button, Modifier.fillMaxWidth(), enabled = canOperate, onClick = best.run)
                        rest.chunked(2).forEach { pair ->
                            ButtonPair { half ->
                                pair.forEach { action ->
                                    SecondaryButton(action.button, half, enabled = canOperate, onClick = action.run)
                                }
                            }
                        }
                    }
                }
            }
        }
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            WithCardNames(master) {
                CardFace(
                    def,
                    Modifier
                        .width(if (compact) 56.dp else 72.dp)
                        .aspectRatio(CARD_ASPECT)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable(onClickLabel = "大きく見る", role = Role.Button, onClick = onShowFull)
                        // 絵の中の文字は読み上げない（名前は見出しにある）。
                        .clearAndSetSemantics { contentDescription = "カードを大きく見る" },
                    atk = if (isMonster) engine.atkOf(card) else null,
                    def = if (isMonster) engine.defOf(card) else null
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FlowRowSimple {
                    Tag(def.kind.label, color = kindTextColor(def.kind))
                    if (def.isToken) Tag("トークン")
                    if (onField) Tag(if (isMonster) card.displayPosition.label else if (card.faceDown) "裏側" else "表側")
                    // 手札のモンスター：通常召喚・セットに要るリリースの数（レベル5以上）。
                    if (location?.zone == ZoneType.HAND && def.tributesRequired > 0) {
                        Tag("リリース${def.tributesRequired}体が必要", color = Gold)
                    }
                }
                if (isMonster) {
                    Text(
                        "★${def.level}　${master.attributeName(def.attributeId)}／${master.raceName(def.raceId)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                    val atk = engine.atkOf(card)
                    val dfn = engine.defOf(card)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                        StatNow("ATK", atk, def.atk)
                        StatNow("DEF", dfn, def.def)
                    }
                }
                // 乗っているカウンターは種類ごとに見せる。
                card.counters.filter { it.value > 0 }.forEach { (id, n) ->
                    Text(
                        "${master.counterName(id.takeIf { it != "counter" })} ×$n",
                        style = MaterialTheme.typography.bodySmall,
                        color = AccentBright
                    )
                }
            }
        }

        // できない操作とその理由は、カードの絵のすぐ下に置く。効果の文より下に置くと、低い画面では欄の外に
        // 隠れて、「ボタンが出ない理由」が送らないと読めなかった（360x640・文字1.3倍）。
        if (refused.isNotEmpty()) {
            PanelSection("いまはできないこと") {
                // 理由が同じ操作（もう通常召喚をしたあとの、召喚とセット）は、1つにまとめる。同じ文が続けて2度並ぶと、
                // 低い画面では、それだけで欄が埋まった。
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    refused.groupBy { it.refusal!! }.forEach { (refusal, same) ->
                        RefusedLine(same.joinToString("・") { it.label }, refusal)
                    }
                }
            }
        }

        // いまの状態：攻守の内訳と、掛かっている効果。
        if (isMonster && onField) {
            val atkParts = remember(card, revision) { engine.statBreakdown(card, StatKind.ATK, viewer) }
            val defParts = remember(card, revision) { engine.statBreakdown(card, StatKind.DEF, viewer) }
            BreakdownLines(atkParts)
            BreakdownLines(defParts)
        }
        val status = remember(card, revision, state.phase) {
            // 攻守の増減は、上の内訳に出している。
            engine.statusOf(card, viewer).filter { it.kind != StatusKind.STAT }
        }
        if (status.isNotEmpty()) {
            PanelSection("このカードに掛かっている効果") {
                status.forEach { line -> Bullet(line.sentence, OnSurface) }
            }
        }

        if (remaining != null) {
            Text(
                "【制限】このターンの残り発動回数: $remaining",
                style = MaterialTheme.typography.bodySmall,
                color = if (remaining > 0) AccentBright else OnSurfaceMuted
            )
        }

        // 効果の文はいちばん下。長い文が欄からはみ出しても、上の「いまの状態」は隠れない
        // （文の途中で切れるので、続きがあることも分かる）。
        val text = remember(def, master) { EffectTextRenderer.render(def, master) }
        if (text.isBlank()) {
            Text(
                def.flavor.ifBlank { "効果を持たないカード。" },
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
        } else {
            EffectTextView(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * カードの絵が属性の色・種族の紋章になるよう、名前の表を配る（[LocalMasterData]）。
 * アプリでは AppRoot が配っているが、盤面だけを置いた場面でも同じ絵になるようにする。
 */
@Composable
private fun WithCardNames(master: MasterData, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMasterData provides master, content = content)
}

/** 「ATK 3500」。元々の値から上がっていれば緑、下がっていれば赤。 */
@Composable
private fun StatNow(label: String, value: Int, base: Int) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted, maxLines = 1)
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleMedium.numeral(),
            color = when {
                value > base -> Boost
                value < base -> DangerText
                else -> OnSurface
            },
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 攻撃力・守備力の内訳。元々の値から動いているときだけ出す。 */
@Composable
private fun BreakdownLines(breakdown: StatBreakdown?) {
    if (breakdown == null || breakdown.parts.isEmpty()) return
    PanelSection(breakdown.headline) {
        breakdown.parts.forEach { part ->
            Bullet(part.text, if (part.amount >= 0) Boost else DangerText)
        }
    }
}

/** 欄の中の小さな区切り。見出しと、その下の数行。 */
@Composable
internal fun PanelSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(Surface3.copy(alpha = 0.5f))
            .padding(horizontal = Space.sm, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(Space.xxs)
    ) {
        // 見出しは太く。中の文と大きさが同じなので、太さで分ける。
        Text(title, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = OnSurfaceVariant)
        content()
    }
}

@Composable
private fun Bullet(text: String, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text("・", style = MaterialTheme.typography.bodySmall, color = color)
        EvenText(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** できない操作と、その理由。 */
@Composable
private fun RefusedLine(label: String, refusal: ActionRefusal) {
    // 「自分から使うものではない」は誤りではないので、目立たせない。決まりで禁じられているものだけ赤くする。
    val color = when (refusal.kind) {
        RefusalKind.NOT_ALLOWED -> DangerText
        RefusalKind.NOT_NOW -> OnSurface
        RefusalKind.NOT_NEEDED -> OnSurfaceVariant
    }
    Column(Modifier.semantics(mergeDescendants = true) { }) {
        EvenText(label, style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted)
        EvenText(refusal.text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** そのカードがどこにあるか（だれの、どこの）。欄の見出しの上に出す。 */
private fun cardWhere(card: CardInstance, controller: DuelController, viewerIndex: Int): String {
    val state = controller.state
    val loc = state.locationOf(card) ?: return "カード"
    val whose = if (loc.player.index == viewerIndex) "自分" else loc.player.name
    val where = when (loc.zone) {
        ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD -> "フィールド"
        else -> loc.zone.label
    }
    return "${whose}の$where"
}

// ---------------------------------------------------------------------------
// 攻撃の相手を選ぶ欄
// ---------------------------------------------------------------------------

/**
 * 攻撃する相手を選ぶ欄。攻撃できる相手を並べ、それぞれに「攻撃したらどうなるか」の見通しを添える
 * （エンジンの [com.cardforge.game.GameEngine.previewAttack] の文そのまま。だれも応答しなかった場合の結果）。
 *
 * 見ている人から見えない裏側のモンスターは、裏面と「〇〇の裏側のカード」で出し、結果は「分からない」になる
 * （中身から決まる値は、エンジンが返さない）。行を押すと、その相手に攻撃する。盤面の相手を押しても同じ。
 */
@Composable
internal fun AttackPanel(
    attacker: CardInstance,
    controller: DuelController,
    bottomIndex: Int,
    canOperate: Boolean,
    maxHeight: Dp,
    onAttack: (CardInstance?) -> Unit,
    onCancel: () -> Unit,
    onOtherActions: () -> Unit
) {
    val state = controller.state
    val engine = controller.engine
    val viewerIndex = controller.screenViewer(bottomIndex)
    val revision = controller.revision
    val targets = remember(attacker, revision, state.phase) { engine.attackTargets() }
    val direct = remember(attacker, revision, state.phase) { engine.canAttackDirectlyWith(attacker) }

    DuelPanel(
        title = "攻撃する相手を選ぶ",
        maxHeight = maxHeight,
        eyebrow = "「${attacker.card.name}」 攻撃力 ${engine.atkOf(attacker)}",
        buttons = {
            ButtonPair { half ->
                OutlineButton("やめる", half, onClick = onCancel)
                SecondaryButton("ほかの操作", half, onClick = onOtherActions)
            }
        }
    ) {
        if (direct) {
            val preview = remember(attacker, revision) { engine.previewAttack(attacker, null, viewerIndex) }
            AttackRow(
                title = "直接攻撃",
                detail = null,
                preview = preview,
                enabled = canOperate,
                // 攻撃の相手はプレイヤー本人。盤面の欄にある、名前の頭文字の丸を置く（カードの行と、左の端がそろう）。
                // 行のほかの絵と同じく、読み上げない（「C、直接攻撃、…」と、知らない文字から始まってしまう）。
                leading = {
                    Box(Modifier.clearAndSetSemantics { }) {
                        PlayerInitial(state.players[1 - state.turnPlayerIndex].name, background = Surface1)
                    }
                },
                onClick = { onAttack(null) }
            )
        }
        targets.forEach { target ->
            val known = state.mayKnow(target, viewerIndex)
            val preview = remember(attacker, target, revision) { engine.previewAttack(attacker, target, viewerIndex) }
            AttackRow(
                title = if (known) target.card.name else state.hiddenLabel(target),
                detail = if (!known) null
                else if (target.displayPosition.isDefense) "守備表示　守備力 ${engine.defOf(target)}"
                else "攻撃表示　攻撃力 ${engine.atkOf(target)}",
                preview = preview,
                enabled = canOperate,
                leading = {
                    if (known) CardThumb(target.card, ThumbSize.S)
                    else CardBack(
                        Modifier
                            .width(ThumbSize.S.width)
                            .aspectRatio(CARD_ASPECT)
                    )
                },
                onClick = { onAttack(target) }
            )
        }
        if (!direct && targets.isEmpty()) {
            Text("攻撃できる相手がいない。", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        }
    }
}

/** 攻撃の相手1つ。名前、いまの表示形式と値、攻撃したときの見通し。 */
@Composable
private fun AttackRow(
    title: String,
    detail: String?,
    preview: AttackPreview,
    enabled: Boolean,
    leading: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(shape)
            .background(Surface3)
            .border(Dimens.hairline, Danger.copy(alpha = 0.55f), shape)
            .clickable(enabled = enabled, onClickLabel = "攻撃する", role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.sm, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        Box(Modifier.width(ThumbSize.S.width), contentAlignment = Alignment.Center) { leading() }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            // 名前は1行を丸ごと使う（表示形式と値を横に並べると、文字の大きい端末で名前が「機械…」まで削られる）。
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.labelSmall, color = OnSurfaceVariant, maxLines = 1)
            }
            // 見通しの文。決着がつくときは金色、攻撃できない・戦闘にならないときは沈めた色で出す。
            EvenText(
                preview.text,
                style = MaterialTheme.typography.bodySmall,
                color = when (preview) {
                    is AttackPreview.Battle -> if (preview.lethal) GoldBright else OnSurfaceVariant
                    is AttackPreview.Unknown -> OnSurfaceVariant
                    else -> OnSurfaceMuted
                }
            )
        }
        Text("攻撃", style = MaterialTheme.typography.labelLarge, color = if (enabled) DangerText else Disabled)
    }
}

// ---------------------------------------------------------------------------
// プレイヤーに掛かっている効果の欄
// ---------------------------------------------------------------------------

/** [player] にいま掛かっている効果（制限・許可・通常召喚の回数）を文で並べる。エンジンの文そのまま。 */
@Composable
internal fun PlayerStatusPanel(
    player: PlayerState,
    controller: DuelController,
    bottomIndex: Int,
    maxHeight: Dp,
    onClose: () -> Unit
) {
    val viewer = controller.state.players[controller.screenViewer(bottomIndex)]
    val lines = remember(player, controller.revision, controller.state.phase) {
        controller.engine.playerStatus(player, viewer)
    }
    DuelPanel(
        title = "${player.name}に掛かっている効果",
        maxHeight = maxHeight,
        onClose = onClose
    ) {
        if (lines.isEmpty()) {
            Text("いま掛かっている効果はありません。", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        } else {
            lines.forEach { line -> Bullet(line.sentence, OnSurface) }
        }
    }
}
