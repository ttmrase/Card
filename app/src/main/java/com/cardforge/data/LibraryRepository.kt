package com.cardforge.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cardforge.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * カード・デッキ・マスターデータをアプリ内部ストレージの JSON に永続化する。
 *
 * [library] は Compose の状態なので、更新するとそれを読んでいる画面が
 * 自動的に再描画される。
 */
class LibraryRepository internal constructor(
    /** 保存先のフォルダー。 */
    private val filesDir: File,
    /** 端末の画像を読むのに使う。保存だけを試すテストでは null でよい。 */
    private val context: Context?,
    private val scope: CoroutineScope
) {

    constructor(context: Context) : this(
        context.filesDir,
        context,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val writeLock = Mutex()

    private val file: File get() = File(filesDir, "library.json")
    private val imageDir: File get() = File(filesDir, "images").apply { mkdirs() }

    var library: Library by mutableStateOf(Library())
        private set

    /**
     * 保存を頼まれた、いちばん新しい状態。書く係はこれを書く。
     * 頼まれた順に入れ替わるので、続けて変えたときに古い方が後から書かれて残ることが無い。
     */
    @Volatile
    private var pendingLibrary: Library? = null

    /** 最後にファイルへ書いた状態。同じものを二度書かないために覚えておく。 */
    @Volatile
    private var writtenLibrary: Library? = null

    /**
     * 保存してあったカードデータを読めなかったときの状況。読めていれば null。
     *
     * null でない間は、library.json には一切書かない。読めなかった元のファイルを、
     * 利用者が知らないうちに初期データで置き換えてしまわないためで、
     * [acknowledgeLoadProblem] が呼ばれて初めて書き始める。
     * Compose の状態なので、画面はこれを見て知らせを出せる。
     */
    var loadProblem: LoadProblem? by mutableStateOf(null)
        private set

    /**
     * 「読めなかったので初期データで始める」ことを、利用者が承知した。
     * ここで初めて、いまの状態（初期データと、その後の変更）を library.json に書く。
     * 読めなかった元のファイルの写し（library.broken-….json）は残る。
     *
     * [loadProblem] が消えるのは、書けたとき。書けなければ（端末の空きが無いなど）知らせは残り、
     * 元のファイルにも再び触れなくなる。[saveFailed] が立つので、知らせの中でそれを伝え、もう一度押してもらう。
     * （先に消してしまうと、何も書けていないのに知らせが消え、次の起動でまた同じ知らせが出る）
     */
    fun acknowledgeLoadProblem() {
        if (loadProblem == null) return
        holdWrites = false
        persist()
    }

    /**
     * 最後に library.json へ書こうとして、書けなかったか（端末の空きが無い、など）。Compose の状態。
     *
     * true の間、画面に見えている変更はメモリーにしか無く、アプリを閉じると失われる。
     * 次に何かを保存するとき（[retrySave] でも）まとめて書き直し、書けたら false に戻る。
     * 保存の音や振動は、[awaitSaved] で書けたことを確かめてから出すこと。
     */
    var saveFailed: Boolean by mutableStateOf(false)
        private set

    /** 書けなかった変更を、もう一度書いてみる（「もう一度保存する」のボタンなど）。 */
    fun retrySave() = persist()

    /**
     * 頼んである保存が全部終わるまで待ち、いま見えている状態が library.json に書けていれば true。
     * 書く処理は裏で数ミリ秒で済むので、保存を押したあとに待ってから音を出しても遅れは感じない。
     * 例: `scope.launch { if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM) else … }`
     *
     * 読めなかったファイルの件（[loadProblem]）が片付く前は、書かないので false。
     */
    suspend fun awaitSaved(): Boolean {
        awaitWrites()
        return writtenLibrary === library
    }

    /** library.json への書き込みを止めているか（[loadProblem] が残っている間）。書く係のスレッドから読む。 */
    @Volatile
    private var holdWrites = false

    // -- 設定 ---------------------------------------------------------------

    /**
     * 設定の読み書き。知らない項目は読み飛ばし、知らない値（後の版で増えた選択肢など）は
     * 既定値に直す。1か所読めないだけで、設定が全部初期値に戻ることの無いようにする。
     */
    private val settingsJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val settingsFile: File get() = File(filesDir, "settings.json")

    /** 音・振動・演出の速さなどの好み。Compose の状態なので、変えると画面に反映される。 */
    var settings: AppSettings by mutableStateOf(AppSettings())
        private set

    /** 保存を頼まれた、いちばん新しい設定。 */
    @Volatile
    private var pendingSettings: AppSettings? = null

    /** 最後にファイルへ書いた設定。同じものを二度書かないために覚えておく。 */
    @Volatile
    private var writtenSettings: AppSettings? = null

    /** 設定を変えて保存する。例: `updateSettings { it.copy(soundOn = false) }` */
    fun updateSettings(block: (AppSettings) -> AppSettings) {
        val next = block(settings).sanitized()
        if (next == settings) return
        settings = next
        pendingSettings = next
        scope.launch {
            writeLock.withLock {
                // 頼まれた時点の値ではなく、いちばん新しい値を書く。
                // 続けて変えたとき、古い値が後から書かれて残ることを防ぐ。
                val latest = pendingSettings ?: return@withLock
                if (latest == writtenSettings) return@withLock
                runCatching {
                    writeAtomically(settingsFile, settingsJson.encodeToString(latest))
                    writtenSettings = latest
                }
            }
        }
    }

    /** 予約した書き込みが全部終わるまで待つ。テストから、ファイルの中身を確かめる前に呼ぶ。 */
    internal suspend fun awaitWrites() {
        scope.coroutineContext[Job]?.children?.toList()?.forEach { it.join() }
    }

    private fun loadSettings(): AppSettings = runCatching {
        if (settingsFile.exists()) settingsJson.decodeFromString<AppSettings>(settingsFile.readText()).sanitized()
        else AppSettings()
    }.getOrElse { AppSettings() }

    /** 途中まで書いたファイルが残らないよう、別名で書いてから置き換える。 */
    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            // 置き換える前に端末へ書き切る。電源が落ちても空のファイルにならないように。
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(target)) throw IOException("cannot replace ${target.name}")
    }

    fun load() {
        settings = loadSettings()
        writtenSettings = settings

        val saved = file.exists()
        var problem: LoadProblem? = null
        val loaded: Library = if (!saved) migrated(DefaultData.seed()) else try {
            // 古い形のカードの読み替えも、ここで失敗したら「読めなかった」として扱う。
            migrated(json.decodeFromString<Library>(file.readText()))
        } catch (error: Throwable) {
            // 読めなかったファイルは捨てない。写しを取り、利用者が承知するまで元のファイルにも触れない。
            // （黙って初期データに切り替えると、最初の編集で元のファイルが初期データに置き換わってしまう）
            problem = LoadProblem(backupFileName = backUpBrokenFile(), detail = describe(error))
            migrated(DefaultData.seed())
        }

        holdWrites = problem != null
        loadProblem = problem
        library = loaded
        // 読めたものは、もうファイルにある。
        if (saved && problem == null) writtenLibrary = loaded
        // 初回起動時など、まだファイルが無ければ書き出しておく。
        if (!saved) persist()
    }

    private fun migrated(library: Library): Library =
        library.copy(cards = library.cards.map(LegacyMigration::migrate))

    /**
     * 読めなかった library.json の写しを library.broken-<日時>.json として残し、その名前を返す。
     * 写しを作れなかったら null。
     */
    private fun backUpBrokenFile(): String? = runCatching {
        val bytes = file.readBytes()
        // 直さないまま起動するたびに、同じ写しが増えていかないようにする。
        brokenBackups().firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }
            ?.let { return@runCatching it.name }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var target = File(filesDir, "$BROKEN_PREFIX$stamp.json")
        var n = 2
        while (target.exists()) target = File(filesDir, "$BROKEN_PREFIX$stamp-${n++}.json")
        FileOutputStream(target).use { out ->
            out.write(bytes)
            runCatching { out.fd.sync() }
        }
        target.name
    }.getOrNull()

    /** これまでに残した、読めなかったファイルの写し。 */
    private fun brokenBackups(): List<File> =
        filesDir.listFiles { f -> f.isFile && f.name.startsWith(BROKEN_PREFIX) && f.name.endsWith(".json") }
            ?.toList().orEmpty()

    /** 失敗の中身を、問い合わせのときに伝えられる短い1行にする。 */
    private fun describe(error: Throwable): String {
        val message = error.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        return (error::class.simpleName.orEmpty() + if (message.isEmpty()) "" else ": $message").take(160)
    }

    private fun persist() {
        pendingLibrary = library
        scope.launch {
            writeLock.withLock {
                // 読めなかった元のファイルは、利用者が承知するまで上書きしない。
                if (holdWrites) return@withLock
                // 頼まれた時点の状態ではなく、いちばん新しい状態を書く。
                // 続けて変えたとき、古い状態が後から書かれて残ることを防ぐ。
                val latest = pendingLibrary ?: return@withLock
                if (latest === writtenLibrary) return@withLock
                val written = runCatching { writeAtomically(file, json.encodeToString(latest)) }.isSuccess
                // 書けなかったときは writtenLibrary を進めない。次の保存で、いちばん新しい状態をまた書く。
                if (written) writtenLibrary = latest
                if (saveFailed == written) saveFailed = !written
                // 読めなかったファイルの件は、承知のあと初めて書けたところで片付く。
                // 書けなければ知らせを残し、元のファイルを再び守る（もう一度承知してもらうまで書かない）。
                if (loadProblem != null) {
                    if (written) loadProblem = null else holdWrites = true
                }
            }
        }
    }

    private fun update(block: (Library) -> Library) {
        library = block(library)
        persist()
    }

    // -- カード -------------------------------------------------------------

    fun upsertCard(card: CardDef) = update { lib ->
        val index = lib.cards.indexOfFirst { it.id == card.id }
        if (index >= 0) lib.copy(cards = lib.cards.toMutableList().also { it[index] = card })
        else lib.copy(cards = lib.cards + card)
    }

    fun deleteCard(cardId: String) = update { lib ->
        // 消したカードはデッキからも取り除く。
        lib.copy(
            cards = lib.cards.filterNot { it.id == cardId },
            decks = lib.decks.map { deck ->
                deck.copy(cardIds = deck.cardIds.filterNot { it == cardId })
            }
        )
    }

    fun duplicateCard(cardId: String): CardDef? {
        val source = library.card(cardId) ?: return null
        val copy = source.copy(id = newId(), name = source.name + "のコピー")
        upsertCard(copy)
        return copy
    }

    // -- デッキ -------------------------------------------------------------

    fun upsertDeck(deck: Deck) = update { lib ->
        val index = lib.decks.indexOfFirst { it.id == deck.id }
        if (index >= 0) lib.copy(decks = lib.decks.toMutableList().also { it[index] = deck })
        else lib.copy(decks = lib.decks + deck)
    }

    fun deleteDeck(deckId: String) = update { lib ->
        lib.copy(decks = lib.decks.filterNot { it.id == deckId })
    }

    // -- マスターデータ -----------------------------------------------------

    fun updateMaster(master: MasterData) = update { it.copy(master = master) }

    // -- 効果の保存 ---------------------------------------------------------

    /** いま編集している効果に名前を付けて保存する。 */
    fun saveEffectPreset(name: String, effect: EffectText) = update { lib ->
        val preset = EffectPreset(newId(), name, effect)
        lib.copy(effectPresets = lib.effectPresets + preset)
    }

    fun renameEffectPreset(id: String, name: String) = update { lib ->
        lib.copy(
            effectPresets = lib.effectPresets.map {
                if (it.id == id) it.copy(name = name) else it
            }
        )
    }

    fun deleteEffectPreset(id: String) = update { lib ->
        lib.copy(effectPresets = lib.effectPresets.filterNot { it.id == id })
    }

    /**
     * マスター項目を削除し、それを参照しているカード側の参照も掃除する。
     */
    fun deleteMasterEntry(kind: MasterKind, entryId: String) = update { lib ->
        val master = lib.master
        val newMaster = when (kind) {
            MasterKind.ATTRIBUTE -> master.copy(attributes = master.attributes.filterNot { it.id == entryId })
            MasterKind.RACE -> master.copy(races = master.races.filterNot { it.id == entryId })
            MasterKind.CATEGORY -> master.copy(categories = master.categories.filterNot { it.id == entryId })
            MasterKind.COUNTER -> master.copy(counters = master.counters.filterNot { it.id == entryId })
        }
        val newCards = lib.cards.map { card ->
            when (kind) {
                MasterKind.ATTRIBUTE ->
                    if (card.attributeId == entryId) card.copy(attributeId = null) else card

                MasterKind.RACE ->
                    if (card.raceId == entryId) card.copy(raceId = null) else card

                MasterKind.CATEGORY ->
                    if (entryId in card.categoryIds)
                        card.copy(categoryIds = card.categoryIds - entryId)
                    else card

                // カウンターの種類はカード本体には載らないので、そのまま。
                MasterKind.COUNTER -> card
            }
        }
        lib.copy(master = newMaster, cards = newCards)
    }

    // -- イラスト -----------------------------------------------------------

    /**
     * 端末から選んだ画像をアプリ内部に取り込み、そのパスを返す。
     *
     * 端末の写真をそのまま抱えると容量も書き出しファイルも重くなるので、
     * 長辺 [MAX_IMAGE_SIZE]px の JPEG に縮小して保存する。
     * 取り込んでおけば、元画像が消えても URI 権限が切れてもイラストは残る。
     */
    fun importImage(uri: Uri): String? = runCatching {
        val bitmap = context?.contentResolver?.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input)
        } ?: return null

        val scaled = downscale(bitmap)
        val path = writeBitmap(scaled)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        path
    }.getOrNull()

    /**
     * 内部ストレージへ保存する。
     *
     * 透過のある画像を JPEG にすると透明部分が黒く潰れてしまうので、
     * その場合は PNG で保存してアルファを残す。
     */
    private fun writeBitmap(bitmap: Bitmap): String {
        val transparent = bitmap.hasAlpha()
        val target = File(imageDir, "${newId()}." + if (transparent) "png" else "jpg")
        target.outputStream().use { output ->
            if (transparent) bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            else bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
        }
        return target.absolutePath
    }

    /**
     * [sourcePath] の画像を、正規化された矩形（0.0〜1.0）で切り抜いて保存する。
     * 元のファイルは残さない。
     */
    fun cropImage(
        sourcePath: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float
    ): String? = runCatching {
        val source = BitmapFactory.decodeFile(sourcePath) ?: return null

        val x = (left * source.width).toInt().coerceIn(0, source.width - 1)
        val y = (top * source.height).toInt().coerceIn(0, source.height - 1)
        val w = (width * source.width).toInt().coerceIn(1, source.width - x)
        val h = (height * source.height).toInt().coerceIn(1, source.height - y)

        val cropped = Bitmap.createBitmap(source, x, y, w, h)
        val scaled = downscale(cropped)
        val path = writeBitmap(scaled)
        if (scaled !== cropped) scaled.recycle()
        if (cropped !== source) cropped.recycle()
        source.recycle()
        runCatching { File(sourcePath).delete() }
        path
    }.getOrNull()

    private fun downscale(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= MAX_IMAGE_SIZE) return source
        val ratio = MAX_IMAGE_SIZE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    /** どのカードからも参照されていないイラストを削除する。 */
    fun pruneUnusedImages() {
        // 読めなかったデータの確認が済むまでは消さない。
        // いまの一覧は初期データなので、利用者の絵がすべて「使われていない」に見えてしまう。
        if (holdWrites) return
        val used = library.cards.mapNotNull { it.imagePath }.toSet()
        scope.launch {
            runCatching {
                // 読めなかったファイルの写しが指している絵も残す。写しを後で読み直せたときに、絵が欠けないように。
                val keptByBackups = brokenBackups().joinToString("\n") { runCatching { it.readText() }.getOrDefault("") }
                imageDir.listFiles()?.forEach { f ->
                    if (f.absolutePath !in used && f.name !in keptByBackups) f.delete()
                }
            }
        }
    }

    // -- 書き出しと取り込み -------------------------------------------------

    /**
     * [cards] と [decks] を、参照しているマスターデータとイラストごと
     * 1つの JSON にまとめる。
     */
    fun buildExport(cards: List<CardDef>, decks: List<Deck>): String {
        val master = library.master
        val referenced = cards.flatMap { IdRemapper.referencedIds(it) }.toSet()

        val payload = CardExchange(
            master = MasterData(
                attributes = master.attributes.filter { it.id in referenced },
                races = master.races.filter { it.id in referenced },
                categories = master.categories.filter { it.id in referenced },
                counters = master.counters.filter { it.id in referenced }
            ),
            cards = cards,
            decks = decks,
            images = cards.mapNotNull { card ->
                val path = card.imagePath ?: return@mapNotNull null
                val bytes = runCatching { File(path).readBytes() }.getOrNull()
                    ?: return@mapNotNull null
                path to Base64.encodeToString(bytes, Base64.NO_WRAP)
            }.toMap()
        )
        return json.encodeToString(CardExchange.serializer(), payload)
    }

    fun exportAll(): String = buildExport(library.cards, library.decks)

    /** デッキと、そのデッキが使っているカードだけを書き出す。 */
    fun exportDeck(deck: Deck): String {
        val used = deck.cardIds.toSet()
        return buildExport(library.cards.filter { it.id in used }, listOf(deck))
    }

    /**
     * 書き出しファイルを取り込む。
     *
     * 属性・種族・カテゴリは同じ名前のものがあれば使い回し、無ければ追加する。
     * カードは ID が一致するものを上書きするので、同じファイルを2回取り込んでも
     * 増えていかない。
     */
    /** 書き出しファイルを読むだけ。取り込む前に中身を見せるために使う。 */
    fun parseExchange(text: String): Result<CardExchange> = runCatching {
        json.decodeFromString(CardExchange.serializer(), text)
    }

    fun importExchange(text: String): Result<ImportSummary> =
        parseExchange(text).mapCatching { importSelection(it, null, null) }

    /**
     * [payload] のうち、[cardIds] と [deckIds] に含まれるものだけを取り込む。
     * null なら全て取り込む。
     */
    fun importSelection(
        source: CardExchange,
        cardIds: Set<String>?,
        deckIds: Set<String>?
    ): ImportSummary {
        val payload = source.copy(
            cards = source.cards.filter { cardIds == null || it.id in cardIds },
            decks = source.decks.filter { deckIds == null || it.id in deckIds }
        )
        val current = library
        val master = current.master

        // --- マスターデータを突き合わせる ---
        val mapping = mutableMapOf<String, String>()
        var addedMaster = 0

        fun merge(
            incoming: List<NamedEntry>,
            existing: List<NamedEntry>
        ): List<NamedEntry> {
            val result = existing.toMutableList()
            incoming.forEach { entry ->
                val match = result.firstOrNull { it.name == entry.name }
                if (match != null) {
                    mapping[entry.id] = match.id
                } else {
                    result += entry
                    addedMaster++
                }
            }
            return result
        }

        val newMaster = MasterData(
            attributes = merge(payload.master.attributes, master.attributes),
            races = merge(payload.master.races, master.races),
            categories = merge(payload.master.categories, master.categories),
            counters = merge(payload.master.counters, master.counters)
        )

        // --- イラストを内部ストレージに戻す ---
        val imagePaths = mutableMapOf<String, String>()
        payload.images.forEach { (originalPath, encoded) ->
            runCatching {
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                val target = File(imageDir, "${newId()}.jpg")
                target.writeBytes(bytes)
                imagePaths[originalPath] = target.absolutePath
            }
        }

        // --- カードとデッキ ---
        var added = 0
        var updated = 0
        val cards = current.cards.toMutableList()
        payload.cards.forEach { incoming ->
            val remapped = IdRemapper.remapCard(incoming, mapping).copy(
                imagePath = incoming.imagePath?.let { imagePaths[it] }
            )
            val index = cards.indexOfFirst { it.id == remapped.id }
            if (index >= 0) {
                cards[index] = remapped
                updated++
            } else {
                cards += remapped
                added++
            }
        }

        var addedDecks = 0
        val decks = current.decks.toMutableList()
        payload.decks.forEach { incoming ->
            // 取り込めなかったカードは取り除いておく。
            val known = cards.map { it.id }.toSet()
            val cleaned = incoming.copy(cardIds = incoming.cardIds.filter { it in known })
            val index = decks.indexOfFirst { it.id == cleaned.id }
            if (index >= 0) decks[index] = cleaned else {
                decks += cleaned
                addedDecks++
            }
        }

        library = current.copy(master = newMaster, cards = cards, decks = decks)
        persist()

        return ImportSummary(added, updated, addedDecks, addedMaster)
    }

    private companion object {
        const val MAX_IMAGE_SIZE = 1024

        /** 読めなかった library.json の写しの名前の頭。 */
        const val BROKEN_PREFIX = "library.broken-"
    }
}

/** 保存してあったカードデータを読めなかったときの状況。 */
data class LoadProblem(
    /** 読めなかったファイルの写しの名前（library.broken-<日時>.json）。写しも作れなかったら null。 */
    val backupFileName: String?,
    /** 何が起きたかの短い説明。問い合わせのときに伝えてもらうためのもの。 */
    val detail: String
)

enum class MasterKind(val label: String) {
    ATTRIBUTE("属性"),
    RACE("種族"),
    CATEGORY("カテゴリ"),
    COUNTER("カウンター")
}
