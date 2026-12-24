package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.ui.theme.*

// ===========================================================================
// 2人で1台を使うときの、端末を渡す覆い
// ===========================================================================
//
// 画面を見てよいのは、いま答える人だけ。手番が替わったときと、手番の途中で相手に問い合わせが出たときは、
// 盤面と手札を覆って「〇〇に渡してください」と出し、受け取った人がボタンを押すまで待つ。
// だれを待つかはコントローラが決める（DuelController.waitingFor）。ここは覆いの見た目だけを持つ。
//
// 覆いに書くのは、2人とも知っていてよいことだけ：だれに渡すか、いまのターンとフェイズ、お互いのライフ、
// ログ（2人が読むものとして書かれている）の直前の数行。「問い合わせがあるから渡す」のか「手番だから渡す」のかは
// 書かない（書き分けると、相手がいま何かを選べることが、渡す側に伝わってしまう）。
// 覆いが出ている間、盤面は組まない（覆いの下に手札や伏せカードを描いておかない）。

/** 覆いに出す、直前の出来事の行数。 */
private const val RECAP_LINES = 6

/**
 * 端末を渡す覆い。画面いっぱいに出す。
 *
 * [to] は受け取る人。[recap] は、その人が前に端末を手放してからのログの文（古い順。両方が読める文だけ）。
 * [ready] が false の間（盤面の演出がまだ終わっていない間）は、ボタンを押せない。
 * 画面のどこを触っても進まない。進むのは「受け取りました」のボタンだけ（渡している途中の手が当たっても進まないように）。
 * [onMenu] は左上の「メニュー」（デュエルをやめる入口）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandoverCover(
    to: PlayerState,
    state: GameState,
    recap: List<String>,
    ready: Boolean,
    onConfirm: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier
) {
    // 下地は最初のコマから塗りつぶす。文字だけを、あとからふわっと出す。
    val appear = remember(to.index) { Animatable(0f) }
    LaunchedEffect(to.index) { appear.animateTo(1f, tween(Motion.Base)) }

    Box(
        modifier
            .fillMaxSize()
            .background(Ink)
            // 覆いの下には何も通さない。
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .padding(horizontal = Space.xl, vertical = Space.lg)
                .graphicsLayer { alpha = appear.value },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.md)
        ) {
            // デュエルをやめる入口（端末の「戻る」と同じ）。渡している途中でも、やめることはできる。
            TextAction("メニュー", Modifier.align(Alignment.Start).flushStart(), onClick = onMenu)
            // 上の、送れる部分。文字が大きい端末や低い画面でも、下のボタンが押し出されないようにする。
            val scroll = rememberScrollState()
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollEdgeFade(scroll, Ink)
                    .verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.md, Alignment.CenterVertically)
            ) {
                PassMark(state.players[1 - to.index], to)
                EvenText(
                    "${to.name} に端末を渡してください",
                    style = MaterialTheme.typography.headlineSmall,
                    color = OnSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() }
                )
                // 1行に入らなければ、フェイズだけを次の行に送る（「（メインフェイ／ズ1）」と折れない）。
                FlowRow(horizontalArrangement = Arrangement.Center) {
                    listOf("ターン${state.turn}　${state.turnPlayer.name}のターン", "（${state.phase.label}）").forEach {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
                // お互いのライフ。1人に1行ずつ、名前を左、ライフを右にそろえて置く。2人ぶんを横1行に並べていたときは、
                // 名前が長い（8文字まで付けられる）と、2人目のライフが画面の外へ切れた（レビュー RY-4）。
                Column(
                    Modifier.width(IntrinsicSize.Max),
                    verticalArrangement = Arrangement.spacedBy(Space.xxs)
                ) {
                    state.players.forEach { player ->
                        val color = if (player === to) GoldBright else OnSurfaceVariant
                        Row(
                            Modifier
                                .fillMaxWidth()
                                // 名前とライフを、ひと続きで読み上げる。
                                .semantics(mergeDescendants = true) { },
                            horizontalArrangement = Arrangement.spacedBy(Space.lg)
                        ) {
                            Text(
                                player.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = color,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            // ライフは切らない（幅が足りなければ、名前の方を「…」で詰める）。
                            Text(
                                "LP ${player.life}",
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = color,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                if (recap.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(Surface1)
                            .padding(horizontal = Space.md, vertical = Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.xxs)
                    ) {
                        Text(
                            "直前の出来事",
                            style = MaterialTheme.typography.labelMedium,
                            color = OnSurfaceMuted
                        )
                        recap.takeLast(RECAP_LINES).forEach { line ->
                            EvenText(line, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant, maxLines = 2)
                        }
                    }
                }
            }
            EvenText(
                "${to.name} が受け取ってから押してください。",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceMuted,
                textAlign = TextAlign.Center
            )
            GoldButton(
                "${to.name}：受け取りました",
                Modifier.fillMaxWidth(),
                enabled = ready,
                onClick = onConfirm
            )
        }
    }
}

/** 「渡す人 → 受け取る人」の印。受け取る人を金色にする。 */
@Composable
private fun PassMark(from: PlayerState, to: PlayerState) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        Avatar(from.name, highlight = false)
        Icon(
            Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = null,
            tint = OnSurfaceMuted,
            modifier = Modifier.size(Dimens.icon)
        )
        Avatar(to.name, highlight = true)
    }
}

@Composable
private fun Avatar(name: String, highlight: Boolean) {
    Box(
        Modifier
            .size(if (highlight) 64.dp else 44.dp)
            .clip(CircleShape)
            .background(if (highlight) Gold else Surface2)
            .then(if (highlight) Modifier else Modifier.border(Dimens.hairline, OutlineVariant, CircleShape)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            name.take(2),
            style = if (highlight) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = if (highlight) OnGold else OnSurfaceVariant,
            maxLines = 1
        )
    }
}
