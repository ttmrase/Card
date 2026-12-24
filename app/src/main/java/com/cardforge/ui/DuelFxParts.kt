package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.game.CardInstance
import com.cardforge.ui.theme.Danger
import com.cardforge.ui.theme.Ink0
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ===========================================================================
// 演出の部品：時間の曲線・粒・位置合わせ
//
// 描画のたびに呼ばれるものばかりなので、どれも物を作らない（数だけで計算する）。
// ===========================================================================

/**
 * 画面の細かさ（密度）が 2 の画面で決めた長さ [px] を、いまの画面の細かさに合わせる。
 *
 * 線の太さ・角の丸み・粒の大きさを生の px で持つと、細かい画面（密度 3〜3.5 のスマホ）では、決めたときの
 * 3分の2から半分ほどに細く・小さくなる（確かめに使っている描画の道具は密度 2）。描くときに、これで直す。
 */
internal fun DrawScope.at2x(px: Float): Float = px * density * 0.5f

/** [t] の [a]〜[b] の区間を 0〜1 に引き伸ばす。 */
internal fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

internal fun easeOut(x: Float): Float = 1f - (1f - x) * (1f - x) * (1f - x)
internal fun easeIn(x: Float): Float = x * x * x
internal fun easeInOut(x: Float): Float =
    if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } / 2f

/** 行き過ぎてから戻る着地（0 → 1、途中で 1 を少し越える）。 */
internal fun easeOutBack(x: Float): Float {
    val c = 1.70158f
    val y = x - 1f
    return 1f + (c + 1f) * y * y * y + c * y * y
}

/** 0 → 1 → 0 の山。[rise] までに上がりきり、[fall] から下がる。 */
internal fun envelope(t: Float, rise: Float, fall: Float): Float = when {
    t < rise -> t / rise
    t > fall -> ((1f - t) / (1f - fall)).coerceAtLeast(0f)
    else -> 1f
}

internal fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
internal fun lerp(a: Offset, b: Offset, t: Float): Offset = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

/**
 * 線の太さごとの [Stroke]。描くたびに作らないよう、太さ（px、整数に丸める）ごとに1つだけ作って使い回す。
 * 画面の描画は1つのスレッドからしか呼ばれない。
 */
private val strokeCache = arrayOfNulls<Stroke>(49)

internal fun strokeOf(widthPx: Float): Stroke {
    val i = widthPx.roundToInt().coerceIn(1, 48)
    return strokeCache[i] ?: Stroke(width = i.toFloat()).also { strokeCache[i] = it }
}

/** [strokeOf] の、端を丸めたもの（弧の切れ端に使う）。 */
private val roundStrokeCache = arrayOfNulls<Stroke>(49)

internal fun roundStrokeOf(widthPx: Float): Stroke {
    val i = widthPx.roundToInt().coerceIn(1, 48)
    return roundStrokeCache[i] ?: Stroke(width = i.toFloat(), cap = StrokeCap.Round).also { roundStrokeCache[i] = it }
}

/**
 * 種 [seed] と番号から決まる 0〜1 の値。同じ出来事はいつも同じ散り方になる。
 * 乱数の道具を作らずに、数を混ぜるだけで出す（描画のたびに物を作らないため）。
 */
internal fun scatter(seed: Long, index: Int, salt: Int): Float {
    var x = seed * 6364136223846793005L + (index * 31L + salt) * 1442695040888963407L + 0x9E3779B97F4A7C15uL.toLong()
    x = x xor (x ushr 33)
    x *= -0xae502812aa7333L
    x = x xor (x ushr 29)
    x *= -0x3b314601e57a13adL
    x = x xor (x ushr 32)
    return ((x ushr 40) and 0xFFFFFF).toFloat() / 16777216f
}

/**
 * 中心から放射状に飛ぶ火花。[seed] で毎回同じ散り方にする。
 *
 * 飛んでいる向きに尾を引く。速い出始めは長く、勢いが落ちると短くなって、最後は点になる。始めは中心から少し離れた
 * 所に出す（全部を中心の1点から出すと、最初のコマが、くっついた点のかたまりに見える）。
 */
internal fun DrawScope.sparks(center: Offset, reach: Float, t: Float, color: Color, count: Int, seed: Long) {
    if (t <= 0f || t >= 1f) return
    val out = 0.2f + 0.8f * easeOut(t)
    val tail = 0.2f + 0.8f * easeOut(max(0f, t - 0.07f))
    val drop = reach * 0.25f * t * t
    for (i in 0 until count) {
        val angle = scatter(seed, i, 1) * 2f * PI.toFloat()
        val far = reach * (0.55f + scatter(seed, i, 2) * 0.6f)
        val width = at2x(3f + scatter(seed, i, 3) * 4f) * (1f - t)
        val dx = cos(angle) * far
        val dy = sin(angle) * far
        drawLine(
            color,
            Offset(center.x + dx * tail, center.y + dy * tail + drop),
            Offset(center.x + dx * out, center.y + dy * out + drop),
            width, StrokeCap.Round, alpha = 1f - t
        )
    }
}

/** 下から立ちのぼる光の粒。 */
internal fun DrawScope.rising(center: Offset, spread: Float, t: Float, color: Color, count: Int, seed: Long) {
    for (i in 0 until count) {
        val delay = scatter(seed, i, 4) * 0.4f
        val local = seg(t, delay, delay + 0.6f)
        if (local <= 0f || local >= 1f) continue
        val x = center.x + (scatter(seed, i, 5) - 0.5f) * spread * 2f
        val y = center.y + spread * 0.4f - spread * 1.4f * easeOut(local)
        val r = at2x(2f + scatter(seed, i, 6) * 3f) * (1f - local * 0.6f)
        drawCircle(color, r, Offset(x, y), alpha = 1f - local)
    }
}

/** まわりから中心へ集まる光の粒（[sparks] の逆）。近付くほど速く、明るくなり、着いたら消える。 */
internal fun DrawScope.gathering(center: Offset, reach: Float, t: Float, color: Color, count: Int, seed: Long) {
    if (t <= 0f || t >= 1f) return
    for (i in 0 until count) {
        // 粒ごとに少しずつ遅れて出て、そろって着く。
        val local = seg(t, scatter(seed, i, 21) * 0.45f, 1f)
        if (local <= 0f || local >= 1f) continue
        val angle = scatter(seed, i, 22) * 2f * PI.toFloat()
        val far = reach * (0.6f + scatter(seed, i, 23) * 0.55f)
        val d = far * (1f - local * local)
        val tail = far * (1f - max(0f, local - 0.12f).let { it * it })
        val x = cos(angle)
        val y = sin(angle)
        drawLine(
            color, Offset(center.x + x * tail, center.y + y * tail), Offset(center.x + x * d, center.y + y * d),
            at2x(2f + scatter(seed, i, 24) * 3f), StrokeCap.Round, alpha = min(1f, local * 2f)
        )
    }
}

/**
 * 立ちのぼる光。[brush] は原点を中心に半径 1 の円に塗った筆で、それを足もと [feet] から、幅の半分 [half]・高さ [height] に
 * 伸ばして描く。筆が円の縁で透明になっているので、上も横も、どこにも切れ目が出ない。足もとから下へは、短く丸く収める
 * （[below] は、下への長さの、幅の半分に対する割合。1 なら、上に伸びる前は丸い光になる）。
 */
internal fun DrawScope.lightPillar(
    brush: Brush, feet: Offset, half: Float, height: Float, alpha: Float, below: Float = 0.45f
) {
    if (half < 1f || height < 1f || alpha <= 0f) return
    withTransform({
        translate(feet.x, feet.y)
        scale(half, height, Offset.Zero)
    }) {
        drawRect(brush, Offset(-1f, -1f), Size(2f, 1f), alpha = min(1f, alpha))
    }
    withTransform({
        translate(feet.x, feet.y)
        scale(half, min(height, half) * below, Offset.Zero)
    }) {
        drawRect(brush, Offset(-1f, 0f), Size(2f, 1f), alpha = min(1f, alpha))
    }
}

/** 四隅のかぎ（照準）。端を丸めて、2本の線が合わさる角が欠けて見えないようにする。 */
internal fun DrawScope.corners(
    left: Float, top: Float, right: Float, bottom: Float,
    arm: Float, color: Color, width: Float, alpha: Float = 1f
) {
    drawLine(color, Offset(left, top), Offset(left + arm, top), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(left, top), Offset(left, top + arm), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(right, top), Offset(right - arm, top), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(right, top), Offset(right, top + arm), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(left, bottom), Offset(left + arm, bottom), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(left, bottom), Offset(left, bottom - arm), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(right, bottom), Offset(right - arm, bottom), width, StrokeCap.Round, alpha = alpha)
    drawLine(color, Offset(right, bottom), Offset(right, bottom - arm), width, StrokeCap.Round, alpha = alpha)
}

/**
 * [blade] の形を組み立てる場所。描くたびに空にして使い回す（描画は1つのスレッドからしか呼ばれず、描く命令は、
 * そのときの形を写して持って行く）。
 *
 * 大きさ 1 の形を1度だけ作って伸ばす方が簡単だが、Android 8 の描画は、形を伸ばす前の大きさ（1px）で絵にしてから
 * 引き伸ばすので、刃がぼやけた四角になる。いつも画面の px で組み立てる。
 */
private val bladePath = Path()

/** 点 [a] から [b] へ走る、両端がとがった斬撃。いちばん太い所の幅が [width]。短すぎるときは描かない。 */
internal fun DrawScope.blade(a: Offset, b: Offset, width: Float, color: Color, alpha: Float) {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val length = sqrt(dx * dx + dy * dy)
    if (length < 1f || width <= 0f || alpha <= 0f) return
    // いちばん太い所（半ばを少し過ぎたあたり）の、線から外へ張り出す点。曲線は、この点までの半分だけ膨らむ。
    val mx = a.x + dx * 0.55f
    val my = a.y + dy * 0.55f
    val nx = -dy / length * width
    val ny = dx / length * width
    bladePath.rewind()
    bladePath.moveTo(a.x, a.y)
    bladePath.quadraticTo(mx - nx, my - ny, b.x, b.y)
    bladePath.quadraticTo(mx + nx, my + ny, a.x, a.y)
    bladePath.close()
    drawPath(bladePath, color, alpha = min(1f, alpha))
}

// ---------------------------------------------------------------------------
// カードの形
// ---------------------------------------------------------------------------

/**
 * 枠 [slot] の中で、カードが実際に占める四角。縦向きなら枠に収まる縦長、横向き（守備表示）なら回して縮めた横長。
 * [SlotCard] と同じ計算。光・輪・破片・札は、枠ではなくこの四角に合わせる（横向きのカードに縦長の光が出ないように）。
 */
internal fun cardBounds(slot: Rect, rotated: Boolean): Rect {
    val cardW = min(slot.width, slot.height * CARD_ASPECT)
    val cardH = cardW / CARD_ASPECT
    val c = slot.center
    if (!rotated) return Rect(c.x - cardW / 2f, c.y - cardH / 2f, c.x + cardW / 2f, c.y + cardH / 2f)
    val fit = min(1f, min(slot.width / cardH, slot.height / cardW))
    val w = cardH * fit
    val h = cardW * fit
    return Rect(c.x - w / 2f, c.y - h / 2f, c.x + w / 2f, c.y + h / 2f)
}

internal fun Spot.bounds(): Rect = cardBounds(rect, rotated)

/** 四角の中心から、向き ([dx], [dy]) へ進んで縁に当たるまでの長さ。 */
internal fun reachWithin(rect: Rect, dx: Float, dy: Float): Float {
    val len = sqrt(dx * dx + dy * dy)
    if (len < 0.001f) return 0f
    val ux = abs(dx / len)
    val uy = abs(dy / len)
    val byX = if (ux > 0.0001f) rect.width / 2f / ux else Float.MAX_VALUE
    val byY = if (uy > 0.0001f) rect.height / 2f / uy else Float.MAX_VALUE
    return min(byX, byY)
}

// ---------------------------------------------------------------------------
// 傷：戦闘で破壊されると決まったカードに入れるひび
// ---------------------------------------------------------------------------

/**
 * ひびの線（カードの四角に対する割合で、始点 x, y・終点 x, y の順）。当たった所（中央の少し上）から縁へ走り、
 * 途中で枝分かれする。並びは、中央に近い線から（中央の3本、その先の5本、縁までの3本）。
 */
private val CrackLines = floatArrayOf(
    0.50f, 0.45f, 0.33f, 0.30f,
    0.50f, 0.45f, 0.66f, 0.58f,
    0.50f, 0.45f, 0.43f, 0.66f,
    0.33f, 0.30f, 0.23f, 0.13f,
    0.66f, 0.58f, 0.81f, 0.66f,
    0.43f, 0.66f, 0.51f, 0.82f,
    0.33f, 0.30f, 0.13f, 0.40f,
    0.66f, 0.58f, 0.70f, 0.80f,
    0.23f, 0.13f, 0.07f, 0.04f,
    0.81f, 0.66f, 0.96f, 0.90f,
    0.51f, 0.82f, 0.40f, 0.98f
)

/**
 * カードの四角（左上 [left], [top]、大きさ [width]×[height]）に、傷を描く。[amount] は 0〜1 で、ひびは中央から縁へ
 * 順に伸びる。カードは少し暗く、赤みを帯びる（まだ場にあるが、もう助からない、という見た目）。
 */
internal fun DrawScope.drawWound(left: Float, top: Float, width: Float, height: Float, amount: Float) {
    if (amount <= 0f) return
    val corner = CornerRadius(5.dp.toPx())
    drawRoundRect(Ink0, Offset(left, top), Size(width, height), corner, alpha = 0.4f * amount)
    drawRoundRect(Danger, Offset(left, top), Size(width, height), corner, alpha = 0.2f * amount)
    // 出始め（ひびが閉じるときは終わり）は細く。短い線の端の丸だけが、点になって残らないように。
    val thin = min(1f, amount * 3f)
    val glow = 3.5.dp.toPx() * thin
    val core = 1.4.dp.toPx() * thin
    val count = CrackLines.size / 4
    for (i in 0 until count) {
        // 中央の線が伸びきってから、その先の枝が伸びる（枝だけが、離れた所に浮いて見えないように）。
        val grow = when {
            i < 3 -> seg(amount, 0f, 0.36f)
            i < 8 -> seg(amount, 0.36f, 0.7f)
            else -> seg(amount, 0.7f, 1f)
        }
        if (grow <= 0f) continue
        val ax = left + CrackLines[i * 4] * width
        val ay = top + CrackLines[i * 4 + 1] * height
        val bx = ax + (left + CrackLines[i * 4 + 2] * width - ax) * grow
        val by = ay + (top + CrackLines[i * 4 + 3] * height - ay) * grow
        drawLine(Ink0, Offset(ax, ay), Offset(bx, by), glow, StrokeCap.Round, alpha = 0.85f)
        drawLine(WoundCore, Offset(ax, ay), Offset(bx, by), core, StrokeCap.Round)
    }
}

/** ひびの芯の色（白に近い赤）。 */
private val WoundCore = Color(0xFFFFD9D2)

/**
 * 枠いっぱいのカード（[SlotCard]）の上に、[DuelFx.woundOf] の傷を重ねる。濃さは描画の段階で読む。
 * [rotated] は、カードが横向き（守備表示）で描かれているか。
 */
internal fun Modifier.wounded(fx: DuelFx, card: CardInstance, rotated: () -> Boolean): Modifier = drawWithContent {
    drawContent()
    val amount = fx.woundOf(card)
    if (amount > 0f) drawWoundOnSlot(rotated(), amount)
}

/** 枠（この描画の大きさ）の中の、カードが実際に占める四角に傷を描く。[cardBounds] と同じ計算を、物を作らずに行う。 */
internal fun DrawScope.drawWoundOnSlot(rotated: Boolean, amount: Float) {
    val cardW = min(size.width, size.height * CARD_ASPECT)
    val cardH = cardW / CARD_ASPECT
    var w = cardW
    var h = cardH
    if (rotated) {
        val fit = min(1f, min(size.width / cardH, size.height / cardW))
        w = cardH * fit
        h = cardW * fit
    }
    drawWound((size.width - w) / 2f, (size.height - h) / 2f, w, h, amount)
}

// ---------------------------------------------------------------------------
// 位置合わせ
// ---------------------------------------------------------------------------

/** 演出の座標系で [rect] の位置と大きさに置く。 */
@Composable
internal fun AtRect(
    rect: Rect,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val density = LocalDensity.current
    // 位置と大きさを先に決めてから [modifier]（回転・拡大など）を掛ける。
    // 逆にすると、回転や拡大の中心がカードではなく画面の左上になってしまう。
    Box(
        Modifier
            .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
            .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
            .then(modifier),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/**
 * 演出の座標系の点 [at] を中心に、幅 [width] の置き場を作る（中身は横の中央に寄せる）。
 * 数字や短い札を、盤面の決まった場所に出すのに使う。
 */
@Composable
internal fun AtPoint(
    at: Offset,
    width: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val density = LocalDensity.current
    val half = with(density) { width.toPx() } / 2f
    Box(
        Modifier
            .offset { IntOffset((at.x - half).roundToInt(), at.y.roundToInt()) }
            .width(width)
            .then(modifier),
        contentAlignment = Alignment.TopCenter,
        content = content
    )
}

/**
 * 数字の札を、点 [at] を横の中央・上端にして置く。札は、中身の幅いっぱいに取り（幅の決まった置き場に入れると、
 * 5桁の数字の終わりが切れて、違う数に読める）、幅 [layerWidth] の画面からはみ出す分だけ内側へ寄せる。
 * [grow] は、出てくるときにいちばん大きくなる倍率。大きくなっている間も、画面に収まるようにする。
 */
@Composable
internal fun AtPointWithin(
    at: Offset,
    layerWidth: Float,
    grow: Float,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        Modifier
            .layout { measurable, constraints ->
                val plate = measurable.measure(Constraints())
                val half = plate.width * grow / 2f + 4.dp.toPx()
                val x = when {
                    layerWidth <= 0f -> at.x
                    layerWidth <= half * 2f -> layerWidth / 2f
                    else -> at.x.coerceIn(half, layerWidth - half)
                }
                layout(constraints.constrainWidth(plate.width), constraints.constrainHeight(plate.height)) {
                    plate.place((x - plate.width / 2f).roundToInt(), at.y.roundToInt())
                }
            }
            .then(modifier),
        content = content
    )
}

/**
 * 盤面の上に出す短い札（「無効」「セット」、攻守の比べなど）。何の上に出ても読めるよう、濃い下地と縁を付ける。
 */
@Composable
internal fun FxPlate(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.sp
) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text,
        fontSize = fontSize,
        lineHeight = fontSize * 1.25f,
        fontWeight = FontWeight.Black,
        color = color,
        maxLines = 1,
        softWrap = false,
        style = TextStyle(shadow = Shadow(Color.Black, Offset(0f, 1f), 3f)),
        modifier = modifier
            .background(Ink0.copy(alpha = 0.88f), shape)
            .border(1.dp, color.copy(alpha = 0.75f), shape)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}
