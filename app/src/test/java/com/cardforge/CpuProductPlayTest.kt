package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 製品の CPU（[CpuProduct.compose]）の打ち方の局面（p2 の2つの独立の確かめが見つけたもの）。いまの CPU（[CpuTuning.NEUTRAL]）が
 * まともに打つ盤面で、製品の決まりがそれを崩さないことを確かめる。
 *
 * - デッキの残りの差（[CpuFocus.deckRace]）：デッキのカードを動かさない手（表示形式の変更・召喚・攻撃）の判断を変えない。攻撃で
 *   決まる盤面では、サーチ・ドローを断らない。固まった盤面（どちらも打点が無い）では、働く。
 * - 対戦の中の覚え（[CpuProduct.MEMORY]）：効果が2つあるカードの得な効果・勝ちに届く最後の1体・永続効果で強くなった相手への除去・
 *   カウンターの数だけのダメージを、いまの CPU と同じターンに打つ。
 *
 * 席 0 が人、席 1 が CPU。人のターンは何もせずに終える。
 */
class CpuProductPlayTest {
    private val lib = DefaultData.seed()
    private var n = 0
    private fun id(tag: String) = "p2-$tag-${n++}"

    private val today = CpuTuning.NEUTRAL
    private val product = CpuProduct.compose(CpuTuning.NEUTRAL)
    /** デッキの残りの差だけ（覚えは無し）。 */
    private val raceOnly = CpuTuning(focus = product.focus)

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    private fun pos(cpuDeck: Int, youDeck: Int, turn: Int = 40, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val p = Pos(state, GameEngine(state, CpuSeats(state), kotlin.random.Random(1)))
        repeat(youDeck) { p.you.deck += vanilla("山札0-$it", 2500, 2000, p.you, 8) }
        repeat(cpuDeck) { p.cpu.deck += vanilla("山札1-$it", 2500, 2000, p.cpu, 8) }
        p.block()
        return p
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4, effect: EffectText? = null) =
        CardInstance(id("m"), CardDef(id = id("def"), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def, effect = effect))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg clauses: EffectClause) =
        CardInstance(id("s"), CardDef(id = id("def"), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = clauses.toList())))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg actions: Action) = spell(name, owner, EffectClause(actions = actions.toList()))

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = 2
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = 2
        return m
    }

    /** CPU がこのターンにした、画面に出る手（召喚・セット・表示の変更・発動・攻撃）。 */
    private fun Pos.actions(from: Long): List<String> =
        state.logEntries.filter { it.seq > from && it.actor == 1 && it.kind in setOf(LogKind.SUMMON, LogKind.SET, LogKind.POSITION, LogKind.ACTIVATE, LogKind.ATTACK) }.map { it.text }

    /** [tuning] の CPU に1ターン打たせて、した手を返す。 */
    private fun firstTurn(tuning: CpuTuning, p: Pos): List<String> {
        val seq = p.state.logEntries.lastOrNull()?.seq ?: -1L
        runBlocking { AiController(p.engine, 1, tuning = tuning).playTurn() }
        return p.actions(seq)
    }

    private fun Pos.activated(name: String): Boolean = state.logEntries.any { it.actor == 1 && it.kind == LogKind.ACTIVATE && it.text.contains("「$name」") }
    private fun Pos.activations(name: String): Int = state.logEntries.count { it.actor == 1 && it.kind == LogKind.ACTIVATE && it.text.contains("「$name」") }

    /** 相手の攻撃力 [foeAtk] の前の、自分のモンスター（攻撃力・守備力・表示）。 */
    private fun board(foeAtk: Int, vararg mine: Triple<Int, Int, Position>): Pos.() -> Unit = {
        field(you, vanilla("攻め手", foeAtk, 1000, you))
        mine.forEachIndexed { i, (a, d, at) -> field(cpu, vanilla("兵$i", a, d, cpu), at) }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // デッキの残りの差：デッキを動かさない手の判断を変えない
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `behind in the deck race the cpu keeps its walls in defence`() {
        val d = Position.DEFENSE
        val a = Position.ATTACK
        for ((cd, yd) in listOf(8 to 12, 6 to 12, 4 to 9, 2 to 6, 1 to 6)) for ((name, setup) in listOf(
            "two 0/2000 walls" to board(1800, Triple(0, 2000, d), Triple(0, 2000, d)),
            "two 1000/2000 walls" to board(1800, Triple(1000, 2000, d), Triple(1000, 2000, d)),
            "a 1400/2000 in attack beside a wall" to board(1800, Triple(1400, 2000, a), Triple(0, 2000, d))
        )) {
            val before = firstTurn(today, pos(cd, yd, block = setup))
            val p = pos(cd, yd, block = setup)
            assertEquals("$name, decks $cd/$yd", before, firstTurn(product, p))
            assertTrue("$name, decks $cd/$yd: a wall was left in attack", p.cpu.monsters.all { it.position == d })
        }
    }

    @Test
    fun `ahead in the deck race the cpu takes the free kill and the win on the board`() {
        // 自分の 2000/2100（守備表示）で、相手の 1700/1000 を倒せる。
        for ((cd, yd) in listOf(10 to 4, 6 to 1)) {
            val p = pos(cd, yd, block = board(1700, Triple(2000, 2100, Position.DEFENSE), Triple(0, 2000, Position.DEFENSE)))
            firstTurn(product, p)
            assertTrue("decks $cd/$yd: the free kill was declined", p.you.monsters.isEmpty())
        }
        // 相手の場は空：守備表示の 1200/1600 を攻撃表示にして、2ターンで 2400 を削る。
        for ((cd, yd) in listOf(8 to 6, 6 to 4, 5 to 2, 9 to 8)) {
            val p = pos(cd, yd) { you.life = 2400; field(cpu, vanilla("兵", 1200, 1600, cpu), Position.DEFENSE) }
            val ai = AiController(p.engine, 1, tuning = product)
            runBlocking { ai.playTurn(); p.engine.endTurnImmediately(); ai.playTurn() }
            assertEquals("decks $cd/$yd: winner after two turns", 1, p.state.winnerIndex)
        }
        // このターンに勝てる（種 98455063 の盤面）：守備表示の2体を起こして 2100。
        val p = pos(2, 2) {
            cpu.life = 6000; you.life = 2000
            field(cpu, vanilla("兵0", 1100, 2300, cpu), Position.DEFENSE)
            field(cpu, vanilla("兵1", 1000, 2300, cpu), Position.DEFENSE)
            you.hand += vanilla("手札", 1000, 400, you)
        }
        firstTurn(product, p)
        assertEquals(1, p.state.winnerIndex)
    }

    @Test
    fun `with the attack reading the deck race never sends a weak monster into a stronger one`() {
        fun battle(t: CpuTuning) = t.copy(depth = CpuDepth.BATTLE)
        for ((cd, yd) in listOf(4 to 9, 2 to 6, 1 to 6, 10 to 4, 6 to 1)) for ((name, setup) in listOf(
            "1400/2000 in attack beside a wall, 1800 attacker" to board(1800, Triple(1400, 2000, Position.ATTACK), Triple(0, 2000, Position.DEFENSE)),
            "2000/2100 in defence beside a wall, 1700 attacker" to board(1700, Triple(2000, 2100, Position.DEFENSE), Triple(0, 2000, Position.DEFENSE))
        )) {
            assertEquals("$name, decks $cd/$yd", firstTurn(battle(today), pos(cd, yd, block = setup)),
                firstTurn(CpuProduct.compose(battle(today)), pos(cd, yd, block = setup)))
        }
    }

    /** 効果の無いモンスターだけのでたらめな盤面（デッキは 1〜14 枚）。どの手もデッキを動かさない。 */
    private fun randomBoard(seed: Long): Pos {
        val r = kotlin.random.Random(seed)
        n = 0
        return pos(0, 0, turn = 10) {
            fun card(o: PlayerState) = vanilla("兵$n", r.nextInt(0, 25) * 100, r.nextInt(0, 25) * 100, o)
            for (p in listOf(cpu, you)) {
                p.life = r.nextInt(2, 17) * 500
                repeat(r.nextInt(0, 4)) { field(p, card(p), listOf(Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)[r.nextInt(3)]) }
                repeat(r.nextInt(0, 4)) { p.hand += card(p) }
            }
            val near = r.nextInt(1, 10)
            val far = near + r.nextInt(0, 6)
            val (cd, yd) = if (r.nextBoolean()) near to far else far to near
            repeat(cd) { cpu.deck += card(cpu) }
            repeat(yd) { you.deck += card(you) }
        }
    }

    @Test
    fun `on boards where no move touches a deck the deck race changes no turn`() {
        for (depth in listOf(CpuDepth.OFF, CpuDepth.BATTLE)) for (seed in 97_100_001L until 97_100_001L + 600) {
            assertEquals("seed $seed", firstTurn(today.copy(depth = depth), randomBoard(seed)), firstTurn(raceOnly.copy(depth = depth), randomBoard(seed)))
        }
    }

    /**
     * でたらめな盤面を数多く打って、いまの CPU がこのターンに取る勝ちを、覚え・差の項・製品がいくつ逃すかを数える（ふだんの組では
     * 動かない：P2_SCAN=<始めの種>:<数>。結果は P2_OUT に）。
     */
    @Test
    fun `scan random boards for wins this turn that today's cpu takes`() {
        val spec = System.getenv("P2_SCAN")
        org.junit.Assume.assumeTrue("P2_SCAN not set", spec != null)
        val (from, count) = spec!!.split(":").map { it.toLong() }
        val cpus = listOf("memory" to CpuTuning(memory = CpuProduct.MEMORY), "race" to raceOnly, "product" to product)
        val missed = LongArray(cpus.size); val gained = LongArray(cpus.size); val differs = LongArray(cpus.size)
        var wins = 0
        val lines = ArrayList<String>()
        for (seed in from until from + count) {
            val a = randomBoard(seed)
            val plain = firstTurn(today, a)
            val won = a.state.winnerIndex == 1
            if (won) wins++
            for ((i, c) in cpus.withIndex()) {
                val b = randomBoard(seed)
                val done = firstTurn(c.second, b)
                val wonToo = b.state.winnerIndex == 1
                if (done != plain) differs[i]++
                if (won && !wonToo) { missed[i]++; lines += "MISS ${c.first} $seed\t${plain.joinToString(" / ")}\t${done.joinToString(" / ")}" }
                if (!won && wonToo) gained[i]++
            }
        }
        lines += "boards=$count wins=$wins " + cpus.indices.joinToString(" ") { "${cpus[it].first}: missed=${missed[it]} gained=${gained[it]} differs=${differs[it]}" }
        println(lines.joinToString("\n"))
        System.getenv("P2_OUT")?.let { java.io.File(it).writeText(lines.joinToString("\n") + "\n") }
    }

    private val searches = listOf<Pair<String, Action>>(
        "知らせ" to ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)),
        "手引き" to DrawAction(PlayerRef.SELF, 1)
    )

    @Test
    fun `on a board that attacks will decide the cpu does not refuse a search or a draw`() {
        for ((name, action) in searches) for ((cd, yd) in listOf(10 to 17, 9 to 15, 9 to 9, 8 to 12, 7 to 7, 5 to 5)) {
            for (t in listOf(today, product)) {
                val p = pos(cd, yd) {
                    field(cpu, vanilla("剣士", 1800, 1000, cpu))
                    field(you, vanilla("斧使い", 1500, 1000, you))
                    cpu.hand += spell(name, cpu, action)
                }
                firstTurn(t, p)
                assertTrue("$name, decks $cd/$yd, ${if (t === today) "today" else "product"}: the card was kept", p.activated(name))
            }
        }
    }

    @Test
    fun `on a locked board the deck race still stops the cpu from drawing itself out and plays the mill spell`() {
        // お互いに倒せない壁だけ。どちらも打点が無い（相手が出しそうな攻撃力 1500 にも倒されない）。
        val locked: Pos.() -> Unit = {
            field(cpu, vanilla("城壁", 0, 2500, cpu), Position.DEFENSE)
            field(you, vanilla("岩壁", 0, 2500, you), Position.DEFENSE)
        }
        val draw = pos(5, 5) { locked(); cpu.hand += spell("強欲の札", cpu, DrawAction(PlayerRef.SELF, 2)) }
        firstTurn(product, draw)
        assertTrue("the cpu drew two cards in a lost deck race", !draw.activated("強欲の札"))
        val mill = pos(6, 6) { locked(); cpu.hand += spell("削りの風", cpu, MillAction(PlayerRef.OPPONENT, 3)) }
        firstTurn(product, mill)
        assertTrue("the cpu kept its mill spell", mill.activated("削りの風"))
        // 対照：いまの CPU は、引いて、削らない。
        val drawToday = pos(5, 5) { locked(); cpu.hand += spell("強欲の札", cpu, DrawAction(PlayerRef.SELF, 2)) }
        firstTurn(today, drawToday)
        assertTrue(drawToday.activated("強欲の札"))
        val millToday = pos(6, 6) { locked(); cpu.hand += spell("削りの風", cpu, MillAction(PlayerRef.OPPONENT, 3)) }
        firstTurn(today, millToday)
        assertTrue(!millToday.activated("削りの風"))
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 対戦の中の覚え
    // -----------------------------------------------------------------------------------------------------------------

    /** CPU に [turns] ターン打たせ、[name] の発動の数をターンごとに返す。[lateAt] ターン目の前に [late] を1度。 */
    private fun uses(tuning: CpuTuning, p: Pos, name: String, turns: Int, lateAt: Int = -1, late: Pos.() -> Unit = {}): List<Int> {
        val ai = AiController(p.engine, 1, tuning = tuning)
        return (0 until turns).map { t ->
            if (t == lateAt) p.late()
            val before = p.activations(name)
            runBlocking { ai.playTurn() }
            check(!p.state.finished) { "the duel ended on turn $t" }
            runBlocking { p.engine.endTurnImmediately() }
            p.activations(name) - before
        }
    }

    private fun ignition(vararg actions: Action, at: List<ActivationLocation> = emptyList()) =
        EffectClause(timing = EffectTiming.IGNITION, locations = at, actions = actions.toList(), oncePerTurn = true)

    /** ① 3000 回復（自分のライフは上限なので、試しても上がらない。効果の文の値は②より大きい）、② 相手に 300 ダメージ（得）。 */
    @Test
    fun `an effect that helps every time is not forgotten because the card's other effect never does`() {
        fun play(t: CpuTuning) = uses(t, pos(40, 40, turn = 4) {
            cpu.life = 16000
            field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE)
            field(cpu, vanilla("二刀の術士", 0, 2000, cpu, effect = EffectText(clauses = listOf(
                ignition(RecoverAction(PlayerRef.SELF, 3000)), ignition(DamageAction(PlayerRef.OPPONENT, 300))))), Position.DEFENSE)
        }, "二刀の術士", 14)
        assertEquals(List(14) { 1 }, play(today))
        assertEquals(play(today), play(product))
    }

    /** 2つの効果のどちらも役に立たないカードは、忘れる（選べる効果が2つあるだけで、いつまでも試し続けない）。 */
    @Test
    fun `a card whose effects never help is forgotten even when it has two of them`() {
        fun skipped(t: CpuTuning): Long {
            val p = pos(40, 40, turn = 4) {
                cpu.life = 16000
                field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE)
                field(cpu, vanilla("二刀の術士", 0, 2000, cpu, effect = EffectText(clauses = listOf(
                    ignition(RecoverAction(PlayerRef.SELF, 3000)), ignition(RecoverAction(PlayerRef.SELF, 2000))))), Position.DEFENSE)
            }
            val ai = AiController(p.engine, 1, tuning = t)
            repeat(10) { runBlocking { ai.playTurn(); p.engine.endTurnImmediately() } }
            assertEquals(0, p.activations("二刀の術士"))
            return ai.memorySkipped
        }
        assertTrue(skipped(product) >= 6)
        assertEquals(0L, skipped(today))
    }

    /** 手札で発動する効果（役に立たない）を何度試しても、あとで場に出た同じカードの、場で発動する効果（得）は遅れない。 */
    @Test
    fun `a card's hand effect that never helps does not hide its field effect`() {
        fun play(t: CpuTuning): List<Int> {
            val text = EffectText(clauses = listOf(
                ignition(RecoverAction(PlayerRef.SELF, 3000), at = listOf(ActivationLocation.HAND)),
                ignition(DamageAction(PlayerRef.OPPONENT, 300), at = listOf(ActivationLocation.FIELD))))
            val p = pos(40, 40, turn = 4) {
                cpu.life = 16000
                field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE)
                field(cpu, vanilla("盾", 0, 2000, cpu), Position.DEFENSE)
                cpu.hand += vanilla("手と場の術士", 0, 2000, cpu, level = 8, effect = text)
            }
            val def = p.cpu.hand.first().card
            return uses(t, p, "手と場の術士", 10, lateAt = 5) { field(cpu, CardInstance(id("m"), def).also { it.ownerIndex = 1 }, Position.DEFENSE) }
        }
        assertEquals(play(today), play(product))
    }

    /**
     * 1枚のカードの、同じ領域で打てる2つの効果が、別々のときに打てる：① 回復（役に立たない。いつでも）、② 相手の墓地に3枚以上あれば
     * 1000 ダメージ。① だけを試して忘れたあと、② が打てるようになったターンに打つ（数の守りが、② の【条件】の枚数を見ている）。
     */
    @Test
    fun `an effect whose condition is met later is not hidden by the card's other effect`() {
        val met = listOf<Condition>(ZoneCountCondition(PlayerRef.OPPONENT, ZoneType.GRAVEYARD, Cmp.GE, 3))
        fun play(t: CpuTuning) = uses(t, pos(40, 40, turn = 4) {
            cpu.life = 16000
            field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE)
            field(cpu, vanilla("二刀の術士", 0, 2000, cpu, effect = EffectText(clauses = listOf(
                ignition(RecoverAction(PlayerRef.SELF, 3000)), ignition(DamageAction(PlayerRef.OPPONENT, 1000)).copy(conditions = met)))), Position.DEFENSE)
        }, "二刀の術士", 7, lateAt = 5) { repeat(3) { you.graveyard += vanilla("倒れた兵$it", 100, 100, you) } }
        assertEquals(listOf(0, 0, 0, 0, 0, 1, 1), play(today))
        assertEquals(play(today), play(product))
    }

    /** このターンに、最後の1体を攻撃表示にすれば届く盤面（種 98466405・98466684・98469115・98469163）。 */
    @Test
    fun `the last flip that makes the attack lethal is not skipped`() {
        class Case(
            val seed: Long, val myLife: Int, val mine: List<Pair<Int, Int>>, val hand: List<Pair<Int, Int>>, val decks: Pair<Int, Int>,
            val life: Int, val foes: List<Triple<Int, Int, Position>> = emptyList(), val foeHand: Int = 0
        )
        val cases = listOf(
            Case(98466405, 6500, listOf(600 to 1500, 2000 to 700, 2300 to 2300), listOf(500 to 1200, 2100 to 2000), 7 to 9, 4500,
                listOf(Triple(400, 400, Position.FACE_DOWN_DEFENSE), Triple(0, 1400, Position.ATTACK))),
            Case(98466684, 4000, listOf(300 to 1300, 1800 to 1900, 1700 to 1500), listOf(1000 to 1600, 1700 to 1500), 2 to 2, 5500, foeHand = 1),
            Case(98469115, 4000, listOf(1000 to 800, 1200 to 1000, 500 to 1900), listOf(2300 to 1600), 8 to 12, 5000, foeHand = 2),
            Case(98469163, 4000, listOf(1100 to 2200, 2400 to 1700, 700 to 1900), listOf(1500 to 1900), 3 to 1, 5500)
        )
        for (c in cases) for (t in listOf(today, product)) {
            val p = pos(c.decks.first, c.decks.second, turn = 10) {
                cpu.life = c.myLife; you.life = c.life
                repeat(c.foeHand) { you.hand += vanilla("相手の手札$it", 100, 200, you) }
                c.mine.forEachIndexed { i, (a, d) -> field(cpu, vanilla("兵$i", a, d, cpu), Position.DEFENSE) }
                c.hand.forEachIndexed { i, (a, d) -> cpu.hand += vanilla("手札$i", a, d, cpu) }
                c.foes.forEachIndexed { i, (a, d, at) -> field(you, vanilla("敵$i", a, d, you), at) }
            }
            firstTurn(t, p)
            assertEquals("seed ${c.seed}, ${if (t === today) "today" else "product"}: opponent life ${p.you.life}", 1, p.state.winnerIndex)
        }
    }

    /** 除去を忘れたあと、相手の攻撃力 0 の小兵が、永続魔法で 3000 になる。 */
    @Test
    fun `a monster made strong by a continuous effect reopens a forgotten removal`() {
        fun play(t: CpuTuning) = uses(t, pos(40, 40, turn = 4) {
            field(you, vanilla("小兵", 0, 100, you), Position.DEFENSE)
            cpu.hand += spell("落雷", cpu, DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
        }, "落雷", 6, lateAt = 4) {
            engine.applyPosition(you.monsters.first(), Position.ATTACK)
            you.spellTrapZones[0] = spell("王の旗", you, EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
                ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 3000))))
        }
        assertEquals(listOf(0, 0, 0, 0, 1, 0), play(today))
        assertEquals(play(today), play(product))
    }

    /** カウンター1つにつき 300 ダメージ（数・【条件】のどちらも）。カウンターが 0 のうちに忘れたあと、10 個になる。 */
    @Test
    fun `growing counters reopen a forgotten move`() {
        val field = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
        val perCounter = EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, amountValue = CounterValue(scope = field, counterId = null, multiplier = 300))))
        val branch = EffectClause(branches = listOf(EffectBranch(conditions = listOf(CounterCondition(scope = field, counterId = "p2", cmp = Cmp.GE, value = 10)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 3000)))))
        for ((name, clause) in listOf("積もる力" to perCounter, "満ちる力" to branch)) {
            fun play(t: CpuTuning) = uses(t, pos(40, 40, turn = 4) {
                field(you, vanilla("壁", 0, 3000, you), Position.DEFENSE)
                field(cpu, vanilla("器", 0, 3000, cpu), Position.DEFENSE)
                cpu.hand += spell(name, cpu, clause)
            }, name, 6, lateAt = 4) { cpu.monsters.first().counters["p2"] = 10 }
            assertEquals(name, listOf(0, 0, 0, 0, 1, 0), play(today))
            assertEquals(name, play(today), play(product))
        }
    }
}
