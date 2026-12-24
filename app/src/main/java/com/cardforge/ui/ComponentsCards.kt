package com.cardforge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

// ===========================================================================
// カードの内容を見せる部品（どの画面でも同じ並びで出す）
//
//   CardDetail         … 1枚の札（FullCard）を主役に、その場の値・全文・カテゴリを添える。詳細の基本形。
//   CardDetailCompact  … 高さを取れない場所用。左に 96dp の表、右に名前・要約・効果の文。
//   CardPreviewDialog  … CardDetail を中央のダイアログで出す（従来からの呼び出し口）。
//   CardDetailSheet    … CardDetail を下から出るシートで出す（デュエル以外の画面で、一覧を見ながら確かめる）。
//
// 小さな絵（CardThumb）とカードの表（CardFace）は CardVisuals.kt、1枚の札（FullCard）は ComponentsFullCard.kt にある。
// ===========================================================================

/** 小さな札の形のときの、左のカードの表の幅。 */
private val SmallHeroWidth = 150.dp

/** 詳細の主役にする札（[FullCard]）の幅の上限。これ以上大きくしても読みやすくはならず、下の文が遠くなる。 */
private val DetailHeroMax = 280.dp

/** これ以上の幅があれば、札を左、説明を右に並べる（横向き・タブレット）。 */
private val DetailWideMin = 520.dp

/**
 * 端末の文字の拡大率がこれを超えたら、札を主役にしない。
 * 札の中の文字は設定で大きくならないので、大きな文字が要る人には、札を小さくして文を先に見せるほうが読みやすい。
 */
private const val LargeTextScale = 1.1f

/**
 * カードの詳細。主役は、効果の文まで載った1枚の札（[FullCard]）。
 *
 * 並べ方は使える幅と、端末の文字の大きさで決まる:
 * - ふつうの幅（スマホの縦）… 札を中央に大きく置き、その下に補足を並べる。
 * - 520dp 以上 … 札を左、補足を右に並べる。
 * - 小さな札の形 … 左に小さなカードの表、右に名前・種類のタグ・攻守、下に効果の文（設定どおりの大きさ）。
 *   次のときに使う: 幅が 220dp 未満／[heroWidth] に 220dp 未満を渡した／端末の文字を 1.1 倍より大きくしている
 *   （札の中の文字は設定で大きくならないので、大きな文字が要る人には文を先に見せる）。
 *
 * 札の下（右）に出す補足:
 * - [statLine]（デュエル中の「いまの攻守」「カウンターの数」など、その場の値。改行して複数行にしてよい）
 * - 効果の全文。札の上の文だけでは読めないとき（入りきらず切れた・収めるために 13sp 相当より小さくなった）にだけ出す。
 * - フレーバーとカテゴリ。
 *
 * [heroWidth] は主役の札の幅の上限（省くと 280dp）。使える幅がそれより狭ければ、幅いっぱいになる。
 * [showName] は小さな札の形でだけ効く（大きな札には名前が載っているので、別には出さない）。
 * [atk] [def] にデュエル中の実際の値を渡すと、札の攻守がその値になり、上下を色で示す。
 *
 * 自分では送らない（スクロールしない）。送れる入れ物（AppSheet・AppDialog など）に入れる。
 */
@Composable
fun CardDetail(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    heroWidth: Dp = Dp.Unspecified,
    modifier: Modifier = Modifier,
    showName: Boolean = true,
    atk: Int? = null,
    def: Int? = null
) {
    // 中のカードの絵が、渡された master から属性・種族の名前を引けるようにする。
    WithMasterData(master) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val wanted = if (heroWidth == Dp.Unspecified) DetailHeroMax else heroWidth
            val largeText = LocalDensity.current.fontScale > LargeTextScale
            if (wanted < FullCardMinWidth || maxWidth < FullCardMinWidth || largeText) {
                val small = if (wanted < FullCardMinWidth) wanted else SmallHeroWidth
                SmallHeroDetail(card, master, statLine, min(small, maxWidth * 0.45f), showName, atk, def)
            } else {
                FullCardDetail(card, master, statLine, min(wanted, maxWidth), wide = maxWidth >= DetailWideMin, atk, def)
            }
        }
    }
}

/** 札（[FullCard]）を主役にした詳細。[wide] なら札を左・補足を右に、そうでなければ札を上・補足を下に並べる。 */
@Composable
private fun FullCardDetail(
    card: CardDef,
    master: MasterData,
    statLine: String?,
    hero: Dp,
    wide: Boolean,
    atk: Int?,
    def: Int?
) {
    // 札の上の文だけでは読めないとき（入りきらず切れた・収めるために小さくなりすぎた）は、全文を外にも出す。
    // 札が測り終えると知らせてくる。カードが差し替わったときも札が知らせ直すので、ここでは持ち直さない
    // （持ち直すと、次のカードも同じ結果のときに、全文がいったん消えてから出直す）。
    var cut by remember { mutableStateOf(false) }
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            FullCard(card, master, Modifier.width(hero), atk = atk, def = def, sheen = true, onTextOverflow = { cut = it })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.md)) {
                DetailNotes(card, master, statLine, fullText = cut)
            }
        }
    } else {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.md)
        ) {
            FullCard(card, master, Modifier.width(hero), atk = atk, def = def, sheen = true, onTextOverflow = { cut = it })
            DetailNotes(card, master, statLine, fullText = cut)
        }
    }
}

/** この中のカードの絵は、[master] から属性・種族の名前を引く。 */
@Composable
private fun WithMasterData(master: MasterData, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMasterData provides master, content = content)
}

/** 札の外に出す補足: その場の値・（必要なら）効果の全文・フレーバー・カテゴリ。 */
@Composable
private fun DetailNotes(card: CardDef, master: MasterData, statLine: String?, fullText: Boolean) {
    if (statLine != null) {
        Text(
            statLine,
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = Gold,
            modifier = Modifier.fillMaxWidth()
        )
    }
    val text = remember(card, master) { EffectTextRenderer.render(card, master) }
    if (text.isNotBlank()) {
        if (fullText) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(
                    "効果の全文",
                    style = MaterialTheme.typography.labelSmall,
                    color = OnSurfaceMuted,
                    modifier = Modifier.semantics { heading() }
                )
                EffectTextView(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        // 効果のあるカードでは、フレーバーは札に載らないので、ここに出す。
        if (card.flavor.isNotBlank()) {
            Text(
                card.flavor,
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceMuted,
                modifier = Modifier.fillMaxWidth()
            )
        }
    } else if (fullText && card.flavor.isNotBlank()) {
        Text(
            card.flavor,
            style = MaterialTheme.typography.bodyMedium,
            color = OnSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (card.categoryIds.isNotEmpty()) {
        Text(
            remember(card.categoryIds, master) {
                "カテゴリ: " + card.categoryIds.joinToString("、") { master.categoryName(it) }
            },
            style = MaterialTheme.typography.bodySmall,
            color = OnSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * 従来の形の詳細。左に小さなカードの表、右に名前・種類のタグ・攻守、その下に効果の文とフレーバー。
 * [FullCard] が入らない幅で使う。
 */
@Composable
private fun SmallHeroDetail(
    card: CardDef,
    master: MasterData,
    statLine: String?,
    hero: Dp,
    showName: Boolean,
    atk: Int?,
    def: Int?
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            CardFace(
                card,
                Modifier
                    .width(hero)
                    .aspectRatio(CARD_ASPECT)
                    // 名前や攻守は右の欄で読めるので、表の中の文字は読み上げない（二重に読まれないように）。
                    .clearAndSetSemantics { },
                atk = atk,
                def = def
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                if (showName) {
                    CardName(card, MaterialTheme.typography.titleMedium, maxLines = 3)
                }
                FlowRowSimple {
                    KindTags(card)
                    if (card.kind == CardKind.MONSTER && statLine == null) {
                        Tag("★${card.level}", color = Gold)
                        // 属性・種族が決まっていないカードでは「－」が返るので、そのタグは出さない。
                        val attribute = master.attributeName(card.attributeId)
                        val race = master.raceName(card.raceId)
                        if (attribute != NoName) Tag(attribute)
                        if (race != NoName) Tag(race)
                    }
                }
                when {
                    statLine != null -> Text(
                        statLine,
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = Gold
                    )

                    card.kind == CardKind.MONSTER -> BaseStats(card, atk, def)
                }
                if (card.categoryIds.isNotEmpty()) {
                    Text(
                        remember(card.categoryIds, master) {
                            "カテゴリ: " + card.categoryIds.joinToString("、") { master.categoryName(it) }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                }
            }
        }
        CardText(card, master, MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 高さを取れない場所用の詳細（デュエルの画面の中の欄など）。
 * 左に幅 96dp のカードの表、右に名前・種類・1行の要約・効果の文を置く。
 *
 * [statLine] が null なら、モンスターはカードに書かれた値の要約（★・属性／種族・ATK / DEF）を出す。
 * 自分では送らない。文が長いカードでは縦に伸びるので、高さを決めて送れる入れ物に入れる。
 */
@Composable
fun CardDetailCompact(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    modifier: Modifier = Modifier,
    atk: Int? = null,
    def: Int? = null
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        WithMasterData(master) {
            CardFace(
                card,
                Modifier
                    .width(ThumbSize.L.width)
                    .aspectRatio(CARD_ASPECT)
                    .clearAndSetSemantics { },
                atk = atk,
                def = def
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            CardName(card, MaterialTheme.typography.titleSmall, maxLines = 2)
            FlowRowSimple { KindTags(card) }
            val line = statLine
                ?: if (card.kind == CardKind.MONSTER) remember(card, master) { EffectTextRenderer.summary(card, master) } else null
            if (line != null) {
                Text(line, style = MaterialTheme.typography.bodySmall.tabular(), color = Gold)
            }
            CardText(card, master, MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * 一覧の行に出す、カードの1行の要約（[EffectTextRenderer.summary]。「★4 光/戦士族 ATK 1800 / DEF 1500」）。
 *
 * 幅に入りきらないときは、攻守をひとかたまりで次の行へ送る（1つの文のまま折り返すと「DEF」と数字の間で切れる）。
 * それでも入らないほど狭ければ「/」の後ろで折り返す。「ATK」「DEF」と数字は、どの幅でも離れない。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CardSummaryText(summary: String, modifier: Modifier = Modifier, color: Color = OnSurfaceVariant) {
    val parts = remember(summary) { splitSummary(summary) }
    val style = MaterialTheme.typography.bodySmall
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(parts.first, style = style, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
        parts.second?.let { Text(it, style = style, color = color) }
    }
}

/** 要約を、攻守の前（種類・★・属性・種族）と攻守に分ける。攻守の無い要約（魔法・罠）は、後ろが null。 */
internal fun splitSummary(summary: String): Pair<String, String?> {
    val at = summary.indexOf(" ATK ")
    if (at < 0) return summary to null
    // 見出しと数字の間は、切れない空白にする。
    val stats = summary.substring(at + 1).replace("ATK ", "ATK\u00A0").replace("DEF ", "DEF\u00A0").replace(" /", "\u00A0/")
    return summary.substring(0, at) to stats
}

/** 属性・種族・カテゴリが見つからないときに MasterData が返す名前。 */
private const val NoName = "－"

@Composable
private fun CardName(card: CardDef, style: TextStyle, maxLines: Int) {
    Text(
        card.name,
        style = style,
        color = OnSurface,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() }
    )
}

/** 種類のタグ（種類の色）と、トークンの印。 */
@Composable
private fun KindTags(card: CardDef) {
    Tag(card.kind.label, color = kindTextColor(card.kind))
    if (card.isToken) Tag("トークン")
}

/**
 * カードに書かれた攻守。[atk] [def] に実際の値があれば、上下を色で示す。
 * 幅が足りなければ次の行へ折り返す（数字は欠けさせない）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BaseStats(card: CardDef, atk: Int?, def: Int?) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.xs)
    ) {
        StatCell("ATK", (atk ?: card.atk).toString(), statColor(atk ?: card.atk, card.atk))
        StatCell("DEF", (def ?: card.def).toString(), statColor(def ?: card.def, card.def))
    }
}

@Composable
private fun StatCell(label: String, value: String, color: Color) {
    // 「ATK 1800」とひと続きで読ませる。
    Column(Modifier.semantics(mergeDescendants = true) { }) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted, maxLines = 1)
        Text(value, style = MaterialTheme.typography.titleMedium.numeral(), color = color, maxLines = 1, softWrap = false)
    }
}

private fun statColor(current: Int, base: Int) = when {
    current > base -> Boost
    current < base -> DangerText
    else -> OnSurface
}

/** 効果の文とフレーバー。効果が無ければフレーバーだけ（それも無ければ、その旨の1文）。 */
@Composable
private fun CardText(card: CardDef, master: MasterData, style: TextStyle) {
    val text = remember(card, master) { EffectTextRenderer.render(card, master) }
    if (text.isBlank()) {
        Text(
            card.flavor.ifBlank { "効果を持たないカード。" },
            style = style,
            color = OnSurfaceVariant
        )
    } else {
        EffectTextView(text, style = style)
        if (card.flavor.isNotBlank()) {
            Text(card.flavor, style = MaterialTheme.typography.bodySmall, color = OnSurfaceMuted)
        }
    }
}

/**
 * カードの内容を確かめるダイアログ。中身は [CardDetail]。
 * [statLine] にデュエル中のその場の値（表示形式・カウンターなど）、[atk] [def] に実際の攻守を渡せる
 * （攻守は札の上に、上下の色付きで出る）。
 */
@Composable
fun CardPreviewDialog(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    atk: Int? = null,
    def: Int? = null,
    onDismiss: () -> Unit
) {
    // ふつうは名前が札に載るので、ダイアログの題は出さない（同じ名前が2つ並ばないように）。
    // 文字を大きくしている端末では小さな札の形になるので、名前は幅の広い題のほうに出す。
    val largeText = LocalDensity.current.fontScale > LargeTextScale
    AppDialog(title = if (largeText) card.name else "", onDismiss = onDismiss, dismissLabel = "閉じる") {
        CardDetail(card, master, statLine, showName = !largeText, atk = atk, def = def)
    }
}

/**
 * カードの内容を、下から出るシートで確かめる。中身は [CardDetail]。
 * 一覧やデッキの画面で、後ろの並びを見ながら確かめるのに使う（デュエルの画面では使わない）。
 */
@Composable
fun CardDetailSheet(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    atk: Int? = null,
    def: Int? = null,
    onDismiss: () -> Unit
) {
    AppSheet(
        onDismiss = onDismiss,
        bottomAction = { close -> OutlineButton("閉じる", Modifier.weight(1f)) { close() } }
    ) {
        CardDetail(card, master, statLine, atk = atk, def = def)
    }
}
