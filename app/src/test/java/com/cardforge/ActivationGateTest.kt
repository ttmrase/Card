package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「いま発動してよいか」は、自分から発動する効果・誘発した効果・フェイズの【強制】の効果・カードの発動の4つの入口で
 * 同じ1つの決まり（GameEngine の gate）を通る（レビュー b5 の F5-3）。それまでは入口ごとに確かめを写していて、
 * 誘発は「モンスターの効果を発動できない」を見ず、フェイズの【強制】は「このカードを発動するターン、〜できない」と
 * 表側で置かれた罠の待ちを見なかった。どれも、もう一方の入口では止まっていた（隣の確かめも並べる）。
 */
class ActivationGateTest {
    private fun monster(name: String, owner: Int = 0) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 相手がドローした場合、相手に500ダメージ（【強制】）。 */
    private fun watcher() = testCard("見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.OPPONENT)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
    ))))

    // ---- 誘発と、発動の制限 ----------------------------------------------------------------------------------------

    @Test
    fun `a monster trigger does not fire while its controller may not activate monster effects`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        onField(watcher(), b, 0)
        val lock = testSpell("封じ", RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ACTIVATE_MONSTER_EFFECT))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(lock, a))
        a.deck += monster("山札0")
        engine.draw(a, 1)
        assertEquals("B may not activate monster effects: ${state.log.takeLast(5)}", 8000, a.life)
        assertTrue(state.log.none { it.startsWith("Bは「見張り」の①を発動") })
    }

    @Test
    fun `the same trigger fires without the restriction`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        onField(watcher(), b, 0)
        a.deck += monster("山札0")
        engine.draw(a, 1)
        assertEquals(7500, a.life)
    }

    @Test
    fun `a restriction on spells does not stop a monster trigger`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        onField(watcher(), b, 0)
        b.restrictions += PlayRestriction(RestrictionKind.ACTIVATE_SPELL, emptyList(), false, state.turn)
        a.deck += monster("山札0")
        engine.draw(a, 1)
        assertEquals(7500, a.life)
    }

    @Test
    fun `the restriction stops an ignition effect too`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted(), turn = 3)
        state.turnPlayerIndex = 1
        val b = state.players[1]
        val m = onField(testCard("起動", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))))), b, 0)
        assertTrue(engine.isActivatable(m, b))
        b.restrictions += PlayRestriction(RestrictionKind.ACTIVATE_MONSTER_EFFECT, emptyList(), false, 3)
        assertFalse(engine.isActivatable(m, b))
        assertEquals("【制限】により、このカードの効果は発動できない。", engine.whyCannotActivate(m, b))
    }

    // ---- フェイズの【強制】の効果 ------------------------------------------------------------------------------------

    /** エンドフェイズに相手に500ダメージ（【強制】）。【制限】このカードを発動するターン、自分は特殊召喚できない。 */
    private fun endPhaseBurner() = testCard("終わりの業火", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(PhaseCondition(listOf(Phase.END), who = PlayerRef.SELF)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)),
        playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, except = false))
    ))))

    @Test
    fun `a mandatory end-phase effect with a play lock does not fire after a special summon this turn`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, phase = Phase.MAIN2)
        val a = state.players[0]
        val b = state.players[1]
        onField(endPhaseBurner(), a, 0)
        a.graveyard += monster("墓地の札")
        val revive = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(revive, a))
        engine.advancePhase() // MAIN2 -> END
        assertEquals("the lock was broken earlier this turn: ${state.log.takeLast(5)}", 8000, b.life)
        assertTrue(state.log.none { it.startsWith("Aは「終わりの業火」の①を発動") })
    }

    @Test
    fun `the same end-phase effect fires when nothing broke the lock`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted(), phase = Phase.MAIN2)
        val a = state.players[0]
        val b = state.players[1]
        onField(endPhaseBurner(), a, 0)
        engine.advancePhase() // MAIN2 -> END
        assertEquals(7500, b.life)
        // 発動したので、このターンはもう特殊召喚できない（制限は発動した時点で掛かる）。
        assertFalse(engine.allowed(a, RestrictionKind.SPECIAL_SUMMON, monster("後の札")))
    }

    /** エンドフェイズに相手に500ダメージ（【強制】）の罠。場に残る。 */
    private fun endPhaseTrap() = testCard("置かれた罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(PhaseCondition(listOf(Phase.END))),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)),
        afterActivation = AfterActivation.STAY_ON_FIELD
    ))))

    @Test
    fun `a trap placed face-up this turn waits a turn before its end-phase effect fires`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, phase = Phase.MAIN2)
        val a = state.players[0]
        val b = state.players[1]
        val trap = endPhaseTrap().also { it.ownerIndex = 0; a.hand += it }
        val place = testSpell("置く", PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)))
            .also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue(engine.activateCard(place, a))
        assertTrue(a.spellTrapZones.any { it === trap } && !trap.faceDown)
        engine.advancePhase() // MAIN2 -> END（置いたターン）
        assertEquals("placed this turn: ${state.log.takeLast(5)}", 8000, b.life)
        // 次の（B の）ターンのエンドフェイズには起きる。罠はどちらのターンでも起きる。
        b.deck += listOf(monster("B山札0", 1), monster("B山札1", 1))
        engine.advancePhase() // END -> B のターン
        while (state.phase != Phase.END && !state.finished) engine.advancePhase()
        assertEquals("a turn later it fires: ${state.log.takeLast(5)}", 7500, b.life)
    }

    @Test
    fun `a trap set face-down last turn fires its end-phase effect as before`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted(), phase = Phase.MAIN2)
        val a = state.players[0]
        val b = state.players[1]
        setTrap(a, endPhaseTrap().also { it.ownerIndex = 0 }, onTurn = 1)
        engine.advancePhase() // MAIN2 -> END
        assertEquals(7500, b.life)
    }

    // ---- 入口どうしが食い違わない -------------------------------------------------------------------------------------

    @Test
    fun `a set spell's trigger does not fire but the spell can be activated by hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        // 伏せた魔法：自分がドローした場合、相手に300ダメージ。伏せた魔法は誘発しない（自分から表にして発動はできる）。
        val spell = testCard("伏せた火", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))),
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
        ))).also { it.ownerIndex = 0; it.faceDown = true; it.setOnTurn = 1; a.spellTrapZones[0] = it }
        a.deck += monster("山札0")
        engine.draw(a, 1)
        assertEquals(8000, state.players[1].life)
        assertEquals(listOf(1), engine.activatableClauses(spell, a))
    }

    @Test
    fun `a card activation is refused while spells may not be activated`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val field = testCard("永続の札", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.canActivateCardItself(field, a))
        a.restrictions += PlayRestriction(RestrictionKind.ACTIVATE_SPELL, emptyList(), false, state.turn)
        assertFalse(engine.canActivateCardItself(field, a))
        assertFalse(engine.isActivatable(field, a))
    }
}
