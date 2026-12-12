package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.Deck
import com.cardforge.model.DeckRules
import com.cardforge.model.Library

// ===========================================================================
// 消す・空にする操作の中身と、その影響（lib-10 の中身の部分）。
//
// 確かめの画面は「何が起きるか」を具体的に出せる（「スターターデッキ：3枚（40→37枚）」）。
// 消した後の「元に戻す」は LibraryRepository.undo（消す前の状態そのものに戻す）。
// ===========================================================================

/** カードを消すと、あるデッキから外れる枚数。 */
data class DeckLoss(val deck: Deck, val copies: Int) {
    val sizeAfter: Int get() = deck.size - copies

    /** 消すと、デュエルに使える枚数（[DeckRules.MIN_SIZE]）を下回るようになるか。 */
    val fallsBelowMinimum: Boolean get() = deck.size >= DeckRules.MIN_SIZE && sizeAfter < DeckRules.MIN_SIZE

    /** 例: 「スターターデッキ：3枚（40→37枚）」 */
    val text: String get() = "「${deck.name}」：${copies}枚（${deck.size}→${sizeAfter}枚）"
}

/** カード1枚を消したときに起きること。 */
data class CardDeletionImpact(
    val card: CardDef,
    /** このカードが入っているデッキと、外れる枚数（一覧の順）。 */
    val decks: List<DeckLoss>,
    /** このカードを効果で指している別のカード（トークンを出すカードなど）。消すとその効果は働かない。 */
    val referencedBy: List<CardDef>
) {
    /** 確かめの画面に並べる文。何も無ければ空。 */
    val lines: List<String>
        get() {
            val out = decks.map { "デッキ${it.text}" + if (it.fallsBelowMinimum) "。${DeckRules.MIN_SIZE}枚を下回り、デュエルに使えなくなります" else "" }
                .toMutableList()
            if (referencedBy.isNotEmpty()) {
                val who = referencedBy.take(3).joinToString("") { "「${it.name}」" } +
                    if (referencedBy.size > 3) "ほか${referencedBy.size - 3}枚" else ""
                out += if (card.isToken) "${who}の効果は、このトークンを出せなくなります"
                else "${who}の効果が、このカードを指しています（その効果は働かなくなります）"
            }
            return out
        }
}

/** [cardId] のカードを消したときに起きること。無いカードなら null。 */
fun Library.cardDeletionImpact(cardId: String): CardDeletionImpact? {
    val card = card(cardId) ?: return null
    val decks = decks.mapNotNull { deck ->
        val copies = deck.cardIds.count { it == cardId }
        if (copies > 0) DeckLoss(deck, copies) else null
    }
    val referencedBy = cards.filter { it.id != cardId && cardId in CardReferences.of(it).cards }
    return CardDeletionImpact(card, decks, referencedBy)
}

/** カードを消したライブラリ。デッキに入っていた分も外す。ほかのカードの効果の中の参照は残す（元に戻せるように）。 */
fun Library.withoutCard(cardId: String): Library = copy(
    cards = cards.filterNot { it.id == cardId },
    decks = decks.map { deck -> if (cardId in deck.cardIds) deck.copy(cardIds = deck.cardIds.filterNot { it == cardId }) else deck }
)

fun Library.withoutDeck(deckId: String): Library = copy(decks = decks.filterNot { it.id == deckId })

fun Library.withDeckCleared(deckId: String): Library =
    copy(decks = decks.map { if (it.id == deckId) it.copy(cardIds = emptyList()) else it })

/** 元に戻せる操作の、何をしたかの文。 */
internal object UndoMessages {
    fun cardDeleted(impact: CardDeletionImpact): String {
        val copies = impact.decks.sumOf { it.copies }
        return "カード「${impact.card.name}」を削除しました" +
            (if (copies > 0) "（デッキ${impact.decks.size}個から合わせて${copies}枚外しました）" else "") + "。"
    }

    fun deckDeleted(deck: Deck): String = "デッキ「${deck.name}」を削除しました。"

    fun deckCleared(deck: Deck): String = "デッキ「${deck.name}」を空にしました（${deck.size}枚外しました）。"

    fun masterDeleted(kind: MasterKind, name: String, changedCards: Int): String =
        "${kind.label}「${name}」を削除しました" +
            (if (changedCards > 0) "（使っていたカード${changedCards}枚から外しました）" else "") + "。"

    fun presetDeleted(name: String): String = "保存した効果「${name}」を削除しました。"
}
