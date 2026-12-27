package com.cardforge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.AppSettings
import com.cardforge.data.CpuReading
import com.cardforge.data.FxSpeed
import com.cardforge.data.LibraryRepository
import com.cardforge.ui.theme.*
import kotlin.math.roundToInt

// ===========================================================================
// 設定
//
// 音・振動・演出の速さ・デュエルの確認と、効果音の試聴。変えた瞬間に保存され、すぐに効く。
// ここの説明の文は「いまアプリが実際にすること」だけを書く。動きを変えたら、文も直すこと:
//   振動          … Feedback.haptic を呼ぶ所（盤面の当たり・長押し・共通部品の切り替え）
//   演出の速さ    … DuelFx.speed と DuelController.aiPauseScale（どちらも fxSpeed.factor）
//   CPU の読み    … CpuReading.applyTo（LibraryRepository.duelCpu が、デュエルを作るときに読む。途中のデュエルは変わらない）
//   ターン終了の前 … GameEngine.endTurnCheck（攻撃できるモンスターが残っているときだけ）
//   画面を渡す確認 … DuelController.handoverEnabled / waitingFor（ターンの替わり目と、相手への問い合わせ）
//   必ず渡す      … DuelController.hotseatStrictWindows（選べるものが無い窓でも渡す。自動対戦の計測で 35 回 → 171 回）
// ===========================================================================

/** 行の左右の余白。 */
private val RowInset: Dp = 20.dp

/**
 * 設定のシート。デュエル中でも、ほかの画面からでも同じものを開く。
 */
@Composable
fun SettingsSheet(repository: LibraryRepository, onDismiss: () -> Unit) {
    AppSheet(
        onDismiss = onDismiss,
        // 中身（SettingsContent）が自分で送れる一覧なので、シートの側では送らない。
        scrollable = false,
        contentPadding = PaddingValues(0.dp)
    ) {
        SettingsContent(
            settings = repository.settings,
            onChange = repository::updateSettings,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

/** 設定の中身。シートの外（設定だけの画面など）にもそのまま置ける。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsContent(
    settings: AppSettings,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val feedback = LocalFeedback.current
    var showSoundTest by rememberSaveable { mutableStateOf(false) }
    // スイッチや選ぶチップは、切り替えの軽い振動を自分で返す（LabeledSwitch・ChoiceChip）。ここでは足さない。
    val row = Modifier.padding(horizontal = RowInset)

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = Space.xl)
    ) {
        item {
            Text(
                "設定",
                style = MaterialTheme.typography.headlineSmall,
                color = OnSurface,
                modifier = Modifier
                    .padding(horizontal = RowInset)
                    .padding(bottom = Space.sm)
                    .semantics { heading() }
            )
        }

        // ---- 音と振動 ----
        item { SectionLabel("音と振動") }
        item {
            LabeledSwitch("効果音", settings.soundOn, row) { on ->
                onChange { it.copy(soundOn = on) }
                if (on) {
                    // 入れた瞬間から音の用意を始め、その音で確かめられるようにする。
                    feedback.warmUp()
                    feedback.sound(Sfx.UI_CONFIRM)
                }
            }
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
            LabeledSwitch(
                "振動",
                settings.hapticsOn,
                row,
                supporting = "攻撃が当たったとき、カードを長押ししたとき、スイッチやチップを切り替えたときなどに、短く震えます。"
            ) { on ->
                onChange { it.copy(hapticsOn = on) }
                // 入れたときは、その振動で確かめられるようにする（切り替えの軽い振動は、まだ切のうちに出るので届かない）。
                if (on) feedback.haptic(Haptic.TAP)
            }
        }

        // ---- デュエル ----
        item { SectionDivider() }
        item { SectionLabel("デュエル") }
        item {
            Column(Modifier.padding(horizontal = RowInset, vertical = Space.sm)) {
                Text("演出の速さ", style = MaterialTheme.typography.bodyLarge, color = OnSurface)
                EvenText(
                    "召喚や攻撃などの演出と、CPU が次の手を打つまでの間が短くなります。",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
                ChoiceChipRow(
                    items = FxSpeed.entries,
                    selected = settings.fxSpeed,
                    itemLabel = { it.label },
                    modifier = Modifier.padding(top = Space.sm)
                ) { speed -> if (settings.fxSpeed != speed) onChange { it.copy(fxSpeed = speed) } }
            }
        }
        item {
            Column(Modifier.padding(horizontal = RowInset, vertical = Space.sm)) {
                Text(TrainWords.READING_TITLE, style = MaterialTheme.typography.bodyLarge, color = OnSurface)
                // 文は、段ごとに何を読むかだけ。どれだけ手強くなるかは、遊び方（HelpCpu）に書く。
                EvenText(TrainWords.READING_NOTE, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                // 選ぶものは3つ（はやい・ふつう・じっくり）。1つずつ 48dp の押す場所を持たせ、見た目の高さは上の「演出の速さ」の
                // チップとそろえる。
                FlowRow(
                    Modifier
                        .padding(top = Space.xs)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    CpuReading.entries.forEach { reading ->
                        ChoiceChip(
                            reading.label,
                            selected = settings.cpuReading == reading,
                            modifier = Modifier.defaultMinSize(minHeight = Dimens.chipInGroup)
                        ) { if (settings.cpuReading != reading) onChange { it.copy(cpuReading = reading) } }
                    }
                }
            }
        }
        item {
            LabeledSwitch(
                "ターン終了の前に確認する",
                settings.confirmEndTurn,
                row,
                supporting = "攻撃できるモンスターが残っているのに「ターン終了」を押したとき、終えてよいかを確かめます。"
            ) { on -> onChange { it.copy(confirmEndTurn = on) } }
        }
        item {
            LabeledSwitch(
                "2人対戦で画面を渡す確認を出す",
                settings.hotseatHandover,
                row,
                supporting = "2人で1台を使うとき、ターンが替わるたびと、相手が応答を選ぶたびに、盤面と手札を隠して" +
                    "「端末を渡してください」と出します。受け取った人が押すと続きます。"
            ) { on -> onChange { it.copy(hotseatHandover = on) } }
        }
        // 渡す確認を出しているときだけ意味のある設定なので、そのときだけ出す（一段下げて、上の設定の続きだと分かるようにする）。
        if (settings.hotseatHandover) {
            item(key = "strict-handover") {
                LabeledSwitch(
                    "応答の機会ごとに、必ず渡す",
                    settings.hotseatStrictWindows,
                    Modifier.padding(start = RowInset + Space.lg, end = RowInset),
                    supporting = "入にすると、召喚・発動・攻撃・フェイズの変わり目などのたびに、相手に応答できるカードが無くても" +
                        "端末を渡します。渡されたかどうかで伏せカードや手札を読まれなくなる代わりに、渡す回数が5倍ほどに増えます。" +
                        "切のあいだは、相手が応答できるときだけ渡します（渡された時点で、応答できると分かります）。"
                ) { on -> onChange { it.copy(hotseatStrictWindows = on) } }
            }
        }

        // ---- 効果音の試聴 ----
        item { SectionDivider() }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (showSoundTest) "閉じる" else "開く"
                    ) { showSoundTest = !showSoundTest }
                    .semantics { stateDescription = if (showSoundTest) "開いています" else "閉じています" }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = RowInset, vertical = Space.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("サウンドテスト", style = MaterialTheme.typography.bodyLarge, color = OnSurface)
                    EvenText(
                        "効果音を1つずつ鳴らして確かめます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                }
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = OnSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = if (showSoundTest) 180f else 0f }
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
                EvenText(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant,
                    modifier = Modifier.padding(horizontal = RowInset, vertical = Space.xs)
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

/** 設定のまとまりの見出し。セクション（SectionCard）の見出しと同じ金の文字。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = Gold,
        modifier = Modifier
            .padding(horizontal = RowInset, vertical = 6.dp)
            .semantics { heading() }
    )
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(Modifier.padding(vertical = Space.sm), thickness = Dimens.hairline, color = OutlineVariant)
}

/** 音量のつまみ。動かしている間は保存せず、離したときに1回だけ保存する。 */
@Composable
private fun VolumeRow(volume: Float, enabled: Boolean, onCommit: (Float) -> Unit) {
    var dragging by remember(volume) { mutableFloatStateOf(volume) }
    val percent = (dragging * 100).roundToInt()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = RowInset, vertical = Space.xs)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "音量",
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) OnSurface else Disabled,
                modifier = Modifier.weight(1f)
            )
            Text(
                "$percent%",
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = if (enabled) OnSurfaceVariant else Disabled
            )
        }
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onCommit(dragging) },
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = Accent,
                activeTrackColor = Accent,
                inactiveTrackColor = Surface3,
                disabledThumbColor = Disabled,
                disabledActiveTrackColor = Disabled,
                disabledInactiveTrackColor = Surface3
            ),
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
    val name = sfxLabel(sfx)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "鳴らす", onClick = onPlay)
            .heightIn(min = Dimens.touchMin)
            .padding(horizontal = RowInset, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = if (enabled) AccentBright else Disabled)
        Spacer(Modifier.width(Space.md))
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) OnSurface else Disabled,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(Space.sm))
        // 開発者に伝えるときの名前。読み上げでは日本語の名前だけで足りるので、英字は読ませない。
        Text(
            sfx.name,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            color = if (enabled) OnSurfaceMuted else Disabled,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { }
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
    AppDialog(
        title = "カードデータを読み込めませんでした",
        // 「戻る」では閉じない（どちらかのボタンで選んでもらう）。
        onDismiss = {},
        dismissOnOutsideTap = false,
        buttons = {
            val wide = Modifier.fillMaxWidth()
            // 写しが無いときは、押すと取り戻せない。赤いボタンで念を押す。
            if (hasCopy) PrimaryButton("初期データで始める", wide.heightIn(min = Dimens.button)) { repository.acknowledgeLoadProblem() }
            else DangerButton("初期データで始める", wide) { repository.acknowledgeLoadProblem() }
            if (onQuit != null) OutlineButton("アプリを閉じる", wide, onClick = onQuit)
        }
    ) {
        // 「初期データで始める」を押したのに書けなかったとき（端末の空きが無いなど）。
        // 知らせは閉じずに残し、元のファイルもそのまま守っている。押した直後に目に入るよう、いちばん上に出す。
        if (repository.saveFailed) {
            InfoBanner(
                "初期データを保存できませんでした。端末の空き容量を確かめてから、もう一度押してください。",
                tone = BannerTone.Danger
            )
        }
        EvenText(
            "保存してあるカードとデッキを開けませんでした。" +
                if (hasCopy) "元のファイルはそのまま残してあり、写しも取りました。"
                else "元のファイルはそのまま残してありますが、写しは作れませんでした。"
        )
        EvenText(
            "「初期データで始める」を押すと、元のファイルを初期データで置き換えます" +
                (if (hasCopy) "（写しは残ります）。" else "。作ったカードとデッキは取り戻せなくなります。") +
                if (onQuit != null) "置き換えたくなければ「アプリを閉じる」を押してください。" else ""
        )
        // 問い合わせのときに伝えてもらうための控え。
        Text(
            listOfNotNull(problem.backupFileName?.let { "写し: $it" }, problem.detail).joinToString("\n"),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = OnSurfaceMuted,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis
        )
    }
}
