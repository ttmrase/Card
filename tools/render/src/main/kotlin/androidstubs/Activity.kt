package androidx.activity.result.contract

import android.net.Uri

/** 端末のファイル・画像を選ばせる仕組み。入力と出力の型だけが要る。 */
sealed interface ResultContract<I, O>

object ActivityResultContracts {
    class PickVisualMedia : ResultContract<Any, Uri?> {
        object ImageOnly
    }

    class OpenDocument : ResultContract<Array<String>, Uri?>

    class CreateDocument(mimeType: String) : ResultContract<String, Uri?>
}
