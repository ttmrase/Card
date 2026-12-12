package com.cardforge.game

import kotlin.math.roundToLong

// ===========================================================================
// CPU のターンの間（duel-ux-16、duel-fx-05、y1 の依頼「AI の間も演出の速さに合わせる」）
//
// CPU は1手打つたびに、画面の演出が追いつくのを待ち（pacer）、そのあと少しだけ間を置く。
// 何を待ち、どれだけ置くかは、ここの1つの関数（[AiPacing.pauseAfter]）だけで決める：
// - 画面に何も起きなかった手（召喚できるモンスターがいなかった、など）のあとは、待たず、間も置かない。
// - 何か起きた手のあとは、手の種類ごとの割合 × 基本の間 ÷ 演出の速さ。負にはならず、基本の間の2倍を超えない。
//   基本の間 350ms なら、設定の「最速」でもいちばん短い間は 56ms（0 にはならない）。
// ===========================================================================

/** CPU の1手の種類。手ごとに、見届けるための間の割合（[weight]）が違う。 */
enum class AiStep(val weight: Float) {
    /** ターンの始まり（ターンの帯とドローを見届ける）。 */
    TURN_START(1f),

    /** カードの発動。効果の中身を読む時間を取る。 */
    ACTIVATE(1f),

    /** 通常召喚・セット。 */
    SUMMON(0.7f),

    /** フェイズを進めただけ（フェイズの表示が変わる）。 */
    PHASE(0.4f),

    /** 攻撃。 */
    ATTACK(0.8f),

    /** ターンの終わりの魔法・罠のセット（とバトルフェイズを終えること）。 */
    SET_CARDS(0.5f)
}

/**
 * CPU が1手打った結果、画面に見えたこと。[signals] はその手で積まれた合図の数、
 * [phaseChanged] はフェイズかターンが変わったか（フェイズの表示が変わる）。
 */
data class AiStepOutcome(
    val step: AiStep,
    val signals: Int,
    val phaseChanged: Boolean
) {
    /** 画面に何か起きたか。起きていなければ、見届けるものは無い。 */
    val visible: Boolean get() = signals > 0 || phaseChanged
}

object AiPacing {
    /** 演出の速さとして受け付けるいちばん遅い値（DuelFx と同じ）。これより遅くしても間は伸びない。 */
    private const val SLOWEST = 0.25f

    /**
     * 演出の速さの倍率を、使える値にする。NaN と 0 以下は等倍、遅すぎる値は [SLOWEST]。
     * 速い側は上限を設けない（テストは大きな倍率で間を 0 にする。無限大なら間は 0）。
     */
    fun sanitizedSpeed(speed: Float): Float =
        if (speed.isNaN() || speed <= 0f) 1f else speed.coerceAtLeast(SLOWEST)

    /** その手のあと、画面の演出が追いつくのを待つか。何も起きなかった手のあとは待たない。 */
    fun waitsForPresentation(outcome: AiStepOutcome): Boolean = outcome.visible

    /**
     * その手のあと、演出が追いついてからさらに置く間（ミリ秒）。
     *
     * 何も起きなかった手、または [baseMillis] が 0 以下（テスト）なら 0。そうでなければ
     * `baseMillis × 手の割合 ÷ 演出の速さ` を四捨五入し、0 以上 `baseMillis × 2` 以下にしたもの。
     * [speed] は設定の「演出の速さ」の倍率（FxSpeed.factor）。
     */
    fun pauseAfter(outcome: AiStepOutcome, baseMillis: Long, speed: Float): Long {
        if (!outcome.visible || baseMillis <= 0) return 0
        val raw = (baseMillis * outcome.step.weight / sanitizedSpeed(speed)).roundToLong()
        return raw.coerceIn(0, baseMillis * 2)
    }
}
