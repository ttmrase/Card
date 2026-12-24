package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cardforge.game.EffectNumbers
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

/**
 * 編集する場所。
 *
 * [clauseIndex] が null ならカード共通の指定、[branchIndex] が非 null なら
 * その効果の場合分けの中、[itemIndex] が非 null なら既存の項目の編集。
 */
private data class EditSlot(
    val clauseIndex: Int? = null,
    val branchIndex: Int? = null,
    val itemIndex: Int? = null
)

/**
 * 効果の欄の開け閉めの状態（どの効果の箱を畳んだか、「詳しい設定」を開いたか）。
 *
 * カード編集画面が持ち、確かめの「その欄へ」で畳んである箱を開ける（[reveal]）。
 * 何も決めていない箱は、中身から決める（効果の箱は開いている。共通の指定と「詳しい設定」は、中に何か書いてあれば開いている）。
 */
@Stable
internal class EffectEditorState {
    /** 効果を足した・消した・並べ替えたたびに増える（番号がずれるので、番号で覚えた開け閉めを捨てる）。 */
    var generation by mutableIntStateOf(0)
        private set

    var commonOpen by mutableStateOf<Boolean?>(null)
    var commonDetailOpen by mutableStateOf<Boolean?>(null)
    private val clauseOpen = mutableStateMapOf<Int, Boolean>()
    private val clauseDetailOpen = mutableStateMapOf<Int, Boolean>()

    fun clauseOpen(index: Int): Boolean? = clauseOpen[index]
    fun setClauseOpen(index: Int, open: Boolean) {
        clauseOpen[index] = open
    }

    fun clauseDetailOpen(index: Int): Boolean? = clauseDetailOpen[index]
    fun setClauseDetailOpen(index: Int, open: Boolean) {
        clauseDetailOpen[index] = open
    }

    fun structureChanged() {
        clauseOpen.clear()
        clauseDetailOpen.clear()
        generation++
    }

    /** [plan] の場所が見えるように、畳んである箱を開ける。 */
    fun reveal(plan: JumpPlan) {
        if (plan.openCommon) commonOpen = true
        if (plan.openCommonDetail) commonDetailOpen = true
        plan.openClause?.let { clause ->
            clauseOpen[clause] = true
            if (plan.openClauseDetail) clauseDetailOpen[clause] = true
        }
    }
}

/**
 * 効果テキストのエディタ。
 *
 * 上から、①②… の効果の箱、効果を足すボタン、全ての効果に共通する指定の箱。
 * 効果の箱は、カードに出る順に 【条件】【コスト】【制限】【効果】 の欄が並び、あまり使わない指定は
 * 「詳しい設定」に畳んである。追加済みの項目は、行を押すと編集できる。
 *
 * - [issues] は確かめで見つかったこと。指している行・欄のすぐ下に出す。
 * - [clauseLines] は、各効果がカードにどう書かれるか（[clauseLines] 関数の結果）。箱の上に出す。
 * - [onChange] の2つ目は、消す操作のときの「元に戻す」の知らせの文（消す操作でなければ null）。
 */
@Composable
internal fun EffectEditorSection(
    kind: CardKind,
    effect: EffectText,
    master: MasterData,
    /** 「トークンを特殊召喚する」で選べるトークンのカード。 */
    tokenCards: List<CardDef> = emptyList(),
    issues: EditorIssues = EditorIssues.None,
    state: EffectEditorState = remember { EffectEditorState() },
    clauseLines: Map<Int, String> = emptyMap(),
    onChange: (EffectText, undoMessage: String?) -> Unit
) {
    var conditionSlot by remember { mutableStateOf<EditSlot?>(null) }
    var costSlot by remember { mutableStateOf<EditSlot?>(null) }
    var limitSlot by remember { mutableStateOf<EditSlot?>(null) }
    var actionSlot by remember { mutableStateOf<EditSlot?>(null) }
    var lockSlot by remember { mutableStateOf<EditSlot?>(null) }

    /** 効果の数や順番が変わる書き換え。番号で覚えた開け閉めを捨てる。 */
    fun restructure(next: EffectText, undoMessage: String? = null) {
        state.structureChanged()
        onChange(next, undoMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {

        // ---- 各効果 -----------------------------------------------------
        effect.clauses.forEachIndexed { clauseIndex, clause ->
            key(clauseIndex, state.generation) {
                val number = EffectNumbers.circled(clauseIndex)
                ClauseEditor(
                    index = clauseIndex,
                    count = effect.clauses.size,
                    clause = clause,
                    kind = kind,
                    master = master,
                    issues = issues,
                    state = state,
                    line = clauseLines[clauseIndex],
                    onChange = { updated, undo ->
                        onChange(effect.copy(clauses = effect.clauses.replacedAt(clauseIndex, updated)), undo)
                    },
                    onDelete = { restructure(effect.removeClause(clauseIndex), "効果${number}を削除しました。") },
                    onMove = { to -> restructure(effect.moveClause(clauseIndex, to)) },
                    onDuplicate = { restructure(effect.duplicateClause(clauseIndex)) },
                    // あとから前に効果を差し込めるようにする。
                    onInsertBefore = { restructure(effect.insertClause(clauseIndex)) },
                    slot = { branchIndex, itemIndex -> EditSlot(clauseIndex, branchIndex, itemIndex) },
                    onConditionSlot = { conditionSlot = it },
                    onCostSlot = { costSlot = it },
                    onLimitSlot = { limitSlot = it },
                    onActionSlot = { actionSlot = it },
                    onLockSlot = { lockSlot = it }
                )
            }
        }

        if (effect.clauses.isEmpty()) {
            HelpLine("まだ効果がありません。下のボタンで、効果①を作ります。")
        }

        OutlineButton(
            "効果 ${EffectNumbers.circled(effect.clauses.size)} を追加",
            Modifier.fillMaxWidth(),
            icon = Icons.Rounded.Add
        ) { restructure(effect.copy(clauses = effect.clauses + EffectClause())) }

        // ---- 効果番号より前の共通指定 -----------------------------------
        CommonEditor(
            kind = kind,
            effect = effect,
            master = master,
            issues = issues,
            state = state,
            onChange = onChange,
            onConditionSlot = { conditionSlot = it },
            onCostSlot = { costSlot = it },
            onLimitSlot = { limitSlot = it },
            onLockSlot = { lockSlot = it }
        )
    }

    // ---- ダイアログ -------------------------------------------------------

    conditionSlot?.let { slot ->
        ConditionDialog(
            master = master,
            initial = slot.itemIndex?.let { effect.conditionsAt(slot).getOrNull(it) },
            breadcrumb = breadcrumbOf(slot, "【条件】"),
            onDismiss = { conditionSlot = null },
            onConfirm = { condition ->
                val before = slot.itemIndex?.let { effect.conditionsAt(slot).getOrNull(it) }
                // 何も変えずに「決定」したときは、書き方の違いだけでカードを書き換えない。
                if (before == null || !before.sameMeaningAs(condition)) {
                    onChange(effect.withConditions(slot) { it.upsert(slot.itemIndex, condition) }, null)
                }
                conditionSlot = null
            }
        )
    }

    costSlot?.let { slot ->
        CostDialog(
            master = master,
            initial = slot.itemIndex?.let { effect.costsAt(slot).getOrNull(it) },
            breadcrumb = breadcrumbOf(slot, "【コスト】"),
            onDismiss = { costSlot = null },
            onConfirm = { cost ->
                val before = slot.itemIndex?.let { effect.costsAt(slot).getOrNull(it) }
                if (before == null || !before.sameMeaningAs(cost)) {
                    onChange(effect.withCosts(slot) { it.upsert(slot.itemIndex, cost) }, null)
                }
                costSlot = null
            }
        )
    }

    limitSlot?.let { slot ->
        LimitDialog(
            master = master,
            initial = slot.itemIndex?.let { effect.limitsAt(slot).getOrNull(it) },
            // 効果番号より前の制限だけ、掛ける効果を選べるようにする。
            clauseCount = if (slot.clauseIndex == null) effect.clauses.size else 0,
            onDismiss = { limitSlot = null },
            onConfirm = { limit ->
                val before = slot.itemIndex?.let { effect.limitsAt(slot).getOrNull(it) }
                if (before != limit) onChange(effect.withLimits(slot) { it.upsert(slot.itemIndex, limit) }, null)
                limitSlot = null
            }
        )
    }

    lockSlot?.let { slot ->
        PlayLockDialog(
            master = master,
            initial = slot.itemIndex?.let { effect.locksAt(slot).getOrNull(it) },
            onDismiss = { lockSlot = null },
            onConfirm = { lock ->
                val before = slot.itemIndex?.let { effect.locksAt(slot).getOrNull(it) }
                if (before != lock) onChange(effect.withLocks(slot) { it.upsert(slot.itemIndex, lock) }, null)
                lockSlot = null
            }
        )
    }

    actionSlot?.let { slot ->
        ActionDialog(
            initial = slot.itemIndex?.let { effect.actionsAt(slot).getOrNull(it) },
            master = master,
            tokenCards = tokenCards,
            breadcrumb = breadcrumbOf(slot, "【効果】"),
            onDismiss = { actionSlot = null },
            onConfirm = { action ->
                val before = slot.itemIndex?.let { effect.actionsAt(slot).getOrNull(it) }
                if (before == null || !before.sameMeaningAs(action)) {
                    onChange(effect.withActions(slot) { it.upsert(slot.itemIndex, action) }, null)
                }
                actionSlot = null
            }
        )
    }
}

/** 編集ダイアログの題の上に出す、いまどこを編集しているか（「効果① › 場合分けの2つ目 › 【効果】」）。 */
private fun breadcrumbOf(slot: EditSlot, part: String): String = listOfNotNull(
    if (slot.clauseIndex == null) "共通の指定" else "効果" + EffectNumbers.circled(slot.clauseIndex),
    slot.branchIndex?.let { "場合分けの${it + 1}つ目" },
    part
).joinToString(" › ")

/**
 * 各効果が、カードのテキストにどう書かれるか。効果の番号（0 始まり）→ その効果の行（場合分けの行も含む）。
 * 処理の無い効果は、テキストに出ないので入らない。手直しした文ではなく、いまの効果データから組み立てた文を見る。
 */
internal fun clauseLines(card: CardDef, master: MasterData): Map<Int, String> {
    val effect = card.effect ?: return emptyMap()
    val heads = effect.clauses.indices.associateBy { EffectTextRenderer.circledNumber(it) + "：" }
    val lines = HashMap<Int, StringBuilder>()
    var current: Int? = null
    EffectTextRenderer.renderGenerated(card, master).lines().forEach { line ->
        val head = heads.entries.firstOrNull { line.startsWith(it.key) }
        if (head != null) {
            current = head.value
            lines[head.value] = StringBuilder(line)
        } else {
            // 番号の付かない行は、直前の効果の続き（場合分け）。効果より前の行（共通の指定）は入れない。
            current?.let { lines[it]?.append('\n')?.append(line) }
        }
    }
    return lines.mapValues { it.value.toString() }
}

// ---------------------------------------------------------------------------
// 編集ダイアログの初期値
// ---------------------------------------------------------------------------

/**
 * カウンターを扱う項目（カウンターのコスト・条件・置く／取り除く処理）の編集ダイアログを開いたときの、カウンターの種類。
 *
 * 開いた項目がカウンターの項目なら、その種類をそのまま使う。null（種類を決めていない、ただの「カウンター」）も
 * null のまま。新しく作るとき・ほかの種類の項目を開いたときだけ、最初のカウンターの種類を選んでおく。
 *
 * 以前のコストのダイアログは null を最初の種類に置き換えていたので、何も触らずに「決定」しただけで
 * 「カウンターを2つ取り除く」が「魔力カウンターを2つ取り除く」に変わり、同じカードの効果で置く
 * ただのカウンターでは払えないコストになっていた（r-data-02）。null はエンジンでは「カウンター」として数える。
 * 例: `var counterId by remember { mutableStateOf(counterKindAtOpen(initial, master)) }`
 */
internal fun counterKindAtOpen(initial: Any?, master: MasterData): String? = when (initial) {
    is CounterCost -> initial.counterId
    is CounterCondition -> initial.counterId
    is AddCounterAction -> initial.counterId
    is RemoveCounterAction -> initial.counterId
    else -> master.counters.firstOrNull()?.id
}

// ---------------------------------------------------------------------------
// リストの読み書き
// ---------------------------------------------------------------------------

private fun <T> List<T>.removedAt(index: Int): List<T> =
    toMutableList().also { it.removeAt(index) }

// 効果の差し込み・削除・並べ替え・複製と、処理の削除・並べ替え・複製は model/EffectEdits.kt の関数を使う
// （【制限】の効果番号や「任意」「一体」の番号の付け替えを、テストのある1か所にまとめるため）。

/** 任意にする処理の番号を入れ替える。 */
private fun List<Int>.toggled(index: Int): List<Int> =
    if (index in this) this - index else this + index

private fun <T> List<T>.replacedAt(index: Int, value: T): List<T> =
    toMutableList().also { it[index] = value }

/** [index] が null なら末尾に追加、そうでなければ差し替える。 */
private fun <T> List<T>.upsert(index: Int?, value: T): List<T> =
    if (index == null) this + value else replacedAt(index, value)

private fun EffectText.conditionsAt(slot: EditSlot): List<Condition> = when {
    slot.clauseIndex == null -> conditions
    slot.branchIndex == null -> clauses[slot.clauseIndex].conditions
    else -> clauses[slot.clauseIndex].branches[slot.branchIndex].conditions
}

private fun EffectText.costsAt(slot: EditSlot): List<Cost> =
    if (slot.clauseIndex == null) costs else clauses[slot.clauseIndex].costs

private fun EffectText.limitsAt(slot: EditSlot): List<UsageLimit> =
    if (slot.clauseIndex == null) limits else clauses[slot.clauseIndex].limits

private fun EffectText.locksAt(slot: EditSlot): List<PlayLock> =
    if (slot.clauseIndex == null) playLocks else clauses[slot.clauseIndex].playLocks

private fun EffectText.actionsAt(slot: EditSlot): List<Action> = when {
    slot.clauseIndex == null -> emptyList()
    slot.branchIndex == null -> clauses[slot.clauseIndex].actions
    else -> clauses[slot.clauseIndex].branches[slot.branchIndex].actions
}

private fun EffectText.withConditions(
    slot: EditSlot,
    block: (List<Condition>) -> List<Condition>
): EffectText = when {
    slot.clauseIndex == null -> copy(conditions = block(conditions))
    slot.branchIndex == null -> updateClause(slot.clauseIndex) {
        it.copy(conditions = block(it.conditions))
    }

    else -> updateClause(slot.clauseIndex) { clause ->
        clause.copy(
            branches = clause.branches.replacedAt(slot.branchIndex) { branch ->
                branch.copy(conditions = block(branch.conditions))
            }
        )
    }
}

private fun EffectText.withCosts(slot: EditSlot, block: (List<Cost>) -> List<Cost>): EffectText =
    if (slot.clauseIndex == null) copy(costs = block(costs))
    else updateClause(slot.clauseIndex) { it.copy(costs = block(it.costs)) }

private fun EffectText.withLimits(
    slot: EditSlot,
    block: (List<UsageLimit>) -> List<UsageLimit>
): EffectText =
    if (slot.clauseIndex == null) copy(limits = block(limits))
    else updateClause(slot.clauseIndex) { it.copy(limits = block(it.limits)) }

private fun EffectText.withLocks(
    slot: EditSlot,
    block: (List<PlayLock>) -> List<PlayLock>
): EffectText =
    if (slot.clauseIndex == null) copy(playLocks = block(playLocks))
    else updateClause(slot.clauseIndex) { it.copy(playLocks = block(it.playLocks)) }

private fun EffectText.withActions(
    slot: EditSlot,
    block: (List<Action>) -> List<Action>
): EffectText {
    val clauseIndex = slot.clauseIndex ?: return this
    return if (slot.branchIndex == null) {
        updateClause(clauseIndex) { it.copy(actions = block(it.actions)) }
    } else {
        updateClause(clauseIndex) { clause ->
            clause.copy(
                branches = clause.branches.replacedAt(slot.branchIndex) { branch ->
                    branch.copy(actions = block(branch.actions))
                }
            )
        }
    }
}

private fun EffectText.updateClause(index: Int, block: (EffectClause) -> EffectClause): EffectText =
    copy(clauses = clauses.replacedAt(index, block(clauses[index])))

private fun <T> List<T>.replacedAt(index: Int, block: (T) -> T): List<T> =
    replacedAt(index, block(this[index]))

// ---------------------------------------------------------------------------
// 効果1つ分のエディタ
// ---------------------------------------------------------------------------

/** 発動タイプの短い名前（チップに出す）。「任意（発動するか選べる）」→「任意」。 */
private fun ActivationMode.shortLabel(): String = label.substringBefore("（")

/** 発動タイプの説明（選んだものだけ、チップの下に出す）。「任意（発動するか選べる）」→「発動するか選べる」。 */
private fun ActivationMode.explanation(): String = label.substringAfter("（", "").removeSuffix("）")

/** この効果に、「詳しい設定」に畳んである指定が何か書いてあるか。 */
private fun EffectClause.hasDetail(): Boolean =
    locations.isNotEmpty() || quick || playLocks.isNotEmpty() || noResponseFrom != null ||
        afterActivation != null || branches.isNotEmpty()

/** 畳んだ「詳しい設定」に添える、いまの中身。 */
private fun EffectClause.detailSummary(): String {
    val set = listOfNotNull(
        "場所".takeIf { locations.isNotEmpty() },
        "誘発即時".takeIf { quick },
        "縛り${playLocks.size}".takeIf { playLocks.isNotEmpty() },
        "割り込めない側".takeIf { noResponseFrom != null },
        "発動後".takeIf { afterActivation != null },
        "場合分け${branches.size}".takeIf { branches.isNotEmpty() }
    )
    return if (set.isNotEmpty()) set.joinToString("・") else "場所・誘発即時・縛り・発動後・場合分け"
}

@Composable
private fun ClauseEditor(
    index: Int,
    count: Int,
    clause: EffectClause,
    kind: CardKind,
    master: MasterData,
    issues: EditorIssues,
    state: EffectEditorState,
    line: String?,
    onChange: (EffectClause, undoMessage: String?) -> Unit,
    onDelete: () -> Unit,
    onMove: (to: Int) -> Unit,
    onDuplicate: () -> Unit,
    onInsertBefore: () -> Unit,
    slot: (branchIndex: Int?, itemIndex: Int?) -> EditSlot,
    onConditionSlot: (EditSlot) -> Unit,
    onCostSlot: (EditSlot) -> Unit,
    onLimitSlot: (EditSlot) -> Unit,
    onActionSlot: (EditSlot) -> Unit,
    onLockSlot: (EditSlot) -> Unit
) {
    val number = EffectNumbers.circled(index)
    val open = state.clauseOpen(index) ?: true
    val all = issues.inClause(index)
    fun at(part: EffectPart?, item: Int? = null, branch: Int? = null) =
        issues.at(IssueTarget.Clause(index, part, item, branch))

    fun anchorOf(part: EffectPart?, item: Int? = null, branch: Int? = null) =
        anchorKeys(IssueTarget.Clause(index, part, item, branch)).first()

    SectionCard(
        title = "効果 $number",
        modifier = Modifier.editorAnchor(anchorOf(null), ring = 0.dp),
        // 畳んだ箱は、カードに出る文を2行まで見せる。
        subtitle = if (open) null else line ?: "（まだ【効果】がありません）",
        trailing = {
            // 畳んであっても、中に確かめの問題があると分かるように。
            if (!open) EditorIssues.worst(all)?.let { IssueMark(it, all.size) }
            RowMenu(
                listOf(
                    MenuAction("上へ移動", Icons.Rounded.ArrowUpward, enabled = index > 0) { onMove(index - 1) },
                    MenuAction("下へ移動", Icons.Rounded.ArrowDownward, enabled = index < count - 1) { onMove(index + 1) },
                    MenuAction("複製する", Icons.Rounded.ContentCopy) { onDuplicate() },
                    MenuAction("この上に効果を追加", Icons.Rounded.Add) { onInsertBefore() },
                    MenuAction("削除する", Icons.Rounded.Delete, danger = true) { onDelete() }
                ),
                description = "効果${number}の操作"
            )
        },
        collapsible = true,
        expanded = open,
        onExpandedChange = { state.setClauseOpen(index, it) }
    ) {
        // ---- カードに出る文 ----
        if (line != null) {
            EffectTextView(
                line,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = EFFECT_LINE_MAX_LINES,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(Surface2)
                    .padding(Space.md)
            )
        }
        // 効果そのものの問題（処理が無い、など）。置き場所の無い問題（もう無い行を指すものなど）も、ここに出す。
        IssueNotes(at(null) + all.filterNot { clause.hasPlaceFor(it.target as IssueTarget.Clause) })

        // ---- 発動タイプ ----
        Column(
            Modifier.editorAnchor(anchorOf(EffectPart.MODE)),
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            ChoiceChipRow(
                items = ActivationMode.all,
                selected = clause.mode,
                itemLabel = { it.shortLabel() },
                label = "発動タイプ"
            ) { onChange(clause.copy(mode = it), null) }
            HelpLine(clause.mode.explanation() + modeHint(clause.mode))
            IssueNotes(at(EffectPart.MODE))
        }

        // ---- 【条件】 ----
        Slot(
            tag = "【条件】",
            addLabel = "条件を追加",
            anchor = anchorOf(EffectPart.CONDITION),
            notes = at(EffectPart.CONDITION),
            empty = clause.conditions.isEmpty(),
            onAdd = { onConditionSlot(slot(null, null)) }
        ) {
            clause.conditions.forEachIndexed { i, condition ->
                ItemRow(
                    text = EffectTextRenderer.conditionToText(condition, master),
                    anchor = anchorOf(EffectPart.CONDITION, i),
                    notes = at(EffectPart.CONDITION, i),
                    onEdit = { onConditionSlot(slot(null, i)) },
                    onRemove = {
                        onChange(clause.copy(conditions = clause.conditions.removedAt(i)), "効果${number}の【条件】を1つ削除しました。")
                    }
                )
            }
        }

        // ---- 【コスト】 ----
        Slot(
            tag = "【コスト】",
            addLabel = "コストを追加",
            anchor = anchorOf(EffectPart.COST),
            notes = at(EffectPart.COST),
            empty = clause.costs.isEmpty(),
            onAdd = { onCostSlot(slot(null, null)) }
        ) {
            clause.costs.forEachIndexed { i, cost ->
                ItemRow(
                    text = EffectTextRenderer.costToText(cost, master),
                    caption = costKindCaption(cost),
                    anchor = anchorOf(EffectPart.COST, i),
                    notes = at(EffectPart.COST, i),
                    onEdit = { onCostSlot(slot(null, i)) },
                    onRemove = {
                        onChange(clause.copy(costs = clause.costs.removedAt(i)), "効果${number}の【コスト】を1つ削除しました。")
                    }
                )
            }
        }

        // ---- 【制限】発動回数 ----
        Slot(
            tag = "【制限】",
            addLabel = "回数制限を追加",
            anchor = anchorOf(EffectPart.LIMIT),
            notes = at(EffectPart.LIMIT),
            empty = clause.limits.isEmpty(),
            onAdd = { onLimitSlot(slot(null, null)) }
        ) {
            clause.limits.forEachIndexed { i, limit ->
                ItemRow(
                    text = EffectTextRenderer.limitToText(limit, master, cardWide = false),
                    anchor = anchorOf(EffectPart.LIMIT, i),
                    notes = at(EffectPart.LIMIT, i),
                    onEdit = { onLimitSlot(slot(null, i)) },
                    onRemove = {
                        onChange(clause.copy(limits = clause.limits.removedAt(i)), "効果${number}の回数制限を1つ削除しました。")
                    }
                )
            }
        }

        // ---- 【効果】 ----
        StepSlot(
            tag = "【効果】",
            anchor = anchorOf(EffectPart.STEP),
            notes = at(EffectPart.STEP),
            actions = clause.actions,
            optionalSteps = clause.optionalSteps,
            linkedSteps = clause.linkedSteps,
            master = master,
            rowAnchor = { anchorOf(EffectPart.STEP, it) },
            rowNotes = { at(EffectPart.STEP, it) },
            onAdd = { onActionSlot(slot(null, null)) },
            onEdit = { onActionSlot(slot(null, it)) },
            onRemove = { onChange(clause.removeStep(it), "効果${number}の処理を1つ削除しました。") },
            onMove = { from, to -> onChange(clause.moveStep(from, to), null) },
            onDuplicate = { onChange(clause.duplicateStep(it), null) },
            onToggleOptional = { onChange(clause.copy(optionalSteps = clause.optionalSteps.toggled(it)), null) },
            onToggleLinked = { onChange(clause.copy(linkedSteps = clause.linkedSteps.toggled(it)), null) }
        )

        // ---- 詳しい設定 ----
        val hadDetail = remember { clause.hasDetail() }
        val detailOpen = state.clauseDetailOpen(index) ?: hadDetail
        val detailIssues = issues.inClauseDetail(index)
        Fold(
            title = "詳しい設定",
            open = detailOpen,
            onToggle = { state.setClauseDetailOpen(index, !detailOpen) },
            summary = clause.detailSummary(),
            mark = if (detailOpen) null else EditorIssues.worst(detailIssues)
        ) {
            LocationPicker(
                selected = clause.locations,
                label = "この効果だけの【場所】",
                emptyHint = "選ばなければ、共通の指定（無ければ「フィールド」）に従います。",
                modifier = Modifier.editorAnchor(anchorOf(EffectPart.LOCATION)),
                notes = at(EffectPart.LOCATION),
                onChange = { onChange(clause.copy(locations = it), null) }
            )

            Column(Modifier.editorAnchor(anchorOf(EffectPart.QUICK)), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                LabeledCheckbox(
                    "誘発即時にする",
                    clause.quick,
                    supporting = "相手のターンや、相手の行動への割り込みでも発動できます。" +
                        "罠カードと、【条件】に「〜した場合」を書いた効果は、チェックが無くても割り込めます。"
                ) { onChange(clause.copy(quick = it), null) }
                IssueNotes(at(EffectPart.QUICK))
            }

            Slot(
                tag = "【制限】発動するターンの縛り",
                addLabel = "縛りを追加",
                anchor = anchorOf(EffectPart.PLAY_LOCK),
                notes = at(EffectPart.PLAY_LOCK),
                empty = clause.playLocks.isEmpty(),
                small = true,
                onAdd = { onLockSlot(slot(null, null)) }
            ) {
                clause.playLocks.forEachIndexed { i, lock ->
                    ItemRow(
                        text = EffectTextRenderer.playLockToText(lock, master),
                        anchor = anchorOf(EffectPart.PLAY_LOCK, i),
                        notes = at(EffectPart.PLAY_LOCK, i),
                        onEdit = { onLockSlot(slot(null, i)) },
                        onRemove = {
                            onChange(clause.copy(playLocks = clause.playLocks.removedAt(i)), "効果${number}の縛りを1つ削除しました。")
                        }
                    )
                }
            }

            NoResponsePicker(
                selected = clause.noResponseFrom,
                label = "【制限】この発動に割り込めない側",
                modifier = Modifier.editorAnchor(anchorOf(EffectPart.NO_RESPONSE)),
                notes = at(EffectPart.NO_RESPONSE)
            ) { onChange(clause.copy(noResponseFrom = it), null) }

            Column(
                Modifier.editorAnchor(anchorOf(EffectPart.AFTER_ACTIVATION)),
                verticalArrangement = Arrangement.spacedBy(Space.xs)
            ) {
                // 先頭の「共通の指定に従う」は、この効果だけの指定を外す。
                val choices: List<AfterActivation?> = listOf<AfterActivation?>(null) + AfterActivation.all
                Dropdown(
                    label = "この効果だけの【発動後】",
                    items = choices,
                    selected = clause.afterActivation,
                    itemLabel = { it?.label ?: FOLLOW_COMMON_LABEL },
                    placeholder = FOLLOW_COMMON_LABEL
                ) { onChange(clause.copy(afterActivation = it), null) }
                IssueNotes(at(EffectPart.AFTER_ACTIVATION))
            }

            // ---- 場合分け ----
            BranchEditor(
                index = index,
                clause = clause,
                master = master,
                issues = issues,
                onChange = onChange,
                slot = slot,
                onConditionSlot = onConditionSlot,
                onActionSlot = onActionSlot
            )
        }
    }
}

private const val FOLLOW_COMMON_LABEL = "共通の指定に従う"

/** 発動タイプの説明に添える、ひとこと。 */
private fun modeHint(mode: ActivationMode): String = when (mode) {
    ActivationMode.OPTIONAL, ActivationMode.MANDATORY ->
        "。【条件】に「〜した場合」を入れると、その出来事で発動する効果になります。"

    ActivationMode.ON_ACTIVATION, ActivationMode.CONTINUOUS -> "。"
}

/** 場合分け（●）の欄。「詳しい設定」の中に出す。 */
@Composable
private fun BranchEditor(
    index: Int,
    clause: EffectClause,
    master: MasterData,
    issues: EditorIssues,
    onChange: (EffectClause, undoMessage: String?) -> Unit,
    slot: (branchIndex: Int?, itemIndex: Int?) -> EditSlot,
    onConditionSlot: (EditSlot) -> Unit,
    onActionSlot: (EditSlot) -> Unit
) {
    val number = EffectNumbers.circled(index)
    fun at(part: EffectPart?, item: Int? = null, branch: Int? = null) =
        issues.at(IssueTarget.Clause(index, part, item, branch))

    fun anchorOf(part: EffectPart?, item: Int? = null, branch: Int? = null) =
        anchorKeys(IssueTarget.Clause(index, part, item, branch)).first()

    fun updateBranch(branchIndex: Int, undo: String? = null, block: (EffectBranch) -> EffectBranch) =
        onChange(clause.copy(branches = clause.branches.replacedAt(branchIndex, block)), undo)

    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Text(
            "場合分け（●）",
            style = MaterialTheme.typography.labelLarge,
            color = GoldBright,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        HelpLine("条件ごとに違う処理をしたいときに使います。「送られた場所によって」のような効果が作れます。")

        if (clause.branches.isNotEmpty()) {
            ChoiceField("当てはまるものの扱い", BranchMode.all, clause.branchMode, { it.label }) {
                onChange(clause.copy(branchMode = it), null)
            }
        }

        clause.branches.forEachIndexed { branchIndex, branch ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .editorAnchor(anchorOf(EffectPart.BRANCH, branchIndex), ring = 0.dp, corner = ROW_CORNER)
                    .clip(MaterialTheme.shapes.small)
                    .background(Ink)
                    .padding(start = Space.md, end = Space.xs, bottom = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "● ${branchIndex + 1}つ目",
                        style = MaterialTheme.typography.labelLarge,
                        color = GoldBright,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        onChange(
                            clause.copy(branches = clause.branches.removedAt(branchIndex)),
                            "効果${number}の場合分けを1つ削除しました。"
                        )
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = "この場合分けを削除", tint = OnSurfaceVariant)
                    }
                }
                Column(Modifier.padding(end = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    IssueNotes(at(EffectPart.BRANCH, branchIndex))

                    Slot(
                        tag = "この場合の【条件】",
                        addLabel = "条件を追加",
                        anchor = null,
                        notes = emptyList(),
                        empty = branch.conditions.isEmpty(),
                        small = true,
                        onAdd = { onConditionSlot(slot(branchIndex, null)) }
                    ) {
                        branch.conditions.forEachIndexed { i, condition ->
                            ItemRow(
                                text = EffectTextRenderer.conditionToText(condition, master),
                                anchor = anchorOf(EffectPart.CONDITION, i, branchIndex),
                                notes = at(EffectPart.CONDITION, i, branchIndex),
                                onEdit = { onConditionSlot(slot(branchIndex, i)) },
                                onRemove = {
                                    updateBranch(branchIndex, "場合分けの【条件】を1つ削除しました。") {
                                        it.copy(conditions = it.conditions.removedAt(i))
                                    }
                                }
                            )
                        }
                    }

                    StepSlot(
                        tag = "この場合の【効果】",
                        anchor = null,
                        notes = emptyList(),
                        small = true,
                        actions = branch.actions,
                        optionalSteps = branch.optionalSteps,
                        linkedSteps = branch.linkedSteps,
                        master = master,
                        rowAnchor = { anchorOf(EffectPart.STEP, it, branchIndex) },
                        rowNotes = { at(EffectPart.STEP, it, branchIndex) },
                        onAdd = { onActionSlot(slot(branchIndex, null)) },
                        onEdit = { onActionSlot(slot(branchIndex, it)) },
                        onRemove = { i -> updateBranch(branchIndex, "場合分けの処理を1つ削除しました。") { it.removeStep(i) } },
                        onMove = { from, to -> updateBranch(branchIndex) { it.moveStep(from, to) } },
                        onDuplicate = { i -> updateBranch(branchIndex) { it.duplicateStep(i) } },
                        onToggleOptional = { i ->
                            updateBranch(branchIndex) { it.copy(optionalSteps = it.optionalSteps.toggled(i)) }
                        },
                        onToggleLinked = { i ->
                            updateBranch(branchIndex) { it.copy(linkedSteps = it.linkedSteps.toggled(i)) }
                        }
                    )
                }
            }
        }

        ActionChip("場合分けを追加") {
            onChange(clause.copy(branches = clause.branches + EffectBranch()), null)
        }
    }
}

// ---------------------------------------------------------------------------
// 全ての効果に共通する指定
// ---------------------------------------------------------------------------

/** 共通の指定に、何か書いてあるか。 */
private fun EffectText.hasCommon(): Boolean =
    locations.isNotEmpty() || conditions.isNotEmpty() || costs.isNotEmpty() || limits.isNotEmpty() ||
        playLocks.isNotEmpty() || noResponseFrom != null || afterActivation != null

/** 共通の指定の「詳しい設定」に、何か書いてあるか。 */
private fun EffectText.hasCommonDetail(): Boolean =
    playLocks.isNotEmpty() || noResponseFrom != null || afterActivation != null

/** 畳んだ共通の指定に添える、いまの中身。 */
private fun EffectText.commonSummary(): String {
    val set = listOfNotNull(
        "【場所】".takeIf { locations.isNotEmpty() },
        "【条件】${conditions.size}".takeIf { conditions.isNotEmpty() },
        "【コスト】${costs.size}".takeIf { costs.isNotEmpty() },
        "【制限】${limits.size + playLocks.size + if (noResponseFrom != null) 1 else 0}".takeIf {
            limits.isNotEmpty() || playLocks.isNotEmpty() || noResponseFrom != null
        },
        "【発動後】".takeIf { afterActivation != null }
    )
    return if (set.isEmpty()) "指定なし" else set.joinToString(" ") + " を指定"
}

@Composable
private fun CommonEditor(
    kind: CardKind,
    effect: EffectText,
    master: MasterData,
    issues: EditorIssues,
    state: EffectEditorState,
    onChange: (EffectText, undoMessage: String?) -> Unit,
    onConditionSlot: (EditSlot) -> Unit,
    onCostSlot: (EditSlot) -> Unit,
    onLimitSlot: (EditSlot) -> Unit,
    onLockSlot: (EditSlot) -> Unit
) {
    val hadCommon = remember { effect.hasCommon() }
    val open = state.commonOpen ?: hadCommon
    val all = issues.inCommon()
    fun at(part: EffectPart, item: Int? = null) = issues.at(IssueTarget.Common(part, item))
    fun anchorOf(part: EffectPart, item: Int? = null) = anchorKeys(IssueTarget.Common(part, item)).first()

    SectionCard(
        title = "全ての効果に共通する指定",
        modifier = Modifier.editorAnchor("common", ring = 0.dp),
        subtitle = if (open) null else effect.commonSummary(),
        trailing = { if (!open) EditorIssues.worst(all)?.let { IssueMark(it, all.size) } },
        collapsible = true,
        expanded = open,
        onExpandedChange = { state.commonOpen = it }
    ) {
        HelpLine("ここに書いた指定は、このカードの全ての効果の発動に必要になります。")
        // 置き場所の無い問題（もう無い行を指すものなど）は、ここにまとめて出す。
        IssueNotes(all.filterNot { effect.hasPlaceFor(it.target as IssueTarget.Common) })

        LocationPicker(
            selected = effect.locations,
            label = "【場所】発動できる場所",
            emptyHint = "未指定のときは「フィールドで発動」になります。",
            modifier = Modifier.editorAnchor(anchorOf(EffectPart.LOCATION)),
            notes = at(EffectPart.LOCATION),
            onChange = { onChange(effect.copy(locations = it), null) }
        )

        Slot(
            tag = "【条件】",
            addLabel = "条件を追加",
            anchor = anchorOf(EffectPart.CONDITION),
            notes = at(EffectPart.CONDITION),
            empty = effect.conditions.isEmpty(),
            onAdd = { onConditionSlot(EditSlot()) }
        ) {
            effect.conditions.forEachIndexed { i, condition ->
                ItemRow(
                    text = EffectTextRenderer.conditionToText(condition, master),
                    anchor = anchorOf(EffectPart.CONDITION, i),
                    notes = at(EffectPart.CONDITION, i),
                    onEdit = { onConditionSlot(EditSlot(itemIndex = i)) },
                    onRemove = {
                        onChange(effect.copy(conditions = effect.conditions.removedAt(i)), "共通の【条件】を1つ削除しました。")
                    }
                )
            }
        }

        Slot(
            tag = "【コスト】",
            addLabel = "コストを追加",
            anchor = anchorOf(EffectPart.COST),
            notes = at(EffectPart.COST),
            empty = effect.costs.isEmpty(),
            onAdd = { onCostSlot(EditSlot()) }
        ) {
            effect.costs.forEachIndexed { i, cost ->
                ItemRow(
                    text = EffectTextRenderer.costToText(cost, master),
                    caption = costKindCaption(cost),
                    anchor = anchorOf(EffectPart.COST, i),
                    notes = at(EffectPart.COST, i),
                    onEdit = { onCostSlot(EditSlot(itemIndex = i)) },
                    onRemove = {
                        onChange(effect.copy(costs = effect.costs.removedAt(i)), "共通の【コスト】を1つ削除しました。")
                    }
                )
            }
        }

        Slot(
            tag = "【制限】カード全体の発動回数",
            addLabel = "回数制限を追加",
            anchor = anchorOf(EffectPart.LIMIT),
            notes = at(EffectPart.LIMIT),
            empty = effect.limits.isEmpty(),
            onAdd = { onLimitSlot(EditSlot()) }
        ) {
            effect.limits.forEachIndexed { i, limit ->
                ItemRow(
                    text = EffectTextRenderer.limitToText(limit, master, cardWide = true),
                    anchor = anchorOf(EffectPart.LIMIT, i),
                    notes = at(EffectPart.LIMIT, i),
                    onEdit = { onLimitSlot(EditSlot(itemIndex = i)) },
                    onRemove = {
                        onChange(effect.copy(limits = effect.limits.removedAt(i)), "共通の回数制限を1つ削除しました。")
                    }
                )
            }
        }

        val hadDetail = remember { effect.hasCommonDetail() }
        val detailOpen = state.commonDetailOpen ?: hadDetail
        Fold(
            title = "詳しい設定",
            open = detailOpen,
            onToggle = { state.commonDetailOpen = !detailOpen },
            summary = listOfNotNull(
                "縛り${effect.playLocks.size}".takeIf { effect.playLocks.isNotEmpty() },
                "割り込めない側".takeIf { effect.noResponseFrom != null },
                "発動後".takeIf { effect.afterActivation != null }
            ).ifEmpty { listOf("縛り・割り込めない側・発動後") }.joinToString("・"),
            mark = if (detailOpen) null else EditorIssues.worst(issues.inCommonDetail())
        ) {
            Slot(
                tag = "【制限】発動するターンの縛り",
                addLabel = "縛りを追加",
                anchor = anchorOf(EffectPart.PLAY_LOCK),
                notes = at(EffectPart.PLAY_LOCK),
                empty = effect.playLocks.isEmpty(),
                small = true,
                onAdd = { onLockSlot(EditSlot()) }
            ) {
                effect.playLocks.forEachIndexed { i, lock ->
                    ItemRow(
                        text = EffectTextRenderer.playLockToText(lock, master),
                        anchor = anchorOf(EffectPart.PLAY_LOCK, i),
                        notes = at(EffectPart.PLAY_LOCK, i),
                        onEdit = { onLockSlot(EditSlot(itemIndex = i)) },
                        onRemove = {
                            onChange(effect.copy(playLocks = effect.playLocks.removedAt(i)), "共通の縛りを1つ削除しました。")
                        }
                    )
                }
            }
            HelpLine("縛りは効果ではなく発動そのものに付くので、効果を無効にされても残ります。")

            NoResponsePicker(
                selected = effect.noResponseFrom,
                label = "【制限】この発動に割り込めない側",
                modifier = Modifier.editorAnchor(anchorOf(EffectPart.NO_RESPONSE)),
                notes = at(EffectPart.NO_RESPONSE)
            ) { onChange(effect.copy(noResponseFrom = it), null) }

            Column(
                Modifier.editorAnchor(anchorOf(EffectPart.AFTER_ACTIVATION)),
                verticalArrangement = Arrangement.spacedBy(Space.xs)
            ) {
                Dropdown(
                    label = "【発動後】",
                    items = AfterActivation.all,
                    selected = effect.afterActivation ?: EffectText.defaultAfterActivation(kind),
                    itemLabel = { it.label }
                ) { onChange(effect.copy(afterActivation = it), null) }
                HelpLine(
                    if (kind == CardKind.MONSTER)
                        "発動して解決したあと、このカードをどうするか。指定しない場合はそのまま残ります。"
                    else
                        "発動して解決したあと、このカードをどうするか。指定しない場合は「墓地へ送る」になります。"
                )
                IssueNotes(at(EffectPart.AFTER_ACTIVATION))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 一覧の部品
// ---------------------------------------------------------------------------

/**
 * 【条件】【コスト】…の欄。見出しの右に追加のボタン、下に項目の行が並ぶ。空なら「なし」と出す。
 * [small] は「詳しい設定」や場合分けの中の欄（見出しを少し控えめにする）。
 */
@Composable
private fun Slot(
    tag: String,
    addLabel: String,
    anchor: String?,
    notes: List<CardIssue>,
    empty: Boolean,
    small: Boolean = false,
    tagColor: Color = AccentBright,
    onAdd: () -> Unit,
    rows: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.editorAnchor(anchor), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        SlotHeader(
            heading = {
                Column {
                    Text(
                        tag,
                        style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        color = tagColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (empty) Text("なし", style = MaterialTheme.typography.bodySmall, color = OnSurfaceMuted)
                }
            },
            action = { ActionChip(addLabel, onClick = onAdd) }
        )
        rows()
        IssueNotes(notes)
    }
}

/**
 * 欄の見出しと、右の端の追加のチップ。
 *
 * 見出しが長くて（「【制限】カード全体の発動回数」）1段に並びきらないときは、チップを次の段の右の端へ送る。
 * 見出しを狭い幅で折り返すと言葉の途中で3行に切れ、チップの幅を削ると「縛りを…」のように切れる。
 */
@Composable
private fun SlotHeader(heading: @Composable () -> Unit, action: @Composable () -> Unit) {
    Layout(content = {
        heading()
        action()
    }) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val title = measurables[0].measure(loose)
        val chip = measurables[1].measure(loose)
        val oneRow = title.width + Space.sm.roundToPx() + chip.width <= constraints.maxWidth
        val height = if (oneRow) maxOf(title.height, chip.height) else title.height + chip.height
        layout(constraints.maxWidth, height) {
            title.placeRelative(0, if (oneRow) (height - title.height) / 2 else 0)
            chip.placeRelative(constraints.maxWidth - chip.width, if (oneRow) (height - chip.height) / 2 else title.height)
        }
    }
}

/**
 * 効果の箱の「カードに出る文」と、欄の1行に見せる行数の上限。
 *
 * 画面で作る効果の文は、長くても十数行に収まる。人からもらった効果には、2万文字の名前の絞り込みのように、1行が画面
 * 何十枚ぶんにもなるものがありうる（取り込みは、効果1つの大きさを5万までしか断らない）。そのまま並べると、その下の
 * 欄やほかの効果まで、延々と送らないと届かない。上限で「…」に切り、全部は「テキスト」のタブと、行を押した先で見る。
 */
private const val EFFECT_LINE_MAX_LINES = 40
private const val ROW_MAX_LINES = 12

/** 欄の中の1行の箱の角（shapes.small と同じ）。「その欄へ」で光らせる縁を、箱の角に合わせる。 */
private val ROW_CORNER = 10.dp

/**
 * コストの行に添える、種類の一言。「カードを動かす」で「この効果を持つカード自身」を対象にしたコストにだけ付ける。
 *
 * このコストの文は「このカードを墓地へ送る」「このカードを除外する」になり、同じ名前のコストの種類の文と、一字も違わない。
 * ところが「カードを動かす」の方は払えず（効果が発動できない）、確かめは「コストの種類を『このカードを墓地へ送る』か
 * 『このカードを除外する』にしてください」と言う。行がすでにそう読めるので、種類を出さないと、何を直せばよいのかが
 * 分からない（レビュー RX-8）。言い方は、確かめの文と、コストのダイアログの欄の名前（「コストの種類」）に合わせてある。
 */
internal fun costKindCaption(cost: Cost): String? =
    if (cost is MoveCost && cost.scope.selfOnly) SELF_MOVE_COST_CAPTION else null

internal const val SELF_MOVE_COST_CAPTION = "コストの種類：カードを動かす（対象は「この効果を持つカード自身」）"

/**
 * 欄の中の1行（条件・コスト・制限・縛り）。行を押すと編集、右の ✕ で消す。確かめの注意は行のすぐ下に出す。
 * [caption] は、文の下に小さく添える一言（文だけでは見分けのつかないものに。[costKindCaption]）。
 */
@Composable
private fun ItemRow(
    text: String,
    anchor: String?,
    notes: List<CardIssue>,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    caption: String? = null
) {
    Column(Modifier.editorAnchor(anchor, ring = 0.dp, corner = ROW_CORNER), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(Surface2)
                .clickable(role = Role.Button, onClickLabel = "編集", onClick = onEdit)
                .padding(start = Space.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(vertical = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.xxs)
            ) {
                // 行の文は短い。「…存在する場／合」のように1文字だけ次の行に残さない。
                EvenText(text, style = MaterialTheme.typography.bodyMedium, color = OnSurface, maxLines = ROW_MAX_LINES)
                if (caption != null) {
                    Text(caption, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                }
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Rounded.Close, contentDescription = "削除", tint = OnSurfaceVariant)
            }
        }
        IssueNotes(notes)
    }
}

/**
 * 処理の行に出す文。カードのテキストと同じ言い方で、まとまりの最後の処理に「ことができる」を付ける。
 * （「前の処理と一体」は、行の下のチップが示す。）
 */
internal fun stepRowTexts(
    actions: List<Action>,
    optionalSteps: List<Int>,
    linkedSteps: List<Int>,
    master: MasterData
): List<String> {
    val units = stepUnits(actions.size, optionalSteps, linkedSteps)
    return actions.mapIndexed { index, action ->
        val unit = units.firstOrNull { index in it.indices }
        val tail =
            if (unit != null && unit.optional && index == unit.endInclusive) EffectTextRenderer.optionalStepText("") + "。"
            else "。"
        EffectTextRenderer.actionToText(action, master) + tail
    }
}

/** 処理の行のチップ。まとまりの先頭に出す「行うか選べる」と、2つ目以降に出す「前の処理と一体」。 */
internal const val OPTIONAL_STEP_LABEL = "行うか選べる"
internal const val LINKED_STEP_LABEL = "前の処理と一体"

/** 【効果】の欄。処理を順に並べ、行ごとに「行うか選べる」「前の処理と一体」の切り替えと、並べ替え・複製・削除を付ける。 */
@Composable
private fun StepSlot(
    tag: String,
    anchor: String?,
    notes: List<CardIssue>,
    small: Boolean = false,
    actions: List<Action>,
    optionalSteps: List<Int>,
    linkedSteps: List<Int>,
    master: MasterData,
    rowAnchor: (Int) -> String,
    rowNotes: (Int) -> List<CardIssue>,
    onAdd: () -> Unit,
    onEdit: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onDuplicate: (Int) -> Unit,
    onToggleOptional: (Int) -> Unit,
    onToggleLinked: (Int) -> Unit
) {
    val units = stepUnits(actions.size, optionalSteps, linkedSteps)
    val texts = stepRowTexts(actions, optionalSteps, linkedSteps, master)
    Slot(
        tag = tag,
        addLabel = "効果の文を追加",
        anchor = anchor,
        notes = notes,
        empty = actions.isEmpty(),
        small = small,
        tagColor = GoldBright,
        onAdd = onAdd
    ) {
        actions.indices.forEach { index ->
            val unit = units.firstOrNull { index in it.indices }
            Column(
                Modifier
                    .fillMaxWidth()
                    .editorAnchor(rowAnchor(index), ring = 0.dp, corner = ROW_CORNER)
                    .clip(MaterialTheme.shapes.small)
                    .background(Surface2)
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = "編集") { onEdit(index) }
                        .padding(start = Space.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 何番目の処理か。並べ替えたときに、どれが動いたか分かるように。文が何行になっても、1行目の頭に置く。
                    Text(
                        "${index + 1}",
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = GoldBright,
                        modifier = Modifier
                            .align(Alignment.Top)
                            .padding(top = Space.md, end = Space.sm)
                    )
                    EvenText(
                        texts[index],
                        style = MaterialTheme.typography.bodyMedium,
                        color = OnSurface,
                        maxLines = ROW_MAX_LINES,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = Space.md)
                    )
                    RowMenu(
                        listOf(
                            MenuAction("上へ移動", Icons.Rounded.ArrowUpward, enabled = index > 0) { onMove(index, index - 1) },
                            MenuAction("下へ移動", Icons.Rounded.ArrowDownward, enabled = index < actions.size - 1) {
                                onMove(index, index + 1)
                            },
                            MenuAction("複製する", Icons.Rounded.ContentCopy) { onDuplicate(index) },
                            MenuAction("削除する", Icons.Rounded.Delete, danger = true) { onRemove(index) }
                        ),
                        description = "${index + 1}つ目の処理の操作"
                    )
                }
                // この2つは、カードの文（「〜し、〜する」「〜することができる」）を変える。見えるところに置く。
                val showLinked = index > 0
                val showOptional = unit == null || index == unit.start
                if (showLinked || showOptional) {
                    FlowRowSimple(Modifier.padding(start = Space.md, end = Space.md, bottom = Space.sm)) {
                        if (showOptional) {
                            ChoiceChip(OPTIONAL_STEP_LABEL, selected = index in optionalSteps, multi = true) {
                                onToggleOptional(index)
                            }
                        }
                        if (showLinked) {
                            ChoiceChip(LINKED_STEP_LABEL, selected = index in linkedSteps, multi = true) {
                                onToggleLinked(index)
                            }
                        }
                    }
                }
                val found = rowNotes(index)
                if (found.isNotEmpty()) {
                    IssueNotes(found, Modifier.padding(start = Space.md, end = Space.md, bottom = Space.md))
                }
            }
        }
        if (actions.size > 1) {
            HelpLine(
                "「$LINKED_STEP_LABEL」にした処理は、前の処理とまとめて行います（片方だけは行えません）。" +
                    "まとまりの先頭を「$OPTIONAL_STEP_LABEL」にすると、まとめて行うかどうかを一度だけ選びます。"
            )
        }
    }
}

/** 【場所】のチップ。いくつでも選べる。 */
@Composable
private fun LocationPicker(
    selected: List<ActivationLocation>,
    label: String,
    emptyHint: String,
    modifier: Modifier = Modifier,
    notes: List<CardIssue> = emptyList(),
    onChange: (List<ActivationLocation>) -> Unit
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = AccentBright,
            fontWeight = FontWeight.Bold
        )
        FlowRowSimple {
            ActivationLocation.all.forEach { location ->
                ChoiceChip(location.label, selected = location in selected, multi = true) {
                    onChange(
                        if (location in selected) selected - location else selected + location
                    )
                }
            }
        }
        if (selected.isEmpty()) HelpLine(emptyHint)
        IssueNotes(notes)
    }
}

/** 「この効果の発動に対して〜はカードの効果を発動できない」の指定。 */
@Composable
private fun NoResponsePicker(
    selected: PlayerRef?,
    label: String,
    modifier: Modifier = Modifier,
    notes: List<CardIssue> = emptyList(),
    onChange: (PlayerRef?) -> Unit
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = AccentBright,
            fontWeight = FontWeight.Bold
        )
        FlowRowSimple(Modifier.selectableGroup()) {
            ChoiceChip("制限なし", selected = selected == null) { onChange(null) }
            PlayerRef.all.forEach { candidate ->
                ChoiceChip(candidate.label, selected = selected == candidate) { onChange(candidate) }
            }
        }
        if (selected != null) HelpLine(EffectTextRenderer.noResponseToText(selected) + "。")
        IssueNotes(notes)
    }
}
