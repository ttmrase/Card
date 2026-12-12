package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 何でも「はい」と答え、カードは選べるだけ選ぶ相手。 */
private class Eager : Interaction {
    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = candidates.take(maxOf(min, 1).coerceAtMost(maxOf(max, 1)))

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
}

/**
 * 「理由が null ⇔ エンジンが実際にその操作を行う」。
 * 理由の関数どうしを比べるだけでなく、用意した盤面で本当に操作して確かめる。
 */
class ReasonAgreementTest {

    private val library = DefaultData.seed()

    private class Board(val state: GameState, val engine: GameEngine) {
        val me get() = state.players[0]
        val foe get() = state.players[1]
    }

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    private fun plain(name: String, level: Int = 4, atk: Int = 1500) = CardInstance(
        newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = 1000)
    )

    /** デッキ・墓地・手札にカードがあり、たいていの効果に処理する相手がいる盤面。 */
    private fun board(turn: Int, phase: Phase, turnPlayer: Int, variant: Int): Board {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), library.master)
        state.turn = turn
        state.phase = phase
        state.turnPlayerIndex = turnPlayer
        state.tokenDefs = library.cards.filter { it.isToken }
        val b = Board(state, GameEngine(state, Eager()))
        for (p in state.players) {
            library.cards.forEach { def -> p.deck.add(inst(def)) }
            library.cards.take(6).forEach { def -> p.graveyard.add(inst(def)) }
            repeat(3) { p.hand.add(plain("手札の札${p.index}-$it")) }
        }
        if (variant and 1 != 0) {
            b.me.monsterZones[3] = plain("自分の壁").also { it.summonedOnTurn = 0 }
            b.me.monsterZones[4] = plain("自分の壁2").also { it.summonedOnTurn = 0 }
        }
        if (variant and 2 != 0) {
            b.foe.monsterZones[3] = plain("相手の壁", atk = 500).also { it.summonedOnTurn = 0 }
            b.foe.spellTrapZones[3] = inst(library.cards.first { it.kind == CardKind.TRAP }).also {
                it.faceDown = true; it.setOnTurn = 0
            }
        }
        return b
    }

    @Test
    fun `activationRefusal agrees with what activateCard does for every starter card`() = runBlocking {
        val bad = mutableListOf<String>()
        var checked = 0
        val places = listOf("hand", "field-up", "set-earlier", "set-this-turn", "graveyard")
        // 速さのため、発動の時期が分かれるフェイズ（メイン・バトル・エンド）と、壁の有無の両端だけを見る。
        val phases = listOf(Phase.MAIN1, Phase.BATTLE, Phase.END)
        for (def in library.cards) for (place in places) for (phase in phases) for (tp in 0..1) for (v in listOf(0, 3)) {
            val turn = 2
            val b = board(turn, phase, tp, v)
            val card = inst(def)
            when (place) {
                "hand" -> b.me.hand.add(card)
                "graveyard" -> b.me.graveyard.add(card)
                else -> {
                    if (def.kind == CardKind.MONSTER) b.me.monsterZones[0] = card else b.me.spellTrapZones[0] = card
                    card.summonedOnTurn = 0
                    if (place != "field-up") {
                        card.faceDown = true
                        card.position = Position.DEFENSE
                        card.setOnTurn = if (place == "set-this-turn") turn else 0
                    }
                }
            }
            val reason = b.engine.activationRefusal(card, b.me)
            val why = b.engine.whyCannotActivate(card, b.me)
            val done = b.engine.activateCard(card, b.me)
            checked++
            if ((reason == null) != done || (why == null) != (reason == null)) {
                bad += "${def.kind}「${def.name}」@$place phase=$phase tp=$tp v=$v: refusal=${reason?.text} why=$why done=$done"
            }
        }
        assertTrue("食い違い ${bad.size}/$checked: ${bad.take(8)}", bad.isEmpty())
    }

    @Test
    fun `summon set position and attack reasons agree with what the engine does`() = runBlocking {
        val bad = mutableListOf<String>()
        fun check(what: String, reason: ActionRefusal?, done: Boolean) {
            if ((reason == null) != done) bad += "$what reason=${reason?.text} done=$done"
        }
        for (turn in listOf(1, 2)) for (phase in Phase.entries) for (tp in 0..1) for (v in 0 until 4) {
            val at = "turn=$turn phase=$phase tp=$tp v=$v"
            for (level in listOf(4, 6, 8)) for (asSet in listOf(false, true)) {
                val b = board(turn, phase, tp, v)
                val m = plain("召喚する者", level)
                b.me.hand.add(m)
                check("normalSummon L$level set=$asSet $at", b.engine.whyCannotNormalSummon(m, b.me, asSet), b.engine.normalSummon(m, b.me, asSet))
            }
            run {
                val b = board(turn, phase, tp, v)
                val t = inst(library.cards.first { it.kind == CardKind.TRAP })
                b.me.hand.add(t)
                check("setSpellTrap $at", b.engine.whyCannotSetSpellTrap(t, b.me), b.engine.setSpellTrap(t, b.me))
            }
            for (st in listOf("atk", "def", "facedown", "summoned-now", "attacked")) {
                val b = board(turn, phase, tp, v)
                val m = plain("場の者")
                m.summonedOnTurn = if (st == "summoned-now") turn else 0
                if (st == "def") m.position = Position.DEFENSE
                if (st == "facedown") { m.faceDown = true; m.position = Position.DEFENSE }
                if (st == "attacked") m.hasAttacked = true
                b.me.monsterZones[0] = m
                val before = m.displayPosition
                val reason = b.engine.whyCannotChangePosition(m, b.me)
                val ok = b.engine.changePosition(m, b.me)
                check("changePosition $st $at", reason, ok && m.displayPosition != before)
            }
            for (st in listOf("atk", "def", "facedown", "attacked")) {
                val b = board(turn, phase, tp, v)
                val m = plain("攻める者", atk = 1800)
                m.summonedOnTurn = 0
                if (st == "def") m.position = Position.DEFENSE
                if (st == "facedown") { m.faceDown = true; m.position = Position.DEFENSE }
                if (st == "attacked") m.hasAttacked = true
                b.me.monsterZones[0] = m
                val target = b.engine.attackTargets().firstOrNull()
                val reason = if (target != null) b.engine.whyCannotAttack(m) else b.engine.whyCannotAttackDirectly(m)
                val logBefore = b.state.log.size
                b.engine.declareAttack(m, target)
                check("attack $st $at", reason, b.state.log.drop(logBefore).any { it.contains("攻撃宣言") })
            }
        }
        assertTrue("食い違い ${bad.size}: ${bad.take(8)}", bad.isEmpty())
    }

    private val drawOne = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))

    @Test
    fun `a set monster's ignition effect is refused with a reason and the monster stays set`() = runBlocking {
        val b = board(2, Phase.MAIN1, 0, 0)
        val m = CardInstance(newId(), CardDef(id = newId(), name = "伏せた賢者", kind = CardKind.MONSTER, atk = 1000, def = 1000, effect = drawOne))
        m.faceDown = true
        m.position = Position.DEFENSE
        m.summonedOnTurn = 1
        b.me.monsterZones[0] = m

        val reason = b.engine.activationRefusal(m, b.me)
        assertNotNull(reason)
        assertEquals(reason!!.text, b.engine.whyCannotActivate(m, b.me))
        assertTrue(reason.text, reason.text.contains("裏側表示のモンスター"))
        assertFalse(b.engine.activateCard(m, b.me))
        assertTrue("伏せたまま", m.faceDown)
    }

    @Test
    fun `a trap set this turn is refused`() = runBlocking {
        val b = board(2, Phase.MAIN1, 0, 0)
        val t = setTrap(b.me, CardInstance(newId(), CardDef(id = newId(), name = "早すぎた罠", kind = CardKind.TRAP, effect = drawOne)), onTurn = 2)

        assertNotNull(b.engine.activationRefusal(t, b.me))
        assertFalse(b.engine.activateCard(t, b.me))
        assertTrue(t.faceDown)
    }

    @Test
    fun `a face-up trap's effect can be used on both turns`() = runBlocking {
        for (turnPlayer in 0..1) {
            val b = board(2, Phase.MAIN1, turnPlayer, 0)
            val t = CardInstance(newId(), CardDef(id = newId(), name = "残る罠", kind = CardKind.TRAP, effect = drawOne))
            t.setOnTurn = -1
            b.me.spellTrapZones[0] = t

            assertTrue(b.engine.activatableCards(b.me).any { it === t })
            assertTrue("応答の一覧と同じ", b.engine.respondableCards(b.me).any { it === t })
            assertNull(b.engine.activationRefusal(t, b.me))
            assertTrue(b.engine.activateCard(t, b.me))
        }
    }

    @Test
    fun `the other player's cards cannot be summoned set flipped or activated`() = runBlocking {
        val b = board(2, Phase.MAIN1, 0, 0)
        val theirs = plain("相手の伏せモンスター").also {
            it.faceDown = true
            it.position = Position.DEFENSE
            it.summonedOnTurn = 0
        }
        b.foe.monsterZones[0] = theirs
        val theirHand = plain("相手の手札のモンスター")
        val theirTrap = CardInstance(newId(), CardDef(id = newId(), name = "相手の手札の罠", kind = CardKind.TRAP))
        val theirSpell = CardInstance(newId(), CardDef(id = newId(), name = "相手の手札の魔法", kind = CardKind.SPELL, effect = drawOne))
        b.foe.hand.addAll(listOf(theirHand, theirTrap, theirSpell))

        for (reason in listOf(
            b.engine.whyCannotFlipSummon(theirs, b.me),
            b.engine.whyCannotChangePosition(theirs, b.me),
            b.engine.whyCannotNormalSummon(theirHand, b.me),
            b.engine.whyCannotSetSpellTrap(theirTrap, b.me),
            b.engine.activationRefusal(theirSpell, b.me)
        )) {
            assertNotNull(reason)
            assertEquals(RefusalKind.NOT_ALLOWED, reason!!.kind)
            assertEquals("相手のカードは操作できない。", reason.text)
        }
        assertFalse(b.engine.changePosition(theirs, b.me))
        assertTrue(theirs.faceDown)
        assertFalse(b.engine.normalSummon(theirHand, b.me, asSet = false))
        assertTrue("相手の手札に残り、自分の場には出ていない", b.foe.hand.any { it === theirHand } && b.me.monsters.none { it === theirHand })
        assertFalse(b.engine.setSpellTrap(theirTrap, b.me))
        assertFalse(b.engine.activateCard(theirSpell, b.me))
        assertTrue(b.foe.hand.any { it === theirSpell })
    }

    @Test
    fun `attack cannot be started when nothing can be attacked`() = runBlocking {
        val b = board(2, Phase.BATTLE, 0, 0)
        val knight = plain("騎士", atk = 1800).also { it.summonedOnTurn = 0 }
        b.me.monsterZones[0] = knight
        // 相手の唯一のモンスターは、自身の永続効果で攻撃対象にならない。
        b.foe.monsterZones[0] = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "霧の中の者", kind = CardKind.MONSTER, atk = 100, def = 100,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.CONTINUOUS,
                            actions = listOf(RestrictAction(who = PlayerRef.OPPONENT, kind = RestrictionKind.BE_ATTACKED))
                        )
                    )
                )
            )
        )

        assertTrue(b.engine.attackTargets().isEmpty())
        assertFalse(b.engine.canAttackDirectlyWith(knight))
        // 「攻撃自体はできる」（canAttack）のは変わらない。押せるかは canStartAttack で決める。
        assertTrue(b.engine.canAttack(knight))
        assertFalse(b.engine.canStartAttack(knight))
        assertEquals("攻撃できる相手がいない。", b.engine.whyCannotStartAttack(knight)?.text)
        assertNotNull(b.engine.whyCannotAttackDirectly(knight))

        // 攻撃対象にできる相手がいれば押せる（霧の中の者の制限は、相手のモンスター全部に掛かるので外す）。
        b.foe.monsterZones[0] = plain("的", atk = 100).also { it.summonedOnTurn = 0 }
        assertTrue(b.engine.canStartAttack(knight))
        assertNull(b.engine.whyCannotStartAttack(knight))
    }

    @Test
    fun `whyCannotActivate is null exactly for the cards that can be activated`() = runBlocking {
        val b = board(2, Phase.MAIN1, 0, 0)
        // 永続魔法（カードの発動だけができる）。
        val field = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "続く結界", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.CONTINUOUS,
                            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100))
                        )
                    )
                )
            )
        )
        b.me.hand.add(field)

        assertTrue(b.engine.activatableCards(b.me).any { it === field })
        assertNull(b.engine.whyCannotActivate(field, b.me))
        assertNull(b.engine.activationRefusal(field, b.me))
    }
}
