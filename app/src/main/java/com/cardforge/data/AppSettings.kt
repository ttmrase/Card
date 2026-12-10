package com.cardforge.data

import kotlinx.serialization.Serializable

/**
 * 端末ごとの好み。カードやデッキとは別のファイル（settings.json）に保存する。
 *
 * 書き出し・取り込みの対象にはしない（好みは人に渡すものではない）。
 * library.json に入れないのは、スイッチ1つのためにカード全部を書き直さないため。
 *
 * どの項目にも既定値を付ける。知らない項目は読み飛ばし、知らない値は既定値に
 * 直すので、古い版の設定も新しい版の設定もそのまま読める。
 */
@Serializable
data class AppSettings(
    /** 効果音を鳴らすか。 */
    val soundOn: Boolean = true,
    /** 効果音の大きさ（0〜1）。端末のメディア音量に掛け合わせる。 */
    val soundVolume: Float = 0.7f,
    /** 振動で手応えを返すか。 */
    val hapticsOn: Boolean = true,
    /** デュエルの演出の速さ。 */
    val fxSpeed: FxSpeed = FxSpeed.NORMAL,
    /** まだ出来ることが残っているとき、ターン終了の前に確かめるか。 */
    val confirmEndTurn: Boolean = true,
    /** 2人で1台を使うとき、手番が替わるたびに画面を渡す確認を挟むか。 */
    val hotseatHandover: Boolean = true,
    /** 前回のデュエルの設定。次に開いたときの初期値にする。 */
    val lastSetup: LastSetup? = null,
    /** カード一覧の並び順。 */
    val cardSort: CardSort = CardSort.NEWEST,
    /** カード一覧を絵の格子で見るか（false なら行の一覧）。 */
    val cardGrid: Boolean = false,
    /** 一度見せた案内の名前。同じ案内を何度も出さないために覚えておく。 */
    val seenHints: Set<String> = emptySet()
) {
    /** 手で書き換えられたファイルなどの、範囲の外の値を直す。 */
    fun sanitized(): AppSettings {
        val volume = if (soundVolume.isNaN()) 0.7f else soundVolume.coerceIn(0f, 1f)
        return if (volume == soundVolume) this else copy(soundVolume = volume)
    }
}

/** 演出の速さ。[factor] は標準に対する倍率（大きいほど速い）。 */
@Serializable
enum class FxSpeed(val factor: Float, val label: String) {
    NORMAL(1f, "標準"),
    FAST(1.6f, "速い"),
    FASTEST(2.5f, "最速")
}

/** カード一覧の並び順。 */
@Serializable
enum class CardSort(val label: String) {
    NEWEST("新しい順"),
    OLDEST("古い順"),
    NAME("名前"),
    LEVEL("レベル"),
    ATK("攻撃力"),
    KIND("種類")
}

/** デュエルの設定画面で最後に選んだ内容。 */
@Serializable
data class LastSetup(
    val versusAi: Boolean = true,
    /** 先攻のプレイヤー。null なら毎回ランダム。 */
    val firstPlayer: Int? = 0,
    val deckAId: String? = null,
    val deckBId: String? = null,
    val nameA: String = "",
    val nameB: String = ""
)
