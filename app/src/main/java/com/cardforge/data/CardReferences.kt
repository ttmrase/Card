package com.cardforge.data

import com.cardforge.model.CardDef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------------------
// カードのデータの中で、ほかのもの（属性・種族・カテゴリ・カウンター・別のカード）を指している所。
//
// 効果の書き方は種類が多く、入れ子も深い（場合分けの中、「効果を与える」で与える効果の中、
// 「〜の数だけ」の数え方の中…）。欄を1つずつ手で辿ると、新しい種類を足したときに漏れる
// （実際、以前の手書きの辿り方は「与える効果」の場合分け・【制限】・縛りを見ていなかった）。
// そこで、カードを保存と同じ JSON の木にして、欄の名前で見つける。
// 欄の名前はどの型でも同じ意味で使われている（attributeId は必ず属性の ID、など）。
// 新しい型を足すときも、この名前を使えば自動で数えられ、取り込みで貼り替えられる。
// ---------------------------------------------------------------------------

/** 指している先の種類。 */
enum class RefKind { ATTRIBUTE, RACE, CATEGORY, COUNTER, CARD }

/** カードが指しているもの。ID は種類ごと。[names] は「「〜」という名前の」で書いた文字。 */
data class CardRefs(
    val attributes: Set<String> = emptySet(),
    val races: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val counters: Set<String> = emptySet(),
    /** 「トークンを特殊召喚する」で出すカードの ID。 */
    val cards: Set<String> = emptySet(),
    /** 名前の条件（NameFilter）に書いた文字。 */
    val names: Set<String> = emptySet()
) {
    /** 属性・種族・カテゴリ・カウンターの ID をまとめたもの。 */
    val masterIds: Set<String> get() = attributes + races + categories + counters

    fun ids(kind: RefKind): Set<String> = when (kind) {
        RefKind.ATTRIBUTE -> attributes
        RefKind.RACE -> races
        RefKind.CATEGORY -> categories
        RefKind.COUNTER -> counters
        RefKind.CARD -> cards
    }
}

object CardReferences {

    /** 欄の名前 → 指している先の種類。取り込みの貼り替え（ImportPlan の REF_FIELDS）もこの表を使う。 */
    val fields: Map<String, RefKind> get() = keys

    private val keys: Map<String, RefKind> = mapOf(
        "attributeId" to RefKind.ATTRIBUTE,
        "raceId" to RefKind.RACE,
        "categoryId" to RefKind.CATEGORY,
        "categoryIds" to RefKind.CATEGORY,
        "counterId" to RefKind.COUNTER,
        "tokenCardId" to RefKind.CARD
    )

    /** 名前の条件（NameFilter）の型の印と、文字の欄。 */
    private const val NAME_FILTER_TYPE = "name"
    private const val NAME_FILTER_TEXT = "text"

    private val json = Json { encodeDefaults = true }

    private fun tree(card: CardDef): JsonElement = json.encodeToJsonElement(CardDef.serializer(), card)

    /** [card] が指しているものを全部集める（カード自身の属性・種族・カテゴリも含む）。 */
    fun of(card: CardDef): CardRefs {
        val found = RefKind.entries.associateWith { mutableSetOf<String>() }
        val names = mutableSetOf<String>()
        collect(tree(card), found, names)
        return CardRefs(
            attributes = found.getValue(RefKind.ATTRIBUTE),
            races = found.getValue(RefKind.RACE),
            categories = found.getValue(RefKind.CATEGORY),
            counters = found.getValue(RefKind.COUNTER),
            cards = found.getValue(RefKind.CARD),
            names = names
        )
    }

    private fun collect(element: JsonElement, found: Map<RefKind, MutableSet<String>>, names: MutableSet<String>) {
        when (element) {
            is JsonObject -> {
                if ((element["type"] as? JsonPrimitive)?.content == NAME_FILTER_TYPE) {
                    (element[NAME_FILTER_TEXT] as? JsonPrimitive)?.takeIf { it.isString }?.let { names += it.content }
                }
                element.forEach { (key, value) ->
                    val kind = keys[key]
                    if (kind != null) idsIn(value).forEach { found.getValue(kind) += it } else collect(value, found, names)
                }
            }
            is JsonArray -> element.forEach { collect(it, found, names) }
            else -> Unit
        }
    }

    private fun idsIn(value: JsonElement): List<String> = when (value) {
        is JsonPrimitive -> if (value.isString) listOf(value.content) else emptyList()
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        else -> emptyList()
    }

    /**
     * [card] の中で [mapping] の左の ID を右の ID に貼り替える（属性・種族・カテゴリ・カウンター・トークン）。
     * 何も当てはまらなければ、同じカードをそのまま返す。
     *
     * 1つの表を全ての種類に使うので、属性と種族が同じ ID を持つ・属性の ID がトークンのカード ID と同じ、という
     * ファイルでは、別の種類まで貼り替えてしまう。種類ごとに表を分けられるときは [remapByKind] を使う。
     */
    fun remap(card: CardDef, mapping: Map<String, String>): CardDef =
        if (mapping.isEmpty()) card else remapByKind(card, RefKind.entries.associateWith { mapping })

    /**
     * [card] の中の参照を、種類ごとの表 [mapping] で貼り替える（属性の欄は属性の表だけ、トークンの欄はカードの表だけ）。
     * 表の無い種類は貼り替えない。何も当てはまらなければ、同じカードをそのまま返す。
     * 例: `CardReferences.remapByKind(card, mapOf(RefKind.ATTRIBUTE to mapOf("x" to "attr-1"), RefKind.RACE to mapOf("x" to "race-9")))`
     */
    fun remapByKind(card: CardDef, mapping: Map<RefKind, Map<String, String>>): CardDef {
        if (mapping.values.all { it.isEmpty() }) return card
        var changed = false
        fun swap(value: JsonElement, table: Map<String, String>): JsonElement = when (value) {
            is JsonPrimitive ->
                if (value.isString) table[value.content]?.let { changed = true; JsonPrimitive(it) } ?: value
                else value
            is JsonArray -> JsonArray(value.map { swap(it, table) })
            else -> value
        }
        fun walk(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.mapValues { (key, value) ->
                val kind = keys[key]
                if (kind != null) swap(value, mapping[kind].orEmpty()) else walk(value)
            })
            is JsonArray -> JsonArray(element.map { walk(it) })
            else -> element
        }
        val result = walk(tree(card))
        return if (!changed) card else json.decodeFromJsonElement(CardDef.serializer(), result)
    }

    /** 名前の条件の文字が、そのカードを名指ししているか（前後の空白を除いて、名前と同じ）。 */
    fun namesCard(text: String, card: CardDef): Boolean {
        val wanted = text.trim()
        return wanted.isNotEmpty() && card.name.trim() == wanted
    }
}
