package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.Library

/**
 * 深く読む CPU（d1）を確かめるライブラリ。学習の確かめのライブラリ6つ（[LearnLibraries]）に、学習の独立した確かめ
 * （review a1）が作った2つを足す：summon（特殊召喚・サーチ・召喚の回数・上級モンスター・強化）と burn（ダメージ・回復・
 * ドロー・手札を捨てる・デッキを削る魔法と罠、守りの固いモンスター）。作り方と種はその確かめと同じ（生成カード 40 種、
 * デッキ3つ：生成カード 15 種を 1〜3 枚ずつ＋スターターで 36〜40 枚）。
 *
 * [EXTRA] は、深い CPU の独立した確かめ（review d1）が作った3つ（作り方と種はその確かめと同じ）：punish（読む CPU に意地の悪い
 * カード：攻撃・破壊に応じるモンスター、攻撃に応じる罠、トークンを大量に出す効果、効果を3つ以上持つカード）、brawl（戦闘の多い
 * 生成カード）、starter2（スターターのカードで、別のデッキ）。[NAMES] には入れない（既定の対戦の確かめの表は変えない）。
 */
internal object DeepLibraries {

    val NAMES = LearnLibraries.NAMES + listOf("summon", "burn")

    /** review d1 のライブラリ（[NAMES] の外）。 */
    val EXTRA = listOf("punish", "brawl", "starter2")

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
        // review d1 の3つ（RvD1Core の D1.byName と同じ作り方・同じ種）。
        "punish" -> canonical(generated("punish", 9411, listOf(
            LearnLibraries.Slot(4) { c, t -> c.kind == CardKind.MONSTER && ("event:ATTACK_TARGETED" in t || "event:ATTACK_DECLARED" in t || "event:DESTROYED" in t || "event:LEFT_FIELD" in t) },
            LearnLibraries.Slot(3) { c, t -> (c.kind == CardKind.TRAP || "flag:quick" in t) && ("type:destroy" in t || "type:damage" in t || "type:negate" in t || "type:banish" in t) },
            LearnLibraries.Slot(2) { _, t -> "type:createToken" in t },
            LearnLibraries.Slot(2) { c, _ -> (c.effect?.clauses?.size ?: 0) >= 3 }
        ), d1 = D1Shape(size = 44, perDeck = 18)), prefix = "w")
        "brawl" -> canonical(generated("brawl", 9412, listOf(
            LearnLibraries.Slot(6) { c, _ -> c.kind == CardKind.MONSTER && c.atk >= 1500 && (c.effect?.clauses?.size ?: 0) <= 1 },
            LearnLibraries.Slot(2) { c, t -> c.kind == CardKind.SPELL && ("type:modifyStat" in t || "type:destroy" in t) },
            LearnLibraries.Slot(1) { c, _ -> c.kind == CardKind.MONSTER && c.def >= 1800 },
            LearnLibraries.Slot(1) { c, _ -> c.kind == CardKind.TRAP }
        ), d1 = D1Shape()), prefix = "w")
        "starter2" -> canonical(starter2(), prefix = "w")
        else -> LearnLibraries.byName(name)
    }

    /** review d1 の作り方の違い（生成カードの数、デッキごとの生成カードの種類、試す回数、デッキの種と名前）。 */
    private class D1Shape(val size: Int = 40, val perDeck: Int = 15)

    /** review d1 の starter2：A はスターターのデッキ、B・C はスターターのカードのでたらめな 36 枚（その確かめの種）。 */
    private fun starter2(): LearnLibraries.Lib {
        val lib = DefaultData.seed()
        val cards = lib.cards.filter { !it.isToken }
        fun random(id: String, name: String, seed: Long, size: Int): Deck {
            val rng = kotlin.random.Random(seed)
            val ids = ArrayList<String>()
            while (ids.size < size) {
                val c = cards[rng.nextInt(cards.size)]
                if (ids.count { it == c.id } < 3) ids += c.id
            }
            return Deck(id = id, name = name, cardIds = ids)
        }
        val decks = listOf(
            lib.decks.first().copy(id = "d1-starter-A", name = "starter2-A"),
            random("d1-starter-B", "starter2-B", 9413, 36),
            random("d1-starter-C", "starter2-C", 9414, 36)
        )
        return LearnLibraries.Lib("starter2", lib.copy(decks = decks), decks)
    }

    /** [LearnLibraries] と同じ：作るたびに変わる UUID を、出てくる順の決まった名前にする（JVM が違っても同じ対戦にする）。 */
    private fun canonical(lib: LearnLibraries.Lib, prefix: String = "v"): LearnLibraries.Lib {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val text = json.encodeToString(Library.serializer(), lib.library)
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val map = LinkedHashMap<String, String>()
        val out = uuid.replace(text) { m -> map.getOrPut(m.value) { prefix + map.size.toString().padStart(4, '0') } }
        val library = json.decodeFromString(Library.serializer(), out)
        return LearnLibraries.Lib(lib.name, library, library.decks)
    }

    /**
     * review a1 の作り方：性格どおりの生成カード 40 種、デッキ3つ（生成カード 15 種 × 1〜3 枚＋スターターで 36〜40 枚）。
     * [d1] があれば review d1 の作り方（生成カード [D1Shape.size] 種、デッキごとに [D1Shape.perDeck] 種、デッキは 38〜40 枚以上）。
     */
    private fun generated(name: String, seed: Long, slots: List<LearnLibraries.Slot>, d1: D1Shape? = null): LearnLibraries.Lib {
        val base = RgCardGen.base()
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        val gen = RgCardGen(seed, base.master, tokens)
        var lib = base
        val made = ArrayList<CardDef>()
        val total = slots.sumOf { it.weight }
        for (slot in slots) {
            val want = (d1?.size ?: 40) * slot.weight / total
            var got = 0
            var tries = 0
            while (got < want && tries < (if (d1 != null) 8000 else 6000)) {
                tries++
                val c = gen.card(lib)
                if (!slot.fits(c, RgCoverage.typesIn(c))) continue
                made += c
                lib = lib.copy(cards = lib.cards + c)
                got++
            }
        }
        val rng = kotlin.random.Random(if (d1 != null) seed * 19 + 5 else seed * 17 + 3)
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val decks = List(3) { i ->
            val ids = ArrayList<String>()
            made.shuffled(rng).take(d1?.perDeck ?: 15).forEach { c -> repeat(rng.nextInt(1, 4)) { ids += c.id } }
            val target = if (d1 != null) maxOf(ids.size, rng.nextInt(38, 41)) else rng.nextInt(36, 41)
            while (ids.size < target) {
                val s = starters[rng.nextInt(starters.size)].id
                if (ids.count { it == s } < 3) ids += s
            }
            Deck(id = (if (d1 != null) "d1-" else "rv-") + "$name-$i", name = "$name-${"ABC"[i]}", cardIds = ids.shuffled(rng))
        }
        return LearnLibraries.Lib(name, lib.copy(decks = decks), decks)
    }
}
