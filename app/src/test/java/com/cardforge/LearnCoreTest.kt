package com.cardforge

import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.learn.CpuSelfPlay
import com.cardforge.learn.CpuTrainer
import com.cardforge.learn.CpuLearning
import com.cardforge.learn.CpuLearningFile
import com.cardforge.learn.LearnedCard
import com.cardforge.learn.LearnedCpu
import com.cardforge.learn.SelfPlayDuel
import com.cardforge.learn.TrainConfig
import com.cardforge.learn.TrainMethod
import com.cardforge.learn.TrainerStates
import com.cardforge.learn.tuned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU の学習（a1）の、ふだんの組で回す確かめ：
 * - 学んだことが無ければ、CPU はいままでとまったく同じに打つ（同じ種で、ログの要約が同じ）。
 * - 同じ種と同じ学んだことなら、同じ対戦・同じ学習になる。途中で止めて保存し、続きから打っても同じ。
 * - 学んだカードの値は、指紋の合うカードだけに使う（直した・消したカードの値は使わない）。
 * - 小さな学習が数秒で終わり、何かを学ぶ。
 * 大きな実験（何百局もの学習と、鏡にした 1,000 局の比べ）は LearnExperimentTest（環境変数で動かす）。
 */
class LearnCoreTest {

    private val starter by lazy { LearnLibraries.byName("starter") }
    private val tokens by lazy { LearnLibraries.byName("tokens") }

    private fun duel(lib: LearnLibraries.Lib, g: Int) =
        SelfPlayDuel(lib.library, lib.trainDecks[g % 2], lib.trainDecks[(g + 1) % 2], 810_001L + g, first = (g / 2) % 2)

    @Test
    fun `with nothing learned the cpu plays exactly as before`() {
        val stale = LearnedCpu(cards = starter.library.cards.map { LearnedCard(it.id, "0000", 900.0, 900.0) })
        val ways = listOf(
            "default weights" to CpuSelfPlay.tuned(CpuTuning(CpuWeights(), emptyMap())),
            "a value for a card not in the duel" to CpuSelfPlay.tuned(CpuTuning(CpuWeights(), mapOf("no-such-card" to CpuCardValue(500.0, 500.0)))),
            "values whose card changed" to CpuSelfPlay.tuned(stale.tuningFor(starter.library)),
            "an empty file" to CpuSelfPlay.tuned(LearnedCpu.EMPTY.tuningFor(starter.library))
        )
        for (lib in listOf(starter, tokens)) {
            for (g in 0 until 3) {
                val plain = CpuSelfPlay.play(duel(lib, g))
                for ((label, seat) in ways) {
                    val r = CpuSelfPlay.play(duel(lib, g), seat, seat)
                    assertEquals("${lib.name} game $g: $label", plain.digest, r.digest)
                }
            }
        }
        assertSame(CpuTuning.NEUTRAL, stale.tuningFor(starter.library))
    }

    @Test
    fun `learned values change the cpu's play`() {
        // 逆の確かめ：値が付けば、打ち方は変わる（上の確かめが、値を読まない道だけを通っていないこと）。
        val values = starter.library.cards.associate { it.id to CpuCardValue(if (it.kind.name == "MONSTER") -600.0 else 800.0, 400.0) }
        val seat = CpuSelfPlay.tuned(CpuTuning(CpuWeights(), values))
        val changed = (0 until 4).count { g -> CpuSelfPlay.play(duel(starter, g)).digest != CpuSelfPlay.play(duel(starter, g), seat, seat).digest }
        assertTrue("changed $changed of 4", changed >= 2)
    }

    @Test
    fun `the same seed and the same learned values give the same duel`() {
        val values = starter.library.cards.associate { it.id to CpuCardValue(300.0, -200.0) }
        val seat = CpuSelfPlay.tuned(CpuTuning(CpuWeights(incoming = 0.6), values))
        for (g in 0 until 3) {
            assertEquals(CpuSelfPlay.play(duel(starter, g), seat, CpuSelfPlay.PLAIN).digest, CpuSelfPlay.play(duel(starter, g), seat, CpuSelfPlay.PLAIN).digest)
        }
    }

    @Test
    fun `learned values are used only for the card they were learned on`() {
        val lib = starter.library
        val card = lib.cards.first { it.kind.name == "MONSTER" && !it.isToken }
        val model = LearnedCpu(cards = listOf(LearnedCard(card.id, CpuCardPrint.of(card), 250.0, -100.0)), games = 10)
        assertEquals(CpuCardValue(250.0, -100.0), model.tuningFor(lib).cards[card.id])
        // 絵・フレーバー・説明文だけを直しても、値は残る。
        val cosmetic = lib.copy(cards = lib.cards.map { if (it.id == card.id) it.copy(flavor = "直した", imagePath = "x.png", textOverride = "説明") else it })
        assertEquals(CpuCardValue(250.0, -100.0), model.tuningFor(cosmetic).cards[card.id])
        // 攻撃力を直したら、値は使わない。消しても使わない。
        val edited = lib.copy(cards = lib.cards.map { if (it.id == card.id) it.copy(atk = it.atk + 100) else it })
        assertSame(CpuTuning.NEUTRAL, model.tuningFor(edited))
        val deleted = lib.copy(cards = lib.cards.filter { it.id != card.id })
        assertSame(CpuTuning.NEUTRAL, model.tuningFor(deleted))
    }

    @Test
    fun `the learned file keeps its values and reads unknown or broken files as nothing learned`() {
        val model = LearnedCpu(weights = mapOf("incoming" to 0.55, "noSuchWeight" to 3.0), cards = listOf(LearnedCard("a", "p", 1.5, -2.0, 7)), games = 42)
        assertEquals(model, LearnedCpu.decode(LearnedCpu.encode(model)))
        assertEquals(0.55, model.tuningFor(starter.library).weights.incoming, 0.0)
        assertEquals(LearnedCpu.EMPTY, LearnedCpu.decode("{ not json"))
        assertEquals(LearnedCpu.EMPTY, LearnedCpu.decode("""{"format": 99, "games": 3}"""))
        assertEquals(LearnedCpu(games = 3), LearnedCpu.decode("""{"format": 1, "games": 3, "future": true}"""))
    }

    @Test
    fun `a small training run learns something within a few seconds and resumes where it stopped`() {
        val cfg = TrainConfig(method = TrainMethod.VALUE, seed = 3, refreshEvery = 4)
        val whole = CpuTrainer(starter.library, starter.trainDecks, cfg)
        val t0 = System.nanoTime()
        whole.step(12)
        val sec = (System.nanoTime() - t0) / 1e9
        assertEquals(12, whole.state.games)
        assertTrue("learned nothing", whole.model.cards.isNotEmpty())
        assertTrue("took $sec s", sec < 30)
        // 途中で止め、状態を保存して、別の学習として続きを打つ。止めずに打ったものと同じになる。
        val first = CpuTrainer(starter.library, starter.trainDecks, cfg)
        var stopAt = 5
        first.step(100) { first.state.games >= stopAt }
        assertEquals(5, first.state.games)
        val saved = TrainerStates.encode(first.state)
        val resumed = CpuTrainer(starter.library, starter.trainDecks, resume = TrainerStates.decode(saved))
        resumed.step(7)
        assertEquals(whole.state, resumed.state)
        assertEquals(LearnedCpu.encode(whole.model), LearnedCpu.encode(resumed.model))
        stopAt = 0
    }

    @Test
    fun `the screen's entry point trains, saves, resumes, turns off and resets`() {
        val l = CpuLearning(starter.library, starter.trainDecks)
        assertSame(CpuTuning.NEUTRAL, l.tuning())
        l.train(4)
        assertEquals(4, l.gamesTrained)
        val again = CpuLearning(starter.library, starter.trainDecks, CpuLearningFile.decode(CpuLearningFile.encode(l.file)))
        assertEquals(4, again.gamesTrained)
        again.train(2)
        assertEquals(6, again.gamesTrained)
        again.setEnabled(false)
        assertSame(CpuTuning.NEUTRAL, again.tuning())
        again.reset()
        assertEquals(0, again.gamesTrained)
        assertEquals(false, again.file.enabled)
        assertEquals(CpuLearningFile(), CpuLearningFile.decode("not json"))
    }

    @Test
    fun `the champion and challenger search also runs and only changes the champion through the gate`() {
        val cfg = TrainConfig(method = TrainMethod.SPSA, seed = 5, learnWeights = true, spsaGateEvery = 2, gateGames = 2)
        val t = CpuTrainer(starter.library, starter.trainDecks, cfg)
        t.step(16)
        assertTrue(t.state.games >= 16)
        // 2組（4局）ごとに確かめ（学ぶ前の CPU と 2 局）があるので、16 局のうちに少なくとも1回は決まっている。
        assertTrue("no gate decided", t.state.accepted + t.state.rejected >= 1)
        // 動かしている値は動いた。王者は、確かめに通ったときだけ変わる。
        assertTrue(t.state.current.any { it != 0.0 })
        if (t.state.accepted == 0) assertTrue(t.state.champion.all { it == 0.0 })
    }
}
