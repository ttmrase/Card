package com.cardforge.model

// ---------------------------------------------------------------------------
// 決して満たされない【条件】を見つける（validateCard の一部）。
//
// b9 の自己対戦で一度も働かなかった効果（「逆向きの一覧」）を調べて、エンジンの決まりから「どんな盤面でも
// 満たされない」と言い切れた3つの書き方だけを注意する（調べ方と、言い切れなかったものの理由は
// plan/handoff/b10-validation-2.md の 2.）。
// - 「〜した場合」が、種類の違う出来事どうし「かつ」で並んでいる（1つの出来事の種類は1つ）。
// - 魔法・罠カードの「このカードが召喚・特殊召喚された／攻撃宣言した／攻撃対象になった場合」（魔法・罠は
//   召喚されず、モンスターゾーンにも置かれない）。
// - 数が0より小さい・ゾーンの数より多い、を求める【条件】（カウンターの数・カードの枚数）。
// どれも保存は止めない（前から保存してあるカードも、そのまま読み込めて保存できる）。
// ---------------------------------------------------------------------------

/** [card] の効果 [effect] の、決して満たされない【条件】を [issues] に足す。[validateCard] から呼ぶ。 */
internal class NeverHappensChecker(
    private val card: CardDef,
    private val effect: EffectText,
    private val issues: MutableList<CardIssue>
) {
    private fun warn(target: IssueTarget, code: IssueCode, message: String, effectNeverRuns: Boolean, inGranted: Boolean = false) {
        issues += CardIssue(IssueSeverity.WARNING, target, message, code, effectNeverRuns, inGranted)
    }

    private enum class Place { COMMON, CLAUSE, BRANCH, GRANTED }

    fun run() {
        // 共通の【条件】は、全ての効果とカードの発動に掛かる。
        effect.conditions.forEachIndexed { i, condition ->
            checkCondition(condition, IssueTarget.Common(EffectPart.CONDITION, i), Place.COMMON, mode = null)
        }
        commonEventsConflict()
        effect.clauses.forEachIndexed { index, clause ->
            if (!clause.hasWork) return@forEachIndexed
            clause.conditions.forEachIndexed { i, condition ->
                checkCondition(condition, IssueTarget.Clause(index, EffectPart.CONDITION, i), Place.CLAUSE, clause.mode)
            }
            if (clause.mode.isStandalone) eventsConflict(index, clause)
            clause.branches.forEachIndexed { b, branch ->
                branch.conditions.forEachIndexed { i, condition ->
                    checkCondition(condition, IssueTarget.Clause(index, EffectPart.CONDITION, i, b), Place.BRANCH, clause.mode)
                }
            }
            if (clause.mode.isContinuous) {
                clause.actions.forEachIndexed { i, action ->
                    if (action is GrantEffectAction) checkGranted(action.granted, IssueTarget.Clause(index, EffectPart.STEP, i))
                }
            }
        }
    }

    /** 与える効果の【条件】。受け取ったカードの効果として、同じ決まりで見る（自分自身の出来事は、受け取ったカードで決まるので見ない）。 */
    private fun checkGranted(given: EffectClause, target: IssueTarget) {
        if (!given.hasWork || given.actions.any { it is GrantEffectAction }) return
        given.conditions.forEach { checkState(it, target, Place.GRANTED, given.mode, nested = false) }
        if (given.mode.isStandalone) {
            conflict(given.conditions)?.let { (a, b) ->
                warn(
                    target, IssueCode.EVENTS_NEVER_TOGETHER,
                    "与える効果の【条件】：" + conflictText(a, b) + "与える効果は決して発動しません。" + conflictFix(a, b),
                    effectNeverRuns = true, inGranted = true
                )
            }
        }
    }

    // ---- 魔法・罠の「このカードが召喚された・攻撃した」と、数の【条件】 -----------------------------------------

    private fun checkCondition(condition: Condition, target: IssueTarget, place: Place, mode: ActivationMode?, nested: Boolean = false) {
        when (condition) {
            is AnyOfCondition -> condition.conditions.forEach { checkCondition(it, target, place, mode, nested = true) }
            is EventCondition -> checkSelfEvent(condition, target, place, mode, nested)
            else -> checkState(condition, target, place, mode, nested)
        }
    }

    /**
     * 魔法・罠カード自身の召喚・攻撃の出来事。召喚・特殊召喚できるのはモンスターだけ（GameEngine canNormalSummon・
     * canBeSpecialSummoned・素材召喚の候補）、攻撃する・攻撃されるのはモンスターゾーンのモンスターだけで、魔法・罠は
     * モンスターゾーンに置かれない。「このカードが」の出来事は、そのカード自身にしか当てはまらない（matchesEvent）。
     * 永続の効果・発動時の効果の「〜した場合」は、ほかの注意（保存できない問題・発動時）が言うので見ない。
     */
    private fun checkSelfEvent(condition: EventCondition, target: IssueTarget, place: Place, mode: ActivationMode?, nested: Boolean) {
        if (!condition.selfOnly || condition.window != EventWindow.IMMEDIATE || card.kind == CardKind.MONSTER) return
        if (place == Place.BRANCH || place == Place.GRANTED) return
        if (mode != null && !mode.isStandalone) return
        val why = when (condition.event) {
            GameEventType.SUMMONED, GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED ->
                "${card.kind.label}カードは召喚・特殊召喚されないので"
            GameEventType.ATTACK_DECLARED, GameEventType.ATTACK_TARGETED ->
                "${card.kind.label}カードは攻撃せず、攻撃対象にもならないので"
            else -> return
        }
        val outcome = outcome(place, nested, ActivationMode.OPTIONAL)
        warn(
            target, IssueCode.SELF_EVENT_IMPOSSIBLE,
            "$why、「このカードが${condition.event.label}場合」は決して起きません。$outcome" +
                "ほかのカードのことなら「このカードが」のチェックを外し、そうでなければ出来事を選び直してください。",
            effectNeverRuns = !nested
        )
    }

    /**
     * 数を比べる【条件】が、ありえる数のどれでも満たされない。カウンターの数・カードの枚数は0より小さくならない。
     * モンスターゾーン・魔法・罠ゾーンは1人5つ（フィールドは10）なので、カードの枚数はそれより多くならない
     * （GameEngine conditionsMet・zoneCards。「お互い」は1人ずつ比べる）。
     */
    private fun checkState(condition: Condition, target: IssueTarget, place: Place, mode: ActivationMode?, nested: Boolean) {
        val why = when (condition) {
            is CounterCondition ->
                if (neverHolds(condition.cmp, condition.value, cap = null)) {
                    "カウンターの数は0より少なくならないので、「${condition.value}${condition.cmp.label}」は決して満たされません。"
                } else null
            is ZoneCountCondition -> {
                val cap = when (condition.zone) {
                    ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> DeckRules.ZONE_COUNT
                    ZoneType.FIELD -> DeckRules.ZONE_COUNT * 2
                    else -> null
                }
                val what = "「${condition.zone.label}のカードが${condition.value}枚${condition.cmp.label}」"
                when {
                    !neverHolds(condition.cmp, condition.value, cap) -> null
                    neverHolds(condition.cmp, condition.value, cap = null) ->
                        "カードの枚数は0より少なくならないので、${what}は決して満たされません。"
                    condition.zone == ZoneType.FIELD ->
                        "フィールドに置けるカードは1人${cap}枚まで（モンスターゾーン${DeckRules.ZONE_COUNT}つと魔法・罠ゾーン" +
                            "${DeckRules.ZONE_COUNT}つ）なので、${what}は決して満たされません。"
                    else -> "${condition.zone.label}は1人${cap}つなので、${what}は決して満たされません。"
                }
            }
            else -> null
        } ?: return
        val head = if (place == Place.GRANTED) "与える効果の【条件】：" else ""
        warn(
            target, IssueCode.CONDITION_NEVER_MET,
            head + why + outcome(place, nested, mode) + "数か比べ方を選び直してください。",
            effectNeverRuns = !nested && place != Place.BRANCH, inGranted = place == Place.GRANTED
        )
    }

    /** 0 から [cap]（null なら上限なし）までの数のどれも、「[cmp] [value]」を満たさない。 */
    private fun neverHolds(cmp: Cmp, value: Int, cap: Int?): Boolean = when (cmp) {
        Cmp.GT -> cap != null && value >= cap
        Cmp.GE -> cap != null && value > cap
        Cmp.LT -> value <= 0
        Cmp.LE -> value < 0
        Cmp.EQ -> value < 0 || (cap != null && value > cap)
    }

    private fun outcome(place: Place, nested: Boolean, mode: ActivationMode?): String = when {
        nested -> "この条件は満たされません（「または」のほかの条件でだけ満たせます）。"
        place == Place.COMMON -> "この【条件】は共通なので、このカードの効果はどれも発動・適用されません。"
        place == Place.BRANCH -> "この場合分けは決して当てはまりません。"
        place == Place.GRANTED -> "与える効果は発動・適用されません。"
        mode?.isContinuous == true -> "この効果は決して働きません。"
        mode?.isOnActivation == true -> "カードを発動しても、この効果は処理されません。"
        else -> "この効果は決して発動しません。"
    }

    // ---- 種類の違う「〜した場合」の「かつ」 -----------------------------------------------------------------

    /**
     * [index] の効果の【条件】（共通の【条件】も含む）で、どの出来事も全部を満たせない。エンジンは「〜した場合」を、いま
     * 起きた1つの出来事に当てはめる（conditionsMet・matchesEvent は種類から比べる）ので、種類の違う「〜した場合」を
     * 「かつ」で並べると、決して誘発しない。
     */
    private fun eventsConflict(index: Int, clause: EffectClause) {
        val own = clause.conditions
        val all = effect.conditionsFor(index)
        val (a, b) = conflict(all) ?: return
        // 共通の【条件】どうしの食い違いは、共通の欄で1度だけ言う（commonEventsConflict）。
        if (effect.conditions.any { it === a } && effect.conditions.any { it === b }) return
        val at = own.indexOfFirst { it === b }.takeIf { it >= 0 } ?: own.indexOfFirst { it === a }.takeIf { it >= 0 } ?: return
        warn(
            IssueTarget.Clause(index, EffectPart.CONDITION, at), IssueCode.EVENTS_NEVER_TOGETHER,
            conflictText(a, b) + "この効果は決して発動しません。" + conflictFix(a, b),
            effectNeverRuns = true
        )
    }

    /** 共通の【条件】だけで食い違う。モンスターで、発動する効果（任意・強制）にだけ掛かるときだけ（ほかは出来事なしで判定する）。 */
    private fun commonEventsConflict() {
        val (a, b) = conflict(effect.conditions) ?: return
        val working = effect.clauses.filter { it.hasWork }
        if (card.kind != CardKind.MONSTER || working.isEmpty() || !working.all { it.mode.isStandalone }) return
        val at = effect.conditions.indexOfFirst { it === b }
        warn(
            IssueTarget.Common(EffectPart.CONDITION, at), IssueCode.EVENTS_NEVER_TOGETHER,
            conflictText(a, b) + "この【条件】は共通なので、このカードの効果はどれも決して発動しません。" + conflictFix(a, b),
            effectNeverRuns = true
        )
    }

    /**
     * [conditions] のうち、決して一緒に満たされない2つ（前のもの・後のもの）。「〜した場合」と、種類の違う「〜した場合」か、
     * 「〜した場合」だけを「または」でつないでどれも種類が違うもの。無ければ null。
     */
    private fun conflict(conditions: List<Condition>): Pair<Condition, Condition>? {
        for (i in conditions.indices) {
            val types = eventTypesOnly(conditions[i]) ?: continue
            for (j in i + 1 until conditions.size) {
                val other = eventTypesOnly(conditions[j]) ?: continue
                if (types.none { it in other }) return conditions[i] to conditions[j]
            }
        }
        return null
    }

    /** 「〜した場合」だけでできた【条件】なら、その出来事の種類。状態が混じる・空なら null。 */
    private fun eventTypesOnly(condition: Condition): Set<GameEventType>? = when (condition) {
        is EventCondition -> if (condition.window == EventWindow.IMMEDIATE) setOf(condition.event) else null
        is AnyOfCondition -> {
            val inside = flatten(condition.conditions)
            if (inside.isNotEmpty() && inside.all { it is EventCondition && it.window == EventWindow.IMMEDIATE }) {
                inside.map { (it as EventCondition).event }.toSet()
            } else null
        }
        else -> null
    }

    /**
     * 食い違う2つの【条件】の理由の文（「〜ので、」で終わる）。召喚の出来事どうし（[summonPair]）は、遊ぶ人には特殊召喚も
     * 「召喚・特殊召喚」なので、「種類の違う出来事」と言うと嘘に聞こえる。エンジンは、特殊召喚を「特殊召喚された」
     * 「召喚・特殊召喚された」の2つの出来事として順に知らせ（GameEngine の特殊召喚・通常召喚の emit）、【条件】は1つの
     * 出来事ずつ確かめる（matchesEvent は種類から比べる）ので、両方を「かつ」で求めると満たされない、と言う。
     */
    private fun conflictText(a: Condition, b: Condition): String {
        val head = "「〜した場合」が「かつ」で並んでいます（「${eventLabels(a)}」と「${eventLabels(b)}」）。"
        val parts = summonPair(a, b) ?: return head + "1つの出来事が、種類の違う出来事に両方当てはまることは無いので、"
        val which = when (parts) {
            setOf(GameEventType.SPECIAL_SUMMONED) -> "特殊召喚は「特殊召喚された」"
            setOf(GameEventType.NORMAL_SUMMONED) -> "召喚は「召喚された」"
            else -> "召喚・特殊召喚は「召喚された」か「特殊召喚された」"
        }
        return head + "${which}と「召喚・特殊召喚された」の2つの出来事として順に起き、効果は出来事を1つずつ確かめるので、" +
            "両方を「かつ」で求めると、"
    }

    /** 食い違う2つの【条件】の直し方の文。 */
    private fun conflictFix(a: Condition, b: Condition): String = when (summonPair(a, b)) {
        null -> CONFLICT_FIX
        setOf(GameEventType.SPECIAL_SUMMONED) ->
            "特殊召喚のときだけなら「特殊召喚された場合」だけを、召喚のときも発動させるなら「召喚・特殊召喚された場合」だけを残してください。"
        setOf(GameEventType.NORMAL_SUMMONED) ->
            "召喚のときだけなら「召喚された場合」だけを、特殊召喚のときも発動させるなら「召喚・特殊召喚された場合」だけを残してください。"
        else -> "「召喚・特殊召喚された場合」だけを残してください。"
    }

    /**
     * 片方が「召喚・特殊召喚された」だけ、もう片方が「召喚された」「特殊召喚された」だけでできた【条件】なら、もう片方の
     * 出来事の種類。そうでなければ null。
     */
    private fun summonPair(a: Condition, b: Condition): Set<GameEventType>? {
        val ta = eventTypesOnly(a) ?: return null
        val tb = eventTypesOnly(b) ?: return null
        val parts = setOf(GameEventType.NORMAL_SUMMONED, GameEventType.SPECIAL_SUMMONED)
        return when {
            ta == setOf(GameEventType.SUMMONED) && tb.isNotEmpty() && tb.all { it in parts } -> tb
            tb == setOf(GameEventType.SUMMONED) && ta.isNotEmpty() && ta.all { it in parts } -> ta
            else -> null
        }
    }

    private fun eventLabels(condition: Condition): String =
        flatten(listOf(condition)).filterIsInstance<EventCondition>().joinToString("」か「") { it.event.label + "場合" }

    private companion object {
        const val CONFLICT_FIX =
            "どちらの出来事でも発動させるなら2つを「または」でつなぎ、片方だけなら、もう片方を外してください。"
    }
}
