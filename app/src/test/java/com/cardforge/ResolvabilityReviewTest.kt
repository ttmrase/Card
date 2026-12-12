package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 両方の席を CPU（[AiInteraction]）が答える。 */
class CpuBothSeats(state: GameState) : Interaction {
    private val ais = listOf(AiInteraction(state, 0), AiInteraction(state, 1))
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        ais[playerIndex].chooseCards(playerIndex, prompt, candidates, min, max)
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) =
        ais[playerIndex].chooseCards(playerIndex, prompt, candidates, min, max, info)
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
}

/**
 * 「最後まで処理できるときだけ発動できる」（ヘルプ「効果の文の組み立て」）を、対象の数だけでなく、引く・捨てる・送る枚数、
 * 出す・置く場所の空き、「無効にする」相手の有無でも見る。レビュー b4（r-engine-rules-3）の R3-1。
 *
 * それまでは、モンスターが5体いても儀式（ライフ500を払って何も出さない）、魔法・罠ゾーンが1つしか無くても先読みの書
 * （自分でその1つを埋めて、罠を置けない）、手札が無くても「手札を1枚捨て、1000ダメージ」（捨てずにダメージだけ）、
 * 自分のターンの静寂の結界（何も無効にせず使い切る）が発動でき、CPU はデッキ1枚で知識の巻物を発動して負けていた。
 */
class ResolvabilityReviewTest {
    private val lib = DefaultData.seed()
    private fun mk(name: String, p: PlayerState) =
        CardInstance(newId(), lib.cards.first { it.name == name }).also { it.ownerIndex = p.index }
    private fun monster(name: String) = testCard(name, CardKind.MONSTER)

    @Test
    fun `R3-1 ritual is not offered with no free monster zone`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        repeat(5) { a.monsterZones[it] = mk("岩石の門番", a).also { m -> m.summonedOnTurn = 1 } }
        val ritual = mk("アララギの儀式", a).also { a.hand += it }
        a.deck += mk("アララギの巫女", a)
        assertFalse(engine.isActivatable(ritual, a))
        engine.activateCard(ritual, a)
        assertEquals("nothing paid", 8000, a.life)
        // 1つ空けば発動できる。
        a.monsterZones[4] = null
        assertTrue(engine.isActivatable(ritual, a))
    }

    @Test
    fun `R3-1 foresight is not offered when its own placement takes the last spell zone`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        repeat(4) { setTrap(a, mk("静寂の結界", a), zone = it) }
        val book = mk("先読みの書", a).also { a.hand += it }
        a.deck += mk("崩落の罠", a)
        assertFalse(engine.isActivatable(book, a))
        assertTrue("still in the hand", a.hand.any { it === book })
        a.spellTrapZones[3] = null
        assertTrue(engine.isActivatable(book, a))
        assertTrue(engine.activateCard(book, a))
        assertTrue(a.spellTrapZones.any { it?.card?.name == "崩落の罠" && it.faceDown })
    }

    @Test
    fun `R3-1 a linked discard-then-damage effect needs a card to discard`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = testCard("捨て撃ち", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DiscardAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 1000)),
            linkedSteps = listOf(1)
        ))))
        a.hand += card
        assertFalse("only the spell itself in the hand", engine.isActivatable(card, a))
        a.hand += monster("捨てる札")
        assertTrue(engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals(7000, state.players[1].life)
    }

    @Test
    fun `R3-1 the barrier is not offered or highlighted in its owner's turn but answers the opponent`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val barrier = setTrap(a, mk("静寂の結界", a))
        assertFalse(engine.isActivatable(barrier, a))
        assertFalse(barrier in engine.actionableCards(a))
        // 相手の発動に対しては、応答として出る。
        state.turnPlayerIndex = 1
        state.turn = 3
        val spell = testSpell("ただのドロー", DrawAction(PlayerRef.SELF, 1))
        b.hand += spell
        b.deck += monster("B山札")
        ui.cards = { asked -> if (asked.info.purpose == PromptPurpose.RESPONSE) asked.candidates.filter { it === barrier } else null }
        engine.activateCard(spell, b)
        assertTrue(ui.of(PromptPurpose.RESPONSE).any { asked -> asked.candidates.any { it === barrier } })
        assertTrue(state.log.contains("発動を無効にした。"))
        assertEquals("negated: no draw", 0, b.hand.size)
    }

    @Test
    fun `R3-1 the CPU does not draw past its deck and wins with the attack`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.MAIN1
        val engine = GameEngine(state, CpuBothSeats(state), kotlin.random.Random(1))
        val cpu = state.players[1]
        state.players[0].life = 100
        val scroll = mk("知識の巻物", cpu).also { cpu.hand += it }
        cpu.deck += mk("岩石の門番", cpu)
        repeat(5) { state.players[0].deck += mk("岩石の門番", state.players[0]) }
        cpu.monsterZones[0] = mk("機械騎士ヴェル", cpu).also { it.summonedOnTurn = 2 }
        assertFalse("draws two from a one-card deck", engine.isActivatable(scroll, cpu))
        AiController(engine, 1).playTurn()
        assertEquals("the CPU wins with a direct attack: ${state.outcome?.text}", 1, state.winnerIndex)
    }

    @Test
    fun `R3-1 draws, mills and opponent draws are checked against each deck`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        a.deck += listOf(monster("山札0"), monster("山札1"))
        val drawTwo = testSpell("二枚引き", DrawAction(PlayerRef.SELF, 2)).also { a.hand += it }
        val drawThree = testSpell("三枚引き", DrawAction(PlayerRef.SELF, 3)).also { a.hand += it }
        val millTwo = testSpell("二枚落とし", MillAction(PlayerRef.SELF, 2)).also { a.hand += it }
        val drawThenMill = testSpell("引いて落とす", DrawAction(PlayerRef.SELF, 1), MillAction(PlayerRef.SELF, 2)).also { a.hand += it }
        val theyDraw = testSpell("相手に引かせる", DrawAction(PlayerRef.OPPONENT, 1)).also { a.hand += it }
        assertTrue(engine.isActivatable(drawTwo, a))
        assertFalse(engine.isActivatable(drawThree, a))
        assertTrue(engine.isActivatable(millTwo, a))
        assertFalse("1 + 2 cards from a 2-card deck", engine.isActivatable(drawThenMill, a))
        assertFalse("B's deck is empty", engine.isActivatable(theyDraw, a))
        b.deck += monster("B山札")
        assertTrue(engine.isActivatable(theyDraw, a))
    }

    @Test
    fun `R3-1 an optional draw does not block the activation`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        // 相手に500ダメージを与える。その後、1枚ドローすることができる（デッキは空）。
        val spell = testCard("撃って引く", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500), DrawAction(PlayerRef.SELF, 1)),
            optionalSteps = listOf(1)
        ))))
        a.hand += spell
        ui.yes = { false }
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals(7500, state.players[1].life)
        assertFalse(state.finished)
    }

    @Test
    fun `R3-1 a search before the discard fills the hand for it`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += monster("探す札")
        // デッキからモンスター1体を手札に加え、その後、手札を1枚捨てる（手札はこの魔法だけ）。
        val spell = testSpell("探して捨てる",
            ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1, filters = listOf(KindFilter(CardKind.MONSTER)))),
            DiscardAction(PlayerRef.SELF, 1))
        a.hand += spell
        assertTrue(engine.isActivatable(spell, a))
        assertTrue(engine.activateCard(spell, a))
        assertEquals(1, a.graveyard.count { it.card.name == "探す札" })
    }

    @Test
    fun `R3-1 a tribute cost frees the zone its special summon needs`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        repeat(5) { a.monsterZones[it] = monster("並ぶ者$it").also { m -> m.summonedOnTurn = 1 } }
        a.deck += monster("呼ぶ者")
        // 【コスト】自分のモンスター1体をリリース ⇒ デッキからモンスター1体を特殊召喚する。
        val swap = testSpell("入れ替え", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)),
            costs = listOf(TributeCost(1)))
        a.hand += swap
        assertTrue(engine.isActivatable(swap, a))
        assertTrue(engine.activateCard(swap, a))
        assertTrue(a.monsters.any { it.card.name == "呼ぶ者" })
        // コストで空かないなら、空きが要る。
        val plain = testSpell("呼び出し", SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 1)))
        a.hand += plain
        a.deck += monster("呼ぶ者2")
        assertFalse(engine.isActivatable(plain, a))
    }

    @Test
    fun `R3-1 a token maker needs at least one free zone and still makes as many as fit`() = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val tokenDef = CardDef(id = "tok-test", name = "テストトークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true)
        state.tokenDefs = listOf(tokenDef)
        repeat(5) { a.monsterZones[it] = monster("並ぶ者$it") }
        val maker = testSpell("三体の羊", CreateTokenAction("tok-test", count = 3))
        a.hand += maker
        assertFalse(engine.isActivatable(maker, a))
        a.monsterZones[4] = null
        assertTrue(engine.isActivatable(maker, a))
        assertTrue(engine.activateCard(maker, a))
        assertEquals("one fits", 1, a.monsters.count { it.card.isToken })
    }
}
