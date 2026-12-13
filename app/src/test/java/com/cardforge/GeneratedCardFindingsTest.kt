package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生成したカードでの自己対戦（[GeneratedCardFuzzTest]）が見つけた不具合を、小さな盤面にしたもの。
 * レビュー b3（r-engine-generated）の RG-1〜RG-14。どれも a143743 では失敗していた。
 */
class GeneratedCardFindingsTest {

    private fun spell(name: String, vararg actions: Action, costs: List<Cost> = emptyList(), mode: ActivationMode = ActivationMode.OPTIONAL) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL,
            effect = EffectText(clauses = listOf(EffectClause(mode = mode, costs = costs, actions = actions.toList())))))

    private fun monster(name: String, effect: EffectText? = null, atk: Int = 1000) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = atk, def = 1000, effect = effect))

    // ---------------------------------------------------------------------------------------------------------------
    // RG-1: 「相手の手札のカードを1枚ランダムに発動する」(ActivateCardAction, who = OPPONENT)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `activating a card of the opponent's hand does not name it to the activator`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val secret = monster("秘密の竜")
        b.hand += secret
        val thief = spell("盗み見の術", ActivateCardAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.RANDOM)))
        a.hand += thief
        // 相手のカードは発動できないので、この効果は処理できるものが無い（発動できない）。発動を試みても、
        // 断りのお知らせが相手の手札のカードの名前を書いてはいけない。
        assertFalse("nothing to activate: only the other player's card", engine.activatableCards(a).any { it === thief })
        engine.activateCard(thief, a)
        // A never saw B's hand; the notice must not tell A what the card is.
        val leaked = ui.notices.filter { it.contains("「秘密の竜」") }
        assertEquals("notices naming B's hidden hand card to A: $leaked", emptyList<String>(), leaked)
        assertTrue(b.hand.any { it === secret })
    }

    @Test
    fun `a refusal notice for the other player's hidden card does not name it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val secret = spell("秘密の強欲", DrawAction(PlayerRef.SELF, 1))
        b.hand += secret
        // 画面や AI が間違えて相手の手札のカードを渡しても、断りの文はそのカードを名前で書かない。
        assertFalse(engine.activateCard(secret, a))
        assertEquals("notices: ${ui.notices}", emptyList<String>(), ui.notices.filter { it.contains("秘密の強欲") })
    }

    @Test
    fun `activating a spell of the opponent's hand does not make it the activator's card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        b.deck += List(3) { monster("Bの山札$it") }
        a.deck += List(3) { monster("Aの山札$it") }
        val bSpell = spell("Bの強欲", DrawAction(PlayerRef.SELF, 2))
        b.hand += bSpell
        val thief = spell("盗み打ち", ActivateCardAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, selection = SelectionMode.RANDOM)))
        a.hand += thief
        // a143743: B's spell is put into A's spell/trap zone, A activates it as A's own card (A draws 2) and it ends in
        // A's graveyard. Now the other player's cards are not candidates: there is nothing to activate.
        engine.activateCard(thief, a)
        assertFalse("B's spell ended in A's graveyard", a.graveyard.any { it === bSpell })
        assertTrue("B's spell stays in B's hand", b.hand.any { it === bSpell })
        assertEquals("A drew with B's card", 0, a.hand.count { it.card.name.startsWith("Aの山札") })
    }

    @Test
    fun `activating cards of both hands activates only the activator's own card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { monster("Aの山札$it") }
        b.deck += List(3) { monster("Bの山札$it") }
        val mine = spell("Aの強欲", DrawAction(PlayerRef.SELF, 1))
        val theirs = spell("Bの強欲", DrawAction(PlayerRef.SELF, 1))
        a.hand += mine
        b.hand += theirs
        val both = spell("総出の術", ActivateCardAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.HAND, selection = SelectionMode.ALL)))
        a.hand += both
        assertTrue(engine.activateCard(both, a))
        assertTrue("A's own spell was activated: ${state.log}", a.graveyard.any { it === mine })
        assertTrue("B's spell stays in B's hand", b.hand.any { it === theirs })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-2: ChangePositionAction whose scope reaches the hand / deck / graveyard turns those cards face-down
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `changing the position of cards outside the monster zone leaves no face-down card off the field`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val inGrave = monster("墓地の兵")
        val inHand = monster("手札の兵")
        val onField = monster("場の兵")
        a.graveyard += inGrave
        a.hand += inHand
        a.monsterZones[0] = onField
        val flip = spell("伏せ直し", ChangePositionAction(
            CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.GRAVEYARD, ZoneType.HAND, ZoneType.MONSTER_ZONE), selection = SelectionMode.ALL),
            Position.FACE_DOWN_DEFENSE))
        a.hand += flip
        assertTrue(engine.activateCard(flip, a))
        assertTrue("the monster on the field was set", onField.faceDown)
        assertFalse("a face-down card in the graveyard", inGrave.faceDown)
        assertFalse("a face-down card in the hand", inHand.faceDown)
        // A face-down card in the graveyard no longer matches any filter that reads its contents (filtersWouldReveal):
        val revive = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
        assertTrue("the graveyard monster can no longer be chosen by a monster filter", engine.candidates(revive, a).any { it === inGrave })
    }

    @Test
    fun `a position change that reaches only cards off the field cannot be activated`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val inGrave = monster("墓地の兵")
        a.graveyard += inGrave
        val flip = spell("伏せ直し", ChangePositionAction(
            CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.GRAVEYARD, ZoneType.HAND), selection = SelectionMode.ALL),
            Position.FACE_DOWN_DEFENSE))
        a.hand += flip
        assertFalse("nothing in a monster zone to change", engine.activatableCards(a).any { it === flip })
        engine.activateCard(flip, a)
        assertFalse(inGrave.faceDown)
    }

    @Test
    fun `stat changes, counters and protections are not put on cards in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val inHand = monster("手札の兵")
        val onField = monster("場の兵")
        a.hand += inHand
        a.monsterZones[0] = onField
        val everywhere = CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.HAND, ZoneType.MONSTER_ZONE), selection = SelectionMode.ALL)
        val buff = spell("総強化", ModifyStatAction(everywhere, StatKind.ATK, 500),
            AddCounterAction(everywhere, amount = 1), GrantProtectionAction(everywhere, ProtectionKind.EFFECT_DESTRUCTION))
        a.hand += buff
        assertTrue(engine.activateCard(buff, a))
        assertEquals(1500, engine.atkOf(onField))
        assertEquals("ATK change kept by a hand card (it would carry it onto the field)", 0, inHand.atkMod)
        assertEquals(0, inHand.counterCount(null))
        assertTrue(inHand.turnProtections.isEmpty())
        assertEquals(1, onField.counterCount(null))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-3: 「墓地へ送られた場合」「除外された場合」「フィールドを離れた場合」 fire only for destroy and the
    //       to-graveyard / banish effects; discards, mills, tributes, self-costs and moving costs send no event.
    // ---------------------------------------------------------------------------------------------------------------

    private fun graveWatcher(name: String, event: GameEventType) = monster(name, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(event, selfOnly = true)),
            locations = listOf(ActivationLocation.GRAVEYARD, ActivationLocation.BANISHED),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))))))

    @Test
    fun `a monster discarded as a cost triggers its own when-sent-to-the-graveyard effect`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { monster("山札$it") }
        val watcher = graveWatcher("墓守の霊", GameEventType.SENT_TO_GRAVEYARD)
        a.hand += watcher
        val draw = spell("手札入れ替え", DrawAction(PlayerRef.SELF, 1), costs = listOf(DiscardCost(1)))
        a.hand += draw
        assertTrue(engine.activateCard(draw, a))
        assertTrue("the watcher was discarded", a.graveyard.any { it === watcher })
        assertEquals("「このカードが墓地へ送られた場合、相手に500ダメージ」 did not fire", 7500, b.life)
    }

    @Test
    fun `a monster discarded by an effect triggers its own when-sent-to-the-graveyard effect`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val watcher = graveWatcher("墓守の霊", GameEventType.SENT_TO_GRAVEYARD)
        a.hand += watcher
        val discard = spell("手札断ち", DiscardAction(PlayerRef.SELF, 1))
        a.hand += discard
        assertTrue(engine.activateCard(discard, a))
        assertTrue(a.graveyard.any { it === watcher })
        assertEquals("discard by an effect did not fire 「墓地へ送られた場合」", 7500, b.life)
    }

    @Test
    fun `a monster tributed for a cost triggers its own when-sent-to-the-graveyard effect`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val watcher = graveWatcher("墓守の霊", GameEventType.SENT_TO_GRAVEYARD)
        a.monsterZones[0] = watcher
        val tribute = spell("生贄の儀", DrawAction(PlayerRef.SELF, 0), RecoverAction(PlayerRef.SELF, 100), costs = listOf(TributeCost(1)))
        a.hand += tribute
        assertTrue(engine.activateCard(tribute, a))
        assertTrue(a.graveyard.any { it === watcher })
        assertEquals("tribute did not fire 「墓地へ送られた場合」", 7500, b.life)
    }

    @Test
    fun `a card banished by its own cost triggers its own when-banished effect`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val card = monster("除外の霊", EffectText(clauses = listOf(
            EffectClause(locations = listOf(ActivationLocation.GRAVEYARD), costs = listOf(DiscardSelfCost(banish = true)),
                actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
            EffectClause(mode = ActivationMode.MANDATORY, locations = listOf(ActivationLocation.BANISHED),
                conditions = listOf(EventCondition(GameEventType.BANISHED, selfOnly = true)),
                actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
        )))
        a.graveyard += card
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.banished.any { it === card })
        assertEquals("banishing itself as a cost did not fire 「除外された場合」", 7500, b.life)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-4: "when this card is destroyed / leaves the field" with the default 【場所】 (field) can never fire, and nothing
    //       in the banished zone is ever asked about an event (dispatchInner skips the banished zone).
    //       Two STARTER cards are affected.
    // ---------------------------------------------------------------------------------------------------------------

    private fun starter(name: String) = CardInstance(newId(), com.cardforge.data.DefaultData.seed().cards.first { it.name == name })

    @Test
    fun `starter card Alma (machine knight) deals 800 when it is destroyed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val alma = starter("機械騎士アルマ")
        b.monsterZones[0] = alma
        val hole = spell("破壊の術", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand += hole
        assertTrue(engine.activateCard(hole, a))
        assertTrue(b.graveyard.any { it === alma })
        assertEquals("「このカードが破壊された場合、相手に800ダメージ」 (mandatory) did not fire", 7200, a.life)
    }

    @Test
    fun `starter card Echo Titan returns to the hand when the opponent banishes it`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val giant = starter("残響の巨神")
        b.monsterZones[0] = giant
        val exile = spell("追放の術", BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand += exile
        assertTrue(engine.activateCard(exile, a))
        assertTrue("B was never asked about 残響の巨神 (its ●除外 branch)", ui.asked.any { it.playerIndex == 1 && it.info.subject === giant })
        assertTrue("「除外ゾーンなら、このカードを手札に戻す」 did not happen", b.hand.any { it === giant })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-5: 「手札のモンスター1体を相手に見せる」 shows every matching card (reveal ignores selection and count)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a reveal cost of one chosen card shows only that card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += List(3) { monster("山札$it") }
        val hand = listOf(monster("竜A"), monster("竜B"), monster("竜C"))
        a.hand += hand
        val oneOf = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)),
            count = 1, selection = SelectionMode.CHOOSE)
        val card = spell("竜の証", DrawAction(PlayerRef.SELF, 1), costs = listOf(RevealCost(oneOf)))
        a.hand += card
        val text = com.cardforge.text.EffectTextRenderer.render(card.card, state.master)
        assertTrue(engine.activateCard(card, a))
        val shownNames = hand.map { it.card.name }.filter { n -> state.log.any { it.contains("「$n」") } }
        assertEquals("card text: $text\nlog: ${state.log}", 1, shownNames.size)
    }

    @Test
    fun `a reveal effect of one chosen card shows only that card`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val hand = listOf(monster("竜A"), monster("竜B"), monster("竜C"))
        a.hand += hand
        val card = spell("竜の告白", RevealAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1, selection = SelectionMode.CHOOSE)))
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        val shownNames = hand.map { it.card.name }.filter { n -> state.log.any { it.contains("「$n」") } }
        assertEquals("log: ${state.log}", 1, shownNames.size)
    }

    // RG-6: a card revealed 「ずっと」 in the deck stays revealed after it is drawn into the hand
    @Test
    fun `a card revealed for good in the deck is hidden again once drawn`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val top = monster("天辺の札")
        a.deck += top
        a.deck += List(3) { monster("山札$it") }
        val card = spell("山札透視", RevealAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, selection = SelectionMode.ALL), RevealDuration.PERMANENT))
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        engine.draw(a, 1)
        assertTrue(a.hand.any { it === top })
        // RevealDuration.PERMANENT: 「その領域にある限り、表にしたままにする」
        assertFalse("B can still see the drawn card in A's hand", state.mayKnow(top, 1))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-7: a 「レベルの合計がぴったり同じ」 material summon offers materials that cannot complete the sum; one wrong pick
    //       wastes the activation (the material prompt cannot be cancelled).
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an exact-level material summon only offers materials that can still complete the sum`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val ritual = CardInstance(newId(), CardDef(id = newId(), name = "儀式の巨人", kind = CardKind.MONSTER, level = 8, atk = 3000, def = 3000))
        a.hand += ritual
        a.monsterZones[0] = CardInstance(newId(), CardDef(id = newId(), name = "六の兵", kind = CardKind.MONSTER, level = 6))
        a.monsterZones[1] = CardInstance(newId(), CardDef(id = newId(), name = "四の兵A", kind = CardKind.MONSTER, level = 4))
        a.monsterZones[2] = CardInstance(newId(), CardDef(id = newId(), name = "四の兵B", kind = CardKind.MONSTER, level = 4))
        val rite = spell("ぴったりの儀式", MaterialSummonAction(requirement = MaterialRequirement.LEVEL_EXACT))
        a.hand += rite
        assertTrue(engine.activateCard(rite, a))
        val offered = ui.asked.filter { it.prompt.startsWith("素材にするカードを選択") }.map { q -> q.candidates.map { it.card.name } }
        assertTrue("material prompts: $offered\nlog: ${state.log}", a.monsters.any { it === ritual })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-8: a monster effect used from the hand (【場所】手札) with the monster's default 【発動後】「そのまま残す」 sends the
    //       monster to the graveyard after it resolves.
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a hand monster effect with the default after-activation stays in the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.deck += List(3) { monster("山札$it") }
        val seer = monster("見せる賢者", EffectText(clauses = listOf(EffectClause(
            locations = listOf(ActivationLocation.HAND),
            costs = listOf(RevealCost(CardScope(selfOnly = true))),
            actions = listOf(DrawAction(PlayerRef.SELF, 1)),
            limits = listOf(UsageLimit())))))
        a.hand += seer
        val text = com.cardforge.text.EffectTextRenderer.render(seer.card, state.master)
        assertTrue(engine.activateCard(seer, a))
        assertTrue("text: $text\nlog: ${state.log}\nthe monster is in ${engine.locate(seer)?.zone}", a.hand.any { it === seer })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-9: a target that a 「対象になった場合」 trigger moved away is still processed wherever it went
    //       (destroyed out of the hand, banished out of the deck, summoned from the hand...).
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a target that escaped to the hand when targeted is not destroyed out of the hand`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val dodger = monster("身代わりの影", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.TARGETED, selfOnly = true)),
            actions = listOf(ToHandAction(CardScope(selfOnly = true)))))))
        b.monsterZones[0] = dodger
        val hole = spell("破壊の術", DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)))
        a.hand += hole
        assertTrue(engine.activateCard(hole, a))
        assertTrue("log: ${state.log}\n影 is in ${engine.locate(dodger)?.zone}", b.hand.any { it === dodger })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-10: past the trigger-depth cap (4) an event is dropped whole: no board signal, no record for 「〜したターン」,
    //        no log line. Three ordinary chained triggers reach it.
    // ---------------------------------------------------------------------------------------------------------------

    private fun trigger(name: String, event: GameEventType, who: PlayerRef, vararg actions: Action) = monster(name, EffectText(clauses = listOf(
        EffectClause(mode = ActivationMode.MANDATORY, conditions = listOf(EventCondition(event, who = who)), actions = actions.toList()))))

    @Test
    fun `a card destroyed at the end of a four-trigger chain still gets its signals and record`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val rec = SignalRecorder()
        state.listener = rec
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { monster("山札$it") }
        a.monsterZones[0] = trigger("一の鎖", GameEventType.DAMAGE_TAKEN, PlayerRef.OPPONENT, DrawAction(PlayerRef.SELF, 1))
        a.monsterZones[1] = trigger("二の鎖", GameEventType.CARD_DRAWN, PlayerRef.SELF, RecoverAction(PlayerRef.SELF, 100))
        a.monsterZones[2] = trigger("三の鎖", GameEventType.LIFE_RECOVERED, PlayerRef.SELF,
            DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(NameFilter("一体目")), selection = SelectionMode.ALL)))
        val fourth = trigger("四の鎖", GameEventType.DESTROYED, PlayerRef.OPPONENT,
            DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.monsterZones[3] = fourth
        val first = monster("一体目")
        val second = monster("二体目")
        b.monsterZones[0] = first
        b.monsterZones[1] = second
        val shot = spell("一撃", DamageAction(PlayerRef.OPPONENT, 100))
        a.hand += shot
        assertTrue(engine.activateCard(shot, a))
        assertTrue("the chain did run: ${state.log}", b.graveyard.any { it === second })
        val kinds = rec.signals.map { "${it.kind}:${it.card?.card?.name}" }
        assertTrue("no ACTIVATED signal for 四の鎖: $kinds", rec.signals.any { it.kind == BoardSignalKind.ACTIVATED && it.card === fourth })
        assertTrue("no DESTROYED signal for 二体目: $kinds", rec.signals.any { it.kind == BoardSignalKind.DESTROYED && it.card === second })
        assertTrue("「破壊されたターン」 cannot see 二体目", state.eventsThisTurn.any { it.type == GameEventType.DESTROYED && it.card === second })
    }

    @Test
    fun `a continuous effect whose location is the banished zone applies while the card is banished`() {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val soldier = monster("兵", atk = 1000)
        a.monsterZones[0] = soldier
        val spirit = monster("除外の守護霊", EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.CONTINUOUS, locations = listOf(ActivationLocation.BANISHED),
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, 500))))))
        a.banished += spirit
        assertEquals("「【場所】除外ゾーン：自分のモンスターの攻撃力500アップ」 does nothing", 1500, engine.atkOf(soldier))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-11: no owner: a card that leaves the other player's field goes to THAT player's graveyard / hand / deck for good
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a monster taken from the opponent's graveyard goes back to its owner's graveyard when destroyed`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val dragon = monster("Bの竜")
        b.graveyard += dragon
        val reborn = spell("死者の蘇り", SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))))
        a.hand += reborn
        assertTrue(engine.activateCard(reborn, a))
        assertTrue(a.monsters.any { it === dragon })
        val hole = spell("破壊の術", DestroyAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)))
        a.hand += hole
        assertTrue(engine.activateCard(hole, a))
        assertTrue("B's monster ended in A's graveyard: A=${a.graveyard.map { it.card.name }} B=${b.graveyard.map { it.card.name }}", b.graveyard.any { it === dragon })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-12: the duel ends inside a cost (a trigger on 「見せた場合」 ends it) and the next cost still asks the player
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `no cost prompt after a reveal cost's trigger ended the duel`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        a.deck += List(3) { monster("山札$it") }
        a.hand += monster("見せ札1")
        a.hand += monster("見せ札2")
        val card = spell("見せて引く", DrawAction(PlayerRef.SELF, 1), costs = listOf(
            RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL)), DiscardCost(1)))
        a.hand += card
        b.monsterZones[0] = monster("覗き魔", EffectText(clauses = listOf(EffectClause(mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.REVEALED, who = PlayerRef.OPPONENT)),
            actions = listOf(DamageAction(PlayerRef.OPPONENT, 8000)), limits = listOf(UsageLimit())))))
        // Review b5 (F5-8): the 「見せた場合」 trigger of a reveal cost now resolves when the payment ends, so the discard is
        // asked first (before the result) and the trigger then ends the duel. What this test keeps: no question after it.
        val askedAfterResult = mutableListOf<String>()
        ui.cards = { q -> if (state.finished && q.info.purpose == PromptPurpose.COST) askedAfterResult += q.prompt; null }
        engine.activateCard(card, a)
        assertTrue("the duel ended: ${state.log}", state.finished)
        assertEquals("cost prompts to A after the result: $askedAfterResult", 0, askedAfterResult.size)
        assertTrue("the trigger came after the payment: ${state.log}",
            state.log.indexOfFirst { it.contains("手札を1枚捨てた") } < state.log.indexOfFirst { it.contains("覗き魔") })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-13: a scope that names both 「フィールド」 and 「モンスターゾーン」 lists every monster twice: all-effects apply
    //        twice, counts double, and a 「1体選んで」 prompt shows duplicates.
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a scope over the field and the monster zone counts each monster once`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val soldier = monster("兵", atk = 1000)
        a.monsterZones[0] = soldier
        val both = CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.FIELD, ZoneType.MONSTER_ZONE), selection = SelectionMode.ALL)
        val buff = spell("全体強化", ModifyStatAction(both, StatKind.ATK, 500))
        a.hand += buff
        assertTrue(engine.activateCard(buff, a))
        assertEquals("「自分のフィールドまたはモンスターゾーンの全てのカードの攻撃力を500アップ」", 1500, engine.atkOf(soldier))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // RG-14: a large token count loops once per token even when the zones are full, writing one log line each time
    //        (the editor's number field has no upper bound; 「カードの枚数で決める」 starts at ×100).
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a huge token count stops when the monster zones are full`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val tokenDef = CardDef(id = "tok", name = "羊トークン", kind = CardKind.MONSTER, level = 1, isToken = true)
        state.tokenDefs = listOf(tokenDef)
        val flock = spell("羊の大群", CreateTokenAction("tok", countValue = FixedValue(300_000)))
        a.hand += flock
        val t = System.nanoTime()
        assertTrue(engine.activateCard(flock, a))
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(5, a.monsters.size)
        // On a143743 every one of the 299,995 tokens that do not fit writes 「モンスターゾーンに空きが無いため…」; the 300-line log
        // keeps nothing else, and the call takes seconds (1,000,000,000 — a number the editor accepts — never ends).
        assertTrue("took $ms ms; log now: ${state.log.distinct().take(3)}", ms < 500 && state.log.count { it.contains("空きが無い") } <= 1)
    }

    @Test
    fun `a choose-two over the field and the monster zone never offers the same card twice`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val only = monster("ただ一体")
        a.monsterZones[0] = only
        val both = CardScope(who = PlayerRef.SELF, zones = listOf(ZoneType.FIELD, ZoneType.MONSTER_ZONE), count = 2)
        val buff = spell("二体強化", ModifyStatAction(both, StatKind.ATK, 500))
        a.hand += buff
        // On a143743 the card is activatable with ONE monster (it counts as two) ...
        val activatable = engine.activatableCards(a).any { it === buff }
        if (activatable) engine.activateCard(buff, a)
        val q = ui.asked.firstOrNull { it.prompt == "効果の対象を選択" }
        // ... and asks for 2 of [ただ一体, ただ一体]: DuelScreen's LazyColumn keys items by uid (duplicate key -> crash),
        // and a screen that toggles by identity can never pick two (stuck, the prompt cannot be cancelled).
        val distinct = q?.candidates?.distinctBy { System.identityHashCode(it) }?.size
        assertFalse("activatable=$activatable prompt=${q?.candidates?.map { it.card.name }} min=${q?.min}", activatable && q != null && distinct!! < q.candidates.size)
    }
}
