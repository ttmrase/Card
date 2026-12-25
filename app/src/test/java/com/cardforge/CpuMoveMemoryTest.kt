package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 対戦の中の覚え（CpuMoveMemory.kt：この対戦で何度試しても点数の上がらなかった手を、また試さない）。
 *
 * - 覚えの無い CPU・回数の届かない覚えは、いまの CPU とまったく同じに打つ。覚えは CPU（1つの対戦）ごと。
 * - 決まりの穴を探す局面（f1）：早いうちは何度試しても損だが、あとで勝負を決める手。同じ CPU（同じ覚え）に何ターンか打たせて
 *   から、その手が決め手になる盤面にする。いまの CPU はどの局面でも決め手を打つ。c1 で測った決まり（3回、守りなし）が決め手を
 *   忘れるか、守りを入れた決まりが拾うかを、局面ごとに確かめる。
 *
 * 席 0 が人、席 1 が CPU。人のターンは何もせずに終える（[GameEngine.endTurnImmediately]）。山札は出せない上級モンスター。
 */
class CpuMoveMemoryTest {
    private val lib = DefaultData.seed()
    private var n = 0
    private fun id(tag: String) = "f1-$tag-${n++}"

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    private fun cpuTurn(turn: Int = 4, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(20) { p.deck += vanilla("山札${p.index}-$it", 2500, 2000, p, level = 7) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4) =
        CardInstance(id("m"), CardDef(id = id("def"), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, text: EffectText) =
        CardInstance(id("s"), CardDef(id = id("def"), name = name, kind = CardKind.SPELL, effect = text)).also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.activations(name: String) =
        state.logEntries.count { it.actor == 1 && it.kind == LogKind.ACTIVATE && it.text.contains("「$name」") && it.text.contains("を発動。") }

    /** 局面の結果：あとのターンで決め手（[card]）を打ったか、勝ったか、早いうちに何回試したか（覚えの鍵の数）。 */
    private class Outcome(val used: Boolean, val won: Boolean, val skipped: Long, val earlyUses: Int) {
        override fun toString() = "used=$used won=$won skipped=$skipped earlyUses=$earlyUses"
    }

    /**
     * [early] の盤面で CPU に [turns] ターン打たせ（人のターンは何もしない）、[late] で盤面を替えてから、もう1ターン打たせる。
     * 同じ CPU（同じ覚え）。
     */
    private fun scenario(memory: CpuMemoryRule?, card: String, turns: Int = 4, early: Pos.() -> Unit, late: Pos.() -> Unit): Outcome {
        val p = cpuTurn(block = early)
        val ai = AiController(p.engine, 1, tuning = CpuTuning(memory = memory))
        repeat(turns) {
            runBlocking { ai.playTurn() }
            check(!p.state.finished) { "early turns must not end the duel\n" + p.state.log.takeLast(20).joinToString("\n") }
            runBlocking { p.engine.endTurnImmediately() }
        }
        val earlyUses = p.activations(card)
        p.late()
        runBlocking { ai.playTurn() }
        return Outcome(p.activations(card) > earlyUses, p.state.finished && p.state.winnerIndex == 1, ai.memorySkipped, earlyUses)
    }

    private val guarded = CpuMemoryRule(tries = 3, finisher = true, ownMonsters = true, lowLife = true, threat = true)
    private val turning = guarded.copy(turningLife = 2000)

    // -----------------------------------------------------------------------------------------------------------------
    // いまの CPU と同じに打つこと
    // -----------------------------------------------------------------------------------------------------------------

    private val starter = LearnLibraries.byName("starter")

    private fun seat(tuning: CpuTuning, made: MutableList<AiController>? = null) = SeatFactory { engine, state, seat, _ ->
        val c = AiController(engine, seat, tuning = tuning).also { made?.add(it) }
        SelfPlaySeat(c, AiInteraction(state, seat, tuning))
    }

    private fun digests(seat: SeatFactory, games: Int = 4): List<Long> =
        (0 until games).map { g -> CpuSelfPlay.play(DeepGoldenDigest.duel(starter, 6_900_001L + g, g), seat, seat).digest }

    @Test
    fun `a memory that never reaches its count plays today's games, and each duel starts with an empty memory`() {
        assertEquals(digests(CpuSelfPlay.PLAIN), digests(seat(CpuTuning(memory = CpuMemoryRule(tries = 1_000_000)))))
        val one = CpuTuning(memory = CpuMemoryRule(tries = 1))
        val made = ArrayList<AiController>()
        val first = digests(seat(one, made), 3)
        assertTrue(made.sumOf { it.memorySkipped } > 0)
        val plainMade = ArrayList<AiController>()
        digests(seat(CpuTuning.NEUTRAL, plainMade), 3)
        assertTrue(made.sumOf { c -> c.work.perDecision.sumOf { it.sims } } < plainMade.sumOf { c -> c.work.perDecision.sumOf { it.sims } })
        // 覚えは CPU（1つの対戦）ごと：同じ対戦をもう1度打てば、同じ対戦になる。
        assertEquals(first, digests(seat(one), 3))
    }

    @Test
    fun `the shadow check reads what the full search would choose and changes no game`() {
        val rule = CpuTuning(memory = CpuMemoryRule.MEASURED)
        val plain = digests(seat(rule), 3)
        var records = 0
        val shadowed = SeatFactory { engine, state, seat, _ ->
            val c = AiController(engine, seat, tuning = rule).also { it.shadow = { records++ } }
            SelfPlaySeat(c, AiInteraction(state, seat, rule))
        }
        assertEquals(plain, digests(shadowed, 3))
        assertTrue(records > 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 決まりの穴を探す局面
    // -----------------------------------------------------------------------------------------------------------------

    /** 300 の効果ダメージ。相手のライフ 8000 のうちは打つと損（手札1枚の値より小さい）、相手のライフが 300 になればとどめ。 */
    private fun burn(memory: CpuMemoryRule?) = scenario(memory, "とどめの火花",
        early = {
            you.life = 8000
            field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE, on = 1)
            cpu.hand += spell("とどめの火花", cpu, EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 300))))))
        },
        late = { you.life = 300 })

    /** 自分のモンスター全部の攻撃力 +1500。自分のモンスターがいないうちは何も起きず、1000 のモンスターが出れば 2500 の直接攻撃で勝つ。 */
    private fun buff(memory: CpuMemoryRule?) = scenario(memory, "総攻撃の号令",
        early = {
            you.life = 8000
            cpu.hand += spell("総攻撃の号令", cpu, EffectText(clauses = listOf(EffectClause(actions = listOf(
                ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 1500)
            )))))
        },
        late = {
            you.life = 2500
            field(cpu, vanilla("剣士", 1000, 1000, cpu), on = 1)
        })

    /**
     * 相手のモンスター1体を破壊。早いうちの相手は守備 100 の小兵だけ（壊しても手札1枚の値より小さい）、あとで攻撃力 3000 が出て、
     * CPU のライフ [lateLife] を次のターンに削りにくる。
     */
    private fun removal(memory: CpuMemoryRule?, lateLife: Int) = scenario(memory, "落雷",
        early = {
            you.life = 8000
            field(you, vanilla("小兵", 0, 100, you), Position.DEFENSE, on = 1)
            cpu.hand += spell("落雷", cpu, EffectText(clauses = listOf(EffectClause(actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1))
            )))))
        },
        late = {
            cpu.life = lateLife
            field(you, vanilla("暴れ竜", 3000, 2500, you), on = 1)
        })

    /**
     * 自分の墓地のモンスター1体につき 200 の効果ダメージ（スターターの「累なる怨嗟」と同じ作り）。早いうちは墓地が空で 0 ダメージ
     * （打つと損）、あとで墓地に 8 体（1600）、相手のライフ 1500 ならとどめ。試したときのダメージ（0）では、とどめの守りは働かない。
     */
    private fun growingBurn(memory: CpuMemoryRule?) = scenario(memory, "積もる怨念",
        early = {
            you.life = 8000
            field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE, on = 1)
            cpu.hand += spell("積もる怨念", cpu, EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(
                who = PlayerRef.OPPONENT,
                amountValue = CountValue(scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD,
                    filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = 200)
            ))))))
        },
        late = {
            you.life = 1500
            repeat(8) { cpu.graveyard += vanilla("倒れた兵$it", 100, 100, cpu) }
        })

    /** 自分のライフが 2000 以下のときだけ発動できる 2000 ダメージ。条件を満たすまでは候補にならない（試さない）。 */
    private fun lateCondition(memory: CpuMemoryRule?) = scenario(memory, "逆転の一撃",
        early = {
            you.life = 2000
            cpu.life = 8000
            field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE, on = 1)
            cpu.hand += spell("逆転の一撃", cpu, EffectText(
                conditions = listOf(LifeCondition(PlayerRef.SELF, Cmp.LE, 2000)),
                clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 2000))))
            ))
        },
        late = { cpu.life = 1500 })

    /** 局面と、その決め手。 */
    private val cases = listOf<Pair<String, (CpuMemoryRule?) -> Outcome>>(
        "burn" to { r -> burn(r) },
        "growing burn" to { r -> growingBurn(r) },
        "buff" to { r -> buff(r) },
        "removal (life 8000)" to { r -> removal(r, 8000) },
        "removal (life 3000)" to { r -> removal(r, 3000) },
        "late condition" to { r -> lateCondition(r) }
    )

    @Test
    fun `the measured rule forgets four late decisive plays that today's cpu makes, and the turning-point and product rules find all six`() {
        val missed = ArrayList<String>()
        for ((name, play) in cases) {
            val today = play(null)
            assertTrue("$name: today's cpu was expected to make the decisive play ($today)", today.used)
            val measured = play(CpuMemoryRule.MEASURED)
            if (!measured.used) missed += name
            for ((label, rule) in listOfNotNull("turning point" to turning, CpuProduct.MEMORY?.let { "product" to it })) {
                val t = play(rule)
                assertTrue("$name: the $label rule missed the decisive play ($t)", t.used)
                assertEquals("$name: $label: same result as today's cpu", today.won, t.won)
            }
        }
        // 早いうちに試せない手（自分のモンスターがいない強化・条件を満たさない発動）は、覚えに入らない（穴にならない）。
        assertEquals(listOf("burn", "growing burn", "removal (life 8000)", "removal (life 3000)"), missed)
    }

    @Test
    fun `each guard covers its own hole`() {
        // とどめの守り：決まったダメージ。脅威の守り：あとで出た強いモンスター。ライフの鍵：自分のライフが少ないときの除去。
        assertTrue(burn(CpuMemoryRule(finisher = true)).won)
        assertTrue(removal(CpuMemoryRule(threat = true), 8000).used)
        assertTrue(removal(CpuMemoryRule(lowLife = true), 3000).used)
        // 試したときのダメージより大きくなるとどめは、とどめの守りでは拾えない（勝負どころの守りが拾う）。
        assertTrue(!growingBurn(guarded).used)
        assertTrue(growingBurn(CpuMemoryRule(turningLife = 2000)).won)
    }
}
