package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決して満たされない【条件】への注意（model/CardNeverHappens.kt）を、本物のエンジンで確かめる。
 * b9 の自己対戦で一度も働かなかった効果の一覧から、言い切れた3つの書き方。
 * 注意が出るカードはエンジンで決して発動せず、いちばん近い書き方のカードには注意が出ず、発動する。
 */
class NeverHappensTest {

    private val master = MasterData()

    private fun issues(card: CardDef): List<CardIssue> = validateCard(card, master, Library(master = master, cards = listOf(card)))

    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    private fun plain(name: String) = inst(monsterDef(name))

    private fun activations(player: PlayerState, card: CardInstance) = player.activationsThisTurn.count { it.instanceUid == card.uid }

    private fun assertWarns(found: List<CardIssue>, target: IssueTarget, effectNeverRuns: Boolean): CardIssue {
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one issue at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse(issue!!.blocksSaving)
        assertTrue(issue.neverWorks)
        assertEquals("effectNeverRuns of ${issue.text}", effectNeverRuns, issue.effectNeverRuns)
        assertTrue(issue.message, issue.message.contains("ください") && issue.message.endsWith("。"))
        return issue
    }

    private val onDraw = EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.SELF)
    private val onRecover = EventCondition(GameEventType.LIFE_RECOVERED, who = PlayerRef.SELF)
    private val hit = DamageAction(PlayerRef.OPPONENT, 100)

    private fun trigger(name: String, vararg conditions: Condition) =
        monsterDef(name, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY, conditions = conditions.toList(), actions = listOf(hit)))))

    // ---------------------------------------------------------------------------------------------------------------
    // 種類の違う「〜した場合」の「かつ」
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a draw trigger and a recovery trigger side by side are warned and never fire`() = runBlocking {
        val def = trigger("欲深い泉", onDraw, onRecover)
        val issue = assertWarns(coded(def, IssueCode.EVENTS_NEVER_TOGETHER), IssueTarget.Clause(0, EffectPart.CONDITION, 1), effectNeverRuns = true)
        assertTrue(issue.message, issue.message.contains("「カードをドローした場合」と「ライフを回復した場合」"))
        // 「または」の側に別の種類しか無いものも同じ。
        val withEither = trigger("欲深い泉", EventCondition(GameEventType.DESTROYED, who = PlayerRef.BOTH), AnyOfCondition(listOf(onDraw, onRecover)))
        assertWarns(coded(withEither, IssueCode.EVENTS_NEVER_TOGETHER), IssueTarget.Clause(0, EffectPart.CONDITION, 1), effectNeverRuns = true)

        for (d in listOf(def, withEither)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(5) { plain("山札$it") }
            val card = inst(d)
            a.monsterZones[0] = card
            engine.draw(a, 1)
            engine.recoverLife(a, 500)
            engine.destroy(plain("通りすがり").also { a.monsterZones[1] = it })
            assertFalse(engine.isActivatable(card, a))
            assertEquals(0, activations(a, card))
            assertEquals(8000, b.life)
        }
    }

    @Test
    fun `the same two events joined by or, or two triggers of one kind, are not warned and fire`() = runBlocking {
        val either = trigger("欲深い泉", AnyOfCondition(listOf(onDraw, onRecover)))
        val sameKind = trigger("欲深い泉", onDraw, EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.BOTH))
        assertTrue(issues(either).none { it.code != null })
        assertTrue(issues(sameKind).none { it.code != null })
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(5) { plain("山札$it") }
            a.monsterZones[0] = inst(either)
            engine.draw(a, 1)
            engine.recoverLife(a, 500)
            assertEquals(7800, b.life)
        }
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(5) { plain("山札$it") }
        a.monsterZones[0] = inst(sameKind)
        engine.draw(a, 1)
        assertEquals(7900, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 魔法・罠カードの「このカードが召喚された・攻撃した」
    // ---------------------------------------------------------------------------------------------------------------

    private fun selfEvent(kind: CardKind, event: GameEventType) = EffectText(clauses = listOf(EffectClause(
        mode = ActivationMode.OPTIONAL, conditions = listOf(EventCondition(event, selfOnly = true)), actions = listOf(DrawAction(PlayerRef.SELF, 1))
    ))).let { if (kind == CardKind.MONSTER) monsterDef("呼ばれた者", it) else spellDef("呼ばれた罠", it, kind) }

    @Test
    fun `a trap's this-card-summoned and this-card-attacked triggers are warned and can never happen`() = runBlocking {
        for (event in listOf(GameEventType.SUMMONED, GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED,
            GameEventType.ATTACK_DECLARED, GameEventType.ATTACK_TARGETED)) {
            for (kind in listOf(CardKind.TRAP, CardKind.SPELL)) {
                val issue = assertWarns(coded(selfEvent(kind, event), IssueCode.SELF_EVENT_IMPOSSIBLE), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = true)
                assertTrue(issue.message, issue.message.contains("「このカードが${event.label}場合」"))
            }
        }
        // エンジンは、魔法・罠を召喚・特殊召喚させず、攻撃の対象にもしない。
        val trapDef = selfEvent(CardKind.TRAP, GameEventType.SPECIAL_SUMMONED)
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { plain("山札$it") }
        val trap = inst(trapDef)
        a.hand += trap
        assertFalse(engine.canNormalSummon(trap, a))
        assertFalse(engine.canBeSpecialSummoned(trap, a, null))
        val summoner = inst(spellDef("呼び出しの術", EffectText(clauses = listOf(EffectClause(
            actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))))))))
        a.hand += summoner
        assertFalse("nothing in the hand can be special summoned", engine.isActivatable(summoner, a))
        val set = setTrap(b, inst(selfEvent(CardKind.TRAP, GameEventType.ATTACK_TARGETED)))
        assertTrue(engine.attackTargets().none { it === set })
        assertEquals(0, activations(a, trap))
    }

    @Test
    fun `the same triggers on a monster are not warned and fire`() = runBlocking {
        val def = selfEvent(CardKind.MONSTER, GameEventType.SPECIAL_SUMMONED)
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { plain("山札$it") }
        val card = inst(def)
        a.hand += card
        val summoner = inst(spellDef("呼び出しの術", EffectText(clauses = listOf(EffectClause(
            actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))))))))
        a.hand += summoner
        assertTrue(engine.activateCard(summoner, a))
        assertTrue(a.monsterZones.any { it === card })
        assertEquals(1, activations(a, card))
        assertEquals(1, a.hand.size)
        // ほかのカードのこと（「このカードが」でない）なら、魔法・罠でも注意しない。
        val other = spellDef("見張りの罠", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.OPTIONAL,
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT)), actions = listOf(DrawAction(PlayerRef.SELF, 1))))), CardKind.TRAP)
        assertTrue(issues(other).none { it.code != null })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 決して満たされない数の【条件】
    // ---------------------------------------------------------------------------------------------------------------

    private fun ignition(vararg conditions: Condition) = monsterDef("数の兵", EffectText(clauses = listOf(EffectClause(
        conditions = conditions.toList(), actions = listOf(DrawAction(PlayerRef.SELF, 1))))))

    @Test
    fun `fewer than zero counters, or more than five spell-trap cards, are warned and never met`() = runBlocking {
        val noCounters = ignition(CounterCondition(CardScope(selfOnly = true), cmp = Cmp.LT, value = 0))
        val issue = assertWarns(coded(noCounters, IssueCode.CONDITION_NEVER_MET), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = true)
        assertTrue(issue.message, issue.message.contains("0より少なくならない"))
        val sixSpells = ignition(ZoneCountCondition(PlayerRef.SELF, ZoneType.SPELL_TRAP_ZONE, Cmp.GT, 5))
        val six = assertWarns(coded(sixSpells, IssueCode.CONDITION_NEVER_MET), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = true)
        assertTrue(six.message, six.message.contains("1人5つ"))

        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(5) { plain("山札$it") }
        val counted = inst(noCounters)
        a.monsterZones[0] = counted
        assertFalse(engine.isActivatable(counted, a))
        counted.counters["counter"] = 3
        assertFalse(engine.isActivatable(counted, a))
        val crowded = inst(sixSpells)
        a.monsterZones[1] = crowded
        repeat(5) { a.spellTrapZones[it] = setTrap(a, inst(spellDef("伏せ$it", EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))), CardKind.TRAP)), it) }
        assertFalse(engine.isActivatable(crowded, a))
        assertEquals(0, activations(a, counted) + activations(a, crowded))
    }

    @Test
    fun `the nearest counts that can hold are not warned and work`() = runBlocking {
        val none = ignition(CounterCondition(CardScope(selfOnly = true), cmp = Cmp.LT, value = 1))
        val full = ignition(ZoneCountCondition(PlayerRef.SELF, ZoneType.SPELL_TRAP_ZONE, Cmp.GE, 5))
        val many = ignition(CounterCondition(CardScope(selfOnly = true), cmp = Cmp.GT, value = 50_000))
        val deckCount = ignition(ZoneCountCondition(PlayerRef.SELF, ZoneType.GRAVEYARD, Cmp.GT, 5))
        listOf(none, full, many, deckCount).forEach { assertTrue(it.effect.toString(), issues(it).none { i -> i.code != null }) }
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(5) { plain("山札$it") }
        val n = inst(none)
        a.monsterZones[0] = n
        assertTrue(engine.activateCard(n, a))
        val f = inst(full)
        a.monsterZones[1] = f
        repeat(5) { setTrap(a, inst(spellDef("伏せ$it", EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))), CardKind.TRAP)), it) }
        assertTrue(engine.activateCard(f, a))
        val m = inst(many)
        a.monsterZones[2] = m
        m.counters["counter"] = 50_001
        assertTrue(engine.activateCard(m, a))
        assertEquals(3, a.hand.size)
    }

    @Test
    fun `an impossible count inside an either-or only kills that side, and a common one kills every effect`() {
        val nested = ignition(AnyOfCondition(listOf(CounterCondition(CardScope(selfOnly = true), cmp = Cmp.LT, value = 0), LifeCondition(PlayerRef.SELF, Cmp.GE, 1000))))
        val issue = assertWarns(coded(nested, IssueCode.CONDITION_NEVER_MET), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = false)
        assertTrue(issue.message, issue.message.contains("「または」のほかの条件"))
        val common = monsterDef("数の兵", EffectText(
            conditions = listOf(ZoneCountCondition(PlayerRef.BOTH, ZoneType.MONSTER_ZONE, Cmp.EQ, 6)),
            clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        ))
        val c = assertWarns(coded(common, IssueCode.CONDITION_NEVER_MET), IssueTarget.Common(EffectPart.CONDITION, 0), effectNeverRuns = true)
        assertTrue(c.message, c.message.contains("モンスターゾーンは1人5つ"))
    }

    @Test
    fun `a summon trigger next to a special summon trigger says why in words a player knows, and the fix works`() = runBlocking {
        // レビュー b5 F7：遊ぶ人には特殊召喚も「召喚・特殊召喚」なので、「種類の違う出来事」とだけ言うと嘘に聞こえる。
        val both = monsterDef("二重の呼び声", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true), EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.BOTH)),
            actions = listOf(hit)))))
        val issue = assertWarns(coded(both, IssueCode.EVENTS_NEVER_TOGETHER), IssueTarget.Clause(0, EffectPart.CONDITION, 1), effectNeverRuns = true)
        assertTrue(issue.message, issue.message.contains("特殊召喚は「特殊召喚された」と「召喚・特殊召喚された」の2つの出来事として順に起き"))
        assertFalse(issue.message, issue.message.contains("種類の違う出来事"))
        assertTrue(issue.message, issue.message.contains("「特殊召喚された場合」だけを"))
        // 通常召喚の組み合わせも同じ言い方。召喚と特殊召喚の組み合わせ（本当に違う出来事）は、これまでどおり。
        val normal = trigger("呼び声", EventCondition(GameEventType.SUMMONED, who = PlayerRef.SELF), EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.SELF))
        val normalMessage = coded(normal, IssueCode.EVENTS_NEVER_TOGETHER).single().message
        assertTrue(normalMessage, normalMessage.contains("召喚は「召喚された」と「召喚・特殊召喚された」の2つの出来事"))
        val apart = trigger("呼び声", EventCondition(GameEventType.NORMAL_SUMMONED, who = PlayerRef.SELF), EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.SELF))
        val apartMessage = coded(apart, IssueCode.EVENTS_NEVER_TOGETHER).single().message
        assertTrue(apartMessage, apartMessage.contains("種類の違う出来事"))

        // エンジン：特殊召喚されても、2つを「かつ」で求める効果は発動しない。文のとおり「特殊召喚された」だけを残すと発動する。
        val fixed = monsterDef("二重の呼び声", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, selfOnly = true)), actions = listOf(hit)))))
        assertTrue(issues(fixed).none { it.code != null })
        for ((def, expected) in listOf(both to 8000, fixed to 7900)) {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            val card = inst(def)
            a.hand += card
            val call = inst(spellDef("呼び出し", EffectText(clauses = listOf(EffectClause(
                actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1))))))))
            a.hand += call
            assertTrue(engine.activateCard(call, a))
            assertTrue(a.monsters.any { it === card })
            assertEquals(def.name, expected, b.life)
        }
    }

    @Test
    fun `a count over the field is told in cards a player can place, not 10 things`() = runBlocking {
        // レビュー b5 F6：「フィールドは1人10つ」と読めていた。
        val crowded = ignition(ZoneCountCondition(PlayerRef.SELF, ZoneType.FIELD, Cmp.GT, 10))
        val issue = assertWarns(coded(crowded, IssueCode.CONDITION_NEVER_MET), IssueTarget.Clause(0, EffectPart.CONDITION, 0), effectNeverRuns = true)
        assertFalse(issue.message, issue.message.contains("10つ"))
        assertTrue(issue.message, issue.message.contains("フィールドに置けるカードは1人10枚まで（モンスターゾーン5つと魔法・罠ゾーン5つ）なので"))
        // 10枚ちょうどは満たせる（注意しない）。11枚以上は、盤面を埋めても発動できない。
        val full = ignition(ZoneCountCondition(PlayerRef.SELF, ZoneType.FIELD, Cmp.GE, 10))
        assertTrue(issues(full).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(5) { plain("山札$it") }
        val over = inst(crowded)
        val exact = inst(full)
        a.monsterZones[0] = over
        a.monsterZones[1] = exact
        repeat(3) { a.monsterZones[it + 2] = plain("兵$it") }
        repeat(5) { setTrap(a, inst(spellDef("伏せ$it", EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))), CardKind.TRAP)), it) }
        assertFalse(engine.isActivatable(over, a))
        assertTrue(engine.activateCard(exact, a))
    }

    @Test
    fun `starter and golden library cards get none of these warnings`() {
        val seed = DefaultData.seed()
        val golden = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(Library.serializer(), javaClass.classLoader!!.getResource("library-golden.json")!!.readText())
        val codes = setOf(IssueCode.EVENTS_NEVER_TOGETHER, IssueCode.SELF_EVENT_IMPOSSIBLE, IssueCode.CONDITION_NEVER_MET)
        for (lib in listOf(seed, golden)) {
            lib.cards.forEach { card ->
                val found = validateCard(card, lib.master, lib).filter { it.code in codes }
                assertTrue("${card.name}: ${found.map { it.text }}", found.isEmpty())
            }
        }
    }
}
