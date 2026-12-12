package com.cardforge.model

// ---------------------------------------------------------------------------
// エンジンが決して行わない書き方を見つける（validateCard の一部）。
//
// 編集画面では書けるのに、デュエルでは何も起きない組み合わせがある。何も言わずに保存すると、
// 遊ぶ人は「ゲームが壊れている」と思ってしまう。ここでは、エンジン（game/GameEngine.kt）の決まりから
// 「どんな盤面でも働かない」と言い切れるものだけを、印（[IssueCode]）つきの注意として出す。
// 保存は止めない（前から保存してあるカードも、そのまま読み込めて保存できる）。
//
// 言い切れる理由は、それぞれの判定の説明に書いた（エンジンのどこがそうしているか）。
// 「働くが、思ったとおりでないかもしれない」ものは、neverWorks = false の印で添え書きとして出す。
// ---------------------------------------------------------------------------

/**
 * [card] の効果 [effect] を調べ、エンジンが決して行わない欄を [issues] に足す。
 * [validateCard] から呼ぶ。
 */
internal class EngineRuleChecker(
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
        checkCommon()
        effect.clauses.forEachIndexed { index, clause -> checkClause(index, clause) }
    }

    // ---- 共通の欄 -----------------------------------------------------------

    private fun checkCommon() {
        // 共通の【コスト】は、永続でない全ての効果と、カードの発動（魔法・罠）に掛かる。
        // 永続の効果しか持たないモンスターでは、どこにも掛からない（払う場面が無い）。
        val costUsed = card.kind != CardKind.MONSTER || effect.clauses.any { !it.mode.isContinuous }
        effect.costs.forEachIndexed { i, cost ->
            if (costUsed && isSelfMove(cost)) {
                warn(
                    IssueTarget.Common(EffectPart.COST, i), IssueCode.SELF_MOVE_COST,
                    SELF_MOVE_COST_TEXT + "この【コスト】が掛かる効果は、どれも発動できません。" + selfMoveFix(cost),
                    effectNeverRuns = true
                )
            }
        }
        // 共通の【条件】は、全ての効果（永続も）とカードの発動に掛かる。
        effect.conditions.forEachIndexed { i, condition ->
            checkPlayerEvent(
                condition, IssueTarget.Common(EffectPart.CONDITION, i),
                holderKnown = true, place = ConditionPlace.COMMON
            )
        }
    }

    // ---- ①②…の効果 ------------------------------------------------------------

    private fun checkClause(index: Int, clause: EffectClause) {
        val at = { part: EffectPart, item: Int? -> IssueTarget.Clause(index, part, item) }

        if (!clause.mode.isContinuous) {
            // 永続の効果の【コスト】は使われない（CardValidation が別に注意する）。
            clause.costs.forEachIndexed { i, cost ->
                if (isSelfMove(cost)) {
                    val tail = if (clause.mode.isOnActivation) "カードを発動しても、この効果は処理されません。"
                    else "この効果は発動できません。"
                    warn(at(EffectPart.COST, i), IssueCode.SELF_MOVE_COST, SELF_MOVE_COST_TEXT + tail + selfMoveFix(cost), effectNeverRuns = true)
                }
            }
        }
        clause.conditions.forEachIndexed { i, condition ->
            // 永続の効果の「〜した場合」は、CardValidation が保存できない問題として出している。重ねて言わない。
            if (clause.mode.isContinuous && condition is EventCondition && condition.window == EventWindow.IMMEDIATE) {
                return@forEachIndexed
            }
            checkPlayerEvent(
                condition, at(EffectPart.CONDITION, i), holderKnown = true, place = ConditionPlace.CLAUSE,
                mode = clause.mode
            )
        }
        if (clause.mode.isStandalone) checkSentFromFieldOnly(index, clause)

        if (clause.mode.isContinuous) {
            clause.actions.forEachIndexed { i, action ->
                checkContinuousStep(action, at(EffectPart.STEP, i), granted = null)
            }
            clause.branches.forEachIndexed { b, branch ->
                if (branch.actions.isEmpty()) return@forEachIndexed
                warn(
                    IssueTarget.Clause(index, EffectPart.BRANCH, b), IssueCode.CONTINUOUS_BRANCH,
                    "永続の効果では、場合分けは使われません（中の処理は行われません）。" +
                        "場合分けを使うなら、別の効果にして発動タイプを${activatedModes()}にしてください。"
                )
            }
            return
        }

        val required = requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        val selfOffField = selfOffFieldWhenActivated(index, clause)
        clause.actions.forEachIndexed { i, action ->
            checkActivatedStep(
                action, at(EffectPart.STEP, i), required = i in required, ownClause = true, grantedAt = null,
                selfOffField = selfOffField
            )
        }
        clause.branches.forEachIndexed { b, branch ->
            branch.conditions.forEachIndexed { i, condition ->
                checkPlayerEvent(
                    condition, IssueTarget.Clause(index, EffectPart.CONDITION, i, b),
                    holderKnown = true, place = ConditionPlace.BRANCH
                )
            }
            branch.actions.forEachIndexed { i, action ->
                checkActivatedStep(
                    action, IssueTarget.Clause(index, EffectPart.STEP, i, b),
                    required = false, ownClause = true, grantedAt = null
                )
            }
        }
    }

    /**
     * 永続の効果の処理。エンジンが永続の効果から読むのは、攻撃力・守備力の増減、耐性、攻撃の封じ、
     * 〜できない・〜できる、効果の付与、処理の差し替えだけ（GameEngine の activeContinuous を読む所）。
     * 永続の効果は発動しないので（activatableClauses・isTriggeredBy は isStandalone だけ、
     * カードの発動は「発動時」の効果だけを処理する）、ほかの処理は一度も行われない。
     */
    private fun checkContinuousStep(action: Action, target: IssueTarget, granted: Int?) {
        when (action) {
            is ModifyStatAction, is GrantProtectionAction, is PreventAttackAction,
            is RestrictAction, is PermitAction, is ReplaceDestinationAction -> Unit
            // 古い書き方の召喚の制限は、CardValidation が別の文で注意する。
            is RestrictSummonAction -> Unit
            is GrantEffectAction -> if (granted == null) checkGrant(action, target)
            else -> {
                val message = if (granted == null) {
                    "永続の効果では、この処理は行われません（$CONTINUOUS_KINDS）。" +
                        "この処理をするなら、別の効果にして発動タイプを${activatedModes()}にしてください。"
                } else {
                    "与える効果は永続なので、その${granted + 1}つ目の処理は行われません（$CONTINUOUS_KINDS）。" +
                        "与える効果の発動タイプを「任意」か「強制」にしてください。"
                }
                warn(target, IssueCode.CONTINUOUS_ONE_SHOT, message, inGranted = granted != null)
            }
        }
    }

    /**
     * 発動する効果（任意・強制・発動時）の処理。
     *
     * [required] は、エンジンが「最後まで処理できるか」（canResolveActions）で対象の数を数える処理か。
     * そういう処理に当てはまるカードが決して無いなら、効果そのものが発動できない。
     * [ownClause] が false（与える効果の中）なら「このカード」が誰かは受け取ったカードで決まるので、
     * 「このカード自身」を指す処理は見ない。
     * [grantedAt] は、与える効果の中の処理なら、その処理の呼び名（「与える効果の2つ目の処理：」）。[target] は与える処理なので、
     * どの処理のことかは文の頭で言う。
     * [selfOffField] は、この効果を発動するときに、このカード自身が決してフィールドに無いなら、その【場所】（[selfOffFieldWhenActivated]）。
     */
    private fun checkActivatedStep(
        action: Action,
        target: IssueTarget,
        required: Boolean,
        ownClause: Boolean,
        grantedAt: String?,
        selfOffField: String? = null
    ) {
        val inGranted = grantedAt != null
        val prefix = grantedAt.orEmpty()
        when (action) {
            // 効果の付与・処理の差し替えは、永続の効果からしか読まれない（発動した効果ではログに一言書くだけ）。
            is GrantEffectAction -> warn(
                target, IssueCode.GRANT_NOT_CONTINUOUS,
                if (inGranted) {
                    // 与える効果の中では、どうしても働かない。「永続」に移すよう勧めると、与える効果の中の「効果を与える」
                    // （GRANT_INSIDE_GRANT: 与える効果ごと与えられない）や永続の場合分け（CONTINUOUS_BRANCH）になり、堂々巡りになる。
                    prefix + "与える効果の中では「効果を与える」は使えません（何も与えません）。外してください。"
                } else {
                    "「効果を与える」は、発動タイプが「永続」の効果でだけ働きます。この効果では何も与えません。" +
                        "「永続」の効果に移してください。"
                },
                inGranted = inGranted
            )

            is ReplaceDestinationAction -> warn(
                target, IssueCode.REPLACE_NOT_CONTINUOUS,
                prefix + "「墓地へ送られる代わりに」は、発動タイプが「永続」の効果でだけ働きます。この効果では何も差し替えません。" +
                    "「永続」の効果に移してください。",
                inGranted = inGranted
            )

            is ModifyStatAction, is ChangePositionAction, is PreventAttackAction,
            is AddCounterAction, is RemoveCounterAction, is GrantProtectionAction ->
                checkFieldOnly(action, target, required, ownClause, prefix, inGranted, selfOffField)

            is ActivateCardAction -> checkActivateCard(action, target, required, prefix, inGranted)

            is ExtraSummonAction ->
                if (action.who == PlayerRef.OPPONENT) {
                    // 通常召喚できる回数は、毎ターンのはじめに両方とも1回へ戻る（startNextTurn）。
                    warn(
                        target, IssueCode.EXTRA_SUMMON_FOR_OPPONENT,
                        prefix + "通常召喚できる回数は、毎ターンのはじめに1回へ戻ります。相手の回数を増やしても、" +
                            "自分のターンに処理すると、相手のターンが来る前に戻ってしまいます（相手のターンに処理したときだけ使えます）。" +
                            "相手のターンに発動する効果（罠・誘発即時・相手の行動への誘発）に書いてください。",
                        inGranted = inGranted
                    )
                }

            is CreateTokenAction -> {
                val n = (action.countSpec as? FixedValue)?.value ?: 0
                if (n > DeckRules.ZONE_COUNT) {
                    warn(
                        target, IssueCode.TOO_MANY_TOKENS,
                        prefix + "モンスターゾーンは${DeckRules.ZONE_COUNT}つなので、トークンは一度に${DeckRules.ZONE_COUNT}体までしか出ません" +
                            "（空いているゾーンが無くなると、そこで止まります）。出す数を${DeckRules.ZONE_COUNT}以下にしてください。",
                        inGranted = inGranted
                    )
                }
            }

            is MaterialSummonAction ->
                if (action.requirement != MaterialRequirement.COUNT) {
                    // レベルを数える素材召喚は、発動した人が知ってよいカードだけを使う（GameEngine knownForMaterial）。
                    // 出すモンスターの候補は、エンジンがモンスターだけに絞る（materialTargets）。
                    val parts = listOfNotNull(
                        hiddenLevelsPart(action.summon, "特殊召喚するモンスター", "選べません", "選べます", monstersOnly = true),
                        hiddenLevelsPart(action.material, "素材にするカード", "素材にできません", "使えます", monstersOnly = false)
                    )
                    if (parts.isNotEmpty()) {
                        warn(
                            target, IssueCode.MATERIAL_HIDDEN_LEVELS,
                            prefix + "レベルを数える素材召喚では、相手の中身の見えないカードは使えません。" + parts.joinToString(""),
                            inGranted = inGranted
                        )
                    }
                }

            else -> Unit
        }
    }

    /**
     * 攻撃力・守備力の増減、表示形式、攻撃の封じはモンスターゾーンのモンスターにだけ、カウンターと耐性は
     * フィールドのカードにだけ効く（GameEngine canHandle）。当てはまらないカードは候補に出ず、
     * 「最後まで処理できるか」でも数えない。
     */
    private fun checkFieldOnly(
        action: Action,
        target: IssueTarget,
        required: Boolean,
        ownClause: Boolean,
        prefix: String,
        inGranted: Boolean,
        selfOffField: String?
    ) {
        val scope = scopeOfFieldOnly(action) ?: return
        val monsterZoneOnly = action is ModifyStatAction || action is ChangePositionAction || action is PreventAttackAction
        val what = when (action) {
            is ModifyStatAction -> "「攻撃力・守備力を変化させる」"
            is ChangePositionAction -> "「表示形式を変更する」"
            is PreventAttackAction -> "「攻撃できなくする」"
            is AddCounterAction -> "「カウンターを乗せる」"
            is RemoveCounterAction -> "「カウンターを取り除く」"
            else -> "「耐性を与える」"
        }
        val where = if (monsterZoneOnly) "モンスターゾーンのモンスター" else "フィールドのカード"
        val reach = if (monsterZoneOnly) MONSTER_REACH else FIELD_REACH
        val outcome = if (required) "この効果は発動できません。" else "この処理は何もしません。"

        if (scope.selfOnly) {
            // 与える効果の「このカード」は受け取ったカードなので見ない。
            if (!ownClause) return
            // 魔法・罠カードは、モンスターゾーンに置かれることが無い。
            if (monsterZoneOnly && card.kind != CardKind.MONSTER) {
                warn(
                    target, IssueCode.OFF_FIELD_TARGET,
                    prefix + "${what}は${where}にだけ効きます。${card.kind.label}カード自身には効かないので、$outcome" +
                        "対象を選び直してください。",
                    effectNeverRuns = required, inGranted = inGranted
                )
                return
            }
            // 【場所】がフィールドでない効果では、発動するときこのカードはフィールドに無い。エンジンは発動する前に
            // 「最後まで処理できるか」でこの処理の対象を数え、このカードを数えないので、効果は発動できない。
            // 数えない処理（カウンター、「〜することができる」など）は、処理するまでに別のカードの誘発でこのカードが
            // 場に戻ることがあり（墓地から特殊召喚される、など）、「何もしない」と言い切れないので言わない。
            if (required && selfOffField != null) {
                warn(
                    target, IssueCode.OFF_FIELD_TARGET,
                    prefix + "${what}は${where}にだけ効きます。この効果の【場所】は${selfOffField}なので、発動するとき、" +
                        "このカード自身はフィールドにありません。この効果は発動できません。" +
                        "【場所】に「フィールド」を選ぶか、対象を選び直してください。",
                    effectNeverRuns = true
                )
            }
            return
        }
        if (scope.triggerCard != null) return
        val zones = scope.zoneList
        val reached = zones.filter { it in reach }
        val missed = zones.filterNot { it in reach }
        if (reached.isEmpty()) {
            warn(
                target, IssueCode.OFF_FIELD_TARGET,
                prefix + "${what}は${where}にだけ効きます。対象の場所が${zoneText(zones)}なので当てはまるカードが無く、$outcome" +
                    "対象の場所に${if (monsterZoneOnly) "モンスターゾーン" else "フィールド"}を選んでください。",
                effectNeverRuns = required, inGranted = inGranted
            )
        } else if (missed.isNotEmpty()) {
            warn(
                target, IssueCode.OFF_FIELD_PARTLY,
                prefix + "${what}は${where}にだけ効きます。対象の場所のうち、${zoneText(missed)}のカードは選ばれません。" +
                    "フィールドのカードだけのつもりなら、対象の場所から${zoneText(missed)}を外してください。",
                inGranted = inGranted
            )
        }
    }

    /** カードを発動させられるのは、発動した人のカードだけ（GameEngine canHandle の ActivateCardAction）。 */
    private fun checkActivateCard(
        action: ActivateCardAction,
        target: IssueTarget,
        required: Boolean,
        prefix: String,
        inGranted: Boolean
    ) {
        val scope = action.scope
        if (scope.selfOnly || scope.triggerCard != null) return
        when (scope.who) {
            PlayerRef.OPPONENT -> warn(
                target, IssueCode.ACTIVATE_OTHERS_CARD,
                prefix + "「そのカードを発動する」で発動できるのは、自分のカードだけです。相手のカードを指しているので、" +
                    (if (required) "この効果は発動できません。" else "この処理は何もしません。") +
                    "「誰の」を「自分」にしてください。",
                effectNeverRuns = required, inGranted = inGranted
            )

            PlayerRef.BOTH -> warn(
                target, IssueCode.ACTIVATE_BOTH_SIDES,
                prefix + "「そのカードを発動する」で発動できるのは、自分のカードだけです。相手のカードは選ばれません。" +
                    "「誰の」を「自分」にしてください。",
                inGranted = inGranted
            )

            PlayerRef.SELF -> Unit
        }
    }

    /**
     * 永続の効果にある「効果を与える」。与える効果の中身を、受け取ったカードの効果として調べる。
     * 効果を与える効果は与えられない（GameEngine grantsFor が中身ごと外す）。
     */
    private fun checkGrant(action: GrantEffectAction, target: IssueTarget) {
        val given = action.granted
        if (given.actions.any { it is GrantEffectAction }) {
            warn(
                target, IssueCode.GRANT_INSIDE_GRANT,
                "与える効果の中に「効果を与える」があります。効果を与える効果は与えられないので、この効果は誰にも与えられません。" +
                    "与える効果の中の「効果を与える」を外してください。"
            )
            return
        }
        if (!given.hasWork) return
        given.conditions.forEach { condition ->
            if (given.mode.isContinuous && condition is EventCondition && condition.window == EventWindow.IMMEDIATE) return@forEach
            checkPlayerEvent(condition, target, holderKnown = false, place = ConditionPlace.GRANTED)
        }
        if (given.mode.isContinuous) {
            given.actions.forEachIndexed { i, step -> checkContinuousStep(step, target, granted = i) }
            if (given.branches.any { it.actions.isNotEmpty() }) {
                warn(
                    target, IssueCode.CONTINUOUS_BRANCH,
                    "与える効果は永続なので、その場合分けは使われません（中の処理は行われません）。",
                    inGranted = true
                )
            }
            return
        }
        given.costs.firstOrNull { isSelfMove(it) }?.let { cost ->
            warn(
                target, IssueCode.SELF_MOVE_COST,
                "与える効果の【コスト】：" + SELF_MOVE_COST_TEXT + "与える効果は発動できません。" + selfMoveFix(cost),
                effectNeverRuns = true, inGranted = true
            )
        }
        val required = requiredSteps(given.actions, given.optionalSteps, given.linkedSteps)
        given.actions.forEachIndexed { i, step ->
            checkActivatedStep(step, target, required = i in required, ownClause = false, grantedAt = "与える効果の${i + 1}つ目の処理：")
        }
        // 場合分けの中の処理は、場合分けの番号も言う（以前は「与える効果のi番目の処理」と言い、本文の処理と取り違えた）。
        given.branches.forEachIndexed { b, branch ->
            branch.actions.forEachIndexed { i, step ->
                checkActivatedStep(
                    step, target, required = false, ownClause = false,
                    grantedAt = "与える効果の場合分けの${b + 1}つ目の、${i + 1}つ目の処理："
                )
            }
        }
    }

    // ---- 【条件】 -------------------------------------------------------------

    private enum class ConditionPlace { COMMON, CLAUSE, BRANCH, GRANTED }

    /**
     * 「このカードが原因のときだけ」のドロー・回復。エンジンはドローと回復の出来事に原因のカードを付けない
     * （GameEngine draw・recoverLife）ので、決して当てはまらない。ダメージは戦闘したモンスターだけを付ける
     * （dealDamage を呼ぶのは戦闘だけ）ので、魔法・罠カードの効果では当てはまらない。
     *
     * [holderKnown] が false（与える効果の中）なら、効果を持つのは受け取ったカードなので、ダメージは見ない。
     */
    private fun checkPlayerEvent(
        condition: Condition,
        target: IssueTarget,
        holderKnown: Boolean,
        place: ConditionPlace,
        mode: ActivationMode = ActivationMode.OPTIONAL,
        nested: Boolean = false
    ) {
        when (condition) {
            is AnyOfCondition -> condition.conditions.forEach {
                checkPlayerEvent(it, target, holderKnown, place, mode, nested = true)
            }

            is EventCondition -> {
                if (!condition.selfOnly) return
                // 遊ぶ人から見た言い方で、出来事は名詞で言う（以前は「…のカードをドローしたは起きず」と、出来事の名前
                // （動詞の形）をそのまま入れ、エンジンが何を記録するかの話をしていた）。
                val why = when (condition.event) {
                    GameEventType.CARD_DRAWN ->
                        "ドローは、カードが起こすものとして扱われないので、「このカードが原因のときだけ」のドローは決して起きません。"
                    GameEventType.LIFE_RECOVERED ->
                        "ライフの回復は、カードが起こすものとして扱われないので、「このカードが原因のときだけ」のライフの回復は決して起きません。"
                    GameEventType.DAMAGE_TAKEN ->
                        if (holderKnown && card.kind != CardKind.MONSTER) {
                            "「このカードが原因のときだけ」のダメージは、このカードが戦闘で与えたダメージのことです。" +
                                "${card.kind.label}カードは戦闘しないので、決して起きません。"
                        } else return

                    else -> return
                }
                val outcome = when {
                    nested -> "この条件は満たされません（「または」のほかの条件でだけ満たせます）。"
                    place == ConditionPlace.COMMON -> "この【条件】は満たされないので、このカードの効果はどれも発動しません。"
                    place == ConditionPlace.BRANCH -> "この場合分けは当てはまりません。"
                    place == ConditionPlace.GRANTED -> "与える効果は発動しません。"
                    mode.isContinuous -> "この【条件】は満たされないので、この効果は働きません。"
                    mode.isOnActivation -> "この【条件】は満たされないので、カードを発動しても、この効果は処理されません。"
                    else -> "この【条件】は満たされないので、この効果は発動しません。"
                }
                val head = if (place == ConditionPlace.GRANTED) "与える効果の【条件】：" else ""
                warn(
                    target, IssueCode.SELF_PLAYER_EVENT,
                    head + why + outcome + "「このカードが原因のときだけ」のチェックを外してください。",
                    effectNeverRuns = !nested && place != ConditionPlace.BRANCH,
                    inGranted = place == ConditionPlace.GRANTED
                )
            }

            else -> Unit
        }
    }

    /**
     * 「このカードが墓地へ送られた場合」で【場所】がフィールドだけ。自分が離れたことへの誘発は、離れる前の場所
     * （GameEngine leftFrom）か、いまの場所で判定するので、手札やデッキから墓地へ送られたとき（捨てた・デッキから
     * 送った）には発動しない。働かないのではないので、添え書き。
     */
    private fun checkSentFromFieldOnly(index: Int, clause: EffectClause) {
        val locations = effect.locationsFor(index).ifEmpty { listOf(ActivationLocation.FIELD) }
        if (locations.toSet() != setOf(ActivationLocation.FIELD)) return
        clause.conditions.forEachIndexed { i, condition ->
            if (condition is EventCondition && condition.selfOnly && condition.window == EventWindow.IMMEDIATE &&
                condition.event == GameEventType.SENT_TO_GRAVEYARD
            ) {
                warn(
                    IssueTarget.Clause(index, EffectPart.CONDITION, i), IssueCode.SELF_SENT_FROM_FIELD_ONLY,
                    "【場所】がフィールドなので、フィールドから墓地へ送られたときだけ発動します。" +
                        "手札やデッキから墓地へ送られたとき（捨てた・デッキから墓地へ送った）にも発動させるなら、" +
                        "【場所】に「墓地」も選んでください。"
                )
            }
        }
    }

    // ---- 小さな道具 ---------------------------------------------------------------

    /**
     * [index] の効果を発動するときに、このカード自身が決してフィールドに無いなら、その効果の【場所】（「「墓地」」など）。
     *
     * 発動する効果（任意・強制）は、カードがいまある場所が【場所】に入っているときだけ発動できる（GameEngine
     * canActivateFrom・isInLocation）。【場所】にフィールドが無ければ、発動できる時のカードは手札・墓地・除外ゾーンにある。
     * ただし次のときは言い切れないので null：
     * - 【条件】に「破壊された・墓地へ送られた・除外された・フィールドを離れた」がある。自分が離れたことへの誘発は、
     *   離れる前の場所でも発動し（GameEngine leftFrom）、その出来事への別のカードの誘発が先にこのカードを場に戻すことがある。
     * - 効果の中に、カードを場に出す処理（特殊召喚・素材召喚・魔法・罠ゾーンに置く・発動させる）がある。そのあとで
     *   このカードを指すつもりの書き方なので、ここでは言わない（そういう効果もいまのエンジンでは発動できないことがあるが、
     *   「【場所】にフィールドを」という直し方は合わない）。
     */
    private fun selfOffFieldWhenActivated(index: Int, clause: EffectClause): String? {
        if (!clause.mode.isStandalone) return null
        val locations = effect.locationsFor(index).ifEmpty { listOf(ActivationLocation.FIELD) }
        if (ActivationLocation.FIELD in locations) return null
        if (effect.conditionsFor(index).any { readsLeaving(it) }) return null
        val steps = clause.actions + clause.branches.flatMap { it.actions }
        if (steps.any { it.mayPutCardsOnField() }) return null
        return locations.joinToString("・") { "「${it.label}」" }
    }

    /** カードが場を離れたことを見る【条件】か（「または」の中も見る）。 */
    private fun readsLeaving(condition: Condition): Boolean = when (condition) {
        is EventCondition -> condition.event in LEAVING_EVENTS
        is AnyOfCondition -> condition.conditions.any { readsLeaving(it) }
        else -> false
    }

    private fun Action.mayPutCardsOnField(): Boolean =
        this is SpecialSummonAction || this is MaterialSummonAction || this is SetSpellTrapAction ||
            this is PlaceSpellTrapAction || this is ActivateCardAction

    /** 【コスト】の「カードを動かす」で自身を指す。エンジンは払えないものとして扱う（GameEngine costStep）。 */
    private fun isSelfMove(cost: Cost): Boolean = cost is MoveCost && cost.scope.selfOnly

    /**
     * 自身を動かす【コスト】の直し方。墓地・除外なら、同じことをするコストの種類（「このカードを墓地へ送る」
     * 「このカードを除外する」= DiscardSelfCost）がある。手札・デッキへ戻すコストの種類は無いので、それを勧めると
     * 「手札に戻す」カードが黙って「墓地へ送る」カードになる。そのときは、発動したあとの処理として【効果】に移す道を言う。
     */
    private fun selfMoveFix(cost: Cost): String = when ((cost as? MoveCost)?.destination) {
        MoveDestination.HAND -> selfReturnFix("手札に戻す", "手札に加える")
        MoveDestination.DECK_TOP, MoveDestination.DECK_BOTTOM -> selfReturnFix("デッキに戻す", "デッキに戻す")
        else -> SELF_MOVE_COST_FIX
    }

    /** [doing]: コストでしようとしたこと。[step]: 代わりに【効果】へ入れる処理の名前（編集画面の処理の種類）。 */
    private fun selfReturnFix(doing: String, step: String): String =
        "コストでこのカード自身を${doing}ことはできません（そういうコストの種類はありません）。" +
            "効果を処理したあとで${doing}のでよければ、この【コスト】を外して、【効果】の最後に「$step」" +
            "（「この効果を持つカード自身を対象にする」）を入れてください。"

    /**
     * 永続の効果で行われない処理を、発動する効果に移すときの発動タイプ。魔法・罠では、カードを発動したときに処理する
     * 「発動時」がいちばん近い（「任意」にすると、カードの発動とは別に発動する効果になる）。モンスターには「発動時」が無い。
     */
    private fun activatedModes(): String =
        if (card.kind == CardKind.MONSTER) "「任意」か「強制」" else "「発動時」（カードを発動したときに処理する）か「任意」「強制」"

    private fun scopeOfFieldOnly(action: Action): CardScope? = when (action) {
        is ModifyStatAction -> action.scope
        is ChangePositionAction -> action.scope
        is PreventAttackAction -> action.scope
        is AddCounterAction -> action.scope
        is RemoveCounterAction -> action.scope
        is GrantProtectionAction -> action.scope
        else -> null
    }

    /**
     * レベルを数える素材召喚で、[scope]（[what] の欄）に相手の中身の見えないカードが入りうるなら、その欄についての1文。
     *
     * エンジンの決まり（GameState.mayKnow）のとおり、相手の墓地・除外ゾーンのカードと、表側のカードは使える。
     * 使えないのは、相手の手札・デッキのカード（公開されたものを除く）と、相手の裏側のカードだけ。
     * 以前は「誰の」が相手なら場所を見ずに注意し、相手の墓地を素材にする、働く儀式にも「墓地にしてください」と言っていた。
     * [monstersOnly] は、その欄の候補がモンスターだけか（出すモンスターの欄）。魔法・罠ゾーンの裏側のカードは関わらない。
     */
    private fun hiddenLevelsPart(scope: CardScope, what: String, cannot: String, can: String, monstersOnly: Boolean): String? {
        if (scope.selfOnly || scope.triggerCard != null || scope.who == PlayerRef.SELF) return null
        val zones = scope.zoneList
        val unseen = zones.filter { it == ZoneType.HAND || it == ZoneType.DECK }
        val faceDownZones = if (monstersOnly) setOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD)
        else setOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD)
        val faceDown = zones.filter { it in faceDownZones }
        if (unseen.isEmpty() && faceDown.isEmpty()) return null
        val sentences = mutableListOf<String>()
        if (unseen.isNotEmpty()) {
            sentences += "相手の${unseen.joinToString("・") { it.label }}のカードは、公開されたものを除いて${cannot}。"
            // 相手のカードを使える場所（墓地・除外ゾーン・表側のカード）がまだ無いときだけ、場所の選び直しを勧める。
            if (zones.all { it == ZoneType.HAND || it == ZoneType.DECK }) {
                sentences += "相手のカードも使うつもりなら、場所に墓地など公開されている場所を選んでください。"
            }
        }
        if (faceDown.isNotEmpty()) {
            // モンスターゾーンだけなら「裏側表示のモンスター」、魔法・罠ゾーンも入るなら伏せたカードも含めて「裏側のカード」。
            val cards = if (monstersOnly || faceDown.all { it == ZoneType.MONSTER_ZONE }) "モンスター" else "カード"
            val side = if (cards == "モンスター") "表示の" else "の"
            sentences += "相手の裏側${side}${cards}は${cannot}（表側${side}${cards}は${can}）。"
        }
        return "$what：" + sentences.joinToString("")
    }

    private fun zoneText(zones: List<ZoneType>): String = zones.joinToString("・") { "「${it.label}」" }

    private companion object {
        val MONSTER_REACH = setOf(ZoneType.MONSTER_ZONE, ZoneType.FIELD)
        val FIELD_REACH = setOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE, ZoneType.FIELD)

        /** カードが場を離れたことの出来事（GameEngine LEAVING_EVENTS と同じ）。 */
        val LEAVING_EVENTS = setOf(
            GameEventType.DESTROYED, GameEventType.SENT_TO_GRAVEYARD, GameEventType.BANISHED, GameEventType.LEFT_FIELD
        )

        const val CONTINUOUS_KINDS =
            "永続で働くのは、攻撃力・守備力の変化、耐性、攻撃できなくする、〜できなくする・〜できるようにする、" +
                "効果を与える、墓地へ送られる代わりに、だけです"

        const val SELF_MOVE_COST_TEXT =
            "「この効果を持つカード自身」を「カードを動かす」【コスト】にすることはできません（払えません）。"
        const val SELF_MOVE_COST_FIX =
            "このカード自身をコストにするなら、コストの種類を「このカードを墓地へ送る」か「このカードを除外する」にしてください。"

    }
}

/**
 * 「最後まで処理できるか」（GameEngine canResolveActionList）で、対象の数を必ず数える処理の番号。
 *
 * 数えないのは：「〜することができる」のまとまり、直前の処理の結果を見る指定（2つ目以降）、
 * 「〜まで」、数を別の値で決める指定（0 になりうる）、数が0以下。
 */
internal fun requiredSteps(actions: List<Action>, optionalSteps: List<Int>, linkedSteps: List<Int>): Set<Int> {
    val skipped = stepUnits(actions.size, optionalSteps, linkedSteps)
        .filter { it.optional }
        .flatMap { it.indices }
        .toSet()
    return actions.indices.filter { position ->
        if (position in skipped) return@filter false
        val scope = countedScopeOf(actions[position]) ?: return@filter false
        if (position > 0 && readsPreviousStep(scope)) return@filter false
        when {
            scope.selfOnly -> true
            scope.upTo -> false
            scope.selection == SelectionMode.ALL -> true
            scope.countSpec != null -> false
            else -> scope.count > 0
        }
    }.toSet()
}

/** エンジンが「最後まで処理できるか」で対象を数える処理の指定（GameEngine scopeOf と同じ）。 */
private fun countedScopeOf(action: Action): CardScope? = when (action) {
    is DestroyAction -> action.scope
    is BanishAction -> action.scope
    is ToHandAction -> action.scope
    is ToGraveAction -> action.scope
    is ToDeckAction -> action.scope
    is SpecialSummonAction -> action.scope
    is ModifyStatAction -> action.scope
    is ChangePositionAction -> action.scope
    is SetSpellTrapAction -> action.scope
    is PlaceSpellTrapAction -> action.scope
    is ActivateCardAction -> action.scope
    is GrantProtectionAction -> action.scope
    is PreventAttackAction -> action.scope
    else -> null
}

/** 直前の処理の結果を見る指定か（GameEngine dependsOnPreviousStep と同じ）。 */
private fun readsPreviousStep(scope: CardScope): Boolean {
    val spec = scope.countSpec
    if (spec is AffectedCountValue || (spec is LevelValue && spec.source == LevelSource.LAST_HANDLED)) return true
    if (scope.triggerCard == TriggerCardRef.LAST_HANDLED) return true
    fun uses(filters: List<CardFilter>): Boolean = filters.any {
        it is AffectedNameFilter || (it is AnyFilter && uses(it.filters)) || (it is NotFilter && uses(listOf(it.filter)))
    }
    return uses(scope.filters)
}
