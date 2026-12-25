package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.knowing
import com.cardforge.learn.tuned
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU が知ってよいことの段階（a2：CpuKnowledge.kt）。
 * - 既定（K0）のままなら、CPU は cf31ac7 とまったく同じに打つ：その版で書き出した対戦ログの要約（cpu-digests-cf31ac7.txt）を、
 *   同じ種で打ち直して比べる。ほかの段階の CPU が同じ JVM で打ったあとでも、K0 を明示して渡しても同じ。
 * - K2 は裏側のモンスターが何かで攻撃を変え、K1 は変えない（どれがどれかを知らない）。
 * - 数え上げ（K1）の山と見込みの計算。
 * 入れ替えの確かめ（K1 は見えないカードの入れ替えに反応しない、K2 は手札に、どの段階もデッキの並びに反応しない）と、ずるい CPU の
 * 対照は CpuFairnessSwapTest にある。
 */
class CpuKnowledgeTest {

    @Test
    fun `with every setting at its default the cpu plays exactly as at cf31ac7`() {
        // ふだんの組では1つのライブラリに4局（全部の8局は CPU_NEUTRAL_N=8）。
        val per = System.getenv("CPU_NEUTRAL_N")?.toIntOrNull() ?: 4
        val all = javaClass.classLoader!!.getResource("cpu-digests-cf31ac7.txt")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(all.size >= 32)
        val lines = all.groupBy { it.substringBefore(' ') }.values.flatMap { it.take(per) }
        val libs = HashMap<String, LearnLibraries.Lib>()
        // ほかの段階の CPU が、この JVM で先に打っておく（段階を覚えさせる口が動いたあとでも、K0 の答えが変わらないこと）。
        val starter = libs.getOrPut("starter") { LearnLibraries.byName("starter") }
        val k2 = CpuSelfPlay.knowing(CpuTuning.NEUTRAL, CpuKnowledgeLevel.K2)
        CpuSelfPlay.play(SelfPlayDuel(starter.library, starter.decks[0], starter.decks[1], 8_100_999L, 0), k2, k2)
        val ways = listOf(
            "plain" to CpuSelfPlay.PLAIN,
            "K0 given explicitly, with the strict knowledge object" to
                CpuSelfPlay.knowing(CpuTuning(CpuWeights(), emptyMap(), knowledge = CpuKnowledge.STRICT), CpuKnowledgeLevel.K0)
        )
        for (l in lines) {
            val f = l.split(" ")
            val lib = libs.getOrPut(f[0]) { LearnLibraries.byName(f[0]) }
            val duel = SelfPlayDuel(lib.library, lib.decks.first { it.id == f[2] }, lib.decks.first { it.id == f[3] }, f[1].toLong(), f[4].toInt())
            for ((label, seat) in ways) {
                val r = CpuSelfPlay.play(duel, seat, seat)
                assertEquals("${f[0]} seed ${f[1]}: $label", f[5].toLong(), r.digest)
            }
        }
    }

    // ---- K2 は裏側のモンスターを読む、K1 は読まない ------------------------------------------------------------------

    private val lib = DefaultData.seed()

    private fun monster(name: String, atk: Int, def: Int, owner: Int) =
        CardInstance(newId(), CardDef(id = "a2-$name", name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = def))
            .also { it.ownerIndex = owner }

    /**
     * CPU のターン4。CPU の場に攻撃力 1600 のモンスター（攻撃表示）。人の場に裏側のモンスターが1体、手札に1枚。[wallSet] なら
     * 裏側は守備力 2500 の壁（攻撃すると 900 の反射ダメージ）で手札は 1000/1000、そうでなければ逆（攻撃すれば倒せる）。
     * どちらの世界でも人のカードの一覧は同じ（K1 の数え上げは同じになる）。CPU の攻撃（相手）を返す。
     */
    private fun strikes(level: CpuKnowledgeLevel, wallSet: Boolean): List<String> {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val you = state.players[0]; val cpu = state.players[1]
        val wall = monster("壁", 0, 2500, 0)
        val weak = monster("弱い", 1000, 1000, 0)
        val down = if (wallSet) wall else weak
        you.monsterZones[0] = down.also { it.faceDown = true; it.position = Position.FACE_DOWN_DEFENSE; it.setOnTurn = 1; it.summonedOnTurn = 1 }
        you.hand += if (wallSet) weak else wall
        repeat(5) { you.deck += monster("山$it", 100, 100, 0) }
        repeat(5) { cpu.deck += monster("CPU山$it", 100, 100, 1) }
        val attacker = monster("攻め手", 1600, 1000, 1)
        cpu.monsterZones[0] = attacker.also { it.position = Position.ATTACK; it.summonedOnTurn = 2 }
        val t = CpuTuning.NEUTRAL.withKnowledge(CpuKnowledge.forDuel(level, state, 1))
        val answers = AiInteraction(state, 1, t)
        val seats = object : Interaction {
            val human = AiInteraction(state, 0)
            fun of(p: Int): Interaction = if (p == 1) answers else human
            override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
            override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
            override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
            override suspend fun confirm(playerIndex: Int, prompt: String) = false
            override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
            override fun skipsResponses(playerIndex: Int) = playerIndex == 0
        }
        val engine = GameEngine(state, seats, kotlin.random.Random(1))
        val ai = AiController(engine, 1, tuning = t)
        val strikes = ArrayList<String>()
        ai.onDecision = { what, cards -> if (what.startsWith("strike")) strikes += what + " " + cards.joinToString(",") { it?.card?.name ?: "direct" } }
        runBlocking { ai.playTurn() }
        return strikes
    }

    @Test
    fun `K2 attacks a weak face-down monster and not a wall, K1 and K0 cannot tell them apart`() {
        val k2Wall = strikes(CpuKnowledgeLevel.K2, wallSet = true)
        val k2Weak = strikes(CpuKnowledgeLevel.K2, wallSet = false)
        assertTrue("K2 with the wall set: $k2Wall", k2Wall.none { it.contains("攻め手,壁") })
        assertTrue("K2 with the weak monster set: $k2Weak", k2Weak.any { it.contains("攻め手,弱い") })
        for (k in listOf(CpuKnowledgeLevel.K0, CpuKnowledgeLevel.K1)) {
            // 攻撃の相手は uid ではなく「裏側を攻撃したか」で比べる（相手のカードの名前は世界ごとに違う）。
            fun shape(s: List<String>) = s.map { if (it.startsWith("strike none")) "none" else "attacks the face-down monster" }
            assertEquals("$k cannot know which monster is set", shape(strikes(k, true)), shape(strikes(k, false)))
        }
        // K1 は数え上げで攻撃を決める（山の平均：倒せる 100/100 が多いので攻撃する）。K0 は打点 1800 未満では攻撃しない。
        assertTrue(strikes(CpuKnowledgeLevel.K1, true).any { it.startsWith("strike ") && !it.startsWith("strike none") })
        assertTrue(strikes(CpuKnowledgeLevel.K0, true).none { it.startsWith("strike ") && !it.startsWith("strike none") })
    }

    // ---- 数え上げ（K1） ------------------------------------------------------------------------------------------

    @Test
    fun `expected highest of n draws without replacement`() {
        // {0, 1000, 2000} から2枚：組は (0,1000) (0,2000) (1000,2000)、いちばん大きいのは 1000・2000・2000 で平均 5000/3。
        assertEquals(5000.0 / 3, CpuSight.expectedMax(listOf(2000, 0, 1000), 2), 1e-9)
        assertEquals(1000.0, CpuSight.expectedMax(listOf(2000, 0, 1000), 1), 1e-9)
        assertEquals(2000.0, CpuSight.expectedMax(listOf(2000, 0, 1000), 3), 1e-9)
        // 手札に知っている 1500 があれば、1枚引いて max(1500, 引いた値)：(1500 + 1500 + 2000) / 3。
        assertEquals(5000.0 / 3, CpuSight.expectedMax(listOf(2000, 0, 1000), 1, floor = 1500), 1e-9)
        assertEquals(0.0, CpuSight.expectedMax(emptyList(), 3), 0.0)
    }

    @Test
    fun `the unseen pool is the opponent's deck list minus the cards whose place the cpu knows`() {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = 3; state.phase = Phase.MAIN1
        val you = state.players[0]
        val a = monster("A", 1800, 100, 0)
        val b = monster("B", 1200, 1600, 0)
        val c = monster("C", 400, 2000, 0)
        val gone = monster("墓地の", 3000, 3000, 0)
        you.graveyard += gone
        you.monsterZones[0] = c.also { it.faceDown = true; it.position = Position.FACE_DOWN_DEFENSE }
        you.hand += a
        you.deck += b
        val k1 = CpuKnowledge.forDuel(CpuKnowledgeLevel.K1, state, 1)
        assertEquals(4, k1.opponentDeck.size)
        AiInteraction(state, 1, CpuTuning.NEUTRAL.withKnowledge(k1))
        val u = CpuSight.unseen(state, 1)!!
        // 墓地のカードは場所を知っているので山に無い。残りの3枚（A・B・C）は、どれがどこにあるかを知らない。
        assertEquals(setOf("A", "B", "C"), u.monsters.map { it.name }.toSet())
        assertEquals((1800 + 1200 + 400) / 3, u.guess.atk)
        assertEquals((100 + 1600 + 2000) / 3, u.guess.def)
        // 次のターンに出しそうな攻め手：手札の1枚と次に引く1枚の、いちばん高い攻撃力の見込み（3枚から2枚）。
        assertEquals(CpuSight.expectedMax(listOf(1800, 1200, 400), 2).toInt(), u.guess.attacker)
        // 見えないカードは、どの段階でも K0 の答え（mayKnow）と同じ：K1 は中身を知らない。
        for (card in listOf(a, b, c)) assertEquals(state.mayKnow(card, 1), CpuSight.knows(state, card, 1))
        assertNotEquals(true, CpuSight.knows(state, c, 1))
    }

    /**
     * K1 は見せられたカードを、動くまで覚えている（人と同じ）。K0 は見せている間だけ知っている。誰にでも見える場所から1回だけ
     * 動いて手札に来たカード（手札に戻した）も覚えている。デッキに戻ったカードは忘れる（どこにあるかは分からない）。
     */
    @Test
    fun `K1 remembers a shown card until it moves, K0 forgets it when the showing ends`() {
        for (k in listOf(CpuKnowledgeLevel.K0, CpuKnowledgeLevel.K1)) {
            val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
            state.turnPlayerIndex = 1; state.turn = 3; state.phase = Phase.MAIN1
            val you = state.players[0]
            val shown = monster("見せた", 1000, 1000, 0).also { you.hand += it; it.revealedUntilTurn = 3 }
            val bounced = monster("戻した", 1200, 1200, 0).also { you.monsterZones[0] = it }
            val other = monster("ほか", 500, 500, 0).also { you.hand += it }
            val knowledge = CpuKnowledge.forDuel(k, state, 1)
            AiInteraction(state, 1, CpuTuning.NEUTRAL.withKnowledge(knowledge))
            knowledge.observe(state, 1)
            // 見せ終わり、場の表側のカードは手札に戻る（1回動く）。ほかのカードは見せられていない。
            state.turn = 4
            you.monsterZones[0] = null
            you.hand += bounced
            bounced.timesMoved++
            knowledge.observe(state, 1)
            val k1 = k == CpuKnowledgeLevel.K1
            assertEquals("$k shown card after the showing ended", k1, CpuSight.knows(state, shown, 1))
            assertEquals("$k face-up card returned to the hand", k1, CpuSight.knows(state, bounced, 1))
            assertEquals("$k a card never shown", false, CpuSight.knows(state, other, 1))
            // 手札からデッキに戻ると（動く）、どこにあるかは分からない：忘れる。
            you.hand.remove(shown); you.deck += shown; shown.timesMoved++
            knowledge.observe(state, 1)
            assertEquals("$k shown card shuffled into the deck", false, CpuSight.knows(state, shown, 1))
        }
    }

    // ---- 本物の対戦の局面で、CPU の答えが決まりどおりか（a2 のレビュー A2R-4） -------------------------------------------

    /** 段階 [level] で席 [seat] の CPU が [c] を知ってよいと「決まりに書いてある」か：エンジンの決まりと、段階が足すと書いてあるもの。 */
    private fun documented(state: GameState, c: CardInstance, seat: Int, level: CpuKnowledgeLevel): Boolean {
        if (state.mayKnow(c, seat)) return true
        val opp = state.players[1 - seat]
        if (level >= CpuKnowledgeLevel.K2 && (opp.monsterZones.any { it === c } || opp.spellTrapZones.any { it === c })) return true
        return level >= CpuKnowledgeLevel.K3 && opp.hand.any { it === c }
    }

    /** 問い合わせの前に [before] を呼んでから、[inner] に答えさせる。 */
    private class Checked(val inner: Interaction, val before: () -> Unit) : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            before(); return inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? { before(); return inner.chooseZone(playerIndex, prompt, freeZones) }
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean { before(); return inner.confirm(playerIndex, prompt, info) }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int { before(); return inner.chooseOption(playerIndex, prompt, options, info) }
        override suspend fun notify(playerIndex: Int, message: String) = inner.notify(playerIndex, message)
        override fun skipsResponses(playerIndex: Int) = inner.skipsResponses(playerIndex)
        override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) = inner.noChoiceWindow(playerIndex, prompt, info)
    }

    /**
     * 本物の対戦（4つのライブラリ、席ごとに違う段階）の、CPU が考えるたび（メインフェイズの手・攻撃・伏せ・問い合わせ）と
     * ログの1行ごとに、盤面の全部のカードについて [CpuSight.knows] を決まりと比べる。
     * - K0 の席：いつも [GameState.mayKnow] とまったく同じ（ほかの席が K1〜K3 で、段階の口が動いているときも）。裏側の読み
     *   （blindFaceDown）は裏側かどうかそのもの、攻撃の見通しの見る人（viewerFor）はいつも CPU の席。
     * - K1〜K3 の席：決まりにあるカードは必ず知っている。決まりにないカードを知っているのは、前にこの席が決まりで知って
     *   よかったカード（覚え）だけ。
     * K0 がたとえば相手の伏せたカードを知ってしまうと、CPU の手が変わらない局面でも、ここで見つかる（入れ替えの確かめと、
     * 対戦ログの打ち直しは、手が変わらなければ見つけられない）。
     */
    @Test
    fun `on positions from real games the cpu knows exactly what its level allows`() {
        val pairs = listOf(
            CpuKnowledgeLevel.K0 to CpuKnowledgeLevel.K2, CpuKnowledgeLevel.K1 to CpuKnowledgeLevel.K0,
            CpuKnowledgeLevel.K3 to CpuKnowledgeLevel.K1, CpuKnowledgeLevel.K2 to CpuKnowledgeLevel.K3
        )
        val checks = IntArray(4)
        val granted = IntArray(4)
        val remembered = IntArray(4)
        val failures = ArrayList<String>()
        var g = 0
        for (name in listOf("starter", "traps", "summon", "effects")) {
            val lib = LearnLibraries.byName(name)
            for ((i, pair) in pairs.withIndex()) {
                val levels = arrayOf(pair.first, pair.second)
                val seed = 8_600_001L + g++
                // 席ごとに、前に決まりで知ってよかったカード（同一性）。
                val ever = Array(2) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>()) }
                var board: GameState? = null
                fun check(where: String) {
                    val state = board ?: return
                    val all = state.players.flatMap { p ->
                        p.hand + p.deck + p.graveyard + p.banished + p.monsterZones.filterNotNull() + p.spellTrapZones.filterNotNull()
                    }
                    for (seat in 0..1) {
                        val k = levels[seat]
                        for (c in all) {
                            val doc = documented(state, c, seat, k)
                            val knows = CpuSight.knows(state, c, seat)
                            if (k == CpuKnowledgeLevel.K0) {
                                checks[0]++
                                if (knows != state.mayKnow(c, seat) || CpuSight.blindFaceDown(state, c, seat) != c.faceDown ||
                                    CpuSight.viewerFor(state, c, seat) != seat
                                ) failures += "$name seed $seed turn ${state.turn} $where: K0 seat $seat on ${c.uid} ${c.card.name} knows=$knows mayKnow=${state.mayKnow(c, seat)}"
                            } else {
                                checks[k.ordinal]++
                                if (doc && !state.mayKnow(c, seat)) granted[k.ordinal]++
                                if (knows && !doc && c in ever[seat]) remembered[k.ordinal]++
                                if (doc && !knows) failures += "$name seed $seed turn ${state.turn} $where: $k seat $seat does not know ${c.uid} ${c.card.name}"
                                if (knows && !doc && c !in ever[seat]) failures += "$name seed $seed turn ${state.turn} $where: $k seat $seat knows ${c.uid} ${c.card.name} it never was allowed to"
                            }
                            if (doc) ever[seat].add(c)
                        }
                    }
                }
                val seats = Array(2) { s ->
                    com.cardforge.learn.SeatFactory { engine, state, seat, _ ->
                        val t = if (levels[s] == CpuKnowledgeLevel.K0) CpuTuning.NEUTRAL
                        else CpuTuning.NEUTRAL.withKnowledge(CpuKnowledge.forDuel(levels[s], state, seat))
                        val c = AiController(engine, seat, tuning = t)
                        c.onDecision = { what, _ -> check("cpu $seat $what") }
                        com.cardforge.learn.SelfPlaySeat(c, Checked(AiInteraction(state, seat, t)) { check("prompt to $seat") })
                    }
                }
                val observer = object : com.cardforge.learn.SelfPlayObserver {
                    override fun started(state: GameState) {
                        board = state
                        state.listener = object : GameStateListener { override fun logged(entry: LogEntry) = check("log") }
                        check("start")
                    }
                }
                val (dA, dB) = lib.trainDecks
                CpuSelfPlay.play(SelfPlayDuel(lib.library, if (i % 2 == 0) dA else dB, if (i < 2) dB else dA, seed, i % 2), seats[0], seats[1], observer)
            }
        }
        assertEquals(failures.take(20).joinToString("\n"), 0, failures.size)
        // 確かめが空でないこと：K0 の席も K1〜K3 の席も十分に見て、K2・K3 は決まりで足すカードを、K1 は覚えを本当に使った。
        assertTrue("checks ${checks.toList()}", checks.all { it > 5_000 })
        assertTrue("granted ${granted.toList()}", granted[2] > 0 && granted[3] > granted[2] / 2)
        assertTrue("remembered ${remembered.toList()}", remembered[1] > 0)
        println("a2 sight check: checks=${checks.toList()} granted=${granted.toList()} remembered=${remembered.toList()}")
    }

    @Test
    fun `K2 knows the set cards, K3 the hand too, no level the deck`() {
        for (k in CpuKnowledgeLevel.values()) {
            val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
            state.turnPlayerIndex = 1; state.turn = 3; state.phase = Phase.MAIN1
            val you = state.players[0]
            val down = monster("裏", 1000, 1000, 0).also { it.faceDown = true; it.position = Position.FACE_DOWN_DEFENSE }
            you.monsterZones[0] = down
            val set = CardInstance(newId(), CardDef(id = "a2-set", name = "伏せ", kind = CardKind.TRAP)).also { it.ownerIndex = 0; it.faceDown = true }
            you.spellTrapZones[0] = set
            val inHand = monster("手札", 500, 500, 0).also { you.hand += it }
            val inDeck = monster("山", 500, 500, 0).also { you.deck += it }
            AiInteraction(state, 1, CpuTuning.NEUTRAL.withKnowledge(CpuKnowledge.forDuel(k, state, 1)))
            assertEquals("$k face-down monster", k >= CpuKnowledgeLevel.K2, CpuSight.knows(state, down, 1))
            assertEquals("$k set card", k >= CpuKnowledgeLevel.K2, CpuSight.knows(state, set, 1))
            assertEquals("$k hand", k >= CpuKnowledgeLevel.K3, CpuSight.knows(state, inHand, 1))
            assertEquals("$k deck", false, CpuSight.knows(state, inDeck, 1))
        }
    }
}
