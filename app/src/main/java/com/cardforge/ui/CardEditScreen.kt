package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.data.MasterKind
import com.cardforge.data.checkName
import com.cardforge.data.entries
import com.cardforge.data.masterUsage
import com.cardforge.data.togglingCategory
import com.cardforge.data.withoutOwnEntry
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 確かめの一覧を、何のために開いたか。 */
private enum class CheckSheet {
    /** 上のバーのボタンから。見るだけ。 */
    BROWSE,

    /** 保存を押したが、保存できない問題がある。 */
    BLOCKED,

    /** 保存を押した。保存はできるが、まだ見せていない注意がある。 */
    CONFIRM
}

/**
 * カードの編集画面。
 *
 * 「基本」「効果」「テキスト」の3つのタブに分け、下のバーに、編集中のカードの小さな絵・名前・保存のボタンを置く。
 * 下書き（card）はタブの上で1つだけ持つので、どのタブで書き換えても、保存と「保存していない変更」の確認は同じに働く。
 *
 * 確かめ（model/CardValidation.kt の checkBeforeSave）は、下書きが変わるたびにやり直して、
 * - 指している欄・行のすぐそば（文は確かめる側のもの）
 * - タブの印と、上のバーのボタンの件数
 * - 保存を押したときの一覧（保存できない問題があれば保存せず、注意だけなら一度見せてから保存できる）
 * に出す。一覧の「その欄へ」は、タブを替え、畳んである箱を開け、その欄まで送って光らせる。
 */
@Composable
fun CardEditScreen(
    repository: LibraryRepository,
    cardId: String?,
    onBack: () -> Unit
) {
    val library = repository.library
    val master = library.master
    val original = remember(cardId) { cardId?.let { library.card(it) } }

    // 書き換えたかどうかを見るための、開いたときの中身。
    // 下書きと同じく保存状態に残す（新しいカードの ID が作り直されて、何もしていないのに
    // 「保存していない変更があります」と聞かれないように）。
    val initial = rememberSaveable(cardId, saver = CardDefDraftSaver) {
        original ?: CardDef(
            id = newId(),
            name = "",
            kind = CardKind.MONSTER,
            attributeId = master.attributes.firstOrNull()?.id,
            raceId = master.races.firstOrNull()?.id,
            atk = 1500,
            def = 1200
        )
    }
    // 編集中の下書き。画像を選んでいる間などにアプリが裏で終了されても戻ってくるよう、保存状態に残す。
    var card by rememberSaveable(cardId, stateSaver = CardDefDraftSaver) { mutableStateOf(initial) }
    var managingMaster by remember { mutableStateOf<MasterKind?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    var cropTarget by remember { mutableStateOf<String?>(null) }
    var savingPreset by remember { mutableStateOf(false) }
    var loadingPreset by remember { mutableStateOf(false) }
    var copyingFromCards by remember { mutableStateOf(false) }
    // 人からもらった効果の取り込み（文を貼っている途中で画面を作り直されても、開いたままにする）。
    var importingEffects by rememberSaveable { mutableStateOf(false) }
    var pendingReplace by remember { mutableStateOf<EffectPreset?>(null) }
    var confirmingClearEffect by remember { mutableStateOf(false) }
    var confirmingDropOverride by remember { mutableStateOf(false) }
    var confirmingRegenerate by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val nav = LocalAppNav.current
    val snack = remember { SnackbarHostState() }
    // 保存した効果を1つ、文にして人に渡す係（コピー・共有）。
    val effectSharer = rememberEffectSharer(repository, snack)
    val anchors = remember { EditorAnchors() }
    val effectState = remember { EffectEditorState() }
    val nameFocus = remember { FocusRequester() }

    var tabIndex by rememberSaveable { mutableIntStateOf(EditorTab.BASIC.ordinal) }
    val tab = EditorTab.entries[tabIndex]
    val basicScroll = rememberScrollState()
    val effectScroll = rememberScrollState()
    val textScroll = rememberScrollState()
    // 「召喚のしかた」の箱。null は、まだ触っていない（中に何か書いてあれば開いている）。
    var summonOpen by remember { mutableStateOf<Boolean?>(null) }

    // 確かめ。下書きが変わるたびにやり直す（1枚 1ms に満たない）。保存するときと同じ形（名前の前後の空白を除く）を見る。
    val check = remember(card, library) { checkBeforeSave(card, library) }
    val found = remember(check) { EditorIssues(check.issues) }
    val lines = remember(card, master) { clauseLines(card, master) }
    var checkSheet by remember { mutableStateOf<CheckSheet?>(null) }
    // もう見た注意。開いたときからあった注意は、前に保存したときのままなので、保存のたびには聞き直さない
    // （タブの印・上のバーの件数・欄のそばには出ている）。
    var acknowledged by remember(cardId) {
        mutableStateOf(checkBeforeSave(initial, library).warnings.map(::issueKey).toSet())
    }
    // カード名が空のことは、名前を打ち始める前から赤くは言わない。保存を押すか、いちど打ってから消したら言う。
    var saveTried by rememberSaveable { mutableStateOf(false) }
    var nameTouched by rememberSaveable { mutableStateOf(false) }
    // 新しいカードは、何か書くか保存を押すまで、印も注意も出さない（開いたとたんに「！」が付いているのは、うるさいだけ）。
    val issues = if (original == null && card == initial && !saveTried) EditorIssues.None else found

    // この編集で作った絵のファイル（取り込み・切り抜き）。下書きが指しているかもしれないので、画面を閉じるまで消さない。
    // 閉じるときに、残るカードが使わないものを片付けに回す（finish）。下書きと同じく保存状態に残す。
    var createdImages by rememberSaveable(cardId, stateSaver = ImagePathsSaver) { mutableStateOf(emptyList<String>()) }

    /**
     * 下書きを書き換える。[undoMessage] を渡すと（消す操作）、「元に戻す」の付いた知らせを出す。
     * ほかの書き換えをしたら、前の「元に戻す」は取り下げる（戻すと、あとの書き換えまで消えてしまうので）。
     */
    fun edit(next: CardDef, undoMessage: String? = null) {
        val before = card
        if (next == before) return
        card = next
        if (undoMessage == null) {
            snack.currentSnackbarData?.dismiss()
            return
        }
        // 消したことの手応え（低い音と、軽い振動）。
        feedback.both(Sfx.DELETE, Haptic.TAP)
        scope.launch {
            if (snack.showMessage(undoMessage, "元に戻す") && card == next) {
                card = before
                // 効果の数が戻るので、番号で覚えた開け閉めを捨てる。
                effectState.structureChanged()
                feedback.sound(Sfx.UI_CONFIRM)
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val path = repository.importImage(uri)
            if (path != null) {
                createdImages = createdImages + path
                edit(card.copy(imagePath = path))
                // 取り込んだ直後に切り抜き画面を出す。
                cropTarget = path
            } else {
                error = "画像の読み込みに失敗しました。"
            }
        }
    }

    /** 画面を閉じる。[kept] は閉じた後にライブラリに残るこのカード（破棄した新しいカードなら null）。 */
    fun finish(kept: CardDef?) {
        repository.releaseImages(editorImagesToRelease(createdImages, kept))
        createdImages = emptyList()
        onBack()
    }

    // 新しく作ったカードを初めて保存できたときに、できあがった札を一瞬見せる（その札。null なら出していない）。
    var finishedCard by remember { mutableStateOf<CardDef?>(null) }
    // 新しいカードの最初の保存で、書き終わりを待っている間と、できあがった札を見せている間。
    // この間は、もう一度の保存も「戻る」の問いも始めない（続けて押しても、二重に保存・二重に閉じないように）。
    var committing by remember { mutableStateOf(false) }

    /** できあがりの一瞬を終えて、画面を閉じる（時間が来たとき・どこかを押したとき・「戻る」のどれで呼ばれても1回だけ）。 */
    fun closeFinished() {
        val done = finishedCard ?: return
        finishedCard = null
        committing = false
        finish(done)
    }

    /** 確かめを通ったカードを保存して閉じる。 */
    fun commit() {
        if (committing) return
        // 保存する形（前後の空白を除いた名前）。保存前の確かめ（checkBeforeSave）も同じ形を見ている。
        val saved = card.asSaved()
        repository.upsertCard(saved)
        checkSheet = null
        if (original != null) {
            // いつもの保存は、待たせずにすぐ戻る。端末に書けたのを確かめてから、保存の音を返す（書くのは数ミリ秒で済む）。
            // 画面が閉じるとこの画面の仕事は取り消されるので、音を返す所だけは取り消されないようにして、その場で始める。
            // 書けなかったときは、戻った先の一覧に「保存できませんでした」の帯が出る。
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM)
                    else feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                }
            }
            finish(saved)
            return
        }
        // 新しく作ったカードの最初の保存だけは、書けたのを確かめてから、できあがった札を一瞬見せて戻る
        // （書けなかったのに「できました」とは言わない。そのときは一覧の帯に任せて、すぐ戻る）。
        committing = true
        scope.launch {
            if (repository.awaitSaved()) {
                feedback.both(Sfx.SAVE, Haptic.CONFIRM)
                finishedCard = saved
            } else {
                feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                committing = false
                finish(saved)
            }
        }
    }

    /** 保存のボタン。保存できない問題があれば一覧を出して止め、まだ見せていない注意があれば見せてから保存する。 */
    fun save() {
        saveTried = true
        when {
            !check.canSave -> {
                feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                checkSheet = CheckSheet.BLOCKED
            }

            unseenWarnings(check.warnings, acknowledged).isNotEmpty() -> checkSheet = CheckSheet.CONFIRM
            else -> commit()
        }
    }

    // ---- 確かめの「その欄へ」 ----
    var jump by remember { mutableStateOf<Pair<Int, JumpPlan>?>(null) }
    fun jumpTo(target: IssueTarget) {
        val plan = jumpPlan(target)
        tabIndex = plan.tab.ordinal
        if (plan.openSummonRules) summonOpen = true
        effectState.reveal(plan)
        jump = ((jump?.first ?: 0) + 1) to plan
    }
    LaunchedEffect(jump) {
        val plan = jump?.second ?: return@LaunchedEffect
        // タブの中身と、開けた箱が組まれるのを待つ（確かめの一覧が下がりきるのも）。
        delay(JUMP_DELAY_MILLIS)
        // カード名は、そのまま打てるようにする。
        if (plan.anchors.firstOrNull() == NAME_ANCHOR) runCatching { nameFocus.requestFocus() }
        anchors.show(plan.anchors)
    }

    // 保存していない書き換えがあるまま画面を離れようとしたら、一度確かめる。
    val unsaved = card != initial
    var confirmingLeave by remember { mutableStateOf(false) }
    fun leave() {
        when {
            // できあがりの一瞬の間の「戻る」は、先へ進むだけ。
            finishedCard != null -> closeFinished()
            // 新しいカードの書き終わりを待っている数ミリ秒は、保存の側が閉じる。
            committing -> Unit
            unsaved -> confirmingLeave = true
            else -> finish(original)
        }
    }
    // 変えていなくても、この編集で作った絵があれば「戻る」を受けて片付ける（取り込んだ絵を削除した、など）。
    BackHandler(enabled = unsaved || createdImages.isNotEmpty()) { leave() }

    val manageCounters: () -> Unit = remember { { managingMaster = MasterKind.COUNTER } }

    CompositionLocalProvider(
        // 属性・種族の名前を、いまのライブラリから引く（この画面の中で足した・名前を変えたものも、絵にすぐ出るように）。
        LocalMasterData provides master,
        LocalEditorAnchors provides anchors,
        LocalManageCounters provides manageCounters
    ) {
        ScreenScaffold(
            title = if (original == null) "カードを作成" else "カードを編集",
            onBack = ::leave,
            actions = {
                CheckButton(issues) { checkSheet = CheckSheet.BROWSE }
                IconButton(onClick = { nav.openHelp(HelpTopic.EFFECT_TEXT) }) {
                    Icon(
                        Icons.AutoMirrored.Rounded.HelpOutline,
                        contentDescription = "効果の書き方を見る",
                        tint = OnSurfaceVariant
                    )
                }
            },
            bottomBar = {
                EditorBottomBar(
                    card = card,
                    master = master,
                    onPreview = { previewing = true },
                    onSave = ::save
                )
            },
            snackbarHost = { AppSnackbarHost(snack) }
        ) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                EditorTabs(tab, issues) { tabIndex = it.ordinal }
                // 端末に書けていない変更があるときの知らせ。どのタブにいても見える所に出す（書けていれば何も出ない）。
                if (repository.saveFailed) {
                    SaveFailedBanner(repository, Modifier.padding(start = Space.lg, end = Space.lg, top = Space.sm))
                }
                when (tab) {
                    EditorTab.BASIC -> TabBody(basicScroll, snack) {
                        BasicTab(
                            card = card,
                            master = master,
                            issues = issues,
                            showNameError = saveTried || nameTouched,
                            nameFocus = nameFocus,
                            summonOpen = summonOpen,
                            onSummonOpen = { summonOpen = it },
                            onEdit = { edit(it) },
                            onNameEdited = { nameTouched = true },
                            onPickImage = {
                                imagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onCrop = { cropTarget = it },
                            onManage = { managingMaster = it }
                        )
                    }

                    EditorTab.EFFECT -> TabBody(effectScroll, snack) {
                        EffectTab(
                            card = card,
                            master = master,
                            library = library,
                            issues = issues,
                            state = effectState,
                            lines = lines,
                            onEdit = { next, undo ->
                                val created = card.effect == null && next.effect != null
                                edit(next, undo)
                                // 効果を作ったら、できた効果①の箱まで送る。作ったとたんに読みかたの案内が上に出るので、
                                // 小さな画面・大きな文字では、できた箱が画面の下に隠れて、何も起きなかったように見える。
                                if (created && EFFECT_LEGEND_HINT !in repository.settings.seenHints) {
                                    jumpTo(IssueTarget.Clause(0))
                                }
                            },
                            // 効果の文の読みかたの案内は、閉じるまで出す（閉じたことは設定に覚える）。
                            showLegend = EFFECT_LEGEND_HINT !in repository.settings.seenHints,
                            onCloseLegend = {
                                repository.updateSettings { it.copy(seenHints = it.seenHints + EFFECT_LEGEND_HINT) }
                            },
                            onOpenGuide = { nav.openHelp(HelpTopic.EFFECT_TEXT) },
                            onSavePreset = { savingPreset = true },
                            onLoadPreset = { loadingPreset = true },
                            onCopyFromCards = { copyingFromCards = true },
                            onImportEffects = { importingEffects = true },
                            onClearEffect = {
                                // 中身のある効果を消すときだけ、先に確かめる（どちらも「元に戻す」は出る）。
                                if (card.effect?.isEmpty == false) confirmingClearEffect = true
                                else edit(card.copy(effect = null), "効果を消しました。")
                            }
                        )
                    }

                    EditorTab.TEXT -> TabBody(textScroll, snack) {
                        TextTab(
                            card = card,
                            master = master,
                            issues = issues,
                            onEdit = { edit(it) },
                            onRegenerate = {
                                // 書き直した文が残っているなら、置き換える前に確かめる（すぐ隣の「手直しをやめる」と同じ扱い。
                                // どちらも書き直した文を消すので、押し間違えても、聞かれずに消えることが無いように）。
                                val generated = EffectTextRenderer.renderGenerated(card, master)
                                val mine = card.textOverride.orEmpty()
                                if (mine.isNotBlank() && mine != generated) confirmingRegenerate = true
                                else edit(card.withTextOverride(generated, master))
                            },
                            onDropOverride = {
                                // 書き直した文が残っているなら、捨てる前に確かめる。
                                val generated = EffectTextRenderer.renderGenerated(card, master)
                                if (card.textOverride.orEmpty() != generated) confirmingDropOverride = true
                                else edit(card.withTextOverride(null, master))
                            }
                        )
                    }
                }
            }
        }

        // ---- カードの全体 ----
        if (previewing) {
            CardDetailSheet(card.asSaved().let { if (it.name.isBlank()) it.copy(name = NO_NAME) else it }, master) {
                previewing = false
            }
        }

        // ---- 確かめの一覧 ----
        checkSheet?.let { mode ->
            CheckSheetView(
                mode = mode,
                check = check,
                onDismiss = { checkSheet = null },
                onJump = { target -> jumpTo(target) },
                onSaveAnyway = {
                    acknowledged = acknowledged + check.warnings.map(::issueKey)
                    commit()
                }
            )
        }

        cropTarget?.let { path ->
            ImageCropDialog(
                imagePath = path,
                onDismiss = { cropTarget = null },
                onConfirm = { rect ->
                    // 切り抜きは新しいファイルに書く。元の絵は保存してあるカードや複製が使っていることがあるので消さない。
                    val cropped = repository.cropImage(
                        path, rect.left, rect.top, rect.width, rect.height
                    )
                    if (cropped != null) {
                        createdImages = createdImages + cropped
                        edit(card.copy(imagePath = cropped))
                    } else error = "切り抜きに失敗しました。"
                    cropTarget = null
                }
            )
        }

        if (savingPreset) {
            NameInputDialog(
                title = "この効果を保存",
                initial = card.name.ifBlank { "" },
                onDismiss = { savingPreset = false },
                onConfirm = { name ->
                    card.effect?.let { repository.saveEffectPreset(name, it) }
                    savingPreset = false
                    scope.launch { snack.showMessage("「$name」を、保存した効果に加えました。") }
                }
            )
        }

        // 効果を呼び出して置き換える（保存した効果・ほかのカードの効果で共通）。
        val replaceWith: (EffectPreset) -> Boolean = { preset ->
            // いまの効果に中身があるなら、置き換える前に確かめる（そのときは、まだ置き換えていないので false）。
            if (card.effect?.isEmpty == false && card.effect != preset.effect) {
                pendingReplace = preset
                false
            } else {
                effectState.structureChanged()
                edit(card.copy(effect = preset.effect))
                true
            }
        }
        // 効果を呼び出して、いまの効果の後ろに足す。
        val appendFrom: (EffectPreset) -> Unit = { preset ->
            // 呼び出した効果の共通の【条件】【コスト】【制限】なども、足す効果に移して足す（model/PresetAppend.kt）。
            // 以前は①②…だけをつなぎ、共通の指定を黙って捨てていた。
            val current = card.effect ?: EffectText()
            val next = current.appendingPreset(preset.effect, card.kind)
            val added = next.clauses.size - current.clauses.size
            effectState.structureChanged()
            edit(card.copy(effect = next))
            scope.launch {
                snack.showMessage(
                    if (added <= 0) "「${preset.name}」には、足せる効果がありませんでした。"
                    else "「${preset.name}」を、効果" +
                        (current.clauses.size until next.clauses.size)
                            .joinToString("") { EffectTextRenderer.circledNumber(it) } +
                        "として足しました。"
                )
            }
        }
        // 足すとこのカードで働かなくなる効果（魔法の「発動時」の効果をモンスターに、など）は、理由を出して足させない。
        // 足したカードの確かめをまるごと通す問い合わせなので、シートは行ごとに1回だけ呼び、同じ関数の間は答えを覚えている
        // （EffectPresetDialog）。下書き・属性など・ライブラリが変わったら、関数を作り直して、聞き直させる。
        val appendBlocked: (EffectPreset) -> String? = remember(card, master, library) {
            val draft = card
            { preset -> draft.issueAfterAppending(preset.effect, master, library)?.text }
        }

        if (loadingPreset) {
            EffectPresetDialog(
                presets = library.effectPresets,
                master = master,
                kind = card.kind,
                appendBlocked = appendBlocked,
                onDismiss = { loadingPreset = false },
                onReplace = replaceWith,
                onAppend = appendFrom,
                onDelete = { repository.deleteEffectPreset(it.id) },
                onRename = { preset, name -> repository.renameEffectPreset(preset.id, name) },
                onShare = { effectSharer.share(listOf(it.id)) },
                onCopy = { effectSharer.copy(listOf(it.id)) }
            )
        }

        if (importingEffects) {
            // 取り込むのは「保存した効果」の一覧。いま編集しているカードは変わらない（使うなら、取り込んだあと呼び出す）。
            EffectImportFlow(
                repository = repository,
                onClose = { importingEffects = false },
                onImported = { result -> scope.announceEffectImport(repository, snack, feedback, result) }
            )
        }

        if (copyingFromCards) {
            // ほかのカードの効果を、そのまま見本・材料にする。同じ種類のカードを先に並べる。
            val sources = remember(library.cards, card.id, card.kind) {
                library.cards
                    .filter { it.id != card.id && it.effect?.isEmpty == false }
                    .sortedBy { if (it.kind == card.kind) 0 else 1 }
                    .map { EffectPreset(id = "card:" + it.id, name = it.name, effect = it.effect!!) }
            }
            EffectPresetDialog(
                presets = sources,
                master = master,
                kind = card.kind,
                appendBlocked = appendBlocked,
                onDismiss = { copyingFromCards = false },
                onReplace = replaceWith,
                onAppend = appendFrom,
                title = "ほかのカードの効果",
                emptyText = "効果を持つカードが、ほかにありません。",
                readOnly = true,
                newestFirst = false
            )
        }

        pendingReplace?.let { preset ->
            ConfirmDialog(
                title = "効果を置き換える",
                message = "いまの効果を消して、「${preset.name}」に置き換えます。",
                confirmLabel = "置き換える",
                // 手応えは、下書きを書き換える所（edit）が返す。
                confirmSound = null,
                onConfirm = {
                    effectState.structureChanged()
                    edit(card.copy(effect = preset.effect), "効果を「${preset.name}」に置き換えました。")
                    pendingReplace = null
                    loadingPreset = false
                    copyingFromCards = false
                },
                onDismiss = { pendingReplace = null }
            )
        }

        if (confirmingClearEffect) {
            ConfirmDialog(
                title = "効果をすべて消す",
                message = "このカードの効果（${card.effect?.clauses?.size ?: 0}個）と、共通の指定を消します。",
                confirmLabel = "消す",
                // 消した音は、下書きを書き換える所（edit）が返す。
                confirmSound = null,
                onConfirm = {
                    effectState.structureChanged()
                    edit(card.copy(effect = null), "効果を消しました。")
                    confirmingClearEffect = false
                },
                onDismiss = { confirmingClearEffect = false }
            )
        }

        if (confirmingDropOverride) {
            ConfirmDialog(
                title = "手直しをやめる",
                message = "書き直した文を捨てて、効果から組み立てた文に戻します。",
                confirmLabel = "やめる",
                confirmSound = null,
                onConfirm = {
                    edit(card.withTextOverride(null, master), "手直しした文を捨てました。")
                    confirmingDropOverride = false
                },
                onDismiss = { confirmingDropOverride = false }
            )
        }

        if (confirmingRegenerate) {
            ConfirmDialog(
                title = "自動生成し直す",
                message = "書き直した文を消して、いまの効果から組み立てた文に置き換えます。",
                confirmLabel = "置き換える",
                // 手応えは、下書きを書き換える所（edit）が返す。
                confirmSound = null,
                onConfirm = {
                    // 置き換えたあとも「元に戻す」を出す（書き直した文は、ここにしか無い）。
                    edit(
                        card.withTextOverride(EffectTextRenderer.renderGenerated(card, master), master),
                        "手直しした文を、組み立てた文に置き換えました。"
                    )
                    confirmingRegenerate = false
                },
                onDismiss = { confirmingRegenerate = false }
            )
        }

        managingMaster?.let { kind ->
            val usage = remember(library, kind) { library.masterUsage(kind).associateBy { it.entry.id } }
            MasterEntryManagerDialog(
                kind = kind,
                entries = master.entries(kind),
                // 追加も名前の変更も、「属性・種族・カテゴリ」の画面と同じ確かめ（repository.addMasterEntry /
                // renameMasterEntry の checkName）を通す。以前はここだけ自前で書き換えていて、同じ名前の「闇」を
                // 2つ作れた（全角・半角や大文字・小文字だけが違うものも）。止めたときは false（入力欄を開いたまま）。
                onAdd = { name ->
                    repository.addMasterEntry(kind, name).onSuccess { entry ->
                        // 追加したものは、そのままこのカードに設定する。
                        edit(
                            when (kind) {
                                MasterKind.ATTRIBUTE -> card.copy(attributeId = entry.id)
                                MasterKind.RACE -> card.copy(raceId = entry.id)
                                MasterKind.CATEGORY -> card.copy(categoryIds = card.categoryIds + entry.id)
                                MasterKind.COUNTER -> card
                            }
                        )
                    }.isSuccess
                },
                onRename = { entry, name -> repository.renameMasterEntry(kind, entry.id, name).isSuccess },
                onDelete = { entry ->
                    repository.deleteMasterEntry(kind, entry.id)
                    // 編集中のカードからも、ライブラリと同じ決まりで外す（カテゴリが2回入っていても全部。
                    // 以前は1つ残り、消した項目を指したまま保存された）。
                    edit(card.withoutOwnEntry(kind, entry.id))
                },
                onDismiss = { managingMaster = null },
                // 付けられない名前は、打っているうちに理由を出す（保存する側と同じ決まり）。
                checkName = { name, renaming -> master.checkName(kind, name, renaming = renaming?.id) },
                usage = usage
            )
        }

        if (confirmingLeave) {
            UnsavedChangesDialog(
                onSave = {
                    confirmingLeave = false
                    save()
                },
                onDiscard = {
                    confirmingLeave = false
                    finish(original)
                },
                onKeepEditing = { confirmingLeave = false },
                message = if (original == null) "このカードはまだ保存されていません。このまま戻ると、入力した内容は残りません。"
                else "戻ると、このカードへの変更は保存されません。",
                saveEnabled = check.canSave,
                // 保存できない理由は、確かめる側の文をそのまま出す（「カード名：カード名を入力してください。」）。
                saveBlockedReason = check.blocking.firstOrNull()?.text
            )
        }

        error?.let { message ->
            AppDialog(title = "お知らせ", onDismiss = { error = null }, dismissLabel = "閉じる") { Text(message) }
        }

        // ---- 初めて保存できたときの、できあがりの一瞬 ----
        finishedCard?.let { done -> FinishedCardMoment(done, master, onDone = ::closeFinished) }
    }
}

/** できあがった札を見せておく長さ。待たせるのはここまで（これより前でも、どこかを押せば先へ進む）。 */
private const val FINISHED_MOMENT_MILLIS = 450L

/**
 * 新しく作ったカードを初めて保存できたときに、できあがった札を画面いっぱいの上に一瞬見せる。
 * 何度も保存し直す人を待たせないよう、出すのは最初の1回だけで、[FINISHED_MOMENT_MILLIS] で自分から閉じる。
 * どこを押しても、「戻る」でも、すぐ [onDone]。
 */
@Composable
private fun FinishedCardMoment(card: CardDef, master: MasterData, onDone: () -> Unit) {
    val scale = remember { Animatable(0.9f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, tween(Motion.Base, easing = Motion.Enter)) }
    LaunchedEffect(Unit) {
        delay(FINISHED_MOMENT_MILLIS)
        onDone()
    }
    Dialog(onDismissRequest = onDone, properties = FullScreenDialogProperties) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Ink.copy(alpha = 0.9f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "一覧へ戻る",
                    onClick = onDone
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.padding(Space.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.lg)
            ) {
                FullCard(
                    card,
                    master,
                    Modifier
                        .width(FINISHED_CARD_WIDTH)
                        .graphicsLayer {
                            scaleX = scale.value
                            scaleY = scale.value
                        }
                )
                Text(
                    "カードができました",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoldBright,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/** できあがりの一瞬に見せる札の幅（360x640dp の画面でも、札と下の一言が収まる大きさ）。 */
private val FINISHED_CARD_WIDTH = 220.dp

/** 「その欄へ」で、タブと箱が組まれるのを待つ長さ。 */
private const val JUMP_DELAY_MILLIS = 350L

/** カード名の欄の印（[anchorKeys] の IssueTarget.Field(NAME) と同じ）。 */
private val NAME_ANCHOR = anchorKeys(IssueTarget.Field(CardField.NAME)).first()

/** 名前をまだ付けていないカードの、見本での呼び名。 */
private const val NO_NAME = "（カード名未設定）"

/** 「効果」のタブの、文の読みかたの案内を閉じたことを覚える名前（AppSettings.seenHints）。 */
internal const val EFFECT_LEGEND_HINT = "editor.effect.legend"

// ---------------------------------------------------------------------------
// 枠（上のバーのボタン・タブ・下のバー）
// ---------------------------------------------------------------------------

/** 上のバーの「確かめ」のボタン。見つかったことがあれば、いちばん重いものの色で件数を出す。 */
@Composable
private fun CheckButton(issues: EditorIssues, onClick: () -> Unit) {
    val worst = EditorIssues.worst(issues.all)
    val count = issues.all.size
    // 件数の印は、ボタンの外に重ねる（ボタンの中に置くと、丸い押し跡の形に切られる）。印は押せないので、
    // 上から押しても、下のボタンが押される。
    Box {
        IconButton(onClick = onClick) {
            Icon(
                Icons.Rounded.Checklist,
                contentDescription = if (count == 0) "カードの確かめ（見つかったことはありません）" else "カードの確かめ（${count}件）",
                tint = OnSurfaceVariant
            )
        }
        if (worst != null) {
            IssueMark(
                worst, count,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp)
                    // 上のバーの色の細い輪で、下のアイコンの線と切り離す（重なったまま描くと、1つの形につぶれて見える）。
                    .background(Surface1, Pill)
                    .padding(2.dp),
                compact = true
            )
        }
    }
}

/** 「基本」「効果」「テキスト」のタブ。確かめで見つかったことのあるタブには、重さの印と件数を付ける。 */
@Composable
private fun EditorTabs(selected: EditorTab, issues: EditorIssues, onSelect: (EditorTab) -> Unit) {
    // 3つ並べて1行に収めるため、文字の大きさの設定が大きくても、これより大きくはしない
    // （「テキスト」の4文字と件数の印が、幅 360dp を3つに分けた枠に入る大きさ）。
    val labelSize = with(LocalDensity.current) { minOf(14.sp.toDp().value, 18f).dp.toSp() }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Surface1)
                .selectableGroup()
        ) {
            EditorTab.entries.forEach { tab ->
                val on = tab == selected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = Dimens.touchMin)
                        .selectable(selected = on, role = Role.Tab, onClick = { onSelect(tab) }),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.padding(horizontal = Space.xs, vertical = Space.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            tab.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontSize = labelSize,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) GoldBright else OnSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                        issues.worstIn(tab)?.let { worst ->
                            Spacer(Modifier.width(Space.xs))
                            IssueMark(worst, issues.inTab(tab).size)
                        }
                    }
                    // いま開いているタブの印。
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = Space.md)
                            .height(3.dp)
                            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                            .background(if (on) Gold else Color.Transparent)
                    )
                }
            }
        }
        HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
    }
}

/** タブ1つぶんの、送れる中身。 */
@Composable
private fun TabBody(
    scroll: androidx.compose.foundation.ScrollState,
    snack: SnackbarHostState,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.lg - Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.md)
    ) {
        content()
        // 「元に戻す」が出ている間も、いちばん下のボタンをその上まで送れるように。
        ListEnd(snack, base = 0.dp)
    }
}

/**
 * 下のバー。左に、編集中のカードの小さな絵・名前・要約（押すとカードの全体）、右に保存。
 * 絵は、属性・種族・レベルを変えるとすぐ変わる（属性の色、種族の紋章、レベル7以上の金の縁）。
 */
@Composable
private fun RowScope.EditorBottomBar(
    card: CardDef,
    master: MasterData,
    onPreview: () -> Unit,
    onSave: () -> Unit
) {
    Row(
        Modifier
            .weight(1f)
            // 押した跡は、絵と文の外まで広げる（絵の縁にぴったり重なると、角の丸みで絵の金の縁が欠ける）。
            .pressMargin()
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClickLabel = "カードの全体を見る", onClick = onPreview)
            .padding(horizontal = PressMargin),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CardThumb(card, ThumbSize.S)
        Spacer(Modifier.width(Space.md))
        // タブと同じく、画面に貼り付いた枠なので、文字の拡大はここまで（2倍の設定では、編集する所を狭める）。
        CappedFontScale(1.3f) {
            BoxWithConstraints(Modifier.weight(1f)) {
                // キーボードが出ている間などで背が低いときは、要約を1行にして、打っている欄に高さを譲る。
                // このバーに渡される高さの上限は、キーボードの上に残った画面の高さと、ほぼ同じ。
                val low = maxHeight < BarLowHeight
                Column {
                    Text(
                        card.name.ifBlank { NO_NAME },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (card.name.isBlank()) OnSurfaceMuted else OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    BarSummary(EffectTextRenderer.summary(card, master), this@BoxWithConstraints.maxWidth, oneLine = low)
                }
            }
        }
    }
    PrimaryButton("保存", onClick = onSave)
}

/** 画面（キーボードの上に残った所）がこれより低ければ、下のバーの要約は1行だけにする。 */
private val BarLowHeight = 440.dp

/**
 * 下のバーの、カードの要約。攻守はいつも1行に全部見せ、行の数は多くても2行（名前と合わせて3行）で止める。
 * バーが伸びると、その分だけ編集する所が狭くなる（長い種族や6桁の攻守で5行になっていた。レビュー RX-1）。
 *
 * - 全部が1行に入れば、1行。
 * - 入らなければ、★・属性・種族（長ければ「…」）と、攻守の2行。[oneLine] なら攻守だけ。
 * - 攻守だけでも幅 [width] に入らないときは、入るまで文字を少し小さくする（6桁どうしでも「…」にならない）。
 */
@Composable
private fun BarSummary(summary: String, width: Dp, oneLine: Boolean) {
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val (head, stats) = remember(summary) { splitSummary(summary) }
    val room = with(density) { width.toPx() }
    val whole = remember(summary, style, density) { measurer.measure(summary, style, softWrap = false).size.width }
    if (stats == null || whole <= room) {
        BarSummaryLine(summary, style)
        return
    }
    if (!oneLine) BarSummaryLine(head, style)
    val wide = remember(stats, style, density) { measurer.measure(stats, style, softWrap = false).size.width }
    BarSummaryLine(stats, if (wide <= room) style else style.copy(fontSize = style.fontSize * (room / wide * 0.99f).coerceAtLeast(0.75f)))
}

@Composable
private fun BarSummaryLine(text: String, style: TextStyle) =
    Text(text, style = style, color = OnSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)

/** 確かめの一覧のシート。保存できない問題・働かない設定・確かめておきたいことを、重さごとに並べる。 */
@Composable
private fun CheckSheetView(
    mode: CheckSheet,
    check: SaveCheck,
    onDismiss: () -> Unit,
    onJump: (IssueTarget) -> Unit,
    onSaveAnyway: () -> Unit
) {
    AppSheet(
        onDismiss = onDismiss,
        title = when (mode) {
            CheckSheet.BROWSE -> "カードの確かめ"
            CheckSheet.BLOCKED -> "まだ保存できません"
            CheckSheet.CONFIRM -> "保存の前に"
        },
        subtitle = when (mode) {
            CheckSheet.BROWSE -> if (check.issues.isEmpty()) null else "行を押すと、その欄へ行きます。"
            CheckSheet.BLOCKED -> "赤い項目を直すと保存できます。行を押すと、その欄へ行きます。"
            CheckSheet.CONFIRM -> "保存はできます。直すなら、行を押すとその欄へ行きます。"
        },
        bottomAction = { close ->
            when (mode) {
                CheckSheet.CONFIRM -> {
                    OutlineButton("編集に戻る", Modifier.weight(1f)) { close() }
                    PrimaryButton("このまま保存", Modifier.weight(1f), onClick = onSaveAnyway)
                }

                else -> OutlineButton("閉じる", Modifier.weight(1f)) { close() }
            }
        }
    ) { close ->
        if (check.issues.isEmpty()) {
            InfoBanner("見つかったことはありません。このまま保存できます。", tone = BannerTone.Success)
        }
        CardCheckList(check) { target ->
            onJump(target)
            close()
        }
    }
}

// ---------------------------------------------------------------------------
// 「基本」のタブ
// ---------------------------------------------------------------------------

/**
 * 「カードの種類」のチップ [kinds]・カードの絵 [picture]・絵を選ぶボタン [pick] の並び。[more] は、写真があるときの2つのボタン。
 *
 * ふだんは、絵の右に種類とボタンを置く（短くまとまり、下のレベルや攻守が最初の画面に入る）。種類の3つが絵の右の1段に
 * 入りきらない狭い画面では、絵を [PictureMinWidth] まで小さくする。それでも入らないとき（大きな文字）だけ、種類を上の段へ出す
 * （折り返すと「罠」だけが次の段に落ちる）。
 */
@Composable
private fun KindAndPicture(
    kinds: @Composable () -> Unit,
    picture: @Composable () -> Unit,
    pick: @Composable () -> Unit,
    more: (@Composable () -> Unit)?
) {
    Layout(content = {
        kinds()
        picture()
        pick()
        more?.invoke()
    }) { measurables, constraints ->
        val (kindField, art, pickButton) = measurables
        val others = measurables.drop(3)
        val width = constraints.maxWidth
        val gap = Space.md.roundToPx()
        val buttonNeeds = pickButton.maxIntrinsicWidth(Constraints.Infinity)
        val needs = maxOf(kindField.maxIntrinsicWidth(Constraints.Infinity), buttonNeeds)
        val beside = width - gap - PictureMinWidth.roundToPx() >= needs
        // 絵は、右に置くものが1段に入るところまで小さくする。
        val artWidth = (width - gap - if (beside) needs else buttonNeeds)
            .coerceIn(PictureMinWidth.roundToPx(), PictureWidth.roundToPx())
        val artHeight = artWidth * 4 / 3
        val picturePlaced = art.measure(Constraints.fixed(artWidth, artHeight))
        val side = Constraints.fixedWidth(width - gap - artWidth)
        val kindPlaced = kindField.measure(if (beside) side else Constraints.fixedWidth(width))
        // 写真があって、「イラストを替える」が絵の右の1行に入らない（大きな文字）なら、そのボタンだけ下の段へ幅いっぱいに。
        val pickBelow = !beside && others.isNotEmpty() && buttonNeeds > side.maxWidth
        val pickPlaced = pickButton.measure(if (pickBelow) Constraints.fixedWidth(width) else side)
        if (beside) {
            val upper = maxOf(artHeight, kindPlaced.height + Space.sm.roundToPx() + pickPlaced.height)
            // 写真があるときの残りの2つは、絵とボタンの下の段に、半分ずつ。
            val half = others.map { it.measure(Constraints.fixedWidth(width / others.size)) }
            layout(width, upper + (half.maxOfOrNull { it.height } ?: 0)) {
                picturePlaced.placeRelative(0, 0)
                kindPlaced.placeRelative(artWidth + gap, 0)
                pickPlaced.placeRelative(artWidth + gap, upper - pickPlaced.height)
                half.forEachIndexed { i, it -> it.placeRelative(i * width / others.size, upper) }
            }
        } else {
            val rest = others.map { it.measure(side) }
            val buttons = if (pickBelow) rest else listOf(pickPlaced) + rest
            val stack = buttons.sumOf { it.height }
            val lower = maxOf(artHeight, stack)
            val top = kindPlaced.height + gap
            val below = top + lower + Space.sm.roundToPx()
            layout(width, if (pickBelow) below + pickPlaced.height else top + lower) {
                kindPlaced.placeRelative(0, 0)
                if (pickBelow) pickPlaced.placeRelative(0, below)
                picturePlaced.placeRelative(0, top + (lower - artHeight) / 2)
                var y = top + (lower - stack) / 2
                buttons.forEach {
                    it.placeRelative(artWidth + gap, y)
                    y += it.height
                }
            }
        }
    }
}

/** 編集画面のカードの絵の幅（高さはその 4/3）。狭い画面では [PictureMinWidth] まで小さくする。 */
private val PictureWidth = 96.dp
private val PictureMinWidth = 76.dp

@Composable
private fun ColumnScope.BasicTab(
    card: CardDef,
    master: MasterData,
    issues: EditorIssues,
    showNameError: Boolean,
    nameFocus: FocusRequester,
    summonOpen: Boolean?,
    onSummonOpen: (Boolean) -> Unit,
    onEdit: (CardDef) -> Unit,
    onNameEdited: () -> Unit,
    onPickImage: () -> Unit,
    onCrop: (String) -> Unit,
    onManage: (MasterKind) -> Unit
) {
    fun anchorOf(field: CardField) = anchorKeys(IssueTarget.Field(field)).first()

    // ---- 基本情報 ---------------------------------------------
    SectionCard(title = "基本情報") {
        // カード名が空のことは「保存できない問題」だが、打つ前から赤くはしない。
        val nameIssues = issues.field(CardField.NAME)
        val blocking = nameIssues.firstOrNull { it.blocksSaving }
        // 名前の欄は幅いっぱいに取る（絵の横に置くと、長い名前の終わりが欄の外に隠れる）。
        AppTextField(
            value = card.name,
            onValueChange = {
                onNameEdited()
                onEdit(card.copy(name = it))
            },
            label = "カード名",
            error = blocking?.message?.takeIf { showNameError },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(nameFocus)
                .editorAnchor(anchorOf(CardField.NAME))
        )
        // 名前の注意（ほかのカードと同じ名前、など）。
        IssueNotes(nameIssues.filterNot { it.blocksSaving })
        KindAndPicture(
            kinds = {
                CaptionedField("カードの種類", Modifier.editorAnchor(anchorOf(CardField.KIND))) {
                    FlowRowSimple(Modifier.selectableGroup()) {
                        CardKind.all.forEach { kind ->
                            ChoiceChip(kind.label, selected = card.kind == kind, color = kindColor(kind)) {
                                onEdit(card.copy(kind = kind))
                            }
                        }
                    }
                }
            },
            // 編集中のカードの絵。イラストが無ければ、属性の色と種族の紋章で描く（変えるとすぐ変わる）。
            picture = { CardArt(card, Modifier.fillMaxSize()) },
            pick = {
                OutlineButton(
                    if (card.imagePath == null) "イラストを選ぶ" else "イラストを替える",
                    icon = Icons.Rounded.Image,
                    onClick = onPickImage
                )
            },
            more = card.imagePath?.let { path ->
                {
                    TextAction("切り抜き") { onCrop(path) }
                    DangerTextAction("イラストを外す") { onEdit(card.copy(imagePath = null)) }
                }
            }
        )
        IssueNotes(issues.field(CardField.KIND))
        // 魔法・罠にしたあとに残った、モンスター用の設定（この種類では欄が出ないので、ここでまとめて外せるようにする）。
        if (card.kind != CardKind.MONSTER) {
            val leftovers = issues.field(CardField.TOKEN) + issues.field(CardField.SUMMON_RULES)
            if (leftovers.isNotEmpty()) {
                Column(
                    Modifier.editorAnchor(anchorOf(CardField.SUMMON_RULES)),
                    verticalArrangement = Arrangement.spacedBy(Space.xs)
                ) {
                    IssueNotes(leftovers)
                    OutlineButton("モンスター用の設定を外す", Modifier.fillMaxWidth()) {
                        onEdit(card.withoutMonsterOnlySettings())
                    }
                }
            }
        }
    }

    // ---- モンスター固有 ---------------------------------------
    if (card.kind == CardKind.MONSTER) {
        SectionCard(title = "モンスター情報") {
            Column(Modifier.editorAnchor(anchorOf(CardField.LEVEL)), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Stepper(
                    value = card.level,
                    range = 1..12,
                    label = "レベル",
                    valueText = { "★$it" }
                ) { onEdit(card.copy(level = it)) }
                EvenText(tributeHint(card.level), style = MaterialTheme.typography.bodySmall, color = GoldBright)
                IssueNotes(issues.field(CardField.LEVEL))
            }

            EntrySelect(
                label = "属性",
                entries = master.attributes,
                selectedId = card.attributeId,
                anchor = anchorOf(CardField.ATTRIBUTE),
                notes = issues.field(CardField.ATTRIBUTE),
                onSelect = { onEdit(card.copy(attributeId = it.id)) },
                onManage = { onManage(MasterKind.ATTRIBUTE) }
            )
            EntrySelect(
                label = "種族",
                entries = master.races,
                selectedId = card.raceId,
                anchor = anchorOf(CardField.RACE),
                notes = issues.field(CardField.RACE),
                onSelect = { onEdit(card.copy(raceId = it.id)) },
                onManage = { onManage(MasterKind.RACE) }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                // − ＋ は 100 刻み。打てる数の上限は、効果の数の欄と同じ（999,999）。マイナスは打てない。
                NumberField(
                    "攻撃力", card.atk,
                    Modifier
                        .weight(1f)
                        .editorAnchor(anchorOf(CardField.ATK)),
                    step = 100, min = 0, max = MAX_TYPED_NUMBER
                ) { onEdit(card.copy(atk = it.coerceAtLeast(0))) }
                NumberField(
                    "守備力", card.def,
                    Modifier
                        .weight(1f)
                        .editorAnchor(anchorOf(CardField.DEF)),
                    step = 100, min = 0, max = MAX_TYPED_NUMBER
                ) { onEdit(card.copy(def = it.coerceAtLeast(0))) }
            }
            IssueNotes(issues.field(CardField.ATK) + issues.field(CardField.DEF))
        }
    }

    // ---- カテゴリ ---------------------------------------------
    SectionCard(
        title = "カテゴリ",
        modifier = Modifier.editorAnchor(anchorOf(CardField.CATEGORIES), ring = 0.dp),
        trailing = { TextAction("追加・編集") { onManage(MasterKind.CATEGORY) } }
    ) {
        HelpLine("カテゴリを付けると、効果の文から「このカテゴリのモンスター」としてまとめて指せます。")
        if (master.categories.isEmpty()) {
            HelpLine("カテゴリがまだありません。右上の「追加・編集」で作れます。")
        } else {
            FlowRowSimple {
                master.categories.forEach { category ->
                    ChoiceChip(category.name, selected = category.id in card.categoryIds, color = Gold, multi = true) {
                        // 同じカテゴリが2回入っていても、1回押せば全部外れる（`- id` は1つしか外さなかった）。
                        onEdit(card.togglingCategory(category.id))
                    }
                }
            }
        }
        IssueNotes(issues.field(CardField.CATEGORIES))
    }

    // ---- 召喚のしかた（モンスター）／フィールドでの枚数（魔法・罠） ----
    if (card.kind == CardKind.MONSTER) {
        val hadRules = remember { card.hasSummonRules() }
        val open = summonOpen ?: hadRules
        val found = issues.field(CardField.TOKEN) + issues.field(CardField.SUMMON_RULES)
        SectionCard(
            title = "召喚のしかた",
            modifier = Modifier.editorAnchor(anchorOf(CardField.SUMMON_RULES), ring = 0.dp),
            subtitle = if (open) null else card.summonRulesSummary(),
            trailing = { if (!open) EditorIssues.worst(found)?.let { IssueMark(it, found.size) } },
            collapsible = true,
            expanded = open,
            onExpandedChange = onSummonOpen
        ) {
            Column(Modifier.editorAnchor(anchorOf(CardField.TOKEN)), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                LabeledCheckbox(
                    "トークンにする",
                    card.isToken,
                    supporting = "トークンはデッキに入れられず、効果でしか出てきません。" +
                        "モンスターゾーンを離れるとゲームから取り除かれます。"
                ) { onEdit(card.copy(isToken = it)) }
                IssueNotes(issues.field(CardField.TOKEN))
            }
            LabeledCheckbox("通常召喚できない", card.cannotNormalSummon) { onEdit(card.copy(cannotNormalSummon = it)) }
            LabeledCheckbox("特殊召喚できない", card.cannotSpecialSummon) { onEdit(card.copy(cannotSpecialSummon = it)) }

            UniquePicker(card.uniqueOnField) { onEdit(card.copy(uniqueOnField = it)) }

            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FieldCaption("特殊召喚できる効果を限定する（空なら制限なし）")
                FilterChips(card.specialSummonOnlyBy, master) { onEdit(card.copy(specialSummonOnlyBy = it)) }
                HelpLine("「「アララギ」カードの効果によってのみ特殊召喚できる」のように、出せるカードを絞れます。")
            }
            IssueNotes(issues.field(CardField.SUMMON_RULES))

            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FieldCaption("このカード自身にずっと掛かる制限")
                HelpLine("発動に付ける【制限】と違って、効果とは関係なく常に掛かります。")
                FlowRowSimple {
                    SELF_RESTRICTIONS.forEach { candidate ->
                        ChoiceChip(candidate.label, selected = candidate in card.selfRestrictions, multi = true) {
                            onEdit(
                                card.copy(
                                    selfRestrictions =
                                        if (candidate in card.selfRestrictions) card.selfRestrictions - candidate
                                        else card.selfRestrictions + candidate
                                )
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FieldCaption("このカード自身にずっと付く許可")
                FlowRowSimple {
                    PermissionKind.all.forEach { candidate ->
                        ChoiceChip(candidate.label, selected = candidate in card.selfPermissions, color = Gold, multi = true) {
                            onEdit(
                                card.copy(
                                    selfPermissions =
                                        if (candidate in card.selfPermissions) card.selfPermissions - candidate
                                        else card.selfPermissions + candidate
                                )
                            )
                        }
                    }
                }
            }
        }
    } else {
        // 魔法・罠の「1枚しか存在できない」。
        val hadRule = remember { card.uniqueOnField != null }
        val open = summonOpen ?: hadRule
        SectionCard(
            title = "フィールドでの枚数",
            subtitle = if (open) null else card.uniqueOnField?.label ?: "制限なし",
            collapsible = true,
            expanded = open,
            onExpandedChange = onSummonOpen
        ) {
            UniquePicker(card.uniqueOnField) { onEdit(card.copy(uniqueOnField = it)) }
            HelpLine("同じ名前のカードが表側表示であると、このカードは発動できません（伏せることはできます）。")
        }
    }
}

/** 属性・種族を選ぶ欄と、その一覧を直すボタン。 */
@Composable
private fun EntrySelect(
    label: String,
    entries: List<NamedEntry>,
    selectedId: String?,
    anchor: String,
    notes: List<CardIssue>,
    onSelect: (NamedEntry) -> Unit,
    onManage: () -> Unit
) {
    Column(Modifier.editorAnchor(anchor), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(verticalAlignment = Alignment.Bottom) {
            SheetSelect(
                label = label,
                items = entries,
                selected = entries.firstOrNull { it.id == selectedId },
                itemLabel = { it.name },
                modifier = Modifier.weight(1f),
                onSelect = onSelect
            )
            // 欄の高さは文字の大きさで伸びる。伸びた分の半分だけ上げて、アイコンを欄の真ん中にそろえる。
            val grown = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() } +
                FieldPaddingVertical * 2 - Dimens.touchMin
            IconButton(onClick = onManage, modifier = Modifier.padding(bottom = grown.coerceAtLeast(0.dp) / 2)) {
                Icon(Icons.Rounded.Tune, contentDescription = "${label}を追加・編集", tint = OnSurfaceVariant)
            }
        }
        IssueNotes(notes)
    }
}

/** 「同じ名前のカードが表側表示で存在できる数」のチップ。 */
@Composable
private fun UniquePicker(selected: UniqueScope?, onChange: (UniqueScope?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        FieldCaption("同じ名前のカードが表側表示で存在できる数")
        FlowRowSimple(Modifier.selectableGroup()) {
            ChoiceChip("制限なし", selected = selected == null) { onChange(null) }
            UniqueScope.all.forEach { scope ->
                ChoiceChip(scope.label, selected = selected == scope) { onChange(scope) }
            }
        }
    }
}

/** 「召喚のしかた」に何か書いてあるか。 */
private fun CardDef.hasSummonRules(): Boolean =
    isToken || cannotNormalSummon || cannotSpecialSummon || uniqueOnField != null ||
        specialSummonOnlyBy.isNotEmpty() || selfRestrictions.isNotEmpty() || selfPermissions.isNotEmpty()

/** 畳んだ「召喚のしかた」に添える、いまの中身。 */
private fun CardDef.summonRulesSummary(): String {
    val set = listOfNotNull(
        "トークン".takeIf { isToken },
        "通常召喚できない".takeIf { cannotNormalSummon },
        "特殊召喚できない".takeIf { cannotSpecialSummon },
        uniqueOnField?.label,
        "特殊召喚の限定".takeIf { specialSummonOnlyBy.isNotEmpty() },
        "制限${selfRestrictions.size}".takeIf { selfRestrictions.isNotEmpty() },
        "許可${selfPermissions.size}".takeIf { selfPermissions.isNotEmpty() }
    )
    return if (set.isEmpty()) "制限なし" else set.joinToString("・")
}

// ---------------------------------------------------------------------------
// 「効果」のタブ
// ---------------------------------------------------------------------------

@Composable
private fun ColumnScope.EffectTab(
    card: CardDef,
    master: MasterData,
    library: Library,
    issues: EditorIssues,
    state: EffectEditorState,
    lines: Map<Int, String>,
    onEdit: (CardDef, undoMessage: String?) -> Unit,
    showLegend: Boolean,
    onCloseLegend: () -> Unit,
    onOpenGuide: () -> Unit,
    onSavePreset: () -> Unit,
    onLoadPreset: () -> Unit,
    onCopyFromCards: () -> Unit,
    onImportEffects: () -> Unit,
    onClearEffect: () -> Unit
) {
    val effect = card.effect
    val presets = library.effectPresets.size
    // 効果を写せるカードが、ほかにあるか。
    val canCopy = library.cards.any { it.id != card.id && it.effect?.isEmpty == false }

    // 文の読みかたの案内は、効果を作ってから出す（まだ効果が無いうちは、「効果を作る」のボタンを画面の上に置く。
    // 小さな画面では、案内が先にあるとボタンが画面の下に隠れる）。
    // 閉じるときは、下の箱が滑らかに上がるように縮めて消す（急に消えると、画面が跳ねて、読んでいた所を見失う）。
    AnimatedVisibility(
        visible = showLegend && effect != null,
        enter = fadeIn(tween(Motion.Base)) + expandVertically(tween(Motion.Base, easing = Motion.Enter)),
        exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Base, easing = Motion.Enter))
    ) {
        EffectLegend(onClose = onCloseLegend, onOpenGuide = onOpenGuide)
    }

    // 効果そのものが無い・足りないことの知らせ（「魔法カードには効果が必要です」など）。
    val found = issues.field(CardField.EFFECT)
    if (found.isNotEmpty()) {
        IssueNotes(found, Modifier.editorAnchor(anchorKeys(IssueTarget.Field(CardField.EFFECT)).first()))
    }

    if (effect == null) {
        SectionCard(title = "効果") {
            HelpLine(
                if (card.kind == CardKind.MONSTER)
                    "いまは、効果を持たない通常モンスターです。効果を付けるなら、下のボタンで効果①を作ります。" +
                        "永続の効果も、ここから作って【発動タイプ】を「永続」にします。"
                else "魔法・罠カードは効果が必要です。下のボタンで効果①を作ります。"
            )
            PrimaryButton("効果を作る", Modifier.fillMaxWidth(), icon = Icons.Rounded.Add) {
                // 作ったら、すぐ書き始められるように効果①を1つ置く。
                onEdit(card.copy(effect = EffectText(clauses = listOf(EffectClause()))), null)
            }
            if (presets > 0) {
                OutlineButton("保存した効果 ($presets) から作る", Modifier.fillMaxWidth(), onClick = onLoadPreset)
            }
            if (canCopy) {
                OutlineButton("ほかのカードの効果を写して作る", Modifier.fillMaxWidth(), onClick = onCopyFromCards)
            }
        }
        return
    }

    EffectEditorSection(
        kind = card.kind,
        effect = effect,
        master = master,
        tokenCards = library.cards.filter { it.isToken && it.id != card.id },
        issues = issues,
        state = state,
        clauseLines = lines
    ) { next, undo -> onEdit(card.copy(effect = next), undo) }

    SectionCard(title = "効果の保存・呼び出し") {
        HelpLine("よく使う効果に名前を付けて保存しておくと、ほかのカードを作るときに呼び出して使えます。")
        // 縦に並べる（横に2つ並べると、文字の大きい端末で言い方が途中で折れる）。
        OutlineButton("この効果を保存", Modifier.fillMaxWidth(), enabled = !effect.isEmpty, onClick = onSavePreset)
        OutlineButton("保存した効果 ($presets)", Modifier.fillMaxWidth(), enabled = presets > 0, onClick = onLoadPreset)
        // ほかのカードの効果も、見本や材料として写せる（置き換える・後ろに足す）。
        OutlineButton("ほかのカードの効果を写す", Modifier.fillMaxWidth(), enabled = canCopy, onClick = onCopyFromCards)
        // 人が書き出した効果の文・ファイルを、保存した効果に入れる。人に渡すのは「保存した効果」の行のメニューから。
        OutlineButton("もらった効果を取り込む", Modifier.fillMaxWidth(), onClick = onImportEffects)
    }

    DangerTextAction("このカードの効果をすべて消す", Modifier.align(Alignment.CenterHorizontally), onClick = onClearEffect)
}

/**
 * 効果の文の読みかたの案内。最初から入っているカード（アララギの守護竜）の文を、欄の色のまま見せる。
 * 「分かった」で閉じると、もう出ない。文そのものは遊び方の「効果の書き方」と同じ見本（HelpExamples）。
 *
 * 目立たせるのは、下に並ぶ効果の箱のほう。案内は地の色を控えめにし、見本は箱に入れずに左の線で示す
 * （箱を重ねると、小さな画面・大きな文字では、案内だけで画面が埋まる）。
 */
@Composable
private fun EffectLegend(onClose: () -> Unit, onOpenGuide: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Surface2)
            .border(Dimens.hairline, OutlineVariant, shape)
            .padding(start = Space.lg, end = Space.lg, top = Space.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.Lightbulb,
                contentDescription = null,
                tint = GoldBright,
                modifier = Modifier.size(Dimens.iconSmall)
            )
            Spacer(Modifier.width(Space.sm))
            Text("効果の文の読みかた", style = MaterialTheme.typography.titleSmall, color = OnSurface)
        }
        Spacer(Modifier.height(Space.sm))
        EffectTextView(
            HelpExamples.GUARDIAN.text,
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind { drawRect(Outline, size = Size(2.dp.toPx(), size.height)) }
                .padding(start = Space.md)
        )
        Spacer(Modifier.height(Space.sm))
        // 見本と同じ幅で組む（EvenText だと、行の数が同じまま幅だけが狭くなる）。
        Text(
            "【条件】はどんなときか、【コスト】は払うもの、⇒ のあとが【効果】（すること）、最後の文が回数の【制限】。" +
                "下の箱にも、同じ順に欄が並んでいます。",
            style = MaterialTheme.typography.bodySmall,
            color = OnSurfaceVariant
        )
        Row(
            Modifier
                .align(Alignment.End)
                .flushEnd()
        ) {
            TextAction("遊び方で見る", onClick = onOpenGuide)
            TextAction("分かった", onClick = onClose)
        }
    }
}

// ---------------------------------------------------------------------------
// 「テキスト」のタブ
// ---------------------------------------------------------------------------

@Composable
private fun ColumnScope.TextTab(
    card: CardDef,
    master: MasterData,
    issues: EditorIssues,
    onEdit: (CardDef) -> Unit,
    /** 「自動生成し直す」。書き直した文を、いまの効果から組み立てた文に置き換える（呼ぶ側が、先に確かめる）。 */
    onRegenerate: () -> Unit,
    onDropOverride: () -> Unit
) {
    // ---- カードの見た目 -----------------------------------------
    SectionCard(title = "カードの見た目") {
        CardDetail(if (card.name.isBlank()) card.copy(name = NO_NAME) else card, master)
    }

    // ---- フレーバー -------------------------------------------
    SectionCard(title = "フレーバーテキスト（任意）") {
        AppTextField(
            value = card.flavor,
            onValueChange = { onEdit(card.copy(flavor = it)) },
            label = "説明文",
            singleLine = false,
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
    }

    // ---- テキストの手直し -------------------------------------
    SectionCard(
        title = "効果テキストの手直し（任意）",
        modifier = Modifier.editorAnchor(anchorKeys(IssueTarget.Field(CardField.TEXT_OVERRIDE)).first(), ring = 0.dp)
    ) {
        HelpLine(
            "自動で組み立てた文の助詞などが不自然なときに、表示だけを書き換えられます。" +
                "ゲーム中の動作は効果データのままで変わりません。"
        )
        if (card.textOverride == null) {
            OutlineButton("いまの文を読み込んで手直しする", Modifier.fillMaxWidth()) {
                // 手直しは withTextOverride で書く（後で効果を変えたら古くなったと分かるように）。
                onEdit(card.withTextOverride(EffectTextRenderer.renderGenerated(card, master), master))
            }
        } else {
            // 手直ししたあとで効果を変えたときの知らせ（文は確かめる側のもの）。いまの効果から組み立てた文も見せる。
            val stale = issues.field(CardField.TEXT_OVERRIDE)
            IssueNotes(stale)
            AppTextField(
                value = card.textOverride.orEmpty(),
                onValueChange = { onEdit(card.withTextOverride(it, master)) },
                label = "表示する効果テキスト",
                singleLine = false,
                minLines = 4,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth()
            )
            if (stale.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    FieldCaption("いまの効果から組み立てた文")
                    val generated = EffectTextRenderer.renderGenerated(card, master)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(Surface2)
                            .padding(Space.md)
                    ) {
                        if (generated.isBlank()) HelpLine("（効果を持たないカード）") else EffectTextView(generated)
                    }
                }
            }
            FlowRowSimple(Modifier.flushStart()) {
                TextAction("自動生成し直す", onClick = onRegenerate)
                TextAction("手直しをやめる", onClick = onDropOverride)
            }
        }
    }
}

private fun tributeHint(level: Int): String = when {
    level <= 4 -> "レベル4以下：そのまま通常召喚できます。"
    level <= 6 -> "レベル5〜6：通常召喚には1体のリリースが必要です。"
    else -> "レベル7以上：通常召喚には2体のリリースが必要です。"
}

/** カード自身に付けられる制限。召喚の可否は上のチェックで指定する。 */
private val SELF_RESTRICTIONS = listOf(
    RestrictionKind.ATTACK,
    RestrictionKind.DIRECT_ATTACK,
    RestrictionKind.CHANGE_POSITION,
    RestrictionKind.TRIBUTE,
    RestrictionKind.DEAL_BATTLE_DAMAGE,
    RestrictionKind.TAKE_BATTLE_DAMAGE,
    RestrictionKind.BE_ATTACKED
)
