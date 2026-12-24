package com.cardforge

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.Library

/**
 * 深く読む CPU（d1）を確かめるライブラリ。学習の確かめのライブラリ6つ（[LearnLibraries]）に、学習の独立した確かめ
 * （review a1）が作った2つを足す：summon（特殊召喚・サーチ・召喚の回数・上級モンスター・強化）と burn（ダメージ・回復・
 * ドロー・手札を捨てる・デッキを削る魔法と罠、守りの固いモンスター）。作り方と種はその確かめと同じ（生成カード 40 種、
 * デッキ3つ：生成カード 15 種を 1〜3 枚ずつ＋スターターで 36〜40 枚）。
 */
internal object DeepLibraries {

    val NAMES = LearnLibraries.NAMES + listOf("summon", "burn")

    fun byName(name: String): LearnLibraries.Lib = when (name) {
        "summon" -> canonical(generated("summon", 9202, listOf(
            LearnLibraries.Slot(4) { _, t -> "type:specialSummon" in t || "type:toHand" in t || "type:extraSummon" in t || "type:ritualSummon" in t },
            LearnLibraries.Slot(3) { c, _ -> c.kind == CardKind.MONSTER && c.level >= 5 },
            LearnLibraries.Slot(2) { _, t -> "type:statBuff" in t || "type:grantEffect" in t || "type:modifyStat" in t || "type:grantProtection" in t },
            LearnLibraries.Slot(1) { c, _ -> c.kind == CardKind.TRAP }
        )))
        "burn" -> canonical(generated("burn", 9101, listOf(
            LearnLibraries.Slot(5) { c, t ->
                c.kind != CardKind.MONSTER && ("type:damage" in t || "type:recover" in t || "type:draw" in t ||
                    "type:discard" in t || "type:payLife" in t || "type:mill" in t)
            },
            LearnLibraries.Slot(3) { c, _ -> c.kind == CardKind.MONSTER && c.def >= 1600 },
            LearnLibraries.Slot(2) { c, t -> c.kind == CardKind.MONSTER && ("type:damage" in t || "type:recover" in t || "type:draw" in t) }
        )))
        else -> LearnLibraries.byName(name)
    }

    /** [LearnLibraries] と同じ：作るたびに変わる UUID を、出てくる順の決まった名前にする（JVM が違っても同じ対戦にする）。 */
    private fun canonical(lib: LearnLibraries.Lib): LearnLibraries.Lib {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val text = json.encodeToString(Library.serializer(), lib.library)
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val map = LinkedHashMap<String, String>()
        val out = uuid.replace(text) { m -> map.getOrPut(m.value) { "v" + map.size.toString().padStart(4, '0') } }
        val library = json.decodeFromString(Library.serializer(), out)
        return LearnLibraries.Lib(lib.name, library, library.decks)
    }

    /** review a1 の作り方：性格どおりの生成カード 40 種、デッキ3つ（生成カード 15 種 × 1〜3 枚＋スターターで 36〜40 枚）。 */
    private fun generated(name: String, seed: Long, slots: List<LearnLibraries.Slot>): LearnLibraries.Lib {
        val base = RgCardGen.base()
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        val gen = RgCardGen(seed, base.master, tokens)
        var lib = base
        val made = ArrayList<CardDef>()
        val total = slots.sumOf { it.weight }
        for (slot in slots) {
            val want = 40 * slot.weight / total
            var got = 0
            var tries = 0
            while (got < want && tries < 6000) {
                tries++
                val c = gen.card(lib)
                if (!slot.fits(c, RgCoverage.typesIn(c))) continue
                made += c
                lib = lib.copy(cards = lib.cards + c)
                got++
            }
        }
        val rng = kotlin.random.Random(seed * 17 + 3)
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val decks = List(3) { i ->
            val ids = ArrayList<String>()
            made.shuffled(rng).take(15).forEach { c -> repeat(rng.nextInt(1, 4)) { ids += c.id } }
            val target = rng.nextInt(36, 41)
            while (ids.size < target) {
                val s = starters[rng.nextInt(starters.size)].id
                if (ids.count { it == s } < 3) ids += s
            }
            Deck(id = "rv-$name-$i", name = "$name-${"ABC"[i]}", cardIds = ids.shuffled(rng))
        }
        return LearnLibraries.Lib(name, lib.copy(decks = decks), decks)
    }
}
