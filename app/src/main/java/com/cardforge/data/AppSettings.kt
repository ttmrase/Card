package com.cardforge.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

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
    /**
     * 2人で1台の「厳しい窓」：相手が選べたかもしれないところでは、選べるものが無くても端末を渡す（覆いから何も分から
     * ない代わりに、渡す回数が増える）。切なら、相手が本当に選べるときだけ渡す。
     */
    val hotseatStrictWindows: Boolean = false,
    /** 前回のデュエルの設定。次に開いたときの初期値にする。 */
    val lastSetup: LastSetup? = null,
    /** カード一覧の並び順。 */
    val cardSort: CardSort = CardSort.NEWEST,
    /** カード一覧を絵の格子で見るか（false なら行の一覧）。 */
    val cardGrid: Boolean = false,
    /** 一度見せた案内の名前。同じ案内を何度も出さないために覚えておく。 */
    val seenHints: Set<String> = emptySet(),
    /**
     * AI 戦の CPU の読み。既定は「ふつう」。この項目の無い古い設定も、知らない値も「ふつう」で読む。
     * 調整値への当て方は ui/DuelController.kt の `CpuReading.applyTo`（段ごとの中身は game/CpuProduct.kt）。
     */
    val cpuReading: CpuReading = CpuReading.NORMAL
) {
    /** 手で書き換えられたファイルなどの、範囲の外の値を直す。 */
    fun sanitized(): AppSettings {
        val volume = if (soundVolume.isNaN()) 0.7f else soundVolume.coerceIn(0f, 1f)
        // 先攻は 0 か 1、決めないなら null。それ以外を残すと、人の並びを番号で引く画面が落ちる。
        val setup = lastSetup?.let { s ->
            val first = s.firstPlayer
            if (first == null || first in 0..1) s else s.copy(firstPlayer = LastSetup().firstPlayer)
        }
        if (volume == soundVolume && setup === lastSetup) return this
        return copy(soundVolume = volume, lastSetup = setup)
    }
}

/**
 * settings.json の読み書きの形。知らない項目は読み飛ばし、知らない値（後の版で増えた選択肢など）と
 * null は既定値に直す。
 */
private val SettingsFormat = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

/** 設定を settings.json に書く形にする。 */
internal fun encodeSettings(settings: AppSettings): String =
    SettingsFormat.encodeToString(AppSettings.serializer(), settings)

/**
 * settings.json の中身を読む。
 *
 * 読めない項目（型の違う値など）があっても、その項目だけを既定値にして、ほかの項目は残す。
 * 後の版で項目の型を変えたときに、音や振動を切っていた人の設定が全部初期値に戻ったり、
 * 前回のデュエルの設定や、一度見せた案内の記録が消えたりしないようにする。
 * 入れ子の項目（前回のデュエルの設定）も、読める中身だけを残す。
 * JSON として読めない、または全体が { } でなければ、全部を既定値にする。
 */
internal fun decodeSettings(text: String): AppSettings {
    val whole = runCatching { SettingsFormat.parseToJsonElement(text) }.getOrNull() as? JsonObject
        ?: return AppSettings()
    fun decodes(candidate: JsonObject): Boolean =
        runCatching { SettingsFormat.decodeFromJsonElement(AppSettings.serializer(), candidate) }.isSuccess
    val readable = if (decodes(whole)) whole else readableParts(whole, ::decodes)
    return runCatching { SettingsFormat.decodeFromJsonElement(AppSettings.serializer(), readable) }
        .getOrDefault(AppSettings())
        .sanitized()
}

/**
 * [source] の項目のうち、[fits] が受け付けるものだけを残す。1項目ずつ足して確かめる。
 * 値が { } の項目は、丸ごと読めなければ、その中身を同じやり方で選り分ける。
 */
private fun readableParts(source: JsonObject, fits: (JsonObject) -> Boolean): JsonObject {
    var kept = JsonObject(emptyMap())
    for ((key, value) in source) {
        val base = kept
        val withValue = JsonObject(base + (key to value))
        if (fits(withValue)) {
            kept = withValue
            continue
        }
        if (value is JsonObject) {
            val inner = readableParts(value) { part -> fits(JsonObject(base + (key to part))) }
            val withInner = JsonObject(base + (key to inner))
            if (fits(withInner)) kept = withInner
        }
    }
    return kept
}

/** 演出の速さ。[factor] は標準に対する倍率（大きいほど速い）。 */
@Serializable
enum class FxSpeed(val factor: Float, val label: String) {
    NORMAL(1f, "標準"),
    FAST(1.6f, "速い"),
    FASTEST(2.5f, "最速")
}

/**
 * AI 戦の CPU の読み（[AppSettings.cpuReading]）。3つの段：[FAST] は深く読まない CPU、[NORMAL]（既定）はターンの山場を先まで
 * 読む CPU、[BATTLE] はもっと読むための段（いまは [NORMAL] と同じ CPU：測った候補のどれも決まりを満たさなかった）。どの段が
 * 何を読むかは game/CpuProduct.kt（READING_FAST・READING_NORMAL・READING_DEEP）。
 *
 * 保存するのは名前なので、名前は替えない：版 1.2 が書いた "NORMAL" は「ふつう」、"BATTLE"（そのころの「攻撃を先まで読む（実験）」）は
 * 「じっくり」として読む。[FAST] はこの版で足した名前（版 1.2 はこの名前を知らないので「ふつう」で読む）。並びは設定の画面の並び。
 */
@Serializable
enum class CpuReading(val label: String) {
    FAST("はやい"),
    NORMAL("ふつう"),
    BATTLE("じっくり")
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
