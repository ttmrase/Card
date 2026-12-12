package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「フィールド」と「モンスターゾーン」（「魔法・罠ゾーン」）を一緒に指す対象指定（RG-13）。
 * 意味は「フィールド」。編集画面はそうまとめて返し、カードの文は保存してある古い値でも「フィールド」と1度だけ書く。
 * 読み込みでは書き換えない。
 */
class ZoneOverlapTest {

    private val mz = ZoneType.MONSTER_ZONE
    private val st = ZoneType.SPELL_TRAP_ZONE
    private val field = ZoneType.FIELD
    private val master = MasterData()

    @Test
    fun `field absorbs the monster and spell-trap zones, other zones stay in order`() {
        assertEquals(listOf(field), mergeOverlappingZones(listOf(mz, field)))
        assertEquals(listOf(field), mergeOverlappingZones(listOf(field, mz, st)))
        assertEquals(listOf(field), mergeOverlappingZones(listOf(st, field)))
        assertEquals(listOf(ZoneType.HAND, field, ZoneType.GRAVEYARD), mergeOverlappingZones(listOf(ZoneType.HAND, mz, ZoneType.GRAVEYARD, field)))
        // フィールドが無ければそのまま（2つのゾーンを並べるのは、重なっていない）。
        assertEquals(listOf(mz, st), mergeOverlappingZones(listOf(mz, st)))
        assertEquals(listOf(ZoneType.DECK, ZoneType.GRAVEYARD), mergeOverlappingZones(listOf(ZoneType.DECK, ZoneType.GRAVEYARD)))
    }

    @Test
    fun `a stored overlapping scope reads as the field and normalises, other scopes stay the same object`() {
        val stored = CardScope(zone = mz, zones = listOf(mz, field))
        assertEquals(listOf(field), stored.zoneList)
        assertEquals(field, stored.mainZone)
        val normal = stored.normalized()
        assertEquals(listOf(field), normal.zones)
        assertEquals(field, normal.zone)
        assertEquals(stored.copy(zone = field, zones = listOf(field)), normal)
        listOf(CardScope(), CardScope(zone = ZoneType.HAND, zones = listOf(ZoneType.DECK, ZoneType.GRAVEYARD)), CardScope(zones = listOf(mz, st)))
            .forEach { assertSame(it, it.normalized()) }
    }

    @Test
    fun `the zone chips never select the field together with one of its zones`() {
        assertEquals(listOf(field), toggleZone(listOf(mz), field))
        assertEquals(listOf(ZoneType.HAND, field), toggleZone(listOf(ZoneType.HAND, mz, st), field))
        assertEquals(listOf(mz), toggleZone(listOf(field), mz))
        assertEquals(listOf(ZoneType.GRAVEYARD, st), toggleZone(listOf(field, ZoneType.GRAVEYARD), st))
        assertEquals(listOf(mz, st), toggleZone(listOf(mz), st))
        // 外す・最後の1つは残す（これまでどおり）。
        assertEquals(listOf(mz), toggleZone(listOf(mz, ZoneType.HAND), ZoneType.HAND))
        assertEquals(listOf(field), toggleZone(listOf(field), field))
        // どの並びからどれを押しても、重なりは生まれない。
        val all = ZoneType.entries
        fun subsets(i: Int): List<List<ZoneType>> = if (i == all.size) listOf(emptyList()) else subsets(i + 1).flatMap { listOf(it, listOf(all[i]) + it) }
        subsets(0).filter { it.isNotEmpty() }.map { mergeOverlappingZones(it) }.distinct().forEach { start ->
            all.forEach { tapped ->
                val after = toggleZone(start, tapped)
                assertEquals("$start + $tapped -> $after", after, mergeOverlappingZones(after))
                assertTrue(after.isNotEmpty())
            }
        }
    }

    @Test
    fun `the card text names the field once for stored data`() {
        val stored = CardScope(who = PlayerRef.OPPONENT, zone = mz, zones = listOf(mz, field), filters = listOf(KindFilter(CardKind.MONSTER)))
        val plain = CardScope(who = PlayerRef.OPPONENT, zone = field, filters = listOf(KindFilter(CardKind.MONSTER)))
        val text = EffectTextRenderer.scopeToText(stored, master)
        assertEquals(EffectTextRenderer.scopeToText(plain, master), text)
        assertFalse(text, text.contains("モンスターゾーン"))
        assertEquals(1, Regex("フィールド").findAll(text).count())
        val card = CardDef(id = "s", name = "一掃", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DestroyAction(stored))))))
        val rendered = EffectTextRenderer.renderGenerated(card, master)
        assertFalse(rendered, rendered.contains("フィールドまたは") || rendered.contains("またはフィールド"))
    }

    @Test
    fun `loading keeps the stored zones as written`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val stored = CardScope(zone = mz, zones = listOf(mz, field))
        val text = json.encodeToString(CardScope.serializer(), stored)
        val back = json.decodeFromString(CardScope.serializer(), text)
        assertEquals(stored, back)
        assertEquals(listOf(mz, field), back.zones)
        assertEquals(text, json.encodeToString(CardScope.serializer(), back))
    }

    @Test
    fun `the engine reaches the same cards through a stored overlapping scope as through the field`() {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.monsterZones[0] = testCard("Bの兵", CardKind.MONSTER)
        b.spellTrapZones[0] = testCard("Bの罠", CardKind.TRAP)
        b.hand += testCard("Bの手札", CardKind.MONSTER)
        for (zones in listOf(listOf(mz, field), listOf(st, field), listOf(field, mz, st))) {
            val stored = engine.candidates(CardScope(zone = zones.first(), zones = zones, selection = SelectionMode.ALL), a)
            val plain = engine.candidates(CardScope(zone = field, selection = SelectionMode.ALL), a)
            assertEquals(zones.toString(), plain, stored)
        }
    }
}
