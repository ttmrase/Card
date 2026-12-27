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
import com.cardforge.learn.CpuTrainingStore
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
 * - 3つの判定（強くなった・はっきりした差は出なかった・弱くなった）と、まだ言えないときの言い方。記録は「学ぶ前の CPU に N 勝 M 敗」。
 * - 鍛えている間の、していることの言い方。確かめの途中の勝ち負けは、どこにも出ない。
 * - 鍛えられない理由ごとの、次にすること。
 * - CPU が2つあるとき（前に強くなった CPU と、新しく覚えた CPU）に、どちらの話かを取り違えないこと。
 * - 使っていた鍛えた CPU を使わなくなったら、そう言うこと。書けなかったら、落ちずにそう言うこと。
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

    /** 確かめの済んだ CPU。読みの名前は、既定では既定の段（ふつう）の読みの組み立ての名前（その段で確かめたもの）。 */
    private fun checked(t: CheckTally, m: TrainedModel = model(), depth: String = CpuReading.NORMAL.plan.name): CheckedModel =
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
        assertEquals("学ぶ前の CPU に 237勝 163敗", stronger.record)
        assertTrue(stronger.detail, "たまたまとは言えない差で勝ち越し" in stronger.detail)

        val same = status(summary(file(checked(sameTally))))
        assertEquals(TrainVerdict.SAME, same.verdict)
        assertEquals("はっきりした差は出なかった", same.headline)
        assertEquals("学ぶ前の CPU に 199勝 201敗", same.record)
        // 差が見えなかっただけ。同じ強さだとは言わない。
        assertTrue(same.detail, "たまたまでも起こるくらい" in same.detail && "この回数では見分けられません" in same.detail)

        val weaker = status(summary(file(checked(weakerTally))))
        assertEquals(TrainVerdict.WEAKER, weaker.verdict)
        assertEquals("弱くなった", weaker.headline)
        assertEquals("学ぶ前の CPU に 162勝 238敗", weaker.record)
        assertTrue(weaker.detail, "負け越し" in weaker.detail)

    }

    @Test
    fun `draws are added to the record and large numbers are grouped`() {
        val t = tally(25, undecidedPerGroup = 2) { 8 }
        assertEquals("学ぶ前の CPU に 200勝 150敗（引き分けなど 50回）", recordLine(t))
        assertNull(recordLine(CheckTally()))
        // 「0勝 0敗」とは出さない。
        assertNull(recordLine(tally(10, undecidedPerGroup = 16) { 0 }))
        assertEquals("1,234", count(1234))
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
        assertEquals("まだ何も覚えていない", empty.headline)
        assertTrue(empty.detail, "学ぶ前の CPU と同じ" in empty.detail && TrainWords.FIRST_LEARNED in empty.detail)
        assertTrue(TrainWords.FIRST_LEARNED, "ふつう400回ほど" in TrainWords.FIRST_LEARNED)
        // 目安を過ぎてもまだなら、同じ数は言わない。ほとんど鍛えられないカードには、続ければ覚えるとは言わない。
        val late = status(summary(file(null, games = 900, sessions = 3))).detail
        assertTrue(late, "もっと対戦が要ります" in late && "400" !in late)
        val slow = status(summary(file(null, games = 40, sessions = 1, speed = 3.2))).detail
        assertEquals("対戦がまだ足りず、学ぶ前の CPU と同じです。", slow)

        // 確かめた局が少ない（8 組に届かない）。
        val few = tally(4) { 12 }.copy(looks = 0)
        assertNull(few.verdict())
        val tooFew = status(summary(file(checked(few))))
        assertEquals("まだ分からない", tooFew.headline)
        assertTrue(tooFew.detail, "確かめの対戦がまだ64回と少なく" in tooFew.detail && "長めの時間を選ぶと" in tooFew.detail)
        assertEquals("学ぶ前の CPU に 48勝 16敗", tooFew.record)

        // どの局も決着しなかった。
        val draws = tally(10, undecidedPerGroup = 16) { 0 }
        assertTrue(draws.noneDecided)
        val none = status(summary(file(checked(draws))))
        assertEquals("まだ分からない", none.headline)
        assertTrue(none.detail, "どれも勝ち負けがつかず" in none.detail && "160回" in none.detail)
        assertNull(none.record)
    }

    // ---- いまの状態：数と知らせ -------------------------------------------------------------------------------

    @Test
    fun `the status lists when, how many games and how many cards`() {
        val st = status(summary(file(checked(strongerTally, model(cards = 5)), games = 1280)))
        assertEquals(
            listOf("最後に鍛えた日" to "12月24日 9:05", "鍛えた対戦" to "1,280回", "覚えたカード" to "5枚"),
            st.facts
        )
        assertTrue(st.notes.isEmpty())
        assertNull(st.newer)
        assertNull(st.subject)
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
        assertTrue(st.notes.toString(), st.notes.any { "直した・消したカードが 1枚" in it && "使いません" in it })
        assertTrue("覚えたカード" to "2枚" in st.facts)
        // 出ている判定は、直す前のもの。
        assertTrue(st.notes.toString(), st.notes.any { "直す前のカードで確かめた" in it })
        assertEquals("強くなった", st.headline)

        // 確かめたときの読みが、いまの設定と違う。深く読まない確かめ（"OFF"：版 1.2・1.3 のふつうも同じ）は、いまの「はやい」の読み。
        // 言うのは確かめた CPU の読みで、そのときの設定ではない（レビュー r9 の R9-2：版 1.2・1.3 のプレイヤーは「はやい」を選んで
        // いないので、「CPU の読みが「はやい」のとき」は、そのプレイヤーには当たらない）。
        val atFast = summary(file(checked(strongerTally, depth = DepthNames.OFF)))
        assertTrue(status(atFast, CpuReading.FAST).notes.isEmpty())
        for (r in listOf(CpuReading.NORMAL, CpuReading.BATTLE)) {
            val other = status(atFast, r).notes
            assertTrue(other.toString(), other.any { "この結果は、「はやい」の読みの CPU で確かめたものです" in it && "いまの「${r.shortLabel}」でも同じになるとは限りません" in it })
            assertTrue(other.toString(), other.none { "CPU の読みが「" in it })
        }
        // ふつうの段の読みで確かめたもの（記録の名前は、その段の読みの組み立ての名前）。
        val atNormal = summary(file(checked(strongerTally, depth = CpuReading.NORMAL.plan.name)))
        assertTrue(status(atNormal, CpuReading.NORMAL).notes.isEmpty())
        assertTrue(status(atNormal, CpuReading.FAST).notes.any { "「ふつう」の読みの CPU で確かめた" in it && "いまの「はやい」でも同じになるとは限りません" in it })
        // 3つの段は3つの違う CPU（じっくりは、ふつうと同じ山場をもっと深く読む）：どの2つの間でも、一方で確かめたものは、もう一方
        // では「同じになるとは限りません」と言う。比べるのは段の読みの組み立て（レビュー d2 の R8-4：同じ CPU なら言わない）。
        assertEquals(CpuReading.entries.size, CpuReading.entries.map { it.plan }.toSet().size)
        val atDeep = summary(file(checked(strongerTally, depth = CpuReading.BATTLE.plan.name)))
        assertTrue(status(atNormal, CpuReading.BATTLE).notes.any { "「ふつう」の読みの CPU で確かめた" in it && "いまの「じっくり」でも同じになるとは限りません" in it })
        assertTrue(status(atDeep, CpuReading.NORMAL).notes.any { "「じっくり」の読みの CPU で確かめた" in it && "いまの「ふつう」でも同じになるとは限りません" in it })
        assertTrue(status(atDeep, CpuReading.FAST).notes.any { "「じっくり」の読みの CPU で確かめた" in it && "いまの「はやい」でも同じになるとは限りません" in it })
        assertTrue(status(atDeep, CpuReading.BATTLE).notes.isEmpty())
        assertEquals(CpuReading.FAST, readingOf(DepthNames.OFF))
        assertEquals(CpuReading.NORMAL, readingOf(CpuReading.NORMAL.plan.name))
        assertEquals(CpuReading.BATTLE, readingOf(CpuReading.BATTLE.plan.name))
        assertEquals(CpuReading.NORMAL, readingOf("B-800K"))
        assertEquals(CpuReading.BATTLE, readingOf("S-6M"))
        // 版 1.2 の「攻撃を先まで読む」（いつも読む BATTLE）で確かめたもの、d2 の途中の組み立て（"CHARD-6M"）で確かめたものは、
        // いまのどの段の読みでもない。
        assertNull(readingOf(DepthNames.BATTLE))
        assertNull(readingOf(DepthNames.STRONG))
        assertNull(readingOf("CHARD-6M"))
    }

    /**
     * いまのどの段の読みでもない名前で確かめた結果（版 1.2 の「攻撃を先まで読む」の "BATTLE"、d2 の途中の組み立ての "CHARD-6M"）には、
     * どの段でも、前の版の読みで確かめたもの、と添える（段の名前では言えない）。名前が空なら、何も添えない。
     */
    @Test
    fun `a check made at a reading no level has any more is said to be from an earlier version`() {
        for (name in listOf(DepthNames.BATTLE, "CHARD-6M")) {
            val s = summary(file(checked(strongerTally, depth = name)))
            for (r in CpuReading.entries) {
                val notes = status(s, r).notes
                assertEquals("$name at $r: $notes", listOf(TrainWords.checkedAtOldReading(r.shortLabel)), notes)
                assertTrue(notes.single(), "前の版の CPU の読みで確かめたもの" in notes.single() && "いまの「${r.shortLabel}」でも同じになるとは限りません" in notes.single())
            }
        }
        // 段の名前で言える確かめ（どの段の名前も）には、この文は出ない。
        for (checkedAt in CpuReading.entries) for (r in CpuReading.entries) {
            val notes = status(summary(file(checked(strongerTally, depth = checkedAt.plan.name))), r).notes
            assertTrue("$checkedAt at $r: $notes", notes.none { "前の版" in it })
        }
        // 名前の無い確かめ（読みの名前の欄が空）には、何も添えない。
        val blank = summary(file(checked(strongerTally, depth = "")))
        for (r in CpuReading.entries) assertTrue("blank at $r: ${status(blank, r).notes}", status(blank, r).notes.isEmpty())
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
        assertTrue(gone.supporting, "もう一度鍛えて確かめが済むと、選べる" in gone.supporting)
    }

    // 覚えたカードがもう1枚も使えないのに、「強くなった」を大きく出し続けない（前の記録は、過ぎた話として残す）。
    @Test
    fun `when every learned card was changed the old verdict is no longer the headline`() {
        val m = model(cards = 3)
        val ids = m.cards.map { it.id }.toSet()
        val edited = lib.copy(cards = lib.cards.map { if (it.id in ids) it.copy(atk = it.atk + 100) else it })
        val withWeights = m.copy(weights = mapOf("incoming" to 0.56))
        for (trained in listOf(m, withWeights)) {
            val s = CpuTraining.summary(edited, file(checked(strongerTally, trained)))
            assertTrue(s.allCardsGone)
            val st = status(s)
            assertEquals("覚えたカードを、いまは使えません", st.headline)
            assertEquals(TrainVerdict.UNKNOWN, st.verdict)
            assertNull(st.record)
            assertTrue(st.detail, "直したか消したため" in st.detail && "もう一度鍛えると" in st.detail)
            assertTrue(st.facts.toString(), "直す前の確かめ" to "237勝 163敗" in st.facts && st.facts.none { it.first == "覚えたカード" })
            assertTrue(st.notes.toString(), st.notes.isEmpty())
        }
        // カードの値のほかに覚えたことが残っていれば、スイッチはそのまま使える。
        assertTrue(trainUse(CpuTraining.summary(edited, file(checked(strongerTally, withWeights)))).on)
        // 1枚も直していなければ、いつもの出し方。
        assertFalse(summary(file(checked(strongerTally, m))).allCardsGone)
    }

    // ---- CPU が2つあるとき（前に強くなった CPU と、新しく覚えた CPU） ------------------------------------------

    @Test
    fun `a newer CPU is described by its own verdict and never as the one in use`() {
        val strong = checked(strongerTally)
        val off = UseChoice(false, strong.model.key)
        fun newer(t: CheckTally) = checked(t, model(cards = 4))
        val few = tally(4) { 9 }.copy(looks = 0)

        // 確かめ終わった CPU を「途中」と言わない。
        val weak = status(summary(file(strong, candidate = newer(weakerTally))))
        assertEquals(TrainWords.KEPT, weak.subject)
        assertEquals("強くなった", weak.headline)
        assertEquals("AI との対戦で、前に強くなった CPU が相手をします。", trainUse(summary(file(strong, candidate = newer(weakerTally)))).supporting)
        assertEquals("新しく覚えた CPU は、確かめで「弱くなった」と出ています（400回）。強くなったと出るまでは、前に強くなった CPU を使います。", weak.newer)
        val same = status(summary(file(strong, candidate = newer(sameTally)))).newer!!
        assertTrue(same, "「はっきりした差は出なかった」と出ています" in same && "途中" !in same)
        val going = status(summary(file(strong, candidate = newer(few)))).newer!!
        assertTrue(going, "確かめている途中です（64回）" in going)
        val undecided = status(summary(file(strong, candidate = newer(tally(10, undecidedPerGroup = 16) { 0 })))).newer!!
        assertTrue(undecided, "勝ち負けがつかず、比べられていません" in undecided && "途中" !in undecided)

        // スイッチを切ってあるときは、どちらかを使うとは言わない。
        for (t in listOf(weakerTally, sameTally, few)) {
            val s = summary(file(strong, candidate = newer(t), use = off))
            assertFalse(s.inUse)
            assertEquals("AI との対戦では、学ぶ前の CPU が相手をします。入にすると、前に強くなった CPU に替わります。", trainUse(s).supporting)
            val note = status(s).newer!!
            assertFalse(note, "使います" in note)
            assertTrue(note, "上の結果と下のスイッチは、前に強くなった CPU のものです" in note)
        }
    }

    @Test
    fun `the result of a newer CPU names both CPUs and gives the right reason`() {
        val strong = checked(strongerTally)
        val off = UseChoice(false, strong.model.key)
        for (t in listOf(weakerTally, sameTally, tally(4) { 9 }.copy(looks = 0))) {
            val newer = checked(t, model(cards = 4))
            val used = trainOutcome(finished(newer), summary(file(strong, candidate = newer)), usedBefore = true)
            assertEquals(TrainWords.NEWER, used.subject)
            assertEquals("AI との対戦では、前に強くなった CPU をそのまま使います。", used.lines.last())
            // スイッチが切：理由はスイッチ。入れて使われるのは、今回の CPU ではなく前の CPU。
            val unused = trainOutcome(finished(newer), summary(file(strong, candidate = newer, use = off)))
            assertEquals("「鍛えた CPU を使う」が切なので、AI との対戦では学ぶ前の CPU を使います。入にすると、前に強くなった CPU を使います。", unused.lines.last())
            // 言ったとおり：スイッチを入れると、前の CPU（3枚）が使われる。
            val turnedOn = CpuTraining.tuningFor(lib, file(strong, candidate = newer, use = UseChoice(true, strong.model.key)))
            assertEquals(strong.model.cards.map { it.id }.toSet(), turnedOn!!.cards.keys)
        }
        // CPU が1つだけなら、名前は付けない。
        assertNull(trainOutcome(finished(strong), summary(file(strong))).subject)

        // 結果の箱が新しい CPU の話をしているときは、「いまの状態」で同じ知らせを繰り返さない。判定と記録は、別の CPU のものなので両方出す。
        val newer = checked(weakerTally, model(cards = 4))
        val s = summary(file(strong, candidate = newer))
        val done = screen(s, finished(newer), running = false, mine = true)
        assertNull(done.newerNote)
        assertTrue(done.statusVerdictShown)
        assertEquals(TrainWords.KEPT, done.status.subject)
        // 開き直したあと・途中で止めたあとは、知らせで言う。
        assertNotNull(screen(s, finished(newer), running = false, mine = false).newerNote)
        val stopped = TrainingProgress(phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED, games = 64)
        assertNotNull(screen(s, stopped, running = false, mine = true).newerNote)
    }

    // ---- 使っていた CPU を使わなくなったとき -------------------------------------------------------------------

    @Test
    fun `when the CPU in use is dropped the result says so`() {
        val m = model(cards = 12)
        val few = tally(4) { 9 }.copy(looks = 0)
        val start = CpuTrainingFile(totals = TrainingTotals(games = 1600, sessions = 1))
        fun outcome(before: CpuTrainingFile, after: CpuTrainingFile, of: TrainedModel): TrainOutcome {
            assertTrue(summary(before).inUse)
            assertFalse(summary(after).inUse)
            return trainOutcome(finished(after.checkedOf(of), checkGames = 64), summary(after), usedBefore = summary(before).inUse)
        }
        val back = "鍛えた CPU を使うのをやめ、学ぶ前の CPU に戻しました。"
        val offer = "下の「鍛えた CPU を使う」で、使うこともできます。"

        // 読みの設定を替えて、同じ CPU を少しだけ確かめ直した。
        val strong = start.withCheck(m, DepthNames.OFF, strongerTally, 1)
        assertEquals("まだ確かめが足りないので、$back$offer", outcome(strong, strong.withCheck(m, DepthNames.BATTLE, few, 2), m).lines.last())
        // 替えた読みでは、差が見えなかった・弱いと出た。
        assertEquals("強くなったとは出なかったので、$back$offer", outcome(strong, strong.withCheck(m, DepthNames.BATTLE, sameTally, 2), m).lines.last())
        assertEquals("弱くなったと出たので、$back", outcome(strong, strong.withCheck(m, DepthNames.BATTLE, weakerTally, 2), m).lines.last())
        // 自分で使うことにした CPU が、新しい CPU に替わった（選択は既定に戻る）。
        val chosen = start.withCheck(m, DepthNames.OFF, sameTally, 1).copy(use = UseChoice(true, m.key))
        val m2 = model(cards = 14)
        assertEquals("まだ確かめが足りないので、$back$offer", outcome(chosen, chosen.withCheck(m2, DepthNames.OFF, few, 2), m2).lines.last())

        // 結果を見ながらスイッチを入れ、また切った：理由はスイッチに替わる。
        val redone = strong.withCheck(m, DepthNames.BATTLE, few, 2).copy(use = UseChoice(false, m.key))
        assertEquals(
            "「鍛えた CPU を使う」が切なので、AI との対戦では学ぶ前の CPU を使います。",
            trainOutcome(finished(redone.checkedOf(m), checkGames = 64), summary(redone), usedBefore = true).lines.last()
        )

        // 前から使っていなかったなら、「戻した」とも「これまでどおり」とも言わない。
        val first = start.withCheck(m, DepthNames.OFF, few, 1)
        assertEquals("AI との対戦では、学ぶ前の CPU を使います。", trainOutcome(finished(first.checkedOf(m), checkGames = 64), summary(first)).lines.last())
        // 画面全体の状態にも伝わる。
        val after = strong.withCheck(m, CpuReading.BATTLE.plan.name, few, 2)
        val shown = trainScreenModel(summary(after), CpuReading.BATTLE, finished(after.checkedOf(m)), false, true, false, false, null, 15, now, zone, usedBefore = true)
        assertTrue(shown.outcome!!.lines.toString(), back in shown.outcome!!.lines.last())
    }

    // ---- 書けない端末 -----------------------------------------------------------------------------------------

    @Test
    fun `a write that fails is reported and leaves the record as it was`() {
        val d = dir()
        CpuTrainingStore(d).update { CpuTrainingFile().withCheck(model(), DepthNames.OFF, strongerTally, 1) }
        val holder = CpuTrainingHolder(d) { lib }
        assertTrue(holder.summary().inUse)
        // 空きの無い端末：書くと落ちる。
        val full = CpuTrainingStore(d) { _, _ -> throw java.io.IOException("No space left on device") }
        CpuTrainingHolder::class.java.getDeclaredField("store").apply { isAccessible = true }.set(holder, full)
        runBlocking {
            assertFalse(changeTrainingFile { holder.setUse(false) })
            assertTrue("スイッチは元のまま", holder.summary().inUse)
            // 書けるようになれば、同じ操作で替わる。
            CpuTrainingHolder::class.java.getDeclaredField("store").apply { isAccessible = true }.set(holder, CpuTrainingStore(d))
            assertTrue(changeTrainingFile { holder.setUse(false) })
            assertFalse(holder.summary().inUse)
            // 消すのに失敗したときも、落ちない。
            assertFalse(changeTrainingFile { throw java.io.IOException("cannot delete") })
        }
        val m = trainScreenModel(holder.summary(), CpuReading.NORMAL, null, false, false, false, false, null, 15, now, zone, fileTrouble = TrainWords.USE_NOT_SAVED)
        assertEquals(TrainWords.USE_NOT_SAVED, m.fileTrouble)
        assertTrue(TrainWords.USE_NOT_SAVED, "空きを増やして" in TrainWords.USE_NOT_SAVED)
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
        assertTrue(slow[0], "1分に3回ほど" in slow[0] && "ほとんど鍛えられません" in slow[0])
        assertTrue(minutesNotes(summary(file(null, games = 4, speed = 0.4)), 60)[0].contains("1分に1回足らず"))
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
        assertEquals(listOf("今回の対戦" to "320回", "これまでの合計" to "1,280回"), training.facts)
        assertEquals("止める（ここまでを残す）", training.stopLabel)
        assertTrue(training.notes.isEmpty())
        // 何かを覚えはじめる目安に届くまでは、そう言う。もう覚えたなら言わない。
        val early = TrainingProgress(phase = TrainingPhase.TRAINING, games = 96, trainingGames = 96, totalGames = 96)
        assertEquals(listOf(TrainWords.FIRST_LEARNED), trainRun(early).notes)
        assertTrue(trainRun(early.copy(championChanged = true)).notes.isEmpty())
        assertEquals(0.2f, training.fraction, 1e-6f)
        assertFalse(training.checking)
        assertTrue(training.stopNote, "覚えたことは残ります" in training.stopNote)

        val checking = trainRun(base.copy(phase = TrainingPhase.CHECKING, elapsedMillis = 700_000, leftMillis = 200_000, games = 900, trainingGames = 700, checkGames = 200, checkGroups = 12))
        assertEquals("確かめています", checking.phaseLine)
        assertEquals("学ぶ前の CPU と対戦して、強くなったかを見ています。", checking.phaseDetail)
        assertEquals(listOf("今回の対戦" to "900回", "うち確かめ" to "200回"), checking.facts)
        assertTrue(checking.checking)
        // 確かめの途中で止めると数えない、と先に言う。ボタンも「ここまでを残す」とは言わない。
        assertTrue(checking.stopNote, "いま止めると、今回の確かめは数えません" in checking.stopNote)
        assertEquals("止める", checking.stopLabel)

        assertEquals("1分足らず", leftTime(59_000))
        assertEquals("約1分", leftTime(60_000))
        assertEquals("約2分", leftTime(60_001))
        assertEquals("1分足らず", leftTime(-5))
    }

    @Test
    fun `no win or loss of a running check is shown anywhere`() {
        // 中身の側は確かめの間は 0 を渡すが、万一数が入っていても、画面の文には出さない。
        val p = TrainingProgress(
            phase = TrainingPhase.CHECKING, budgetMillis = 900_000, elapsedMillis = 800_000, leftMillis = 100_000,
            games = 1000, trainingGames = 700, checkGames = 300, checkGroups = 18, checkWins = 171, checkLosses = 129
        )
        val run = trainRun(p)
        val all = listOf(run.phaseLine, run.phaseDetail, run.leftLine, run.stopNote, run.stopLabel) + run.notes + run.facts.map { "${it.first} ${it.second}" }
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
        assertTrue(trainRun(a.copy(reason = TrainingTexts.ONE_DECK)).notes.first().contains("同じデッキどうし"))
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
        assertEquals("学ぶ前の CPU に 237勝 163敗", o1.record)
        assertTrue(o1.lines.toString(), o1.lines.any { it == "これからの AI との対戦では、この鍛えた CPU を使います。" })
        assertEquals(listOf("今回の対戦" to "1,100回", "うち確かめ" to "320回"), o1.facts)
        // 記録（400回）は、今回の確かめ（320回）より多い：前回までの分も足してある、と断る。今回だけなら断らない。
        assertEquals("前回までの確かめも足した数です。", o1.recordNote)
        assertNull(trainOutcome(finished(strong, checkGames = 400), summary(file(strong))).recordNote)
        assertEquals("前回までの確かめの数です。", trainOutcome(finished(strong, checkGames = 0), summary(file(strong))).recordNote)
        assertNull(o1.refusal)

        val same = checked(sameTally)
        val o2 = trainOutcome(finished(same), summary(file(same)))
        assertEquals("はっきりした差は出ませんでした", o2.headline)
        assertEquals("学ぶ前の CPU に 199勝 201敗", o2.record)
        assertTrue(o2.lines.toString(), o2.lines.any { "強くなったとは出なかったので、AI との対戦では学ぶ前の CPU を使います" in it && "鍛えた CPU を使う" in it })

        val weak = checked(weakerTally)
        val o3 = trainOutcome(finished(weak), summary(file(weak)))
        assertEquals("弱くなりました", o3.headline)
        assertEquals("学ぶ前の CPU に 162勝 238敗", o3.record)
        assertTrue(o3.lines.toString(), o3.lines.any { it == "弱くなったと出たので、AI との対戦では学ぶ前の CPU を使います。" })

        // 強いと出た前の CPU があり、新しい CPU はまだそう出ていない：前の CPU を使い続ける。
        val newer = checked(sameTally, model(cards = 4))
        val o4 = trainOutcome(finished(newer), summary(file(strong, candidate = newer)))
        assertEquals("はっきりした差は出ませんでした", o4.headline)
        assertTrue(o4.lines.toString(), o4.lines.any { it == "AI との対戦では、前に強くなった CPU をそのまま使います。" })

        // プレイヤーが「使う」を選んでいる。
        val o5 = trainOutcome(finished(same), summary(file(same, use = UseChoice(true, same.model.key))))
        assertTrue(o5.lines.toString(), o5.lines.any { "「鍛えた CPU を使う」が入なので" in it })
        // 強いと出たが、プレイヤーが切っている。
        val o6 = trainOutcome(finished(strong), summary(file(strong, use = UseChoice(false, strong.model.key))))
        assertTrue(o6.lines.toString(), o6.lines.any { "「鍛えた CPU を使う」が切なので" in it })

        // 何も覚えなかった回：確かめは無い。
        val o7 = trainOutcome(finished(null, games = 96, checkGames = 0), summary(file(null, games = 96, sessions = 1)))
        assertEquals(TrainVerdict.UNKNOWN, o7.verdict)
        assertEquals("まだ何も覚えていません", o7.headline)
        assertNull(o7.record)
        assertNull(o7.recordNote)
        assertTrue(o7.lines.toString(), o7.lines.any { "学ぶ前の CPU と同じ" in it })
        assertTrue(o7.lines.toString(), o7.lines.any { it == "AI との対戦では、学ぶ前の CPU を使います。" })
        assertEquals(listOf("今回の対戦" to "96回"), o7.facts)

        // カードを直して、新しい CPU がまだ無い・確かめが1つもそろわなかった回：前の CPU のことを「まだ覚えていない」とは言わない。
        val o8 = trainOutcome(finished(null, checkGames = 0), summary(file(strong)))
        assertEquals("まだ分かりません", o8.headline)
        assertEquals("新しく覚えた CPU の確かめは、まだできていません。", o8.lines.first())
        assertEquals("AI との対戦では、前に鍛えた CPU を使い続けます。", o8.lines.last())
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
        assertTrue(oc.lines.toString(), oc.lines.any { it == "確かめの途中だったので、今回の確かめは数えていません。" })
        assertNull(oc.record)

        // 裏へ回ったので止めた：そう言う。
        val oh = trainOutcome(stopped, s, hidden = true)
        assertEquals(TrainWords.HIDDEN_STOP, oh.lines.first())
        // 電源ボタンで画面を消したときも、ここへ来る。
        assertTrue(TrainWords.HIDDEN_STOP, TrainWords.HIDDEN_STOP.startsWith("画面が消えたか"))
        assertTrue(TrainWords.DEVICE_NOTE, "画面を消したり、ほかのアプリに切り替えたりすると止まります" in TrainWords.DEVICE_NOTE)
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
        assertTrue(refused.lines.isEmpty() && refused.facts.isEmpty())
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
        assertEquals("鍛えている間は、切り替えられません。", m.use.supporting)
        // 前の確かめの結果があれば、鍛えている間も「いまの状態」を出す。まだ無ければ出さない（「次に鍛えるときに確かめます」と、
        // 鍛えている最中に言わないように）。
        assertTrue(m.statusShown)
        assertFalse(screen(summary(file(null, games = 208, sessions = 1)), p, running = true, mine = true).statusShown)
        assertTrue(screen(summary(file(null, games = 208, sessions = 1)), null, running = false, mine = false).statusShown)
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

    // 段が替わるたびに、画面はいちばん上から見せ直す（進み具合も結果も、頁のいちばん上にある）。
    @Test
    fun `the page changes when a session starts, ends or was interrupted`() {
        val s = summary(file(checked(sameTally)))
        val p = TrainingProgress(phase = TrainingPhase.TRAINING, budgetMillis = 900_000, games = 32)
        assertEquals(TrainPage.READY, screen(s, null, running = false, mine = false).page)
        assertEquals(TrainPage.RUNNING, screen(s, p, running = true, mine = true).page)
        assertEquals(TrainPage.RUNNING, screen(s, p.copy(phase = TrainingPhase.CHECKING), running = true, mine = true).page)
        assertEquals(TrainPage.ENDED, screen(s, finished(checked(sameTally)), running = false, mine = true).page)
        assertEquals(TrainPage.ENDED, screen(s, p.copy(phase = TrainingPhase.STOPPED, reason = TrainingTexts.STOPPED), running = false, mine = true).page)
        assertEquals(TrainPage.ENDED, screen(s, null, running = false, mine = true, open = true).page)
        // 前に開いたときの回の結果は出さないので、始める前の頁。
        assertEquals(TrainPage.READY, screen(s, finished(checked(sameTally)), running = false, mine = false).page)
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
        assertEquals("止めて戻る", q.stop)
        assertTrue(q.message, "覚えたことは残ります" in q.message)
        assertFalse("確かめ" in q.message)
        val checking = leaveQuestion(checking = true, leftMillis = 170_000)
        assertTrue(checking.message, "残り 約3分" in checking.message && "今回の確かめは数えません" in checking.message)
        // 確かめの途中の「止める」も、同じことを聞く。
        val stop = stopCheckQuestion(leftMillis = 30_000)
        assertEquals("止める", stop.stop)
        assertTrue(stop.message, "残り 1分足らずで終わります" in stop.message && "今回の確かめは数えません" in stop.message)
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
    fun `the duel setup line speaks only when something differs from the default`() {
        fun line(trained: Boolean, reading: CpuReading, ever: Boolean) = duelCpuLine(DuelCpu(CpuTuning.NEUTRAL, trained, reading), ever)
        // 設定を替えたことも鍛えたことも無い人には、何も言わない。
        assertNull(line(trained = false, CpuReading.NORMAL, ever = false))
        // 既定でない読みは、設定の名前で「読み「…」」と言う。
        assertEquals("相手の AI：読み「じっくり」", line(trained = false, CpuReading.BATTLE, ever = false))
        assertEquals("相手の AI：読み「はやい」", line(trained = false, CpuReading.FAST, ever = false))
        assertEquals("相手の AI：鍛えた CPU", line(trained = true, CpuReading.NORMAL, ever = true))
        assertEquals("相手の AI：鍛えた CPU・読み「じっくり」", line(trained = true, CpuReading.BATTLE, ever = true))
        assertEquals("相手の AI：鍛えた CPU・読み「はやい」", line(trained = true, CpuReading.FAST, ever = true))
        // 鍛えたことはあるが使っていないときは、使っていないと分かるように言う。
        assertEquals("相手の AI：学ぶ前の CPU", line(trained = false, CpuReading.NORMAL, ever = true))
        assertEquals("相手の AI：学ぶ前の CPU・読み「じっくり」", line(trained = false, CpuReading.BATTLE, ever = true))
        assertEquals("相手の AI：学ぶ前の CPU・読み「はやい」", line(trained = false, CpuReading.FAST, ever = true))
        // 短い言い方は、設定の選択肢の名前と同じ（どの段にも「（実験）」は付かない）。
        for (r in CpuReading.entries) assertEquals(r.label, r.shortLabel)

        // 何も鍛えていない端末では、いまの設定のとおりに言い、鍛えた記録のフォルダーも作らない。
        val home = dir()
        val repo = LibraryRepository(home, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
        fun line() = duelCpuLine(repo.duelCpu(), repo.training.summary().trained)
        assertNull(line())
        repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) }
        assertEquals("相手の AI：読み「じっくり」", line())
        repo.updateSettings { it.copy(cpuReading = CpuReading.FAST) }
        assertEquals("相手の AI：読み「はやい」", line())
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
            TrainWords.INTERRUPTED, TrainWords.READING_NOTE, TrainWords.FORGET_MESSAGE, TrainWords.INTRO_SHORT,
            TrainWords.FIRST_LEARNED, TrainWords.USE_NOT_SAVED, TrainWords.NOT_FORGOTTEN, TrainWords.SPEED_UNKNOWN
        )
        val newer = checked(weakerTally, model(cards = 4))
        val files = listOf(strong, same, weak).map { file(it) to it } + listOf(
            file(null, games = 96, sessions = 1) to null,
            file(null, games = 40, sessions = 1, speed = 3.2) to null,
            file(checked(tally(4) { 9 }.copy(looks = 0))) to checked(tally(4) { 9 }.copy(looks = 0)),
            file(strong, candidate = newer) to newer,
            file(strong, candidate = newer, use = UseChoice(false, strong.model.key)) to newer,
            // いまのどの段の読みでもない名前で確かめたもの（前の版の読み）。
            file(checked(strongerTally, depth = DepthNames.BATTLE)) to checked(strongerTally, depth = DepthNames.BATTLE)
        )
        for ((f, c) in files) {
            val s = summary(f)
            val st = status(s, CpuReading.BATTLE)
            texts += listOf(st.headline, st.detail) + st.notes + listOfNotNull(st.record, st.newer, st.subject) + trainUse(s).supporting
            texts += st.facts.map { "${it.first} ${it.second}" }
            for (used in listOf(false, true)) {
                val o = trainOutcome(finished(c), s, usedBefore = used)
                texts += listOf(o.headline) + o.lines + listOfNotNull(o.record, o.recordNote) + o.facts.map { "${it.first} ${it.second}" }
            }
            for (m in listOf(5, 15, 60)) texts += minutesNotes(s, m)
        }
        texts += minutesNotes(never, 15)
        texts += minutesNotes(summary(file(null, games = 96, speed = 20.0)), 5)
        texts += trainRefusal(TrainingTexts.tooManyVoids(40, 12)).text
        for (phase in TrainingPhase.entries) {
            texts += trainRun(TrainingProgress(phase = phase)).let { r -> listOf(r.phaseLine, r.phaseDetail, r.stopNote) + r.notes + r.facts.map { "${it.first} ${it.second}" } }
        }
        texts += leaveQuestion(true).message
        texts += stopCheckQuestion(60_000).message
        for (r in CpuReading.entries) texts += TrainWords.checkedAtOldReading(r.shortLabel)
        texts += listOf(
            HelpCpu.READING_WHERE, HelpCpu.READING_FAST, HelpCpu.READING_NORMAL, HelpCpu.READING_DEEP, HelpCpu.READING_EFFECT,
            HelpCpu.READING_LIMIT, HelpCpu.WIN_NOW,
            HelpCpu.TRAIN_WHAT, HelpCpu.TRAIN_TIME, HelpCpu.TRAIN_CHECK, HelpCpu.TRAIN_USE, HelpCpu.TRAIN_SMALL, HelpCpu.TRAIN_EDITED
        )
        val banned = listOf("SPSA", "重み", "信頼区間", "有意", "α", "王者", "挑戦者", "勝率", "ポイント", "強い CPU", "最強", "必ず強く", "変わりませんでした", "変わらなかった", "局", "打つ", "打て", "打っ", "値")
        // 止めたいのは、対戦を「打つ」「局」と数える作り手の言葉。CPU が「手を打つ」は、設定のシートの「演出の速さ」の文
        // （「CPU が次の手を打つまでの間」）と同じ、ふだんの言い方なので、その言い回しだけは数えない（遊び方の READING_LIMIT）。
        for (t in texts) for (w in banned) assertFalse("「$w」が出ている: $t", w in t.replace("手を打つ", "手を・"))
        // 少しだけ・変わらないことも・弱くなることも、と必ず言う。
        assertTrue(TrainWords.HONEST.contains("少しだけ") && TrainWords.HONEST.contains("変わらない") && TrainWords.HONEST.contains("弱くなる"))
        // 確かめても分からないことがある、まで言う（見える差は、対戦の数で決まる）。
        assertTrue(TrainWords.HONEST.contains("確かめても、どれだったかは分かりません") && HelpCpu.TRAIN_SMALL.contains("確かめても見分けられない"))
        // 設定の下の文は、段ごとに何を読むかだけで、手強さは約束しない（どれだけ違うかは遊び方に書く）。3つの段を設定の名前で言い、
        // 「はやい」は読まない、「じっくり」は CPU の番が長くなることがある、変わるのは次の対戦から、まで言う。
        for (r in CpuReading.entries) assertTrue(r.name, TrainWords.READING_NOTE.contains("「${r.shortLabel}」"))
        assertTrue(TrainWords.READING_NOTE.contains("「${CpuReading.FAST.shortLabel}」は読みません"))
        assertTrue(TrainWords.READING_NOTE.contains("CPU の番が長くなることがあります"))
        assertTrue(TrainWords.READING_NOTE.contains("次に始める AI との対戦から変わります"))
        assertFalse(TrainWords.READING_NOTE, TrainWords.READING_NOTE.contains("強"))
    }
}
