package androidx.activity.compose

import androidx.activity.result.contract.ResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

class Launcher<I> {
    fun launch(input: I) = Unit
}

@Composable
@Suppress("UNUSED_PARAMETER")
fun <I, O> rememberLauncherForActivityResult(
    contract: ResultContract<I, O>,
    onResult: (O) -> Unit
): Launcher<I> = remember { Launcher() }

/**
 * 端末の「戻る」の受け手の一覧。場面から [press] を呼ぶと、端末の「戻る」を押したことになる。
 *
 * Android と同じく、後から登録された受け手が先に受け、無効（enabled = false）のものは飛ばす。
 * 画面から外れた受け手は一覧からも外れる。
 */
object BackPresses {
    class Handler(var enabled: Boolean, var onBack: () -> Unit)

    private val handlers = mutableListOf<Handler>()

    internal fun add(handler: Handler) {
        handlers += handler
    }

    internal fun remove(handler: Handler) {
        handlers -= handler
    }

    /** 「戻る」を押す。受け手がいれば true。誰も受けなければ false（Android ならアプリが閉じる）。 */
    fun press(): Boolean {
        val handler = handlers.lastOrNull { it.enabled } ?: return false
        handler.onBack()
        return true
    }

    /** いま登録されている受け手の数（有効・無効とも）。 */
    val count: Int get() = handlers.size
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val handler = remember { BackPresses.Handler(enabled, onBack) }
    // 有効かどうかと中身は毎回いまのものに合わせる。登録の順番は最初に画面へ出たときのまま。
    SideEffect {
        handler.enabled = enabled
        handler.onBack = onBack
    }
    DisposableEffect(Unit) {
        BackPresses.add(handler)
        onDispose { BackPresses.remove(handler) }
    }
}
