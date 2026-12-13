package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * レビュー b5 の F6-3：見積もりはトークンを数の分だけ1体ずつ出そうとして回っていた（空きが無くなっても止まらない）。
 * 999,999 体のトークンを出すカードは、問い合わせのたびに100万回まわり、1回の isActivatable に 40〜70 ms、一覧の理由に
 * 800 ms かかっていた。見積もりが出すのは空きの数まで。召喚の制限で1体も出せないなら、空きが無いのと同じく一覧に出ない。
 */
class EstimateTokenTest {
    private fun board(count: Int, restricted: Boolean = false): Triple<GameState, GameEngine, CardInstance> {
        val (state, engine) = scriptedGame(Scripted())
        state.tokenDefs = listOf(CardDef(id = "tok", name = "トークン", kind = CardKind.MONSTER, isToken = true))
        val a = state.players[0]
        a.deck += (0 until 5).map { testCard("山札$it", CardKind.MONSTER).also { c -> c.ownerIndex = 0 } }
        if (restricted) a.restrictions += PlayRestriction(RestrictionKind.SPECIAL_SUMMON, emptyList(), false, state.turn)
        // トークンを出し、その後、自分フィールドのモンスターの数だけ回復する（後の手順が、出したトークンを数える）。
        val card = testSpell("兵を呼ぶ", CreateTokenAction(tokenCardId = "tok", count = count),
            RecoverAction(PlayerRef.SELF, 0, amountValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), multiplier = 100)),
            costs = listOf(PayLifeCost(100))
        ).also { it.ownerIndex = 0; a.hand += it }
        return Triple(state, engine, card)
    }

    /** 10回の isActivatable にかかった時間（ms）。5回まとめて測り、いちばん短いもの。 */
    private fun fastestOfTenQueries(count: Int): Double {
        val (state, engine, card) = board(count)
        val a = state.players[0]
        repeat(3) { engine.isActivatable(card, a) }
        return (0 until 5).minOf {
            val t = System.nanoTime()
            repeat(10) { engine.isActivatable(card, a) }
            (System.nanoTime() - t) / 1e6
        }
    }

    /**
     * 時計で測るので、ほかの処理で混んでいても揺れないよう、同じ盤面で5体の場合と比べる（直す前は 100 倍ほど遅かった）。
     */
    @Test(timeout = 120_000)
    fun `a huge token count costs no more than a few tokens`() {
        val few = fastestOfTenQueries(5)
        val huge = fastestOfTenQueries(999_999)
        assertTrue("10 queries: 999,999 tokens %.1f ms, 5 tokens %.1f ms".format(huge, few), huge <= few * 4 + 20)
    }

    /** 見積もりは空きの数だけ出す：5つの空きに出たトークンを、後の手順が数える。 */
    @Test
    fun `the estimate places as many tokens as there are free zones`() = runBlocking {
        val (state, engine, card) = board(999_999)
        val a = state.players[0]
        assertTrue(engine.activationRefusal(card, a)?.text, engine.isActivatable(card, a))
        assertTrue(engine.activateCard(card, a))
        assertEquals(5, a.monsters.size)
        // 払った100、トークン5体の分だけ回復。
        assertEquals(8000 - 100 + 500, a.life)
    }

    /** 「このターン、特殊召喚できない」：トークンを1体も出せないので、一覧に出ない（空きが無いときと同じ）。 */
    @Test
    fun `a token effect blocked by a summon restriction is not listed`() = runBlocking {
        val (state, engine, card) = board(2, restricted = true)
        assertFalse(engine.isActivatable(card, state.players[0]))
    }
}
