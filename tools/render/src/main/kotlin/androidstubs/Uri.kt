package android.net

/** [content] は読めるファイルの中身、[sink] は書き出し先（どちらも場面が FakeFiles で用意したときだけ）。 */
class Uri(val content: ByteArray? = null, val sink: java.io.OutputStream? = null) {
    companion object {
        fun parse(value: String): Uri = Uri()
    }
}
