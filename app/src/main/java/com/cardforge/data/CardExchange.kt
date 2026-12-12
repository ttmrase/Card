package com.cardforge.data

import com.cardforge.model.*
import kotlinx.serialization.Serializable

/**
 * 書き出しファイルの中身。
 *
 * 属性・種族・カテゴリは、参照しているものだけを一緒に書き出す。
 * イラストは [images] に Base64 で埋め込むので、ファイル1つで受け渡せる。
 */
@Serializable
data class CardExchange(
    val formatVersion: Int = 1,
    val appName: String = "CardForge",
    val master: MasterData = MasterData(),
    val cards: List<CardDef> = emptyList(),
    val decks: List<Deck> = emptyList(),
    /** カードが指しているイラストのパス → Base64 データ。 */
    val images: Map<String, String> = emptyMap()
)

/**
 * イラストを書き出しファイルに入れる形（Base64・改行なし）。
 * 以前の android.util.Base64（NO_WRAP）と同じ文字になるので、前の版でも読める。
 * java.util の方を使うのは、端末の無いテスト（ユニットテスト・描画ハーネス）でも同じに動くため（minSdk 26 で使える）。
 */
internal fun encodeImage(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

/** [encodeImage] の逆。途中の改行や空白は読み飛ばす。読めない・空なら null。 */
internal fun decodeImage(text: String): ByteArray? =
    runCatching { java.util.Base64.getMimeDecoder().decode(text) }.getOrNull()?.takeIf { it.isNotEmpty() }

/** 取り込み結果の内訳。 */
data class ImportSummary(
    val addedCards: Int,
    val updatedCards: Int,
    val addedDecks: Int,
    val addedMasterEntries: Int
) {
    val total: Int get() = addedCards + updatedCards + addedDecks
}

/**
 * 書き出したカードを別の端末で取り込めるようにするための ID の対応付け。
 *
 * 属性・種族・カテゴリは、同じ名前のものが既にあればそれを使い回す。
 * 無ければ新しく作る。カードの中の参照も全て貼り替える。
 *
 * 中身は [CardReferences]（カードを JSON の木にして欄の名前で探す）。以前は欄を1つずつ手で辿っていて、
 * 「効果を与える」で与える効果の場合分け・【制限】・縛りの中が貼り替わらなかった。
 */
object IdRemapper {

    /** [card] の中の属性・種族・カテゴリ・カウンター（とトークン）の ID を [mapping] で貼り替える。 */
    fun remapCard(card: CardDef, mapping: Map<String, String>): CardDef = CardReferences.remap(card, mapping)

    /** カードが参照している属性・種族・カテゴリ・カウンターの ID を全て集める。書き出す範囲を決めるのに使う。 */
    fun referencedIds(card: CardDef): Set<String> = CardReferences.of(card).masterIds
}
