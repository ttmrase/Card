package com.cardforge.data

import androidx.compose.ui.graphics.Color
import com.cardforge.RgCardGen
import com.cardforge.RgConfig
import com.cardforge.model.*
import com.cardforge.rgPlay
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.anchorKeys
import com.cardforge.ui.annotateEffectText
import com.cardforge.ui.clauseLines
import com.cardforge.ui.decodeCardDraft
import com.cardforge.ui.encodeCardDraft
import com.cardforge.ui.hasPlaceFor
import com.cardforge.ui.jumpPlan
import com.cardforge.ui.stepRowTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * よその人の文から取り込んだ、読めるが意地の悪い効果（範囲の外の番号・とても大きい数・負の数・深い入れ子・
 * どこにも無い属性やトークン・長い文字・たくさんの効果番号・乱数で作った確かめていない効果）が、
 * 編集画面の計算・確かめ・文の組み立て（EffectTextView の色付けも）・デュエルのどれも落とさないこと。
 *
 * 効果は全部、書き出した文から取り込みの下見（planEffectImport）を通して取り込んだもの（画面に届くのと同じ形）。
 */
class EffectImportHostileTest {

    private val base = RgCardGen.base()
    private val master = base.master

    private fun clause(vararg actions: Action) = EffectClause(actions = actions.toList())

    /** 意地の悪い効果。どれも JSON にでき、読める。 */
    private fun hostile(): List<EffectPreset> {
        val list = mutableListOf<EffectText>()
        // 範囲の外・負・重なった効果番号、0回・負・とても多い回数の制限。
        list += EffectText(
            limits = listOf(UsageLimit(times = 0, clauseIndices = listOf(999, -1, 0, 0)), UsageLimit(times = Int.MAX_VALUE), UsageLimit(times = -5)),
            clauses = listOf(
                EffectClause(
                    actions = listOf(DrawAction(PlayerRef.SELF, 1), DamageAction(PlayerRef.OPPONENT, 100)),
                    optionalSteps = listOf(-3, 50, 0, 1, 1),
                    linkedSteps = listOf(0, 7, -1),
                    limits = listOf(UsageLimit(clauseIndices = List(100) { it - 50 }))
                )
            )
        )
        // とても大きい数・負の数・Int の端。
        list += EffectText(
            clauses = listOf(
                clause(
                    DamageAction(PlayerRef.OPPONENT, Int.MAX_VALUE),
                    RecoverAction(PlayerRef.SELF, Int.MIN_VALUE),
                    DrawAction(PlayerRef.BOTH, 1_000_000_000),
                    DestroyAction(CardScope(count = Int.MAX_VALUE, selection = SelectionMode.ALL)),
                    BanishAction(CardScope(count = -7, who = PlayerRef.BOTH)),
                    ModifyStatAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), StatKind.ATK, Int.MIN_VALUE),
                    CreateTokenAction(tokenCardId = "tok-plain", count = Int.MAX_VALUE),
                    AddCounterAction(CardScope(who = PlayerRef.SELF), counterId = "ctr-a", amount = Int.MAX_VALUE)
                )
            )
        )
        // 深い「〜ではない」「または」（取り込める深さの限りまで）。
        val deepNot = (1..80).fold<Int, CardFilter>(KindFilter(CardKind.MONSTER)) { inner, _ -> NotFilter(inner) }
        val deepAny = (1..38).fold<Int, CardFilter>(LevelFilter(Cmp.LE, 4)) { inner, _ -> AnyFilter(listOf(inner, AtkFilter(Cmp.GE, 0))) }
        list += EffectText(clauses = listOf(clause(DestroyAction(CardScope(filters = listOf(deepNot)))), clause(ToHandAction(CardScope(filters = listOf(deepAny))))))
        // どこにも無い属性・種族・カテゴリ・カウンター・トークン、トークンでないカードを出すトークン。
        list += EffectText(
            conditions = listOf(),
            limits = listOf(UsageLimit(scope = LimitScope.CATEGORY, categoryId = "cat-nowhere")),
            clauses = listOf(
                clause(
                    DestroyAction(CardScope(filters = listOf(AttributeFilter("attr-nowhere"), RaceFilter("race-nowhere"), CategoryFilter("cat-nowhere")))),
                    AddCounterAction(CardScope(who = PlayerRef.SELF), counterId = "ctr-nowhere"),
                    CreateTokenAction(tokenCardId = "no-such-card"),
                    CreateTokenAction(tokenCardId = base.cards.first { !it.isToken }.id),
                    CreateTokenAction(tokenCardId = null)
                )
            )
        )
        // 長い名前の条件。
        list += EffectText(clauses = listOf(clause(ToHandAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(NameFilter("竜".repeat(20_000))))))))
        // 効果番号がたくさん（丸数字の後ろも）。
        list += EffectText(clauses = List(60) { clause(DrawAction(PlayerRef.SELF, 1)) }, limits = listOf(UsageLimit(clauseIndices = (0 until 60).toList())))
        // 場合分けがたくさん、空の場合分け、ほかの種類の発動タイプ・発動後・割り込み。
        list += EffectText(
            locations = ActivationLocation.entries,
            afterActivation = AfterActivation.entries.last(),
            noResponseFrom = PlayerRef.BOTH,
            clauses = listOf(
                EffectClause(
                    mode = ActivationMode.CONTINUOUS,
                    costs = listOf(PayLifeCost(Int.MAX_VALUE)),
                    actions = listOf(ModifyStatAction(CardScope(who = PlayerRef.BOTH, selection = SelectionMode.ALL), StatKind.DEF, 999_999_999)),
                    branches = List(30) { EffectBranch(actions = if (it % 3 == 0) emptyList() else listOf(DrawAction(PlayerRef.SELF, it))) },
                    branchMode = BranchMode.entries.last(),
                    quick = true
                ),
                EffectClause(mode = ActivationMode.ON_ACTIVATION, actions = listOf(DrawAction(PlayerRef.SELF, 1)), afterActivation = AfterActivation.entries.first()),
                EffectClause(mode = ActivationMode.MANDATORY, actions = listOf(DrawAction(PlayerRef.OPPONENT, 1)))
            )
        )
        // 効果を与える効果の中に、効果を与える効果（何重にも）。
        val nested = (1..12).fold(clause(DrawAction(PlayerRef.SELF, 1))) { inner, _ ->
            clause(GrantEffectAction(CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL), inner))
        }
        list += EffectText(clauses = listOf(nested))
        // 乱数で作った、確かめていない効果（効果の型を全部使う。0・負・とても大きい数も混ざる）。
        for (seed in 1L..60L) {
            val gen = RgCardGen(seed * 7919, master, base.cards.filter { it.isToken }.map { it.id })
            CardKind.entries.forEach { kind -> list += gen.effect(kind) }
        }
        return list.mapIndexed { i, e -> EffectPreset("h$i", "意地悪$i", e) }
    }

    /** 書き出した文から、下見を通して取り込んだ効果（画面に届く形）。 */
    private fun imported(presets: List<EffectPreset>): Pair<EffectImportPlan, Library> {
        val text = exportEffectsText(base, presets)
        val plan = planEffectImport(Library(master = master, cards = base.cards), readEffectFile(text).getOrThrow())
        val merged = mergeEffectImport(plan.base, plan).library
        return plan to merged
    }

    @Test
    fun `hostile imported effects never make the editor, validation or text throw`() {
        val presets = hostile()
        val (plan, library) = imported(presets)
        assertEquals(presets.size, plan.effects.size)
        val after = plan.masterAfter
        val starters = base.cards.filter { !it.isToken }.take(3)
        for (item in plan.effects) {
            val effect = item.incoming.effect
            val label = item.incoming.name
            try {
                // 下見に付いた確かめの文。
                item.checks.forEach { it.text }
                item.appendProblems.forEach { it.text }
                item.statusText
                for (kind in CardKind.entries) {
                    val card = CardDef(id = "hostile-card", name = label, kind = kind, effect = effect)
                    // 確かめ（保存ボタンと同じ）。
                    val issues = validateCard(card, after, library)
                    checkBeforeSave(card, library)
                    // 文の組み立てと、カードの文の色付け（EffectTextView が使う）。
                    val text = EffectTextRenderer.render(card, after)
                    EffectTextRenderer.renderGenerated(card, after)
                    EffectTextRenderer.summary(card, after)
                    annotateEffectText(text, Color.Red, Color.Yellow, Color.Gray, Color.White)
                    plan.render(item, kind)
                    textFingerprint(card, after)
                    isTextOverrideStale(card.copy(textOverride = "x", textOverrideBasis = "y"), after)
                    cardSearchText(card, after)
                    // 編集画面の計算（効果ごとの文、処理の行、問題の場所への飛び先、下書きの保存）。
                    clauseLines(card, after)
                    effect.clauses.forEach { c ->
                        stepRowTexts(c.actions, c.optionalSteps, c.linkedSteps, after)
                        c.branches.forEach { b -> stepRowTexts(b.actions, b.optionalSteps, b.linkedSteps, after) }
                    }
                    issues.forEach { issue ->
                        jumpPlan(issue.target)
                        anchorKeys(issue.target)
                        when (val t = issue.target) {
                            is IssueTarget.Clause -> effect.clauses.getOrNull(t.clause)?.hasPlaceFor(t)
                            is IssueTarget.Common -> effect.hasPlaceFor(t)
                            else -> Unit
                        }
                    }
                    assertEquals(card, decodeCardDraft(encodeCardDraft(card)!!))
                    // 「効果を追加」「保存した効果で置き換える」。
                    starters.forEach { starter ->
                        starter.copy(kind = kind).issueAfterAppending(effect, after, library)
                        val appended = (starter.effect ?: EffectText()).appendingPreset(effect, kind)
                        EffectTextRenderer.renderGenerated(starter.copy(effect = appended), after)
                        validateCard(starter.copy(effect = appended), after, library)
                    }
                }
                // 効果の編集の操作（効果番号・処理の足し引き・並べ替え・複製・元に戻す）。
                if (effect.clauses.isNotEmpty()) {
                    val last = effect.clauses.lastIndex
                    effect.insertClause(0).removeClause(0)
                    effect.moveClause(0, last).moveClause(last, 0)
                    effect.duplicateClause(last)
                    val (removed, undo) = effect.removeClauseWithUndo(0)
                    assertEquals(label, effect, removed.restoreClause(undo))
                    effect.clauses.forEachIndexed { ci, c ->
                        c.actions.indices.forEach { si -> effect.removeStep(StepOwner(ci), si) }
                        if (c.actions.isNotEmpty()) effect.duplicateStep(StepOwner(ci), 0).moveStep(StepOwner(ci), 0, c.actions.size)
                        c.branches.forEachIndexed { bi, b -> b.actions.indices.forEach { si -> effect.removeStep(StepOwner(ci, bi), si) } }
                    }
                }
            } catch (t: Throwable) {
                throw AssertionError("「$label」で ${t::class.simpleName}: ${t.message}", t)
            }
        }
        // 属性などの使われ方の一覧（保存した効果も数える）。
        MasterKind.entries.forEach { library.masterUsage(it).forEach { u -> u.label; u.deletionLines } }
    }

    @Test(timeout = 240_000)
    fun `hostile imported effects never make a duel throw`() {
        val presets = hostile()
        val (plan, library) = imported(presets)
        // 効果ごとに、3つの種類のカードを作る（確かめで止まるカードも、あえて入れる）。
        val cards = plan.effects.flatMap { item ->
            CardKind.entries.map { kind ->
                CardDef(
                    id = "hx-${item.index}-${kind.name}", name = "意地悪${item.index}${kind.label}", kind = kind,
                    level = 4, atk = 1000, def = 1000, effect = item.incoming.effect
                )
            }
        }
        val lib = library.copy(cards = base.cards + cards)
        val starters = base.cards.filter { !it.isToken }
        val problems = mutableListOf<String>()
        // 手で作った意地悪（はじめの8つ × 3種類）は毎回両方のデッキに入れ、乱数の効果は20枚ずつ分けて入れる。
        val handMade = cards.take(8 * CardKind.entries.size)
        val generated = cards.drop(handMade.size)
        var actions = 0
        var turns = 0
        generated.chunked(20).take(12).forEachIndexed { game, chunk ->
            val rng = kotlin.random.Random(game)
            fun deck(name: String, own: List<CardDef>) = Deck(
                "deck-$name", name,
                (own.map { it.id } + List((30 - own.size).coerceAtLeast(0)) { starters[rng.nextInt(starters.size)].id }).shuffled(rng)
            )
            val a = deck("A$game", handMade.shuffled(rng).take(12) + chunk.take(10))
            val b = deck("B$game", handMade.shuffled(rng).take(12) + chunk.drop(10))
            val result = rgPlay(1000L + game, lib.copy(decks = listOf(a, b)), a, b, RgConfig(maxTurns = 14, aiIndex = if (game % 2 == 1) 1 else null))
            result.violations.filter { it.kind == "exception" }.forEach { problems += "game $game: ${it.detail.take(500)}" }
            actions += result.actions
            turns += result.turns
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        // 本当に戦っている（すぐに終わっていない）こと。
        assertTrue("turns=$turns actions=$actions", turns >= 24 && actions >= 100)
    }
}
