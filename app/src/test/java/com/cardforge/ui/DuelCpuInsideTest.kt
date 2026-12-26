package com.cardforge.ui

import com.cardforge.data.CpuReading
import com.cardforge.data.LibraryRepository
import com.cardforge.data.duelReadyDecks
import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CpuDepth
import com.cardforge.game.CpuKnowledgeLevel
import com.cardforge.game.CpuProduct
import com.cardforge.game.CpuThinker
import com.cardforge.game.CpuTuning
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 画面と同じ作り方（[newDuel]）のコントローラの中を覗き、CPU（[AiController]）と、問い合わせに答える [AiInteraction] の
 * 両方に、同じ調整値（鍛えた値と設定の読みの深さ）と、画面の外の糸で考える [CpuThinker] が渡っていることを確かめる
 * （独立の確かめ pc の PC-4：[DuelCpuWiringTest] はコントローラの `tuning` だけを見るので、答え手に NEUTRAL や呼んだ糸のままの
 * 考え手を渡しても通っていた）。2人で遊ぶデュエル、直接作ったコントローラ（描画ハーネスとテスト）は、いままでどおり。
 * 鍛えたあとに直したカードの値は対戦に入らず、絵や文だけの書き換えなら残る。
 */
class DuelCpuInsideTest {

    private val small = TrainingSettings(batchPairs = 2, gateEvery = 4, gateGames = 4, leagueEvery = 16, spsaA = 3.0)

    private fun dir(): File = Files.createTempDirectory("duel-cpu-inside").toFile().also { it.deleteOnExit() }

    private fun repository(): LibraryRepository =
        LibraryRepository(dir(), null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }

    /** 鍛えた CPU がいつも勝つ、作った対戦。 */
    private val trainedWins = DuelRunner { _, spec, guard ->
        guard()
        when {
            spec.seat0.cards.isNotEmpty() -> GameOutcome.SEAT0
            spec.seat1.cards.isNotEmpty() -> GameOutcome.SEAT1
            else -> GameOutcome.UNDECIDED
        }
    }

    /** [store] に、カードの値を学んだ王者を置き、確かめで「強い」と出す。 */
    private fun trainStronger(lib: Library, store: CpuTrainingStore) {
        val core = TrainingCore(lib, lib.duelReadyDecks(), null, small)
        val x = core.snapshot.current.indices.map { if (it >= 13 && it % 3 == 0) 0.5 else 0.0 }
        store.update { CpuTrainingFile(trainer = core.snapshot.copy(current = x, champion = x, games = 100)) }
        val session = CpuTrainingSession(
            lib, store, TrainingRequest(600_000, CpuDepth.OFF, 0, 10, true), 1, small, trainedWins, TrainingClock.SYSTEM, GameLimits()
        )
        assertEquals(TrainingPhase.FINISHED, runBlocking { session.run() }.phase)
        assertEquals(CheckVerdict.STRONGER, (store.load() as TrainingLoad.Ok).file.play!!.verdict)
    }

    private fun field(o: Any, name: String): Any? {
        var k: Class<*>? = o.javaClass
        while (k != null) {
            k.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; return it.get(o) }
            k = k.superclass
        }
        error("no field $name in ${o.javaClass}")
    }

    /** コントローラの中の CPU と答え手（2人で遊ぶデュエルなら null）。 */
    private fun inside(c: DuelController): Pair<AiController, AiInteraction>? {
        val ai = field(c, "aiController") as AiController? ?: return null
        val routing = field(c.engine, "interaction")!!
        val answers = routing.javaClass.declaredFields.map { it.isAccessible = true; it.get(routing) }.filterIsInstance<AiInteraction>().single()
        return ai to answers
    }

    private fun config(lib: Library, versusAi: Boolean = true): DuelConfig {
        val deck = lib.duelReadyDecks().first()
        return DuelConfig(deck.id, deck.id, "あなた", "CPU", versusAi, firstPlayer = 0)
    }

    @Test
    fun `the cpu and its answerer inside the screen's controller get the same tuning and the background thinker`() {
        val repo = repository()
        // 何も鍛えていない：どちらも、いまの値に既定の段（ふつう）の読みと製品の CPU の決まり（[CpuProduct]）を載せたものと、画面の外の糸。
        run {
            val c = repo.newDuel(config(repo.library))
            try {
                val (ai, answers) = inside(c)!!
                assertEquals(CpuProduct.compose(CpuProduct.READING_NORMAL.applyTo(CpuTuning.NEUTRAL)), c.tuning)
                assertSame(c.tuning, field(ai, "tuning"))
                assertSame(c.tuning, field(answers, "tuning"))
                assertFalse((field(ai, "thinker") as CpuThinker).inline)
                assertFalse((field(answers, "thinker") as CpuThinker).inline)
            } finally {
                c.close()
            }
        }
        trainStronger(repo.library, repo.training.store)
        for (reading in CpuReading.values()) {
            repo.updateSettings { it.copy(cpuReading = reading) }
            val c = repo.newDuel(config(repo.library))
            try {
                val (ai, answers) = inside(c)!!
                assertTrue("$reading: trained values reach the duel", c.tuning.cards.isNotEmpty())
                assertSame("$reading: the AiController's tuning", c.tuning, field(ai, "tuning"))
                assertSame("$reading: the AiInteraction's tuning", c.tuning, field(answers, "tuning"))
                assertFalse("$reading: the AiController thinks on the drawing thread", (field(ai, "thinker") as CpuThinker).inline)
                assertFalse("$reading: the AiInteraction thinks on the drawing thread", (field(answers, "thinker") as CpuThinker).inline)
                assertSame("$reading: one thinker for both", field(ai, "thinker"), field(answers, "thinker"))
                assertEquals(CpuKnowledgeLevel.K0, c.tuning.knowledge.level)
                assertEquals("$reading: the level's depth", reading.plan.depth, c.tuning.depth)
                assertEquals("$reading: the level's turning-point reading", reading.plan.turning, c.tuning.focus.turning)
                assertEquals("$reading: the product's memory", CpuProduct.MEMORY, c.tuning.memory)
                assertEquals("$reading: the product's win-this-turn check", CpuProduct.LETHAL, c.tuning.lethal)
            } finally {
                c.close()
            }
        }
    }

    @Test
    fun `a two player duel and a directly built controller keep the old cpu wiring`() {
        val repo = repository()
        trainStronger(repo.library, repo.training.store)
        val two = repo.newDuel(config(repo.library, versusAi = false))
        try {
            assertEquals(null, inside(two))
            assertSame(CpuTuning.NEUTRAL, two.tuning)
        } finally {
            two.close()
        }
        // 描画ハーネスとテストが作るコントローラ：いまの CPU、呼んだ糸のまま考える。
        val direct = DuelController(repo.library, config(repo.library))
        try {
            val (ai, answers) = inside(direct)!!
            assertSame(CpuTuning.NEUTRAL, field(ai, "tuning"))
            assertSame(CpuTuning.NEUTRAL, field(answers, "tuning"))
            assertTrue((field(ai, "thinker") as CpuThinker).inline)
            assertTrue((field(answers, "thinker") as CpuThinker).inline)
        } finally {
            direct.close()
        }
    }

    @Test
    fun `a card edited after training loses its value in the duel and the rest stays`() {
        val repo = repository()
        trainStronger(repo.library, repo.training.store)
        val before = CpuTraining.tuningFor(repo.library, repo.training.store)!!
        val id = before.cards.keys.sorted().first()
        val card = repo.library.cards.first { it.id == id }
        repo.upsertCard(card.copy(atk = card.atk + 100))
        val after = repo.duelCpu()
        assertTrue(after.trained)
        assertFalse("the edited card's value reached the duel", id in after.tuning.cards)
        assertEquals(before.cards.size - 1, after.tuning.cards.size)
        // 文だけ直したカードは値が残る（指紋に入れない）。
        val other = before.cards.keys.sorted()[1]
        val otherCard = repo.library.cards.first { it.id == other }
        repo.upsertCard(otherCard.copy(flavor = otherCard.flavor + "。"))
        assertTrue(other in repo.duelCpu().tuning.cards)
        assertEquals(1, repo.training.summary().cardsDropped)
        // 画面のコントローラにも、直したカードの値は入らない。
        val c = repo.newDuel(config(repo.library))
        try {
            val (ai, answers) = inside(c)!!
            assertFalse(id in (field(ai, "tuning") as CpuTuning).cards)
            assertFalse(id in (field(answers, "tuning") as CpuTuning).cards)
        } finally {
            c.close()
        }
    }
}
