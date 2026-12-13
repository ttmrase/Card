package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.HelpExamples
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b4 の残りの決まり（r-engine-fuzz-3 の F3-8・F3-3・F3-9・F3-11・F3-W、r-engine-rules-3 の R3-2・R3-3・R3-5・R3-6）。
 *
 * - F3-8：コストで見せたカードを「直前に扱ったカード」にしていたので、後のコストが見積もりと払うときとで違う数・名前を
 *   読み、一覧に出たのに見せたあとで断られた。断っても見せた印（このターン公開）は残った。
 * - F3-3：効果で表側で置いた魔法・罠は「もう発動を終えた」ものとされ、発動時の効果しか持たないカードは何もできずに
 *   魔法・罠ゾーンを埋め続けた。置いた罠は、置いたターンにすぐ使えた。
 * - F3-9：攻撃力・守備力の増減を重ねると桁あふれした（-1,000,000 を 2,200 回で攻撃力が約 21 億）。
 * - F3-11：攻撃宣言への誘発で攻撃モンスターが場を離れても、相手にその攻撃への応答を聞いていた。
 * - F3-W：見張り（RgHiddenWatch）が、名前を書いた次のログ行で確かめていたので、公開になる前の行で漏れと報告した。
 * - R3-2：特殊召喚の「特殊召喚された」への相手の誘発で破壊されたモンスターは、続く「召喚・特殊召喚された」で自分の
 *   誘発を起こせなかった（ヘルプのアララギの巫女）。通常召喚で、応答で破壊されたときも同じ。
 * - R3-3：「このカードを発動するターン、〜を特殊召喚できない」が、発動する前にしたことを見ていなかった。
 * - R3-5：除外ゾーンで使った魔法・罠が、【発動後】を書かないと除外ゾーンに残った（ヘルプは「書かなければ、魔法・罠は墓地へ」）。
 * - R3-6：CPU が攻撃を見送ったモンスターに「攻撃した」印を付け、相手の画面で攻撃済みに見えた。
 */
class ReviewBatch4RulesTest {
    private val lib = DefaultData.seed()
    private fun mk(name: String, p: PlayerState) =
        CardInstance(newId(), lib.cards.first { it.name == name }).also { it.ownerIndex = p.index }
    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    // ---------------------------------------------------------------------------------------------------------
    // F3-8
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-8 a cost counted by the last handled cards is the same when listed and when paid`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += monster("見せ札")
        // 【コスト】手札を1枚見せ、直前に扱ったカードの数×9000のライフを払う。
        val spell = testSpell("見せて払う", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)),
            PayLifeCost(0, amountValue = AffectedCountValue(multiplier = 9000))
        ))
        a.hand += spell
        val listed = engine.isActivatable(spell, a)
        val done = listed && engine.activateCard(spell, a)
        assertTrue("listed=$listed, then refused after showing a hand card: ${state.log}", !listed || done)
    }

    @Test
    fun `F3-8 revealing the whole hand and deck does not change which names a later discard cost reads`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        a.hand += listOf(monster("手札0"), monster("手札1"))
        val spell = testSpell("見せて捨てる", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, zones = listOf(ZoneType.HAND, ZoneType.DECK), selection = SelectionMode.ALL, excludeSelf = true), RevealDuration.TURN),
            DiscardCost(1, listOf(AffectedNameFilter(exclude = true)))
        ))
        a.hand += spell
        val listed = engine.isActivatable(spell, a)
        val done = listed && engine.activateCard(spell, a)
        val marked = (a.hand + a.deck).filter { it.revealedUntilTurn != -1 }.map { it.card.name }
        assertTrue("listed=$listed done=$done; still revealed: $marked; ${state.log}", !listed || done || marked.isEmpty())
    }

    @Test
    fun `F3-8 a payment refused after a reveal takes the reveal marks back`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += monster("山札0")
        a.hand += listOf(monster("手札0"), monster("手札1"))
        // B：【強制】【制限】1ターンに1度：相手がカードを見せた場合、相手は手札を1枚捨てる。
        b.monsterZones[0] = testCard("覗き見", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1)),
            conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.OPPONENT)),
            actions = listOf(DiscardAction(PlayerRef.OPPONENT, 1, random = true))))))
        // 【コスト】手札を全て見せ（このターン公開）、手札を3枚捨てる。手札は2枚しかないので、見せたあとで払えなくなる。
        // レビュー b5（F5-8）から、見せたことへの誘発は払い終えてから起こすので、払っている途中で手札を減らして払えなくすることは
        // もう無い。一覧に出ないこの発動を、一覧を見ない入口（番号の効果の発動）で払わせて、見せたあとで断る。
        val spell = testSpell("見せて三枚捨て", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL, excludeSelf = true), RevealDuration.TURN),
            DiscardCost(3)
        ))
        a.hand += spell
        assertFalse(engine.isActivatable(spell, a))
        assertFalse(engine.activateClauseForTest(spell, 0, a))
        assertTrue(state.log.toString(), state.log.any { it.contains("を相手に見せた") })
        val marked = a.hand.filter { it.revealedUntilTurn != -1 }.map { it.card.name }
        assertEquals("the refused activation left the hand revealed: $marked", emptyList<String>(), marked)
        assertTrue("the spell is back in the hand", a.hand.any { it === spell })
    }

    @Test
    fun `F5-8 a reveal trigger waits until the payment ends`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += monster("山札0")
        a.hand += listOf(monster("手札0"), monster("手札1"), monster("手札2"))
        // B：【強制】【制限】1ターンに1度：相手がカードを見せた場合、相手は手札を1枚捨てる。
        b.monsterZones[0] = testCard("覗き見", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            limits = listOf(UsageLimit(LimitScope.THIS_CARD, 1)),
            conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.OPPONENT)),
            actions = listOf(DiscardAction(PlayerRef.OPPONENT, 1, random = true))))))
        // 【コスト】手札を全て見せ、手札を2枚捨てる。見せたことへの誘発は払い終えてから起きる（残りの1枚を捨てさせる）ので、
        // 払える（それまでは、誘発が先に1枚捨てさせ、手札が2枚なら払えずに断られていた）。
        val spell = testSpell("見せて二枚捨て", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL, excludeSelf = true), RevealDuration.TURN),
            DiscardCost(2)
        ))
        a.hand += spell
        assertTrue(engine.isActivatable(spell, a))
        assertTrue("activated: ${state.log}", engine.activateCard(spell, a))
        assertTrue("trigger: ${state.log}", state.log.any { it.startsWith("Bは「覗き見」の①を発動") })
        assertTrue(a.graveyard.any { it === spell })
    }

    @Test
    fun `F3-8 the effect can still destroy the card its reveal cost showed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val shown = monster("見せ札")
        a.hand += listOf(shown, monster("残る札"))
        ui.cards = { asked -> if (asked.prompt.contains("見せる")) listOf(shown) else null }
        // 【コスト】手札を1枚見せる ⇒ 相手に100ダメージを与え、直前に扱ったカード（見せたカード）を破壊する。
        val spell = testSpell("見せて壊す", DamageAction(PlayerRef.OPPONENT, 100),
            DestroyAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED)), costs = listOf(
                RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))
            ))
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue(state.log.toString(), a.graveyard.any { it === shown })
        assertTrue(a.hand.any { it.card.name == "残る札" })
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-3
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-3 a spell placed face-up by an effect can be activated later and then leaves`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(5) { a.deck += monster("山札$it") }
        val onAct = testCard("発動時の札", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        )))
        a.graveyard += onAct
        val placer = testSpell("置き場", PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        a.hand += placer
        assertTrue(engine.activateCard(placer, a))
        assertTrue(a.spellTrapZones.any { it === onAct && !it.faceDown })
        // 表側でセットした魔法と同じ：自分のターンなら、カードの発動ができる。
        state.turn = 4
        assertTrue("refusal: ${engine.activationRefusal(onAct, a)?.text}", engine.isActivatable(onAct, a))
        assertTrue(engine.activateCard(onAct, a))
        assertEquals("its on-activation draw", 1, a.hand.size)
        assertTrue("done, to the graveyard", a.graveyard.any { it === onAct })
    }

    @Test
    fun `F3-3 a trap placed face-up by an effect waits until the next turn`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val trap = testCard("置かれた罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))))))
        a.graveyard += trap
        a.hand += testSpell("置き場", PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertTrue(a.spellTrapZones.any { it === trap && !it.faceDown })
        assertFalse("placed this turn", engine.isActivatable(trap, a))
        assertEquals("表側で置かれたターンには発動できない。", engine.activationRefusal(trap, a)?.text)
        state.turn = 3
        state.turnPlayerIndex = 1
        assertTrue("next turn, either player's", engine.isActivatable(trap, a))
        assertTrue(engine.activateCard(trap, a))
        assertEquals(7700, b.life)
        assertTrue(a.graveyard.any { it === trap })
    }

    @Test
    fun `F3-3 a continuous spell placed face-up just works and offers no activation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val m = monster("強くなる者")
        a.monsterZones[0] = m
        val banner = testCard("旗", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 500))))))
        a.graveyard += banner
        a.hand += testSpell("置き場", PlaceSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals(1700, engine.atkOf(m))
        state.turn = 4
        assertFalse(engine.isActivatable(banner, a))
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-9
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-9 lowering a monster's attack again and again never wraps it to two billion`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val target = testCard("的", CardKind.MONSTER, atk = 1700)
        b.monsterZones[0] = target
        fun weaken(delta: Int) = ModifyStatAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
            StatKind.ATK, deltaValue = FixedValue(delta))
        // 1枚で 2,200 回 -1,000,000（4b5c6ed では atkMod が桁あふれして約 21 億になった）。
        a.hand += testSpell("弱体化の嵐", *Array(2200) { weaken(-1_000_000) })
        assertTrue(engine.activateCard(a.hand[0], a))
        assertEquals("ATK after 2,200 x -1,000,000 (atkMod=${target.atkMod})", 0, target.atkValue)
        assertEquals(0, engine.atkOf(target))
        // 上げる方も同じ（桁あふれして 0 にならない）。
        a.hand += testSpell("強化の嵐", *Array(2200) { weaken(1_000_000) })
        assertTrue(engine.activateCard(a.hand[0], a))
        assertTrue("ATK ${engine.atkOf(target)}", engine.atkOf(target) > 1_000_000)
        // 内訳の合計は、いつも盤面の値と同じ。
        val breakdown = engine.statBreakdown(target, StatKind.ATK)!!
        assertEquals(engine.atkOf(target), breakdown.value)
        assertEquals(breakdown.value, breakdown.base + breakdown.parts.sumOf { it.amount })
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-11
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-11 no response is asked for an attack whose attacker already left the field`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        state.phase = Phase.BATTLE
        val a = state.players[0]
        val b = state.players[1]
        val shy = testCard("引っ込み思案", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.ATTACK_DECLARED, selfOnly = true)),
            actions = listOf(ToHandAction(CardScope(selfOnly = true)))))))
        shy.summonedOnTurn = 1
        a.monsterZones[0] = shy
        val trap = setTrap(b, testCard("迎撃の罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        b.deck += monster("B山札")
        ui.cards = { if (it.info.purpose == PromptPurpose.RESPONSE && it.prompt.contains("攻撃")) listOf(trap) else null }
        engine.declareAttack(shy, null)
        assertTrue(a.hand.any { it === shy })
        val asked = ui.of(PromptPurpose.RESPONSE).map { it.prompt }
        assertTrue("asked: $asked; log: ${state.log}", asked.none { it.contains("の攻撃") })
        assertTrue(state.log.contains("攻撃は中断された。"))
        assertEquals("no damage", 8000, b.life)
        assertTrue("the trap was not spent", trap.faceDown)
    }

    @Test
    fun `F3-11 an attack whose attacker stays is still answered`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        state.phase = Phase.BATTLE
        val a = state.players[0]
        val b = state.players[1]
        val brave = monster("勇敢")
        brave.summonedOnTurn = 1
        a.monsterZones[0] = brave
        val trap = setTrap(b, testCard("迎撃の罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        b.deck += monster("B山札")
        ui.cards = { if (it.info.purpose == PromptPurpose.RESPONSE && it.prompt.contains("攻撃")) listOf(trap) else null }
        engine.declareAttack(brave, null)
        assertTrue(ui.of(PromptPurpose.RESPONSE).any { it.prompt.contains("「勇敢」の攻撃") })
        assertEquals(8000 - 1200, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-W
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-W a set trap destroyed while graveyard-bound cards are banished instead is not reported as a leak`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, turn = 3)
        state.turnPlayerIndex = 1
        val a = state.players[0]
        val b = state.players[1]
        val watch = RgHiddenWatch(state).also { it.engine = engine }
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) = watch.logged(entry)
            override fun signalled(signal: BoardSignal) = watch.signalled(signal)
        }
        val trap = setTrap(a, testCard("RG39", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        b.spellTrapZones[1] = testCard("除外の結界・改", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ReplaceDestinationAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), MoveDestination.BANISHED))))))
        val sweep = testSpell("一掃・改", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL)))
        b.hand += sweep
        assertTrue(engine.activateCard(sweep, b))
        watch.finish()
        assertTrue(a.banished.any { it === trap && !it.faceDown })
        assertTrue(state.isPublic(trap))
        assertTrue("watcher false positive: ${watch.leaks}", watch.leaks.isEmpty())
    }

    @Test
    fun `F3-W the watcher still reports a name that stays hidden at the end of the step`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, turn = 3)
        val b = state.players[1]
        val watch = RgHiddenWatch(state).also { it.engine = engine }
        val wrapped = GameEngine(state, watch.wrap(ui))
        watch.engine = wrapped
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) = watch.logged(entry)
            override fun signalled(signal: BoardSignal) = watch.signalled(signal)
        }
        val secret = setTrap(b, testCard("秘密の罠", CardKind.TRAP))
        // 伏せたままのカードの名前を、両方が読むログに書いた（エンジンの外から。見張りの見張り）。
        state.addLog("「秘密の罠」はまだ伏せてある。", LogKind.NOTE, null, listOf(secret), listOf(secret))
        watch.finish()
        assertTrue(secret.faceDown)
        assertTrue("the leak is still caught", watch.leaks.isNotEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------
    // R3-2
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `R3-2 maiden special summoned by the ritual still searches although the opponent's fairy destroyed her`() = runBlocking {
        val ui = Scripted()
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.MAIN1
        val engine = GameEngine(state, ui, kotlin.random.Random(3))
        val a = state.players[0]; val b = state.players[1]
        val fairy = mk("警告の妖精", a).also { a.hand += it }
        val ritual = mk("アララギの儀式", b).also { b.hand += it }
        val maiden = mk("アララギの巫女", b).also { b.deck += it }
        val dragon = mk("アララギの守護竜", b).also { b.deck += it }
        ui.cards = { asked -> if (asked.prompt.contains("特殊召喚するモンスター")) listOf(maiden) else null }
        assertTrue(engine.activateCard(ritual, b))
        assertTrue("fairy used", a.graveyard.any { it === fairy })
        assertTrue("maiden destroyed", b.graveyard.any { it === maiden })
        val asked = ui.asked.filter { it.info.purpose == PromptPurpose.OPTIONAL_TRIGGER }.map { "P${it.playerIndex}:${it.prompt}" }
        assertTrue("B is asked for the maiden's search: $asked", asked.any { it.startsWith("P1:「アララギの巫女」") })
        assertTrue(b.hand.any { it === dragon })
        assertTrue("she stays in the graveyard", b.graveyard.any { it === maiden })
    }

    @Test
    fun `R3-2 maiden normal summoned and destroyed by the Help's quick example in response still searches`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]; val b = state.players[1]
        val guardian = lib.cards.first { it.name == HelpExamples.GUARDIAN.card }
        val clause = guardian.effect!!.clauses.single()
        val quickDef = guardian.copy(id = newId(), name = "即時の竜", effect = guardian.effect!!.copy(
            clauses = listOf(clause.copy(quick = true, conditions = emptyList(), limits = emptyList()))))
        assertEquals(HelpExamples.QUICK, com.cardforge.text.EffectTextRenderer.render(quickDef, lib.master))
        val quick = CardInstance(newId(), quickDef).also { it.ownerIndex = 1; it.summonedOnTurn = 1 }
        b.monsterZones[0] = quick
        b.hand += mk("岩石の門番", b)
        val maiden = mk("アララギの巫女", a).also { a.hand += it }
        val dragon = mk("アララギの守護竜", a).also { a.deck += it }
        ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(quick) else null }
        engine.normalSummon(maiden, a, asSet = false)
        assertTrue("maiden destroyed", a.graveyard.any { it === maiden })
        assertTrue("the summon was not negated, so her search happens", a.hand.any { it === dragon })
    }

    @Test
    fun `R3-2 another card's summon trigger on a monster that already left is unchanged`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // B：【強制】相手がモンスターを召喚した場合、相手に300ダメージ。召喚は済んでいるので、そのモンスターが場を離れていても起きる。
        b.monsterZones[1] = testCard("見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SUMMONED, who = PlayerRef.OPPONENT)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))))))
        val m = monster("出る者")
        a.hand += m
        assertTrue(engine.normalSummon(m, a, asSet = false))
        assertEquals(7700, a.life)
    }

    // ---------------------------------------------------------------------------------------------------------
    // R3-3
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `R3-3 gorei is not offered in a turn a non-araragi monster was already special summoned`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val reviver = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1, selection = SelectionMode.CHOOSE), controller = PlayerRef.SELF))
        a.hand += reviver
        val gorei = mk("アララギの号令", a).also { a.hand += it }
        a.deck += mk("アララギの儀式", a)
        // まだ何も特殊召喚していない：発動できる。
        assertTrue(engine.isActivatable(gorei, a))
        a.graveyard += mk("岩石の門番", a)
        assertTrue(engine.activateCard(reviver, a))
        assertEquals(1, a.monsters.size)
        assertFalse("gorei offered after a non-araragi special summon this turn", engine.isActivatable(gorei, a))
        assertTrue(engine.whyCannotActivate(gorei, a)!!, engine.whyCannotActivate(gorei, a)!!.contains("このターンにもうそれをしている"))
        // 次のターンなら発動できる。
        state.turn = 4
        state.eventsThisTurn.clear()
        a.activationsThisTurn.clear()
        assertTrue(engine.isActivatable(gorei, a))
    }

    @Test
    fun `R3-3 gorei is still offered after an araragi special summon`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val reviver = testSpell("蘇生", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1, selection = SelectionMode.CHOOSE), controller = PlayerRef.SELF))
        a.hand += reviver
        a.graveyard += mk("アララギの巫女", a)
        a.deck += mk("アララギの守護竜", a)
        assertTrue(engine.activateCard(reviver, a))
        val gorei = mk("アララギの号令", a).also { a.hand += it }
        a.deck += mk("アララギの儀式", a)
        assertTrue(engine.isActivatable(gorei, a))
    }

    // ---------------------------------------------------------------------------------------------------------
    // R3-5
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `R3-5 a trap used from the banished zone goes to the graveyard by default as the Help says`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val trap = testCard("除外の祈り", CardKind.TRAP, EffectText(
            locations = listOf(ActivationLocation.BANISHED),
            clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))))
        ))
        a.banished += trap
        assertTrue(engine.activateCard(trap, a))
        assertTrue(a.graveyard.any { it === trap })
        assertFalse("cannot be used again this turn", engine.isActivatable(trap, a))
    }

    @Test
    fun `R3-5 a trap that answers its own banishment stays banished`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        // 【強制】このカードが除外された場合、自分は500回復する（【場所】は書かない）。
        val trap = setTrap(a, testCard("除外の恩恵", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.BANISHED, selfOnly = true)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 500)))))))
        trap.ownerIndex = 0
        state.turnPlayerIndex = 1
        state.turn = 3
        val banish = testSpell("除外の術", BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE, selection = SelectionMode.ALL)))
        b.hand += banish
        assertTrue(engine.activateCard(banish, b))
        assertEquals(8500, a.life)
        assertTrue("it was banished, not used there", a.banished.any { it === trap })
    }

    // ---------------------------------------------------------------------------------------------------------
    // R3-6
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `R3-6 a CPU monster that held back is not marked as having attacked`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.BATTLE
        val engine = GameEngine(state, CpuBothSeats(state), kotlin.random.Random(1))
        val cpu = state.players[1]
        val weak = mk("警告の妖精", cpu).also { it.summonedOnTurn = 2; cpu.monsterZones[0] = it }
        state.players[0].monsterZones[0] = mk("岩石の門番", state.players[0]).also { it.summonedOnTurn = 1 }
        val ctrl = AiController(engine, 1)
        AiController::class.java.getDeclaredField("myTurn").also { it.isAccessible = true }.setInt(ctrl, 4)
        val m = AiController::class.java.getDeclaredMethod("playBattlePhase", kotlin.coroutines.Continuation::class.java)
        m.isAccessible = true
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            val r = m.invoke(ctrl, cont)
            if (r !== kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED) cont.resumeWith(Result.success(Unit))
        }
        assertFalse("never attacked, but reads: ${engine.whyCannotAttack(weak, state.players[0])?.text}", weak.hasAttacked)
        assertEquals("no attack happened", 8000, state.players[0].life)
        assertTrue(state.players[0].monsters.isNotEmpty())
    }

    @Test
    fun `R3-6 a CPU monster that can win still attacks`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.BATTLE
        val engine = GameEngine(state, CpuBothSeats(state), kotlin.random.Random(1))
        val cpu = state.players[1]
        val strong = mk("アララギの守護竜", cpu).also { it.summonedOnTurn = 2; cpu.monsterZones[1] = it }
        state.players[0].monsterZones[0] = mk("警告の妖精", state.players[0]).also { it.summonedOnTurn = 1 }
        AiController(engine, 1).playTurn()
        assertTrue(state.log.toString(), state.log.any { it.contains("「アララギの守護竜」が攻撃宣言") })
    }
}
