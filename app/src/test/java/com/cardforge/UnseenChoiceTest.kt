package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定 D1：選ぶ人が中身を知らない領域（相手の手札・デッキ）から、中身を読むフィルタの付いた手順で選ぶときは、その領域の
 * カードを全部、中身を伏せて出す（フィルタの無い同じ手順と同じ）。フィルタは選んだカードを処理するときに本物で見て、
 * 当てはまらないカードには何もしない（そこに残る）。ログは当てはまらなかったことを、カードの名前を出さずに書く。
 * ランダム・「全て」は、これまでどおり本物を読む（効果のしたことは公開される結果）。
 * それまでは、選ぶ一覧に当てはまる見えないカードだけが並び、一覧の枚数で相手の手札の中身が分かった（レビュー b6 第9回の
 * F9-3 a）。
 */
class UnseenChoiceTest {
    private fun mon(name: String) = testCard(name, CardKind.MONSTER)
    private fun spl(name: String) = testCard(name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 1))))))

    private class Run(val asked: List<Scripted.Asked>, val bHand: List<String>, val bBanished: List<String>, val log: List<String>)

    /** A の「相手の手札の[selection]でモンスター1体を除外する」を B の手札 [oppHand] に。[pick] は A が選ぶカードの名前。 */
    private fun run(oppHand: List<CardInstance>, pick: String? = null, selection: SelectionMode = SelectionMode.CHOOSE, count: Int = 1): Run = runBlocking {
        val s = Scripted()
        if (pick != null) s.cards = { asked -> asked.candidates.filter { it.card.name == pick }.take(1) }
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        oppHand.forEach { it.ownerIndex = 1; b.hand += it }
        val card = testSpell("手札狩り", BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = count, selection = selection)))
            .also { it.ownerIndex = 0; a.hand += it }
        assertTrue("offered whatever the hand holds (K-1)", engine.isActivatable(card, a))
        val logStart = state.log.size
        engine.activateCard(card, a)
        Run(s.asked.filter { it.playerIndex == 0 }, b.hand.map { it.card.name }, b.banished.map { it.card.name }, state.log.drop(logStart))
    }

    @Test
    fun `the choice at resolution offers every hidden hand card, whatever matches (F9-3 a)`() {
        val two = run(listOf(mon("M1"), mon("M2"), spl("S1")))
        val one = run(listOf(mon("M1"), spl("S1"), spl("S2")))
        val none = run(listOf(spl("S0"), spl("S1"), spl("S2")))
        assertEquals(listOf(3), two.asked.map { it.candidates.size })
        assertEquals(two.asked.map { it.candidates.size }, one.asked.map { it.candidates.size })
        assertEquals(one.asked.map { it.candidates.size }, none.asked.map { it.candidates.size })
        assertTrue("the offered cards are marked hidden from A", two.asked.single().let { a -> a.candidates.all { a.info.hides(it) } })
    }

    @Test
    fun `a picked card that fits is handled`() {
        val r = run(listOf(mon("M1"), spl("S1")), pick = "M1")
        assertEquals(listOf("M1"), r.bBanished)
        assertEquals(listOf("S1"), r.bHand)
    }

    @Test
    fun `a picked card that does not fit stays where it is, and the log does not name it`() {
        val r = run(listOf(mon("M1"), spl("秘密の呪文")), pick = "秘密の呪文")
        assertEquals(emptyList<String>(), r.bBanished)
        assertEquals(listOf("M1", "秘密の呪文"), r.bHand)
        assertTrue("the log says it did not fit: ${r.log}", r.log.any { it.contains("条件に合わなかった") })
        assertFalse("the log does not name it: ${r.log}", r.log.any { it.contains("秘密の呪文") })
    }

    @Test
    fun `random picks and all keep reading the real cards`() {
        val all = run(listOf(mon("M1"), spl("S1"), mon("M2")), selection = SelectionMode.ALL)
        assertEquals(listOf("M1", "M2"), all.bBanished.sorted())
        assertEquals(listOf("S1"), all.bHand)
        assertTrue("no prompt for all", all.asked.isEmpty())
        val random = run(listOf(spl("S0"), spl("S1"), mon("M2")), selection = SelectionMode.RANDOM)
        assertEquals(listOf("M2"), random.bBanished)
    }

    @Test
    fun `a card the chooser may know keeps the filter`() {
        // B の手札の魔法は見せてある（A は中身を知っている）：フィルタに当てはまらないので出さない。見えないカードは出す。
        val shown = spl("見せた魔法").also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
        val r = run(listOf(shown, spl("S1"), mon("M1")))
        assertEquals(listOf(2), r.asked.map { it.candidates.size })
        assertFalse(r.asked.single().candidates.any { it === shown })
    }

    @Test
    fun `special summon from the opponent's hand offers every hidden card and summons only a monster`() = runBlocking {
        val s = Scripted()
        s.cards = { asked -> asked.candidates.filter { it.card.name == "Bの魔法" }.take(1) }
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        b.hand += spl("Bの魔法").also { it.ownerIndex = 1 }
        b.hand += mon("Bのモンスター").also { it.ownerIndex = 1 }
        val card = testSpell("押しつけ召喚",
            SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1), controller = PlayerRef.OPPONENT)
        ).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(card, a)
        assertEquals(listOf(2), s.asked.filter { it.playerIndex == 0 }.map { it.candidates.size })
        assertTrue("the spell stays in B's hand", b.hand.any { it.card.name == "Bの魔法" })
        assertTrue("nothing summoned", b.monsterZones.all { it == null })
    }

    /** A の [action] を、B の手札 [bHand]・A の手札の [ownHand] で処理し、A への最初のカードの問い合わせの候補の名前。 */
    private fun offered(action: Action, bHand: List<CardInstance>, ownHand: List<CardInstance> = emptyList(), setUp: (GameState) -> Unit = {}): List<String>? = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]; val b = state.players[1]
        repeat(5) { a.deck += mon("A山$it").also { c -> c.ownerIndex = 0 } }
        repeat(5) { b.deck += mon("B山$it").also { c -> c.ownerIndex = 1 } }
        bHand.forEach { it.ownerIndex = 1; b.hand += it }
        ownHand.forEach { it.ownerIndex = 0; a.hand += it }
        setUp(state)
        // 後に回復を置く：選ぶ手順が何もしなくても、発動は断られない（「〜まで」の手順で、処理するときの候補を見る）。
        val card = testSpell("呼び出し", action, RecoverAction(PlayerRef.SELF, 100)).also { it.ownerIndex = 0; a.hand += it }
        assertTrue("activated", engine.activateCard(card, a))
        s.asked.firstOrNull { it.playerIndex == 0 && it.candidates.isNotEmpty() }?.candidates?.map { it.card.name }
    }

    @Test
    fun `hidden cards the step can never use for a public reason are not offered (R10-5)`() {
        // 「自分か相手の手札のカード1枚を発動する」：発動できるのは自分のカードだけ。B の手札は、魔法でもモンスターでも出さない。
        val activate = ActivateCardAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.HAND, count = 1))
        val own = { listOf(testSpell("A回復", RecoverAction(PlayerRef.SELF, 100))) }
        assertEquals(listOf("A回復"), offered(activate, List(3) { testSpell("B魔$it", RecoverAction(PlayerRef.SELF, 100)) }, own()))
        assertEquals(listOf("A回復"), offered(activate, List(3) { mon("B兵$it") }, own()))
        // 「自分か相手の手札・フィールドのカード1枚の攻撃力を500アップ」：攻撃力を変えられるのはモンスターゾーンのカードだけ。
        val boost = ModifyStatAction(CardScope(who = PlayerRef.BOTH, zones = listOf(ZoneType.HAND, ZoneType.MONSTER_ZONE), count = 1), StatKind.ATK, delta = 500)
        val field: (GameState) -> Unit = { st -> st.players[0].monsterZones[0] = mon("A場").also { it.ownerIndex = 0 } }
        assertEquals(listOf("A場"), offered(boost, listOf(mon("B兵"), spl("B魔")), setUp = field))
    }

    @Test
    fun `a public restriction on every special summon is read, a content restriction is not (R10-5)`() {
        val summon = SpecialSummonAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1, upTo = true), controller = PlayerRef.OPPONENT)
        val hands = listOf(listOf(mon("B兵"), spl("B魔")), listOf(spl("B魔1"), spl("B魔2")))
        // B に掛かっている「特殊召喚できない」（フィルタ無し）：どのカードも出せないので、何も聞かない。
        val none: (GameState) -> Unit = { st -> st.players[1].restrictions.add(PlayRestriction(RestrictionKind.SPECIAL_SUMMON, emptyList(), false, st.turn)) }
        for (hand in hands) assertEquals(null, offered(summon, hand, setUp = none))
        // 「レベル5以上は特殊召喚できない」（中身を読む）：見えないカードは全部出す（手札によらない）。
        val high: (GameState) -> Unit = { st -> st.players[1].restrictions.add(PlayRestriction(RestrictionKind.SPECIAL_SUMMON, listOf(LevelFilter(Cmp.GE, 5)), false, st.turn)) }
        assertEquals(listOf(2, 2), hands.map { offered(summon, it.map { c -> testCard(c.card.name, c.card.kind, c.card.effect) }, setUp = high)?.size })
        // 「闇属性以外は特殊召喚できない」（中身を読む「〜を除く」）：見えないカードが除かれるかは分からない。手札によらず同じ。
        val attr = com.cardforge.data.DefaultData.seed().master.attributes.first().id
        val except: (GameState) -> Unit = { st -> st.players[1].restrictions.add(PlayRestriction(RestrictionKind.SPECIAL_SUMMON, listOf(AttributeFilter(attr)), true, st.turn)) }
        val dark = testCard("闇の兵", CardKind.MONSTER).let { CardInstance(newId(), it.card.copy(attributeId = attr)) }
        assertEquals(offered(summon, listOf(dark, spl("B魔")), setUp = except), offered(summon, listOf(mon("B兵"), spl("B魔")), setUp = except))
    }
}
