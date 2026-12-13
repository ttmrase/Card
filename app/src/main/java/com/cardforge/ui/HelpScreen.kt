package com.cardforge.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.Accent
import com.cardforge.ui.theme.Danger
import com.cardforge.ui.theme.Gold
import com.cardforge.ui.theme.Ink
import com.cardforge.ui.theme.Surface1
import com.cardforge.ui.theme.Surface2
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ===========================================================================
// 遊び方（アプリの中の手引き）
// ===========================================================================
//
// デュエルの途中でも開いて、知りたいところだけ拾い読みできるようにしてある。
// 文は短く、絵で分かるものは絵にする。書いてある決まりはエンジンの動きに合わせてある
// （変えたときは、ここも直すこと）。

/** 手引きの章。画面の上のタブになる。 */
enum class HelpTopic(val label: String) {
    RULES("ルール"),
    DUEL_SCREEN("デュエル画面"),
    EFFECT_TEXT("効果の書き方")
}

/**
 * 遊び方の画面。[topic] の章を開いた状態で始まる。
 *
 * 開いている章と、章ごとの読んでいた位置は、上に別の画面を重ねて戻ってきても、
 * Android に画面を作り直されても残る。
 */
@Composable
fun HelpScreen(topic: HelpTopic, onBack: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(topic) }
    // 章ごとに、読んでいた位置を別々に持つ。章を行き来しても続きから読める。
    val scrolls = HelpTopic.entries.map { key(it) { rememberScrollState() } }
    // 上の「項目の並び」の横の位置も章ごとに持つ。1つを使い回すと、ある章で並びを送ったあと別の章を開いたとき、
    // その章の最初の項目が左の外に隠れたまま始まってしまう。
    val chipScrolls = HelpTopic.entries.map { key(it) { rememberScrollState() } }
    // 見出しの位置（章の中身の上端からの px）。上の「項目の並び」から飛ぶのに使う。
    val tops = remember { HelpTopic.entries.map { HashMap<Int, Int>() } }
    val scope = rememberCoroutineScope()
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }

    ScreenScaffold(title = "遊び方", onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            HelpTabs(selected = tab, onSelect = { tab = it })
            HelpJumpRow(
                blocks = helpBlocks(tab),
                scroll = chipScrolls[tab.ordinal],
                onJump = { index ->
                    val scroll = scrolls[tab.ordinal]
                    val y = tops[tab.ordinal][index] ?: 0
                    scope.launch { scroll.animateScrollTo((y - gap).coerceAtLeast(0)) }
                }
            )
            AnimatedContent(
                targetState = tab,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                // 章の切り替えは、その場で入れ替わるだけ（横には動かさない）。
                transitionSpec = { fadeIn(tween(160, delayMillis = 60)) togetherWith fadeOut(tween(60)) },
                label = "遊び方の章"
            ) { shown ->
                HelpPage(
                    blocks = helpBlocks(shown),
                    scroll = scrolls[shown.ordinal],
                    onPlaced = { index, y -> tops[shown.ordinal][index] = y },
                    go = { tab = it }
                )
            }
        }
    }
}

/** ひとまとまりの説明。[chip] は上の「項目の並び」に出す短い名前。 */
private class HelpBlock(
    val title: String,
    val chip: String = title,
    val content: @Composable ColumnScope.(go: (HelpTopic) -> Unit) -> Unit
)

private fun helpBlocks(topic: HelpTopic): List<HelpBlock> = when (topic) {
    HelpTopic.RULES -> HelpRulesBlocks
    HelpTopic.DUEL_SCREEN -> HelpDuelBlocks
    HelpTopic.EFFECT_TEXT -> HelpEffectBlocks
}

// ---------------------------------------------------------------------------
// 画面の骨組み
// ---------------------------------------------------------------------------

/** 文字の大きさの設定が大きくても、[maxDp] より大きくはしない文字サイズ。狭い場所の1行の見出し用。 */
@Composable
private fun helpCappedSp(sp: Float, maxDp: Float): TextUnit = with(LocalDensity.current) {
    minOf(sp.sp.toDp().value, maxDp).dp.toSp()
}

/**
 * 決まった大きさの小さな枠（丸い番号、フェイズの札）に入れる文字の形。
 *
 * 行の高さを文字に合わせて詰める。詰めないと、まわりの本文用の行の高さ（文字よりずっと高い）を
 * 引き継いで、文字が枠の下へ押し出されて欠ける。
 */
@Composable
private fun helpTinyStyle(sp: Float, maxDp: Float, color: Color): TextStyle {
    val size = helpCappedSp(sp, maxDp)
    return TextStyle(
        color = color,
        fontSize = size,
        fontWeight = FontWeight.Bold,
        lineHeight = size * 1.2f,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        textAlign = TextAlign.Center
    )
}

@Composable
private fun HelpTabs(selected: HelpTopic, onSelect: (HelpTopic) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Surface1)
            .selectableGroup()
    ) {
        HelpTopic.entries.forEach { topic ->
            val on = topic == selected
            Column(
                Modifier
                    .weight(1f)
                    .height(48.dp)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(topic) }),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        topic.label,
                        // 3つ並べて1行に収めるため、大きくなりすぎないようにする。
                        fontSize = helpCappedSp(14f, 16f),
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) Gold else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )
                }
                // いま開いている章の印。
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                        .background(if (on) Gold else Color.Transparent)
                )
            }
        }
    }
}

/**
 * その章の項目の並び。押すと、その項目まで送る。
 * 途中まで読んでいても上に残っているので、知りたい項目へすぐ行ける。
 */
@Composable
private fun HelpJumpRow(blocks: List<HelpBlock>, scroll: ScrollState, onJump: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Ink)
            .horizontalScroll(scroll)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEachIndexed { index, block ->
            // 押せる範囲は高さ 48dp。見た目の丸い札はその中の 34dp。
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "この項目へ進む",
                        onClick = { onJump(index) }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Surface2)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        block.chip,
                        style = MaterialTheme.typography.labelLarge,
                        color = Accent,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun HelpPage(
    blocks: List<HelpBlock>,
    scroll: ScrollState,
    onPlaced: (index: Int, y: Int) -> Unit,
    go: (HelpTopic) -> Unit
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                // 横に広い画面でも、1行が長くなりすぎないようにする。
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            blocks.forEachIndexed { index, block ->
                SectionCard(
                    title = block.title,
                    modifier = Modifier.onGloballyPositioned {
                        onPlaced(index, it.positionInParent().y.roundToInt())
                    }
                ) {
                    block.content(this, go)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 文の部品
// ---------------------------------------------------------------------------

/** 「**」で挟んだところを太く目立たせた文にする。拾い読みで、数字や言葉が先に目に入るように。 */
@Composable
private fun helpRich(text: String): AnnotatedString {
    val strong = MaterialTheme.colorScheme.onSurface
    return remember(text, strong) {
        buildAnnotatedString {
            text.split("**").forEachIndexed { index, part ->
                if (index % 2 == 1) {
                    withStyle(SpanStyle(color = strong, fontWeight = FontWeight.Bold)) { append(part) }
                } else {
                    append(part)
                }
            }
        }
    }
}

/** 箇条書きの1行。 */
@Composable
private fun HelpPoint(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "•",
            style = MaterialTheme.typography.bodyMedium,
            color = Gold,
            // 読み上げでは点を読ませない。
            modifier = Modifier.clearAndSetSemantics { }
        )
        Text(
            helpRich(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 項目の中の小さな見出し。 */
@Composable
private fun HelpSubhead(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(top = 4.dp)
            .semantics { heading() }
    )
}

/** 絵や例に添える、控えめな一言。 */
@Composable
private fun HelpNote(text: String, modifier: Modifier = Modifier) {
    Text(
        helpRich(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/**
 * 言葉とその説明の1行。
 * 文字を大きくしていて言葉が長いときは、言葉の下に説明を置く（横に並べると説明が細長くなって読みにくい）。
 */
@Composable
private fun HelpTerm(term: String, text: String, color: Color = Accent, chars: Int = term.length) {
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyMedium
    if (density.fontScale > 1.15f && chars > 3) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(term, style = style, fontWeight = FontWeight.Bold, color = color)
            Text(helpRich(text), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        // 言葉の列の幅をそろえて、説明の左端を一直線にする。
        val termWidth = with(density) { (style.fontSize.value * chars + 2f).sp.toDp() }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                term,
                style = style,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.width(termWidth)
            )
            Text(
                helpRich(text),
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** 番号つきの手順の1つ。 */
@Composable
private fun HelpStep(number: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Gold),
            contentAlignment = Alignment.Center
        ) {
            Text(number.toString(), style = helpTinyStyle(12f, 13f, Ink), maxLines = 1)
        }
        Text(
            helpRich(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

/** カードテキストの例。本物のカードと同じ色分けで見せる。 */
@Composable
private fun HelpExampleBox(example: HelpExamples.Example, note: String? = null) =
    HelpExampleBox(caption = "例：「${example.card}」", text = example.text, note = note)

@Composable
private fun HelpExampleBox(caption: String, text: String, note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Ink)
            .border(1.dp, Surface2, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(caption, style = MaterialTheme.typography.labelMedium, color = Gold)
        EffectTextView(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp)
        )
        if (note != null) HelpNote(note)
    }
}

/** 別の章へ行く行。 */
@Composable
private fun HelpLink(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Surface2)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = Accent,
            modifier = Modifier.weight(1f)
        )
        Text("›", style = MaterialTheme.typography.titleMedium, color = Accent)
    }
}

// ---------------------------------------------------------------------------
// 絵の部品
// ---------------------------------------------------------------------------

private val HelpPictureSize = 72.dp

// 絵に使うカード。最初から入っているカードと同じ名前と数字にしてある。
private val HelpMonster = CardDef(
    id = "help-monster", name = "岩石の門番", kind = CardKind.MONSTER, level = 4, atk = 1800, def = 1500
)
private val HelpDragon = CardDef(
    id = "help-dragon", name = "アララギの守護竜", kind = CardKind.MONSTER, level = 7, atk = 2500, def = 2000
)
private val HelpTrap = CardDef(id = "help-trap", name = "静寂の結界", kind = CardKind.TRAP)

/**
 * 小さなカードの絵。盤面と同じ部品（[CardFace] と [CardBack]）で描く。
 *
 * [sideways] は横向き（守備表示）、[faceDown] は裏面だけ、[veiled] は表の上に裏面を薄く重ねたもの
 * （自分の伏せカード）。[ring] を渡すと縁を光らせる。
 */
@Composable
private fun HelpCardPicture(
    description: String,
    card: CardDef = HelpMonster,
    sideways: Boolean = false,
    faceDown: Boolean = false,
    veiled: Boolean = false,
    ring: Color? = null,
    ringWidth: Dp = 2.dp,
    atk: Int? = null,
    counters: Int = 0
) {
    val density = LocalDensity.current
    // 小さな絵なので、カードの中の文字は「文字の大きさ」の設定で大きくしない（はみ出してしまう）。
    CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
        Box(
            Modifier
                .size(HelpPictureSize)
                .clearAndSetSemantics { contentDescription = description },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .height(HelpPictureSize - 6.dp)
                    .aspectRatio(CARD_ASPECT)
                    .graphicsLayer { rotationZ = if (sideways) 90f else 0f }
                    .then(
                        if (ring == null) Modifier else Modifier.drawWithContent {
                            drawContent()
                            val r = 5.dp.toPx()
                            drawRoundRect(ring, cornerRadius = CornerRadius(r, r), style = Stroke(ringWidth.toPx()))
                        }
                    )
            ) {
                if (faceDown) {
                    CardBack(Modifier.fillMaxSize())
                } else {
                    CardFace(card, Modifier.fillMaxSize(), atk = atk)
                    if (veiled) {
                        CardBack(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = 0.6f }
                        )
                    }
                }
                if (counters > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(counters.toString(), style = helpTinyStyle(10f, 10f, Ink), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** 左に絵、右にその意味。 */
@Composable
private fun HelpPictureRow(title: String, text: String, picture: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        picture()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                helpRich(text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private class HelpPicture(val label: String, val picture: @Composable () -> Unit)

/** 絵を横に並べて、下に短い名前を付ける。3つまで。 */
@Composable
private fun HelpPictureTrio(vararg items: HelpPicture) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        items.forEach { item ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item.picture()
                Text(
                    item.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

private val HelpPhases = listOf(
    Triple("DP", "ドロー", "デッキから1枚引く（自動）。"),
    Triple("M1", "メイン1", "召喚・セット・カードの発動・表示形式の変更。"),
    Triple("BP", "バトル", "モンスターで攻撃する。"),
    Triple("M2", "メイン2", "メイン1と同じことができる。"),
    Triple("EP", "エンド", "手札が**6枚**を超えていたら、6枚になるまで捨てる。")
)

/** フェイズの並び。盤面の中央の帯と同じ見た目で、[current] 番目を金色にする。 */
@Composable
private fun HelpPhaseStrip(current: Int) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Surface2)
            .border(0.5.dp, Gold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = "フェイズの並び。DP、M1、BP、M2、EP。" },
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        HelpPhases.forEachIndexed { index, (short, _, _) ->
            HelpPhasePill(short, current = index == current, passed = index < current)
        }
    }
}

@Composable
private fun HelpPhasePill(short: String, current: Boolean, passed: Boolean = false) {
    Box(
        Modifier
            .size(width = 34.dp, height = 24.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(
                when {
                    current -> Gold
                    passed -> Color.White.copy(alpha = 0.06f)
                    else -> Color.Transparent
                }
            )
            .border(0.5.dp, if (current) Gold else Color.White.copy(alpha = 0.15f), RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            short,
            style = helpTinyStyle(
                11f, 12f,
                when {
                    current -> Ink
                    passed -> Color.White.copy(alpha = 0.35f)
                    else -> Color.White.copy(alpha = 0.7f)
                }
            ),
            maxLines = 1
        )
    }
}

/** フェイズ1つの説明。左に帯と同じ札、右に名前とできること。 */
@Composable
private fun HelpPhaseRow(short: String, name: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        HelpPhasePill(short, current = false)
        Text(
            helpRich("**$name**　$text"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 同じ幅の小さな札を横に並べる（リリースの数など、3つの場合を見比べるもの）。 */
@Composable
private fun HelpTiles(vararg tiles: Pair<String, String>) {
    // 高さは、いちばん行の多い札にそろえる。
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.forEach { (head, body) ->
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface2)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
            ) {
                Text(
                    head,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Gold,
                    textAlign = TextAlign.Center
                )
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * 戦闘の結果の1行。左に比べた結果、右に起きること。
 * 文字を大きくしているときは上下に並べる（左の列が狭くて、言葉が途中で折れるため）。
 */
@Composable
private fun HelpOutcome(case: String, result: String) {
    val box = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .background(Surface2)
        .padding(horizontal = 10.dp, vertical = 8.dp)
    val style = MaterialTheme.typography.bodyMedium
    val strong = MaterialTheme.colorScheme.onSurface
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    if (LocalDensity.current.fontScale > 1.15f) {
        Column(box, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(case, style = style, fontWeight = FontWeight.Bold, color = strong)
            Text(helpRich(result), style = style, color = soft)
        }
    } else {
        Row(box, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(case, style = style, fontWeight = FontWeight.Bold, color = strong, modifier = Modifier.weight(0.42f))
            Text(helpRich(result), style = style, color = soft, modifier = Modifier.weight(0.58f))
        }
    }
}

/** 盤面のならびの図の1段。 */
@Composable
private fun HelpMapRow(name: String, detail: String?, tint: Color, strong: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = if (strong) 0.22f else 0.10f))
            .border(0.5.dp, tint.copy(alpha = if (strong) 0.7f else 0.3f), RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            name,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (detail != null) {
            Text(
                detail,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** 上のボタンの説明の1行。 */
@Composable
private fun HelpIconRow(icon: ImageVector, name: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Surface2),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
        }
        Text(
            helpRich("**$name**　$text"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 効果の文を、選ぶ順の部品に分けて見せる。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HelpSentenceParts(vararg parts: Pair<String, String>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.forEach { (role, words) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(role, style = MaterialTheme.typography.labelSmall, color = Accent)
                Box(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Surface2)
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        words,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

// ===========================================================================
// 章「ルール」
// ===========================================================================

private val HelpRulesBlocks = listOf(
    HelpBlock("勝ち負け") {
        HelpPoint("お互いのライフ（LP）は **8000**。先に **0** になったほうの負け。")
        HelpPoint("デッキが0枚のときにカードを引くことになったら、その人の負け。")
    },

    HelpBlock("デッキと最初の手札", chip = "準備") {
        HelpPoint("デッキは **20〜60枚**。同じカードは **3枚まで**。")
        HelpPoint("最初の手札は **5枚**。")
        HelpPoint("先攻の最初のターンだけ、**ドローもバトルも無い**。")
    },

    HelpBlock("1ターンの流れ", chip = "ターン") {
        HelpPhaseStrip(current = 1)
        HelpNote("盤面の中央にある並び。いまのフェイズが金色になる。")
        HelpPhases.forEach { (short, name, text) -> HelpPhaseRow(short, name, text) }
        HelpPoint("**「次のフェイズ」**で1つ先へ進む。")
        HelpPoint("**「ターン終了」**を押すと、残りを飛ばして相手のターンになる。")
    },

    HelpBlock("モンスターを出す", chip = "召喚") {
        HelpPoint("手札のモンスターをタップして、**通常召喚**（表側攻撃表示）か**セット**（裏側守備表示）を選ぶ。")
        HelpPoint("通常召喚とセットは、**合わせて1ターンに1回**。自分のメインフェイズだけ。")
        HelpSubhead("レベル（★）が高いモンスターにはリリースが要る")
        HelpTiles("★4以下" to "なし", "★5・6" to "1体", "★7以上" to "2体")
        HelpNote("リリース＝自分の場のモンスターを選んで墓地へ送ること。")
        HelpPoint("カードの効果で出す**特殊召喚**は、この回数に数えない。リリースも要らない。")
        HelpPoint("モンスターを置けるのは **5体まで**。")
    },

    HelpBlock("表示形式", chip = "表示形式") {
        HelpPictureTrio(
            HelpPicture("攻撃表示") { HelpCardPicture("たて向きの表のカード") },
            HelpPicture("守備表示") { HelpCardPicture("よこ向きの表のカード", sideways = true) },
            HelpPicture("裏側守備") { HelpCardPicture("よこ向きの裏のカード", sideways = true, faceDown = true) }
        )
        HelpPoint("攻撃できるのは**攻撃表示**（たて向き）のモンスターだけ。")
        HelpPoint("自分のメインフェイズに、モンスターをタップして**「表示形式を変更する」**。1体につき1ターンに1回。")
        HelpPoint("**出したターン**と、**攻撃したあと**は変えられない。")
        HelpPoint("裏側のモンスターは、変更すると表側攻撃表示になる。")
    },

    HelpBlock("戦闘") {
        HelpPoint("**バトルフェイズ**に、攻撃表示のモンスターで攻撃する。1体につき1ターンに1回。")
        HelpSubhead("相手が攻撃表示のとき（攻撃力どうしを比べる）")
        HelpOutcome("高いほうが勝ち", "負けたモンスターを破壊。その持ち主に**差の分**のダメージ。")
        HelpOutcome("同じ", "両方とも破壊。ダメージは無い。")
        HelpSubhead("相手が守備表示のとき（自分の攻撃力と、相手の守備力を比べる）")
        HelpOutcome("攻撃力が高い", "相手のモンスターを破壊。ダメージは無い。")
        HelpOutcome("守備力が高い", "攻撃した側に**差の分**のダメージ。どちらも破壊されない。")
        HelpOutcome("同じ", "何も起きない。")
        HelpSubhead("相手の場にモンスターがいないとき")
        HelpOutcome("直接攻撃", "相手に**攻撃力の分**のダメージ。")
        HelpNote("例：攻撃力2500で、攻撃表示の1800を攻撃 → 相手のモンスターを破壊し、相手に700ダメージ。")
        HelpPoint("相手の場にモンスターが1体でもいる間は、直接攻撃できない。")
        HelpPoint("裏側のモンスターは、攻撃されると表（守備表示）になる。")
    },

    HelpBlock("魔法と罠", chip = "魔法・罠") {
        HelpTerm("魔法", HelpRules.SPELL_TIMING, color = Gold)
        HelpTerm("罠", "先に伏せておく。**伏せたターンには発動できない**。次のターンからは、自分のターンにも、相手の行動への応答にも使える。", color = Gold, chars = 2)
        // 手札の【誘発即時】の魔法は応答に使えるが、伏せた魔法は使えない（GameEngine の activationChoices・cardActivationIsQuick）。
        HelpPoint(HelpRules.QUICK_SPELL_IN_HAND)
        HelpPoint(HelpRules.SET_SPELL_NO_RESPONSE)
        HelpPoint("伏せたカードは、相手には裏しか見えない。")
        HelpPoint("発動した魔法・罠は、ふつう墓地へ行く。「**【発動後】そのまま残す**」と書かれたカードは場に残り、効果が続く。")
        HelpPoint("魔法・罠を置けるのは **5枚まで**。")
    },

    HelpBlock("相手の行動に応答する", chip = "応答") {
        HelpPoint("相手が次のどれかをしたとき、使えるカードがあれば「発動しますか」と聞かれる。")
        HelpTerm("発動", "カードや効果を発動した。", color = Gold)
        HelpTerm("召喚", "モンスターを通常召喚した。", color = Gold)
        HelpTerm("攻撃", "攻撃を宣言した。", color = Gold)
        HelpSubhead("応答に使えるカード")
        HelpPoint("前のターンまでに伏せた**罠**。")
        HelpPoint("**【誘発即時】**と書かれた効果（伏せた魔法のものは使えない）。")
        HelpPoint("「**無効にする**」効果で応答すると、その発動・召喚・攻撃を止められる。召喚を止められたモンスターは破壊される。")
        HelpPoint("応答に対して、さらに応答することはできない。")
    },

    HelpBlock("効果の種類", chip = "効果") { go ->
        HelpTerm("自分で使う", "自分のメインフェイズに、カードをタップして「発動する」か「効果を発動する」。", color = Gold, chars = 6)
        // 一度断った【任意】は、同じ操作の中ではもう聞かれない（GameEngine の誘発の断り。y2 契約 12.2 の4）。
        HelpTerm("【任意】", "書かれた出来事が起きたとき、使うかどうか聞かれる。" + HelpRules.OPTIONAL_DECLINED, chars = 6)
        HelpTerm("【強制】", "書かれた出来事が起きたとき、自動で発動する。", chars = 6)
        // 裏側のカードの効果は働かない（GameEngine の continuousFrom）。伏せた魔法・罠は、カードを発動して表にするまで何もしない。
        HelpTerm(
            "〜限り",
            "「存在する限り」と書かれた効果。表になって場にある間ずっと働き、発動は要らない。" +
                "ただし魔法・罠は、カードを発動して表にしておく（伏せたままでは働かない）。",
            color = Gold,
            chars = 6
        )
        HelpTerm("【誘発即時】", "相手のターンでも、相手の行動への応答でも使える。", chars = 6)
        HelpLink("テキストの読みかたは「効果の書き方」へ") { go(HelpTopic.EFFECT_TEXT) }
    }
)

// ===========================================================================
// 章「デュエル画面」
// ===========================================================================

private val HelpDuelBlocks = listOf(
    HelpBlock("画面のならび", chip = "ならび") {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            HelpMapRow("相手の欄", "LP・デッキ・墓地・除外", Danger)
            HelpMapRow("相手の手札", "裏向き", Danger)
            HelpMapRow("相手の魔法・罠", null, Danger)
            HelpMapRow("相手のモンスター", null, Danger)
            HelpMapRow("中央の帯", "フェイズとボタン", Gold, strong = true)
            HelpMapRow("自分のモンスター", null, Accent)
            HelpMapRow("自分の魔法・罠", null, Accent)
            HelpMapRow("自分の欄", "LP・デッキ・墓地・除外", Accent)
            HelpMapRow("自分の手札", "ここから出す", Accent)
        }
        HelpNote("上半分が相手、下半分が自分。真ん中で向かい合う。")
    },

    HelpBlock("カードの見た目", chip = "カード") {
        HelpPictureRow("攻撃表示", "たて向き。攻撃できる。") {
            HelpCardPicture("たて向きの表のカード")
        }
        HelpPictureRow("守備表示", "よこ向き。攻撃はできない。") {
            HelpCardPicture("よこ向きの表のカード", sideways = true)
        }
        HelpPictureRow("裏側（相手のカード）", "中身は見えない。モンスターは、攻撃されると表になる。") {
            HelpCardPicture("よこ向きの裏のカード", sideways = true, faceDown = true)
        }
        HelpPictureRow("裏側（自分のカード）", "自分には中身がうっすら見える。伏せた魔法・罠も同じ。") {
            HelpCardPicture("裏が薄く重なった表のカード", card = HelpTrap, veiled = true)
        }
        HelpPictureRow("攻守の数字の色", "**緑**は効果で上がっている。**赤**は下がっている。") {
            HelpCardPicture("攻撃力の数字が緑のカード", card = HelpDragon, atk = 3000)
        }
        HelpPictureRow("右上の丸い数字", "そのカードに乗っているカウンターの数。") {
            HelpCardPicture("右上に丸い数字が付いたカード", counters = 2)
        }
    },

    HelpBlock("光る縁の意味", chip = "光る縁") {
        HelpPictureRow("金色にゆっくり光る", "いま**使える**カード。召喚・発動・攻撃などができる。") {
            HelpCardPicture("金色の細い縁のカード", ring = Gold.copy(alpha = 0.75f), ringWidth = 1.5.dp)
        }
        HelpPictureRow("赤く点滅する", "**攻撃できる相手**。攻撃するモンスターを選んだあとに光る。") {
            HelpCardPicture("赤い縁のカード", card = HelpDragon, ring = Danger, ringWidth = 2.5.dp)
        }
        HelpPictureRow("太い金色の縁", "攻撃するモンスターとして**選んでいる**カード。") {
            HelpCardPicture("金色の太い縁のカード", ring = Gold, ringWidth = 2.5.dp)
        }
        HelpPoint("少し薄く見えるモンスターは、このターンもう攻撃した。")
    },

    HelpBlock("操作") {
        HelpTerm("タップ", "そのカードでできることが出る（召喚・セット・発動・攻撃・表示形式の変更）。", color = Gold, chars = 3)
        HelpTerm("長押し", "カードの詳細を見る。相手の表のカードも見られる。", color = Gold, chars = 3)
        HelpPoint("**墓地・除外**の数字をタップすると、中のカードを見られる。")
        HelpPoint("**「次のフェイズ」「ターン終了」**は中央の帯にある。")
    },

    HelpBlock("攻撃のしかた", chip = "攻撃") {
        HelpStep(1, "「次のフェイズ」で**バトルフェイズ（BP）**にする。")
        HelpStep(2, "自分のモンスターをタップして**「攻撃する」**。")
        HelpStep(3, "**赤く光った相手のモンスター**をタップ。相手の場が空なら**「直接攻撃」**。")
        HelpPoint("「やめる」で、攻撃するモンスターを選び直せる。")
    },

    HelpBlock("選ぶ・答える", chip = "選ぶ") {
        HelpPoint("効果の対象やコストを選ぶときは、カードをタップしてから**「決定」**。")
        HelpPoint("**「やめる」**が出ているあいだは、発動や召喚を取りやめられる。")
        HelpPoint("「発動しますか」は、相手の行動の演出を見たあとに出る。使わないなら「いいえ」や「発動しない」。")
    },

    HelpBlock("上のボタン", chip = "ボタン") {
        HelpIconRow(Icons.AutoMirrored.Filled.ArrowBack, "終了", "デュエルをやめて戻る。押すと確認が出る。")
        HelpIconRow(Icons.AutoMirrored.Filled.VolumeUp, "効果音", "音を出す・消すを切り替える。")
        HelpIconRow(Icons.Filled.Settings, "設定", "音量、振動、演出の速さなど。")
        HelpIconRow(Icons.Filled.History, "デュエルログ", "これまでに起きたことを順に読める。")
    }
)

// ===========================================================================
// 章「効果の書き方」
// ===========================================================================

/**
 * 手引きに載せるカードテキストの例。
 *
 * 最初から入っているカードのテキストと同じもの（HelpExamplesTest で、いまの書き出し方と突き合わせている）。
 * 書き出し方を変えてテストが落ちたら、ここの文も合わせて直す。
 */
internal object HelpExamples {
    class Example(val card: String, val text: String)

    val GUARDIAN = Example(
        "アララギの守護竜",
        "①：【条件】自分フィールドの「アララギ」モンスターが1体以上存在する ／ 【コスト】手札を1枚捨てる ⇒ " +
            "相手モンスターゾーンのモンスター1体を選んで破壊する。この効果は1ターンに1度しか発動できない。"
    )
    val SCROLL = Example(
        "知識の巻物",
        "【場所】フィールド\n" +
            "【制限】それぞれの効果は同名カードを含めて1ターンに1度しか発動できない\n" +
            "【発動後】そのまま残す\n" +
            "①：自分はカードを2枚ドローする。\n" +
            "②：【コスト】手札を1枚捨てる ⇒ 自分モンスターゾーンのモンスター1体を選んでその攻撃力を800アップする。"
    )
    val MAIDEN = Example(
        "アララギの巫女",
        "①：【任意】 ／ 【条件】このカードが召喚・特殊召喚された場合 ⇒ 自分のデッキの「アララギ」モンスター1体を選んで手札に加える。" +
            "この効果は同名カードを含めて1ターンに1度しか発動できない。"
    )
    val ALMA = Example(
        "機械騎士アルマ",
        "①：【強制】 ／ 【条件】このカードが破壊された場合 ⇒ 相手に800ポイントのダメージを与える。"
    )
    val BANNER = Example(
        "アララギの旗印",
        "【場所】フィールド\n" +
            "【発動後】そのまま残す\n" +
            "①：このカードの発動時に、自分はカードを1枚ドローする。\n" +
            "②：このカードがフィールドに存在する限り、自分モンスターゾーンの全ての「アララギ」モンスターの攻撃力は500アップする。"
    )
    val TITAN = Example(
        "残響の巨神",
        "【場所】墓地、除外ゾーン\n" +
            "①：【任意】 ／ 【条件】このカードが相手の効果によってフィールドを離れた場合 ⇒ 以下のうち、最初に当てはまるものを適用する。\n" +
            "●このカードが墓地に存在する場合：自分のデッキのレベル10以上のモンスター1体を選んで手札に加える。\n" +
            "●このカードが除外ゾーンに存在する場合：このカードを手札に加える。"
    )
    val FAIRY = Example(
        "警告の妖精",
        "【場所】手札\n" +
            "【コスト】このカードを墓地へ送る\n" +
            "①：【任意】 ／ 【条件】相手のモンスターが特殊召喚された場合 ⇒ 相手モンスターゾーンのモンスター1体を選んで破壊する。" +
            "この効果は同名カードを含めて1ターンに1度しか発動できない。"
    )
    val BARRIER = Example(
        "静寂の結界",
        "【場所】フィールド\n" +
            "①：相手の効果の発動を無効にし、そのカードを破壊する。"
    )

    /**
     * 処理を並べた文の形。「効果の文の組み立て」で名前を挙げる。カードのテキストは、まとめた処理を
     * 「〜し、〜する」、順に行う処理を「〜する。その後、〜する」とつなぐ（HelpExamplesTest で書き出しと突き合わせる）。
     */
    const val LINKED_STEPS = "〜し、〜する"
    const val SEQUENTIAL_STEPS = "〜する。その後、〜する"

    /** 最初から入っているカード。テストで1枚ずつ突き合わせる。 */
    val fromStarterCards = listOf(GUARDIAN, SCROLL, MAIDEN, ALMA, BANNER, TITAN, FAIRY, BARRIER)

    /**
     * 【誘発即時】の例。最初から入っているカードには無いので、
     * 守護竜の効果から【条件】と回数の制限を外し、【誘発即時】を付けた形にしてある。
     */
    const val QUICK = "①：【コスト】手札を1枚捨てる ／ 【誘発即時】 ⇒ 相手モンスターゾーンのモンスター1体を選んで破壊する。"

    /** 文の組み立ての例。守護竜の効果の本体と同じ文。 */
    val SENTENCE_PARTS = listOf(
        "誰の" to "相手",
        "どこの" to "モンスターゾーンの",
        "どんなカード" to "モンスター",
        "何枚" to "1体を",
        "どう選んで" to "選んで",
        "どうする" to "破壊する。"
    )
}

/**
 * 遊び方の文のうち、エンジンの決まりをそのまま言うもの（HelpExamplesTest がエンジンの動きと突き合わせる）。
 * 決まりが変わったら、ここの文とテストを一緒に直す。どれも、1つの文に決まりを1つ。
 */
internal object HelpRules {
    /** 魔法を発動する時。ふつうは自分のメインフェイズ（手札の【誘発即時】は [QUICK_SPELL_IN_HAND]）。 */
    const val SPELL_TIMING = "ふつうは**自分のメインフェイズ**に発動する。手札からそのまま発動しても、伏せて（セットして）おいて、あとから発動してもいい。"

    /** 手札の魔法の【誘発即時】は、相手のターンの応答に使える（レビュー b6 の H-2）。 */
    const val QUICK_SPELL_IN_HAND = "【誘発即時】の効果を持つ魔法は、手札にあれば、相手のターンにも応答として発動できる。"

    /** 伏せた魔法は応答に使えない（GameEngine の activationChoices）。 */
    const val SET_SPELL_NO_RESPONSE = "伏せた魔法は、【誘発即時】の効果でも、相手の行動への応答には使えない。"

    /** 発動タイプ「強制」で、出来事もフェイズも書いていない効果（レビュー b6 の H-1）。 */
    const val MANDATORY_NO_MARK = "ただし、カードを作る画面で発動タイプを「強制」にした効果のうち、【条件】に「〜した場合」もフェイズも" +
        "書いていないものは、印が無くても【誘発即時】と同じく、相手のターンでも応答でも使える。"

    /** フェイズを【条件】に書いた【強制】の効果（レビュー b6 の H-1）。 */
    const val MANDATORY_PHASE = "【条件】にフェイズを書いた【強制】の効果は、【条件】に合うフェイズになるたびに、自動で1回発動する。"

    /** [MANDATORY_PHASE] の効果は、手でも応答でも使えない。 */
    const val MANDATORY_PHASE_NOT_BY_HAND = "自分からは発動できず、応答にも使えない。"

    /** 一度断った【任意】（レビュー b6 の H-3）。 */
    const val OPTIONAL_DECLINED = "1つの操作（発動・召喚・攻撃・フェイズの切り替わり）の中で一度断ると、その操作の中ではもう聞かれない。"

    /** 「最後まで処理できるか」で数えないカード（レビュー b6 の H-3）。 */
    const val HIDDEN_MOVES_NOT_COUNTED = "発動できるかを決めるとき、前の処理でデッキから引いたカードや、デッキから墓地へ送ったカードは、" +
        "あとの処理で選ぶカードに数えない。"

    /** [HIDDEN_MOVES_NOT_COUNTED] の例。 */
    const val HIDDEN_MOVES_EXAMPLE = "例：「1枚ドローし、手札のモンスター1体を特殊召喚する」は、引く前から手札にモンスターがいるときだけ発動できる。"

    /** 自分から発動できる時（レビュー b6 の H-2）。 */
    const val MAIN_PHASE_ONLY = "魔法と、モンスターが自分で発動する効果は、**自分のメインフェイズだけ**。【誘発即時】の効果は、相手のターンにも使える。"

    /** 1つの操作の発動の上限（レビュー b6 の H-3）。 */
    const val PER_OPERATION = "1つの操作の中で発動する効果（出来事で発動するもの・効果が発動させるカード・応答）は、合わせて32回まで。"
}

private val HelpEffectBlocks = listOf(
    HelpBlock("カードテキストの読みかた", chip = "読みかた") {
        HelpExampleBox(HelpExamples.GUARDIAN)
        HelpTerm("①：", "効果の番号。1枚のカードに①②③…と、いくつも持たせられる。", color = Gold, chars = 4)
        HelpTerm("【条件】", "【 】で始まるのは、効果の前に置く決まりごと。2つ以上あれば「／」で区切る。", chars = 4)
        HelpTerm("⇒", "ここから後ろが、実際に起きること。", chars = 4)
    },

    HelpBlock("効果の前に置く5つの欄", chip = "5つの欄") {
        HelpTerm("【場所】", "そのカードがどこにあるときに使えるか。書かなければフィールド。「手札」「墓地」「除外ゾーン」にすると、そこから使える。", chars = 5)
        // 【条件】が無くても、自分で使う効果は自分のメインフェイズだけ（GameEngine の phaseAllows）。
        HelpTerm("【条件】", "これを満たすときだけ使える。書かなくても、使える時は「効果がいつ働くか」のとおり（自分で使う効果は自分のメインフェイズだけ）。", chars = 5)
        HelpTerm("【コスト】", "発動するために先に払うもの。払えなければ発動できない。", chars = 5)
        HelpTerm("【制限】", "1ターンに使える回数など。書かなければ何度でも使える。", chars = 5)
        HelpTerm("【発動後】", "使ったあと、そのカードをどうするか。書かなければ、魔法・罠は墓地へ、モンスターはそのまま。", chars = 5)
        HelpNote("魔法の「【場所】フィールド」は、手札から出して発動するのも、伏せてから発動するのも含む。罠は伏せてから発動する。")
    },

    HelpBlock("番号の前に書くか、後ろに書くか", chip = "番号") {
        HelpExampleBox(HelpExamples.SCROLL)
        HelpPoint("**①より前の行**は、そのカードの**全部の効果**にかかる。")
        HelpPoint("**番号のすぐ後ろ**に書いたものは、**その番号の効果だけ**にかかる。上の例の【コスト】は②だけ。")
    },

    HelpBlock("効果がいつ働くか", chip = "いつ働く") {
        HelpSubhead("自分で発動する")
        HelpNote("何も印が無い効果。自分のメインフェイズに、自分で発動する。上の「アララギの守護竜」がこの形。")
        // 発動タイプ「強制」で出来事もフェイズも無い効果は、印が付かないのに誘発即時と同じに扱われる（GameEngine の isQuickEffect）。
        // フェイズを書いた【強制】は、そのフェイズに自分で起きる（GameEngine の isPhaseMandatory・runPhaseMandatoryEffects）。
        // カードのテキストに印が出るようになったら、この2つの文は消す。
        HelpNote(HelpRules.MANDATORY_NO_MARK)
        HelpNote(HelpRules.MANDATORY_PHASE + HelpRules.MANDATORY_PHASE_NOT_BY_HAND)
        HelpSubhead("出来事が起きたとき【任意】【強制】")
        HelpExampleBox(HelpExamples.MAIDEN, note = "【条件】に「〜した場合」と書くと、その出来事が起きたときに働く。【任意】は、使うかどうか聞かれる。")
        HelpExampleBox(HelpExamples.ALMA, note = "【強制】は、聞かれずに必ず発動する。")
        HelpNote("この2つは、自分から発動することはできない。")
        HelpSubhead("発動したとき・場にある間ずっと")
        HelpExampleBox(HelpExamples.BANNER, note = "①「このカードの発動時に、」は、カードを発動したときに1回。②「存在する限り、」は、発動して表のまま場にある間ずっと働く（伏せただけでは働かない）。")
        HelpSubhead("相手のターンにも使う【誘発即時】")
        HelpExampleBox(caption = "例", text = HelpExamples.QUICK, note = "相手のターンでも、相手の発動・召喚・攻撃への応答でも発動できる。罠ははじめからこの扱い。")
    },

    HelpBlock("効果の文の組み立て", chip = "文") {
        HelpSentenceParts(*HelpExamples.SENTENCE_PARTS.toTypedArray())
        // カードを作る画面の「効果を追加」は、どうする → 誰の → どこの → どう選んで・何枚 → どんなカード の順に聞く
        // （EffectDialogs / EffectEditorParts の CardScopeEditor）。聞く順を変えたら、ここも直す。
        HelpPoint("カードを作る画面では、まず「どうする」を選び、そのあと誰の・どこの・どう選んで何枚・どんなカードを決めると、この並びの文になる。")
        HelpPoint("「どんなカード」は、種類・属性・種族・**カテゴリ**・レベル・攻撃力・守備力・カード名などで絞れる。")
        HelpPoint("「アララギ」モンスター ＝ カテゴリ「アララギ」が付いたモンスター。")
        HelpPoint(
            "「${HelpExamples.LINKED_STEPS}」「${HelpExamples.SEQUENTIAL_STEPS}」と並べた効果は、**最後まで処理できるとき**だけ発動できる" +
                "（「〜することができる」と書いた部分は除く）。"
        )
        // 見積もりは、前の処理がデッキなど見えない所から動かしたカードを、あとの処理で数えない（y2 契約 14.2 の1）。
        HelpPoint(HelpRules.HIDDEN_MOVES_NOT_COUNTED)
        HelpNote(HelpRules.HIDDEN_MOVES_EXAMPLE)
    },

    HelpBlock("場合分け（●）", chip = "場合分け") {
        HelpExampleBox(HelpExamples.TITAN)
        HelpPoint("「**●条件：効果**」を並べると、当てはまるものだけが起きる。")
        HelpPoint("当てはまるものの扱いは、最初の1つだけ／全部／1つ選ぶ、から決められる。")
    },

    HelpBlock("よく使う形", chip = "よく使う形") {
        HelpSubhead("手札から使うモンスター")
        HelpExampleBox(HelpExamples.FAIRY, note = "【場所】を手札にする。【コスト】で自分を墓地へ送ると、使い切りになる。")
        HelpSubhead("場に残る魔法")
        HelpNote("【発動後】を「そのまま残す」にする。上の「アララギの旗印」がこの形。")
        HelpSubhead("相手の発動を止める罠")
        HelpExampleBox(HelpExamples.BARRIER, note = "相手の発動に応答して使う。召喚や攻撃への応答に使えば、それも止める。")
    },

    HelpBlock("発動できないときは", chip = "困ったら") {
        HelpPoint("**【場所】**は合っているか。手札用の効果は、場に出してからは使えない。")
        HelpPoint("**【条件】**を満たしているか。")
        HelpPoint("**【コスト】**を払えるか。")
        HelpPoint("**【制限】**の回数を、このターンもう使っていないか。")
        HelpPoint("**対象になるカード**があるか。「1体を選んで」なのに相手の場が空、など。")
        HelpPoint(HelpRules.MAIN_PHASE_ONLY)
        HelpPoint("罠は**伏せた次のターンから**。")
        HelpPoint(HelpRules.SET_SPELL_NO_RESPONSE)
        HelpPoint("【任意】【強制】の効果は、出来事（フェイズを書いた【強制】はそのフェイズ）を待つ。自分からは発動できない。")
        // 1つの操作の発動の上限（GameEngine の MAX_TRIGGERS_PER_OPERATION。y2 契約 11.2 の1・13.2 の5）。
        HelpPoint(HelpRules.PER_OPERATION)
    }
)
