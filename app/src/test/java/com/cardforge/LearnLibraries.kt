package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.Library

/**
 * CPU の学習を確かめるためのライブラリ（a1）。スターターと、性格の違う生成カードのライブラリ5つ。どれもデッキを3つ持つ
 * （学習に2つ、合わない相手の確かめに1つ）。
 *
 * 生成カードは [RgCardGen]（編集画面が保存を許すカードだけ）から、性格に合うものを選んで作る：
 * 選び方は「何割をどの種類のカードにするか」と、その種類に合うかの判定。同じ種なら同じライブラリになる。
 */
internal object LearnLibraries {

    class Lib(val name: String, val library: Library, val decks: List<Deck>) {
        /** 学習に使う2つのデッキ（A、B）。 */
        val trainDecks: List<Deck> get() = decks.take(2)
        /** 学習に使わない3つ目のデッキ（C：合わない相手の確かめ）。 */
        val otherDeck: Deck get() = decks[2]
    }

    val NAMES = listOf("starter", "beatdown", "effects", "traps", "tokens", "removal")

    /**
     * 独立の確かめ（a1 のレビュー）が作ったライブラリ2つ（a2 で使う）。summon は召喚の流れ（特殊召喚・サーチ・リリースの要る
     * モンスター・強化）、burn はライフを削る・回復・ドロー・捨てる・デッキを削る魔法罠と壁。作り方も id の置き換え方（"v" ＋番号）も
     * レビューのものと同じなので、レビューが保存した学んだこと（id と指紋で引く）がそのまま使える。
     */
    val REVIEW_NAMES = listOf("summon", "burn")

    fun byName(name: String): Lib = if (name in REVIEW_NAMES) canonical(build(name), "v") else canonical(build(name))

    /**
     * ライブラリの中のでたらめな番号（スターターのカード・属性などの id は、作るたびに違う UUID）を、出てくる順の決まった
     * 番号に置き換える。CPU は自分のデッキをカードの id の順に並べて読むので、id が JVM ごとに違うと、同じ種でも対戦が
     * 変わる（a1 で見つけた：同じコードを2つの JVM で打つと、スターターの 160 局のうち 54 局が違った）。ユーザーのライブラリの
     * id は保存されていて変わらないので、実機では問題にならない。
     */
    private fun canonical(lib: Lib, prefix: String = "u"): Lib {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val text = json.encodeToString(Library.serializer(), lib.library)
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val map = LinkedHashMap<String, String>()
        val out = uuid.replace(text) { m -> map.getOrPut(m.value) { prefix + map.size.toString().padStart(4, '0') } }
        val library = json.decodeFromString(Library.serializer(), out)
        return Lib(lib.name, library, library.decks)
    }

    private fun build(name: String): Lib = when (name) {
        "starter" -> starter()
        "beatdown" -> generated(name, 7001, listOf(
            Slot(6) { c, t -> c.kind == CardKind.MONSTER && c.atk >= 1400 && (c.effect == null || c.effect!!.clauses.size == 1) },
            Slot(2) { c, t -> c.kind == CardKind.SPELL && ("type:modifyStat" in t || "type:damage" in t) },
            Slot(1) { c, _ -> c.kind == CardKind.TRAP },
            Slot(1) { c, _ -> c.kind == CardKind.MONSTER }
        ))
        "effects" -> generated(name, 7002, listOf(
            Slot(5) { c, _ -> c.kind == CardKind.MONSTER && (c.effect?.clauses?.size ?: 0) >= 2 },
            Slot(3) { c, _ -> c.kind == CardKind.SPELL && (c.effect?.clauses?.size ?: 0) >= 2 },
            Slot(2) { c, _ -> c.kind != CardKind.MONSTER }
        ))
        "traps" -> generated(name, 7003, listOf(
            Slot(5) { c, _ -> c.kind == CardKind.TRAP },
            Slot(4) { c, _ -> c.kind == CardKind.MONSTER && c.def >= 1500 },
            Slot(1) { c, _ -> c.kind == CardKind.SPELL }
        ))
        "tokens" -> generated(name, 7004, listOf(
            Slot(5) { _, t -> "type:createToken" in t || "type:addCounter" in t || "type:removeCounter" in t ||
                "type:counter" in t || "type:counterCost" in t || "type:counterValue" in t },
            Slot(4) { c, _ -> c.kind == CardKind.MONSTER },
            Slot(1) { c, _ -> c.kind != CardKind.MONSTER }
        ))
        "removal" -> generated(name, 7005, listOf(
            Slot(5) { _, t -> "type:destroy" in t || "type:banish" in t || "type:toHand" in t || "type:toGrave" in t || "type:negate" in t },
            Slot(4) { c, _ -> c.kind == CardKind.MONSTER && c.atk >= 1000 },
            Slot(1) { c, _ -> c.kind != CardKind.MONSTER }
        ))
        // レビューのライブラリ（[REVIEW_NAMES]）。カードの数・デッキの作り方はレビューのまま（40 種、デッキは 36〜40 枚）。
        "burn" -> reviewGenerated(name, 9101, listOf(
            Slot(5) { c, t ->
                c.kind != CardKind.MONSTER && ("type:damage" in t || "type:recover" in t || "type:draw" in t ||
                    "type:discard" in t || "type:payLife" in t || "type:mill" in t)
            },
            Slot(3) { c, _ -> c.kind == CardKind.MONSTER && c.def >= 1600 },
            Slot(2) { c, t -> c.kind == CardKind.MONSTER && ("type:damage" in t || "type:recover" in t || "type:draw" in t) }
        ))
        "summon" -> reviewGenerated(name, 9202, listOf(
            Slot(4) { _, t -> "type:specialSummon" in t || "type:toHand" in t || "type:extraSummon" in t || "type:ritualSummon" in t },
            Slot(3) { c, _ -> c.kind == CardKind.MONSTER && c.level >= 5 },
            Slot(2) { _, t -> "type:statBuff" in t || "type:grantEffect" in t || "type:modifyStat" in t || "type:grantProtection" in t },
            Slot(1) { c, _ -> c.kind == CardKind.TRAP }
        ))
        else -> error("no library $name")
    }

    /** レビューの生成ライブラリ：生成カード 40 種、デッキ3つ（生成カード 15 種を1〜3枚＋スターターで 36〜40 枚）。 */
    private fun reviewGenerated(name: String, seed: Long, slots: List<Slot>): Lib {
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
        return Lib(name, lib.copy(decks = decks), decks)
    }

    /**
     * スターターのライブラリ。デッキは、スターターデッキ（27 枚）と、そこから作った2つ：
     * モンスターの多いデッキと、魔法・罠の多いデッキ（どれもスターターのカードだけ）。
     */
    fun starter(): Lib {
        val lib = DefaultData.seed()
        val base = lib.decks.first()
        val cards = lib.cards.filter { !it.isToken }
        val monsters = cards.filter { it.kind == CardKind.MONSTER && it.tributesRequired == 0 }
        val heavy = cards.filter { it.kind == CardKind.MONSTER && it.tributesRequired > 0 }
        val spells = cards.filter { it.kind != CardKind.MONSTER }
        val rng = kotlin.random.Random(6001)
        fun deck(id: String, name: String, picks: List<Pair<List<CardDef>, Int>>): Deck {
            val ids = ArrayList<String>()
            for ((pool, n) in picks) {
                val shuffled = pool.shuffled(rng)
                var i = 0
                while (ids.count { x -> pool.any { it.id == x } } < n && i < shuffled.size * 3) {
                    val c = shuffled[i % shuffled.size]
                    if (ids.count { it == c.id } < 3) ids += c.id
                    i++
                }
            }
            return Deck(id = id, name = name, cardIds = ids)
        }
        val beat = deck("deck-starter-beat", "スターター・モンスター", listOf(monsters to 21, heavy to 3, spells to 6))
        val tricks = deck("deck-starter-tricks", "スターター・魔法罠", listOf(monsters to 12, heavy to 2, spells to 16))
        val decks = listOf(base.copy(id = "deck-starter"), beat, tricks)
        return Lib("starter", lib.copy(decks = decks), decks)
    }

    /** 性格の1つ：全体の [weight] 割を、[fits] に合うカードにする（[fits] は、カードとその中の種類 [RgCoverage.typesIn]）。 */
    class Slot(val weight: Int, val fits: (CardDef, Set<String>) -> Boolean)

    /** 生成カード 36 種（性格どおりの割合）のライブラリ。デッキは3つ、それぞれ生成カード 14 種（1〜3枚）＋スターターで 30〜36 枚。 */
    private fun generated(name: String, seed: Long, slots: List<Slot>): Lib {
        val base = RgCardGen.base()
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        val gen = RgCardGen(seed, base.master, tokens)
        var lib = base
        val made = ArrayList<CardDef>()
        val total = slots.sumOf { it.weight }
        for (slot in slots) {
            val want = 36 * slot.weight / total
            var got = 0
            var tries = 0
            while (got < want && tries < 4000) {
                tries++
                val c = gen.card(lib)
                if (!slot.fits(c, RgCoverage.typesIn(c))) continue
                made += c
                lib = lib.copy(cards = lib.cards + c)
                got++
            }
        }
        val rng = kotlin.random.Random(seed * 13)
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val decks = List(3) { i ->
            val ids = ArrayList<String>()
            made.shuffled(rng).take(14).forEach { c -> repeat(rng.nextInt(1, 4)) { ids += c.id } }
            val target = rng.nextInt(30, 37)
            while (ids.size < target) {
                val s = starters[rng.nextInt(starters.size)].id
                if (ids.count { it == s } < 3) ids += s
            }
            Deck(id = "deck-$name-$i", name = "$name-${"ABC"[i]}", cardIds = ids.shuffled(rng))
        }
        return Lib(name, lib.copy(decks = decks), decks)
    }
}
