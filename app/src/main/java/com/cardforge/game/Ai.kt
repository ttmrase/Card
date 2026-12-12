package com.cardforge.game

import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import kotlinx.coroutines.delay

/** [inst] を持っているプレイヤーの番号。どこにも無ければ null。 */
fun GameState.ownerIndexOf(inst: CardInstance): Int? {
    for (player in players) {
        val found = player.monsterZones.any { it === inst } ||
            player.spellTrapZones.any { it === inst } ||
            player.hand.any { it === inst } ||
            player.deck.any { it === inst } ||
            player.graveyard.any { it === inst } ||
            player.banished.any { it === inst }
        if (found) return player.index
    }
    return null
}

/**
 * AI 側の選択を自動で行う [Interaction]。
 *
 * 「自分のカードなら弱いもの、相手のカードなら強いもの」を選ぶ、という
 * 単純だが大抵の効果で妥当に働くヒューリスティックで動く。
 */
class AiInteraction(
    private val state: GameState,
    private val aiIndex: Int
) : Interaction {

    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    /**
     * 説明付きの選択。[PromptInfo.hiddenCandidates] のカード（AI からは中身が見えない、相手の裏側のカードや手札）は、
     * 攻撃力・守備力を見ずに並べる（強さは0とみなし、並んでいる順のまま）。本当の値で選ぶと、相手の裏側のカードや
     * 手札のうち、いちばん強いものだけをいつも狙えてしまう（人には見えないものを AI だけが見ている）。
     */
    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        info: PromptInfo
    ): List<CardInstance> {
        if (candidates.isEmpty()) return emptyList()

        val ranked = candidates.sortedWith(
            compareByDescending<CardInstance> { card ->
                val ownedByAi = state.ownerIndexOf(card) == aiIndex
                // 見えないカードの強さは分からない。見えているカードの値だけを使う。
                val known = !info.hides(card) && state.mayKnow(card, aiIndex)
                val power = if (known) maxOf(card.atkValue, card.defValue) else 0
                // 相手のカードは強いものから、自分のカードは弱いものから選ぶ。
                if (ownedByAi) -power else power + 100_000
            }
        )
        val take = if (min > 0) min else 1
        return ranked.take(take.coerceAtMost(max.coerceAtLeast(1)))
    }

    override suspend fun chooseZone(
        playerIndex: Int,
        prompt: String,
        freeZones: List<Int>
    ): Int? = freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean = true

    override suspend fun chooseOption(
        playerIndex: Int,
        prompt: String,
        options: List<String>
    ): Int = 0
}

/**
 * 対戦相手の思考ルーチン。1ターン分の行動をまとめて実行する。
 */
class AiController(
    private val engine: GameEngine,
    private val aiIndex: Int,
    /**
     * 1手ごとの基本の間。0 だとテストが速く回り、実機では相手の動きを追える。
     * 実際の間は手の種類と演出の速さで変わる（[AiPacing.pauseAfter]）。
     */
    private val pauseMillis: Long = 0L,
    /** 1手ごとに、画面の演出が追いつくのを待つ。テストでは何もしない。 */
    private val pacer: suspend () -> Unit = {},
    /** 間を縮める倍率。設定の「演出の速さ」に合わせるためのもの。2 なら間は半分。 */
    private val pauseScale: () -> Float = { 1f }
) {

    private val state get() = engine.state
    private val me get() = state.players[aiIndex]

    /** いま打っているターンの番号。 */
    private var myTurn = -1

    /**
     * まだ自分のターンの続きか。
     *
     * 「ターンを終了する」効果（自分の魔法や、攻撃に応じた相手の罠）で、打っている途中に
     * 相手のターンへ移ることがある。そのあとも打ち続けると、相手のフェイズを進めたり、
     * 最後の「ターン終了」で相手のターンまで終わらせたりしてしまう。エンジンを呼ぶたびに確かめる。
     */
    private fun stillMine(): Boolean =
        !state.finished && state.turn == myTurn && state.turnPlayerIndex == aiIndex

    /**
     * 相手の行動が見えるように、1手のあとで待つ。何が見えたか（[outcome]）と演出の速さで、待ち方を決める
     * （[AiPacing]）。画面に何も起きなかった手のあとは、演出も待たず、間も置かない。
     */
    private suspend fun pause(outcome: AiStepOutcome) {
        if (!stillMine()) return
        if (!AiPacing.waitsForPresentation(outcome)) return
        pacer()
        val wait = AiPacing.pauseAfter(outcome, pauseMillis, pauseScale())
        if (wait > 0) delay(wait)
    }

    /** 1手（[block]）を打ち、その手で画面に何が起きたかを見て待つ。 */
    private suspend fun step(kind: AiStep, block: suspend () -> Unit) {
        val signals = state.signalCount
        val phase = state.phase
        val turn = state.turn
        block()
        pause(
            AiStepOutcome(
                kind,
                signals = (state.signalCount - signals).toInt(),
                phaseChanged = state.phase != phase || state.turn != turn
            )
        )
    }

    suspend fun playTurn() {
        if (state.finished || state.turnPlayerIndex != aiIndex) return
        myTurn = state.turn

        // メインフェイズ1。ターンの帯とドローは、この手番が回ってきたときに出ている。まずそれを見届ける。
        if (state.phase == Phase.DRAW) engine.advancePhase()
        if (!stillMine()) return
        pause(AiStepOutcome(AiStep.TURN_START, signals = 1, phaseChanged = true))
        playMainPhase()
        if (!stillMine()) return

        // バトルフェイズ。
        if (state.turn > 1) {
            while (state.phase != Phase.BATTLE && stillMine()) {
                if (state.phase == Phase.MAIN2 || state.phase == Phase.END) break
                step(AiStep.PHASE) { engine.advancePhase() }
            }
            if (stillMine() && state.phase == Phase.BATTLE) playBattlePhase()
        }
        if (!stillMine()) return

        // 残りの伏せカードを置いてターンを終える。
        step(AiStep.SET_CARDS) {
            if (state.phase == Phase.BATTLE) engine.advancePhase()
            if (stillMine()) setSpellsAndTraps()
        }
        if (stillMine()) engine.endTurnImmediately()
    }

    private suspend fun playMainPhase() {
        // 発動できる魔法・モンスター効果を順に使う（無限ループを避けるため回数を制限）。
        repeat(4) {
            if (!stillMine()) return
            val playable = engine.activatableCards(me)
                .filter { it.card.kind != CardKind.TRAP }
                .sortedByDescending { it.card.kind == CardKind.SPELL }
            val next = playable.firstOrNull() ?: return@repeat
            step(AiStep.ACTIVATE) { engine.activateCard(next, me) }
        }
        if (!stillMine()) return

        step(AiStep.SUMMON) { summonBestMonster() }
    }

    private suspend fun summonBestMonster() {
        val summonable = me.hand
            .filter { it.card.kind == CardKind.MONSTER && engine.canNormalSummon(it, me) }
            .sortedByDescending { it.card.atk }

        val best = summonable.firstOrNull() ?: return

        // リリースが必要な場合、盤面が薄くなりすぎるなら下級を優先する。
        val need = best.card.tributesRequired
        val choice = if (need > 0 && me.monsters.size <= need) {
            summonable.firstOrNull { it.card.tributesRequired == 0 } ?: best
        } else {
            best
        }

        // 攻撃力より守備力が高く、かつ攻撃力が低いモンスターはセットする。
        val shouldSet = choice.card.atk < 1500 && choice.card.def > choice.card.atk
        engine.normalSummon(choice, me, asSet = shouldSet)
    }

    private suspend fun playBattlePhase() {
        // 攻撃力の高い順に攻撃させる。盤面は攻撃ごとに変わるので毎回取り直す。
        var guard = 0
        // 攻撃を見送ったモンスター。「攻撃した」印（[CardInstance.hasAttacked]）は付けない：付けると、相手の画面では
        // 攻撃したモンスターとして薄く描かれ、「このターンは、もう攻撃した。」と読めてしまう（本当は攻撃していない）。
        val heldBack = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CardInstance, Boolean>())
        while (stillMine() && state.phase == Phase.BATTLE && guard++ < MAX_ATTACK_ITERATIONS) {
            val attacker = me.monsters
                .filter { it !in heldBack && engine.canStartAttack(it) }
                .maxByOrNull { engine.atkOf(it) } ?: break

            val defenders = engine.attackTargets()
            if (defenders.isEmpty()) {
                step(AiStep.ATTACK) { engine.declareAttack(attacker, null) }
                continue
            }

            val target = pickTarget(attacker, defenders)
            if (target == null) {
                // 勝てる相手がいないので、この打点での攻撃は見送る。
                heldBack += attacker
                continue
            }
            step(AiStep.ATTACK) { engine.declareAttack(attacker, target) }
        }
    }

    /** 戦闘で損をしない相手を選ぶ。無ければ null。 */
    private fun pickTarget(
        attacker: CardInstance,
        defenders: List<CardInstance>
    ): CardInstance? {
        val attack = engine.atkOf(attacker)

        // 裏側のモンスターは中身が読めないので、そこそこの打点なら殴ってみる。
        val faceDown = defenders.filter { it.faceDown }
        val faceUp = defenders.filter { !it.faceDown }

        val beatable = faceUp.filter { defender ->
            if (defender.position == Position.ATTACK) attack > engine.atkOf(defender)
            else attack > engine.defOf(defender)
        }
        // 攻撃表示の相手を優先し、その中で一番打点が高いものを狙う。
        val best = beatable
            .sortedWith(
                compareByDescending<CardInstance> { it.position == Position.ATTACK }
                    .thenByDescending { engine.atkOf(it) }
            )
            .firstOrNull()
        if (best != null) return best

        if (faceDown.isNotEmpty() && attack >= 1800) return faceDown.first()
        return null
    }

    private fun setSpellsAndTraps() {
        val settable = me.hand.filter { it.card.kind != CardKind.MONSTER }
        for (card in settable) {
            if (!engine.canSetSpellTrap(card, me)) continue
            engine.setSpellTrap(card, me)
        }
    }

    private companion object {
        /** 攻撃の while ループが暴走しないための上限。 */
        const val MAX_ATTACK_ITERATIONS = 10
    }
}
