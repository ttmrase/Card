package com.cardforge

import com.cardforge.data.DefaultData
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
 * ログをデータでも持つ（GameState.logEntries）。文のログ（GameState.log）はそのまま使え、
 * 同じ行が同じ順に並ぶ。行ごとにターン・主語・種類・出てくるカードと、そのカードを誰に見せてよいかを持つ。
 */
class StructuredLogTest {

    private val script = Scripted()

    private fun entryOf(state: GameState, text: String): LogEntry =
        state.logEntries.single { it.text == text }

    @Test
    fun `the text log and the entries stay the same line for line`() {
        val library = DefaultData.seed()
        val state = playSeededDuel(3L, library, library.decks.first(), maxTurns = 8)
        assertTrue(state.log.size > 20)
        assertEquals(state.log.toList(), state.logEntries.map { it.text })
        // 番号は書いた順に増える（取り下げた行の番号は飛ぶ）。
        val seqs = state.logEntries.map { it.seq }
        assertEquals(seqs.sorted(), seqs)
        assertEquals(seqs.size, seqs.toSet().size)
        assertTrue("ターンの番号は減らない", state.logEntries.zipWithNext().all { (a, b) -> a.turn <= b.turn })
    }

    @Test
    fun `the old text api still works and writes an entry`() {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turn = 4
        state.addLog("説明の行")
        assertEquals(listOf("説明の行"), state.log.toList())
        val entry = state.logEntries.single()
        assertEquals(LogKind.NOTE, entry.kind)
        assertNull(entry.actor)
        assertEquals(4, entry.turn)
        assertTrue(entry.cards.isEmpty())
    }

    @Test
    fun `only the newest 300 lines are kept, in both`() {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        repeat(320) { state.addLog("行$it", LogKind.NOTE) }
        assertEquals(300, state.log.size)
        assertEquals(state.log.toList(), state.logEntries.map { it.text })
        assertEquals("行20", state.log.first())
    }

    @Test
    fun `a turn start, a summon and a set are typed with their player and card`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val shown = testCard("出る者", CardKind.MONSTER)
        a.hand += shown
        engine.normalSummon(shown, a, asSet = false)

        val summon = entryOf(state, "Aは「出る者」を召喚した。")
        assertEquals(LogKind.SUMMON, summon.kind)
        assertEquals(0, summon.actor)
        assertEquals(state.turn, summon.turn)
        assertSame(shown, summon.cards.single().card)
        assertTrue("表で出したので両方に見せてよい", summon.cards.single().shownTo(null))

        // 次のターン、B が伏せる（B が引くカードを置いておく）。
        state.players[1].deck += testCard("山札", CardKind.MONSTER)
        engine.endTurnImmediately()
        val turn = state.logEntries.last { it.kind == LogKind.TURN }
        assertEquals("── ターン3：Bのターン ──", turn.text)
        assertEquals(1, turn.actor)
        assertEquals(3, turn.turn)
        val b = state.players[1]
        val hidden = testCard("伏せる者", CardKind.MONSTER)
        b.hand += hidden
        engine.normalSummon(hidden, b, asSet = true)
        val set = state.logEntries.last()
        assertEquals("Bはモンスターを1体セットした。", set.text)
        assertEquals(LogKind.SET, set.kind)
        assertEquals(1, set.actor)
        val ref = set.cards.single()
        assertSame(hidden, ref.card)
        assertTrue("伏せた本人には名前を見せてよい", ref.shownTo(1))
        assertFalse("相手には見せない", ref.shownTo(0))
        assertFalse(ref.shownTo(null))
        assertEquals(listOf(hidden), set.cardsShownTo(1))
        assertTrue(set.cardsShownTo(0).isEmpty())
    }

    @Test
    fun `a search names the card only for its owner`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val wanted = testCard("探し物", CardKind.MONSTER)
        a.deck += wanted
        val search = testSpell("探索", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK)))
        a.hand += search

        assertTrue(engine.activateCard(search, a))

        val activate = entryOf(state, "Aは「探索」の①を発動。")
        assertEquals(LogKind.ACTIVATE, activate.kind)
        val added = entryOf(state, "Aのデッキのカードを手札に加えた。")
        assertEquals(LogKind.MOVE, added.kind)
        assertEquals(0, added.actor)
        assertTrue(added.cards.single().shownTo(0))
        assertFalse(added.cards.single().shownTo(1))
    }

    @Test
    fun `an attack on a set monster refers to both monsters and hides the set one from the attacker`() = runBlocking {
        val (state, engine) = scriptedGame(script, turn = 3, phase = Phase.BATTLE)
        val a = state.players[0]
        val b = state.players[1]
        val attacker = testCard("攻め手", CardKind.MONSTER, atk = 1800).also { it.summonedOnTurn = 1 }
        val wall = testCard("伏せた壁", CardKind.MONSTER, atk = 0, def = 2000).also {
            it.faceDown = true
            it.position = Position.DEFENSE
            it.summonedOnTurn = 1
        }
        a.monsterZones[0] = attacker
        b.monsterZones[0] = wall

        engine.declareAttack(attacker, wall)

        val declared = entryOf(state, "Aの「攻め手」が攻撃宣言。")
        assertEquals(LogKind.ATTACK, declared.kind)
        assertEquals(0, declared.actor)
        assertEquals(listOf(attacker, wall), declared.cards.map { it.card })
        assertTrue(declared.cards[0].shownTo(null))
        assertFalse("宣言の時点では、攻撃された裏側のカードは A に見えない", declared.cards[1].shownTo(0))
        val flipped = entryOf(state, "「伏せた壁」が反転した。")
        assertEquals(LogKind.BATTLE, flipped.kind)
        assertTrue("表になったあとの行では見せてよい", flipped.cards.single().shownTo(0))
        val damage = state.logEntries.single { it.kind == LogKind.DAMAGE }
        assertEquals("ダメージを受けた A が主語", 0, damage.actor)
    }

    @Test
    fun `a cancelled activation withdraws its entries too`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val spell = testSpell("取り替え", DrawAction(PlayerRef.SELF, 1), costs = listOf(DiscardCost(1)))
        a.hand += spell
        a.hand += testCard("捨て札", CardKind.MONSTER)
        a.deck += testCard("山札", CardKind.MONSTER)
        state.addLog("前の行", LogKind.NOTE)
        val before = state.logEntries.toList()
        script.cards = { if (it.info.purpose == PromptPurpose.COST) emptyList() else null }

        engine.activateCard(spell, a)

        assertEquals("やめた発動の行は、データからも消える", before, state.logEntries.toList())
        assertEquals(state.log.toList(), state.logEntries.map { it.text })
    }

    @Test
    fun `the end of the duel is a result line with the winner as its subject`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        engine.dealDamage(state.players[1], 9000)
        val result = state.logEntries.last()
        assertEquals(LogKind.RESULT, result.kind)
        assertEquals(0, result.actor)
        val damage = state.logEntries[state.logEntries.size - 2]
        assertEquals(LogKind.DAMAGE, damage.kind)
        assertEquals(1, damage.actor)
    }
}
