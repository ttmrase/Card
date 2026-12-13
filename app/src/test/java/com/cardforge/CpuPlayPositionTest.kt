package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 両方の席の問い合わせ（確認・選択肢も）を [AiInteraction] が答える。DuelController が CPU の席に渡すのと同じ。 */
class CpuSeats(state: GameState) : Interaction {
    private val ais = listOf(AiInteraction(state, 0), AiInteraction(state, 1))
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        ais[playerIndex].chooseCards(playerIndex, prompt, candidates, min, max)
    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo) =
        ais[playerIndex].chooseCards(playerIndex, prompt, candidates, min, max, info)
    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = ais[playerIndex].chooseZone(playerIndex, prompt, freeZones)
    override suspend fun confirm(playerIndex: Int, prompt: String) = ais[playerIndex].confirm(playerIndex, prompt)
    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) = ais[playerIndex].confirm(playerIndex, prompt, info)
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = ais[playerIndex].chooseOption(playerIndex, prompt, options)
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) =
        ais[playerIndex].chooseOption(playerIndex, prompt, options, info)
}

/**
 * CPU の打ち方の局面（レビュー b6 の r-cpu-play が見つけた、CPU が明らかに損をする盤面）。どのテストも、CPU の席から
 * 見えること・できることだけで、まともな打ち方を確かめる。0a9aea8 の Ai.kt では全部が落ちる。
 *
 * 席 0 が人、席 1 が CPU。両方の問い合わせを [AiInteraction] が答え（[CpuSeats]）、CPU のターンは AiController.playTurn
 * （DuelController.runAiTurn が呼ぶもの）で打つ。見出しの [CPU-n] はレビューの指摘の番号。
 */
class CpuPlayPositionTest {
    private val lib = DefaultData.seed()

    private class Pos(val state: GameState, val engine: GameEngine) {
        val you get() = state.players[0]
        val cpu get() = state.players[1]
    }

    /** A board where it is the CPU's turn [turn] (DRAW phase, as when DuelController starts the CPU), both decks with fillers. */
    private fun cpuTurn(turn: Int = 4, block: Pos.() -> Unit): Pos {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")), lib.master)
        state.turnPlayerIndex = 1; state.turn = turn; state.phase = Phase.DRAW
        val engine = GameEngine(state, CpuSeats(state), kotlin.random.Random(1))
        val pos = Pos(state, engine)
        state.players.forEach { p -> repeat(6) { p.deck += vanilla("山札${p.index}-$it", 100, 100, p) } }
        pos.block()
        return pos
    }

    /** A board where it is the human's turn [turn], MAIN1. */
    private fun yourTurn(turn: Int = 5, block: Pos.() -> Unit): Pos {
        val p = cpuTurn(turn, block)
        p.state.turnPlayerIndex = 0; p.state.phase = Phase.MAIN1
        return p
    }

    private fun vanilla(name: String, atk: Int, def: Int, owner: PlayerState, level: Int = 4, effect: EffectText? = null,
                        perms: List<PermissionKind> = emptyList()) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def,
            effect = effect, selfPermissions = perms)).also { it.ownerIndex = owner.index }

    private fun spell(name: String, owner: PlayerState, vararg clauses: EffectClause) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = EffectText(clauses = clauses.toList())))
            .also { it.ownerIndex = owner.index }

    private fun starter(name: String, owner: PlayerState) =
        CardInstance(newId(), lib.cards.first { it.name == name }).also { it.ownerIndex = owner.index }

    /** Put [m] on [owner]'s field in [position], summoned on turn [on] (so it can change position / attack now). */
    private fun Pos.field(owner: PlayerState, m: CardInstance, position: Position = Position.ATTACK, on: Int = 2): CardInstance {
        owner.monsterZones[owner.monsterZones.indexOfFirst { it == null }] = m
        engine.applyPosition(m, position)
        m.summonedOnTurn = on
        if (position == Position.FACE_DOWN_DEFENSE) m.setOnTurn = on
        return m
    }

    private fun Pos.playCpuTurn() = runBlocking { AiController(engine, 1).playTurn() }

    private fun Pos.log() = state.log.takeLast(25).joinToString("\n  ")

    // -----------------------------------------------------------------------------------------------------------------
    // 1. Missed wins
    // -----------------------------------------------------------------------------------------------------------------

    /** The CPU set this monster itself (ATK < 1500, DEF > ATK); it never flips or changes position again. */
    @Test
    fun `missed win - a face-down monster is never flip-summoned onto an empty board`() {
        val p = cpuTurn {
            you.life = 1400
            field(cpu, vanilla("伏せた壁", 1400, 1600, cpu), Position.FACE_DOWN_DEFENSE)
        }
        p.playCpuTurn()
        assertTrue("you had 1400 LP, no monster, no set card; the CPU's set 1400/1600 could flip and attack. LP=${p.you.life}\n  ${p.log()}",
            p.you.life <= 0)
    }

    @Test
    fun `missed win - a defence-position monster is never switched to attack onto an empty board`() {
        val p = cpuTurn {
            you.life = 2000
            field(cpu, vanilla("守備の騎士", 2000, 2100, cpu), Position.DEFENSE)
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** Its own rule sets a 1400/1600 even when the opponent's field is empty and 1400 is lethal. */
    @Test
    fun `missed win - sets a monster instead of attacking an empty board for lethal`() {
        val p = cpuTurn(turn = 2) {
            you.life = 1400
            cpu.hand += vanilla("低い打点", 1400, 1600, cpu)
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** Activations run only before the normal summon: a buff that needs a monster of its own is never played that turn. */
    @Test
    fun `missed win - a buff spell is not played after the summon that gives it a target`() {
        val p = cpuTurn {
            you.life = 2500
            cpu.hand += vanilla("戦士", 1500, 1000, cpu)
            cpu.hand += spell("強化", cpu, EffectClause(actions = listOf(
                ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 1000))))
        }
        p.playCpuTurn()
        assertTrue("summon 1500 + buff 1000 = 2500 direct. LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** playMainPhase activates at most 4 cards a turn (repeat(4)). */
    @Test
    fun `missed win - a fifth burn spell is never played`() {
        val p = cpuTurn {
            you.life = 2500
            repeat(5) { cpu.hand += spell("火の粉$it", cpu, EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))) }
        }
        p.playCpuTurn()
        assertTrue("5 x 500 burn in hand, 2500 LP. LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** "Which effect to activate" is always answered with option 0. */
    @Test
    fun `missed win - picks the first effect of a two-effect spell, not the lethal one`() {
        val p = cpuTurn {
            you.life = 2000
            cpu.hand += spell("二択の書", cpu,
                EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 2000))))
        }
        p.playCpuTurn()
        assertTrue("②: 2000 damage, you have 2000 LP. LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** "Choose one" branches are always answered with option 0. */
    @Test
    fun `missed win - picks the first branch of a choose-one effect, not the lethal one`() {
        val p = cpuTurn {
            you.life = 2000
            cpu.hand += spell("選ぶ書", cpu, EffectClause(branchMode = BranchMode.CHOOSE, branches = listOf(
                EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
                EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 2000))))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** A monster that may attack directly although the opponent has monsters only ever looks for a beatable target. */
    @Test
    fun `missed win - a direct-attack monster holds back instead of attacking directly`() {
        val p = cpuTurn {
            you.life = 1500
            field(you, vanilla("大きな壁", 3000, 3000, you), Position.ATTACK, on = 1)
            field(cpu, vanilla("すり抜ける影", 1500, 500, cpu, perms = listOf(PermissionKind.DIRECT_ATTACK)))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 3. Cards used against itself
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `destroys its own best monster with a removal spell when the opponent has none`() {
        val p = cpuTurn {
            you.life = 8000
            field(cpu, vanilla("エース", 2000, 1000, cpu))
            cpu.hand += spell("落雷", cpu, EffectClause(actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1)))))
        }
        val ace = p.cpu.monsters.single()
        p.playCpuTurn()
        assertTrue("the CPU's only monster should not be its own removal's target:\n  ${p.log()}", p.cpu.monsters.any { it === ace })
    }

    @Test
    fun `gives its +1000 ATK spell to the opponent's monster`() {
        val p = cpuTurn {
            you.life = 8000
            field(you, vanilla("相手の剣士", 1800, 1000, you), on = 1)
            field(cpu, vanilla("自分の剣士", 1500, 1000, cpu))
            cpu.hand += spell("祝福", cpu, EffectClause(actions = listOf(
                ModifyStatAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 1000))))
        }
        val theirs = p.you.monsters.single()
        p.playCpuTurn()
        assertEquals("the opponent's monster got the CPU's buff:\n  ${p.log()}", 1800, p.engine.atkOf(theirs))
    }

    @Test
    fun `tributes two strong monsters for one barely stronger`() {
        val p = cpuTurn {
            you.life = 8000
            field(cpu, vanilla("騎士A", 2400, 1000, cpu))
            field(cpu, vanilla("騎士B", 2300, 1000, cpu))
            cpu.hand += vanilla("上級", 2500, 2000, cpu, level = 7)
        }
        p.playCpuTurn()
        assertTrue("2400 + 2300 direct was on the board; LP=${p.you.life}\n  ${p.log()}", p.you.life <= 8000 - 4700)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 4. Choices in prompts
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `special summons the weakest monster of its deck`() {
        val p = cpuTurn {
            cpu.deck.clear()
            cpu.deck += vanilla("弱い", 300, 300, cpu)
            cpu.deck += vanilla("強い", 2800, 2000, cpu)
            cpu.hand += spell("呼び出し", cpu, EffectClause(actions = listOf(SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)))))
        }
        p.playCpuTurn()
        assertTrue("summoned: ${p.cpu.monsters.map { it.card.name }}\n  ${p.log()}", p.cpu.monsters.any { it.card.name == "強い" })
    }

    /** Starter trap 宵の帰還 (END phase: add 1 monster from your graveyard to the hand). */
    @Test
    fun `adds the weakest monster of its graveyard to the hand`() {
        val p = cpuTurn {
            cpu.spellTrapZones[0] = starter("宵の帰還", cpu).also { it.faceDown = true; it.setOnTurn = 2 }
            cpu.graveyard += vanilla("小物", 300, 300, cpu)
            cpu.graveyard += vanilla("切り札", 2400, 2000, cpu)
        }
        p.playCpuTurn()
        assertTrue("hand: ${p.cpu.hand.map { it.card.name }}\n  ${p.log()}", p.cpu.hand.any { it.card.name == "切り札" })
    }

    @Test
    fun `special summons a 0 ATK wall in attack position facing a 2500 attacker`() {
        val p = cpuTurn {
            field(you, vanilla("相手の竜", 2500, 2000, you), on = 1)
            cpu.deck.clear()
            cpu.deck += vanilla("壁", 0, 3000, cpu)
            cpu.hand += spell("呼び出し", cpu, EffectClause(actions = listOf(SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
                positionChoices = listOf(Position.ATTACK, Position.DEFENSE)))))
        }
        p.playCpuTurn()
        val wall = p.cpu.monsters.firstOrNull { it.card.name == "壁" }
        assertTrue("wall: ${wall?.position}\n  ${p.log()}", wall != null && wall.position.isDefense)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 5. Responses
    // -----------------------------------------------------------------------------------------------------------------

    /** The CPU's only negate goes to the first thing it may answer: an 800 ATK summon; the 1800 attack then wins. */
    @Test
    fun `spends its only negate on an 800 ATK summon and dies to the attack it could have negated`() {
        val p = yourTurn {
            cpu.life = 1500
            cpu.spellTrapZones[0] = starter("静寂の結界", cpu).also { it.faceDown = true; it.setOnTurn = 4 }
            field(you, starter("岩石の門番", you), on = 3)
            you.hand += starter("警告の妖精", you)
        }
        runBlocking {
            val gate = p.you.monsters.single()
            p.engine.normalSummon(p.you.hand.single(), p.you, asSet = false)
            p.engine.advancePhase() // BATTLE
            p.engine.declareAttack(gate, null)
            p.you.monsters.filter { it !== gate && p.engine.canAttackDirectlyWith(it) }.forEach { p.engine.declareAttack(it, null) }
        }
        assertTrue("CPU LP=${p.cpu.life}\n  ${p.log()}", p.cpu.life > 0)
    }

    @Test
    fun `negates a 500 LP recovery with its only negate`() {
        val p = yourTurn {
            cpu.spellTrapZones[0] = starter("静寂の結界", cpu).also { it.faceDown = true; it.setOnTurn = 4 }
            you.hand += starter("終わらない祝祭", you)
        }
        runBlocking { p.engine.activateCard(p.you.hand.single(), p.you) }
        assertTrue("静寂の結界 was used on 「終わらない祝祭」:\n  ${p.log()}", p.cpu.spellsAndTraps.any { it.card.name == "静寂の結界" })
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 2 / 7. Summoning, position, leaving itself open
    // -----------------------------------------------------------------------------------------------------------------

    /** ATK >= 1500 is always summoned face-up in attack position, whatever the opponent's field shows. */
    @Test
    fun `summons a 1600 2600 monster in attack position under a face-up 2500 attacker`() {
        val p = cpuTurn {
            field(you, vanilla("相手の竜", 2500, 2000, you), on = 1)
            cpu.hand += vanilla("盾持ち", 1600, 2600, cpu)
        }
        p.playCpuTurn()
        val m = p.cpu.monsters.firstOrNull { it.card.name == "盾持ち" }
        assertTrue("position: ${m?.position}\n  ${p.log()}", m != null && m.position.isDefense)
    }

    /** OPTIONAL_TRIGGER is always "yes", even when the only thing the effect does is destroy one of its own monsters. */
    @Test
    fun `says yes to an optional trigger that only destroys its own monster`() {
        val p = cpuTurn {
            field(cpu, vanilla("エース", 2400, 1000, cpu))
            cpu.hand += vanilla("呪われた騎士", 1700, 1000, cpu, effect = EffectText(clauses = listOf(EffectClause(
                mode = ActivationMode.OPTIONAL,
                conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
                actions = listOf(DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1, excludeSelf = true)))))))
        }
        val ace = p.cpu.monsters.single()
        p.playCpuTurn()
        assertTrue("the ace was destroyed by its own optional trigger:\n  ${p.log()}", p.cpu.monsters.any { it === ace })
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Added after the bench
    // -----------------------------------------------------------------------------------------------------------------

    /** "Up to N" selections have min 0; AiInteraction takes `if (min > 0) min else 1`, so it picks one. */
    @Test
    fun `destroys only one of the two opponent monsters an up-to-2 removal allows`() {
        val p = cpuTurn {
            field(you, vanilla("相手A", 1800, 1000, you), on = 1)
            field(you, vanilla("相手B", 1700, 1000, you), on = 1)
            cpu.hand += spell("掃討", cpu, EffectClause(actions = listOf(
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 2, upTo = true)))))
        }
        p.playCpuTurn()
        assertTrue("opponent's field after: ${p.you.monsters.map { it.card.name }}\n  ${p.log()}", p.you.monsters.isEmpty())
    }

    /** Starter 累なる怨嗟: 200 damage per monster in its own graveyard; with none it is spent for 0. */
    @Test
    fun `spends a burn spell for 0 damage`() {
        val p = cpuTurn {
            cpu.hand += starter("累なる怨嗟", cpu)
        }
        p.playCpuTurn()
        assertTrue("累なる怨嗟 was activated with an empty graveyard:\n  ${p.log()}", p.cpu.graveyard.none { it.card.name == "累なる怨嗟" })
    }

    /** ATK < 1500 and DEF > ATK is always set, even when the monster's point is its "when summoned" effect. */
    @Test
    fun `sets a monster whose summon trigger would have won the duel`() {
        val p = cpuTurn {
            you.life = 1000
            cpu.hand += vanilla("火吹き", 1000, 1200, cpu, effect = EffectText(clauses = listOf(EffectClause(
                mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 1000))))))
            field(you, vanilla("相手の壁", 2000, 2000, you), on = 1)
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** Spells are activated first, before the summon and the battle; one that ends the turn ends it there. */
    @Test
    fun `plays a draw-and-end-the-turn spell before summoning and attacking for lethal`() {
        val p = cpuTurn {
            you.life = 2000
            cpu.hand += vanilla("アタッカー", 2000, 1000, cpu)
            cpu.hand += spell("急ぎの書", cpu, EffectClause(actions = listOf(
                DrawAction(PlayerRef.SELF, 1), AdvancePhaseAction(PhaseAdvance.END_TURN))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** With exactly as many monsters as tributes needed and no low-level monster, it tributes anyway. */
    @Test
    fun `tributes its 3000 attacker to summon a 2000 monster`() {
        val p = cpuTurn {
            you.life = 3000
            field(cpu, vanilla("大物", 3000, 1000, cpu))
            cpu.hand += vanilla("中堅", 2000, 1000, cpu, level = 5)
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}, field=${p.cpu.monsters.map { it.card.name }}\n  ${p.log()}", p.you.life <= 0)
    }

    /** Position prompts answer option 0; the CPU never flip-summons afterwards, so the beater stays face-down for good. */
    @Test
    fun `special summons a 2500 attacker face-down when face-down is the first option`() {
        val p = cpuTurn {
            you.life = 2500
            cpu.deck.clear()
            cpu.deck += vanilla("剛腕", 2500, 800, cpu)
            cpu.hand += spell("呼び出し", cpu, EffectClause(actions = listOf(SpecialSummonAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
                positionChoices = listOf(Position.FACE_DOWN_DEFENSE, Position.ATTACK)))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}\n  ${p.log()}", p.you.life <= 0)
    }

    /** A spell whose effect can only be activated from the hand is set at the end of the turn, where it is dead. */
    @Test
    fun `sets a spell that can only be activated from the hand`() {
        val p = cpuTurn {
            cpu.hand += CardInstance(newId(), CardDef(id = newId(), name = "手札の書", kind = CardKind.SPELL, effect = EffectText(
                locations = listOf(ActivationLocation.HAND),
                clauses = listOf(EffectClause(conditions = listOf(PhaseCondition(listOf(Phase.MAIN1, Phase.MAIN2), PlayerRef.OPPONENT)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 2))))))).also { it.ownerIndex = cpu.index }
        }
        p.playCpuTurn()
        assertTrue("「手札の書」 was set on the field, where it can never be activated:\n  ${p.log()}", p.cpu.hand.any { it.card.name == "手札の書" })
    }

    /** A "draw 1, then skip this phase" spell is played in MAIN1 before the summon; the CPU never summons in MAIN2. */
    @Test
    fun `skips its own main phase 1 with its own spell and then never summons in main phase 2`() {
        val p = cpuTurn {
            you.life = 2000
            cpu.hand += vanilla("アタッカー", 2000, 1000, cpu)
            cpu.hand += spell("飛ばしの書", cpu, EffectClause(actions = listOf(
                DrawAction(PlayerRef.SELF, 1), AdvancePhaseAction(PhaseAdvance.SKIP_PHASE))))
        }
        p.playCpuTurn()
        assertTrue("the monster is still in the hand after a turn with MAIN2: hand=${p.cpu.hand.map { it.card.name }}\n  ${p.log()}",
            p.cpu.hand.none { it.card.name == "アタッカー" })
    }

    /** ExtraSummonAction raises the normal summon limit; summonBestMonster runs once a turn. */
    @Test
    fun `does not use the extra normal summon its own spell granted`() {
        val p = cpuTurn {
            you.life = 3000
            cpu.hand += vanilla("戦士A", 1500, 1000, cpu)
            cpu.hand += vanilla("戦士B", 1500, 1000, cpu)
            cpu.hand += spell("増援の号令", cpu, EffectClause(actions = listOf(ExtraSummonAction(PlayerRef.SELF, 1))))
        }
        p.playCpuTurn()
        assertTrue("LP=${p.you.life}, field=${p.cpu.monsters.map { it.card.name }}\n  ${p.log()}", p.you.life <= 0)
    }
}
