package com.cardforge.learn

import com.cardforge.game.AiController
import com.cardforge.game.AiInteraction
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.game.GameSetup
import com.cardforge.game.GameState
import com.cardforge.game.Interaction
import com.cardforge.game.PromptInfo
import com.cardforge.model.Deck
import com.cardforge.model.Library
import kotlinx.coroutines.runBlocking

// ===========================================================================
// CPU どうしの対戦を、画面なしで1局打つ（CPU の学習と、その確かめに使う）。
//
// 画面の窓口（DuelController）を通さず、エンジンと2つの CPU（AiController・AiInteraction）だけで打つ。間（演出の待ち）は
// 置かない。乱数は種だけから作る（デッキの並び・エンジンの乱数）ので、同じ種・同じ CPU なら同じ対戦になる。壁時計は読まない。
// Android の部品は使わないので、スマホでは画面の外の別のスレッドで回せる。
// ===========================================================================

/** 1局の結果。[winner] は勝った席（引き分け・決着しないまま [turns] が上限に達したときは null）。 */
class SelfPlayResult(
    val winner: Int?,
    val turns: Int,
    val finished: Boolean,
    val first: Int,
    /** 対戦のログ全体の要約（同じ対戦かどうかを比べるためのもの。[logDigest]）。 */
    val digest: Long,
    /** CPU がターンを進められず、途中でやめた（ターンの上限で打ち切ったのとは別。鍛える時間では無効の局に数える）。 */
    val stuck: Boolean = false
)

/** 1局の設定。[first] は先攻の席。 */
class SelfPlayDuel(
    val library: Library,
    val deck0: Deck,
    val deck1: Deck,
    val seed: Long,
    val first: Int,
    val maxTurns: Int = DEFAULT_MAX_TURNS
) {
    companion object {
        /** 決着しないまま打ち切るターン数（CPU の確かめの対戦と同じ）。 */
        const val DEFAULT_MAX_TURNS = 60
    }
}

/**
 * 1つの席の CPU。メインフェイズ・戦闘を打つ [controller] と、問い合わせに答える [answers] の組。
 * [make] は対戦ごとに新しく作る（CPU は対戦をまたいで何も覚えない）。
 */
class SelfPlaySeat(val controller: AiController, val answers: Interaction)

/** 席の CPU の作り方。既定は、いまの CPU（学んだことを使わない）。 */
fun interface SeatFactory {
    fun make(engine: GameEngine, state: GameState, seat: Int, answers: () -> Interaction): SelfPlaySeat
}

object CpuSelfPlay {

    /** いまの CPU（学んだことを使わない）。 */
    val PLAIN = SeatFactory { engine, state, seat, _ -> SelfPlaySeat(AiController(engine, seat), AiInteraction(state, seat)) }

    /**
     * [duel] を打つ。席0は [seat0]、席1は [seat1] の CPU。[observer] は1ターンごと（ターンの終わり、または決着）に呼ばれる
     * （学習が盤面の統計を取る口。盤面を変えてはいけない）。
     */
    fun play(
        duel: SelfPlayDuel,
        seat0: SeatFactory = PLAIN,
        seat1: SeatFactory = PLAIN,
        observer: SelfPlayObserver? = null,
        /**
         * 見張り（鍛える時間：TrainingSession）。問い合わせ1回ごとと、ターンの終わりごとに呼ぶ。やめるときは例外を投げる
         * （その局はそこで終わり、例外がこの関数から出る）。null なら呼ばない（いままでとまったく同じ）。
         */
        guard: (() -> Unit)? = null
    ): SelfPlayResult {
        val state = GameSetup.build(
            duel.library, duel.deck0, "A", duel.deck1, "B",
            firstPlayer = duel.first,
            random = kotlin.random.Random(duel.seed),
            newUid = run { var n = 0; { "c" + (n++).toString().padStart(3, '0') } }
        )
        val router = SeatRouter(guard)
        val engine = GameEngine(state, router, kotlin.random.Random(duel.seed * 31 + 7))
        val seats = arrayOf(
            seat0.make(engine, state, 0) { router },
            seat1.make(engine, state, 1) { router }
        )
        router.seats = arrayOf(seats[0].answers, seats[1].answers)
        observer?.started(state)
        var gaveUp = false
        runBlocking {
            var stuck = 0
            while (!state.finished && state.turn <= duel.maxTurns) {
                val turn = state.turn
                val player = state.turnPlayerIndex
                seats[player].controller.playTurn()
                observer?.turnEnded(state, turn, player)
                guard?.invoke()
                // CPU がターンを進められなかった（エンジンの答えが無いなど）ときは、同じ盤面で回り続けないようにやめる。
                if (!state.finished && state.turn == turn && state.turnPlayerIndex == player) {
                    if (++stuck > 2) { gaveUp = true; break }
                } else {
                    stuck = 0
                }
            }
        }
        observer?.ended(state)
        state.listener = null
        return SelfPlayResult(
            winner = if (state.finished) state.winnerIndex else null,
            turns = state.turn,
            finished = state.finished,
            first = duel.first,
            digest = logDigest(state),
            stuck = gaveUp
        )
    }

    /**
     * 対戦のログ全体（行の文・種類・席）と決着の要約。同じ種で打った2つの対戦が同じかを比べる（学んだことが無いときの
     * CPU が、いまの CPU とまったく同じに打つことの確かめ）。64 ビットの FNV-1a。
     */
    fun logDigest(state: GameState): Long {
        var h = FNV_OFFSET
        fun mix(s: String) {
            for (ch in s) {
                h = (h xor ch.code.toLong()) * FNV_PRIME
            }
            h = (h xor 0x1fL) * FNV_PRIME
        }
        for (e in state.logEntries) {
            mix(e.text)
            mix(e.kind.name)
            mix("${e.turn}:${e.actor ?: -1}")
        }
        mix("winner=${state.winnerIndex} finished=${state.finished} turn=${state.turn}")
        for (p in state.players) mix("life=${p.life} hand=${p.hand.size} deck=${p.deck.size}")
        return h
    }

    private const val FNV_OFFSET = -0x340d631b7bdddcdbL
    private const val FNV_PRIME = 0x100000001b3L
}

/** 対戦を見ている口（学習の統計）。盤面を読むだけで、変えない。 */
interface SelfPlayObserver {
    fun started(state: GameState) {}
    fun turnEnded(state: GameState, turn: Int, player: Int) {}
    fun ended(state: GameState) {}
}

/** 問い合わせを、聞かれた席の CPU に渡す。[guard] があれば、渡す前に呼ぶ（[CpuSelfPlay.play]）。 */
private class SeatRouter(private val guard: (() -> Unit)?) : Interaction {
    lateinit var seats: Array<Interaction>

    private fun of(playerIndex: Int): Interaction {
        guard?.invoke()
        return seats[if (playerIndex == 1) 1 else 0]
    }

    override suspend fun chooseCards(playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int) =
        of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max)

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, subject: CardInstance?
    ) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, subject)

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
    ) = of(playerIndex).chooseCards(playerIndex, prompt, candidates, min, max, info)

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) =
        of(playerIndex).chooseZone(playerIndex, prompt, freeZones)

    override suspend fun confirm(playerIndex: Int, prompt: String) = of(playerIndex).confirm(playerIndex, prompt)

    override suspend fun confirm(playerIndex: Int, prompt: String, subject: CardInstance?) =
        of(playerIndex).confirm(playerIndex, prompt, subject)

    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo) =
        of(playerIndex).confirm(playerIndex, prompt, info)

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
        of(playerIndex).chooseOption(playerIndex, prompt, options)

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo) =
        of(playerIndex).chooseOption(playerIndex, prompt, options, info)

    override suspend fun notify(playerIndex: Int, message: String) = of(playerIndex).notify(playerIndex, message)

    override fun skipsResponses(playerIndex: Int) = of(playerIndex).skipsResponses(playerIndex)

    override suspend fun noChoiceWindow(playerIndex: Int, prompt: String, info: PromptInfo) =
        of(playerIndex).noChoiceWindow(playerIndex, prompt, info)
}
