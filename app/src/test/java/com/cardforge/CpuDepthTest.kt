package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深く読む CPU（d1：[CpuDepth]）の局面。どれも、正しい手に1手より先の読みが要る盤面で、いまの CPU（1手先読み）は外し、
 * 深く読む CPU は見つける（いまの CPU が外すことも、同じ盤面で確かめる）。ほかに、読みの上限と、既定（深く読まない）で
 * いまの CPU とまったく同じに打つこと。
 *
 * 席 0 が人、席 1 が CPU。両方の問い合わせを [AiInteraction] が答え（[CpuSeats]）、CPU のターンは AiController.playTurn で打つ。
 * カードの id は決めた値にする（CPU は自分のデッキを id の順に読むので、作るたびに変わる id だと盤面の読みが変わりうる）。
 */
class CpuDepthTest {
    private val lib = DefaultData.seed()
    private var n = 0
    private fun id(tag: String) = "d1-$tag-${n++}"

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    private fun cpuTurn(turn: Int = 4, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(6) { p.deck += vanilla("山札${p.index}-$it", 100, 100, p) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, effect: EffectText? = null) =
        CardInstance(id("m"), CardDef(id = id("def"), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = def, effect = effect))
            .also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg clauses: EffectClause) =
        CardInstance(id("s"), CardDef(id = id("def"), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = clauses.toList())))
            .also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.play(tuning: CpuTuning): AiController {
        val ai = AiController(engine, 1, tuning = tuning)
        if (System.getenv("D1_DEBUG") != null) ai.onDeep = { println("deep: $it") }
        runBlocking { ai.playTurn() }
        return ai
    }

    private fun Pos.log() = state.log.takeLast(25).joinToString("\n  ")

    private val deep1 = CpuTuning(depth = CpuDepth(plies = 1))
    private val deep2 = CpuTuning(depth = CpuDepth(plies = 2))
    private val light = CpuTuning(depth = CpuDepth.LIGHT)
    private val strong = CpuTuning(depth = CpuDepth.STRONG)

    // -----------------------------------------------------------------------------------------------------------------
    // 1. 2回の攻撃で勝つには、先に弱いほうで壁を倒す
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 相手のライフ 1500、相手の場に守備表示の壁（守備 1000）1体。CPU は攻撃力 1600 と 1100。1600 で壁を倒すと残りの 1100 では
     * 届かない。1100 で壁を倒してから 1600 で直接攻撃すれば勝つ。1つずつの攻撃の値はどちらも「壁を倒す」で同じなので、いまの
     * CPU は先に並んだ 1600 で壁を攻撃する。
     */
    private fun blockerPosition() = cpuTurn {
        you.life = 1500
        field(you, vanilla("壁", 0, 1000, you), Position.DEFENSE, on = 1)
        field(cpu, vanilla("強い剣士", 1600, 1000, cpu))
        field(cpu, vanilla("弱い剣士", 1100, 1000, cpu))
    }

    @Test
    fun `a kill over two attacks - the weaker monster removes the blocker first`() {
        val today = blockerPosition()
        today.play(CpuTuning.NEUTRAL)
        assertTrue("today's CPU was expected to miss this (LP=${today.you.life})\n  ${today.log()}", today.you.life > 0)
        for (t in listOf(deep1, deep2, light, strong)) {
            val p = blockerPosition()
            p.play(t)
            assertTrue("plies=${t.depth.plies}: LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 2. 見えている仕返しに攻撃しない
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 相手の場に表側攻撃表示の「破壊されたら、相手に 2000 ダメージ」（強制。効果は見えている）。CPU のライフは 1500。倒すと
     * CPU の負け。攻撃1回の値（攻撃の見通し）には効果が入らないので、いまの CPU は攻撃して負ける。
     */
    private fun revengePosition() = cpuTurn {
        cpu.life = 1500
        val revenge = EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            locations = listOf(ActivationLocation.GRAVEYARD),
            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 2000))
        )))
        field(you, vanilla("道連れの番兵", 1000, 1000, you, revenge), Position.ATTACK, on = 1)
        field(cpu, vanilla("剣士", 2000, 1000, cpu))
    }

    @Test
    fun `does not attack into a reply that is visible on the board`() {
        val today = revengePosition()
        today.play(CpuTuning.NEUTRAL)
        assertTrue("today's CPU was expected to attack and lose\n  ${today.log()}", today.state.finished && today.state.winnerIndex == 0)
        for (t in listOf(deep1, deep2, light, strong)) {
            val p = revengePosition()
            p.play(t)
            assertTrue("plies=${t.depth.plies}: the CPU attacked into the visible 2000 damage\n  ${p.log()}", !p.state.finished && p.cpu.life == 1500)
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 3. 2つの効果の順番
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 手札に「デッキの攻撃力 2000 以上のモンスターを全て墓地へ送る」と「墓地のモンスター1体を特殊召喚する」。墓地には攻撃力 500、デッキには
     * 攻撃力 2500。先に送ってから特殊召喚すれば 2500 が出る。送るだけの効果は1手では点数が上がらない（手札が1枚減るだけ）ので、
     * いまの CPU は先に特殊召喚して 500 を出し、送る効果は使わない。
     */
    private fun orderPosition() = cpuTurn {
        you.life = 8000
        cpu.graveyard += vanilla("弱い骨", 500, 500, cpu)
        cpu.deck += vanilla("眠る巨人", 2500, 2000, cpu)
        cpu.hand += spell("墓送り", cpu, EffectClause(actions = listOf(
            ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK,
                filters = listOf(KindFilter(CardKind.MONSTER), AtkFilter(Cmp.GE, 2000)), selection = SelectionMode.ALL))
        )))
        cpu.hand += spell("呼び戻し", cpu, EffectClause(actions = listOf(
            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER))))
        )))
    }

    private fun Pos.strongestOnField() = cpu.monsters.maxOfOrNull { engine.atkOf(it) } ?: 0

    @Test
    fun `the order of two effects - sends the strong monster to the graveyard before reviving one`() {
        val today = orderPosition()
        today.play(CpuTuning.NEUTRAL)
        assertTrue("today's CPU was expected to revive the 500 (strongest=${today.strongestOnField()})\n  ${today.log()}",
            today.strongestOnField() < 2500)
        for (t in listOf(deep1, deep2, strong)) {
            val p = orderPosition()
            p.play(t)
            assertEquals("plies=${t.depth.plies}\n  ${p.log()}", 2500, p.strongestOnField())
        }
        // 軽い読み（[CpuDepth.LIGHT]）は、最初の手のあとメインフェイズの手を試さないので、この順番は見つけない（重さとの引き換え）。
        val p = orderPosition()
        p.play(light)
        assertTrue("LIGHT was expected to miss the order\n  ${p.log()}", p.strongestOnField() < 2500)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 4. 既定・上限・決まった打ち方
    // -----------------------------------------------------------------------------------------------------------------

    /** 深さ 0 なら、ほかの値を変えても深く読まない：いまの CPU と同じログ。 */
    @Test
    fun `with plies 0 the other depth settings change nothing`() {
        val odd = CpuTuning(depth = CpuDepth(plies = 0, width = 9, decisionSims = 1, turnSims = 1, margin = -1e9, policySims = 0, battle = false))
        for (make in listOf(::blockerPosition, ::revengePosition, ::orderPosition)) {
            val a = make(); a.play(CpuTuning.NEUTRAL)
            val b = make(); val ai = b.play(odd)
            assertEquals(a.state.log.toList(), b.state.log.toList())
            assertEquals(0L, ai.deepStats.decisions)
        }
    }

    /**
     * 読みの「もしも」の上限に届いたら、その判断はいまの CPU の手（1手先読み）になる。1つの判断で1つしか使えないなら、
     * どの深い読みも上限に届き、いまの CPU とまったく同じに打つ。使った数は上限を超えない。
     */
    @Test
    fun `an exhausted budget falls back to today's move`() {
        val tiny = CpuTuning(depth = CpuDepth(plies = 2, decisionSims = 1))
        for (make in listOf(::blockerPosition, ::revengePosition, ::orderPosition)) {
            val a = make(); a.play(CpuTuning.NEUTRAL)
            val b = make(); val ai = b.play(tiny)
            assertEquals(a.state.log.toList(), b.state.log.toList())
            assertTrue("decisions=${ai.deepStats.decisions}", ai.deepStats.decisions > 0)
            assertEquals(ai.deepStats.decisions, ai.deepStats.exhausted)
            assertTrue("sims=${ai.deepStats.sims}", ai.deepStats.sims <= ai.deepStats.decisions)
        }
    }

    /** 1ターンの上限：使い切ったら、そのターンの残りの判断は深く読まない。 */
    @Test
    fun `the turn budget bounds the deep work of a whole turn`() {
        val t = CpuTuning(depth = CpuDepth(plies = 2, turnSims = 5))
        val p = orderPosition()
        val ai = p.play(t)
        assertTrue("sims=${ai.deepStats.sims}", ai.deepStats.sims <= 5)
    }

    /**
     * 重い盤面（効果の多いカードで埋まった手札と場、トークンを出し続ける効果）でも、1つの判断の深い読みは上限
     * （[CpuDepth.decisionSims]）を超えず、ターンは終わる。
     */
    /** 重い盤面：両方の場にモンスター、効果を3つ持つ魔法6枚と、トークンを5体出す魔法の手札。 */
    private fun heavyPosition(): Pos {
        val tokenDef = lib.cards.firstOrNull { it.isToken }
        val p = cpuTurn {
            you.life = 8000
            repeat(4) { field(you, vanilla("相手の兵$it", 1200 + 100 * it, 1200, you), Position.ATTACK, on = 1) }
            repeat(3) { field(cpu, vanilla("兵$it", 1000 + 200 * it, 1000, cpu)) }
            repeat(6) { i ->
                cpu.hand += spell("連打$i", cpu,
                    EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100))),
                    EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                    EffectClause(actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 100)))
                )
            }
            if (tokenDef != null) {
                cpu.hand += spell("湧き出し", cpu, EffectClause(actions = listOf(CreateTokenAction(tokenDef.id, count = 5))))
            }
        }
        p.state.tokenDefs = lib.cards.filter { it.isToken }
        return p
    }

    @Test
    fun `a heavy board stays within the budget and the turn ends`() {
        val t = CpuTuning(depth = CpuDepth(plies = 2, decisionSims = 60, turnSims = 300))
        val p = heavyPosition()
        val ai = p.play(t)
        assertTrue("the turn did not end\n  ${p.log()}", p.state.finished || p.state.turnPlayerIndex == 0)
        assertTrue("sims=${ai.deepStats.sims}", ai.deepStats.sims <= 300)
        assertTrue("decisions=${ai.deepStats.decisions} sims=${ai.deepStats.sims}", ai.deepStats.sims <= 60L * ai.deepStats.decisions)
    }

    /** 同じ盤面なら、深く読む CPU も同じに打つ。 */
    @Test
    fun `the deep cpu plays the same position the same way`() {
        for (make in listOf(::blockerPosition, ::revengePosition, ::orderPosition)) {
            val a = make(); a.play(deep2)
            val b = make(); b.play(deep2)
            assertEquals(a.state.log.toList(), b.state.log.toList())
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 5. 手間の上限（レビュー d1 の D1-R2）と、調べものの行（D1-R8）
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 決めた設定は、1つの判断と1ターンの深い読みの手間（スナップショットの番号の数）に上限を持つ。数（「もしも」の本数）だけの
     * 上限では、重い盤面で読み1本・1ターンが数秒になっていた（D1-R2）。
     */
    @Test
    fun `the presets bound the engine work of a decision and of a turn`() {
        for (d in listOf(CpuDepth.LIGHT, CpuDepth.BATTLE, CpuDepth.STRONG)) {
            assertTrue("$d", d.decisionWork < Long.MAX_VALUE && d.turnWork < Long.MAX_VALUE && d.decisionWork <= d.turnWork)
        }
    }

    /**
     * 手間の上限に届いた読みは、途中でやめる（D1-R2）。この重い盤面では、上限の無い読み1本が 5 万回を超えて状態を読む。1つの判断の
     * 上限を [CUT_LIMIT] にすると、読み1本も1つの判断も、上限にエンジンの1つの処理（攻撃1回・「もしも」1回）の分
     * （[CUT_STEP] まで）を足した手間しか使わない。1ターンの上限も同じ。前は、読み1本の途中では手間を数えず、上限は次の読みの
     * 前にだけ効いていた（読み1本はいつも最後まで打った）。
     */
    @Test
    fun `a look-ahead stops in the middle when the work limit is reached`() {
        for (d in listOf(CpuDepth.LIGHT, CpuDepth.STRONG)) {
            val free = heavyPosition().play(CpuTuning(depth = d.copy(decisionWork = Long.MAX_VALUE, turnWork = Long.MAX_VALUE))).deepStats
            assertTrue("$d: the board is not heavy enough (${free.heaviestRolloutWork})", free.heaviestRolloutWork > CUT_LIMIT + CUT_STEP + 10_000)
            val cut = heavyPosition().play(CpuTuning(depth = d.copy(decisionWork = CUT_LIMIT, turnWork = Long.MAX_VALUE))).deepStats
            assertTrue("$d: heaviest look-ahead ${cut.heaviestRolloutWork}", cut.heaviestRolloutWork <= CUT_LIMIT + CUT_STEP)
            assertTrue("$d: work per decision ${cut.workPerDecision}", cut.workPerDecision.all { it <= CUT_LIMIT + CUT_STEP })
            assertTrue("$d: no decision reached the limit", cut.exhausted > 0)
            val turn = heavyPosition().play(CpuTuning(depth = d.copy(decisionWork = Long.MAX_VALUE, turnWork = 3 * CUT_LIMIT))).deepStats
            assertTrue("$d: work in the turn ${turn.work}", turn.work <= 3 * CUT_LIMIT + CUT_STEP)
        }
    }

    /**
     * 調べものの行（[AiController.onDeep]）は、CPU が知ってはいけないカードの名前を出さない（D1-R8：攻撃の読みの行が、人の裏側の
     * モンスターの本当の名前を出していた）。人の裏側のモンスターが裏側のうちに出た行だけを見る（表になれば名前は見えてよい）。
     */
    @Test
    fun `the trace names no card the cpu may not know`() {
        for (t in listOf(light, CpuTuning(depth = CpuDepth.BATTLE), strong)) {
            lateinit var secret: CardInstance
            val p = cpuTurn {
                secret = field(you, vanilla("秘密の番兵", 0, 1000, you), Position.FACE_DOWN_DEFENSE, on = 1)
                field(cpu, vanilla("剣士A", 1900, 1000, cpu))
                field(cpu, vanilla("剣士B", 1800, 1000, cpu))
            }
            val lines = ArrayList<String>()
            val ai = AiController(p.engine, 1, tuning = t)
            ai.onDeep = { line -> if (secret.faceDown) lines += line }
            runBlocking { ai.playTurn() }
            assertTrue("${t.depth}: no trace of an attack on the face-down monster\n${lines.joinToString("\n")}",
                lines.any { it.startsWith("  rollout") && "face-down" in it })
            val leaked = lines.filter { "秘密の番兵" in it }
            assertTrue("${t.depth}: the trace names the face-down monster\n${leaked.joinToString("\n")}", leaked.isEmpty())
        }
    }

    private companion object {
        /** 途中でやめる読みの確かめの、1つの判断の手間の上限と、エンジンの1つの処理の分の手間の見込み。 */
        const val CUT_LIMIT = 20_000L
        const val CUT_STEP = 20_000L
    }
}
