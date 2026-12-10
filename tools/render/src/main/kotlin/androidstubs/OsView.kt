// 時計・端末の版・振動まわりの置き換え。
package android.os

object SystemClock {
    /** 描画ハーネスの仮想時刻。場面の側でコマごとに進める。 */
    @JvmStatic
    fun uptimeMillis(): Long = android.media.SfxLog.now
}

object Build {
    object VERSION {
        const val SDK_INT: Int = 34
    }
}
