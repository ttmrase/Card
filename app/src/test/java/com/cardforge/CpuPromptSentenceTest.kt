package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU が問い合わせを何のためのものと読むか（レビュー b7 の CPU 3回目：エンジンが添えるようになった PromptInfo.source /
 * PromptInfo.action を先に読み、問い合わせの文は手順が無いときだけ読む）。
 *
 * 前半は、手順で読むこと：文が CPU の知らないものでも、手順から同じ向きに読む（文で読んでいたころは、知らない文は「どちらとも
 * 言えない」になり、自分のカードの弱いものを選んでいた）。後半は、CPU がまだ文に頼っている問い合わせ（儀式召喚の2つ、
 * 手札を捨てる、「〜できる」の誘発、「発動する内容を選択」の選択肢）を、本物のエンジンに出させて、CPU の読み方と食い違わない
 * ことを確かめる。エンジンの文が変われば、ここが落ちる。
 */
class CpuPromptSentenceTest {
    private fun mon(name: String, atk: Int = 1200, owner: Int = 0) =
        testCard(name, CardKind.MONSTER, atk = atk).also { it.ownerIndex = owner }

    // -----------------------------------------------------------------------------------------------------------------
    // 手順（PromptInfo.action）で読む
    // -----------------------------------------------------------------------------------------------------------------

    /** 本物のエンジンの、効果の対象の問い合わせには手順が付いていて、CPU は文を見なくても同じ向きに読む。 */
    @Test
    fun `target prompts carry the step and the cpu reads the same aim without the sentence`() = runBlocking {
        val cases = listOf(
            DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)) to CpuEffectSense.Aim.HARM,
            BanishAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)) to CpuEffectSense.Aim.HARM,
            ToHandAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1)) to CpuEffectSense.Aim.HARM,
            ModifyStatAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, -500) to CpuEffectSense.Aim.HARM,
            ModifyStatAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 500) to CpuEffectSense.Aim.HELP,
            ChangePositionAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, count = 1), Position.DEFENSE) to CpuEffectSense.Aim.HARM
        )
        for ((action, aim) in cases) {
            val s = Scripted()
            val (state, engine) = scriptedGame(s)
            val a = state.players[0]
            val b = state.players[1]
            b.monsterZones[0] = mon("B兵1", owner = 1).also { it.position = Position.ATTACK }
            b.monsterZones[1] = mon("B兵2", owner = 1).also { it.position = Position.ATTACK }
            val card = testSpell("札", action).also { it.ownerIndex = 0; a.hand += it }
            // 問い合わせの時点の盤面で読む（選んだカードは、答えたあとに動く）。
            var read: Pair<CpuEffectSense.Aim, CpuEffectSense.Aim>? = null
            s.cards = { q ->
                if (q.playerIndex == 0 && q.candidates.size == 2) {
                    val target = q.candidates.first()
                    read = CpuEffectSense.aimOf(q.prompt, card, target, state, q.info.action) to
                        CpuEffectSense.aimOf("？", null, target, state, q.info.action)
                }
                null
            }
            engine.activateCard(card, a)
            val asked = s.asked.single { it.playerIndex == 0 && it.candidates.size == 2 }
            assertSame("${action::class.simpleName}: the step is passed", action, asked.info.action)
            assertSame(card, asked.info.source)
            assertEquals("${action::class.simpleName} '${asked.prompt}'", aim, read?.first)
            assertEquals("${action::class.simpleName} without the sentence", aim, read?.second)
        }
    }

    /**
     * 文を知らなくても、手順が「特殊召喚」なら、自分の墓地のいちばん強いモンスターを出す（文で読んでいたころは、知らない文は
     * 「どちらとも言えない」になり、自分のカードの弱いものを選んでいた）。
     */
    @Test
    fun `the cpu answers by the step when it does not know the sentence`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")))
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.MAIN1
        val cpu = state.players[1]
        val weak = mon("弱い", 500, owner = 1).also { cpu.graveyard += it }
        val strong = mon("強い", 2500, owner = 1).also { cpu.graveyard += it }
        val action = SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, count = 1))
        val source = testSpell("蘇り", action).also { it.ownerIndex = 1 }
        val picked = AiInteraction(state, 1).chooseCards(1, "（まだ知らない文）", listOf(weak, strong), 1, 1, PromptInfo(source = source, action = action))
        assertEquals(listOf(strong), picked)
    }

    /**
     * 同じカードに向きの違う増減が2つあっても（自分を +1000、相手を −1000）、いま処理している手順の向きで読む。カードの文全体で
     * 読んでいたころは「どちらとも言えない」になり、+1000 を相手のいちばん強いモンスターに付けていた。
     */
    @Test
    fun `a stat change is read by the step being resolved, not by every change on the card`() = runBlocking {
        val state = GameState(listOf(PlayerState(0, "あなた"), PlayerState(1, "CPU")))
        state.turnPlayerIndex = 1; state.turn = 4; state.phase = Phase.MAIN1
        val you = state.players[0]
        val cpu = state.players[1]
        val mine = mon("自分の兵", 1500, owner = 1).also { cpu.monsterZones[0] = it; it.position = Position.ATTACK }
        val theirs = mon("相手の兵", 2000, owner = 0).also { you.monsterZones[0] = it; it.position = Position.ATTACK }
        val up = ModifyStatAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, 1000)
        val down = ModifyStatAction(CardScope(who = PlayerRef.BOTH, zone = ZoneType.MONSTER_ZONE, count = 1), StatKind.ATK, -1000)
        val source = testSpell("揺らぎ", up, down).also { it.ownerIndex = 1 }
        val ai = AiInteraction(state, 1)
        assertEquals(listOf(mine), ai.chooseCards(1, "効果の対象を選択", listOf(theirs, mine), 1, 1, PromptInfo(source = source, action = up)))
        assertEquals(listOf(theirs), ai.chooseCards(1, "効果の対象を選択", listOf(theirs, mine), 1, 1, PromptInfo(source = source, action = down)))
    }

    // -----------------------------------------------------------------------------------------------------------------
    // CPU がまだ文で読む問い合わせ：エンジンの文と食い違わない
    // -----------------------------------------------------------------------------------------------------------------

    /** 儀式召喚は、出すモンスターも素材も同じ手順で選ぶ。どちらの問い合わせかは文で読む。 */
    @Test
    fun `the two material summon prompts are told apart by their sentence`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        a.hand += mon("儀式体1")
        a.hand += mon("儀式体2")
        a.monsterZones[0] = mon("素材1")
        a.monsterZones[1] = mon("素材2")
        val action = MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)), count = 1),
            material = CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE),
            requirement = MaterialRequirement.COUNT, count = 1)
        val ritual = testSpell("儀式", action).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(ritual, a)
        val (summon, material) = s.asked.filter { it.playerIndex == 0 && it.candidates.size >= 2 }
        assertTrue("'${summon.prompt}'", summon.prompt.startsWith(CpuEffectSense.PROMPT_SPECIAL_SUMMON))
        assertEquals(CpuEffectSense.Aim.HELP, CpuEffectSense.aimOf(summon.prompt, ritual, summon.candidates.first(), state, summon.info.action))
        assertTrue("'${material.prompt}'", material.prompt.startsWith(CpuEffectSense.PROMPT_MATERIAL))
        assertEquals(CpuEffectSense.Aim.HARM, CpuEffectSense.aimOf(material.prompt, ritual, material.candidates.first(), state, material.info.action))
    }

    /** 「手札を捨てる」の問い合わせ（選ぶ人が自分の手札から選ぶ）。 */
    @Test
    fun `the discard prompt is read as harm to the cards chosen`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        a.hand += mon("手札1")
        a.hand += mon("手札2")
        val card = testSpell("捨て札", DiscardAction(PlayerRef.SELF, 1)).also { it.ownerIndex = 0; a.hand += it }
        engine.activateCard(card, a)
        val asked = s.asked.single { it.playerIndex == 0 && it.candidates.size == 2 }
        assertTrue("'${asked.prompt}'", asked.prompt.startsWith(CpuEffectSense.PROMPT_DISCARD))
        assertEquals(CpuEffectSense.Aim.HARM, CpuEffectSense.aimOf(asked.prompt, card, asked.candidates.first(), state, asked.info.action))
    }

    /** 「〜できる」の誘発の確認から、どの番号の効果かを読む。 */
    @Test
    fun `an optional trigger prompt names the effect number the cpu reads`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        repeat(3) { a.deck += mon("山$it") }
        val monster = testCard("二つ目で引く", CardKind.MONSTER, EffectText(clauses = listOf(
            EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
            EffectClause(mode = ActivationMode.OPTIONAL, conditions = listOf(EventCondition(GameEventType.SUMMONED, selfOnly = true)),
                actions = listOf(DrawAction(PlayerRef.SELF, 1)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        engine.normalSummon(monster, a, false)
        val asked = s.of(PromptPurpose.OPTIONAL_TRIGGER).single { it.playerIndex == 0 }
        assertSame(monster, asked.info.subject)
        assertEquals("'${asked.prompt}'", 1, CpuEffectSense.clauseOfTriggerPrompt(asked.prompt))
    }

    /** 「発動する内容を選択」の選択肢から、どの番号の効果かを読む。 */
    @Test
    fun `the effect choice labels name the effect numbers the cpu reads`() = runBlocking {
        val s = Scripted()
        val (state, engine) = scriptedGame(s)
        val a = state.players[0]
        val card = testCard("二つの札", CardKind.SPELL, EffectText(clauses = listOf(
            EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, 100))),
            EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 100)))
        ))).also { it.ownerIndex = 0; a.hand += it }
        var labels: List<String> = emptyList()
        s.option = { _, options -> labels = options; 1 }
        engine.activateCard(card, a)
        assertEquals(PromptPurpose.CHOOSE_EFFECT, s.asked.single { it.playerIndex == 0 }.info.purpose)
        assertEquals("$labels", listOf(0, 1), labels.map { CpuEffectSense.clauseOfLabel(it) })
    }
}
