package render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.cardforge.data.MasterKind
import com.cardforge.data.entries
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.ActionDialog
import com.cardforge.ui.CardEditScreen
import com.cardforge.ui.ConditionDialog
import com.cardforge.ui.CostDialog
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** カード編集の場面。書き方は Scenes.kt と README を参照。 */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
object EditorScenes {
    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 初期データの20枚を1枚ずつ本物の編集画面で開き、何も変えずに保存して、
        // 保存されたカードが元とまったく同じかを確かめる（編集画面の作り直しで、カードを黙って壊さないための見張り）。
        // カードごとに PASS / FAIL を1行ずつ出し、1枚でも違えば最後に例外で止まる。
        "editor-roundtrip" to { editorRoundTrip() },
        // さらに、効果の欄の項目（条件・コスト・制限・縛り・処理）を1つずつタップして編集ダイアログを開き、
        // 何も変えずに「決定」して保存し、カードが変わらないかを確かめる。項目ごとに PASS / FAIL を出す。
        "editor-roundtrip-dialogs" to { editorRoundTripDialogs() },
        // コスト・条件・処理のダイアログを、いろいろな項目で直接開き、何も変えずに「決定」して、同じものが返るかを見る。
        // 初期データに無い形（カウンターの種類を決めていないコストなど。r-data-02）も入れてある。
        "editor-cost-roundtrip" to { editorCostRoundTrip() },
        // 処理・条件・コスト・制限・縛りの全ての種類（sealed の階層から数えるので、後から足した種類も漏れない）を、
        // 珍しい値も含めていくつもの形で本物のダイアログに入れて開き、
        // ①何も触らずに「決定」→ 元とまったく同じが返るか、②プレビューの文が元の値の文と同じか、
        // ③見えている欄を1つ変えて「決定」→ その欄だけが変わり、ダイアログが見せない値が残るか、を確かめる。
        "editor-dialog-values" to { DialogValueScene.run() },
        // カード編集画面の「属性を追加・編集」から足す・名前を変えるときも、「属性・種族・カテゴリ」の画面と同じ
        // 同じ名前の確かめを通る（まったく同じ名前・全角半角や大文字小文字だけが違う名前は足せない）。
        "editor-master-names" to { editorMasterNames() },
        // 初期データの効果を全部「保存した効果」にし、本物のカード編集画面の「保存した効果」→「効果を追加」で
        // 同じ種類のカードに足して保存する。保存したカードが validateCard に止められず、文に空の所が無いかを見る。
        "editor-preset-append" to { editorPresetAppend() },
        // 古い書き方の召喚の制限（場合分けの中などに残る RestrictSummonAction）を処理のダイアログで開いた見え方。
        // 以前は「発動を無効にし破壊する」と出て、「決定」でその処理に書き換わっていた。2つの大きさで撮る。
        "editor-legacy-summon-lock" to { legacySummonLock() },
        // 「フィールド」と「モンスターゾーン」を一緒に指す古い対象指定（RG-13）。何も触らなければそのまま返り、
        // どこかを変えると「フィールド」1つにまとまり、「どこの」の選択肢はフィールドとゾーンを重ねて選ばせない。
        "editor-zone-overlap" to { ValueBoundsScenes.zoneOverlap() },
        // 数の欄に、空・「-」付き・全角の数字・貼り付けた長い数を打って「決定」し、返った値を見る（RG-14）。
        // 上限は 999,999、マイナスは下げる量などの欄だけ。空のままなら元の値のまま。
        "editor-number-bounds" to { ValueBoundsScenes.numberBounds() },
        // 数の欄ごとに「決め方」を「カードの枚数で決める」に切り替えて「決定」し、「1枚あたり」の始まりを見る。
        // 枚数・個数・体数は ×1、ポイント（攻撃力・守備力・ライフ・ダメージ）は ×100。
        "editor-count-start" to { ValueBoundsScenes.countStart() },
        // レビュー b4 F6: ほかの数え方（直前の処理で扱った枚数・カウンターの数・レベル）も「1枚あたり」が欄の意味で始まり、
        // 「決まった数」から別の決め方へ切り替えて戻すと、前の数に戻る（以前は ×1 と 0）。
        "editor-value-start" to { ValueBoundsScenes.valueStart() },
        // 確かめ（checkBeforeSave）の見え方。保存できない問題2つと注意3つを持つカードを3つの大きさで開き、
        // 欄のそばの注意・タブの印・上のバーの件数を撮り、保存が止まること、「その欄へ」でその欄が画面に出ること、
        // 直すと件数が減り「元に戻す」で戻ることを確かめる。
        "editor-checks" to { editorChecks() },
        // 注意だけのカードは、注意を一度見せてから保存できる。画面の操作で注意を3つ作り（名前・数・コスト）、
        // 保存 → 一覧 →「編集に戻る」→ 保存 →「このまま保存」。開き直して保存すると、もう聞かれない。
        "editor-checks-save" to { editorChecksSave() },
        // 編集中のカードの小さな絵（基本のタブの絵・下のバーの絵）と、カードの全体の見本が、属性・種族・レベルを
        // 変えるとすぐ変わる。3つの大きさで、変える前と後の絵の違いを画素で比べる。
        "editor-art-follows" to { editorArtFollows() },
        // 作り直した編集画面と編集ダイアログを、3つの大きさでひととおり撮る（見た目の確認用。操作もして、欄が押せることを見る）。
        "editor-look" to { editorLook() },
        // 新しいモンスターに、誘発効果（条件1つ・コスト1つ・処理2つ）を、指で押す操作だけで作って保存する。
        // 3つの大きさで、どの欄・どのボタンにも届くことと、保存したカードが狙いどおりであることを確かめる。押した回数も出す。
        "editor-compose" to { editorCompose() },
        // 保存した効果の書き出しと取り込み（「保存した効果」の画面）。どれも3つの大きさで、本物の画面を押して確かめる。
        // 全部をファイルに書き出し、何も無いライブラリに取り込み（足す属性などの下見も）、元に戻す。
        "effects-export-import" to { effectsExportImport() },
        // 1つを共有・コピーし、挨拶の文に挟んだまま貼り付けて取り込む。同じ文をもう一度読むと「手元にある効果」。
        "effects-share-paste" to { effectsSharePaste() },
        // 同じ名前で中身の違う効果を、上書き・両方残す・飛ばすの3通りで取り込み、手元の効果がどうなったかを確かめる。
        "effects-clash" to { effectsClash() },
        // 空のクリップボード・途中で切れた文・JSON の無い文・よその JSON・カードのファイル・読めない効果だけの文は断り、
        // 読めない効果が混じった文は、残りを取り込める。断りの文は、読む側（EffectImportMessages）のものがそのまま出る。
        "effects-broken" to { effectsBroken() },
        // 保存した効果への入口（ホームの行・カード一覧のメニュー・編集画面の「保存した効果」と「もらった効果を取り込む」）と、
        // カードを全部書き出すときの「保存した効果も入ります」の行。
        "effects-places" to { effectsPlaces() },
        // 10万文字を超える文（効果700個）を貼り付けて取り込む（欄に出さずに持つ・裏で読む・長い一覧）。
        "effects-large" to { effectsLarge() },
        // 人からもらった極端な効果（60個の効果・80重の否定・2万文字の名前）を取り込み、そのカードを編集画面で開く。
        "editor-hostile" to { editorHostile() },
        // レビュー RX-1: 保存した効果の ID が、一覧の見出しの鍵と同じ文字（"#intro"・"#head"）でも、取り込んだあと、
        // 一覧も、書き出す効果を選ぶシートも、編集画面の「保存した効果」も開ける（次の起動のあとも）。
        "effects-hostile-ids" to { effectsHostileIds() },
        // レビュー RX-3: 編集画面の「保存した効果」（300個）と「ほかのカードの効果」（200枚のライブラリ）のシートは、
        // 見えている行だけを組む（以前は全部を1コマで組み、開くときに画面が何秒も止まった）。送る・全文を見る・足す・足せない理由。
        "editor-presets-many" to { editorPresetsMany() },
        // レビュー RX-4: 保存した効果の文を2つまとめて貼り付けると、両方を読んで、そう知らせる（以前は初めの1つだけ）。
        // 初めの文が途中で切れていれば、読めた方を取り込み、読めなかった文があったと知らせる。
        "effects-two-pasted" to { effectsTwoPasted() },
        // レビュー RX-5: 続けて2回取り込み、どちらの知らせも同じ文のとき、2回目の「元に戻す」が2回目の取り込みを戻す
        // （以前は、1回目の知らせが閉じるときに2回目の控えを捨てていて、「元に戻せませんでした」と出た）。
        "effects-undo-twice" to { effectsUndoTwice() },
        // レビュー RX-7: 「自動生成し直す」は、書き直した文を消す前に確かめ、置き換えたあとに「元に戻す」を出す。
        "editor-regenerate" to { editorRegenerate() },
        // レビュー RX-8: 「カードを動かす」で自身を対象にしたコストの行は「このカードを墓地へ送る」と読める。確かめの注意は
        // 「コストの種類を『このカードを墓地へ送る』に」と言うので、行に種類を出す。行を押して種類を替えると、注意が消える。
        "editor-cost-kind" to { editorCostKind() },
        // 見た目だけを撮る場面。editor-look に出てこない状態：写真のあるカード・長い名前・いちばん大きな数・魔法カード・
        // 開いた「召喚のしかた」「詳しい設定」「共通の指定」・場合分け・数えて決める数・小さなダイアログ・切り抜き。
        "editor-states" to { editorStates() },
        // レビュー RX-1: 小さな画面でキーボードが出ている間、下のバーが伸びて、打っている欄を隠さないこと
        // （長い種族・大きな攻守・大きな文字。キーボードの分だけ低くした画面で、本当に欄へ打ち込む）。
        "editor-typing" to { editorTyping() },
        // 動きを撮る場面。読みかたの案内を閉じる・「詳しい指定」を開けるときに、下の中身が跳ねないか（コマを横に並べた絵）。
        "editor-motion" to { editorMotion() }
    )

    private val json = Json { encodeDefaults = true }

    // ---- 作り直したカード編集画面を動かす道具 --------------------------------
    //
    // 画面は「基本」「効果」「テキスト」のタブに分かれ、保存は下のバーの「保存」のボタン（以前は上のバーのチェックの印）。
    // 保存できるが、まだ見せていない注意があるときは、確かめの一覧が出て「このまま保存」を待つ。

    /** 場面の中の、部品を探す口。Scene.test は private なので、反射で取り出す（LibraryScenes と同じやり方）。 */
    private fun Scene.compose(): androidx.compose.ui.test.DesktopComposeUiTest =
        Scene::class.java.getDeclaredField("test").apply { isAccessible = true }.get(this)
            as androidx.compose.ui.test.DesktopComposeUiTest

    /** 編集画面の下のバーの「保存」を押す。注意の一覧が出たら「このまま保存」で通す。 */
    private fun Scene.saveCard() {
        tapNow("保存"); advance(300)
        if (exists("このまま保存")) {
            tapNow("このまま保存"); advance(400)
        }
    }

    /**
     * その文言の、いちばん手前（最後に開いたダイアログ）の押せる要素を押す。名前の入力ダイアログの「保存」のように、
     * 後ろの画面にも同じ文言のボタンがあるときに使う。
     */
    private fun Scene.tapLast(text: String) {
        val nodes = compose().onAllNodes(
            androidx.compose.ui.test.hasText(text, substring = false) and androidx.compose.ui.test.hasClickAction()
        )
        val count = nodes.fetchSemanticsNodes().size
        require(count > 0) { "「$text」を押せる要素が無い" }
        nodes[count - 1].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        advance(150)
    }

    /** 「効果」のタブを開く。 */
    private fun Scene.openEffectTab() {
        tapNow("効果"); advance(300)
    }

    /**
     * 分かっている不具合。直るまでは FAIL ではなく KNOWN として出す。直ったら NOW-PASSES と出るので、ここから消す。
     * （CostDialog が DiscardCost を MoveCost に変えていた2件は b6-data-library で直したので消した）
     */
    private val KNOWN_DIALOG_FAILURES = emptyMap<String, String>()

    /** 日本語のカード名が「?」にならないよう、UTF-8 で書き出す。 */
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")

    // -----------------------------------------------------------------------

    private fun editorRoundTrip() {
        val repo = freshRepository()
        val originals: List<CardDef> = repo.library.cards.toList()
        var currentId by mutableStateOf<String?>(null)
        var saves = 0
        val failures = mutableListOf<String>()
        var controlCaught = false

        scene("editor-roundtrip", {
            // カードが替わるたびに、画面を作り直す（アプリで一覧から開き直すのと同じ）。
            currentId?.let { id -> key(id) { CardEditScreen(repo, id, onBack = { saves++ }) } }
        }) {
            originals.forEachIndexed { index, original ->
                currentId = original.id
                advance(300)
                val before = saves
                saveCard()
                val problem = storedProblem(repo.library.card(original.id), original, saved = saves == before + 1) {
                    dumpTexts().take(6).toString()
                }
                report("editor-roundtrip", "${index + 1}/${originals.size} ${original.name}", problem, failures)
                if (problem != null) shot("fail-${index + 1}")
            }
            // 保存しても、カードの数は変わらない（新しいカードとして増えていない）。
            if (repo.library.cards.size != originals.size) {
                failures += "カードの数が ${originals.size} → ${repo.library.cards.size} に変わった"
            }

            // 見張りが本当に違いを見つけられるかの確認: 名前を1文字変えて保存すると、違いとして出ること。
            val control = originals.first()
            currentId = null
            advance(100)
            currentId = control.id
            advance(300)
            // 名前の欄は、ラベルで指す（カード名そのものは、下のバーにも出ている）。
            type("!", intoNodeWithText = "カード名")
            saveCard()
            val stored = repo.library.card(control.id)
            controlCaught = stored != null && differences(control, stored).any { it.startsWith("card.name") }
            out.println(if (controlCaught) "CONTROL ok: a changed name is reported" else "CONTROL FAILED: a changed name was not reported")
        }

        if (originals.size != 20) failures += "初期データのカードが20枚ではない（${originals.size}枚）"
        if (!controlCaught) failures += "見張りが、わざと変えた名前を違いとして見つけられなかった"
        finish("editor-roundtrip", originals.size, failures)
    }

    // -----------------------------------------------------------------------

    /** 編集画面の効果の欄に並ぶ1行（タップすると編集ダイアログが開く）。 */
    private data class Row(val where: String, val text: String)

    /**
     * EffectSection が並べる順に、タップできる行の文言を作る。同じ文言の行は上から何番目かで指すので、画面の並びと同じ順にする:
     * 効果①②…（条件 → コスト → 回数の制限 → 処理 →「詳しい設定」の中の縛り → 場合分け）、そのあと共通の指定。
     */
    private fun rowsOf(card: CardDef, master: MasterData): List<Row> {
        val effect = card.effect ?: return emptyList()
        val rows = mutableListOf<Row>()
        effect.clauses.forEachIndexed { c, clause ->
            val head = "効果${EffectTextRenderer.circledNumber(c)}"
            clause.conditions.forEachIndexed { i, x -> rows += Row("$head 条件${i + 1}", EffectTextRenderer.conditionToText(x, master)) }
            clause.costs.forEachIndexed { i, x -> rows += Row("$head コスト${i + 1}", EffectTextRenderer.costToText(x, master)) }
            clause.limits.forEachIndexed { i, x -> rows += Row("$head 制限${i + 1}", EffectTextRenderer.limitToText(x, master, cardWide = false)) }
            stepRows(clause.actions, clause.optionalSteps, clause.linkedSteps, master).forEachIndexed { i, t -> rows += Row("$head 処理${i + 1}", t) }
            clause.playLocks.forEachIndexed { i, x -> rows += Row("$head 縛り${i + 1}", EffectTextRenderer.playLockToText(x, master)) }
            clause.branches.forEachIndexed { b, branch: EffectBranch ->
                branch.conditions.forEachIndexed { i, x -> rows += Row("$head 場合分け${b + 1} 条件${i + 1}", EffectTextRenderer.conditionToText(x, master)) }
                stepRows(branch.actions, branch.optionalSteps, branch.linkedSteps, master).forEachIndexed { i, t ->
                    rows += Row("$head 場合分け${b + 1} 処理${i + 1}", t)
                }
            }
        }
        effect.conditions.forEachIndexed { i, c -> rows += Row("共通の条件${i + 1}", EffectTextRenderer.conditionToText(c, master)) }
        effect.costs.forEachIndexed { i, c -> rows += Row("共通のコスト${i + 1}", EffectTextRenderer.costToText(c, master)) }
        effect.limits.forEachIndexed { i, l -> rows += Row("共通の制限${i + 1}", EffectTextRenderer.limitToText(l, master, cardWide = true)) }
        effect.playLocks.forEachIndexed { i, l -> rows += Row("共通の縛り${i + 1}", EffectTextRenderer.playLockToText(l, master)) }
        return rows
    }

    /**
     * EffectSection の処理の行と同じ組み立てで、行の文言を作る（まとまりの最後の処理に「ことができる」が付く。
     * 「前の処理と一体」は行の下のチップが示すので、文には入らない）。
     */
    private fun stepRows(actions: List<com.cardforge.model.Action>, optional: List<Int>, linked: List<Int>, master: MasterData): List<String> {
        val units = stepUnits(actions.size, optional, linked)
        return actions.mapIndexed { index, action ->
            val unit = units.firstOrNull { index in it.indices }
            val tail = if (unit != null && unit.optional && index == unit.endInclusive) EffectTextRenderer.optionalStepText("") + "。" else "。"
            EffectTextRenderer.actionToText(action, master) + tail
        }
    }

    private fun editorRoundTripDialogs() {
        val repo = freshRepository()
        val master = repo.library.master
        val originals: List<CardDef> = repo.library.cards.toList()
        var currentId by mutableStateOf<String?>(null)
        var generation by mutableStateOf(0)
        var saves = 0
        val failures = mutableListOf<String>()
        var checked = 0
        var knownFailures = 0

        scene("editor-roundtrip-dialogs", {
            currentId?.let { id -> key(id, generation) { CardEditScreen(repo, id, onBack = { saves++ }) } }
        }) {
            originals.forEachIndexed { cardIndex, original ->
                val rows = rowsOf(original, master)
                if (rows.isEmpty()) return@forEachIndexed
                currentId = original.id
                advance(300)
                openEffectTab()
                val seen = mutableMapOf<String, Int>()
                rows.forEach { row ->
                    // 同じ文言の行が複数あるときは、上から何番目かで指す。
                    val occurrence = seen.merge(row.text, 1, Int::plus)!! - 1
                    val label = "${cardIndex + 1} ${original.name} / ${row.where}"
                    val problem = runCatching {
                        tap(row.text, occurrence)
                        advance(300)
                        if (!exists("決定")) return@runCatching "編集ダイアログが開かなかった"
                        tapNow("決定")
                        advance(300)
                        val before = saves
                        saveCard()
                        storedProblem(repo.library.card(original.id), original, saved = saves == before + 1) { "" }
                    }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                    checked++
                    val known = KNOWN_DIALOG_FAILURES["${original.name} / ${row.where}"]
                    when {
                        known != null && problem != null -> {
                            knownFailures++
                            out.println("KNOWN-FAIL editor-roundtrip-dialogs $label: $known")
                        }

                        known != null -> out.println("NOW-PASSES editor-roundtrip-dialogs $label: KNOWN_DIALOG_FAILURES から消してください")
                        else -> report("editor-roundtrip-dialogs", label, problem, failures)
                    }
                    if (problem != null) {
                        // 次の行を元のカードから確かめられるよう、保存したカードと画面を元に戻す。
                        // 開いたままのダイアログは、画面を作り直すと一緒に消える。
                        repo.upsertCard(original)
                        generation++
                        advance(300)
                        openEffectTab()
                    }
                }
            }
        }
        if (checked == 0) failures += "確かめた行が1つも無い"
        out.println("editor-roundtrip-dialogs: $knownFailures KNOWN-FAIL (不具合として報告済み)")
        finish("editor-roundtrip-dialogs", checked - knownFailures, failures)
    }

    // -----------------------------------------------------------------------

    /**
     * ダイアログのまま確かめる分の、分かっている不具合（直るまでは KNOWN、直ったら NOW-PASSES と出る）。
     * 処理と条件のダイアログが種類なしのカウンターを最初の種類に変えていた3件は、b8-editor-dialogs で直したので消した
     * （ActionDialog / ConditionDialog も counterKindAtOpen を使う）。
     */
    private val KNOWN_ITEM_FAILURES = emptyMap<String, String>()

    private fun editorCostRoundTrip() {
        val dark = NamedEntry("attr-dark", "闇")
        val dragon = NamedEntry("race-dragon", "ドラゴン族")
        val mana = NamedEntry("ctr-mana", "魔力カウンター")
        val master = MasterData(attributes = listOf(dark), races = listOf(dragon), counters = listOf(mana))
        val self = CardScope(selfOnly = true)
        val items: List<Pair<String, Any>> = listOf(
            "コスト DiscardCost 1" to DiscardCost(1),
            "コスト DiscardCost 2 条件付き" to DiscardCost(2, listOf(KindFilter(CardKind.MONSTER))),
            "コスト BanishFromGraveCost 1" to BanishFromGraveCost(1),
            "コスト BanishFromGraveCost 2 条件付き" to BanishFromGraveCost(2, listOf(AttributeFilter(dark.id))),
            "コスト PayLifeCost 1000" to PayLifeCost(1000),
            "コスト PayLifeCost 数で決める" to PayLifeCost(
                0, amountValue = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 200)
            ),
            "コスト TributeCost 2 条件付き" to TributeCost(2, listOf(RaceFilter(dragon.id))),
            "コスト MillCost 3" to MillCost(3),
            "コスト MoveCost デッキ→除外 まで" to MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 2, upTo = true), MoveDestination.BANISHED),
            "コスト DiscardSelfCost 除外" to DiscardSelfCost(banish = true),
            "コスト DiscardSelfCost 墓地" to DiscardSelfCost(banish = false),
            "コスト RevealCost" to RevealCost(),
            "コスト CounterCost 種類あり" to CounterCost(self, counterId = mana.id, amount = 2),
            // カウンターの種類を作る前に書いたコスト（種類なし＝ただの「カウンター」）。
            "コスト CounterCost 種類なし" to CounterCost(self, counterId = null, amount = 2),
            "処理 AddCounterAction 種類あり" to AddCounterAction(self, counterId = mana.id, amount = 2),
            "処理 AddCounterAction 種類なし" to AddCounterAction(self, counterId = null, amount = 2),
            "処理 RemoveCounterAction 種類なし" to RemoveCounterAction(self, counterId = null, amount = 1),
            "条件 CounterCondition 種類あり" to CounterCondition(self, counterId = mana.id, value = 2),
            "条件 CounterCondition 種類なし" to CounterCondition(self, counterId = null, value = 2)
        )
        var index by mutableStateOf(0)
        var result: Any? = null
        val failures = mutableListOf<String>()
        var known = 0
        scene("editor-cost-roundtrip", {
            val item = items.getOrNull(index)?.second
            if (item != null) key(index) {
                when (item) {
                    is Cost -> CostDialog(master = master, initial = item, onDismiss = {}, onConfirm = { result = it })
                    is Action -> ActionDialog(initial = item, master = master, onDismiss = {}, onConfirm = { result = it })
                    is Condition -> ConditionDialog(master = master, initial = item, onDismiss = {}, onConfirm = { result = it })
                }
            }
        }) {
            items.forEachIndexed { i, (label, item) ->
                index = i
                result = null
                advance(300)
                // 種類なしのカウンターのコストは、開いたときの見え方も撮っておく（種類の欄が空になる。UI 側への頼みごと）。
                if (label == "コスト CounterCost 種類なし") shot("counter-none")
                tapNow("決定")
                advance(300)
                val back = result
                val problem = if (back == item) null else "$item → $back"
                val knownProblem = KNOWN_ITEM_FAILURES[label]
                when {
                    knownProblem != null && problem != null -> {
                        known++
                        out.println("KNOWN-FAIL editor-cost-roundtrip $label: $knownProblem")
                    }

                    knownProblem != null -> out.println("NOW-PASSES editor-cost-roundtrip $label: KNOWN_ITEM_FAILURES から消してください")
                    else -> report("editor-cost-roundtrip", label, problem, failures)
                }
                if (problem != null) shot("fail-${i + 1}")
            }
            index = items.size
            advance(100)
        }
        out.println("editor-cost-roundtrip: $known KNOWN-FAIL (不具合として報告済み)")
        finish("editor-cost-roundtrip", items.size - known, failures)
    }

    // -----------------------------------------------------------------------

    /** editor-master-names で確かめた数（大きさごと）。 */
    private val masterChecks = mutableMapOf<String, Int>()
    private fun checksDone(tag: String): Int = masterChecks[tag] ?: 0

    private fun editorMasterNames() {
        for ((tag, size) in listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))) {
            val repo = freshRepository()
            repo.addMasterEntry(com.cardforge.data.MasterKind.ATTRIBUTE, "Light")
            val card = repo.library.cards.first { it.kind == CardKind.MONSTER }
            val failures = mutableListOf<String>()
            fun check(label: String, ok: Boolean) {
                out.println("CHECK editor-master-names-$tag $label: $ok")
                masterChecks.merge(tag, 1, Int::plus)
                if (!ok) failures += label
            }
            fun attributes(name: String) = repo.library.master.attributes.count { it.name.trim() == name }
            val (w, h, fs) = size
            var backs = 0
            sceneAt("editor-master-names-$tag", w, h, fs, content = { CardEditScreen(repo, card.id, onBack = { backs++ }) }) {
                // 管理のダイアログの「属性を追加」は、項目が多いと一覧に押し出されて見えない（UI 側への頼みごと）。
                // 画面の位置ではなく、要素の「押す」操作を直接呼ぶ。
                fun press(text: String) {
                    node(text).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                    advance(300)
                }
                // 狭い画面では属性の欄が下にあるので、先に見える所まで送る。
                bringIntoView("属性")
                tapDesc("属性を追加・編集"); advance(300)
                shot("0-manager")

                // まったく同じ名前: 入力欄が知らせ、保存しても足されない。
                press("属性を追加")
                type("闇", intoNodeWithText = "属性名"); advance(200)
                shot("1-exact-duplicate")
                check("exact duplicate shown", exists("同じ名前がすでにあります"))
                tapLast("保存"); advance(300)
                check("exact duplicate not added", attributes("闇") == 1)
                tapNow("キャンセル"); advance(300)

                // 全角・大文字だけが違う同じ名前: 足されず、入力欄は開いたまま（属性・種族・カテゴリの画面と同じ）。
                press("属性を追加")
                type("ＬＩＧＨＴ", intoNodeWithText = "属性名"); advance(200)
                tapLast("保存"); advance(300)
                shot("2-width-duplicate-stays-open")
                check("width duplicate not added", repo.library.master.attributes.none { it.name == "ＬＩＧＨＴ" })
                check("name field still open", exists("属性名"))
                tapNow("キャンセル"); advance(300)

                // 新しい名前（前後の空白は除いて保存）: 足され、編集中のカードの属性になる。
                press("属性を追加")
                type("　雷 ", intoNodeWithText = "属性名"); advance(200)
                tapLast("保存"); advance(300)
                shot("3-new-name-added")
                val thunder = repo.library.master.attributes.firstOrNull { it.name == "雷" }
                check("new name added once, trimmed", thunder != null && attributes("雷") == 1)
                check("name field closed", !exists("属性名"))

                // 名前の変更: 別の項目と大文字小文字だけが違う名前は止まり、新しい名前なら変わる。
                val fireIndex = repo.library.master.attributes.indexOfFirst { it.name == "炎" }
                tapDesc("名前を変更", fireIndex); advance(300)
                type("light", intoNodeWithText = "属性名"); advance(200)
                tapLast("保存"); advance(300)
                shot("4-rename-to-duplicate-stays-open")
                check("rename to a case duplicate refused", repo.library.master.attributes.any { it.name == "炎" } &&
                    repo.library.master.attributes.none { it.name == "light" })
                check("rename field still open", exists("属性名"))
                tapNow("キャンセル"); advance(300)
                tapDesc("名前を変更", fireIndex); advance(300)
                type("火", intoNodeWithText = "属性名"); advance(200)
                tapLast("保存"); advance(300)
                check("rename to a new name done", repo.library.master.attributes.any { it.name == "火" } &&
                    repo.library.master.attributes.none { it.name == "炎" })

                tapNow("閉じる"); advance(300)
                saveCard()
                check("the card took the added attribute", thunder != null && repo.library.card(card.id)?.attributeId == thunder.id)
            }
            // 途中で操作に失敗すると場面はそこで止まる（scene が例外を受け止める）。確かめた数で見張る。
            val checks = 10
            val done = checksDone(tag)
            if (failures.isNotEmpty() || done != checks) {
                throw AssertionError("editor-master-names-$tag FAILED: $failures（確かめた数 $done / $checks）")
            }
        }
    }

    // -----------------------------------------------------------------------

    private fun legacySummonLock() {
        val legacy = RestrictSummonAction(PlayerRef.OPPONENT, SummonKind.ANY, listOf(KindFilter(CardKind.MONSTER)), except = false)
        for ((tag, size) in listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))) {
            val (w, h, fs) = size
            var result: com.cardforge.model.Action? = null
            sceneAt("editor-legacy-summon-lock-$tag", w, h, fs, content = {
                ActionDialog(initial = legacy, master = MasterData(), onDismiss = {}, onConfirm = { result = it })
            }) {
                advance(300)
                shot("0")
                out.println("CHECK editor-legacy-summon-lock-$tag label shown: ${exists("召喚の制限（古い書き方）")} note shown: ${exists(LEGACY_SUMMON_LOCK_NOTE)}")
                tapNow("決定"); advance(200)
                out.println("CHECK editor-legacy-summon-lock-$tag kept as is: ${result == legacy}")
            }
        }
    }

    private fun editorPresetAppend() {
        val repo = freshRepository()
        val master = repo.library.master
        val sources = repo.library.cards.filter { it.effect?.isEmpty == false }
        val failures = mutableListOf<String>()
        var currentId by mutableStateOf<String?>(null)
        var generation by mutableStateOf(0)
        var saves = 0
        scene("editor-preset-append", {
            currentId?.let { id -> key(id, generation) { CardEditScreen(repo, id, onBack = { saves++ }) } }
        }) {
            sources.forEachIndexed { i, source ->
                // 同じ種類の、別のカードに足す（同じ種類が1枚だけなら、そのカード自身に）。
                // （効果の欄は効果を持つカードにだけ出るので、効果を持つカードに足す。）
                val sameKind = repo.library.cards.filter { it.kind == source.kind && !it.isToken && it.effect?.isEmpty == false }
                val target = sameKind.firstOrNull { it.id != source.id } ?: source
                val original = repo.library.card(target.id)!!
                val label = "${i + 1} 「${source.name}」→「${target.name}」"
                val problem = runCatching {
                    // 保存した効果は1つだけにする（一覧は LazyColumn なので、画面の外の行はまだ作られていない）。
                    repo.library.effectPresets.forEach { repo.deleteEffectPreset(it.id) }
                    repo.saveEffectPreset("見本：" + source.name, source.effect!!)
                    currentId = target.id
                    generation++
                    advance(300)
                    openEffectTab()
                    tap("保存した効果"); advance(500)
                    tapNow("効果を追加"); advance(600)
                    val before = saves
                    saveCard()
                    val stored = repo.library.card(target.id)
                    when {
                        saves != before + 1 -> "保存されなかった"
                        stored == null -> "保存後にカードが見つからない"
                        stored.effect?.clauses?.size != (original.effect?.clauses?.size ?: 0) +
                            source.effect!!.clauses.count { it.hasWork } -> "効果の数が合わない"
                        else -> {
                            val blocking = validateCard(stored, master, repo.library).filter { it.blocksSaving }
                            val text = EffectTextRenderer.renderGenerated(stored, master)
                            val empty = listOf("未設定", "－", "「」", "：。", "、、", "、。", "。。").filter { it in text } +
                                Regex("【([^】]*)】(?=$| ／ | ⇒ |、|。)", RegexOption.MULTILINE).findAll(text)
                                    .map { it.value }.filterNot { it in setOf("【任意】", "【強制】", "【誘発即時】") }
                            when {
                                blocking.isNotEmpty() -> "保存を止める問題: " + blocking.joinToString { it.text }
                                empty.isNotEmpty() -> "文に空の所: $empty / $text"
                                else -> null
                            }
                        }
                    }
                }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                report("editor-preset-append", label, problem, failures)
                if (problem != null) shot("fail-${i + 1}")
                // 次の見本のために、足す先のカードを元に戻す。
                repo.upsertCard(original)
            }
            currentId = null
            advance(100)
        }
        finish("editor-preset-append", sources.size, failures)
    }

    // -----------------------------------------------------------------------
    // 確かめの見え方
    // -----------------------------------------------------------------------

    private class ScreenSize(val tag: String, val w: Int, val h: Int, val fontScale: Float)

    /** 画面を確かめる3つの大きさ（決定 11 と、小さい画面・大きい文字）。 */
    private val threeSizes = listOf(
        ScreenSize("360", 360, 640, 1f),
        ScreenSize("400fs13", 400, 860, 1.3f),
        ScreenSize("360fs13", 360, 640, 1.3f)
    )

    /** 要素の全体が、上のバーとタブの下・下のバーの上に見えているか。 */
    private fun Scene.inView(text: String, index: Int = 0): Boolean {
        val n = runCatching { node(text, index).fetchSemanticsNode() }.getOrNull() ?: return false
        val top = n.positionInWindow.y / density
        val bottom = top + n.size.height / density
        // 上のバー 56dp + タブ 48dp、下のバーはおよそ 76dp（文字が大きいと少し増える）。
        return top >= 100f && bottom <= hDp - 70f
    }

    /** 説明（contentDescription）にその文言を含む要素があるか。 */
    private fun Scene.existsDesc(description: String): Boolean =
        compose().onAllNodes(androidx.compose.ui.test.hasContentDescription(description, substring = true))
            .fetchSemanticsNodes().isNotEmpty()

    /** ラベル [label] の入力欄の中身を、[text] に置き換える。 */
    private fun Scene.replaceText(label: String, text: String) {
        val fields = compose().onAllNodes(
            androidx.compose.ui.test.hasText(label, substring = false) and androidx.compose.ui.test.hasSetTextAction()
        )
        val count = fields.fetchSemanticsNodes().size
        require(count > 0) { "入力欄「$label」が無い" }
        fields[count - 1].performTextReplacement(text)
        advance(200)
    }

    /** 保存できない問題2つと、注意3つ（決して働かない設定1つ・確かめておきたいこと2つ）を持つカード。 */
    private fun cardWithTwoProblemsAndThreeNotes(library: Library): CardDef {
        val master = library.master
        return CardDef(
            id = "card-checks",
            // 注意1: ほかのカードと同じ名前。
            name = library.cards.first { it.name == "岩石の門番" }.name,
            kind = CardKind.MONSTER, level = 4,
            attributeId = master.attributes.first().id, raceId = master.races.first().id, atk = 1600, def = 1000,
            effect = EffectText(
                clauses = listOf(
                    EffectClause(
                        // 注意2（決して働かない）: この効果を持つカード自身を動かすコストは払えない。
                        costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD)),
                        actions = listOf(
                            // 問題1: 出すトークンを選んでいない。
                            CreateTokenAction(null),
                            // 注意3: 0ポイントのダメージ。
                            DamageAction(PlayerRef.OPPONENT, 0)
                        )
                    ),
                    // 問題2: 処理の無い効果。
                    EffectClause()
                )
            )
        )
    }

    private fun editorChecks() {
        val failures = mutableListOf<String>()
        for (size in threeSizes) {
            val name = "editor-checks-${size.tag}"
            val repo = freshRepository()
            val card = cardWithTwoProblemsAndThreeNotes(repo.library)
            repo.upsertCard(card)
            val found = checkBeforeSave(card, repo.library)
            var saves = 0
            var done = 0
            fun check(label: String, ok: Boolean) {
                out.println("CHECK $name $label: $ok")
                done++
                if (!ok) failures += "$name $label"
            }
            out.println("$name: 確かめの結果 = 問題 ${found.blocking.size}・注意 ${found.warnings.size}")
            found.issues.forEach { out.println("  [${if (it.blocksSaving) "問題" else if (it.neverWorks) "働かない" else "注意"}] ${it.text}") }
            check("the sample has two problems and three notes", found.blocking.size == 2 && found.warnings.size == 3)

            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, card.id, onBack = { saves++ }) }) {
                advance(300)
                // ---- 基本のタブ: 名前の注意が欄の下に、件数が上のバーに、印がタブに出る ----
                shot("0-basic")
                check("badge counts all five", existsDesc("カードの確かめ（5件）"))
                val nameNote = found.issues.first { it.target == IssueTarget.Field(CardField.NAME) }
                check("the name note is under the name field, in view", inView(nameNote.message))

                // ---- 効果のタブ: 行のすぐ下に、その行の問題・注意が出る ----
                openEffectTab()
                shot("1-effect")
                val inEffect = found.issues.filter { it.target != IssueTarget.Field(CardField.NAME) }
                check("every effect issue is written on the effect tab", inEffect.all { exists(it.message) })
                swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.3f); advance(900)
                shot("2-effect-more")
                swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.3f); advance(900)
                shot("3-effect-end")

                // ---- 保存: 問題があるので保存されず、一覧が出る ----
                tapNow("保存"); advance(700)
                shot("4-save-blocked")
                check("save is stopped and says why", saves == 0 && exists("まだ保存できません") && !exists("このまま保存"))
                check("the list names all five", found.issues.all { exists(it.message) })

                // ---- 「その欄へ」: 効果②（処理が無い）へ。一覧が閉じ、効果②の箱が画面に出る ----
                val noSteps = found.blocking.first { it.target == IssueTarget.Clause(1) }
                tapLast(noSteps.message); advance(1500)
                shot("5-jumped-to-effect-2")
                check("the list closed and effect ② is in view", !exists("まだ保存できません") && inView("効果 ②"))

                // ---- 直すと減る: 効果②を消すと4件。「元に戻す」で5件に戻る ----
                tapDesc("効果②の操作"); advance(300)
                tapNow("削除する"); advance(400)
                shot("6-effect-2-removed")
                check("removing effect ② leaves four", existsDesc("カードの確かめ（4件）") && exists("効果②を削除しました。"))
                tapNow("元に戻す"); advance(400)
                check("undo brings it back", existsDesc("カードの確かめ（5件）") && exists("効果 ②"))

                // ---- 上のバーから一覧を開き、カード名の注意の「その欄へ」: 基本のタブに替わり、名前の欄に入る ----
                tapDesc("カードの確かめ"); advance(700)
                shot("7-list")
                check("the list opens from the top bar", exists("カードの確かめ") && exists("行を押すと、その欄へ行きます。"))
                tapLast(nameNote.message); advance(1500)
                shot("8-jumped-to-name")
                val focused = compose().onAllNodes(
                    androidx.compose.ui.test.hasText("カード名", substring = false) and androidx.compose.ui.test.isFocused()
                ).fetchSemanticsNodes().isNotEmpty()
                check("the basic tab is shown and the name field has the focus", exists("基本情報") && focused)
            }
            if (done != 11) failures += "$name: 確かめた数が $done / 11（途中で止まった）"
        }
        if (failures.isNotEmpty()) throw AssertionError("editor-checks FAILED (${failures.size}):\n" + failures.joinToString("\n"))
    }

    private fun editorChecksSave() {
        val failures = mutableListOf<String>()
        for (size in threeSizes) {
            val name = "editor-checks-save-${size.tag}"
            val repo = freshRepository()
            val master = repo.library.master
            val taken = repo.library.cards.first { it.name == "岩石の門番" }.name
            // 開いたときは、問題も注意も無いカード。
            val clean = CardDef(
                id = "card-notes", name = "見本の竜", kind = CardKind.MONSTER, level = 4,
                attributeId = master.attributes.first().id, raceId = master.races.first().id, atk = 1600, def = 1000,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))))
            )
            repo.upsertCard(clean)
            var saves = 0
            var generation by mutableStateOf(0)
            var done = 0
            fun check(label: String, ok: Boolean) {
                out.println("CHECK $name $label: $ok")
                done++
                if (!ok) failures += "$name $label"
            }
            check("the card starts clean", checkBeforeSave(clean, repo.library).issues.isEmpty())

            sceneAt(name, size.w, size.h, size.fontScale, content = {
                key(generation) { CardEditScreen(repo, clean.id, onBack = { saves++ }) }
            }) {
                advance(300)
                check("no badge on a clean card", existsDesc("カードの確かめ（見つかったことはありません）"))

                // ---- 注意1: 名前を、ほかのカードと同じにする。打ったそばから、欄の下に注意が出る ----
                replaceText("カード名", taken); advance(300)
                shot("0-name-note")
                check("typing a taken name shows one note at once", existsDesc("カードの確かめ（1件）"))

                // ---- 注意2: ダメージを 0 にする ----
                openEffectTab()
                tap("相手に500ポイントのダメージを与える。"); advance(400)
                replaceText("ポイント", "0")
                tapNow("決定"); advance(400)
                check("a zero amount is the second note", existsDesc("カードの確かめ（2件）"))

                // ---- 注意3（決して働かない）: この効果を持つカード自身を動かすコスト ----
                // 足すときは、種類の一覧が先に開いている。一覧の項目を押す（後ろの欄ではなく）。
                tap("コストを追加"); advance(700)
                reachInSheet("カードを動かす（対象を自由に指定）")
                frontNode("カードを動かす（対象を自由に指定）").performClick(); advance(800)
                tapNow("このカード自身"); advance(300)
                shot("1-cost-dialog")
                tapNow("決定"); advance(400)
                shot("2-three-notes")
                check("a cost that cannot be paid is the third", existsDesc("カードの確かめ（3件）"))
                val edited = checkBeforeSave(
                    clean.copy(
                        name = taken,
                        effect = EffectText(
                            clauses = listOf(
                                EffectClause(
                                    costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD)),
                                    actions = listOf(DamageAction(PlayerRef.OPPONENT, 0))
                                )
                            )
                        )
                    ),
                    repo.library
                )
                out.println("$name: 画面で作ったカードの確かめ = 問題 ${edited.blocking.size}・注意 ${edited.warnings.size}")
                edited.issues.forEach { out.println("  [${if (it.blocksSaving) "問題" else if (it.neverWorks) "働かない" else "注意"}] ${it.text}") }

                // ---- 保存: 注意の一覧が出る。「編集に戻る」なら保存しない ----
                tapNow("保存"); advance(700)
                shot("3-before-saving")
                check("save shows the notes first", saves == 0 && exists("保存の前に") && edited.warnings.all { exists(it.message) })
                tapNow("編集に戻る"); advance(700)
                check("back to editing: nothing saved, list closed", saves == 0 && !exists("保存の前に"))

                // ---- もう一度保存 →「このまま保存」で保存される ----
                tapNow("保存"); advance(700)
                tapNow("このまま保存"); advance(500)
                val stored = repo.library.card(clean.id)
                val after = stored?.let { checkBeforeSave(it, repo.library) }
                check(
                    "saved through the notes",
                    saves == 1 && stored?.name == taken && after?.blocking?.isEmpty() == true && after.warnings.size == 3
                )

                // ---- 開き直して保存: 前からあった注意は、もう聞かれない（印と件数は出ている） ----
                generation++
                advance(400)
                shot("4-reopened")
                check("reopened: the three notes are still counted", existsDesc("カードの確かめ（3件）"))
                tapNow("保存"); advance(500)
                check("saving again does not ask again", saves == 2 && !exists("保存の前に"))
            }
            if (done != 10) failures += "$name: 確かめた数が $done / 10（途中で止まった）"
        }
        if (failures.isNotEmpty()) throw AssertionError("editor-checks-save FAILED (${failures.size}):\n" + failures.joinToString("\n"))
    }

    // -----------------------------------------------------------------------
    // 絵が、属性・種族・レベルに付いて変わる
    // -----------------------------------------------------------------------

    /** 撮った絵の、ある範囲（dp）の画素を読む。 */
    private fun Scene.pixels(file: java.io.File, xDp: Float, yDp: Float, wDp: Float, hDp: Float): IntArray {
        val image = javax.imageio.ImageIO.read(file)
        val x = (xDp * density).toInt().coerceIn(0, image.width - 1)
        val y = (yDp * density).toInt().coerceIn(0, image.height - 1)
        val w = (wDp * density).toInt().coerceAtMost(image.width - x)
        val h = (hDp * density).toInt().coerceAtMost(image.height - y)
        return image.getRGB(x, y, w, h, null, 0, w)
    }

    /** 2つの絵で、色がはっきり違う画素の割合。 */
    private fun changed(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 1f
        var n = 0
        for (i in a.indices) {
            val p = a[i]
            val q = b[i]
            val d = kotlin.math.abs((p shr 16 and 255) - (q shr 16 and 255)) +
                kotlin.math.abs((p shr 8 and 255) - (q shr 8 and 255)) + kotlin.math.abs((p and 255) - (q and 255))
            if (d > 36) n++
        }
        return n.toFloat() / a.size
    }

    private fun editorArtFollows() {
        val failures = mutableListOf<String>()
        for (size in threeSizes) {
            val name = "editor-art-follows-${size.tag}"
            val repo = freshRepository()
            val master = repo.library.master
            var done = 0
            fun check(label: String, ok: Boolean) {
                out.println("CHECK $name $label: $ok")
                done++
                if (!ok) failures += "$name $label"
            }
            val attribute = master.attributes.first { it.name == "炎" }
            val race = master.races.first { it.name.contains("機械") }
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, null, {}) }) {
                advance(300)
                /** 画面をいちばん上まで戻して撮る（欄を押すと、その欄が見える所まで画面が送られるので）。 */
                fun shotAtTop(label: String): java.io.File {
                    repeat(3) { swipe(wDp / 2f, hDp * 0.35f, wDp / 2f, hDp * 0.85f, ms = 200); advance(700) }
                    return shot(label)
                }
                // 基本のタブの絵（96×128dp）は、「イラストを選ぶ」の左。上下の真ん中が、このボタンとそろう。
                // 下のバーの絵は、バーの左端。
                fun art(file: java.io.File): IntArray {
                    val button = node("イラストを選ぶ").fetchSemanticsNode()
                    val middle = (button.positionInWindow.y + button.size.height / 2f) / density
                    return pixels(file, 32f, middle - 64f, 96f, 128f)
                }
                fun thumb(file: java.io.File): IntArray {
                    val bar = node("（カード名未設定）").fetchSemanticsNode()
                    return pixels(file, bar.positionInWindow.x / density, bar.positionInWindow.y / density, 36f, 50f)
                }
                /** その文言を、文字か読み上げの説明に含む要素の数。 */
                fun mentions(text: String): Int = compose().onAllNodes(
                    androidx.compose.ui.test.hasText(text, substring = true) or
                        androidx.compose.ui.test.hasContentDescription(text, substring = true)
                ).fetchSemanticsNodes().size

                val before = shotAtTop("0-start")
                val artBefore = art(before)
                val thumbBefore = thumb(before)
                // ---- 属性を替える（闇 → 炎）: 絵の色が変わる ----
                tap("属性"); advance(700)
                tapNow(attribute.name); advance(900)
                val afterAttribute = shotAtTop("1-attribute")
                val artAttribute = art(afterAttribute)
                val thumbAttribute = thumb(afterAttribute)
                out.println("$name 属性を替えた: 絵 ${changed(artBefore, artAttribute)} 下のバー ${changed(thumbBefore, thumbAttribute)}")
                check(
                    "the attribute recolours both pictures",
                    changed(artBefore, artAttribute) > 0.3f && changed(thumbBefore, thumbAttribute) > 0.3f
                )
                // ---- 種族を替える: 中央の紋章が変わる ----
                tap("種族"); advance(700)
                reachInSheet(race.name)
                tapNow(race.name); advance(900)
                val afterRace = shotAtTop("2-race")
                val artRace = art(afterRace)
                val thumbRace = thumb(afterRace)
                out.println("$name 種族を替えた: 絵 ${changed(artAttribute, artRace)} 下のバー ${changed(thumbAttribute, thumbRace)}")
                check(
                    "the race changes the emblem in both pictures",
                    changed(artAttribute, artRace) > 0.01f && changed(thumbAttribute, thumbRace) > 0.01f
                )
                // ---- レベルを 4 → 7: 下のバーの絵に金の縁が付き、要約の ★ も変わる ----
                bringIntoView("レベル")
                repeat(3) { tapDesc("レベルを増やす"); advance(150) }
                val afterLevel = shotAtTop("3-level-7")
                out.println("$name レベルを7にした: 下のバー ${changed(thumbRace, thumb(afterLevel))}")
                check("level 7 frames the small picture in gold and the summary says ★7",
                    changed(thumbRace, thumb(afterLevel)) > 0.02f && exists("★7 ${attribute.name}/${race.name}"))
                // ---- 下のバーを押すと、カードの全体が同じ属性・種族・レベルで出る ----
                // （文字の大きい端末では、カードの絵ではなく、小さな表面と文字の形で出る。どちらでも、種族とレベルが増える。）
                val raceBefore = mentions(race.name)
                val levelBefore = mentions("7")
                tapNow("（カード名未設定）"); advance(900)
                shot("4-whole-card")
                check("the whole card shows the same race and level",
                    mentions(race.name) > raceBefore && mentions("7") > levelBefore)
            }
            if (done != 4) failures += "$name: 確かめた数が $done / 4（途中で止まった）"
        }
        if (failures.isNotEmpty()) throw AssertionError("editor-art-follows FAILED (${failures.size}):\n" + failures.joinToString("\n"))
    }

    /**
     * その文言ぴったりの要素のうち、いちばん手前（最後に開いた窓）のもの。
     * 一覧の後ろの入力欄が、いま選ばれている同じ文言を出していることがある（コストの種類の「ライフを払う」など）。
     * 先頭の要素を指すと後ろの欄の位置を押すことになり、その位置に重なった別の項目が選ばれてしまう。
     */
    private fun Scene.frontNode(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        val nodes = compose().onAllNodes(androidx.compose.ui.test.hasText(text, substring = false))
        val count = nodes.fetchSemanticsNodes().size
        require(count > 0) { "「$text」の要素が無い" }
        return nodes[count - 1]
    }

    /** 下から出た一覧を、その項目が画面に入るまで送る（一覧は行をまとめて組むので、項目は最初からある）。 */
    private fun Scene.reachInSheet(text: String) {
        repeat(10) {
            val n = frontNode(text).fetchSemanticsNode()
            // 開いたばかりの一覧は先頭から並ぶので、下に隠れている項目だけを送って出す。
            val bottom = (n.positionInWindow.y + n.size.height) / density
            if (bottom < hDp - 40f) return
            swipe(wDp / 2f, hDp * 0.8f, wDp / 2f, hDp * 0.5f, ms = 300)
            advance(1000)
        }
    }

    // -----------------------------------------------------------------------
    // 効果を1つ、最初から作る
    // -----------------------------------------------------------------------

    private fun editorCompose() {
        val failures = mutableListOf<String>()
        for (size in threeSizes) {
            val name = "editor-compose-${size.tag}"
            val repo = freshRepository()
            val master = repo.library.master
            var saves = 0
            var taps = 0
            var done = 0
            fun check(label: String, ok: Boolean) {
                out.println("CHECK $name $label: $ok")
                done++
                if (!ok) failures += "$name $label"
            }
            // 作りたい効果: このカードが召喚・特殊召喚された場合、ライフを500払って、1枚ドローし、相手に500ダメージ。
            val wanted = EffectText(
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(EventCondition(GameEventType.SUMMONED, PlayerRef.OPPONENT, selfOnly = true)),
                        costs = listOf(PayLifeCost(500)),
                        actions = listOf(DrawAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 500))
                    )
                )
            )
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, null, onBack = { saves++ }) }) {
                /** 画面の中の要素を、見える所まで送ってから指で押す。 */
                fun press(text: String) {
                    tap(text); advance(300); taps++
                }
                /** 下に固定されたボタン・開いた一覧の項目を、その場で指で押す。 */
                fun pressNow(text: String) {
                    tapNow(text); advance(400); taps++
                }
                /** 下から出た一覧の項目を、見える所まで送ってから押す。 */
                fun pickInSheet(text: String) {
                    // 一覧が上がりきるのを待つ（動いている間に押すと、指の下を別の項目が通る）。
                    advance(600)
                    reachInSheet(text)
                    frontNode(text).performClick(); advance(800); taps++
                }
                advance(300)
                replaceText("カード名", "見習いの竜")
                pressNow("効果")
                shot("0-effect-tab-empty")
                press("効果を作る")
                // 作ると、読みかたの案内が上に出る。できた効果①の箱まで送られて、画面に入っていること。
                advance(900)
                shot("1-effect-1-created")
                check("the new effect box is in view right after it is created", inView("効果 ①"))

                // ---- 【条件】このカードが召喚・特殊召喚された場合 ----
                press("条件を追加")
                shot("2-condition-types")
                pickInSheet("〜した場合／〜したターン（出来事）")
                press("このカード自身が対象のときだけ")
                shot("3-condition")
                pressNow("決定")

                // ---- 【コスト】ライフを500払う ----
                press("コストを追加")
                pickInSheet("ライフを払う")
                shot("4-cost")
                pressNow("決定")

                // ---- 【効果】1枚ドローする。相手に500ダメージ ----
                press("効果の文を追加")
                shot("5-action-types")
                pickInSheet("ドローする")
                pressNow("決定")
                press("効果の文を追加")
                pickInSheet("ダメージを与える")
                press("相手")
                shot("6-damage")
                pressNow("決定")
                shot("7-composed")

                // 箱の上に、カードに出る文がそのまま出ている。
                val draft = CardDef(id = "x", name = "見習いの竜", kind = CardKind.MONSTER, effect = wanted)
                val line = EffectTextRenderer.renderGenerated(draft, master).lines().first { it.startsWith("①：") }
                out.println("$name カードに出る文: $line")
                check("the effect box shows the printed line", exists(line))

                // 新しいカードの最初の保存: 端末に書けたら、できあがった札が一瞬出て、それから戻る。
                tapNow("保存"); taps++
                var shown = false
                repeat(60) { if (!shown) { if (exists("カードができました")) shown = true else advance(16) } }
                check("the finished card is shown after the first save, before the screen closes", shown && saves == 0)
                shot("8-finished")
                if (size.tag == "400fs13") {
                    // どこかを押せば、待たずに先へ進む。
                    tapAt(wDp / 2f, 40f); advance(50)
                    check("a tap skips the finished card", saves == 1)
                } else {
                    // 押さなくても、450ミリ秒で自分から閉じる。
                    advance(500)
                    check("the finished card closes by itself within 450 ms", saves == 1)
                }
                advance(300)
                val stored = repo.library.cards.firstOrNull { it.name == "見習いの竜" }
                out.println("$name 押した回数（名前の入力を除く）: $taps")
                if (stored != null && stored.effect != wanted) out.println("$name 保存された効果: ${stored.effect}")
                check("saved with exactly the effect that was composed", saves == 1 && stored?.effect == wanted)
                check("the saved card has no problem and no note", stored != null && checkBeforeSave(stored, repo.library).issues.isEmpty())
            }
            if (done != 6) failures += "$name: 確かめた数が $done / 6（途中で止まった）"
        }
        if (failures.isNotEmpty()) throw AssertionError("editor-compose FAILED (${failures.size}):\n" + failures.joinToString("\n"))
    }

    // -----------------------------------------------------------------------
    // 見た目をひととおり撮る
    // -----------------------------------------------------------------------

    private fun editorLook() {
        for (size in threeSizes) {
            val name = "editor-look-${size.tag}"
            val repo = freshRepository()
            // 共通の指定・2つの効果・場合分けのあるカードで見る。
            val dragon = repo.library.cards.first { it.name == "アララギの守護竜" }
            val guardian = repo.library.cards.first { it.name == "不滅の守護者" }
            repo.saveEffectPreset("守護竜の破壊", dragon.effect!!)
            repo.saveEffectPreset("守護者の耐性", guardian.effect!!)
            var currentId by mutableStateOf(dragon.id)
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                key(currentId) { CardEditScreen(repo, currentId, {}) }
            }) {
                fun down() {
                    swipe(wDp / 2f, hDp * 0.78f, wDp / 2f, hDp * 0.25f); advance(900)
                }
                advance(300)
                shot("basic-0"); down(); shot("basic-1"); down(); shot("basic-2")
                // 召喚のしかたを開く。
                tap("召喚のしかた"); advance(500); shot("basic-3-summon-open")
                openEffectTab()
                shot("effect-0"); down(); shot("effect-1"); down(); shot("effect-2"); down(); shot("effect-3")
                // 処理の文のダイアログ（全画面）。
                tap("相手モンスターゾーンのモンスター1体を選んで破壊する。"); advance(500)
                shot("dialog-action-0")
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.3f); advance(900); shot("dialog-action-1")
                tapNow("詳しい指定"); advance(400)
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.3f); advance(900); shot("dialog-action-2-detail")
                tapDesc("閉じる"); advance(400)
                // 種類の一覧（まとまりごとの見出し）。
                // 足すときは、種類の一覧が先に開いている。
                tap("効果の文を追加"); advance(900); shot("dialog-action-types")
                reachInSheet("攻撃力・守備力を変化させる")
                frontNode("攻撃力・守備力を変化させる").performClick(); advance(800); shot("dialog-action-stat")
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.25f); advance(900); shot("dialog-action-stat-1")
                tapDesc("閉じる"); advance(400)
                // 条件・コスト・回数の制限。
                tap("自分フィールドの「アララギ」モンスターが1体以上存在する"); advance(500); shot("dialog-condition")
                tapDesc("閉じる"); advance(400)
                tap("手札を1枚捨てる"); advance(500); shot("dialog-cost")
                tapDesc("閉じる"); advance(400)
                tap("この効果は1ターンに1度しか発動できない"); advance(500); shot("dialog-limit")
                tapNow("キャンセル"); advance(400)
                // 保存した効果。
                tap("保存した効果"); advance(700); shot("presets")
                tapNow("閉じる"); advance(700)
                tapNow("テキスト"); advance(300)
                shot("text-0"); down(); shot("text-1")
                // 属性の管理。
                tapNow("基本"); advance(300)
                bringIntoView("属性")
                tapDesc("属性を追加・編集"); advance(500); shot("master")
                tapNow("閉じる"); advance(400)
                // 2つの効果を持つカード。
                currentId = guardian.id
                advance(400)
                openEffectTab()
                shot("two-effects-0"); down(); shot("two-effects-1"); down(); shot("two-effects-2")
            }
        }
    }

    // -----------------------------------------------------------------------
    // ふだんの見本に出てこない状態の見た目（editor-states）
    // -----------------------------------------------------------------------

    private fun editorTyping() {
        val failures = mutableListOf<String>()
        var done = 0
        for ((tag, fs) in listOf("360" to 1f, "360fs13" to 1.3f)) for (crowded in listOf(false, true)) {
            val repo = freshRepository()
            val m = repo.library.master
            val race = NamedEntry("typing-race", "いにしえの幻影機械獣人族")
            repo.updateMaster(m.copy(races = m.races + race))
            val dragon = repo.library.cards.first { it.name == "アララギの守護竜" }
            val card = dragon.copy(id = "card-typing", raceId = if (crowded) race.id else dragon.raceId, atk = if (crowded) 999999 else 12500, def = if (crowded) 999999 else 10000)
            repo.upsertCard(card)
            val name = "editor-typing-$tag" + if (crowded) "-crowded" else ""
            sceneAt(name, 360, 640, fs, imeDp = 270, content = { CardEditScreen(repo, card.id, {}) }) {
                advance(300)
                tapNow("テキスト"); advance(500)
                val field = compose().onAllNodes(androidx.compose.ui.test.hasSetTextAction())[0]
                field.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); advance(900)
                field.performTextInput("いにしえの竜。\n二行目の文。"); advance(900)
                shot("flavour")
                val stats = "ATK\u00A0${card.atk}\u00A0/ DEF\u00A0${card.def}"
                // 欄（上の見出しを含む）のうち、見えている高さ。下のバーに隠れた分は、boundsInWindow から除かれる。
                // 見出しと、1行目が読めるだけは要る。
                val seen = field.fetchSemanticsNode().boundsInWindow.height / density
                val whole = exists(stats)
                done++
                out.println("CHECK $name field seen: ${seen.toInt()}dp, stats whole in the bar: $whole")
                if (seen < 16f + 44f * fs) failures += "$name: 打っている欄が ${seen.toInt()}dp しか見えない"
                if (!whole) failures += "$name: 下のバーに攻守が出ていない"
            }
        }
        finish("editor-typing", done, failures)
        check(done == 4) { "4つのうち $done しか動いていない" }
    }

    /** 見本の写真（横長。切り抜きの画面で、枠の外が暗くなるのが分かるように）。 */
    private fun samplePhoto(): androidx.compose.ui.graphics.ImageBitmap {
        val image = androidx.compose.ui.graphics.ImageBitmap(PhotoW, PhotoH)
        val canvas = androidx.compose.ui.graphics.Canvas(image)
        val paint = androidx.compose.ui.graphics.Paint()
        fun rect(color: Long, l: Float, t: Float, r: Float, b: Float) {
            paint.color = androidx.compose.ui.graphics.Color(color)
            canvas.drawRect(l, t, r, b, paint)
        }
        rect(0xFF9FD3F2, 0f, 0f, 640f, 260f)       // 空
        rect(0xFFFFE27A, 470f, 40f, 560f, 130f)    // 太陽
        rect(0xFF3D6B3A, 0f, 260f, 640f, 480f)     // 草地
        rect(0xFF7A3B2E, 240f, 130f, 400f, 380f)   // 建物
        rect(0xFFEDE7E0, 290f, 220f, 350f, 380f)   // 扉
        rect(0xFF1E2A1C, 0f, 420f, 640f, 480f)     // 手前の影
        return image
    }

    private const val PhotoW = 640
    private const val PhotoH = 480
    private const val PhotoPath = "/harness/editor-photo.png"

    /** ハーネスは画像ファイルを読めないので、読み込み済みの絵の置き場に直接入れる（ComponentScenes の seedImage と同じ）。 */
    private fun seedPhoto() {
        val cache = Class.forName("com.cardforge.ui.CardImageCache")
        val instance = cache.getField("INSTANCE").get(null)
        val entries = cache.getDeclaredField("entries").apply { isAccessible = true }.get(instance)
        val entry = Class.forName("com.cardforge.ui.CardImageCache\$Entry").declaredConstructors.first().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val map = entries as MutableMap<String, Any>
        val photo = samplePhoto()
        for (size in listOf(160, 320, 640)) map["$size|$PhotoPath"] = entry.newInstance(photo, 0L, PhotoW.toLong() * PhotoH * 4)
    }

    /** どの欄にも何か書いてあるモンスター（長い名前・いちばん大きな数・写真つき）。 */
    private fun crowdedCard(library: Library): CardDef {
        val m = library.master
        val dark = AttributeFilter(m.attributes.first().id)
        val mine = CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND)
        return CardDef(
            id = "card-states",
            name = "深淵より来たりし終焉の機械竜アルティメット・ヴェルガド",
            kind = CardKind.MONSTER, level = 12, imagePath = PhotoPath,
            attributeId = m.attributes.first().id, raceId = m.races.first().id, atk = 999999, def = 999999,
            categoryIds = m.categories.map { it.id },
            cannotNormalSummon = true, uniqueOnField = UniqueScope.OWN_FIELD,
            specialSummonOnlyBy = listOf(dark, LevelFilter(Cmp.GE, 7)),
            selfRestrictions = listOf(RestrictionKind.DIRECT_ATTACK),
            effect = EffectText(
                locations = listOf(ActivationLocation.FIELD, ActivationLocation.HAND),
                limits = listOf(UsageLimit(scope = LimitScope.SAME_NAME, times = 2)),
                clauses = listOf(
                    EffectClause(
                        conditions = listOf(
                            CardExistsCondition(CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD, filters = listOf(dark))),
                            LifeCondition(PlayerRef.SELF, Cmp.LE, 4000)
                        ),
                        costs = listOf(PayLifeCost(0, CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), 500))),
                        actions = listOf(
                            DestroyAction(CardScope(count = 2, filters = listOf(LevelFilter(Cmp.LE, 4), dark))),
                            DrawAction(PlayerRef.SELF, 2),
                            DamageAction(PlayerRef.OPPONENT, 1500)
                        ),
                        optionalSteps = listOf(0), linkedSteps = listOf(1),
                        quick = true,
                        playLocks = listOf(PlayLock(filters = listOf(dark))),
                        branches = listOf(
                            EffectBranch(
                                conditions = listOf(SelfZoneCondition(listOf(ZoneType.GRAVEYARD))),
                                actions = listOf(DiscardAction(PlayerRef.OPPONENT, 1), ToHandAction(mine.copy(zone = ZoneType.DECK)))
                            )
                        )
                    ),
                    EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
                )
            )
        )
    }

    /** 案内を閉じる・「詳しい指定」を開ける動きを、40ms ごとのコマで並べる。 */
    private fun editorMotion() {
        fun Scene.frames() {
            repeat(8) { advance(40); shot() }
            strip(scale = 0.32f)
        }
        val repo = freshRepository()
        val dragon = repo.library.cards.first { it.name == "アララギの守護竜" }
        sceneAt("editor-motion-guide", 360, 640, 1f, content = { CardEditScreen(repo, dragon.id, {}) }) {
            advance(300); openEffectTab(); advance(500)
            node("分かった").performClick()
            frames()
        }
        // 下にも欄が続く「攻撃力・守備力を変化させる」で開く（畳んだ欄が最後にあると、開いた中身が画面の外に出る）。
        val weaken = dragon.copy(
            id = "card-motion", name = "動きの見本",
            effect = EffectText(clauses = listOf(EffectClause(actions = listOf(ModifyStatAction(CardScope(), StatKind.ATK, 500)))))
        )
        repo.upsertCard(weaken)
        sceneAt("editor-motion-fold", 400, 860, 1f, content = { CardEditScreen(repo, weaken.id, {}) }) {
            advance(300); openEffectTab()
            tapLast(EffectTextRenderer.actionToText(weaken.effect!!.clauses[0].actions[0], repo.library.master) + "。"); advance(600)
            swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.2f); advance(1100)
            node("詳しい指定").performClick()
            frames()
        }
    }

    /** 見た目だけを撮る（確かめは、ほかの場面がしている）。 */
    private fun editorStates() {
        seedPhoto()
        for (size in threeSizes) {
            val name = "editor-states-${size.tag}"
            val repo = freshRepository()
            val card = crowdedCard(repo.library)
            repo.upsertCard(card)
            repo.updateSettings { it.copy(seenHints = it.seenHints + "editor.effect.legend") }
            val spell = repo.library.cards.first { it.kind == CardKind.SPELL }
            var currentId by mutableStateOf(card.id)
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                key(currentId) { CardEditScreen(repo, currentId, {}) }
            }) {
                fun pages(label: String, count: Int) {
                    shot("$label-0")
                    for (i in 1..count) {
                        // 下のバーは、大きな数と大きな文字では背が高い。バーの上から指を置くと送れないので、その上から始める。
                        swipe(wDp / 2f, hDp * 0.74f, wDp / 2f, hDp * 0.2f); advance(1100)
                        shot("$label-$i")
                    }
                }
                advance(400)
                pages("basic", if (size.h < 700) 5 else 4)
                openEffectTab()
                pages("effect", if (size.h < 700) 9 else 6)
                // 消した知らせ（「元に戻す」）が出ている間も、いちばん下のボタンをその上まで送れるか。
                compose().onAllNodes(androidx.compose.ui.test.hasContentDescription("削除"))[0]
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                advance(500)
                repeat(3) { swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.2f, ms = 200); advance(300) }
                shot("undo-room")
                tapLast("元に戻す"); advance(600)
                // 長い画面を送り直さずに済むよう、行は送らずに押す（tapLast）。
                // 行を押して開く窓：縛り（小さな窓）と、その中の絞り込み、カード全体の回数制限、数えて決めるコスト、素材での召喚。
                val effect = card.effect!!
                val lock = effect.clauses[0].playLocks[0]
                tapLast(EffectTextRenderer.playLockToText(lock, repo.library.master)); advance(600)
                shot("dialog-lock")
                tapLast("闇属性"); advance(600)
                shot("dialog-filter")
                tapLast("キャンセル"); advance(400)
                tapLast("キャンセル"); advance(400)
                tapLast(EffectTextRenderer.limitToText(effect.limits[0], repo.library.master, cardWide = true)); advance(600)
                shot("dialog-limit-common")
                tapNow("キャンセル"); advance(400)
                tapLast(EffectTextRenderer.costToText(effect.clauses[0].costs[0], repo.library.master)); advance(600)
                pages("dialog-count", 1)
                tapDesc("閉じる"); advance(500)
                tapLast("効果の文を追加"); advance(900)
                reachInSheet("素材を送って特殊召喚する（儀式・融合など）")
                frontNode("素材を送って特殊召喚する（儀式・融合など）").performClick(); advance(900)
                pages("dialog-material", 1)
                tapDesc("閉じる"); advance(500)
                tapNow("テキスト"); advance(400)
                pages("text", 1)
                tapNow("基本"); advance(400)
                tap("切り抜き"); advance(600)
                shot("crop")
                tap("切り抜かない"); advance(500)
                currentId = spell.id
                advance(400)
                shot("spell")
                // 要らない注意が出ないよう、いちばん上から撮る。
                openEffectTab()
                bringIntoView("この効果を保存"); advance(300)
                tap("この効果を保存"); advance(600)
                shot("name-preset")
            }
        }
    }

    // -----------------------------------------------------------------------
    // 保存した効果の書き出しと取り込み（画面は SavedEffectsScreen・EffectExchangeUi、中身は data/EffectExchange.kt）
    // -----------------------------------------------------------------------

    /** 場面のクリップボード。描画の環境には本物が無いので、画面に渡して、コピーした文・貼り付ける文を場面が読み書きする。 */
    private class FakeClipboard : androidx.compose.ui.platform.ClipboardManager {
        var value: String? = null
        override fun getText(): androidx.compose.ui.text.AnnotatedString? = value?.let { androidx.compose.ui.text.AnnotatedString(it) }
        override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) {
            value = annotatedString.text
        }
    }

    @androidx.compose.runtime.Composable
    private fun WithClipboard(clip: FakeClipboard, content: @androidx.compose.runtime.Composable () -> Unit) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalClipboardManager provides clip,
            content = content
        )
    }

    /** カードもデッキも属性なども無いライブラリ（取り込む側。効果が使う属性などが「新しく足す」になる）。 */
    private fun emptyRepository(): com.cardforge.data.LibraryRepository {
        val repo = freshRepository()
        repo.library.decks.forEach { repo.deleteDeck(it.id) }
        repo.library.cards.forEach { repo.deleteCard(it.id) }
        MasterKind.entries.forEach { kind ->
            repo.library.master.entries(kind).forEach { repo.deleteMasterEntry(kind, it.id) }
        }
        repo.forgetUndo()
        return repo
    }

    /**
     * 下見のシートの中の、ぴったりその文言の要素（チップなど）を、見える所まで送ってから押す。
     * 一覧は見えている行だけを組むので、下の行のチップは、送るまで無い（文言を「含む」説明の文に当たってしまう）。
     */
    private fun Scene.tapInSheet(text: String) {
        val exact = androidx.compose.ui.test.hasText(text, substring = false)
        repeat(12) {
            val n = compose().onAllNodes(exact).fetchSemanticsNodes().firstOrNull()
            if (n != null) {
                val top = n.positionInWindow.y / density
                val bottom = top + n.size.height / density
                // シートの題の下・下に固定した行（これから起きること・ボタン）の上に、全体が出ているか。
                if (top > 110f && bottom < hDp - 160f) {
                    compose().onAllNodes(exact)[0].performClick()
                    advance(300)
                    return
                }
            }
            swipe(wDp / 2f, hDp * 0.60f, wDp / 2f, hDp * 0.42f, ms = 300); advance(1100)
        }
        error("「$text」がシートの中に出てこない")
    }

    private fun oneStep(vararg actions: Action) = EffectText(clauses = listOf(EffectClause(actions = actions.toList())))

    /** 書き出す側の保存した効果を3つ入れる（最後に入れる「闇竜破壊」は属性と種族を指す）。入れた順に返す。 */
    private fun saveSampleEffects(repo: com.cardforge.data.LibraryRepository): List<EffectPreset> {
        val m = repo.library.master
        repo.saveEffectPreset("2枚ドロー", oneStep(DrawAction(PlayerRef.SELF, 2)))
        repo.saveEffectPreset("500ダメージ", oneStep(DamageAction(PlayerRef.OPPONENT, 500)))
        // 新しく保存したものが一覧のいちばん上に出る。
        repo.saveEffectPreset(
            "闇竜破壊",
            oneStep(DestroyAction(CardScope(filters = listOf(AttributeFilter(m.attributes.first().id), RaceFilter(m.races.first().id)))))
        )
        repo.forgetUndo()
        return repo.library.effectPresets
    }

    /** 効果の文（名前で比べる。取り込むと属性などの ID は替わるので、中身は文で比べる）。 */
    private fun textsOf(repo: com.cardforge.data.LibraryRepository): Map<String, String> =
        repo.library.effectPresets.associate { p ->
            p.name to EffectTextRenderer.renderGenerated(
                CardDef(id = p.id, name = p.name, kind = CardKind.SPELL, effect = p.effect), repo.library.master
            )
        }

    /**
     * 場面の確かめを数える。[expected] は、その場面が最後まで進んだときの数。場面が途中で止まると（押す先が無いなど）、
     * 残りの確かめが黙って抜けるので、数が足りなければ失敗にする。
     */
    private class Checks(
        private val name: String,
        private val failures: MutableList<String>,
        private val out: PrintStream,
        private val expected: Int
    ) {
        private var done = 0
        fun check(label: String, ok: Boolean) {
            out.println("CHECK $name $label: $ok")
            done++
            if (!ok) failures += "$name $label"
        }

        /** 終わりに呼ぶ。確かめた数を返す。 */
        fun close(): Int {
            if (done != expected) failures += "$name ran $done of $expected checks (the scene stopped early)"
            return maxOf(done, expected)
        }
    }

    /** 全部をファイルに書き出し、空のライブラリに取り込み、元に戻す。 */
    private fun effectsExportImport() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "effects-export-import-${size.tag}"
            val c = Checks(name, failures, out, expected = 13)
            val source = freshRepository()
            saveSampleEffects(source)
            val before = textsOf(source)
            val clip = FakeClipboard()
            android.content.FakeFiles.reset()
            android.content.FakeFiles.acceptCreate = true

            // ---- 書き出す側 ----
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(source, {}) }
            }) {
                advance(300)
                shot("0-list")
                c.check("the list starts with the newest effect", exists("闇竜破壊") && source.library.effectPresets.size == 3)
                tapNow("書き出す"); advance(700)
                shot("1-choose")
                c.check("all three are chosen at first", exists("選んだ効果 3 / 3"))
                tapNow("ファイルに保存"); advance(900)
                shot("2-written")
                val written = android.content.FakeFiles.written.singleOrNull()?.decodeToString().orEmpty()
                c.check(
                    "one file was written, one line, with the marker",
                    written.contains("\"file\":\"cardforge-effects\"") && !written.contains('\n') && written.contains("闇竜破壊")
                )
                c.check("the screen says so", exists("保存した効果3個を、ファイルに書き出しました。"))
            }
            val file = android.content.FakeFiles.written.singleOrNull() ?: ByteArray(0)

            // ---- 取り込む側（空のライブラリ）----
            val target = emptyRepository()
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = file
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(target, {}) }
            }) {
                advance(300)
                shot("3-empty")
                c.check("the empty library says what to do", exists("保存した効果がまだありません"))
                tapNow("取り込む"); advance(500)
                shot("4-input")
                c.check("the input window offers paste, file and a field", exists("コピーした文を貼り付け") && exists("ファイルから選ぶ") && exists("書き出した文"))
                tapNow("ファイルから選ぶ"); advance(900)
                shot("5-preview")
                c.check("the preview counts three new effects", dumpTexts().any { it.contains("新しい効果3個") })
                c.check(
                    "the entries that will be added are listed",
                    dumpTexts().any { it.contains("を新しく足します") } || run {
                        // 一覧の下のほうにある（まとめて組まない一覧なので、送って出す）。
                        swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.25f); advance(1100)
                        swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.25f); advance(1100)
                        swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.25f); advance(1100)
                        dumpTexts().any { it.contains("を新しく足します") }
                    }
                )
                shot("6-preview-end")
                c.check("the line above the button says what will happen", dumpTexts().any { it.contains("新しい効果3個") && it.contains("を取り込みます。") })
                tapLast("取り込む"); advance(1200)
                shot("7-imported")
                c.check("three effects arrived with the same texts", textsOf(target) == before)
                c.check("the attribute and the race were added", target.library.master.attributes.size == 1 && target.library.master.races.size == 1)
                c.check("the result is announced with an undo", dumpTexts().any { it.startsWith("保存した効果を取り込みました：新しい効果3個") } && exists("元に戻す"))
                tapNow("元に戻す"); advance(900)
                shot("8-undone")
                c.check("undo empties the library again", target.library.effectPresets.isEmpty() && target.library.master.attributes.isEmpty() && exists("取り込みを元に戻しました。"))
            }
            total += c.close()
        }
        finish("effects-export-import", total, failures)
    }

    /** 1つを共有・コピーし、挨拶の文に挟んで貼り付けて取り込む。もう一度貼ると「手元にある効果」。 */
    private fun effectsSharePaste() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "effects-share-paste-${size.tag}"
            val c = Checks(name, failures, out, expected = 9)
            val source = freshRepository()
            saveSampleEffects(source)
            val before = textsOf(source)
            val clip = FakeClipboard()
            android.content.FakeShare.reset()

            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(source, {}) }
            }) {
                advance(300)
                // 並びは新しい順。いちばん上の行が「闇竜破壊」。
                tap("共有", 0); advance(400)
                val shared = android.content.FakeShare.texts.singleOrNull().orEmpty()
                c.check("share hands one line of text with only that effect to the share sheet", shared.contains("闇竜破壊") && !shared.contains("2枚ドロー") && !shared.contains('\n'))
                tap("コピー", 0); advance(500)
                shot("0-copied")
                c.check("copy puts the same text on the clipboard and says so", clip.value == shared && exists("「闇竜破壊」をコピーしました。貼り付けて渡せます。"))
                // 行のメニュー（名前を変える・ファイルに保存・削除する）。
                tapDesc("「闇竜破壊」の操作"); advance(400)
                shot("1-row-menu")
                c.check("the row menu offers rename, file and delete", exists("名前を変える") && exists("ファイルに保存") && exists("削除する"))
                tapNow("削除する"); advance(600)
                shot("2-deleted")
                c.check("delete is at once, with an undo", source.library.effectPresets.none { it.name == "闇竜破壊" } && exists("元に戻す"))
                tapNow("元に戻す"); advance(700)
                c.check("undo brings the effect back", textsOf(source) == before)
            }

            // ---- もらった側：挨拶に挟まれた文を、クリップボードから貼り付ける ----
            val pasted = "こんにちは！この効果、強いので使ってみてください{笑}\r\n" + clip.value.orEmpty() + "\r\nでは、また。"
            val target = emptyRepository()
            clip.value = pasted
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(target, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(500)
                tapNow("コピーした文を貼り付け"); advance(900)
                shot("3-preview")
                c.check("the text is found inside the greeting", dumpTexts().any { it.contains("新しい効果1個") } && exists("闇竜破壊") && exists("新しい効果です"))
                tapLast("取り込む"); advance(1200)
                shot("4-imported")
                c.check("the effect arrived with the same text", textsOf(target)["闇竜破壊"] == before["闇竜破壊"] && target.library.effectPresets.size == 1)

                // ---- 同じ文を、欄に貼り付けて「読み込む」：もう持っているので、何も変わらない ----
                tapNow("取り込む"); advance(500)
                replaceText("書き出した文", pasted); advance(300)
                shot("5-pasted-in-field")
                tapNow("読み込む"); advance(900)
                shot("6-same")
                c.check("the same text again is a known effect", exists("手元にまったく同じ効果があります") && exists("この内容では、何も変わりません。"))
                // 押せないボタンは、本物の指で押す（意味づけの「押す」を直接呼ぶと、押せない印を素通りしてしまう）。
                val button = frontNode("取り込む")
                val off = button.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
                button.performClick(); advance(600)
                c.check("with nothing to change, the import button is off", off && target.library.effectPresets.size == 1 && exists("取り込む効果を選ぶ"))
                tapNow("やめる"); advance(700)
            }
            total += c.close()
        }
        finish("effects-share-paste", total, failures)
    }

    /** 同じ名前で中身の違う効果を、上書き・両方残す・飛ばすの3通りで取り込む。 */
    private fun effectsClash() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "effects-clash-${size.tag}"
            val c = Checks(name, failures, out, expected = 19)
            val source = freshRepository()
            saveSampleEffects(source)
            val incoming = textsOf(source)
            val text = source.exportEffects(null, java.time.LocalDate.of(2026, 12, 23)).text
            val clip = FakeClipboard()

            for ((label, tag, expectNames) in listOf(
                Triple("上書き", "overwrite", listOf("闇竜破壊", "2枚ドロー", "500ダメージ")),
                Triple("両方残す", "keep-both", listOf("闇竜破壊", "2枚ドロー", "500ダメージ", "闇竜破壊（2）")),
                Triple("飛ばす", "skip", listOf("闇竜破壊", "2枚ドロー", "500ダメージ"))
            )) {
                // 手元：同じ名前で中身の違う「闇竜破壊」と、まったく同じ「2枚ドロー」。「500ダメージ」は持っていない。
                val target = freshRepository()
                target.saveEffectPreset("闇竜破壊", oneStep(DamageAction(PlayerRef.OPPONENT, 300)))
                target.saveEffectPreset("2枚ドロー", oneStep(DrawAction(PlayerRef.SELF, 2)))
                target.forgetUndo()
                val mine = textsOf(target)
                val keptId = target.library.effectPresets.first { it.name == "闇竜破壊" }.id
                clip.value = text
                sceneAt(name, size.w, size.h, size.fontScale, content = {
                    WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(target, {}) }
                }) {
                    advance(300)
                    tapNow("取り込む"); advance(500)
                    tapNow("コピーした文を貼り付け"); advance(900)
                    if (label == "上書き") {
                        shot("0-preview")
                        c.check(
                            "the preview names the three kinds",
                            dumpTexts().any { it.contains("新しい効果1個・同じ名前で中身の違う効果1個・同じなので飛ばす効果1個") }
                        )
                        c.check("the clash starts at keep both", dumpTexts().any { it.contains("別の名前で足す効果1個") })
                        c.check("both texts are shown to compare", exists("手元の「闇竜破壊」") && exists("同じ名前の「闇竜破壊」は、中身が違います"))
                    }
                    // 「両方残す」は初めから選ばれているので、いちど別の扱いにしてから選び直す（チップが本当に効くことを見る）。
                    if (label == "両方残す") tapInSheet("飛ばす")
                    tapInSheet(label)
                    shot("1-chosen-$tag")
                    c.check("$label: the line above the button follows the choice", dumpTexts().any {
                        when (label) {
                            "上書き" -> it.contains("新しい効果1個・上書きする効果1個を取り込みます。")
                            "両方残す" -> it.contains("新しい効果1個・別の名前で足す効果1個を取り込みます。")
                            else -> it == "新しい効果1個を取り込みます。"
                        }
                    })
                    tapLast("取り込む"); advance(1200)
                    shot("2-result-$tag")
                    val after = textsOf(target)
                    val names = target.library.effectPresets.map { it.name }
                    c.check("$label: the list is ${expectNames.joinToString("・")}", names == expectNames)
                    when (label) {
                        "上書き" -> {
                            c.check("上書き: my effect now has the incoming content, in the same place and with the same id",
                                after["闇竜破壊"] == incoming["闇竜破壊"] && target.library.effectPresets.first().id == keptId)
                            c.check("上書き: the result says so", dumpTexts().any { it.contains("新しい効果1個・上書きした効果1個") })
                            tapNow("元に戻す"); advance(900)
                            shot("3-undone-$tag")
                            c.check("上書き: undo brings my own content back", textsOf(target) == mine)
                        }
                        "両方残す" -> {
                            c.check("両方残す: mine is untouched and the incoming one has a new name",
                                after["闇竜破壊"] == mine["闇竜破壊"] && after["闇竜破壊（2）"] == incoming["闇竜破壊"])
                            c.check("両方残す: the result says so", dumpTexts().any { it.contains("新しい効果1個・別の名前で足した効果1個") })
                        }
                        else -> {
                            c.check("飛ばす: mine is untouched", after["闇竜破壊"] == mine["闇竜破壊"])
                            c.check("飛ばす: only the new effect is announced", dumpTexts().any { it.startsWith("保存した効果を取り込みました：新しい効果1個。") })
                        }
                    }
                    c.check("$label: the new effect arrived and the equal one was not doubled",
                        after["500ダメージ"] == incoming["500ダメージ"] && names.count { it == "2枚ドロー" } == 1)
                }
            }
            total += c.close()
        }
        finish("effects-clash", total, failures)
    }

    /** 壊れた文・違う文・読めない効果の混じった文。断りの文は、読む側が作ったものがそのまま出る。 */
    private fun effectsBroken() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "effects-broken-${size.tag}"
            val c = Checks(name, failures, out, expected = 12)
            val source = freshRepository()
            saveSampleEffects(source)
            val text = source.exportEffects(null, java.time.LocalDate.of(2026, 12, 23)).text
            val cardFile = freshRepository().exportAll()
            val clip = FakeClipboard()
            val target = emptyRepository()
            android.content.FakeFiles.reset()

            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(target, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(500)

                // 1. クリップボードが空。
                tapNow("コピーした文を貼り付け"); advance(400)
                shot("0-empty-clipboard")
                c.check("an empty clipboard is said plainly", exists("クリップボードに文がありません。書き出した文をコピーしてから、もう一度押してください。"))

                // 2. 途中で切れた文（コピーしそこねた）。欄の文は残る。
                val cut = text.take(text.length / 2)
                replaceText("書き出した文", cut); advance(200)
                tapNow("読み込む"); advance(600)
                shot("1-cut-off")
                c.check("a text cut in half is refused with the reader's sentence", exists(com.cardforge.data.EffectImportMessages.DAMAGED))
                c.check("the text stays in the field", exists(cut))

                // 2b. 後ろ半分だけ（頭をコピーしそこねた）。本物の文のかけらなので、「CardForge の文ではありません」とは言わない。
                replaceText("書き出した文", text.drop(text.length / 2)); advance(200)
                tapNow("読み込む"); advance(600)
                shot("1b-tail-only")
                c.check("the tail half of a real text is called damaged, not somebody else's",
                    exists(com.cardforge.data.EffectImportMessages.DAMAGED) && !exists("CardForge の保存した効果の文ではありません"))

                // 3. 保存した効果の文ではない文。
                replaceText("書き出した文", "こんにちは。効果を送ります（あとで）"); advance(200)
                tapNow("読み込む"); advance(600)
                shot("2-no-json")
                c.check("a text without any JSON is refused", exists(com.cardforge.data.EffectImportMessages.NO_JSON))

                // 4. ほかのアプリの JSON。
                replaceText("書き出した文", "{\"name\":\"something else\",\"items\":[1,2,3]}"); advance(200)
                tapNow("読み込む"); advance(600)
                shot("3-not-ours")
                c.check("somebody else's JSON is refused", exists(com.cardforge.data.EffectImportMessages.NOT_OURS))

                // 5. カードの書き出しファイル（保存した効果は入っていない）を選んだ。
                android.content.FakeFiles.nextOpen = cardFile.toByteArray()
                tapNow("ファイルから選ぶ"); advance(900)
                shot("4-card-file")
                c.check("a card file without saved effects is refused, and says where cards go", exists(com.cardforge.data.EffectImportMessages.CARD_FILE))

                // 6. 読めない効果しか無い（この版の知らない種類の処理）。
                val unknownOnly = text.replace("\"type\":\"draw\"", "\"type\":\"draw-twice\"")
                    .replace("\"type\":\"destroy\"", "\"type\":\"vanish\"").replace("\"type\":\"damage\"", "\"type\":\"zap\"")
                replaceText("書き出した文", unknownOnly); advance(200)
                tapNow("読み込む"); advance(600)
                shot("5-none-readable")
                c.check("nothing readable: refused, with the names and the reason on the next lines",
                    dumpTexts().any { it.startsWith(com.cardforge.data.EffectImportMessages.NONE_READABLE) && it.contains("読めない効果が3個") })
                c.check("that refusal says what to do next, and does not say that the rest will be imported",
                    dumpTexts().any { it.endsWith(com.cardforge.data.EffectImportMessages.NONE_READABLE_NEWER) } && !exists("それ以外を取り込みます"))
                c.check("nothing was written by any refusal", target.library.effectPresets.isEmpty())

                // 7. 読めない効果が1つ混じっている：残りを取り込める。知らせに、読めなかった効果の名前が出る。
                val oneUnknown = text.replace("\"type\":\"draw\"", "\"type\":\"draw-twice\"")
                replaceText("書き出した文", oneUnknown); advance(200)
                tapNow("読み込む"); advance(900)
                shot("6-one-dropped")
                c.check("one unreadable effect is named in a note, the other two can be imported",
                    dumpTexts().any { it.contains("この版では読めない効果が1個ありました（「2枚ドロー」）") } && dumpTexts().any { it.contains("新しい効果2個") })
                tapLast("取り込む"); advance(1200)
                shot("7-imported-rest")
                c.check("the two readable effects arrived", target.library.effectPresets.map { it.name }.toSet() == setOf("闇竜破壊", "500ダメージ"))
            }
            total += c.close()
        }
        finish("effects-broken", total, failures)
    }

    /**
     * 保存した効果への入口：ホームの行、カード一覧のメニュー（アプリの土台を通して、開く・戻る）、
     * カードの書き出しに「保存した効果も入ります」の行、編集画面の「保存した効果」の行のメニュー（コピー）と「もらった効果を取り込む」。
     */
    private fun effectsPlaces() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "effects-places-${size.tag}"
            val c = Checks(name, failures, out, expected = 11)
            val clip = FakeClipboard()

            // ---- アプリの土台から ----
            val repo = freshRepository()
            saveSampleEffects(repo)
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.AppRoot(repo) }
            }) {
                advance(400)
                tap("保存した効果"); advance(900)
                shot("0-home-row")
                c.check("home leads to the saved effects", exists("書き出す") && exists("闇竜破壊"))
                androidx.activity.compose.BackPresses.press(); advance(900)
                shot("1-home")
                c.check("back returns to home, which counts them", exists("カードフォージ") && exists("3個"))
                tap("カードを作る"); advance(900)
                tapDesc("取り込み・書き出し"); advance(400)
                shot("2-card-menu")
                c.check("the card list's menu names the saved effects", exists("保存した効果の取り込み・書き出し"))
                tapNow("ファイルに書き出す"); advance(800)
                shot("3-card-export")
                c.check("exporting everything says that the saved effects go along", exists("全部を選んでいるので、保存した効果3個も入ります。"))
                tapNow("やめる"); advance(700)
                tapDesc("取り込み・書き出し"); advance(400)
                tapNow("保存した効果の取り込み・書き出し"); advance(900)
                c.check("the menu entry opens the same screen", exists("書き出す") && exists("闇竜破壊"))
            }

            // ---- 全部を書き出したファイルを、カード一覧から取り込む：保存した効果も来ると、下見が言う ----
            val full = repo.exportAll()
            val moved = emptyRepository()
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = full.toByteArray()
            sceneAt(name, size.w, size.h, size.fontScale, content = { com.cardforge.ui.CardListScreen(moved, {}, {}, {}) }) {
                advance(300)
                tap("ファイルから取り込む"); advance(900)
                var listed = false
                repeat(40) {
                    if (!listed) {
                        listed = exists("保存した効果（3）")
                        if (!listed) { swipe(wDp / 2f, hDp * 0.62f, wDp / 2f, hDp * 0.30f, ms = 300); advance(1100) }
                    }
                }
                shot("3b-card-import-effects")
                c.check("the card import preview lists the saved effects that come along", listed && dumpTexts().any { it.contains("「闇竜破壊」") })
                tapLast("取り込む"); advance(1500)
                c.check("they arrive with the cards", moved.library.effectPresets.size == 3 && moved.library.cards.size == 20)
            }

            // ---- 編集画面から ----
            val editing = freshRepository()
            saveSampleEffects(editing)
            val card = editing.library.cards.first { it.name == "アララギの守護竜" }
            val theirs = freshRepository()
            theirs.saveEffectPreset("もらったドロー", oneStep(DrawAction(PlayerRef.SELF, 3)))
            val gift = theirs.exportEffects(null, java.time.LocalDate.of(2026, 12, 23)).text
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { CardEditScreen(editing, card.id, {}) }
            }) {
                advance(300)
                openEffectTab()
                tap("保存した効果 (3)"); advance(800)
                tapDesc("「闇竜破壊」の操作"); advance(400)
                shot("4-editor-preset-menu")
                c.check("a saved effect's menu in the editor offers share and copy", exists("共有する") && exists("コピーする"))
                tapNow("コピーする"); advance(1000)
                shot("5-editor-copied")
                c.check("copy closes the sheet, fills the clipboard and says so",
                    clip.value.orEmpty().contains("闇竜破壊") && exists("「闇竜破壊」をコピーしました。貼り付けて渡せます。") && !exists("置き換える"))
                clip.value = gift
                // 知らせが消えるのを待つ（小さな画面では、知らせがボタンに重なっている）。
                advance(3500)
                tap("もらった効果を取り込む"); advance(600)
                shot("6-editor-import")
                tapNow("コピーした文を貼り付け"); advance(900)
                tapLast("取り込む"); advance(1200)
                shot("7-editor-imported")
                c.check("importing in the editor adds to the saved effects and offers an undo",
                    editing.library.effectPresets.any { it.name == "もらったドロー" } && exists("元に戻す") && exists("保存した効果 (4)"))
                c.check("the card being edited is not changed by the import", editing.library.card(card.id) == card)
            }
            total += c.close()
        }
        finish("effects-places", total, failures)
    }

    /**
     * 大きな文（700個、10万文字を超える）を貼り付けて取り込む。長い文は欄に出さずに持ち、画面を止めないよう裏で読む。
     * その道を、本物の画面で通す（裏で読むので、下見が出るまで、時計を少しずつ進めながら待つ）。
     */
    private fun effectsLarge() {
        val failures = mutableListOf<String>()
        val name = "effects-large-360fs13"
        val c = Checks(name, failures, out, expected = 4)
        val source = freshRepository()
        repeat(700) { i -> source.saveEffectPreset("効果その${i + 1}", oneStep(DamageAction(PlayerRef.OPPONENT, 100 + i))) }
        val text = source.exportEffects(null, java.time.LocalDate.of(2026, 12, 23)).text
        val clip = FakeClipboard().apply { value = text }
        val target = emptyRepository()
        sceneAt(name, 360, 640, 1.3f, content = {
            WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(target, {}) }
        }) {
            advance(300)
            tapNow("取り込む"); advance(500)
            tapNow("コピーした文を貼り付け")
            var waited = 0
            while (!exists("取り込む効果を選ぶ") && waited < 600) {
                Thread.sleep(50); advance(100); waited++
            }
            // 下見のシートが上がりきるのを待つ。
            advance(800)
            shot("0-preview")
            c.check("a text of ${text.length} characters (over 100,000) is read in the background and the preview opens",
                text.length > 100_000 && exists("取り込む効果を選ぶ"))
            c.check("the preview counts all 700", dumpTexts().any { it.contains("新しい効果700個") })
            tapLast("取り込む"); advance(2500)
            shot("1-imported")
            c.check("all 700 arrive", target.library.effectPresets.size == 700)
            c.check("the result is announced with an undo", dumpTexts().any { it.contains("新しい効果700個") } && exists("元に戻す"))
        }
        finish("effects-large", c.close(), failures)
    }

    /**
     * 人からもらった、わざと極端にした効果（60個の効果・80重の「〜ではない」・2万文字の名前の絞り込み・Int の端の数）を
     * 持つカードを、編集画面で開く。取り込みの下見にも通す。落ちずに開き、タブを替えられ、保存の確かめが動くことを見る。
     */
    private fun editorHostile() {
        val failures = mutableListOf<String>()
        var total = 0
        val deepNot = (1..80).fold<Int, CardFilter>(KindFilter(CardKind.MONSTER)) { inner, _ -> NotFilter(inner) }
        val hostile = EffectText(
            limits = listOf(UsageLimit(times = Int.MAX_VALUE, clauseIndices = (0 until 60).toList())),
            clauses = listOf(
                EffectClause(actions = listOf(DestroyAction(CardScope(filters = listOf(deepNot))))),
                EffectClause(actions = listOf(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜".repeat(20_000))))))),
                EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, Int.MAX_VALUE), DrawAction(PlayerRef.BOTH, 1_000_000_000)))
            ) + List(57) { EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1))) }
        )
        for (size in listOf(threeSizes[0], threeSizes[2])) {
            val name = "editor-hostile-${size.tag}"
            val c = Checks(name, failures, out, expected = 5)
            // よその人のライブラリから書き出した文を、手元で取り込む（画面を通す）。
            val theirs = freshRepository()
            theirs.saveEffectPreset("もらった効果", hostile)
            val clip = FakeClipboard().apply { value = theirs.exportEffects(null, java.time.LocalDate.of(2026, 12, 23)).text }
            val repo = freshRepository()
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(repo, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(500)
                tapNow("コピーした文を貼り付け"); advance(1500)
                shot("0-preview")
                c.check("the preview opens on the hostile effect", exists("取り込む効果を選ぶ") && exists("もらった効果"))
                tapLast("取り込む"); advance(1500)
                shot("1-imported")
                c.check("it was imported", repo.library.effectPresets.any { it.name == "もらった効果" })
            }
            val effect = repo.library.effectPresets.firstOrNull { it.name == "もらった効果" }?.effect ?: hostile
            val card = CardDef(
                id = "card-hostile", name = "もらった効果のカード", kind = CardKind.SPELL, effect = effect
            )
            repo.upsertCard(card)
            var backs = 0
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, card.id, onBack = { backs++ }) }) {
                advance(500)
                shot("2-basic")
                c.check("the editor opens on the card", exists("カードを編集") && exists("カード名"))
                openEffectTab(); advance(800)
                shot("3-effect")
                swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.25f); advance(1100)
                shot("4-effect-more")
                c.check("the effect tab shows the first effect box", exists("効果 ①"))
                tapNow("テキスト"); advance(800)
                shot("5-text")
                tapNow("保存"); advance(900)
                shot("6-save")
                c.check("save answers (saved, or the check list is shown)", backs == 1 || exists("まだ保存できません") || exists("保存の前に"))
            }
            total += c.close()
        }
        finish("editor-hostile", total, failures)
    }

    /**
     * よその人の文の、保存した効果の ID は、手元の ID と重ならなければそのまま入る。一覧の見出しの鍵と同じ文字の ID
     * （"#intro"・"#head"）を持つ効果を、本物の画面で取り込み、一覧・書き出すシート・編集画面のシートを開く（RX-1）。
     * 以前は、行の鍵が ID そのままだったので、取り込んだとたんに一覧が例外を投げ、次の起動でも開くたびに落ちた。
     */
    private fun effectsHostileIds() {
        val failures = mutableListOf<String>()
        var total = 0
        // 書き出すシートはライブラリの順（初めが上）、一覧は新しい順（終わりが上）。見出しのすぐ隣に来るように並べる。
        val ids = listOf("#head", "#summary", "effect:0", "#intro")
        val source = freshRepository()
        saveSampleEffects(source)
        source.saveEffectPreset("3枚ドロー", oneStep(DrawAction(PlayerRef.SELF, 3)))
        var text = source.exportEffects(null, java.time.LocalDate.of(2026, 12, 24)).text
        source.library.effectPresets.forEachIndexed { i, preset -> text = text.replace("\"id\":\"${preset.id}\"", "\"id\":\"${ids[i]}\"") }
        for (size in threeSizes) {
            val name = "effects-hostile-ids-${size.tag}"
            val c = Checks(name, failures, out, expected = 9)
            val clip = FakeClipboard().apply { value = text }
            val repo = freshRepository()
            val dir = System.getProperty("cardforge.files")
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(repo, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(500)
                tapNow("コピーした文を貼り付け"); advance(900)
                shot("0-preview")
                c.check("the preview opens on the four effects", exists("取り込む効果を選ぶ") && dumpTexts().any { it.contains("新しい効果4個") })
                tapLast("取り込む"); advance(1200)
                shot("1-imported")
                c.check("the ids arrive as they are in the text", repo.library.effectPresets.map { it.id } == ids)
                c.check("the list shows the newest effect under its first line", exists("3枚ドロー") && exists("1つずつ「共有」「コピー」で人に渡せます"))
                tapNow("書き出す"); advance(800)
                shot("2-export-sheet")
                c.check("the export sheet opens with all four chosen", exists("書き出す効果を選ぶ") && exists("選んだ効果 4 / 4"))
                tapNow("やめる"); advance(700)
            }
            // 書けたものが、次の起動で読むもの。
            kotlinx.coroutines.runBlocking { repo.awaitSaved() }
            c.check("library.json holds the ids", java.io.File(dir, "library.json").readText().let { it.contains("\"#intro\"") && it.contains("\"#head\"") })
            System.setProperty("cardforge.files", dir)
            val reopened = com.cardforge.data.LibraryRepository(android.content.Context()).also { it.load() }
            var opened: Throwable? = null
            // 行が全部いちどに組まれる背の高い窓で開く（鍵の重なりは、同じ回に組まれた項目の間でだけ例外になる）。
            runCatching {
                sceneAt("$name-again", 400, 2000, 1f, density = 1f, content = {
                    WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(reopened, {}) }
                }) {
                    advance(400)
                    shot("0-list")
                    c.check("after a restart the list shows all four at once", listOf("2枚ドロー", "500ダメージ", "闇竜破壊", "3枚ドロー").all { exists(it) })
                    tapNow("書き出す"); advance(800)
                    shot("1-export-sheet")
                    c.check("and the export sheet lists all four", exists("選んだ効果 4 / 4") && dumpTexts().count { it == "3枚ドロー" } == 2)
                }
            }.onFailure { opened = it }
            val card = reopened.library.cards.first { it.name == "アララギの守護竜" }
            runCatching {
                sceneAt("$name-editor", size.w, size.h, size.fontScale, content = { CardEditScreen(reopened, card.id, {}) }) {
                    advance(300)
                    openEffectTab()
                    tap("保存した効果 (4)"); advance(800)
                    shot("0-sheet")
                    c.check("the editor's sheet of saved effects opens", exists("3枚ドロー") && exists("置き換える"))
                }
            }.onFailure { opened = opened ?: it }
            c.check("no screen threw while opening", opened == null)
            opened?.let { out.println("NOTE $name: ${it::class.simpleName}: ${it.message?.take(120)}") }
            total += c.close()
        }
        finish("effects-hostile-ids", total, failures)
    }

    private inline fun millis(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    /** いま組まれている、その文言ぴったりの要素の数（遅延リストは、見えている行と前後の数行だけを組む）。 */
    private fun Scene.composed(text: String): Int =
        compose().onAllNodes(androidx.compose.ui.test.hasText(text, substring = false)).fetchSemanticsNodes().size

    /**
     * シートの中の一覧で、ぴったりその文言の要素のうち、一覧の窓（[above] の文言の下から「閉じる」のボタンの上まで）に
     * 全体が見えているものを押す。無ければ、一覧を送って探す。遅延リストは、窓の少し外の行も組んでいるので、
     * 場所を見ずに初めの要素を押すと、見出しの陰に隠れた行に当たる。まったく見えていない要素を「押す」と、窓の左上の角
     * （シートの外）が押され、シートが閉じてしまう。
     */
    private fun Scene.tapInList(text: String, above: String) {
        val exact = androidx.compose.ui.test.hasText(text, substring = false)
        repeat(12) {
            val head = node(above).fetchSemanticsNode()
            val top = (head.positionInWindow.y + head.size.height) / density
            val bottom = frontNode("閉じる").fetchSemanticsNode().positionInWindow.y / density
            val nodes = compose().onAllNodes(exact).fetchSemanticsNodes()
            val index = nodes.indexOfFirst { n ->
                val y = n.positionInWindow.y / density
                y >= top + 4f && y + n.size.height / density <= bottom - 4f
            }
            if (index >= 0) {
                compose().onAllNodes(exact)[index].performClick()
                advance(300)
                return
            }
            swipe(wDp / 2f, hDp * 0.60f, wDp / 2f, hDp * 0.42f, ms = 300); advance(1100)
        }
        error("「$text」が一覧の中に出てこない")
    }

    /**
     * 編集画面の「保存した効果」と「ほかのカードの効果」のシートを、数の多いライブラリで開く（RX-3）。
     * シートが組む行の数が、効果の数によらず少ないこと（見えている行だけ）を確かめ、開くコマに掛かった時間を書き出す
     * （時間は機械の混み具合で変わるので、確かめには使わない）。送った先の行でも、全文を見る・足す・足せない理由が働くこと。
     */
    private fun editorPresetsMany() {
        val failures = mutableListOf<String>()
        var total = 0
        for (size in threeSizes) {
            val name = "editor-presets-many-${size.tag}"
            val c = Checks(name, failures, out, expected = 11)

            // ---- 保存した効果 300個 ----
            val repo = freshRepository()
            repo.updateSettings { it.copy(seenHints = it.seenHints + "editor.effect.legend") }
            val card = repo.library.cards.first { it.name == "アララギの守護竜" }
            val master = repo.library.master
            val effects = repo.library.cards.mapNotNull { it.effect }.filter { !it.isEmpty }
            // このモンスターには足せない効果（魔法・罠の「発動時」の効果など）。いちばん新しい効果にして、先頭の行に出す。
            val refused = effects.first { card.issueAfterAppending(it, master, repo.library) != null }
            val reason = card.issueAfterAppending(refused, master, repo.library)!!.text
            val usable = effects.filter { card.issueAfterAppending(it, master, repo.library) == null }
            repeat(299) { i -> repo.saveEffectPreset("効果その${i + 1}", usable[i % usable.size]) }
            repo.saveEffectPreset("足せない効果", refused)
            repo.forgetUndo()
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, card.id, {}) }) {
                advance(300)
                openEffectTab()
                val label = "保存した効果 (300)"
                bringIntoView(label)
                val click = millis { node(label).performClick() }
                val frames = (1..6).map { millis { advance(16) } }
                advance(700)
                shot("0-open")
                val rows = composed("置き換える")
                out.println("NOTE $name saved effects: 300 in the library, $rows rows composed, click ${click}ms, first frames ${frames}ms")
                c.check("the sheet opens and counts 300", exists("300個") && exists("足せない効果"))
                c.check("only the rows near the screen are composed ($rows of 300)", rows in 1..12)
                c.check("the effect that cannot be added says why, and its button is off", exists(reason) &&
                    compose().onAllNodes(androidx.compose.ui.test.hasText("効果を追加", substring = false))[0].fetchSemanticsNode()
                        .config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled))
                // 送る: 先の行が組まれ、前の行は片付く。
                repeat(4) { swipe(wDp / 2f, hDp * 0.72f, wDp / 2f, hDp * 0.30f, ms = 250); advance(1100) }
                shot("1-scrolled")
                val later = dumpTexts().filter { it.startsWith("効果その") }
                c.check("after scrolling, later rows are there and the count stays small", later.isNotEmpty() && !exists("足せない効果") && composed("置き換える") in 1..12)
                // 送った先の行で「全文を見る」。
                if (exists("全文を見る")) {
                    val expand = millis { tapInList("全文を見る", above = "300個") }
                    out.println("NOTE $name expanding one row took ${expand}ms")
                    shot("2-row-open")
                    c.check("a row opens its whole text", exists("たたむ") && exists("300個"))
                    tapInList("たたむ", above = "300個")
                } else c.check("a row opens its whole text (no row on screen was cut)", true)
                // 送った先の行から足す。
                val before = card.effect!!.clauses.size
                val picked = dumpTexts().first { it.startsWith("効果その") }
                tapInList("効果を追加", above = "300個"); advance(900)
                shot("3-appended")
                c.check("adding from a row far down closes the sheet and says what was added",
                    !exists("300個") && dumpTexts().any { it.startsWith("「効果その") && it.endsWith("として足しました。") })
                saveCard(); advance(400)
                c.check("the card got the effect (was $before effects, picked 「$picked」)", (repo.library.card(card.id)?.effect?.clauses?.size ?: 0) > before)
            }

            // ---- ほかのカードの効果（200枚のライブラリ）----
            val big = freshRepository()
            big.updateSettings { it.copy(seenHints = it.seenHints + "editor.effect.legend") }
            val base = big.library.cards
            var n = 0
            while (big.library.cards.size < 200) {
                val src = base[n % base.size]
                big.upsertCard(src.copy(id = newId(), name = "${src.name} ${n + 1}"))
                n++
            }
            big.forgetUndo()
            val editing = big.library.cards.first { it.name == "アララギの守護竜" }
            val sources = big.library.cards.count { it.id != editing.id && it.effect?.isEmpty == false }
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(big, editing.id, {}) }) {
                advance(300)
                openEffectTab()
                bringIntoView("ほかのカードの効果を写す")
                val click = millis { node("ほかのカードの効果を写す").performClick() }
                val frames = (1..6).map { millis { advance(16) } }
                advance(700)
                shot("4-other-cards")
                val rows = composed("置き換える")
                out.println("NOTE $name other cards: $sources cards with an effect, $rows rows composed, click ${click}ms, first frames ${frames}ms")
                c.check("the sheet of other cards' effects opens and counts $sources", exists("ほかのカードの効果") && exists("${sources}個"))
                c.check("only the rows near the screen are composed ($rows of $sources)", rows in 1..12)
                c.check("these rows have no menu (nothing to rename or delete)", !existsDesc("」の操作"))
                repeat(3) { swipe(wDp / 2f, hDp * 0.72f, wDp / 2f, hDp * 0.30f, ms = 250); advance(1100) }
                shot("5-other-cards-scrolled")
                tapNow("閉じる"); advance(700)
                c.check("it closes", !exists("${sources}個"))
            }
            total += c.close()
        }
        finish("editor-presets-many", total, failures)
    }

    /** [names] の効果（どれも中身が違う）を持つ、よその人の書き出した文。 */
    private fun textOfEffects(vararg names: String, base: Int = 1): String {
        val library = Library(effectPresets = names.mapIndexed { i, n -> EffectPreset(newId(), n, oneStep(DrawAction(PlayerRef.SELF, base + i))) })
        return com.cardforge.data.exportEffectsText(library, library.effectPresets)
    }

    /**
     * チャットの発言を2つまとめてコピーして貼り付ける（RX-4）。両方の効果が下見に出て、読んだ文の数の知らせが付く。
     * 初めの文が途中で切れていると、読めた方だけを下見に出し、読めなかった文があったと知らせる。
     */
    private fun effectsTwoPasted() {
        val failures = mutableListOf<String>()
        var total = 0
        val a = textOfEffects("Aさんの効果1", "Aさんの効果2")
        val b = textOfEffects("Bさんの効果1", "Bさんの効果2", "Bさんの効果3", base = 5)
        for (size in threeSizes) {
            val name = "effects-two-pasted-${size.tag}"
            val c = Checks(name, failures, out, expected = 6)
            val repo = emptyRepository()
            val clip = FakeClipboard().apply { value = "Aさん 12:01\n$a\nBさん 12:03\n$b" }
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(repo, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(500)
                tapNow("コピーした文を貼り付け"); advance(900)
                shot("0-preview")
                c.check("the preview counts the effects of both texts", dumpTexts().any { it == "この文には：新しい効果5個" })
                c.check("and says that two texts were read", exists("保存した効果の文が2つ入っていました。両方を読みました。"))
                tapLast("取り込む"); advance(1200)
                shot("1-imported")
                c.check("all five arrive", repo.library.effectPresets.map { it.name } ==
                    listOf("Aさんの効果1", "Aさんの効果2", "Bさんの効果1", "Bさんの効果2", "Bさんの効果3"))
                advance(9000)

                // 初めの文の終わりが切れている。
                clip.value = a.dropLast(30) + "\n" + textOfEffects("Cさんの効果", base = 20)
                tapNow("取り込む"); advance(500)
                tapNow("コピーした文を貼り付け"); advance(900)
                shot("2-first-cut")
                c.check("with the first text cut off, the second is offered", dumpTexts().any { it == "この文には：新しい効果1個" } && exists("Cさんの効果"))
                c.check("and the preview says that one text could not be read", dumpTexts().any { it.startsWith("保存した効果の文が、ほかに1つ入っていましたが") })
                tapLast("取り込む"); advance(1200)
                c.check("the readable one arrives", repo.library.effectPresets.size == 6 && repo.library.effectPresets.last().name == "Cさんの効果")
            }
            total += c.close()
        }
        finish("effects-two-pasted", total, failures)
    }

    /**
     * 効果を1つずつ、続けて2回取り込む（RX-5）。知らせはどちらも「…新しい効果1個。」で、2回目の知らせが1回目を押し出す。
     * 2回目の「元に戻す」は、2回目の取り込みだけを戻す。消した直後の「元に戻す」と取り込みの知らせが続いても、取り違えない。
     */
    private fun effectsUndoTwice() {
        val failures = mutableListOf<String>()
        var total = 0
        val a = textOfEffects("Aさんの効果")
        val b = textOfEffects("Bさんの効果", base = 2)
        val cText = textOfEffects("Cさんの効果", base = 3)
        for (size in threeSizes) {
            val name = "effects-undo-twice-${size.tag}"
            val c = Checks(name, failures, out, expected = 8)
            val repo = emptyRepository()
            val clip = FakeClipboard().apply { value = a }
            fun names() = repo.library.effectPresets.map { it.name }
            sceneAt(name, size.w, size.h, size.fontScale, content = {
                WithClipboard(clip) { com.cardforge.ui.SavedEffectsScreen(repo, {}) }
            }) {
                advance(300)
                tapNow("取り込む"); advance(400)
                tapNow("コピーした文を貼り付け"); advance(700)
                tapLast("取り込む"); advance(900)
                shot("0-first")
                c.check("the first import is announced with an undo", names() == listOf("Aさんの効果") && exists("元に戻す"))
                // 1回目の知らせが出ているうちに、2回目。
                clip.value = b
                tapNow("取り込む"); advance(400)
                tapNow("コピーした文を貼り付け"); advance(700)
                tapLast("取り込む"); advance(900)
                shot("1-second")
                c.check("the second import has the same sentence and still can be undone",
                    names() == listOf("Aさんの効果", "Bさんの効果") && exists("元に戻す") &&
                        repo.undoMessage == "保存した効果を取り込みました：新しい効果1個。")
                tapNow("元に戻す"); advance(900)
                shot("2-undone")
                c.check("undo takes back the second import only", names() == listOf("Aさんの効果") && exists("取り込みを元に戻しました。"))
                c.check("and does not say that it could not", !exists("元に戻せませんでした"))
                advance(4000)

                // 取り込んですぐ、その効果を消す: 消したことの「元に戻す」は、消した効果を戻す（取り込みは戻さない）。
                clip.value = cText
                tapNow("取り込む"); advance(400)
                tapNow("コピーした文を貼り付け"); advance(700)
                tapLast("取り込む"); advance(900)
                tapDesc("「Cさんの効果」の操作"); advance(400)
                tapNow("削除する"); advance(700)
                shot("3-deleted")
                c.check("deleting right after an import offers its own undo", names() == listOf("Aさんの効果") && exists("元に戻す"))
                tapNow("元に戻す"); advance(900)
                c.check("that undo brings back the deleted effect, the import stays", names() == listOf("Aさんの効果", "Cさんの効果"))
                // 知らせが時間で消えたら、控えも捨てる（戻せるものは残らない）。
                advance(4000)
                tapDesc("「Cさんの効果」の操作"); advance(400)
                tapNow("削除する"); advance(700)
                c.check("a deletion can be undone while its note is shown", repo.undoMessage != null)
                advance(10000)
                c.check("after the note went away by itself nothing is left to undo", repo.undoMessage == null && !exists("元に戻す"))
            }
            total += c.close()
        }
        finish("effects-undo-twice", total, failures)
    }

    /**
     * 手で書き直したカードの文があるときの「自動生成し直す」（RX-7）。押すと、消す前に確かめる。やめれば文は残る。
     * 置き換えたあとは「元に戻す」で、書き直した文が戻る。書き直した文が組み立てた文と同じなら、聞かない。
     */
    private fun editorRegenerate() {
        val failures = mutableListOf<String>()
        var total = 0
        val mine = "①：わたしが何行もかけて書き直した、この竜だけの特別な言い回しの文。\n②：もう1行、手で書いた文。"
        for (size in threeSizes) {
            val name = "editor-regenerate-${size.tag}"
            val c = Checks(name, failures, out, expected = 8)
            val repo = freshRepository()
            val dragon = repo.library.cards.first { it.name == "アララギの守護竜" }
            val master = repo.library.master
            val card = dragon.withTextOverride(mine, master)
            val generated = EffectTextRenderer.renderGenerated(dragon, master)
            repo.upsertCard(card)
            repo.forgetUndo()
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, card.id, {}) }) {
                // 入力欄の中身（カードの見本にも同じ文が出るので、欄そのものを読む）。
                fun field(): String = compose().onAllNodes(
                    androidx.compose.ui.test.hasText("表示する効果テキスト", substring = false) and androidx.compose.ui.test.hasSetTextAction()
                ).fetchSemanticsNodes().firstOrNull()
                    ?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)?.text.orEmpty()
                fun shown() = field() == mine
                advance(300)
                tapNow("テキスト"); advance(400)
                bringIntoView("自動生成し直す")
                shot("0-before")
                c.check("the field holds the hand-written text", shown())
                tapNow("自動生成し直す"); advance(500)
                shot("1-asked")
                c.check("one tap asks before anything is lost",
                    exists("書き直した文を消して、いまの効果から組み立てた文に置き換えます。") && exists("置き換える") && shown())
                tapNow("キャンセル"); advance(500)
                c.check("cancel keeps the hand-written text", shown() && !exists("置き換える"))
                tapNow("自動生成し直す"); advance(500)
                tapNow("置き換える"); advance(600)
                shot("2-replaced")
                c.check("after confirming, the field holds the generated text", field() == generated)
                c.check("and an undo is offered", exists("手直しした文を、組み立てた文に置き換えました。") && exists("元に戻す"))
                tapNow("元に戻す"); advance(600)
                shot("3-undone")
                c.check("undo brings the hand-written text back", shown())
                advance(4000)
                // 書き直した文が、組み立てた文と同じなら、聞かない（消えるものが無い）。
                tapNow("自動生成し直す"); advance(500)
                tapNow("置き換える"); advance(700)
                advance(6000)
                tapNow("自動生成し直す"); advance(500)
                c.check("when the text already is the generated one, nothing is asked", !exists("置き換える") && !exists("元に戻す"))
                saveCard(); advance(400)
                c.check("the generated text is what gets saved", repo.library.card(card.id)?.textOverride == generated)
            }
            total += c.close()
        }
        finish("editor-regenerate", total, failures)
    }

    /**
     * 「カードを動かす」で「この効果を持つカード自身」を対象にしたコスト（払えない）の行（RX-8）。行の文は、払える方の
     * 種類「このカードを墓地へ送る」と同じなので、行に種類の一言を出す。注意の言うとおりに、行を押して種類を替えると直る。
     */
    private fun editorCostKind() {
        val failures = mutableListOf<String>()
        var total = 0
        val caption = com.cardforge.ui.SELF_MOVE_COST_CAPTION
        for (size in threeSizes) {
            val name = "editor-cost-kind-${size.tag}"
            val c = Checks(name, failures, out, expected = 6)
            val repo = freshRepository()
            repo.updateSettings { it.copy(seenHints = it.seenHints + "editor.effect.legend") }
            val base = repo.library.cards.first { it.kind == CardKind.MONSTER && it.effect == null }
            val card = base.copy(
                id = newId(), name = "身を捧げる番人",
                effect = EffectText(clauses = listOf(EffectClause(
                    costs = listOf(MoveCost(CardScope(selfOnly = true), MoveDestination.GRAVEYARD)),
                    actions = listOf(DrawAction(PlayerRef.SELF, 1))
                )))
            )
            repo.upsertCard(card)
            repo.forgetUndo()
            val note = checkBeforeSave(card, repo.library).issues.first { it.code == IssueCode.SELF_MOVE_COST }.message
            sceneAt(name, size.w, size.h, size.fontScale, content = { CardEditScreen(repo, card.id, {}) }) {
                advance(300)
                openEffectTab()
                bringIntoView(caption)
                shot("0-row")
                c.check("the row reads like the cost kind the note asks for", dumpTexts().contains("このカードを墓地へ送る") && exists(note))
                c.check("and says which kind it really is, in view with the note", inView(caption))
                // 行を押すと、コストのダイアログ。種類の欄に「カードを動かす」と出ている。
                node(caption).performClick(); advance(800)
                shot("1-dialog")
                c.check("the dialog shows the kind 「カードを動かす」", exists("コストの種類") && exists("カードを動かす（対象を自由に指定）"))
                tapNow("カードを動かす（対象を自由に指定）"); advance(800)
                reachInSheet("このカードを墓地へ送る")
                shot("2-kinds")
                frontNode("このカードを墓地へ送る").performClick(); advance(900)
                tapNow("決定"); advance(700)
                shot("3-fixed")
                c.check("after changing the kind, the row reads the same and the caption is gone", dumpTexts().contains("このカードを墓地へ送る") && !exists(caption))
                c.check("and the note is gone", !exists(note))
                saveCard(); advance(400)
                c.check("the saved cost is the kind that can be paid",
                    repo.library.card(card.id)?.effect?.clauses?.firstOrNull()?.costs == listOf(DiscardSelfCost(banish = false)))
            }
            total += c.close()
        }
        finish("editor-cost-kind", total, failures)
    }

    // -----------------------------------------------------------------------

    private fun storedProblem(stored: CardDef?, original: CardDef, saved: Boolean, screen: () -> String): String? = when {
        !saved -> "保存されなかった ${screen()}".trim()
        stored == null -> "保存後にカードが見つからない"
        stored != original -> "保存したカードが元と違う: " + differences(original, stored).take(8).joinToString("; ")
        else -> null
    }

    private fun report(scene: String, label: String, problem: String?, failures: MutableList<String>) {
        if (problem == null) {
            out.println("PASS $scene $label")
        } else {
            out.println("FAIL $scene $label: $problem")
            failures += "$label: $problem"
        }
    }

    private fun finish(scene: String, total: Int, failures: List<String>) {
        out.println("$scene: ${total - failures.size} / $total PASS")
        if (failures.isNotEmpty()) {
            throw AssertionError("$scene FAILED (${failures.size}):\n" + failures.joinToString("\n"))
        }
    }

    /** 2枚のカードの JSON を比べ、違う場所（パスと値）を並べる。 */
    private fun differences(a: CardDef, b: CardDef): List<String> {
        val found = mutableListOf<String>()
        fun walk(x: JsonElement?, y: JsonElement?, path: String) {
            when {
                x is JsonObject && y is JsonObject ->
                    (x.keys + y.keys).forEach { walk(x[it], y[it], "$path.$it") }

                x is JsonArray && y is JsonArray ->
                    if (x.size != y.size) found += "$path: 要素数 ${x.size} → ${y.size}"
                    else x.indices.forEach { walk(x[it], y[it], "$path[$it]") }

                x != y -> found += "$path: $x → $y"
            }
        }
        walk(json.encodeToJsonElement(CardDef.serializer(), a), json.encodeToJsonElement(CardDef.serializer(), b), "card")
        return found
    }
}

// ===========================================================================
// editor-dialog-values: 効果の編集ダイアログが、開いた値を1つも落とさないかの見張り。
//
// 見本は sealed の階層（処理・条件・コスト・数の決め方・フィルタ）の全ての子を含む（足りなければ場面が失敗する）。
// 全ての「誰の」「どこの」、選び方、「〜まで」、数で決める枚数、全てのフィルタ、消した属性への参照、
// 以前のダイアログが書いた形（count = 1 と countValue = FixedValue(2) など）、読み込んだデータにしか無い形
// （効果ごとの制限の効果番号、「このカードだけ」なのに付いている条件、古い書き方の召喚の制限など）も入れる。
//
// 見本ごとに:
//   ① 開いて何も触らずに「決定」→ 元とまったく同じ（== で比べる）。
//   ② 開いたときのプレビューの文が、元の値の文（EffectTextRenderer）と同じ（ダイアログの中の値が同じ意味）。
//   ③ 見えている欄を1つ変えて「決定」→ 期待した値（元の値のその欄だけを変えたもの）とまったく同じ。
//      ダイアログが見せない値（使われていない count、古い形の表示形式、種類なしのカウンターなど）は残っていること。
// ===========================================================================

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
private object DialogValueScene {
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    private val json = Json { encodeDefaults = true }

    // ---- 見本の材料 ----------------------------------------------------------

    private val dark = NamedEntry("attr-dark", "闇")
    private val light = NamedEntry("attr-light", "光")
    private val dragon = NamedEntry("race-dragon", "ドラゴン族")
    private val catA = NamedEntry("cat-a", "アララギ")
    private val catV = NamedEntry("cat-v", "VALIS")
    private val mana = NamedEntry("ctr-mana", "魔力カウンター")
    private val poison = NamedEntry("ctr-poison", "毒カウンター")
    private val master = MasterData(
        attributes = listOf(dark, light), races = listOf(dragon),
        categories = listOf(catA, catV), counters = listOf(mana, poison)
    )
    private val sheep = CardDef(id = "tok-sheep", name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
    private val tokens = listOf(sheep)

    /** 全ての種類のフィルタ（入れ子・消した属性への参照も）。 */
    private val allFilters: List<CardFilter> = listOf(
        KindFilter(CardKind.MONSTER), AttributeFilter(dark.id), RaceFilter(dragon.id), CategoryFilter(catA.id),
        LevelFilter(Cmp.LE, 4), AtkFilter(Cmp.GE, 1500), DefFilter(Cmp.LT, 2000), PositionFilter(Position.DEFENSE),
        NameFilter("竜"), HasEffectFilter(true), NotFilter(CategoryFilter(catV.id)), AffectedNameFilter(exclude = true),
        AnyFilter(listOf(AttributeFilter(light.id), LevelFilter(Cmp.GE, 7))), SummonedByThisFilter(),
        AttributeFilter("attr-deleted")
    )

    /** 全ての数の決め方（種類なしのカウンターも）。 */
    private val allSpecs: List<ValueSpec> = listOf(
        FixedValue(3),
        AffectedCountValue(multiplier = 2, base = 1),
        CounterValue(CardScope(who = PlayerRef.BOTH, selection = SelectionMode.ALL), mana.id, 1, 0),
        CounterValue(counterId = null),
        LevelValue(LevelSource.SUMMON_TARGET, 100, 0),
        CountValue(
            CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL,
                filters = listOf(KindFilter(CardKind.SPELL))),
            multiplier = 300, base = 100
        )
    )

    /** 対象指定の見本。全ての「誰の」×「どこの」と、珍しい指定。 */
    private val scopes: List<CardScope> = buildList {
        PlayerRef.entries.forEach { who -> ZoneType.entries.forEach { zone -> add(CardScope(who, zone)) } }
        add(CardScope(filters = allFilters))
        add(CardScope(count = 3, selection = SelectionMode.RANDOM, upTo = true))
        // 「全ての」なら枚数は使われない（見えない値）。
        add(CardScope(selection = SelectionMode.ALL, count = 3))
        // 数で決める枚数。使われない count = 2 も残ること。
        allSpecs.forEach { add(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, countSpec = it, count = 2)) }
        // 「このカード自身」なら、ほかの指定は見えない。
        add(CardScope(selfOnly = true, filters = listOf(KindFilter(CardKind.MONSTER)), count = 2, who = PlayerRef.BOTH))
        TriggerCardRef.entries.forEach { add(CardScope(triggerCard = it, who = PlayerRef.SELF, zone = ZoneType.HAND)) }
        // zones があれば zone は見ない（先頭でない zone も残ること）。
        add(CardScope(zone = ZoneType.HAND, zones = listOf(ZoneType.DECK, ZoneType.GRAVEYARD)))
        add(CardScope(zone = ZoneType.GRAVEYARD, zones = listOf(ZoneType.GRAVEYARD)))
        add(CardScope(excludeSelf = true, who = PlayerRef.BOTH, zone = ZoneType.FIELD, upTo = true, count = 2))
    }

    /** 対象指定を持つ処理を、その対象指定で作る（全ての対象指定の見本を、種類に順に割り当てる）。 */
    private val scopedActions: List<(CardScope) -> Action> = listOf(
        { DestroyAction(it) }, { BanishAction(it) }, { ToHandAction(it) }, { ToGraveAction(it) },
        { ToDeckAction(it, toBottom = true) },
        { SpecialSummonAction(it, Position.DEFENSE, PlayerRef.OPPONENT) },
        { ModifyStatAction(it, StatKind.DEF, delta = -300) },
        { ChangePositionAction(it, Position.FACE_DOWN_DEFENSE) },
        { SetSpellTrapAction(it) }, { PlaceSpellTrapAction(it) }, { ActivateCardAction(it) },
        { GrantProtectionAction(it, ProtectionKind.entries.last(), PlayerRef.BOTH) },
        { PreventAttackAction(it) },
        { GrantEffectAction(it, EffectClause(mode = ActivationMode.MANDATORY, actions = listOf(DrawAction(PlayerRef.SELF)))) },
        { RevealAction(it, RevealDuration.TURN) },
        { AddCounterAction(it, counterId = null, amount = 2) },
        { RemoveCounterAction(it, counterId = poison.id, amount = 3) },
        { ReplaceDestinationAction(it, MoveDestination.DECK_BOTTOM) }
    )

    /** 見本1つ。[clauseCount] は制限のダイアログに渡す効果の数（0 = 効果ごとの制限）。 */
    private class Sample(val label: String, val value: Any, val clauseCount: Int = 0)

    private val self = CardScope(selfOnly = true)

    private fun samples(): List<Sample> = buildList {
        // ---- 処理 ----
        scopes.forEachIndexed { i, scope ->
            val build = scopedActions[i % scopedActions.size]
            val action = build(scope)
            add(Sample("処理 ${action::class.simpleName} 対象${i + 1}", action))
        }
        // 対象指定を持つ処理は、どの種類も最低1回は「ふつうの対象」でも開く。
        scopedActions.forEach { build ->
            val action = build(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, filters = listOf(KindFilter(CardKind.MONSTER))))
            add(Sample("処理 ${action::class.simpleName} ふつう", action))
        }
        // 数の欄のある処理: 決まった数（1・2以上・0）、以前の書き方、全ての決め方。
        PlayerRef.entries.forEach { who ->
            add(Sample("処理 DrawAction ${who.name} 2枚", DrawAction(who, count = 2)))
            add(Sample("処理 DamageAction ${who.name} 800", DamageAction(who, amount = 800)))
            add(Sample("処理 RecoverAction ${who.name} 1000", RecoverAction(who, amount = 1000)))
            add(Sample("処理 DiscardAction ${who.name} ランダム2枚", DiscardAction(who, count = 2, random = true)))
            add(Sample("処理 MillAction ${who.name} 3枚", MillAction(who, count = 3)))
            add(Sample("処理 ExtraSummonAction ${who.name} 2回", ExtraSummonAction(who, count = 2)))
            add(Sample("処理 CreateTokenAction 出す側${who.name}", CreateTokenAction(sheep.id, count = 2, controller = who)))
        }
        add(Sample("処理 DrawAction 以前の書き方", DrawAction(PlayerRef.SELF, count = 1, countValue = FixedValue(2))))
        add(Sample("処理 DamageAction 以前の書き方", DamageAction(PlayerRef.OPPONENT, amount = 0, amountValue = FixedValue(500))))
        add(Sample("処理 RecoverAction 0", RecoverAction(PlayerRef.SELF, amount = 0)))
        add(Sample("処理 MillAction 0枚", MillAction(PlayerRef.OPPONENT, count = 0)))
        add(Sample("処理 ExtraSummonAction 0回", ExtraSummonAction(PlayerRef.SELF, count = 0)))
        allSpecs.forEachIndexed { i, spec ->
            add(Sample("処理 DrawAction 決め方${i + 1}", DrawAction(PlayerRef.SELF, count = 4, countValue = spec)))
            add(Sample("処理 DamageAction 決め方${i + 1}", DamageAction(PlayerRef.OPPONENT, amount = 700, amountValue = spec)))
            add(Sample("処理 DiscardAction 決め方${i + 1}", DiscardAction(PlayerRef.OPPONENT, count = 5, countValue = spec)))
        }
        add(Sample("処理 ModifyStatAction 以前の書き方", ModifyStatAction(self, StatKind.ATK, delta = 0, deltaValue = FixedValue(-500))))
        add(Sample("処理 ModifyStatAction 決め方", ModifyStatAction(self, StatKind.ATK, delta = 9, deltaValue = LevelValue(LevelSource.SELF, 100))))
        add(Sample("処理 SpecialSummonAction 以前の形（表示形式1つ）", SpecialSummonAction(self, Position.DEFENSE)))
        add(Sample(
            "処理 SpecialSummonAction 選べる表示形式2つ（先頭と違う position）",
            SpecialSummonAction(self, Position.ATTACK, PlayerRef.BOTH, listOf(Position.DEFENSE, Position.ATTACK))
        ))
        add(Sample(
            "処理 CreateTokenAction 以前の書き方",
            CreateTokenAction(sheep.id, count = 1, controller = PlayerRef.OPPONENT, positionChoices = emptyList(), countValue = FixedValue(2))
        ))
        add(Sample("処理 CreateTokenAction 消したトークン", CreateTokenAction("tok-deleted", count = 1)))
        add(Sample("処理 CreateTokenAction トークン未選択", CreateTokenAction(null, positionChoices = Position.entries)))
        add(Sample("処理 CreateTokenAction 数で決める", CreateTokenAction(sheep.id, count = 3, countValue = AffectedCountValue())))
        add(Sample("処理 AddCounterAction 種類なし0個", AddCounterAction(self, counterId = null, amount = 0)))
        add(Sample("処理 AddCounterAction 消した種類", AddCounterAction(self, counterId = "ctr-deleted", amount = 1)))
        add(Sample("処理 RemoveCounterAction 数で決める", RemoveCounterAction(self, counterId = null, amount = 4, amountValue = LevelValue())))
        add(Sample("処理 MaterialSummonAction 既定", MaterialSummonAction()))
        add(Sample(
            "処理 MaterialSummonAction 体数・以前の形",
            MaterialSummonAction(
                requirement = MaterialRequirement.COUNT, count = 3, countValue = null,
                destination = MoveDestination.BANISHED, positionChoices = emptyList()
            )
        ))
        add(Sample(
            "処理 MaterialSummonAction 隠れた体数",
            MaterialSummonAction(requirement = MaterialRequirement.LEVEL_EXACT, count = 4, countValue = AffectedCountValue())
        ))
        PhaseAdvance.entries.forEach { add(Sample("処理 AdvancePhaseAction ${it.name}", AdvancePhaseAction(it))) }
        add(Sample("処理 RestrictAction 既定", RestrictAction()))
        add(Sample(
            "処理 RestrictAction 条件つき",
            RestrictAction(PlayerRef.BOTH, RestrictionKind.ACTIVATE_ANY, allFilters.take(4), except = true, RestrictionDuration.NEXT_TURN)
        ))
        add(Sample("処理 PermitAction 既定", PermitAction()))
        add(Sample(
            "処理 PermitAction 条件つき",
            PermitAction(PlayerRef.OPPONENT, PermissionKind.entries.last(), listOf(NotFilter(KindFilter(CardKind.TRAP))), except = false)
        ))
        add(Sample(
            "処理 GrantEffectAction 中身いろいろ",
            GrantEffectAction(
                CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL),
                EffectClause(
                    mode = ActivationMode.OPTIONAL, quick = true,
                    conditions = listOf(EventCondition(GameEventType.DESTROYED, selfOnly = true)),
                    costs = listOf(PayLifeCost(500)),
                    actions = listOf(DrawAction(PlayerRef.SELF, count = 2), DamageAction(PlayerRef.OPPONENT, amount = 300)),
                    optionalSteps = listOf(1), linkedSteps = listOf(1),
                    branches = listOf(EffectBranch(actions = listOf(RestrictSummonAction())))
                )
            )
        ))
        add(Sample("処理 NegateAction", NegateAction))
        // 古い書き方の召喚の制限（場合分け・与える効果の中には、読み込んだ後も残る）。
        add(Sample("処理 RestrictSummonAction 古い書き方", RestrictSummonAction(PlayerRef.OPPONENT, SummonKind.ANY, listOf(KindFilter(CardKind.MONSTER)), except = false)))

        // ---- 条件 ----
        GameEventType.entries.forEachIndexed { i, event ->
            val who = PlayerRef.entries[i % PlayerRef.entries.size]
            add(Sample("条件 EventCondition ${event.name}", EventCondition(event, who, filters = if (i % 2 == 0) listOf(allFilters[i % allFilters.size]) else emptyList())))
        }
        add(Sample(
            "条件 EventCondition 全部の指定",
            EventCondition(
                GameEventType.TARGETED, PlayerRef.BOTH, selfOnly = false, filters = allFilters.take(3),
                cause = CauseFilter.BY_OPPONENT_EFFECT, window = EventWindow.THIS_TURN,
                sourceFilters = listOf(KindFilter(CardKind.TRAP))
            )
        ))
        CauseFilter.entries.forEach { add(Sample("条件 EventCondition 原因${it.name}", EventCondition(GameEventType.DESTROYED, cause = it, selfOnly = true))) }
        // 「このカードだけ」なのに対象の条件が付いている（読み込んだデータ）。見えないが残ること。
        add(Sample(
            "条件 EventCondition このカードだけ・隠れた条件",
            EventCondition(GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF, selfOnly = true, filters = listOf(AttributeFilter(dark.id)))
        ))
        add(Sample("条件 EventCondition 受けたダメージ・このカード", EventCondition(GameEventType.DAMAGE_TAKEN, PlayerRef.OPPONENT, selfOnly = true)))
        scopes.filterIndexed { i, _ -> i % 3 == 0 }.forEachIndexed { i, scope ->
            add(Sample("条件 CardExistsCondition 対象${i + 1}", CardExistsCondition(scope, atLeast = 1 + i % 3, negate = i % 2 == 1)))
        }
        add(Sample("条件 CardExistsCondition 0枚以上", CardExistsCondition(CardScope(), atLeast = 0)))
        Cmp.entries.forEachIndexed { i, cmp ->
            add(Sample("条件 LifeCondition ${cmp.name}", LifeCondition(PlayerRef.entries[i % 3], cmp, 1000 * i)))
        }
        ZoneType.entries.forEachIndexed { i, zone ->
            add(Sample("条件 ZoneCountCondition ${zone.name}", ZoneCountCondition(PlayerRef.entries[i % 3], zone, Cmp.entries[i % Cmp.entries.size], i)))
        }
        add(Sample("条件 PhaseCondition 指定なし", PhaseCondition()))
        add(Sample("条件 PhaseCondition 全部・お互い", PhaseCondition(Phase.entries, PlayerRef.BOTH)))
        add(Sample("条件 PhaseCondition 1つ・相手", PhaseCondition(listOf(Phase.BATTLE), PlayerRef.OPPONENT)))
        add(Sample("条件 SelfZoneCondition 空", SelfZoneCondition()))
        add(Sample("条件 SelfZoneCondition 2つ", SelfZoneCondition(listOf(ZoneType.GRAVEYARD, ZoneType.BANISHED))))
        add(Sample("条件 CounterCondition 種類なし", CounterCondition(self, counterId = null, cmp = Cmp.GE, value = 2)))
        add(Sample("条件 CounterCondition 種類あり・相手", CounterCondition(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD), poison.id, Cmp.EQ, 0)))
        add(Sample("条件 AnyOfCondition 空", AnyOfCondition()))
        add(Sample(
            "条件 AnyOfCondition 3つ",
            AnyOfCondition(listOf(
                LifeCondition(PlayerRef.SELF, Cmp.LE, 2000),
                CounterCondition(self, null, Cmp.GE, 3),
                AnyOfCondition(listOf(PhaseCondition(listOf(Phase.END))))
            ))
        ))

        // ---- コスト ----
        add(Sample("コスト PayLifeCost 1000", PayLifeCost(1000)))
        add(Sample("コスト PayLifeCost 0", PayLifeCost(0)))
        add(Sample("コスト PayLifeCost 以前の書き方", PayLifeCost(0, amountValue = FixedValue(1000))))
        allSpecs.drop(1).forEachIndexed { i, spec -> add(Sample("コスト PayLifeCost 決め方${i + 1}", PayLifeCost(500, amountValue = spec))) }
        add(Sample("コスト DiscardCost 1", DiscardCost(1)))
        add(Sample("コスト DiscardCost 2 条件付き", DiscardCost(2, listOf(KindFilter(CardKind.MONSTER), NameFilter("竜")))))
        add(Sample("コスト BanishFromGraveCost 3 条件付き", BanishFromGraveCost(3, listOf(AttributeFilter(dark.id)))))
        add(Sample("コスト TributeCost 2 条件付き", TributeCost(2, listOf(RaceFilter(dragon.id)))))
        add(Sample("コスト TributeCost 数で決める", TributeCost(2, countValue = LevelValue(LevelSource.SUMMON_TARGET, 1, -4))))
        add(Sample("コスト MillCost 3", MillCost(3)))
        add(Sample("コスト MillCost 0", MillCost(0)))
        MoveDestination.entries.forEachIndexed { i, dest ->
            add(Sample("コスト MoveCost ${dest.name}", MoveCost(scopes[(i * 5) % scopes.size], dest)))
        }
        add(Sample("コスト MoveCost デッキ→除外 まで", MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 2, upTo = true), MoveDestination.BANISHED)))
        add(Sample("コスト DiscardSelfCost 墓地", DiscardSelfCost(banish = false)))
        add(Sample("コスト DiscardSelfCost 除外", DiscardSelfCost(banish = true)))
        RevealDuration.entries.forEach { add(Sample("コスト RevealCost ${it.name}", RevealCost(duration = it))) }
        add(Sample("コスト RevealCost 対象つき", RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, count = 2), RevealDuration.MOMENT)))
        add(Sample("コスト CounterCost 種類なし", CounterCost(self, counterId = null, amount = 2)))
        add(Sample("コスト CounterCost 種類あり", CounterCost(self, counterId = mana.id, amount = 1)))
        add(Sample("コスト CounterCost 0個", CounterCost(self, counterId = poison.id, amount = 0)))
        add(Sample("コスト CounterCost 数で決める", CounterCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD), null, amount = 3, amountValue = LevelValue(LevelSource.SUMMON_TARGET))))

        // ---- 【制限】発動回数 ----
        LimitScope.entries.forEach { scope ->
            add(Sample("制限 効果ごと ${scope.name}", UsageLimit(scope, times = 1, categoryId = if (scope == LimitScope.CATEGORY) catA.id else null)))
        }
        add(Sample("制限 効果ごと カテゴリ未選択", UsageLimit(LimitScope.CATEGORY, times = 2, categoryId = null)))
        // 読み込んだデータにしか無い形: 効果ごとの制限に効果番号と数え方、このカードで数えるのにカテゴリ。
        add(Sample("制限 効果ごと 隠れた効果番号", UsageLimit(LimitScope.SAME_NAME, 1, null, listOf(1), LimitApplies.EACH)))
        add(Sample("制限 効果ごと 隠れたカテゴリ", UsageLimit(LimitScope.THIS_CARD, 1, catV.id)))
        add(Sample("制限 効果ごと 0回", UsageLimit(times = 0)))
        LimitApplies.entries.forEach { applies ->
            add(Sample("制限 カード全体 ${applies.name}", UsageLimit(LimitScope.SAME_NAME, 2, null, listOf(0, 2), applies), clauseCount = 3))
        }
        add(Sample("制限 カード全体 無い効果番号", UsageLimit(LimitScope.THIS_CARD, 1, null, listOf(5)), clauseCount = 2))
        add(Sample("制限 カード全体 全部の効果", UsageLimit(LimitScope.CATEGORY, 1, catA.id), clauseCount = 2))

        // ---- 【制限】発動に付く縛り ----
        RestrictionKind.entries.forEachIndexed { i, kind ->
            add(Sample(
                "縛り PlayLock ${kind.name}",
                PlayLock(PlayerRef.entries[i % 3], kind, if (i % 2 == 0) emptyList() else listOf(allFilters[i % allFilters.size]), except = i % 3 != 0)
            ))
        }
    }

    // ---- 見えている欄を1つ変える --------------------------------------------

    /** 欄を1つ変える操作と、そのあと「決定」で返るべき値。 */
    private class Edit(val label: String, val perform: Probe.() -> Unit, val expected: Any)

    private fun <T> next(list: List<T>, current: T): T = list[(list.indexOf(current) + 1) % list.size]

    /** 対象指定の欄を1つ変える（このカード自身／名指し／自身を除く）。 */
    private fun scopeEdit(scope: CardScope): Pair<Probe.() -> Unit, CardScope> = when {
        scope.triggerCard != null -> Pair({ click("指定しない", last = false) }, scope.copy(triggerCard = null))
        // 「このカード自身」は「誰の」の4つ目の選択肢。元の「誰の」を選び直すと、このカード自身の指定だけが外れる。
        scope.selfOnly -> Pair({ pick("誰の", scope.who.label) }, scope.copy(selfOnly = false))
        // 「自身を除く」は「詳しい指定」の中。畳んであれば開けてから押す。
        else -> Pair(
            { openFold("詳しい指定"); toggle("この効果を持つカード自身を除く") },
            scope.copy(excludeSelf = !scope.excludeSelf)
        )
    }

    private fun Action.withScope(s: CardScope): Action = when (this) {
        is DestroyAction -> copy(scope = s)
        is BanishAction -> copy(scope = s)
        is ToHandAction -> copy(scope = s)
        is ToGraveAction -> copy(scope = s)
        is ToDeckAction -> copy(scope = s)
        is SpecialSummonAction -> copy(scope = s)
        is ModifyStatAction -> copy(scope = s)
        is ChangePositionAction -> copy(scope = s)
        is SetSpellTrapAction -> copy(scope = s)
        is PlaceSpellTrapAction -> copy(scope = s)
        is ActivateCardAction -> copy(scope = s)
        is GrantProtectionAction -> copy(scope = s)
        is PreventAttackAction -> copy(scope = s)
        is GrantEffectAction -> copy(scope = s)
        is RevealAction -> copy(scope = s)
        is AddCounterAction -> copy(scope = s)
        is RemoveCounterAction -> copy(scope = s)
        is ReplaceDestinationAction -> copy(scope = s)
        else -> error("対象指定の無い処理: $this")
    }

    private fun scopeOf(action: Action): CardScope? = when (action) {
        is DestroyAction -> action.scope
        is BanishAction -> action.scope
        is ToHandAction -> action.scope
        is ToGraveAction -> action.scope
        is ToDeckAction -> action.scope
        is SpecialSummonAction -> action.scope
        is ModifyStatAction -> action.scope
        is ChangePositionAction -> action.scope
        is SetSpellTrapAction -> action.scope
        is PlaceSpellTrapAction -> action.scope
        is ActivateCardAction -> action.scope
        is GrantProtectionAction -> action.scope
        is PreventAttackAction -> action.scope
        is GrantEffectAction -> action.scope
        is RevealAction -> action.scope
        is AddCounterAction -> action.scope
        is RemoveCounterAction -> action.scope
        is ReplaceDestinationAction -> action.scope
        else -> null
    }

    /**
     * 数の欄を1つ変える。決まった数なら [fixedLabel] の欄に1足す、決め方なら「1枚あたり」などに1足す。
     * 返すのは、変えた後の決め方。
     */
    private fun specEdit(spec: ValueSpec, fixedLabel: String): Pair<Probe.() -> Unit, ValueSpec> = when (spec) {
        is FixedValue -> Pair({ setNumber(fixedLabel, spec.value + 1) }, FixedValue(spec.value + 1))
        is CountValue -> Pair({ setNumber("1枚あたり", spec.multiplier + 1, last = true) }, spec.copy(multiplier = spec.multiplier + 1))
        is AffectedCountValue -> Pair({ setNumber("1枚あたり", spec.multiplier + 1, last = true) }, spec.copy(multiplier = spec.multiplier + 1))
        is CounterValue -> Pair({ setNumber("1個あたり", spec.multiplier + 1, last = true) }, spec.copy(multiplier = spec.multiplier + 1))
        is LevelValue -> Pair({ setNumber("レベル1あたり", spec.multiplier + 1, last = true) }, spec.copy(multiplier = spec.multiplier + 1))
    }

    /** 変えた数を、2つの欄にどう書くべきか（決まった数なら plain だけ、決め方なら plain は元のまま）。 */
    private fun expectedSlots(newSpec: ValueSpec, plainBefore: Int): Pair<Int, ValueSpec?> =
        if (newSpec is FixedValue) newSpec.value to null else plainBefore to newSpec

    private fun editsFor(sample: Sample): List<Edit> {
        val v = sample.value
        fun edit(label: String, expected: Any, perform: Probe.() -> Unit) = Edit(label, perform, expected)
        fun pickWho(label: String, who: PlayerRef, make: (PlayerRef) -> Any): Edit {
            val to = next(PlayerRef.entries, who)
            return edit("「$label」を${to.label}に", make(to)) { pick(label, to.label) }
        }
        return when (v) {
            is DrawAction -> listOf(pickWho("対象プレイヤー", v.who) { v.copy(who = it) }) +
                specEdit(v.countSpec, "枚数").let { (op, spec) ->
                    val (plain, s) = expectedSlots(spec, v.count)
                    listOf(edit("枚数", v.copy(count = plain, countValue = s), op))
                }
            is DamageAction -> listOf(pickWho("対象プレイヤー", v.who) { v.copy(who = it) }) +
                specEdit(v.amountSpec, "ポイント").let { (op, spec) ->
                    val (plain, s) = expectedSlots(spec, v.amount)
                    listOf(edit("ポイント", v.copy(amount = plain, amountValue = s), op))
                }
            is RecoverAction -> listOf(pickWho("対象プレイヤー", v.who) { v.copy(who = it) })
            is DiscardAction -> listOf(
                pickWho("対象プレイヤー", v.who) { v.copy(who = it) },
                edit("ランダム", v.copy(random = !v.random)) { toggle("ランダムに捨てさせる") }
            )
            is MillAction -> listOf(pickWho("対象プレイヤー", v.who) { v.copy(who = it) })
            is ExtraSummonAction -> listOf(pickWho("誰が", v.who) { v.copy(who = it) })
            is CreateTokenAction -> listOf(pickWho("出す側", v.controller) { v.copy(controller = it) })
            is AdvancePhaseAction -> next(PhaseAdvance.entries, v.kind).let { to ->
                listOf(edit("どう進めるか", v.copy(kind = to)) { pick("どう進めるか", to.label) })
            }
            is MaterialSummonAction -> next(MoveDestination.entries, v.destination).let { to ->
                listOf(edit("素材の行き先", v.copy(destination = to)) { pick("素材の行き先", to.label) })
            }
            is RestrictAction -> listOf(edit("以外", v.copy(except = !v.except)) { toggle("指定したカード「以外」を対象にする") })
            is PermitAction -> listOf(edit("以外", v.copy(except = !v.except)) { toggle("指定したカード「以外」を対象にする") })
            is GrantEffectAction -> listOf(
                edit("誘発即時", v.copy(granted = v.granted.copy(quick = !v.granted.quick))) { toggle("与える効果を誘発即時にする") }
            ) + scopeEdit(v.scope).let { (op, s) -> listOf(edit("対象", v.copy(scope = s), op)) }
            is SpecialSummonAction -> scopeEdit(v.scope).let { (op, s) -> listOf(edit("対象", v.copy(scope = s), op)) } +
                pickWho("特殊召喚する側", v.controller) { v.copy(controller = it) }
            is Action -> scopeOf(v)?.let { scope ->
                scopeEdit(scope).let { (op, s) -> listOf(edit("対象", v.withScope(s), op)) }
            } ?: emptyList()

            is EventCondition -> {
                val to = GameEventType.entries.first { it != v.event && !it.isPlayerEvent }
                val selfLabel = if (v.event.isPlayerEvent) "このカードが原因のときだけ" else "このカード自身が対象のときだけ"
                listOf(
                    edit("出来事", v.copy(event = to)) { pick("出来事", to.label) },
                    // この場でチェックを入れたら、使われなくなる対象の条件は消える（以前と同じ）。外したら残る。
                    edit(
                        "このカードだけ",
                        if (v.selfOnly) v.copy(selfOnly = false) else v.copy(selfOnly = true, filters = emptyList())
                    ) { toggle(selfLabel) }
                )
            }
            is CardExistsCondition -> listOf(edit("存在しない", v.copy(negate = !v.negate)) { toggle("逆に「存在しない」ことを条件にする") })
            is LifeCondition -> next(Cmp.entries, v.cmp).let { to -> listOf(edit("比較", v.copy(cmp = to)) { pick("比較", to.label) }) }
            is ZoneCountCondition -> next(ZoneType.entries, v.zone).let { to -> listOf(edit("領域", v.copy(zone = to)) { pick("領域", to.label) }) }
            is PhaseCondition -> Phase.entries[1].let { p ->
                listOf(edit("フェイズ", v.copy(phases = if (p in v.phases) v.phases - p else v.phases + p)) { click(p.label) })
            }
            is SelfZoneCondition -> ZoneType.HAND.let { z ->
                listOf(edit("場所", v.copy(zones = if (z in v.zones) v.zones - z else v.zones + z)) { click(z.label) })
            }
            is CounterCondition -> next(Cmp.entries, v.cmp).let { to -> listOf(edit("比較", v.copy(cmp = to)) { pick("比較", to.label) }) }
            is AnyOfCondition -> if (v.conditions.isEmpty()) emptyList()
            else listOf(edit("1つ目を削除", v.copy(conditions = v.conditions.drop(1))) { clickDesc("削除", last = false) })

            is PayLifeCost -> specEdit(v.amountSpec, "支払うライフ").let { (op, spec) ->
                val (plain, s) = expectedSlots(spec, v.amount)
                listOf(edit("支払うライフ", v.copy(amount = plain, amountValue = s), op))
            }
            is TributeCost -> specEdit(v.countSpec, "体数").let { (op, spec) ->
                val (plain, s) = expectedSlots(spec, v.count)
                listOf(edit("体数", v.copy(count = plain, countValue = s), op))
            }
            is CounterCost -> specEdit(v.amountSpec, "取り除く個数").let { (op, spec) ->
                val (plain, s) = expectedSlots(spec, v.amount)
                listOf(edit("取り除く個数", v.copy(amount = plain, amountValue = s), op))
            } + scopeEdit(v.scope).let { (op, s) -> listOf(edit("対象", v.copy(scope = s), op)) }
            is DiscardCost -> (if (v.count < 9) v.count + 1 else 1).let { n ->
                listOf(edit("枚数", v.copy(count = n)) { setNumber("枚数／体数", n) })
            }
            is BanishFromGraveCost -> (if (v.count < 9) v.count + 1 else 1).let { n ->
                listOf(edit("枚数", v.copy(count = n)) { setNumber("枚数／体数", n) })
            }
            is MillCost -> listOf(edit("枚数", v.copy(count = v.count + 1)) { setNumber("枚数／体数", v.count + 1) })
            is MoveCost -> next(MoveDestination.entries, v.destination).let { to ->
                listOf(edit("動かす先", v.copy(destination = to)) { pick("動かす先", to.label) })
            }
            is DiscardSelfCost -> listOf(
                edit("自身の行き先", v.copy(banish = !v.banish)) {
                    pick("コストの種類", if (v.banish) "このカードを墓地へ送る" else "このカードを除外する")
                }
            )
            is RevealCost -> next(RevealDuration.entries, v.duration).let { to ->
                listOf(edit("見せ方", v.copy(duration = to)) { pick("見せ方", to.label) })
            }

            is UsageLimit -> buildList {
                add(edit("回数", v.copy(times = v.times + 1)) { setNumber("1ターンに発動できる回数", v.times + 1) })
                // この場で数える単位をカテゴリから変えたら、使われなくなるカテゴリは消える。
                if (v.scope == LimitScope.CATEGORY) {
                    add(edit("数える単位", v.copy(scope = LimitScope.THIS_CARD, categoryId = null)) {
                        pick("数える単位", LimitScope.THIS_CARD.label)
                    })
                }
            }
            is PlayLock -> listOf(edit("以外", v.copy(except = !v.except)) { toggle("指定したカード「以外」を対象にする") })
            else -> emptyList()
        } + repick(v)
    }

    /** 「決め方」の項目の名前（ValueSpecEditor の ValueKind.label と同じ。以前のチェックアウトでも動くように書き写す）。 */
    private fun kindLabel(spec: ValueSpec): String = when (spec) {
        is FixedValue -> "決まった数"
        is CountValue -> "カードの枚数で決める"
        is AffectedCountValue -> "直前の処理で扱った枚数で決める"
        is CounterValue -> "カウンターの数で決める"
        is LevelValue -> "モンスターのレベルで決める"
    }

    /**
     * ダイアログで最初に出る「決め方」の値（無ければ null）。対象指定の「枚数を別のカードの枚数から決める」は
     * 処理・コストの数の欄より上に出る（コストのカウンターの対象は枚数を出さない）。
     */
    private fun firstSpecShown(v: Any): ValueSpec? {
        val scope = when (v) {
            is Action -> scopeOf(v)
            is MoveCost -> v.scope
            is RevealCost -> v.scope
            else -> null
        }
        val scopeSpec = scope?.takeIf { !it.selfOnly && it.triggerCard == null && it.selection != SelectionMode.ALL }?.countSpec
        return scopeSpec ?: when (v) {
            is DrawAction -> v.countSpec
            is MillAction -> v.countSpec
            is DiscardAction -> v.countSpec
            is DamageAction -> v.amountSpec
            is RecoverAction -> v.amountSpec
            is ModifyStatAction -> v.amountSpec
            is AddCounterAction -> v.amountSpec
            is RemoveCounterAction -> v.amountSpec
            is CreateTokenAction -> v.countSpec
            is PayLifeCost -> v.amountSpec
            is TributeCost -> v.countSpec
            is CounterCost -> v.amountSpec
            else -> null
        }
    }

    /**
     * 「決め方」で、いま選ばれている決め方をもう一度選ぶ（メニューを閉じるつもりで同じ項目を押す）。
     * 何も変わらないこと（r6b-01: 以前は数えるカード・係数・カウンターの種類などが既定に戻った）。
     * 決まった数は以前から値を引き継いだので、組み立てる決め方だけを見る。
     */
    private fun repick(v: Any): List<Edit> {
        val spec = firstSpecShown(v)?.takeIf { it !is FixedValue } ?: return emptyList()
        return listOf(Edit("決め方「${kindLabel(spec)}」を選び直す", { pick("決め方", kindLabel(spec)) }, v))
    }

    // ---- ダイアログを開く ---------------------------------------------------

    private fun preview(sample: Sample): String = when (val v = sample.value) {
        is Action -> EffectTextRenderer.actionToText(v, master) + "。"
        is Condition -> EffectTextRenderer.conditionToText(v, master)
        is Cost -> EffectTextRenderer.costToText(v, master)
        is UsageLimit -> EffectTextRenderer.limitToText(v, master, cardWide = sample.clauseCount > 0) + "。"
        is PlayLock -> EffectTextRenderer.playLockToText(v, master) + "。"
        else -> error("見本の種類が分からない: $v")
    }

    @androidx.compose.runtime.Composable
    private fun Host(sample: Sample, onResult: (Any) -> Unit) {
        when (val v = sample.value) {
            is Action -> ActionDialog(initial = v, master = master, tokenCards = tokens, onDismiss = {}, onConfirm = onResult)
            is Condition -> ConditionDialog(master = master, initial = v, onDismiss = {}, onConfirm = onResult)
            is Cost -> CostDialog(master = master, initial = v, onDismiss = {}, onConfirm = onResult)
            is UsageLimit -> com.cardforge.ui.LimitDialog(
                master = master, initial = v, clauseCount = sample.clauseCount, onDismiss = {}, onConfirm = onResult
            )
            is PlayLock -> com.cardforge.ui.PlayLockDialog(master = master, initial = v, onDismiss = {}, onConfirm = onResult)
        }
    }

    // ---- 見本が全ての種類を含むか ---------------------------------------------

    private fun encode(value: Any): JsonElement = when (value) {
        is Action -> json.encodeToJsonElement(com.cardforge.model.Action.serializer(), value)
        is Condition -> json.encodeToJsonElement(Condition.serializer(), value)
        is Cost -> json.encodeToJsonElement(Cost.serializer(), value)
        is UsageLimit -> json.encodeToJsonElement(UsageLimit.serializer(), value)
        is PlayLock -> json.encodeToJsonElement(PlayLock.serializer(), value)
        else -> error("見本の種類が分からない: $value")
    }

    /** 見本に入っていない sealed の子（処理・条件・コスト・数の決め方・フィルタ）。空なら全部ある。 */
    private fun missingTypes(samples: List<Sample>): List<String> {
        val seen = mutableSetOf<String>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    (e["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let(seen::add)
                    e.values.forEach(::walk)
                }
                is JsonArray -> e.forEach(::walk)
                else -> Unit
            }
        }
        samples.forEach { walk(encode(it.value)) }
        val hierarchies = listOf(
            "処理" to com.cardforge.model.Action.serializer().descriptor,
            "条件" to Condition.serializer().descriptor,
            "コスト" to Cost.serializer().descriptor,
            "数の決め方" to ValueSpec.serializer().descriptor,
            "フィルタ" to CardFilter.serializer().descriptor
        )
        val missing = mutableListOf<String>()
        val allNames = mutableListOf<String>()
        hierarchies.forEach { (label, d) ->
            val names = d.getElementDescriptor(1).elementDescriptors.map { it.serialName }
            allNames += names
            names.filterNot { it in seen }.forEach { missing += "$label:$it" }
        }
        // 違う階層で同じ名前があると、上の数え方では見分けられない。そうなったら見本の数え方を見直す。
        if (allNames.size != allNames.toSet().size) missing += "（同じ serialName が2つの階層にある: 数え方を見直すこと）"
        return missing
    }

    // ---- 本体 -----------------------------------------------------------------

    fun run() {
        val all = samples()
        val failures = mutableListOf<String>()
        var checks = 0
        missingTypes(all).let { missing ->
            if (missing.isNotEmpty()) failures += "見本に無い種類: $missing"
            out.println("editor-dialog-values: 見本 ${all.size} 個（足りない種類 ${missing.size}）")
        }
        val whoSeen = scopes.map { it.who }.toSet()
        val zoneSeen = scopes.flatMap { it.zoneList }.toSet()
        if (whoSeen != PlayerRef.entries.toSet() || zoneSeen != ZoneType.entries.toSet()) failures += "対象指定の見本に無い「誰の」「どこの」がある"

        var current by mutableStateOf<Pair<Int, Sample>?>(null)
        var opened = 0
        var result: Any? = null
        probeScene("editor-dialog-values", {
            current?.let { (k, sample) -> key(k) { Host(sample) { result = it } } }
        }) {
            fun open(sample: Sample) {
                current = null
                advance(50)
                result = null
                current = (++opened) to sample
                advance(300)
            }

            fun check(label: String, problem: String?) {
                checks++
                if (problem == null) out.println("PASS editor-dialog-values $label")
                else {
                    out.println("FAIL editor-dialog-values $label: $problem")
                    failures += "$label: $problem"
                    shot("fail-$checks")
                }
            }

            all.forEach { sample ->
                // ① と ②: 開いて、プレビューを見て、何も触らずに「決定」。
                val problem = runCatching {
                    open(sample)
                    val wanted = preview(sample)
                    val shown = if (exists(wanted)) null else "プレビューが元の文と違う: 元「$wanted」"
                    click("決定")
                    val back = result
                    when {
                        back == null -> "「決定」で何も返らなかった"
                        back != sample.value -> "何も触らずに「決定」したのに変わった: ${sample.value} → $back" + (shown?.let { "／$it" } ?: "")
                        else -> shown
                    }
                }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                check("${sample.label} / そのまま", problem)

                // ③: 見えている欄を1つ変えて「決定」。
                editsFor(sample).forEach { edit ->
                    val changed = runCatching {
                        open(sample)
                        edit.perform(this)
                        advance(200)
                        click("決定")
                        val back = result
                        when (back) {
                            null -> "「決定」で何も返らなかった"
                            edit.expected -> null
                            else -> "期待 ${edit.expected} → 実際 $back"
                        }
                    }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                    check("${sample.label} / ${edit.label}を変える", changed)
                }
            }
            current = null
            advance(100)
        }
        out.println("editor-dialog-values: ${checks - failures.size} / $checks PASS")
        if (failures.isNotEmpty()) throw AssertionError("editor-dialog-values FAILED (${failures.size}):\n" + failures.joinToString("\n"))
    }

    // ---- ダイアログを操作する道具 ---------------------------------------------
    //
    // ハーネスの Scene は画面の座標でタップするので、ダイアログの中で送らないと見えない欄に届かない。
    // ここではセマンティクスの操作（押す・文字を入れる）を直接呼ぶので、欄が送った先にあっても届く。

    /** 同じファイルのほかの場面から、ダイアログを操作する道具を使う。 */
    fun probe(name: String, content: @androidx.compose.runtime.Composable () -> Unit, script: Probe.() -> Unit) =
        probeScene(name, content, script)

    private fun probeScene(name: String, content: @androidx.compose.runtime.Composable () -> Unit, script: Probe.() -> Unit) {
        androidx.compose.ui.test.runDesktopComposeUiTest(width = (W_DP * DENSITY).toInt(), height = (H_DP * DENSITY).toInt()) {
            mainClock.autoAdvance = false
            setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(DENSITY)
                ) { com.cardforge.ui.theme.CardForgeTheme { content() } }
            }
            val probe = Probe(name, this)
            probe.advance(64)
            probe.script()
        }
    }

    class Probe(private val name: String, private val test: androidx.compose.ui.test.DesktopComposeUiTest) {
        /** 時間を進める。見本が数百あるので、1コマを 100ms と粗くする（動きは見ない。値と文言だけを見る）。 */
        fun advance(ms: Long) {
            var left = ms
            while (left > 0) {
                val step = minOf(100L, left)
                test.mainClock.advanceTimeBy(step)
                left -= step
            }
            runCatching { test.waitForIdle() }
        }

        private fun exact(text: String) = androidx.compose.ui.test.hasText(text, substring = false)

        fun exists(text: String): Boolean = test.onAllNodes(exact(text)).fetchSemanticsNodes().isNotEmpty()

        /** その文言の押せる要素を押す。[last] なら最後のもの（開いたメニューの項目は最後に並ぶ）。 */
        fun click(text: String, last: Boolean = true) {
            val nodes = test.onAllNodes(exact(text) and androidx.compose.ui.test.hasClickAction())
            val count = nodes.fetchSemanticsNodes().size
            require(count > 0) { "「$text」を押せる要素が無い" }
            nodes[if (last) count - 1 else 0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            advance(200)
        }

        /** 説明（contentDescription）がその文言の押せる要素を押す（✕ のような、文字の無いボタン）。 */
        fun clickDesc(description: String, last: Boolean = true) {
            val nodes = test.onAllNodes(
                androidx.compose.ui.test.hasContentDescription(description, substring = false) and androidx.compose.ui.test.hasClickAction()
            )
            val count = nodes.fetchSemanticsNodes().size
            require(count > 0) { "「$description」の説明を持つ押せる要素が無い" }
            nodes[if (last) count - 1 else 0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            advance(200)
        }

        /** 畳んである欄（「詳しい指定」など）を開ける。最初に見つかったもの。もう開いていれば何もしない。 */
        fun openFold(title: String) {
            val nodes = test.onAllNodes(exact(title) and androidx.compose.ui.test.hasClickAction())
            val found = nodes.fetchSemanticsNodes()
            require(found.isNotEmpty()) { "畳める欄「$title」が無い" }
            val state = found[0].config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)
            if (state == "閉じています") {
                nodes[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                advance(300)
            }
        }

        /**
         * その文言のチェックを切り替える（最初に見つかった文言のもの）。行のどこを押しても切り替わる部品
         * （LabeledCheckbox）なら、その行を押す。文言の左にチェックの箱が別にある作りなら、その箱を押す。
         */
        fun toggle(beside: String) {
            val toggleable = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState)
            val rows = test.onAllNodes(exact(beside) and toggleable)
            if (rows.fetchSemanticsNodes().isNotEmpty()) {
                rows[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                advance(200)
                return
            }
            val label = test.onAllNodes(exact(beside)).fetchSemanticsNodes().firstOrNull()
                ?: error("「$beside」が無い")
            val boxes = test.onAllNodes(toggleable)
            val found = boxes.fetchSemanticsNodes()
            // 送った先で見えていない欄は、見える範囲で切られた枠（boundsInRoot）が潰れるので、切られない位置と大きさで比べる。
            fun centerY(n: androidx.compose.ui.semantics.SemanticsNode) = n.positionInRoot.y + n.size.height / 2f
            val y = centerY(label)
            val best = found.indices
                .filter { found[it].positionInRoot.x + found[it].size.width <= label.positionInRoot.x + 2f }
                .minByOrNull { kotlin.math.abs(centerY(found[it]) - y) }
                ?: error("「$beside」の隣にチェックボックスが無い")
            require(kotlin.math.abs(centerY(found[best]) - y) < 40f * DENSITY) { "「$beside」の隣にチェックボックスが無い" }
            boxes[best].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            advance(200)
        }

        /**
         * ラベル [label] の欄で [item] を選ぶ。欄は、押すとメニューや一覧が開く「選ぶ」欄か、選択肢がそのまま並ぶチップの列
         * （選択肢が4つまでの短いもの）。チップの列は、ラベルのすぐ下に並ぶ [item] のチップを押す。
         */
        fun pick(label: String, item: String) {
            val fields = test.onAllNodes(
                exact(label) and androidx.compose.ui.test.SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.DropdownList
                )
            )
            if (fields.fetchSemanticsNodes().isNotEmpty()) {
                fields[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                advance(300)
                click(item, last = true)
                // 下から出る一覧は、選ぶと下がってから閉じる。
                advance(400)
                return
            }
            val caption = test.onAllNodes(exact(label)).fetchSemanticsNodes().firstOrNull()
                ?: error("欄「$label」が無い")
            val chips = test.onAllNodes(exact(item) and androidx.compose.ui.test.hasClickAction())
            val found = chips.fetchSemanticsNodes()
            val top = caption.positionInRoot.y
            // 同じ窓の中で、ラベルより下にある、いちばん近いもの。
            val best = found.indices
                .filter { found[it].root === caption.root && found[it].positionInRoot.y >= top - 2f }
                .minByOrNull { found[it].positionInRoot.y - top }
                ?: error("欄「$label」に「$item」が無い")
            chips[best].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            advance(300)
        }

        /** ラベル [label] の数の欄を [value] にする。 */
        fun setNumber(label: String, value: Int, last: Boolean = false) {
            val fields = test.onAllNodes(exact(label) and androidx.compose.ui.test.hasSetTextAction())
            val count = fields.fetchSemanticsNodes().size
            require(count > 0) { "数の欄「$label」が無い" }
            fields[if (last) count - 1 else 0].performTextReplacement(value.toString())
            advance(200)
        }

        /** ラベル [label] の数の欄に、文字 [text] をそのまま入れる（空・「-」・全角・貼り付けた長い数を試す）。 */
        fun setText(label: String, text: String, last: Boolean = false) {
            val fields = test.onAllNodes(exact(label) and androidx.compose.ui.test.hasSetTextAction())
            val count = fields.fetchSemanticsNodes().size
            require(count > 0) { "数の欄「$label」が無い" }
            fields[if (last) count - 1 else 0].performTextReplacement(text)
            advance(200)
        }

        fun shot(label: String) {
            runCatching {
                val bitmap = test.captureToImage().asSkiaBitmap()
                val bytes = org.jetbrains.skia.Image.makeFromBitmap(bitmap)
                    .encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
                java.io.File(outDir, "$name-$label.png").writeBytes(bytes)
                println("shot: $name-$label.png")
            }
        }
    }
}

/**
 * 数の欄と対象指定の場所の場面（b9-validation）。本物のダイアログを [DialogValueScene.Probe] で操作し、
 * 返ってきた値を確かめる。1つずつ PASS / FAIL を出し、1つでも FAIL なら最後に例外で止まる。
 */
private object ValueBoundsScenes {
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    private val master = MasterData()

    private class Run(val name: String) {
        val failures = mutableListOf<String>()
        var checks = 0
        fun check(label: String, problem: String?) {
            checks++
            if (problem == null) out.println("PASS $name $label")
            else {
                out.println("FAIL $name $label: $problem")
                failures += "$label: $problem"
            }
        }

        fun finish() {
            out.println("$name: ${checks - failures.size} / $checks PASS")
            if (failures.isNotEmpty()) throw AssertionError("$name FAILED (${failures.size}):\n" + failures.joinToString("\n"))
        }
    }

    /** [initial] の処理ダイアログを開き、[edit] をしてから「決定」して、返った処理を [verify] で確かめる。 */
    private fun actionCase(
        run: Run,
        label: String,
        initial: Action,
        edit: DialogValueScene.Probe.() -> Unit,
        verify: (Action?) -> String?
    ) {
        var result: Action? = null
        val problem = runCatching {
            DialogValueScene.probe(run.name, {
                ActionDialog(initial = initial, master = master, tokenCards = emptyList(), onDismiss = {}, onConfirm = { result = it })
            }) {
                advance(300)
                edit()
                advance(200)
                click("決定")
            }
            verify(result)
        }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
        run.check(label, problem)
    }

    /** 数の欄1つ: どのダイアログを何で開くか、欄の名前、マイナスを使う欄か、返った値から数を読む方法、打った数の収め方。 */
    private class NumberCase(
        val label: String,
        val initial: Any,
        val field: String,
        val negative: Boolean,
        val read: (Any?) -> Int?,
        val coerce: (Int) -> Int = { it },
        val last: Boolean = false
    )

    private fun numberCases(): List<NumberCase> {
        val self = CardScope(selfOnly = true)
        val counted = CountValue(CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, selection = SelectionMode.ALL), multiplier = 2)
        return listOf(
            NumberCase("ドロー", DrawAction(PlayerRef.SELF, 2), "枚数", false, { (it as? DrawAction)?.count }),
            NumberCase("ダメージ", DamageAction(PlayerRef.OPPONENT, 500), "ポイント", false, { (it as? DamageAction)?.amount }),
            NumberCase("攻撃力の変化", ModifyStatAction(self, StatKind.ATK, delta = 300), "変化量（マイナスで下げる）", true, { (it as? ModifyStatAction)?.delta }),
            NumberCase("カウンターを乗せる", AddCounterAction(self, amount = 2), "個数", false, { (it as? AddCounterAction)?.amount }, { it.coerceAtLeast(1) }),
            NumberCase("トークンの体数", CreateTokenAction("tok", count = 2), "体数", false, { (it as? CreateTokenAction)?.count }),
            NumberCase("通常召喚の回数", ExtraSummonAction(PlayerRef.SELF, 1), "増やす回数", false, { (it as? ExtraSummonAction)?.count }, { it.coerceAtLeast(1) }),
            NumberCase("カードの枚数×", DrawAction(PlayerRef.SELF, 1, countValue = counted), "1枚あたり", true,
                { ((it as? DrawAction)?.countValue as? CountValue)?.multiplier }, last = true),
            NumberCase("存在する数", CardExistsCondition(CardScope(), atLeast = 2), "必要な数", false, { (it as? CardExistsCondition)?.atLeast }, { it.coerceAtLeast(1) }),
            NumberCase("ライフの条件", LifeCondition(PlayerRef.SELF, Cmp.LE, 4000), "ライフ", false, { (it as? LifeCondition)?.value }),
            NumberCase("領域の枚数", ZoneCountCondition(PlayerRef.SELF, ZoneType.HAND, Cmp.GE, 3), "枚数", false, { (it as? ZoneCountCondition)?.value }),
            NumberCase("カウンターの条件", CounterCondition(self, value = 1), "個数", false, { (it as? CounterCondition)?.value }),
            NumberCase("デッキから墓地へ送るコスト", MillCost(1), "枚数／体数", false, { (it as? MillCost)?.count }, { it.coerceAtLeast(1) }),
            NumberCase("ライフを払う", PayLifeCost(1000), "支払うライフ", false, { (it as? PayLifeCost)?.amount }),
            NumberCase("リリースのコスト", TributeCost(1), "体数", false, { (it as? TributeCost)?.count }, { it.coerceAtLeast(1) }),
            NumberCase("カウンターのコスト", CounterCost(self, amount = 1), "取り除く個数", false, { (it as? CounterCost)?.amount }, { it.coerceAtLeast(1) }),
            NumberCase("発動回数の制限", UsageLimit(times = 1), "1ターンに発動できる回数", false, { (it as? UsageLimit)?.times }, { it.coerceAtLeast(1) })
        )
    }

    fun numberBounds() {
        val run = Run("editor-number-bounds")
        // 打つ文字と、マイナスを使わない欄・使う欄で欄が受け取る数（null = 空なので値は変わらない）。
        // 上限は MAX_TYPED_NUMBER と同じ数を書き写す（-PappRoot で以前のチェックアウトを試すときもコンパイルできるように）。
        val cap = 999_999
        val inputs = listOf(
            Triple("空", "", null as Pair<Int?, Int?>?),
            Triple("マイナス", "-5", 5 to -5),
            Triple("全角", "１２", 12 to 12),
            Triple("貼り付けた長い数", "12345678901234567890", cap to cap),
            Triple("貼り付けた長いマイナス", "-98765432109876543210", cap to -cap),
            // b10：全角・数学の記号・長音のマイナスも、マイナスを使う欄ではマイナス（以前は落ちて +500 になった）。
            Triple("全角のマイナス", "－５００", 500 to -500),
            Triple("数学のマイナス", "−500", 500 to -500),
            Triple("長音のマイナス", "ー500", 500 to -500),
            // 整数でない数を貼り付けたら、空と同じく値は変わらない（以前は「1.5」が 15、「1e9」が 19）。
            Triple("小数", "1.5", null),
            Triple("指数", "1e9", null),
            // レビュー b5 F8：符号付きの指数（以前は 109）、前に文字のあるマイナス（マイナスを使う欄では空。以前は落ちて +500）、
            // 先頭の見えない印（以前はマイナスが落ちた）、「ー」の変換候補の「―」（以前は落ちた）。
            Triple("符号付きの指数", "1E+09", null),
            Triple("前に文字のあるマイナス", "攻撃力-500", 500 to null),
            Triple("見えない印の付いたマイナス", "\u200E-500", 500 to -500),
            Triple("横棒のマイナス", "―500", 500 to -500)
        )
        numberCases().forEach { case ->
            inputs.forEach { (what, text, expected) ->
                var result: Any? = null
                val problem = runCatching {
                    DialogValueScene.probe(run.name, {
                        val done: (Any) -> Unit = { result = it }
                        when (val v = case.initial) {
                            is Action -> ActionDialog(initial = v, master = master, tokenCards = emptyList(), onDismiss = {}, onConfirm = done)
                            is Condition -> ConditionDialog(master = master, initial = v, onDismiss = {}, onConfirm = done)
                            is Cost -> CostDialog(master = master, initial = v, onDismiss = {}, onConfirm = done)
                            is UsageLimit -> com.cardforge.ui.LimitDialog(master = master, initial = v, clauseCount = 0, onDismiss = {}, onConfirm = done)
                        }
                    }) {
                        advance(300)
                        setText(case.field, text, last = case.last)
                        advance(200)
                        click("決定")
                    }
                    val got = case.read(result)
                    val typed = if (case.negative) expected?.second else expected?.first
                    if (typed == null) {
                        if (result == case.initial) null else "値は変わらないはずなのに変わった（「$text」）: ${case.initial} → $result"
                    } else {
                        val want = case.coerce(typed)
                        if (got == want) null else "期待 $want → 実際 $got（$result）"
                    }
                }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                run.check("${case.label}「${case.field}」に$what「$text」", problem)
            }
        }
        run.finish()
    }

    fun countStart() {
        val run = Run("editor-count-start")
        val self = CardScope(selfOnly = true)
        fun mult(spec: ValueSpec?) = (spec as? CountValue)?.multiplier
        // (名前, 開く値, 返った値から CountValue の係数を読む, 期待する係数)
        val cases: List<Triple<String, Any, Pair<(Any?) -> Int?, Int>>> = listOf(
            Triple("ドローの枚数", DrawAction(PlayerRef.SELF, 1), Pair({ v: Any? -> mult((v as? DrawAction)?.countValue) }, 1)),
            Triple("デッキから墓地へ送る枚数", MillAction(PlayerRef.OPPONENT, 1), Pair({ v: Any? -> mult((v as? MillAction)?.countValue) }, 1)),
            Triple("捨てさせる枚数", DiscardAction(PlayerRef.OPPONENT, 1), Pair({ v: Any? -> mult((v as? DiscardAction)?.countValue) }, 1)),
            Triple("ダメージ", DamageAction(PlayerRef.OPPONENT, 500), Pair({ v: Any? -> mult((v as? DamageAction)?.amountValue) }, 100)),
            Triple("回復", RecoverAction(PlayerRef.SELF, 500), Pair({ v: Any? -> mult((v as? RecoverAction)?.amountValue) }, 100)),
            Triple("攻撃力の変化量", ModifyStatAction(self, StatKind.ATK, delta = 300), Pair({ v: Any? -> mult((v as? ModifyStatAction)?.deltaValue) }, 100)),
            Triple("乗せるカウンターの個数", AddCounterAction(self, amount = 1), Pair({ v: Any? -> mult((v as? AddCounterAction)?.amountValue) }, 1)),
            Triple("取り除くカウンターの個数", RemoveCounterAction(self, amount = 1), Pair({ v: Any? -> mult((v as? RemoveCounterAction)?.amountValue) }, 1)),
            Triple("トークンの体数", CreateTokenAction("tok", count = 1), Pair({ v: Any? -> mult((v as? CreateTokenAction)?.countValue) }, 1)),
            Triple("素材の枚数", MaterialSummonAction(requirement = MaterialRequirement.COUNT, count = 2), Pair({ v: Any? -> mult((v as? MaterialSummonAction)?.countValue) }, 1)),
            Triple("対象の枚数（〜の数だけ）", DestroyAction(CardScope(countSpec = AffectedCountValue())), Pair({ v: Any? -> mult((v as? DestroyAction)?.scope?.countSpec) }, 1)),
            Triple("ライフを払う", PayLifeCost(1000), Pair({ v: Any? -> mult((v as? PayLifeCost)?.amountValue) }, 100)),
            Triple("リリースの体数", TributeCost(1), Pair({ v: Any? -> mult((v as? TributeCost)?.countValue) }, 1)),
            Triple("コストで取り除くカウンターの個数", CounterCost(self, amount = 1), Pair({ v: Any? -> mult((v as? CounterCost)?.amountValue) }, 1))
        )
        cases.forEach { (label, initial, expectation) ->
            val (read, want) = expectation
            var result: Any? = null
            val problem = runCatching {
                DialogValueScene.probe(run.name, {
                    val done: (Any) -> Unit = { result = it }
                    when (initial) {
                        is Action -> ActionDialog(initial = initial, master = master, tokenCards = emptyList(), onDismiss = {}, onConfirm = done)
                        is Cost -> CostDialog(master = master, initial = initial, onDismiss = {}, onConfirm = done)
                    }
                }) {
                    advance(300)
                    pick("決め方", "カードの枚数で決める")
                    advance(200)
                    click("決定")
                }
                val got = read(result)
                if (got == want) null else "1枚あたり 期待 ×$want → 実際 ×$got（$result）"
            }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
            run.check(label, problem)
        }
        run.finish()
    }

    fun valueStart() {
        val run = Run("editor-value-start")
        val self = CardScope(selfOnly = true)
        fun multiplierOf(spec: ValueSpec?): Int? = when (spec) {
            is AffectedCountValue -> spec.multiplier
            is CounterValue -> spec.multiplier
            is LevelValue -> spec.multiplier
            is CountValue -> spec.multiplier
            else -> null
        }
        // (名前, 開く値, 返った値から数の欄を読む, 欄の意味の「1枚あたり」, 開いたときの決まった数)
        data class Field(val label: String, val initial: Any, val read: (Any?) -> ValueSpec?, val start: Int, val fixed: Int)
        val fields = listOf(
            Field("ドローの枚数", DrawAction(PlayerRef.SELF, 3), { (it as? DrawAction)?.countSpec }, 1, 3),
            Field("ダメージ", DamageAction(PlayerRef.OPPONENT, 500), { (it as? DamageAction)?.amountSpec }, 100, 500),
            Field("攻撃力の変化量", ModifyStatAction(self, StatKind.ATK, delta = -300), { (it as? ModifyStatAction)?.amountSpec }, 100, -300),
            Field("ライフを払う", PayLifeCost(1000), { (it as? PayLifeCost)?.amountSpec }, 100, 1000),
            Field("乗せるカウンターの個数", AddCounterAction(self, amount = 2), { (it as? AddCounterAction)?.amountSpec }, 1, 2)
        )
        fun open(initial: Any, script: DialogValueScene.Probe.() -> Unit): Any? {
            var result: Any? = null
            DialogValueScene.probe(run.name, {
                val done: (Any) -> Unit = { result = it }
                when (initial) {
                    is Action -> ActionDialog(initial = initial, master = master, tokenCards = emptyList(), onDismiss = {}, onConfirm = done)
                    is Cost -> CostDialog(master = master, initial = initial, onDismiss = {}, onConfirm = done)
                }
            }) {
                advance(300)
                script()
                advance(200)
                click("決定")
            }
            return result
        }
        fields.forEach { field ->
            for (kind in listOf("直前の処理で扱った枚数で決める", "カウンターの数で決める", "モンスターのレベルで決める")) {
                val problem = runCatching {
                    val got = field.read(open(field.initial) { pick("決め方", kind) })
                    if (multiplierOf(got) == field.start) null else "1枚あたり 期待 ×${field.start} → 実際 $got"
                }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
                run.check("${field.label}「$kind」", problem)
            }
            val back = runCatching {
                val got = field.read(open(field.initial) {
                    pick("決め方", "カードの枚数で決める")
                    advance(200)
                    pick("決め方", "決まった数")
                })
                if (got == FixedValue(field.fixed)) null else "期待 決まった数 ${field.fixed} → 実際 $got"
            }.getOrElse { "操作に失敗: ${it::class.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}" }
            run.check("${field.label}「決まった数」へ戻す", back)
        }
        run.finish()
    }

    fun zoneOverlap() {
        val run = Run("editor-zone-overlap")
        val stored = DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE, zones = listOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD)))
        fun scopeOf(a: Action?) = (a as? DestroyAction)?.scope

        actionCase(run, "古い重なった指定をそのまま決定すると、元のまま返る", stored, {
            val text = EffectTextRenderer.actionToText(stored, master) + "。"
            require(exists(text)) { "プレビューが「$text」でない" }
            require(!text.contains("モンスターゾーン")) { "文に重なった場所が出る: $text" }
        }) { if (it == stored) null else "変わった: $it" }

        actionCase(run, "古い重なった指定で「誰の」を変えると、フィールド1つで返る", stored, { pick("誰の", PlayerRef.SELF.label) }) {
            val s = scopeOf(it)
            if (s?.zones == listOf(ZoneType.FIELD) && s.zone == ZoneType.FIELD && s.who == PlayerRef.SELF) null else "返った指定: $s"
        }

        val plain = DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE))
        actionCase(run, "モンスターゾーンにフィールドを足すと、フィールドだけになる", plain, { click(ZoneType.FIELD.label) }) {
            val s = scopeOf(it)
            if (s?.zoneList == listOf(ZoneType.FIELD) && s.zones == listOf(ZoneType.FIELD)) null else "返った指定: $s"
        }

        val field = DestroyAction(CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.FIELD))
        actionCase(run, "フィールドで魔法・罠ゾーンを選ぶと、魔法・罠ゾーンだけになる", field, { click(ZoneType.SPELL_TRAP_ZONE.label) }) {
            val s = scopeOf(it)
            if (s?.zones == listOf(ZoneType.SPELL_TRAP_ZONE)) null else "返った指定: $s"
        }

        actionCase(run, "モンスターゾーンに手札を足すのは、これまでどおり両方", plain, { click(ZoneType.HAND.label) }) {
            val s = scopeOf(it)
            if (s?.zones == listOf(ZoneType.MONSTER_ZONE, ZoneType.HAND)) null else "返った指定: $s"
        }
        run.finish()
    }
}
