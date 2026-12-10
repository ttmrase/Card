package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class Quiet : Interaction {
    val notices = mutableListOf<String>()

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String,
        candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> =
        if (min == 0) emptyList() else candidates.take(min.coerceAtMost(max))

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
    override suspend fun notify(playerIndex: Int, message: String) {
        notices += message
    }
}

/**
 * ログと字幕は、どちらのプレイヤーにも見える。
 * 相手から見えていないカード（伏せたカード、手札のカード）の名前をそこに書かないこと。
 */
class HiddenInfoTest {

    private val interaction = Quiet()

    private fun game(): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = 2
        state.phase = Phase.MAIN1
        return state to GameEngine(state, interaction)
    }

    private fun card(name: String, kind: CardKind, effect: EffectText? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = kind, atk = 1200, def = 800, effect = effect))

    private fun spell(name: String, vararg actions: Action) = card(
        name, CardKind.SPELL,
        EffectText(clauses = listOf(EffectClause(actions = actions.toList())))
    )

    @Test
    fun `a card set face-down by an effect is not named in the log`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val trap = card("秘密の落とし穴", CardKind.TRAP)
        me.deck.add(trap)
        me.deck.add(card("山札", CardKind.MONSTER))
        val setter = spell(
            "仕込みの書",
            SetSpellTrapAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.TRAP)))
            )
        )
        me.hand.add(setter)

        assertTrue(engine.activateCard(setter, me))

        assertTrue("伏せて置かれている", me.spellsAndTraps.any { it === trap && it.faceDown })
        assertTrue(state.log.any { it == "Aはカードを1枚セットした。" })
        assertFalse("伏せたカードの名前がログに出ている", state.log.any { it.contains("秘密の落とし穴") })
    }

    @Test
    fun `a card placed face-up by an effect is still named`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val banner = card("見える旗", CardKind.SPELL)
        me.deck.add(banner)
        val placer = spell(
            "掲揚",
            PlaceSpellTrapAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)))
            )
        )
        me.hand.add(placer)

        assertTrue(engine.activateCard(placer, me))

        assertTrue(state.log.any { it == "Aは「見える旗」を魔法・罠ゾーンに表側で置いた。" })
    }

    @Test
    fun `a monster special summoned face-down is named neither in the log nor in the caption`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val lurker = card("潜む者", CardKind.MONSTER)
        me.deck.add(lurker)
        val caller = spell(
            "闇からの呼び声",
            SpecialSummonAction(
                scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER))),
                position = Position.FACE_DOWN_DEFENSE
            )
        )
        me.hand.add(caller)
        state.signals.clear()

        assertTrue(engine.activateCard(caller, me))

        assertTrue(me.monsters.any { it === lurker && it.faceDown })
        assertTrue(state.log.any { it == "Aはモンスターを1体、裏側守備表示で特殊召喚した。" })
        assertFalse("ログに名前が出ている", state.log.any { it.contains("潜む者") })
        val summoned = state.signals.single { it.kind == BoardSignalKind.SUMMONED }
        assertTrue("演出はそのカードの場所に出す", summoned.card === lurker)
        assertEquals("字幕に名前を出さない", "裏側のカード", summoned.text)
        assertFalse(state.signals.any { it.kind != BoardSignalKind.TARGETED && it.text.contains("潜む者") })
    }

    @Test
    fun `a monster special summoned face-up is named as before`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val hero = card("現れる者", CardKind.MONSTER)
        me.deck.add(hero)
        val caller = spell(
            "光の呼び声",
            SpecialSummonAction(
                scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.MONSTER)))
            )
        )
        me.hand.add(caller)
        state.signals.clear()

        assertTrue(engine.activateCard(caller, me))

        assertTrue(state.log.any { it == "Aは「現れる者」を特殊召喚した。" })
        assertEquals("「現れる者」", state.signals.single { it.kind == BoardSignalKind.SUMMONED }.text)
    }

    @Test
    fun `a failed activation of a hand card tells its owner why but does not name it in the log`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        // 自分の墓地にモンスターがいないと使えない魔法。
        val revive = spell(
            "空振りの蘇生",
            SpecialSummonAction(
                scope = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
            )
        )
        me.hand.add(revive)

        assertFalse(engine.activateCard(revive, me))

        assertFalse("手札のカードの名前がログに出ている", state.log.any { it.contains("空振りの蘇生") })
        assertTrue(state.log.any { it == "Aはカードを発動できなかった。" })
        assertTrue("本人には理由を伝える", interaction.notices.single().startsWith("「空振りの蘇生」："))
    }

    @Test
    fun `a failed activation of a face-up card is still logged with its name`() = runBlocking {
        val (state, engine) = game()
        val me = state.players[0]
        val idol = card(
            "動かない像", CardKind.MONSTER,
            EffectText(
                clauses = listOf(
                    EffectClause(
                        costs = listOf(PayLifeCost(9000)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        )
        me.monsterZones[0] = idol

        assertFalse(engine.activateCard(idol, me))

        assertTrue(state.log.any { it.startsWith("「動かない像」は発動できなかった：") })
    }
}
