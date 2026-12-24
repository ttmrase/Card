@file:OptIn(ExperimentalTestApi::class)

package render

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.click
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import com.cardforge.data.DefaultData
import com.cardforge.data.LibraryRepository
import com.cardforge.model.Library
import com.cardforge.ui.theme.CardForgeTheme
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File

/** 画面の大きさ（dp）と密度。一般的な縦長スマホに合わせる。 */
const val W_DP = 400
const val H_DP = 860
const val DENSITY = 2f

val outDir: File = File(System.getProperty("render.out", "shots")).apply { mkdirs() }

/** 初期データ入りのライブラリ。呼ぶたびに新しい保存先を使う。 */
fun freshRepository(): LibraryRepository {
    val dir = File("files-${System.nanoTime()}").apply { mkdirs() }
    System.setProperty("cardforge.files", dir.absolutePath)
    // 初期データの ID は、アプリでは起動のたびに乱数で決まる。イラストの無いカードの絵は ID から決まるので、そのままだと
    // 同じコミットを2回撮っても、カードの絵がどれも変わる（前後を見比べるときに、直した所がその違いに埋もれる）。
    // ここでは、ID を「出てくる順の番号」から作った決まった値に置き換えてから読ませる。
    File(dir, "library.json").writeText(
        stableIds(kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(Library.serializer(), DefaultData.seed()))
    )
    return LibraryRepository(Context()).also { it.load(); lastRepository = it }
}

/** [text] の中の UUID を、出てくる順に「いつも同じ値」へ置き換える（同じ UUID は同じ値になるので、指し先は変わらない）。 */
private fun stableIds(text: String): String {
    val seen = HashMap<String, String>()
    return Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").replace(text) { match ->
        seen.getOrPut(match.value) { java.util.UUID.nameUUIDFromBytes("card-forge-${seen.size}".toByteArray()).toString() }
    }
}

/** いちばん最後に作ったライブラリ。場面の画面に属性・種族の名前を渡すのに使う。 */
private var lastRepository: LibraryRepository? = null

/**
 * アプリでは AppRoot が配るもの（属性・種族の名前）を、画面を直接置く場面にも配る。
 * これが無いと、カードの絵が属性の色・種族の紋章にならない。
 */
@Composable
private fun AppLocals(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        com.cardforge.ui.LocalMasterData provides lastRepository?.library?.master,
        content = content
    )
}

/**
 * 1つの場面。画面を出し、時間を進めたりタップしたりしながら、好きなところで撮る。
 *
 * 時間は自動では進まない。[advance] で進める（1コマ 16ms 刻み）。
 */
class Scene(private val name: String, private val test: DesktopComposeUiTest, val wDp: Int = W_DP, val hDp: Int = H_DP, val density: Float = DENSITY) {
    private var shotIndex = 0
    private val frames = mutableListOf<Pair<String, ByteArray>>()

    /**
     * UI スレッド（コンポーズと、画面の置き場のコルーチンが動くスレッド）で [block] を動かし、その値を返す。デュエルの
     * コントローラの入口（act・resolve〜・cancelPrompt など）、エンジンへの問い合わせ、盤面の状態の書き換えは、ここから呼ぶ。
     * 場面のスクリプトはテストのスレッドで動くが、画面の置き場のディスパッチャ（FlushCoroutineDispatcher）は呼んだスレッドで
     * その場で動かすので、エンジンがテストのスレッドで、UI スレッドの描画と同時に動いていた。エンジンの「もしも」の盤面
     * （スナップショット）と UI スレッドの状態の反映が互いのロックを待ち、場面が止まったまま動かなくなっていた
     * （レビュー b5 の RC-2、jstack で確かめたデッドロック）。実機では、画面の操作はどれも UI スレッドから呼ばれる。
     */
    fun <T> ui(block: () -> T): T = test.runOnUiThread(block)

    /** [ms] ミリ秒ぶん、実機と同じ 16ms 刻みでコマを進める。 */
    fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(16L, left)
            test.mainClock.advanceTimeBy(step)
            left -= step
        }
        test.waitForIdleQuietly()
    }

    /** いまの画面を PNG に撮る。[label] を付けるとファイル名に入る。 */
    fun shot(label: String? = null): File {
        val bitmap = test.onRoot().captureToImageCompat(test)
        val bytes = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)!!.bytes
        val suffix = label ?: "%02d".format(shotIndex)
        shotIndex++
        frames += suffix to bytes
        return File(outDir, "$name-$suffix.png").also {
            it.writeBytes(bytes)
            println("shot: ${it.name}")
        }
    }

    /**
     * その文字の要素。ぴったり同じ文言の要素があればそれを優先し、無ければ「含む」もので探す
     * （「保存」で、後ろの画面の「保存して戻る」に当たらないように）。見つからなければ例外。
     */
    fun node(text: String, index: Int = 0): SemanticsNodeInteraction {
        val exact = test.onAllNodes(hasText(text, substring = false), useUnmergedTree = false)
        if (exact.fetchSemanticsNodes().size > index) return exact[index]
        return test.onAllNodes(hasText(text, substring = true), useUnmergedTree = false)[index]
    }

    fun exists(text: String): Boolean =
        test.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /**
     * その文字の要素が画面に入るまで、画面をなぞってスクロールする。
     * （performScrollTo は時間を手で進める設定だと戻ってこないので使わない）
     */
    fun bringIntoView(text: String, index: Int = 0) {
        var lastY = Float.NaN
        repeat(14) {
            val n = node(text, index).fetchSemanticsNode()
            val centerY = (n.positionInWindow.y + n.size.height / 2f) / density
            // なぞっても動かない要素（下の固定バーやシートのボタン）は、そのまま押す。
            if (centerY == lastY) return
            lastY = centerY
            val top = 150f
            val bottom = hDp - 120f
            if (centerY in top..bottom) return
            val maxD = hDp * 0.6f
            val delta = if (centerY > bottom) minOf(centerY - (hDp / 2f), maxD) else maxOf(centerY - (hDp / 2f), -maxD)
            val from = if (delta > 0) hDp * 0.82f else hDp * 0.23f
            swipe(wDp / 2f, from, wDp / 2f, from - delta, ms = 400)
        }
    }

    /** その文字の要素をタップする。画面外ならスクロールしてから。 */
    fun tap(text: String, index: Int = 0) {
        bringIntoView(text, index)
        node(text, index).performClick()
        advance(150)
    }

    /** スクロールせずに、その場でタップする（シートやダイアログの下端に固定されたボタン用）。 */
    fun tapNow(text: String, index: Int = 0) {
        node(text, index).performClick()
        advance(150)
    }

    fun longPress(text: String, index: Int = 0) {
        bringIntoView(text, index)
        node(text, index).performTouchInput { longClick() }
        advance(200)
    }

    /** いちばん手前の窓（ダイアログやシートが開いていればそれ）。onRoot() は窓が2つ以上あると失敗する。 */
    private fun topRoot(): SemanticsNodeInteraction = test.onAllNodes(isRoot()).onLast()

    // performTouchInput { } の中では density が「その要素の密度（1.0）」を指してしまうので、
    // 場面の密度は外で変数に取ってから使う。

    /** 画面上の位置（dp）をタップする。文字で指せないカードなどに使う。 */
    fun tapAt(xDp: Float, yDp: Float) {
        val px = density
        topRoot().performTouchInput { click(Offset(xDp * px, yDp * px)) }
        advance(120)
    }

    fun longPressAt(xDp: Float, yDp: Float) {
        val px = density
        topRoot().performTouchInput { longClick(Offset(xDp * px, yDp * px)) }
        advance(200)
    }

    /** 画面を指でなぞる（dp）。上へなぞれば下へスクロールする。 */
    fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float, ms: Long = 300) {
        val px = density
        topRoot().performTouchInput {
            swipe(Offset(fromX * px, fromY * px), Offset(toX * px, toY * px), ms)
        }
        advance(400)
    }

    fun type(text: String, intoNodeWithText: String) {
        node(intoNodeWithText).performTextInput(text)
        advance(100)
    }

    /** 見えている文字の一覧（デバッグ用）。タップ先の文言を調べるのに使う。 */
    fun dumpTexts(): List<String> =
        test.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any") { true })
            .fetchSemanticsNodes()
            .flatMap { n ->
                n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                    ?.map { it.text }.orEmpty()
            }

    /** contentDescription で要素をタップする（アイコンボタン用）。 */
    fun tapDesc(desc: String, index: Int = 0) {
        test.onAllNodes(androidx.compose.ui.test.hasContentDescription(desc, substring = true))[index].performClick()
        advance(150)
    }

    /** クリックできる要素の一覧（画面内のみ）: 大きさ(dp)・文言・contentDescription。タッチ領域の監査用。 */
    fun dumpClickables(tag: String = "") {
        val nodes = test.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("clickable") {
            it.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }).fetchSemanticsNodes()
        val out = StringBuilder("-- clickables $name $tag\n")
        nodes.forEach { n ->
            val w = n.size.width / density
            val h = n.size.height / density
            val x = n.positionInRoot.x / density
            val y = n.positionInRoot.y / density
            if (y + h < 0 || y > hDp || n.touchBoundsInRoot.height <= 0f) return@forEach
            val text = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString("|") { it.text }
            val cd = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.joinToString("|")
            val role = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role)
            val hasLong = n.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
            val flag = if (w < 47.5f || h < 47.5f) (if (w < 39.5f || h < 39.5f) "TINY " else "small") else "ok   "
            val named = if (text.isNullOrBlank() && cd.isNullOrBlank()) " UNNAMED" else ""
            out.append("  [%s] %.0fx%.0f at(%.0f,%.0f) role=%s long=%s text=%s cd=%s%s\n".format(flag, w, h, x, y, role, hasLong, text?.take(28), cd, named))
        }
        File(outDir, "clickables-$name${if (tag.isEmpty()) "" else "-$tag"}.txt").writeText(out.toString())
        println("clickables: $name $tag")
    }

    /** 撮ったコマを横に並べた1枚も書き出す（演出の流れを見るのに使う）。 */
    fun strip(scale: Float = 0.4f, cropTopDp: Int = 0, cropHeightDp: Int = hDp) {
        if (frames.isEmpty()) return
        val fullW = (wDp * density).toInt()
        val top = (cropTopDp * density)
        val hPx = (cropHeightDp * density)
        val cellW = (fullW * scale).toInt()
        val cellH = (hPx * scale).toInt()
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(cellW * frames.size, cellH)
        frames.forEachIndexed { i, (_, bytes) ->
            val image = Image.makeFromEncoded(bytes)
            surface.canvas.drawImageRect(
                image,
                org.jetbrains.skia.Rect.makeXYWH(0f, top, fullW.toFloat(), hPx),
                org.jetbrains.skia.Rect.makeXYWH((i * cellW).toFloat(), 0f, cellW.toFloat(), cellH.toFloat())
            )
        }
        val file = File(outDir, "$name-strip.png")
        file.writeBytes(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        println("strip: ${file.name} (${frames.size} frames)")
    }
}

private fun DesktopComposeUiTest.waitForIdleQuietly() {
    runCatching { waitForIdle() }
}

private fun SemanticsNodeInteraction.captureToImageCompat(test: DesktopComposeUiTest): org.jetbrains.skia.Bitmap {
    @Suppress("UNUSED_VARIABLE") val unused = this
    return test.captureToImage().asSkiaBitmap()
}

/** 場面を1つ実行する。[content] は CardForgeTheme の中に置かれる。 */
fun scene(name: String, content: @Composable () -> Unit, script: Scene.() -> Unit) {
    runDesktopComposeUiTest(
        width = (W_DP * DENSITY).toInt(),
        height = (H_DP * DENSITY).toInt()
    ) {
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(DENSITY)) {
                CardForgeTheme { AppLocals(content) }
            }
        }
        val s = Scene(name, this)
        s.advance(64)
        try {
            s.script()
        } catch (t: Throwable) {
            println("scene $name FAILED: ${t::class.simpleName}: ${t.message?.lineSequence()?.firstOrNull()}")
            runCatching { s.shot("error") }
        }
    }
}


/** 画面の大きさ・文字の拡大率・キーボードの高さを変えて場面を実行する。 */
fun sceneAt(
    name: String,
    wDp: Int = W_DP,
    hDp: Int = H_DP,
    fontScale: Float = 1f,
    imeDp: Int = 0,
    density: Float = DENSITY,
    content: @Composable () -> Unit,
    script: Scene.() -> Unit
) {
    runDesktopComposeUiTest(
        width = (wDp * density).toInt(),
        height = (hDp * density).toInt()
    ) {
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                CardForgeTheme { AppLocals {
                    if (imeDp > 0) {
                        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
                            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f).fillMaxWidth()) { content() }
                            androidx.compose.foundation.layout.Box(
                                androidx.compose.ui.Modifier.fillMaxWidth().height(imeDp.dp)
                                    .background(androidx.compose.ui.graphics.Color(0xFF30343A)),
                                contentAlignment = androidx.compose.ui.Alignment.Center
                            ) { androidx.compose.material3.Text("[ キーボード ${imeDp}dp ]", color = androidx.compose.ui.graphics.Color.White) }
                        }
                    } else content()
                } }
            }
        }
        val s = Scene(name, this, wDp, hDp, density)
        s.advance(64)
        try {
            s.script()
        } catch (t: Throwable) {
            println("scene $name FAILED: ${t::class.simpleName}: ${t.message?.lineSequence()?.firstOrNull()}")
            runCatching { s.shot("error") }
        }
    }
}

/** 同じコマの中で2回タップする（連打・2本指の同時押しを再現する）。 */
fun SemanticsNodeInteraction.doubleTapSameFrame() {
    performTouchInput {
        down(center); up()
        down(center); up()
    }
}
