package com.cardforge.model

import com.cardforge.text.EffectTextRenderer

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

        val required = if (effect.mayEndBefore(card.kind, index)) emptySet()
        else requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        val selfOffField = selfOffFieldWhenActivated(index, clause)
        clause.actions.forEachIndexed { i, action ->
            checkActivatedStep(
                action, at(EffectPart.STEP, i), required = i in required, ownClause = true, grantedAt = null,
                selfOffField = selfOffField, clauseIndex = index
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
                    required = false, ownClause = true, grantedAt = null, clauseIndex = index
                )
            }
        }
    }

    /**
     * 「このカードを発動する」があるせいで、決して発動できない自前の効果の番号（[ACTIVATE_SELF_CARD] はカードの発動）。
     * ほかのカードに効果を与えられていないときの話（[selfActivationRoute]）。[run] のあとに読む。
     */
    val selfActivationBlocked: MutableSet<Int> = linkedSetOf()

    /**
     * 永続の効果の処理。エンジンが永続の効果から読むのは、攻撃力・守備力の増減、耐性、攻撃の封じ、
     * 〜できない・〜できる、効果の付与、処理の差し替えだけ（GameEngine の activeContinuous を読む所）。
     * 永続の効果は発動しないので（activatableClauses・isTriggeredBy は isStandalone だけ、
     * カードの発動は「発動時」の効果だけを処理する）、ほかの処理は一度も行われない。
     */
    private fun checkContinuousStep(action: Action, target: IssueTarget, granted: Int?) {
        when (action) {
            is PreventAttackAction, is GrantProtectionAction -> checkContinuousFieldOnly(action, target, granted)
            is ModifyStatAction, is RestrictAction, is PermitAction, is ReplaceDestinationAction -> Unit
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
     * [clauseIndex] は、自前の効果の処理なら、その効果の番号（与える効果の中なら null）。
     */
    private fun checkActivatedStep(
        action: Action,
        target: IssueTarget,
        required: Boolean,
        ownClause: Boolean,
        grantedAt: String?,
        selfOffField: String? = null,
        clauseIndex: Int? = null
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

            is ActivateCardAction -> checkActivateCard(action, target, required, prefix, inGranted, clauseIndex)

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

    /**
     * 永続の効果の「攻撃できなくする」と「破壊されない」耐性は、場のカードにしか働かない（レビュー b7 の RF-4）。攻撃するのは
     * モンスターゾーンのモンスターだけ（GameEngine isAttackLocked を読むのは攻撃の宣言だけ）。破壊されない耐性はフィールドの
     * カードにしか効かず（GameEngine survivesDestruction：手札・デッキのカードは、耐性が届いていても破壊される）、戦闘で
     * 破壊されるのはモンスターゾーンのモンスターだけ。墓地・除外ゾーンのカードは、もともと破壊されない。
     * 「効果を受けない」「効果の対象にならない」は、手札のカードを選ぶときにも効く（GameEngine candidates）ので見ない。
     * 攻撃力・守備力の増減も、手札のカードの攻撃力（「攻撃力〜以上」の指定で読む）を変えるので見ない。
     * 「このカード」「その出来事の〜」は、どこのカードかが決まっていないので見ない。
     */
    private fun checkContinuousFieldOnly(action: Action, target: IssueTarget, granted: Int?) {
        val scope: CardScope
        val what: String
        val monsterZoneOnly: Boolean
        when (action) {
            is PreventAttackAction -> {
                scope = action.scope; what = "「攻撃できなくする」"; monsterZoneOnly = true
            }
            is GrantProtectionAction -> {
                scope = action.scope
                what = "「${action.kind.label}」耐性"
                monsterZoneOnly = when (action.kind) {
                    ProtectionKind.BATTLE_DESTRUCTION -> true
                    ProtectionKind.EFFECT_DESTRUCTION -> false
                    else -> return
                }
            }
            else -> return
        }
        if (scope.selfOnly || scope.triggerCard != null) return
        val prefix = granted?.let { "与える効果の${it + 1}つ目の処理：" }.orEmpty()
        val where = if (monsterZoneOnly) "モンスターゾーンのモンスター" else "フィールドのカード"
        val reach = if (monsterZoneOnly) MONSTER_REACH else FIELD_REACH
        val zones = scope.zoneList
        val missed = zones.filterNot { it in reach }
        if (missed.isEmpty()) return
        if (missed.size == zones.size) {
            warn(
                target, IssueCode.OFF_FIELD_TARGET,
                prefix + "${what}は${where}にだけ働きます。対象の場所が${zoneText(zones)}なので、この処理は何もしません。" +
                    "対象の場所に${if (monsterZoneOnly) "モンスターゾーン" else "フィールド"}を選んでください。",
                inGranted = granted != null
            )
        } else {
            warn(
                target, IssueCode.OFF_FIELD_PARTLY,
                prefix + "${what}は${where}にだけ働きます。対象の場所のうち、${zoneText(missed)}のカードには働きません。" +
                    "フィールドのカードだけのつもりなら、対象の場所から${zoneText(missed)}を外してください。",
                inGranted = granted != null
            )
        }
    }

    /** カードを発動させられるのは、発動した人のカードだけ（GameEngine canHandle の ActivateCardAction）。 */
    private fun checkActivateCard(
        action: ActivateCardAction,
        target: IssueTarget,
        required: Boolean,
        prefix: String,
        inGranted: Boolean,
        clauseIndex: Int?
    ) {
        val scope = action.scope
        if (scope.selfOnly) {
            checkSelfActivation(target, required, prefix, inGranted, clauseIndex)
            return
        }
        if (scope.triggerCard != null) return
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
     * 「このカードを発動する」。効果を発動すると、そのカードは処理が終わるまで「処理中のカード」になり（GameEngine
     * resolvingCards）、自分から・応答で・「カードを発動する」で、もう一度は発動できない（誘発だけは別だが、「カードを発動する」は
     * 誘発させない）。そのため、この処理はどんな盤面でも何もしない。与える効果の中の「このカード」は受け取ったカードで、
     * それも与えられた効果を処理している最中なので同じ。
     *
     * 効果ごと発動できないかは、エンジンが「最後まで処理できるか」を見積もるときに、このカードを「その場で発動できる」と
     * 数えるかで決まる。見積もりはこの処理の分を除いて、このカードにほかの発動の道（[selfActivationRoute]）があるかを見る。
     * 道が無く、この処理が必ず対象を数える処理（[required]）なら、効果は発動できない。道があれば、効果は発動でき、この処理だけが
     * 何もしない。ほかのカードに効果を与えられると道が増えるので、[CardIssue.effectNeverRuns] は付けず、文で言う。
     */
    private fun checkSelfActivation(target: IssueTarget, required: Boolean, prefix: String, inGranted: Boolean, clauseIndex: Int?) {
        val blocked = required && clauseIndex != null && !selfActivationRoute(clauseIndex)
        val onActivation = clauseIndex != null && effect.clauses[clauseIndex].mode.isOnActivation
        val outcome = when {
            !blocked -> "この処理は何もしません。"
            onActivation -> "このカードには、ほかに自分から発動できる効果も無いので、カードを発動しても、この効果は処理されません。"
            else -> "このカードには、ほかに自分から発動できる効果も無いので、この効果は発動できません。"
        }
        // 【発動時】の効果は、その効果だけの【条件】・コストを満たさなければ飛ばされ、カードの発動は通る（GameEngine
        // runOnActivationClauses）。決して発動できないと言えるのは、それが無いときだけ。
        if (blocked) {
            val index = clauseIndex!!
            if (!onActivation) selfActivationBlocked += index
            else if (effect.conditionsFor(index).size == effect.conditions.size && effect.clauses[index].costs.isEmpty()) {
                selfActivationBlocked += ACTIVATE_SELF_CARD
            }
        }
        warn(
            target, IssueCode.ACTIVATE_SELF,
            prefix + "自分自身を「カードを発動する」ことはできません（効果を処理している間、そのカードはもう一度は発動できません）。" +
                outcome + "この処理を外すか、発動するカードをほかのカードにしてください。",
            inGranted = inGranted
        )
    }

    /**
     * 効果 [index] の「このカードを発動する」を見積もるとき、エンジンがこのカードを「その場で発動できる」と数えうるか
     * （GameEngine activatableByEffect・activatableInPlace）。数えうるのは：
     * - ほかの番号の、自分から発動する効果（任意・強制で、「〜した場合」の無いもの）。フェイズの【強制】も、念のため数える。
     * - 魔法・罠のカードの発動（【発動時】か永続の効果がある）。ただし [index] が【発動時】の効果なら、カードの発動はこの効果も
     *   処理するので道にならない（同じ処理でまた断られる）。手札・伏せた場所から自分で発動する効果 [index] も、発動を宣言した
     *   「もしも」の盤面では表になっていて、カードの発動はもうできないが、【場所】によっては手札のまま見積もるので、道として数える。
     * どれも、その時の【条件】やコストで通らないことはあるが、「決して」と言えないものは道として数える（言い過ぎない側）。
     *
     * ただし、ほかの番号の効果でも、それ自身が必ず「このカードを発動する」を処理するもの（[requiresSelfActivation]）は道に
     * しない（レビュー b6 の W-1）。エンジンは「カードを発動する」の見積もりの中で、同じカードの「カードを発動する」をもう一度は
     * 見積もらない（GameEngine activateByEffectChecks。入れ子になると「発動できない」と数える）。①と②がどちらも
     * 「このカードを発動する」なら、お互いを道として見ても、どちらも発動できない。
     */
    private fun selfActivationRoute(index: Int): Boolean {
        val other = effect.clauses.indices.any { j ->
            j != index && effect.clauses[j].hasWork && effect.clauses[j].mode.isStandalone && !effect.isTriggered(j) &&
                !requiresSelfActivation(j)
        }
        val cardActivation = card.kind != CardKind.MONSTER && effect.clauses[index].mode.isStandalone &&
            effect.supportsCardActivation()
        return other || cardActivation
    }

    /**
     * 効果 [index] が、必ず数える処理（[requiredSteps]）として「このカードを発動する」を持つか。持つなら、その効果を発動できるか
     * の見積もりは、このカードの「カードを発動する」の見積もりを通る。
     */
    private fun requiresSelfActivation(index: Int): Boolean {
        val clause = effect.clauses.getOrNull(index) ?: return false
        if (effect.mayEndBefore(card.kind, index)) return false
        val required = requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        return clause.actions.withIndex().any { (i, action) ->
            i in required && action is ActivateCardAction && action.scope.selfOnly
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

/** [EngineRuleChecker.selfActivationBlocked] などで、カードの発動（【発動時】の効果）を表す番号。 */
internal const val ACTIVATE_SELF_CARD = -1

/**
 * 「最後まで処理できるか」（GameEngine canResolveActionList）で、対象の数を必ず数える処理の番号。
 *
 * 数えないのは：「〜することができる」のまとまり、直前の処理の結果を見る指定（2つ目以降）、
 * 「〜まで」、数を別の値で決める指定（0 になりうる）、数が0以下。
 * ダメージを与える処理より後ろの処理も数えない：見積もりは、ライフが0になって決着がつく手順で止まり、残りの手順を見ない
 * （GameEngine estimateStep の DamageAction。b5 の F6-1 から「決着がつくダメージのあとのドロー」の効果も発動できる）。
 * そのダメージで決着がつく盤面では、後ろの手順が処理できなくても発動できるので、「必ず」ではない。
 */
internal fun requiredSteps(actions: List<Action>, optionalSteps: List<Int>, linkedSteps: List<Int>): Set<Int> {
    val skipped = stepUnits(actions.size, optionalSteps, linkedSteps)
        .filter { it.optional }
        .flatMap { it.indices }
        .toSet()
    val firstEnding = actions.indices.firstOrNull { it !in skipped && actions[it].mayEndDuel() } ?: actions.size
    return actions.indices.filter { position ->
        if (position in skipped || position > firstEnding) return@filter false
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

/** 決着をつけうる（ライフを0にしうる）処理か。見積もりはそこで止まる（[requiredSteps]）。決まった0以下のダメージは除く。 */
internal fun Action.mayEndDuel(): Boolean =
    this is DamageAction && (amountSpec as? FixedValue)?.let { it.value > 0 } != false

/**
 * [index] の効果を発動するとき、エンジンの見積もりが、その効果の手順より先に、ほかの効果の手順で（決着がついて）止まりうるか。
 * 魔法・罠では、まだ表になっていないカードの効果を発動すると「カードの発動」になり、【発動時】の効果を先に処理する
 * （GameEngine canResolveClauseActivation・canResolveOnActivation。【発動時】の効果どうしは番号の順）。そのどれかに
 * ダメージを与える処理があれば、[index] の効果の手順は数えられないことがある。そのときは [requiredSteps] を使わない。
 */
internal fun EffectText.mayEndBefore(kind: CardKind, index: Int): Boolean {
    if (kind == CardKind.MONSTER) return false
    val standalone = clauses.getOrNull(index)?.mode?.isStandalone == true
    return clauses.indices.any { j ->
        val other = clauses[j]
        j != index && other.mode.isOnActivation && (standalone || j < index) &&
            (other.actions + other.branches.flatMap { it.actions }).any { it.mayEndDuel() }
    }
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

// ---------------------------------------------------------------------------
// 「その出来事のカード」を、出来事で誘発しない効果で使う（レビュー b5 の F5-9 のあとのエンジン）。
//
// 「その出来事の対象になったカード」「その出来事の相手側のカード」と、そのモンスターのレベルは、いま処理している誘発の
// 出来事（GameEngine currentTrigger）から読む。エンジンは、応答に誘発の出来事を見せなくなった（F5-9）。自分から発動する
// 効果・【発動時】の効果は、もともと出来事の無いところで発動するので、指すカードが無い。必ず対象を数える処理・払えなくなる
// コスト・満たされなくなる【条件】なら、その効果は自分では発動できず（発動できる一覧に出ない）、それ以外なら、その処理は
// 何もしない・その数は0になる。
//
// 例外が1つある：ほかのカードの誘発した効果が「カードを発動する」でこのカードを発動すると、エンジンはその誘発の出来事を
// 見せたまま処理するので、指すカードがある（その誘発の出来事のカード）。そのため「決して働かない」とは言わず
// （[IssueCode.EVENT_CARD_OUTSIDE_TRIGGER] は neverWorks = false）、文はいつも「自分で発動したときは」と言う。
//
// 誘発しているかは、エンジンと同じく、その効果に掛かる【条件】（共通の【条件】と、古いデータの timing も含む）に
// 「〜した場合」があるかで決める（EffectText.triggersFor）。【発動時】の効果に「〜した場合」があるものは、出来事を待つ
// つもりで書いた効果なので、ここでは言わない。与える効果は、受け取ったカードの共通の【条件】が分からないので、
// 与える効果自身の【条件】で決める。
// ---------------------------------------------------------------------------

/**
 * [card] の効果 [effect] のうち、出来事で誘発しない効果が「その出来事の〜」を使っているところを [issues] に足す。
 * [validateCard] から呼ぶ。
 */
internal class EventCardChecker(
    private val card: CardDef,
    private val effect: EffectText,
    private val issues: MutableList<CardIssue>
) {
    /**
     * そのせいで、自分では決して発動できない効果の番号（[ACTIVATE_SELF_CARD] はカードの発動）。[run] のあとに読む。
     * 「自分では」：発動できる一覧（GameEngine activatableClauses・canActivateCardItself）に、出来事の無いところでは出ない。
     */
    val blocked: MutableSet<Int> = linkedSetOf()

    fun run() {
        checkCommon()
        effect.clauses.forEachIndexed { index, clause -> checkClause(index, clause) }
    }

    // ---- 指している所 ---------------------------------------------------------

    /** 出来事を指す1か所。[label] は編集画面の呼び名。[level] ならそのモンスターのレベルを数える。 */
    private class Ref(val label: String, val level: Boolean)

    /**
     * 1つの使い方。[own] なら、その項目が扱う対象そのもの（処理・コスト・【条件】の対象の指定）。false なら、数の決め方の中
     * （「〜の数だけ」「そのレベル」）で、指すカードが無ければその数は0になる。
     */
    private class Use(val ref: Ref, val own: Boolean)

    private fun scopeRef(scope: CardScope): Ref? {
        if (scope.selfOnly) return null
        val ref = scope.triggerCard ?: return null
        return if (ref == TriggerCardRef.EVENT_CARD || ref == TriggerCardRef.SOURCE_CARD) Ref(ref.label, level = false) else null
    }

    private fun valueRefs(spec: ValueSpec?): List<Ref> = when (spec) {
        is LevelValue ->
            if (spec.source == LevelSource.EVENT_CARD || spec.source == LevelSource.EVENT_SOURCE) listOf(Ref(spec.source.label, level = true))
            else emptyList()
        is CountValue -> listOfNotNull(scopeRef(spec.scope)) + countRefs(spec.scope)
        is CounterValue -> listOfNotNull(scopeRef(spec.scope)) + countRefs(spec.scope)
        else -> emptyList()
    }

    /** 対象の数の決め方（「〜の数だけ」）の中。 */
    private fun countRefs(scope: CardScope): List<Ref> = if (scope.selfOnly) emptyList() else valueRefs(scope.countSpec)

    private fun scopeUses(scope: CardScope): List<Use> =
        listOfNotNull(scopeRef(scope)?.let { Use(it, own = true) }) + countRefs(scope).map { Use(it, own = false) }

    private fun valueUses(vararg specs: ValueSpec?): List<Use> = specs.flatMap { valueRefs(it) }.map { Use(it, own = false) }

    private fun actionUses(action: Action): List<Use> = when (action) {
        is DestroyAction -> scopeUses(action.scope)
        is BanishAction -> scopeUses(action.scope)
        is ToHandAction -> scopeUses(action.scope)
        is ToGraveAction -> scopeUses(action.scope)
        is ToDeckAction -> scopeUses(action.scope)
        is SpecialSummonAction -> scopeUses(action.scope)
        is ChangePositionAction -> scopeUses(action.scope)
        is RevealAction -> scopeUses(action.scope)
        is GrantProtectionAction -> scopeUses(action.scope)
        is PreventAttackAction -> scopeUses(action.scope)
        is SetSpellTrapAction -> scopeUses(action.scope)
        is PlaceSpellTrapAction -> scopeUses(action.scope)
        is ActivateCardAction -> scopeUses(action.scope)
        is ReplaceDestinationAction -> scopeUses(action.scope)
        is GrantEffectAction -> scopeUses(action.scope)
        is ModifyStatAction -> scopeUses(action.scope) + valueUses(action.amountSpec)
        is AddCounterAction -> scopeUses(action.scope) + valueUses(action.amountSpec)
        is RemoveCounterAction -> scopeUses(action.scope) + valueUses(action.amountSpec)
        // 素材召喚は、素材が無いときの決まり（数・レベル）が細かいので、何もしないとは言わない（[Kind.NO_CARD]）。
        is MaterialSummonAction -> (scopeUses(action.summon) + scopeUses(action.material)).map { Use(it.ref, own = false) } +
            valueUses(action.countValue)
        is CreateTokenAction -> valueUses(action.countSpec)
        is DamageAction -> valueUses(action.amountSpec)
        is RecoverAction -> valueUses(action.amountSpec)
        is DrawAction -> valueUses(action.countSpec)
        is DiscardAction -> valueUses(action.countSpec)
        is MillAction -> valueUses(action.countSpec)
        is RestrictSummonAction, is RestrictAction, is PermitAction, is ExtraSummonAction, is AdvancePhaseAction, NegateAction -> emptyList()
    }

    private fun costUses(cost: Cost): List<Use> = when (cost) {
        is PayLifeCost -> valueUses(cost.amountSpec)
        is TributeCost -> valueUses(cost.countSpec)
        is MoveCost -> scopeUses(cost.scope)
        is CounterCost -> scopeUses(cost.scope) + valueUses(cost.amountSpec)
        is RevealCost -> scopeUses(cost.scope)
        is DiscardCost, is BanishFromGraveCost, is MillCost, is DiscardSelfCost -> emptyList()
    }

    /** 「または」の中も含めた、その【条件】の中の使い方（「または」の中のものは、その条件だけのこと）。 */
    private fun conditionUses(condition: Condition): List<Use> = when (condition) {
        is CardExistsCondition -> scopeUses(condition.scope)
        is CounterCondition -> scopeUses(condition.scope)
        is AnyOfCondition -> condition.conditions.flatMap { conditionUses(it) }
        else -> emptyList()
    }

    // ---- 何が起きるか -----------------------------------------------------------

    private enum class Kind {
        /** その効果は自分では発動できない（必ず数える処理・払えないコスト・満たされない【条件】）。 */
        BLOCKS,

        /** その処理は何もしない（対象が無い）。 */
        NOTHING,

        /** その数は0として数える。 */
        ZERO,

        /** その【条件】は満たされない（「または」の中・場合分けなど、効果ごとは止めない所）。 */
        NEVER_MET,

        /** その【条件】はいつも満たされる。 */
        ALWAYS_MET,

        /** 「または」の中の、指すカードを使う条件は満たされない（ほかの条件でだけ満たせる）。 */
        SIDE_NEVER_MET,

        /** 指すカードが無い、とだけ言う（それで何が起きるかが、場合によって変わる）。 */
        NO_CARD
    }

    /** [action]（効果の直下の処理なら [required] は数える処理か）で、自分で発動したときに起きること。 */
    private fun actionKind(action: Action, uses: List<Use>, required: Boolean): Kind {
        if (uses.none { it.own }) return if (action is MaterialSummonAction) Kind.NO_CARD else Kind.ZERO
        // 必ず数える処理の対象そのものなら、最後まで処理できないので発動できない（GameEngine requiredCount）。
        return if (required && countedScopeOf(action)?.let { scopeRef(it) } != null) Kind.BLOCKS else Kind.NOTHING
    }

    /** コストが、指すカードが無いせいで払えないか（GameEngine costStep）。 */
    private fun costKind(cost: Cost, uses: List<Use>): Kind {
        if (uses.none { it.own }) return Kind.ZERO
        val unpayable = when (cost) {
            // 決まった枚数を選ぶ・全て（「〜まで」でない）は、候補が無いと払えない。
            is MoveCost -> !cost.scope.upTo && cost.scope.countSpec == null && cost.scope.count > 0
            // 見せるのは、枚数を決めて選ぶ・ランダムのときだけ要る（「全て」「〜まで」はいつでも払える）。
            is RevealCost -> !cost.scope.upTo && cost.scope.selection != SelectionMode.ALL &&
                cost.scope.countSpec == null && cost.scope.count > 0
            // 取り除くカウンターが決まった1個以上なら、乗っているカードが無いので払えない。
            is CounterCost -> (cost.amountSpec as? FixedValue)?.let { it.value > 0 } == true
            else -> false
        }
        return if (unpayable) Kind.BLOCKS else Kind.NO_CARD
    }

    /** 【条件】が、指すカードが無いときにいつも満たされる（true）か、決して満たされない（false）か。決まらなければ null。 */
    private fun metWithoutCard(condition: Condition): Boolean? = when (condition) {
        is CardExistsCondition -> if (scopeRef(condition.scope) == null) null
        else if (condition.negate) true else condition.atLeast <= 0
        is CounterCondition -> if (scopeRef(condition.scope) == null) null else condition.cmp.test(0, condition.value)
        else -> null
    }

    /** 【条件】[condition]。[topLevel] なら、効果（共通なら、それが掛かる効果）の【条件】の直下。 */
    private fun conditionKind(condition: Condition, uses: List<Use>, topLevel: Boolean): Kind {
        if (condition is AnyOfCondition) {
            // 「または」の中は、それぞれの条件のこと。指すカードの無い条件は、ほかの条件でだけ満たせる。
            val inner = condition.conditions.filter { conditionUses(it).isNotEmpty() }
            return if (inner.all { metWithoutCard(it) == false }) Kind.SIDE_NEVER_MET else Kind.NO_CARD
        }
        if (uses.none { it.own }) return Kind.ZERO
        return when (metWithoutCard(condition)) {
            false -> if (topLevel) Kind.BLOCKS else Kind.NEVER_MET
            true -> Kind.ALWAYS_MET
            null -> Kind.NO_CARD
        }
    }

    // ---- 効果ごと ---------------------------------------------------------------

    /** 効果がどこで使われるか（文の言い方が変わる）。 */
    private enum class Place { OWN, ON_ACTIVATION, GRANTED, COMMON, CONTINUOUS }

    private fun checkClause(index: Int, clause: EffectClause) {
        if (!clause.hasWork) return
        if (effect.triggersFor(index).isNotEmpty()) return
        val at = { part: EffectPart, item: Int, branch: Int? -> IssueTarget.Clause(index, part, item, branch) }
        if (clause.mode.isContinuous) {
            clause.conditions.forEachIndexed { i, c -> report(at(EffectPart.CONDITION, i, null), conditionUses(c), Kind.NO_CARD, Place.CONTINUOUS) }
            clause.actions.forEachIndexed { i, a ->
                // 永続の効果で読まれる処理だけ（ほかは CONTINUOUS_ONE_SHOT が言う）。
                if (a is ModifyStatAction || a is GrantProtectionAction || a is PreventAttackAction || a is GrantEffectAction ||
                    a is ReplaceDestinationAction
                ) {
                    report(at(EffectPart.STEP, i, null), actionUses(a), Kind.NO_CARD, Place.CONTINUOUS)
                }
                if (a is GrantEffectAction) checkGranted(a.granted, at(EffectPart.STEP, i, null))
            }
            return
        }
        val place = if (clause.mode.isOnActivation) Place.ON_ACTIVATION else Place.OWN
        // 【発動時】の効果は、その効果だけの【条件】・コストが満たせなければ飛ばされ、カードの発動は通る（GameEngine
        // runOnActivationClauses）。カードの発動が断られるのは、飛ばされない効果の処理が最後まで処理できないときだけ。
        val ownGate = effect.conditionsFor(index).size == effect.conditions.size && clause.costs.isEmpty()
        clause.conditions.forEachIndexed { i, c ->
            val uses = conditionUses(c)
            val kind = conditionKind(c, uses, topLevel = true)
            if (report(at(EffectPart.CONDITION, i, null), uses, kind, place, item = EffectPart.CONDITION) && kind == Kind.BLOCKS &&
                place == Place.OWN
            ) {
                blocked += index
            }
        }
        clause.costs.forEachIndexed { i, c ->
            val uses = costUses(c)
            val kind = costKind(c, uses)
            if (report(at(EffectPart.COST, i, null), uses, kind, place, item = EffectPart.COST) && kind == Kind.BLOCKS && place == Place.OWN) {
                blocked += index
            }
        }
        val required = if (effect.mayEndBefore(card.kind, index)) emptySet()
        else requiredSteps(clause.actions, clause.optionalSteps, clause.linkedSteps)
        clause.actions.forEachIndexed { i, a ->
            // 永続でない効果の「効果を与える」「代わりに」は、もともと何もしない（GRANT_NOT_CONTINUOUS などが言う）。
            if (a is GrantEffectAction || a is ReplaceDestinationAction) return@forEachIndexed
            val uses = actionUses(a)
            val kind = actionKind(a, uses, required = i in required)
            if (report(at(EffectPart.STEP, i, null), uses, kind, place) && kind == Kind.BLOCKS) {
                if (place == Place.OWN) blocked += index else if (ownGate) blocked += ACTIVATE_SELF_CARD
            }
        }
        clause.branches.forEachIndexed { b, branch ->
            branch.conditions.forEachIndexed { i, c ->
                val uses = conditionUses(c)
                report(at(EffectPart.CONDITION, i, b), uses, conditionKind(c, uses, topLevel = false), place)
            }
            branch.actions.forEachIndexed { i, a ->
                if (a is GrantEffectAction || a is ReplaceDestinationAction) return@forEachIndexed
                val uses = actionUses(a)
                report(at(EffectPart.STEP, i, b), uses, actionKind(a, uses, required = false), place)
            }
        }
    }

    /**
     * 永続の効果が与える効果の中身（受け取ったカードの効果になる）。与える効果自身の【条件】に「〜した場合」が無いものだけを見る。
     * どこかは与える処理 [target] で示し、どの欄かは文の頭で言う。
     */
    private fun checkGranted(given: EffectClause, target: IssueTarget) {
        if (!given.hasWork || given.actions.any { it is GrantEffectAction }) return
        val triggered = flatten(given.conditions).any { it is EventCondition && it.window == EventWindow.IMMEDIATE } ||
            given.timing == EffectTiming.ON_SUMMON || given.timing == EffectTiming.ON_DESTROYED || given.timing == EffectTiming.ON_ATTACK
        if (triggered) return
        if (given.mode.isContinuous) {
            given.actions.forEachIndexed { i, a ->
                if (a is ModifyStatAction || a is GrantProtectionAction || a is PreventAttackAction || a is ReplaceDestinationAction) {
                    report(target, actionUses(a), Kind.NO_CARD, Place.CONTINUOUS, head = "与える効果の${i + 1}つ目の処理：")
                }
            }
            return
        }
        given.conditions.forEach { c ->
            val uses = conditionUses(c)
            report(target, uses, conditionKind(c, uses, topLevel = true), Place.GRANTED, head = "与える効果の【条件】：", item = EffectPart.CONDITION)
        }
        given.costs.forEach { c ->
            val uses = costUses(c)
            report(target, uses, costKind(c, uses), Place.GRANTED, head = "与える効果の【コスト】：", item = EffectPart.COST)
        }
        val required = requiredSteps(given.actions, given.optionalSteps, given.linkedSteps)
        given.actions.forEachIndexed { i, a ->
            if (a is ReplaceDestinationAction) return@forEachIndexed
            val uses = actionUses(a)
            report(target, uses, actionKind(a, uses, required = i in required), Place.GRANTED, head = "与える効果の${i + 1}つ目の処理：")
        }
        given.branches.forEachIndexed { b, branch ->
            branch.actions.forEachIndexed { i, a ->
                if (a is ReplaceDestinationAction) return@forEachIndexed
                val uses = actionUses(a)
                report(
                    target, uses, actionKind(a, uses, required = false), Place.GRANTED,
                    head = "与える効果の場合分けの${b + 1}つ目の、${i + 1}つ目の処理："
                )
            }
        }
    }

    /**
     * 共通の【条件】【コスト】。「〜した場合」の無い効果（とカードの発動）に掛かるときだけ言う。共通の【条件】に「〜した場合」が
     * あれば、どの効果も誘発するので、ここには来ない。
     */
    private fun checkCommon() {
        val cardActivation = card.kind != CardKind.MONSTER && effect.supportsCardActivation()
        val plain = effect.clauses.indices.filter { i ->
            val clause = effect.clauses[i]
            clause.hasWork && !clause.mode.isContinuous && !clause.mode.isOnActivation && effect.triggersFor(i).isEmpty()
        }
        if (plain.isEmpty() && !cardActivation) return
        val names = plain.map { EffectTextRenderer.circledNumber(it) } + listOfNotNull("カードの発動".takeIf { cardActivation })
        val which = names.joinToString("・")
        // 「そのため、〜は自分では発動できません」の主語。1つなら、その効果（カードの発動）のこと。
        val them = when {
            names.size > 1 -> "それらは自分では発動できません。"
            cardActivation -> "カードを自分で発動することはできません。"
            else -> "その効果は自分では発動できません。"
        }
        val affected = plain + listOfNotNull(ACTIVATE_SELF_CARD.takeIf { cardActivation })
        effect.conditions.forEachIndexed { i, c ->
            val uses = conditionUses(c)
            val kind = conditionKind(c, uses, topLevel = true)
            if (report(IssueTarget.Common(EffectPart.CONDITION, i), uses, kind, Place.COMMON, which = which, them = them, item = EffectPart.CONDITION) &&
                kind == Kind.BLOCKS
            ) {
                blocked += affected
            }
        }
        effect.costs.forEachIndexed { i, c ->
            val uses = costUses(c)
            val kind = costKind(c, uses)
            if (report(IssueTarget.Common(EffectPart.COST, i), uses, kind, Place.COMMON, which = which, them = them, item = EffectPart.COST) &&
                kind == Kind.BLOCKS
            ) {
                blocked += affected
            }
        }
    }

    // ---- 文 -------------------------------------------------------------------

    /** [uses] があれば注意を1つ足し、true を返す。 */
    private fun report(
        target: IssueTarget,
        uses: List<Use>,
        kind: Kind,
        place: Place,
        head: String = "",
        which: String = "",
        them: String = "",
        item: EffectPart = EffectPart.STEP
    ): Boolean {
        val ref = (uses.firstOrNull { it.own } ?: uses.firstOrNull())?.ref ?: return false
        val what = if (ref.level) "「${ref.label}」のレベルは、出来事で誘発する効果（「〜した場合」）の中でだけ数えられます。"
        else "「${ref.label}」は、出来事で誘発する効果（「〜した場合」）の中でだけ指せます。"
        val subject = if (place == Place.GRANTED) "与える効果" else "この効果"
        val why = when (place) {
            Place.CONTINUOUS -> "永続の効果は出来事を待たないので、" +
                (if (ref.level && uses.none { it.own }) "ふだんはそのレベルを0として数えます。" else "ふだんは指すカードがありません。")
            Place.COMMON -> "「〜した場合」の無い効果（$which）では、指すカードがありません。" + when (kind) {
                Kind.BLOCKS -> when (item) {
                    EffectPart.COST -> "このコストは払えないので、"
                    EffectPart.CONDITION -> "この【条件】は満たされないので、"
                    else -> "そのため、"
                } + them
                Kind.ZERO -> if (ref.level) "そのレベルは0として数えます。" else "その数は0として数えます。"
                Kind.NEVER_MET -> "この条件は満たされません。"
                Kind.ALWAYS_MET -> "この条件はいつも満たされます。"
                Kind.SIDE_NEVER_MET -> "「または」の中のその条件は満たされません（ほかの条件でだけ満たせます）。"
                Kind.NOTHING, Kind.NO_CARD -> ""
            }
            else -> "${subject}には「〜した場合」が無いので、" + when (kind) {
                Kind.BLOCKS -> when (item) {
                    EffectPart.COST -> "指すカードが無く、このコストは払えません。"
                    EffectPart.CONDITION -> "指すカードが無く、この【条件】は満たされません。"
                    else -> "指すカードがありません。"
                } + "そのため、" +
                    if (place == Place.ON_ACTIVATION) "カードを自分で発動しても、この効果は処理されません。" else "${subject}は自分では発動できません。"
                Kind.NOTHING -> "自分で発動したときは指すカードが無く、この処理は何もしません。"
                Kind.ZERO -> if (ref.level) "自分で発動したときは、そのレベルを0として数えます。" else "自分で発動したときは、その数を0として数えます。"
                Kind.NEVER_MET -> "自分で発動したときは指すカードが無く、この条件は満たされません。"
                Kind.ALWAYS_MET -> "自分で発動したときは指すカードが無く、この条件はいつも満たされます。"
                Kind.SIDE_NEVER_MET -> "自分で発動したときは指すカードが無く、「または」の中のその条件は満たされません（ほかの条件でだけ満たせます）。"
                Kind.NO_CARD -> "自分で発動したときは、指すカードがありません。"
            }
        }
        val fix = if (place == Place.CONTINUOUS) {
            "出来事を受けて働かせるなら「〜した場合」を付けた「任意」か「強制」の効果にし、そうでなければ「${ref.label}」をほかの指定に替えてください。"
        } else {
            "出来事を受けて発動させるなら【条件】に「〜した場合」を足し、そうでなければ「${ref.label}」をほかの指定に替えてください。"
        }
        issues += CardIssue(
            IssueSeverity.WARNING, target, head + what + why + fix, IssueCode.EVENT_CARD_OUTSIDE_TRIGGER,
            effectNeverRuns = false, inGrantedEffect = place == Place.GRANTED || head.startsWith("与える効果")
        )
        return true
    }
}

/**
 * プレイヤーが自分では決して発動できない、と注意が言っている効果（[validateCard] と同じ調べ方）。生成したカードの対戦で、
 * 注意の言い分を確かめる（NeverWorksSoundnessTest）のに使う。番号の [ACTIVATE_SELF_CARD] はカードの発動。
 * - [eventCard]：「その出来事の〜」のせいで（[IssueCode.EVENT_CARD_OUTSIDE_TRIGGER]）。出来事の無いところでは発動できる一覧に出ない。
 * - [selfActivation]：「このカードを発動する」のせいで（[IssueCode.ACTIVATE_SELF]）。ほかのカードに効果を与えられていない限り。
 */
internal class OwnActivationBlocks(val eventCard: Set<Int>, val selfActivation: Set<Int>)

internal fun ownActivationBlocks(card: CardDef): OwnActivationBlocks {
    val effect = card.effect ?: return OwnActivationBlocks(emptySet(), emptySet())
    val scratch = mutableListOf<CardIssue>()
    val rules = EngineRuleChecker(card, effect, scratch).also { it.run() }
    val events = EventCardChecker(card, effect, scratch).also { it.run() }
    return OwnActivationBlocks(events.blocked.toSet(), rules.selfActivationBlocked.toSet())
}

// ---------------------------------------------------------------------------
// 相手の手札・デッキのカードを、中身で読む書き方（レビュー b6・b7 の決まり K のあと）。
//
// 発動できるかを決めるとき（効果の発動・誘発・フェイズの【強制】・カードの発動の【条件】）、エンジンは、発動する人が知って
// よいことだけで答える（GameEngine gate の knownTo）。相手の手札・デッキのカードは、公開されていなければ（見せていなければ）
// 何のカードか分からないので、【条件】の「〜が存在する」は、中身を読むフィルタ（種類・属性・種族・カテゴリ・レベル・攻撃力・
// 守備力・名前・効果の有無・同名。GameEngine needsCardInfo、手札・デッキでは種類も中身）では、そういうカードを数えない
// （conditionsMet の CardExistsCondition：BlindRead.ABSENT）。「無い」を求める【条件】は逆に、公開されていないカードを
// 「当てはまるかもしれないカード」として数える（BlindRead.TARGET）。どちらも、相手のカードが何であっても答えが変わらない
// ようにするため（遊ぶ人は、光るかどうかで相手の手札が分かってはいけない）。
//
// 働き続けるもの（永続の効果の【条件】・範囲・攻撃力と守備力の増減の量）も同じ：エンジンは、その効果を操る人が知っている
// カードの中身しか読まない（決定 D2、引き継ぎメモ y2 の 17.3：GameEngine inForce・unknownAnswer）。こちらは「無い」を求める
// 【条件】でも、公開されていないカードを数えない（中身を読むフィルタに当てはまらない）。
//
// 効果を処理するとき（場合分けの【条件】・【発動時】の効果だけの【条件】）は本物を読むので、ここでは言わない（場合分けは、
// 発動できるかの見積もりで「必ず当てはまる」ものを求めるところだけ：[HiddenReadChecker.branches]）。
// カウンターの数は、手札・デッキのカードにカウンターが乗らない（いつも0）ので、読み方で答えが変わらない。
// 制限・許可（「〜できない」「〜できる」）のフィルタは、行うカードそのものを読む（行う人は知っている：GameEngine allowedNow の
// exempt）ので、ここには当たらない。
// ---------------------------------------------------------------------------

/** 対象の指定が、相手の手札・デッキのカードを中身で読むか（[hiddenReach]）。 */
internal enum class HiddenReach {
    /** 読まない：「このカード」「その出来事の〜」、自分のカードだけ、手札・デッキを指さない、中身を読むフィルタが無い。 */
    NONE,

    /** 届く先が、相手の手札・デッキのカードだけ。 */
    ONLY,

    /** 相手の手札・デッキのほかにも届く（「お互い」、ほかの場所も指す）。 */
    PART
}

/** 相手の手札・デッキのカードを中身で読むか。読むなら、届く先がそれだけか、ほかもあるか。 */
internal fun CardScope.hiddenReach(): HiddenReach {
    if (selfOnly || triggerCard != null || who == PlayerRef.SELF) return HiddenReach.NONE
    val zones = zoneList.toSet()
    if (zones.none { it.isHidden } || !readsCardContent(filters)) return HiddenReach.NONE
    return if (who == PlayerRef.OPPONENT && zones.all { it.isHidden }) HiddenReach.ONLY else HiddenReach.PART
}

/** 指定のうち、相手のカードの中身が公開されていなければ読めない領域（手札・デッキ）。 */
internal fun CardScope.hiddenZones(): Set<ZoneType> = zoneList.filter { it.isHidden }.toSet()

/**
 * 手札・デッキのカードの中身を読むフィルタがあるか（GameEngine needsCardInfo(filters, kindHidden = true) と同じ）。
 * 手札・デッキのカードは、種類（モンスター・魔法・罠）も中身。表示形式と「このカードの効果で特殊召喚された」は中身ではない。
 */
internal fun readsCardContent(filters: List<CardFilter>): Boolean = filters.any {
    it is KindFilter || it is AttributeFilter || it is RaceFilter || it is CategoryFilter || it is LevelFilter ||
        it is AtkFilter || it is DefFilter || it is NameFilter || it is HasEffectFilter || it is AffectedNameFilter ||
        (it is AnyFilter && readsCardContent(it.filters)) || (it is NotFilter && readsCardContent(listOf(it.filter)))
}

/**
 * 注意の言う「公開されていない間は〜」のうち、対戦で確かめられるもの（[hiddenReadClaims]）。生成したカードの自己対戦で、
 * 注意が本当かを確かめる（HiddenReadSoundnessTest）。
 */
internal class HiddenReadClaims(
    /** 発動できるかを決める【条件】（[HiddenGate]）。 */
    val gate: List<HiddenGate>,
    /**
     * 永続の効果の【条件】：効果番号 [HiddenGate.effects] の永続の効果は、相手の [HiddenGate.zones] のカードが1枚も公開されていない
     * 間、働かない（[HiddenGate.negated] はいつも false）。
     */
    val force: List<HiddenGate> = emptyList(),
    /** 攻撃力・守備力の増減の量が「相手の手札・デッキの〜の枚数×n」（足す数0）だけの永続の効果の番号と、その領域。 */
    val zeroCounts: Map<Int, Set<ZoneType>> = emptyMap(),
    /**
     * このカードの永続の効果（自前のもの）の範囲は、相手の手札・デッキの公開されていないカードに決して届かない：相手の手札・
     * デッキに届きうる範囲が全て中身を読み、そのうち1つ以上に注意が出た。
     */
    val unreached: Boolean = false
)

/**
 * 効果番号 [effects]（[ACTIVATE_SELF_CARD] はカードの発動）は、[negated] でなければ「相手の [zones] のカードが1枚も公開されて
 * いない間」、[negated] なら「相手の [zones] に公開されていないカードが1枚でもある間」、決して発動しない。
 */
internal class HiddenGate(val effects: Set<Int>, val zones: Set<ZoneType>, val negated: Boolean)

/** [card] の注意の言い分のうち、相手の手札・デッキの中身の読み方についてのもの（[validateCard] と同じ調べ方）。 */
internal fun hiddenReadClaims(card: CardDef): HiddenReadClaims {
    val effect = card.effect ?: return HiddenReadClaims(emptyList())
    val checker = HiddenReadChecker(card, effect, mutableListOf()).also { it.run() }
    return HiddenReadClaims(checker.gateClaims.toList(), checker.forceClaims.toList(), checker.zeroCounts.toMap(), checker.unreached)
}

/**
 * [card] の効果 [effect] のうち、相手の手札・デッキのカードの中身を、エンジンが読まないところで読もうとする書き方を
 * [issues] に足す。[validateCard] から呼ぶ。
 */
internal class HiddenReadChecker(
    private val card: CardDef,
    private val effect: EffectText,
    private val issues: MutableList<CardIssue>
) {
    /** 対戦で確かめられる言い分（[hiddenReadClaims]）。[run] のあとに読む。 */
    val gateClaims = ArrayList<HiddenGate>()
    val forceClaims = ArrayList<HiddenGate>()
    val zeroCounts = LinkedHashMap<Int, Set<ZoneType>>()
    var unreached = false
        private set

    /** 【条件】がどこに掛かるか。文の終わり（何が発動しないか）が変わる。 */
    private enum class Place { COMMON, CLAUSE, GRANTED, ON_ACTIVATION }

    /**
     * 【条件】を読む所：[gate] は発動できるかを決めるとき（[effects] がその効果番号）、[force] は永続の効果が働いているかを
     * 決めるとき（[forceEffects] がその効果番号）。
     */
    private class Site(
        val gate: Boolean,
        val effects: Set<Int>,
        val triggered: Boolean,
        val force: Boolean = false,
        val forceEffects: Set<Int> = emptySet()
    )

    fun run() {
        val standalone = effect.clauses.indices.filter { effect.clauses[it].hasWork && effect.clauses[it].mode.isStandalone }
        val continuous = effect.clauses.indices.filter { effect.clauses[it].hasWork && effect.clauses[it].mode.isContinuous }
        val cardActivation = card.kind != CardKind.MONSTER && effect.supportsCardActivation()
        val common = Site(
            gate = standalone.isNotEmpty() || cardActivation,
            effects = (standalone + listOfNotNull(ACTIVATE_SELF_CARD.takeIf { cardActivation })).toSet(),
            triggered = false,
            force = continuous.isNotEmpty(),
            forceEffects = continuous.toSet()
        )
        effect.conditions.forEachIndexed { i, c -> condition(c, IssueTarget.Common(EffectPart.CONDITION, i), common, Place.COMMON) }
        if (common.gate) costs(effect.costs, emptyList(), { IssueTarget.Common(EffectPart.COST, it) }, common, Place.COMMON)
        effect.clauses.forEachIndexed { index, clause ->
            if (!clause.hasWork) return@forEachIndexed
            when {
                clause.mode.isStandalone -> {
                    val site = Site(gate = true, effects = setOf(index), triggered = effect.isTriggered(index) || isPhaseMandatory(index))
                    clause.conditions.forEachIndexed { i, c -> condition(c, IssueTarget.Clause(index, EffectPart.CONDITION, i), site, Place.CLAUSE) }
                    costs(clause.costs, effect.costs, { IssueTarget.Clause(index, EffectPart.COST, it) }, site, Place.CLAUSE)
                    branches(index, clause, site, Place.CLAUSE)
                }
                clause.mode.isContinuous -> {
                    val site = Site(gate = false, effects = emptySet(), triggered = false, force = true, forceEffects = setOf(index))
                    clause.conditions.forEachIndexed { i, c -> condition(c, IssueTarget.Clause(index, EffectPart.CONDITION, i), site, Place.CLAUSE) }
                    clause.actions.forEachIndexed { i, action ->
                        val at = IssueTarget.Clause(index, EffectPart.STEP, i)
                        inForceStep(action, at, head = "", clauseIndex = index)
                        if (action is GrantEffectAction) granted(action.granted, at)
                    }
                }
                // 【発動時】の効果だけの【条件】は、見積もりでは満たす・満たさないの両方で見て（GameEngine estimateUnits）、
                // カードの発動を処理するときに本物を読む（runOnActivationClauses）ので言わない。場合分けは下のとおり。
                else -> {
                    // 【条件】・【コスト】の無い【発動時】の効果は飛ばされない：場合分けで止まれば、カードの発動ができない。
                    val own = effect.conditionsFor(index).size == effect.conditions.size && clause.costs.isEmpty()
                    if (own && card.kind != CardKind.MONSTER) {
                        branches(index, clause, Site(gate = true, effects = setOf(ACTIVATE_SELF_CARD), triggered = false), Place.ON_ACTIVATION)
                    }
                }
            }
        }
        unreached = scopeNotes > 0 && continuous.all { i ->
            effect.clauses[i].actions.all { a -> inForceScope(a)?.let { reachesHiddenUnread(it) } != true }
        }
        lastHandled(common.gate)
    }

    // ---- 「直前に扱ったカード」（決定 D2 の (b)、引き継ぎメモ y2 の 17.3） --------------------------------------------------
    //
    // 働いている効果（永続の効果の【条件】・範囲・増減の量、掛かっている「〜できない」「〜できる」）は、「直前に扱ったカード」が
    // どちらかのプレイヤーに見えていなければ（GameState.unknownTo(0) ∪ unknownTo(1)：手札・デッキにあって公開されていない、
    // 裏側で公開されていない。トークン・発動を処理している最中・見せている最中のカードは見えている）、その名前・レベル・中身を
    // 読まない（GameEngine refAnswer・levelRead・hiddenRefContent）。何を指すかは直前に処理された効果で決まるが、読まない
    // 決まりは言い切れる。発動できるかを決めるときに読むところ（【条件】・【制限】の縛りの「このカードを発動するターン」）は、
    // 発動する人に見えていないものを読まない別の決まりなので、ここでは言わない。

    /** 「直前に扱ったカード」の何を読むか。 */
    private enum class RefRead { NAME, LEVEL, CONTENT }

    /** 「直前に扱ったカードと同名（ではない）」があるか（「または」「ではない」の中も）。 */
    private fun sameNameIn(filters: List<CardFilter>): Boolean = filters.any {
        it is AffectedNameFilter || (it is AnyFilter && sameNameIn(it.filters)) || (it is NotFilter && sameNameIn(listOf(it.filter)))
    }

    /** 種類のほかの中身（属性・レベル・名前など）を読むフィルタがあるか。種類は、モンスターゾーンにあれば見えているので外す。 */
    private fun readsNonKind(filters: List<CardFilter>): Boolean = filters.any {
        it is AttributeFilter || it is RaceFilter || it is CategoryFilter || it is LevelFilter || it is AtkFilter ||
            it is DefFilter || it is NameFilter || it is HasEffectFilter || it is AffectedNameFilter ||
            (it is AnyFilter && readsNonKind(it.filters)) || (it is NotFilter && readsNonKind(listOf(it.filter)))
    }

    private fun scopeReads(scope: CardScope): Set<RefRead> {
        if (scope.selfOnly) return emptySet()
        val reads = LinkedHashSet<RefRead>()
        if (sameNameIn(scope.filters)) reads += RefRead.NAME
        if (scope.triggerCard == TriggerCardRef.LAST_HANDLED && readsNonKind(scope.filters)) reads += RefRead.CONTENT
        return reads
    }

    private fun valueReads(spec: ValueSpec?): Set<RefRead> = when (spec) {
        is LevelValue -> if (spec.source == LevelSource.LAST_HANDLED) setOf(RefRead.LEVEL) else emptySet()
        is CountValue -> scopeReads(spec.scope)
        is CounterValue -> scopeReads(spec.scope)
        else -> emptySet()
    }

    private fun conditionReads(condition: Condition): Set<RefRead> = when (condition) {
        is CardExistsCondition -> scopeReads(condition.scope)
        is CounterCondition -> scopeReads(condition.scope)
        is EventCondition -> if (sameNameIn(condition.filters + condition.sourceFilters)) setOf(RefRead.NAME) else emptySet()
        is AnyOfCondition -> condition.conditions.flatMap { conditionReads(it) }.toSet()
        else -> emptySet()
    }

    /** 永続の効果の1つの処理が読むもの（範囲・増減の量・「〜できない」「〜できる」のフィルタ）。 */
    private fun inForceReads(action: Action): Set<RefRead> =
        (inForceScope(action)?.let { scopeReads(it) }.orEmpty() + when (action) {
            is ModifyStatAction -> valueReads(action.amountSpec)
            is RestrictAction -> if (sameNameIn(action.filters)) setOf(RefRead.NAME) else emptySet()
            is PermitAction -> if (sameNameIn(action.filters)) setOf(RefRead.NAME) else emptySet()
            else -> emptySet()
        }).toSet()

    /** 「〜できない」「〜できる」は、発動した効果が残したものも、働いている間に読む（GameEngine allowedNow・permittedNow）。 */
    private fun storedReads(action: Action): Set<RefRead> = when (action) {
        is RestrictAction -> if (sameNameIn(action.filters)) setOf(RefRead.NAME) else emptySet()
        is PermitAction -> if (sameNameIn(action.filters)) setOf(RefRead.NAME) else emptySet()
        else -> emptySet()
    }

    private fun refNote(target: IssueTarget, reads: Set<RefRead>, head: String = "") {
        if (reads.isEmpty()) return
        val then = reads.joinToString("") {
            when (it) {
                RefRead.NAME -> "そのときは、「同名」はそのカードの名前に当てはまらず、「同名ではない」は何にも当てはまりません。"
                RefRead.LEVEL -> "そのときは、そのレベルを0として数えます。"
                RefRead.CONTENT -> "そのときは、そのカードはこの指定に当てはまりません。"
            }
        }
        issues += CardIssue(
            IssueSeverity.WARNING, target,
            head + "「直前に扱ったカード」は、手札・デッキにあるときと裏側のとき（公開されているときと、トークンを除く）は、" +
                "どちらかのプレイヤーに見えていないので、働いている効果はその名前・レベル・属性などを読みません。" + then,
            IssueCode.HIDDEN_LAST_HANDLED, effectNeverRuns = false, inGrantedEffect = head.isNotEmpty()
        )
    }

    /** [gateCommon]：共通の【条件】は発動できるかを決めるときにも読む（そのときは別の決まりなので、共通の【条件】は言わない）。 */
    private fun lastHandled(gateCommon: Boolean) {
        val anyContinuous = effect.clauses.any { it.hasWork && it.mode.isContinuous }
        if (!gateCommon && anyContinuous) {
            effect.conditions.forEachIndexed { i, c -> refNote(IssueTarget.Common(EffectPart.CONDITION, i), conditionReads(c)) }
        }
        effect.clauses.forEachIndexed { index, clause ->
            if (!clause.hasWork) return@forEachIndexed
            if (clause.mode.isContinuous) {
                clause.conditions.forEachIndexed { i, c -> refNote(IssueTarget.Clause(index, EffectPart.CONDITION, i), conditionReads(c)) }
                clause.actions.forEachIndexed { i, a ->
                    val at = IssueTarget.Clause(index, EffectPart.STEP, i)
                    refNote(at, inForceReads(a))
                    if (a is GrantEffectAction) grantedRefs(a.granted, at)
                }
            } else {
                clause.actions.forEachIndexed { i, a -> refNote(IssueTarget.Clause(index, EffectPart.STEP, i), storedReads(a)) }
                clause.branches.forEachIndexed { b, branch ->
                    branch.actions.forEachIndexed { i, a -> refNote(IssueTarget.Clause(index, EffectPart.STEP, i, b), storedReads(a)) }
                }
            }
        }
    }

    /** 与える効果の中（受け取ったカードの効果として働く）。どれも与える処理 [target] で示す。 */
    private fun grantedRefs(given: EffectClause, target: IssueTarget) {
        if (!given.hasWork || given.actions.any { it is GrantEffectAction }) return
        if (given.mode.isContinuous) {
            given.conditions.forEach { refNote(target, conditionReads(it), "与える効果の【条件】：") }
            given.actions.forEachIndexed { i, a -> refNote(target, inForceReads(a), "与える効果の${i + 1}つ目の処理：") }
        } else {
            given.actions.forEachIndexed { i, a -> refNote(target, storedReads(a), "与える効果の${i + 1}つ目の処理：") }
        }
    }

    /** 永続の効果の範囲（[inForceStep]）に出した注意の数。 */
    private var scopeNotes = 0

    /** 永続の効果で、どのカードに働くかを読む範囲（GameEngine affects を通るもの）。 */
    private fun inForceScope(action: Action): CardScope? = when (action) {
        is ModifyStatAction -> action.scope
        is GrantProtectionAction -> action.scope
        is PreventAttackAction -> action.scope
        is ReplaceDestinationAction -> action.scope
        is GrantEffectAction -> action.scope
        else -> null
    }

    /**
     * 永続の効果のうち、手札・デッキのカードには何もしないもの：攻撃の封じ（攻撃するのはモンスターゾーンのモンスターだけ）と、
     * 「破壊されない」耐性（GameEngine survivesDestruction はフィールドのカードしか見ない）。
     */
    private fun onlyOnField(action: Action): Boolean = action is PreventAttackAction ||
        (action is GrantProtectionAction &&
            (action.kind == ProtectionKind.BATTLE_DESTRUCTION || action.kind == ProtectionKind.EFFECT_DESTRUCTION))

    /**
     * 範囲 [scope] が、相手の手札・デッキの公開されていないカードに、中身を読まずに届きうるか：「その出来事の〜」「直前の効果で
     * 扱ったカード」（何のカードか決まっていない）か、相手の手札・デッキを指して中身を読むフィルタが無い。
     */
    private fun reachesHiddenUnread(scope: CardScope): Boolean = !scope.selfOnly && (scope.triggerCard != null ||
        (scope.who != PlayerRef.SELF && scope.zoneList.any { it.isHidden } && scope.hiddenReach() == HiddenReach.NONE))

    /**
     * 永続の効果の1つの処理（与える効果の中なら [head] がその呼び名）。範囲と、攻撃力・守備力の増減の量の「カードの枚数」を、
     * 効果を操る人の知っているカードだけで読む（決定 D2：GameEngine affects・continuousStatParts）。
     */
    private fun inForceStep(action: Action, target: IssueTarget, head: String, clauseIndex: Int?) {
        val inGranted = head.isNotEmpty()
        fun note(scope: CardScope, body: String) {
            issues += CardIssue(
                IssueSeverity.WARNING, target, head + "${hiddenLabel(scope)}のカードの中身は、公開されている間しか分かりません。" + body,
                IssueCode.HIDDEN_IN_FORCE, effectNeverRuns = false, inGrantedEffect = inGranted
            )
        }
        // 攻撃の封じと「破壊されない」耐性は、手札・デッキのカードには公開されていても働かない（EngineRuleChecker の
        // checkContinuousFieldOnly が、場所の注意として言う）。「公開されているカードにしか働きません」は言わない（レビュー b7 の RF-4）。
        inForceScope(action)?.takeIf { !onlyOnField(action) }?.let { scope ->
            when (scope.hiddenReach()) {
                HiddenReach.ONLY -> note(scope, "そのため、この処理は、公開されているカードにしか働きません。")
                HiddenReach.PART -> note(scope, "そのため、この処理は、${hiddenLabel(scope)}のカードには、公開されているものにしか働きません。")
                HiddenReach.NONE -> null
            }?.let { if (!inGranted) scopeNotes++ }
        }
        val count = (action as? ModifyStatAction)?.amountSpec as? CountValue ?: return
        if (count.multiplier == 0) return
        when (count.scope.hiddenReach()) {
            HiddenReach.ONLY -> {
                note(count.scope, "そのため、この増減の量を決めるカードの枚数は、公開されているカードしか数えません。" +
                    "当てはまるカードが公開されていなければ、0枚として数えます。")
                if (!inGranted && clauseIndex != null && count.base == 0) zeroCounts[clauseIndex] = count.scope.hiddenZones()
            }
            HiddenReach.PART -> note(count.scope, "そのため、この増減の量を決めるカードの枚数は、${hiddenLabel(count.scope)}のカードを、" +
                "公開されているものしか数えません。")
            HiddenReach.NONE -> Unit
        }
    }

    /**
     * 場合分け。発動できるかの見積もりは、場合分けのどれかが「必ず当てはまる」ときにしか通さない（GameEngine estimateBranches：
     * どれも当てはまらなければ何もせずに終わる効果なので発動できない。当てはまるかもしれない場合分けは、処理する場合と
     * しない場合の両方を見るが、必ず当てはまるものの代わりにはならない）。相手の手札・デッキのカードを中身で読む【条件】の
     * 場合分けは、公開されていない間は「必ず当てはまる」にならない。全ての場合分けがそうなら、その間は効果を発動できない。
     * ほかに当てはまりうる場合分けがあれば、処理するときに本物を読んで働くので言わない。手順に決着をつけうるダメージがある
     * 効果は、見積もりがそこで止まりうる（[requiredSteps]）ので言わない。
     *
     * 場合分けの【条件】は、見積もりでは、前のコストと手順を済ませた盤面で読む。見えないカードは問い合わせを始めたときに決まる
     * （GameEngine Knowledge.blind）ので、前の手順が場・墓地などの見えていたカードを相手の手札・デッキへ動かすと、それは
     * 中身の分かるカードとして数える（生成カードの対戦で見つけた：素材を手札に戻す儀式召喚のあとの場合分け）。そういう
     * 手順・コストがありうる効果（[mayMoveSeenIntoHidden]）では言わない。
     */
    private fun branches(index: Int, clause: EffectClause, site: Site, place: Place) {
        val used = clause.branches.withIndex().filter { it.value.actions.isNotEmpty() }
        if (used.isEmpty()) return
        val optional = stepUnits(clause.actions.size, clause.optionalSteps, clause.linkedSteps).filter { it.optional }.flatMap { it.indices }
        if (clause.actions.withIndex().any { (i, a) -> i !in optional && a.mayEndDuel() } || effect.mayEndBefore(card.kind, index)) return
        // 前に処理しうるもの：この効果の手順とコスト、魔法・罠ならカードの発動で先に処理する【発動時】の効果の手順とコスト。
        val before = if (card.kind == CardKind.MONSTER) emptyList() else effect.onActivationClauses().filter { it != index }.map { effect.clauses[it] }
        val steps = clause.actions + before.flatMap { it.actions + it.branches.flatMap { b -> b.actions } }
        val costs = effect.costsFor(index) + before.flatMap { it.costs }
        if (steps.any { it.mayMoveSeenIntoHidden() } || costs.any { it.mayMoveSeenIntoHidden() }) return
        val gating = used.map { (b, branch) ->
            b to branch.conditions.withIndex().firstOrNull { (_, c) -> c is CardExistsCondition && gates(c) }
        }
        if (gating.any { it.second == null }) return
        val all = gating.map { it.second!!.value as CardExistsCondition }
        // 「無い」を求める場合分けは、前の手順が相手の手札・デッキのカードを動かす（捨てさせる・引かせる・送るなど）と、見積もりの
        // 盤面では公開されていないカードが無くなりうる。
        if (all.any { it.negate } && steps.any { it.mayTakeHidden() }) return
        // 何が発動しないか：【発動時】ならカードの発動、誘発・フェイズの【強制】なら「発動しません」。
        val stops = when {
            place == Place.ON_ACTIVATION -> "このカードは、場合分けのどれかが当てはまると決まっているときにしか発動できません。"
            site.triggered -> "この効果は、場合分けのどれかが当てはまると決まっているときにしか発動しません。"
            else -> "この効果は、場合分けのどれかが当てはまると決まっているときにしか発動できません。"
        }
        gating.forEach { (b, found) ->
            val (i, c) = found!!
            val condition = c as CardExistsCondition
            val zones = hiddenLabel(condition.scope)
            val counted = if (condition.negate) "「無い」を求める【条件】なので、${zones}に公開されていないカードが1枚でもあると"
            else "当てはまるカードが${atLeastText(condition)}公開されている間しか"
            issues += CardIssue(
                IssueSeverity.WARNING, IssueTarget.Clause(index, EffectPart.CONDITION, i, b),
                "${zones}のカードの中身は、公開されている間しか分かりません。そのため、発動できるかを決めるときには、この場合分けは、" +
                    "${counted}、当てはまるとは数えません。" + stops +
                    (if (used.size > 1) "ほかの場合分けも、相手のカードを中身で読むので同じです。" else "") +
                    "効果を処理するときは、本物のカードで当てはまるかを決めます。",
                IssueCode.HIDDEN_CONDITION
            )
        }
        // 対戦で確かめる言い分：どの場合分けも同じ向きなら、その向きで言い切れる。
        when {
            all.none { it.negate } -> gateClaims += HiddenGate(site.effects, all.flatMap { it.scope.hiddenZones() }.toSet(), negated = false)
            all.all { it.negate } -> all.map { it.scope.hiddenZones() }.reduce { a, b -> a intersect b }
                .takeIf { it.isNotEmpty() }?.let { gateClaims += HiddenGate(site.effects, it, negated = true) }
        }
    }

    /**
     * この手順が、相手の手札・デッキの外にある（見えていたかもしれない）カードを、相手の手札・デッキへ動かしうるか。手札・デッキへ
     * 戻す手順と、素材を手札・デッキへ戻す素材召喚はそのまま。墓地へ送る手順も、「墓地へ送られる代わりに手札・デッキへ」の
     * 永続効果（どのカードのものでも）で動きうる。奪ったカードは持ち主の領域へ行くので、「このカード」も数える。「カードを
     * 発動する」は、発動したカードの効果が何をするか分からない。引く・デッキから送る・捨てるは、もともと相手の手札・デッキの
     * カードか自分のカードしか動かさない。
     */
    private fun Action.mayMoveSeenIntoHidden(): Boolean = when (this) {
        is ToHandAction, is ToDeckAction, is DestroyAction, is ToGraveAction, is ActivateCardAction -> true
        is MaterialSummonAction -> true
        else -> false
    }

    /** この手順が、相手の手札・デッキのカードを、そこから動かしうるか。 */
    private fun Action.mayTakeHidden(): Boolean {
        fun reaches(scope: CardScope) = !scope.selfOnly &&
            (scope.triggerCard != null || (scope.who != PlayerRef.SELF && scope.zoneList.any { it.isHidden }))
        return when (this) {
            is DrawAction -> who != PlayerRef.SELF
            is DiscardAction -> who != PlayerRef.SELF
            is MillAction -> who != PlayerRef.SELF
            is DestroyAction -> reaches(scope)
            is BanishAction -> reaches(scope)
            is ToHandAction -> reaches(scope)
            is ToGraveAction -> reaches(scope)
            is ToDeckAction -> reaches(scope)
            is SpecialSummonAction -> reaches(scope)
            is SetSpellTrapAction -> reaches(scope)
            is PlaceSpellTrapAction -> reaches(scope)
            is ActivateCardAction -> true
            is MaterialSummonAction -> reaches(summon) || reaches(material)
            else -> false
        }
    }

    /** このコストが、見えていたかもしれないカードを相手の手札・デッキへ動かしうるか（[mayMoveSeenIntoHidden] と同じ考え方）。 */
    private fun Cost.mayMoveSeenIntoHidden(): Boolean = when (this) {
        is MoveCost, is TributeCost, is DiscardSelfCost -> true
        else -> false
    }

    /** 公開されていない間は、満たすと言えない（「ある」）か、公開されていないカードがあれば満たさない（「無い」）【条件】。 */
    private fun gates(condition: CardExistsCondition): Boolean {
        val reach = condition.scope.hiddenReach()
        return if (condition.negate) reach != HiddenReach.NONE && condition.scope.filters.all { readsCardContent(listOf(it)) }
        else reach == HiddenReach.ONLY && condition.atLeast >= 1
    }

    private fun atLeastText(condition: CardExistsCondition): String = if (condition.atLeast > 1) "${condition.atLeast}枚以上" else ""

    /** フェイズを書いた【強制】の効果（GameEngine isPhaseMandatory と同じ）：そのフェイズになると、聞かずに起きる。 */
    private fun isPhaseMandatory(index: Int): Boolean =
        effect.clauses[index].mode == ActivationMode.MANDATORY && effect.phasesFor(index).isNotEmpty() && !effect.isTriggered(index)

    /**
     * 永続の効果が与える効果。受け取ったカードの効果として、その【条件】と（永続なら）処理を見る（受け取ったカードの共通の
     * 【条件】は分からない）。
     */
    private fun granted(given: EffectClause, target: IssueTarget) {
        if (!given.hasWork || given.actions.any { it is GrantEffectAction }) return
        if (given.mode.isContinuous) {
            val site = Site(gate = false, effects = emptySet(), triggered = false, force = true)
            given.conditions.forEach { condition(it, target, site, Place.GRANTED) }
            given.actions.forEachIndexed { i, a -> inForceStep(a, target, head = "与える効果の${i + 1}つ目の処理：", clauseIndex = null) }
            return
        }
        if (!given.mode.isStandalone) return
        val triggered = given.conditions.let { flatten(it) }.any { it is EventCondition && it.window == EventWindow.IMMEDIATE } ||
            given.timing == EffectTiming.ON_SUMMON || given.timing == EffectTiming.ON_DESTROYED || given.timing == EffectTiming.ON_ATTACK
        val site = Site(gate = true, effects = emptySet(), triggered = triggered)
        given.conditions.forEach { condition(it, target, site, Place.GRANTED) }
        costs(given.costs, emptyList(), { target }, site, Place.GRANTED)
    }

    /**
     * 【コスト】の「カードを動かす」「見せる」（レビュー b7 の RF-3）。発動できるかを決めるとき、エンジンはコストの候補を、
     * 発動する人が知ってよいカードだけで数える（GameEngine costStep の costPool・revealPool：[BlindRead.ABSENT]。払うときは本物の
     * カードで選ぶ）。相手の手札・デッキのカードを中身で選ぶコストは、当てはまるカードが公開されている間しか払えず、その間しか
     * 発動できない。【条件】の「〜が存在する」と同じ読み方なので、同じ印（[IssueCode.HIDDEN_CONDITION]）で言う。
     *
     * 言わないもの：候補を数えないコスト（「全て」「〜まで」を見せる、「〜まで」で動かす：1枚も無ければ払わずに発動できる）、
     * 枚数が0、「このカード」。【発動時】の効果だけのコストは、払えなければその効果を飛ばしてカードの発動を通すので、ここには
     * 来ない（呼ぶ所で外す）。前のコスト（[before] と、この一覧の前のもの）が、見えていたカードを相手の手札・デッキへ動かし
     * うるなら言わない（見積もりは、それを中身の分かるカードとして数える：[mayMoveSeenIntoHidden]）。
     */
    private fun costs(list: List<Cost>, before: List<Cost>, target: (Int) -> IssueTarget, site: Site, place: Place) {
        list.forEachIndexed { i, cost ->
            if ((before + list.take(i)).any { it.mayMoveSeenIntoHidden() }) return
            val scope = when (cost) {
                is MoveCost -> cost.scope.takeIf { !it.upTo }
                is RevealCost -> cost.scope.takeIf { !it.upTo && it.selection != SelectionMode.ALL }
                else -> null
            } ?: return@forEachIndexed
            if (scope.selfOnly) return@forEachIndexed
            val reach = scope.hiddenReach()
            if (reach == HiddenReach.NONE) return@forEachIndexed
            val fixed = (scope.countValue as? FixedValue)?.value
            if (fixed != null && fixed <= 0) return@forEachIndexed
            // 「全て」動かすコストは、1枚以上あれば払える。
            val needed = fixed?.let { if (scope.selection == SelectionMode.ALL) 1 else it }
            val zones = hiddenLabel(scope)
            val head = (if (place == Place.GRANTED) "与える効果の【コスト】：" else "") + "${zones}のカードの中身は、公開されている間しか分かりません。"
            val body = if (reach == HiddenReach.ONLY && needed != null) {
                val stops = when (place) {
                    Place.COMMON -> "この【コスト】は共通なので、それ以外のときは、この【コスト】が掛かる効果は、どれも発動できません。"
                    Place.GRANTED -> "それ以外のときは、与える効果は発動しません。"
                    else -> if (site.triggered) "それ以外のときは、この効果は発動しません。" else "それ以外のときは、この効果は発動できません。"
                }
                "そのため、この【コスト】は、当てはまるカードが${if (needed > 1) "${needed}枚以上" else ""}公開されている間しか払えません。$stops"
            } else {
                "そのため、発動できるかを決めるときは、この【コスト】に使えるカードとして、${zones}のカードは公開されているものしか数えません。"
            }
            issues += CardIssue(
                IssueSeverity.WARNING, target(i), head + body, IssueCode.HIDDEN_CONDITION,
                effectNeverRuns = false, inGrantedEffect = place == Place.GRANTED
            )
            // 対戦で確かめる言い分：当てはまるカードが1枚も公開されていない間は、この【コスト】が掛かる効果は発動しない。
            if (place != Place.GRANTED && reach == HiddenReach.ONLY && needed != null && site.effects.isNotEmpty()) {
                gateClaims += HiddenGate(site.effects, scope.hiddenZones(), negated = false)
            }
        }
    }

    /** 【条件】[condition]（[nested] なら「または」の中）。 */
    private fun condition(condition: Condition, target: IssueTarget, site: Site, place: Place, nested: Boolean = false) {
        when (condition) {
            is AnyOfCondition -> condition.conditions.forEach { this.condition(it, target, site, place, nested = true) }
            is CardExistsCondition -> exists(condition, target, site, place, nested)
            else -> Unit
        }
    }

    private fun exists(condition: CardExistsCondition, target: IssueTarget, site: Site, place: Place, nested: Boolean) {
        val scope = condition.scope
        val reach = scope.hiddenReach()
        if (reach == HiddenReach.NONE) return
        // 「1枚以上」でない「ある」は、いつも満たす（数は0より小さくならない）。
        if (!condition.negate && condition.atLeast <= 0) return
        // 発動できるかを決めるとき、「無い」を求める【条件】では、公開されていないカードは中身を読むフィルタに「当てはまるかも
        // しれない」と答え、中身を読まないフィルタ（表示形式など）は本物を読む（GameEngine matchesAllIn）。数えると言い切れるのは、
        // フィルタがどれも中身を読むときだけ。働いている効果では、公開されていないカードは中身を読むフィルタに当てはまらない。
        val gate = site.gate && (!condition.negate || scope.filters.all { readsCardContent(listOf(it)) })
        val force = site.force
        if (!gate && !force) return
        val zones = hiddenLabel(scope)
        val head = (if (place == Place.GRANTED) "与える効果の【条件】：" else "") +
            "${zones}のカードの中身は、公開されている間しか分かりません。"
        val which = if (nested) "「または」の中のこの条件" else "この【条件】"
        val body = when {
            !condition.negate && reach == HiddenReach.ONLY ->
                "そのため、${which}は、当てはまるカードが${atLeastText(condition)}公開されている間しか満たされません。" +
                    if (nested) "「または」のほかの条件では満たせます。" else outcome(place, gate, force, site.triggered, "それ以外のときは、")
            !condition.negate -> "そのため、${which}は、${zones}のカードを、公開されているものしか数えません。"
            else -> {
                val noun = "「無い」を求める${which}"
                val atGate = "${noun}は、${zones}に公開されていないカードが1枚でもあると満たされません。" +
                    if (nested) "" else outcome(place, gate = true, force = false, triggered = site.triggered, lead = "そのときは、")
                val inForce = "${noun}は、${zones}の公開されていないカードを数えません。" +
                    if (reach == HiddenReach.ONLY && !nested) "当てはまるカードが公開されていなければ、いつも満たされます。" else ""
                when {
                    gate && force -> "そのため、発動できるかを決めるときは、$atGate" + "働いている効果では、$inForce"
                    gate -> "そのため、$atGate"
                    else -> "そのため、$inForce"
                }
            }
        }
        issues += CardIssue(
            IssueSeverity.WARNING, target, head + body, IssueCode.HIDDEN_CONDITION,
            effectNeverRuns = false, inGrantedEffect = place == Place.GRANTED
        )
        // 対戦で確かめる言い分：効果の【条件】の直下で、満たされないと言い切ったもの。
        if (nested || place == Place.GRANTED) return
        if (gate && site.effects.isNotEmpty() && (condition.negate || reach == HiddenReach.ONLY)) {
            gateClaims += HiddenGate(site.effects, scope.hiddenZones(), condition.negate)
        }
        if (force && site.forceEffects.isNotEmpty() && !condition.negate && reach == HiddenReach.ONLY) {
            forceClaims += HiddenGate(site.forceEffects, scope.hiddenZones(), negated = false)
        }
    }

    /**
     * 満たされないとき（[lead]：「それ以外のときは、」など）に起きないこと（「〜。」まで）。[gate] は発動できるかを決めるところ、
     * [force] は働いている効果で読む【条件】か。
     */
    private fun outcome(place: Place, gate: Boolean, force: Boolean, triggered: Boolean, lead: String): String = when (place) {
        Place.COMMON -> "この【条件】は共通なので、${lead}このカードの効果はどれも" + when {
            gate && force -> "発動・適用されません。"
            gate -> "発動しません。"
            else -> "働きません。"
        }
        Place.GRANTED -> lead + if (gate) "与える効果は発動しません。" else "与える効果は働きません。"
        Place.CLAUSE -> lead + when {
            force -> "この効果は働きません。"
            triggered -> "この効果は発動しません。"
            else -> "この効果は発動できません。"
        }
        Place.ON_ACTIVATION -> "${lead}このカードを発動できません。"
    }

    /** 「相手の手札」「相手のデッキ」「相手の手札・デッキ」。 */
    private fun hiddenLabel(scope: CardScope): String =
        "相手の" + listOf(ZoneType.HAND, ZoneType.DECK).filter { it in scope.hiddenZones() }.joinToString("・") { it.label }
}
