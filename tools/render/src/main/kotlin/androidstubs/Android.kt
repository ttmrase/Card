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
    fun openInputStream(uri: android.net.Uri): java.io.InputStream? = null
    fun openOutputStream(uri: android.net.Uri): java.io.OutputStream? = null
}
