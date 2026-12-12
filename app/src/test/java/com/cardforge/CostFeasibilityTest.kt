package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * コストは書いてある順に払い、前のコストで使ったカードは後のコストに使えない。
 * 合わせて足りないなら、はじめから発動できない。払っている途中で足りなくなったら、払った分を戻す。
 * どの問い合わせも、選べる枚数より多くを求めない（やめられない選択で、画面が先へ進めなくなるため）。
 */
class CostFeasibilityTest {

    private val script = Scripted()

    private fun noImpossiblePrompt() {
        val bad = script.asked.filter { it.candidates.isNotEmpty() && it.min > it.candidates.size }
        assertTrue(
            "選べる枚数より多くを求めた問い合わせ: " +
                bad.map { "${it.prompt} min=${it.min} 候補=${it.candidates.size} やめられる=${it.info.cancellable}" },
            bad.isEmpty()
        )
    }

    private fun drawWithCosts(name: String, vararg costs: Cost) =
        testSpell(name, DrawAction(PlayerRef.SELF, 1), costs = costs.toList())

    @Test
    fun `two discards from the same hand are counted together`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = drawWithCosts("重ねた代価", DiscardCost(1), DiscardCost(2))
        val x = testCard("手札X", CardKind.MONSTER)
        val y = testCard("手札Y", CardKind.MONSTER)
        me.hand.addAll(listOf(spell, x, y))
        me.deck.add(testCard("山札", CardKind.MONSTER))

        assertTrue(engine.activatableClauses(spell, me).isEmpty())
        assertFalse(engine.activatableCards(me).any { it === spell })
        val refusal = engine.activationRefusal(spell, me)
        assertNotNull(refusal)
        assertTrue(refusal!!.text, refusal.text.startsWith("【コスト】を支払えない。"))
        assertTrue(refusal.text, refusal.text.contains("ほかのコストと合わせると足りない"))

        assertFalse(engine.activateCard(spell, me))
        noImpossiblePrompt()
        assertEquals("何も捨てていない", listOf(spell, x, y), me.hand.toList())
    }

    @Test
    fun `a card-wide cost and a clause cost share the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = testCard(
            "二重の代償", CardKind.SPELL,
            EffectText(
                costs = listOf(DiscardCost(1)),
                clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1))))
            )
        )
        val only = testCard("最後の1枚", CardKind.MONSTER)
        me.hand.addAll(listOf(spell, only))

        assertNotNull(engine.activationRefusal(spell, me))
        assertFalse(engine.activateCard(spell, me))
        assertTrue("最後の1枚は手札に残る", me.hand.any { it === only })
        assertTrue(me.graveyard.isEmpty())
    }

    @Test
    fun `with enough cards both discards are paid`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = drawWithCosts("重ねた代価", DiscardCost(1), DiscardCost(2))
        me.hand.add(spell)
        repeat(3) { me.hand.add(testCard("手札$it", CardKind.MONSTER)) }
        me.deck.add(testCard("山札", CardKind.MONSTER))

        assertTrue(engine.activateCard(spell, me))
        noImpossiblePrompt()
        assertEquals(4, me.graveyard.size)
        assertEquals("引いた1枚だけ", 1, me.hand.size)
    }

    @Test
    fun `a later cost keeps the cards only it can use`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        // 手札を1枚捨て、さらに手札のモンスターを1枚捨てる。手札はモンスター1枚と魔法1枚。
        val spell = drawWithCosts(
            "選り分け", DiscardCost(1), DiscardCost(1, filters = listOf(KindFilter(CardKind.MONSTER)))
        )
        val monster = testCard("モンスター", CardKind.MONSTER)
        val other = testCard("魔法", CardKind.SPELL)
        me.hand.addAll(listOf(spell, monster, other))
        me.deck.add(testCard("山札", CardKind.MONSTER))

        assertTrue(engine.activatableCards(me).any { it === spell })
        assertTrue(engine.activateCard(spell, me))

        val costs = script.of(PromptPurpose.COST)
        assertEquals("1つ目では、2つ目に要るモンスターを候補に出さない", listOf(other), costs[0].candidates)
        assertEquals(listOf(monster), costs[1].candidates)
        assertTrue(me.graveyard.containsAll(listOf(monster, other)))
        noImpossiblePrompt()
    }

    @Test
    fun `an up-to cost asks for at most what is there`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        // ライフを100払い、手札を2枚まで墓地へ送る。手札はこのカードのほかに1枚。
        val spell = drawWithCosts(
            "まで払い",
            PayLifeCost(100),
            MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 2, upTo = true))
        )
        val fodder = testCard("手札", CardKind.MONSTER)
        me.hand.addAll(listOf(spell, fodder))
        me.deck.add(testCard("山札", CardKind.MONSTER))

        assertTrue(engine.activatableCards(me).any { it === spell })
        assertTrue(engine.activateCard(spell, me))

        val asked = script.of(PromptPurpose.COST).single()
        assertEquals(1, asked.min)
        assertEquals(1, asked.max)
        assertTrue(asked.prompt, asked.prompt.contains("2枚まで"))
        assertTrue(me.graveyard.any { it === fodder })
        assertEquals(7900, me.life)
        noImpossiblePrompt()
    }

    @Test
    fun `an up-to cost with nothing to take pays nothing`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = drawWithCosts(
            "まで払い", MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 2, upTo = true))
        )
        me.hand.add(spell)
        me.deck.add(testCard("山札", CardKind.MONSTER))

        assertTrue(engine.activateCard(spell, me))
        assertTrue(script.of(PromptPurpose.COST).isEmpty())
        assertEquals("ドローした", 1, me.hand.size)
    }

    @Test
    fun `a tribute and a move from the field share the monsters`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = drawWithCosts(
            "場の代価",
            TributeCost(1),
            MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE), MoveDestination.HAND)
        )
        me.hand.add(spell)
        me.monsterZones[0] = testCard("ただ1体", CardKind.MONSTER).also { it.summonedOnTurn = 1 }

        assertNotNull(engine.activationRefusal(spell, me))
        assertFalse(engine.activateCard(spell, me))
        assertNotNull("モンスターは場に残る", me.monsterZones[0])
    }

    @Test
    fun `the screen is never left with a selection it can neither complete nor cancel`() = runBlocking {
        val c = testController()
        c.attach(this)
        val s = c.state
        val me = s.players[0]
        s.turn = 2
        s.phase = Phase.MAIN1
        me.hand.clear()
        val spell = drawWithCosts("重ねた代価", DiscardCost(1), DiscardCost(2))
        me.hand.addAll(listOf(spell, testCard("手札X", CardKind.MONSTER), testCard("手札Y", CardKind.MONSTER)))
        assertFalse("発動できる扱いにしない", c.engine.activatableCards(me).any { it === spell })

        assertTrue(c.act { activateCard(spell, me) })
        var guard = 0
        while (guard++ < 10) {
            untilPromptOrIdle(c)
            val prompt = c.pendingPrompt as? DuelPrompt.CardSelection ?: break
            assertFalse(
                "「${prompt.message}」 min=${prompt.min} 候補=${prompt.candidates.size}",
                prompt.min > prompt.candidates.size && !prompt.cancellable
            )
            c.resolveSelection(prompt.candidates.take(prompt.min), prompt)
        }
        assertFalse(c.busy)
        assertEquals(3, me.hand.size)
    }

    // -----------------------------------------------------------------------
    // 払っている途中で足りなくなったら、払った分を戻す
    // -----------------------------------------------------------------------

    @Test
    fun `a response whose cost fails halfway leaves nothing paid and the trap set`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        // 【コスト】手札を1枚捨て、さらに手札を1枚捨てる ⇒ その発動を無効にする。
        val trap = setTrap(
            foe,
            testCard(
                "二重の代償", CardKind.TRAP,
                EffectText(clauses = listOf(EffectClause(costs = listOf(DiscardCost(1), DiscardCost(1)), actions = listOf(NegateAction))))
            )
        )
        val first = testCard("1枚目", CardKind.MONSTER)
        val second = testCard("2枚目", CardKind.MONSTER)
        foe.hand.addAll(listOf(first, second))
        val spell = drawWithCosts("ただのドロー")
        me.hand.add(spell)
        me.deck.add(testCard("山札", CardKind.MONSTER))

        // 応答で罠を選ぶ。2つ目のコスト（もうやめられない）には何も選ばない。
        script.cards = { asked ->
            when {
                asked.info.purpose == PromptPurpose.RESPONSE -> listOf(trap)
                asked.info.purpose == PromptPurpose.COST && !asked.info.cancellable -> emptyList()
                else -> null
            }
        }
        assertTrue(engine.activateCard(spell, me))

        val where = "罠 faceDown=${trap.faceDown}, Bの手札=${foe.hand}, 墓地=${foe.graveyard}, ログ=${state.log.takeLast(5)}"
        assertTrue("払った1枚目は手札に戻る。$where", foe.hand.any { it === first } && foe.hand.any { it === second })
        assertTrue("罠は伏せたまま。$where", trap.faceDown && foe.spellTrapZones[0] === trap)
        assertTrue(foe.graveyard.isEmpty())
        assertTrue("発動しなかった罠は、相手の行動を無効にしない", me.hand.size == 1)
        assertTrue("伏せたままの罠の名前は、ログに残さない。$where", state.log.none { it.contains("二重の代償") })
        assertTrue(script.notices.any { it.contains("【コスト】を支払えなかった") })
    }

    @Test
    fun `a spell whose cost fails halfway goes back to its place in the hand`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = drawWithCosts("半端な代価", PayLifeCost(500), DiscardCost(1))
        val x = testCard("手札X", CardKind.MONSTER)
        val y = testCard("手札Y", CardKind.MONSTER)
        me.hand.addAll(listOf(x, spell, y))
        me.deck.add(testCard("山札", CardKind.MONSTER))
        // ライフを払ったあとの選択（やめられない）で、何も選ばない。
        script.cards = { if (it.info.purpose == PromptPurpose.COST) emptyList() else null }

        assertFalse(engine.activateCard(spell, me))

        assertEquals("払ったライフは戻る", 8000, me.life)
        assertEquals("手札の元の位置に戻る", listOf(x, spell, y), me.hand.toList())
        assertTrue(me.spellTrapZones.all { it == null })
        assertTrue("取りやめた発動の行は残さない: ${state.log}", state.log.none { it.contains("半端な代価") })
        assertTrue(state.log.last(), state.log.last().contains("発動できなかった"))
    }

    // -----------------------------------------------------------------------
    // 特殊召喚するために選んだモンスターは、コストに使えない
    // -----------------------------------------------------------------------

    @Test
    fun `the monster reserved for summoning is not offered as a cost`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        // 【コスト】手札を1枚捨て、出すモンスターのレベル×100のライフを払う ⇒ 手札のモンスター1体を特殊召喚する。
        val spell = testCard(
            "手札からの招来", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(DiscardCost(1), PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                        actions = listOf(
                            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))))
                        )
                    )
                )
            )
        )
        val x = testCard("出すつもりのX", CardKind.MONSTER, level = 4)
        val y = testCard("残るY", CardKind.MONSTER, level = 4)
        me.hand.addAll(listOf(spell, x, y))
        script.cards = { asked ->
            when (asked.info.purpose) {
                PromptPurpose.SUMMON_TARGET -> listOf(x)
                PromptPurpose.COST -> listOf(x).filter { c -> asked.candidates.any { it === c } }.ifEmpty { null }
                else -> null
            }
        }

        assertTrue(engine.activateCard(spell, me))

        val cost = script.of(PromptPurpose.COST).single()
        assertTrue("出すモンスターはコストの候補に出ない", cost.candidates.none { it === x })
        assertSame(x, me.monsterZones.filterNotNull().single())
        assertTrue(me.graveyard.any { it === y })
        assertEquals(7600, me.life)
    }

    @Test
    fun `when only the reserved monster could pay the cost it cannot be chosen to summon`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val spell = testCard(
            "手札からの招来", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(DiscardCost(1), PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))),
                        actions = listOf(
                            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))))
                        )
                    )
                )
            )
        )
        // 手札はこのカードとモンスター1体だけ：出すモンスターと捨てるカードが同じになってしまう。
        val x = testCard("ただ1体", CardKind.MONSTER, level = 4)
        me.hand.addAll(listOf(spell, x))

        assertFalse(engine.activatableCards(me).any { it === spell })
        assertNull(script.of(PromptPurpose.SUMMON_TARGET).firstOrNull())
    }
}
