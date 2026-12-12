package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * トークン自身の「このカードが破壊された／フィールドを離れた場合」。レビュー b3 の2回目（r-engine-generated-2）の RGX-5。
 *
 * トークンは場を離れるとゲームから取り除かれ、出来事を起こす時にはどこにも無い。誘発を探すのは、どこかにあるカード
 * だけだったので、トークン自身の誘発は決して起きなかった（編集画面ではトークンに効果を書ける）。
 */
class TokenLeaveTriggerTest {

    private fun effectToken(id: String, event: GameEventType, damage: Int) = CardDef(
        id = id, name = "置き土産トークン$id", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true,
        effect = EffectText(clauses = listOf(
            EffectClause(mode = ActivationMode.MANDATORY,
                conditions = listOf(EventCondition(event, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, damage)))
        ))
    )

    /** A（ターンプレイヤー）の魔法で、[to] の場にトークンを出す。 */
    private suspend fun makeToken(engine: GameEngine, state: GameState, id: String, to: PlayerRef = PlayerRef.SELF): CardInstance {
        val a = state.players[0]
        val maker = testSpell("置き土産", CreateTokenAction(id, controller = to))
        a.hand += maker
        assertTrue(engine.activateCard(maker, a))
        val owner = if (to == PlayerRef.SELF) a else state.players[1]
        return owner.monsterZones.filterNotNull().last { it.card.isToken }
    }

    @Test
    fun `RGX-5 a token's own when-it-leaves-the-field effect fires when it is destroyed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        state.tokenDefs = listOf(effectToken("tok-fx", GameEventType.LEFT_FIELD, 300))
        val token = makeToken(engine, state, "tok-fx")
        val breaker = testSpell("一掃", DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.hand += breaker
        assertTrue(engine.activateCard(breaker, a))
        assertTrue("the token left the field", a.monsterZones.none { it === token })
        assertEquals("「このカードがフィールドを離れた場合、相手に300ダメージ」 did not fire: ${state.log.takeLast(4)}", 7700, b.life)
    }

    @Test
    fun `RGX-5 a token's own when-destroyed effect fires`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        state.tokenDefs = listOf(effectToken("tok-d", GameEventType.DESTROYED, 400))
        makeToken(engine, state, "tok-d")
        val breaker = testSpell("一掃", DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.hand += breaker
        assertTrue(engine.activateCard(breaker, a))
        assertEquals(7600, b.life)
    }

    @Test
    fun `RGX-5 a token returned to the hand fires its leave trigger once for its controller`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        state.tokenDefs = listOf(effectToken("tok-r", GameEventType.LEFT_FIELD, 300))
        makeToken(engine, state, "tok-r", PlayerRef.OPPONENT).also { token ->
            // B のトークンを A の効果で手札へ戻す。トークンは取り除かれ、B の誘発として A に300。
            val back = testSpell("押し戻し", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
            a.hand += back
            assertTrue(engine.activateCard(back, a))
            assertTrue(b.monsterZones.none { it === token } && b.hand.none { it === token })
        }
        assertEquals("fired once, by B, against A: ${state.log.takeLast(4)}", 7700, a.life)
        assertEquals(8000, b.life)
    }

    @Test
    fun `RGX-5 a token's effect that is not about itself does not fire for another card leaving after it is gone`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        state.tokenDefs = listOf(effectToken("tok-x", GameEventType.LEFT_FIELD, 300))
        makeToken(engine, state, "tok-x")
        a.monsterZones[3] = testCard("ふつうの味方", CardKind.MONSTER)
        val breaker = testSpell("一掃", DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.hand += breaker
        assertTrue(engine.activateCard(breaker, a))
        // トークン自身が離れた1回だけ。ほかのモンスターが離れたことには反応しない（自身の指定）。
        assertEquals(7700, b.life)
    }
}
