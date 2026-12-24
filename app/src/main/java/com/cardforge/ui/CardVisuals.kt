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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.ui.theme.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// ===========================================================================
// カードの見た目。一覧・デッキ編集・デュエルのどこでも同じ部品を使う。
// ===========================================================================

// 線の太さの下限は dp で決める（px で決めると、画素の細かい端末ほど線が細くなって消えてしまう）。
private val HairLine = 0.5.dp
private val EmblemLine = 0.6.dp

/**
 * カードの表と裏の角の丸み。
 *
 * カードを押せる枠に入れるときも、枠はこの形で切り抜く。これより丸い形で切ると、カードの縁が四隅だけ欠ける。
 */
internal val FaceShape = RoundedCornerShape(5.dp)

/** イラスト枠の角の丸み（[CardArt] をそのまま置いたとき）。 */
private val ArtShape = RoundedCornerShape(6.dp)

/** カードの表の中の、イラスト枠の角。外側の角から余白を引いた丸み（内側のほうが丸いと、四隅の余白だけが太く見える）。 */
private val FaceArtCorner = 3.dp
private val FaceArtShape = RoundedCornerShape(FaceArtCorner)

/** 小さな絵札（[CardThumb] の S・M）の角と、その中のイラスト枠の角。押せる枠の形は [FaceShape] と同じ決まり。 */
internal val ThumbShape = RoundedCornerShape(4.dp)
private val ThumbArtShape = RoundedCornerShape(2.5.dp)

/**
 * カードのイラスト枠。
 *
 * イラストが無いカードは、[seed]（カードのID）ごとに違う絵を描く（[SigilArt]）。
 * 同じカードはいつも同じ絵になるので、イラストが無くても見分けがつく。
 * [attribute] [race] にモンスターの属性・種族の「名前」を渡すと、絵の色と紋章がそれに合う。
 * カードがそのまま手元にあるなら、名前を自分で引く [CardArt]（card を渡す形）のほうを使う。
 *
 * [contentScale] は付けたイラストの出し方。省くと枠いっぱいに広げる（縦横比が合わないぶんは切れる）。
 * [ContentScale.Fit]（または Inside）を渡すと絵を切らずにまるごと出し、余った所は同じ絵をぼかして暗くしたもので埋める。
 * 1枚をじっくり見せる場所（[FullCard]）はこちらを使う。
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
    maxImagePx: Int = 640,
    attribute: String? = null,
    race: String? = null
) {
    val image = rememberCardImage(imagePath, maxImagePx)
    Box(
        modifier = modifier
            .clip(shape)
            .background(kindColor(kind).copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            // 絵が枠を埋めない出し方のときは、余った所を同じ絵をぼかして暗くしたもので埋める
            // （平らな色の帯にすると、小さな絵がぽつんと置かれただけに見える）。
            val whole = contentScale == ContentScale.Fit || contentScale == ContentScale.Inside
            val soft = if (whole) remember(image) { softCopy(image) } else null
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize().then(if (soft != null) Modifier.softBackdrop(soft) else Modifier)
            )
        } else {
            SigilArt(kind = kind, seed = seed, modifier = Modifier.fillMaxSize(), attribute = attribute, race = race)
        }
    }
}

/** ぼかした背景にする、小さく縮めた絵の長い辺（px）。これを引き伸ばして出すと、輪郭の溶けた絵になる。 */
private const val SOFT_COPY_SIDE = 32

/** ぼかした背景の上に重ねる暗さ。手前の絵（まるごとの絵）が背景に埋もれないようにする。 */
private val SoftBackdropShade = Color.Black.copy(alpha = 0.5f)

/**
 * [image] を、長い辺が [SOFT_COPY_SIDE] px になるまで縮めたもの。作れなければ null（背景は種類の色のままになる）。
 *
 * ぼかしの効果（RenderEffect）は Android 12 より前には無いので、縮めた絵を引き伸ばすことで代える。
 * 半分ずつ縮める（1度に縮めると、元の絵の点をとびとびに拾って、ざらついた色になる）。
 */
private fun softCopy(image: ImageBitmap): ImageBitmap? = runCatching {
    val paint = Paint().apply { filterQuality = FilterQuality.Medium }
    var current = image
    while (max(current.width, current.height) > SOFT_COPY_SIDE) {
        val ratio = max(0.5f, SOFT_COPY_SIDE.toFloat() / max(current.width, current.height))
        val width = max(1, (current.width * ratio).roundToInt())
        val height = max(1, (current.height * ratio).roundToInt())
        val next = ImageBitmap(width, height)
        androidx.compose.ui.graphics.Canvas(next).drawImageRect(
            current,
            IntOffset.Zero,
            IntSize(current.width, current.height),
            IntOffset.Zero,
            IntSize(width, height),
            paint
        )
        current = next
    }
    current
}.getOrNull()

/** 枠いっぱいに [soft]（小さく縮めた絵）を引き伸ばして敷き、暗くする。はみ出す分は、外側の枠の切り抜きに任せる。 */
private fun Modifier.softBackdrop(soft: ImageBitmap): Modifier = drawBehind {
    val scale = max(size.width / soft.width, size.height / soft.height)
    val width = (soft.width * scale).roundToInt()
    val height = (soft.height * scale).roundToInt()
    drawImage(
        soft,
        dstOffset = IntOffset(((size.width - width) / 2f).roundToInt(), ((size.height - height) / 2f).roundToInt()),
        dstSize = IntSize(width, height),
        filterQuality = FilterQuality.High
    )
    drawRect(SoftBackdropShade)
}

/**
 * [card] のイラスト枠。属性と種族の名前は [LocalMasterData] から引く
 * （入っていない場所では、種類の色と盾の紋章になる）。
 */
@Composable
fun CardArt(
    card: CardDef,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    shape: Shape = ArtShape,
    maxImagePx: Int = 640
) {
    val names = rememberCardNames(card)
    CardArt(
        imagePath = card.imagePath,
        kind = card.kind,
        modifier = modifier,
        contentScale = contentScale,
        seed = card.id,
        shape = shape,
        maxImagePx = maxImagePx,
        attribute = names.attribute,
        race = names.race
    )
}

/** 種類ごとの紋章。モンスターは盾、魔法は輝き、罠は逆三角。 */
fun DrawScope.drawEmblem(kind: CardKind, center: Offset, r: Float, color: Color) {
    EmblemPicture(kind, center, r, this).draw(this, color)
}

/**
 * 種類の紋章の形（[center] を中心に、半径 [r]）。
 *
 * 形を作るたびに線や面を組み立てるので、同じ大きさで何度も描くところ（カードの絵）では、
 * これを1度作って持っておき、描くときは [draw] だけを呼ぶ。
 */
internal class EmblemPicture(private val kind: CardKind, private val center: Offset, private val r: Float, density: Density) {
    private val hair = with(density) { HairLine.toPx() }
    private val outline = Stroke(max(with(density) { EmblemLine.toPx() }, r * 0.12f))
    private val thin = Stroke(max(hair, r * 0.08f))
    private val bar = max(hair, r * 0.1f)

    /** 盾の輪郭／輝き／外側の三角。 */
    private val main: Path

    /** 罠の内側の三角。 */
    private val inner: Path?

    init {
        when (kind) {
            CardKind.MONSTER -> {
                main = Path().apply {
                    moveTo(center.x - r * 0.8f, center.y - r * 0.8f)
                    lineTo(center.x + r * 0.8f, center.y - r * 0.8f)
                    lineTo(center.x + r * 0.8f, center.y + r * 0.05f)
                    lineTo(center.x, center.y + r)
                    lineTo(center.x - r * 0.8f, center.y + r * 0.05f)
                    close()
                }
                inner = null
            }

            CardKind.SPELL -> {
                main = Path().apply {
                    val short = r * 0.22f
                    for (i in 0 until 8) {
                        val a = PI / 4 * i - PI / 2
                        val len = if (i % 2 == 0) r else short
                        val x = center.x + (len * cos(a)).toFloat()
                        val y = center.y + (len * sin(a)).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                inner = null
            }

            CardKind.TRAP -> {
                main = Path().apply {
                    moveTo(center.x - r, center.y - r * 0.6f)
                    lineTo(center.x + r, center.y - r * 0.6f)
                    lineTo(center.x, center.y + r)
                    close()
                }
                inner = Path().apply {
                    moveTo(center.x - r * 0.42f, center.y - r * 0.28f)
                    lineTo(center.x + r * 0.42f, center.y - r * 0.28f)
                    lineTo(center.x, center.y + r * 0.45f)
                    close()
                }
            }
        }
    }

    fun draw(scope: DrawScope, color: Color) = with(scope) {
        when (kind) {
            CardKind.MONSTER -> {
                drawPath(main, color, alpha = 0.25f)
                drawPath(main, color, style = outline)
                drawLine(color, Offset(center.x, center.y - r * 0.5f), Offset(center.x, center.y + r * 0.55f), bar)
                drawLine(color, Offset(center.x - r * 0.4f, center.y - r * 0.15f), Offset(center.x + r * 0.4f, center.y - r * 0.15f), bar)
            }

            CardKind.SPELL -> {
                drawPath(main, color)
                drawCircle(color.copy(alpha = 0.35f), r * 0.55f, center, style = thin)
            }

            CardKind.TRAP -> {
                drawPath(main, color, style = outline)
                inner?.let { drawPath(it, color) }
            }
        }
    }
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
internal class FaceLook(kind: CardKind) {
    val frame = kindColor(kind)
    val fill: Brush = Brush.verticalGradient(listOf(frame.darken(0.55f), CardInk))

    /**
     * ふつうの縁。モンスターは、種類の色（金に近い黄土色）をそのまま使うとレベル7以上の金の縁と見分けがつかないので、
     * 暗いブロンズに沈める（魔法・罠の縁と同じくらいの明るさ）。
     */
    val border: Brush =
        if (kind == CardKind.MONSTER) Brush.linearGradient(listOf(frame.lighten(0.1f), frame.darken(0.25f), frame.darken(0.5f)))
        else Brush.linearGradient(listOf(frame.lighten(0.35f), frame, frame.darken(0.3f)))

    /** 「魔法」「罠」の文字の色。 */
    val label: Color = frame.lighten(0.4f)
}

internal val FaceLooks = CardKind.entries.map { FaceLook(it) }

/** このレベル以上のモンスターは、縁を金にする（リリースが2体要る、切り札の格）。 */
const val PREMIUM_LEVEL = 7

/** 金の縁のいちばん明るい所。 */
private val GoldPale = Color(0xFFFFF0B8)

/**
 * 金の縁。左上と右下が白っぽく光る、斜めのグラデーション。
 * ふつうのモンスターの縁（暗いブロンズ）とは、色みではなく明るさと太さで見分けられるようにしてある
 * （小さな絵札の 1〜2dp の縁では、色みの違いは見えない）。
 */
internal val GoldFrame: Brush = Brush.linearGradient(listOf(GoldPale, GoldBright, Gold, GoldBright, GoldPale))

/** 縁を金にするカードか。 */
internal fun CardDef.isPremium(): Boolean = kind == CardKind.MONSTER && level >= PREMIUM_LEVEL

/** 表の縁の太さ。金の縁は太くして、色が見分けにくい小さな札でも「縁が太く明るい札」と分かるようにする。 */
private val FaceBorder = 1.5.dp
private val FacePremiumBorder = 2.5.dp

/** 絵の上の印（属性の丸・トークンの「T」）と効果の点を載せる、カードの幅の下限。これより狭いと読めないので載せない。 */
private val FaceMarksMinWidth = 56.dp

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
 * - 絵の色は属性、中央の紋章は種族で変わる（名前は [LocalMasterData] から引く）。
 *   レベル [PREMIUM_LEVEL] 以上は縁が金になる。
 * - 幅が 56dp 以上あるときだけ、絵の右上に属性の印、左上にトークンの「T」、★の横に「効果あり」の金の点を載せる
 *   （それより小さい札では読めず、うるさくなるだけなので載せない）。
 * - 読み上げでは、名前・「レベル4」・「攻撃力 1800、守備力 1500」（魔法・罠は「魔法カード」「罠カード」）と読まれる。
 *   札の中の文字（「★4」「1800/1500」）は記号なので、それぞれに読み方を付けてある。文字そのものは残してあるので、
 *   押せる枠（盤面のスロットなど）に入れれば、その枠の中身としてまとめて読まれる。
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
    val premium = card.isPremium()
    val names = rememberCardNames(card)
    BoxWithConstraints(
        modifier
            .clip(FaceShape)
            .background(look.fill)
            .border(if (premium) FacePremiumBorder else FaceBorder, if (premium) GoldFrame else look.border, FaceShape)
    ) {
        // 幅 64dp を基準にした倍率。
        val unit = (maxWidth.value / 64f).coerceIn(0.75f, 2.4f)
        val marks = maxWidth >= FaceMarksMinWidth
        // イラストは、カードの幅より細かく読んでも見た目は変わらないので、幅に合わせた大きさで読む。
        val artPx = constraints.maxWidth
        val density = LocalDensity.current
        val base = LocalTextStyle.current
        val text = remember(unit, density, base) { FaceText(unit, density, base) }
        // 金の縁は太いので、そのままの余白では絵と数字が縁にくっつく。縁の内側に、細いすき間をいつも残す。
        val inset = if (premium) max(2.5f * unit, FacePremiumBorder.value + 0.75f) else 2.5f * unit
        // 名前の行だけは、右をふつうの余白まで使う。小さな札では、ここで1文字減るだけで見分けにくくなる
        // （「アララギの守…」と「アララギの巫女」）。
        val endInset = Modifier.padding(end = (inset - 2.5f * unit).dp)
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = inset.dp, top = inset.dp, end = (2.5f * unit).dp, bottom = inset.dp),
            verticalArrangement = Arrangement.spacedBy((1.5f * unit).dp)
        ) {
            Text(
                card.name,
                style = text.name,
                color = Glyph,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    // ほかの文字に読み方を付けているので、名前にも付けておく（読み方のある文字だけが読まれる端末でも、名前が落ちない）。
                    .semantics { contentDescription = card.name }
            )
            Box(
                endInset
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                CardArt(
                    imagePath = card.imagePath,
                    kind = card.kind,
                    seed = card.id,
                    shape = FaceArtShape,
                    maxImagePx = artPx,
                    attribute = names.attribute,
                    race = names.race,
                    modifier = Modifier.fillMaxSize()
                )
                if (marks) {
                    if (card.isToken) {
                        TokenMark(
                            side = (15f * unit).dp,
                            corner = FaceArtCorner,
                            modifier = Modifier.align(Alignment.TopStart)
                        )
                    }
                    names.attribute?.let {
                        AttributeBadge(
                            it,
                            diameter = (11.5f * unit).dp,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding((1.5f * unit).dp)
                        )
                    }
                }
            }
            val effectDot = marks && card.hasEffect
            when {
                card.kind != CardKind.MONSTER -> Text(
                    if (card.kind == CardKind.SPELL) "魔法" else "罠",
                    style = text.stat,
                    color = look.label,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = if (card.kind == CardKind.SPELL) "魔法カード" else "罠カード" }
                )

                !showStats -> Row(
                    endInset.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LevelText(card.level, text.stat)
                    if (effectDot) EffectDot(unit, Modifier.padding(start = (1.1f * unit).dp))
                }

                else -> {
                    val atkNow = atk ?: card.atk
                    val defNow = def ?: card.def
                    val stats = remember(atkNow, defNow, card.atk, card.def) {
                        statsText(atkNow, card.atk, defNow, card.def)
                    }
                    Layout(
                        content = {
                            // レベルと「効果あり」の点はひと組。幅が足りなければ一緒に消える。
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                LevelText(card.level, text.stat)
                                if (effectDot) EffectDot(unit, Modifier.padding(start = (1.1f * unit).dp))
                            }
                            Text(
                                stats,
                                style = text.stat,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.semantics { contentDescription = "攻撃力 $atkNow、守備力 $defNow" }
                            )
                        },
                        modifier = endInset.fillMaxWidth(),
                        measurePolicy = StatRowPolicy
                    )
                }
            }
        }
    }
}

@Composable
private fun LevelText(level: Int, style: TextStyle) {
    Text(
        remember(level) { "★$level" },
        style = style,
        color = Gold,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.semantics { contentDescription = "レベル$level" }
    )
}

/** 「効果を持つ」ことを示す金の点。★の横に置く。 */
@Composable
private fun EffectDot(unit: Float, modifier: Modifier = Modifier) {
    Spacer(
        modifier
            .size((3.4f * unit).dp)
            .drawBehind { drawCircle(GoldBright) }
    )
}

/** 「1800/1500」の形の攻守。上がっていれば緑、下がっていれば赤、動いていれば太字。 */
private fun statsText(atk: Int, baseAtk: Int, def: Int, baseDef: Int): AnnotatedString = buildAnnotatedString {
    withStyle(statSpan(atk, baseAtk)) { append(atk.toString()) }
    withStyle(SlashSpan) { append("/") }
    withStyle(statSpan(def, baseDef)) { append(def.toString()) }
}

internal val SlashSpan = SpanStyle(color = Gold.copy(alpha = 0.7f))

internal fun statSpan(current: Int, base: Int) = SpanStyle(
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
        // レベルと攻守の間に最低限あける幅（文字の高さの 1/5）。
        val gap = stats.height / 5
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
 * 一覧の行・選ぶシート・デッキの中身など、カードを小さく見せる所はこれを使う
 * （`ListRow(leading = { CardThumb(card) })`。[CardArt] に絵のパスと種類を渡す古い形だと、属性の色と種族の紋章が出ない）。
 *
 * S と M は名前や数字を載せない（その大きさでは読めないので、行の文字に任せる）。種類は枠の色、
 * 属性は絵の色、種族は中央の紋章で分かる。レベル [PREMIUM_LEVEL] 以上は縁が太い金になる。
 * L はカードの表（[CardFace]）そのもの。
 * 飾りなので読み上げない。カードの名前は、行の文字として別に置くこと。
 *
 * [master] は属性・種族の名前を引く先。省くと [LocalMasterData]（アプリの画面では AppRoot が入れている）。
 * 取り込むファイルの中のカードのように、手元とは別の属性・種族の一覧で作られたカードは、その一覧を渡す。
 */
@Composable
fun CardThumb(
    card: CardDef,
    size: ThumbSize = ThumbSize.M,
    modifier: Modifier = Modifier,
    master: MasterData? = LocalMasterData.current
) {
    if (master !== LocalMasterData.current) {
        CompositionLocalProvider(LocalMasterData provides master) { CardThumb(card, size, modifier, master) }
        return
    }
    val box = modifier
        .width(size.width)
        .aspectRatio(CARD_ASPECT)
    if (size == ThumbSize.L) {
        CardFace(card, box.clearAndSetSemantics { })
    } else {
        val look = FaceLooks[card.kind.ordinal]
        val premium = card.isPremium()
        Box(
            box
                .clip(ThumbShape)
                .background(look.fill)
                .border(if (premium) 2.dp else 1.dp, if (premium) GoldFrame else look.border, ThumbShape)
                // 金の縁は太いぶん、絵との間を少し空ける（縁と絵がくっつくと、太さが分からなくなる）。
                .padding(if (premium) 3.dp else if (size == ThumbSize.S) 2.dp else 2.5.dp)
        ) {
            CardArt(card, Modifier.fillMaxSize(), shape = ThumbArtShape, maxImagePx = 160)
        }
    }
}

/**
 * 中身を見せてはいけないカード（相手の伏せカード・相手の手札など）の、小さな絵。[CardThumb] と同じ大きさの裏面。
 * 選ぶ一覧に見えないカードを並べるときは、名前も絵もこれに置き換える（カードの中身は渡さない）。
 */
@Composable
fun CardBackThumb(size: ThumbSize = ThumbSize.M, modifier: Modifier = Modifier) {
    CardBack(
        modifier
            .width(size.width)
            .aspectRatio(CARD_ASPECT)
            .clearAndSetSemantics { }
    )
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
