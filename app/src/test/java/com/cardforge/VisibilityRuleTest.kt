package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定14の決まり（Visibility.kt）を、場所 × 表裏 × 持ち主 × 見る人 × 遊び方 の表で確かめる。
 * そのうえで、問い合わせ・字幕・お知らせ・画面の「詳細を開く」がその決まりを通っていることを見る。
 */
class VisibilityRuleTest {

    /** カードを置く場所と向き。 */
    private enum class Place(
        /** 持ち主でない人が知ってよいか。 */
        val otherMayKnow: Boolean,
        /** 名前を伏せるときの呼び名（「Bの」のあと）。 */
        val label: String
    ) {
        HAND(false, "手札のカード"),
        DECK(false, "デッキのカード"),
        MONSTER_ATTACK(true, ""),
        MONSTER_DEFENSE(true, ""),
        MONSTER_FACE_DOWN(false, "裏側のカード"),
        SPELL_TRAP_FACE_UP(true, ""),
        SPELL_TRAP_SET(false, "裏側のカード"),
        GRAVEYARD(true, ""),
        BANISHED(true, "")
    }

    private fun put(owner: PlayerState, place: Place, name: String): CardInstance {
        val kind = when (place) {
            Place.SPELL_TRAP_FACE_UP, Place.SPELL_TRAP_SET -> CardKind.TRAP
            else -> CardKind.MONSTER
        }
        val card = testCard(name, kind)
        when (place) {
            Place.HAND -> owner.hand += card
            Place.DECK -> owner.deck += card
            Place.MONSTER_ATTACK -> owner.monsterZones[owner.freeMonsterZones().first()] = card
            Place.MONSTER_DEFENSE -> {
                card.position = Position.DEFENSE
                owner.monsterZones[owner.freeMonsterZones().first()] = card
            }
            Place.MONSTER_FACE_DOWN -> {
                card.position = Position.DEFENSE
                card.faceDown = true
                owner.monsterZones[owner.freeMonsterZones().first()] = card
            }
            Place.SPELL_TRAP_FACE_UP -> owner.spellTrapZones[owner.freeSpellTrapZones().first()] = card
            Place.SPELL_TRAP_SET -> {
                card.faceDown = true
                owner.spellTrapZones[owner.freeSpellTrapZones().first()] = card
            }
            Place.GRAVEYARD -> owner.graveyard += card
            Place.BANISHED -> owner.banished += card
        }
        return card
    }

    private fun freshState() = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B"))).also {
        it.turn = 3
        it.turnPlayerIndex = 0
    }

    @Test
    fun `the table of zone, face, owner and viewer`() {
        val failures = mutableListOf<String>()
        for (place in Place.entries) {
            for (ownerIndex in 0..1) {
                val state = freshState()
                val owner = state.players[ownerIndex]
                val card = put(owner, place, "秘札")
                for (viewer in 0..1) {
                    val expected = viewer == ownerIndex || place.otherMayKnow
                    val got = state.mayKnow(card, viewer)
                    if (got != expected) failures += "$place owner=$ownerIndex viewer=$viewer: expected $expected, got $got"
                    val name = state.nameFor(card, viewer)
                    val expectedName = if (expected) "「秘札」" else "${owner.name}の${place.label}"
                    if (name != expectedName) failures += "$place owner=$ownerIndex viewer=$viewer: name '$name' != '$expectedName'"
                }
                // ログ・字幕は両方が読む。
                val public = place.otherMayKnow
                if (state.isPublic(card) != public) failures += "$place owner=$ownerIndex: isPublic != $public"
                val expectedPublicName = if (public) "「秘札」" else "${owner.name}の${place.label}"
                if (state.publicName(card) != expectedPublicName) {
                    failures += "$place owner=$ownerIndex: publicName '${state.publicName(card)}'"
                }
                val hiddenFrom = if (public) emptySet() else setOf(1 - ownerIndex)
                if (state.hiddenFrom(card) != hiddenFrom) failures += "$place owner=$ownerIndex: hiddenFrom ${state.hiddenFrom(card)}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `a revealed card may be known by the other player while it stays revealed`() {
        for (place in listOf(Place.HAND, Place.DECK, Place.MONSTER_FACE_DOWN, Place.SPELL_TRAP_SET)) {
            val state = freshState()
            val card = put(state.players[1], place, "見せた札")
            card.revealedUntilTurn = state.turn
            assertTrue("$place revealed this turn", state.mayKnow(card, 0))
            assertTrue("$place revealed this turn", state.isPublic(card))
            state.turn += 1
            assertFalse("$place no longer revealed", state.mayKnow(card, 0))
            card.revealedUntilTurn = CardInstance.PERMANENT_REVEAL
            assertTrue("$place revealed for good", state.mayKnow(card, 0))
        }
    }

    @Test
    fun `tokens, cards nowhere and cards being activated are known by both players`() {
        val state = freshState()
        val token = CardInstance(newId(), CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, isToken = true))
        token.faceDown = true
        token.position = Position.DEFENSE
        state.players[1].monsterZones[0] = token
        assertTrue("トークンは出した効果が名前を書いている", state.mayKnow(token, 0))

        val nowhere = testCard("どこにも無い札", CardKind.MONSTER)
        assertTrue(state.isPublic(nowhere))

        val handEffect = put(state.players[1], Place.HAND, "手札で使う札")
        assertFalse(state.mayKnow(handEffect, 0))
        state.activating += handEffect
        assertTrue("発動している間は公開", state.mayKnow(handEffect, 0))
        assertEquals("「手札で使う札」", state.publicName(handEffect))
        state.activating.clear()
        assertFalse(state.mayKnow(handEffect, 0))
    }

    @Test
    fun `the screen asks the same rule for the person looking, in both modes`() {
        for (versusAi in listOf(true, false)) {
            val c = testController(versusAi)
            val state = c.state
            for (place in Place.entries) {
                for (ownerIndex in 0..1) {
                    val card = put(state.players[ownerIndex], place, "盤の札")
                    for (bottom in 0..1) {
                        // AI 戦では、見ているのはいつも人間（0）。2人対戦では下に出ている人。
                        val viewer = if (versusAi) 0 else bottom
                        assertEquals(viewer, c.screenViewer(bottom))
                        val expected = viewer == ownerIndex || place.otherMayKnow
                        assertEquals(
                            "versusAi=$versusAi $place owner=$ownerIndex bottom=$bottom",
                            expected, c.mayInspect(card, bottom)
                        )
                    }
                    // 置いた札は片付けて、次の場所のために空きを作る。
                    listOf(state.players[ownerIndex].monsterZones, state.players[ownerIndex].spellTrapZones).forEach { zones ->
                        zones.indices.forEach { i -> if (zones[i] === card) zones[i] = null }
                    }
                    state.players[ownerIndex].hand.remove(card)
                    state.players[ownerIndex].deck.remove(card)
                    state.players[ownerIndex].graveyard.remove(card)
                    state.players[ownerIndex].banished.remove(card)
                }
            }
        }
    }

    @Test
    fun `a selection marks each candidate the answering player may not know`() = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val shown = put(b, Place.MONSTER_ATTACK, "表の守り手")
        val setMonster = put(b, Place.MONSTER_FACE_DOWN, "伏せた守り手")
        val setTrap = put(b, Place.SPELL_TRAP_SET, "伏せた罠")
        val breaker = testSpell(
            "粉砕", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD))
        )
        a.hand += breaker
        script.cards = { asked -> asked.candidates.filter { it === shown } }

        assertTrue(engine.activateCard(breaker, a))

        val ask = script.asked.single { it.prompt == "破壊するカードを選択" }
        assertEquals(3, ask.candidates.size)
        assertTrue(ask.info.hides(setMonster))
        assertTrue(ask.info.hides(setTrap))
        assertFalse(ask.info.hides(shown))
        assertEquals(2, ask.info.hiddenCandidates.size)
    }

    @Test
    fun `the screen's selection prompt tells which candidates to draw as a card back`() = runBlocking {
        val c = testController(versusAi = true)
        val state = c.state
        val me = state.players[0]
        val foe = state.players[1]
        state.phase = Phase.MAIN1
        val setMonster = put(foe, Place.MONSTER_FACE_DOWN, "伏せた守り手")
        val shown = put(foe, Place.MONSTER_ATTACK, "表の守り手")
        val breaker = testSpell("粉砕", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        me.hand += breaker
        val job = launch { c.engine.activateCard(breaker, me) }
        untilPromptOrIdle(c)
        val prompt = c.pendingPrompt as DuelPrompt.CardSelection
        assertTrue(prompt.isHidden(setMonster))
        assertFalse(prompt.isHidden(shown))
        c.resolveSelection(listOf(shown), prompt)
        job.join()
    }

    @Test
    fun `a card summoned from the other player's hand is not named in the position prompt`() = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val stolen = put(b, Place.HAND, "奪われる者")
        val thief = testSpell(
            "手札強奪",
            SpecialSummonAction(
                scope = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND),
                positionChoices = listOf(Position.ATTACK, Position.DEFENSE)
            )
        )
        a.hand += thief

        assertTrue(engine.activateCard(thief, a))

        val pick = script.asked.single { it.info.purpose == PromptPurpose.GENERAL && it.candidates.any { c -> c === stolen } }
        assertTrue("選ぶとき、相手の手札は裏のまま", pick.info.hides(stolen))
        val position = script.of(PromptPurpose.CHOOSE_POSITION).single()
        assertFalse("表示形式の問い合わせに名前を出さない: ${position.prompt}", position.prompt.contains("奪われる者"))
        assertEquals("Bの手札のカードを出す表示形式を選択", position.prompt)
        assertNull("見えないカードは、きっかけのカードとして渡さない", position.info.subject)
        // 出したあとは表なので、ログには名前が出てよい。
        assertTrue(a.monsters.any { it === stolen })
    }

    @Test
    fun `a response to a hand activation still gets the activated card as its subject`() = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val b = state.players[1]
        val herald = testCard(
            "手札の伝令", CardKind.MONSTER,
            EffectText(
                locations = listOf(ActivationLocation.HAND),
                clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
            )
        )
        a.hand += herald
        repeat(2) { a.deck += testCard("山札", CardKind.MONSTER) }
        setTrap(b, testCard("応じる罠", CardKind.TRAP, EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))))
        repeat(2) { b.deck += testCard("山札", CardKind.MONSTER) }

        assertTrue(engine.activateCard(herald, a))

        val response = script.of(PromptPurpose.RESPONSE).first()
        assertSame("発動は公開されている", herald, response.info.subject)
        assertSame(herald, response.info.trigger?.card)
        assertTrue("発動が終われば、公開の印は外れる", state.activating.isEmpty())
    }

    @Test
    fun `a card searched from the deck is not named in the targeted caption`() = runBlocking {
        val script = Scripted()
        val (state, engine) = scriptedGame(script)
        val a = state.players[0]
        val wanted = put(a, Place.DECK, "探し物")
        a.deck += testCard("ほかの札", CardKind.MONSTER)
        val search = testSpell("探索", ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK)))
        a.hand += search
        script.cards = { asked -> asked.candidates.filter { it === wanted } }
        state.signals.clear()

        assertTrue(engine.activateCard(search, a))

        val targeted = state.signals.single { it.kind == BoardSignalKind.TARGETED }
        assertEquals("デッキのカード", targeted.text)
        assertTrue(state.signals.none { it.text.contains("探し物") })
        assertTrue(state.log.none { it.contains("探し物") })
    }

    @Test
    fun `a notice carries the player it was meant for`() = runBlocking {
        val c = testController(versusAi = false)
        val state = c.state
        state.phase = Phase.MAIN1
        val p1 = state.players[1]
        // 相手のターンに、自分の手札のカードを発動しようとした（できない）。お知らせは自分宛て。
        val spell = testSpell("場違いの術", DrawAction(PlayerRef.SELF, 1))
        p1.hand += spell
        c.engine.activateCard(spell, p1)
        val toast = c.toasts.last()
        assertEquals(1, toast.playerIndex)
        assertTrue(toast.text.contains("場違いの術"))
        assertTrue("ログには名前を出さない: ${state.log.last()}", state.log.none { it.contains("場違いの術") })
    }
}
