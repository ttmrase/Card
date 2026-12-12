package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * エンジンが画面に出す合図 SET・FLIPPED・STRIKE・NEGATED・ADDED_TO_HAND の、出る場面・順番・中身。
 * 場面ごとに、積まれた合図の並びをそのまま比べる（ルールは変えず、合図を足しただけであることも見る）。
 */
class EngineSignalTest {

    private val script = Scripted()

    private fun game(phase: Phase = Phase.MAIN1): Triple<GameState, GameEngine, Pair<PlayerState, PlayerState>> {
        val (state, engine) = scriptedGame(script, turn = 3, phase = phase)
        state.signals.clear()
        return Triple(state, engine, state.players[0] to state.players[1])
    }

    private fun kinds(state: GameState) = state.signals.map { it.kind }

    private fun monster(name: String, atk: Int = 1000, def: Int = 1000) =
        testCard(name, CardKind.MONSTER, atk = atk, def = def).also { it.summonedOnTurn = 1 }

    private fun negationTrap() = testCard(
        "打ち消しの罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(NegateAction))))
    )

    private fun answerResponsesWith(trap: CardInstance) {
        script.cards = { if (it.info.purpose == PromptPurpose.RESPONSE) listOf(trap) else null }
    }

    // -- セット ---------------------------------------------------------------

    @Test
    fun `setting a monster from the hand signals SET without its name`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val m = testCard("伏せ兵", CardKind.MONSTER)
        a.hand += m

        assertTrue(engine.normalSummon(m, a, asSet = true))

        assertEquals(listOf(BoardSignalKind.SET), kinds(state))
        val set = state.signals.single()
        assertSame(m, set.card)
        assertEquals(0, set.playerIndex)
        assertEquals(ZoneType.HAND, set.from)
        assertEquals(ZoneType.MONSTER_ZONE, set.to)
        assertEquals("A", set.text)
        assertEquals("相手には何のカードか見せない", setOf(1), set.cardHiddenFrom)
        assertTrue(set.cardKnownTo(0))
        assertFalse(set.cardKnownTo(1))
        assertFalse(set.cardKnownTo(null))
    }

    @Test
    fun `setting a spell or trap from the hand signals SET`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val trap = testCard("伏せ罠", CardKind.TRAP)
        a.hand += trap

        assertTrue(engine.setSpellTrap(trap, a))

        val set = state.signals.single()
        assertEquals(BoardSignalKind.SET, set.kind)
        assertEquals(ZoneType.SPELL_TRAP_ZONE, set.to)
        assertEquals(ZoneType.HAND, set.from)
        assertFalse(set.text.contains("伏せ罠"))
    }

    @Test
    fun `setting a card from the deck by an effect signals SET from the deck`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val wanted = testCard("呼ばれる罠", CardKind.TRAP)
        a.deck += wanted
        val setter = testSpell("仕掛け", SetSpellTrapAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK)))
        a.hand += setter

        assertTrue(engine.activateCard(setter, a))

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.TARGETED, BoardSignalKind.SET),
            kinds(state)
        )
        val set = state.signals.last()
        assertSame(wanted, set.card)
        assertEquals(ZoneType.DECK, set.from)
        assertEquals(ZoneType.SPELL_TRAP_ZONE, set.to)
        assertTrue(state.signals.none { it.text.contains("呼ばれる罠") })
    }

    @Test
    fun `turning a face-up monster face-down by an effect signals SET in place`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val target = monster("表の者")
        b.monsterZones[0] = target
        val turner = testSpell(
            "裏返し", ChangePositionAction(CardScope(who = PlayerRef.OPPONENT), Position.FACE_DOWN_DEFENSE)
        )
        a.hand += turner

        assertTrue(engine.activateCard(turner, a))

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.TARGETED, BoardSignalKind.SET),
            kinds(state)
        )
        val set = state.signals.last()
        assertEquals(ZoneType.MONSTER_ZONE, set.from)
        assertEquals(ZoneType.MONSTER_ZONE, set.to)
        assertEquals(1, set.playerIndex)
    }

    // -- 反転 ---------------------------------------------------------------

    @Test
    fun `a flip summon signals FLIPPED with its name`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val m = monster("反転する者")
        m.faceDown = true
        m.position = Position.DEFENSE
        a.monsterZones[0] = m

        assertTrue(engine.changePosition(m, a))

        val flipped = state.signals.single()
        assertEquals(BoardSignalKind.FLIPPED, flipped.kind)
        assertEquals(FlipCause.FLIP_SUMMON, flipped.flip)
        assertEquals("「反転する者」", flipped.text)
        assertTrue("表になったので両方に見せてよい", flipped.cardKnownTo(null))
    }

    @Test
    fun `changing a face-up monster's position signals nothing`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val m = monster("構え直す者")
        a.monsterZones[0] = m

        assertTrue(engine.changePosition(m, a))

        assertTrue(state.signals.isEmpty())
    }

    @Test
    fun `an effect that turns a monster face-up signals FLIPPED by effect`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val hidden = monster("潜む者")
        hidden.faceDown = true
        hidden.position = Position.DEFENSE
        b.monsterZones[0] = hidden
        val turner = testSpell("照らし", ChangePositionAction(CardScope(who = PlayerRef.OPPONENT), Position.ATTACK))
        a.hand += turner

        assertTrue(engine.activateCard(turner, a))

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.TARGETED, BoardSignalKind.FLIPPED),
            kinds(state)
        )
        assertEquals(FlipCause.EFFECT, state.signals.last().flip)
        assertEquals("裏側のまま対象になった", "裏側のカード", state.signals[1].text)
    }

    // -- 戦闘 ---------------------------------------------------------------

    private fun battle(attackerAtk: Int, target: CardInstance?, prepare: (GameState) -> Unit = {}): Pair<GameState, CardInstance> =
        runBlocking {
            val (state, engine, players) = game(Phase.BATTLE)
            val (a, b) = players
            val attacker = monster("攻め手", atk = attackerAtk)
            a.monsterZones[0] = attacker
            if (target != null) b.monsterZones[0] = target
            prepare(state)
            state.signals.clear()
            engine.declareAttack(attacker, target)
            state to attacker
        }

    @Test
    fun `attacking a face-down monster flips it before the strike`() {
        val hidden = monster("伏せた壁", atk = 500, def = 1200).also {
            it.faceDown = true
            it.position = Position.DEFENSE
        }
        val (state, attacker) = battle(1800, hidden)

        assertEquals(
            listOf(BoardSignalKind.ATTACK, BoardSignalKind.FLIPPED, BoardSignalKind.STRIKE, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        val attack = state.signals[0]
        assertEquals("宣言の時点では、攻撃された裏側のカードは相手に見えない", setOf(0), attack.targetHiddenFrom)
        assertEquals(FlipCause.ATTACKED, state.signals[1].flip)
        val strike = state.signals[2]
        assertSame(attacker, strike.card)
        assertSame(hidden, strike.target)
        val result = strike.battle!!
        assertEquals(BattleOutcome.ATTACKER_WINS, result.outcome)
        assertTrue(result.defenderInDefense)
        assertEquals(1800, result.attack)
        assertEquals(1200, result.defense)
        assertEquals(listOf(hidden), result.destroyed)
        assertEquals(0, result.damage)
        assertNull(result.damagedPlayer)
        assertSame(hidden, state.signals[3].card)
    }

    @Test
    fun `beating a weaker attacker strikes, damages, then destroys`() {
        val weak = monster("弱い者", atk = 1000)
        val (state, _) = battle(1800, weak)

        assertEquals(
            listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        val strike = state.signals[1]
        assertEquals(BattleOutcome.ATTACKER_WINS, strike.battle!!.outcome)
        assertEquals(800, strike.amount)
        assertEquals(1, strike.battle!!.damagedPlayer)
        // 当たった瞬間の計算と、実際に起きたことが合う。
        val damage = state.signals[2]
        assertEquals(800, damage.amount)
        assertEquals(1, damage.playerIndex)
        assertSame(weak, state.signals[3].card)
    }

    @Test
    fun `attacking a stronger monster destroys the attacker and damages its player`() {
        val strong = monster("強い者", atk = 2500)
        val (state, attacker) = battle(1800, strong)

        assertEquals(
            listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        val result = state.signals[1].battle!!
        assertEquals(BattleOutcome.DEFENDER_WINS, result.outcome)
        assertEquals(listOf(attacker), result.destroyed)
        assertEquals(700, result.damage)
        assertEquals(0, result.damagedPlayer)
        assertEquals(0, state.signals[2].playerIndex)
        assertSame(attacker, state.signals[3].card)
    }

    @Test
    fun `equal attackers both go and the defender goes first`() {
        val twin = monster("互角の者", atk = 1800)
        val (state, attacker) = battle(1800, twin)

        assertEquals(
            listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DESTROYED, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        val result = state.signals[1].battle!!
        assertEquals(BattleOutcome.BOTH_DESTROYED, result.outcome)
        assertEquals(listOf(twin, attacker), result.destroyed)
        assertEquals(0, result.damage)
        assertSame(twin, state.signals[2].card)
        assertSame(attacker, state.signals[3].card)
    }

    @Test
    fun `a higher defense blocks the attack and hurts the attacker's player`() {
        val wall = monster("堅い壁", atk = 0, def = 2400).also { it.position = Position.DEFENSE }
        val (state, _) = battle(1800, wall)

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE), kinds(state))
        val result = state.signals[1].battle!!
        assertEquals(BattleOutcome.BLOCKED, result.outcome)
        assertTrue(result.destroyed.isEmpty())
        assertEquals(600, result.damage)
        assertEquals(0, result.damagedPlayer)
    }

    @Test
    fun `an equal defense is a standoff with nothing after the strike`() {
        val wall = monster("同じ壁", atk = 0, def = 1800).also { it.position = Position.DEFENSE }
        val (state, _) = battle(1800, wall)

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE), kinds(state))
        assertEquals(BattleOutcome.STANDOFF, state.signals[1].battle!!.outcome)
    }

    @Test
    fun `a protected monster survives and the strike says so`() {
        val tough = monster("不壊の者", atk = 1000).also { it.turnProtections += ProtectionKind.BATTLE_DESTRUCTION }
        val (state, _) = battle(1800, tough)

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE), kinds(state))
        val result = state.signals[1].battle!!
        assertEquals(BattleOutcome.ATTACKER_WINS, result.outcome)
        assertTrue(result.destroyed.isEmpty())
        assertEquals(listOf(tough), result.survived)
    }

    @Test
    fun `damage stopped by a restriction is marked as prevented`() {
        val weak = monster("弱い者", atk = 1000)
        val (state, _) = battle(1800, weak) { s ->
            s.players[1].restrictions += PlayRestriction(RestrictionKind.TAKE_BATTLE_DAMAGE, emptyList(), false, s.turn)
        }

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DESTROYED), kinds(state))
        val result = state.signals[1].battle!!
        assertEquals(0, result.damage)
        assertTrue(result.damagePrevented)
        assertNull(result.damagedPlayer)
    }

    @Test
    fun `a direct attack strikes the player`() {
        val (state, attacker) = battle(1800, null)

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE), kinds(state))
        val strike = state.signals[1]
        assertSame(attacker, strike.card)
        assertNull(strike.target)
        assertEquals(BattleOutcome.DIRECT, strike.battle!!.outcome)
        assertEquals(1800, strike.amount)
        assertEquals("「攻め手」→B", strike.text)
    }

    // -- 無効 ---------------------------------------------------------------

    @Test
    fun `a negated attack signals NEGATED and never strikes`() = runBlocking {
        val (state, engine, players) = game(Phase.BATTLE)
        val (a, b) = players
        val attacker = monster("攻め手", atk = 1800)
        a.monsterZones[0] = attacker
        val trap = setTrap(b, negationTrap())
        answerResponsesWith(trap)

        engine.declareAttack(attacker, null)

        assertEquals(listOf(BoardSignalKind.ATTACK, BoardSignalKind.ACTIVATED, BoardSignalKind.NEGATED), kinds(state))
        val negated = state.signals.last()
        assertEquals(NegatedAction.ATTACK, negated.negated)
        assertSame(attacker, negated.card)
        assertSame(trap, negated.by)
        assertEquals("「攻め手」の攻撃", negated.text)
        assertEquals("ダメージは無い", 8000, b.life)
    }

    @Test
    fun `a negated activation signals NEGATED after the answer`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val spell = testSpell("引き寄せ", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        a.deck += testCard("山札", CardKind.MONSTER)
        val trap = setTrap(b, negationTrap())
        answerResponsesWith(trap)

        engine.activateCard(spell, a)

        // 「無効にし、そのカードを破壊する」：無効にした魔法も破壊する（レビュー b4 の R3-4 から。それまでは黙って墓地へ行き、
        // 破壊の合図は無かった）。無効の合図は、その破壊より先。
        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.ACTIVATED, BoardSignalKind.NEGATED, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        val negated = state.signals[2]
        assertEquals(NegatedAction.ACTIVATION, negated.negated)
        assertSame(spell, negated.card)
        assertSame(trap, negated.by)
        assertEquals(0, negated.playerIndex)
        assertSame(spell, state.signals[3].card)
    }

    @Test
    fun `a negated summon signals NEGATED then the destruction`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val m = testCard("出る者", CardKind.MONSTER)
        a.hand += m
        val trap = setTrap(b, negationTrap())
        answerResponsesWith(trap)

        engine.normalSummon(m, a, asSet = false)

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.NEGATED, BoardSignalKind.DESTROYED),
            kinds(state)
        )
        assertEquals(NegatedAction.SUMMON, state.signals[1].negated)
        assertSame(m, state.signals[1].card)
        assertSame(m, state.signals[2].card)
    }

    @Test
    fun `an answer that does not negate signals no NEGATED`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val spell = testSpell("引き寄せ", DrawAction(PlayerRef.SELF, 1))
        a.hand += spell
        a.deck += testCard("山札", CardKind.MONSTER)
        b.deck += testCard("相手の山札", CardKind.MONSTER)
        val trap = setTrap(
            b, testCard("ただの罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))))
        )
        answerResponsesWith(trap)

        engine.activateCard(spell, a)

        assertTrue(BoardSignalKind.NEGATED !in kinds(state))
    }

    // -- 手札に加える ---------------------------------------------------------------

    @Test
    fun `a search from the deck signals ADDED_TO_HAND without the name`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val wanted = testCard("探し物", CardKind.MONSTER)
        a.deck += wanted
        val search = testSpell("探索", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK)))
        a.hand += search

        assertTrue(engine.activateCard(search, a))

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.TARGETED, BoardSignalKind.ADDED_TO_HAND),
            kinds(state)
        )
        val added = state.signals.last()
        assertSame(wanted, added.card)
        assertEquals(ZoneType.DECK, added.from)
        assertEquals(ZoneType.HAND, added.to)
        assertEquals(0, added.playerIndex)
        assertEquals("カード（デッキから）", added.text)
        assertEquals(setOf(1), added.cardHiddenFrom)
    }

    @Test
    fun `a salvage from the graveyard signals ADDED_TO_HAND with the name`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val back = testCard("戻る者", CardKind.MONSTER)
        a.graveyard += back
        val salvage = testSpell("回収", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD)))
        a.hand += salvage

        assertTrue(engine.activateCard(salvage, a))

        val added = state.signals.single { it.kind == BoardSignalKind.ADDED_TO_HAND }
        assertEquals(ZoneType.GRAVEYARD, added.from)
        assertEquals("墓地で見えていたので名前を出してよい", "「戻る者」（墓地から）", added.text)
    }

    @Test
    fun `a card bounced from the field signals RETURNED to the hand, not ADDED_TO_HAND`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val shown = monster("表の者")
        b.monsterZones[0] = shown
        val bounce = testSpell("突風", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand += bounce

        assertTrue(engine.activateCard(bounce, a))

        assertEquals(
            listOf(BoardSignalKind.ACTIVATED, BoardSignalKind.TARGETED, BoardSignalKind.RETURNED),
            kinds(state)
        )
        assertEquals(ZoneType.HAND, state.signals.last().to)
    }

    @Test
    fun `a card returned to the deck signals RETURNED with the deck as destination`() = runBlocking {
        val (state, engine, players) = game()
        val (a, b) = players
        val shown = monster("表の者")
        b.monsterZones[0] = shown
        val spin = testSpell("渦", ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand += spin

        assertTrue(engine.activateCard(spin, a))

        assertEquals(ZoneType.DECK, state.signals.last { it.kind == BoardSignalKind.RETURNED }.to)
    }

    @Test
    fun `a cost that returns a card from the graveyard to the hand signals ADDED_TO_HAND`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val back = testCard("拾う者", CardKind.MONSTER)
        a.graveyard += back
        a.deck += testCard("山札", CardKind.MONSTER)
        val spell = testSpell(
            "拾い読み", DrawAction(PlayerRef.SELF, 1),
            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD), MoveDestination.HAND))
        )
        a.hand += spell

        assertTrue(engine.activateCard(spell, a))

        assertEquals(
            listOf(BoardSignalKind.ADDED_TO_HAND, BoardSignalKind.ACTIVATED, BoardSignalKind.DRAW),
            kinds(state)
        )
        assertEquals(ZoneType.GRAVEYARD, state.signals[0].from)
    }

    @Test
    fun `a draw carries the drawn cards and is never also an ADDED_TO_HAND`() = runBlocking {
        val (state, engine, players) = game()
        val (a, _) = players
        val top = testCard("一枚目", CardKind.MONSTER)
        val next = testCard("二枚目", CardKind.MONSTER)
        a.deck += listOf(top, next)

        engine.draw(a, 2)

        assertEquals(listOf(BoardSignalKind.DRAW), kinds(state))
        val draw = state.signals.single()
        assertEquals(2, draw.amount)
        assertEquals(listOf(top, next), draw.cards)
    }
}
