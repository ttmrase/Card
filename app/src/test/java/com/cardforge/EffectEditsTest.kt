package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 効果の編集（model/EffectEdits.kt）のテスト。
 *
 * 前半は1つずつの例、後半は乱数で作った編集の並びで「番号の食い違いが残らない」
 * 「差し込んで消す・動かして戻す・消して元に戻す と元どおり」を確かめる。
 */
class EffectEditsTest {

    private val master = MasterData()

    private fun draw(n: Int) = DrawAction(PlayerRef.SELF, n)

    /** 番号を名指しした、カード全体の【制限】。 */
    private fun limitOn(vararg indices: Int, times: Int = 1) =
        UsageLimit(LimitScope.THIS_CARD, times, clauseIndices = indices.toList())

    private fun effectOf(vararg clauses: EffectClause, limits: List<UsageLimit> = emptyList()) =
        EffectText(clauses = clauses.toList(), limits = limits)

    private fun clause(vararg actions: Action) = EffectClause(actions = actions.toList())

    // ---- 以前 ui/EffectSection.kt にあった private 関数（挙動の基準として写しておく） ----

    private fun EffectText.oldInsertClause(at: Int): EffectText = copy(
        clauses = clauses.toMutableList().also { it.add(at, EffectClause()) },
        limits = limits.map { limit ->
            limit.copy(clauseIndices = limit.clauseIndices.map { if (it >= at) it + 1 else it })
        }
    )

    private fun EffectText.oldRemoveClause(at: Int): EffectText = copy(
        clauses = clauses.toMutableList().also { it.removeAt(at) },
        limits = limits.map { limit ->
            limit.copy(
                clauseIndices = limit.clauseIndices
                    .filter { it != at }
                    .map { if (it > at) it - 1 else it }
            )
        }
    )

    // =======================================================================
    // 効果（①②…）の例
    // =======================================================================

    @Test
    fun `inserting an effect shifts the numbers a limit names`() {
        val effect = effectOf(clause(draw(1)), clause(draw(2)), clause(draw(3)), limits = listOf(limitOn(0, 1, 2)))
        val inserted = effect.insertClause(1)
        assertEquals(4, inserted.clauses.size)
        assertEquals(EffectClause(), inserted.clauses[1])
        assertEquals(listOf(0, 2, 3), inserted.limits.single().clauseIndices)
        // 元のデータは変わらない。
        assertEquals(listOf(0, 1, 2), effect.limits.single().clauseIndices)
    }

    @Test
    fun `removing an effect closes the gap in the numbers a limit names`() {
        val effect = effectOf(
            clause(draw(1)), clause(draw(2)), clause(draw(3)),
            limits = listOf(limitOn(0, 2), UsageLimit(LimitScope.SAME_NAME))
        )
        val removed = effect.removeClause(1)
        assertEquals(listOf(draw(1), draw(3)), removed.clauses.flatMap { it.actions })
        assertEquals(listOf(0, 1), removed.limits[0].clauseIndices)
        // 番号を指定していない（全ての効果に掛かる）制限はそのまま。
        assertEquals(UsageLimit(LimitScope.SAME_NAME), removed.limits[1])
    }

    @Test
    fun `a limit that named only the removed effect is dropped instead of widening to every effect`() {
        // 以前の removeClause は番号の指定を空にして残したので、「③は1ターンに1度」が
        // 「このカードは1ターンに1度」（全ての効果）に化けていた。
        val effect = effectOf(clause(draw(1)), clause(draw(2)), clause(draw(3)), limits = listOf(limitOn(2)))
        assertTrue(effect.oldRemoveClause(2).limits.single().clauseIndices.isEmpty())

        val (removed, undo) = effect.removeClauseWithUndo(2)
        assertTrue(removed.limits.isEmpty())
        assertEquals(listOf(IndexedValue(0, limitOn(2))), undo.droppedLimits)
        assertEquals(effect, removed.restoreClause(undo))
    }

    @Test
    fun `insert and remove keep the semantics of the old private editor functions`() {
        // 消したことで番号の指定が空になる制限が無い限り、以前とまったく同じ結果になる。
        val effect = effectOf(
            clause(draw(1)), clause(draw(2)), clause(draw(3)),
            limits = listOf(limitOn(0, 2), limitOn(1, 2), UsageLimit(LimitScope.SAME_NAME), limitOn(2, 0))
        )
        for (at in 0..effect.clauses.size) assertEquals(effect.oldInsertClause(at), effect.insertClause(at))
        for (at in effect.clauses.indices) assertEquals(effect.oldRemoveClause(at), effect.removeClause(at))
    }

    @Test
    fun `moving an effect moves the numbers a limit names with it`() {
        val effect = effectOf(clause(draw(1)), clause(draw(2)), clause(draw(3)), limits = listOf(limitOn(0), limitOn(1, 2)))
        val moved = effect.moveClause(0, 2)
        assertEquals(listOf(draw(2), draw(3), draw(1)), moved.clauses.flatMap { it.actions })
        assertEquals(listOf(2), moved.limits[0].clauseIndices)
        assertEquals(listOf(0, 1), moved.limits[1].clauseIndices)
        assertEquals(effect, moved.moveClause(2, 0))
    }

    @Test
    fun `duplicating an effect copies it right after and leaves named limits on the original`() {
        val effect = effectOf(clause(draw(1)), clause(draw(2)), limits = listOf(limitOn(0, 1), UsageLimit()))
        val copied = effect.duplicateClause(0)
        assertEquals(listOf(draw(1), draw(1), draw(2)), copied.clauses.flatMap { it.actions })
        assertEquals(effect.clauses[0], copied.clauses[0])
        assertEquals(effect.clauses[0], copied.clauses[1])
        assertEquals(listOf(0, 2), copied.limits[0].clauseIndices)
        assertEquals(UsageLimit(), copied.limits[1])
        assertEquals(effect, copied.removeClause(1))
    }

    @Test
    fun `per-effect limit numbers are kept consistent too`() {
        // エンジンも文も見ない欄だが、番号の並びとして食い違わないようにそろえる。
        val withRef = EffectClause(actions = listOf(draw(9)), limits = listOf(UsageLimit(clauseIndices = listOf(2))))
        val effect = effectOf(withRef, clause(draw(1)), clause(draw(2)))
        assertEquals(listOf(1), effect.removeClause(1).clauses[0].limits.single().clauseIndices)
        assertEquals(listOf(3), effect.insertClause(0).clauses[1].limits.single().clauseIndices)
        val (removed, undo) = effect.removeClauseWithUndo(2)
        assertEquals(emptyList<Int>(), removed.clauses[0].limits.single().clauseIndices)
        assertEquals(effect, removed.restoreClause(undo))
    }

    @Test
    fun `out of range positions are refused`() {
        val effect = effectOf(clause(draw(1)))
        listOf(
            { effect.insertClause(2) }, { effect.removeClause(1) }, { effect.moveClause(0, 1) },
            { effect.duplicateClause(-1) }, { effect.clauses[0].removeStep(1) }, { effect.clauses[0].moveStep(0, 3) }
        ).forEach { block ->
            assertTrue(runCatching { block() }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    // =======================================================================
    // 処理（【効果】の中の文）の例
    // =======================================================================

    private fun steps(n: Int, optional: List<Int> = emptyList(), linked: List<Int> = emptyList()) =
        EffectClause(actions = (1..n).map(::draw), optionalSteps = optional, linkedSteps = linked)

    private fun units(c: EffectClause) = stepUnits(c.actions.size, c.optionalSteps, c.linkedSteps)
        .map { u -> u.indices.map { (c.actions[it] as DrawAction).count } to u.optional }

    @Test
    fun `removing the head of a joined unit promotes the next step instead of merging it into the previous unit`() {
        // 「Aする。その後、Bし、Cすることができる。」から B を消す。
        val clause = steps(3, optional = listOf(1), linked = listOf(2))
        assertEquals(listOf(listOf(1) to false, listOf(2, 3) to true), units(clause))

        val (removed, undo) = clause.removeStepWithUndo(1)
        // 以前は C が A と一体になり、「任意」も消えていた。
        assertEquals(listOf(listOf(1) to false, listOf(3) to true), units(removed))
        assertEquals(clause, removed.restoreStep(undo))
    }

    @Test
    fun `the starter search spell keeps its optional mill when the reveal step is removed`() {
        val spell = DefaultData.seed().cards.first { it.name == "アララギの号令" }
        val effect = spell.effect!!
        val before = EffectTextRenderer.renderGenerated(spell, master)
        assertTrue(before, before.contains("見せ、"))

        val after = effect.removeStep(StepOwner(0), 1)
        val text = EffectTextRenderer.renderGenerated(spell.copy(effect = after), master)
        assertFalse(text, text.contains("見せ"))
        assertTrue(text, text.contains("墓地へ送ることができる"))
        assertTrue(text, text.contains("手札に加える。その後、"))
    }

    @Test
    fun `inserting inside a joined unit joins it, inserting elsewhere stands alone`() {
        val clause = steps(3, linked = listOf(2))          // [1] [2 3]
        val inside = clause.insertStep(2, draw(9))
        assertEquals(listOf(listOf(1) to false, listOf(2, 9, 3) to false), units(inside))
        val atEnd = clause.insertStep(3, draw(9))
        assertEquals(listOf(listOf(1) to false, listOf(2, 3) to false, listOf(9) to false), units(atEnd))
        val atHead = clause.insertStep(0, draw(9))
        assertEquals(listOf(listOf(9) to false, listOf(1) to false, listOf(2, 3) to false), units(atHead))
        assertEquals(clause, inside.removeStep(2))
        assertEquals(clause, atEnd.removeStep(3))
        assertEquals(clause, atHead.removeStep(0))
    }

    @Test
    fun `a meaningless join mark on the first step does not start to mean something after an insert`() {
        // 0 番の「一体」は意味を持たない（以前の削除で残ることがあった）。
        val clause = steps(2, optional = listOf(0), linked = listOf(0))
        val inserted = clause.insertStep(0, draw(9))
        assertEquals(listOf(listOf(9) to false, listOf(1) to true, listOf(2) to false), units(inserted))
        assertEquals(clause, inserted.removeStep(0))
    }

    @Test
    fun `duplicating a step keeps it in its unit or copies its optional mark`() {
        val clause = steps(3, optional = listOf(0, 1), linked = listOf(2))   // [1]任意 [2 3]任意
        val inUnit = clause.duplicateStep(1)
        assertEquals(listOf(listOf(1) to true, listOf(2, 2, 3) to true), units(inUnit))
        val alone = clause.duplicateStep(0)
        assertEquals(listOf(listOf(1) to true, listOf(1) to true, listOf(2, 3) to true), units(alone))
        assertEquals(clause, inUnit.removeStep(2))
        assertEquals(clause, alone.removeStep(1))
    }

    @Test
    fun `moving a step carries its marks and moving it back restores everything`() {
        val clause = steps(4, optional = listOf(1), linked = listOf(2))
        val moved = clause.moveStep(3, 0)
        assertEquals(listOf(4, 1, 2, 3), moved.actions.map { (it as DrawAction).count })
        assertEquals(listOf(2), moved.optionalSteps)
        assertEquals(listOf(3), moved.linkedSteps)
        assertEquals(clause, moved.moveStep(0, 3))
    }

    @Test
    fun `steps inside a branch are edited the same way`() {
        val branch = EffectBranch(actions = listOf(draw(1), draw(2)), optionalSteps = listOf(0), linkedSteps = listOf(1))
        val effect = EffectText(clauses = listOf(EffectClause(branches = listOf(EffectBranch(), branch))))
        val owner = StepOwner(clause = 0, branch = 1)
        val (removed, undo) = effect.removeStepWithUndo(owner, 0)
        assertEquals(listOf(draw(2)), removed.clauses[0].branches[1].actions)
        assertEquals(listOf(0), removed.clauses[0].branches[1].optionalSteps)
        assertEquals(emptyList<Int>(), removed.clauses[0].branches[1].linkedSteps)
        assertEquals(effect, removed.restoreStep(undo))
        assertEquals(effect, effect.moveStep(owner, 0, 1).moveStep(owner, 1, 0))
        assertEquals(effect, effect.duplicateStep(owner, 1).removeStep(owner, 2))
        assertEquals(effect, effect.insertStep(owner, 1, draw(5)).removeStep(owner, 1))
    }

    @Test
    fun `editing a card's effect leaves a card without effect alone`() {
        val plain = CardDef("x", "x", CardKind.MONSTER)
        assertEquals(plain, plain.editEffect { it.insertClause(0) })
        val withEffect = plain.copy(effect = effectOf(clause(draw(1))))
        assertEquals(2, withEffect.editEffect { it.duplicateClause(0) }.effect!!.clauses.size)
    }

    // =======================================================================
    // 乱数で作った編集の並び
    // =======================================================================

    /** 乱数で効果テキストを作る。同じ種なら同じものができる。 */
    private class Gen(seed: Long) {
        val r = Random(seed)
        private var marker = 0

        fun action(): Action = when (r.nextInt(4)) {
            0 -> DrawAction(PlayerRef.SELF, ++marker)
            1 -> DamageAction(PlayerRef.OPPONENT, 100 * ++marker)
            2 -> DestroyAction(CardScope(count = ++marker))
            else -> RecoverAction(PlayerRef.SELF, ++marker)
        }

        /** 0 until [n] から適当に選んだ番号を、適当な順に並べる。 */
        fun indices(n: Int, from: Int = 0): List<Int> =
            if (n <= from) emptyList() else (from until n).filter { r.nextInt(3) == 0 }.shuffled(r)

        fun stepFlags(n: Int): Pair<List<Int>, List<Int>> {
            // 「一体」は 1 番から。たまに意味の無い 0 番の印も混ぜる（以前の削除で残りうる）。
            val linked = indices(n, 1) + if (n > 0 && r.nextInt(8) == 0) listOf(0) else emptyList()
            return indices(n) to linked.shuffled(r)
        }

        fun branch(): EffectBranch {
            val n = r.nextInt(4)
            val (optional, linked) = stepFlags(n)
            return EffectBranch(actions = List(n) { action() }, optionalSteps = optional, linkedSteps = linked)
        }

        fun clause(clauseCount: Int): EffectClause {
            val n = r.nextInt(5)
            val (optional, linked) = stepFlags(n)
            val ownLimits = if (r.nextInt(4) == 0) listOf(UsageLimit(clauseIndices = indices(clauseCount))) else emptyList()
            return EffectClause(
                actions = List(n) { action() },
                optionalSteps = optional,
                linkedSteps = linked,
                branches = List(if (r.nextInt(3) == 0) r.nextInt(1, 3) else 0) { branch() },
                limits = ownLimits
            )
        }

        fun effect(): EffectText {
            val n = r.nextInt(0, 6)
            return EffectText(
                clauses = List(n) { clause(n) },
                limits = List(r.nextInt(0, 4)) {
                    UsageLimit(
                        times = r.nextInt(1, 3),
                        clauseIndices = indices(n),
                        applies = LimitApplies.entries[r.nextInt(LimitApplies.entries.size)]
                    )
                }
            )
        }
    }

    private val starters: List<EffectText> = DefaultData.seed().cards.mapNotNull { it.effect }

    private fun samples(): List<EffectText> = starters + (1..120L).map { Gen(it).effect() }

    /** 処理の並びを持つ場所の一覧。 */
    private fun owners(effect: EffectText): List<StepOwner> = effect.clauses.flatMapIndexed { c, clause ->
        listOf(StepOwner(c)) + clause.branches.indices.map { StepOwner(c, it) }
    }

    private fun EffectText.stepsOf(owner: StepOwner): Triple<List<Action>, List<Int>, List<Int>> {
        val clause = clauses[owner.clause]
        return if (owner.branch == null) Triple(clause.actions, clause.optionalSteps, clause.linkedSteps)
        else clause.branches[owner.branch].let { Triple(it.actions, it.optionalSteps, it.linkedSteps) }
    }

    /** 番号で指している先が全て存在するか。 */
    private fun assertNoDanglingReference(effect: EffectText, context: String) {
        val n = effect.clauses.size
        effect.limits.forEach { limit ->
            assertTrue("$context: カード全体の制限 ${limit.clauseIndices} / 効果 $n 個", limit.clauseIndices.all { it in 0 until n })
        }
        effect.clauses.forEachIndexed { c, clause ->
            clause.limits.forEach { limit ->
                assertTrue("$context: 効果 $c の制限 ${limit.clauseIndices}", limit.clauseIndices.all { it in 0 until n })
            }
        }
        owners(effect).forEach { owner ->
            val (actions, optional, linked) = effect.stepsOf(owner)
            assertTrue("$context: $owner 任意 $optional / 処理 ${actions.size}", optional.all { it in actions.indices })
            assertTrue("$context: $owner 一体 $linked / 処理 ${actions.size}", linked.all { it in actions.indices })
        }
    }

    @Test
    fun `insert then remove, move then move back, remove then undo are identities everywhere`() {
        samples().forEachIndexed { sample, effect ->
            for (at in 0..effect.clauses.size) {
                assertEquals("sample $sample insertClause $at", effect, effect.insertClause(at).removeClause(at))
            }
            for (at in effect.clauses.indices) {
                val (removed, undo) = effect.removeClauseWithUndo(at)
                assertNoDanglingReference(removed, "sample $sample removeClause $at")
                assertEquals("sample $sample removeClause $at", effect, removed.restoreClause(undo))
                assertEquals("sample $sample duplicateClause $at", effect, effect.duplicateClause(at).removeClause(at + 1))
                for (to in effect.clauses.indices) {
                    assertEquals("sample $sample moveClause $at→$to", effect, effect.moveClause(at, to).moveClause(to, at))
                }
            }
            owners(effect).forEach { owner ->
                val size = effect.stepsOf(owner).first.size
                for (at in 0..size) {
                    assertEquals("sample $sample $owner insertStep $at", effect,
                        effect.insertStep(owner, at, DrawAction(PlayerRef.BOTH, 99)).removeStep(owner, at))
                }
                for (at in 0 until size) {
                    val (removed, undo) = effect.removeStepWithUndo(owner, at)
                    assertNoDanglingReference(removed, "sample $sample $owner removeStep $at")
                    assertEquals("sample $sample $owner removeStep $at", effect, removed.restoreStep(undo))
                    assertEquals("sample $sample $owner duplicateStep $at", effect,
                        effect.duplicateStep(owner, at).removeStep(owner, at + 1))
                    for (to in 0 until size) {
                        assertEquals("sample $sample $owner moveStep $at→$to", effect,
                            effect.moveStep(owner, at, to).moveStep(owner, to, at))
                    }
                }
            }
        }
    }

    @Test
    fun `duplicating leaves the original untouched and the copy equal to it`() {
        // 効果の中に重複してはいけない ID は無いので、写しは中身がそのまま同じになる。
        samples().forEachIndexed { sample, effect ->
            for (at in effect.clauses.indices) {
                val copied = effect.duplicateClause(at)
                assertEquals("sample $sample", copied.clauses[at], copied.clauses[at + 1])
                if (effect.clauses.all { c -> c.limits.all { it.clauseIndices.isEmpty() } }) {
                    assertEquals("sample $sample", effect.clauses[at], copied.clauses[at])
                }
            }
            owners(effect).forEach { owner ->
                val (actions, optional, linked) = effect.stepsOf(owner)
                for (at in actions.indices) {
                    val (copiedActions, copiedOptional, copiedLinked) = effect.duplicateStep(owner, at).stepsOf(owner)
                    assertEquals(actions[at], copiedActions[at])
                    assertEquals(actions[at], copiedActions[at + 1])
                    // 元の処理の印は変わらない。
                    assertEquals(at in optional, at in copiedOptional)
                    assertEquals(at in linked, at in copiedLinked)
                }
            }
        }
    }

    /** 処理 i と j が同じまとまりか、とまとまりが任意か。並びの番号から求める。 */
    private fun grouping(actionsSize: Int, optional: List<Int>, linked: List<Int>): IntArray {
        val unitOf = IntArray(actionsSize)
        stepUnits(actionsSize, optional, linked).forEachIndexed { u, unit -> unit.indices.forEach { unitOf[it] = u } }
        return unitOf
    }

    private fun unitOptional(actionsSize: Int, optional: List<Int>, linked: List<Int>): List<Boolean> {
        val units = stepUnits(actionsSize, optional, linked)
        val unitOf = grouping(actionsSize, optional, linked)
        return List(actionsSize) { units[unitOf[it]].optional }
    }

    /**
     * 差し込み・削除・複製で、もとからある処理どうしのまとまり方と「任意／強制」が変わらないこと。
     * [kept] は (編集前の位置, 編集後の位置) の組。
     */
    private fun assertGroupingKept(
        before: Triple<List<Action>, List<Int>, List<Int>>,
        after: Triple<List<Action>, List<Int>, List<Int>>,
        kept: List<Pair<Int, Int>>,
        context: String
    ) {
        val g0 = grouping(before.first.size, before.second, before.third)
        val g1 = grouping(after.first.size, after.second, after.third)
        val o0 = unitOptional(before.first.size, before.second, before.third)
        val o1 = unitOptional(after.first.size, after.second, after.third)
        for ((b, a) in kept) {
            assertEquals("$context: 処理 $b の任意", o0[b], o1[a])
            for ((b2, a2) in kept) {
                assertEquals("$context: 処理 $b と $b2 のまとまり", g0[b] == g0[b2], g1[a] == g1[a2])
            }
        }
    }

    @Test
    fun `insert, remove and duplicate never regroup the other steps`() {
        samples().forEachIndexed { sample, effect ->
            owners(effect).forEach { owner ->
                val before = effect.stepsOf(owner)
                val size = before.first.size
                for (at in 0..size) {
                    val after = effect.insertStep(owner, at, DrawAction(PlayerRef.BOTH, 99)).stepsOf(owner)
                    val kept = (0 until size).map { it to if (it >= at) it + 1 else it }
                    assertGroupingKept(before, after, kept, "sample $sample $owner insert $at")
                }
                for (at in 0 until size) {
                    val after = effect.duplicateStep(owner, at).stepsOf(owner)
                    val kept = (0 until size).map { it to if (it > at) it + 1 else it }
                    assertGroupingKept(before, after, kept, "sample $sample $owner duplicate $at")
                }
                for (at in 0 until size) {
                    val after = effect.removeStep(owner, at).stepsOf(owner)
                    val kept = (0 until size).filter { it != at }.map { it to if (it > at) it - 1 else it }
                    assertGroupingKept(before, after, kept, "sample $sample $owner remove $at")
                }
            }
        }
    }

    // ---- 効果に ID を振った写し（何が何を指しているかを、番号ではなく ID で追う） ----

    /**
     * 効果の並びを ID で表した写し。編集の正解をこちらで計算して、実物と突き合わせる。
     * ID で持つので、差し込み・並べ替え・複製では「指している相手」が変わらないのが当たり前になる。
     */
    private class IdModel(effect: EffectText) {
        val ids = effect.clauses.indices.toMutableList()
        var next = effect.clauses.size
        /** 効果の ID → その効果の目印。 */
        val tag = effect.clauses.indices.associateWith { tagOf(effect.clauses[it]) }.toMutableMap()
        /** カード全体の制限: (目印, 指している効果の ID)。 */
        val cardLimits = effect.limits.map { it.times to it.clauseIndices.map { i -> ids[i] } }.toMutableList()
        /** 効果の ID → その効果の制限ごとの、指している効果の ID。 */
        val clauseRefs = effect.clauses.indices.associateWith { c ->
            effect.clauses[c].limits.map { l -> l.clauseIndices.map { ids[it] } }
        }.toMutableMap()

        fun insert(at: Int, clause: EffectClause) {
            val id = next++
            ids.add(at, id); tag[id] = tagOf(clause); clauseRefs[id] = clause.limits.map { emptyList() }
        }

        fun remove(at: Int) {
            val id = ids.removeAt(at)
            val kept = cardLimits.map { (t, refs) -> Triple(t, refs, refs.filter { it != id }) }
            cardLimits.clear()
            kept.forEach { (t, refs, left) -> if (!(refs.isNotEmpty() && left.isEmpty())) cardLimits += t to left }
            clauseRefs.keys.toList().forEach { key -> clauseRefs[key] = clauseRefs.getValue(key).map { r -> r.filter { it != id } } }
        }

        fun move(from: Int, to: Int) = ids.add(to, ids.removeAt(from))

        fun duplicate(at: Int) {
            val source = ids[at]
            val id = next++
            ids.add(at + 1, id); tag[id] = tag.getValue(source); clauseRefs[id] = clauseRefs.getValue(source)
        }

        fun check(effect: EffectText, context: String) {
            assertEquals("$context: 効果の並び", ids.map { tag[it] }, effect.clauses.map(::tagOf))
            assertEquals(
                "$context: カード全体の制限",
                cardLimits.toList(),
                effect.limits.map { it.times to it.clauseIndices.map { i -> ids[i] } }
            )
            effect.clauses.forEachIndexed { p, clause ->
                assertEquals(
                    "$context: 効果 $p の制限",
                    clauseRefs.getValue(ids[p]),
                    clause.limits.map { l -> l.clauseIndices.map { ids[it] } }
                )
            }
        }

        companion object {
            /** 効果の目印。編集で変わらない欄（カテゴリ指定の制限）に入れておく。 */
            fun tagOf(clause: EffectClause): String? =
                clause.limits.firstOrNull { it.categoryId?.startsWith("tag-") == true }?.categoryId
        }
    }

    /** ID で追えるように、効果と制限に目印を付ける。 */
    private fun tagged(effect: EffectText, seed: Long): EffectText = effect.copy(
        clauses = effect.clauses.mapIndexed { c, clause ->
            clause.copy(limits = clause.limits + UsageLimit(LimitScope.CATEGORY, categoryId = "tag-$seed-$c"))
        },
        limits = effect.limits.mapIndexed { k, limit -> limit.copy(times = 1000 + k) }
    )

    @Test
    fun `random edit sequences never leave a dangling reference and keep every reference on the same effect`() {
        var checkedSteps = 0
        samples().forEachIndexed { sample, original ->
            val r = Random(sample * 31L + 7)
            var effect = tagged(original, sample.toLong())
            val model = IdModel(effect)
            model.check(effect, "sample $sample start")
            repeat(r.nextInt(5, 25)) { round ->
                val n = effect.clauses.size
                val context = "sample $sample round $round"
                val op = r.nextInt(9)
                when {
                    op == 0 || n == 0 -> {
                        val at = r.nextInt(n + 1)
                        val fresh = EffectClause(
                            actions = listOf(DrawAction(PlayerRef.SELF, 500 + round)),
                            limits = listOf(UsageLimit(LimitScope.CATEGORY, categoryId = "tag-new-$sample-$round"))
                        )
                        effect = effect.insertClause(at, fresh); model.insert(at, fresh)
                    }

                    op == 1 -> {
                        val at = r.nextInt(n)
                        val (removed, undo) = effect.removeClauseWithUndo(at)
                        if (r.nextBoolean()) {
                            assertEquals("$context undo", effect, removed.restoreClause(undo))
                        } else {
                            effect = removed; model.remove(at)
                        }
                    }

                    op == 2 -> {
                        val from = r.nextInt(n); val to = r.nextInt(n)
                        effect = effect.moveClause(from, to); model.move(from, to)
                    }

                    op == 3 -> {
                        val at = r.nextInt(n)
                        effect = effect.duplicateClause(at); model.duplicate(at)
                    }

                    else -> {
                        // 処理の編集は効果番号の指定に触れない。
                        val owner = owners(effect).random(r)
                        val size = effect.stepsOf(owner).first.size
                        effect = when {
                            size == 0 || op == 4 -> effect.insertStep(owner, r.nextInt(size + 1), DrawAction(PlayerRef.BOTH, round))
                            op == 5 -> {
                                val (removed, undo) = effect.removeStepWithUndo(owner, r.nextInt(size))
                                if (r.nextBoolean()) removed else removed.restoreStep(undo)
                            }
                            op == 6 -> effect.moveStep(owner, r.nextInt(size), r.nextInt(size))
                            else -> effect.duplicateStep(owner, r.nextInt(size))
                        }
                        checkedSteps++
                    }
                }
                assertNoDanglingReference(effect, context)
                model.check(effect, context)
            }
        }
        assertTrue("処理の編集も十分に試した", checkedSteps > 300)
    }

    @Test
    fun `the samples cover the interesting cases`() {
        // 乱数の作り方を変えたときに、試したつもりの場合が消えていないか。
        val all = samples()
        assertTrue(all.any { e -> e.limits.any { it.clauseIndices.size >= 2 } })
        assertTrue(all.any { e -> e.clauses.any { c -> c.limits.any { it.clauseIndices.isNotEmpty() } } })
        assertTrue(all.any { e -> e.clauses.any { 0 in it.linkedSteps } })
        assertTrue(all.any { e -> e.clauses.any { c -> c.branches.any { it.linkedSteps.isNotEmpty() } } })
        assertNotEquals(0, starters.size)
    }

    // =======================================================================
    // 同じ意味かどうか（ダイアログを開いて何も変えずに「決定」したときに、カードを書き換えないため）
    // =======================================================================

    @Test
    fun `a fixed number written either way has the same meaning`() {
        assertTrue(DrawAction(PlayerRef.SELF, 2).sameMeaningAs(DrawAction(PlayerRef.SELF, 1, FixedValue(2))))
        assertTrue(ModifyStatAction(CardScope(), StatKind.ATK, 800).sameMeaningAs(ModifyStatAction(CardScope(), StatKind.ATK, 0, FixedValue(800))))
        assertTrue(RecoverAction(PlayerRef.SELF, 500).sameMeaningAs(RecoverAction(PlayerRef.SELF, amountValue = FixedValue(500))))
        assertTrue(PayLifeCost(500).sameMeaningAs(PayLifeCost(0, FixedValue(500))))
        // 対象の枚数（CardScope の count / countSpec）も、入れ子の中でも同じ。
        val inner = DestroyAction(CardScope(count = 2))
        val innerSpec = DestroyAction(CardScope(count = 1, countSpec = FixedValue(2)))
        assertTrue(inner.sameMeaningAs(innerSpec))
        assertTrue(
            GrantEffectAction(CardScope(), EffectClause(actions = listOf(inner)))
                .sameMeaningAs(GrantEffectAction(CardScope(), EffectClause(actions = listOf(innerSpec))))
        )
        assertTrue(
            CardExistsCondition(CardScope(count = 3)).sameMeaningAs(CardExistsCondition(CardScope(countSpec = FixedValue(3))))
        )
    }

    @Test
    fun `different numbers, kinds or value types are different meanings`() {
        assertFalse(DrawAction(PlayerRef.SELF, 2).sameMeaningAs(DrawAction(PlayerRef.SELF, 3)))
        assertFalse(DrawAction(PlayerRef.SELF, 2).sameMeaningAs(DrawAction(PlayerRef.SELF, 2, AffectedCountValue())))
        assertFalse(DrawAction(PlayerRef.SELF, 2).sameMeaningAs(DrawAction(PlayerRef.OPPONENT, 2)))
        // 手札を「捨てる」と「墓地へ送る」は文も扱いも違う。
        assertFalse(
            DiscardCost(1).sameMeaningAs(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)))
        )
        assertFalse(CardExistsCondition(CardScope(count = 3)).sameMeaningAs(CardExistsCondition(CardScope(count = 3), negate = true)))
    }
}
