package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 効果の編集（model/EffectEdits.kt）と、カードの文（text/EffectTextRenderer.kt）が食い違わないこと。
 *
 * どんな編集の並びのあとでも、文に出る効果番号は実在する効果だけを指し、消した効果の番号は残らない。
 * さらに【制限】の文が名指しする番号が、編集の前と同じ効果（目印で見分ける）の行を指していることを確かめる。
 */
class EffectTextAgreementTest {

    private val seed = DefaultData.seed()
    private val master = seed.master
    private val circled = "①②③④⑤⑥⑦⑧⑨⑩"

    /** 効果の目印。編集で触らない【条件】に入れ、文では「お互いのライフが7003以上である」と出る。 */
    private fun marker(id: Int) = LifeCondition(PlayerRef.BOTH, Cmp.GE, 7000 + id)
    private fun markerText(id: Int) = "お互いのライフが${7000 + id}以上である"

    /** 効果に目印を付け、処理が1つも無い効果には処理を1つ足す（処理の無い効果は文に出ないため）。 */
    private fun tagged(effect: EffectText, firstId: Int): EffectText = effect.copy(
        clauses = effect.clauses.mapIndexed { i, clause ->
            clause.copy(
                conditions = clause.conditions + marker(firstId + i),
                actions = clause.actions.ifEmpty { listOf(DrawAction(PlayerRef.SELF, 1)) }
            )
        }
    )

    /** 効果の並びを ID で表した写し。編集の正解をこちらで計算する。 */
    private class Model(size: Int, firstId: Int, limits: List<UsageLimit>) {
        val ids = MutableList(size) { firstId + it }
        /** 効果の ID → 目印の ID（複製は元と同じ目印になる）。 */
        val markerOf = ids.associateWith { it }.toMutableMap()
        var next = firstId + size
        /** カード全体の制限ごとの、指している効果の ID（並びは制限の並びのまま）。 */
        val limitRefs: MutableList<List<Int>> = limits.map { l -> l.clauseIndices.map { ids[it] } }.toMutableList()
    }

    private fun render(card: CardDef, effect: EffectText) =
        EffectTextRenderer.renderGenerated(card.copy(effect = effect, textOverride = null), master)

    private fun check(card: CardDef, effect: EffectText, model: Model, context: String) {
        val text = render(card, effect)
        val lines = text.lines()
        val n = effect.clauses.size

        // 文に出る効果番号は、全て実在する効果を指す。
        text.filter { it in circled }.forEach { ch ->
            assertTrue("$context: 「$ch」は無い効果（効果は $n 個）\n$text", circled.indexOf(ch) < n)
        }
        // 番号の行は、その位置の効果（目印で確かめる）を書いている。
        effect.clauses.forEachIndexed { p, clause ->
            if (!clause.hasWork) return@forEachIndexed
            val line = lines.firstOrNull { it.startsWith("${circled[p]}：") }
            assertTrue("$context: ${circled[p]} の行が無い\n$text", line != null)
            assertTrue("$context: ${circled[p]} の行が別の効果を書いている\n$text", line!!.contains(markerText(model.markerOf.getValue(model.ids[p]))))
        }
        // 【制限】の文が名指しする番号は、編集の前と同じ効果を指す。
        assertEquals("$context: 制限の数", model.limitRefs.size, effect.limits.size)
        model.limitRefs.forEachIndexed { k, refs ->
            if (refs.isEmpty()) return@forEachIndexed
            val expected = refs.map { model.ids.indexOf(it) }.sorted().joinToString("") { circled[it].toString() }
            val limitLine = lines.firstOrNull { it.startsWith("【制限】") }.orEmpty()
            assertTrue(
                "$context: 制限 $k は $expected を指すはず\n$text",
                listOf("はそれぞれ", "のうちいずれか", "は合わせて").any { limitLine.contains(expected + it) }
            )
        }
    }

    @Test
    fun `after any edit sequence the text names only existing effects and every limit still names the same effects`() {
        val bases: List<Pair<CardDef, EffectText>> =
            seed.cards.filter { it.effect != null }.map { it to it.effect!! } +
                (1..150L).map { s ->
                    // 番号の付いた制限を必ず持つ見本にする。
                    val e = EffectGen(s).effect()
                    val limits = if (e.clauses.isEmpty()) e.limits
                    else e.limits + UsageLimit(times = 2, clauseIndices = listOf(e.clauses.lastIndex))
                    CardDef("gen-$s", "見本$s", CardKind.SPELL) to e.copy(limits = limits)
                }
        var removals = 0
        var limitChecks = 0

        bases.forEachIndexed { sample, (card, base) ->
            val r = Random(sample * 17L + 3)
            var effect = tagged(base, firstId = 1)
            val model = Model(effect.clauses.size, 1, effect.limits)
            check(card, effect, model, "sample $sample start")

            repeat(r.nextInt(6, 20)) { round ->
                val n = effect.clauses.size
                val context = "sample $sample (${card.name}) round $round"
                val op = r.nextInt(7)
                when {
                    (op == 0 || n == 0) && n < 9 -> {
                        val at = r.nextInt(n + 1)
                        val id = model.next++
                        effect = effect.insertClause(at, EffectClause(conditions = listOf(marker(id)), actions = listOf(DrawAction(PlayerRef.SELF, 2))))
                        model.ids.add(at, id); model.markerOf[id] = id
                    }

                    op == 1 && n > 0 -> {
                        val at = r.nextInt(n)
                        val lastNumber = circled[n - 1]
                        effect = effect.removeClause(at)
                        val removed = model.ids.removeAt(at)
                        val kept = model.limitRefs.map { refs -> refs to refs.filter { it != removed } }
                        model.limitRefs.clear()
                        kept.forEach { (refs, left) -> if (!(refs.isNotEmpty() && left.isEmpty())) model.limitRefs += left }
                        // 消したあとは、最後の番号（効果の数が1つ減った分）がどこにも残らない。
                        val text = render(card, effect)
                        assertFalse("$context: 消した効果の番号 $lastNumber が残っている\n$text", text.contains(lastNumber))
                        removals++
                    }

                    op == 2 && n > 1 -> {
                        val from = r.nextInt(n); val to = r.nextInt(n)
                        effect = effect.moveClause(from, to)
                        model.ids.add(to, model.ids.removeAt(from))
                    }

                    op == 3 && n in 1..8 -> {
                        val at = r.nextInt(n)
                        effect = effect.duplicateClause(at)
                        val id = model.next++
                        model.markerOf[id] = model.markerOf.getValue(model.ids[at])
                        model.ids.add(at + 1, id)
                    }

                    n > 0 -> {
                        // 処理の編集。効果が文から消えないよう、処理は1つ以上残す。
                        val c = r.nextInt(n)
                        val size = effect.clauses[c].actions.size
                        val owner = StepOwner(c)
                        effect = when (r.nextInt(4)) {
                            0 -> effect.insertStep(owner, r.nextInt(size + 1), DamageAction(PlayerRef.OPPONENT, 300))
                            1 -> if (size > 1) effect.removeStep(owner, r.nextInt(size)) else effect
                            2 -> effect.moveStep(owner, r.nextInt(size), r.nextInt(size))
                            else -> effect.duplicateStep(owner, r.nextInt(size))
                        }
                    }
                }
                check(card, effect, model, context)
                limitChecks += model.limitRefs.count { it.isNotEmpty() }
            }
        }
        assertTrue("効果の削除を十分に試した ($removals)", removals > 150)
        assertTrue("番号付きの制限を十分に確かめた ($limitChecks)", limitChecks > 500)
    }

    @Test
    fun `removing the only effect a limit names leaves no number of it in the text`() {
        // 以前は「③は1ターンに1度」の③を消すと「このカードは1ターンに1度」に化けていた。
        val effect = EffectText(
            limits = listOf(UsageLimit(LimitScope.SAME_NAME, clauseIndices = listOf(2))),
            clauses = List(3) { EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, it + 1))) }
        )
        val card = CardDef("x", "x", CardKind.SPELL)
        assertTrue(render(card, effect).contains("③は合わせて同名カードを含めて1ターンに1度しか発動できない"))
        val text = render(card, effect.removeClause(2))
        assertFalse(text, text.contains("③"))
        assertFalse(text, text.contains("【制限】"))
    }
}
