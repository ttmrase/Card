package com.cardforge.model

// ---------------------------------------------------------------------------
// エンジンの最近の決まり（レビュー b4 の修正）を前提にした注意（validateCard の一部）。
//
// エンジンは次のことを、止まらず・壊れずに処理するようになった。ただ、編集画面は何も言わずに保存していたので、
// 遊ぶ人には「カードが思ったとおりに動かない」としか見えない。ここで、どこが・なぜ・どう直すかを言う。
// - 自分が起こす出来事にまた誘発する【強制】の効果（1つの操作で32回まで・入れ子は4段まで、で打ち切る）。
// - 「または」で出来事（〜した場合）と状態（〜である）をつないだ条件（出来事のときだけ誘発する）。
// - 墓地・除外ゾーンのカードの破壊（破壊できない）。
// - 応答のときにしか処理できない「無効にする」、デッキより多いドロー、モンスターを魔法・罠ゾーンに置く処理
//   （「最後まで処理できるか」で数えるので、発動できない）。
//
// どれも保存は止めない（前から保存してあるカードも、そのまま読み込めて保存できる）。言い切れることだけを、
// エンジンのどこがそうしているかと一緒に書く。直し方は、カードがしようとしていることを変えないものにする。
// ---------------------------------------------------------------------------

/**
 * [card] の効果 [effect] のうち、エンジンの決まりで働かない・働きすぎる書き方を [issues] に足す。
 * [validateCard] から、[EngineRuleChecker] のあとに呼ぶ。
 */
internal class EngineReliedChecker(
    private val card: CardDef,
    private val effect: EffectText,
    private val issues: MutableList<CardIssue>
) {
    private fun warn(
        target: IssueTarget,
        code: IssueCode,
        message: String,
        effectNeverRuns: Boolean = false,
        inGranted: Boolean = false
    ) {
        issues += CardIssue(IssueSeverity.WARNING, target, message, code, effectNeverRuns, inGranted)
    }

    fun run() {
        checkCommonEitherOr()
        effect.clauses.forEachIndexed { index, clause -> checkClause(index, clause) }
    }

    private fun checkClause(index: Int, clause: EffectClause) {
        if (!clause.hasWork) return
        if (clause.mode.isContinuous) {
            // 永続の効果の処理は CONTINUOUS_ONE_SHOT が見る。ここでは、与える効果の中身だけを見る。
            clause.actions.forEachIndexed { i, action ->
                if (action is GrantEffectAction) checkGranted(action, IssueTarget.Clause(index, EffectPart.STEP, i))
            }
            return
        }
        val required = requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        val checked = checkedSteps(clause.actions.size, clause.optionalSteps, clause.linkedSteps)
        val selfAt = selfOnlyInGraveOrBanished(index, clause)
        clause.actions.forEachIndexed { i, action ->
            checkStep(
                action, IssueTarget.Clause(index, EffectPart.STEP, i), required = i in required, checked = i in checked,
                own = true, prefix = "", inGranted = false, selfInGraveAt = selfAt
            )
        }
        clause.branches.forEachIndexed { b, branch ->
            branch.actions.forEachIndexed { i, action ->
                // 場合分けの処理は、当てはまったときだけ行う。効果ごと発動できないとは言えないので、処理だけのことを言う。
                checkStep(
                    action, IssueTarget.Clause(index, EffectPart.STEP, i, b), required = false, checked = false,
                    own = true, prefix = "", inGranted = false, selfInGraveAt = null
                )
            }
        }
        if (clause.mode.isStandalone) {
            clause.conditions.forEachIndexed { i, condition ->
                checkEitherOr(condition, IssueTarget.Clause(index, EffectPart.CONDITION, i), effect.conditionsFor(index), "", false)
            }
            checkSelfFeeding(
                clause, effect.conditionsFor(index), effect.costsFor(index), limited = hasLimit(index, clause),
                target = IssueTarget.Clause(index, EffectPart.LIMIT), prefix = "", inGranted = false,
                commonCosts = effect.costs.size
            )
            checkNegate(index, clause)
        }
    }

    /** 永続の効果が与える効果の中身。受け取ったカードの効果として働くので、同じ決まりで見る。 */
    private fun checkGranted(action: GrantEffectAction, target: IssueTarget) {
        val given = action.granted
        // 与えられない効果（中に「効果を与える」がある・処理が無い）と、永続の与える効果は、ほかの注意が言う。
        if (!given.hasWork || given.actions.any { it is GrantEffectAction } || given.mode.isContinuous) return
        val required = requiredSteps(given.actions, given.optionalSteps, given.linkedSteps)
        val checked = checkedSteps(given.actions.size, given.optionalSteps, given.linkedSteps)
        given.actions.forEachIndexed { i, step ->
            checkStep(
                step, target, required = i in required, checked = i in checked, own = false,
                prefix = "与える効果の${i + 1}つ目の処理：", inGranted = true, selfInGraveAt = null
            )
        }
        if (given.mode.isStandalone) {
            given.conditions.forEach { condition ->
                checkEitherOr(condition, target, given.conditions, "与える効果の【条件】：", true)
            }
            // 与える効果の【制限】は、その効果に書いたものだけを見る（受け取ったカードの共通の【制限】は分からない）。
            checkSelfFeeding(
                given, given.conditions, given.costs, limited = given.limits.isNotEmpty() || given.oncePerTurn,
                target = target, prefix = "与える効果：", inGranted = true, commonCosts = 0
            )
        }
    }

    // ---- 1つの処理 ------------------------------------------------------------

    /**
     * [required]：エンジンが「最後まで処理できるか」で対象を数える処理か（[requiredSteps]）。
     * [checked]：「〜することができる」のまとまりに入っていない処理か（ドロー・捨てる・デッキから送る枚数は、そういう処理なら
     * 必ず数える：GameEngine canResolveActionList）。
     * [own] が false（与える効果の中）なら、「このカード」は受け取ったカード。
     */
    private fun checkStep(
        action: Action,
        target: IssueTarget,
        required: Boolean,
        checked: Boolean,
        own: Boolean,
        prefix: String,
        inGranted: Boolean,
        selfInGraveAt: String?
    ) {
        when (action) {
            is DestroyAction -> checkDestroy(action.scope, target, required, own, prefix, inGranted, selfInGraveAt)
            is SetSpellTrapAction -> checkSetMonster(action.scope, "「魔法・罠ゾーンにセットする」", target, required, own, prefix, inGranted)
            is PlaceSpellTrapAction -> checkSetMonster(action.scope, "「魔法・罠ゾーンに表側で置く」", target, required, own, prefix, inGranted)
            is DrawAction -> if (checked) checkOverDeck(action.countSpec, target, prefix, inGranted) { n ->
                "デッキは多くても${DeckRules.MAX_SIZE}枚なので、${n}枚をドローできることはありません。"
            }
            is MillAction -> if (checked) checkOverDeck(action.countSpec, target, prefix, inGranted) { n ->
                "デッキは多くても${DeckRules.MAX_SIZE}枚なので、デッキから${n}枚を墓地へ送れることはありません。"
            }
            is DiscardAction -> if (checked) checkOverDeck(action.countSpec, target, prefix, inGranted) { n ->
                "手札は多くても${DeckRules.MAX_SIZE}枚（デッキの枚数）なので、${n}枚を捨てられることはありません。"
            }
            else -> Unit
        }
    }

    /**
     * 破壊できるのは、フィールド・手札・デッキのカードだけ。墓地・除外ゾーンのカードは破壊できない（GameEngine destroy は
     * 何もせず、canHandle(DestroyAction) が候補から外す）。対象の場所が墓地・除外ゾーンだけなら、当てはまるカードが無い。
     */
    private fun checkDestroy(
        scope: CardScope,
        target: IssueTarget,
        required: Boolean,
        own: Boolean,
        prefix: String,
        inGranted: Boolean,
        selfInGraveAt: String?
    ) {
        if (scope.selfOnly) {
            // 「このカードを破壊する」。【場所】が墓地・除外ゾーンだけの効果では、発動するときこのカードはそこにある。
            if (!own || !required || selfInGraveAt == null) return
            warn(
                target, IssueCode.DESTROY_UNREACHABLE,
                prefix + "墓地・除外ゾーンのカードは破壊できません。この効果の【場所】は${selfInGraveAt}なので、発動するとき" +
                    "このカード自身はそこにあり、破壊できません。この効果は発動できません。" +
                    "このカードを動かすなら、「破壊する」の代わりに「除外する」「デッキに戻す」などを使ってください。",
                effectNeverRuns = true
            )
            return
        }
        if (scope.triggerCard != null) return
        val zones = scope.zoneList
        if (zones.isEmpty() || !zones.all { it == ZoneType.GRAVEYARD || it == ZoneType.BANISHED }) return
        val outcome = if (required) "当てはまるカードが無いので、この効果は発動できません。" else "この処理は何も破壊しません。"
        warn(
            target, IssueCode.DESTROY_UNREACHABLE,
            prefix + "墓地・除外ゾーンのカードは破壊できません。対象の場所が${zoneText(zones)}なので、$outcome" +
                "そこのカードを動かすなら、「破壊する」の代わりに「除外する」「デッキに戻す」などを使ってください。",
            effectNeverRuns = required, inGranted = inGranted
        )
    }

    /**
     * 魔法・罠ゾーンにセットする・表で置けるのは、魔法・罠カードだけ（GameEngine canHandle は、モンスターを候補から外す）。
     * 対象がモンスターだけなら、当てはまるカードが無い。
     */
    private fun checkSetMonster(
        scope: CardScope,
        what: String,
        target: IssueTarget,
        required: Boolean,
        own: Boolean,
        prefix: String,
        inGranted: Boolean
    ) {
        val why = when {
            scope.selfOnly -> if (own && card.kind == CardKind.MONSTER) "このカードはモンスターなので" else return
            scope.triggerCard != null -> return
            scope.zoneList.all { it == ZoneType.MONSTER_ZONE } -> "対象の場所がモンスターゾーンなので、対象はモンスターだけで"
            scope.filters.any { it is KindFilter && it.kind == CardKind.MONSTER } -> "対象をモンスターに絞っているので"
            else -> return
        }
        val outcome = if (required) "当てはまるカードが無く、この効果は発動できません。" else "この処理は何もしません。"
        warn(
            target, IssueCode.SET_MONSTER,
            prefix + "${what}で置けるのは、魔法・罠カードだけです。$why、$outcome" +
                "モンスターを裏側で出すなら「特殊召喚する」（裏側守備表示）を、魔法・罠を置くなら対象を魔法・罠カードにしてください。",
            effectNeverRuns = required, inGranted = inGranted
        )
    }

    /**
     * 決まった枚数のドロー・デッキから墓地へ送る・捨てるが、デッキ（手札）の枚数の上限より多い。
     * エンジンは「最後まで処理できるか」で、その枚数がデッキ（手札）にあるかを数える（GameEngine canResolveActionList）。
     * デッキは60枚まで、持ち主のデッキに戻るのは自分のカードだけなので、デッキも手札も60枚を超えない。
     */
    private fun checkOverDeck(
        spec: ValueSpec,
        target: IssueTarget,
        prefix: String,
        inGranted: Boolean,
        why: (Int) -> String
    ) {
        val n = (spec as? FixedValue)?.value ?: return
        if (n <= DeckRules.MAX_SIZE) return
        warn(
            target, IssueCode.COUNT_OVER_DECK,
            prefix + why(n) + "最後まで処理できない効果は発動できないので、この効果は発動できません。" +
                "枚数を${DeckRules.MAX_SIZE}以下にしてください。",
            effectNeverRuns = true, inGranted = inGranted
        )
    }

    // ---- 「無効にする」 ------------------------------------------------------------

    /**
     * 「発動を無効にし破壊する」は、相手の発動への応答を選んでいる・処理している間だけ処理できる（GameEngine
     * negationPossible）。そのほかのときは「最後まで処理できるか」を満たさない。無効にするのは、応答として発動した
     * カード自身の効果だけ（respondingWith）。
     *
     * 応答に使えるのは、罠・「誘発即時」・【強制】の効果を持つカードと、カードの発動ができる魔法（respondableCards）。
     * そのどれでもないカードの「誘発即時」でない効果は、自分のメインフェイズに発動しようとしても発動できず
     * （「無効にする」が「〜することができる」のまとまりなら発動はできるが、何も無効にしない）、応答にも使えない。
     *
     * 誘発する効果（「〜した場合」）は、応答の処理の途中で起きた出来事でも発動しうるので、ここでは見ない。
     * 応答の処理の途中で「カードを発動する」に選ばれると発動されることはある（何も無効にしない）ので、
     * 効果ごと発動しない（effectNeverRuns）とは言わない。ほかのカードに効果を与えられた場合も、書いてあるとおりではない。
     */
    private fun checkNegate(index: Int, clause: EffectClause) {
        if (card.kind == CardKind.TRAP) return
        if (clause.mode != ActivationMode.OPTIONAL || clause.quick || effect.isTriggered(index)) return
        if (!cannotRespond()) return
        val required = checkedSteps(clause.actions.size, clause.optionalSteps, clause.linkedSteps)
        clause.actions.forEachIndexed { i, action ->
            if (action != NegateAction) return@forEachIndexed
            val outcome = if (i in required) {
                "この効果は自分で発動することもできません（相手の発動に応答しているとき以外は、「無効にする」を最後まで処理できないため）。"
            } else {
                "この「無効にする」は、何も無効にしません。"
            }
            warn(
                IssueTarget.Clause(index, EffectPart.STEP, i), IssueCode.NEGATE_OUTSIDE_RESPONSE,
                "「発動を無効にし破壊する」は、相手の発動に応答して発動した効果でだけ働きます。この効果は「誘発即時」ではなく、" +
                    "このカードには応答に使える効果も無いので、相手の発動に応答できません。" + outcome +
                    "相手の発動を無効にするなら、この効果の「誘発即時」にチェックを入れてください。"
            )
        }
        clause.branches.forEachIndexed { b, branch ->
            branch.actions.forEachIndexed { i, action ->
                if (action != NegateAction) return@forEachIndexed
                warn(
                    IssueTarget.Clause(index, EffectPart.STEP, i, b), IssueCode.NEGATE_OUTSIDE_RESPONSE,
                    "「発動を無効にし破壊する」は、相手の発動に応答して発動した効果でだけ働きます。この効果は「誘発即時」ではなく、" +
                        "このカードには応答に使える効果も無いので、この「無効にする」は何も無効にしません。" +
                        "相手の発動を無効にするなら、この効果の「誘発即時」にチェックを入れてください。"
                )
            }
        }
    }

    /**
     * このカードが、書いてあるとおりでは相手の発動への応答に決して使えないか。罠でなく、「誘発即時」・【強制】の効果が無く、
     * カードの発動もできない（モンスターか、発動時・永続の効果が無い魔法）。
     */
    private fun cannotRespond(): Boolean {
        if (card.kind == CardKind.TRAP) return false
        val quickOrMandatory = effect.clauses.any { it.mode.isStandalone && (it.quick || it.mode == ActivationMode.MANDATORY) }
        if (quickOrMandatory) return false
        return card.kind == CardKind.MONSTER || !effect.supportsCardActivation()
    }

    // ---- 「または」で出来事と状態をつないだ【条件】 ---------------------------------------

    /**
     * 「または」の中に、出来事（「〜した場合」）と、それ以外の条件（状態）が両方ある。エンジンは、【条件】の出来事の
     * どれかがいま起きた出来事に当てはまるときだけ誘発させる（GameEngine isTriggeredByNow）ので、状態だけでは決して
     * 発動しない。効果の出来事が全部この「または」の中にあるなら、誘発したときはいつも「または」が出来事で満たされて
     * いるので、状態の側は使われない。
     *
     * [all] は、その効果に掛かる【条件】全部（共通の【条件】も含む）。
     */
    private fun checkEitherOr(condition: Condition, target: IssueTarget, all: List<Condition>, prefix: String, inGranted: Boolean) {
        if (condition !is AnyOfCondition) return
        val inside = flatten(condition.conditions)
        val events = inside.filter { it.isImmediateEvent() }
        val states = inside.filterNot { it.isImmediateEvent() }
        if (events.isEmpty() || states.isEmpty()) return
        val outsideEvents = all.filter { it !== condition }.let { flatten(it) }.any { it.isImmediateEvent() }
        val unused = if (outsideEvents) "" else "（誘発したときは、いつも出来事の側で満たされているので、状態の側は使われません）"
        warn(
            target, IssueCode.EVENT_OR_STATE,
            prefix + "「または」で、出来事（「〜した場合」）と状態（「〜である」など）がつながっています。この効果は出来事が" +
                "起きたときにだけ発動し、状態が当てはまるだけでは発動しません$unused。" +
                "状態のときにも発動させたいなら、出来事の無い別の効果に分けてください。" +
                if (outsideEvents) "" else "出来事のときだけでよければ、状態の側を「または」から外してください。",
            inGranted = inGranted
        )
    }

    /**
     * 共通の【条件】の「または」。モンスターで、全ての効果が発動する効果（任意・強制）のときだけ見る（魔法・罠のカードの
     * 発動や、永続の効果は、出来事なしで【条件】を判定するので、状態の側が使われる）。
     */
    private fun checkCommonEitherOr() {
        if (card.kind != CardKind.MONSTER) return
        val working = effect.clauses.filter { it.hasWork }
        if (working.isEmpty() || !working.all { it.mode.isStandalone }) return
        effect.conditions.forEachIndexed { i, condition ->
            // 全ての効果に、同じ共通の【条件】が掛かる。効果ごとの【条件】に出来事があるかどうかで文が変わるので、
            // どの効果でも出来事がこの「または」の中だけのときだけ「使われない」と言う。
            val all = effect.conditions + effect.clauses.flatMap { it.conditions }
            checkEitherOr(condition, IssueTarget.Common(EffectPart.CONDITION, i), all, "", false)
        }
    }

    // ---- 自分の処理にまた誘発する【強制】の効果 ---------------------------------------------

    /**
     * 【強制】で【制限】の無い誘発効果が、自分の処理（またはコスト）で起きる出来事に誘発する。エンジンは、1つの操作の中で
     * 誘発した効果を32回まで、入れ子を4段までで打ち切る（GameEngine MAX_TRIGGERS_PER_OPERATION・MAX_TRIGGER_DEPTH）が、
     * それまでは聞かずに続けて発動する。
     *
     * 言い切れる組み合わせだけを見る：【条件】の出来事が「このカードが」でなく、カードの指定・原因のカードの指定が無く、
     * 原因が「効果によって」か「自分の効果によって」か問わない。処理は「〜することができる」のまとまりでなく、場合分けの中で
     * もない。数は決まった数（1以上）。「効果を発動した」は、効果が自分の発動には誘発しない（GameEvent.clauseIndex）ので、
     * 同じカードが2枚以上あるときの話として言う。
     */
    private fun checkSelfFeeding(
        clause: EffectClause,
        conditions: List<Condition>,
        costs: List<Cost>,
        limited: Boolean,
        target: IssueTarget,
        prefix: String,
        inGranted: Boolean,
        commonCosts: Int
    ) {
        if (clause.mode != ActivationMode.MANDATORY || limited) return
        val triggers = flatten(conditions).filterIsInstance<EventCondition>().filter { it.window == EventWindow.IMMEDIATE }
        if (triggers.isEmpty()) return

        val checked = checkedSteps(clause.actions.size, clause.optionalSteps, clause.linkedSteps)
        for (trigger in triggers) {
            if (!trigger.answersOwnEffect()) continue
            // 「かつ」で並んだほかの【条件】が、この種類の出来事では決して満たされない（別の種類の「〜した場合」）なら、
            // この出来事では誘発しない（1つの出来事の種類は1つ）。
            if (conditions.any { it !== trigger && it.excludesEvent(trigger.event) }) continue
            if (trigger.event == GameEventType.ACTIVATED) {
                // 与える効果なら、発動するのは受け取ったカード（どのカードかは決まっていない）。カードの指定があれば言い切れない。
                if (if (inGranted) trigger.filters.isNotEmpty() else !card.matchesStatically(trigger.filters)) continue
                val copies = when {
                    inGranted && trigger.who == PlayerRef.OPPONENT -> "相手のカードもこの効果を持っていると"
                    inGranted -> "この効果を受け取ったカードが2枚以上あると"
                    trigger.who == PlayerRef.SELF -> "このカードが自分の場などに2枚以上あると"
                    trigger.who == PlayerRef.BOTH -> "このカードが（どちらのプレイヤーのものでも）2枚以上あると"
                    else -> "相手も同じカードを使っていると"
                }
                warn(
                    target, IssueCode.SELF_FEEDING_TRIGGER,
                    prefix + "この効果は「${GameEventType.ACTIVATED.label}」に誘発する【強制】の効果で、【制限】がありません。" +
                        "${copies}、互いの発動に答えて、発動できる間は聞かれることなく続けて発動します" +
                        "（1回の操作で何十回にもなることがあります）。【制限】に「1ターンに1度」などを付けてください。",
                    inGranted = inGranted
                )
                return
            }
            if (trigger.filters.isNotEmpty()) continue
            val step = clause.actions.indices.firstOrNull { i ->
                i in checked && causedBy(clause.actions[i]).any { it.covers(trigger) }
            }
            val cost = costs.indices.firstOrNull { i -> causedBy(costs[i]).any { it.covers(trigger) } }
            val where = when {
                cost != null && cost < commonCosts -> "共通の【コスト】の${cost + 1}つ目"
                cost != null -> "【コスト】の${cost - commonCosts + 1}つ目"
                step != null -> "【効果】の${step + 1}つ目の処理"
                else -> continue
            }
            warn(
                target, IssueCode.SELF_FEEDING_TRIGGER,
                prefix + "この効果は、${where}で起きる「${trigger.event.label}」に、また誘発します。【強制】で【制限】が無いので、" +
                    "1つの出来事から、発動できる間は聞かれることなく続けて発動します（同じカードが何枚もあると、1回の操作で" +
                    "何十回にもなることがあります）。【制限】に「1ターンに1度」などを付けてください。",
                inGranted = inGranted
            )
            return
        }
    }

    /** 自分の処理が起こしうる出来事。[who] は、効果を発動したプレイヤーから見て、出来事が誰のものか。 */
    private class Caused(val type: GameEventType, val who: PlayerRef) {
        /** この出来事が、【条件】の出来事 [trigger] の「誰の」に当てはまる。 */
        fun covers(trigger: EventCondition): Boolean = type == trigger.event && when (trigger.who) {
            PlayerRef.BOTH -> true
            PlayerRef.SELF -> who == PlayerRef.SELF || who == PlayerRef.BOTH
            PlayerRef.OPPONENT -> who == PlayerRef.OPPONENT || who == PlayerRef.BOTH
        }
    }

    /**
     * 処理 [action] が、行われたときに起こす出来事（GameEngine の runAction・relocate・resolveTargets と同じ）。
     * 数が決まっていない・0になりうるものは入れない。対象が「このカード」「その出来事のカード」なら入れない。
     */
    private fun causedBy(action: Action): List<Caused> = when (action) {
        is RecoverAction -> if (action.amountSpec.fixedPositive()) listOf(Caused(GameEventType.LIFE_RECOVERED, action.who)) else emptyList()
        is DamageAction -> if (action.amountSpec.fixedPositive()) listOf(Caused(GameEventType.DAMAGE_TAKEN, action.who)) else emptyList()
        is DrawAction -> if (action.countSpec.fixedIn(1..DeckRules.MAX_SIZE)) listOf(Caused(GameEventType.CARD_DRAWN, action.who)) else emptyList()
        is MillAction -> if (action.countSpec.fixedIn(1..DeckRules.MAX_SIZE)) listOf(Caused(GameEventType.SENT_TO_GRAVEYARD, action.who)) else emptyList()
        is DiscardAction -> if (action.countSpec.fixedIn(1..DeckRules.MAX_SIZE)) listOf(Caused(GameEventType.SENT_TO_GRAVEYARD, action.who)) else emptyList()
        is DestroyAction -> movesOf(action.scope, notFrom = setOf(ZoneType.GRAVEYARD, ZoneType.BANISHED)) { who, onField ->
            listOfNotNull(
                Caused(GameEventType.DESTROYED, who),
                Caused(GameEventType.SENT_TO_GRAVEYARD, who),
                Caused(GameEventType.LEFT_FIELD, who).takeIf { onField }
            )
        }
        is BanishAction -> movesOf(action.scope, notFrom = setOf(ZoneType.BANISHED)) { who, onField ->
            listOfNotNull(Caused(GameEventType.BANISHED, who), Caused(GameEventType.LEFT_FIELD, who).takeIf { onField })
        }
        is ToGraveAction -> movesOf(action.scope, notFrom = setOf(ZoneType.GRAVEYARD)) { who, onField ->
            listOfNotNull(Caused(GameEventType.SENT_TO_GRAVEYARD, who), Caused(GameEventType.LEFT_FIELD, who).takeIf { onField })
        }
        is ToHandAction -> movesOf(action.scope, notFrom = emptySet()) { who, onField ->
            listOfNotNull(Caused(GameEventType.LEFT_FIELD, who).takeIf { onField })
        }
        is ToDeckAction -> movesOf(action.scope, notFrom = emptySet()) { who, onField ->
            listOfNotNull(Caused(GameEventType.LEFT_FIELD, who).takeIf { onField })
        }
        is SpecialSummonAction ->
            if (action.scope.selfOnly || action.scope.triggerCard != null) emptyList()
            else summoned(action.controller)
        is CreateTokenAction -> if (action.countSpec.fixedPositive()) summoned(action.controller) else emptyList()
        is MaterialSummonAction -> summoned(PlayerRef.SELF)
        else -> emptyList()
    } + targetedBy(action)

    /** 「選んで」の対象を取る処理は、選んだカードに「効果の対象になった」を起こす（GameEngine resolveTargets）。 */
    private fun targetedBy(action: Action): List<Caused> {
        val scope = when (action) {
            is DestroyAction -> action.scope
            is BanishAction -> action.scope
            is ToHandAction -> action.scope
            is ToGraveAction -> action.scope
            is ToDeckAction -> action.scope
            is ModifyStatAction -> action.scope
            is ChangePositionAction -> action.scope
            is SetSpellTrapAction -> action.scope
            is PlaceSpellTrapAction -> action.scope
            is GrantProtectionAction -> action.scope
            is PreventAttackAction -> action.scope
            else -> return emptyList()
        }
        if (scope.selfOnly || scope.triggerCard != null || scope.selection != SelectionMode.CHOOSE) return emptyList()
        return listOf(Caused(GameEventType.TARGETED, scope.who))
    }

    private fun summoned(controller: PlayerRef): List<Caused> =
        listOf(Caused(GameEventType.SPECIAL_SUMMONED, controller), Caused(GameEventType.SUMMONED, controller))

    /**
     * カードを動かす処理の出来事。対象が「このカード」「その出来事のカード」なら無し。対象の場所のどれかが [notFrom]
     * （そこからは動かない・破壊できない）なら無し。[make] の onField は、対象の場所が全てフィールドか（場を離れた、が起きる）。
     */
    private fun movesOf(scope: CardScope, notFrom: Set<ZoneType>, make: (PlayerRef, Boolean) -> List<Caused>): List<Caused> {
        if (scope.selfOnly || scope.triggerCard != null) return emptyList()
        val zones = scope.zoneList
        if (zones.isEmpty() || zones.any { it in notFrom }) return emptyList()
        val onField = zones.all { it == ZoneType.MONSTER_ZONE || it == ZoneType.SPELL_TRAP_ZONE || it == ZoneType.FIELD }
        return make(scope.who, onField)
    }

    /** 【コスト】が払われたときに起こす出来事（GameEngine payCostsInner。コストの出来事も誘発を起こす）。 */
    private fun causedBy(cost: Cost): List<Caused> = when (cost) {
        is DiscardCost -> if (cost.count > 0) listOf(Caused(GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF)) else emptyList()
        is MillCost -> if (cost.count > 0) listOf(Caused(GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF)) else emptyList()
        is BanishFromGraveCost -> if (cost.count > 0) listOf(Caused(GameEventType.BANISHED, PlayerRef.SELF)) else emptyList()
        is TributeCost -> if (cost.countSpec.fixedPositive()) {
            listOf(Caused(GameEventType.SENT_TO_GRAVEYARD, PlayerRef.SELF), Caused(GameEventType.LEFT_FIELD, PlayerRef.SELF))
        } else emptyList()
        else -> emptyList()
    }

    // ---- 小さな道具 ---------------------------------------------------------------

    /** 【制限】が [index] の効果に掛かっているか（効果ごと・共通・旧データの「1ターンに1度」）。 */
    private fun hasLimit(index: Int, clause: EffectClause): Boolean =
        clause.limits.isNotEmpty() || clause.oncePerTurn || effect.limits.any { it.coversClause(index) }

    /**
     * [index] の効果が「このカードを破壊する」を処理するとき、このカード自身が必ず墓地・除外ゾーンにあるなら、
     * その効果の【場所】（「「墓地」」など）。[selfOffFieldWhenActivated]（CardEngineRules.kt）と同じ考え方：
     * 場を離れたことへの誘発や、カードを場に出す処理があるなら言い切れないので null。手札のカードは破壊できる。
     */
    private fun selfOnlyInGraveOrBanished(index: Int, clause: EffectClause): String? {
        if (!clause.mode.isStandalone) return null
        val locations = effect.locationsFor(index).ifEmpty { listOf(ActivationLocation.FIELD) }
        if (!locations.all { it == ActivationLocation.GRAVEYARD || it == ActivationLocation.BANISHED }) return null
        if (flatten(effect.conditionsFor(index)).any { it is EventCondition && it.event in LEAVING_EVENTS }) return null
        val steps = clause.actions + clause.branches.flatMap { it.actions }
        if (steps.any {
                it is SpecialSummonAction || it is MaterialSummonAction || it is SetSpellTrapAction ||
                    it is PlaceSpellTrapAction || it is ActivateCardAction || it is ToHandAction || it is ToDeckAction
            }
        ) return null
        return locations.joinToString("・") { "「${it.label}」" }
    }

    private fun zoneText(zones: List<ZoneType>): String = zones.joinToString("・") { "「${it.label}」" }

    private fun Condition.isImmediateEvent(): Boolean = this is EventCondition && window == EventWindow.IMMEDIATE

    /**
     * この【条件】が、種類 [type] の出来事では決して満たされないか：別の種類の「〜した場合」か、「〜した場合」だけを
     * 「または」でつないで、どれも [type] でないもの（エンジンは、いま起きた出来事にだけ「〜した場合」を当てる）。
     */
    private fun Condition.excludesEvent(type: GameEventType): Boolean = when (this) {
        is EventCondition -> window == EventWindow.IMMEDIATE && event != type
        is AnyOfCondition -> conditions.isNotEmpty() && flatten(conditions).all { it.isImmediateEvent() } &&
            flatten(conditions).none { (it as EventCondition).event == type }
        else -> false
    }

    /** 自分の効果で起きた出来事に当てはまる【条件】か（「このカードが」・原因のカードの指定・戦闘や相手の効果に限る、は除く）。 */
    private fun EventCondition.answersOwnEffect(): Boolean =
        !selfOnly && sourceFilters.isEmpty() &&
            (cause == CauseFilter.ANY || (event != GameEventType.ACTIVATED &&
                (cause == CauseFilter.BY_EFFECT || cause == CauseFilter.BY_SELF_EFFECT)))

    private fun ValueSpec.fixedPositive(): Boolean = this is FixedValue && value > 0
    private fun ValueSpec.fixedIn(range: IntRange): Boolean = this is FixedValue && value in range

    private companion object {
        val LEAVING_EVENTS = setOf(
            GameEventType.DESTROYED, GameEventType.SENT_TO_GRAVEYARD, GameEventType.BANISHED, GameEventType.LEFT_FIELD
        )
    }
}

/**
 * 「〜することができる」のまとまりに入っていない処理の番号。エンジンはこういう処理のドロー・捨てる・デッキから送る枚数と
 * 「無効にする」を、「最後まで処理できるか」で必ず確かめる（GameEngine canResolveActionList の skipped）。
 */
internal fun checkedSteps(size: Int, optionalSteps: List<Int>, linkedSteps: List<Int>): Set<Int> {
    val skipped = stepUnits(size, optionalSteps, linkedSteps).filter { it.optional }.flatMap { it.indices }.toSet()
    return (0 until size).filter { it !in skipped }.toSet()
}

/**
 * カードの決まった中身だけで、[filters] にこのカードが当てはまるか（GameEngine matches と同じ）。攻撃力・表示形式など、
 * デュエルの中で変わるものを見るフィルタがあれば false（言い切れない）。
 */
internal fun CardDef.matchesStatically(filters: List<CardFilter>): Boolean = filters.all { staticMatch(it) == true }

private fun CardDef.staticMatch(filter: CardFilter): Boolean? = when (filter) {
    is KindFilter -> kind == filter.kind
    is AttributeFilter -> attributeId == filter.attributeId
    is RaceFilter -> raceId == filter.raceId
    is CategoryFilter -> filter.categoryId in categoryIds
    is LevelFilter -> kind == CardKind.MONSTER && filter.cmp.test(level, filter.value)
    is NameFilter -> name.contains(filter.text, ignoreCase = true)
    is HasEffectFilter -> hasEffect == filter.hasEffect
    is AnyFilter -> if (filter.filters.isEmpty()) true else {
        val each = filter.filters.map { staticMatch(it) }
        when {
            each.any { it == true } -> true
            each.all { it == false } -> false
            else -> null
        }
    }
    is NotFilter -> staticMatch(filter.filter)?.not()
    is AtkFilter, is DefFilter, is PositionFilter, is AffectedNameFilter, is SummonedByThisFilter -> null
}
