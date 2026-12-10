package com.cardforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ===========================================================================
// カードの見た目。一覧・デッキ編集・デュエルのどこでも同じ部品を使う。
// ===========================================================================

// 線の太さの下限は dp で決める（px で決めると、画素の細かい端末ほど線が細くなって消えてしまう）。
private val HairLine = 0.5.dp
private val EmblemLine = 0.6.dp

/** カードの表と裏の角の丸み。 */
private val FaceShape = RoundedCornerShape(5.dp)

/** イラスト枠の角の丸み。 */
private val ArtShape = RoundedCornerShape(6.dp)

/** 小さな絵札（[CardThumb] の S・M）の角と、その中のイラスト枠の角。 */
private val ThumbShape = RoundedCornerShape(4.dp)
private val ThumbArtShape = RoundedCornerShape(2.5.dp)

/**
 * カードのイラスト枠。
 *
 * イラストが無いカードは、種類の色を元に [seed] ごとに違う紋様を描く。
 * 同じカードはいつも同じ絵になるので、イラストが無くても見分けがつく。
 *
 * [maxImagePx] はイラストを出す大きさの目安（px）。小さく出す場所では小さく渡す（[rememberCardImage]）。
 */
@Composable
fun CardArt(
    imagePath: String?,
    kind: CardKind,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    seed: String? = null,
    shape: Shape = ArtShape,
    maxImagePx: Int = 640
) {
    val image = rememberCardImage(imagePath, maxImagePx)
    Box(
        modifier = modifier
            .clip(shape)
            .background(kindColor(kind).copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            SigilArt(kind = kind, seed = seed, modifier = Modifier.fillMaxSize())
        }
    }
}

/** 紋様の組み立てに使う値。種から決まる。 */
private class SigilPlan(kind: CardKind, seed: String?) {
    private val rng = java.util.Random((seed ?: kind.name).hashCode().toLong() * 31 + kind.ordinal)
    val sides = 3 + rng.nextInt(6)
    val rotation = rng.nextFloat() * 360f
    val skip = if (sides >= 5) 2 else 1
    val rings = 1 + rng.nextInt(2)
    val top: Color
    val bottom: Color

    init {
        val (h, _, _) = hsv(kindColor(kind))
        val shift = (rng.nextFloat() - 0.5f) * 50f
        val hue = ((h + shift) % 360f + 360f) % 360f
        top = Color.hsv(hue, 0.55f + rng.nextFloat() * 0.2f, 0.42f + rng.nextFloat() * 0.12f)
        bottom = Color.hsv((hue + 20f) % 360f, 0.7f, 0.16f + rng.nextFloat() * 0.06f)
    }
}

@Composable
fun SigilArt(kind: CardKind, seed: String?, modifier: Modifier = Modifier) {
    val plan = remember(kind, seed) { SigilPlan(kind, seed) }
    Canvas(modifier) {
        drawRect(Brush.verticalGradient(listOf(plan.top, plan.bottom)))
        val center = Offset(size.width / 2f, size.height * 0.48f)
        val r = min(size.width, size.height) * 0.38f
        drawCircle(
            Brush.radialGradient(
                listOf(Glyph.copy(alpha = 0.28f), Color.Transparent),
                center = center,
                radius = r * 1.5f
            ),
            radius = r * 1.5f,
            center = center
        )

        val stroke = max(HairLine.toPx(), r * 0.035f)
        rotate(plan.rotation, center) {
            drawCircle(Glyph.copy(alpha = 0.3f), r, center, style = Stroke(stroke))
            if (plan.rings > 1) {
                drawCircle(Glyph.copy(alpha = 0.18f), r * 0.72f, center, style = Stroke(stroke))
            }
            val points = List(plan.sides) { i ->
                val a = 2 * PI * i / plan.sides - PI / 2
                Offset(center.x + (r * cos(a)).toFloat(), center.y + (r * sin(a)).toFloat())
            }
            drawPath(polygon(points), Glyph.copy(alpha = 0.42f), style = Stroke(stroke))
            if (plan.skip > 1) {
                val star = List(plan.sides) { points[(it * plan.skip) % plan.sides] }
                drawPath(polygon(star), Glyph.copy(alpha = 0.22f), style = Stroke(stroke))
            }
            points.forEach { drawCircle(Glyph.copy(alpha = 0.7f), stroke * 1.6f, it) }
        }
        drawEmblem(kind, center, r * 0.42f, Glyph.copy(alpha = 0.9f))

        // 左上から差す光沢。
        drawRect(
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                start = Offset.Zero,
                end = Offset(size.width * 0.6f, size.height * 0.5f)
            )
        )
    }
}

/** 種類ごとの紋章。モンスターは盾、魔法は輝き、罠は逆三角。 */
fun DrawScope.drawEmblem(kind: CardKind, center: Offset, r: Float, color: Color) {
    when (kind) {
        CardKind.MONSTER -> {
            val path = Path().apply {
                moveTo(center.x - r * 0.8f, center.y - r * 0.8f)
                lineTo(center.x + r * 0.8f, center.y - r * 0.8f)
                lineTo(center.x + r * 0.8f, center.y + r * 0.05f)
                lineTo(center.x, center.y + r)
                lineTo(center.x - r * 0.8f, center.y + r * 0.05f)
                close()
            }
            drawPath(path, color.copy(alpha = color.alpha * 0.25f))
            val bar = max(HairLine.toPx(), r * 0.1f)
            drawPath(path, color, style = Stroke(max(EmblemLine.toPx(), r * 0.12f)))
            drawLine(color, Offset(center.x, center.y - r * 0.5f), Offset(center.x, center.y + r * 0.55f), bar)
            drawLine(color, Offset(center.x - r * 0.4f, center.y - r * 0.15f), Offset(center.x + r * 0.4f, center.y - r * 0.15f), bar)
        }

        CardKind.SPELL -> {
            val path = Path().apply {
                val inner = r * 0.22f
                for (i in 0 until 8) {
                    val a = PI / 4 * i - PI / 2
                    val len = if (i % 2 == 0) r else inner
                    val p = Offset(center.x + (len * cos(a)).toFloat(), center.y + (len * sin(a)).toFloat())
                    if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                }
                close()
            }
            drawPath(path, color)
            drawCircle(color.copy(alpha = 0.35f), r * 0.55f, center, style = Stroke(max(HairLine.toPx(), r * 0.08f)))
        }

        CardKind.TRAP -> {
            val outer = polygon(
                listOf(
                    Offset(center.x - r, center.y - r * 0.6f),
                    Offset(center.x + r, center.y - r * 0.6f),
                    Offset(center.x, center.y + r)
                )
            )
            val inner = polygon(
                listOf(
                    Offset(center.x - r * 0.42f, center.y - r * 0.28f),
                    Offset(center.x + r * 0.42f, center.y - r * 0.28f),
                    Offset(center.x, center.y + r * 0.45f)
                )
            )
            drawPath(outer, color, style = Stroke(max(EmblemLine.toPx(), r * 0.12f)))
            drawPath(inner, color)
        }
    }
}

private fun polygon(points: List<Offset>): Path = Path().apply {
    points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
    close()
}

/** 色を色相・彩度・明度に分ける。紋様の色をカードの種類から少しずらすのに使う。 */
private fun hsv(color: Color): Triple<Float, Float, Float> {
    val r = color.red
    val g = color.green
    val b = color.blue
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC
    val hue = when {
        delta == 0f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val saturation = if (maxC == 0f) 0f else delta / maxC
    return Triple((hue + 360f) % 360f, saturation, maxC)
}

// ---------------------------------------------------------------------------
// 裏面
// ---------------------------------------------------------------------------

/** カードの裏面。伏せたカードや相手の手札に使う。 */
@Composable
fun CardBack(modifier: Modifier = Modifier) {
    Canvas(modifier.clip(FaceShape)) {
        drawCardBack()
    }
}

fun DrawScope.drawCardBack() {
    val hair = HairLine.toPx()
    drawRect(Brush.verticalGradient(listOf(CardBackTop, CardBackBottom)))
    // 斜めの格子。
    val step = max(3.dp.toPx(), size.width / 5f)
    var x = -size.height
    while (x < size.width + size.height) {
        drawLine(Accent.copy(alpha = 0.12f), Offset(x, 0f), Offset(x + size.height, size.height), hair)
        drawLine(Accent.copy(alpha = 0.12f), Offset(x + size.height, 0f), Offset(x, size.height), hair)
        x += step
    }
    val inset = min(size.width, size.height) * 0.08f
    drawRoundRect(
        Gold.copy(alpha = 0.55f),
        topLeft = Offset(inset, inset),
        size = Size(size.width - inset * 2, size.height - inset * 2),
        cornerRadius = CornerRadius(inset, inset),
        style = Stroke(max(hair, inset * 0.25f))
    )
    val center = Offset(size.width / 2f, size.height / 2f)
    val r = min(size.width, size.height) * 0.26f
    drawCircle(
        Brush.radialGradient(listOf(Accent.copy(alpha = 0.45f), Color.Transparent), center, r * 1.6f),
        r * 1.6f,
        center
    )
    drawCircle(Gold.copy(alpha = 0.75f), r, center, style = Stroke(max(hair, r * 0.08f)))
    // 2枚の正方形を重ねた八芒星。
    for (turn in listOf(0f, 45f)) {
        rotate(turn, center) {
            val side = r * 1.25f
            drawRect(
                Accent.copy(alpha = 0.6f),
                topLeft = Offset(center.x - side / 2, center.y - side / 2),
                size = Size(side, side),
                style = Stroke(max(hair, r * 0.07f))
            )
        }
    }
    drawCircle(Gold, r * 0.18f, center)
}

// ---------------------------------------------------------------------------
// 表面
// ---------------------------------------------------------------------------

/**
 * 種類ごとの、表の地と縁の塗り。カードを描くたびに作り直さないよう、最初に1度だけ作る。
 */
private class FaceLook(kind: CardKind) {
    private val frame = kindColor(kind)
    val fill: Brush = Brush.verticalGradient(listOf(frame.darken(0.55f), CardInk))
    val border: Brush = Brush.linearGradient(listOf(frame.lighten(0.35f), frame, frame.darken(0.3f)))

    /** 「魔法」「罠」の文字の色。 */
    val label: Color = frame.lighten(0.4f)
}

private val FaceLooks = CardKind.entries.map { FaceLook(it) }

/**
 * 表の文字の形。大きさはカードの幅だけで決まり、端末の「文字の大きさ」の設定では変わらない
 * （決まった大きさの枠に置く文字なので、文字だけ大きくなると「1700」が「170」に欠けてしまう）。
 *
 * dp で決めた大きさを、その場の設定での sp に直して持っておく（描くときに元の dp に戻る）。
 */
private class FaceText(unit: Float, density: Density, base: TextStyle) {
    val name: TextStyle
    val stat: TextStyle

    init {
        with(density) {
            name = base.copy(
                fontSize = (7.5f * unit).dp.toSp(),
                lineHeight = (8.5f * unit).dp.toSp(),
                fontWeight = FontWeight.Bold
            )
            stat = base.copy(
                fontSize = (6.5f * unit).dp.toSp(),
                lineHeight = (7.5f * unit).dp.toSp()
            )
        }
    }
}

/**
 * 小さなカード1枚の表面。名前・イラスト・レベル・攻守を載せる。
 *
 * - 大きさに合わせて文字も伸び縮みするので、手札でも盤面でも同じ部品で描ける。
 *   文字の大きさはカードの幅だけで決まる（端末の文字サイズの設定には左右されない）。
 * - [atk] [def] にはデュエル中の実際の値を渡す。素の値から動いていれば色で示す。
 * - 攻守がレベルと並ばないほど幅が狭いときは、先にレベル（★）を消す。攻守の数字は決して欠けさせない。
 * - [showStats] を false にすると、攻守を載せない（★だけを中央に置く）。攻守を札の外に別に出す場面で使う。
 */
@Composable
fun CardFace(
    card: CardDef,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null,
    showStats: Boolean = true
) {
    val look = FaceLooks[card.kind.ordinal]
    BoxWithConstraints(
        modifier
            .clip(FaceShape)
            .background(look.fill)
            .border(1.5.dp, look.border, FaceShape)
    ) {
        // 幅 64dp を基準にした倍率。
        val unit = (maxWidth.value / 64f).coerceIn(0.75f, 2.4f)
        // イラストは、カードの幅より細かく読んでも見た目は変わらないので、幅に合わせた大きさで読む。
        val artPx = constraints.maxWidth
        val density = LocalDensity.current
        val base = LocalTextStyle.current
        val text = remember(unit, density, base) { FaceText(unit, density, base) }
        Column(
            Modifier
                .fillMaxSize()
                .padding((2.5f * unit).dp),
            verticalArrangement = Arrangement.spacedBy((1.5f * unit).dp)
        ) {
            Text(
                card.name,
                style = text.name,
                color = Glyph,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
            CardArt(
                imagePath = card.imagePath,
                kind = card.kind,
                seed = card.id,
                maxImagePx = artPx,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
            when {
                card.kind != CardKind.MONSTER -> Text(
                    if (card.kind == CardKind.SPELL) "魔法" else "罠",
                    style = text.stat,
                    color = look.label,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth()
                )

                !showStats -> Text(
                    remember(card.level) { "★${card.level}" },
                    style = text.stat,
                    color = Gold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.fillMaxWidth()
                )

                else -> {
                    val atkNow = atk ?: card.atk
                    val defNow = def ?: card.def
                    val stats = remember(atkNow, defNow, card.atk, card.def) {
                        statsText(atkNow, card.atk, defNow, card.def)
                    }
                    Layout(
                        content = {
                            Text(
                                remember(card.level) { "★${card.level}" },
                                style = text.stat,
                                color = Gold,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(stats, style = text.stat, maxLines = 1, softWrap = false)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        measurePolicy = StatRowPolicy
                    )
                }
            }
        }
    }
}

/** 「1800/1500」の形の攻守。上がっていれば緑、下がっていれば赤、動いていれば太字。 */
private fun statsText(atk: Int, baseAtk: Int, def: Int, baseDef: Int): AnnotatedString = buildAnnotatedString {
    withStyle(statSpan(atk, baseAtk)) { append(atk.toString()) }
    withStyle(SlashSpan) { append("/") }
    withStyle(statSpan(def, baseDef)) { append(def.toString()) }
}

private val SlashSpan = SpanStyle(color = Gold.copy(alpha = 0.7f))

private fun statSpan(current: Int, base: Int) = SpanStyle(
    color = when {
        current > base -> Boost
        current < base -> Danger
        else -> Glyph
    },
    fontWeight = if (current == base) FontWeight.Normal else FontWeight.Bold
)

/**
 * レベル（左）と攻守（右）の並べ方。
 *
 * 攻守は幅を気にせずに測り、レベルと並べて入りきらなければレベルを置かない。
 * それでも攻守がはみ出すほど狭ければ、欠けさせずに全体を縮めて収める。
 */
private object StatRowPolicy : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val free = Constraints()
        val level = measurables[0].measure(free)
        val stats = measurables[1].measure(free)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else level.width + stats.width
        val height = max(level.height, stats.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        // レベルと攻守の間に最低限あける幅（文字の高さの 1/4）。
        val gap = stats.height / 4
        val showLevel = level.width + gap + stats.width <= width
        return layout(width, height) {
            if (showLevel) level.place(0, (height - level.height) / 2)
            val y = (height - stats.height) / 2
            if (stats.width <= width) {
                stats.place(width - stats.width, y)
            } else {
                val shrink = width.toFloat() / stats.width
                stats.placeWithLayer(width - stats.width, y) {
                    scaleX = shrink
                    scaleY = shrink
                    transformOrigin = TransformOrigin(1f, 0.5f)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 小さな絵札
// ---------------------------------------------------------------------------

/** [CardThumb] の大きさ。どれもカードと同じ縦横比（[CARD_ASPECT]）。 */
enum class ThumbSize(val width: Dp) {
    /** 幅 36dp。詰まった一覧（選ぶシートなど）の行。 */
    S(Dimens.thumbS.width),

    /** 幅 48dp。ふつうの一覧の行。 */
    M(Dimens.thumbM.width),

    /** 幅 96dp。カードの表がそのまま読める大きさ（格子の一覧・小さな詳細）。 */
    L(Dimens.thumbL.width)
}

/**
 * 一覧に置く、小さなカードの絵。どの画面でも同じ縦横比・同じ枠で出す。
 *
 * S と M は名前や数字を載せない（その大きさでは読めないので、行の文字に任せる）。種類は枠の色で分かる。
 * L はカードの表（[CardFace]）そのもの。
 * 飾りなので読み上げない。カードの名前は、行の文字として別に置くこと。
 */
@Composable
fun CardThumb(
    card: CardDef,
    size: ThumbSize = ThumbSize.M,
    modifier: Modifier = Modifier
) {
    val box = modifier
        .width(size.width)
        .aspectRatio(CARD_ASPECT)
    if (size == ThumbSize.L) {
        CardFace(card, box.clearAndSetSemantics { })
    } else {
        val look = FaceLooks[card.kind.ordinal]
        Box(
            box
                .clip(ThumbShape)
                .background(look.fill)
                .border(1.dp, look.border, ThumbShape)
                .padding(if (size == ThumbSize.S) 2.dp else 2.5.dp)
        ) {
            CardArt(
                imagePath = card.imagePath,
                kind = card.kind,
                seed = card.id,
                shape = ThumbArtShape,
                maxImagePx = 160,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

fun Color.lighten(amount: Float): Color = Color(
    red + (1f - red) * amount,
    green + (1f - green) * amount,
    blue + (1f - blue) * amount,
    alpha
)

fun Color.darken(amount: Float): Color = Color(
    red * (1f - amount),
    green * (1f - amount),
    blue * (1f - amount),
    alpha
)
