package com.cardforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.cardforge.audio.Sfx
import com.cardforge.data.MasterKind
import com.cardforge.data.MasterUsage
import com.cardforge.model.NamedEntry
import com.cardforge.ui.theme.*

/**
 * 属性・種族・カテゴリ・カウンターの一覧を出し、その場で追加・名前変更・削除ができる。
 * カード作成中でも直せるよう、カード編集画面からも開ける。
 *
 * 「追加」のボタンは一覧の上に置く（以前は一覧の下にあり、項目が多いと一覧に押し出されて、画面の外で押せなかった）。
 *
 * - [onAdd] / [onRename] は、名前を受け付けたら true を返す。false なら名前の入力欄を開いたままにする。
 * - [checkName] を渡すと、付けられない名前の理由を、打っているうちに入力欄の下に出す（保存する側と同じ決まり。
 *   全角と半角・大文字と小文字だけが違う同じ名前も止める）。2つ目の引数は、名前を変えている項目（追加なら null）。
 * - [usage] は、項目の id → 使われ方。行に「12枚で使用中」と出し、削除の確認に、消すと何が起きるかを並べる。
 */
@Composable
fun MasterEntryManagerDialog(
    kind: MasterKind,
    entries: List<NamedEntry>,
    onAdd: (String) -> Boolean,
    onRename: (NamedEntry, String) -> Boolean,
    onDelete: (NamedEntry) -> Unit,
    onDismiss: () -> Unit,
    checkName: ((String, NamedEntry?) -> String?)? = null,
    usage: Map<String, MasterUsage> = emptyMap()
) {
    var editing by remember { mutableStateOf<NamedEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<NamedEntry?>(null) }

    AppDialog(
        title = "${kind.label}の管理",
        onDismiss = onDismiss,
        dismissLabel = "閉じる"
    ) {
        OutlineButton("${kind.label}を追加", Modifier.fillMaxWidth(), icon = Icons.Rounded.Add) { adding = true }
        Text(
            "名前を変えると、その${kind.label}を使っている全てのカードの表示も変わります。",
            style = MaterialTheme.typography.bodySmall,
            color = OnSurfaceVariant
        )

        if (entries.isEmpty()) {
            Text("まだ${kind.label}がありません。", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        }

        Column {
            entries.forEachIndexed { index, entry ->
                key(entry.id) {
                    if (index > 0) HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(vertical = Space.xs)
                        ) {
                            Text(entry.name, style = MaterialTheme.typography.bodyLarge, color = OnSurface)
                            // 「12枚で使用中」「使っているカードはありません」（数える側の文）。
                            usage[entry.id]?.let {
                                Text(it.label, style = MaterialTheme.typography.bodySmall, color = OnSurfaceMuted)
                            }
                        }
                        IconButton(onClick = { editing = entry }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "名前を変更", tint = OnSurfaceVariant)
                        }
                        IconButton(onClick = { pendingDelete = entry }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "削除", tint = DangerText)
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        NameInputDialog(
            title = "${kind.label}を追加",
            initial = "",
            label = "${kind.label}名",
            // 同じ種類に同じ名前があれば、入力欄の下で知らせて保存させない（「属性・種族・カテゴリ」の画面と同じ）。
            existingNames = entries.map { it.name },
            validate = checkName?.let { check -> { name -> check(name, null) } },
            onDismiss = { adding = false },
            onConfirm = {
                // 全角・半角や大文字・小文字だけが違う同じ名前は、呼び出し側（repository.addMasterEntry）も止める。
                // そのときは入力欄を開いたままにする（何も書き換えない）。
                if (onAdd(it)) adding = false
            }
        )
    }

    editing?.let { entry ->
        NameInputDialog(
            title = "${kind.label}の名前を変更",
            initial = entry.name,
            label = "${kind.label}名",
            existingNames = entries.filter { it.id != entry.id }.map { it.name },
            validate = checkName?.let { check -> { name -> check(name, entry) } },
            onDismiss = { editing = null },
            onConfirm = {
                if (onRename(entry, it)) editing = null
            }
        )
    }

    pendingDelete?.let { entry ->
        // 消すと何が起きるか（使っているカードの数と名前）を、数える側の文で並べる。使っていなければ、ひとこと。
        val lines = usage[entry.id]?.deletionLines.orEmpty()
        ConfirmDialog(
            title = "${kind.label}を削除",
            message = "「${entry.name}」を削除します。" +
                if (lines.isEmpty()) "この${kind.label}を使っているカードはありません。"
                else "\n" + lines.joinToString("\n") { "・$it" },
            confirmLabel = "削除",
            confirmSound = Sfx.DELETE,
            onConfirm = {
                onDelete(entry)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}
