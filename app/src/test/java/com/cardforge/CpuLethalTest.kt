package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SeatFactory
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.SelfPlayObserver
import com.cardforge.learn.SelfPlaySeat
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * このターンに勝てるかの確かめ（CpuLethal.kt：通常召喚と表示の変更のあと、攻撃だけで勝てるかを数え切る）。
 *
 * - 召喚してから2回攻撃すれば勝てる盤面で、確かめのある CPU は勝つ。
 * - 1ターンの「もしも」は上限まで。足し算の見込みが届かない盤面では「もしも」を使わない。
 * - 相手の見えないカード（手札・伏せ）を入れ替えても、同じ手を打つ（公平さ）。
 * - 状態を読む回数の上限（[CpuLethalRule.work]）は固く、届いたらいつもの手になる。
 * - 攻撃そのものができないと分かったら、攻撃できると分かるまで確かめない（[CpuLethalRule.lock]）。
 * - 足し算の上限（[CpuLethal.beatableBound]）は、攻撃の決まりで与えられるダメージを下回らない。攻撃の決まりは、全部に尋ねてから
 *   選ぶのと同じ攻撃を選ぶ。
 *
 * 席 0 が人、席 1 が CPU。山札は出せない上級モンスター。
 */
class CpuLethalTest {
    private val lib = DefaultData.seed()
    private var n = 0
    private fun id(tag: String) = "f3-$tag-${n++}"

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    private fun cpuTurn(turn: Int = 6, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(8) { p.deck += vanilla("山札${p.index}-$it", 2500, 2000, p, level = 7) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4) =
        CardInstance(id("m"), CardDef(id = id("def"), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def))
            .also { it.ownerIndex = owner.index }

    private fun trap(name: String, owner: PlayerState, vararg actions: Action) =
        CardInstance(id("t"), CardDef(id = id("def"), name = name, kind = CardKind.TRAP,
            effect = EffectText(clauses = listOf(EffectClause(actions = actions.toList()))))).also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.setCard(owner: PlayerState, c: CardInstance) {
        owner.spellTrapZones[owner.spellTrapZones.indexOfFirst { it == null }] = c
        c.faceDown = true
        c.setOnTurn = 1
    }

    /**
     * 相手のライフ 3600、相手の場にモンスターはなく、伏せカードが2枚。CPU の場に攻撃力 2000、手札に攻撃力 1700 と、守備の高い壁
     * （0/2800）。召喚してから2回の直接攻撃で 3700。[hidden] は、相手の伏せと手札のカード（入れ替えの確かめに使う）。
     */
    private fun twoHits(hidden: List<String> = listOf("a", "b", "c", "d")) = cpuTurn {
        you.life = 3600
        setCard(you, trap("伏せ${hidden[0]}", you, DamageAction(PlayerRef.OPPONENT, 100 * hidden[0].length)))
        setCard(you, trap("伏せ${hidden[1]}", you, DrawAction(PlayerRef.SELF, 1)))
        you.hand += vanilla("手札${hidden[2]}", 1000, 1000, you)
        you.hand += trap("手札${hidden[3]}", you, DrawAction(PlayerRef.SELF, 1))
        field(cpu, vanilla("剣士", 2000, 1000, cpu))
        cpu.hand += vanilla("槍兵", 1700, 600, cpu)
        cpu.hand += vanilla("大盾", 0, 2800, cpu)
    }

    private fun Pos.play(tuning: CpuTuning, decisions: MutableList<String>? = null): AiController {
        val ai = AiController(engine, 1, tuning = tuning)
        if (decisions != null) ai.onDecision = { what, cards -> decisions += what + " " + cards.joinToString(",") { it?.card?.name ?: "direct" } }
        runBlocking { ai.playTurn() }
        return ai
    }

    @Test
    fun `with the check the cpu summons and attacks twice for the win`() {
        val p = twoHits()
        val ai = p.play(CpuTuning(lethal = CpuLethalRule(cap = 4)))
        assertTrue("the lethal check should win this turn: LP=${p.you.life}\n  " + p.state.log.takeLast(20).joinToString("\n  "), p.state.finished && p.state.winnerIndex == 1)
        assertEquals(1L, ai.lethalStats[3])
        assertTrue(ai.lethalStats[2] in 1L..4L)
    }

    /** 対戦で使う CPU（製品の組み立て）は、設定の「CPU の読み」のどちらでも、この盤面をこのターンに勝つ。「もしも」は決まりの上限まで。 */
    @Test
    fun `the product cpu wins the two-hit board this turn, at either reading`() {
        for (depth in listOf(CpuDepth.OFF, CpuDepth.BATTLE)) {
            val p = twoHits()
            val tuning = CpuProduct.compose(CpuTuning(depth = depth))
            val ai = p.play(tuning)
            assertTrue("depth $depth: LP=${p.you.life}\n  " + p.state.log.takeLast(20).joinToString("\n  "), p.state.finished && p.state.winnerIndex == 1)
            assertTrue(ai.lethalStats[2] in 1L..tuning.lethal!!.cap.toLong())
        }
    }

    @Test
    fun `the check uses no what-if when the attack total cannot reach and at most its cap in a turn`() {
        // 届かない：相手のライフ 9000。
        val far = twoHits().also { it.you.life = 9000 }
        val ai = far.play(CpuTuning(lethal = CpuLethalRule(cap = 4)))
        assertEquals(0L, ai.lethalStats[2])
        assertFalse(far.state.finished)
        // 上限1：「何もしない」手順（2000 だけ）は届かないので試さない。最初に試す召喚の手順で勝つ。上限が無い盤面でも1回まで。
        val capped = twoHits()
        val one = capped.play(CpuTuning(lethal = CpuLethalRule(cap = 1)))
        assertTrue(one.lethalStats[2] <= 1L)
    }

    @Test
    fun `the plan does not change when the opponent's hidden cards are exchanged`() {
        val a = ArrayList<String>()
        val b = ArrayList<String>()
        twoHits(listOf("a", "b", "c", "d")).play(CpuTuning(lethal = CpuLethalRule(cap = 4)), a)
        twoHits(listOf("xxxx", "y", "z", "w")).play(CpuTuning(lethal = CpuLethalRule(cap = 4)), b)
        assertEquals(a, b)
        assertTrue(a.isNotEmpty())
    }

    /**
     * 相手に裏側のモンスターが1体いるだけで、足し算の「全部倒してから直接攻撃」の道は無い（攻撃の決まりは裏側を攻撃しない。
     * 裏側が残るので直接攻撃もできない）。f1 の2回目より前は、この道だけで届く手順を「もしも」で試していた（勝てない「もしも」）。
     * 同じ盤面で裏側の代わりに表側守備の壁なら、この道は残る。
     */
    @Test
    fun `a face-down monster closes the clear-the-board path of the bound`() {
        fun board(faceDown: Boolean) = cpuTurn {
            you.life = 2500
            field(you, vanilla("壁", 0, 500, you), if (faceDown) Position.FACE_DOWN_DEFENSE else Position.DEFENSE, on = 1)
            field(cpu, vanilla("剣士", 2000, 1000, cpu))
            field(cpu, vanilla("斧兵", 1800, 1000, cpu))
            field(cpu, vanilla("槍兵", 1500, 1000, cpu))
            // 手札に壁（召喚の手順が1つ増える。メインフェイズの判断が起きるように）。
            cpu.hand += vanilla("大盾", 0, 2800, cpu)
        }
        val down = board(faceDown = true)
        val ai = down.play(CpuTuning(lethal = CpuLethalRule(cap = 4)))
        assertTrue("the check looked at the board: ${ai.lethalStats.toList()}", ai.lethalStats[0] >= 1L)
        assertEquals("no what-if: the only path to 2,500 needs the face-down monster cleared", 0L, ai.lethalStats[2])
        val up = board(faceDown = false)
        val ai2 = up.play(CpuTuning(lethal = CpuLethalRule(cap = 4)))
        assertTrue("a face-up defence wall keeps the path: what-ifs ${ai2.lethalStats[2]}", ai2.lethalStats[2] >= 1L)
        assertTrue("and the check wins through it", up.state.finished && up.state.winnerIndex == 1)
    }

    // ---- 手間の固い上限（o1 の2回目） ------------------------------------------------------------------------------------

    /** 状態を読む回数の上限に届いたら、手順の途中でやめて、確かめの無い CPU と同じ手を打つ。届かなければ、上限の無いときと同じに勝つ。 */
    @Test
    fun `a check that runs out of its work cap leaves the cpu's usual moves`() {
        val usual = ArrayList<String>()
        twoHits().play(CpuTuning(), usual)
        val stopped = ArrayList<String>()
        val p = twoHits()
        val ai = AiController(p.engine, 1, tuning = CpuTuning(lethal = CpuLethalRule(cap = 2, work = 500L)))
        ai.sandbox.countReads = true
        ai.onDecision = { what, cards -> stopped += what + " " + cards.joinToString(",") { it?.card?.name ?: "direct" } }
        runBlocking { ai.playTurn() }
        assertEquals("stopped at the cap: ${ai.lethalStats.toList()}", 1L, ai.lethalStats[6])
        assertEquals("no more than one what-if is started once the cap is spent", 1L, ai.lethalStats[2])
        assertTrue("reads in the check: ${ai.lethalReads}", ai.lethalReads in 1L..500L + SLACK)
        assertEquals(usual, stopped)
        val roomy = twoHits()
        val free = roomy.play(CpuTuning(lethal = CpuLethalRule(cap = 2, work = 800_000L)))
        assertTrue(roomy.state.finished && roomy.state.winnerIndex == 1)
        assertEquals(0L, free.lethalStats[6])
    }

    /** 効果の多いカードの対戦でも、1ターンの確かめの手間は上限を超えない（超えるのは、上限に届いた1回の読みの分だけ）。 */
    @Test
    fun `on effect-heavy pools the check's work cap is hard`() {
        val cap = 20_000L
        val tuning = CpuTuning(lethal = CpuLethalRule(cap = 4, work = cap))
        for ((name, seed) in listOf("removal" to 96_720_001L, "traps" to 96_721_001L)) {
            val lib = FastLibraries.byName(name)
            val perTurn = ArrayList<Long>()
            var stopped = 0L
            var tried = 0L
            for (g in 0 until 8) {
                var c0: AiController? = null
                var before = 0L
                val f0 = SeatFactory { engine, state, seat, _ ->
                    SelfPlaySeat(AiController(engine, seat, tuning = tuning).also { it.sandbox.countReads = true; c0 = it }, AiInteraction(state, seat, tuning))
                }
                val f1 = SeatFactory { engine, state, seat, _ -> SelfPlaySeat(AiController(engine, seat), AiInteraction(state, seat)) }
                val obs = object : SelfPlayObserver {
                    override fun turnEnded(state: GameState, turn: Int, player: Int) {
                        val c = c0 ?: return
                        if (player == 0) perTurn += c.lethalReads - before
                        before = c.lethalReads
                    }
                }
                CpuSelfPlay.play(SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g / 2) % 2], seed + g, g % 2), f0, f1, obs)
                stopped += c0!!.lethalStats[6]
                tried += c0!!.lethalStats[2]
            }
            val max = perTurn.max()
            println("CpuLethalTest: $name ${perTurn.size} own turns, $tried what-ifs, $stopped stopped at the work cap, reads per turn max $max of $cap")
            assertTrue("$name: the cap was reached at least once, so the test means something", stopped > 0)
            assertTrue("$name: check reads per own turn: max $max of $cap", max <= cap + SLACK)
        }
    }

    // ---- 攻撃そのものができないとき（o1 の2回目） ------------------------------------------------------------------------

    /** 手札にある間、相手（CPU）のモンスターは攻撃できない。CPU には見えない。 */
    private fun handLock(owner: PlayerState) = CardInstance(id("lock"), CardDef(id = id("def"), name = "封じの手", kind = CardKind.MONSTER, level = 4, atk = 100, def = 100,
        effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, locations = listOf(ActivationLocation.HAND),
            actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK))))))).also { it.ownerIndex = owner.index }

    /** 相手の番を、何もせずに終える（CPU の次の番が始まる）。 */
    private fun Pos.passTurn() {
        assertEquals(0, state.turnPlayerIndex)
        runBlocking { engine.endTurnImmediately() }
        assertEquals(1, state.turnPlayerIndex)
    }

    /**
     * 相手の手札の見えないカードが攻撃を禁じている盤面：写しの盤面ではそのカードは中身の無いカードなので、確かめは「勝てる」と
     * 間違える。1度攻撃できなかったら、もう確かめない（決まりが無ければ、毎ターン同じ間違いをする）。そのカードが無くなり、本物の
     * バトルフェイズで攻撃を始められたら、また確かめる。
     */
    @Test
    fun `a win that could not be played is not tried again until an attack is possible`() {
        fun board() = twoHits().also { p -> p.you.hand += handLock(p.you) }
        // 決まりが無いとき：次の番も勝てる手順を見つけて、攻撃できない。
        val old = board()
        val oldAi = AiController(old.engine, 1, tuning = CpuTuning(lethal = CpuLethalRule(cap = 2)))
        runBlocking { oldAi.playTurn() }
        old.passTurn()
        runBlocking { oldAi.playTurn() }
        assertEquals("without the rule the same win is found again: ${oldAi.lethalStats.toList()}", 2L, oldAi.lethalStats[3])
        assertEquals(3600, old.you.life)

        val p = board()
        val secret = p.you.hand.last()
        val ai = AiController(p.engine, 1, tuning = CpuTuning(lethal = CpuLethalRule(cap = 2, lock = true)))
        runBlocking { ai.playTurn() }
        assertEquals("one win found, and it could not be played", 1L, ai.lethalStats[3])
        assertEquals(1L, ai.lethalStats[7])
        assertEquals(3600, p.you.life)
        val tried = ai.lethalStats[2]
        // 次の番：確かめない。
        p.passTurn()
        runBlocking { ai.playTurn() }
        assertEquals(tried, ai.lethalStats[2])
        assertTrue("the check was held back", ai.lethalStats[8] > 0L)
        assertEquals(3600, p.you.life)
        // 封じていたカードが手札を離れる。この番はいつもの打ち方で攻撃する（相手のライフは多いので、まだ終わらない）。
        p.you.hand.remove(secret)
        p.you.graveyard += secret
        p.you.life = 20_000
        p.passTurn()
        runBlocking { ai.playTurn() }
        assertTrue("the cpu attacked again: ${p.you.life}", p.you.life < 20_000)
        // 攻撃できると分かったので、次の番はまた確かめて勝つ。
        p.you.life = 3600
        p.passTurn()
        runBlocking { ai.playTurn() }
        assertTrue("checked again: ${ai.lethalStats.toList()}", ai.lethalStats[2] > tried)
        assertTrue(p.state.finished && p.state.winnerIndex == 1)
    }

    /** 見えているカードが攻撃を禁じているなら、写しの盤面で分かる：1つの手順でやめ、次の番も「もしも」を使わない。 */
    @Test
    fun `a visible attack ban is learned from the first what-if`() {
        fun run(lock: Boolean): AiController {
            val p = twoHits()
            val ban = CardInstance(id("ban"), CardDef(id = id("def"), name = "封じの札", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
                    actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK))))))).also { it.ownerIndex = 0 }
            p.you.spellTrapZones[4] = ban
            assertTrue(p.engine.allowed(p.you, RestrictionKind.ATTACK, null) && !p.engine.allowed(p.cpu, RestrictionKind.ATTACK, p.cpu.monsters.first()))
            p.cpu.hand += vanilla("騎兵", 1650, 600, p.cpu)
            val ai = AiController(p.engine, 1, tuning = CpuTuning(lethal = CpuLethalRule(cap = 4, lock = lock)))
            runBlocking { ai.playTurn() }
            p.passTurn()
            runBlocking { ai.playTurn() }
            assertEquals(3600, p.you.life)
            return ai
        }
        val with = run(lock = true)
        assertEquals("one what-if in two turns: ${with.lethalStats.toList()}", 1L, with.lethalStats[2])
        val without = run(lock = false)
        assertTrue("without the rule: ${without.lethalStats.toList()}", without.lethalStats[2] > 1L)
    }

    // ---- 足し算の上限と攻撃の決まり（o1 の2回目） ------------------------------------------------------------------------

    /**
     * 効果の無いモンスターだけの盤面では、攻撃の決まり（残って倒せる相手だけを攻撃し、相手がいなくなれば直接攻撃）で与えられる
     * ダメージの最大（全部の順番を数え切る）は、[CpuLethal.beatableBound] を超えない。[CpuLethal.beatableBound] は
     * [CpuLethal.damageBound] を超えない。
     */
    @Test
    fun `the tighter bound never falls below the damage the strike rule can deal`() {
        fun best(mine: List<Int>, theirs: List<Triple<Boolean, Boolean, Int>>): Long {
            if (mine.isEmpty()) return 0L
            var b = 0L
            for (i in mine.indices) {
                val rest = mine.filterIndexed { k, _ -> k != i }
                if (theirs.isEmpty()) b = maxOf(b, mine[i] + best(rest, theirs))
                else for (j in theirs.indices) {
                    val (down, attack, stat) = theirs[j]
                    if (down || mine[i] <= stat) continue
                    b = maxOf(b, (if (attack) (mine[i] - stat).toLong() else 0L) + best(rest, theirs.filterIndexed { k, _ -> k != j }))
                }
                b = maxOf(b, best(rest, theirs))
            }
            return b
        }
        val r = kotlin.random.Random(96_730_001)
        var tight = 0
        repeat(3_000) { k ->
            val mine = List(r.nextInt(1, 5)) { 100 * r.nextInt(5, 30) }
            val opp = PlayerState(0, "あなた")
            val theirs = List(r.nextInt(0, 5)) { z ->
                val down = r.nextInt(8) == 0
                val attack = !down && r.nextInt(2) == 0
                val m = vanilla("敵$z", 100 * r.nextInt(5, 30), 100 * r.nextInt(5, 30), opp)
                m.faceDown = down
                m.position = if (down) Position.FACE_DOWN_DEFENSE else if (attack) Position.ATTACK else Position.DEFENSE
                opp.monsterZones[z] = m
                Triple(down, attack, if (attack) m.atkValue else m.defValue)
            }
            val most = best(mine, theirs)
            val bound = CpuLethal.beatableBound(mine.map { it.toLong() }, opp)
            val loose = CpuLethal.damageBound(mine.map { it.toLong() }, opp)
            assertTrue("board $k: $mine against $theirs: deals $most, bound $bound", bound >= most)
            assertTrue("board $k: $mine against $theirs: bound $bound above the looser $loose", bound <= maxOf(loose, 0L))
            if (bound < loose) tight++
        }
        assertTrue("the bound is tighter on many boards: $tight", tight > 1_000)
    }

    /** 全部のモンスターに尋ねてから選ぶ、もとの攻撃の決まり（[CpuLethal.nextStrike] は、直接攻撃できるものが見つかれば残りに尋ねない）。 */
    private fun nextStrikeAskingAll(engine: GameEngine, seat: Int): Pair<CardInstance, CardInstance?>? {
        val attackers = engine.state.players[seat].monsters.filter { engine.canStartAttack(it) }
        attackers.filter { engine.canAttackDirectlyWith(it) && engine.previewAttack(it, null, viewer = seat) !is AttackPreview.CannotAttack }
            .maxByOrNull { it.atkValue }?.let { return it to null }
        var best: Triple<CardInstance, CardInstance, Int>? = null
        for (t in engine.attackTargets()) for (a in attackers) {
            val pv = engine.previewAttack(a, t, viewer = seat) as? AttackPreview.Battle ?: continue
            val res = pv.result
            if (t !in res.destroyed || a in res.destroyed) continue
            val dmg = if (res.damagedPlayer == 1 - seat) res.damage else 0
            val b = best
            if (b == null || dmg > b.third || (dmg == b.third && a.atkValue < b.first.atkValue)) best = Triple(a, t, dmg)
        }
        return best?.let { it.first to it.second }
    }

    @Test
    fun `the strike rule picks the same attack as asking every monster first`() {
        var direct = 0
        var battle = 0
        var none = 0
        for ((n, name) in listOf("effects", "removal", "tokens", "beatdown").withIndex()) {
            val pool = FastLibraries.byName(name).library
            val monsters = pool.cards.filter { it.kind == CardKind.MONSTER && !it.isToken }
            for (k in 0 until 60) {
                val r = kotlin.random.Random(96_740_001L + 1_000 * n + k)
                val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), pool.master)
                state.tokenDefs = pool.cards.filter { it.isToken }
                state.turnPlayerIndex = 1; state.turn = 6; state.phase = Phase.BATTLE
                val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
                for (p in state.players) for (z in 0 until (if (p.index == 1) r.nextInt(1, 6) else r.nextInt(0, 3))) {
                    val m = CardInstance(id("s"), monsters[r.nextInt(monsters.size)]).also { it.ownerIndex = p.index }
                    p.monsterZones[z] = m
                    engine.applyPosition(m, listOf(Position.ATTACK, Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)[r.nextInt(4)])
                    m.summonedOnTurn = 2
                }
                val want = nextStrikeAskingAll(engine, 1)
                val got = CpuLethal.nextStrike(engine, 1)
                assertTrue("$name board $k: ${want?.first?.card?.name}->${want?.second?.card?.name}, got ${got?.first?.card?.name}->${got?.second?.card?.name}",
                    want?.first === got?.first && want?.second === got?.second && (want == null) == (got == null))
                if (want == null) none++ else if (want.second == null) direct++ else battle++
            }
        }
        println("CpuLethalTest: strike rule on 240 boards: $direct direct, $battle battles, $none none")
        assertTrue(direct > 20 && battle > 20)
    }

    private companion object {
        /** 固い上限を超えてよい読みの数（上限に届いた1回の読みと、その片付けの分）。 */
        const val SLACK = 64L
    }
}
