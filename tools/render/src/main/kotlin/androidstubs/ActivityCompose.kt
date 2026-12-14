package androidx.activity.compose

import androidx.activity.result.contract.ResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * 「ファイルを選ぶ」「保存先を選ぶ」の呼び出し口。ふだんは何も返さない（選ぶ画面を開いたまま、という扱い）。
 * 場面が [android.content.FakeFiles] に中身を用意しておくと、その場で「選ばれた」ことにして結果を返す
 * （取り込み・書き出しの流れを、本物の画面を通して確かめるため）。
 */
class Launcher<I>(private val respond: (I) -> Unit = {}) {
    fun launch(input: I) = respond(input)
}

@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ResultContract<I, O>,
    onResult: (O) -> Unit
): Launcher<I> {
    // 結果の受け手は組み直しのたびに新しくなるので、いちばん新しいものを呼ぶ。
    val latest = androidx.compose.runtime.rememberUpdatedState(onResult)
    return remember {
        Launcher {
            @Suppress("UNCHECKED_CAST")
            val uri = android.content.FakeFiles.answer(contract) as O?
            if (uri != null) latest.value(uri)
        }
    }
}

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
