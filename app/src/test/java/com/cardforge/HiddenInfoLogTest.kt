package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定14：相手から見えていないカード（伏せたカード、手札、デッキ）は、見えないままなら
 * ログにも字幕（BoardSignal の文）にも名前を出さない。ログは両方のプレイヤーが読む。
 */
class HiddenInfoLogTest {

    private val script = Scripted()

    private fun faceDownMonster(owner: PlayerState, name: String, zone: Int = 0): CardInstance {
        val m = testCard(name, CardKind.MONSTER)
        m.faceDown = true
        m.position = Position.DEFENSE
        m.summonedOnTurn = 1
        owner.monsterZones[zone] = m
        return m
    }

    /** ログと字幕のうち、[name] を含むもの。対象の合図は字幕に出ないので除く。 */
    private fun leaks(state: GameState, name: String): List<String> =
        state.log.filter { it.contains(name) }.map { "log: $it" } +
            state.signals.filter { it.kind != BoardSignalKind.TARGETED && it.text.contains(name) }
                .map { "signal ${it.kind}: ${it.text}" }

    @Test
    fun `a face-down trap returned to the hand is not named`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val secret = setTrap(b, testCard("秘密の落とし穴", CardKind.TRAP))
        val bounce = testSpell("突風", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.SPELL_TRAP_ZONE)))
        a.hand.add(bounce)
        state.signals.clear()

        assertTrue(engine.activateCard(bounce, a))

        assertTrue(b.hand.any { it === secret })
        assertTrue("A には見えていない: ${leaks(state, "秘密の落とし穴")}", leaks(state, "秘密の落とし穴").isEmpty())
        assertTrue(state.log.any { it.contains("Bの裏側のカードを手札に加えた") })
        assertTrue(state.signals.any { it.kind == BoardSignalKind.RETURNED && it.text == "裏側のカード（手札へ）" })
    }

    @Test
    fun `a face-up monster returned to the hand is still named`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val shown = testCard("見えている者", CardKind.MONSTER).also { it.summonedOnTurn = 1 }
        b.monsterZones[0] = shown
        val bounce = testSpell("突風", ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand.add(bounce)
        state.signals.clear()

        assertTrue(engine.activateCard(bounce, a))

        assertTrue(state.log.any { it.contains("「見えている者」を手札に加えた") })
        assertTrue(state.signals.any { it.kind == BoardSignalKind.RETURNED && it.text == "「見えている者」（手札へ）" })
    }

    @Test
    fun `a face-down monster returned to the deck is not named`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val secret = faceDownMonster(b, "潜む者")
        val spin = testSpell("渦", ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand.add(spin)
        state.signals.clear()

        assertTrue(engine.activateCard(spin, a))

        assertTrue(b.deck.any { it === secret })
        assertTrue(leaks(state, "潜む者").toString(), leaks(state, "潜む者").isEmpty())
    }

    @Test
    fun `effects applied to a face-down monster do not name it`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val secret = faceDownMonster(b, "潜む者")
        val scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)
        val spells = listOf(
            testSpell("弱体化", ModifyStatAction(scope, StatKind.ATK, -300)),
            testSpell("足止め", PreventAttackAction(scope)),
            testSpell("刻印", AddCounterAction(scope)),
            testSpell("消印", RemoveCounterAction(scope)),
            testSpell("守り", GrantProtectionAction(scope, ProtectionKind.BATTLE_DESTRUCTION, PlayerRef.BOTH))
        )
        a.hand.addAll(spells)
        state.signals.clear()

        spells.forEach { assertTrue(it.card.name, engine.activateCard(it, a)) }

        assertTrue("裏側のまま", secret.faceDown && b.monsters.any { it === secret })
        assertTrue(leaks(state, "潜む者").toString(), leaks(state, "潜む者").isEmpty())
        assertTrue(state.log.any { it.startsWith("Bの裏側のカードの攻撃力が") })
    }

    @Test
    fun `a face-down card that survives destruction is not named`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val secret = faceDownMonster(b, "潜む者")
        b.spellTrapZones[1] = testCard(
            "守りの結界", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.CONTINUOUS,
                        actions = listOf(
                            GrantProtectionAction(
                                CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
                                ProtectionKind.EFFECT_DESTRUCTION, PlayerRef.BOTH
                            )
                        )
                    )
                )
            )
        )
        val blast = testSpell("爆破", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand.add(blast)

        assertTrue(engine.activateCard(blast, a))

        assertTrue(secret.faceDown && b.monsters.any { it === secret })
        assertTrue(leaks(state, "潜む者").toString(), leaks(state, "潜む者").isEmpty())
    }

    @Test
    fun `a card searched from the deck is not named in the shared log`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val found = testCard("切り札の竜", CardKind.MONSTER)
        a.deck.addAll(listOf(found, testCard("山札", CardKind.SPELL)))
        val search = testSpell(
            "探索",
            ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER))))
        )
        a.hand.add(search)

        assertTrue(engine.activateCard(search, a))

        assertTrue(a.hand.any { it === found })
        assertFalse("公開扱いにはしない", found.isRevealed(state.turn))
        assertTrue(leaks(state, "切り札の竜").toString(), leaks(state, "切り札の竜").isEmpty())
        assertTrue(state.log.any { it.contains("Aのデッキのカードを手札に加えた") })
    }

    @Test
    fun `a face-down card sent to the deck instead of the graveyard is not named`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val secret = faceDownMonster(b, "潜む者")
        // A の永続魔法：相手のカードは墓地へ送られる代わりにデッキの一番下へ戻る。
        a.spellTrapZones[1] = testCard(
            "輪廻の結界", CardKind.SPELL,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.CONTINUOUS,
                        actions = listOf(
                            ReplaceDestinationAction(
                                CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
                                MoveDestination.DECK_BOTTOM
                            )
                        )
                    )
                )
            )
        )
        val blast = testSpell("爆破", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand.add(blast)
        state.signals.clear()

        assertTrue(engine.activateCard(blast, a))

        assertTrue(b.deck.any { it === secret })
        assertTrue(leaks(state, "潜む者").toString(), leaks(state, "潜む者").isEmpty())
    }
}
