package com.cardforge.ui

import androidx.compose.runtime.saveable.Saver
import com.cardforge.model.CardDef
import com.cardforge.model.Deck
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

// ---------------------------------------------------------------------------
// 編集中の下書きを、アプリが裏で終了されても残すための Saver（rememberSaveable 用）。
//
// 画像を選んでいる間や電話の間にアプリのプロセスが終了されると、remember の中身は消える。
// rememberSaveable に Saver を渡すと、下書きが Android の保存状態（Bundle）に入って戻ってくる。
// 中身は JSON の文字列1つにする（効果の種類が多く、Bundle に分けて入れるのは割に合わない）。
//
// 使い方:
//   var card by rememberSaveable(cardId, stateSaver = CardDefDraftSaver) { mutableStateOf(initial) }
//   var deck by rememberSaveable(deckId, stateSaver = DeckDraftSaver) { mutableStateOf(initialDeck) }
// ---------------------------------------------------------------------------

/**
 * 下書きの JSON。ライブラリの保存（LibraryRepository）と同じ読み書きの決まり
 * （知らない欄は読み飛ばす・既定値も書く）で、見やすさのための改行だけを省く。
 */
internal val DraftJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 保存状態に入れる下書きの上限（文字数）。
 *
 * Android は保存状態が大きすぎるとアプリを落とす（TransactionTooLargeException、全体でおよそ 1MB。
 * 文字列は1文字2バイトで送られる）。初期データのカードは 2,200 文字ほど、全ての種類を詰め込んだ
 * 見本カードでも 55,000 文字ほどなので普通は届かないが、万一超えたら保存をあきらめる（落ちるよりはよい）。
 * イラストは中身ではなくファイルの場所（imagePath）だけを持つので、下書きには入らない。
 */
const val MAX_DRAFT_CHARS = 100_000

/** カードの下書きを文字列にする。大きすぎるときは null（保存しない）。 */
fun encodeCardDraft(card: CardDef): String? = encodeDraft(CardDef.serializer(), card)

/** [encodeCardDraft] の逆。読めなければ null（そのときは rememberSaveable が最初の値から作り直す）。 */
fun decodeCardDraft(text: String): CardDef? = decodeDraft(CardDef.serializer(), text)

fun encodeDeckDraft(deck: Deck): String? = encodeDraft(Deck.serializer(), deck)

fun decodeDeckDraft(text: String): Deck? = decodeDraft(Deck.serializer(), text)

private fun <T> encodeDraft(serializer: KSerializer<T>, value: T): String? =
    DraftJson.encodeToString(serializer, value).takeIf { it.length <= MAX_DRAFT_CHARS }

private fun <T> decodeDraft(serializer: KSerializer<T>, text: String): T? =
    runCatching { DraftJson.decodeFromString(serializer, text) }.getOrNull()

/** カード編集画面の下書き（CardDef）。 */
val CardDefDraftSaver: Saver<CardDef, String> = Saver(
    save = { encodeCardDraft(it) },
    restore = { decodeCardDraft(it) }
)

/** デッキ編集画面の下書き（Deck）。 */
val DeckDraftSaver: Saver<Deck, String> = Saver(
    save = { encodeDeckDraft(it) },
    restore = { decodeDeckDraft(it) }
)
