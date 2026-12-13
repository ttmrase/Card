package com.cardforge.model

import com.cardforge.text.EffectTextRenderer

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
        // 魔法・罠のカードの発動で先に処理する【発動時】の効果にダメージがあれば、見積もりはそこで止まりうる（[mayEndBefore]）。
        val endsBefore = effect.mayEndBefore(card.kind, index)
        val required = if (endsBefore) emptySet() else requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        val checked = if (endsBefore) emptySet() else countedSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        val selfAt = selfOnlyInGraveOrBanished(index, clause)
        val places = effect.locationsFor(index).ifEmpty { listOf(ActivationLocation.FIELD) }
        clause.actions.forEachIndexed { i, action ->
            checkStep(
                action, IssueTarget.Clause(index, EffectPart.STEP, i), required = i in required, checked = i in checked,
                own = true, prefix = "", inGranted = false, selfInGraveAt = selfAt, places = places
            )
        }
        clause.branches.forEachIndexed { b, branch ->
            branch.actions.forEachIndexed { i, action ->
                // 場合分けの処理は、当てはまったときだけ行う。効果ごと発動できないとは言えないので、処理だけのことを言う。
                checkStep(
                    action, IssueTarget.Clause(index, EffectPart.STEP, i, b), required = false, checked = false,
                    own = true, prefix = "", inGranted = false, selfInGraveAt = null, places = places
                )
            }
        }
        if (clause.mode.isStandalone) {
            clause.conditions.forEachIndexed { i, condition ->
                checkEitherOr(condition, IssueTarget.Clause(index, EffectPart.CONDITION, i), effect.conditionsFor(index), "", false)
            }
            checkSelfFeeding(feedingOf(index, clause), IssueTarget.Clause(index, EffectPart.LIMIT), prefix = "")
            checkNegate(index, clause)
        }
    }

    /** 永続の効果が与える効果の中身。受け取ったカードの効果として働くので、同じ決まりで見る。 */
    private fun checkGranted(action: GrantEffectAction, target: IssueTarget) {
        val given = action.granted
        // 与えられない効果（中に「効果を与える」がある・処理が無い）と、永続の与える効果は、ほかの注意が言う。
        if (!given.hasWork || given.actions.any { it is GrantEffectAction } || given.mode.isContinuous) return
        val required = requiredSteps(given.actions, given.optionalSteps, given.linkedSteps)
        val checked = countedSteps(given.actions, given.optionalSteps, given.linkedSteps)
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
            val feeding = Feeding(
                clause = given, index = null, conditions = given.conditions, costs = given.costs, commonCosts = 0,
                locations = given.locations, playLocks = given.playLocks, noResponse = given.noResponseFrom,
                limited = given.limits.isNotEmpty() || given.oncePerTurn
            )
            checkSelfFeeding(feeding, target, prefix = "与える効果：")
        }
    }

    // ---- 1つの処理 ------------------------------------------------------------

    /**
     * [required]：エンジンが「最後まで処理できるか」で対象を数える処理か（[requiredSteps]）。
     * [checked]：「〜することができる」のまとまりに入っていない処理か（ドロー・捨てる・デッキから送る枚数は、そういう処理なら
     * 必ず数える：GameEngine canResolveActionList）。
     * [own] が false（与える効果の中）なら、「このカード」は受け取ったカード。[places] はその効果の【場所】（与える効果なら空）。
     */
    private fun checkStep(
        action: Action,
        target: IssueTarget,
        required: Boolean,
        checked: Boolean,
        own: Boolean,
        prefix: String,
        inGranted: Boolean,
        selfInGraveAt: String?,
        places: List<ActivationLocation> = emptyList()
    ) {
        when (action) {
            is DestroyAction -> checkDestroy(action.scope, target, required, own, prefix, inGranted, selfInGraveAt, places)
            is SetSpellTrapAction ->
                checkSetMonster(action.scope, "「魔法・罠ゾーンにセットする」", target, required, own, prefix, inGranted, places)
            is PlaceSpellTrapAction ->
                checkSetMonster(action.scope, "「魔法・罠ゾーンに表側で置く」", target, required, own, prefix, inGranted, places)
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
        selfInGraveAt: String?,
        places: List<ActivationLocation>
    ) {
        if (scope.selfOnly) {
            // 「このカードを破壊する」。【場所】が墓地・除外ゾーンだけの効果では、発動するときこのカードはそこにある。
            if (!own || !required || selfInGraveAt == null) return
            val fromGraveOnly = places.isNotEmpty() && places.all { it == ActivationLocation.GRAVEYARD }
            warn(
                target, IssueCode.DESTROY_UNREACHABLE,
                prefix + "墓地・除外ゾーンのカードは破壊できません。この効果の【場所】は${selfInGraveAt}なので、発動するとき" +
                    "このカード自身はそこにあり、破壊できません。この効果は発動できません。" +
                    "このカードを動かすなら、「破壊する」の代わりに${movesInstead(fromGraveOnly)}などを使ってください。",
                effectNeverRuns = true
            )
            return
        }
        if (scope.triggerCard != null) return
        val zones = scope.zoneList
        if (zones.isEmpty() || !zones.all { it == ZoneType.GRAVEYARD || it == ZoneType.BANISHED }) return
        val outcome = if (required) "で、当てはまるカードが無いので、この効果は発動できません。" else "なので、この処理は何も破壊しません。"
        warn(
            target, IssueCode.DESTROY_UNREACHABLE,
            prefix + "墓地・除外ゾーンのカードは破壊できません。対象の場所が${zoneText(zones)}$outcome" +
                "そこのカードを動かすなら、「破壊する」の代わりに${movesInstead(zones.all { it == ZoneType.GRAVEYARD })}などを使ってください。",
            effectNeverRuns = required, inGranted = inGranted
        )
    }

    /**
     * 墓地・除外ゾーンのカードを、「破壊する」の代わりに動かす処理の名前（編集画面の処理の種類）。除外ゾーンのカードを
     * 「除外する」と、ログに「除外した」と出るだけでその場に残るので、墓地のカードだけのときにしか勧めない。
     */
    private fun movesInstead(graveyardOnly: Boolean): String =
        if (graveyardOnly) "「除外する」「デッキに戻す」「手札に加える」" else "「デッキに戻す」「手札に加える」"

    /**
     * 魔法・罠ゾーンにセットする・表で置けるのは、魔法・罠カードだけ（GameEngine canHandle は、モンスターを候補から外す）。
     * 対象がモンスターだけなら、当てはまるカードが無い。
     *
     * 直し方は、モンスターのいる場所で変える（[setMonsterAdvice]）。もうフィールドにいるモンスターを裏側にするのは
     * 「表示形式を変更する」で、「特殊召喚する」ではない（「特殊召喚する」は自分の場に出すので、相手のモンスターなら
     * 奪うことになる：SpecialSummonAction の controller は既定で自分）。
     */
    private fun checkSetMonster(
        scope: CardScope,
        what: String,
        target: IssueTarget,
        required: Boolean,
        own: Boolean,
        prefix: String,
        inGranted: Boolean,
        places: List<ActivationLocation>
    ) {
        val why = when {
            scope.selfOnly -> if (own && card.kind == CardKind.MONSTER) "このカードはモンスターなので" else return
            scope.triggerCard != null -> return
            scope.zoneList.all { it == ZoneType.MONSTER_ZONE } -> "対象の場所がモンスターゾーンなので、対象はモンスターだけで"
            scope.filters.any { it is KindFilter && it.kind == CardKind.MONSTER } -> "対象をモンスターに絞っているので"
            else -> return
        }
        // 相手の手札・デッキのカードは、公開されていなければ、発動できるかの見積もりでは「どんなカードでもありうる」：モンスターに
        // 絞った対象にも当てはまり、置けるかもしれないカードとして数える（決まり K、GameEngine の BlindRead.TARGET）。選ぶときも
        // 中身を読まずに全部が並ぶ（決定 D1）。そのため効果は発動でき、処理すると、本物のモンスターは置けず、モンスターでない
        // カードは対象に当てはまらないので、何も置かない。以前は「発動できません」と言っていた（生成カードの対戦で見つけた：
        // 「お互いのデッキの全ての海竜族モンスターを魔法・罠ゾーンに表側で置く」が発動された）。
        val hidden = !scope.selfOnly && scope.triggerCard == null && scope.who != PlayerRef.SELF && scope.zoneList.any { it.isHidden }
        val counted = required && !hidden
        val outcome = when {
            counted -> "当てはまるカードが無く、この効果は発動できません。"
            hidden && required -> "この処理は何も置きません（相手の${scope.zoneList.filter { it.isHidden }.joinToString("・") { it.label }}の" +
                "カードは、公開されていなければ何のカードか分からないので、この効果は発動できることがあります）。"
            else -> "この処理は何もしません。"
        }
        warn(
            target, IssueCode.SET_MONSTER,
            prefix + "${what}で置けるのは、魔法・罠カードだけです。$why、$outcome" + setMonsterAdvice(scope, places),
            effectNeverRuns = counted, inGranted = inGranted
        )
    }

    /**
     * 「魔法・罠ゾーンにセットする」の対象がモンスターだったときの直し方。
     * - フィールドのモンスター（対象の場所がモンスターゾーン・フィールドだけ、【場所】がフィールドだけの「このカード」）：
     *   「表示形式を変更する」で裏側守備表示に（持ち主の場のまま）。
     * - 手札・デッキ・墓地などの自分のモンスター、手札などから発動する「このカード」：「特殊召喚する」（裏側守備表示）。
     * - 相手（お互い）の手札などのモンスター：「特殊召喚する」は勧めない（自分の場に出すので、相手のカードを奪う）。
     */
    private fun setMonsterAdvice(scope: CardScope, places: List<ActivationLocation>): String {
        val position = "「表示形式を変更する」（裏側守備表示）"
        val summon = "「特殊召喚する」（裏側守備表示）"
        val toSpells = "魔法・罠を置くなら対象を魔法・罠カードにしてください。"
        val onField = setOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD)
        if (scope.selfOnly) {
            return when {
                places.all { it == ActivationLocation.FIELD } -> "このカードを裏側にするなら${position}を使ってください。"
                places.none { it == ActivationLocation.FIELD } -> "このカードを裏側で出すなら${summon}を使ってください。"
                else -> "このカードを裏側にするなら、フィールドにあるときは${position}を、手札などにあるときは${summon}を使ってください。"
            }
        }
        val zones = scope.zoneList
        return when {
            zones.all { it in onField } -> "フィールドのモンスターを裏側にするなら${position}を、$toSpells"
            zones.none { it in onField } && scope.who == PlayerRef.SELF -> "モンスターを裏側で出すなら${summon}を、$toSpells"
            else -> toSpells
        }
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
        val required = if (effect.mayEndBefore(card.kind, index)) emptySet()
        else countedSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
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
     * このカードが、書いてあるとおりでは相手の発動への応答に決して使えないか。罠でなく、応答に使える効果が無く、
     * カードの発動もできない（モンスターか、発動時・永続の効果が無い魔法）。
     *
     * 応答に使える効果は、自分から発動できる効果のうち「誘発即時」か【強制】のもの（GameEngine respondableCards は
     * activatableClauses から isQuickEffect のものを選ぶ）。誘発する効果（「〜した場合」）と、フェイズを書いた【強制】の
     * 効果は、自分から発動できる効果に入らない（activatableClauses が外す）ので、【強制】や「誘発即時」でも数えない。
     */
    private fun cannotRespond(): Boolean {
        if (card.kind == CardKind.TRAP) return false
        val respondable = effect.clauses.indices.any { i ->
            val clause = effect.clauses[i]
            clause.hasWork && clause.mode.isStandalone && !effect.isTriggered(i) &&
                !(clause.mode == ActivationMode.MANDATORY && effect.phasesFor(i).isNotEmpty()) &&
                (clause.quick || clause.mode == ActivationMode.MANDATORY)
        }
        if (respondable) return false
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
     * 自分の出来事にまた誘発するかを見る、1つの効果。カード自身の効果なら [index] はその番号、与える効果なら null
     * （受け取ったカードは決まっていない）。[locations] が空なら【場所】はフィールド。
     */
    private class Feeding(
        val clause: EffectClause,
        val index: Int?,
        val conditions: List<Condition>,
        val costs: List<Cost>,
        val commonCosts: Int,
        val locations: List<ActivationLocation>,
        val playLocks: List<PlayLock>,
        val noResponse: PlayerRef?,
        val limited: Boolean
    ) {
        val granted: Boolean get() = index == null
        val places: List<ActivationLocation> get() = locations.ifEmpty { listOf(ActivationLocation.FIELD) }
    }

    private fun feedingOf(index: Int, clause: EffectClause) = Feeding(
        clause = clause, index = index, conditions = effect.conditionsFor(index), costs = effect.costsFor(index),
        commonCosts = effect.costs.size, locations = effect.locationsFor(index), playLocks = effect.playLocksFor(index),
        noResponse = effect.noResponseFor(index), limited = hasLimit(index, clause)
    )

    /**
     * 【強制】で回数の【制限】の無い誘発効果が、自分の処理（またはコスト）で起きる出来事に誘発する。エンジンは、1つの操作の中で
     * 誘発した効果を32回まで、入れ子を4段までで打ち切る（GameEngine MAX_TRIGGERS_PER_OPERATION・MAX_TRIGGER_DEPTH）が、
     * それまでは聞かずに続けて発動する。出来事はその場で知らせ、誘発はその処理の途中で、入れ子で起きる（GameEngine emitEach）。
     *
     * 言い切れるときだけ言う：【条件】の出来事が「このカードが」でなく、カードの指定・原因のカードの指定が無く、
     * 原因が「効果によって」か「自分の効果によって」か問わない。処理は「〜することができる」のまとまりでなく、場合分けの中で
     * もない。数は決まった数（1以上）。そのうえで、その出来事が起きた時点でも、また発動できると言えるものだけ（[refiresAfter]）。
     * 「効果を発動した」は、効果が自分の発動には誘発しない（GameEvent.clauseIndex）ので、カードのほかの効果か、同じカードが
     * 2枚以上あるときの話として言う（[activationLoop]）。
     */
    private fun checkSelfFeeding(f: Feeding, target: IssueTarget, prefix: String) {
        val clause = f.clause
        if (clause.mode != ActivationMode.MANDATORY || f.limited) return
        val triggers = flatten(f.conditions).filterIsInstance<EventCondition>().filter { it.window == EventWindow.IMMEDIATE }
        if (triggers.isEmpty()) return

        val checked = checkedSteps(clause.actions.size, clause.optionalSteps, clause.linkedSteps)
        for (trigger in triggers) {
            if (!trigger.answersOwnEffect()) continue
            // 「かつ」で並んだほかの【条件】が、この種類の出来事では決して満たされない（別の種類の「〜した場合」）なら、
            // この出来事では誘発しない（1つの出来事の種類は1つ）。
            if (f.conditions.any { it !== trigger && it.excludesEvent(trigger.event) }) continue
            if (trigger.event == GameEventType.ACTIVATED) {
                val message = activationLoop(f, trigger) ?: continue
                warn(target, IssueCode.SELF_FEEDING_TRIGGER, prefix + message, inGranted = f.granted)
                return
            }
            if (trigger.filters.isNotEmpty()) continue
            // コストの出来事は、払い終えて発動を知らせるときに起きる（GameEngine heldCostEvents）。そのときは、まだ処理を
            // 1つもしておらず、この発動も知らされていない。処理の出来事なら、その処理までが済んでいる。
            val cost = f.costs.indices.firstOrNull { i -> causedBy(f.costs[i]).any { it.covers(trigger) } }
            val step = clause.actions.indices.firstOrNull { i ->
                i in checked && causedBy(clause.actions[i]).any { it.covers(trigger) }
            }
            val byCost = cost != null &&
                refiresAfter(f, trigger, causedBy(f.costs[cost]).first { it.covers(trigger) }, emptyList(), activationSeen = false)
            val where = when {
                byCost && cost!! < f.commonCosts -> "共通の【コスト】の${cost + 1}つ目"
                byCost -> "【コスト】の${cost!! - f.commonCosts + 1}つ目"
                step != null && refiresAfter(
                    f, trigger, causedBy(clause.actions[step]).first { it.covers(trigger) },
                    onActivationSteps(f) + clause.actions.take(step + 1), activationSeen = true
                ) -> "【効果】の${step + 1}つ目の処理"
                else -> continue
            }
            // コストの出来事は、払い終えて発動を知らせる前に起きる。エンジンは発動を回数に数える（recordActivation）のをその
            // あとにするので、コストの出来事への誘発は、回数の【制限】を付けても、この発動の中で（入れ子で）また通る（b11 が
            // 見つけたエンジンの決まり：requests/coordinator.md）。そのときは【制限】を勧めない（勧めても止まらない）。
            val limitStops = !byCost
            warn(
                target, IssueCode.SELF_FEEDING_TRIGGER,
                prefix + "この効果は、${where}で起きる「${trigger.event.label}」に、また誘発します。" +
                    (if (limitStops) "【強制】で${COUNT_LIMIT}が無いので、" else "【強制】なので、") +
                    "1つの出来事から、発動できる間は聞かれることなく続けて発動します（同じカードが何枚もあると、" +
                    "1回の操作で何十回にもなることがあります）。" +
                    (if (limitStops) "" else "コストで起きる出来事には、この発動が回数に数えられる前に誘発するので、" +
                        "${COUNT_LIMIT}を付けても止まりません。") +
                    if (limitStops) stopAdvice("【条件】の「何が原因で起きたか」を「相手の効果によって」などに絞る")
                    else "止めるには、【強制】を【任意】にする（断れば、その操作の中ではもう聞かれません）か、【条件】の「何が原因で" +
                        "起きたか」を「相手の効果によって」などに絞ってください。",
                inGranted = f.granted
            )
            return
        }
    }

    /**
     * 「効果を発動した」に誘発する効果 [f] が続けて発動する組み合わせの文。言い切れなければ null。
     *
     * 効果は自分自身の発動には答えない（GameEngine isTriggeredByNow：event.clauseIndex）。答えるのは、同じカードの別の
     * 【強制】の効果（このカード1枚で続く：[partnerOf]）か、同じカードのもう1枚。発動を知らせるのはコストを払ったあと、
     * 処理の前（GameEngine activateClauseInner）。「この発動に対して効果を発動できない」の側は、その発動への誘発も
     * 止まる（GameEngine dispatchInner：canRespondNow）。
     */
    private fun activationLoop(f: Feeding, trigger: EventCondition): String? {
        // 与える効果なら、発動するのは受け取ったカード（どのカードかは決まっていない）。カードの指定があれば言い切れない。
        if (if (f.granted) trigger.filters.isNotEmpty() else !card.matchesStatically(trigger.filters)) return null
        val head = "この効果は「${GameEventType.ACTIVATED.label}」に誘発する【強制】の効果で、${COUNT_LIMIT}がありません。"
        val tail = "、互いの発動に答えて、発動できる間は聞かれることなく続けて発動します（1回の操作で何十回にもなることがあります）。" +
            stopAdvice(
                if (f.granted) null
                else "【条件】の「対象のカードを限定する」で、このカードが当てはまらないもの（${otherKindExample()}など）に絞る"
            )
        partnerOf(f, trigger)?.let { other ->
            return head + "このカード1枚でも、この効果と効果${EffectTextRenderer.circledNumber(other)}が" + tail
        }
        if (!refiresAfter(f, trigger, feed = null, done = emptyList(), activationSeen = true)) return null
        val same = trigger.who != PlayerRef.OPPONENT && answerable(f.noResponse, sameSide = true)
        val other = trigger.who != PlayerRef.SELF && answerable(f.noResponse, sameSide = false)
        val copies = when {
            !same && !other -> return null
            f.granted -> if (same) "この効果を受け取ったカードが2枚以上あると" else "相手のカードもこの効果を持っていると"
            same && other -> "このカードが（どちらのプレイヤーのものでも）2枚以上あると"
            same -> "このカードが自分の場などに2枚以上あると"
            else -> "相手も同じカードを使っていると"
        }
        return head + copies + tail
    }

    /**
     * このカードのほかの効果で、[f] と互いの発動に答え合うもの（このカード1枚で続く）の番号。無ければ null。
     * どちらも【強制】で回数の【制限】が無く、自分の「効果を発動した」に答え、自分の側の応答を止めず、同じ【場所】から
     * 発動でき、両方のコストを払ったあとでも、また発動できると言えるもの。
     */
    private fun partnerOf(f: Feeding, trigger: EventCondition): Int? {
        val index = f.index ?: return null
        if (trigger.who == PlayerRef.OPPONENT || !answerable(f.noResponse, sameSide = true)) return null
        return effect.clauses.indices.firstOrNull { j ->
            val other = effect.clauses[j]
            if (j == index || !other.hasWork || other.mode != ActivationMode.MANDATORY) return@firstOrNull false
            val g = feedingOf(j, other)
            if (g.limited || !answerable(g.noResponse, sameSide = true)) return@firstOrNull false
            if (g.places.none { it in f.places }) return@firstOrNull false
            val answer = flatten(g.conditions).filterIsInstance<EventCondition>().firstOrNull {
                it.window == EventWindow.IMMEDIATE && it.event == GameEventType.ACTIVATED && it.who != PlayerRef.OPPONENT &&
                    it.answersOwnEffect() && card.matchesStatically(it.filters) &&
                    g.conditions.none { c -> c !== it && c.excludesEvent(GameEventType.ACTIVATED) }
            } ?: return@firstOrNull false
            // 互いの発動を知らせる前に、両方のコストが払われている。
            val costs = f.costs + g.costs
            refiresAfter(f, trigger, null, emptyList(), activationSeen = true, costs = costs) &&
                refiresAfter(g, answer, null, emptyList(), activationSeen = true, costs = costs)
        }
    }

    /** 「この発動に対して効果を発動できない」が [blocked] の発動に、発動したプレイヤーの側（[sameSide]）か相手が答えられるか。 */
    private fun answerable(blocked: PlayerRef?, sameSide: Boolean): Boolean = when (blocked) {
        null -> true
        PlayerRef.BOTH -> false
        PlayerRef.SELF -> !sameSide
        PlayerRef.OPPONENT -> sameSide
    }

    /** 直し方の文。[middle] は、カードの書き方に合わせた、もう1つの止め方（無ければ null）。 */
    private fun stopAdvice(middle: String?): String =
        "止めるには、【強制】を【任意】にする（断れば、その操作の中ではもう聞かれません）か、" +
            (middle?.let { "${it}か、" } ?: "") + "【制限】に「1ターンに1度」などを付けてください。"

    /** このカードが当てはまらない、カードの種類の例。 */
    private fun otherKindExample(): String = if (card.kind == CardKind.SPELL) "「罠カード」" else "「魔法カード」"

    /**
     * 魔法・罠の効果を、まだ表になっていないカードで発動すると、それがカードの発動になり、【発動時】の効果を先に処理する
     * （GameEngine activateClauseInner：isCardActivation）。その処理も、また誘発する時点までに済んでいる。
     */
    private fun onActivationSteps(f: Feeding): List<Action> =
        if (f.granted || card.kind == CardKind.MONSTER) emptyList()
        else effect.onActivationClauses().flatMap { effect.clauses[it].actions + effect.clauses[it].branches.flatMap { b -> b.actions } }

    /**
     * [f] の効果が、自分の出来事（[feed]。「効果を発動した」なら null）が起きた時点で、また発動できると言えるか。
     * [done] はそのときまでに済んでいる処理、[costs] は払ってあるコスト、[activationSeen] はこの発動がもう知らされて
     * いるか（処理の出来事なら知らされている。コストの出来事は、発動を知らせる前に起きる）。
     *
     * 言い切れないときは false（注意しない）：
     * - このカードが、コストや済んだ処理で【場所】の外へ動く・裏側になるかもしれない（手札の「このカードを捨てて」、
     *   「このカードを手札に戻し、〜」など。GameEngine isTriggeredByNow：canActivateFrom・裏側のカード）。
     * - 【制限】の縛り（「このカードを発動するターン、〜できない」）を、この発動で破る（GameEngine brokenPlayLock。誘発にも
     *   掛かる）。縛りは発動したときに掛かる（GameEngine applyPlayLocks）ので、済んだ処理の「〜できなくする」と同じく、
     *   自分の処理（特殊召喚など）を縛って、また発動するときに最後まで処理できなくするかもしれない。
     * - 【条件】の状態（ライフ・カウンター・カードの枚数）が、払ったコストや済んだ処理で当てはまらなくなるかもしれない
     *   （「自分のモンスターゾーンのカードが1枚以下」で、トークンを出す、など）。
     */
    private fun refiresAfter(
        f: Feeding,
        trigger: EventCondition,
        feed: Caused?,
        done: List<Action>,
        activationSeen: Boolean,
        costs: List<Cost> = f.costs
    ): Boolean {
        val here = zonesOf(f)
        val moves = costs.map { selfMoveOf(it, f) } + done.map { selfMoveOf(it, f, here) }
        if (SelfMove.OUT in moves) return false
        if (f.playLocks.any { lockBrokenByOwn(it, activationSeen, f.granted) }) return false
        val all = f.clause.actions + f.clause.branches.flatMap { it.actions }
        val restrictions = f.playLocks.map { it.kind } + done.filterIsInstance<RestrictAction>().map { it.kind }
        if (restrictions.any { restrictsOwn(it, f.costs, all) }) return false
        val changes = Changes(costs, done, here, selfMoved = SelfMove.WITHIN in moves)
        return f.conditions.all { it === trigger || holdsAgain(it, trigger, feed, changes) }
    }

    /** このカード自身が動くか：動かない・【場所】の中で、また発動できる所へ動く・【場所】の外へ動くか裏側になる（かもしれない）。 */
    private enum class SelfMove { NONE, WITHIN, OUT }

    /** 【場所】にあるこのカードの居場所（領域）。与える効果なら、受け取ったカードの種類は決まっていない。 */
    private fun zonesOf(f: Feeding): Set<ZoneType> = f.places.flatMap { place ->
        when (place) {
            ActivationLocation.HAND -> listOf(ZoneType.HAND)
            ActivationLocation.GRAVEYARD -> listOf(ZoneType.GRAVEYARD)
            ActivationLocation.BANISHED -> listOf(ZoneType.BANISHED)
            ActivationLocation.FIELD -> listOfNotNull(
                ZoneType.FIELD,
                ZoneType.MONSTER_ZONE.takeIf { f.granted || card.kind == CardKind.MONSTER },
                ZoneType.SPELL_TRAP_ZONE.takeIf { f.granted || card.kind != CardKind.MONSTER }
            )
        }
    }.toSet()

    /**
     * 行き先 [zone] に着いたこのカードが、【場所】の中にいて、そこからまた発動できるか（GameEngine canActivateFrom）。
     * フィールドは、モンスターが表側で特殊召喚されたときだけ（与える効果なら、受け取ったカードの種類が分からない）。
     */
    private fun landsWithin(zone: ZoneType, f: Feeding): Boolean = when (zone) {
        ZoneType.HAND -> ActivationLocation.HAND in f.places
        ZoneType.GRAVEYARD -> ActivationLocation.GRAVEYARD in f.places
        ZoneType.BANISHED -> ActivationLocation.BANISHED in f.places
        ZoneType.MONSTER_ZONE -> !f.granted && card.kind == CardKind.MONSTER && ActivationLocation.FIELD in f.places
        else -> false
    }

    /**
     * コスト [cost] が、発動するこのカード自身を動かすか。コストの候補は、ほかには発動するカード自身を含まない
     * （GameEngine costStep：excluding）。「このカード」を動かす【コスト】（対象指定のもの）は払えない。
     */
    private fun selfMoveOf(cost: Cost, f: Feeding): SelfMove = when {
        cost is DiscardSelfCost ->
            if (landsWithin(if (cost.banish) ZoneType.BANISHED else ZoneType.GRAVEYARD, f)) SelfMove.WITHIN else SelfMove.OUT
        cost is MoveCost && cost.scope.selfOnly -> SelfMove.OUT
        else -> SelfMove.NONE
    }

    /**
     * 処理 [action] が、【場所】（領域 [here]）にあるこのカードを動かす・裏側にするかもしれないか。「このカード」か、
     * 「このカードを除く」の無い、このカードがいる領域の自分（お互い）のカードを指すもの。カードの指定にこのカードが
     * 決して当てはまらないなら外す（与える効果なら、受け取ったカードは分からないので外さない）。動いても【場所】の中で
     * また発動できる所（手札へ戻す処理で、【場所】に手札があるなど）なら [SelfMove.WITHIN]。
     */
    private fun selfMoveOf(action: Action, f: Feeding, here: Set<ZoneType>): SelfMove {
        fun takes(scope: CardScope): Boolean = scope.selfOnly || (
            scope.triggerCard == null && !scope.excludeSelf && scope.who != PlayerRef.OPPONENT &&
                scope.zoneList.any { it in here } && (f.granted || scope.filters.none { card.staticMatch(it) == false })
            )
        fun to(scope: CardScope, zone: ZoneType?): SelfMove = when {
            !takes(scope) -> SelfMove.NONE
            zone != null && landsWithin(zone, f) -> SelfMove.WITHIN
            else -> SelfMove.OUT
        }
        return when (action) {
            is ToHandAction -> to(action.scope, ZoneType.HAND)
            is ToGraveAction -> to(action.scope, ZoneType.GRAVEYARD)
            is BanishAction -> to(action.scope, ZoneType.BANISHED)
            // 表側で自分の場に出すときだけ、フィールドで続けて発動できる（裏側のモンスターは発動しない）。
            is SpecialSummonAction -> to(
                action.scope,
                ZoneType.MONSTER_ZONE.takeIf { action.controller == PlayerRef.SELF && action.choices.none { it.isFaceDown } }
            )
            // 墓地のカードは破壊できない（墓地で「このカードを破壊する」を最後まで処理できない）、デッキからは発動しない、
            // 魔法・罠ゾーンに置いたカードはそのターン発動できない・伏せたカードは発動しない、と言い切れないので、外へ動くとする。
            is DestroyAction -> to(action.scope, null)
            is ToDeckAction -> to(action.scope, null)
            is SetSpellTrapAction -> to(action.scope, null)
            is PlaceSpellTrapAction -> to(action.scope, null)
            is ChangePositionAction -> if (action.position.isFaceDown) to(action.scope, null) else SelfMove.NONE
            is MaterialSummonAction -> if (takes(action.summon) || takes(action.material)) SelfMove.OUT else SelfMove.NONE
            is DiscardAction -> when {
                ZoneType.HAND !in here || action.who == PlayerRef.OPPONENT -> SelfMove.NONE
                landsWithin(ZoneType.GRAVEYARD, f) -> SelfMove.WITHIN
                else -> SelfMove.OUT
            }
            // 発動させたカードが何をするかは、ここでは分からない。
            is ActivateCardAction -> SelfMove.OUT
            else -> SelfMove.NONE
        }
    }

    /**
     * 【制限】の縛り [lock] を、この効果の発動（[activationSeen]）で破るかもしれないか。エンジンは、縛られることをその
     * ターンにもうしていれば、誘発しても発動させない（GameEngine brokenPlayLock は、召喚・特殊召喚・攻撃宣言・発動の
     * 出来事を見る。自分の処理の特殊召喚は [restrictsOwn] が見る）。
     */
    private fun lockBrokenByOwn(lock: PlayLock, activationSeen: Boolean, granted: Boolean): Boolean {
        val kind = lock.kind
        if (!activationSeen || lock.who == PlayerRef.OPPONENT || kind !in ACTIVATION_KINDS) return false
        // 与える効果なら、受け取ったカードの種類も中身も分からない。
        if (granted) return true
        val ownKind = when (card.kind) {
            CardKind.MONSTER -> RestrictionKind.ACTIVATE_MONSTER_EFFECT
            CardKind.SPELL -> RestrictionKind.ACTIVATE_SPELL
            CardKind.TRAP -> RestrictionKind.ACTIVATE_TRAP
        }
        if (kind != RestrictionKind.ACTIVATE_ANY && kind != ownKind) return false
        val matches = card.staticMatchAll(lock.filters) ?: return true
        return if (lock.except) !matches else matches
    }

    /**
     * 掛かった「〜できない」（種類 [kind]）が、この効果のコスト [costs] か処理 [all] を縛るかもしれないか。縛られた処理は、
     * また発動するときの「最後まで処理できるか」を満たさないかもしれない。誰に掛かるか・カードの指定は見ない。
     */
    private fun restrictsOwn(kind: RestrictionKind, costs: List<Cost>, all: List<Action>): Boolean = when (kind) {
        RestrictionKind.SPECIAL_SUMMON, RestrictionKind.ANY_SUMMON ->
            all.any { it is SpecialSummonAction || it is CreateTokenAction || it is MaterialSummonAction }
        RestrictionKind.TRIBUTE -> costs.any { it is TributeCost } || all.any { it is MaterialSummonAction }
        RestrictionKind.CHANGE_POSITION -> all.any { it is ChangePositionAction }
        in ACTIVATION_KINDS -> all.any { it is ActivateCardAction }
        else -> false
    }

    /**
     * 誘発し直す時点までに払ったコストと、済んだ処理。[here] は【場所】にあるこのカードの居場所、[selfMoved] はこのカードが
     * 【場所】の中で動いたか（動くとカウンターは取り除かれ、居場所の【条件】も変わる）。
     */
    private class Changes(val costs: List<Cost>, val steps: List<Action>, val here: Set<ZoneType>, val selfMoved: Boolean)

    /**
     * 【条件】[condition] が、誘発し直す時点でもまだ当てはまると言えるか（1度目の発動では当てはまっていた）。
     * 出来事 [feed] が満たす「〜した場合」・「〜したターン」・フェイズ・このカードの場所（このカードが動いていなければ）は、
     * そのまま当てはまる。ライフ・カウンター・カードの枚数は、コストと済んだ処理がそれを変えないか、当てはまる向きに
     * だけ変えるなら当てはまる（[stateHolds]）。
     */
    private fun holdsAgain(condition: Condition, trigger: EventCondition, feed: Caused?, changes: Changes): Boolean =
        when (condition) {
            is AnyOfCondition -> {
                val inside = flatten(condition.conditions)
                inside.any { it === trigger || (it is EventCondition && satisfiedBy(it, feed)) } ||
                    (inside.isNotEmpty() && inside.all { stateHolds(it, changes) })
            }
            is EventCondition -> condition.window == EventWindow.THIS_TURN || satisfiedBy(condition, feed)
            else -> stateHolds(condition, changes)
        }

    /** 自分の出来事 [feed] が、「〜した場合」[condition] に当てはまると言えるか。 */
    private fun satisfiedBy(condition: EventCondition, feed: Caused?): Boolean =
        feed != null && condition.window == EventWindow.IMMEDIATE && condition.answersOwnEffect() &&
            condition.filters.isEmpty() && feed.covers(condition)

    /**
     * 状態の【条件】が、コストと済んだ処理 [changes] のあとでもまだ当てはまると言えるか。「〜した場合」（いま起きた出来事に
     * 当てはめる）は、ここでは言えない。「〜したターン」は一度起きれば変わらない。
     */
    private fun stateHolds(condition: Condition, changes: Changes): Boolean = when (condition) {
        is EventCondition -> condition.window == EventWindow.THIS_TURN
        // フェイズは、1つの操作の中では進まない（効果で進めるのは、発動の処理が全部終わってから：GameEngine flushPendingAdvance）。
        is PhaseCondition -> true
        is SelfZoneCondition -> !changes.selfMoved
        is LifeCondition -> lifeChanges(changes).all { (who, up) -> !overlaps(who, condition.who) || keeps(condition.cmp, up) }
        is CounterCondition -> !changes.selfMoved && counterChanges(changes, condition.counterId).all { up -> keeps(condition.cmp, up) }
        is CardExistsCondition -> {
            val scope = condition.scope
            val zones = if (scope.selfOnly) changes.here.toList() else scope.zoneList
            val who = if (scope.selfOnly) PlayerRef.SELF else scope.who
            cardsTouched(changes).none { it.touches(who, zones) }
        }
        is ZoneCountCondition -> cardsTouched(changes).none { it.touches(condition.who, listOf(condition.zone)) }
        is AnyOfCondition -> flatten(condition.conditions).let { it.isNotEmpty() && it.all { c -> stateHolds(c, changes) } }
    }

    /** 増える（[up]）・減るだけの変化で、比べ方 [cmp] がずっと当てはまったままか。 */
    private fun keeps(cmp: Cmp, up: Boolean): Boolean =
        if (up) cmp == Cmp.GE || cmp == Cmp.GT else cmp == Cmp.LE || cmp == Cmp.LT

    /** ライフを変えるもの：誰の、増える（true）か減る（false）か。回復・ダメージは0以下なら何もしない（GameEngine recoverLife・dealDamage）。 */
    private fun lifeChanges(changes: Changes): List<Pair<PlayerRef, Boolean>> =
        changes.costs.filterIsInstance<PayLifeCost>().map { PlayerRef.SELF to false } +
            changes.steps.mapNotNull {
                when (it) {
                    is RecoverAction -> it.who to true
                    is DamageAction -> it.who to false
                    else -> null
                }
            }

    /** 種類 [counterId] のカウンターの数を変えるもの：増える（true）か減る（false）か。種類を書かなければ、既定の種類。 */
    private fun counterChanges(changes: Changes, counterId: String?): List<Boolean> {
        fun same(id: String?) = (id ?: "") == (counterId ?: "")
        return changes.costs.mapNotNull { if (it is CounterCost && same(it.counterId)) false else null } +
            changes.steps.mapNotNull {
                when {
                    it is AddCounterAction && same(it.counterId) -> true
                    it is RemoveCounterAction && same(it.counterId) -> false
                    else -> null
                }
            }
    }

    /** 誰の、どの領域（null ならどこでも）のカードが変わるかもしれないか。 */
    private class Spot(val who: PlayerRef, val zone: ZoneType?) {
        /** [who] の [zones] のカードの数・中身に触れるか。フィールドは、モンスターゾーンと魔法・罠ゾーンを合わせた所。 */
        fun touches(who: PlayerRef, zones: List<ZoneType>): Boolean =
            overlaps(this.who, who) && (zone == null || zones.any { overlapsZone(it, zone) })
    }

    /**
     * コストと済んだ処理が、置き場所・枚数・表示形式・攻撃力を変えるかもしれない、誰のどの領域のカードか。動いた先
     * （持ち主の手札・墓地など）も、動いたカードの持ち主の領域として数える。何をするか分からないもの（発動させる・
     * 無効にして破壊する・素材を送る）は、どこでも。
     */
    private fun cardsTouched(changes: Changes): List<Spot> {
        val spots = ArrayList<Spot>()
        fun add(who: PlayerRef, vararg zones: ZoneType) = zones.forEach { spots += Spot(who, it) }
        fun scope(scope: CardScope, vararg to: ZoneType) = when {
            scope.selfOnly -> { changes.here.forEach { add(PlayerRef.SELF, it) }; add(PlayerRef.SELF, *to) }
            scope.triggerCard != null -> spots += Spot(PlayerRef.BOTH, null)
            else -> { scope.zoneList.forEach { add(scope.who, it) }; add(scope.who, *to) }
        }
        changes.costs.forEach { cost ->
            when (cost) {
                is DiscardCost -> add(PlayerRef.SELF, ZoneType.HAND, ZoneType.GRAVEYARD)
                is TributeCost -> add(PlayerRef.SELF, ZoneType.MONSTER_ZONE, ZoneType.GRAVEYARD)
                is MillCost -> add(PlayerRef.SELF, ZoneType.DECK, ZoneType.GRAVEYARD)
                is BanishFromGraveCost -> add(PlayerRef.SELF, ZoneType.GRAVEYARD, ZoneType.BANISHED)
                is DiscardSelfCost -> {
                    changes.here.forEach { add(PlayerRef.SELF, it) }
                    add(PlayerRef.SELF, if (cost.banish) ZoneType.BANISHED else ZoneType.GRAVEYARD)
                }
                is MoveCost -> scope(cost.scope, *moveZones(cost.destination))
                is PayLifeCost, is CounterCost, is RevealCost -> Unit
            }
        }
        changes.steps.forEach { step ->
            when (step) {
                is DrawAction -> add(step.who, ZoneType.DECK, ZoneType.HAND)
                is MillAction -> add(step.who, ZoneType.DECK, ZoneType.GRAVEYARD)
                is DiscardAction -> add(step.who, ZoneType.HAND, ZoneType.GRAVEYARD)
                is DestroyAction -> scope(step.scope, ZoneType.GRAVEYARD)
                is BanishAction -> scope(step.scope, ZoneType.BANISHED)
                is ToHandAction -> scope(step.scope, ZoneType.HAND)
                is ToGraveAction -> scope(step.scope, ZoneType.GRAVEYARD)
                is ToDeckAction -> scope(step.scope, ZoneType.DECK)
                is SetSpellTrapAction -> scope(step.scope, ZoneType.SPELL_TRAP_ZONE)
                is PlaceSpellTrapAction -> scope(step.scope, ZoneType.SPELL_TRAP_ZONE)
                is ChangePositionAction -> scope(step.scope)
                is ModifyStatAction -> scope(step.scope)
                is SpecialSummonAction -> { scope(step.scope); add(step.controller, ZoneType.MONSTER_ZONE) }
                is CreateTokenAction -> add(step.controller, ZoneType.MONSTER_ZONE)
                is MaterialSummonAction, is ActivateCardAction, NegateAction, is GrantEffectAction -> spots += Spot(PlayerRef.BOTH, null)
                else -> Unit
            }
        }
        return spots
    }

    private fun moveZones(to: MoveDestination): Array<ZoneType> = when (to) {
        MoveDestination.GRAVEYARD -> arrayOf(ZoneType.GRAVEYARD)
        MoveDestination.BANISHED -> arrayOf(ZoneType.BANISHED)
        MoveDestination.HAND -> arrayOf(ZoneType.HAND)
        MoveDestination.DECK_TOP, MoveDestination.DECK_BOTTOM -> arrayOf(ZoneType.DECK)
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

        val ACTIVATION_KINDS = setOf(
            RestrictionKind.ACTIVATE_ANY, RestrictionKind.ACTIVATE_MONSTER_EFFECT,
            RestrictionKind.ACTIVATE_SPELL, RestrictionKind.ACTIVATE_TRAP
        )

        /** 回数の【制限】。【制限】の欄には、「この発動に対して〜」や「このカードを発動するターン、〜」も書けるので、どれかを言う。 */
        const val COUNT_LIMIT = "回数の【制限】（「1ターンに1度」など）"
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
 * [checkedSteps] のうち、エンジンの見積もりが必ず見る処理の番号。決着をつけうるダメージ（[mayEndDuel]）より後ろは、そのダメージで
 * ライフが0になる盤面では見積もりが止まり、見ない（GameEngine estimateStep の DamageAction：[requiredSteps] と同じ。b11 の依頼）。
 * そこより後ろのドロー・捨てる・デッキから送る枚数と「無効にする」は、「必ず確かめる」とは言えない。
 */
internal fun countedSteps(actions: List<Action>, optionalSteps: List<Int>, linkedSteps: List<Int>): Set<Int> {
    val checked = checkedSteps(actions.size, optionalSteps, linkedSteps)
    val firstEnding = actions.indices.firstOrNull { it in checked && actions[it].mayEndDuel() } ?: actions.size
    return checked.filter { it <= firstEnding }.toSet()
}

/**
 * カードの決まった中身だけで、[filters] にこのカードが当てはまるか（GameEngine matches と同じ）。攻撃力・表示形式など、
 * デュエルの中で変わるものを見るフィルタがあれば false（言い切れない）。
 */
internal fun CardDef.matchesStatically(filters: List<CardFilter>): Boolean = filters.all { staticMatch(it) == true }

/** 「自分・相手・お互い」の2つが、同じプレイヤーを含むか。 */
private fun overlaps(a: PlayerRef, b: PlayerRef): Boolean = a == PlayerRef.BOTH || b == PlayerRef.BOTH || a == b

/** 2つの領域が重なるか。フィールドは、モンスターゾーンと魔法・罠ゾーンを合わせた所。 */
private fun overlapsZone(a: ZoneType, b: ZoneType): Boolean {
    val parts = setOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE)
    return a == b || (a == ZoneType.FIELD && b in parts) || (b == ZoneType.FIELD && a in parts)
}

/** カードの決まった中身だけで、[filters] の全部に当てはまる（true）・どれかに決して当てはまらない（false）。言い切れなければ null。 */
private fun CardDef.staticMatchAll(filters: List<CardFilter>): Boolean? {
    val each = filters.map { staticMatch(it) }
    return when {
        each.any { it == false } -> false
        each.all { it == true } -> true
        else -> null
    }
}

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
