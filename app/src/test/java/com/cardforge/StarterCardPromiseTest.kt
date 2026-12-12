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
 * 最初から入っているカード（とヘルプの例に使うカード）が、テキストどおりに動くか（いちばん素直な場面で）。
 * レビュー b4（r-engine-rules-3）の道具をそのまま入れたもの。4b5c6ed ですべて通っていた。エンジンの決まりを変えるときに、
 * はじめのデッキのカードが言っていることを壊していないかを見る。
 */
class StarterCardPromiseTest {

    private val lib = DefaultData.seed()
    private fun def(name: String) = lib.cards.first { it.name == name }

    inner class Duel(turn: Int = 3, turnPlayer: Int = 0, phase: Phase = Phase.MAIN1) {
        val ui = Scripted()
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), lib.master).also {
            it.turnPlayerIndex = turnPlayer
            it.turn = turn
            it.phase = phase
        }
        val engine = GameEngine(state, ui, kotlin.random.Random(7))
        val a get() = state.players[0]
        val b get() = state.players[1]
        fun make(name: String, owner: PlayerState) = CardInstance(newId(), def(name)).also { it.ownerIndex = owner.index }
        fun hand(p: PlayerState, name: String) = make(name, p).also { p.hand += it }
        fun deck(p: PlayerState, name: String) = make(name, p).also { p.deck += it }
        fun grave(p: PlayerState, name: String) = make(name, p).also { p.graveyard += it }
        fun monster(p: PlayerState, name: String, position: Position = Position.ATTACK) = make(name, p).also {
            val zone = p.freeMonsterZones().first()
            p.monsterZones[zone] = it
            engine.applyPosition(it, position)
            it.summonedOnTurn = 1
        }
        fun set(p: PlayerState, name: String, onTurn: Int = 1) = make(name, p).also {
            val zone = p.freeSpellTrapZones().first()
            p.spellTrapZones[zone] = it
            it.faceDown = true
            it.setOnTurn = onTurn
        }
        fun filler(p: PlayerState, n: Int) = repeat(n) { deck(p, "岩石の門番") }
        fun log() = state.log.joinToString("\n")
    }

    // ------------------------------------------------------------------ アララギの号令

    @Test
    fun `gorei searches, reveals, mills up to the count and locks non-araragi special summons`() = runBlocking {
        val d = Duel()
        val gorei = d.hand(d.a, "アララギの号令")
        d.deck(d.a, "アララギの儀式")
        val m1 = d.deck(d.a, "アララギの巫女")
        val m2 = d.deck(d.a, "アララギの巫女")
        d.deck(d.a, "岩石の門番")
        d.ui.cards = { asked -> if (asked.prompt.contains("墓地")) asked.candidates.take(asked.max) else null }
        assertTrue(d.engine.activateCard(gorei, d.a))
        assertTrue("searched: ${d.a.hand}", d.a.hand.any { it.card.name == "アララギの儀式" })
        assertEquals("milled up to 1 (one araragi spell in hand): ${d.log()}", 1, d.a.graveyard.count { it.card.name == "アララギの巫女" })
        assertTrue("gorei in the graveyard", d.a.graveyard.any { it === gorei })
        val outsider = d.make("岩石の門番", d.a)
        assertFalse("non-araragi special summon locked", d.engine.canBeSpecialSummoned(outsider, d.a, null))
        assertTrue("araragi allowed", d.engine.canBeSpecialSummoned(d.make("アララギの巫女", d.a), d.a, null))
        Unit
    }

    // ------------------------------------------------------------------ アララギの巫女

    @Test
    fun `maiden searches when normal summoned, once per turn by name`() = runBlocking {
        val d = Duel()
        val m = d.hand(d.a, "アララギの巫女")
        val dragon = d.deck(d.a, "アララギの守護竜")
        d.filler(d.a, 2)
        assertTrue(d.engine.normalSummon(m, d.a, asSet = false))
        assertTrue("searched the dragon: ${d.log()}", d.a.hand.any { it === dragon })
        Unit
    }

    @Test
    fun `maiden searches when special summoned by the ritual`() = runBlocking {
        val d = Duel()
        val ritual = d.hand(d.a, "アララギの儀式")
        val m = d.deck(d.a, "アララギの巫女")
        val dragon = d.deck(d.a, "アララギの守護竜")
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.SUMMON_TARGET || asked.prompt.contains("特殊召喚")) listOf(m) else null }
        assertTrue(d.engine.activateCard(ritual, d.a))
        assertTrue("maiden on the field: ${d.log()}", d.a.monsters.any { it === m })
        assertEquals("paid 500", 7500, d.a.life)
        assertTrue("searched after the special summon: ${d.log()}", d.a.hand.any { it === dragon })
        Unit
    }

    @Test
    fun `a set maiden does not search`() = runBlocking {
        val d = Duel()
        val m = d.hand(d.a, "アララギの巫女")
        d.deck(d.a, "アララギの守護竜")
        assertTrue(d.engine.normalSummon(m, d.a, asSet = true))
        assertEquals(0, d.a.hand.size)
    }

    // ------------------------------------------------------------------ アララギの守護竜

    @Test
    fun `guardian dragon discards one and destroys one opponent monster, once per turn`() = runBlocking {
        val d = Duel()
        val dragon = d.monster(d.a, "アララギの守護竜")
        d.hand(d.a, "岩石の門番")
        d.hand(d.a, "機械騎士ヴェル")
        val t1 = d.monster(d.b, "岩石の門番")
        val t2 = d.monster(d.b, "機械騎士ヴェル")
        assertTrue(d.engine.isActivatable(dragon, d.a))
        assertTrue(d.engine.activateCard(dragon, d.a))
        assertEquals("one destroyed", 1, d.b.monsters.size)
        assertEquals("one discarded", 1, d.a.hand.size)
        assertFalse("second use refused", d.engine.isActivatable(dragon, d.a))
        Unit
    }

    @Test
    fun `guardian dragon cannot be used in the battle phase or from the hand`() = runBlocking {
        val d = Duel(phase = Phase.BATTLE)
        val dragon = d.monster(d.a, "アララギの守護竜")
        d.hand(d.a, "岩石の門番")
        d.monster(d.b, "岩石の門番")
        assertFalse(d.engine.isActivatable(dragon, d.a))
        val d2 = Duel()
        val inHand = d2.hand(d2.a, "アララギの守護竜")
        d2.hand(d2.a, "岩石の門番")
        d2.monster(d2.a, "アララギの巫女")
        d2.monster(d2.b, "岩石の門番")
        assertFalse(d2.engine.isActivatable(inHand, d2.a))
    }

    // ------------------------------------------------------------------ 知識の巻物

    @Test
    fun `scroll draws two, stays, then its second effect, then each only once per turn`() = runBlocking {
        val d = Duel()
        val scroll = d.hand(d.a, "知識の巻物")
        val mon = d.monster(d.a, "岩石の門番")
        d.hand(d.a, "機械騎士ヴェル")
        d.filler(d.a, 4)
        d.ui.option = { _, _ -> 0 }
        assertTrue(d.engine.activateCard(scroll, d.a))
        assertEquals("drew two (hand: ${d.a.hand})", 3, d.a.hand.size)
        assertTrue("stays face-up", d.a.spellTrapZones.any { it === scroll } && !scroll.faceDown)
        assertTrue("second effect available", d.engine.isActivatable(scroll, d.a))
        assertEquals(listOf(1), d.engine.activatableClauses(scroll, d.a))
        assertTrue(d.engine.activateCard(scroll, d.a))
        assertEquals(2600, d.engine.atkOf(mon))
        assertFalse("both used", d.engine.isActivatable(scroll, d.a))
        val second = d.hand(d.a, "知識の巻物")
        assertFalse("same name, both used", d.engine.isActivatable(second, d.a))
        Unit
    }

    // ------------------------------------------------------------------ 静寂の結界

    @Test
    fun `barrier negates a spell activation and destroys it`() = runBlocking {
        val d = Duel()
        val spell = d.hand(d.a, "累なる怨嗟")
        d.grave(d.a, "岩石の門番")
        val barrier = d.set(d.b, "静寂の結界")
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(barrier) else null }
        d.engine.activateCard(spell, d.a)
        assertEquals("no damage: ${d.log()}", 8000, d.b.life)
        assertTrue(d.a.graveyard.any { it === spell })
        assertTrue(d.b.graveyard.any { it === barrier })
    }

    @Test
    fun `barrier negates a normal summon and the monster is destroyed`() = runBlocking {
        val d = Duel()
        val mon = d.hand(d.a, "岩石の門番")
        val barrier = d.set(d.b, "静寂の結界")
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(barrier) else null }
        d.engine.normalSummon(mon, d.a, asSet = false)
        assertTrue("destroyed: ${d.log()}", d.a.graveyard.any { it === mon })
    }

    @Test
    fun `barrier stops an attack`() = runBlocking {
        val d = Duel(phase = Phase.BATTLE)
        val mon = d.monster(d.a, "岩石の門番")
        val barrier = d.set(d.b, "静寂の結界")
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE && asked.playerIndex == 1) listOf(barrier) else null }
        d.engine.declareAttack(mon, null)
        assertEquals("no damage: ${d.log()}", 8000, d.b.life)
    }

    // ------------------------------------------------------------------ 崩落の罠 / 不滅の守護者 / 機械騎士アルマ

    @Test
    fun `collapse destroys all opponent monsters, the guardian survives, alma burns`() = runBlocking {
        val d = Duel()
        val trap = d.set(d.a, "崩落の罠")
        d.monster(d.b, "岩石の門番")
        val alma = d.monster(d.b, "機械騎士アルマ")
        val guard = d.monster(d.b, "不滅の守護者")
        assertTrue(d.engine.isActivatable(trap, d.a))
        assertTrue(d.engine.activateCard(trap, d.a))
        assertEquals("only the guardian is left: ${d.b.monsters}", listOf(guard), d.b.monsters)
        assertEquals("alma: 800 to A: ${d.log()}", 7200, d.a.life)
        assertTrue(d.b.graveyard.any { it === alma })
    }

    @Test
    fun `collapse needs two opponent monsters`() = runBlocking {
        val d = Duel()
        val trap = d.set(d.a, "崩落の罠")
        d.monster(d.b, "岩石の門番")
        assertFalse(d.engine.isActivatable(trap, d.a))
    }

    @Test
    fun `immortal guardian raises its own and other rock monsters' defence, only its controller's`() = runBlocking {
        val d = Duel()
        val g = d.monster(d.a, "不滅の守護者")
        val gate = d.monster(d.a, "岩石の門番")
        val theirGate = d.monster(d.b, "岩石の門番")
        assertEquals(2800, d.engine.defOf(g))
        assertEquals(1900, d.engine.defOf(gate))
        assertEquals(1500, d.engine.defOf(theirGate))
        // cannot be chosen by the opponent's guardian dragon
        val d2 = Duel()
        val dragon = d2.monster(d2.a, "アララギの守護竜")
        d2.hand(d2.a, "岩石の門番")
        d2.monster(d2.b, "不滅の守護者")
        assertFalse(d2.engine.isActivatable(dragon, d2.a))
    }

    @Test
    fun `alma burns when destroyed by battle`() = runBlocking {
        val d = Duel(phase = Phase.BATTLE)
        val dragon = d.monster(d.a, "アララギの守護竜")
        val alma = d.monster(d.b, "機械騎士アルマ")
        d.engine.declareAttack(dragon, alma)
        assertEquals("400 battle to B", 7600, d.b.life)
        assertEquals("800 burn to A: ${d.log()}", 7200, d.a.life)
    }

    @Test
    fun `alma does not burn when tributed`() = runBlocking {
        val d = Duel()
        d.monster(d.a, "機械騎士アルマ")
        val g = d.hand(d.a, "不滅の守護者")
        assertTrue(d.engine.normalSummon(g, d.a, asSet = false))
        assertEquals(8000, d.b.life)
    }

    // ------------------------------------------------------------------ 残響の巨神

    @Test
    fun `echo titan destroyed by the opponent's effect searches a level 10 monster`() = runBlocking {
        val d = Duel()
        val dragon = d.monster(d.a, "アララギの守護竜")
        d.hand(d.a, "岩石の門番")
        val titan = d.monster(d.b, "残響の巨神")
        val other = d.deck(d.b, "残響の巨神")
        d.deck(d.b, "岩石の門番")
        assertTrue(d.engine.activateCard(dragon, d.a))
        assertTrue(d.b.graveyard.any { it === titan })
        assertTrue("searched: ${d.log()}", d.b.hand.any { it === other })
    }

    @Test
    fun `echo titan destroyed by battle does nothing`() = runBlocking {
        val d = Duel(phase = Phase.BATTLE)
        val a = d.monster(d.a, "残響の巨神")
        val titan = d.monster(d.b, "残響の巨神")
        d.deck(d.b, "残響の巨神")
        d.deck(d.a, "残響の巨神")
        d.engine.declareAttack(a, titan)
        assertEquals(0, d.b.hand.size)
        assertEquals(0, d.a.hand.size)
    }

    @Test
    fun `echo titan banished by the opponent's effect returns to the hand`() = runBlocking {
        val d = Duel()
        val banisher = testSpell("除外の術", BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1, selection = SelectionMode.CHOOSE)))
        banisher.ownerIndex = 0
        d.a.hand += banisher
        val titan = d.monster(d.b, "残響の巨神")
        assertTrue(d.engine.activateCard(banisher, d.a))
        assertTrue("back to hand: ${d.log()}", d.b.hand.any { it === titan })
    }

    // ------------------------------------------------------------------ 巡りの祈り

    @Test
    fun `prayer returns two graveyard cards to the deck bottom and draws one, from the hand`() = runBlocking {
        val d = Duel()
        val prayer = d.hand(d.a, "巡りの祈り")
        val g1 = d.grave(d.a, "岩石の門番")
        val g2 = d.grave(d.a, "機械騎士ヴェル")
        val top = d.deck(d.a, "アララギの巫女")
        d.deck(d.a, "アララギの巫女")
        assertTrue(d.engine.activateCard(prayer, d.a))
        assertTrue("drew the top: ${d.a.hand}", d.a.hand.any { it === top })
        assertEquals("bottom", listOf(g1, g2).toSet(), d.a.deck.takeLast(2).toSet())
        assertTrue(d.a.graveyard.any { it === prayer })
    }

    @Test
    fun `prayer needs two cards in the graveyard`() = runBlocking {
        val d = Duel()
        val prayer = d.hand(d.a, "巡りの祈り")
        d.grave(d.a, "岩石の門番")
        d.deck(d.a, "アララギの巫女")
        assertFalse(d.engine.isActivatable(prayer, d.a))
    }

    // ------------------------------------------------------------------ 累なる怨嗟

    @Test
    fun `grudge deals 200 per own graveyard monster`() = runBlocking {
        val d = Duel()
        val g = d.hand(d.a, "累なる怨嗟")
        repeat(3) { d.grave(d.a, "岩石の門番") }
        d.grave(d.a, "巡りの祈り")
        d.grave(d.b, "岩石の門番")
        assertTrue(d.engine.activateCard(g, d.a))
        assertEquals(7400, d.b.life)
    }

    // ------------------------------------------------------------------ 宵の帰還

    @Test
    fun `dusk return is offered in the end phase and returns a monster`() = runBlocking {
        val d = Duel(phase = Phase.MAIN2)
        val trap = d.set(d.a, "宵の帰還")
        val gate = d.grave(d.a, "岩石の門番")
        assertFalse("not in main 2", d.engine.isActivatable(trap, d.a))
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.PHASE_ACTIVATION) asked.candidates.take(1) else null }
        d.engine.advancePhase()
        assertTrue("returned: ${d.log()}", d.a.hand.any { it === gate })
    }

    @Test
    fun `dusk return is offered in the opponent's end phase`() = runBlocking {
        val d = Duel(turn = 4, turnPlayer = 1, phase = Phase.MAIN2)
        val trap = d.set(d.a, "宵の帰還", onTurn = 3)
        val gate = d.grave(d.a, "岩石の門番")
        d.ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.PHASE_ACTIVATION) asked.candidates.take(1) else null }
        d.engine.advancePhase()
        assertTrue("returned: ${d.log()}", d.a.hand.any { it === gate })
    }

    // ------------------------------------------------------------------ 先読みの書

    @Test
    fun `foresight sets a trap from the deck that cannot be used this turn`() = runBlocking {
        val d = Duel()
        val book = d.hand(d.a, "先読みの書")
        val trap = d.deck(d.a, "崩落の罠")
        d.monster(d.b, "岩石の門番")
        d.monster(d.b, "機械騎士ヴェル")
        assertTrue(d.engine.activateCard(book, d.a))
        assertTrue(d.a.spellTrapZones.any { it === trap } && trap.faceDown)
        assertFalse("not this turn", d.engine.isActivatable(trap, d.a))
        d.state.turn = 5
        assertTrue("next turn", d.engine.isActivatable(trap, d.a))
    }

    // ------------------------------------------------------------------ 警告の妖精

    @Test
    fun `fairy in hand destroys a monster the opponent special summoned, once per turn`() = runBlocking {
        val d = Duel(turn = 4, turnPlayer = 1)
        val fairy = d.hand(d.a, "警告の妖精")
        val fairy2 = d.hand(d.a, "警告の妖精")
        val ritual = d.hand(d.b, "アララギの儀式")
        val m = d.deck(d.b, "アララギの巫女")
        d.deck(d.b, "アララギの守護竜")
        assertTrue(d.engine.activateCard(ritual, d.b))
        assertTrue("fairy used: ${d.log()}", d.a.graveyard.any { it === fairy || it === fairy2 })
        assertTrue("maiden destroyed: ${d.log()}", d.b.graveyard.any { it === m })
        assertEquals("only one fairy used", 1, d.a.graveyard.size)
    }

    // ------------------------------------------------------------------ 嘆きの巫子

    @Test
    fun `lament recovers 1000 when its owner takes damage and goes to the graveyard`() = runBlocking {
        val d = Duel(turn = 4, turnPlayer = 1)
        val lament = d.hand(d.a, "嘆きの巫子")
        val g = d.hand(d.b, "累なる怨嗟")
        repeat(2) { d.grave(d.b, "岩石の門番") }
        assertTrue(d.engine.activateCard(g, d.b))
        assertEquals("8000 - 400 + 1000: ${d.log()}", 8600, d.a.life)
        assertTrue(d.a.graveyard.any { it === lament })
    }

    @Test
    fun `lament is not triggered by paying life`() = runBlocking {
        val d = Duel()
        d.hand(d.a, "嘆きの巫子")
        val ritual = d.hand(d.a, "アララギの儀式")
        d.deck(d.a, "アララギの巫女")
        assertTrue(d.engine.activateCard(ritual, d.a))
        assertEquals(7500, d.a.life)
    }

    // ------------------------------------------------------------------ 終わらない祝祭

    @Test
    fun `endless feast recovers 500, stays, once per turn, again next turn`() = runBlocking {
        val d = Duel()
        val feast = d.hand(d.a, "終わらない祝祭")
        assertTrue(d.engine.activateCard(feast, d.a))
        assertEquals(8500, d.a.life)
        assertTrue(d.a.spellTrapZones.any { it === feast } && !feast.faceDown)
        assertFalse("once per turn", d.engine.isActivatable(feast, d.a))
        d.a.activationsThisTurn.clear()
        d.state.turn = 5
        assertTrue("again next turn", d.engine.isActivatable(feast, d.a))
        assertTrue(d.engine.activateCard(feast, d.a))
        assertEquals(9000, d.a.life)
    }

    // ------------------------------------------------------------------ アララギの旗印

    @Test
    fun `banner draws one on activation and stays`() = runBlocking {
        val d = Duel()
        val banner = d.hand(d.a, "アララギの旗印")
        val top = d.deck(d.a, "岩石の門番")
        val m = d.monster(d.a, "アララギの巫女")
        assertTrue(d.engine.activateCard(banner, d.a))
        assertTrue(d.a.hand.any { it === top })
        assertEquals(1700, d.engine.atkOf(m))
        assertFalse("cannot be activated again", d.engine.isActivatable(banner, d.a))
    }

    @Test
    fun `a set banner can be activated the turn it was set`() = runBlocking {
        val d = Duel()
        val banner = d.hand(d.a, "アララギの旗印")
        d.deck(d.a, "岩石の門番")
        assertTrue(d.engine.setSpellTrap(banner, d.a))
        assertTrue("spells can be activated the turn they are set", d.engine.isActivatable(banner, d.a))
    }
}
