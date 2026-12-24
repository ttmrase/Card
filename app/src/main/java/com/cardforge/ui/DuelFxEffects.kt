package com.cardforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.game.BattleOutcome
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.game.GameState
import com.cardforge.game.NegatedAction
import com.cardforge.model.CardKind
import com.cardforge.model.ZoneType
import com.cardforge.ui.theme.*
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ===========================================================================
// デュエルの演出：絵
//
// どの演出も、進み具合（[FxPlay.progress]）を描画の段階（Canvas と graphicsLayer の中）でだけ読む。
// 再生中に組み立て直すことは無く、描くたびに物を作ることもしない（筆や形は、始めに1度だけ作る）。
//
// 色の意味：金＝自分・手番、赤＝攻撃・ダメージ・破壊、緑＝回復・上昇・手札に加える、
// 紫＝対象・除外・セット、カードの種類の色＝そのカード自身（召喚・発動）、灰＝無効・墓地。
// ===========================================================================

/**
 * 盤面の上に重ねる演出の層。盤面と同じ大きさで置く。
 *
 * - [viewer] は画面を見ている人。その人が知ってはいけないカードは、演出でも裏だけを描く（決定14）。
 *   null なら、どちらのプレイヤーにも見せてよいカードだけを表で描く。
 * - [hotseat] は2人で1台の対戦か。ターンの帯を、どちらの番でも金色にする（どちらも「自分たち」の番）。
 */
@Composable
fun DuelFxLayer(
    fx: DuelFx,
    state: GameState,
    bottomIndex: Int,
    modifier: Modifier = Modifier,
    viewer: Int? = bottomIndex,
    hotseat: Boolean = false
) {
    // 遊び方に覆われている間は、問い合わせを出さない（[DuelFx.settled]）。
    val covered = LocalScreenCovered.current
    SideEffect {
        fx.covered = covered
        fx.viewer = viewer
    }
    Box(
        modifier
            .fillMaxSize()
            // 破片や斬撃が、盤面の外（上の帯）へはみ出さないようにする。
            .clipToBounds()
            .onGloballyPositioned {
                fx.origin = it.positionInWindow()
                fx.layerWidth = it.size.width.toFloat()
            }
            // 大きなダメージで盤面が揺れるときは、演出も一緒に揺らす（残像だけが止まって見えないように）。
            .graphicsLayer {
                val shake = fx.boardShake() * density * 0.5f
                translationX = shake
                translationY = shake * 0.4f
            }
    ) {
        // まだ演出の番が来ていない、場を離れたカードの残像。
        fx.ghosts().forEach { (card, spot) ->
            key("ghost-${card.uid}") { GhostCard(fx, card, spot) }
        }
        // 下から：盤面の上の出来事 → 攻撃の構え → 当たり → 数字 → 盤面を横切る帯。
        val plays = fx.playing
        plays.forEach { play ->
            if (layerOf(play.signal.kind) == 0) key(play.signal.id) { FxView(fx, play, state, bottomIndex, hotseat) }
        }
        fx.stance?.let { stance ->
            key("stance-${stance.card.uid}") { StanceView(fx, stance) }
        }
        for (layer in 1..3) {
            plays.forEach { play ->
                if (layerOf(play.signal.kind) == layer) key(play.signal.id) { FxView(fx, play, state, bottomIndex, hotseat) }
            }
        }
    }
}

/** 重ねる順。数が大きいほど手前。 */
private fun layerOf(kind: BoardSignalKind): Int = when (kind) {
    // 無効の印は、構えている攻撃モンスターの上に押す（下に描くと、カードに隠れて見えない）。
    BoardSignalKind.STRIKE, BoardSignalKind.NEGATED -> 1
    BoardSignalKind.DAMAGE, BoardSignalKind.RECOVER -> 2
    BoardSignalKind.TURN_START, BoardSignalKind.ACTIVATED -> 3
    else -> 0
}

@Composable
private fun GhostCard(fx: DuelFx, card: CardInstance, spot: Spot) {
    // 手札から発動したカードは、盤面の中央（発動の帯）の方へ送り出す。
    val lift = remember(spot) {
        if (fx.isInHand(spot.rect)) fx.anchorOf(Anchor.CENTER)?.let { (it.center.y - spot.rect.center.y) * 0.3f } else null
    }
    AtRect(
        spot.rect,
        Modifier.graphicsLayer {
            // 攻撃が当たった瞬間は、残像も押し戻される。反転の演出の間は、演出の方が描く。
            val push = fx.recoilOf(card)
            val leave = if (lift != null) fx.handGhostLeave(card) else 0f
            translationX = push.x
            translationY = push.y + (lift ?: 0f) * easeIn(leave)
            alpha = fx.ghostAlpha(card) * (1f - easeInOut(leave))
        }
            // 攻撃が当たって破壊されると決まったカードは、砕けるまで、ひびの入った見た目で残す。
            .wounded(fx, card) { spot.rotated }
    ) { SlotCard(card, spot) }
}

@Composable
private fun FxView(fx: DuelFx, play: FxPlay, state: GameState, bottomIndex: Int, hotseat: Boolean) {
    when (play.signal.kind) {
        BoardSignalKind.TURN_START -> TurnBanner(fx, play, state, bottomIndex, hotseat)
        BoardSignalKind.SUMMONED -> SummonFx(play)
        BoardSignalKind.ACTIVATED -> ActivateFx(fx, play, state, bottomIndex)
        BoardSignalKind.ATTACK -> AttackFx(fx, play)
        BoardSignalKind.STRIKE -> StrikeFx(play, fx.layerWidth)
        BoardSignalKind.TARGETED -> TargetFx(fx, play)
        BoardSignalKind.DESTROYED -> ShatterFx(play)
        BoardSignalKind.SENT_TO_GRAVEYARD -> SinkFx(play)
        BoardSignalKind.BANISHED -> BanishFx(play)
        BoardSignalKind.RETURNED, BoardSignalKind.VANISHED -> DepartFx(play)
        BoardSignalKind.DAMAGE -> LifeFx(fx, play, damage = true)
        BoardSignalKind.RECOVER -> LifeFx(fx, play, damage = false)
        BoardSignalKind.DRAW -> DrawFx(play)
        BoardSignalKind.SET -> if (play.after != null) FlipFx(play, Accent) else SetFx(play)
        BoardSignalKind.FLIPPED -> FlipFx(play, Gold)
        BoardSignalKind.NEGATED -> NegateFx(fx, play, fx.layerWidth)
        BoardSignalKind.ADDED_TO_HAND -> ArriveFx(play)
    }
}

private fun kindTint(card: CardInstance?): Color = card?.let { kindColor(it.card.kind) } ?: Accent

private val Glint = Color(0xFFF3EEFF)

/** 無効・墓地の灰色。 */
private val Ash = Color(0xFF8E8AA0)

// ---------------------------------------------------------------------------
// 攻撃の構え：宣言から決着まで、攻撃するカードを相手の手前に留める。
// ---------------------------------------------------------------------------

@Composable
private fun StanceView(fx: DuelFx, stance: Stance) {
    val home = stance.home
    val aim = stance.aim
    val mark = stance.aimBounds
    // 攻撃の途中だと分かるよう、決着が付くまで、相手へ赤い線と照準を出しておく。
    Canvas(Modifier.fillMaxSize()) {
        if (stance.mode != StanceEnd.NONE) return@Canvas
        // 宣言の演出（[AttackFx]）の照準が絞りきられるところで、同じ場所に替わって出る。始めから出しておくと、
        // 絞られてくる照準の内側に、もう1組の照準が先に立っていて、二重に見える。
        val lift = seg(stance.reach.value, 0.8f, 1f)
        if (lift <= 0f) return@Canvas
        val from = home.rect.center + stance.shift()
        drawLine(Danger, from, aim.center, 2.dp.toPx(), StrokeCap.Round, alpha = 0.4f * lift)
        val pad = 3.dp.toPx()
        corners(
            mark.left - pad, mark.top - pad, mark.right + pad, mark.bottom + pad,
            min(mark.width, mark.height) * 0.24f, Danger, 3.dp.toPx(), alpha = 0.85f * lift
        )
    }
    AtRect(
        home.rect,
        Modifier.graphicsLayer {
            val shift = stance.shift()
            translationX = shift.x
            translationY = shift.y
            val lift = stance.lift()
            val scale = 1f + 0.12f * lift
            scaleX = scale
            scaleY = scale
            shadowElevation = 14.dp.toPx() * lift
        }
            // 返り討ちにあった（相手の方が強かった）攻撃モンスターにも、当たった瞬間からひびを入れる。
            .wounded(fx, stance.card) { home.rotated }
    ) { SlotCard(stance.card, home) }
}

// ---------------------------------------------------------------------------
// 攻撃の宣言：狙いを定める。カードの飛び込みは構え（StanceView）が描く。
// 斬撃と当たりの光は、ここでは出さない（当たったときだけ、STRIKE で出す）。
// ---------------------------------------------------------------------------

@Composable
private fun AttackFx(fx: DuelFx, play: FxPlay) {
    val spot = play.from ?: return
    val to = play.to ?: return
    val home = spot.rect.center
    val aim = to.center
    val mark = remember(play) { play.targetSpot?.bounds() ?: to }
    val bright = remember { Danger.lighten(0.25f) }
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 攻撃するカードの足もとから、輪がひとつ広がる（「このカードが攻撃する」）。
        val ring = seg(t, 0f, 0.55f)
        if (ring > 0f && ring < 1f) {
            drawCircle(
                Danger, spot.rect.width * (0.45f + 0.5f * easeOut(ring)), home,
                alpha = (1f - ring) * 0.8f, style = strokeOf(3.dp.toPx())
            )
        }
        // 狙いの線が相手まで伸びる。飛び込むカードに付いて行く（元の枠から引いたままだと、カードの後ろに、
        // 空の枠から伸びる線が残る）。
        val grow = easeOut(seg(t, 0.05f, 0.55f))
        val fade = 1f - seg(t, 0.6f, 1f)
        if (grow > 0f && fade > 0f) {
            val stance = fx.stance
            val start = if (stance != null && stance.card === play.signal.card) home + stance.shift() else home
            val head = lerp(start, aim, grow)
            drawLine(Danger, start, head, 4.dp.toPx(), StrokeCap.Round, alpha = 0.7f * fade)
            drawCircle(Color.White, 4.dp.toPx(), head, alpha = fade)
        }
        // 照準が相手に絞られる。広がりは短い方の辺から決める（横に長い LP の欄で、かぎが盤面のあちこちに散らない）。
        val close = easeOut(seg(t, 0.1f, 0.62f))
        if (close > 0f && fade > 0f) {
            val short = min(mark.width, mark.height)
            val pad = 3.dp.toPx() + short * 0.4f * (1f - close)
            corners(
                mark.left - pad, mark.top - pad, mark.right + pad, mark.bottom + pad,
                short * 0.26f, bright, 4.dp.toPx(), alpha = fade * seg(t, 0.1f, 0.22f)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 命中：斬撃と光。当てられたカードは押し戻される（盤面の枠と残像が DuelFx.recoilOf を読む）。
// 戦闘の結果で見せ方を変える：攻撃した側が勝てば斬撃、守られれば盾の輪。比べた数字も出す。
// ---------------------------------------------------------------------------

@Composable
private fun StrikeFx(play: FxPlay, layerWidth: Float) {
    val to = play.to ?: return
    val battle = play.signal.battle
    val target = play.targetSpot
    val direct = target == null
    val from = play.from?.rect?.center
    val mark = remember(play) { target?.bounds() ?: to }
    // 当たる点：相手のカードの、攻撃した側の縁寄り。直接攻撃なら欄の中央。
    val contact = remember(play) {
        if (direct || from == null) to.center
        else lerp(mark.center, from, (reachWithin(mark, from.x - mark.center.x, from.y - mark.center.y) * 0.55f / dist(mark.center, from)).coerceIn(0f, 0.5f))
    }
    val held = battle != null && (battle.outcome == BattleOutcome.BLOCKED || battle.outcome == BattleOutcome.STANDOFF ||
        battle.outcome == BattleOutcome.DEFENDER_WINS)
    val guarded = held || battle?.survived?.any { it === play.signal.target } == true
    val fxDensity = LocalDensity.current
    val reach = remember(play) {
        with(fxDensity) {
            // 直接攻撃は、横に長い LP の欄に合わせる（カードの大きさのままだと、斬撃が画面の外と字幕まではみ出す）。
            if (direct) 66.dp.toPx()
            else min(max(mark.width, mark.height), 110.dp.toPx()).coerceAtLeast(45.dp.toPx())
        }
    }
    val spark = remember(direct) { if (direct) Danger.lighten(0.2f) else Gold.lighten(0.2f) }
    // 当たりの光。芯だけ白く、外は火花と同じ色で消える（白のまま薄めると、暗い盤面では灰色の霧に見える）。
    val glow = remember(play) {
        Brush.radialGradient(
            0f to Color.White,
            0.18f to Color.White.copy(alpha = 0.92f),
            0.42f to spark.lighten(0.25f).copy(alpha = 0.5f),
            0.72f to spark.copy(alpha = 0.16f),
            1f to spark.copy(alpha = 0f),
            center = contact, radius = reach
        )
    }
    val scar = remember { Danger.lighten(0.3f) }
    // 光の出どころ：構えているカードの、相手側の縁（カードの絵の上には引かない）。当たる瞬間にカードが踏み込み、
    // 少し大きくなっている分も足す。
    val muzzle = remember(play) {
        val spot = play.from
        if (spot == null || from == null) from
        else {
            val edge = reachWithin(spot.bounds(), contact.x - from.x, contact.y - from.y) / dist(from, contact)
            lerp(from, contact, (edge * 1.12f + 0.1f).coerceIn(0f, 0.9f))
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 直接攻撃：構えた所から、相手の欄へ光が走る。
        if (direct && muzzle != null) {
            val beam = 1f - seg(t, 0.12f, 0.45f)
            if (beam > 0f) {
                // 当たったコマには、もう相手の欄に届いている。そのあとは、尾の方から欄へ吸い込まれて消える。
                val head = contact
                val tail = lerp(muzzle, contact, easeInOut(seg(t, 0.12f, 0.45f)))
                drawLine(Danger, tail, head, 10.dp.toPx() * beam + 2f, StrokeCap.Round, alpha = 0.55f * beam)
                drawLine(Color.White, tail, head, 4.dp.toPx() * beam + 1f, StrokeCap.Round, alpha = beam)
            }
        }
        // 当たった瞬間の光。
        val flash = 1f - seg(t, 0f, 0.4f)
        if (flash > 0f) {
            val grow = 0.45f + 0.55f * easeOut(seg(t, 0f, 0.25f))
            withTransform({ scale(grow, grow, contact) }) {
                drawCircle(glow, reach, contact, alpha = flash * 0.9f)
            }
        }
        if (!held) {
            // 当てられたカードが白く光る。
            val hit = 1f - seg(t, 0f, 0.3f)
            if (hit > 0f && !direct) {
                drawRoundRect(
                    Color.White, mark.topLeft, mark.size, CornerRadius(6.dp.toPx()), alpha = 0.6f * hit
                )
            }
            // 斬撃：両端のとがった刃が2本、順に走り抜ける。当たったコマには、もう半ばまで入っている。
            // 消えるときは、細くなりながら、尾の方から抜けていく（止まったまま薄れない）。
            val cut = reach * 0.68f
            val fade = 1f - seg(t, 0.2f, 0.54f)
            if (fade > 0f) {
                val a1 = Offset(contact.x - cut, contact.y - cut * 0.8f)
                val b1 = Offset(contact.x + cut, contact.y + cut * 0.8f)
                val head1 = lerp(a1, b1, 0.45f + 0.55f * easeOut(seg(t, 0f, 0.12f)))
                val tail1 = lerp(a1, b1, 0.8f * easeInOut(seg(t, 0.14f, 0.6f)))
                blade(tail1, head1, 22.dp.toPx() * (0.35f + 0.65f * fade), spark, 0.35f * fade)
                blade(tail1, head1, 11.dp.toPx() * (0.35f + 0.65f * fade), Color.White, min(1f, fade * 1.5f))
                val second = easeOut(seg(t, 0.05f, 0.2f))
                if (second > 0f) {
                    val a2 = Offset(contact.x + cut, contact.y - cut * 0.8f)
                    val b2 = Offset(contact.x - cut, contact.y + cut * 0.8f)
                    val tail2 = lerp(a2, b2, 0.8f * easeInOut(seg(t, 0.2f, 0.62f)))
                    blade(tail2, lerp(a2, b2, second), 9.dp.toPx() * (0.35f + 0.65f * fade), scar, min(1f, fade * 1.5f))
                }
            }
        }
        if (guarded && !direct) {
            // 守られた：カードを囲む盾の輪が、押されてたわんで戻る。
            val a = envelope(t, 0.06f, 0.6f)
            val pad = 5.dp.toPx() + 6.dp.toPx() * (1f - easeOut(seg(t, 0f, 0.3f)))
            drawRoundRect(
                AccentBright,
                Offset(mark.left - pad, mark.top - pad),
                Size(mark.width + pad * 2, mark.height + pad * 2),
                CornerRadius(10.dp.toPx()),
                style = strokeOf(4.dp.toPx()),
                alpha = a
            )
            drawRoundRect(
                AccentBright,
                Offset(mark.left - pad, mark.top - pad),
                Size(mark.width + pad * 2, mark.height + pad * 2),
                CornerRadius(10.dp.toPx()),
                alpha = a * 0.18f
            )
        }
        sparks(contact, reach * 0.9f, seg(t, 0f, 0.9f), spark, count = 14, seed = play.signal.id)
    }

    // 比べた数字：「攻撃した側の攻撃力 ▶ 攻撃された側の攻撃力か守備力」。勝った方を明るくする。
    val defense = battle?.defense
    if (battle != null && defense != null && !direct) {
        val density = LocalDensity.current
        // 攻撃した側と反対の縁に出す（攻撃するカードの下敷きにならない）。
        val above = from == null || from.y > mark.center.y
        val at = remember(play) {
            val gap = with(density) { 6.dp.toPx() }
            val height = with(density) { 24.dp.toPx() }
            Offset(mark.center.x, if (above) mark.top - gap - height else mark.bottom + gap)
        }
        val attackerWon = battle.outcome == BattleOutcome.ATTACKER_WINS
        val tie = battle.outcome == BattleOutcome.BOTH_DESTROYED || battle.outcome == BattleOutcome.STANDOFF
        AtPointWithin(
            at, layerWidth, grow = 1.06f,
            Modifier.graphicsLayer {
                val t = play.progress.value
                val pop = easeOutBack(seg(t, 0f, 0.22f))
                scaleX = 0.5f + 0.5f * pop
                scaleY = 0.5f + 0.5f * pop
                alpha = min(1f, seg(t, 0f, 0.1f) * 2f) * (1f - seg(t, 0.82f, 1f))
            }
        ) {
            Row(
                Modifier
                    .background(Ink0.copy(alpha = 0.9f), MaterialShapeSmall)
                    .border(1.dp, Outline.copy(alpha = 0.7f), MaterialShapeSmall)
                    .padding(horizontal = 8.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(battle.attack.toString(), style = readout(tie || attackerWon), maxLines = 1, softWrap = false)
                Text("▶", fontSize = 11.sp, color = Danger)
                Text(defense.toString(), style = readout(tie || !attackerWon), maxLines = 1, softWrap = false)
            }
        }
    }
}

private val MaterialShapeSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)

private fun readout(strong: Boolean): TextStyle = DuelType.BoardCount.copy(
    fontSize = if (strong) 16.sp else 13.sp,
    lineHeight = 20.sp,
    fontWeight = if (strong) FontWeight.Black else FontWeight.Medium,
    color = if (strong) Color.White else OnSurfaceMuted,
    shadow = Shadow(Color.Black, Offset(0f, 1f), 3f)
)

/** 中心 [x] を、左右に [half] ずつの幅が画面（幅 [width]）に収まるように寄せる。幅がまだ分からなければそのまま。 */
private fun keepInside(x: Float, half: Float, width: Float): Float =
    if (width <= half * 2f) x else x.coerceIn(half, width - half)

private fun dist(a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    return sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
}

// ---------------------------------------------------------------------------
// 召喚：手札から枠へ飛び、光の柱の中に降りる。
// ---------------------------------------------------------------------------

@Composable
private fun SummonFx(play: FxPlay) {
    val spot = play.from ?: return
    val card = play.signal.card ?: return
    // 色は「モンスター」の色。裏側で出されたカードは裏のまま描くので、中身は見ない。
    val tint = MonsterText
    val rect = spot.rect
    val bounds = remember(play) { spot.bounds() }
    val source = play.source
    val land = DuelFx.cueOf(BoardSignalKind.SUMMONED)
    // 光は、半径 1 の円に塗った筆を、柱の形に伸ばして描く（[lightPillar]）。
    val halo = remember(play) {
        Brush.radialGradient(
            0f to tint.copy(alpha = 0.9f), 0.4f to tint.copy(alpha = 0.5f), 0.72f to tint.copy(alpha = 0.15f),
            1f to tint.copy(alpha = 0f), center = Offset.Zero, radius = 1f
        )
    }
    val core = remember(play) {
        Brush.radialGradient(
            0f to Color.White, 0.42f to Color.White.copy(alpha = 0.8f), 0.74f to tint.copy(alpha = 0.3f),
            1f to tint.copy(alpha = 0f), center = Offset.Zero, radius = 1f
        )
    }

    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // いちばん明るい所は、カードの真ん中の後ろ（カードの縁から光がこぼれて見える）。
        val feet = bounds.center
        // 手札から飛んで来ないとき（デッキ・墓地から）は、カードが現れるまで、枠に光を集める（何も起きない間を作らない）。
        if (source == null) {
            val gather = seg(t, 0f, land)
            if (gather < 1f) {
                val glow = bounds.width * (0.6f + 0.25f * gather)
                lightPillar(halo, feet, glow, glow * 1.15f, 0.75f * easeOut(gather), below = 1.15f)
                gathering(feet, bounds.height * 0.95f, gather, tint, 14, play.signal.id)
            }
        }
        // 柱は、カードが降りる瞬間に立ち上がり、細くなって消える。上へ行くほど薄れる（上の縁を切らない）。
        val rise = easeOut(seg(t, land - 0.1f, land + 0.14f))
        val fade = 1f - easeInOut(seg(t, land + 0.1f, 0.85f))
        if (rise > 0f && fade > 0f) {
            val squeeze = 0.45f + 0.55f * fade
            lightPillar(halo, feet, bounds.width * 1.15f * squeeze, bounds.height * 2.5f * rise, fade)
            // 白い芯は、色の光より先に引く（薄くなった白は、暗い盤面では灰色に濁る）。
            lightPillar(core, feet, bounds.width * 0.55f * squeeze, bounds.height * 2.1f * rise, 0.95f * fade * fade)
        }
        // 足もとから広がる輪。
        val ring = seg(t, land, 0.85f)
        if (ring > 0f && ring < 1f) {
            drawCircle(
                tint, max(bounds.width, bounds.height) * (0.45f + 0.6f * easeOut(ring)), bounds.center,
                alpha = (1f - ring) * 0.9f, style = strokeOf(at2x(6f * (1f - ring) + 1f))
            )
        }
        sparks(bounds.center, max(bounds.width, bounds.height), seg(t, land, 1f), tint, count = 12, seed = play.signal.id)
    }
    AtRect(
        rect,
        Modifier.graphicsLayer {
            val t = play.progress.value
            if (source != null) {
                // 手札にあった所から、枠へ飛んで来る。
                val fly = easeInOut(seg(t, 0f, land))
                translationX = (source.center.x - rect.center.x) * (1f - fly)
                translationY = (source.center.y - rect.center.y) * (1f - fly)
                val small = (source.height / bounds.height).coerceIn(0.3f, 1f)
                // 途中で少し大きくして（手前に持ち上げ）、枠に降りたら、はずみで1度だけ小さく跳ねる。
                val rebound = seg(t, land, land + 0.24f)
                val scale = lerp(small, 1f, fly) + 0.16f * sin(fly * PI.toFloat()) +
                    0.07f * sin(rebound * PI.toFloat()) * (1f - rebound)
                scaleX = scale
                scaleY = scale
                shadowElevation = 12.dp.toPx() * sin(fly * PI.toFloat())
            } else {
                // 出どころが分からない（デッキ・墓地から）ときは、光の中から現れる。
                val appear = easeOut(seg(t, land - 0.1f, land + 0.3f))
                alpha = appear
                val scale = 1.25f - 0.25f * appear
                scaleX = scale
                scaleY = scale
            }
        }
    ) { SlotCard(card, spot) }
}

// ---------------------------------------------------------------------------
// セット：裏向きのカードが、手札から枠へ滑り込む。カードの表は描かない。
// ---------------------------------------------------------------------------

@Composable
private fun SetFx(play: FxPlay) {
    val spot = play.from
    if (spot == null) {
        FallbackBurst(play, Accent)
        return
    }
    val rect = spot.rect
    val upright = remember(play) { cardBounds(rect, false) }
    val bounds = remember(play) { spot.bounds() }
    val source = play.source
    // 横向き（モンスターのセット）は、回して枠に収まる大きさまで縮める。
    val fit = if (spot.rotated) min(1f, min(rect.width / upright.height, rect.height / upright.width)) else 1f
    val land = DuelFx.SET_LAND
    // 着く側の端は、カードの縁まで（着いたカードの上には重ねない）。
    val rim = remember(play) {
        if (source == null) bounds.center
        else {
            val back = source.center - bounds.center
            lerp(bounds.center, source.center, (reachWithin(bounds, back.x, back.y) / dist(bounds.center, source.center)).coerceIn(0f, 1f))
        }
    }
    // 飛んだ跡。置く動きは速い（置く音に合わせて 0.1 秒ほど）ので、どこから置かれたか（だれの手札からか）を目で追えるよう、
    // 光の筋を残す。両端がとがった筋で、着いたあとは、尾の方からカードへ吸い込まれて消える（目がカードの方へ運ばれる。
    // 長さの変わらない線を薄れさせるだけだと、盤面に引いた線が残って見える）。カードより先に描いて、カードの下に敷く。
    if (source != null) {
        Canvas(Modifier.fillMaxSize()) {
            val t = play.progress.value
            val tail = easeInOut(seg(t, land * 0.7f, 0.85f))
            if (tail < 1f) {
                val head = lerp(source.center, rim, easeInOut(seg(t, 0f, land)))
                blade(lerp(source.center, rim, tail), head, 13.dp.toPx() * (1f - 0.5f * tail), AccentBright, 0.5f * (1f - 0.4f * tail))
            }
        }
    }

    AtRect(
        upright,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val fly = easeInOut(seg(t, 0f, land))
            if (source != null) {
                translationX = (source.center.x - upright.center.x) * (1f - fly)
                translationY = (source.center.y - upright.center.y) * (1f - fly)
            }
            val small = if (source != null) (source.height / upright.height).coerceIn(0.3f, 1f) else 1.3f
            val scale = lerp(small, fit, fly) + (if (source != null) 0.14f * sin(fly * PI.toFloat()) else 0f)
            scaleX = scale
            scaleY = scale
            if (spot.rotated) rotationZ = 90f * fly
            // 着いたら、盤面の枠のカードに替わる。自分の伏せカードは表を暗くして見せるので、裏面からぱっと変わらないよう、
            // 少しの間、重ねたまま薄れる。
            alpha = 1f - seg(t, land, land + 0.2f)
            shadowElevation = 10.dp.toPx() * (1f - fly)
        }
    ) { CardBack(Modifier.fillMaxSize()) }

    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 着いた瞬間、カードの形の輪がひとつ広がる。
        val ring = seg(t, land, 1f)
        if (ring > 0f && ring < 1f) {
            val pad = 14.dp.toPx() * easeOut(ring)
            drawRoundRect(
                AccentBright,
                Offset(bounds.left - pad, bounds.top - pad),
                Size(bounds.width + pad * 2, bounds.height + pad * 2),
                CornerRadius(6.dp.toPx() + pad * 0.5f),
                style = strokeOf(3.dp.toPx() * (1f - ring) + 1f),
                alpha = 1f - ring
            )
            drawRoundRect(Accent, bounds.topLeft, bounds.size, CornerRadius(6.dp.toPx()), alpha = 0.3f * (1f - ring))
        }
    }
}

// ---------------------------------------------------------------------------
// 反転：カードが縦の軸で回って、表になる（効果で裏にするときは、表から裏へ）。
// 前の見た目（[FxPlay.from]）から、あとの見た目（[FxPlay.after]）へ。
// ---------------------------------------------------------------------------

@Composable
private fun FlipFx(play: FxPlay, color: Color) {
    val before = play.from
    val card = play.signal.card
    val after = play.after
    if (before == null || card == null || after == null) {
        FallbackBurst(play, color)
        return
    }
    val bounds = remember(play) { after.bounds() }
    // 反転の音は、さっと返す音のあと 0.1 秒で明るい音が鳴る。表が見え始めるのを、そこに合わせる。
    val half = 0.24f
    AtRect(
        before.rect,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val turn = easeIn(seg(t, 0f, half))
            rotationY = 90f * turn
            cameraDistance = 14f * density
            val lift = 1f + 0.14f * turn
            scaleX = lift
            scaleY = lift
            alpha = if (t < half) 1f else 0f
        }
    ) { SlotCard(card, before) }
    AtRect(
        after.rect,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val turn = easeOut(seg(t, half, 0.62f))
            rotationY = -90f * (1f - turn)
            cameraDistance = 14f * density
            val lift = 1.14f - 0.14f * turn
            scaleX = lift
            scaleY = lift
            alpha = if (t < half) 0f else 1f
        }
    ) { SlotCard(card, after) }
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 縁が立った瞬間の光の筋。開き始めた表の上に、線が残らないうちに消す。
        val edge = envelope(seg(t, half - 0.1f, half + 0.05f), 0.6f, 0.7f)
        if (edge > 0f) {
            drawLine(
                Color.White,
                Offset(bounds.center.x, bounds.top - 6.dp.toPx()),
                Offset(bounds.center.x, bounds.bottom + 6.dp.toPx()),
                3.dp.toPx(), StrokeCap.Round, alpha = edge
            )
        }
        // 表になったところで、カードの形の輪が広がる。
        val ring = seg(t, half + 0.16f, 1f)
        if (ring > 0f && ring < 1f) {
            val pad = 12.dp.toPx() * easeOut(ring)
            drawRoundRect(
                color.lighten(0.3f),
                Offset(bounds.left - pad, bounds.top - pad),
                Size(bounds.width + pad * 2, bounds.height + pad * 2),
                CornerRadius(6.dp.toPx() + pad * 0.5f),
                style = strokeOf(3.dp.toPx() * (1f - ring) + 1f),
                alpha = 1f - ring
            )
        }
        sparks(bounds.center, max(bounds.width, bounds.height) * 0.8f, seg(t, half, 1f), color.lighten(0.35f), 8, play.signal.id)
    }
}

// ---------------------------------------------------------------------------
// 無効：打ち消しの斜線と「無効」の札。無効にしたカードから、光が走る。
// ---------------------------------------------------------------------------

@Composable
private fun NegateFx(fx: DuelFx, play: FxPlay, layerWidth: Float) {
    val to = play.to ?: return
    val spot = play.from
    val density = LocalDensity.current
    val mark = remember(play) {
        // 場所が分からないときは、盤面の中央に、カード1枚ほどの大きさで出す。
        spot?.bounds() ?: with(density) {
            Rect(to.center.x - 30.dp.toPx(), to.center.y - 40.dp.toPx(), to.center.x + 30.dp.toPx(), to.center.y + 40.dp.toPx())
        }
    }
    val by = play.byRect?.center
    val what = play.signal.negated
    // 攻撃を無効にされたモンスターは、印を押されたあと元の枠へ押し戻される。印はカードに付いて行く
    // （構えていた場所に残すと、カードだけが印の下から抜けて行く）。
    val engaged = remember(play) { fx.stance?.takeIf { it.card === play.signal.card } }
    val startShift = remember(play) { engaged?.shift() ?: Offset.Zero }
    // いまの、印を動かす量。描画の段階で読む。構えが済んでいれば、カードは元の枠にいる。
    val carried: () -> Offset = remember(play) {
        {
            when {
                engaged == null -> Offset.Zero
                fx.stance === engaged -> engaged.shift() - startShift
                else -> -startShift
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        val move = carried()
        val c = mark.center + move
        // 無効にしたカードから、無効にされたカードへ光が走る（誰が止めたか）。
        if (by != null) {
            val shot = easeOut(seg(t, 0f, 0.16f))
            val fade = 1f - seg(t, 0.14f, 0.4f)
            if (fade > 0f) {
                val head = lerp(by, c, shot)
                drawLine(Ash, by, head, 6.dp.toPx() * fade + 1f, StrokeCap.Round, alpha = 0.6f * fade)
                drawLine(Color.White, by, head, 2.dp.toPx(), StrokeCap.Round, alpha = fade)
            }
        }
        val a = envelope(t, 0.1f, 0.78f)
        if (a <= 0f) return@Canvas
        translate(move.x, move.y) {
            // カードが灰色に沈む。
            if (spot != null) {
                drawRoundRect(Ink0, mark.topLeft, mark.size, CornerRadius(6.dp.toPx()), alpha = 0.55f * a)
            }
            // 外から内へ閉じる輪（封じる）。
            val shut = easeOut(seg(t, 0.08f, 0.34f))
            val pad = 16.dp.toPx() * (1f - shut) + 3.dp.toPx()
            drawRoundRect(
                Ash.lighten(0.3f),
                Offset(mark.left - pad, mark.top - pad),
                Size(mark.width + pad * 2, mark.height + pad * 2),
                CornerRadius(8.dp.toPx()),
                style = strokeOf(3.dp.toPx()),
                alpha = a
            )
            // 打ち消しの斜線を、順に引く。
            val first = easeOut(seg(t, 0.12f, 0.26f))
            val second = easeOut(seg(t, 0.2f, 0.34f))
            val inset = min(mark.width, mark.height) * 0.12f
            val l = mark.left + inset
            val r = mark.right - inset
            val tp = mark.top + inset
            val b = mark.bottom - inset
            val width = 5.dp.toPx()
            if (first > 0f) drawLine(Danger, Offset(l, tp), lerp(Offset(l, tp), Offset(r, b), first), width, StrokeCap.Round, alpha = a)
            if (second > 0f) drawLine(Danger, Offset(r, tp), lerp(Offset(r, tp), Offset(l, b), second), width, StrokeCap.Round, alpha = a)
        }
    }
    // 何が無効になったかを、短い札で出す（「攻撃 無効」など）。文字はエンジンの言い方のまま。
    val at = remember(play) {
        Offset(
            keepInside(mark.center.x, with(density) { 50.dp.toPx() }, layerWidth),
            mark.center.y - with(density) { 11.dp.toPx() }
        )
    }
    AtPoint(
        at, 140.dp,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val move = carried()
            translationX = move.x
            translationY = move.y
            // 判を押すように、大きいところから落ちる。
            val stamp = easeOut(seg(t, 0.14f, 0.3f))
            val scale = 1.7f - 0.7f * stamp
            scaleX = scale
            scaleY = scale
            alpha = seg(t, 0.14f, 0.22f) * (1f - seg(t, 0.8f, 1f))
        }
    ) {
        FxPlate(
            if (what != null) "${what.label} ${BoardSignalKind.NEGATED.label}" else BoardSignalKind.NEGATED.label,
            Color.White,
            fontSize = 14.sp
        )
    }
}

// ---------------------------------------------------------------------------
// 手札に加える：デッキ・墓地・除外の札から、手札の中のその場所へ飛ぶ。
// 見ている人が知ってよいカードだけ表で、そうでなければ裏で飛ばす。
// ---------------------------------------------------------------------------

@Composable
private fun ArriveFx(play: FxPlay) {
    val to = play.to ?: return
    val card = play.signal.card
    val source = play.source
    // 着く先が手札の中のカードの場所ならその大きさ、手札の置き場全体なら、ふつうのカードの大きさで中央へ。
    val density = LocalDensity.current
    val dest = remember(play) {
        if (play.from != null) to
        else {
            val h = min(to.height, with(density) { 84.dp.toPx() })
            val w = h * CARD_ASPECT
            Rect(to.center.x - w / 2, to.center.y - h / 2, to.center.x + w / 2, to.center.y + h / 2)
        }
    }
    val start = source?.center ?: Offset(dest.center.x, dest.center.y - dest.height * 1.6f)
    val land = DuelFx.HAND_LAND
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 出どころの札がひと光りする（どこから来たか）。
        if (source != null) {
            val glow = 1f - seg(t, 0f, 0.4f)
            if (glow > 0f) {
                drawRoundRect(Boost, source.topLeft, source.size, CornerRadius(6.dp.toPx()), alpha = 0.35f * glow)
            }
        }
        // 着いた瞬間、手札のカードの縁が光る。
        val ring = seg(t, land, 1f)
        if (ring > 0f && ring < 1f) {
            val pad = 8.dp.toPx() * easeOut(ring)
            drawRoundRect(
                Boost.lighten(0.2f),
                Offset(dest.left - pad, dest.top - pad),
                Size(dest.width + pad * 2, dest.height + pad * 2),
                CornerRadius(6.dp.toPx()),
                style = strokeOf(3.dp.toPx() * (1f - ring) + 1f),
                alpha = 1f - ring
            )
        }
    }
    AtRect(
        dest,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val fly = easeInOut(seg(t, 0f, land))
            translationX = (start.x - dest.center.x) * (1f - fly)
            // 少し弧を描いて飛ぶ。
            translationY = (start.y - dest.center.y) * (1f - fly) - dest.height * 0.25f * sin(fly * PI.toFloat())
            val small = if (source != null) (source.height / dest.height).coerceIn(0.4f, 1.2f) else 0.8f
            val scale = lerp(small, 1f, fly) + 0.2f * sin(fly * PI.toFloat())
            scaleX = scale
            scaleY = scale
            // 着いたら、手札のカードに替わる（重ねたまま薄れるので、継ぎ目が見えない）。
            alpha = min(1f, seg(t, 0f, 0.1f) * 3f) * (1f - seg(t, land, 1f))
            shadowElevation = 10.dp.toPx() * sin(fly * PI.toFloat())
        }
    ) {
        if (play.reveal && card != null) CardFace(card.card, Modifier.fillMaxSize())
        else CardBack(Modifier.fillMaxSize())
    }
}

// ---------------------------------------------------------------------------
// ドロー：デッキの札から、引いたカードそれぞれの手札の場所へ、1枚ずつ裏で飛ぶ。
// ---------------------------------------------------------------------------

@Composable
private fun DrawFx(play: FxPlay) {
    val hand = play.to ?: return
    val density = LocalDensity.current
    val source = play.source
    val stops = play.stops
    val count = max(stops.size, 1)
    for (index in 0 until count) {
        val dest = remember(play, index) {
            stops.getOrNull(index) ?: run {
                val h = min(hand.height, with(density) { 56.dp.toPx() })
                val w = h * CARD_ASPECT
                Rect(hand.center.x - w / 2, hand.center.y - h / 2, hand.center.x + w / 2, hand.center.y + h / 2)
            }
        }
        val start = source?.center ?: Offset(hand.right - dest.width, hand.top - dest.height * 1.2f)
        val from = DuelFx.drawStart(index, stops.size)
        val land = DuelFx.drawLanding(index, stops.size)
        key(index) {
            AtRect(
                dest,
                Modifier.graphicsLayer {
                    val t = play.progress.value
                    val fly = easeOut(seg(t, from, land))
                    translationX = (start.x - dest.center.x) * (1f - fly)
                    translationY = (start.y - dest.center.y) * (1f - fly)
                    val small = if (source != null) (source.height / dest.height).coerceIn(0.35f, 1f) else 0.7f
                    val scale = lerp(small, 1f, fly)
                    scaleX = scale
                    scaleY = scale
                    rotationZ = (1f - fly) * -18f
                    // 着いたら、手札のカードに替わる。自分の手札では表になるので、裏面からぱっと変わらないよう、
                    // 重ねたまま薄れる。
                    alpha = if (t <= from) 0f else min(1f, seg(t, from, from + 0.08f) * 3f) * (1f - seg(t, land, land + (1f - land) * 0.95f + 0.01f))
                    shadowElevation = 8.dp.toPx() * (1f - fly)
                }
            ) { CardBack(Modifier.fillMaxSize()) }
        }
    }
    if (source != null) {
        Canvas(Modifier.fillMaxSize()) {
            // デッキの札がひと光りする。
            val glow = 1f - seg(play.progress.value, 0f, 0.5f)
            if (glow > 0f) drawRoundRect(Glint, source.topLeft, source.size, CornerRadius(6.dp.toPx()), alpha = 0.25f * glow)
        }
    }
}

/**
 * 盤面を横切る帯の塗り。端から端まで、下の盤面が透けない濃さで塗る（両端を大きく透かすと、フェイズの名前や
 * 「ターン終了」のボタンが帯の中にのぞき、帯の上の文字と混ざって見える）。[fadeStart]・[fadeEnd] の端だけ、わずかにぼかす。
 */
private fun bandBrush(edge: Color, middle: Color, fadeStart: Boolean, fadeEnd: Boolean): Brush {
    val clear = edge.copy(alpha = 0f)
    return Brush.horizontalGradient(
        0f to if (fadeStart) clear else edge,
        0.05f to edge,
        0.5f to middle,
        0.95f to edge,
        1f to if (fadeEnd) clear else edge
    )
}

// ---------------------------------------------------------------------------
// 発動：カードが光り、盤面の中央をカードの帯が横切る。自分の発動は右から、相手の発動は左から入る。
// ---------------------------------------------------------------------------

@Composable
private fun ActivateFx(fx: DuelFx, play: FxPlay, state: GameState, bottomIndex: Int) {
    val card = play.signal.card ?: return
    val tint = kindTint(card)
    val owner = play.signal.playerIndex
    val who = owner?.let { state.players.getOrNull(it)?.name }.orEmpty()
    val mine = owner == bottomIndex
    val side = if (mine) Gold else Danger

    // 元の場所で2回脈打つ光。
    play.from?.let { spot ->
        val bounds = remember(play) { spot.bounds() }
        val glow = remember(play) { tint.lighten(0.3f) }
        // 手札から発動したカードは、すぐに手札を離れる（[DuelFx.handGhostLeave]）。いなくなった所で2回目を光らせない。
        val waves = remember(play) { if (fx.isInHand(spot.rect)) 1 else 2 }
        Canvas(Modifier.fillMaxSize()) {
            val t = play.progress.value
            for (wave in 0 until waves) {
                val w = seg(t, wave * 0.22f, 0.45f + wave * 0.22f)
                if (w <= 0f || w >= 1f) continue
                val pad = bounds.width * 0.3f * easeOut(w)
                drawRoundRect(
                    glow,
                    topLeft = Offset(bounds.left - pad, bounds.top - pad),
                    size = Size(bounds.width + pad * 2, bounds.height + pad * 2),
                    cornerRadius = CornerRadius(at2x(12f)),
                    style = strokeOf(at2x(5f * (1f - w) + 1.5f)),
                    alpha = (1f - w) * 0.9f
                )
            }
        }
    }

    // 中央を横切る帯。
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val bandHeight = with(LocalDensity.current) { 104.dp.toPx() }
        // 盤面の中央（フェイズの帯）に重ねる。
        val centerY = play.to?.center?.y ?: (height * 0.5f)
        // 持ち主の色の線がある側（帯の入ってくる側）は、端まで塗る。先に入ってくる側だけ、少しぼかす。
        val band = remember(play) {
            bandBrush(tint.darken(0.62f), tint.darken(0.35f), fadeStart = mine, fadeEnd = !mine)
        }
        val edge = remember(play) {
            Brush.horizontalGradient(listOf(Color.Transparent, tint.lighten(0.45f), Color.Transparent))
        }
        val sheenHalf = with(LocalDensity.current) { 40.dp.toPx() }
        val sheen = remember(play, sheenHalf) {
            Brush.horizontalGradient(
                listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent),
                startX = -sheenHalf, endX = sheenHalf
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(104.dp)
                .graphicsLayer {
                    val t = play.progress.value
                    translationY = centerY - bandHeight / 2
                    val enter = easeOut(seg(t, 0f, 0.16f))
                    val leave = easeIn(seg(t, 0.8f, 1f))
                    val dir = if (mine) 1f else -1f
                    translationX = dir * ((1f - enter) * width - leave * width)
                    // 次の発動の帯が入ってきたら、文字が重ならないよう、すぐに場所を譲る。
                    val fold = fx.bandFold(play)
                    alpha = min(1f, enter * 1.4f) * (1f - leave * 0.6f) * (1f - fold)
                    scaleY = 1f - 0.5f * fold
                }
                .background(band)
        ) {
            // 帯の上下の光る縁と、帯の中を走る光の筋。
            Canvas(Modifier.fillMaxSize()) {
                val line = at2x(3f)
                drawRect(edge, size = Size(size.width, line))
                drawRect(edge, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
                // 誰の発動か：帯の入ってくる側の端に、持ち主の色の線（自分は金、相手は赤）。帯の端にぴったり付ける。
                val bar = 6.dp.toPx()
                drawRect(
                    side,
                    topLeft = Offset(if (mine) size.width - bar else 0f, 0f),
                    size = Size(bar, size.height)
                )
                val sweep = easeInOut(seg(play.progress.value, 0.1f, 0.75f))
                translate(left = size.width * (sweep * 1.4f - 0.2f)) {
                    drawRect(sheen, topLeft = Offset(-sheenHalf, 0f), size = Size(sheenHalf * 2f, size.height))
                }
            }
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CardFace(card.card, Modifier.size(width = 60.dp, height = 84.dp))
                // 行の高さを決めておく。決めないと、どの行も本文の高さ（26sp）になり、文字を大きくする設定では
                // 3行が帯に収まらず、いちばん下の、誰の発動かの行が切れる。
                Column(Modifier.weight(1f)) {
                    Text(
                        if (card.card.kind == CardKind.MONSTER) "効果発動" else "${card.card.kind.label}カード発動",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = tint.lighten(0.5f)
                    )
                    Text(
                        card.card.name,
                        fontSize = 22.sp,
                        lineHeight = 32.sp,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(shadow = Shadow(tint, Offset(0f, 0f), 12f))
                    )
                    if (who.isNotEmpty()) {
                        Text(who, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, fontWeight = FontWeight.Bold, color = side.lighten(0.35f))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 対象に取る：照準が絞られていく。
// ---------------------------------------------------------------------------

@Composable
private fun TargetFx(fx: DuelFx, play: FxPlay) {
    val spot = play.from ?: return
    val bounds = remember(play) { spot.bounds() }
    val color = remember { Accent.lighten(0.3f) }
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        val close = easeOut(seg(t, 0f, 0.55f))
        // 狙われたカードが場を離れ始めたら、空いた枠に照準だけが残らないよう、すぐに引く。
        val alpha = envelope(t, 0.15f, 0.7f) * (1f - fx.departFold(play))
        if (alpha <= 0f) return@Canvas
        val pad = bounds.width * 0.55f * (1f - close) + at2x(4f)
        val arm = min(bounds.width, bounds.height) * 0.28f
        rotate((1f - close) * 45f, bounds.center) {
            corners(bounds.left - pad, bounds.top - pad, bounds.right + pad, bounds.bottom + pad, arm, color, at2x(4f), alpha)
        }
        drawCircle(color, at2x(5f * close + 1f), bounds.center, alpha = alpha * 0.8f)
    }
}

// ---------------------------------------------------------------------------
// 破壊：カードが白く光り、砕けて飛び散る。
// ---------------------------------------------------------------------------

/**
 * 破片の形：カードの四角（幅 1・高さ 1）を、大きさも向きもばらばらの多角形に割ったもの（x, y の順に並べた頂点）。
 * 当たった所（中央の少し上）に近いほど細かい。同じ大きさの三角形に割ると、飛び散ったときに、そろって輪に並び、
 * 砕けたのではなく花が開いたように見える。
 */
private val ShardCells = arrayOf(
    floatArrayOf(0.647f, 1f, 0f, 1f, 0f, 0.927f, 0.473f, 0.820f, 0.640f, 0.938f),
    floatArrayOf(0.516f, 0.723f, 0.317f, 0.583f, 0.490f, 0.475f, 0.878f, 0.659f, 0.808f, 0.696f),
    floatArrayOf(0.431f, 0.109f, 0.730f, 0.268f, 0.493f, 0.465f, 0.335f, 0.313f),
    floatArrayOf(0.335f, 0.313f, 0.493f, 0.465f, 0.490f, 0.475f, 0.317f, 0.583f, 0f, 0.629f, 0f, 0.373f),
    floatArrayOf(0.473f, 0.820f, 0f, 0.927f, 0f, 0.629f, 0.317f, 0.583f, 0.516f, 0.723f),
    floatArrayOf(0.353f, 0f, 1f, 0f, 1f, 0.168f, 0.746f, 0.268f, 0.730f, 0.268f, 0.431f, 0.109f),
    floatArrayOf(0.948f, 0.651f, 0.878f, 0.659f, 0.490f, 0.475f, 0.493f, 0.465f, 0.730f, 0.268f, 0.746f, 0.268f),
    floatArrayOf(1f, 0.658f, 1f, 1f, 0.647f, 1f, 0.640f, 0.938f, 0.808f, 0.696f, 0.878f, 0.659f, 0.948f, 0.651f),
    floatArrayOf(1f, 0.168f, 1f, 0.658f, 0.948f, 0.651f, 0.746f, 0.268f),
    floatArrayOf(0.640f, 0.938f, 0.473f, 0.820f, 0.516f, 0.723f, 0.808f, 0.696f),
    floatArrayOf(0f, 0f, 0.353f, 0f, 0.431f, 0.109f, 0.335f, 0.313f, 0f, 0.373f)
)

/**
 * 破片1つ。[cx], [cy] は重心（カードの四角に対する割合）、[vx], [vy] は飛んで行く先までの長さ（同じ割合で。落ちる分は
 * 別に足す）、[spin] は飛んでいる間に回る角度。演出を始めるときに1度だけ作る。
 */
private class Shard(val shape: Path, val cx: Float, val cy: Float, val vx: Float, val vy: Float, val spin: Float)

private fun shardOf(cell: FloatArray, index: Int, seed: Long, left: Float, top: Float, width: Float, height: Float): Shard {
    var cx = 0f
    var cy = 0f
    val path = Path()
    val corners = cell.size / 2
    for (i in 0 until corners) {
        val x = cell[i * 2]
        val y = cell[i * 2 + 1]
        cx += x / corners
        cy += y / corners
        if (i == 0) path.moveTo(left + x * width, top + y * height) else path.lineTo(left + x * width, top + y * height)
    }
    path.close()
    // 当たった所から外へ。近い破片も、少しは飛ばす。速さと回り方は破片ごとに変える。
    val dx = cx - 0.48f
    val dy = cy - 0.44f
    val away = sqrt(dx * dx + dy * dy).coerceAtLeast(0.05f)
    val speed = (0.45f + away * 1.1f) * (0.75f + 0.6f * scatter(seed, index, 11))
    val turn = 60f + 150f * scatter(seed, index, 12)
    return Shard(
        path, cx, cy,
        vx = dx / away * speed, vy = dy / away * speed - 0.12f,
        spin = if (scatter(seed, index, 13) < 0.5f) -turn else turn
    )
}

@Composable
private fun ShatterFx(play: FxPlay) {
    val spot = play.from
    val card = play.signal.card
    if (spot == null || card == null) {
        FallbackBurst(play, Danger)
        return
    }
    val rect = spot.rect
    val bounds = remember(play) { spot.bounds() }
    // カードは1度だけ組み立てて絵に録り、破片はその絵を三角に切り分けて描く（破片ごとにカードを組み立てない）。
    val picture = rememberGraphicsLayer()
    val shards = remember(play) {
        // 破片の形（枠の左上を原点に、カードが実際に占める四角を割る）。
        Array(ShardCells.size) { i ->
            shardOf(ShardCells[i], i, play.signal.id, bounds.left - rect.left, bounds.top - rect.top, bounds.width, bounds.height)
        }
    }
    val tint = remember { Danger.lighten(0.2f) }
    AtRect(
        rect,
        // 録るだけで、ここでは描かない。
        Modifier.drawWithContent { picture.record { this@drawWithContent.drawContent() } }
    ) {
        // 攻撃でひびの入っていたカードは、ひびごと録る（砕ける直前に、無傷に戻らない）。
        // ひびは中身の側の飾りとして重ねる。録っている途中（record の中）で外側の描画の道具から dp を px に直すと、
        // 道具が自分自身に密度を尋ね続けて止まらなくなる（Compose 1.7）。
        SlotCard(
            card, spot,
            if (play.wounded) Modifier.drawWithContent {
                drawContent()
                drawWoundOnSlot(spot.rotated, 1f)
            } else Modifier
        )
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        // 先に白く光り、そのあと割れて飛ぶ。始めは勢いよく離れ、空気に押されて遅くなりながら、下へ落ちていく
        // （止まったまま宙に浮いて薄れない）。
        val p = seg(t, 0.12f, 1f)
        val out = 1f - (1f - p) * (1f - p) * (1f - p)
        val fall = bounds.height * 0.95f * p * p
        picture.alpha = 1f - seg(t, 0.42f, 0.96f)
        for (i in shards.indices) {
            val shard = shards[i]
            val cx = bounds.left - rect.left + shard.cx * bounds.width
            val cy = bounds.top - rect.top + shard.cy * bounds.height
            withTransform({
                translate(
                    rect.left + shard.vx * bounds.width * 1.35f * out,
                    rect.top + shard.vy * bounds.height * 1.05f * out + fall
                )
                rotate(shard.spin * out, Offset(cx, cy))
                clipPath(shard.shape)
            }) {
                drawLayer(picture)
            }
        }
        // 一瞬だけ白く光る。破片が離れきる前に消す（残すと、空いた枠に灰色の四角が浮く）。
        val flash = if (t < 0.05f) t / 0.05f else 1f - seg(t, 0.05f, 0.18f)
        if (flash > 0f) {
            drawRoundRect(Color.White, bounds.topLeft, bounds.size, CornerRadius(at2x(10f)), alpha = 0.85f * flash)
        }
        val ring = seg(t, 0.12f, 0.62f)
        if (ring > 0.001f && ring < 0.999f) {
            drawCircle(
                tint, max(bounds.width, bounds.height) * (0.4f + 0.75f * easeOut(ring)), bounds.center,
                alpha = 1f - ring, style = strokeOf(at2x(5f * (1f - ring) + 1f))
            )
        }
        sparks(bounds.center, max(bounds.width, bounds.height) * 1.3f, seg(t, 0.12f, 1f), tint, 16, play.signal.id)
    }
}

// ---------------------------------------------------------------------------
// 墓地へ：色を失って沈みながら、墓地の札へ吸い込まれる。
// ---------------------------------------------------------------------------

@Composable
private fun SinkFx(play: FxPlay) {
    val spot = play.from
    val card = play.signal.card
    val to = play.to
    if (spot == null || card == null) {
        // 盤面に居場所の無かったカード（デッキから墓地へ送った）は、デッキの札から墓地の札へ、小さな裏面を飛ばす。
        val source = play.source
        if (source != null && to != null) PillFlight(play, source, to, Ash) else FallbackBurst(play, Ash)
        return
    }
    val bounds = remember(play) { spot.bounds() }
    AtRect(
        spot.rect,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val go = seg(t, 0.12f, 0.9f).let { it * it }
            if (to != null) {
                translationX = (to.center.x - spot.rect.center.x) * go
                translationY = (to.center.y - spot.rect.center.y) * go
            } else {
                translationY = spot.rect.height * 0.5f * go
            }
            val s = 1f - 0.72f * go
            scaleX = s
            scaleY = s
            // 墓地の札に着くところで消える。時間ではなく、進んだ道のりで薄める（だんだん速くなる動きなので、時間で
            // 薄めると、まだ道のりの半分ほどの所で消えてしまう）。
            alpha = 1f - seg(go, 0.8f, 1f)
        }
    ) {
        SlotCard(card, spot)
        // 色を抜いていく（カードの形に合わせる）。幕は自分の層に描いて、濃さだけを変える
        // （同じ層に描くと、幕が変わるたびに、下のカードの絵まで描き直すことになる）。
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = seg(play.progress.value, 0f, 0.4f) * 0.7f }
        ) {
            drawRoundRect(
                Color(0xFF3B3848),
                Offset(bounds.left - spot.rect.left, bounds.top - spot.rect.top),
                bounds.size,
                CornerRadius(5.dp.toPx())
            )
        }
    }
    if (to != null) {
        Canvas(Modifier.fillMaxSize()) {
            // 着いた瞬間、墓地の札がひと光りする。
            val glow = envelope(seg(play.progress.value, 0.82f, 1f), 0.35f, 0.35f)
            if (glow > 0f) drawRoundRect(Ash, to.topLeft, to.size, CornerRadius(6.dp.toPx()), alpha = 0.45f * glow)
        }
    }
}

/** 札から札へ（デッキ → 墓地）、小さな裏面を飛ばす。着いた札がひと光りする。 */
@Composable
private fun PillFlight(play: FxPlay, source: Rect, to: Rect, color: Color) {
    val height = min(source.height, to.height) * 0.9f
    val width = height * CARD_ASPECT
    val card = remember(play) {
        Rect(source.center.x - width / 2, source.center.y - height / 2, source.center.x + width / 2, source.center.y + height / 2)
    }
    AtRect(
        card,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val go = easeInOut(seg(t, 0f, 0.85f))
            translationX = (to.center.x - source.center.x) * go
            translationY = (to.center.y - source.center.y) * go - height * 0.5f * sin(go * PI.toFloat())
            rotationZ = 200f * go
            alpha = min(1f, seg(t, 0f, 0.1f) * 3f) * (1f - seg(t, 0.78f, 0.9f))
        }
    ) { CardBack(Modifier.fillMaxSize()) }
    Canvas(Modifier.fillMaxSize()) {
        val glow = envelope(seg(play.progress.value, 0.75f, 1f), 0.3f, 0.3f)
        if (glow > 0f) drawRoundRect(color, to.topLeft, to.size, CornerRadius(6.dp.toPx()), alpha = 0.45f * glow)
    }
}

// ---------------------------------------------------------------------------
// 除外：紫の渦に吸い込まれて消える。
// ---------------------------------------------------------------------------

@Composable
private fun BanishFx(play: FxPlay) {
    val spot = play.from
    val card = play.signal.card
    val center = spot?.rect?.center ?: play.to?.center
    if (center != null) {
        val size = spot?.let { max(it.bounds().width, it.bounds().height) } ?: with(LocalDensity.current) { 40.dp.toPx() }
        val rim = remember { Accent.lighten(0.4f) }
        val arcs = remember { arrayOf(Accent.lighten(0.5f), Accent.lighten(0.2f), Accent) }
        // 渦の光。カードの後ろに敷き、カードが吸い込まれるのに合わせて中心へ縮む。
        val well = remember(play) {
            Brush.radialGradient(
                0f to Accent.lighten(0.5f).copy(alpha = 0.95f), 0.3f to Accent.copy(alpha = 0.6f),
                0.65f to AccentDeep.copy(alpha = 0.35f), 1f to AccentDeep.copy(alpha = 0f),
                center = Offset.Zero, radius = 1f
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val t = play.progress.value
            val a = envelope(t, 0.18f, 0.72f)
            val shrink = 1f - 0.75f * easeIn(seg(t, 0.1f, 0.85f))
            withTransform({
                translate(center.x, center.y)
                scale(size * 1.05f * shrink, size * 1.05f * shrink, Offset.Zero)
            }) {
                drawRect(well, Offset(-1f, -1f), Size(2f, 2f), alpha = 0.85f * a)
            }
            // 吸い込みは、だんだん速く回る。内側ほど太く明るい。
            val spin = 420f * t * (0.4f + t)
            for (i in 0..2) {
                val r = size * (0.4f + i * 0.17f) * shrink
                rotate(if (i % 2 == 0) spin else -spin * 1.3f, center) {
                    drawArc(
                        arcs[i],
                        startAngle = i * 100f,
                        sweepAngle = 210f - i * 30f,
                        useCenter = false,
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2),
                        alpha = a * (1f - i * 0.2f),
                        style = roundStrokeOf(at2x(8f - i * 2f))
                    )
                }
            }
            gathering(center, size * 1.1f, seg(t, 0f, 0.8f), rim, 16, play.signal.id)
        }
    }
    if (spot != null && card != null) {
        AtRect(
            spot.rect,
            Modifier.graphicsLayer {
                val t = play.progress.value
                val go = easeIn(seg(t, 0f, 0.8f))
                scaleX = 1f - go
                scaleY = 1f - go
                rotationZ = go * 200f
                alpha = 1f - seg(t, 0.55f, 0.8f)
            }
        ) { SlotCard(card, spot) }
    }
}

// ---------------------------------------------------------------------------
// 手札・デッキへ戻る、トークンが消える。
// ---------------------------------------------------------------------------

@Composable
private fun DepartFx(play: FxPlay) {
    val spot = play.from ?: return
    val card = play.signal.card ?: return
    val to = play.to
    val bounds = remember(play) { spot.bounds() }
    if (play.signal.kind == BoardSignalKind.VANISHED || to == null) {
        // 消える：カードが薄れていくのと一緒に、光の粒が立ちのぼる。
        AtRect(
            spot.rect,
            Modifier.graphicsLayer {
                val t = play.progress.value
                val scale = 1f + 0.08f * easeOut(t)
                scaleX = scale
                scaleY = scale
                alpha = 1f - easeInOut(seg(t, 0.1f, 0.85f))
            }
        ) { SlotCard(card, spot) }
        Canvas(Modifier.fillMaxSize()) {
            rising(bounds.center, bounds.width * 0.55f, play.progress.value, Glint, 16, play.signal.id)
        }
        return
    }
    // 行き先（手札の中のその場所、またはデッキの札）まで飛ぶ。飛んでいる間は、盤面の札（攻守）を付けない縦向きのカードで
    // 描く。札ごと回すと数字が縦に立ってしまうし、手札のカードにも札は無い。
    val upright = remember(play) { cardBounds(spot.rect, false) }
    val fit = remember(play) { if (spot.rotated) bounds.height / upright.width else 1f }
    val hand = play.signal.to == ZoneType.HAND
    val land = DuelFx.RETURN_LAND
    AtRect(
        upright,
        Modifier.graphicsLayer {
            val t = play.progress.value
            val go = easeInOut(seg(t, 0f, land))
            translationX = (to.center.x - upright.center.x) * go
            translationY = (to.center.y - upright.center.y) * go
            val small = (to.height / upright.height).coerceIn(0.3f, 1.1f)
            val scale = lerp(fit, small, go) + 0.1f * sin(go * PI.toFloat())
            scaleX = scale
            scaleY = scale
            // 横向き（守備表示）だったカードは、飛びながら縦に戻る（手札でもデッキでも縦向きなので）。
            if (spot.rotated) rotationZ = 90f * (1f - go)
            // 手札へは、着いてから、手札のカードに重ねたまま薄れる（先に消すと、着く所で1度見えなくなる）。
            // デッキの札へは、着くところで吸い込まれる。
            alpha = if (hand) 1f - seg(t, land, land + 0.18f) else 1f - seg(go, 0.85f, 1f)
            shadowElevation = 10.dp.toPx() * sin(go * PI.toFloat())
        }
    ) {
        if (spot.faceUp) CardFace(card.card, Modifier.fillMaxSize()) else CardBack(Modifier.fillMaxSize())
    }
    Canvas(Modifier.fillMaxSize()) {
        // 着いた所がひと光りする（手札のそのカード、またはデッキの札）。
        val ring = seg(play.progress.value, land, 1f)
        if (ring > 0f && ring < 1f) {
            val pad = 8.dp.toPx() * easeOut(ring)
            drawRoundRect(
                Glint,
                Offset(to.left - pad, to.top - pad),
                Size(to.width + pad * 2, to.height + pad * 2),
                CornerRadius(6.dp.toPx()),
                style = strokeOf(3.dp.toPx() * (1f - ring) + 1f),
                alpha = 1f - ring
            )
        }
    }
}

// ---------------------------------------------------------------------------
// ダメージ・回復：LP の欄が光り、数字が浮かぶ。
// ---------------------------------------------------------------------------

/** プレイヤーの欄の角の丸み（欄の形は MaterialTheme.shapes.small）。 */
private val PANEL_CORNER = 10.dp

/** 大きなダメージで、画面の縁だけを赤く染める筆（中央は透明のまま。盤面もカードも数字も読める）。 */
private fun edgeVignette(size: Size): Brush = Brush.radialGradient(
    0f to Color.Transparent,
    0.62f to Color.Transparent,
    1f to Danger,
    center = Offset(size.width / 2, size.height / 2),
    radius = max(size.width, size.height) * 0.72f
)

@Composable
private fun LifeFx(fx: DuelFx, play: FxPlay, damage: Boolean) {
    val area = play.to ?: return
    val color = if (damage) Danger else Boost
    // 数字は小さくても、とどめの一撃は重く見せる（音と振動と同じ決まり）。
    val big = damage && isBigHit(play.signal)
    val bright = remember(damage) { color.lighten(if (damage) 0.2f else 0.3f) }
    // 光らせるのは、プレイヤーの欄そのものの形。
    val panel = remember(play) { play.signal.playerIndex?.let { fx.anchorOf(Anchor.panel(it)) } ?: area }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val vignette = remember(full, big) { if (big) edgeVignette(full) else null }
        Canvas(Modifier.fillMaxSize()) {
            val t = play.progress.value
            if (vignette != null) {
                // 当たった1〜2コマだけ全体を白く、そのあと縁だけを赤く。
                val pop = 1f - seg(t, 0f, 0.06f)
                if (pop > 0f) drawRect(Color.White, alpha = 0.12f * pop)
                drawRect(vignette, alpha = envelope(t, 0.05f, 0.3f) * 0.5f)
            }
            // 欄は一瞬だけ染めて、あとは縁の光で残す。塗ったままにすると、数えている最中のライフの数字まで染まって読みにくい。
            // 欄が揺れている間は、光も一緒に揺らす。
            val shake = play.signal.playerIndex?.let { fx.panelShake(it) * density * 0.5f } ?: 0f
            val round = CornerRadius(PANEL_CORNER.toPx())
            translate(left = shake) {
                val fill = 1f - easeOut(seg(t, 0f, if (damage) 0.26f else 0.4f))
                if (fill > 0f) drawRoundRect(color, panel.topLeft, panel.size, round, alpha = (if (damage) 0.6f else 0.4f) * fill)
                val rim = 1f - easeInOut(seg(t, 0.15f, 0.85f))
                if (rim > 0f) {
                    val wide = 5.dp.toPx()
                    drawRoundRect(
                        color, Offset(panel.left - wide / 2, panel.top - wide / 2), Size(panel.width + wide, panel.height + wide),
                        CornerRadius(round.x + wide / 2), alpha = 0.4f * rim, style = strokeOf(wide)
                    )
                    drawRoundRect(bright, panel.topLeft, panel.size, round, alpha = rim, style = strokeOf(2.dp.toPx()))
                }
            }
            if (damage) sparks(area.center, area.height * 1.6f, seg(t, 0f, 0.6f), bright, if (big) 18 else 10, play.signal.id)
            else rising(area.center, area.width * 0.5f, t, bright, 18, play.signal.id)
        }

        // 浮かぶ数字。上の欄なら盤面の側（下）へ、下の欄なら上へ浮かせて、画面の外に出さない。
        // 続けて受けたときは、先の数字と重ならないよう横へずらす。
        val density = LocalDensity.current
        val downward = area.center.y < full.height / 2f
        val at = remember(play, full) {
            with(density) {
                Offset(area.center.x + 64.dp.toPx() * play.lane, if (downward) area.bottom + 2.dp.toPx() else area.top - 46.dp.toPx())
            }
        }
        AtPointWithin(
            at, full.width, grow = 1.3f,
            Modifier.graphicsLayer {
                val t = play.progress.value
                // 同じ欄に次の数字が出たら、こちらは小さくなりながら消える（薄く残すと、新しい数字の後ろに透けて読みにくい）。
                val fold = fx.numberFold(play)
                // ふくらんでから、ゆっくり元の大きさに落ち着く。
                val pop = if (t < 0.12f) 0.55f + 0.75f * easeOut(t / 0.12f) else 1.3f - 0.3f * easeInOut(seg(t, 0.12f, 0.4f))
                val s = pop * (1f - 0.2f * fold)
                scaleX = s
                scaleY = s
                val drift = 22.dp.toPx() * easeOut(seg(t, 0.1f, 1f))
                translationY = if (downward) drift else -drift
                alpha = min(1f, 0.35f + seg(t, 0f, 0.05f)) * (1f - seg(t, 0.74f, 1f)) * (1f - fold)
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
        ) {
            // 何の上に出ても読めるよう、濃い下地を敷く。
            Text(
                "${if (damage) "−" else "+"}${play.signal.amount}",
                fontSize = if (big) 36.sp else 28.sp,
                lineHeight = if (big) 42.sp else 34.sp,
                fontWeight = FontWeight.Black,
                color = bright,
                maxLines = 1,
                softWrap = false,
                style = TextStyle(shadow = Shadow(Color.Black, Offset(0f, 2f), 6f)),
                modifier = Modifier
                    .background(Ink0.copy(alpha = 0.86f), MaterialShapeSmall)
                    .border(1.dp, bright.copy(alpha = 0.6f), MaterialShapeSmall)
                    .padding(horizontal = 10.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// ターンの始まり：帯が盤面を横切る。
// ---------------------------------------------------------------------------

/** ターンの帯の「〇〇のターン」の、いつもの字の大きさ（sp）。 */
private const val TURN_TITLE_SP = 30f

@Composable
private fun TurnBanner(fx: DuelFx, play: FxPlay, state: GameState, bottomIndex: Int, hotseat: Boolean) {
    val playerIndex = play.signal.playerIndex ?: return
    // 2人で1台のときは、どちらの番も金色（どちらも端末を持つ人の番）。
    val mine = hotseat || playerIndex == bottomIndex
    val name = state.players.getOrNull(playerIndex)?.name.orEmpty()
    val color = if (mine) Gold else Danger
    val turn = play.signal.amount
    val band = remember(color) { bandBrush(color.darken(0.66f), color.darken(0.45f), fadeStart = true, fadeEnd = true) }
    val edge = remember(color) {
        Brush.horizontalGradient(listOf(Color.Transparent, color.lighten(0.3f), Color.Transparent))
    }

    // 帯が去りきる前に、最初の発動の帯が同じ場所へ入ってくることがある（CPU がすぐに魔法を発動したとき）。
    // 2つの帯の文字が重なって読めなくなるので、発動の帯が入ってきたら、こちらはすぐに場所を譲る（[DuelFx.bandFold]）。
    Canvas(Modifier.fillMaxSize()) {
        val t = play.progress.value
        drawRect(Color.Black, alpha = 0.45f * envelope(t, 0.12f, 0.8f) * (1f - fx.bandFold(play)))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        // 発動の帯と同じく、盤面の中央（フェイズの帯）に重ねる。層の真ん中に出すと、フェイズの帯から半分ずれて、
        // 「メイン1」や「〇〇のターン」の文字が、上の縁からのぞく。
        val centerY = play.to?.center?.y ?: (constraints.maxHeight * 0.5f)
        // 「〇〇のターン」は、画面の幅に入る大きさで出す。名前は8文字まで付けられ、いつもの大きさ（30sp）のままだと、
        // 幅 360dp の画面では「もうひとりの名前の…」と、肝心の「ターン」が切れた（レビュー RY-5）。
        // 大きさは帯が出るときに1度だけ決める（流れている間は測り直さない）。
        val title = "${name}のターン"
        val titleStyle = LocalTextStyle.current.merge(
            TextStyle(
                color = Color.White,
                fontSize = TURN_TITLE_SP.sp,
                fontWeight = FontWeight.Black,
                shadow = Shadow(color, Offset.Zero, 18f)
            )
        )
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val density = LocalDensity.current
        val titleSize = remember(title, constraints.maxWidth, density, titleStyle) {
            val natural = measurer.measure(title, titleStyle, maxLines = 1, softWrap = false, density = density).size.width
            // 両端に 16dp ずつ空ける。字の幅は大きさに比例するので、入る割合まで縮める（読める下限は 16sp）。
            val room = width - with(density) { 32.dp.toPx() }
            if (natural <= room) TURN_TITLE_SP else (TURN_TITLE_SP * room / natural * 0.98f).coerceAtLeast(16f)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(92.dp)
                .graphicsLayer {
                    val t = play.progress.value
                    translationY = centerY - size.height / 2f
                    val enter = easeOut(seg(t, 0f, 0.18f))
                    val leave = easeIn(seg(t, 0.78f, 1f))
                    translationX = -(1f - enter) * width + leave * width
                    alpha = 1f - fx.bandFold(play)
                }
                .background(band),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val line = at2x(3f)
                drawRect(edge, size = Size(size.width, line))
                drawRect(edge, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "TURN $turn",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = color.lighten(0.4f),
                    letterSpacing = 4.sp
                )
                Text(
                    title,
                    style = titleStyle.copy(fontSize = titleSize.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 場所が分からないときの代わり。
// ---------------------------------------------------------------------------

@Composable
private fun FallbackBurst(play: FxPlay, color: Color) {
    val at = play.to?.center ?: return
    Canvas(Modifier.fillMaxSize()) {
        sparks(at, at2x(70f), play.progress.value, color, 10, play.signal.id)
    }
}
