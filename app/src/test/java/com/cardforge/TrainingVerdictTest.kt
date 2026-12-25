package com.cardforge

import com.cardforge.game.CpuDepth
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.DepthNames
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingLoad
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.TrainingTexts
import com.cardforge.model.Library
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * 「CPUを鍛える」の判定の約束（独立の確かめ pc の PC-1・PC-2・PC-3）。
 *
 * - PC-1：判定の α はファイルの通しの番号で決まる。王者が替わっても、確かめの深さを替えても、1つ目の判定（α = 0.025）に
 *   戻らない。深さを替えても、前の深さの池は捨てない。
 * - PC-2：途中で止めた確かめは判定せず、池にも足さない（使う CPU も変えない）。種は使ったものとして二度使わない。確かめの途中の
 *   勝ち負けは進み具合に出さない。
 * - PC-3：組は足りているのに1局も決着しない確かめは、「局がまだ少ない」ではなく、比べられなかったと言い、もう確かめない。
 * - 版 1 のファイルは、残っている池の判定の数を使ったものとして読み替える。判定の番号が通しの数を超えるファイルは使わない。
 */
class TrainingVerdictTest {

    private val starter by lazy { LearnLibraries.byName("starter") }
    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("cpu-verdict").toFile().also { it.deleteOnExit() }
    private fun library(): Library = starter.library.copy(decks = starter.trainDecks)

    private fun session(lib: Library, store: CpuTrainingStore, groups: Int?, runner: DuelRunner, depth: CpuDepth = CpuDepth.OFF, workers: Int = 2) =
        CpuTrainingSession(lib, store, TrainingRequest(600_000, depth, 0, groups, true), workers, small, runner, TrainingClock.SYSTEM, GameLimits())

    /** 王者がカードの値を学んだファイル（[sign] で値の向きを替えると、別の王者）。 */
    private fun storeWithChampion(lib: Library, store: CpuTrainingStore = CpuTrainingStore(dir()), sign: Double = 1.0): CpuTrainingStore {
        val core = TrainingCore(lib, lib.decks, null, small)
        val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 * sign else 0.0 }
        store.update { f -> f.copy(trainer = core.snapshot.copy(current = x, champion = x, games = 100)) }
        return store
    }

    private fun file(store: CpuTrainingStore) = (store.load() as TrainingLoad.Ok).file

    private fun trainedSeat(spec: com.cardforge.learn.GameSpec) = if (spec.seat0.cards.isNotEmpty()) 0 else 1

    /** 差の無い CPU：勝つ席は種と先攻だけで決まる（席を入れ替えた2局は分ける）。一部は鍛えた CPU・学ぶ前の CPU の2勝。 */
    private val evenRunner = DuelRunner { _, spec, guard ->
        guard()
        val ts = trainedSeat(spec)
        val h = java.lang.Long.hashCode(spec.seed * 0x9E3779B97F4A7C15uL.toLong() + spec.first)
        when (Math.floorMod(h, 10)) {
            0 -> if (ts == 0) GameOutcome.SEAT0 else GameOutcome.SEAT1
            1 -> if (ts == 0) GameOutcome.SEAT1 else GameOutcome.SEAT0
            in 2..5 -> GameOutcome.SEAT0
            else -> GameOutcome.SEAT1
        }
    }

    /** 鍛えた CPU がいつも勝つ（[wins]）か、いつも負ける。 */
    private fun always(wins: Boolean) = DuelRunner { _, spec, guard ->
        guard()
        if ((trainedSeat(spec) == 0) == wins) GameOutcome.SEAT0 else GameOutcome.SEAT1
    }

    // -----------------------------------------------------------------------------------------------------------------
    // PC-1
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `switching the check depth keeps each depth's pool and every verdict takes the file's next alpha`() {
        val lib = library()
        val store = storeWithChampion(lib)
        val seen = ArrayList<String>()
        for ((i, d) in listOf(CpuDepth.OFF, CpuDepth.BATTLE, CpuDepth.OFF, CpuDepth.BATTLE).withIndex()) {
            val p = runBlocking { session(lib, store, 10, evenRunner, d).run() }
            assertEquals(TrainingPhase.FINISHED, p.phase)
            val f = file(store)
            val play = f.play!!
            seen += "${play.depth}: groups ${play.tally.groups} look ${play.tally.looks} ${play.verdict}; others ${play.otherDepths.mapValues { it.value.groups }}"
            // 判定ごとに、ファイルの通しの番号が1つ進む（深さが替わっても 1 に戻らない）。
            assertEquals(seen.toString(), i + 1, f.looks)
            assertEquals(seen.toString(), i + 1, play.tally.looks)
            assertEquals(play.tally.verdictAt(i + 1), play.verdict)
        }
        println("TrainingVerdictTest depth switching: $seen")
        val play = file(store).play!!
        assertEquals(DepthNames.BATTLE, play.depth)
        // BATTLE の池は 2 回分（OFF の回をはさんでも捨てない）、OFF の池も 2 回分残る。
        assertEquals(20, play.tally.groups)
        assertEquals(20, play.otherDepths.getValue(DepthNames.OFF).groups)
        assertEquals(3, play.otherDepths.getValue(DepthNames.OFF).looks)
        assertEquals(setOf(DepthNames.OFF), play.otherDepths.keys)
        // 読み直しても同じ（判定は数から計算し直して合う）。
        assertEquals(play, (CpuTrainingStore.decode(CpuTrainingFile.encode(file(store))) as TrainingLoad.Ok).file.play)
    }

    /** 1つ目の判定（α_1）なら「強い」、2つ目（α_2）なら「差は見えない」になる数。 */
    private fun borderline(): CheckTally {
        for (extra in 0..40) {
            // 12 組：多くは 8 勝 8 敗、いくつかの組だけ 12 勝 4 敗。
            for (strong in 1..12) {
                var t = CheckTally()
                repeat(12) { g -> t = t.plusGroup(if (g < strong) 12 else 8 + (if (g % 3 == extra % 3) 1 else 0), 16, 16) }
                if (t.verdictAt(1) == CheckVerdict.STRONGER && t.verdictAt(2) == CheckVerdict.NO_DIFFERENCE) return t
            }
        }
        error("no borderline tally")
    }

    private fun model(v: Double) = TrainedModel(cards = listOf(TrainedCard("c1", "p1", field = v)), games = 100)

    @Test
    fun `a new champion does not start again at the first alpha`() {
        val t = borderline()
        val a = model(10.0)
        val b = model(20.0)
        // 1つ目の判定：王者 A、差は見えない（同じ数でも、1つ目なら「強い」だった）。
        val even = List(12) { 8 }.fold(CheckTally()) { acc, w -> acc.plusGroup(w, 16, 16) }
        val f1 = CpuTrainingFile().withCheckForTest(a, DepthNames.OFF, even)
        assertEquals(1, f1.looks)
        assertEquals(CheckVerdict.NO_DIFFERENCE, f1.play!!.verdict)
        // 新しい王者 B の最初の確かめは、ファイルの 2 つ目の判定：α_2 で「差は見えない」。前の作り（王者ごとに 1 から）なら「強い」。
        val f2 = f1.withCheckForTest(b, DepthNames.OFF, t)
        assertEquals(2, f2.looks)
        assertEquals(2, f2.play!!.tally.looks)
        assertEquals(b.key, f2.play!!.model.key)
        assertEquals(CheckVerdict.NO_DIFFERENCE, f2.play!!.verdict)
        assertEquals(CheckVerdict.STRONGER, t.lookedAt(1).verdict())
        assertFalse(f2.useTrained)
        // 同じ王者を別の深さで初めて確かめても、3 つ目の判定。
        val f3 = f2.withCheckForTest(b, DepthNames.BATTLE, t)
        assertEquals(3, f3.play!!.tally.looks)
        assertEquals(CheckVerdict.NO_DIFFERENCE, f3.play!!.verdict)
        assertEquals(t.groups, f3.play!!.otherDepths.getValue(DepthNames.OFF).groups)
        // 組が足りない確かめは判定しない（番号も進まない）。
        val few = List(3) { 16 }.fold(CheckTally()) { acc, w -> acc.plusGroup(w, 16, 16) }
        val f4 = f3.withCheckForTest(model(30.0), DepthNames.OFF, few)
        assertEquals(3, f4.looks)
        assertNull(f4.play!!.verdict)
    }

    @Test
    fun `a session's verdict for a new champion uses the file's next look`() {
        val lib = library()
        val store = storeWithChampion(lib)
        runBlocking { session(lib, store, 10, evenRunner).run() }
        assertEquals(1, file(store).looks)
        // 王者が替わる。
        storeWithChampion(lib, store, sign = -1.0)
        val p = runBlocking { session(lib, store, 10, always(true)).run() }
        assertEquals(TrainingPhase.FINISHED, p.phase)
        val f = file(store)
        assertEquals(2, f.looks)
        assertEquals(2, p.result!!.tally.looks)
        assertEquals(CheckVerdict.STRONGER, f.play!!.verdict)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // PC-2
    // -----------------------------------------------------------------------------------------------------------------

    /** 鍛えた CPU が最初の 9 組だけ勝ち越す（たまたま勝ちが先行した、を作る）。そのあとは差なし。使った種を数える。 */
    private class LuckyStart(val seeds: MutableSet<Long> = ConcurrentHashMap.newKeySet()) : DuelRunner {
        override fun play(library: Library, spec: com.cardforge.learn.GameSpec, guard: () -> Unit): GameOutcome {
            guard()
            seeds += spec.seed
            val ts = if (spec.seat0.cards.isNotEmpty()) 0 else 1
            val group = (spec.seed - TrainingCore.CHECK_SEED_BASE) / 4
            if (group >= 9) return if (spec.first == 0) GameOutcome.SEAT0 else GameOutcome.SEAT1
            val h = Math.floorMod(java.lang.Long.hashCode(spec.seed * 0x2545F4914F6CDD1DL + spec.first * 7), 8)
            return if ((h < 6) == (ts == 0)) GameOutcome.SEAT0 else GameOutcome.SEAT1
        }
    }

    @Test
    fun `a check the player stops is not judged, not pooled and its live wins are not shown`() {
        val lib = library()
        val store = storeWithChampion(lib)
        val lucky = LuckyStart()
        val s = session(lib, store, null, lucky, workers = 1)
        val (atStop, p) = runBlocking {
            val job = s.start(CoroutineScope(Dispatchers.Default))
            // プレイヤーは進み具合を見て止める：勝ち越していても、進み具合には勝ち負けが出ない。
            val seen = s.progress.first { it.phase == TrainingPhase.CHECKING && it.checkGroups >= 9 || it.finished }
            s.stop()
            job.join()
            seen to s.progress.value
        }
        assertEquals(TrainingPhase.CHECKING, atStop.phase)
        assertEquals("live wins shown during the check", 0, atStop.checkWins)
        assertEquals("live losses shown during the check", 0, atStop.checkLosses)
        assertEquals(TrainingPhase.STOPPED, p.phase)
        assertEquals(TrainingTexts.STOPPED_WHILE_CHECKING, p.reason)
        assertEquals(0, p.checkWins)
        assertNull(p.result)
        val f = file(store)
        // 判定しない・池に足さない・使う CPU は無いまま。種は使ったものとして進む。
        assertNull(f.play)
        assertNull(f.candidate)
        assertEquals(0, f.looks)
        assertNull(CpuTraining.tuningFor(lib, store))
        val used = lucky.seeds.maxOf { (it - TrainingCore.CHECK_SEED_BASE) / 4 } + 1
        assertTrue("seeds used ${f.nextCheckGroup} < played $used", f.nextCheckGroup >= used)
        assertTrue(f.nextCheckGroup >= 9)

        // 次の、時間いっぱいまで打った確かめ：止めた回の組は入らず、種は一つも重ならない。
        val later = LuckyStart()
        val q = runBlocking { session(lib, store, 10, later).run() }
        assertEquals(TrainingPhase.FINISHED, q.phase)
        assertTrue("a seed was played twice", lucky.seeds.intersect(later.seeds).isEmpty())
        val g = file(store)
        assertEquals(10, g.play!!.tally.groups)
        assertEquals(1, g.looks)
        // 数えた確かめの勝ち負けは、終わってから出る。
        assertEquals(g.play!!.tally.wins, q.checkWins)
        assertEquals(g.play!!.tally.losses, q.checkLosses)
        assertTrue(q.checkWins + q.checkLosses > 0)
    }

    @Test
    fun `a stopped check leaves the cpu in use and its pool as they were`() {
        val lib = library()
        val store = storeWithChampion(lib)
        runBlocking { session(lib, store, 10, always(true)).run() }
        val before = file(store)
        assertEquals(CheckVerdict.STRONGER, before.play!!.verdict)
        // 同じ王者を、負け続ける確かめで確かめ、途中で止める。
        val s = session(lib, store, null, always(false), workers = 1)
        runBlocking {
            val job = s.start(CoroutineScope(Dispatchers.Default))
            s.progress.first { it.phase == TrainingPhase.CHECKING && it.checkGroups >= 9 || it.finished }
            s.stop()
            job.join()
        }
        val after = file(store)
        assertEquals(TrainingPhase.STOPPED, s.progress.value.phase)
        assertEquals(before.play, after.play)
        assertEquals(before.looks, after.looks)
        assertTrue(after.nextCheckGroup > before.nextCheckGroup)
        assertNotNull(CpuTraining.tuningFor(lib, store))
    }

    @Test
    fun `cancelling the owner's scope during a check judges nothing`() {
        val lib = library()
        val store = storeWithChampion(lib)
        val lucky = LuckyStart()
        val s = session(lib, store, null, lucky, workers = 1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        runBlocking {
            val job = s.start(scope)
            s.progress.first { it.phase == TrainingPhase.CHECKING && it.checkGroups >= 9 || it.finished }
            job.cancelAndJoin()
        }
        assertEquals(TrainingPhase.STOPPED, s.progress.value.phase)
        assertEquals(TrainingTexts.STOPPED_WHILE_CHECKING, s.progress.value.reason)
        val f = file(store)
        assertNull(f.play)
        assertEquals(0, f.looks)
        assertTrue(f.nextCheckGroup >= 9)
    }

    // -----------------------------------------------------------------------------------------------------------------
    // PC-3
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    fun `a check whose games are all undecided says so and is not repeated`() {
        val lib = library()
        val store = storeWithChampion(lib)
        val draws = DuelRunner { _, _, guard -> guard(); GameOutcome.UNDECIDED }
        runBlocking { session(lib, store, 12, draws).run() }
        val f = file(store)
        assertEquals(192, f.play!!.tally.games)
        assertNull(f.play!!.verdict)
        assertEquals(0, f.looks)
        val s = CpuTraining.summary(lib, store)
        println("TrainingVerdictTest all undecided: ${s.lines}")
        assertFalse(s.verdictLine, s.verdictLine.contains("まだ少なく"))
        assertTrue(s.verdictLine, s.verdictLine.contains("どれも決着しなかった"))
        // 次の回は確かめない（同じ王者・同じ深さ）。
        val p = runBlocking { session(lib, store, 12, draws).run() }
        assertEquals(TrainingPhase.FINISHED, p.phase)
        assertEquals(0, p.checkGames)
        assertEquals(192, file(store).play!!.tally.games)
        // 8 組より少なければ、いままでどおり「まだ少ない」。
        val few = storeWithChampion(lib)
        runBlocking { session(lib, few, 3, draws).run() }
        assertTrue(CpuTraining.summary(lib, few).verdictLine.contains("まだ少なく"))
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 版 1 の読み替えと、ファイルの確かめ
    // -----------------------------------------------------------------------------------------------------------------

    private fun judged(groups: Int, wins: Int, look: Int): CheckTally =
        List(groups) { wins }.fold(CheckTally()) { acc, w -> acc.plusGroup(w, 16, 16) }.lookedAt(look)

    @Test
    fun `a format 1 file counts its pools' verdicts as spent and is written back as format 2`() {
        val m1 = model(10.0)
        val m2 = model(-10.0)
        val t1 = judged(20, 12, 2)
        val t2 = judged(12, 8, 3)
        val old = CpuTrainingFile(
            format = 1,
            play = CheckedModel(m1, DepthNames.OFF, t1, t1.verdict(), 1),
            candidate = CheckedModel(m2, DepthNames.OFF, t2, t2.verdict(), 2)
        )
        val text = CpuTrainingFile.encode(old)
        assertTrue(text, text.contains("\"format\":1"))
        val d = dir()
        File(d, CpuTrainingFile.FILE_NAME).writeText(text)
        val store = CpuTrainingStore(d)
        val f = (store.load() as TrainingLoad.Ok).file
        assertEquals(CpuTrainingFile.FORMAT, f.format)
        assertEquals(5, f.looks)
        assertEquals(CheckVerdict.STRONGER, f.play!!.verdict)
        store.update { it.copy(nextCheckGroup = 7) }
        val written = store.file.readText()
        assertTrue(written, written.contains("\"format\":${CpuTrainingFile.FORMAT}") && written.contains("\"looks\":5"))
        // 次の判定は 6 つ目。
        assertEquals(6, f.withCheckForTest(m2, DepthNames.OFF, judged(8, 8, 1).copy(looks = 0)).looks)
    }

    @Test
    fun `a file whose verdict numbers run past its count is refused`() {
        val t = judged(10, 12, 3)
        val good = CpuTrainingFile(play = CheckedModel(model(5.0), DepthNames.OFF, t, t.verdict(), 1), looks = 3)
        assertTrue(CpuTrainingStore.decode(CpuTrainingFile.encode(good)) is TrainingLoad.Ok)
        val behind = good.copy(looks = 2)
        assertTrue(CpuTrainingStore.decode(CpuTrainingFile.encode(behind)) is TrainingLoad.Refused)
        val otherBehind = good.copy(play = good.play!!.copy(otherDepths = mapOf(DepthNames.BATTLE to judged(10, 9, 4))))
        assertTrue(CpuTrainingStore.decode(CpuTrainingFile.encode(otherBehind)) is TrainingLoad.Refused)
        val sameDepthTwice = good.copy(play = good.play!!.copy(otherDepths = mapOf(DepthNames.OFF to judged(10, 9, 2))))
        assertTrue(CpuTrainingStore.decode(CpuTrainingFile.encode(sameDepthTwice)) is TrainingLoad.Refused)
    }

    private fun CpuTrainingFile.withCheckForTest(m: TrainedModel, depth: String, t: CheckTally) = withCheck(m, depth, t, 1L)
}
