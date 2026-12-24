package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.game.PlayerState
import com.cardforge.model.DeckRules
import com.cardforge.model.Phase
import com.cardforge.model.ZoneType
import com.cardforge.ui.theme.*
import kotlinx.coroutines.flow.first

// ===========================================================================
// デュエルの盤面の部品：プレイヤーの欄・手札・中央の帯
// ===========================================================================
//
// 盤面の文字は DuelType の段階だけを使う。盤面は呼ぶ側が CappedFontScale(1.15f) で囲むので、
// 端末の文字を大きくしていても、欄や帯から文字がはみ出さない。

/** カードの縦横比（幅 ÷ 高さ）。 */
const val CARD_ASPECT = 0.72f

/** レイアウトの位置をウィンドウ上の四角形にする。 */
fun LayoutCoordinates.windowRect(): Rect = Rect(positionInWindow(), size.toSize())

/** 盤面のカード枠の種類。空き枠に描く目印を変える。 */
enum class SlotKind { MONSTER, SPELL_TRAP }

// ---------------------------------------------------------------------------
// プレイヤーの欄
// ---------------------------------------------------------------------------

/**
 * プレイヤー1人の欄：名前・ライフ・デッキ／墓地／除外の枚数。
 *
 * - 名前は、1行に入らなければ小さい字で2行に分けて、最後まで出す（[PlayerName]）。
 * - 墓地と除外は押すと中身が開く（[onOpenZone]）。押せる範囲は 44dp 以上を取る。
 * - [summonsLeft] は通常召喚の残り回数。その人の番のときだけ渡す（null なら出さない）。
 * - [statusCount] は、その人にいま掛かっている効果（「〜できない」など）の数。1つ以上あれば印を出し、
 *   名前のあたりを押すと [onOpenStatus] で中身を見られる。
 * - [graveUsable] は、墓地に、いま発動できるカードがあるか。あれば墓地の札を金色に光らせる（開かないと気付けないため）。
 * - [onDirectAttack] は、攻撃の相手を選んでいて、このプレイヤーに直接攻撃できるときだけ渡す。欄が赤く縁取られ、
 *   名前とライフのあたりを押すと直接攻撃になる（相手そのものを押して攻撃する、という分かりやすさのため）。
 */
@Composable
fun PlayerPanel(
    player: PlayerState,
    isTurnPlayer: Boolean,
    thinking: Boolean,
    fx: DuelFx,
    onOpenZone: (PlayerState, ZoneType) -> Unit,
    modifier: Modifier = Modifier,
    summonsLeft: Int? = null,
    statusCount: Int = 0,
    onOpenStatus: (() -> Unit)? = null,
    graveUsable: Boolean = false,
    onDirectAttack: (() -> Unit)? = null
) {
    val index = player.index
    // 数え下げの長さも、設定の「演出の速さ」に合わせる（ダメージの数字が消えたあとまで数え続けないように）。
    // 数えている間の値は、数字（[LifeNumber]）と残量の棒が、描画の段階でだけ読む（数えている間、何も組み立て直さない）。
    val life = animateIntAsState(fx.shownLife(index), tween((700 / fx.pace).toInt()), label = "life")
    val shape = MaterialTheme.shapes.small
    // 注記（「召喚 あと1」「考え中…」）の場所。注記が無いときも空けておく（下の、残量の棒の説明）。
    val noteRoom = rememberNoteRoom()

    Row(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { fx.anchor(Anchor.panel(index), it.windowRect()) }
            // 揺れの量は密度 2 の画面での px。画面の細かさに合わせる（細かい画面で、揺れが小さくならないように）。
            .graphicsLayer { translationX = fx.panelShake(index) * density * 0.5f }
            .clip(shape)
            .background(if (isTurnPlayer) Surface2 else Surface1)
            .border(
                if (isTurnPlayer || onDirectAttack != null) 1.5.dp else Dimens.hairline,
                when {
                    onDirectAttack != null -> MarkTarget
                    isTurnPlayer -> Gold
                    else -> OutlineVariant
                },
                shape
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 名前とライフ。掛かっている効果があれば、ここを押して確かめられる。
        Row(
            Modifier
                .weight(1f)
                .then(
                    when {
                        onDirectAttack != null -> Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .clickable(onClickLabel = "直接攻撃する", role = Role.Button, onClick = onDirectAttack)

                        onOpenStatus != null && statusCount > 0 -> Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .clickable(onClickLabel = "掛かっている効果を見る", role = Role.Button, onClick = onOpenStatus)

                        else -> Modifier
                    }
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 手番のときは金色。2人対戦の「1P」「2P」は数字で見分けられる。
            PlayerInitial(
                player.name,
                background = if (isTurnPlayer) Gold else Surface3,
                color = if (isTurnPlayer) OnGold else OnSurface
            )
            Column(
                Modifier
                    .weight(1f)
                    .onGloballyPositioned { fx.anchor(Anchor.lp(index), it.windowRect()) },
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayerName(
                        player.name,
                        color = if (isTurnPlayer) GoldBright else OnSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text("LP ", style = DuelType.BoardLabel, color = OnSurfaceMuted, maxLines = 1)
                    LifeNumber(life, fx.shownLife(index))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // LP の残り。長さは、注記が出ていてもいなくても、2人とも同じにする。注記の分だけ棒を縮めていたときは、
                    // 同じ 8000 でも番の側の棒が半分ほどの長さになり、番が替わるたび、CPU が考え始めるたびに伸び縮みして、
                    // ライフが減ったように見えた。
                    Canvas(
                        Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(Pill)
                    ) {
                        val round = CornerRadius(size.height, size.height)
                        drawRoundRect(Color.White, cornerRadius = round, alpha = 0.08f)
                        // 残量は、棒いっぱいの塗りを、残りの割合まで左へずらして見せる（数えている間、塗りを作り直さない）。
                        // 右の端はいつも塗りの明るい側の丸い端で、左へ出た分は棒の形で切れる。割合の所で切って丸を足して
                        // いたときは、丸だけ色が明るく、棒の先に玉が付いて見えた。
                        val fraction = (life.value.toFloat() / DeckRules.STARTING_LIFE).coerceIn(0f, 1f)
                        val level = when {
                            fraction > 0.5f -> 0
                            fraction > 0.25f -> 1
                            else -> 2
                        }
                        val end = size.width * fraction
                        if (end > 0f) {
                            translate(left = end - size.width) { drawRoundRect(LifeBrushes[level], cornerRadius = round) }
                        }
                    }
                    Row(
                        // 高さも空けておく（CPU が考え始めると欄が 2dp 高くなり、盤面全体がそのたびに動いた）。
                        Modifier.defaultMinSize(minWidth = noteRoom.width, minHeight = noteRoom.height),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                    ) {
                        when {
                            thinking -> PanelNote("考え中…", AccentBright)
                            statusCount > 0 -> PanelNote("効果 $statusCount", GoldBright)
                        }
                        // 通常召喚がまだ残っているか。残っていれば金、使い切ったら沈める。
                        if (summonsLeft != null) {
                            PanelNote(
                                if (summonsLeft > 0) "召喚 あと$summonsLeft" else "召喚 済み",
                                if (summonsLeft > 0) GoldBright else OnSurfaceMuted
                            )
                        }
                    }
                }
            }
        }
        ZonePill(
            "デッキ", player.deck.size,
            Modifier.onGloballyPositioned { fx.anchor(Anchor.deck(index), it.windowRect()) }
        )
        ZonePill(
            "墓地", player.graveyard.size,
            Modifier.onGloballyPositioned { fx.anchor(Anchor.grave(index), it.windowRect()) },
            description = "${player.name}の墓地",
            marked = graveUsable,
            onClick = { onOpenZone(player, ZoneType.GRAVEYARD) }
        )
        ZonePill(
            "除外", player.banished.size,
            Modifier.onGloballyPositioned { fx.anchor(Anchor.banish(index), it.windowRect()) },
            description = "${player.name}の除外ゾーン",
            onClick = { onOpenZone(player, ZoneType.BANISHED) }
        )
    }
}

/** プレイヤーの、名前の頭文字の丸。盤面の欄と、攻撃の相手を選ぶ欄の「直接攻撃」に出す。 */
@Composable
internal fun PlayerInitial(name: String, background: Color, color: Color = OnSurface) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        Text(name.take(1), style = DuelType.BoardTitle, color = color, maxLines = 1)
    }
}

/** 名前を小さく出すときの字。盤面でいちばん小さい段を、名前らしく太くしたもの。 */
private val NameSmall = DuelType.BoardLabel.copy(fontWeight = FontWeight.Bold)

/**
 * プレイヤーの名前。欄の中の、ライフの数字の左に置く。
 *
 * 1行に入ればふつうの大きさで出す。入らなければ字を小さくし、それでも入らなければ2行に分ける（[fitName]）。
 * 幅 360dp の画面では、ライフと3つの札の左に残る名前の場所は4文字ぶんほどしか無い。名前は8文字まで付けられる
 * ので、「…」で切ると「もう…」「なが…」になり、頭の文字が同じ2人では欄の見分けが付かなかった（レビュー RY-5）。
 * ライフが5桁になって場所がさらに狭いときは3行まで使い、それでも入らないときだけ「…」で切る。
 * 読み上げと画面の文字として見える名前は、分ける前のまま。
 */
@Composable
private fun PlayerName(name: String, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val fit = remember(name, width, density) {
            fitName(name, width) { text, small ->
                measurer.measure(
                    text, if (small) NameSmall else DuelType.BoardTitle, maxLines = 1, softWrap = false, density = density
                ).size.width
            }
        }
        Text(
            fit.text,
            style = if (fit.small) NameSmall else DuelType.BoardTitle,
            color = color,
            maxLines = fit.lines,
            overflow = TextOverflow.Ellipsis,
            // 外側に付けた値が残るので、画面の文字（読み上げ・検索）は、行を分ける前の名前になる。
            modifier = Modifier.semantics { text = AnnotatedString(name) }
        )
    }
}

/** [fitName] が決めた、名前の出し方：出す文字（2行に分けたなら改行入り）、小さい字か、行数の上限。 */
internal data class NameFit(val text: String, val small: Boolean, val lines: Int)

/**
 * 名前 [name] を、幅 [maxWidth] の場所に収める出し方を決める。[widthOf] は、文字列を1行で置いたときの幅
 * （2つ目の引数が真なら、小さい字で）。幅の単位は [maxWidth] と同じ。
 *
 * 1. ふつうの字で1行に入れば、そのまま。
 * 2. 小さい字で1行に入れば、小さい字で1行。
 * 3. 入らなければ、小さい字で2行に分ける。分ける所は、2行のうち長い方がいちばん短くなる所
 *    （「ながいなまえの人」→「ながいな／まえの人」）。同じなら、1行目を長くする。
 * 4. 2行でも入らなければ、分けずに3行まで使う（幅で折り返す。入らない分は、呼ぶ側が「…」で切る）。
 */
internal fun fitName(name: String, maxWidth: Int, widthOf: (String, Boolean) -> Int): NameFit {
    if (widthOf(name, false) <= maxWidth) return NameFit(name, small = false, lines = 1)
    if (widthOf(name, true) <= maxWidth) return NameFit(name, small = true, lines = 1)
    // 分けられる所。文字の途中（サロゲートペアの間）では分けない。
    val cuts = ArrayList<Int>()
    var at = 0
    while (at < name.length) {
        at = name.offsetByCodePoints(at, 1)
        if (at < name.length) cuts += at
    }
    var best = -1
    var bestWidth = Int.MAX_VALUE
    for (cut in cuts) {
        val first = name.substring(0, cut).trimEnd()
        val second = name.substring(cut).trimStart()
        if (first.isEmpty() || second.isEmpty()) continue
        val widest = maxOf(widthOf(first, true), widthOf(second, true))
        // 同じ幅なら、あとの方（1行目が長くなる方）を取る。
        if (widest <= bestWidth) {
            bestWidth = widest
            best = cut
        }
    }
    if (best < 0) return NameFit(name, small = true, lines = 1)
    if (bestWidth > maxWidth) return NameFit(name, small = true, lines = 3)
    return NameFit(name.substring(0, best).trimEnd() + "\n" + name.substring(best).trimStart(), small = true, lines = 2)
}

/** ライフの残量の棒の塗り（多い・半分以下・4分の1以下）。 */
private val LifeBrushes = listOf(LpHigh, LpMid, LpLow).map { Brush.horizontalGradient(listOf(it.darken(0.2f), it.lighten(0.2f))) }

/**
 * ライフの数字。数え上げ・数え下げの間の値（[life]）は、描画の段階でだけ読む。
 *
 * 文字として置く（Text）と、数字が変わるたびに、つまり数えている間は毎コマ、この数字を組み立て直すことになる
 * （ダメージの演出のいちばん忙しい 0.7 秒）。0〜9 の字の形を始めに1度だけ測っておき、いまの値の桁を、その字で
 * 右から並べて描く。描くときには物を作らない（桁は割り算で取り出す）。
 *
 * [target] は数え終わりの値。置き場の幅と、読み上げ・画面の文字として見える値は、こちらで決める
 * （数えている途中の値を読み上げても意味が無い）。
 */
@Composable
private fun LifeNumber(life: State<Int>, target: Int) {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    // 数えている間は、前の値と数え終わりの値の、桁の多い方の幅にしておく（10000 → 9200 で、途中の5桁が欠けない）。
    var settled by remember { mutableIntStateOf(target) }
    LaunchedEffect(target) {
        snapshotFlow { life.value == target }.first { it }
        settled = target
    }
    val digits = maxOf(digitCount(settled), digitCount(target))
    // 5桁からは、4桁ぶんの幅に収まる段の字にする。同じ大きさのままだと、左の名前が押されてもう1行折れ、欄が高くなって、
    // ライフが 10000 を越えた瞬間に盤面全体が動いた。
    val wide = MaterialTheme.typography.titleMedium
    val style = remember(digits, wide) {
        when {
            digits <= 4 -> DuelType.Lp
            digits == 5 -> wide.numeral()
            else -> DuelType.BoardCount.numeral()
        }.copy(color = OnSurface)
    }
    val glyphs = remember(measurer, density, style) {
        Array(10) { digit -> measurer.measure(digit.toString(), style, maxLines = 1, softWrap = false, density = density) }
    }
    val digitWidth = remember(glyphs) { glyphs.maxOf { it.size.width } }
    // 行の高さは、どの桁数でも同じ。
    val height = with(density) { DuelType.Lp.lineHeight.roundToPx() }
    Box(
        Modifier
            .size(with(density) { (digitWidth * digits).toDp() }, with(density) { height.toDp() })
            .semantics { text = AnnotatedString(target.toString()) }
            .drawBehind {
                var value = life.value.coerceAtLeast(0)
                var x = size.width - digitWidth
                do {
                    val glyph = glyphs[value % 10]
                    drawText(glyph, topLeft = Offset(x + (digitWidth - glyph.size.width) / 2f, (size.height - glyph.size.height) / 2f))
                    value /= 10
                    x -= digitWidth
                } while (value > 0)
            }
    )
}

/** 10進での桁の数（0 以下は 1 桁として数える）。 */
private fun digitCount(value: Int): Int {
    var n = 1
    var v = value
    while (v >= 10) {
        v /= 10
        n++
    }
    return n
}

/** 注記の場所の大きさ。いつもの注記のうち、いちばん長いもの（「召喚 あと1」）が入る幅と、1行の高さ。 */
@Composable
private fun rememberNoteRoom(): DpSize {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    return remember(measurer, density) {
        val note = measurer.measure("召喚 あと1", DuelType.BoardLabel, maxLines = 1, softWrap = false, density = density)
        with(density) { DpSize(note.size.width.toDp(), note.size.height.toDp()) }
    }
}

/** 欄の中の小さな注記（「考え中…」「召喚 あと1」）。 */
@Composable
private fun PanelNote(text: String, color: Color) {
    Text(text, style = DuelType.BoardLabel, color = color, maxLines = 1, softWrap = false)
}

/**
 * デッキ・墓地・除外の枚数。[onClick] があれば押せる（見出しを金色にして、押せることを示す）。
 * [marked] なら、中に使えるカードがある印として、金色で縁取って塗る。
 */
@Composable
private fun ZonePill(
    label: String,
    count: Int,
    modifier: Modifier = Modifier,
    description: String? = null,
    marked: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Column(
        modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(if (marked) GoldContainer else Color.White.copy(alpha = 0.05f))
            .then(
                if (onClick != null) {
                    Modifier
                        .border(
                            if (marked) 1.5.dp else Dimens.hairline,
                            if (marked) Gold else GoldDeep.copy(alpha = 0.5f),
                            MaterialTheme.shapes.extraSmall
                        )
                        .clickable(onClickLabel = "中身を見る", role = Role.Button, onClick = onClick)
                        .semantics { if (description != null) contentDescription = "$description ${count}枚" }
                } else Modifier
            )
            .padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            label,
            style = DuelType.BoardLabel,
            color = if (onClick != null) GoldBright else OnSurfaceMuted,
            maxLines = 1,
            softWrap = false
        )
        Text(count.toString(), style = DuelType.BoardCount, color = OnSurface, maxLines = 1, softWrap = false)
    }
}

// ---------------------------------------------------------------------------
// 手札
// ---------------------------------------------------------------------------

/**
 * 相手の手札。裏向きに重ねて並べ、公開されたカードだけ表にする。枚数は数字でも出す。
 * [concealAll] を立てると、公開中のカードも裏で描く（端末を渡している途中に使う）。
 *
 * [trailing] を渡すと、手札を行の左に寄せ、右側をその中身（直前の出来事の字幕）の場所にする。
 * 字幕を手札の上に重ねると、手札から伏せる・手札に加える・手札から捨てる、といった、ちょうど字幕が出る出来事の
 * 起きている場所が隠れてしまう。行を分け合えば、どちらも隠れない。
 */
@Composable
fun OpponentHand(
    player: PlayerState,
    turn: Int,
    fx: DuelFx,
    onInspect: (CardInstance) -> Unit,
    modifier: Modifier = Modifier,
    concealAll: Boolean = false,
    trailing: (@Composable BoxScope.() -> Unit)? = null
) {
    if (trailing == null) {
        Row(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) { OpponentHandCards(player, turn, fx, onInspect, concealAll) }
    } else {
        Row(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(HAND_SHARE),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { OpponentHandCards(player, turn, fx, onInspect, concealAll) }
            Box(Modifier.weight(CAPTION_SHARE), contentAlignment = Alignment.CenterEnd, content = trailing)
        }
    }
}

/**
 * 相手の手札の行の分け方：手札と、右側の字幕の場所。字幕は、「破壊　「カードの名前」」がたいてい1行で入る幅
 * （入らない字幕は2行に組む）。前は 1 対 1.9 で、手札が10枚を越えると、裏面が数えられないほど詰まっていた。
 */
internal const val HAND_SHARE = 1f
internal const val CAPTION_SHARE = 1.25f

/** 相手の手札の、重ねた裏面と枚数。 */
@Composable
private fun RowScope.OpponentHandCards(
    player: PlayerState,
    turn: Int,
    fx: DuelFx,
    onInspect: (CardInstance) -> Unit,
    concealAll: Boolean
) {
    // 傾けたカードの角が、画面の端の余白（プレイヤーの欄の縁）からはみ出さないだけ、内側に置く。
    BoxWithConstraints(
        Modifier
            .weight(1f, fill = false)
            .padding(horizontal = 3.dp)
    ) {
        val shown = player.hand.take(12)
        val cardW = 26.dp
        val cardH = cardW / CARD_ASPECT
        // 1枚ごとの傾き。枚数が増えても、扇の端から端までの傾きは FAN_SPREAD まで（10枚で端が 15 度近く傾き、
        // 扇ではなく束に見えていた）。
        val turn1 = if (shown.size <= 1) 0f else minOf(3f, FAN_SPREAD / (shown.size - 1))
        // 重ねる幅は、枚数が増えたら詰める（行からはみ出さないように）。
        val step = if (shown.size <= 1) 0.dp else min(17.dp, (maxWidth - cardW) / (shown.size - 1))
        // 重ねたあとの幅を自分の幅にする。こうしないと、行の中央に来ない（枚数が多いほど左へ寄っていた）。
        Box(
            Modifier
                .size(width = cardW + step * (shown.size - 1).coerceAtLeast(0), height = cardH)
                // 演出の目印は、カードの並んでいる所（行の全体ではなく）。手札へ飛ぶカードが、行の真ん中の
                // 何も無い所へ着かないようにする。
                .onGloballyPositioned { fx.anchor(Anchor.hand(player.index), it.windowRect()) }
        ) {
            // 手札が無いときは、カード1枚ぶんの枠だけを描く（枚数の字だけが、行の途中に浮いて見えないように）。
            if (shown.isEmpty()) {
                Box(
                    Modifier
                        .matchParentSize()
                        .border(Dimens.hairline, Outline.copy(alpha = 0.45f), FaceShape)
                )
            }
            shown.forEachIndexed { i, card ->
                val revealed = !concealAll && card.isRevealed(turn)
                key(card.uid) {
                    Box(
                        Modifier
                            .offset(x = step * i)
                            .size(cardW, cardH)
                            .onGloballyPositioned { fx.place(card, it.windowRect(), revealed, false) }
                            .graphicsLayer {
                                rotationZ = (i - (shown.size - 1) / 2f) * turn1
                                // 引いた・加えたカードは、演出が着くまで隠す（自分の手札と同じ）。
                                alpha = if (fx.isHidden(card)) 0f else 1f
                            }
                            .then(
                                if (revealed) Modifier.clickable(onClickLabel = "詳細を表示") { onInspect(card) }
                                else Modifier
                            )
                    ) {
                        if (revealed) CardFace(card.card, Modifier.fillMaxSize())
                        else CardBack(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
    // 重なった裏面は数えにくいので、枚数を数字でも出す。
    // 数は、デッキや墓地の枚数と同じ字にする（知りたいのは数の方）。
    val size = player.hand.size
    Text(
        remember(size) {
            buildAnnotatedString {
                append("手札 ")
                withStyle(DuelType.BoardCount.toSpanStyle().copy(color = OnSurface)) { append(size.toString()) }
            }
        },
        style = DuelType.BoardLabel.copy(lineHeight = DuelType.BoardCount.lineHeight),
        color = OnSurfaceVariant,
        maxLines = 1,
        softWrap = false
    )
}

/** 相手の手札の扇の、端から端までの傾きの上限（度）。 */
private const val FAN_SPREAD = 14f

/**
 * 自分の手札。幅に収まるように重ねて並べる（横に送らないので、何枚あっても全部が見える）。
 *
 * - カードの幅は、置き場の幅と高さから決める（幅 ÷ 5.6 を 62〜84dp に収め、高さに入らなければ縮める）。
 * - 枚数が多いと重なりが増える。重なったカードは、左側の見えている帯を押して選ぶ。
 * - [selected] のカードはせり上げて、金色で縁取る。使えるカード（[markOf] が印を返すもの）は少しだけ上げる。
 * - 並びが変わるときは、1枚ずつ新しい位置へすべらせる。
 */
@Composable
fun OwnHand(
    player: PlayerState,
    fx: DuelFx,
    engine: GameEngine,
    markOf: (CardInstance) -> SlotMark?,
    onClick: (CardInstance) -> Unit,
    onLongClick: (CardInstance) -> Unit,
    modifier: Modifier = Modifier,
    selected: CardInstance? = null
) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { fx.anchor(Anchor.hand(player.index), it.windowRect()) }
            .padding(horizontal = 4.dp)
    ) {
        // 同じカードが2度入ることは無いはずだが、入っていても並びの鍵が重ならないようにする。
        val cards = player.hand.distinct()
        val n = cards.size
        val cardW = min((maxWidth / 5.6f).coerceIn(62.dp, 84.dp), (maxHeight - HAND_LIFT) * CARD_ASPECT)
        val cardH = cardW / CARD_ASPECT
        val gap = 5.dp
        val step = if (n <= 1) 0.dp else min(cardW + gap, (maxWidth - cardW) / (n - 1))
        val start = (maxWidth - (cardW + step * (n - 1).coerceAtLeast(0))) / 2

        cards.forEachIndexed { i, card ->
            key(card.uid) {
                val mark = markOf(card)
                val lifted = card === selected
                // 並べ直しの途中の位置は、配置の段階で読む（すべっている間、手札を毎コマ組み立て直さない）。
                val x = animateDpAsState(start + step * i, tween(Motion.Base), label = "handX")
                // 上の余白（HAND_LIFT）の中で上げ下げする。選んだカードはいちばん上まで、使えるカードは少しだけ。
                val y = animateDpAsState(
                    when {
                        lifted -> 0.dp
                        mark != null -> HAND_LIFT - 5.dp
                        else -> HAND_LIFT
                    },
                    tween(Motion.Fast),
                    label = "handY"
                )
                val pulse = if (mark?.pulse == true) {
                    rememberInfiniteTransition(label = "hand").animateFloat(
                        mark.low, 0.75f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse"
                    )
                } else null
                val press = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .offset { IntOffset(x.value.roundToPx(), y.value.roundToPx()) }
                        // 重なりの順は並びのまま（選んだカードも手前に出さない）。手前に出すと、重なった手札では
                        // 右隣のカードの見えている帯まで覆ってしまい、隣を押せなくなる。選んだことは、せり上がりと縁で示す。
                        .zIndex(i.toFloat())
                        .size(width = cardW, height = cardH)
                        .onGloballyPositioned { fx.place(card, it.windowRect(), true, false) }
                        .graphicsLayer { alpha = if (fx.isHidden(card)) 0f else 1f }
                        .cardTap(press, onClick = { onClick(card) }, onLongClick = { onLongClick(card) })
                ) {
                    CardFace(card.card, Modifier.fillMaxSize(), atk = engine.atkOf(card), def = engine.defOf(card))
                    PressedCard(press)
                    // 縁取り（選んだ・使える）は、カードとは別の層に描いて、脈打つときは濃さだけを変える
                    // （カードと同じ層に描くと、脈打つたびに、使える手札の絵を毎コマ描き直すことになる）。
                    val ring = if (lifted) SlotMark.CHOSEN else mark
                    if (ring != null) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .graphicsLayer { alpha = if (lifted) 1f else pulse?.value ?: 1f }
                                .drawBehind {
                                    val out = at2x(3f)
                                    drawRoundRect(
                                        ring.color,
                                        topLeft = Offset(-out, -out),
                                        size = Size(size.width + out * 2f, size.height + out * 2f),
                                        cornerRadius = CornerRadius(at2x(12f)),
                                        style = strokeOf(at2x(ring.width))
                                    )
                                }
                        )
                    }
                }
            }
        }
    }
}

/** 手札のカードをせり上げる高さ。手札の置き場は、カードの高さにこれを足した高さにする。 */
val HAND_LIFT: Dp = 12.dp

// ---------------------------------------------------------------------------
// 盤面の中央の帯：いまのフェイズと、フェイズを進める操作
// ---------------------------------------------------------------------------

/** 帯に出す、フェイズの短い名前。 */
private val phaseShort = mapOf(
    Phase.DRAW to "ドロー",
    Phase.MAIN1 to "メイン1",
    Phase.BATTLE to "バトル",
    Phase.MAIN2 to "メイン2",
    Phase.END to "エンド"
)

/**
 * 「次へ」を押したときに移るフェイズ。エンドフェイズの次（相手のターン）は null。
 *
 * 進め方そのものはエンジン（[GameEngine.advancePhase]）が持つ。ここは、ボタンに行き先を書くためだけに同じ順を
 * たどる（最初のターンにはバトルフェイズが無い）。エンジンと食い違わないことは DuelStripTest で確かめている。
 */
internal fun nextPhaseOf(phase: Phase, turn: Int): Phase? = when (phase) {
    Phase.DRAW -> Phase.MAIN1
    Phase.MAIN1 -> if (turn == 1) Phase.MAIN2 else Phase.BATTLE
    Phase.BATTLE -> Phase.MAIN2
    Phase.MAIN2 -> Phase.END
    Phase.END -> null
}

/** 「次へ」のボタンの文言。行き先を書く。 */
internal fun nextPhaseLabel(phase: Phase, turn: Int): String? =
    nextPhaseOf(phase, turn)?.let { "${phaseShort.getValue(it)}へ" }

/**
 * 盤面の中央の帯。1度に1つの内容だけを出す（いくつも並べると、狭い画面で入りきらない）。
 *
 * - 攻撃の相手を選んでいる間（[attacking]）：案内と「やめる」。
 * - 自分の番（[mine]）：いまのフェイズ、「〇〇へ」（次のフェイズ。塗りのボタン）、「ターン終了」（縁だけのボタン）。
 *   ターン終了を目立たせないのは、押し間違えると取り返しがつかないため。エンドフェイズでは「〇〇へ」を出さない
 *   （どちらを押してもターンが終わるので）。
 * - それ以外：いまのフェイズと「〇〇のターン」。
 */
@Composable
fun PhaseStrip(
    phase: Phase,
    turn: Int,
    turnOwner: String,
    mine: Boolean,
    interactive: Boolean,
    attacking: Boolean,
    fx: DuelFx,
    onCancelAttack: () -> Unit,
    onNextPhase: () -> Unit,
    onEndTurn: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = MaterialTheme.shapes.small
    Row(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { fx.anchor(Anchor.CENTER, it.windowRect()) }
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(Surface1.copy(alpha = 0.92f), Surface2.copy(alpha = 0.96f), Surface1.copy(alpha = 0.92f))
                )
            )
            .border(Dimens.hairline, Gold.copy(alpha = 0.35f), shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (attacking) {
            Text(
                "攻撃する相手を選ぶ",
                style = DuelType.BoardTitle,
                color = DangerText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            CompactButton("やめる", ButtonVariant.Outline, onClick = onCancelAttack)
            return@Row
        }

        PhaseBadge(phase, turn)
        if (mine) {
            Spacer(Modifier.weight(1f))
            val next = nextPhaseLabel(phase, turn)
            if (next != null) {
                CompactButton(
                    next,
                    ButtonVariant.Primary,
                    // 見えている文言は行き先だけ（「バトルへ」）なので、読み上げには「次のフェイズ」を添える。
                    modifier = Modifier.semantics { text = AnnotatedString("次のフェイズ") },
                    enabled = interactive,
                    onClick = onNextPhase
                )
            }
            CompactButton("ターン終了", ButtonVariant.Outline, enabled = interactive, onClick = onEndTurn)
        } else {
            Text(
                "${turnOwner}のターン",
                style = DuelType.BoardTitle,
                color = OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    // ボタンのある状態と同じ高さにして、番が替わっても帯の高さが動かないようにする。
                    .defaultMinSize(minHeight = Dimens.buttonCompact)
                    .padding(top = 10.dp)
            )
        }
    }
}

/**
 * いまのフェイズ。名前と、5つのフェイズのどこにいるかの点。
 * 「DP・M1・BP…」の略号は覚えていないと読めないので、いまのフェイズだけを名前で書く。
 * 最初のターンはバトルフェイズが無いので、その点を抜いて描く。
 */
@Composable
private fun PhaseBadge(phase: Phase, turn: Int) {
    // フェイズが替わったら、名前をひと弾みさせる（相手がバトルフェイズに入ったことに気付けるように）。
    // 最初に描くときは弾ませない。大きさは描くときにだけ読む。
    val pop = remember { Animatable(1f) }
    var shown by remember { mutableStateOf(phase to turn) }
    LaunchedEffect(phase, turn) {
        if (shown != phase to turn) {
            shown = phase to turn
            pop.snapTo(1.35f)
            pop.animateTo(1f, tween(Motion.Slowest))
        }
    }
    Column(
        Modifier.semantics(mergeDescendants = true) { contentDescription = phase.label },
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            phaseShort.getValue(phase),
            style = DuelType.BoardTitle,
            color = GoldBright,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Phase.all.forEach { p ->
                val skipped = p == Phase.BATTLE && turn == 1
                Box(
                    Modifier
                        .size(width = 9.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .then(
                            when {
                                skipped -> Modifier.border(Dimens.hairline, OutlineVariant, RoundedCornerShape(2.dp))
                                p == phase -> Modifier.background(Gold)
                                p.ordinal < phase.ordinal -> Modifier.background(Gold.copy(alpha = 0.35f))
                                else -> Modifier.background(Color.White.copy(alpha = 0.16f))
                            }
                        )
                )
            }
        }
    }
}
