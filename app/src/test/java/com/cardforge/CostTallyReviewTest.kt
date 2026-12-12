package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b4 第4回（r-engine-fuzz-4）：「最後まで処理できるか」（R3-1）と、カードの発動のコスト。
 * - F4-1：デッキ・手札を使うコスト（デッキの上から送る・手札を捨てる・手札のカード自身を送る・デッキや手札のカードを
 *   動かす）を数えずに見積もっていた。払ったあとのドローでデッキが尽きて負ける（広い自己対戦の種 50614004）。
 * - F4-10：番号の効果の発動がカードの発動になると【発動時】の効果も処理するのに、その分を見ていなかった（種 50881004）。
 * - F4-3：カードの【コスト】を、払ったあとの盤面でもう一度払えるかを見て、払えなければ【発動時】の効果を黙って飛ばしていた。
 */
class CostTallyReviewTest {
    private fun monster(name: String) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = 0 }

    // ---- F4-1 ----------------------------------------------------------------------------------------------------

    @Test
    fun `a mill cost is counted before the draw it pays for`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"), monster("山札2"))
        val spell = testSpell("削って引く", DrawAction(PlayerRef.SELF, 2), costs = listOf(MillCost(2))).also { a.hand += it }
        assertFalse("3 deck cards - 2 (cost) < 2 (draw)", engine.isActivatable(spell, a))
        assertEquals("効果を最後まで処理できる対象がそろっていない。", engine.whyCannotActivate(spell, a))
        engine.activateCard(spell, a)
        assertFalse("A must not deck out: ${state.outcome?.text}", state.finished)
        assertEquals("nothing was paid", 3, a.deck.size)
    }

    @Test
    fun `a mill cost leaving enough cards for the draw is still offered`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(4) { monster("山札$it") }
        val spell = testSpell("削って引く", DrawAction(PlayerRef.SELF, 2), costs = listOf(MillCost(2))).also { a.hand += it }
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals(0, a.deck.size)
        assertFalse(state.finished)
    }

    @Test
    fun `a discard cost is counted before a linked discard step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = testCard("二度捨て", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            costs = listOf(DiscardCost(1)),
            actions = listOf(DiscardAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 1000)),
            linkedSteps = listOf(1)
        ))))
        a.hand += card
        a.hand += monster("捨てる札")
        assertFalse("the cost takes the only card the effect must discard", engine.isActivatable(card, a))
        engine.activateCard(card, a)
        assertEquals("nothing resolved", 8000, b.life)
        // 手札がもう1枚あれば発動できる（参考）。
        a.hand += monster("もう1枚")
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals(7000, b.life)
    }

    @Test
    fun `a hand monster sending itself as cost does not count itself for the discard step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = testCard("手札の捨て身", CardKind.MONSTER, EffectText(
            locations = listOf(ActivationLocation.HAND),
            costs = listOf(DiscardSelfCost()),
            clauses = listOf(EffectClause(
                actions = listOf(DiscardAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 1000)),
                linkedSteps = listOf(1)
            ))
        )).also { it.ownerIndex = 0 }
        a.hand += card
        assertTrue("only itself in the hand", engine.activatableClauses(card, a).isEmpty())
        a.hand += monster("捨てる札")
        assertEquals("one other card: the discard can be resolved", listOf(0), engine.activatableClauses(card, a))
    }

    @Test
    fun `a cost moving cards from the deck is counted before a draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { monster("山札$it") }
        // 【コスト】デッキのカード2枚を除外する。【効果】2枚ドローする。
        val spell = testSpell(
            "山を削る", DrawAction(PlayerRef.SELF, 2),
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 2), MoveDestination.BANISHED))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(engine.isActivatable(spell, a))
        // デッキか墓地のどちらから取ってもよいなら、墓地で足りる分はデッキに残せる（断りすぎない）。
        a.graveyard += List(2) { monster("墓地$it") }
        val either = testSpell(
            "どちらかを削る", DrawAction(PlayerRef.SELF, 2),
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.DECK, ZoneType.GRAVEYARD), count = 2), MoveDestination.BANISHED))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(either, a))
    }

    @Test
    fun `a cost returning a field card to the hand counts it for a discard step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.monsterZones[0] = monster("場の札").also { it.summonedOnTurn = 1 }
        // 【コスト】自分の場のモンスター1体を手札に戻す。【効果】手札を1枚捨て、1000ダメージ。
        val spell = testCard("戻して捨てる", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), MoveDestination.HAND)),
            actions = listOf(DiscardAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 1000)),
            linkedSteps = listOf(1)
        )))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue("the returned monster can be discarded", engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals(7000, b.life)
    }

    // ---- F4-10 ---------------------------------------------------------------------------------------------------

    private fun twoPart(drawer: PlayerRef = PlayerRef.SELF, kind: CardKind = CardKind.SPELL) = testCard("二段の書", kind, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(drawer, 2))),
        EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
    ))).also { it.ownerIndex = 0 }

    @Test
    fun `a numbered effect that is the card activation is not offered when its on-activation draw cannot resolve`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        val card = twoPart().also { a.hand += it }
        assertFalse("reference: card activation refused", engine.canActivateCardItself(card, a))
        assertTrue("② must not be listed", engine.activatableClauses(card, a).isEmpty())
        engine.activateCard(card, a)
        assertFalse("A must not deck out: ${state.outcome?.text}", state.finished)
        // 2枚あれば、②の発動で【発動時】の2枚ドローもできる。
        a.deck += monster("山札1")
        assertEquals(listOf(1), engine.activatableClauses(card, a))
        assertTrue(engine.activateCard(card, a))
        assertFalse(state.finished)
        assertEquals(7900, state.players[1].life)
    }

    @Test
    fun `the opponent's on-activation draw is counted for a set trap's numbered effect`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.deck += testCard("B山札", CardKind.MONSTER)
        val trap = setTrap(a, twoPart(drawer = PlayerRef.OPPONENT, kind = CardKind.TRAP))
        assertTrue("② of the set trap would make B draw 2 from 1", engine.activatableClauses(trap, a).isEmpty())
        b.deck += testCard("B山札2", CardKind.MONSTER)
        assertEquals(listOf(1), engine.activatableClauses(trap, a))
    }

    @Test
    fun `a face-up spell's numbered effect is not its card activation and ignores the on-activation draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = twoPart().also { it.faceDown = false; a.spellTrapZones[0] = it }
        // もう表になっている（発動を終えた）カードの②は、【発動時】の効果を処理しない。
        assertEquals(listOf(1), engine.activatableClauses(card, a))
    }

    @Test
    fun `two on-activation draws are counted in sequence`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { monster("山札$it") }
        val card = testCard("二度引き", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 2))),
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 2)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        assertFalse("2 + 2 draws from a 3-card deck", engine.canActivateCardItself(card, a))
        a.deck += monster("山札3")
        assertTrue(engine.canActivateCardItself(card, a))
    }

    // ---- 場合分け（このパスの自己対戦で見つけた R3-1 の続き：種 41260003） ------------------------------------------------

    /** 自分は100回復し、場合分け（条件なし）：①相手は1枚ドローする ②相手に300ダメージ（いつでも処理できる）。 */
    private fun branchSpell(mode: BranchMode) = testCard("場合の書", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
        actions = listOf(RecoverAction(PlayerRef.SELF, 100)),
        branchMode = mode,
        branches = listOf(
            EffectBranch(actions = listOf(DrawAction(PlayerRef.OPPONENT, 1))),
            EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        )
    )))).also { it.ownerIndex = 0 }

    @Test
    fun `every branch of an all-matching effect must be resolvable`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = branchSpell(BranchMode.ALL_MATCHING).also { a.hand += it }
        assertFalse("B's deck is empty: the draw branch would deck B out", engine.isActivatable(card, a))
        engine.activateCard(card, a)
        assertFalse("B must not deck out: ${state.outcome?.text}", state.finished)
        b.deck += testCard("B山札", CardKind.MONSTER)
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals(7700, b.life)
        assertEquals(1, b.hand.size)
    }

    @Test
    fun `the first matching branch must be resolvable when only it applies`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = branchSpell(BranchMode.FIRST_MATCH).also { a.hand += it }
        assertFalse("only the draw branch applies, and B's deck is empty", engine.isActivatable(card, a))
        engine.activateCard(card, a)
        assertFalse(state.finished)
    }

    @Test
    fun `one resolvable branch is enough when the player chooses one`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = branchSpell(BranchMode.CHOOSE).also { a.hand += it }
        assertTrue(engine.isActivatable(card, a))
    }

    // ---- F4-3 ----------------------------------------------------------------------------------------------------

    private fun onActivationSpell(name: String, cost: Cost, conditions: List<Condition> = emptyList()) = testCard(name, CardKind.SPELL, EffectText(
        costs = listOf(cost),
        conditions = conditions,
        clauses = listOf(EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))))
    )).also { it.ownerIndex = 0 }

    @Test
    fun `a life cost the player can pay once resolves the on-activation effect`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.life = 1500
        val spell = onActivationSpell("払って撃つ", PayLifeCost(1000)).also { a.hand += it }
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals("cost paid once", 500, a.life)
        assertEquals("the on-activation effect resolves: ${state.log.takeLast(5)}", 7500, b.life)
    }

    @Test
    fun `a discard cost of the only other hand card resolves the on-activation effect`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val spell = onActivationSpell("捨てて撃つ", DiscardCost(1)).also { a.hand += it }
        a.hand += monster("捨てる札")
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals("cost paid once", 1, a.graveyard.count { it.card.name == "捨てる札" })
        assertEquals("the on-activation effect resolves: ${state.log.takeLast(5)}", 7500, b.life)
    }

    @Test
    fun `a card-level condition the cost breaks is not checked again after the payment`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.life = 2500
        // 「自分のライフが2000以上の場合に発動できる。ライフを1000払って発動：500ダメージ」。払うと1500になる。
        val spell = onActivationSpell(
            "条件と払い", PayLifeCost(1000),
            conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.GE, 2000))
        ).also { a.hand += it }
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals(1500, a.life)
        assertEquals(7500, b.life)
    }

    @Test
    fun `an on-activation clause's own condition is still checked when it resolves`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        // ①【発動時】自分のライフが1000以下なら、500ダメージ。②【発動時】300ダメージ。
        val spell = testCard("もしもの書", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(
                mode = ActivationMode.ON_ACTIVATION,
                conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.LE, 1000)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
            ),
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(spell, a))
        assertEquals("only ② resolved", 7700, b.life)
    }
}
