package com.cardforge.learn

import com.cardforge.game.CpuTuning
import com.cardforge.model.Library
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 「CPUを鍛える」の係。アプリに1つだけ置き（data/LibraryRepository.kt の `training`。保存データの係と同じだけ生きる）、
 * 画面が回転しても、ほかの画面へ移っても、鍛えている回はそのまま続く。画面はここから始め・止め・進み具合を見て・説明を読む。
 *
 * 鍛えたことのファイルは [store]（[dir] の中の cpu-training.json）。作っただけではファイルもフォルダーも作らない。
 */
class CpuTrainingHolder internal constructor(
    dir: File,
    /** いまのライブラリ（始めるとき・説明を作るときに読む）。 */
    private val library: () -> Library,
    /** 1回を作る（テストが、作った対戦で打つ回に差し替える）。 */
    private val newSession: (Library, CpuTrainingStore, TrainingRequest) -> CpuTrainingSession
) {
    constructor(dir: File, library: () -> Library) :
        this(dir, library, { lib, store, request -> CpuTrainingSession(lib, store, request) })

    /** 鍛えたことのファイル。 */
    val store = CpuTrainingStore(dir)

    /** 鍛える回を動かす場所。アプリが動いている間ずっと生きる（画面の寿命とは関係ない）。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val current = MutableStateFlow<CpuTrainingSession?>(null)

    /** いま動いている回、または最後に動いた回（アプリを起動してから）。まだ無ければ null。進み具合は `progress`。 */
    val session: StateFlow<CpuTrainingSession?> = current

    private val busy = MutableStateFlow(false)

    /** 鍛える回が動いているか（終わって後片付けが済むと false）。 */
    val running: StateFlow<Boolean> = busy

    private val changes = MutableStateFlow(0L)

    /** ファイルが変わったかもしれないたびに1つ増える（回が終わった・使う／使わない・忘れた）。[summary] を読み直す合図。 */
    val revision: StateFlow<Long> = changes

    /**
     * 鍛え始める（すぐ戻る）。もう動いている回があれば、新しくは始めずにその回を返す。
     * 鍛えられないとき（使えるデッキが無い・ファイルを使えない）も回は作られ、その回は理由を付けて FAILED で終わる
     * （先に [refusal] で確かめられる）。
     */
    fun start(request: TrainingRequest): CpuTrainingSession = synchronized(this) {
        current.value?.let { if (busy.value) return it }
        val s = newSession(library(), store, request)
        current.value = s
        busy.value = true
        scope.launch {
            try {
                s.run()
            } finally {
                // 合図は、動いている印を下ろす前に進める（「動いていない」を見た画面・テストが、すぐ読み直せば新しい説明になる）。
                changes.value++
                busy.value = false
            }
        }
        s
    }

    /** 止める（すぐ戻る）。ここまでの王者と途中の値は残る。動いていなければ何もしない。 */
    fun stop() {
        current.value?.stop()
    }

    /** 鍛えられないなら、その理由（画面にそのまま出せる文）。鍛えられるなら null。 */
    fun refusal(): String? = CpuTraining.refusal(library(), store)

    /** 画面の説明（ファイルを読む）。 */
    fun summary(): CpuTrainingSummary = CpuTraining.summary(library(), store)

    /** 「鍛えた CPU を使う」の入・切。使える CPU が無い・ファイルを使えないなら false（何も変えない）。 */
    fun setUse(on: Boolean): Boolean = CpuTraining.setUse(store, on).also { changes.value++ }

    /** 「使う／使わない」を既定（強いと出たときだけ使う）に戻す。 */
    fun clearUseChoice() {
        CpuTraining.clearUseChoice(store)
        changes.value++
    }

    /** 鍛えたことを全部忘れる。動いている回は止め、その回はもう何も書かない。 */
    fun forget() {
        stop()
        CpuTraining.forget(store)
        changes.value++
    }

    /**
     * デュエルで使う、鍛えた CPU の調整値（読みの深さは OFF。設定の深さはこの上に載せる）。鍛えた CPU が無い・使わない設定・
     * ファイルを使えないなら null（いまの CPU で打つ）。一度も鍛えていなければ、ファイルもフォルダーも作らずに null。
     */
    fun duelTuning(library: Library = this.library()): CpuTuning? =
        if (!store.file.exists()) null else CpuTraining.tuningFor(library, store)
}
