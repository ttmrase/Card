package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 保存した効果を「効果を追加」で足す（model/PresetAppend.kt。カード編集画面の保存した効果のダイアログが使う）。
 *
 * 保存した効果は、プレイヤーがどのカードの効果からでも作れる。ここでは初期データの20枚の効果全部と、
 * 共通の指定をいろいろ持たせた乱数の効果を、保存した効果として使う。
 */
class PresetAppendTest {

    private val seed = DefaultData.seed()
    private val master = seed.master
    private val withEffect = seed.cards.filter { it.effect != null && !it.effect!!.isEmpty }

    /** 文の中の、埋められていない所・空の所。無ければ空。 */
    private fun textProblems(text: String): List<String> {
        val found = mutableListOf<String>()
        if (text.isEmpty()) return found // 効果の無いカード（通常モンスター）
        if ("未設定" in text) found += "「未設定」がある"
        if ("－" in text) found += "名前の無い項目「－」がある"
        if ("「」" in text) found += "空の「」がある"
        listOf("：。", "、、", "、。", "。。", "⇒ 。", "／ ／").forEach { if (it in text) found += "「$it」がある" }
        text.lines().forEachIndexed { i, line ->
            if (line.isBlank()) found += "${i + 1}行目が空"
            // 【任意】【強制】【誘発即時】は、それだけで意味のある印。ほかの【】は後ろに中身が要る。
            Regex("【([^】]*)】(?=$| ／ | ⇒ |、|。)").findAll(line)
                .filterNot { it.groupValues[1] in setOf("任意", "強制", "誘発即時") }
                .forEach { found += "${i + 1}行目に中身の無い${it.value}: $line" }
            if (Regex("[①-⑳]：(?=$|。| ⇒ )").containsMatchIn(line)) found += "${i + 1}行目に中身の無い効果番号: $line"
            if (line.endsWith(" ⇒ ") || line.endsWith("⇒")) found += "${i + 1}行目が ⇒ で終わる: $line"
        }
        return found
    }

    private fun blocking(card: CardDef, library: Library = seed): List<CardIssue> =
        validateCard(card, master, library).filter { it.blocksSaving }

    /** 足した効果 [j] が、保存した効果の [i] と同じ意味か。足す先 [target] の共通の指定は、全ての効果に掛かる決まり。 */
    private fun assertSameMeaning(label: String, target: EffectText, preset: EffectText, i: Int, appended: EffectText, j: Int, kind: CardKind) {
        val a = appended.clauses[j]
        val p = preset.clauses[i]
        assertEquals("$label 処理", p.actions, a.actions)
        assertEquals("$label 場合分け", p.branches, a.branches)
        assertEquals("$label 任意", p.optionalSteps, a.optionalSteps)
        assertEquals("$label 一体", p.linkedSteps, a.linkedSteps)
        assertEquals("$label 発動タイプ", p.mode, a.mode)
        assertEquals("$label 誘発即時", p.quick, a.quick)
        assertEquals(
            "$label 場所",
            preset.locationsFor(i).ifEmpty { listOf(ActivationLocation.FIELD) },
            appended.locationsFor(j).ifEmpty { listOf(ActivationLocation.FIELD) }
        )
        assertEquals("$label 条件", target.conditions + preset.conditionsFor(i), appended.conditionsFor(j))
        assertEquals("$label コスト", target.costs + preset.costsFor(i), appended.costsFor(j))
        assertEquals("$label 縛り", target.playLocks + preset.playLocksFor(i), appended.playLocksFor(j))
        assertEquals("$label 割り込み", preset.noResponseFor(i) ?: target.noResponseFrom, appended.noResponseFor(j))
        assertEquals("$label 発動後", preset.afterActivationFor(i, kind), appended.afterActivationFor(j, kind))
        assertEquals("$label 効果ごとの制限", preset.clauseLimitsFor(i).map { it.copy(clauseIndices = emptyList()) },
            appended.clauseLimitsFor(j).map { it.copy(clauseIndices = emptyList()) })
    }

    /** 保存した効果のカード全体の発動回数の制限が、足した効果に同じように掛かるか（足す先の効果には掛からない）。 */
    private fun assertLimitsMoved(label: String, target: EffectText, preset: EffectText, appended: EffectText, newIndexOf: Map<Int, Int>) {
        assertEquals("$label 足す先の制限はそのまま", target.limits, appended.limits.take(target.limits.size))
        val moved = appended.limits.drop(target.limits.size)
        val expected = preset.limits.mapNotNull { limit ->
            val covered = preset.clauses.indices.filter { limit.coversClause(it) }.mapNotNull { newIndexOf[it] }
            if (covered.isEmpty()) null else limit to covered
        }
        assertEquals("$label 移した制限の数", expected.size, moved.size)
        expected.zip(moved).forEach { (pair, limit) ->
            val (original, covered) = pair
            assertEquals("$label 制限の中身", original.copy(clauseIndices = emptyList()), limit.copy(clauseIndices = emptyList()))
            assertEquals("$label 制限が掛かる効果", covered.toSet(), appended.clauses.indices.filter { limit.coversClause(it) }.toSet())
        }
    }

    @Test
    fun `the starter cards read cleanly, so the text check below means something`() {
        seed.cards.forEach { card ->
            assertEquals(card.name, emptyList<String>(), textProblems(EffectTextRenderer.renderGenerated(card, master)))
            assertEquals(card.name, emptyList<CardIssue>(), blocking(card))
        }
        // 見張りが本当に見つけること。
        assertTrue(textProblems("①：【条件】 ⇒ カードを1枚ドローする。").isNotEmpty())
        assertTrue(textProblems("①：（効果が未設定）").isNotEmpty())
        assertTrue(textProblems("②：。").isNotEmpty())
    }

    @Test
    fun `every starter effect added as a preset keeps its meaning, saves and reads cleanly`() {
        var checked = 0
        withEffect.forEach { source ->
            val preset = source.effect!!
            val targets = seed.cards.filter { it.kind == source.kind } +
                CardDef(id = "blank-${source.kind}", name = "新しいカード", kind = source.kind)
            targets.forEach { target ->
                val label = "「${source.name}」を「${target.name}」に足す"
                val before = target.effect ?: EffectText()
                val appended = before.appendingPreset(preset, target.kind)
                val card = target.copy(effect = appended)
                val kept = preset.clauses.indices.filter { preset.clauses[it].hasWork }
                assertEquals("$label 足す先の効果", before.clauses, appended.clauses.take(before.clauses.size))
                assertEquals("$label 効果の数", before.clauses.size + kept.size, appended.clauses.size)
                val newIndexOf = kept.withIndex().associate { (k, i) -> i to before.clauses.size + k }
                kept.forEach { i -> assertSameMeaning("$label ${i + 1}つ目", before, preset, i, appended, newIndexOf.getValue(i), target.kind) }
                assertLimitsMoved(label, before, preset, appended, newIndexOf)
                val library = seed.copy(cards = seed.cards.map { if (it.id == card.id) card else it })
                assertEquals("$label 保存を止める確認", emptyList<CardIssue>(), blocking(card, library))
                assertNull("$label 足すと困ること", target.issueAfterAppending(preset, master, library))
                assertEquals("$label の文", emptyList<String>(), textProblems(EffectTextRenderer.renderGenerated(card, master)))
                checked++
            }
        }
        assertTrue(checked > 100)
    }

    @Test
    fun `the common part of a preset is no longer thrown away`() {
        // 「1ターンに1度、ライフを1000払い、自分の墓地にモンスターがいれば」発動する、手札で使う効果。
        val preset = EffectText(
            locations = listOf(ActivationLocation.HAND),
            conditions = listOf(CardExistsCondition(CardScope(PlayerRef.SELF, ZoneType.GRAVEYARD, listOf(KindFilter(CardKind.MONSTER))))),
            costs = listOf(PayLifeCost(1000)),
            limits = listOf(UsageLimit(LimitScope.SAME_NAME, 1)),
            playLocks = listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, listOf(KindFilter(CardKind.MONSTER)))),
            noResponseFrom = PlayerRef.OPPONENT,
            clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, count = 2))))
        )
        val target = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, amount = 500)))))
        val appended = target.appendingPreset(preset, CardKind.MONSTER)
        val added = appended.clauses[1]
        assertEquals(listOf(ActivationLocation.HAND), added.locations)
        assertEquals(preset.conditions, added.conditions)
        assertEquals(preset.costs, added.costs)
        assertEquals(preset.playLocks, added.playLocks)
        assertEquals(PlayerRef.OPPONENT, added.noResponseFrom)
        // 「同名カードは1ターンに1度」は、足した②にだけ掛かる（①には掛けない）。
        assertEquals(listOf(UsageLimit(LimitScope.SAME_NAME, 1, clauseIndices = listOf(1))), appended.limits)
        // 足す先の①はそのまま。
        assertEquals(target.clauses[0], appended.clauses[0])
        val text = EffectTextRenderer.renderGenerated(CardDef(id = "x", name = "X", kind = CardKind.MONSTER, effect = appended), MasterData())
        assertTrue(text, "1000" in text && "②" in text)
    }

    @Test
    fun `empty effects of a preset are not added and limits follow the effects that are`() {
        val preset = EffectText(
            clauses = listOf(
                EffectClause(), // 作りかけ
                EffectClause(actions = listOf(DrawAction(PlayerRef.SELF))),
                EffectClause(actions = listOf(RecoverAction(PlayerRef.SELF, amount = 500)))
            ),
            limits = listOf(
                UsageLimit(times = 1, clauseIndices = listOf(0)),        // 作りかけだけ → 足さない
                UsageLimit(times = 2, clauseIndices = listOf(2, 1)),     // 並びはそのまま、番号だけ付け替える
                UsageLimit(times = 3, clauseIndices = listOf(7))         // 無い効果 → 足さない
            )
        )
        val target = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, amount = 100)))))
        val appended = target.appendingPreset(preset, CardKind.SPELL)
        assertEquals(3, appended.clauses.size)
        assertEquals(listOf(UsageLimit(times = 2, clauseIndices = listOf(2, 1))), appended.limits)
        // 処理の無い効果だけの保存した効果は、何も足さない。
        assertTrue(target.appendingPreset(EffectText(clauses = listOf(EffectClause())), CardKind.SPELL) === target)
    }

    @Test
    fun `a target's common location or after-activation does not silently take over the added effect`() {
        val preset = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF)))))
        val target = EffectText(
            locations = listOf(ActivationLocation.GRAVEYARD),
            afterActivation = AfterActivation.BANISH,
            clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, amount = 100))))
        )
        val appended = target.appendingPreset(preset, CardKind.SPELL)
        assertEquals(listOf(ActivationLocation.FIELD), appended.locationsFor(1))
        assertEquals(AfterActivation.TO_GRAVE, appended.afterActivationFor(1, CardKind.SPELL))
        // 足す先に共通の指定が無ければ、何も明記しない（文は以前と同じ）。
        val plain = EffectText(clauses = target.clauses).appendingPreset(preset, CardKind.SPELL)
        assertEquals(preset.clauses[0], plain.clauses[1])
    }

    @Test
    fun `a preset that cannot work on this kind of card is reported before it is added`() {
        // 魔法の「発動時」の効果は、モンスターでは処理されない（validateCard が保存を止める）。
        val spell = withEffect.first { card -> card.kind == CardKind.SPELL && card.effect!!.clauses.any { it.mode == ActivationMode.ON_ACTIVATION } }
        val monster = seed.cards.first { it.kind == CardKind.MONSTER }
        val issue = monster.issueAfterAppending(spell.effect!!, master, seed)
        assertNotNull(issue)
        assertTrue(issue!!.text, issue.blocksSaving)
        assertNull(seed.cards.first { it.kind == CardKind.SPELL }.issueAfterAppending(spell.effect!!, master, seed))
    }

    @Test
    fun `random presets with common parts keep their meaning on random cards`() {
        val r = Random(8)
        val gen = EffectGen(8)
        repeat(300) { n ->
            val base = gen.effect()
            val preset = base.copy(
                locations = if (r.nextBoolean()) emptyList() else ActivationLocation.entries.shuffled(r).take(r.nextInt(1, 3)),
                conditions = List(r.nextInt(0, 3)) { LifeCondition(PlayerRef.entries[r.nextInt(3)], Cmp.entries[r.nextInt(5)], 100 * it) },
                costs = List(r.nextInt(0, 3)) { PayLifeCost(100 * (it + 1)) },
                playLocks = List(r.nextInt(0, 2)) { PlayLock(kind = RestrictionKind.entries[r.nextInt(RestrictionKind.entries.size)]) },
                noResponseFrom = if (r.nextBoolean()) null else PlayerRef.entries[r.nextInt(3)],
                afterActivation = if (r.nextBoolean()) null else AfterActivation.entries[r.nextInt(AfterActivation.entries.size)]
            )
            val target = seed.cards[r.nextInt(seed.cards.size)]
            val before = target.effect ?: EffectText()
            val appended = before.appendingPreset(preset, target.kind)
            val kept = preset.clauses.indices.filter { preset.clauses[it].hasWork }
            val newIndexOf = kept.withIndex().associate { (k, i) -> i to before.clauses.size + k }
            assertEquals("#$n 足す先の効果", before.clauses, appended.clauses.take(before.clauses.size))
            assertEquals("#$n 効果の数", before.clauses.size + kept.size, appended.clauses.size)
            kept.forEach { i -> assertSameMeaning("#$n ${i + 1}つ目", before, preset, i, appended, newIndexOf.getValue(i), target.kind) }
            assertLimitsMoved("#$n", before, preset, appended, newIndexOf)
            // どの制限も、ある効果だけを名指しする。
            appended.limits.forEach { limit -> assertTrue("#$n $limit", limit.clauseIndices.all { it in appended.clauses.indices }) }
        }
    }
}
