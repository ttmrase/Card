package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 発動できるかの見積もりと、実際の発動の食い違い。レビュー b4（r-engine-fuzz-3）の F3-13・F3-4・F3-5。
 *
 * - F3-13：手札の魔法は、発動を宣言すると払う前に魔法・罠ゾーンに出る。見積もりは手札にあるままで行っていたので、
 *   「フィールドのカードの数だけ」のように場を数えるコストが、払うときには1枚多く、一覧に出たのに断られた。
 * - F3-4：「カードを発動する」は、候補が発動できるかを見ていなかった。相手のターンの手札の魔法やコストを払えない魔法
 *   しか無くても発動でき、選んだ魔法を場に置いて断られ、戻すだけで使い切った。CPU は発動できない方を選ぶこともあった。
 * - F3-5：「カードを発動する」は、手札・デッキ以外の魔法・罠も、まず場に置いてから発動していた。墓地で使う魔法は、
 *   場では「この場所からは発動できない」になり、戻すだけだった。
 */
class ActivationEstimateReviewTest {

    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    // ---------------------------------------------------------------------------------------------------------
    // F3-13
    // ---------------------------------------------------------------------------------------------------------

    /** 【コスト】フィールドのカードの数だけ、手札をデッキの上に戻す ⇒ 1枚ドローする。 */
    private fun countingSpell() = testSpell("数えて戻す", DrawAction(PlayerRef.SELF, 1), costs = listOf(
        MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1,
            countSpec = CountValue(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), multiplier = 1)),
            MoveDestination.DECK_TOP)
    ))

    @Test
    fun `F3-13 a hand spell whose cost counts the field is not listed when it cannot pay as placed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        state.players[1].monsterZones[0] = monster("相手のモンスター")
        a.hand += monster("手札0")
        val spell = countingSpell()
        a.hand += spell
        // 場は相手のモンスター1体。出したこの魔法も数えるので、手札を2枚戻す必要がある（手札はほかに1枚）。
        assertFalse(engine.isActivatable(spell, a))
        assertTrue(engine.whyCannotActivate(spell, a)!!.startsWith("【コスト】を支払えない"))
        assertFalse(engine.activateCard(spell, a))
        assertTrue("nothing moved", a.hand.any { it === spell } && a.hand.size == 2)
    }

    @Test
    fun `F3-13 the same spell is listed and paid when the hand has enough`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        state.players[1].monsterZones[0] = monster("相手のモンスター")
        a.hand += listOf(monster("手札0"), monster("手札1"))
        val spell = countingSpell()
        a.hand += spell
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertTrue(state.log.any { it.contains("コストとして2枚を") })
        assertTrue(a.graveyard.any { it === spell })
    }

    @Test
    fun `F3-13 a set spell that is already on the field is counted the same way`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        state.players[1].monsterZones[0] = monster("相手のモンスター")
        a.hand += listOf(monster("手札0"), monster("手札1"))
        val spell = countingSpell()
        a.spellTrapZones[0] = spell
        spell.faceDown = true
        spell.setOnTurn = 1
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
    }

    @Test
    fun `F3-13 a hand spell's discard cost still does not count the spell itself`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val spell = testSpell("捨てて引く", DrawAction(PlayerRef.SELF, 1), costs = listOf(DiscardCost(1)))
        a.hand += spell
        assertFalse("only the spell itself in the hand", engine.isActivatable(spell, a))
        a.hand += monster("手札0")
        assertTrue(engine.isActivatable(spell, a))
    }

    /** ①：【コスト】自分の場のカード1枚を手札に戻す ⇒ 相手に100ダメージ。[guard] なら②（永続）：場のカードは自分の効果の対象にならない。 */
    private fun selfShyTrap(guard: Boolean) = testCard("内気な罠", CardKind.TRAP, EffectText(clauses = listOfNotNull(
        EffectClause(costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, count = 1, selection = SelectionMode.CHOOSE), MoveDestination.HAND)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
        EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(GrantProtectionAction(
            CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL), ProtectionKind.NOT_TARGETED, PlayerRef.SELF))
        ).takeIf { guard }
    )))

    @Test
    fun `F3-13 a set trap is estimated face-up, as it is when its cost is paid`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.monsterZones[0] = monster("場のモンスター")
        // 表になると、自分の②が場のカードを「自分の効果の対象にならない」にするので、①のコストで選べるカードが無くなる
        // （生成したカードの対戦、種 21999001 の RG6）。伏せたままの見積もりでは①を払えるように見え、①を選んで断られた。
        val guarded = setTrap(a, selfShyTrap(guard = true), zone = 0)
        assertEquals("① is not offered", emptyList<Int>(), engine.activatableClauses(guarded, a))
        // 永続の②があるので、カードの発動（①を使わない発動）はできる。それを選び、断られない。
        assertTrue(engine.isActivatable(guarded, a))
        assertTrue(state.log.toString(), engine.activateCard(guarded, a))
        assertFalse(state.log.toString(), state.log.any { it.contains("発動できなかった") })
        assertEquals("no ① damage", 8000, state.players[1].life)
        // ②の無い同じ罠は、これまでどおり払える（別の盤面で）。
        val (state2, engine2) = scriptedGame(Scripted())
        val a2 = state2.players[0]
        a2.monsterZones[0] = monster("場のモンスター")
        val plain = setTrap(a2, selfShyTrap(guard = false), zone = 1)
        assertTrue("plain: ${engine2.whyCannotActivate(plain, a2)}", engine2.isActivatable(plain, a2))
        assertTrue(state2.log.toString(), engine2.activateCard(plain, a2))
        assertEquals(7900, state2.players[1].life)
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-4
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-4 a trap that activates a hand spell is not listed in the opponent's turn`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui, turn = 3)
        state.turnPlayerIndex = 1
        val a = state.players[0]
        a.deck += monster("山札0")
        a.hand += testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        val caller = setTrap(a, testCard("呼び出しの罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(
            ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL))))
        ))))))
        assertFalse(state.log.toString(), engine.isActivatable(caller, a))
        assertTrue("still set", caller.faceDown && a.spellTrapZones.any { it === caller })
        // 自分のターンなら発動できる。
        state.turnPlayerIndex = 0
        state.turn = 4
        assertTrue(engine.isActivatable(caller, a))
        assertTrue(engine.activateCard(caller, a))
        assertEquals("the hand spell drew one", 1, a.hand.size)
    }

    @Test
    fun `F3-4 a spell that activates a deck card is not listed when its only candidate cannot be activated`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(testSpell("生贄の術", DrawAction(PlayerRef.SELF, 1), costs = listOf(TributeCost(1))), monster("山札0"))
        val copier = testSpell("写しの書", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)))))
        a.hand += copier
        assertFalse(engine.isActivatable(copier, a))
        assertEquals("効果を最後まで処理できる対象がそろっていない。", engine.whyCannotActivate(copier, a))
        // リリースできるモンスターが出れば、発動できる。
        a.monsterZones[0] = monster("場のモンスター")
        assertTrue(engine.isActivatable(copier, a))
    }

    @Test
    fun `F3-4 the cpu does not pick the candidate that cannot be activated`() = runBlocking {
        val (state, _) = scriptedGame(Scripted())
        val a = state.players[0]
        val engine = GameEngine(state, AiInteraction(state, 0))
        a.deck += listOf(testSpell("生贄の術", DrawAction(PlayerRef.SELF, 1), costs = listOf(TributeCost(1))),
            testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1)), monster("山札0"), monster("山札1"))
        val copier = testSpell("写しの書", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, filters = listOf(KindFilter(CardKind.SPELL)))))
        a.hand += copier
        assertTrue(engine.activateCard(copier, a))
        assertTrue(state.log.toString(), state.log.none { it.contains("元の場所に戻した") })
        assertTrue(a.graveyard.any { it.card.name == "ただのドロー" })
    }

    @Test
    fun `F3-4 an activate-a-card spell that needs the last zone for its candidate is not listed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        // 魔法・罠ゾーンは残り1つ。手札の写しの書を出すとそれが埋まり、デッキの魔法を置く場所が無い。
        repeat(4) { setTrap(a, testCard("伏せ$it", CardKind.TRAP), zone = it) }
        a.deck += listOf(testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1)), monster("山札0"))
        val copier = testSpell("写しの書", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)))))
        a.hand += copier
        assertFalse(engine.isActivatable(copier, a))
        // 1つ空けば発動できる。
        a.spellTrapZones[3] = null
        assertTrue(engine.isActivatable(copier, a))
        assertTrue(engine.activateCard(copier, a))
        assertTrue(a.graveyard.any { it.card.name == "ただのドロー" })
    }

    @Test(timeout = 120_000)
    fun `F3-4 activate-a-card candidates that activate cards themselves are checked one level deep`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        // 場の全てのカードに「お互いのデッキのカードを発動する」を与え、デッキは「デッキのカードを発動する」魔法ばかり
        // （生成したカードの対戦、種 30028003：1手に1秒。候補を確かめるたびに、その候補の候補を「もしも」で確かめていた）。
        a.monsterZones[4] = testCard("授ける者", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(GrantEffectAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, selection = SelectionMode.ALL),
                EffectClause(mode = ActivationMode.OPTIONAL, quick = true,
                    actions = listOf(ActivateCardAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.DECK, count = 1))))))))))
        for (p in listOf(a, b)) {
            for (z in 0 until 4) p.monsterZones[z] = monster("並ぶ者${p.index}$z").also { it.summonedOnTurn = 1 }
            repeat(30) { p.deck += testSpell("写し${p.index}$it", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1))) }
        }
        val t = System.nanoTime()
        val listed = engine.activatableCards(a)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("every own field card can activate a deck spell: $listed", listed.size >= 5)
        assertTrue("activatableCards took $ms ms", ms < 1_500)
    }

    // ---------------------------------------------------------------------------------------------------------
    // F3-5
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `F3-5 an activate-a-card effect activates a graveyard spell where it is`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val g = testCard("墓地の呪文", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(locations = listOf(ActivationLocation.GRAVEYARD), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        )))
        a.graveyard += g
        assertTrue(engine.isActivatable(g, a))
        val caller = testSpell("呼び起こし", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        a.hand += caller
        assertTrue(engine.activateCard(caller, a))
        assertTrue(state.log.toString(), state.log.none { it.contains("元の場所に戻した") || it.contains("「墓地の呪文」を魔法・罠ゾーン") })
        assertTrue(state.log.any { it.contains("Aは「墓地の呪文」の①を発動") })
        assertEquals("drew one", 1, a.hand.size)
        assertTrue("used in the graveyard, stays there", a.graveyard.any { it === g })
    }

    @Test
    fun `F3-5 an activate-a-card effect activates a banished trap where it is`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val t = testCard("除外の罠", CardKind.TRAP, EffectText(clauses = listOf(
            EffectClause(locations = listOf(ActivationLocation.BANISHED), actions = listOf(DamageAction(PlayerRef.OPPONENT, 300)))
        )))
        a.banished += t
        val caller = testSpell("呼び戻し", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.BANISHED, count = 1)))
        a.hand += caller
        assertTrue(engine.activateCard(caller, a))
        assertEquals(7700, b.life)
        assertTrue(state.log.toString(), state.log.none { it.contains("「除外の罠」を魔法・罠ゾーン") })
    }

    @Test
    fun `F3-5 a graveyard spell with only a field effect is still placed and activated`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val g = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.graveyard += g
        val caller = testSpell("呼び起こし", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1)))
        a.hand += caller
        assertTrue(engine.isActivatable(caller, a))
        assertTrue(engine.activateCard(caller, a))
        assertTrue(state.log.any { it.contains("「ただのドロー」を魔法・罠ゾーンに表側で置いた") })
        assertEquals(1, a.hand.size)
        assertTrue(a.graveyard.any { it === g })
    }

    @Test
    fun `F3-5 a hand spell is activated from the hand without being placed by the effect first`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += monster("山札0")
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        val caller = testSpell("呼び出し", ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)))))
        a.hand += caller
        assertTrue(engine.activateCard(caller, a))
        assertTrue(state.log.any { it.contains("Aは「ただのドロー」の①を発動") })
        assertTrue(a.graveyard.any { it === spell })
        assertTrue(a.hand.single().card.name == "山札0")
    }
}
