package android.view

/** 振動は鳴らさず、SfxLog に記録する。 */
open class View {
    /** 画面を点けたままにするか。値を持つだけ。 */
    var keepScreenOn: Boolean = false

    fun performHapticFeedback(feedbackConstant: Int): Boolean {
        android.media.SfxLog.add("haptic " + (HapticFeedbackConstants.NAMES[feedbackConstant] ?: feedbackConstant))
        return true
    }
}

object HapticFeedbackConstants {
    const val LONG_PRESS: Int = 0
    const val VIRTUAL_KEY: Int = 1
    const val KEYBOARD_TAP: Int = 3
    const val CLOCK_TICK: Int = 4
    const val CONTEXT_CLICK: Int = 6
    const val CONFIRM: Int = 16
    const val REJECT: Int = 17
    val NAMES = mapOf(
        0 to "LONG_PRESS", 1 to "VIRTUAL_KEY", 3 to "KEYBOARD_TAP", 4 to "CLOCK_TICK",
        6 to "CONTEXT_CLICK", 16 to "CONFIRM", 17 to "REJECT"
    )
}
