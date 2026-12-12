package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b3 の指摘を直したときに、レビューの再現テストだけでは押さえきれなかった決まり。
 * どれも a143743 では失敗していた。
 */
class ReviewBatch3RulesTest {

    private fun monster(name: String, effect: EffectText? = null, level: Int = 4, atk: Int = 1000) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = 1000, effect = effect))

    private fun spell(name: String, vararg actions: Action, costs: List<Cost> = emptyList(), effect: EffectText? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL,
            effect = effect ?: EffectText(clauses = listOf(EffectClause(costs = costs, actions = actions.toList())))))

    /** 「このカードが墓地へ送られた場合、相手に500ダメージ」（【場所】墓地）。 */
    private fun graveWatcher(name: String) = monster(name, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, selfOnly = true)),
            locations = listOf(ActivationLocation.GRAVEYARD), actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))))))

    // --- RG-4: 場を離れたカード自身の誘発は、離れる前の場所で判定する -----------------------------------

    @Test
    fun `a spell's own leave-the-field trigger resolves where the spell went and is not put back`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // B の表側の永続魔法：「このカードがフィールドを離れた場合、自分は300回復する」（【場所】は書かない＝フィールド）。
        val charm = CardInstance(newId(), CardDef(id = newId(), name = "帰還の符", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.LEFT_FIELD, selfOnly = true)),
                actions = listOf(RecoverAction(PlayerRef.SELF, 300)))))))
        b.spellTrapZones[0] = charm
        val bounce = spell("押し戻し", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE)))
        a.hand += bounce
        assertTrue(engine.activateCard(bounce, a))
        assertEquals("the trigger fired from where the card had been: ${state.log}", 8300, b.life)
        assertTrue("the spell stays in B's hand (not put back on the field, not sent to the graveyard)", b.hand.any { it === charm })
        assertTrue(b.spellsAndTraps.none { it === charm })
    }

    @Test
    fun `a monster's when-destroyed trigger with the default location fires once from the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val knight = monster("自爆騎士", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 800))))))
        b.monsterZones[0] = knight
        // 手札の同じカードは破壊されても場にいなかったので、フィールドの効果は起きない。
        val inHand = monster("自爆騎士", knight.card.effect)
        b.hand += inHand
        val hole = spell("破壊の術", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zones = listOf(ZoneType.MONSTER_ZONE, ZoneType.HAND), selection = SelectionMode.ALL)))
        a.hand += hole
        assertTrue(engine.activateCard(hole, a))
        assertTrue(b.graveyard.any { it === knight } && b.graveyard.any { it === inHand })
        assertEquals("only the one destroyed on the field fires: ${state.log}", 7200, a.life)
    }

    // --- RG-3: どの移動でも「墓地へ送られた」が起きる -------------------------------------------------

    @Test
    fun `a card milled by an effect triggers its own when-sent-to-the-graveyard effect`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += graveWatcher("墓守の霊")
        val mill = spell("墓穴掘り", MillAction(PlayerRef.SELF, 1))
        a.hand += mill
        assertTrue(engine.activateCard(mill, a))
        assertEquals(7500, state.players[1].life)
    }

    @Test
    fun `a monster released for a tribute summon triggers its own effect after the summon`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val watcher = graveWatcher("墓守の霊")
        a.monsterZones[0] = watcher
        val big = monster("大物", level = 6, atk = 2400)
        a.hand += big
        assertTrue(engine.normalSummon(big, a, asSet = false))
        assertTrue(a.monsters.any { it === big })
        assertEquals("the released monster's trigger did not fire: ${state.log}", 7500, state.players[1].life)
        val summoned = state.log.indexOfFirst { it.contains("「大物」を召喚した") }
        val damage = state.log.indexOfFirst { it.startsWith("Bは500ダメージ") }
        assertTrue("the trigger resolves once the summon is done: ${state.log}", summoned in 0 until damage)
    }

    @Test
    fun `a spell sent to the graveyard after it resolves triggers its own effect without a board signal`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val rec = SignalRecorder()
        state.listener = rec
        val book = spell("名残の書", effect = EffectText(clauses = listOf(
            EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
            EffectClause(mode = ActivationMode.MANDATORY, locations = listOf(ActivationLocation.GRAVEYARD),
                conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))))))
        a.hand += book
        assertTrue(engine.activateClauseForTest(book, 0, a))
        assertTrue(a.graveyard.any { it === book })
        assertEquals(7500, state.players[1].life)
        // 魔法・罠が使い終わって墓地へ行くのは、これまでどおり合図にしない（BoardSignalKind の決まり）。
        assertTrue(rec.signals.none { it.card === book && it.kind == BoardSignalKind.SENT_TO_GRAVEYARD })
    }

    // --- RG-5: 見せるコストの枚数 ------------------------------------------------------------------

    @Test
    fun `a reveal cost that needs one dragon cannot be paid without one`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(2) { monster("山札$it") }
        a.hand += CardInstance(newId(), CardDef(id = newId(), name = "魔法X", kind = CardKind.SPELL))
        val card = spell("竜の証", DrawAction(PlayerRef.SELF, 1), costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF,
            zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, selection = SelectionMode.CHOOSE))))
        a.hand += card
        assertFalse(engine.activatableCards(a).any { it === card })
        a.hand += monster("竜")
        assertTrue(engine.activatableCards(a).any { it === card })
    }

    @Test
    fun `choosing nothing at a reveal cost cancels the activation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += List(2) { monster("山札$it") }
        a.hand += monster("竜A")
        a.hand += monster("竜B")
        val card = spell("竜の証", DrawAction(PlayerRef.SELF, 1), costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF,
            zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, selection = SelectionMode.CHOOSE))))
        a.hand += card
        ui.cards = { q -> if (q.info.purpose == PromptPurpose.COST) emptyList() else null }
        assertFalse(engine.activateCard(card, a))
        assertTrue("the spell is back in the hand", a.hand.any { it === card })
        assertTrue("nothing was shown: ${state.log}", state.log.none { it.contains("見せた") || it.contains("発動。") })
    }

    @Test
    fun `an up-to reveal cost asks for at least one card so that choosing nothing means cancel`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += List(2) { monster("山札$it") }
        a.hand += monster("竜A")
        val card = spell("竜の証", DrawAction(PlayerRef.SELF, 1), costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF,
            zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, upTo = true))))
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        val q = ui.of(PromptPurpose.COST).single()
        assertEquals("「〜まで」でも1枚以上（0枚ではやめると区別できない）", 1, q.min)
        assertTrue(state.log.any { it.contains("「竜A」を相手に見せた") })
    }

    // --- RG-6: 見せたのは「その領域にある限り」 ----------------------------------------------------

    @Test
    fun `a card revealed in the deck is hidden again after the deck is shuffled`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val top = monster("天辺の札")
        a.deck += top
        a.deck += List(3) { monster("山札$it") }
        val show = spell("山札透視", RevealAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, selection = SelectionMode.ALL), RevealDuration.PERMANENT))
        a.hand += show
        assertTrue(engine.activateCard(show, a))
        assertTrue(state.mayKnow(top, 1))
        // デッキから1枚選んで手札に加える（そのあとシャッフルする）。天辺の札は選ばない。
        val search = spell("探索", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("山札0")))))
        a.hand += search
        assertTrue(engine.activateCard(search, a))
        assertTrue(a.deck.any { it === top })
        assertFalse("B still sees which deck card it is after the shuffle", state.mayKnow(top, 1))
    }

    // --- RG-11: カードの持ち主 -----------------------------------------------------------------------

    @Test
    fun `a monster taken from the opponent's graveyard returns to its owner's hand and deck`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val dragon = monster("Bの竜")
        b.graveyard += dragon
        a.hand += spell("死者の蘇り", SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD)))
        assertTrue(engine.activateCard(a.hand.last(), a))
        assertTrue(a.monsters.any { it === dragon })
        val bounce = spell("帰還", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE)))
        a.hand += bounce
        assertTrue(engine.activateCard(bounce, a))
        assertTrue("B's monster went to A's hand", b.hand.any { it === dragon })
        assertTrue(a.hand.none { it === dragon })
    }

    // --- RG-14: 大きすぎる数 ------------------------------------------------------------------------

    @Test
    fun `a huge recovery does not overflow the life points`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val heal = spell("大回復", RecoverAction(PlayerRef.SELF, Int.MAX_VALUE), RecoverAction(PlayerRef.SELF, Int.MAX_VALUE))
        a.hand += heal
        assertTrue(engine.activateCard(heal, a))
        assertTrue("life ${a.life}", a.life > 8000)
        assertFalse(state.finished)
    }

    @Test
    fun `a billion tokens stop at the first full zone`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        state.tokenDefs = listOf(CardDef(id = "tok", name = "羊トークン", kind = CardKind.MONSTER, level = 1, isToken = true))
        val flock = spell("羊の大群", CreateTokenAction("tok", countValue = FixedValue(1_000_000_000)))
        a.hand += flock
        val t = System.nanoTime()
        assertTrue(engine.activateCard(flock, a))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2_000)
        assertEquals(5, a.monsters.size)
        assertEquals(1, state.log.count { it.contains("空きが無い") })
    }
}
