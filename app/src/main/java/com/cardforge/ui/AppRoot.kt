package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.cardforge.data.LibraryRepository
import com.cardforge.ui.theme.Accent
import com.cardforge.ui.theme.Ink

/** アプリ内の画面。ナビゲーションは単純なスタックで管理する。 */
sealed interface Screen {
    data object Home : Screen
    data object CardList : Screen
    data class CardEdit(val cardId: String?) : Screen
    data object MasterData : Screen

    /** 保存した効果の一覧（書き出し・取り込みの場所）。 */
    data object SavedEffects : Screen
    data object DeckList : Screen
    data class DeckEdit(val deckId: String?) : Screen
    data object DuelSetup : Screen
    data class Duel(val config: DuelConfig) : Screen

    /** 遊び方。[topic] の章を開いた状態で始まる。 */
    data class Help(val topic: HelpTopic = HelpTopic.RULES) : Screen

    /** 「CPUを鍛える」。 */
    data object CpuTraining : Screen
}

data class DuelConfig(
    val deckAId: String,
    val deckBId: String,
    val playerAName: String,
    val playerBName: String,
    val versusAi: Boolean,
    /** 先攻のプレイヤー。null なら毎回ランダムに決める。 */
    val firstPlayer: Int? = 0
)

// ===========================================================================
// 画面の重なり（スタック）
// ===========================================================================

/**
 * 画面の重なりの1段。
 *
 * [key] はその段だけの名前。同じ画面を開き直しても別の名前になるので、
 * 切り替えの動きと、段ごとの状態の置き場を取り違えない。
 * [depth] は下から何段目か。進んだのか戻ったのかを、動きの向きに使う。
 */
@Immutable
data class NavEntry(val key: String, val depth: Int, val screen: Screen)

/**
 * 画面の重なり。いちばん上の段が、いま見えている画面。
 *
 * 画面から呼ぶ [push] と [pop] には、呼んだ段を [from] で渡す。
 * その段がもういちばん上でなければ何もしない。切り替えの動きの間は前の画面もまだ
 * 残っているので、そこから二度押しされた「戻る」や「開く」で、段が余分に動くのを防ぐ。
 */
@Stable
class NavStack internal constructor(
    initial: List<NavEntry>,
    private var nextId: Int,
    droppedKeys: List<String> = emptyList()
) {

    constructor() : this(listOf(NavEntry("n0", 0, Screen.Home)), 1)

    private val entries = mutableStateListOf<NavEntry>().apply { addAll(initial) }

    /**
     * 外した段の名前（復元のときに外したものと、[pop] で外したもの）。状態の置き場に残った分を
     * 捨てるために、一度だけ渡す（[NavStackHost]）。
     *
     * 外した段の状態は、その画面が消える動きを終えたときにも捨てているが、それだけでは
     * 同じコマで2段外したとき（端末の「戻る」2回など）、間の段は二度と画面に出ないので捨てられず、
     * 保存される状態に残り続けた。
     */
    private val dropped = droppedKeys.toMutableList()

    internal fun takeDroppedKeys(): List<String> = dropped.toList().also { dropped.clear() }

    /**
     * これまでに段を積んだり外したりした回数。切り替えの動きで、来る画面を去る画面より手前に描くのに使う
     * （[NavStackHost]）。来る画面ほど大きな値になる。
     */
    internal var moves: Int = 0
        private set

    /** いま見えている画面の段。 */
    val top: NavEntry get() = entries.last()

    val size: Int get() = entries.size

    /** 戻れる段があるか（ホームより上にいるか）。 */
    val canPop: Boolean get() = entries.size > 1

    /** 下から順の、いまの段の並び。 */
    val snapshot: List<NavEntry> get() = entries.toList()

    fun contains(key: String): Boolean = entries.any { it.key == key }

    fun isTop(entry: NavEntry): Boolean = top.key == entry.key

    /** [screen] を上に積む。積んだら true。 */
    fun push(screen: Screen, from: NavEntry? = null): Boolean {
        if (from != null && !isTop(from)) return false
        entries.add(NavEntry("n${nextId++}", entries.size, screen))
        moves++
        return true
    }

    /** いちばん上の段を外して、1つ前の画面に戻る。戻ったら true。 */
    fun pop(from: NavEntry? = null): Boolean {
        if (entries.size <= 1) return false
        if (from != null && !isTop(from)) return false
        dropped += entries.removeAt(entries.lastIndex).key
        moves++
        return true
    }

    /**
     * 保存用の形にする。文字だけの並び: 次に使う番号、そのあと段ごとに「名前」「画面」。
     * 文字だけにしておけば、Android が画面を作り直すときにも、アプリを裏で止められたときにも持ち越せる。
     */
    internal fun save(): List<String> =
        listOf(nextId.toString()) + entries.flatMap { listOf(it.key, encodeScreen(it.screen)) }

    companion object {
        /**
         * [save] の並びから作り直す。
         *
         * デュエルの中身（盤面）は保存していないので、デュエルの段は「デュエル準備」に替える。
         * すぐ下がデュエル準備なら、その段に戻すだけにする（準備の画面が2枚重ならないように）。
         * 読めない段は捨てる。何も残らなければホームから始める。
         */
        internal fun restore(saved: List<String>): NavStack {
            val restored = mutableListOf<NavEntry>()
            val dropped = mutableListOf<String>()
            var nextId = saved.firstOrNull()?.toIntOrNull() ?: 0
            fun freshKey() = "n${nextId++}"

            saved.drop(1).chunked(2).forEach { pair ->
                val key = pair[0]
                val code = pair.getOrNull(1)
                // 名前の番号は、これから付ける番号と重ならないようにする。
                key.removePrefix("n").toIntOrNull()?.let { nextId = maxOf(nextId, it + 1) }
                when (val screen = code?.let(::decodeScreen)) {
                    null -> dropped += key
                    is Screen.Duel -> {
                        dropped += key
                        if (restored.lastOrNull()?.screen != Screen.DuelSetup) {
                            restored += NavEntry(freshKey(), restored.size, Screen.DuelSetup)
                        }
                    }
                    else -> restored += NavEntry(key, restored.size, screen)
                }
            }
            if (restored.firstOrNull()?.screen != Screen.Home) {
                dropped += restored.map { it.key }
                restored.clear()
                restored += NavEntry(freshKey(), 0, Screen.Home)
            }
            return NavStack(restored, nextId, dropped)
        }

        /** rememberSaveable に入れるための変換。 */
        val Saver: Saver<NavStack, Any> = listSaver(save = { it.save() }, restore = { restore(it) })
    }
}

/**
 * 画面の重なりを作る。Android に画面を作り直されても
 * （アプリを裏で止められたあとに戻ってきたときなど）、同じ重なりに戻る。
 */
@Composable
fun rememberNavStack(): NavStack = rememberSaveable(saver = NavStack.Saver) { NavStack() }

// 保存用の画面の名前。カードやデッキの ID はそのまま後ろに付ける。
private const val CODE_CARD = "card:"
private const val CODE_DECK = "deck:"
private const val CODE_HELP = "help:"

internal fun encodeScreen(screen: Screen): String = when (screen) {
    Screen.Home -> "home"
    Screen.CardList -> "cards"
    is Screen.CardEdit -> screen.cardId?.let { CODE_CARD + it } ?: "card-new"
    Screen.MasterData -> "master"
    Screen.SavedEffects -> "effects"
    Screen.DeckList -> "decks"
    is Screen.DeckEdit -> screen.deckId?.let { CODE_DECK + it } ?: "deck-new"
    Screen.DuelSetup -> "setup"
    // デュエルの設定や盤面は持ち越さない。復元のときに「デュエル準備」に替える。
    is Screen.Duel -> "duel"
    is Screen.Help -> CODE_HELP + screen.topic.name
    Screen.CpuTraining -> "train"
}

/** [encodeScreen] の逆。知らない名前は null。デュエルは中身の無い印として返す（[NavStack.restore] が替える）。 */
internal fun decodeScreen(code: String): Screen? = when {
    code == "home" -> Screen.Home
    code == "cards" -> Screen.CardList
    code == "card-new" -> Screen.CardEdit(null)
    code.startsWith(CODE_CARD) -> Screen.CardEdit(code.removePrefix(CODE_CARD))
    code == "master" -> Screen.MasterData
    code == "effects" -> Screen.SavedEffects
    code == "decks" -> Screen.DeckList
    code == "deck-new" -> Screen.DeckEdit(null)
    code.startsWith(CODE_DECK) -> Screen.DeckEdit(code.removePrefix(CODE_DECK))
    code == "setup" -> Screen.DuelSetup
    code == "duel" -> RestoredDuel
    code == "train" -> Screen.CpuTraining
    // 章の名前が読めなくても、遊び方そのものは開く。
    code.startsWith(CODE_HELP) -> Screen.Help(helpTopicOf(code.removePrefix(CODE_HELP)) ?: HelpTopic.RULES)
    else -> null
}

private fun helpTopicOf(name: String): HelpTopic? = HelpTopic.entries.firstOrNull { it.name == name }

/**
 * 途中のものを持っている画面か。
 *
 * デュエルの盤面、編集中のカードやデッキ、デュエル準備で選んだ内容は、その画面が出ている間だけ持っている。
 * 上に別の画面を開くと、下の画面は一度片付けられ、rememberSaveable に入れていないものは消える。
 * こういう画面から遊び方を開くときは、画面を替えずに上へ重ねる（[AppNav.openHelp]）。
 *
 * 「CPUを鍛える」も同じ扱い：鍛えるのはその画面が出ている間だけで、画面を点けたままにするのもその画面なので、
 * 遊び方を読む間も片付けない。
 */
internal fun holdsWorkInProgress(screen: Screen): Boolean =
    screen is Screen.Duel || screen is Screen.CardEdit || screen is Screen.DeckEdit || screen == Screen.DuelSetup ||
        screen == Screen.CpuTraining

/** 復元のときだけ使う、中身の無いデュエルの印。画面には出さない。 */
private val RestoredDuel = Screen.Duel(DuelConfig("", "", "", "", versusAi = true))

// ===========================================================================
// 切り替えの動き
// ===========================================================================

// 着くものは最初に速く、去るものは最後に速く。
// デザイン仕様の Motion.Enter / Motion.Exit と同じ値。
private val NavEnter = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val NavExit = CubicBezierEasing(0.3f, 0f, 1f, 1f)

/**
 * 画面の切り替えの動き。
 *
 * - 進む: 新しい画面が右から幅の 1/6 だけ滑り込む。前の画面は少し縮みながら消える。
 * - 戻る: その逆。上にあった画面が右へ抜け、下の画面が戻ってくる。
 * - デュエルの出入り: 横には動かさず、いったん暗くしてから現れる。
 *   抜けるときの盤面は動かさずにすぐ片付ける（[AppRoot] を参照）。
 *
 * 動きの間も、新しい画面はすぐ操作できる。そのために、来る画面をいつも去る画面より手前に描く
 * （[incomingZIndex]）。戻るときに去る画面を手前にすると、去る画面（全面で操作を受け付けない）が
 * 消えきるまでの間、もう見えている戻った先の画面を押しても何も起きなかった。
 */
private fun AnimatedContentTransitionScope<NavEntry>.navTransition(incomingZIndex: Float): ContentTransform {
    val pop = targetState.depth < initialState.depth
    val transform = when {
        initialState.screen is Screen.Duel ->
            fadeIn(tween(300, delayMillis = 120)) togetherWith ExitTransition.None

        targetState.screen is Screen.Duel ->
            fadeIn(tween(300, delayMillis = 120)) togetherWith fadeOut(tween(120))

        !pop ->
            (slideInHorizontally(tween(280, easing = NavEnter)) { it / 6 } + fadeIn(tween(200))) togetherWith
                (fadeOut(tween(120)) + scaleOut(tween(280), targetScale = 0.98f))

        else ->
            (fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.98f)) togetherWith
                (slideOutHorizontally(tween(220, easing = NavExit)) { it / 6 } + fadeOut(tween(160)))
    }
    // 来る画面を手前に。戻るときは、去る画面が下で右へ抜けながら薄れ、戻った先の画面が上で現れる。
    transform.targetContentZIndex = incomingZIndex
    return transform
}

/** 切り替えで来る画面を描く高さ。積むときも外すときも、それまでのどの画面よりも手前になる。 */
internal fun NavStack.incomingZIndex(): Float = moves.toFloat()

/**
 * [stack] のいちばん上の画面を、切り替えの動きを付けて表示する。
 *
 * [content] には表示する段が渡る。動きの間は、去る段と来る段の両方が呼ばれる。
 *
 * 段ごとに状態の置き場を持つ。画面の中で rememberSaveable に入れたもの（絞り込み、検索の文字、
 * 一覧のスクロール位置など）は、上に別の画面を開いて戻ってきても元のまま残る。
 * ただの remember に入れたものは、上に画面が重なった時点で消える。
 */
@Composable
fun NavStackHost(
    stack: NavStack,
    modifier: Modifier = Modifier,
    content: @Composable (NavEntry) -> Unit
) {
    val holder = rememberSaveableStateHolder()
    // 外した段（復元で外したデュエルなど、「戻る」で外した段）の分が置き場に残っていれば捨てる。
    // まだ消える動きの途中で画面にある段は、置き場が「保存しない」印を付け、画面から外れたときに捨てる。
    LaunchedEffect(stack, stack.top.key) {
        stack.takeDroppedKeys().forEach(holder::removeState)
    }
    AnimatedContent(
        targetState = stack.top,
        // 下地は一番暗い色。デュエルの出入りは、この色を一度見せてから現れる。
        modifier = modifier
            .fillMaxSize()
            .background(Ink),
        // 画面はどれも全面なので、大きさの変化の動きは要らない。
        transitionSpec = { navTransition(stack.incomingZIndex()) using null },
        contentKey = { it.key },
        label = "画面の切り替え"
    ) { entry ->
        // 戻って外された段の状態は、消える動きが終わって画面から外れたときに捨てる。
        // 動きの途中で捨てると、去っていく画面がまだ使っている置き場を先に空にしてしまう。
        // 上に画面が重なっただけの段（まだ重なりの中にある）は、捨てずに取っておく。
        DisposableEffect(entry.key) {
            onDispose {
                if (!stack.contains(entry.key)) holder.removeState(entry.key)
            }
        }
        holder.SaveableStateProvider(entry.key) {
            val leaving = !stack.isTop(entry)
            Box(
                Modifier
                    .fillMaxSize()
                    // 去っていく画面は、読み上げにも操作にも出さない。
                    .then(if (leaving) Modifier.clearAndSetSemantics { } else Modifier)
            ) {
                content(entry)
                // 消えていく途中のボタンが押せると、もう無い画面の操作が通ってしまう。
                if (leaving) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInput(Unit) { }
                    )
                }
            }
        }
    }
}

// ===========================================================================
// アプリの土台
// ===========================================================================

/**
 * どの画面からでも使える、アプリ共通の行き先。
 *
 * 画面の引数を増やさずに、設定や遊び方を開けるようにするためのもの:
 * `val nav = LocalAppNav.current` として `nav.openSettings()`、`nav.openHelp(HelpTopic.EFFECT_TEXT)`。
 * ダイアログやシートの中から呼ぶときは、先に自分を閉じること（閉じないと、その下に開いてしまう）。
 */
@Stable
interface AppNav {
    /** 設定のシート（音・振動・演出の速さなど）を開く。下に「遊び方・ルールを見る」の行が付く。 */
    fun openSettings()

    /**
     * 遊び方を、[topic] の章から開く。
     *
     * デュエルの途中や、カード・デッキの編集中、デュエル準備の画面からは、その画面を残したまま
     * 上に重ねて開く（閉じれば、盤面も書きかけの内容も元のまま）。
     * それ以外の画面からは、ふつうの画面として開く。もう遊び方を開いていれば何もしない。
     *
     * [block] を渡すと、その項目（上の「項目の並び」の札の名前）まで送った所から始める。上に重ねて開くときだけ効く。
     */
    fun openHelp(topic: HelpTopic = HelpTopic.RULES, block: String? = null)
}

/** [AppRoot] の外（プレビューや、画面だけを置いた確認用の場面）では、呼んでも何も起きない。 */
val LocalAppNav = staticCompositionLocalOf<AppNav> { NoAppNav }

/**
 * この画面が、上に重ねたもの（[AppNav.openHelp] で重ねた遊び方）に覆われていて、プレイヤーから見えていないか。
 *
 * 覆われている画面は、ダイアログ（別の窓なので、遊び方の上に出てしまう）を出さず、プレイヤーの代わりに
 * 答えもしないで、覆いが外れるのを待つこと。デュエルの問い合わせは [DuelFx.settled] がこれを見て止めている。
 * [AppRoot] の外では、いつも false。
 */
val LocalScreenCovered = compositionLocalOf { false }

private object NoAppNav : AppNav {
    override fun openSettings() = Unit
    override fun openHelp(topic: HelpTopic, block: String?) = Unit
}

/**
 * アプリの画面全体。
 *
 * [onQuit] は、保存データを読めなかったときの知らせに「アプリを閉じる」を出すためのもの。
 * 渡さなければ、その選択肢は出ない。
 */
@Composable
fun AppRoot(repository: LibraryRepository, onQuit: (() -> Unit)? = null) {
    AppShell(repository, onQuit) { entry, stack ->
        AppScreen(entry, stack, repository)
    }
}

/**
 * 画面の中身を除いた土台。重なりの管理、端末の「戻る」、どの画面からも引けるもの
 * （マスターデータ、[LocalAppNav]）、設定のシート、画面の上に重ねる遊び方、
 * 保存データを読めなかったときの知らせを受け持つ。
 *
 * 音と振動の窓口（[LocalFeedback]）は、端末の音の仕組みを持っている MainActivity が外側で入れる。
 * 設定は [LibraryRepository.settings] をそのまま読む。
 */
@Composable
internal fun AppShell(
    repository: LibraryRepository,
    onQuit: (() -> Unit)? = null,
    screen: @Composable (NavEntry, NavStack) -> Unit
) {
    val stack = rememberNavStack()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    // 画面の上に重ねて開いている遊び方。「下の段の名前|章の名前|項目の名前（無ければ空）」。開いていなければ null。
    var helpOnTop by rememberSaveable { mutableStateOf<String?>(null) }

    val nav = remember(stack) {
        object : AppNav {
            override fun openSettings() {
                showSettings = true
            }

            override fun openHelp(topic: HelpTopic, block: String?) {
                // 設定のシートから来たときは、シートを閉じてから開く。
                showSettings = false
                val top = stack.top
                when {
                    top.screen is Screen.Help -> Unit
                    // 途中のものを持っている画面は、外さずに上へ重ねる。
                    holdsWorkInProgress(top.screen) -> helpOnTop = top.key + "|" + topic.name + "|" + block.orEmpty()
                    else -> stack.push(Screen.Help(topic))
                }
            }
        }
    }

    // 重ねた相手の段がいちばん上にあるときだけ出す。その画面を抜けたあとや、
    // 画面を作り直されてデュエルが「デュエル準備」に替わったあとには残さない。
    val helpTopicOnTop: HelpTopic? = helpOnTop?.let { saved ->
        val top = stack.top
        if (holdsWorkInProgress(top.screen) && top.key == saved.substringBefore('|')) {
            helpTopicOf(saved.split('|')[1]) ?: HelpTopic.RULES
        } else {
            null
        }
    }
    LaunchedEffect(helpOnTop, helpTopicOnTop) {
        if (helpOnTop != null && helpTopicOnTop == null) helpOnTop = null
    }
    // 下の画面で文字を打っている最中だったら、入力をやめさせる。
    // 残しておくと、キーボードが遊び方の上に出たままになる。
    val focus = LocalFocusManager.current
    LaunchedEffect(helpTopicOnTop != null) {
        if (helpTopicOnTop != null) focus.clearFocus()
    }

    // 端末の「戻る」。画面が自分で受けたいとき（デュエル、書きかけの編集）は、
    // その画面の BackHandler が先に受ける。
    BackHandler(enabled = stack.canPop) { stack.pop() }

    CompositionLocalProvider(
        // カードの絵は属性・種族の名前で色と紋章を決める。名前を変えたらすぐ絵にも効くよう、いまの値を流す。
        LocalMasterData provides repository.library.master,
        LocalAppNav provides nav
    ) {
        // 画面の重なりと、その上に重ねる遊び方。同じ場所に重ねて置く。
        Box(Modifier.fillMaxSize()) {
            NavStackHost(stack) { entry ->
                // 抜けたデュエルは、切り替えの動きを待たずにすぐ片付ける。
                // 残しておくと、終了の確認の窓・AI の手番・効果音が、抜けたあとの画面に重なって続いてしまう。
                // 暗い下地だけになり、そこへ次の画面が現れる。
                if (entry.screen is Screen.Duel && !stack.contains(entry.key)) return@NavStackHost
                // 遊び方を上に重ねている間、下の画面は読み上げに出さない（見えていないものを読ませない）。
                // 箱はいつも置いておき、印だけを付け外しする。箱ごと出し入れすると下の画面が作り直されてしまう。
                val covered = helpTopicOnTop != null && stack.isTop(entry)
                Box(if (covered) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) {
                    // 覆われていることを画面にも知らせる。デュエルは、その間に来た問い合わせを遊び方の上に出さない。
                    CompositionLocalProvider(LocalScreenCovered provides covered) {
                        screen(entry, stack)
                    }
                }
            }

            // 画面の上に重ねる遊び方。動きは、ふつうに画面を開いたときと同じ。
            AnimatedVisibility(
                visible = helpTopicOnTop != null,
                enter = slideInHorizontally(tween(280, easing = NavEnter)) { it / 6 } + fadeIn(tween(200)),
                exit = slideOutHorizontally(tween(220, easing = NavExit)) { it / 6 } + fadeOut(tween(160))
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Ink)
                        // 下の画面に操作が抜けないようにする。
                        .pointerInput(Unit) { }
                ) {
                    // 章は開いたときのものを使う。そのあとの章の移動は、遊び方の画面が自分で覚えている。
                    val block = remember { helpOnTop?.split('|')?.getOrNull(2)?.ifEmpty { null } }
                    HelpScreen(topic = helpTopicOnTop ?: HelpTopic.RULES, block = block, onBack = { helpOnTop = null })
                }
                // 下の画面の「戻る」（デュエルの終了の確認、編集の破棄の確認）より後に登録されるので、
                // こちらが先に受ける。遊び方だけを閉じる。
                BackHandler { helpOnTop = null }
            }
        }

        if (showSettings) {
            AppSettingsSheet(
                repository = repository,
                onDismiss = { showSettings = false },
                onOpenHelp = {
                    // いま居る画面に合う章を開く。
                    nav.openHelp(
                        when (stack.top.screen) {
                            is Screen.Duel -> HelpTopic.DUEL_SCREEN
                            is Screen.CardEdit -> HelpTopic.EFFECT_TEXT
                            else -> HelpTopic.RULES
                        }
                    )
                }
            )
        }

        // 保存してあったカードデータを読めなかったとき。問題が無ければ何も出ない。
        // 「初期データで始める」を押すまで、元のファイルは書き換わらない。
        LoadProblemDialog(repository, onQuit)
    }
}

/**
 * アプリの土台が出す設定のシート。中身は [SettingsContent] そのままで、
 * いちばん下に遊び方への行を足してある（設定を開けば、どの画面からでも遊び方に行ける）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSettingsSheet(
    repository: LibraryRepository,
    onDismiss: () -> Unit,
    onOpenHelp: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column {
            SettingsContent(
                settings = repository.settings,
                onChange = repository::updateSettings,
                // 設定が長くても、下の行は画面に残す。
                modifier = Modifier.weight(1f, fill = false)
            )
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button, onClick = onOpenHelp)
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.HelpOutline,
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    "遊び方・ルールを見る",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 16.dp)
                )
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 1段ぶんの画面。画面からの「開く」「戻る」は、この段がいちばん上のときだけ通す。 */
@Composable
internal fun AppScreen(entry: NavEntry, stack: NavStack, repository: LibraryRepository) {
    fun push(screen: Screen) {
        stack.push(screen, from = entry)
    }

    fun pop() {
        stack.pop(from = entry)
    }

    when (val current = entry.screen) {
        Screen.Home -> HomeScreen(
            library = repository.library,
            onOpenCards = { push(Screen.CardList) },
            onOpenDecks = { push(Screen.DeckList) },
            onOpenMaster = { push(Screen.MasterData) },
            onStartDuel = { push(Screen.DuelSetup) },
            lastSetup = repository.settings.lastSetup,
            onOpenEffects = { push(Screen.SavedEffects) },
            onOpenTraining = { push(Screen.CpuTraining) }
        )

        Screen.CardList -> CardListScreen(
            repository = repository,
            onBack = ::pop,
            onEdit = { cardId -> push(Screen.CardEdit(cardId)) },
            onCreate = { push(Screen.CardEdit(null)) },
            onOpenEffects = { push(Screen.SavedEffects) }
        )

        is Screen.CardEdit -> CardEditScreen(
            repository = repository,
            cardId = current.cardId,
            onBack = ::pop
        )

        Screen.MasterData -> MasterDataScreen(repository = repository, onBack = ::pop)

        Screen.SavedEffects -> SavedEffectsScreen(repository = repository, onBack = ::pop)

        Screen.DeckList -> DeckListScreen(
            repository = repository,
            onBack = ::pop,
            onEdit = { deckId -> push(Screen.DeckEdit(deckId)) },
            onCreate = { push(Screen.DeckEdit(null)) },
            onDuel = { push(Screen.DuelSetup) }
        )

        is Screen.DeckEdit -> DeckEditScreen(
            repository = repository,
            deckId = current.deckId,
            onBack = ::pop,
            onCreateCard = { push(Screen.CardEdit(null)) }
        )

        Screen.DuelSetup -> DuelSetupScreen(
            repository = repository,
            onBack = ::pop,
            onStart = { config -> push(Screen.Duel(config)) },
            onOpenDecks = { push(Screen.DeckList) }
        )

        is Screen.Duel -> DuelScreen(
            repository = repository,
            config = current.config,
            onExit = ::pop
        )

        is Screen.Help -> HelpScreen(topic = current.topic, onBack = ::pop)

        Screen.CpuTraining -> CpuTrainingScreen(
            repository = repository,
            onBack = ::pop,
            onOpenDecks = { push(Screen.DeckList) }
        )
    }
}
