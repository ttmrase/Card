package render

import androidx.activity.compose.BackPresses
import androidx.compose.ui.test.performClick
import com.cardforge.ui.AppRoot

/** 画面遷移・設定・ヘルプの場面。書き方は Scenes.kt と README を参照。 */
object ShellScenes {

    /**
     * [act] のあと、切り替えの動きを [stepMs] ごとに [frames] コマ撮る。
     * tap() は押したあと 150ms 進めてしまうので、動きの途中を撮るときはこちらを使う。
     */
    private fun Scene.film(label: String, frames: Int = 6, stepMs: Long = 48, act: Scene.() -> Unit) {
        act()
        repeat(frames) { i ->
            advance(stepMs)
            shot("$label-${"%03d".format((i + 1) * stepMs)}ms")
        }
        // 動きが終わりきるまで進めておく。
        advance(200)
    }

    /** 押すだけ。時間は進めない。 */
    private fun Scene.press(text: String, index: Int = 0) {
        node(text, index).performClick()
    }

    /** 端末の「戻る」。 */
    private fun Scene.back(): Boolean = BackPresses.press()

    private fun Scene.note(text: String) {
        println("NOTE $text")
    }

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // ホーム → カード一覧 → カード編集 → 戻る（上の矢印）→ 戻る（端末の戻る）。
        // 止まった画面を撮り、1枚にまとめる。動きの途中は shell-nav-motion で見る。
        "shell-nav" to {
            val repo = freshRepository()
            scene("shell-nav", { AppRoot(repo) }) {
                shot("0-home")
                tap("カードを作る"); advance(400)
                shot("1-cards")
                tap("アララギの巫女"); advance(400)
                shot("2-edit")
                tapDesc("戻る"); advance(400)
                shot("3-back-to-cards")
                note("back handled: ${back()}"); advance(400)
                shot("4-back-to-home")
                note("back at home handled (should be false = the app would close): ${back()}")
                strip(scale = 0.3f)
            }
        },

        // 切り替えの動きを 48ms ごとに撮る。進む（280ms）、戻る（220ms）。
        "shell-nav-motion" to {
            val repo = freshRepository()
            scene("shell-nav-motion", { AppRoot(repo) }) {
                film("a-forward") { press("カードを作る") }
                film("b-back") { back() }
                strip(scale = 0.3f)
            }
        },

        // デュエルへの出入り。横には動かさず、いったん暗くなってから現れる。
        "shell-nav-duel" to {
            val repo = freshRepository()
            scene("shell-nav-duel", { AppRoot(repo) }) {
                tap("デュエルを始める"); advance(400)
                shot("0-setup")
                film("a-enter", frames = 9) { press("デュエル開始") }
                advance(1500)
                shot("1-duel")
                // 端末の「戻る」は、デュエルの中ではまず確認を出す。
                note("back in duel handled: ${back()}"); advance(300)
                shot("2-back-asks")
                film("b-leave", frames = 9) { press("終了する") }
                shot("3-setup-again")
                strip(scale = 0.3f)
            }
        }
    )
}
