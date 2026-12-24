package com.cardforge.game

import com.cardforge.model.CardDef

// ===========================================================================
// CPU の打ち方の調整値（a1：CPU の学習）
//
// いままで定数だった、盤面の点数の重み（CpuJudge.score）と判断の境目（Ai.kt）を1つにまとめ、学んだカードの値（カードごとの
// 「場にあると得」「手札にあると得」）を足せるようにしたもの。学習（com.cardforge.learn）が作り、AiController と
// AiInteraction が受け取る。
//
// 既定（[CpuTuning.NEUTRAL]）は、いまの定数そのまま・カードの値なし：学んだことが無ければ、CPU はいままでとまったく同じに打つ
// （同じ種なら同じ対戦。LearnNeutralReplayTest が確かめる）。重みは掛け算で入れるので、既定の 1.0 は数値も変えない。
//
// 公平さ：カードの値を使うのは、CPU の席がそのカードを知ってよいとき（[GameState.mayKnow]：自分のカード、相手の表側・
// 見せたカード）だけ。「もしも」の盤面では、知らないカードは中身の無い代わりのカード（CpuStandIns）になっていて、値は付かない。
// 知ってよいかは [CpuSight.knows] で尋ねる（a2：知ってよいことの段階 [knowledge]。既定の K0 では mayKnow そのもの）。
// ===========================================================================

/**
 * 盤面の点数の重みと、判断の境目。既定は Ai.kt・CpuJudge.kt の定数と同じ値。
 * 点数の重み（[oppLife] から [lowDeck]）は CpuJudge.score の各項に掛ける・置き換える。判断の境目は Ai.kt の同じ名前の定数。
 */
data class CpuWeights(
    /** 相手のライフ1ポイントの重さ（点数の −相手のライフ に掛ける）。 */
    val oppLife: Double = 1.0,
    /** 自分のライフの値（CpuJudge.lifeValue）に掛ける。 */
    val ownLife: Double = 1.0,
    /** 場のモンスターの値（攻守からの値）に掛ける。 */
    val monster: Double = 1.0,
    /** 手札1枚の値（CpuJudge.HAND_CARD）。 */
    val handCard: Double = CpuJudge.HAND_CARD,
    /** 魔法・罠ゾーンのカード1枚の値（CpuJudge.ZONE_CARD）。 */
    val zoneCard: Double = CpuJudge.ZONE_CARD,
    /** デッキから手札・場に来たカード1枚の値（CpuJudge.DECK_CARD）。 */
    val deckCard: Double = CpuJudge.DECK_CARD,
    /** 次の相手のターンに受けそうな損の重み（CpuJudge.INCOMING_WEIGHT）。 */
    val incoming: Double = CpuJudge.INCOMING_WEIGHT,
    /** このターンにまだ与えられそうなダメージの重み（0.8）。 */
    val turnDamage: Double = 0.8,
    /** 相手のライフに届くときの上乗せ（CpuJudge.LETHAL_BONUS）。 */
    val lethalBonus: Double = CpuJudge.LETHAL_BONUS,
    /** 手札のモンスターの打点の重み（CpuJudge.HAND_STRIKE_WEIGHT）。 */
    val handStrike: Double = CpuJudge.HAND_STRIKE_WEIGHT,
    /** 届いて余る打点の重み（CpuJudge.LETHAL_MARGIN_WEIGHT）。 */
    val lethalMargin: Double = CpuJudge.LETHAL_MARGIN_WEIGHT,
    /** デッキが3枚より少ないときの、足りない1枚ごとの損（800）。 */
    val lowDeck: Double = 800.0,
    /** メインフェイズの手を打つ、何もしないより上がる点数の下限（AiController.MIN_GAIN）。 */
    val minGain: Double = 25.0,
    /** 自分のメインフェイズに罠を使う、上がる点数の下限（AiController.TRAP_HOLD）。 */
    val trapHold: Double = 800.0,
    /** 「無効にする」で答える重さの下限（AiInteraction.NEGATE_AT）。 */
    val negateAt: Double = 700.0,
    /** 最後の1枚の「無効にする」で答える重さの下限（AiInteraction.LAST_NEGATE_AT）。 */
    val lastNegateAt: Double = 1100.0,
    /** ほかの応答の効果を使う値の下限（AiInteraction.OTHER_RESPONSE_AT）。 */
    val otherResponseAt: Double = 800.0,
    /** 相手のターン・バトルフェイズなどで発動する値の下限（AiInteraction.PHASE_ACTIVATION_AT）。 */
    val phaseActivationAt: Double = 300.0
)

/**
 * 相手のデッキの見込み（a1 の「デッキを知っている」型。決めるのは持ち主）。見えない裏側のモンスターの攻撃力・守備力（いまは
 * どちらも 1500 とみなす）と、相手が次のターンに出しそうなモンスターの攻撃力（いまは 1500）を、相手がこれまでに使った
 * デッキの中身（カードの一覧）から見込んだ値にする。いまの対戦の見えないカードそのものは読まない：見えないカードを入れ替えても
 * 同じ値になる。
 */
data class CpuGuess(val atk: Int, val def: Int, val attacker: Int)

/** 学んだカード1種の値（ライフのポイントと同じ単位）。[field] は場にあるときの上乗せ、[hand] は手札にあるときの上乗せ。 */
data class CpuCardValue(val field: Double = 0.0, val hand: Double = 0.0)

/**
 * CPU の調整値。[weights] は点数の重みと判断の境目、[cards] は学んだカードの値（カードの id ごと。その対戦のカードの中身と
 * 指紋（[CpuCardPrint]）が合うものだけが入っている：[CpuTuning.forDuel]）。
 */
class CpuTuning(
    val weights: CpuWeights = CpuWeights(),
    val cards: Map<String, CpuCardValue> = emptyMap(),
    /** 相手のデッキの見込み（[CpuGuess]）。null なら、いまの決まった値（1500）。 */
    val guess: CpuGuess? = null,
    /**
     * 先読みの幅（測るためのもの：学習の効き目と、先読みを広げた効き目を比べる。a1）。1つの判断で試す手の数
     * （[MAX_SIMS_PER_DECISION]）・発動の候補の数（AiController.MAX_ACTIVATION_SIMS）・「もしも」と点数の手間の上限の倍率。
     * 既定はいまの値。広げると1つの判断の手間が増えるので、製品の CPU では既定のまま使う。
     */
    val lookAhead: Int = MAX_SIMS_PER_DECISION,
    val activationSims: Int = 5,
    val workScale: Long = 1L,
    /**
     * CPU が知ってよいことの段階（a2。[CpuKnowledge]）。既定は K0（いまのまま）。K1〜K3 は実験のためのもので、対戦ごと・席ごとに
     * 作って渡す（[CpuKnowledge.forDuel]）。画面からは選べない。
     */
    val knowledge: CpuKnowledge = CpuKnowledge.STRICT,
    /** K1 以上で、点数を打つ盤面の数え上げ（[CpuSight.onBoard] が入れる）。ふだんは null。 */
    val unseen: CpuUnseen? = null
) {
    /** カードの値が1つも無い（点数にカードごとの上乗せをしない）。 */
    val noCards: Boolean = cards.isEmpty()

    /** [knowledge] だけを替えたもの（a2）。 */
    fun withKnowledge(k: CpuKnowledge): CpuTuning =
        CpuTuning(weights, cards, guess, lookAhead, activationSims, workScale, k, unseen)

    /** 盤面の数え上げ [u] を入れたもの（a2。見込みの値 [guess] も、数え上げのものに替える）。 */
    internal fun seeing(u: CpuUnseen): CpuTuning =
        CpuTuning(weights, cards, u.guess, lookAhead, activationSims, workScale, knowledge, u)

    /**
     * [viewer] の席から見た、場の [card] の上乗せ。知ってはいけないカード・代わりのカード・学んでいないカードは 0。
     * K1 以上で数え上げがあれば（[unseen]）、代わりのカード（見えない裏側）は、山の学んだ値の見込み。
     */
    fun fieldValue(card: CardInstance, state: GameState, viewer: Int): Double {
        if (noCards) return 0.0
        if (CpuStandIns.isStandIn(card)) return unseen?.let {
            if (card.card === CpuStandIns.faceDownMonster) it.monsterValue
            else if (card.card === CpuStandIns.setCard) it.setValue
            else 0.0
        } ?: 0.0
        val v = cards[card.card.id] ?: return 0.0
        return if (CpuSight.knows(state, card, viewer)) v.field else 0.0
    }

    /** [viewer] の席の手札の [card] の上乗せ（自分の手札だけ。知ってはいけないカードは 0）。 */
    fun handValue(card: CardInstance, state: GameState, viewer: Int): Double {
        if (noCards || CpuStandIns.isStandIn(card)) return 0.0
        val v = cards[card.card.id] ?: return 0.0
        return if (CpuSight.knows(state, card, viewer)) v.hand else 0.0
    }

    companion object {
        /** 学んだことの無い CPU（いまの定数、カードの値なし）。 */
        val NEUTRAL = CpuTuning()
    }
}

/**
 * カードの中身の指紋。学んだ値は「カードの id ＋ 指紋」で覚え、カードを直したら（指紋が変わったら）その値は使わない。
 * 見た目だけのもの（絵・フレーバー・説明文の書き換え）は指紋に入れない：直しても学んだ値は残る。
 */
object CpuCardPrint {
    private val json = kotlinx.serialization.json.Json { encodeDefaults = true }

    fun of(card: CardDef): String {
        val text = json.encodeToString(CardDef.serializer(), card.copy(imagePath = null, flavor = "", textOverride = null))
        var h = -0x340d631b7bdddcdbL
        for (ch in text) h = (h xor ch.code.toLong()) * 0x100000001b3L
        return java.lang.Long.toHexString(h)
    }
}
