package android.media

object AudioManager {
    const val STREAM_MUSIC: Int = 3
}

class ToneGenerator(streamType: Int, volume: Int) {
    fun startTone(toneType: Int, durationMs: Int): Boolean = true
    fun release() = Unit

    companion object {
        const val TONE_CDMA_ABBR_ALERT: Int = 97
        const val TONE_CDMA_HIGH_L: Int = 49
        const val TONE_CDMA_HIGH_SS: Int = 40
        const val TONE_CDMA_LOW_L: Int = 51
        const val TONE_CDMA_LOW_SS: Int = 42
        const val TONE_CDMA_MED_L: Int = 50
        const val TONE_CDMA_MED_SS: Int = 41
        const val TONE_PROP_ACK: Int = 26
        const val TONE_PROP_BEEP: Int = 24
    }
}
