package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*

/**
 * 盤面を手で組むテスト（攻撃の見通し・攻守の内訳・ターン終了の確認など）で使う部品。
 * 既存の共通部品（ScriptedPlay.kt など）は変えずに、ここに足す。
 */
object TestBoard {
    /** A（ターンプレイヤー）と B の、まっさらな盤面。 */
    fun game(
        interaction: Interaction = Scripted(),
        turn: Int = 2,
        phase: Phase = Phase.BATTLE
    ): Pair<GameState, GameEngine> {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        state.turnPlayerIndex = 0
        state.turn = turn
        state.phase = phase
        return state to GameEngine(state, interaction)
    }

    fun monster(
        name: String,
        atk: Int = 1500,
        def: Int = 1000,
        effect: EffectText? = null,
        level: Int = 4
    ) = CardInstance(
        newId(),
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = atk, def = def, effect = effect)
    )

    fun spell(name: String, effect: EffectText? = null) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = CardKind.SPELL, effect = effect))

    /** 「永続」の効果1つ。 */
    fun continuous(vararg actions: Action, conditions: List<Condition> = emptyList()) = EffectText(
        clauses = listOf(
            EffectClause(mode = ActivationMode.CONTINUOUS, conditions = conditions, actions = actions.toList())
        )
    )

    /** 発動する効果1つ（自分のメインフェイズに使う）。 */
    fun activated(vararg actions: Action) = EffectText(clauses = listOf(EffectClause(actions = actions.toList())))

    val itself = CardScope(selfOnly = true)

    /** [who] のフィールドの全てのモンスター。 */
    fun monsters(who: PlayerRef) =
        CardScope(who = who, zone = ZoneType.MONSTER_ZONE, selection = SelectionMode.ALL)

    /** 裏側守備表示で置く。 */
    fun setFaceDown(card: CardInstance): CardInstance {
        card.faceDown = true
        card.position = Position.DEFENSE
        return card
    }

    fun defense(card: CardInstance): CardInstance {
        card.position = Position.DEFENSE
        return card
    }
}

/**
 * 「誰も応答しない」を作る窓口。[declining] の間は、応答も任意の誘発も聞かれない（聞かれても断る）。
 * 選ばないと進めない問い合わせには、候補の先頭から最小の枚数で答える。
 * [declining] でない間は [inner] にそのまま渡す。
 */
class DecliningGate(private val inner: Interaction) : Interaction {
    var declining = false

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, subject: CardInstance?
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo(subject = subject))

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
    ): List<CardInstance> =
        if (declining) candidates.take(min) else inner.chooseCards(playerIndex, prompt, candidates, min, max, info)

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? =
        inner.chooseZone(playerIndex, prompt, freeZones)

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean = confirm(playerIndex, prompt, PromptInfo())

    override suspend fun confirm(playerIndex: Int, prompt: String, subject: CardInstance?): Boolean =
        confirm(playerIndex, prompt, PromptInfo(subject = subject))

    override suspend fun confirm(playerIndex: Int, prompt: String, info: PromptInfo): Boolean =
        if (declining) false else inner.confirm(playerIndex, prompt, info)

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>): Int =
        chooseOption(playerIndex, prompt, options, PromptInfo())

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>, info: PromptInfo): Int =
        if (declining) 0 else inner.chooseOption(playerIndex, prompt, options, info)

    override suspend fun notify(playerIndex: Int, message: String) = inner.notify(playerIndex, message)

    override fun skipsResponses(playerIndex: Int): Boolean = declining || inner.skipsResponses(playerIndex)
}

/** 合図を書いた瞬間に集める。 */
class SignalRecorder : GameStateListener {
    val signals = mutableListOf<BoardSignal>()
    override fun signalled(signal: BoardSignal) {
        signals += signal
    }
}

/**
 * でたらめに答える相手（軽い版）。[FuzzInteraction] と違って盤面の検査をしないので速い。
 * 決まりの検査ではなく、いろいろな盤面を作るためだけに使う。
 */
class RandomAnswers(private val rng: java.util.Random) : Interaction {
    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int
    ): List<CardInstance> = chooseCards(playerIndex, prompt, candidates, min, max, PromptInfo())

    override suspend fun chooseCards(
        playerIndex: Int, prompt: String, candidates: List<CardInstance>, min: Int, max: Int, info: PromptInfo
    ): List<CardInstance> {
        if (info.cancellable && rng.nextInt(4) == 0) return emptyList()
        val upper = minOf(max, candidates.size)
        val lower = minOf(min, upper)
        val n = if (upper <= lower) lower else lower + rng.nextInt(upper - lower + 1)
        return candidates.shuffled(rng).take(n)
    }

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>): Int? = freeZones.firstOrNull()

    override suspend fun confirm(playerIndex: Int, prompt: String): Boolean = rng.nextBoolean()

    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>): Int =
        if (options.isEmpty()) 0 else rng.nextInt(options.size)
}
