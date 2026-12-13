package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU の打ち方の局面、2回目のレビュー（レビュー b6 の r-cpu-play-2：R2-1〜R2-6）。どのテストも f5b3c3a の CPU では落ちる。
 * 盤面は査読の CpuReview2Test から取ったもの（OldAiController との比べは外した）と、直したときに足したもの。
 *
 * 席 0 が人、席 1 が CPU。両方の問い合わせを [AiInteraction] が答え（[CpuSeats]）、CPU のターンは AiController.playTurn
 * （DuelController.runAiTurn が呼ぶもの）で打つ。
 */
class CpuPlayReview2Test {
    private val lib = DefaultData.seed()

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    /** CPU のターン [turn] のドローフェイズ（DuelController が CPU を始めるときと同じ）。山札は打てない上級モンスター。 */
    private fun cpuTurn(turn: Int = 4, deck: Int = 6, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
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
    // R2-1：何度でも発動できる効果を、小さな得のために1フェイズの上限（16手）まで繰り返していた。
    // -----------------------------------------------------------------------------------------------------------------

    /** ①：自分のデッキの上から1枚を墓地へ送る（回数の制限なし）。デッキの残りの枚数には、もう点を付けない。 */
    @Test
    fun `R2-1 does not mill its own deck with a repeatable self-mill effect`() {
        val p = cpuTurn(deck = 25) {
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("墓守", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(MillAction(PlayerRef.SELF, 1)))))))
        }
        val deck = p.cpu.deck.size
        p.playCpuTurn()
        assertEquals("the CPU milled its own deck (${p.cpuActivations("墓守")} activations)\n  ${p.log()}", deck, p.cpu.deck.size)
    }

    /** ①：【コスト】500LPを払う ⇒ 自分はカードを1枚ドローする。引くのは出せない上級モンスター。手札上限を超えてまで引かない。 */
    @Test
    fun `R2-1 does not pay life for cards it throws away at the hand limit`() {
        val p = cpuTurn(deck = 20) {
            repeat(3) { cpu.hand += vanilla("上級$it", 2500, 2000, cpu, level = 7) }
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("賭博師", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(costs = listOf(PayLifeCost(500)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        }
        p.playCpuTurn()
        assertEquals("paid ${8000 - p.cpu.life} LP (${p.cpuActivations("賭博師")} activations)\n  ${p.log()}", 0, p.handLimitDiscards())
        assertTrue("hand ${p.cpu.hand.size}", p.cpu.hand.size <= CpuJudge.HAND_LIMIT)
    }

    /** ①：自分は100LP回復する（回数の制限なし）。1回ごとに画面で間を置く手なので、小さな得では繰り返さない。 */
    @Test
    fun `R2-1 does not repeat a 100 LP recovery up to the moves-per-phase cap`() {
        val p = cpuTurn {
            field(you, vanilla("相手の剣士", 1500, 1000, you), on = 1)
            field(cpu, vanilla("癒し手", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100)))))))
        }
        p.playCpuTurn()
        val n = p.cpuActivations("癒し手")
        assertTrue("activated $n times (LP ${p.cpu.life})\n  ${p.log()}", n in 1..4)
    }

    /**
     * 繰り返しの上限があっても、繰り返せば相手のライフを0にできる効果は最後まで使う（相手は 800、1回 100 ダメージ。
     * 1つのフェイズに2回までなら、メインフェイズ1と2で 400 しか減らない）。
     */
    @Test
    fun `R2-1 still repeats a small burn that finishes the opponent`() {
        val p = cpuTurn {
            you.life = 800
            field(you, vanilla("相手の巨人", 3000, 3000, you), on = 1)
            field(cpu, vanilla("火付け役", 1000, 1000, cpu, effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life} after ${p.cpuActivations("火付け役")} activations\n  ${p.log()}", p.you.life <= 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // R2-2：候補を前から8個までしか試さなかった。手札に発動できるカードが5枚あると、表示形式の変更が一度も試されなかった。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `R2-2 switches its defence monster to attack for lethal although five cards in hand can be activated`() {
        val p = cpuTurn {
            you.life = 2000
            field(cpu, vanilla("守備の騎士", 2000, 2100, cpu), Position.DEFENSE)
            repeat(5) { cpu.hand += spell("祈り$it", cpu, EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100)))) }
            // 出しても点数の上がらないモンスター2体（召喚・セットの候補を埋める）。
            cpu.hand += vanilla("小兵", 0, 0, cpu)
            cpu.hand += vanilla("小盾", 0, 100, cpu)
        }
        p.playCpuTurn()
        assertTrue("opponent at 2000 LP with an empty field; LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // R2-3：相手の場が空だと、攻撃力 0・守備力 2400 の壁を攻撃表示で出し、そのまま残していた。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `R2-3 sets a 0 ATK 2400 DEF wall instead of summoning it in attack position onto an empty board`() {
        val p = cpuTurn {
            cpu.hand += vanilla("岩壁", 0, 2400, cpu)
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
        }
        p.playCpuTurn()
        val wall = p.cpu.monsters.single()
        assertTrue("岩壁 is ${wall.displayPosition}\n  ${p.log()}", wall.faceDown || wall.position == Position.DEFENSE)
    }

    /** 攻撃できない 1000/2000 を攻撃表示のまま残さない：メインフェイズ2に、見えている攻め手がいなくても守備表示にする。 */
    @Test
    fun `R2-3 switches a weak attacker that cannot attack to defence in main phase 2 without a visible threat`() {
        val p = cpuTurn {
            field(cpu, vanilla("動けない門番", 1000, 2000, cpu, restrictions = listOf(RestrictionKind.ATTACK)))
            repeat(3) { you.hand += vanilla("相手の手札$it", 1600, 1000, you) }
        }
        p.playCpuTurn()
        val keeper = p.cpu.monsters.single()
        assertEquals("\n  ${p.log()}", Position.DEFENSE, keeper.position)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // R2-4：盤面の点数が制限を読まなかった。
    // -----------------------------------------------------------------------------------------------------------------

    private fun lockSpell(owner: PlayerState, duration: RestrictionDuration?, name: String) =
        if (duration == null) {
            spell(name, owner, EffectClause(mode = ActivationMode.CONTINUOUS,
                actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK))), after = AfterActivation.STAY_ON_FIELD)
        } else {
            spell(name, owner, EffectClause(mode = ActivationMode.ON_ACTIVATION,
                actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ATTACK, duration = duration))))
        }

    private fun facingLethal(lock: Pos.() -> CardInstance) = cpuTurn {
        cpu.life = 3000
        field(you, vanilla("相手の巨人", 3500, 3000, you), on = 1)
        cpu.hand += lock()
    }

    @Test
    fun `R2-4 plays a continuous the-opponent-cannot-attack spell facing lethal`() {
        val p = facingLethal { lockSpell(cpu, null, "停戦の結界") }
        p.playCpuTurn()
        val giant = p.you.monsters.single()
        assertFalse("the opponent's 3500 may still attack\n  ${p.log()}", p.engine.allowed(p.you, RestrictionKind.ATTACK, giant))
    }

    /** 「次のターンの終わりまで」の封じも、相手の次のターンに効く。 */
    @Test
    fun `R2-4 plays a lock that lasts until the end of the next turn facing lethal`() {
        val p = facingLethal { lockSpell(cpu, RestrictionDuration.NEXT_TURN, "休戦の合図") }
        p.playCpuTurn()
        assertEquals("\n  ${p.log()}", 1, p.cpuActivations("休戦の合図"))
    }

    /** 「このターンの間」の封じは、相手の次のターンには残らない。自分のターンに使っても何も守らない。 */
    @Test
    fun `R2-4 does not waste a lock that ends with its own turn`() {
        val p = facingLethal { lockSpell(cpu, RestrictionDuration.THIS_TURN, "一時の休戦") }
        p.playCpuTurn()
        assertEquals("\n  ${p.log()}", 0, p.cpuActivations("一時の休戦"))
    }

    /** 戦闘ダメージを与えられない 1600 より、相手のライフ 1000 に届く 1000 を出す。 */
    @Test
    fun `R2-4 summons the lethal monster rather than one that cannot deal battle damage`() {
        val p = cpuTurn {
            you.life = 1000
            cpu.hand += vanilla("小さな剣士", 1000, 800, cpu)
            cpu.hand += vanilla("優しい巨人", 1600, 1000, cpu, restrictions = listOf(RestrictionKind.DEAL_BATTLE_DAMAGE))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** 直接攻撃できないモンスターは、相手の場が空でもこのターンの打点に数えない。 */
    @Test
    fun `R2-4 summons the lethal monster rather than one that cannot attack directly`() {
        val p = cpuTurn {
            you.life = 1000
            cpu.hand += vanilla("小さな剣士", 1000, 800, cpu)
            cpu.hand += vanilla("門前の巨人", 1600, 1000, cpu, restrictions = listOf(RestrictionKind.DIRECT_ATTACK))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // R2-5：【誘発即時】の魔法を伏せていた。伏せた魔法では応答できない（手札なら応答できる）。
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `R2-5 keeps its quick removal spell in the hand so it can answer the opponent's attack`() {
        val p = cpuTurn {
            cpu.life = 3000
            cpu.hand += spell("早業の雷", cpu, EffectClause(quick = true, actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))))
            cpu.hand += spell("ただの雷", cpu, EffectClause(actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)))))
        }
        p.playCpuTurn()
        assertTrue("the slow spell is still set: ${p.cpu.spellsAndTraps.map { it.card.name }}", p.cpu.spellsAndTraps.any { it.card.name == "ただの雷" })
        // 相手のターン：3500 が表で出て、空の場を攻撃する。
        p.state.turnPlayerIndex = 0; p.state.turn = 5; p.state.phase = Phase.BATTLE
        p.field(p.you, vanilla("相手の巨人", 3500, 3000, p.you), on = 4)
        val canAnswer = p.engine.respondableCards(p.cpu).map { it.card.name }
        assertTrue("respondable: $canAnswer; hand ${p.cpu.hand.map { it.card.name }}\n  ${p.log()}", "早業の雷" in canAnswer)
    }

    @Test
    fun `R2-5 the hand rules keep exactly the spells that can answer from the hand`() {
        val me = PlayerState(1, "CPU")
        fun keeps(vararg clauses: EffectClause) = CpuHandRules.answersFromHand(spell("x", me, *clauses))
        assertTrue("a quick numbered effect", keeps(EffectClause(quick = true, actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertTrue("an all-quick card activation", keeps(EffectClause(mode = ActivationMode.ON_ACTIVATION, quick = true, actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertFalse("a card activation that is not all quick", keeps(
            EffectClause(mode = ActivationMode.ON_ACTIVATION, quick = true, actions = listOf(DrawAction(PlayerRef.SELF, 1))),
            EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertFalse("a plain spell", keeps(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertFalse("a quick effect that works only from the graveyard",
            keeps(EffectClause(quick = true, locations = listOf(ActivationLocation.GRAVEYARD), actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
        assertTrue("the slow spell is set", CpuHandRules.setsAtTurnEnd(spell("y", me, EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))))
    }

    // -----------------------------------------------------------------------------------------------------------------
    // R2-6：対戦の終わりのほうでは、1回の「もしも」がエンジンの見積もりで 100 ms を超えることがある。
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * 墓地からランダムに1枚をデッキの上に戻すコストの魔法（seed 400873 の RG37 ③と同じ形）。墓地のカードの種類が多いほど、
     * エンジンが「払えるか」を見積もる手間が増える。
     */
    private fun heavySpell(owner: PlayerState, n: Int): CardInstance {
        val randomFromGrave = MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.RANDOM, count = 1),
            MoveDestination.DECK_TOP)
        return spell("重い呪文$n", owner, EffectClause(
            costs = listOf(randomFromGrave, MillCost(1), randomFromGrave, MillCost(1)),
            actions = listOf(ExtraSummonAction(PlayerRef.SELF, 2))))
    }

    private fun heavyBoard() = cpuTurn(deck = 20) {
        repeat(12) { cpu.graveyard += vanilla("墓地の$it", 100 * it, 100, cpu) }
        repeat(2) { cpu.hand += heavySpell(cpu, it) }
        field(you, vanilla("相手の巨人", 3000, 3000, you), on = 1)
    }

    @Test
    fun `R2-6 a decision stops trying moves once the engine work inside its what-ifs passes the budget`() {
        // 1回の「もしも」の手間を、同じ盤面で計る。
        val probe = heavyBoard()
        runBlocking { probe.engine.advancePhase() }
        val box = CpuSandbox(probe.state, 1)
        val card = probe.cpu.hand.first()
        box.look({ st -> AiInteraction(st, 1) }, { activateCard(card, state.players[1]) }) { Unit }
        val oneLook = box.work
        assertTrue("one look costs $oneLook", oneLook > 0)

        // エンジンの見積もりに上限が入ってから（1つの問い合わせの写しは MAX_QUERY_COPIES まで）、この盤面の「もしも」1回は
        // 既定の予算（WHAT_IF_WORK_PER_DECISION）より軽い。既定の予算では、1つの判断の手間は予算と「もしも」1回分の和まで。
        val usual = heavyBoard()
        val usualAi = AiController(usual.engine, 1)
        usual.playCpuTurn(usualAi)
        val usualDecisions = usualAi.work.perDecision.toList()
        assertTrue(usualDecisions.isNotEmpty())
        assertTrue("work per decision ${usualDecisions.map { it.whatIfWork }} (one look $oneLook)",
            usualDecisions.all { it.whatIfWork <= WHAT_IF_WORK_PER_DECISION + 2 * oneLook })

        // 予算を超えたら、次の「もしも」は試さない。盤面の重さに頼らないよう、この盤面の「もしも」1回分より小さい予算を渡す。
        val budget = oneLook / 2
        assertTrue("one look costs $oneLook", budget > 0)
        val p = heavyBoard()
        val ai = AiController(p.engine, 1, whatIfWorkPerDecision = budget)
        p.playCpuTurn(ai)
        val decisions = ai.work.perDecision.toList()
        assertTrue(decisions.isNotEmpty())
        val bound = budget + 2 * oneLook
        assertTrue("work per decision ${decisions.map { it.whatIfWork }} (one look $oneLook)", decisions.all { it.whatIfWork <= bound })
        // 重い「もしも」を1回試したら、その判断は終わる：何もしない盤面を読む1回と、手を1つ試した1回。軽い手（手間が予算に
        // 届かない手）は、届くまで続けて試してよい。
        assertTrue("a heavy look ends the decision: ${decisions.map { it.sims to it.whatIfWork }} (budget $budget)",
            decisions.all { it.sims <= 2 || it.whatIfWork < budget + oneLook })
        // 同じ盤面で、既定の予算なら1つの判断でもっと試す（小さい予算が判断を早く終わらせている）。
        assertTrue("the small budget ends a decision earlier: ${decisions.map { it.sims }} vs ${usualDecisions.map { it.sims }}",
            decisions.maxOf { it.sims } < usualDecisions.maxOf { it.sims })
    }

    /** 画面で打つとき（間を置くとき）は、「もしも」の合間に同じスレッドのほかの仕事（画面の描画）へ順番を譲る。 */
    @Test
    fun `R2-6 the cpu yields between what-ifs when it plays on the screen`() {
        val p = cpuTurn {
            repeat(4) { cpu.hand += spell("祈り$it", cpu, EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100)))) }
            cpu.hand += vanilla("突撃兵", 1500, 1000, cpu)
        }
        // 間は 1 ms、倍率がとても大きいので実際には待たない（delay を呼ばない）。順番を譲るのは yield だけ。
        val ai = AiController(p.engine, 1, pauseMillis = 1, pauseScale = { 1_000_000f })
        var ticks = 0
        runBlocking {
            val ticker = launch { while (true) { ticks++; yield() } }
            ai.playTurn()
            ticker.cancel()
        }
        val looks = ai.work.perDecision.sumOf { it.sims }
        assertTrue("the screen got no turn during $looks what-ifs", ticks >= 2)
        // テスト（間を置かない CPU）では譲らない：決まった順で打つ。
        val q = cpuTurn { cpu.hand += vanilla("突撃兵", 1500, 1000, cpu) }
        var quiet = 0
        runBlocking {
            val ticker = launch { while (true) { quiet++; yield() } }
            AiController(q.engine, 1).playTurn()
            ticker.cancel()
        }
        assertEquals(0, quiet)
    }
}
