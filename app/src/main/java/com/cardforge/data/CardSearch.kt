package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import java.text.Normalizer
import java.util.Locale

// ---------------------------------------------------------------------------
// カードの検索（lib-11）。
//
// 見る文字: カード名・効果の文（自動で作る文。手直しした文があればそれも）・属性・種族・カテゴリの名前・
// 種類（「モンスター」「魔法」「罠」とそれぞれの「〜カード」、トークンなら「トークン」）。
// 空白で区切った語は「全部を含む」（「アララギ 魔法」はアララギの魔法カード）。
// 全角と半角・英字の大文字と小文字・ひらがなとカタカナの違いは無視する（「どらごん」「ﾄﾞﾗｺﾞﾝ」でドラゴン族が出る）。
//
// 効果の文を作るのは軽くないので、1文字打つたびに全カードの文を作り直さないよう [CardSearchIndex] に
// カードごとの「探す文字」を作り置きする。カード1,000枚でも、1回の絞り込みは1ミリ秒ほど（CardSearchTest で測る）。
//
// 使い方（画面）:
//   val index = remember(library.cards, library.master) { CardSearchIndex(library.cards, library.master) }
//   val visible = library.cards.filter { … && index.matches(it, query) }
// これまでの名前だけの検索は [cardNameMatches]。
// ---------------------------------------------------------------------------

/**
 * 検索で比べるときの文字の形。全角・半角（NFKC）、英字の大文字・小文字、カタカナ・ひらがな（ひらがなにそろえる）の
 * 違いを消す。漢字や記号はそのまま。
 */
fun searchKey(text: String): String {
    val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val out = StringBuilder(folded.length)
    for (ch in folded) {
        // カタカナ（ァ〜ヶ）は、同じ並びのひらがな（ぁ〜ゖ）に置き換える。長音「ー」や「・」はそのまま。
        out.append(if (ch in 'ァ'..'ヶ') ch - KATAKANA_TO_HIRAGANA else ch)
    }
    return out.toString()
}

private const val KATAKANA_TO_HIRAGANA = 0x60

/**
 * 検索欄の文字を、空白（全角の空白も）で区切った語にしたもの。語は [searchKey] の形。
 * 語が無ければ（空・空白だけ）、どのカードも当てはまる。
 */
class CardQuery(val text: String) {
    val terms: List<String> = searchKey(text).split(WHITESPACE).filter { it.isNotEmpty() }

    /** 何も絞り込まない検索か。 */
    val isEmpty: Boolean get() = terms.isEmpty()

    /** [haystack]（[searchKey] の形）が、どの語も含むか。 */
    fun matchesKey(haystack: String): Boolean = terms.all { haystack.contains(it) }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}

/**
 * [card] を探すときに見る文字を、1つにつなげたもの（[searchKey] の形）。
 * 項目の間は改行で区切るので、語が2つの項目にまたがって当てはまることは無い。
 */
fun cardSearchText(card: CardDef, master: MasterData): String {
    val parts = ArrayList<String>(12)
    parts += card.name
    parts += EffectTextRenderer.renderGenerated(card, master)
    card.textOverride?.takeIf { it.isNotBlank() }?.let { parts += it }
    master.attributes.firstOrNull { it.id == card.attributeId }?.let { parts += it.name }
    master.races.firstOrNull { it.id == card.raceId }?.let { parts += it.name }
    for (id in card.categoryIds) {
        // カードの上では「アララギ」のようにかぎ括弧つきで出るので、そのまま打っても当たるようにする。
        master.categories.firstOrNull { it.id == id }?.let { parts += it.name; parts += "「${it.name}」" }
    }
    parts += card.kind.label
    parts += card.kind.label + "カード"
    if (card.isToken) parts += "トークン"
    return searchKey(parts.joinToString("\n"))
}

/**
 * [card] が検索 [query] に当てはまるか。カード1枚を1回だけ調べるとき用（効果の文を毎回作る）。
 * 一覧を打つたびに絞り込むときは [CardSearchIndex] を使う。
 */
fun cardMatches(card: CardDef, query: String, master: MasterData): Boolean {
    val parsed = CardQuery(query)
    return parsed.isEmpty || parsed.matchesKey(cardSearchText(card, master))
}

/**
 * これまでのカード一覧とデッキ編集の検索: カード名だけを見て、英字の大文字・小文字だけを無視する。
 * 空・空白だけなら全部当てはまる。名前だけで探したい画面のために残す。
 */
fun cardNameMatches(card: CardDef, query: String): Boolean =
    query.isBlank() || card.name.contains(query, ignoreCase = true)

/**
 * カードごとの「探す文字」（[cardSearchText]）を作り置きした索引。
 *
 * [previous] を渡すと、そのときから変わっていないカード（同じ CardDef のまま）の文字は作り直さない
 * （属性などの名前が変わったときは全部作り直す）。1枚を保存しただけなら、作り直すのはその1枚になる。
 */
class CardSearchIndex(
    cards: List<CardDef>,
    private val master: MasterData,
    previous: CardSearchIndex? = null
) {
    private val keys: HashMap<String, Entry> = HashMap(cards.size * 2)

    private class Entry(val card: CardDef, val key: String)

    init {
        val reusable = previous?.takeIf { it.master == master }
        for (card in cards) {
            val old = reusable?.keys?.get(card.id)?.takeIf { it.card == card }
            keys[card.id] = old ?: Entry(card, cardSearchText(card, master))
        }
    }

    /** 索引に入っているカードの数。 */
    val size: Int get() = keys.size

    /** [card] の「探す文字」。索引に無い（または中身が変わった）カードはその場で作る。 */
    fun keyOf(card: CardDef): String =
        keys[card.id]?.takeIf { it.card == card }?.key ?: cardSearchText(card, master)

    /** [card] が [query] に当てはまるか。 */
    fun matches(card: CardDef, query: CardQuery): Boolean = query.isEmpty || query.matchesKey(keyOf(card))

    /** [card] が検索欄の文字 [query] に当てはまるか。 */
    fun matches(card: CardDef, query: String): Boolean = matches(card, CardQuery(query))

    /** [cards] のうち [query] に当てはまるものを、並びを変えずに返す。 */
    fun filter(cards: List<CardDef>, query: String): List<CardDef> {
        val parsed = CardQuery(query)
        if (parsed.isEmpty) return cards
        return cards.filter { matches(it, parsed) }
    }

    /** いまの [cards] と [master] の索引。変わっていないカードはこの索引から使い回す。 */
    fun updated(cards: List<CardDef>, master: MasterData): CardSearchIndex = CardSearchIndex(cards, master, this)
}
