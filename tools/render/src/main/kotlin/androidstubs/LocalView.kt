package androidx.compose.ui.platform

import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/** Android では画面の土台の View。ここでは振動の記録と keepScreenOn の値を持つだけのもの。 */
val LocalView = staticCompositionLocalOf { View() }
