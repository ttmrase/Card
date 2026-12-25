package com.cardforge.ui

import com.cardforge.data.CpuReading
import com.cardforge.data.DefaultData
import com.cardforge.data.LibraryRepository
import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingHolder
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingSummary
import com.cardforge.learn.DepthNames
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingProgress
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.TrainingTexts
import com.cardforge.learn.TrainingTotals
import com.cardforge.learn.UseChoice
import com.cardforge.model.Library
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 「CPUを鍛える」の画面の言葉と、状態の読み替え（ui/CpuTrainingWords.kt）。画面の部品は使わない。
 *
 * - 3つの判定（強くなった・変わらなかった・弱くなった）と、まだ言えないときの言い方。記録は「学ぶ前の CPU に N 勝 M 敗」。
 * - 鍛えている間の、していることの言い方。確かめの途中の勝ち負けは、どこにも出ない。
 * - 鍛えられない理由ごとの、次にすること。
 * - 画面を離れるときの決まり（鍛えている間は聞く）、裏へ回ったら止めること。
 */
class CpuTrainingWordsTest {

    private val lib: Library = DefaultData.seed()
    private val zone: ZoneId = ZoneId.of("Asia/Tokyo")
    private val trainedAt: Long = ZonedDateTime.of(2026, 12, 24, 9, 5, 0, 0, zone).toInstant().toEpochMilli()
    private val now: Long = ZonedDateTime.of(2026, 12, 25, 14, 30, 0, 0, zone).toInstant().toEpochMilli()

    /** 16 局の組を [groups] 個。組ごとの勝ちは [wins]（全部決着）。判定の番号は 1。 */
    private fun tally(groups: Int, undecidedPerGroup: Int = 0, wins: (Int) -> Int): CheckTally {
        var t = CheckTally()
        for (g in 0 until groups) t = t.plusGroup(wins(g), 16 - undecidedPerGroup, 16)
        return t.lookedAt(1)
    }

    private val strongerTally = tally(25) { if (it % 2 == 0) 9 else 10 }
    private val sameTally = tally(25) { if (it % 2 == 0) 7 else 9 }
    private val weakerTally = tally(25) { if (it % 2 == 0) 6 else 7 }

    /** スターターのカード [cards] 枚に値を覚えた CPU。 */
    private fun model(cards: Int = 3, library: Library = lib): TrainedModel = TrainedModel(
        cards = library.cards.filter { !it.isToken }.take(cards).mapIndexed { i, c ->
            TrainedCard(c.id, CpuCardPrint.of(c), field = 40.0 + i, hand = 10.0)
        },
        games = 1600
    )

    private fun checked(t: CheckTally, m: TrainedModel = model(), depth: String = DepthNames.OFF): CheckedModel =
        CheckedModel(m, depth, t, t.verdict(), trainedAt)

    private fun file(
        play: CheckedModel?, candidate: CheckedModel? = null, use: UseChoice? = null, games: Int = 1600, sessions: Int = 3,
        speed: Double = 480.0
    ) = CpuTrainingFile(
        play = play, candidate = candidate, use = use,
        totals = TrainingTotals(games = games, sessions = sessions, firstAt = trainedAt, lastAt = trainedAt, gamesPerMinute = speed)
    )

    private fun summary(f: CpuTrainingFile, library: Library = lib): CpuTrainingSummary = CpuTraining.summary(library, f, 7000)

    private val never: CpuTrainingSummary = CpuTraining.summary(lib, CpuTrainingFile())

    private fun status(s: CpuTrainingSummary, reading: CpuReading = CpuReading.NORMAL) = trainStatus(s, reading, now, zone)

    // ---- 判定の言い方 ---------------------------------------------------------------------------------------

    @Test
    fun `the three verdicts are said in the player's words with the record`() {
        assertEquals(CheckVerdict.STRONGER, strongerTally.verdict())
        assertEquals(CheckVerdict.NO_DIFFERENCE, sameTally.verdict())
        assertEquals(CheckVerdict.WEAKER, weakerTally.verdict())

        val stronger = status(summary(file(checked(strongerTally))))
        assertEquals(TrainVerdict.STRONGER, stronger.verdict)
        assertEquals("強くなった", stronger.headline)
        assertEquals("学ぶ前の CPU に 237 勝 163 敗", stronger.record)
        assertTrue(stronger.detail, "たまたまとは言えない差で勝ち越し" in stronger.detail)

        val same = status(summary(file(checked(sameTally))))
        assertEquals(TrainVerdict.SAME, same.verdict)
        assertEquals("変わらなかった", same.headline)
        assertEquals("学ぶ前の CPU に 199 勝 201 敗", same.record)
        assertTrue(same.detail, "たまたまの範囲" in same.detail)

        val weaker = status(summary(file(checked(weakerTally))))
        assertEquals(TrainVerdict.WEAKER, weaker.verdict)
        assertEquals("弱くなった", weaker.headline)
        assertEquals("学ぶ前の CPU に 162 勝 238 敗", weaker.record)
        assertTrue(weaker.detail, "負け越し" in weaker.detail)

        // 記録の言い方は、中身の側の言い方と同じ（引き分けが無いとき）。
        assertEquals(summary(file(checked(strongerTally))).recordLine, stronger.record)
    }

    @Test
    fun `draws are added to the record and large numbers are grouped`() {
        val t = tally(25, undecidedPerGroup = 2) { 8 }
        assertEquals("学ぶ前の CPU に 200 勝 150 敗（引き分けなど 50 局）", recordLine(t))
        assertNull(recordLine(CheckTally()))
        assertEquals("1,234", count(1234))
        assertEquals("1,280 局（目安 1,600 局）", gamesSoFar(1280))
        assertEquals("2,400 局", gamesSoFar(2400))
    }

    @Test
    fun `stronger is only said for a stronger verdict`() {
        val cases = listOf<CpuTrainingSummary>(
            never,
            summary(file(null)),
            summary(file(checked(sameTally))),
            summary(file(checked(weakerTally))),
            summary(file(checked(tally(4) { 12 }.let { it.copy(looks = 0) }))),
            summary(file(checked(tally(10, undecidedPerGroup = 16) { 0 })))
        )
        for (s in cases) {
            val st = status(s)
            assertFalse("${st.headline} / ${st.detail}", "強くなった" == st.headline || "勝ち越し" in st.detail)
            assertFalse(trainUse(s).on)
        }
    }

    @Test
    fun `before any verdict the status says what is missing`() {
        val nothing = status(never)
        assertFalse(nothing.trained)
        assertEquals("まだ鍛えていません", nothing.headline)
        assertEquals(TrainVerdict.UNKNOWN, nothing.verdict)
        assertNull(nothing.record)
        assertTrue(nothing.facts.isEmpty())

        // 鍛えたが、まだ何も覚えていない。
        val empty = status(summary(file(null, games = 120, sessions = 1)))
        assertTrue(empty.trained)
        assertEquals("まだ覚えていない", empty.headline)
        assertTrue(empty.detail, "学ぶ前の CPU と同じ" in empty.detail)

        // 確かめた局が少ない（8 組に届かない）。
        val few = tally(4) { 12 }.copy(looks = 0)
        assertNull(few.verdict())
        val tooFew = status(summary(file(checked(few))))
        assertEquals("まだ分からない", tooFew.headline)
        assertTrue(tooFew.detail, "確かめの対戦がまだ少なく（64 局）" in tooFew.detail)
        assertEquals("学ぶ前の CPU に 48 勝 16 敗", tooFew.record)

        // どの局も決着しなかった。
        val draws = tally(10, undecidedPerGroup = 16) { 0 }
        assertTrue(draws.noneDecided)
        val none = status(summary(file(checked(draws))))
        assertEquals("まだ分からない", none.headline)
        assertTrue(none.detail, "どれも引き分け" in none.detail)
    }

    // ---- いまの状態：数と知らせ -------------------------------------------------------------------------------

    @Test
    fun `the status lists when, how many games and how many cards`() {
        val st = status(summary(file(checked(strongerTally, model(cards = 5)), games = 1280)))
        assertEquals(
            listOf("最後に鍛えた日" to "12月24日 9:05", "鍛えた対戦" to "1,280 局", "対戦の目安" to "1,600 局ほど", "値を覚えたカード" to "5 枚"),
            st.facts
        )
        // 目安に届いたら、目安は並べない。
        assertEquals(
            listOf("最後に鍛えた日", "鍛えた対戦", "値を覚えたカード"),
            status(summary(file(checked(strongerTally), games = 2400))).facts.map { it.first }
        )
        assertTrue(st.notes.isEmpty())
        // 年が違えば、年も言う。
        val nextYear = ZonedDateTime.of(2027, 1, 2, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("2026年12月24日 9:05", dayAndTime(trainedAt, nextYear, zone))
    }

    @Test
    fun `cards changed since training, a candidate and another reading are noted`() {
        // 覚えたカードのうち1枚を直す。
        val m = model(cards = 3)
        val edited = lib.copy(cards = lib.cards.map { if (it.id == m.cards[0].id) it.copy(atk = it.atk + 100) else it })
        val s = CpuTraining.summary(edited, file(checked(strongerTally, m)))
        assertEquals(1, s.cardsDropped)
        val st = trainStatus(s, CpuReading.NORMAL, now, zone)
        assertTrue(st.notes.toString(), st.notes.any { "直した・消したカードが 1 枚" in it && "使いません" in it })
        assertTrue("値を覚えたカード" to "2 枚" in st.facts)

        // 新しく覚えた CPU を確かめている途中。
        val newer = checked(sameTally, model(cards = 4))
        val withCandidate = status(summary(file(checked(strongerTally), candidate = newer)))
        assertTrue(withCandidate.notes.toString(), withCandidate.notes.any { "確かめている途中" in it && "前に鍛えた CPU を使います" in it })

        // 確かめたときの読みが、いまの設定と違う。
        val atNormal = summary(file(checked(strongerTally)))
        assertTrue(status(atNormal, CpuReading.NORMAL).notes.isEmpty())
        val other = status(atNormal, CpuReading.BATTLE).notes
        assertTrue(other.toString(), other.any { "CPU の読みが「ふつう」のとき" in it && "攻撃を先まで読む" in it })
        assertEquals(CpuReading.BATTLE, readingOf(DepthNames.BATTLE))
        assertNull(readingOf(DepthNames.STRONG))
    }

    @Test
    fun `an unreadable record is said in the screen's own button names`() {
        val broken = CpuTrainingSummary(
            trained = false, learned = false, lastTrainedAt = 0, totalGames = 0, sessions = 0, check = null, candidate = null,
            inUse = false, chosenByPlayer = false, cardsWithValues = 0, cardsDropped = 0, weightsChanged = false,
            gamesPerMinute = 0.0, fileProblem = TrainingTexts.FILE_DAMAGED, fileBytes = 120
        )
        val st = status(broken)
        assertEquals("鍛えた記録を使えません", st.headline)
        assertNotNull(st.problem)
        assertTrue(st.problem!!, "「学習を消す」" in st.problem!! && "忘れる" !in st.problem!!)
        assertFalse(trainUse(broken).available)
        // 読めない記録でも、消すことはできる。
        val m = trainScreenModel(broken, CpuReading.NORMAL, null, false, false, false, false, TrainingTexts.FILE_DAMAGED, 15, now, zone)
        assertTrue(m.canForget)
        assertFalse(m.canStart)
        assertEquals(RefusalAction.FORGET, m.refusal!!.action)
        // 理由は「いまは鍛えられません」の箱が言っているので、「いまの状態」では繰り返さない。
        assertEquals(st.detail, m.statusDetail)
        // 使えるデッキも無いときは、上の箱はデッキの話をしている。記録の理由は「いまの状態」で読める。
        val noDeck = TrainingTexts.noDeck(lib.copy(decks = emptyList()))
        val masked = trainScreenModel(broken, CpuReading.NORMAL, null, false, false, false, false, noDeck, 15, now, zone)
        assertEquals(RefusalAction.OPEN_DECKS, masked.refusal!!.action)
        assertEquals(st.problem, masked.statusDetail)
        assertTrue(masked.canForget)
    }

    // ---- 使う・使わない ---------------------------------------------------------------------------------------

    @Test
    fun `the use switch follows the verdict and the player's choice`() {
        val strongerModel = checked(strongerTally)
        val byDefault = trainUse(summary(file(strongerModel)))
        assertTrue(byDefault.available && byDefault.on)
        assertEquals("AI との対戦で、鍛えた CPU が相手をします。", byDefault.supporting)

        val switchedOff = trainUse(summary(file(strongerModel, use = UseChoice(false, strongerModel.model.key))))
        assertTrue(switchedOff.available)
        assertFalse(switchedOff.on)
        assertTrue(switchedOff.supporting, "学ぶ前の CPU が相手" in switchedOff.supporting)

        val sameModel = checked(sameTally)
        val notUsed = trainUse(summary(file(sameModel)))
        assertTrue(notUsed.available)
        assertFalse(notUsed.on)
        assertEquals("AI との対戦では、学ぶ前の CPU が相手をします。", notUsed.supporting)

        val chosen = trainUse(summary(file(sameModel, use = UseChoice(true, sameModel.model.key))))
        assertTrue(chosen.on)
        assertTrue(chosen.supporting, "強くなったとは出ていません" in chosen.supporting)

        // まだ確かめた CPU が無い。
        assertFalse(trainUse(never).available)
        assertFalse(trainUse(summary(file(null))).available)

        // 覚えたカードを全部直したら、使える値が残らない。
        val m = model(cards = 2)
        val ids = m.cards.map { it.id }.toSet()
        val allEdited = lib.copy(cards = lib.cards.map { if (it.id in ids) it.copy(def = it.def + 100) else it })
        val gone = trainUse(CpuTraining.summary(allEdited, file(checked(strongerTally, m))))
        assertFalse(gone.available)
        assertTrue(gone.supporting, "使える値が残っていません" in gone.supporting)
    }

    // ---- 時間 --------------------------------------------------------------------------------------------------

    @Test
    fun `five minutes is offered only to continue and fifteen is the default`() {
        assertEquals(listOf(15, 30, 60), offeredMinutes(never))
        assertEquals(listOf(5, 15, 30, 60), offeredMinutes(summary(file(checked(sameTally)))))
        assertEquals(15, TrainWords.DEFAULT_MINUTES)
        assertEquals("鍛える（15分）", startLabel(never, 15))
        assertEquals("続きを鍛える（30分）", startLabel(summary(file(null)), 30))

        // 初めては、速さを測りながら鍛えると言う（中身の側の文）。
        assertEquals(listOf(never.adviceFor(15)), minutesNotes(never, 15))
        // 5分は、ほとんど変わらないと言う。
        val trained = summary(file(checked(sameTally)))
        assertEquals(TrainWords.FIVE_MINUTES, minutesNotes(trained, 5).first())
        // 十分に打てる時間なら、何も添えない。
        assertTrue(minutesNotes(trained, 30).isEmpty())
        // 鍛えたことはあるが、前の回が短くて速さを測れていない：「初めて」とは言わない。
        val unmeasured = summary(file(null, games = 48, sessions = 2, speed = 0.0))
        assertEquals(listOf(TrainWords.SPEED_UNKNOWN), minutesNotes(unmeasured, 15))
        assertTrue(unmeasured.adviceFor(15)!!.startsWith("初めて"))
        // 1局に時間のかかるカード：どの時間でも、ほとんど鍛えられないと言う。
        val slow = minutesNotes(summary(file(null, games = 32, speed = 3.2)), 60)
        assertEquals(1, slow.size)
        assertTrue(slow[0], "1分に3 局ほど" in slow[0] && "ほとんど鍛えられません" in slow[0])
        assertTrue(minutesNotes(summary(file(null, games = 4, speed = 0.4)), 60)[0].contains("1分に1 局足らず"))
    }

    // ---- 鍛えている間 ------------------------------------------------------------------------------------------

    @Test
    fun `each phase is said in words`() {
        val base = TrainingProgress(budgetMillis = 900_000, leftMillis = 900_000)
        assertEquals("準備しています", trainRun(base).phaseLine)
        assertTrue(trainRun(base).phaseDetail.isNotBlank())
        val training = trainRun(base.copy(phase = TrainingPhase.TRAINING, elapsedMillis = 180_000, leftMillis = 720_000, games = 320, trainingGames = 320, totalGames = 1280))
        assertEquals("覚えています", training.phaseLine)
        assertEquals("CPU どうしで対戦しています。", training.phaseDetail)
        assertEquals("残り 約12分", training.leftLine)
        assertEquals("この回の対戦：320 局", training.gamesLine)
        assertEquals("これまでの合計：1,280 局（目安 1,600 局）", training.secondLine)
        assertEquals(0.2f, training.fraction, 1e-6f)
        assertFalse(training.checking)
        assertTrue(training.stopNote, "覚えたことは残ります" in training.stopNote)

        val checking = trainRun(base.copy(phase = TrainingPhase.CHECKING, elapsedMillis = 700_000, leftMillis = 200_000, games = 900, trainingGames = 700, checkGames = 200, checkGroups = 12))
        assertEquals("確かめています", checking.phaseLine)
        assertEquals("学ぶ前の CPU と対戦して、強くなったかを見ています。", checking.phaseDetail)
        assertEquals("確かめの対戦：200 局", checking.secondLine)
        assertTrue(checking.checking)
        // 確かめの途中で止めると数えない、と先に言う。
        assertTrue(checking.stopNote, "確かめの途中で止めると、この回の確かめは数えません" in checking.stopNote)

        assertEquals("残り 1分足らず", leftLine(59_000))
        assertEquals("残り 約1分", leftLine(60_000))
        assertEquals("残り 約2分", leftLine(60_001))
        assertEquals("残り 1分足らず", leftLine(-5))
    }

    @Test
    fun `no win or loss of a running check is shown anywhere`() {
        // 中身の側は確かめの間は 0 を渡すが、万一数が入っていても、画面の文には出さない。
        val p = TrainingProgress(
            phase = TrainingPhase.CHECKING, budgetMillis = 900_000, elapsedMillis = 800_000, leftMillis = 100_000,
            games = 1000, trainingGames = 700, checkGames = 300, checkGroups = 18, checkWins = 171, checkLosses = 129
        )
        val run = trainRun(p)
        val all = listOf(run.phaseLine, run.phaseDetail, run.leftLine, run.gamesLine, run.secondLine, run.stopNote) + run.notes
        for (line in all) {
            assertFalse(line, "171" in line || "129" in line || "勝" in line || "敗" in line)
        }
        val m = trainScreenModel(summary(file(checked(sameTally))), CpuReading.NORMAL, p, true, true, true, false, null, 15, now, zone)
        assertNull(m.outcome)
        assertEquals(run, m.run)
    }

    @Test
    fun `the run view changes only when what is drawn changes`() {
        val a = TrainingProgress(phase = TrainingPhase.TRAINING, budgetMillis = 900_000, elapsedMillis = 100_000, leftMillis = 800_000, games = 64, trainingGames = 64, totalGames = 64)
        // 同じ局の数で、0.2 秒進んだだけ：同じ見た目。
        assertEquals(trainRun(a), trainRun(a.copy(elapsedMillis = 100_200, leftMillis = 799_800)))
        // 局が増えれば変わる。
        assertFalse(trainRun(a) == trainRun(a.copy(games = 80, trainingGames = 80, totalGames = 80)))
        // 棒は 0〜1 の中で、戻らない。
        var last = -1f
        for (e in 0..1_000_000 step 25_000) {
            val f = trainRun(a.copy(elapsedMillis = e.toLong())).fraction
            assertTrue(f in 0f..1f && f >= last)
            last = f
        }
        assertEquals(1f, last, 0f)
        // 使えるデッキが1つだけ、と知らせる。
        assertTrue(trainRun(a.copy(reason = TrainingTexts.ONE_DECK)).notes.single().contains("同じデッキどうし"))
    }

    // ---- 鍛えられないとき --------------------------------------------------------------------------------------

    @Test
    fun `every refusal of the core gets words and a next step`() {
        // 使えるデッキが無い：デッキの一覧へ。文は、デッキの確かめの文そのもの。
        val noDeck = lib.copy(decks = lib.decks.map { it.copy(cardIds = it.cardIds.take(5)) })
        val reason = CpuTraining.refusal(noDeck)!!
        val r = trainRefusal(reason)
        assertEquals(RefusalAction.OPEN_DECKS, r.action)
        assertEquals(reason, r.text)
        assertTrue(reason, reason.startsWith(NO_DECK_START))
        assertEquals(RefusalAction.OPEN_DECKS, trainRefusal(TrainingTexts.noDeck(lib.copy(decks = emptyList()))).action)

        // 最後まで打てない対戦が多い：デッキを確かめる。
        val voids = trainRefusal(TrainingTexts.tooManyVoids(40, 12))
        assertEquals(RefusalAction.OPEN_DECKS, voids.action)
        assertTrue(voids.advice!!, "繰り返す効果" in voids.advice!!)
        assertTrue(TrainingTexts.tooManyVoids(40, 12).startsWith(TOO_MANY_VOIDS_START))
        assertEquals(RefusalAction.OPEN_DECKS, trainRefusal(TrainingTexts.WORKERS_LOST).action)

        // 記録を使えない：消せば鍛え直せる、と画面のボタンの名前で言う。
        for (text in listOf(TrainingTexts.FILE_DAMAGED, TrainingTexts.FILE_OUT_OF_RANGE, TrainingTexts.FILE_TOO_LARGE)) {
            val f = trainRefusal(text)
            assertEquals(RefusalAction.FORGET, f.action)
            assertTrue(f.text, "「学習を消す」で消すと、また鍛えられます" in f.text)
        }
        assertEquals(RefusalAction.FORGET, trainRefusal(TrainingTexts.FILE_UNREADABLE).action)
        assertNotNull(trainRefusal(TrainingTexts.FILE_UNREADABLE).advice)
        assertTrue(trainRefusal(TrainingTexts.FILE_NEWER).advice!!.contains("新しい版"))
        assertTrue(trainRefusal(TrainingTexts.SAVE_FAILED).advice!!.contains("空き"))
        assertNotNull(trainRefusal(TrainingTexts.BUG).advice)
        assertEquals(TrainingTexts.BUSY, trainRefusal(TrainingTexts.BUSY).text)
        // 知らない文は、そのまま出す。
        assertEquals(TrainRefusal("あたらしい理由。", null, RefusalAction.NONE), trainRefusal("あたらしい理由。"))
        // 中身の側の文に「忘れる」が出てきたら、どれも画面のボタンの名前に替わる。
        assertEquals("「学習を消す」で消します。", screenWords("「忘れる」で消します。"))
    }

    // ---- 終わった回 --------------------------------------------------------------------------------------------

    private fun finished(result: CheckedModel?, games: Int = 1100, checkGames: Int = 320) = TrainingProgress(
        phase = TrainingPhase.FINISHED, budgetMillis = 900_000, elapsedMillis = 900_000, games = games,
        trainingGames = games - checkGames, checkGames = checkGames, totalGames = 1600, result = result
    )

    @Test
    fun `a finished session says the verdict, the record and what happens next`() {
        val strong = checked(strongerTally)
        val o1 = trainOutcome(finished(strong), summary(file(strong)))
        assertEquals(TrainVerdict.STRONGER, o1.verdict)
        assertEquals("強くなりました", o1.headline)
        assertEquals("学ぶ前の CPU に 237 勝 163 敗", o1.record)
        assertTrue(o1.lines.toString(), o1.lines.any { it == "これからの AI との対戦では、この鍛えた CPU を使います。" })
        assertEquals("この回の対戦：1,100 局（うち確かめ 320 局）", o1.lines.last())
        assertNull(o1.refusal)

        val same = checked(sameTally)
        val o2 = trainOutcome(finished(same), summary(file(same)))
        assertEquals("変わりませんでした", o2.headline)
        assertEquals("学ぶ前の CPU に 199 勝 201 敗", o2.record)
        assertTrue(o2.lines.toString(), o2.lines.any { "強くなったとは出なかったので、AI との対戦では学ぶ前の CPU を使います" in it && "鍛えた CPU を使う" in it })

        val weak = checked(weakerTally)
        val o3 = trainOutcome(finished(weak), summary(file(weak)))
        assertEquals("弱くなりました", o3.headline)
        assertEquals("学ぶ前の CPU に 162 勝 238 敗", o3.record)
        assertTrue(o3.lines.toString(), o3.lines.any { it == "弱くなったと出たので、AI との対戦では学ぶ前の CPU を使います。" })

        // 強いと出た前の CPU があり、新しい CPU はまだそう出ていない：前の CPU を使い続ける。
        val newer = checked(sameTally, model(cards = 4))
        val o4 = trainOutcome(finished(newer), summary(file(strong, candidate = newer)))
        assertEquals("変わりませんでした", o4.headline)
        assertTrue(o4.lines.toString(), o4.lines.any { it == "強くなったと出るまでは、前に鍛えた CPU を使い続けます。" })

        // プレイヤーが「使う」を選んでいる。
        val o5 = trainOutcome(finished(same), summary(file(same, use = UseChoice(true, same.model.key))))
        assertTrue(o5.lines.toString(), o5.lines.any { "「鍛えた CPU を使う」が入なので" in it })
        // 強いと出たが、プレイヤーが切っている。
        val o6 = trainOutcome(finished(strong), summary(file(strong, use = UseChoice(false, strong.model.key))))
        assertTrue(o6.lines.toString(), o6.lines.any { "「鍛えた CPU を使う」が切なので" in it })

        // 何も覚えなかった回：確かめは無い。
        val o7 = trainOutcome(finished(null, games = 96, checkGames = 0), summary(file(null, games = 96, sessions = 1)))
        assertEquals(TrainVerdict.UNKNOWN, o7.verdict)
        assertEquals("まだ分かりません", o7.headline)
        assertNull(o7.record)
        assertTrue(o7.lines.toString(), o7.lines.any { "何も覚えていません" in it })
        assertTrue(o7.lines.toString(), o7.lines.any { it == "AI との対戦では、これまでどおり学ぶ前の CPU を使います。" })
        assertEquals("この回の対戦：96 局", o7.lines.last())
    }

    @Test
    fun `a stopped session says what is kept and why it stopped`() {
        val s = summary(file(checked(sameTally)))
        val stopped = TrainingProgress(phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED, games = 200, trainingGames = 200)
        val o = trainOutcome(stopped, s)
        assertEquals("止めました", o.headline)
        assertNull(o.verdict)
        assertNull(o.record)
        assertTrue(o.lines.toString(), o.lines.first().startsWith("ここまでに覚えたことは残っています"))
        assertFalse(o.lines.any { "数えていません" in it })

        // 確かめの途中で止めた：その確かめは数えない。勝ち負けは出さない。
        val inCheck = stopped.copy(reason = TrainingTexts.STOPPED_WHILE_CHECKING, checkGames = 96, checkGroups = 6, games = 296)
        val oc = trainOutcome(inCheck, s)
        assertTrue(oc.lines.toString(), oc.lines.any { it == "確かめの途中だったので、この回の確かめは数えていません。" })
        assertNull(oc.record)

        // 裏へ回ったので止めた：そう言う。
        val oh = trainOutcome(stopped, s, hidden = true)
        assertEquals(TrainWords.HIDDEN_STOP, oh.lines.first())
        assertTrue(oh.lines.any { "覚えたことは残っています" in it })

        // 学習を消したので止まった。
        val of = trainOutcome(stopped.copy(reason = TrainingTexts.FORGOTTEN), never)
        assertEquals(listOf("学習を消したので、鍛えるのを止めました。"), of.lines)
    }

    @Test
    fun `a failed session shows the reason and what to do`() {
        val failed = TrainingProgress(phase = TrainingPhase.FAILED, reason = TrainingTexts.tooManyVoids(40, 12), games = 40, voidGames = 12)
        val o = trainOutcome(failed, never)
        assertEquals("途中で止まりました", o.headline)
        assertEquals(RefusalAction.OPEN_DECKS, o.refusal!!.action)
        assertEquals(TrainingTexts.tooManyVoids(40, 12), o.refusal!!.text)

        val refused = trainOutcome(TrainingProgress(phase = TrainingPhase.FAILED, reason = TrainingTexts.BUSY), never)
        assertEquals("鍛えられませんでした", refused.headline)
        assertTrue(refused.lines.isEmpty())
        // 理由が無くても、黙らない。
        assertEquals(TrainingTexts.BUG, trainOutcome(TrainingProgress(phase = TrainingPhase.FAILED), never).refusal!!.text)
    }

    // ---- 画面全体の状態 ----------------------------------------------------------------------------------------

    private fun screen(
        s: CpuTrainingSummary, progress: TrainingProgress?, running: Boolean, mine: Boolean, hidden: Boolean = false,
        refusal: String? = null, minutes: Int = 15, open: Boolean = running
    ) = trainScreenModel(s, CpuReading.NORMAL, progress, running, mine, open, hidden, refusal, minutes, now, zone)

    @Test
    fun `before training the screen offers a time and a start`() {
        val m = screen(never, null, running = false, mine = false)
        assertNull(m.run)
        assertNull(m.outcome)
        assertNull(m.refusal)
        assertNull(m.notice)
        assertTrue(m.canStart)
        assertFalse(m.canForget)
        assertEquals(listOf(15, 30, 60), m.minutesOffered)
        assertEquals(15, m.minutes)
        assertEquals("鍛える（15分）", m.startLabel)
        assertFalse(m.use.available)
        // 選べない時間（5分。まだ鍛えていない）は、既定に戻す。
        assertEquals(15, screen(never, null, false, false, minutes = 5).minutes)
        assertEquals(60, screen(never, null, false, false, minutes = 60).minutes)
    }

    @Test
    fun `while running only the run is shown and nothing can be started, switched or deleted`() {
        val s = summary(file(checked(strongerTally)))
        val p = TrainingProgress(phase = TrainingPhase.TRAINING, budgetMillis = 900_000, elapsedMillis = 60_000, leftMillis = 840_000, games = 100)
        val m = screen(s, p, running = true, mine = true, refusal = "使われない理由")
        assertNotNull(m.run)
        assertNull(m.outcome)
        assertNull(m.refusal)
        assertFalse(m.canStart)
        assertFalse(m.canForget)
        assertFalse(m.use.available)
        assertTrue(m.use.on)
        // 始めた直後で、まだ進み具合が届いていなくても、鍛えている表示を出す。
        assertEquals("準備しています", screen(s, null, running = true, mine = true).run!!.phaseLine)
    }

    @Test
    fun `a result is shown only for a session of this visit`() {
        val strong = checked(strongerTally)
        val s = summary(file(strong))
        val done = finished(strong)
        assertNotNull(screen(s, done, running = false, mine = true).outcome)
        // 前に開いたときの回の結果は、出さない。
        assertNull(screen(s, done, running = false, mine = false).outcome)
        // まだ後片付けが済んでいない間は、鍛えている表示のまま。
        val closing = screen(s, done, running = true, mine = true)
        assertNull(closing.outcome)
        assertNotNull(closing.run)
        assertTrue(showsOutcome(true, done, false))
        assertFalse(showsOutcome(true, done.copy(phase = TrainingPhase.TRAINING), false))
        assertFalse(showsOutcome(true, null, false))

        // 結果の箱が同じ判定と記録を出している間は、「いまの状態」では繰り返さない。
        assertFalse(screen(s, done, running = false, mine = true).statusVerdictShown)
        assertTrue(screen(s, done, running = false, mine = false).statusVerdictShown)
        // 途中で止めた回（判定なし）や、使っている CPU と別の CPU の結果のときは、いまの状態の判定も出す。
        val stoppedRun = TrainingProgress(phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED, games = 64)
        assertTrue(screen(s, stoppedRun, running = false, mine = true).statusVerdictShown)
        val newer = checked(sameTally, model(cards = 4))
        assertTrue(screen(summary(file(strong, candidate = newer)), finished(newer), running = false, mine = true).statusVerdictShown)

        // 終わったあとは、続きを始められ、消せる。
        val after = screen(s, done, running = false, mine = true)
        assertTrue(after.canStart && after.canForget)
        assertEquals("続きを鍛える（15分）", after.startLabel)
        assertEquals(listOf(5, 15, 30, 60), after.minutesOffered)
    }

    @Test
    fun `a session lost with the app is told on return`() {
        val s = summary(file(null, games = 200, sessions = 1))
        // この画面で始めた回が終わるところを見ていないのに、回がもう無い（アプリごと止められた）。
        val m = screen(s, null, running = false, mine = true, open = true)
        assertEquals(TrainWords.INTERRUPTED, m.notice)
        assertNull(m.outcome)
        assertTrue(m.canStart)
        // 裏へ回ったときに止めた回が、そのまま片付けられた：止めたことと、残っていることを言う。
        val hiddenNotice = screen(s, null, running = false, mine = true, open = true, hidden = true).notice!!
        assertTrue(hiddenNotice, hiddenNotice.startsWith(TrainWords.HIDDEN_STOP) && "覚えたことは残っています" in hiddenNotice)
        // 終わるところを見たあとにアプリが片付けられたのなら、何も言わない（回は、ちゃんと終わっていた）。
        assertNull(screen(s, null, running = false, mine = true, open = false).notice)
        assertNull(screen(s, null, running = false, mine = false).notice)
        // 回が残っていれば（アプリは生きている）、言わない。
        assertNull(screen(s, TrainingProgress(phase = TrainingPhase.STOPPED), running = false, mine = true, open = true).notice)
        assertTrue(wasInterrupted(open = true, hasSession = false))
        assertFalse(wasInterrupted(open = true, hasSession = true))
        assertFalse(wasInterrupted(open = false, hasSession = false))
    }

    @Test
    fun `a refusal hides the start and is not said twice`() {
        val noDeck = lib.copy(decks = emptyList())
        val reason = CpuTraining.refusal(noDeck)!!
        val s = CpuTraining.summary(noDeck, CpuTrainingFile())
        val m = screen(s, null, running = false, mine = false, refusal = reason)
        assertFalse(m.canStart)
        assertEquals(RefusalAction.OPEN_DECKS, m.refusal!!.action)
        // 同じ理由で終わった回の結果は、重ねて出さない。
        val failed = TrainingProgress(phase = TrainingPhase.FAILED, reason = reason)
        val both = screen(s, failed, running = false, mine = true, refusal = reason)
        assertNotNull(both.refusal)
        assertNull(both.outcome)
        // 別の理由で終わった回は、出す。
        val other = screen(s, failed.copy(reason = TrainingTexts.BUG), running = false, mine = true, refusal = reason)
        assertNotNull(other.outcome)
    }

    // ---- 離れる・裏へ回る --------------------------------------------------------------------------------------

    @Test
    fun `leaving asks only while a session runs`() {
        assertEquals(LeaveStep.ASK, leaveStep(running = true))
        assertEquals(LeaveStep.LEAVE, leaveStep(running = false))
        val q = leaveQuestion(checking = false)
        assertEquals("このまま鍛える", q.stay)
        assertEquals("止めて戻る", q.stopAndLeave)
        assertTrue(q.message, "覚えたことは残ります" in q.message)
        assertFalse("確かめ" in q.message)
        assertTrue(leaveQuestion(checking = true).message.contains("この回の確かめは数えません"))
    }

    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("train-ui").toFile().also { it.deleteOnExit() }

    @Test
    fun `going to the background stops a running session and keeps what was learned`() {
        // すぐ終わる、作った対戦で打つ回（本当の対戦は打たない）。
        val quick = DuelRunner { _, spec, guard ->
            guard()
            Thread.sleep(1)
            if (spec.seed % 2 == 0L) GameOutcome.SEAT0 else GameOutcome.SEAT1
        }
        val holder = CpuTrainingHolder(dir(), { lib }) { l, store, request ->
            CpuTrainingSession(l, store, request, 1, small, quick, TrainingClock.SYSTEM, GameLimits())
        }
        // 動いていなければ、何もしない。
        assertFalse(holder.stopWhenHidden())

        var told = 0
        val registration = AppHidden.listen { if (holder.stopWhenHidden()) told++ }
        try {
            val s = holder.start(TrainingRequest.ofMinutes(15))
            runBlocking {
                withTimeout(30_000) { s.progress.first { it.trainingGames >= 8 } }
                AppHidden.fire()
                withTimeout(30_000) { holder.running.first { !it } }
            }
            assertEquals(1, told)
            assertEquals(TrainingPhase.STOPPED, s.progress.value.phase)
            // 止めたところまでは残っている。
            val summary = holder.summary()
            assertTrue(summary.trained)
            assertEquals(s.progress.value.trainingGames, summary.totalGames)
            // 画面は、裏へ回ったので止めたと言う。
            val o = trainOutcome(s.progress.value, summary, hidden = true)
            assertEquals(TrainWords.HIDDEN_STOP, o.lines.first())
            // もう動いていないので、もう一度裏へ回っても何も起きない。
            AppHidden.fire()
            assertEquals(1, told)
        } finally {
            registration.remove()
        }
        // 取り消したあとは、呼ばれない。
        AppHidden.fire()
        assertEquals(1, told)
    }

    // ---- デュエルの準備・設定 ----------------------------------------------------------------------------------

    @Test
    fun `the duel setup line names the reading and whether trained values are used`() {
        assertEquals("CPU の読みは「ふつう」、鍛えた CPU は使いません。", duelCpuLine(DuelCpu(CpuTuning.NEUTRAL, false, CpuReading.NORMAL)))
        assertEquals("CPU の読みは「攻撃を先まで読む」、鍛えた CPU を使います。", duelCpuLine(DuelCpu(CpuTuning.NEUTRAL, true, CpuReading.BATTLE)))
        // 短い言い方は、設定の選択肢の名前から「（実験）」を除いたもの。
        for (r in CpuReading.entries) assertEquals(r.label.removeSuffix("（実験）"), r.shortLabel)

        // 何も鍛えていない端末では、いまの設定のとおりに言い、鍛えた記録のフォルダーも作らない。
        val home = dir()
        val repo = LibraryRepository(home, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
        assertEquals("CPU の読みは「ふつう」、鍛えた CPU は使いません。", duelCpuLine(repo.duelCpu()))
        repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) }
        assertEquals("CPU の読みは「攻撃を先まで読む」、鍛えた CPU は使いません。", duelCpuLine(repo.duelCpu()))
        assertFalse(File(home, "cpu-training").exists())
    }

    // ---- 言葉づかい --------------------------------------------------------------------------------------------

    @Test
    fun `no text uses the makers' words or promises a strong cpu`() {
        val strong = checked(strongerTally)
        val same = checked(sameTally)
        val weak = checked(weakerTally)
        val texts = ArrayList<String>()
        texts += TrainWords.INTRO
        texts += listOf(
            TrainWords.HONEST, TrainWords.DEVICE_NOTE, TrainWords.TIME_NOTE, TrainWords.FIVE_MINUTES, TrainWords.HIDDEN_STOP,
            TrainWords.INTERRUPTED, TrainWords.READING_NOTE, TrainWords.FORGET_MESSAGE, TrainWords.INTRO_SHORT
        )
        for (c in listOf(strong, same, weak)) {
            val s = summary(file(c))
            val st = status(s, CpuReading.BATTLE)
            texts += listOf(st.headline, st.detail) + st.notes + listOfNotNull(st.record) + trainUse(s).supporting
            val o = trainOutcome(finished(c), s)
            texts += listOf(o.headline) + o.lines
        }
        for (phase in TrainingPhase.entries) {
            texts += trainRun(TrainingProgress(phase = phase)).let { listOf(it.phaseLine, it.phaseDetail, it.stopNote) }
        }
        texts += TrainWords.SPEED_UNKNOWN
        texts += leaveQuestion(true).message
        texts += listOf(HelpCpu.READING_WHERE, HelpCpu.READING_BATTLE, HelpCpu.READING_EFFECT, HelpCpu.TRAIN_WHAT, HelpCpu.TRAIN_CHECK, HelpCpu.TRAIN_USE, HelpCpu.TRAIN_SMALL, HelpCpu.TRAIN_EDITED)
        val banned = listOf("SPSA", "重み", "信頼区間", "有意", "α", "王者", "挑戦者", "勝率", "ポイント", "強い CPU", "最強", "必ず強く")
        for (t in texts) for (w in banned) assertFalse("「$w」が出ている: $t", w in t)
        // 少しだけ・変わらないことも・弱くなることも、と必ず言う。
        assertTrue(TrainWords.HONEST.contains("少しだけ") && TrainWords.HONEST.contains("変わらない") && TrainWords.HONEST.contains("弱くなる"))
        assertTrue(TrainWords.READING_NOTE.contains("少し手強く") && TrainWords.READING_NOTE.contains("ほとんど変わりません"))
    }
}
