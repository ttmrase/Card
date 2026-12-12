@file:OptIn(ExperimentalSerializationApi::class)

package com.cardforge

import androidx.compose.runtime.saveable.SaverScope
import com.cardforge.data.DefaultData
import com.cardforge.model.*
import com.cardforge.ui.CardDefDraftSaver
import com.cardforge.ui.DeckDraftSaver
import com.cardforge.ui.MAX_DRAFT_CHARS
import com.cardforge.ui.decodeCardDraft
import com.cardforge.ui.decodeDeckDraft
import com.cardforge.ui.encodeCardDraft
import com.cardforge.ui.encodeDeckDraft
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下書きの Saver（ui/DraftSavers.kt）のテスト。
 *
 * 見本カードは、シリアライザの記述から sealed の階層を全てたどって作る。
 * 効果・条件・コスト・数値・フィルタの種類が後から増えても、自動で見本に入る
 * （入れられない新しい階層ができたら、このテストが落ちて知らせる）。
 */
class DraftSaversTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    // ---- 見本づくり ----------------------------------------------------------

    /** sealed の階層（基底の serialName）→ その階層を読み書きするシリアライザ。 */
    private val hierarchies: Map<String, KSerializer<*>> = listOf<KSerializer<*>>(
        Action.serializer(), Condition.serializer(), Cost.serializer(),
        ValueSpec.serializer(), CardFilter.serializer(), ContinuousEffect.serializer()
    ).associateBy { it.descriptor.serialName }

    /** sealed の記述の、子の記述（serialName が "type" の値になる）。 */
    private fun SerialDescriptor.subclasses(): List<SerialDescriptor> =
        getElementDescriptor(1).elementDescriptors.toList()

    /** [root] からたどれる、全ての sealed の階層。 */
    private fun sealedReachable(root: SerialDescriptor): Map<String, SerialDescriptor> {
        val found = linkedMapOf<String, SerialDescriptor>()
        val seen = mutableSetOf<String>()
        fun walk(d: SerialDescriptor) {
            val name = d.serialName.removeSuffix("?")
            if (!seen.add(name)) return
            when (d.kind) {
                PolymorphicKind.SEALED -> {
                    found[name] = d
                    d.subclasses().forEach(::walk)
                }

                else -> d.elementDescriptors.forEach(::walk)
            }
        }
        walk(root)
        return found
    }

    /**
     * 記述から、全ての欄を埋めた JSON を作る。[depth] が深くなったら、必要な欄だけの小さいものにする
     * （効果を与える効果の中にまた効果…と、どこまでも続かないように）。
     */
    private inner class SampleBuilder {
        private val enumTurn = mutableMapOf<String, Int>()
        private val sealedTurn = mutableMapOf<String, Int>()

        fun build(d: SerialDescriptor, depth: Int): JsonElement = when (d.kind) {
            PrimitiveKind.STRING -> JsonPrimitive("s$depth")
            PrimitiveKind.INT, PrimitiveKind.LONG, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> JsonPrimitive(depth + 2)
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> JsonPrimitive(1.5)
            PrimitiveKind.BOOLEAN -> JsonPrimitive(true)
            PrimitiveKind.CHAR -> JsonPrimitive("c")
            SerialKind.ENUM -> {
                val name = d.serialName.removeSuffix("?")
                val turn = enumTurn.merge(name, 1, Int::plus)!!
                JsonPrimitive(d.getElementName(turn % d.elementsCount))
            }

            StructureKind.LIST ->
                if (depth > MAX_DEPTH) JsonArray(emptyList())
                else JsonArray(listOf(build(d.getElementDescriptor(0), depth + 1)))

            StructureKind.MAP -> JsonObject(emptyMap())
            PolymorphicKind.SEALED -> {
                val subs = d.subclasses()
                val choice = if (depth > MAX_DEPTH) {
                    // 深いところでは、他の欄を持たない小さい子を選ぶ。
                    subs.minBy { sub -> (0 until sub.elementsCount).count { !sub.isElementOptional(it) } }
                } else {
                    val turn = sealedTurn.merge(d.serialName.removeSuffix("?"), 1, Int::plus)!!
                    subs[turn % subs.size]
                }
                subclassSample(choice, depth)
            }

            else -> objectSample(d, depth)
        }

        fun subclassSample(sub: SerialDescriptor, depth: Int): JsonObject =
            JsonObject(mapOf("type" to JsonPrimitive(sub.serialName)) + objectSample(sub, depth))

        private fun objectSample(d: SerialDescriptor, depth: Int): JsonObject {
            val fields = linkedMapOf<String, JsonElement>()
            for (i in 0 until d.elementsCount) {
                val child = d.getElementDescriptor(i)
                if (depth > MAX_DEPTH && d.isElementOptional(i)) continue
                fields[d.getElementName(i)] =
                    if (child.isNullable && depth > MAX_DEPTH) JsonNull else build(child, depth + 1)
            }
            return JsonObject(fields)
        }
    }

    /** 全ての sealed の子を1つずつ入れた見本カード。 */
    private fun everyTypeCard(): CardDef {
        val builder = SampleBuilder()
        val reachable = sealedReachable(CardDef.serializer().descriptor)
        val unknown = reachable.keys - hierarchies.keys
        assertTrue("見本カードに入れ方の分からない階層があります: $unknown。このテストに足してください。", unknown.isEmpty())

        fun <T> samplesOf(serializer: KSerializer<T>): List<T> =
            serializer.descriptor.subclasses().map { sub ->
                json.decodeFromJsonElement(serializer, builder.subclassSample(sub, depth = 1))
            }

        val actions = samplesOf(Action.serializer())
        val conditions = samplesOf(Condition.serializer())
        val costs = samplesOf(Cost.serializer())
        val values = samplesOf(ValueSpec.serializer())
        val filters = samplesOf(CardFilter.serializer())
        val continuous = samplesOf(ContinuousEffect.serializer())

        val clause = EffectClause(
            mode = ActivationMode.MANDATORY,
            locations = ActivationLocation.entries,
            conditions = conditions,
            costs = costs,
            actions = actions +
                values.map { DamageAction(PlayerRef.OPPONENT, amountValue = it) } +
                DestroyAction(CardScope(filters = filters, zones = listOf(ZoneType.FIELD, ZoneType.HAND))),
            branches = listOf(EffectBranch(conditions = conditions.take(2), actions = actions.take(3), optionalSteps = listOf(0), linkedSteps = listOf(1))),
            branchMode = BranchMode.CHOOSE,
            limits = listOf(UsageLimit(LimitScope.CATEGORY, 2, "cat", listOf(0), LimitApplies.ONLY_ONE_KIND)),
            afterActivation = AfterActivation.BANISH,
            quick = true,
            optionalSteps = listOf(0, 2),
            linkedSteps = listOf(1),
            summonLocks = listOf(SummonLock(PlayerRef.BOTH, SummonKind.ANY, filters.take(1), false)),
            playLocks = listOf(PlayLock(PlayerRef.OPPONENT, RestrictionKind.ATTACK, filters.take(2), false)),
            noResponseFrom = PlayerRef.OPPONENT,
            oncePerTurn = true
        )
        return CardDef(
            id = "every-type",
            name = "全部入り",
            kind = CardKind.MONSTER,
            imagePath = "/data/user/0/com.cardforge/files/images/x.jpg",
            categoryIds = listOf("cat"),
            level = 12,
            attributeId = "attr",
            raceId = "race",
            atk = 4000,
            def = 3500,
            flavor = "フレーバー\n2行目「」",
            textOverride = "手直し",
            textOverrideBasis = "0123456789abcdef",
            isToken = true,
            cannotNormalSummon = true,
            cannotSpecialSummon = true,
            uniqueOnField = UniqueScope.WHOLE_FIELD,
            specialSummonOnlyBy = filters,
            selfRestrictions = RestrictionKind.entries,
            selfPermissions = PermissionKind.entries,
            effect = EffectText(
                locations = listOf(ActivationLocation.HAND),
                conditions = conditions,
                costs = costs,
                limits = listOf(UsageLimit(clauseIndices = listOf(0, 1), applies = LimitApplies.EACH)),
                summonLocks = listOf(SummonLock()),
                playLocks = listOf(PlayLock()),
                noResponseFrom = PlayerRef.BOTH,
                afterActivation = AfterActivation.TO_DECK,
                clauses = listOf(clause, clause.copy(mode = ActivationMode.CONTINUOUS, timing = EffectTiming.ON_SUMMON))
            ),
            continuous = continuous
        )
    }

    /** JSON の中の "type" の値を全部集める。 */
    private fun typesIn(element: JsonElement, out: MutableSet<String> = mutableSetOf()): Set<String> {
        when (element) {
            is JsonObject -> {
                element["type"]?.let { out += it.jsonPrimitive.content }
                element.values.forEach { typesIn(it, out) }
            }

            is JsonArray -> element.forEach { typesIn(it, out) }
            else -> Unit
        }
        return out
    }

    // ---- テスト --------------------------------------------------------------

    @Test
    fun `the synthetic card really contains every type of every sealed hierarchy`() {
        val card = everyTypeCard()
        val found = typesIn(json.encodeToJsonElement(CardDef.serializer(), card))
        sealedReachable(CardDef.serializer().descriptor).forEach { (name, d) ->
            val expected = d.subclasses().map { it.serialName }.toSet()
            assertEquals("$name の種類が見本に足りない", emptySet<String>(), expected - found)
        }
        // 数え漏れの確認: 効果の述語だけでも 30 種類以上ある。
        assertTrue(Action.serializer().descriptor.subclasses().size >= 30)
    }

    @Test
    fun `every starter card and the synthetic card survive the draft saver`() {
        val cards = DefaultData.seed().cards + everyTypeCard()
        var largest = 0
        var largestName = ""
        cards.forEach { card ->
            val saved = with(CardDefDraftSaver) { scope.save(card) }!!
            assertEquals(card.name, card, CardDefDraftSaver.restore(saved))
            assertEquals(card, decodeCardDraft(encodeCardDraft(card)!!))
            if (saved.length > largest) {
                largest = saved.length
                largestName = card.name
            }
        }
        val starterLargest = DefaultData.seed().cards.maxOf { encodeCardDraft(it)!!.length }
        println("draft size: largest starter card $starterLargest chars, largest overall $largest chars ($largestName)")
        // 保存状態は全体でおよそ 1MB まで。全部入りの見本でも上限に収まり、普通のカードはずっと小さいこと。
        assertTrue("$largestName: $largest", largest <= MAX_DRAFT_CHARS)
        assertTrue("$starterLargest", starterLargest < 8_000)
    }

    @Test
    fun `deck drafts survive too`() {
        val deck = DefaultData.seed().decks.first().copy(name = "下書き「テスト」\n改行")
        val saved = with(DeckDraftSaver) { scope.save(deck) }!!
        assertEquals(deck, DeckDraftSaver.restore(saved))
        assertEquals(Deck("empty", ""), decodeDeckDraft(encodeDeckDraft(Deck("empty", ""))!!))
    }

    @Test
    fun `no image data can end up in a draft`() {
        // イラストはファイルの場所だけを持つ。バイト列や Base64 を入れる欄がカードに無いこと。
        val byteLike = mutableListOf<String>()
        fun walk(d: SerialDescriptor, path: String, seen: MutableSet<String>) {
            if (!seen.add(d.serialName)) return
            if (d.kind == StructureKind.LIST && d.getElementDescriptor(0).kind == PrimitiveKind.BYTE) byteLike += path
            for (i in 0 until d.elementsCount) walk(d.getElementDescriptor(i), "$path.${d.getElementName(i)}", seen)
        }
        walk(CardDef.serializer().descriptor, "CardDef", mutableSetOf())
        walk(Deck.serializer().descriptor, "Deck", mutableSetOf())
        assertEquals(emptyList<String>(), byteLike)
        val imageFields = (0 until CardDef.serializer().descriptor.elementsCount)
            .map(CardDef.serializer().descriptor::getElementName)
            .filter { it.contains("image", ignoreCase = true) }
        assertEquals(listOf("imagePath"), imageFields)
        // 初期データのカードはイラストを持たない。持つカードでも下書きは場所の文字列だけ。
        val withImage = DefaultData.seed().cards.first().copy(imagePath = "/files/images/a.jpg")
        assertTrue(encodeCardDraft(withImage)!!.contains("\"imagePath\":\"/files/images/a.jpg\""))
    }

    @Test
    fun `an oversized or broken draft is skipped instead of crashing`() {
        val huge = DefaultData.seed().cards.first().copy(flavor = "あ".repeat(MAX_DRAFT_CHARS))
        assertNull(encodeCardDraft(huge))
        assertNull(with(CardDefDraftSaver) { scope.save(huge) })
        assertNull(decodeCardDraft("{ 途中で切れた"))
        assertNull(CardDefDraftSaver.restore("not json"))
        assertFalse(decodeCardDraft(encodeCardDraft(DefaultData.seed().cards.first())!!) == null)
    }

    private companion object {
        const val MAX_DEPTH = 6
    }
}
