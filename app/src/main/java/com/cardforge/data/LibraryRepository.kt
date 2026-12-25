package com.cardforge.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cardforge.learn.CpuTrainingHolder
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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
    private val scope: CoroutineScope,
    /** イラストの切り抜き。端末では BitmapFactory と Bitmap で行う。テストでは差し替える。 */
    private val cropper: ImageCropper = BitmapImageCropper,
    /** 取り込んだイラストをファイルに書く。テストでは、途中で失敗する書き込みに差し替える。 */
    private val writeImage: (File, ByteArray) -> Unit = { target, bytes -> target.writeBytes(bytes) }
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

    // 設定の読み書きの形は AppSettings.kt（encodeSettings / decodeSettings）。
    // 1か所読めないだけで、設定が全部初期値に戻ることの無いようにしてある。
    private val settingsFile: File get() = File(filesDir, "settings.json")

    /** 音・振動・演出の速さなどの好み。Compose の状態なので、変えると画面に反映される。 */
    var settings: AppSettings by mutableStateOf(AppSettings())
        private set

    /**
     * 「CPUを鍛える」の係（learn/CpuTrainingHolder.kt）。初めて使うときに作り、この係と同じだけ生きる（画面の回転では消えない）。
     * ファイルは保存先のフォルダーの下の cpu-training/ に置く。
     */
    val training: CpuTrainingHolder by lazy { CpuTrainingHolder(File(filesDir, "cpu-training")) { library } }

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
                    writeAtomically(settingsFile, encodeSettings(latest))
                    writtenSettings = latest
                }
            }
        }
    }

    /** 予約した書き込みが全部終わるまで待つ。テストから、ファイルの中身を確かめる前に呼ぶ。 */
    internal suspend fun awaitWrites() {
        scope.coroutineContext[Job]?.children?.toList()?.forEach { it.join() }
    }

    /** 読めない項目だけを既定値にする（[decodeSettings]）。ファイルが無い・読めないなら全部既定値。 */
    private fun loadSettings(): AppSettings = runCatching {
        if (settingsFile.exists()) decodeSettings(settingsFile.readText()) else AppSettings()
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
        synchronized(releasedImages) {
            library = loaded
            guardLibrary = loaded
        }
        // 読めたものは、もうファイルにある。
        if (saved && problem == null) writtenLibrary = loaded
        // 初回起動時など、まだファイルが無ければ書き出しておく。
        if (!saved) persist()
    }

    private fun migrated(library: Library): Library =
        library.copy(
            // 以前の取り込みで ID が重なった属性などは、2つ目以降を別の ID にする（MasterData.withUniqueIds）。
            master = library.master.withUniqueIds(),
            cards = library.cards.map(LegacyMigration::migrate)
        )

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
                if (latest === writtenLibrary) {
                    // いまの状態は、もうファイルにある（書けなかった変更を「元に戻す」で取り消したときなど）。
                    // 書き残しは無いので、「書けなかった」の知らせも下ろす。
                    if (saveFailed) saveFailed = false
                    deleteReleasedImages(latest)
                    return@withLock
                }
                val written = runCatching { writeAtomically(file, json.encodeToString(latest)) }.isSuccess
                // 書けなかったときは writtenLibrary を進めない。次の保存で、いちばん新しい状態をまた書く。
                // 使わなくなった絵も、ファイルに書けるまでは消さない（ファイルの中のカードがまだ指している）。
                if (written) {
                    writtenLibrary = latest
                    deleteReleasedImages(latest)
                }
                if (saveFailed == written) saveFailed = !written
                // 読めなかったファイルの件は、承知のあと初めて書けたところで片付く。
                // 書けなければ知らせを残し、元のファイルを再び守る（もう一度承知してもらうまで書かない）。
                if (loadProblem != null) {
                    if (written) loadProblem = null else holdWrites = true
                }
            }
        }
    }

    // -- 元に戻す -------------------------------------------------------------
    //
    // 消す操作（カード・デッキ・属性など・保存した効果の削除、デッキを空にする、取り込み）は、直前の1回だけ元に戻せる。
    // 戻し方は「操作の前のライブラリそのものに戻す」。一覧の並び・デッキの中の位置と枚数・ほかのカードからの参照・
    // 属性などを外されたカードまで、操作の前とまったく同じになる。そのため、操作の後にライブラリを少しでも変えたら
    // （別のカードを保存した、など）、もう戻せない（戻すと、その変更まで消えてしまうので）。
    //
    // イラスト: 消したカードの絵は、戻せる間は残す（戻したときに絵が欠けないように）。片付けは下の「イラストの片付け」。
    //
    // 控えはメモリーにだけ置く。アプリを閉じると消え、次の起動では戻せない
    // （ファイルに残すと、起動の間に何が変わったかを確かめられず、「まったく同じに戻す」を守れないため）。

    /** 戻すための控え。[after] は操作の直後のライブラリ（いまのライブラリがこれでなければ、もう戻せない）。 */
    private class UndoRecord(
        val message: String,
        val before: Library,
        val after: Library
    )

    private var undoRecord: UndoRecord? by mutableStateOf(null)

    /** いまも戻せる控え。 */
    private val liveUndo: UndoRecord? get() = undoRecord?.takeIf { it.after === library }

    /**
     * いま元に戻せる操作が何をしたかの短い文（「カード「X」を削除しました。」）。戻せるものが無ければ null。
     * Compose の状態なので、画面はこれを見て「元に戻す」付きの知らせを出せる。
     * 例: `repository.undoMessage?.let { text -> snackbar(text, "元に戻す") { repository.undo() } }`
     */
    val undoMessage: String? get() = liveUndo?.message

    /**
     * いま元に戻せる操作の控えの札。戻せるものが無ければ null。中身は見せない: 同じ操作の控えかどうかを、[undo]・
     * [forgetUndo] に渡して確かめてもらうためのもの。
     *
     * 「元に戻す」付きの知らせを出す画面は、操作のすぐあとにこれを取っておき、知らせが閉じたら `forgetUndo(札)`、
     * 押されたら `undo(札)` を呼ぶ。文（[undoMessage]）で見分けると、同じ文になる操作が続いたとき（効果を1つずつ
     * 2回取り込む、など）に、前の知らせが後の操作の控えを捨ててしまい、出ている「元に戻す」が効かなくなる（レビュー RX-5）。
     * 例: `val mine = repository.undoToken` … `if (pressed) repository.undo(mine) else repository.forgetUndo(mine)`
     */
    val undoToken: Any? get() = liveUndo

    /**
     * 直前の消す操作を元に戻し、保存する（library.json も操作の前の中身に戻る）。戻せなければ false。
     * 戻した後の保存が書けなければ [saveFailed] が立つ（ほかの保存と同じ。[retrySave] で書き直せる）。
     */
    fun undo(): Boolean {
        val record = liveUndo
        if (record == null) {
            undoRecord = null
            return false
        }
        // 取り込みで書いた絵など、戻した後のライブラリが使わない絵は、片付けの候補になる（commit の中で）。
        commit(record.before, undo = null)
        persist()
        return true
    }

    /**
     * 札 [token]（[undoToken]）の操作を元に戻す。いま戻せる操作がそれでなければ（そのあとに、ほかの変更が入った）、
     * 何も変えずに false（知らせの「元に戻す」が、知らせに書いてあるのとは別の操作を戻してしまわないように）。
     */
    fun undo(token: Any?): Boolean = token != null && liveUndo === token && undo()

    /** 戻すための控えを捨てる（知らせを閉じたときなど）。控えだけが使っていた絵は、ここで片付けてよくなる。 */
    fun forgetUndo() {
        synchronized(releasedImages) {
            undoRecord = null
            guardUndo = null
        }
        if (hasReleasedImages()) persist()
    }

    /**
     * 札 [token]（[undoToken]）の控えを捨てる。いまの控えがそれでなければ（ほかの操作の控えに替わっている）、
     * 何もしない。捨てたら true。
     */
    fun forgetUndo(token: Any?): Boolean {
        if (token == null || undoRecord !== token) return false
        forgetUndo()
        return true
    }

    /**
     * ライブラリを [next] に替える。ライブラリを変えるときは、読み込み以外は必ずここを通す。
     *
     * [undo] が null でなければ、その文で「元に戻す」を覚える（[next] から、いまのライブラリに戻せる）。
     * 替える前のライブラリにあって [next] に無いイラストは、片付けの候補にする（[releaseImages] と同じ扱い）。
     * 片付けの確かめ（[deleteReleasedImages]、書く係のスレッド）と同じロックの中で、ライブラリと控えを一緒に替える。
     * 別々に替えると、その間に確かめが入ったとき、消したカードの絵が「どこからも使われていない」に見えて消えてしまう。
     */
    private fun commit(next: Library, undo: String?) {
        synchronized(releasedImages) {
            val before = library
            val dropped = imagePaths(before) - imagePaths(next)
            library = next
            guardLibrary = next
            // ほかの変更は、それまでの「元に戻す」を終わらせる（戻すと、その変更まで消えてしまうので）。
            val record = undo?.let { UndoRecord(it, before, next) }
            undoRecord = record
            guardUndo = record
            dropped.filterTo(releasedImages, ::isOwnImage)
        }
    }

    private fun update(block: (Library) -> Library) {
        commit(block(library), undo = null)
        persist()
    }

    // -- イラストの片付け -------------------------------------------------------
    //
    // イラストのファイルは、どこからも使われなくなったときだけ消す（r-data-01）。
    // 「使っている」に数えるもの: ファイルに書いたライブラリ・いまのライブラリ・まだ戻せる控え・読めなかったファイルの写し。
    // 編集画面の下書きが指している絵は、ここからは見えない。そのため編集画面は、下書きを閉じるとき（保存・破棄）まで
    // 自分で作った絵を渡さない（CardEditScreen。どの絵を渡すかは DraftSavers.kt の editorImagesToRelease）。
    // 候補はメモリーにだけ置く（アプリを閉じると忘れ、そのファイルは残る。消し過ぎるより、残る方を選ぶ）。
    // 消すのは、アプリのイラストのフォルダーの中のファイルだけ。

    /** 片付けの候補。どこからも使われなくなるまで残し、使われなくなったら消す。 */
    private val releasedImages = mutableSetOf<String>()

    /** 片付けの確かめで読む、いまのライブラリと控え（[releasedImages] のロックの中で読み書きする）。 */
    private var guardLibrary: Library = Library()
    private var guardUndo: UndoRecord? = null

    private fun hasReleasedImages(): Boolean = synchronized(releasedImages) { releasedImages.isNotEmpty() }

    /**
     * もう要らないかもしれないイラストのファイルを渡す。いまのライブラリも、ファイルに書いたライブラリも、
     * まだ戻せる控えも、読めなかったファイルの写しも使っていなければ消す（使われている間は消さずに待つ）。
     *
     * カードの編集画面が、閉じるときに「この編集で作ったが、保存したカードが使わない絵」を渡す。
     * 例: `repository.releaseImages(editorImagesToRelease(createdImages, kept = savedCard))`
     * 保存したカードが前に使っていた絵は、ここに渡さなくても、カードを保存したときに候補になる。
     */
    fun releaseImages(paths: Collection<String>) {
        val own = paths.filter(::isOwnImage)
        if (own.isEmpty()) return
        synchronized(releasedImages) { releasedImages += own }
        // 書くものが無くても、書く係に確かめてもらう（書けていない変更があれば、ついでに書き直す）。
        persist()
    }

    /**
     * 片付けの候補のうち、どこからも使われていないものを消す。書く係が、ライブラリを書けた後に呼ぶ。
     * [written] はファイルにあるライブラリ。
     */
    private fun deleteReleasedImages(written: Library) {
        synchronized(releasedImages) {
            if (releasedImages.isEmpty()) return
            val undo = guardUndo?.takeIf { it.after === guardLibrary }
            val used = imagePaths(written) + imagePaths(guardLibrary) + undo?.let { imagePaths(it.before) }.orEmpty()
            val unused = releasedImages.filterNot { it in used }
            if (unused.isEmpty()) return
            // 読めなかったファイルの写しが指している絵も残す。写しを後で読み直せたときに、絵が欠けないように。
            val keptByBackups = brokenBackups().joinToString("\n") { runCatching { it.readText() }.getOrDefault("") }
            unused.forEach { path ->
                val f = File(path)
                if (f.name in keptByBackups) return@forEach
                runCatching { f.delete() }
                if (!f.exists()) releasedImages -= path
            }
        }
    }

    private fun imagePaths(library: Library): Set<String> = library.cards.mapNotNullTo(HashSet()) { it.imagePath }

    /** アプリのイラストのフォルダーの中のファイルか。それ以外（端末の写真など）は、決して消さない。 */
    private fun isOwnImage(path: String): Boolean = runCatching {
        File(path).absoluteFile.parentFile?.canonicalPath == imageDir.canonicalPath
    }.getOrDefault(false)

    // -- カード -------------------------------------------------------------

    fun upsertCard(card: CardDef) = update { lib ->
        val index = lib.cards.indexOfFirst { it.id == card.id }
        if (index >= 0) lib.copy(cards = lib.cards.toMutableList().also { it[index] = card })
        else lib.copy(cards = lib.cards + card)
    }

    /**
     * カードを消す。入っていたデッキからも外す。元に戻せる（[undo]）。
     * 確かめの画面に出す影響は `repository.library.cardDeletionImpact(id)`。
     */
    fun deleteCard(cardId: String) {
        val before = library
        val impact = before.cardDeletionImpact(cardId) ?: return
        commit(before.withoutCard(cardId), UndoMessages.cardDeleted(impact))
        persist()
    }

    /**
     * カードを複製する。複製は「名前（2）」のような重ならない名前で、元のカードのすぐ後ろに入る
     * （一覧のどの並び順でも元のカードの隣に出る。CardOrder.kt の [duplicateIn]）。
     * 以前は「名前のコピー」で一覧のいちばん下に足され、2回複製すると同じ名前が並んでいた（lib-07）。
     */
    fun duplicateCard(cardId: String): CardDef? {
        val result = library.duplicateIn(cardId) ?: return null
        commit(result.library, undo = null)
        persist()
        return result.copy
    }

    // -- デッキ -------------------------------------------------------------

    fun upsertDeck(deck: Deck) = update { lib ->
        val index = lib.decks.indexOfFirst { it.id == deck.id }
        if (index >= 0) lib.copy(decks = lib.decks.toMutableList().also { it[index] = deck })
        else lib.copy(decks = lib.decks + deck)
    }

    /** デッキを消す。元に戻せる（[undo]）。 */
    fun deleteDeck(deckId: String) {
        val before = library
        val deck = before.decks.firstOrNull { it.id == deckId } ?: return
        commit(before.withoutDeck(deckId), UndoMessages.deckDeleted(deck))
        persist()
    }

    /** デッキの中身を全部外す（デッキそのものは残る）。元に戻せる（[undo]）。 */
    fun clearDeck(deckId: String) {
        val before = library
        val deck = before.decks.firstOrNull { it.id == deckId } ?: return
        if (deck.cardIds.isEmpty()) return
        commit(before.withDeckCleared(deckId), UndoMessages.deckCleared(deck))
        persist()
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

    /** 保存した効果を消す。元に戻せる（[undo]）。 */
    fun deleteEffectPreset(id: String) {
        val before = library
        val preset = before.effectPresets.firstOrNull { it.id == id } ?: return
        commit(before.copy(effectPresets = before.effectPresets.filterNot { it.id == id }), UndoMessages.presetDeleted(preset.name))
        persist()
    }

    /**
     * マスター項目を足す。同じ種類に同じ名前（[checkName] の決まり）があれば足さず、理由を返す。
     * 例: `repository.addMasterEntry(MasterKind.RACE, name).onFailure { show(it.message) }`
     */
    fun addMasterEntry(kind: MasterKind, name: String): Result<NamedEntry> {
        val master = library.master
        master.checkName(kind, name)?.let { return Result.failure(MasterNameError(it)) }
        val entry = NamedEntry(newId(), cleanMasterName(name))
        update { it.copy(master = master.withEntries(kind, master.entries(kind) + entry)) }
        return Result.success(entry)
    }

    /**
     * マスター項目の名前を変える。カードは ID で指しているので、使っているカードの表示も変わる。
     * 同じ種類のほかの項目と同じ名前（[checkName] の決まり）なら変えず、理由を返す。
     */
    fun renameMasterEntry(kind: MasterKind, entryId: String, name: String): Result<NamedEntry> {
        val master = library.master
        val entry = master.entries(kind).firstOrNull { it.id == entryId }
            ?: return Result.failure(MasterNameError("その${kind.label}は、もうありません。"))
        master.checkName(kind, name, renaming = entryId)?.let { return Result.failure(MasterNameError(it)) }
        val renamed = entry.copy(name = cleanMasterName(name))
        if (renamed == entry) return Result.success(entry)
        update { it.copy(master = master.withEntries(kind, master.entries(kind).map { e -> if (e.id == entryId) renamed else e })) }
        return Result.success(renamed)
    }

    /**
     * マスター項目を削除し、それを参照しているカード側の参照も掃除する。元に戻せる（[undo]）。
     *
     * カードの属性・種族は「なし」に、カテゴリはカードから外す（同じカテゴリが2回入っていても全部）。
     * 効果の中の参照（「闇属性の」など）は残す: 消すと条件が無くなって「どのカードでも」に広がってしまうため。
     * 残った参照は当てはまるカードが無くなり、文では「－」、カウンターは「カウンター」と出る（カウンターの動きは同じ）。
     * 何が起きるかは `library.masterUsage(kind, id)?.deletionLines` で、消す前に見せられる。
     */
    fun deleteMasterEntry(kind: MasterKind, entryId: String) {
        val before = library
        val master = before.master
        val entry = master.entries(kind).firstOrNull { it.id == entryId } ?: return
        val newMaster = master.withEntries(kind, master.entries(kind).filterNot { it.id == entryId })
        // 以前は `categoryIds - entryId` で、2つ入っていると1つ残り、消した項目を指したままになった。
        // 編集中のカードの下書きも、同じ決まり（withoutOwnEntry）で外す。
        val newCards = before.cards.map { card -> card.withoutOwnEntry(kind, entryId) }
        val changed = newCards.indices.count { newCards[it] !== before.cards[it] }
        commit(before.copy(master = newMaster, cards = newCards), UndoMessages.masterDeleted(kind, entry.name, changed))
        persist()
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
        val path = writeBitmap(scaled, imageDir)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        path
    }.getOrNull()

    /**
     * [sourcePath] の画像を、正規化された矩形（0.0〜1.0）で切り抜いて新しいファイルに保存し、その場所を返す。
     *
     * 元のファイルは消さない。以前はここで消していたが、元の絵は保存してあるカード自身（編集を破棄して戻ると
     * それを指したまま）や、複製・取り込みで同じファイルを指している別のカードが使っていることがあり、
     * その絵が消えていた（r-data-01）。使わなくなった絵は [releaseImages] で片付ける。
     */
    fun cropImage(
        sourcePath: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float
    ): String? = runCatching { cropper.crop(sourcePath, left, top, width, height, imageDir) }.getOrNull()

    /**
     * どのカードからも参照されていないイラストを、フォルダーごと見て削除する。
     *
     * アプリからは自動では呼ばない。アプリが裏で終了されて戻ってきたカード編集の下書きは、まだどのカードも
     * 使っていない絵（取り込んだばかりの絵）を指していることがあり、起動のときに呼ぶとそれを消してしまう。
     * ふだんの片付けは [releaseImages]（使わなくなった絵だけを、使われなくなってから消す）。
     */
    fun pruneUnusedImages() {
        // 読めなかったデータの確認が済むまでは消さない。
        // いまの一覧は初期データなので、利用者の絵がすべて「使われていない」に見えてしまう。
        if (holdWrites) return
        // 元に戻せる間は、消したカードの絵も「使っている」に数える（戻したときに絵が欠けないように）。
        val used = (library.cards + liveUndo?.before?.cards.orEmpty()).mapNotNull { it.imagePath }.toSet()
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
     * [cards] と [decks] を書き出すときの中身。選んだものに、それだけで遊べるよう足りないもの
     * （デッキの中身・効果で出すトークン・名指ししているカード・使っている属性など）を加えたもの。
     * 画面はこれで「自動で加えたカード」を見せられる。例: `repository.exportContents(cards, decks).added`
     */
    fun exportContents(cards: List<CardDef>, decks: List<Deck>): ExportContents =
        exportContents(library, cards, decks)

    /**
     * [cards] と [decks] を、参照しているマスターデータ・トークン・イラストごと
     * 1つの JSON にまとめる（中身は [exportContents]）。
     *
     * 保存した効果は [effects] を入れる。null（既定）なら、ライブラリの全部のカードと全部のデッキを選んだとき
     * （機種変更などで丸ごと移すとき）だけ、全部の保存した効果を入れる（[effectsInExport]）。以前は入らず、
     * 全部を書き出して別の端末へ移すと、保存した効果が無くなっていた。
     *
     * 保存した効果を入れるときだけ "effectPresets" の欄を足し、版（formatVersion）を 2 にする。属性などは、カードが
     * 使うものに保存した効果が使うものを加える。入れないときは、前と同じファイル（版 1、欄も同じ）。
     * 前の版のアプリで版 2 のファイルを取り込むと、カード・デッキはそのまま入り、保存した効果だけが読み飛ばされる
     * （どの版も知らない欄を読み飛ばす。b6 以降の版は「新しい版のアプリで書き出したファイルです」とも言う）。
     */
    fun buildExport(cards: List<CardDef>, decks: List<Deck>, effects: List<EffectPreset>? = null): String {
        val lib = library
        val contents = exportContents(lib, cards, decks)
        val presets = effects ?: effectsInExport(cards, decks)
        if (presets.isEmpty()) return json.encodeToString(CardExchange.serializer(), exchangeOf(contents))
        val used = contents.master.let { m -> (m.attributes + m.races + m.categories + m.counters).mapTo(HashSet()) { it.id } }
        val wanted = presets.flatMapTo(used) { preset ->
            CardReferences.of(CardDef(id = "", name = "", kind = CardKind.SPELL, effect = preset.effect)).masterIds
        }
        val master = lib.master.let { m ->
            MasterData(
                attributes = m.attributes.filter { it.id in wanted },
                races = m.races.filter { it.id in wanted },
                categories = m.categories.filter { it.id in wanted },
                counters = m.counters.filter { it.id in wanted }
            )
        }
        val tree = json.encodeToJsonElement(CardExchange.serializer(), exchangeOf(contents, master)).jsonObject.toMutableMap()
        tree["formatVersion"] = JsonPrimitive(CURRENT_EXCHANGE_VERSION)
        tree["effectPresets"] = presetsToJson(json, presets)
        return json.encodeToString(JsonObject.serializer(), JsonObject(tree))
    }

    /**
     * [buildExport] が、選んだ [cards] と [decks] と一緒に書き出す保存した効果。全部のカードと全部のデッキを選んだときは
     * 全部の保存した効果、それ以外は無し。書き出しの画面で「保存した効果n個も入ります」と見せるのに使える。
     * 例: `val effects = repository.effectsInExport(chosenCards, chosenDecks)`
     */
    fun effectsInExport(cards: List<CardDef>, decks: List<Deck>): List<EffectPreset> {
        val lib = library
        val cardIds = cards.mapTo(HashSet()) { it.id }
        val deckIds = decks.mapTo(HashSet()) { it.id }
        val everything = lib.cards.all { it.id in cardIds } && lib.decks.all { it.id in deckIds }
        return if (everything) lib.effectPresets else emptyList()
    }

    private fun exchangeOf(contents: ExportContents, master: MasterData = contents.master): CardExchange = CardExchange(
        master = master,
        cards = contents.cards,
        decks = contents.decks,
        images = contents.cards.mapNotNull { card ->
            val path = card.imagePath ?: return@mapNotNull null
            val bytes = runCatching { File(path).readBytes() }.getOrNull()
                ?: return@mapNotNull null
            path to encodeImage(bytes)
        }.toMap()
    )

    /** ライブラリを丸ごと書き出す（機種変更などで、別の端末へ移すため）。保存した効果も入る（[buildExport]）。 */
    fun exportAll(): String = buildExport(library.cards, library.decks)

    /** デッキと、そのデッキが使っているカードだけを書き出す（保存した効果は入れない）。 */
    fun exportDeck(deck: Deck): String {
        val used = deck.cardIds.toSet()
        return buildExport(library.cards.filter { it.id in used }, listOf(deck), effects = emptyList())
    }

    // -- 保存した効果の書き出しと取り込み（EffectExchange.kt）-------------------

    /**
     * 保存した効果を書き出す。[ids] の効果（ライブラリの順）、null なら全部。[date] はファイル名に入れる日。
     * 文は改行の無い1行なので、そのままチャットに貼れる。
     * 例: `val out = repository.exportEffects(listOf(preset.id), LocalDate.now())` → `copy(out.text)` / `createDocument(out.fileName)`
     */
    fun exportEffects(ids: Collection<String>? = null, date: java.time.LocalDate): EffectExport {
        val lib = library
        val wanted = ids?.toHashSet()
        val presets = if (wanted == null) lib.effectPresets else lib.effectPresets.filter { it.id in wanted }
        return exportEffects(lib, presets, date)
    }

    /**
     * 貼り付けた文・ファイルの中身を読み、いまのライブラリに取り込むと何が起きるかを調べる（何も書かない）。決して例外を投げない。
     * 例: `repository.planEffectImport(text).fold({ plan -> show(plan) }, { error -> show(error.message) })`
     * 失敗の message は画面にそのまま出せる文（EffectImportMessages）。
     */
    fun planEffectImport(text: String): Result<EffectImportPlan> = runCatching {
        readEffectFile(text).map { planEffectImport(library, it) }.getOrThrow()
    }.recoverCatching { error ->
        throw (error as? ImportReadError ?: ImportReadError(EffectImportMessages.UNEXPECTED))
    }

    /**
     * 下見 [plan] を、扱い [choices] で取り込む。1回の変更として保存し、「元に戻す」（[undo]）で取り込む前に戻せる。
     * 下見の後にライブラリが変わっていたら、いまのライブラリで下見をやり直してから取り込む（扱いは同じ番号の効果に使う）。
     * 例: `val result = repository.applyEffectImport(plan, choices)` → `snackbar(result.message, "元に戻す") { repository.undo() }`
     */
    fun applyEffectImport(plan: EffectImportPlan, choices: EffectImportChoices = EffectImportChoices()): EffectImportResult {
        val before = library
        val current = if (plan.base === before) plan else planEffectImport(before, plan.file)
        val merged = mergeEffectImport(before, current, choices)
        if (merged.library !== before) {
            commit(merged.library, merged.result.message)
            persist()
        } else if (saveFailed) {
            // 何も変わらなくても、前に書けなかった変更があれば書き直す（カードの取り込みと同じ）。
            persist()
        }
        return merged.result
    }

    /**
     * 書き出しファイルを読み、いまのライブラリに取り込むと何が起きるかを調べる（何も書かない）。
     * 例: `repository.planImport(text).fold({ plan -> show(plan) }, { error -> show(error.message) })`
     * 失敗の message は画面にそのまま出せる文（「ファイルが空です。」など）。
     */
    fun planImport(text: String): Result<ImportPlan> =
        readImportFile(text).map { planImport(library, it, ::readLocalImage) }

    /**
     * 下見 [plan] を、扱い [choices] で取り込む。イラストは取り込むカードの分だけ書く。
     * 下見の後にライブラリが変わっていたら、いまのライブラリで下見をやり直してから取り込む。
     * 例: `val summary = repository.applyImport(plan, ImportChoices(cards = mapOf(id to ConflictChoice.KEEP_BOTH)))`
     */
    fun applyImport(plan: ImportPlan, choices: ImportChoices = ImportChoices()): ImportSummary {
        val current = if (plan.base === library) plan else planImport(library, plan.file, ::readLocalImage)
        val written = mutableMapOf<String, String>()
        current.imageKeysToWrite(choices).forEach { key ->
            val bytes = current.file.imageBytes(key) ?: return@forEach
            val target = runCatching { File(imageDir, newId() + if (isPng(bytes)) ".png" else ".jpg") }.getOrNull() ?: return@forEach
            runCatching {
                writeImage(target, bytes)
                written[key] = target.absolutePath
            }.onFailure {
                // 途中まで書けたファイル（空きが無くなったなど）は、どのカードも使わないまま images に残る。ここで消す。
                // 書けたほかの絵は、取り込みをやめるときに mergeImport が「消してよい」に入れる。
                runCatching { target.delete() }
            }
        }
        val before = library
        val merged = mergeImport(before, current, choices, written)
        merged.unusedImages.forEach { runCatching { File(it).delete() } }
        if (merged.library !== before) {
            // 取り込みも元に戻せる（上書きしたカードも、取り込む前のものに戻る）。
            // 上書きで使われなくなった手元の絵は、戻せなくなってから片付く（commit）。
            commit(merged.library, merged.summary.message)
            persist()
        } else if (saveFailed) {
            // 何も変わらなくても、前に書けなかった変更（前の取り込みなど）があれば書き直す。
            // 「もう一度取り込んでください」（ImportSummary.reportAfterSave）で、本当に保存し直せるように。
            persist()
        }
        return merged.summary
    }

    private fun readLocalImage(path: String): ByteArray? = runCatching { File(path).readBytes() }.getOrNull()

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size > 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()

    /**
     * 書き出しファイルを読むだけ。取り込む前に中身を見せるために使う。
     * この版で読めないカードは飛ばす（[readImportFile]）。
     */
    fun parseExchange(text: String): Result<CardExchange> = readImportFile(text).map { it.toExchange() }

    /** 書き出しファイルを全部取り込む。上書きになるものは上書きする。 */
    fun importExchange(text: String): Result<ImportSummary> =
        planImport(text).map { applyImport(it) }

    /**
     * [source] のうち、[cardIds] と [deckIds] に含まれるものだけを取り込む（null なら全て）。
     *
     * カードとデッキは ID が同じものを上書きするので、同じファイルを2回取り込んでも増えない。
     * まったく同じものは飛ばす（2回目はイラストのファイルも増えない）。
     * 属性・種族・カテゴリは同じ名前のものがあれば使い回し、無ければ追加する。
     */
    fun importSelection(
        source: CardExchange,
        cardIds: Set<String>?,
        deckIds: Set<String>?
    ): ImportSummary {
        val plan = planImport(library, ImportFile.of(source), ::readLocalImage)
        return applyImport(plan, ImportChoices(selectedCards = cardIds, selectedDecks = deckIds))
    }

    private companion object {
        /** 読めなかった library.json の写しの名前の頭。 */
        const val BROKEN_PREFIX = "library.broken-"
    }
}

/** 取り込んだイラストの長辺（px）。端末の写真をそのまま抱えると、容量も書き出しファイルも重くなる。 */
private const val MAX_IMAGE_SIZE = 1024

/** イラストの切り抜き。端末では [BitmapImageCropper]。テストでは、ファイルを写すだけのものに差し替える。 */
internal fun interface ImageCropper {
    /**
     * [sourcePath] の画像の矩形（0.0〜1.0）を切り抜いて [dir] に新しいファイルとして書き、その場所を返す。
     * 読めなければ null。元のファイルには触れない。
     */
    fun crop(sourcePath: String, left: Float, top: Float, width: Float, height: Float, dir: File): String?
}

/** 端末での切り抜き（BitmapFactory で読み、長辺 [MAX_IMAGE_SIZE]px に縮めて書く）。 */
private object BitmapImageCropper : ImageCropper {
    override fun crop(sourcePath: String, left: Float, top: Float, width: Float, height: Float, dir: File): String? {
        val source = BitmapFactory.decodeFile(sourcePath) ?: return null

        val x = (left * source.width).toInt().coerceIn(0, source.width - 1)
        val y = (top * source.height).toInt().coerceIn(0, source.height - 1)
        val w = (width * source.width).toInt().coerceIn(1, source.width - x)
        val h = (height * source.height).toInt().coerceIn(1, source.height - y)

        val cropped = Bitmap.createBitmap(source, x, y, w, h)
        val scaled = downscale(cropped)
        val path = writeBitmap(scaled, dir)
        if (scaled !== cropped) scaled.recycle()
        if (cropped !== source) cropped.recycle()
        source.recycle()
        return path
    }
}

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

/**
 * [dir] に新しい名前で保存する。
 *
 * 透過のある画像を JPEG にすると透明部分が黒く潰れてしまうので、
 * その場合は PNG で保存してアルファを残す。
 */
private fun writeBitmap(bitmap: Bitmap, dir: File): String {
    val transparent = bitmap.hasAlpha()
    val target = File(dir, "${newId()}." + if (transparent) "png" else "jpg")
    target.outputStream().use { output ->
        if (transparent) bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        else bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
    }
    return target.absolutePath
}

/** 属性などの名前が付けられなかった。message は画面にそのまま出せる文。 */
class MasterNameError(message: String) : Exception(message)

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
