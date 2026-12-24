package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.StatusKind
import com.cardforge.game.StatusLine
import com.cardforge.game.hiddenLabel
import com.cardforge.game.locationOf
import com.cardforge.model.CardKind
import com.cardforge.model.ZoneType
import com.cardforge.ui.theme.*
import kotlin.math.abs
import kotlin.math.min

// ===========================================================================
// デュエルの盤面の、カード枠まわりの部品
// ===========================================================================
//
// 盤面のカード1枚（BoardCard）、盤面の1枠（FieldSlot）、1列（ZoneRow）、盤面の下地。
// 盤面の組み立て（プレイヤーの欄・手札・フェイズの帯）は DuelBoard.kt にある。
//
// 盤面のカードは、カードの絵の上に、回さずに読める札を重ねる：
//   ・攻守（いまの表示形式で使う方を大きく。上がっていれば緑、下がっていれば赤）
//   ・自分の伏せカードの「伏せ」
//   ・カウンターの数
//   ・いま効いているものの印（耐性・攻撃できない・そのほかの効果）

/**
 * 盤面のカードに付ける、いま効いているものの印。中身は [GameEngine.statusOf] の文（そのまま読み上げに使う）。
 * 攻撃力・守備力の増減は、攻守の数字の色で分かるので、印にはしない。
 */
@Immutable
data class SlotStatus(
    /** 耐性（「戦闘では破壊されない」など）。 */
    val protections: List<String> = emptyList(),
    /** 攻撃できない、という文。封じられていなければ null。 */
    val attackLock: String? = null,
    /** そのほかに効いているもの（制限・許可・行き先の差し替え・与えられた効果）。 */
    val others: List<String> = emptyList()
) {
    val isEmpty: Boolean get() = protections.isEmpty() && attackLock == null && others.isEmpty()
}

/** [lines]（[GameEngine.statusOf] の結果）を、枠に出す印にまとめる。印にするものが無ければ null。 */
fun slotStatusOf(lines: List<StatusLine>): SlotStatus? {
    if (lines.isEmpty()) return null
    val status = SlotStatus(
        protections = lines.filter { it.kind == StatusKind.PROTECTION }.map { it.text },
        attackLock = lines.firstOrNull { it.kind == StatusKind.ATTACK_LOCK }?.text,
        others = lines.filter {
            it.kind == StatusKind.RESTRICTION || it.kind == StatusKind.PERMISSION ||
                it.kind == StatusKind.REPLACEMENT || it.kind == StatusKind.GRANTED_EFFECT
        }.map { it.text }
    )
    return status.takeUnless { it.isEmpty }
}

/**
 * 場のカードすべての、いま効いているものの印（カードの uid → 印）。
 * [viewer] に見えないカードについては、エンジンが、中身を知らなければ分からないものを出さない（決定14）。
 * 盤面を描き直すたびではなく、盤面が変わったときに1度だけ呼ぶこと。
 */
fun boardStatus(engine: GameEngine, state: GameState, viewer: Int): Map<String, SlotStatus> {
    val seen = state.players.getOrNull(viewer)
    val out = HashMap<String, SlotStatus>()
    for (player in state.players) {
        for (card in player.monsterZones + player.spellTrapZones) {
            if (card == null) continue
            slotStatusOf(engine.statusOf(card, seen))?.let { out[card.uid] = it }
        }
    }
    return out
}

/**
 * 枠いっぱいに収まるカード1枚。盤面の枠と、演出の写しの両方がこれで描く。
 *
 * [sideways] が 1 に近いほど横向き（守備表示）になり、枠に収まるよう縮む。
 * 途中の値を渡せば、表示形式を変えたときに回って見える。
 */
@Composable
fun SlotCard(
    inst: CardInstance,
    faceUp: Boolean,
    sideways: Float,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null,
    decorate: (DrawScope.() -> Unit)? = null
) = BoardCard(
    inst = inst,
    faceUp = faceUp,
    set = inst.faceDown,
    rotated = sideways > 0.5f,
    sideways = { sideways },
    modifier = modifier,
    atk = atk,
    def = def,
    decorate = decorate
)

/** 演出で使う、記録しておいた見た目のままのカード。 */
@Composable
fun SlotCard(inst: CardInstance, spot: Spot, modifier: Modifier = Modifier) =
    BoardCard(
        inst = inst,
        faceUp = spot.faceUp,
        set = spot.set,
        rotated = spot.rotated,
        sideways = if (spot.rotated) Sideways else Upright,
        modifier = modifier,
        atk = spot.atk,
        def = spot.def
    )

private val Sideways: () -> Float = { 1f }
private val Upright: () -> Float = { 0f }

/**
 * 盤面のカード1枚：カードの絵と、その上に回さずに重ねる札（攻守・伏せ・カウンター・効いているものの印）。
 *
 * - [faceUp] が偽なら裏面だけを描く（中身には触れない）。
 * - [set] は裏向きに置かれているか。持ち主には表が見えるので（[faceUp]）、暗くして「伏せ」の札を付ける。
 * - [rotated] は横向き（守備表示）か。[sideways] はその途中の値（0〜1）で、描画の段階で読む
 *   （回っている間、組み立て直さない）。
 * - 攻守の札は、表のモンスターにだけ出す。[statBump] は数字が動いたときの弾み（0〜1、描画の段階で読む）。
 */
@Composable
internal fun BoardCard(
    inst: CardInstance,
    faceUp: Boolean,
    set: Boolean,
    rotated: Boolean,
    sideways: () -> Float,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null,
    status: SlotStatus? = null,
    counters: Int = 0,
    counterBump: (() -> Float)? = null,
    statBump: (() -> Float)? = null,
    /** 攻守の動いた量（0 なら出さない）と、その浮かび具合（0 = 出たところ 〜 1 = 消えた。描画の段階で読む）。 */
    atkDelta: Int = 0,
    defDelta: Int = 0,
    deltaProgress: (() -> Float)? = null,
    /** 枠の強調（使える・選んだ・攻撃の相手）の縁取りと、その濃さ（脈打つときに、描画の段階で読む）。 */
    ring: SlotMark? = null,
    ringAlpha: (() -> Float)? = null,
    /** 押された知らせ。渡すと、押した跡をカードの形で描く。 */
    press: InteractionSource? = null,
    decorate: (DrawScope.() -> Unit)? = null
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val w = maxWidth
        val h = maxHeight
        val cardW = min(w.value, h.value * CARD_ASPECT)
        val cardH = cardW / CARD_ASPECT
        // 横にしたときに枠へ収まる倍率。
        val fit = min(1f, min(w.value / cardH, h.value / cardW))
        Box(
            Modifier
                .size(cardW.dp, cardH.dp)
                .graphicsLayer {
                    val s = sideways()
                    rotationZ = 90f * s
                    val scale = 1f + (fit - 1f) * s
                    scaleX = scale
                    scaleY = scale
                }
                .then(if (decorate != null) Modifier.drawWithContent { drawContent(); decorate() } else Modifier)
        ) {
            if (faceUp) {
                // 攻守は札に出すので、カードの中には載せない（絵が広くなる）。
                CardFace(inst.card, Modifier.fillMaxSize(), atk = atk, def = def, showStats = false)
                // 自分の伏せカード：中身が読めるよう、表を暗くして、裏面の色（紫と金）で縁取る。
                if (set) {
                    Canvas(Modifier.fillMaxSize()) {
                        val corner = CornerRadius(5.dp.toPx())
                        drawRoundRect(Ink0, cornerRadius = corner, alpha = 0.46f)
                        drawRoundRect(Accent, cornerRadius = corner, style = strokeOf(2.dp.toPx()), alpha = 0.9f)
                    }
                }
            } else {
                CardBack(Modifier.fillMaxSize())
            }
            if (press != null) PressedCard(press)
        }

        // 枠の強調の縁取り。カードとは別の層に描いて、脈打つときは濃さだけを変える
        // （カードと同じ層に描くと、脈打つたびに、使えるカードすべての絵を毎コマ描き直すことになる）。
        if (ring != null) {
            Box(
                Modifier
                    .size(cardW.dp, cardH.dp)
                    .graphicsLayer {
                        val s = sideways()
                        rotationZ = 90f * s
                        val scale = 1f + (fit - 1f) * s
                        scaleX = scale
                        scaleY = scale
                        alpha = ringAlpha?.invoke() ?: 1f
                    }
                    .drawBehind {
                        val out = at2x(3f)
                        drawRoundRect(
                            ring.color,
                            topLeft = Offset(-out, -out),
                            size = Size(size.width + out * 2f, size.height + out * 2f),
                            cornerRadius = CornerRadius(at2x(10f)),
                            style = strokeOf(at2x(ring.width))
                        )
                    }
            )
        }

        // 札と印は回さない。カードが実際に占める四角（横向きなら横長）に合わせて置く。
        val visW = if (rotated) cardH * fit else cardW
        val visH = if (rotated) cardW * fit else cardH
        // 文字の大きさは枠の幅で決める（カードの絵と同じ考え。端末の文字サイズの設定で、隣の枠へはみ出さない）。
        val unit = (w.value / 72f).coerceIn(0.8f, 1.25f)
        Box(Modifier.size(visW.dp, visH.dp)) {
            val monster = faceUp && inst.card.kind == CardKind.MONSTER
            if (monster && atk != null && def != null) {
                StatBadge(
                    atk = atk,
                    def = def,
                    baseAtk = inst.card.atk,
                    baseDef = inst.card.def,
                    defense = rotated,
                    muted = set,
                    unit = unit,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .wrapContentWidth(unbounded = true)
                        .then(
                            if (statBump != null) Modifier.graphicsLayer {
                                val s = 1f + 0.22f * statBump()
                                scaleX = s
                                scaleY = s
                            } else Modifier
                        )
                )
            }
            // 攻守の動いた量。攻撃力の分は札の左（攻撃力の数字の上）、守備力の分は右に、札の上から浮かせて消す。
            if (monster && deltaProgress != null && (atkDelta != 0 || defDelta != 0)) {
                if (atkDelta != 0) StatDelta(atkDelta, unit, deltaProgress, Modifier.align(Alignment.BottomStart))
                if (defDelta != 0) StatDelta(defDelta, unit, deltaProgress, Modifier.align(Alignment.BottomEnd))
            }
            if (faceUp && set) {
                BoardTag("伏せ", AccentBright, unit, Modifier.align(Alignment.Center))
            }
            if (counters > 0) {
                CounterChip(
                    counters, unit,
                    Modifier
                        .align(Alignment.TopEnd)
                        // 絵の右上の属性の印の下に置く。
                        .offset(x = (4 * unit).dp, y = (visH * 0.36f).dp)
                        .then(
                            if (counterBump != null) Modifier.graphicsLayer {
                                val s = 1f + 0.45f * counterBump()
                                scaleX = s
                                scaleY = s
                            } else Modifier
                        )
                )
            }
            if (status != null) {
                StatusMarks(
                    status,
                    // 低い枠では2つまで。入りきらない分は、最後の印を「ほかにもある」に替える。
                    max = if (visH < 80f) 2 else 3,
                    unit = unit,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = (-4 * unit).dp, y = (visH * 0.2f).dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// カードの上の札
// ---------------------------------------------------------------------------

/** 枠の幅から決めた文字の大きさ（dp をそのまま sp にする。端末の文字サイズの設定には左右されない）。 */
@Composable
private fun boardText(sizeDp: Float, weight: FontWeight, color: Color): TextStyle {
    val density = LocalDensity.current
    return remember(sizeDp, weight, color, density) {
        with(density) {
            DuelType.BoardCount.copy(
                fontSize = sizeDp.dp.toSp(),
                lineHeight = (sizeDp * 1.15f).dp.toSp(),
                fontWeight = weight,
                color = color,
                shadow = Shadow(Color.Black, Offset(0f, 1f), 2f)
            )
        }
    }
}

/** 素の値と比べた色。上がっていれば緑、下がっていれば赤。 */
private fun statColor(current: Int, base: Int, muted: Boolean): Color = when {
    current > base -> Boost
    current < base -> DangerText
    muted -> OnSurfaceVariant
    else -> OnSurface
}

/**
 * 攻守の札。いまの表示形式で使う方（攻撃表示なら攻撃力、守備表示なら守備力）を大きく出す。
 * 並びはカードと同じ「攻撃力／守備力」。
 */
@Composable
private fun StatBadge(
    atk: Int,
    def: Int,
    baseAtk: Int,
    baseDef: Int,
    defense: Boolean,
    muted: Boolean,
    unit: Float,
    modifier: Modifier = Modifier
) {
    // 桁が多いときは、枠からはみ出さないよう小さくする。
    val digits = atk.toString().length + def.toString().length
    val shrink = when {
        digits <= 8 -> 1f
        digits <= 10 -> 0.86f
        else -> 0.72f
    }
    val big = 12.5f * unit * shrink
    val small = 9f * unit * shrink
    val shape = RoundedCornerShape((4 * unit).dp)
    Row(
        modifier
            .background(Ink0.copy(alpha = 0.86f), shape)
            .border(Dimens.hairline, Color.White.copy(alpha = 0.16f), shape)
            .padding(horizontal = (3.5f * unit).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            atk.toString(),
            style = boardText(if (defense) small else big, if (defense) FontWeight.Medium else FontWeight.Black, statColor(atk, baseAtk, muted || defense)),
            maxLines = 1,
            softWrap = false
        )
        Text(
            "/",
            style = boardText(small, FontWeight.Medium, OnSurfaceMuted),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = (1.5f * unit).dp)
        )
        Text(
            def.toString(),
            style = boardText(if (defense) big else small, if (defense) FontWeight.Black else FontWeight.Medium, statColor(def, baseDef, muted || !defense)),
            maxLines = 1,
            softWrap = false
        )
    }
}

/** カードの上の短い札（「伏せ」）。 */
@Composable
private fun BoardTag(text: String, color: Color, unit: Float, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape((4 * unit).dp)
    Text(
        text,
        style = boardText(10f * unit, FontWeight.Bold, color),
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .background(Ink0.copy(alpha = 0.82f), shape)
            .border(Dimens.hairline, color.copy(alpha = 0.7f), shape)
            .padding(horizontal = (5 * unit).dp, vertical = (1 * unit).dp)
    )
}

/** カウンターの数。カードの右の縁に、半分はみ出して置く。 */
@Composable
private fun CounterChip(count: Int, unit: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size((18 * unit).dp)
            .background(Accent, CircleShape)
            .border(Dimens.hairline, Ink0, CircleShape)
            .semantics { stateDescription = "カウンター $count" },
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = boardText((if (count > 9) 8.5f else 10.5f) * unit, FontWeight.Black, OnAccent).copy(shadow = null),
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 印の種類。 */
private enum class MarkGlyph { SHIELD, NO_ATTACK, EFFECT, MORE }

/**
 * いま効いているものの印を、カードの左の縁に縦に並べる。
 * 盾＝耐性がある、斜線の入った剣＝攻撃できない、金のひし形＝そのほかの効果が掛かっている。
 * 中身（文）は、カードを押して開く欄の「適用中」で読める。
 */
@Composable
private fun StatusMarks(status: SlotStatus, max: Int, unit: Float, modifier: Modifier = Modifier) {
    val glyphs = remember(status, max) {
        val all = buildList {
            if (status.attackLock != null) add(MarkGlyph.NO_ATTACK)
            if (status.protections.isNotEmpty()) add(MarkGlyph.SHIELD)
            if (status.others.isNotEmpty()) add(MarkGlyph.EFFECT)
        }
        if (all.size > max) all.take(max - 1) + MarkGlyph.MORE else all
    }
    val spoken = remember(status) {
        (listOfNotNull(status.attackLock) + status.protections + status.others).joinToString("、")
    }
    Column(
        modifier.semantics { stateDescription = spoken },
        verticalArrangement = Arrangement.spacedBy((2 * unit).dp)
    ) {
        glyphs.forEach { glyph ->
            val tint = when (glyph) {
                MarkGlyph.SHIELD -> AccentBright
                MarkGlyph.NO_ATTACK -> DangerText
                MarkGlyph.EFFECT, MarkGlyph.MORE -> GoldBright
            }
            Canvas(Modifier.size((15 * unit).dp)) {
                val r = size.minDimension / 2f
                drawCircle(Ink0, r, alpha = 0.9f)
                drawCircle(tint, r - 0.5.dp.toPx(), style = strokeOf(1.dp.toPx()), alpha = 0.85f)
                drawMarkGlyph(glyph, tint)
            }
        }
    }
}

/** 印の絵。丸の中に収まる大きさで描く。 */
private fun DrawScope.drawMarkGlyph(glyph: MarkGlyph, tint: Color) {
    val c = center
    val r = size.minDimension / 2f
    when (glyph) {
        MarkGlyph.SHIELD -> {
            val path = Path().apply {
                moveTo(c.x, c.y - r * 0.58f)
                lineTo(c.x + r * 0.5f, c.y - r * 0.36f)
                lineTo(c.x + r * 0.5f, c.y + r * 0.02f)
                quadraticTo(c.x + r * 0.42f, c.y + r * 0.44f, c.x, c.y + r * 0.64f)
                quadraticTo(c.x - r * 0.42f, c.y + r * 0.44f, c.x - r * 0.5f, c.y + r * 0.02f)
                lineTo(c.x - r * 0.5f, c.y - r * 0.36f)
                close()
            }
            drawPath(path, tint)
        }

        MarkGlyph.NO_ATTACK -> {
            // 剣（斜めの刃と鍔）に、打ち消しの斜線。
            val blade = r * 0.2f
            drawLine(OnSurface, Offset(c.x - r * 0.42f, c.y + r * 0.42f), Offset(c.x + r * 0.46f, c.y - r * 0.46f), blade, StrokeCap.Round)
            drawLine(OnSurface, Offset(c.x - r * 0.5f, c.y + r * 0.02f), Offset(c.x - r * 0.02f, c.y + r * 0.5f), blade, StrokeCap.Round)
            drawLine(tint, Offset(c.x - r * 0.52f, c.y - r * 0.52f), Offset(c.x + r * 0.52f, c.y + r * 0.52f), r * 0.26f, StrokeCap.Round)
        }

        MarkGlyph.EFFECT -> {
            val path = Path().apply {
                moveTo(c.x, c.y - r * 0.6f)
                lineTo(c.x + r * 0.46f, c.y)
                lineTo(c.x, c.y + r * 0.6f)
                lineTo(c.x - r * 0.46f, c.y)
                close()
            }
            drawPath(path, tint)
        }

        MarkGlyph.MORE -> {
            for (i in -1..1) drawCircle(tint, r * 0.13f, Offset(c.x + i * r * 0.36f, c.y))
        }
    }
}

// ---------------------------------------------------------------------------
// 盤面のカード枠
// ---------------------------------------------------------------------------

/**
 * 枠の強調。攻撃できる相手、使えるカード、選んでいるカード。
 * 使えるカードは数が多くなりがちなので、細く控えめに光らせる。
 * [width] は線の太さ（密度 2 の画面での px。描くときに [at2x] で画面の細かさに合わせる）。
 */
enum class SlotMark(val color: Color, val pulse: Boolean, val width: Float, val low: Float) {
    TARGET(Danger, true, 5f, 0.35f),
    USABLE(Gold, true, 3f, 0.2f),
    CHOSEN(Gold, false, 5f, 1f)
}

/**
 * 場のカードが、どの枠にあるか（「モンスター 4列目」「魔法・罠 2列目」。画面の左から数える）。場に無ければ null。
 * 枠は盤面を見れば分かることで、カードの中身は読まない。
 */
internal fun GameState.slotPlace(card: CardInstance): String? {
    val loc = locationOf(card) ?: return null
    return when (loc.zone) {
        ZoneType.MONSTER_ZONE -> "モンスター ${loc.index + 1}列目"
        ZoneType.SPELL_TRAP_ZONE -> "魔法・罠 ${loc.index + 1}列目"
        else -> null
    }
}

/**
 * 裏面で描くカードの、読み上げ用の呼び名：「CPUの裏側のカード　モンスター 4列目」。
 * だれの、どの枠のカードか、という、2人とも知っていることだけで作る（決定14。名前も種類も入れない）。
 * 候補のカードの一覧（問い合わせの欄）が、見えない候補に出している言い方と同じ。
 */
internal fun GameState.hiddenSlotName(card: CardInstance): String =
    listOfNotNull(hiddenLabel(card), slotPlace(card)).joinToString("　")

/**
 * 盤面の1枠。[hiddenName] は、カードを裏面で描いているときの読み上げ用の呼び名（[GameState.hiddenSlotName]）。
 * 裏面の絵には文字が無いので、これを渡さないと、画面の読み上げでは「名前の無い、押せる何か」になる
 * （レビュー RY-7。表のカードは、カードの絵が名前を読み上げる）。
 */
@Composable
fun FieldSlot(
    inst: CardInstance?,
    kind: SlotKind,
    faceUp: Boolean,
    fx: DuelFx,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null,
    mark: SlotMark? = null,
    onClick: (CardInstance) -> Unit = {},
    onLongClick: (CardInstance) -> Unit = onClick,
    status: SlotStatus? = null,
    hiddenName: ((CardInstance) -> String)? = null
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        EmptySlotFrame(kind)
        if (inst == null) return@Box

        val rotated = inst.card.kind == CardKind.MONSTER && inst.displayPosition.isDefense
        // 表になった（その場で裏になった）カードは、その演出の番が来るまで、前の見た目のまま見せる。
        // 攻撃されて表になるモンスターが、攻撃が届く前にぱっと表になる、ということが無い。
        val before = fx.heldLook(inst)
        val shownFaceUp = before?.faceUp ?: faceUp
        val shownRotated = before?.rotated ?: rotated
        val shownSet = before?.set ?: inst.faceDown
        val sideways = animateFloatAsState(if (shownRotated) 1f else 0f, tween(Motion.Slowest), label = "sideways")

        // 攻守が動いたら、動いた量を数字の上に浮かせる（上がれば緑の▲、下がれば赤の▼）。
        // 見ている人に見えていないカードでは出さない（裏側のカードに効果が当たっていることが分かってしまう）。
        val float = remember(inst.uid) { Animatable(1f) }
        var lastAtk by remember(inst.uid) { mutableStateOf(atk) }
        var lastDef by remember(inst.uid) { mutableStateOf(def) }
        var atkDelta by remember(inst.uid) { mutableIntStateOf(0) }
        var defDelta by remember(inst.uid) { mutableIntStateOf(0) }
        LaunchedEffect(atk, def) {
            val a = lastAtk
            val d = lastDef
            lastAtk = atk
            lastDef = def
            val da = if (a != null && atk != null) atk - a else 0
            val dd = if (d != null && def != null) def - d else 0
            if ((da != 0 || dd != 0) && shownFaceUp) {
                atkDelta = da
                defDelta = dd
                float.snapTo(0f)
                fx.animate(float, 1f, STAT_FLOAT_MS)
            }
        }

        // カウンターが増減したら、丸を弾ませる。
        val counters = inst.counterCount(null)
        val counterBump = remember(inst.uid) { Animatable(0f) }
        var lastCounters by remember(inst.uid) { mutableIntStateOf(counters) }
        LaunchedEffect(counters) {
            if (counters != lastCounters) {
                lastCounters = counters
                counterBump.snapTo(1f)
                fx.animate(counterBump, 0f, 420)
            }
        }

        val pulse = if (mark?.pulse == true) {
            rememberInfiniteTransition(label = "mark").animateFloat(
                mark.low, if (mark == SlotMark.USABLE) 0.75f else 1f,
                infiniteRepeatable(tween(if (mark == SlotMark.USABLE) 1100 else 650), RepeatMode.Reverse),
                label = "pulse"
            )
        } else null

        val press = remember { MutableInteractionSource() }
        Box(
            Modifier
                .fillMaxSize()
                // 記録するのは、いまの本当の見た目（演出が「あと」の見た目として使う）。
                .onGloballyPositioned { fx.place(inst, it.windowRect(), faceUp, rotated, atk, def, inst.faceDown) }
                .graphicsLayer {
                    // 攻撃が当たった瞬間は、押し戻される。
                    val push = fx.recoilOf(inst)
                    translationX = push.x
                    translationY = push.y
                    alpha = when {
                        fx.isHidden(inst) -> 0f
                        inst.hasAttacked -> 0.72f
                        else -> 1f
                    }
                }
                // 攻撃が当たって破壊されると決まったカードは、砕ける演出が始まるまで、ひびの入った見た目にする。
                .wounded(fx, inst) { shownRotated }
                // 裏面で描いている間は、だれの・どの枠のカードかを読み上げる（呼び名は、読み上げるときに作る）。
                .then(
                    if (!shownFaceUp && hiddenName != null) Modifier.semantics { contentDescription = hiddenName(inst) }
                    else Modifier
                )
                .cardTap(
                    press,
                    onClick = { onClick(inst) },
                    onLongClick = { onLongClick(inst) },
                    // 裏面のカードは、長押ししても中身は開かない（「詳細を表示」とは読み上げない）。
                    onLongClickLabel = if (shownFaceUp) "詳細を表示" else null
                )
        ) {
            BoardCard(
                inst = inst,
                faceUp = shownFaceUp,
                set = shownSet,
                rotated = shownRotated,
                sideways = { sideways.value },
                atk = atk,
                def = def,
                status = status,
                counters = counters,
                counterBump = { counterBump.value },
                statBump = { 1f - float.value },
                atkDelta = if (shownFaceUp) atkDelta else 0,
                defDelta = if (shownFaceUp) defDelta else 0,
                deltaProgress = { float.value },
                ring = mark,
                ringAlpha = if (pulse != null) ({ pulse.value }) else null,
                press = press
            )
        }
    }
}

/**
 * カードを押す・長押しする。共通の [tapOrHold] と同じだが、押した跡は描かない（[PressedCard] がカードの形で描く）。
 * 押せる範囲は置き場いっぱいで、カードより広い。そのまま波紋を出すと、カードのまわりに灰色の四角が出た。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.cardTap(
    source: MutableInteractionSource,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onLongClickLabel: String? = "詳細を表示"
): Modifier {
    val feedback = LocalFeedback.current
    return combinedClickable(
        interactionSource = source,
        indication = null,
        onClickLabel = "選択",
        onLongClickLabel = onLongClickLabel,
        onLongClick = {
            feedback.haptic(Haptic.HEAVY)
            onLongClick()
        },
        onClick = onClick
    )
}

/** 押した跡を、カードの形に切って描く層。カードの絵の上に重ねる。 */
@Composable
internal fun BoxScope.PressedCard(source: InteractionSource) {
    Box(
        Modifier
            .matchParentSize()
            .clip(FaceShape)
            .indication(source, LocalIndication.current)
    )
}

/** 攻守の動いた量を浮かせる長さ（標準の速さ）。 */
private const val STAT_FLOAT_MS = 950

/**
 * 攻守の動いた量（「▲800」「▼500」）。攻守の札のすぐ上から浮かせて消す。
 * [progress] は 0（出たところ）〜1（消えた）。描画の段階で読む。
 */
@Composable
private fun StatDelta(delta: Int, unit: Float, progress: () -> Float, modifier: Modifier = Modifier) {
    val up = delta > 0
    val shape = RoundedCornerShape((4 * unit).dp)
    Text(
        (if (up) "▲" else "▼") + abs(delta),
        style = boardText(12.5f * unit, FontWeight.Black, if (up) Boost else DangerText),
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .wrapContentWidth(unbounded = true)
            .graphicsLayer {
                val t = progress()
                alpha = if (t >= 1f) 0f else envelope(t, 0.1f, 0.72f)
                // 攻守の札（高さ 15 ほど）の上から、少し昇る。
                translationY = -((17 * unit).dp.toPx() + (12 * unit).dp.toPx() * easeOut(t))
                val s = if (t < 0.15f) 0.6f + 0.6f * easeOut(t / 0.15f) else 1.2f - 0.2f * seg(t, 0.15f, 0.35f)
                scaleX = s
                scaleY = s
            }
            .background(Ink0.copy(alpha = 0.9f), shape)
            .padding(horizontal = (3 * unit).dp)
    )
}

/** 空いている枠。種類ごとの紋章をうっすら描く。 */
@Composable
private fun EmptySlotFrame(kind: SlotKind) {
    Canvas(Modifier.fillMaxSize()) {
        val cardW = min(size.width, size.height * CARD_ASPECT)
        val cardH = cardW / CARD_ASPECT
        val topLeft = Offset((size.width - cardW) / 2, (size.height - cardH) / 2)
        val frame = if (kind == SlotKind.MONSTER) MonsterColor else SpellColor
        drawRoundRect(
            Color.White,
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = CornerRadius(at2x(10f)),
            alpha = 0.03f
        )
        // 序盤は空き枠ばかりが目に入るので、線と紋章は控えめにする。
        drawRoundRect(
            frame,
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = CornerRadius(at2x(10f)),
            style = strokeOf(at2x(1.5f)),
            alpha = 0.2f
        )
        drawEmblem(
            if (kind == SlotKind.MONSTER) CardKind.MONSTER else CardKind.SPELL,
            Offset(topLeft.x + cardW / 2, topLeft.y + cardH / 2),
            cardW * 0.2f,
            frame.copy(alpha = 0.15f)
        )
    }
}

/** モンスターゾーンか魔法・罠ゾーンの1列。 */
@Composable
fun ZoneRow(
    zones: List<CardInstance?>,
    kind: SlotKind,
    fx: DuelFx,
    isRevealed: (CardInstance) -> Boolean,
    modifier: Modifier = Modifier,
    engine: GameEngine? = null,
    markOf: (CardInstance) -> SlotMark? = { null },
    onClick: (CardInstance) -> Unit,
    onLongClick: (CardInstance) -> Unit = onClick,
    /** そのカードにいま効いているものの印。[boardStatus] の結果から引いて渡す。 */
    statusOf: (CardInstance) -> SlotStatus? = { null },
    /** 裏面で描くカードの、読み上げ用の呼び名（[GameState.hiddenSlotName]）。 */
    hiddenName: ((CardInstance) -> String)? = null
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        zones.forEach { card ->
            FieldSlot(
                inst = card,
                kind = kind,
                faceUp = card?.let(isRevealed) ?: false,
                fx = fx,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                atk = card?.let { engine?.atkOf(it) },
                def = card?.let { engine?.defOf(it) },
                mark = card?.let(markOf),
                onClick = onClick,
                onLongClick = onLongClick,
                status = card?.let(statusOf),
                hiddenName = hiddenName
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 盤面の下地
// ---------------------------------------------------------------------------

private val MatBrush = Brush.verticalGradient(
    0f to Color(0xFF1E1020),
    0.48f to Color(0xFF15121F),
    0.52f to Color(0xFF12121F),
    1f to Color(0xFF141029)
)
private val MatLine = Brush.horizontalGradient(listOf(Color.Transparent, Gold.copy(alpha = 0.22f), Color.Transparent))

/** 盤面の下地。相手側は赤み、自分側は紫がかった色にし、中央に光の線を引く。 */
fun DrawScope.drawDuelMat() {
    drawRect(MatBrush)
    val mid = size.height / 2
    drawRect(MatLine, topLeft = Offset(0f, mid - at2x(1f)), size = Size(size.width, at2x(2f)))
    // うっすらした円の紋様。
    drawCircle(Accent, size.minDimension * 0.42f, Offset(size.width / 2, mid), style = strokeOf(at2x(2f)), alpha = 0.07f)
    drawCircle(Accent, size.minDimension * 0.3f, Offset(size.width / 2, mid), style = strokeOf(at2x(1.5f)), alpha = 0.045f)
}
