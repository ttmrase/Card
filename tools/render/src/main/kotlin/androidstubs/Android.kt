// Android の API のうち、画面の組み立てに要る分だけの置き換え。描画確認専用。
package android.content

class Context {
    val filesDir: java.io.File =
        java.io.File(System.getProperty("cardforge.files", "files")).apply { mkdirs() }
    val cacheDir: java.io.File =
        java.io.File(System.getProperty("cardforge.cache", "cache")).apply { mkdirs() }
    val contentResolver: ContentResolver = ContentResolver()
    val applicationContext: Context get() = this
}

class ContentResolver {
    fun openInputStream(uri: android.net.Uri): java.io.InputStream? = uri.content?.inputStream()
    fun openOutputStream(uri: android.net.Uri): java.io.OutputStream? = uri.sink
}

/**
 * 場面から、端末のファイル選びの答えを用意する。何も用意しなければ、これまでどおり何も返らない。
 *
 * - [nextOpen] に中身を入れておくと、次の「ファイルを開く」（OpenDocument）がそのファイルを返す（1回きり）。
 * - [acceptCreate] を true にしておくと、「保存先を選ぶ」（CreateDocument）が書ける先を返し、書かれた中身が [written] に入る。
 */
object FakeFiles {
    var nextOpen: ByteArray? = null
    var acceptCreate: Boolean = false
    val written = mutableListOf<ByteArray>()

    fun reset() {
        nextOpen = null
        acceptCreate = false
        written.clear()
    }

    internal fun answer(contract: Any?): android.net.Uri? = when (contract) {
        is androidx.activity.result.contract.ActivityResultContracts.OpenDocument ->
            nextOpen?.let { bytes -> nextOpen = null; android.net.Uri(content = bytes) }
        is androidx.activity.result.contract.ActivityResultContracts.CreateDocument ->
            if (acceptCreate) {
                android.net.Uri(sink = object : java.io.ByteArrayOutputStream() {
                    override fun close() {
                        written += toByteArray()
                    }
                })
            } else null
        else -> null
    }
}
