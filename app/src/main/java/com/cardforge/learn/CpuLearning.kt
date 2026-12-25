package com.cardforge.learn

import com.cardforge.game.CpuTuning
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// ===========================================================================
// 【製品では使わない】a1 の試作の口。設定が変わると学んだことを捨てる・直したカードの値が戻る・確かめていない CPU を
// 対戦に出す（a1 の確かめの A1-R3・R4・R5）。製品の「CPUを鍛える」は CpuTrainingSession・CpuTraining（cpu-training.json）。
// ここは a1 の実験と LearnCoreTest のために残す。
//
// 画面が呼ぶ口（a1 の試作。画面はまだ無い）。「CPUを鍛える」の始める・進み具合・止める・続ける・やり直す・使う／使わない。
//
// 保存はライブラリとは別のファイル（cpu-learning.json：[CpuLearningFile]）。学習は画面の外のスレッド（Dispatchers.Default など）で
// [CpuLearning.train] を呼ぶ。1局ごとに止められ、止めたところから続けられる（[CpuLearningFile.trainer] に途中を残す）。
// 対戦では [CpuLearning.tuning] を AiController・AiInteraction に渡す（デュエルの窓口がまだ受け取らない：requests に書いた）。
// ===========================================================================

/** 学んだ CPU の強さを、学ぶ前の CPU との鏡の対戦で測ったもの（[CpuLearning.measure]）。 */
@Serializable
data class StrengthCheck(val games: Int, val wins: Int, val losses: Int, val atGames: Int) {
    /** 決着した局の勝率。 */
    val rate: Double get() = if (wins + losses == 0) 0.5 else wins.toDouble() / (wins + losses)
}

/** cpu-learning.json の中身。 */
@Serializable
data class CpuLearningFile(
    val format: Int = FORMAT,
    /** 対戦で学んだことを使うか（設定の「CPU の学習」）。 */
    val enabled: Boolean = true,
    val model: LearnedCpu = LearnedCpu.EMPTY,
    /** 学習の途中（続きから打つため）。やり直すと null。 */
    val trainer: TrainerState? = null,
    val check: StrengthCheck? = null
) {
    companion object {
        const val FORMAT = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun encode(file: CpuLearningFile): String = json.encodeToString(serializer(), file)

        /** 読めない・新しすぎるファイルは、何も学んでいないものとして読む。 */
        fun decode(text: String): CpuLearningFile =
            runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.format <= FORMAT } ?: CpuLearningFile()
    }
}

/**
 * 学習の窓口。[library] と鍛えるのに使う [decks]（ユーザーのデッキ）、保存してあった [file] から作る。1つのスレッドから使う。
 *
 *   val learning = CpuLearning(library, decks, CpuLearningFile.decode(text))
 *   withContext(Dispatchers.Default) { learning.train(maxGames = 50) { cancelled } }   // 進めて止める（何度でも）
 *   save(CpuLearningFile.encode(learning.file))
 *   val tuning = learning.tuning()                                                     // 対戦の CPU に渡す
 */
class CpuLearning(
    private val library: Library,
    private val decks: List<Deck>,
    file: CpuLearningFile = CpuLearningFile(),
    private val config: TrainConfig = TrainConfig(method = TrainMethod.SPSA, learnWeights = true, gateGames = 24, spsaGateEvery = 40)
) {
    var file: CpuLearningFile = file
        private set

    private var trainer: CpuTrainer? = null

    /** 学んだ対戦の数（画面の「鍛えた回数」）。 */
    val gamesTrained: Int get() = trainer?.state?.games ?: file.trainer?.games ?: file.model.games

    /** 対戦で使う調整値。使わない設定、または何も学んでいなければ [CpuTuning.NEUTRAL]（いまの CPU）。 */
    fun tuning(): CpuTuning = if (!file.enabled) CpuTuning.NEUTRAL else file.model.tuningFor(library)

    /**
     * 最大 [maxGames] 局学ぶ（[shouldStop] が true になったら、その局の終わりで止める）。学んだことと途中は [file] に入る。
     * 画面の外のスレッドで呼ぶ。対戦の画面とは同時に動かさない（同じ盤面を使うわけではないが、スマホの手が足りない）。
     */
    fun train(maxGames: Int, shouldStop: () -> Boolean = { false }): TrainProgress {
        val t = trainer ?: CpuTrainer(library, decks, config, file.trainer?.takeIf { it.config == config }).also { trainer = it }
        t.step(maxGames, shouldStop)
        file = file.copy(model = t.model, trainer = t.state)
        return t.progress
    }

    /**
     * 学んだ CPU と学ぶ前の CPU を [games] 局（鏡にして）打たせて強さを測る（画面の「学ぶ前の CPU に何割勝つか」）。
     * 確かめの種は学習の種と重ならない。時間がかかる（[games] 局ぶん）。
     */
    fun measure(games: Int, shouldStop: () -> Boolean = { false }): StrengthCheck {
        val tuned = CpuSelfPlay.tuned(file.model.tuningFor(library))
        var wins = 0
        var losses = 0
        var played = 0
        for (g in 0 until games) {
            if (shouldStop()) break
            val d = decks[(g / 2) % decks.size]
            val trainedSeat = g % 2
            val duel = SelfPlayDuel(library, d, d, 500_000L + g / 2, first = (g / 4) % 2)
            val r = if (trainedSeat == 0) CpuSelfPlay.play(duel, tuned, CpuSelfPlay.PLAIN) else CpuSelfPlay.play(duel, CpuSelfPlay.PLAIN, tuned)
            played++
            when (r.winner) {
                null -> {}
                trainedSeat -> wins++
                else -> losses++
            }
        }
        val check = StrengthCheck(played, wins, losses, gamesTrained)
        file = file.copy(check = check)
        return check
    }

    /** 学んだことを捨てて、はじめから（使う／使わないの設定は残す）。 */
    fun reset() {
        trainer = null
        file = CpuLearningFile(enabled = file.enabled)
    }

    /** 対戦で学んだことを使う／使わない。 */
    fun setEnabled(on: Boolean) {
        file = file.copy(enabled = on)
    }
}
