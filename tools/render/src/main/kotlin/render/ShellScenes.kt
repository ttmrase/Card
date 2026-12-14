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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.cardforge.data.LibraryRepository
import com.cardforge.game.CardInstance
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.EventCondition
import com.cardforge.model.GameEventType
import com.cardforge.model.PlayerRef
import com.cardforge.model.newId
import com.cardforge.model.MasterData
import com.cardforge.ui.AppNav
import com.cardforge.ui.AppRoot
import com.cardforge.ui.AppScreen
import com.cardforge.ui.AppShell
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelTable
import com.cardforge.ui.HelpTopic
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

    /**
     * カード一覧が古い順（作った順）に並ぶライブラリ。一覧の最初の画面に「アララギの巫女」「アララギの守護竜」が
     * 出ていることを当てにした場面で使う（一覧の既定は新しい順で、その2枚は下のほうになる）。
     */
    private fun oldestFirstRepository(): com.cardforge.data.LibraryRepository =
        freshRepository().also { repo -> repo.updateSettings { it.copy(cardSort = com.cardforge.data.CardSort.OLDEST) } }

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

    /**
     * 画面上の位置（dp）に指を置き、(dx, dy) だけゆっくりなぞる。止めてから離すので、惰性では流れない
     * （1画面ずつ、抜けなく撮るため）。[anchor] は画面に出ている動かない文字で、位置の基準にするだけ。
     * Scene.swipe は座標が半分になるので使わない。
     */
    private fun Scene.dragAt(xDp: Float, yDp: Float, dxDp: Float, dyDp: Float, anchor: String = "遊び方") {
        val n = node(anchor)
        val origin = n.fetchSemanticsNode().positionInWindow
        val start = Offset(xDp * density - origin.x, yDp * density - origin.y)
        val dx = dxDp * density
        val dy = dyDp * density
        n.performTouchInput {
            down(start)
            val steps = 16
            repeat(steps) { i ->
                val f = (i + 1f) / steps
                moveTo(start + Offset(dx * f, dy * f), delayMillis = 16)
            }
            repeat(8) { move(delayMillis = 30) }
            up()
        }
        advance(300)
    }

    /** 指で上へなぞって、[dyDp] だけ先を読む。 */
    private fun Scene.readOn(dyDp: Float) = dragAt(wDp / 2f, hDp * 0.80f, 0f, -dyDp)

    /**
     * [anchor] の文字が入っている縦スクロールの、いまの位置と終わりの位置（px）。
     * verticalScroll の中身は画面の外でも全部「見えている文字」に入るので、
     * 読んでいる位置が同じかどうかは文字の一覧では比べられない。こちらで比べる。
     */
    private fun Scene.scrollOf(anchor: String, index: Int = 0): Pair<Float, Float> {
        var n: SemanticsNode? = node(anchor, index).fetchSemanticsNode()
        while (n != null) {
            n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let {
                return it.value() to it.maxValue()
            }
            n = n.parent
        }
        error("「$anchor」は縦にスクロールする場所の中に無い")
    }

    /** 遊び方の章ごとの、本文にだけ出てくる文字（[scrollOf] の基準にする）。 */
    private fun pageAnchor(topic: HelpTopic): String = when (topic) {
        HelpTopic.RULES -> "お互いのライフ"
        HelpTopic.DUEL_SCREEN -> "上半分が相手"
        HelpTopic.EFFECT_TEXT -> "効果の番号"
    }

    /**
     * 遊び方の「項目の並び」を横になぞって、[chip] の札を画面の中に入れる。入ったら true。
     * 画面の外にある札は押せないので、使う人と同じように、先に並びを送る。
     */
    private fun Scene.bringChip(chip: String, index: Int = 0): Boolean {
        repeat(8) {
            val n = node(chip, index).fetchSemanticsNode()
            val left = n.positionInWindow.x / density
            val right = left + n.size.width / density
            if (left >= 4f && right <= wDp - 4f) return true
            val y = (n.positionInWindow.y + n.size.height / 2f) / density
            // 右にはみ出していれば左へ、左にはみ出していれば右へ送る。
            val dx = if (right > wDp - 4f) -wDp * 0.45f else wDp * 0.45f
            dragAt(wDp / 2f, y, dx, 0f)
        }
        return false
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
     * （本物では保存した値が一度 Bundle を通る。ここでは通らないので、入っている型を印字して確かめる。
     * Bundle に入れられるのは、数・文字・真偽・null・列挙・それらの並びと対応表、MutableState。）
     */
    private class Recreator {
        var alive by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null, canBeSaved = { true }))

        /** 作り直す。保存された値に入っていた型の名前を返す。 */
        fun recreate(scene: Scene): Set<String> {
            val saved = registry.performSave()
            // 型は作り直す前に調べる。作り直した画面は、保存された入れ物から自分の分を抜き取っていくため。
            val types = typesIn(saved)
            alive = false
            scene.advance(32)
            registry = SaveableStateRegistry(restoredValues = saved, canBeSaved = { true })
            alive = true
            scene.advance(64)
            return types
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

    /**
     * [AppWithNav] と同じ土台に、作り済みの [duel] を置く（デュエルの段では、その盤面を出す）。
     * 場面から重なり（[NavStack]）と窓口（[AppNav]）に触れるよう、[onReady] で渡す。
     */
    @Composable
    private fun ShellWithDuel(repo: LibraryRepository, duel: DuelController?, onReady: (AppNav, NavStack) -> Unit) {
        AppShell(repo, null) { entry, stack ->
            val nav = LocalAppNav.current
            SideEffect { onReady(nav, stack) }
            if (duel != null && entry.screen is Screen.Duel) {
                DuelTable(duel, repo.library.master, onExit = { stack.pop(entry) }, onRematch = {}, settings = repo.settings)
            } else {
                AppScreen(entry, stack, repo)
            }
        }
    }

    /** 相手がドローしたとき「1枚ドローする」かを聞かれる【任意】のモンスター（相手のドローフェイズに必ず聞かれる）。 */
    private fun lookout(): CardInstance = CardInstance(
        newId(),
        CardDef(
            id = newId(), name = "見張りの兵", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(EventCondition(event = GameEventType.CARD_DRAWN, who = PlayerRef.OPPONENT)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1))
                    )
                )
            )
        )
    )

    /** 保存される状態のうち、段ごとの置き場（SaveableStateHolder）が持っている段の名前。 */
    private fun heldKeys(registry: SaveableStateRegistry): List<String> =
        registry.performSave().values.flatten().filterIsInstance<Map<*, *>>()
            .flatMap { it.keys }.map { it.toString() }.filter { it.matches(Regex("n\\d+")) }.sorted()

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // ホーム → カード一覧 → カード編集 → 戻る（上の矢印）→ 戻る（端末の戻る）。
        // 止まった画面を撮り、1枚にまとめる。動きの途中は shell-nav-motion で見る。
        "shell-nav" to {
            val repo = oldestFirstRepository()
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
                note("only before: ${before.filterNot { "消える数" in it } - after.toSet()}, only after: ${after.filterNot { "消える数" in it } - before.toSet()}")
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
            val repo = oldestFirstRepository()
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
            val repo = oldestFirstRepository()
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
                note("saved value types: $saved")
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
                    note("${size.key}: still on the card list: ${exists("名前・効果・種族で検索")}, sheet gone: ${!exists("サウンドテスト")}")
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
        },

        // 遊び方を、章ごとに頭から終わりまで1画面ずつ読む。2つの大きさで。
        "shell-help" to {
            for (size in sizes) {
                for (topic in HelpTopic.entries) {
                    val repo = freshRepository()
                    var nav: AppNav? = null
                    val name = "shell-help-${topic.name.lowercase()}-${size.key}"
                    sceneAt(name, size.w, size.h, size.fontScale, content = { AppWithNav(repo) { nav = it } }) {
                        nav!!.openHelp(topic); advance(500)
                        shot("00-top")
                        val anchor = pageAnchor(topic)
                        var pages = 1
                        while (pages < 40) {
                            val (at, end) = scrollOf(anchor)
                            if (at >= end - 1f) break
                            // 1画面ぶんより少なめに送る（前の画面の終わりが、次の画面の頭に重なって残る）。
                            readOn(size.h - 290f)
                            if (scrollOf(anchor).first == at) {
                                note("$name: the page did not move at ${at}px of ${end}px")
                                break
                            }
                            shot("%02d".format(pages))
                            pages++
                        }
                        val (at, end) = scrollOf(anchor)
                        note("$name: $pages screens to read the whole chapter (${(end / density).toInt()}dp of text), reached the end: ${at >= end - 1f}")
                    }
                }
            }
        },

        // 遊び方の使い方。章のタブ、項目へ飛ぶ並び、章ごとの読んでいた位置、章をまたぐ行、戻る。
        "shell-help-use" to {
            for (size in sizes) {
                val repo = freshRepository()
                var nav: AppNav? = null
                sceneAt("shell-help-use-${size.key}", size.w, size.h, size.fontScale, content = { AppWithNav(repo) { nav = it } }) {
                    nav!!.openHelp(); advance(500)
                    shot("0-rules")
                    // 項目の並びを横に送って「戦闘」を出し、押す。その項目まで進む。
                    note("${size.key}: chip 戦闘 reachable by sliding the row: ${bringChip("戦闘")}")
                    shot("1-chips-slid")
                    press("戦闘"); advance(700)
                    shot("2-jumped-to-battle")
                    // 「戦闘」を含む文字は、並びの札、項目の見出しの順。見出しが並びのすぐ下に来ていること。
                    note("${size.key}: after the jump the block title is at y=${yOf("戦闘", 1)} dp (the chip text above it is at y=${yOf("戦闘")} dp)")
                    val rulesAt = scrollOf(pageAnchor(HelpTopic.RULES)).first
                    // 章を替えて戻ると、読んでいた位置のまま。
                    press("デュエル画面"); advance(400)
                    shot("3-duel-screen-tab")
                    note("${size.key}: the second chapter starts at its top: ${scrollOf(pageAnchor(HelpTopic.DUEL_SCREEN)).first == 0f}")
                    press("ルール"); advance(400)
                    shot("4-rules-again")
                    note("${size.key}: rules tab is where it was left (${rulesAt}px): ${scrollOf(pageAnchor(HelpTopic.RULES)).first == rulesAt}")
                    // 最後の項目の行から、別の章へ。
                    // 「効果」を含む最初の文字は章のタブ（効果の書き方）なので、2つめが項目の並びの「効果」。
                    note("${size.key}: chip 効果 reachable by sliding the row: ${bringChip("効果", 1)}")
                    press("効果", 1); advance(700)
                    shot("5-last-block")
                    tap("テキストの読みかたは"); advance(400)
                    shot("6-effect-text-tab")
                    note("${size.key}: the link opened the third chapter: ${exists("番号の前に書くか") && !exists("お互いのライフ")}")
                    // 遊び方をもう一度開こうとしても、重ねて開かない。
                    nav!!.openHelp(HelpTopic.RULES); advance(300)
                    note("${size.key}: back handled: ${back()}"); advance(400)
                    shot("7-back-home")
                    note("${size.key}: one back returned to home: ${exists("デュエルを始める")}, another back is not handled: ${!back()}")
                    strip(scale = 0.3f)
                }
            }
        },

        // 設定のシートのいちばん下から遊び方へ。シートは閉じ、遊び方が開く。戻ると元の画面。
        "shell-help-settings" to {
            for (size in sizes) {
                val repo = freshRepository()
                var nav: AppNav? = null
                sceneAt("shell-help-settings-${size.key}", size.w, size.h, size.fontScale, content = {
                    SoundScenes.WithFeedback(repo) { AppWithNav(repo) { nav = it } }
                }) {
                    tap("カードを作る"); advance(400)
                    nav!!.openSettings(); advance(700)
                    shot("0-sheet-with-help-row")
                    note("${size.key}: help row is on screen: y=${yOf("遊び方・ルールを見る")} dp of ${size.h}")
                    press("遊び方・ルールを見る"); advance(600)
                    shot("1-help")
                    note("${size.key}: help is open: ${exists("勝ち負け")}, sheet gone: ${!exists("サウンドテスト")}")
                    note("${size.key}: back handled: ${back()}"); advance(400)
                    shot("2-back-on-cards")
                    note("${size.key}: back on the card list: ${exists("名前・効果・種族で検索")}")
                }
            }
        },

        // デュエルの途中で遊び方を開く。デュエルは続いたまま上に重なり、閉じれば同じ盤面に戻る。
        // 端末の「戻る」は、まず遊び方だけを閉じる。そのあとの「戻る」は、今までどおりデュエルの確認を出す。
        "shell-help-duel" to {
            val repo = freshRepository()
            var nav: AppNav? = null
            scene("shell-help-duel", { SoundScenes.WithFeedback(repo) { AppWithNav(repo) { nav = it } } }) {
                tap("デュエルを始める"); advance(400)
                press("デュエル開始"); advance(2500)
                // 始まったままの盤面と区別が付くよう、フェイズを1つ進めておく（1ターン目は M1 → M2）。
                press("次のフェイズ"); advance(2000)
                shot("0-duel-in-m2")
                val before = visibleTexts()
                note("before the help: the duel is readable: ${exists("あなたのターン")}")
                film("a-open", frames = 7) { nav!!.openHelp(HelpTopic.DUEL_SCREEN) }
                shot("1-help-over-duel")
                // 「ターン終了」などは遊び方の文にも出てくるので、デュエルにしか無い文字（上の「あなたのターン」）で確かめる。
                note("help is shown: ${exists("画面のならび")}, the duel under it is not readable: ${!exists("あなたのターン")}")
                press("ルール"); advance(400)
                shot("2-rules-tab")
                // 設定を開いても、遊び方をもう一度開こうとしても、デュエルは動かない。
                note("back handled by the help: ${back()}"); advance(500)
                shot("3-duel-again")
                note("no exit question after that back: ${!exists("デュエルを中断して戻ります")}")
                note("the duel is the same one (same hand, same numbers): ${before == visibleTexts()}")
                // デュエルの中の設定（アプリの土台のシート）から。
                nav!!.openSettings(); advance(700)
                shot("4-settings-over-duel")
                press("遊び方・ルールを見る"); advance(600)
                shot("5-help-from-settings")
                note("opened on the duel chapter: ${exists("画面のならび")}")
                tapDesc("戻る"); advance(500)
                note("after the arrow the duel is still the same: ${before == visibleTexts()}")
                // 遊び方を閉じたあとの「戻る」は、デュエルが受ける（終了の確認）。
                note("back handled by the duel: ${back()}"); advance(400)
                shot("6-duel-asks")
                note("exit question shown: ${exists("デュエルを中断して戻ります")}")
                strip(scale = 0.3f)
            }
        },

        // 相手のターンに遊び方を重ねていたら、自分への問い合わせは遊び方の上に出ず、閉じたところで出る。
        // 以前は窓が遊び方の上に出て、遊び方の本文を押す（Android では端末の「戻る」も）だけで「いいえ」になった。
        // （査読 r7 の場面 r7-help-over-confirm / r7-help-over-response を元にしたもの）
        "shell-help-over-prompt" to {
            for (kind in listOf("confirm", "response")) {
                val repo = freshRepository()
                // この場面は相手のターンの問い合わせを見る。攻撃できるモンスターがいるので、ターン終了の確認は切っておく。
                repo.updateSettings { it.copy(confirmEndTurn = false) }
                val c = stagedDuel(repo, versusAi = true)
                val me = c.state.players[0]
                if (kind == "confirm") {
                    me.monsterZones[0] = lookout()
                } else {
                    // 伏せた罠。相手の発動・召喚・攻撃に応答できる（選ぶ形の問い合わせ）。
                    me.spellTrapZones[4] = CardInstance(
                        newId(),
                        CardDef(
                            id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
                            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
                        )
                    ).also { it.faceDown = true; it.setOnTurn = 1 }
                }
                val deck = repo.library.decks.first()
                var nav: AppNav? = null
                var stack: NavStack? = null
                scene("shell-help-over-prompt-$kind", {
                    SoundScenes.WithFeedback(repo) { ShellWithDuel(repo, c) { n, s -> nav = n; stack = s } }
                }) {
                    stack!!.push(Screen.DuelSetup); advance(400)
                    stack!!.push(Screen.Duel(DuelConfig(deck.id, deck.id, "あなた", "CPU", true, 0))); advance(900)
                    val handBefore = me.hand.size
                    press("ターン終了"); advance(64)
                    nav!!.openHelp(HelpTopic.RULES); advance(500)
                    var guard = 0
                    while (c.pendingPrompt == null && guard++ < 300) advance(100)
                    val asked = c.pendingPrompt
                    // 問い合わせが来てから十分に待っても、遊び方の上に窓は出ない。
                    advance(3000)
                    val buttons = listOf("はい", "いいえ", "発動しない", "決定").filter { exists(it) }
                    note("$kind: question while the help is open: ${asked?.let { it::class.simpleName }} for player ${asked?.playerIndex}")
                    note("$kind: 3 s later, buttons of the question over the help: $buttons (expected none), help on top: ${exists("お互いのライフ")}")
                    shot("0-help-while-asked")
                    // 遊び方の本文を押しても、問い合わせには答えない。
                    tapAt(180f, 600f); advance(400)
                    note("$kind: after a tap on the help text, the same question is still waiting: ${c.pendingPrompt === asked && asked != null}")
                    // 端末の「戻る」は遊び方を閉じる。問い合わせはそこで出る。
                    note("$kind: back handled: ${back()}"); advance(900)
                    shot("1-help-closed")
                    val shown = listOf("はい", "いいえ", "発動しない", "決定").filter { exists(it) }
                    note("$kind: after closing the help the question is shown: $shown, still the same question: ${c.pendingPrompt === asked}")
                    if (kind == "confirm") {
                        press("はい"); advance(800)
                        note("confirm: answered はい on the board: hand $handBefore -> ${me.hand.size} (expected +1 beyond the CPU's draws on my side: none)")
                    }
                    strip(scale = 0.3f)
                }
            }
        },

        // 戻る動きの途中（去る画面がまだ消えきっていない間）に、戻った先の一覧の行を押すと、すぐ開く。
        // 以前は去る画面が手前に残り、その操作を全部止めていたので、約 220ms の間は押しても何も起きなかった。
        // （査読 r7 の場面 r7-pop-tap を元にしたもの）
        "shell-pop-tap" to {
            val repo = oldestFirstRepository()
            var stack: NavStack? = null
            scene("shell-pop-tap", { ShellWithDuel(repo, null) { _, s -> stack = s } }) {
                press("カードを作る"); advance(600)
                for (wait in listOf(16L, 100L, 170L, 400L)) {
                    press("アララギの巫女"); advance(600)
                    val editor = stack!!.top.key
                    // 見出しの「戻る」の矢印と同じ。戻る動きは 220ms、去る画面の薄れは 160ms。
                    stack!!.pop(stack!!.top)
                    advance(wait)
                    shot("at-$wait")
                    press("アララギの巫女")
                    advance(600)
                    val opened = stack!!.top.screen is Screen.CardEdit && stack!!.top.key != editor
                    note("pop-tap: tapped a list row $wait ms into the pop: top=${stack!!.top.key}:${stack!!.top.screen::class.simpleName} opened=$opened (expected true)")
                    if (stack!!.top.screen is Screen.CardEdit) { stack!!.pop(stack!!.top); advance(600) }
                }
                note("pop-tap: end: ${stack!!.snapshot.joinToString(" > ") { it.key + ":" + it.screen::class.simpleName }}")
            }
        },

        // 同じコマで「戻る」を2回押しても、外した段の状態が保存される状態に残らない。
        // 以前は、間の段（二度と画面に出ない）の状態が残り続け、アプリを裏で止められても持ち越されていた。
        // （査読 r7 の場面 r7-nav-double-back を元にしたもの）
        "shell-nav-double-back" to {
            val repo = oldestFirstRepository()
            val registry = SaveableStateRegistry(restoredValues = null, canBeSaved = { true })
            var stack: NavStack? = null
            scene("shell-nav-double-back", {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    ShellWithDuel(repo, null) { _, s -> stack = s }
                }
            }) {
                fun open() {
                    press("カードを作る"); advance(600)
                    press("アララギの巫女"); advance(600)
                }
                open()
                note("double-back: opened ${stack!!.snapshot.map { it.key }} held=${heldKeys(registry)}")
                back(); advance(16); back(); advance(800)
                note("double-back: two Backs one frame apart -> ${stack!!.snapshot.map { it.key }} held=${heldKeys(registry)}")
                repeat(3) { round ->
                    open()
                    back(); back(); advance(800)
                    note("double-back: round ${round + 1}, two Backs in the same frame -> ${stack!!.snapshot.map { it.key }} held=${heldKeys(registry)}")
                }
                val leaked = heldKeys(registry).filterNot { stack!!.contains(it) }
                note("double-back: state still held for keys no longer in the stack: $leaked (expected none)")
            }
        },

        // 項目の並び（横に送る札の列）は章ごとに位置を持つ。ある章で並びを送っても、別の章は最初の項目から見える。
        // 以前は1つの位置を使い回していたので、別の章を開くと最初の札が左の外に隠れていた。
        // （査読 r7 の場面 r7-help-chips を元にしたもの。360x640、文字 1.3 倍）
        "shell-help-chips" to {
            val repo = freshRepository()
            var nav: AppNav? = null
            sceneAt("shell-help-chips", 360, 640, 1.3f, content = { AppWithNav(repo) { nav = it } }) {
                nav!!.openHelp(HelpTopic.RULES); advance(500)
                fun x(text: String, index: Int = 0) = node(text, index).fetchSemanticsNode().positionInWindow.x / density
                note("rules: first chip 勝ち負け at x=${x("勝ち負け")} dp")
                val chip = node("準備").fetchSemanticsNode()
                val yDp = (chip.positionInWindow.y + chip.size.height / 2f) / density
                repeat(3) { dragAt(300f, yDp, -260f, 0f) }
                val slid = x("勝ち負け")
                note("rules after sliding the row: 勝ち負け at x=$slid dp (slid off to the left: ${slid < 0f})")
                shot("0-rules-row-slid")
                press("デュエル画面"); advance(500)
                note("duel chapter just opened: first chip ならび at x=${x("ならび")} dp (expected on screen, >= 0): ${x("ならび") >= 0f}")
                shot("1-duel-chapter-row")
                press("効果の書き方"); advance(500)
                note("effect chapter just opened: first chip 読みかた at x=${x("読みかた")} dp (expected on screen, >= 0): ${x("読みかた") >= 0f}")
                shot("2-effect-chapter-row")
                press("ルール"); advance(500)
                note("back on the rules chapter, its row is where it was left: ${x("勝ち負け") == slid}")
                strip(scale = 0.3f)
            }
        },

        // カードの編集中に遊び方を開く。編集の画面は残したまま上に重なり、閉じれば書きかけがそのまま残っている。
        // （編集の画面は書きかけを remember で持っている。画面として開くと、戻ったときには消えている。）
        "shell-help-editor" to {
            val repo = oldestFirstRepository()
            var nav: AppNav? = null
            scene("shell-help-editor", { SoundScenes.WithFeedback(repo) { AppWithNav(repo) { nav = it } } }) {
                tap("カードを作る"); advance(400)
                tap("アララギの巫女"); advance(500)
                val pristine = visibleTexts()
                // 保存していない変更を作る: 種類をモンスターから「罠」に替える。
                press("罠"); advance(300)
                val edited = visibleTexts()
                shot("0-editor-changed")
                note("the editor shows an unsaved change: ${edited != pristine}")
                film("a-open", frames = 3) { nav!!.openHelp(HelpTopic.EFFECT_TEXT) }
                shot("1-help-over-editor")
                note("help is shown: ${exists("カードテキストの読みかた")}, the editor under it is not readable: ${!exists("カードを編集")}")
                note("back handled by the help: ${back()}"); advance(500)
                shot("2-editor-again")
                note("no leave question after that back: ${!exists("編集を続ける")}")
                note("the unsaved change is still there: ${visibleTexts() == edited}")
                // 設定のシートから開いても同じ。編集中は「効果の書き方」の章が開く。
                nav!!.openSettings(); advance(700)
                press("遊び方・ルールを見る"); advance(600)
                note("from the settings sheet: opened on the effect chapter: ${exists("カードテキストの読みかた")}")
                tapDesc("戻る"); advance(500)
                note("after the arrow the change is still there: ${visibleTexts() == edited}")
                // 遊び方を閉じたあとの「戻る」は、編集の画面が受ける（保存していない変更の確認）。
                note("back handled by the editor: ${back()}"); advance(400)
                shot("3-editor-asks")
                note("the editor asks before leaving: ${exists("編集を続ける")}")
                strip(scale = 0.3f)
            }
        },

        // デュエル準備で選んだ内容も、遊び方を開いて戻ったあとに残っている（同じく上に重ねるため）。
        "shell-help-setup" to {
            val repo = freshRepository()
            var nav: AppNav? = null
            scene("shell-help-setup", { SoundScenes.WithFeedback(repo) { AppWithNav(repo) { nav = it } } }) {
                tap("デュエルを始める"); advance(400)
                val pristine = visibleTexts()
                press("2人で交代"); advance(300)
                val chosen = visibleTexts()
                shot("0-setup-changed")
                note("the setup shows the changed choice: ${chosen != pristine}")
                nav!!.openHelp(HelpTopic.RULES); advance(500)
                shot("1-help-over-setup")
                note("help is shown: ${exists("勝ち負け")}, the setup under it is not readable: ${!exists("デュエル準備")}")
                note("back handled by the help: ${back()}"); advance(500)
                shot("2-setup-again")
                note("the choice is still there: ${visibleTexts() == chosen}")
                note("one more back leaves the setup: ${back()}"); advance(400)
                note("home again: ${exists("自分だけのカードを作って戦う")}")
                strip(scale = 0.3f)
            }
        },

        // 遊び方を開いたまま画面を作り直されても、同じ章の同じ位置に戻る。
        // 章は開いたとき（ルール）から替えておく。替えた先が残っていれば、章も保存されている。
        "shell-help-recreate" to {
            val repo = freshRepository()
            var nav: AppNav? = null
            val recreator = Recreator()
            scene("shell-help-recreate", { Recreatable(recreator) { AppWithNav(repo) { nav = it } } }) {
                tap("カードを作る"); advance(400)
                nav!!.openHelp(HelpTopic.RULES); advance(500)
                press("効果の書き方"); advance(400)
                press("番号"); advance(700)
                shot("0-before")
                val anchor = pageAnchor(HelpTopic.EFFECT_TEXT)
                val before = scrollOf(anchor).first
                val saved = recreator.recreate(this)
                advance(300)
                shot("1-after-recreate")
                note("saved value types: $saved")
                note("still on the chapter that was switched to: ${exists("番号の前に書くか") && !exists("お互いのライフ")}, " +
                    "at the same position (${before}px): ${scrollOf(anchor).first == before}")
                note("back handled: ${back()}"); advance(400)
                note("under it is the card list: ${exists("名前・効果・種族で検索")}")
                strip(scale = 0.3f)
            }
        }
    )
}
