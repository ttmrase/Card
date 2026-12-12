package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * statusOf は、カードに実際に効いているものを全て並べる。
 * 「墓地へ送られる代わりに〜」の差し替えと、別のカードから与えられた効果も含む。
 */
class StatusInForceTest {

    private val script = Scripted()

    private val theirMonsters = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)
    private val myMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun continuousSpell(name: String, vararg actions: Action) = testCard(
        name, CardKind.SPELL,
        EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = actions.toList())))
    )

    @Test
    fun `a destination replacement and a granted effect in force are listed`() = runBlocking {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val soldier = testCard("兵", CardKind.MONSTER, atk = 1500, def = 1000).also { it.summonedOnTurn = 0 }
        me.monsterZones[0] = soldier
        val rift = continuousSpell("次元の裂け目", ReplaceDestinationAction(theirMonsters, MoveDestination.BANISHED))
        foe.spellTrapZones[0] = rift
        val banner = continuousSpell(
            "知恵の旗", GrantEffectAction(myMonsters, EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        )
        me.spellTrapZones[0] = banner
        me.deck.add(testCard("山札", CardKind.MONSTER))

        val lines = engine.statusOf(soldier)
        assertEquals(listOf(StatusKind.REPLACEMENT, StatusKind.GRANTED_EFFECT), lines.map { it.kind })
        assertEquals("「次元の裂け目」の効果：墓地へ送られる代わりに除外される（そのカードがある間）", lines[0].sentence)
        assertSame(rift, lines[0].source)
        assertSame(banner, lines[1].source)
        assertTrue(lines[1].text, lines[1].text.contains("ドロー"))

        // どちらも本当に効いている。
        assertTrue(engine.activatableCards(me).any { it === soldier })
        engine.destroy(soldier)
        assertTrue(me.banished.any { it === soldier })
    }

    @Test
    fun `a granted effect is not told about a card the viewer cannot see`() {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val hidden = testCard("伏せた兵", CardKind.MONSTER).also {
            it.faceDown = true
            it.position = Position.DEFENSE
            it.summonedOnTurn = 0
        }
        foe.monsterZones[0] = hidden
        foe.spellTrapZones[0] = continuousSpell(
            "知恵の旗", GrantEffectAction(myMonsters, EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        )

        assertTrue(engine.statusOf(hidden, viewer = me).none { it.kind == StatusKind.GRANTED_EFFECT })
        assertEquals(1, engine.statusOf(hidden, viewer = foe).count { it.kind == StatusKind.GRANTED_EFFECT })
    }

    @Test
    fun `a replacement that looks inside the card is not told about a face-down card`() {
        val (state, engine) = scriptedGame(script)
        val me = state.players[0]
        val foe = state.players[1]
        val hidden = testCard("伏せた兵", CardKind.MONSTER).also {
            it.faceDown = true
            it.position = Position.DEFENSE
            it.summonedOnTurn = 0
        }
        foe.monsterZones[0] = hidden
        // 効果モンスターだけが除外される（中身を見る指定）。裏側には当たらないので、誰にも出さない。
        me.spellTrapZones[0] = continuousSpell(
            "選別の裂け目",
            ReplaceDestinationAction(theirMonsters.copy(filters = listOf(HasEffectFilter(false))), MoveDestination.BANISHED)
        )
        assertNull(engine.statusOf(hidden, viewer = me).firstOrNull { it.kind == StatusKind.REPLACEMENT })
        assertNull(engine.statusOf(hidden).firstOrNull { it.kind == StatusKind.REPLACEMENT })
    }
}
