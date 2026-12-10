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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
//   CardDetail         … 左にカードの表、右に名前・種類・攻守、下に効果の文。詳細の基本形。
//   CardDetailCompact  … 高さを取れない場所用。左に 96dp の表、右に名前・要約・効果の文。
//   CardPreviewDialog  … CardDetail を中央のダイアログで出す（従来からの呼び出し口）。
//   CardDetailSheet    … CardDetail を下から出るシートで出す（デュエル以外の画面で、一覧を見ながら確かめる）。
//
// 小さな絵（CardThumb）とカードの表（CardFace）は CardVisuals.kt にある。
// ===========================================================================

/**
 * カードの詳細。左にカードの表、右に名前・種類のタグ・攻守、その下に効果の文とフレーバー。
 *
 * - [statLine] を渡すと、攻守の欄の代わりにその文をそのまま金色で出す
 *   （デュエル中の「いまの攻守」「カウンターの数」など、その場の値。改行して複数行にしてよい）。
 *   null なら、カードに書かれた素の値を出す（★・属性・種族はタグ、攻守は「ATK / DEF」の欄）。
 * - [heroWidth] は左のカードの幅。使える幅の 45% を超えるときは、そこまで縮む（右の文字の幅を残すため）。
 * - [showName] を false にすると右の名前を省く（名前を題に出しているダイアログ用）。
 * - [atk] [def] にデュエル中の実際の値を渡すと、カードの表と攻守の欄に、上下した色付きで出る。
 *
 * 自分では送らない（スクロールしない）。長い文になるので、送れる入れ物（AppSheet・AppDialog など）に入れる。
 */
@Composable
fun CardDetail(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    heroWidth: Dp = 150.dp,
    modifier: Modifier = Modifier,
    showName: Boolean = true,
    atk: Int? = null,
    def: Int? = null
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val hero = min(heroWidth, maxWidth * 0.45f)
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
        CardFace(
            card,
            Modifier
                .width(ThumbSize.L.width)
                .aspectRatio(CARD_ASPECT)
                .clearAndSetSemantics { },
            atk = atk,
            def = def
        )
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
 * [statLine] にデュエル中の実際の攻守など、その場の値を渡せる。
 */
@Composable
fun CardPreviewDialog(
    card: CardDef,
    master: MasterData,
    statLine: String? = null,
    onDismiss: () -> Unit
) {
    AppDialog(title = card.name, onDismiss = onDismiss, dismissLabel = "閉じる") {
        CardDetail(card, master, statLine, showName = false)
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
    onDismiss: () -> Unit
) {
    AppSheet(
        onDismiss = onDismiss,
        bottomAction = { close -> OutlineButton("閉じる", Modifier.weight(1f)) { close() } }
    ) {
        CardDetail(card, master, statLine)
    }
}
