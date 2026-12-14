package com.cardforge.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ===========================================================================
// カードの絵の中身（イラストを付けていないカードに描く絵）
//
// 1枚ごとに違って見えるよう、3つのものから絵を決める:
//   属性の「名前」→ 絵の色（闇は紫、水は青 …）。IDは端末ごとに違うので、名前で引く。
//   種族の「名前」→ 中央の紋章（ドラゴン族は翼、機械族は歯車 …）。
//   カードのID   → 紋様の形・向き・背景の柄（同じ属性・種族どうしを見分けるため）。
// 魔法と罠は種類の色のまま、色みの幅と背景の柄で1枚ずつ変える。
//
// デュエル中は同じ絵が何十枚も並び、演出のたびに描き直される。そこで
//   - 「どう描くか」（CardArtPlan）はカード1枚につき1度だけ決める（remember）
//   - 線や面の形（ArtPicture）は大きさが変わったときだけ作る（drawWithCache）
//   - 描くとき（onDraw）は、作ってある形を順に描くだけで、何も作らない
// としている。
// ===========================================================================

private val ArtHair = 0.5.dp

// 絵の細かさは、絵の短い辺の長さで3段階に変える（小さな札がうるさくならないように）。
//   ArtPlainMax 未満 … 輪と紋章だけ（一覧の小さな絵）
//   ArtFineMin 未満  … 輪・多角形・紋章（手札・盤面）
//   それ以上         … 内側の輪・星形・頂点の点まで描く（大きく見せるとき）
private val ArtPlainMax = 48.dp
private val ArtFineMin = 88.dp

// ---------------------------------------------------------------------------
// 属性の色
// ---------------------------------------------------------------------------

/**
 * 属性ごとの絵の色。色相（0〜360）・彩度・明るさ。
 *
 * 光（黄）と地（茶）のように色相が近いものは、明るさと彩度で離してある。
 */
internal class AttributeTone(
    val hue: Float,
    val saturation: Float,
    val value: Float,
    /** 絵の下のほう（影）で、色相をどれだけずらすか。光は橙へ、水は藍へ寄せると、濁らずに深く見える。 */
    val deepShift: Float = 16f
) {
    /** 属性の印（丸）の地。暗く沈めて、上の白い文字が読めるようにする。 */
    val badgeFill: Color = Color.hsv(hue, 0.70f, 0.26f)

    /** 属性の印の縁。 */
    val badgeRing: Color = Color.hsv(hue, 0.42f, 1f)
}

private val ToneDark = AttributeTone(275f, 0.60f, 0.52f, deepShift = -14f)
private val ToneLight = AttributeTone(50f, 0.52f, 0.78f, deepShift = -16f)
private val ToneFire = AttributeTone(8f, 0.76f, 0.64f, deepShift = -10f)
private val ToneWater = AttributeTone(210f, 0.72f, 0.60f, deepShift = 16f)
private val ToneEarth = AttributeTone(32f, 0.66f, 0.36f, deepShift = -12f)
private val ToneWind = AttributeTone(140f, 0.60f, 0.48f, deepShift = 20f)
private val ToneDivine = AttributeTone(320f, 0.40f, 0.68f, deepShift = -16f)

/**
 * 属性の名前から色を決める。
 *
 * 初めから入っている7つは決まった色。プレイヤーが作った属性は、名前から決まる色相
 * （同じ名前ならいつも同じ色）にする。
 */
internal fun attributeTone(name: String): AttributeTone = when {
    name.contains("闇") -> ToneDark
    name.contains("光") -> ToneLight
    name.contains("炎") || name.contains("火") -> ToneFire
    name.contains("水") -> ToneWater
    name.contains("地") -> ToneEarth
    name.contains("風") -> ToneWind
    name.contains("神") -> ToneDivine
    else -> AttributeTone(Math.floorMod(name.hashCode(), 360).toFloat(), 0.58f, 0.54f)
}

// ---------------------------------------------------------------------------
// 種族の紋章
// ---------------------------------------------------------------------------

/** モンスターの絵の中央に描く紋章。 */
internal enum class RaceGlyph {
    /** 盾。種族が決まっていないカード。 */
    SHIELD,
    WING, SWORD, GEAR, EYE, CLAW, LEAF, FLAME, CRYSTAL, WAVE, HALO, HORN, SKULL, BOLT
}

/** 名前に手がかりが無い種族に、名前から割り当てる紋章（意味の強い 輪・角・骸骨 は入れない）。 */
private val FallbackGlyphs = listOf(
    RaceGlyph.CLAW, RaceGlyph.EYE, RaceGlyph.CRYSTAL, RaceGlyph.LEAF, RaceGlyph.FLAME,
    RaceGlyph.WAVE, RaceGlyph.BOLT, RaceGlyph.SWORD, RaceGlyph.WING, RaceGlyph.GEAR
)

private fun String.hasAny(vararg words: String): Boolean = words.any { contains(it) }

/**
 * 種族の名前から紋章を選ぶ。
 *
 * 名前に含まれる言葉で決める（「海竜族」は波、「鳥獣族」は翼になるよう、上から順に見る）。
 * どれにも当たらない名前は、名前から決まる紋章（同じ名前ならいつも同じ）。種族なしは盾。
 */
internal fun raceGlyph(race: String?): RaceGlyph {
    if (race.isNullOrBlank()) return RaceGlyph.SHIELD
    return when {
        race.hasAny("アンデ", "不死", "ゾンビ", "骸", "霊") -> RaceGlyph.SKULL
        race.hasAny("悪魔", "デーモン", "鬼") -> RaceGlyph.HORN
        race.hasAny("天使", "聖", "神") -> RaceGlyph.HALO
        race.hasAny("機械", "マシン", "ロボ", "サイバー") -> RaceGlyph.GEAR
        race.hasAny("恐竜") -> RaceGlyph.CLAW
        race.hasAny("海", "魚", "水", "氷") -> RaceGlyph.WAVE
        race.hasAny("ドラゴン", "竜", "龍", "鳥", "翼") -> RaceGlyph.WING
        race.hasAny("魔法", "魔導", "呪", "サイキック", "超能") -> RaceGlyph.EYE
        race.hasAny("戦士", "騎士", "剣", "武") -> RaceGlyph.SWORD
        race.hasAny("獣", "爬虫", "牙") -> RaceGlyph.CLAW
        race.hasAny("植物", "草", "花", "樹", "虫") -> RaceGlyph.LEAF
        race.hasAny("炎", "火") -> RaceGlyph.FLAME
        race.hasAny("岩", "石", "鉱") -> RaceGlyph.CRYSTAL
        race.hasAny("雷", "電") -> RaceGlyph.BOLT
        else -> FallbackGlyphs[Math.floorMod(race.hashCode(), FallbackGlyphs.size)]
    }
}

// ---------------------------------------------------------------------------
// 1枚ぶんの描き方
// ---------------------------------------------------------------------------

/** 背景の柄。紋様の後ろに大きく薄く入れて、札ごとの構図を変える。 */
private const val MOTIF_COUNT = 6
private const val MOTIF_MOON = 0
private const val MOTIF_RAYS = 1
private const val MOTIF_BANDS = 2
private const val MOTIF_PEAKS = 3
private const val MOTIF_ARCS = 4
private const val MOTIF_HORIZON = 5

/**
 * カード1枚の絵の描き方。種類・カードのID・属性と種族の名前から決まる（同じカードはいつも同じ絵）。
 *
 * [attribute] [race] はモンスターだけが使う。null（決まっていない・名前を引けない場所）なら、
 * 色は種類の色、紋章は盾になる。
 */
internal class CardArtPlan(val kind: CardKind, seed: String?, attribute: String?, race: String?) {
    // 形と向きは、以前と同じ順に乱数を引く（同じカードの紋様の形を変えないため）。
    private val rng = java.util.Random((seed ?: kind.name).hashCode().toLong() * 31 + kind.ordinal)
    val sides = 3 + rng.nextInt(6)
    val rotation = rng.nextFloat() * 360f
    val skip = if (sides >= 5) 2 else 1
    val rings = 1 + rng.nextInt(2)

    /** 絵の地の色（上→下）。 */
    val top: Color
    val bottom: Color

    /** 背景の柄と、その左右の向き・回り具合。 */
    val motif: Int
    val flip: Boolean
    val motifTurn: Float

    /** モンスターの紋章。魔法・罠では使わない（種類の紋章を描く）。 */
    val glyph: RaceGlyph = if (kind == CardKind.MONSTER) raceGlyph(race) else RaceGlyph.SHIELD

    val background: Brush

    init {
        val shift = rng.nextFloat() - 0.5f
        val s = rng.nextFloat()
        val v = rng.nextFloat()
        val deep = rng.nextFloat()
        val tone = if (kind == CardKind.MONSTER && !attribute.isNullOrBlank()) attributeTone(attribute) else null
        val hue: Float
        var deepShift = 20f
        if (tone != null) {
            deepShift = tone.deepShift
            // 色相は属性の色から少しだけずらす（色で属性が分かることを優先する）。
            // 鮮やかさと明るさは札ごとに広めに振る。属性も種族も同じ札（同じテーマで組んだデッキの手札）は、
            // 紋章も色相も同じになるので、ここが狭いと名前を読むまで見分けがつかない。
            // 明るさで分けている属性どうし（光と地）が入れ替わって見えない幅にとどめてある。
            hue = wrapHue(tone.hue + shift * ToneHueSpread)
            top = Color.hsv(
                hue,
                (tone.saturation + (s - 0.5f) * ToneSaturationSpread).coerceIn(0.2f, 1f),
                (tone.value + (v - 0.5f) * ToneValueSpread).coerceIn(0.16f, 1f)
            )
        } else if (kind == CardKind.MONSTER) {
            // 属性を引けないモンスターは、これまでどおり種類の色を中心に少し振る。
            hue = wrapHue(hueOf(kindColor(kind)) + shift * 50f)
            top = Color.hsv(hue, 0.55f + s * 0.2f, 0.42f + v * 0.12f)
        } else {
            // 魔法・罠は種類の色のまま。見分けの手がかりが色と柄しか無いので、色みと明るさを広めに振る。
            hue = wrapHue(hueOf(kindColor(kind)) + shift * 76f)
            top = Color.hsv(hue, 0.5f + s * 0.3f, 0.38f + v * 0.26f)
        }
        bottom = Color.hsv(wrapHue(hue + deepShift), 0.7f, 0.16f + deep * 0.06f)
        background = Brush.verticalGradient(listOf(top, bottom))
        motif = rng.nextInt(MOTIF_COUNT)
        flip = rng.nextBoolean()
        motifTurn = rng.nextFloat()
    }
}

/** 属性の色の中で、札ごとに振る色相（度）・鮮やかさ・明るさの幅（±半分ずつ）。 */
private const val ToneHueSpread = 26f
private const val ToneSaturationSpread = 0.30f
private const val ToneValueSpread = 0.30f

private fun wrapHue(hue: Float): Float = ((hue % 360f) + 360f) % 360f

/** 色の色相（0〜360）。 */
private fun hueOf(color: Color): Float {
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
    return wrapHue(hue)
}

/**
 * カードの属性と種族の名前。絵の色と紋章を決めるのに使う。
 *
 * 名前は [LocalMasterData] から引く。入っていない場所・決まっていないカード・モンスター以外では null。
 */
internal class CardNames(val attribute: String?, val race: String?)

private val NoNames = CardNames(null, null)

@Composable
internal fun rememberCardNames(card: CardDef): CardNames {
    val master = LocalMasterData.current
    if (master == null || card.kind != CardKind.MONSTER) return NoNames
    return remember(master, card.attributeId, card.raceId) {
        CardNames(
            attribute = master.attributes.firstOrNull { it.id == card.attributeId }?.name?.takeIf { it.isNotBlank() },
            race = master.races.firstOrNull { it.id == card.raceId }?.name?.takeIf { it.isNotBlank() }
        )
    }
}

// ---------------------------------------------------------------------------
// 描く
// ---------------------------------------------------------------------------

/**
 * イラストの無いカードの絵。
 *
 * [seed] にはカードのIDを渡す。[attribute] [race] はモンスターの属性・種族の「名前」
 * （[rememberCardNames] で引ける）。渡さなければ、種類の色と盾の紋章で描く。
 */
@Composable
fun SigilArt(
    kind: CardKind,
    seed: String?,
    modifier: Modifier = Modifier,
    attribute: String? = null,
    race: String? = null
) {
    val plan = remember(kind, seed, attribute, race) { CardArtPlan(kind, seed, attribute, race) }
    Spacer(
        modifier
            // 背景の柄（光の筋・弧・山・月）は、枠より大きく作ってある。枠の外へはみ出して隣の絵に重ならないよう、
            // ここで切る（描く範囲を絞るだけで、層は増えない）。
            .clipToBounds()
            .drawWithCache {
                val picture = ArtPicture(plan, size, this)
                onDrawBehind { picture.draw(this) }
            }
    )
}

/** ある大きさでの絵の形。大きさが変わるまで使い回す。 */
private class ArtPicture(private val plan: CardArtPlan, size: Size, density: Density) {
    private val w = size.width
    private val h = size.height
    private val least = min(w, h)
    private val center = Offset(w / 2f, h * 0.48f)
    private val r = least * 0.38f
    private val plain = least < with(density) { ArtPlainMax.toPx() }
    private val fine = least >= with(density) { ArtFineMin.toPx() }
    private val hair = with(density) { ArtHair.toPx() }
    private val lineWidth = max(hair, r * 0.035f)
    private val line = Stroke(lineWidth)

    // 手札の大きさでは、多角形を1本の太めの線で見せる（三角・四角・五角…の形が、札ごとの目印になる）。
    private val sealLine = if (fine) line else Stroke(max(hair * 1.6f, r * 0.065f))

    private val glow = Brush.radialGradient(
        listOf(Glyph.copy(alpha = 0.26f), Color.Transparent),
        center = center,
        radius = r * 1.5f
    )
    private val gloss = Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
        start = Offset.Zero,
        end = Offset(w * 0.6f, h * 0.5f)
    )

    // ---- 背景の柄 ----
    private val motifPath: Path? = motifPath()

    // 小さな札では、柄を少し濃くする。魔法・罠は紋章が種類ごとに1つしか無く、モンスターも属性と種族が同じなら
    // 紋章と色みが同じになるので、札どうしの違いは色の濃淡と柄だけになる。
    // 大きく見せるときは星形や頂点の点でも見分けられるので、濃くしない（濃い柄は大きいとうるさい）。
    private val boldMotif = !fine
    private val motifLight = if (boldMotif) MotifLightBold else MotifLight
    private val motifDark = if (boldMotif) MotifDarkBold else MotifDark
    private val motifStroke = Stroke(w * 0.07f)
    private val moonCenter = Offset(if (plan.flip) w * 0.24f else w * 0.76f, h * 0.2f)
    private val arcCenter = Offset(if (plan.flip) 0f else w, h)
    private val horizonY = h * 0.7f

    // ---- 輪と多角形 ----
    private val polygon: Path?
    private val star: Path?
    private val dots: FloatArray?

    // ---- 紋章 ----
    private val emblemRadius = if (plain) least * 0.3f else r * 0.5f
    private val emblemShade = Brush.radialGradient(
        listOf(plan.bottom.copy(alpha = 0.62f), plan.bottom.copy(alpha = 0.3f), Color.Transparent),
        center = center,
        radius = emblemRadius * 1.7f
    )
    private val glyph: GlyphPaths? =
        if (plan.kind == CardKind.MONSTER) buildGlyph(plan.glyph, center, emblemRadius, max(hair * 1.2f, emblemRadius * 0.12f)) else null

    /** 魔法・罠の、種類の紋章。 */
    private val kindEmblem: EmblemPicture? =
        if (plan.kind == CardKind.MONSTER) null else EmblemPicture(plan.kind, center, emblemRadius * 0.9f, density)

    init {
        if (!plain) {
            val n = plan.sides
            val xs = FloatArray(n)
            val ys = FloatArray(n)
            val turn = plan.rotation * PI / 180.0
            for (i in 0 until n) {
                val a = 2 * PI * i / n - PI / 2 + turn
                xs[i] = center.x + (r * cos(a)).toFloat()
                ys[i] = center.y + (r * sin(a)).toFloat()
            }
            polygon = Path().apply {
                for (i in 0 until n) if (i == 0) moveTo(xs[i], ys[i]) else lineTo(xs[i], ys[i])
                close()
            }
            star = if (fine && plan.skip > 1) {
                Path().apply {
                    for (i in 0 until n) {
                        val k = (i * plan.skip) % n
                        if (i == 0) moveTo(xs[k], ys[k]) else lineTo(xs[k], ys[k])
                    }
                    close()
                }
            } else null
            dots = if (fine) FloatArray(n * 2) { if (it % 2 == 0) xs[it / 2] else ys[it / 2] } else null
        } else {
            polygon = null
            star = null
            dots = null
        }
    }

    private fun motifPath(): Path? = when (plan.motif) {
        MOTIF_RAYS -> Path().apply {
            // 中心から外へ広がる光の筋。
            val n = 7
            val far = hypot(w, h)
            val half = PI / n * 0.42
            for (i in 0 until n) {
                val a = 2 * PI * (i + plan.motifTurn) / n
                moveTo(center.x, center.y)
                lineTo(center.x + (far * cos(a - half)).toFloat(), center.y + (far * sin(a - half)).toFloat())
                lineTo(center.x + (far * cos(a + half)).toFloat(), center.y + (far * sin(a + half)).toFloat())
                close()
            }
        }

        MOTIF_BANDS -> Path().apply {
            // 斜めの帯。
            val band = w * 0.17f
            val slant = w * 0.55f
            for (k in 0 until 3) {
                val x0 = w * (0.02f + k * 0.42f + plan.motifTurn * 0.12f)
                if (plan.flip) {
                    moveTo(w - x0, 0f); lineTo(w - x0 - band, 0f)
                    lineTo(w - x0 - band + slant, h); lineTo(w - x0 + slant, h)
                } else {
                    moveTo(x0, 0f); lineTo(x0 + band, 0f)
                    lineTo(x0 + band - slant, h); lineTo(x0 - slant, h)
                }
                close()
            }
        }

        MOTIF_PEAKS -> Path().apply {
            // 下からそびえる山の影。
            fun x(u: Float) = if (plan.flip) w * (1f - u) else w * u
            moveTo(x(-0.1f), h); lineTo(x(0.28f), h * 0.56f); lineTo(x(0.66f), h); close()
            moveTo(x(0.36f), h); lineTo(x(0.74f), h * (0.36f + plan.motifTurn * 0.1f)); lineTo(x(1.12f), h); close()
        }

        MOTIF_HORIZON -> Path().apply {
            // 地平線から昇る円。
            val sun = least * 0.44f
            arcTo(Rect(w / 2f - sun, horizonY - sun, w / 2f + sun, horizonY + sun), 180f, 180f, true)
            close()
        }

        else -> null
    }

    fun draw(scope: DrawScope) = with(scope) {
        drawRect(plan.background)
        drawMotif()
        drawCircle(glow, radius = r * 1.5f, center = center)

        drawCircle(RingColor, r, center, style = line)
        if (fine && plan.rings > 1) drawCircle(InnerRingColor, r * 0.72f, center, style = line)
        polygon?.let { drawPath(it, if (fine) PolygonColor else SealColor, style = sealLine) }
        star?.let { drawPath(it, StarColor, style = line) }
        dots?.let {
            var i = 0
            while (i < it.size) {
                drawCircle(DotColor, lineWidth * 1.6f, Offset(it[i], it[i + 1]))
                i += 2
            }
        }

        if (glyph != null) {
            // 紋章の後ろを少し沈めて、後ろの線と混ざらないようにする。
            drawCircle(emblemShade, radius = emblemRadius * 1.7f, center = center)
            glyph.draw(this, GlyphColor, plan.bottom)
        } else {
            kindEmblem?.draw(this, GlyphColor)
        }

        // 左上から差す光沢。
        drawRect(gloss)
    }

    private fun DrawScope.drawMotif() {
        when (plan.motif) {
            MOTIF_MOON -> {
                drawCircle(motifLight, least * 0.3f, moonCenter)
                drawCircle(motifLight, least * 0.3f, moonCenter, style = line)
            }

            MOTIF_ARCS -> {
                drawCircle(motifLight, w * 0.52f, arcCenter, style = motifStroke)
                drawCircle(motifLight, w * 0.78f, arcCenter, style = motifStroke)
                drawCircle(motifLight, w * 1.04f, arcCenter, style = motifStroke)
            }

            MOTIF_PEAKS -> motifPath?.let { drawPath(it, motifDark) }

            MOTIF_HORIZON -> {
                motifPath?.let { drawPath(it, motifLight) }
                drawRect(motifDark, topLeft = Offset(0f, horizonY), size = Size(w, h - horizonY))
            }

            else -> motifPath?.let { drawPath(it, motifLight) }
        }
    }
}

// 描くたびに色を作らないよう、使う色は先に作っておく。
private val GlyphColor = Glyph.copy(alpha = 0.92f)
private val RingColor = Glyph.copy(alpha = 0.3f)
private val InnerRingColor = Glyph.copy(alpha = 0.18f)
private val PolygonColor = Glyph.copy(alpha = 0.42f)
private val SealColor = Glyph.copy(alpha = 0.6f)
private val StarColor = Glyph.copy(alpha = 0.22f)
private val DotColor = Glyph.copy(alpha = 0.7f)
private val MotifLight = Color.White.copy(alpha = 0.12f)
private val MotifDark = Color.Black.copy(alpha = 0.28f)
private val MotifLightBold = Color.White.copy(alpha = 0.2f)
private val MotifDarkBold = Color.Black.copy(alpha = 0.4f)

// ---------------------------------------------------------------------------
// 紋章の形
// ---------------------------------------------------------------------------

/**
 * 紋章1つぶんの形。
 *
 * [fill] は明るく塗る面、[shade] は半分の濃さで塗る面（奥の面・薄い地）、[line] は線で描く部分、
 * [cut] は塗った面の上に暗い色で入れる筋（葉脈・刃の溝など）。
 */
private class GlyphPaths(
    val fill: Path?,
    val shade: Path?,
    val line: Path?,
    val cut: Path?,
    lineWidth: Float
) {
    private val stroke = Stroke(lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    private val cutStroke = Stroke(lineWidth * 0.6f, cap = StrokeCap.Round)

    fun draw(scope: DrawScope, color: Color, dark: Color) = with(scope) {
        shade?.let { drawPath(it, color, alpha = 0.45f) }
        fill?.let { drawPath(it, color) }
        line?.let { drawPath(it, color, style = stroke) }
        cut?.let { drawPath(it, dark, alpha = 0.85f, style = cutStroke) }
    }
}

/**
 * 紋章の形を作る。中心 ([c]) から半径 [r] の円にだいたい収まる。
 *
 * 形は「中心を 0、半径を 1」とした座標で書いてある（右が +x、下が +y）。
 */
private fun buildGlyph(glyph: RaceGlyph, c: Offset, r: Float, lineWidth: Float): GlyphPaths {
    fun x(u: Float) = c.x + u * r
    fun y(v: Float) = c.y + v * r
    fun Path.m(u: Float, v: Float) = moveTo(x(u), y(v))
    fun Path.l(u: Float, v: Float) = lineTo(x(u), y(v))
    fun Path.q(u1: Float, v1: Float, u2: Float, v2: Float) = quadraticBezierTo(x(u1), y(v1), x(u2), y(v2))
    fun Path.cu(u1: Float, v1: Float, u2: Float, v2: Float, u3: Float, v3: Float) =
        cubicTo(x(u1), y(v1), x(u2), y(v2), x(u3), y(v3))
    fun Path.circle(u: Float, v: Float, radius: Float) =
        addOval(Rect(x(u) - radius * r, y(v) - radius * r, x(u) + radius * r, y(v) + radius * r))
    // 左右対称の形は、片側を書いて s = +1 / -1 で両側を作る。
    fun mirrored(build: Path.(s: Float) -> Unit): Path = Path().apply { build(1f); build(-1f) }

    var fill: Path? = null
    var shade: Path? = null
    var line: Path? = null
    var cut: Path? = null

    when (glyph) {
        RaceGlyph.SHIELD -> {
            val outline = Path().apply {
                m(-0.8f, -0.8f); l(0.8f, -0.8f); l(0.8f, 0.05f); l(0f, 1f); l(-0.8f, 0.05f); close()
            }
            shade = outline
            line = Path().apply {
                addPath(outline)
                m(0f, -0.5f); l(0f, 0.55f)
                m(-0.4f, -0.15f); l(0.4f, -0.15f)
            }
        }

        RaceGlyph.WING -> {
            // 広げた一対の翼。先のとがった膜の翼（竜・鳥）。
            fill = mirrored { s ->
                m(s * 0.07f, 0.32f)
                l(s * 0.11f, -0.12f)
                q(s * 0.22f, -0.66f, s * 0.54f, -0.84f)
                l(s * 1.04f, -0.62f)
                q(s * 0.68f, -0.38f, s * 0.88f, 0.02f)
                q(s * 0.52f, -0.02f, s * 0.58f, 0.46f)
                q(s * 0.28f, 0.08f, s * 0.07f, 0.32f)
                close()
            }.apply {
                // 胴。
                m(0f, -0.42f); l(0.1f, 0.1f); l(0f, 0.9f); l(-0.1f, 0.1f); close()
            }
        }

        RaceGlyph.SWORD -> {
            fill = Path().apply {
                // 刃
                m(0f, -1.04f); l(0.2f, -0.76f); l(0.2f, 0.28f); l(-0.2f, 0.28f); l(-0.2f, -0.76f); close()
                // 鍔
                m(-0.62f, 0.28f); l(0.62f, 0.28f); l(0.62f, 0.48f); l(-0.62f, 0.48f); close()
                // 柄と柄頭
                m(-0.11f, 0.48f); l(0.11f, 0.48f); l(0.11f, 0.8f); l(-0.11f, 0.8f); close()
                circle(0f, 0.9f, 0.17f)
            }
            cut = Path().apply { m(0f, -0.68f); l(0f, 0.16f) }
        }

        RaceGlyph.GEAR -> {
            fill = Path().apply {
                fillType = PathFillType.EvenOdd
                val teeth = 8
                for (i in 0 until teeth) {
                    val a = 2 * PI * i / teeth
                    fun p(da: Double, radius: Float, first: Boolean) {
                        val px = (radius * cos(a + da)).toFloat()
                        val py = (radius * sin(a + da)).toFloat()
                        if (first) m(px, py) else l(px, py)
                    }
                    p(-0.25, 0.74f, i == 0)
                    p(-0.15, 1.0f, false)
                    p(0.15, 1.0f, false)
                    p(0.25, 0.74f, false)
                }
                close()
                circle(0f, 0f, 0.34f)
            }
        }

        RaceGlyph.EYE -> {
            fill = Path().apply {
                fillType = PathFillType.EvenOdd
                m(-1.05f, 0f); q(0f, -1.1f, 1.05f, 0f); q(0f, 1.1f, -1.05f, 0f); close()
                circle(0f, 0f, 0.44f)
                circle(0f, 0f, 0.2f)
            }
        }

        RaceGlyph.CLAW -> {
            // 3本の爪あと。
            fill = Path().apply {
                for (k in -1..1) {
                    val dx = k * 0.56f
                    val len = if (k == 0) 1f else 0.82f
                    m(dx + 0.3f, -0.98f * len)
                    q(dx + 0.34f, 0f, dx - 0.3f, 0.98f * len)
                    q(dx - 0.14f, 0f, dx + 0.3f, -0.98f * len)
                    close()
                }
            }
        }

        RaceGlyph.LEAF -> {
            fill = Path().apply {
                m(-0.62f, 0.62f)
                cu(-1.02f, -0.25f, -0.2f, -1.02f, 0.88f, -0.9f)
                cu(1.0f, 0.15f, 0.25f, 1.0f, -0.62f, 0.62f)
                close()
            }
            line = Path().apply { m(-0.62f, 0.62f); l(-0.94f, 0.94f) }
            cut = Path().apply {
                m(-0.5f, 0.5f); l(0.5f, -0.56f)
                m(-0.16f, 0.14f); l(-0.2f, -0.36f)
                m(-0.16f, 0.14f); l(0.34f, 0.2f)
            }
        }

        RaceGlyph.FLAME -> {
            fill = Path().apply {
                fillType = PathFillType.EvenOdd
                m(0.05f, -1.02f)
                cu(0.2f, -0.55f, 0.82f, -0.25f, 0.74f, 0.35f)
                cu(0.68f, 0.8f, 0.3f, 1.0f, 0f, 1.0f)
                cu(-0.4f, 1.0f, -0.76f, 0.74f, -0.74f, 0.28f)
                cu(-0.72f, -0.05f, -0.5f, -0.22f, -0.44f, -0.52f)
                cu(-0.32f, -0.38f, -0.24f, -0.24f, -0.2f, -0.08f)
                cu(-0.05f, -0.35f, 0.1f, -0.65f, 0.05f, -1.02f)
                close()
                // 芯。
                m(0.02f, 0.2f)
                cu(0.34f, 0.46f, 0.3f, 0.86f, 0f, 0.86f)
                cu(-0.3f, 0.86f, -0.28f, 0.5f, 0.02f, 0.2f)
                close()
            }
        }

        RaceGlyph.CRYSTAL -> {
            // 左の面を明るく、右の面を暗くした結晶。
            fill = Path().apply {
                m(0f, -1.02f); l(-0.62f, -0.42f); l(-0.62f, 0.4f); l(0f, 1.02f); close()
            }
            shade = Path().apply {
                m(0f, -1.02f); l(0.62f, -0.42f); l(0.62f, 0.4f); l(0f, 1.02f); close()
            }
            cut = Path().apply {
                m(-0.62f, -0.42f); l(0f, -0.14f); l(0.62f, -0.42f)
            }
        }

        RaceGlyph.WAVE -> {
            line = Path().apply {
                for (k in -1..1) {
                    val v = k * 0.56f
                    m(-0.95f, v)
                    q(-0.71f, v - 0.42f, -0.475f, v)
                    q(-0.24f, v + 0.42f, 0f, v)
                    q(0.24f, v - 0.42f, 0.475f, v)
                    q(0.71f, v + 0.42f, 0.95f, v)
                }
            }
        }

        RaceGlyph.HALO -> {
            // 丸みのある羽の一対と、その上の輪。
            fill = mirrored { s ->
                m(s * 0.07f, 0.12f)
                cu(s * 0.25f, -0.5f, s * 0.82f, -0.52f, s * 1.04f, -0.2f)
                q(s * 0.96f, 0.02f, s * 0.76f, 0.1f)
                q(s * 0.82f, 0.28f, s * 0.58f, 0.36f)
                q(s * 0.6f, 0.54f, s * 0.36f, 0.58f)
                q(s * 0.2f, 0.74f, s * 0.07f, 0.6f)
                close()
            }
            line = Path().apply {
                addOval(Rect(x(-0.42f), y(-0.86f), x(0.42f), y(-0.54f)))
            }
        }

        RaceGlyph.HORN -> {
            fill = mirrored { s ->
                m(s * 0.1f, 0.86f)
                cu(s * 0.86f, 0.8f, s * 1.1f, -0.25f, s * 0.5f, -1.02f)
                cu(s * 0.62f, -0.4f, s * 0.5f, 0.16f, s * 0.08f, 0.4f)
                close()
            }
        }

        RaceGlyph.SKULL -> {
            fill = Path().apply {
                fillType = PathFillType.EvenOdd
                // 頭とあご。
                m(-0.36f, 0.92f); l(-0.36f, 0.46f); l(-0.51f, 0.42f)
                arcTo(Rect(x(-0.78f), y(-0.95f), x(0.78f), y(0.61f)), 130.8f, 278.4f, false)
                l(0.36f, 0.46f); l(0.36f, 0.92f); close()
                // 目と鼻。
                circle(-0.31f, -0.14f, 0.22f)
                circle(0.31f, -0.14f, 0.22f)
                m(0f, 0.16f); l(0.1f, 0.38f); l(-0.1f, 0.38f); close()
            }
            cut = Path().apply {
                m(-0.12f, 0.62f); l(-0.12f, 0.9f)
                m(0.12f, 0.62f); l(0.12f, 0.9f)
            }
        }

        RaceGlyph.BOLT -> {
            fill = Path().apply {
                m(0.3f, -1.02f); l(-0.6f, 0.12f); l(-0.06f, 0.12f); l(-0.32f, 1.02f)
                l(0.62f, -0.22f); l(0.08f, -0.22f); close()
            }
        }
    }
    return GlyphPaths(fill, shade, line, cut, lineWidth)
}

// ---------------------------------------------------------------------------
// 絵の上に載せる印
// ---------------------------------------------------------------------------

/**
 * 属性の印。絵の右上に置く小さな丸で、属性の名前の1文字目を載せる。
 *
 * 文字が読める大きさ（直径 10dp 以上）でだけ使うこと。イラスト（写真）の上でも読めるよう、地は暗く塗ってある。
 */
@Composable
internal fun AttributeBadge(attribute: String, diameter: Dp, modifier: Modifier = Modifier) {
    val tone = remember(attribute) { attributeTone(attribute) }
    val letter = remember(attribute) { attribute.substring(0, attribute.offsetByCodePoints(0, 1)) }
    // 印に出すのは頭の1文字だけ。読み上げには、属性の名前をそのまま伝える。
    RoundBadge(letter, tone.badgeFill, tone.badgeRing, diameter, modifier, spoken = spokenAttribute(attribute))
}

/** 属性の読み方。「闇」→「闇属性」。名前がもう「属性」で終わっていれば（自分で作った「闇属性」など）、そのまま。 */
internal fun spokenAttribute(name: String): String = if (name.endsWith("属性")) name else "${name}属性"

/** 丸い印。[fill] の地に [ring] の縁、中央に白い1文字。大きさは dp で決まり、文字の大きさの設定では変わらない。 */
@Composable
internal fun RoundBadge(
    letter: String,
    fill: Color,
    ring: Color,
    diameter: Dp,
    modifier: Modifier = Modifier,
    /** 読み上げ用の言い方。省くと、印の文字がそのまま読まれる。 */
    spoken: String? = null
) {
    val density = LocalDensity.current
    val base = LocalTextStyle.current
    val style = remember(diameter, density, base) {
        with(density) {
            base.copy(
                fontSize = (diameter * 0.62f).toSp(),
                lineHeight = (diameter * 0.74f).toSp(),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        }
    }
    Box(
        modifier
            .size(diameter)
            // 縁の線の形と地の色は大きさが決まったときに1度だけ作る（描くたびに作らない）。
            .drawWithCache {
                val edge = max(0.6.dp.toPx(), size.minDimension * 0.07f)
                val ground = fill.copy(alpha = 0.94f)
                val rim = Stroke(edge)
                val rimRadius = (size.minDimension - edge) / 2f
                onDrawBehind {
                    drawCircle(ground)
                    drawCircle(ring, radius = rimRadius, style = rim)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            letter,
            style = style,
            color = Glyph,
            maxLines = 1,
            softWrap = false,
            modifier = if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier
        )
    }
}

/**
 * トークンの印。絵の左上の角を三角に塗って「T」を載せる。
 *
 * [corner] は置く先（絵の枠）の左上の角の丸み。三角の角をそれに合わせて丸める
 * （切り抜きを重ねると札1枚ごとに描画の層が増えるので、形のほうを合わせる）。
 * 明るい写真の上でも三角の端が分かるよう、斜めの辺に暗い線を引く。
 */
@Composable
internal fun TokenMark(side: Dp, corner: Dp, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val base = LocalTextStyle.current
    val style = remember(side, density, base) {
        with(density) {
            base.copy(
                fontSize = (side * 0.46f).toSp(),
                lineHeight = (side * 0.5f).toSp(),
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center
            )
        }
    }
    Box(
        modifier
            .size(side)
            .drawWithCache {
                val round = min(corner.toPx(), size.minDimension / 2f)
                val triangle = Path().apply {
                    moveTo(0f, round)
                    quadraticBezierTo(0f, 0f, round, 0f)
                    lineTo(size.width, 0f)
                    lineTo(0f, size.height)
                    close()
                }
                val edge = max(0.5.dp.toPx(), size.minDimension * 0.05f)
                onDrawBehind {
                    drawPath(triangle, TokenFill)
                    drawLine(TokenEdge, Offset(size.width, 0f), Offset(0f, size.height), edge)
                }
            }
    ) {
        Text(
            "T",
            style = style,
            color = CardInk,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .align(Alignment.TopStart)
                .size(side * 0.62f)
                // 「T」の1文字では伝わらないので、読み上げには言葉で伝える。
                .semantics { contentDescription = "トークン" }
        )
    }
}

private val TokenFill = Color(0xFFE4DFF2)
private val TokenEdge = CardInk.copy(alpha = 0.7f)
