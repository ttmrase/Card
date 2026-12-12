package com.cardforge.model

/**
 * コストの編集ダイアログに専用の種類が無いコスト（「手札を捨てる」DiscardCost と
 * 「自分の墓地から除外する」BanishFromGraveCost）を、「カードを動かす」の対象と動かす先で表す。
 *
 * ダイアログはこの2つを「カードを動かす」で開き、対象に本当の枚数と条件を入れる。
 * 「決定」のときは [rebuild] で、まだ元の種類で書ける形なら元の種類に戻す。
 * 何も触らずに「決定」したときは元のコストそのものが返る。
 *
 * 以前は、何も触らずに「決定」しただけで MoveCost（「自分の手札のカード1枚を墓地へ送る」）に変わり、
 * カードの文も、捨てるカードの条件も、エンジンでの扱い（捨てたことになるか）も変わっていた。
 */
object UnlistedCosts {

    /** ダイアログの種類の一覧に無いコストか。 */
    fun isUnlisted(cost: Cost?): Boolean = cost is DiscardCost || cost is BanishFromGraveCost

    /** [cost] を「カードを動かす」の対象で表したもの。専用の種類が無いコストでなければ null。 */
    fun scopeOf(cost: Cost?): CardScope? = when (cost) {
        is DiscardCost -> plainScope(ZoneType.HAND, cost.count, cost.filters)
        is BanishFromGraveCost -> plainScope(ZoneType.GRAVEYARD, cost.count, cost.filters)
        else -> null
    }

    /** [cost] を「カードを動かす」の動かす先で表したもの。専用の種類が無いコストでなければ null。 */
    fun destinationOf(cost: Cost?): MoveDestination? = when (cost) {
        is DiscardCost -> MoveDestination.GRAVEYARD
        is BanishFromGraveCost -> MoveDestination.BANISHED
        else -> null
    }

    /**
     * ダイアログで「カードを動かす」のまま「決定」したときのコスト。
     *
     * [initial] が専用の種類の無いコストで、対象と動かす先がまだその種類で書ける形
     * （自分の手札→墓地、自分の墓地→除外で、変えたのは枚数と条件だけ）なら、元の種類のまま枚数と条件を入れ替えて返す。
     * 変えていなければ [initial] そのもの。書けない形（相手の手札、デッキへ戻す、「〜まで」など）なら null
     * （そのときは呼び出し側が MoveCost にする。種類が本当に変わったので、それで正しい）。
     */
    fun rebuild(initial: Cost?, scope: CardScope, destination: MoveDestination): Cost? {
        val zone = when (initial) {
            is DiscardCost -> ZoneType.HAND
            is BanishFromGraveCost -> ZoneType.GRAVEYARD
            else -> return null
        }
        if (destination != destinationOf(initial)) return null
        if (scope != plainScope(zone, scope.count, scope.filters)) return null
        return when (initial) {
            is DiscardCost ->
                if (initial.count == scope.count && initial.filters == scope.filters) initial
                else initial.copy(count = scope.count, filters = scope.filters)

            is BanishFromGraveCost ->
                if (initial.count == scope.count && initial.filters == scope.filters) initial
                else initial.copy(count = scope.count, filters = scope.filters)

            else -> null
        }
    }

    /** 自分の [zone] のカード [count] 枚（条件 [filters]）。ほかの指定は既定のまま。 */
    private fun plainScope(zone: ZoneType, count: Int, filters: List<CardFilter>): CardScope =
        CardScope(who = PlayerRef.SELF, zone = zone, filters = filters, count = count)
}
