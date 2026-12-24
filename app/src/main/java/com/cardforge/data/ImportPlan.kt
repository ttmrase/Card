package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import com.cardforge.model.newId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

// ===========================================================================
// 取り込みの下見（lib-19）。
//
// ファイルを読み、いまのライブラリと突き合わせて「取り込むと何が起きるか」を、何も書く前に示す。
//   readImportFile(text)            … ファイルを読む（読めないところは飛ばして、何を飛ばしたかを残す）
//   planImport(library, file, ...)  … 新しい / 同じなので飛ばす / 上書きになる（何が違うか）/ 属性などの対応
//   mergeImport(library, plan, ...) … 選んだ扱い（飛ばす・上書き・両方残す）で、新しいライブラリを作る
// どれも純粋な関数で、ファイルにもライブラリにも触れない。書くのは LibraryRepository.applyImport。
//
// ファイルの形（CardExchange）は変えていない。前の版のアプリも、この版が書き出したファイルを読める。
// ===========================================================================

/**
 * いまの版が読みきれるファイルの版。これより新しい版のファイルは、読めるところだけを取り込む。
 *
 * 1: カード・デッキ・属性など・イラスト。2: 1 に保存した効果（"effectPresets"）を足したもの。
 * 書き出すときは、保存した効果を入れるファイル（全部の書き出しで、保存した効果があるとき）だけを 2 にし、
 * ほかは前と同じ 1 のまま書く。2 のファイルを前の版のアプリで開くと、カード・デッキはそのまま取り込まれ、
 * 保存した効果だけが読み飛ばされる（知らない欄を読み飛ばすので。b6 以降の版は「新しい版のファイルです」とも言う）。
 */
const val CURRENT_EXCHANGE_VERSION = 2

/** 保存した効果の入っていないファイル（カードの書き出し・デッキの書き出し）に書く版。前の版のアプリと同じ。 */
const val CARDS_ONLY_EXCHANGE_VERSION = 1

/** ファイルとして読めなかった。[message] は画面にそのまま出せる文。 */
class ImportReadError(message: String) : Exception(message)

/** 読めたファイルの中身。読めなかった部分は [notes] に書いてある。 */
data class ImportFile(
    val formatVersion: Int = CURRENT_EXCHANGE_VERSION,
    val master: MasterData = MasterData(),
    val cards: List<CardDef> = emptyList(),
    val decks: List<Deck> = emptyList(),
    /** カードが指しているイラストの（書き出した端末での）場所 → Base64 の中身。 */
    val images: Map<String, String> = emptyMap(),
    /** 読めずに飛ばしたものなど、利用者に伝えること。 */
    val notes: List<String> = emptyList(),
    /** 保存した効果（全部の書き出しに入っている。前の版のファイルには無い）。 */
    val effects: List<IncomingEffect> = emptyList()
) {
    /**
     * [key] のイラストの中身。無い・壊れている・絵の形式でない（[isShowableImage]）・大きすぎるなら null（使えない絵）。
     * [readImportFile] は使えない絵を [images] に入れないが、[of] で作ったファイルにはまだ入っていることがある。
     */
    fun imageBytes(key: String?): ByteArray? = key?.let { images[it] }?.let(::decodeImage)?.let(::usableImage)

    /**
     * [CardExchange] の形にしたもの。[LibraryRepository.parseExchange] が返すのに使う（画面の取り込みは [ImportPlan] を使い、これは使わない）。
     * [notes] と [effects]（保存した効果）は、この形には入らない。
     */
    fun toExchange(): CardExchange =
        CardExchange(formatVersion = formatVersion, master = master, cards = cards, decks = decks, images = images)

    companion object {
        /** 読み終わった [CardExchange] から（前の版の API から呼ばれたとき）。 */
        fun of(exchange: CardExchange): ImportFile = ImportFile(
            formatVersion = exchange.formatVersion,
            master = exchange.master,
            cards = exchange.cards.map(LegacyMigration::migrate),
            decks = exchange.decks,
            images = exchange.images
        )
    }
}

private val exchangeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private const val UNREADABLE_FILE =
    "このファイルは読み込めませんでした。壊れているか、カードの書き出しファイルではありません。"

/**
 * 書き出しファイルを読む。
 *
 * ファイル全体が読めない（空・JSON でない・別のファイル）ときだけ失敗（[ImportReadError]）にする。
 * 新しい版のアプリで書き出したファイルは、知らない欄を読み飛ばし、この版では読めないカード
 * （新しい種類の効果を使っているカードなど）は1枚ずつ飛ばして、その旨を [ImportFile.notes] に残す。
 * 古い形のカードは、読み込むときと同じように今の書き方へ読み替える。
 */
fun readImportFile(text: String): Result<ImportFile> {
    val body = text.trimStart('﻿')
    if (body.isBlank()) return Result.failure(ImportReadError("ファイルが空です。"))
    // 大きすぎるファイルは、JSON として読む前に断る（読むだけで端末の記憶が尽きないように）。
    if (body.length > MAX_IMPORT_CHARS) return Result.failure(ImportReadError(IMPORT_TOO_LARGE))
    // 入れ子が深すぎる文は、JSON として読む前に断る（読む処理が入れ子を順にたどるので、深いとスタックが尽きる）。
    // アプリが書き出すファイルは、深くても40段ほど。
    if (maxNesting(body, MAX_FILE_DEPTH) > MAX_FILE_DEPTH) return Result.failure(ImportReadError(UNREADABLE_FILE))
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
        ?: return Result.failure(ImportReadError(UNREADABLE_FILE))
    // 保存した効果の文は、カードの取り込みでは読まない（何も入っていないファイルとして読まないように、どこで取り込むかを言う）。
    if ((root["file"] as? JsonPrimitive)?.content == EFFECT_FILE_MARK) return Result.failure(ImportReadError(EFFECT_FILE_IN_CARD_IMPORT))
    if (listOf("cards", "decks", "master").none { it in root }) return Result.failure(ImportReadError(UNREADABLE_FILE))

    val notes = mutableListOf<String>()
    val version = (root["formatVersion"] as? JsonPrimitive)?.intOrNull ?: CARDS_ONLY_EXCHANGE_VERSION
    if (version > CURRENT_EXCHANGE_VERSION) {
        notes += "新しい版のアプリで書き出したファイルです。この版で読めるところだけを取り込みます。"
    }

    // --- カード（1枚ずつ。読めないものは飛ばす）---
    val cards = mutableListOf<CardDef>()
    val cardIds = HashSet<String>()
    val unreadable = mutableListOf<String>()
    var duplicated = 0
    (root["cards"] as? JsonArray)?.forEach { item ->
        // 入れ子が深すぎるカードは読まない（読めても、保存や文の組み立てで入れ子をたどるときに落ちる）。
        val card = if (depthOf(item, MAX_CARD_DEPTH) > MAX_CARD_DEPTH) null
        else runCatching { exchangeJson.decodeFromJsonElement(CardDef.serializer(), item) }
            .mapCatching(LegacyMigration::migrate).getOrNull()
        when {
            card == null -> unreadable += nameOf(item) ?: "名前の読めないカード"
            !cardIds.add(card.id) -> duplicated++
            else -> cards += card
        }
    }
    if (unreadable.isNotEmpty()) {
        notes += "この版では読めないカードが${unreadable.size}枚ありました（${quoted(unreadable)}）。それ以外を取り込みます。"
    }
    if (duplicated > 0) notes += "同じカードが重ねて入っていたので、${duplicated}枚分は1枚にまとめました。"

    // --- デッキ ---
    val decks = mutableListOf<Deck>()
    val deckIds = HashSet<String>()
    var unreadableDecks = 0
    var duplicatedDecks = 0
    (root["decks"] as? JsonArray)?.forEach { item ->
        val deck = runCatching { exchangeJson.decodeFromJsonElement(Deck.serializer(), item) }.getOrNull()
        when {
            deck == null -> unreadableDecks++
            !deckIds.add(deck.id) -> duplicatedDecks++
            else -> decks += deck
        }
    }
    if (unreadableDecks > 0) notes += "この版では読めないデッキが${unreadableDecks}個ありました。"
    if (duplicatedDecks > 0) notes += "同じデッキが重ねて入っていたので、${duplicatedDecks}個分は1つにまとめました。"

    // --- 属性・種族・カテゴリ・カウンター ---
    val master = readMasterData(root["master"] as? JsonObject)

    // --- 保存した効果（全部の書き出しに入っている。無ければ空）---
    val effects = (root["effectPresets"] as? JsonArray)?.let(::readEffectItems)
    effects?.notes?.let { notes += it }

    // --- イラスト ---
    // カードが使うものだけを残す。Base64 として読めないもの・絵の形式でないもの（PNG・JPEG・WebP・GIF・BMP の
    // どれでもない。アプリが描けない）・大きすぎるものは付けない（書かない）。新しいカードは絵の無いカードになり、
    // 上書きするカードは手元の絵のまま（下見は「イラストはそのままです」と言う）。1枚ずつ戻して確かめ、すぐ捨てる。
    val wanted = cards.mapNotNullTo(HashSet()) { it.imagePath }
    var leftOut = 0
    val images = (root["images"] as? JsonObject)?.mapNotNull { (key, value) ->
        if (key !in wanted) return@mapNotNull null
        val data = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (data == null || decodedSizeOf(data) > MAX_IMPORT_IMAGE_BYTES + 3 || decodeImage(data)?.let(::usableImage) == null) {
            leftOut++
            null
        } else key to data
    }?.toMap().orEmpty()
    if (leftOut > 0) {
        notes += "イラスト${leftOut}枚は、読めないか、絵ではないか、大きすぎる（${MAX_IMPORT_IMAGE_BYTES / (1024 * 1024)}MBまで）ので、" +
            "付けずに取り込みます（上書きするカードは、手元のイラストのままです）。"
    }

    return Result.success(ImportFile(version, master, cards, decks, images, notes, effects?.effects.orEmpty()))
}

/**
 * ファイルの "master" の欄を、項目1つずつ読む（読めない項目は飛ばし、ID の重なる2つ目以降は捨てる）。
 * カードの取り込みと保存した効果の取り込みが使う。
 */
internal fun readMasterData(masterObject: JsonObject?): MasterData {
    fun entries(key: String): List<NamedEntry> {
        val list = mutableListOf<NamedEntry>()
        val ids = HashSet<String>()
        (masterObject?.get(key) as? JsonArray)?.forEach { item ->
            runCatching { exchangeJson.decodeFromJsonElement(NamedEntry.serializer(), item) }.getOrNull()
                ?.let { if (ids.add(it.id)) list += it }
        }
        return list
    }
    return MasterData(entries("attributes"), entries("races"), entries("categories"), entries("counters"))
}

// ===========================================================================
// 種類ごとの ID の貼り替え
// ===========================================================================

/** マスターの種類が、カードの中のどの参照の種類か。 */
private val MasterKind.refKind: RefKind
    get() = when (this) {
        MasterKind.ATTRIBUTE -> RefKind.ATTRIBUTE
        MasterKind.RACE -> RefKind.RACE
        MasterKind.CATEGORY -> RefKind.CATEGORY
        MasterKind.COUNTER -> RefKind.COUNTER
    }

/**
 * 参照の欄の名前 → 指す先の種類。CardReferences と同じ表（同じであることは ImportRobustnessTest が確かめる）。
 */
internal val REF_FIELDS: Map<String, RefKind> get() = CardReferences.fields

/**
 * [card] の中の参照を、種類ごとの表 [mapping] で貼り替える（属性の欄は属性の表だけ、トークンの欄はカードの表だけ）。
 * 何も当てはまらなければ同じカードを返す。中身は [CardReferences.remapByKind]。
 */
internal fun remapByKind(card: CardDef, mapping: Map<RefKind, Map<String, String>>): CardDef =
    CardReferences.remapByKind(card, mapping)

/** ファイル全体の入れ子の深さの上限（カードの深さの上限に、ファイルの外側の数段と余裕を足したもの）。 */
private const val MAX_FILE_DEPTH = 512

/** JSON の文の、括弧の入れ子のいちばん深いところ（文字列の中は数えない）。[limit] を超えたら数えるのをやめる。 */
internal fun maxNesting(text: String, limit: Int): Int {
    var depth = 0
    var deepest = 0
    var inString = false
    var escaped = false
    for (c in text) {
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
            continue
        }
        when (c) {
            '"' -> inString = true
            '{', '[' -> {
                depth++
                if (depth > deepest) {
                    deepest = depth
                    if (deepest > limit) return deepest
                }
            }
            '}', ']' -> if (depth > 0) depth--
        }
    }
    return deepest
}

/**
 * JSON の入れ子の深さ（数を数えるだけ。再帰しないので、どれだけ深くても落ちない）。[limit] を超えたら数えるのをやめる。
 */
internal fun depthOf(element: JsonElement, limit: Int): Int {
    var deepest = 0
    val stack = ArrayDeque<Pair<JsonElement, Int>>()
    stack.addLast(element to 1)
    while (stack.isNotEmpty()) {
        val (e, d) = stack.removeLast()
        if (d > deepest) deepest = d
        if (deepest > limit) return deepest
        when (e) {
            is JsonObject -> e.values.forEach { stack.addLast(it to d + 1) }
            is JsonArray -> e.forEach { stack.addLast(it to d + 1) }
            else -> Unit
        }
    }
    return deepest
}

private fun nameOf(item: JsonElement): String? =
    ((item as? JsonObject)?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

/** 「A」「B」「C」ほか2枚 のように、長くならないように並べる。 */
private fun quoted(names: List<String>, max: Int = 3): String =
    names.take(max).joinToString("") { "「$it」" } + if (names.size > max) "ほか${names.size - max}枚" else ""

// ===========================================================================
// 下見
// ===========================================================================

/** 取り込むものの、いまのライブラリとの関係。 */
enum class ImportStatus {
    /** 手元に無い。足される。 */
    NEW,

    /** 手元にまったく同じものがある。何もしない。 */
    SAME,

    /** 手元に同じ ID の、中身の違うものがある。どうするかを選ぶ（飛ばす・上書き・両方残す）。 */
    CONFLICT
}

/** 上書きになるものを、どう扱うか。 */
enum class ConflictChoice {
    /** 手元のものを残し、ファイルのものは取り込まない。 */
    SKIP,

    /** ファイルのもので置き換える（一覧の同じ位置に）。 */
    OVERWRITE,

    /** 両方残す。ファイルのものは新しい ID と、重ならない名前（「名前（2）」）で足す。 */
    KEEP_BOTH
}

data class CardImport(
    /** ファイルのカード。属性などの ID は手元の ID に貼り替えてある。imagePath はファイルの中の鍵のまま。 */
    val incoming: CardDef,
    val status: ImportStatus,
    /** 同じ ID の手元のカード（[ImportStatus.NEW] なら null）。 */
    val existing: CardDef?,
    /** 上書きすると何が変わるか（[ImportStatus.CONFLICT] のときだけ）。例: 「攻撃力が 1500 から 1800 に変わります」 */
    val differences: List<String> = emptyList(),
    /** 新しいカードと同じ名前の、手元の別のカード（同名カードの扱いに関わるので知らせる）。 */
    val sameNameAs: CardDef? = null,
    /**
     * 手元のカードと、イラストの中身が同じか（どちらにも絵が無いときも true）。
     * 同じなら、上書きしても手元の絵のファイルをそのまま使う（同じ絵の写しを増やさない）。
     */
    val sameImage: Boolean = false,
    /**
     * ファイルのカードに絵が付いているのに、その絵が使えない（読めない・絵の形式でない・大きすぎる・ファイルに無い）。
     * 上書きしても、手元の絵をそのまま残す（持ち主の決定。以前は手元の絵が外れた）。
     */
    val unusableImage: Boolean = false
)

data class DeckImport(
    /** ファイルのデッキ（ファイルにも手元にも無いカードは除いてある）。 */
    val incoming: Deck,
    val status: ImportStatus,
    val existing: Deck?,
    val differences: List<String> = emptyList(),
    /** ファイルにも手元にも無いので入らないカードの枚数。 */
    val missingCards: Int = 0
)

/** ファイルの属性などを、手元の何に対応させるか。 */
data class MasterImport(
    val kind: MasterKind,
    /** ファイルの項目。 */
    val incoming: NamedEntry,
    /** 対応させる手元の項目。null なら新しく足す（足すときの ID は [addedAs]）。 */
    val existing: NamedEntry?,
    /** 新しく足すときの項目（ID が手元のものと重なるときは新しい ID）。 */
    val addedAs: NamedEntry? = null
) {
    /** 画面に出す1行。 */
    val text: String
        get() = if (existing != null) {
            if (existing.name == incoming.name) "${kind.label}「${incoming.name}」は、手元の「${existing.name}」を使います"
            else "${kind.label}「${incoming.name}」は、名前の同じ手元の「${existing.name}」を使います"
        } else "${kind.label}「${incoming.name}」を新しく足します"
}

/**
 * 取り込みの下見。[planImport] で作る。
 *
 * [base] は下見をしたときのライブラリ。取り込むまでにライブラリが変わっていたら、取り込む側で下見をやり直す。
 */
data class ImportPlan(
    val base: Library,
    val file: ImportFile,
    val cards: List<CardImport>,
    val decks: List<DeckImport>,
    val master: List<MasterImport>,
    /** ファイルを読んだときの知らせと、取り込むと困ること（足りないトークンなど）。 */
    val notes: List<String>,
    /** ファイルの属性などの ID → 手元の ID。 */
    val masterMapping: Map<String, String>,
    /** 保存した効果（全部の書き出しに入っているもの）。扱いは [ImportChoices.effects]。 */
    val effects: List<EffectImport> = emptyList()
) {
    val newCards: List<CardImport> get() = cards.filter { it.status == ImportStatus.NEW }
    val sameCards: List<CardImport> get() = cards.filter { it.status == ImportStatus.SAME }
    val conflictCards: List<CardImport> get() = cards.filter { it.status == ImportStatus.CONFLICT }
    val newDecks: List<DeckImport> get() = decks.filter { it.status == ImportStatus.NEW }
    val conflictDecks: List<DeckImport> get() = decks.filter { it.status == ImportStatus.CONFLICT }

    /**
     * 全部を取り込んでも何も変わらないか（同じファイルを2回取り込んだときなど）。[mergeImport] と同じ決まりで答える。
     *
     * ファイルの属性・種族・カテゴリ・カウンターで手元に無いものは、使うカードを取り込むかどうかに関わらず足す
     * （以前から。ライブラリを丸ごと移すときに、まだカードに付けていない項目も持っていけるように）。
     * それだけのファイルも「変わる」と答える（r-data-04: 以前はカードとデッキしか見ず「何も変わらない」と答えたのに、
     * 取り込むと属性が増え、「元に戻す」も出ていた）。
     */
    val changesNothing: Boolean
        get() = cards.all { it.status == ImportStatus.SAME } && decks.all { it.status == ImportStatus.SAME } &&
            master.none { it.addedAs != null } && effects.all { it.status == ImportStatus.SAME }

    /** 下見の1行まとめ。例: 「新しいカード12枚・上書きになるカード2枚・同じなので飛ばすカード3枚・新しいデッキ1個」 */
    val summary: String
        get() {
            val parts = mutableListOf<String>()
            if (newCards.isNotEmpty()) parts += "新しいカード${newCards.size}枚"
            if (conflictCards.isNotEmpty()) parts += "上書きになるカード${conflictCards.size}枚"
            if (sameCards.isNotEmpty()) parts += "同じなので飛ばすカード${sameCards.size}枚"
            if (newDecks.isNotEmpty()) parts += "新しいデッキ${newDecks.size}個"
            if (conflictDecks.isNotEmpty()) parts += "上書きになるデッキ${conflictDecks.size}個"
            val sameDecks = decks.count { it.status == ImportStatus.SAME }
            if (sameDecks > 0) parts += "同じなので飛ばすデッキ${sameDecks}個"
            val added = master.count { it.existing == null }
            if (added > 0) parts += "新しい属性・種族など${added}個"
            val newEffects = effects.count { it.status == ImportStatus.NEW }
            if (newEffects > 0) parts += "新しい保存した効果${newEffects}個"
            val conflictEffects = effects.count { it.status == ImportStatus.CONFLICT }
            if (conflictEffects > 0) parts += "同じ名前で中身の違う保存した効果${conflictEffects}個"
            return if (parts.isEmpty()) "取り込めるものがありません。" else parts.joinToString("・")
        }
}

/**
 * [file] を [library] に取り込むと何が起きるかを調べる。何も書かない。
 *
 * - カードとデッキは ID で突き合わせる（同じファイルを何度取り込んでも増えない）。
 * - 属性・種族・カテゴリ・カウンターは名前で突き合わせる（同じ名前があればそれを使い、無ければ足す）。
 *   名前の比べ方は [masterNameKey]（前後の空白・全角半角・英字の大小を無視）。まったく同じ名前を先に探す。
 * - [localImage] は手元のイラストの中身を読む関数。同じカードかを、絵の中身まで比べるのに使う。
 */
fun planImport(
    library: Library,
    file: ImportFile,
    localImage: (String) -> ByteArray? = { null }
): ImportPlan {
    // --- 属性・種族・カテゴリ・カウンター ---
    val masterMerge = planMasterMerge(library.master, file.master)
    val mapping = masterMerge.mapping
    val byKind = masterMerge.byKind
    val masterPlans = masterMerge.entries

    // 違いを言葉にするときに使う名前（手元の項目と、足す項目）。
    val names = library.master.plusAdded(masterPlans)

    // --- カード ---
    // 1万枚どうしでも速いように、手元のカードを ID と名前で引ける表にしておく（同じものが2つあれば先のもの）。
    val localById = HashMap<String, CardDef>()
    val localByName = HashMap<String, CardDef>()
    library.cards.forEach { localById.putIfAbsent(it.id, it); localByName.putIfAbsent(it.name, it) }
    val cardPlans = file.cards.map { raw ->
        // 名前の比べ方で同じになるファイルの2つのカテゴリ（以前の版では「Fire」と「FIRE」を両方作れた）は、
        // 手元の1つに対応させる。その両方を持つカードは同じカテゴリを2回持つことになるので、1つにまとめる
        // （2回あると、カードの文に2回出て、編集画面のチップを1回押しても外れない）。下見と取り込みは同じカードを使う。
        val incoming = remapByKind(raw, byKind).let { card ->
            val distinct = card.categoryIds.distinct()
            if (distinct.size == card.categoryIds.size) card else card.copy(categoryIds = distinct)
        }
        val existing = localById[incoming.id]
        if (existing == null) {
            val sameName = localByName[incoming.name]
            CardImport(incoming, ImportStatus.NEW, null, sameNameAs = sameName)
        } else {
            val imageIn = file.imageBytes(incoming.imagePath)
            // ファイルのカードに絵が付いているのに使えない（付けずに取り込むと決めた絵・入っていない絵）。上書きしても
            // 手元の絵は残すので、絵は変わらない（以前は手元の絵が外れた）。
            val unusable = incoming.imagePath != null && imageIn == null
            val imageHere = existing.imagePath?.let(localImage)
            val sameImage = when {
                unusable -> false
                imageIn == null || imageHere == null -> imageIn == null && existing.imagePath == null
                else -> imageIn.contentEquals(imageHere)
            }
            val pictureKept = sameImage || unusable
            if (pictureKept && incoming.copy(imagePath = null) == existing.copy(imagePath = null)) {
                CardImport(incoming, ImportStatus.SAME, existing, sameImage = sameImage, unusableImage = unusable)
            } else {
                val differences = describeCardChanges(existing, incoming, names, pictureKept) +
                    listOfNotNull(KEPT_PICTURE.takeIf { unusable && existing.imagePath != null })
                CardImport(
                    incoming, ImportStatus.CONFLICT, existing, differences,
                    sameImage = sameImage, unusableImage = unusable
                )
            }
        }
    }

    // --- デッキ ---
    val available = (library.cards.map { it.id } + file.cards.map { it.id }).toSet()
    val localDecks = HashMap<String, Deck>()
    library.decks.forEach { localDecks.putIfAbsent(it.id, it) }
    val deckPlans = file.decks.map { raw ->
        val kept = raw.cardIds.filter { it in available }
        val incoming = raw.copy(cardIds = kept)
        val missing = raw.cardIds.size - kept.size
        val existing = localDecks[incoming.id]
        when {
            existing == null -> DeckImport(incoming, ImportStatus.NEW, null, missingCards = missing)
            existing == incoming -> DeckImport(incoming, ImportStatus.SAME, existing, missingCards = missing)
            else -> DeckImport(incoming, ImportStatus.CONFLICT, existing, describeDeckChanges(existing, incoming), missing)
        }
    }

    // --- 取り込むと困ること ---
    val notes = file.notes.toMutableList()
    deckPlans.filter { it.missingCards > 0 }.forEach {
        notes += "デッキ「${it.incoming.name}」の${it.missingCards}枚は、ファイルにも手元にも無いカードなので入りません。"
    }
    // 取り込んだ後にある属性などの ID（手元のものと、足すもの）。
    val knownEntries = MasterKind.entries.associateWith { kind ->
        (library.master.entries(kind).map { it.id } + masterPlans.filter { it.kind == kind }.mapNotNull { it.addedAs?.id })
            .toHashSet()
    }
    val missingEntries = MissingEntries(knownEntries)
    cardPlans.forEach { plan ->
        val refs = CardReferences.of(plan.incoming)
        val lost = refs.cards.filterNot { it in available }
        if (lost.isNotEmpty()) {
            notes += "「${plan.incoming.name}」が出すトークンが、ファイルにも手元にもありません（その効果ではトークンを出せません）。"
        }
        // 同じなので飛ばすカードは、取り込んでも何も変わらないので言わない。
        if (plan.status != ImportStatus.SAME) missingEntries.add(plan.incoming, refs)
    }
    notes += missingEntries.notes()

    // --- 保存した効果（全部の書き出しに入っているもの）---
    // 属性などはカードと同じ表で貼り替える（ファイルの属性などは、カードの取り込みと同じく全部を足す）。
    // 出すトークンはファイルのカードの ID のままにする（トークンのカードも一緒に取り込まれる）。
    val effectPlans = if (file.effects.isEmpty()) emptyList() else planEffects(library, file.effects, byKind, names)

    return ImportPlan(library, file, cardPlans, deckPlans, masterPlans, notes, mapping, effectPlans)
}

/**
 * ファイルの属性・種族・カテゴリ・カウンターを、手元のものに突き合わせた結果（[planMasterMerge]）。
 * [entries] は画面に出す対応の表、[mapping] / [byKind] はファイルの ID → 手元の ID（足すものは足すときの ID）。
 */
internal class MasterMergePlan(
    val entries: List<MasterImport>,
    val mapping: Map<String, String>,
    val byKind: Map<RefKind, Map<String, String>>
)

/**
 * ファイルの属性などを、手元の [local] に突き合わせる。カードの取り込みと保存した効果の取り込みは、どちらもこれを使う
 * （決まりを1つにしておくため）。
 *
 * - まったく同じ名前を先に探し、無ければ [sameMasterName]（前後の空白・全角半角・英字の大小を無視）で探す。
 * - ファイルの中で同じ名前が重なっていたもの（2つ目以降）は、先に足すと決めたものに対応させ、表には出さない。
 * - 手元に無ければ足す。手元の別の項目と ID が重なるときは、新しい ID で足す。
 */
internal fun planMasterMerge(local: MasterData, incoming: MasterData): MasterMergePlan {
    val mapping = mutableMapOf<String, String>()
    // 貼り替えは種類ごとに持つ。ファイルの中で属性と種族が同じ ID だったり、属性の ID がトークンのカードの ID と
    // 同じだったりしても、取り違えないように（以前は1つの表で、後の種類が前の種類を上書きしていた）。
    val byKind = RefKind.entries.associateWith { mutableMapOf<String, String>() }
    val masterPlans = mutableListOf<MasterImport>()
    val usedIds = (local.attributes + local.races + local.categories + local.counters)
        .map { it.id }.toMutableSet()
    fun plan(kind: MasterKind, incoming: List<NamedEntry>, local: List<NamedEntry>) {
        val added = mutableListOf<NamedEntry>()
        val kindMapping = byKind.getValue(kind.refKind)
        incoming.forEach { entry ->
            val match = local.firstOrNull { it.name == entry.name }
                ?: local.firstOrNull { sameMasterName(it.name, entry.name) }
                ?: added.firstOrNull { sameMasterName(it.name, entry.name) }
            if (match != null) {
                if (match.id != entry.id) {
                    mapping[entry.id] = match.id
                    kindMapping[entry.id] = match.id
                }
                // ファイルの中で同じ名前が重なっていたもの（2つ目以降）は、表には出さない。
                if (added.none { it === match }) masterPlans += MasterImport(kind, entry, match)
            } else {
                // 手元の別の項目と ID が重なると、カードがどちらを指すのか分からなくなるので、新しい ID にする。
                val id = if (entry.id in usedIds) newId().also { mapping[entry.id] = it; kindMapping[entry.id] = it } else entry.id
                usedIds += id
                val addedAs = entry.copy(id = id)
                added += addedAs
                masterPlans += MasterImport(kind, entry, null, addedAs)
            }
        }
    }
    plan(MasterKind.ATTRIBUTE, incoming.attributes, local.attributes)
    plan(MasterKind.RACE, incoming.races, local.races)
    plan(MasterKind.CATEGORY, incoming.categories, local.categories)
    plan(MasterKind.COUNTER, incoming.counters, local.counters)
    return MasterMergePlan(masterPlans, mapping, byKind)
}

/** [this] に、[entries] のうち新しく足すもの（[MasterImport.addedAs]）を、種類ごとに後ろへ加えたもの。 */
internal fun MasterData.plusAdded(entries: List<MasterImport>): MasterData {
    fun added(kind: MasterKind) = entries.filter { it.kind == kind }.mapNotNull { it.addedAs }
    return MasterData(
        attributes = attributes + added(MasterKind.ATTRIBUTE),
        races = races + added(MasterKind.RACE),
        categories = categories + added(MasterKind.CATEGORY),
        counters = counters + added(MasterKind.COUNTER)
    )
}

/** 手元の [before] をファイルの [after] で上書きすると何が変わるかを、短い文で並べる。 */
internal fun describeCardChanges(before: CardDef, after: CardDef, names: MasterData, sameImage: Boolean): List<String> {
    val out = mutableListOf<String>()
    fun change(label: String, from: String, to: String) {
        if (from != to) out += "${label}が${from}から${to}に変わります"
    }
    change("名前", "「${before.name}」", "「${after.name}」")
    change("種類", before.kind.label, after.kind.label)
    val monster = before.kind == CardKind.MONSTER || after.kind == CardKind.MONSTER
    if (monster) {
        change("レベル", "${before.level}", "${after.level}")
        change("攻撃力", "${before.atk}", "${after.atk}")
        change("守備力", "${before.def}", "${after.def}")
        change("属性", entryName(names.attributes, before.attributeId), entryName(names.attributes, after.attributeId))
        change("種族", entryName(names.races, before.raceId), entryName(names.races, after.raceId))
    }
    fun categories(card: CardDef) =
        if (card.categoryIds.isEmpty()) "なし" else card.categoryIds.joinToString("") { entryName(names.categories, it) }
    change("カテゴリ", categories(before), categories(after))
    if (before.isToken != after.isToken) out += if (after.isToken) "トークンになります" else "トークンではなくなります"
    if (before.effect != after.effect || before.continuous != after.continuous) out += "効果の内容が変わります"
    if (before.textOverride != after.textOverride) out += "カードに出す効果の文（手直しした文）が変わります"
    if (before.cannotNormalSummon != after.cannotNormalSummon || before.cannotSpecialSummon != after.cannotSpecialSummon ||
        before.uniqueOnField != after.uniqueOnField || before.specialSummonOnlyBy != after.specialSummonOnlyBy ||
        before.selfRestrictions != after.selfRestrictions || before.selfPermissions != after.selfPermissions
    ) out += "召喚のしかたの設定が変わります"
    if (before.flavor != after.flavor) out += "フレーバーテキストが変わります"
    if (!sameImage) out += when {
        before.imagePath == null -> "イラストが付きます"
        after.imagePath == null -> "イラストが無くなります"
        else -> "イラストが変わります"
    }
    if (out.isEmpty()) out += "細かな設定が変わります"
    return out
}

/** 属性・種族・カテゴリ（どのカードに当てはまるかを決めるもの）。カウンターは数えるだけなので別に言う。 */
private val MATCHING_KINDS = listOf(MasterKind.ATTRIBUTE, MasterKind.RACE, MasterKind.CATEGORY)

/**
 * ファイルにも手元にも無い属性・種族・カテゴリ・カウンター（[known] に無い ID）を指すカードを集め、知らせの文にする。
 *
 * 前の版（f45d860）の書き出しは、「効果を与える」で与える効果の中の場合分け・制限・縛りを見ずに属性などを集めたので、
 * そこでだけ使う属性などはファイルに入っていない。取り込むと、その指定はどのカードにも当てはまらない
 * （以前は取り込んだ後の確かめ（validateCard）でしか分からなかった）。
 * 知らせは「カードに付いている」「効果の中」「カウンター」の3つまで（何千枚あっても並べすぎない）。
 */
internal class MissingEntries(private val known: Map<MasterKind, Set<String>>) {
    private val ownCards = mutableListOf<String>()
    private val ownKinds = mutableSetOf<MasterKind>()
    private val effectCards = mutableListOf<String>()
    private val effectKinds = mutableSetOf<MasterKind>()
    private val counterCards = mutableListOf<String>()

    /** [card] を調べる。[refs] は `CardReferences.of(card)`。 */
    fun add(card: CardDef, refs: CardRefs) {
        val missing = MasterKind.entries.associateWith { kind ->
            refs.ids(kind.refKind).filterTo(HashSet()) { it !in known[kind].orEmpty() }
        }
        if (missing.values.all { it.isEmpty() }) return
        fun own(kind: MasterKind): List<String> = when (kind) {
            MasterKind.ATTRIBUTE -> listOfNotNull(card.attributeId)
            MasterKind.RACE -> listOfNotNull(card.raceId)
            MasterKind.CATEGORY -> card.categoryIds
            MasterKind.COUNTER -> emptyList()
        }
        // 効果の中だけで指しているもの（カード自身の属性・種族・カテゴリを除いて集め直す。足りないものがあるときだけ）。
        val inEffect = CardReferences.of(card.copy(attributeId = null, raceId = null, categoryIds = emptyList()))
        val ownHere = MATCHING_KINDS.filter { kind -> own(kind).any { it in missing.getValue(kind) } }
        val effectHere = MATCHING_KINDS.filter { kind -> inEffect.ids(kind.refKind).any { it in missing.getValue(kind) } }
        if (ownHere.isNotEmpty()) { ownCards += card.name; ownKinds += ownHere }
        if (effectHere.isNotEmpty()) { effectCards += card.name; effectKinds += effectHere }
        if (missing.getValue(MasterKind.COUNTER).isNotEmpty()) counterCards += card.name
    }

    fun notes(): List<String> = buildList {
        fun labels(kinds: Set<MasterKind>) = MATCHING_KINDS.filter { it in kinds }.joinToString("・") { it.label }
        if (ownCards.isNotEmpty()) {
            add("${quoted(ownCards)}に付いている${labels(ownKinds)}が、ファイルにも手元にもありません（取り込んだ後に選び直してください）。")
        }
        if (effectCards.isNotEmpty()) {
            add(
                "${quoted(effectCards)}の効果が、ファイルにも手元にも無い${labels(effectKinds)}を指しています" +
                    "（当てはまるカードが無くなります。取り込んだ後に選び直してください）。"
            )
        }
        if (counterCards.isNotEmpty()) {
            add(
                "${quoted(counterCards)}の効果が、ファイルにも手元にも無いカウンターの種類を使っています" +
                    "（名前が「カウンター」と出ます。動きは変わりません）。"
            )
        }
    }
}

private fun entryName(entries: List<NamedEntry>, id: String?): String =
    if (id == null) "なし" else "「" + (entries.firstOrNull { it.id == id }?.name ?: "消した項目") + "」"

internal fun describeDeckChanges(before: Deck, after: Deck): List<String> {
    val out = mutableListOf<String>()
    if (before.name != after.name) out += "名前が「${before.name}」から「${after.name}」に変わります"
    if (before.cardIds != after.cardIds) {
        out += if (before.cardIds.sorted() == after.cardIds.sorted()) "カードの並びが変わります"
        else "中身が変わります（いま${before.size}枚 → 取り込むと${after.size}枚）"
    }
    return out
}

// ===========================================================================
// 取り込む
// ===========================================================================

/**
 * どれを、どう取り込むか。
 *
 * [selectedCards] / [selectedDecks] は取り込むものの ID（null なら全部）。選ばれていないものは触らない。
 * 上書きになるものは [cards] / [decks] で1つずつ選べる（ファイルの ID → 扱い）。選んでいなければ [conflictDefault]。
 * 既定の [ConflictChoice.OVERWRITE] は、以前の取り込みと同じ動き（取り込みは元に戻せる）。
 */
data class ImportChoices(
    val selectedCards: Set<String>? = null,
    val selectedDecks: Set<String>? = null,
    val cards: Map<String, ConflictChoice> = emptyMap(),
    val decks: Map<String, ConflictChoice> = emptyMap(),
    val conflictDefault: ConflictChoice = ConflictChoice.OVERWRITE,
    /** 保存した効果の扱い（保存した効果の取り込みと同じ決まり。既定は、同じ名前で中身の違うものを「両方残す」）。 */
    val effects: EffectImportChoices = EffectImportChoices()
) {
    fun forCard(id: String): ConflictChoice = cards[id] ?: conflictDefault
    fun forDeck(id: String): ConflictChoice = decks[id] ?: conflictDefault
    fun cardSelected(id: String): Boolean = selectedCards == null || id in selectedCards
    fun deckSelected(id: String): Boolean = selectedDecks == null || id in selectedDecks
}

/** 取り込みの結果。 */
data class ImportMerge(
    val library: Library,
    val summary: ImportSummary,
    /** 書いたイラストのうち、結局どのカードにも使われなかったもの（消してよい）。 */
    val unusedImages: List<String>
)

/**
 * この取り込みで書く必要のあるイラスト（ファイルの中の鍵）。取り込まれるカードの絵だけ。
 * 上書きするカードの絵が手元と同じ中身なら書かない（手元のファイルをそのまま使う。r-data-06:
 * 以前は同じ絵でも新しいファイルを書き、古いファイルが残って、取り込むたびに写しが増えていた）。
 */
fun ImportPlan.imageKeysToWrite(choices: ImportChoices): List<String> = cards.filter { plan ->
    plan.incoming.imagePath != null && choices.cardSelected(plan.incoming.id) && when (plan.status) {
        ImportStatus.NEW -> true
        ImportStatus.SAME -> false
        ImportStatus.CONFLICT -> when (choices.forCard(plan.incoming.id)) {
            ConflictChoice.SKIP -> false
            ConflictChoice.OVERWRITE -> !plan.keepsLocalImage
            ConflictChoice.KEEP_BOTH -> true
        }
    }
}.mapNotNull { it.incoming.imagePath }.distinct()

/** 上書きするとき、手元の絵のファイルをそのまま使うか（絵の中身が同じか、ファイルの絵が使えない）。 */
private val CardImport.keepsLocalImage: Boolean
    get() = (sameImage || unusableImage) && existing != null

/** 上書きするカードの、ファイルの絵が使えないときの違いの文（手元の絵を残す）。 */
internal const val KEPT_PICTURE = "イラストはそのままです（ファイルのイラストは使えないので、手元のイラストを残します）"

/**
 * アプリが描ける絵の形式か（PNG・JPEG・WebP・GIF・BMP。端末の BitmapFactory が読める形式）。中身の頭の印だけを見る。
 * 書き出しファイルの絵は、アプリが端末に書いた絵（取り込み・切り抜きの PNG / JPEG）をそのまま入れたもの。
 */
internal fun isShowableImage(bytes: ByteArray): Boolean {
    fun at(i: Int, vararg values: Int) = bytes.size >= i + values.size && values.indices.all { bytes[i + it] == values[it].toByte() }
    return at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ||    // PNG
        at(0, 0xFF, 0xD8, 0xFF) ||                                     // JPEG
        (at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)) || // WebP（RIFF....WEBP）
        at(0, 0x47, 0x49, 0x46, 0x38) ||                               // GIF8
        at(0, 0x42, 0x4D)                                              // BMP
}

/** 取り込みで使える絵（描ける形式で、大きすぎない）なら [bytes]、使えなければ null。 */
internal fun usableImage(bytes: ByteArray): ByteArray? =
    bytes.takeIf { it.size <= MAX_IMPORT_IMAGE_BYTES && isShowableImage(it) }

/**
 * 下見 [plan] と扱い [choices] から、取り込んだ後のライブラリを作る。
 *
 * [imagePaths] はイラストを書いた場所（ファイルの中の鍵 → 手元の場所）。無いものはイラスト無しになる。
 * 何も変わらないときは [library] をそのまま返す（同じオブジェクト）。
 */
fun mergeImport(
    library: Library,
    plan: ImportPlan,
    choices: ImportChoices = ImportChoices(),
    imagePaths: Map<String, String> = emptyMap()
): ImportMerge {
    // --- 属性など（取り込むカードが使うかどうかに関わらず、ファイルにあったものを足す。以前と同じ）---
    val master = library.master.plusAdded(plan.master)

    // --- 書けなかったイラスト ---
    // 書くはずのイラスト（[imageKeysToWrite] のうち、中身の読めるもの）が [imagePaths] に無ければ、書き込みに失敗している。
    // そのときは取り込みをまるごとやめる: ライブラリは変えず、書けた分のイラストも「消してよい」に入れる
    // （一部のカードだけが絵を失って取り込まれる、ということをしない。下見で「イラストが付きます」と言ったとおりにならないため）。
    val notWritten = plan.imageKeysToWrite(choices).filter { it !in imagePaths && plan.file.imageBytes(it) != null }
    if (notWritten.isNotEmpty()) {
        return ImportMerge(library, ImportSummary(0, 0, 0, 0, failure = IMAGE_WRITE_FAILED), imagePaths.values.toList())
    }

    // --- カード ---
    val cards = library.cards.toMutableList()
    // 上書きするカードの位置（同じ ID が2つあれば先のもの）。
    val position = HashMap<String, Int>()
    cards.forEachIndexed { i, card -> position.putIfAbsent(card.id, i) }
    val takenNames = (library.cards.map { it.name } + plan.cards.map { it.incoming.name }).toMutableSet()
    val renamedIds = mutableMapOf<String, String>()
    val imported = mutableListOf<String>()       // 取り込んだカードの（取り込んだ後の）ID
    var added = 0
    var overwritten = 0
    var keptBoth = 0
    var skipped = 0
    val usedImages = mutableSetOf<String>()
    fun withImage(card: CardDef): CardDef {
        val path = card.imagePath?.let { imagePaths[it] }
        path?.let(usedImages::add)
        return card.copy(imagePath = path)
    }
    plan.cards.forEach { item ->
        val incoming = item.incoming
        if (!choices.cardSelected(incoming.id)) return@forEach
        when (item.status) {
            ImportStatus.SAME -> skipped++
            ImportStatus.NEW -> {
                cards += withImage(incoming); imported += incoming.id; added++
            }
            ImportStatus.CONFLICT -> when (choices.forCard(incoming.id)) {
                ConflictChoice.SKIP -> skipped++
                ConflictChoice.OVERWRITE -> {
                    // 絵の中身が同じなら、手元のファイルをそのまま指す（新しいファイルは書いていない）。
                    val card = if (item.keepsLocalImage) incoming.copy(imagePath = item.existing?.imagePath) else withImage(incoming)
                    val index = position[incoming.id]
                    if (index != null) cards[index] = card else { position[incoming.id] = cards.size; cards += card }
                    imported += incoming.id; overwritten++
                }
                ConflictChoice.KEEP_BOTH -> {
                    val id = newId()
                    renamedIds[incoming.id] = id
                    val name = uniqueName(incoming.name, takenNames)
                    takenNames += name
                    cards += withImage(incoming.copy(id = id, name = name)); imported += id; keptBoth++
                }
            }
        }
    }
    // 両方残したカードを指しているもの（取り込んだカードの「トークンを出す」）は、取り込んだ方の写しを指すようにする。
    if (renamedIds.isNotEmpty()) {
        val importedSet = imported.toSet()
        // 貼り替えるのはトークンの欄だけ（属性などの ID がたまたまカードの ID と同じでも、そちらは触らない）。
        val cardMapping = mapOf(RefKind.CARD to renamedIds)
        cards.replaceAll { if (it.id in importedSet) remapByKind(it, cardMapping) else it }
    }

    // --- デッキ ---
    val decks = library.decks.toMutableList()
    val takenDeckNames = (library.decks.map { it.name } + plan.decks.map { it.incoming.name }).toMutableSet()
    val known = cards.map { it.id }.toSet()
    var addedDecks = 0
    var overwrittenDecks = 0
    val importedDecks = mutableListOf<String>()     // 取り込んだデッキの（取り込んだ後の）ID
    plan.decks.forEach { item ->
        if (!choices.deckSelected(item.incoming.id) || item.status == ImportStatus.SAME) return@forEach
        // 両方残したカードは、取り込んだ方を入れる。取り込めなかったカードは取り除く。
        val cleaned = item.incoming.copy(
            cardIds = item.incoming.cardIds.map { renamedIds[it] ?: it }.filter { it in known }
        )
        when (if (item.status == ImportStatus.NEW) null else choices.forDeck(item.incoming.id)) {
            null -> { decks += cleaned; addedDecks++; importedDecks += cleaned.id }
            ConflictChoice.SKIP -> Unit
            ConflictChoice.OVERWRITE -> {
                val index = decks.indexOfFirst { it.id == cleaned.id }
                if (index >= 0) decks[index] = cleaned else decks += cleaned
                overwrittenDecks++
                importedDecks += cleaned.id
            }
            ConflictChoice.KEEP_BOTH -> {
                val name = uniqueName(cleaned.name, takenDeckNames)
                takenDeckNames += name
                val copy = cleaned.copy(id = newId(), name = name)
                decks += copy; addedDecks++; importedDecks += copy.id
            }
        }
    }

    // --- 保存した効果 ---
    val presets = mergePresets(library.effectPresets, plan.effects, choices.effects)

    val addedMaster = plan.master.count { it.addedAs != null }
    val merged = library.copy(master = master, cards = cards, decks = decks, effectPresets = presets.presets)
    val summary = ImportSummary(
        addedCards = added,
        updatedCards = overwritten,
        addedDecks = addedDecks,
        addedMasterEntries = addedMaster,
        keptBothCards = keptBoth,
        skippedCards = skipped,
        overwrittenDecks = overwrittenDecks,
        addedEffects = presets.added,
        overwrittenEffects = presets.overwritten,
        keptBothEffects = presets.keptBoth,
        // 取り込んだデッキで、同名カードが多すぎてデュエルに使えないもの（取り込んだ後のカードの名前で数える）。
        notes = merged.copyLimitNotes(importedDecks)
    )
    val unused = imagePaths.values.filterNot { it in usedImages }
    val unchanged = added == 0 && overwritten == 0 && keptBoth == 0 && addedDecks == 0 && overwrittenDecks == 0 &&
        addedMaster == 0 && presets.imported.isEmpty()
    if (unchanged) return ImportMerge(library, summary, unused)
    return ImportMerge(merged, summary, unused)
}

/** イラストを書けなかったので取り込みをやめた、という知らせ（[ImportSummary.failure]）。 */
const val IMAGE_WRITE_FAILED =
    "イラストを端末に書き込めなかったので、取り込みをやめました（空き容量が足りないなど）。何も変わっていません。"

/** [base] と重ならない名前。「名前（2）」「名前（3）」… */
internal fun uniqueName(base: String, taken: Set<String>): String {
    var n = 2
    var name = "$base（$n）"
    while (name in taken) name = "$base（${++n}）"
    return name
}
