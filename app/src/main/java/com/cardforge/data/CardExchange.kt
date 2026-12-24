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

// ---------------------------------------------------------------------------
// 取り込むファイルの上限（b8 項目4）。どんなファイルを渡されても、時間と記憶が上限で抑えられるように。
// ---------------------------------------------------------------------------

/**
 * 取り込むファイルの大きさの上限（バイト）。これより大きいファイルは読まずに断る。
 * 読んだ文字・JSON の木・カードがそれぞれ記憶を使うので、端末の記憶（数百MB）に余裕を残す大きさにしてある。
 * アプリが書き出すイラストは長辺 1024px なので、イラスト付きのカードでも百枚単位で収まる。
 */
const val MAX_IMPORT_BYTES = 32 * 1024 * 1024

/** [readImportFile] が見る、文字数の上限。UTF-8 の1バイトは1文字を超えないので、バイトの上限と同じ数。 */
const val MAX_IMPORT_CHARS = MAX_IMPORT_BYTES

/** イラスト1枚の上限（Base64 を戻したバイト数）。超えるものは付けずに取り込む。 */
const val MAX_IMPORT_IMAGE_BYTES = 8 * 1024 * 1024

/**
 * カード1枚の JSON の入れ子の深さの上限。カード編集画面で作れるカードは、深くても30段ほど
 * （効果 → 処理 → 対象 → 条件の「または」「〜を除く」の入れ子）。これを大きく超えるカードは読まない:
 * 読めてしまうと、保存・文の組み立て・比べる処理が入れ子を順にたどるときに、スタックが尽きて落ちる。
 */
const val MAX_CARD_DEPTH = 100

/** 大きすぎるファイルを断る文（画面にそのまま出せる）。 */
const val IMPORT_TOO_LARGE =
    "ファイルが大きすぎるので読み込めません（32MBまで）。イラストの多いカードは、何回かに分けて書き出してください。"

/**
 * 取り込むファイルの中身を、上限 [maxBytes] までで読む。超えたら途中でやめて [ImportReadError]（[IMPORT_TOO_LARGE]）。
 * 読めなければ（端末のファイルが開けないなど）その例外。UTF-8 として読めないところは置き換え文字になる
 * （そのあと [readImportFile] が「読み込めませんでした」と答える）。
 * 例: `context.contentResolver.openInputStream(uri)?.use { readImportText(it) }`
 */
fun readImportText(
    input: java.io.InputStream,
    maxBytes: Int = MAX_IMPORT_BYTES,
    /** 大きすぎたときの文。保存した効果のファイルは `EffectImportMessages.TOO_LARGE`。 */
    tooLarge: String = IMPORT_TOO_LARGE
): Result<String> = runCatching {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw ImportReadError(tooLarge)
        out.write(buffer, 0, n)
    }
    out.toByteArray().decodeToString()
}

/** Base64 の文字数から、戻したときのおおよそのバイト数（改行などを含めて多めに数える）。 */
internal fun decodedSizeOf(base64: String): Long = base64.length.toLong() * 3 / 4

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
    val overwrittenDecks: Int = 0,
    /**
     * 取り込みをやめた理由（画面にそのまま出せる文）。null なら取り込めた。
     * やめたときは何も変えていない（書きかけのイラストも消してある）。数はどれも 0。
     */
    val failure: String? = null,
    /**
     * 取り込んだ結果について知らせること（取り込んだデッキが、同名カードの数でデュエルに使えない、など）。
     * 下見の知らせ（[ImportPlan.notes]）と違い、選んだ扱い（上書き・両方残す）で取り込んだ後のライブラリで調べてある。
     * [reportWithNotes] が下見の知らせの後ろに並べる。
     */
    val notes: List<String> = emptyList(),
    /** 保存した効果（全部の書き出しを取り込んだとき）。新しく足したもの・上書きしたもの・別の名前で足したもの。 */
    val addedEffects: Int = 0,
    val overwrittenEffects: Int = 0,
    val keptBothEffects: Int = 0
) {
    val total: Int get() = addedCards + updatedCards + addedDecks

    /** 結果の1文。例: 「取り込みました：新しいカード3枚・上書きしたカード2枚・新しいデッキ1個。」 */
    val message: String
        get() {
            failure?.let { return it }
            val parts = mutableListOf<String>()
            if (addedCards > 0) parts += "新しいカード${addedCards}枚"
            if (updatedCards > 0) parts += "上書きしたカード${updatedCards}枚"
            if (keptBothCards > 0) parts += "別の名前で足したカード${keptBothCards}枚"
            if (addedDecks > 0) parts += "新しいデッキ${addedDecks}個"
            if (overwrittenDecks > 0) parts += "上書きしたデッキ${overwrittenDecks}個"
            if (addedMasterEntries > 0) parts += "新しい属性・種族など${addedMasterEntries}個"
            if (addedEffects > 0) parts += "新しい保存した効果${addedEffects}個"
            if (overwrittenEffects > 0) parts += "上書きした保存した効果${overwrittenEffects}個"
            if (keptBothEffects > 0) parts += "別の名前で足した保存した効果${keptBothEffects}個"
            return if (parts.isEmpty()) "手元とまったく同じだったので、何も変わりませんでした。"
            else "取り込みました：" + parts.joinToString("・") + "。"
        }

    /** 取り込みでライブラリが変わったか（変わらなければ、ファイルにも書かない）。 */
    val changedLibrary: Boolean
        get() = addedCards + updatedCards + keptBothCards + addedDecks + overwrittenDecks + addedMasterEntries +
            addedEffects + overwrittenEffects + keptBothEffects > 0

    /**
     * 取り込んだ後の知らせ。[saved] は `repository.awaitSaved()` の答え（端末のファイルに書けたか）。
     * 書けていれば [message]。書けていなければ、取り込んだ分がまだ保存されていないことを伝える
     * （「取り込みました」とだけ言って、アプリを閉じたら消えていた、ということが無いように）。
     */
    fun reportAfterSave(saved: Boolean): String = when {
        failure != null -> failure
        saved -> message
        changedLibrary -> "取り込みましたが、" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
        else -> "手元とまったく同じでしたが、前の変更が" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
    }
}

/**
 * 取り込んだあとに見せる文。結果（[ImportSummary.reportAfterSave]）に、下見の知らせ（[ImportPlan.notes]：読めなかった
 * カード・付けなかった絵・ファイルにも手元にも無い属性など）を1行ずつ続ける。取り込みをやめたとき（[ImportSummary.failure]）は
 * やめた理由だけ（何も変わっていないので、ファイルの細かな知らせは要らない）。
 * 例: `message = summary.reportWithNotes(repository.awaitSaved(), plan.notes)`
 */
fun ImportSummary.reportWithNotes(saved: Boolean, notes: List<String>): String {
    val head = reportAfterSave(saved)
    val all = notes + this.notes
    if (failure != null || all.isEmpty()) return head
    return head + "\n" + all.joinToString("\n")
}

/** 取り込むファイルを読めなかったときの文。読む・下見の失敗（[ImportReadError]）の文があればそれ、無ければ一般の文。 */
fun importReadFailureMessage(error: Throwable?): String =
    (error as? ImportReadError)?.message ?: "ファイルを読み込めませんでした。"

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

    /**
     * [card] の中の属性・種族・カテゴリ・カウンター（とトークン）の ID を [mapping] で貼り替える。
     * 1つの表を全ての種類に使う（種類をまたいで同じ ID があると取り違える）。種類が分かるなら [remapCardByKind] を使う。
     */
    fun remapCard(card: CardDef, mapping: Map<String, String>): CardDef = CardReferences.remap(card, mapping)

    /**
     * 種類ごとの表で貼り替える（属性の欄は属性の表だけ、トークンの欄はカードの表だけ）。取り込みと同じ貼り替え方。
     * 例: `IdRemapper.remapCardByKind(card, mapOf(RefKind.CATEGORY to mapOf("cat-remote" to "cat-local")))`
     */
    fun remapCardByKind(card: CardDef, mapping: Map<RefKind, Map<String, String>>): CardDef = CardReferences.remapByKind(card, mapping)

    /** カードが参照している属性・種族・カテゴリ・カウンターの ID を全て集める。書き出す範囲を決めるのに使う。 */
    fun referencedIds(card: CardDef): Set<String> = CardReferences.of(card).masterIds
}
