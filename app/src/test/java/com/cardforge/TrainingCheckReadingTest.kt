package com.cardforge

import com.cardforge.data.CpuReading
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuReadingPlans
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.DepthNames
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.GameSpec
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingLoad
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
import com.cardforge.model.Library
import com.cardforge.ui.plan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections

/**
 * 「CPUを鍛える」の確かめは、プレイヤーが設定の「CPU の読み」で会う CPU で打つ（d2）。
 *
 * - 確かめの両方の席（鍛えた CPU と学ぶ前の CPU）に、設定の段の読みの組み立てが載る（製品の決まりは打ち方が載せる）。記録の名前は、
 *   その組み立ての名前（はやいは、いままでどおり "OFF"）。
 * - 鍛える対戦は、どの段でも深く読まずに打つ（学ぶ値は読みに依らない）。
 * - いつも読む深さで確かめる、いままでの頼み方（テストと実験が使う）も、いままでと同じ CPU と名前。
 */
class TrainingCheckReadingTest {

    private val starter by lazy { LearnLibraries.byName("starter") }
    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("cpu-check-reading").toFile().also { it.deleteOnExit() }
    private fun library(): Library = starter.library.copy(decks = starter.trainDecks)

    /** 王者がカードの値を学んだファイル（TrainingVerdictTest と同じ作り方）。 */
    private fun storeWithChampion(lib: Library): CpuTrainingStore {
        val store = CpuTrainingStore(dir())
        val core = TrainingCore(lib, lib.decks, null, small)
        val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 else 0.0 }
        store.update { f -> f.copy(trainer = core.snapshot.copy(current = x, champion = x, games = 100)) }
        return store
    }

    /** 打った局の席の調整値を残し、席 0 を勝たせる打ち方（局の中身は見ない）。 */
    private class Recording {
        val seats: MutableList<Pair<CpuTuning, CpuTuning>> = Collections.synchronizedList(ArrayList())
        val runner = DuelRunner { _, spec: GameSpec, guard ->
            guard()
            seats += spec.seat0 to spec.seat1
            GameOutcome.SEAT0
        }
    }

    private fun run(lib: Library, store: CpuTrainingStore, request: TrainingRequest, runner: DuelRunner) =
        runBlocking { CpuTrainingSession(lib, store, request, 2, small, runner, TrainingClock.SYSTEM, GameLimits()).run() }

    @Test
    fun `the check plays the reading of the player's level and is recorded under its name`() {
        val lib = library()
        for (level in CpuReading.entries) {
            val plan = level.plan
            val store = storeWithChampion(lib)
            val rec = Recording()
            val p = run(lib, store, TrainingRequest(600_000, plan, 0, 2, true), rec.runner)
            assertEquals("$level: ${p.reason}", TrainingPhase.FINISHED, p.phase)
            assertTrue("$level: no check game was played", rec.seats.isNotEmpty())
            for ((a, b) in rec.seats) for (seat in listOf(a, b)) {
                assertEquals("$level: a check seat without the level's depth", plan.depth, seat.depth)
                assertEquals("$level: a check seat without the level's turning-point reading", plan.turning, seat.focus.turning)
            }
            // 学ぶ前の CPU の席は、学ぶ前の値に段の読みを載せたもの（はやいなら、いままでどおり学ぶ前の CPU そのもの）。
            val untrained = rec.seats.flatMap { listOf(it.first, it.second) }.filter { it.cards.isEmpty() }
            assertTrue("$level: no untrained seat", untrained.isNotEmpty())
            for (u in untrained) assertEquals("$level", plan.applyTo(CpuTuning.NEUTRAL), u)
            // 打ち方が載せる製品の決まりは、段の読みを消さない。
            for ((a, _) in rec.seats) assertEquals(plan.turning, CpuProduct.compose(a).focus.turning)
            val play = (store.load() as TrainingLoad.Ok).file.play!!
            assertEquals("$level: the check is recorded under the reading's name", plan.name, play.depth)
        }
        assertEquals(DepthNames.OFF, CpuReading.FAST.plan.name)
        // 3つの段は、3つの違う名前で記録される（はやい・ふつう・じっくり。じっくりの確かめを、ふつうのものと言わない）。
        assertEquals(listOf(DepthNames.OFF, CpuReadingPlans.B.name, CpuReadingPlans.S.name), CpuReading.entries.map { it.plan.name })
    }

    @Test
    fun `training games are played without deep reading at every level`() {
        val lib = library()
        for (level in CpuReading.entries) {
            val store = storeWithChampion(lib)
            val rec = Recording()
            val p = run(lib, store, TrainingRequest(600_000, level.plan, 8, null, false), rec.runner)
            assertEquals("$level: ${p.reason}", TrainingPhase.FINISHED, p.phase)
            assertTrue("$level: no training game was played", rec.seats.isNotEmpty())
            for ((a, b) in rec.seats) for (seat in listOf(a, b)) {
                assertEquals("$level", CpuDepth.OFF, seat.depth)
                assertNull("$level: a training game read at turning points", seat.focus.turning)
            }
        }
    }

    @Test
    fun `a check at an always-on depth keeps the old cpu and name`() {
        val lib = library()
        for (depth in listOf(CpuDepth.OFF, CpuDepth.BATTLE)) {
            val store = storeWithChampion(lib)
            val rec = Recording()
            val p = run(lib, store, TrainingRequest(600_000, depth, 0, 2, true), rec.runner)
            assertEquals(TrainingPhase.FINISHED, p.phase)
            val untrained = rec.seats.flatMap { listOf(it.first, it.second) }.filter { it.cards.isEmpty() }
            for (u in untrained) assertEquals(if (depth == CpuDepth.OFF) CpuTuning.NEUTRAL else CpuTuning(depth = depth), u)
            for ((a, b) in rec.seats) { assertNull(a.focus.turning); assertNull(b.focus.turning); assertEquals(depth, a.depth) }
            assertEquals(DepthNames.of(depth), (store.load() as TrainingLoad.Ok).file.play!!.depth)
        }
        assertEquals(CpuReadingPlans.F, TrainingRequest.ofMinutes(5).checkReading)
    }
}
