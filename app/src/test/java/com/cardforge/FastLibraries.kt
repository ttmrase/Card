package com.cardforge

import com.cardforge.model.*

/**
 * 速い CPU（f1）の実験のライブラリ。生成したカードのライブラリ（[DeepLibraries]）のほかに、プレイヤーが組みそうなデッキを2つ：
 *
 * - finisher：スターターのデッキ2つに、とどめの効果ダメージを足したもの（「とどめの火花」300 ダメージを3枚、スターターの
 *   「累なる怨嗟」（自分の墓地のモンスター1体につき 200）を2枚）。早いうちは打つと損、相手のライフが減ればとどめになる。
 * - combo：スターターのデッキ2つに、2枚で働く組み合わせを足したもの（「影の分身」500/500 のトークン2体を出す、を3枚と、
 *   「群れの号令」自分の場のモンスターの数だけドロー、を3枚）。号令は場にモンスターがいなければ何も引かない。
 * - control（f1 の独立の確かめのデッキ）：スターターのデッキ2つに、全体破壊「大穴」（お互いのモンスターを全部破壊）を3枚、
 *   手札焼き「嘲りの呪詛」（相手の手札1枚につき 300）を3枚。どちらも、早いうちは打つと損で、見えている数が変わると決め手になる。
 * - 名前の終わりが 20・30（starter20 など）：そのライブラリのデッキ2つを、前から 20 枚・30 枚に切ったもの。small は、スターターの
 *   1つめだけを 20 枚に切ったもの。milldeck は、デッキを削って勝つデッキ（[millDeck]）。どれも p2 の独立の確かめのもの。
 * - hostile（同じく）：効果の文が3つ以上のカードを中心に、トークン・反応する罠を混ぜた生成カードのライブラリ（種 9531）。
 */
internal object FastLibraries {
    val EXTRA = listOf("finisher", "combo", "control", "hostile")

    fun byName(name: String): LearnLibraries.Lib = when (name) {
        "finisher" -> finisher()
        "combo" -> combo()
        "control" -> control()
        "hostile" -> hostile()
        "small" -> cut(DeepLibraries.byName("starter"), name, 20, null)
        "milldeck" -> millDeck()
        else -> Regex("(.+?)(20|30)").matchEntire(name)?.let { m ->
            cut(byName(m.groupValues[1]), name, m.groupValues[2].toInt(), m.groupValues[2].toInt())
        } ?: DeepLibraries.byName(name)
    }

    /** はじめのデッキ2つを、前から [a] 枚・[b] 枚に切る（null は切らない）。20 は組めるデッキのいちばん少ない枚数。 */
    private fun cut(lib: LearnLibraries.Lib, name: String, a: Int?, b: Int?): LearnLibraries.Lib {
        val decks = lib.decks.mapIndexed { i, d ->
            val n = when (i) { 0 -> a; 1 -> b; else -> null }
            if (n == null) d else d.copy(id = "${d.id}-$name", name = "${d.name}-$n", cardIds = d.cardIds.take(n))
        }
        return LearnLibraries.Lib(name, lib.library.copy(decks = decks), decks)
    }

    /**
     * 相手のデッキを削って勝つデッキ（26 枚：3枚削る ×3、4枚削る ×3、2枚引く ×3、自分のデッキを2枚削って1体を破壊する ×2、スターターの
     * 2つめのデッキの初めの 15 枚）と、スターターの1つめのデッキの初めの 30 枚（p2 の独立の確かめのデッキ）。
     */
    private fun millDeck(): LearnLibraries.Lib {
        val wind = spell("p2-wind", "削りの風", MillAction(PlayerRef.OPPONENT, 3))
        val gale = spell("p2-gale", "削りの嵐", MillAction(PlayerRef.OPPONENT, 4))
        val greed = spell("p2-greed", "強欲の札", DrawAction(PlayerRef.SELF, 2))
        val bolt = CardDef(id = "p2-bolt", name = "代償の雷", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(
            costs = listOf(MillCost(2)), actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))))))
        val base = LearnLibraries.byName("starter")
        val a = listOf(wind to 3, gale to 3, greed to 3, bolt to 2).flatMap { (c, n) -> List(n) { c.id } } + base.decks[1].cardIds.take(15)
        val b = base.decks[0].cardIds.take(30)
        val decks = listOf(base.decks[0].copy(id = "p2-milldeck-A", name = "削るデッキ", cardIds = a),
            base.decks[1].copy(id = "p2-milldeck-B", name = "スターター30", cardIds = b)) + base.decks.drop(2)
        return LearnLibraries.Lib("milldeck", base.library.copy(cards = base.library.cards + listOf(wind, gale, greed, bolt), decks = decks), decks)
    }

    private fun spell(id: String, name: String, vararg actions: Action) =
        CardDef(id = id, name = name, kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = actions.toList()))))

    private fun withCards(name: String, added: List<CardDef>, copies: List<Pair<String, Int>>): LearnLibraries.Lib {
        val base = LearnLibraries.byName("starter")
        val library = base.library.copy(cards = base.library.cards + added)
        val extra = copies.flatMap { (id, n) -> List(n) { id } }
        val decks = base.decks.mapIndexed { i, d -> if (i < 2) d.copy(id = "${d.id}-$name", name = "${d.name}＋$name", cardIds = d.cardIds + extra) else d }
        return LearnLibraries.Lib(name, library.copy(decks = decks), decks)
    }

    private fun finisher(): LearnLibraries.Lib {
        val spark = spell("f1-spark", "とどめの火花", DamageAction(PlayerRef.OPPONENT, 300))
        val grudge = LearnLibraries.byName("starter").library.cards.first { it.name == "累なる怨嗟" }
        return withCards("finisher", listOf(spark), listOf(spark.id to 3, grudge.id to 2))
    }

    private fun combo(): LearnLibraries.Lib {
        val token = CardDef(id = "f1-token", name = "分身トークン", kind = CardKind.MONSTER, level = 1, atk = 500, def = 500, isToken = true)
        val split = spell("f1-split", "影の分身", CreateTokenAction(tokenCardId = token.id, count = 2))
        val rally = spell("f1-rally", "群れの号令",
            DrawAction(PlayerRef.SELF, countValue = CountValue(scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), multiplier = 1)))
        return withCards("combo", listOf(token, split, rally), listOf(split.id to 3, rally.id to 3))
    }

    private fun control(): LearnLibraries.Lib {
        val wipe = spell("r4-wipe", "大穴", DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        val taunt = spell("r4-taunt", "嘲りの呪詛", DamageAction(PlayerRef.OPPONENT, amountValue = CountValue(
            scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.ALL), multiplier = 300)))
        return withCards("control", listOf(wipe, taunt), listOf(wipe.id to 3, taunt.id to 3))
    }

    private fun hostile(): LearnLibraries.Lib {
        val slots = listOf(
            LearnLibraries.Slot(6) { c, _ -> (c.effect?.clauses?.size ?: 0) >= 3 },
            LearnLibraries.Slot(2) { _, t -> "type:createToken" in t },
            LearnLibraries.Slot(2) { c, t -> c.kind == CardKind.TRAP && t.any { it.startsWith("event:") } }
        )
        val base = RgCardGen.base()
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        val gen = RgCardGen(9531, base.master, tokens)
        var lib = base
        val made = ArrayList<CardDef>()
        val total = slots.sumOf { it.weight }
        for (slot in slots) {
            val want = 44 * slot.weight / total
            var got = 0
            var tries = 0
            while (got < want && tries < 8000) {
                tries++
                val c = gen.card(lib)
                if (!slot.fits(c, RgCoverage.typesIn(c))) continue
                made += c
                lib = lib.copy(cards = lib.cards + c)
                got++
            }
        }
        val rng = kotlin.random.Random(9531L * 19 + 5)
        val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
        val decks = List(3) { i ->
            val ids = ArrayList<String>()
            made.shuffled(rng).take(18).forEach { c -> repeat(rng.nextInt(1, 4)) { ids += c.id } }
            val target = maxOf(ids.size, rng.nextInt(38, 41))
            while (ids.size < target) {
                val s = starters[rng.nextInt(starters.size)].id
                if (ids.count { it == s } < 3) ids += s
            }
            Deck(id = "r4-hostile-$i", name = "hostile-${"ABC"[i]}", cardIds = ids.shuffled(rng))
        }
        return canonical(LearnLibraries.Lib("hostile", lib.copy(decks = decks), decks))
    }

    /** 作るたびに変わる UUID を、出てくる順の決まった名前にする（[DeepLibraries] と同じ）。 */
    private fun canonical(lib: LearnLibraries.Lib): LearnLibraries.Lib {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val text = json.encodeToString(Library.serializer(), lib.library)
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val map = LinkedHashMap<String, String>()
        val out = uuid.replace(text) { m -> map.getOrPut(m.value) { "r" + map.size.toString().padStart(4, '0') } }
        val library = json.decodeFromString(Library.serializer(), out)
        return LearnLibraries.Lib(lib.name, library, library.decks)
    }
}
