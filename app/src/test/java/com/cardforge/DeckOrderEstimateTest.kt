package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 決まり K（レビュー b6 第9回の F9-6）：見積もりは自分のデッキの並び（誰も知らない）を読まない。
 * (1) ランダムな取り方のまとまり（[GameEngine] の randomOutcomes）は、デッキのカードを並びではなく決まった順でまとめる。
 *     取り方は並んだ順に確かめ、写しの上限では先の取り方が写しを使い、後の取り方は決まった1つで見るので、並びで答えが
 *     変わった（取り方の分け前が小さい盤面：除外ゾーンに16枚の効果）。
 * (2) 儀式召喚の見積もりは、デッキの素材を並びではなく決まった順で選ぶ（上限が無くても並びで答えが変わった）。
 */
class DeckOrderEstimateTest {
    private fun mon(name: String, level: Int = 4) = testCard(name, CardKind.MONSTER, level = level)
    private fun rnd(who: PlayerRef, zone: ZoneType) = CardScope(who = who, zone = zone, count = 1, selection = SelectionMode.RANDOM)

    /** 「自分のデッキからランダムに魔法1枚をセットし、自分の魔法・罠ゾーンのカード1枚を発動する」 with A's deck [first, second, 4 monsters]. */
    private fun listed(heavyFirst: Boolean): Boolean = listed(if (heavyFirst) 0 else 1, if (heavyFirst) 1 else 0)

    /** 同じ盤面で、A のデッキの [heavyAt] 枚目に「重」、[lightAt] 枚目に「軽」、残りに4枚のモンスター。 */
    private fun listed(heavyAt: Int, lightAt: Int): Boolean {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        for (l in 1..8) a.graveyard += mon("墓L$l", l).also { it.ownerIndex = 0 }
        // 16 banished cards with a banished-zone effect: the per-estimate share becomes 1024 / 17
        val banEff = EffectText(clauses = listOf(EffectClause(locations = listOf(ActivationLocation.BANISHED), actions = listOf(RecoverAction(PlayerRef.SELF, 1)))))
        repeat(16) { i -> a.banished += CardInstance(newId(), CardDef(id = "ban$i", name = "除外$i", kind = CardKind.MONSTER, level = 1, effect = banEff)).also { it.ownerIndex = 0 } }
        val heavy = CardInstance(newId(), CardDef(id = "H", name = "重", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
            ToHandAction(rnd(PlayerRef.SELF, ZoneType.GRAVEYARD)), DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED)))))))).also { it.ownerIndex = 0 }
        repeat(6) { b.graveyard += mon("B墓$it", it + 1).also { c -> c.ownerIndex = 1 } }
        val light = CardInstance(newId(), CardDef(id = "P", name = "軽", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = listOf(
            BanishAction(rnd(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)), BanishAction(rnd(PlayerRef.OPPONENT, ZoneType.GRAVEYARD)), RecoverAction(PlayerRef.SELF, 1))))))).also { it.ownerIndex = 0 }
        val filler = List(4) { mon("A山$it").also { c -> c.ownerIndex = 0 } }
        val order = arrayOfNulls<CardInstance>(6)
        order[heavyAt] = heavy
        order[lightAt] = light
        val rest = filler.iterator()
        for (i in order.indices) if (order[i] == null) order[i] = rest.next()
        a.deck += order.map { it!! }
        val s = testSpell("呼び水", SetSpellTrapAction(rnd(PlayerRef.SELF, ZoneType.DECK)), ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, count = 1))).also { it.ownerIndex = 0; a.hand += it }
        return engine.isActivatable(s, a)
    }

    @Test
    fun `the glow does not depend on the order of the player's own deck`() {
        assertEquals(listed(heavyFirst = false), listed(heavyFirst = true))
    }

    @Test
    fun `the glow is the same for every place of the two spells in the deck`() {
        val answers = (0 until 6).flatMap { h -> (0 until 6).filter { it != h }.map { l -> Triple(h, l, listed(h, l)) } }
        assertEquals("answers by (heavy, light) place: $answers", 1, answers.map { it.third }.distinct().size)
    }

    /**
     * Second path, no cap needed: estimateMaterialSummon takes `materialChoices(...).firstOrNull()` over materialPool, which is
     * in candidates order = real deck order for deck materials (not estimateOrder / FIXED_ORDER). 「手札のモンスター1体を、デッキの
     * モンスター1体を素材に儀式召喚し、デッキのレベル5以上の数×3枚ドロー」 with A's deck [Lv8, Lv1, Lv1] or [Lv1, Lv8, Lv1].
     */
    private fun materialListed(highFirst: Boolean): Boolean {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        val hi = mon("高", 8).also { it.ownerIndex = 0 }
        val lo1 = mon("低1", 1).also { it.ownerIndex = 0 }
        val lo2 = mon("低2", 1).also { it.ownerIndex = 0 }
        a.deck += if (highFirst) listOf(hi, lo1, lo2) else listOf(lo1, hi, lo2)
        a.hand += mon("儀式体", 1).also { it.ownerIndex = 0 }
        val s = testSpell("儀式", MaterialSummonAction(summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1),
            DrawAction(PlayerRef.SELF, countValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(LevelFilter(Cmp.GE, 5)), selection = SelectionMode.ALL), multiplier = 3))).also { it.ownerIndex = 0; a.hand += it }
        return engine.isActivatable(s, a)
    }

    @Test
    fun `a material summon from the deck does not read the deck order`() {
        assertEquals(materialListed(highFirst = false), materialListed(highFirst = true))
    }
}
