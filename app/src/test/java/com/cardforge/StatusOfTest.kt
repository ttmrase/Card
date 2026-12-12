package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class NoAnswers : Interaction {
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
 * 盤面でいま効いているものを、言葉で読めること。
 * 色や印だけでは「何が・誰のせいで・いつまで」が分からないので、文と出どころと期間を返す。
 * 返したものは、実際の判定（耐性・攻撃の封じ・攻撃力・制限・許可）と食い違わないこと。
 */
class StatusOfTest {

    private fun game(turn: Int = 2, phase: Phase = Phase.MAIN1): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = turn
        state.phase = phase
        return state to GameEngine(state, NoAnswers())
    }

    private fun monster(
        name: String,
        effect: EffectText? = null,
        attributeId: String? = null,
        selfRestrictions: List<RestrictionKind> = emptyList(),
        selfPermissions: List<PermissionKind> = emptyList()
    ) = CardInstance(
        newId(),
        CardDef(
            id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1500, def = 1000,
            effect = effect, attributeId = attributeId,
            selfRestrictions = selfRestrictions, selfPermissions = selfPermissions
        )
    )

    private fun spell(name: String, effect: EffectText? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect))

    private fun continuous(vararg actions: Action) = EffectText(
        clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = actions.toList()))
    )

    /** 自分フィールドの全てのモンスター。 */
    private val myMonsters = CardScope(
        who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL
    )
    private val itself = CardScope(selfOnly = true)

    private fun List<StatusLine>.of(kind: StatusKind) = filter { it.kind == kind }

    // --- 何も無いとき -------------------------------------------------------

    @Test
    fun `a plain monster has no status`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        me.monsterZones[0] = scout

        assertTrue(engine.statusOf(scout).isEmpty())
        assertTrue(engine.playerStatus(me).isEmpty())
        // どこにも無いカードを渡しても落ちない。
        assertTrue(engine.statusOf(monster("場外")).isEmpty())
    }

    // --- 耐性 ---------------------------------------------------------------

    @Test
    fun `a protection from a continuous card names the card and lasts while it stays`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        val banner = spell("守りの旗", continuous(GrantProtectionAction(myMonsters, ProtectionKind.BATTLE_DESTRUCTION)))
        me.monsterZones[0] = scout
        me.spellTrapZones[0] = banner

        val line = engine.statusOf(scout).single()

        assertEquals(StatusKind.PROTECTION, line.kind)
        assertEquals("戦闘では破壊されない", line.text)
        assertTrue(line.source === banner)
        assertEquals(StatusDuration.WHILE_SOURCE, line.duration)
        assertEquals("「守りの旗」の効果：戦闘では破壊されない（そのカードがある間）", line.sentence)
        assertTrue(engine.hasProtection(scout, ProtectionKind.BATTLE_DESTRUCTION))

        // 旗が無くなれば、耐性も一覧から消える。
        me.spellTrapZones[0] = null
        assertTrue(engine.statusOf(scout).isEmpty())
        assertFalse(engine.hasProtection(scout, ProtectionKind.BATTLE_DESTRUCTION))
    }

    @Test
    fun `a protection against effects says whose effects`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        me.monsterZones[0] = scout
        me.spellTrapZones[0] = spell(
            "結界",
            continuous(GrantProtectionAction(myMonsters, ProtectionKind.EFFECT_DESTRUCTION, PlayerRef.OPPONENT))
        )

        assertEquals("相手の効果では破壊されない", engine.statusOf(scout).single().text)
    }

    @Test
    fun `a protection given by an activated effect lasts this turn and has no source`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        me.monsterZones[0] = scout
        scout.turnProtections.add(ProtectionKind.NOT_TARGETED)

        val line = engine.statusOf(scout).single()

        assertEquals(StatusKind.PROTECTION, line.kind)
        assertEquals("効果の対象にならない", line.text)
        assertNull(line.source)
        assertEquals(StatusDuration.THIS_TURN, line.duration)
        assertEquals("効果の対象にならない（このターンの間）", line.sentence)
    }

    @Test
    fun `a card's own continuous protection is written without a source`() {
        val (state, engine) = game()
        val me = state.players[0]
        val wall = monster("鉄壁", continuous(GrantProtectionAction(itself, ProtectionKind.BATTLE_DESTRUCTION)))
        me.monsterZones[0] = wall

        val line = engine.statusOf(wall).single()

        assertTrue(line.intrinsic)
        assertEquals("戦闘では破壊されない", line.sentence)
    }

    // --- 攻撃の封じ ---------------------------------------------------------

    @Test
    fun `an attack lock is listed with its source or its duration`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        me.monsterZones[0] = scout

        scout.attackLockedThisTurn = true
        val thisTurn = engine.statusOf(scout).single()
        assertEquals(StatusKind.ATTACK_LOCK, thisTurn.kind)
        assertEquals("攻撃できない（このターンの間）", thisTurn.sentence)
        scout.attackLockedThisTurn = false

        val chains = spell(
            "鎖",
            continuous(
                PreventAttackAction(
                    CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
                )
            )
        )
        foe.spellTrapZones[0] = chains
        val held = engine.statusOf(scout).single()
        assertEquals(StatusKind.ATTACK_LOCK, held.kind)
        assertTrue(held.source === chains)
        assertEquals("「鎖」の効果：攻撃できない（そのカードがある間）", held.sentence)
        assertTrue(engine.isAttackLocked(scout))
        assertFalse(engine.canAttack(scout))
    }

    // --- 攻撃力・守備力 -----------------------------------------------------

    @Test
    fun `stat changes are listed with amount and source and add up to the shown attack`() {
        val (state, engine) = game()
        val me = state.players[0]
        val scout = monster("斥候")
        val drum = spell("陣太鼓", continuous(ModifyStatAction(myMonsters, StatKind.ATK, 500)))
        me.monsterZones[0] = scout
        me.spellTrapZones[0] = drum
        scout.atkMod = -200
        scout.defMod = 300

        val stats = engine.statusOf(scout).of(StatusKind.STAT)

        assertEquals(listOf("攻撃力 -200", "守備力 +300", "攻撃力 +500"), stats.map { it.text })
        // 発動した効果による増減は、どのカードのものか残っていない。フィールドにある間続く。
        assertNull(stats[0].source)
        assertEquals(StatusDuration.WHILE_ON_FIELD, stats[0].duration)
        assertEquals("攻撃力 -200（フィールドにある間）", stats[0].sentence)
        // 永続の効果による増減は、出どころが分かる。
        assertTrue(stats[2].source === drum)
        assertEquals("「陣太鼓」の効果：攻撃力 +500（そのカードがある間）", stats[2].sentence)

        // 並べた増減を足すと、画面に出る攻撃力になる。
        val atkLines = stats.filter { it.text.startsWith("攻撃力") }
        assertEquals(engine.atkOf(scout), scout.card.atk + atkLines.sumOf { it.amount })
        assertEquals(1800, engine.atkOf(scout))
    }

    @Test
    fun `a stat change aimed at other cards is not listed`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        val other = monster("敵兵")
        me.monsterZones[0] = scout
        foe.monsterZones[0] = other
        me.spellTrapZones[0] = spell("陣太鼓", continuous(ModifyStatAction(myMonsters, StatKind.ATK, 500)))

        assertEquals(1, engine.statusOf(scout).size)
        assertTrue(engine.statusOf(other).isEmpty())
    }

    // --- カードに当たっている制限と許可 -------------------------------------

    @Test
    fun `a card's own rules are listed as its own`() {
        val (state, engine) = game()
        val me = state.players[0]
        val guard = monster(
            "番兵",
            selfRestrictions = listOf(RestrictionKind.ATTACK),
            selfPermissions = listOf(PermissionKind.MUST_BE_ATTACKED)
        )
        me.monsterZones[0] = guard

        val lines = engine.statusOf(guard)

        assertEquals(
            listOf(
                "このカードは攻撃できない",
                "このカードがフィールドに存在する限り、相手は他のモンスターを攻撃できない"
            ),
            lines.map { it.sentence }
        )
        assertEquals(listOf(StatusKind.RESTRICTION, StatusKind.PERMISSION), lines.map { it.kind })
        assertTrue(lines.all { it.intrinsic })
    }

    @Test
    fun `a restriction on the player shows on the monsters it hits and only there`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val dark = monster("闇の兵", attributeId = "dark")
        val light = monster("光の兵", attributeId = "light")
        val enemy = monster("敵兵", attributeId = "dark")
        me.monsterZones[0] = dark
        me.monsterZones[1] = light
        foe.monsterZones[0] = enemy
        me.restrictions.add(
            PlayRestriction(RestrictionKind.ATTACK, listOf(AttributeFilter("dark")), false, state.turn)
        )

        val line = engine.statusOf(dark).single()
        assertEquals(StatusKind.RESTRICTION, line.kind)
        assertTrue(line.text, line.text.startsWith("Aの") && line.text.endsWith("は攻撃できない"))
        assertEquals(StatusDuration.THIS_TURN, line.duration)
        assertNull(line.source)

        assertTrue(engine.statusOf(light).isEmpty())
        assertTrue(engine.statusOf(enemy).isEmpty())
    }

    @Test
    fun `a summon restriction shows on a monster in hand and not on one already on the field`() {
        val (state, engine) = game()
        val me = state.players[0]
        val inHand = monster("手札の兵")
        val onField = monster("場の兵")
        val inHandSpell = spell("手札の魔法")
        me.hand.add(inHand)
        me.hand.add(inHandSpell)
        me.monsterZones[0] = onField
        me.restrictions.add(PlayRestriction(RestrictionKind.SPECIAL_SUMMON, emptyList(), false, state.turn + 1))

        val line = engine.statusOf(inHand).single()
        assertEquals("Aはモンスターを特殊召喚できない（次のターンの終わりまで）", line.sentence)
        assertTrue(engine.statusOf(onField).isEmpty())
        assertTrue(engine.statusOf(inHandSpell).isEmpty())
    }

    @Test
    fun `a continuous restriction on the opponent names its source on their monsters`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        val fog = spell("濃霧", continuous(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.ATTACK)))
        me.monsterZones[0] = scout
        foe.spellTrapZones[0] = fog

        val line = engine.statusOf(scout).single()

        assertEquals(StatusKind.RESTRICTION, line.kind)
        assertTrue(line.source === fog)
        assertEquals("「濃霧」の効果：Aのモンスターは攻撃できない（そのカードがある間）", line.sentence)
        assertFalse(engine.canAttack(scout))
    }

    @Test
    fun `cannot be attacked is read from the attacking side's restriction`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        val enemy = monster("敵兵")
        me.monsterZones[0] = scout
        foe.monsterZones[0] = enemy
        // 相手（B）は、Aのモンスターを攻撃対象にできない。
        foe.restrictions.add(PlayRestriction(RestrictionKind.BE_ATTACKED, emptyList(), false, state.turn))

        val line = engine.statusOf(scout).single()
        assertEquals("Bはモンスターを攻撃対象にできない（このターンの間）", line.sentence)
        // 制限を課されている側のモンスターには出さない。
        assertTrue(engine.statusOf(enemy).isEmpty())
    }

    @Test
    fun `a permission to attack directly shows on the monsters it covers`() {
        val (state, engine) = game(phase = Phase.BATTLE)
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        me.monsterZones[0] = scout
        foe.monsterZones[0] = monster("敵兵")
        val path = spell("抜け道", continuous(PermitAction(PlayerRef.SELF, PermissionKind.DIRECT_ATTACK)))
        me.spellTrapZones[0] = path

        val line = engine.statusOf(scout).single()

        assertEquals(StatusKind.PERMISSION, line.kind)
        assertTrue(line.source === path)
        assertEquals(
            "「抜け道」の効果：Aのモンスターは、相手にモンスターがいても直接攻撃できる（そのカードがある間）",
            line.sentence
        )
        assertTrue(engine.canAttackDirectlyWith(scout))
    }

    // --- 見えないカード -----------------------------------------------------

    @Test
    fun `nothing that depends on the contents is told about a card the viewer cannot see`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val hiddenOne = monster(
            "伏せた闇の兵", attributeId = "dark",
            selfRestrictions = listOf(RestrictionKind.ATTACK)
        )
        hiddenOne.faceDown = true
        foe.monsterZones[0] = hiddenOne
        // 闇属性だけを強くする効果と、誰にでも掛かる耐性。
        foe.spellTrapZones[0] = spell(
            "闇の祭壇",
            continuous(
                ModifyStatAction(myMonsters.copy(filters = listOf(AttributeFilter("dark"))), StatKind.ATK, 400),
                GrantProtectionAction(myMonsters, ProtectionKind.BATTLE_DESTRUCTION)
            )
        )
        foe.restrictions.add(
            PlayRestriction(RestrictionKind.CHANGE_POSITION, listOf(AttributeFilter("dark")), false, state.turn)
        )
        hiddenOne.turnProtections.add(ProtectionKind.NOT_TARGETED)

        // 持ち主には、実際に効いているものが全て見える。
        // 属性で絞った攻撃力アップは、裏側のカードにはそもそも効かない（エンジンの決まり）ので出ない。
        val own = engine.statusOf(hiddenOne, viewer = foe)
        assertEquals(
            listOf(StatusKind.PROTECTION, StatusKind.PROTECTION, StatusKind.RESTRICTION, StatusKind.RESTRICTION),
            own.map { it.kind }
        )
        assertEquals(own, engine.statusOf(hiddenOne))
        assertEquals(hiddenOne.card.atk, engine.atkOf(hiddenOne))

        // 相手には、中身を知らなくても分かるものだけ。
        val seen = engine.statusOf(hiddenOne, viewer = me)
        assertEquals(
            listOf("効果の対象にならない", "戦闘では破壊されない"),
            seen.map { it.text }
        )
        assertTrue(seen.none { it.kind == StatusKind.STAT || it.kind == StatusKind.RESTRICTION })
    }

    @Test
    fun `nothing is told about a hand card or a set spell the viewer cannot see`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val inHand = monster("相手の手札")
        val set = spell("伏せた魔法")
        set.faceDown = true
        foe.hand.add(inHand)
        foe.spellTrapZones[0] = set
        foe.restrictions.add(PlayRestriction(RestrictionKind.NORMAL_SUMMON, emptyList(), false, state.turn))
        foe.restrictions.add(PlayRestriction(RestrictionKind.ACTIVATE_SPELL, emptyList(), false, state.turn))

        // 持ち主には出る。
        assertEquals(1, engine.statusOf(inHand, viewer = foe).size)
        assertEquals(1, engine.statusOf(set, viewer = foe).size)
        // 相手には出さない（モンスターか魔法かが分かってしまう）。
        assertTrue(engine.statusOf(inHand, viewer = me).isEmpty())
        assertTrue(engine.statusOf(set, viewer = me).isEmpty())
        // プレイヤーに掛かっている制限そのものは、誰でも読める。
        assertEquals(2, engine.playerStatus(foe, viewer = me).size)
    }

    // --- プレイヤー ---------------------------------------------------------

    @Test
    fun `a player's restrictions carry their duration and the continuous ones their source`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        me.restrictions.add(PlayRestriction(RestrictionKind.SPECIAL_SUMMON, emptyList(), false, state.turn))
        me.restrictions.add(PlayRestriction(RestrictionKind.ACTIVATE_TRAP, emptyList(), false, state.turn + 1))
        // 期限の切れたものは出さない。
        me.restrictions.add(PlayRestriction(RestrictionKind.ATTACK, emptyList(), false, state.turn - 1))
        val seal = spell("封印", continuous(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.ACTIVATE_SPELL)))
        foe.spellTrapZones[0] = seal

        val lines = engine.playerStatus(me)

        assertEquals(
            listOf(
                "Aはモンスターを特殊召喚できない（このターンの間）",
                "Aは罠カードを発動できない（次のターンの終わりまで）",
                "「封印」の効果：Aは魔法カードを発動できない（そのカードがある間）"
            ),
            lines.map { it.sentence }
        )
        assertTrue(lines.all { it.kind == StatusKind.RESTRICTION })
        assertTrue(lines[2].source === seal)
        // 相手には掛かっていない。
        assertTrue(engine.playerStatus(foe).isEmpty())
    }

    @Test
    fun `a player's permissions and extra summons are listed`() {
        val (state, engine) = game()
        val me = state.players[0]
        me.permissions.add(PlayPermission(PermissionKind.DIRECT_ATTACK, emptyList(), false, state.turn))
        me.normalSummonLimit = 2
        me.normalSummonsUsed = 1

        val lines = engine.playerStatus(me)

        assertEquals(
            listOf(
                "Aは通常召喚（セット）を2回まで行える（あと1回）（このターンの間）",
                "Aのモンスターは、相手にモンスターがいても直接攻撃できる（このターンの間）"
            ),
            lines.map { it.sentence }
        )
        assertTrue(lines.all { it.kind == StatusKind.PERMISSION })
    }

    @Test
    fun `a source the viewer cannot see is not named`() {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        // 手札にある間だけ働く永続の効果（相手には手札が見えない）。
        val lurker = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "潜む者", kind = CardKind.MONSTER, level = 4,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.CONTINUOUS,
                            locations = listOf(ActivationLocation.HAND),
                            actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.ATTACK))
                        )
                    )
                )
            )
        )
        foe.hand.add(lurker)
        val scout = monster("斥候")
        me.monsterZones[0] = scout

        // 効果が働いていること自体は伝える。どのカードかは伏せる。
        val mine = engine.playerStatus(me, viewer = me).single()
        assertNull(mine.source)
        assertEquals("Aのモンスターは攻撃できない（そのカードがある間）", mine.sentence)
        assertNull(engine.statusOf(scout, viewer = me).single().source)
        // 持ち主には見える。
        assertNotNull(engine.playerStatus(me, viewer = foe).single().source)
        assertTrue(engine.playerStatus(me).single().source === lurker)
    }

    // --- 実際の判定と食い違わない -------------------------------------------

    @Test
    fun `an effect that resolves shows up in the status it leaves behind`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        val enemy = monster("敵兵")
        me.monsterZones[0] = scout
        foe.monsterZones[0] = enemy
        val shield = spell(
            "盾の号令",
            EffectText(
                clauses = listOf(
                    EffectClause(
                        actions = listOf(
                            GrantProtectionAction(myMonsters, ProtectionKind.BATTLE_DESTRUCTION),
                            ModifyStatAction(myMonsters, StatKind.DEF, 700),
                            PreventAttackAction(
                                CardScope(
                                    who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE,
                                    selection = SelectionMode.ALL
                                )
                            ),
                            RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON)
                        )
                    )
                )
            )
        )
        me.hand.add(shield)

        assertTrue(engine.activateCard(shield, me))

        // 発動した効果が残したものも、どのカードの効果かを言う（b5: 効果を処理したときに出どころを残す）。
        assertEquals(
            listOf(
                "「盾の号令」の効果：戦闘では破壊されない（このターンの間）",
                "「盾の号令」の効果：守備力 +700（フィールドにある間）"
            ),
            engine.statusOf(scout).map { it.sentence }
        )
        assertEquals(listOf("「盾の号令」の効果：攻撃できない（このターンの間）"), engine.statusOf(enemy).map { it.sentence })
        assertEquals(
            listOf("「盾の号令」の効果：Bはモンスターを特殊召喚できない（このターンの間）"),
            engine.playerStatus(foe).map { it.sentence }
        )
    }
}
