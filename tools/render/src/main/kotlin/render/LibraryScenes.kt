package render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import com.cardforge.data.MasterKind
import com.cardforge.data.masterUsage
import com.cardforge.ui.DeckEditScreen
import com.cardforge.ui.MasterDataScreen
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** ホーム・カード一覧・デッキ・デュエル準備・属性などの場面。書き方は Scenes.kt と README を参照。 */
object LibraryScenes {
    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 属性・種族などの名前の重なり（lib-18）: まったく同じ名前は入力欄の下で止まり、
        // 全角・半角や大文字・小文字だけ違う名前は「保存」を押しても足されない（ダイアログは開いたまま）。
        "lib-master-names" to { masterNames() },
        // デッキ編集の下書き（DeckDraftSaver）: 画面を作り直しても（アプリが裏で終了されて戻ったときと同じ）、
        // 保存していない編集が残る。保存はしていないので、ライブラリは変わらない。
        "lib-deck-draft" to { deckDraft() }
    )

    /** 日本語が「?」にならないよう、UTF-8 で書き出す。 */
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")

    /** 画面を作り直す（保存状態を取り、いったん消してから、その状態で作り直す）。ShellScenes の同名の道具と同じ。 */
    private class Recreator {
        var alive by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null, canBeSaved = { true }))

        fun recreate(scene: Scene) {
            val saved = registry.performSave()
            alive = false
            scene.advance(32)
            registry = SaveableStateRegistry(restoredValues = saved, canBeSaved = { true })
            alive = true
            scene.advance(64)
        }
    }

    @Composable
    private fun Recreatable(recreator: Recreator, content: @Composable () -> Unit) {
        if (recreator.alive) {
            CompositionLocalProvider(LocalSaveableStateRegistry provides recreator.registry) { content() }
        }
    }

    private fun deckDraft() {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val recreator = Recreator()
        scene("lib-deck-draft", { Recreatable(recreator) { DeckEditScreen(repo, deck.id, {}) } }) {
            shot("0")
            val before = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            tapDesc("1枚減らす", 0); advance(200)
            tapDesc("1枚減らす", 0); advance(200)
            val edited = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            shot("1-edited")
            recreator.recreate(this)
            val restored = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            shot("2-after-recreate")
            out.println("CHECK lib-deck-draft before=$before edited=$edited restored=$restored kept: ${edited == restored && edited != before}")
            out.println("CHECK lib-deck-draft library unchanged (not saved): ${repo.library.decks.first() == deck}")
        }
    }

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
