package com.cardforge

import com.cardforge.TestBoard.continuous
import com.cardforge.TestBoard.defense
import com.cardforge.TestBoard.monster
import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * 「ターン終了」の前の確認（duel-ux-07 と批評の注記）。まだ攻撃できるモンスターが残っているときだけ確かめ、
 * その判定はエンジン自身の判定（canStartAttack・canNormalSummon）と同じであること。
 */
class EndTurnCheckTest {

    @Test
    fun `in main phase 1 from turn 2 a monster that will be able to attack asks for confirmation`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val dragon = monster("竜")
        state.players[0].monsterZones[0] = dragon

        val check = engine.endTurnCheck(state.players[0])

        assertEquals(listOf(dragon), check.attackers)
        assertTrue(check.needsConfirmation)
        assertEquals("「竜」はまだ攻撃できる。", check.sentence)
        assertEquals("フェイズは変わらない", Phase.MAIN1, state.phase)
    }

    @Test
    fun `there is no battle phase on the first turn`() {
        val (state, engine) = TestBoard.game(turn = 1, phase = Phase.MAIN1)
        state.players[0].monsterZones[0] = monster("竜")

        val check = engine.endTurnCheck(state.players[0])

        assertEquals(emptyList<CardInstance>(), check.attackers)
        assertFalse(check.needsConfirmation)
        assertNull(check.sentence)
    }

    @Test
    fun `in the battle phase only monsters that can still start an attack count`() {
        val (state, engine) = TestBoard.game(phase = Phase.BATTLE)
        val me = state.players[0]
        val done = monster("済み").also { it.hasAttacked = true }
        val wall = defense(monster("壁"))
        val locked = monster("封じられ").also { it.attackLockedThisTurn = true }
        val ready = monster("騎士")
        val ready2 = monster("竜")
        me.monsterZones[0] = done
        me.monsterZones[1] = wall
        me.monsterZones[2] = locked
        me.monsterZones[3] = ready
        me.monsterZones[4] = ready2

        val check = engine.endTurnCheck(me)

        assertEquals(listOf(ready, ready2), check.attackers)
        assertEquals(me.monsters.filter { engine.canStartAttack(it) }, check.attackers)
        assertEquals("「騎士」「竜」はまだ攻撃できる。", check.sentence)
    }

    @Test
    fun `a monster with nothing it may attack does not count`() {
        val (state, engine) = TestBoard.game(phase = Phase.BATTLE)
        val dragon = monster("竜")
        state.players[0].monsterZones[0] = dragon
        // 相手のモンスターは攻撃対象にできず、相手の場にいるので直接攻撃もできない。
        state.players[1].monsterZones[0] = monster(
            "隠者", effect = continuous(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.BE_ATTACKED))
        )
        assertTrue(engine.canAttack(dragon))

        assertFalse(engine.endTurnCheck(state.players[0]).needsConfirmation)
    }

    @Test
    fun `after the battle phase nothing about attacks is asked`() {
        listOf(Phase.MAIN2, Phase.END).forEach { phase ->
            val (state, engine) = TestBoard.game(phase = phase)
            state.players[0].monsterZones[0] = monster("竜")
            assertEquals(phase.name, emptyList<CardInstance>(), engine.endTurnCheck(state.players[0]).attackers)
        }
    }

    @Test
    fun `an unused normal summon is told with an attacker but does not ask on its own`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        me.hand += monster("新兵")
        me.monsterZones[0] = monster("竜")

        val both = engine.endTurnCheck(me)
        assertTrue(both.canNormalSummon)
        assertEquals("「竜」はまだ攻撃できる。まだ通常召喚もできる。", both.sentence)

        me.monsterZones[0] = null
        val summonOnly = engine.endTurnCheck(me)
        assertTrue(summonOnly.canNormalSummon)
        assertFalse(summonOnly.needsConfirmation)
        assertNull(summonOnly.sentence)

        me.normalSummonUsed = true
        assertFalse(engine.endTurnCheck(me).canNormalSummon)
    }

    @Test
    fun `the summon is judged in the main phase that is still ahead`() {
        val (state, engine) = TestBoard.game(phase = Phase.BATTLE)
        val me = state.players[0]
        me.hand += monster("新兵")
        assertTrue("バトルフェイズのあとにメインフェイズ2がある", engine.endTurnCheck(me).canNormalSummon)

        state.phase = Phase.END
        assertFalse(engine.endTurnCheck(me).canNormalSummon)

        state.phase = Phase.MAIN1
        me.hand.clear()
        me.hand += monster("大竜", level = 7)
        assertFalse("リリースが足りない", engine.endTurnCheck(me).canNormalSummon)
    }

    @Test
    fun `the other player and a finished duel skip nothing`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        state.players[1].monsterZones[0] = monster("敵竜")
        state.players[0].monsterZones[0] = monster("竜")
        assertEquals(EndTurnCheck(), engine.endTurnCheck(state.players[1]))

        engine.surrender(1)
        assertEquals(EndTurnCheck(), engine.endTurnCheck(state.players[0]))
    }

    /**
     * 種を決めた自己対戦で、メインフェイズ1で「攻撃できる」と言ったモンスターが、実際にバトルフェイズに入ったとき
     * （そこで効果が発動しなければ）攻撃を始められるモンスターと同じであること。バトルフェイズの中では、
     * いま攻撃を始められるモンスターと同じであること。
     */
    @Test
    fun `what main phase 1 says matches the battle phase it leads to, seeded games`() {
        val library = DefaultData.seed()
        val (stressLibrary, stressDeck) = StressLibrary.build()
        var compared = 0
        var inBattle = 0
        val problems = mutableListOf<String>()
        listOf(
            Triple(3L, library, library.decks.first()), Triple(17L, library, library.decks.first()),
            Triple(5L, stressLibrary, stressDeck), Triple(11L, stressLibrary, stressDeck)
        ).forEach { (seed, lib, deck) ->
            val (l, deckA, deckB) = twoSided(lib, deck)
            val rng = Random(seed)
            val state = GameSetup.build(l, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
            val gate = DecliningGate(RandomAnswers(rng))
            val engine = GameEngine(state, gate, kotlin.random.Random(seed * 31 + 7))
            val recorder = SignalRecorder()
            state.listener = recorder
            runBlocking {
                var actions = 0
                while (!state.finished && state.turn <= 12 && actions++ < 400) {
                    val me = state.turnPlayer
                    val check = engine.endTurnCheck(me)
                    if (state.phase == Phase.BATTLE) {
                        inBattle++
                        val now = me.monsters.filter { engine.canStartAttack(it) }
                        if (check.attackers != now) problems += "seed $seed T${state.turn}: battle ${check.attackers} != $now"
                    }
                    val moves = mutableListOf<suspend () -> Unit>()
                    if (state.phase == Phase.MAIN1 && state.turn > 1) {
                        // フェイズを進めて、言ったことと比べる（その間はだれも応答しない）。
                        moves += {
                            val mark = recorder.signals.size
                            gate.declining = true
                            engine.advancePhase()
                            gate.declining = false
                            val activated = recorder.signals.drop(mark).any { it.kind == BoardSignalKind.ACTIVATED }
                            if (state.phase == Phase.BATTLE && !activated) {
                                compared++
                                val now = me.monsters.filter { engine.canStartAttack(it) }
                                if (check.attackers != now) {
                                    problems += "seed $seed T${state.turn}: main 1 said ${check.attackers}, battle has $now"
                                }
                            }
                        }
                    }
                    me.hand.filter { it.card.kind == CardKind.MONSTER && engine.canNormalSummon(it, me) }
                        .forEach { c -> moves += { engine.normalSummon(c, me, false) } }
                    me.monsters.filter { engine.canStartAttack(it) }.forEach { a ->
                        moves += { engine.declareAttack(a, engine.attackTargets().firstOrNull()) }
                    }
                    engine.activatableCards(me).take(2).forEach { c -> moves += { engine.activateCard(c, me) } }
                    moves += { engine.advancePhase() }
                    moves += { engine.endTurnImmediately() }
                    moves[rng.nextInt(moves.size)]()
                }
            }
            state.listener = null
        }
        println("EndTurnCheckTest: compared $compared main-1 checks with the battle phase, $inBattle battle-phase checks")
        assertTrue(problems.take(20).joinToString("\n"), problems.isEmpty())
        assertTrue("比べた数が少なすぎる: $compared", compared >= 10)
        assertTrue("バトルフェイズで確かめた数が少なすぎる: $inBattle", inBattle >= 10)
    }
}
