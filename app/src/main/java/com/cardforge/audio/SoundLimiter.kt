package com.cardforge.audio

/**
 * いつ・どの音を・どの大きさで鳴らすかを決める。
 *
 * 出来事が立て続けに起きると、同じ音が重なって濁ったり、うるさくなったりする。
 * ここで間引きと音量の調整をまとめて行う。時計を外から渡すので、
 * 端末なしで JVM のテストから確かめられる。
 */
class SoundLimiter(private val now: () -> Long) {

    /** 鳴らすときの音量（0〜1）と、高さの倍率（1.0 が元の高さ）。 */
    class Play(val volume: Float, val rate: Float)

    private val lastAt = LongArray(Sfx.entries.size) { Long.MIN_VALUE / 2 }
    private val streak = IntArray(Sfx.entries.size)
    private val recent = ArrayDeque<Long>()
    private var quietUntil = Long.MIN_VALUE / 2

    /** [sfx] を鳴らしてよければ鳴らし方を返す。間引くなら null。 */
    fun request(sfx: Sfx): Play? {
        val t = now()
        // 次のデュエルが始まったら、決着の静けさは終わり。
        // 結果の画面ですぐ「もう一度」を押しても、最初のターンの音が消えないようにする。
        if (sfx == Sfx.TURN_MINE || sfx == Sfx.TURN_OPP || sfx == Sfx.DUEL_START) quietUntil = Long.MIN_VALUE / 2
        // 決着の音のあいだは、盤面の残りの音を止める（操作の音は通す）。
        if (t < quietUntil && t >= quietUntil - FINALE_MS && sfx.group == Sfx.Group.DUEL) return null

        val i = sfx.ordinal
        // 時計が巻き戻ったとき（端末の再起動をまたいだ値など）は、初めて鳴らすものとして扱う。
        val since = (t - lastAt[i]).let { if (it < 0) Long.MAX_VALUE else it }
        if (since < sfx.minGapMs) return null

        // 全体の混み具合。直近 WINDOW_MS に始めた音が多いときは、脇役を落とす。
        while (recent.isNotEmpty() && (t - recent.first() > WINDOW_MS || recent.first() > t)) recent.removeFirst()
        if (recent.size >= BUSY && sfx.priority < KEEP_PRIORITY) return null
        if (recent.size >= FULL && sfx.priority < TOP_PRIORITY) return null

        // 同じ音が続くときは、少しずつ小さくし、高さを少し上げて機械的に聞こえないようにする。
        streak[i] = if (since < STREAK_MS) streak[i] + 1 else 0
        val n = streak[i]
        val volume = maxOf(MIN_VOLUME, 1f - STEP_VOLUME * n)
        val rate = if (sfx.tier == Sfx.Tier.MINOR || sfx.tier == Sfx.Tier.UI) 1f + STEP_RATE * minOf(n, 5) else 1f

        lastAt[i] = t
        recent.addLast(t)
        if (sfx == Sfx.VICTORY || sfx == Sfx.DEFEAT) quietUntil = t + FINALE_MS
        return Play(volume, rate)
    }

    companion object {
        const val WINDOW_MS = 400L
        const val BUSY = 5
        const val FULL = 8
        const val KEEP_PRIORITY = 5
        const val TOP_PRIORITY = 8
        const val STREAK_MS = 600L
        const val STEP_VOLUME = 0.12f
        const val MIN_VOLUME = 0.5f
        const val STEP_RATE = 0.035f
        const val FINALE_MS = 1300L
    }
}
