package com.cardforge.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------------------
// 効果の編集: 差し込み・削除・並べ替え・複製。
//
// 画面から1行で呼ぶための純粋な関数。どれも元のデータは変えず、新しいデータを返す。
// 番号で他の効果や処理を指している欄は、編集に合わせて付け替える。
//
// 番号で他を指している欄（モデル・エンジン・文の組み立てを調べた限り、これで全部）:
// - EffectText.limits[].clauseIndices … カード全体の【制限】が掛かる効果番号（0 始まり）。
// - EffectClause.limits[].clauseIndices … 効果ごとの【制限】。エンジンも文も見ない欄だが、
//   番号の並びとして食い違わないように同じ規則で付け替える。
// - EffectClause / EffectBranch の optionalSteps・linkedSteps … 処理の番号。
// 与える効果（GrantEffectAction.granted）の中の番号は、与えた先のカードでの番号なので触らない。
// 番号ではなく「直前の処理」を指すもの（LAST_HANDLED・AffectedCountValue など）は、
// 並べ替えると指す相手が変わるが、データとしては食い違わないのでここでは扱わない。
//
// 効果の中に「重複してはいけない ID」は無い（ID はカード・デッキ・保存した効果にしか無い）。
// そのため複製は中身をそのまま写す。
// ---------------------------------------------------------------------------

/** 番号の並びから外した1つ。元の並びでの位置と、その値。元に戻すときに同じ位置へ差し戻す。 */
data class DroppedIndex(val position: Int, val value: Int)

/**
 * 番号の並びを [map] で付け替える。null を返した番号は外し、外したものを位置つきで返す。
 * 並びの順は変えない（同じ番号の集まりでも、順が違うと別のデータになるため）。
 */
private fun List<Int>.remapIndices(map: (Int) -> Int?): Pair<List<Int>, List<DroppedIndex>> {
    val kept = ArrayList<Int>(size)
    val dropped = mutableListOf<DroppedIndex>()
    forEachIndexed { position, value ->
        val mapped = map(value)
        if (mapped == null) dropped += DroppedIndex(position, value) else kept += mapped
    }
    return kept to dropped
}

/** [remapIndices] の逆。[unmap] で番号を戻してから、外したものを元の位置へ差し戻す。 */
private fun List<Int>.restoreIndices(dropped: List<DroppedIndex>, unmap: (Int) -> Int): List<Int> {
    val result = map(unmap).toMutableList()
    dropped.sortedBy { it.position }.forEach { result.add(it.position.coerceIn(0, result.size), it.value) }
    return result
}

/** [from] にあるものを [to] へ動かしたときの、番号の付け替え。 */
private fun movedIndex(index: Int, from: Int, to: Int): Int = when {
    index == from -> to
    from < to && index in (from + 1)..to -> index - 1
    to < from && index in to until from -> index + 1
    else -> index
}

private fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    toMutableList().also { it.add(to, it.removeAt(from)) }

// ===========================================================================
// 効果（①②…）の編集
// ===========================================================================

/** 効果番号の指定を外した場所。[owner] が null ならカード全体の【制限】、そうでなければその番号の効果の【制限】。 */
data class DroppedClauseRef(
    /** 外したときの（元の）効果番号。カード全体の【制限】なら null。 */
    val owner: Int?,
    /** 【制限】の一覧での位置（元の並びで数える）。 */
    val limit: Int,
    val dropped: DroppedIndex
)

/**
 * 消した効果を元に戻すための控え。
 *
 * [EffectText.restoreClause] に渡すと、消す前とまったく同じデータに戻る
 * （消した直後に戻す場合。その後に別の編集をしていても、効果は元の位置に戻る）。
 */
data class ClauseRemoval(
    /** 消した効果の番号（0 始まり）。 */
    val index: Int,
    /** 消した効果そのもの。 */
    val clause: EffectClause,
    /** 【制限】の番号指定から外した、消した効果の番号。 */
    val droppedRefs: List<DroppedClauseRef>,
    /**
     * 消した効果だけを指していたので取り除いた、カード全体の【制限】（元の位置つき）。
     * 残すと番号の指定が空になり「全ての効果に掛かる」制限に化けてしまうため、取り除く。
     */
    val droppedLimits: List<IndexedValue<UsageLimit>>
)

/** 効果番号を指す全ての欄を [map] で付け替える。[skip] の効果の中は触らない。 */
private fun EffectText.remapClauseRefs(
    skip: Int? = null,
    map: (Int) -> Int?
): Pair<EffectText, List<DroppedClauseRef>> {
    val dropped = mutableListOf<DroppedClauseRef>()
    val newLimits = limits.mapIndexed { limitIndex, limit ->
        val (indices, removed) = limit.clauseIndices.remapIndices(map)
        removed.forEach { dropped += DroppedClauseRef(null, limitIndex, it) }
        if (removed.isEmpty() && indices == limit.clauseIndices) limit else limit.copy(clauseIndices = indices)
    }
    val newClauses = clauses.mapIndexed { clauseIndex, clause ->
        if (clauseIndex == skip || clause.limits.all { it.clauseIndices.isEmpty() }) return@mapIndexed clause
        clause.copy(limits = clause.limits.mapIndexed { limitIndex, limit ->
            val (indices, removed) = limit.clauseIndices.remapIndices(map)
            removed.forEach { dropped += DroppedClauseRef(clauseIndex, limitIndex, it) }
            if (removed.isEmpty() && indices == limit.clauseIndices) limit else limit.copy(clauseIndices = indices)
        })
    }
    return copy(limits = newLimits, clauses = newClauses) to dropped
}

/**
 * [at] の位置に効果を差し込む（既定は空の効果）。
 * 【制限】が名指ししている [at] 以降の効果番号は1つずつ後ろへずらす。
 */
fun EffectText.insertClause(at: Int, clause: EffectClause = EffectClause()): EffectText {
    require(at in 0..clauses.size) { "insertClause: $at は 0..${clauses.size} の外" }
    val (shifted, _) = remapClauseRefs { if (it >= at) it + 1 else it }
    return shifted.copy(clauses = shifted.clauses.toMutableList().also { it.add(at, clause) })
}

/** [at] の効果を消す。【制限】が名指ししている効果番号もあわせて詰める。 */
fun EffectText.removeClause(at: Int): EffectText = removeClauseWithUndo(at).first

/**
 * [at] の効果を消し、元に戻すための控えも返す。
 *
 * 【制限】が名指ししている効果番号から [at] を外し、後ろの番号を1つずつ詰める。
 * 消した効果だけを指していたカード全体の【制限】は、取り除く（控えに残る）。
 */
fun EffectText.removeClauseWithUndo(at: Int): Pair<EffectText, ClauseRemoval> {
    require(at in clauses.indices) { "removeClause: $at は ${clauses.indices} の外" }
    val (remapped, refs) = remapClauseRefs(skip = at) { if (it == at) null else if (it > at) it - 1 else it }

    // 番号の指定が空になった制限は「全ての効果に掛かる」意味に変わってしまうので、取り除く。
    val droppedLimits = mutableListOf<IndexedValue<UsageLimit>>()
    val keptLimits = mutableListOf<UsageLimit>()
    remapped.limits.forEachIndexed { index, limit ->
        if (limits[index].clauseIndices.isNotEmpty() && limit.clauseIndices.isEmpty()) {
            droppedLimits += IndexedValue(index, limits[index])
        } else {
            keptLimits += limit
        }
    }
    val droppedLimitPositions = droppedLimits.map { it.index }.toSet()
    val result = remapped.copy(
        limits = keptLimits,
        clauses = remapped.clauses.toMutableList().also { it.removeAt(at) }
    )
    return result to ClauseRemoval(
        index = at,
        clause = clauses[at],
        // 取り除いた制限の中の番号は、制限ごと控えにあるので個別には覚えない。
        droppedRefs = refs.filterNot { it.owner == null && it.limit in droppedLimitPositions },
        droppedLimits = droppedLimits
    )
}

/** [removeClauseWithUndo] で消した効果を、元の位置に戻す。 */
fun EffectText.restoreClause(removal: ClauseRemoval): EffectText {
    val at = removal.index.coerceIn(0, clauses.size)
    val unmap = { index: Int -> if (index >= at) index + 1 else index }

    // カード全体の【制限】: 残っていた制限の元の位置を求め、番号を戻してから取り除いた制限を差し戻す。
    val droppedPositions = removal.droppedLimits.map { it.index }.toSet()
    val originalPositions = (0 until limits.size + removal.droppedLimits.size).filterNot { it in droppedPositions }
    val restoredLimits = limits.mapIndexed { keptIndex, limit ->
        val original = originalPositions.getOrElse(keptIndex) { keptIndex }
        val refs = removal.droppedRefs.filter { it.owner == null && it.limit == original }.map { it.dropped }
        limit.copy(clauseIndices = limit.clauseIndices.restoreIndices(refs, unmap))
    }.toMutableList()
    removal.droppedLimits.sortedBy { it.index }.forEach {
        restoredLimits.add(it.index.coerceIn(0, restoredLimits.size), it.value)
    }

    // 各効果の【制限】: 戻した後の番号で控えと突き合わせる。
    val restoredClauses = clauses.mapIndexed { position, clause ->
        val original = unmap(position)
        if (clause.limits.all { it.clauseIndices.isEmpty() } &&
            removal.droppedRefs.none { it.owner == original }
        ) return@mapIndexed clause
        clause.copy(limits = clause.limits.mapIndexed { limitIndex, limit ->
            val refs = removal.droppedRefs.filter { it.owner == original && it.limit == limitIndex }.map { it.dropped }
            limit.copy(clauseIndices = limit.clauseIndices.restoreIndices(refs, unmap))
        })
    }.toMutableList()
    restoredClauses.add(at, removal.clause)

    return copy(limits = restoredLimits, clauses = restoredClauses)
}

/**
 * [from] の効果を [to] の位置へ動かす（[to] は動かした後の番号）。
 * 【制限】が名指ししている効果番号も、同じように入れ替える。
 */
fun EffectText.moveClause(from: Int, to: Int): EffectText {
    require(from in clauses.indices && to in clauses.indices) { "moveClause: $from → $to は ${clauses.indices} の外" }
    if (from == to) return this
    val (remapped, _) = remapClauseRefs { movedIndex(it, from, to) }
    return remapped.copy(clauses = remapped.clauses.moved(from, to))
}

/**
 * [at] の効果を複製して、すぐ後ろに置く。元の効果はそのまま。
 *
 * 写しは番号を指定していないカード全体の【制限】（全ての効果に掛かるもの）には自然に入るが、
 * 番号を名指しした【制限】には加えない（どの番号に掛けるかは作った人が決めること）。
 */
fun EffectText.duplicateClause(at: Int): EffectText {
    require(at in clauses.indices) { "duplicateClause: $at は ${clauses.indices} の外" }
    val (shifted, _) = remapClauseRefs { if (it > at) it + 1 else it }
    return shifted.copy(clauses = shifted.clauses.toMutableList().also { it.add(at + 1, shifted.clauses[at]) })
}

// ===========================================================================
// 処理（【効果】の中の1つ1つの文）の編集
// ===========================================================================

/** 処理の並びを持つ場所。[branch] が null なら効果そのもの、非 null ならその場合分けの中。 */
data class StepOwner(val clause: Int, val branch: Int? = null)

/**
 * 消した処理を元に戻すための控え。
 *
 * 消した処理が手順のまとまりの先頭で、次の処理がそれと「一体」だった場合、次の処理が
 * 新しい先頭に繰り上がる（前のまとまりに吸い込まれないように）。そのときの「任意」の印の
 * 付け替えもここに残るので、元に戻すとまったく同じデータになる。
 */
data class StepRemoval(
    /** どこの処理か。効果そのもの・場合分けに直接使ったときは null。 */
    val owner: StepOwner?,
    /** 消した処理の番号（0 始まり）。 */
    val index: Int,
    val action: Action,
    /** optionalSteps から外したもの。 */
    val droppedOptional: List<DroppedIndex>,
    /** linkedSteps から外したもの。 */
    val droppedLinked: List<DroppedIndex>,
    /** 繰り上がった次の処理に「任意」の印を付け足した位置。付け足していなければ null。 */
    val addedOptionalPosition: Int?
)

/** 処理の並びと、その番号を指す2つの欄。効果と場合分けを同じ規則で扱うための入れ物。 */
private data class Steps(val actions: List<Action>, val optional: List<Int>, val linked: List<Int>)

private val EffectClause.steps: Steps get() = Steps(actions, optionalSteps, linkedSteps)
private fun EffectClause.withSteps(s: Steps) =
    copy(actions = s.actions, optionalSteps = s.optional, linkedSteps = s.linked)

private val EffectBranch.steps: Steps get() = Steps(actions, optionalSteps, linkedSteps)
private fun EffectBranch.withSteps(s: Steps) =
    copy(actions = s.actions, optionalSteps = s.optional, linkedSteps = s.linked)

/**
 * 処理を差し込む。
 *
 * 1つにまとめた手順の途中（[at] の処理が前と「一体」）に入れた場合は、新しい処理も
 * そのまとまりに入れる。それ以外は独立した処理（強制）として入る。
 * 0 番の処理の「一体」の印は意味を持たないので、先頭に差し込んでも 0 のまま動かさない
 * （動かすと、元の先頭の処理が急に新しい処理と「一体」になってしまう）。
 */
private fun Steps.insert(at: Int, action: Action, linkStep: Boolean, optionalStep: Boolean): Steps {
    require(at in 0..actions.size) { "insertStep: $at は 0..${actions.size} の外" }
    val optional = optional.map { if (it >= at) it + 1 else it }
    val linked = linked.map { if (it >= at && !(at == 0 && it == 0)) it + 1 else it }
    return Steps(
        actions = actions.toMutableList().also { it.add(at, action) },
        optional = if (optionalStep) optional + at else optional,
        linked = if (linkStep) linked + at else linked
    )
}

private fun Steps.insertStep(at: Int, action: Action): Steps {
    val insideUnit = at in 1 until actions.size && at in linked
    return insert(at, action, linkStep = insideUnit, optionalStep = false)
}

private fun Steps.duplicateStep(at: Int): Steps {
    require(at in actions.indices) { "duplicateStep: $at は ${actions.indices} の外" }
    // 元が「一体」のまとまりに入っているなら、写しも同じまとまりに入れる（まとまりを割らない）。
    // 元が1つだけのまとまりなら、写しはその直後に、元と同じ「任意／強制」の別のまとまりとして置く。
    val inUnit = (at > 0 && at in linked) || (at + 1 < actions.size && at + 1 in linked)
    return insert(
        at + 1,
        actions[at],
        linkStep = inUnit,
        optionalStep = !inUnit && at in optional
    )
}

private fun Steps.moveStep(from: Int, to: Int): Steps {
    require(from in actions.indices && to in actions.indices) { "moveStep: $from → $to は ${actions.indices} の外" }
    if (from == to) return this
    // 印は処理と一緒に動く。動かしてから戻せば、完全に元どおりになる。
    return Steps(
        actions = actions.moved(from, to),
        optional = optional.map { movedIndex(it, from, to) },
        linked = linked.map { movedIndex(it, from, to) }
    )
}

private fun Steps.removeStep(at: Int, owner: StepOwner?): Pair<Steps, StepRemoval> {
    require(at in actions.indices) { "removeStep: $at は ${actions.indices} の外" }
    val next = at + 1
    val isUnitStart = at == 0 || at !in linked
    // 消すのがまとまりの先頭で、次の処理がそれと一体なら、次の処理を新しい先頭に繰り上げる。
    // （そのままだと、次の処理が前のまとまりと「一体」になってしまう）
    val promote = isUnitStart && next < actions.size && next in linked
    val wasOptional = at in optional

    val (optionalKept, optionalDropped) = optional.remapIndices { value ->
        when {
            value == at -> null
            // 繰り上がった処理の「任意」は、消したまとまりの先頭のものに合わせる。
            promote && value == next && !wasOptional -> null
            value > at -> value - 1
            else -> value
        }
    }
    val (linkedKept, linkedDropped) = linked.remapIndices { value ->
        when {
            // 0 番の「一体」は意味を持たない印。先頭を消しても、処理が残るなら 0 のまま残す。
            at == 0 && value == 0 && actions.size > 1 -> 0
            value == at -> null
            promote && value == next -> null
            value > at -> value - 1
            else -> value
        }
    }
    val addOptional = promote && wasOptional && next !in optional
    val steps = Steps(
        actions = actions.toMutableList().also { it.removeAt(at) },
        optional = if (addOptional) optionalKept + at else optionalKept,
        linked = linkedKept
    )
    return steps to StepRemoval(
        owner = owner,
        index = at,
        action = actions[at],
        droppedOptional = optionalDropped,
        droppedLinked = linkedDropped,
        addedOptionalPosition = if (addOptional) optionalKept.size else null
    )
}

private fun Steps.restoreStep(removal: StepRemoval): Steps {
    val at = removal.index.coerceIn(0, actions.size)
    var optional = optional
    removal.addedOptionalPosition?.let { position ->
        if (optional.getOrNull(position) == at) optional = optional.toMutableList().also { it.removeAt(position) }
    }
    return Steps(
        actions = actions.toMutableList().also { it.add(at, removal.action) },
        optional = optional.restoreIndices(removal.droppedOptional) { if (it >= at) it + 1 else it },
        linked = linked.restoreIndices(removal.droppedLinked) { value ->
            if (at == 0 && value == 0) 0 else if (value >= at) value + 1 else value
        }
    )
}

// ---- 効果そのものの処理 ------------------------------------------------------

/** [at] の位置に処理を差し込む。手順のまとまりの途中なら、そのまとまりに入る。 */
fun EffectClause.insertStep(at: Int, action: Action): EffectClause = withSteps(steps.insertStep(at, action))

/** [at] の処理を消す。「任意」「一体」の番号もあわせて詰める。 */
fun EffectClause.removeStep(at: Int): EffectClause = removeStepWithUndo(at).first

/** [at] の処理を消し、元に戻すための控えも返す。 */
fun EffectClause.removeStepWithUndo(at: Int): Pair<EffectClause, StepRemoval> {
    val (s, removal) = steps.removeStep(at, owner = null)
    return withSteps(s) to removal
}

/** [removeStepWithUndo] で消した処理を、元の位置に戻す。 */
fun EffectClause.restoreStep(removal: StepRemoval): EffectClause = withSteps(steps.restoreStep(removal))

/** [from] の処理を [to] の位置へ動かす。「任意」「一体」の印は処理と一緒に動く。 */
fun EffectClause.moveStep(from: Int, to: Int): EffectClause = withSteps(steps.moveStep(from, to))

/**
 * [at] の処理を複製して、すぐ後ろに置く。元の処理はそのまま。
 * 元が「一体」のまとまりの中なら写しも同じまとまりに入り、元が単独なら同じ「任意／強制」で単独に入る。
 */
fun EffectClause.duplicateStep(at: Int): EffectClause = withSteps(steps.duplicateStep(at))

// ---- 場合分けの中の処理 -----------------------------------------------------

fun EffectBranch.insertStep(at: Int, action: Action): EffectBranch = withSteps(steps.insertStep(at, action))

fun EffectBranch.removeStep(at: Int): EffectBranch = removeStepWithUndo(at).first

fun EffectBranch.removeStepWithUndo(at: Int): Pair<EffectBranch, StepRemoval> {
    val (s, removal) = steps.removeStep(at, owner = null)
    return withSteps(s) to removal
}

fun EffectBranch.restoreStep(removal: StepRemoval): EffectBranch = withSteps(steps.restoreStep(removal))

fun EffectBranch.moveStep(from: Int, to: Int): EffectBranch = withSteps(steps.moveStep(from, to))

fun EffectBranch.duplicateStep(at: Int): EffectBranch = withSteps(steps.duplicateStep(at))

// ---- 効果テキスト全体から、場所を指定して ----------------------------------

private fun EffectText.updateSteps(owner: StepOwner, block: (Steps) -> Steps): EffectText {
    require(owner.clause in clauses.indices) { "効果 ${owner.clause} がありません" }
    val clause = clauses[owner.clause]
    val updated = if (owner.branch == null) {
        clause.withSteps(block(clause.steps))
    } else {
        require(owner.branch in clause.branches.indices) { "場合分け ${owner.branch} がありません" }
        clause.copy(branches = clause.branches.toMutableList().also {
            it[owner.branch] = it[owner.branch].withSteps(block(it[owner.branch].steps))
        })
    }
    return copy(clauses = clauses.toMutableList().also { it[owner.clause] = updated })
}

private fun EffectText.stepsAt(owner: StepOwner): Steps {
    val clause = clauses[owner.clause]
    return if (owner.branch == null) clause.steps else clause.branches[owner.branch].steps
}

fun EffectText.insertStep(owner: StepOwner, at: Int, action: Action): EffectText =
    updateSteps(owner) { it.insertStep(at, action) }

fun EffectText.removeStep(owner: StepOwner, at: Int): EffectText = removeStepWithUndo(owner, at).first

/** [owner] の [at] の処理を消し、元に戻すための控え（場所つき）も返す。 */
fun EffectText.removeStepWithUndo(owner: StepOwner, at: Int): Pair<EffectText, StepRemoval> {
    val (_, removal) = stepsAt(owner).removeStep(at, owner)
    return updateSteps(owner) { it.removeStep(at, owner).first } to removal
}

/** [removeStepWithUndo] で消した処理を元に戻す。控えに場所が無ければ何もしない。 */
fun EffectText.restoreStep(removal: StepRemoval): EffectText {
    val owner = removal.owner ?: return this
    return updateSteps(owner) { it.restoreStep(removal) }
}

fun EffectText.moveStep(owner: StepOwner, from: Int, to: Int): EffectText =
    updateSteps(owner) { it.moveStep(from, to) }

fun EffectText.duplicateStep(owner: StepOwner, at: Int): EffectText =
    updateSteps(owner) { it.duplicateStep(at) }

// ---- カード ----------------------------------------------------------------

/** 効果を持つカードなら、その効果を [block] で書き換えたカードを返す。持たなければそのまま。 */
fun CardDef.editEffect(block: (EffectText) -> EffectText): CardDef =
    effect?.let { copy(effect = block(it)) } ?: this

// ===========================================================================
// 同じ意味かどうか
//
// 数の書き方は2通りある: 固定の数を count に書くか、countValue = FixedValue(n) に書くか
// （amount / amountValue、delta / deltaValue、CardScope の count / countSpec も同じ）。
// エンジンも文も「countValue ?: FixedValue(count)」で読むので、どちらでも同じ意味になる。
// 編集ダイアログは開いて何も変えずに「決定」しても後者の形で返すことがあり、そのままだと
// カードが書き換わったことになってしまう（「保存していない変更があります」と聞かれる）。
// ===========================================================================

private val meaningJson = Json { encodeDefaults = true }

/** 固定の数を、2通りの書き方のどちらで書いても同じになる組。 */
private val FIXED_VALUE_PAIRS = listOf(
    "count" to "countValue",
    "count" to "countSpec",
    "amount" to "amountValue",
    "delta" to "deltaValue"
)

/** FixedValue で書かれた数を、もう一方の欄に移した形にそろえる。 */
private fun JsonElement.canonicalValues(): JsonElement = when (this) {
    is JsonObject -> {
        val fields = mapValues { it.value.canonicalValues() }.toMutableMap()
        for ((plain, spec) in FIXED_VALUE_PAIRS) {
            val value = fields[spec] as? JsonObject ?: continue
            if ((value["type"] as? JsonPrimitive)?.content == "fixedValue" && plain in fields) {
                fields[plain] = value["value"] ?: JsonPrimitive(0)
                fields[spec] = JsonNull
            }
        }
        JsonObject(fields)
    }

    is JsonArray -> JsonArray(map { it.canonicalValues() })
    else -> this
}

/** [a] と [b] が、数の書き方の違いを除いて同じか。 */
fun <T> sameMeaning(serializer: KSerializer<T>, a: T, b: T): Boolean =
    a == b || meaningJson.encodeToJsonElement(serializer, a).canonicalValues() ==
        meaningJson.encodeToJsonElement(serializer, b).canonicalValues()

fun Action.sameMeaningAs(other: Action): Boolean = sameMeaning(Action.serializer(), this, other)
fun Condition.sameMeaningAs(other: Condition): Boolean = sameMeaning(Condition.serializer(), this, other)
fun Cost.sameMeaningAs(other: Cost): Boolean = sameMeaning(Cost.serializer(), this, other)
