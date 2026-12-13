package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 決まり K（レビュー b6 第8回の F8-1）：読むだけの問い合わせが見えないカードの中身を読むのは、見えないカードの決まり
 * （[GameEngine] の BlindRead・unknownAnswer・seenKind・levelForValue）を通るところだけ。それまでは、見積もりが動かした・
 * 表にした見えないカードを、決まりの外で読むところが5つ残っていた：
 *  a. モンスターゾーンに出した見えないカードの種類（数・表示形式の変更）
 *  b. 「1枚しか存在できない」が、表にした見えないカードの名前を読む
 *  c. 「直前に扱ったカードと同じ名前」が、扱った見えないカードの名前を読む（数・場合分けの【条件】）
 *  d. 「このカードを発動するターン、〜できない」が、見積もりが出した見えないカードの属性を読む
 *  e. 始めたときに働いていなかった相手の手札の永続効果が、見積もりの中で働き出す
 * どのテストも、見えないカード1枚だけが違う2つの盤面で、A が見るもの（光るか・一覧・断る理由の文）が同じかを確かめる
 * （07aa2ce ではどれも違った）。
 */
class BlindReadPolicyTest {
    private fun monster(name: String, owner: Int, level: Int = 4, attribute: String? = null, unique: UniqueScope? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = 1200, def = 800,
            attributeId = attribute, uniqueOnField = unique)).also { it.ownerIndex = owner }

    private fun spell(name: String, owner: Int) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))))))
            .also { it.ownerIndex = owner }

    /** A が [card] について見るもの：光るか・一覧・断る理由の文。 */
    private fun look(engine: GameEngine, a: PlayerState, card: CardInstance): List<Any?> = listOf(
        engine.isActivatable(card, a),
        engine.activatableCards(a).map { it.card.name },
        engine.activationRefusal(card, a)?.text
    )

    private fun all(who: PlayerRef, zone: ZoneType, vararg filters: CardFilter) =
        CardScope(who = who, zone = zone, filters = filters.toList(), selection = SelectionMode.ALL)

    @Test
    fun `a - a blind card summoned by the estimate is a monster in the monster zone, whatever it is`() {
        fun lookWith(hiddenIsMonster: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += if (hiddenIsMonster) monster("相手の兵", 1) else spell("相手の魔法", 1)
            a.deck += monster("山札", 0)
            val card = testSpell("奪って数える",
                SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)),
                DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.FIELD, KindFilter(CardKind.MONSTER)), multiplier = 2))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        // 出せたなら自分の場のモンスターは1体で、2枚引く（デッキは1枚）：どちらでも発動できない。
        val monster = lookWith(true)
        assertEquals(false, monster[0])
        assertEquals(monster, lookWith(false))
    }

    @Test
    fun `a - a blind card summoned by the estimate can have its position changed, whatever it is`() {
        fun lookWith(hiddenIsMonster: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += if (hiddenIsMonster) monster("相手の兵", 1) else spell("相手の魔法", 1)
            val card = testSpell("奪って構える",
                SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1)),
                ChangePositionAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, count = 1), Position.DEFENSE)
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val monster = lookWith(true)
        assertEquals(true, monster[0])
        assertEquals(monster, lookWith(false))
    }

    @Test
    fun `b - a flipped blind card neither blocks nor is read by a unique card's summon`() {
        fun lookWith(hiddenName: String): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            b.monsterZones[0] = monster(hiddenName, 1).also { it.summonedOnTurn = 1; it.faceDown = true; it.position = Position.DEFENSE }
            a.hand += monster("唯一の竜", 0, unique = UniqueScope.WHOLE_FIELD)
            val card = testSpell("暴いて呼ぶ",
                ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), Position.ATTACK),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val other = lookWith("別の兵")
        assertEquals(true, other[0])
        assertEquals(other, lookWith("唯一の竜"))
    }

    @Test
    fun `c - a same-name count after handling a blind card reads by the policy, not the blind card's name`() {
        fun lookWith(hiddenName: String): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += monster(hiddenName, 1)
            a.graveyard += monster("炎の竜", 0)
            a.deck += (0 until 2).map { monster("山札$it", 0) }
            val card = testSpell("除いて引く",
                BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1)),
                DrawAction(PlayerRef.SELF, countValue = CountValue(all(PlayerRef.SELF, ZoneType.GRAVEYARD, AffectedNameFilter()), multiplier = 3))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        // 同じ名前なら3枚引く（デッキは2枚）：見えないカードが何であっても、その場合を見て発動できない。
        val same = lookWith("炎の竜")
        assertEquals(false, same[0])
        assertEquals(same, lookWith("氷の兵"))
    }

    @Test
    fun `c - a same-name branch condition after handling a blind card is followed both ways`() {
        fun lookWith(hiddenName: String): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += monster(hiddenName, 1)
            a.graveyard += monster("炎の竜", 0)
            a.deck += monster("山札", 0)
            val card = testCard("除いて賭ける", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1))),
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(AffectedNameFilter())))),
                        actions = listOf(DrawAction(PlayerRef.SELF, 2))),
                    EffectBranch(actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
                )
            )))).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        val same = lookWith("炎の竜")
        assertEquals(false, same[0])
        assertEquals(same, lookWith("氷の兵"))
    }

    @Test
    fun `d - a play lock reads a blind card summoned by the estimate by the policy`() {
        fun lookWith(attribute: String): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            state.players[1].hand += monster("相手の兵", 1, attribute = attribute)
            a.hand += CardInstance(newId(), CardDef(id = newId(), name = "闇の号令", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(
                actions = listOf(RecoverAction(PlayerRef.SELF, 100)),
                playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, listOf(AttributeFilter("dark")), except = true))
            ))))).also { it.ownerIndex = 0 }
            val card = testSpell("奪って唱える",
                SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1)),
                ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.SPELL)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card)
        }
        // 出したモンスターが闇でなければ、闇の号令は発動できない：見えないカードが何であっても、その場合を見る。
        val light = lookWith("light")
        assertEquals(false, light[0])
        assertEquals(light, lookWith("dark"))
    }

    @Test
    fun `d - a play lock still reads an event that happened before the query as it was seen`() = runBlocking {
        // もう起きた出来事（表で特殊召喚された光のモンスター）は、出来事のときの見え方で読む：闇の号令は発動できない。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val shown = monster("光の兵", 0, attribute = "light")
        a.monsterZones[0] = shown
        state.eventsThisTurn += GameEvent(GameEventType.SPECIAL_SUMMONED, 0, shown)
        val lock = CardInstance(newId(), CardDef(id = newId(), name = "闇の号令", kind = CardKind.SPELL, effect = EffectText(clauses = listOf(EffectClause(
            actions = listOf(RecoverAction(PlayerRef.SELF, 100)),
            playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, listOf(AttributeFilter("dark")), except = true))
        ))))).also { it.ownerIndex = 0; a.hand += it }
        assertEquals(false, engine.isActivatable(lock, a))
    }

    @Test
    fun `e - a hidden hand lock that was off when the query started stays off in the estimate`() {
        fun lookWith(lockInHand: Boolean): List<Any?> = runBlocking {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            val lock = EffectText(clauses = listOf(EffectClause(
                mode = ActivationMode.CONTINUOUS,
                locations = listOf(ActivationLocation.HAND),
                conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER))))),
                actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON, duration = RestrictionDuration.THIS_TURN))
            )))
            b.hand += CardInstance(newId(), CardDef(id = newId(), name = "手札の番人", kind = CardKind.MONSTER, effect = if (lockInHand) lock else null)).also { it.ownerIndex = 1 }
            b.monsterZones[0] = monster("相手の表の兵", 1).also { it.summonedOnTurn = 1 }
            a.hand += monster("手札の兵", 0)
            val card = testSpell("壊して呼ぶ",
                DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)),
                SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
            ).also { it.ownerIndex = 0; a.hand += it }
            look(engine, a, card) + listOf(engine.playerStatus(b, a).map { it.text })
        }
        val none = lookWith(false)
        assertEquals(true, none[0])
        assertEquals(none, lookWith(true))
    }

    @Test
    fun `e - a hidden hand lock in force when the query started still applies`() = runBlocking {
        // 始めたときに働いていた手札の永続効果（状態の一覧に、出どころの名前を伏せて出ている）は、見積もりでも働く。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val b = state.players[1]
        b.graveyard += monster("相手の墓地の兵", 1)
        b.hand += CardInstance(newId(), CardDef(id = newId(), name = "手札の番人", kind = CardKind.MONSTER, effect = EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS,
            locations = listOf(ActivationLocation.HAND),
            conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER))))),
            actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON, duration = RestrictionDuration.THIS_TURN))
        ))))).also { it.ownerIndex = 1 }
        a.hand += monster("手札の兵", 0)
        val card = testSpell("呼ぶ",
            SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1))
        ).also { it.ownerIndex = 0; a.hand += it }
        assertEquals(true, engine.playerStatus(b, a).isNotEmpty() || engine.playerStatus(a, a).isNotEmpty())
        assertEquals(false, engine.isActivatable(card, a))
    }
}
