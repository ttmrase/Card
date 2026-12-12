package com.cardforge.data

import com.cardforge.model.Deck
import com.cardforge.model.Library

// ---------------------------------------------------------------------------
// デュエルの設定画面の初期値（前回の設定 lastSetup を、いまのライブラリで確かめたもの、lib-09）と、
// プレイヤーの名前（lib-21）。
// ---------------------------------------------------------------------------

/**
 * デュエルの設定画面で、最初に選ばれている内容。
 * [deckA] / [deckB] はデュエルに使えるデッキ（[duelReadyDecks]）のどれかで、使えるデッキが1つも無ければ null。
 * [nameA] / [nameB] は前回の設定に入っていた名前のまま（空なら既定の名前を使う。[DuelNames.resolve]）。
 */
data class SetupChoice(
    val versusAi: Boolean,
    /** 先攻。0 = プレイヤー1（自分）、1 = 相手、null = ランダム。 */
    val firstPlayer: Int?,
    val deckA: Deck?,
    val deckB: Deck?,
    val nameA: String = "",
    val nameB: String = ""
) {
    /** この内容でデュエルを始めたときに、次回のために覚えておく形。 */
    fun toLastSetup(): LastSetup = LastSetup(
        versusAi = versusAi,
        firstPlayer = firstPlayer,
        deckAId = deckA?.id,
        deckBId = deckB?.id,
        nameA = nameA,
        nameB = nameB
    )
}

/**
 * 前回の設定 [last] を、いまのライブラリで確かめた初期値。
 *
 * - 前回のデッキが消された・デュエルに使えなくなった（枚数が減った、トークンが入った など）なら、
 *   デュエルに使える最初のデッキにする（2人とも同じ決まり）。使えるデッキが無ければ null。
 * - 対戦形式・先攻はそのまま（先攻は 0 / 1 / ランダムのどれか。それ以外は AppSettings.sanitized が 0 に直してある）。
 * - 前回の設定が無ければ、AI と対戦・自分が先攻・最初のデッキ（これまでの初期値と同じ）。
 */
fun Library.resolveSetup(last: LastSetup?): SetupChoice {
    val ready = duelReadyDecks()
    val setup = last ?: LastSetup()
    fun pick(id: String?): Deck? = ready.firstOrNull { it.id == id } ?: ready.firstOrNull()
    val first = setup.firstPlayer?.takeIf { it in 0..1 }
    return SetupChoice(
        versusAi = setup.versusAi,
        firstPlayer = if (setup.firstPlayer == null) null else first ?: 0,
        deckA = pick(setup.deckAId),
        deckB = pick(setup.deckBId),
        nameA = setup.nameA,
        nameB = setup.nameB
    )
}

/**
 * デュエルでのプレイヤーの名前。
 *
 * 2人で交代するときの既定は「1P」「2P」。以前の「プレイヤー1」「プレイヤー2」は、デュエル画面の名前の欄
 * （LP の横、5文字ほど）で「プレイヤー」まで切れ、頭文字の丸も2人とも「プ」で、どちらの番か見分けられなかった（lib-21）。
 * 短く、頭の1文字（丸の中に出る）が違う名前にする。AI との対戦は「あなた」「AI」のまま。
 */
object DuelNames {
    const val YOU = "あなた"
    const val AI = "AI"
    const val PLAYER_1 = "1P"
    const val PLAYER_2 = "2P"

    /** 名前の長さの上限（文字）。デュエル画面の名前の欄に収まるように。 */
    const val MAX_LENGTH = 8

    /** 名前を入れていないときの名前（プレイヤー1, プレイヤー2 の順）。 */
    fun defaults(versusAi: Boolean): Pair<String, String> =
        if (versusAi) YOU to AI else PLAYER_1 to PLAYER_2

    /**
     * 入れた名前 [nameA] / [nameB] からデュエルで使う名前を決める。
     * 前後の空白（全角も）と改行を除き、[MAX_LENGTH] 文字で切る。空なら既定の名前。
     * 2人が同じ名前（全角・半角、大文字・小文字、かなの違いも同じに見る）なら、2人目に「2」を付けて見分けられるようにする。
     */
    fun resolve(versusAi: Boolean, nameA: String = "", nameB: String = ""): Pair<String, String> {
        val (defaultA, defaultB) = defaults(versusAi)
        val a = clean(nameA).ifEmpty { defaultA }
        val b = clean(nameB).ifEmpty { defaultB }
        if (searchKey(a) != searchKey(b)) return a to b
        // 同じ名前: 2人目の終わりに番号を付ける（長さの上限に収まるよう、名前の方を詰める）。
        var n = 2
        while (true) {
            val suffix = n.toString()
            val candidate = b.codePointPrefix(MAX_LENGTH - suffix.length) + suffix
            if (searchKey(a) != searchKey(candidate)) return a to candidate
            n++
        }
    }

    /** 前後の空白・改行を除き、途中の空白の続きは1つにまとめ、[MAX_LENGTH] 文字で切る。 */
    fun clean(name: String): String =
        name.replace(Regex("[\\s\\u3000]+"), " ").trim().codePointPrefix(MAX_LENGTH).trim()

    /** 先頭から [count] 文字（サロゲートペアを分けない）。 */
    private fun String.codePointPrefix(count: Int): String {
        if (codePointCount(0, length) <= count) return this
        return substring(0, offsetByCodePoints(0, count))
    }
}
