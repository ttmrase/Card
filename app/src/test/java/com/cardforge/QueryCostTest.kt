package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面が呼ぶ「読むだけの問い合わせ」の重さ（レビュー b3 の RG-P と R2-10）。
 *
 * 盤面は R2HelperCostBench（レビュー）と同じ、両者とも場が埋まり、墓地30枚・除外10枚・永続効果が5つずつ・制限30・
 * このターンの出来事400、という重い盤面。a143743 では、発動できない理由をカードごとに聞くと、自分のカード17枚で
 * 2.4秒、発動できる一覧1回で0.1秒、ターン終了の確認1回で0.2秒かかっていた（永続効果を問い合わせの中で何百回も
 * 調べ直していた）。今は問い合わせの中で1度だけ調べる。時間の上限は、遅い機械でも越えないように十分に大きく取る。
 */
class QueryCostTest {

    private fun mon(name: String, atk: Int, def: Int, level: Int = 4, effect: EffectText? = null, attr: String? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def, effect = effect, attributeId = attr))

    private fun card(name: String, kind: CardKind, effect: EffectText?) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = kind, effect = effect))

    private val own = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
    private val opp = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun cont(vararg actions: Action, conditions: List<Condition> = emptyList()) =
        EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, conditions = conditions, actions = actions.toList())))

    private val boost = cont(
        ModifyStatAction(own.copy(filters = listOf(AtkFilter(Cmp.GE, 1000))), StatKind.ATK,
            deltaValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 10)),
        conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL, filters = listOf(KindFilter(CardKind.MONSTER)))))
    )
    private val grant = cont(
        GrantEffectAction(own, EffectClause(conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)), actions = listOf(DrawAction(PlayerRef.SELF, 1))))
    )
    private val shield = cont(GrantProtectionAction(own.copy(filters = listOf(AttributeFilter("dark"))), ProtectionKind.BATTLE_DESTRUCTION))
    private val lock = cont(PreventAttackAction(opp.copy(filters = listOf(LevelFilter(Cmp.GE, 7)))))
    private val restrict = cont(
        RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON, listOf(LevelFilter(Cmp.GE, 5))),
        conditions = listOf(EventCondition(GameEventType.SUMMONED, who = PlayerRef.SELF, window = EventWindow.THIS_TURN))
    )

    private fun spellWith(i: Int) = card(
        "魔法$i", CardKind.SPELL,
        EffectText(clauses = listOf(EffectClause(
            costs = listOf(DiscardCost(1), PayLifeCost(100)),
            conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL))),
            actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(Cmp.LE, 3000)))))
        )))
    )

    private fun graveEffect(i: Int) = mon(
        "墓地の兵$i", 1000 + i, 800, effect = EffectText(
            locations = listOf(ActivationLocation.GRAVEYARD),
            clauses = listOf(EffectClause(costs = listOf(DiscardSelfCost(banish = true)), actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        )
    )

    private fun trapCard(i: Int) = card(
        "罠$i", CardKind.TRAP,
        EffectText(clauses = listOf(EffectClause(actions = listOf(DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE))))))
    )

    private fun build(): Pair<GameState, GameEngine> {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1, turn = 5)
        for (p in state.players) {
            val tag = if (p.index == 0) "A" else "B"
            p.monsterZones[0] = mon("強化役$tag", 1500, 1200, effect = boost)
            p.monsterZones[1] = mon("授け役$tag", 1400, 1000, effect = grant)
            p.monsterZones[2] = mon("盾役$tag", 1300, 1600, effect = shield, attr = "dark")
            p.monsterZones[3] = mon("封じ役$tag", 1700, 900, effect = lock, level = 7)
            p.monsterZones[4] = mon("縛り役$tag", 1100, 1100, effect = restrict)
            repeat(3) { p.spellTrapZones[it] = trapCard(it).also { t -> t.faceDown = true; t.setOnTurn = 1 } }
            p.spellTrapZones[3] = card("永続$tag", CardKind.SPELL, cont(ModifyStatAction(own, StatKind.DEF, 100)))
            p.spellTrapZones[4] = card("永続2$tag", CardKind.SPELL, cont(ModifyStatAction(opp.copy(filters = listOf(KindFilter(CardKind.MONSTER))), StatKind.ATK, -50)))
            repeat(4) { p.hand += spellWith(it) }
            repeat(3) { p.hand += mon("手札の兵$it", 1200 + it * 100, 1000, level = if (it == 2) 5 else 4) }
            repeat(30) { p.graveyard += graveEffect(it) }
            repeat(10) { p.banished += mon("除外$it", 500, 500) }
            repeat(30) { p.deck += mon("山札$it", 1000, 1000) }
            repeat(30) { p.restrictions += PlayRestriction(RestrictionKind.entries[it % RestrictionKind.entries.size], listOf(AttributeFilter("x$it")), false, 99) }
            repeat(20) { p.permissions += PlayPermission(PermissionKind.DIRECT_ATTACK, listOf(AttributeFilter("y$it")), false, 99) }
            p.monsters.forEach { m -> repeat(15) { m.statChanges += StatChange(StatKind.ATK, 10, null); m.atkMod += 10 } }
        }
        val anyCard = state.players[0].monsters.first()
        repeat(400) { state.eventsThisTurn += GameEvent(GameEventType.SUMMONED, it % 2, anyCard) }
        repeat(300) { state.addLog("ログ$it", LogKind.NOTE, 0, listOf(anyCard)) }
        return state to engine
    }

    private fun millis(block: () -> Unit): Double {
        block() // 1度目はクラスの読み込みなどで遅いので数えない。
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e6
    }

    @Test
    fun `the screen's per-card helpers stay fast on a full board`() {
        val (state, engine) = build()
        val a = state.players[0]
        val b = state.players[1]
        val mine = a.hand + a.monsters + a.spellsAndTraps
        val pass = millis {
            engine.activatableCards(a)
            mine.forEach { engine.activationRefusal(it, a) }
            mine.forEach { engine.whyCannotActivate(it, a) }
            engine.endTurnCheck(a)
            engine.respondableCards(b)
            a.hand.forEach { engine.canNormalSummon(it, a) }
        }
        // a143743: about 5.6 s for this pass on the reviewer's machine.
        assertTrue("one screen pass took $pass ms", pass < 600)
        val all = millis { engine.activationRefusals(a) }
        assertTrue("activationRefusals took $all ms", all < 300)
    }

    @Test
    fun `isActivatable and activationRefusals agree with activatableCards for every card`() {
        val (state, engine) = build()
        for (phase in listOf(Phase.MAIN1, Phase.BATTLE, Phase.END)) {
            state.phase = phase
            for (player in state.players) {
                val listed = engine.activatableCards(player)
                val refusals = engine.activationRefusals(player)
                val cards = state.players.flatMap { it.hand + it.monsters + it.spellsAndTraps + it.graveyard + it.banished }
                for (card in cards) {
                    val expected = listed.any { it === card }
                    assertEquals("$phase ${player.name} $card", expected, engine.isActivatable(card, player))
                    if (refusals.containsKey(card)) {
                        assertEquals("$phase ${player.name} $card", engine.activationRefusal(card, player), refusals[card])
                        assertEquals(expected, refusals[card] == null)
                    }
                }
            }
        }
    }
}
