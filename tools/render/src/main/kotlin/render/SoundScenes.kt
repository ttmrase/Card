package render

import android.content.Context
import android.media.SfxLog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.game.BoardSignalKind
import com.cardforge.model.Phase
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelScreen
import com.cardforge.ui.DuelTable
import com.cardforge.ui.Feedback
import com.cardforge.ui.LocalFeedback
import com.cardforge.ui.SettingsSheet
import com.cardforge.ui.SoundEngine
import com.cardforge.ui.ActionChip
import com.cardforge.ui.Chip
import com.cardforge.ui.ChoiceChip
import com.cardforge.ui.ConfirmDialog
import com.cardforge.ui.Dropdown
import com.cardforge.ui.FlowRowSimple
import com.cardforge.ui.InputChip
import com.cardforge.ui.LabeledCheckbox
import com.cardforge.ui.LabeledSwitch
import com.cardforge.ui.ListCard
import com.cardforge.ui.SecondaryButton
import com.cardforge.ui.Stepper
import com.cardforge.ui.tapOrHold
import com.cardforge.ui.theme.Ink
import com.cardforge.ui.theme.OnSurface
import com.cardforge.ui.theme.Surface2
import java.io.File

/**
 * 効果音・振動の場面。ハーネスは音を鳴らせないので、SoundPool と View の置き換えが
 * 「いつ・どの音（振動）を出したか」を [SfxLog] に記録し、それを場面の最後に印字する。
 * 書き方は Scenes.kt と README を参照。
 */
object SoundScenes {

    /**
     * 本物の SoundEngine（合成 → キャッシュに WAV → 置き換えの SoundPool に読み込み）。
     * 場面を始める前（画面を組み立てる外）で一度触って、用意を済ませておくこと。
     * 画面の組み立ての中からは、裏のスレッドの進み具合が見えず、待ちが終わらない。
     */
    private val engine: SoundEngine by lazy {
        System.setProperty("cardforge.cache", File("cache-sound").absolutePath)
        SoundEngine(Context()).also { e ->
            e.prepare()
            // 合成と読み込みは裏のスレッド。終わるまで待つ（実機では待たずに、用意できた音から鳴る）。
            val start = System.currentTimeMillis()
            while (e.preparing && System.currentTimeMillis() - start < 30_000) Thread.sleep(50)
            println("SFXLOG engine ready in ${System.currentTimeMillis() - start} ms")
        }
    }

    /**
     * 本物と同じ経路で音と振動が出るようにして [content] を置く。
     * 記録の時刻は、画面のコマの時刻に合わせて進める。
     */
    @Composable
    fun WithFeedback(repo: LibraryRepository, content: @Composable () -> Unit) {
        val feedback = remember { Feedback(engine, android.view.View()) { repo.settings } }
        // 場面ごとに画面の時計は 0 から始まるが、端末の時計は巻き戻らない。
        // 前の場面の 10 秒後から続けて、音の間引き（前に鳴らした時刻との比較）が本物と同じに働くようにする。
        val base = remember { SfxLog.now + 10_000 }
        LaunchedEffect(Unit) {
            while (true) withFrameMillis { SfxLog.now = base + it }
        }
        CompositionLocalProvider(LocalFeedback provides feedback) { content() }
    }

    /** 共通の部品を1つずつ置いた画面。押したときに出る音と振動を確かめる（snd-components）。 */
    @Composable
    private fun ComponentsFeedbackHost(done: (String) -> Unit) {
        var chip by remember { mutableStateOf(false) }
        var old by remember { mutableStateOf(false) }
        var removed by remember { mutableStateOf(false) }
        var switch by remember { mutableStateOf(false) }
        var checked by remember { mutableStateOf(false) }
        var level by remember { mutableStateOf(4) }
        var kind by remember { mutableStateOf("魔法カード") }
        var dialog by remember { mutableStateOf<String?>(null) }
        Column(
            Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                Modifier
                    .tapOrHold(onClick = { done("tap") }, onLongClick = { done("hold") })
                    .background(Surface2)
                    .padding(8.dp)
            ) { Text("長押しできる箱", color = OnSurface) }
            ListCard(onClick = { done("row-tap") }, onLongClick = { done("row-hold") }, contentPadding = PaddingValues(8.dp)) {
                Text("長押しできる行", color = OnSurface)
            }
            FlowRowSimple {
                ChoiceChip("選ぶチップ", chip, multi = true) { chip = !chip }
                Chip("従来のチップ", selected = old) { old = !old }
                if (!removed) InputChip("外すチップ") { removed = true }
                ActionChip("条件を追加") { }
            }
            LabeledSwitch("スイッチ", switch) { switch = it }
            LabeledCheckbox("チェック", checked) { checked = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                Stepper(level, 1..12, label = "レベル", compact = true) { level = it }
                Dropdown("種類", listOf("魔法カード", "罠カード"), kind, { it }, Modifier.weight(1f)) { kind = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("削除の確認を開く", Modifier.weight(1f)) { dialog = "delete" }
                SecondaryButton("ふつうの確認を開く", Modifier.weight(1f)) { dialog = "plain" }
            }
        }
        when (dialog) {
            "delete" -> ConfirmDialog(
                title = "カードを削除",
                message = "「アララギの守護竜」を削除します。",
                confirmLabel = "削除する",
                confirmSound = Sfx.DELETE,
                onConfirm = { dialog = null },
                onDismiss = { dialog = null }
            )
            "plain" -> ConfirmDialog(
                title = "効果を読み込みますか？",
                message = "いまの効果は置き換わります。",
                confirmLabel = "読み込む",
                danger = false,
                onConfirm = { dialog = null },
                onDismiss = { dialog = null }
            )
        }
    }

    private fun dump(title: String) {
        println("SFXLOG $title")
        SfxLog.snapshot().forEach { println("SFX  $it") }
    }

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 35 音すべてが合成され、キャッシュに書かれ、読み込まれ、鳴らせることを見る。
        "snd-bank" to {
            engine
            val repo = freshRepository()
            var feedback: Feedback? = null
            scene("snd-bank", {
                WithFeedback(repo) {
                    feedback = LocalFeedback.current
                    Box(Modifier.fillMaxSize()) { Text("snd-bank") }
                }
            }) {
                advance(100)
                SfxLog.reset()
                val played = Sfx.entries.count { sfx ->
                    advance(16)
                    feedback!!.preview(sfx)
                }
                val dir = File(System.getProperty("cardforge.cache")).listFiles()?.firstOrNull { it.name.startsWith("sfx-v") }
                val files = dir?.listFiles()?.filter { it.name.endsWith(".wav") }.orEmpty()
                println("SFXLOG snd-bank: played $played of ${Sfx.entries.size}; cache ${dir?.name}: ${files.size} wav, ${files.sumOf { it.length() } / 1024} KB, leftovers ${dir?.listFiles()?.count { !it.name.endsWith(".wav") }}")
                dump("snd-bank (every sound once, limiter bypassed)")
            }
        },

        // 攻撃 → ダメージ → 破壊。振りかぶる音は始まりに、当たる音と振動は斬撃のコマに出る。
        "snd-attack" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-attack", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                val dragon = s.players[0].monsterZones[1]!!
                val alma = s.players[1].monsterZones[1]!!
                s.phase = Phase.BATTLE
                dragon.hasAttacked = true
                s.players[1].monsterZones[1] = null
                s.players[1].graveyard.add(alma)
                s.players[1].life -= 1400
                s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0, target = alma)
                // 当たった瞬間（エンジンは攻撃が当たると STRIKE を出す。当たる音と振動はこの合図に付く）。
                s.signal(BoardSignalKind.STRIKE, "「アララギの守護竜」→「機械騎士アルマ」", card = dragon, playerIndex = 0, target = alma, amount = 1400)
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 1400, lifeBefore = 8000)
                s.signal(BoardSignalKind.DESTROYED, "「機械騎士アルマ」", card = alma, playerIndex = 1)
                // 当たる音が出たコマを撮る（斬撃が見えているはず）。
                var hitShot = false
                repeat(150) {
                    advance(16)
                    if (!hitShot && SfxLog.snapshot().any { "ATTACK_HIT" in it }) {
                        hitShot = true
                        shot("hit-frame")
                    }
                }
                dump("snd-attack (signals: ATTACK, STRIKE, DAMAGE 1400, DESTROYED)")
            }
        },

        // 設定の「演出の速さ」を最速にした攻撃。音と振動の位置も、演出と一緒に前へ詰まる。
        "snd-speed" to {
            engine
            val repo = freshRepository()
            repo.updateSettings { it.copy(fxSpeed = com.cardforge.data.FxSpeed.FASTEST) }
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-speed", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}, settings = repo.settings) } }) {
                advance(100)
                SfxLog.reset()
                val dragon = s.players[0].monsterZones[1]!!
                val alma = s.players[1].monsterZones[1]!!
                s.phase = Phase.BATTLE
                dragon.hasAttacked = true
                s.players[1].monsterZones[1] = null
                s.players[1].graveyard.add(alma)
                s.players[1].life -= 1400
                s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0, target = alma)
                // 当たった瞬間（エンジンは攻撃が当たると STRIKE を出す。当たる音と振動はこの合図に付く）。
                s.signal(BoardSignalKind.STRIKE, "「アララギの守護竜」→「機械騎士アルマ」", card = dragon, playerIndex = 0, target = alma, amount = 1400)
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 1400, lifeBefore = 8000)
                s.signal(BoardSignalKind.DESTROYED, "「機械騎士アルマ」", card = alma, playerIndex = 1)
                var hitShot = false
                repeat(100) {
                    advance(16)
                    if (!hitShot && SfxLog.snapshot().any { "ATTACK_HIT" in it }) {
                        hitShot = true
                        shot("hit-frame")
                    }
                }
                dump("snd-speed (same signals as snd-attack, effect speed FASTEST = x2.5)")
            }
        },

        // 攻撃が当たった直後の大ダメージ。軽い手応えのすぐ後でも、強い振動が落ちないこと。
        "snd-bighit" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-bighit", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                val dragon = s.players[0].monsterZones[1]!!
                s.phase = Phase.BATTLE
                s.players[1].life -= 3500
                s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0)
                // 直接攻撃が当たった瞬間。
                s.signal(BoardSignalKind.STRIKE, "「アララギの守護竜」→CPU", card = dragon, playerIndex = 0, amount = 3500)
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 3500, lifeBefore = 8000)
                advance(2500)
                dump("snd-bighit (direct ATTACK, STRIKE, then DAMAGE 3500)")
            }
        },

        // とどめの一撃 → 勝利。大きなダメージの音と強い振動、そのあと勝利の音。
        "snd-lethal" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-lethal", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                s.players[1].life = 0
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 2500, lifeBefore = 2500)
                s.finished = true
                s.winnerIndex = 0
                s.addLog("CPUのライフが0になった。勝者: あなた")
                advance(3000)
                shot("victory")
                dump("snd-lethal (lethal DAMAGE 2500, then the result overlay)")
            }
        },

        // 小さなダメージでも、とどめなら大きい方の音。負けたときは敗北の音。
        "snd-defeat" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-defeat", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                s.players[0].life = 0
                s.signal(BoardSignalKind.DAMAGE, "あなた", playerIndex = 0, amount = 300, lifeBefore = 300)
                s.finished = true
                s.winnerIndex = 1
                s.addLog("あなたのライフが0になった。勝者: CPU")
                advance(3000)
                dump("snd-defeat (lethal DAMAGE 300 to the viewer, then the result overlay)")
            }
        },

        // 問い合わせ（手札を捨てる選択）が出た瞬間に、知らせの音と軽い振動。
        "snd-prompt" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            // 手札を捨てる問い合わせまで進めたいので、ターン終了の確認は切っておく。
            val noConfirm = com.cardforge.data.AppSettings(confirmEndTurn = false)
            scene("snd-prompt", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}, settings = noConfirm) } }) {
                advance(100)
                val me = s.players[0]
                repeat(4) { me.hand.add(me.deck.removeAt(0)) }
                advance(100)
                SfxLog.reset()
                tap("ターン終了")
                var promptShot = false
                repeat(120) {
                    advance(16)
                    if (!promptShot && SfxLog.snapshot().any { "PROMPT" in it }) {
                        promptShot = true
                        shot("prompt-frame")
                    }
                }
                dump("snd-prompt (end turn with ${me.hand.size} cards in hand -> discard prompt)")
            }
        },

        // 出来事が溜まったとき（間を詰めて追いつく経路）に、間引きと音量の調整が働くことを見る。
        "snd-flood" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-flood", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                repeat(6) { s.signal(BoardSignalKind.DRAW, "あなた", playerIndex = 0, amount = 1) }
                val cpu = s.players[1]
                val a = cpu.monsterZones[1]!!
                val b = cpu.monsterZones[3]!!
                val t = cpu.spellTrapZones[2]!!
                cpu.monsterZones[1] = null; cpu.monsterZones[3] = null; cpu.spellTrapZones[2] = null
                cpu.graveyard.addAll(listOf(a, b, t))
                listOf(a, b, t).forEach { s.signal(BoardSignalKind.SENT_TO_GRAVEYARD, "x", card = it, playerIndex = 1) }
                repeat(3) { s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 300, lifeBefore = 8000 - it * 300) }
                advance(5000)
                dump("snd-flood (6 draws, 3 to-graveyard, 3 small damages queued at once)")
            }
        },

        // 本物のエンジンで AI のターンを1つ通す。どの出来事にどの音が付くかの全体像。
        "snd-real" to {
            engine
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val c = DuelController(repo.library, DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0))
            scene("snd-real", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                SfxLog.reset()
                advance(2500)
                repeat(2) { round ->
                    val before = SfxLog.snapshot().size
                    val t0 = SfxLog.now
                    if (exists("ターン終了")) tap("ターン終了")
                    var guard = 0
                    while (guard++ < 400) {
                        advance(100)
                        if (exists("いいえ")) tap("いいえ")
                        if (exists("発動しない")) tap("発動しない")
                        if (c.state.finished) break
                        if (c.state.turnPlayerIndex == 0 && !c.aiThinking && SfxLog.now - t0 > 1500 && exists("ターン終了")) {
                            advance(1600); break
                        }
                    }
                    val lines = SfxLog.snapshot()
                    println("SFXLOG snd-real round $round: ${lines.size - before} events in ${SfxLog.now - t0} ms")
                    lines.drop(before).forEach { println("SFX  $it") }
                }
            }
        },

        // 音を切ると何も鳴らず（振動は別の設定なので残る）、設定がファイルに残り、次のデュエルでも切れたまま。
        "snd-mute" to {
            engine
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val cfg = DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0)
            scene("snd-mute", { WithFeedback(repo) { DuelScreen(repo, cfg, {}) } }) {
                advance(2500)
                shot("0-on")
                SfxLog.reset()
                tapDesc("効果音を消す")
                advance(200)
                shot("1-muted")
                tap("ターン終了")
                advance(6000)
                val lines = SfxLog.snapshot()
                println("SFXLOG snd-mute: soundOn=${repo.settings.soundOn}; after muting: ${lines.count { "play" in it }} sounds, ${lines.count { "haptic" in it }} haptics")
                Thread.sleep(300)
                val f = File(System.getProperty("cardforge.files"), "settings.json")
                println("SFXLOG settings.json soundOn line = " + (if (f.exists()) f.readLines().firstOrNull { "soundOn" in it }?.trim() else "(missing)"))
                SfxLog.reset()
                tapDesc("効果音を出す")
                advance(300)
                dump("snd-mute (turning sound back on confirms with its own sound)")
            }
        },

        // 受け口だけ先に用意した5つの出来事（まだエンジンは出さない）。仮の演出と音が出ること、
        // 裏向きに置いたカードの名前が字幕に出ないことを見る。
        "snd-newkinds" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-newkinds", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                val me = s.players[0]
                val cpu = s.players[1]
                val dragon = me.monsterZones[1]!!
                val alma = cpu.monsterZones[1]!!
                val emit: List<Pair<String, () -> Unit>> = listOf(
                    "set" to { s.signal(BoardSignalKind.SET, "「相手が伏せたカードの名前」", card = cpu.spellTrapZones[2]!!, playerIndex = 1) },
                    "flipped" to { s.signal(BoardSignalKind.FLIPPED, "「${cpu.monsterZones[3]!!.card.name}」", card = cpu.monsterZones[3]!!, playerIndex = 1) },
                    "strike" to { s.signal(BoardSignalKind.STRIKE, "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = alma) },
                    "negated" to { s.signal(BoardSignalKind.NEGATED, "「${me.spellTrapZones[2]!!.card.name}」", card = me.spellTrapZones[2]!!, playerIndex = 0) },
                    "added" to { s.signal(BoardSignalKind.ADDED_TO_HAND, "「相手に見せないカードの名前」", card = me.deck.first(), playerIndex = 0) }
                )
                for ((label, fire) in emit) {
                    fire()
                    advance(176)
                    shot(label)
                    advance(1400)
                }
                dump("snd-newkinds (SET, FLIPPED, STRIKE, NEGATED, ADDED_TO_HAND, one at a time)")
            }
        },

        // 長押しでカードの詳細を開くと振動が返る。デュエルの間だけ、画面を点けたままにする。
        "snd-hold" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val view = android.view.View()
            var inDuel by mutableStateOf(true)
            scene("snd-hold", {
                WithFeedback(repo) {
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalView provides view) {
                        if (inDuel) DuelTable(c, repo.library.master, {}, {}) else Text("ホーム")
                    }
                }
            }) {
                advance(300)
                println("SFXLOG snd-hold: in the duel keepScreenOn=${view.keepScreenOn}")
                SfxLog.reset()
                longPress("岩石の門番")
                advance(300)
                shot("detail-by-hold")
                dump("snd-hold (long press on a hand card)")
                inDuel = false
                advance(200)
                println("SFXLOG snd-hold: after leaving keepScreenOn=${view.keepScreenOn}")
            }
        },

        // 保存データを読めなかったときの知らせ。押すまで元のファイルは書き換わらない。
        "snd-loadproblem" to {
            for ((key, w, h, fs) in sizes) {
                val dir = File("files-broken-${System.nanoTime()}").apply { mkdirs() }
                System.setProperty("cardforge.files", dir.absolutePath)
                val broken = "{ \"cards\": [ { \"id\": \"x\", \"name\": \"途中で切れたファイル"
                File(dir, "library.json").writeText(broken)
                val repo = LibraryRepository(Context()).also { it.load() }
                var quit = 0
                sceneAt("snd-loadproblem-$key", w, h, fs, content = {
                    com.cardforge.ui.AppRoot(repo)
                    com.cardforge.ui.LoadProblemDialog(repo, onQuit = { quit++ })
                }) {
                    advance(600)
                    shot("0-dialog")
                    dumpClickables()
                    Thread.sleep(300)
                    println("SFXLOG snd-loadproblem $key: problem=${repo.loadProblem != null} backup=${repo.loadProblem?.backupFileName?.take(15)}… original untouched=${File(dir, "library.json").readText() == broken} files=${dir.list()!!.sorted().map { it.take(14) }}")
                    tap("アプリを閉じる", 1)
                    println("SFXLOG snd-loadproblem $key: quit pressed=$quit, original untouched=${File(dir, "library.json").readText() == broken}")
                    tap("初期データで始める", 1)
                    advance(400)
                    Thread.sleep(500)
                    shot("1-after")
                    println("SFXLOG snd-loadproblem $key: after agreeing problem=${repo.loadProblem != null} original replaced=${File(dir, "library.json").readText() != broken} files=${dir.list()!!.sorted().map { it.take(14) }}")
                }
            }
        },

        // 起動したときに音を切っていた端末（MainActivity は SoundEngine を作るが、用意はしない）で、音を入れる。
        // 確かめの音（UI_CONFIRM）は、音の用意が済んだところで1回鳴る。以前は用意の途中なので捨てられ、何も鳴らなかった。
        // 設定のシートのスイッチと、デュエルの上の帯のボタンの両方。キャッシュに音のファイルがある場合と無い場合。
        // （ハーネスの SoundPool は読み込みを load() の中で済ませる。本物は後で知らせが来る。どちらでも鳴る作りにしてある）
        // （査読 r6 の場面 r6-sound-on-cold を元にしたもの）
        "snd-sound-on-cold" to {
            for (cache in listOf("warm", "cold")) {
                for (where in listOf("sheet", "duel")) {
                    val dir = File("cache-sound-on-$cache-$where-${System.nanoTime()}")
                    System.setProperty("cardforge.cache", dir.absolutePath)
                    if (cache == "warm") {
                        // 前に音を入れていたことがある（音のファイルがキャッシュにある）。
                        val earlier = SoundEngine(Context())
                        earlier.prepare()
                        while (earlier.preparing) Thread.sleep(20)
                        earlier.release()
                    }
                    val repo = freshRepository()
                    repo.updateSettings { it.copy(soundOn = false) }
                    // MainActivity.onCreate と同じ: 作るが、音を切っているので用意はしない。
                    val cold = SoundEngine(Context())
                    val deck = repo.library.decks.first()
                    val cfg = DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0)
                    sceneAt("snd-sound-on-$cache-$where", 400, 860, 1f, content = {
                        val fb = remember { Feedback(cold, android.view.View()) { repo.settings } }
                        val base = remember { SfxLog.now + 10_000 }
                        LaunchedEffect(Unit) { while (true) withFrameMillis { SfxLog.now = base + it } }
                        CompositionLocalProvider(LocalFeedback provides fb) {
                            if (where == "sheet") SettingsSheet(repo) {} else DuelScreen(repo, cfg, {})
                        }
                    }) {
                        advance(if (where == "sheet") 600 else 2500)
                        SfxLog.reset()
                        if (where == "sheet") tap("効果音") else tapDesc("効果音を出す")
                        advance(100)
                        val right = SfxLog.snapshot().filter { "UI_CONFIRM" in it }
                        // 裏で用意が済むのを（本当の時間で）待ち、画面の時計も少し進める。鳴らし直しはしない。
                        val start = System.currentTimeMillis()
                        while (cold.preparing && System.currentTimeMillis() - start < 30_000) Thread.sleep(20)
                        advance(100)
                        val confirms = SfxLog.snapshot().filter { "UI_CONFIRM" in it }
                        println("SFXLOG snd-sound-on $cache $where: soundOn=${repo.settings.soundOn} " +
                            "confirmation right after the tap=${right.size}, after loading=${confirms.size} (expected 1): $confirms")
                    }
                    cold.release()
                }
            }
        },

        // 音を入れて（確かめの音を頼む）、音の用意が済む前にまた切る。DuelScreen の帯の「効果音」と同じ順
        // （設定を変え、入れたときだけ UI_CONFIRM を頼む）。取っておいた確かめの音は、鳴らす直前に設定を見直すので、
        // 切った後には鳴らない。以前は用意が済んだところで鳴っていた（レビュー b2 の r5-05、場面 r5-sound-on-off を元にしたもの）。
        "snd-sound-on-off" to {
            val dir = File("cache-sound-on-off-${System.nanoTime()}")
            System.setProperty("cardforge.cache", dir.absolutePath)
            val repo = freshRepository()
            repo.updateSettings { it.copy(soundOn = false) }
            val cold = SoundEngine(Context())
            val fb = Feedback(cold, android.view.View()) { repo.settings }
            sceneAt("snd-sound-on-off", 400, 860, 1f, content = {
                val base = remember { SfxLog.now + 10_000 }
                LaunchedEffect(Unit) { while (true) withFrameMillis { SfxLog.now = base + it } }
                Text("snd-sound-on-off")
            }) {
                advance(200)
                SfxLog.reset()
                // 1回目：入れる。確かめの音を頼む。
                repo.updateSettings { it.copy(soundOn = !it.soundOn) }
                if (repo.settings.soundOn) fb.sound(Sfx.UI_CONFIRM)
                val preparingAfterOn = cold.preparing
                // 2回目：すぐ切る（音は頼まない）。
                repo.updateSettings { it.copy(soundOn = !it.soundOn) }
                val offAt = SfxLog.snapshot().size
                val start = System.currentTimeMillis()
                while (cold.preparing && System.currentTimeMillis() - start < 30_000) Thread.sleep(20)
                advance(100)
                val after = SfxLog.snapshot().drop(offAt)
                println("SFXLOG snd-sound-on-off: preparing right after on=$preparingAfterOn, soundOn=${repo.settings.soundOn}; " +
                    "played after the sound was switched off (expected none): $after")
            }
            cold.release()
        },

        // 「初期データで始める」を押しても書けなかったとき（端末の空きが無いなど）。
        // 知らせは閉じずに残り、書けなかったことを伝える。書けるようになってから押し直せば閉じる。
        "snd-loadproblem-savefail" to {
            for ((key, w, h, fs) in sizes) {
                val dir = File("files-broken-${System.nanoTime()}").apply { mkdirs() }
                System.setProperty("cardforge.files", dir.absolutePath)
                val broken = "{ \"cards\": [ { \"id\": \"x\", \"name\": \"途中で切れたファイル"
                File(dir, "library.json").writeText(broken)
                val repo = LibraryRepository(Context()).also { it.load() }
                // 一時ファイルの名前にフォルダーを置いて、書けなくする。
                val tmp = File(dir, "library.json.tmp").apply { mkdirs() }
                File(tmp, "x").writeText("x")
                sceneAt("snd-loadproblem-savefail-$key", w, h, fs, content = {
                    com.cardforge.ui.AppRoot(repo)
                    com.cardforge.ui.LoadProblemDialog(repo, onQuit = {})
                }) {
                    advance(600)
                    tap("初期データで始める", 1)
                    advance(200)
                    Thread.sleep(500)
                    advance(200)
                    shot("0-not-written")
                    println("SFXLOG snd-loadproblem-savefail $key: problem=${repo.loadProblem != null} saveFailed=${repo.saveFailed} original untouched=${File(dir, "library.json").readText() == broken} message shown=${exists("保存できませんでした")}")
                    tmp.deleteRecursively()
                    tap("初期データで始める", 1)
                    advance(200)
                    Thread.sleep(500)
                    advance(400)
                    shot("1-written")
                    println("SFXLOG snd-loadproblem-savefail $key: after the second try problem=${repo.loadProblem != null} saveFailed=${repo.saveFailed} original replaced=${File(dir, "library.json").readText() != broken}")
                }
            }
        },

        // デュエルの上の帯（音・設定・ログの3つのボタン）と、歯車から開く設定のシート。
        "snd-header" to {
            engine
            for ((key, w, h, fs) in sizes) {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                val cfg = DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0)
                sceneAt("snd-header-$key", w, h, fs, content = { WithFeedback(repo) { DuelScreen(repo, cfg, {}) } }) {
                    advance(2500)
                    shot("0-duel")
                    dumpClickables()
                    tapDesc("設定")
                    advance(600)
                    shot("1-sheet-over-duel")
                }
            }
        },

        // 設定のシート。変えた内容が settings.json に残り、サウンドテストの行を押すと鳴る。
        "snd-settings" to {
            engine
            for ((key, w, h, fs) in sizes) {
                val repo = freshRepository()
                sceneAt("snd-settings-$key", w, h, fs, content = { WithFeedback(repo) { SettingsSheet(repo) {} } }) {
                    advance(600)
                    shot("1-sheet")
                    SfxLog.reset()
                    tapRow("攻撃が当たったとき")          // 振動のスイッチ（切る）
                    tapRow("速い")
                    tapRow("ターン終了の前に確認する")
                    advance(200)
                    shot("2-changed")
                    dumpClickables("sheet")
                    tapRow("サウンドテスト")
                    advance(300)
                    shot("3-soundtest")
                    for (label in listOf("自分のターン開始", "攻撃（命中）", "勝利")) tapRow(label)
                    shot("4-soundtest-scrolled")
                    tapRow("デュエル開始")
                    advance(200)
                    shot("5-soundtest-end")
                    dump("snd-settings $key (switches, then sound test rows)")
                    Thread.sleep(300)
                    val f = File(System.getProperty("cardforge.files"), "settings.json")
                    println("SFXLOG snd-settings $key settings.json = " + (if (f.exists()) f.readText().replace(Regex("\\s+"), " ") else "(missing)"))
                }
            }
        },

        // 共通の部品が自分で返す手応え（決定 4）: 長押しは振動、チップ・スイッチ・チェック・増減は軽い振動だけ、
        // 確認のダイアログは決定とやめるで音。画面を移るだけのタップ（行・ボタン・メニューを開く）は何も出さない。
        "snd-components" to {
            engine
            val repo = freshRepository()
            val done = mutableListOf<String>()
            for ((key, w, h, fs) in sizes) {
                sceneAt("snd-components-$key", w, h, fs, content = { WithFeedback(repo) { ComponentsFeedbackHost { done += it } } }) {
                    advance(400)
                    shot("0")
                    /** [act] をして、そのあいだに出た音と振動が [wanted]（順不同）とぴったり同じことを確かめる。 */
                    fun expect(what: String, vararg wanted: String, act: () -> Unit) {
                        advance(400)
                        SfxLog.reset()
                        act()
                        advance(400)
                        val got = SfxLog.snapshot().map { line ->
                            val words = line.substringAfter("ms").trim().split(Regex("\\s+"))
                            words[0] + " " + words[1]
                        }
                        check(got.sorted() == wanted.toList().sorted()) { "$what: 出たもの $got / 出るはずのもの ${wanted.toList()}" }
                    }
                    // ---- 長押し
                    expect("箱をタップ") { node("長押しできる箱").performClick() }
                    expect("箱を長押し", "haptic LONG_PRESS") { node("長押しできる箱").performTouchInput { longClick() } }
                    expect("行をタップ") { node("長押しできる行").performClick() }
                    expect("行を長押し", "haptic LONG_PRESS") { node("長押しできる行").performTouchInput { longClick() } }
                    check(done == listOf("tap", "hold", "row-tap", "row-hold")) { "タップと長押しの届き方が違う: $done" }
                    // ---- 切り替え・選び直し: 軽い振動だけ（音は出ない）
                    expect("選ぶチップ", "haptic CLOCK_TICK") { node("選ぶチップ").performClick() }
                    expect("従来のチップ", "haptic CLOCK_TICK") { node("従来のチップ").performClick() }
                    expect("チップを外す", "haptic CLOCK_TICK") { tapDesc("「外すチップ」を外す") }
                    expect("スイッチ", "haptic CLOCK_TICK") { node("スイッチ").performClick() }
                    expect("チェック", "haptic CLOCK_TICK") { node("チェック").performClick() }
                    expect("増やす", "haptic CLOCK_TICK") { tapDesc("レベルを増やす") }
                    // ---- 開くだけ・移るだけ: 何も出さない
                    expect("追加のチップ（ダイアログを開くもの）") { node("条件を追加").performClick() }
                    expect("メニューを開く") { node("種類").performClick() }
                    expect("別の項目を選ぶ", "haptic CLOCK_TICK") { node("罠カード").performClick() }
                    expect("メニューを開く（2回目）") { node("種類").performClick() }
                    shot("1-menu")
                    expect("同じ項目を選ぶ（何も変わらない）") { node("罠カード", 1).performClick() }
                    // ---- 確認のダイアログ
                    expect("確認を開く") { node("削除の確認を開く").performClick() }
                    shot("2-confirm")
                    expect("削除を決定", "play DELETE", "haptic LONG_PRESS") { node("削除する").performClick() }
                    expect("確認を開く") { node("削除の確認を開く").performClick() }
                    expect("やめる", "play UI_CANCEL") { node("キャンセル").performClick() }
                    expect("ふつうの確認を開く") { node("ふつうの確認を開く").performClick() }
                    expect("ふつうの決定", "play UI_CONFIRM", "haptic VIRTUAL_KEY") { node("読み込む").performClick() }
                    // ---- 設定で切ってあれば、どれも出ない
                    ui { repo.updateSettings { it.copy(hapticsOn = false, soundOn = false) } }
                    expect("振動を切って長押し") { node("長押しできる箱").performTouchInput { longClick() } }
                    expect("振動を切ってスイッチ") { node("スイッチ").performClick() }
                    expect("確認を開く") { node("削除の確認を開く").performClick() }
                    expect("音と振動を切って決定") { node("削除する").performClick() }
                    ui { repo.updateSettings { it.copy(hapticsOn = true, soundOn = true) } }
                    println("SFXLOG snd-components $key: all checks passed")
                }
                done.clear()
            }
        },

        // 2人対戦の受け渡しの設定: 「必ず渡す」は「渡す確認」が入のときだけ出て、切り替えが保存される。
        // 決定 11 の2通りと、狭くて文字の大きい 360x640・1.3倍で、説明の長い行が切れずに読めて押せることを見る。
        "snd-settings-handover" to {
            engine
            val strict = "応答の機会ごとに、必ず渡す"
            val handover = "2人対戦で画面を渡す確認を出す"
            for ((key, w, h, fs) in listOf(Variant("360x640-1.0", 360, 640, 1f), Variant("400x860-1.3", 400, 860, 1.3f), Variant("360x640-1.3", 360, 640, 1.3f))) {
                val repo = freshRepository()
                sceneAt("snd-settings-handover-$key", w, h, fs, content = { WithFeedback(repo) { SettingsSheet(repo) {} } }) {
                    advance(600)
                    shot("1-top")
                    check(repo.settings.hotseatHandover && !repo.settings.hotseatStrictWindows) { "初めの値が違う" }
                    SfxLog.reset()
                    tapRow(strict)
                    advance(200)
                    shot("2-strict-on")
                    check(repo.settings.hotseatStrictWindows) { "「必ず渡す」を押しても、設定が変わらない" }
                    check(onScreen(strict)) { "「必ず渡す」の行が、画面に収まっていない" }
                    // 切り替えは軽い振動だけ（音は出さない）。
                    val log = SfxLog.snapshot()
                    check(log.count { "CLOCK_TICK" in it } == 1 && log.none { "play" in it }) { "切り替えの手応えが違う: $log" }
                    // 渡す確認を切ると、「必ず渡す」は引っ込む（値は残る）。渡す確認の行は上にあるので、戻して押す。
                    tapRow(handover, up = true)
                    advance(300)
                    shot("3-handover-off")
                    check(!repo.settings.hotseatHandover) { "「渡す確認」を押しても、設定が変わらない" }
                    check(!exists(strict)) { "渡す確認を切っても、「必ず渡す」が出たまま" }
                    tapRow(handover)
                    advance(300)
                    check(exists(strict) && repo.settings.hotseatStrictWindows) { "渡す確認を入れ直したら、「必ず渡す」が戻らない" }
                    tapRow(strict)
                    advance(200)
                    check(!repo.settings.hotseatStrictWindows) { "「必ず渡す」を切れない" }
                    shot("4-strict-off")
                    Thread.sleep(300)
                    val f = File(System.getProperty("cardforge.files"), "settings.json")
                    println("SFXLOG snd-settings-handover $key settings.json = " + (if (f.exists()) f.readText().replace(Regex("\\s+"), " ") else "(missing)"))
                }
            }
        },

        // 端末に保存できなかったときの帯（SaveFailedBanner）: 書けなかった間だけ出て、「もう一度保存する」で書けたら消える。
        "snd-savefail-banner" to {
            for ((key, w, h, fs) in listOf(Variant("360x640-1.0", 360, 640, 1f), Variant("400x860-1.3", 400, 860, 1.3f), Variant("360x640-1.3", 360, 640, 1.3f))) {
                val repo = freshRepository()
                val dir = File(System.getProperty("cardforge.files"))
                sceneAt("snd-savefail-banner-$key", w, h, fs, content = {
                    Column(Modifier.fillMaxSize().background(Ink).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        com.cardforge.ui.SaveFailedBanner(repo)
                        Text("カードの数: ${repo.library.cards.size}", color = OnSurface)
                    }
                }) {
                    advance(300)
                    check(!exists("端末に保存できませんでした")) { "保存できているのに、帯が出ている" }
                    // 一時ファイルの名前にフォルダーを置いて、書けなくする。
                    val tmp = File(dir, "library.json.tmp").apply { mkdirs() }
                    File(tmp, "x").writeText("x")
                    val card = repo.library.cards.first()
                    ui { repo.upsertCard(card.copy(name = card.name + "・改")) }
                    advance(200); Thread.sleep(500); advance(300)
                    shot("1-failed")
                    check(repo.saveFailed && exists("端末に保存できませんでした")) { "書けなかったのに、帯が出ない" }
                    // まだ書けないまま押しても、帯は残る。
                    node("もう一度保存する").performClick()
                    advance(200); Thread.sleep(500); advance(300)
                    check(repo.saveFailed && exists("端末に保存できませんでした")) { "書けないままなのに、帯が消えた" }
                    tmp.deleteRecursively()
                    node("もう一度保存する").performClick()
                    advance(200); Thread.sleep(500); advance(300)
                    shot("2-saved")
                    check(!repo.saveFailed && !exists("端末に保存できませんでした")) { "書けたのに、帯が残っている" }
                    check(File(dir, "library.json").readText().contains(card.name + "・改")) { "書き直したのに、ファイルに入っていない" }
                    println("SFXLOG snd-savefail-banner $key: ok")
                }
            }
        },

        // 音を切った状態のサウンドテスト（行は押せず、理由を書く）。
        "snd-settings-off" to {
            engine
            val repo = freshRepository()
            repo.updateSettings { it.copy(soundOn = false) }
            sceneAt("snd-settings-off", 360, 640, 1.3f, content = { WithFeedback(repo) { SettingsSheet(repo) {} } }) {
                advance(600)
                shot("0")
                tapRow("サウンドテスト")
                advance(300)
                SfxLog.reset()
                tapRow("自分のターン開始")
                shot("1-soundtest-disabled")
                println("SFXLOG snd-settings-off: sounds played while off = ${SfxLog.snapshot().count { "play" in it }}")
            }
            // 効果音のスイッチを入れ直すと、その場で1つ鳴って確かめられる。試聴の行も鳴る。
            sceneAt("snd-settings-on-again", 360, 640, 1.3f, content = { WithFeedback(repo) { SettingsSheet(repo) {} } }) {
                advance(600)
                SfxLog.reset()
                tapRow("効果音")
                advance(200)
                shot("0")
                tapRow("サウンドテスト")
                advance(300)
                tapRow("自分のターン開始")
                dump("snd-settings-on-again (sound switched on in the sheet, then one sound test row)")
            }
        }
    )

    private data class Variant(val key: String, val w: Int, val h: Int, val fs: Float)

    /** 確かめる画面の大きさと文字の拡大率。 */
    private val sizes = listOf(Variant("400x860-1.0", 400, 860, 1f), Variant("360x640-1.3", 360, 640, 1.3f))

    /**
     * その文字の要素が、いま画面の中に全部見えているか。
     * boundsInWindow は見えている部分だけに切り詰められるので、元の高さと比べる。
     */
    private fun Scene.onScreen(text: String): Boolean {
        if (!exists(text)) return false
        val n = node(text).fetchSemanticsNode()
        val bounds = n.boundsInWindow
        return bounds.height >= n.size.height - 0.5f && bounds.top >= 0f && bounds.bottom <= hDp * density
    }

    /**
     * 遅延リストの行をタップする。リストは画面に出ている行しか作らないので、
     * 出てくるまで少しずつ上へなぞって送ってから押す（[up] なら逆向きに戻す）。
     *
     * なぞったあとの惰性のスクロールが続いている間に押すと、実機と同じく
     * 「スクロールを止める」だけでタップにならない。止まるのを待ってから押す。
     */
    private fun Scene.tapRow(text: String, max: Int = 24, up: Boolean = false) {
        repeat(max) {
            if (onScreen(text) && settled(text)) {
                node(text).performClick()
                advance(150)
                return
            }
            // ふつうは下へ送る（上へなぞる）。[up] なら、上にある行へ戻す（下へなぞる。一覧が先頭でなければ、
            // シートではなく一覧が動く）。
            if (up) swipe(wDp / 2f, hDp * 0.45f, wDp / 2f, hDp * 0.7f, ms = 500)
            else swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.45f, ms = 500)
        }
        println("tapRow: never came on screen: " + text.map { "u%04x".format(it.code) }.joinToString(""))
    }

    /**
     * スクロールが止まるまで待つ。止まったときに、その行がまだ画面の中にあれば true。
     *
     * デスクトップの惰性スクロールは、見た目が止まってからも 1 秒ほど「動いている」扱いが続く
     * （速度が少しずつ 0 に近づく形のため）。その間のタップは止める操作として食われるので、
     * 位置が 1.2 秒変わらないことを確かめる。
     */
    private fun Scene.settled(text: String): Boolean {
        var last = Float.NaN
        var still = 0
        repeat(60) {
            if (!exists(text)) return false
            val y = node(text).fetchSemanticsNode().positionInWindow.y
            if (y == last) still++ else still = 0
            if (still >= 12) return onScreen(text)
            last = y
            advance(100)
        }
        return false
    }
}
