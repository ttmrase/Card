package com.cardforge

import com.cardforge.model.*

/**
 * 速い CPU（f1）の実験のライブラリ。生成したカードのライブラリ（[DeepLibraries]）のほかに、プレイヤーが組みそうなデッキを2つ：
 *
 * - finisher：スターターのデッキ2つに、とどめの効果ダメージを足したもの（「とどめの火花」300 ダメージを3枚、スターターの
 *   「累なる怨嗟」（自分の墓地のモンスター1体につき 200）を2枚）。早いうちは打つと損、相手のライフが減ればとどめになる。
 * - combo：スターターのデッキ2つに、2枚で働く組み合わせを足したもの（「影の分身」500/500 のトークン2体を出す、を3枚と、
 *   「群れの号令」自分の場のモンスターの数だけドロー、を3枚）。号令は場にモンスターがいなければ何も引かない。
 */
internal object FastLibraries {
    val EXTRA = listOf("finisher", "combo")

    fun byName(name: String): LearnLibraries.Lib = when (name) {
        "finisher" -> finisher()
        "combo" -> combo()
        else -> DeepLibraries.byName(name)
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
}
