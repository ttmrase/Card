package render

import androidx.activity.compose.BackPresses
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import com.cardforge.data.CpuReading
import com.cardforge.data.LibraryRepository
import com.cardforge.game.CpuCardPrint
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingSummary
import com.cardforge.learn.DepthNames
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingProgress
import com.cardforge.learn.TrainingTexts
import com.cardforge.learn.TrainingTotals
import com.cardforge.model.Library
import com.cardforge.ui.AppHidden
import com.cardforge.ui.AppRoot
import com.cardforge.ui.CpuTrainingContent
import com.cardforge.ui.CpuTrainingScreen
import com.cardforge.ui.DuelSetupScreen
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
 * （[trainScreenModel]）で組む。本当に鍛える場面は train-flow だけ（スターターのデッキで数秒）。
 *
 * どの場面も、400×860・文字 1.0 倍と、360×640・文字 1.3 倍で撮る。
 */
object TrainScenes {

    private class Size(val key: String, val w: Int, val h: Int, val fs: Float)

    private val sizes = listOf(Size("400x860-1.0", 400, 860, 1f), Size("360x640-1.3", 360, 640, 1.3f))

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

    private fun checked(library: Library, t: CheckTally, cards: Int = 12): CheckedModel =
        CheckedModel(model(library, cards), DepthNames.OFF, t, t.verdict(), trainedAt)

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

    /** 見えている文字の位置（送ったかどうかを比べるため）。 */
    private fun Scene.dumpPlaces(): String = buildString {
        for (text in listOf("いまの状態", "鍛える時間", "鍛えています", "この回の結果", "CPUを鍛えるとは", "いまは鍛えられません")) {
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
                    note("train-running-${size.key} no wins or losses of the running check: ${wins == listOf("学ぶ前の CPU に 199 勝 201 敗")} $wins")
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
                    tapNow(TrainWords.FORGET_CONFIRM); advance(500)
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

        // 設定の「CPU の読み」。選ぶと保存され、説明は約束しない言い方。
        "train-settings" to {
            for (size in sizes) {
                val repo = freshRepository()
                sceneAt("train-settings-${size.key}", size.w, size.h, size.fs, content = {
                    SoundScenes.WithFeedback(repo) { SettingsSheet(repo) {} }
                }) {
                    advance(600)
                    // 「CPU の読み」の行と説明が画面に入るまで、一覧を送る。
                    repeat(6) {
                        if (!onScreen("ほかのデッキではほとんど変わりません")) {
                            swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.5f, ms = 500)
                            advance(1200)
                        }
                    }
                    shot("0-row")
                    note("train-settings-${size.key} default is normal: ${repo.settings.cpuReading == CpuReading.NORMAL}")
                    dumpClickables("row")
                    note("train-settings-${size.key} each reading chip can be pressed over 48dp: ${chipTouchHeights(CpuReading.NORMAL.label, CpuReading.BATTLE.label)}")
                    tapNow(CpuReading.BATTLE.label); advance(300)
                    shot("1-battle")
                    note("train-settings-${size.key} choosing stores the setting: ${repo.settings.cpuReading == CpuReading.BATTLE}")
                    tapNow(CpuReading.NORMAL.label); advance(300)
                    note("train-settings-${size.key} and back: ${repo.settings.cpuReading == CpuReading.NORMAL}")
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
                    shot("0-normal-untrained")
                    note("train-setup-${size.key} line: ${exists("CPU の読みは「ふつう」、鍛えた CPU は使いません。")}")
                    // 設定を替え、強いと出た CPU の記録を置く。
                    ui {
                        repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) }
                        repo.training.store.update { file(checked(repo.library, stronger)) }
                        repo.training.clearUseChoice()
                    }
                    advance(300)
                    shot("1-battle-trained")
                    note("train-setup-${size.key} line follows setting and record: ${exists(duelCpuLine(repo.duelCpu()))} = ${duelCpuLine(repo.duelCpu())}")
                    tap("2人で交代（同じ端末）"); advance(300)
                    shot("2-two-players")
                    note("train-setup-${size.key} no line for two players: ${!exists("CPU の読みは")}")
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
                    swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.75f, ms = 500); advance(1200)
                    shot("1-cpu-block-up")
                }
            }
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
                    waitFor("stopped in the background") { !holder.running.value && exists("この回の結果") }
                    shot("2-back-from-background")
                    note("$key hidden stop: phase ${before?.progress?.value?.phase} told ${exists(TrainWords.HIDDEN_STOP)} screen released ${!view.keepScreenOn} games kept ${holder.summary().totalGames}")

                    // 続きを始める：新しい回が、前の続きから。止めるボタンで止める。
                    tapNow("続きを鍛える（15分）")
                    val first = holder.summary().totalGames
                    waitFor("second session") {
                        val s = holder.session.value
                        s !== before && (s?.progress?.value?.trainingGames ?: 0) >= 32 && exists("鍛えています")
                    }
                    note("$key a new session, the same one after waiting: ${holder.session.value !== before} total grows ${holder.session.value?.progress?.value?.totalGames} > $first")
                    tapNow(TrainWords.STOP)
                    waitFor("stopped by the button") { !holder.running.value && exists("この回の結果") }
                    shot("3-stopped")
                    note("$key stopped: ${holder.session.value?.progress?.value?.phase} says kept ${dumpTexts().any { "ここまでに覚えたことは残っています" in it }} not hidden ${!exists(TrainWords.HIDDEN_STOP)} screen released ${!view.keepScreenOn}")

                    // 鍛えている途中で「止めて戻る」：ホームへ戻り、回は止まる。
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
                    note("$key no stale result on return: ${!exists("この回の結果")} trained: ${exists("鍛えた対戦")}")
                    shot("5-returned")
                    tap(TrainWords.FORGET); advance(400)
                    shot("6-forget-question")
                    tapNow(TrainWords.FORGET_CONFIRM); advance(500)
                    shot("7-forgotten")
                    note("$key forgotten: ${exists("まだ鍛えていません")} file gone ${!holder.store.file.exists()}")
                }
            }
        }
    )
}
