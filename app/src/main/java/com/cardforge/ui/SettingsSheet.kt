package com.cardforge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.cardforge.audio.Sfx
import com.cardforge.data.AppSettings
import com.cardforge.data.FxSpeed
import com.cardforge.data.LibraryRepository
import kotlin.math.roundToInt

/**
 * 設定のシート。音・振動・演出の速さ・デュエルの確認と、効果音の試聴。
 *
 * 変えた瞬間に保存され、すぐに効く。デュエル中でも、ホームからでも同じものを開く。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(repository: LibraryRepository, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        SettingsContent(
            settings = repository.settings,
            onChange = repository::updateSettings
        )
    }
}

/** 設定の中身。シートの外（設定だけの画面など）にもそのまま置ける。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsContent(
    settings: AppSettings,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val feedback = LocalFeedback.current
    var showSoundTest by rememberSaveable { mutableStateOf(false) }

    // スイッチの切り替えには軽い振動だけを返す（音は付けない）。
    fun toggle(change: (AppSettings) -> AppSettings) {
        onChange(change)
        feedback.haptic(Haptic.TICK)
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Text(
                "設定",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() }
            )
        }

        // ---- 音と振動 ----
        item { SectionLabel("音と振動") }
        item {
            SwitchRow(
                title = "効果音",
                checked = settings.soundOn,
                onCheckedChange = { on ->
                    toggle { it.copy(soundOn = on) }
                    if (on) {
                        // 入れた瞬間から音の用意を始め、その音で確かめられるようにする。
                        feedback.warmUp()
                        feedback.sound(Sfx.UI_CONFIRM)
                    }
                }
            )
        }
        item {
            VolumeRow(
                volume = settings.soundVolume,
                enabled = settings.soundOn,
                onCommit = { value ->
                    onChange { it.copy(soundVolume = value) }
                    // 離したところの大きさで1つ鳴らす。
                    feedback.preview(Sfx.UI_CONFIRM)
                }
            )
        }
        item {
            SwitchRow(
                title = "振動",
                description = "攻撃が当たったときや長押しのときに、短く震えます。",
                checked = settings.hapticsOn,
                onCheckedChange = { on ->
                    onChange { it.copy(hapticsOn = on) }
                    // 入れたときは、その振動で確かめられるようにする。
                    if (on) feedback.haptic(Haptic.TAP)
                }
            )
        }

        // ---- デュエル ----
        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
        item { SectionLabel("デュエル") }
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("演出の速さ", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "召喚や攻撃などの演出の速さです。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    FxSpeed.entries.forEachIndexed { index, speed ->
                        SegmentedButton(
                            selected = settings.fxSpeed == speed,
                            onClick = { if (settings.fxSpeed != speed) toggle { it.copy(fxSpeed = speed) } },
                            shape = SegmentedButtonDefaults.itemShape(index, FxSpeed.entries.size)
                        ) { Text(speed.label, maxLines = 1) }
                    }
                }
            }
        }
        item {
            SwitchRow(
                title = "ターン終了の前に確認する",
                description = "攻撃できるモンスターが残っているときに、確かめます。",
                checked = settings.confirmEndTurn,
                onCheckedChange = { on -> toggle { it.copy(confirmEndTurn = on) } }
            )
        }
        item {
            SwitchRow(
                title = "2人対戦で画面を渡す確認を出す",
                description = "手番が替わるとき、相手に手札が見えないように確認を挟みます。",
                checked = settings.hotseatHandover,
                onCheckedChange = { on -> toggle { it.copy(hotseatHandover = on) } }
            )
        }

        // ---- 効果音の試聴 ----
        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (showSoundTest) "閉じる" else "開く"
                    ) { showSoundTest = !showSoundTest }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("サウンドテスト", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "効果音を1つずつ鳴らして確かめます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (showSoundTest) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null
                )
            }
        }
        if (showSoundTest) {
            item {
                val note = when {
                    !settings.soundOn -> "効果音が切になっています。入れると試せます。"
                    feedback.soundPreparing -> "音を用意しています。少し待つと鳴るようになります。"
                    else -> "タップすると鳴ります。気になる音があれば、右の英字の名前で伝えてください。"
                }
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
            }
            Sfx.Group.entries.sortedByDescending { it.ordinal }.forEach { group ->
                item(key = "group-${group.name}") {
                    SectionLabel(if (group == Sfx.Group.DUEL) "盤面の音" else "操作の音")
                }
                items(Sfx.entries.filter { it.group == group }, key = { it.name }) { sfx ->
                    SoundTestRow(
                        sfx = sfx,
                        enabled = settings.soundOn,
                        onPlay = { feedback.preview(sfx) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .semantics { heading() }
    )
}

/** 行のどこを押しても切り替わるスイッチの行。 */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // 切り替えは行が受ける。スイッチ自身は見た目だけ。
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** 音量のつまみ。動かしている間は保存せず、離したときに1回だけ保存する。 */
@Composable
private fun VolumeRow(volume: Float, enabled: Boolean, onCommit: (Float) -> Unit) {
    var dragging by remember(volume) { mutableFloatStateOf(volume) }
    val percent = (dragging * 100).roundToInt()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .alpha(if (enabled) 1f else 0.5f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("音量", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                "$percent%",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onCommit(dragging) },
            enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = "効果音の音量"
                stateDescription = "$percent%"
            }
        )
    }
}

/** 効果音1つぶんの行。押すと鳴る。 */
@Composable
private fun SoundTestRow(sfx: Sfx, enabled: Boolean, onPlay: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "鳴らす", onClick = onPlay)
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(sfxLabel(sfx), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        // 開発者に伝えるときの名前。
        Text(
            sfx.name,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

/** 効果音の、遊ぶ人に見せる名前。 */
internal fun sfxLabel(sfx: Sfx): String = when (sfx) {
    Sfx.TURN_MINE -> "自分のターン開始"
    Sfx.TURN_OPP -> "相手のターン開始"
    Sfx.SUMMON -> "召喚"
    Sfx.ACTIVATE -> "発動（魔法・効果）"
    Sfx.ACTIVATE_TRAP -> "発動（罠）"
    Sfx.ATTACK_SWING -> "攻撃（振りかぶり）"
    Sfx.ATTACK_HIT -> "攻撃（命中）"
    Sfx.TARGET -> "対象に取る"
    Sfx.DESTROY -> "破壊"
    Sfx.GRAVEYARD -> "墓地へ送る"
    Sfx.BANISH -> "除外"
    Sfx.RETURN -> "手札・デッキに戻る"
    Sfx.VANISH -> "消滅（トークン）"
    Sfx.DAMAGE -> "ダメージ"
    Sfx.DAMAGE_BIG -> "大ダメージ・とどめ"
    Sfx.RECOVER -> "回復"
    Sfx.DRAW -> "ドロー"
    Sfx.SET -> "セット"
    Sfx.FLIP -> "反転（裏から表）"
    Sfx.POSITION -> "表示形式の変更"
    Sfx.PHASE -> "フェイズの切り替え"
    Sfx.PHASE_BATTLE -> "バトルフェイズ"
    Sfx.COUNTER -> "カウンター"
    Sfx.NEGATE -> "無効"
    Sfx.PROMPT -> "問い合わせ"
    Sfx.VICTORY -> "勝利"
    Sfx.DEFEAT -> "敗北"
    Sfx.UI_TAP -> "タップ"
    Sfx.UI_CONFIRM -> "決定"
    Sfx.UI_CANCEL -> "取り消し"
    Sfx.UI_ERROR -> "できない操作"
    Sfx.CARD_SELECT -> "カードを選ぶ"
    Sfx.SAVE -> "保存"
    Sfx.DELETE -> "削除"
    Sfx.DUEL_START -> "デュエル開始"
}

// ===========================================================================
// 保存データを読めなかったときの知らせ
// ===========================================================================

/**
 * 保存してあったカードデータを読めなかったときに出す知らせ。問題が無ければ何も出さない。
 * 画面のいちばん外側（AppRoot の隣）に置く。
 *
 * 「初期データで始める」を押すまで、元のファイルは書き換わらない
 * （[LibraryRepository.loadProblem] / [LibraryRepository.acknowledgeLoadProblem]）。
 * 外側を押しても「戻る」でも閉じない。知らないうちに先へ進んで、データを失うことの無いようにする。
 *
 * [onQuit] を渡すと「アプリを閉じる」も出す。押せば何も書き換えずに終われる。
 */
@Composable
fun LoadProblemDialog(repository: LibraryRepository, onQuit: (() -> Unit)? = null) {
    val problem = repository.loadProblem ?: return
    val hasCopy = problem.backupFileName != null
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        // 文字を大きくしている端末でも本文が画面に収まるよう、見出しは標準より一回り小さくする。
        title = { Text("カードデータを読み込めませんでした", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 「初期データで始める」を押したのに書けなかったとき（端末の空きが無いなど）。
                // 知らせは閉じずに残し、元のファイルもそのまま守っている。押した直後に目に入るよう、いちばん上に出す。
                if (repository.saveFailed) {
                    Text(
                        "初期データを保存できませんでした。端末の空き容量を確かめてから、もう一度押してください。",
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    "保存してあるカードとデッキを開けませんでした。" +
                        if (hasCopy) "元のファイルはそのまま残してあり、写しも取りました。"
                        else "元のファイルはそのまま残してありますが、写しは作れませんでした。"
                )
                Text(
                    "「初期データで始める」を押すと、元のファイルを初期データで置き換えます" +
                        (if (hasCopy) "（写しは残ります）。" else "。作ったカードとデッキは取り戻せなくなります。") +
                        if (onQuit != null) "置き換えたくなければ「アプリを閉じる」を押してください。" else ""
                )
                // 問い合わせのときに伝えてもらうための控え。
                Text(
                    listOfNotNull(problem.backupFileName?.let { "写し: $it" }, problem.detail).joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { repository.acknowledgeLoadProblem() }) {
                Text(
                    "初期データで始める",
                    // 写しが無いときは、押すと取り戻せない。色で念を押す。
                    color = if (hasCopy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = if (onQuit == null) null else {
            { TextButton(onClick = onQuit) { Text("アプリを閉じる") } }
        }
    )
}
