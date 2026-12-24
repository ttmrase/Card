package com.cardforge.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.ConflictChoice
import com.cardforge.data.EffectImport
import com.cardforge.data.EffectImportChoices
import com.cardforge.data.EffectImportMessages
import com.cardforge.data.EffectImportPlan
import com.cardforge.data.EffectImportResult
import com.cardforge.data.ImportStatus
import com.cardforge.data.LibraryRepository
import com.cardforge.data.MAX_EFFECT_IMPORT_CHARS
import com.cardforge.data.SaveMessages
import com.cardforge.data.importReadFailureMessage
import com.cardforge.data.mergeEffectImport
import com.cardforge.data.outcomeLine
import com.cardforge.data.readImportText
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.EffectPreset
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

// ===========================================================================
// 保存した効果の書き出しと取り込みの、画面の部品。
//
//   rememberEffectSharer  … コピー・共有・ファイルに保存（1つでも、まとめてでも）
//   EffectExportSheet     … 書き出す効果を選ぶシート（最初は全部が選ばれている）
//   EffectImportFlow      … 取り込み：文を貼る／ファイルを選ぶ → 下見で扱いを選ぶ → 取り込む
//   announceEffectImport  … 取り込んだあとの知らせ（「元に戻す」付き）
//
// 文の形・読み方・手元との突き合わせ・断りの文・結果の文は data/EffectExchange.kt が作る。
// ここは選んだ内容を渡して、返ってきた文をそのまま出すだけ（よその人の文は信用しない、という判断は読む側にある）。
// ===========================================================================

/**
 * コピー・共有で一度に渡せる文の長さ（文字）。
 *
 * Android は、アプリの間で渡すもの（クリップボード・共有）の大きさを合わせて 1MB ほどに限っていて、超えるとアプリが落ちる。
 * 1文字は2バイトで運ばれるので、余裕を見て 20万文字まで。効果1つは数百〜数千文字なので、数十個までは収まる。
 * これを超えるまとめ書き出しは、ファイルに保存してもらう。
 */
internal const val MAX_SHARE_CHARS = 200_000

/**
 * 効果の文を、カードに付けたときの形で組み立てるときの、仮のカードの種類。
 * モンスターにする（魔法・罠だと、どの効果にも「【場所】フィールド」の行が頭に付き、はじめの数行の見本が場所の行で埋まる）。
 */
internal val EffectPreviewKind = CardKind.MONSTER

/** 保存した効果 [preset] の文（効果だけを持つ仮のカードにして、カードに出るのと同じ文を作る）。 */
internal fun presetText(preset: EffectPreset, master: MasterData, kind: CardKind = EffectPreviewKind): String =
    EffectTextRenderer.renderGenerated(CardDef(id = preset.id, name = preset.name, kind = kind, effect = preset.effect), master)

// ---------------------------------------------------------------------------
// 書き出す：コピー・共有・ファイル
// ---------------------------------------------------------------------------

/**
 * 保存した効果を外へ渡す係。どれも [ids] の効果（null なら全部）を1つの文にして渡す。
 *
 * - [copy] はクリップボードへ。済んだら知らせを出す。
 * - [share] は端末の「共有」（ほかのアプリを選ぶ画面）へ。
 * - [saveToFile] は保存先を選ばせて、ファイルに書く。済んだら知らせを出す。
 *
 * シートやダイアログの中から呼ぶときは、先に自分を閉じる（知らせは、後ろの画面の下に出るので）。
 */
@Stable
class EffectSharer internal constructor(
    private val onCopy: (Collection<String>?) -> Unit,
    private val onShare: (Collection<String>?) -> Unit,
    private val onFile: (Collection<String>?) -> Unit
) {
    fun copy(ids: Collection<String>? = null) = onCopy(ids)
    fun share(ids: Collection<String>? = null) = onShare(ids)
    fun saveToFile(ids: Collection<String>? = null) = onFile(ids)
}

/**
 * [EffectSharer] を作る。知らせは [snack] に出す。渡せなかったとき（大きすぎる・共有先が開けない・ファイルに書けない）の
 * 窓も、ここが出す。
 * 例: `val sharer = rememberEffectSharer(repository, snack)` → `sharer.copy(listOf(preset.id))`
 */
@Composable
fun rememberEffectSharer(repository: LibraryRepository, snack: SnackbarHostState): EffectSharer {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    var problem by remember { mutableStateOf<Pair<String, String>?>(null) }
    // ファイルに書く効果の ID。保存先を選んでいる間にアプリが裏で止められても、戻ってきたら書けるように残す。
    var pendingFile by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }

    fun export(ids: Collection<String>?) = repository.exportEffects(ids, LocalDate.now())

    /** 「「闇竜破壊」」か「保存した効果3個」。 */
    fun what(ids: Collection<String>?, count: Int): String {
        val only = if (count == 1) {
            val wanted = ids?.toSet()
            repository.library.effectPresets.firstOrNull { wanted == null || it.id in wanted }
        } else null
        return if (only != null) "「${only.name}」" else "保存した効果${count}個"
    }

    fun tooLarge(length: Int) {
        feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
        problem = "大きすぎて渡せません" to
            "まとめた文が大きすぎるので（${length}文字）、コピーや共有では渡せません。「ファイルに保存」で書き出してください。"
    }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val ids = pendingFile
        pendingFile = null
        if (uri == null || ids == null) return@rememberLauncherForActivityResult
        runCatching {
            val out = export(ids)
            // 書き出し先を開けなかったら（null）、何も書けていないので失敗として知らせる。
            val output = context.contentResolver.openOutputStream(uri) ?: error("書き出し先を開けない")
            output.use { it.write(out.text.toByteArray()) }
            out.count
        }.fold(
            onSuccess = { count -> scope.launch { snack.showMessage("${what(ids, count)}を、ファイルに書き出しました。") } },
            onFailure = {
                feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                problem = "書き出せませんでした" to SaveMessages.EXPORT_FAILED
            }
        )
    }

    problem?.let { (title, message) ->
        AppDialog(title = title, onDismiss = { problem = null }, dismissLabel = "閉じる") { Text(message) }
    }

    return remember(repository, snack, clipboard, context, feedback) {
        EffectSharer(
            onCopy = copy@{ ids ->
                val out = export(ids)
                if (out.count == 0) return@copy
                if (out.text.length > MAX_SHARE_CHARS) return@copy tooLarge(out.text.length)
                runCatching { clipboard.setText(AnnotatedString(out.text)) }.fold(
                    onSuccess = {
                        scope.launch { snack.showMessage("${what(ids, out.count)}をコピーしました。貼り付けて渡せます。") }
                    },
                    onFailure = {
                        feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                        problem = "コピーできませんでした" to "クリップボードに書けませんでした。「ファイルに保存」で書き出してください。"
                    }
                )
            },
            onShare = share@{ ids ->
                val out = export(ids)
                if (out.count == 0) return@share
                if (out.text.length > MAX_SHARE_CHARS) return@share tooLarge(out.text.length)
                runCatching {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, out.text)
                    }
                    context.startActivity(Intent.createChooser(send, "保存した効果を共有"))
                }.onFailure {
                    feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                    problem = "共有できませんでした" to "共有する先を開けませんでした。「コピー」して、貼り付けて渡してください。"
                }
            },
            onFile = file@{ ids ->
                val out = export(ids)
                if (out.count == 0) return@file
                // 「全部」も、いまある効果の ID にして覚える（保存先を選んでいる間に効果が増えても、選んだときのものを書く）。
                val wanted = ids?.toSet()
                pendingFile = ArrayList(repository.library.effectPresets.filter { wanted == null || it.id in wanted }.map { it.id })
                fileLauncher.launch(out.fileName)
            }
        )
    }
}

/**
 * 書き出す効果を選ぶシート。最初は全部が選ばれている（そのまま「ファイルに保存」で、全部の書き出し）。
 * ボタンを押すと、シートを下げて [sharer] に渡す（知らせは後ろの画面の下に出るので、シートを開いたままにしない）。
 */
@Composable
fun EffectExportSheet(
    presets: List<EffectPreset>,
    master: MasterData,
    sharer: EffectSharer,
    onDismiss: () -> Unit
) {
    val selected = remember { mutableStateListOf<String>().apply { addAll(presets.map { it.id }) } }
    val all = selected.size == presets.size
    // 選んだものを、一覧の順（ライブラリの順）で渡す。
    fun chosen(): List<String> = presets.map { it.id }.filter { it in selected }

    AppSheet(
        onDismiss = onDismiss,
        title = "書き出す効果を選ぶ",
        dismissOnOutsideTap = false,
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        bottomAction = { close ->
            OutlineButton("やめる") { close() }
            PrimaryButton("ファイルに保存", Modifier.weight(1f), enabled = selected.isNotEmpty()) {
                val ids = chosen()
                close()
                sharer.saveToFile(ids)
            }
        }
    ) { close ->
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                // 題の下・固定した行の上で、箱が横一文字に切れて見えないように。
                .scrollEdgeFade(listState, Surface1),
            state = listState,
            contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            item(key = "#head") {
                ImportGroupTitle(
                    "保存した効果", presets.size,
                    "効果が使っている属性・種族・カテゴリ・カウンターの名前も、一緒に入ります。"
                ) {
                    TextAction(if (all) "すべて外す" else "すべて選ぶ", Modifier.flushEnd()) {
                        selected.clear()
                        if (!all) selected.addAll(presets.map { it.id })
                    }
                }
            }
            items(presets, key = { rowKey("effect", it.id) }) { preset ->
                ImportCheckRow(
                    title = preset.name,
                    supporting = remember(preset, master) { presetText(preset, master) },
                    checked = preset.id in selected,
                    leading = null,
                    onLabel = "書き出す",
                    offLabel = "書き出さない",
                    onToggle = { if (preset.id in selected) selected.remove(preset.id) else selected.add(preset.id) }
                )
            }
        }

        // 選んだ数と、ファイルにしない渡し方。一覧を送っても見えるよう、ボタンのすぐ上に固定する。
        HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.sm),
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            Text(
                "選んだ効果 ${selected.size} / ${presets.size}",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = GoldBright
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                SecondaryButton("コピー", Modifier.weight(1f), enabled = selected.isNotEmpty(), icon = Icons.Rounded.ContentCopy) {
                    val ids = chosen()
                    close()
                    sharer.copy(ids)
                }
                SecondaryButton("共有", Modifier.weight(1f), enabled = selected.isNotEmpty(), icon = Icons.Rounded.Share) {
                    val ids = chosen()
                    close()
                    sharer.share(ids)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 取り込む：文を貼る／ファイルを選ぶ → 下見 → 取り込む
// ---------------------------------------------------------------------------

/** 貼り付けの欄にそのまま出す文の長さの上限。これより長い文は、欄には出さずに持っておく（長い文を欄に入れると重い）。 */
private const val PASTE_FIELD_MAX = 20_000

/** これより長い文は、画面を止めないよう、裏で読む。 */
private const val READ_IN_BACKGROUND_FROM = 100_000

/**
 * 保存した効果の取り込み。まず文を受け取る窓（貼り付ける欄・コピーした文を貼り付け・ファイルから選ぶ）を出し、
 * 読めたら下見のシート（[EffectImportPreviewSheet]）に替わる。読めなかったら、断りの文をそのまま出す（欄の文は残る）。
 *
 * 「取り込む」を押すと、ここで取り込み（1回の変更。[LibraryRepository.undo] で戻せる）、[onClose] のあと [onImported] を呼ぶ。
 * 結果の知らせは、呼ぶ側が自分の知らせの置き場に出す（`scope.announceEffectImport(repository, snack, feedback, result)`）。
 * このフローは閉じると画面から外れるので、知らせをここから出すと、出たとたんに消えてしまう。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EffectImportFlow(
    repository: LibraryRepository,
    onClose: () -> Unit,
    onImported: (EffectImportResult) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val focus = LocalFocusManager.current

    // 欄の文。長すぎる文（ファイル・長い貼り付け）は held に持ち、欄には出さない。
    var text by rememberSaveable { mutableStateOf("") }
    var held by remember { mutableStateOf<String?>(null) }
    var heldFrom by remember { mutableStateOf("") }
    var refusal by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<EffectImportPlan?>(null) }

    fun accept(incoming: String, from: String) {
        refusal = null
        if (incoming.length > PASTE_FIELD_MAX) {
            held = incoming
            heldFrom = from
            text = ""
        } else {
            held = null
            text = incoming
        }
    }

    fun read(source: String) {
        if (reading) return
        reading = true
        refusal = null
        // 欄から離れる（キーボードを下げる）。結果や断りの文が、キーボードの陰にならないように。
        focus.clearFocus()
        scope.launch {
            // 読むのも突き合わせるのも、例外を投げない（断るときは、画面にそのまま出せる文を返す）。
            val result = if (source.length >= READ_IN_BACKGROUND_FROM) {
                withContext(Dispatchers.Default) { repository.planEffectImport(source) }
            } else repository.planEffectImport(source)
            reading = false
            result.fold(
                onSuccess = { plan = it },
                onFailure = {
                    feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                    refusal = it.message ?: EffectImportMessages.UNEXPECTED
                }
            )
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 大きさに上限のある読み方（超えたら、そう言う文が返る）。ここでは何も書かない。
        val read = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                readImportText(it, MAX_EFFECT_IMPORT_CHARS, EffectImportMessages.TOO_LARGE)
            }
        }.getOrNull()
        val content = read?.getOrNull()
        if (content == null) {
            feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
            refusal = importReadFailureMessage(read?.exceptionOrNull())
        } else {
            // ファイルの中身は欄に出さない（選んだファイルを読んだ、とだけ言う）。
            held = content
            heldFrom = "選んだファイル"
            text = ""
            read(content)
        }
    }

    val current = plan
    if (current == null) {
        AppDialog(
            title = "保存した効果を取り込む",
            onDismiss = onClose,
            dismissOnOutsideTap = false,
            buttons = {
                PrimaryButton(
                    "読み込む",
                    Modifier.fillMaxWidth(),
                    enabled = !reading && (held != null || text.isNotBlank()),
                    loading = reading
                ) { read(held ?: text) }
                TextAction("やめる", Modifier.fillMaxWidth(), onClick = onClose)
            }
        ) {
            val message = refusal
            if (message != null) {
                // 断りの文は、読む側が作ったものをそのまま出す（2行目からは、読めなかった効果とその理由）。
                // いちばん上に置き、出たらそこまで送る（小さな画面では、下に置くと欄とボタンの陰になって気づけない）。
                val shown = remember { BringIntoViewRequester() }
                LaunchedEffect(message) {
                    // 帯の大きさが決まってから送る（文が替わった直後は、前の文の大きさのままになっている）。
                    withFrameNanos { }
                    shown.bringIntoView()
                }
                InfoBanner(message, Modifier.bringIntoViewRequester(shown), tone = BannerTone.Danger)
            } else {
                Text("ほかの人が書き出した効果の文を貼り付けるか、書き出したファイルを選びます。取り込む前に、中身を確かめられます。")
            }
            SecondaryButton(
                "コピーした文を貼り付け",
                Modifier.fillMaxWidth(),
                enabled = !reading,
                icon = Icons.Rounded.ContentPaste
            ) {
                val clip = runCatching { clipboard.getText()?.text }.getOrNull().orEmpty()
                if (clip.isBlank()) {
                    feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                    refusal = "クリップボードに文がありません。書き出した文をコピーしてから、もう一度押してください。"
                } else {
                    accept(clip, "貼り付けた文")
                    read(clip)
                }
            }
            OutlineButton("ファイルから選ぶ", Modifier.fillMaxWidth(), enabled = !reading, icon = Icons.Rounded.FolderOpen) {
                fileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
            AppTextField(
                value = text,
                onValueChange = { accept(it, "貼り付けた文") },
                label = "書き出した文",
                placeholder = "ここに貼り付けてもかまいません",
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            held?.let { long ->
                HelpLine("${heldFrom}（${long.length}文字）を受け取りました。長いので、欄には出していません。")
            }
        }
    } else {
        EffectImportPreviewSheet(
            plan = current,
            onDismiss = onClose,
            onConfirm = { choices ->
                // 下見の後にライブラリが変わっていれば、applyEffectImport が下見をやり直す。
                val result = repository.applyEffectImport(current, choices)
                onClose()
                onImported(result)
            }
        )
    }
}

/**
 * 保存した効果を取り込んだあとの知らせ。端末に書けたのを確かめてから、結果の文（取り込みの側が作ったもの）を出す。
 * 何かが変わっていれば「元に戻す」を付ける（押すと、取り込む前とまったく同じに戻る）。
 * 取り込み（[LibraryRepository.applyEffectImport]）のすぐあとに呼ぶ（そのときの控えを、この取り込みのものとして覚える）。
 * 例: `onImported = { scope.announceEffectImport(repository, snack, feedback, it) }`
 */
fun CoroutineScope.announceEffectImport(
    repository: LibraryRepository,
    snack: SnackbarHostState,
    feedback: Feedback,
    result: EffectImportResult
) {
    // この取り込みの控え。知らせの文で見分けると、同じ文の取り込みが続いたとき（効果を1つずつ2回、など）に、
    // 前の知らせが閉じるときに後の取り込みの控えを捨ててしまい、出ている「元に戻す」が効かなくなる（レビュー RX-5）。
    val record = repository.undoToken?.takeIf { result.changedLibrary && repository.undoMessage == result.message }
    launch {
        val saved = repository.awaitSaved()
        if (!saved) feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
        else if (result.changedLibrary) feedback.both(Sfx.SAVE, Haptic.CONFIRM)
        val message = result.reportAfterSave(saved)
        // この取り込みの控えが残っているときだけ、戻せる。
        val undoable = record != null && repository.undoToken === record
        if (!undoable) {
            snack.showMessage(message, millis = 6000L)
        } else if (snack.showMessage(message, "元に戻す", 8000L)) {
            if (repository.undo(record)) {
                feedback.sound(Sfx.UI_CONFIRM)
                snack.showMessage("取り込みを元に戻しました。")
            } else {
                // 知らせが出ている間に、ほかの変更が入った（戻すと、その変更まで消えてしまう）。
                snack.showMessage("ほかの変更をしたあとなので、元に戻せませんでした。")
            }
        } else {
            // 知らせが閉じた（時間で、または次の知らせに押し出されて）。この取り込みの控えだけを捨てる。
            repository.forgetUndo(record)
        }
    }
}

/** 3つの扱いの呼び名（チップに出す）。カードの取り込みと同じ言い方。 */
private val ConflictChoice.effectLabel: String
    get() = when (this) {
        ConflictChoice.OVERWRITE -> "上書き"
        ConflictChoice.KEEP_BOTH -> "両方残す"
        ConflictChoice.SKIP -> "飛ばす"
    }

private val ConflictOrder = listOf(ConflictChoice.OVERWRITE, ConflictChoice.KEEP_BOTH, ConflictChoice.SKIP)

/** 効果1つに並べる確かめの数の上限（よその人の文は、いくらでも長くできる）。 */
private const val MAX_NOTES_PER_EFFECT = 3

/**
 * 保存した効果の取り込みの下見。文の中身のまとめ・知らせ、効果1つずつの手元との関係・効果の文・確かめで言われること、
 * 足す属性などを見せ、扱いを選ばせる。「取り込む」で [onConfirm] に選んだ内容が渡る。ここでは何も書かない。
 *
 * 初めの扱いは、取り込みの側の決まりのまま：新しい効果は取り込む、同じ名前で中身の違う効果は「両方残す」
 * （よその人の効果で、手元の効果を黙って置き換えない）、同じ効果は「飛ばす」。
 */
@Composable
fun EffectImportPreviewSheet(
    plan: EffectImportPlan,
    onDismiss: () -> Unit,
    onConfirm: (EffectImportChoices) -> Unit
) {
    var choices by remember(plan) { mutableStateOf(EffectImportChoices()) }
    val conflicts = remember(plan) { plan.conflictEffects }
    val fresh = remember(plan) { plan.newEffects }
    val same = remember(plan) { plan.sameEffects }
    // 足す属性などと、名前の書き方が違う手元の項目に合わせるもの（まったく同じ名前のものは、言うまでもないので出さない）。
    val masterLines = remember(plan) {
        plan.master.filter { it.existing == null || it.existing.name != it.incoming.name }.map { it.text }
    }
    // この内容で取り込むと何が起きるか（本番と同じ計算を、何も書かずに通す）。
    val outcome = remember(plan, choices) { mergeEffectImport(plan.base, plan, choices).result }
    val outcomeLine = remember(plan, choices) { plan.outcomeLine(choices) }

    fun isTaken(item: EffectImport) = choices.isSelected(item.index)
    fun toggle(item: EffectImport) {
        val now = choices.selected ?: plan.effects.map { it.index }.toSet()
        choices = choices.copy(selected = if (item.index in now) now - item.index else now + item.index)
    }

    AppSheet(
        onDismiss = onDismiss,
        title = "取り込む効果を選ぶ",
        dismissOnOutsideTap = false,
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        bottomAction = { close ->
            OutlineButton("やめる") { close() }
            PrimaryButton("取り込む", Modifier.weight(1f), enabled = outcome.changedLibrary) { onConfirm(choices) }
        }
    ) { _ ->
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                // 題の下・固定した行の上で、箱が横一文字に切れて見えないように。
                .scrollEdgeFade(listState, Surface1),
            state = listState,
            contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            item(key = "#summary") {
                EvenText("この文には：${plan.summary}", style = MaterialTheme.typography.bodyMedium, color = OnSurface)
            }
            items(plan.notes.size, key = { "#note-$it" }) { i ->
                InfoBanner(plan.notes[i], tone = BannerTone.Notice)
            }

            if (conflicts.isNotEmpty()) {
                item(key = "#conflict-head") {
                    ImportGroupTitle(
                        "同じ名前で、中身の違う効果",
                        conflicts.size,
                        "上書き＝手元の効果を、この文の中身に替える／両方残す＝手元は残し、別の名前で足す／飛ばす＝取り込まない。"
                    )
                }
                if (conflicts.size > 1) {
                    item(key = "#conflict-all") {
                        FlowRowSimple {
                            ConflictOrder.forEach { choice ->
                                ActionChip("すべて${choice.effectLabel}", icon = null) {
                                    // まとめて選ぶ。同じ効果の行で選んだ扱いは、そのまま残す。
                                    val keep = choices.choices.filterKeys { index -> same.any { it.index == index } }
                                    choices = choices.withAllConflicts(choice).copy(choices = keep)
                                }
                            }
                        }
                    }
                }
                items(conflicts, key = { rowKey("effect", it.index.toString()) }) { item ->
                    EffectImportCard(plan, item) {
                        ChoiceChipRow(
                            items = ConflictOrder,
                            selected = choices.forItem(item),
                            itemLabel = { it.effectLabel },
                            onSelect = { choices = choices.with(item.index, it) }
                        )
                    }
                }
            }

            if (fresh.isNotEmpty()) {
                item(key = "#new-head") {
                    ImportGroupTitle("新しい効果", fresh.size, "手元に無い効果です。取り込まないものは、チェックを外します。") {
                        val allIn = fresh.all(::isTaken)
                        TextAction(if (allIn) "すべて外す" else "すべて選ぶ", Modifier.flushEnd()) {
                            val now = choices.selected ?: plan.effects.map { it.index }.toSet()
                            val ids = fresh.map { it.index }.toSet()
                            choices = choices.copy(selected = if (allIn) now - ids else now + ids)
                        }
                    }
                }
                items(fresh, key = { rowKey("effect", it.index.toString()) }) { item ->
                    EffectImportCard(plan, item) {
                        LabeledCheckbox("この効果を取り込む", checked = isTaken(item)) { toggle(item) }
                    }
                }
            }

            if (masterLines.isNotEmpty()) {
                item(key = "#master") {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ImportGroupTitle("属性・種族など", masterLines.size, "取り込む効果が使っているものだけを足します。")
                        masterLines.forEach { line ->
                            Text("・$line", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                        }
                    }
                }
            }

            if (same.isNotEmpty()) {
                item(key = "#same-head") {
                    ImportGroupTitle("手元にある効果", same.size, "中身が手元と同じです。そのままなら、取り込みません（飛ばす）。")
                }
                items(same, key = { rowKey("effect", it.index.toString()) }) { item ->
                    val renames = item.existing != null && item.existing.name != item.incoming.name
                    EffectImportCard(plan, item, showText = false) {
                        ChoiceChipRow(
                            // 中身は同じなので、「上書き」は名前を替えるだけ。名前も同じなら、選ばせない。
                            items = if (renames) listOf(ConflictChoice.SKIP, ConflictChoice.OVERWRITE, ConflictChoice.KEEP_BOTH)
                            else listOf(ConflictChoice.SKIP, ConflictChoice.KEEP_BOTH),
                            selected = choices.forItem(item),
                            itemLabel = {
                                when (it) {
                                    ConflictChoice.SKIP -> "飛ばす"
                                    ConflictChoice.OVERWRITE -> "名前を「${item.incoming.name}」にする"
                                    ConflictChoice.KEEP_BOTH -> "もう1つ足す"
                                }
                            },
                            onSelect = { choices = choices.with(item.index, it) }
                        )
                    }
                }
            }
        }

        // これから起きること。一覧を送っても見えるよう、ボタンのすぐ上に固定する。
        HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
        EvenText(
            outcomeLine,
            style = MaterialTheme.typography.labelMedium,
            color = if (outcome.changedLibrary) GoldBright else OnSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.sm)
        )
    }
}

/**
 * 下見の効果1つの箱。名前、手元との関係、効果の文（[showText]）、この効果についての知らせ・確かめ、その下に扱いを選ぶ [choice]。
 * 同じ名前で中身の違う効果は、手元の効果の文も並べる（見比べて選べるように）。
 */
@Composable
private fun EffectImportCard(
    plan: EffectImportPlan,
    item: EffectImport,
    showText: Boolean = true,
    choice: @Composable () -> Unit
) {
    ListCard(onClick = null) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Column {
                Text(item.incoming.name, style = MaterialTheme.typography.titleMedium, color = OnSurface)
                EvenText(
                    item.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.status == ImportStatus.CONFLICT) GoldBright else OnSurfaceVariant
                )
            }
            if (showText) {
                // 足せるカードの種類の文で見せる（モンスターに足せない効果を、モンスターの文で見せない）。
                val kind = item.usableOn.let { kinds -> if (EffectPreviewKind in kinds) EffectPreviewKind else kinds.firstOrNull() }
                    ?: EffectPreviewKind
                FoldedEffectText(remember(plan, item, kind) { plan.render(item, kind) })
                if (item.status == ImportStatus.CONFLICT && item.existing != null) {
                    FieldCaption("手元の「${item.existing.name}」")
                    FoldedEffectText(remember(plan, item, kind) { presetText(item.existing, plan.base.master, kind) })
                }
            }
            EffectImportNotes(item)
            choice()
        }
    }
}

/** 効果の文を、はじめの3行だけ見せる。入りきらなければ「全文を見る」。 */
@Composable
internal fun FoldedEffectText(text: String, modifier: Modifier = Modifier, lines: Int = 3) {
    if (text.isBlank()) {
        HelpLine("（効果の文がありません）", modifier)
        return
    }
    var open by remember(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Column(modifier) {
        // 開いても、行数には上限を置く（よその人の文は、いくらでも長くできる）。
        EffectTextView(text, maxLines = if (open) 60 else lines, onCut = { if (!open) cut = it })
        if (cut || open) {
            TextAction(if (open) "たたむ" else "全文を見る", Modifier.flushStart()) { open = !open }
        }
    }
}

/**
 * 取り込む効果についての知らせ：読むときに起きたこと（知らない指定を除いた・名前を切った・トークンが無い）、
 * カードに付けたときに確かめが言うこと、足せないカードの種類。文はどれも取り込みの側が作ったもの。
 */
@Composable
private fun EffectImportNotes(item: EffectImport) {
    if (item.notes.isEmpty() && item.checks.isEmpty() && item.appendProblems.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        item.notes.forEachIndexed { i, note ->
            // 知らない指定を除いて読んだ効果は、作った人の思ったとおりに動かないことがある。目立たせる。
            if (item.unknownFields && i == 0) InfoBanner(note, tone = BannerTone.Notice)
            else CheckNote(CheckLevel.Note, note)
        }
        if (item.checks.isNotEmpty()) {
            HelpLine(
                if (item.checks.any { it.blocking }) "カードに付けたあと、直さないと保存できないところがあります。"
                else "カードに付けると、確かめで次のことを言われます。"
            )
            item.checks.take(MAX_NOTES_PER_EFFECT).forEach { check ->
                CheckNote(check.issue.checkLevel, check.text)
            }
            if (item.checks.size > MAX_NOTES_PER_EFFECT) {
                HelpLine("ほか${item.checks.size - MAX_NOTES_PER_EFFECT}件。取り込んだあと、カードに付けると全部見られます。")
            }
        }
        item.appendProblems.forEach { problem ->
            CheckNote(CheckLevel.Note, problem.text)
        }
        if (item.appendProblems.isNotEmpty() && item.usableOn.isNotEmpty()) {
            HelpLine("足せるカードの種類：" + item.usableOn.joinToString("・") { it.label })
        }
    }
}
