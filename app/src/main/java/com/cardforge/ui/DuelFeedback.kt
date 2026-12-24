package com.cardforge.ui

import androidx.compose.ui.graphics.Color
import com.cardforge.audio.Sfx
import com.cardforge.game.BoardSignal
import com.cardforge.game.BoardSignalKind
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.Accent
import com.cardforge.ui.theme.Boost
import com.cardforge.ui.theme.Danger
import com.cardforge.ui.theme.Gold

/** 出来事ごとの色。短い字幕の色に使う。 */
fun signalColor(kind: BoardSignalKind): Color = when (kind) {
    BoardSignalKind.DESTROYED, BoardSignalKind.DAMAGE, BoardSignalKind.ATTACK,
    BoardSignalKind.STRIKE, BoardSignalKind.NEGATED -> Danger

    // 回復と、手札にカードが加わること（得たもの）。演出の色と同じ。
    BoardSignalKind.RECOVER, BoardSignalKind.ADDED_TO_HAND -> Boost
    BoardSignalKind.BANISHED, BoardSignalKind.SENT_TO_GRAVEYARD, BoardSignalKind.TURN_START,
    BoardSignalKind.FLIPPED -> Gold

    else -> Accent
}

// ---------------------------------------------------------------------------
// 盤面の出来事 → 音と振動
//
// 音は演出の「始まり」と「山場」（攻撃が当たる瞬間など）の2か所で出す。
// どちらも DuelFx が画面のコマを数えて知らせるので、絵とずれない。
// ---------------------------------------------------------------------------

/** 鳴らす音と、その高さの倍率（1.0 が元の高さ）。 */
class SoundCue(val sfx: Sfx, val rate: Float = 1f)

/** ダメージを「大きい」として扱うか。盤面を揺らす大きさか、とどめの一撃。音・振動・絵（[DuelFx.boardShake]）で同じ。 */
internal fun isBigHit(signal: BoardSignal): Boolean {
    val lethal = signal.lifeBefore?.let { it - signal.amount <= 0 } ?: false
    return signal.amount >= DuelFx.BIG_HIT || lethal
}

/** 召喚の音の高さ。両方のプレイヤーが知ってよいカードのレベルでだけ変える（決定14）。 */
private fun summonRate(signal: BoardSignal): Float {
    val card = signal.card ?: return 1f
    if (signal.cardHiddenFrom.isNotEmpty()) return 1f
    val level = card.card.level
    return when {
        level >= 7 -> 0.89f
        level >= 5 -> 0.94f
        else -> 1f
    }
}

/**
 * 演出が始まる瞬間に鳴らす音。無ければ null。
 *
 * [viewer] は「自分」の側のプレイヤー（AI 戦では人間）。2人で1台を使うときは null を渡す
 * （どちらの番も「自分の番」の音にし、振動も両方に同じように返す）。
 */
fun startSoundOf(signal: BoardSignal, viewer: Int?): SoundCue? = when (signal.kind) {
    BoardSignalKind.TURN_START ->
        SoundCue(if (viewer == null || signal.playerIndex == viewer) Sfx.TURN_MINE else Sfx.TURN_OPP)

    // 大きなモンスターほど、降りる音を少し低くする（★5・6 と ★7 以上）。裏側で出されたカードは、中身が
    // 音の高さから分からないよう、いつも元の高さで鳴らす。
    BoardSignalKind.SUMMONED -> SoundCue(Sfx.SUMMON, rate = summonRate(signal))
    BoardSignalKind.ACTIVATED ->
        SoundCue(if (signal.card?.card?.kind == CardKind.TRAP) Sfx.ACTIVATE_TRAP else Sfx.ACTIVATE)

    // 振りかぶる音（攻撃の宣言）。当たる音は、当たった瞬間の STRIKE で鳴らす。
    BoardSignalKind.ATTACK -> SoundCue(Sfx.ATTACK_SWING)
    BoardSignalKind.TARGETED -> SoundCue(Sfx.TARGET)
    BoardSignalKind.DESTROYED -> SoundCue(Sfx.DESTROY)
    BoardSignalKind.SENT_TO_GRAVEYARD -> SoundCue(Sfx.GRAVEYARD)
    BoardSignalKind.BANISHED -> SoundCue(Sfx.BANISH)
    BoardSignalKind.RETURNED -> SoundCue(Sfx.RETURN)
    BoardSignalKind.VANISHED -> SoundCue(Sfx.VANISH)
    BoardSignalKind.DAMAGE -> SoundCue(if (isBigHit(signal)) Sfx.DAMAGE_BIG else Sfx.DAMAGE)
    BoardSignalKind.RECOVER -> SoundCue(Sfx.RECOVER)
    BoardSignalKind.DRAW -> SoundCue(Sfx.DRAW)
    BoardSignalKind.SET -> SoundCue(Sfx.SET)
    BoardSignalKind.FLIPPED -> SoundCue(Sfx.FLIP)
    // 攻撃が当たった瞬間そのものの合図。当たる音はここだけで鳴らす（ATTACK の山場では鳴らさない）。
    // 応答で無効にされた攻撃は STRIKE が来ないので、当たる音もしない。
    BoardSignalKind.STRIKE -> SoundCue(Sfx.ATTACK_HIT)
    BoardSignalKind.NEGATED -> SoundCue(Sfx.NEGATE)
    // ドローと同じ紙の音を少し高くして、「引いた」のではなく「加えた」と聞き分けられるようにする。
    BoardSignalKind.ADDED_TO_HAND -> SoundCue(Sfx.DRAW, rate = 1.15f)
}

/** 演出の始まりに合わせる振動。無ければ null。手応えのある出来事にだけ付ける。 */
fun startHapticOf(signal: BoardSignal, viewer: Int?): Haptic? {
    val mine = viewer == null || signal.playerIndex == viewer
    return when (signal.kind) {
        BoardSignalKind.DESTROYED -> Haptic.TAP
        BoardSignalKind.DAMAGE -> when {
            isBigHit(signal) -> Haptic.HEAVY
            mine -> Haptic.TAP
            else -> Haptic.TICK
        }

        BoardSignalKind.TURN_START -> if (mine) Haptic.TICK else null
        BoardSignalKind.STRIKE -> Haptic.TAP
        BoardSignalKind.NEGATED -> Haptic.TICK
        else -> null
    }
}

/**
 * 演出の山場で鳴らす音。無ければ null。
 *
 * 攻撃が当たる音は、エンジンが当たった瞬間に出す STRIKE の始まりで鳴らす（[startSoundOf]）。
 * ATTACK（宣言）の山場では鳴らさない。両方で鳴らすと、1回の攻撃で当たる音が2度求められる。
 */
@Suppress("UNUSED_PARAMETER")
fun cueSoundOf(signal: BoardSignal): SoundCue? = null

/** 演出の山場に合わせる振動。無ければ null。当たった手応えは STRIKE の始まり（[startHapticOf]）。 */
fun cueHapticOf(signal: BoardSignal): Haptic? = when (signal.kind) {
    // 召喚されたカードが場に降りる瞬間。
    BoardSignalKind.SUMMONED -> Haptic.TICK
    else -> null
}

/** 演出の始まりの音と振動を出す。DuelFx.run の onStart から呼ぶ。 */
fun Feedback.signalStarted(signal: BoardSignal, viewer: Int?) {
    startSoundOf(signal, viewer)?.let { sound(it.sfx, rate = it.rate) }
    startHapticOf(signal, viewer)?.let { haptic(it) }
}

/** 演出の山場の音と振動を出す。DuelFx.run の onCue から呼ぶ。 */
fun Feedback.signalPeaked(signal: BoardSignal) {
    cueSoundOf(signal)?.let { sound(it.sfx, rate = it.rate) }
    cueHapticOf(signal)?.let { haptic(it) }
}
