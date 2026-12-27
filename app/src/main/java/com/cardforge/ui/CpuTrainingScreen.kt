package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.learn.CpuTrainingHolder
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingRequest
import com.cardforge.ui.theme.Accent
import com.cardforge.ui.theme.Boost
import com.cardforge.ui.theme.DangerText
import com.cardforge.ui.theme.Dimens
import com.cardforge.ui.theme.GoldBright
import com.cardforge.ui.theme.OnSurface
import com.cardforge.ui.theme.OnSurfaceVariant
import com.cardforge.ui.theme.OutlineVariant
import com.cardforge.ui.theme.Pill
import com.cardforge.ui.theme.Space
import com.cardforge.ui.theme.Surface3
import com.cardforge.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

// ===========================================================================
// 「CPUを鍛える」の画面
//
// 鍛える中身（対戦を打つ・覚える・確かめる・保存する）は learn/ にあり、アプリに1つの係（LibraryRepository.training）が
// 持っている。この画面は、その係に「始める」「止める」「使う／使わない」「消す」を頼み、進み具合と結果を言葉で見せるだけ。
// 言葉と場合分けは CpuTrainingWords.kt（ただの関数。テストで確かめる）。
//
// 決めごと：
// - 鍛えるのは、この画面が出ている間だけ。「戻る」は、鍛えている間なら「このまま鍛える／止めて戻る」を聞く。
//   デュエルと同時には鍛えない（CPU の考える時間を取り合うため）。遊び方は、この画面の上に重ねて開く（鍛えたまま読める）。
// - アプリが裏へ回ったら止める（[AppHidden]。電源ボタンで画面を消したときも同じ）。裏では Android に止められることがあり、
//   止まったまま時間だけが過ぎると、確かめが少ない対戦で終わってしまう。止めれば、そこまでに覚えたことは保存される。戻ってきたら、止めたことを言う。
// - 画面を点けたままにするのは、鍛えている間だけ。終わった・止めた・画面を離れたら、端末の設定どおりに消える。
// - 回そのものは係が持つので、画面の作り直し（回転など）では止まらない。画面の側は「この画面で始めた回があるか」だけを
//   覚えておき（作り直しをまたぐ）、作り直しのあとも同じ回の続きを見せる。
// - 始めた・終わった・止まったときは、いちばん上から見せ直す（[TrainPage]）。時間を選ぶ所は頁の下のほうにあるので、送った
//   位置のまま中身だけが替わると、進み具合も結果も画面の外に出たままになる。
// - 確かめの途中の「止める」は、その確かめを捨てることになるので、聞いてから止める。覚えている間の「止める」は、何も
//   失わないので聞かない。
// - 学習のファイルを書き換えるボタン（スイッチ・「学習を消す」）は、画面の外の糸で書き、書けなければ、その場で言う。
// ===========================================================================

/**
 * アプリが裏へ回った（ほかのアプリに切り替えた・画面を消した）ことを、聞きたい画面に知らせる窓口。
 * MainActivity が onStop で [fire] を呼ぶ（画面の作り直しのための onStop では呼ばない）。
 */
object AppHidden {
    /** [listen] の取り消し。 */
    fun interface Registration {
        fun remove()
    }

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** 裏へ回ったときに [onHidden] を呼ぶ。要らなくなったら、返したもので取り消す。 */
    fun listen(onHidden: () -> Unit): Registration {
        listeners += onHidden
        return Registration { listeners -= onHidden }
    }

    /** 裏へ回った。 */
    fun fire() {
        listeners.forEach { it() }
    }
}

/** アプリが裏へ回ったとき：鍛えている回があれば止める（そこまでに覚えたことは残る）。止めたら true。 */
fun CpuTrainingHolder.stopWhenHidden(): Boolean {
    if (!running.value) return false
    stop()
    return true
}

/**
 * 学習のファイルを書き換える操作（[change]：使う／使わない・学習を消す）を、画面の外の糸で行う。端末の空きが無いなどで
 * 書けなければ false を返す（ファイルは元のまま）。投げられたままにすると、スイッチを押しただけでアプリが落ちる。
 */
internal suspend fun changeTrainingFile(change: () -> Unit): Boolean = withContext(Dispatchers.IO) {
    try {
        change()
        true
    } catch (e: IOException) {
        false
    }
}

/**
 * 「CPUを鍛える」の画面。[onOpenDecks] は、使えるデッキが無いときの「デッキの一覧を開く」（渡さなければ出さない）。
 */
@Composable
fun CpuTrainingScreen(
    repository: LibraryRepository,
    onBack: () -> Unit,
    onOpenDecks: (() -> Unit)? = null
) {
    val holder = repository.training
    val session by holder.session.collectAsState()
    val running by holder.running.collectAsState()
    val revision by holder.revision.collectAsState()

    // この画面を開いている間に始めた（または動いているのを見つけた）回があるか。前に開いたときの古い結果は出さない。
    var mine by rememberSaveable { mutableStateOf(false) }
    // その回が終わるところを、まだ見ていないか。画面の作り直しのあとに、これが残っているのに回が無ければ、
    // 鍛えている途中でアプリごと止められたということ（戻ってきたら、そう言う）。
    var open by rememberSaveable { mutableStateOf(false) }
    // アプリが裏へ回ったために、その回を止めたか。
    var hidden by rememberSaveable { mutableStateOf(false) }
    // その回を始めたとき、対戦で鍛えた CPU を使っていたか（終わって使わなくなったら、結果の箱でそう言う）。
    var usedBefore by rememberSaveable { mutableStateOf(false) }
    var minutes by rememberSaveable { mutableIntStateOf(TrainWords.DEFAULT_MINUTES) }
    var askLeave by rememberSaveable { mutableStateOf(false) }
    var askForget by rememberSaveable { mutableStateOf(false) }
    var askStop by rememberSaveable { mutableStateOf(false) }
    // スイッチを押してから、書き終わるまでの間の「使う」（書けなければ、元の位置に戻る）。書いていなければ null。
    var switching by remember { mutableStateOf<Boolean?>(null) }
    // 書けなかった・消せなかったことの知らせ。
    var fileTrouble by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(running, session) {
        if (running) {
            // 動いている回を見つけたら（画面の作り直しのあとなど）、この画面の回として扱う。
            mine = true
            open = true
        } else {
            askLeave = false
            askStop = false
            // 回が終わったところを見た。
            if (session != null) open = false
        }
    }

    // 進み具合は1秒に何度も変わる。見た目（局の数・残りの分・棒の段）が変わったときだけ受け取る。
    // 回が替わったら、前の回の進み具合は持ち越さない（新しい回の値から始める）。
    val current = session
    val shown = remember(current) { mutableStateOf(current?.progress?.value) }
    LaunchedEffect(current) {
        current?.progress
            ?.map { it to trainRun(it) }
            ?.distinctUntilChanged { a, b -> a.second == b.second && a.first.phase == b.first.phase && a.first.result == b.first.result }
            ?.collect { shown.value = it.first }
    }
    val progress = shown.value

    // 記録の説明は、回が終わった・使う／使わないを替えた・消した（revision）ときと、カードやデッキを直したときに読み直す。
    // 鍛えている間は読み直さない（回が数秒ごとに書いているファイルを、描くたびに読まない）。
    val library = repository.library
    val saved = remember(revision, running, library) { holder.summary() }
    val summary = switching?.let { saved.copy(inUse = it) } ?: saved
    val refusalReason = remember(revision, running, library) { if (running) null else holder.refusal() }
    val model = trainScreenModel(
        summary = summary,
        reading = repository.settings.cpuReading,
        progress = progress,
        running = running,
        mine = mine,
        open = open,
        hidden = hidden,
        refusalReason = refusalReason,
        minutes = minutes,
        usedBefore = usedBefore,
        fileTrouble = fileTrouble
    )

    // 鍛えている間だけ、画面を消さない。終わった・止めた・この画面を離れたら元に戻す。
    val view = LocalView.current
    DisposableEffect(view, running) {
        view.keepScreenOn = running
        // 終わった・止めた（running が変わった）ときも、画面を離れたときも、ここを通る。
        onDispose { view.keepScreenOn = false }
    }

    // 裏へ回ったら止める。止めたことは、戻ってきたときに結果の箱で言う。
    DisposableEffect(holder) {
        val registration = AppHidden.listen { if (holder.stopWhenHidden()) hidden = true }
        onDispose { registration.remove() }
    }

    fun leave() {
        when (leaveStep(running)) {
            LeaveStep.LEAVE -> onBack()
            LeaveStep.ASK -> askLeave = true
        }
    }
    // 端末の「戻る」も、鍛えている間は同じように聞く。
    BackHandler(enabled = running) { askLeave = true }

    CpuTrainingContent(
        model = model,
        onBack = ::leave,
        onMinutes = { minutes = it },
        onStart = {
            hidden = false
            mine = true
            open = true
            usedBefore = summary.inUse
            fileTrouble = null
            // 確かめは、いまの「CPU の読み」で打つ（プレイヤーが実際に対戦する CPU について確かめる）。両方の席がその読みなので、
            // 読む段ほど確かめの対戦が少ない。測った値（この机の上、人手 3、スターターのデッキ、16 局の組の数。スマホは測っていない）：
            // 確かめの 270 秒（15 分の回）で はやい 422・ふつう 253・じっくり 66 組（レビュー r9）、90 秒（5 分の回）で 107・69・24 組
            // （r14）。バーンのデッキでは 270 秒で 26・23・21 組。判定には 8 組が要る（TrainingStats.MIN_GROUPS）。スマホが 5〜10 倍
            // 遅いと仮に置くと、じっくりの 15 分の回は 6〜13 組、5 分の回は 2〜4 組。じっくりでも ふつう の読み（CpuProduct.READING_NORMAL）で
            // 確かめれば組は増えるが、確かめるのは対戦で会う CPU ではなくなる。どちらにするかは持ち主の決め（r14 では替えていない）。
            holder.start(TrainingRequest.ofMinutes(model.minutes, repository.settings.cpuReading.plan))
        },
        onStop = { if (progress?.phase == TrainingPhase.CHECKING) askStop = true else holder.stop() },
        onUse = { on ->
            if (switching == null) {
                switching = on
                scope.launch {
                    fileTrouble = if (changeTrainingFile { holder.setUse(on) }) null else TrainWords.USE_NOT_SAVED
                    switching = null
                }
            }
        },
        onForget = { askForget = true },
        onOpenDecks = onOpenDecks
    )

    val leftMillis = progress?.leftMillis ?: 0
    if (askLeave && running) {
        StopDialog(
            leaveQuestion(checking = progress?.phase == TrainingPhase.CHECKING, leftMillis),
            onStay = { askLeave = false },
            onStop = {
                askLeave = false
                holder.stop()
                onBack()
            }
        )
    }
    if (askStop && running) {
        StopDialog(
            stopCheckQuestion(leftMillis),
            onStay = { askStop = false },
            onStop = {
                askStop = false
                holder.stop()
            }
        )
    }

    if (askForget) {
        ConfirmDialog(
            title = TrainWords.FORGET_TITLE,
            message = TrainWords.FORGET_MESSAGE,
            confirmLabel = TrainWords.FORGET_CONFIRM,
            confirmSound = Sfx.DELETE,
            onConfirm = {
                askForget = false
                // 消したあとは、前の回の結果も出さない（もう無い記録の話になる）。
                mine = false
                open = false
                hidden = false
                scope.launch {
                    fileTrouble = if (changeTrainingFile { holder.forget() }) null else TrainWords.NOT_FORGOTTEN
                }
            },
            onDismiss = { askForget = false }
        )
    }
}

/** 止める前の確かめ。続けるほうが主のボタン（外側を触る・「戻る」も、続ける）。 */
@Composable
private fun StopDialog(question: StopQuestion, onStay: () -> Unit, onStop: () -> Unit) {
    AppDialog(
        title = question.title,
        onDismiss = onStay,
        buttons = {
            val wide = Modifier.fillMaxWidth()
            PrimaryButton(question.stay, wide, onClick = onStay)
            OutlineButton(question.stop, wide, onClick = onStop)
        }
    ) {
        EvenText(question.message)
    }
}

/** 下のボタンが「始める」と「止める」で入れ替わってから、押しても受けない間（ミリ秒）。 */
private const val SwapGuardMillis = 600L

/**
 * 画面の中身（[model] を上から並べるだけ。鍛えることについての状態は持たない）。
 *
 * いちばん大事なボタン（始める・止める）は下のバーに固定する。鍛えられないときは、理由の箱の中のボタンが主になる。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CpuTrainingContent(
    model: TrainScreenModel,
    onBack: () -> Unit,
    onMinutes: (Int) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onUse: (Boolean) -> Unit,
    onForget: () -> Unit,
    onOpenDecks: (() -> Unit)? = null
) {
    val run = model.run
    val running = run != null
    val nav = LocalAppNav.current

    // 段が替わったら、送った位置は持ち越さず、いちばん上から見せる。始めるたびに [starts] も替える：始めた途端に断られて、
    // 段が「終わったあと」のまま替わらないときも、上から見せ直すため。覚えておく名前を段ごとに分けてあるので、アプリごと
    // 止められて別の段で戻ってきたときも、前の段の位置は使わない。
    // （key { } で包むと、段が替わったあと、下の Scaffold の中身が描き直されなくなった。包まずに、状態だけを替える。）
    var starts by rememberSaveable { mutableIntStateOf(0) }
    val scroll = rememberSaveable(model.page, starts, saver = ScrollState.Saver, key = "train-scroll-${model.page}") { ScrollState(0) }

    // 「始める」と「止める」は同じ場所で入れ替わる。終わる間際に押した「止める」が次の回を始めてしまったり、
    // ゆっくりした二度押しが、始めた回をすぐ止めてしまったりしないように、入れ替わった直後の押しは受けない。
    var settled by remember { mutableStateOf(running) }
    LaunchedEffect(running) {
        if (settled != running) {
            delay(SwapGuardMillis)
            settled = running
        }
    }

    ScreenScaffold(
        title = TrainWords.TITLE,
        onBack = onBack,
        actions = {
            // 鍛えている間も開ける（この画面の上に重ねるので、回は続く）。
            IconButton(onClick = { nav.openHelp(HelpTopic.RULES, HelpCpu.CHIP) }) {
                Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = "遊び方（CPU と対戦する）")
            }
        },
        bottomBar = when {
            run != null -> {
                { OutlineButton(run.stopLabel, Modifier.weight(1f)) { if (settled) onStop() } }
            }
            model.canStart -> {
                {
                    PrimaryButton(model.startLabel, Modifier.weight(1f)) {
                        if (!settled) {
                            starts++
                            onStart()
                        }
                    }
                }
            }
            else -> null
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.md)
        ) {
            if (run != null) {
                RunCard(run)
                InfoBanner(TrainWords.DEVICE_NOTE, tone = BannerTone.Info)
                if (model.statusShown) StatusCard(model, onUse, onForget)
                return@Column
            }

            model.notice?.let { InfoBanner(it, tone = BannerTone.Notice) }
            model.outcome?.let { OutcomeCard(it, onOpenDecks, onForget.takeIf { model.canForget }) }
            model.refusal?.let { RefusalBox(it, onOpenDecks, onForget.takeIf { model.canForget }, model.fileTrouble) }

            // 何をする画面か。鍛えたことのある人には畳んでおく（見出しを押せば読める）。
            var introOpen by rememberSaveable { mutableStateOf(!model.status.trained) }
            SectionCard(
                title = "CPUを鍛えるとは",
                // 畳んである間は、中身を1行で言う。
                subtitle = if (introOpen) null else TrainWords.INTRO_SHORT,
                collapsible = true,
                expanded = introOpen,
                onExpandedChange = { introOpen = it }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    TrainWords.INTRO.forEach { sentence ->
                        EvenText(sentence, style = MaterialTheme.typography.bodyMedium, color = OnSurface)
                    }
                }
                EvenText(TrainWords.HONEST, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
            }

            StatusCard(model, onUse, onForget)

            if (model.canStart) {
                SectionCard(title = "鍛える時間") {
                    // チップは1つずつ 48dp の押す場所を持つ（まとまりの中の詰めた並びにはしない）。
                    FlowRow(
                        Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(Space.sm)
                    ) {
                        model.minutesOffered.forEach { m ->
                            ChoiceChip("${m}分", selected = m == model.minutes) { onMinutes(m) }
                        }
                    }
                    model.minutesNotes.forEach { note ->
                        EvenText(note, style = MaterialTheme.typography.bodySmall, color = OnSurface)
                    }
                    EvenText(TrainWords.TIME_NOTE, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                }
                InfoBanner(TrainWords.DEVICE_NOTE, tone = BannerTone.Info)
            }
        }
    }
}

/** 判定や終わり方ごとの印と色。色だけに頼らず、印の形と言葉でも分かるようにする。 */
private class Mark(val icon: ImageVector, val tint: Color)

private fun markOf(verdict: TrainVerdict): Mark = when (verdict) {
    TrainVerdict.STRONGER -> Mark(Icons.AutoMirrored.Rounded.TrendingUp, Boost)
    TrainVerdict.SAME -> Mark(Icons.AutoMirrored.Rounded.TrendingFlat, GoldBright)
    TrainVerdict.WEAKER -> Mark(Icons.AutoMirrored.Rounded.TrendingDown, DangerText)
    // 「？」の丸は遊び方のボタンに見えるので、「まだ」を砂時計で示す。
    TrainVerdict.UNKNOWN -> Mark(Icons.Rounded.HourglassEmpty, OnSurfaceVariant)
}

/** 印と、大きめの言葉の1行。[subject] は、どの CPU の話か（CPU が2つあるときだけ、上に小さく添える）。 */
@Composable
private fun Headline(mark: Mark, text: String, subject: String? = null) {
    if (subject != null) Text(subject, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 印の意味は右の言葉が言っているので、読み上げには出さない。
        Icon(mark.icon, contentDescription = null, tint = mark.tint, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(Space.sm))
        EvenText(text, style = MaterialTheme.typography.titleLarge, color = OnSurface, modifier = Modifier.weight(1f))
    }
}

/** 「学ぶ前の CPU に 212勝 188敗」。 */
@Composable
private fun RecordLine(text: String) {
    EvenText(text, style = MaterialTheme.typography.bodyLarge.tabular(), color = OnSurface)
}

/** 「いまの状態」：鍛えたか・確かめの結果・数・知らせと、「鍛えた CPU を使う」「学習を消す」。 */
@Composable
private fun StatusCard(model: TrainScreenModel, onUse: (Boolean) -> Unit, onForget: () -> Unit) {
    val status = model.status
    SectionCard(title = "いまの状態") {
        // すぐ上の結果の箱が同じ判定と記録を出しているときは、ここでは繰り返さない。
        if (model.statusVerdictShown) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Headline(
                    if (status.problem != null) Mark(Icons.Rounded.ErrorOutline, DangerText) else markOf(status.verdict),
                    status.headline,
                    status.subject
                )
                status.record?.let { RecordLine(it) }
                EvenText(model.statusDetail, style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
            }
        }
        Facts(status.facts)
        (status.notes + listOfNotNull(model.newerNote)).forEach { InfoBanner(it, tone = BannerTone.Info) }
        if (status.trained || model.canForget) {
            HorizontalDivider(thickness = Dimens.hairline, color = OutlineVariant)
            if (status.trained) {
                LabeledSwitch(
                    TrainWords.USE_SWITCH,
                    checked = model.use.on,
                    supporting = model.use.supporting,
                    enabled = model.use.available,
                    onCheckedChange = onUse
                )
            }
            // 記録を消すボタンが上の断りの箱にあるときは、失敗の知らせもそちらに出す。
            model.fileTrouble?.takeIf { model.refusal?.action != RefusalAction.FORGET }?.let { TroubleBanner(it) }
            if (model.canForget) {
                DangerTextAction(
                    TrainWords.FORGET,
                    Modifier.flushStart(),
                    icon = Icons.Rounded.DeleteOutline,
                    onClick = onForget
                )
            }
        }
    }
}

/** 書けなかった・消せなかったことの知らせ。押したボタンのすぐ下に出るので、下のバーの陰にあれば、そこまで送る。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TroubleBanner(text: String) {
    val shown = remember { BringIntoViewRequester() }
    LaunchedEffect(text) {
        // 帯の大きさと場所が決まってから送る。
        withFrameNanos { }
        shown.bringIntoView()
    }
    InfoBanner(text, Modifier.bringIntoViewRequester(shown), tone = BannerTone.Danger)
}

/** 名前と値の並び（無ければ何も置かない）。 */
@Composable
private fun Facts(facts: List<Pair<String, String>>) {
    if (facts.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        facts.forEach { (name, value) -> FactRow(name, value) }
    }
}

/**
 * 「最後に鍛えた日　12月25日 14:30」の1行。名前が左、値が右。横に並べると入らないとき（狭い画面で文字を大きくしている
 * とき）は、値を次の行へ送る（値の途中では折らない）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FactRow(name: String, value: String) {
    FlowRow(
        // 名前と値を、ひとまとまりで読ませる。
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            name,
            style = MaterialTheme.typography.bodySmall,
            color = OnSurfaceVariant,
            modifier = Modifier.padding(end = Space.md).align(Alignment.CenterVertically)
        )
        Text(value, style = MaterialTheme.typography.bodyMedium.tabular(), color = OnSurface)
    }
}

/** 鍛えている間：していること・時間の棒・残り・対戦の数・止めたらどうなるか。 */
@Composable
private fun RunCard(run: TrainRun) {
    SectionCard(title = "鍛えています") {
        Column(
            // していることが変わったら（覚える → 確かめる）、読み上げる。
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Schedule, contentDescription = null, tint = GoldBright, modifier = Modifier.size(Dimens.icon))
                Spacer(Modifier.width(Space.sm))
                Text(run.phaseLine, style = MaterialTheme.typography.titleLarge, color = OnSurface, modifier = Modifier.weight(1f))
            }
            EvenText(run.phaseDetail, style = MaterialTheme.typography.bodyMedium, color = OnSurface)
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            TimeBar(run.fraction, run.leftLine)
            Text(run.leftLine, style = MaterialTheme.typography.bodyMedium.tabular(), color = OnSurface)
        }
        Facts(run.facts)
        run.notes.forEach { EvenText(it, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant) }
        EvenText(run.stopNote, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
    }
}

/** 選んだ時間のうち、どこまで過ぎたかの棒。動き続ける印は置かない（鍛えている間じゅう、画面を描き続けないように）。 */
@Composable
private fun TimeBar(fraction: Float, left: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(Pill)
            .background(Surface3)
            .semantics {
                contentDescription = "時間の進み具合"
                stateDescription = left
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
            }
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(Accent)
        )
    }
}

/** 終わった回の結果：言葉での結果・記録・これからどうなるか（鍛えられなかったときは、理由と次にすること）。 */
@Composable
private fun OutcomeCard(outcome: TrainOutcome, onOpenDecks: (() -> Unit)?, onForget: (() -> Unit)?) {
    val mark = when {
        outcome.verdict != null -> markOf(outcome.verdict)
        outcome.phase == TrainingPhase.FAILED -> Mark(Icons.Rounded.ErrorOutline, DangerText)
        else -> Mark(Icons.Rounded.PauseCircleOutline, OnSurfaceVariant)
    }
    SectionCard(
        title = "今回の結果",
        // 結果が出たら、読み上げる。
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Headline(mark, outcome.headline, outcome.subject)
            outcome.record?.let { RecordLine(it) }
            outcome.recordNote?.let { EvenText(it, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant) }
        }
        if (outcome.lines.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                outcome.lines.forEach { EvenText(it, style = MaterialTheme.typography.bodyMedium, color = OnSurface) }
            }
        }
        Facts(outcome.facts)
        outcome.refusal?.let { RefusalBody(it, onOpenDecks, onForget) }
    }
}

/** 始める前から分かっている、鍛えられない理由の箱。 */
@Composable
private fun RefusalBox(refusal: TrainRefusal, onOpenDecks: (() -> Unit)?, onForget: (() -> Unit)?, fileTrouble: String?) {
    SectionCard(title = "いまは鍛えられません") {
        RefusalBody(refusal, onOpenDecks, onForget)
        if (fileTrouble != null && refusal.action == RefusalAction.FORGET) TroubleBanner(fileTrouble)
    }
}

/** 理由（赤い帯）と、どうすればよいかと、そのためのボタン。 */
@Composable
private fun RefusalBody(refusal: TrainRefusal, onOpenDecks: (() -> Unit)?, onForget: (() -> Unit)?) {
    InfoBanner(refusal.text, tone = BannerTone.Danger)
    refusal.advice?.let { EvenText(it, style = MaterialTheme.typography.bodyMedium, color = OnSurface) }
    when (refusal.action) {
        RefusalAction.OPEN_DECKS ->
            if (onOpenDecks != null) PrimaryButton("デッキの一覧を開く", Modifier.fillMaxWidth(), onClick = onOpenDecks)
        // 消す前には、いつもの確かめが出る。
        RefusalAction.FORGET ->
            if (onForget != null) OutlineButton(TrainWords.FORGET, Modifier.fillMaxWidth(), icon = Icons.Rounded.DeleteOutline, onClick = onForget)
        RefusalAction.NONE -> Unit
    }
}
