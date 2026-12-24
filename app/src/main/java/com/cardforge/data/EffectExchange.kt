package com.cardforge.data

import com.cardforge.model.CardDef
import com.cardforge.model.CardField
import com.cardforge.model.CardIssue
import com.cardforge.model.CardKind
import com.cardforge.model.EffectPreset
import com.cardforge.model.EffectText
import com.cardforge.model.IssueTarget
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import com.cardforge.model.issueAfterAppending
import com.cardforge.model.newId
import com.cardforge.model.validateCard
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate

// ===========================================================================
// 保存した効果の書き出しと取り込み（JSON）。
//
// 1つでも、まとめてでも書き出せる。1つの効果は、チャットや投稿に貼って、ほかの人が自分のアプリに貼り付けて使う
// ことを考えて、改行も字下げも無い1行の文にする（途中で改行されても、字下げが消えても読める）。
//
//   exportEffectsText(library, presets)  … 書き出す文（効果と、効果が指している属性など・トークンの名前だけ）
//   readEffectFile(text)                 … 貼り付けた文・ファイルを読む（前後の挨拶、書き換わった引用符なども扱う）
//   planEffectImport(library, file)      … 新しい / 同じ / 同じ名前で中身が違う、足す属性など、確かめた結果
//   mergeEffectImport(library, plan, …)  … 選んだ扱い（上書き・両方残す・飛ばす）で、新しいライブラリを作る
// どれも純粋な関数。書くのは LibraryRepository（exportEffects / planEffectImport / applyEffectImport）。
//
// 保存してあるデータ（Library・EffectPreset・EffectText）の形は変えていない。ファイルの形は下の EffectExchange。
// ===========================================================================

/** 保存した効果の文の印（いちばん外の "file" の値）。カードの書き出しファイルには "file" の欄が無い。 */
const val EFFECT_FILE_MARK = "cardforge-effects"

/** いまの版が書く、保存した効果の文の版。これより新しい版の文は、読める効果だけを取り込む。 */
const val CURRENT_EFFECT_FORMAT = 1

/**
 * 保存した効果の文の形。既定の値は書かない（[effectFileJson]）ので、短くなる。
 *
 * - [file]・[formatVersion]・[appName] は必ず書く（既定の値を持たせていない）。
 * - [master] は効果が指している属性・種族・カテゴリ・カウンターだけ。取り込む側は名前で突き合わせる（カードの取り込みと同じ決まり）。
 * - [tokens] は効果が出すトークンの ID と名前（カードそのものは入れない）。取り込む側は、同じ名前の手元のトークンを使う。
 */
@Serializable
data class EffectExchange(
    val file: String,
    val formatVersion: Int,
    val appName: String,
    val effects: List<EffectPreset>,
    val master: MasterData = MasterData(),
    val tokens: List<NamedEntry> = emptyList()
)

/** 書き出す文の Json。既定の値は書かず、改行も入れない。 */
private val effectFileJson = Json { encodeDefaults = false }

/** 読むときの Json。知らない欄は読み飛ばす（カードの取り込みと同じ）。 */
private val effectReadJson = Json { ignoreUnknownKeys = true }

/** 知らない欄があるかを見分けるための、知らない欄で失敗する Json。 */
private val effectStrictJson = Json { ignoreUnknownKeys = false }

// ---------------------------------------------------------------------------
// 上限（どんな文を貼られても、時間と記憶が上限で抑えられるように）
// ---------------------------------------------------------------------------

/** 読む文の文字数の上限。保存した効果は1つ数KBなので、千個単位でも収まる。 */
const val MAX_EFFECT_IMPORT_CHARS = 8 * 1024 * 1024

/** 1つの文から読む効果の数の上限。超えた分は読まずに、そう知らせる。 */
const val MAX_EFFECTS_PER_FILE = 2000

/** 効果の名前の長さの上限（文字）。超えた分は切る。 */
const val MAX_EFFECT_NAME_LENGTH = 60

/**
 * 効果1つの大きさの上限（JSON の要素の数と、文字列の長さの合計）。編集画面で作れる効果は、大きくても数千。
 * これを超える効果は読まない（文の組み立て・確かめ・デュエルが、どれも効果を順にたどるので）。
 */
const val MAX_EFFECT_SIZE = 50_000

/** 文の中から JSON の始まり（「{」）を探す回数の上限。挨拶などに「{」が多くても、ここで止める。 */
private const val MAX_CANDIDATES = 32

/** 文全体の入れ子の深さの上限（カードの書き出しファイルと同じ）。 */
private const val MAX_TEXT_DEPTH = 512

// ---------------------------------------------------------------------------
// 画面にそのまま出す文
// ---------------------------------------------------------------------------

/**
 * 保存した効果の取り込みで、断るときの文。どの文も、何がいけないかと、次に何をすればよいかを言う
 * （断られた人は、この文だけを頼りに次の手を決める。レビュー RX-6）。
 */
object EffectImportMessages {
    const val EMPTY = "読み込む文が空です。書き出した保存した効果の文を貼り付けるか、ファイルを選んでください。"
    const val TOO_LARGE = "大きすぎるので読み込めません（800万文字まで）。保存した効果を、何回かに分けて書き出してください。"
    const val NO_JSON = "保存した効果の文が見つかりません。書き出した文を、初めの「{」から終わりの「}」まで、そのまま貼り付けてください。"
    const val DAMAGED = "文が途中で切れているか、書き換わっているので読み込めません。" +
        "書き出した文を、初めの「{」から終わりの「}」まで、もう一度そのままコピーしてください。"
    const val TOO_DEEP = "入れ子が深すぎるので読み込めません。壊れているか、CardForge で書き出した文ではありません。" +
        "書き出した人に、もう一度そのまま送ってもらってください。"
    const val NOT_OURS = "これは CardForge の保存した効果の文ではありません。" +
        "「保存した効果」の画面の「共有」「コピー」「書き出す」で作った文かファイルを、そのまま使ってください。"
    const val CARD_FILE = "これはカードの書き出しファイルで、保存した効果は入っていません。" +
        "カードとデッキは、カード一覧の「取り込み」から取り込んでください。"
    const val NO_EFFECTS = "保存した効果が1つも入っていません。書き出した人に、効果を選んでから、もう一度書き出してもらってください。"
    const val NONE_READABLE = "取り込める効果がありませんでした。"
    const val UNEXPECTED = "読み込めませんでした。文が壊れているかもしれません。書き出した文を、もう一度そのままコピーしてください。"

    /** [NONE_READABLE] のあと、読めなかった理由の行に続けて出す、次にすること（この版の知らない効果があったとき）。 */
    const val NONE_READABLE_NEWER = "アプリを新しい版にしてから取り込むか、書き出した人に、もう一度そのまま送ってもらってください。"

    /** [NONE_READABLE] のあと、理由の行に続けて出す、次にすること（大きすぎる・処理の無い効果だけだったとき）。 */
    const val NONE_READABLE_ASK = "書き出した人に、効果の中身を確かめてもらってください。"

    /** カードの書き出しファイル（全部の書き出し）から、保存した効果だけを読んだときの知らせ。 */
    const val FROM_CARD_FILE = "カードの書き出しファイルです。この中の保存した効果だけを取り込みます" +
        "（カードとデッキは、カード一覧の「取り込み」から取り込めます）。"
    const val NEWER = "新しい版のアプリで書き出した効果です。この版で読める効果だけを取り込みます。"
    const val REPAIRED = "引用符や空白が途中で書き換わっていたので、直して読みました。取り込む前に、効果の中身を確かめてください。"

    /** 保存した効果の文と一緒に、カードの書き出しファイルが入っていたときの知らせ。 */
    const val CARD_FILE_NOT_READ = "カードの書き出しファイルも一緒に入っていましたが、そちらは読んでいません" +
        "（カードとデッキは、カード一覧の「取り込み」から取り込めます）。"

    /** 文が多すぎて、途中までしか探せなかったときの知らせ。 */
    const val TOO_MANY_TEXTS = "保存した効果の文が多すぎるので、途中までしか読んでいません。残りは、分けて貼り付けてください。"

    /** 保存した効果の文が [count] 個入っていて、全部を読んだときの知らせ（2個以上）。 */
    fun severalTexts(count: Int): String =
        "保存した効果の文が${howMany(count)}入っていました。${if (count == 2) "両方" else "全部"}を読みました。"

    /** 保存した効果の文らしいものが、ほかに [count] 個あったが、読めなかったときの知らせ。 */
    fun damagedTexts(count: Int): String =
        "保存した効果の文が、ほかに${howMany(count)}入っていましたが、途中で切れているか書き換わっていて読めませんでした。" +
            "その文は、もう一度そのままコピーして取り込んでください。"

    private fun howMany(count: Int): String = if (count <= 9) "${count}つ" else "${count}個"
}

/** カードの取り込み（repository.planImport）に、保存した効果の文を渡したときの文。 */
const val EFFECT_FILE_IN_CARD_IMPORT =
    "これは保存した効果の書き出しで、カードは入っていません。ホームの「保存した効果」の「取り込む」から取り込んでください。"

// ===========================================================================
// 書き出し
// ===========================================================================

/** 書き出した文と、勧めるファイル名。 */
data class EffectExport(
    /** 書き出した文。改行の無い1行。そのままチャットに貼れる。 */
    val text: String,
    /** ファイルに書くときの名前。例: 「cardforge-効果-連鎖ドロー-20261223.json」「cardforge-効果-12個-20261223.json」 */
    val fileName: String,
    /** 書き出した効果の数。 */
    val count: Int
)

/**
 * [presets] を書き出す文。効果が指している属性・種族・カテゴリ・カウンター（[library] にあるもの）と、
 * 出すトークンの名前を一緒に入れる。それ以外のものは入れない。
 *
 * 改行も字下げも入れない。チャットの途中で書き換えられやすい文字（“”のような引用符・特別な空白・目に見えない文字）は、
 * 名前の中にあっても \u201c のような書き方にする。こうしておくと、取り込む側で見つけたそれらの文字は、
 * 途中で書き換えられたものだと分かり、元に戻せる。
 */
fun exportEffectsText(library: Library, presets: List<EffectPreset>): String {
    val refs = presets.map { CardReferences.of(probeCard(it.effect)) }
    fun ids(kind: RefKind) = refs.flatMapTo(HashSet()) { it.ids(kind) }
    val master = library.master.let { m ->
        MasterData(
            attributes = m.attributes.filter { it.id in ids(RefKind.ATTRIBUTE) },
            races = m.races.filter { it.id in ids(RefKind.RACE) },
            categories = m.categories.filter { it.id in ids(RefKind.CATEGORY) },
            counters = m.counters.filter { it.id in ids(RefKind.COUNTER) }
        )
    }
    val tokenIds = ids(RefKind.CARD)
    val tokens = library.cards.filter { it.id in tokenIds }.distinctBy { it.id }.map { NamedEntry(it.id, it.name) }
    val exchange = EffectExchange(
        file = EFFECT_FILE_MARK,
        formatVersion = CURRENT_EFFECT_FORMAT,
        appName = "CardForge",
        effects = presets,
        master = master,
        tokens = tokens
    )
    return escapeFragile(effectFileJson.encodeToString(EffectExchange.serializer(), exchange))
}

/**
 * 書き出しのファイル名。1つなら効果の名前を入れ、複数なら数を入れる。[date] は書き出した日（純粋な関数なので、時計は読まない）。
 * ファイル名に使えない文字（/ \ : * ? " < > | と制御文字）は「_」にする。
 */
fun effectExportFileName(presets: List<EffectPreset>, date: LocalDate): String {
    val day = "%04d%02d%02d".format(date.year, date.monthValue, date.dayOfMonth)
    val middle = if (presets.size == 1) {
        val safe = presets.single().name
            .map { c -> if (c in "/\\:*?\"<>|" || c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt()) '_' else c }
            .joinToString("").trim().codePointPrefix(30).trim()
        safe.ifEmpty { "1個" }
    } else "${presets.size}個"
    return "cardforge-効果-$middle-$day.json"
}

/** [presets]（ライブラリの順）を書き出す。 */
fun exportEffects(library: Library, presets: List<EffectPreset>, date: LocalDate): EffectExport =
    EffectExport(exportEffectsText(library, presets), effectExportFileName(presets, date), presets.size)

/** 引用符に似た文字。チャットのアプリが「"」をこれに置き換えることがある。 */
private val QUOTE_LIKE = charArrayOf('\u201C', '\u201D', '\u201E', '\u201F', '\u2033', '\u2036', '\uFF02')

/** 空白に似た文字。アプリが空白をこれに置き換えることがある（JSON の区切りとしては読めない）。 */
private val SPACE_LIKE = charArrayOf(
    '\u00A0', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200A',
    '\u202F', '\u205F', '\u3000'
)

/** 目に見えない文字（幅の無い空白・文字の向きの指定・行の区切り）。途中に入ると JSON として読めない。 */
private val INVISIBLE = charArrayOf(
    '\u200B', '\u200C', '\u200D', '\u200E', '\u200F', '\u2028', '\u2029', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
    '\u2060', '\u2061', '\u2062', '\u2063', '\u2064', '\u2066', '\u2067', '\u2068', '\u2069', '\uFEFF'
)

/** 書き出す文の中の、書き換えられやすい文字を \uXXXX にする。JSON の中でこれらの文字が出るのは文字列の中だけなので、全部を置き換えてよい。 */
private fun escapeFragile(text: String): String {
    if (text.none { it in QUOTE_LIKE || it in SPACE_LIKE || it in INVISIBLE }) return text
    val out = StringBuilder(text.length + 16)
    for (c in text) {
        if (c in QUOTE_LIKE || c in SPACE_LIKE || c in INVISIBLE) out.append("\\u").append("%04x".format(c.code)) else out.append(c)
    }
    return out.toString()
}

// ===========================================================================
// 文を読む
// ===========================================================================

/** 読めた効果1つ。名前は整えてある（[cleanEffectName]）。ID は手元に合わせる前のまま（無ければ null）。 */
data class IncomingEffect(
    val id: String?,
    val name: String,
    val effect: EffectText,
    /** この版が知らない欄があり、読み飛ばした（新しい版のアプリで作ったか、途中で書き換わった）。 */
    val unknownFields: Boolean = false,
    /** 名前が長すぎたので切った。 */
    val nameCut: Boolean = false
)

/** 読めた文の中身。読めなかったものは [notes] に書いてある。 */
data class EffectFile(
    val formatVersion: Int = CURRENT_EFFECT_FORMAT,
    val effects: List<IncomingEffect> = emptyList(),
    /** 文に入っていた属性など（効果が指しているかどうかは、下見で調べる）。 */
    val master: MasterData = MasterData(),
    /** 文に入っていたトークンの ID と名前。 */
    val tokens: List<NamedEntry> = emptyList(),
    val notes: List<String> = emptyList(),
    /** カードの書き出しファイル（全部の書き出し）から、保存した効果だけを読んだ。 */
    val fromCardFile: Boolean = false,
    /** 書き換わっていた引用符・空白を直して読んだ。 */
    val repaired: Boolean = false
)

/** 文の中に、保存した効果の文もカードの書き出しファイルも無かったときの答え（断る文を決める）。 */
private enum class Verdict { NOT_OURS, TOO_DEEP, DAMAGED, NO_JSON }

/** 文の中から見つけたもの（[scan]）。 */
private class Scan(
    /** 保存した効果の文（印のある JSON）。文の中の順。1回のコピーに、いくつも入っていることがある。 */
    val effects: List<JsonObject>,
    /** カードの書き出しファイル（初めの1つ）。 */
    val cards: JsonObject?,
    /** [effects] も [cards] も無いときの答え。 */
    val verdict: Verdict,
    /** 保存した効果の文の始まりに見えるのに、読めなかったものの数（途中で切れた・書き換わった）。 */
    val damagedTexts: Int,
    /** JSON として読めなかった「{」があった（引用符・空白を直せば、読める文が増えるかもしれない）。 */
    val anyDamaged: Boolean,
    /** JSON の外に、閉じる括弧だけが残っている（文の頭が切れていて、後ろ半分だけがある）。 */
    val strayClosers: Boolean,
    /** 探す回数の上限まで探しても、まだ保存した効果の文らしいものが残っている。 */
    val unread: Boolean
) {
    val found: Boolean get() = effects.isNotEmpty() || cards != null
}

/**
 * 保存した効果の文（またはファイルの中身）を読む。決して例外を投げない。
 *
 * - 前後にほかの文（挨拶・署名）があってもよい。文の中の「{」から対になる「}」までを、順に JSON として試す。
 * - 保存した効果の文がいくつも入っていれば（チャットの発言を2つまとめてコピーした、など）、全部を読んで1つにまとめ、
 *   そう知らせる。読めなかったもの（途中で切れている）があれば、それも知らせる（黙って初めの1つだけを読まない。レビュー RX-4）。
 * - 改行（CRLF も）・BOM・目に見えない文字は読み飛ばす（書き出す文には改行が無いので、途中の改行は後から入ったもの）。
 * - そのままで読めなければ、引用符に似た文字を「"」に、空白に似た文字を空白に戻してもう一度試す（[EffectFile.repaired]）。
 * - カードの書き出しファイルなら、その中の保存した効果（全部の書き出しに入っている）だけを読む。無ければ断る。
 * - 効果は1つずつ読む。この版で読めない効果（知らない種類の処理・知らない値）・大きすぎる効果・中身の無い効果は飛ばし、
 *   名前を [EffectFile.notes] に書く。知らない欄は読み飛ばして取り込み、その効果に印を付ける（[IncomingEffect.unknownFields]）。
 * - 新しい版の文（[CURRENT_EFFECT_FORMAT] より大きい版）は、読める効果だけを読み、そう知らせる。
 *
 * 失敗の [ImportReadError.message] は画面にそのまま出せる文（[EffectImportMessages]）。
 */
fun readEffectFile(text: String): Result<EffectFile> = try {
    readEffectFileOrThrow(text)
} catch (e: ImportReadError) {
    Result.failure(e)
} catch (e: Exception) {
    Result.failure(ImportReadError(EffectImportMessages.UNEXPECTED))
} catch (e: StackOverflowError) {
    Result.failure(ImportReadError(EffectImportMessages.TOO_DEEP))
}

private fun refuse(message: String): Nothing = throw ImportReadError(message)

private fun readEffectFileOrThrow(text: String): Result<EffectFile> {
    if (text.length > MAX_EFFECT_IMPORT_CHARS) refuse(EffectImportMessages.TOO_LARGE)
    // 改行・BOM・目に見えない文字を除く（JSON の区切りの改行は除いても意味が変わらない。文字列の中の改行は JSON では書けない）。
    val plain = text.filterNot { it == '\r' || it == '\n' || it in INVISIBLE }
    if (plain.isBlank()) refuse(EffectImportMessages.EMPTY)

    var scan = scan(plain)
    var repaired = false
    // 読める文が無いか、読めなかった「{」が残っているなら、引用符・空白に似た文字を戻して、もう一度探す。
    // 書き出した文では、それらの文字は \uXXXX と書いてあるので、戻しても、読めていた文は変わらない。
    if (!scan.found || (scan.effects.isNotEmpty() && scan.anyDamaged)) {
        val fixed = repairText(plain)
        if (fixed !== plain) {
            val second = scan(fixed)
            when {
                scan.found -> if (second.effects.size > scan.effects.size) {
                    scan = second
                    repaired = true
                }
                second.found -> {
                    scan = second
                    repaired = true
                }
                // 直しても読めない。2つの答えのうち、詳しい方（別の JSON → 深すぎる → 壊れている → 見つからない）を言う。
                second.verdict.ordinal < scan.verdict.ordinal -> scan = second
            }
        }
    }
    val notes = mutableListOf<String>()
    if (repaired) notes += EffectImportMessages.REPAIRED
    return when {
        scan.effects.isNotEmpty() -> Result.success(fileOfTexts(scan, notes, repaired))
        scan.cards != null -> {
            val root = scan.cards!!
            val items = root["effectPresets"] as? JsonArray
            if (items == null || items.isEmpty()) refuse(EffectImportMessages.CARD_FILE)
            notes += EffectImportMessages.FROM_CARD_FILE
            val version = (root["formatVersion"] as? JsonPrimitive)?.intOrNull ?: CURRENT_EXCHANGE_VERSION
            if (version > CURRENT_EXCHANGE_VERSION) notes += EffectImportMessages.NEWER
            val read = readEffectItems(items)
            if (read.effects.isEmpty()) refuseNoneReadable(read.skipped)
            notes += read.notes
            val master = cleanMaster(readMasterData(root["master"] as? JsonObject))
            Result.success(EffectFile(CURRENT_EFFECT_FORMAT, read.effects, master, tokensOfCards(root["cards"]), notes, true, repaired))
        }
        else -> when (scan.verdict) {
            // 読めた JSON が CardForge のものでなくても、文に保存した効果の印の文字があるか、JSON の外に閉じる括弧だけが
            // 残っているなら、それは保存した効果の文のかけら（頭が切れて、後ろ半分だけが貼られた）。「CardForge の文では
            // ありません」と言うと、本物の文を貼った人には嘘になり、次の手も分からない。コピーのし直しを勧める。
            Verdict.NOT_OURS ->
                refuse(if (scan.strayClosers || plain.contains(EFFECT_FILE_MARK)) EffectImportMessages.DAMAGED else EffectImportMessages.NOT_OURS)
            Verdict.TOO_DEEP -> refuse(EffectImportMessages.TOO_DEEP)
            Verdict.DAMAGED -> refuse(EffectImportMessages.DAMAGED)
            Verdict.NO_JSON -> refuse(EffectImportMessages.NO_JSON)
        }
    }
}

/** 読める効果が1つも無かったときの断りの文：なぜ読めなかったか（効果の名前つき）と、次にすること。 */
private fun refuseNoneReadable(skipped: SkippedEffects): Nothing {
    val next = if (skipped.unreadable.isNotEmpty()) EffectImportMessages.NONE_READABLE_NEWER else EffectImportMessages.NONE_READABLE_ASK
    refuse((listOf(EffectImportMessages.NONE_READABLE) + skipped.notes(anyRead = false) + next).joinToString("\n"))
}

/** 1つの保存した効果の文から読めたもの。 */
private class TextPart(val effects: List<IncomingEffect>, val master: MasterData, val tokens: List<NamedEntry>)

/**
 * 見つけた保存した効果の文（1つ以上）を読んで、1つの [EffectFile] にする。
 * 効果の数の上限（[MAX_EFFECTS_PER_FILE]）は、全部の文を合わせた数に掛ける。
 */
private fun fileOfTexts(scan: Scan, notes: MutableList<String>, repaired: Boolean): EffectFile {
    val parts = mutableListOf<TextPart>()
    var version = CURRENT_EFFECT_FORMAT
    var skipped = SkippedEffects()
    var anyItems = false
    var room = MAX_EFFECTS_PER_FILE
    scan.effects.forEach { root ->
        (root["formatVersion"] as? JsonPrimitive)?.intOrNull?.let { if (it > version) version = it }
        val items = root["effects"] as? JsonArray ?: return@forEach
        if (items.isNotEmpty()) anyItems = true
        val read = readEffectItems(items, room)
        room -= read.effects.size
        skipped += read.skipped
        parts += TextPart(read.effects, cleanMaster(readMasterData(root["master"] as? JsonObject)), readTokens(root["tokens"]))
    }
    val (merged, folded) = mergeParts(parts)
    skipped += SkippedEffects(duplicated = folded)
    if (merged.effects.isEmpty()) {
        if (!anyItems) refuse(EffectImportMessages.NO_EFFECTS)
        refuseNoneReadable(skipped)
    }
    if (version > CURRENT_EFFECT_FORMAT) notes += EffectImportMessages.NEWER
    if (scan.effects.size > 1) notes += EffectImportMessages.severalTexts(scan.effects.size)
    if (scan.damagedTexts > 0) notes += EffectImportMessages.damagedTexts(scan.damagedTexts)
    if (scan.unread) notes += EffectImportMessages.TOO_MANY_TEXTS
    if (scan.cards?.let { "cards" in it || "decks" in it } == true) notes += EffectImportMessages.CARD_FILE_NOT_READ
    notes += skipped.notes(anyRead = true)
    return EffectFile(version, merged.effects, merged.master, merged.tokens, notes, false, repaired)
}

/**
 * いくつかの文から読めたものを、1つにまとめる。まとめたものと、文をまたいで重なっていて1つにした効果の数を返す。
 *
 * 属性など・トークンは ID で持っているので、2つの文で同じ ID が別の名前を指していると（別の人の文・名前を変える前と後の
 * 文）、そのまま合わせると、片方の効果がもう片方の名前の項目を指してしまう。そのときは、後の文の ID を新しい ID に替え、
 * その文の効果の中の参照も貼り替える（手元との突き合わせは名前でするので、ID は何でもよい）。
 * 同じ名前で同じ中身の効果は、1つの文の中と同じく、1つにまとめる。
 */
private fun mergeParts(parts: List<TextPart>): Pair<TextPart, Int> {
    if (parts.size == 1) return parts[0] to 0
    val master = MasterKind.entries.associateWith { LinkedHashMap<String, NamedEntry>() }
    val tokens = LinkedHashMap<String, NamedEntry>()
    val effects = mutableListOf<IncomingEffect>()
    val seen = HashSet<Pair<String, EffectText>>()
    var folded = 0
    parts.forEach { part ->
        val mapping = RefKind.entries.associateWith { mutableMapOf<String, String>() }
        fun take(taken: MutableMap<String, NamedEntry>, entries: List<NamedEntry>, kind: RefKind) {
            entries.forEach { entry ->
                val earlier = taken[entry.id]
                when {
                    earlier == null -> taken[entry.id] = entry
                    earlier.name == entry.name -> Unit                 // 同じ項目（同じ人の、同じ頃の文）
                    else -> {
                        val moved = entry.copy(id = newId())
                        mapping.getValue(kind)[entry.id] = moved.id
                        taken[moved.id] = moved
                    }
                }
            }
        }
        take(master.getValue(MasterKind.ATTRIBUTE), part.master.attributes, RefKind.ATTRIBUTE)
        take(master.getValue(MasterKind.RACE), part.master.races, RefKind.RACE)
        take(master.getValue(MasterKind.CATEGORY), part.master.categories, RefKind.CATEGORY)
        take(master.getValue(MasterKind.COUNTER), part.master.counters, RefKind.COUNTER)
        take(tokens, part.tokens, RefKind.CARD)
        val remap = mapping.values.any { it.isNotEmpty() }
        part.effects.forEach { item ->
            val effect = if (remap) CardReferences.remapByKind(probeCard(item.effect), mapping).effect ?: item.effect else item.effect
            if (seen.add(item.name to effect)) effects += if (effect === item.effect) item else item.copy(effect = effect)
            else folded++
        }
    }
    val merged = MasterData(
        attributes = master.getValue(MasterKind.ATTRIBUTE).values.toList(),
        races = master.getValue(MasterKind.RACE).values.toList(),
        categories = master.getValue(MasterKind.CATEGORY).values.toList(),
        counters = master.getValue(MasterKind.COUNTER).values.toList()
    )
    return TextPart(effects, merged, tokens.values.toList()) to folded
}

/** 引用符・空白に似た文字を戻し、目に見えない文字を除いた文。 */
private fun repairText(text: String): String {
    if (text.none { it in QUOTE_LIKE || it in SPACE_LIKE }) return text
    val out = StringBuilder(text.length)
    for (c in text) {
        when (c) {
            in QUOTE_LIKE -> out.append('"')
            in SPACE_LIKE -> out.append(' ')
            else -> out.append(c)
        }
    }
    return out.toString()
}

/**
 * 保存した効果の文の始まり（{"file":"cardforge-effects" …）。引用符・空白が書き換わっていても当てはまるように、
 * 引用符の所は何の1文字でもよく、空白は似た文字も数える。読めなかった「{」が、保存した効果の文だったかを見分ける。
 */
private val EFFECT_TEXT_HEAD = Regex(
    "^\\{[\\s\u00A0\u2000-\u200A\u202F\u205F\u3000]*.?file.?[\\s\u00A0\u2000-\u200A\u202F\u205F\u3000]*:" +
        "[\\s\u00A0\u2000-\u200A\u202F\u205F\u3000]*.?" + Regex.escape(EFFECT_FILE_MARK)
)

private fun looksLikeEffectText(text: String, start: Int): Boolean =
    EFFECT_TEXT_HEAD.containsMatchIn(text.substring(start, minOf(text.length, start + 80)))

/**
 * [from] から [until] まで（JSON の外）に、対になる開く括弧の無い閉じる括弧があるか。「{」はどれも JSON の候補として
 * 試すので、ここに「}」があれば、開く方が切れて無い。「]」は、同じ区間の「[」と対になっていなければ、同じ。
 */
private fun hasStrayCloser(text: String, from: Int, until: Int): Boolean {
    var open = 0
    for (i in from until until) {
        when (text[i]) {
            '[' -> open++
            ']' -> if (open == 0) return true else open--
            '}' -> return true
        }
    }
    return false
}

/**
 * 文の中から、保存した効果の文（全部）とカードの書き出しファイル（初めの1つ）を探す。
 * 「{」を試す回数は [MAX_CANDIDATES] まで（読めた JSON は、中の「{」を試さずに飛ばす）。
 */
private fun scan(text: String): Scan {
    val effects = mutableListOf<JsonObject>()
    var cards: JsonObject? = null
    var best = Verdict.NO_JSON
    var from = 0
    var tried = 0
    // 読めなかった「{」〜「}」の終わり。その中で見つかった別の JSON は、壊れた文の一部なので「別の JSON」とは言わない。
    var damagedUntil = -1
    var damagedTexts = 0
    var anyDamaged = false
    var stray = false
    // 深すぎる「{」のあとは、どこまでがその JSON か分からないので、外に残った括弧は数えない。
    var watchStray = true
    while (tried < MAX_CANDIDATES) {
        val start = text.indexOf('{', from)
        if (watchStray && !stray) stray = hasStrayCloser(text, maxOf(from, damagedUntil), if (start < 0) text.length else start)
        if (start < 0) break
        tried++
        val (end, deepest) = matchObject(text, start)
        if (deepest > MAX_TEXT_DEPTH) {
            if (best == Verdict.NO_JSON || best == Verdict.DAMAGED) best = Verdict.TOO_DEEP
            watchStray = false
            from = start + 1
            continue
        }
        val root = if (end < 0) null else runCatching { Json.parseToJsonElement(text.substring(start, end)) }.getOrNull() as? JsonObject
        if (root == null) {
            if (best == Verdict.NO_JSON) best = Verdict.DAMAGED
            anyDamaged = true
            // 壊れた文の中の「{」は、その文の一部。外側の「{」だけを、保存した効果の文だったかどうか見る。
            if (start >= damagedUntil && looksLikeEffectText(text, start)) damagedTexts++
            damagedUntil = if (end < 0) text.length else maxOf(damagedUntil, end)
            from = start + 1
            continue
        }
        val mark = (root["file"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        when {
            mark == EFFECT_FILE_MARK -> effects += root
            mark == null && listOf("cards", "decks", "master", "effectPresets").any { it in root } -> if (cards == null) cards = root
            // 読めたが別の JSON。
            else -> if (start >= damagedUntil) best = Verdict.NOT_OURS
        }
        // 読めた JSON の中の「{」は、その JSON の一部なので試さない。
        from = end
    }
    val unread = tried >= MAX_CANDIDATES && effects.isNotEmpty() && text.indexOf(EFFECT_FILE_MARK, from) >= 0
    return Scan(effects, cards, best, damagedTexts, anyDamaged, stray, unread)
}

/**
 * [start] の「{」と対になる「}」の次の位置と、その間の入れ子のいちばん深いところ。閉じていなければ位置は -1。
 * 深さが [MAX_TEXT_DEPTH] を超えたら、そこで数えるのをやめる（JSON として読む前に断るため）。
 */
private fun matchObject(text: String, start: Int): Pair<Int, Int> {
    var depth = 0
    var deepest = 0
    var inString = false
    var escaped = false
    var i = start
    while (i < text.length) {
        val c = text[i]
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
        } else when (c) {
            '"' -> inString = true
            '{', '[' -> {
                depth++
                if (depth > deepest) {
                    deepest = depth
                    if (deepest > MAX_TEXT_DEPTH) return -1 to deepest
                }
            }
            '}', ']' -> {
                depth--
                if (depth == 0) return i + 1 to deepest
                if (depth < 0) return -1 to deepest
            }
        }
        i++
    }
    return -1 to deepest
}

/**
 * 読まずに飛ばした効果。[notes] で知らせの文にする。いくつかの文を読んだときは、足し合わせてから文にする
 * （同じ知らせが、文の数だけ並ばないように）。
 */
internal data class SkippedEffects(
    /** この版では読めない効果の名前（知らない種類の処理・知らない値・形が違う）。 */
    val unreadable: List<String> = emptyList(),
    /** 大きすぎるか、入れ子が深すぎる効果の名前。 */
    val oversized: List<String> = emptyList(),
    /** 処理の無い効果の名前。 */
    val empty: List<String> = emptyList(),
    /** 同じ名前で同じ中身なので、1つにまとめた数。 */
    val duplicated: Int = 0,
    /** 数の上限を超えたので、読まなかった数。 */
    val overLimit: Int = 0
) {
    operator fun plus(other: SkippedEffects) = SkippedEffects(
        unreadable + other.unreadable, oversized + other.oversized, empty + other.empty,
        duplicated + other.duplicated, overLimit + other.overLimit
    )

    /**
     * 知らせの文。[anyRead] は、ほかに取り込むものがあるか。無いとき（何も取り込めずに断るとき）は、
     * 「それ以外を取り込みます」とは言わない（レビュー RX-6: 断りの文の中で、取り込むと言っていた）。
     */
    fun notes(anyRead: Boolean): List<String> {
        val notes = mutableListOf<String>()
        if (unreadable.isNotEmpty()) {
            notes += "この版では読めない効果が${unreadable.size}個ありました（${quotedNames(unreadable)}）。" +
                "新しい版のアプリで作ったか、文が途中で書き換わっています。" + if (anyRead) "それ以外を取り込みます。" else ""
        }
        if (oversized.isNotEmpty()) {
            notes += "大きすぎるか、入れ子が深すぎる効果が${oversized.size}個ありました（${quotedNames(oversized)}）。この効果は取り込みません。"
        }
        if (empty.isNotEmpty()) {
            notes += "処理の無い効果が${empty.size}個ありました（${quotedNames(empty)}）。この効果は取り込みません。"
        }
        if (duplicated > 0) notes += "同じ効果が重ねて入っていたので、${duplicated}個分は1つにまとめました。"
        if (overLimit > 0) {
            notes += "効果が多すぎるので、初めの${MAX_EFFECTS_PER_FILE}個だけを読みました（残りの${overLimit}個は読んでいません）。" +
                "残りは、分けて書き出してから取り込んでください。"
        }
        return notes
    }
}

/** 読めた効果の並びと、読まずに飛ばしたもの。 */
internal class EffectItemsRead(val effects: List<IncomingEffect>, val skipped: SkippedEffects) {
    /** 読まずに飛ばしたものの知らせ（ほかに取り込むものがあるときの文。カードの取り込みは、効果が読めなくてもカードを取り込む）。 */
    val notes: List<String> get() = skipped.notes(anyRead = true)
}

/**
 * 効果の並び（文の "effects"、カードの書き出しファイルの "effectPresets"）を1つずつ読む。決して例外を投げない。
 * 読めないもの・大きすぎるもの・中身の無いものは飛ばし、名前を残す。同じ名前で同じ中身のものは1つにまとめる。
 * 読むのは [limit] 個まで（いくつかの文を読むときは、残りの数を渡す）。
 */
internal fun readEffectItems(items: JsonArray, limit: Int = MAX_EFFECTS_PER_FILE): EffectItemsRead {
    val effects = mutableListOf<IncomingEffect>()
    val unreadable = mutableListOf<String>()
    val oversized = mutableListOf<String>()
    val empty = mutableListOf<String>()
    var duplicated = 0
    var overLimit = 0
    val seen = HashSet<Pair<String, EffectText>>()
    for (item in items) {
        if (effects.size >= limit) {
            overLimit++
            continue
        }
        val obj = item as? JsonObject
        if (obj == null) {
            unreadable += "名前の読めない効果"
            continue
        }
        val rawName = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val name = cleanEffectName(rawName)
        val body = obj["effect"] as? JsonObject
        if (body == null) {
            unreadable += name.name
            continue
        }
        // 深すぎる・大きすぎる効果は読まない（読めても、文の組み立て・確かめ・デュエルが入れ子を順にたどる）。
        if (depthOf(obj, MAX_CARD_DEPTH) > MAX_CARD_DEPTH || sizeOf(body, MAX_EFFECT_SIZE) > MAX_EFFECT_SIZE) {
            oversized += name.name
            continue
        }
        val effect = runCatching { effectReadJson.decodeFromJsonElement(EffectText.serializer(), body) }.getOrNull()
        if (effect == null) {
            unreadable += name.name
            continue
        }
        if (effect.isEmpty) {
            empty += name.name
            continue
        }
        if (!seen.add(name.name to effect)) {
            duplicated++
            continue
        }
        val unknown = runCatching { effectStrictJson.decodeFromJsonElement(EffectText.serializer(), body) }.isFailure
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() && it.length <= 100 && it.none { c -> c.isISOControl() } }
        effects += IncomingEffect(id, name.name, effect, unknownFields = unknown, nameCut = name.cut)
    }
    return EffectItemsRead(effects, SkippedEffects(unreadable, oversized, empty, duplicated, overLimit))
}

/** JSON の大きさ（要素の数と、文字列の長さの合計）。再帰しない。[limit] を超えたら数えるのをやめる。 */
private fun sizeOf(element: JsonElement, limit: Int): Int {
    var size = 0
    val stack = ArrayDeque<JsonElement>()
    stack.addLast(element)
    while (stack.isNotEmpty()) {
        val e = stack.removeLast()
        size++
        when (e) {
            is JsonObject -> e.forEach { (key, value) -> size += key.length; stack.addLast(value) }
            is JsonArray -> e.forEach { stack.addLast(it) }
            is JsonPrimitive -> size += e.content.length
        }
        if (size > limit) return size
    }
    return size
}

/** 整えた名前と、長すぎて切ったか。 */
internal data class CleanName(val name: String, val cut: Boolean)

/** 名前の無い効果に付ける名前。 */
const val UNNAMED_EFFECT = "名前の無い効果"

/**
 * よその文から来た名前を整える。改行・タブなどは空白に、目に見えない文字（文字の向きの指定など）は除き、
 * 続いた空白は1つにまとめ、前後の空白（全角も）を除き、[MAX_EFFECT_NAME_LENGTH] 文字で切る。空なら [UNNAMED_EFFECT]。
 */
internal fun cleanEffectName(raw: String?, fallback: String = UNNAMED_EFFECT): CleanName {
    if (raw == null) return CleanName(fallback, false)
    val out = StringBuilder(minOf(raw.length, MAX_EFFECT_NAME_LENGTH * 4))
    var i = 0
    // 長い名前は、上限の数倍を見たところでやめる（何万文字の名前でも、全部はたどらない）。
    val stop = minOf(raw.length, MAX_EFFECT_NAME_LENGTH * 8)
    while (i < stop) {
        val cp = raw.codePointAt(i)
        i += Character.charCount(cp)
        when (Character.getType(cp)) {
            Character.CONTROL.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> out.append(' ')
            Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt(), Character.PRIVATE_USE.toInt() -> Unit
            else -> out.appendCodePoint(cp)
        }
    }
    val collapsed = out.toString().replace(Regex(" {2,}"), " ").trim { it.isWhitespace() || it == '　' }
    val cut = collapsed.codePointCount(0, collapsed.length) > MAX_EFFECT_NAME_LENGTH || stop < raw.length
    val name = collapsed.codePointPrefix(MAX_EFFECT_NAME_LENGTH).trim { it.isWhitespace() || it == '　' }
    return CleanName(name.ifEmpty { fallback }, cut && name.isNotEmpty())
}

/** 先頭から [n] 文字（サロゲートの組は1文字に数え、途中で切らない）。 */
private fun String.codePointPrefix(n: Int): String =
    if (codePointCount(0, length) <= n) this else substring(0, offsetByCodePoints(0, n))

/** 文の属性などの名前を整える（よその文から来る名前なので、効果の名前と同じく）。 */
private fun cleanMaster(master: MasterData): MasterData {
    fun clean(list: List<NamedEntry>) = list.map { it.copy(name = cleanEffectName(it.name, "名前の無い項目").name) }
    return MasterData(clean(master.attributes), clean(master.races), clean(master.categories), clean(master.counters))
}

private fun readTokens(element: JsonElement?): List<NamedEntry> =
    (element as? JsonArray)?.mapNotNull { item ->
        runCatching { effectReadJson.decodeFromJsonElement(NamedEntry.serializer(), item) }.getOrNull()
    }.orEmpty().distinctBy { it.id }.map { it.copy(name = cleanEffectName(it.name, "トークン").name) }

/** カードの書き出しファイルのカードの ID と名前（トークンだけ）。全部を読まずに、欄だけを見る。 */
private fun tokensOfCards(element: JsonElement?): List<NamedEntry> =
    (element as? JsonArray)?.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val token = (obj["isToken"] as? JsonPrimitive)?.content == "true"
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (token && id != null && name != null) NamedEntry(id, cleanEffectName(name, "トークン").name) else null
    }.orEmpty().distinctBy { it.id }

/** 「A」「B」「C」ほか2個 のように、長くならないように並べる。 */
private fun quotedNames(names: List<String>, max: Int = 3): String =
    names.take(max).joinToString("") { "「$it」" } + if (names.size > max) "ほか${names.size - max}個" else ""

// ===========================================================================
// 下見
// ===========================================================================

/** 効果だけを持つ、確かめ・参照集めのためのカード。 */
private const val PROBE_ID = "cardforge-effect-probe"

private fun probeCard(effect: EffectText, kind: CardKind = CardKind.SPELL, name: String = ""): CardDef =
    CardDef(id = PROBE_ID, name = name, kind = kind, effect = effect)

/**
 * 確かめ（validateCard）が、この効果について言うこと1つ。[kinds] はそれが出るカードの種類（3つとも出るなら、効果そのものの問題）。
 */
data class EffectCheck(
    val issue: CardIssue,
    val kinds: List<CardKind>
) {
    /** 保存できない問題か（この効果のままでは、カードを保存できない）。 */
    val blocking: Boolean get() = issue.blocksSaving

    /** 画面に出す1行。例: 「効果①・【効果】の1つ目：…」「モンスターのカードでは、効果①・【条件】：…」 */
    val text: String
        get() = if (kinds.size == CardKind.entries.size) issue.text
        else kinds.joinToString("・") { it.label } + "のカードでは、" + issue.text
}

/** 「効果を追加」で足すと働かなくなるカードの種類と、その理由（PresetAppend の issueAfterAppending）。 */
data class AppendProblem(val kind: CardKind, val issue: CardIssue) {
    /** 例: 「モンスターのカードには足せません（効果①・発動タイプ：…）」 */
    val text: String get() = "${kind.label}のカードには足せません（${issue.text}）"
}

/** 取り込む効果1つと、手元との関係。 */
data class EffectImport(
    /** 文の中の順番（0 始まり）。扱いを選ぶときの鍵（[EffectImportChoices]）。 */
    val index: Int,
    /** 取り込む形。属性などの ID は手元のものに貼り替え、名前は整え、ID は手元と重ならないものにしてある。 */
    val incoming: EffectPreset,
    val status: ImportStatus,
    /**
     * [ImportStatus.SAME] なら中身の同じ手元の効果（名前の同じものを先に選ぶ）。
     * [ImportStatus.CONFLICT] なら名前の同じ（全角半角・大文字小文字の違いは同じに見る）手元の効果。NEW なら null。
     */
    val existing: EffectPreset?,
    /** 確かめ（CardValidation）が言うこと。保存できない問題が先。 */
    val checks: List<EffectCheck> = emptyList(),
    /** 「効果を追加」で足すと働かなくなるカードの種類（PresetAppend）。 */
    val appendProblems: List<AppendProblem> = emptyList(),
    /** この効果についての知らせ（知らない欄を読み飛ばした、名前を切った、トークンが無い、など）。 */
    val notes: List<String> = emptyList(),
    /** この版の知らない欄があった（[IncomingEffect.unknownFields]）。 */
    val unknownFields: Boolean = false
) {
    /** 「効果を追加」で足せるカードの種類。 */
    val usableOn: List<CardKind> get() = CardKind.entries.filter { kind -> appendProblems.none { it.kind == kind } }

    /** 一覧に出す、手元との関係の1文。 */
    val statusText: String
        get() = when (status) {
            ImportStatus.NEW -> "新しい効果です"
            ImportStatus.SAME ->
                if (existing?.name == incoming.name) "手元にまったく同じ効果があります"
                else "同じ中身の効果を「${existing?.name}」という名前で持っています"
            ImportStatus.CONFLICT -> "同じ名前の「${existing?.name}」は、中身が違います"
        }

    /** 何もしないときの扱い（[EffectImportChoices] で選んでいないとき）。 */
    fun defaultChoice(conflictDefault: ConflictChoice): ConflictChoice = when (status) {
        ImportStatus.NEW -> ConflictChoice.KEEP_BOTH
        ImportStatus.SAME -> ConflictChoice.SKIP
        ImportStatus.CONFLICT -> conflictDefault
    }
}

/** 保存した効果の取り込みの下見。[planEffectImport] で作る。[base] は下見をしたときのライブラリ。 */
data class EffectImportPlan(
    val base: Library,
    val file: EffectFile,
    val effects: List<EffectImport>,
    /** 効果が指している属性などを、手元の何に対応させるか（足すものは [MasterImport.addedAs]）。 */
    val master: List<MasterImport>,
    /** 文を読んだときの知らせと、取り込むと困ること（ファイルにも手元にも無い属性などを指している、など）。 */
    val notes: List<String>
) {
    val newEffects: List<EffectImport> get() = effects.filter { it.status == ImportStatus.NEW }
    val sameEffects: List<EffectImport> get() = effects.filter { it.status == ImportStatus.SAME }
    val conflictEffects: List<EffectImport> get() = effects.filter { it.status == ImportStatus.CONFLICT }

    /** 取り込んだ後の属性など（手元のものに、足すものを加えたもの）。効果の文を組み立てるときの名前の引き先。 */
    val masterAfter: MasterData get() = base.master.plusAdded(master)

    /** 下見の1行まとめ。例: 「新しい効果3個・同じ名前で中身の違う効果1個・同じなので飛ばす効果2個・新しい属性・種族など1個」 */
    val summary: String
        get() {
            val parts = mutableListOf<String>()
            if (newEffects.isNotEmpty()) parts += "新しい効果${newEffects.size}個"
            if (conflictEffects.isNotEmpty()) parts += "同じ名前で中身の違う効果${conflictEffects.size}個"
            if (sameEffects.isNotEmpty()) parts += "同じなので飛ばす効果${sameEffects.size}個"
            val added = master.count { it.addedAs != null }
            if (added > 0) parts += "新しい属性・種族など${added}個"
            return parts.joinToString("・")
        }

    /** 既定の扱いのままでは、何も変わらないか（全部が手元と同じ）。 */
    val changesNothing: Boolean get() = effects.all { it.status == ImportStatus.SAME }

    /**
     * [item] の効果を、[kind] のカードに付けたときの文（下見の画面で中身を見せる）。取り込んだ後の名前で組み立てる。
     * 例: `plan.render(item, CardKind.SPELL)`
     */
    fun render(item: EffectImport, kind: CardKind): String =
        com.cardforge.text.EffectTextRenderer.renderGenerated(probeCard(item.incoming.effect, kind, item.incoming.name), masterAfter)
}

/**
 * 文 [file] の効果を [library] に取り込むと何が起きるかを調べる。何も書かない。
 *
 * - 属性・種族・カテゴリ・カウンターは、効果が指しているものだけを、カードの取り込みと同じ決まり（[planMasterMerge]）で
 *   手元のものに突き合わせる。手元に無いものは足す。
 * - 出すトークンは、名前の同じ手元のトークンを使う（[sameMasterName] の決まりで比べる）。無ければそう知らせる。
 * - 手元との関係: 中身（貼り替えた後の効果）が同じ効果があれば SAME、名前の同じ効果があれば CONFLICT、どちらも無ければ NEW。
 * - 1つずつ、手で作った効果と同じ確かめ（validateCard と issueAfterAppending）をし、その結果を持たせる。
 */
fun planEffectImport(library: Library, file: EffectFile): EffectImportPlan {
    // --- 属性など（効果が指しているものだけ）---
    val refs = file.effects.map { CardReferences.of(probeCard(it.effect)) }
    fun wanted(kind: RefKind) = refs.flatMapTo(HashSet()) { it.ids(kind) }
    val fileMaster = file.master.let { m ->
        MasterData(
            attributes = m.attributes.filter { it.id in wanted(RefKind.ATTRIBUTE) },
            races = m.races.filter { it.id in wanted(RefKind.RACE) },
            categories = m.categories.filter { it.id in wanted(RefKind.CATEGORY) },
            counters = m.counters.filter { it.id in wanted(RefKind.COUNTER) }
        )
    }
    val masterMerge = planMasterMerge(library.master, fileMaster)
    val masterAfter = library.master.plusAdded(masterMerge.entries)

    // --- トークン ---
    val localTokens = library.cards.filter { it.isToken }
    val fileTokens = file.tokens.associateBy { it.id }
    val tokenMapping = mutableMapOf<String, String>()
    val tokenNotes = mutableMapOf<String, String>()
    wanted(RefKind.CARD).forEach { id ->
        val name = fileTokens[id]?.name
        val match = name?.let { n -> localTokens.firstOrNull { it.name == n } ?: localTokens.firstOrNull { sameMasterName(it.name, n) } }
        val here = library.card(id)
        when {
            match != null -> {
                if (match.id != id) tokenMapping[id] = match.id
                if (match.name != name) tokenNotes[id] = "出すトークンは、名前の同じ手元の「${match.name}」を使います。"
            }
            here != null && here.isToken && name == null -> Unit   // 手元の同じトークン（名前の分からない文でも、ID が同じ）
            else -> {
                // 手元に同じ ID の別のカードがあると、そのカードを出すことになるので、どれも指さない ID にする。
                if (here != null) tokenMapping[id] = newId()
                tokenNotes[id] = (if (name != null) "出すトークン「$name」が" else "出すトークンが") +
                    "手元にありません。カードに足したあと、出すトークンを選び直してください。"
            }
        }
    }
    val byKind = masterMerge.byKind + (RefKind.CARD to tokenMapping)
    val effects = planEffects(library, file.effects, byKind, masterAfter) { incoming ->
        CardReferences.of(probeCard(incoming.effect)).cards.mapNotNull { tokenNotes[it] }.distinct()
    }

    // --- 取り込むと困ること ---
    val notes = file.notes.toMutableList()
    val known = MasterKind.entries.associateWith { kind -> masterAfter.entries(kind).mapTo(HashSet()) { it.id } }
    val missing = MissingEntries(known)
    effects.forEach { item ->
        if (item.status != ImportStatus.SAME) {
            val probe = probeCard(item.incoming.effect, name = item.incoming.name)
            missing.add(probe, CardReferences.of(probe))
        }
    }
    notes += missing.notes()
    return EffectImportPlan(library, file, effects, masterMerge.entries, notes)
}

/**
 * 読めた効果を貼り替えて、手元と突き合わせ、確かめる。カードの取り込み（全部の書き出しに入っている保存した効果）も使う。
 * [byKind] はファイルの ID → 手元の ID、[masterAfter] は取り込んだ後の属性など、[extraNotes] は効果ごとに足す知らせ。
 */
internal fun planEffects(
    library: Library,
    incoming: List<IncomingEffect>,
    byKind: Map<RefKind, Map<String, String>>,
    masterAfter: MasterData,
    extraNotes: (IncomingEffect) -> List<String> = { emptyList() }
): List<EffectImport> {
    val checkLibrary = library.copy(master = masterAfter)
    val local = library.effectPresets
    val byEffect = HashMap<EffectText, MutableList<EffectPreset>>()
    local.forEach { byEffect.getOrPut(it.effect) { mutableListOf() } += it }
    val usedIds = local.mapTo(HashSet()) { it.id }
    return incoming.mapIndexed { index, item ->
        val effect = CardReferences.remapByKind(probeCard(item.effect), byKind).effect ?: item.effect
        val id = item.id?.takeIf { it !in usedIds } ?: newId()
        usedIds += id
        val preset = EffectPreset(id, item.name, effect)
        val equal = byEffect[effect].orEmpty()
        val (status, existing) = when {
            equal.isNotEmpty() -> ImportStatus.SAME to (equal.firstOrNull { it.name == item.name } ?: equal.first())
            else -> {
                val sameName = local.firstOrNull { it.name == item.name } ?: local.firstOrNull { sameMasterName(it.name, item.name) }
                if (sameName != null) ImportStatus.CONFLICT to sameName else ImportStatus.NEW to null
            }
        }
        val notes = buildList {
            if (item.unknownFields) {
                add("この版のアプリが知らない指定が入っていたので、その指定を除いて読みました。作った人の思ったとおりに動かないことがあります。")
            }
            if (item.nameCut) add("名前が長すぎるので、初めの${MAX_EFFECT_NAME_LENGTH}文字にしました。")
            addAll(extraNotes(item))
        }
        val (checks, append) = checkEffect(preset, masterAfter, checkLibrary)
        EffectImport(index, preset, status, existing, checks, append, notes, item.unknownFields)
    }
}

/**
 * 効果 [preset] を、手で作った効果と同じように確かめる。
 * 3つのカードの種類それぞれで、その効果だけを持つカードを validateCard で確かめ（効果の欄の問題だけを集め、
 * 同じ問題は1つにまとめて種類を並べる）、何も無いカードに「効果を追加」で足したときの問題を issueAfterAppending で調べる。
 */
internal fun checkEffect(preset: EffectPreset, master: MasterData, library: Library): Pair<List<EffectCheck>, List<AppendProblem>> {
    val found = LinkedHashMap<CardIssue, MutableList<CardKind>>()
    val append = mutableListOf<AppendProblem>()
    CardKind.entries.forEach { kind ->
        val probe = probeCard(preset.effect, kind, preset.name)
        validateCard(probe, master, library)
            .filter { it.target !is IssueTarget.Field || (it.target as IssueTarget.Field).field == CardField.EFFECT }
            .forEach { found.getOrPut(it) { mutableListOf() } += kind }
        probeCard(EffectText(), kind, preset.name).issueAfterAppending(preset.effect, master, library)
            ?.let { append += AppendProblem(kind, it) }
    }
    val checks = found.map { (issue, kinds) -> EffectCheck(issue, kinds) }.sortedBy { if (it.blocking) 0 else 1 }
    return checks to append
}

// ===========================================================================
// 取り込む
// ===========================================================================

/**
 * どの効果を、どう取り込むか。鍵は [EffectImport.index]。
 *
 * - [selected] は取り込む効果の番号（null なら全部）。選ばれていない効果は飛ばす。
 * - [choices] で1つずつ選べる。選んでいなければ: 新しい効果は足す、同じ効果は飛ばす、同じ名前で中身の違う効果は [conflictDefault]。
 * - [conflictDefault] の既定は「両方残す」（よその人の効果で、手元の効果を黙って置き換えない。取り込みは元に戻せる）。
 *
 * 扱いの意味: 上書き = 手元の効果（[EffectImport.existing]）を、同じ場所・同じ ID のまま、取り込む名前と中身にする。
 * 両方残す = 手元の効果は残し、取り込む効果を重ならない名前（「名前（2）」）で足す。飛ばす = 何もしない。
 * 新しい効果は、上書きでも両方残すでも、そのまま足す。
 */
data class EffectImportChoices(
    val selected: Set<Int>? = null,
    val choices: Map<Int, ConflictChoice> = emptyMap(),
    val conflictDefault: ConflictChoice = ConflictChoice.KEEP_BOTH
) {
    fun isSelected(index: Int): Boolean = selected == null || index in selected

    /** [item] の扱い（選ばれていなければ飛ばす）。 */
    fun forItem(item: EffectImport): ConflictChoice =
        if (!isSelected(item.index)) ConflictChoice.SKIP else choices[item.index] ?: item.defaultChoice(conflictDefault)

    /** [index] の効果の扱いを選ぶ。例: `choices = choices.with(item.index, ConflictChoice.OVERWRITE)` */
    fun with(index: Int, choice: ConflictChoice): EffectImportChoices = copy(choices = choices + (index to choice))

    /** 同じ名前で中身の違う効果を、全部 [choice] にする（まとめての選択。1つずつ選んだものも取り消す）。 */
    fun withAllConflicts(choice: ConflictChoice): EffectImportChoices = copy(choices = emptyMap(), conflictDefault = choice)
}

/** 取り込みの結果。[message] は知らせにそのまま出せる文で、「元に戻す」の文にも使う。 */
data class EffectImportResult(
    val added: Int = 0,
    val overwritten: Int = 0,
    val keptBoth: Int = 0,
    val skipped: Int = 0,
    val addedMasterEntries: Int = 0,
    /** 取り込もうとした効果が、全部手元と同じだった。 */
    val allSame: Boolean = false
) {
    val changedLibrary: Boolean get() = added + overwritten + keptBoth + addedMasterEntries > 0

    /** 例: 「保存した効果を取り込みました：新しい効果3個・上書きした効果1個。」 */
    val message: String
        get() {
            val parts = mutableListOf<String>()
            if (added > 0) parts += "新しい効果${added}個"
            if (overwritten > 0) parts += "上書きした効果${overwritten}個"
            if (keptBoth > 0) parts += "別の名前で足した効果${keptBoth}個"
            if (addedMasterEntries > 0) parts += "新しい属性・種族など${addedMasterEntries}個"
            return when {
                parts.isNotEmpty() -> "保存した効果を取り込みました：" + parts.joinToString("・") + "。"
                allSame -> "手元とまったく同じ効果だったので、何も変わりませんでした。"
                else -> "何も取り込みませんでした。"
            }
        }

    /** 取り込んだ後の知らせ。[saved] は `repository.awaitSaved()` の答え（カードの取り込みの reportAfterSave と同じ考え方）。 */
    fun reportAfterSave(saved: Boolean): String = when {
        saved -> message
        changedLibrary -> "取り込みましたが、" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
        else -> "何も変わりませんでしたが、前の変更が" + SaveMessages.NOT_SAVED + SaveMessages.IMPORT_AGAIN
    }
}

/** 保存した効果の並びを、選んだ扱いで変えた結果。 */
internal class PresetMerge(
    val presets: List<EffectPreset>,
    val added: Int,
    val overwritten: Int,
    val keptBoth: Int,
    val skipped: Int,
    /** 足した・上書きした効果（取り込んだ後の形）。 */
    val imported: List<EffectPreset>
)

/** 手元の [local] に、[items] を [choices] の扱いで入れる。何も変わらなければ [PresetMerge.presets] は [local] そのもの。 */
internal fun mergePresets(local: List<EffectPreset>, items: List<EffectImport>, choices: EffectImportChoices): PresetMerge {
    val out = local.toMutableList()
    val takenNames = local.mapTo(HashSet()) { it.name }
    val takenIds = local.mapTo(HashSet()) { it.id }
    val imported = mutableListOf<EffectPreset>()
    var added = 0
    var overwritten = 0
    var keptBoth = 0
    var skipped = 0
    // 足す効果の名前は、手元とこれまでに足した効果の名前と重なるときだけ「名前（2）」にする。
    fun append(preset: EffectPreset): EffectPreset {
        val name = if (preset.name in takenNames) uniqueName(preset.name, takenNames) else preset.name
        val id = if (preset.id in takenIds) newId() else preset.id
        val result = preset.copy(id = id, name = name)
        takenNames += name
        takenIds += id
        out += result
        imported += result
        return result
    }
    fun replace(existing: EffectPreset, incoming: EffectPreset): Boolean {
        val index = out.indexOfFirst { it.id == existing.id }
        if (index < 0) return false
        val result = out[index].copy(name = incoming.name, effect = incoming.effect)
        if (result == out[index]) return false
        takenNames += incoming.name
        out[index] = result
        imported += result
        return true
    }
    items.forEach { item ->
        val choice = choices.forItem(item)
        when {
            choice == ConflictChoice.SKIP -> skipped++
            item.status == ImportStatus.NEW -> { append(item.incoming); added++ }
            choice == ConflictChoice.KEEP_BOTH -> { append(item.incoming); keptBoth++ }
            // 上書き: 同じ効果なら名前だけを取り込むものにする（同じ名前なら何も変わらないので、飛ばしたと数える）。
            else -> if (item.existing != null && replace(item.existing, item.incoming)) overwritten++ else skipped++
        }
    }
    return PresetMerge(if (imported.isEmpty()) local else out, added, overwritten, keptBoth, skipped, imported)
}

/** 取り込みの結果のライブラリと、知らせ。何も変わらなければ [library] は元のライブラリそのもの。 */
data class EffectImportMerge(val library: Library, val result: EffectImportResult)

/**
 * 下見 [plan] を [choices] の扱いで [library] に入れたライブラリを作る（純粋な関数）。
 * 属性などは、取り込む効果が指している新しい項目だけを足す（足し方は下見の [EffectImportPlan.master] のとおり）。
 */
fun mergeEffectImport(library: Library, plan: EffectImportPlan, choices: EffectImportChoices = EffectImportChoices()): EffectImportMerge {
    val merge = mergePresets(library.effectPresets, plan.effects, choices)
    val used = merge.imported.map { CardReferences.of(probeCard(it.effect)) }
    val addedMaster = plan.master.filter { entry ->
        val added = entry.addedAs ?: return@filter false
        val kind = when (entry.kind) {
            MasterKind.ATTRIBUTE -> RefKind.ATTRIBUTE
            MasterKind.RACE -> RefKind.RACE
            MasterKind.CATEGORY -> RefKind.CATEGORY
            MasterKind.COUNTER -> RefKind.COUNTER
        }
        used.any { added.id in it.ids(kind) }
    }
    val result = EffectImportResult(
        added = merge.added,
        overwritten = merge.overwritten,
        keptBoth = merge.keptBoth,
        skipped = merge.skipped,
        addedMasterEntries = addedMaster.size,
        allSame = plan.effects.isNotEmpty() && plan.effects.all { it.status == ImportStatus.SAME }
    )
    if (merge.imported.isEmpty() && addedMaster.isEmpty()) return EffectImportMerge(library, result)
    val next = library.copy(master = library.master.plusAdded(addedMaster), effectPresets = merge.presets)
    return EffectImportMerge(next, result)
}

/**
 * 選んだ扱いで取り込んだら、どうなるかの1行（何も書かない）。
 * 例: `val line = remember(plan, choices) { plan.outcomeLine(choices) }` → 「新しい効果3個・上書きする効果1個を取り込みます。」
 * 何も変わらなければ「この内容では、何も変わりません。」
 */
fun EffectImportPlan.outcomeLine(choices: EffectImportChoices): String {
    val result = mergeEffectImport(base, this, choices).result
    val parts = mutableListOf<String>()
    if (result.added > 0) parts += "新しい効果${result.added}個"
    if (result.overwritten > 0) parts += "上書きする効果${result.overwritten}個"
    if (result.keptBoth > 0) parts += "別の名前で足す効果${result.keptBoth}個"
    if (result.addedMasterEntries > 0) parts += "新しい属性・種族など${result.addedMasterEntries}個"
    return if (parts.isEmpty()) "この内容では、何も変わりません。" else parts.joinToString("・") + "を取り込みます。"
}

/** 保存した効果の並びを、カードの書き出しファイル（全部の書き出し）に入れる形にする。 */
internal fun presetsToJson(json: Json, presets: List<EffectPreset>): JsonElement =
    json.encodeToJsonElement(ListSerializer(EffectPreset.serializer()), presets)
