package render

import com.cardforge.data.MasterKind
import com.cardforge.data.masterUsage
import com.cardforge.ui.MasterDataScreen
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** ホーム・カード一覧・デッキ・デュエル準備・属性などの場面。書き方は Scenes.kt と README を参照。 */
object LibraryScenes {
    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 属性・種族などの名前の重なり（lib-18）: まったく同じ名前は入力欄の下で止まり、
        // 全角・半角や大文字・小文字だけ違う名前は「保存」を押しても足されない（ダイアログは開いたまま）。
        "lib-master-names" to { masterNames() }
    )

    /** 日本語が「?」にならないよう、UTF-8 で書き出す。 */
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")

    private fun masterNames() {
        for ((tag, size) in listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))) {
            val repo = freshRepository()
            repo.addMasterEntry(MasterKind.ATTRIBUTE, "Light")
            val (w, h, fs) = size
            sceneAt("lib-master-names-$tag", w, h, fs, content = { MasterDataScreen(repo, {}) }) {
                shot("0")
                tapDesc("属性を追加"); advance(300)
                type("闇", intoNodeWithText = "名前"); advance(200)
                shot("1-exact-duplicate")
                out.println("CHECK $tag exact duplicate shown: ${exists("同じ名前がすでにあります")}")
                tapNow("保存"); advance(300)
                out.println("CHECK $tag exact duplicate not added: ${repo.library.master.attributes.count { it.name == "闇" } == 1}")
                tapNow("キャンセル"); advance(300)

                tapDesc("属性を追加"); advance(300)
                type("ＬＩＧＨＴ", intoNodeWithText = "名前"); advance(200)
                tapNow("保存"); advance(300)
                shot("2-width-duplicate-stays-open")
                out.println("CHECK $tag width duplicate not added: ${repo.library.master.attributes.none { it.name == "ＬＩＧＨＴ" }}")
                out.println("CHECK $tag dialog still open: ${exists("属性を追加")}")
                tapNow("キャンセル"); advance(300)

                tapDesc("属性を追加"); advance(300)
                type("雷", intoNodeWithText = "名前"); advance(200)
                tapNow("保存"); advance(300)
                shot("3-new-name-added")
                out.println("CHECK $tag new name added: ${repo.library.master.attributes.any { it.name == "雷" }} dialog closed: ${!exists("属性を追加")}")
                out.println("USAGE $tag " + repo.library.masterUsage(MasterKind.ATTRIBUTE).joinToString { "${it.entry.name}=${it.label}" })
            }
        }
    }
}
