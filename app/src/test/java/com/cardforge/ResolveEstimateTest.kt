package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「最後まで処理できるか」の見積もりは、払う・処理するときと同じ関数でカードを動かした「もしも」の盤面で行う（レビュー b5 の
 * F5-1・F5-2、b9 の依頼）。それまでは、デッキ・手札・空きの数だけを別に数える決まりが手順ごとに書かれていて、実際の処理と
 * 食い違っていた。発動できる一覧に出たら、払えて、最後まで処理できる（デッキを引き切って負けない）ことを、隣の場合と並べて見る。
 */
class ResolveEstimateTest {
    private fun monster(name: String, owner: Int = 0, level: Int = 4) =
        testCard(name, CardKind.MONSTER, level = level).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    private fun spell(name: String, vararg actions: Action, owner: PlayerState) =
        testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = actions.toList()))))
            .also { it.ownerIndex = owner.index; owner.hand += it }

    /** 一覧に出るかと、出たなら発動して決着がつかないこと。 */
    private suspend fun listedAndSafe(engine: GameEngine, state: GameState, card: CardInstance, me: PlayerState): Boolean {
        val listed = engine.isActivatable(card, me)
        if (listed) {
            assertTrue("listed, so it is activated: ${state.log.takeLast(6)}", engine.activateCard(card, me))
            assertFalse("listed, so it resolves without a deck-out: ${state.outcome?.text} ${state.log.takeLast(6)}", state.finished)
        }
        return listed
    }

    // ---- F5-1：発動させたカード・儀式召喚・トークンの行き先 -------------------------------------------------------------

    @Test
    fun `activating a spell from the deck takes it out of the deck before the draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += testSpell("小さな火", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 0 }
        val card = spell("発動して引く", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
    }

    @Test
    fun `with one more card in the deck the same spell is listed and resolves`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += testSpell("小さな火", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 0 }
        a.deck += monster("山札1")
        val card = spell("発動して引く", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals(7900, state.players[1].life)
    }

    @Test
    fun `the draw of a spell activated from the hand counts against the deck`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += testSpell("一枚引く", DrawAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0 }
        val card = spell("発動して引く", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
        a.deck += monster("山札1")
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals(0, a.deck.size)
    }

    @Test
    fun `an activated card with a safe choice keeps the effect listed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        // 手札のモンスター：①1枚ドロー ②相手に100ダメージ。①を選ぶと後のドローで負けるが、②を選べば最後まで処理できる。
        a.hand += testCard("二つの道", CardKind.MONSTER, EffectText(locations = listOf(ActivationLocation.HAND), clauses = listOf(
            EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
        ))).also { it.ownerIndex = 0 }
        val card = spell("発動して引く", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        ui.option = { q, opts -> if (q.info.purpose == PromptPurpose.CHOOSE_EFFECT) opts.indexOfFirst { it.startsWith("②") } else 0 }
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals(7900, state.players[1].life)
    }

    /** 生成したカードの自己対戦（regular 60048001）：互いを「カードを発動する」で発動する手札の魔法で、見積もりが終わらなかった。 */
    @Test
    fun `spells that activate each other from the hand are estimated without endless nesting`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += (0 until 5).map { monster("山札$it") }
        fun chain(name: String) = spell(name, ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        val x = chain("呼び合う一")
        chain("呼び合う二")
        chain("呼び合う三")
        assertTrue(listedAndSafe(engine, state, x, a))
    }

    @Test
    fun `graveyard spells that activate each other in place are estimated without endless nesting`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += (0 until 5).map { monster("山札$it") }
        // 墓地で発動する魔法は、その場で発動するので動かない。互いを発動し合っても、見積もりは1段で止める。
        fun inGrave(name: String) = testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            locations = listOf(ActivationLocation.GRAVEYARD),
            actions = listOf(
                ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.SPELL)), count = 1, excludeSelf = true)),
                DrawAction(PlayerRef.SELF, 1)
            )
        )))).also { it.ownerIndex = 0; a.graveyard += it }
        inGrave("墓の一")
        inGrave("墓の二")
        val starter = spell("墓を起こす", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)), owner = a)
        assertTrue(listedAndSafe(engine, state, starter, a))
    }

    @Test
    fun `a monster material summoned from the deck leaves the deck before the draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("儀式の札")
        onField(monster("素材"), a, 0)
        val card = spell("儀式して引く", MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1
        ), DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
        a.deck += monster("山札1")
        assertTrue(listedAndSafe(engine, state, card, a))
        assertTrue(a.monsterZones.any { it?.card?.name == "儀式の札" })
    }

    @Test
    fun `a token returned to the deck is not counted as a deck card`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        onField(CardInstance(newId(), CardDef(id = newId(), name = "トークン", kind = CardKind.MONSTER, level = 1, isToken = true)), a, 0)
        val card = spell("戻して引く", ToDeckAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
    }

    @Test
    fun `a monster returned to the deck is counted and drawn again`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val m = onField(monster("戻る兵"), a, 0)
        val card = spell("戻して引く", ToDeckAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertTrue(listedAndSafe(engine, state, card, a))
        assertTrue(a.hand.any { it === m })
    }

    @Test
    fun `everything sent from the deck to the hand leaves nothing to draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        // 「全て」は全部を動かす（1枚だけと数えていた）。
        val card = spell("全部拾って引く", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, selection = SelectionMode.ALL)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
    }

    @Test
    fun `special summon from the deck then draw is counted as before`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("呼ぶ札")
        val card = spell("呼んで引く", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)),
            DrawAction(PlayerRef.SELF, 1), owner = a)
        assertFalse(listedAndSafe(engine, state, card, a))
    }

    // ---- F5-2：量・数・場合分けの【条件】は、前のコスト・手順のあとで読む ---------------------------------------------------

    private val graveCount = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 1)

    @Test
    fun `a life cost that grows with an earlier discard is read after the discard`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.life = 1000
        a.hand += monster("捨てる札")
        val card = testSpell("捨てて払う", DamageAction(PlayerRef.OPPONENT, 100), costs = listOf(
            DiscardCost(1), PayLifeCost(0, amountValue = graveCount.copy(multiplier = 1000))
        )).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(engine.isActivatable(card, a))
        a.life = 3000
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals("pays 1000 x the one discarded card", 2000, a.life)
    }

    @Test
    fun `a tribute count that grows with an earlier discard is read after the discard`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.hand += monster("捨てる札")
        val card = testSpell("捨ててリリース", DamageAction(PlayerRef.OPPONENT, 100), costs = listOf(
            DiscardCost(1), TributeCost(0, countValue = graveCount)
        )).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(engine.isActivatable(card, a))
        val m = onField(monster("捧げる兵"), a, 0)
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.graveyard.any { it === m })
    }

    @Test
    fun `a draw count that grows with a banish cost is read after the cost`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.graveyard += monster("墓地0")
        a.banished += monster("除外0")
        val banished = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.BANISHED, selection = SelectionMode.ALL), multiplier = 1)
        val card = testSpell("除外して引く", DrawAction(PlayerRef.SELF, 0, countValue = banished), costs = listOf(BanishFromGraveCost(1)))
            .also { it.ownerIndex = 0; a.hand += it }
        assertFalse(listedAndSafe(engine, state, card, a))
        a.deck += monster("山札1")
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals("draws two: one banished before, one by the cost", 0, a.deck.size)
    }

    @Test
    fun `a first-match branch is judged after the main step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += monster("捨てる札")
        val card = testCard("捨てて分ける", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DiscardAction(PlayerRef.SELF, 1)),
            branchMode = BranchMode.FIRST_MATCH,
            branches = listOf(
                EffectBranch(conditions = listOf(ZoneCountCondition(PlayerRef.SELF, ZoneType.HAND, Cmp.GE, 1)), actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
                EffectBranch(conditions = emptyList(), actions = listOf(DrawAction(PlayerRef.SELF, 2)))
            )
        )))).also { it.ownerIndex = 0; a.hand += it }
        // 捨てたあとは手札が0枚（発動した魔法は場にある）なので、2つ目の「2枚ドロー」になる。
        assertFalse(listedAndSafe(engine, state, card, a))
        a.deck += monster("山札1")
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals(2, a.hand.size)
    }

    @Test
    fun `a first-match branch that still matches after the main step is used`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += listOf(monster("捨てる札"), monster("残る札"))
        val card = testCard("捨てて分ける", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DiscardAction(PlayerRef.SELF, 1)),
            branchMode = BranchMode.FIRST_MATCH,
            branches = listOf(
                EffectBranch(conditions = listOf(ZoneCountCondition(PlayerRef.SELF, ZoneType.HAND, Cmp.GE, 1)), actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
                EffectBranch(conditions = emptyList(), actions = listOf(DrawAction(PlayerRef.SELF, 2)))
            )
        )))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(listedAndSafe(engine, state, card, a))
        assertEquals(7900, state.players[1].life)
    }

    @Test
    fun `a discard cost does not take the monster the effect summons from the hand`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val four = monster("呼ばれる札")
        a.hand += listOf(four, testCard("捨て札", CardKind.SPELL).also { it.ownerIndex = 0 })
        val card = testSpell("捨てて呼ぶ", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)),
            costs = listOf(DiscardCost(1))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(card, a))
    }

    // ---- b9 の依頼：効果で出したモンスターを、同じ効果の後の手順が数える --------------------------------------------------

    @Test
    fun `special summon this card from the hand and raise its attack is activatable`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val m = testCard("出て強まる", CardKind.MONSTER, EffectText(locations = listOf(ActivationLocation.HAND), clauses = listOf(EffectClause(actions = listOf(
            SpecialSummonAction(CardScope(selfOnly = true)),
            ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, 500)
        ))))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(m, a))
        assertTrue(engine.activateCard(m, a))
        assertTrue(a.monsterZones.any { it === m })
        assertEquals(1200 + 500, engine.atkOf(m))
    }

    @Test
    fun `the monster a material summon brings out can be counted by a later step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.hand += monster("儀式の札", level = 4)
        onField(monster("素材"), a, 0)
        val card = spell("儀式して強める", MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1
        ), ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(NameFilter("儀式の札")), count = 1), StatKind.ATK, 300), owner = a)
        assertTrue(listedAndSafe(engine, state, card, a))
        val summoned = a.monsterZones.first { it?.card?.name == "儀式の札" }!!
        assertEquals(1500, engine.atkOf(summoned))
    }

    @Test
    fun `a stat step on a monster that is not summoned by the effect still needs it on the field`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.hand += monster("手札の兵")
        val card = spell("強める", ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 300), owner = a)
        assertFalse(engine.isActivatable(card, a))
    }
}
