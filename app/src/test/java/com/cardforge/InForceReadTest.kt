package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定 D2：働いている・盤面に出ているもの（永続効果の範囲・【条件】・量、盤面の攻撃力、掛かっている制限・許可、処理の外で
 * 読む【条件】）は、その効果を操る人が知っているカードの中身だけを読む。知らないカードは中身を読むフィルタに当てはまらず、
 * レベルは0、名前は分からない。「直前に扱ったカード」は、どちらかに見えていなければ名前もレベルも分からない。
 * 効果の処理は本物を読む。それまでは、盤面の攻撃力・攻撃の見通し・召喚のボタン・光り方から、相手の手札・デッキの中身や、
 * 相手の手札・デッキへ動いたカードの名前・レベルが分かった（レビュー b6 第9回の F9-3 b・c、F9-4）。
 */
class InForceReadTest {
    private fun mon(name: String, level: Int = 4) = testCard(name, CardKind.MONSTER, level = level)
    private fun spl(name: String) = testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 1))))))

    // ---- F9-3 b：盤面の攻撃力 --------------------------------------------------------------------------------

    private fun countBoost(who: PlayerRef) = testCard("読心の加護", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
        actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK,
            deltaValue = CountValue(CardScope(who = who, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = 500)))))))

    /** A の表の「自分のモンスターの攻撃力は、[who] の手札のモンスターの数×500アップ」。 */
    private fun boardAtk(oppHand: List<CardInstance>, ownHand: List<CardInstance> = emptyList(), who: PlayerRef = PlayerRef.OPPONENT): Pair<Int, String> {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        oppHand.forEach { it.ownerIndex = 1; b.hand += it }
        ownHand.forEach { it.ownerIndex = 0; a.hand += it }
        a.spellTrapZones[0] = countBoost(who).also { it.ownerIndex = 0 }
        val attacker = mon("兵").also { it.ownerIndex = 0; a.monsterZones[0] = it }
        return engine.atkOf(attacker) to engine.previewAttack(attacker, null, viewer = 0).text
    }

    @Test
    fun `the ATK on the board does not count the opponent's hidden hand by content`() {
        assertEquals(boardAtk(listOf(mon("M1"), spl("S1"))), boardAtk(listOf(spl("S0"), spl("S1"))))
        assertEquals("base 1200, nothing counted", 1200, boardAtk(listOf(mon("M1"), mon("M2"))).first)
    }

    @Test
    fun `the controller's own hand and a shown card are read`() {
        // 自分の手札は知っている：数える。
        assertEquals(2200, boardAtk(emptyList(), ownHand = listOf(mon("M1"), mon("M2")), who = PlayerRef.SELF).first)
        // 見せてある相手の手札のカードは知っている：数える。
        assertEquals(1700, boardAtk(listOf(mon("見せた兵").also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }, mon("M2"))).first)
    }

    // ---- F9-3 c：永続効果の【条件】 -----------------------------------------------------------------------------

    private fun canSummonWith(oppDeckHasSpell: Boolean): Boolean {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(4) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        if (oppDeckHasSpell) b.deck += spl("B山の魔法").also { it.ownerIndex = 1 }
        a.spellTrapZones[0] = testCard("枯渇の誓い", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            conditions = listOf(CardExistsCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL))), negate = true)),
            actions = listOf(RestrictAction(PlayerRef.SELF, RestrictionKind.NORMAL_SUMMON)))))).also { it.ownerIndex = 0 }
        val m = mon("兵").also { it.ownerIndex = 0; a.hand += it }
        return engine.canNormalSummon(m, a)
    }

    @Test
    fun `a continuous condition does not read the opponent's hidden deck`() {
        assertEquals(canSummonWith(oppDeckHasSpell = true), canSummonWith(oppDeckHasSpell = false))
        assertFalse("no spell is known in B's deck: the restriction is in force", canSummonWith(oppDeckHasSpell = true))
    }

    @Test
    fun `a resolution keeps reading the real cards`() = runBlocking {
        // 「相手の手札のモンスターの数だけ回復する」を処理する：本物を数える（効果のしたことは公開される結果）。
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        b.hand += mon("M1").also { it.ownerIndex = 1 }
        b.hand += mon("M2").also { it.ownerIndex = 1 }
        b.hand += spl("S1").also { it.ownerIndex = 1 }
        val heal = testSpell("数えて回復", RecoverAction(PlayerRef.SELF, amountValue = CountValue(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND,
            filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.ALL), multiplier = 100))).also { it.ownerIndex = 0; a.hand += it }
        val before = a.life
        engine.activateCard(heal, a)
        assertEquals(before + 200, a.life)
    }

    // ---- F9-4：見えない「直前に扱ったカード」 ---------------------------------------------------------------------

    /** A が B の手札 [xName] を B のデッキに戻した（直前に扱ったカードは A に見えない）。A は「竜」をこのターン特殊召喚している。 */
    private fun activatable(xName: String, viaCondition: Boolean): Pair<Boolean, String?> = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += mon(xName).also { it.ownerIndex = 1 }
        b.hand += mon("B手札2").also { it.ownerIndex = 1 }
        val dragon = mon("竜").also { it.ownerIndex = 0; a.monsterZones[0] = it }
        state.eventsThisTurn += GameEvent(GameEventType.SPECIAL_SUMMONED, 0, dragon, cause = EventCause.EFFECT, causePlayer = 0)
        val back = testSpell("戻し", ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 2, selection = SelectionMode.ALL))).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(back, a)
        val clause = if (viaCondition) EffectClause(
            conditions = listOf(EventCondition(GameEventType.SPECIAL_SUMMONED, who = PlayerRef.SELF, filters = listOf(AffectedNameFilter()), window = EventWindow.THIS_TURN)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
        else EffectClause(
            playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, listOf(AffectedNameFilter()), except = false)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100)))
        val c = testCard("同名の儀", CardKind.SPELL, EffectText(clauses = listOf(clause))).also { it.ownerIndex = 0; a.hand += it }
        engine.isActivatable(c, a) to engine.whyCannotActivate(c, a)
    }

    @Test
    fun `a play lock on the same name does not read the name of B's hidden card`() {
        assertEquals(activatable("別の名", viaCondition = false), activatable("竜", viaCondition = false))
        assertEquals(true to null, activatable("竜", viaCondition = false))
    }

    @Test
    fun `a this-turn condition on the same name does not read the name of B's hidden card`() {
        assertEquals(activatable("別の名", viaCondition = true), activatable("竜", viaCondition = true))
    }

    /** B の表の「相手は直前に扱ったカードと同名のモンスターを通常召喚できない」。直前に扱ったカードは [hidden] なら B の見えないカード。 */
    private fun canSummon(xName: String, hidden: Boolean = true): Boolean = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += mon(xName).also { it.ownerIndex = 1 }
        b.spellTrapZones[0] = testCard("同名封じ", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.NORMAL_SUMMON, listOf(AffectedNameFilter()))))))).also { it.ownerIndex = 1 }
        val to = if (hidden) ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        else ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        val back = testSpell("戻し", to).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(back, a)
        val dragon = mon("竜").also { it.ownerIndex = 0; a.hand += it }
        engine.canNormalSummon(dragon, a)
    }

    @Test
    fun `the summon button does not read the name of B's hidden card`() {
        assertEquals(canSummon("別の名"), canSummon("竜"))
        assertTrue(canSummon("竜"))
        // 墓地へ送った（見えている）カードなら、名前を読む：同名は召喚できない。
        assertFalse(canSummon("竜", hidden = false))
        assertTrue(canSummon("別の名", hidden = false))
    }

    /** B の表の「相手フィールドの、直前に扱ったカードと同名のモンスターの攻撃力は1000ダウン」。 */
    private fun shownAtk(xName: String, hidden: Boolean = true, filters: List<CardFilter> = listOf(AffectedNameFilter())): Int = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += mon(xName).also { it.ownerIndex = 1 }
        b.spellTrapZones[0] = testCard("同名弱化", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = filters, selection = SelectionMode.ALL), StatKind.ATK, delta = -1000)))))).also { it.ownerIndex = 1 }
        val dragon = testCard("竜", CardKind.MONSTER, atk = 1200).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        val to = if (hidden) ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        else ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        val back = testSpell("戻し", to).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(back, a)
        engine.atkOf(dragon)
    }

    @Test
    fun `the ATK shown on the board does not read the name of B's hidden card`() {
        assertEquals(shownAtk("別の名"), shownAtk("竜"))
        assertEquals(1200, shownAtk("竜"))
        assertEquals("a card seen on its way to the graveyard is read by name", 200, shownAtk("竜", hidden = false))
    }

    @Test
    fun `「同名ではない」 holds for nothing for B's hidden card, in both spellings (R10-4)`() {
        // 「ではない」で囲んだ形（NotFilter）も、exclude の形と同じ：見えない名前とは、同名とも同名ではないとも言えない。
        for (filters in listOf(listOf<CardFilter>(NotFilter(AffectedNameFilter())), listOf<CardFilter>(AffectedNameFilter(exclude = true)))) {
            assertEquals("$filters", 1200, shownAtk("竜", filters = filters))
            assertEquals("$filters", 1200, shownAtk("別の名", filters = filters))
            assertEquals("$filters: seen and of the same name", 1200, shownAtk("竜", hidden = false, filters = filters))
            assertEquals("$filters: seen and of another name", 200, shownAtk("別の名", hidden = false, filters = filters))
        }
    }

    /** A の表の「自分のモンスターの攻撃力は、直前に扱ったカードのレベル×100アップ」。 */
    private fun boostedAtk(level: Int, hidden: Boolean = true): Int = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        b.hand += testCard("丙", CardKind.MONSTER, level = level).also { it.ownerIndex = 1 }
        a.spellTrapZones[1] = testCard("記憶の加護", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK,
                deltaValue = LevelValue(LevelSource.LAST_HANDLED, multiplier = 100))))))).also { it.ownerIndex = 0 }
        val dragon = testCard("竜", CardKind.MONSTER, atk = 1000).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        val to = if (hidden) ToDeckAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        else ToGraveAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, count = 1, selection = SelectionMode.ALL))
        val back = testSpell("戻し", to).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(back, a)
        engine.atkOf(dragon)
    }

    @Test
    fun `the ATK shown on the board does not read the level of B's hidden card`() {
        assertEquals(boostedAtk(3), boostedAtk(8))
        assertEquals("a hidden card's level reads as 0", 1000, boostedAtk(8))
        assertEquals("a card seen on its way to the graveyard is read", 1800, boostedAtk(8, hidden = false))
    }

    /**
     * レビュー b7 第10回の R10-3：A の表の「自分のモンスターの攻撃力は、直前に扱ったカードのうち [filters] に当てはまる
     * ものの数×500アップ」。A が自分のデッキから [searched] を手札に加える（B には見えない）か、[toGrave] なら墓地へ送る
     * （両方に見える）。名前・レベルと同じく、中身を読むフィルタも、どちらかに見えない「直前に扱ったカード」を読まない。
     */
    private fun handledKindAtk(searched: CardInstance, filters: List<CardFilter>, toGrave: Boolean = false): Int = runBlocking {
        val (state, engine) = scriptedGame(Scripted())
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        a.deck += searched.also { it.ownerIndex = 0 }
        repeat(3) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        val handled = CardScope(who = PlayerRef.BOTH, triggerCard = TriggerCardRef.LAST_HANDLED, filters = filters, selection = SelectionMode.ALL)
        a.spellTrapZones[1] = testCard("記憶の加護・種類", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS,
            actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL), StatKind.ATK,
                deltaValue = CountValue(handled, multiplier = 500))))))).also { it.ownerIndex = 0 }
        val dragon = testCard("竜", CardKind.MONSTER, atk = 1000).also { it.ownerIndex = 0; a.monsterZones[0] = it }
        val pick = CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter(searched.card.name)), count = 1)
        val search = testSpell("探索", if (toGrave) ToGraveAction(pick) else ToHandAction(pick)).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(search, a)
        check(!toGrave || searched in a.graveyard) { "not in the graveyard" }
        check(toGrave || (searched in a.hand && !state.mayKnow(searched, 1))) { "B must not know the searched card" }
        engine.atkOf(dragon)
    }

    @Test
    fun `the ATK shown on the board does not read the kind of a card A searched (R10-3)`() {
        val monsters = listOf<CardFilter>(KindFilter(CardKind.MONSTER))
        assertEquals(handledKindAtk(spl("探した魔法"), monsters), handledKindAtk(mon("探した兵"), monsters))
        assertEquals("a hidden reference fits no content filter", 1000, handledKindAtk(mon("探した兵"), monsters))
        val notSpell = listOf<CardFilter>(NotFilter(KindFilter(CardKind.SPELL)))
        assertEquals("「ではない」 does not hold for it either", 1000, handledKindAtk(mon("探した兵"), notSpell))
        assertEquals(1000, handledKindAtk(spl("探した魔法"), notSpell))
        assertEquals("the number of handled cards is public", 1500, handledKindAtk(spl("探した魔法"), emptyList()))
        assertEquals("a card seen on its way to the graveyard is read", 1500, handledKindAtk(mon("送った兵"), monsters, toGrave = true))
        assertEquals(1000, handledKindAtk(spl("送った魔法"), monsters, toGrave = true))
    }
}
