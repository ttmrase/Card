package com.cardforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.EffectPreset
import com.cardforge.model.MasterData
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

/**
 * 保存した効果を選んで呼び出すシート。新しく保存したものが上。
 *
 * 「置き換える」は編集中の効果をまるごと差し替え、「効果を追加」は今の効果の後ろに①②…として足す。
 * どちらも、済むとシートが下がる（置き換えの確認が要るときは、呼ぶ側が確かめてから閉じる）。
 * 効果の文は、はじめの2行を見せる（「全文を見る」で全部）。名前の変更と削除は、行の右のメニューから。
 *
 * [appendBlocked] は、その効果を足すとこのカードで働かなくなるときの理由（足せるなら null）。
 * 理由があれば「効果を追加」は押せず、理由をボタンの下に出す。カードの確かめを通す重い問い合わせなので、
 * 行ごとに1回だけ呼び、答えを覚えておく。編集中のカードなど、答えを決めるものが変わったら、新しい関数を渡すこと
 * （同じ関数を渡している間は、呼び直さない）。
 *
 * ほかのカードの効果を見本として並べるのにも使う（[title] と [emptyText] を替え、[readOnly] を true にすると、
 * 名前の変更と削除のメニューを出さない。[newestFirst] を false にすると、渡した順のまま並べる）。
 *
 * [onShare]・[onCopy] を渡すと、行のメニューに「共有する」「コピーする」が出る（その効果1つを、文にして人に渡す）。
 * 選ぶと、シートを閉じてから呼ぶ（知らせは後ろの画面の下に出るので、シートが開いたままだと見えない）。
 *
 * 一覧は、見えている行だけを組む（LazyColumn）。保存した効果は取り込みで何百個にもなり、ほかのカードの効果は
 * ライブラリのカードの数だけあるので、全部を1コマで組むと、開くときに画面が何秒も止まる（レビュー RX-3）。
 */
@Composable
fun EffectPresetDialog(
    presets: List<EffectPreset>,
    master: MasterData,
    kind: CardKind,
    appendBlocked: (EffectPreset) -> String? = { null },
    onDismiss: () -> Unit,
    /** 置き換えたら true。先に確かめる（いまの効果に中身がある）ので、まだ置き換えていないなら false。 */
    onReplace: (EffectPreset) -> Boolean,
    onAppend: (EffectPreset) -> Unit,
    onDelete: (EffectPreset) -> Unit = {},
    onRename: (EffectPreset, String) -> Unit = { _, _ -> },
    title: String = "保存した効果",
    emptyText: String = "保存した効果がありません。",
    readOnly: Boolean = false,
    newestFirst: Boolean = true,
    onShare: ((EffectPreset) -> Unit)? = null,
    onCopy: ((EffectPreset) -> Unit)? = null
) {
    var renaming by remember { mutableStateOf<EffectPreset?>(null) }
    var deleting by remember { mutableStateOf<EffectPreset?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    val shown = remember(presets, newestFirst) { if (newestFirst) presets.asReversed() else presets }
    val listState = rememberLazyListState()

    AppSheet(
        onDismiss = onDismiss,
        title = title,
        subtitle = if (presets.isEmpty()) null else "${presets.size}個",
        // 一覧は自前の LazyColumn。余白と行の間は、シートが自分で送るとき（scrollable = true）と同じにしてある。
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        bottomAction = { close -> OutlineButton("閉じる", Modifier.weight(1f)) { close() } }
    ) { close ->
        if (presets.isEmpty()) {
            Box(Modifier.padding(start = Space.lg, end = Space.lg, bottom = Space.lg)) { EmptyHint(emptyText) }
        }
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .scrollEdgeFade(listState, Surface1),
            state = listState,
            contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.md)
        ) {
            items(shown, key = { rowKey("effect", it.id) }, contentType = { "effect" }) { preset ->
                PresetRow(
                    preset = preset,
                    master = master,
                    kind = kind,
                    open = expanded == preset.id,
                    onToggleOpen = { expanded = if (expanded == preset.id) null else preset.id },
                    // 行ごとに1回だけ問い合わせる（行が画面に入ったとき。関数が替わったら、やり直す）。
                    blocked = remember(preset, appendBlocked) { appendBlocked(preset) },
                    menu = if (readOnly) emptyList() else listOfNotNull(
                        onShare?.let { share -> MenuAction("共有する", Icons.Rounded.Share) { close(); share(preset) } },
                        onCopy?.let { copy -> MenuAction("コピーする", Icons.Rounded.ContentCopy) { close(); copy(preset) } },
                        MenuAction("名前を変える", Icons.Rounded.Edit) { renaming = preset },
                        MenuAction("削除する", Icons.Rounded.Delete, danger = true) { deleting = preset }
                    ),
                    // 置き換えたら閉じる。呼ぶ側が先に確かめるとき（false）は、開いたままにする。
                    onReplace = { if (onReplace(preset)) close() },
                    onAppend = {
                        onAppend(preset)
                        close()
                    }
                )
            }
        }
    }

    renaming?.let { preset ->
        NameInputDialog(
            title = "効果の名前を変更",
            initial = preset.name,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                onRename(preset, name)
                renaming = null
            }
        )
    }

    deleting?.let { preset ->
        ConfirmDialog(
            title = "保存した効果を削除",
            message = "「${preset.name}」を削除します。この効果から作ったカードは変わりません。",
            confirmLabel = "削除",
            confirmSound = Sfx.DELETE,
            onConfirm = {
                onDelete(preset)
                deleting = null
            },
            onDismiss = { deleting = null }
        )
    }
}

/**
 * シートの1行：名前、効果の文のはじめの2行（[open] なら全部）、「置き換える」「効果を追加」。
 * [blocked] は「効果を追加」が押せない理由（足せるなら null）。[menu] が空なら、右のメニューを出さない。
 */
@Composable
private fun PresetRow(
    preset: EffectPreset,
    master: MasterData,
    kind: CardKind,
    open: Boolean,
    onToggleOpen: () -> Unit,
    blocked: String?,
    menu: List<MenuAction>,
    onReplace: () -> Unit,
    onAppend: () -> Unit
) {
    val text = remember(preset, master, kind) {
        // 効果だけを持つ仮のカードにして、カードに出るのと同じ文を作る。
        EffectTextRenderer.renderGenerated(
            CardDef(id = preset.id, name = preset.name, kind = kind, effect = preset.effect), master
        )
    }
    // 箱は、保存した効果の画面・取り込みの下見の行と同じもの（角の丸み・名前の大きさと色もそろえる）。
    ListCard(
        onClick = null,
        contentPadding = PaddingValues(start = Space.md, end = Space.xs, top = Space.xs, bottom = Space.md)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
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
                if (menu.isNotEmpty()) {
                    RowMenu(menu, description = "「${preset.name}」の操作")
                }
            }
            Column(Modifier.padding(end = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (text.isBlank()) {
                    HelpLine("（効果が空です）")
                } else {
                    var cut by remember { mutableStateOf(false) }
                    EffectTextView(
                        text,
                        maxLines = if (open) Int.MAX_VALUE else 2,
                        onCut = { cut = it }
                    )
                    if (cut || open) {
                        TextAction(if (open) "たたむ" else "全文を見る", Modifier.flushStart(), onClick = onToggleOpen)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    SecondaryButton("置き換える", Modifier.weight(1f), onClick = onReplace)
                    SecondaryButton("効果を追加", Modifier.weight(1f), enabled = blocked == null, onClick = onAppend)
                }
                if (blocked != null) {
                    CheckNote(CheckLevel.Blocking, blocked)
                }
            }
        }
    }
}
