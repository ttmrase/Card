package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.data.IdRemapper
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手直しした文が古くなったかどうか（editor-ux-21）のテスト。 */
class TextOverrideStaleTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val seed = DefaultData.seed()
    private val master = seed.master
    private val dragon = seed.cards.first { it.name == "アララギの守護竜" }

    private fun overridden(card: CardDef = dragon): CardDef =
        card.withTextOverride(EffectTextRenderer.renderGenerated(card, master) + "（手直し）", master)

    private fun CardDef.withFirstAction(action: Action): CardDef = editEffect { e ->
        e.copy(clauses = e.clauses.mapIndexed { i, c -> if (i == 0) c.copy(actions = listOf(action)) else c })
    }

    @Test
    fun `old data without the new field loads and is never reported as stale`() {
        // この欄ができる前に保存したカード（手直しあり、指紋なし）。
        val old = json.encodeToString(CardDef.serializer(), dragon.copy(textOverride = "昔の手直し"))
            .replace(Regex(",\\s*\"textOverrideBasis\":\\s*null"), "")
        assertFalse(old.contains("textOverrideBasis"))
        val loaded = json.decodeFromString(CardDef.serializer(), old)
        assertNull(loaded.textOverrideBasis)
        assertFalse(isTextOverrideStale(loaded, master))
        // 効果を変えても、元が分からないので古いとは言わない。
        assertFalse(isTextOverrideStale(loaded.withFirstAction(DrawAction(PlayerRef.SELF, 3)), master))

        // 保存してある見本のライブラリもそのまま読めて、古いと言われるカードは無い。
        val golden = javaClass.classLoader!!.getResource("library-golden.json")!!.readText()
        val library = json.decodeFromString(Library.serializer(), golden)
        assertTrue(library.cards.isNotEmpty())
        library.cards.forEach {
            assertNull(it.textOverrideBasis)
            assertFalse(it.name, isTextOverrideStale(it, library.master))
        }
    }

    @Test
    fun `changing the effect after writing the override makes it stale until it is written again`() {
        val card = overridden()
        assertFalse(isTextOverrideStale(card, master))

        val changed = card.withFirstAction(DrawAction(PlayerRef.SELF, 2))
        assertTrue(isTextOverrideStale(changed, master))
        assertTrue(validateCard(changed, master, seed).any { it.target == IssueTarget.Field(CardField.TEXT_OVERRIDE) })

        // 手直しを書き直す（自動生成し直す・文を直す）と、古くなくなる。
        val rewritten = changed.withTextOverride(changed.textOverride, master)
        assertFalse(isTextOverrideStale(rewritten, master))
        // 手直しをやめると指紋も消える。
        val dropped = changed.withTextOverride(null, master)
        assertNull(dropped.textOverride)
        assertNull(dropped.textOverrideBasis)
        assertFalse(isTextOverrideStale(dropped, master))
    }

    @Test
    fun `changes that do not touch the text do not make it stale`() {
        val card = overridden()
        listOf(
            card.copy(id = "other"),
            card.copy(name = "別の名前"),
            card.copy(flavor = "新しいフレーバー"),
            card.copy(atk = 9999, def = 0, level = 8),
            card.copy(imagePath = "/x.png"),
            card.copy(categoryIds = emptyList()),
            card.copy(attributeId = master.attributes.last().id, raceId = master.races.last().id),
            card.copy(textOverride = "書き換えた手直し")
        ).forEach { assertFalse(it.toString(), isTextOverrideStale(it, master)) }
    }

    @Test
    fun `importing with remapped ids keeps it fresh, renaming a category used in the text makes it stale`() {
        val card = overridden(seed.cards.first { it.name == "アララギの巫女" })
        val araragi = master.categories.first { it.name == "アララギ" }
        // 取り込み先に同じ名前のカテゴリが別の ID であると、ID が付け替わる。
        val otherMaster = master.copy(categories = master.categories.map { if (it.id == araragi.id) it.copy(id = "imported") else it })
        val imported = IdRemapper.remapCard(card, mapOf(araragi.id to "imported"))
        assertNotEquals(card.effect, imported.effect)
        assertFalse(isTextOverrideStale(imported, otherMaster))

        val renamed = master.copy(categories = master.categories.map { if (it.id == araragi.id) it.copy(name = "新アララギ") else it })
        assertTrue(isTextOverrideStale(card, renamed))
    }

    /**
     * 文に出る欄を変えたら、必ず指紋も変わること。
     * CardDef の欄を全て並べてあり、欄が増えたらここに足すまでテストが落ちる。
     */
    @Test
    fun `every field that changes the generated text changes the fingerprint`() {
        val base = seed.cards.first { it.name == "アララギの号令" }.copy(uniqueOnField = UniqueScope.OWN_FIELD)
        val mutations: Map<String, (CardDef) -> CardDef> = mapOf(
            "id" to { it.copy(id = "x") },
            "name" to { it.copy(name = "別名") },
            "kind" to { it.copy(kind = CardKind.TRAP) },
            "imagePath" to { it.copy(imagePath = "/a.png") },
            "categoryIds" to { it.copy(categoryIds = emptyList()) },
            "level" to { it.copy(level = 9) },
            "attributeId" to { it.copy(attributeId = master.attributes[2].id) },
            "raceId" to { it.copy(raceId = master.races[3].id) },
            "atk" to { it.copy(atk = 1) },
            "def" to { it.copy(def = 1) },
            "flavor" to { it.copy(flavor = "x") },
            "textOverride" to { it.copy(textOverride = "x") },
            "isToken" to { it.copy(isToken = true) },
            "cannotNormalSummon" to { it.copy(cannotNormalSummon = true) },
            "cannotSpecialSummon" to { it.copy(cannotSpecialSummon = true) },
            "uniqueOnField" to { it.copy(uniqueOnField = UniqueScope.WHOLE_FIELD) },
            "specialSummonOnlyBy" to { it.copy(specialSummonOnlyBy = listOf(KindFilter(CardKind.SPELL))) },
            "selfRestrictions" to { it.copy(selfRestrictions = listOf(RestrictionKind.ATTACK)) },
            "selfPermissions" to { it.copy(selfPermissions = listOf(PermissionKind.DIRECT_ATTACK)) },
            "effect" to { it.editEffect { e -> e.duplicateClause(0) } },
            "continuous" to { it.copy(continuous = listOf(CannotAttackEffect())) },
            "textOverrideBasis" to { it.copy(textOverrideBasis = "x") }
        )
        val descriptor = CardDef.serializer().descriptor
        assertEquals(
            (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet(),
            mutations.keys
        )
        val before = EffectTextRenderer.renderGenerated(base, master)
        val print = textFingerprint(base, master)
        mutations.forEach { (field, mutate) ->
            val changed = mutate(base)
            if (EffectTextRenderer.renderGenerated(changed, master) != before) {
                assertNotEquals("$field は文を変えるので、指紋も変わるはず", print, textFingerprint(changed, master))
            }
        }
    }

    @Test
    fun `the fingerprint is stable across runs and versions`() {
        // この値が変わると、保存済みの手直しが全て「古い」と言われる。計算のしかたを変えないこと。
        val card = CardDef(
            id = "fixed", name = "固定", kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2)))))
        )
        assertEquals(FIXED_FINGERPRINT, textFingerprint(card, MasterData()))
        assertEquals(16, FIXED_FINGERPRINT.length)
    }

    private companion object {
        const val FIXED_FINGERPRINT = "147a1d7f66cc2be8"
    }
}
