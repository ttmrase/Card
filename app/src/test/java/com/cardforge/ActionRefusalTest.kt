package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class Silent : Interaction {
    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = candidates.take(min)

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = false
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
}

/**
 * 押せない操作には理由を返すこと。
 * 「今はできない」（フェイズが違う、もう行った）と「できない決まり」（制限）を分けること。
 */
class ActionRefusalTest {

    private fun game(turn: Int = 2, phase: Phase = Phase.MAIN1): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = turn
        state.phase = phase
        return state to GameEngine(state, Silent())
    }

    private fun monster(name: String, level: Int = 4, effect: EffectText? = null) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = 1500, def = 1000, effect = effect)
    )

    private fun card(name: String, kind: CardKind, effect: EffectText? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = kind, effect = effect))

    private fun continuous(vararg actions: Action) = EffectText(
        clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = actions.toList()))
    )

    private fun restrict(player: PlayerState, kind: RestrictionKind, untilTurn: Int) {
        player.restrictions.add(PlayRestriction(kind, emptyList(), false, untilTurn))
    }

    private fun assertRefusal(refusal: ActionRefusal?, kind: RefusalKind, vararg parts: String) {
        assertNotNull("理由が返っていない", refusal)
        assertEquals("種類が違う：${refusal!!.text}", kind, refusal.kind)
        parts.forEach { assertTrue("「$it」が入っていない：${refusal.text}", refusal.text.contains(it)) }
    }

    // --- 通常召喚 -----------------------------------------------------------

    @Test
    fun `a monster that can be summoned has no reason`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        me.hand.add(scout)

        assertTrue(engine.canNormalSummon(scout, me))
        assertNull(engine.whyCannotNormalSummon(scout, me))
        assertNull(engine.whyCannotNormalSummon(scout, me, asSet = true))
    }

    @Test
    fun `the summon reasons that will pass are marked as not now`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        me.hand.add(scout)

        me.normalSummonsUsed = 1
        assertRefusal(engine.whyCannotNormalSummon(scout, me), RefusalKind.NOT_NOW, "もう通常召喚")
        me.normalSummonsUsed = 0

        state.phase = Phase.BATTLE
        assertRefusal(engine.whyCannotNormalSummon(scout, me), RefusalKind.NOT_NOW, "メインフェイズ", "通常召喚")
        assertRefusal(engine.whyCannotNormalSummon(scout, me, asSet = true), RefusalKind.NOT_NOW, "セット")
        state.phase = Phase.MAIN1

        state.turnPlayerIndex = 1
        assertRefusal(engine.whyCannotNormalSummon(scout, me), RefusalKind.NOT_NOW, "自分のターン")
        state.turnPlayerIndex = 0

        for (zone in me.monsterZones.indices) me.monsterZones[zone] = monster("壁$zone")
        assertRefusal(engine.whyCannotNormalSummon(scout, me), RefusalKind.NOT_NOW, "モンスターゾーンに空きが無い")
    }

    @Test
    fun `missing tributes are counted in the reason`() {
        val (state, engine) = game()
        val me = state.players[0]
        val dragon = monster("大きな竜", level = 7)
        me.hand.add(dragon)
        me.monsterZones[0] = monster("一体だけ")

        assertRefusal(
            engine.whyCannotNormalSummon(dragon, me), RefusalKind.NOT_NOW,
            "リリースが2体必要", "リリースできるモンスターは1体"
        )

        me.monsterZones[1] = monster("二体目")
        assertNull(engine.whyCannotNormalSummon(dragon, me))
    }

    @Test
    fun `a summon stopped by a rule is marked as not allowed and wins over the phase`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val scout = monster("斥候")
        me.hand.add(scout)
        restrict(me, RestrictionKind.NORMAL_SUMMON, untilTurn = state.turn)

        val refusal = engine.whyCannotNormalSummon(scout, me)

        // フェイズも違うが、「メインフェイズになればできる」と読める文は出さない。
        assertRefusal(refusal, RefusalKind.NOT_ALLOWED, "通常召喚できない", "このターンの間")
        assertFalse(refusal!!.text.contains("メインフェイズ"))
    }

    @Test
    fun `a card that can never be normal summoned says so`() {
        val (state, engine) = game()
        val me = state.players[0]
        val special = CardInstance(
            newId(),
            CardDef(id = newId(), name = "特別な者", kind = CardKind.MONSTER, level = 4, cannotNormalSummon = true)
        )
        me.hand.add(special)

        assertRefusal(engine.whyCannotNormalSummon(special, me), RefusalKind.NOT_ALLOWED, "通常召喚できない")
        assertRefusal(
            engine.whyCannotNormalSummon(card("魔法", CardKind.SPELL), me),
            RefusalKind.NOT_ALLOWED, "モンスターカードではない"
        )
    }

    @Test
    fun `a restriction from a card on the field names that card`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        me.hand.add(scout)
        foe.spellTrapZones[0] = card(
            "封じの結界", CardKind.SPELL,
            continuous(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.ANY_SUMMON))
        )

        assertRefusal(
            engine.whyCannotNormalSummon(scout, me), RefusalKind.NOT_ALLOWED,
            "「封じの結界」の効果", "召喚・特殊召喚できない", "そのカードがある間"
        )
    }

    // --- 魔法・罠のセット ---------------------------------------------------

    @Test
    fun `set reasons`() {
        val (state, engine) = game()
        val me = state.players[0]
        val trap = card("罠", CardKind.TRAP)
        me.hand.add(trap)
        assertNull(engine.whyCannotSetSpellTrap(trap, me))

        state.phase = Phase.END
        assertRefusal(engine.whyCannotSetSpellTrap(trap, me), RefusalKind.NOT_NOW, "メインフェイズ")
        state.phase = Phase.MAIN2

        for (zone in me.spellTrapZones.indices) me.spellTrapZones[zone] = card("埋め$zone", CardKind.SPELL)
        assertRefusal(engine.whyCannotSetSpellTrap(trap, me), RefusalKind.NOT_NOW, "魔法・罠ゾーンに空きが無い")

        val scout = monster("斥候")
        me.hand.add(scout)
        assertRefusal(engine.whyCannotSetSpellTrap(scout, me), RefusalKind.NOT_ALLOWED, "魔法・罠カードではない")
    }

    // --- 表示形式の変更・反転召喚 -------------------------------------------

    @Test
    fun `position change reasons`() {
        val (state, engine) = game()
        val me = state.players[0]
        val guard = monster("番人")
        me.monsterZones[0] = guard
        guard.summonedOnTurn = 1
        assertNull(engine.whyCannotChangePosition(guard, me))

        guard.summonedOnTurn = state.turn
        assertRefusal(engine.whyCannotChangePosition(guard, me), RefusalKind.NOT_NOW, "召喚したターン")
        guard.summonedOnTurn = 1

        guard.positionChangedThisTurn = true
        assertRefusal(engine.whyCannotChangePosition(guard, me), RefusalKind.NOT_NOW, "もう表示形式を変更した")
        guard.positionChangedThisTurn = false

        guard.hasAttacked = true
        assertRefusal(engine.whyCannotChangePosition(guard, me), RefusalKind.NOT_NOW, "攻撃したモンスター")
        guard.hasAttacked = false

        state.phase = Phase.BATTLE
        assertRefusal(engine.whyCannotChangePosition(guard, me), RefusalKind.NOT_NOW, "メインフェイズ")
        state.phase = Phase.MAIN1

        restrict(me, RestrictionKind.CHANGE_POSITION, untilTurn = state.turn + 1)
        assertRefusal(
            engine.whyCannotChangePosition(guard, me), RefusalKind.NOT_ALLOWED,
            "表示形式を変更できない", "次のターンの終わりまで"
        )
    }

    @Test
    fun `flip summon reasons`() {
        val (state, engine) = game()
        val me = state.players[0]
        val hidden = monster("伏せた者")
        hidden.faceDown = true
        hidden.position = Position.DEFENSE
        hidden.summonedOnTurn = state.turn
        me.monsterZones[0] = hidden

        assertRefusal(engine.whyCannotFlipSummon(hidden, me), RefusalKind.NOT_NOW, "セットしたターン", "表にできない")

        hidden.summonedOnTurn = 1
        assertNull(engine.whyCannotFlipSummon(hidden, me))

        val open = monster("表の者")
        open.summonedOnTurn = 1
        me.monsterZones[1] = open
        assertRefusal(engine.whyCannotFlipSummon(open, me), RefusalKind.NOT_ALLOWED, "裏側守備表示のモンスターではない")
    }

    // --- 攻撃 ---------------------------------------------------------------

    @Test
    fun `attack reasons that will pass`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val knight = monster("騎士")
        me.monsterZones[0] = knight
        assertNull(engine.whyCannotAttack(knight))

        knight.hasAttacked = true
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "もう攻撃した")
        knight.hasAttacked = false

        knight.position = Position.DEFENSE
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "守備表示")
        knight.position = Position.ATTACK

        knight.faceDown = true
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "裏側表示")
        knight.faceDown = false

        state.phase = Phase.MAIN1
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "バトルフェイズ")
        state.phase = Phase.MAIN2
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "バトルフェイズは終わった")

        state.turnPlayerIndex = 1
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "自分のターン")
    }

    @Test
    fun `no attack on the first turn`() {
        val (state, engine) = game(turn = 1, phase = Phase.MAIN1)
        val knight = monster("騎士")
        state.players[0].monsterZones[0] = knight

        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_NOW, "最初のターンは攻撃できない")
    }

    @Test
    fun `an attack stopped by an effect is not allowed and says for how long`() {
        val (state, engine) = game(phase = Phase.MAIN1)
        val me = state.players[0]
        val knight = monster("騎士")
        me.monsterZones[0] = knight

        knight.attackLockedThisTurn = true
        val locked = engine.whyCannotAttack(knight)
        assertRefusal(locked, RefusalKind.NOT_ALLOWED, "攻撃できない", "このターンの間")
        assertFalse("フェイズの話にしない", locked!!.text.contains("バトルフェイズ"))
        knight.attackLockedThisTurn = false

        state.players[1].spellTrapZones[0] = card(
            "縛りの鎖", CardKind.SPELL,
            continuous(
                PreventAttackAction(
                    CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
                )
            )
        )
        assertRefusal(
            engine.whyCannotAttack(knight), RefusalKind.NOT_ALLOWED,
            "「縛りの鎖」の効果", "攻撃できない", "そのカードがある間"
        )
    }

    @Test
    fun `an attack stopped by a restriction on the player`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val knight = monster("騎士")
        me.monsterZones[0] = knight
        restrict(me, RestrictionKind.ATTACK, untilTurn = state.turn)

        assertFalse(engine.canAttack(knight))
        assertRefusal(engine.whyCannotAttack(knight), RefusalKind.NOT_ALLOWED, "攻撃できない", "このターンの間")
    }

    @Test
    fun `direct attack reasons`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val foe = state.players[1]
        val knight = monster("騎士")
        me.monsterZones[0] = knight
        assertNull(engine.whyCannotAttackDirectly(knight))

        foe.monsterZones[0] = monster("壁")
        assertRefusal(engine.whyCannotAttackDirectly(knight), RefusalKind.NOT_NOW, "相手フィールドにモンスターがいる")
        assertNull("モンスターへの攻撃はできる", engine.whyCannotAttack(knight))

        foe.monsterZones[0] = null
        restrict(me, RestrictionKind.DIRECT_ATTACK, untilTurn = state.turn)
        assertRefusal(engine.whyCannotAttackDirectly(knight), RefusalKind.NOT_ALLOWED, "直接攻撃できない")

        // そもそも攻撃できないなら、その理由を返す。
        knight.hasAttacked = true
        assertRefusal(engine.whyCannotAttackDirectly(knight), RefusalKind.NOT_NOW, "もう攻撃した")
    }

    // --- 発動 ---------------------------------------------------------------

    private val draw = EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))

    @Test
    fun `a card that can be activated has no reason`() {
        val (state, engine) = game()
        val me = state.players[0]
        me.deck.add(monster("山札"))
        val spell = card("ドロー", CardKind.SPELL, EffectText(clauses = listOf(draw)))
        me.hand.add(spell)

        assertNull(engine.activationRefusal(spell, me))

        state.phase = Phase.BATTLE
        assertRefusal(engine.activationRefusal(spell, me), RefusalKind.NOT_NOW, "メインフェイズ")
    }

    @Test
    fun `a trap in hand is not an error`() {
        val (state, engine) = game()
        val me = state.players[0]
        me.deck.add(monster("山札"))
        val trap = card("落とし穴", CardKind.TRAP, EffectText(clauses = listOf(draw)))
        me.hand.add(trap)

        assertRefusal(engine.activationRefusal(trap, me), RefusalKind.NOT_NEEDED, "セットして", "次のターンから")
        // これまでの文はそのまま。
        assertEquals("この場所からは発動できない。", engine.whyCannotActivate(trap, me))

        // セットしたターンは「今はできない」。次のターンには理由が無くなる。
        me.hand.remove(trap)
        me.spellTrapZones[0] = trap
        trap.faceDown = true
        trap.setOnTurn = state.turn
        assertRefusal(engine.activationRefusal(trap, me), RefusalKind.NOT_NOW, "伏せたターン")
    }

    @Test
    fun `a continuous effect in play is not an error`() {
        val (state, engine) = game()
        val me = state.players[0]
        val banner = card(
            "守りの旗", CardKind.SPELL,
            continuous(GrantProtectionAction(CardScope(selfOnly = true), ProtectionKind.BATTLE_DESTRUCTION))
        )
        me.spellTrapZones[0] = banner

        assertRefusal(engine.activationRefusal(banner, me), RefusalKind.NOT_NEEDED, "永続効果", "発動は不要")
    }

    @Test
    fun `a card with only trigger effects is not an error`() {
        val (state, engine) = game()
        val me = state.players[0]
        fun onSummon(mode: ActivationMode) = monster(
            "誘発の者",
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1)),
                        mode = mode
                    )
                )
            )
        )
        val optional = onSummon(ActivationMode.OPTIONAL)
        val mandatory = onSummon(ActivationMode.MANDATORY)
        me.hand.add(optional)
        me.monsterZones[0] = mandatory

        assertRefusal(engine.activationRefusal(optional, me), RefusalKind.NOT_NEEDED, "誘発効果", "確認される")
        assertRefusal(engine.activationRefusal(mandatory, me), RefusalKind.NOT_NEEDED, "誘発効果", "自動で発動")
    }

    @Test
    fun `an activation stopped by a restriction is not allowed even for a trigger card`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster(
            "誘発の者",
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        )
        me.monsterZones[0] = scout
        restrict(me, RestrictionKind.ACTIVATE_MONSTER_EFFECT, untilTurn = state.turn)

        assertRefusal(engine.activationRefusal(scout, me), RefusalKind.NOT_ALLOWED, "【制限】")
    }

    @Test
    fun `a card without an effect is not an error`() {
        val (state, engine) = game()
        val me = state.players[0]
        val plain = monster("ただの者")
        me.monsterZones[0] = plain

        assertRefusal(engine.activationRefusal(plain, me), RefusalKind.NOT_NEEDED, "効果を持っていない")
    }

    // --- 判定と理由が食い違わないこと ---------------------------------------

    @Test
    fun `a reason is returned exactly when the action is unavailable`() {
        // いろいろな盤面で、can〜 と why〜 が必ず同じ答えになることを確かめる。
        val phases = Phase.entries
        var checked = 0
        for (turn in listOf(1, 2)) for (phase in phases) for (turnPlayer in 0..1) for (variant in 0 until 8) {
            val (state, engine) = game(turn, phase)
            state.turnPlayerIndex = turnPlayer
            val me = state.players[0]
            val foe = state.players[1]

            val handMonster = monster("手札の者", level = if (variant and 1 == 0) 4 else 6)
            val handTrap = card("手札の罠", CardKind.TRAP)
            me.hand.addAll(listOf(handMonster, handTrap))
            val fielded = monster("場の者")
            fielded.summonedOnTurn = if (variant and 2 == 0) 0 else turn
            fielded.hasAttacked = variant and 4 != 0
            fielded.position = if (variant == 3) Position.DEFENSE else Position.ATTACK
            fielded.faceDown = variant == 5
            me.monsterZones[0] = fielded
            if (variant == 6) {
                restrict(me, RestrictionKind.ATTACK, turn)
                restrict(me, RestrictionKind.ANY_SUMMON, turn)
                restrict(me, RestrictionKind.CHANGE_POSITION, turn)
            }
            if (variant == 7) {
                me.normalSummonsUsed = 1
                foe.monsterZones[0] = monster("相手の壁")
                for (zone in me.spellTrapZones.indices) me.spellTrapZones[zone] = card("埋め$zone", CardKind.SPELL)
            }

            for (asSet in listOf(false, true)) {
                assertEquals(
                    engine.canNormalSummon(handMonster, me, asSet),
                    engine.whyCannotNormalSummon(handMonster, me, asSet) == null
                )
            }
            assertEquals(engine.canSetSpellTrap(handTrap, me), engine.whyCannotSetSpellTrap(handTrap, me) == null)
            assertEquals(engine.canChangePosition(fielded, me), engine.whyCannotChangePosition(fielded, me) == null)
            assertEquals(engine.canAttack(fielded), engine.whyCannotAttack(fielded) == null)
            assertEquals(
                engine.canAttack(fielded) && engine.canAttackDirectlyWith(fielded),
                engine.whyCannotAttackDirectly(fielded) == null
            )
            for (inst in listOf(handMonster, handTrap, fielded)) {
                assertEquals(
                    engine.activatableCards(me).any { it === inst },
                    engine.activationRefusal(inst, me) == null
                )
            }
            checked++
        }
        assertEquals(2 * phases.size * 2 * 8, checked)
    }
}
