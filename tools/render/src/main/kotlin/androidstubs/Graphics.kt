package android.graphics

class Bitmap {
    val width: Int = 1
    val height: Int = 1
    fun compress(format: CompressFormat, quality: Int, out: java.io.OutputStream): Boolean = true
    fun hasAlpha(): Boolean = false
    fun recycle() = Unit

    enum class CompressFormat { JPEG, PNG, WEBP }

    companion object {
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap = Bitmap()
        fun createScaledBitmap(src: Bitmap, width: Int, height: Int, filter: Boolean): Bitmap = Bitmap()
    }
}

object BitmapFactory {
    class Options {
        var inJustDecodeBounds: Boolean = false
        var inSampleSize: Int = 1
        var outWidth: Int = 0
        var outHeight: Int = 0
    }

    fun decodeStream(input: java.io.InputStream?): Bitmap? = null
    fun decodeStream(input: java.io.InputStream?, pad: Any?, options: Options?): Bitmap? = null
    fun decodeFile(path: String): Bitmap? = null
    fun decodeFile(path: String, options: Options?): Bitmap? = null
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? = null
}
