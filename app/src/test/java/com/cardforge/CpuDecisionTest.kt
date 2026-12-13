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
 * CPU の決まりのうち、レビュー b6 の局面（CpuPlayPositionTest）の外にあるもの：「もしも」の盤面が本物の盤面を変えないこと、
 * 写しの中で相手の見えないカードが代わりのカードになること、セットしかできないモンスターの通常召喚（CPU-9）、
 * 1つの答え手を両方の席に渡したときの答え方、1つの判断の手間の上限。
 */
class CpuDecisionTest {
    private val lib = DefaultData.seed()

    private fun board(turn: Int = 4, block: GameState.(PlayerState, PlayerState) -> Unit): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.MAIN1
        state.players.forEach { p -> repeat(6) { p.deck += vanilla("山札${p.index}-$it", 100, 100, p) } }
        state.block(state.players[0], state.players[1])
        return state to GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, effect: EffectText? = null, unique: UniqueScope? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = def,
            effect = effect, uniqueOnField = unique)).also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg actions: Action) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = actions.toList()))))).also { it.ownerIndex = owner.index }

    private fun field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK) {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        m.position = position
        m.faceDown = position == Position.FACE_DOWN_DEFENSE
        m.summonedOnTurn = 1
        if (m.faceDown) m.setOnTurn = 1
    }

    @Test
    fun `a what-if leaves the real board, the log, the signals and the listener untouched`() {
        val (state, _) = board { you, cpu ->
            field(you, vanilla("相手", 1800, 1000, you))
            cpu.hand += spell("火の粉", cpu, DamageAction(PlayerRef.OPPONENT, 500))
            cpu.hand += spell("落雷", cpu, DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
        }
        val heard = ArrayList<String>()
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) { heard += entry.text }
            override fun signalled(signal: BoardSignal) { heard += signal.kind.name }
        }
        val you = state.players[0]
        val cpu = state.players[1]
        val before = listOf(you.life, cpu.life, cpu.hand.toList(), you.monsters, cpu.graveyard.toList(), you.graveyard.toList(),
            state.log.size, state.signals.size, state.eventsThisTurn.size, state.activating.size, state.phase, state.turn)
        val box = CpuSandbox(state, 1)
        for (card in cpu.hand.toList()) {
            val after = box.look({ st -> AiInteraction(st, 1) }, { activateCard(card, state.players[1]) }) {
                state.players[0].life to state.players[0].monsters.size
            }
            assertTrue("the what-if played the card: $after", after != null && (after.first < 8000 || after.second == 0))
        }
        val now = listOf(you.life, cpu.life, cpu.hand.toList(), you.monsters, cpu.graveyard.toList(), you.graveyard.toList(),
            state.log.size, state.signals.size, state.eventsThisTurn.size, state.activating.size, state.phase, state.turn)
        assertEquals(before, now)
        assertTrue("the listener heard the what-if: $heard", heard.isEmpty())
        assertEquals(2L, box.runs)
    }

    @Test
    fun `inside a what-if the cards the cpu may not know are blank stand-ins and its own deck is in card order`() {
        val (state, _) = board { you, cpu ->
            you.hand += vanilla("相手の手札", 3000, 3000, you)
            field(you, vanilla("相手の裏側", 2900, 2900, you), Position.FACE_DOWN_DEFENSE)
            field(you, vanilla("相手の表", 1700, 1000, you))
            cpu.deck.clear()
            cpu.deck += vanilla("z-後", 100, 100, cpu).let { CardInstance(it.uid, it.card.copy(id = "z")).also { c -> c.ownerIndex = 1 } }
            cpu.deck += vanilla("a-先", 100, 100, cpu).let { CardInstance(it.uid, it.card.copy(id = "a")).also { c -> c.ownerIndex = 1 } }
        }
        val seen = CpuSandbox(state, 1).read {
            val you = state.players[0]
            listOf(
                you.hand.map { CpuStandIns.isStandIn(it) },
                you.monsters.map { CpuStandIns.isStandIn(it) to it.card.name },
                you.deck.all { CpuStandIns.isStandIn(it) },
                state.players[1].deck.map { it.card.id }
            )
        }
        assertEquals(listOf(listOf(true), listOf(true to "（見えないモンスター）", false to "相手の表"), true, listOf("a", "z")), seen)
        // 本物はそのまま。
        assertEquals("相手の手札", state.players[0].hand.single().card.name)
        assertEquals(listOf("z", "a"), state.players[1].deck.map { it.card.id })
    }

    /** CPU-9：表では出せない（同じ名前の表のモンスターがいる、1枚しか存在できない）モンスターも、セットはできる。 */
    @Test
    fun `a monster that may only be set is set`() {
        val (state, engine) = board { you, cpu ->
            val unique = CardDef(id = "u", name = "孤高の騎士", kind = CardKind.MONSTER, level = 4, atk = 1600, def = 1600,
                uniqueOnField = UniqueScope.OWN_FIELD)
            field(cpu, CardInstance(newId(), unique).also { it.ownerIndex = 1 })
            cpu.hand += CardInstance(newId(), unique).also { it.ownerIndex = 1 }
            field(you, vanilla("相手の壁", 0, 3000, you), Position.DEFENSE)
        }
        val cpu = state.players[1]
        assertFalse(engine.canNormalSummon(cpu.hand.single(), cpu, false))
        assertTrue(engine.canNormalSummon(cpu.hand.single(), cpu, true))
        runBlocking { AiController(engine, 1).playTurn() }
        assertTrue("hand: ${cpu.hand.map { it.card.name }}\n  ${state.log.takeLast(10)}", cpu.hand.none { it.card.name == "孤高の騎士" })
        assertTrue(cpu.monsters.any { it.faceDown })
    }

    /**
     * 1つの AiInteraction を両方の席に渡したテスト（TurnEndedMidwayTest など）では、ほかの席の問い合わせには、その席の目で
     * 答える。席 0 の「自分のモンスターを1体破壊できる」誘発は、席 0 にとって損なので断る（CPU の席の得で答えない）。
     */
    @Test
    fun `an answer for another seat is given from that seat's view`() = runBlocking {
        val (state, _) = board { you, cpu ->
            field(you, vanilla("相手のエース", 2400, 1000, you))
            field(cpu, vanilla("CPU のエース", 2400, 1000, cpu))
        }
        val ai = AiInteraction(state, 1)
        val curse = vanilla("呪い", 1000, 1000, state.players[0], effect = EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.OPTIONAL,
            conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
            actions = listOf(DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1, excludeSelf = true)))))))
        val info = PromptInfo(PromptPurpose.OPTIONAL_TRIGGER, curse)
        assertFalse("seat 0 destroys its own ace", ai.confirm(0, "「呪い」の①を発動しますか？", info))
        // 同じ効果が CPU のモンスターを壊すなら、CPU の席から見ても損。
        assertFalse(ai.confirm(1, "「呪い」の①を発動しますか？", info))
    }

    /** 重さの上限：手札7枚・場5体の盤面でも、メインフェイズの1つの判断で試すのは上限まで。 */
    @Test
    fun `a main-phase decision tries at most the what-if budget`() {
        val (state, engine) = board { you, cpu ->
            repeat(3) { field(you, vanilla("相手$it", 1200 + it * 300, 1000, you)) }
            repeat(4) { field(cpu, vanilla("自分$it", 1000 + it * 200, 1500, cpu), if (it % 2 == 0) Position.DEFENSE else Position.ATTACK) }
            repeat(3) { cpu.hand += spell("火の粉$it", cpu, DamageAction(PlayerRef.OPPONENT, 300)) }
            repeat(2) { cpu.hand += spell("強化$it", cpu, ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 500)) }
            repeat(2) { cpu.hand += vanilla("増援$it", 1600 + it * 100, 1200, cpu) }
        }
        val ai = AiController(engine, 1)
        runBlocking { ai.playTurn() }
        val decisions = ai.work.perDecision.toList()
        assertTrue(decisions.isNotEmpty())
        assertTrue("what-ifs per decision: ${decisions.map { it.sims }}", decisions.all { it.sims <= MAX_SIMS_PER_DECISION + 1 })
        assertTrue("queries per decision: ${decisions.map { it.queries }}", decisions.all { it.queries <= MAX_QUERIES_PER_DECISION })
        assertEquals("every move was decided by trying it", true, decisions.any { it.sims >= 5 })
    }
}
