package com.cardforge.learn

import com.cardforge.data.duelReadyDecks
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.model.Library

// ===========================================================================
// 「CPUを鍛える」の、画面と対戦が使う口（鍛える回そのものは [CpuTrainingSession]）。
//
//   CpuTraining.refusal(library)                 // 鍛えられないなら理由（使えるデッキが無い・ファイルが読めない）
//   CpuTraining.tuningFor(library, store)        // 対戦の CPU に渡す調整値。null なら学ぶ前の CPU
//   CpuTraining.summary(library, store)          // 画面の説明（鍛えたか・いつ・何局・最後の確かめ・使っているか）
//   CpuTraining.setUse(store, on)                // 「鍛えた CPU を使う」の切り替え
//   CpuTraining.forget(store)                    // 全部忘れる
//
// 対戦で使うのは、確かめの済んだ CPU（[CpuTrainingFile.play]）だけ。使うかどうかは、プレイヤーが選んでいればそれ、選んで
// いなければ「強い」と出たときだけ。鍛えている途中の王者（まだ確かめていないもの）は、対戦には出さない（A1-R5）。
// ===========================================================================

/** 画面に出す、鍛えた CPU の説明。 */
data class CpuTrainingSummary(
    /** 鍛えたことがある（1局でも）。 */
    val trained: Boolean,
    /** 何かを学んだ（王者が学ぶ前の CPU から替わった）。 */
    val learned: Boolean,
    /** 最後に鍛えた時刻（ミリ秒。鍛えていなければ 0）。 */
    val lastTrainedAt: Long,
    /** これまでに鍛えた局（確かめの局は入れない）と回の数。 */
    val totalGames: Int,
    val sessions: Int,
    /** 対戦で使う CPU の、最後の確かめ（無ければ null）。 */
    val check: CheckedModel?,
    /** 使っている CPU より新しい、確かめ中の王者（無ければ null）。 */
    val candidate: CheckedModel?,
    /** いま対戦で鍛えた CPU を使っている。 */
    val inUse: Boolean,
    /** 使う／使わないを、プレイヤーが選んだか（false なら既定：強いと出たときだけ使う）。 */
    val chosenByPlayer: Boolean,
    /** 使う CPU のうち、値を使えるカードの数と、直された・消されたので使わないカードの数。 */
    val cardsWithValues: Int,
    val cardsDropped: Int,
    /** 鍛えた CPU の重みが、学ぶ前と違うか。 */
    val weightsChanged: Boolean,
    /** 前の回の、鍛える速さ（1 分あたりの局。測っていなければ 0）。 */
    val gamesPerMinute: Double,
    /** ファイルを使えないとき、その理由（画面にそのまま出せる文）。 */
    val fileProblem: String?,
    /** 保存のファイルの大きさ（バイト）。 */
    val fileBytes: Long
) {
    /** 「学ぶ前の CPU に 212 勝 188 敗」（確かめていなければ null）。 */
    val recordLine: String?
        get() = check?.takeIf { it.tally.groups > 0 }?.let { "学ぶ前の CPU に ${it.tally.wins} 勝 ${it.tally.losses} 敗" }

    /** 判定の文。 */
    val verdictLine: String
        get() {
            val c = check ?: return if (learned) "まだ確かめていません。" else "まだ何も学んでいません（学ぶ前の CPU と同じです）。"
            val t = c.tally
            val games = "${t.games} 局"
            return when (c.verdict) {
                CheckVerdict.STRONGER -> "学ぶ前の CPU より強いと確かめられました（$games）。"
                CheckVerdict.WEAKER -> "学ぶ前の CPU より弱いと出ました（$games）。対戦では使いません（使うこともできます）。"
                CheckVerdict.NO_DIFFERENCE -> {
                    val (lo, hi) = t.interval(t.alpha())
                    val down = Math.round((0.5 - lo) * 100).coerceAtLeast(0)
                    val up = Math.round((hi - 0.5) * 100).coerceAtLeast(0)
                    "学ぶ前の CPU との差は見えませんでした（$games）。差があるとしても、勝率で $down ポイント下から $up ポイント上までの間です。"
                }
                null -> if (t.noneDecided) {
                    // 組は足りているのに、どの局も決着しなかった（引き分けと、ターンの上限で終わった局だけ）。
                    "確かめの対戦がどれも決着しなかったので（$games）、強くなったかは比べられませんでした。この CPU の確かめはここまでにして、次からは時間を全部鍛えるのに使います。"
                } else {
                    "確かめた局がまだ少なく、強くなったかは分かりません（$games。少なくとも ${TrainingStats.MIN_GROUPS * TrainingStats.GROUP_GAMES} 局要ります）。"
                }
            }
        }

    /** 画面にそのまま並べられる文（上から順に）。 */
    val lines: List<String>
        get() {
            fileProblem?.let { return listOf(it) }
            if (!trained) return listOf("まだ鍛えていません。")
            val out = ArrayList<String>()
            out += "これまでに $totalGames 局、$sessions 回鍛えました。"
            out += verdictLine
            recordLine?.let { out += it + (check?.let { c -> "（${c.tally.games} 局のうち。引き分け・決着なし ${c.tally.undecided}）" } ?: "") }
            candidate?.let { out += "新しく学んだ CPU を確かめ中です（${it.tally.games} 局）。強いと出るまでは、前の CPU を使います。" }
            if (cardsDropped > 0) out += "学んだあとに直した・消したカードが $cardsDropped 枚あります。そのカードの学んだ値は使いません。"
            out += if (inUse) "対戦では鍛えた CPU を使います。" else "対戦では学ぶ前の CPU を使います。"
            return out
        }

    /** [minutes] 分で鍛えられる局の見込み（前の回の速さから。確かめの分は除く。測っていなければ null）。 */
    fun estimateGames(minutes: Int): Int? =
        if (gamesPerMinute <= 0) null else (gamesPerMinute * minutes * (1 - CpuTrainingSession.CHECK_SHARE)).toInt()

    /**
     * [minutes] 分を選んだときに添える注意（無ければ null）。前の回の速さで、王者が替わりうるところ（a1・a2 の学習で、最初の
     * 王者が替わるのは 200〜400 局のあと）まで届かないなら、そう言う。初めて鍛えるときは速さが分からないので、その旨を言う。
     */
    fun adviceFor(minutes: Int): String? {
        val games = estimateGames(minutes) ?: return "初めて鍛えるときは、このカードで1分に何回対戦できるかを測りながら鍛えます。"
        val total = totalGames + games
        return when {
            total < FIRST_CHAMPION_GAMES ->
                "この時間では${games}回ほどしか対戦できません。これまでと合わせても${total}回で、CPU が何かを覚えるには（ふつう${FIRST_CHAMPION_GAMES}回ほど要ります）まだ足りません。長い時間を選ぶか、分けて続けてください（続きから鍛えます）。"
            games < 200 -> "この時間では${games}回ほど対戦できます（前回の速さから）。"
            else -> null
        }
    }

    companion object {
        /** 最初に王者が替わりうる、鍛えた局の数の目安（a1・a2：200〜400 局のあと）。 */
        const val FIRST_CHAMPION_GAMES = 400
    }
}

object CpuTraining {

    /** 鍛えられないなら、その理由（画面にそのまま出せる文）。鍛えられるなら null。 */
    fun refusal(library: Library, store: CpuTrainingStore? = null): String? {
        if (library.duelReadyDecks().isEmpty()) return TrainingTexts.noDeck(library)
        val load = store?.load()
        if (load is TrainingLoad.Refused) return load.reason
        return null
    }

    /**
     * 対戦で使う調整値：学んだ重みと、いまのライブラリで指紋の合うカードの値。読みの深さは OFF、知ってよいことは K0
     * （読みの深さは、別の段がこの上に `copy(depth = …)` で載せる）。鍛えた CPU が無い・使わない設定・ファイルを使えない・
     * 使える値が1つも残らない、のどれかなら null（学ぶ前の CPU で打つ）。
     */
    fun tuningFor(library: Library, store: CpuTrainingStore): CpuTuning? =
        (store.load() as? TrainingLoad.Ok)?.let { tuningFor(library, it.file) }

    /** ファイルの中身から（[tuningFor]）。 */
    fun tuningFor(library: Library, file: CpuTrainingFile): CpuTuning? {
        if (!file.useTrained) return null
        val (t, _) = file.play!!.model.tuningFor(library)
        if (t.cards.isEmpty() && t.weights == CpuWeights()) return null
        return t
    }

    /** 画面の説明。 */
    fun summary(library: Library, store: CpuTrainingStore): CpuTrainingSummary = when (val l = store.load()) {
        is TrainingLoad.Refused -> CpuTrainingSummary(
            trained = false, learned = false, lastTrainedAt = 0, totalGames = 0, sessions = 0, check = null, candidate = null,
            inUse = false, chosenByPlayer = false, cardsWithValues = 0, cardsDropped = 0, weightsChanged = false,
            gamesPerMinute = 0.0, fileProblem = l.reason, fileBytes = store.sizeBytes
        )
        is TrainingLoad.Ok -> summary(library, l.file, store.sizeBytes)
    }

    fun summary(library: Library, file: CpuTrainingFile, fileBytes: Long = 0): CpuTrainingSummary {
        val play = file.play
        val (tuning, dropped) = play?.model?.tuningFor(library) ?: (CpuTuning.NEUTRAL to 0)
        val learned = (play != null && !play.model.isEmpty) || (file.trainer?.champion?.any { it != 0.0 } == true)
        return CpuTrainingSummary(
            trained = file.totals.games > 0 || (file.trainer?.games ?: 0) > 0 || play != null,
            learned = learned,
            lastTrainedAt = file.totals.lastAt,
            totalGames = file.totals.games,
            sessions = file.totals.sessions,
            check = play,
            candidate = file.candidate,
            inUse = tuningFor(library, file) != null,
            chosenByPlayer = play != null && file.use?.model == play.model.key,
            cardsWithValues = tuning.cards.size,
            cardsDropped = dropped,
            weightsChanged = tuning.weights != CpuWeights(),
            gamesPerMinute = file.totals.gamesPerMinute,
            fileProblem = null,
            fileBytes = fileBytes
        )
    }

    /**
     * 「鍛えた CPU を使う」を [on] にする（いま対戦で使う CPU についての選択。新しい CPU に替わったら既定に戻る）。
     * 使える CPU が無い・ファイルを使えないなら false（何も変えない）。
     */
    fun setUse(store: CpuTrainingStore, on: Boolean): Boolean {
        var done = false
        store.update { f ->
            val p = f.play
            if (p == null || p.model.isEmpty) f else {
                done = true
                f.copy(use = UseChoice(on, p.model.key))
            }
        }
        return done
    }

    /** 「使う／使わない」をプレイヤーが選ぶ前（既定：強いと出たときだけ使う）に戻す。 */
    fun clearUseChoice(store: CpuTrainingStore) {
        store.update { it.copy(use = null) }
    }

    /** 鍛えたことを全部忘れる（ファイルを消す。動いている鍛える回は、次の保存で止まる）。 */
    fun forget(store: CpuTrainingStore) = store.forget()
}
