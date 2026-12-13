package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 決定 D3（2人で1台）の「厳しい窓」（[DuelController.hotseatStrictWindows]）：相手が選べたかもしれないところでは、
 * 持っているカードに関わらず端末を渡すので、覆い（[DuelController.waitingFor]）の出方から相手の隠れた中身は分からない。
 * - レビュー b6 第9回の F9-1：手札も伏せたカードも無い B の表の「（相手ターンにも）デッキから魔法1枚を手札に加える」は、
 *   B のデッキに魔法があるときだけ応答できる。覆いがそのときだけ出ると、A に B のデッキの中身が分かった。
 * - 手札の「〜できる」誘発（15.16 の残り）：A の操作の途中で B の手札のカードが誘発すると、そのときだけ覆いが出た。
 * 厳しい窓でなければ（既定）、覆いは本当に選べるときだけ出る（D3 で受け入れた性質：ここでも確かめる）。
 */
class StrictWindowTest {
    /** 操作が終わるまで進め、覆いが出た順（渡す相手）を返す。問い合わせには控えめに答える（選ばない・いいえ・1つ目）。 */
    private suspend fun coversUntilIdle(c: DuelController): List<Int> {
        val covers = ArrayList<Int>()
        yield()
        var guard = 0
        while ((c.busy || c.waitingFor != null) && guard++ < 200_000) {
            val w = c.waitingFor
            if (w != null) {
                covers += w
                c.confirmHandover()
            }
            when (val p = c.shownPrompt) {
                is DuelPrompt.CardSelection -> c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p)
                is DuelPrompt.Confirm -> c.resolveConfirm(false, p)
                is DuelPrompt.Options -> c.resolveOption(0, p)
                null -> Unit
            }
            yield()
        }
        return covers
    }

    private fun DuelController.finish(scope: kotlinx.coroutines.CoroutineScope) {
        detach(scope)
        close()
        scope.coroutineContext[Job]?.children?.forEach { it.cancel() }
    }

    /** 「（相手ターンにも）デッキから魔法1枚を手札に加える」B の表のモンスター。 */
    private fun searcher() = testCard(
        "探索兵", CardKind.MONSTER,
        EffectText(clauses = listOf(EffectClause(
            quick = true,
            actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)), count = 1)))
        )))
    )

    private fun deckCard(spell: Boolean) =
        if (spell) testCard("山札の魔法", CardKind.SPELL, EffectText(clauses = listOf(EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))))))
        else testCard("山札のモンスター", CardKind.MONSTER)

    /** A が通常召喚したとき、覆いが出た順。B は手札も伏せたカードも無く、表に [searcher]。 */
    private fun coversAfterSummon(deckHasSpell: Boolean, strict: Boolean): List<Int> = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true; it.hotseatStrictWindows = strict }
        c.attach(this)
        val a = c.state.players[0]
        val b = c.state.players[1]
        b.hand.clear()
        b.deck.clear()
        repeat(5) { b.deck += deckCard(spell = deckHasSpell && it == 0).also { x -> x.ownerIndex = 1 } }
        b.monsterZones[0] = searcher().also { it.ownerIndex = 1 }
        val recruit = testCard("新兵", CardKind.MONSTER).also { it.ownerIndex = 0 }
        a.hand += recruit
        c.confirmHandover()
        c.act { normalSummon(recruit, a, asSet = false) }
        val covers = coversUntilIdle(c)
        c.finish(this)
        covers
    }

    @Test
    fun `strict windows - the cover does not tell what B's deck holds (F9-1)`() {
        val withSpell = coversAfterSummon(deckHasSpell = true, strict = true)
        val without = coversAfterSummon(deckHasSpell = false, strict = true)
        assertEquals(listOf(1, 0), withSpell)
        assertEquals("the cover must not depend on B's deck content", withSpell, without)
    }

    @Test
    fun `without strict windows the cover comes up only when B really can respond (accepted by D3)`() {
        assertEquals(listOf(1, 0), coversAfterSummon(deckHasSpell = true, strict = false))
        assertEquals(emptyList<Int>(), coversAfterSummon(deckHasSpell = false, strict = false))
    }

    /** B の手札の「相手がドローした場合、100回復できる」（手札で誘発する【任意】の効果）。 */
    private fun handTrigger() = testCard(
        "手札の見張り", CardKind.MONSTER,
        EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.OPTIONAL,
            locations = listOf(ActivationLocation.HAND),
            conditions = listOf(EventCondition(GameEventType.CARD_DRAWN, who = PlayerRef.OPPONENT)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100))
        )))
    )

    /**
     * A の魔法「自分の手札1枚を選んで墓地へ送り、1枚ドロー」：A が途中で選ぶので、B の誘発はそれより後に聞かれる。
     * B の手札は [trigger] なら [handTrigger]、でなければ同じ枚数の効果の無いモンスター。
     */
    private fun coversAfterSpell(trigger: Boolean, strict: Boolean): List<Int> = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true; it.hotseatStrictWindows = strict }
        c.attach(this)
        val a = c.state.players[0]
        val b = c.state.players[1]
        b.hand.clear()
        b.hand += (if (trigger) handTrigger() else testCard("手札の兵", CardKind.MONSTER)).also { it.ownerIndex = 1 }
        repeat(2) { a.hand += testCard("Aの手札$it", CardKind.MONSTER).also { x -> x.ownerIndex = 0 } }
        val spell = testSpell(
            "入れ替え",
            ToGraveAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1, excludeSelf = true)),
            DrawAction(PlayerRef.SELF, 1)
        ).also { it.ownerIndex = 0; a.hand += it }
        c.confirmHandover()
        c.act { activateCard(spell, a) }
        val covers = coversUntilIdle(c)
        c.finish(this)
        covers
    }

    @Test
    fun `strict windows - the cover does not tell that B holds an optional hand trigger`() {
        val withTrigger = coversAfterSpell(trigger = true, strict = true)
        val without = coversAfterSpell(trigger = false, strict = true)
        assertTrue("B gets the phone at least once: $without", 1 in without)
        assertEquals("the cover must not depend on B's hand", withTrigger, without)
    }

    @Test
    fun `without strict windows a hand trigger shows a cover (accepted by D3)`() {
        assertNotEquals(coversAfterSpell(trigger = true, strict = false), coversAfterSpell(trigger = false, strict = false))
    }

    /**
     * レビュー b7 第10回の R10-1：A の「このカードが召喚・特殊召喚された場合：100回復することができる」（強制の誘発、回復は
     * 任意の手順）。その発動の窓（出来事・応答）で B は聞かれ、その後で A が「回復するか」を聞かれる。B の手札の「相手が
     * 召喚・特殊召喚した場合（手札から）100回復できる」はさらにその後に聞かれる。B の手札は [trigger] ならそのカード、
     * でなければ効果の無いモンスター。
     */
    private fun coversAfterTriggeringSummon(trigger: Boolean, strict: Boolean): List<Int> = runBlocking {
        val c = testController(versusAi = false).also { it.handoverEnabled = true; it.hotseatStrictWindows = strict }
        c.attach(this)
        val a = c.state.players[0]
        val b = c.state.players[1]
        b.hand.clear()
        b.hand += (
            if (trigger) testCard("手札の見張り", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
                mode = ActivationMode.OPTIONAL,
                locations = listOf(ActivationLocation.HAND),
                conditions = listOf(EventCondition(GameEventType.SUMMONED, who = PlayerRef.OPPONENT)),
                actions = listOf(RecoverAction(PlayerRef.SELF, 100))
            ))))
            else testCard("手札の兵", CardKind.MONSTER)
            ).also { it.ownerIndex = 1 }
        val herald = testCard("号令兵", CardKind.MONSTER, EffectText(clauses = listOf(EffectClause(
            mode = ActivationMode.MANDATORY,
            conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
            actions = listOf(RecoverAction(PlayerRef.SELF, 100)),
            optionalSteps = listOf(0)
        )))).also { it.ownerIndex = 0 }
        a.hand += herald
        c.confirmHandover()
        c.act { normalSummon(herald, a, asSet = false) }
        val covers = coversUntilIdle(c)
        c.finish(this)
        covers
    }

    @Test
    fun `strict windows - a hand trigger asked after the turn player's later prompt does not show (R10-1)`() {
        val withTrigger = coversAfterTriggeringSummon(trigger = true, strict = true)
        val without = coversAfterTriggeringSummon(trigger = false, strict = true)
        assertTrue("B gets the phone at least once: $without", 1 in without)
        assertEquals("the cover must not depend on B's hand", withTrigger, without)
    }
}
