package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 素材を使う特殊召喚（[MaterialSummonAction]）。レビュー b3 の2回目（r-engine-generated-2）の RGX-1・RGX-2。
 *
 * - RGX-1：素材を1体ずつ選ばせる回数の上限が、選ぶたびに減っていた。3体全部が要る召喚が2回で打ち切られ、
 *   発動して魔法を使ったのに何も出なかった。
 * - RGX-2：「レベルの合計がちょうど」の素材の候補や、発動できるかどうかが、相手の裏側のモンスターのレベルで
 *   変わっていた（見ている人に裏側のレベルが分かる）。レベルを数える条件では、発動する人が中身を知らないカードは
 *   素材にも出すモンスターにも使わない。
 */
class MaterialSummonReviewTest {

    private fun monster(name: String, level: Int = 4, atk: Int = 1000) =
        testCard(name, CardKind.MONSTER, level = level, atk = atk)

    private fun faceDown(name: String, level: Int) =
        monster(name, level = level).also { it.faceDown = true; it.position = Position.DEFENSE }

    private fun materialSpell(
        requirement: MaterialRequirement,
        count: Int = 1,
        materialWho: PlayerRef = PlayerRef.SELF,
        name: String = "三位一体"
    ) = testSpell(
        name,
        MaterialSummonAction(
            summon = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER))),
            material = CardScope(
                who = materialWho, zone = ZoneType.MONSTER_ZONE,
                filters = listOf(KindFilter(CardKind.MONSTER)), selection = SelectionMode.CHOOSE
            ),
            requirement = requirement, count = count
        )
    )

    // ---------------------------------------------------------------------------------------------------------
    // RGX-1
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `RGX-1 a count-3 material summon with exactly three monsters summons`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(3) { a.monsterZones[it] = monster("素材$it") }
        val big = monster("三体合体", level = 9, atk = 3000)
        a.hand += big
        val spell = materialSpell(MaterialRequirement.COUNT, count = 3)
        a.hand += spell
        assertTrue("listed as activatable", engine.activatableCards(a).any { it === spell })
        assertTrue(engine.activateCard(spell, a))
        val asked = ui.asked.count { it.prompt.startsWith("素材") }
        assertEquals("asked once per material", 3, asked)
        assertTrue("summoned (log ${state.log.takeLast(3)})", a.monsterZones.any { it === big })
        assertEquals("the three materials went to the graveyard", 3, a.graveyard.count { it.card.name.startsWith("素材") })
        assertTrue("the spell is spent", a.graveyard.any { it === spell })
    }

    @Test
    fun `RGX-1 a level-12 material summon with three level-4 monsters summons`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(3) { a.monsterZones[it] = monster("四つ星$it", level = 4) }
        val big = monster("十二の神", level = 12, atk = 4000)
        a.hand += big
        val spell = materialSpell(MaterialRequirement.LEVEL_OR_MORE)
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue("summoned: log ${state.log.takeLast(3)}", a.monsterZones.any { it === big })
    }

    @Test
    fun `RGX-1 an exact level-12 summon with three level-4 monsters summons`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        repeat(3) { a.monsterZones[it] = monster("四つ星$it", level = 4) }
        a.monsterZones[3] = monster("八つ星", level = 8)
        val big = monster("十二の神", level = 12, atk = 4000)
        a.hand += big
        val spell = materialSpell(MaterialRequirement.LEVEL_EXACT)
        a.hand += spell
        // 先頭から選ぶ（四つ星を3体）。8 を選べば 4 が1体で足りるが、どちらの道でも最後まで聞く。
        assertTrue(engine.activateCard(spell, a))
        assertTrue("summoned: log ${state.log.takeLast(3)}", a.monsterZones.any { it === big })
    }

    // ---------------------------------------------------------------------------------------------------------
    // RGX-2
    // ---------------------------------------------------------------------------------------------------------

    private fun ritualFromOpponent() = materialSpell(MaterialRequirement.LEVEL_EXACT, materialWho = PlayerRef.OPPONENT, name = "奪いの儀")

    /**
     * レビューの元のテストは「裏側の2体を、レベルを読まずに両方出す」ことを求めていた。直し方は、もう1つの案
     * 「レベルを数える条件では、中身を知らないカードを素材に使わない」にした（選んだ裏側のカードのレベルが合わずに、
     * 発動したあとで召喚できなくなる、を起こさないため）。ここでは、裏側のカードを1枚も出さないこと、
     * 裏側のレベルを入れ替えても A に出る候補が同じであることを確かめる。
     */
    @Test
    fun `RGX-2 exact-level materials never include face-down monsters the activator cannot know`() = runBlocking {
        fun offered(highLevel: Int, lowLevel: Int): List<String> = runBlocking {
            val ui = Scripted()
            val (state, engine) = scriptedGame(ui)
            val a = state.players[0]
            val b = state.players[1]
            b.monsterZones[0] = faceDown("裏の1", highLevel)
            b.monsterZones[1] = faceDown("裏の2", lowLevel)
            a.monsterZones[0] = monster("自分の四つ星", level = 4)
            a.hand += monster("儀式の獣", level = 4)
            val ritual = materialSpell(MaterialRequirement.LEVEL_EXACT, materialWho = PlayerRef.BOTH, name = "交わりの儀")
            a.hand += ritual
            assertTrue(engine.activateCard(ritual, a))
            val prompts = ui.asked.filter { it.prompt.startsWith("素材") }
            assertTrue("a material prompt was shown", prompts.isNotEmpty())
            assertTrue(
                "no face-down card of B is offered: ${prompts.map { p -> p.candidates.map { it.card.name } }}",
                prompts.all { p -> p.candidates.none { c -> b.monsterZones.any { it === c } } }
            )
            assertTrue("summoned with A's own monster", a.monsterZones.any { it?.card?.name == "儀式の獣" })
            prompts.map { p -> p.candidates.joinToString { it.card.name } }
        }
        assertEquals("the offer does not depend on the face-down levels", offered(8, 4), offered(4, 8))
        assertEquals(offered(8, 4), offered(3, 1))
    }

    @Test
    fun `RGX-2 an exact-level ritual on only face-down materials is refused the same way whatever their levels`() = runBlocking {
        fun attempt(level: Int): Triple<Boolean, Boolean, Int> = runBlocking {
            val ui = Scripted()
            val (state, engine) = scriptedGame(ui)
            val a = state.players[0]
            val b = state.players[1]
            b.monsterZones[0] = faceDown("裏の高い", 8)
            b.monsterZones[1] = faceDown("裏の低い", level)
            a.hand += monster("儀式の獣", level = 4)
            val ritual = ritualFromOpponent()
            a.hand += ritual
            val listed = engine.isActivatable(ritual, a)
            val activated = engine.activateCard(ritual, a)
            Triple(listed, activated, ui.asked.count { it.prompt.startsWith("素材") })
        }
        val withLevel4 = attempt(4)
        val withLevel3 = attempt(3)
        assertEquals("same answer whatever the face-down level", withLevel4, withLevel3)
        assertEquals("not activatable, nothing asked", Triple(false, false, 0), withLevel4)
    }

    @Test
    fun `RGX-2 whether the ritual can be activated depends on a face-down monster's level`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        b.monsterZones[0] = faceDown("裏のモンスター", 8)
        a.hand += monster("儀式の獣", level = 4)
        val ritual = ritualFromOpponent()
        a.hand += ritual
        val withLevel8 = engine.isActivatable(ritual, a)
        // A から見ると同じ盤面。裏側のカードのレベルだけが 4。
        b.monsterZones[0] = faceDown("裏のモンスター", 4)
        val withLevel4 = engine.isActivatable(ritual, a)
        assertEquals("A can tell the face-down monster's level from the activate button", withLevel4, withLevel8)
    }

    @Test
    fun `RGX-2 a face-down monster revealed to the activator can be a level material`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val shown = faceDown("見せた裏側", 4).also { it.revealedUntilTurn = CardInstance.PERMANENT_REVEAL }
        b.monsterZones[0] = shown
        val beast = monster("儀式の獣", level = 4)
        a.hand += beast
        val ritual = ritualFromOpponent()
        a.hand += ritual
        assertTrue(engine.activateCard(ritual, a))
        assertTrue("summoned: ${state.log.takeLast(3)}", a.monsterZones.any { it === beast })
        assertFalse(b.monsterZones.any { it === shown })
    }

    @Test
    fun `RGX-2 own face-down monsters still count for a level requirement`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        a.monsterZones[0] = faceDown("自分の裏側", 4)
        val beast = monster("儀式の獣", level = 4)
        a.hand += beast
        val ritual = materialSpell(MaterialRequirement.LEVEL_EXACT)
        a.hand += ritual
        assertTrue(engine.activateCard(ritual, a))
        assertTrue(a.monsterZones.any { it === beast })
    }

    @Test
    fun `RGX-2 a count requirement may still use face-down monsters of the other player`() = runBlocking {
        val ui = Scripted()
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        b.monsterZones[0] = faceDown("裏の1", 8)
        b.monsterZones[1] = faceDown("裏の2", 2)
        val beast = monster("二体喰らい", level = 7)
        a.hand += beast
        val spell = materialSpell(MaterialRequirement.COUNT, count = 2, materialWho = PlayerRef.OPPONENT)
        a.hand += spell
        assertTrue(engine.activateCard(spell, a))
        assertTrue("summoned: ${state.log.takeLast(3)}", a.monsterZones.any { it === beast })
        assertTrue(b.monsterZones.all { it == null })
    }
}
