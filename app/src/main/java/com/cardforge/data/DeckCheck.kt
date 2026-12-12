package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.DeckRules
import com.cardforge.model.Library

// ---------------------------------------------------------------------------
// デッキを調べる（lib-03 / lib-08 / lib-09 / lib-17）: 中身の内訳、デュエルに使えない理由、
// 1枚足せない理由、一覧の1行、デュエルに使えるデッキ。
//
// 決まりは DeckRules（20〜60枚、同名カードは3枚まで）。デュエルを始める画面（DuelSetupScreen）は
// [duelReadyDecks] に入るデッキだけを選ばせる。だから「[deckProblems] が空」＝「デュエルを始められる」
// （DeckCheckTest が、デュエルの初期状態を作って確かめる）。
//
// 数え方:
// - 枚数は「デュエルで使える枚数」＝ライブラリにあって、トークンでないカードの枚数。デュエルの山札
//   （GameSetup.build）は、もう無いカードを黙って飛ばすので、デッキに書かれた ID の数とずれることがある。
// - 3枚までは「同名カード」で数える（デッキ編集の「同名カードは3枚まで」、エンジンの「同名カード」の回数制限と同じく、
//   カード名がまったく同じなら、別に作ったカードでも同じカードとして数える）。以前は ID で数えていたので、同じ名前の
//   カードを2種類作ると6枚まで入った。
// - もう無いカード（消したカード、取り込まなかったカード）とトークンは、それだけでデュエルに使えない理由になる。
//   どちらもデッキ編集画面の一覧には出ないので、編集画面は開いたときにそれを外す（[playablePart]）。
// ---------------------------------------------------------------------------

/** デュエルに使えない理由の種類。 */
enum class DeckProblemKind {
    /** 20枚に足りない。 */
    TOO_FEW,

    /** 60枚を超えている。 */
    TOO_MANY,

    /** 同名カードが4枚以上。名前ごとに1つ。 */
    TOO_MANY_COPIES,

    /** もう無いカードが入っている。 */
    MISSING_CARDS,

    /** トークンが入っている。 */
    TOKENS
}

/**
 * デッキがデュエルに使えない理由の1つ。
 * [message] は画面にそのまま出せる文（何がいけないか、どうすればよいか）。
 * [short] はデッキの行などに添える短い形（「あと1枚」）。[cardIds] は関わるカード。
 */
data class DeckProblem(
    val kind: DeckProblemKind,
    val message: String,
    val short: String,
    val cardIds: List<String> = emptyList()
)

/** モンスターのレベルごとの枚数。 */
data class LevelCount(val level: Int, val count: Int)

/** モンスターの属性ごとの枚数。[attributeId] が null か消された属性なら、名前は「属性なし」。 */
data class AttributeCount(val attributeId: String?, val name: String, val count: Int)

/**
 * デッキの中身の内訳。モンスター・魔法・罠とレベル・属性は、デュエルで使える分（[playable]）だけを数える。
 */
data class DeckComposition(
    /** デッキに書かれている枚数（もう無いカード・トークンも含む）。 */
    val listed: Int,
    /** デュエルで使える枚数（ライブラリにあり、トークンでないカード）。 */
    val playable: Int,
    val monsters: Int,
    val spells: Int,
    val traps: Int,
    /** 入っているトークンの枚数（デュエルには使えない）。 */
    val tokens: Int,
    /** もう無いカードの枚数。 */
    val missing: Int,
    /** モンスターのレベルごとの枚数（低い順。入っているレベルだけ）。 */
    val levels: List<LevelCount>,
    /** モンスターの属性ごとの枚数（属性の一覧の順。属性なしは最後）。 */
    val attributes: List<AttributeCount>
) {
    /** ★4以下（リリース無しで召喚できる）。 */
    val lowLevel: Int get() = levels.filter { it.level <= 4 }.sumOf { it.count }

    /** ★5〜6（リリース1体）。 */
    val midLevel: Int get() = levels.filter { it.level in 5..6 }.sumOf { it.count }

    /** ★7以上（リリース2体）。 */
    val highLevel: Int get() = levels.filter { it.level >= 7 }.sumOf { it.count }

    /** レベル [level] のモンスターの枚数。 */
    fun countAtLevel(level: Int): Int = levels.firstOrNull { it.level == level }?.count ?: 0

    /** 「モンスター24・魔法12・罠6」。0枚の種類は書かない。何も無ければ空文字。 */
    val kindLine: String
        get() = listOfNotNull(
            "モンスター$monsters".takeIf { monsters > 0 },
            "魔法$spells".takeIf { spells > 0 },
            "罠$traps".takeIf { traps > 0 }
        ).joinToString("・")
}

/** デッキの行の1行目と状態。 */
data class DeckSummary(
    /** 「42枚（モンスター24・魔法12・罠6）」。 */
    val line: String,
    /** 「デュエルで使えます」「あと1枚でデュエルに使えます」「デュエルに使えません（トークン入り）」。 */
    val status: String,
    /** デュエルに使えるか（[deckProblems] が空）。 */
    val ready: Boolean
)

/** カードを ID で引く表。デッキを何個も調べるときに、1回だけ作る。 */
private fun Library.cardsById(): Map<String, CardDef> = cards.associateBy { it.id }

/** デュエルで使えるカード（ライブラリにあり、トークンでない）。 */
private fun CardDef?.isPlayable(): Boolean = this != null && !isToken

/** [deck] の中身の内訳。 */
fun Library.composition(deck: Deck): DeckComposition = composition(deck, cardsById())

private fun Library.composition(deck: Deck, byId: Map<String, CardDef>): DeckComposition {
    var monsters = 0
    var spells = 0
    var traps = 0
    var tokens = 0
    var missing = 0
    val levels = sortedMapOf<Int, Int>()
    val attributeCounts = linkedMapOf<String?, Int>()
    for (id in deck.cardIds) {
        val card = byId[id]
        when {
            card == null -> missing++
            card.isToken -> tokens++
            card.kind == CardKind.MONSTER -> {
                monsters++
                levels[card.level] = (levels[card.level] ?: 0) + 1
                val attribute = card.attributeId?.takeIf { a -> master.attributes.any { it.id == a } }
                attributeCounts[attribute] = (attributeCounts[attribute] ?: 0) + 1
            }

            card.kind == CardKind.SPELL -> spells++
            else -> traps++
        }
    }
    val attributes = master.attributes.mapNotNull { entry ->
        attributeCounts[entry.id]?.let { AttributeCount(entry.id, entry.name, it) }
    } + listOfNotNull(attributeCounts[null]?.let { AttributeCount(null, "属性なし", it) })
    return DeckComposition(
        listed = deck.cardIds.size,
        playable = monsters + spells + traps,
        monsters = monsters,
        spells = spells,
        traps = traps,
        tokens = tokens,
        missing = missing,
        levels = levels.map { (level, count) -> LevelCount(level, count) },
        attributes = attributes
    )
}

/**
 * [deck] をデュエルに使えない理由。空ならデュエルに使える（[canDuelWith]）。
 * 並びは: 枚数が足りない／多すぎる → 同じカードが多すぎる（カードごと）→ もう無いカード → トークン。
 */
fun Library.deckProblems(deck: Deck): List<DeckProblem> = deckProblems(deck, cardsById())

private fun Library.deckProblems(deck: Deck, byId: Map<String, CardDef>): List<DeckProblem> {
    val problems = mutableListOf<DeckProblem>()
    val playable = deck.cardIds.count { byId[it].isPlayable() }
    if (playable < DeckRules.MIN_SIZE) {
        val short = DeckRules.MIN_SIZE - playable
        problems += DeckProblem(
            DeckProblemKind.TOO_FEW,
            "デュエルには${DeckRules.MIN_SIZE}枚以上必要です（いま${playable}枚。あと${short}枚入れてください）。",
            "あと${short}枚"
        )
    }
    if (playable > DeckRules.MAX_SIZE) {
        val over = playable - DeckRules.MAX_SIZE
        problems += DeckProblem(
            DeckProblemKind.TOO_MANY,
            "デッキは${DeckRules.MAX_SIZE}枚までです（いま${playable}枚。${over}枚減らしてください）。",
            "${over}枚多い"
        )
    }
    copiesByName(deck, byId).forEach { (name, ids) ->
        val count = ids.size
        if (count <= DeckRules.MAX_COPIES) return@forEach
        val kinds = ids.distinct()
        val over = count - DeckRules.MAX_COPIES
        problems += DeckProblem(
            DeckProblemKind.TOO_MANY_COPIES,
            if (kinds.size == 1) {
                "「$name」が${count}枚入っています。同じカードは${DeckRules.MAX_COPIES}枚までです（${over}枚減らしてください）。"
            } else {
                "「$name」という名前のカードが、${kinds.size}種類合わせて${count}枚入っています。同名カードは" +
                    "${DeckRules.MAX_COPIES}枚までです（${over}枚減らしてください）。"
            },
            "「$name」が${count}枚",
            kinds
        )
    }
    val missing = deck.cardIds.filter { byId[it] == null }
    if (missing.isNotEmpty()) {
        problems += DeckProblem(
            DeckProblemKind.MISSING_CARDS,
            "もう無いカードが${missing.size}枚入っています（消したカードか、取り込まなかったカードです）。" +
                "デッキ編集で開いて保存すると外れます。",
            "無いカード${missing.size}枚",
            missing.distinct()
        )
    }
    val tokens = deck.cardIds.distinct().mapNotNull { id -> byId[id]?.takeIf { it.isToken } }
    if (tokens.isNotEmpty()) {
        problems += DeckProblem(
            DeckProblemKind.TOKENS,
            "トークン${tokens.joinToString("") { "「${it.name}」" }}が入っています。" +
                "トークンはデッキに入れられず、効果で出すものです。デッキ編集で開いて保存すると外れます。",
            "トークン入り",
            tokens.map { it.id }
        )
    }
    return problems
}

/**
 * デュエルで使えるカードを、名前（[CardDef.name] そのもの。エンジンの「同名カード」と同じ比べ方）ごとにまとめる。
 * 値はデッキに入っている順の ID（同じ ID も枚数ぶん）。名前は最初に出た順。
 */
private fun copiesByName(deck: Deck, byId: Map<String, CardDef>): Map<String, List<String>> {
    val out = LinkedHashMap<String, MutableList<String>>()
    for (id in deck.cardIds) {
        val card = byId[id]?.takeIf { it.isPlayable() } ?: continue
        out.getOrPut(card.name) { mutableListOf() } += id
    }
    return out
}

/** [deck] に入っている、[name] という名前のカードの枚数（デュエルで使えるものだけ）。 */
fun Library.copiesNamed(deck: Deck, name: String): Int {
    val byId = cardsById()
    return deck.cardIds.count { id -> byId[id]?.takeIf { it.isPlayable() }?.name == name }
}

/**
 * [deck] から、同名カードの4枚目からを外したもの（デッキに入っている順で、先の3枚を残す）。外すものが無ければ [deck] そのもの。
 * 同じ名前のカードを2種類作って合わせて4枚以上入れたデッキ（ID で数えていた頃に作ったもの）を、デッキ編集で開いたときに
 * 使える形に直す（[playablePart] と同じく、開いただけでは保存しない。保存すると直ったデッキになる）。
 */
fun Library.withinCopyLimit(deck: Deck): Deck {
    val byId = cardsById()
    val seen = HashMap<String, Int>()
    var dropped = false
    val kept = deck.cardIds.filter { id ->
        val name = byId[id]?.takeIf { it.isPlayable() }?.name ?: return@filter true
        val n = (seen[name] ?: 0) + 1
        seen[name] = n
        (n <= DeckRules.MAX_COPIES).also { if (!it) dropped = true }
    }
    return if (dropped) deck.copy(cardIds = kept) else deck
}

/** [deck] でデュエルを始められるか（[deckProblems] が空）。 */
fun Library.canDuelWith(deck: Deck): Boolean = deckProblems(deck).isEmpty()

/**
 * デッキ [deckIds] のうち、同名カードが3枚を超えるのでデュエルに使えないものの知らせ（デッキごとに1文）。
 * 取り込み（[mergeImport]）が、取り込んだデッキについて言う。同じ名前のカードを2種類、合わせて4枚以上入れたデッキ
 * （ID で数えていた頃の書き出し・別の端末のファイル）は、取り込めてもデュエルの設定に出ないので、黙っていると
 * 「取り込みました」のあとでデッキが消えたように見える（レビュー b4 F9）。
 */
fun Library.copyLimitNotes(deckIds: Collection<String>): List<String> {
    if (deckIds.isEmpty()) return emptyList()
    val byId = cardsById()
    val wanted = deckIds.toSet()
    return decks.filter { it.id in wanted }.mapNotNull { deck ->
        val over = deckProblems(deck, byId).filter { it.kind == DeckProblemKind.TOO_MANY_COPIES }
        if (over.isEmpty()) return@mapNotNull null
        "デッキ「${deck.name}」は、同名カードが${DeckRules.MAX_COPIES}枚を超えているので（${over.joinToString("・") { it.short }}）、" +
            "このままではデュエルに使えません。デッキ編集で開いて保存すると、${DeckRules.MAX_COPIES + 1}枚目からが外れます。"
    }
}

/**
 * デュエルの設定で、使えるデッキが1つも無いときの文。デッキが無ければ作るように言い、あればデッキごとに
 * 使えない理由（[deckSummary] の状態）を並べる（以前は、40枚のデッキを持っていても「20枚以上のデッキを作成してください」
 * と言っていた。同名カードの数え方を変えて、使えなくなったデッキがありうる）。並べるのは [max] 個まで。
 */
fun Library.noUsableDeckHint(max: Int = 5): String {
    if (decks.isEmpty()) {
        return "使用できるデッキがありません。\n${DeckRules.MIN_SIZE}枚以上のデッキを作成してください。"
    }
    val lines = decks.take(max).map { deck -> "・「${deck.name.ifBlank { "名前なし" }}」：${deckSummary(deck).status}" }
    val rest = decks.size - lines.size
    return buildString {
        append("デュエルに使えるデッキがありません。\n")
        append(lines.joinToString("\n"))
        if (rest > 0) append("\n（ほか${rest}個）")
        append("\nデッキ編集で開いて直し、保存してください。")
    }
}

/** デュエルに使えるデッキ（ライブラリの並びのまま）。デュエルの設定画面は、この中からだけ選ばせる。 */
fun Library.duelReadyDecks(): List<Deck> {
    val byId = cardsById()
    return decks.filter { deckProblems(it, byId).isEmpty() }
}

/**
 * [deck] から、デュエルに使えないカード（もう無いカード・トークン）を外したもの。外すものが無ければ [deck] そのもの。
 * デッキ編集画面は開いたときにこれを使う（どちらも編集画面の一覧には出ず、ほかに外す手段が無いため）。
 */
fun Library.playablePart(deck: Deck): Deck {
    val byId = cardsById()
    if (deck.cardIds.all { byId[it].isPlayable() }) return deck
    return deck.copy(cardIds = deck.cardIds.filter { byId[it].isPlayable() })
}

/**
 * [deck] に [cardId] をもう1枚入れられない理由。入れられるなら null。
 * 理由の順: もう無いカード → トークン → デッキが60枚 → 同じカードが3枚 → 同名の別のカードと合わせて3枚。
 */
fun Library.whyCannotAdd(deck: Deck, cardId: String): String? {
    val byId = cardsById()
    val card = byId[cardId] ?: return "このカードは、もうありません。"
    if (card.isToken) return "トークンはデッキに入れられません。効果で出して使います。"
    if (deck.cardIds.count { byId[it].isPlayable() } >= DeckRules.MAX_SIZE) {
        return "デッキは${DeckRules.MAX_SIZE}枚までです。"
    }
    if (deck.cardIds.count { it == cardId } >= DeckRules.MAX_COPIES) {
        return "同じカードは${DeckRules.MAX_COPIES}枚までです。"
    }
    val sameName = deck.cardIds.count { id -> byId[id]?.takeIf { it.isPlayable() }?.name == card.name }
    if (sameName >= DeckRules.MAX_COPIES) {
        return "同名カードは${DeckRules.MAX_COPIES}枚までです（「${card.name}」という名前の別のカードと合わせて${sameName}枚入っています）。"
    }
    return null
}

// ---------------------------------------------------------------------------
// デッキ編集画面の操作（DeckEditScreen の ＋ / － と「保存していない変更」の確かめ）
// ---------------------------------------------------------------------------

/** [cardId] をもう1枚入れたデッキ（後ろに足す）。入れられるかは [whyCannotAdd] で先に確かめる。 */
fun Deck.withOneMore(cardId: String): Deck = copy(cardIds = cardIds + cardId)

/** [cardId] を1枚抜いたデッキ（いちばん後ろの1枚を抜く）。入っていなければ [this] そのもの。 */
fun Deck.withOneLess(cardId: String): Deck {
    val index = cardIds.lastIndexOf(cardId)
    if (index < 0) return this
    return copy(cardIds = cardIds.toMutableList().also { it.removeAt(index) })
}

/**
 * デッキ編集画面で、開いたとき（[initial]）から保存していない変更があるか。
 *
 * 名前と、カードごとの枚数を比べる。並びは比べない: 編集画面には出ず、デュエルでは切り混ぜるので、
 * 遊ぶ人には見えない。以前は並びまで比べていたので、1枚減らして同じカードを1枚増やしただけ
 * （中身は元どおりで、抜いた1枚が後ろに回っただけ）で「保存していない変更があります」と聞いていた（r-data-05）。
 */
fun Deck.hasUnsavedChangesFrom(initial: Deck): Boolean =
    id != initial.id || name != initial.name ||
        cardIds.groupingBy { it }.eachCount() != initial.cardIds.groupingBy { it }.eachCount()

/**
 * デッキの一覧の行に出す1行目と状態。
 * 例: line「42枚（モンスター24・魔法12・罠6）」、status「デュエルで使えます」／「あと1枚でデュエルに使えます」／
 * 「デュエルに使えません（「X」が4枚・トークン入り）」。
 */
fun Library.deckSummary(deck: Deck): DeckSummary {
    val byId = cardsById()
    val composition = composition(deck, byId)
    val problems = deckProblems(deck, byId)
    val kinds = composition.kindLine
    val line = "${composition.playable}枚" + if (kinds.isEmpty()) "" else "（$kinds）"
    val status = when {
        problems.isEmpty() -> "デュエルで使えます"
        problems.size == 1 && problems[0].kind == DeckProblemKind.TOO_FEW ->
            "${problems[0].short}でデュエルに使えます"
        else -> "デュエルに使えません（${problems.joinToString("・") { it.short }}）"
    }
    return DeckSummary(line, status, problems.isEmpty())
}
