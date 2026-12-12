package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.EffectPreset
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry

// ===========================================================================
// 属性・種族・カテゴリ・カウンター（マスターデータ）の、使われ方と名前の決まり（lib-18 の中身の部分）。
// ===========================================================================

/** [kind] の項目の一覧。 */
fun MasterData.entries(kind: MasterKind): List<NamedEntry> = when (kind) {
    MasterKind.ATTRIBUTE -> attributes
    MasterKind.RACE -> races
    MasterKind.CATEGORY -> categories
    MasterKind.COUNTER -> counters
}

/** [kind] の一覧を [entries] に置き換えたもの。 */
fun MasterData.withEntries(kind: MasterKind, entries: List<NamedEntry>): MasterData = when (kind) {
    MasterKind.ATTRIBUTE -> copy(attributes = entries)
    MasterKind.RACE -> copy(races = entries)
    MasterKind.CATEGORY -> copy(categories = entries)
    MasterKind.COUNTER -> copy(counters = entries)
}

private fun refKindOf(kind: MasterKind): RefKind = when (kind) {
    MasterKind.ATTRIBUTE -> RefKind.ATTRIBUTE
    MasterKind.RACE -> RefKind.RACE
    MasterKind.CATEGORY -> RefKind.CATEGORY
    MasterKind.COUNTER -> RefKind.COUNTER
}

/** 1枚のカードの、ある項目の使い方。 */
data class MasterUse(
    val card: CardDef,
    /** カードそのものの属性・種族・カテゴリとして持っている。 */
    val asOwn: Boolean,
    /** 効果の中（「闇属性の」「「アララギ」カード」「魔力カウンター」など）で指している。 */
    val inEffect: Boolean
)

/** ある項目を、どのカードと保存した効果が使っているか。 */
data class MasterUsage(
    val kind: MasterKind,
    val entry: NamedEntry,
    /** 使っているカード（一覧の順）。 */
    val cards: List<MasterUse>,
    /** 中で使っている保存した効果。 */
    val presets: List<EffectPreset>
) {
    val cardCount: Int get() = cards.size
    val inUse: Boolean get() = cards.isNotEmpty() || presets.isNotEmpty()

    /** 一覧に添える短い文。例: 「12枚で使用中」「使っているカードはありません」 */
    val label: String
        get() = when {
            cards.isNotEmpty() -> "${cards.size}枚で使用中"
            presets.isNotEmpty() -> "保存した効果${presets.size}個で使用中"
            else -> "使っているカードはありません"
        }

    /**
     * 消すとどうなるかを、確かめの画面に並べる文。使っていなければ空。
     * 中身は LibraryRepository.deleteMasterEntry がしていることそのまま（MasterUsageTest で確かめている）。
     */
    val deletionLines: List<String>
        get() {
            val out = mutableListOf<String>()
            val own = cards.filter { it.asOwn }
            val inEffect = cards.filter { it.inEffect }
            if (own.isNotEmpty()) out += when (kind) {
                MasterKind.ATTRIBUTE -> "${own.size}枚のカードの属性が「なし」になります（${names(own)}）"
                MasterKind.RACE -> "${own.size}枚のカードの種族が「なし」になります（${names(own)}）"
                MasterKind.CATEGORY -> "${own.size}枚のカードから、このカテゴリが外れます（${names(own)}）"
                MasterKind.COUNTER -> ""
            }
            if (inEffect.isNotEmpty()) out += when (kind) {
                MasterKind.COUNTER ->
                    "${inEffect.size}枚のカードの効果がこのカウンターを使っています（${names(inEffect)}）。" +
                        "動きは変わりませんが、名前が「カウンター」と表示されます"
                else ->
                    "${inEffect.size}枚のカードの効果の中で使われています（${names(inEffect)}）。" +
                        "効果の文では「－」と表示され、その条件に当てはまるカードは無くなります"
            }
            if (presets.isNotEmpty()) out += "保存した効果${presets.size}個の中でも使われています"
            return out.filter { it.isNotEmpty() }
        }

    private fun names(uses: List<MasterUse>): String =
        uses.take(3).joinToString("") { "「${it.card.name}」" } + if (uses.size > 3) "ほか${uses.size - 3}枚" else ""
}

/**
 * カードそのものの属性・種族・カテゴリから、[kind] の項目 [entryId] を外したもの。持っていなければ同じカード。
 *
 * カテゴリは、同じものが2回入っていても全部外す（`categoryIds - id` は1つしか外さず、消した項目を指したまま残る）。
 * 効果の中の参照は残す（[LibraryRepository.deleteMasterEntry] の説明のとおり）。ライブラリから項目を消すときと、
 * 編集中のカードの下書きから外すとき（カード編集画面の「属性・種族・カテゴリ」の管理）で同じ決まりを使う。
 */
fun CardDef.withoutOwnEntry(kind: MasterKind, entryId: String): CardDef = when (kind) {
    MasterKind.ATTRIBUTE -> if (attributeId == entryId) copy(attributeId = null) else this
    MasterKind.RACE -> if (raceId == entryId) copy(raceId = null) else this
    MasterKind.CATEGORY ->
        if (entryId in categoryIds) copy(categoryIds = categoryIds.filterNot { it == entryId }) else this
    // カウンターの種類はカード本体には載らない。
    MasterKind.COUNTER -> this
}

/**
 * カテゴリ [categoryId] を付け外ししたもの（カード編集画面のカテゴリのチップ）。付いていれば全部外し、無ければ足す。
 * 同じカテゴリが2回入っているカード（以前の取り込みで作られることがあった）でも、1回押せば外れる。
 */
fun CardDef.togglingCategory(categoryId: String): CardDef =
    if (categoryId in categoryIds) copy(categoryIds = categoryIds.filterNot { it == categoryId })
    else copy(categoryIds = categoryIds + categoryId)

/** 効果の中だけで指している ID（カード自身の属性・種族・カテゴリを除いて集める）。 */
private fun effectRefs(card: CardDef): CardRefs =
    CardReferences.of(card.copy(attributeId = null, raceId = null, categoryIds = emptyList()))

private fun presetRefs(preset: EffectPreset): CardRefs =
    CardReferences.of(CardDef(id = "", name = "", kind = CardKind.SPELL, effect = preset.effect))

/** [kind] の全ての項目について、使われ方を一覧の順に返す。 */
fun Library.masterUsage(kind: MasterKind): List<MasterUsage> {
    val refKind = refKindOf(kind)
    val inEffects = cards.map { effectRefs(it).ids(refKind) }
    val inPresets = effectPresets.map { presetRefs(it).ids(refKind) }
    return master.entries(kind).map { entry ->
        val uses = cards.mapIndexedNotNull { index, card ->
            val own = when (kind) {
                MasterKind.ATTRIBUTE -> card.attributeId == entry.id
                MasterKind.RACE -> card.raceId == entry.id
                MasterKind.CATEGORY -> entry.id in card.categoryIds
                MasterKind.COUNTER -> false
            }
            val inEffect = entry.id in inEffects[index]
            if (own || inEffect) MasterUse(card, own, inEffect) else null
        }
        MasterUsage(kind, entry, uses, effectPresets.filterIndexed { i, _ -> entry.id in inPresets[i] })
    }
}

/** ある項目の使われ方。無い項目なら null。 */
fun Library.masterUsage(kind: MasterKind, entryId: String): MasterUsage? =
    masterUsage(kind).firstOrNull { it.entry.id == entryId }

/**
 * 名前を付けてよいか。だめなら、その理由（画面にそのまま出せる文）。よければ null。
 *
 * 同じ種類の中で、[masterNameKey] の決まり（前後の空白・全角半角・英字の大小を無視）で同じ名前があればだめ。
 * 名前を変えるときは [renaming] にその項目の ID を渡す（自分自身とは比べない。「light」→「Light」は変えられる）。
 * 違う種類どうし（属性「光」とカテゴリ「光」）は重なってよい。
 */
fun MasterData.checkName(kind: MasterKind, name: String, renaming: String? = null): String? {
    if (masterNameKey(name).isEmpty()) return "名前を入れてください。"
    val same = entries(kind).firstOrNull { it.id != renaming && sameMasterName(it.name, name) } ?: return null
    return "同じ名前の${kind.label}「${same.name}」がすでにあります。" +
        if (same.name.trim() != name.trim()) "全角と半角、大文字と小文字の違いは同じ名前として扱います。" else ""
}

/** 保存する名前（前後の空白を除く。全角の空白も）。中の文字は書いたまま残す。 */
fun cleanMasterName(name: String): String = name.trim { it.isWhitespace() || it == '　' }

/**
 * 同じ種類の中で ID が重なっている項目（以前の取り込みで起こりえた）の、2つ目以降に新しい ID を振る。
 *
 * カードの参照はどれも1つ目を指していた（名前を出すときも1つ目が見つかる）ので、2つ目以降を新しい ID に
 * しても、カードの見た目も動きも変わらない。重なったままだと、1つを消すと両方消え、1つの名前を変えると
 * 両方変わってしまう。重なりが無ければ同じものを返す。
 *
 * 新しい ID は元の ID から決まる（「元の ID~2」「~3」…。どの種類の項目とも重ならない番号）。読み込みだけでは
 * ファイルを書き直さないので、起動のたびに同じ ID にならないと、アプリが裏で終了されて戻ってきたカード編集の
 * 下書きや、別の起動で書き出したファイルが、その項目を見失う（r-data-03。以前は起動ごとに乱数の ID だった）。
 */
fun MasterData.withUniqueIds(): MasterData {
    val taken = MasterKind.entries.flatMapTo(HashSet()) { kind -> entries(kind).map { it.id } }
    var result = this
    MasterKind.entries.forEach { kind ->
        val list = result.entries(kind)
        if (list.map { it.id }.toSet().size == list.size) return@forEach
        val seen = mutableSetOf<String>()
        result = result.withEntries(kind, list.map { entry ->
            if (seen.add(entry.id)) return@map entry
            var n = 2
            while ("${entry.id}~$n" in taken) n++
            entry.copy(id = "${entry.id}~$n").also { taken += it.id }
        })
    }
    return result
}
