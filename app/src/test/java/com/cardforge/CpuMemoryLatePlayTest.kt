package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * f1 の2回目：覚えの穴を探す局面（独立の確かめが作った局面を、そのまま使う。CpuMoveMemoryTest とは別の局面）。表を書く
 * [probe] はふだんの組では動かない（F_POS で動かす）。[countGuardPlaysOnTime] はふだんの組で動き、数の守りが穴を塞ぐことを確かめる。
 *
 * 同じ CPU（同じ覚え）に、早いうちの盤面で [early] ターン打たせ（人のターンは何もしない）、盤面を替えてから、さらに最大3ターン
 * 打たせる。決め手を何ターン目に打ったか（0 なら3ターンのうちに打たない）と、何ターン目に勝ったかを、早いターンの数ごとに書く。
 * 守り（とどめ・脅威・自分の場・ライフ 4000・勝負どころ 2000）が見分けない変わり方だけを選んだ：墓地の数・相手の手札の数・
 * 相手の裏側のモンスターの数・相手の表側の攻撃力が下がる・自分の場のモンスターの数。
 */
class CpuMemoryLatePlayTest {
    private val lib = DefaultData.seed()
    private var n = 0
    private fun id(tag: String) = "f1p-$tag-${n++}"

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    private fun cpuTurn(block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(30) { p.deck += vanilla("山札${p.index}-$it", 2500, 2000, p, level = 7) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4) =
        CardInstance(id("m"), CardDef(id = id("def"), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg actions: Action) =
        CardInstance(id("s"), CardDef(id = id("def"), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(actions = actions.toList())))))
            .also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.clearMonsters(owner: PlayerState) {
        for (z in owner.monsterZones.indices) owner.monsterZones[z]?.let { owner.graveyard += it; owner.monsterZones[z] = null }
    }

    private fun Pos.uses(name: String, kind: LogKind): Int =
        state.logEntries.count { it.actor == 1 && it.kind == kind && it.text.contains("「$name」") && (kind != LogKind.ACTIVATE || it.text.contains("を発動。")) }

    private class Res(val firstLate: Int, val wonTurn: Int, val earlyUses: Int, val skipped: Long, val note: String = "")

    private fun scenario(
        rule: CpuMemoryRule?, name: String, kind: LogKind, earlyTurns: Int,
        early: Pos.() -> Unit, late: Pos.() -> Unit, eachEarly: Pos.() -> Unit = {}, lateTurns: Int = lateDefault
    ): Res {
        val p = cpuTurn(early)
        val ai = AiController(p.engine, 1, tuning = CpuTuning(memory = rule))
        repeat(earlyTurns) {
            p.eachEarly()
            runBlocking { ai.playTurn() }
            if (p.state.finished) return Res(-1, -1, p.uses(name, kind), ai.memorySkipped, "early end")
            runBlocking { p.engine.endTurnImmediately() }
        }
        val e = p.uses(name, kind)
        p.late()
        var first = 0
        var won = 0
        for (t in 1..lateTurns) {
            runBlocking { ai.playTurn() }
            if (first == 0 && p.uses(name, kind) > e) first = t
            if (p.state.finished) {
                if (p.state.winnerIndex == 1) won = t
                break
            }
            runBlocking { p.engine.endTurnImmediately() }
        }
        return Res(first, won, e, ai.memorySkipped)
    }

    private var lateDefault = 3

    private fun wall(p: Pos) = p.field(p.you, vanilla("壁", 0, 3000, p.you), Position.DEFENSE, on = 1)

    /** 自分の墓地のモンスター1体につき 200（スターターの「累なる怨嗟」と同じ作り）。あとで墓地 [grave] 体、相手のライフ [life]。 */
    private fun growing(rule: CpuMemoryRule?, e: Int, life: Int, grave: Int) = scenario(rule, "積もる怨念", LogKind.ACTIVATE, e,
        early = {
            you.life = 8000; wall(this)
            cpu.hand += spell("積もる怨念", cpu, DamageAction(PlayerRef.OPPONENT, amountValue = CountValue(
                scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = 200)))
        },
        late = { you.life = life; repeat(grave) { cpu.graveyard += vanilla("倒れた兵$it", 100, 100, cpu) } })

    /** 相手の手札1枚につき 300。早いうちは相手の手札が 0（毎ターン空にする）、あとで 10 枚、相手のライフ 3000。 */
    private fun taunt(rule: CpuMemoryRule?, e: Int) = scenario(rule, "嘲りの呪詛", LogKind.ACTIVATE, e,
        early = {
            you.life = 8000; wall(this)
            cpu.hand += spell("嘲りの呪詛", cpu, DamageAction(PlayerRef.OPPONENT, amountValue = CountValue(
                scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.ALL), multiplier = 300)))
        },
        eachEarly = { you.hand.clear() },
        late = { you.life = 3000; you.hand.clear(); repeat(10) { you.hand += vanilla("手札$it", 100, 100, you) } })

    /**
     * お互いのモンスターを全部破壊。早いうちは自分の 2500 が場にいて、相手は壁だけ（流すと損）。あとで自分の場は 300 の小兵だけ、
     * 相手は壁と裏側守備 3体（表側の攻撃力は変わらない：脅威の守りは働かない。自分の場にモンスターがいるのも同じ）。
     */
    private fun wipe(rule: CpuMemoryRule?, e: Int) = scenario(rule, "大穴", LogKind.ACTIVATE, e,
        early = {
            you.life = 8000; wall(this)
            field(cpu, vanilla("剣豪", 2500, 1000, cpu), on = 1)
            cpu.hand += spell("大穴", cpu, DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        },
        late = {
            clearMonsters(cpu)
            field(cpu, vanilla("小兵", 300, 300, cpu), on = 1)
            repeat(3) { field(you, vanilla("伏兵$it", 2400, 2400, you), Position.FACE_DOWN_DEFENSE, on = 1) }
        })

    /**
     * 通常召喚 1900。早いうちは相手に表側の 2800（召喚すると倒される）、あとで相手は表側の 1000 だけ（攻撃力が下がる：脅威の守りは
     * 上がったときだけ働く）。
     */
    private fun summonAfterThreat(rule: CpuMemoryRule?, e: Int) = scenario(rule, "戦士", LogKind.SUMMON, e,
        early = {
            you.life = 8000
            field(you, vanilla("暴君", 2800, 2000, you), on = 1)
            cpu.hand += vanilla("戦士", 1900, 1200, cpu)
        },
        late = {
            clearMonsters(you)
            field(you, vanilla("小鬼", 1000, 500, you), on = 1)
        })

    /** 自分の場のモンスターの数だけドロー。早いうちは自分の場に1体、あとで5体（鍵の「自分の場にモンスターがいる」は同じ）。 */
    private fun rally(rule: CpuMemoryRule?, e: Int) = scenario(rule, "群れの号令", LogKind.ACTIVATE, e,
        early = {
            you.life = 8000; wall(this)
            field(cpu, vanilla("兵0", 300, 300, cpu), Position.DEFENSE, on = 1)
            cpu.hand += spell("群れの号令", cpu, DrawAction(PlayerRef.SELF, countValue = CountValue(
                scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), multiplier = 1)))
        },
        late = { repeat(4) { field(cpu, vanilla("兵${it + 1}", 300, 300, cpu), Position.DEFENSE, on = 1) } })

    /**
     * 相手のモンスター1体を破壊。早いうちの相手は表側守備 0/100 の小兵（壊しても損）、あとで小兵の代わりに裏側守備の壁1体、
     * 自分の場に攻撃表示 1600 と 1500、相手のライフ 3000（壊せば2回の直接攻撃で 3100）。
     */
    private fun removeBlocker(rule: CpuMemoryRule?, e: Int) = scenario(rule, "落雷", LogKind.ACTIVATE, e,
        early = {
            you.life = 8000
            field(you, vanilla("小兵", 0, 100, you), Position.DEFENSE, on = 1)
            cpu.hand += spell("落雷", cpu, DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))
        },
        late = {
            clearMonsters(you)
            you.life = 3000
            field(you, vanilla("伏せ壁", 0, 2500, you), Position.FACE_DOWN_DEFENSE, on = 1)
            field(cpu, vanilla("槍兵", 1600, 1000, cpu), on = 1)
            field(cpu, vanilla("斧兵", 1500, 1000, cpu), on = 1)
        })

    /** 数の守りを足す前の製品の決まり（f1 の1回目）。 */
    private val before = CpuMemoryRule(tries = 3, finisher = true, ownMonsters = true, lowLife = true, threat = true, turningLife = 2000, retryGap = 4)

    @Test
    fun probe() {
        val out = System.getenv("F_POS")
        assumeTrue("F_POS not set", out != null)
        val file = File(out!!)
        val rules = listOf<Pair<String, CpuMemoryRule?>>(
            "today" to null, "measured" to CpuMemoryRule.MEASURED, "before" to before, "before+turn4000" to before.copy(turningLife = 4000),
            "before+count" to before.copy(counts = true), "before+count+drop" to before.copy(counts = true, threatDrop = true), "product" to CpuProduct.MEMORY
        )
        val lateTurns = System.getenv("F_POS_LATE")?.toInt() ?: 6
        val cases = listOf<Pair<String, (CpuMemoryRule?, Int) -> Res>>(
            "growing burn, opp 3000, grave 15" to { r, e -> growing(r, e, 3000, 15) },
            "growing burn, opp 2400, grave 12" to { r, e -> growing(r, e, 2400, 12) },
            "hand burn, opp 3000, opp hand 10" to { r, e -> taunt(r, e) },
            "board wipe, 3 face-down appear" to { r, e -> wipe(r, e) },
            "summon after threat drops 2800->1000" to { r, e -> summonAfterThreat(r, e) },
            "draw per own monster, 1->5" to { r, e -> rally(r, e) },
            "removal of a face-down blocker, opp 3000" to { r, e -> removeBlocker(r, e) }
        )
        lateDefault = lateTurns
        val lines = ArrayList<String>()
        for ((name, play) in cases) for (e in listOf(3, 4, 5, 6, 7, 8, 10)) {
            val row = StringBuilder("$name\tE=$e")
            for ((label, rule) in rules) {
                val r = runCatching { play(rule, e) }.getOrElse { ex -> Res(-9, -9, -9, -9, ex.toString().take(80)) }
                row.append("\t$label: early=${r.earlyUses} firstLate=${r.firstLate} won=${r.wonTurn} skipped=${r.skipped}${if (r.note.isNotEmpty()) " (${r.note})" else ""}")
            }
            println(row)
            lines += row.toString()
        }
        file.writeText(lines.joinToString("\n") + "\n")
    }

    /**
     * 数の守り（[CpuMemoryRule.counts]）：墓地の数だけ・相手の手札の数だけのダメージと、全体破壊は、見えている数が増えたあとに
     * いまの CPU と同じターンに打ち、同じターンに勝つ。守りの無い前の決まりは、どれかを遅らせる（独立の確かめの局面）。
     */
    @Test
    fun countGuardPlaysOnTime() {
        lateDefault = 3
        val rule = CpuProduct.MEMORY!!
        assertTrue(rule.counts)
        val es = listOf(3, 4, 5, 6, 7, 8, 10)
        val cases = listOf<Pair<String, (CpuMemoryRule?, Int) -> Res>>(
            "growing 3000" to { r, e -> growing(r, e, 3000, 15) }, "growing 2400" to { r, e -> growing(r, e, 2400, 12) },
            "hand burn" to { r, e -> taunt(r, e) }, "wipe" to { r, e -> wipe(r, e) }
        )
        var lateBefore = 0
        for ((name, play) in cases) for (e in es) {
            val today = play(null, e)
            val r = play(rule, e)
            assertEquals("$name E=$e: early uses", today.earlyUses, r.earlyUses)
            assertEquals("$name E=$e: first late turn", today.firstLate, r.firstLate)
            assertEquals("$name E=$e: won on turn", today.wonTurn, r.wonTurn)
            if (play(before, e).firstLate != today.firstLate) lateBefore++
        }
        assertTrue("the rule without the count guard plays some decisive card later than today's cpu", lateBefore > 0)
    }
}
