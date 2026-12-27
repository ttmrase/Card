package com.cardforge.ui

import com.cardforge.data.CpuReading
import com.cardforge.data.LibraryRepository
import com.cardforge.data.duelReadyDecks
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingHolder
import com.cardforge.learn.CpuTrainingSession
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.DuelRunner
import com.cardforge.learn.GameLimits
import com.cardforge.learn.GameOutcome
import com.cardforge.learn.TrainingClock
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingLoad
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingSettings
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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * デュエルが受け取る CPU の調整値：鍛えた CPU（あって使う設定なら）の値に、設定の「CPU の読み」の段の読みを載せたもの。
 * 何も鍛えず設定も既定なら、いまの値（[CpuTuning.NEUTRAL]）に既定の段（ふつう）の読みと製品の CPU の決まり（[com.cardforge.game.CpuProduct]）を載せたもので、ファイルも作らない。2人で遊ぶなら、いつもいまのまま。
 * 「CPUを鍛える」の係（[LibraryRepository.training]）は1つだけで、始める・止める・進み具合・忘れるが効く。
 */
class DuelCpuWiringTest {

    /** 小さな鍛え方（TrainingSessionTest と同じ）。 */
    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("duel-cpu").toFile().also { it.deleteOnExit() }

    private fun repository(dir: File = dir()): LibraryRepository =
        LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    private fun aiConfig(lib: Library, versusAi: Boolean = true): DuelConfig {
        val deck = lib.duelReadyDecks().first()
        return DuelConfig(deck.id, deck.id, "あなた", "CPU", versusAi, firstPlayer = 0)
    }

    /** 画面と同じ作り方でデュエルを作り、渡った調整値を返す。 */
    private fun duelTuning(repo: LibraryRepository, versusAi: Boolean = true): CpuTuning {
        val c = repo.newDuel(aiConfig(repo.library, versusAi))
        try {
            return c.tuning
        } finally {
            c.close()
        }
    }

    /** 鍛えた CPU がいつも勝つ、作った対戦（本当の対戦は打たない）。 */
    private val trainedWins = DuelRunner { _, spec, guard ->
        guard()
        val trainedSeat = if (spec.seat0.cards.isNotEmpty()) 0 else if (spec.seat1.cards.isNotEmpty()) 1 else -1
        when (trainedSeat) {
            0 -> GameOutcome.SEAT0
            1 -> GameOutcome.SEAT1
            else -> GameOutcome.UNDECIDED
        }
    }

    /** [store] に、[lib] のカードの値を学んだ王者を置き、確かめで「強い」と出す。 */
    private fun trainStronger(lib: Library, store: CpuTrainingStore) {
        val core = TrainingCore(lib, lib.duelReadyDecks(), null, small)
        val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 else 0.0 }
        store.update { CpuTrainingFile(trainer = core.snapshot.copy(current = x, champion = x, games = 100)) }
        val session = CpuTrainingSession(
            lib, store, TrainingRequest(600_000, CpuDepth.OFF, 0, 10, true), 1, small, trainedWins,
            TrainingClock.SYSTEM, GameLimits()
        )
        val p = runBlocking { session.run() }
        assertEquals(TrainingPhase.FINISHED, p.phase)
        assertEquals(CheckVerdict.STRONGER, (store.load() as TrainingLoad.Ok).file.play!!.verdict)
    }

    @Test
    fun `with nothing trained and the default setting the duel gets today's values with the product's rules`() {
        val home = dir()
        val repo = repository(home)
        assertEquals(CpuReading.NORMAL, repo.settings.cpuReading)
        val cpu = repo.duelCpu()
        // いまの値（重み・カードの値なし・いつも読む深さなし・K0）に、既定の段（ふつう）の山場の読みと、製品の CPU の決まり（対戦の
        // 中の覚え・このターンに勝てるかの確かめ・デッキの残りの差）だけ。
        assertEquals(CpuProduct.compose(CpuProduct.READING_NORMAL.applyTo(CpuTuning.NEUTRAL)), cpu.tuning)
        assertEquals(CpuProduct.DECK_RACE, cpu.tuning.focus.deckRace, 0.0)
        assertEquals(CpuProduct.READING_NORMAL.turning, cpu.tuning.focus.turning)
        assertNotNull(cpu.tuning.focus.turning)
        assertEquals(CpuTuning.NEUTRAL, cpu.tuning.copy(memory = null, lethal = null, focus = com.cardforge.game.CpuFocus.OFF))
        assertFalse(cpu.trained)
        assertEquals(CpuProduct.compose(CpuReading.NORMAL.applyTo()), duelTuning(repo))
        assertSame(CpuTuning.NEUTRAL, duelTuning(repo, versusAi = false))
        // デュエルを始めただけでは、鍛えたことのフォルダーもファイルも作らない。
        assertFalse(File(home, "cpu-training").exists())

        // 読みだけを変えれば、学んだことの無い CPU に、その段の読みだけが載る。はやいは製品の決まりだけ（d2 の前のふつう）。
        repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) }
        assertEquals(CpuProduct.compose(CpuProduct.READING_DEEP.applyTo(CpuTuning.NEUTRAL)), duelTuning(repo))
        // じっくりは、ふつうとは違う読み（同じ山場を、もっと深く：候補 S）。
        assertEquals(com.cardforge.game.CpuReadingPlans.S.turning, duelTuning(repo).focus.turning)
        assertTrue(duelTuning(repo).focus.turning != CpuProduct.READING_NORMAL.turning)
        assertFalse(repo.duelCpu().trained)
        assertSame(CpuTuning.NEUTRAL, duelTuning(repo, versusAi = false))
        repo.updateSettings { it.copy(cpuReading = CpuReading.FAST) }
        assertEquals(CpuProduct.compose(CpuTuning.NEUTRAL), duelTuning(repo))
        assertEquals(CpuDepth.OFF, duelTuning(repo).depth)
        assertNull(duelTuning(repo).focus.turning)
    }

    @Test
    fun `a trained cpu in use reaches the duel with the reading of the setting on top`() {
        val repo = repository()
        val lib = repo.library
        val holder = repo.training
        trainStronger(lib, holder.store)

        val trained = CpuTraining.tuningFor(lib, holder.store)
        assertNotNull(trained)
        trained!!
        assertTrue("the trained cpu must carry card values", trained.cards.isNotEmpty())
        assertEquals(CpuDepth.OFF, trained.depth)

        // 「ふつう」：鍛えた値そのままに、ふつうの段の山場の読み。
        val normal = repo.duelCpu()
        assertTrue(normal.trained)
        assertEquals(CpuReading.NORMAL, normal.reading)
        assertEquals(CpuProduct.compose(CpuProduct.READING_NORMAL.applyTo(trained)), normal.tuning)
        assertEquals(CpuProduct.compose(CpuProduct.READING_NORMAL.applyTo(trained)), duelTuning(repo))
        // 2人で遊ぶなら、鍛えた CPU は関係ない。
        assertSame(CpuTuning.NEUTRAL, duelTuning(repo, versusAi = false))

        // 「じっくり」：鍛えた値はそのまま、読みだけがじっくりの段のもの（ふつうの読みとは違う）。
        repo.updateSettings { it.copy(cpuReading = CpuReading.BATTLE) }
        val deep = duelTuning(repo)
        assertEquals(CpuProduct.READING_DEEP.turning, deep.focus.turning)
        assertTrue(deep != normal.tuning)
        assertEquals(trained.cards, deep.cards)
        assertEquals(trained.weights, deep.weights)
        assertEquals(CpuProduct.compose(CpuProduct.READING_DEEP.applyTo(trained)), deep)

        // 「鍛えた CPU を使う」を切れば、いまの CPU に読みだけ。入れ直せば戻る。
        assertTrue(holder.setUse(false))
        assertFalse(repo.duelCpu().trained)
        assertEquals(CpuProduct.compose(CpuProduct.READING_DEEP.applyTo(CpuTuning.NEUTRAL)), duelTuning(repo))
        assertTrue(holder.setUse(true))
        assertEquals(CpuProduct.compose(CpuProduct.READING_DEEP.applyTo(trained)), duelTuning(repo))

        // 「はやい」：鍛えた値に製品の決まりだけ（深く読まない）。
        repo.updateSettings { it.copy(cpuReading = CpuReading.FAST) }
        assertEquals(CpuProduct.compose(trained), duelTuning(repo))

        // 忘れれば、いまの CPU に段の読み。
        holder.forget()
        repo.updateSettings { it.copy(cpuReading = CpuReading.NORMAL) }
        assertEquals(CpuProduct.compose(CpuReading.NORMAL.applyTo()), duelTuning(repo))
        assertFalse(repo.duelCpu().trained)
    }

    @Test
    fun `the repository holds one training owner under its files directory`() {
        val home = dir()
        val repo = repository(home)
        assertSame(repo.training, repo.training)
        assertEquals(File(File(home, "cpu-training"), "cpu-training.json"), repo.training.store.file)
        assertNull(repo.training.session.value)
        assertFalse(repo.training.running.value)
        // 作っただけでは何も書かない。
        assertFalse(File(home, "cpu-training").exists())
    }

    @Test
    fun `the owner starts one session at a time, stops it and forgets`() {
        val repo = repository()
        val lib = repo.library
        // すぐ終わる、作った対戦で打つ回。
        val quick = DuelRunner { _, spec, guard ->
            guard()
            Thread.sleep(1)
            if (spec.seed % 2 == 0L) GameOutcome.SEAT0 else GameOutcome.SEAT1
        }
        val holder = CpuTrainingHolder(dir(), { lib }) { l, store, request ->
            CpuTrainingSession(l, store, request, 1, small, quick, TrainingClock.SYSTEM, GameLimits())
        }
        assertNull(holder.refusal())
        val before = holder.revision.value
        val s1 = holder.start(TrainingRequest.ofMinutes(5))
        assertTrue(holder.running.value)
        assertSame(s1, holder.session.value)
        // 動いている間は、新しくは始めない。
        assertSame(s1, holder.start(TrainingRequest.ofMinutes(5)))
        runBlocking {
            withTimeout(30_000) { s1.progress.first { it.trainingGames >= 8 } }
            holder.stop()
            withTimeout(30_000) { holder.running.first { !it } }
        }
        assertEquals(TrainingPhase.STOPPED, s1.progress.value.phase)
        assertTrue(holder.revision.value > before)
        val summary = holder.summary()
        assertTrue(summary.trained)
        assertEquals(s1.progress.value.trainingGames, summary.totalGames)

        // 次の回は新しく作られ、前の回の続きから。
        val s2 = holder.start(TrainingRequest.ofMinutes(5))
        assertNotSame(s1, s2)
        runBlocking {
            withTimeout(30_000) { s2.progress.first { it.trainingGames >= 4 } }
            // 動いている間に忘れる：回は止まり、ファイルは残らない。
            holder.forget()
            withTimeout(30_000) { holder.running.first { !it } }
        }
        assertEquals(TrainingPhase.STOPPED, s2.progress.value.phase)
        assertFalse(holder.store.file.exists())
        assertFalse(holder.summary().trained)
        assertNull(holder.duelTuning())
    }
}
