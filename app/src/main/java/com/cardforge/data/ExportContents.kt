package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.Deck
import com.cardforge.model.Library
import com.cardforge.model.MasterData

/** 選ばれていなかったが、書き出しに自動で加えたカードと、その理由。 */
data class AddedForExport(
    val card: CardDef,
    /** 例: 「「竜の巣」の効果で出すトークン」。画面にそのまま出せる短い文。 */
    val reason: String
)

/**
 * 書き出すものの全部。[exportContents] が選んだものから組み立てる。
 *
 * [cards] は選んだカード（選んだ順）の後に、自動で加えたカード（一覧の順）が続く。
 */
data class ExportContents(
    val cards: List<CardDef>,
    val decks: List<Deck>,
    /** [cards] が使っている属性・種族・カテゴリ・カウンターだけ（一覧の順）。 */
    val master: MasterData,
    /** 選ばれていなかったが、使うので加えたカード。 */
    val added: List<AddedForExport>
)

/**
 * 書き出すと決めたカードとデッキに、それだけで遊べるよう足りないものを加える。
 *
 * - 選んだデッキに入っているカード（デッキだけ選んで中身を外しても、デッキは中身ごと書き出す）。
 * - 効果で出すトークン（「トークンを特殊召喚する」が ID で指すカード）。デュエルはトークンを
 *   一覧から探すので、無いと取り込んだ先で「出すトークンが見つからない」になる（lib-20）。
 * - 効果が名前で名指ししているカード（「「竜の卵」という名前の」の「竜の卵」と同じ名前のカード）。
 *   名前の一部だけを書いた条件（「アララギ」で始まるカード全部、のような書き方）は、
 *   当てはまるカードを全部持っていくと一覧ごと書き出すことになりかねないので、加えない。
 * - 加えたカードが、さらに指しているもの（トークンが出すトークン、など）も、同じように加える。
 * - 最後に、全てのカードが使う属性・種族・カテゴリ・カウンターを加える。
 *
 * [library] に無い ID（消したトークンなど）は加えられないので、そのまま（取り込んだ先でも見つからない）。
 */
fun exportContents(library: Library, cards: List<CardDef>, decks: List<Deck>): ExportContents {
    val chosen = LinkedHashMap<String, CardDef>()
    cards.forEach { chosen.putIfAbsent(it.id, it) }

    val added = LinkedHashMap<String, AddedForExport>()
    fun include(card: CardDef, reason: String) {
        if (card.id in chosen || card.id in added) return
        added[card.id] = AddedForExport(card, reason)
    }

    // デッキの中身。
    decks.forEach { deck ->
        deck.cardIds.distinct().forEach { id ->
            library.card(id)?.let { include(it, "デッキ「${deck.name}」に入っているカード") }
        }
    }

    // 効果が指しているカードを、新しく見つからなくなるまで辿る。
    val queue = ArrayDeque<CardDef>().apply { addAll(chosen.values); addAll(added.values.map { it.card }) }
    val seen = mutableSetOf<String>()
    while (queue.isNotEmpty()) {
        val card = queue.removeFirst()
        if (!seen.add(card.id)) continue
        val refs = CardReferences.of(card)
        refs.cards.forEach { id ->
            val target = library.card(id) ?: return@forEach
            val reason = if (target.isToken) "「${card.name}」の効果で出すトークン"
            else "「${card.name}」の効果が指しているカード"
            if (target.id !in chosen && target.id !in added) {
                include(target, reason)
                queue.addLast(target)
            }
        }
        refs.names.forEach { text ->
            library.cards.filter { CardReferences.namesCard(text, it) }.forEach { target ->
                if (target.id !in chosen && target.id !in added) {
                    include(target, "「${card.name}」の効果が名前で指しているカード")
                    queue.addLast(target)
                }
            }
        }
    }

    // 加えたカードは一覧の順に並べる（毎回同じ順で書き出されるように）。
    val order = library.cards.withIndex().associate { (index, card) -> card.id to index }
    val addedInOrder = added.values.sortedBy { order[it.card.id] ?: Int.MAX_VALUE }
    val all = chosen.values.toList() + addedInOrder.map { it.card }

    val used = all.flatMap { CardReferences.of(it).masterIds }.toSet()
    val master = library.master
    return ExportContents(
        cards = all,
        decks = decks,
        master = MasterData(
            attributes = master.attributes.filter { it.id in used },
            races = master.races.filter { it.id in used },
            categories = master.categories.filter { it.id in used },
            counters = master.counters.filter { it.id in used }
        ),
        added = addedInOrder
    )
}
