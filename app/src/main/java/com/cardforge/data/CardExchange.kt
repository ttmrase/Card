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
    /** 上書きしたカード（中身が同じで飛ばしたものは数えない）。 */
    val updatedCards: Int,
    val addedDecks: Int,
    val addedMasterEntries: Int,
    /** 手元のものも残し、ファイルのものを別の名前で足したカード。 */
    val keptBothCards: Int = 0,
    /** 同じだった、または「飛ばす」を選んだカード。 */
    val skippedCards: Int = 0,
    val overwrittenDecks: Int = 0
) {
    val total: Int get() = addedCards + updatedCards + addedDecks

    /** 結果の1文。例: 「取り込みました：新しいカード3枚・上書きしたカード2枚・新しいデッキ1個。」 */
    val message: String
        get() {
            val parts = mutableListOf<String>()
            if (addedCards > 0) parts += "新しいカード${addedCards}枚"
            if (updatedCards > 0) parts += "上書きしたカード${updatedCards}枚"
            if (keptBothCards > 0) parts += "別の名前で足したカード${keptBothCards}枚"
            if (addedDecks > 0) parts += "新しいデッキ${addedDecks}個"
            if (overwrittenDecks > 0) parts += "上書きしたデッキ${overwrittenDecks}個"
            if (addedMasterEntries > 0) parts += "新しい属性・種族など${addedMasterEntries}個"
            return if (parts.isEmpty()) "手元とまったく同じだったので、何も変わりませんでした。"
            else "取り込みました：" + parts.joinToString("・") + "。"
        }

    /** 取り込みでライブラリが変わったか（変わらなければ、ファイルにも書かない）。 */
    val changedLibrary: Boolean
        get() = addedCards + updatedCards + keptBothCards + addedDecks + overwrittenDecks + addedMasterEntries > 0

    /**
     * 取り込んだ後の知らせ。[saved] は `repository.awaitSaved()` の答え（端末のファイルに書けたか）。
     * 書けていれば [message]。書けていなければ、取り込んだ分がまだ保存されていないことを伝える
     * （「取り込みました」とだけ言って、アプリを閉じたら消えていた、ということが無いように）。
     */
    fun reportAfterSave(saved: Boolean): String = when {
        saved -> message
        changedLibrary -> "取り込みましたが、" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
        else -> "手元とまったく同じでしたが、前の変更が" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
    }
}

/** 保存できなかったときの知らせの文（画面にそのまま出せる）。 */
object SaveMessages {
    /** library.json に書けなかった（端末の空きが無いなど）。「〜が」「〜ましたが、」の後に続けられる形。 */
    const val NOT_SAVED =
        "端末に保存できませんでした（空き容量が足りないなど）。このままアプリを閉じると、保存できていない分は消えます。"

    /** 取り込みのやり直しを頼む文。同じファイルをもう一度取り込むと、変わらなくても書き直す（LibraryRepository.applyImport）。 */
    const val IMPORT_AGAIN = "空き容量を空けてから、もう一度取り込んでください。"

    /** 書き出しのファイルを書けなかった。 */
    const val EXPORT_FAILED = "書き出しに失敗しました。"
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
