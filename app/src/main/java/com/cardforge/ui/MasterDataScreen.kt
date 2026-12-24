package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.data.MasterKind
import com.cardforge.data.MasterUsage
import com.cardforge.data.checkName
import com.cardforge.data.entries
import com.cardforge.data.masterUsage
import com.cardforge.model.NamedEntry
import com.cardforge.ui.theme.*
import kotlinx.coroutines.launch

/**
 * 属性・種族・カテゴリ・カウンターを作る・名前を変える・消す画面。
 * カードの構成要素そのものをプレイヤーが決められるようにするための画面。
 *
 * - 種類ごとのタブに分ける（以前は1本の長い列で、カテゴリは種族26行の下にあった。lib-18）。
 * - 行に、その項目を使っているカードの数を出す。消すときは、使っていれば何が起きるかを見せてから消す
 *   （data/MasterUsage.kt）。消したあとは「元に戻す」が出る。
 * - 付けられない名前（同じ名前がある。全角と半角・大文字と小文字だけの違いも同じ名前）は、入力欄の下に理由が出る。
 */
@Composable
fun MasterDataScreen(
    repository: LibraryRepository,
    onBack: () -> Unit
) {
    val library = repository.library
    val master = library.master
    var kind by rememberSaveable { mutableStateOf(MasterKind.ATTRIBUTE) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var pendingDelete by remember { mutableStateOf<MasterUsage?>(null) }

    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    val snack = remember { SnackbarHostState() }
    val undo = rememberUndoOffer(repository, snack)
    // その項目を、どのカードと保存した効果が使っているか。
    val usage = remember(library.cards, master, library.effectPresets, kind) { library.masterUsage(kind) }

    fun delete(item: MasterUsage) {
        repository.deleteMasterEntry(item.kind, item.entry.id)
        undo.offer()
    }

    ScreenScaffold(
        title = "属性・種族・カテゴリ",
        onBack = onBack,
        bottomBar = {
            PrimaryButton("${kind.label}を追加", Modifier.weight(1f), icon = Icons.Rounded.Add) {
                editing = Editing(kind, null)
            }
        },
        snackbarHost = { AppSnackbarHost(snack) }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            MasterTabs(
                selected = kind,
                countOf = { master.entries(it).size },
                onSelect = { kind = it }
            )
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.sm),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                // 中身の無い項目を置くと、その前後の間隔だけが残って、説明の上が空きすぎる。
                if (repository.saveFailed) item(key = "#failed") { SaveFailedBanner(repository) }
                item(key = "#about") {
                    Text(aboutOf(kind), style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                }
                if (usage.isEmpty()) {
                    item(key = "#empty") {
                        EmptyState(
                            kind = null,
                            title = "${kind.label}がまだありません",
                            body = "下の「${kind.label}を追加」から作れます。",
                        )
                    }
                }
                items(usage, key = { rowKey("entry", it.entry.id) }) { item ->
                    ListRow(
                        title = item.entry.name,
                        // 「12枚で使用中」「使っているカードはありません」（数える側の文）。
                        supporting = item.label,
                        trailing = {
                            RowMenu(
                                listOf(
                                    MenuAction("名前を変える", Icons.Rounded.Edit) { editing = Editing(item.kind, item.entry) },
                                    MenuAction("削除する", Icons.Rounded.Delete, danger = true) {
                                        // 使っている項目は、何が起きるかを見せてから消す。使っていなければ聞かずに消す
                                        // （どちらも、すぐあとに「元に戻す」が出る。C16）。
                                        if (item.inUse) pendingDelete = item
                                        else {
                                            feedback.both(Sfx.DELETE, Haptic.HEAVY)
                                            delete(item)
                                        }
                                    }
                                ),
                                description = "「${item.entry.name}」の操作"
                            )
                        },
                        titleMaxLines = 2,
                        onClickLabel = "名前を変える",
                        onClick = { editing = Editing(item.kind, item.entry) },
                        modifier = Modifier.animateItem()
                    )
                }
                item(key = "#end") { ListEnd(snack, base = 0.dp) }
            }
        }
    }

    editing?.let { target ->
        val entry = target.entry
        NameInputDialog(
            title = if (entry == null) "${target.kind.label}を追加" else "${target.kind.label}の名前を変える",
            initial = entry?.name.orEmpty(),
            confirmLabel = if (entry == null) "追加" else "保存",
            // 付けられない名前は、保存の側と同じ決まりで確かめ、その理由を入力欄の下に出す
            // （同じ名前がある。全角と半角・大文字と小文字だけが違う名前も、同じ名前として扱う）。
            validate = { master.checkName(target.kind, it, renaming = entry?.id) },
            onDismiss = { editing = null },
            onConfirm = { name ->
                val result = if (entry == null) repository.addMasterEntry(target.kind, name)
                else repository.renameMasterEntry(target.kind, entry.id, name)
                result.fold(
                    onSuccess = {
                        editing = null
                        scope.launch { if (repository.awaitSaved()) feedback.both(Sfx.SAVE, Haptic.CONFIRM) }
                    },
                    // 入力欄の確かめを通ったのに断られたとき（その間にほかで同じ名前が作られた、など）。理由を言って開いたままにする。
                    onFailure = { error ->
                        feedback.both(Sfx.UI_ERROR, Haptic.REJECT)
                        scope.launch { snack.showMessage(error.message ?: "その名前は付けられません。") }
                    }
                )
            }
        )
    }

    pendingDelete?.let { item ->
        ConfirmDialog(
            title = "${item.kind.label}を削除",
            // 何が起きるかは、数える側が作った文をそのまま並べる（data/MasterUsage.kt deletionLines）。
            message = "「${item.entry.name}」を削除します。\n" + item.deletionLines.joinToString("\n") { "・$it" },
            confirmLabel = "削除",
            confirmSound = Sfx.DELETE,
            onConfirm = {
                pendingDelete = null
                delete(item)
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

/** 名前を入れている相手。[entry] が null なら新しく足す。 */
private class Editing(val kind: MasterKind, val entry: NamedEntry?)

/** 種類ごとの、何に使うものかの1〜2文。 */
private fun aboutOf(kind: MasterKind): String = when (kind) {
    MasterKind.ATTRIBUTE ->
        "モンスターに1つ付けます。カードの絵の色は、属性の名前で決まります。効果の文の中でも「闇属性のモンスター」のように選べます。"
    MasterKind.RACE ->
        "モンスターに1つ付けます。カードの絵の紋章は、種族の名前で決まります。効果の文の中でも「ドラゴン族のモンスター」のように選べます。"
    MasterKind.CATEGORY ->
        "カードにいくつでも付けられる分類です。効果の文の中で、「アララギ」カードのように、まとめて選べます。"
    MasterKind.COUNTER ->
        "カードに乗せて数える、カウンターの種類です。効果の「カウンターを置く」「カウンターを取り除く」で選べます。"
}

/** 種類のタブ。名前の下に、いまある数を出す。 */
@Composable
private fun MasterTabs(
    selected: MasterKind,
    countOf: (MasterKind) -> Int,
    onSelect: (MasterKind) -> Unit
) {
    // 4つ並べて1行に収めるため、文字の大きさの設定が大きくても、これより大きくはしない。
    // （「カウンター」の5文字が、幅 360dp を4つに分けた枠に入る大きさ。）
    val labelSize = with(LocalDensity.current) { minOf(14.sp.toDp().value, 15f).dp.toSp() }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Surface1)
            .selectableGroup()
    ) {
        MasterKind.entries.forEach { kind ->
            val on = kind == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(kind) }),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.padding(horizontal = Space.xxs, vertical = Space.sm),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        kind.label,
                        fontSize = labelSize,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) GoldBright else OnSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )
                    Text(
                        "${countOf(kind)}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (on) GoldBright else OnSurfaceMuted
                    )
                }
                // いま開いている種類の印。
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
}
