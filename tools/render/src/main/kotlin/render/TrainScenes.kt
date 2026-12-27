package render

import androidx.activity.compose.BackPresses
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import com.cardforge.data.CpuReading
import com.cardforge.data.LibraryRepository
import com.cardforge.data.duelReadyDecks
import com.cardforge.game.CpuCardPrint
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingHolder
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.CpuTrainingSummary
import com.cardforge.learn.DepthNames
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingProgress
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.TrainingTexts
import com.cardforge.learn.TrainingTotals
import com.cardforge.learn.UseChoice
import com.cardforge.model.Library
import com.cardforge.ui.AppHidden
import com.cardforge.ui.AppRoot
import com.cardforge.ui.CpuTrainingContent
import com.cardforge.ui.CpuTrainingScreen
import com.cardforge.ui.DuelSetupScreen
import com.cardforge.ui.HelpCpu
import com.cardforge.ui.HelpScreen
import com.cardforge.ui.HelpTopic
import com.cardforge.ui.SettingsSheet
import com.cardforge.ui.TrainScreenModel
import com.cardforge.ui.TrainWords
import com.cardforge.ui.duelCpuLine
import com.cardforge.ui.duelCpu
import com.cardforge.ui.trainScreenModel
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 「CPUを鍛える」の画面、設定の「CPU の読み」、デュエルの準備の1行、遊び方の「CPU と対戦する」の場面。
 *
 * 鍛えている間・終わったあとの絵は、作った進み具合（[TrainingProgress]）と作った記録から、画面と同じ読み替え
 * （[trainScreenModel]）で組む。本当に鍛える場面は train-flow だけ（スターターのデッキで数秒）。train-scroll・train-press・
 * train-help-over は、本物の画面を、すぐ終わる作った対戦（[fakeHolder]）で動かす。
 *
 * どの場面も、400×860・文字 1.0 倍と、360×640・文字 1.3 倍で撮る（train-scroll・train-states は [smallSizes] など）。
 */
object TrainScenes {

    private class Size(val key: String, val w: Int, val h: Int, val fs: Float)

    private val sizes = listOf(Size("400x860-1.0", 400, 860, 1f), Size("360x640-1.3", 360, 640, 1.3f))

    /** 送らないと入りきらない大きさ（始めたとき・終わったときに、いちばん上へ戻るかを見る）。 */
    private val smallSizes = listOf(Size("360x640-1.0", 360, 640, 1f), Size("360x640-1.3", 360, 640, 1.3f), Size("393x780-1.0", 393, 780, 1f))

    private val zone: ZoneId = ZoneId.of("Asia/Tokyo")
    private val trainedAt: Long = ZonedDateTime.of(2026, 12, 24, 21, 5, 0, 0, zone).toInstant().toEpochMilli()
    private val now: Long = ZonedDateTime.of(2026, 12, 25, 14, 30, 0, 0, zone).toInstant().toEpochMilli()

    private fun note(text: String) = println("CHECK $text")

    /** 16 局の組を [groups] 個（組ごとの勝ちは [wins]）。判定の番号は 1。 */
    private fun tally(groups: Int, wins: (Int) -> Int): CheckTally {
        var t = CheckTally()
        for (g in 0 until groups) t = t.plusGroup(wins(g), 16, 16)
        return t.lookedAt(1)
    }

    private val stronger = tally(25) { if (it % 2 == 0) 9 else 10 }
    private val same = tally(25) { if (it % 2 == 0) 7 else 9 }
    private val weaker = tally(25) { if (it % 2 == 0) 6 else 7 }

    private fun model(library: Library, cards: Int): TrainedModel = TrainedModel(
        cards = library.cards.filter { !it.isToken }.take(cards).mapIndexed { i, c ->
            TrainedCard(c.id, CpuCardPrint.of(c), field = 40.0 + i, hand = 10.0)
        },
        games = 1600
    )

    private fun checked(library: Library, t: CheckTally, cards: Int = 12, depth: String = DepthNames.OFF): CheckedModel =
        CheckedModel(model(library, cards), depth, t, t.verdict(), trainedAt)

    private fun file(play: CheckedModel?, candidate: CheckedModel? = null, games: Int = 1600, sessions: Int = 3) = CpuTrainingFile(
        play = play, candidate = candidate,
        totals = TrainingTotals(games = games, sessions = sessions, firstAt = trainedAt, lastAt = trainedAt, gamesPerMinute = 480.0),
        // 判定を1つ出したファイル（確かめの数の判定の番号と合わせる。合わないファイルは、読むときに断られる）。
        looks = 1
    )

    private fun screenModel(
        summary: CpuTrainingSummary, progress: TrainingProgress?, running: Boolean, mine: Boolean = true, hidden: Boolean = false,
        minutes: Int = 15, reading: CpuReading = CpuReading.NORMAL
    ): TrainScreenModel =
        // open：回が無い（progress が null）のは、終わるところを見ないままアプリが止められたあとの絵。
        trainScreenModel(summary, reading, progress, running, mine, running || progress == null, hidden, null, minutes, now, zone)

    /** いちばん下まで、ゆっくり送りながら撮る（[label]-0, -1, …）。送っても変わらなくなったらやめる。 */
    private fun Scene.shootDown(label: String, max: Int = 5) {
        shot("$label-0")
        var last = dumpPlaces()
        for (i in 1..max) {
            swipe(wDp / 2f, hDp * 0.62f, wDp / 2f, hDp * 0.25f, ms = 500)
            advance(1200)
            val next = dumpPlaces()
            if (next == last) return
            last = next
            shot("$label-$i")
        }
    }

    /** いちばん上まで戻す（前の絵で送った分）。 */
    private fun Scene.toTop() {
        repeat(5) { swipe(wDp / 2f, hDp * 0.3f, wDp / 2f, hDp * 0.75f, ms = 300) }
        advance(1200)
    }

    /** 1つを選ぶチップ（時間・読み）の、指で押せる場所の高さ（dp）。見た目は 36〜40dp でも、押せる場所は 48dp ある。 */
    private fun Scene.chipTouchHeights(vararg labels: String): List<Int> =
        labels.map { (node(it).fetchSemanticsNode().touchBoundsInRoot.height / density).toInt() }

    /**
     * チップ [labels] が、どれも画面の幅の中に全部見えていて（左右の余白 [inset] dp の内側）、互いに重ならず、文字が切れていないか
     * （チップの中の文字の幅が、文字の本来の幅と同じ）。違えば、どのチップがどこにあるかを返す。
     */
    private fun Scene.chipsInside(labels: List<String>, inset: Float = 16f): String {
        val boxes = labels.map { node(it).fetchSemanticsNode().boundsInWindow }
        val px = density
        val inside = boxes.all { it.left >= inset * px - 0.5f && it.right <= (wDp - inset) * px + 0.5f && it.top >= 0f && it.bottom <= hDp * px + 0.5f }
        val apart = boxes.indices.all { i -> boxes.indices.all { j -> i == j || !boxes[i].overlaps(boxes[j]) } }
        val whole = labels.all { node(it).fetchSemanticsNode().let { n -> n.boundsInWindow.width >= n.size.width - 0.5f } }
        val rows = boxes.map { (it.top / px).toInt() }.distinct().size
        val where = boxes.joinToString(" ") { "[%.0f..%.0f x %.0f..%.0f]".format(it.left / px, it.right / px, it.top / px, it.bottom / px) }
        return "${inside && apart && whole} (rows $rows) $where"
    }

    /** 見えている文字の位置（送ったかどうかを比べるため）。 */
    private fun Scene.dumpPlaces(): String = buildString {
        for (text in listOf("いまの状態", "鍛える時間", "鍛えています", RESULT, "CPUを鍛えるとは", "いまは鍛えられません")) {
            if (exists(text)) append(text).append('@').append(node(text).fetchSemanticsNode().positionInWindow.y.toInt()).append(' ')
        }
    }

    /** その文字の要素が、画面の中に全部見えているか。 */
    private fun Scene.onScreen(text: String): Boolean {
        if (!exists(text)) return false
        val n = node(text).fetchSemanticsNode()
        val bounds = n.boundsInWindow
        return bounds.height >= n.size.height - 0.5f && bounds.top >= 0f && bounds.bottom <= hDp * density
    }

    /** 本当の時間を少しずつ待ちながら、[done] になるまで画面を進める（画面の外の糸で鍛えている回を待つ）。 */
    private fun Scene.waitFor(what: String, maxMillis: Long = 40_000, done: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + maxMillis
        while (System.currentTimeMillis() < end) {
            advance(32)
            if (done()) return true
            Thread.sleep(40)
        }
        println("CHECK waited too long for: $what")
        return false
    }

    /** 終わった回の結果の箱の題。 */
    private const val RESULT = "今回の結果"

    /** 下のボタンは、「始める」と「止める」で入れ替わった直後の押しを受けない。受けるようになるまで待つ。 */
    private fun Scene.settle() = advance(700)

    // ---- 本物の画面を、作った対戦で動かす -----------------------------------------------------------------------

    private val quickSettings = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    /** 確かめだけを、この組の数で打つ（null なら、鍛えてから時間いっぱい確かめる）。 */
    @Volatile private var onlyCheckGroups: Int? = null

    /** true の間、作った対戦は終わらない（機械の速さに関わらず、確かめの途中のところで画面を触れるように）。 */
    @Volatile private var holdGames = false

    /** 作った回の長さ（ミリ秒）。 */
    @Volatile private var quickMillis = 6000L

    private val requests = java.util.Collections.synchronizedList(ArrayList<TrainingRequest>())

    /**
     * すぐ終わる作った対戦で鍛える係を、[repo] に入れる。確かめでは、鍛えた CPU がいつも勝つ。時間は [quickMillis]（画面で選んだ
     * 分ではない。頼まれた分は [requests] に残す）。[recordFirst] なら、何かを覚えた途中の記録を先に置く（すぐ確かめに進む）。
     */
    private fun fakeHolder(repo: LibraryRepository, recordFirst: Boolean = true): CpuTrainingHolder {
        val runner = DuelRunner { _, spec, guard ->
            guard()
            Thread.sleep(2)
            while (holdGames) {
                guard()
                Thread.sleep(5)
            }
            val trainedSeat = when {
                spec.seat0.cards.isNotEmpty() && spec.seat1.cards.isEmpty() -> 0
                spec.seat1.cards.isNotEmpty() && spec.seat0.cards.isEmpty() -> 1
                else -> (spec.seed % 2).toInt()
            }
            if (trainedSeat == 0) GameOutcome.SEAT0 else GameOutcome.SEAT1
        }
        val holder = CpuTrainingHolder(File(filesDirOf(), "cpu-training"), { repo.library }) { l, store, request ->
            requests += request
            // 確かめは、頼まれた読み（設定の段の組み立て）のまま（d2 で、頼みが深さから読みの組み立てに替わった）。
            val quick = onlyCheckGroups?.let { TrainingRequest(600_000, request.checkReading, 0, it, true) }
                ?: TrainingRequest(quickMillis, request.checkReading)
            CpuTrainingSession(l, store, quick, 2, quickSettings, runner, TrainingClock.SYSTEM, GameLimits())
        }
        LibraryRepository::class.java.getDeclaredField("training\$delegate").apply { isAccessible = true }.set(repo, lazyOf(holder))
        check(repo.training === holder)
        if (recordFirst) {
            val core = TrainingCore(repo.library, repo.library.duelReadyDecks(), null, quickSettings)
            val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 else 0.0 }
            holder.store.update {
                it.copy(
                    trainer = core.snapshot.copy(current = x, champion = x, games = 100),
                    totals = TrainingTotals(games = 100, sessions = 1, firstAt = trainedAt, lastAt = trainedAt)
                )
            }
        }
        return holder
    }

    /** 係の保存先を、書くと落ちるもの（空きの無い端末）に差し替える。[full] が false なら、書けるものに戻す。 */
    private fun fillDisk(holder: CpuTrainingHolder, full: Boolean) {
        val store = if (full) CpuTrainingStore(holder.store.dir) { _, _ -> throw java.io.IOException("No space left on device") }
        else CpuTrainingStore(holder.store.dir)
        CpuTrainingHolder::class.java.getDeclaredField("store").apply { isAccessible = true }.set(holder, store)
    }

    /** いちばん下まで送る。 */
    private fun Scene.toBottom() {
        repeat(8) { swipe(wDp / 2f, hDp * 0.62f, wDp / 2f, hDp * 0.2f, ms = 300) }
        advance(1200)
    }

    /** 作った状態の一覧（名前と、画面に出すもの）。 */
    private fun states(lib: Library): List<Pair<String, TrainScreenModel>> {
        fun f(play: CheckedModel?, newer: CheckedModel? = null, games: Int = 1600, sessions: Int = 3, speed: Double = 90.0, use: Boolean? = null) =
            file(play, newer, games, sessions).let {
                it.copy(use = use?.let { on -> UseChoice(on, play!!.model.key) }, totals = it.totals.copy(gamesPerMinute = speed))
            }
        fun sm(
            f: CpuTrainingFile, p: TrainingProgress?, running: Boolean = false, hidden: Boolean = false, reading: CpuReading = CpuReading.NORMAL,
            open: Boolean = running, minutes: Int = 15, l: Library = lib, usedBefore: Boolean = false, trouble: String? = null
        ) = trainScreenModel(CpuTraining.summary(l, f, if (f == CpuTrainingFile()) 0 else 7000), reading, p, running, p != null, open, hidden, null, minutes, now, zone, usedBefore, trouble)
        fun done(result: CheckedModel?, games: Int = 1104, check: Int = 320, total: Int = 1600) = TrainingProgress(
            phase = TrainingPhase.FINISHED, budgetMillis = 900_000, elapsedMillis = 900_000, games = games, trainingGames = games - check,
            checkGames = check, totalGames = total, result = result, workers = 3
        )
        val strong = checked(lib, stronger)
        val few = checked(lib, tally(4) { 9 }.copy(looks = 0))
        val newerWeak = checked(lib, weaker, cards = 14)
        val newerSame = checked(lib, same, cards = 14)
        val newerFew = checked(lib, tally(4) { 9 }.copy(looks = 0), cards = 14)
        val draws = checked(lib, (1..12).fold(CheckTally()) { t, _ -> t.plusGroup(0, 0, 16) })
        val allEdited = lib.copy(cards = lib.cards.map { it.copy(atk = it.atk + 100, level = 1) })
        val threeEdited = lib.copy(cards = lib.cards.mapIndexed { i, c -> if (i < 3) c.copy(atk = c.atk + 100, level = 1) else c })
        val run = TrainingProgress(
            phase = TrainingPhase.TRAINING, budgetMillis = 900_000, elapsedMillis = 190_000, leftMillis = 710_000,
            games = 320, trainingGames = 320, totalGames = 320, workers = 3
        )
        val checking = run.copy(phase = TrainingPhase.CHECKING, elapsedMillis = 740_000, leftMillis = 160_000, games = 1104, trainingGames = 896, checkGames = 208, totalGames = 896)
        return listOf(
            "01-untrained" to sm(CpuTrainingFile(), null),
            "02-first-run" to sm(CpuTrainingFile(), run, running = true),
            "03-checking" to sm(f(strong), checking, running = true),
            "04-stronger" to sm(f(strong), done(strong)),
            "05-no-clear-difference" to sm(f(checked(lib, same)), done(checked(lib, same))),
            "06-weaker" to sm(f(checked(lib, weaker)), done(checked(lib, weaker))),
            "07-too-few" to sm(f(few, games = 480, sessions = 1), done(few, 544, 64, 480)),
            "08-draws" to sm(f(draws), done(draws, 700, 192)),
            "09-nothing-learned" to sm(f(null, games = 96, sessions = 1), done(null, 96, 0, 96)),
            "10-nothing-learned-slow" to sm(f(null, games = 40, sessions = 1, speed = 3.2), done(null, 40, 0, 40)),
            "11-newer-weaker" to sm(f(strong, newerWeak, games = 3200, sessions = 5), done(newerWeak, total = 3200), usedBefore = true),
            "12-newer-same-switch-off" to sm(f(strong, newerSame, games = 3200, sessions = 5, use = false), done(newerSame, total = 3200)),
            "13-reopened-newer-weaker" to sm(f(strong, newerWeak, games = 3200, sessions = 5), null),
            "14-reopened-newer-few-switch-off" to sm(f(strong, newerFew, games = 3200, sessions = 5, use = false), null),
            "15-dropped" to sm(f(few, games = 1700, sessions = 4), done(few, 544, 64, 1700), usedBefore = true),
            "16-same-switched-on" to sm(f(checked(lib, same), use = true), null),
            "17-three-edited" to sm(f(strong), null, l = threeEdited),
            "18-all-edited" to sm(f(strong), null, l = allEdited),
            "19-other-reading" to sm(f(strong), null, reading = CpuReading.BATTLE),
            "20-disk-full" to sm(f(strong), null, trouble = TrainWords.USE_NOT_SAVED),
            "21-stopped-in-check-hidden" to sm(
                f(strong, games = 2900, sessions = 4),
                run.copy(phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED_WHILE_CHECKING, games = 1400, trainingGames = 1300, checkGames = 96),
                hidden = true
            ),
            "22-interrupted" to sm(f(null, games = 208, sessions = 1), null, open = true),
            "23-voids" to sm(
                f(null, games = 60, sessions = 1),
                run.copy(phase = TrainingPhase.FAILED, reason = TrainingTexts.tooManyVoids(60, 14), games = 60, trainingGames = 60)
            ),
            "24-slow-cards" to sm(f(null, games = 40, sessions = 1, speed = 3.2), null, minutes = 60),
            "25-short-time" to sm(f(null, games = 100, sessions = 1, speed = 20.0), null, minutes = 5),
            // 版 1.2 の「攻撃を先まで読む」（"BATTLE"）で確かめた記録：いまのどの段の読みでもない。
            "26-old-reading" to sm(f(checked(lib, stronger, depth = DepthNames.BATTLE)), null)
        )
    }

    private fun filesDirOf(): File = File(System.getProperty("cardforge.files"))

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // まだ鍛えていない（本物の画面）。始めるボタンが、送らなくても最初の画面にあること。
        "train-idle" to {
            for (size in sizes) {
                val repo = freshRepository()
                sceneAt("train-idle-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CpuTrainingScreen(repo, {}, {}) }
                }) {
                    advance(300)
                    note("train-idle-${size.key} start button on the first screen: ${onScreen("鍛える（15分）")}")
                    note("train-idle-${size.key} no five minutes before the first training: ${dumpTexts().none { it == "5分" }}")
                    note("train-idle-${size.key} nothing written by opening the screen: ${!File(filesDirOf(), "cpu-training").exists()}")
                    shootDown("0")
                    dumpClickables("end")
                    tap("30分"); advance(200)
                    note("train-idle-${size.key} each time chip can be pressed over 48dp: ${chipTouchHeights("15分", "30分", "60分")}")
                    note("train-idle-${size.key} the button follows the chosen time: ${exists("鍛える（30分）")}")
                    shot("1-thirty")
                }
            }
        },

        // 鍛えている間（作った進み具合）：覚えているところと、確かめているところ。
        "train-running" to {
            for (size in sizes) {
                val repo = freshRepository()
                val lib = repo.library
                val summary = CpuTraining.summary(lib, file(checked(lib, same), games = 960, sessions = 2), 7000)
                val training = TrainingProgress(
                    phase = TrainingPhase.TRAINING, budgetMillis = 900_000, elapsedMillis = 190_000, leftMillis = 710_000,
                    games = 320, trainingGames = 320, totalGames = 1280, workers = 3
                )
                val checking = training.copy(
                    phase = TrainingPhase.CHECKING, elapsedMillis = 720_000, leftMillis = 180_000,
                    games = 1104, trainingGames = 896, checkGames = 208, checkGroups = 13, totalGames = 1856
                )
                val oneDeck = training.copy(reason = TrainingTexts.ONE_DECK, elapsedMillis = 5_000, leftMillis = 895_000, games = 16, trainingGames = 16, totalGames = 976)
                var model by mutableStateOf(screenModel(summary, training, running = true))
                var stops = 0
                sceneAt("train-running-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CpuTrainingContent(model, {}, {}, {}, { stops++ }, {}, {}) }
                }) {
                    advance(300)
                    note("train-running-${size.key} stop button on the first screen: ${onScreen(TrainWords.STOP)}")
                    shootDown("0-training")
                    dumpClickables("training")
                    tapNow(TrainWords.STOP)
                    note("train-running-${size.key} the stop button calls stop: ${stops == 1}")
                    ui { model = screenModel(summary, checking, running = true) }
                    advance(300)
                    toTop()
                    // 勝ち負けが出ているのは、前の回までの記録（いまの状態の箱）だけ。確かめている途中の数は出ない。
                    val wins = dumpTexts().filter { Regex("[0-9] ?[勝敗]").containsMatchIn(it) }
                    note("train-running-${size.key} no wins or losses of the running check: ${wins == listOf("学ぶ前の CPU に 199勝 201敗")} $wins")
                    shootDown("1-checking")
                    ui { model = screenModel(summary, oneDeck, running = true) }
                    advance(300)
                    toTop()
                    shot("2-one-deck-just-started")
                }
            }
        },

        // 終わった回：3つの判定（強くなった・変わらなかった・弱くなった）。
        "train-finished" to {
            for (size in sizes) {
                val repo = freshRepository()
                val lib = repo.library
                fun done(result: CheckedModel?) = TrainingProgress(
                    phase = TrainingPhase.FINISHED, budgetMillis = 900_000, elapsedMillis = 900_000, leftMillis = 0,
                    games = 1104, trainingGames = 784, checkGames = 320, totalGames = 1600, result = result, workers = 3
                )
                val cases = listOf("stronger" to stronger, "same" to same, "weaker" to weaker).map { (name, t) ->
                    val c = checked(lib, t)
                    name to screenModel(CpuTraining.summary(lib, file(c), 7000), done(c), running = false)
                }
                var model by mutableStateOf(cases.first().second)
                sceneAt("train-finished-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CpuTrainingContent(model, {}, {}, {}, {}, {}, {}) }
                }) {
                    for ((i, case) in cases.withIndex()) {
                        ui { model = case.second }
                        advance(400)
                        // 前の判定で送った分を戻す。
                        toTop()
                        note("train-finished-${size.key} ${case.first}: verdict ${exists(case.second.outcome!!.headline)} record ${exists(case.second.outcome!!.record!!)} next start on the first screen ${onScreen("続きを鍛える（15分）")}")
                        shootDown("$i-${case.first}")
                    }
                    dumpClickables("weaker-end")
                }
            }
        },

        // 終わり方のほかの形：確かめの途中で裏へ回って止まった回、何も覚えなかった回、確かめ中の新しい CPU、アプリごと止められたあと。
        "train-stopped" to {
            for (size in sizes) {
                val repo = freshRepository()
                val lib = repo.library
                val strongModel = checked(lib, stronger)
                val newer = CheckedModel(model(lib, 14), DepthNames.OFF, same, same.verdict(), trainedAt)
                val hiddenStop = TrainingProgress(
                    phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED_WHILE_CHECKING, budgetMillis = 1_800_000,
                    elapsedMillis = 1_400_000, games = 1400, trainingGames = 1300, checkGames = 96, checkGroups = 6, totalGames = 2900
                )
                val nothing = TrainingProgress(phase = TrainingPhase.FINISHED, budgetMillis = 900_000, elapsedMillis = 900_000, games = 96, trainingGames = 96, totalGames = 96)
                val cases = listOf(
                    "hidden-in-check" to screenModel(CpuTraining.summary(lib, file(strongModel, games = 2900, sessions = 4), 7000), hiddenStop, running = false, hidden = true),
                    "nothing-learned" to screenModel(CpuTraining.summary(lib, file(null, games = 96, sessions = 1), 3000), nothing, running = false),
                    "candidate" to screenModel(
                        CpuTraining.summary(lib, file(strongModel, candidate = newer, games = 3200, sessions = 5), 9000),
                        nothing.copy(games = 1104, trainingGames = 784, checkGames = 320, totalGames = 3200, result = newer), running = false,
                        reading = CpuReading.BATTLE
                    ),
                    "interrupted" to screenModel(CpuTraining.summary(lib, file(null, games = 208, sessions = 1), 3000), null, running = false)
                )
                var model by mutableStateOf(cases.first().second)
                sceneAt("train-stopped-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CpuTrainingContent(model, {}, {}, {}, {}, {}, {}) }
                }) {
                    for ((i, case) in cases.withIndex()) {
                        ui { model = case.second }
                        advance(400)
                        toTop()
                        shootDown("$i-${case.first}")
                    }
                    note("train-stopped-${size.key} interrupted notice: ${exists(TrainWords.INTERRUPTED)}")
                }
            }
        },

        // 鍛えられないとき（本物の画面）：使えるデッキが無い、鍛えた記録が壊れている。
        "train-refusal" to {
            for (size in sizes) {
                // 使えるデッキが無い（5枚しか入っていない）。
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                repo.upsertDeck(deck.copy(cardIds = deck.cardIds.take(5)))
                var opened = 0
                sceneAt("train-refusal-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CpuTrainingScreen(repo, {}, { opened++ }) }
                }) {
                    advance(300)
                    shootDown("0-no-deck")
                    note("train-refusal-${size.key} no start button without a deck: ${!exists("鍛える（15分）")}")
                    tap("デッキの一覧を開く"); advance(200)
                    note("train-refusal-${size.key} the way to the decks: ${opened == 1}")
                    dumpClickables("no-deck")
                }

                // 鍛えた記録のファイルが壊れている：理由と、「学習を消す」。消せば、また鍛えられる。
                val repo2 = freshRepository()
                val dir = File(filesDirOf(), "cpu-training").apply { mkdirs() }
                File(dir, "cpu-training.json").writeText("{ これは壊れたファイル")
                sceneAt("train-refusal-file-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo2) { CpuTrainingScreen(repo2, {}, {}) }
                }) {
                    advance(300)
                    shootDown("0-damaged")
                    note("train-refusal-file-${size.key} says the screen's own button name: ${dumpTexts().any { "「学習を消す」で消すと、また鍛えられます" in it }}")
                    // 理由の箱の中の「学習を消す」（いつもの確かめが出る）。
                    tap(TrainWords.FORGET); advance(400)
                    shot("1-confirm")
                    tapNow(TrainWords.FORGET_CONFIRM)
                    waitFor("forgotten") { exists("鍛える（15分）") }
                    advance(500)
                    shot("2-forgotten")
                    note("train-refusal-file-${size.key} after deleting it can train again: ${exists("鍛える（15分）")} file gone: ${!File(dir, "cpu-training.json").exists()}")
                }

                // 両方：使えるデッキが無く、記録も壊れている。上の箱はデッキの話、記録の理由は「いまの状態」で読める。
                val repo3 = freshRepository()
                val deck3 = repo3.library.decks.first()
                repo3.upsertDeck(deck3.copy(cardIds = deck3.cardIds.take(5)))
                File(filesDirOf(), "cpu-training").apply { mkdirs() }.resolve("cpu-training.json").writeText("{ これは壊れたファイル")
                sceneAt("train-refusal-both-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo3) { CpuTrainingScreen(repo3, {}, {}) }
                }) {
                    advance(300)
                    shootDown("0-no-deck-and-damaged")
                    note("train-refusal-both-${size.key} the deck reason and the record reason are both readable: ${dumpTexts().any { it.startsWith("鍛えるには、デュエルに使えるデッキが") } && dumpTexts().any { "「学習を消す」で消すと、また鍛えられます" in it }}")
                }
            }
        },

        // 設定の「CPU の読み」：3つの段のチップ（はやい・ふつう・じっくり）。選ぶと保存され、説明は段ごとに何を読むかだけ。
        // 文字 2.0 倍でも見る（チップが1行に入りきらなければ、折り返して下の行へ。切れないこと）。
        "train-settings" to {
            for (size in sizes + Size("360x640-2.0", 360, 640, 2f)) {
                val repo = freshRepository()
                sceneAt("train-settings-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { SettingsSheet(repo) {} }
                }) {
                    val key = "train-settings-${size.key}"
                    val labels = CpuReading.entries.map { it.label }
                    advance(600)
                    // 3つのチップが画面に入るまで、一覧を少しずつ送る（チップは下から入ってくるので、入ったところでは、その上の説明も
                    // 入っている：入りきらないのは、文字 2.0 倍の小さな画面だけ）。
                    repeat(12) {
                        if (!labels.all { onScreen(it) }) {
                            swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.55f, ms = 500)
                            advance(1200)
                        }
                    }
                    shot("0-row")
                    val together = onScreen(TrainWords.READING_NOTE)
                    note("$key default is normal: ${repo.settings.cpuReading == CpuReading.NORMAL}")
                    dumpClickables("row")
                    note("$key three reading chips in the settings' order: ${labels == listOf("はやい", "ふつう", "じっくり") && labels.all { exists(it) }}")
                    note("$key each of the three reading chips can be pressed over 48dp: ${chipTouchHeights(*labels.toTypedArray()).let { h -> h.all { it >= 48 } to h }}")
                    note("$key the three chips fit across the sheet without clipping: ${chipsInside(labels)}")
                    tapNow(CpuReading.BATTLE.label); advance(300)
                    shot("1-battle")
                    note("$key choosing stores the setting: ${repo.settings.cpuReading == CpuReading.BATTLE}")
                    tapNow(CpuReading.FAST.label); advance(300)
                    shot("2-fast")
                    note("$key the fast level can be chosen: ${repo.settings.cpuReading == CpuReading.FAST}")
                    tapNow(CpuReading.NORMAL.label); advance(300)
                    note("$key and back: ${repo.settings.cpuReading == CpuReading.NORMAL}")
                    // 題の下の説明は、切れずに全部読める（チップと一度に入らないときは、説明だけを画面に入れて見る）。
                    repeat(6) {
                        if (!onScreen(TrainWords.READING_NOTE)) {
                            swipe(wDp / 2f, hDp * 0.45f, wDp / 2f, hDp * 0.6f, ms = 500)
                            advance(1200)
                        }
                    }
                    note("$key the note under the title can be read whole: ${onScreen(TrainWords.READING_NOTE)} (on one screen with the chips: $together)")
                    if (!together) shot("3-note")
                }
            }
        },

        // デュエルの準備の1行：どの CPU が相手をするか（AI との対戦のときだけ）。
        "train-setup" to {
            for (size in sizes) {
                val repo = freshRepository()
                sceneAt("train-setup-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { DuelSetupScreen(repo, {}, {}) }
                }) {
                    advance(300)
                    shot("0-default")
                    note("train-setup-${size.key} nothing is said by default: ${!exists("相手の AI：")}")
                    // 設定を替え、強いと出た CPU の記録を置く。
                    ui { repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) } }
                    advance(300)
                    shot("1-battle")
                    note("train-setup-${size.key} the reading alone: ${exists("相手の AI：読み「じっくり」")} no trained CPU named: ${dumpTexts().none { "鍛えた CPU" in it }}")
                    ui {
                        repo.training.store.update { file(checked(repo.library, stronger)) }
                        repo.training.clearUseChoice()
                    }
                    advance(300)
                    shot("2-battle-trained")
                    note("train-setup-${size.key} reading and trained CPU: ${exists("相手の AI：鍛えた CPU・読み「じっくり」")} tuning cards ${repo.duelCpu().tuning.cards.size}")
                    ui { repo.training.setUse(false) }
                    advance(300)
                    note("train-setup-${size.key} switched off: ${exists("相手の AI：学ぶ前の CPU・読み「じっくり」")}")
                    ui { repo.updateSettings { it.copy(cpuReading = CpuReading.FAST) } }
                    advance(300)
                    shot("2-fast-untrained")
                    note("train-setup-${size.key} the fast level, switched off: ${exists("相手の AI：学ぶ前の CPU・読み「はやい」")} line whole on the screen ${onScreen("相手の AI：学ぶ前の CPU・読み「はやい」")}")
                    tap("2人で交代（同じ端末）"); advance(300)
                    shot("3-two-players")
                    note("train-setup-${size.key} no line for two players: ${!exists("相手の AI：")}")
                }
            }
        },

        // ホームの入口と、遊び方の「CPU と対戦する」。
        "train-home-help" to {
            for (size in sizes) {
                val repo = freshRepository()
                sceneAt("train-home-${size.key}", size.w, size.h, size.fs, content = { SoundScenes.WithFeedback(repo) { AppRoot(repo) } }) {
                    advance(300)
                    shot("0-home")
                    swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.2f, ms = 500); advance(1200)
                    shot("1-home-end")
                    tap(TrainWords.TITLE); advance(500)
                    shot("2-opened")
                    note("train-home-${size.key} the row opens the screen: ${exists("CPUを鍛えるとは")}")
                    note("train-home-${size.key} back with nothing running leaves at once: ${BackPresses.press()}")
                    advance(500)
                    note("train-home-${size.key} home again: ${exists("デュエルを始める")}")
                }
                sceneAt("train-help-${size.key}", size.w, size.h, size.fs, content = { HelpScreen(HelpTopic.RULES) {} }) {
                    advance(600)
                    // 章のいちばん下が「CPU と対戦する」。下まで送る。
                    repeat(40) {
                        swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.3f, ms = 300)
                    }
                    advance(1500)
                    shot("0-cpu-block")
                    // 「CPU と対戦する」の「CPU の読み」の文が、どれも出ている（太字の印「**」は、画面では印にならない）。
                    val reading = listOf(
                        HelpCpu.READING_WHERE, HelpCpu.READING_FAST, HelpCpu.READING_NORMAL, HelpCpu.READING_DEEP,
                        HelpCpu.READING_EFFECT, HelpCpu.READING_LIMIT, HelpCpu.WIN_NOW
                    ).map { it.replace("**", "") }
                    note("train-help-${size.key} every reading sentence of the CPU block is shown: ${reading.all { exists(it) }} ${reading.filter { !exists(it) }.map { it.take(16) }}")
                    // 項目の頭（「CPU と対戦する」）が見えるまで、上へ少しずつ戻しながら撮る（項目の全部の文を、どこかの絵で読めるように）。
                    var up = 1
                    while (up <= 8 && !onScreen("CPU と対戦する")) {
                        swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.75f, ms = 500); advance(1200)
                        shot("$up-cpu-block-up")
                        up++
                    }
                    note("train-help-${size.key} the head of the CPU block is reached going up: ${onScreen("CPU と対戦する")} after ${up - 1} pictures")
                }
            }
        },

        // 作った状態を1つずつ、背の高い画面に全部入れて撮る（言葉と並びを読むため）。
        "train-states" to {
            for ((key, fs, h) in listOf(Triple("360-1.0", 1f, 1500), Triple("360-1.3", 1.3f, 2100))) {
                val repo = freshRepository()
                val cases = states(repo.library)
                var model by mutableStateOf(cases.first().second)
                sceneAt("train-states-$key", 360, h, fs, content = {
                    SoundScenes.WithFeedback(repo) { androidx.compose.runtime.key(model) { CpuTrainingContent(model, {}, {}, {}, {}, {}, {}, {}) } }
                }) {
                    for ((name, m) in cases) {
                        ui { model = m }
                        advance(400)
                        shot(name)
                    }
                }
            }
        },

        // 頁の下まで送って時間を選び、始める。始めたとき・終わったとき・止めたとき・アプリごと止められたあとに、
        // いちばん上（進み具合・結果・知らせ）が画面にあること。
        "train-scroll" to {
            for (size in smallSizes) {
                val key = "train-scroll-${size.key}"
                val repo = freshRepository()
                quickMillis = 20_000
                onlyCheckGroups = null
                val holder = fakeHolder(repo)
                sceneAt(key, size.w, size.h, size.fs, content = { SoundScenes.WithFeedback(repo) { AppRoot(repo) } }) {
                    tap(TrainWords.TITLE); advance(500)
                    toBottom()
                    tapNow("30分"); advance(300)
                    shot("0-chosen")
                    val before = holder.session.value
                    tapNow("続きを鍛える（30分）")
                    waitFor("running") { exists("鍛えています") }
                    advance(200)
                    shot("1-started")
                    note("$key after starting from the bottom: title ${onScreen("鍛えています")} time left ${onScreen("残り ")}")
                    note("$key asked for 30 minutes: ${requests.last().minutes == 30}")
                    // 頁は、進み具合についてくる（覚える → 確かめる）。
                    note("$key the page follows the session: ${waitFor("checking") { exists("確かめています") }}")
                    toBottom()
                    waitFor("finished") { holder.session.value !== before && !holder.running.value && exists(RESULT) }
                    advance(200)
                    shot("2-finished")
                    note("$key finished while scrolled down: title ${onScreen(RESULT)} verdict ${onScreen("強くなりました")}")
                    // もう一度、下から始めて、下で止める。
                    toBottom()
                    quickMillis = 60_000
                    val first = holder.session.value
                    tapNow("続きを鍛える（30分）")
                    waitFor("second session") { holder.session.value !== first && exists("鍛えています") }
                    note("$key second start: title ${onScreen("鍛えています")}")
                    toBottom()
                    settle()
                    tapNow(TrainWords.STOP)
                    waitFor("stopped") { !holder.running.value && exists(RESULT) }
                    advance(200)
                    shot("3-stopped")
                    note("$key stopped while scrolled down: title ${onScreen(RESULT)}")
                    // 送ったまま読んでいるだけなら、位置は動かない。
                    toBottom()
                    val place = dumpPlaces()
                    advance(1500)
                    note("$key reading further down is left alone: ${place == dumpPlaces()} $place")
                }
                // 鍛えている途中でアプリごと止められた：下まで送ってあっても、戻ってきたときの知らせが見える。
                val repo2 = freshRepository()
                quickMillis = 60_000
                val lost = fakeHolder(repo2)
                var alive by mutableStateOf(true)
                var registry by mutableStateOf(SaveableStateRegistry(null) { true })
                sceneAt("$key-killed", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo2) {
                        if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { AppRoot(repo2) }
                    }
                }) {
                    tap(TrainWords.TITLE); advance(500)
                    toBottom()
                    tapNow("続きを鍛える（15分）")
                    waitFor("running") { exists("鍛えています") }
                    toBottom()
                    val saved = ui { registry.performSave() }
                    ui { alive = false }
                    advance(64)
                    lost.stop()
                    Thread.sleep(500)
                    fakeHolder(repo2, recordFirst = false)
                    ui { registry = SaveableStateRegistry(saved) { true }; alive = true }
                    advance(400)
                    shot("4-killed")
                    note("$key killed while running: notice ${onScreen(TrainWords.INTERRUPTED)}")
                }
            }
            quickMillis = 6000
        },

        // 下のボタンとスイッチを、あわてて・つもりと違うときに押す：二度押し、終わる間際の「止める」、確かめの途中の「止める」、
        // 読みを替えて確かめ直して使わなくなった回、空きの無い端末のスイッチ。
        "train-press" to {
            for (size in sizes) {
                val key = "train-press-${size.key}"
                val repo = freshRepository()
                quickMillis = 60_000
                onlyCheckGroups = null
                val holder = fakeHolder(repo, recordFirst = false)
                sceneAt(key, size.w, size.h, size.fs, content = { SoundScenes.WithFeedback(repo) { AppRoot(repo) } }) {
                    val y = hDp - 38f
                    tap(TrainWords.TITLE); advance(500)
                    for (gap in listOf(100L, 200L, 300L)) {
                        settle()
                        tapAt(wDp / 2f, y)
                        advance(gap)
                        tapAt(wDp / 2f, y)
                        advance(300)
                        note("$key two presses ${gap + 120} ms apart start and stay running: ${holder.running.value}")
                        settle()
                        tapNow(TrainWords.STOP)
                        waitFor("over") { !holder.running.value && exists(RESULT) }
                    }

                    // 覚えたことのある記録に替えて、確かめまで進める。「止める」は、聞いてから止める。
                    ui { holder.forget() }
                    val h = fakeHolder(repo)
                    ui { BackPresses.press() }; advance(500)
                    tap(TrainWords.TITLE); advance(500)
                    onlyCheckGroups = 40
                    tapNow("続きを鍛える（15分）")
                    waitFor("checking") { exists("確かめています") && (h.session.value?.progress?.value?.checkGames ?: 0) >= 32 }
                    holdGames = true
                    settle()
                    shot("0-checking")
                    tapNow(TrainWords.STOP_CHECK, index = 0); advance(300)
                    shot("1-stop-question")
                    note("$key stop during a check asks: ${exists("確かめの途中です")} still running ${h.running.value}")
                    tapNow("このまま続ける"); advance(300)
                    note("$key going on: ${h.running.value} question gone ${!exists("確かめの途中です")}")
                    tapNow(TrainWords.STOP_CHECK, index = 0); advance(300)
                    holdGames = false
                    waitFor("the end closes the question", 30_000) { !h.running.value && !exists("確かめの途中です") && exists(RESULT) }
                    note("$key the session ended under the question: ${h.session.value?.progress?.value?.phase} result shown ${exists("強くなりました")}")

                    // 終わった直後に、「止める」のつもりで同じ場所を押す：次の回は始まらず、結果は出たまま。
                    val ended = h.session.value
                    tapAt(wDp / 2f, y); advance(200)
                    note("$key a press where stop was, right after the end, starts nothing: ${h.session.value === ended && !h.running.value} result shown ${exists(RESULT)}")

                    // 読みを替えて、少しだけ確かめ直す：使っていた CPU を使わなくなったら、そう言う。
                    note("$key in use before: ${h.summary().inUse}")
                    ui { repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) } }
                    onlyCheckGroups = 4
                    settle()
                    tapNow("続きを鍛える（15分）")
                    waitFor("re-checked") { h.session.value !== ended && !h.running.value && exists(RESULT) }
                    advance(300)
                    shot("2-dropped")
                    note("$key after a short re-check: no longer in use ${!h.summary().inUse} told ${dumpTexts().any { "使うのをやめ、学ぶ前の CPU に戻しました" in it }} setup line ${duelCpuLine(repo.duelCpu(), true)}")
                    onlyCheckGroups = null

                    // 空きの無い端末で、スイッチを入れる：落ちずに、切のまま、そう言う。空いたら、同じ操作で入る。
                    fillDisk(h, full = true)
                    tap(TrainWords.USE_SWITCH, index = 0)
                    waitFor("trouble told") { exists(TrainWords.USE_NOT_SAVED) }
                    advance(300)
                    shot("3-disk-full")
                    note("$key with a full disk: told ${onScreen(TrainWords.USE_NOT_SAVED)} still off ${!h.summary().inUse}")
                    fillDisk(h, full = false)
                    tap(TrainWords.USE_SWITCH, index = 0)
                    waitFor("switched on") { h.summary().inUse && !exists(TrainWords.USE_NOT_SAVED) }
                    advance(300)
                    shot("4-switched-on")
                    note("$key with room again: on ${h.summary().inUse} message gone ${!exists(TrainWords.USE_NOT_SAVED)}")
                }
            }
            quickMillis = 6000
            holdGames = false
        },

        // 鍛えている間に遊び方を開く：「CPU と対戦する」の所から始まり、回は続き、閉じれば元の画面。
        "train-help-over" to {
            for (size in sizes) {
                val key = "train-help-over-${size.key}"
                val repo = freshRepository()
                quickMillis = 60_000
                onlyCheckGroups = null
                val holder = fakeHolder(repo)
                val view = android.view.View()
                sceneAt(key, size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { CompositionLocalProvider(LocalView provides view) { AppRoot(repo) } }
                }) {
                    tap(TrainWords.TITLE); advance(500)
                    tapNow("続きを鍛える（15分）")
                    waitFor("running") { exists("鍛えています") }
                    tapDesc("遊び方（CPU と対戦する）"); advance(600)
                    shot("0-help")
                    note("$key opens at the CPU block: ${onScreen("CPU と対戦する")} chip ${onScreen("CPU")} running ${holder.running.value} kept on ${view.keepScreenOn}")
                    swipe(wDp / 2f, hDp * 0.75f, wDp / 2f, hDp * 0.3f, ms = 500); advance(1200)
                    shot("1-help-further")
                    note("$key back closes only the help: ${BackPresses.press()}"); advance(500)
                    note("$key still running, no question: ${holder.running.value && exists("鍛えています") && !exists("鍛えている途中です")}")
                    tapDesc("遊び方（CPU と対戦する）"); advance(600)
                    ui { AppHidden.fire() }
                    waitFor("stopped under the help") { !holder.running.value }
                    BackPresses.press(); advance(500)
                    note("$key hidden while the help was open: told ${exists(TrainWords.HIDDEN_STOP)} screen released ${!view.keepScreenOn}")
                    shot("2-back")
                }
            }
            quickMillis = 6000
        },

        // 本当に鍛える（スターターのデッキで数秒ずつ）：始める → 進み具合 → 「戻る」で聞かれる → 残る → 裏へ回ると止まる →
        // 戻ってきたら言う → もう一度始めて止める → 消す。鍛えている間だけ、画面を点けたままにする。
        "train-flow" to {
            for (size in sizes) {
                val repo = freshRepository()
                val view = android.view.View()
                val holder = repo.training
                sceneAt("train-flow-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) {
                        CompositionLocalProvider(LocalView provides view) { AppRoot(repo) }
                    }
                }) {
                    val key = "train-flow-${size.key}"
                    tap(TrainWords.TITLE); advance(500)
                    note("$key screen not kept on before training: ${!view.keepScreenOn}")
                    tapNow("鍛える（15分）")
                    waitFor("first games") { (holder.session.value?.progress?.value?.trainingGames ?: 0) >= 32 && exists("鍛えています") }
                    shot("0-running")
                    note("$key running: ${holder.running.value} kept on: ${view.keepScreenOn} stop button: ${onScreen(TrainWords.STOP)}")

                    // 端末の「戻る」：聞かれる。「このまま鍛える」で、鍛えたまま残る。
                    note("$key back is taken by the screen: ${BackPresses.press()}")
                    advance(400)
                    shot("1-leave-question")
                    note("$key asks: ${exists("鍛えている途中です")} and offers both: ${exists("このまま鍛える") && exists("止めて戻る")}")
                    tapNow("このまま鍛える"); advance(300)
                    note("$key stayed and still running: ${holder.running.value && exists("鍛えています")}")

                    // 裏へ回る：止まり、覚えたことは残る。戻ってきたら、そう言う。
                    val before = holder.session.value
                    ui { AppHidden.fire() }
                    waitFor("stopped in the background") { !holder.running.value && exists(RESULT) }
                    shot("2-back-from-background")
                    note("$key hidden stop: phase ${before?.progress?.value?.phase} told ${exists(TrainWords.HIDDEN_STOP)} screen released ${!view.keepScreenOn} games kept ${holder.summary().totalGames}")

                    // 続きを始める：新しい回が、前の続きから。止めるボタンで止める（覚えている間は聞かない）。
                    settle()
                    tapNow("続きを鍛える（15分）")
                    val first = holder.summary().totalGames
                    waitFor("second session") {
                        val s = holder.session.value
                        s !== before && (s?.progress?.value?.trainingGames ?: 0) >= 32 && exists("鍛えています")
                    }
                    note("$key a new session, the same one after waiting: ${holder.session.value !== before} total grows ${holder.session.value?.progress?.value?.totalGames} > $first")
                    settle()
                    tapNow(TrainWords.STOP)
                    note("$key no question while learning: ${!exists("確かめの途中です")}")
                    waitFor("stopped by the button") { !holder.running.value && exists(RESULT) }
                    shot("3-stopped")
                    note("$key stopped: ${holder.session.value?.progress?.value?.phase} says kept ${dumpTexts().any { "ここまでに覚えたことは残っています" in it }} not hidden ${!exists(TrainWords.HIDDEN_STOP)} screen released ${!view.keepScreenOn}")

                    // 鍛えている途中で「止めて戻る」：ホームへ戻り、回は止まる。
                    settle()
                    tapNow("続きを鍛える（15分）")
                    waitFor("third session") { holder.running.value && exists("鍛えています") }
                    note("$key kept on again while the third session runs: ${view.keepScreenOn}")
                    tapDesc("戻る"); advance(400)
                    tapNow("止めて戻る")
                    waitFor("left and stopped") { !holder.running.value && exists("デュエルを始める") }
                    advance(500)
                    shot("4-left")
                    note("$key left to home: ${exists("デュエルを始める")} stopped: ${!holder.running.value} screen released ${!view.keepScreenOn}")

                    // 戻ってきても、前の回の結果は出さない。消す。
                    tap(TrainWords.TITLE); advance(500)
                    note("$key no stale result on return: ${!exists(RESULT)} trained: ${exists("鍛えた対戦")}")
                    shot("5-returned")
                    tap(TrainWords.FORGET); advance(400)
                    shot("6-forget-question")
                    tapNow(TrainWords.FORGET_CONFIRM)
                    waitFor("forgotten") { exists("まだ鍛えていません") }
                    advance(500)
                    shot("7-forgotten")
                    note("$key forgotten: ${exists("まだ鍛えていません")} file gone ${!holder.store.file.exists()}")
                }
            }
        }
    )
}
