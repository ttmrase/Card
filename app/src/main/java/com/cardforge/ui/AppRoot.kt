package com.cardforge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.cardforge.data.LibraryRepository
import com.cardforge.ui.theme.Ink

/** アプリ内の画面。ナビゲーションは単純なスタックで管理する。 */
sealed interface Screen {
    data object Home : Screen
    data object CardList : Screen
    data class CardEdit(val cardId: String?) : Screen
    data object MasterData : Screen
    data object DeckList : Screen
    data class DeckEdit(val deckId: String?) : Screen
    data object DuelSetup : Screen
    data class Duel(val config: DuelConfig) : Screen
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

    /** 復元のときに外した段の名前。状態の置き場に残った分を捨てるために、一度だけ渡す。 */
    private val dropped = droppedKeys.toMutableList()

    internal fun takeDroppedKeys(): List<String> = dropped.toList().also { dropped.clear() }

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
        return true
    }

    /** いちばん上の段を外して、1つ前の画面に戻る。戻ったら true。 */
    fun pop(from: NavEntry? = null): Boolean {
        if (entries.size <= 1) return false
        if (from != null && !isTop(from)) return false
        entries.removeAt(entries.lastIndex)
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

internal fun encodeScreen(screen: Screen): String = when (screen) {
    Screen.Home -> "home"
    Screen.CardList -> "cards"
    is Screen.CardEdit -> screen.cardId?.let { CODE_CARD + it } ?: "card-new"
    Screen.MasterData -> "master"
    Screen.DeckList -> "decks"
    is Screen.DeckEdit -> screen.deckId?.let { CODE_DECK + it } ?: "deck-new"
    Screen.DuelSetup -> "setup"
    // デュエルの設定や盤面は持ち越さない。復元のときに「デュエル準備」に替える。
    is Screen.Duel -> "duel"
}

/** [encodeScreen] の逆。知らない名前は null。デュエルは中身の無い印として返す（[NavStack.restore] が替える）。 */
internal fun decodeScreen(code: String): Screen? = when {
    code == "home" -> Screen.Home
    code == "cards" -> Screen.CardList
    code == "card-new" -> Screen.CardEdit(null)
    code.startsWith(CODE_CARD) -> Screen.CardEdit(code.removePrefix(CODE_CARD))
    code == "master" -> Screen.MasterData
    code == "decks" -> Screen.DeckList
    code == "deck-new" -> Screen.DeckEdit(null)
    code.startsWith(CODE_DECK) -> Screen.DeckEdit(code.removePrefix(CODE_DECK))
    code == "setup" -> Screen.DuelSetup
    code == "duel" -> RestoredDuel
    else -> null
}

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
 * 動きの間も、新しい画面はすぐ操作できる。
 */
private fun AnimatedContentTransitionScope<NavEntry>.navTransition(): ContentTransform {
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
    // 上の段ほど手前に描く。進むときは新しい画面が、戻るときは去る画面が上になる。
    transform.targetContentZIndex = targetState.depth.toFloat()
    return transform
}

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
    // 復元で外した段（デュエルなど）の分が置き場に残っていれば捨てる。
    LaunchedEffect(stack) {
        stack.takeDroppedKeys().forEach(holder::removeState)
    }
    AnimatedContent(
        targetState = stack.top,
        // 下地は一番暗い色。デュエルの出入りは、この色を一度見せてから現れる。
        modifier = modifier
            .fillMaxSize()
            .background(Ink),
        // 画面はどれも全面なので、大きさの変化の動きは要らない。
        transitionSpec = { navTransition() using null },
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
 * 画面の引数を増やさずに、設定を開けるようにするためのもの:
 * `val nav = LocalAppNav.current` として `nav.openSettings()`。
 * ダイアログやシートの中から呼ぶときは、先に自分を閉じること（閉じないと、その下に開いてしまう）。
 */
@Stable
interface AppNav {
    /** 設定のシート（音・振動・演出の速さなど）を開く。 */
    fun openSettings()
}

/** [AppRoot] の外（プレビューや、画面だけを置いた確認用の場面）では、呼んでも何も起きない。 */
val LocalAppNav = staticCompositionLocalOf<AppNav> { NoAppNav }

private object NoAppNav : AppNav {
    override fun openSettings() = Unit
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
 * （マスターデータ、[LocalAppNav]）、設定のシート、保存データを読めなかったときの知らせを受け持つ。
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

    val nav = remember {
        object : AppNav {
            override fun openSettings() {
                showSettings = true
            }
        }
    }

    // 端末の「戻る」。画面が自分で受けたいとき（デュエル、書きかけの編集）は、
    // その画面の BackHandler が先に受ける。
    BackHandler(enabled = stack.canPop) { stack.pop() }

    CompositionLocalProvider(
        // カードの絵は属性・種族の名前で色と紋章を決める。名前を変えたらすぐ絵にも効くよう、いまの値を流す。
        LocalMasterData provides repository.library.master,
        LocalAppNav provides nav
    ) {
        NavStackHost(stack) { entry ->
            // 抜けたデュエルは、切り替えの動きを待たずにすぐ片付ける。
            // 残しておくと、終了の確認の窓・AI の手番・効果音が、抜けたあとの画面に重なって続いてしまう。
            // 暗い下地だけになり、そこへ次の画面が現れる。
            if (entry.screen is Screen.Duel && !stack.contains(entry.key)) return@NavStackHost
            screen(entry, stack)
        }

        if (showSettings) {
            SettingsSheet(repository, onDismiss = { showSettings = false })
        }

        // 保存してあったカードデータを読めなかったとき。問題が無ければ何も出ない。
        // 「初期データで始める」を押すまで、元のファイルは書き換わらない。
        LoadProblemDialog(repository, onQuit)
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
            onStartDuel = { push(Screen.DuelSetup) }
        )

        Screen.CardList -> CardListScreen(
            repository = repository,
            onBack = ::pop,
            onEdit = { cardId -> push(Screen.CardEdit(cardId)) },
            onCreate = { push(Screen.CardEdit(null)) }
        )

        is Screen.CardEdit -> CardEditScreen(
            repository = repository,
            cardId = current.cardId,
            onBack = ::pop
        )

        Screen.MasterData -> MasterDataScreen(repository = repository, onBack = ::pop)

        Screen.DeckList -> DeckListScreen(
            repository = repository,
            onBack = ::pop,
            onEdit = { deckId -> push(Screen.DeckEdit(deckId)) },
            onCreate = { push(Screen.DeckEdit(null)) }
        )

        is Screen.DeckEdit -> DeckEditScreen(
            repository = repository,
            deckId = current.deckId,
            onBack = ::pop
        )

        Screen.DuelSetup -> DuelSetupScreen(
            repository = repository,
            onBack = ::pop,
            onStart = { config -> push(Screen.Duel(config)) }
        )

        is Screen.Duel -> DuelScreen(
            repository = repository,
            config = current.config,
            onExit = ::pop
        )
    }
}
