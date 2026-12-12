package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 見せる効果とコスト。レビュー b3 の2回目（r-engine-generated-2）の RGX-6・RGX-7。
 *
 * - RGX-6：見せたカードの公開の印を、「見せた場合」の誘発のあとで付けていた。誘発が見せたカードを手札へ戻すと、
 *   手札で印が付き、相手にずっと見えたままになった（見せた領域にある間だけ公開、の決まりを破る）。
 * - RGX-7：「手札を2枚見せる」コストの見積もりが、発動する魔法自身を1枚に数えていた。払う時には魔法はもう場に
 *   あるので、発動できる一覧に出たのに【コスト】を支払えない、になった。
 */
class RevealAndCostReviewTest {

    private fun monster(name: String, level: Int = 4) = testCard(name, CardKind.MONSTER, level = level)

    private fun shyTrap() = testCard(
        "恥ずかしがりの罠", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.REVEALED, selfOnly = true)),
                actions = listOf(ToHandAction(CardScope(selfOnly = true))))
        ))
    )

    @Test
    fun `RGX-6 a card moved by its own when-revealed trigger is not left revealed in its new zone`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val shy = setTrap(a, shyTrap())
        val show = testSpell("さらし者", RevealAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL),
            RevealDuration.PERMANENT
        ))
        a.hand += show
        assertTrue(engine.activateCard(show, a))
        assertTrue("the trap went back to the hand: ${state.log.takeLast(4)}", a.hand.any { it === shy })
        assertFalse(
            "the card in A's hand is visible to B for good (revealedUntilTurn=${shy.revealedUntilTurn})",
            state.mayKnow(shy, 1)
        )
    }

    @Test
    fun `RGX-6 a this-turn reveal moved by its trigger is hidden in the hand too`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val shy = setTrap(a, shyTrap())
        val show = testSpell("ちらり", RevealAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL),
            RevealDuration.TURN
        ))
        a.hand += show
        assertTrue(engine.activateCard(show, a))
        assertTrue(a.hand.any { it === shy })
        assertFalse(state.mayKnow(shy, 1))
    }

    @Test
    fun `RGX-6 a revealed card that stays where it was shown stays revealed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val plain = setTrap(a, testCard("ただの罠", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
        ))))
        val show = testSpell("さらし者", RevealAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL),
            RevealDuration.PERMANENT
        ))
        a.hand += show
        assertTrue(engine.activateCard(show, a))
        assertTrue(state.mayKnow(plain, 1))
    }

    @Test
    fun `RGX-6 showing a permanently revealed card again for this turn does not shorten the reveal`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val card = monster("見せっぱなし").also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
        a.hand += card
        val show = testSpell("ちらり", RevealAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL),
            RevealDuration.TURN
        ))
        a.hand += show
        assertTrue(engine.activateCard(show, a))
        state.turn += 1
        assertTrue("still revealed next turn", state.mayKnow(card, 1))
    }

    @Test
    fun `RGX-7 a hand spell with a show-two-cards cost is not listed when only one other card is in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val show2 = testSpell("見せ札", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 2))))
        a.hand += show2
        a.hand += monster("手札の1枚")
        val listed = engine.activatableCards(a).any { it === show2 }
        val activated = engine.activateCard(show2, a)
        assertEquals("listed=$listed but activateCard=$activated (notices ${ui.notices})", listed, activated)
        assertFalse("one other card is not enough", listed)
    }

    @Test
    fun `RGX-7 the same spell is listed and activated with two other cards in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val show2 = testSpell("見せ札", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 2))))
        a.hand += show2
        a.hand += monster("手札の1枚")
        a.hand += monster("手札の2枚目")
        assertTrue(engine.activatableCards(a).any { it === show2 })
        assertTrue("notices ${ui.notices}", engine.activateCard(show2, a))
        val prompt = ui.asked.first { it.prompt.contains("相手に見せるカード") }
        assertTrue("the spell itself is not offered", prompt.candidates.none { it === show2 })
    }

    @Test
    fun `RGX-7 a hand monster's show-cost does not count or offer the monster itself`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val shower = testCard("見せたがり", CardKind.MONSTER, EffectText(clauses = listOf(
            EffectClause(
                locations = listOf(ActivationLocation.HAND),
                costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))),
                actions = listOf(DrawAction(PlayerRef.SELF, 1))
            )
        )))
        a.hand += shower
        // 手札はこのカードだけ。見せられるほかのカードが無いので、発動できる一覧にも出ない。
        assertFalse(engine.isActivatable(shower, a))
        assertFalse(engine.activateCard(shower, a))
        val other = monster("手札の1枚")
        a.hand += other
        assertTrue(engine.isActivatable(shower, a))
        assertTrue("notices ${ui.notices}", engine.activateCard(shower, a))
        val prompt = ui.asked.first { it.prompt.contains("相手に見せるカード") }
        assertEquals(listOf(other), prompt.candidates)
    }

    // 広い自己対戦（seed 5119002・5237002 ほか）で見つかった同じ種類：手札で見せていた魔法を発動すると、
    // 手札から魔法・罠ゾーンへ出すところ（発動の宣言）だけが、見せた印を外していなかった。

    @Test
    fun `RGX-6 a hand spell shown earlier carries no reveal mark onto the field when activated`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val banner = testCard("見せた旗", CardKind.SPELL, EffectText(
            afterActivation = AfterActivation.STAY_ON_FIELD,
            clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)
            )))
        )).also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
        a.hand += banner
        assertTrue(engine.activateCard(banner, a))
        assertTrue(a.spellTrapZones.any { it === banner })
        assertEquals("the hand reveal ended when it left the hand", -1, banner.revealedUntilTurn)
    }

    @Test
    fun `RGX-6 a cancelled activation puts the hand spell back still shown`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val spell = testSpell("やめる札", DrawAction(PlayerRef.SELF, 1), costs = listOf(DiscardCost(count = 1)))
            .also { it.revealedUntilTurn = state.turn }
        a.hand += spell
        a.hand += monster("捨てられる1枚")
        ui.cards = { asked -> if (asked.info.cancellable) emptyList() else null }
        assertFalse(engine.activateCard(spell, a))
        assertTrue("back in the hand", a.hand.any { it === spell })
        assertEquals("nothing happened, so it is still shown this turn", state.turn, spell.revealedUntilTurn)
    }
}
