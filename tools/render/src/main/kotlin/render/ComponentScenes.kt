@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, ExperimentalLayoutApi::class)

package render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardKind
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
    private data class Variant(val key: String, val w: Int, val h: Int, val fs: Float)

    private val variants = listOf(
        Variant("400", 400, 860, 1.0f),
        Variant("360fs13", 360, 640, 1.3f)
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
                InputChip("名前に「アララギ」を含むとても長い条件のチップは省略される") {}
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
        }
    )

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
                    listOf("確認", "長い確認", "お知らせ", "紫のボタン", "入力つき").forEach { name ->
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
            "シート" -> AppSheet(onDismiss = close, title = "デュエルログ", subtitle = "新しいものが上です") {
                (12 downTo 1).forEach { n ->
                    Text(
                        "ターン$n: あなたは「アララギの守護竜」を召喚した。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            "選ぶシート" -> AppSheet(
                onDismiss = close,
                title = "種族を選ぶ",
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 8.dp)
            ) { closeSheet ->
                listOf("ドラゴン族", "魔法使い族", "戦士族", "機械族", "岩石族", "天使族").forEach { race ->
                    AppMenuItem(race, selected = race == "機械族") {
                        picked = race
                        closeSheet()
                    }
                }
            }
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
            }
        }
    )
}
