package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.*
import kotlin.math.min

// ===========================================================================
// デュエルの盤面の、カード枠まわりの部品
// ===========================================================================
//
// 枠に収まるカード（SlotCard）、盤面の1枠（FieldSlot）、1列（ZoneRow）、盤面の下地。
// DuelBoard.kt から、中身を変えずにここへ移した。
// 盤面の組み立て（プレイヤーの欄・手札・フェイズの帯）は DuelBoard.kt に残っている。

/**
 * 枠いっぱいに収まるカード1枚。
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
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val w = maxWidth
        val h = maxHeight
        val cardW = min(w.value, h.value * CARD_ASPECT)
        val cardH = cardW / CARD_ASPECT
        // 横にしたときに枠へ収まる倍率。
        val fit = min(1f, min(w.value / cardH, h.value / cardW))
        val scale = 1f + (fit - 1f) * sideways
        Box(
            Modifier
                .size(cardW.dp, cardH.dp)
                .graphicsLayer {
                    rotationZ = 90f * sideways
                    scaleX = scale
                    scaleY = scale
                }
                .then(if (decorate != null) Modifier.drawWithContent { drawContent(); decorate() } else Modifier)
        ) {
            if (faceUp) {
                CardFace(inst.card, Modifier.fillMaxSize(), atk = atk, def = def)
                // 自分の伏せカードは、中身が見えるよう裏面を薄く重ねる。
                if (inst.faceDown) {
                    CardBack(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.6f }
                    )
                }
            } else {
                CardBack(Modifier.fillMaxSize())
            }
        }
    }
}

/** 演出で使う、記録しておいた見た目のままのカード。 */
@Composable
fun SlotCard(inst: CardInstance, spot: Spot) =
    SlotCard(inst, spot.faceUp, if (spot.rotated) 1f else 0f, atk = spot.atk, def = spot.def)

// ---------------------------------------------------------------------------
// 盤面のカード枠
// ---------------------------------------------------------------------------

/**
 * 枠の強調。攻撃できる相手、使えるカード、選んでいるカード。
 * 使えるカードは数が多くなりがちなので、細く控えめに光らせる。
 */
enum class SlotMark(val color: Color, val pulse: Boolean, val width: Float, val low: Float) {
    TARGET(Danger, true, 5f, 0.35f),
    USABLE(Gold, true, 3f, 0.2f),
    CHOSEN(Gold, false, 5f, 1f)
}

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
    onLongClick: (CardInstance) -> Unit = onClick
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        EmptySlotFrame(kind)
        if (inst == null) return@Box

        val rotated = inst.card.kind == CardKind.MONSTER && inst.displayPosition.isDefense
        val sideways by animateFloatAsState(if (rotated) 1f else 0f, tween(380), label = "sideways")
        val hidden = fx.isHidden(inst)

        // 攻守が動いたら、上がれば緑・下がれば赤にひと光りさせる。
        val flash = remember(inst.uid) { Animatable(0f) }
        var lastAtk by remember(inst.uid) { mutableStateOf(atk) }
        var flashUp by remember(inst.uid) { mutableStateOf(true) }
        LaunchedEffect(atk) {
            val before = lastAtk
            lastAtk = atk
            if (before != null && atk != null && atk != before) {
                flashUp = atk > before
                flash.snapTo(1f)
                flash.animateTo(0f, tween(900))
            }
        }

        val pulse = if (mark?.pulse == true) {
            rememberInfiniteTransition(label = "mark").animateFloat(
                mark.low, if (mark == SlotMark.USABLE) 0.75f else 1f,
                infiniteRepeatable(tween(if (mark == SlotMark.USABLE) 1100 else 650), RepeatMode.Reverse),
                label = "pulse"
            )
        } else null

        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { fx.place(inst, it.windowRect(), faceUp, rotated, atk, def) }
                .graphicsLayer {
                    alpha = when {
                        hidden -> 0f
                        inst.hasAttacked -> 0.72f
                        else -> 1f
                    }
                }
                .tapOrHold(onClick = { onClick(inst) }, onLongClick = { onLongClick(inst) })
        ) {
            SlotCard(
                inst = inst,
                faceUp = faceUp,
                sideways = sideways,
                atk = atk,
                def = def,
                decorate = {
                    val f = flash.value
                    if (f > 0f) {
                        drawRoundRect(
                            (if (flashUp) Boost else Danger).copy(alpha = 0.45f * f),
                            cornerRadius = CornerRadius(8f, 8f)
                        )
                    }
                    if (mark != null) {
                        val a = pulse?.value ?: 1f
                        drawRoundRect(
                            mark.color.copy(alpha = a),
                            topLeft = Offset(-3f, -3f),
                            size = Size(size.width + 6f, size.height + 6f),
                            cornerRadius = CornerRadius(10f, 10f),
                            style = Stroke(width = mark.width)
                        )
                    }
                }
            )
            val counters = inst.counterCount(null)
            if (counters > 0) {
                Text(
                    counters.toString(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Accent)
                )
            }
        }
    }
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
            Color.White.copy(alpha = 0.035f),
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = CornerRadius(10f, 10f)
        )
        drawRoundRect(
            frame.copy(alpha = 0.28f),
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = CornerRadius(10f, 10f),
            style = Stroke(width = 1.5f)
        )
        drawEmblem(
            if (kind == SlotKind.MONSTER) CardKind.MONSTER else CardKind.SPELL,
            Offset(topLeft.x + cardW / 2, topLeft.y + cardH / 2),
            cardW * 0.2f,
            frame.copy(alpha = 0.22f)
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
    onLongClick: (CardInstance) -> Unit = onClick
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
                onLongClick = onLongClick
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 盤面の下地
// ---------------------------------------------------------------------------

/** 盤面の下地。相手側は赤み、自分側は紫がかった色にし、中央に光の線を引く。 */
fun DrawScope.drawDuelMat() {
    drawRect(
        Brush.verticalGradient(
            0f to Color(0xFF1E1020),
            0.48f to Color(0xFF15121F),
            0.52f to Color(0xFF12121F),
            1f to Color(0xFF141029)
        )
    )
    val mid = size.height / 2
    drawRect(
        Brush.horizontalGradient(listOf(Color.Transparent, Gold.copy(alpha = 0.22f), Color.Transparent)),
        topLeft = Offset(0f, mid - 1f),
        size = Size(size.width, 2f)
    )
    // うっすらした円の紋様。
    drawCircle(Accent.copy(alpha = 0.05f), size.minDimension * 0.42f, Offset(size.width / 2, mid), style = Stroke(2f))
    drawCircle(Accent.copy(alpha = 0.035f), size.minDimension * 0.3f, Offset(size.width / 2, mid), style = Stroke(1.5f))
}
