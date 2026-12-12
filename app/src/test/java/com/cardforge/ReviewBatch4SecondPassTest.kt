package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b4 第4回（r-engine-fuzz-4）の小さい指摘。
 * - F4-8：払っている最中の「見せた場合」の誘発が、後のコストの数える「直前の処理で扱ったカード」を変えていた。
 *   同じ原因で、効果の途中で起きた誘発も、外側の効果の「〜した数だけ」を変えていた。
 * - F4-2：「このカードを発動するターン、〜できない」を、誘発効果ではこのターンもうしたことに当てていなかった。
 * - F4-6：攻撃宣言への誘発で攻撃対象が場を離れても、相手に応答を聞いていた。
 * - F4-9：効果で表側で置かれた罠が、置いたターンに誘発していた。
 * - F4-W：隠れた情報の見張り（テストの道具）が、1歩の中で一度公開になってからまた隠れたカードの名前を漏れに数えた。
 */
class ReviewBatch4SecondPassTest {
    private fun monster(name: String, owner: Int = 0) = testCard(name, CardKind.MONSTER).also { it.ownerIndex = owner }

    // ---- F4-8 ----------------------------------------------------------------------------------------------------

    @Test
    fun `a reveal trigger during the payment does not change what a later cost counts`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        a.hand += monster("見せ札")
        // A のモンスター：【強制】カードが見せられた場合、デッキから1枚を手札に加える。
        a.monsterZones[0] = testCard("見届け人", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.BOTH)),
            actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1))))))).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        // 【コスト】手札を1枚見せ、直前に扱ったカードの数×9000のライフを払う。
        val spell = testSpell("見せて払う", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1, excludeSelf = true)),
            PayLifeCost(0, amountValue = AffectedCountValue(multiplier = 9000))
        )).also { it.ownerIndex = 0 }
        a.hand += spell
        assertTrue(engine.isActivatable(spell, a))
        val done = engine.activateCard(spell, a)
        assertTrue("listed, so it is paid as estimated: ${state.log}", done)
        assertTrue("the trigger still resolved", state.log.any { it.startsWith("Aは「見届け人」の①を発動") })
        assertEquals(8000, a.life)
    }

    @Test
    fun `a trigger in the middle of an effect does not change what its later step counts`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        // B：「このカードが破壊された場合、相手に100ダメージ」。
        b.monsterZones[0] = testCard("置き土産", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))).also { it.ownerIndex = 1; it.summonedOnTurn = 1 }
        // A：相手のモンスターを全て破壊し、破壊した数×500ダメージ。
        val spell = testSpell(
            "砕いて撃つ",
            DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)),
            DamageAction(PlayerRef.OPPONENT, 0, amountValue = AffectedCountValue(multiplier = 500))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(spell, a))
        assertEquals("the trigger resolved: ${state.log}", 7900, a.life)
        assertEquals("one destroyed x 500: ${state.log}", 7500, b.life)
    }

    // ---- F4-2 ----------------------------------------------------------------------------------------------------

    private fun lockedDrawTrigger(name: String, mode: ActivationMode) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
        mode = mode,
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)),
        playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, except = false))
    )))).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }

    private fun drawAfterSpecialSummon(mode: ActivationMode, summonFirst: Boolean): Pair<Int, Scripted> = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.monsterZones[0] = lockedDrawTrigger("縛りの誘発", mode)
        if (summonFirst) {
            val reviver = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
            a.hand += reviver
            a.graveyard += monster("墓地の札")
            assertTrue(engine.activateCard(reviver, a))
            assertEquals(2, a.monsters.size)
        }
        a.deck += monster("山札0")
        val draw = testSpell("ドロー", DrawAction(PlayerRef.SELF, 1)).also { a.hand += it }
        assertTrue(engine.activateCard(draw, a))
        b.life to ui
    }

    @Test
    fun `an optional trigger with a play lock does not fire after a special summon earlier in the turn`() {
        val (life, ui) = drawAfterSpecialSummon(ActivationMode.OPTIONAL, summonFirst = true)
        assertEquals(8000, life)
        assertTrue("not even offered", ui.asked.none { it.prompt.contains("縛りの誘発") })
    }

    @Test
    fun `a mandatory trigger with a play lock does not fire after a special summon earlier in the turn`() {
        assertEquals(8000, drawAfterSpecialSummon(ActivationMode.MANDATORY, summonFirst = true).first)
    }

    @Test
    fun `reference - the same trigger fires when nothing was special summoned`() {
        assertEquals(7500, drawAfterSpecialSummon(ActivationMode.MANDATORY, summonFirst = false).first)
    }

    // ---- F4-6 ----------------------------------------------------------------------------------------------------

    private fun attackOn(shyLeaves: Boolean): Pair<GameState, Scripted> = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        state.phase = Phase.BATTLE
        val a = state.players[0]
        val b = state.players[1]
        val brave = monster("勇敢").also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = brave
        // B：「攻撃対象に選択された場合、このカードを手札に戻す」（[shyLeaves] でなければ、ただのモンスター）。
        val shy = (if (shyLeaves) testCard("逃げ足", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.ATTACK_TARGETED, selfOnly = true)),
            actions = listOf(ToHandAction(CardScope(selfOnly = true)))))))
        else testCard("逃げ足", CardKind.MONSTER)).also { it.summonedOnTurn = 1; it.ownerIndex = 1 }
        b.monsterZones[0] = shy
        val trap = setTrap(b, testCard("迎撃の罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))).also { it.ownerIndex = 1 })
        b.deck += monster("B山札", 1)
        ui.cards = { if (it.info.purpose == PromptPurpose.RESPONSE && it.prompt.contains("攻撃")) listOf(trap) else null }
        engine.declareAttack(brave, shy)
        state to ui
    }

    @Test
    fun `no response is asked for an attack whose target already left the field`() {
        val (state, ui) = attackOn(shyLeaves = true)
        val b = state.players[1]
        assertTrue("the target went back to B's hand", b.hand.any { it.card.name == "逃げ足" })
        val asked = ui.of(PromptPurpose.RESPONSE).map { it.prompt }
        assertTrue("B was asked to answer an attack whose target is gone: $asked", asked.none { it.contains("の攻撃") })
        assertTrue("the trap stays set", b.spellTrapZones[0]?.faceDown == true)
        assertEquals("攻撃は中断された。", state.log.last())
        assertTrue("the attacker used its attack", state.players[0].monsterZones[0]!!.hasAttacked)
    }

    @Test
    fun `reference - the defender is asked when the target stays`() {
        val (state, ui) = attackOn(shyLeaves = false)
        assertTrue(ui.of(PromptPurpose.RESPONSE).any { it.prompt.contains("「勇敢」の攻撃") })
        assertTrue("the trap was used", state.log.any { it.contains("「迎撃の罠」の①を発動") })
    }

    @Test
    fun `an attack whose target the response removed ends with a line`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        state.phase = Phase.BATTLE
        val a = state.players[0]
        val b = state.players[1]
        val brave = monster("勇敢").also { it.summonedOnTurn = 1 }
        a.monsterZones[0] = brave
        val target = monster("守り手", 1).also { it.summonedOnTurn = 1 }
        b.monsterZones[0] = target
        // B の罠：自分のモンスターを全て手札に戻す。
        val trap = setTrap(b, testCard("退避の罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(
            actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))))))).also { it.ownerIndex = 1 })
        ui.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }
        engine.declareAttack(brave, target)
        assertTrue(b.hand.any { it === target })
        assertEquals("攻撃は中断された。", state.log.last())
        assertEquals(8000, b.life)
    }

    // ---- F4-9 ----------------------------------------------------------------------------------------------------

    private fun drawTrap(name: String) = testCard(name, CardKind.TRAP, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))))).also { it.ownerIndex = 0 }

    @Test
    fun `a trap placed face-up this turn does not fire its trigger until the next turn`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        repeat(3) { a.deck += monster("山札$it") }
        // 参考：このターンに伏せた同じ罠も起きない。
        setTrap(a, drawTrap("伏せた罠"), zone = 0, onTurn = state.turn)
        val placed = drawTrap("置かれた罠")
        a.graveyard += placed
        a.hand += testSpell("置き場", PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertTrue(a.spellTrapZones.any { it === placed && !it.faceDown })
        a.hand += testSpell("ドロー", DrawAction(PlayerRef.SELF, 1))
        assertTrue(engine.activateCard(a.hand.last(), a))
        assertEquals("fired this turn: ${state.log.takeLast(6)}", 8000, b.life)
        assertTrue("still on the field", a.spellTrapZones.any { it === placed })
        // 次の自分のターンには起きる（置いた罠も、伏せた罠も）。
        state.turn += 2
        a.hand += testSpell("ドロー2", DrawAction(PlayerRef.SELF, 1))
        assertTrue(engine.activateCard(a.hand.last(), a))
        assertEquals("both traps fire the next turn: ${state.log.takeLast(8)}", 8000 - 600, b.life)
    }

    // ---- F4-W ----------------------------------------------------------------------------------------------------

    @Test
    fun `the watcher accepts a tributed face-down monster that went public and back into the deck`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val watch = RgHiddenWatch(state).also { it.engine = engine }
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) = watch.logged(entry)
            override fun signalled(signal: BoardSignal) = watch.signalled(signal)
        }
        val setOne = testCard("伏せた札", CardKind.MONSTER).also { it.ownerIndex = 0 }
        a.monsterZones[0] = setOne
        engine.applyPosition(setOne, Position.FACE_DOWN_DEFENSE)
        setOne.setOnTurn = 1
        // B：【強制】相手がモンスターを通常召喚した場合、相手の墓地のカードを全てデッキに戻す。
        b.monsterZones[0] = testCard("戻しの番人", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.OPPONENT)),
            actions = listOf(ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL))))))).also { it.ownerIndex = 1; it.summonedOnTurn = 1 }
        val big = testCard("上級", CardKind.MONSTER, level = 5).also { it.ownerIndex = 0; a.hand += it }
        ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.TRIBUTE) listOf(setOne) else null }
        assertTrue(engine.normalSummon(big, a, false))
        watch.finish()
        assertTrue("the tributed card was shuffled into A's deck", a.deck.any { it === setOne })
        assertTrue(state.log.any { it.contains("「伏せた札」をリリースした") })
        assertTrue("watcher false positive: ${watch.leaks}", watch.leaks.isEmpty())
    }

    @Test
    fun `the watcher still reports a name that never became public in the step`() = runBlocking {
        val (state, _) = scriptedGame(Scripted())
        val b = state.players[1]
        val secret = testCard("秘密の札", CardKind.MONSTER).also { it.ownerIndex = 1; b.hand += it }
        val watch = RgHiddenWatch(state)
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) = watch.logged(entry)
        }
        state.addLog("Bは「秘密の札」を見ている。")
        state.addLog("次の行。")
        watch.finish()
        assertTrue("B's hand card named in the log is a leak: ${watch.leaks}", watch.leaks.any { it.contains("秘密の札") })
        assertTrue(b.hand.any { it === secret })
    }
}
