// Android の API のうち、画面の組み立てに要る分だけの置き換え。描画確認専用。
package android.content

class Context {
    val filesDir: java.io.File =
        java.io.File(System.getProperty("cardforge.files", "files")).apply { mkdirs() }
    val cacheDir: java.io.File =
        java.io.File(System.getProperty("cardforge.cache", "cache")).apply { mkdirs() }
    val contentResolver: ContentResolver = ContentResolver()
    val applicationContext: Context get() = this

    /** 共有などで、ほかの画面を開く。描画確認では、渡した文を [FakeShare] に控えるだけ。 */
    fun startActivity(intent: Intent) = FakeShare.start(intent)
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

/**
 * 「共有」（ほかのアプリへ文を渡す）の置き換え。渡そうとした文は [FakeShare.texts] に入る（場面が、何を渡したかを確かめる）。
 * [FakeShare.fail] を true にすると、共有先を開けなかったことにする。
 */
class Intent(val action: String? = null) {
    var type: String? = null
    private val extras = HashMap<String, Any?>()

    fun putExtra(name: String, value: String?): Intent {
        extras[name] = value
        return this
    }

    internal fun putExtra(name: String, value: Intent): Intent {
        extras[name] = value
        return this
    }

    fun getStringExtra(name: String): String? = extras[name] as? String

    internal fun inner(): Intent? = extras[EXTRA_INTENT] as? Intent

    companion object {
        const val ACTION_SEND = "android.intent.action.SEND"
        const val ACTION_CHOOSER = "android.intent.action.CHOOSER"
        const val EXTRA_TEXT = "android.intent.extra.TEXT"
        const val EXTRA_INTENT = "android.intent.extra.INTENT"
        const val EXTRA_TITLE = "android.intent.extra.TITLE"

        fun createChooser(target: Intent, title: CharSequence?): Intent =
            Intent(ACTION_CHOOSER).putExtra(EXTRA_INTENT, target).putExtra(EXTRA_TITLE, title?.toString())
    }
}

object FakeShare {
    /** 共有に渡された文（古い順）。 */
    val texts = mutableListOf<String>()
    var fail: Boolean = false

    fun reset() {
        texts.clear()
        fail = false
    }

    internal fun start(intent: Intent) {
        if (fail) error("共有先が無い")
        val send = intent.inner() ?: intent
        send.getStringExtra(Intent.EXTRA_TEXT)?.let { texts += it }
    }
}
