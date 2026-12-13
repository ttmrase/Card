package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 「また誘発します」の注意（IssueCode.SELF_FEEDING_TRIGGER）が、本物のエンジンと食い違わないか（レビュー b5 F1）。
 *
 * 生成したカード（【強制】の誘発効果1つ。自分の処理・コストがその出来事を起こす。このカード自身を動かす処理・コスト、
 * 状態の【条件】、【制限】の縛り、【制限】、「〜することができる」を混ぜる）を【場所】に置き、外から出来事を1つ起こして、
 * 発動した回数を数える。注意したのに1度しか発動しないカード（文が言う「また誘発します」が嘘）は1枚も無いこと。
 * 注意が、続けて発動するカードの大半を言い当てていること（言い切れないものは言わないので、全部ではない）。
 * 生成のしかたは、レビュー b5 r-data-4 の R6SelfFeedingFuzzTest を元に、縛り・カウンター・墓地の【場所】を足したもの。
 */
class SelfFeedingAgreementTest {

    private val master = MasterData()

    private fun plain(name: String) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000))

    private enum class Ev { RECOVER, DRAW, DAMAGE, GRAVE }

    @Test
    fun `no card is told it fires again when one outside event sets it off only once`() = runBlocking {
        val rng = Random(20261213)
        var falseWarnings = 0
        var warnedStorms = 0
        var storms = 0
        val examples = ArrayList<String>()
        repeat(3000) { n ->
            val ev = Ev.entries[rng.nextInt(4)]
            val who = if (rng.nextBoolean()) PlayerRef.BOTH else (if (ev == Ev.DAMAGE) PlayerRef.OPPONENT else PlayerRef.SELF)
            val type = when (ev) {
                Ev.RECOVER -> GameEventType.LIFE_RECOVERED
                Ev.DRAW -> GameEventType.CARD_DRAWN
                Ev.DAMAGE -> GameEventType.DAMAGE_TAKEN
                Ev.GRAVE -> GameEventType.SENT_TO_GRAVEYARD
            }
            val feed: Action = when (ev) {
                Ev.RECOVER -> RecoverAction(PlayerRef.SELF, 100)
                Ev.DRAW -> DrawAction(PlayerRef.SELF, 1)
                Ev.DAMAGE -> DamageAction(PlayerRef.OPPONENT, 100)
                Ev.GRAVE -> MillAction(PlayerRef.SELF, 1)
            }
            val locations = when (rng.nextInt(5)) {
                0 -> listOf(ActivationLocation.HAND)
                1 -> listOf(ActivationLocation.GRAVEYARD)
                2 -> listOf(ActivationLocation.HAND, ActivationLocation.GRAVEYARD)
                else -> emptyList()
            }
            val selfMovers = listOf<Action>(
                ToHandAction(CardScope(selfOnly = true)), BanishAction(CardScope(selfOnly = true)),
                ToDeckAction(CardScope(selfOnly = true)), SpecialSummonAction(CardScope(selfOnly = true)),
                ToGraveAction(CardScope(selfOnly = true)),
                ChangePositionAction(CardScope(selfOnly = true), Position.FACE_DOWN_DEFENSE),
                AddCounterAction(CardScope(selfOnly = true))
            )
            val steps = ArrayList<Action>()
            steps += feed
            if (rng.nextInt(3) == 0) steps.add(rng.nextInt(steps.size + 1), selfMovers[rng.nextInt(selfMovers.size)])
            if (rng.nextInt(4) == 0) steps += DamageAction(PlayerRef.OPPONENT, 10)
            val costs = when (rng.nextInt(6)) {
                0 -> listOf(DiscardSelfCost(banish = rng.nextBoolean()))
                1 -> listOf(PayLifeCost(100))
                2 -> listOf(CounterCost())
                else -> emptyList()
            }
            val conditions = ArrayList<Condition>()
            conditions += EventCondition(type, who = who)
            when (rng.nextInt(7)) {
                0 -> conditions += LifeCondition(PlayerRef.SELF, Cmp.LE, 8150)
                1 -> conditions += LifeCondition(PlayerRef.SELF, Cmp.GE, 1000)
                2 -> conditions += ZoneCountCondition(PlayerRef.SELF, ZoneType.HAND, Cmp.LE, 1)
                3 -> conditions += ZoneCountCondition(PlayerRef.OPPONENT, ZoneType.GRAVEYARD, Cmp.LE, 1)
                4 -> conditions += CounterCondition(CardScope(selfOnly = true), cmp = Cmp.LE, value = 0)
                else -> Unit
            }
            val locks = if (rng.nextInt(6) == 0) {
                listOf(PlayLock(kind = if (rng.nextBoolean()) RestrictionKind.ACTIVATE_MONSTER_EFFECT else RestrictionKind.SPECIAL_SUMMON, except = false))
            } else emptyList()
            val limited = rng.nextInt(6) == 0
            val optional = if (rng.nextInt(6) == 0) listOf(steps.indexOf(feed)) else emptyList()
            val clause = EffectClause(
                mode = ActivationMode.MANDATORY, conditions = conditions, costs = costs, actions = steps,
                locations = locations, limits = if (limited) listOf(UsageLimit()) else emptyList(),
                optionalSteps = optional, playLocks = locks
            )
            val def = CardDef(
                id = newId(), name = "試$n", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
                effect = EffectText(clauses = listOf(clause))
            )
            val issues = validateCard(def, master, Library(master = master, cards = listOf(def)))
            if (issues.any { it.blocksSaving }) return@repeat
            val warned = issues.any { it.code == IssueCode.SELF_FEEDING_TRIGGER }

            val (state, engine) = scriptedGame(Scripted())
            val a = state.players[0]
            val b = state.players[1]
            a.deck += List(30) { plain("A山札$it") }
            b.deck += List(30) { plain("B山札$it") }
            val card = CardInstance(newId(), def)
            when (locations.firstOrNull()) {
                ActivationLocation.HAND -> a.hand += card
                ActivationLocation.GRAVEYARD -> a.graveyard += card
                else -> a.monsterZones[0] = card
            }
            val victimA = plain("Aの兵").also { a.monsterZones[1] = it }
            val victimB = plain("Bの兵").also { b.monsterZones[0] = it }
            when (ev) {
                Ev.RECOVER -> engine.recoverLife(a, 100)
                Ev.DRAW -> engine.draw(a, 1)
                Ev.DAMAGE -> engine.dealDamage(b, 100)
                Ev.GRAVE -> engine.destroy(if (who == PlayerRef.SELF) victimA else victimB)
            }
            val fired = a.activationsThisTurn.count { it.instanceUid == card.uid && it.clauseIndex == 0 }
            // 「〜することができる」の処理で続くものは、プレイヤーが選べるので言わない（この相手は全部「する」と答える）。
            if (fired >= 2 && optional.isEmpty()) storms++
            if (warned && fired >= 2) warnedStorms++
            // 1度も発動しないカード（この盤面ではコストを払えない、など）は、どちらとも言えないので数えない。
            if (warned && fired == 1) {
                falseWarnings++
                if (examples.size < 10) {
                    examples += "fired=$fired ev=$ev who=$who loc=$locations costs=$costs steps=$steps conds=${conditions.drop(1)} locks=$locks"
                }
            }
        }
        println("SELF-FEEDING storms=$storms warned=$warnedStorms falseWarnings=$falseWarnings")
        examples.forEach { println("FALSE $it") }
        assertEquals("cards told they fire again that fired once: $examples", 0, falseWarnings)
        // 言い切れないもの（このカードがデッキに戻ってから自分で引き直す、払うライフが尽きるまで、などの書き方）は言わないが、
        // 大半は言い当てる（この生成で 1,015 / 1,131）。
        assertTrue("warned $warnedStorms of $storms storms", warnedStorms * 100 >= storms * 85)
    }
}
