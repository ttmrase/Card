package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Library
import com.cardforge.model.newId

// ---------------------------------------------------------------------------
// カード一覧の並び順（設定の cardSort / CardSort、lib-07）と、新しいカード・複製したカードが出る場所。
//
// 「新しい順」「古い順」は、ライブラリの並び（library.cards）を作った順として使う。カードに日時は持たせない
// （保存の形を変えずに済み、書き出し・取り込みでも日時の食い違いが起きない）。ライブラリの並びは:
// - 新しく作ったカード・取り込んだ新しいカードは、いちばん後ろに足される → 「新しい順」でいちばん上。
// - 複製は、元のカードのすぐ後ろに入る（[duplicateIn]）→ どの並び順でも元のカードの隣に出る
//   （新しい順なら元のすぐ上、古い順ならすぐ下。名前・レベル・攻撃力・種類の順でも、同じ値なので名前で隣り合う。
//   名前は「（2）」などの複製の番号を外した名前 → 番号の順で比べるので、「竜騎士 ガイア」「勇者！」のように
//   元の名前の続きの名前があっても、「竜騎士（2）」は「竜騎士」のすぐ後ろに来る。ほかに「竜騎士（n）」という
//   名前のカードがあれば、番号の順に並ぶ）。
// - 編集して保存しても位置は変わらない（「最近編集した順」は無い。日時を持たないので作れない）。
//
// 並べ方はどれも「全体の順序」になっている（同じ値どうしは、名前 → ライブラリの位置 → ID の順で必ず決まる）。
// 比べ方が食い違わないので、Java の並べ替えが「Comparison method violates its general contract」で落ちることは無い
// （CardOrderTest が、ランダムなカードの組で確かめる）。
//
// 使い方（画面）: val shown = sortCards(library.cards.filter { … }, settings.cardSort)
// ---------------------------------------------------------------------------

/**
 * [cards] を [sort] の順に並べた新しいリスト。[cards] はライブラリの並び（作った順。絞り込んだ後でもよい）で渡す。
 *
 * - 新しい順: 後ろに足されたものが先。古い順: その逆（ライブラリの並びのまま）。
 * - 名前: 全角・半角、大文字・小文字、ひらがな・カタカナを同じに見て（検索と同じ [searchKey]）、文字コード順。
 *   かなは五十音の並びになる。漢字は読みを知らないので文字コード順。名前の終わりの「（2）」のような複製の番号は
 *   外して比べ、同じ名前どうしは番号の小さい順（番号の無いものが先。「（10）」は「（9）」の後ろ）。
 * - レベル: モンスター（トークンも）を高い順、同じレベルは攻撃力の高い順。魔法・罠はその後ろに種類ごと。
 * - 攻撃力: モンスターを攻撃力の高い順、同じなら レベルの高い順。魔法・罠はその後ろに種類ごと。
 * - 種類: モンスター → 魔法 → 罠 → トークン、それぞれ名前の順。
 * 同じ値どうしは名前の順、名前も同じなら古い順（新しい順の画面でも、同じ値の中は作った順で動かない）。
 */
fun sortCards(cards: List<CardDef>, sort: CardSort): List<CardDef> = cards.sortedWith(CardOrder(sort, cards))

/**
 * [sort] の比べ方。[cards] の並びを「作った順」として使う（[cards] に無いカードは、どれよりも新しい扱い）。
 * 名前の比べる形は1度だけ作って覚えておく（1,000枚を並べても、名前ごとに1回）。
 */
class CardOrder(val sort: CardSort, cards: List<CardDef>) : Comparator<CardDef> {

    private val positions: Map<String, Int> = HashMap<String, Int>(cards.size * 2).also { map ->
        cards.forEachIndexed { index, card -> map.putIfAbsent(card.id, index) }
    }

    private val nameKeys = HashMap<String, NameKey>()

    private fun positionOf(card: CardDef): Int = positions[card.id] ?: Int.MAX_VALUE

    private fun nameKeyOf(card: CardDef): NameKey = nameKeys.getOrPut(card.name) { NameKey.of(card.name) }

    override fun compare(a: CardDef, b: CardDef): Int {
        if (a === b) return 0
        val primary = when (sort) {
            CardSort.NEWEST -> positionOf(b).compareTo(positionOf(a))
            CardSort.OLDEST -> positionOf(a).compareTo(positionOf(b))
            CardSort.NAME -> 0
            CardSort.LEVEL -> compareStats(a, b, levelFirst = true)
            CardSort.ATK -> compareStats(a, b, levelFirst = false)
            CardSort.KIND -> groupOf(a).compareTo(groupOf(b))
        }
        if (primary != 0) return primary
        return tieBreak(a, b)
    }

    /** モンスターを先に（[levelFirst] ならレベル → 攻撃力、でなければ攻撃力 → レベル、どちらも高い順）。ほかは種類の順。 */
    private fun compareStats(a: CardDef, b: CardDef, levelFirst: Boolean): Int {
        val aMonster = a.kind == CardKind.MONSTER
        val bMonster = b.kind == CardKind.MONSTER
        if (aMonster != bMonster) return if (aMonster) -1 else 1
        if (!aMonster) return groupOf(a).compareTo(groupOf(b))
        val level = b.level.compareTo(a.level)
        val atk = b.atk.compareTo(a.atk)
        return if (levelFirst) (if (level != 0) level else atk) else (if (atk != 0) atk else level)
    }

    /**
     * 同じ値どうし: 名前（複製の番号を外した比べる形 → その書き方 → 番号 → 名前全体の比べる形 → そのままの文字）
     * → 古い順 → ID。
     * ここまでで必ず決まる。どれもカードだけで決まる値なので、比べ方は食い違わない。
     */
    private fun tieBreak(a: CardDef, b: CardDef): Int {
        nameKeyOf(a).compareTo(nameKeyOf(b)).let { if (it != 0) return it }
        a.name.compareTo(b.name).let { if (it != 0) return it }
        positionOf(a).compareTo(positionOf(b)).let { if (it != 0) return it }
        return a.id.compareTo(b.id)
    }

    /**
     * 名前の比べる形。NFKC は「（」を「(」(0x28) にするので、そのまま比べると「竜騎士 ガイア」（空白 0x20）や
     * 「勇者！」（「!」0x21）が、元のカードとその複製「竜騎士（2）」「勇者（2）」の間に入ってしまう。
     * そこで複製の番号（[copyName] が付ける形）を外した名前を先に比べる。
     * 比べる形が同じでも書き方の違う名前（「Dragon」と「dragon」、「勇者!」と「勇者！」）は、書き方ごとにまとめてから
     * 番号を比べる（「Dragon」「Dragon（2）」「dragon」「dragon（2）」。それぞれの複製が元の隣に来る）。
     */
    private class NameKey(
        /** 複製の番号を外した名前の比べる形。 */
        val stem: String,
        /** 複製の番号を外した名前（そのままの文字）。 */
        val rawStem: String,
        /** 複製の番号（頭の 0 は外す。番号の無い名前は空）。桁数 → 文字の順で比べると数の順になる（桁がいくら多くても）。 */
        val copyNumber: String,
        /** 名前全体の比べる形。 */
        val full: String
    ) : Comparable<NameKey> {
        override fun compareTo(other: NameKey): Int {
            stem.compareTo(other.stem).let { if (it != 0) return it }
            rawStem.compareTo(other.rawStem).let { if (it != 0) return it }
            copyNumber.length.compareTo(other.copyNumber.length).let { if (it != 0) return it }
            copyNumber.compareTo(other.copyNumber).let { if (it != 0) return it }
            return full.compareTo(other.full)
        }

        companion object {
            fun of(name: String): NameKey {
                val (stem, number) = copySuffixOf(name) ?: (name to "")
                return NameKey(searchKey(stem), stem, number.trimStart('0'), searchKey(name))
            }
        }
    }

    private companion object {
        /** 種類の並び: モンスター → 魔法 → 罠 → トークン。 */
        fun groupOf(card: CardDef): Int = when {
            card.isToken -> 3
            card.kind == CardKind.MONSTER -> 0
            card.kind == CardKind.SPELL -> 1
            else -> 2
        }
    }
}

/**
 * 複製したカードの名前。「名前（2）」「名前（3）」…のうち、[taken] に無い最初のもの
 * （取り込みで「両方残す」を選んだときと同じ付け方）。
 * 元の名前が「（数字）」で終わっていれば、それを外した名前から数える（「X（2）」を複製すると「X（3）」）。
 */
fun copyName(name: String, taken: Collection<String>): String {
    val base = copySuffixOf(name)?.first ?: name
    return uniqueName(base, taken.toSet())
}

private val COPY_SUFFIX = Regex("^(.*)（(\\d+)）$")

/** 「名前（数字）」なら（名前, 数字）。名前が空白だけ（「（2）」など）なら、番号ではなく名前の一部として null。 */
private fun copySuffixOf(name: String): Pair<String, String>? =
    COPY_SUFFIX.matchEntire(name)?.groupValues?.takeIf { it[1].isNotBlank() }?.let { it[1] to it[2] }

/** 複製の結果: 複製を入れたライブラリと、その複製。 */
data class Duplicated(val library: Library, val copy: CardDef)

/**
 * [cardId] のカードを複製したライブラリ。複製は新しい ID と [copyName] の名前を持ち、元のカードのすぐ後ろに入る
 * （どの並び順でも元のカードの隣に出る）。元のカードが無ければ null。
 */
fun Library.duplicateIn(cardId: String, newCardId: String = newId()): Duplicated? {
    val index = cards.indexOfFirst { it.id == cardId }
    if (index < 0) return null
    val source = cards[index]
    val copy = source.copy(id = newCardId, name = copyName(source.name, cards.map { it.name }))
    val list = cards.toMutableList().also { it.add(index + 1, copy) }
    return Duplicated(copy(cards = list), copy)
}
