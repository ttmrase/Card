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
 * このターンに勝てるかの確かめ（CpuLethal.kt：通常召喚と表示の変更のあと、攻撃だけで勝てるかを数え切る）。
 *
 * - 召喚してから2回攻撃すれば勝てる盤面で、確かめのある CPU は勝つ。
 * - 1ターンの「もしも」は上限まで。足し算の見込みが届かない盤面では「もしも」を使わない。
 * - 相手の見えないカード（手札・伏せ）を入れ替えても、同じ手を打つ（公平さ）。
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
}
