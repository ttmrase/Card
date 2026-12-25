package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.zIndex
import com.cardforge.audio.Sfx
import com.cardforge.data.AppSettings
import com.cardforge.data.LibraryRepository
import com.cardforge.game.BoardSignal
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.game.CpuThinker
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.game.locationOf
import com.cardforge.game.mayKnow
import com.cardforge.model.CardKind
import com.cardforge.model.MasterData
import com.cardforge.model.Phase
import com.cardforge.model.ZoneType
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

@Composable
fun DuelScreen(
    repository: LibraryRepository,
    config: DuelConfig,
    onExit: () -> Unit
) {
    val library = repository.library
    val feedback = LocalFeedback.current
    val nav = LocalAppNav.current
    var showSettings by remember { mutableStateOf(false) }
    // 「もう一度」で数を進めると、新しいデュエルとして作り直す。
    var round by remember { mutableIntStateOf(0) }
    key(round) {
        // CPU の考えは画面の外の糸で動かす（考えている間も、画面は描き続け、触れても答える。CpuThinker.kt）。
        val controller = remember { DuelController(library, config, thinker = CpuThinker.background()) }
        // コントローラを捨てるとき（デュエルの画面を出る・「もう一度」）に、動いている操作と AI の番を打ち切る。
        // 操作の寿命はコントローラが持つので、盤面（[DuelTable]）が出入りしても打ち切られない（[DuelController.close]）。
        DisposableEffect(controller) {
            onDispose { controller.close() }
        }
        DuelTable(
            controller = controller,
            master = library.master,
            onExit = onExit,
            onRematch = { round++ },
            // 音の入切は設定に残す。次のデュエルや「もう一度」でも戻らない。
            settings = repository.settings,
            onToggleSound = {
                repository.updateSettings { it.copy(soundOn = !it.soundOn) }
                feedback.haptic(Haptic.TICK)
                // 入れたときは、その音で確かめられるようにする。
                if (repository.settings.soundOn) feedback.sound(Sfx.UI_CONFIRM)
            },
            onOpenSettings = { showSettings = true },
            onChangeSettings = repository::updateSettings,
            // デュエルの上に重ねて開く（盤面はそのまま残る）。
            onOpenHelp = { nav.openHelp(HelpTopic.DUEL_SCREEN) }
        )
    }
    if (showSettings) {
        SettingsSheet(repository, onDismiss = { showSettings = false })
    }
}

/**
 * デュエルの画面本体。盤面・演出・操作の欄をまとめる。
 * 作り済みの [controller] を受け取るので、決まった盤面を描いて確かめることもできる。
 *
 * 画面の作り：上の帯、その下に盤面（相手の欄・相手の手札・相手の場・中央の帯・自分の場・自分の欄・手札）。
 * カードの操作・攻撃の相手・エンジンからの問い合わせは、盤面の下側（手札のすぐ上）に重ねる欄で出す。
 * 2人で1台を使うときは、端末を渡す間、画面いっぱいの覆いに替える（[HandoverCover]）。
 */
@Composable
fun DuelTable(
    controller: DuelController,
    master: MasterData,
    onExit: () -> Unit,
    onRematch: () -> Unit,
    /** 音・振動・演出の速さなどの好み。 */
    settings: AppSettings = AppSettings(),
    onToggleSound: () -> Unit = {},
    /** 設定を開く。渡さなければ、設定のボタンは出さない。 */
    onOpenSettings: (() -> Unit)? = null,
    /** 設定を書き換える。渡さなければ、メニューの中の切り替え（2人対戦の受け渡しの厳しさ）は出さない。 */
    onChangeSettings: (((AppSettings) -> AppSettings) -> Unit)? = null,
    /** 遊び方を開く。渡さなければ、メニューにその入口は出さない。 */
    onOpenHelp: (() -> Unit)? = null
) {
    val state = controller.state
    val engine = controller.engine
    val config = controller.config
    val scope = rememberCoroutineScope()

    // 2人で1台の受け渡し（設定の「2人対戦で画面を渡す確認を出す」と、その厳しさ）。AI 戦では入れても働かない。
    // 最初の1コマから効かせるために、ここで入れる（あとから入れると、その1コマだけ、まだ端末を持っていない人の
    // 手札が表で描かれる）。値が変わったときだけ入れ直す。
    remember(controller, settings.hotseatHandover, settings.hotseatStrictWindows) {
        controller.handoverEnabled = settings.hotseatHandover
        controller.hotseatStrictWindows = settings.hotseatStrictWindows
    }

    // エンジンを動かす処理は、この画面の置き場の道具で動かす。寿命はコントローラが持つので、画面が離れても止まらず、
    // 待っている問い合わせは次に付いた画面に出る。止めるのはコントローラを捨てるとき（[DuelController.close]）。
    DisposableEffect(controller, scope) {
        controller.attach(scope)
        onDispose { controller.detach(scope) }
    }
    // 描き終えた盤面の番号を知らせる。描き直す前の古いボタンからの操作を、入口で弾くため。
    val revision = controller.revision
    SideEffect { controller.markShown(revision) }

    val fx = remember(controller) { DuelFx(state) }
    // 端末の「アニメーションを無効にする」が入っているか（演出を回し始めるときに分かる）。
    var systemMotionOff by remember { mutableStateOf(false) }
    // 設定の「演出の速さ」。次に始まる演出から効く。AI が1手ごとに置く間も同じ割合で縮める。
    // 端末がアニメーションを無効にしているときは、演出が最速で流れる（[DuelFx.pace]）ので、AI の間もそれに揃える
    // （演出だけ速く、間は標準のまま、というちぐはぐを避ける）。
    SideEffect {
        fx.speed = settings.fxSpeed.factor
        controller.aiPauseScale =
            if (systemMotionOff) maxOf(settings.fxSpeed.factor, DuelFx.REDUCED_MOTION_SPEED) else settings.fxSpeed.factor
    }
    // 演出の処理は画面にいる間ずっと回り続けるので、いつも最新の窓口を使うようにする。
    val feedback by rememberUpdatedState(LocalFeedback.current)
    var caption by remember { mutableStateOf<BoardSignal?>(null) }
    // 音と振動を選ぶときの「自分」。AI 戦では人間の側。2人で1台なら、どちらも自分として扱う。
    val soundViewer: Int? = if (config.versusAi) controller.humanIndex else null

    // 盤面の出来事を演出にする。音と振動は、演出の始まりと山場（当たる瞬間）に合わせる。
    LaunchedEffect(fx) {
        systemMotionOff = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        fx.run(
            onStart = { signal ->
                feedback.signalStarted(signal, soundViewer)
                if (signal.kind !in quietKinds) caption = signal
            },
            onCue = { signal -> feedback.signalPeaked(signal) }
        )
    }
    // AI は演出が追いつく（山場を越える）のを待ってから次の手を打つ。何も起きなかった手のあとは待たない（AiPacing）。
    SideEffect {
        controller.awaitPresentation = {
            withTimeoutOrNull(12_000) { snapshotFlow { fx.caughtUp }.first { it } }
        }
        // 攻撃を宣言したモンスターは、決着が付くまで相手の手前で構えている。エンジンが相手の応答を待っている間と、
        // 人の操作の処理が続いている間は、構えたままにする（どちらでもなくなったら、攻撃は途中で終わったと見て戻す）。
        fx.engineHolds = { controller.pendingPrompt != null || (controller.busy && !controller.aiThinking) }
    }
    // 相手の手番になったら AI に打たせる。ターンの番号も見る（1つの操作の中で手番が人を通り抜けて AI に戻ると、
    // 手番の番号だけでは変わったことに気付けない）。操作の終わりにはコントローラも自分で確かめる（[DuelController.startAiTurn]）。
    LaunchedEffect(state.turn, state.turnPlayerIndex) {
        if (config.versusAi && state.turnPlayerIndex == controller.aiIndex && !state.finished) {
            controller.startAiTurn()
        }
    }

    val idle by remember(fx) { derivedStateOf { fx.idle } }
    val settled by remember(fx) { derivedStateOf { fx.settled } }

    // ---- 2人で1台：だれが端末を持っているか ----------------------------------
    // 受け渡しを使うとき、盤面は「端末を持っていると確かめた人」（holder）を下に描く。渡してもらうのを待つ相手
    // （waitingFor）がいる間は、演出がひと区切りついたところで盤面を覆いに替える。いちど覆ったら、受け取った人が
    // ボタンを押すまで覆ったままにする（演出が始まっても戻さない）。
    val waitingFor = controller.waitingFor
    var coverLatched by remember(controller) { mutableStateOf(false) }
    val coverUp = waitingFor != null && (coverLatched || controller.holder == null || settled)
    SideEffect { if (coverLatched != coverUp) coverLatched = coverUp }
    // 手放した時点のログの位置。次に受け取るとき、そこから先を「直前の出来事」として見せる。
    val leftAt = remember(controller) { mutableStateMapOf<Int, Long>() }
    LaunchedEffect(coverUp) {
        if (coverUp) controller.holder?.let { leftAt[it] = state.logEntries.lastOrNull()?.seq ?: -1L }
    }

    // 受け渡しを使わない2人対戦は、手番の側を下に出す。入れ替えは演出が済んでから。
    var hotseatBottom by remember { mutableIntStateOf(state.turnPlayerIndex) }
    LaunchedEffect(idle, state.turnPlayerIndex) {
        if (idle) hotseatBottom = state.turnPlayerIndex
    }
    val bottomIndex = when {
        config.versusAi -> controller.humanIndex
        controller.handoverActive -> controller.holder ?: state.turnPlayerIndex
        else -> hotseatBottom
    }
    val bottom = state.players[bottomIndex]
    val top = state.players[1 - bottomIndex]
    // 画面を見ている人。見せてよいカードは、この人で決める（決定14）。
    val viewerIndex = controller.screenViewer(bottomIndex)

    // エンジンからの問い合わせ。演出が一段落してから出す（相手のカードの発動を見てから答えられるように）。
    // 遊び方に覆われている間（settled が偽）と、端末を渡している間は出さない。
    val prompt = controller.shownPrompt?.takeIf { settled && !coverUp }

    val interactive = state.turnPlayerIndex == bottomIndex &&
        !controller.aiThinking &&
        // 前の操作を処理している間は、次の操作を受け付けない。
        !controller.busy &&
        controller.pendingPrompt == null &&
        waitingFor == null &&
        !state.finished &&
        settled

    var selected by remember { mutableStateOf<CardInstance?>(null) }
    var detail by remember { mutableStateOf<CardInstance?>(null) }
    var attacker by remember { mutableStateOf<CardInstance?>(null) }
    var statusFor by remember { mutableStateOf<PlayerState?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var logCard by remember { mutableStateOf<CardInstance?>(null) }
    var zoneViewer by remember { mutableStateOf<Pair<Int, ZoneType>?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    // 降参を確かめている相手（降参するプレイヤーの番号）。
    var concedeAsk by remember { mutableStateOf<Int?>(null) }
    // 「ターン終了」の確認に出す文。攻撃できるモンスターが残っているときだけ入る（設定で切れる）。
    var endTurnWarning by remember { mutableStateOf<String?>(null) }
    // 決着のあと、結果の画面をどけて盤面を見ているか。
    var peekBoard by remember { mutableStateOf(false) }
    // 決着の画面の出かた（音・振動を出したか、出てくる動きの進み）。デュエルごとに1つ。盤面を見て戻るたびに
    // 決着の画面は作り直されるので、ここで持っておかないと、戻るたびに決着の音が鳴る（レビュー RY-2）。
    val resultEntrance = remember(controller) { ResultEntrance() }
    // 画面からの短いお知らせ（「裏側のカードは確認できません」など）。
    var notice by remember { mutableStateOf<String?>(null) }

    // カードの選択で、いま選んでいるカード。盤面のカードを押しても選べるよう、欄の外で持つ。
    // 鍵は「待っている問い合わせ」そのもの（画面に出しているかどうかではなく）。遊び方を開いて欄がいったん消えても、
    // 同じ問い合わせなら、選びかけのカードは残る。
    val pending = controller.pendingPrompt
    val picks = remember(pending) { mutableStateListOf<CardInstance>() }
    var promptCollapsed by remember(pending) { mutableStateOf(false) }

    // ---- エンジンからのお知らせの出し先 ----------------------------------------
    // ふだんは相手の手札の行の右側に浮かせて、少しすると消える（[ToastStack]）。問い合わせの欄が出ている間は、欄の中
    // （見出しのすぐ下）に移し、その問い合わせに答えるまで出しておく。欄は手札の上から盤面の上端まで伸びることが
    // あり、浮かせたお知らせはその下敷きになる：コストを選び直させるとき、エンジンは「その組み合わせでは、残りの
    // コストを払えない。選び直してください。」と知らせて同じ問い合わせを出し直すが、低い画面では、選んだものが
    // 黙って消えたようにしか見えなかった（レビュー RY-1）。相手が見せたカードのお知らせと応答の問い合わせ、
    // 受け渡しのあとにまとめて届くお知らせと問い合わせも、同じ組み合わせ。
    val promptNotices = remember(pending) { mutableStateListOf<String>() }
    val arriving: List<DuelToast> = if (prompt != null) controller.shownToasts else emptyList()
    // 欄に移した分は、コントローラの並びからは抜く（欄と盤面の上端の両方に出さない。あとで蒸し返さない）。
    // 組み立ての最中には書き換えず、組み立てが済んでから移す。移すまでの1コマも、欄には出しておく。
    if (arriving.isNotEmpty()) {
        SideEffect {
            promptNotices.addAll(arriving.map { it.text })
            controller.toasts.removeAll(arriving)
        }
    }
    val noticesInPrompt: List<String> = if (arriving.isEmpty()) promptNotices else promptNotices + arriving.map { it.text }
    // 盤面の上端に、もう出したことのあるお知らせ（番号）。端末を渡すときに片付ける。
    val shownToastIds = remember(controller) { mutableSetOf<Long>() }
    // 問い合わせが出たら、開いていたカードの欄や攻撃の相手選びは片付ける（欄は1度に1つ）。
    LaunchedEffect(prompt) {
        if (prompt != null) {
            selected = null
            attacker = null
            statusFor = null
        }
    }
    // 端末を渡す間は、前の人が開いていたものをすべて閉じる（別の窓は覆いの上に残ってしまう）。
    LaunchedEffect(coverUp) {
        if (coverUp) {
            selected = null
            detail = null
            attacker = null
            statusFor = null
            showLog = false
            logCard = null
            zoneViewer = null
            endTurnWarning = null
            concedeAsk = null
            // もう見せたお知らせも片付ける。消すための時計は盤面と一緒に止まるので、残しておくと、その人が次に
            // 端末を受け取ったとき（1ターン後や2ターン後）に、済んだ操作の話がもう一度出る（レビュー RY-3）。
            // まだ出していないお知らせ（相手あてで、相手が受け取るのを待っているもの）は残す。
            controller.toasts.removeAll { it.id in shownToastIds }
            shownToastIds.clear()
        }
    }

    // 攻撃を選んでいる途中でフェイズや手番が変わったら取り消す。
    LaunchedEffect(state.phase, state.turnPlayerIndex) { attacker = null }

    // デュエルの間は画面を消さない。考えている間や相手の番を見ている間に暗くなると、流れが切れる。
    // 画面を離れたら元に戻す（ホームやカードの編集では、端末の設定どおりに消える）。
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // いま使えるカード。操作できるときだけ光らせる。エンジンへの問い合わせは盤面が変わったときだけ（1度で全部）。
    val usable: Set<CardInstance> = remember(revision, state.phase, interactive, bottomIndex) {
        if (interactive) engine.actionableCards(bottom) else emptySet()
    }
    val attackTargets: List<CardInstance> = remember(attacker, revision, state.phase) {
        if (attacker != null) engine.attackTargets() else emptyList()
    }
    // 攻撃の相手を選んでいて、直接攻撃もできるか。できるなら、相手の欄そのものも押して攻撃できるようにする。
    val directAttacker: CardInstance? = remember(attacker, revision, state.phase) {
        attacker?.takeIf { engine.canAttackDirectlyWith(it) }
    }
    // カードを選ぶ問い合わせの候補。盤面にある候補は光らせ、押して選べる（欄をたたんで盤面で選ぶこともできる）。
    val candidates: List<CardInstance> = (prompt as? DuelPrompt.CardSelection)?.candidates.orEmpty()

    // ---- カードを押したとき ------------------------------------------------
    val declare: (CardInstance, CardInstance?) -> Unit = { by, target ->
        attacker = null
        controller.act { declareAttack(by, target) }
    }
    val onCardTap: (CardInstance) -> Unit = { card ->
        val asked = prompt
        val by = attacker
        when {
            // 問い合わせの候補なら、盤面のカードを押しても選べる（相手の裏側のカードも、選ぶことはできる）。
            asked is DuelPrompt.CardSelection && candidates.any { it === card } -> togglePick(asked, picks, card)
            // 攻撃の相手を選んでいるとき。
            by != null && attackTargets.any { it === card } -> declare(by, card)
            // 見ている人が知ってはいけないカード（相手の裏側のカード・手札）は開かない（決定14）。
            !controller.mayInspect(card, bottomIndex) -> notice = hiddenNotice(card, state.locationOf(card)?.zone)
            // 問い合わせに答えている途中は、ほかのカードは中身を確かめるだけ。
            asked != null -> detail = card
            // バトルフェイズに攻撃できる自分のモンスターを押したら、そのまま攻撃の相手選びへ（攻撃役の切り替えも同じ）。
            interactive && state.phase == Phase.BATTLE && bottom.monsterZones.any { it === card } &&
                engine.canStartAttack(card) -> {
                attacker = card
                selected = null
                statusFor = null
            }

            by != null -> detail = card
            // 開いているカードをもう一度押したら、欄を閉じる（欄の下に隠れた自分の場を見たいとき）。
            card === selected -> selected = null
            else -> {
                selected = card
                statusFor = null
            }
        }
    }
    // 長押しは、いつでもカードを大きく見る。「開いた」の振動は、長押しを受ける共通の部品（tapOrHold）が返す
    // （ここでも返すと、1回の長押しで2度求めることになる）。
    val onCardHold: (CardInstance) -> Unit = { card ->
        if (controller.mayInspect(card, bottomIndex)) {
            detail = card
        } else {
            notice = hiddenNotice(card, state.locationOf(card)?.zone)
        }
    }
    val markOf: (CardInstance) -> SlotMark? = { card ->
        when {
            picks.any { it === card } -> SlotMark.CHOSEN
            candidates.any { it === card } -> SlotMark.USABLE
            attackTargets.any { it === card } -> SlotMark.TARGET
            card === attacker || card === selected -> SlotMark.CHOSEN
            usable.any { it === card } -> SlotMark.USABLE
            else -> null
        }
    }

    // 端末の「戻る」。いきなりデュエルを抜けない。開いているものを1つずつ片付け、何も無ければメニューを出す。
    // 問い合わせが出ているときは、その安全な側のボタンと同じ答えにする（[backAnswer]）。
    BackHandler {
        val asked = prompt
        when {
            coverUp -> showMenu = true
            state.finished -> if (peekBoard) peekBoard = false else onExit()
            asked != null -> backAnswer(controller, asked)
            attacker != null -> attacker = null
            statusFor != null -> statusFor = null
            selected != null -> selected = null
            else -> showMenu = true
        }
    }

    // 欄の中の文字は、端末の文字の大きさの設定どおりにする（盤面だけを 1.15 倍までに抑える）。
    val fullDensity = LocalDensity.current

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
    ) {
        if (coverUp && waitingFor != null) {
            val receiver = state.players[waitingFor]
            val recap = remember(waitingFor, state.logEntries.size) {
                val from = leftAt[waitingFor] ?: -1L
                state.logEntries.filter { it.seq > from }.map { it.text.trim('─', ' ') }
            }
            HandoverCover(
                to = receiver,
                state = state,
                recap = recap,
                // 覆いの下で演出が終わりきってから渡す（途中で向きを替えると、演出の位置がずれる）。
                ready = idle,
                onConfirm = { controller.confirmHandover() },
                onMenu = { showMenu = true },
                modifier = Modifier
                    .statusBarsPadding()
                    .navigationBarsPadding()
            )
        } else {
            CappedFontScale(1.15f) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    DuelHeader(
                        turn = state.turn,
                        turnOwner = state.turnPlayer.name,
                        // 2人対戦では、どちらの番も「自分たちの番」として金色にする。
                        mine = !config.versusAi || state.turnPlayerIndex == bottomIndex,
                        soundOn = settings.soundOn,
                        onToggleSound = onToggleSound,
                        onOpenSettings = onOpenSettings,
                        onShowLog = { showLog = true },
                        onBack = { showMenu = true }
                    )

                    BoxWithConstraints(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        // 手札の高さは、カードの幅（置き場の幅 ÷ 5.6 を 62〜84dp に）から決める。低い画面では盤面の2割まで。
                        val handCardWidth = ((maxWidth - 24.dp) / 5.6f).coerceIn(62.dp, 84.dp)
                        val handHeight = min(handCardWidth / CARD_ASPECT + HAND_LIFT + 2.dp, maxHeight * 0.2f)
                        val aboveHand = maxHeight - handHeight - 12.dp

                        // 盤面の下側に欄（カードの操作・攻撃の相手・問い合わせ）が立っているか。
                        val panelStanding = !state.finished &&
                            (prompt != null || attacker != null || statusFor != null || selected != null)
                        // 相手の欄の高さ（名前やライフの桁で変わる）。その下の行がどこにあるかは、ここから決まる。
                        var foePanelHeight by remember { mutableIntStateOf(0) }
                        val foePanel = with(LocalDensity.current) { foePanelHeight.toDp() }
                        val foeHandTop = BoardEdge + foePanel + BoardGap

                        // 問い合わせの欄の上端が、相手の欄か相手の手札の行の途中に来たら、その行を覆うところまで伸ばす
                        // （いちばん高い欄の上端は、盤面の上端から 2dp 下）。
                        val stretches = remember(foePanel) {
                            listOf(
                                // 相手の名前とライフの数字の高さまで。それより低ければ、どちらも欄の上に全部見えている。
                                PanelStretch(below = 0.dp, reach = 36.dp),
                                // 枚数と、直前の出来事の字幕の行。
                                PanelStretch(below = foeHandTop - 4.dp, reach = FoeHandHeight + 2.dp)
                            )
                        }

                        // お知らせ（画面からのもの・エンジンからのもの）と、その濃さ。消えるまでの時計はここで回す。置き場所は、
                        // 欄が開いているかどうかで替わる（[ToastStack]）ので、そのたびに出し直さないように。
                        val toast = if (prompt == null) controller.shownToasts.firstOrNull() else null
                        val noticeFade = rememberToastFade(notice, ms = 1800) { notice = null }
                        val toastFade = rememberToastFade(
                            toast?.id, ms = 2800, onShown = { toast?.let { shownToastIds += it.id } }
                        ) {
                            toast?.let { controller.toasts.remove(it) }
                        }
                        val toasts: @Composable (Modifier, Boolean) -> Unit = { place, overPanel ->
                            ToastStack(
                                notice = notice,
                                noticeFade = noticeFade,
                                toast = toast?.text,
                                toastFade = toastFade,
                                overPanel = overPanel,
                                onNoticeDone = { notice = null },
                                onToastDone = { toast?.let { controller.toasts.remove(it) } },
                                modifier = place
                            )
                        }

                        Column(
                            Modifier
                                .fillMaxSize()
                                .drawBehind { drawDuelMat() }
                                .graphicsLayer {
                                    val shake = fx.boardShake() * density * 0.5f
                                    translationX = shake
                                    translationY = shake * 0.4f
                                }
                                // 盤面の何も無い所（空いた枠・すき間）を押したら、開いているカードの欄を閉じる。
                                // カードやボタンを押したときは、そちらが先に受けるので、ここには来ない。
                                .pointerInput(Unit) {
                                    detectTapGestures {
                                        selected = null
                                        statusFor = null
                                        // 演出が溜まっているときは、早送りにもなる。
                                        fx.hurry()
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = BoardEdge),
                            verticalArrangement = Arrangement.spacedBy(BoardGap)
                        ) {
                            val openZone: (PlayerState, ZoneType) -> Unit = { player, zone ->
                                zoneViewer = player.index to zone
                            }
                            // プレイヤーに掛かっている効果（「〜できない」など）の数。あれば欄に印を出す。
                            val viewerPlayer = state.players[viewerIndex]
                            val topStatus = remember(top, viewerPlayer, revision, state.phase) {
                                engine.playerStatus(top, viewerPlayer).size
                            }
                            val bottomStatus = remember(bottom, viewerPlayer, revision, state.phase) {
                                engine.playerStatus(bottom, viewerPlayer).size
                            }
                            // 場のカードにいま効いているもの（耐性・攻撃できない・そのほか）。枠に小さな印で出す。
                            // 盤面が変わるたびに1度だけ集める（合図の数は、処理の途中で盤面が動いたことの目印）。
                            val slotStatus = remember(viewerIndex, revision, state.phase, state.turn, state.signalCount) {
                                boardStatus(engine, state, viewerIndex)
                            }
                            val statusOf: (CardInstance) -> SlotStatus? = { slotStatus[it.uid] }
                            // 裏面で描くカードの、読み上げ用の呼び名（だれの、どの枠のカードか）。
                            val hiddenName: (CardInstance) -> String = { state.hiddenSlotName(it) }
                            PlayerPanel(
                                player = top,
                                isTurnPlayer = state.turnPlayerIndex == top.index,
                                thinking = controller.aiThinking && top.index == controller.aiIndex,
                                fx = fx,
                                onOpenZone = openZone,
                                modifier = Modifier.onSizeChanged { foePanelHeight = it.height },
                                statusCount = topStatus,
                                onOpenStatus = { statusFor = top; selected = null },
                                onDirectAttack = directAttacker?.takeIf { interactive }?.let { by -> { declare(by, null) } }
                            )
                            OpponentHand(
                                player = top,
                                turn = state.turn,
                                fx = fx,
                                onInspect = onCardTap,
                                modifier = Modifier
                                    .height(FoeHandHeight)
                                    // 長いお知らせは、下の行（相手の魔法・罠）の上まで伸びる。その下敷きにならないように。
                                    .zIndex(1f),
                                // 直前の出来事の字幕とお知らせは、相手の手札の行の右側に出す（手札には重ねない）。
                                trailing = {
                                    // 上の欄のライフが動いている間は、浮かぶ数字と重なるので字幕を隠す。お知らせが出ている間も、
                                    // その後ろからはみ出して見えないように隠す。
                                    val lifeMoving = fx.playing.any {
                                        (it.signal.kind == BoardSignalKind.DAMAGE || it.signal.kind == BoardSignalKind.RECOVER) &&
                                            it.signal.playerIndex == top.index
                                    }
                                    SignalCaption(caption, hidden = lifeMoving || notice != null || toast != null) { caption = null }
                                    if (!panelStanding) toasts(Modifier.align(Alignment.TopEnd), false)
                                }
                            )
                            ZoneRow(
                                zones = top.spellTrapZones,
                                kind = SlotKind.SPELL_TRAP,
                                fx = fx,
                                isRevealed = { state.mayKnow(it, viewerIndex) },
                                modifier = Modifier.weight(1f),
                                markOf = markOf,
                                onClick = onCardTap,
                                onLongClick = onCardHold,
                                statusOf = statusOf,
                                hiddenName = hiddenName
                            )
                            ZoneRow(
                                zones = top.monsterZones,
                                kind = SlotKind.MONSTER,
                                fx = fx,
                                isRevealed = { state.mayKnow(it, viewerIndex) },
                                modifier = Modifier.weight(1f),
                                engine = engine,
                                markOf = markOf,
                                onClick = onCardTap,
                                onLongClick = onCardHold,
                                statusOf = statusOf,
                                hiddenName = hiddenName
                            )

                            val myTurn = state.turnPlayerIndex == bottomIndex
                            PhaseStrip(
                                // 自分の番は、押したボタンにすぐ答える。相手の番は、演出に合わせて進める。
                                phase = rememberReachedPhase(state, fx).let { if (myTurn) state.phase else it },
                                turn = state.turn,
                                turnOwner = state.turnPlayer.name,
                                mine = myTurn && !state.finished,
                                interactive = interactive,
                                attacking = attacker != null,
                                fx = fx,
                                onCancelAttack = { attacker = null },
                                onNextPhase = { controller.act { advancePhase() } },
                                onEndTurn = {
                                    // まだ攻撃できるモンスターがいるのにターンを終えようとしたら、一度確かめる。
                                    val warning = if (settings.confirmEndTurn) engine.endTurnCheck(bottom).sentence else null
                                    if (warning != null) endTurnWarning = warning
                                    else controller.act { endTurnImmediately() }
                                }
                            )

                            ZoneRow(
                                zones = bottom.monsterZones,
                                kind = SlotKind.MONSTER,
                                fx = fx,
                                isRevealed = { state.mayKnow(it, viewerIndex) },
                                modifier = Modifier.weight(1f),
                                engine = engine,
                                markOf = markOf,
                                onClick = onCardTap,
                                onLongClick = onCardHold,
                                statusOf = statusOf,
                                hiddenName = hiddenName
                            )
                            ZoneRow(
                                zones = bottom.spellTrapZones,
                                kind = SlotKind.SPELL_TRAP,
                                fx = fx,
                                isRevealed = { state.mayKnow(it, viewerIndex) },
                                modifier = Modifier.weight(1f),
                                markOf = markOf,
                                onClick = onCardTap,
                                onLongClick = onCardHold,
                                statusOf = statusOf,
                                hiddenName = hiddenName
                            )
                            PlayerPanel(
                                player = bottom,
                                isTurnPlayer = state.turnPlayerIndex == bottom.index,
                                thinking = false,
                                fx = fx,
                                onOpenZone = openZone,
                                // 通常召喚がまだ残っているか。自分の番のときだけ出す。
                                summonsLeft = if (state.turnPlayerIndex == bottom.index && !state.finished) {
                                    (bottom.normalSummonLimit - bottom.normalSummonsUsed).coerceAtLeast(0)
                                } else null,
                                // 墓地に、いま発動できるカードがある。
                                graveUsable = usable.any { card -> bottom.graveyard.any { it === card } },
                                statusCount = bottomStatus,
                                onOpenStatus = { statusFor = bottom; selected = null }
                            )
                            OwnHand(
                                player = bottom,
                                fx = fx,
                                engine = engine,
                                markOf = markOf,
                                onClick = onCardTap,
                                onLongClick = onCardHold,
                                modifier = Modifier.height(handHeight),
                                selected = selected
                            )
                        }

                        DuelFxLayer(
                            fx = fx,
                            state = state,
                            bottomIndex = bottomIndex,
                            // 演出でも、画面を見ている人が知ってよいカードだけを表で描く。
                            viewer = viewerIndex,
                            hotseat = !config.versusAi
                        )

                        // ---- 盤面の下側に重ねる欄（1度に1つ） --------------------------
                        CompositionLocalProvider(LocalDensity provides fullDensity) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(start = 6.dp, end = 6.dp, bottom = handHeight + 6.dp)
                            ) {
                                val picked = selected
                                val by = attacker
                                val about = statusFor
                                PanelEntrance(panelStanding) {
                                    when {
                                        state.finished -> Unit
                                        prompt != null -> PromptPanel(
                                            prompt = prompt,
                                            controller = controller,
                                            master = master,
                                            picks = picks,
                                            collapsed = promptCollapsed,
                                            onToggleCollapsed = { promptCollapsed = !promptCollapsed },
                                            // いちばん高いときは、相手の欄をすっかり覆う高さ（盤面の上端から 2dp）。欄の縁をわずかに残すと、
                                            // 角の丸い線が二重に見える。
                                            maxHeight = aboveHand + 4.dp,
                                            notices = noticesInPrompt,
                                            stretches = stretches,
                                            // 欄が呼ぶのは、答える人が見てよいカードだけ。
                                            onPreview = { detail = it }
                                        )

                                        by != null -> AttackPanel(
                                            attacker = by,
                                            controller = controller,
                                            bottomIndex = bottomIndex,
                                            canOperate = interactive,
                                            maxHeight = aboveHand * (if (aboveHand < 520.dp) 0.7f else 0.55f),
                                            onAttack = { target -> declare(by, target) },
                                            onCancel = { attacker = null },
                                            onOtherActions = {
                                                attacker = null
                                                selected = by
                                            }
                                        )

                                        about != null -> PlayerStatusPanel(
                                            player = about,
                                            controller = controller,
                                            bottomIndex = bottomIndex,
                                            maxHeight = aboveHand * 0.62f,
                                            onClose = { statusFor = null }
                                        )

                                        picked != null -> CardPanel(
                                            card = picked,
                                            controller = controller,
                                            master = master,
                                            bottomIndex = bottomIndex,
                                            canOperate = interactive,
                                            // 相手の場が見えたままになる高さまで。入りきらない分は欄の中で送る。
                                            // 低い画面で文字を大きくしていると、カードの絵と攻守だけで欄が埋まり、できない理由・
                                            // 攻守の内訳・効果の文を読む所が3行ほどしか残らない。そのときは、相手の欄と手札の行
                                            // （字幕の出る所）だけを残して上まで使う。欄は中身の分しか伸びないので、短いカードでは
                                            // 低いまま。
                                            maxHeight = when {
                                                aboveHand >= 520.dp -> aboveHand * 0.55f
                                                fullDensity.fontScale > 1.15f -> aboveHand - 94.dp
                                                else -> aboveHand * 0.66f
                                            },
                                            onClose = { selected = null },
                                            onShowFull = { detail = picked },
                                            onStartAttack = {
                                                selected = null
                                                attacker = picked
                                            },
                                            compact = aboveHand < 520.dp
                                        )
                                    }
                                }
                                // 決着のあと、結果をどけて盤面を見ている間の戻り口。
                                if (state.finished && idle && peekBoard) {
                                    ResultPeekBar(onBack = { peekBoard = false })
                                }
                            }
                        }
                        // 欄が立っている間のお知らせ。盤面の中に置くと、上まで伸びた欄の下敷きになって読めない。
                        if (panelStanding) {
                            toasts(
                                Modifier
                                    .align(Alignment.TopCenter)
                                    // 欄との重なりを少しでも減らすため、相手の欄とのすき間を半分使う。
                                    .padding(top = foeHandTop - 2.dp, start = 8.dp, end = 8.dp),
                                true
                            )
                        }
                    }
                }
            }

            if (state.finished && idle && !peekBoard) {
                DuelResult(
                    state = state,
                    bottomIndex = bottomIndex,
                    versusAi = config.versusAi,
                    onRematch = onRematch,
                    onExit = onExit,
                    onPeek = { peekBoard = true },
                    onShowLog = { showLog = true },
                    entrance = resultEntrance
                )
            }
        }
    }

    // ---- 別の窓で出すもの（カードを大きく見る・墓地などの中身・ログ・確認） ----
    // 端末を渡している間は、どれも出さない。
    if (!coverUp) {
        detail?.let { card ->
            val monster = card.card.kind == CardKind.MONSTER
            CardPreviewDialog(
                card = card.card,
                master = master,
                statLine = listOfNotNull(
                    if (monster) {
                        "★${card.card.level} " +
                            "${master.attributeName(card.card.attributeId)}/" +
                            "${master.raceName(card.card.raceId)} " +
                            "ATK ${engine.atkOf(card)} / DEF ${engine.defOf(card)}"
                    } else EffectTextRenderer.summary(card.card, master),
                    // 乗っているカウンターは種類ごとに見せる。
                    card.counters.filter { it.value > 0 }.takeIf { it.isNotEmpty() }?.entries
                        ?.joinToString("、") { (id, n) ->
                            "${master.counterName(id.takeIf { it != "counter" })}×$n"
                        }
                ).joinToString("\n").ifEmpty { null },
                // 札の攻守も、いまの値（効果での増減を入れた値）で見せる。
                atk = if (monster) engine.atkOf(card) else null,
                def = if (monster) engine.defOf(card) else null,
                onDismiss = { detail = null }
            )
        }

        zoneViewer?.let { (playerIndex, zone) ->
            ZoneSheet(
                player = state.players[playerIndex],
                zone = zone,
                master = master,
                usable = usable,
                onSelect = { card ->
                    // カードの欄を開く。【場所】に墓地を指定した効果は、そこから発動できる。
                    if (prompt == null) {
                        selected = card
                        statusFor = null
                        attacker = null
                    } else {
                        detail = card
                    }
                },
                onDismiss = { zoneViewer = null }
            )
        }

        if (showLog) {
            DuelLogSheet(
                state = state,
                // 名前を見せてよいカードは、画面を見ている人で決める。受け渡しを使わない2人対戦は、2人とも見ている。
                viewer = when {
                    config.versusAi -> controller.humanIndex
                    controller.handoverActive -> controller.holder
                    else -> null
                },
                bottomIndex = bottomIndex,
                onOpenCard = { logCard = it },
                onDismiss = { showLog = false }
            )
        }
        // ログから開いたカードは、その行が書かれたときに名前が出ていたもの。カードに書かれた中身だけを見せる。
        logCard?.let { card ->
            CardPreviewDialog(card = card.card, master = master, onDismiss = { logCard = null })
        }

        endTurnWarning?.let { warning ->
            ConfirmDialog(
                title = "ターンを終了しますか？",
                message = warning,
                confirmLabel = "終了する",
                danger = false,
                onConfirm = {
                    endTurnWarning = null
                    controller.act { endTurnImmediately() }
                },
                onDismiss = { endTurnWarning = null }
            )
        }

        concedeAsk?.let { playerIndex ->
            val name = state.players[playerIndex].name
            ConfirmDialog(
                title = "降参しますか？",
                message = "このデュエルは${name}の負けになります。",
                confirmLabel = "降参する",
                onConfirm = {
                    concedeAsk = null
                    controller.concede(playerIndex)
                },
                onDismiss = { concedeAsk = null }
            )
        }
    }

    if (showMenu) {
        // 降参するのは、端末を持っている人。受け渡しの途中（だれが持っているか決まっていない間）は降参を出さない。
        val conceder: Int? = when {
            state.finished || coverUp -> null
            config.versusAi -> controller.humanIndex
            else -> bottomIndex
        }
        DuelMenuDialog(
            onDismiss = { showMenu = false },
            onExit = {
                showMenu = false
                onExit()
            },
            onConcede = conceder?.let { index -> { concedeAsk = index } },
            onOpenHelp = onOpenHelp,
            strictHandover = settings.hotseatStrictWindows,
            // 受け渡しの厳しさは、受け渡しを使っている2人対戦でだけ意味がある。
            onStrictHandover = if (controller.handoverActive && onChangeSettings != null) {
                { on -> onChangeSettings { it.copy(hotseatStrictWindows = on) } }
            } else null
        )
    }
}

/**
 * 演出が追いついているフェイズ。エンジンはフェイズを先に進めるので、そのまま出すと、相手の最後の攻撃がまだ砕けて
 * いるうちに、帯が「メイン2」に変わっていた。フェイズが変わったら、そのとき残っていた演出が済むか、変わったあとの
 * 演出が始まるまで、前のフェイズのままにする。ターンが替わるときは待たない（ターンの帯が盤面を覆って知らせる）。
 */
@Composable
private fun rememberReachedPhase(state: GameState, fx: DuelFx): Phase {
    var shown by remember(state) { mutableStateOf(state.phase) }
    LaunchedEffect(state, fx) {
        var turn = state.turn
        snapshotFlow { state.phase to state.turn }.collect { (phase, nowTurn) ->
            if (phase != shown && nowTurn == turn) {
                val last = state.signals.lastOrNull()?.id ?: fx.playing.lastOrNull()?.signal?.id
                if (last != null) snapshotFlow { fx.idle || fx.playing.any { it.signal.id > last } }.first { it }
            }
            turn = nowTurn
            shown = phase
        }
    }
    return shown
}

/** 見てはいけないカードを押したときのお知らせ。 */
private fun hiddenNotice(card: CardInstance, zone: ZoneType?): String = when (zone) {
    ZoneType.HAND -> "相手の手札は確認できません"
    ZoneType.DECK -> "デッキのカードは確認できません"
    else -> if (card.faceDown) "裏側のカードは確認できません" else "このカードは確認できません"
}

/** 字幕を出さない出来事。帯や浮かぶ数字、手札の動きで十分に分かるもの。 */
private val quietKinds = setOf(
    BoardSignalKind.TURN_START,
    BoardSignalKind.ACTIVATED,
    BoardSignalKind.DRAW,
    BoardSignalKind.TARGETED,
    BoardSignalKind.DAMAGE,
    BoardSignalKind.RECOVER,
    // 当たった瞬間は、攻撃の字幕がもう出ている。
    BoardSignalKind.STRIKE
    // セットと「手札に加える」は字幕を出す。エンジンの文は、セットなら置いた人の名前だけ、手札に加えたカードは
    // 相手も見ていたものだけ名前を書く（そうでなければ「カード（デッキから）」）ので、隠すものは出ない。
)

// ===========================================================================
// 画面の上の帯・字幕・お知らせ
// ===========================================================================

@Composable
private fun DuelHeader(
    turn: Int,
    turnOwner: String,
    mine: Boolean,
    soundOn: Boolean,
    onToggleSound: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    onShowLog: () -> Unit,
    onBack: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Surface1)
            // 下の細い線は、ほかの画面の上のバー（ScreenScaffold）と同じ。
            .drawBehind {
                val line = Dimens.hairline.toPx()
                drawRect(OutlineVariant, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
            }
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 押すとメニュー（降参・終了）が開く。いきなりは抜けない。
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "メニュー（デュエルを終了・降参）")
        }
        // ターンの数と誰の番かを2段に重ねる。右のボタン3つを置いても、狭い画面で名前が切れない。
        Column(
            Modifier
                .weight(1f)
                .padding(end = 4.dp)
        ) {
            Text(
                "ターン $turn",
                style = DuelType.BoardLabel,
                color = OnSurfaceVariant,
                maxLines = 1
            )
            Text(
                "${turnOwner}のターン",
                style = DuelType.BoardTitle,
                color = if (mine) TurnMine else TurnOpponent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onToggleSound) {
            // 音楽は無いので、音符ではなくスピーカーの絵にする。
            Icon(
                if (soundOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                contentDescription = if (soundOn) "効果音を消す" else "効果音を出す",
                tint = if (soundOn) Accent else OnSurfaceMuted
            )
        }
        if (onOpenSettings != null) {
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "設定")
            }
        }
        IconButton(onClick = onShowLog) {
            Icon(Icons.Rounded.History, contentDescription = "デュエルログ")
        }
    }
}

/**
 * 直前の出来事の短い字幕。少しすると消える。[hidden] の間は見せない（消えるまでの時間は止めない）。
 *
 * 1行に入れば「破壊　「カードの名前」」のまま。入らなければ、「…」で切らずに2行に組む：何が起きたかを上に小さく、
 * どのカードかを下に。その下の行にも入らない長い名前は、全体を小さい字で2行に折る。「手札に加える　カード（墓地から）」
 * の、どこから来たかや、長い名前の終わりが、幅 360dp の画面でいつも消えていた。
 */
@Composable
private fun SignalCaption(signal: BoardSignal?, hidden: Boolean, onDone: () -> Unit) {
    if (signal == null) return
    val alpha = remember(signal.id) { Animatable(0f) }
    LaunchedEffect(signal.id) {
        alpha.animateTo(1f, tween(160))
        delay(1100)
        alpha.animateTo(0f, tween(300))
        onDone()
    }
    val color = signalColor(signal.kind)
    val shape = MaterialTheme.shapes.small
    val label = signal.kind.label
    val line = "$label　${signal.text}"
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    BoxWithConstraints {
        val room = constraints.maxWidth - with(density) { (CaptionPadding * 2).roundToPx() }
        val layout = remember(line, room, density) {
            fun fits(text: String) =
                measurer.measure(text, DuelType.Caption, maxLines = 1, softWrap = false, density = density).size.width <= room
            when {
                signal.text.isEmpty() || fits(line) -> CaptionLayout.ONE_LINE
                fits(signal.text) -> CaptionLayout.LABEL_ABOVE
                else -> CaptionLayout.SMALL
            }
        }
        val text = textVariantOf(color)
        val frame = Modifier
            // 2行のときは、文字を大きくしている端末で行（38dp）よりわずかに高くなる。切らずに、上下のすき間へはみ出させる。
            .wrapContentHeight(unbounded = true)
            // 濃さは、この枠そのものに付ける。外側（行の高さ）に付けると、薄れている間だけ行の高さで切られて、
            // はみ出した上下の縁が消え、濃くなりきった1コマで急に現れる。
            .graphicsLayer { this.alpha = if (hidden) 0f else alpha.value }
            .background(Ink.copy(alpha = 0.86f), shape)
            .border(Dimens.hairline, color.copy(alpha = 0.6f), shape)
            .padding(horizontal = CaptionPadding, vertical = if (layout == CaptionLayout.ONE_LINE) 4.dp else 2.dp)
        when (layout) {
            CaptionLayout.ONE_LINE -> Text(line, style = DuelType.Caption, color = text, maxLines = 1, modifier = frame)
            // 続けて読み上げる・探すときの文は、1行のときと同じにする。
            CaptionLayout.LABEL_ABOVE -> Column(frame.clearAndSetSemantics { this.text = AnnotatedString(line) }) {
                Text(label, style = DuelType.BoardLabel, color = text, maxLines = 1)
                Text(signal.text, style = DuelType.Caption, color = text, maxLines = 1)
            }

            CaptionLayout.SMALL -> EvenText(
                line, frame, style = DuelType.BoardLabel.copy(fontWeight = FontWeight.Bold), color = text, maxLines = 2
            )
        }
    }
}

/** 字幕の組み方。[SignalCaption] が、置き場の幅を見て選ぶ。 */
private enum class CaptionLayout { ONE_LINE, LABEL_ABOVE, SMALL }

/** 字幕の左右の余白。 */
private val CaptionPadding = 12.dp

/**
 * お知らせ。エンジンからのもの（[toast]。順に出して、少しすると消える。押しても消せる）と、画面からの短いもの（[notice]）。
 * 2人で1台を使うときは、宛先のあるお知らせは、その人が端末を持っている間だけ出す（[DuelController.shownToasts]）。
 *
 * 相手の手札の行の右側、直前の出来事の字幕と同じ場所に出す。行の真ん中に出していたときは、相手の手札とその枚数が
 * 隠れた。長い文は下へ伸びて、相手の魔法・罠の列の上に重なる。そこでも高くなりすぎる文（見せたカードの名前が
 * いくつも並ぶとき）は、手札の行の下に、盤面の幅いっぱいで出す。
 *
 * 盤面の下側に欄が立っている間（[overPanel]）は、欄より手前の、手札の行の高さに、盤面の幅いっぱいで出す。行の右側では
 * 文が3行に折れ、低い画面では、すぐ下まで伸びた欄の下敷きになって1行しか読めない。
 *
 * [noticeFade]・[toastFade] は、それぞれの濃さ（[rememberToastFade]）。
 */
@Composable
private fun ToastStack(
    notice: String?,
    noticeFade: ToastFade,
    toast: String?,
    toastFade: ToastFade,
    overPanel: Boolean,
    onNoticeDone: () -> Unit,
    onToastDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (notice == null && toast == null) return
    BoxWithConstraints(modifier.wrapContentHeight(Alignment.Top, unbounded = true)) {
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val density = LocalDensity.current
        val room = with(density) { constraints.maxWidth - (CaptionPadding * 2).roundToPx() }
        val tall = !overPanel && remember(notice, toast, room, density) {
            listOfNotNull(notice, toast).any {
                measurer.measure(it, DuelType.Caption, constraints = Constraints(maxWidth = room), density = density)
                    .lineCount > TOAST_LINES
            }
        }
        // 盤面の幅。この場所と手札の場所は、行を HAND_SHARE 対 CAPTION_SHARE に分けたもの。
        val board = maxWidth * ((HAND_SHARE + CAPTION_SHARE) / CAPTION_SHARE) + 8.dp
        Column(
            if (tall) Modifier
                .wrapContentWidth(Alignment.End, unbounded = true)
                .width(board)
                .padding(top = 42.dp)
            else Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(Space.xs)
        ) {
            if (notice != null) ToastText(notice, noticeFade, overPanel, onNoticeDone)
            if (toast != null) ToastText(toast, toastFade, overPanel, onToastDone)
        }
    }
}

/** お知らせを、手札の行の右側に置く行数の上限。これより長ければ、行の下に幅いっぱいで出す。 */
private const val TOAST_LINES = 3

/**
 * お知らせ1つ。押すと消える。
 * 欄に重ねるとき（[overPanel]）は、欄の見出しと ✕ に掛からないよう、上下の余白を詰める。1行に入らない文は盤面の幅
 * いっぱいに広げる（文の幅のままだと、下の「手札 4」が途中から隠れて、切れて見える）。
 */
@Composable
private fun ToastText(text: String, fade: ToastFade, overPanel: Boolean, onDone: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    BoxWithConstraints {
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val density = LocalDensity.current
        val room = with(density) { constraints.maxWidth - (CaptionPadding * 2).roundToPx() }
        val spread = overPanel && remember(text, room, density) {
            measurer.measure(text, DuelType.Caption, maxLines = 1, softWrap = false, density = density).size.width > room
        }
        EvenText(
            text,
            style = DuelType.Caption,
            color = OnSurface,
            textAlign = if (spread) TextAlign.Center else null,
            modifier = (if (spread) Modifier.fillMaxWidth() else Modifier)
                .graphicsLayer { alpha = fade.value }
                .clip(shape)
                .background(Surface2.copy(alpha = 0.96f))
                .border(Dimens.hairline, Accent.copy(alpha = 0.6f), shape)
                .clickable(onClickLabel = "閉じる", onClick = onDone)
                .padding(horizontal = CaptionPadding, vertical = if (overPanel) Space.xs else Space.sm)
        )
    }
}

/** お知らせの濃さ。 */
private typealias ToastFade = Animatable<Float, AnimationVector1D>

/**
 * お知らせの時計。[id] のお知らせを [ms] ミリ秒のあいだ出して、薄れて消えたら [onDone]。同じ [id] の間は出し直さない。
 * [id] が null なら何も出ていない。返すのは、いまの濃さ（描くときにだけ読む）。
 */
@Composable
private fun rememberToastFade(id: Any?, ms: Long, onShown: () -> Unit = {}, onDone: () -> Unit): ToastFade {
    val alpha = remember(id) { Animatable(0f) }
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        onShown()
        alpha.animateTo(1f, tween(Motion.Fast))
        delay(ms - Motion.Fast - Motion.Base)
        alpha.animateTo(0f, tween(Motion.Base))
        onDone()
    }
    return alpha
}

/** 盤面の上下の余白、行と行の間、相手の手札の行の高さ。 */
private val BoardEdge = 4.dp
private val BoardGap = 4.dp
private val FoeHandHeight = 38.dp
