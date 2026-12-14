package com.cardforge.data

import com.cardforge.model.MasterData

// ===========================================================================
// 取り込みの下見の画面のための計算（何も書かない）。
//
// 下見（ImportPlan）と、画面で選んだ扱い（ImportChoices）から、「この内容で取り込むと何が起きるか」を出す。
// 中身は本番の取り込みと同じ mergeImport を、イラストを書かずに通したもの。数え方を画面でもう一度書かない。
// ===========================================================================

/**
 * 選んだ扱いで取り込んだら、どうなるか。
 *
 * [summary] は取り込んだ後に出る内訳と同じもの（[ImportSummary]。イラストは全部書けたものとして数える）。
 * [deckNotes] は、取り込むデッキに「取り込まない」と選んだカードが入っているときの知らせ（そのカードは、取り込んだデッキに入らない）。
 */
data class ImportOutcome(
    val summary: ImportSummary,
    val deckNotes: List<String>
) {
    /** この内容で取り込むと、手元の何かが変わるか。変わらなければ「取り込む」を押させない。 */
    val changesSomething: Boolean get() = summary.changedLibrary

    /**
     * これから起きることの1行。
     * 例: 「新しいカード3枚・上書きするカード2枚・別の名前で足すカード1枚・新しいデッキ1個を取り込みます。」
     * 何も変わらなければ 「この内容では、何も変わりません。」
     */
    val line: String
        get() {
            val parts = mutableListOf<String>()
            if (summary.addedCards > 0) parts += "新しいカード${summary.addedCards}枚"
            if (summary.updatedCards > 0) parts += "上書きするカード${summary.updatedCards}枚"
            if (summary.keptBothCards > 0) parts += "別の名前で足すカード${summary.keptBothCards}枚"
            if (summary.addedDecks > 0) parts += "新しいデッキ${summary.addedDecks}個"
            if (summary.overwrittenDecks > 0) parts += "上書きするデッキ${summary.overwrittenDecks}個"
            if (summary.addedMasterEntries > 0) parts += "新しい属性・種族など${summary.addedMasterEntries}個"
            return if (parts.isEmpty()) "この内容では、何も変わりません。" else parts.joinToString("・") + "を取り込みます。"
        }
}

/**
 * 下見を、扱い [choices] で取り込んだらどうなるか。何も書かない（ライブラリも、イラストのファイルも）。
 * 例: `val outcome = remember(plan, choices) { plan.outcome(choices) }` → `outcome.line` をボタンの上に出す。
 */
fun ImportPlan.outcome(choices: ImportChoices): ImportOutcome {
    // イラストは、書くはずのものが全部書けたことにする（書けなかったときの取りやめは、本番の取り込みが知らせる）。
    val written = imageKeysToWrite(choices).associateWith { it }
    val merged = mergeImport(base, this, choices, written)
    val after = merged.library
    val known = after.cards.mapTo(HashSet()) { it.id }
    val notes = decks.mapNotNull { item ->
        val deck = item.incoming
        val taken = choices.deckSelected(deck.id) && when (item.status) {
            ImportStatus.NEW -> true
            ImportStatus.SAME -> false
            ImportStatus.CONFLICT -> choices.forDeck(deck.id) != ConflictChoice.SKIP
        }
        if (!taken) return@mapNotNull null
        // 取り込んだ後のライブラリに無いカード＝「取り込まない」と選んだ新しいカード。上書きになるカードは、飛ばしても
        // 両方残しても、同じ ID の手元のカードがあるので、デッキには何かが入る。
        val left = deck.cardIds.count { it !in known }
        if (left == 0) null
        else "デッキ「${deck.name}」の${left}枚は、取り込まないカードなので入りません。"
    }
    return ImportOutcome(merged.summary, notes)
}

/**
 * 取り込んだ後の属性・種族・カテゴリ・カウンター（手元のものに、ファイルから足すものを加えたもの）。
 * 下見の画面で、ファイルのカード（[CardImport.incoming]。ID は貼り替え済み）の絵や要約を出すときの名前の引き先にする。
 */
val ImportPlan.masterAfter: MasterData
    get() {
        fun added(kind: MasterKind) = master.filter { it.kind == kind }.mapNotNull { it.addedAs }
        val m = base.master
        return MasterData(
            attributes = m.attributes + added(MasterKind.ATTRIBUTE),
            races = m.races + added(MasterKind.RACE),
            categories = m.categories + added(MasterKind.CATEGORY),
            counters = m.counters + added(MasterKind.COUNTER)
        )
    }
