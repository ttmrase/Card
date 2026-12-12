package com.cardforge

import com.cardforge.TestBoard.activated
import com.cardforge.TestBoard.continuous
import com.cardforge.TestBoard.itself
import com.cardforge.TestBoard.monster
import com.cardforge.TestBoard.monsters
import com.cardforge.TestBoard.setFaceDown
import com.cardforge.TestBoard.spell
import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 攻撃力・守備力の内訳と、いま効いているものの出どころ（duel-ux-21、批評 G2）。
 * 内訳は必ず盤面の値に足し合い、発動した効果が残したものは、どのカードのせいかが分かること。
 */
class StatBreakdownTest {

    private fun activate(engine: GameEngine, card: CardInstance, player: PlayerState) {
        player.hand += card
        runBlocking { assertTrue(engine.activateCard(card, player)) }
    }

    // --- 内訳 -----------------------------------------------------------------

    @Test
    fun `a plain monster has only its printed value`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val scout = monster("斥候", atk = 1500)
        state.players[0].monsterZones[0] = scout

        val atk = engine.statBreakdown(scout, StatKind.ATK)!!

        assertEquals(1500, atk.base)
        assertEquals(emptyList<StatPart>(), atk.parts)
        assertEquals(1500, atk.value)
        assertEquals("攻撃力 1500", atk.headline)
        assertNull("魔法には攻守が無い", engine.statBreakdown(spell("号令"), StatKind.ATK))
    }

    @Test
    fun `an activated effect's change is listed with the card that made it and stays while on the field`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val scout = monster("斥候", atk = 1500)
        me.monsterZones[0] = scout
        val horn = spell("号令", activated(ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, 500)))

        activate(engine, horn, me)

        val atk = engine.statBreakdown(scout, StatKind.ATK)!!
        assertEquals(2000, atk.value)
        val part = atk.parts.single()
        assertEquals(StatPartKind.EFFECT, part.kind)
        assertSame(horn, part.source)
        assertEquals(StatusDuration.WHILE_ON_FIELD, part.duration)
        assertEquals("「号令」の効果 +500（フィールドにある間）", part.text)
        assertEquals("攻撃力 2000（元々の攻撃力 1500）", atk.headline)
        // 発動した魔法は墓地にあり、両方に見えている。どちらから見ても名前が出る。
        assertSame(horn, engine.statBreakdown(scout, StatKind.ATK, state.players[1])!!.parts.single().source)
        // 状態の説明（statusOf）も、同じ出どころを持つ。
        val line = engine.statusOf(scout).single { it.kind == StatusKind.STAT }
        assertSame(horn, line.source)
        assertEquals("「号令」の効果：攻撃力 +500（フィールドにある間）", line.sentence)
    }

    @Test
    fun `the parts add up even when the value stops at zero, at either step`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val weak = monster("弱兵", atk = 1000)
        me.monsterZones[0] = weak
        val drain = spell("吸い取り", activated(ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, -1500)))
        activate(engine, drain, me)
        val banner = spell("旗", continuous(ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, 800)))
        me.spellTrapZones[0] = banner

        val atk = engine.statBreakdown(weak, StatKind.ATK)!!
        // 1000 - 1500 は 0 で止まり（+500）、そこへ +800。
        assertEquals(800, engine.atkOf(weak))
        assertEquals(800, atk.value)
        assertEquals(800, atk.total)
        assertEquals(
            listOf(StatPartKind.EFFECT to -1500, StatPartKind.FLOOR to 500, StatPartKind.CONTINUOUS to 800),
            atk.parts.map { it.kind to it.amount }
        )
        assertEquals("0未満にはならない分 +500", atk.parts[1].text)
        assertEquals("「旗」の効果 +800（そのカードがある間）", atk.parts[2].text)

        // 永続の効果で 0 を下回る分も、同じように切り上げる。
        val curse = spell("呪い", continuous(ModifyStatAction(monsters(PlayerRef.OPPONENT), StatKind.DEF, -3000)))
        state.players[1].spellTrapZones[0] = curse
        val def = engine.statBreakdown(weak, StatKind.DEF)!!
        assertEquals(0, engine.defOf(weak))
        assertEquals(listOf(-3000, 2000), def.parts.map { it.amount })
        assertEquals(0, def.total)
    }

    @Test
    fun `a change written without a record is listed once without a source`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val scout = monster("斥候", atk = 1500)
        state.players[0].monsterZones[0] = scout
        scout.atkMod = -200

        val part = engine.statBreakdown(scout, StatKind.ATK)!!.parts.single()

        assertEquals(-200, part.amount)
        assertNull(part.source)
        assertEquals("効果 -200（フィールドにある間）", part.text)
    }

    @Test
    fun `a card's own continuous effect is written without naming it`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val wall = monster("壁", def = 1000, effect = continuous(ModifyStatAction(itself, StatKind.DEF, 700)))
        state.players[0].monsterZones[0] = wall

        val part = engine.statBreakdown(wall, StatKind.DEF)!!.parts.single()

        assertTrue(part.intrinsic)
        assertEquals("このカードの効果 +700", part.text)
    }

    @Test
    fun `nothing is told about a monster the viewer cannot see, and hidden sources are not named`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val a = state.players[0]
        val b = state.players[1]
        val shell = setFaceDown(monster("甲羅", def = 2500))
        b.monsterZones[0] = shell
        assertNull(engine.statBreakdown(shell, StatKind.DEF, a))
        assertNotNull(engine.statBreakdown(shell, StatKind.DEF, b))

        // B の手札にあるあいだ働く永続の効果。A からは出どころが見えない。
        val lurker = monster(
            "潜み手",
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        mode = ActivationMode.CONTINUOUS, locations = listOf(ActivationLocation.HAND),
                        actions = listOf(ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, 300))
                    )
                )
            )
        )
        b.hand += lurker
        val guard = monster("門番", atk = 1500)
        b.monsterZones[1] = guard
        assertEquals(1800, engine.atkOf(guard))
        assertNull(engine.statBreakdown(guard, StatKind.ATK, a)!!.parts.single().source)
        assertSame(lurker, engine.statBreakdown(guard, StatKind.ATK, b)!!.parts.single().source)
        assertEquals("効果 +300（そのカードがある間）", engine.statBreakdown(guard, StatKind.ATK, a)!!.parts.single().text)

        // 発動した効果の出どころが、あとで手札に戻って見えなくなった場合も同じ。
        guard.statChanges += StatChange(StatKind.ATK, 100, EffectOrigin(lurker, lurker.card.name, state.turn, 1))
        guard.atkMod += 100
        val forA = engine.statBreakdown(guard, StatKind.ATK, a)!!.parts.first { it.kind == StatPartKind.EFFECT }
        assertNull(forA.source)
        assertEquals(1900, engine.statBreakdown(guard, StatKind.ATK, a)!!.total)
    }

    @Test
    fun `changes are forgotten when the monster leaves the field`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val scout = monster("斥候", atk = 1500)
        me.monsterZones[0] = scout
        activate(engine, spell("号令", activated(ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, 500))), me)
        assertEquals(1, scout.statChanges.size)

        engine.returnToHand(scout)

        assertEquals(0, scout.statChanges.size)
        assertEquals(0, scout.atkMod)
        assertEquals(emptyList<StatPart>(), engine.statBreakdown(scout, StatKind.ATK)!!.parts)
    }

    // --- 状態の説明の出どころ --------------------------------------------------

    @Test
    fun `protections and attack locks from activated effects name their card`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val foe = state.players[1]
        val scout = monster("斥候")
        val enemy = monster("敵兵")
        me.monsterZones[0] = scout
        foe.monsterZones[0] = enemy

        val aegis = spell("加護", activated(GrantProtectionAction(monsters(PlayerRef.SELF), ProtectionKind.BATTLE_DESTRUCTION)))
        activate(engine, aegis, me)
        val chains = spell("鎖", activated(PreventAttackAction(monsters(PlayerRef.OPPONENT))))
        activate(engine, chains, me)

        val protection = engine.statusOf(scout).single { it.kind == StatusKind.PROTECTION }
        assertSame(aegis, protection.source)
        assertEquals("「加護」の効果：戦闘では破壊されない（このターンの間）", protection.sentence)
        val lock = engine.statusOf(enemy).single { it.kind == StatusKind.ATTACK_LOCK }
        assertSame(chains, lock.source)
        assertEquals("「鎖」の効果：攻撃できない（このターンの間）", lock.sentence)

        // 次のターンには消える（出どころの記録も）。
        runBlocking { engine.endTurnImmediately() }
        assertTrue(scout.turnProtectionOrigins.isEmpty())
        assertNull(enemy.attackLockOrigin)
    }

    @Test
    fun `the reason a monster cannot attack names the card that locked it`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val scout = monster("斥候")
        me.monsterZones[0] = scout
        activate(engine, spell("足止め", activated(PreventAttackAction(monsters(PlayerRef.SELF)))), me)
        state.phase = Phase.BATTLE

        assertEquals("「足止め」の効果：攻撃できない（このターンの間）。", engine.whyCannotAttack(scout)!!.text)
    }

    @Test
    fun `restrictions, permissions and extra summons from activated effects name their card`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val foe = state.players[1]
        val seal = spell("封印", activated(RestrictAction(PlayerRef.OPPONENT, RestrictionKind.SPECIAL_SUMMON)))
        val wings = spell("翼", activated(PermitAction(PlayerRef.SELF, PermissionKind.DIRECT_ATTACK)))
        val call = spell("号令", activated(ExtraSummonAction(PlayerRef.SELF, 1)))
        activate(engine, seal, me)
        activate(engine, wings, me)
        activate(engine, call, me)

        assertSame(seal, engine.playerStatus(foe).single().source)
        val mine = engine.playerStatus(me)
        assertSame(call, mine.single { it.text.contains("通常召喚") }.source)
        assertSame(wings, mine.single { it.text.contains("直接攻撃") }.source)
        val scout = monster("斥候")
        me.monsterZones[0] = scout
        assertSame(wings, engine.statusOf(scout).single { it.kind == StatusKind.PERMISSION }.source)
    }

    @Test
    fun `a restriction from a card's limits names the card that was activated`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val me = state.players[0]
        val oath = spell(
            "誓い",
            EffectText(
                playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, except = false)),
                clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))))
            )
        )
        me.deck += monster("山札")
        activate(engine, oath, me)

        assertSame(oath, engine.playerStatus(me).single().source)
    }

    // --- 種を決めた自己対戦 ---------------------------------------------------

    private class Tally {
        var monsters = 0
        var parts = 0
        var sourced = 0
        val problems = mutableListOf<String>()
    }

    /** 1手ごとに、場の全てのモンスターの内訳を3人の見る人で確かめる。 */
    private fun check(state: GameState, engine: GameEngine, where: String, tally: Tally) {
        val viewers = listOf<PlayerState?>(null) + state.players
        for (owner in state.players) for (card in owner.monsters) {
            tally.monsters++
            card.statChanges.filter { it.origin == null }.forEach {
                tally.problems += "$where: ${card.card.name} has a change without its origin: $it"
            }
            for (stat in StatKind.entries) for (viewer in viewers) {
                val b = engine.statBreakdown(card, stat, viewer)
                val hidden = viewer != null && !state.mayKnow(card, viewer.index)
                if (hidden) {
                    if (b != null) tally.problems += "$where: breakdown of a hidden ${card.card.name} for P${viewer!!.index}"
                    continue
                }
                if (b == null) {
                    tally.problems += "$where: no breakdown of ${card.card.name}"
                    continue
                }
                val shown = if (stat == StatKind.ATK) engine.atkOf(card) else engine.defOf(card)
                if (b.value != shown || b.total != shown) {
                    tally.problems += "$where: ${card.card.name} $stat parts ${b.parts.map { it.amount }} + ${b.base} = ${b.total}, shown $shown"
                }
                val mod = if (stat == StatKind.ATK) card.atkMod else card.defMod
                val effects = b.parts.filter { it.kind == StatPartKind.EFFECT }.sumOf { it.amount }
                if (effects != mod) tally.problems += "$where: ${card.card.name} effect parts $effects != mod $mod"
                b.parts.forEach { part ->
                    val src = part.source
                    if (viewer != null && src != null && !part.intrinsic && !state.mayKnow(src, viewer.index)) {
                        tally.problems += "$where: ${card.card.name} part names hidden ${src.card.name} to P${viewer.index}"
                    }
                }
                if (viewer == null) {
                    tally.parts += b.parts.size
                    tally.sourced += b.parts.count { it.source != null }
                }
            }
        }
    }

    private fun run(seeds: List<Long>, library: Library, deck: Deck, maxTurns: Int, aiIndex: Int? = null): Tally {
        val tally = Tally()
        seeds.forEach { seed ->
            playSeededDuel(
                seed, library, deck, maxTurns, aiIndex = aiIndex,
                atRest = { state, engine, where -> check(state, engine, where, tally) }
            )
        }
        println("StatBreakdownTest: ${tally.monsters} monsters, ${tally.parts} parts, ${tally.sourced} with a source")
        assertTrue("内訳が盤面の値と食い違った:\n" + tally.problems.take(30).joinToString("\n"), tally.problems.isEmpty())
        return tally
    }

    @Test
    fun `the parts always add up to the shown values, starter deck and the AI`() {
        val library = DefaultData.seed()
        val tally = run(listOf(3L, 17L), library, library.decks.first(), maxTurns = 12).also { t ->
            val ai = run(listOf(7L), library, library.decks.first(), maxTurns = 12, aiIndex = 1)
            t.monsters += ai.monsters
            t.parts += ai.parts
            t.sourced += ai.sourced
        }
        assertTrue("確かめたモンスターが少なすぎる: ${tally.monsters}", tally.monsters >= 100)
        assertTrue("増減のある内訳が少なすぎる: ${tally.parts}", tally.parts >= 10)
        assertTrue("出どころ付きの増減が無い", tally.sourced >= 5)
    }

    @Test
    fun `the parts always add up to the shown values, stress cards`() {
        val (library, deck) = StressLibrary.build()
        val tally = run(listOf(5L, 8L, 11L), library, deck, maxTurns = 10)
        assertTrue("確かめたモンスターが少なすぎる: ${tally.monsters}", tally.monsters >= 100)
        assertTrue("増減のある内訳が少なすぎる: ${tally.parts}", tally.parts >= 5)
    }
}
