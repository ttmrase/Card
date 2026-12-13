package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b7 第10回の R10-2：見積もりが動かしたかもしれないだけの見えないカード（本物によっては手順が扱わない）を、
 * 後の【条件】が確かに動いたものとして読んでいた。決定 D1 で、選ぶ人は相手の手札・デッキのカードを見ずに選ぶので、
 * 当てはまるカードがあっても、選んだカードには何もしないことがある。
 * (a) 中身を読むフィルタで取ったカードを、後の【条件】（カードがあるか・ゾーンの枚数・このターンの出来事）が確かに
 *     あるものとして読んだ。
 * (b) フィルタの無い手順でも、扱えるかの見極めが中身を読む（特殊召喚はモンスターだけ）のに、動かしたかもしれないものと
 *     覚えていなかった。
 * どちらも「一覧に出たのに、発動するとデッキが尽きて負ける」。答えは相手の見えない手札によらない（決まり K）。
 */
class MaybeMovedReadTest {
    private fun spell(name: String) = testSpell(name, RecoverAction(PlayerRef.SELF, 1))
    private val fieldMonsters = CardScope(who = PlayerRef.BOTH, zone = ZoneType.FIELD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL)

    /** 相手の手札から1枚を相手の場に特殊召喚する手順。 */
    private fun summonFromOpponentHand(filtered: Boolean, selection: SelectionMode = SelectionMode.CHOOSE) = SpecialSummonAction(
        CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = if (filtered) listOf(KindFilter(CardKind.MONSTER)) else emptyList(), count = 1, selection = selection),
        controller = PlayerRef.OPPONENT
    )

    /** 「その後、[first] の【条件】を満たせば1枚ドロー、満たさなければ6枚ドロー」（最初に当てはまるもの）。 */
    private fun drawOneIf(summon: Action, first: Condition) = testCard("押しつけ召喚・分岐", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
        actions = listOf(summon),
        branches = listOf(
            EffectBranch(conditions = listOf(first), actions = listOf(DrawAction(PlayerRef.SELF, 1))),
            EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 6)))
        ),
        branchMode = BranchMode.FIRST_MATCH
    ))))

    /**
     * A のデッキ [deck] 枚、B の手札 [bHand]。[card] を一覧に出すか、出すなら発動して、決着の文。選ぶ人は見ずに選ぶ：
     * 出されたカードのうち、モンスターでない最初の1枚（無ければ既定の答え）。
     */
    private fun play(card: CardInstance, bHand: List<CardInstance>, deck: Int = 5, revealHand: Boolean = false): Pair<Boolean, String?> = runBlocking {
        val ui = Scripted()
        ui.cards = { q -> q.candidates.firstOrNull { it.card.kind != CardKind.MONSTER }?.let { listOf(it) } }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]; val b = state.players[1]
        repeat(deck) { a.deck += testCard("A山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += testCard("B山$it", CardKind.MONSTER).also { c -> c.ownerIndex = 1 } }
        bHand.forEach {
            it.ownerIndex = 1
            if (revealHand) it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL
            b.hand += it
        }
        card.ownerIndex = 0
        a.hand += card
        val listed = engine.isActivatable(card, a)
        if (listed) engine.activateCard(card, a)
        listed to state.outcome?.text
    }

    /** B の手札のどちらの組でも、一覧に出たなら負けず、答えは同じ。 */
    private fun assertSoundAndBlind(make: () -> CardInstance, deck: Int = 5): Boolean {
        val mixed = play(make(), listOf(testCard("Bの兵", CardKind.MONSTER), spell("Bの魔法")), deck)
        val spells = play(make(), listOf(spell("Bの魔法")), deck)
        val monsters = play(make(), listOf(testCard("Bの兵", CardKind.MONSTER), testCard("Bの兵2", CardKind.MONSTER)), deck)
        for ((name, r) in listOf("monster+spell" to mixed, "spell" to spells, "monsters" to monsters)) {
            assertNull("$name: listed, then A lost: ${r.second}", r.second)
        }
        assertEquals("the answer does not depend on B's hidden hand", setOf(mixed.first), setOf(spells.first, monsters.first))
        return mixed.first
    }

    @Test
    fun `(b) a summon without a filter, then a count - the blind pick may be a spell`() {
        val listed = assertSoundAndBlind({
            testSpell("押しつけ召喚・無印", summonFromOpponentHand(filtered = false),
                DrawAction(PlayerRef.SELF, countValue = CountValue(fieldMonsters, multiplier = -1, base = 6)))
        })
        assertFalse("6 cards may be drawn from 5", listed)
    }

    @Test
    fun `(b) the same with a random pick (the real pool may hold no monster)`() {
        val listed = assertSoundAndBlind({
            testSpell("押しつけ召喚・ランダム", summonFromOpponentHand(filtered = false, selection = SelectionMode.RANDOM),
                DrawAction(PlayerRef.SELF, countValue = CountValue(fieldMonsters, multiplier = -1, base = 6)))
        })
        assertFalse(listed)
    }

    @Test
    fun `(a) a branch on whether a monster is on the field`() {
        val listed = assertSoundAndBlind({ drawOneIf(summonFromOpponentHand(filtered = true), CardExistsCondition(fieldMonsters)) })
        assertFalse(listed)
        val withoutFilter = assertSoundAndBlind({ drawOneIf(summonFromOpponentHand(filtered = false), CardExistsCondition(fieldMonsters)) })
        assertFalse(withoutFilter)
    }

    @Test
    fun `(a) a branch on 'no monster on the field' written the other way round`() {
        // 「フィールドにモンスターがいなければ6枚、いれば1枚」（R10_2d の形）
        val make = {
            testCard("押しつけ召喚・否", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(
                actions = listOf(summonFromOpponentHand(filtered = true)),
                branches = listOf(
                    EffectBranch(conditions = listOf(CardExistsCondition(fieldMonsters, negate = true)), actions = listOf(DrawAction(PlayerRef.SELF, 6))),
                    EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                ),
                branchMode = BranchMode.FIRST_MATCH
            ))))
        }
        assertFalse(assertSoundAndBlind(make))
    }

    @Test
    fun `(a) a branch on the number of cards in the opponent's monster zone`() {
        val listed = assertSoundAndBlind({
            drawOneIf(summonFromOpponentHand(filtered = false), ZoneCountCondition(PlayerRef.OPPONENT, ZoneType.MONSTER_ZONE, Cmp.GE, 1))
        })
        assertFalse(listed)
    }

    @Test
    fun `(a) a branch on 'the opponent special summoned this turn'`() {
        val summoned = EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.OPPONENT, window = EventWindow.THIS_TURN)
        assertFalse(assertSoundAndBlind({ drawOneIf(summonFromOpponentHand(filtered = true), summoned) }))
    }

    @Test
    fun `reference - with enough cards for either way it is listed and resolves`() {
        assertTrue(assertSoundAndBlind({ drawOneIf(summonFromOpponentHand(filtered = true), CardExistsCondition(fieldMonsters)) }, deck = 6))
        assertTrue(assertSoundAndBlind({
            testSpell("押しつけ召喚・無印", summonFromOpponentHand(filtered = false),
                DrawAction(PlayerRef.SELF, countValue = CountValue(fieldMonsters, multiplier = -1, base = 6)))
        }, deck = 6))
    }

    @Test
    fun `reference - a revealed monster in the opponent's hand is summoned for sure`() {
        // 見せてある手札は選ぶ人が知っている：選んだカードは確かに出る。1枚の方だけを見て、デッキ5枚で一覧に出る。
        val (listed, outcome) = play(
            drawOneIf(summonFromOpponentHand(filtered = true), CardExistsCondition(fieldMonsters)),
            listOf(testCard("Bの兵", CardKind.MONSTER)), deck = 5, revealHand = true
        )
        assertTrue(listed)
        assertNull(outcome)
    }
}
