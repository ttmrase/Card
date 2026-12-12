package render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.ActionDialog
import com.cardforge.ui.CardEditScreen
import com.cardforge.ui.ConditionDialog
import com.cardforge.ui.CostDialog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** カード編集の場面。書き方は Scenes.kt と README を参照。 */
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
        "editor-cost-roundtrip" to { editorCostRoundTrip() }
    )

    private val json = Json { encodeDefaults = true }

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
                tapDesc("保存")
                advance(300)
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
            type("!", intoNodeWithText = control.name)
            tapDesc("保存")
            advance(300)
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

    /** EffectSection が並べる順に、タップできる行の文言を作る。 */
    private fun rowsOf(card: CardDef, master: MasterData): List<Row> {
        val effect = card.effect ?: return emptyList()
        val rows = mutableListOf<Row>()
        effect.conditions.forEachIndexed { i, c -> rows += Row("共通の条件${i + 1}", EffectTextRenderer.conditionToText(c, master)) }
        effect.costs.forEachIndexed { i, c -> rows += Row("共通のコスト${i + 1}", EffectTextRenderer.costToText(c, master)) }
        effect.limits.forEachIndexed { i, l -> rows += Row("共通の制限${i + 1}", EffectTextRenderer.limitToText(l, master, cardWide = true)) }
        effect.playLocks.forEachIndexed { i, l -> rows += Row("共通の縛り${i + 1}", EffectTextRenderer.playLockToText(l, master)) }
        effect.clauses.forEachIndexed { c, clause ->
            val head = "効果${EffectTextRenderer.circledNumber(c)}"
            clause.conditions.forEachIndexed { i, x -> rows += Row("$head 条件${i + 1}", EffectTextRenderer.conditionToText(x, master)) }
            clause.costs.forEachIndexed { i, x -> rows += Row("$head コスト${i + 1}", EffectTextRenderer.costToText(x, master)) }
            clause.limits.forEachIndexed { i, x -> rows += Row("$head 制限${i + 1}", EffectTextRenderer.limitToText(x, master, cardWide = false)) }
            clause.playLocks.forEachIndexed { i, x -> rows += Row("$head 縛り${i + 1}", EffectTextRenderer.playLockToText(x, master)) }
            stepRows(clause.actions, clause.optionalSteps, clause.linkedSteps, master).forEachIndexed { i, t -> rows += Row("$head 処理${i + 1}", t) }
            clause.branches.forEachIndexed { b, branch: EffectBranch ->
                branch.conditions.forEachIndexed { i, x -> rows += Row("$head 場合分け${b + 1} 条件${i + 1}", EffectTextRenderer.conditionToText(x, master)) }
                stepRows(branch.actions, branch.optionalSteps, branch.linkedSteps, master).forEachIndexed { i, t ->
                    rows += Row("$head 場合分け${b + 1} 処理${i + 1}", t)
                }
            }
        }
        return rows
    }

    /** EffectSection の ActionList と同じ組み立てで、処理の行の文言を作る。 */
    private fun stepRows(actions: List<com.cardforge.model.Action>, optional: List<Int>, linked: List<Int>, master: MasterData): List<String> {
        val units = stepUnits(actions.size, optional, linked)
        return actions.mapIndexed { index, action ->
            val unit = units.firstOrNull { index in it.indices }
            val head = if (index > 0 && index in linked) "（前の処理と一体）" else ""
            val tail = if (unit != null && unit.optional && index == unit.endInclusive) EffectTextRenderer.optionalStepText("") + "。" else "。"
            head + EffectTextRenderer.actionToText(action, master) + tail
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
                        tapDesc("保存")
                        advance(300)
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
                        if (exists("キャンセル")) runCatching { tapNow("キャンセル") }
                        repo.upsertCard(original)
                        generation++
                        advance(300)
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
     * 処理と条件のダイアログはこのレーンでは直せない（ui/EffectDialogs.kt の ActionDialog / ConditionDialog。
     * requests/ui-track.md に、counterKindAtOpen を使う1行の直し方を書いた）。
     */
    private val KNOWN_ITEM_FAILURES = mapOf(
        "処理 AddCounterAction 種類なし" to "ActionDialog が種類なしのカウンターを最初の種類に変える（r-data-02 の残り）",
        "処理 RemoveCounterAction 種類なし" to "ActionDialog が種類なしのカウンターを最初の種類に変える（r-data-02 の残り）",
        "条件 CounterCondition 種類なし" to "ConditionDialog が種類なしのカウンターを最初の種類に変える（r-data-02 の残り）"
    )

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
