package com.cardforge

import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.yield

/**
 * 台本どおりに答える相手。問い合わせは全部覚える。
 *
 * レビューで見つかった不具合のテストで共通に使う。既定の答えは「いちばん控えめな答え」：
 * カードは min 枚を先頭から（min が 0 なら選ばない）、はい／いいえは「はい」、選択肢は1つ目。
 */
class Scripted : Interaction {
    class Asked(
        val playerIndex: Int,
        val prompt: String,
        val info: PromptInfo,
        val candidates: List<CardInstance>,
        val min: Int,
        val max: Int
    ) {
        /** 画面で決定も、やめるもできない問い合わせか（候補が足りず、やめられない）。 */
        val unanswerable: Boolean get() = min > candidates.size && !info.cancellable
    }

    val asked = mutableListOf<Asked>()
    val notices = mutableListOf<String>()
    val skipping = mutableSetOf<Int>()

    /** カードの問い合わせへの答え。null を返すと既定の答え。 */
    var cards: (Asked) -> List<CardInstance>? = { null }
    var option: (Asked, List<String>) -> Int = { _, _ -> 0 }
    var yes: (Asked) -> Boolean = { true }

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
    ) = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
    ): List<CardInstance> {
        val entry = Asked(playerIndex, prompt, info, candidates, min, max)
        asked += entry
        return cards(entry) ?: candidates.take(min)
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String) = confirm(playerIndex, prompt, PromptInfo())

    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean {
        val entry = Asked(playerIndex, prompt, info, emptyList(), 0, 0)
        asked += entry
        return yes(entry)
    }

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) =
        chooseOption(playerIndex, prompt, options, PromptInfo())

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int {
        val entry = Asked(playerIndex, prompt, info, emptyList(), 0, 0)
        asked += entry
        return option(entry, options)
    }

    override suspend fun notify(playerIndex: Int, message: String) {
        notices += message
    }

    override fun skipsResponses(playerIndex: Int) = playerIndex in skipping

    fun of(purpose: PromptPurpose) = asked.filter { it.info.purpose == purpose }
}

/** A（先攻）と B の2人の、まっさらな盤面。 */
fun scriptedGame(
    interaction: Interaction,
    turn: Int = 2,
    phase: Phase = Phase.MAIN1
): Pair<GameState, GameEngine> {
    val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
    state.turnPlayerIndex = 0
    state.turn = turn
    state.phase = phase
    return state to GameEngine(state, interaction)
}

fun testCard(
    name: String,
    kind: CardKind,
    effect: EffectText? = null,
    level: Int = 4,
    atk: Int = 1200,
    def: Int = 800
) = CardInstance(
    newId(), CardDef(id = newId(), name = name, kind = kind, level = level, atk = atk, def = def, effect = effect)
)

/** 効果1つだけの魔法。 */
fun testSpell(name: String, vararg actions: Action, costs: List<Cost> = emptyList()) = testCard(
    name, CardKind.SPELL, EffectText(clauses = listOf(EffectClause(costs = costs, actions = actions.toList())))
)

/** [owner] の魔法・罠ゾーン [zone] に、前のターンから伏せてある罠。 */
fun setTrap(owner: PlayerState, trap: CardInstance, zone: Int = 0, onTurn: Int = 1): CardInstance {
    trap.faceDown = true
    trap.setOnTurn = onTurn
    owner.spellTrapZones[zone] = trap
    return trap
}

/** 初期データのデッキで組んだ、画面の入口（DuelController）。 */
fun testController(versusAi: Boolean = false): DuelController {
    val library = DefaultData.seed()
    val deck = library.decks.first()
    return DuelController(
        library,
        DuelConfig(deck.id, deck.id, "あなた", if (versusAi) "CPU" else "相手", versusAi = versusAi, firstPlayer = 0)
    ).also { it.aiPauseScale = 10_000f }
}

/** 問い合わせが出るか、操作が終わるまで進める。 */
suspend fun untilPromptOrIdle(c: DuelController) {
    yield()
    var guard = 0
    while (c.busy && c.pendingPrompt == null && guard++ < 100_000) yield()
}

/** 問い合わせにはいちばん控えめな答え（選ばない・いいえ・1つ目）を返しながら、操作が終わるまで進める。 */
suspend fun settleModestly(c: DuelController, answerYes: Boolean = false) {
    yield()
    var guard = 0
    while (c.busy && guard++ < 100_000) {
        when (val prompt = c.pendingPrompt) {
            is DuelPrompt.CardSelection ->
                c.resolveSelection(if (prompt.min == 0) emptyList() else prompt.candidates.take(prompt.min), prompt)

            is DuelPrompt.Confirm -> c.resolveConfirm(answerYes, prompt)
            is DuelPrompt.Options -> c.resolveOption(0, prompt)
            null -> Unit
        }
        yield()
    }
}
