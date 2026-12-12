package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「決して働かない」注意（model/CardEngineRules.kt）の、レビュー b4（r-data-3）で見つかった誤り。
 *
 * CardNeverWorksTest と同じく、注意の文が言うことを本物のエンジンで確かめる。
 * 誤った注意は、働くカードを書き直させてしまうので、まず消す（または言い切れることだけにする）。
 */
class NeverWorksReviewTest {

    private val master = MasterData()

    private fun issues(card: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card)))

    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null, level: Int = 4) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = 1000, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun one(vararg actions: Action, mode: ActivationMode = ActivationMode.OPTIONAL, costs: List<Cost> = emptyList(),
                    conditions: List<Condition> = emptyList(), locations: List<ActivationLocation> = emptyList()) =
        EffectClause(mode = mode, costs = costs, conditions = conditions, locations = locations, actions = actions.toList())

    private fun effect(vararg clauses: EffectClause) = EffectText(clauses = clauses.toList())

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    // ---------------------------------------------------------------------------------------------------------------
    // F1: レベルを数える素材召喚の添え書き（MATERIAL_HIDDEN_LEVELS）は、相手の見えないカードを指すときだけ
    // ---------------------------------------------------------------------------------------------------------------

    private fun ritual(material: CardScope, summon: CardScope = MaterialSummonAction().summon) = spellDef("儀式", effect(one(
        MaterialSummonAction(summon = summon, material = material, destination = MoveDestination.BANISHED,
            requirement = MaterialRequirement.LEVEL_OR_MORE))))

    private fun monsters(who: PlayerRef, vararg zones: ZoneType) =
        CardScope(who = who, zone = zones.first(), zones = zones.toList(), filters = listOf(KindFilter(CardKind.MONSTER)),
            selection = SelectionMode.CHOOSE)

    @Test
    fun `a level material summon from the opponent's graveyard or banished zone works and is not noted`() = runBlocking {
        for (zone in listOf(ZoneType.GRAVEYARD, ZoneType.BANISHED)) {
            val def = ritual(monsters(PlayerRef.OPPONENT, zone))
            assertTrue("$zone: ${issues(def).map { it.text }}", coded(def, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
            val both = ritual(monsters(PlayerRef.BOTH, ZoneType.GRAVEYARD, ZoneType.BANISHED))
            assertTrue(coded(both, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())

            val ui = Scripted()
            ui.cards = { it.candidates.take(maxOf(it.min, 1)) }
            val (state, engine) = scriptedGame(ui)
            val a = state.players[0]
            val b = state.players[1]
            val target = inst(monsterDef("儀式の竜", level = 6))
            a.hand += target
            val theirs = inst(monsterDef("Bの竜", level = 8))
            if (zone == ZoneType.GRAVEYARD) b.graveyard += theirs else b.banished += theirs
            val card = inst(def)
            a.hand += card
            assertTrue(engine.activateCard(card, a))
            assertTrue("$zone: the ritual monster was summoned", a.monsters.any { it === target })
            assertTrue("$zone: B's monster was the material", b.banished.any { it === theirs } && b.graveyard.none { it === theirs })
        }
    }

    @Test
    fun `a level material summon over the opponent's monster zone is noted only about face-down monsters`() = runBlocking {
        val def = ritual(monsters(PlayerRef.OPPONENT, ZoneType.MONSTER_ZONE))
        val note = coded(def, IssueCode.MATERIAL_HIDDEN_LEVELS).single()
        assertEquals(IssueTarget.Clause(0, EffectPart.STEP, 0), note.target)
        assertTrue(note.message, note.message.contains("素材にするカード：相手の裏側表示のモンスターは素材にできません（表側表示のモンスターは使えます）"))
        // 働く書き方なので、場所を墓地へ移すようには勧めない（勧めると、相手の表側のモンスターを使うカードが壊れる）。
        assertFalse(note.message, note.message.contains("墓地"))
        assertFalse(note.message, note.message.contains("手札"))
        assertFalse(note.neverWorks)

        // 表側のモンスターは使える。裏側のモンスターしかいなければ発動できない（注意の言うとおり）。
        val ui = Scripted()
        ui.cards = { it.candidates.take(maxOf(it.min, 1)) }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val target = inst(monsterDef("儀式の竜", level = 6))
        a.hand += target
        val hidden = inst(monsterDef("Bの裏側の竜", level = 8)).also { it.faceDown = true; it.position = Position.DEFENSE }
        b.monsterZones[0] = hidden
        val card = inst(def)
        a.hand += card
        assertFalse("only a face-down monster: cannot be activated", engine.isActivatable(card, a))
        val open = inst(monsterDef("Bの竜", level = 8))
        b.monsterZones[1] = open
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.monsters.any { it === target })
        assertTrue("the face-up monster was the material", b.banished.any { it === open })
        assertTrue("the face-down monster stayed", b.monsterZones[0] === hidden)
    }

    @Test
    fun `the note says which field it is about, and gives hand and deck advice only for the hand and the deck`() {
        // 出すモンスターの欄が相手の手札：素材の欄ではないと分かるように書く。
        val fromHand = ritual(material = MaterialSummonAction().material, summon = monsters(PlayerRef.OPPONENT, ZoneType.HAND))
        val summonNote = coded(fromHand, IssueCode.MATERIAL_HIDDEN_LEVELS).single().message
        assertTrue(summonNote, summonNote.contains("特殊召喚するモンスター：相手の手札のカードは、公開されたものを除いて選べません"))
        assertTrue(summonNote, summonNote.contains("場所に墓地など公開されている場所を選んでください"))
        assertFalse(summonNote, summonNote.contains("素材にするカード"))

        // 出すモンスターの欄が相手の墓地：働くので何も言わない（以前は「素材の場所を墓地に」と言っていた）。
        val fromGrave = ritual(material = MaterialSummonAction().material, summon = monsters(PlayerRef.OPPONENT, ZoneType.GRAVEYARD))
        assertTrue(coded(fromGrave, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())

        // 相手の手札と墓地：手札のことだけ言い、墓地はもう選んであるので場所の選び直しは勧めない。
        val handAndGrave = ritual(monsters(PlayerRef.BOTH, ZoneType.HAND, ZoneType.GRAVEYARD))
        val mixed = coded(handAndGrave, IssueCode.MATERIAL_HIDDEN_LEVELS).single().message
        assertTrue(mixed, mixed.contains("素材にするカード：相手の手札のカードは、公開されたものを除いて素材にできません。"))
        assertFalse(mixed, mixed.contains("選んでください"))

        // 自分のカードだけ・数だけを数える条件は、これまでどおり何も言わない。
        assertTrue(coded(ritual(monsters(PlayerRef.SELF, ZoneType.HAND, ZoneType.DECK, ZoneType.MONSTER_ZONE)), IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
        val byCount = spellDef("数の儀式", effect(one(MaterialSummonAction(material = monsters(PlayerRef.OPPONENT, ZoneType.HAND),
            requirement = MaterialRequirement.COUNT))))
        assertTrue(coded(byCount, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F4: 直し方の文が、カードのすることを変えない
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a cost returning the card itself to the hand or deck is not told to become a graveyard cost`() = runBlocking {
        fun withCost(destination: MoveDestination) = monsterDef("自己回収の兵", effect(one(DrawAction(PlayerRef.SELF, 1),
            costs = listOf(MoveCost(CardScope(selfOnly = true), destination)))))
        val toHand = coded(withCost(MoveDestination.HAND), IssueCode.SELF_MOVE_COST).single()
        assertTrue(toHand.effectNeverRuns)
        assertFalse(toHand.message, toHand.message.contains("このカードを墓地へ送る"))
        assertTrue(toHand.message, toHand.message.contains("コストでこのカード自身を手札に戻すことはできません"))
        assertTrue(toHand.message, toHand.message.contains("【効果】の最後に「手札に加える」（「この効果を持つカード自身を対象にする」）を入れてください"))
        for (deck in listOf(MoveDestination.DECK_TOP, MoveDestination.DECK_BOTTOM)) {
            val message = coded(withCost(deck), IssueCode.SELF_MOVE_COST).single().message
            assertFalse(message, message.contains("このカードを墓地へ送る"))
            assertTrue(message, message.contains("【効果】の最後に「デッキに戻す」"))
        }
        // 墓地・除外は、同じことをするコストの種類があるので、これまでどおりそれを勧める。
        for (same in listOf(MoveDestination.GRAVEYARD, MoveDestination.BANISHED)) {
            val message = coded(withCost(same), IssueCode.SELF_MOVE_COST).single().message
            assertTrue(message, message.contains("コストの種類を「このカードを墓地へ送る」か「このカードを除外する」にしてください"))
        }
        // 与える効果の【コスト】も同じ。
        val giver = monsterDef("授ける兵", effect(one(GrantEffectAction(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
            EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)), costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.HAND)))),
            mode = ActivationMode.CONTINUOUS)))
        val given = coded(giver, IssueCode.SELF_MOVE_COST).single().message
        assertTrue(given, given.contains("「手札に加える」") && !given.contains("このカードを墓地へ送る"))

        // 勧めた書き方（ドローしてから、このカードを手札に加える）は働き、カードは手札に戻る。
        val suggested = monsterDef("戻る兵", effect(one(DrawAction(PlayerRef.SELF, 1), ToHandAction(CardScope(selfOnly = true)))))
        assertTrue(issues(suggested).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(2) { inst(monsterDef("山札$it")) }
        val card = inst(suggested)
        a.monsterZones[0] = card
        assertTrue(engine.activateCard(card, a))
        assertTrue("the card went back to the hand", a.hand.any { it === card })
        assertEquals(2, a.hand.size)
    }

    @Test
    fun `a one-shot step in a spell's continuous effect is pointed to on-activation first, a monster's to optional or mandatory`() = runBlocking {
        val spell = spellDef("永続の強欲", effect(one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.CONTINUOUS)))
        val spellNote = coded(spell, IssueCode.CONTINUOUS_ONE_SHOT).single().message
        assertTrue(spellNote, spellNote.contains("発動タイプを「発動時」（カードを発動したときに処理する）か「任意」「強制」にしてください"))
        val branched = spellDef("永続の場合分け", effect(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK, 100)),
            branches = listOf(EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))), kind = CardKind.TRAP)
        val branchNote = coded(branched, IssueCode.CONTINUOUS_BRANCH).single().message
        assertTrue(branchNote, branchNote.contains("「発動時」（カードを発動したときに処理する）か「任意」「強制」"))
        val monster = monsterDef("永続の兵", effect(one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.CONTINUOUS)))
        val monsterNote = coded(monster, IssueCode.CONTINUOUS_ONE_SHOT).single().message
        assertTrue(monsterNote, monsterNote.contains("発動タイプを「任意」か「強制」にしてください"))
        assertFalse("monsters have no 発動時", monsterNote.contains("発動時"))

        // 勧めた「発動時」は、魔法を発動したときに処理される（「任意」のように別に発動する効果にならない）。
        val fixed = spell.copy(effect = effect(one(DrawAction(PlayerRef.SELF, 1), mode = ActivationMode.ON_ACTIVATION)))
        assertTrue(issues(fixed).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(2) { inst(monsterDef("山札$it")) }
        val card = inst(fixed)
        a.hand += card
        assertTrue(engine.activateCard(card, a))
        assertEquals("drew one card on activation", 1, a.hand.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F2: 与える効果の場合分けの中の処理は、場合分けの番号で呼ぶ。与える効果の中の「効果を与える」は「外して」と言う
    // ---------------------------------------------------------------------------------------------------------------

    private val ownMonsters = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    private fun giver(given: EffectClause) = monsterDef("授ける兵", effect(one(GrantEffectAction(ownMonsters, given), mode = ActivationMode.CONTINUOUS)))

    @Test
    fun `a problem in a branch of a given effect names the branch and the step`() {
        val graveStat = ModifyStatAction(CardScope(zone = ZoneType.GRAVEYARD, count = 1), StatKind.ATK, 500)
        val def = giver(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)),
            branches = listOf(EffectBranch(), EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1), graveStat)))))
        val note = coded(def, IssueCode.OFF_FIELD_TARGET).single()
        assertTrue(note.inGrantedEffect)
        assertEquals(IssueTarget.Clause(0, EffectPart.STEP, 0), note.target)
        assertTrue(note.message, note.message.startsWith("与える効果の場合分けの2つ目の、2つ目の処理：「攻撃力・守備力を変化させる」"))
        // 本文の処理は、これまでどおり「与える効果のi番目の処理」。
        val main = giver(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1), graveStat)))
        assertTrue(coded(main, IssueCode.OFF_FIELD_TARGET).single().message.startsWith("与える効果の2つ目の処理："))
    }

    @Test
    fun `a grant inside a given effect is told to be removed, since moving it only leads to another warning`() = runBlocking {
        val inner = GrantEffectAction(CardScope(selfOnly = true), EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
        val inBranch = giver(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)), branches = listOf(EffectBranch(actions = listOf(inner)))))
        val note = coded(inBranch, IssueCode.GRANT_NOT_CONTINUOUS).single()
        assertTrue(note.inGrantedEffect)
        assertEquals("与える効果の場合分けの1つ目の、1つ目の処理：与える効果の中では「効果を与える」は使えません（何も与えません）。外してください。", note.message)

        // 以前の「「永続」の効果に移してください」に従うと、別の「働かない」注意になる（堂々巡り）。
        val madeContinuous = giver(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(ModifyStatAction(CardScope(selfOnly = true), StatKind.ATK, 100)),
            branches = listOf(EffectBranch(actions = listOf(inner)))))
        assertEquals(1, coded(madeContinuous, IssueCode.CONTINUOUS_BRANCH).size)
        val movedUp = giver(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(inner)))
        assertEquals(1, coded(movedUp, IssueCode.GRANT_INSIDE_GRANT).size)

        // 場合分けに「効果を与える」がある与える効果そのものは与えられる（エンジンが外すのは本文にあるときだけ）が、
        // その「効果を与える」は何も与えない。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        a.deck += List(3) { inst(monsterDef("山札$it")) }
        a.monsterZones[0] = inst(inBranch)
        val receiver = inst(monsterDef("受け取る兵"))
        a.monsterZones[1] = receiver
        assertEquals(1, engine.effectOf(receiver)?.clauses?.size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F3: 「このカードが原因のときだけ」の注意は、出来事を名詞で、遊ぶ人から見た言い方で言う
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `the this-card player event warning reads as plain Japanese for each event`() {
        fun selfOnly(event: GameEventType, def: (EffectText) -> CardDef) =
            coded(def(effect(one(DrawAction(PlayerRef.SELF, 1), conditions = listOf(EventCondition(event, selfOnly = true))))),
                IssueCode.SELF_PLAYER_EVENT).single().message
        assertEquals(
            "ドローは、カードが起こすものとして扱われないので、「このカードが原因のときだけ」のドローは決して起きません。" +
                "この【条件】は満たされないので、この効果は発動しません。「このカードが原因のときだけ」のチェックを外してください。",
            selfOnly(GameEventType.CARD_DRAWN) { monsterDef("x", it) }
        )
        assertEquals(
            "ライフの回復は、カードが起こすものとして扱われないので、「このカードが原因のときだけ」のライフの回復は決して起きません。" +
                "この【条件】は満たされないので、この効果は発動しません。「このカードが原因のときだけ」のチェックを外してください。",
            selfOnly(GameEventType.LIFE_RECOVERED) { monsterDef("x", it) }
        )
        assertEquals(
            "「このカードが原因のときだけ」のダメージは、このカードが戦闘で与えたダメージのことです。魔法カードは戦闘しないので、決して起きません。" +
                "この【条件】は満たされないので、この効果は発動しません。「このカードが原因のときだけ」のチェックを外してください。",
            selfOnly(GameEventType.DAMAGE_TAKEN) { spellDef("x", it) }
        )
        // 出来事の名前（「カードをドローした」などの動詞の形）を、名詞の場所に入れない。
        for (event in listOf(GameEventType.CARD_DRAWN, GameEventType.LIFE_RECOVERED)) {
            val message = selfOnly(event) { monsterDef("x", it) }
            assertFalse(message, message.contains(event.label))
        }
        assertFalse(selfOnly(GameEventType.DAMAGE_TAKEN) { spellDef("x", it, CardKind.TRAP) }.contains(GameEventType.DAMAGE_TAKEN.label))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // F5: 【場所】がフィールドでない効果で、このカード自身にだけ効く処理（攻撃力・耐性など）を数えるもの
    // ---------------------------------------------------------------------------------------------------------------

    private val self = CardScope(selfOnly = true)

    @Test
    fun `a monster's own stat change from the graveyard or the hand is warned and can never be activated`() = runBlocking {
        val cases = listOf(
            Triple(listOf(ActivationLocation.GRAVEYARD), ModifyStatAction(self, StatKind.ATK, 500) as Action, "「墓地」"),
            Triple(listOf(ActivationLocation.HAND), GrantProtectionAction(self), "「手札」"),
            Triple(listOf(ActivationLocation.HAND, ActivationLocation.BANISHED), PreventAttackAction(self), "「手札」・「除外ゾーン」"),
            Triple(listOf(ActivationLocation.GRAVEYARD), ChangePositionAction(self, Position.DEFENSE), "「墓地」")
        )
        for ((locations, step, where) in cases) {
            val def = monsterDef("墓地の亡霊", effect(one(step, DrawAction(PlayerRef.SELF, 1), locations = locations)))
            val note = coded(def, IssueCode.OFF_FIELD_TARGET).single()
            assertEquals(IssueTarget.Clause(0, EffectPart.STEP, 0), note.target)
            assertTrue(note.neverWorks)
            assertTrue(note.effectNeverRuns)
            assertTrue(note.message, note.message.contains("この効果の【場所】は${where}なので、発動するとき、このカード自身はフィールドにありません。この効果は発動できません。"))
            assertTrue(note.message, note.message.endsWith("【場所】に「フィールド」を選ぶか、対象を選び直してください。"))

            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.deck += List(2) { inst(monsterDef("山札$it")) }
            val card = inst(def)
            when (locations.first()) {
                ActivationLocation.HAND -> a.hand += card
                else -> a.graveyard += card
            }
            assertFalse("$step from $locations", engine.isActivatable(card, a))
            assertFalse(engine.activateCard(card, a))
        }
        // 魔法カードの耐性（場のカードにだけ効く）も同じ。
        val spell = spellDef("墓地の加護", effect(one(GrantProtectionAction(self), locations = listOf(ActivationLocation.GRAVEYARD))))
        assertTrue(coded(spell, IssueCode.OFF_FIELD_TARGET).single().effectNeverRuns)
        val (state, engine) = scriptedGame(Scripted())
        val card = inst(spell)
        state.players[0].graveyard += card
        assertFalse(engine.isActivatable(card, state.players[0]))
    }

    @Test
    fun `the same step works with the field in its location and is not warned`() = runBlocking {
        val def = monsterDef("場と墓地の亡霊", effect(one(ModifyStatAction(self, StatKind.ATK, 500),
            locations = listOf(ActivationLocation.GRAVEYARD, ActivationLocation.FIELD))))
        assertTrue(issues(def).none { it.code != null })
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]
        val card = inst(def)
        a.monsterZones[0] = card
        assertTrue(engine.activateCard(card, a))
        assertEquals(1500, engine.atkOf(card))
    }

    @Test
    fun `cases that can work are not warned - a step that may not be counted, a summon first, a leaving trigger`() = runBlocking {
        // 数えない処理（カウンター・「〜することができる」）: 先に自分を特殊召喚すれば、その処理は働く。
        val summonFirst = monsterDef("蘇る兵", effect(EffectClause(locations = listOf(ActivationLocation.HAND),
            actions = listOf(SpecialSummonAction(self), ModifyStatAction(self, StatKind.ATK, 500)), optionalSteps = listOf(1))))
        assertTrue(issues(summonFirst).none { it.code != null })
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val card = inst(summonFirst)
            a.hand += card
            assertTrue(engine.activateCard(card, a))
            assertEquals("summoned itself, then raised its own attack", 1500, engine.atkOf(card))
        }
        val counter = monsterDef("墓地の印", effect(one(AddCounterAction(self), DrawAction(PlayerRef.SELF, 1), locations = listOf(ActivationLocation.GRAVEYARD))))
        assertTrue(coded(counter, IssueCode.OFF_FIELD_TARGET).isEmpty())

        // 「このカードが破壊された場合」: 同じ出来事への別のカードの誘発が先にこのカードを場に戻すと、その攻撃力は上がる。
        // 【場所】に関わらず、自分が離れたことへの誘発には言わない（レビューの勧めた「離れた場合」の注意は、この盤面で誤りになる）。
        val avenger = monsterDef("仇討ちの兵", effect(one(ModifyStatAction(self, StatKind.ATK, 500), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)))))
        val fromHand = monsterDef("捨てられた兵", effect(one(ModifyStatAction(self, StatKind.ATK, 500), mode = ActivationMode.MANDATORY,
            locations = listOf(ActivationLocation.HAND, ActivationLocation.GRAVEYARD),
            conditions = listOf(EventCondition(GameEventType.SENT_TO_GRAVEYARD, selfOnly = true)))))
        assertTrue(issues(avenger).none { it.code != null })
        assertTrue(issues(fromHand).none { it.code != null })
        fun reviver(event: GameEventType) = monsterDef("蘇生の祭壇", effect(one(
            SpecialSummonAction(CardScope(triggerCard = TriggerCardRef.EVENT_CARD)), mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(event, who = PlayerRef.SELF, filters = listOf(KindFilter(CardKind.MONSTER)))))))
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.monsterZones[0] = inst(reviver(GameEventType.DESTROYED))
            val card = inst(avenger)
            a.monsterZones[1] = card
            engine.destroy(card)
            assertTrue(a.monsters.any { it === card })
            assertEquals("its own destroyed trigger raised its attack after the revival", 1500, engine.atkOf(card))
        }
        run {
            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            a.monsterZones[0] = inst(reviver(GameEventType.SENT_TO_GRAVEYARD))
            val card = inst(fromHand)
            a.hand += card
            val discard = inst(spellDef("手札断ち", effect(one(DiscardAction(PlayerRef.SELF, 1)))))
            a.hand += discard
            assertTrue(engine.activateCard(discard, a))
            assertTrue(a.monsters.any { it === card })
            assertEquals("discarded, revived, then its own trigger raised its attack", 1500, engine.atkOf(card))
        }
    }
}
