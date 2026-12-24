package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cardforge.game.EffectNumbers
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

// ===========================================================================
// 効果の項目（処理・【条件】・【コスト】・【制限】）を編集するダイアログ
//
// 処理・条件・コストは欄が多いので、画面いっぱいに開く（FullScreenDialog）。いま組み立てている文は上に固定してあり、
// 欄を送っても見えている。回数の制限・縛りは欄が少ないので、小さなダイアログのまま（外側を触っても消えない）。
//
// どのダイアログも、値の読み書きは model/DialogValues.kt の決まりに従う（見張りは editor-dialog-values）:
//   - 何も変えずに「決定」したら、開いた値そのものを返す（keepIfUntouched）
//   - 数は、変えていない間は元の書き方のまま（writeNumber / writeTyped）
//   - 画面に出ていない値は残す（keepHidden）
// ここを作り直すときは、build() の中身を変えないこと。
// ===========================================================================

// ===========================================================================
// 述語（効果）の編集
// ===========================================================================

private enum class ActionType(val label: String, val usesScope: Boolean) {
    DESTROY("破壊する", true),
    BANISH("除外する", true),
    TO_HAND("手札に加える", true),
    TO_GRAVE("墓地へ送る", true),
    TO_DECK("デッキに戻す", true),
    SPECIAL_SUMMON("特殊召喚する", true),
    MODIFY_STAT("攻撃力・守備力を変化させる", true),
    CHANGE_POSITION("表示形式を変更する", true),
    DRAW("ドローする", false),
    DAMAGE("ダメージを与える", false),
    RECOVER("ライフを回復する", false),
    DISCARD("手札を捨てさせる", false),
    MILL("デッキから墓地へ送る", false),
    SET_SPELL_TRAP("魔法・罠ゾーンにセットする", true),
    PLACE_SPELL_TRAP("魔法・罠ゾーンに表側で置く", true),
    ACTIVATE_CARD("そのカードを発動する", true),
    GRANT_PROTECTION("耐性を与える（永続向き）", true),
    PREVENT_ATTACK("攻撃できなくする（永続向き）", true),
    GRANT_EFFECT("効果を与える（永続向き）", true),
    ADVANCE_PHASE("フェイズ・ターンを進める", false),
    MATERIAL_SUMMON("素材を送って特殊召喚する（儀式・融合など）", false),
    CREATE_TOKEN("トークンを特殊召喚する", false),
    ADD_COUNTER("カウンターを乗せる", true),
    REMOVE_COUNTER("カウンターを取り除く", true),
    REPLACE_DESTINATION("墓地へ送られる代わりに（永続向き）", true),
    RESTRICT("〜できなくする（制限を掛ける）", false),
    PERMIT("〜できるようにする（許可を与える）", false),
    REVEAL("カードを相手に見せる（公開する）", true),
    EXTRA_SUMMON("通常召喚できる回数を増やす", false),
    NEGATE("発動を無効にし破壊する", false),

    /**
     * 古いデータの「召喚の制限」（RestrictSummonAction）。今は【制限】の縛りで作るので、一覧には出さない。
     * 読み込むときに【制限】へ移すのは効果の直下の処理だけなので、場合分けや「効果を与える」の中には残っている。
     * 以前はこれを「発動を無効にし破壊する」として開き、何も触らずに「決定」しただけで、その処理に書き換えていた。
     */
    LEGACY_SUMMON_LOCK("召喚の制限（古い書き方）", false)
}

/** 述語の一覧に出す種類（古い書き方は、開いたときに表示するだけで選ばせない）。 */
private val selectableActionTypes: List<ActionType> =
    ActionType.entries.filter { it != ActionType.LEGACY_SUMMON_LOCK }

private fun typeOf(action: Action): ActionType = when (action) {
    is DestroyAction -> ActionType.DESTROY
    is BanishAction -> ActionType.BANISH
    is ToHandAction -> ActionType.TO_HAND
    is ToGraveAction -> ActionType.TO_GRAVE
    is ToDeckAction -> ActionType.TO_DECK
    is SpecialSummonAction -> ActionType.SPECIAL_SUMMON
    is ModifyStatAction -> ActionType.MODIFY_STAT
    is ChangePositionAction -> ActionType.CHANGE_POSITION
    is DrawAction -> ActionType.DRAW
    is DamageAction -> ActionType.DAMAGE
    is RecoverAction -> ActionType.RECOVER
    is DiscardAction -> ActionType.DISCARD
    is MillAction -> ActionType.MILL
    is SetSpellTrapAction -> ActionType.SET_SPELL_TRAP
    is PlaceSpellTrapAction -> ActionType.PLACE_SPELL_TRAP
    is ActivateCardAction -> ActionType.ACTIVATE_CARD
    is GrantProtectionAction -> ActionType.GRANT_PROTECTION
    is PreventAttackAction -> ActionType.PREVENT_ATTACK
    is GrantEffectAction -> ActionType.GRANT_EFFECT
    is AdvancePhaseAction -> ActionType.ADVANCE_PHASE
    is MaterialSummonAction -> ActionType.MATERIAL_SUMMON
    is CreateTokenAction -> ActionType.CREATE_TOKEN
    is AddCounterAction -> ActionType.ADD_COUNTER
    is RemoveCounterAction -> ActionType.REMOVE_COUNTER
    is ReplaceDestinationAction -> ActionType.REPLACE_DESTINATION
    is RestrictAction -> ActionType.RESTRICT
    is PermitAction -> ActionType.PERMIT
    // 旧データ用。そのまま残す（ほかの種類に読み替えない）。
    is RestrictSummonAction -> ActionType.LEGACY_SUMMON_LOCK
    is RevealAction -> ActionType.REVEAL
    is ExtraSummonAction -> ActionType.EXTRA_SUMMON
    NegateAction -> ActionType.NEGATE
}

private fun scopeOf(action: Action): CardScope? = when (action) {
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
    is GrantEffectAction -> action.scope
    is RevealAction -> action.scope
    is AddCounterAction -> action.scope
    is RemoveCounterAction -> action.scope
    is ReplaceDestinationAction -> action.scope
    else -> null
}

/**
 * 「主語・目的語・修飾語・述語」を選んで1つの効果を組み立てるダイアログ。
 */
@Composable
fun ActionDialog(
    initial: Action?,
    master: MasterData,
    /** 「トークンを特殊召喚する」で選べるトークンのカード。 */
    tokenCards: List<CardDef> = emptyList(),
    /** どこの文を編集しているか（「効果① › 【効果】」）。題の上に小さく出す。 */
    breadcrumb: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (Action) -> Unit
) {
    var type by remember { mutableStateOf(initial?.let(::typeOf) ?: ActionType.DESTROY) }
    var scope by remember {
        mutableStateOf(
            initial?.let(::scopeOf)
                ?: if (initial is RevealAction) RevealAction().scope else CardScope()
        )
    }
    var who by remember {
        mutableStateOf(
            when (initial) {
                is DrawAction -> initial.who
                is DamageAction -> initial.who
                is RecoverAction -> initial.who
                is DiscardAction -> initial.who
                is MillAction -> initial.who
                is ExtraSummonAction -> initial.who
                // 「出す側」。以前はここに無く、相手に出すトークンを開いただけで自分に出すトークンになっていた。
                is CreateTokenAction -> initial.controller
                else -> PlayerRef.SELF
            }
        )
    }
    var amount by remember {
        mutableIntStateOf(
            when (initial) {
                is DrawAction -> initial.count
                is DamageAction -> initial.amount
                is RecoverAction -> initial.amount
                is DiscardAction -> initial.count
                is MillAction -> initial.count
                else -> 1
            }
        )
    }
    var position by remember {
        mutableStateOf(
            when (initial) {
                is SpecialSummonAction -> initial.position
                is ChangePositionAction -> initial.position
                else -> Position.ATTACK
            }
        )
    }
    var summonController by remember {
        mutableStateOf((initial as? SpecialSummonAction)?.controller ?: PlayerRef.SELF)
    }
    var summonPositions by remember {
        mutableStateOf((initial as? SpecialSummonAction)?.choices ?: listOf(Position.ATTACK))
    }
    var stat by remember {
        mutableStateOf((initial as? ModifyStatAction)?.stat ?: StatKind.ATK)
    }
    var statValue by remember {
        mutableStateOf((initial as? ModifyStatAction)?.amountSpec ?: FixedValue(500))
    }
    var amountValue by remember {
        mutableStateOf(
            when (initial) {
                is DamageAction -> initial.amountSpec
                is RecoverAction -> initial.amountSpec
                else -> FixedValue(500)
            }
        )
    }
    var toBottom by remember {
        mutableStateOf((initial as? ToDeckAction)?.toBottom ?: false)
    }
    var randomDiscard by remember {
        mutableStateOf((initial as? DiscardAction)?.random ?: false)
    }
    var protection by remember {
        mutableStateOf((initial as? GrantProtectionAction)?.kind ?: ProtectionKind.OPPONENT_EFFECTS)
    }
    var revealDuration by remember {
        mutableStateOf(
            (initial as? RevealAction)?.duration ?: RevealDuration.MOMENT
        )
    }
    var granted by remember {
        mutableStateOf((initial as? GrantEffectAction)?.granted ?: EffectClause())
    }
    var advance by remember {
        mutableStateOf((initial as? AdvancePhaseAction)?.kind ?: PhaseAdvance.SKIP_PHASE)
    }
    var material by remember {
        mutableStateOf((initial as? MaterialSummonAction) ?: MaterialSummonAction())
    }
    // 開いた処理のカウンターの種類のまま（種類なしの「カウンター」も種類なしのまま。r-data-02）。
    var counterId by remember { mutableStateOf(counterKindAtOpen(initial, master)) }
    var counterAmount by remember {
        mutableStateOf<ValueSpec>(
            when (initial) {
                is AddCounterAction -> initial.amountSpec
                is RemoveCounterAction -> initial.amountSpec
                else -> FixedValue(1)
            }
        )
    }
    var tokenId by remember { mutableStateOf((initial as? CreateTokenAction)?.tokenCardId) }
    var tokenCount by remember {
        mutableStateOf((initial as? CreateTokenAction)?.countSpec ?: FixedValue(1))
    }
    var tokenPositions by remember {
        mutableStateOf((initial as? CreateTokenAction)?.choices ?: listOf(Position.ATTACK))
    }
    var replaceTo by remember {
        mutableStateOf((initial as? ReplaceDestinationAction)?.to ?: MoveDestination.BANISHED)
    }
    var restrict by remember { mutableStateOf((initial as? RestrictAction) ?: RestrictAction()) }
    var permit by remember { mutableStateOf((initial as? PermitAction) ?: PermitAction()) }
    var protectionFrom by remember {
        mutableStateOf((initial as? GrantProtectionAction)?.from ?: PlayerRef.OPPONENT)
    }
    var extraSummons by remember {
        mutableIntStateOf((initial as? ExtraSummonAction)?.count ?: 1)
    }
    var showGrantedAction by remember { mutableStateOf<Int?>(null) }
    var addingGrantedAction by remember { mutableStateOf(false) }
    var countValue by remember {
        mutableStateOf(
            when (initial) {
                is DrawAction -> initial.countSpec
                is MillAction -> initial.countSpec
                is DiscardAction -> initial.countSpec
                else -> FixedValue(1)
            }
        )
    }

    // 数の欄は、開いた処理と同じ種類のままなら元の書き方を残す（model/DialogValues.kt の writeNumber）。
    fun build(): Action = when (type) {
        ActionType.DESTROY -> DestroyAction(scope)
        ActionType.BANISH -> BanishAction(scope)
        ActionType.TO_HAND -> ToHandAction(scope)
        ActionType.TO_GRAVE -> ToGraveAction(scope)
        ActionType.TO_DECK -> ToDeckAction(scope, toBottom)
        ActionType.SPECIAL_SUMMON -> {
            val before = initial as? SpecialSummonAction
            val (first, choices) = writePositions(summonPositions, before?.position, before?.positionChoices)
            SpecialSummonAction(
                scope = scope,
                position = first,
                controller = summonController,
                positionChoices = choices
            )
        }
        ActionType.MODIFY_STAT -> {
            val before = (initial as? ModifyStatAction)?.let { NumberSlots(it.delta, it.deltaValue) }
            val n = writeNumber(statValue, before, default = 0)
            ModifyStatAction(scope, stat, n.plain, n.spec)
        }
        ActionType.CHANGE_POSITION -> ChangePositionAction(scope, position)
        ActionType.DRAW -> {
            val n = writeNumber(countValue, (initial as? DrawAction)?.let { NumberSlots(it.count, it.countValue) }, 1)
            DrawAction(who, n.plain, n.spec)
        }
        ActionType.DAMAGE -> {
            val n = writeNumber(amountValue, (initial as? DamageAction)?.let { NumberSlots(it.amount, it.amountValue) }, 0)
            DamageAction(who, n.plain, n.spec)
        }
        ActionType.RECOVER -> {
            val n = writeNumber(amountValue, (initial as? RecoverAction)?.let { NumberSlots(it.amount, it.amountValue) }, 0)
            RecoverAction(who, n.plain, n.spec)
        }
        ActionType.DISCARD -> {
            val n = writeNumber(countValue, (initial as? DiscardAction)?.let { NumberSlots(it.count, it.countValue) }, 1)
            DiscardAction(who, n.plain, randomDiscard, n.spec)
        }
        ActionType.MILL -> {
            val n = writeNumber(countValue, (initial as? MillAction)?.let { NumberSlots(it.count, it.countValue) }, 1)
            MillAction(who, n.plain, n.spec)
        }
        ActionType.SET_SPELL_TRAP -> SetSpellTrapAction(scope)
        ActionType.PLACE_SPELL_TRAP -> PlaceSpellTrapAction(scope)
        ActionType.ACTIVATE_CARD -> ActivateCardAction(scope)
        ActionType.GRANT_PROTECTION -> GrantProtectionAction(scope, protection, protectionFrom)
        ActionType.PREVENT_ATTACK -> PreventAttackAction(scope)
        ActionType.GRANT_EFFECT -> GrantEffectAction(scope, granted)
        ActionType.ADVANCE_PHASE -> AdvancePhaseAction(advance)
        ActionType.MATERIAL_SUMMON -> material
        ActionType.CREATE_TOKEN -> {
            val before = initial as? CreateTokenAction
            val n = writeNumber(tokenCount, before?.let { NumberSlots(it.count, it.countValue) }, 1)
            CreateTokenAction(tokenId, n.plain, who, writeChoices(tokenPositions, before?.positionChoices), n.spec)
        }
        ActionType.ADD_COUNTER -> {
            val before = (initial as? AddCounterAction)?.let { NumberSlots(it.amount, it.amountValue) }
            val n = writeNumber(counterAmount, before, 1) { it.coerceAtLeast(1) }
            AddCounterAction(scope, counterId, n.plain, n.spec)
        }
        ActionType.REMOVE_COUNTER -> {
            val before = (initial as? RemoveCounterAction)?.let { NumberSlots(it.amount, it.amountValue) }
            val n = writeNumber(counterAmount, before, 1) { it.coerceAtLeast(1) }
            RemoveCounterAction(scope, counterId, n.plain, n.spec)
        }
        ActionType.REPLACE_DESTINATION -> ReplaceDestinationAction(scope, replaceTo)
        ActionType.RESTRICT -> restrict
        ActionType.PERMIT -> permit
        ActionType.REVEAL -> RevealAction(scope, revealDuration)
        ActionType.EXTRA_SUMMON ->
            ExtraSummonAction(who, writeTyped(extraSummons, (initial as? ExtraSummonAction)?.count) { it.coerceAtLeast(1) })
        ActionType.NEGATE -> NegateAction
        // 選んで作ることはできない。開いた処理をそのまま返す。
        ActionType.LEGACY_SUMMON_LOCK -> initial as? RestrictSummonAction ?: RestrictSummonAction()
    }

    // 開いたときの組み立て。「決定」のときにこれと同じなら（何も変えていなければ）、開いた処理をそのまま返す。
    val opened = remember { build() }

    FullScreenDialog(
        title = if (initial == null) "効果の文を追加" else "効果の文を編集",
        breadcrumb = breadcrumb,
        preview = { SentencePreview(EffectTextRenderer.actionToText(build(), master) + "。") },
        onCancel = onDismiss,
        onConfirm = { onConfirm(keepIfUntouched(initial, opened, build())) }
    ) {
        // 遊び方の「効果の文の組み立て」と同じ順に聞く: どうする → 誰の → どこの → どう選んで何枚 → どんなカード。
        SheetSelect(
            label = "どうする",
            items = selectableActionTypes,
            selected = type,
            itemLabel = { it.label },
            groups = actionTypeGroups,
            // 古い書き方は一覧に無い。開いたときは、その名前を欄に出す。
            placeholder = type.label,
            // 新しく足すときは、まず「どうする」の一覧から選ぶ（1回押せば、その種類の欄が出る）。
            initiallyOpen = initial == null,
            onSelect = { type = it }
        )

        if (type.usesScope) {
            TitledGroup("対象") {
                CardScopeEditor(scope = scope, master = master) { scope = it }
            }
        }

        when (type) {
            ActionType.SPECIAL_SUMMON -> {
                ChoiceField("特殊召喚する側", PlayerRef.all, summonController, { it.label }) {
                    summonController = it
                }
                PositionChoices(summonPositions) { summonPositions = it }
            }

            ActionType.CHANGE_POSITION ->
                ChoiceField("変更後の表示形式", Position.all, position, { it.label }) { position = it }

            ActionType.MODIFY_STAT -> {
                ChoiceField("対象の数値", StatKind.all, stat, { it.label }) { stat = it }
                ValueSpecEditor(
                    label = "変化量",
                    spec = statValue,
                    master = master,
                    allowNegative = true,
                    meaning = ValueMeaning.POINTS
                ) { statValue = it }
            }

            ActionType.TO_DECK -> LabeledCheckbox("デッキの一番下に戻す", toBottom) { toBottom = it }

            ActionType.DRAW, ActionType.MILL -> {
                ChoiceField("対象プレイヤー", PlayerRef.all, who, { it.label }) { who = it }
                ValueSpecEditor("枚数", countValue, master, meaning = ValueMeaning.COUNT) { countValue = it }
            }

            ActionType.DAMAGE, ActionType.RECOVER -> {
                ChoiceField("対象プレイヤー", PlayerRef.all, who, { it.label }) { who = it }
                ValueSpecEditor("ポイント", amountValue, master, meaning = ValueMeaning.POINTS) { amountValue = it }
            }

            ActionType.DISCARD -> {
                ChoiceField("対象プレイヤー", PlayerRef.all, who, { it.label }) { who = it }
                ValueSpecEditor("枚数", countValue, master, meaning = ValueMeaning.COUNT) { countValue = it }
                LabeledCheckbox("ランダムに捨てさせる", randomDiscard) { randomDiscard = it }
            }

            ActionType.GRANT_PROTECTION -> {
                ChoiceField("与える耐性", ProtectionKind.all, protection, { it.label }) { protection = it }
                if (protection.usesSide) {
                    ChoiceField("誰の効果に対する耐性か", PlayerRef.all, protectionFrom, { it.label }) {
                        protectionFrom = it
                    }
                }
                HelpLine(CONTINUOUS_OR_TURN_HELP)
            }

            ActionType.PREVENT_ATTACK -> HelpLine(CONTINUOUS_OR_TURN_HELP)

            ActionType.PLACE_SPELL_TRAP -> HelpLine("発動はしないので、そのカードの永続の効果だけが働きます。")

            ActionType.GRANT_EFFECT -> {
                GroupTitle("与える効果")
                HelpLine(
                    "【発動タイプ】を「永続」にした効果に書いてください。" +
                        "このカードが【場所】にある間、上で指定したカードが下の効果を持つようになります。"
                )
                ChoiceField(
                    "与える効果の発動タイプ",
                    ActivationMode.all.filter { it != ActivationMode.ON_ACTIVATION },
                    granted.mode,
                    { it.label }
                ) { granted = granted.copy(mode = it) }
                LabeledCheckbox("与える効果を誘発即時にする", granted.quick) { granted = granted.copy(quick = it) }

                CaptionedField("与える効果の中身") {
                    granted.actions.forEachIndexed { position, given ->
                        InnerRow(
                            text = EffectTextRenderer.actionToText(given, master) + "。",
                            onEdit = { showGrantedAction = position },
                            onRemove = {
                                granted = granted.copy(
                                    actions = granted.actions.toMutableList().also { it.removeAt(position) }
                                )
                            }
                        )
                    }
                    ActionChip("与える効果の文を追加") { addingGrantedAction = true }
                }
            }

            ActionType.MATERIAL_SUMMON -> {
                HelpLine(
                    "儀式召喚や融合召喚のように、素材を送って特殊召喚します。" +
                        "素材の条件を満たせないと発動できません。"
                )
                NestedBox("特殊召喚するモンスター（どこから・どんなカード）") {
                    CardScopeEditor(material.summon, master) { material = material.copy(summon = it) }
                }
                NestedBox("素材にするカード（どこから・どんなカード）") {
                    CardScopeEditor(material.material, master, showCount = false) {
                        material = material.copy(material = it)
                    }
                }
                ChoiceField("素材の行き先", MoveDestination.all, material.destination, { it.label }) {
                    material = material.copy(destination = it)
                }
                ChoiceField("素材に求める条件", MaterialRequirement.all, material.requirement, { it.label }) {
                    material = material.copy(requirement = it)
                }
                if (material.requirement == MaterialRequirement.COUNT) {
                    ValueSpecEditor(
                        "必要な枚数",
                        material.countValue ?: FixedValue(material.count),
                        master,
                        meaning = ValueMeaning.COUNT
                    ) { spec ->
                        material = if (spec is FixedValue) {
                            material.copy(count = spec.value.coerceIn(1, 9), countValue = null)
                        } else {
                            material.copy(countValue = spec)
                        }
                    }
                }
                PositionChoices(material.choices, showHelp = false) { material = material.copy(positionChoices = it) }
            }

            ActionType.ADD_COUNTER, ActionType.REMOVE_COUNTER -> {
                CounterPicker(master, counterId) { counterId = it }
                ValueSpecEditor("個数", counterAmount, master, meaning = ValueMeaning.COUNT) { counterAmount = it }
            }

            ActionType.CREATE_TOKEN -> {
                ChoiceField("出す側", PlayerRef.all, who, { it.label }) { who = it }
                if (tokenCards.isEmpty()) {
                    InfoBanner(
                        "トークンのカードがまだありません。このカードを保存したあと、" +
                            "カードを新しく作り、「召喚のしかた」で「トークンにする」を付けてください。",
                        tone = BannerTone.Notice
                    )
                } else {
                    ChoiceField(
                        "出すトークン",
                        tokenCards,
                        tokenCards.firstOrNull { it.id == tokenId },
                        { it.name }
                    ) { tokenId = it.id }
                }
                ValueSpecEditor("体数", tokenCount, master, meaning = ValueMeaning.COUNT) { tokenCount = it }
                PositionChoices(tokenPositions, showHelp = false) { tokenPositions = it }
            }

            ActionType.REPLACE_DESTINATION -> {
                ChoiceField("墓地へ送られる代わりに", MoveDestination.all, replaceTo, { it.label }) { replaceTo = it }
                HelpLine(
                    "【発動タイプ】を「永続」にした効果に書いてください。" +
                        "上で指定したカードが墓地へ送られるとき、行き先が差し替わります。"
                )
            }

            ActionType.RESTRICT -> {
                ChoiceField("制限を受ける側", PlayerRef.all, restrict.who, { it.label }) {
                    restrict = restrict.copy(who = it)
                }
                ChoiceField("できなくすること", RestrictionKind.all, restrict.kind, { it.label }) {
                    restrict = restrict.copy(kind = it)
                }
                ChoiceField(
                    "続く長さ（発動する効果のとき）", RestrictionDuration.all, restrict.duration, { it.label }
                ) { restrict = restrict.copy(duration = it) }
                LabeledCheckbox(EXCEPT_LABEL, restrict.except) { restrict = restrict.copy(except = it) }
                CaptionedField("対象のカードの絞り込み（空なら${restrict.kind.defaultNoun}全体）") {
                    FilterChips(restrict.filters, master) { restrict = restrict.copy(filters = it) }
                }
                HelpLine(
                    "【発動タイプ】を「永続」にすると、このカードが【場所】にある間ずっと掛かります。" +
                        "発動する効果に書くと、上で選んだ長さだけ掛かります。\n" +
                        "効果ではなく発動そのものに付けたい場合は、【制限】の縛りに書いてください" +
                        "（無効にされても残ります）。"
                )
            }

            ActionType.PERMIT -> {
                ChoiceField("許可を受ける側", PlayerRef.all, permit.who, { it.label }) {
                    permit = permit.copy(who = it)
                }
                ChoiceField("できるようにすること", PermissionKind.all, permit.kind, { it.label }) {
                    permit = permit.copy(kind = it)
                }
                ChoiceField(
                    "続く長さ（発動する効果のとき）", RestrictionDuration.all, permit.duration, { it.label }
                ) { permit = permit.copy(duration = it) }
                LabeledCheckbox(EXCEPT_LABEL, permit.except) { permit = permit.copy(except = it) }
                CaptionedField("対象のカードの絞り込み（空なら${permit.kind.defaultNoun}全体）") {
                    FilterChips(permit.filters, master) { permit = permit.copy(filters = it) }
                }
            }

            ActionType.EXTRA_SUMMON -> {
                ChoiceField("誰が", PlayerRef.all, who, { it.label }) { who = it }
                BoundedNumberField("増やす回数", extraSummons) { extraSummons = it }
                HelpLine("そのターンだけ、通常召喚・セットできる回数が増えます。")
            }

            ActionType.ADVANCE_PHASE -> {
                ChoiceField("どう進めるか", PhaseAdvance.all, advance, { it.label }) { advance = it }
                HelpLine(
                    "効果の処理が全て終わってから適用されます。" +
                        "相手ターンに使いたい場合は【誘発即時】を付けてください。"
                )
            }

            ActionType.REVEAL -> {
                ChoiceField("見せ方", RevealDuration.all, revealDuration, { it.label }) { revealDuration = it }
                HelpLine("「その場だけ」は見せて終わり、それ以外は指定の間、相手の画面にも中身が出たままになります。")
            }

            ActionType.NEGATE -> HelpLine(
                "相手が発動したカードや、召喚・攻撃宣言に対して発動すると、" +
                    "それを無効にして破壊します。罠カードでの使用を想定しています。"
            )

            // 古いデータの処理。エンジンはこの形の処理を何もしないので、そう伝える。
            ActionType.LEGACY_SUMMON_LOCK -> InfoBanner(LEGACY_SUMMON_LOCK_NOTE, tone = BannerTone.Danger)

            else -> Unit
        }
    }

    // 与える効果の中身は、同じダイアログをもう一段開いて組み立てる。
    if (addingGrantedAction || showGrantedAction != null) {
        val position = showGrantedAction
        ActionDialog(
            initial = position?.let { granted.actions.getOrNull(it) },
            master = master,
            tokenCards = tokenCards,
            breadcrumb = listOfNotNull(breadcrumb, "与える効果").joinToString(" › "),
            onDismiss = {
                addingGrantedAction = false
                showGrantedAction = null
            },
            onConfirm = { given ->
                granted = granted.copy(
                    actions = if (position == null) granted.actions + given
                    else granted.actions.toMutableList().also { it[position] = given }
                )
                addingGrantedAction = false
                showGrantedAction = null
            }
        )
    }
}

/** 「指定したカード以外」に掛けるチェックの言い方（処理・縛りで共通）。 */
internal const val EXCEPT_LABEL = "指定したカード「以外」を対象にする"

private const val CONTINUOUS_OR_TURN_HELP =
    "【発動タイプ】を「永続」にすると常に適用され、発動する効果に書くとそのターンの間だけ適用されます。"

/** 「どうする」の一覧の区切り。30種類を1列に並べると探しにくいので、まとまりごとに見出しを付ける。 */
private val actionTypeGroups: List<Pair<String, List<ActionType>>> = run {
    val groups = listOf(
        "カードを動かす" to listOf(
            ActionType.DESTROY, ActionType.BANISH, ActionType.TO_HAND, ActionType.TO_GRAVE, ActionType.TO_DECK,
            ActionType.SPECIAL_SUMMON, ActionType.SET_SPELL_TRAP, ActionType.PLACE_SPELL_TRAP
        ),
        "プレイヤーに起きること" to listOf(
            ActionType.DRAW, ActionType.DAMAGE, ActionType.RECOVER, ActionType.DISCARD, ActionType.MILL,
            ActionType.EXTRA_SUMMON
        ),
        "カードの状態を変える" to listOf(
            ActionType.MODIFY_STAT, ActionType.CHANGE_POSITION, ActionType.ADD_COUNTER, ActionType.REMOVE_COUNTER,
            ActionType.REVEAL, ActionType.ACTIVATE_CARD
        ),
        "特別な召喚" to listOf(ActionType.MATERIAL_SUMMON, ActionType.CREATE_TOKEN),
        "進行・無効" to listOf(ActionType.ADVANCE_PHASE, ActionType.NEGATE),
        "永続の効果向き" to listOf(
            ActionType.GRANT_PROTECTION, ActionType.PREVENT_ATTACK, ActionType.GRANT_EFFECT,
            ActionType.REPLACE_DESTINATION, ActionType.RESTRICT, ActionType.PERMIT
        )
    )
    // 種類を足したのに、どのまとまりにも入れ忘れたときのために、残りは「そのほか」に出す（選べなくならないように）。
    val rest = selectableActionTypes - groups.flatMap { it.second }.toSet()
    if (rest.isEmpty()) groups else groups + ("そのほか" to rest)
}

/** 特殊召喚するときに選べる表示形式（1つ以上）。 */
@Composable
private fun PositionChoices(selected: List<Position>, showHelp: Boolean = true, onChange: (List<Position>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        FieldCaption("選べる表示形式")
        FlowRowSimple {
            Position.all.forEach { candidate ->
                ChoiceChip(candidate.label, selected = candidate in selected, multi = true) {
                    onChange(
                        if (candidate in selected) (selected - candidate).ifEmpty { listOf(candidate) }
                        else selected + candidate
                    )
                }
            }
        }
        if (showHelp) {
            HelpLine(
                if (selected.size > 1) "2つ以上選ぶと、効果を処理するときにプレイヤーが選びます。"
                else "1つだけ選ぶと、その表示形式で固定されます。"
            )
        }
    }
}

/**
 * ダイアログの中に並べる、入れ子の項目の1行（与える効果の文、「または」でつなぐ条件）。
 * 行を押すと編集、右の ✕ で外す。
 */
@Composable
private fun InnerRow(text: String, onEdit: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(Surface2)
            .clickable(role = Role.Button, onClickLabel = "編集", onClick = onEdit)
            .padding(start = Space.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = OnSurface,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = Space.md)
        )
        IconButton(onClick = onRemove) {
            Icon(Icons.Rounded.Close, contentDescription = "削除", tint = OnSurfaceVariant)
        }
    }
}

// ===========================================================================
// 条件
// ===========================================================================

private enum class ConditionType(val label: String) {
    EVENT("〜した場合／〜したターン（出来事）"),
    SELF_ZONE("このカードが〇〇にある"),
    PHASE("〇〇フェイズである"),
    EXISTS("特定のカードが存在する"),
    LIFE("ライフが一定値である"),
    ZONE_COUNT("領域の枚数が一定値である"),
    COUNTER("カウンターが乗っている"),
    ANY_OF("いずれかを満たす（または）")
}

@Composable
fun ConditionDialog(
    master: MasterData,
    initial: Condition? = null,
    /** どこの条件を編集しているか（「効果① › 【条件】」）。題の上に小さく出す。 */
    breadcrumb: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (Condition) -> Unit
) {
    var type by remember {
        mutableStateOf(
            when (initial) {
                is EventCondition -> ConditionType.EVENT
                is SelfZoneCondition -> ConditionType.SELF_ZONE
                is PhaseCondition -> ConditionType.PHASE
                is CardExistsCondition -> ConditionType.EXISTS
                is LifeCondition -> ConditionType.LIFE
                is ZoneCountCondition -> ConditionType.ZONE_COUNT
                is AnyOfCondition -> ConditionType.ANY_OF
                is CounterCondition -> ConditionType.COUNTER
                null -> ConditionType.EVENT
            }
        )
    }
    var scope by remember {
        mutableStateOf(
            (initial as? CardExistsCondition)?.scope
                ?: CardScope(who = PlayerRef.SELF, zone = ZoneType.FIELD)
        )
    }
    var event by remember {
        mutableStateOf((initial as? EventCondition)?.event ?: GameEventType.SUMMONED)
    }
    var eventWho by remember {
        mutableStateOf((initial as? EventCondition)?.who ?: PlayerRef.OPPONENT)
    }
    var eventSelfOnly by remember {
        mutableStateOf((initial as? EventCondition)?.selfOnly ?: false)
    }
    var eventFilters by remember {
        mutableStateOf((initial as? EventCondition)?.filters ?: emptyList())
    }
    var eventCause by remember {
        mutableStateOf((initial as? EventCondition)?.cause ?: CauseFilter.ANY)
    }
    var eventWindow by remember {
        mutableStateOf((initial as? EventCondition)?.window ?: EventWindow.IMMEDIATE)
    }
    var eventSourceFilters by remember {
        mutableStateOf((initial as? EventCondition)?.sourceFilters ?: emptyList())
    }
    var anyOf by remember {
        mutableStateOf((initial as? AnyOfCondition)?.conditions ?: emptyList())
    }
    var counterScope by remember {
        mutableStateOf((initial as? CounterCondition)?.scope ?: CardScope(selfOnly = true))
    }
    // 開いた条件のカウンターの種類のまま（種類なしの「カウンター」も種類なしのまま。r-data-02）。
    var counterId by remember { mutableStateOf(counterKindAtOpen(initial, master)) }
    var counterValue by remember { mutableIntStateOf((initial as? CounterCondition)?.value ?: 1) }
    var counterCmp by remember { mutableStateOf((initial as? CounterCondition)?.cmp ?: Cmp.GE) }
    var editingAnyOf by remember { mutableStateOf<Int?>(null) }
    var addingAnyOf by remember { mutableStateOf(false) }
    var atLeast by remember { mutableIntStateOf((initial as? CardExistsCondition)?.atLeast ?: 1) }
    var negate by remember { mutableStateOf((initial as? CardExistsCondition)?.negate ?: false) }
    var who by remember {
        mutableStateOf(
            when (initial) {
                is LifeCondition -> initial.who
                is ZoneCountCondition -> initial.who
                else -> PlayerRef.SELF
            }
        )
    }
    var cmp by remember {
        mutableStateOf(
            when (initial) {
                is LifeCondition -> initial.cmp
                is ZoneCountCondition -> initial.cmp
                else -> Cmp.LE
            }
        )
    }
    var value by remember {
        mutableIntStateOf(
            when (initial) {
                is LifeCondition -> initial.value
                is ZoneCountCondition -> initial.value
                else -> 2000
            }
        )
    }
    var zone by remember {
        mutableStateOf((initial as? ZoneCountCondition)?.zone ?: ZoneType.HAND)
    }
    var phases by remember { mutableStateOf((initial as? PhaseCondition)?.phases ?: emptyList()) }
    var phaseWho by remember { mutableStateOf((initial as? PhaseCondition)?.who) }
    var selfZones by remember {
        mutableStateOf((initial as? SelfZoneCondition)?.zones ?: emptyList())
    }

    fun build(): Condition = when (type) {
        ConditionType.EVENT -> EventCondition(
            event = event,
            who = eventWho,
            selfOnly = eventSelfOnly,
            // 「このカード自身が対象のときだけ」の間は対象の条件を見ない。この場でチェックを入れたときだけ消し、
            // 開いたときから付いていた条件（読み込んだデータなど）は残す。
            filters = keepHidden(
                eventFilters, eventSelfOnly, (initial as? EventCondition)?.selfOnly,
                meaningless = eventSelfOnly, cleared = emptyList()
            ),
            cause = eventCause,
            window = eventWindow,
            sourceFilters = eventSourceFilters
        )

        ConditionType.ANY_OF -> AnyOfCondition(anyOf)
        ConditionType.COUNTER ->
            CounterCondition(counterScope, counterId, counterCmp, counterValue)

        ConditionType.SELF_ZONE -> SelfZoneCondition(selfZones)
        ConditionType.PHASE -> PhaseCondition(phases, phaseWho)
        ConditionType.EXISTS -> CardExistsCondition(
            scope,
            writeTyped(atLeast, (initial as? CardExistsCondition)?.atLeast) { it.coerceAtLeast(1) },
            negate
        )
        ConditionType.LIFE -> LifeCondition(who, cmp, value)
        ConditionType.ZONE_COUNT -> ZoneCountCondition(who, zone, cmp, value)
    }

    // 開いたときの組み立て。「決定」のときにこれと同じなら、開いた条件をそのまま返す。
    val opened = remember { build() }

    FullScreenDialog(
        title = if (initial == null) "【条件】を追加" else "【条件】を編集",
        breadcrumb = breadcrumb,
        preview = { SentencePreview(EffectTextRenderer.conditionToText(build(), master)) },
        onCancel = onDismiss,
        onConfirm = { onConfirm(keepIfUntouched(initial, opened, build())) }
    ) {
        // 新しく足すときは、まず種類の一覧から選ぶ。
        SheetSelect(
            "条件の種類", ConditionType.entries.toList(), type, { it.label }, initiallyOpen = initial == null
        ) { type = it }

        when (type) {
            ConditionType.EVENT -> {
                HelpLine(
                    "この条件を付けると、その出来事が起きたときに発動する効果になります。" +
                        "付けない効果は、自分のメインフェイズに手動で発動する効果です。"
                )
                ChoiceField("出来事", GameEventType.all, event, { it.label }) { event = it }
                ChoiceField("いつまで見るか", EventWindow.all, eventWindow, { it.label }) { eventWindow = it }
                ChoiceField("何が原因で起きたか", CauseFilter.all, eventCause, { it.label }) { eventCause = it }
                HelpLine(
                    "「相手・自分」は、この効果を持つカードの持ち主から見た呼び方です。" +
                        "コストの支払いも、そのカードを発動した側の効果として扱います。"
                )

                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    FieldCaption("出来事を起こしたカードを限定する（任意）")
                    HelpLine("「闇属性モンスターの効果によって」のように、出来事を起こした側のカードを絞れます。")
                    FilterChips(eventSourceFilters, master, addLabel = "起こした側の絞り込み") {
                        eventSourceFilters = it
                    }
                }

                LabeledCheckbox(
                    if (event.isPlayerEvent) "このカードが原因のときだけ" else "このカード自身が対象のときだけ",
                    eventSelfOnly
                ) { eventSelfOnly = it }
                if (!eventSelfOnly || event.isPlayerEvent) {
                    ChoiceField(
                        if (eventSelfOnly) "誰に起きた出来事か" else "誰の側の出来事か",
                        PlayerRef.all, eventWho, { it.label }
                    ) { eventWho = it }
                }
                if (!eventSelfOnly && !event.isPlayerEvent) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        FieldCaption("対象のカードを限定する（任意）")
                        FilterChips(eventFilters, master) { eventFilters = it }
                    }
                }
            }

            ConditionType.COUNTER -> {
                TitledGroup("カウンターが乗っているカード") {
                    CardScopeEditor(counterScope, master, showCount = false) { counterScope = it }
                }
                CounterPicker(master, counterId) { counterId = it }
                BoundedNumberField("個数", counterValue) { counterValue = it.coerceAtLeast(0) }
                ChoiceField("比較", Cmp.all, counterCmp, { it.label }) { counterCmp = it }
            }

            ConditionType.ANY_OF -> {
                HelpLine(
                    "並べた条件のうち、どれか1つを満たせば発動できます。" +
                        "「かつ」で結びたい条件は、条件を分けて追加してください。"
                )
                anyOf.forEachIndexed { position, inner ->
                    InnerRow(
                        text = EffectTextRenderer.conditionToText(inner, master),
                        onEdit = { editingAnyOf = position },
                        onRemove = { anyOf = anyOf.toMutableList().also { it.removeAt(position) } }
                    )
                }
                ActionChip("「または」でつなぐ条件を追加") { addingAnyOf = true }
            }

            ConditionType.SELF_ZONE -> {
                HelpLine(
                    "この効果を持つカード自身がどこにあるかを見ます。" +
                        "「送られた場所によって」のような場合分けに使います。"
                )
                FlowRowSimple {
                    ZoneType.all.forEach { candidate ->
                        ChoiceChip(candidate.label, selected = candidate in selfZones, multi = true) {
                            selfZones =
                                if (candidate in selfZones) selfZones - candidate
                                else selfZones + candidate
                        }
                    }
                }
            }

            ConditionType.PHASE -> {
                HelpLine(
                    "指定したフェイズにだけ発動できるようになります。" +
                        "エンドフェイズのように操作できないフェイズでも、そのときに発動するか確認が出ます。"
                )
                FlowRowSimple {
                    Phase.all.forEach { candidate ->
                        ChoiceChip(candidate.label, selected = candidate in phases, multi = true) {
                            phases =
                                if (candidate in phases) phases - candidate
                                else phases + candidate
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    FieldCaption("どちらのターンか")
                    FlowRowSimple {
                        ChoiceChip("指定なし", selected = phaseWho == null) { phaseWho = null }
                        ChoiceChip("自分のターン", selected = phaseWho == PlayerRef.SELF) {
                            phaseWho = PlayerRef.SELF
                        }
                        ChoiceChip("相手のターン", selected = phaseWho == PlayerRef.OPPONENT) {
                            phaseWho = PlayerRef.OPPONENT
                        }
                        ChoiceChip("お互いのターン", selected = phaseWho == PlayerRef.BOTH) {
                            phaseWho = PlayerRef.BOTH
                        }
                    }
                    HelpLine("「指定なし」なら、罠は相手ターンでも、それ以外は自分のターンに発動できます。")
                }
            }

            ConditionType.EXISTS -> {
                TitledGroup("存在するカード") { CardScopeEditor(scope, master) { scope = it } }
                BoundedNumberField("必要な数", atLeast) { atLeast = it }
                LabeledCheckbox("逆に「存在しない」ことを条件にする", negate) { negate = it }
            }

            ConditionType.LIFE -> {
                ChoiceField("対象", PlayerRef.all, who, { it.label }) { who = it }
                BoundedNumberField("ライフ", value) { value = it }
                ChoiceField("比較", Cmp.all, cmp, { it.label }) { cmp = it }
            }

            ConditionType.ZONE_COUNT -> {
                ChoiceField("対象", PlayerRef.all, who, { it.label }) { who = it }
                ChoiceField("領域", ZoneType.all, zone, { it.label }) { zone = it }
                BoundedNumberField("枚数", value) { value = it }
                ChoiceField("比較", Cmp.all, cmp, { it.label }) { cmp = it }
            }
        }
    }

    // 「または」でつなぐ条件は、同じダイアログをもう一段開いて作る。
    if (addingAnyOf || editingAnyOf != null) {
        val position = editingAnyOf
        ConditionDialog(
            master = master,
            initial = position?.let { anyOf.getOrNull(it) },
            breadcrumb = listOfNotNull(breadcrumb, "または").joinToString(" › "),
            onDismiss = {
                addingAnyOf = false
                editingAnyOf = null
            },
            onConfirm = { inner ->
                anyOf = if (position == null) anyOf + inner
                else anyOf.toMutableList().also { it[position] = inner }
                addingAnyOf = false
                editingAnyOf = null
            }
        )
    }
}

// ===========================================================================
// コスト
// ===========================================================================

// よく使う簡単なものを先に並べる（「カードを動かす」は何でも書けるぶん、欄が多い）。
private enum class CostType(val label: String) {
    PAY_LIFE("ライフを払う"),
    SELF_TO_GRAVE("このカードを墓地へ送る"),
    SELF_BANISH("このカードを除外する"),
    TRIBUTE("自分フィールドのモンスターをリリースする"),
    MILL("自分のデッキから墓地へ送る"),
    MOVE("カードを動かす（対象を自由に指定）"),
    REVEAL("カードを相手に見せる（公開する）"),
    COUNTER("カウンターを取り除く")
}

@Composable
fun CostDialog(
    master: MasterData,
    initial: Cost? = null,
    /** どこのコストを編集しているか（「効果① › 【コスト】」）。題の上に小さく出す。 */
    breadcrumb: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (Cost) -> Unit
) {
    var type by remember {
        mutableStateOf(
            when (initial) {
                is MoveCost -> CostType.MOVE
                is PayLifeCost -> CostType.PAY_LIFE
                is DiscardSelfCost ->
                    if (initial.banish) CostType.SELF_BANISH else CostType.SELF_TO_GRAVE

                is MillCost -> CostType.MILL
                is RevealCost -> CostType.REVEAL
                is CounterCost -> CostType.COUNTER
                is TributeCost -> CostType.TRIBUTE
                // 新しく作るときは、いちばん簡単な「ライフを払う」から始める。
                null -> CostType.PAY_LIFE
                // 「手札を捨てる」「墓地から除外する」は一覧に種類が無いので、「カードを動かす」で開く（下の scope を参照）。
                else -> CostType.MOVE
            }
        )
    }
    var amount by remember {
        mutableStateOf<ValueSpec>((initial as? PayLifeCost)?.amountSpec ?: FixedValue(500))
    }
    var tributeCount by remember {
        mutableStateOf<ValueSpec>((initial as? TributeCost)?.countSpec ?: FixedValue(1))
    }
    var tributeFilters by remember {
        mutableStateOf((initial as? TributeCost)?.filters ?: emptyList())
    }
    var count by remember { mutableIntStateOf((initial as? MillCost)?.count ?: 1) }
    // 「手札を捨てる」（DiscardCost）と「墓地から除外する」（BanishFromGraveCost）は、この一覧に種類が無いので
    // 「カードを動かす」で開く。対象には、そのコストの本当の枚数と条件を入れておく（UnlistedCosts）。
    var scope by remember {
        mutableStateOf(
            (initial as? MoveCost)?.scope
                ?: UnlistedCosts.scopeOf(initial)
                ?: CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, count = 1)
        )
    }
    var destination by remember {
        mutableStateOf(
            (initial as? MoveCost)?.destination
                ?: UnlistedCosts.destinationOf(initial)
                ?: MoveDestination.GRAVEYARD
        )
    }
    var revealScope by remember {
        mutableStateOf((initial as? RevealCost)?.scope ?: RevealCost().scope)
    }
    var revealDuration by remember {
        mutableStateOf((initial as? RevealCost)?.duration ?: RevealDuration.MOMENT)
    }
    var counterScope by remember {
        mutableStateOf((initial as? CounterCost)?.scope ?: CardScope(selfOnly = true))
    }
    // 開いたコストの種類のまま（種類なしの「カウンター」も種類なしのまま）。EffectSection.kt の counterKindAtOpen。
    var counterId by remember { mutableStateOf(counterKindAtOpen(initial, master)) }
    var counterAmount by remember {
        mutableStateOf<ValueSpec>((initial as? CounterCost)?.amountSpec ?: FixedValue(1))
    }

    fun build(): Cost = when (type) {
        // 種類を変えず、対象と動かす先がまだ元のコストで書ける形なら、元の種類のまま返す
        // （何も触らずに「決定」したときは元のコストそのもの）。書けない形に変えたときだけ MoveCost になる。
        CostType.MOVE -> UnlistedCosts.rebuild(initial, scope, destination) ?: MoveCost(scope, destination)
        // 数の欄は、開いたコストと同じ種類のままなら元の書き方を残す（model/DialogValues.kt の writeNumber）。
        // 「0以上」「1以上」に収めるのは、利用者が打った値だけ。
        CostType.PAY_LIFE -> {
            val before = (initial as? PayLifeCost)?.let { NumberSlots(it.amount, it.amountValue) }
            val n = writeNumber(amount, before, 0) { it.coerceAtLeast(0) }
            PayLifeCost(n.plain, n.spec)
        }
        CostType.TRIBUTE -> {
            val before = (initial as? TributeCost)?.let { NumberSlots(it.count, it.countValue) }
            val n = writeNumber(tributeCount, before, 1) { it.coerceAtLeast(1) }
            TributeCost(n.plain, tributeFilters, n.spec)
        }
        CostType.SELF_TO_GRAVE -> DiscardSelfCost(banish = false)
        CostType.SELF_BANISH -> DiscardSelfCost(banish = true)
        CostType.MILL -> MillCost(writeTyped(count, (initial as? MillCost)?.count) { it.coerceAtLeast(1) })
        CostType.REVEAL -> RevealCost(revealScope, revealDuration)
        CostType.COUNTER -> {
            val before = (initial as? CounterCost)?.let { NumberSlots(it.amount, it.amountValue) }
            val n = writeNumber(counterAmount, before, 1) { it.coerceAtLeast(1) }
            CounterCost(counterScope, counterId, n.plain, n.spec)
        }
    }

    // 開いたときの組み立て。「決定」のときにこれと同じなら、開いたコストをそのまま返す。
    val opened = remember { build() }

    FullScreenDialog(
        title = if (initial == null) "【コスト】を追加" else "【コスト】を編集",
        breadcrumb = breadcrumb,
        preview = { SentencePreview(EffectTextRenderer.costToText(build(), master)) },
        onCancel = onDismiss,
        onConfirm = { onConfirm(keepIfUntouched(initial, opened, build())) }
    ) {
        // 新しく足すときは、まず種類の一覧から選ぶ。
        SheetSelect(
            "コストの種類", CostType.entries.toList(), type, { it.label }, initiallyOpen = initial == null
        ) { type = it }

        when (type) {
            CostType.MOVE -> {
                HelpLine(
                    "効果と同じ対象指定が使えます。" +
                        "「自分の墓地のカード1枚をデッキの一番上に戻す」のようなコストも書けます。"
                )
                TitledGroup("動かすカード") { CardScopeEditor(scope, master) { scope = it } }
                ChoiceField("動かす先", MoveDestination.all, destination, { it.label }) { destination = it }
            }

            CostType.PAY_LIFE ->
                ValueSpecEditor("支払うライフ", amount, master, meaning = ValueMeaning.POINTS) { amount = it }

            CostType.TRIBUTE -> {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    FieldCaption("リリースするモンスターの絞り込み（任意）")
                    FilterChips(tributeFilters, master) { tributeFilters = it }
                }
                ValueSpecEditor("体数", tributeCount, master, meaning = ValueMeaning.COUNT) { tributeCount = it }
            }

            CostType.REVEAL -> {
                TitledGroup("見せるカード") { CardScopeEditor(revealScope, master) { revealScope = it } }
                ChoiceField("見せ方", RevealDuration.all, revealDuration, { it.label }) { revealDuration = it }
            }

            CostType.COUNTER -> {
                TitledGroup("カウンターを取り除くカード") {
                    CardScopeEditor(counterScope, master, showCount = false) { counterScope = it }
                }
                CounterPicker(master, counterId) { counterId = it }
                ValueSpecEditor("取り除く個数", counterAmount, master, meaning = ValueMeaning.COUNT) {
                    counterAmount = it
                }
            }

            CostType.SELF_TO_GRAVE, CostType.SELF_BANISH -> HelpLine(
                "発動するこのカード自身をコストにします。" +
                    "手札で発動するモンスターを、発動と同時に墓地へ送りたいときに使います。" +
                    "効果の解決後に送りたい場合は、コストではなく【発動後】を指定してください。"
            )

            CostType.MILL -> BoundedNumberField("枚数／体数", count) { count = it }
        }
    }
}

// ===========================================================================
// 制限（発動回数）
// ===========================================================================

/**
 * 「1ターンにn度まで」の制限を作るダイアログ。
 * 数える単位は、このカード1枚・同名カード全体・カテゴリ単位から選ぶ。
 */
@Composable
fun LimitDialog(
    master: MasterData,
    initial: UsageLimit? = null,
    /** 効果番号より前に書く制限のとき、掛ける効果を選ばせるための効果数。 */
    clauseCount: Int = 0,
    onDismiss: () -> Unit,
    onConfirm: (UsageLimit) -> Unit
) {
    var scope by remember { mutableStateOf(initial?.scope ?: LimitScope.THIS_CARD) }
    var times by remember { mutableIntStateOf(initial?.times ?: 1) }
    var categoryId by remember { mutableStateOf(initial?.categoryId) }
    var clauseIndices by remember { mutableStateOf(initial?.clauseIndices ?: emptyList()) }
    var applies by remember { mutableStateOf(initial?.applies ?: LimitApplies.TOGETHER) }

    fun build() = UsageLimit(
        scope = scope,
        times = writeTyped(times, initial?.times) { it.coerceAtLeast(1) },
        // カテゴリは「カテゴリ」で数えるときだけ使う。この場で数える単位を変えたときだけ消し、
        // 開いたときから付いていたもの（読み込んだデータなど）は残す。
        categoryId = keepHidden(
            categoryId, scope, initial?.scope,
            meaningless = scope != LimitScope.CATEGORY, cleared = null
        ),
        // 効果ごとの制限では、掛ける効果と数え方の欄を出さない（エンジンも見ない）。出さない欄は触れないので、
        // 開いた値のまま残す。以前は空・「まとめて数える」に戻していた。
        clauseIndices = clauseIndices,
        applies = applies
    )

    // 開いたときの組み立て。「決定」のときにこれと同じなら、開いた制限をそのまま返す。
    val opened = remember { build() }

    AppDialog(
        title = "【制限】発動回数",
        onDismiss = onDismiss,
        confirmLabel = "決定",
        onConfirm = { onConfirm(keepIfUntouched(initial, opened, build())) },
        dismissOnOutsideTap = false
    ) {
        SentenceBox(EffectTextRenderer.limitToText(build(), master, cardWide = clauseCount > 0) + "。")
        ChoiceField("数える単位", LimitScope.all, scope, { it.label }) { scope = it }
        BoundedNumberField("1ターンに発動できる回数", times) { times = it }

        if (clauseCount > 0) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FieldCaption("掛ける効果（選ばなければ全ての効果）")
                FlowRowSimple {
                    (0 until clauseCount).forEach { index ->
                        ChoiceChip(EffectNumbers.circled(index), selected = index in clauseIndices, multi = true) {
                            clauseIndices =
                                if (index in clauseIndices) clauseIndices - index
                                else clauseIndices + index
                        }
                    }
                }
            }
            ChoiceField("数え方", LimitApplies.all, applies, { it.label }) { applies = it }
            HelpLine(
                "「効果ごとに別々に数える」を選ぶと、①②それぞれが1ターンに1度ずつ発動できるようになります。" +
                    "「まとめて数える」なら、選んだ効果のうちどれか1つしか発動できません。"
            )
        }

        if (scope == LimitScope.CATEGORY) {
            ChoiceField(
                label = "対象のカテゴリ",
                items = master.categories,
                selected = master.categories.firstOrNull { it.id == categoryId },
                itemLabel = { it.name },
                placeholder = "このカードのカテゴリ"
            ) { categoryId = it.id }
            if (categoryId != null) {
                TextAction("このカードのカテゴリを使う") { categoryId = null }
            } else {
                HelpLine("選ばなければ、このカードに付いているカテゴリで数えます。")
            }
        }
    }
}

// ===========================================================================
// 【制限】召喚の縛り
// ===========================================================================

/**
 * 「このカードを発動するターン、〜を特殊召喚できない」という【制限】のダイアログ。
 *
 * 効果ではなく発動そのものに付く制限なので、効果を無効にされても掛かったままになる。
 */
@Composable
fun PlayLockDialog(
    master: MasterData,
    initial: PlayLock? = null,
    onDismiss: () -> Unit,
    onConfirm: (PlayLock) -> Unit
) {
    var who by remember { mutableStateOf(initial?.who ?: PlayerRef.SELF) }
    var kind by remember { mutableStateOf(initial?.kind ?: RestrictionKind.SPECIAL_SUMMON) }
    var filters by remember { mutableStateOf(initial?.filters ?: emptyList()) }
    var except by remember { mutableStateOf(initial?.except ?: true) }

    fun build() = PlayLock(who, kind, filters, except)

    // 開いたときの組み立て。「決定」のときにこれと同じなら、開いた縛りをそのまま返す。
    val opened = remember { build() }

    AppDialog(
        title = "【制限】発動するターンの縛り",
        onDismiss = onDismiss,
        confirmLabel = "決定",
        onConfirm = { onConfirm(keepIfUntouched(initial, opened, build())) },
        dismissOnOutsideTap = false
    ) {
        SentenceBox(EffectTextRenderer.playLockToText(build(), master) + "。")
        HelpLine(
            "発動そのものに付く縛りなので、効果を無効にされても掛かったままになります。" +
                "縛りはこのターンの間だけ続きます。"
        )
        ChoiceField("制限を受ける側", PlayerRef.all, who, { it.label }) { who = it }
        ChoiceField("できなくすること", RestrictionKind.all, kind, { it.label }) { kind = it }
        LabeledCheckbox(EXCEPT_LABEL, except) { except = it }
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            FieldCaption("対象のカードの絞り込み（空なら${kind.defaultNoun}全体）")
            FilterChips(filters, master) { filters = it }
        }
    }
}

/**
 * カウンターの種類を作る・直す画面を開く口。カード編集画面が配る（効果の編集ダイアログの奥まで引数で渡さずに済むように）。
 * 配られていなければ（部品だけを単独で使うとき）、種類の追加の入口は出さない。
 */
internal val LocalManageCounters = staticCompositionLocalOf<(() -> Unit)?> { null }

/** [CounterPicker] の選択肢。[id] が null なら、種類を決めない、ただの「カウンター」。 */
private data class CounterChoice(val id: String?, val name: String)

/** 種類を決めないカウンターの、選択肢での言い方。エンジンと文では「カウンター」として数える・書く。 */
internal const val PLAIN_COUNTER_LABEL = "種類なし（カウンター）"

/**
 * カウンターの種類を選ぶ。
 *
 * 「種類なし（カウンター）」も選択肢に入れる（種類を作る前に書いた効果はこれになっている。以前は、いちど種類を
 * 選ぶと「種類なし」へ戻せず、種類なしの項目を開くと欄が空に見えた）。消された種類を指している項目は、
 * どれも選ばれていない形で出る（何も触らなければ、そのまま残る）。
 * カード編集画面の中では、ここから種類の追加・名前の変更の画面を開ける。
 */
@Composable
fun CounterPicker(
    master: MasterData,
    selected: String?,
    onSelect: (String?) -> Unit
) {
    val choices = remember(master.counters) {
        listOf(CounterChoice(null, PLAIN_COUNTER_LABEL)) + master.counters.map { CounterChoice(it.id, it.name) }
    }
    val manage = LocalManageCounters.current
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        ChoiceField(
            "カウンターの種類",
            choices,
            choices.firstOrNull { it.id == selected },
            { it.name },
            placeholder = "（消された種類）"
        ) { onSelect(it.id) }
        if (master.counters.isEmpty()) {
            HelpLine("種類を作ると、「魔力カウンター」のように名前の付いたカウンターを使い分けられます。")
        }
        if (manage != null) {
            TextAction("カウンターの種類を追加・編集", icon = Icons.Rounded.Tune, onClick = manage)
        }
    }
}
