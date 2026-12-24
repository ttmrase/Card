package com.cardforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.model.EffectPreset
import com.cardforge.model.MasterData
import com.cardforge.ui.theme.*

/**
 * 保存した効果の一覧。ここが、保存した効果を人に渡す・人からもらう場所。
 *
 * - 1つを渡す：行の「共有」（端末の共有）と「コピー」（クリップボード）。文は改行の無い1行なので、そのままチャットに貼れる。
 * - まとめて渡す：下の「書き出す」。選ぶシートが出る（最初は全部。ファイルに保存・コピー・共有）。
 * - もらう：下の「取り込む」。文を貼る（またはファイルを選ぶ）→ 下見で扱いを選ぶ → 取り込む。あとで「元に戻す」が出る。
 * - 名前の変更・1つをファイルに保存・削除は、行の右のメニュー。削除はすぐ消して「元に戻す」を出す（消しても、
 *   その効果から作ったカードは変わらないので、前もっては聞かない。C16）。
 *
 * 効果を作って保存するのは、カードを作る画面の「効果」のタブ（「この効果を保存」）。ここからは作らない。
 */
@Composable
fun SavedEffectsScreen(repository: LibraryRepository, onBack: () -> Unit) {
    val library = repository.library
    val master = library.master
    val presets = library.effectPresets
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val undo = rememberUndoOffer(repository, snack)
    val sharer = rememberEffectSharer(repository, snack)

    // 取り込みの窓は、文を貼っている途中で画面を作り直されても開いたままにする（欄の文も残る）。
    var importing by rememberSaveable { mutableStateOf(false) }
    var choosingExport by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<EffectPreset?>(null) }

    ScreenScaffold(
        title = "保存した効果",
        onBack = onBack,
        bottomBar = {
            SecondaryButton("取り込む", Modifier.weight(1f), icon = Icons.Rounded.FileDownload) { importing = true }
            SecondaryButton(
                "書き出す",
                Modifier.weight(1f),
                enabled = presets.isNotEmpty(),
                icon = Icons.Rounded.FileUpload
            ) { choosingExport = true }
        },
        snackbarHost = { AppSnackbarHost(snack) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SaveFailedBanner(repository, Modifier.padding(start = Space.lg, end = Space.lg, top = Space.sm))

            if (presets.isEmpty()) {
                EmptyState(
                    kind = null,
                    title = "保存した効果がまだありません",
                    body = "カードを作る画面の「効果」のタブで、作った効果に名前を付けて保存できます。" +
                        "ほかの人が書き出した効果は、「取り込む」から入れられます。",
                    actionLabel = "効果を取り込む",
                    onAction = { importing = true }
                )
                return@Column
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.md, bottom = Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                item(key = "#intro") {
                    HelpLine("1つずつ「共有」「コピー」で人に渡せます。まとめて渡すなら「書き出す」、もらった文は「取り込む」。")
                }
                // 新しく保存したものを上に（カードを作る画面の「保存した効果」と同じ並び）。
                items(presets.asReversed(), key = { rowKey("effect", it.id) }) { preset ->
                    SavedEffectRow(
                        preset = preset,
                        master = master,
                        onShare = { sharer.share(listOf(preset.id)) },
                        onCopy = { sharer.copy(listOf(preset.id)) },
                        onFile = { sharer.saveToFile(listOf(preset.id)) },
                        onRename = { renaming = preset },
                        onDelete = {
                            feedback.both(Sfx.DELETE, Haptic.HEAVY)
                            repository.deleteEffectPreset(preset.id)
                            undo.offer()
                        },
                        modifier = Modifier.animateItem()
                    )
                }
                item(key = "#end") { ListEnd(snack, base = 0.dp) }
            }
        }
    }

    if (choosingExport) {
        EffectExportSheet(
            presets = presets,
            master = master,
            sharer = sharer,
            onDismiss = { choosingExport = false }
        )
    }

    if (importing) {
        EffectImportFlow(
            repository = repository,
            onClose = { importing = false },
            onImported = { result -> scope.announceEffectImport(repository, snack, feedback, result) }
        )
    }

    renaming?.let { preset ->
        NameInputDialog(
            title = "効果の名前を変更",
            initial = preset.name,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                repository.renameEffectPreset(preset.id, name)
                renaming = null
            }
        )
    }
}

/** 保存した効果の1行：名前、効果の文のはじめの2行、「共有」「コピー」。そのほかの操作は右のメニュー。 */
@Composable
private fun SavedEffectRow(
    preset: EffectPreset,
    master: MasterData,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onFile: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    ListCard(
        onClick = null,
        modifier = modifier,
        contentPadding = PaddingValues(start = Space.md, end = Space.xs, top = Space.xs, bottom = Space.xs)
    ) {
        Column {
            Row(
                Modifier.defaultMinSize(minHeight = Dimens.touchMin),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    preset.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = OnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                RowMenu(
                    listOf(
                        MenuAction("名前を変える", Icons.Rounded.Edit, onClick = onRename),
                        MenuAction("ファイルに保存", Icons.Rounded.Save, onClick = onFile),
                        MenuAction("削除する", Icons.Rounded.Delete, danger = true, onClick = onDelete)
                    ),
                    description = "「${preset.name}」の操作"
                )
            }
            Column(Modifier.padding(end = Space.sm)) {
                FoldedEffectText(remember(preset, master) { presetText(preset, master) }, lines = 2)
                // 行の操作は文字だけにする。行ごとに塗りのボタンを並べると、名前と効果の文より、
                // 画面の主役（下の「取り込む」「書き出す」）よりも目立つ。
                Row(Modifier.flushStart()) {
                    TextAction("共有", icon = Icons.Rounded.Share, onClick = onShare)
                    TextAction("コピー", icon = Icons.Rounded.ContentCopy, onClick = onCopy)
                }
            }
        }
    }
}
