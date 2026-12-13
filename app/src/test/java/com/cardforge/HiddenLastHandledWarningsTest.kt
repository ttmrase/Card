package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定 D2 の (b)（引き継ぎメモ y2 の 17.3、レビュー b6 第9回の F9-4）の注意 [IssueCode.HIDDEN_LAST_HANDLED] を、本物のエンジンで
 * 確かめる：働いている効果（永続の効果の【条件】・範囲・増減の量、掛かっている「〜できない」）は、「直前に扱ったカード」が
 * どちらかのプレイヤーに見えていない間（手札・デッキ・裏側で、公開されていない）、その名前・レベル・中身を読まない。
 * 場面の作り方は InForceReadTest と同じ（A が B の手札をデッキに戻す＝見えない、墓地へ送る＝見える）。
 */
class HiddenLastHandledWarningsTest {

    private val master = MasterData()
    private fun coded(card: CardDef) =
        validateCard(card, master, Library(master = master, cards = listOf(card))).filter { it.code == IssueCode.HIDDEN_LAST_HANDLED }

    private fun mon(name: String, level: Int = 4, atk: Int = 1200) = testCard(name, CardKind.MONSTER, level = level, atk = atk)
    private fun spellDef(name: String, vararg clauses: EffectClause) = CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = clauses.toList()))
    private fun continuous(vararg actions: Action, conditions: List<Condition> = emptyList()) =
        EffectClause(mode = ActivationMode.CONTINUOUS, conditions = conditions, actions = actions.toList())

    private val oppMonsters = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
    private val ownMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun assertNote(card: CardDef, target: IssueTarget, then: String): CardIssue {
        val found = coded(card)
        val issue = found.singleOrNull { it.target == target }
        assertTrue("expected one note at ${target.label}: ${found.map { it.text }}", issue != null)
        assertFalse(issue!!.blocksSaving)
        assertFalse(issue.neverWorks)
        assertTrue(issue.message, issue.message.startsWith(
            "「直前に扱ったカード」は、手札・デッキにあるときと裏側のとき（公開されているときと、トークンを除く）は、どちらかの" +
                "プレイヤーに見えていないので、働いている効果はその名前・レベル・属性などを読みません。"
        ))
        assertTrue(issue.message, issue.message.endsWith(then))
        assertFalse(issue.message, issue.message.contains("ください"))
        return issue
    }

    /**
     * B の手札の [handled] を、A の効果がデッキに戻す（[hidden]）か墓地へ送る。A の魔法・罠ゾーンに [def]、場に「竜」。
     * [then] で、そのあとの盤面を読む。
     */
    private fun <T> afterHandling(def: CardDef, handled: CardInstance, hidden: Boolean, then: (GameState, GameEngine, CardInstance) -> T): T = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += handled.also { it.ownerIndex = 1 }
        a.spellTrapZones[1] = CardInstance(newId(), def).also { it.ownerIndex = 0 }
        val dragon = testCard("竜", CardKind.MONSTER, atk = 1000).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        val scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL)
        val move = testSpell("戻し", if (hidden) ToDeckAction(scope) else ToGraveAction(scope)).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(move, a)
        then(state, engine, dragon)
    }

    @Test
    fun `a continuous ATK boost by the level of the handled card reads 0 while that card is hidden`() {
        val def = spellDef("記憶の加護", continuous(ModifyStatAction(ownMonsters, StatKind.ATK, deltaValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = 100))))
        assertNote(def, IssueTarget.Clause(0, EffectPart.STEP, 0), "そのときは、そのレベルを0として数えます。")
        assertEquals(1000, afterHandling(def, mon("丙", level = 8), hidden = true) { _, e, d -> e.atkOf(d) })
        assertEquals(1800, afterHandling(def, mon("丙", level = 8), hidden = false) { _, e, d -> e.atkOf(d) })
    }

    @Test
    fun `a continuous same-name scope reads no name while the handled card is hidden`() {
        val def = spellDef("同名弱化", continuous(ModifyStatAction(oppMonsters.copy(who = PlayerRef.BOTH, filters = listOf(AffectedNameFilter())), StatKind.ATK, delta = -500)))
        assertNote(def, IssueTarget.Clause(0, EffectPart.STEP, 0), "そのときは、「同名」はそのカードの名前に当てはまらず、「同名ではない」は何にも当てはまりません。")
        assertEquals(1000, afterHandling(def, mon("竜"), hidden = true) { _, e, d -> e.atkOf(d) })
        assertEquals(500, afterHandling(def, mon("竜"), hidden = false) { _, e, d -> e.atkOf(d) })
    }

    @Test
    fun `a continuous restriction on the same name does not hold while the handled card is hidden`() {
        val def = spellDef("同名封じ", continuous(RestrictAction(PlayerRef.SELF, RestrictionKind.NORMAL_SUMMON, listOf(AffectedNameFilter()))))
        assertNote(def, IssueTarget.Clause(0, EffectPart.STEP, 0), "そのときは、「同名」はそのカードの名前に当てはまらず、「同名ではない」は何にも当てはまりません。")
        fun canSummon(hidden: Boolean) = afterHandling(def, mon("竜"), hidden) { state, e, _ ->
            val twin = mon("竜").also { it.ownerIndex = 0; state.players[0].hand += it }
            e.canNormalSummon(twin, state.players[0])
        }
        assertTrue(canSummon(hidden = true))
        assertFalse(canSummon(hidden = false))
    }

    @Test
    fun `a continuous condition on the handled card's level does not hold while it is hidden`() {
        val handledIsBig = CardExistsCondition(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(LevelFilter(Cmp.GE, 5)), selection = SelectionMode.ALL))
        val def = spellDef("記憶の灯", continuous(ModifyStatAction(ownMonsters, StatKind.ATK, delta = 1000), conditions = listOf(handledIsBig)))
        assertNote(def, IssueTarget.Clause(0, EffectPart.CONDITION, 0), "そのときは、そのカードはこの指定に当てはまりません。")
        assertEquals(1000, afterHandling(def, mon("丙", level = 8), hidden = true) { _, e, d -> e.atkOf(d) })
        assertEquals(2000, afterHandling(def, mon("丙", level = 8), hidden = false) { _, e, d -> e.atkOf(d) })
    }

    @Test
    fun `a restriction left by a resolved effect is told too, and steps, play locks and activation conditions are not`() {
        val stored = spellDef("同名の禁", EffectClause(actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.NORMAL_SUMMON, listOf(AffectedNameFilter())))))
        assertNote(stored, IssueTarget.Clause(0, EffectPart.STEP, 0), "「同名ではない」は何にも当てはまりません。")
        // エンジンで：B の手札をデッキに戻し（見えない）、そのあと「相手は直前に扱ったカードと同名のモンスターを通常召喚できない」。
        // B の手札のもう1枚の同名は、見えないなら縛られず、墓地へ送った（見える）なら縛られる。
        fun bMaySummonTwin(hidden: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
            b.hand += mon("竜").also { it.ownerIndex = 1 }
            val scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL)
            val spell = testCard("同名の禁", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = listOf(
                if (hidden) ToDeckAction(scope) else ToGraveAction(scope),
                RestrictAction(PlayerRef.OPPONENT, RestrictionKind.NORMAL_SUMMON, listOf(AffectedNameFilter()))
            ))))).also { it.ownerIndex = 0; a.hand += it }
            assertTrue(engine.activateCard(spell, a))
            val twin = mon("竜").also { it.ownerIndex = 1; b.hand += it }
            engine.allowed(b, RestrictionKind.NORMAL_SUMMON, twin)
        }
        assertTrue("hidden: not bound", bMaySummonTwin(hidden = true))
        assertFalse("seen: bound", bMaySummonTwin(hidden = false))
        // 処理の対象（本物を読む）、【制限】の縛り・発動の【条件】（発動する人の知っていることで読む、別の決まり）は言わない。
        val step = spellDef("同名狩り", EffectClause(actions = listOf(DestroyAction(oppMonsters.copy(filters = listOf(AffectedNameFilter()))))))
        val lock = spellDef("同名の誓い", EffectClause(playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, listOf(AffectedNameFilter()), except = false)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))
        val gate = spellDef("同名の兆し", EffectClause(conditions = listOf(CardExistsCondition(oppMonsters.copy(filters = listOf(AffectedNameFilter())))),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))))
        for (def in listOf(step, lock, gate)) assertTrue(def.name, coded(def).isEmpty())
        // 名前を読まない（直前に扱った枚数だけ・種類だけ）なら言わない。
        val count = spellDef("記憶の数", continuous(ModifyStatAction(ownMonsters, StatKind.ATK, deltaValue = CountValue(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, selection = SelectionMode.ALL), multiplier = 100))))
        val kind = spellDef("記憶の種", continuous(ModifyStatAction(ownMonsters, StatKind.ATK, deltaValue = CountValue(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = 100))))
        assertTrue(coded(count).isEmpty())
        assertTrue("the kind is seen in a monster zone: not said", coded(kind).isEmpty())
    }
}
