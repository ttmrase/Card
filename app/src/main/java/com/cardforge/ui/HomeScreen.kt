package com.cardforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.cardforge.data.LastSetup
import com.cardforge.data.duelReadyDecks
import com.cardforge.data.resolveSetup
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Library
import com.cardforge.ui.theme.*

/**
 * 最初の画面。デュエル、カード、デッキ、属性などへの入口と、遊び方・設定への入口。
 *
 * 遊び方と設定は、アプリの土台（[LocalAppNav]）が開く。上のバーのボタンと、いちばん下の2つの箱の、どちらからでも行ける
 * （上のバーは慣れた人の近道、下の箱は文字で読める入口）。
 *
 * [lastSetup] は前回のデュエルの設定。渡すと、「デュエルを始める」の下に前回の組み合わせを出す。
 * [onOpenEffects] は「保存した効果」（効果の書き出し・取り込みの場所）を開く。
 * [onOpenTraining] は「CPUを鍛える」を開く（この画面への入口は、ここだけ）。
 */
@Composable
fun HomeScreen(
    library: Library,
    onOpenCards: () -> Unit,
    onOpenDecks: () -> Unit,
    onOpenMaster: () -> Unit,
    onStartDuel: () -> Unit,
    lastSetup: LastSetup? = null,
    onOpenEffects: () -> Unit = {},
    onOpenTraining: () -> Unit = {}
) {
    val nav = LocalAppNav.current
    ScreenScaffold(
        title = "カードフォージ",
        actions = {
            IconButton(onClick = { nav.openHelp() }) {
                Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = "遊び方")
            }
            IconButton(onClick = { nav.openSettings() }) {
                Icon(Icons.Rounded.Settings, contentDescription = "設定")
            }
        }
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            // 扇には、下の入口が全部入ったあとに残る高さを使う。背の低い画面や大きな文字では、いちばん小さくする。
            val heroHeight = (maxHeight - HomeEntriesHeight * LocalDensity.current.fontScale).coerceIn(HeroMinHeight, HeroFullHeight)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Space.lg, vertical = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.md)
            ) {
                HomeHero(library, heroHeight)

                Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                    EvenText("自分だけのカードを作って戦う", style = MaterialTheme.typography.headlineSmall)
                    EvenText(
                        "名前も絵も効果も、すべて自分で決められます。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = OnSurfaceVariant
                    )
                }

                val ready = remember(library.decks, library.cards) { library.duelReadyDecks() }
                DuelButton(
                    subtitle = when {
                        // 使えるデッキが無ければ、押した先（デュエル準備）でデッキごとの理由が出る。ここでは次にすることを言う。
                        ready.isEmpty() -> "デュエルに使えるデッキがまだありません。20枚以上のデッキを組みましょう。"
                        lastSetup != null -> lastDuelLine(library, lastSetup)
                        else -> "ライフ8000。作ったデッキで対戦します。"
                    },
                    onClick = onStartDuel
                )

                val cards = library.cards.count { !it.isToken }
                // 入口の並びは、ほかの一覧の行と同じ間隔で詰める。説明は、ふつうの文字の大きさなら1行に収まる長さにする
                // （2行になる行が増えると、いちばん下の2つの箱が、上下のバーのある端末で最初の画面から切れる）。
                Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    HomeRow(
                        icon = Icons.Rounded.Style,
                        title = "カードを作る",
                        subtitle = "モンスター・魔法・罠を作る、直す。",
                        count = "${cards}枚",
                        onClick = onOpenCards
                    )
                    HomeRow(
                        icon = Icons.Rounded.Layers,
                        title = "デッキを組む",
                        // デュエルに使えないデッキがあれば、ここで言う（デュエル準備で選べずに戸惑う前に気付ける）。
                        subtitle = if (ready.size < library.decks.size) {
                            "${library.decks.size}個のうち、デュエルに使えるのは${ready.size}個です。"
                        } else "作ったカードからデッキを組む。",
                        count = "${library.decks.size}個",
                        onClick = onOpenDecks
                    )
                    HomeRow(
                        icon = Icons.Rounded.Tune,
                        title = "属性・種族・カテゴリ",
                        subtitle = "カードに付ける分類を作る、直す。",
                        count = null,
                        onClick = onOpenMaster
                    )
                    // 保存した効果は、カードやデッキと同じ「自分の持ち物」。人に渡す・人からもらう場所なので、
                    // カードを開かなくても行けるよう、ここに入口を置く。
                    HomeRow(
                        icon = Icons.Rounded.Bookmarks,
                        title = "保存した効果",
                        subtitle = "効果を見る、人に渡す、もらう。",
                        count = "${library.effectPresets.size}個",
                        onClick = onOpenEffects
                    )
                    // AI との対戦の相手（CPU）に、自分のカードを覚えさせる場所。カードとデッキが出来てから使うものなので、
                    // 持ち物の行のあとに置く。
                    HomeRow(
                        icon = Icons.Rounded.FitnessCenter,
                        title = TrainWords.TITLE,
                        subtitle = "あなたのカードを CPU に覚えさせる。",
                        count = null,
                        onClick = onOpenTraining
                    )

                    // 説明が1行と2行に分かれても、2つの箱の高さはそろえる。
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        val tile = Modifier.weight(1f).fillMaxHeight()
                        HomeTile(Icons.AutoMirrored.Rounded.MenuBook, "遊び方", "ルールと画面の見方", tile) {
                            nav.openHelp()
                        }
                        HomeTile(Icons.Rounded.Settings, "設定", "音・振動・演出", tile) {
                            nav.openSettings()
                        }
                    }
                }
                Spacer(Modifier.height(Space.sm))
            }
        }
    }
}

/**
 * 扇のほかの全部（題・「デュエルを始める」・入口の5行・いちばん下の2つの箱と、その間の余白）の高さ。前回のデュエルの
 * 説明が2行になる分も含む。入口が5行になってからは（「CPUを鍛える」を足した）、上下のバーを引いて 850dp ほどある端末
 * （412×915dp でジェスチャー操作のとき など）で、2つの箱まで最初の画面に入る。それより低い画面では、扇をいちばん
 * 小さくして、下は送って見る（遊び方と設定は、上のバーのボタンからいつでも行ける）。
 */
private val HomeEntriesHeight = 674.dp

/** 扇の高さの上下の限り（いちばん高いとき、カードの上下に 8dp ほど空く）。 */
private val HeroMinHeight = 120.dp
private val HeroFullHeight = 168.dp

/** 「前回：スターターデッキ vs AI（スターターデッキ）」。前回のデッキが使えなくなっていれば、いま選ばれるデッキで言う。 */
private fun lastDuelLine(library: Library, lastSetup: LastSetup): String {
    val choice = library.resolveSetup(lastSetup)
    val mine = choice.deckA?.name?.ifBlank { "名前なし" } ?: return "ライフ8000。作ったデッキで対戦します。"
    val theirs = choice.deckB?.name?.ifBlank { "名前なし" } ?: mine
    return if (choice.versusAi) "前回：「$mine」で AI（「$theirs」）と対戦"
    else "前回：2人で交代（「$mine」と「$theirs」）"
}

/** 自分のカードを3枚、扇に広げて見せる。[height] が [HeroFullHeight] より低ければ、カードも同じ割合で小さくする。 */
@Composable
private fun HomeHero(library: Library, height: Dp) {
    val k = height / HeroFullHeight
    val picks: List<CardDef> = remember(library.cards) {
        val cards = library.cards.filter { !it.isToken }
        listOfNotNull(
            cards.filter { it.kind == CardKind.SPELL }.firstOrNull(),
            cards.filter { it.kind == CardKind.MONSTER }.maxByOrNull { it.atk },
            cards.filter { it.kind == CardKind.TRAP }.firstOrNull()
        ).ifEmpty { cards.take(3) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(MaterialTheme.shapes.large)
            .background(Brush.verticalGradient(listOf(Surface2, Ink))),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2, size.height * 0.55f)
            drawCircle(
                Brush.radialGradient(listOf(Accent.copy(alpha = 0.35f), Color.Transparent), center, size.height * 0.8f),
                size.height * 0.8f,
                center
            )
            drawCircle(Gold.copy(alpha = 0.18f), size.height * 0.42f, center, style = Stroke(1.dp.toPx()))
            drawCircle(Accent.copy(alpha = 0.12f), size.height * 0.6f, center, style = Stroke(1.dp.toPx()))
            // 光と輪が枠の下端で横一文字に切れないよう、下のほうを画面の地の色へ溶かす。
            drawRect(Brush.verticalGradient(0.62f to Color.Transparent, 1f to Ink))
        }
        if (picks.isEmpty()) {
            Text("まだカードがありません", style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
        }
        picks.forEachIndexed { i, card ->
            val middle = i == picks.size / 2 && picks.size == 3
            val side = i - (picks.size - 1) / 2f
            CardFace(
                card,
                Modifier
                    // 真ん中のカード（いちばん攻撃力の高いモンスター）をいちばん手前に置く。属性の印も攻守も隠れない。
                    .zIndex(if (middle) 1f else 0f)
                    .size(width = 86.dp * k, height = 120.dp * k)
                    .graphicsLayer {
                        rotationZ = side * 13f
                        // 後ろの2枚は、名前がだいたい読めるところまで開く。
                        translationX = side * 78.dp.toPx() * k
                        translationY = (if (middle) -8.dp.toPx() else 8.dp.toPx()) * k
                        val s = if (middle) 1.12f else 1f
                        scaleX = s
                        scaleY = s
                        shadowElevation = 9.dp.toPx()
                    }
            )
        }
    }
}

/** いちばん目立たせる「デュエルを始める」。この画面だけの見た目（紫から紅へのグラデーションに金の縁）。 */
@Composable
private fun DuelButton(subtitle: String, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BrushDuelCta)
            .border(1.dp, Gold.copy(alpha = 0.6f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            // 印・文字・矢印の縦の線は、下に並ぶ行（HomeRow）とそろえる。
            .padding(start = Space.md, end = Space.sm, top = Space.lg, bottom = Space.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 場所は行のアイコンと同じ 24dp、絵だけ少し大きく見せる。
        Box(Modifier.size(Dimens.icon), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = GoldBright, modifier = Modifier.requiredSize(32.dp))
        }
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            EvenText("デュエルを始める", style = MaterialTheme.typography.titleLarge, color = Color.White)
            EvenText(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.86f)
            )
        }
        Spacer(Modifier.width(Space.md))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Color.White.copy(alpha = 0.86f))
    }
}

/** 一覧への入口の1行。右に、いまある数（[count]）と矢印。 */
@Composable
private fun HomeRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    count: String?,
    onClick: () -> Unit
) {
    ListRow(
        title = title,
        supporting = subtitle,
        leading = { Icon(icon, contentDescription = null, tint = AccentBright) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (count != null) {
                    Text(
                        count,
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = GoldBright,
                        maxLines = 1,
                        // 説明の文と、くっついて見えないようにする。
                        modifier = Modifier.padding(start = Space.sm)
                    )
                }
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = OnSurfaceVariant
                )
            }
        },
        trailingInset = Space.sm,
        // 文字を大きくした狭い画面でも、行き先の名前は切らない。
        titleMaxLines = 2,
        onClick = onClick
    )
}

/** 遊び方・設定への入口。2つを横に並べる小さな箱。 */
@Composable
private fun HomeTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    ListCard(onClick = onClick, modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = AccentBright)
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                EvenText(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant,
                    maxLines = 2
                )
            }
        }
    }
}
