package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU の打ち方の局面、3回目のレビュー（レビュー b7 の r-cpu-play-3：A〜H）。盤面は査読の CpuReview3Test から取ったものと、
 * 直したときに足したもの。どれも 1cbffd8 の CPU では落ちる。
 *
 * 席 0 が人、席 1 が CPU。両方の問い合わせを [AiInteraction] が答え（[CpuSeats]）、CPU のターンは AiController.playTurn
 * （DuelController.runAiTurn が呼ぶもの）で打つ。
 */
class CpuPlayReview3Test {
    private val lib = DefaultData.seed()

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    /** CPU のターン [turn] のドローフェイズ。山札は出せない上級モンスター。[seats] で答え手を差し替えられる。 */
    private fun cpuTurn(turn: Int = 4, deck: Int = 6, seats: ((GameState) -> Interaction)? = null, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, seats?.invoke(state) ?: CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(deck) { p.deck += vanilla("山札${p.index}-$it", 2500, 2000, p, level = 7) } }
        pos.block()
        return pos
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4, effect: EffectText? = null,
                        restrictions: List<RestrictionKind> = emptyList()) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def,
            effect = effect, selfRestrictions = restrictions)).also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg clauses: EffectClause, after: AfterActivation? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL,
            effect = EffectText(afterActivation = after, clauses = clauses.toList()))).also { it.ownerIndex = owner.index }

    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.playCpuTurn(ai: AiController = AiController(engine, 1)) = runBlocking { ai.playTurn() }

    private fun Pos.cpuActivations(name: String) =
        state.logEntries.count { it.actor == 1 && it.kind == LogKind.ACTIVATE && it.text.contains("「$name」") && it.text.contains("を発動。") }

    private fun Pos.handLimitDiscards() =
        state.logEntries.filter { it.actor == 1 && it.text.contains("手札上限のため") }
            .sumOf { Regex("カードを(\\d+)枚捨てた").find(it.text)?.groupValues?.get(1)?.toInt() ?: 0 }

    private fun Pos.log() = state.log.takeLast(30).joinToString("\n  ")

    // -----------------------------------------------------------------------------------------------------------------
    // A：盤面の点数が、手札のモンスターの打点を「何もしない」盤面にまで全部数えていた。出す手そのものの得が見えず
    //    （次のターンに倒されそうな分だけ損に見え）、数えた打点を与えないまま終わっていた。
    // -----------------------------------------------------------------------------------------------------------------

    /** 場の 3000 と手札の 600 で、相手のライフ 3600 にちょうど届く。 */
    @Test
    fun `A summons the small monster it needs for lethal`() {
        val p = cpuTurn {
            you.life = 3600
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(cpu, vanilla("大砲", 3000, 0, cpu))
            cpu.hand += vanilla("小兵", 600, 800, cpu, level = 2)
        }
        p.playCpuTurn()
        assertTrue("opponent LP=${p.you.life}, CPU field ${p.cpu.monsters.map { it.card.name }}\n  ${p.log()}", p.you.life <= 0)
    }

    /** 2800 で相手の 2400 に届く。「お互いのライフを300回復」を打つと、相手のライフが届かないところへ逃げていく。 */
    @Test
    fun `A does not heal the opponent out of lethal range on the strength of a summon it will not make`() {
        val p = cpuTurn {
            you.life = 2400
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(cpu, vanilla("癒しの巨人", 2800, 3000, cpu, level = 1, effect = EffectText(clauses = listOf(
                EffectClause(quick = true, actions = listOf(RecoverAction(PlayerRef.BOTH, 300)))))))
            cpu.hand += vanilla("小兵", 300, 700, cpu, level = 3)
        }
        p.playCpuTurn()
        assertTrue("opponent LP=${p.you.life} after ${p.cpuActivations("癒しの巨人")} heals\n  ${p.log()}", p.you.life <= 0)
        assertEquals("heals while lethal is on the board\n  ${p.log()}", 0, p.cpuActivations("癒しの巨人"))
    }

    /**
     * 1200 + 1200 + 1800 = 4200 = 相手のライフ。手札にはリリース2体の 2500 が2枚。攻撃力の高い順に2体だけ試すと、リリースの
     * 要る2体で埋まり、1800 を試さなかった。
     */
    @Test
    fun `A summons the no-tribute 1800 for lethal when two tribute monsters sit higher in its hand`() {
        val p = cpuTurn {
            you.life = 4200
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            repeat(2) { field(cpu, vanilla("巫女$it", 1200, 1000, cpu, level = 3)) }
            repeat(2) { cpu.hand += vanilla("守護竜$it", 2500, 2000, cpu, level = 7) }
            cpu.hand += vanilla("門番", 1800, 1500, cpu)
        }
        p.playCpuTurn()
        assertTrue("opponent LP=${p.you.life}, CPU field ${p.cpu.monsters.map { it.card.name }}\n  ${p.log()}", p.you.life <= 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // B：点数の打点と本物の戦闘が食い違い、攻撃しないのに守備表示のモンスターを攻撃表示にしていた（メインフェイズ2に
    //    守備表示へ戻すので、毎ターン表示形式を行き来した）。
    // -----------------------------------------------------------------------------------------------------------------

    /** 相手は「戦闘ダメージを受けない」。点数は攻める側の「与えられない」しか見ていなかった。 */
    @Test
    fun `B does not switch to attack position for battle damage the opponent cannot take`() {
        val p = cpuTurn {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            you.spellTrapZones[0] = spell("鉄壁の加護", you, EffectClause(mode = ActivationMode.CONTINUOUS,
                actions = listOf(RestrictAction(who = PlayerRef.SELF, kind = RestrictionKind.TAKE_BATTLE_DAMAGE))),
                after = AfterActivation.STAY_ON_FIELD)
            field(cpu, vanilla("巫女", 1200, 1000, cpu), Position.DEFENSE)
        }
        val maiden = p.cpu.monsters.single()
        p.playCpuTurn()
        val switched = p.state.logEntries.count { it.actor == 1 && it.kind == LogKind.POSITION }
        val attacked = p.state.logEntries.count { it.actor == 1 && it.kind == LogKind.ATTACK }
        assertTrue("switched $switched time(s), attacked $attacked time(s), ends in ${maiden.displayPosition}\n  ${p.log()}",
            switched == 0 || attacked > 0)
    }

    /**
     * 相手の場には「攻撃対象にできない」守備表示のモンスターだけ。点数はそれを倒して直接攻撃が通るとみていたが、本物の戦闘では
     * どれも攻撃できない。メインフェイズ1に攻撃表示にするのは、得になる攻撃があるときだけ。
     */
    @Test
    fun `B does not switch to attack position when no attack it could make pays`() {
        val p = cpuTurn {
            you.life = 1500
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(you, vanilla("触れられぬ者", 1000, 1000, you, restrictions = listOf(RestrictionKind.BE_ATTACKED)), Position.DEFENSE, on = 1)
            field(cpu, vanilla("前衛", 1800, 1000, cpu))
            field(cpu, vanilla("守り手", 2000, 2100, cpu), Position.DEFENSE)
        }
        val keeper = p.cpu.monsters.single { it.card.name == "守り手" }
        p.playCpuTurn()
        val switched = p.state.logEntries.count { it.actor == 1 && it.kind == LogKind.POSITION && it.text.contains("守り手") }
        assertEquals("守り手 switched $switched time(s), ends in ${keeper.displayPosition}\n  ${p.log()}", 0, switched)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // C：次の相手のターンの攻め手に、相手の守備表示のモンスターを数えていなかった。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `C guards against a strong monster the opponent holds in defence position`() {
        val p = cpuTurn {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(you, vanilla("守る巨人", 2400, 2000, you), Position.DEFENSE, on = 1)
            field(cpu, vanilla("盾持ち", 1600, 2500, cpu))
        }
        val shield = p.cpu.monsters.single()
        p.playCpuTurn()
        assertEquals("盾持ち 1600/2500 left in ${shield.displayPosition} in front of a 2400 that can switch to attack\n  ${p.log()}",
            Position.DEFENSE, shield.displayPosition)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // D：相手のターンのために手札に残した【誘発即時】の魔法を、手札上限で真っ先に捨てていた。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `D keeps the quick removal it held back and discards a monster it cannot summon`() {
        val p = cpuTurn(deck = 10) {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            cpu.hand += spell("早業の雷", cpu, EffectClause(quick = true, actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))))
            repeat(6) { cpu.hand += vanilla("上級$it", 2500, 2000, cpu, level = 7) }
        }
        p.playCpuTurn()
        assertTrue("hand after the end phase: ${p.cpu.hand.map { it.card.name }}; graveyard ${p.cpu.graveyard.map { it.card.name }}\n  ${p.log()}",
            p.cpu.hand.any { it.card.name == "早業の雷" })
    }

    // -----------------------------------------------------------------------------------------------------------------
    // E：本物の発動の「発動する内容を選択」で、選択肢ごとの「もしも」を、手間の上限も画面への譲りも無く続けて試していた。
    // -----------------------------------------------------------------------------------------------------------------

    private class Routed(val ai0: AiInteraction, val ai1: AiInteraction) : Interaction {
        fun of(p: Int) = if (p == 1) ai1 else ai0
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)
        override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)
        override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = of(playerIndex).chooseZone(playerIndex, prompt, freeZones)
        override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)
        override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = of(playerIndex).confirm(playerIndex, prompt, info)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = of(playerIndex).chooseOption(playerIndex, prompt, options)
        override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) = of(playerIndex).chooseOption(playerIndex, prompt, options, info)
    }

    /**
     * [effects] 個の起動効果を持つモンスター（どれもコストに「墓地のカード1枚をランダムにデッキの上に戻し、デッキの上から1枚を
     * 墓地へ送る」。bench の seed 400873 の RG37 ③ の形）で CPU のターンを打ち、画面（同じスレッドのコルーチン）が順番を
     * もらえなかった間に試した「もしも」の数のいちばん多いものを返す。
     */
    private fun effectChoiceRun(effects: Int, costs: Int): Triple<Pos, Long, AiInteraction> {
        var ai1: AiInteraction? = null
        val p = cpuTurn(deck = 20, seats = { st -> Routed(AiInteraction(st, 0), AiInteraction(st, 1).also { ai1 = it }) }) {
            repeat(12) { cpu.graveyard += vanilla("墓地の$it", 100 * it, 100, cpu) }
            val randomFromGrave = MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.RANDOM, count = 1),
                MoveDestination.DECK_TOP)
            field(cpu, vanilla("多くの口", 1000, 1000, cpu, effect = EffectText(clauses = List(effects) {
                EffectClause(costs = List(costs) { listOf(randomFromGrave, MillCost(1)) }.flatten(),
                    actions = listOf(DamageAction(PlayerRef.OPPONENT, 200 + 10 * it)))
            })))
            field(you, vanilla("相手の巨人", 3000, 3000, you), on = 1)
        }
        // 間は 1 ms、倍率がとても大きいので実際には待たない。順番を譲るのは yield だけ。
        val ai = AiController(p.engine, 1, pauseMillis = 1, pauseScale = { 1_000_000f })
        val inner = ai1!!
        var lastRuns = inner.sandbox.runs + ai.sandbox.runs
        var worstLooks = 0L
        runBlocking {
            val screen = launch {
                while (true) {
                    val runs = inner.sandbox.runs + ai.sandbox.runs
                    worstLooks = maxOf(worstLooks, runs - lastRuns)
                    lastRuns = runs
                    yield()
                }
            }
            ai.playTurn()
            screen.cancel()
        }
        return Triple(p, worstLooks, inner)
    }

    @Test
    fun `E the effect choice of a real activation is bounded and yields like a main-phase decision`() {
        val (p, worstLooks, inner) = effectChoiceRun(effects = 8, costs = 2)
        assertTrue("activated ${p.cpuActivations("多くの口")} times\n  ${p.log()}", p.cpuActivations("多くの口") >= 1)
        assertTrue("$worstLooks what-ifs ran without a frame in between", worstLooks <= 2)
        // 本物の発動の途中（答え手）では「もしも」を試さない。
        assertEquals("what-ifs in the effect choice: ${inner.work.perDecision.map { it.sims }}", 0, inner.work.perDecision.sumOf { it.sims })
    }

    @Test
    fun `E three effects - the effect choice runs no what-if of its own`() {
        val (p, worstLooks, inner) = effectChoiceRun(effects = 3, costs = 1)
        assertTrue("activated ${p.cpuActivations("多くの口")} times\n  ${p.log()}", p.cpuActivations("多くの口") >= 1)
        assertTrue("$worstLooks what-ifs ran without a frame in between", worstLooks <= 2)
        assertEquals("what-ifs in the effect choice: ${inner.work.perDecision.map { it.sims }}", 0, inner.work.perDecision.sumOf { it.sims })
    }

    // -----------------------------------------------------------------------------------------------------------------
    // F・H：同じ効果を繰り返す数を、カードごと・フェイズごとに数えていた。ライフの値にも上限が無かった。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `F two copies of a 100 LP recovery are not played eight times a turn`() {
        val p = cpuTurn {
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            repeat(2) {
                field(cpu, vanilla("癒し手", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                    EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100)))))))
            }
        }
        p.playCpuTurn()
        val n = p.cpuActivations("癒し手")
        assertTrue("activated $n times (LP ${p.cpu.life})\n  ${p.log()}", n <= 4)
    }

    /**
     * 効果を8つ持つカード（どれも小さなダメージ）。選択肢ごとに数えると、1ターンに選択肢の数の何倍も打てる（効果の選択を
     * メインフェイズの判断の中で試すようにしてから、選択肢ごとの手が別々に数えられていた）。数えるのはカードの効果の中身。
     * 相手のライフは、このターンにいくら繰り返しても0にできない高さ（0にできるなら、繰り返すのが正しい：次のテスト）。
     */
    @Test
    fun `F a card with eight small effects is not played once per option`() {
        val p = cpuTurn {
            you.life = 20000
            field(you, vanilla("相手の巨人", 3000, 3000, you), on = 1)
            field(cpu, vanilla("八つの口", 1000, 1000, cpu, effect = EffectText(clauses = List(8) {
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 200 + 10 * it)))
            })))
        }
        p.playCpuTurn()
        val n = p.cpuActivations("八つの口")
        assertTrue("activated $n times (opponent LP ${p.you.life})\n  ${p.log()}", n in 1..4)
    }

    /**
     * 繰り返せば相手のライフを0にできる小さなダメージは、メインフェイズ1と2を合わせて最後まで使う（相手は 2000、1回 100。
     * 1つのフェイズの手数（16）では届かないが、ターンの残りの手数なら届く。繰り返しをターンで数えるので、0にできるかもターンで見る）。
     */
    @Test
    fun `F a small repeatable burn that finishes the opponent over both main phases is used to the end`() {
        val p = cpuTurn {
            you.life = 2000
            field(you, vanilla("相手の巨人", 3000, 3000, you), on = 1)
            field(cpu, vanilla("火付け役", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life} after ${p.cpuActivations("火付け役")} activations\n  ${p.log()}", p.you.life <= 0)
    }

    @Test
    fun `H does not repeat a large recovery to the moves-per-phase cap when its life is already huge`() {
        val p = cpuTurn {
            cpu.life = 20000
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("泉の番人", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 2000)))))))
        }
        p.playCpuTurn()
        val n = p.cpuActivations("泉の番人")
        assertTrue("activated $n times (LP ${p.cpu.life})\n  ${p.log().take(600)}", n <= 4)
    }

    /** 低いライフからの大きな回復も、1ターンに [4] 回まで（1回ごとに画面で間を置く）。 */
    @Test
    fun `H a large recovery at low life is repeated at most four times a turn`() {
        val p = cpuTurn {
            cpu.life = 1000
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("泉の番人", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 2000)))))))
        }
        p.playCpuTurn()
        val n = p.cpuActivations("泉の番人")
        assertTrue("activated $n times (LP ${p.cpu.life})\n  ${p.log().take(600)}", n in 1..4)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // G：デッキから来たカードの +40 を、手札上限で捨てるカードにも、相手が引くカードにも付けていた。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `G does not give the opponent cards with a both-players-draw effect`() {
        val p = cpuTurn(deck = 20) {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("気前のいい賢者", 1000, 1900, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(DrawAction(PlayerRef.BOTH, 1)))))))
        }
        val before = p.you.hand.size
        p.playCpuTurn()
        assertEquals("activated ${p.cpuActivations("気前のいい賢者")} times\n  ${p.log()}", 0, p.cpuActivations("気前のいい賢者"))
        // 相手の手札が増えたのは、相手のターンの自分のドローの1枚だけ。
        assertEquals("the opponent's hand went from $before to ${p.you.hand.size}\n  ${p.log()}", before + 1, p.you.hand.size)
    }

    @Test
    fun `G does not draw cards it will throw away at the hand limit`() {
        val p = cpuTurn(deck = 20) {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            repeat(6) { cpu.hand += vanilla("上級$it", 2500, 2000, cpu, level = 7) }
            field(cpu, vanilla("書庫番", 1000, 1900, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        }
        val deck = p.cpu.deck.size
        p.playCpuTurn()
        // ターンのドローで7枚。1枚捨てるのは避けられない。余計に引けば、その分だけ捨てる。
        assertTrue("drew ${deck - p.cpu.deck.size - 1} extra cards (${p.cpuActivations("書庫番")} activations) and discarded ${p.handLimitDiscards()} at the end phase\n  ${p.log()}",
            p.handLimitDiscards() <= 1)
    }

    /** 手札が少なければ、引くのは得（上の2つの直しで、自分だけが引く効果まで打たなくなってはいけない）。 */
    @Test
    fun `G still draws when the cards are kept`() {
        val p = cpuTurn(deck = 20) {
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("書庫番", 1000, 1900, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        }
        p.playCpuTurn()
        assertTrue("activated ${p.cpuActivations("書庫番")} times\n  ${p.log()}", p.cpuActivations("書庫番") >= 1)
    }
}
