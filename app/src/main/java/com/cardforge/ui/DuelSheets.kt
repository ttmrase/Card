package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.audio.Sfx
import com.cardforge.game.CardInstance
import com.cardforge.game.GameState
import com.cardforge.game.LogEntry
import com.cardforge.game.LogKind
import com.cardforge.game.PlayerState
import com.cardforge.model.MasterData
import com.cardforge.model.ZoneType
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// ===========================================================================
// デュエルの画面から開くシートと窓：ログ・墓地などの中身・メニュー・決着
// ===========================================================================
//
// 下から出るシートは、盤面を見ながら決めるものには使わない（決定5）。ここで使うのは、読むだけのログと、
// 墓地・除外ゾーンの中身だけ。

// ---------------------------------------------------------------------------
// ログ
// ---------------------------------------------------------------------------

/** ログの行の種類の、短い呼び名。説明だけの行（NOTE）には付けない。 */
private fun kindLabel(kind: LogKind): String? = when (kind) {
    LogKind.TURN -> "ターン"
    LogKind.PHASE -> "フェイズ"
    LogKind.DRAW -> "ドロー"
    LogKind.SUMMON -> "召喚"
    LogKind.SET -> "セット"
    LogKind.POSITION -> "表示形式"
    LogKind.ACTIVATE -> "発動"
    LogKind.COST -> "コスト"
    LogKind.NEGATE -> "無効"
    LogKind.ATTACK -> "攻撃"
    LogKind.BATTLE -> "戦闘"
    LogKind.DAMAGE -> "ダメージ"
    LogKind.RECOVER -> "回復"
    LogKind.MOVE -> "移動"
    LogKind.STAT -> "攻守"
    LogKind.COUNTER -> "カウンター"
    LogKind.RULE -> "決まり"
    LogKind.REVEAL -> "公開"
    LogKind.RESULT -> "決着"
    LogKind.NOTE -> null
}

/** ターンの始まりの行（「── ターン3：あなたのターン ──」）か。ログの中の見出しにする。 */
private fun isTurnHeader(entry: LogEntry): Boolean = entry.kind == LogKind.TURN && entry.text.startsWith("──")

/**
 * デュエルのログ。ターンごとに見出しで区切り、古い順に並べて、開いたときはいちばん新しい行を見せる。
 *
 * - 行の左の色は、その行の主語のプレイヤー（[bottomIndex] の人は金、相手は赤み、どちらでもない行は無色）。
 * - 行の右には、その行に出てくるカードの小さな絵を出す。押すとカードの中身が開く。出すのは、見ている人
 *   （[viewer]。2人とも見ているなら null）に名前を見せてよいカードだけ（決定14）。AI 戦では、文では伏せてある
 *   自分のセットしたカードも、ここから確かめられる。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DuelLogSheet(
    state: GameState,
    viewer: Int?,
    bottomIndex: Int,
    onOpenCard: (CardInstance) -> Unit,
    onDismiss: () -> Unit
) {
    val entries = state.logEntries
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (entries.size - 1).coerceAtLeast(0))
    // 開いている間に行が増えたら、新しい行へ送る。
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) list.scrollToItem(entries.size - 1)
    }
    AppSheet(
        onDismiss = onDismiss,
        title = "デュエルログ",
        subtitle = "古い順です。下がいちばん新しい出来事です。",
        scrollable = false,
        contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.sm),
        bottomAction = { close -> OutlineButton("閉じる", Modifier.weight(1f)) { close() } }
    ) {
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth(),
            state = list,
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            entries.forEach { entry ->
                if (isTurnHeader(entry)) {
                    stickyHeader(key = "h${entry.seq}") { LogTurnHeader(entry) }
                } else {
                    item(key = entry.seq) { LogRow(entry, viewer, bottomIndex, onOpenCard) }
                }
            }
        }
    }
}

@Composable
private fun LogTurnHeader(entry: LogEntry) {
    Text(
        entry.text.trim('─', ' '),
        style = MaterialTheme.typography.titleSmall,
        color = GoldBright,
        modifier = Modifier
            .fillMaxWidth()
            .background(Surface1)
            .padding(vertical = Space.xs)
            .semantics { heading() }
    )
}

@Composable
private fun LogRow(entry: LogEntry, viewer: Int?, bottomIndex: Int, onOpenCard: (CardInstance) -> Unit) {
    val bar = when (entry.actor) {
        null -> Color.Transparent
        bottomIndex -> Gold
        else -> Danger
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraSmall)
            .background(Surface2.copy(alpha = 0.6f)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(28.dp)
                .background(bar, RoundedCornerShape(2.dp))
        )
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = Space.sm, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(Space.xxs)
        ) {
            kindLabel(entry.kind)?.let { label ->
                Text(label, style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted, maxLines = 1)
            }
            EvenText(entry.text, style = MaterialTheme.typography.bodySmall, color = OnSurface)
        }
        // その行のカード。見ている人に名前を見せてよいものだけ。
        val cards = remember(entry, viewer) { entry.cardsShownTo(viewer).take(3) }
        cards.forEach { card ->
            CardThumb(
                card.card,
                ThumbSize.S,
                Modifier
                    .padding(end = Space.xs, top = Space.xs, bottom = Space.xs)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .clickable(onClickLabel = "詳細を表示", role = Role.Button) { onOpenCard(card) }
                    .semantics { contentDescription = "「${card.card.name}」を見る" }
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 墓地・除外ゾーンの中身
// ---------------------------------------------------------------------------

/**
 * 墓地か除外ゾーンの中身。新しく置かれたカードが上に来る。行を押すと [onSelect]（盤面の側でカードの欄を開く。
 * 【場所】に墓地を指定した効果は、そこから発動できる）。[usable] に入っているカードには「発動できる」の札を付ける。
 */
@Composable
internal fun ZoneSheet(
    player: PlayerState,
    zone: ZoneType,
    master: MasterData,
    usable: Set<CardInstance>,
    onSelect: (CardInstance) -> Unit,
    onDismiss: () -> Unit
) {
    val cards = if (zone == ZoneType.BANISHED) player.banished else player.graveyard
    val name = if (zone == ZoneType.BANISHED) "除外ゾーン" else "墓地"
    AppSheet(
        onDismiss = onDismiss,
        title = "${player.name}の$name",
        subtitle = if (cards.isEmpty()) null else "${cards.size}枚。上が新しく置かれたカードです。",
        scrollable = false,
        // 行（ListRow）は自分の中に 12dp の余白を持つので、その分だけ外へ出して、絵の左の端を題とそろえる。
        contentPadding = PaddingValues(start = Space.xs, end = Space.xs, bottom = Space.sm),
        bottomAction = { close -> OutlineButton("閉じる", Modifier.weight(1f)) { close() } }
    ) { close ->
        if (cards.isEmpty()) {
            Text(
                "カードがありません。",
                style = MaterialTheme.typography.bodyMedium,
                color = OnSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.md, vertical = Space.lg)
            )
        } else {
            LazyColumn(
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                // 同じカードが2度入っていても、行の鍵が重ならないようにする。
                items(cards.asReversed().distinct(), key = { it.uid }) { card ->
                    ListRow(
                        title = card.card.name,
                        supportingContent = { CardSummaryText(EffectTextRenderer.summary(card.card, master)) },
                        leading = { CardThumb(card.card, ThumbSize.M) },
                        tags = if (usable.any { it === card }) {
                            { Tag("発動できる", color = Gold) }
                        } else null,
                        onClickLabel = "カードを見る",
                        onClick = {
                            close()
                            onSelect(card)
                        }
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// メニュー（降参・終了）
// ---------------------------------------------------------------------------

/**
 * デュエルのメニュー。左上の矢印か、端末の「戻る」で開く。
 *
 * - 降参する：その場で負けにして、決着の画面（「もう一度」ができる）へ。[onConcede] が null なら出さない
 *   （だれが端末を持っているか決まっていない間）。押すと、もう一度確かめてから降参する。
 * - デュエルを終了する：決着をつけずに前の画面へ戻る。
 * - [strictHandover] と [onStrictHandover]（2人対戦のときだけ渡す）：相手が何も発動できないときにも端末を渡すか。
 * - 外側を押す・「戻る」・「キャンセル」は、何もせずにデュエルへ戻る。
 */
@Composable
internal fun DuelMenuDialog(
    onDismiss: () -> Unit,
    onExit: () -> Unit,
    onConcede: (() -> Unit)?,
    onOpenHelp: (() -> Unit)?,
    strictHandover: Boolean = false,
    onStrictHandover: ((Boolean) -> Unit)? = null
) {
    AppDialog(
        title = "デュエルのメニュー",
        onDismiss = onDismiss,
        buttons = {
            if (onOpenHelp != null) {
                OutlineButton("遊び方を見る", Modifier.fillMaxWidth()) {
                    onDismiss()
                    onOpenHelp()
                }
            }
            if (onConcede != null) {
                OutlineButton("降参する", Modifier.fillMaxWidth()) {
                    onDismiss()
                    onConcede()
                }
            }
            DangerButton("デュエルを終了する", Modifier.fillMaxWidth(), onClick = onExit)
            TextAction("キャンセル", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    ) {
        if (onStrictHandover != null) {
            // 設定のシートの同じ名前の行と、同じ1つの設定（どちらで切り替えても、もう一方に出る）。
            // 名前と説明は、設定のシートと同じ言い方にする（別の設定が2つあるように見えないように）。
            LabeledSwitch(
                "応答の機会ごとに、必ず渡す",
                strictHandover,
                supporting = "相手に応答できるカードが無くても渡します。伏せカードや手札を読まれなくなる代わりに、" +
                    "渡す回数が5倍ほどに増えます。設定の同じ項目と連動します。",
                onCheckedChange = onStrictHandover
            )
        }
        if (onConcede != null) EvenText("降参：このデュエルを負けにして、結果を出します。")
        EvenText("終了：デュエルを中断して戻ります。結果は残りません。")
    }
}

// ---------------------------------------------------------------------------
// 決着
// ---------------------------------------------------------------------------

/**
 * 決着の画面の「出かた」：決着の音と振動をもう出したか、出てくる動きがどこまで進んだか。
 *
 * 決着の画面は、「盤面を見る」の間は画面から外れ、「結果に戻る」で作り直される。出かたを画面の中で持っていると、
 * 戻るたびに決着の音と振動が鳴り、出てくる動き（1.4秒）も最初からになった（最後の盤面を3回見ると、敗北の音を
 * 4回聞く：レビュー RY-2）。デュエルごとに1つ作って [DuelResult] に渡す。
 */
@Stable
internal class ResultEntrance {
    /** 出てくる動きの進み（0〜1）。 */
    val progress = Animatable(0f)

    /** 決着の音と振動を、もう出したか。 */
    var announced: Boolean = false
}

/** 決着の画面が出てくる動きの長さ（ミリ秒）。 */
private const val RESULT_ENTRANCE_MS = 1400

/**
 * 決着の画面。勝ち負けと理由、何ターンかかったかを出す。
 * 「盤面を見る」で最後の盤面を、「ログを見る」で経過を確かめられる（[onPeek]・[onShowLog]）。
 * [entrance] は出かたの進み具合。同じものを渡し続ければ、画面を作り直しても、音・振動・出てくる動きは1度だけ。
 */
@Composable
internal fun DuelResult(
    state: GameState,
    bottomIndex: Int,
    versusAi: Boolean,
    onRematch: () -> Unit,
    onExit: () -> Unit,
    onPeek: () -> Unit,
    onShowLog: () -> Unit,
    entrance: ResultEntrance = remember { ResultEntrance() }
) {
    val winner = state.winnerIndex
    val won = winner == bottomIndex
    val title = when {
        winner == null -> "引き分け"
        !versusAi -> "${state.players[winner].name}の勝利"
        won -> "勝利"
        else -> "敗北"
    }
    val color = when {
        winner == null -> Accent
        !versusAi || won -> Gold
        else -> Danger
    }
    val progress = entrance.progress
    val feedback = LocalFeedback.current
    LaunchedEffect(entrance) {
        if (!entrance.announced) {
            entrance.announced = true
            // 決着の音。2人で遊ぶときは、どちらが勝っても勝利の音にする。引き分けは敗北の側。
            if (winner != null && (!versusAi || won)) feedback.both(Sfx.VICTORY, Haptic.CONFIRM)
            else feedback.both(Sfx.DEFEAT, Haptic.REJECT)
        }
        // 出てくる途中で盤面を見に行っていたら、残りの分だけ続ける（出きっていれば、何も動かさない）。
        val left = 1f - progress.value
        if (left > 0f) progress.animateTo(1f, tween((RESULT_ENTRANCE_MS * left).toInt().coerceAtLeast(1)))
    }
    // 理由はエンジンが決着のときに書いたもの（「CPUのライフが0になった」「あなたが降参した」）。
    // 無ければ、ログの「〜。勝者: 〜」の前半を使う。
    val reason = state.outcome?.text
        ?: state.log.lastOrNull { it.contains("勝者:") }?.substringBefore("。")

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = (progress.value * 3f).coerceAtMost(1f) }
            // 盤面は、形がうっすら分かるところまで沈める。もっと透かすと、ボタンや文の後ろに、カードの数字や
            // 「〇〇のターン」の字が重なって読みにくい（盤面は「盤面を見る」で見られる）。
            .background(Ink0.copy(alpha = 0.95f))
            // 下の盤面を触らせない。押した跡（波紋）は出さない（画面全体が明るくなってしまう）。
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val t = progress.value
            val center = Offset(size.width / 2, size.height * 0.36f)
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = 0.45f * t), Color.Transparent), center, size.minDimension * 0.6f),
                size.minDimension * 0.6f,
                center
            )
            // 勝ったときは光の粒を散らす。
            if (color != Danger) {
                val rng = java.util.Random(42)
                repeat(40) {
                    val angle = rng.nextFloat() * 2 * PI
                    val speed = 0.3f + rng.nextFloat() * 0.7f
                    val d = size.minDimension * 0.55f * speed * (1f - (1f - t) * (1f - t))
                    val p = center + Offset((cos(angle) * d).toFloat(), (sin(angle) * d).toFloat() + 90f * t * t)
                    drawCircle(
                        (if (it % 3 == 0) Color.White else color).copy(alpha = (1f - t * 0.7f)),
                        2f + rng.nextFloat() * 4f,
                        p
                    )
                }
            }
        }
        Column(
            Modifier
                .widthIn(max = 360.dp)
                .padding(horizontal = Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.sm),
                modifier = Modifier.graphicsLayer {
                    val t = (progress.value / 0.35f).coerceAtMost(1f)
                    val s = 1.4f - 0.4f * (1f - (1f - t) * (1f - t))
                    scaleX = s
                    scaleY = s
                }
            ) {
                Text(
                    if (winner == null) "DRAW" else if (!versusAi || won) "VICTORY" else "DEFEAT",
                    style = MaterialTheme.typography.labelLarge,
                    color = textVariantOf(color),
                    letterSpacing = 6.sp
                )
                Text(
                    title,
                    style = (if (versusAi) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineLarge)
                        .copy(shadow = Shadow(color, Offset.Zero, 28f)),
                    color = OnSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
            }
            if (!reason.isNullOrBlank()) {
                EvenText(
                    "$reason。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Text("ターン ${state.turn}", style = MaterialTheme.typography.labelMedium, color = OnSurfaceMuted)
            Spacer(Modifier.height(Space.sm))
            GoldButton("もう一度", Modifier.fillMaxWidth(), onClick = onRematch)
            OutlineButton("戻る", Modifier.fillMaxWidth(), onClick = onExit)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                TextAction("盤面を見る", Modifier.weight(1f), onClick = onPeek)
                TextAction("ログを見る", Modifier.weight(1f), onClick = onShowLog)
            }
        }
    }
}

/** 決着のあと、盤面を見ている間に出す帯。押すと決着の画面へ戻る。 */
@Composable
internal fun ResultPeekBar(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(Surface2)
            // 盤面に重ねるほかの欄（DuelPanel）と同じ縁。
            .border(Dimens.hairline, Outline.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
            .padding(horizontal = Space.md, vertical = Space.sm)
            .defaultMinSize(minHeight = Dimens.button),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md)
    ) {
        EvenText(
            "デュエルは終わりました。",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = OnSurfaceVariant
        )
        PrimaryButton("結果に戻る", onClick = onBack)
    }
}
