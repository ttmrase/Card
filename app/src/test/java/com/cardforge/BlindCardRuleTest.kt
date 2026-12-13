package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * バッチ6（決まり K）：読むだけの問い合わせの答えは、尋ねた人が問い合わせを始めたときに知ってよいことだけで決まる。
 * 見えないカード（相手の手札・デッキ、見せられていない裏側のカード）は、見積もりが表にしても動かしても見えないまま
 * （引き継ぎメモ 15 章の表）。どのテストも、見えないカードだけを替えた盤面を2つ以上作り、一覧と理由の文が同じことと、
 * 表のとおりの答えになることを確かめる。
 *
 * F7-1（レビュー b5 第7回）：相手の裏側のモンスターを表にしてから、その攻撃力を後の手順が読んでいた。
 * K-1（引き継ぎメモ 14.6）：相手の手札の中身で、手順の候補の数が決まっていた。
 */
class BlindCardRuleTest {
    private fun monster(name: String, owner: Int, atk: Int = 1200, level: Int = 4, effect: EffectText? = null) =
        testCard(name, CardKind.MONSTER, effect, level = level, atk = atk).also { it.ownerIndex = owner }

    private fun spell(name: String, owner: Int) =
        testSpell(name, DamageAction(PlayerRef.OPPONENT, 100)).also { it.ownerIndex = owner }

    private fun setFaceDown(card: CardInstance, owner: PlayerState, zone: Int = 0): CardInstance {
        card.ownerIndex = owner.index
        card.summonedOnTurn = 1
        card.faceDown = true
        card.position = Position.DEFENSE
        owner.monsterZones[zone] = card
        return card
    }

    /** A が見る、[card] が出るか・一覧・使えるカード・理由の文。 */
    private fun look(engine: GameEngine, a: PlayerState, card: CardInstance): List<Any?> = listOf(
        engine.isActivatable(card, a),
        engine.activatableCards(a).map { it.card.name },
        engine.actionableCards(a).map { it.card.name }.sorted(),
        engine.activationRefusal(card, a)?.text
    )

    private fun hand(vararg cards: CardInstance) = cards.toList()

    // ---------------------------------------------------------------- F7-1

    private val flipThenDestroyWeak = arrayOf(
        ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), Position.ATTACK),
        DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(AtkFilter(Cmp.LE, 1000)), count = 1))
    )

    @Test
    fun `flipping the opponent's face-down monster does not let a later step read it`() {
        fun lookWith(hiddenAtk: Int): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            setFaceDown(monster("伏せた兵", 1, atk = hiddenAtk), state.players[1])
            val card = testSpell("暴いて砕く", *flipThenDestroyWeak).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val weak = lookWith(500)
        assertEquals(weak, lookWith(2000))
        // 裏側のモンスターがいれば出る（攻撃力が何でも）。
        assertEquals(true, weak[0])
    }

    @Test
    fun `the flipped monster is destroyed only if it really fits`() {
        for ((atk, destroyed) in listOf(500 to true, 2000 to false)) runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            val hidden = setFaceDown(monster("伏せた兵", 1, atk = atk), b)
            val card = testSpell("暴いて砕く", *flipThenDestroyWeak).also { it.ownerIndex = 0; a.hand += it }
            assertTrue(engine.activateCard(card, a))
            assertEquals("ATK $atk", destroyed, b.graveyard.any { it === hidden })
            if (!destroyed) assertFalse("表になったまま残る", b.monsterZones[0]!!.faceDown)
        }
    }

    /** 表にした見えないカードの永続効果も、見積もりでは読まない（読むと、働き出した効果で中身が分かる）。 */
    @Test
    fun `a flipped monster's own continuous effect is not read`() {
        val lock = EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON, duration = RestrictionDuration.THIS_TURN))
        )))
        fun lookWith(locks: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            setFaceDown(monster("伏せた兵", 1, effect = if (locks) lock else null), state.players[1])
            a.hand += monster("手札の兵", 0)
            val card = testSpell("暴いて呼ぶ",
                ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), Position.ATTACK),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val plain = lookWith(false)
        assertEquals(plain, lookWith(true))
        assertEquals(true, plain[0])
    }

    // ---------------------------------------------------------------- K-1

    private val banishHandMonster = BanishAction(
        CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)
    )

    @Test
    fun `an effect on the opponent's hand is offered whatever the hand holds`() {
        fun lookWith(cards: (Int) -> List<CardInstance>): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += cards(1)
            val card = testSpell("覗いて除外", banishHandMonster).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val withMonster = lookWith { hand(monster("相手の兵", it)) }
        assertEquals(withMonster, lookWith { hand(spell("相手の魔法", it)) })
        assertEquals(true, withMonster[0])
        // 手札が無ければ、何であっても対象にならない。
        assertEquals(false, lookWith { emptyList() }[0])
    }

    @Test
    fun `when the real hand holds no monster the step does nothing`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        val held = spell("相手の魔法", 1).also { b.hand += it }
        val card = testSpell("覗いて除外", banishHandMonster).also { it.ownerIndex = 0; a.hand += it }
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertTrue("手札に残る", b.hand.single() === held)
        assertTrue(b.banished.isEmpty())
    }

    // ---------------------------------------------------------------- 表のほかの行

    /** 【条件】は、見えないカードが何であっても満たすときだけ満たす。 */
    @Test
    fun `a condition on the opponent's hand holds only if it holds whatever the hand is`() {
        fun listed(negate: Boolean, cards: (Int) -> List<CardInstance>): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += cards(1)
            a.deck += (0 until 3).map { monster("山札$it", 0) }
            val card = testCard("覗いて引く", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                conditions = listOf(CardExistsCondition(
                    CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))), negate = negate
                )),
                actions = listOf(DrawAction(PlayerRef.SELF, 1))
            )))).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        // 「相手の手札にモンスターがいる場合」：本物がモンスターでも、見えないうちは満たすと言えない。
        assertFalse(listed(false) { hand(monster("相手の兵", it)) })
        assertFalse(listed(false) { hand(spell("相手の魔法", it)) })
        // 「いない場合」：見えないカードが1枚でもあれば、モンスターかもしれない。手札が空なら満たす。
        assertFalse(listed(true) { hand(spell("相手の魔法", it)) })
        assertTrue(listed(true) { emptyList() })
    }

    /**
     * 場合分けの【条件】が見えないカードで分からなければ、どちらになっても最後まで処理できることを求める（処理するときは
     * 本物で決まる）。分からない場合を当てはまらないとだけ見ると、「相手の手札にモンスターがいれば2枚ドロー、いなければ
     * 100回復」が、デッキ1枚で一覧に出て、本物の手札にモンスターがいれば2枚引いて負けた。
     */
    @Test
    fun `a branch that depends on hidden cards must work either way`() {
        val handHasMonster = CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))))
        fun play(mode: BranchMode, holdsMonster: Boolean, deck: Int): Pair<Boolean, Boolean> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += if (holdsMonster) monster("相手の兵", 1) else spell("相手の魔法", 1)
            a.deck += (0 until deck).map { monster("山札$it", 0) }
            val card = testCard("賭けの儀", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(RecoverAction(PlayerRef.SELF, 100)),
                branches = listOf(
                    EffectBranch(conditions = listOf(handHasMonster), actions = listOf(DrawAction(PlayerRef.SELF, 2))),
                    EffectBranch(conditions = emptyList(), actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
                ),
                branchMode = mode
            )))).also { it.ownerIndex = 0; a.hand += it }
            val listed = engine.isActivatable(card, a)
            if (listed) engine.activateCard(card, a)
            listed to (state.outcome?.reason == DuelEndReason.DECK_OUT)
        }
        for (mode in listOf(BranchMode.FIRST_MATCH, BranchMode.ALL_MATCHING)) {
            // デッキ1枚：本物の手札にモンスターがいれば2枚引けない。手札の中身に関わらず出ない。
            assertEquals("$mode", play(mode, true, 1).first, play(mode, false, 1).first)
            assertFalse("$mode", play(mode, true, 1).first)
            // デッキ2枚：どちらでも通る。
            assertTrue("$mode", play(mode, true, 2).first)
            assertTrue("$mode", play(mode, false, 2).first)
            assertFalse("$mode never decks out", play(mode, true, 2).second)
        }
    }

    /** カードの発動の【発動時】の効果も、【条件】が分からなければ、処理する場合と飛ばす場合の両方で通ることを求める。 */
    @Test
    fun `an on-activation effect whose condition depends on hidden cards must work either way`() {
        fun listed(deck: Int): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += spell("相手の魔法", 1)
            a.deck += (0 until deck).map { monster("山札$it", 0) }
            val card = testCard("賭けの陣", CardKind.SPELL, EffectText(clauses = listOf(
                EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                EffectClause(
                    mode = ActivationMode.ON_ACTIVATION,
                    conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL))))),
                    actions = listOf(DrawAction(PlayerRef.SELF, 2))
                ),
                EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                    ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)
                ))
            ))).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertFalse(listed(1))
        assertTrue(listed(2))
    }

    /** 見えないカードを数える数（「相手の手札のモンスターの数だけドロー」）は、見えないカードも数えた多い方で読む。 */
    @Test
    fun `a count of the opponent's hidden cards is read at its largest`() {
        fun listed(handIsMonsters: Boolean, deck: Int): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += (0 until 3).map { if (handIsMonsters) monster("相手の兵$it", 1) else spell("相手の魔法$it", 1) }
            a.deck += (0 until deck).map { monster("山札$it", 0) }
            val card = testSpell("数えて引く", DrawAction(PlayerRef.SELF, countValue = CountValue(
                CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL),
                multiplier = 1
            ))).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertEquals(listed(true, 2), listed(false, 2))
        assertFalse(listed(false, 2))
        assertTrue(listed(false, 3))
        assertTrue(listed(true, 3))
    }

    /** 見えないカードのレベルを数として読むなら、ありうるいちばん高いレベル（12）。 */
    @Test
    fun `a level read from the opponent's hidden card is the highest a card can have`() {
        fun listed(level: Int, deck: Int): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += monster("相手の兵", 1, level = level)
            a.deck += (0 until deck).map { monster("山札$it", 0) }
            val card = testSpell("抜いて引く",
                ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.RANDOM)),
                DrawAction(PlayerRef.SELF, countValue = LevelValue(LevelSource.LAST_HANDLED))
            ).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertEquals(listed(1, 11), listed(8, 11))
        assertFalse(listed(1, 11))
        assertTrue(listed(1, 12))
    }

    /** コストは本物のカードで払う：見えないカードは、中身を読むコストの候補に数えない（数えると、出たのに断られる）。 */
    @Test
    fun `a cost on the opponent's hidden cards is not counted as payable`() {
        fun listed(handIsMonster: Boolean): Boolean = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += if (handIsMonster) monster("相手の兵", 1) else spell("相手の魔法", 1)
            a.deck += (0 until 3).map { monster("山札$it", 0) }
            val card = testSpell("奪って引く", DrawAction(PlayerRef.SELF, 1), costs = listOf(MoveCost(
                CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)
            ))).also { it.ownerIndex = 0; a.hand += it }
            engine.isActivatable(card, a)
        }
        assertFalse(listed(true))
        assertFalse(listed(false))
    }

    /** 相手のデッキのカードを中身で選ぶ手順も、相手の見えないカードを見る手順：デッキにカードがあれば出る。 */
    @Test
    fun `an effect on the opponent's deck is offered whatever the deck holds`() {
        fun lookWith(monsters: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].deck += (0 until 3).map { if (monsters) monster("相手の山札$it", 1) else spell("相手の山札$it", 1) }
            val card = testSpell("山を崩す", ToGraveAction(
                CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.DECK, filters = listOf(LevelFilter(Cmp.GE, 7)), count = 1)
            )).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val withMonsters = lookWith(true)
        assertEquals(withMonsters, lookWith(false))
        assertEquals(true, withMonsters[0])
    }

    /**
     * ターンを終える前の確かめ（[GameEngine.endTurnCheck]）は、先のフェイズで起きる【強制】の効果を見る。相手の伏せた罠の
     * その効果を読むと、確かめの答えで伏せた罠の中身が分かった（生成カードの対戦、regular5 102022002・102027003）。
     */
    @Test
    fun `the end-turn check does not read the opponent's face-down card`() {
        fun check(mandatory: Boolean): EndTurnCheck = runBlocking {
            val (state, engine) = scriptedGame(Scripted(), turn = 3, phase = Phase.MAIN1)
            val a = state.players[0]
            val b = state.players[1]
            a.monsterZones[0] = monster("騎士", 0, atk = 1800).also { it.summonedOnTurn = 1 }
            val effect = if (!mandatory) EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))
            else EffectText(clauses = listOf(EffectClause(
                mode = ActivationMode.MANDATORY,
                conditions = listOf(PhaseCondition(listOf(Phase.BATTLE))),
                actions = listOf(PreventAttackAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
            )))
            setTrap(b, testCard("伏せた罠", CardKind.TRAP, effect).also { it.ownerIndex = 1 })
            engine.endTurnCheck(a)
        }
        assertEquals(check(false).attackers.map { it.card.name }, check(true).attackers.map { it.card.name })
        assertEquals(check(false).canNormalSummon, check(true).canNormalSummon)
    }

    /** CPU が選ぶ発動も、同じ一覧から：B（CPU）の一覧も、A の手札の中身で変わらない。 */
    @Test
    fun `the opponent's list does not depend on my hand either`() {
        fun listedForB(aHolds: (Int) -> CardInstance): List<String> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            state.turnPlayerIndex = 1
            val b = state.players[1]
            state.players[0].hand += aHolds(0)
            b.hand += testSpell("覗いて除外", banishHandMonster).also { it.ownerIndex = 1 }
            engine.activatableCards(b).map { it.card.name }
        }
        assertEquals(listedForB { monster("Aの兵", it) }, listedForB { spell("Aの魔法", it) })
    }
}
