@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, ExperimentalLayoutApi::class)

package render

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.cardforge.data.MasterKind
import com.cardforge.data.checkName
import com.cardforge.data.deckProblems
import com.cardforge.game.BoardSignalKind
import com.cardforge.model.CardDef
import com.cardforge.model.CardIssue
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.EffectPart
import com.cardforge.model.IssueCode
import com.cardforge.model.IssueSeverity
import com.cardforge.model.IssueTarget
import com.cardforge.model.Library
import com.cardforge.model.SaveCheck
import com.cardforge.model.checkBeforeSave
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import com.cardforge.model.Phase
import com.cardforge.model.newId
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.*
import com.cardforge.ui.theme.*
import kotlinx.coroutines.launch

/**
 * 共通部品（ボタン・チップ・入力欄）の見本の場面。書き方は Scenes.kt と README を参照。
 *
 * どの場面も 400x860・文字1.0倍 と 360x640・文字1.3倍 の2通りで、背景を Ink / Surface1 / Surface2 に
 * 切り替えながら撮る（ファイル名は <場面>-<大きさ>-<ページ>-<背景>.png）。
 */
object ComponentScenes {
    init {
        // 場面が失敗したときの理由は日本語で書いてある。標準出力が既定の文字コードのままだと「?」の並びになって
        // 読めないので、UTF-8 にする（場面の一覧を作るときに1度だけ。ほかの場面の出力も読めるようになる）。
        System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"))
    }

    private data class Variant(val key: String, val w: Int, val h: Int, val fs: Float)

    private val variants = listOf(
        Variant("400", 400, 860, 1.0f),
        Variant("360fs13", 360, 640, 1.3f)
    )

    /**
     * 上の2通りに、決定 11 の2通り（360x640・文字1.0倍、400x860・文字1.3倍）を足した4通り。
     * カードの絵と、作り直した部品の場面はこちらで撮る（狭くて文字の大きい 360x640・1.3倍で、押すものが
     * 画面の外へ出ていないかまで見る）。
     */
    private val allSizes = variants + listOf(
        Variant("360", 360, 640, 1.0f),
        Variant("400fs13", 400, 860, 1.3f)
    )

    private val backgrounds: List<Pair<String, Color>> = listOf("ink" to Ink, "s1" to Surface1, "s2" to Surface2)

    /** 見本の1ページ。名前と中身。 */
    private class Page(val key: String, val content: @Composable () -> Unit)

    /**
     * ページ×背景の全部を、2通りの大きさで撮る。[extra] は全ページを撮ったあとの追加の操作（押した状態など）。
     */
    private fun gallery(name: String, pages: List<Page>, extra: Scene.(setPage: (Int) -> Unit, setBg: (Int) -> Unit) -> Unit = { _, _ -> }) {
        for (v in variants) {
            var page by mutableIntStateOf(0)
            var bg by mutableIntStateOf(0)
            sceneAt("$name-${v.key}", v.w, v.h, v.fs, content = {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(backgrounds[bg].second)
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        pages[page].content()
                    }
                }
            }) {
                for (p in pages.indices) {
                    for (b in backgrounds.indices) {
                        page = p
                        bg = b
                        advance(250)
                        shot("${pages[p].key}-${backgrounds[b].first}")
                    }
                }
                extra({ page = it; advance(250) }, { bg = it; advance(250) })
            }
        }
    }

    // ---- 場面の中で使う操作 ----
    // Scene.tap は押す前に画面をなぞって要素を中ほどへ送ろうとする。シートやダイアログの下端のボタンは
    // 送れないうえ、なぞった指がシートに当たってしまうので、ここでは「送らずに押す」「要素を基準になぞる」
    // を別に用意している（要素を基準にするので、画面の大きさが変わってもずれない）。

    /** 送らずに、その文字の要素をそのまま押す。 */
    private fun Scene.tapNow(text: String, index: Int = 0) {
        node(text, index).performClick()
        advance(150)
    }

    /**
     * [anchor]（見えている要素）と同じ横位置で、画面の縦位置 [fromYDp] から [toYDp] まで指でなぞる。
     * 上へなぞれば下へ送られ、シートの見出しを下へなぞればシートを引き下げる。
     */
    private fun Scene.drag(anchor: String, fromYDp: Float, toYDp: Float, ms: Long = 300) {
        val n = node(anchor)
        val top = n.fetchSemanticsNode().positionInWindow.y
        val d = density
        n.performTouchInput {
            val from = Offset(center.x, fromYDp * d - top)
            val to = Offset(center.x, toYDp * d - top)
            val steps = 12
            down(from)
            for (i in 1..steps) moveTo(from + (to - from) * (i / steps.toFloat()), delayMillis = ms / steps)
            // 離す前に少し止める（勢いが残ると、送りが続いている間の次のタップが「止める」だけに使われてしまう）。
            advanceEventTime(250)
            moveTo(to)
            up()
        }
        advance(400)
    }

    /** その文字の要素をつかんで、画面の下の端近くまで引き下げる（シートを引いて閉じる動き）。 */
    private fun Scene.dragDown(text: String) {
        val n = node(text).fetchSemanticsNode()
        val y = (n.positionInWindow.y + n.size.height / 2f) / density
        drag(text, y, hDp - 8f, ms = 200)
    }

    /**
     * [find] の要素が画面の中ほどに来るまで、[anchor] の横位置で画面をなぞって送る。
     * [anchor] には、送っても動かない見えている要素（ダイアログの題など）を渡す。
     */
    private fun Scene.reveal(anchor: String, find: () -> androidx.compose.ui.test.SemanticsNodeInteraction) {
        repeat(8) {
            val n = find().fetchSemanticsNode()
            val centerY = (n.positionInWindow.y + n.size.height / 2f) / density
            if (centerY in hDp * 0.34f..hDp * 0.78f) return
            val delta = (centerY - hDp * 0.56f).coerceIn(-hDp * 0.35f, hDp * 0.35f)
            drag(anchor, hDp * 0.6f, hDp * 0.6f - delta)
        }
    }

    // ---- 確かめるための道具 ----
    // 見本を撮るだけでは、直したはずの崩れが戻っても気付けない。大きさや省略の有無を数字で確かめ、
    // 違っていたら例外にする（場面の実行結果に「scene … FAILED」と出る）。

    /** 場面の中の、部品を探したり動かしたりする口。Scene.test は private なので、ここだけ反射で取り出す。 */
    private fun Scene.ui(): androidx.compose.ui.test.DesktopComposeUiTest =
        Scene::class.java.getDeclaredField("test").apply { isAccessible = true }.get(this)
            as androidx.compose.ui.test.DesktopComposeUiTest

    /** ぴったりその文言の要素すべての幅（px）。 */
    private fun Scene.widthsOf(text: String): List<Int> =
        ui().onAllNodes(androidx.compose.ui.test.hasText(text, substring = false)).fetchSemanticsNodes().map { it.size.width }

    /**
     * [labels] のそれぞれについて、その文言の要素が2つ以上あり、どれも同じ幅であることを確かめる。
     * 「横に送れる行に置いたもの」と「折り返す行に置いた同じもの」を比べるのに使う。
     */
    private fun Scene.checkSameWidth(labels: List<String>) {
        for (label in labels) {
            val widths = widthsOf(label)
            check(widths.size >= 2) { "「$label」が ${widths.size} 個しか見つからない（比べる相手が無い）" }
            check(widths.max() - widths.min() <= 1) { "「$label」の幅がそろっていない: $widths px" }
        }
    }

    /**
     * その文字を含む文が、省略（…）や行の切り捨てをされずに全部描かれているか。
     *
     * TextLayoutResult.hasVisualOverflow は使わない（折り返せる1行の文では、文字が欠けていなくても、
     * 文字の幅が渡された幅より狭いだけで true になる）。行ごとに「省略された・右にはみ出した・最後まで無い」を見る。
     */
    private fun Scene.shownInFull(text: String): Boolean {
        val nodes = ui().onAllNodes(androidx.compose.ui.test.hasText(text, substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
        check(nodes.isNotEmpty()) { "「$text」が見つからない" }
        return nodes.all { n ->
            val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            n.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
            out.isNotEmpty() && out.none { it.isCut() }
        }
    }

    private fun androidx.compose.ui.text.TextLayoutResult.isCut(): Boolean =
        didOverflowHeight ||
            (0 until lineCount).any { isLineEllipsized(it) || getLineRight(it) > size.width + 0.5f } ||
            getLineEnd(lineCount - 1) < layoutInput.text.length

    @Composable
    private fun Caption(text: String) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted)
    }

    /**
     * 見本を横に並べ、入りきらなければ折り返す行。
     * FlowRowSimple と違いチップの「群」の扱い（40dp・48dpを確保しない）にはしないので、1列の見本に使える。
     */
    @Composable
    private fun Wrap(gap: Int = 8, content: @Composable () -> Unit) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(gap.dp),
            verticalArrangement = Arrangement.spacedBy(gap.dp)
        ) { content() }
    }

    // ------------------------------------------------------------------ ボタン

    private val buttonPages = listOf(
        Page("main") {
            Caption("PrimaryButton（ふつう / アイコン / 無効 / 処理中）")
            PrimaryButton("保存する", Modifier.fillMaxWidth()) {}
            Wrap {
                PrimaryButton("保存", icon = Icons.Rounded.Save) {}
                PrimaryButton("保存", enabled = false) {}
                PrimaryButton("書き出し中", loading = true) {}
            }
            Caption("GoldButton（デュエルを始める系だけ）")
            GoldButton("デュエル開始", Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow) {}
            Wrap {
                GoldButton("もう一度") {}
                GoldButton("もう一度", enabled = false) {}
            }
            Caption("SecondaryButton")
            Wrap {
                SecondaryButton("効果②を追加") {}
                SecondaryButton("読み込む", icon = Icons.Rounded.FileDownload) {}
                SecondaryButton("無効", enabled = false) {}
            }
            Caption("OutlineButton")
            Wrap {
                OutlineButton("戻る") {}
                OutlineButton("書き出す", icon = Icons.Rounded.FileUpload) {}
                OutlineButton("無効", enabled = false) {}
            }
        },
        Page("more") {
            Caption("TextAction / DangerTextAction（ダイアログの下に並ぶ形）")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextAction("キャンセル") {}
                DangerTextAction("削除") {}
            }
            Wrap {
                TextAction("追加・編集", icon = Icons.Rounded.Save) {}
                TextAction("無効", enabled = false) {}
                DangerTextAction("無効", enabled = false) {}
            }
            Caption("DangerButton")
            Wrap {
                DangerButton("デュエルを終了する") {}
                DangerButton("削除", icon = Icons.Rounded.Delete) {}
                DangerButton("無効", enabled = false) {}
            }
            Caption("CompactButton（盤面用 40dp）")
            Wrap(12) {
                CompactButton("次へ", ButtonVariant.Primary) {}
                CompactButton("ターン終了", ButtonVariant.Outline) {}
                CompactButton("直接攻撃", ButtonVariant.Danger) {}
            }
            Wrap(12) {
                CompactButton("決定", ButtonVariant.Gold) {}
                CompactButton("やめる", ButtonVariant.Secondary) {}
                CompactButton("無効", ButtonVariant.Primary, enabled = false) {}
            }
            Caption("長いラベルは2行まで折り返す（下のバーに2つ並べた形）")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlineButton("変更を捨てて前の画面に戻る", Modifier.weight(1f)) {}
                PrimaryButton("このカードを保存してデッキに入れる", Modifier.weight(1f)) {}
            }
            Caption("押下中の見た目（左を押したまま撮る・右は比べる用）")
            Wrap(12) {
                PrimaryButton("押している") {}
                PrimaryButton("押していない") {}
                GoldButton("金を押す") {}
                OutlineButton("枠を押す") {}
            }
        }
    )

    // ------------------------------------------------------------------ チップ

    private val chipPages = listOf(
        Page("choice") {
            Caption("ChoiceChip 1列（見た目36dp・押せる範囲48dp）: 未選択 / 選択 / 種類の色")
            Wrap {
                ChoiceChip("すべて", selected = true) {}
                CardKind.all.forEach { kind ->
                    ChoiceChip(kind.label, selected = kind == CardKind.SPELL, color = kindColor(kind)) {}
                }
            }
            Wrap {
                CardKind.all.forEach { kind -> ChoiceChip(kind.label, selected = true, color = kindColor(kind)) {} }
                ChoiceChip("金", selected = true, color = Gold) {}
            }
            Caption("無効（未選択 / 選択）")
            Wrap {
                ChoiceChip("選べない", selected = false, enabled = false) {}
                ChoiceChip("選べない", selected = true, enabled = false) {}
            }
            Caption("FlowRowSimple の中（40dp・48dpは確保しない）・いくつも選ぶ群はチェック付き")
            FlowRowSimple {
                listOf("手札", "デッキ", "墓地", "除外", "モンスターゾーン", "魔法・罠ゾーン").forEachIndexed { i, s ->
                    ChoiceChip(s, selected = i == 2 || i == 4, multi = true) {}
                }
            }
            FlowRowSimple {
                listOf("アララギ", "機械騎士", "古代の遺産を受け継ぐ者たちの長い名前のカテゴリ").forEachIndexed { i, s ->
                    ChoiceChip("「$s」", selected = i != 1, color = Gold, multi = true) {}
                }
            }
            Caption("ChoiceChipRow（少ない選択肢のドロップダウンの代わり）")
            ChoiceChipRow(listOf("自分", "相手", "お互い"), "相手", { it }, label = "対象プレイヤー") {}
        },
        Page("others") {
            Caption("ActionChip（単独 / 無効 / アイコン無し）")
            Wrap {
                ActionChip("条件を追加") {}
                ActionChip("追加", enabled = false) {}
                ActionChip("すべて選ぶ", icon = null) {}
            }
            Caption("InputChip（✕ で外す）＋ ActionChip を群に並べた形")
            FlowRowSimple {
                InputChip("モンスター") {}
                InputChip("レベル4以下", color = Gold) {}
                InputChip("名前に「アララギ」を含むとても長い条件のチップは、折り返して終わりまで見せる") {}
                ActionChip("条件を追加") {}
            }
            Caption("Tag（押せない札）: 種類の色 / 目立たない色")
            Wrap(6) {
                CardKind.all.forEach { kind -> Tag(kind.label, color = kindColor(kind)) }
                Tag("効果")
                Tag("永続")
                Tag("トークン", color = Gold)
                Tag("上昇", color = Boost)
                Tag("禁止", color = Danger)
            }
            Caption("従来の Chip(...)（引数から見分ける）: 1列")
            Wrap {
                Chip("すべて", selected = true) {}
                Chip("魔法", selected = false, color = SpellColor) {}
                Chip("罠", selected = true, color = TrapColor) {}
                Chip("魔法", selected = true, color = SpellColor)
                Chip("効果")
            }
            Caption("従来の Chip(...): 群")
            FlowRowSimple {
                Chip("モンスター ✕", selected = true) {}
                Chip("「アララギ」 ✕", selected = true) {}
                Chip("＋ 条件を追加") {}
                Chip("任意", selected = true) {}
                Chip("強制") {}
            }
        },
        Page("legacy") {
            var picked by remember { mutableStateOf(setOf("＋強化")) }
            Caption("従来の「… ✕」: 長い条件は折り返して終わりまで読める（「を除く」が切れない）")
            FlowRowSimple {
                Chip("闇属性／光属性／ドラゴン族／戦士族／名前に「アララギ」／攻撃力1500以上 ✕", selected = true) {}
                Chip("このカードの効果で特殊召喚されたを除く ✕", selected = true) {}
                Chip("＋ 「または」でつなぐ条件を追加") {}
            }
            Caption("プレイヤーが付けた名前（＋強化 / 封印✕ / ふつう）は、選ぶチップのまま")
            FlowRowSimple {
                listOf("＋強化", "封印✕", "ふつう").forEach { name ->
                    Chip(name, selected = name in picked, color = Gold) {
                        picked = if (name in picked) picked - name else picked + name
                    }
                }
            }
            Caption("InputChip: 長い中身・本体も押せる形")
            FlowRowSimple {
                InputChip("レベル4以下の闇属性・ドラゴン族モンスターで、このカードの効果で特殊召喚されたものを除く") {}
                InputChip("押すと編集", onClick = {}) {}
            }
        }
    )

    // ------------------------------------------------------------------ 横に送れる行

    private val scrollKinds = listOf("すべて", "モンスター", "魔法", "罠", "トークン", "効果モンスター", "永続魔法")

    /**
     * チップとボタンを、横に送れる行（LazyRow・horizontalScroll）に置いた見本。
     * 各行のすぐ下に、同じものを折り返す行に置いた「比べる相手」を並べる（幅が同じでなければ崩れている）。
     */
    @Composable
    private fun ScrollRowsHost() {
        var kind by remember { mutableStateOf("すべて") }
        Column(
            Modifier
                .fillMaxSize()
                .background(Ink)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Caption("LazyRow { ChoiceChip }（一覧の絞り込みの形）")
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(scrollKinds.size) { i ->
                    ChoiceChip(scrollKinds[i], selected = scrollKinds[i] == kind) { kind = scrollKinds[i] }
                }
            }
            Caption("Row(horizontalScroll) { ChoiceChip }")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                scrollKinds.forEach { ChoiceChip(it, selected = it == kind) { kind = it } }
            }
            Caption("比べる相手: 折り返す行")
            Wrap { scrollKinds.forEach { ChoiceChip(it, selected = it == kind) { kind = it } } }

            Caption("Row(horizontalScroll) { ChoiceChip(multi) / ActionChip / InputChip / 従来の Chip / Tag }")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { MixedChips() }
            Caption("比べる相手: 折り返す行")
            Wrap { MixedChips() }

            Caption("Row(horizontalScroll) { ボタン }")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { MixedButtons() }
            Caption("比べる相手: 折り返す行")
            Wrap { MixedButtons() }
        }
    }

    private val mixedChipLabels = listOf("手札から", "条件を足す", "闇属性", "従来のチップ", "足す", "外すもの")
    private val mixedButtonLabels = listOf("デッキを保存する", "やめておく", "くわしく見る", "ターン終了", "もう一度")

    @Composable
    private fun MixedChips() {
        ChoiceChip("手札から", selected = true, multi = true) {}
        ActionChip("条件を足す") {}
        InputChip("闇属性") {}
        Chip("従来のチップ", selected = true) {}
        Chip("＋ 足す") {}
        Chip("外すもの ✕", selected = true) {}
        Tag("タグ", color = Gold)
    }

    @Composable
    private fun MixedButtons() {
        PrimaryButton("デッキを保存する", icon = Icons.Rounded.Save) {}
        OutlineButton("やめておく") {}
        TextAction("くわしく見る") {}
        CompactButton("ターン終了", ButtonVariant.Primary) {}
        GoldButton("もう一度") {}
    }

    // ------------------------------------------------------------------ 入力欄

    private val fieldPages = listOf(
        Page("toggle") {
            var a by remember { mutableStateOf(false) }
            var b by remember { mutableStateOf(true) }
            var s1 by remember { mutableStateOf(true) }
            var s2 by remember { mutableStateOf(false) }
            Caption("LabeledCheckbox（行のどこを押しても切り替わる）")
            LabeledCheckbox("トークンにする", a) { a = it }
            LabeledCheckbox(
                "通常召喚できない", b,
                supporting = "特殊召喚でしか出せないモンスターになります。効果で出す方法を別に用意してください。"
            ) { b = it }
            LabeledCheckbox("選べない（無効）", false, enabled = false) {}
            LabeledCheckbox("選べない（無効・チェックあり）", true, enabled = false) {}
            Caption("LabeledSwitch")
            LabeledSwitch("効果音を鳴らす", s1) { s1 = it }
            LabeledSwitch("ターン終了の前に確かめる", s2, supporting = "攻撃できるモンスターが残っているときだけ聞きます。") { s2 = it }
            LabeledSwitch("切り替えられない（無効）", true, enabled = false) {}
        },
        Page("text") {
            var name by remember { mutableStateOf("アララギの守護竜") }
            var empty by remember { mutableStateOf("") }
            var flavor by remember { mutableStateOf("古の森を守る竜。その咆哮は侵入者の足をすくませるという。") }
            var q1 by remember { mutableStateOf("") }
            var q2 by remember { mutableStateOf("アララギ") }
            Caption("AppTextField（入力済み / 空＋例 / エラー / 補足 / 複数行 / 無効）")
            AppTextField(name, { name = it }, "カード名")
            AppTextField(empty, { empty = it }, "デッキ名", placeholder = "例: アララギ速攻")
            AppTextField("", {}, "カード名（エラー）", error = "カード名を入力してください")
            AppTextField("機械騎士", {}, "カテゴリ名", supporting = "カード名に含まれなくても付けられます。")
            AppTextField(flavor, { flavor = it }, "フレーバーテキスト", singleLine = false, minLines = 2)
            AppTextField("変えられない", {}, "無効", enabled = false)
            Caption("SearchField（空 / 入力あり）")
            SearchField(q1, { q1 = it }, placeholder = "カード名で検索")
            SearchField(q2, { q2 = it }, placeholder = "カード名で検索")
        },
        Page("select") {
            var who by remember { mutableStateOf<String?>("相手") }
            var none by remember { mutableStateOf<String?>(null) }
            var level by remember { mutableIntStateOf(7) }
            Caption("SelectField / Dropdown（値あり / 未選択 / 長い値は省略 / エラー）")
            Dropdown("対象プレイヤー", listOf("自分", "相手", "お互い"), who, { it }) { who = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dropdown("属性", listOf("闇", "光", "炎"), none, { it }, Modifier.weight(1f)) { none = it }
                Dropdown(
                    "種族", listOf("ドラゴン族", "魔法使い族"), "とても長い名前の種族がここに入ります族", { it },
                    Modifier.weight(1f)
                ) {}
            }
            SelectField("デッキ", null, placeholder = "デッキを選ぶ", error = "デッキを選んでください") {}
            Dropdown("レベル（12個のメニュー）", (1..12).toList(), level, { "★".repeat(it) + "  ($it)" }) { level = it }
        },
        Page("number") {
            var atk by remember { mutableIntStateOf(2500) }
            var def by remember { mutableIntStateOf(2000) }
            var count by remember { mutableIntStateOf(1) }
            var lv by remember { mutableIntStateOf(7) }
            Caption("NumberField（そのまま / −＋付き 刻み100）")
            NumberField("枚数", count) { count = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("攻撃力", atk, Modifier.weight(1f), step = 100, min = 0) { atk = it }
                NumberField("守備力", def, Modifier.weight(1f), step = 100, min = 0) { def = it }
            }
            NumberField("攻撃力（補足つき）", atk, step = 100, min = 0, max = 5000, supporting = "0〜5000。100きざみ。") { atk = it }
            Caption("Stepper（レベル 1〜12・端では片方が無効）/ OverflowMenu")
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stepper(lv, 1..12, label = "レベル", valueText = { "★$it" }) { lv = it }
                Stepper(1, 1..3, label = "枚数（下限）") {}
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OverflowMenu { close ->
                    AppMenuItem("取り込む", icon = Icons.Rounded.FileDownload) { close() }
                    AppMenuItem("書き出す", icon = Icons.Rounded.FileUpload) { close() }
                    AppMenuItem("削除", icon = Icons.Rounded.Delete, danger = true) { close() }
                }
            }
        }
    )

    // ------------------------------------------------------------------ 数値の欄の動き

    /** 数値の欄の動きを確かめる画面。上に今の値を文字で出す（場面から読めるように）。 */
    @Composable
    private fun NumberBehaviourHost(page: Int) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Ink)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (page) {
                0 -> {
                    var atk by remember { mutableIntStateOf(1000) }
                    var lv by remember { mutableIntStateOf(4) }
                    Text("攻撃力の値=$atk レベルの値=$lv", color = OnSurface)
                    NumberField("攻撃力", atk, step = 100, min = 0) { atk = it }
                    Stepper(lv, 1..12, label = "レベル") { lv = it }
                }
                1 -> {
                    var times by remember { mutableIntStateOf(1) }
                    Text("回数の値=$times", color = OnSurface)
                    Caption("この欄だけの画面（確定キーでキーボードが閉じる）")
                    NumberField("1ターンに発動できる回数", times, max = 9999) { times = it }
                }
                2 -> {
                    var a by remember { mutableIntStateOf(1) }
                    var b by remember { mutableIntStateOf(2) }
                    var c by remember { mutableIntStateOf(3) }
                    Text("値=$a/$b/$c", color = OnSurface)
                    Caption("「次へ」を渡した欄: 次の欄へ進む。最後の欄はキーボードを閉じる。")
                    NumberField("上の欄", a, imeAction = androidx.compose.ui.text.input.ImeAction.Next) { a = it }
                    NumberField("下の欄", b) { b = it }
                    Caption("「次へ」を渡した、この先に欄が無い欄")
                    NumberField("最後の欄", c, imeAction = androidx.compose.ui.text.input.ImeAction.Next) { c = it }
                }
                else -> {
                    Caption("− ＋ 付きを2つ並べた形（4桁と5桁）")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("攻撃力", 2500, Modifier.weight(1f), step = 100, min = 0) {}
                        NumberField("守備力", 12000, Modifier.weight(1f), step = 100, min = 0) {}
                    }
                    Caption("1列")
                    NumberField("ライフ", 12000, step = 100, min = 0) {}
                    Caption("上限のある小さな数（刻み1）を3つ並べた形")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("枚数", 2, Modifier.weight(1f), step = 1, min = 0, max = 3) {}
                        NumberField("回数", 1, Modifier.weight(1f), step = 1, min = 1, max = 99) {}
                        NumberField("自由", 7, Modifier.weight(1f)) {}
                    }
                }
            }
        }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.isFocused(): Boolean =
        fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Focused) == true

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.typedText(): String =
        fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)?.text.orEmpty()

    /** 入力欄（文字を入れられる要素）のうち、その文言（ラベル）を持つもの。 */
    private fun Scene.field(label: String): androidx.compose.ui.test.SemanticsNodeInteraction =
        ui().onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasText(label))

    private fun Scene.described(description: String): androidx.compose.ui.test.SemanticsNodeInteraction =
        ui().onNode(androidx.compose.ui.test.hasContentDescription(description))

    /** 画面に出ている「…の値=N」の N。 */
    private fun Scene.shownValue(prefix: String): Int =
        Regex(Regex.escape(prefix) + "=(-?\\d+)").find(dumpTexts().joinToString(" "))!!.groupValues[1].toInt()

    /**
     * 指を置いたまま [ms] ミリ秒。本物の指のように、100ms ごとに 1px ずつ揺らす
     * （まったく動かない指では、押しっぱなしを横取りされる不具合が出ない）。
     */
    private fun Scene.holdWithJitter(target: androidx.compose.ui.test.SemanticsNodeInteraction, ms: Int) {
        target.performTouchInput { down(center) }
        repeat(ms / 100) { i ->
            advance(100)
            target.performTouchInput { moveBy(Offset(if (i % 2 == 0) 1f else -1f, 0f)) }
        }
    }

    /**
     * − ＋ 付きの数値の欄 [label] で、数字が欠けずに見えているか。
     * 数字が欄の中に収まっていること、欄が − ＋ のボタンに重なっていないことを確かめる。
     */
    private fun Scene.checkNumberVisible(label: String, step: Int) {
        val node = field(label).fetchSemanticsNode()
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        val layout = out.first()
        check(layout.getLineLeft(0) >= -0.5f && layout.getLineRight(0) <= layout.size.width + 0.5f) {
            "「$label」の数字が欄からはみ出している: ${layout.getLineLeft(0)}..${layout.getLineRight(0)} / 幅 ${layout.size.width}"
        }
        val bounds = node.boundsInRoot
        for (side in listOf("減らす", "増やす")) {
            val button = described("${label}を${step}$side").fetchSemanticsNode().boundsInRoot
            val overlap = bounds.intersect(button)
            check(overlap.width <= 1f || overlap.height <= 1f) {
                "「$label」の欄が「$side」のボタンに重なっている: 欄 $bounds / ボタン $button"
            }
        }
        check(bounds.left >= -0.5f && bounds.right <= wDp * density + 0.5f) { "「$label」の欄が画面からはみ出している: $bounds" }
    }

    // ------------------------------------------------------------------ 入れ物（ダイアログ・シート・全画面）

    /** ボタンを押すと、その入れ物が開く見本の画面。 */
    @Composable
    private fun ContainersHost() {
        var open by remember { mutableStateOf<String?>(null) }
        var picked by remember { mutableStateOf("まだ選んでいません") }
        val close = { open = null }
        ScreenScaffold(title = "入れ物の見本", onBack = {}) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Caption("ダイアログ")
                Wrap {
                    listOf("確認", "長い確認", "お知らせ", "紫のボタン", "入力つき", "3択", "止められた3択", "名前の入力").forEach { name ->
                        SecondaryButton("${name}を開く") { open = name }
                    }
                }
                Caption("シート")
                Wrap {
                    listOf("シート", "選ぶシート", "固定シート").forEach { name ->
                        SecondaryButton("${name}を開く") { open = name }
                    }
                }
                Caption("全画面")
                Wrap {
                    listOf("全画面", "押せない全画面").forEach { name ->
                        SecondaryButton("${name}を開く") { open = name }
                    }
                }
                Text("選んだもの: $picked", style = MaterialTheme.typography.bodyMedium)
            }
        }
        when (open) {
            "確認" -> ConfirmDialog(
                title = "カードを削除",
                message = "「アララギの守護竜」を削除します。このカードを使っているデッキからも取り除かれます。",
                confirmLabel = "削除",
                onConfirm = close,
                onDismiss = close
            )
            "長い確認" -> ConfirmDialog(
                title = "デュエルを終了しますか？",
                message = "いまのデュエルは記録されずに終わります。" +
                    "この文は、本文が長いときにボタンが押し出されず、本文だけが送れることを確かめるためのものです。".repeat(6),
                confirmLabel = "デュエルを終了してデッキの画面に戻る",
                onConfirm = close,
                onDismiss = close
            )
            "お知らせ" -> AppDialog(title = "書き出しました", onDismiss = close, dismissLabel = "閉じる") {
                Text("カード20枚とデッキ1個を「ダウンロード」に書き出しました。")
            }
            "紫のボタン" -> AppDialog(
                title = "効果を読み込みますか？",
                onDismiss = close,
                confirmLabel = "読み込む",
                onConfirm = close
            ) {
                Text("いまの効果は、保存してある「竜の咆哮」の内容に置き換わります。")
            }
            "入力つき" -> {
                var name by remember { mutableStateOf("") }
                AppDialog(
                    title = "カテゴリを追加",
                    onDismiss = close,
                    confirmLabel = "保存",
                    onConfirm = close,
                    confirmEnabled = name.isNotBlank(),
                    dismissOnOutsideTap = name.isEmpty()
                ) {
                    AppTextField(name, { name = it }, "カテゴリ名", placeholder = "例: アララギ")
                }
            }
            "3択", "止められた3択" -> UnsavedChangesDialog(
                // 場面の中で「保存」の文字を探して押すので、ここの結果の文には「保存」を入れない。
                onSave = { picked = "3択のいちばん上"; close() },
                onDiscard = { picked = "3択のいちばん下"; close() },
                onKeepEditing = close,
                message = "戻ると、このカードへの変更は保存されません。",
                saveEnabled = open == "3択",
                saveBlockedReason = "カード名が入っていないので、このままでは保存できません。"
            )
            "名前の入力" -> NameInputDialog(
                title = "カテゴリの名前を変更",
                initial = "守護",
                label = "カテゴリ名",
                existingNames = listOf("アララギ", "守護", "機械"),
                onDismiss = close,
                onConfirm = { picked = "名前: $it"; close() }
            )
            "シート" -> AppSheet(onDismiss = close, title = "デュエルログ", subtitle = "新しいものが上です") {
                (12 downTo 1).forEach { n ->
                    Text(
                        "ターン$n: あなたは「アララギの守護竜」を召喚した。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            "選ぶシート" -> PickerSheet(
                title = "種族を選ぶ",
                subtitle = "7つ以上の選択肢は、メニューではなくシートで出す",
                items = listOf(
                    "ドラゴン族", "魔法使い族", "戦士族", "機械族", "岩石族", "天使族", "悪魔族", "獣族",
                    "鳥獣族", "水族", "炎族", "雷族", "植物族", "昆虫族"
                ),
                selected = "機械族",
                itemLabel = { it },
                onDismiss = close
            ) { picked = it }
            "固定シート" -> {
                var chosen by remember { mutableStateOf(setOf("アララギの守護竜", "岩石の門番")) }
                AppSheet(
                    onDismiss = close,
                    title = "書き出すカードを選ぶ",
                    subtitle = "${chosen.size}枚を選択中",
                    dismissOnOutsideTap = false,
                    bottomAction = { closeSheet ->
                        OutlineButton("やめる") { closeSheet() }
                        PrimaryButton("${chosen.size}枚を書き出す", Modifier.weight(1f), enabled = chosen.isNotEmpty()) {
                            picked = "${chosen.size}枚を書き出した"
                            closeSheet()
                        }
                    }
                ) {
                    listOf(
                        "アララギの守護竜", "岩石の門番", "機械騎士アルマ", "機械騎士ヴェル", "不滅の守護者",
                        "巡りの祈り", "崩落の罠", "静寂の結界", "アララギの旗印", "累なる怨嗟", "アララギの巫女",
                        "古の番人", "竜の咆哮", "鉄壁の構え", "奈落への誘い"
                    ).forEach { name ->
                        LabeledCheckbox(name, name in chosen) { on ->
                            chosen = if (on) chosen + name else chosen - name
                        }
                    }
                }
            }
            "全画面", "押せない全画面" -> {
                var amount by remember { mutableIntStateOf(500) }
                var who by remember { mutableStateOf<String?>("相手") }
                var note by remember { mutableStateOf("") }
                val blocked = open == "押せない全画面"
                FullScreenDialog(
                    title = "効果の文を編集",
                    breadcrumb = "アララギの守護竜 › 効果① › 効果の文 2",
                    preview = {
                        EffectTextView(
                            "【効果】${who ?: "？"}に${amount}ダメージを与える。その後、自分はデッキから1枚ドローする。" +
                                if (blocked) "この見本は、文が長くなっても上の欄の高さが決まった割合で止まり、中で送れることを確かめるために、わざと長くしてあります。".repeat(3) else "",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    confirmEnabled = !blocked,
                    confirmHint = "対象が選ばれていません。「だれに」を選ぶと決定できます。",
                    onCancel = close,
                    onConfirm = {
                        picked = "${who}に${amount}ダメージ"
                        close()
                    }
                ) {
                    SectionCard("何をするか") {
                        Dropdown("述語", listOf("ダメージを与える", "ドローする", "破壊する"), "ダメージを与える", { it }) {}
                        ChoiceChipRow(listOf("自分", "相手", "お互い"), who, { it }, label = "だれに") { who = it }
                        NumberField("与える量", amount, step = 100, min = 0) { amount = it }
                    }
                    SectionCard("そのあと") {
                        LabeledCheckbox("続けて別の処理をする", true) {}
                        AppTextField(note, { note = it }, "メモ", placeholder = "自分用の覚え書き")
                        Text(
                            "ここから下は、本文が長いときに送れることを確かめるための文です。".repeat(8),
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 全画面のダイアログ（キーボードが出た高さ）

    private const val FsdBreadcrumb = "アララギの守護竜 › 効果① › 効果の文 2"
    private const val FsdHint = "対象が選ばれていません。「だれに」を選ぶと決定できます。"

    /** 全画面のダイアログを、開いたままの形で置く。[blocked] なら決定は押せず、理由が出る。 */
    @Composable
    private fun FullScreenHost(blocked: Boolean, result: (String) -> Unit) {
        var amount by remember { mutableIntStateOf(500) }
        var note by remember { mutableStateOf("") }
        var open by remember { mutableStateOf(true) }
        Box(Modifier.fillMaxSize().background(Ink)) { Text("後ろの画面", color = OnSurfaceMuted) }
        if (!open) return
        FullScreenDialog(
            title = "効果の文を編集",
            breadcrumb = FsdBreadcrumb,
            preview = {
                EffectTextView(
                    "【効果】相手に${amount}ダメージを与える。その後、自分はデッキから1枚ドローする。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmEnabled = !blocked,
            confirmHint = FsdHint,
            onCancel = { result("やめた"); open = false },
            onConfirm = { result("${amount}ダメージ／メモ「$note」"); open = false }
        ) {
            NumberField("与える量", amount, step = 100, min = 0) { amount = it }
            AppTextField(note, { note = it }, "メモ", placeholder = "自分用の覚え書き")
            Text(
                "ここから下は、本文が長いときに送れることを確かめるための文です。".repeat(6),
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
        }
    }

    /** いちばん手前の窓の中で、縦に送れる領域の高さ（dp）。上から順。全画面のダイアログでは、最後が本文。 */
    private fun Scene.scrollAreaHeights(): List<Float> =
        ui().onAllNodes(androidx.compose.ui.test.SemanticsMatcher("scrolls") {
            it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
        }).fetchSemanticsNodes().map { it.size.height / density }

    /** その要素が、切れずに全部画面に出ているか。 */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.fullyShown(): Boolean {
        val n = fetchSemanticsNode()
        return n.size.height > 0 && kotlin.math.abs(n.boundsInWindow.height - n.size.height) < 1f &&
            kotlin.math.abs(n.boundsInWindow.width - n.size.width) < 1f
    }

    // ------------------------------------------------------------------ 確かめの一覧（カード・デッキ）

    /** 効果の中の長い注意の文（確かめの側が実際に出す文）。行が3〜4行に折り返しても読めるかを見る。 */
    private fun longIssues(): List<CardIssue> = listOf(
        CardIssue(
            IssueSeverity.WARNING, IssueTarget.Clause(1, EffectPart.COST, 0),
            "「この効果を持つカード自身」を「カードを動かす」【コスト】にすることはできません（払えません）。この効果は発動できません。" +
                "このカード自身をコストにするなら、コストの種類を「このカードを墓地へ送る」か「このカードを除外する」にしてください。",
            IssueCode.SELF_MOVE_COST, effectNeverRuns = true
        ),
        CardIssue(
            IssueSeverity.WARNING, IssueTarget.Clause(0, EffectPart.STEP, 1),
            "決まった枚数のドローが、デッキの上限（60枚）より多くなっています。最後まで処理できないので、この効果は発動できません。",
            IssueCode.COUNT_OVER_DECK, effectNeverRuns = true
        ),
        CardIssue(
            IssueSeverity.WARNING, IssueTarget.Clause(0, EffectPart.LIMIT),
            "この効果は【強制】で回数の【制限】（「1ターンに1度」など）が無く、自分の処理で起きる出来事にまた誘発します。" +
                "続けて何度も発動します。止めたいときは、回数の【制限】を付けるか、【任意】にするか、「何が原因で起きたか」を" +
                "「相手の効果によって」などにしてください。",
            IssueCode.SELF_FEEDING_TRIGGER
        ),
        CardIssue(
            IssueSeverity.WARNING, IssueTarget.Common(EffectPart.CONDITION, 0),
            "この【条件】は、相手の手札・デッキのカードを中身で数えます。相手のカードが公開されている間だけ満たされます。",
            IssueCode.HIDDEN_CONDITION
        )
    )

    /** カードの確かめとデッキの確かめの見本。[page] 0 = カード、1 = デッキ、2 = 問題なし。 */
    @Composable
    private fun ChecksHost(page: Int, library: Library, jumped: (String) -> Unit) {
        var open by remember { mutableStateOf(false) }
        ScreenScaffold(title = "確かめの一覧の見本", onBack = {}) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(remember(page) { ScrollState(0) }).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (page) {
                    0 -> {
                        // 名前が空で、効果の無い魔法カード: 本物の確かめが「保存できない」を2つ返す。そこへ、効果の中の長い注意を足す。
                        val broken = CardDef(id = "broken", name = " ", kind = CardKind.SPELL)
                        val check = SaveCheck(checkBeforeSave(broken, library).issues + longIssues())
                        Caption("CheckSummaryBanner（一覧を開く前の1行）")
                        CheckSummaryBanner(check.issues.map { it.toCheckItem() }) { open = true }
                        Caption("CardCheckList（行を押すと、その欄へ）")
                        CardCheckList(check) { target -> jumped(target.label) }
                    }
                    1 -> {
                        // 3枚しか無く、同名カードが4枚、トークン入り、もう無いカード入りのデッキ。
                        val token = CardDef(id = "token-1", name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
                        val twin = library.cards.first { it.kind == CardKind.MONSTER }
                        val lib = library.copy(cards = library.cards + token)
                        val deck = Deck(id = "d", name = "確かめるデッキ", cardIds = List(4) { twin.id } + token.id + "gone-1" + "gone-2")
                        Caption("DeckCheckList（デュエルに使えない理由）")
                        DeckCheckList(lib.deckProblems(deck)) { problem -> jumped(problem.short) }
                        Caption("注意だけのとき（働かない設定・確かめておきたいこと）")
                        val notes = longIssues().map { it.toCheckItem() }
                        CheckSummaryBanner(notes)
                        CheckList(notes.takeLast(2))
                    }
                    else -> {
                        Caption("問題が無いデッキ")
                        DeckCheckList(emptyList())
                        Caption("問題が無いカード（何も出さない）")
                        CardCheckList(SaveCheck(emptyList()))
                        Text("（ここまで）", style = MaterialTheme.typography.bodySmall, color = OnSurfaceMuted)
                    }
                }
            }
        }
        if (open) {
            AppSheet(onDismiss = { open = false }, title = "カードの確かめ") {
                CardCheckList(SaveCheck(longIssues())) { target -> jumped(target.label) }
            }
        }
    }

    // ------------------------------------------------------------------ 読み上げ（役割・状態・ひとまとまりで読まれるか）

    /** 読み上げ用の印を確かめる見本。部品を1つずつ置く。 */
    @Composable
    private fun SemanticsHost(card: CardDef, master: MasterData, naming: Boolean, named: (String) -> Unit) {
        var on by remember { mutableStateOf(true) }
        var query by remember { mutableStateOf("竜") }
        Column(
            Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LabeledSwitch("効果音を鳴らす", on, supporting = "召喚や攻撃で鳴ります。") { on = it }
            LabeledCheckbox("効果を持つ", !on) { on = !it }
            FlowRowSimple {
                ChoiceChip("1つ選ぶ", selected = true) {}
                ChoiceChip("いくつも選ぶ", selected = true, multi = true) {}
                InputChip("闇属性") {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("保存している", Modifier.weight(1f), loading = true) {}
                SelectField("種族", "ドラゴン族", Modifier.weight(1f), expanded = true, error = "種族を選び直してください") {}
            }
            AppTextField("", {}, "カード名", error = "カード名を入力してください")
            SearchField(query, { query = it }, placeholder = "名前・効果・種族で検索")
            InfoBanner("カード名が入っていません。", tone = BannerTone.Danger)
            ListRow(title = "選ばれた行", supporting = "40枚", selected = true, onClickLabel = "開く", onLongClick = {}, onClick = {})
            WithMaster(master) {
                // 盤面のスロットのように、押せる枠にカードの表を入れた形。枠の中身としてまとめて読まれる。
                Box(Modifier.tapOrHold(onClick = {}, onLongClick = {}, onClickLabel = "行動を選ぶ")) {
                    CardFace(card, Modifier.width(72.dp).aspectRatio(CARD_ASPECT))
                }
            }
            CheckList(listOf(CheckItem(CheckLevel.Blocking, "カード名が空です。", place = "カード名") {}))
        }
        if (naming) {
            NameInputDialog(
                title = "属性を追加",
                initial = "",
                label = "属性の名前",
                // 保存する側と同じ決まりで確かめる（全角と半角の違いは同じ名前として扱う）。
                validate = { master.checkName(MasterKind.ATTRIBUTE, it) },
                onDismiss = { named("やめた") },
                onConfirm = { named(it) }
            )
        }
    }

    /** その文字を含む、まとめて読まれる要素の印の一覧。 */
    private fun Scene.configOf(text: String, index: Int = 0): androidx.compose.ui.semantics.SemanticsConfiguration =
        node(text, index).fetchSemanticsNode().config

    private fun androidx.compose.ui.semantics.SemanticsConfiguration.spoken(): List<String> =
        getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription).orEmpty()

    // ------------------------------------------------------------------ セクション・案内・空の状態・一覧の行

    /** セクション・案内の帯・一覧の行・空の状態の見本。[page] で切り替える。 */
    @Composable
    private fun ListsHost(page: Int, cards: List<CardDef>) {
        var last by remember { mutableStateOf("まだ何もしていません") }
        var copies by remember { mutableIntStateOf(2) }
        ScreenScaffold(title = "並べる部品の見本", onBack = {}) { padding ->
            // ページを替えたら、送った位置は先頭に戻す。
            val scroll = remember(page) { ScrollState(0) }
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (page) {
                    0 -> {
                        SectionCard("基本情報") {
                            AppTextField("アララギの守護竜", {}, "カード名")
                            Text("ふつうのセクション。見出しは金、中身の間隔は12dp。", style = MaterialTheme.typography.bodyMedium)
                        }
                        SectionCard("カテゴリ", trailing = { TextAction("追加・編集") { last = "カテゴリの編集" } }) {
                            Wrap {
                                Tag("アララギ")
                                Tag("守護")
                            }
                        }
                        SectionCard("召喚のしかた", subtitle = "レベル5以上は、自分のモンスターをリリースして出します。") {
                            LabeledSwitch("リリースの数を自分で決める", false) {}
                        }
                        SectionCard("フィールドでの枚数", subtitle = "制限なし", collapsible = true, initiallyExpanded = false) {
                            Text("畳んだ中身。", style = MaterialTheme.typography.bodyMedium)
                            NumberField("同時に出せる枚数", 1, step = 1, min = 0) {}
                        }
                        SectionCard("効果テキストの手直し（任意）", subtitle = "自動の文をそのまま使っています", collapsible = true) {
                            Text(
                                "最初から開いている、畳めるセクション。見出しの行のどこを押しても閉じる。",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Caption("InfoBanner（補足 / 案内 / エラー / 成功 / ボタン付き）")
                        InfoBanner("効果テキストは、効果の内容から自動で作られます。", tone = BannerTone.Info)
                        InfoBanner("レベル5以上のモンスターは、出すときにリリースが必要です。")
                        InfoBanner("カード名が入っていません。名前を入れると保存できます。", tone = BannerTone.Danger)
                        InfoBanner("デッキは40枚そろっています。", tone = BannerTone.Success)
                        InfoBanner("絞り込みで12枚を隠しています。", tone = BannerTone.Info, actionLabel = "解除") { last = "絞り込みを解除" }
                        Text("最後の操作: $last", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                    }
                    1 -> {
                        Caption("ListRow（絵・題・補足・タグ・右にメニュー）")
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            cards.take(3).forEachIndexed { i, c ->
                                ListRow(
                                    title = if (i == 2) c.name + "という、とても長い名前のカード" else c.name,
                                    supporting = when (c.kind) {
                                        CardKind.MONSTER -> "★${c.level}  ATK ${c.atk} / DEF ${c.def}"
                                        CardKind.SPELL -> "魔法カード"
                                        CardKind.TRAP -> "罠カード"
                                    },
                                    leading = { CardThumb(c) },
                                    tags = {
                                        Tag(c.kind.label, color = kindTextColor(c.kind))
                                        if (i == 0) Tag("効果")
                                    },
                                    trailing = {
                                        RowMenu(
                                            listOf(
                                                MenuAction("複製", Icons.Rounded.ContentCopy) { last = "${c.name}を複製" },
                                                MenuAction("削除", Icons.Rounded.Delete, danger = true) { last = "${c.name}を削除" }
                                            ),
                                            description = "${c.name}の操作"
                                        )
                                    },
                                    onClickLabel = "編集",
                                    onLongClick = { last = "${c.name}の詳細" },
                                    onClick = { last = "${c.name}を編集" }
                                )
                            }
                        }
                        Caption("右に枚数の ± / 選ばれた行 / 押せない行 / 題だけ")
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ListRow(
                                title = cards[3].name,
                                titleMaxLines = 2,
                                supporting = "デッキに${copies}枚",
                                leading = { CardThumb(cards[3]) },
                                // 右の操作が幅を取る行。タグは入りきらなければ折り返す（黙って消えない）。
                                tags = {
                                    Tag(cards[3].kind.label, color = kindTextColor(cards[3].kind))
                                    Tag("永続")
                                },
                                // 行の右に置くので、数字の欄を詰めた形にする（題に幅を残す）。
                                trailing = { Stepper(copies, 0..3, valueText = { "×$it" }, compact = true) { copies = it } },
                                // 縁のある箱を右に置くときは、右の余白をほかの三辺と同じにする。
                                trailingInset = Space.md,
                                onClickLabel = "1枚追加",
                                onLongClick = { last = "${cards[3].name}の詳細" },
                                onClick = { if (copies < 3) copies++ }
                            )
                            ListRow(
                                title = "先攻で始めるデッキ",
                                supporting = "40枚 ・ 最後に使ったデッキ",
                                selected = true,
                                onClick = { last = "デッキを選んだ" }
                            )
                            ListRow(title = "枚数が足りないデッキ", supporting = "12枚（あと28枚）", enabled = false, onClick = {})
                            ListRow(title = "題だけの行", onClick = { last = "題だけの行" })
                            ListCard(onClick = { last = "自由な中身の行" }) {
                                Text(
                                    "ListCard は中身を自由に置ける入れ物。押した跡は角の丸みの内側に収まる。",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        Text("最後の操作: $last", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                    }
                    2 -> {
                        EmptyState(
                            kind = CardKind.MONSTER,
                            title = "まだカードがありません",
                            body = "最初の1枚を作ってみましょう。ほかの人が作ったカードを取り込むこともできます。",
                            actionLabel = "カードを作る",
                            onAction = { last = "カードを作る" },
                            secondaryLabel = "ファイルから取り込む",
                            onSecondary = { last = "取り込む" }
                        )
                        EmptyState(
                            kind = null,
                            title = "デッキがありません",
                            body = "カードを選んでデッキを組むと、デュエルを始められます。",
                            actionLabel = "デッキを作る",
                            onAction = { last = "デッキを作る" }
                        )
                    }
                    else -> {
                        EmptyState(
                            kind = CardKind.SPELL,
                            title = "当てはまるカードがありません",
                            body = "「魔法」「カテゴリ: アララギ」で絞り込んでいます。",
                            actionLabel = "絞り込みを解除",
                            onAction = { last = "絞り込みを解除" }
                        )
                        EmptyState(
                            kind = CardKind.TRAP,
                            title = "罠カードはまだありません",
                            body = "ボタンのない、説明だけの形。"
                        )
                        Caption("EmptyHint（1文だけ）")
                        EmptyHint("保存した効果はまだありません。")
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ カードの絵と詳細

    /** 見本に使うカード。 */
    private class CardSamples(val master: MasterData, val monster: CardDef, val spell: CardDef, val trap: CardDef, val long: CardDef)

    private fun cardSamples(): CardSamples {
        val library = freshRepository().library
        val cards = library.cards
        return CardSamples(
            master = library.master,
            monster = cards.first { it.name == "アララギの守護竜" },
            // 効果の文がいちばん短い魔法（下の「文の長いカード」と別のカードになるように）。
            spell = cards.filter { it.kind == CardKind.SPELL }.minBy { EffectTextRenderer.render(it, library.master).length },
            trap = cards.first { it.kind == CardKind.TRAP },
            // 効果の文がいちばん長いカード。
            long = cards.maxBy { EffectTextRenderer.render(it, library.master).length }
        )
    }

    /** カードの絵（小さな絵・表）と詳細の見本。[page] で切り替え、[open] でダイアログやシートを開く。 */
    @Composable
    private fun CardsHost(page: Int, open: String?, c: CardSamples, onClose: () -> Unit) = WithMaster(c.master) {
        ScreenScaffold(title = "カードの見本", onBack = {}) { padding ->
            val scroll = remember(page) { ScrollState(0) }
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (page) {
                    0 -> {
                        Caption("CardThumb S / M / L（モンスター・魔法・罠）")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            listOf(c.monster, c.spell, c.trap).forEach { CardThumb(it, ThumbSize.S) }
                            listOf(c.monster, c.spell, c.trap).forEach { CardThumb(it, ThumbSize.M) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(c.monster, c.spell, c.trap).forEach { CardThumb(it, ThumbSize.L) }
                        }
                        Caption("CardFace 幅 44 / 64 / 96 / 120dp")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            listOf(44, 64, 96, 120).forEach { w ->
                                CardFace(c.monster, Modifier.width(w.dp).aspectRatio(CARD_ASPECT))
                            }
                        }
                        Caption("狭いとき: ★が先に消える（幅 36 / 40 / 44・★12 と上がった攻守）/ showStats = false")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            val big = c.monster.copy(level = 12, atk = 3000, def = 2500)
                            CardFace(big, Modifier.width(36.dp).aspectRatio(CARD_ASPECT), atk = 12000, def = 10500)
                            CardFace(big, Modifier.width(40.dp).aspectRatio(CARD_ASPECT), atk = 12000, def = 10500)
                            CardFace(big, Modifier.width(44.dp).aspectRatio(CARD_ASPECT), atk = 4000, def = 500)
                            CardFace(big, Modifier.width(64.dp).aspectRatio(CARD_ASPECT), atk = 12000, def = 10500)
                            CardFace(big, Modifier.width(64.dp).aspectRatio(CARD_ASPECT), showStats = false)
                            CardFace(c.spell, Modifier.width(64.dp).aspectRatio(CARD_ASPECT), showStats = false)
                        }
                        Caption("裏面 幅 36 / 64")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            CardBack(Modifier.width(36.dp).aspectRatio(CARD_ASPECT))
                            CardBack(Modifier.width(64.dp).aspectRatio(CARD_ASPECT))
                        }
                    }
                    1 -> {
                        Caption("CardDetail（モンスター）")
                        CardDetail(c.monster, c.master)
                        Caption("CardDetail（デュエル中の値つき）")
                        CardDetail(
                            c.monster,
                            c.master,
                            statLine = "★7 光/ドラゴン ATK 3500 / DEF 2000\n攻撃表示 ・ このターン召喚された",
                            atk = 3500
                        )
                    }
                    2 -> {
                        Caption("CardDetail（魔法）")
                        CardDetail(c.spell, c.master)
                        Caption("CardDetail（文の長いカード）")
                        CardDetail(c.long, c.master)
                    }
                    else -> {
                        Caption("CardDetailCompact（モンスター / 罠 / 文の長いカード）")
                        CardDetailCompact(c.monster, c.master)
                        CardDetailCompact(c.trap, c.master)
                        CardDetailCompact(c.long, c.master, statLine = "セット中 ・ 次のターンから発動できる")
                    }
                }
            }
        }
        when (open) {
            "dialog" -> CardPreviewDialog(c.monster, c.master, onDismiss = onClose)
            "dialog-long" -> CardPreviewDialog(
                c.long,
                c.master,
                statLine = "表側表示 ・ 自分の魔法＆罠ゾーン\nこのターンに発動した",
                onDismiss = onClose
            )
            "sheet" -> CardDetailSheet(c.long, c.master, onDismiss = onClose)
            "sheet-spell" -> CardDetailSheet(c.spell, c.master, onDismiss = onClose)
        }
    }

    // ------------------------------------------------------------------ カードの絵（属性の色・種族の紋章・印）

    /** 属性・種族の名前を引けるようにして中身を出す（アプリでは AppRoot が同じことをする）。 */
    @Composable
    private fun WithMaster(master: MasterData, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalMasterData provides master, content = content)
    }

    /** 初期データのカード20枚。モンスター・魔法・罠の順（同じ種類どうしが隣り合うように）。 */
    private class ArtSamples(val master: MasterData, val cards: List<CardDef>) {
        fun card(name: String) = cards.first { it.name == name }
        val attribute = master.attributes.associate { it.name to it.id }
        val race = master.races.associate { it.name to it.id }
    }

    private fun artSamples(): ArtSamples {
        val library = freshRepository().library
        return ArtSamples(library.master, library.cards.sortedBy { it.kind.ordinal })
    }

    /**
     * 見本の絵（写真の代わり）。明るい空と暗い地面のある、にぎやかな絵。印が写真の上でも読めるかを見る。
     * アプリで取り込んだイラストと同じ 3:4（縦長）にしてある。
     * [framed] にすると四辺に縁を描く（絵がまるごと見えているかを、縁が上下左右とも写っているかで確かめる）。
     */
    private fun fakePhoto(framed: Boolean = false): androidx.compose.ui.graphics.ImageBitmap {
        val image = androidx.compose.ui.graphics.ImageBitmap(PhotoW, PhotoH)
        val canvas = androidx.compose.ui.graphics.Canvas(image)
        val paint = androidx.compose.ui.graphics.Paint()
        fun rect(color: Long, l: Float, t: Float, r: Float, b: Float) {
            paint.color = Color(color)
            canvas.drawRect(l, t, r, b, paint)
        }
        rect(0xFFF6F1D8, 0f, 0f, 300f, 190f)          // 明るい空
        rect(0xFFFFE27A, 190f, 30f, 275f, 115f)       // 太陽
        rect(0xFF9FD3F2, 0f, 80f, 130f, 190f)         // 空の青
        rect(0xFF3D6B3A, 0f, 190f, 300f, 400f)        // 草地
        rect(0xFF7A3B2E, 100f, 120f, 200f, 320f)      // 建物
        rect(0xFFEDE7E0, 130f, 170f, 170f, 320f)      // 扉
        rect(0xFF1E2A1C, 0f, 335f, 300f, 400f)        // 手前の影
        if (framed) {
            val f = 10f
            rect(PhotoFrame, 0f, 0f, 300f, f)
            rect(PhotoFrame, 0f, 400f - f, 300f, 400f)
            rect(PhotoFrame, 0f, 0f, f, 400f)
            rect(PhotoFrame, 300f - f, 0f, 300f, 400f)
        }
        return image
    }

    private const val PhotoW = 300
    private const val PhotoH = 400

    /** 縁の色。画面のほかの所では使っていない色（撮った絵から縁を探すため）。 */
    private const val PhotoFrame = 0xFFFF2E93

    /**
     * [path] を「読み込み済みのイラスト」として置いておく。
     * ハーネスでは画像ファイルを読めない（BitmapFactory が空）ので、置き場に直接入れて、
     * イラスト付きのカードの見た目を確かめられるようにする。アプリのコードは変えない。
     */
    private fun seedImage(path: String, photo: androidx.compose.ui.graphics.ImageBitmap = fakePhoto()) {
        val cache = Class.forName("com.cardforge.ui.CardImageCache")
        val instance = cache.getField("INSTANCE").get(null)
        val entries = cache.getDeclaredField("entries").apply { isAccessible = true }.get(instance)
        val entry = Class.forName("com.cardforge.ui.CardImageCache\$Entry").declaredConstructors.first().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val map = entries as MutableMap<String, Any>
        for (size in listOf(160, 320, 640)) map["$size|$path"] = entry.newInstance(photo, 0L, PhotoW.toLong() * PhotoH * 4)
    }

    private const val PhotoPath = "/harness/photo.png"
    private const val FramedPhotoPath = "/harness/photo-framed.png"

    @Composable
    private fun Faces(cards: List<CardDef>, widthDp: Int, gap: Int = 6) {
        Wrap(gap) { cards.forEach { CardFace(it, Modifier.width(widthDp.dp).aspectRatio(CARD_ASPECT)) } }
    }

    /** 手札・一覧の大きさでの見分け。[page] で切り替える。 */
    @Composable
    private fun ArtHandHost(page: Int, a: ArtSamples) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Ink)
                .verticalScroll(remember(page) { ScrollState(0) })
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (page) {
                0 -> WithMaster(a.master) {
                    Caption("手札の大きさ（幅 62dp）: 初期データの20枚")
                    Faces(a.cards, 62)
                    Caption("盤面の大きさ（幅 72dp）")
                    Faces(a.cards.filter { it.kind == CardKind.MONSTER }.take(5), 72)
                }
                1 -> WithMaster(a.master) {
                    Caption("一覧の絵 CardThumb M（幅 48dp）")
                    Wrap(6) { a.cards.forEach { CardThumb(it, ThumbSize.M) } }
                    Caption("CardThumb S（幅 36dp）")
                    Wrap(6) { a.cards.forEach { CardThumb(it, ThumbSize.S) } }
                    Caption("選ぶ行の小さな札（幅 34dp）")
                    Wrap(6) { a.cards.forEach { CardFace(it, Modifier.width(34.dp).aspectRatio(CARD_ASPECT)) } }
                }
                2 -> WithMaster(a.master) {
                    // 種族ごとの紋章と、属性ごとの色。属性は順に回して割り当てる。
                    Caption("種族の紋章 × 属性の色（幅 62dp）")
                    val attributes = a.master.attributes
                    Wrap(6) {
                        a.master.races.forEachIndexed { i, race ->
                            val attribute = attributes[i % attributes.size]
                            CardFace(
                                CardDef(
                                    id = "race-$i", name = race.name, kind = CardKind.MONSTER, level = 1 + i % 9,
                                    attributeId = attribute.id, raceId = race.id, atk = 1000 + i * 100, def = 1000
                                ),
                                Modifier.width(62.dp).aspectRatio(CARD_ASPECT)
                            )
                        }
                    }
                    Caption("同じ紋章を CardThumb M で")
                    Wrap(6) {
                        a.master.races.forEachIndexed { i, race ->
                            val attribute = attributes[i % attributes.size]
                            CardThumb(
                                CardDef(
                                    id = "race-$i", name = race.name, kind = CardKind.MONSTER, level = 1 + i % 9,
                                    attributeId = attribute.id, raceId = race.id
                                ),
                                ThumbSize.M
                            )
                        }
                    }
                }
                3 -> {
                    // 自分で作った属性・種族（名前から色と紋章が決まる）、種族なし、トークン、イラスト付き。
                    val extra = a.master.copy(
                        attributes = a.master.attributes + listOf(NamedEntry("x-a1", "混沌"), NamedEntry("x-a2", "星")),
                        races = a.master.races + listOf(NamedEntry("x-r1", "幻想族"), NamedEntry("x-r2", "妖怪"), NamedEntry("x-r3", "サイバース族"))
                    )
                    val dark = a.attribute.getValue("闇")
                    val light = a.attribute.getValue("光")
                    val water = a.attribute.getValue("水")
                    val dragon = a.race.getValue("ドラゴン族")
                    fun monster(id: String, name: String, level: Int, attribute: String?, race: String?, token: Boolean = false, image: String? = null) =
                        CardDef(
                            id = id, name = name, kind = CardKind.MONSTER, level = level, attributeId = attribute, raceId = race,
                            atk = level * 300, def = level * 200, isToken = token, imagePath = image
                        )
                    val made = listOf(
                        monster("m1", "混沌の幻", 4, "x-a1", "x-r1"),
                        monster("m2", "星の妖", 8, "x-a2", "x-r2"),
                        monster("m3", "電脳の番人", 5, light, "x-r3"),
                        monster("m4", "名無し", 3, null, null),
                        monster("m5", "属性だけ", 3, water, null),
                        monster("m6", "種族だけ", 7, null, dragon)
                    )
                    val tokens = listOf(
                        monster("t1", "羊トークン", 1, light, a.race.getValue("獣族"), token = true),
                        monster("t2", "竜の影", 7, dark, dragon, token = true)
                    )
                    val photos = listOf(
                        monster("p1", "写真の竜", 7, dark, dragon, image = PhotoPath),
                        monster("p2", "写真の羊", 2, light, a.race.getValue("獣族"), token = true, image = PhotoPath),
                        CardDef(id = "p3", name = "写真の魔法", kind = CardKind.SPELL, imagePath = PhotoPath)
                    )
                    WithMaster(extra) {
                        Caption("自分で作った属性・種族 / 決まっていないカード（幅 62dp・96dp）")
                        Faces(made, 62)
                        Faces(made.take(3), 96)
                        Caption("トークン（左上の「T」）")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                            tokens.forEach { CardFace(it, Modifier.width(62.dp).aspectRatio(CARD_ASPECT)) }
                            tokens.forEach { CardFace(it, Modifier.width(96.dp).aspectRatio(CARD_ASPECT)) }
                        }
                        Caption("イラスト付き（印は写真の上に載る）: 幅 62 / 96dp、CardThumb M / S")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                            photos.forEach { CardFace(it, Modifier.width(62.dp).aspectRatio(CARD_ASPECT)) }
                            photos.take(2).forEach { CardFace(it, Modifier.width(96.dp).aspectRatio(CARD_ASPECT)) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                            photos.forEach { CardThumb(it, ThumbSize.M) }
                            photos.forEach { CardThumb(it, ThumbSize.S) }
                        }
                    }
                }
                4 -> CompositionLocalProvider(LocalMasterData provides null) {
                    // 名前を引けない場所（LocalMasterData が無い）では、種類の色と盾になる。
                    Caption("属性・種族の名前を引けない場所（幅 62dp）")
                    Faces(a.cards, 62)
                }
                else -> ThumbRowsPage(a)
            }
        }
    }

    /** 小さな絵（CardThumb）を、一覧の行・選ぶ行に置いたところ。呼ぶ側は1行で、属性の色と種族の紋章が付く。 */
    @Composable
    private fun ThumbRowsPage(a: ArtSamples) {
        val monsters = a.cards.filter { it.kind == CardKind.MONSTER }
        val picks = listOf(monsters[2], monsters[4], a.cards.first { it.kind == CardKind.SPELL }, a.cards.first { it.kind == CardKind.TRAP })
        // 取り込むファイルの中のカード: 属性・種族のIDが手元の一覧には無い。ファイルの一覧を渡すと、色と紋章が付く。
        val fileMaster = MasterData(
            attributes = listOf(NamedEntry("file-a", "水")),
            races = listOf(NamedEntry("file-r", "機械族"))
        )
        val fileCard = CardDef(
            id = "file-card", name = "ファイルの中のカード", kind = CardKind.MONSTER, level = 4,
            attributeId = "file-a", raceId = "file-r", atk = 1500, def = 1200
        )
        Caption("名前を引く先を渡す: CardThumb(card, master = ファイルの属性・種族)。左は渡さないとき")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WithMaster(a.master) { CardThumb(fileCard); CardThumb(fileCard, ThumbSize.L) }
            CardThumb(fileCard, master = fileMaster)
            CardThumb(fileCard, ThumbSize.L, master = fileMaster)
        }
        WithMaster(a.master) {
            Caption("一覧の行: ListRow(leading = { CardThumb(card) })")
            picks.forEach { card ->
                ListRow(
                    title = card.name,
                    supporting = EffectTextRenderer.summary(card, a.master),
                    leading = { CardThumb(card) },
                    tags = { Tag(card.kind.label, color = kindColor(card.kind)); if (card.hasEffect) Tag("効果") },
                    trailing = { RowMenu(listOf(MenuAction("複製") {}, MenuAction("削除", danger = true) {}), description = "${card.name}の操作") },
                    onClick = {}
                )
            }
            Caption("選ぶ行: CardThumb(card, ThumbSize.S)。見せられないカードは CardBackThumb(ThumbSize.S)")
            ListRow(title = monsters[0].name, supporting = "手札", leading = { CardThumb(monsters[0], ThumbSize.S) }, onClick = {})
            ListRow(title = "裏側のカード", supporting = "相手の魔法・罠ゾーン", leading = { CardBackThumb(ThumbSize.S) }, onClick = {})
        }
    }

    // ------------------------------------------------------------------ 1枚の札（FullCard）と詳細

    /** FullCard の見本に使うカード。名前 → カード。 */
    private fun fullCardSamples(a: ArtSamples): List<Pair<String, CardDef>> {
        val master = a.master
        val long = a.card("残響の巨神")
        val dragon = a.card("アララギの守護竜")
        val beast = a.race.getValue("獣族")
        return listOf(
            "level4" to a.card("岩石の門番"),
            "level10-long" to long,
            "spell" to a.cards.filter { it.kind == CardKind.SPELL }.maxBy { EffectTextRenderer.render(it, master).length },
            "trap" to a.card("静寂の結界"),
            "token" to CardDef(
                id = "full-token", name = "羊トークン", kind = CardKind.MONSTER, level = 1,
                attributeId = a.attribute.getValue("地"), raceId = beast, atk = 0, def = 0, isToken = true,
                flavor = "効果で呼び出される、小さな羊。"
            ),
            // 行が折り返したり欠けたりしやすい組み合わせ: 長い名前・★12・5桁の攻守。
            "level12-wide-stats" to dragon.copy(
                id = "full-12", name = "終焉を告げるアララギの大守護竜王", level = 12, atk = 12000, def = 10500
            ),
            "vanilla" to CardDef(
                id = "full-vanilla", name = "はぐれ狼", kind = CardKind.MONSTER, level = 3,
                attributeId = a.attribute.getValue("風"), raceId = beast, atk = 1400, def = 900
            ),
            "flavor" to CardDef(
                id = "full-flavor", name = "古城の番兵", kind = CardKind.MONSTER, level = 4,
                attributeId = a.attribute.getValue("地"), raceId = a.race.getValue("戦士族"), atk = 1600, def = 1800,
                flavor = "城が落ちてから百年、いまも門の前に立ちつづけている。誰を待っているのかは、もう本人も覚えていない。"
            ),
            "photo" to dragon.copy(id = "full-photo", name = "写真の竜", imagePath = PhotoPath),
            "spell-short" to a.cards.filter { it.kind == CardKind.SPELL }.minBy { EffectTextRenderer.render(it, master).length }
        )
    }

    /** FullCard を1枚、[widthDp]（0 なら幅いっぱい、ただし 300dp まで）で出す。 */
    @Composable
    private fun FullCardHost(card: CardDef, master: MasterData?, widthDp: Int, sheen: Boolean, boosted: Boolean, caption: String) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Ink)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Caption(caption)
            val width = if (widthDp > 0) Modifier.width(widthDp.dp) else Modifier.fillMaxWidth().widthIn(max = 300.dp)
            // 属性・種族の名前は、引数の master から引く（LocalMasterData は入れていない）。
            androidx.compose.runtime.key(card.id, widthDp) {
                if (boosted) FullCard(card, master, width, atk = card.atk + 800, def = card.def - 300, sheen = sheen)
                else FullCard(card, master, width, sheen = sheen)
            }
        }
    }

    /** CardDetail をダイアログ・シートで開く土台。[open] は "種類:カードの鍵"。 */
    @Composable
    private fun DetailHost(open: String?, cards: Map<String, CardDef>, master: MasterData, onClose: () -> Unit) {
        ScreenScaffold(title = "カードの詳細の見本", onBack = {}) { padding ->
            Column(Modifier.padding(padding).padding(16.dp)) {
                Caption("後ろの画面（一覧など）")
            }
        }
        val kind = open?.substringBefore(':')
        val card = open?.substringAfter(':')?.let { cards.getValue(it) } ?: return
        when (kind) {
            "dialog" -> CardPreviewDialog(card, master, onDismiss = onClose)
            // デュエル中: いまの攻守は札の上に色付きで、その場の状態は下の行に出す。
            "duel" -> CardPreviewDialog(
                card,
                master,
                statLine = "攻撃表示 ・ このターン召喚された\n魔力カウンター×2",
                atk = card.atk + 800,
                def = card.def,
                onDismiss = onClose
            )
            "sheet" -> CardDetailSheet(card, master, onDismiss = onClose)
        }
    }

    // ------------------------------------------------------------------ 1枚の札（FullCard）の確かめ

    /** いまの画面の画素（ARGB）。同じ絵かどうかを比べたり、色を探したりするのに使う。 */
    private fun Scene.pixels(): androidx.compose.ui.graphics.PixelMap = ui().captureToImage().toPixelMap()

    /** [color] に近い色の画素を囲む四角（左・上・右・下、px）。無ければ null。 */
    private fun androidx.compose.ui.graphics.PixelMap.boundsOf(color: Long, tolerance: Int = 30): IntArray? {
        val r = (color shr 16 and 0xFF).toInt()
        val g = (color shr 8 and 0xFF).toInt()
        val b = (color and 0xFF).toInt()
        var left = Int.MAX_VALUE; var top = Int.MAX_VALUE; var right = -1; var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            val p = buffer[bufferOffset + y * stride + x]
            if (kotlin.math.abs((p shr 16 and 0xFF) - r) <= tolerance &&
                kotlin.math.abs((p shr 8 and 0xFF) - g) <= tolerance &&
                kotlin.math.abs((p and 0xFF) - b) <= tolerance
            ) {
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return if (right < 0) null else intArrayOf(left, top, right + 1, bottom + 1)
    }

    /** 「外に出す=はい／いいえ」と出ている、いまの知らせ。 */
    private fun Scene.toldOutside(): Boolean = when {
        exists("外に出す=はい") -> true
        exists("外に出す=いいえ") -> false
        else -> error("知らせの表示が見つからない")
    }

    /**
     * FullCard を1枚、幅 [widthDp] で出し、効果の文を外にも出すべきかの知らせを下に書く。
     * 呼ぶ側の状態はカードごとに持ち直す（札が知らせ直さなければ「いいえ」のままになる形）。
     */
    @Composable
    private fun ToldHost(card: CardDef, master: MasterData, widthDp: Int, sheen: Boolean = false, onDraw: () -> Unit = {}) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Ink)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            var outside by remember(card.id) { mutableStateOf(false) }
            // 層の中に置いた描画の回数を数える。中身（札）が描き直されたときにだけ増える。
            Box(
                Modifier
                    .graphicsLayer()
                    .drawWithContent { onDraw(); drawContent() }
            ) {
                FullCard(card, master, Modifier.width(widthDp.dp), sheen = sheen, onTextOverflow = { outside = it })
            }
            Text(if (outside) "外に出す=はい" else "外に出す=いいえ", style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted)
        }
    }

    /**
     * 行の欠けを確かめる文（初期データのカードの効果の文）と、密度・札の幅（dp）の組み合わせ。
     * 余白を「まとめて丸めた幅」と「1つずつ丸めた幅」が 1px ずれる組み合わせを選んである
     * （密度 2.0 では幅 244dp、2.625 と 3.0 では詳細の札の幅 280dp）。3.5・4.0 でも同じずれが起きるが、
     * 1文字ずつ撮るので時間がかかる。丸め方を直したときは、ここに足して確かめる。
     */
    private val LineCheckCards = listOf("アララギの守護竜", "嘆きの巫子", "残響の巨神")
    private val LineCheckSizes = listOf(2f to 244, 2.625f to 280, 3f to 280)
    private const val LineCheckToEnd = false

    /** 文だけを自由に変えられるカード（効果なし。文はフレーバーとして札に載る）。 */
    private fun textCard(a: ArtSamples, text: String) = CardDef(
        id = "full-text", name = "文の見本", kind = CardKind.MONSTER, level = 4,
        attributeId = a.attribute.getValue("地"), raceId = a.race.getValue("戦士族"), atk = 1600, def = 1800, flavor = text
    )

    /**
     * [text] を1文字ずつ伸ばしながら札に載せ、どの文字も「描かれる」か「外に出すよう知らされる」かのどちらかであることを確かめる。
     * 1文字足しても絵が変わらず、知らせも無ければ、その文字（その行）は黙って欠けている。
     * 欠けた文（そこまでの文）の一覧を返す（[limit] 個で打ち切る）。
     *
     * 知らせが来たら、そこで終える（文は長くなる一方なので、その先はずっと知らせが来たままで、確かめるものが無い）。
     * [toEnd] を true にすると、終わりまで続ける（時間がかかるので、丸め方を調べ直すときだけ使う）。
     */
    private fun Scene.silentDrops(text: String, setText: (String) -> Unit, limit: Int = 3, toEnd: Boolean = false): List<String> {
        val dropped = mutableListOf<String>()
        var before: IntArray? = null
        for (end in 1..text.length) {
            setText(text.substring(0, end))
            // 2コマ: 文を測り直して描くコマと、札の知らせが下の表示に届くコマ。
            advance(32)
            val told = toldOutside()
            if (told && !toEnd) break
            val now = pixels().buffer
            val same = before != null && now.contentEquals(before)
            if (same && !told && !text[end - 1].isWhitespace()) {
                dropped += text.substring(0, end)
                if (dropped.size >= limit) break
            }
            before = now
        }
        return dropped
    }


    // ------------------------------------------------------------------ 似た札の見分け（数字で確かめる）

    /** sRGB の色を CIE L*a*b* に直す（色の「見た目の差」を数字にするため）。 */
    private fun labOf(r: Double, g: Double, b: Double): DoubleArray {
        fun lin(c: Double): Double { val v = c / 255.0; return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4) }
        val rl = lin(r); val gl = lin(g); val bl = lin(b)
        val x = (0.4124 * rl + 0.3576 * gl + 0.1805 * bl) / 0.95047
        val y = 0.2126 * rl + 0.7152 * gl + 0.0722 * bl
        val z = (0.0193 * rl + 0.1192 * gl + 0.9505 * bl) / 1.08883
        fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116.0
        return doubleArrayOf(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }

    /** 2つの色の差（CIE76）。2〜3 でやっと分かる差、10 を超えると一目で違う色。 */
    private fun deltaE(a: DoubleArray, b: DoubleArray): Double =
        Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]))

    /** 画面の四角（dp）の中の色の平均を L*a*b* で返す。 */
    private fun Scene.meanLab(leftDp: Float, topDp: Float, rightDp: Float, bottomDp: Float): DoubleArray {
        val map = pixels()
        var r = 0.0; var g = 0.0; var b = 0.0; var n = 0
        for (y in (topDp * density).toInt() until (bottomDp * density).toInt()) {
            for (x in (leftDp * density).toInt() until (rightDp * density).toInt()) {
                val p = map.buffer[map.bufferOffset + y * map.stride + x]
                r += (p shr 16 and 0xFF); g += (p shr 8 and 0xFF); b += (p and 0xFF); n++
            }
        }
        return labOf(r / n, g / n, b / n)
    }

    /** 明るさ（相対輝度）。縁の見分けを比べるのに使う。 */
    private fun luminanceOf(lab: DoubleArray): Double {
        val fy = (lab[0] + 16) / 116
        return if (fy > 0.206893) fy * fy * fy else (fy - 16.0 / 116.0) / 7.787
    }

    /** 属性・種族が同じモンスターを [count] 枚（IDだけが違う。IDは決まった文字列なので、何度撮っても同じ絵になる）。 */
    private fun alikeCards(a: ArtSamples, attribute: String, race: String, count: Int, level: (Int) -> Int = { 2 + it % 5 }) =
        List(count) { i ->
            CardDef(
                id = "alike-$attribute-$race-$i", name = "$attribute$race${i + 1}", kind = CardKind.MONSTER, level = level(i),
                attributeId = a.attribute.getValue(attribute), raceId = a.race.getValue(race),
                atk = 800 + i * 100, def = 600 + i * 100
            )
        }

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        "components-buttons" to {
            gallery("components-buttons", buttonPages) { setPage, setBg ->
                // 押している間の見た目（縮み＋波紋）。
                setPage(1); setBg(1)
                node("押している").performTouchInput { down(center) }
                advance(200)
                shot("more-pressed")
                node("押している").performTouchInput { up() }
                advance(200)
            }
        },
        "components-chips" to {
            gallery("components-chips", chipPages) { setPage, _ ->
                setPage(0)
                dumpClickables("choice")
                setPage(1)
                dumpClickables("others")
                check(shownInFull("折り返して終わりまで見せる")) { "InputChip の長い中身が切れている" }
                setPage(2)
                dumpClickables("legacy")
                // 長い条件のチップは、終わり（「を除く」「以上」）まで描かれている。
                check(shownInFull("攻撃力1500以上")) { "従来の「… ✕」チップの文が切れている" }
                check(shownInFull("特殊召喚されたを除く")) { "従来の「… ✕」チップの「を除く」が切れている" }
                check(shownInFull("特殊召喚されたものを除く")) { "InputChip の文が切れている" }
                // プレイヤーが付けた名前は、名前のまま（＋や✕を外さずに）選ぶチップとして出る。押すと選択が変わる。
                check(widthsOf("＋強化").size == 1 && widthsOf("封印✕").size == 1) { "名前の＋や✕が印として扱われている" }
                tapNow("封印✕")
                shot("legacy-after-tap")
            }
        },
        // 横に送れる行の中でも、チップとボタンのラベルが消えない（折り返す行に置いたときと同じ幅になる）。
        "components-scrollrow" to {
            for (v in variants) {
                sceneAt("components-scrollrow-${v.key}", v.w, v.h, v.fs, content = { ScrollRowsHost() }) {
                    shot("1")
                    dumpClickables("rows")
                    // LazyRow は見えている分しか組まれないので、先頭の3つだけ3か所、残りは2か所で比べる。
                    for (label in scrollKinds.take(3)) {
                        val widths = widthsOf(label)
                        check(widths.size == 3) { "「$label」が ${widths.size} 個（LazyRow・送れる行・折り返す行の3つのはず）" }
                    }
                    checkSameWidth(scrollKinds)
                    checkSameWidth(mixedChipLabels)
                    checkSameWidth(mixedButtonLabels)
                }
            }
        },
        "components-fields" to {
            gallery("components-fields", fieldPages) { setPage, setBg ->
                setBg(1)
                // チェック: ラベルを押して切り替わるか。
                setPage(0)
                tap("トークンにする"); tap("効果音を鳴らす")
                shot("toggle-after-tap")
                dumpClickables("toggle")
                // 入力欄: ラベルを押すと入力中の縁になる。入力した文字が入る。消すボタンで空になる。
                setPage(1)
                tap("デッキ名")
                type("速攻", intoNodeWithText = "デッキ名")
                shot("text-focused")
                tapDesc("入力を消す")
                shot("text-cleared")
                // 選ぶ欄: メニューが箱の下に開き、今の項目に印が付く。
                setPage(2)
                tap("対象プレイヤー"); advance(300)
                shot("select-menu-open")
                tap("お互い"); advance(300)
                tap("レベル（12個のメニュー）"); advance(300)
                shot("select-level-menu")
                tap("(9)"); advance(300)
                shot("select-after-pick")
                dumpClickables("select")
                // 数値: ＋ で刻みどおりに進む。入力した数字が入る。
                setPage(3)
                tapDesc("攻撃力を100増やす"); tapDesc("守備力を100減らす"); tapDesc("レベルを増やす")
                type("5", intoNodeWithText = "枚数")
                shot("number-after-steps")
                dumpClickables("number")
                tapDesc("その他の操作"); advance(300)
                shot("number-overflow-open")
            }
        },
        // 数値の欄の動き: 押しっぱなし・確定キー・長すぎる数字・狭い幅と大きな文字。
        "components-number" to {
            var page by mutableIntStateOf(0)
            sceneAt("components-number", content = { NumberBehaviourHost(page) }) {
                // ---- ＋ を押しっぱなし: 連続で進み、欄にカーソルが入らない（キーボードが開かない）。
                val plus = described("攻撃力を100増やす")
                holdWithJitter(plus, 2000)
                val held = shownValue("攻撃力の値")
                shot("1-held-2s")
                check(held >= 2000) { "＋ を2秒押し続けても 1000 → $held までしか進まない" }
                check(!field("攻撃力").isFocused()) { "＋ を押し続けたら入力欄にカーソルが入った" }
                plus.performTouchInput { up() }
                advance(300)
                check(shownValue("攻撃力の値") == held) { "指を離したときに、もう1回ぶん進んだ" }
                // ---- 1回押すと1刻み。
                tapDesc("攻撃力を100減らす")
                check(shownValue("攻撃力の値") == held - 100) { "− を1回押して 100 減らない" }
                // ---- Stepper も同じ押しっぱなし。
                holdWithJitter(described("レベルを増やす"), 1200)
                described("レベルを増やす").performTouchInput { up() }
                advance(300)
                check(shownValue("レベルの値") >= 9) { "Stepper の押しっぱなしが進まない: ${shownValue("レベルの値")}" }
                shot("2-after-holds")

                // ---- この欄だけの画面: 確定キーでキーボードが閉じる（カーソルが外れる）。
                page = 1; advance(200)
                val lone = field("1ターンに発動できる回数")
                lone.performClick(); advance(200)
                check(lone.isFocused()) { "欄を押してもカーソルが入らない" }
                lone.performTextReplacement("3"); advance(100)
                check(shownValue("回数の値") == 3) { "3 と打っても値が変わらない" }
                lone.performImeAction(); advance(300)
                check(!lone.isFocused()) { "確定キーを押してもカーソルが残る（キーボードが閉じない）" }
                // ---- Int に入らない長さの数字: エラーにせず、上限に収める。11桁目は入らない。
                lone.performClick(); advance(200)
                lone.performTextReplacement("99999999999"); advance(100)
                shot("3-eleven-digits")
                check(lone.typedText() == "9999999999") { "11桁目が入った、または数字が消えた: ${lone.typedText()}" }
                check(shownValue("回数の値") == 9999) { "長い数字が上限に収まらない: ${shownValue("回数の値")}" }
                check(!exists("数値を入力")) { "数字なのに「数値を入力」と出た" }
                lone.performTextReplacement(""); advance(100)
                check(exists("数値を入力")) { "空なのに「数値を入力」と出ない" }
                shot("4-empty")
                lone.performImeAction(); advance(300)
                check(lone.typedText() == "9999") { "欄を離れても、表示が実際の値に戻らない: ${lone.typedText()}" }

                // ---- 「次へ」: 次の欄があれば進み、無ければ閉じる。
                page = 2; advance(200)
                field("上の欄").performClick(); advance(200)
                field("上の欄").performImeAction(); advance(300)
                check(field("下の欄").isFocused()) { "「次へ」で次の欄に進まない" }
                field("下の欄").performImeAction(); advance(300)
                check(!field("下の欄").isFocused()) { "「完了」でカーソルが外れない" }
                shot("5-next-then-done")
            }
            // この先に欄が無い画面で「次へ」を渡した欄: 押すとキーボードが閉じる。
            sceneAt("components-number-last", content = {
                var c by remember { mutableIntStateOf(3) }
                Column(Modifier.fillMaxSize().background(Ink).padding(16.dp)) {
                    NumberField("最後の欄", c, imeAction = androidx.compose.ui.text.input.ImeAction.Next) { c = it }
                }
            }) {
                field("最後の欄").performClick(); advance(200)
                check(field("最後の欄").isFocused()) { "欄を押してもカーソルが入らない" }
                field("最後の欄").performImeAction(); advance(300)
                check(!field("最後の欄").isFocused()) { "進む先が無い「次へ」で、カーソルが残る" }
            }
            // ---- 狭い幅・大きな文字でも、数字が欠けない。
            for ((key, w, fs) in listOf(
                Triple("360", 360, 1f), Triple("360fs13", 360, 1.3f), Triple("360fs15", 360, 1.5f),
                Triple("360fs20", 360, 2f), Triple("400fs13", 400, 1.3f), Triple("320fs20", 320, 2f)
            )) {
                sceneAt("components-number-narrow-$key", w, 640, fs, content = { NumberBehaviourHost(3) }) {
                    shot("0")
                    dumpClickables()
                    checkNumberVisible("攻撃力", 100)
                    checkNumberVisible("守備力", 100)
                    checkNumberVisible("ライフ", 100)
                    checkNumberVisible("枚数", 1)
                    checkNumberVisible("回数", 1)
                }
            }
        },
        // 画面の枠（下のバー・お知らせ・長い題）の見本。
        "components-scaffold" to {
            for (v in variants) {
                sceneAt("components-scaffold-${v.key}", v.w, v.h, v.fs, content = {
                    val snack = remember { SnackbarHostState() }
                    val scope = rememberCoroutineScope()
                    ScreenScaffold(
                        title = "とても長い画面の題はここで省略されるはず",
                        onBack = {},
                        actions = {
                            OverflowMenu { close -> AppMenuItem("取り込む") { close() } }
                        },
                        bottomBar = {
                            OutlineButton("やめる") {}
                            PrimaryButton("保存する", Modifier.weight(1f), icon = Icons.Rounded.Save) {
                                scope.launch { snack.showMessage("保存しました") }
                            }
                        },
                        snackbarHost = { AppSnackbarHost(snack) }
                    ) { padding ->
                        Column(
                            Modifier
                                .padding(padding)
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            SectionCard("お知らせの見本") {
                                SecondaryButton("元に戻せるお知らせを出す") {
                                    scope.launch { snack.showMessage("「アララギの守護竜」を削除しました", actionLabel = "元に戻す") }
                                }
                                Text(
                                    "下のバーの主ボタンを押すと、ふつうのお知らせが出ます。",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }) {
                    shot("0")
                    tap("保存する"); advance(400)
                    shot("1-snackbar")
                    tap("元に戻せるお知らせ"); advance(400)
                    shot("2-snackbar-undo")
                    advance(5200)
                    shot("3-snackbar-gone")
                }
            }
        },
        // ダイアログ・シート・全画面のダイアログの見本。
        "components-containers" to {
            for (v in variants) {
                sceneAt("components-containers-${v.key}", v.w, v.h, v.fs, content = { ContainersHost() }) {
                    shot("0-host")
                    // ---- ダイアログ ----
                    tap("確認を開く"); advance(300); shot("dialog-1-confirm")
                    dumpClickables("dialog-confirm")
                    tapNow("キャンセル"); advance(300)
                    tap("長い確認を開く"); advance(300); shot("dialog-2-long")
                    tapNow("キャンセル"); advance(300)
                    tap("お知らせを開く"); advance(300); shot("dialog-3-info")
                    tapNow("閉じる"); advance(300)
                    tap("紫のボタンを開く"); advance(300); shot("dialog-4-primary")
                    tapNow("読み込む"); advance(300)
                    tap("入力つきを開く"); advance(300); shot("dialog-5-input-empty")
                    type("アララギ", intoNodeWithText = "カテゴリ名"); advance(200); shot("dialog-6-input-typed")
                    tapNow("保存"); advance(300)
                    // 保存していない変更の3択。外側を触るのは「編集を続ける」と同じ。
                    tap("3択を開く"); advance(300); shot("dialog-7-unsaved")
                    dumpClickables("dialog-unsaved")
                    tapNow("編集を続ける"); advance(300)
                    tap("止められた3択を開く"); advance(300); shot("dialog-8-unsaved-blocked")
                    tapNow("保存せずに戻る"); advance(300)
                    // 名前の入力: 開くとすぐ入力でき、いまの名前は全部選ばれている。同じ名前は保存できない。
                    tap("名前の入力を開く"); advance(400); shot("dialog-9-name")
                    type("アララギ", intoNodeWithText = "カテゴリ名"); advance(200); shot("dialog-10-name-duplicate")
                    type("の旗", intoNodeWithText = "カテゴリ名"); advance(200); shot("dialog-11-name-ok")
                    tapNow("保存"); advance(300); shot("dialog-12-name-saved")
                    // ---- シート ----
                    reveal("入れ物の見本") { node("固定シートを開く") }
                    tapNow("シートを開く", 0); advance(600); shot("sheet-1-log")
                    // 見出しをつかんで下へ引くと閉じる。
                    dragDown("デュエルログ"); shot("sheet-2-log-swiped-away")
                    tapNow("選ぶシートを開く"); advance(600); shot("sheet-3-pick")
                    tapNow("岩石族"); advance(600); shot("sheet-4-picked")
                    tapNow("固定シートを開く"); advance(600); shot("sheet-5-locked")
                    dumpClickables("sheet-locked")
                    // 外側（上の端）を触っても、見出しを下へ引いても閉じない。
                    tapAt(wDp / 2f, 12f); advance(500)
                    dragDown("書き出すカードを選ぶ")
                    shot("sheet-6-locked-still-open")
                    tapNow("機械騎士アルマ"); advance(200)
                    drag("書き出すカードを選ぶ", hDp * 0.7f, hDp * 0.3f); shot("sheet-7-locked-scrolled")
                    tapNow("枚を書き出す"); advance(600); shot("sheet-8-locked-closed")
                    // ---- 全画面 ----
                    reveal("入れ物の見本") { node("全画面を開く", 0) }
                    tapNow("全画面を開く", 0); advance(400); shot("full-1")
                    dumpClickables("full")
                    reveal("効果の文を編集") { node("与える量") }
                    tapDesc("与える量を100増やす"); advance(200)
                    tapNow("お互い"); advance(200); shot("full-2-edited")
                    drag("効果の文を編集", hDp * 0.7f, hDp * 0.25f); shot("full-3-scrolled")
                    tapNow("決定"); advance(400); shot("full-4-confirmed")
                    tapNow("押せない全画面を開く"); advance(400); shot("full-5-blocked")
                    tapDesc("閉じる"); advance(400); shot("full-6-closed")
                }
                // ---- セクション・案内・一覧の行・空の状態 ----
                val cards = freshRepository().library.cards.let { all ->
                    listOf(
                        all.first { it.kind == CardKind.MONSTER },
                        all.first { it.kind == CardKind.SPELL },
                        all.first { it.kind == CardKind.TRAP },
                        all.last { it.kind == CardKind.MONSTER }
                    )
                }
                var page by mutableIntStateOf(0)
                sceneAt("components-lists-${v.key}", v.w, v.h, v.fs, content = { ListsHost(page, cards) }) {
                    shot("section-1")
                    dumpClickables("sections")
                    // 畳めるセクション: 閉じているものを開き、開いているものを閉じる。
                    tap("フィールドでの枚数"); advance(120); shot("section-2-opening")
                    advance(400); shot("section-3-opened")
                    reveal("並べる部品の見本") { node("効果テキストの手直し") }
                    tapNow("効果テキストの手直し"); advance(500); shot("section-4-other-closed")
                    drag("並べる部品の見本", hDp * 0.8f, hDp * 0.2f); shot("section-5-banners")
                    tapNow("解除"); advance(200); shot("section-6-banner-action")
                    page = 1; advance(300)
                    shot("rows-1")
                    dumpClickables("rows")
                    // 押している間の跡が、角の丸みの内側に収まっているか。
                    node(cards[0].name).performTouchInput { down(center) }
                    advance(180); shot("rows-2-pressed")
                    node(cards[0].name).performTouchInput { up() }
                    advance(300)
                    tapDesc("${cards[0].name}の操作"); advance(300); shot("rows-3-menu")
                    tapNow("複製"); advance(300); shot("rows-4-menu-picked")
                    drag("並べる部品の見本", hDp * 0.8f, hDp * 0.2f); shot("rows-5-more")
                    // 右に ± を置いた行（R2-8）: タグは2つとも幅を持ち、± の箱の右は行の右端から 12dp。
                    val tagWidths = widthsOf("永続")
                    check(tagWidths.isNotEmpty() && tagWidths.all { it > 0 }) { "± のある行で、2つ目のタグの幅が無い: $tagWidths" }
                    check(shownInFull("永続")) { "± のある行で、2つ目のタグが切れている" }
                    val plusRight = described("値を増やす").fetchSemanticsNode().boundsInWindow.right / density
                    val inset = wDp - 16f - plusRight
                    check(inset in 11f..13.5f) { "± の箱の右の余白が ${inset}dp（12dp のはず）" }
                    page = 2; advance(300)
                    shot("empty-1")
                    dumpClickables("empty")
                    page = 3; advance(300)
                    shot("empty-2")
                }
            }
        },
        // カードの小さな絵・表・詳細の見本。
        // 全画面のダイアログ: ふつうの高さと、キーボードが出たときの高さ（窓の高さで代える。ハーネスのダイアログは
        // キーボードの分を知らない）。高さが足りないときに、入力欄が見えて、決定まで操作できることを確かめる。
        "components-fullscreen" to {
            // ふつうの高さ（決定 11 の2通りと、狭くて文字の大きい 360x640・1.3倍）: 題の上の道筋も、理由も、そのまま出る。
            for (v in listOf(Variant("360", 360, 640, 1.0f), Variant("400fs13", 400, 860, 1.3f), Variant("360fs13", 360, 640, 1.3f))) {
                for (blocked in listOf(false, true)) {
                    var result by mutableStateOf("")
                    sceneAt("components-fullscreen-${v.key}${if (blocked) "-blocked" else ""}", v.w, v.h, v.fs, content = {
                        FullScreenHost(blocked) { result = it }
                    }) {
                        advance(300)
                        shot("1")
                        check(exists(FsdBreadcrumb)) { "ふつうの高さなのに、題の上の道筋が出ていない" }
                        check(described("与える量を100増やす").fullyShown()) { "入力欄の ＋ が見えていない" }
                        if (blocked) {
                            check(shownInFull(FsdHint)) { "押せない理由が切れている" }
                            check(
                                node("決定").fetchSemanticsNode().config
                                    .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) == FsdHint
                            ) { "決定のボタンが、押せない理由を伝えていない" }
                            tapNow("決定")
                            check(result.isEmpty()) { "押せないはずの決定が押せた" }
                        } else {
                            described("与える量を100増やす").performClick(); advance(150)
                            tapNow("決定"); advance(300)
                            check(result.startsWith("600")) { "決定の結果が違う: $result" }
                            shot("2-confirmed")
                        }
                    }
                }
            }
            // キーボードが出た高さ。360x640 の端末（上下のバー 72dp、キーボード 280dp）で 288dp、バーを引かなければ 360dp。
            // 400x860・文字1.3倍の端末（キーボード 300dp）で 488dp。
            for ((w, h, fs) in listOf(Triple(360, 288, 1.0f), Triple(360, 288, 1.3f), Triple(360, 360, 1.3f), Triple(400, 488, 1.3f))) {
                for (blocked in listOf(false, true)) {
                    var result by mutableStateOf("")
                    val name = "components-fullscreen-ime-${w}x$h-fs${(fs * 10).toInt()}${if (blocked) "-blocked" else ""}"
                    sceneAt(name, w, h, fs, content = { FullScreenHost(blocked) { result = it } }) {
                        advance(300)
                        shot("1")
                        val body = scrollAreaHeights().last()
                        println("$name: body=%.0fdp of %ddp".format(body, h))
                        // ラベル付きの入力欄1つ（文字1.3倍で 90dp ほど）が、切れずに見える高さ。
                        check(body >= 96f) { "本文の見える高さが ${body.toInt()}dp しかない" }
                        check(!exists(FsdBreadcrumb)) { "高さが足りないのに、題の上の道筋を出したまま" }
                        check(described("与える量を100増やす").fullyShown()) { "入力欄の ＋ が見えていない" }
                        check(node("決定").fullyShown()) { "決定のボタンが切れている" }
                        if (blocked) {
                            check(exists(FsdHint)) { "押せない理由が出ていない" }
                            tapNow("決定")
                            check(result.isEmpty()) { "押せないはずの決定が押せた" }
                        } else {
                            // その場で値を変え、見本の文が追従し、メモを打って、決定まで行ける。
                            described("与える量を100増やす").performClick(); advance(150)
                            check(exists("600ダメージ")) { "＋ を押しても、見本の文が変わらない" }
                            reveal("効果の文を編集") { field("メモ") }
                            field("メモ").performTextReplacement("あとで直す"); advance(150)
                            shot("2-edited")
                            tapNow("決定"); advance(300)
                            check(result == "600ダメージ／メモ「あとで直す」") { "決定の結果が違う: $result" }
                        }
                    }
                }
            }
        },
        // 確かめの一覧（カード・デッキ）。長い文が折り返して全部読めること、行を押すと行き先が届くことを見る。
        "components-checks" to {
            val library = freshRepository().library
            for (v in listOf(Variant("360", 360, 640, 1.0f), Variant("400fs13", 400, 860, 1.3f), Variant("360fs13", 360, 640, 1.3f))) {
                var page by mutableIntStateOf(0)
                val jumped = mutableListOf<String>()
                sceneAt("components-checks-${v.key}", v.w, v.h, v.fs, content = { ChecksHost(page, library) { jumped += it } }) {
                    advance(300)
                    shot("1-card")
                    dumpClickables("card")
                    // 行を押すと、その問題の場所が届く。
                    tapNow("カード名が空です。カード名を入力してください。")
                    check(jumped == listOf("カード名")) { "行を押しても、行き先が届かない: $jumped" }
                    // 長い文は、切れずに全部出ている（下の方の行は送って確かめる）。
                    drag("確かめの一覧の見本", hDp * 0.8f, hDp * 0.25f); shot("2-card-more")
                    drag("確かめの一覧の見本", hDp * 0.8f, hDp * 0.25f); shot("3-card-end")
                    for (text in listOf("続けて何度も発動します", "公開されている間だけ満たされます", "このカードを除外する")) {
                        check(shownInFull(text)) { "文が切れている: $text" }
                    }
                    // 要約の1行から、一覧のシートを開ける。
                    drag("確かめの一覧の見本", hDp * 0.25f, hDp * 0.8f); drag("確かめの一覧の見本", hDp * 0.25f, hDp * 0.8f)
                    advance(1200)
                    tapNow("確かめる"); advance(500)
                    shot("4-sheet")
                    check(exists("カードの確かめ")) { "「確かめる」を押しても、一覧が開かない" }
                    dragDown("カードの確かめ"); advance(600)
                    page = 1; advance(300)
                    shot("5-deck")
                    dumpClickables("deck")
                    jumped.clear()
                    tapNow("同じカードは3枚まで")
                    check(jumped.size == 1 && jumped[0].endsWith("が4枚")) { "同名カードの行を押しても届かない: $jumped" }
                    drag("確かめの一覧の見本", hDp * 0.8f, hDp * 0.25f); shot("6-deck-more")
                    page = 2; advance(300)
                    shot("7-ok")
                    check(exists("デュエルで使えます。")) { "問題の無いデッキに、使えることが出ていない" }
                }
            }
        },
        // 読み上げ（TalkBack）に渡す印: 役割・状態・ひとまとまりで読まれる中身。実機の読み上げそのものは確かめられないので、
        // 部品が出している印を、ここで見張る。
        "components-semantics" to {
            val a = artSamples()
            val card = a.card("岩石の門番")
            var naming by mutableStateOf(false)
            val named = mutableListOf<String>()
            sceneAt("components-semantics", 360, 640, 1.3f, content = { SemanticsHost(card, a.master, naming) { named += it; naming = false } }) {
                val p = androidx.compose.ui.semantics.SemanticsProperties
                val act = androidx.compose.ui.semantics.SemanticsActions
                advance(300)
                shot("1")
                // スイッチ・チェック: 役割と入切、説明もひとまとまり。
                configOf("効果音を鳴らす").let {
                    check(it.getOrNull(p.Role) == androidx.compose.ui.semantics.Role.Switch) { "スイッチの役割が無い" }
                    check(it.getOrNull(p.ToggleableState) == androidx.compose.ui.state.ToggleableState.On) { "スイッチの入切が伝わらない" }
                    check(it.getOrNull(p.Text).orEmpty().any { t -> t.text == "召喚や攻撃で鳴ります。" }) { "スイッチの説明が一緒に読まれない" }
                }
                check(configOf("効果を持つ").getOrNull(p.Role) == androidx.compose.ui.semantics.Role.Checkbox) { "チェックの役割が無い" }
                // チップ: 1つ選ぶ群は「選択中」、いくつも選ぶ群は「チェックあり」。外すボタンは名前つき。
                configOf("1つ選ぶ").let {
                    check(it.getOrNull(p.Role) == androidx.compose.ui.semantics.Role.RadioButton && it.getOrNull(p.Selected) == true) { "1つ選ぶチップの印が違う" }
                }
                configOf("いくつも選ぶ").let {
                    check(it.getOrNull(p.Role) == androidx.compose.ui.semantics.Role.Checkbox) { "いくつも選ぶチップの役割が違う" }
                    check(it.getOrNull(p.ToggleableState) == androidx.compose.ui.state.ToggleableState.On) { "いくつも選ぶチップの入切が伝わらない" }
                }
                check(described("「闇属性」を外す").fetchSemanticsNode().config.contains(act.OnClick)) { "チップを外すボタンに名前が無い" }
                // ボタン: 処理中は「処理中」と伝え、押せない。
                configOf("保存している").let {
                    check(it.getOrNull(p.StateDescription) == "処理中") { "処理中のボタンが、そう伝えていない" }
                    check(it.contains(p.Disabled)) { "処理中のボタンが押せてしまう" }
                }
                // 選ぶ欄: 役割・開いていること・エラー。
                configOf("種族").let {
                    check(it.getOrNull(p.Role) == androidx.compose.ui.semantics.Role.DropdownList) { "選ぶ欄の役割が無い" }
                    check(it.getOrNull(p.StateDescription) == "開いています") { "選ぶ欄が、開いていることを伝えていない" }
                    check(it.getOrNull(p.Error) == "種族を選び直してください") { "選ぶ欄のエラーが伝わらない" }
                }
                // 入力欄: エラーが「入力の誤り」として伝わる。検索欄は、入力があっても何の欄か名乗る。
                check(field("カード名").fetchSemanticsNode().config.getOrNull(p.Error) == "カード名を入力してください") { "入力欄のエラーが伝わらない" }
                check(field("竜").fetchSemanticsNode().config.spoken().contains("名前・効果・種族で検索")) { "検索欄が名乗らない" }
                // 赤い帯: エラーと言葉で伝え、出たときに読まれる。
                configOf("カード名が入っていません。").let {
                    check(it.spoken().contains("エラー")) { "赤い帯が、エラーだと言葉で伝えていない" }
                    check(it.getOrNull(p.LiveRegion) != null) { "赤い帯が、出たときに読まれない" }
                }
                // 行: 選ばれていること、タップと長押しで何が起きるか。
                configOf("選ばれた行").let {
                    check(it.getOrNull(p.Selected) == true) { "選ばれた行が、そう伝えていない" }
                    check(it.getOrNull(act.OnClick)?.label == "開く") { "行のタップの説明が無い" }
                    check(it.getOrNull(act.OnLongClick)?.label == "詳細を表示") { "行の長押しの説明が無い" }
                }
                // カードの表: 押せる枠の中身として、名前・属性・レベル・攻守が言葉で読まれる。
                configOf(card.name).let {
                    val spoken = it.spoken()
                    check(spoken.containsAll(listOf(card.name, "地属性", "レベル${card.level}", "攻撃力 ${card.atk}、守備力 ${card.def}"))) {
                        "カードの表の読み方が足りない: $spoken"
                    }
                    check(it.getOrNull(act.OnClick)?.label == "行動を選ぶ" && it.getOrNull(act.OnLongClick)?.label == "詳細を表示") { "カードの枠の説明が違う" }
                }
                // 確かめの一覧: 見出しは見出しとして、行は場所と文をまとめて、押すと何が起きるかも伝える。
                check(configOf("このままでは保存できません").contains(p.Heading)) { "確かめの見出しが、見出しになっていない" }
                configOf("カード名が空です。").let {
                    check(it.getOrNull(p.Text).orEmpty().map { t -> t.text }.containsAll(listOf("カード名", "カード名が空です。"))) { "確かめの行が、場所と文をまとめて読まない" }
                    check(it.getOrNull(act.OnClick)?.label == "その欄へ") { "確かめの行の、押したときの説明が無い" }
                }
                // 名前の入力: 保存する側と同じ決まりで、打っているうちに理由が出る。
                naming = true; advance(400)
                check(!exists("名前を入れてください")) { "まだ何も打っていないのに、理由が出ている" }
                field("属性の名前").performTextReplacement("ｌｉｇｈｔ"); advance(200)
                check(!exists("すでにあります")) { "重なっていない名前に、理由が出ている" }
                field("属性の名前").performTextReplacement("　闇 "); advance(200)
                shot("2-name-refused")
                check(exists("同じ名前の属性「闇」がすでにあります。")) { "重なる名前の理由が出ない" }
                tapNow("保存"); advance(200)
                check(named.isEmpty()) { "付けられない名前のまま保存できた" }
                field("属性の名前").performTextReplacement("幻"); advance(200)
                tapNow("保存"); advance(300)
                check(named == listOf("幻")) { "付けられる名前が保存されない: $named" }
            }
        },
        "components-cards" to {
            val samples = cardSamples()
            // 文字 2.0 倍でも、カードの表の中の文字は変わらない（詳細の文は設定どおりに大きくなる）。
            val sizes = variants + Variant("400fs20", 400, 860, 2.0f)
            for (v in sizes) {
                var page by mutableIntStateOf(0)
                var open by mutableStateOf<String?>(null)
                sceneAt(
                    "components-cards-${v.key}", v.w, v.h, v.fs,
                    content = { CardsHost(page, open, samples) { open = null } }
                ) {
                    shot("1-thumbs-faces")
                    page = 1; advance(300); shot("2-detail-monster")
                    page = 2; advance(300); shot("3-detail-spell-long")
                    drag("カードの見本", hDp * 0.8f, hDp * 0.2f); shot("3b-detail-long-scrolled")
                    page = 3; advance(300); shot("4-compact")
                    page = 0; advance(300)
                    open = "dialog"; advance(400); shot("5-preview-dialog")
                    dumpClickables("preview-dialog")
                    tapNow("閉じる"); advance(300)
                    open = "dialog-long"; advance(400); shot("6-preview-dialog-long")
                    tapNow("閉じる"); advance(300)
                    open = "sheet"; advance(600); shot("7-detail-sheet")
                    tapNow("閉じる"); advance(600); shot("8-sheet-closed")
                    open = "sheet-spell"; advance(600); shot("9-detail-sheet-spell")
                }
            }
        },
        // 手札・一覧の大きさで、初期データの20枚が名前を読まずに見分けられるか。
        "card-art-hand" to {
            val samples = artSamples()
            seedImage(PhotoPath)
            for (v in allSizes) {
                var page by mutableIntStateOf(0)
                sceneAt("card-art-hand-${v.key}", v.w, v.h, v.fs, content = { ArtHandHost(page, samples) }) {
                    shot("1-hand")
                    page = 1; advance(300); shot("2-thumbs")
                    page = 2; advance(300); shot("3-races")
                    page = 3; advance(300); shot("4-custom-token-photo")
                    page = 4; advance(300); shot("5-no-master")
                    page = 5; advance(300); shot("6-thumb-rows")
                }
            }
        },
        // カードのIDで選ばれる形を全部並べる: 魔法と罠の紋章、種族の紋章、紋章の後ろの印。形の欠けや重なりを、大きな絵で確かめる。
        "card-art-signs" to {
            /** [pick] が [wanted] を順に返すような ID のカードを、番号を振って探す。 */
            fun <T> cardsFor(kind: CardKind, wanted: List<T>, pick: (CardArtPlan) -> T): List<CardDef> = wanted.map { want ->
                val id = generateSequence(0) { it + 1 }.map { "sign-$it" }.first { pick(CardArtPlan(kind, it, null, null)) == want }
                CardDef(id = id, name = want.toString(), kind = kind, level = 4, atk = 1000, def = 1000)
            }
            val spells = cardsFor(CardKind.SPELL, SpellSign.entries.toList()) { it.spellSign }
            val traps = cardsFor(CardKind.TRAP, TrapSign.entries.toList()) { it.trapSign }
            val seals = cardsFor(CardKind.MONSTER, Seal.entries.toList()) { it.seal }
            check((spells + traps + seals).size == SpellSign.entries.size + TrapSign.entries.size + Seal.entries.size)
            val races = listOf(null, "ドラゴン族", "戦士族", "機械族", "魔法使い族", "獣族", "植物族", "炎族", "岩石族", "水族", "天使族", "悪魔族", "アンデット族", "雷族")
            var page by mutableIntStateOf(0)
            sceneAt("card-art-signs", 400, 860, 1f, content = {
                Column(
                    Modifier.fillMaxSize().background(Ink).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (page) {
                        0 -> {
                            Caption("魔法の紋章")
                            Faces(spells, 88)
                            Wrap(6) { spells.forEach { CardThumb(it, ThumbSize.S) } }
                            Caption("罠の紋章")
                            Faces(traps, 88)
                            Wrap(6) { traps.forEach { CardThumb(it, ThumbSize.S) } }
                        }
                        1 -> {
                            Caption("紋章の後ろの印")
                            Faces(seals, 88)
                            Wrap(6) { seals.forEach { CardThumb(it, ThumbSize.S) } }
                        }
                        2 -> {
                            Caption("種族の紋章")
                            Wrap(6) {
                                races.forEach { race ->
                                    SigilArt(CardKind.MONSTER, "race-$race", Modifier.width(88.dp).aspectRatio(CARD_ASPECT), attribute = "闇", race = race)
                                }
                            }
                        }
                    }
                }
            }) {
                shot("1-spells-traps")
                page = 1; advance(200); shot("2-seals")
                page = 2; advance(200); shot("3-races")
            }
        },
        // 属性も種族も同じモンスターの見分けと、レベル7以上の金の縁の見分け（R2-6・R2-7）。見本と数字の両方を出す。
        "card-art-alike" to {
            val a = artSamples()
            val groups = listOf("光" to "天使族", "闇" to "魔法使い族", "地" to "岩石族", "水" to "海竜族")
            for (v in allSizes) {
                sceneAt("card-art-alike-${v.key}", v.w, v.h, v.fs, content = {
                    WithMaster(a.master) {
                        Column(
                            Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Caption("属性も種族も同じ札（幅 62dp）。1枚ずつ見分けられるか")
                            groups.take(2).forEach { (attribute, race) -> Faces(alikeCards(a, attribute, race, 10), 62) }
                            Caption("同じものを CardThumb M / S で")
                            Wrap(6) { alikeCards(a, "光", "天使族", 7).forEach { CardThumb(it, ThumbSize.M) } }
                            Wrap(6) { alikeCards(a, "闇", "魔法使い族", 9).forEach { CardThumb(it, ThumbSize.S) } }
                            Caption("レベル6まで（ふつうの縁）と、7から（金の縁）")
                            Faces(alikeCards(a, "地", "岩石族", 10) { 4 + it % 6 }.sortedBy { it.level }, 62)
                            Wrap(6) { alikeCards(a, "地", "岩石族", 8) { 5 + it % 4 }.sortedBy { it.level }.forEach { CardThumb(it, ThumbSize.M) } }
                            Wrap(6) { alikeCards(a, "水", "海竜族", 8) { 5 + it % 4 }.sortedBy { it.level }.forEach { CardThumb(it, ThumbSize.S) } }
                        }
                    }
                }) { shot("1") }
            }
            // ---- 数字: 同じ属性・種族の札どうしの、絵の色の差（平均の色の CIE76）。
            val count = 16
            for ((attribute, race) in groups) {
                val cards = alikeCards(a, attribute, race, count)
                var index by mutableIntStateOf(0)
                sceneAt("card-art-alike-measure-$attribute", 100, 120, content = {
                    WithMaster(a.master) {
                        Box(Modifier.fillMaxSize().background(Ink).padding(10.dp)) {
                            CardFace(cards[index], Modifier.width(62.dp).aspectRatio(CARD_ASPECT))
                        }
                    }
                }) {
                    val means = cards.indices.map { i ->
                        index = i; advance(64)
                        // 札（幅 62dp）の中の絵のあたり。名前の帯と数字の帯は避ける。
                        meanLab(10f + 8f, 10f + 18f, 10f + 54f, 10f + 68f)
                    }
                    val pairs = buildList { for (i in means.indices) for (j in i + 1 until means.size) add(deltaE(means[i], means[j])) }.sorted()
                    println(
                        "card-art-alike %s/%s: pairs=%d median dE=%.1f p10=%.1f min=%.1f under5=%d%%".format(
                            attribute, race, pairs.size, pairs[pairs.size / 2], pairs[pairs.size / 10], pairs.first(),
                            pairs.count { it < 5.0 } * 100 / pairs.size
                        )
                    )
                }
            }
            // ---- 数字: ふつうの縁と金の縁の、明るさの比（左の縁の列の平均）。
            run {
                val normal = alikeCards(a, "地", "岩石族", 1) { 6 }.first()
                val premium = normal.copy(id = normal.id + "-p", level = 7)
                var shown by mutableStateOf(normal)
                var thumb by mutableStateOf(false)
                sceneAt("card-art-alike-frame", 100, 120, content = {
                    WithMaster(a.master) {
                        Box(Modifier.fillMaxSize().background(Ink).padding(10.dp)) {
                            if (thumb) CardThumb(shown, ThumbSize.S) else CardFace(shown, Modifier.width(62.dp).aspectRatio(CARD_ASPECT))
                        }
                    }
                }) {
                    for (small in listOf(false, true)) {
                        thumb = small
                        // 左の縁の、いちばん外の 1dp（どちらの縁もここは縁の色）。
                        fun edge(): Double { advance(64); return luminanceOf(meanLab(10f, 10f + 20f, 10f + 1f, 10f + 40f)) }
                        shown = normal; val dull = edge()
                        shown = premium; val gold = edge()
                        val ratio = (maxOf(dull, gold) + 0.05) / (minOf(dull, gold) + 0.05)
                        println("card-art-alike frame ${if (small) "thumb S" else "face 62dp"}: normal=%.3f premium=%.3f contrast=%.2f".format(dull, gold, ratio))
                        if (!small) shot("face-premium")
                    }
                }
            }
        },
        // 1枚の札（FullCard）: レベル4・レベル10で文の長いもの・魔法・罠・トークンと、崩れやすい組み合わせ。
        "card-art-full" to {
            val a = artSamples()
            seedImage(PhotoPath)
            val samples = fullCardSamples(a)
            for (v in allSizes) {
                var index by mutableIntStateOf(0)
                var wide by mutableStateOf(false)
                var sheen by mutableStateOf(false)
                var boosted by mutableStateOf(false)
                var noMaster by mutableStateOf(false)
                sceneAt("card-art-full-${v.key}", v.w, v.h, v.fs, content = {
                    val (key, card) = samples[index]
                    FullCardHost(
                        card, if (noMaster) null else a.master, if (wide) 0 else 220, sheen, boosted,
                        "$key ・ 幅 ${if (wide) "いっぱい（300dp まで）" else "220dp"}"
                    )
                }) {
                    samples.forEachIndexed { i, (key, _) ->
                        index = i
                        wide = false; advance(300); shot("${i + 1}-$key-220")
                        wide = true; advance(300); shot("${i + 1}-$key-wide")
                    }
                    // デュエル中に攻守が動いているとき（上がった ATK は緑、下がった DEF は赤）。
                    index = 5; wide = false; boosted = true; advance(300); shot("11-boosted-220")
                    boosted = false
                    // 名前を引けない場所（master が null）。
                    index = 1; noMaster = true; advance(300); shot("12-no-master-220")
                    noMaster = false
                    // 光沢が横切るところ（★7以上・詳細の画面だけ）。
                    index = 1; wide = true; sheen = true; advance(100)
                    advance(700); shot("13-sheen-a")
                    advance(400); shot("13-sheen-b")
                    advance(1200); shot("13-sheen-gone")
                }
            }
        },
        // 1枚の札（FullCard）の約束ごとを数字で確かめる（見本を撮るだけでは、崩れが戻っても気付けない）。
        "card-art-full-checks" to {
            val a = artSamples()
            seedImage(PhotoPath)
            seedImage(FramedPhotoPath, fakePhoto(framed = true))
            val master = a.master
            val long = a.card("残響の巨神")
            val dragon = a.card("アララギの守護竜")

            // ---- カードを差し替えても、全文が出たままになる（どちらも文が入りきらないカード）。
            run {
                var card by mutableStateOf(long)
                var direct by mutableStateOf(false)
                sceneAt("card-art-full-checks-swap", content = {
                    if (direct) ToldHost(card, master, 280)
                    else Column(Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(12.dp)) {
                        CardDetail(card, master)
                    }
                }) {
                    check(exists("効果の全文")) { "文が入りきらないカードなのに、全文が出ていない" }
                    shot("1-first")
                    card = long.copy(id = "swap-b", name = "残響の巨神・改"); advance(200)
                    shot("2-swapped")
                    check(exists("効果の全文")) { "別の（同じく入りきらない）カードに差し替えたら、全文が消えた" }
                    // 文が短く、札の上で読めるカードに替えれば、全文は引っ込む。
                    card = a.card("岩石の門番"); advance(200)
                    shot("3-short")
                    check(!exists("効果の全文")) { "札の上で読めるカードなのに、全文が出たまま" }
                    // 呼ぶ側がカードごとに状態を持ち直す形でも、差し替えのたびに知らせが届く。
                    direct = true; card = long; advance(200)
                    check(toldOutside()) { "入りきらないカードで知らせが来ない" }
                    card = long.copy(id = "swap-c", name = "残響の巨神・真"); advance(200)
                    check(toldOutside()) { "差し替えたあと、知らせが来ない（札がカードごとに知らせ直していない）" }
                    shot("4-direct-swapped")
                }
            }

            // ---- 収めるために小さくしすぎた文（13dp 未満）も、外に出すよう知らせる。切れていなくても。
            run {
                var card by mutableStateOf(a.card("警告の妖精"))
                sceneAt("card-art-full-checks-small", 360, 640, content = { ToldHost(card, master, 272) }) {
                    shot("1-shrunk")
                    check(toldOutside()) { "小さくして収めた文（警告の妖精・幅272dp）で、外に出す知らせが来ない" }
                    card = a.card("岩石の門番"); advance(200)
                    shot("2-readable")
                    check(!toldOutside()) { "じゅうぶん読める大きさの文（岩石の門番）まで、外に出すよう知らせている" }
                }
                // CardDetail では、その知らせで「効果の全文」が札の下に出る。
                sceneAt("card-art-full-checks-small-detail", 360, 640, content = {
                    Column(Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(12.dp)) {
                        CardDetail(a.card("警告の妖精"), master, heroWidth = 272.dp)
                    }
                }) {
                    shot("1")
                    check(exists("効果の全文")) { "小さくして収めた文なのに、札の下に全文が出ない" }
                }
            }

            // ---- 付けたイラスト（3:4）は、切らずにまるごと見える。
            run {
                val framed = dragon.copy(id = "full-framed", name = "縁のある絵", imagePath = FramedPhotoPath)
                val cards = listOf(
                    "effect" to framed,
                    "long" to long.copy(id = "full-framed-long", imagePath = FramedPhotoPath),
                    "vanilla" to CardDef(
                        id = "full-framed-vanilla", name = "絵だけのカード", kind = CardKind.MONSTER, level = 3,
                        attributeId = a.attribute.getValue("風"), raceId = a.race.getValue("獣族"), atk = 1400, def = 900,
                        imagePath = FramedPhotoPath
                    ),
                    "spell" to CardDef(id = "full-framed-spell", name = "絵のある魔法", kind = CardKind.SPELL, imagePath = FramedPhotoPath)
                )
                for (v in allSizes) {
                    var index by mutableIntStateOf(0)
                    sceneAt("card-art-full-checks-photo-${v.key}", v.w, v.h, v.fs, content = {
                        ToldHost(cards[index].second, master, 272)
                    }) {
                        cards.forEachIndexed { i, (key, _) ->
                            index = i; advance(200)
                            shot("${i + 1}-$key")
                            val box = pixels().boundsOf(PhotoFrame)
                            check(box != null) { "$key: 絵の縁が見つからない" }
                            val w = box!![2] - box[0]
                            val h = box[3] - box[1]
                            check(kotlin.math.abs(w.toFloat() / h - PhotoW.toFloat() / PhotoH) < 0.03f) {
                                "$key: 絵がまるごと見えていない（縁の見えている範囲 ${w}x${h}px。3:4 のはず）"
                            }
                            // まるごと見せても、絵が小さくなりすぎない（札の高さの 3 割は絵に使う）。
                            val cardH = 272f / CARD_ASPECT * density
                            check(h >= cardH * 0.3f) { "$key: 絵が小さすぎる（高さ ${h}px / 札 ${cardH.toInt()}px）" }
                        }
                    }
                }
            }

            // ---- 紋様の絵（SigilArt）を直接置いても、枠の外へはみ出さない（背景の柄は枠より大きく作ってある）。
            run {
                val tile = 56
                val gap = 20
                val kinds = CardKind.entries
                sceneAt("card-art-full-checks-bleed", 400, 340, content = {
                    Column(
                        Modifier.fillMaxSize().background(Color.Black).padding(gap.dp),
                        verticalArrangement = Arrangement.spacedBy(gap.dp)
                    ) {
                        // 柄は6種類（月・光の筋・帯・山・弧・地平線）。IDを変えて、どれも出るだけの枚数を並べる。
                        repeat(4) { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                                repeat(4) { col ->
                                    val i = row * 4 + col
                                    SigilArt(kinds[i % kinds.size], "bleed-$i", Modifier.width(tile.dp).aspectRatio(1f))
                                }
                            }
                        }
                    }
                }) {
                    shot("1")
                    val map = pixels()
                    var outside = 0
                    for (y in 0 until map.height) for (x in 0 until map.width) {
                        // 並べた枠の中かどうか（dp に直して、枠＋すき間の周期で見る）。
                        val dx = (x / density - gap) % (tile + gap)
                        val dy = (y / density - gap) % (tile + gap)
                        val inTile = x / density >= gap && y / density >= gap && dx < tile && dy < tile &&
                            (x / density - gap) / (tile + gap) < 4 && (y / density - gap) / (tile + gap) < 4
                        if (!inTile && (map.buffer[map.bufferOffset + y * map.stride + x] and 0xFFFFFF) != 0) outside++
                    }
                    check(outside == 0) { "紋様の絵が、自分の枠の外に ${outside}px 描いている" }
                }
            }

            // ---- 光沢: 横切り終えてから次に横切るまでの間は、何も描き直さない。
            run {
                var draws = 0
                sceneAt("card-art-full-checks-sheen", 300, 460, content = {
                    ToldHost(long, master, 280, sheen = true, onDraw = { draws++ })
                }) {
                    val start = draws
                    advance(800)
                    shot("1-sweeping")
                    check(draws > start) { "光が横切っている間に、描き直しが起きていない（光沢が動いていない）" }
                    advance(1000)          // 1.8 秒: 横切り終えている
                    val rested = draws
                    advance(3000)          // 4.8 秒: まだ休んでいる
                    check(draws == rested) { "光が見えていない間にも、札を ${draws - rested} 回描き直している" }
                    advance(1000)          // 5.8 秒: 次の横切りが始まっている
                    shot("2-next-sweep")
                    check(draws > rested) { "休んだあと、次の光が横切らない" }
                }
            }
        },
        // 効果の文の最後の行が、黙って欠けないこと。1文字ずつ伸ばして撮り比べるので、2分ほどかかる。
        // FullCard の寸法や、文を測る手順を変えたときに回す。
        "card-art-full-lines" to {
            val a = artSamples()
            val master = a.master
            // 余白を px に丸めるときの端数は、画面の細かさ（密度）と札の幅で変わる。
            // 「まとめて丸めた幅」と「実際に並ぶ幅」が 1px ずれる組み合わせを通す。
            val texts = LineCheckCards.map { EffectTextRenderer.render(a.card(it), master) }
            for ((density, widthDp) in LineCheckSizes) {
                var shown by mutableStateOf("")
                sceneAt("card-art-full-lines-d$density", 300, 440, density = density, content = {
                    ToldHost(textCard(a, shown), master, widthDp)
                }) {
                    val dropped = texts.flatMap { silentDrops(it, { t -> shown = t }, toEnd = LineCheckToEnd) }
                    shot(if (dropped.isEmpty()) "last" else "dropped")
                    check(dropped.isEmpty()) {
                        "密度 $density・幅 ${widthDp}dp で、文の終わりが黙って欠けた（${dropped.size} 件）。例:「${dropped.first().takeLast(24)}」"
                    }
                    println("card-art-full-lines: 密度 $density・幅 ${widthDp}dp 欠け 0")
                }
            }
        },
        // カードの詳細（CardDetail）。ダイアログとシート。
        "card-art-detail" to {
            val a = artSamples()
            seedImage(PhotoPath)
            val cards = fullCardSamples(a).toMap() + ("dragon" to a.card("アララギの守護竜"))
            for (v in allSizes) {
                var open by mutableStateOf<String?>(null)
                sceneAt(
                    "card-art-detail-${v.key}", v.w, v.h, v.fs,
                    content = { DetailHost(open, cards, a.master) { open = null } }
                ) {
                    fun show(what: String, label: String, wait: Long = 400) {
                        open = what; advance(wait); shot(label)
                    }
                    fun close() {
                        tapNow("閉じる"); advance(500)
                    }
                    show("dialog:dragon", "1-dialog-dragon"); close()
                    show("dialog:level10-long", "2-dialog-long")
                    // 文が入りきらないカードは、札の下に全文が出る。送って確かめる。
                    drag("閉じる", hDp * 0.7f, hDp * 0.25f); shot("2b-dialog-long-scrolled"); close()
                    show("dialog:spell-short", "3-dialog-spell"); close()
                    show("dialog:trap", "4-dialog-trap"); close()
                    show("duel:dragon", "5-dialog-duel-values"); close()
                    show("dialog:photo", "6-dialog-photo"); close()
                    show("sheet:dragon", "7-sheet-dragon", 700); close()
                    show("sheet:level10-long", "8-sheet-long", 700)
                    drag("閉じる", hDp * 0.7f, hDp * 0.3f); shot("8b-sheet-long-scrolled"); close()
                    show("sheet:spell", "9-sheet-spell-long", 700); close()
                    shot("10-closed")
                }
            }
        },
        // 盤面と演出の中での見え方。Scenes.kt の duel-board / fx-attack と同じ並びで、属性・種族の名前を引けるようにしたもの
        // （アプリでは AppRoot が LocalMasterData を入れる）。
        "card-art-board" to {
            for (v in variants) {
                val repo = freshRepository()
                val c = stagedDuel(repo)
                val s = c.state
                sceneAt(
                    "card-art-board-${v.key}", v.w, v.h, v.fs,
                    content = { WithMaster(repo.library.master) { DuelTable(c, repo.library.master, {}, {}) } }
                ) {
                    advance(200)
                    shot("0-board")
                    val dragon = s.players[0].monsterZones[1]!!
                    val alma = s.players[1].monsterZones[1]!!
                    s.phase = Phase.BATTLE
                    dragon.hasAttacked = true
                    s.players[1].monsterZones[1] = null
                    s.players[1].graveyard.add(alma)
                    s.players[1].life -= 1400
                    s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0, target = alma)
                    // 当たった瞬間（エンジンは攻撃が当たると STRIKE を出す。当たる音と振動はこの合図に付く）。
                    s.signal(BoardSignalKind.STRIKE, "「アララギの守護竜」→「機械騎士アルマ」", card = dragon, playerIndex = 0, target = alma, amount = 1400)
                    s.signal(BoardSignalKind.DESTROYED, "「機械騎士アルマ」", card = alma, playerIndex = 1)
                    s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 1400, lifeBefore = 8000)
                    for (t in listOf(60, 140, 130, 120, 170, 180, 200, 300)) { advance(t.toLong()); shot() }
                    strip(scale = 0.36f, cropTopDp = 60, cropHeightDp = minOf(560, hDp - 60))
                }
            }
        }
    )
}
