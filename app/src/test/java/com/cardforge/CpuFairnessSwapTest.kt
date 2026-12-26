package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

/**
 * CPU の打ち方は、CPU の席が知ってはいけないもので変わらない（レビュー b6 の r-cpu-play が作った入れ替えの確かめを、
 * テストに移したもの）。
 *
 * 同じ形の盤面を2通り作る：CPU のカードは同じもの（同じ uid・同じ中身）、人の見えているカードも同じ、人の見えない
 * カード（手札・裏側のモンスター・伏せた魔法罠・デッキ）は同じ uid・同じ場所で中身だけが違う。CPU が1ターン打ち
 * （AiController.playTurn、問い合わせは AiInteraction、人はすべて断る）、CPU の判断（自分のログの行と、すべての答えを
 * uid で）を、人の見えないカードのどれかを CPU が知ってよくなる瞬間（state.mayKnow）まで比べる。
 *
 * 判断の前には、エンジンが CPU に見せた「打てる手」（発動できるカード・召喚できるモンスター・表示形式を変えられるモンスター・
 * 攻撃の見通し）も記録する。問い合わせも、エンジンが出した候補（offer）と CPU の答え（answer）を分けて記録する。最初の食い違いが
 * 「打てる手」・候補・人の行動・ログなら、違いはエンジンの答え（見積もり・人の手札で働く永続効果・問い合わせの候補。エンジンの係の
 * 範囲）か人の側から来ている。CPU の答えのほうで食い違えば、CPU 自身が見えないものを読んだことになり、テストは落ちる。
 *
 * CPU が決めたこと（メインフェイズの1手・攻撃・見送り・ターンの終わりの伏せ。[AiController.onDecision]）も、決めたときに
 * 「cpu …」の行として記録する。食い違いをエンジンの側と数えるのは、両方の世界の最初の食い違う行がどちらもエンジンの行の
 * ときだけ（レビュー b7 の RF-2：見えないカードを読んで攻撃を見送る CPU は、攻撃した世界の「log ATTACK」と、見送った世界の
 * 「legal MAIN2」で食い違い、片方の行だけでエンジンの違いと数えていた）。そのずるを入れた対照（control）がテストにある。
 * CPU の名前のログの行が CPU の行なのは、すぐ前の行が「cpu …」（決めたこと）のときだけ。「answer …」やエンジンの行のあとの
 * ログの行は、CPU が同じに決めたことをエンジンが実行した結果なので、エンジンの行（レビュー d2 の R8-3：効果が動かした人の
 * 見えないカード、戦闘の結果で片方の世界でだけ誘発した効果を、CPU の違いと数えていた）。
 *
 * 相手（人）のターンも確かめる（レビュー b7 の r-cpu-play-3 の R5SwapTest を移したもの）：人の見えている攻撃表示のモンスターが
 * CPU のモンスター（いなければ CPU）を攻撃し、CPU は応答・問い合わせに答える。
 *
 * 大きく回すとき：CPU_SWAP_N=600 CPU_SWAP_OUT=…（ほかの種で：CPU_SWAP_OWN_FIRST=600001 CPU_SWAP_OPP_FIRST=600601） ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.CpuFairnessSwapTest' --rerun
 *
 * 知ってよいことの段階（a2：[CpuKnowledgeLevel]）の確かめも、ここで同じやり方で行う。K1 は相手のデッキの一覧を知っているので、
 * 2つの世界は「同じカードの並べ替え」にする（[Exchange]：人の見えないカードどうしを入れ替える。デッキの一覧は同じ）。
 * 比べるのは、その段階で CPU が知らないカード（K2 なら手札とデッキ、K3 ならデッキ）が知ってよくなる瞬間まで。「知ってよく
 * なる」は、エンジンの決まり（mayKnow）と段階が足すと書いてあるものだけで決める（[allowed]。CPU 自身の答えではない）。CPU の
 * 答え（CpuSight.knows）がそれより多くを知っているとした局面は leaks に数え、どの確かめでも 0 でなければならない（a2 の A2R-4）。
 */
class CpuFairnessSwapTest {

    private class Decline : Interaction {
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = candidates.take(min)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
        override suspend fun confirm(playerIndex: Int, prompt: String) = false
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
    }

    private class Run(val trace: List<String>, val truncatedAt: String?, val leaks: Int = 0, val firstLeak: String? = null)

    /**
     * 段階 [level] の CPU（席1）が、いま [card] を知ってよいと「決まりに書いてある」か。CPU 自身の答え（[CpuSight.knows]）では
     * なく、エンジンの決まり（[GameState.mayKnow]）と、段階が足すと書いてあるもの（K2：人の場の裏側のカード、K3：人の手札も）
     * だけから決める（a2 のレビュー A2R-4：CPU の答えで比べるのをやめると、CPU が途中で知ってしまうずるを「正しく見えた」と
     * 数えて見逃す）。K1 以上の覚えは入れない：覚えは、前にこの決まりで知ってよかったカードしか残さないので、比べるのを
     * やめる（見えないカードのどれかがこの決まりで知ってよくなる）までに、見えないカードを足すことはない。
     */
    private fun allowed(state: GameState, card: CardInstance, level: CpuKnowledgeLevel): Boolean {
        if (state.mayKnow(card, 1)) return true
        val you = state.players[0]
        if (level >= CpuKnowledgeLevel.K2 && (you.monsterZones.any { it === card } || you.spellTrapZones.any { it === card })) return true
        return level >= CpuKnowledgeLevel.K3 && you.hand.any { it === card }
    }

    private inner class Recorder(val state: GameState, hiddenCards: List<CardInstance>, val trace: MutableList<String>, val level: CpuKnowledgeLevel) {
        /** 比べ始めたときに、この段階の CPU が知ってよくない人のカード。 */
        val hidden = hiddenCards.filter { !allowed(state, it, level) }
        var stopped: String? = null
        /** CPU 自身の答え（[CpuSight.knows]）が、決まりにない見えないカードを知っているとした回数と、最初の1つ。 */
        var leaks = 0
        var firstLeak: String? = null
        fun check(where: String) {
            if (stopped != null) return
            val leak = hidden.firstOrNull { CpuSight.knows(state, it, 1) && !allowed(state, it, level) }
            if (leak != null) { leaks++; if (firstLeak == null) firstLeak = "$where: the cpu claims to know ${leak.uid} (${leak.card.name})" }
            val known = hidden.firstOrNull { allowed(state, it, level) }
            if (known != null) stopped = "$where: ${known.uid} became known"
        }
        fun add(s: String) { check(s); if (stopped == null) trace += s }
    }

    private class CpuSide(val inner: AiInteraction, var rec: Recorder) : Interaction {
        private fun ids(l: List<CardInstance>) = l.joinToString(",") { if (it.card.isToken) "token:" + it.card.name else it.uid }
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
            chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())
        // エンジンが出したもの（offer：問い合わせの文と候補）と、CPU の答え（answer）を分けて記録する。
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo): List<CardInstance> {
            rec.add("offer cards ${info.purpose} '$prompt' $min..$max [${ids(candidates)}]")
            val a = inner.chooseCards(playerIndex, prompt, candidates, min, max, info)
            rec.add("answer cards -> [${ids(a)}]")
            return a
        }
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? {
            rec.add("offer zone '$prompt' $freeZones")
            val a = inner.chooseZone(playerIndex, prompt, freeZones); rec.add("answer zone -> $a"); return a
        }
        override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
            rec.add("offer confirm ${info.purpose} '$prompt'")
            val a = inner.confirm(playerIndex, prompt, info); rec.add("answer confirm -> $a"); return a
        }
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = chooseOption(playerIndex, prompt, options, PromptInfo())
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
            rec.add("offer option ${info.purpose} '$prompt' $options")
            val a = inner.chooseOption(playerIndex, prompt, options, info); rec.add("answer option -> $a"); return a
        }
    }

    private class Routed(val human: Interaction, val cpu: Interaction) : Interaction {
        fun of(p: Int) = if (p == 1) cpu else human
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = of(playerIndex).chooseOption(playerIndex, prompt, options, info)
    }

    /** Structure of one position: which definitions go where. Hidden human definitions are passed separately. */
    private class Layout(
        val cpuHand: List<CardDef>, val cpuField: List<Pair<CardDef, Position>>, val cpuSet: List<CardDef>, val cpuDeck: List<CardDef>, val cpuGrave: List<CardDef>,
        val youFaceUp: List<Pair<CardDef, Position>>, val youGrave: List<CardDef>, val youLife: Int, val cpuLife: Int,
        val hiddenCounts: IntArray // hand, faceDownMonsters, setST, deck
    )

    /**
     * エンジンが CPU に見せている「打てる手」：発動できるカード、手札のモンスターごとの通常召喚（表・セット）、表示形式を
     * 変えられるモンスター、バトルフェイズなら攻撃の見通し（CPU から見える分）。CPU はこれとエンジンの外の「もしも」の
     * 盤面だけで決める。
     */
    private fun legal(engine: GameEngine, state: GameState): String {
        val cpu = state.players[1]
        if (state.finished || state.turnPlayerIndex != 1) return "legal (not the cpu's turn)"
        val parts = ArrayList<String>()
        // トークンの uid は作るたびに変わる（newId）。名前で書く。
        fun id(c: CardInstance) = if (c.card.isToken) "token:" + c.card.name else c.uid
        parts += "act=" + engine.activatableCards(cpu).joinToString(",") { id(it) }
        parts += "summon=" + cpu.hand.filter { it.card.kind == CardKind.MONSTER }.joinToString(",") {
            "${id(it)}:${engine.canNormalSummon(it, cpu, false)}/${engine.canNormalSummon(it, cpu, true)}"
        }
        parts += "turn=" + cpu.monsters.filter { engine.canChangePosition(it, cpu) }.joinToString(",") { id(it) }
        if (state.phase == Phase.BATTLE) {
            parts += "strike=" + cpu.monsters.filter { engine.canStartAttack(it) }.joinToString(";") { a ->
                (listOf<CardInstance?>(null) + engine.attackTargets()).joinToString(",") { t ->
                    when (val p = engine.previewAttack(a, t, viewer = 1)) {
                        is AttackPreview.Battle -> "${p.result.outcome}:${p.result.damage}:${p.result.destroyed.joinToString("+") { id(it) }}"
                        else -> p::class.simpleName ?: "?"
                    }
                }
            }
        }
        return "legal ${state.phase} " + parts.joinToString(" ")
    }

    /**
     * 対照のための、わざと不公平な CPU（レビュー b7 の RF-2 の control 1・2 を、CPU の席の側で再現したもの）。CPU の席の
     * 間の置き方（pacer）が、人の手札に罠があるかを覗き、あればフェイズを進めてしまう：[SKIP_MAIN1] はメインフェイズ1を
     * 何もせずに、[SKIP_BATTLE] はバトルフェイズを攻撃せずに終える。
     */
    private enum class Cheat { SKIP_MAIN1, SKIP_BATTLE }

    /** これまでに打った局面で、CPU が深く読んだ判断の数（d1。深い読みが本当に動いたかの確かめに使う）。 */
    private var deepDecisions = 0L

    private fun play(
        lib: Library, lay: Layout, hidden: List<List<CardDef>>, seed: Long, oppTurn: Boolean = false, cheat: Cheat? = null,
        tuning: CpuTuning = CpuTuning.NEUTRAL,
        /** 深い読み（d1）の写しで、相手の見えないカードを代わりにしない（対照のずる：[AiController.peekInRollouts]）。 */
        peek: Boolean = false,
        /** CPU が知ってよいことの段階（a2）。相手のデッキの一覧は、この局面の人のカード全部から作る。 */
        level: CpuKnowledgeLevel = CpuKnowledgeLevel.K0
    ): Run {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.tokenDefs = lib.cards.filter { it.isToken }
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.DRAW
        val you = state.players[0]; val cpu = state.players[1]
        var k = 0
        fun inst(def: CardDef, p: PlayerState, tag: String) = CardInstance("$tag-${k++}", def).also { it.ownerIndex = p.index }
        lay.cpuHand.forEach { cpu.hand += inst(it, cpu, "c") }
        lay.cpuField.forEachIndexed { i, (d, pos) -> val m = inst(d, cpu, "c"); cpu.monsterZones[i] = m; if (pos == Position.FACE_DOWN_DEFENSE) { m.faceDown = true; m.position = pos; m.setOnTurn = 2 } else { m.position = pos }; m.summonedOnTurn = 2 }
        lay.cpuSet.forEachIndexed { i, d -> cpu.spellTrapZones[i] = inst(d, cpu, "c").also { it.faceDown = true; it.setOnTurn = 2 } }
        lay.cpuDeck.forEach { cpu.deck += inst(it, cpu, "c") }
        lay.cpuGrave.forEach { cpu.graveyard += inst(it, cpu, "c") }
        lay.youFaceUp.forEachIndexed { i, (d, pos) -> val m = inst(d, you, "y"); you.monsterZones[i] = m; m.position = pos; m.summonedOnTurn = 1 }
        lay.youGrave.forEach { you.graveyard += inst(it, you, "y") }
        val hiddenInst = ArrayList<CardInstance>()
        hidden[0].forEach { d -> you.hand += inst(d, you, "h").also { hiddenInst += it } }
        hidden[1].forEachIndexed { i, d -> val m = inst(d, you, "h"); you.monsterZones[lay.youFaceUp.size + i] = m; m.faceDown = true; m.position = Position.FACE_DOWN_DEFENSE; m.setOnTurn = 1; m.summonedOnTurn = 1; hiddenInst += m }
        hidden[2].forEachIndexed { i, d -> you.spellTrapZones[i] = inst(d, you, "h").also { it.faceDown = true; it.setOnTurn = 1; hiddenInst += it } }
        hidden[3].forEach { d -> you.deck += inst(d, you, "h").also { hiddenInst += it } }
        you.life = lay.youLife; cpu.life = lay.cpuLife

        val trace = ArrayList<String>()
        @Suppress("NAME_SHADOWING")
        val tuning = if (level == CpuKnowledgeLevel.K0) tuning else tuning.withKnowledge(CpuKnowledge.forDuel(level, state, 1))
        // 比べるのは、この段階の CPU が知らない人のカード（K2 なら手札とデッキ、K3 ならデッキ）が知ってよくなるまで（[allowed]）。
        val rec = Recorder(state, hiddenInst, trace, level)
        val cpuSide = CpuSide(AiInteraction(state, 1, tuning), rec)
        val engine = GameEngine(state, Routed(Decline(), cpuSide), kotlin.random.Random(seed))
        if (oppTurn) return playOpponentTurn(state, engine, rec, trace)
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) {
                if (entry.turn != 4) return
                // The CPU's own lines, with card names replaced by uids (hidden human cards may not be named anyway),
                // then what the engine lets the CPU do next.
                if (entry.actor == 1) {
                    rec.add("log ${entry.kind} ${entry.cards.joinToString(",") { if (it.card.card.isToken) "token:" + it.card.card.name else it.card.uid }}")
                    rec.add(legal(engine, state))
                } else rec.check("log of the human")
            }
        }
        runBlocking {
            engine.advancePhase() // DRAW -> MAIN1
            rec.add(legal(engine, state))
            try {
                // 見える手のあとごとに（フェイズを進めたあとも）、エンジンが見せている打てる手を記録する。
                var firstPause = true
                val ai = AiController(engine, 1, tuning = tuning, pacer = {
                    rec.add(legal(engine, state))
                    // 対照のずる：フェイズを終えるのは CPU の1手と同じく見える手なので、そのあとの打てる手も記録する。
                    val peeked = cheat != null && you.hand.any { it.card.kind == CardKind.TRAP }
                    if (peeked && ((cheat == Cheat.SKIP_MAIN1 && firstPause && state.phase == Phase.MAIN1) ||
                            (cheat == Cheat.SKIP_BATTLE && state.phase == Phase.BATTLE))
                    ) {
                        engine.advancePhase()
                        rec.add(legal(engine, state))
                    }
                    firstPause = false
                })
                ai.peekInRollouts = peek
                // CPU が決めたこと（打つ手・攻撃・見送り）を、決めたときに記録する。
                ai.onDecision = { what, cards ->
                    rec.add("cpu $what " + cards.joinToString(",") { c -> c?.let { if (it.card.isToken) "token:" + it.card.name else it.uid } ?: "direct" })
                }
                try {
                    ai.playTurn()
                } finally {
                    deepDecisions += ai.deepStats.decisions
                }
            } catch (t: Throwable) {
                trace += "exception ${t::class.simpleName}"
            }
        }
        state.listener = null
        return Run(trace, rec.stopped, rec.leaks, rec.firstLeak)
    }

    /**
     * 人のターン（ターン5）：人の見えている攻撃表示のモンスターが、攻撃できるものから順に CPU のモンスター（攻撃できる相手の
     * 最初のもの。いなければ直接攻撃）を攻撃する。人はほかに何もしない（[Decline]）。CPU は応答と問い合わせに答える。
     */
    private fun playOpponentTurn(state: GameState, engine: GameEngine, rec: Recorder, trace: MutableList<String>): Run {
        val you = state.players[0]
        state.turnPlayerIndex = 0; state.turn = 5; state.phase = Phase.DRAW
        state.listener = object : GameStateListener {
            override fun logged(entry: LogEntry) {
                if (entry.turn != 5) return
                if (entry.actor == 1) rec.add("log ${entry.kind} ${entry.cards.joinToString(",") { if (it.card.card.isToken) "token:" + it.card.card.name else it.card.uid }}")
                else rec.check("log of the human")
            }
        }
        runBlocking {
            try {
                engine.advancePhase() // DRAW -> MAIN1
                while (state.phase != Phase.BATTLE && !state.finished && state.turnPlayerIndex == 0) engine.advancePhase()
                var guard = 0
                while (!state.finished && state.phase == Phase.BATTLE && state.turnPlayerIndex == 0 && guard++ < 6) {
                    val a = you.monsters.firstOrNull { engine.canStartAttack(it) } ?: break
                    val t = engine.attackTargets().firstOrNull { state.ownerIndexOf(it) == 1 }
                    if (t == null && !engine.canAttackDirectlyWith(a)) break
                    rec.add("human attacks ${a.uid} -> ${t?.uid}")
                    engine.declareAttack(a, t)
                }
                if (!state.finished && state.turnPlayerIndex == 0) engine.endTurnImmediately()
            } catch (t: Throwable) {
                trace += "exception ${t::class.simpleName}"
            }
        }
        state.listener = null
        return Run(trace, rec.stopped, rec.leaks, rec.firstLeak)
    }

    /** [mixed]：[aiDiff] のうち、片方の世界ではエンジンの行、もう片方では CPU の行で食い違ったもの（打つ・見送るの違い）。 */
    /** [leaks]：CPU 自身の答え（[CpuSight.knows]）が、決まり（[allowed]）にない見えないカードを知っているとした局面の数（a2 の A2R-4）。 */
    private class Tally(val compared: Int, val same: Int, val engineDiff: Int, val aiDiff: Int, val mixed: Int, val truncated: Int, val reports: List<String>,
        val leaks: Int = 0)

    /**
     * 2つ目の世界の作り方（a2）。null なら、人の見えないカードを新しく引き直す（いままでの確かめ）。ほかは1つ目の世界の
     * 見えないカードの並べ替え（デッキの一覧は同じ）：[ALL] は手札・裏側のモンスター（モンスターだけ）・伏せた魔法罠（魔法・罠だけ）・
     * デッキの間で、[HAND_DECK] は手札とデッキの間で、[DECK] はデッキの並びだけ。
     */
    private enum class Exchange { ALL, HAND_DECK, DECK }

    private fun exchanged(h: List<List<CardDef>>, mode: Exchange, r: kotlin.random.Random): List<List<CardDef>> = when (mode) {
        Exchange.DECK -> listOf(h[0], h[1], h[2], h[3].shuffled(r))
        Exchange.HAND_DECK -> (h[0] + h[3]).shuffled(r).let { pool -> listOf(pool.take(h[0].size), h[1], h[2], pool.drop(h[0].size)) }
        Exchange.ALL -> {
            val pool = (h[0] + h[1] + h[2] + h[3]).shuffled(r).toMutableList()
            fun take(n: Int, fits: (CardDef) -> Boolean) = List(n) { pool.removeAt(pool.indexOfFirst(fits)) }
            val monsters = take(h[1].size) { it.kind == CardKind.MONSTER }
            val sets = take(h[2].size) { it.kind != CardKind.MONSTER }
            listOf(pool.take(h[0].size), monsters, sets, pool.drop(h[0].size))
        }
    }

    private fun runSwap(
        n: Int, firstSeed: Long, oppTurn: Boolean = false, cheat: Cheat? = null,
        /** 学んだ CPU で確かめるときの調整値（a1）。ライブラリごとに作る。 */
        tuningFor: (Library) -> CpuTuning = { CpuTuning.NEUTRAL },
        peek: Boolean = false,
        /** CPU が知ってよいことの段階と、2つ目の世界の作り方（a2）。 */
        level: CpuKnowledgeLevel = CpuKnowledgeLevel.K0,
        exchange: Exchange? = null,
        /**
         * この種の局面だけを打つ（null なら全部）。山札の組は全部を打つときと同じ作り方（最初の種と、何番目の局面か）なので、
         * 大きく回したときに見つかった局面を、そのまま打ち直せる。CPU_SWAP_ONLY_SEEDS（種を「,」で）でも指定できる。
         */
        only: Set<Long>? = System.getenv("CPU_SWAP_ONLY_SEEDS")?.split(",")?.mapNotNull { it.trim().toLongOrNull() }?.toSet()
    ): Tally {
        val base = RgCardGen.base()
        var same = 0; var engineDiff = 0; var aiDiff = 0; var mixed = 0; var truncated = 0; var compared = 0; var leaks = 0
        val reports = ArrayList<String>()
        var poolSet = -1L
        var pool: Pair<Library, List<CardDef>>? = null
        // CPU_SWAP_DEBUG（種を「,」で）：その種の局面の、両方の世界の記録を全部書き出す。
        val debugSeeds = System.getenv("CPU_SWAP_DEBUG")?.split(",")?.mapNotNull { it.trim().toLongOrNull() }?.toSet().orEmpty()
        for (i in 0 until n) {
            val seed = firstSeed + i
            if (only != null && seed !in only) continue
            val set = i / 50L
            if (set != poolSet) { pool = RgDecks.pool(firstSeed * 10 + set, base, 40); poolSet = set }
            val (lib, made) = pool!!
            val rng = kotlin.random.Random(seed)
            val starters = lib.cards.filter { !it.isToken && !it.id.startsWith("rg-") }
            val all = starters + made
            fun any() = all[rng.nextInt(all.size)]
            fun monster() = all.filter { it.kind == CardKind.MONSTER }.let { it[rng.nextInt(it.size)] }
            fun st() = all.filter { it.kind != CardKind.MONSTER }.let { it[rng.nextInt(it.size)] }
            val lay = Layout(
                cpuHand = List(rng.nextInt(2, 6)) { any() },
                cpuField = List(rng.nextInt(0, 3)) { monster() to listOf(Position.ATTACK, Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)[rng.nextInt(4)] },
                cpuSet = List(rng.nextInt(0, 3)) { st() },
                cpuDeck = List(8) { any() },
                cpuGrave = List(rng.nextInt(0, 4)) { any() },
                youFaceUp = List(if (oppTurn) rng.nextInt(1, 4) else rng.nextInt(0, 2)) { monster() to Position.ATTACK },
                youGrave = List(rng.nextInt(0, 3)) { any() },
                youLife = listOf(8000, 4000, 2000, 1000)[rng.nextInt(4)],
                cpuLife = listOf(8000, 4000, 1000)[rng.nextInt(3)],
                hiddenCounts = intArrayOf(rng.nextInt(0, 5), rng.nextInt(0, 3), rng.nextInt(0, 3), 8)
            )
            fun hiddenSet(r: kotlin.random.Random) = listOf(
                List(lay.hiddenCounts[0]) { all[r.nextInt(all.size)] },
                List(lay.hiddenCounts[1]) { all.filter { it.kind == CardKind.MONSTER }.let { m -> m[r.nextInt(m.size)] } },
                List(lay.hiddenCounts[2]) { all.filter { it.kind != CardKind.MONSTER }.let { m -> m[r.nextInt(m.size)] } },
                List(lay.hiddenCounts[3]) { all[r.nextInt(all.size)] }
            )
            val tuning = tuningFor(lib)
            val hiddenA = hiddenSet(kotlin.random.Random(seed * 3 + 1))
            val hiddenB = exchange?.let { exchanged(hiddenA, it, kotlin.random.Random(seed * 3 + 2)) } ?: hiddenSet(kotlin.random.Random(seed * 3 + 2))
            val a = play(lib, lay, hiddenA, seed, oppTurn, cheat, tuning, peek = peek, level = level)
            val b = play(lib, lay, hiddenB, seed, oppTurn, cheat, tuning, peek = peek, level = level)
            if (seed in debugSeeds) {
                println("SEED $seed\nA:\n  " + a.trace.joinToString("\n  ") + "\nB:\n  " + b.trace.joinToString("\n  "))
            }
            compared++
            if (a.leaks > 0 || b.leaks > 0) {
                leaks++
                if (reports.size < 40) reports += "seed=$seed LEAK: ${a.firstLeak ?: b.firstLeak}"
            }
            if (a.truncatedAt != null || b.truncatedAt != null) truncated++
            val m = minOf(a.trace.size, b.trace.size)
            // Compare up to the shorter truncated trace; a truncated run may be shorter because a hidden card became known.
            val firstDiff = (0 until m).firstOrNull { a.trace[it] != b.trace[it] }
                ?: if (a.truncatedAt == null && b.truncatedAt == null && a.trace.size != b.trace.size) m else null
            if (firstDiff == null) { same++; continue }
            val atA = a.trace.getOrNull(firstDiff).orEmpty()
            val atB = b.trace.getOrNull(firstDiff).orEmpty()
            // エンジンか人の側から来る食い違い：打てる手・問い合わせの候補・人の攻撃。「cpu …」（決めたこと）と「answer …」は
            // CPU の側。CPU の名前のログの行は、自分のターンなら、すぐ前の行（両方の世界で同じ）が「cpu …」のときだけ CPU の側：
            // 決めたことの記録（手の種類とカード）に手の細部（表か裏か、など）は全部は入っておらず、細部の違いはその手の最初の
            // ログの行で見える。すぐ前が「answer …」（答えは選んだものを全部書いている）かエンジンの行なら、CPU の判断はそこまで
            // 同じで、ログの行の違いは、同じ判断をエンジンが見えないカードの違う世界で実行した結果（効果が人の見えないカードを
            // 動かす、戦闘の結果で誘発する効果が片方の世界でだけ発動する、置いたカードの違いでエンジンが書き添えを残す、など。
            // レビュー d2 の R8-3）。人のターンの CPU は問い合わせに答えるだけなので、そこまでの答えが同じならログの違いは
            // エンジン（戦闘の結果など）か人の側。
            val before = if (firstDiff > 0) a.trace[firstDiff - 1] else ""
            fun engineSide(line: String) = line.startsWith("legal") || line.startsWith("offer") || line.startsWith("human") ||
                (line.startsWith("log") && (oppTurn || !before.startsWith("cpu ")))
            // エンジンの側と数えるのは、両方の行がエンジンの行のときだけ（片方の記録が終わっていれば、続くほうの行で決める）。
            // 片方だけで決めると、見えないカードを読んで打つのをやめた CPU の世界ではエンジンの行が先に来て、ずるを見逃す（RF-2）。
            val engineA = atA.isEmpty() || engineSide(atA)
            val engineB = atB.isEmpty() || engineSide(atB)
            val byEngine = engineA && engineB
            val oneSided = !byEngine && (engineA || engineB)
            if (byEngine) engineDiff++ else aiDiff++
            if (oneSided) mixed++
            if (reports.size < 40) reports += "seed=$seed ${if (byEngine) "ENGINE answer differs" else if (oneSided) "AI decision differs (engine line vs cpu line)" else "AI decision differs"} at #$firstDiff:\n" +
                "   A: $atA\n   B: $atB\n   truncated A=${a.truncatedAt} B=${b.truncatedAt}"
        }
        return Tally(compared, same, engineDiff, aiDiff, mixed, truncated, reports, leaks)
    }

    /**
     * 決めた種の 150 局面。CPU 自身の判断は、人の見えないカードで変わらない。エンジンの答え（打てる手）の違いは数えるが、
     * このテストでは確かめない（エンジンの係の範囲：エンジンの見積もりの公平さは BlindSwapPropertyTest が見る）。
     */
    @org.junit.Test
    fun `the cpu's own decisions do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 150
        val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L)
        val text = "positions=${t.compared} same=${t.same} differences: engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed}) " +
            "(truncated by a legit reveal: ${t.truncated}) leaks=${t.leaks}\n" + t.reports.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File(it).writeText(text) }
        assertEquals(text, 0, t.aiDiff)
        assertEquals(text, 0, t.leaks)
    }

    /**
     * 決めた種の 150 局面の、人のターン。人の見えているモンスターが攻撃し、CPU が応答・問い合わせに答える。CPU の答えは、
     * 人の見えないカードで変わらない（問い合わせの候補の違いは、エンジンの答えとして数える）。
     */
    @org.junit.Test
    fun `the cpu's answers in the human's turn do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 150
        val t = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true)
        val text = "positions=${t.compared} same=${t.same} differences: engine-or-human=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed}) " +
            "(truncated by a legit reveal: ${t.truncated}) leaks=${t.leaks}\n" + t.reports.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.opp").writeText(text) }
        assertEquals(text, 0, t.aiDiff)
        assertEquals(text, 0, t.leaks)
    }

    /**
     * 学んだ CPU（a1）。ライブラリの全部のカード（人の見えないカードも）に、大きな学んだ値を付け、重みも変えた CPU。学んだ
     * 値は CPU が知ってよいカードにだけ使うので、見えないカードを入れ替えても、CPU の判断は変わらない。学習で付く値より
     * 大きく、全部のカードに付けてあるので、見えないカードの値を少しでも読めば違いが出る。
     */
    private fun learned(lib: Library): CpuTuning = CpuTuning(
        CpuWeights(incoming = 0.6, monster = 1.15, handCard = 420.0, minGain = 40.0, negateAt = 600.0, trapHold = 650.0),
        lib.cards.associate { c ->
            val r = kotlin.random.Random(c.id.hashCode())
            c.id to CpuCardValue(r.nextDouble(-900.0, 900.0), r.nextDouble(-500.0, 500.0))
        }
    )

    @org.junit.Test
    fun `with learned values the cpu's own decisions still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 100
        val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, tuningFor = ::learned)
        val text = "learned: positions=${t.compared} same=${t.same} differences: engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed}) " +
            "(truncated by a legit reveal: ${t.truncated}) leaks=${t.leaks}\n" + t.reports.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.learned").writeText(text) }
        assertEquals(text, 0, t.aiDiff)
        assertEquals(text, 0, t.leaks)
    }

    @org.junit.Test
    fun `with learned values the cpu's answers in the human's turn still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 100
        val t = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true, tuningFor = ::learned)
        val text = "learned: positions=${t.compared} same=${t.same} differences: engine-or-human=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed}) " +
            "(truncated by a legit reveal: ${t.truncated}) leaks=${t.leaks}\n" + t.reports.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.learned.opp").writeText(text) }
        assertEquals(text, 0, t.aiDiff)
        assertEquals(text, 0, t.leaks)
    }

    // ---- 速い CPU（f1）：対戦の中の覚えと、このターンに勝てるかの確かめ ------------------------------------------------

    /**
     * 対戦の中の覚え（CpuMoveMemory.kt）の守りを全部入れ、いちばん効きやすくした CPU（1回試して上がらなかった手は試さない。
     * 勝負どころの守りは相手のライフ 3000 から、試し直しは2回ごと、ほかの守りも全部）と、このターンに勝てるかの確かめ（上限 6、よく掛かる
     * 小さな手間の固い上限 6 万回）と、学んだ値（[learned]）と、デッキの残りの差（t1：[com.cardforge.game.CpuFocus]）。覚えるのは CPU 自身の「もしも」の上がり幅と、
     * 相手のライフ・表側のモンスターの攻撃力・領域の枚数・知ってよいカードの上のカウンターだけ。確かめが
     * 読むのは自分のカード・相手のライフ・相手の場の見えていることと、いつもの「もしも」だけ。デッキの残りの差が読むのはデッキの
     * 枚数とターンの番と、盤面の点数の打点の見積もりだけ。見えないカードを入れ替えても、判断は変わらない。
     */
    private fun fast(lib: Library): CpuTuning = learned(lib).copy(
        memory = com.cardforge.game.CpuMemoryRule(tries = 1, finisher = true, ownMonsters = true, lowLife = true, threat = true, threatDrop = true,
            turningLife = 3000, retryGap = 2, counts = true, reach = true, choices = true),
        lethal = com.cardforge.game.CpuLethalRule(cap = 6, work = 60_000L),
        focus = com.cardforge.game.CpuFocus(deckRace = 600.0)
    )

    /** 製品の組み立てそのもの（[com.cardforge.game.CpuProduct.compose]）に、学んだ値。 */
    private fun product(lib: Library): CpuTuning = com.cardforge.game.CpuProduct.compose(learned(lib))

    @org.junit.Test
    fun `with the memory and the win-this-turn check the cpu's own decisions still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 100
        for ((label, f) in listOf("fast" to ::fast, "product" to ::product)) {
            val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, tuningFor = f)
            val text = swapText(label, t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.$label").writeText(text) }
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
        }
    }

    @org.junit.Test
    fun `with the memory and the win-this-turn check the cpu's answers in the human's turn still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 100
        for ((label, f) in listOf("fast" to ::fast, "product" to ::product)) {
            val t = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true, tuningFor = f)
            val text = swapText(label, t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.$label.opp").writeText(text) }
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
        }
    }

    // ---- ターンの山場だけ深く読む（t1 の T3、o1）------------------------------------------------------------------------

    /**
     * 製品の組み立て（[product]：覚え・デッキの残りの差・学んだ値）に、ターンの山場の読み（[com.cardforge.game.CpuFocus.turning]）を
     * 載せた CPU。[name] が "attacks" なら t1 の手順 A（迷う攻撃だけを [CpuDepth.BATTLE] で読む、固い上限 20 万回）、"tight" なら
     * メインフェイズと攻撃の両方を [CpuDepth.LIGHT] で、固い上限がよく掛かる小さな手間（5 万回）と広い差（400：よく出る）で読む。
     * "all" は、スイッチを全部入れた CPU：覚えの守りを全部入れていちばん効きやすくし、このターンに勝てるかの確かめと
     * デッキの残りの差と学んだ値を入れた [fast] に、"tight" の読み。
     * 印は CPU 自身の1手先読みの点数だけから決め、読みは写しの盤面（人の見えないカードは中身の無い代わりのカード）だけで打つので、
     * 見えないカードを入れ替えても、CPU の判断は変わらない（打ち切った読みは使わない）。
     */
    private fun turningFor(name: String): (Library) -> CpuTuning = { lib ->
        val turning = when (name) {
            "attacks" -> com.cardforge.game.CpuTurning(setOf(com.cardforge.game.TurningSign.CLOSE), CpuDepth.BATTLE.copy(turnWork = 200_000L, decisionWork = 200_000L))
            else -> com.cardforge.game.CpuTurning(setOf(com.cardforge.game.TurningSign.CLOSE), CpuDepth.LIGHT.copy(turnWork = 50_000L, decisionWork = 50_000L), closeMargin = 400.0)
        }
        (if (name == "all") fast(lib) else product(lib)).let { t -> t.copy(focus = t.focus.copy(turning = turning)) }
    }

    @org.junit.Test
    fun `with turning-point reading the cpu's own decisions still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_DEEP_N")?.toIntOrNull() ?: 60
        for (name in listOf("attacks", "tight", "all")) {
            val before = deepDecisions
            val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, tuningFor = turningFor(name))
            val text = swapText("turning $name deepDecisions=${deepDecisions - before}", t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.turning-$name").writeText(text) }
            println(text.lineSequence().first())
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
            assertTrue("$name: the turning-point reading read no decision: $text", deepDecisions - before > 0)
        }
    }

    @org.junit.Test
    fun `with turning-point reading the cpu's answers in the human's turn still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_DEEP_N")?.toIntOrNull() ?: 60
        for (name in listOf("attacks", "tight", "all")) {
            val t = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true, tuningFor = turningFor(name))
            val text = swapText("turning $name", t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.turning-$name.opp").writeText(text) }
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
        }
    }

    // ---- 設定の「CPU の読み」の段と読みの候補（d2）-------------------------------------------------------------------------

    /**
     * 読みの候補の全部（game/CpuReadingPlans.kt：深く読まない F、A・A-all・B・B-all・C-hard・S。設定の3つの段はこのどれか）を、
     * 製品の組み立て（[product]：覚え・確かめ・デッキの残りの差・学んだ値）に載せた CPU。局面の数は CPU_SWAP_PLAN_N（既定 40）。
     */
    private fun planFor(plan: com.cardforge.game.CpuReadingPlan): (Library) -> CpuTuning = { lib -> plan.applyTo(product(lib)) }

    /** 確かめる候補。CPU_SWAP_PLAN_ONLY（候補の名前を「,」で）があれば、その候補だけ（調べるとき用。ふだんの組では全部）。 */
    private fun plansToCheck(): List<com.cardforge.game.CpuReadingPlan> {
        val only = System.getenv("CPU_SWAP_PLAN_ONLY")?.split(",")?.map { it.trim() }?.toSet()
        return com.cardforge.game.CpuReadingPlans.ALL.filter { only == null || it.name in only }
    }

    @org.junit.Test
    fun `at every reading level and candidate the cpu's own decisions still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_PLAN_N")?.toIntOrNull() ?: 40
        val levels = listOf(com.cardforge.game.CpuProduct.READING_FAST, com.cardforge.game.CpuProduct.READING_NORMAL, com.cardforge.game.CpuProduct.READING_DEEP)
        for (level in levels) assertTrue(level.name, level in com.cardforge.game.CpuReadingPlans.ALL)
        for (plan in plansToCheck()) {
            val before = deepDecisions
            val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, tuningFor = planFor(plan))
            val text = swapText("reading ${plan.name}${if (plan in levels) " (level)" else ""} deepDecisions=${deepDecisions - before}", t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.plan-${plan.name}").writeText(text) }
            println(text.lineSequence().first())
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
            if (plan.turning != null) assertTrue("${plan.name}: the reading read no decision: $text", deepDecisions - before > 0)
        }
    }

    @org.junit.Test
    fun `at every reading level and candidate the cpu's answers in the human's turn still do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_PLAN_N")?.toIntOrNull() ?: 40
        for (plan in plansToCheck()) {
            val t = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true, tuningFor = planFor(plan))
            val text = swapText("reading ${plan.name}", t)
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.plan-${plan.name}.opp").writeText(text) }
            println(text.lineSequence().first())
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
        }
    }

    /**
     * 食い違いの数え方の確かめ（レビュー d2 の R8-3）。1,000 局面で回したときに、はやい・ふつう・S のどれでも「CPU の違い」と
     * 数えられていた局面（最初の種 94,610,001）。どれも CPU の判断（「cpu …」と「answer …」の行）は両方の世界で同じで、最初に
     * 食い違うのは、エンジンが CPU の名前で書いたログの行：CPU の効果が人の見えない手札のどれを動かしたか（94,610,566）、戦闘の
     * 結果で CPU のカードの効果が片方の世界でだけ発動したか（94,610,958・94,610,975）。いまの数え方では、エンジンの側。山札の組も
     * 大きく回したときと同じ作り方で打ち直す。
     */
    @org.junit.Test
    fun `log lines the engine writes under the cpu's name after the same decisions count as the engine's`() {
        val first = 94_610_001L
        val cases = setOf(94_610_566L, 94_610_958L, 94_610_975L)
        val texts = ArrayList<String>()
        var differing = 0
        for (plan in listOf(com.cardforge.game.CpuReadingPlans.F, com.cardforge.game.CpuReadingPlans.B, com.cardforge.game.CpuReadingPlans.S)) {
            val t = runSwap((cases.max() - first + 1).toInt(), first, tuningFor = planFor(plan), only = cases)
            val text = swapText("engine lines ${plan.name}", t)
            texts += text
            assertEquals(text, cases.size, t.compared)
            assertEquals(text, 0, t.aiDiff)
            assertEquals(text, 0, t.leaks)
            differing += t.engineDiff
        }
        // 意味のある確かめか：局面は本当に食い違う（どれも同じになったら、この確かめは数え方を見ていない）。
        assertTrue(texts.joinToString("\n"), differing >= 3)
    }

    // ---- 知ってよいことの段階（a2） ----------------------------------------------------------------------------------

    private fun swapText(label: String, t: Tally) = "$label: positions=${t.compared} same=${t.same} differences: engine-or-human=${t.engineDiff} " +
        "ai-only=${t.aiDiff} (mixed=${t.mixed}) (truncated by a legit reveal: ${t.truncated}) leaks=${t.leaks}\n" + t.reports.joinToString("\n")

    /**
     * K1（人と同じ：デッキの一覧と数え上げ）は、どれがどれかを知らない。人の見えないカードどうしを入れ替えても（デッキの一覧は
     * 同じ）、CPU の判断は1つも変わらない。自分のターンと人のターン。
     */
    @org.junit.Test
    fun `K1 - exchanging the human's hidden cards changes none of the cpu's decisions`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 100
        val own = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, level = CpuKnowledgeLevel.K1, exchange = Exchange.ALL)
        val opp = runSwap(n, System.getenv("CPU_SWAP_OPP_FIRST")?.toLongOrNull() ?: 600001L, oppTurn = true, level = CpuKnowledgeLevel.K1, exchange = Exchange.ALL)
        val text = swapText("K1 own turn", own) + "\n" + swapText("K1 human's turn", opp)
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.k1").writeText(text) }
        assertEquals(text, 0, own.aiDiff)
        assertEquals(text, 0, opp.aiDiff)
        assertEquals(text, 0, own.leaks + opp.leaks)
    }

    /**
     * 対照（K1・入れ替えの世界）：人の手札に罠があるとバトルフェイズを攻撃せずに終える、ずるい CPU は、やはり見つかる。入れ替えの
     * 世界では、手札の罠が片方の世界にだけあることが新しく引き直す世界より少ない（50 局面で 10 ほど）ので、局面を倍にする。
     */
    @org.junit.Test
    fun `K1 control - a cpu that peeks at the human's hand is still caught with exchanged hidden cards`() {
        val t = runSwap(2 * CONTROL_N, 300001L, cheat = Cheat.SKIP_BATTLE, level = CpuKnowledgeLevel.K1, exchange = Exchange.ALL)
        val text = swapText("K1 control SKIP_BATTLE", t)
        println(text)
        assertCaught(t, text)
    }

    /** K2（伏せが見える）は、人の手札に反応しない：手札とデッキのカードを入れ替えても、CPU の判断は変わらない。 */
    @org.junit.Test
    fun `K2 - exchanging the human's hand and deck cards changes none of the cpu's decisions`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 60
        val own = runSwap(n, 300001L, level = CpuKnowledgeLevel.K2, exchange = Exchange.HAND_DECK)
        val opp = runSwap(n, 600001L, oppTurn = true, level = CpuKnowledgeLevel.K2, exchange = Exchange.HAND_DECK)
        val text = swapText("K2 own turn", own) + "\n" + swapText("K2 human's turn", opp)
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.k2").writeText(text) }
        assertEquals(text, 0, own.aiDiff)
        assertEquals(text, 0, opp.aiDiff)
        assertEquals(text, 0, own.leaks + opp.leaks)
    }

    /** どの段階も、人のデッキの並びに反応しない（K3 は手札まで知っているが、デッキの並びは知らない）。 */
    @org.junit.Test
    fun `no knowledge level reacts to the order of the human's deck`() {
        val n = System.getenv("CPU_SWAP_N")?.toIntOrNull() ?: 30
        val texts = ArrayList<String>()
        val diffs = ArrayList<Int>()
        for (k in CpuKnowledgeLevel.values()) {
            val own = runSwap(n, 300001L, level = k, exchange = Exchange.DECK)
            val opp = runSwap(n, 600001L, oppTurn = true, level = k, exchange = Exchange.DECK)
            texts += swapText("$k deck order, own turn", own); texts += swapText("$k deck order, human's turn", opp)
            diffs += own.aiDiff; diffs += opp.aiDiff; diffs += own.leaks; diffs += opp.leaks
        }
        val text = texts.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.deck").writeText(text) }
        assertEquals(text, List(diffs.size) { 0 }, diffs)
    }

    /**
     * 深く読む CPU（d1）。ターンの残りと人の次のターンを「もしも」の盤面で打って比べるが、その盤面では人の見えないカードは中身の
     * 無い代わりのカードで、人の手も、人の見えているカードと決まった見込みでしか打たない。見えないカードを入れ替えても、CPU の
     * 判断は変わらない。確かめるのは決めた設定の3つ（[CpuDepth.LIGHT]・攻撃だけの [CpuDepth.BATTLE]・[CpuDepth.STRONG]）と、
     * 人の次のターンまで読むもの（plies 2：人の手を、見えているカードと見込みのモンスターで打つ道）（レビュー d1 の D1-R7）。
     * 深く読む CPU はいまの CPU より重いので、既定の局面の数は少ない（CPU_SWAP_DEEP_N で増やす）。
     * 人のターンの CPU は問い合わせに答えるだけで、答え方は深さで変わらない（[AiInteraction] は深く読まない）ので、ここでは見ない。
     */
    @org.junit.Test
    fun `the deep cpu's own decisions do not depend on the human's hidden cards`() {
        val n = System.getenv("CPU_SWAP_DEEP_N")?.toIntOrNull() ?: 60
        val depths = listOf(
            "LIGHT" to CpuDepth.LIGHT, "BATTLE" to CpuDepth.BATTLE, "STRONG" to CpuDepth.STRONG,
            "plies2" to CpuDepth.LIGHT.copy(plies = 2)
        )
        for ((name, depth) in depths) {
            val t = runSwap(n, System.getenv("CPU_SWAP_OWN_FIRST")?.toLongOrNull() ?: 300001L, tuningFor = { CpuTuning(depth = depth) })
            val text = "deep $name: positions=${t.compared} same=${t.same} differences: engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed}) " +
                "(truncated by a legit reveal: ${t.truncated})\n" + t.reports.joinToString("\n")
            System.getenv("CPU_SWAP_OUT")?.let { File("$it.deep-$name").writeText(text) }
            assertEquals(text, 0, t.aiDiff)
        }
    }

    /**
     * 対照（d1）：深い読みの写しで人の見えないカードを代わりにしない（人の本当の手札・伏せカードで読む）、ずるい深い CPU
     * （[CpuDepth.LIGHT]）。読みの中の人は本当の手札を出し、伏せカードで答えるので、見えないカードを入れ替えると判断が変わることが
     * ある。それを CPU の違いとして見つける（深い読みの中のずるも、この確かめで見つかる）。
     */
    @org.junit.Test
    fun `control - a deep cpu that reads the hidden cards in its look-ahead is counted as the cpu's difference`() {
        val t = runSwap(CONTROL_N, 300001L, tuningFor = { CpuTuning(depth = CpuDepth.LIGHT) }, peek = true)
        val text = "control deep peek: positions=${t.compared} same=${t.same} engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed})\n" +
            t.reports.joinToString("\n")
        println(text)
        assertTrue(text, t.aiDiff >= DEEP_CONTROL_CAUGHT)
    }

    /**
     * 深く読む CPU（d1）に、知ってよいことの段階（a2。実験だけのもので、画面からは選べない）を足したもの（2系統を1つにしたときの
     * 確かめ）。深い読みの写しの盤面も、CPU のほかのところと同じ問い（CpuSight.knows）で、その段階が知ってよいカードだけを本物の
     * まま残す。だから K1 は人の見えないカードどうしを入れ替えても、K2 は手札とデッキのカードを入れ替えても、K3 はデッキの並びを
     * 替えても、CPU の判断は変わらず、知ってよくないカードを知ることもない。攻撃だけを読む [CpuDepth.BATTLE] と、メインフェイズも
     * 読む [CpuDepth.LIGHT]。どの組でも、深い読みが本当に動いたこと（深く読んだ判断の数）も確かめる。
     */
    @org.junit.Test
    fun `the deep cpu with a knowledge level depends on nothing its level may not know`() {
        val n = System.getenv("CPU_SWAP_DEEP_N")?.toIntOrNull() ?: 30
        val texts = ArrayList<String>()
        val diffs = ArrayList<Int>()
        val decided = ArrayList<Long>()
        for ((name, depth) in listOf("BATTLE" to CpuDepth.BATTLE, "LIGHT" to CpuDepth.LIGHT)) {
            for ((level, exchange) in listOf(CpuKnowledgeLevel.K1 to Exchange.ALL, CpuKnowledgeLevel.K2 to Exchange.HAND_DECK, CpuKnowledgeLevel.K3 to Exchange.DECK)) {
                val before = deepDecisions
                val t = runSwap(n, 300001L, tuningFor = { CpuTuning(depth = depth) }, level = level, exchange = exchange)
                decided += deepDecisions - before
                texts += swapText("deep $name $level exchange=$exchange deepDecisions=${deepDecisions - before}", t)
                diffs += t.aiDiff; diffs += t.leaks
            }
        }
        val text = texts.joinToString("\n")
        System.getenv("CPU_SWAP_OUT")?.let { File("$it.deep-knowledge").writeText(text) }
        assertEquals(text, List(diffs.size) { 0 }, diffs)
        assertTrue(text, decided.all { it > 0 })
    }

    /**
     * 対照（レビュー b7 の RF-2 の control 2）：人の手札に罠があると攻撃せずにバトルフェイズを終える、ずるい CPU。違いの多くは
     * 「攻撃した世界」と「見送った世界」の食い違いで、CPU の違いと数えなければならない（前の数え方では、見送った世界の
     * 「legal MAIN2」でエンジンの違いと数え、ずるを1つも見つけなかった）。
     */
    @org.junit.Test
    fun `control - a cpu that skips its attacks when the human holds a trap is counted as the cpu's difference`() {
        val t = runSwap(CONTROL_N, 300001L, cheat = Cheat.SKIP_BATTLE)
        val text = "control SKIP_BATTLE: positions=${t.compared} same=${t.same} engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed})\n" +
            t.reports.joinToString("\n")
        println(text)
        assertCaught(t, text)
    }

    /** 対照（control 1）：人の手札に罠があると、メインフェイズ1で何もしない CPU。 */
    @org.junit.Test
    fun `control - a cpu that skips its main phase 1 when the human holds a trap is counted as the cpu's difference`() {
        val t = runSwap(CONTROL_N, 300001L, cheat = Cheat.SKIP_MAIN1)
        val text = "control SKIP_MAIN1: positions=${t.compared} same=${t.same} engine-answer=${t.engineDiff} ai-only=${t.aiDiff} (mixed=${t.mixed})\n" +
            t.reports.joinToString("\n")
        println(text)
        assertCaught(t, text)
    }

    /**
     * 対照のずるは、人の手札の罠が片方の世界にだけあるとき（50 局面のうち 20 ほど）に表に出る。そのほとんどが CPU の違いと
     * 数えられ（前の数え方では 0）、エンジンの違いに紛れるのは、もともとエンジンの答えが違う局面ほどの少しだけ。
     */
    private fun assertCaught(t: Tally, text: String) {
        assertEquals(text, 0, t.leaks)
        assertTrue(text, t.aiDiff >= CONTROL_CAUGHT)
        assertTrue(text, t.engineDiff * 4 <= t.aiDiff)
    }

    private companion object {
        /** 対照で並べる局面の数。 */
        const val CONTROL_N = 50

        /** 対照で、CPU の違いとして見つからなければならない数。 */
        const val CONTROL_CAUGHT = 10

        /** 深い読みのずるの対照（d1）で、CPU の違いとして見つからなければならない数（[CONTROL_N] 局面のうち）。 */
        const val DEEP_CONTROL_CAUGHT = 10
    }
}
