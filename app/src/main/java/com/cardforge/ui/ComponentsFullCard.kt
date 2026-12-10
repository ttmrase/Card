package com.cardforge.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ===========================================================================
// 1枚のカードとして読める表示（FullCard）
//
// 小さな札（CardFace）は名前と数字だけだが、こちらは効果の文まで載せた「カードそのもの」。
// 詳細を見る場面（カードの詳細・編集中の仕上がり）で、幅 220dp 以上で使う。
//
//   ┌──────────────────────┐
//   │ 名前            (属) │  名前の帯と属性の印（魔法・罠は種類の印）
//   │ ★★★★★★★ 7            │  レベル（モンスターだけ）
//   │ ┌──────────────────┐ │
//   │ │       絵         │ │  文が短いカードほど、絵が大きくなる
//   │ └──────────────────┘ │
//   │ 【ドラゴン族／効果】 │
//   │ ┌──────────────────┐ │
//   │ │ 効果の文         │ │  入りきるまで文字を小さくし（12→9）、それでも入らなければ
//   │ └──────────────────┘ │  入る行までで切って、最後の行を薄くする
//   │      ATK 2500 / DEF 2000 │  攻守（モンスターだけ。折り返さない）
//   └──────────────────────┘
//
// 札は「絵」として扱う。中の文字の大きさは札の幅だけで決まり、端末の文字サイズの設定では変わらない
// （設定に合わせて大きく読ませる文は、札の外に出す。CardDetail がそうしている）。
// ===========================================================================

/** [FullCard] を使ってよい幅の下限。これより狭いと文が読めないので、[CardFace] を使う。 */
val FullCardMinWidth: Dp = 220.dp

/** 中の寸法の基準にする幅（dp）。この幅のとき、効果の文は 12dp から 9dp の間で決まる。 */
private const val BASE_WIDTH = 220f

private const val TEXT_MAX = 12f
private const val TEXT_MIN = 9f
private const val TEXT_STEP = 0.5f

/** 伸び縮みする高さ（絵＋文の箱）のうち、絵に必ず残す割合。 */
private const val ART_MIN_SHARE = 0.46f

private val FullCardShape = RoundedCornerShape(10.dp)
private val FullCardArtCorner = 6.dp
private val FullCardArtShape = RoundedCornerShape(FullCardArtCorner)
private val FullCardBoxShape = RoundedCornerShape(5.dp)

/** 文の箱の地。最後の行を薄くするぼかしと同じ色にするので、透けない色にしてある。 */
private val TextBoxColor = Color(0xFF17132B)
private val NameBarColor = Color.Black.copy(alpha = 0.3f)

private val NoMaster = MasterData()

/**
 * カード1枚を、効果の文まで載せた1枚の札として描く。縦横比は [CARD_ASPECT]（幅を決めれば高さが決まる）。
 *
 * - [master] は属性・種族・カテゴリの名前を引く先。省くと [LocalMasterData]。無ければ、名前の要る所は省いて描く。
 * - [atk] [def] にデュエル中の実際の値を渡すと、攻守がその値になり、上下を色で示す。
 * - [sheen] を true にすると、レベル [PREMIUM_LEVEL] 以上のカードの上を、ゆっくり光が横切る。
 *   詳細を1枚だけ見せる場面でだけ true にする（一覧や盤面では使わない。絶えず描き直しが走るため）。
 * - [onTextOverflow] には、効果の文が札に入りきらなかったかどうかが渡される（入りきらなければ true）。
 *   全文を札の外にも出すかどうかを決めるのに使う。
 *
 * 読み上げでは、札全体を1つの要素として、名前・種類・レベル・属性・種族・攻守・効果の文を続けて読む。
 */
@Composable
fun FullCard(
    card: CardDef,
    master: MasterData? = LocalMasterData.current,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null,
    sheen: Boolean = false,
    onTextOverflow: ((Boolean) -> Unit)? = null
) {
    val look = FaceLooks[card.kind.ordinal]
    val premium = card.isPremium()
    val data = master ?: NoMaster
    val monster = card.kind == CardKind.MONSTER
    val attribute = remember(master, card.attributeId, monster) {
        if (monster) master?.attributes?.firstOrNull { it.id == card.attributeId }?.name?.takeIf { it.isNotBlank() } else null
    }
    val race = remember(master, card.raceId, monster) {
        if (monster) master?.races?.firstOrNull { it.id == card.raceId }?.name?.takeIf { it.isNotBlank() } else null
    }
    val effectText = remember(card, data) { EffectTextRenderer.render(card, data) }
    val body = remember(effectText, card.flavor) { cardBodyText(effectText, card.flavor) }
    val typeLine = remember(card, attribute, race) { typeLineOf(card, attribute, race) }
    val atkNow = atk ?: card.atk
    val defNow = def ?: card.def
    val spoken = remember(card, attribute, race, atkNow, defNow, effectText) {
        spokenCard(card, attribute, race, atkNow, defNow, effectText)
    }
    val sweep = if (sheen && premium) rememberSheen() else null

    BoxWithConstraints(
        modifier
            .aspectRatio(CARD_ASPECT)
            .clip(FullCardShape)
            .background(look.fill)
            .border(if (premium) 3.dp else 2.dp, if (premium) GoldFrame else look.border, FullCardShape)
            .clearAndSetSemantics { contentDescription = spoken }
    ) {
        val u = maxWidth.value / BASE_WIDTH
        val density = LocalDensity.current
        val base = LocalTextStyle.current
        val styles = remember(u, density, base) { FullCardStyles(u, density, base) }
        val measurer = rememberTextMeasurer(cacheSize = 2)

        // 決まった高さの部分を引いた残りを、絵と文の箱で分ける。
        // （レベルの行と攻守の行は、前後のすき間を含めた高さ）
        val pad = 8f * u
        val nameBar = 26f * u
        val stars = if (monster) 16f * u else 0f
        val typeRow = 15f * u
        val footer = if (monster) 22f * u else 0f
        val gaps = (4f + 5f + (if (body.isEmpty()) 0f else 3f)) * u
        val boxPad = 6f * u
        val innerWidthPx = with(density) { (maxWidth.value - pad * 2).dp.roundToPx() }
        val flexPx = with(density) {
            (maxHeight.value - pad * 2 - nameBar - stars - typeRow - footer - gaps).dp.roundToPx()
        }
        val boxPadPx = with(density) { boxPad.dp.roundToPx() }
        val fit = remember(body, innerWidthPx, flexPx, styles) {
            fitBodyText(measurer, body, styles, innerWidthPx - boxPadPx * 2, (flexPx * (1f - ART_MIN_SHARE)).toInt() - boxPadPx * 2)
        }
        if (onTextOverflow != null) {
            val report by rememberUpdatedState(onTextOverflow)
            LaunchedEffect(fit.overflow) { report(fit.overflow) }
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(pad.dp)
        ) {
            // ---- 名前の帯 ----
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(nameBar.dp)
                    .background(NameBarColor, FullCardBoxShape)
                    .padding(start = (7f * u).dp, end = (3f * u).dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((5f * u).dp)
            ) {
                ShrinkToFit(minScale = 0.72f, modifier = Modifier.weight(1f)) {
                    Text(card.name, style = styles.name, color = Glyph, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                when {
                    attribute != null -> AttributeBadge(attribute, diameter = (20f * u).dp)
                    card.kind == CardKind.SPELL -> RoundBadge("魔", SpellBadgeFill, SpellText, (20f * u).dp)
                    card.kind == CardKind.TRAP -> RoundBadge("罠", TrapBadgeFill, TrapText, (20f * u).dp)
                }
            }
            Spacer(Modifier.height((4f * u).dp))

            // ---- レベル ----
            if (monster) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height((13f * u).dp)
                        .padding(horizontal = (3f * u).dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ShrinkToFit(minScale = 0.5f) {
                        Text(
                            remember(card.level) { levelStars(card.level) },
                            style = styles.stars,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Spacer(Modifier.height((3f * u).dp))
            }

            // ---- 絵 ----
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .border(1.dp, look.frame.copy(alpha = 0.7f), FullCardArtShape)
            ) {
                CardArt(
                    imagePath = card.imagePath,
                    kind = card.kind,
                    seed = card.id,
                    shape = FullCardArtShape,
                    attribute = attribute,
                    race = race,
                    modifier = Modifier.fillMaxSize()
                )
                if (card.isToken) {
                    TokenMark(side = (30f * u).dp, corner = FullCardArtCorner, modifier = Modifier.align(Alignment.TopStart))
                }
            }
            Spacer(Modifier.height((5f * u).dp))

            // ---- 種類の行 ----
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(typeRow.dp)
                    .padding(horizontal = (1f * u).dp),
                contentAlignment = Alignment.CenterStart
            ) {
                ShrinkToFit(minScale = 0.75f) {
                    Text(
                        typeLine,
                        style = styles.type,
                        color = kindTextColor(card.kind),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ---- 効果の文 ----
            if (fit.style != null) {
                Spacer(Modifier.height((3f * u).dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(with(density) { (fit.textHeightPx + boxPadPx * 2).toDp() })
                        .background(TextBoxColor, FullCardBoxShape)
                        .border(1.dp, look.frame.copy(alpha = 0.45f), FullCardBoxShape)
                        .padding(boxPad.dp)
                        .then(if (fit.overflow) Modifier.fadeLastLine(fit.lastLineHeightPx) else Modifier)
                ) {
                    Text(body, style = fit.style, maxLines = fit.maxLines, overflow = TextOverflow.Clip)
                }
            }

            // ---- 攻守 ----
            if (monster) {
                Spacer(Modifier.height((4f * u).dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height((18f * u).dp)
                        .padding(horizontal = (3f * u).dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    ShrinkToFit(minScale = 0.4f, alignEnd = true) {
                        Text(
                            remember(atkNow, defNow, card.atk, card.def, styles) {
                                footerStats(atkNow, card.atk, defNow, card.def, styles)
                            },
                            style = styles.statValue,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        if (sweep != null) SheenOverlay(sweep)
    }
}

// ---------------------------------------------------------------------------
// 文字
// ---------------------------------------------------------------------------

/** 札の中の文字の形。大きさは札の幅から決まる dp を、その場の設定での sp に直して持つ。 */
private class FullCardStyles(private val u: Float, private val density: Density, private val base: TextStyle) {
    val name: TextStyle = sized(14.5f, 19f, FontWeight.Bold)
    val stars: TextStyle = sized(10f, 13f, FontWeight.Normal)
    val type: TextStyle = sized(10.5f, 14f, FontWeight.Bold)
    val statValue: TextStyle = sized(14f, 18f, FontWeight.Black).copy(fontFeatureSettings = "tnum")
    val statLabel: SpanStyle = with(density) {
        SpanStyle(fontSize = (9.5f * u).dp.toSp(), fontWeight = FontWeight.Bold, color = GoldBright)
    }

    /** 効果の文。[size] は基準の幅のときの文字の大きさ（dp）。 */
    fun body(size: Float): TextStyle = sized(size, size * 1.36f, FontWeight.Normal)

    private fun sized(size: Float, line: Float, weight: FontWeight): TextStyle = with(density) {
        base.copy(
            fontSize = (size * u).dp.toSp(),
            lineHeight = (line * u).dp.toSp(),
            fontWeight = weight
        )
    }
}

/** 効果の文に色を付けたもの。効果が無ければフレーバー（控えめな色）。どちらも無ければ空。 */
private fun cardBodyText(effectText: String, flavor: String): AnnotatedString = when {
    effectText.isNotBlank() -> annotateEffectText(effectText, tag = AccentBright, number = Gold, muted = OnSurfaceVariant, body = OnSurface)
    flavor.isNotBlank() -> buildAnnotatedString { withStyle(SpanStyle(color = OnSurfaceVariant)) { append(flavor) } }
    else -> AnnotatedString("")
}

/** 【ドラゴン族／効果】の形の行。属性の名前が2文字以上なら（印の1文字では足りないので）先頭に入れる。 */
private fun typeLineOf(card: CardDef, attribute: String?, race: String?): String = when (card.kind) {
    CardKind.SPELL -> "【魔法カード】"
    CardKind.TRAP -> "【罠カード】"
    CardKind.MONSTER -> buildString {
        append("【")
        if (attribute != null && attribute.codePointCount(0, attribute.length) > 1) append(attribute).append("／")
        append(race ?: "モンスター")
        if (card.hasEffect) append("／効果")
        if (card.isToken) append("／トークン")
        append("】")
    }
}

/** レベルの数だけ★を並べ、数えなくて済むよう数字も添える。 */
private fun levelStars(level: Int): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = Gold)) { append("★".repeat(level.coerceIn(0, 12))) }
    withStyle(SpanStyle(color = GoldBright, fontWeight = FontWeight.Bold)) { append(" $level") }
}

/** 「ATK 2500 / DEF 2000」。数字は、素の値から上がっていれば緑、下がっていれば赤。 */
private fun footerStats(atk: Int, baseAtk: Int, def: Int, baseDef: Int, styles: FullCardStyles): AnnotatedString =
    buildAnnotatedString {
        withStyle(styles.statLabel) { append("ATK ") }
        withStyle(SpanStyle(color = statSpan(atk, baseAtk).color)) { append(atk.toString()) }
        withStyle(SlashSpan) { append("  /  ") }
        withStyle(styles.statLabel) { append("DEF ") }
        withStyle(SpanStyle(color = statSpan(def, baseDef).color)) { append(def.toString()) }
    }

/** 読み上げ用の文。 */
private fun spokenCard(card: CardDef, attribute: String?, race: String?, atk: Int, def: Int, effectText: String): String =
    buildString {
        append(card.name).append("。")
        when (card.kind) {
            CardKind.MONSTER -> {
                append(if (card.isToken) "トークン" else "モンスター")
                append("、レベル").append(card.level)
                if (attribute != null) append("、").append(attribute).append("属性")
                if (race != null) append("、").append(race)
                append("。ATK ").append(atk).append("、DEF ").append(def).append("。")
            }

            CardKind.SPELL -> append("魔法カード。")
            CardKind.TRAP -> append("罠カード。")
        }
        when {
            effectText.isNotBlank() -> append(effectText)
            card.flavor.isNotBlank() -> append(card.flavor)
            else -> append("効果を持たないカード。")
        }
    }

// ---------------------------------------------------------------------------
// 文の収め方
// ---------------------------------------------------------------------------

/**
 * 効果の文の収め方。
 *
 * [style] が null なら文が無い（箱を出さない）。[textHeightPx] は出す文の高さ。
 * [overflow] が true なら入りきらず、[maxLines] 行までで切ってある。
 */
private class BodyFit(
    val style: TextStyle?,
    val textHeightPx: Int,
    val maxLines: Int,
    val overflow: Boolean,
    val lastLineHeightPx: Float
)

private val NoBody = BodyFit(null, 0, 0, false, 0f)

/**
 * 幅 [widthPx]・高さ [roomPx] までの箱に文を収める。
 *
 * まず大きい文字で測り、入らなければ半段ずつ小さくする。いちばん小さくしても入らなければ、
 * 入る行までで切る（半端な行は出さない）。入ったときは、箱の高さを文の高さまで縮める（残りは絵に回る）。
 */
private fun fitBodyText(
    measurer: TextMeasurer,
    text: AnnotatedString,
    styles: FullCardStyles,
    widthPx: Int,
    roomPx: Int
): BodyFit {
    if (text.isEmpty() || widthPx <= 0 || roomPx <= 0) return NoBody
    var size = TEXT_MAX
    while (true) {
        val style = styles.body(size)
        val result = measurer.measure(text, style, constraints = Constraints(maxWidth = widthPx))
        if (result.size.height <= roomPx) {
            return BodyFit(style, result.size.height, Int.MAX_VALUE, false, 0f)
        }
        if (size <= TEXT_MIN) {
            var lines = 0
            while (lines < result.lineCount && result.getLineBottom(lines) <= roomPx) lines++
            lines = max(1, lines)
            val bottom = result.getLineBottom(lines - 1)
            return BodyFit(style, ceil(bottom).toInt(), lines, true, bottom - result.getLineTop(lines - 1))
        }
        size -= TEXT_STEP
    }
}

/**
 * 最後の行を下へ向かって薄くする（続きがあることの合図）。
 * 箱の地の色を上から重ねるだけなので、描画の層は増えない。
 */
private fun Modifier.fadeLastLine(lineHeightPx: Float): Modifier = drawWithCache {
    val top = size.height - lineHeightPx * 1.15f
    val fade = Brush.verticalGradient(
        0f to TextBoxColor.copy(alpha = 0f),
        1f to TextBoxColor.copy(alpha = 0.86f),
        startY = top,
        endY = size.height
    )
    onDrawWithContent {
        drawContent()
        drawRect(fade, topLeft = Offset(0f, top), size = Size(size.width, size.height - top))
    }
}

// ---------------------------------------------------------------------------
// 幅に収める
// ---------------------------------------------------------------------------

/**
 * 中身（1行の文字）が幅に収まらないとき、折り返さずに全体を縮めて収める。
 *
 * [minScale] まで縮めても入らなければ、その縮み方のまま、中身自身の省略（…）に任せる。
 * 攻守の行のように決して欠けさせたくないものは、[minScale] を十分小さくして使う。
 */
@Composable
private fun ShrinkToFit(
    minScale: Float,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val measurable = measurables.first()
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
        val natural = measurable.maxIntrinsicWidth(Constraints.Infinity)
        val scale = if (maxWidth == Constraints.Infinity || natural <= maxWidth) 1f
        else (maxWidth.toFloat() / natural).coerceIn(minScale, 1f)
        val placeable = measurable.measure(
            if (scale == 1f) Constraints(maxWidth = maxWidth)
            else Constraints(maxWidth = ceil(maxWidth / scale).toInt())
        )
        val width = if (constraints.hasBoundedWidth && constraints.minWidth == constraints.maxWidth) constraints.maxWidth
        else min((placeable.width * scale).roundToInt(), maxWidth).coerceAtLeast(constraints.minWidth)
        val height = placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            val y = (height - placeable.height) / 2
            if (scale == 1f) {
                placeable.place(if (alignEnd) width - placeable.width else 0, y)
            } else {
                // 縮める前の位置に置いてから、端を軸に縮める。
                placeable.placeWithLayer(if (alignEnd) width - placeable.width else 0, y) {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0.5f)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 光沢
// ---------------------------------------------------------------------------

/** 光が札を横切る周期（ミリ秒）。そのうち最初の [SHEEN_SHARE] の間だけ光が見える。 */
private const val SHEEN_PERIOD = 5200
private const val SHEEN_SHARE = 0.3f

@Composable
private fun rememberSheen(): State<Float> {
    val transition = rememberInfiniteTransition(label = "sheen")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(SHEEN_PERIOD, easing = LinearEasing), RepeatMode.Restart),
        label = "sheen"
    )
}

/**
 * 札の上を斜めに横切る光の帯。
 *
 * 帯の塗りは大きさが決まったときに1度だけ作り、動かすのは描く位置だけ
 * （動く値は描くときにだけ読むので、画面の組み直しは起きない）。
 */
@Composable
private fun SheenOverlay(progress: State<Float>) {
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                // 帯は右上から左下へ傾いている。札の外（左）から入り、外（右）へ抜けるまで動かす。
                val band = size.width * 0.45f
                val slant = 0.3f
                val brush = Brush.linearGradient(
                    0f to Color.Transparent,
                    0.5f to Color.White.copy(alpha = 0.2f),
                    1f to Color.Transparent,
                    start = Offset.Zero,
                    end = Offset(band, band * slant)
                )
                val from = -band * 1.1f
                val to = size.width + size.height * slant
                onDrawBehind {
                    val p = progress.value
                    if (p < SHEEN_SHARE) {
                        val x = from + (to - from) * (p / SHEEN_SHARE)
                        // 塗るのは札の全面（帯の外は透明）。帯の位置だけをずらす。
                        translate(left = x) { drawRect(brush, topLeft = Offset(-x, 0f), size = size) }
                    }
                }
            }
    )
}

private val SpellBadgeFill = Color(0xFF0D3B30)
private val TrapBadgeFill = Color(0xFF45163A)
