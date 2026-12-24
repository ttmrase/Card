package com.cardforge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 一覧の行の鍵（[rowKey]）。取り込んだファイルの ID は、どんな文字でもそのまま手元に入るので、ID だけを鍵にすると、
 * 一覧の固定の項目の鍵（「#end」など）と重なって、一覧が例外を投げる（レビュー RX-1）。
 * 画面そのものは、描画ハーネスの場面 lib-hostile-ids・effects-hostile-ids が見張る。
 */
class RowKeyTest {
    /** 一覧・シートが固定の項目に付けている鍵（と、以前の行の鍵の形）。 */
    private val fixedKeys = listOf(
        "#filters", "#result", "#tokens", "#empty", "#end", "#overview", "#bar", "#failed", "#about", "#intro", "#head",
        "#decks", "#cards", "#summary", "#note-0", "#conflict-head", "#conflict-all", "#new-head", "#deck-conflict-head",
        "#deck-new-head", "#effects", "#master", "#same", "#same-head"
    )

    @Test
    fun `a row key is never a fixed item key, whatever the id is`() {
        val ids = fixedKeys + listOf("", "#", "card:#end", "deck:#end", "effect:0", "card-#end")
        for (kind in listOf("card", "deck", "entry", "effect")) {
            for (id in ids) assertFalse("$kind / $id", rowKey(kind, id) in fixedKeys)
        }
    }

    @Test
    fun `rows of different kinds with the same id get different keys`() {
        val keys = listOf("card", "deck", "entry", "effect").map { rowKey(it, "#end") }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `rows of one kind keep distinct keys for distinct ids`() {
        // 「種類:」の後ろは ID そのまま（縮めたり、文字を替えたりしない）ので、違う ID が同じ鍵になることは無い。
        val ids = listOf("a", "a:", ":a", "a:a", "card:a", "#end", " #end", "#END")
        assertEquals(ids.size, ids.map { rowKey("card", it) }.toSet().size)
    }
}
