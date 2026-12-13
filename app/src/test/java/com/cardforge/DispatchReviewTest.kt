package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b4 第4回（r-engine-fuzz-4）：誘発の探し方。
 * - F4-5：デッキへ戻ったカード自身の「このカードが召喚された場合」「このカードがフィールドを離れた場合」が起きなかった。
 * - F4-4：断った任意の誘発を数えず、1枚動くたびに、答えるカード全部について聞き直していた（2人対戦ではそのたびに端末を渡す）。
 * - F4-7：どこかに「この種類の出来事に誘発する効果を与える」カードが1枚あるだけで、下調べ（F3-12）が全部のカードで止まった。
 */
class DispatchReviewTest {
    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    // ---- F4-5 ----------------------------------------------------------------------------------------------------

    private fun selfTrigger(name: String, event: GameEventType) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.MANDATORY,
        conditions = listOf(EventCondition(event, selfOnly = true)),
        actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
    ))))

    private fun bounceTrap(toDeck: Boolean) = testCard("押し戻し", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(
        actions = listOf(
            if (toDeck) ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))
            else ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))
        )
    ))))

    /** A が「召喚された場合、500ダメージ」を召喚し、B が応答でそれを手札（またはデッキ）へ戻す。B のライフを返す。 */
    private fun summonAgainstBounce(toDeck: Boolean): Pair<Int, List<String>> = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val trap = setTrap(b, bounceTrap(toDeck).also { it.ownerIndex = 1 })
        ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(trap) else null }
        val m = selfTrigger("召喚で撃つ", GameEventType.SUMMONED).also { it.ownerIndex = 0 }
        a.hand += m
        engine.normalSummon(m, a, asSet = false)
        assertTrue("B's response moved it", if (toDeck) a.deck.any { it === m } else a.hand.any { it === m })
        b.life to state.log.toList()
    }

    @Test
    fun `reference - own summon trigger fires after the response returned it to the hand`() {
        assertEquals(7500, summonAgainstBounce(toDeck = false).first)
    }

    @Test
    fun `own summon trigger fires after the response returned it to the deck`() {
        val (life, log) = summonAgainstBounce(toDeck = true)
        assertEquals("the summon was not negated, so its own summon trigger fires: $log", 7500, life)
    }

    private fun leaveTo(toDeck: Boolean): Pair<Int, CardInstance> = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val m = selfTrigger("去り際", GameEventType.LEFT_FIELD).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        a.monsterZones[0] = m
        val spell = testSpell("戻す", if (toDeck) ToDeckAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1))
            else ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1)))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(if (toDeck) a.deck.any { it === m } else a.hand.any { it === m })
        b.life to m
    }

    @Test
    fun `reference - leave-field trigger fires when returned to the hand`() {
        assertEquals(7500, leaveTo(toDeck = false).first)
    }

    @Test
    fun `leave-field trigger fires when returned to the deck and the card stays there`() {
        assertEquals("「このカードがフィールドを離れた場合」 fires wherever it went", 7500, leaveTo(toDeck = true).first)
    }

    @Test
    fun `a token removed before its own summon event still fires its summon trigger`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        // トークン：「このカードが召喚された場合、相手に300ダメージ」。
        state.tokenDefs = listOf(CardDef(
            id = "tok-s", name = "名乗りトークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true,
            effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))))
        ))
        // B：【強制】相手がモンスターを特殊召喚した場合、相手のモンスターを全て破壊する（「召喚された」の前に消す）。
        b.monsterZones[0] = testCard("見張りの砲台", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT)),
            actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))))))
        ).also { it.ownerIndex = 1; it.summonedOnTurn = 1 }
        val maker = testSpell("名乗り", CreateTokenAction("tok-s")).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activateCard(maker, a))
        assertTrue("the token is gone", a.monsters.none { it.card.isToken })
        assertEquals("the summon was not negated: its own summon trigger fires: ${state.log.takeLast(6)}", 7700, b.life)
    }

    @Test
    fun `a card in the deck does not answer another card's event`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        // デッキにある「カードがフィールドを離れた場合（誰のでも）、500ダメージ」は、ほかのカードが離れても起きない。
        val watcher = testCard("山の見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            locations = listOf(ActivationLocation.FIELD, ActivationLocation.HAND, ActivationLocation.GRAVEYARD),
            conditions = listOf(EventCondition(GameEventType.LEFT_FIELD, who = PlayerRef.BOTH)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))
        )))).also { it.ownerIndex = 0 }
        a.deck += watcher
        a.monsterZones[0] = monster("去る札").also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        assertTrue(engine.activateCard(testSpell("戻す", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1))).also { a.hand += it }, a))
        assertEquals(8000, b.life)
    }

    // ---- F4-4 ----------------------------------------------------------------------------------------------------

    private fun graveListener(name: String, owner: Int) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.OPTIONAL,
        conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.BOTH)),
        actions = listOf(RecoverAction(PlayerRef.SELF, 100))
    )))).also { it.ownerIndex = owner; it.summonedOnTurn = 1 }

    @Test
    fun `a declined optional trigger is asked once per operation`() = runBlocking {
        val ui = Scripted()
        ui.yes = { false }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(40) { a.deck += monster("山札$it").also { m -> m.ownerIndex = 0 } }
        repeat(5) { a.monsterZones[it] = graveListener("墓地見張り$it", 0) }
        val mill = testSpell("全部落とす", MillAction(PlayerRef.SELF, 39)).also { a.hand += it }
        assertTrue(engine.activateCard(mill, a))
        val questions = ui.asked.count { it.prompt.contains("墓地見張り") }
        assertEquals("one question per listening card, not per milled card", 5, questions)
        // 次の操作では、また聞く。
        val again = testSpell("1枚落とす", MillAction(PlayerRef.SELF, 1)).also { a.hand += it }
        assertTrue(engine.activateCard(again, a))
        assertEquals(10, ui.asked.count { it.prompt.contains("墓地見張り") })
    }

    @Test
    fun `an accepted optional trigger is still asked on every event`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(5) { a.deck += monster("山札$it").also { m -> m.ownerIndex = 0 } }
        a.monsterZones[0] = graveListener("墓地見張り", 0)
        val mill = testSpell("三枚落とす", MillAction(PlayerRef.SELF, 3)).also { a.hand += it }
        assertTrue(engine.activateCard(mill, a))
        // 3枚＋使った魔法自身で4回墓地へ送られる。全部「はい」なので4回聞き、4回回復する。
        assertEquals(4, ui.asked.count { it.prompt.contains("墓地見張り") })
        assertEquals(8400, a.life)
    }

    @Test
    fun `declining one card's trigger does not silence another card's`() = runBlocking {
        val ui = Scripted()
        ui.yes = { asked -> asked.prompt.contains("受ける見張り") }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(5) { a.deck += monster("山札$it").also { m -> m.ownerIndex = 0 } }
        a.monsterZones[0] = graveListener("断る見張り", 0)
        a.monsterZones[1] = graveListener("受ける見張り", 0)
        val mill = testSpell("三枚落とす", MillAction(PlayerRef.SELF, 3)).also { a.hand += it }
        assertTrue(engine.activateCard(mill, a))
        assertEquals(1, ui.asked.count { it.prompt.contains("断る見張り") })
        assertEquals(4, ui.asked.count { it.prompt.contains("受ける見張り") })
        assertEquals(8400, a.life)
    }

    @Test
    fun `one mill in hot-seat needs few hand-overs`() = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true }
        c.attach(this)
        assertTrue(c.confirmHandover())
        val me = c.state.players[c.state.turnPlayerIndex]
        val other = c.state.opponentOf(me)
        repeat(2) { me.monsterZones[it] = graveListener("自分の見張り$it", me.index).also { m -> m.summonedOnTurn = 0 } }
        repeat(2) { other.monsterZones[it] = graveListener("相手の見張り$it", other.index).also { m -> m.summonedOnTurn = 0 } }
        val mill = testSpell("十枚落とす", MillAction(PlayerRef.SELF, 10)).also { it.ownerIndex = me.index; me.hand += it }
        assertTrue(c.act { activateCard(mill, me) })
        var handovers = 0
        var questions = 0
        var guard = 0
        while ((c.busy || c.waitingFor != null) && guard++ < 200_000) {
            if (c.waitingFor != null && c.busy) { c.confirmHandover(); handovers++ }
            when (val p = c.shownPrompt) {
                is DuelPrompt.Confirm -> { questions++; c.resolveConfirm(false, p) }
                is DuelPrompt.CardSelection -> c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p)
                is DuelPrompt.Options -> c.resolveOption(0, p)
                null -> Unit
            }
            yield()
        }
        assertTrue("one 10-card mill: $questions trigger questions and $handovers hand-overs", questions <= 4 && handovers <= 4)
    }

    // ---- F4-7 ----------------------------------------------------------------------------------------------------

    /** 誘発する（特殊召喚に）けれど墓地へ送られた出来事には誘発しない、永続効果も持つカード（F3-12 の盤面と同じ）。 */
    private fun sleeper(name: String) = testCard(name, CardKind.MONSTER, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.OPTIONAL, locations = listOf(ActivationLocation.GRAVEYARD, ActivationLocation.FIELD, ActivationLocation.HAND),
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT)),
            costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1))),
        EffectClause(mode = ActivationMode.CONTINUOUS, conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.BOTH, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), atLeast = 50)),
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)))
    )))

    /** 「自分のモンスターは『自分のカードが墓地へ送られた場合、100回復する』を得る」永続魔法。 */
    private fun granter() = testCard("授ける場", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
        actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
            EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, who = PlayerRef.SELF)),
                actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))))).also { it.ownerIndex = 0 }

    /** 1回の 24 枚送り。かかった時間（ms）、A のライフ、誘発を調べたカードの数（[GameEngine.listenersChecked]）。 */
    private class Mill(val ms: Long, val life: Int, val checked: Long)

    private fun millOnce(withGranter: Boolean, millOwn: Boolean = false): Mill = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        for (p in listOf(a, b)) {
            repeat(30) { p.deck += sleeper("山札${p.index}$it").also { c -> c.ownerIndex = p.index } }
            repeat(12) { p.graveyard += sleeper("墓地${p.index}$it").also { c -> c.ownerIndex = p.index } }
            repeat(5) { p.hand += sleeper("手札${p.index}$it").also { c -> c.ownerIndex = p.index } }
            for (z in 0 until 4) p.monsterZones[z] = sleeper("場${p.index}$z").also { c -> c.ownerIndex = p.index; c.summonedOnTurn = 1 }
        }
        // B のカードを送るので、与えた効果（自分のカードが墓地へ送られた場合）は起きない。あるだけ。
        if (withGranter) a.spellTrapZones[0] = granter()
        val mill = testSpell("大崩落", MillAction(if (millOwn) PlayerRef.SELF else PlayerRef.OPPONENT, 24)).also { it.ownerIndex = 0 }
        a.hand += mill
        val t = System.nanoTime()
        val checkedBefore = engine.listenersChecked
        engine.activateCard(mill, a)
        // 12枚＋送った24枚（自分のデッキなら、使った魔法も自分の墓地へ）。
        assertEquals(if (millOwn) 37 else 36, (if (millOwn) a else b).graveyard.size)
        Mill((System.nanoTime() - t) / 1_000_000, a.life, engine.listenersChecked - checkedBefore)
    }

    /**
     * 与える効果が1枚あっても、下調べは、与えられたカード（ここでは A のモンスター4体）以外では働き続ける。
     *
     * 時計で「150 ms 未満」を見ていたが、CPU が混んでいると下調べが働いていても 220〜330 ms かかり、落ちていた（レビュー b5 の
     * F6-6）。調べる量（下調べを通って効果を調べたカードの数）で見る：送る 24 枚それぞれの出来事で、与えられた4体だけが増える。
     * a447b3a（下調べが止まっていたころ）は、出来事ごとに場・手札・墓地の全部のカード（100 枚ほど）を調べ、826 ms かかっていた。
     */
    @Test(timeout = 300_000)
    fun `a 24-card mill stays fast with one granted graveyard trigger on the board`() {
        val plain = List(3) { millOnce(false) }
        val granted = List(3) { millOnce(true) }
        val message = "checked listeners plain ${plain.map { it.checked }} vs one granter ${granted.map { it.checked }}; " +
            "ms plain ${plain.map { it.ms }} vs one granter ${granted.map { it.ms }}"
        // 送る24枚と使った魔法自身の出来事（墓地へ送られた・場を離れた）で、与えられた4体が調べられる分まで。
        assertTrue(message, granted.all { g -> g.checked <= plain.first().checked + 4 * 2 * 25 })
    }

    @Test
    fun `the granted trigger still fires for the cards it is given to`() {
        // 自分のデッキを送る：自分の場の4体がそれぞれ、自分の24枚＋魔法自身の25回、100回復する。……は誘発の上限（32）で止まる。
        val life = millOnce(withGranter = true, millOwn = true).life
        assertEquals("32 recoveries, then the per-operation budget", 8000 + 32 * 100, life)
    }
}
