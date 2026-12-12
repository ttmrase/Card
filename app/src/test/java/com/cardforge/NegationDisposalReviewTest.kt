package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 発動を無効にされたカードと、応答で動いたカードの片付け。レビュー b4 の F3-1・F3-2（r-engine-fuzz-3）、R3-4（r-engine-rules-3）。
 *
 * - F3-1：カードが動いたかを、相手の応答の後で数えていた。応答が手札に戻した魔法・罠を、【発動後】の片付けが
 *   手札から墓地へ送っていた（ログは「手札に加えた」のまま）。無効にして手札に戻す罠でも同じ。
 * - F3-2：無効にされたモンスター効果のカードを、どこにあっても「破壊」していた。除外ゾーンで使った効果のカードが
 *   墓地へ動き、「破壊された」「墓地へ送られた」の誘発まで起きた。墓地で使ったカードは「破壊された」と書かれ、墓地の
 *   並びが変わった。
 * - R3-4：静寂の結界の「無効にし、そのカードを破壊する」で、無効にされた魔法・罠は破壊されず、黙って墓地へ行っていた
 *   （「破壊された場合」が起きない、「効果では破壊されない」が働かない）。
 */
class NegationDisposalReviewTest {

    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    /** B の伏せ罠：A の魔法・罠ゾーンのカードを全て手札に戻す（[negate] なら先に無効にする）。 */
    private fun bounceTrap(negate: Boolean = false) = testCard(
        "押し戻しの罠", CardKind.TRAP,
        EffectText(clauses = listOf(EffectClause(actions = listOfNotNull(
            NegateAction.takeIf { negate },
            ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL))
        ))))
    )

    private fun negateTrap() = testCard("無効の罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(NegateAction)))))

    private fun respondWith(ui: Scripted, trap: CardInstance) {
        ui.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-1
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-1 a spell returned to the hand by the response stays in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], bounceTrap()))
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(state.log.any { it.contains("「ただのドロー」を手札に加えた") })
        assertTrue("hand=${a.hand.map { it.card.name }} grave=${a.graveyard.map { it.card.name }}",
            a.hand.any { it === spell } && a.graveyard.none { it === spell })
        assertEquals("the draw still resolved", 2, a.hand.size)
    }

    @Test
    fun `F3-1 a card-activation spell returned to the hand by the response stays in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], bounceTrap()))
        val spell = testCard("発動時ドロー", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        )))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue("hand=${a.hand.map { it.card.name }} grave=${a.graveyard.map { it.card.name }}", a.hand.any { it === spell })
    }

    @Test
    fun `F3-1 a set trap returned to the hand by the response stays in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], bounceTrap()))
        val mine = setTrap(a, testCard("こちらの罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))), zone = 2)
        assertTrue(engine.activateCard(mine, a))
        assertTrue("hand=${a.hand.map { it.card.name }} grave=${a.graveyard.map { it.card.name }}", a.hand.any { it === mine })
    }

    @Test
    fun `F3-1 a negated spell that the negating card also returned to the hand stays in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], bounceTrap(negate = true)))
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        engine.activateCard(spell, a)
        assertTrue(state.log.any { it.contains("無効になった") })
        assertTrue("hand=${a.hand.map { it.card.name }} grave=${a.graveyard.map { it.card.name }}", a.hand.any { it === spell })
        assertFalse("not destroyed from the hand: ${state.log}", state.log.any { it.contains("「ただのドロー」は破壊された") })
    }

    @Test
    fun `F3-1 an unanswered spell still goes to the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(a.graveyard.any { it === spell })
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-2
    // ---------------------------------------------------------------------------------------------------------

    private fun ghost(name: String, where: ActivationLocation) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(
        EffectClause(locations = listOf(where), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
    )))

    @Test
    fun `F3-2 a negated monster effect used in the banished zone leaves the card banished`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], negateTrap()))
        val g = ghost("除外の亡霊", ActivationLocation.BANISHED)
        a.banished += g
        assertTrue(engine.activateCard(g, a))
        assertTrue("banished=${a.banished.map { it.card.name }} grave=${a.graveyard.map { it.card.name }}", a.banished.any { it === g })
        assertFalse(state.eventsThisTurn.any { it.card === g && (it.type == GameEventType.DESTROYED || it.type == GameEventType.SENT_TO_GRAVEYARD) })
        assertEquals("negated: no draw", 0, a.hand.size)
    }

    @Test
    fun `F3-2 a negated monster effect used in the graveyard neither says it was destroyed nor moves the card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], negateTrap()))
        val g = ghost("墓地の亡霊", ActivationLocation.GRAVEYARD)
        a.graveyard += listOf(g, monster("先に眠る者"))
        assertTrue(engine.activateCard(g, a))
        assertTrue("log: ${state.log}", state.log.none { it.contains("「墓地の亡霊」は破壊された") })
        assertEquals(listOf("墓地の亡霊", "先に眠る者"), a.graveyard.map { it.card.name })
    }

    @Test
    fun `F3-2 a negated monster effect on the field still destroys the monster`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], negateTrap()))
        val g = ghost("場の亡霊", ActivationLocation.FIELD)
        g.summonedOnTurn = 1
        a.monsterZones[0] = g
        assertTrue(engine.activateCard(g, a))
        assertTrue(a.graveyard.any { it === g })
        assertTrue(state.eventsThisTurn.any { it.card === g && it.type == GameEventType.DESTROYED })
    }

    @Test
    fun `F3-2 a negated hand monster effect is destroyed from the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        respondWith(ui, setTrap(state.players[1], negateTrap()))
        val g = ghost("手札の亡霊", ActivationLocation.HAND)
        a.hand += g
        assertTrue(engine.activateCard(g, a))
        assertTrue(a.graveyard.any { it === g })
        assertTrue(state.log.any { it.contains("「手札の亡霊」は破壊された") })
    }

    @Test
    fun `F3-2 cards in the graveyard or banished zone cannot be destroyed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val gone = monster("眠る者")
        val away = monster("遠い者")
        b.graveyard += listOf(gone, monster("後の者"))
        b.banished += away
        engine.destroy(gone)
        engine.destroy(away)
        assertEquals(listOf("眠る者", "後の者"), b.graveyard.map { it.card.name })
        assertTrue(b.banished.any { it === away })
        assertTrue(state.log.isEmpty())
        // 墓地・除外ゾーンだけを指す破壊の効果は、破壊できるカードが無いので発動できない。
        val sweep = testSpell("墓暴き", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zones = listOf(ZoneType.GRAVEYARD, ZoneType.BANISHED), count = 1)))
        a.hand += sweep
        assertFalse(engine.isActivatable(sweep, a))
        // 手札・場のカードは、これまでどおり破壊できる。
        val inHand = monster("手札の者")
        b.hand += inHand
        val handSweep = testSpell("手札崩し", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.ALL)))
        a.hand += handSweep
        assertTrue(engine.activateCard(handSweep, a))
        assertTrue(b.graveyard.any { it === inHand })
    }

    // ---------------------------------------------------------------------------------------------------------
    // R3-4
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `R3-4 the negated trap is destroyed and its own when-destroyed effect happens`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // ①：相手に500ダメージ。②：【強制】このカードが破壊された場合、自分は1000回復する。
        val trap = testCard("報いの罠", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))),
            EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(event = GameEventType.DESTROYED, selfOnly = true)),
                actions = listOf(RecoverAction(PlayerRef.SELF, 1000)))
        )))
        setTrap(a, trap)
        val barrier = setTrap(b, negateTrap())
        ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(barrier) else null }
        assertTrue(engine.activateClauseForTest(trap, 0, a))
        assertEquals("negated", 8000, b.life)
        assertTrue(a.graveyard.any { it === trap })
        assertTrue(state.log.toString(), state.log.any { it.contains("「報いの罠」は破壊された") })
        assertEquals("its own when-destroyed effect", 9000, a.life)
        assertTrue(state.signals.any { it.kind == BoardSignalKind.DESTROYED && it.card === trap })
    }

    @Test
    fun `R3-4 a negated spell protected from destruction still goes to the graveyard`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        // 自分の魔法・罠ゾーンのカードは、効果では破壊されない。
        a.monsterZones[0] = testCard("守りの像", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantProtectionAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL),
                ProtectionKind.EFFECT_DESTRUCTION, PlayerRef.BOTH))))))
        respondWith(ui, setTrap(state.players[1], negateTrap()))
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(state.log.toString(), state.log.any { it.contains("効果では破壊されない") })
        assertTrue("the activation is over: ${a.spellTrapZones.toList()}", a.graveyard.any { it === spell })
        assertEquals("negated: no draw", 0, a.hand.size)
    }
}
