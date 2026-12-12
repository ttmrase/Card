package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * コストの編集ダイアログに専用の種類が無いコスト（model/UnlistedCosts.kt）。
 *
 * ダイアログは「手札を捨てる」「墓地から除外する」を「カードを動かす」で開き、決定のときに [UnlistedCosts.rebuild] を通す。
 * 何も触らずに決定したら元のコストのまま、枚数と条件だけ変えたら元の種類のまま、
 * 元の種類で書けない形に変えたときだけ「カードを動かす」（MoveCost）になることを確かめる。
 */
class UnlistedCostsTest {

    private val dragon = KindFilter(CardKind.MONSTER)
    private val spell = KindFilter(CardKind.SPELL)

    /** ダイアログの「決定」と同じ組み立て（種類が「カードを動かす」のとき）。 */
    private fun confirm(initial: Cost, scope: CardScope, destination: MoveDestination): Cost =
        UnlistedCosts.rebuild(initial, scope, destination) ?: MoveCost(scope, destination)

    private fun confirmUnchanged(initial: Cost): Cost =
        confirm(initial, UnlistedCosts.scopeOf(initial)!!, UnlistedCosts.destinationOf(initial)!!)

    @Test
    fun anUnchangedDiscardOrBanishCostComesBackAsTheSameObject() {
        for (cost in listOf(
            DiscardCost(1),
            DiscardCost(2, listOf(dragon)),
            BanishFromGraveCost(1),
            BanishFromGraveCost(3, listOf(spell, dragon))
        )) {
            assertSame(cost.toString(), cost, confirmUnchanged(cost))
        }
    }

    @Test
    fun theDialogOpensWithTheRealCountAndConditions() {
        val discard = UnlistedCosts.scopeOf(DiscardCost(2, listOf(dragon)))!!
        assertEquals(PlayerRef.SELF, discard.who)
        assertEquals(ZoneType.HAND, discard.zone)
        assertEquals(2, discard.count)
        assertEquals(listOf(dragon), discard.filters)
        assertEquals(MoveDestination.GRAVEYARD, UnlistedCosts.destinationOf(DiscardCost(2)))

        val banish = UnlistedCosts.scopeOf(BanishFromGraveCost(1, listOf(spell)))!!
        assertEquals(PlayerRef.SELF, banish.who)
        assertEquals(ZoneType.GRAVEYARD, banish.zone)
        assertEquals(listOf(spell), banish.filters)
        assertEquals(MoveDestination.BANISHED, UnlistedCosts.destinationOf(BanishFromGraveCost(1)))

        // 1枚・条件なしの「手札を捨てる」は、これまでの既定の対象（自分の手札1枚）と同じ。初期データの2枚は見た目が変わらない。
        assertEquals(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1), UnlistedCosts.scopeOf(DiscardCost(1)))
    }

    @Test
    fun changingOnlyTheCountOrConditionsKeepsTheType() {
        val start = DiscardCost(1)
        val scope = UnlistedCosts.scopeOf(start)!!
        assertEquals(DiscardCost(2), confirm(start, scope.copy(count = 2), MoveDestination.GRAVEYARD))
        assertEquals(
            DiscardCost(1, listOf(spell)),
            confirm(start, scope.copy(filters = listOf(spell)), MoveDestination.GRAVEYARD)
        )
        val banish = BanishFromGraveCost(2, listOf(dragon))
        assertEquals(
            BanishFromGraveCost(1, emptyList()),
            confirm(banish, UnlistedCosts.scopeOf(banish)!!.copy(count = 1, filters = emptyList()), MoveDestination.BANISHED)
        )
    }

    @Test
    fun aShapeTheOldTypeCannotSayBecomesAMoveCost() {
        val start = DiscardCost(1, listOf(dragon))
        val scope = UnlistedCosts.scopeOf(start)!!
        val cases = listOf(
            scope.copy(who = PlayerRef.OPPONENT) to MoveDestination.GRAVEYARD,
            scope.copy(zone = ZoneType.GRAVEYARD) to MoveDestination.GRAVEYARD,
            scope.copy(upTo = true) to MoveDestination.GRAVEYARD,
            scope.copy(selection = SelectionMode.RANDOM) to MoveDestination.GRAVEYARD,
            scope to MoveDestination.BANISHED,
            scope to MoveDestination.DECK_TOP
        )
        for ((changed, destination) in cases) {
            assertEquals(MoveCost(changed, destination), confirm(start, changed, destination))
        }
        // 「墓地から除外する」の墓地を手札に変えたら、それはもう別の種類。
        val banish = BanishFromGraveCost(1)
        val handScope = UnlistedCosts.scopeOf(banish)!!.copy(zone = ZoneType.HAND)
        assertEquals(MoveCost(handScope, MoveDestination.BANISHED), confirm(banish, handScope, MoveDestination.BANISHED))
    }

    @Test
    fun otherCostsAreNotTouched() {
        val move = MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1), MoveDestination.GRAVEYARD)
        assertNull(UnlistedCosts.rebuild(move, move.scope, move.destination))
        assertNull(UnlistedCosts.rebuild(null, move.scope, move.destination))
        assertNull(UnlistedCosts.scopeOf(PayLifeCost(500)))
        assertNull(UnlistedCosts.destinationOf(MillCost(1)))
    }

    @Test
    fun theStarterDiscardCostsKeepTheirText() {
        val library = DefaultData.seed()
        val costs = library.cards.flatMap { card ->
            card.effect?.clauses.orEmpty().flatMap { it.costs }.filter { UnlistedCosts.isUnlisted(it) }.map { card.name to it }
        }
        assertTrue("初期データに「手札を捨てる」コストがある", costs.isNotEmpty())
        for ((name, cost) in costs) {
            val after = confirmUnchanged(cost)
            assertSame(name, cost, after)
            assertEquals(
                name,
                EffectTextRenderer.costToText(cost, library.master),
                EffectTextRenderer.costToText(after, library.master)
            )
        }
    }
}
