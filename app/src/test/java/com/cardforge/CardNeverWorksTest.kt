package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「決して働かない」カードへの注意（model/CardEngineRules.kt）を、本物のエンジンで確かめる。
 *
 * 1つの決まりにつき2つ：注意が出るカードは、エンジンで本当に何もしない（発動できない・何も変わらない）。
 * いちばん近い、働く書き方のカードには、その注意が出ず、エンジンで働く。
 * 注意は保存を止めない（[CardIssue.blocksSaving] は false）。
 */
class CardNeverWorksTest {

    private val master = MasterData()

    private fun issues(card: CardDef, vararg others: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card) + others))

    private fun coded(card: CardDef, code: IssueCode, vararg others: CardDef) = issues(card, *others).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null, atk: Int = 1000) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun one(vararg actions: Action, mode: ActivationMode = ActivationMode.OPTIONAL, costs: List<Cost> = emptyList(),
                    conditions: List<Condition> = emptyList(), locations: List<ActivationLocation> = emptyList()) =
        EffectClause(mode = mode, costs = costs, conditions = conditions, locations = locations, actions = actions.toList())

    private fun effect(vararg clauses: EffectClause) = EffectText(clauses = clauses.toList())

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    private fun plain(name: String, atk: Int = 1000) = inst(monsterDef(name, atk = atk))

    private fun assertWarns(found: List<CardIssue>, target: IssueTarget, effectNeverRuns: Boolean) {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one issue at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse("a never-works issue must not block saving", issue!!.blocksSaving)
        assertEquals("effectNeverRuns of ${issue.text}", effectNeverRuns, issue.effectNeverRuns)
        assertTrue("message is Japanese and says what to change: ${issue.message}", issue.message.contains("ください"))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 【コスト】の「カードを動かす」で自身を指す（GameEngine costStep は払えないものとして扱う）
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a move cost on the card itself is warned and the effect can never be activated`() = runBlocking {
        val def = monsterDef("自己回収の兵", effect(one(DrawAction(PlayerRef.SELF, 1),
            costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.HAND)))))
        assertWarns(coded(def, IssueCode.SELF_MOVE_COST), IssueTarget.Clause(0, EffectPart.COST, 0), effectNeverRuns = true)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertEquals(0, a.hand.size)
        assertTrue(a.monsterZones[0] === card)
    }

    @Test
    fun `a common move cost on the card itself stops the spell's activation too`() = runBlocking {
        val def = spellDef("自己回収の術", EffectText(costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.BANISHED)),
            clauses = listOf(one(DrawAction(PlayerRef.SELF, 1)))))
        assertWarns(coded(def, IssueCode.SELF_MOVE_COST), IssueTarget.Common(EffectPart.COST, 0), effectNeverRuns = true)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val card = inst(def)
        a.hand += card
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertEquals(listOf(card), a.hand.toList())
    }

    @Test
    fun `a move cost on another card works and is not warned`() = runBlocking {
        val def = monsterDef("回収の兵", effect(one(DrawAction(PlayerRef.SELF, 1),
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1), MoveDestination.GRAVEYARD)))))
        assertTrue(coded(def, IssueCode.SELF_MOVE_COST).isEmpty())
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val fodder = plain("手札の兵")
        a.hand += fodder
        val card = inst(def)
        a.monsterZones[0] = card
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.graveyard.any { it === fodder })
        assertEquals(1, a.hand.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 永続の効果の、発動したときにだけ行う処理（エンジンは永続の効果を発動しない）
    // ---------------------------------------------------------------------------------------------------------------

    private val oneShots = listOf(ExtraSummonAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 300), DrawAction(PlayerRef.SELF, 1))

    @Test
    fun `one-shot steps in a continuous effect are warned and never happen`() = runBlocking {
        val def = monsterDef("永続の号令", effect(one(*oneShots.toTypedArray(), mode = ActivationMode.CONTINUOUS)))
        val found = coded(def, IssueCode.CONTINUOUS_ONE_SHOT)
        (0..2).forEach { assertWarns(found, IssueTarget.Clause(0, EffectPart.STEP, it), effectNeverRuns = false) }

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("Aの山札$it") }
        b.deck += List(5) { plain("Bの山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        assertFalse(engine.isActivatable(card, a))
        assertEquals(1, a.normalSummonLimit)
        // 2ターン回しても、永続の効果のドロー・ダメージは起きない（ドローはターンのはじめの1枚だけ）。
        engine.endTurnImmediately()
        engine.endTurnImmediately()
        assertEquals(4, state.turn)
        assertEquals(8000, b.life)
        assertEquals(1, a.hand.size)
        assertEquals(1, a.normalSummonLimit)
    }

    @Test
    fun `the same steps in an activated effect work and are not warned, and a continuous stat change is not warned`() = runBlocking {
        val def = monsterDef("号令", effect(
            one(*oneShots.toTypedArray()),
            one(ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 500), mode = ActivationMode.CONTINUOUS)
        ))
        assertTrue(issues(def).none { it.neverWorks })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { plain("山札$it") }
        val card = inst(def)
        a.monsterZones[0] = card
        assertEquals(1500, engine.atkOf(card))
        assertTrue(engine.activateCard(card, a))
        assertEquals(2, a.normalSummonLimit)
        assertEquals(7700, b.life)
        assertEquals(1, a.hand.size)
    }

    @Test
    fun `a branch of a continuous effect is warned and never applies`() {
        val buff = ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 500)
        val dead = monsterDef("分岐の旗", effect(EffectClause(mode = ActivationMode.CONTINUOUS, branches = listOf(EffectBranch(actions = listOf(buff))))))
        assertWarns(coded(dead, IssueCode.CONTINUOUS_BRANCH), IssueTarget.Clause(0, EffectPart.BRANCH, 0), effectNeverRuns = false)
        val live = monsterDef("旗", effect(one(buff, mode = ActivationMode.CONTINUOUS)))
        assertTrue(issues(live).none { it.code != null })

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val deadCard = inst(dead)
        a.monsterZones[0] = deadCard
        assertEquals(1000, engine.atkOf(deadCard))
        val liveCard = inst(live)
        a.monsterZones[1] = liveCard
        assertEquals(1500, engine.atkOf(liveCard))
        assertEquals(1500, engine.atkOf(deadCard))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 効果の付与・処理の差し替えは、永続の効果でだけ働く
    // ---------------------------------------------------------------------------------------------------------------

    private val grantDraw = GrantEffectAction(
        CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL, excludeSelf = true),
        EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
    )

    @Test
    fun `a grant in an activated effect is warned and gives nothing`() = runBlocking {
        val def = spellDef("付与の術", effect(one(grantDraw)))
        assertWarns(coded(def, IssueCode.GRANT_NOT_CONTINUOUS), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val soldier = plain("兵")
        a.monsterZones[0] = soldier
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertNull(engine.effectOf(soldier))
        assertTrue(engine.activatableClauses(soldier, a).isEmpty())
    }

    @Test
    fun `a grant in a continuous effect works and is not warned`() {
        val def = monsterDef("付与の将", effect(one(grantDraw, mode = ActivationMode.CONTINUOUS)))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(2) { plain("山札$it") }
        val soldier = plain("兵")
        a.monsterZones[0] = soldier
        a.monsterZones[1] = inst(def)
        assertEquals(listOf(grantDraw.granted), engine.effectOf(soldier)?.clauses)
        assertEquals(listOf(0), engine.activatableClauses(soldier, a))
    }

    @Test
    fun `a grant whose effect grants again is warned and gives nothing`() {
        val nested = GrantEffectAction(grantDraw.scope, EffectClause(actions = listOf(grantDraw, DrawAction(PlayerRef.SELF, 1))))
        val def = monsterDef("二重付与の将", effect(one(nested, mode = ActivationMode.CONTINUOUS)))
        assertWarns(coded(def, IssueCode.GRANT_INSIDE_GRANT), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val soldier = plain("兵")
        a.monsterZones[0] = soldier
        a.monsterZones[1] = inst(def)
        assertNull(engine.effectOf(soldier))
    }

    private val toBanished = ReplaceDestinationAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), MoveDestination.BANISHED)

    @Test
    fun `a replacement in an activated effect is warned and replaces nothing`() = runBlocking {
        val def = spellDef("差し替えの術", effect(one(toBanished)))
        assertWarns(coded(def, IssueCode.REPLACE_NOT_CONTINUOUS), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val soldier = plain("兵")
        a.monsterZones[0] = soldier
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        engine.destroy(soldier)
        assertTrue(a.graveyard.any { it === soldier })
        assertTrue(a.banished.isEmpty())
    }

    @Test
    fun `a replacement in a continuous effect works and is not warned`() = runBlocking {
        val def = monsterDef("差し替えの番人", effect(one(toBanished.copy(scope = toBanished.scope.copy(excludeSelf = true)), mode = ActivationMode.CONTINUOUS)))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val soldier = plain("兵")
        a.monsterZones[0] = soldier
        a.monsterZones[1] = inst(def)
        engine.destroy(soldier)
        assertTrue(a.banished.any { it === soldier })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 「このカードが原因のときだけ」のドロー・回復・（魔法・罠の）ダメージ
    // ---------------------------------------------------------------------------------------------------------------

    private fun selfEventCard(first: Action, event: GameEventType, selfOnly: Boolean, kind: CardKind = CardKind.MONSTER): CardDef {
        val e = effect(
            one(first),
            one(DamageAction(PlayerRef.OPPONENT, 500), mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(event, who = if (event == GameEventType.DAMAGE_TAKEN) PlayerRef.OPPONENT else PlayerRef.SELF, selfOnly = selfOnly)))
        )
        return if (kind == CardKind.MONSTER) monsterDef("きっかけの兵", e) else spellDef("きっかけの罠", e, kind)
    }

    @Test
    fun `this-card recovery and draw triggers are warned and never fire, even from the card's own effect`() = runBlocking {
        for ((first, event) in listOf(RecoverAction(PlayerRef.SELF, 1000) to GameEventType.LIFE_RECOVERED, DrawAction(PlayerRef.SELF, 1) to GameEventType.CARD_DRAWN)) {
            val def = selfEventCard(first, event, selfOnly = true)
            assertWarns(coded(def, IssueCode.SELF_PLAYER_EVENT), IssueTarget.Clause(1, EffectPart.CONDITION, 0), effectNeverRuns = true)
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { plain("山札$it") }
            val card = inst(def)
            a.monsterZones[0] = card
            assertTrue(engine.activateCard(card, a))
            assertEquals("$event: the card's own ${first::class.simpleName} did fire ②", 8000, b.life)
        }
    }

    @Test
    fun `the same recovery and draw triggers without this-card fire and are not warned`() = runBlocking {
        for ((first, event) in listOf(RecoverAction(PlayerRef.SELF, 1000) to GameEventType.LIFE_RECOVERED, DrawAction(PlayerRef.SELF, 1) to GameEventType.CARD_DRAWN)) {
            val def = selfEventCard(first, event, selfOnly = false)
            assertTrue(issues(def).none { it.code != null })
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(3) { plain("山札$it") }
            val card = inst(def)
            a.monsterZones[0] = card
            assertTrue(engine.activateCard(card, a))
            assertEquals("$event did not fire", 7500, b.life)
        }
    }

    @Test
    fun `a this-card damage trigger on a trap is warned and never fires, on a monster it fires by battle`() = runBlocking {
        val trapDef = selfEventCard(DamageAction(PlayerRef.OPPONENT, 300), GameEventType.DAMAGE_TAKEN, selfOnly = true, kind = CardKind.TRAP)
        assertWarns(coded(trapDef, IssueCode.SELF_PLAYER_EVENT), IssueTarget.Clause(1, EffectPart.CONDITION, 0), effectNeverRuns = true)
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            val trap = setTrap(a, inst(trapDef))
            assertTrue(engine.activateCard(trap, a))
            assertEquals("the trap's own damage fired its this-card trigger", 7700, b.life)
        }
        val monsterDef = selfEventCard(DrawAction(PlayerRef.SELF, 0), GameEventType.DAMAGE_TAKEN, selfOnly = true).copy(atk = 1200)
        assertTrue(coded(monsterDef, IssueCode.SELF_PLAYER_EVENT).isEmpty())
        val (state, engine) = scriptedGame(Scripted(), phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        val attacker = inst(monsterDef)
        attacker.summonedOnTurn = 1
        a.monsterZones[0] = attacker
        engine.declareAttack(attacker, null)
        assertEquals("1200 battle damage and the 500 of the trigger", 8000 - 1200 - 500, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // フィールド（モンスターゾーン）のカードにだけ効く処理（GameEngine canHandle）
    // ---------------------------------------------------------------------------------------------------------------

    private fun stat(zones: List<ZoneType>, selection: SelectionMode = SelectionMode.ALL, upTo: Boolean = false) =
        ModifyStatAction(CardScope(who = PlayerRef.SELF, zones = zones, zone = zones.first(), selection = selection, upTo = upTo), StatKind.ATK, 500)

    @Test
    fun `a stat change that names only the hand is warned and the spell can never be activated`() = runBlocking {
        val def = spellDef("手札強化", effect(one(stat(listOf(ZoneType.HAND)))))
        assertWarns(coded(def, IssueCode.OFF_FIELD_TARGET), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val inHand = plain("手札の兵")
        a.hand += inHand
        a.monsterZones[0] = plain("場の兵")
        val card = inst(def)
        a.hand += card
        assertFalse(engine.isActivatable(card, a))
        assertFalse(engine.activateCard(card, a))
        assertEquals(0, inHand.atkMod)
    }

    @Test
    fun `an optional stat change on the hand is warned as a dead step, the rest of the effect works`() = runBlocking {
        val def = spellDef("手札強化とドロー", effect(one(stat(listOf(ZoneType.HAND), SelectionMode.CHOOSE, upTo = true), DrawAction(PlayerRef.SELF, 1))))
        assertWarns(coded(def, IssueCode.OFF_FIELD_TARGET), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val ui = Scripted()
        ui.cards = { it.candidates.take(it.max) }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += List(2) { plain("山札$it") }
        val inHand = plain("手札の兵")
        a.hand += inHand
        val card = inst(def)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertEquals(0, inHand.atkMod)
        assertEquals(2, a.hand.size)
    }

    @Test
    fun `counters on graveyard cards and a spell raising its own attack are warned and do nothing`() = runBlocking {
        val counters = spellDef("墓地の印", effect(one(AddCounterAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL)), DrawAction(PlayerRef.SELF, 1))))
        // カウンターの処理は、エンジンが「最後まで処理できるか」で数えないので、効果は発動できる（処理だけが何もしない）。
        assertWarns(coded(counters, IssueCode.OFF_FIELD_TARGET), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val selfBuff = spellDef("自分を強化する術", effect(one(ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, 500))))
        assertWarns(coded(selfBuff, IssueCode.OFF_FIELD_TARGET), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(2) { plain("山札$it") }
        val dead = plain("墓地の兵")
        a.graveyard += dead
        val c = inst(counters)
        a.hand += c
        assertTrue(engine.activateCard(c, a))
        assertTrue(dead.counters.isEmpty())
        val s = inst(selfBuff)
        a.hand += s
        assertFalse(engine.isActivatable(s, a))
    }

    @Test
    fun `the same changes on the field work and are not warned, a mixed scope gets only a note`() = runBlocking {
        val field = spellDef("場の強化", effect(one(stat(listOf(ZoneType.MONSTER_ZONE)), AddCounterAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, selection = SelectionMode.ALL)))))
        assertTrue(issues(field).none { it.code != null })
        val mixed = spellDef("あちこち強化", effect(one(stat(listOf(ZoneType.HAND, ZoneType.MONSTER_ZONE)))))
        assertTrue(issues(mixed).none { it.neverWorks })
        assertWarns(coded(mixed, IssueCode.OFF_FIELD_PARTLY), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val onField = plain("場の兵")
        a.monsterZones[0] = onField
        val inHand = plain("手札の兵")
        a.hand += inHand
        val f = inst(field)
        a.hand += f
        assertTrue(engine.activateCard(f, a))
        assertEquals(1500, engine.atkOf(onField))
        assertEquals(1, onField.counterCount("counter"))
        val m = inst(mixed)
        a.hand += m
        assertTrue(engine.activateCard(m, a))
        assertEquals(2000, engine.atkOf(onField))
        assertEquals(0, inHand.atkMod)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // カードを発動させられるのは自分のカードだけ
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `activating the opponent's card is warned and the spell can never be activated, own cards work`() = runBlocking {
        val theirs = spellDef("盗み打ち", effect(one(ActivateCardAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1)))))
        assertWarns(coded(theirs, IssueCode.ACTIVATE_OTHERS_CARD), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = true)
        val mine = spellDef("自分打ち", effect(one(ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)))))
        assertTrue(issues(mine).none { it.code != null })
        val both = spellDef("総出打ち", effect(one(ActivateCardAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.HAND, count = 1)))))
        assertTrue(issues(both).none { it.neverWorks })
        assertEquals(1, coded(both, IssueCode.ACTIVATE_BOTH_SIDES).size)

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { plain("Aの山札$it") }
        b.hand += inst(spellDef("Bの強欲", effect(one(DrawAction(PlayerRef.SELF, 1)))))
        val thief = inst(theirs)
        a.hand += thief
        assertFalse(engine.isActivatable(thief, a))
        assertFalse(engine.activateCard(thief, a))
        a.hand.remove(thief)
        val draw = inst(spellDef("Aの強欲", effect(one(DrawAction(PlayerRef.SELF, 1)))))
        a.hand += draw
        val own = inst(mine)
        a.hand += own
        assertTrue(engine.activateCard(own, a))
        assertTrue(a.graveyard.any { it === draw })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 添え書き（働くが、思ったとおりでないかもしれない）
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an extra summon for the opponent in one's own turn is gone when their turn starts, one's own works`() = runBlocking {
        val gift = spellDef("召喚の贈り物", effect(one(ExtraSummonAction(PlayerRef.OPPONENT, 1))))
        assertWarns(coded(gift, IssueCode.EXTRA_SUMMON_FOR_OPPONENT), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        assertTrue(issues(gift).none { it.neverWorks })
        val own = spellDef("召喚の号令", effect(one(ExtraSummonAction(PlayerRef.SELF, 1))))
        assertTrue(issues(own).none { it.code != null })

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { plain("Aの山札$it") }
        b.deck += List(3) { plain("Bの山札$it") }
        val g = inst(gift)
        a.hand += g
        assertTrue(engine.activateCard(g, a))
        assertEquals(2, b.normalSummonLimit)
        engine.endTurnImmediately()
        assertEquals(1, state.turnPlayerIndex)
        assertEquals("B's extra summon was reset when B's turn began", 1, b.normalSummonLimit)
        engine.endTurnImmediately()
        val o = inst(own)
        a.hand += o
        assertTrue(engine.activateCard(o, a))
        assertEquals(2, a.normalSummonLimit)
    }

    @Test
    fun `more than five tokens are noted and only five come, five are not noted`() = runBlocking {
        val token = CardDef(id = "tok", name = "羊トークン", kind = CardKind.MONSTER, level = 1, isToken = true)
        val seven = spellDef("羊の群れ", effect(one(CreateTokenAction("tok", count = 7))))
        assertWarns(coded(seven, IssueCode.TOO_MANY_TOKENS, token), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        val five = spellDef("羊の五匹", effect(one(CreateTokenAction("tok", count = 5))))
        assertTrue(issues(five, token).none { it.code != null })
        for ((def, expected) in listOf(seven to 5, five to 5)) {
            val (state, engine) = scriptedGame(Scripted())
            state.tokenDefs = listOf(token)
            val a = state.players[0]
            val card = inst(def)
            a.hand += card
            assertTrue(engine.activateCard(card, a))
            assertEquals(expected, a.monsters.size)
        }
    }

    @Test
    fun `a level material summon over both hands is noted and never offers the other player's hand`() = runBlocking {
        fun summon(who: PlayerRef, requirement: MaterialRequirement) = spellDef("儀式", effect(one(MaterialSummonAction(
            material = CardScope(who = who, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))),
            requirement = requirement))))
        val wide = summon(PlayerRef.BOTH, MaterialRequirement.LEVEL_OR_MORE)
        assertWarns(coded(wide, IssueCode.MATERIAL_HIDDEN_LEVELS), IssueTarget.Clause(0, EffectPart.STEP, 0), effectNeverRuns = false)
        assertTrue(issues(summon(PlayerRef.SELF, MaterialRequirement.LEVEL_OR_MORE)).none { it.code != null })
        assertTrue(issues(summon(PlayerRef.BOTH, MaterialRequirement.COUNT)).none { it.code != null })

        val ui = Scripted()
        ui.cards = { it.candidates.take(maxOf(it.min, 1)) }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val target = inst(monsterDef("儀式の竜").copy(level = 6))
        val mine = inst(monsterDef("Aの素材").copy(level = 8))
        val theirs = inst(monsterDef("Bの素材").copy(level = 8))
        a.hand += target
        a.hand += mine
        b.hand += theirs
        val card = inst(wide)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertTrue(ui.asked.none { asked -> asked.candidates.any { it === theirs } })
        assertTrue(b.hand.any { it === theirs })
        assertEquals("one monster was summoned from A's own cards", 1, a.monsters.size)
    }

    private fun graveTrigger(locations: List<ActivationLocation>, event: GameEventType = GameEventType.SENT_TO_GRAVEYARD) =
        monsterDef("墓守", effect(one(DamageAction(PlayerRef.OPPONENT, 500), mode = ActivationMode.MANDATORY, locations = locations,
            conditions = listOf(EventCondition(event, selfOnly = true)))))

    @Test
    fun `a sent-to-the-graveyard trigger on the field only is noted and fires only from the field`() = runBlocking {
        val def = graveTrigger(emptyList())
        assertWarns(coded(def, IssueCode.SELF_SENT_FROM_FIELD_ONLY), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = false)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val inHand = inst(def)
        a.hand += inHand
        val discard = inst(spellDef("手札断ち", effect(one(DiscardAction(PlayerRef.SELF, 1)))))
        a.hand += discard
        assertTrue(engine.activateCard(discard, a))
        assertTrue(a.graveyard.any { it === inHand })
        assertEquals("discarded from the hand: no trigger", 8000, b.life)
        val onField = inst(def)
        a.monsterZones[0] = onField
        val send = inst(spellDef("墓送り", effect(one(ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1))))))
        a.hand += send
        assertTrue(engine.activateCard(send, a))
        assertEquals("sent from the field: trigger", 7500, b.life)
    }

    @Test
    fun `with the graveyard in its location the same trigger fires on a discard and is not noted`() = runBlocking {
        val def = graveTrigger(listOf(ActivationLocation.FIELD, ActivationLocation.GRAVEYARD))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.hand += inst(def)
        val discard = inst(spellDef("手札断ち", effect(one(DiscardAction(PlayerRef.SELF, 1)))))
        a.hand += discard
        assertTrue(engine.activateCard(discard, a))
        assertEquals(7500, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // レビュー b3 の一覧にあったが、いまのエンジンでは働くので注意しないもの（自分が離れたことへの誘発、除外ゾーン）
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a this-card destroyed trigger kept in the banished zone fires when a replacement banishes it`() = runBlocking {
        val def = graveTrigger(listOf(ActivationLocation.BANISHED), GameEventType.DESTROYED)
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        a.monsterZones[1] = inst(monsterDef("差し替えの番人", effect(one(toBanished.copy(scope = toBanished.scope.copy(excludeSelf = true)), mode = ActivationMode.CONTINUOUS))))
        engine.destroy(card)
        assertTrue(a.banished.any { it === card })
        assertEquals(7500, b.life)
    }

    @Test
    fun `a this-card sent-to-the-graveyard trigger kept in the banished zone fires when it leaves the banished zone`() = runBlocking {
        val def = graveTrigger(listOf(ActivationLocation.BANISHED), GameEventType.SENT_TO_GRAVEYARD)
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.banished += card
        val back = inst(spellDef("帰還の術", effect(one(ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.BANISHED, count = 1))))))
        a.hand += back
        assertTrue(engine.activateCard(back, a))
        assertTrue(a.graveyard.any { it === card })
        assertEquals(7500, b.life)
    }

    @Test
    fun `a this-card banished trigger kept in the graveyard fires when it is banished from the graveyard`() = runBlocking {
        val def = graveTrigger(listOf(ActivationLocation.GRAVEYARD), GameEventType.BANISHED)
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.graveyard += card
        val exile = inst(spellDef("除外の術", effect(one(BanishAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1))))))
        a.hand += exile
        assertTrue(engine.activateCard(exile, a))
        assertTrue(a.banished.any { it === card })
        assertEquals(7500, b.life)
    }

    @Test
    fun `a this-card destroyed trigger with the default location fires and is not noted`() = runBlocking {
        val def = graveTrigger(emptyList(), GameEventType.DESTROYED)
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val card = inst(def)
        a.monsterZones[0] = card
        engine.destroy(card)
        assertEquals(7500, b.life)
    }

    @Test
    fun `every code says whether it means never-works, and only the never-works codes can say the effect never runs`() {
        assertEquals(
            setOf(IssueCode.SELF_MOVE_COST, IssueCode.CONTINUOUS_ONE_SHOT, IssueCode.CONTINUOUS_BRANCH, IssueCode.GRANT_NOT_CONTINUOUS,
                IssueCode.REPLACE_NOT_CONTINUOUS, IssueCode.GRANT_INSIDE_GRANT, IssueCode.SELF_PLAYER_EVENT, IssueCode.OFF_FIELD_TARGET,
                IssueCode.ACTIVATE_OTHERS_CARD,
                // b10（EngineReliedWarningsTest）：エンジンの最近の決まりで決して働かない書き方。
                IssueCode.DESTROY_UNREACHABLE, IssueCode.SET_MONSTER, IssueCode.COUNT_OVER_DECK, IssueCode.NEGATE_OUTSIDE_RESPONSE,
                // b10（NeverHappensTest）：決して満たされない【条件】。
                IssueCode.EVENTS_NEVER_TOGETHER, IssueCode.SELF_EVENT_IMPOSSIBLE, IssueCode.CONDITION_NEVER_MET,
                // b11（EventCardAndSelfActivationTest）：「このカードを発動する」。「その出来事の〜」（EVENT_CARD_OUTSIDE_TRIGGER）は、
                // ほかのカードの誘発が「カードを発動する」で発動すると働くので、ここには入らない（添え書き）。
                IssueCode.ACTIVATE_SELF),
            IssueCode.entries.filter { it.neverWorks }.toSet()
        )
    }
}
