package com.cardforge.game

import com.cardforge.model.ZoneType

// ===========================================================================
// 隠れた情報の決まり（決定14）
//
// 「このカードが何のカードか（名前・中身）を、その人が知ってよいか」を、ここだけで決める。
// ログ・字幕・問い合わせの文と候補・お知らせ・理由・状態の説明・カードの詳細を開くかどうかは、
// どれもこの決まりを通す。場所ごとにばらばらに判断すると、どこか1か所から名前が漏れるため。
//
//   場所                 | 持ち主（その場所のプレイヤー） | 相手
//   ---------------------|------------------------------|----------------------------
//   手札                 | 知ってよい                    | 公開中（見せた）のときだけ
//   デッキ               | 知ってよい（サーチで中を見る）  | 公開中のときだけ
//   場の裏側             | 知ってよい                    | 公開中のときだけ
//   場の表側・墓地・除外  | 知ってよい                    | 知ってよい
//
// ほかに、どちらにも当てはまる決まりが4つある。
//   - 発動を処理している最中のカードは、両方が知ってよい（発動は相手にも見せる。手札で発動した効果も）。
//   - 「見せる」コストや効果で見せている最中のカードは、両方が知ってよい（その場で見せるだけのものも）。
//   - トークンは、いつでも両方が知ってよい（出した効果の文が名前を書いている）。
//   - どこにも無いカード（取り除かれたトークンなど）は、両方が知ってよい。
//
// ログと字幕は、AI 戦でも2人対戦でも両方のプレイヤーが読むものとして扱う（[isPublic]）。
// 2人対戦では1台の画面を2人で見るし、AI 戦のログも「相手にも見えている記録」として書いておけば、
// どちらの遊び方でも同じ文で済む。自分にだけ見せたい名前は、構造化したログ（[LogEntry.cards]）から画面が出す。
// ===========================================================================

/** [inst] がいまある場所。どこにも無ければ null。 */
fun GameState.locationOf(inst: CardInstance): CardLocation? {
    for (player in players) {
        val m = player.monsterZones.indexOfFirst { it === inst }
        if (m >= 0) return CardLocation(player, ZoneType.MONSTER_ZONE, m)

        val s = player.spellTrapZones.indexOfFirst { it === inst }
        if (s >= 0) return CardLocation(player, ZoneType.SPELL_TRAP_ZONE, s)

        val h = player.hand.indexOfFirst { it === inst }
        if (h >= 0) return CardLocation(player, ZoneType.HAND, h)

        val d = player.deck.indexOfFirst { it === inst }
        if (d >= 0) return CardLocation(player, ZoneType.DECK, d)

        val g = player.graveyard.indexOfFirst { it === inst }
        if (g >= 0) return CardLocation(player, ZoneType.GRAVEYARD, g)

        val b = player.banished.indexOfFirst { it === inst }
        if (b >= 0) return CardLocation(player, ZoneType.BANISHED, b)
    }
    return null
}

/**
 * プレイヤー [viewerIndex] が、[inst] が何のカードか（名前・中身）を知ってよいか。
 * 決まりはこのファイルの頭の表のとおり。
 */
fun GameState.mayKnow(inst: CardInstance, viewerIndex: Int): Boolean {
    if (openToAll(inst)) return true
    val loc = locationOf(inst) ?: return true
    if (loc.player.index == viewerIndex) return true
    return knownWhere(inst, loc.zone)
}

/** 場所に関わらず、両方が知ってよいカードか（トークン・発動を処理している最中・見せている最中）。 */
private fun GameState.openToAll(inst: CardInstance): Boolean =
    inst.card.isToken || activating.any { it === inst } || revealing.any { it === inst }

/** 相手の [zone] にある [inst] を知ってよいか（頭の表の「相手」の列）。 */
private fun GameState.knownWhere(inst: CardInstance, zone: ZoneType): Boolean = when (zone) {
    ZoneType.HAND, ZoneType.DECK -> inst.isRevealed(turn)
    ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> !inst.faceDown || inst.isRevealed(turn)
    ZoneType.GRAVEYARD, ZoneType.BANISHED, ZoneType.FIELD -> true
}

/**
 * プレイヤー [viewerIndex] が、いま何のカードかを知らないカードの全部（[mayKnow] が false のもの）。相手の手札・デッキと、
 * 見せられていない裏側のカード。自分のカードは、デッキも含めて入らない（デッキは並びが分からないだけで、何が入って
 * いるかは知っている）。カードの等しさは同一性。領域ごとに見るので、カードごとに場所を探す [mayKnow] より速い。
 */
fun GameState.unknownTo(viewerIndex: Int): Set<CardInstance> {
    val result = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
    for (player in players) {
        if (player.index == viewerIndex) continue
        fun scan(cards: List<CardInstance?>, zone: ZoneType) {
            for (inst in cards) if (inst != null && !openToAll(inst) && !knownWhere(inst, zone)) result += inst
        }
        scan(player.hand, ZoneType.HAND)
        scan(player.deck, ZoneType.DECK)
        scan(player.monsterZones, ZoneType.MONSTER_ZONE)
        scan(player.spellTrapZones, ZoneType.SPELL_TRAP_ZONE)
    }
    return result
}

/** 両方のプレイヤーが [inst] を知ってよいか。ログ・字幕のように2人とも読む文はこれで決める。 */
fun GameState.isPublic(inst: CardInstance): Boolean = players.all { mayKnow(inst, it.index) }

/** [inst] が何のカードかを知ってはいけないプレイヤーの番号。公開されていれば空。 */
fun GameState.hiddenFrom(inst: CardInstance): Set<Int> =
    players.filter { !mayKnow(inst, it.index) }.mapTo(linkedSetOf()) { it.index }

/**
 * 名前を伏せるときの呼び名。どこにある、誰のカードかだけを書く。
 * 「Bの手札のカード」「Bのデッキのカード」「Bの裏側のカード」。どこにも無ければ「カード」。
 */
fun GameState.hiddenLabel(inst: CardInstance): String {
    val loc = locationOf(inst) ?: return "カード"
    val where = when (loc.zone) {
        ZoneType.HAND -> "手札のカード"
        ZoneType.DECK -> "デッキのカード"
        else -> "裏側のカード"
    }
    return "${loc.player.name}の$where"
}

/** プレイヤー [viewerIndex] に見せる呼び名。知ってよければ「名前」、だめなら [hiddenLabel]。 */
fun GameState.nameFor(inst: CardInstance, viewerIndex: Int): String =
    if (mayKnow(inst, viewerIndex)) "「${inst.card.name}」" else hiddenLabel(inst)

/** 両方のプレイヤーが読む文（ログ・字幕）での呼び名。 */
fun GameState.publicName(inst: CardInstance): String =
    if (isPublic(inst)) "「${inst.card.name}」" else hiddenLabel(inst)
