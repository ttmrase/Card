package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.model.*

/**
 * 自己対戦（[SelfPlayTest]）用：やめる経路・応答・強制効果・レベルで決まるコストなどを踏むためのカードを、
 * スターターのカードに足したライブラリ。どれも、カード編集画面で作れる形のデータだけを使う。
 * もとはエンジンの流れのレビュー（r4）で作られたもの。
 */
object StressLibrary {

    private fun spell(name: String, effect: EffectText, unique: UniqueScope? = null) =
        CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect, uniqueOnField = unique)

    private fun trap(name: String, effect: EffectText) =
        CardDef(id = newId(), name = name, kind = CardKind.TRAP, effect = effect)

    private fun monster(
        name: String, level: Int, atk: Int, def: Int, effect: EffectText? = null,
        unique: UniqueScope? = null
    ) = CardDef(
        id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def,
        effect = effect, uniqueOnField = unique
    )

    private fun one(vararg actions: Action, costs: List<Cost> = emptyList(), limit: Boolean = false) =
        EffectText(
            clauses = listOf(
                EffectClause(
                    costs = costs, actions = actions.toList(),
                    limits = if (limit) listOf(UsageLimit()) else emptyList()
                )
            )
        )

    private val ownGrave = CardScope(who = PlayerRef.SELF, zone = ZoneType.GRAVEYARD, filters = listOf(KindFilter(CardKind.MONSTER)))
    private val oppMonster = CardScope(who = PlayerRef.OPPONENT, zone = ZoneType.MONSTER_ZONE)
    private val ownMonster = CardScope(who = PlayerRef.SELF, zone = ZoneType.MONSTER_ZONE)

    fun build(): Pair<Library, Deck> {
        val base = DefaultData.seed()

        val token = CardDef(
            id = newId(), name = "石ころトークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 500,
            isToken = true
        )

        val extra = listOf(
            // 2つ選ぶコスト（2つ目ではやめられない）。
            spell("二段の代価", one(DrawAction(PlayerRef.SELF, 2), costs = listOf(DiscardCost(1), BanishFromGraveCost(1)))),
            // リリースのコスト。
            spell("生贄の術", one(DestroyAction(oppMonster), costs = listOf(TributeCost(1)))),
            // ライフを払ってから手札を捨てる（最初に払うので、やめられない）。
            spell("血の契約", one(DrawAction(PlayerRef.SELF, 2), costs = listOf(PayLifeCost(500), DiscardCost(1)))),
            // 見せてから捨てる。
            spell(
                "見せ札",
                one(
                    DrawAction(PlayerRef.SELF, 1),
                    costs = listOf(
                        RevealCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, selection = SelectionMode.ALL)),
                        DiscardCost(1)
                    )
                )
            ),
            // 出すモンスターのレベルで決まるコスト（先に出すモンスターを選ぶ）。
            spell(
                "位階の召喚術",
                one(
                    SpecialSummonAction(ownGrave, positionChoices = listOf(Position.ATTACK, Position.DEFENSE, Position.FACE_DOWN_DEFENSE)),
                    costs = listOf(
                        DiscardCost(1),
                        PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 100))
                    )
                )
            ),
            spell(
                "位階の生贄",
                EffectText(
                    costs = listOf(TributeCost(1), PayLifeCost(0, amountValue = LevelValue(LevelSource.SUMMON_TARGET, multiplier = 50))),
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.ON_ACTIVATION,
                            actions = listOf(SpecialSummonAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND, filters = listOf(KindFilter(CardKind.MONSTER)))))
                        )
                    )
                )
            ),
            // コスト付きで無効にする罠。
            trap("代価の打ち消し", one(NegateAction, costs = listOf(DiscardCost(1)))),
            trap("血の打ち消し", one(NegateAction, costs = listOf(PayLifeCost(1000)))),
            // 効果が2つある罠（無効にする効果と、しない効果）。
            trap(
                "二択の罠",
                EffectText(
                    clauses = listOf(
                        EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(NegateAction)),
                        EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                    )
                )
            ),
            // 応答でカードを手札に戻す罠（発動中のカードが動く場面を作る）。
            trap(
                "押し戻しの風",
                one(ToHandAction(CardScope(who = PlayerRef.OPPONENT, zones = listOf(ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE))))
            ),
            // 手札から捨てて無効にするモンスター。
            monster(
                "打ち消しの小鬼", 2, 500, 500,
                EffectText(
                    locations = listOf(ActivationLocation.HAND),
                    clauses = listOf(EffectClause(quick = true, costs = listOf(DiscardSelfCost()), actions = listOf(NegateAction), limits = listOf(UsageLimit(LimitScope.SAME_NAME))))
                )
            ),
            // 召喚時に、コストを払ってドローできる。
            monster(
                "代価の斥候", 3, 1300, 900,
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(GameEventType.SUMMONED, who = PlayerRef.SELF, selfOnly = true)),
                            costs = listOf(DiscardCost(1)),
                            actions = listOf(DrawAction(PlayerRef.SELF, 2)),
                            limits = listOf(UsageLimit(LimitScope.SAME_NAME))
                        )
                    )
                )
            ),
            // 強制の誘発にコストが付いている。
            monster(
                "道連れの兵", 4, 1500, 1000,
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.MANDATORY,
                            conditions = listOf(EventCondition(GameEventType.DESTROYED, who = PlayerRef.SELF, selfOnly = true)),
                            costs = listOf(BanishFromGraveCost(1)),
                            actions = listOf(DamageAction(PlayerRef.OPPONENT, 400))
                        )
                    )
                )
            ),
            // 効果が2つあり、どちらか1つだけ。
            monster(
                "二面の術士", 4, 1400, 1400,
                EffectText(
                    limits = listOf(UsageLimit(applies = LimitApplies.ONLY_ONE_KIND)),
                    clauses = listOf(
                        EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(ModifyStatAction(ownMonster, StatKind.ATK, 500))),
                        EffectClause(costs = listOf(PayLifeCost(300)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                    )
                )
            ),
            // 効果ごとに1ターンに1度。片方は墓地から。
            monster(
                "巡る亡霊", 4, 1000, 1000,
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            costs = listOf(MoveCost(CardScope(who = PlayerRef.SELF, zone = ZoneType.HAND), MoveDestination.DECK_BOTTOM)),
                            actions = listOf(DrawAction(PlayerRef.SELF, 1)),
                            limits = listOf(UsageLimit())
                        ),
                        EffectClause(
                            locations = listOf(ActivationLocation.GRAVEYARD),
                            costs = listOf(BanishFromGraveCost(1)),
                            actions = listOf(SpecialSummonAction(CardScope(selfOnly = true))),
                            limits = listOf(UsageLimit(LimitScope.SAME_NAME))
                        )
                    )
                )
            ),
            // フィールドに1枚だけの永続魔法。カードの発動にコスト。
            spell(
                "唯一の旗",
                EffectText(
                    costs = listOf(DiscardCost(1)),
                    afterActivation = AfterActivation.STAY_ON_FIELD,
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.CONTINUOUS,
                            actions = listOf(ModifyStatAction(ownMonster.copy(selection = SelectionMode.ALL), StatKind.ATK, 300))
                        )
                    )
                ),
                unique = UniqueScope.OWN_FIELD
            ),
            monster("唯一の王", 4, 1900, 1000, unique = UniqueScope.WHOLE_FIELD),
            // 通常召喚をもう1回。
            spell("二度目の号令", one(ExtraSummonAction(PlayerRef.SELF, 1), limit = true)),
            // 1つ選んで適用。
            spell(
                "分かれ道",
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            costs = listOf(DiscardCost(1)),
                            branchMode = BranchMode.CHOOSE,
                            branches = listOf(
                                EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                                EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500))),
                                EffectBranch(
                                    conditions = listOf(CardExistsCondition(oppMonster)),
                                    actions = listOf(DestroyAction(oppMonster))
                                )
                            )
                        )
                    )
                )
            ),
            // エンドフェイズに、コストを払って発動できる。
            monster(
                "夜更けの番人", 4, 1600, 1600,
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(PhaseCondition(listOf(Phase.END), PlayerRef.BOTH)),
                            quick = true,
                            costs = listOf(DiscardCost(1)),
                            actions = listOf(RecoverAction(PlayerRef.SELF, 300)),
                            limits = listOf(UsageLimit())
                        )
                    )
                )
            ),
            // デッキの魔法を発動する。
            spell(
                "写しの書",
                one(ActivateCardAction(CardScope(who = PlayerRef.SELF, zone = ZoneType.DECK, filters = listOf(KindFilter(CardKind.SPELL)))), limit = true)
            ),
            // トークンとカウンター。
            spell("石ころ遊び", one(CreateTokenAction(tokenCardId = token.id, count = 2, positionChoices = listOf(Position.ATTACK, Position.DEFENSE)))),
            monster(
                "魔力の器", 4, 1200, 1800,
                EffectText(
                    clauses = listOf(
                        EffectClause(actions = listOf(AddCounterAction(CardScope(selfOnly = true), amount = 1)), limits = listOf(UsageLimit())),
                        EffectClause(costs = listOf(CounterCost(amount = 2)), actions = listOf(DestroyAction(oppMonster)))
                    )
                )
            ),
            // ターンを終える。
            spell("幕引き", one(DamageAction(PlayerRef.OPPONENT, 200), AdvancePhaseAction(PhaseAdvance.END_TURN))),
            // 発動時処理と、番号の効果の両方を持つ魔法。
            spell(
                "二重の術",
                EffectText(
                    afterActivation = AfterActivation.STAY_ON_FIELD,
                    clauses = listOf(
                        EffectClause(mode = ActivationMode.ON_ACTIVATION, costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                        EffectClause(costs = listOf(TributeCost(1)), actions = listOf(DamageAction(PlayerRef.OPPONENT, 600)), limits = listOf(UsageLimit()))
                    )
                )
            ),
            // 相手の召喚に、コストを払って反応する（任意の誘発）。
            trap(
                "落とし穴の代価",
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(GameEventType.SUMMONED, who = PlayerRef.OPPONENT)),
                            costs = listOf(DiscardCost(1)),
                            actions = listOf(DestroyAction(CardScope(triggerCard = TriggerCardRef.EVENT_CARD)))
                        )
                    )
                )
            ),
            // 攻撃宣言に反応する強制の罠。
            trap(
                "鏡の壁",
                EffectText(
                    clauses = listOf(
                        EffectClause(
                            mode = ActivationMode.MANDATORY,
                            conditions = listOf(EventCondition(GameEventType.ATTACK_DECLARED, who = PlayerRef.OPPONENT)),
                            actions = listOf(ModifyStatAction(CardScope(triggerCard = TriggerCardRef.EVENT_CARD), StatKind.ATK, -500))
                        )
                    )
                )
            ),
            monster("大きな壁", 5, 1000, 2500),
            monster("重い巨人", 8, 2800, 2000)
        )

        val cards = base.cards + extra + token
        // スターターのカードを1枚ずつ、足したカードを2枚ずつ。
        val deck = Deck(
            id = newId(), name = "検査用デッキ",
            cardIds = base.cards.map { it.id } + extra.flatMap { listOf(it.id, it.id) }
        )
        return base.copy(cards = cards, decks = base.decks + deck) to deck
    }
}
