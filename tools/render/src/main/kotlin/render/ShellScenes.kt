package render

import android.content.Context
import androidx.activity.compose.BackPresses
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.cardforge.data.LibraryRepository
import com.cardforge.model.MasterData
import com.cardforge.ui.AppNav
import com.cardforge.ui.AppRoot
import com.cardforge.ui.AppScreen
import com.cardforge.ui.AppShell
import com.cardforge.ui.LocalAppNav
import com.cardforge.ui.LocalMasterData
import com.cardforge.ui.NavEntry
import com.cardforge.ui.NavStack
import com.cardforge.ui.NavStackHost
import com.cardforge.ui.Screen
import com.cardforge.ui.theme.Gold
import com.cardforge.ui.theme.Ink
import com.cardforge.ui.theme.Surface1
import java.io.File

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

    /**
     * [text] の要素をつかんで、縦に [dyDp] だけなぞる（負で上へ＝下へスクロール）。そのあと惰性が止まるまで待つ。
     * Scene.swipe は座標が半分になるので、要素を基準にした自前のものを使う。
     */
    private fun Scene.drag(text: String, dyDp: Float, index: Int = 0) {
        val px = dyDp * density
        node(text, index).performTouchInput { swipe(center, center + Offset(0f, px), 300) }
        advance(1200)
    }

    /** [text] の要素の上端（dp）。 */
    private fun Scene.yOf(text: String, index: Int = 0): Float =
        node(text, index).fetchSemanticsNode().positionInWindow.y / density

    /** 画面に出ている文字（上から順）。一覧の位置が同じかどうかを比べるのに使う。 */
    private fun Scene.visibleTexts(): List<String> = dumpTexts().filter { it.isNotBlank() }

    /**
     * 状態が残るかを見るための小さな画面。
     * 「残る数」は rememberSaveable、「消える数」はただの remember。一覧の位置も rememberSaveable（LazyColumn の既定）。
     */
    @Composable
    private fun StateProbe(entry: NavEntry, onOpen: () -> Unit, onBack: () -> Unit) {
        var kept by rememberSaveable { mutableIntStateOf(0) }
        var lost by remember { mutableIntStateOf(0) }
        val name = if (entry.depth == 0) "一覧の画面" else "編集の画面"
        Column(
            Modifier
                .fillMaxSize()
                .background(if (entry.depth == 0) Ink else Surface1)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("$name（段 ${entry.key}・深さ ${entry.depth}）", style = MaterialTheme.typography.titleLarge, color = Gold)
            Text("残る数（rememberSaveable）＝ $kept", style = MaterialTheme.typography.titleMedium)
            Text("消える数（remember）＝ $lost", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { kept++; lost++ }) { Text("数を足す") }
                if (entry.depth == 0) Button(onClick = onOpen) { Text("次を開く") }
                else OutlinedButton(onClick = onBack) { Text("前へ戻る") }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items((1..80).toList()) { n ->
                    Text("${n}行目", Modifier.fillMaxWidth().padding(vertical = 10.dp))
                }
            }
        }
    }

    /**
     * Android に画面を作り直されるのをまねる道具。
     * [recreate] で、保存 → 画面を全部捨てる → 保存した値を渡して作り直す、を行う。
     * （本物では保存した値が一度 Bundle を通る。ここでは通らないので、入っている型を印字して確かめる。）
     */
    private class Recreator {
        var alive by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null, canBeSaved = { true }))

        fun recreate(scene: Scene): Map<String, List<Any?>> {
            val saved = registry.performSave()
            alive = false
            scene.advance(32)
            registry = SaveableStateRegistry(restoredValues = saved, canBeSaved = { true })
            alive = true
            scene.advance(64)
            return saved
        }
    }

    @Composable
    private fun Recreatable(recreator: Recreator, content: @Composable () -> Unit) {
        if (recreator.alive) {
            CompositionLocalProvider(LocalSaveableStateRegistry provides recreator.registry) { content() }
        }
    }

    /** 保存された値に入っている型の名前（入れ子の中まで）。 */
    private fun typesIn(value: Any?, into: MutableSet<String> = sortedSetOf()): Set<String> {
        when (value) {
            null -> into += "null"
            is Map<*, *> -> value.forEach { (k, v) -> typesIn(k, into); typesIn(v, into) }
            is Iterable<*> -> value.forEach { typesIn(it, into) }
            is androidx.compose.runtime.MutableState<*> -> { into += "MutableState"; typesIn(value.value, into) }
            else -> into += value::class.simpleName ?: "?"
        }
        return into
    }

    /** 確かめる画面の大きさ。ふつうのスマホと、小さめの画面で文字を大きくした場合。 */
    private class Size(val key: String, val w: Int, val h: Int, val fontScale: Float)

    private val sizes = listOf(Size("400x860-1.0", 400, 860, 1f), Size("360x640-1.3", 360, 640, 1.3f))

    /**
     * 本物と同じ土台（AppShell）と画面（AppScreen）を置き、画面の中から引ける [AppNav] を場面へ渡す。
     * 設定やヘルプの入口はまだ各画面に無いので、場面からは [onNav] で受け取った窓口を直接呼ぶ。
     */
    @Composable
    private fun AppWithNav(repo: LibraryRepository, onQuit: (() -> Unit)? = null, onNav: (AppNav) -> Unit) {
        AppShell(repo, onQuit) { entry, stack ->
            val nav = LocalAppNav.current
            SideEffect { onNav(nav) }
            AppScreen(entry, stack, repo)
        }
    }

    /** 保存される状態のうち、段ごとの置き場（SaveableStateHolder）が持っている段の名前。 */
    private fun heldKeys(registry: SaveableStateRegistry): List<String> =
        registry.performSave().values.flatten().filterIsInstance<Map<*, *>>()
            .flatMap { it.keys }.map { it.toString() }.filter { it.matches(Regex("n\\d+")) }.sorted()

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

        // 状態が残ること。上に画面を開いて戻ると、rememberSaveable の数と一覧の位置は元のまま、
        // ただの remember の数は 0 に戻る。戻って外した段の置き場は、消える動きが終わってから無くなる。
        "shell-state" to {
            val stack = NavStack()
            val registry = SaveableStateRegistry(restoredValues = null, canBeSaved = { true })
            scene("shell-state", {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    NavStackHost(stack) { entry ->
                        StateProbe(
                            entry,
                            onOpen = { stack.push(Screen.CardEdit("x"), from = entry) },
                            onBack = { stack.pop(from = entry) }
                        )
                    }
                }
            }) {
                repeat(3) { tap("数を足す") }
                drag("5行目", -420f)
                shot("0-list-changed")
                val before = visibleTexts()
                tap("次を開く"); advance(400)
                repeat(2) { tap("数を足す") }
                shot("1-editor")
                note("held while the editor is open: ${heldKeys(registry)}")
                // 戻る。去っていく画面は、動きの間も自分の数（2）を見せたままでいる。
                press("前へ戻る")
                advance(96)
                shot("2-leaving-096ms")
                note("held 96 ms into the pop (the editor is still on screen): ${heldKeys(registry)}")
                advance(400)
                shot("3-back-on-list")
                val after = visibleTexts()
                note("list screen identical after coming back except the plain remember counter: " +
                    "${before.filterNot { "消える数" in it } == after.filterNot { "消える数" in it }}")
                note("before: ${before.take(4)}")
                note("after:  ${after.take(4)}")
                note("held after the pop finished: ${heldKeys(registry)}")
                // 開き直した編集の画面は、前の続きではなく新しい段。
                tap("次を開く"); advance(400)
                shot("4-editor-again")
                note("held with a new editor: ${heldKeys(registry)}")
                strip(scale = 0.3f)
            }
        },

        // 本物の画面で。カード一覧を下へ送ってからカードを開き、戻る。一覧は同じ位置のまま。
        // （検索の文字や絞り込みは、一覧の画面が rememberSaveable に替えたあとで残るようになる。）
        "shell-state-cards" to {
            val repo = freshRepository()
            val names = repo.library.cards.map { it.name }.toSet()
            scene("shell-state-cards", { AppRoot(repo) }) {
                tap("カードを作る"); advance(400)
                drag("アララギの守護竜", -500f)
                shot("0-scrolled")
                // 画面の中ほどに見えているカードを開く（端のカードは、押す前に一覧が動いてしまう）。
                val onScreen = { visibleTexts().filter { it in names && yOf(it) in 200f..(hDp - 200f) } }
                val before = onScreen()
                press(before[before.size / 2]); advance(500)
                shot("1-editor")
                tapDesc("戻る"); advance(500)
                shot("2-back")
                val after = onScreen()
                note("cards in the middle of the screen before: ${before.size}, the same ones in the same order after coming back: ${before == after}")
                note("top of them at y=${yOf(before.first())} dp before and after: ${yOf(after.first())} dp")
                strip(scale = 0.3f)
            }
        },

        // 画面を作り直されても、同じ画面・同じ重なりに戻る。デュエルの途中だった場合は「デュエル準備」に戻る。
        "shell-recreate" to {
            val repo = freshRepository()
            val names = repo.library.cards.map { it.name }.toSet()
            val recreator = Recreator()
            scene("shell-recreate", { Recreatable(recreator) { AppRoot(repo) } }) {
                tap("カードを作る"); advance(400)
                drag("アララギの守護竜", -500f)
                val onScreen = { visibleTexts().filter { it in names && yOf(it) in 200f..(hDp - 200f) } }
                val listBefore = onScreen()
                val opened = listBefore[listBefore.size / 2]
                press(opened); advance(500)
                shot("0-editor")
                val saved = recreator.recreate(this)
                note("saved value types: ${typesIn(saved)}")
                shot("1-editor-after-recreate")
                note("still on the editor of the same card: ${exists("カードを編集") && exists(opened)}")
                tapDesc("戻る"); advance(500)
                shot("2-back-to-list")
                note("list under it is at the same position: ${listBefore == onScreen()}")
                note("back handled: ${back()}"); advance(500)
                shot("3-home")

                tap("デュエルを始める"); advance(400)
                press("デュエル開始"); advance(2000)
                shot("4-duel")
                recreator.recreate(this)
                advance(500)
                shot("5-after-recreate-setup")
                note("a duel that was recreated shows the setup screen: ${exists("デュエル準備") && !exists("ターン終了")}")
                note("back handled: ${back()}"); advance(500)
                shot("6-home")
                note("one more back is not handled (home is the bottom): ${!back()}")
                strip(scale = 0.3f)
            }
        },

        // 設定のシートを、画面の上に開く。どの画面からでも LocalAppNav.current.openSettings() で開ける。
        // 変えた内容はすぐ保存される。閉じて開き直しても、デュエルの中の歯車から開いても同じ内容。
        "shell-settings" to {
            for (size in sizes) {
                val repo = freshRepository()
                var nav: AppNav? = null
                sceneAt("shell-settings-${size.key}", size.w, size.h, size.fontScale, content = {
                    SoundScenes.WithFeedback(repo) { AppWithNav(repo) { nav = it } }
                }) {
                    tap("カードを作る"); advance(400)
                    nav!!.openSettings(); advance(700)
                    shot("0-sheet-over-cards")
                    press("攻撃が当たったとき"); advance(300)   // 「振動」の行
                    shot("1-haptics-off")
                    note("${size.key}: hapticsOn after tapping the row = ${repo.settings.hapticsOn}")
                    // シートを下へ引いて閉じる。（端末の「戻る」でも閉じるが、それは Android のシートの窓が
                    // 自分で受けるもので、ハーネスの BackPresses には出てこない。）
                    drag("設定", 500f)
                    shot("2-closed")
                    note("${size.key}: still on the card list: ${exists("カード名で検索")}, sheet gone: ${!exists("サウンドテスト")}")
                    nav!!.openSettings(); advance(700)
                    shot("3-open-again")
                    note("${size.key}: the switch is still off after reopening: ${!repo.settings.hapticsOn}")
                }
            }
        },

        // どの画面からも属性・種族の名前を引ける（LocalMasterData）。名前を変えると、流れている値も変わる。
        "shell-master" to {
            val repo = freshRepository()
            var seen: MasterData? = null
            scene("shell-master", {
                AppShell(repo) { entry, stack ->
                    seen = LocalMasterData.current
                    AppScreen(entry, stack, repo)
                }
            }) {
                tap("カードを作る"); advance(400)
                note("master provided inside a screen: ${seen != null && seen == repo.library.master}")
                val master = repo.library.master
                val first = master.attributes.first()
                repo.updateMaster(master.copy(attributes = listOf(first.copy(name = "改名した属性")) + master.attributes.drop(1)))
                advance(100)
                note("after renaming an attribute the screens see the new name: ${seen?.attributeName(first.id)}")
                shot("0")
            }
        },

        // 保存してあったカードデータを読めなかったときの知らせ。AppRoot が出す。
        // 「初期データで始める」を押すまで元のファイルは書き換わらず、写しの名前が書いてある。
        "shell-load-problem" to {
            for (size in sizes) {
                val dir = File("files-broken-${System.nanoTime()}").apply { mkdirs() }
                System.setProperty("cardforge.files", dir.absolutePath)
                val broken = "{ \"cards\": [ { \"id\": \"x\", \"name\": \"途中で切れたファイル"
                val file = File(dir, "library.json").apply { writeText(broken) }
                val repo = LibraryRepository(Context()).also { it.load() }
                var quit = 0
                sceneAt("shell-load-problem-${size.key}", size.w, size.h, size.fontScale, content = {
                    AppRoot(repo, onQuit = { quit++ })
                }) {
                    advance(600)
                    shot("0-message")
                    Thread.sleep(300)
                    val backup = repo.loadProblem?.backupFileName
                    note("${size.key}: problem=${repo.loadProblem != null}, backup file=$backup, exists=${backup?.let { File(dir, it).exists() }}, " +
                        "named in the message=${backup != null && exists(backup)}, original untouched=${file.readText() == broken}")
                    // 端末の「戻る」でも外側のタップでも閉じない（知らないうちに先へ進ませない）。
                    back(); advance(300)
                    note("${size.key}: still shown after Back: ${exists("初期データで始める")}")
                    // 下に見えているホームは操作できない。カードを足すなどして上書きされることも無い。
                    tap("アプリを閉じる", 1); advance(200)
                    note("${size.key}: quit pressed=$quit, original untouched=${file.readText() == broken}")
                    tap("初期データで始める", 1); advance(500)
                    Thread.sleep(500)
                    shot("1-after-confirm")
                    note("${size.key}: after confirming problem=${repo.loadProblem != null}, original replaced=${file.readText() != broken}, " +
                        "backup kept=${backup?.let { File(dir, it).readText() == broken }}")
                }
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
