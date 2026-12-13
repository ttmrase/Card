package com.cardforge.model

import com.cardforge.text.EffectTextRenderer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------------------
// カードの確認: 保存する前に、直したほうがよいところを一覧にする。
//
// 重さは2段階。
// - BLOCKING（保存できない）: そのままではカードやその一部が働かない、または入力が足りない。
//   例) カード名が空、効果の無い魔法・罠、処理の無い効果番号、トークンを選んでいない処理。
// - WARNING（保存はできる）: カードは働くが、たぶん思ったとおりではない。
//   例) 削除した属性を指すフィルタ、意味を持たない設定、いつでも満たす条件。
// どちらにするかは、エンジン（game/GameEngine.kt）が実際にどう扱うかで決めた（各チェックの説明を参照）。
//
// 文は画面にそのまま出せる日本語。どこを直せばよいかは [IssueTarget] で、
// 何をすればよいかは [CardIssue.message] で伝える。
// ---------------------------------------------------------------------------

/** 問題の重さ。 */
enum class IssueSeverity {
    /** このままでは保存できない。 */
    BLOCKING,

    /** 保存はできるが、確かめてほしい。 */
    WARNING
}

/** 効果の外にある、カードの欄。 */
enum class CardField(val label: String) {
    NAME("カード名"),
    KIND("カードの種類"),
    LEVEL("レベル"),
    ATTRIBUTE("属性"),
    RACE("種族"),
    ATK("攻撃力"),
    DEF("守備力"),
    CATEGORIES("カテゴリ"),
    TOKEN("トークン"),
    SUMMON_RULES("召喚のしかた"),
    EFFECT("効果"),
    TEXT_OVERRIDE("効果テキストの手直し")
}

/** 効果の中の欄。 */
enum class EffectPart(val label: String) {
    LOCATION("【場所】"),
    CONDITION("【条件】"),
    COST("【コスト】"),
    LIMIT("【制限】"),
    PLAY_LOCK("【制限】の縛り"),
    NO_RESPONSE("【制限】割り込めない側"),
    AFTER_ACTIVATION("【発動後】"),
    MODE("発動タイプ"),
    QUICK("誘発即時"),
    STEP("【効果】"),
    BRANCH("場合分け")
}

/** 問題のある場所。画面はこれを見て、その欄までスクロールして印を付ける。 */
sealed interface IssueTarget {
    /** 画面に出す、場所の短い呼び名。「効果②・【効果】の2つ目」など。 */
    val label: String

    /** 効果の外の欄。 */
    data class Field(val field: CardField) : IssueTarget {
        // getter の中の `field` は裏の値を指してしまうので、this を付ける。
        override val label: String get() = this.field.label
    }

    /** 効果番号より前の、全ての効果に共通する指定。[item] はその欄の一覧での位置（0 始まり）。 */
    data class Common(val part: EffectPart, val item: Int? = null) : IssueTarget {
        override val label: String
            get() = "共通の" + part.label + (item?.let { "の${it + 1}つ目" } ?: "")
    }

    /**
     * ①②…の効果。[clause] は効果番号（0 始まり）。
     * [part] が null なら効果そのもの。[branch] が非 null なら、その場合分け（0 始まり）の中。
     * [item] はその欄の一覧での位置（[EffectPart.STEP] なら処理の番号、[EffectPart.BRANCH] なら場合分けの番号）。
     */
    data class Clause(
        val clause: Int,
        val part: EffectPart? = null,
        val item: Int? = null,
        val branch: Int? = null
    ) : IssueTarget {
        override val label: String
            get() = buildString {
                append("効果").append(EffectTextRenderer.circledNumber(clause))
                if (branch != null && part != EffectPart.BRANCH) append("・場合分けの${branch + 1}つ目")
                if (part != null) {
                    append("・").append(part.label)
                    if (item != null) append("の${item + 1}つ目")
                }
            }
    }
}

/**
 * 問題の種類。文を読まずに見分けるための印（テストや画面が使う）。印の無い問題もある。
 *
 * [neverWorks] が true の種類は「エンジンが決して行わない」もの：その欄（または [CardIssue.effectNeverRuns] なら
 * その効果ごと）は、どんな盤面でも何も起こさない。false は「働くが、思ったとおりでないかもしれない」という添え書き。
 * どれも保存は止めない（前から保存してあるカードも、そのまま読み込めて保存できる）。
 */
enum class IssueCode(val neverWorks: Boolean) {
    /** 【コスト】の「カードを動かす」で、この効果を持つカード自身を指している。払えないので発動できない。 */
    SELF_MOVE_COST(true),

    /** 永続の効果に、発動したときにだけ行う処理（ドロー・破壊など）がある。永続では行われない。 */
    CONTINUOUS_ONE_SHOT(true),

    /** 永続の効果の場合分け。永続では使われない。 */
    CONTINUOUS_BRANCH(true),

    /** 効果の付与が、永続でない効果にある。何も与えない。 */
    GRANT_NOT_CONTINUOUS(true),

    /** 処理の差し替えが、永続でない効果にある。何も差し替えない。 */
    REPLACE_NOT_CONTINUOUS(true),

    /** 与える効果の中に、さらに効果の付与がある。その効果は誰にも与えられない。 */
    GRANT_INSIDE_GRANT(true),

    /** 「このカードが原因のときだけ」のドロー・回復（魔法・罠ではダメージも）。その出来事は起きない。 */
    SELF_PLAYER_EVENT(true),

    /** フィールド（モンスターゾーン）のカードにしか効かない処理が、そこを指していない。 */
    OFF_FIELD_TARGET(true),

    /** カードを発動する処理が、相手のカードを指している。自分のカードしか発動できない。 */
    ACTIVATE_OTHERS_CARD(true),

    /** フィールドにしか効かない処理が、ほかの場所も指している（そこのカードは選ばれない）。 */
    OFF_FIELD_PARTLY(false),

    /** カードを発動する処理が「お互い」を指している（相手のカードは選ばれない）。 */
    ACTIVATE_BOTH_SIDES(false),

    /** 相手の通常召喚の回数を増やす。毎ターンのはじめに戻るので、相手のターンに処理したときだけ使える。 */
    EXTRA_SUMMON_FOR_OPPONENT(false),

    /** 決まった数のトークンが、モンスターゾーンの数より多い。 */
    TOO_MANY_TOKENS(false),

    /** レベルを数える素材召喚が、相手の見えないカード（裏側・手札・デッキ）も指している。 */
    MATERIAL_HIDDEN_LEVELS(false),

    /** 「このカードが墓地へ送られた場合」の【場所】がフィールドだけ。フィールドから送られたときだけ発動する。 */
    SELF_SENT_FROM_FIELD_ONLY(false),

    /** 墓地・除外ゾーンのカードを破壊する処理。そこのカードは破壊できない（CardEngineRelied.kt）。 */
    DESTROY_UNREACHABLE(true),

    /** 魔法・罠ゾーンにセットする・置く処理が、モンスターだけを指している。モンスターは置けない。 */
    SET_MONSTER(true),

    /** 決まった枚数のドロー・デッキから送る・捨てるが、デッキの上限（60枚）より多い。最後まで処理できないので発動できない。 */
    COUNT_OVER_DECK(true),

    /**
     * 応答に使えないカードの「無効にする」。応答の間しか処理できないので、自分では発動できず、何も無効にしない。
     * 応答の処理の途中で「カードを発動する」に選ばれると発動されることはあるので、[CardIssue.effectNeverRuns] は付けない。
     */
    NEGATE_OUTSIDE_RESPONSE(true),

    /** 【強制】で【制限】の無い誘発効果が、自分の処理で起きる出来事にまた誘発する。続けて何度も発動する。 */
    SELF_FEEDING_TRIGGER(false),

    /** 「または」で出来事と状態をつないだ【条件】。出来事のときだけ発動し、状態だけでは発動しない。 */
    EVENT_OR_STATE(false),

    /** 種類の違う「〜した場合」が「かつ」で並んでいる。1つの出来事は両方に当てはまらないので、決して誘発しない（CardNeverHappens.kt）。 */
    EVENTS_NEVER_TOGETHER(true),

    /** 魔法・罠カードの「このカードが召喚・特殊召喚された／攻撃宣言した／攻撃対象になった場合」。決して起きない。 */
    SELF_EVENT_IMPOSSIBLE(true),

    /** 数が0より小さい・ゾーンの数より多い、を求める【条件】（カウンターの数・カードの枚数）。決して満たされない。 */
    CONDITION_NEVER_MET(true),

    /**
     * 「その出来事の対象になったカード」「その出来事の相手側のカード」（そのモンスターのレベルも）を、出来事で誘発しない効果
     * （「〜した場合」の無い効果・永続の効果）で使っている（CardEngineRules.kt の EventCardChecker）。自分から発動したとき・
     * 応答で発動したときは出来事が無いので、指すカードが無い。必ず対象を数える処理・払えなくなるコスト・満たされなくなる
     * 【条件】なら、その効果は自分では発動できない。
     * ただし、ほかのカードの誘発した効果が「カードを発動する」でこのカードを発動すると、その誘発の出来事のカードを指す
     * （エンジンがそう処理する）ので、「決して働かない」とは言い切れない。そのため [neverWorks] は false。
     */
    EVENT_CARD_OUTSIDE_TRIGGER(false),

    /**
     * 「カードを発動する」で、この効果を持つカード自身を指している。発動して処理している最中のカードは、もう一度は発動できない
     * （GameEngine resolvingCards）ので、この処理は決して何もしない。ほかのカードに効果を与えられると発動できる道が増えるので、
     * [CardIssue.effectNeverRuns] は付けない（ほかに発動できる効果が無いなら、文で「発動できません」と言う）。
     */
    ACTIVATE_SELF(true),

    /**
     * 【条件】の「〜が存在する」が、相手の手札・デッキのカードを中身（種類・属性・レベル・名前など）で数える
     * （CardEngineRules.kt の HiddenReadChecker）。発動できるかを決めるとき（決まり K）と、永続の効果が働いているかを
     * 決めるとき（決定 D2）、エンジンは相手の手札・デッキのカードの中身を、公開されているものしか読まない。
     * 【コスト】の「カードを動かす」「見せる」が相手の手札・デッキのカードを中身で選ぶときも、同じ読み方なのでこの印
     * （発動できるかを決めるとき、候補に公開されているものしか数えない。レビュー b7 の RF-3。対象は【コスト】の欄）。
     * 公開されれば満たせるので、[neverWorks] は false（何が起きるかは文で言う）。
     */
    HIDDEN_CONDITION(false),

    /**
     * 永続の効果の範囲（届くカード）か、攻撃力・守備力の増減の量を決める「カードの枚数」が、相手の手札・デッキのカードを
     * 中身で読む（決定 D2）。公開されていないカードには届かず、数えない。公開されれば届くので、[neverWorks] は false。
     */
    HIDDEN_IN_FORCE(false),

    /**
     * 永続の効果・「〜できない」「〜できる」が、「直前に扱ったカード」の名前・レベル・中身を読む（決定 D2 の (b)、レビュー b6
     * 第9回の F9-4）。働いている効果は、そのカードがどちらかのプレイヤーに見えていない間（手札・デッキ・裏側で、公開されて
     * いない）、それを読まない。見えていれば読むので、[neverWorks] は false。
     */
    HIDDEN_LAST_HANDLED(false)
}

/** 確認で見つかった1つの問題。 */
data class CardIssue(
    val severity: IssueSeverity,
    val target: IssueTarget,
    /** 何が起きるかと、どうすればよいか。 */
    val message: String,
    /** 問題の種類。null は種類を付けていない問題。 */
    val code: IssueCode? = null,
    /**
     * true なら、[target] の効果（共通の欄なら、それが掛かる全ての効果）が丸ごと、決して発動・処理されない。
     * false なら、問題の欄だけが何もしない（効果のほかの処理は働く）。[IssueCode.neverWorks] の問題でだけ意味を持つ。
     */
    val effectNeverRuns: Boolean = false,
    /**
     * true なら、問題は「効果の付与」で与える効果の中にある（[target] はその付与の処理）。
     * 与える効果は受け取ったカードのものになるので、[effectNeverRuns] もその与える効果のことを言う。
     */
    val inGrantedEffect: Boolean = false
) {
    val blocksSaving: Boolean get() = severity == IssueSeverity.BLOCKING

    /** エンジンが決して行わない欄（[IssueCode.neverWorks]）の問題か。 */
    val neverWorks: Boolean get() = code?.neverWorks == true

    /** 場所つきの1行。「カード名：カード名を入力してください。」 */
    val text: String get() = "${target.label}：$message"
}

/** 保存ボタンが見る結果。 */
data class SaveCheck(val issues: List<CardIssue>) {
    val blocking: List<CardIssue> get() = issues.filter { it.blocksSaving }
    val warnings: List<CardIssue> get() = issues.filterNot { it.blocksSaving }

    /** 保存してよいか（保存できない問題が無いか）。 */
    val canSave: Boolean get() = issues.none { it.blocksSaving }

    /** 最初に見せる問題。保存できない問題を優先する。 */
    val first: CardIssue? get() = blocking.firstOrNull() ?: warnings.firstOrNull()
}

/**
 * 保存ボタンから呼ぶ確認。`val check = checkBeforeSave(card, repository.library)`。
 * [SaveCheck.canSave] が false のときは保存せず、[SaveCheck.first] の場所を見せる。
 * 確かめるのは保存される形（[asSaved]）。打った名前の後ろに空白があっても、保存すると同じ名前になるカードには
 * 「同じ名前」と注意する。
 */
fun checkBeforeSave(card: CardDef, library: Library): SaveCheck =
    SaveCheck(validateCard(card.asSaved(), library.master, library))

/** 編集画面が保存する形。カード名の前後の空白を除く（ほかは書いたまま）。 */
fun CardDef.asSaved(): CardDef {
    val trimmed = name.trim()
    return if (trimmed == name) this else copy(name = trimmed)
}

/**
 * カードを確かめ、見つかった問題を「保存できない」ものから順に返す。
 *
 * [library] は他のカード（トークン・同じ名前のカード）を調べるのに使う。
 * 編集中のカードが [library] に入っていても（同じ ID でも）かまわない。
 */
fun validateCard(card: CardDef, master: MasterData, library: Library): List<CardIssue> {
    val issues = mutableListOf<CardIssue>()
    CardChecker(card, master, library, issues).run()
    return issues.sortedBy { if (it.blocksSaving) 0 else 1 }
}

/**
 * 魔法・罠に残った、モンスターにしか意味の無い設定を外したカード。
 * 種類をモンスターから変えたときに残った設定を、画面の「直す」で一度に消すのに使う。
 */
fun CardDef.withoutMonsterOnlySettings(): CardDef =
    if (kind == CardKind.MONSTER) this
    else copy(
        isToken = false,
        cannotNormalSummon = false,
        cannotSpecialSummon = false,
        specialSummonOnlyBy = emptyList(),
        selfRestrictions = emptyList(),
        selfPermissions = emptyList()
    )

// ---------------------------------------------------------------------------
// 中身
// ---------------------------------------------------------------------------

private class CardChecker(
    val card: CardDef,
    val master: MasterData,
    val library: Library,
    val issues: MutableList<CardIssue>
) {
    fun blocking(target: IssueTarget, message: String) {
        issues += CardIssue(IssueSeverity.BLOCKING, target, message)
    }

    fun warning(target: IssueTarget, message: String) {
        issues += CardIssue(IssueSeverity.WARNING, target, message)
    }

    fun run() {
        checkBasics()
        checkEffect()
        card.effect?.let {
            EngineRuleChecker(card, it, issues).run()
            EngineReliedChecker(card, it, issues).run()
            NeverHappensChecker(card, it, issues).run()
            EventCardChecker(card, it, issues).run()
            HiddenReadChecker(card, it, issues).run()
        }
        checkTextOverride()
    }

    // ---- 効果の外 -----------------------------------------------------------

    private fun checkBasics() {
        val name = IssueTarget.Field(CardField.NAME)
        if (card.name.isBlank()) {
            blocking(name, "カード名が空です。カード名を入力してください。")
        } else {
            // エンジンは「同名カード」の回数制限や「1枚しか存在できない」を名前で数える。比べ方はエンジン（limitKey）と
            // デッキの「同名カードは3枚まで」（data/DeckCheck.kt）と同じく、名前そのもの。以前は前後の空白を無視して比べ、
            // 「知識の巻物 」（取り込んだ古いカードなど）にも「同じカードとして数えられます」と言っていたが、デッキにも
            // エンジンにも別のカードだった。編集画面が保存する名前（前後の空白を除く）で比べるのは [checkBeforeSave]。
            val same = library.cards.filter { it.id != card.id && it.name == card.name }
            if (same.isNotEmpty()) {
                warning(
                    name,
                    "同じ名前のカードが他に${same.size}枚あります。「同名カード」の回数制限などで、" +
                        "同じカードとして数えられます。別のカードにするなら名前を変えてください。"
                )
            }
        }

        if (card.kind == CardKind.MONSTER) {
            // 画面のレベルは 1〜12 から選ぶ。読み込んだデータなどで外れていたら直してもらう。
            if (card.level !in 1..12) {
                blocking(IssueTarget.Field(CardField.LEVEL), "レベルが${card.level}になっています。1〜12から選んでください。")
            }
            if (card.atk < 0) {
                blocking(IssueTarget.Field(CardField.ATK), "攻撃力がマイナスです。0以上にしてください。")
            }
            if (card.def < 0) {
                blocking(IssueTarget.Field(CardField.DEF), "守備力がマイナスです。0以上にしてください。")
            }
            checkEntry(card.attributeId, master.attributes, IssueTarget.Field(CardField.ATTRIBUTE), "属性")
            checkEntry(card.raceId, master.races, IssueTarget.Field(CardField.RACE), "種族")
        } else {
            checkMonsterOnlySettings()
        }

        val missingCategories = card.categoryIds.count { id -> master.categories.none { it.id == id } }
        if (missingCategories > 0) {
            warning(
                IssueTarget.Field(CardField.CATEGORIES),
                "削除されたカテゴリが${missingCategories}つ付いたままです。カテゴリを付け直してください。"
            )
        }

        card.specialSummonOnlyBy.forEach { checkFilter(it, IssueTarget.Field(CardField.SUMMON_RULES)) }

        val effect = card.effect
        val hasWork = effect != null && !effect.isEmpty
        if (card.kind != CardKind.MONSTER && !hasWork) {
            // エンジンは効果の無いカードを発動させない（「このカードは効果を持っていない」）。
            blocking(
                IssueTarget.Field(CardField.EFFECT),
                "${card.kind.label}カードは効果が無いと発動できません。効果を作り、処理を1つ以上入れてください。"
            )
        } else if (card.kind == CardKind.MONSTER && effect != null && effect.clauses.isEmpty()) {
            warning(
                IssueTarget.Field(CardField.EFFECT),
                "「効果を持つ」になっていますが、効果がまだ1つもありません。効果を追加するか、チェックを外してください。"
            )
        }
    }

    /** 属性・種族の選び忘れと、削除されたものを指している場合。どちらもカードは動く（他のカードの属性指定に当たらないだけ）。 */
    private fun checkEntry(id: String?, entries: List<NamedEntry>, target: IssueTarget, what: String) {
        when {
            id == null -> warning(target, "${what}が選ばれていません。${what}を選んでください。")
            entries.none { it.id == id } ->
                warning(target, "選んでいた${what}は削除されています。${what}を選び直してください。")
        }
    }

    /** 種類をモンスターから変えたときに残る設定。 */
    private fun checkMonsterOnlySettings() {
        val kind = card.kind.label
        if (card.isToken) {
            // トークンはデッキに入れられず、カード一覧でもトークンの側にしか出ない。魔法・罠では使い道が無い。
            blocking(
                IssueTarget.Field(CardField.TOKEN),
                "${kind}カードに「トークン」の印が残っています。このままではデッキに入れられません。" +
                    "種類を一度モンスターにして「トークンにする」を外すか、モンスター用の設定を消してください。"
            )
        }
        val leftovers = buildList {
            if (card.cannotNormalSummon) add("通常召喚できない")
            if (card.cannotSpecialSummon) add("特殊召喚できない")
            if (card.specialSummonOnlyBy.isNotEmpty()) add("特殊召喚できる効果の限定")
            card.selfRestrictions.forEach { add(it.label) }
            card.selfPermissions.forEach { add(it.label) }
        }
        if (leftovers.isNotEmpty()) {
            warning(
                IssueTarget.Field(CardField.SUMMON_RULES),
                "モンスター用の設定（${leftovers.joinToString("・")}）が残っています。" +
                    "${kind}カードでは働かず、カードの文にだけ出ます。モンスター用の設定を消してください。"
            )
        }
    }

    // ---- 効果 ---------------------------------------------------------------

    private fun checkEffect() {
        val effect = card.effect ?: return
        val clauseCount = effect.clauses.size

        effect.conditions.forEachIndexed { i, c -> checkCondition(c, IssueTarget.Common(EffectPart.CONDITION, i)) }
        effect.costs.forEachIndexed { i, c -> checkCost(c, IssueTarget.Common(EffectPart.COST, i)) }
        effect.playLocks.forEachIndexed { i, lock ->
            lock.filters.forEach { checkFilter(it, IssueTarget.Common(EffectPart.PLAY_LOCK, i)) }
        }
        effect.limits.forEachIndexed { i, limit ->
            val target = IssueTarget.Common(EffectPart.LIMIT, i)
            checkLimitCategory(limit, target)
            val missing = limit.clauseIndices.filter { it !in 0 until clauseCount }.distinct().sorted()
            if (missing.isNotEmpty()) {
                // エンジンは無い番号を数えないので、文に出る制限と実際の動きが食い違う。
                blocking(
                    target,
                    "この【制限】は、無い効果" + missing.joinToString("") { EffectTextRenderer.circledNumber(it) } +
                        "を指しています。掛ける効果を選び直してください。"
                )
            }
        }

        effect.clauses.forEachIndexed { index, clause -> checkClause(effect, index, clause) }
    }

    private fun checkClause(effect: EffectText, index: Int, clause: EffectClause) {
        val at = { part: EffectPart?, item: Int? -> IssueTarget.Clause(index, part, item) }
        val number = "効果" + EffectTextRenderer.circledNumber(index)

        if (!clause.hasWork) {
            // エンジンも文も、処理の無い効果は飛ばす（番号だけが欠けて見える）。
            blocking(
                at(null, null),
                "${number}に【効果】（する処理）がありません。処理を追加するか、この効果を削除してください。"
            )
        }

        when {
            clause.mode.isOnActivation && card.kind == CardKind.MONSTER ->
                // モンスターは「カードの発動」をしないので、発動時の効果は一度も処理されない。
                blocking(
                    at(EffectPart.MODE, null),
                    "モンスターには「カードの発動」が無いので、発動タイプ「発動時」の効果は処理されません。" +
                        "「任意」か「強制」、または「永続」にしてください。"
                )

            clause.mode.isContinuous -> checkContinuous(effect, index, clause, at)

            else -> Unit
        }
        if (clause.quick && !clause.mode.isStandalone) {
            warning(
                at(EffectPart.QUICK, null),
                "「誘発即時」は、それ自体を発動する効果（任意・強制）でだけ働きます。" +
                    "この効果では意味が無いので、チェックを外してください。"
            )
        }

        clause.conditions.forEachIndexed { i, c -> checkCondition(c, at(EffectPart.CONDITION, i)) }
        clause.costs.forEachIndexed { i, c -> checkCost(c, at(EffectPart.COST, i)) }
        clause.playLocks.forEachIndexed { i, lock -> lock.filters.forEach { checkFilter(it, at(EffectPart.PLAY_LOCK, i)) } }
        clause.limits.forEachIndexed { i, limit ->
            checkLimitCategory(limit, at(EffectPart.LIMIT, i))
            if (limit.clauseIndices.isNotEmpty()) {
                warning(
                    at(EffectPart.LIMIT, i),
                    "効果ごとの【制限】では、掛ける効果の番号は使われません（その効果だけに掛かります）。"
                )
            }
        }
        clause.actions.forEachIndexed { i, a -> checkAction(a, at(EffectPart.STEP, i)) }

        clause.branches.forEachIndexed { b, branch ->
            if (branch.actions.isEmpty()) {
                // 処理の無い場合分けは、文にも出ず、当てはまっても何も起きない。
                warning(
                    IssueTarget.Clause(index, EffectPart.BRANCH, b),
                    "場合分けの${b + 1}つ目に処理がありません。処理を追加するか、この場合分けを削除してください。"
                )
            }
            branch.conditions.forEachIndexed { i, c ->
                checkCondition(c, IssueTarget.Clause(index, EffectPart.CONDITION, i, b))
            }
            branch.actions.forEachIndexed { i, a -> checkAction(a, IssueTarget.Clause(index, EffectPart.STEP, i, b)) }
        }
    }

    /** 永続の効果は発動しない。発動に掛かる欄は働かず、「〜した場合」は成立しない。 */
    private fun checkContinuous(
        effect: EffectText,
        index: Int,
        clause: EffectClause,
        at: (EffectPart?, Int?) -> IssueTarget
    ) {
        // エンジンは永続の効果の【条件】を出来事なしで判定するので、「〜した場合」はいつまでも満たさない。
        val waitsForEvent = effect.conditionsFor(index).any { it is EventCondition && it.window == EventWindow.IMMEDIATE }
        if (waitsForEvent) {
            blocking(
                at(EffectPart.CONDITION, null),
                "永続の効果に「〜した場合」の【条件】が付いています。永続の効果は出来事を待たないので、" +
                    "この効果は働きません。「〜したターン」にするか、発動タイプを「任意」か「強制」にしてください。"
            )
        }
        val unused = buildList {
            if (clause.costs.isNotEmpty()) add(EffectPart.COST to "【コスト】")
            if (clause.limits.isNotEmpty()) add(EffectPart.LIMIT to "【制限】")
            if (clause.playLocks.isNotEmpty()) add(EffectPart.PLAY_LOCK to "【制限】の縛り")
            if (clause.noResponseFrom != null) add(EffectPart.NO_RESPONSE to "割り込めない側の指定")
            if (clause.afterActivation != null) add(EffectPart.AFTER_ACTIVATION to "【発動後】")
            if (clause.optionalSteps.isNotEmpty()) add(EffectPart.STEP to "「任意」の印")
        }
        unused.forEach { (part, what) ->
            warning(
                at(part, null),
                "永続の効果は発動しないので、${what}は働きません。外すか、発動タイプを変えてください。"
            )
        }
    }

    // ---- 1つずつの項目 -------------------------------------------------------

    private fun checkLimitCategory(limit: UsageLimit, target: IssueTarget) {
        val id = limit.categoryId ?: return
        if (limit.scope == LimitScope.CATEGORY && master.categories.none { it.id == id }) {
            warning(target, "数える対象のカテゴリは削除されています。カテゴリを選び直してください。")
        }
    }

    private fun checkCondition(condition: Condition, target: IssueTarget) {
        when (condition) {
            is AnyOfCondition ->
                if (condition.conditions.isEmpty()) {
                    // エンジンは中身の無い「または」を「満たす」と判定する。
                    warning(target, "「または」の中に条件がありません。いつでも満たすので、条件を足すか削除してください。")
                } else {
                    condition.conditions.forEach { checkCondition(it, target) }
                }

            is PhaseCondition ->
                if (condition.phases.isEmpty() && condition.who == null) {
                    warning(target, "フェイズが選ばれていないので、いつでも満たします。フェイズを選ぶか、この条件を削除してください。")
                }

            is SelfZoneCondition ->
                if (condition.zones.isEmpty()) {
                    warning(target, "場所が選ばれていないので、ほぼいつでも満たします。場所を選ぶか、この条件を削除してください。")
                }

            is EventCondition -> {
                condition.filters.forEach { checkFilter(it, target) }
                condition.sourceFilters.forEach { checkFilter(it, target) }
            }

            is CardExistsCondition -> checkScope(condition.scope, target)
            is CounterCondition -> {
                checkScope(condition.scope, target)
                checkCounter(condition.counterId, target)
            }

            is LifeCondition, is ZoneCountCondition -> Unit
        }
    }

    private fun checkCost(cost: Cost, target: IssueTarget) {
        when (cost) {
            is PayLifeCost -> checkValue(cost.amountSpec, target)
            is DiscardCost -> cost.filters.forEach { checkFilter(it, target) }
            is TributeCost -> {
                cost.filters.forEach { checkFilter(it, target) }
                checkValue(cost.countSpec, target)
            }

            is BanishFromGraveCost -> cost.filters.forEach { checkFilter(it, target) }
            is MoveCost -> checkScope(cost.scope, target)
            is CounterCost -> {
                checkScope(cost.scope, target)
                checkCounter(cost.counterId, target)
                checkValue(cost.amountSpec, target)
            }

            is RevealCost -> checkScope(cost.scope, target)
            is MillCost, is DiscardSelfCost -> Unit
        }
    }

    private fun checkAction(action: Action, target: IssueTarget) {
        when (action) {
            is CreateTokenAction -> {
                checkToken(action.tokenCardId, target)
                checkValue(action.countSpec, target)
                checkNothingHappens(action.countSpec, target, "出す数が0なので、トークンは出ません。")
            }

            is AddCounterAction -> {
                checkScope(action.scope, target)
                checkCounter(action.counterId, target)
                checkValue(action.amountSpec, target)
                checkNothingHappens(action.amountSpec, target, "乗せる数が0なので、何も起きません。")
            }

            is RemoveCounterAction -> {
                checkScope(action.scope, target)
                checkCounter(action.counterId, target)
                checkValue(action.amountSpec, target)
                checkNothingHappens(action.amountSpec, target, "取り除く数が0なので、何も起きません。")
            }

            is ModifyStatAction -> {
                checkScope(action.scope, target)
                checkValue(action.amountSpec, target)
                checkNothingHappens(action.amountSpec, target, "上げ下げする数が0なので、何も変わりません。")
            }

            is DamageAction -> {
                checkValue(action.amountSpec, target)
                checkNothingHappens(action.amountSpec, target, "ダメージが0なので、何も起きません。")
            }

            is RecoverAction -> {
                checkValue(action.amountSpec, target)
                checkNothingHappens(action.amountSpec, target, "回復する量が0なので、何も起きません。")
            }

            is DrawAction -> {
                checkValue(action.countSpec, target)
                checkNothingHappens(action.countSpec, target, "ドローする枚数が0なので、何も起きません。")
            }

            is DiscardAction -> {
                checkValue(action.countSpec, target)
                checkNothingHappens(action.countSpec, target, "捨てる枚数が0なので、何も起きません。")
            }

            is MillAction -> {
                checkValue(action.countSpec, target)
                checkNothingHappens(action.countSpec, target, "墓地へ送る枚数が0なので、何も起きません。")
            }

            is DestroyAction -> checkScope(action.scope, target)
            is BanishAction -> checkScope(action.scope, target)
            is ToHandAction -> checkScope(action.scope, target)
            is ToGraveAction -> checkScope(action.scope, target)
            is ToDeckAction -> checkScope(action.scope, target)
            is SpecialSummonAction -> checkScope(action.scope, target)
            is ChangePositionAction -> checkScope(action.scope, target)
            is ReplaceDestinationAction -> checkScope(action.scope, target)
            is RevealAction -> checkScope(action.scope, target)
            is GrantProtectionAction -> checkScope(action.scope, target)
            is PreventAttackAction -> checkScope(action.scope, target)
            is SetSpellTrapAction -> checkScope(action.scope, target)
            is PlaceSpellTrapAction -> checkScope(action.scope, target)
            is ActivateCardAction -> checkScope(action.scope, target)
            is MaterialSummonAction -> {
                checkScope(action.summon, target)
                checkScope(action.material, target)
                action.countValue?.let { checkValue(it, target) }
            }

            is GrantEffectAction -> {
                checkScope(action.scope, target)
                // 与える効果の中身も、同じ処理の場所として確かめる。
                val granted = action.granted
                if (!granted.hasWork) {
                    // エンジンは処理の無い効果を与えない。
                    warning(target, "与える効果に処理がありません。与える効果の中身を作ってください。")
                }
                granted.conditions.forEach { checkCondition(it, target) }
                granted.costs.forEach { checkCost(it, target) }
                granted.actions.forEach { checkAction(it, target) }
                granted.branches.forEach { b ->
                    b.conditions.forEach { checkCondition(it, target) }
                    b.actions.forEach { checkAction(it, target) }
                }
            }

            is RestrictSummonAction -> {
                // 読み込むときに【制限】へ移すのは効果の直下だけ。場合分け・与える効果の中に残ったものは、エンジンが何もしない。
                warning(target, LEGACY_SUMMON_LOCK_NOTE)
                action.filters.forEach { checkFilter(it, target) }
            }
            is RestrictAction -> action.filters.forEach { checkFilter(it, target) }
            is PermitAction -> action.filters.forEach { checkFilter(it, target) }
            is ExtraSummonAction, is AdvancePhaseAction, NegateAction -> Unit
        }
    }

    private fun checkScope(scope: CardScope, target: IssueTarget) {
        if (scope.selfOnly || scope.triggerCard != null) return
        scope.filters.forEach { checkFilter(it, target) }
        scope.countSpec?.let { checkValue(it, target) }
        if (scope.countSpec == null && scope.selection != SelectionMode.ALL && scope.count <= 0) {
            warning(target, "対象の数が${scope.count}なので、何も選ばれません。1以上にしてください。")
        }
    }

    private fun checkValue(spec: ValueSpec, target: IssueTarget) {
        when (spec) {
            is CounterValue -> {
                checkScope(spec.scope, target)
                checkCounter(spec.counterId, target)
            }

            is CountValue -> checkScope(spec.scope, target)
            is FixedValue, is AffectedCountValue, is LevelValue -> Unit
        }
    }

    private fun checkNothingHappens(spec: ValueSpec, target: IssueTarget, message: String) {
        if (spec is FixedValue && spec.value == 0) warning(target, message)
    }

    /** 削除された属性・種族・カテゴリを指すフィルタは、どのカードにも当てはまらない。 */
    private fun checkFilter(filter: CardFilter, target: IssueTarget) {
        when (filter) {
            is AttributeFilter ->
                if (master.attributes.none { it.id == filter.attributeId }) {
                    warning(target, "削除された属性を指定しています。どのカードにも当てはまらないので、属性を選び直してください。")
                }

            is RaceFilter ->
                if (master.races.none { it.id == filter.raceId }) {
                    warning(target, "削除された種族を指定しています。どのカードにも当てはまらないので、種族を選び直してください。")
                }

            is CategoryFilter ->
                if (master.categories.none { it.id == filter.categoryId }) {
                    warning(target, "削除されたカテゴリを指定しています。どのカードにも当てはまらないので、カテゴリを選び直してください。")
                }

            is NameFilter -> {
                val text = filter.text.trim()
                if (text.isEmpty()) {
                    // エンジンは名前を「含む」で比べるので、空の名前は全てのカードに当てはまる。
                    warning(target, "名前の指定が空なので、全てのカードに当てはまります。名前を入れてください。")
                } else if (card.name.contains(text, ignoreCase = true).not() &&
                    library.cards.none { it.name.contains(text, ignoreCase = true) }
                ) {
                    warning(target, "「$text」という名前を含むカードがありません。名前を確かめてください。")
                }
            }

            is AnyFilter ->
                if (filter.filters.isEmpty()) {
                    warning(target, "「または」の中に指定がないので、全てのカードに当てはまります。指定を足すか削除してください。")
                } else {
                    filter.filters.forEach { checkFilter(it, target) }
                }

            is NotFilter -> checkFilter(filter.filter, target)
            is KindFilter, is LevelFilter, is AtkFilter, is DefFilter, is PositionFilter,
            is HasEffectFilter, is AffectedNameFilter, is SummonedByThisFilter -> Unit
        }
    }

    /**
     * カウンターの種類。エンジンは ID をそのまま数えるので、削除された種類や未指定でも動くが、
     * 名前が「カウンター」としか出ず、別の種類と取り違えやすい。
     */
    private fun checkCounter(counterId: String?, target: IssueTarget) {
        when {
            counterId == null && master.counters.isNotEmpty() ->
                warning(target, "カウンターの種類が選ばれていません。名前の無い「カウンター」として数えます。種類を選んでください。")

            counterId != null && master.counters.none { it.id == counterId } ->
                warning(target, "削除されたカウンターの種類を指定しています。種類を選び直してください。")
        }
    }

    /** トークンが見つからないと、エンジンは何も出さずに終わる（「出すトークンが見つからない」）。 */
    private fun checkToken(tokenId: String?, target: IssueTarget) {
        // 編集中のカード自身は、保存前の中身で見る。
        val token = tokenId?.let { id -> if (id == card.id) card else library.card(id) }
        when {
            tokenId == null ->
                blocking(target, "出すトークンが選ばれていません。トークンを選んでください。")

            token == null ->
                blocking(target, "出すトークンのカードが削除されています。トークンを選び直してください。")

            !token.isToken ->
                blocking(target, "「${token.name}」はトークンではないので出せません。トークンのカードを選んでください。")
        }
    }

    // ---- 手直しした文 -----------------------------------------------------------

    private fun checkTextOverride() {
        if (isTextOverrideStale(card, master)) {
            warning(
                IssueTarget.Field(CardField.TEXT_OVERRIDE),
                "手直しした文を書いたあとに効果が変わりました。カードには古い文が出ます。" +
                    "文を直すか、自動生成し直してください。"
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 手直しした文が古くなったかどうか
//
// 手直しした文（CardDef.textOverride）は、書いたあとに効果を変えても変わらない。
// そこで、書いたときの「文の元になるデータ」の指紋を CardDef.textOverrideBasis に残し、
// いまの指紋と比べる。
//
// 指紋は自動生成した文そのものではなく、文の元になるデータから作る。文から作ると、
// アプリの更新で言い回しが変わっただけで、全ての手直しが「古い」と言われてしまうため。
// - 文に出ない欄（ID・イラスト・攻撃力・フレーバーなど）は入れない。
// - 属性・種族・カテゴリ・カウンターは ID ではなく名前で入れる。カードを取り込むと ID が
//   付け替わることがあるが、名前が同じなら文は変わらないため。逆に名前を変えると文も変わるので、古いと分かる。
// - 既定値のままの欄は書き出さない。後から既定値つきの欄が増えても指紋は変わらない。
// ---------------------------------------------------------------------------

private val fingerprintJson = Json { encodeDefaults = false }

/**
 * 自動生成する文の元になるデータの指紋（16桁の16進数）。
 * 文の組み立て（EffectTextRenderer.renderGenerated）が読む欄だけから作る。
 */
fun textFingerprint(card: CardDef, master: MasterData): String {
    val source = card.copy(
        id = "",
        // 名前は「〜は1枚しか存在できない」の文にだけ出る。
        name = if (card.uniqueOnField != null) card.name else "",
        imagePath = null,
        categoryIds = emptyList(),
        level = 4,
        attributeId = null,
        raceId = null,
        atk = 0,
        def = 0,
        flavor = "",
        textOverride = null,
        textOverrideBasis = null,
        isToken = false
    )
    val tree = fingerprintJson.encodeToJsonElement(CardDef.serializer(), source).withEntryNames(master)
    // FNV-1a（64ビット）。端末やアプリの版によらず同じ値になる。
    var hash = -0x340d631b7bdddcdbL
    tree.toString().toByteArray(Charsets.UTF_8).forEach { byte ->
        hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
    }
    return "%016x".format(hash)
}

/** 属性・種族・カテゴリ・カウンターの ID を名前に置き換える。見つからない ID はそのまま。 */
private fun JsonElement.withEntryNames(master: MasterData): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { (key, value) ->
        val entries = when (key) {
            "attributeId" -> master.attributes
            "raceId" -> master.races
            "categoryId" -> master.categories
            "counterId" -> master.counters
            else -> null
        }
        if (entries != null && value is JsonPrimitive && value.isString) {
            entries.firstOrNull { it.id == value.content }?.let { JsonPrimitive("名前:" + it.name) } ?: value
        } else {
            value.withEntryNames(master)
        }
    })

    is JsonArray -> JsonArray(map { it.withEntryNames(master) })
    else -> this
}

/**
 * 手直しした文が、そのあとの効果の書き換えで古くなっているか。
 *
 * 手直しが無い、または指紋の無い以前のデータなら false（分からないものは古いと言わない）。
 */
fun isTextOverrideStale(card: CardDef, master: MasterData): Boolean {
    if (card.textOverride == null) return false
    val basis = card.textOverrideBasis ?: return false
    return basis != textFingerprint(card, master)
}

/**
 * 手直しした文を書き込む。編集画面は textOverride を変えるとき、必ずこれを通す。
 *
 * いまの効果データの指紋も一緒に残すので、このあと効果を変えると [isTextOverrideStale] が true になる。
 * [text] が null なら手直しをやめる（指紋も消す）。
 */
fun CardDef.withTextOverride(text: String?, master: MasterData): CardDef =
    if (text == null) copy(textOverride = null, textOverrideBasis = null)
    else copy(textOverride = text, textOverrideBasis = textFingerprint(this, master))
