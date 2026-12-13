package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-1：見積もりの「もしも」の盤面は、カードを動かす手順しか映していなかった。カウンター・ライフ・攻撃力・
 * 表示形式・耐性・制限・このターンの出来事・「直前に扱ったカード」（コストで見せたカードも）を変える手順の後の数と
 * 場合分けを、その手順が無かった盤面で読み、一覧に出てデッキが尽きる、または書けるはずの発動が一覧に出なかった。
 */
class EstimateBoardStateTest {
    private fun monster(name: String, owner: Int = 0, atk: Int = 1200) =
        testCard(name, CardKind.MONSTER, atk = atk).also { it.ownerIndex = owner }

    private fun onField(card: CardInstance, owner: PlayerState, zone: Int): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        owner.monsterZones[zone] = card
        return card
    }

    /** 一覧に出たら発動し、発動したプレイヤーがデッキ切れで負けていないこと。一覧に出たかを返す。 */
    private suspend fun listedAndSafe(engine: GameEngine, state: GameState, card: CardInstance, me: PlayerState): Boolean {
        val listed = engine.isActivatable(card, me)
        if (listed) {
            assertTrue("listed, so it is activated: ${state.log.takeLast(6)}", engine.activateCard(card, me))
            assertFalse("listed, so it resolves without a deck-out: ${state.outcome?.text} ${state.log.takeLast(8)}", state.finished)
        }
        return listed
    }

    @Test
    fun `counters put by an earlier step are counted by the draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        // ①：このカードにカウンターを2つ乗せ、このカードのカウンターの数だけドローする。デッキ1枚。
        val m = onField(testCard("数える者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(actions = listOf(
            AddCounterAction(CardScope(selfOnly = true), amount = 2),
            DrawAction(PlayerRef.SELF, countValue = CounterValue(scope = CardScope(selfOnly = true)))
        ))))), a, 0)
        assertFalse(listedAndSafe(engine, state, m, a))
    }

    @Test
    fun `damage of an earlier step decides the branch`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.life = 1500
        a.deck += monster("山札0")
        a.deck += monster("山札1")
        // ①：自分は1000ダメージを受ける。その後、ライフが1000より多ければ100回復、1000以下なら3枚ドロー。
        val m = onField(testCard("賭ける者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DamageAction(PlayerRef.SELF, 1000)),
            branches = listOf(
                EffectBranch(conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.GT, 1000)), actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                EffectBranch(conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.LE, 1000)), actions = listOf(DrawAction(PlayerRef.SELF, 3)))
            )
        )))), a, 0)
        assertFalse(listedAndSafe(engine, state, m, a))
    }

    @Test
    fun `an attack raised by an earlier step decides the branch`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        // ①：このカードの攻撃力を2000上げる。その後、攻撃力3000以上の自分のモンスターがいれば2枚ドロー、いなければ100回復。
        val m = onField(testCard("昂る者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            actions = listOf(ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, 2000)),
            branches = listOf(
                EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(Cmp.GE, 3000))))), actions = listOf(DrawAction(PlayerRef.SELF, 2))),
                EffectBranch(conditions = emptyList(), actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
            )
        ))), atk = 1200), a, 0)
        assertFalse(listedAndSafe(engine, state, m, a))
    }

    /** 生成したカードの自己対戦（コントローラー 86330001）で見つかった形：ダメージの出来事は「〜したターン」の条件が読む。 */
    @Test
    fun `the damage event of an earlier step is seen by a this-turn condition`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        // 相手に500ダメージを与える。その後、自分の効果で相手にダメージを与えたターンなら2枚ドロー、そうでなければ100回復。
        // デッキ1枚。
        val card = testCard("焼いて引く", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)),
            branches = listOf(
                EffectBranch(
                    conditions = listOf(EventCondition(GameEventType.DAMAGE_TAKEN, who = PlayerRef.OPPONENT, cause = CauseFilter.BY_SELF_EFFECT, window = EventWindow.THIS_TURN)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 2))
                ),
                EffectBranch(conditions = emptyList(), actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
            )
        )))).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(listedAndSafe(engine, state, card, a))
        assertTrue("the estimate's event is gone after the query", state.eventsThisTurn.none { it.type == GameEventType.DAMAGE_TAKEN })
    }

    /**
     * 前の手順の結果を読む数（「破壊した数だけ」）も、前の手順を済ませた盤面で読む。発動時点では分からないとして飛ばして
     * いたので、ダメージの出来事が起きず、コントローラーの自己対戦 86330001 のカードが一覧に出て、デッキが尽きた。
     */
    @Test
    fun `a count of the previous step is read after that step`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += monster("山札0")
        onField(monster("相手の兵", 1), b, 0)
        // 相手のモンスター1体を破壊し、破壊した数×500ダメージを与える。その後、自分の効果でダメージを与えたターンなら2枚ドロー。
        val card = testCard("砕いて焼く", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)),
                DamageAction(PlayerRef.OPPONENT, 0, amountValue = AffectedCountValue(multiplier = 500))
            ),
            branches = listOf(
                EffectBranch(
                    conditions = listOf(EventCondition(GameEventType.DAMAGE_TAKEN, who = PlayerRef.OPPONENT, cause = CauseFilter.BY_SELF_EFFECT, window = EventWindow.THIS_TURN)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 2))
                ),
                EffectBranch(conditions = emptyList(), actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
            )
        )))).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(listedAndSafe(engine, state, card, a))
    }

    /** 「破壊し、破壊した数だけドローする」：デッキが足りなければ一覧に出ない（デッキが尽きて負けない）。 */
    @Test
    fun `a draw by the number destroyed needs that many cards in the deck`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += monster("山札0")
        onField(monster("相手の兵0", 1), b, 0)
        onField(monster("相手の兵1", 1), b, 1)
        val card = testSpell("砕いて引く",
            DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)),
            DrawAction(PlayerRef.SELF, countValue = AffectedCountValue(multiplier = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(listedAndSafe(engine, state, card, a))
        // 相手のモンスターが1体なら、1枚引けばよい。
        b.monsterZones[1] = null
        assertTrue(listedAndSafe(engine, state, card, a))
    }

    /** payCostsShown は見せたカードを「直前に扱ったカード」にする（効果が「見せたカード」を指せるように）。見積もりも同じ。 */
    @Test
    fun `an effect naming the card shown by its cost is listed and summons that card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val shown = monster("見せる兵").also { a.hand += it }
        // 手札のモンスター1体を見せて発動：直前に扱ったカード（見せたモンスター）を特殊召喚する。
        val s = testSpell("見せて呼ぶ", SpecialSummonAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(KindFilter(CardKind.MONSTER)))),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))
        ).also { it.ownerIndex = 0; a.hand += it }
        ui.skipping += 1
        assertTrue("listed: ${engine.activationRefusal(s, a)?.text}", engine.isActivatable(s, a))
        assertTrue("activated: ${state.log}", engine.activateCard(s, a))
        assertTrue("the shown card is summoned: ${state.log}", a.monsters.any { it === shown })
    }

    /** 見せられるのが手札の魔法だけなら、見せたカードは特殊召喚できない：一覧に出ない。 */
    @Test
    fun `reference - a shown card that cannot be summoned is not listed`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.hand += testSpell("手札の魔法", DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = 0 }
        val s = testSpell("見せて呼ぶ", SpecialSummonAction(CardScope(triggerCard = TriggerCardRef.LAST_HANDLED, filters = listOf(KindFilter(CardKind.MONSTER)))),
            costs = listOf(RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(engine.isActivatable(s, a))
    }

    /** 相手のライフを0にするなら、そこで決着がつき、後のドローは処理しない：デッキが無くても発動できる。 */
    @Test
    fun `a step that ends the duel lets the rest go unchecked`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.life = 500
        val card = testSpell("止めの一撃", DamageAction(PlayerRef.OPPONENT, 1000), DrawAction(PlayerRef.SELF, 3))
            .also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.activationRefusal(card, a)?.text, engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals(0, state.winnerIndex)
    }

    /** 前の手順が掛けた制限（「このターン、特殊召喚できない」）の後の特殊召喚は、処理できない。 */
    @Test
    fun `a restriction of an earlier step blocks a later summon`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.hand += monster("手札の兵")
        val card = testSpell("縛って呼ぶ",
            RestrictAction(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON),
            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(engine.isActivatable(card, a))
        assertTrue("the estimate's restriction is gone after the query", a.restrictions.isEmpty())
    }

    /** 参照：カードを動かす前の手順は、これまでも数えていた（墓地へ送ってから、墓地の数だけドロー）。 */
    @Test
    fun `reference - cards sent by an earlier step are counted by the draw`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += monster("手札0")
        a.hand += monster("手札1")
        val card = testSpell("送って引く", ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 2)),
            DrawAction(PlayerRef.SELF, countValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertFalse(listedAndSafe(engine, state, card, a))
    }
}
