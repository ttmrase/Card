package com.cardforge.game

import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlin.math.max
import kotlin.math.min

// ===========================================================================
// CPU が効果の文（データ）から読む「その効果は誰の得か」（レビュー b6 の CPU-1・CPU-2・CPU-8・CPU-10）
//
// 問い合わせに答えるとき（効果の対象・応答・「〜できる」・「1つを選ぶ」）は、エンジンが効果を処理している途中なので、
// 「もしも」の盤面（CpuSandbox.kt）で続きを試すことができない。そこで効果のデータを読んで、ざっくり値を付ける。
// 値はライフ1ポイントを1とした「CPU にとっての得」。正なら CPU の得、負なら損。
//
// 読むのは CPU の席が知ってよいものだけ：自分のカードの文、発動中（公開中）のカードの文、ライフ・枚数、
// 見えているカードの攻守。相手の手札や伏せカードの中身は読まない（枚数だけは見えている）。知ってよいかは
// CpuKnowledge.kt の CpuSight.knows で尋ねる（既定の K0 では mayKnow そのもの）。
// ===========================================================================

internal object CpuEffectSense {

    /** 選ぶカードに対して、その処理が何をするか。 */
    enum class Aim {
        /** 選ばれたカード（の持ち主・出す先）の得になる：特殊召喚・サーチ・攻撃力アップ・耐性など。 */
        HELP,

        /** 選ばれたカードの持ち主の損になる：破壊・除外・バウンス・攻撃力ダウン・攻撃封じなど。 */
        HARM,

        /** どちらとも言えない。 */
        NEUTRAL
    }

    /** 勝ち負けが決まることの値。 */
    const val DECISIVE = 100_000.0

    // CPU がまだ問い合わせの文で読むもの（手順が添えられない、または手順だけでは決まらない問い合わせ）。エンジンの文と
    // 食い違わないことは CpuPromptSentenceTest が確かめる。

    /** 特殊召喚するモンスターを選ぶ問い合わせの書き出し（儀式召喚の出すモンスターも）。 */
    const val PROMPT_SPECIAL_SUMMON = "特殊召喚する"

    /** 儀式召喚の素材を選ぶ問い合わせの書き出し。 */
    const val PROMPT_MATERIAL = "素材にする"

    /** 手札を捨てる効果で、捨てる手札を選ぶ問い合わせの書き出し。 */
    const val PROMPT_DISCARD = "捨てる手札"

    /** 手札に加えるカードを選ぶ問い合わせの書き出し。 */
    const val PROMPT_TO_HAND = "手札に加える"

    /** 手札1枚の値。 */
    const val HAND_CARD = 350.0

    /** 見えない裏側のモンスターの値（[CpuStandIns.GUESSED_STAT] の攻守とみなす）。 */
    val GUESSED_MONSTER: Double = monsterWorth(CpuStandIns.GUESSED_STAT, CpuStandIns.GUESSED_STAT)

    /** 攻撃力・守備力から見たモンスターの値。 */
    fun monsterWorth(atk: Int, def: Int): Double = 300.0 + 0.5 * max(atk.toDouble(), 0.8 * def)

    /**
     * CPU（[me]）から見た、カード1枚の値。中身を知ってはいけないカード（[hidden]、または [GameState.mayKnow] が false）は、
     * どれも同じ値にする（並びは変わらない）。
     */
    fun cardWorth(card: CardInstance, state: GameState, me: Int, hidden: Boolean = false): Double {
        if (hidden || !CpuSight.knows(state, card, me)) {
            return CpuSight.unseenWorth(state, card, me)
                ?: if (state.locationOf(card)?.zone == ZoneType.MONSTER_ZONE) GUESSED_MONSTER else HAND_CARD
        }
        return if (card.card.kind == CardKind.MONSTER) monsterWorth(card.atkValue, card.defValue) else 500.0
    }

    // -----------------------------------------------------------------------
    // 問い合わせの文から、処理の種類を読む
    // -----------------------------------------------------------------------

    /**
     * カードを選ぶ問い合わせ [prompt] が何のためのものか。エンジンが処理している手順（[action]。PromptInfo.action）が
     * あれば、それで決める（[aimOfAction]）。無ければ（または手順だけでは決まらなければ）、問い合わせの文で見分ける：
     * エンジンの問い合わせの文は処理ごとに決まっている（GameEngine の applyAction）ので、その書き出しで処理を見分け、
     * 攻撃力の増減・表示形式の変更は、いま処理している効果（[source]。公開中のカード）の文で向きを決める。
     * CPU がまだ頼っている文は、CpuPromptSentenceTest が、エンジンの出す文と食い違わないことを確かめる。
     */
    fun aimOf(prompt: String, source: CardInstance?, candidate: CardInstance, state: GameState, action: Action? = null): Aim {
        val zone = state.locationOf(candidate)?.zone
        val onField = zone == ZoneType.MONSTER_ZONE || zone == ZoneType.SPELL_TRAP_ZONE
        action?.let { aimOfAction(it, zone, onField) }?.let { return it }
        val actions = source?.let { actionsOf(it.card.effect) }.orEmpty()
        return when {
            prompt.startsWith("破壊する") || prompt.startsWith("除外する") ||
                prompt.startsWith("デッキに戻す") || prompt.startsWith("攻撃を封じる") ||
                prompt.startsWith(PROMPT_DISCARD) || prompt.startsWith(PROMPT_MATERIAL) ||
                prompt.startsWith("リリースする") -> Aim.HARM

            // 自分のデッキから墓地へ送るのは、損とは限らない（墓地で使う効果のため）。それ以外（場・手札）は損。
            prompt.startsWith("墓地へ送る") -> if (zone == ZoneType.DECK) Aim.NEUTRAL else Aim.HARM

            // 場から手札へは戻す（損）、デッキ・墓地・除外ゾーンからは加える（得）。
            prompt.startsWith(PROMPT_TO_HAND) -> if (onField) Aim.HARM else Aim.HELP

            prompt.startsWith(PROMPT_SPECIAL_SUMMON) -> Aim.HELP
            prompt.startsWith("セットする") || prompt.startsWith("置く") || prompt.startsWith("発動する") ||
                prompt.startsWith("耐性を与える") || prompt.startsWith("カウンターを乗せる") -> Aim.HELP

            prompt.startsWith("効果の対象") -> {
                val signs = actions.filterIsInstance<ModifyStatAction>().map { signOf(it.amountSpec) }.distinct()
                when (signs.singleOrNull()) {
                    1 -> Aim.HELP
                    -1 -> Aim.HARM
                    else -> Aim.NEUTRAL
                }
            }

            prompt.startsWith("表示形式を変える") -> {
                val positions = actions.filterIsInstance<ChangePositionAction>().map { it.position }.distinct()
                if (positions.isNotEmpty() && positions.all { it != Position.ATTACK }) Aim.HARM else Aim.NEUTRAL
            }

            else -> Aim.NEUTRAL
        }
    }

    /**
     * 処理している手順 [action] で選ぶカードが、何をされるか（[aimOf]）。手順だけでは決まらないもの（儀式召喚は、出す
     * モンスターも素材も同じ手順で選ぶ。カウンターを取り除く、など）は null（問い合わせの文で読む）。
     */
    private fun aimOfAction(action: Action, zone: ZoneType?, onField: Boolean): Aim? = when (action) {
        is DestroyAction, is BanishAction, is ToDeckAction, is PreventAttackAction, is DiscardAction -> Aim.HARM
        // 自分のデッキから墓地へ送るのは、損とは限らない（墓地で使う効果のため）。それ以外（場・手札）は損。
        is ToGraveAction -> if (zone == ZoneType.DECK) Aim.NEUTRAL else Aim.HARM
        // 場から手札へは戻す（損）、デッキ・墓地・除外ゾーンからは加える（得）。
        is ToHandAction -> if (onField) Aim.HARM else Aim.HELP
        is SpecialSummonAction, is SetSpellTrapAction, is PlaceSpellTrapAction, is ActivateCardAction,
        is GrantProtectionAction, is AddCounterAction -> Aim.HELP
        // この手順の増減の向き（同じカードに向きの違う増減がいくつあっても、いま処理している1つで決まる）。
        is ModifyStatAction -> when (signOf(action.amountSpec)) {
            1 -> Aim.HELP
            -1 -> Aim.HARM
            else -> Aim.NEUTRAL
        }
        is ChangePositionAction -> if (action.position != Position.ATTACK) Aim.HARM else Aim.NEUTRAL
        else -> null
    }

    /** 特殊召喚の出す先が相手のフィールドか（[source] の特殊召喚がどれも相手側に出すなら true）。 */
    fun summonsToOpponent(source: CardInstance?): Boolean {
        val summons = source?.let { actionsOf(it.card.effect) }.orEmpty().filterIsInstance<SpecialSummonAction>()
        return summons.isNotEmpty() && summons.all { it.controller == PlayerRef.OPPONENT }
    }

    private fun signOf(spec: ValueSpec): Int = when (spec) {
        is FixedValue -> spec.value.compareTo(0)
        is CountValue -> spec.multiplier.compareTo(0).takeIf { spec.base == 0 || spec.base.compareTo(0) == it } ?: 0
        is AffectedCountValue -> spec.multiplier.compareTo(0).takeIf { spec.base == 0 || spec.base.compareTo(0) == it } ?: 0
        is CounterValue -> spec.multiplier.compareTo(0).takeIf { spec.base == 0 || spec.base.compareTo(0) == it } ?: 0
        is LevelValue -> spec.multiplier.compareTo(0).takeIf { spec.base == 0 || spec.base.compareTo(0) == it } ?: 0
    }

    /** 効果のすべての処理（場合分けの中も）。 */
    fun actionsOf(effect: EffectText?): List<Action> =
        effect?.clauses.orEmpty().flatMap { clause -> clause.actions + clause.branches.flatMap { it.actions } }

    /** 「無効にする」を持つカードか（自分のカードか、公開中のカードの文を読む）。 */
    fun negates(card: CardInstance): Boolean = actionsOf(card.card.effect).any { it === NegateAction }

    // -----------------------------------------------------------------------
    // 処理の値
    // -----------------------------------------------------------------------

    /**
     * [actor] が処理する [actions] の、CPU（[me]）にとっての値。
     * 盤面は見えている分だけ読む（相手の手札・デッキ・伏せカードは枚数だけ）。
     */
    fun value(actions: List<Action>, actor: Int, me: Int, state: GameState): Double =
        actions.sumOf { actionValue(it, actor, me, state) }

    /** [costs] を払うことの、CPU にとっての値（[actor] が払う。ふつうは負）。 */
    fun costValue(costs: List<Cost>, actor: Int, me: Int, state: GameState): Double {
        val sign = if (actor == me) 1.0 else -1.0
        return costs.sumOf { cost ->
            sign * when (cost) {
                is PayLifeCost -> -lifeWorth(state.players[actor].life, amountOf(cost.amountSpec, state, actor, me))
                is DiscardCost -> -HAND_CARD * cost.count
                is TributeCost -> -GUESSED_MONSTER * cost.count
                is BanishFromGraveCost -> -50.0 * cost.count
                is MillCost -> -30.0 * cost.count
                is DiscardSelfCost -> 0.0
                is RevealCost -> -50.0
                is CounterCost -> -100.0
                is MoveCost -> -200.0
            }
        }
    }

    /** 1つの効果（番号 [index]）を発動することの値：処理（場合分けは最も良いもの）とコスト。 */
    fun clauseValue(effect: EffectText, index: Int, actor: Int, me: Int, state: GameState): Double {
        val clause = effect.clauses.getOrNull(index) ?: return 0.0
        val branches = clause.branches.map { value(it.actions, actor, me, state) }
        val sign = if (actor == me) 1.0 else -1.0
        // 場合分けは、発動した人が自分の得になるものを選ぶ（相手が発動したなら、CPU の損が最も大きいもの）。
        val branchPart = if (branches.isEmpty()) 0.0 else branches.maxOf { it * sign } * sign
        return value(clause.actions, actor, me, state) + branchPart + costValue(effect.costsFor(index), actor, me, state)
    }

    /** ライフを [amount] 失うことの重さ。残りが少ないほど重い（[CpuJudge.lifeValue] と同じ考え）。 */
    private fun lifeWorth(life: Int, amount: Int): Double =
        CpuJudge.lifeValue(life) - CpuJudge.lifeValue(life - amount)

    private fun playersOf(ref: PlayerRef, actor: Int): List<Int> = when (ref) {
        PlayerRef.SELF -> listOf(actor)
        PlayerRef.OPPONENT -> listOf(1 - actor)
        PlayerRef.BOTH -> listOf(actor, 1 - actor)
    }

    /** 数の指定の、だいたいの値。盤面で決まるものは、見えている枚数から見積もる。 */
    private fun amountOf(spec: ValueSpec, state: GameState, actor: Int, me: Int): Int = when (spec) {
        is FixedValue -> spec.value
        is CountValue -> spec.base + spec.multiplier * cardsIn(spec.scope, actor, state).count { kindMatches(spec.scope, it, state, me) }
        is AffectedCountValue -> spec.base + spec.multiplier
        is CounterValue -> spec.base + spec.multiplier
        is LevelValue -> spec.base + spec.multiplier * 4
    }

    /**
     * 種類の絞り込みだけを読む（ほかの絞り込みは見ない）。[viewer] が中身を知ってはいけないカードは、種類も読まずに
     * 当てはまるものとする（相手の手札の種類で値が変われば、見えないものを読んだことになる）。
     */
    private fun kindMatches(scope: CardScope, card: CardInstance, state: GameState, viewer: Int): Boolean {
        val kinds = scope.filters.filterIsInstance<KindFilter>().map { it.kind }
        return kinds.isEmpty() || !CpuSight.knows(state, card, viewer) || card.card.kind in kinds
    }

    /** [scope] が指す領域にあるカード（絞り込みは見ない）。 */
    private fun cardsIn(scope: CardScope, actor: Int, state: GameState): List<CardInstance> =
        playersOf(scope.who, actor).flatMap { p -> zoneCards(state.players[p], scope.zoneList) }

    private fun zoneCards(player: PlayerState, zones: List<ZoneType>): List<CardInstance> = zones.flatMap { zone ->
        when (zone) {
            ZoneType.MONSTER_ZONE -> player.monsters
            ZoneType.SPELL_TRAP_ZONE -> player.spellsAndTraps
            ZoneType.FIELD -> player.monsters + player.spellsAndTraps
            ZoneType.HAND -> player.hand
            ZoneType.DECK -> player.deck
            ZoneType.GRAVEYARD -> player.graveyard
            ZoneType.BANISHED -> player.banished
        }
    }

    /** カードを失うことの値（持ち主から見た損の大きさ）。場所ごとのだいたいの値。 */
    private fun lossOf(card: CardInstance, state: GameState, me: Int): Double {
        return when (state.locationOf(card)?.zone) {
            ZoneType.MONSTER_ZONE -> cardWorth(card, state, me)
            ZoneType.SPELL_TRAP_ZONE -> 250.0
            ZoneType.HAND -> HAND_CARD
            ZoneType.GRAVEYARD, ZoneType.BANISHED -> 50.0
            ZoneType.DECK -> 30.0
            else -> 100.0
        }
    }

    /** [scope] で選ぶ・全部を取るときに、プレイヤー [p] が失うもののだいたいの値。 */
    private fun removalLoss(scope: CardScope, p: Int, actor: Int, state: GameState, me: Int): Double {
        if (scope.selfOnly || scope.triggerCard != null) return 0.0
        val pool = zoneCards(state.players[p], scope.zoneList).filter { kindMatches(scope, it, state, me) }
        if (pool.isEmpty()) return 0.0
        val losses = pool.map { lossOf(it, state, me) }.sortedDescending()
        return when (scope.selection) {
            SelectionMode.ALL -> losses.sum()
            // 選ぶなら、選ぶ人は自分の得になるカードを選ぶ（相手のカードなら値の大きいもの、自分のカードなら小さいもの）。
            SelectionMode.CHOOSE -> {
                val n = min(scope.count.coerceAtLeast(1), losses.size)
                if (p == actor) losses.takeLast(n).sum() else losses.take(n).sum()
            }
            SelectionMode.RANDOM -> losses.average() * min(scope.count.coerceAtLeast(1), losses.size)
        }
    }

    private fun actionValue(action: Action, actor: Int, me: Int, state: GameState): Double {
        fun sideSign(p: Int) = if (p == me) 1.0 else -1.0
        return when (action) {
            is DamageAction -> playersOf(action.who, actor).sumOf { p ->
                val amount = amountOf(action.amountSpec, state, actor, me).coerceAtLeast(0)
                val life = state.players[p].life
                -sideSign(p) * (if (amount >= life) DECISIVE else lifeWorth(life, amount))
            }

            is RecoverAction -> playersOf(action.who, actor).sumOf { p ->
                sideSign(p) * 0.3 * amountOf(action.amountSpec, state, actor, me).coerceAtLeast(0)
            }

            is DrawAction -> playersOf(action.who, actor).sumOf { p ->
                val n = amountOf(action.countSpec, state, actor, me).coerceAtLeast(0)
                // デッキより多く引くと負ける。
                if (n > state.players[p].deck.size) -sideSign(p) * DECISIVE else sideSign(p) * HAND_CARD * n
            }

            is DiscardAction -> playersOf(action.who, actor).sumOf { p ->
                -sideSign(p) * HAND_CARD * min(amountOf(action.countSpec, state, actor, me), state.players[p].hand.size)
            }

            is MillAction -> playersOf(action.who, actor).sumOf { p ->
                val n = amountOf(action.countSpec, state, actor, me).coerceAtLeast(0)
                -sideSign(p) * 30.0 * min(n, state.players[p].deck.size)
            }

            is DestroyAction -> removal(action.scope, actor, me, state, 1.0)
            is BanishAction -> removal(action.scope, actor, me, state, 1.0)
            is ToDeckAction -> removal(action.scope, actor, me, state, 1.0)
            is ToGraveAction ->
                if (action.scope.zoneList.all { it == ZoneType.DECK }) 0.0 else removal(action.scope, actor, me, state, 1.0)

            is ToHandAction -> {
                val zones = action.scope.zoneList
                val fromField = zones.any { it == ZoneType.MONSTER_ZONE || it == ZoneType.SPELL_TRAP_ZONE || it == ZoneType.FIELD }
                if (fromField) {
                    removal(action.scope, actor, me, state, 0.7)
                } else {
                    // 加えるのは持ち主の手札。
                    playersOf(action.scope.who, actor).sumOf { p ->
                        val there = zoneCards(state.players[p], zones).count { kindMatches(action.scope, it, state, me) }
                        sideSign(p) * HAND_CARD * min(action.scope.count.coerceAtLeast(1), there)
                    }
                }
            }

            is SpecialSummonAction -> {
                val destination = playersOf(action.controller, actor).first()
                val pool = cardsIn(action.scope, actor, state)
                    .filter { it.card.kind == CardKind.MONSTER && CpuSight.knows(state, it, me) }
                val best = pool.maxOfOrNull { monsterWorth(it.card.atk, it.card.def) }
                    ?: if (cardsIn(action.scope, actor, state).isNotEmpty()) GUESSED_MONSTER else 0.0
                sideSign(destination) * best * min(action.scope.count.coerceAtLeast(1), max(pool.size, 1))
            }

            is MaterialSummonAction -> sideSign(actor) * 500.0

            is CreateTokenAction -> playersOf(action.controller, actor).sumOf { p ->
                sideSign(p) * 400.0 * amountOf(action.countSpec, state, actor, me).coerceIn(0, 5)
            }

            is ModifyStatAction -> playersOf(action.scope.who, actor).sumOf { p ->
                val delta = amountOf(action.amountSpec, state, actor, me)
                val monsters = state.players[p].monsters.size
                val n = when {
                    action.scope.selfOnly -> 1
                    action.scope.selection == SelectionMode.ALL -> monsters
                    else -> min(action.scope.count.coerceAtLeast(1), monsters)
                }
                val weight = if (action.stat == StatKind.ATK) 0.5 else 0.25
                // 選ぶなら、選ぶ人は自分に得なほうを選ぶ（両方を選べる効果で、相手を強くはしない）。
                val raw = sideSign(p) * weight * delta * n
                if (action.scope.who == PlayerRef.BOTH && action.scope.selection == SelectionMode.CHOOSE) {
                    if ((raw > 0) == (p == actor)) raw else 0.0
                } else raw
            }

            is GrantProtectionAction -> playersOf(action.scope.who, actor).sumOf { p -> sideSign(p) * 150.0 }
            is PreventAttackAction -> playersOf(action.scope.who, actor).sumOf { p ->
                if (state.players[p].monsters.isEmpty()) 0.0 else -sideSign(p) * 300.0
            }

            is RestrictAction -> playersOf(action.who, actor).sumOf { p -> -sideSign(p) * 200.0 }
            is PermitAction -> playersOf(action.who, actor).sumOf { p -> sideSign(p) * 150.0 }
            is ExtraSummonAction -> playersOf(action.who, actor).sumOf { p -> sideSign(p) * 300.0 * action.count }

            // 自分のメインフェイズ1を飛ばす・ターンを終えると、召喚も攻撃もできなくなる。相手のターンなら相手の損。
            is AdvancePhaseAction -> {
                val turnSign = sideSign(state.turnPlayerIndex)
                if (state.phase == Phase.MAIN1 || state.phase == Phase.DRAW) -turnSign * 1000.0 else -turnSign * 200.0
            }

            is RevealAction -> playersOf(action.scope.who, actor).sumOf { p ->
                if (action.scope.zoneList.any { it == ZoneType.HAND }) -sideSign(p) * 40.0 * state.players[p].hand.size
                else 0.0
            }

            is SetSpellTrapAction, is PlaceSpellTrapAction -> sideSign(actor) * 200.0
            is ActivateCardAction -> sideSign(actor) * 200.0

            NegateAction, is AddCounterAction, is RemoveCounterAction, is ChangePositionAction,
            is GrantEffectAction, is ReplaceDestinationAction, is RestrictSummonAction -> 0.0
        }
    }

    /** 場などのカードを失わせる処理の値。[scale] はその処理の重さ（手札へ戻すのは破壊より軽い）。 */
    private fun removal(scope: CardScope, actor: Int, me: Int, state: GameState, scale: Double): Double =
        playersOf(scope.who, actor).sumOf { p ->
            val sign = if (p == me) -1.0 else 1.0
            sign * scale * removalLoss(scope, p, actor, state, me)
        }

    // -----------------------------------------------------------------------
    // 問い合わせごとの読み
    // -----------------------------------------------------------------------

    /**
     * 「〜できる」の処理（[PromptPurpose.OPTIONAL_STEP]）の値。問い合わせの文（[prompt]：「…か？（任意）」）と同じ文になる
     * 処理のまとまりを、いま処理している効果（[source]）から探す。見つからなければ null。
     */
    fun optionalStepValue(prompt: String, source: CardInstance?, me: Int, state: GameState, first: Action? = null): Double? {
        val effect = source?.card?.effect ?: return null
        val what = prompt.removeSuffix("か？（任意）")
        fun scan(actions: List<Action>, optional: List<Int>, linked: List<Int>): Double? {
            for (unit in stepUnits(actions.size, optional, linked)) {
                if (!unit.optional) continue
                val picked = unit.indices.map { actions[it] }
                // エンジンが添えた最初の手順（PromptInfo.action）と同じ物なら、そのまとまり。無ければ文で見分ける。
                val same = if (first != null) picked.firstOrNull() === first
                else EffectTextRenderer.joinLinked(picked.map { EffectTextRenderer.actionToText(it, state.master) }) == what
                if (same) return value(picked, me, me, state)
            }
            return null
        }
        for (clause in effect.clauses) {
            scan(clause.actions, clause.optionalSteps, clause.linkedSteps)?.let { return it }
            for (branch in clause.branches) scan(branch.actions, branch.optionalSteps, branch.linkedSteps)?.let { return it }
        }
        return null
    }

    /**
     * 「適用する効果を選択」（[PromptPurpose.CHOOSE_BRANCH]）の選択肢ごとの値。選択肢の文（[texts]）と同じ文になる
     * 場合分けを [source] の効果から探す。見つからない選択肢は null。
     */
    fun branchValues(
        texts: List<String>,
        source: CardInstance?,
        me: Int,
        state: GameState,
        indices: List<Int> = emptyList()
    ): List<Double?> {
        // エンジンが選択肢ごとの場合分けの番号（PromptInfo.branchIndices）を添えていて、そのカードに「1つを選ぶ」場合分けを
        // 持つ効果が1つだけなら、番号で読む。そうでなければ（番号が無い・どの効果か決まらない）、選択肢の文で見分ける。
        val choosing = source?.card?.effect?.clauses.orEmpty()
            .filter { it.branchMode == BranchMode.CHOOSE && indices.isNotEmpty() && indices.all { i -> i in it.branches.indices } }
        choosing.singleOrNull()?.let { clause ->
            if (indices.size == texts.size) return indices.map { value(clause.branches[it].actions, me, me, state) }
        }
        val branches = source?.card?.effect?.clauses.orEmpty().flatMap { it.branches }
        return texts.map { text ->
            val branch = branches.firstOrNull { b ->
                EffectTextRenderer.grantedClauseToText(
                    EffectClause(conditions = b.conditions, actions = b.actions, optionalSteps = b.optionalSteps, linkedSteps = b.linkedSteps),
                    state.master
                ) == text
            }
            branch?.let { value(it.actions, me, me, state) }
        }
    }

    /**
     * 「発動する内容を選択」（[PromptPurpose.CHOOSE_EFFECT]）の選択肢 [label] が指す効果の番号。
     * 「① の効果」なら 0、「このカードを発動する」なら -1（発動時の効果）。読めなければ null。
     */
    fun clauseOfLabel(label: String): Int? {
        if (label == "このカードを発動する") return -1
        for (i in 0 until 20) if (label == "${EffectNumbers.circled(i)} の効果") return i
        return null
    }

    /** [effect] の、選択肢 [label] の値。カードの発動なら、発動時の効果をまとめた値。 */
    fun choiceValue(effect: EffectText, label: String, actor: Int, me: Int, state: GameState): Double? {
        val index = clauseOfLabel(label) ?: return null
        if (index >= 0) return clauseValue(effect, index, actor, me, state)
        return effect.onActivationClauses().sumOf { clauseValue(effect, it, actor, me, state) } +
            costValue(effect.costs, actor, me, state)
    }

    /** 「「X」の①を発動しますか？」から効果の番号を読む。 */
    fun clauseOfTriggerPrompt(prompt: String): Int? {
        for (i in 0 until 20) if (prompt.contains("の${EffectNumbers.circled(i)}を発動")) return i
        return null
    }
}
