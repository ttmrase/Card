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
 *
 * データクラスにしてあるのは、写し（[copy]）がいつも全部の値を写すため。調整値どうしを == で比べる使い方はしていない
 * （[NEUTRAL] かどうかも、テストは同じ物か（assertSame）で見る）。
 */
data class CpuTuning(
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
    /** 読みの深さ（d1：ターンの残りと相手の次のターンまで読む）。既定 [CpuDepth.OFF] は、いまの1手先読みの CPU そのもの。 */
    val depth: CpuDepth = CpuDepth.OFF,
    /**
     * CPU が知ってよいことの段階（a2。[CpuKnowledge]）。既定は K0（いまのまま）。K1〜K3 は実験のためのもので、対戦ごと・席ごとに
     * 作って渡す（[CpuKnowledge.forDuel]）。画面からは選べない。
     */
    val knowledge: CpuKnowledge = CpuKnowledge.STRICT,
    /** K1 以上で、点数を打つ盤面の数え上げ（[CpuSight.onBoard] が入れる）。ふだんは null。 */
    val unseen: CpuUnseen? = null,
    /**
     * 対戦の中の覚え（CpuMoveMemory.kt：この対戦で試しても点数の上がらなかった手を、また試さない）。既定の null では使わない
     * （いまの CPU そのもの）。覚えは CPU（1つの対戦・1つの席）ごとに持つので、ここにあるのは決まりだけ。
     */
    val memory: CpuMemoryRule? = null,
    /**
     * このターンに勝てるかの確かめ（CpuLethal.kt：通常召喚と表示の変更のあと、攻撃だけで勝てるかを数え切る）。既定の null では
     * 使わない（いまの CPU そのもの）。
     */
    val lethal: CpuLethalRule? = null,
    /**
     * 時間を延ばさない強さのスイッチ（t1。[CpuFocus]：デッキの残りの差・ターンの山場だけ深く読む）。既定は切ってある（いまの CPU
     * そのもの）。製品の組み立て（[CpuProduct.compose]）と実験が入れるもので、画面から直に選ぶものではない。
     */
    val focus: CpuFocus = CpuFocus.OFF
) {
    /** カードの値が1つも無い（点数にカードごとの上乗せをしない）。 */
    val noCards: Boolean = cards.isEmpty()

    // 下の写しは、どれも copy（データクラスが作る：替えない値は全部そのまま写る）で作る。値を1つずつ並べて写すと、あとで
    // 足した値（読みの深さ・知ってよいことの段階など）を写し忘れても気づけない（2系統を1つにしたときの見直し）。

    /**
     * 同じ重み・カードの値・知ってよいことの段階で、深く読まない CPU（深い読みの中で、残りの手を打つ CPU。[lookAhead] は
     * [CpuDepth.policySims]）。
     */
    fun shallow(): CpuTuning = copy(lookAhead = depth.policySims, depth = CpuDepth.OFF)

    /** [knowledge] だけを替えたもの（a2）。 */
    fun withKnowledge(k: CpuKnowledge): CpuTuning = copy(knowledge = k)

    /** 盤面の数え上げ [u] を入れたもの（a2。見込みの値 [guess] も、数え上げのものに替える）。 */
    internal fun seeing(u: CpuUnseen): CpuTuning = copy(guess = u.guess, unseen = u)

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
 * 読みの深さ（d1）。いまの CPU は1手ごとに「もしも」で1手だけ試して点数を比べる。深く読む CPU は、そのうち点数の高い
 * [width] 手と「この段階はここでやめる」を、それぞれ「もしも」の盤面で打ってから、ターンの残りをいまの CPU のやり方で最後まで
 * 打ち（[plies] が 2 なら、続けて相手の次のターンを、相手の見えているカードだけで、いまの CPU のやり方で打ち）、その先の
 * 盤面の点数で比べる。メインフェイズの1手と、バトルフェイズの攻撃1回に使う。
 *
 * 公平さ：読むのは「もしも」の盤面（相手の見えないカードは中身の無い代わりのカード）だけ。相手の手は、相手の見えている
 * カードと、どのカードにも当てはまる決まった見込み（次のターンに出しそうな攻撃力 1500 のモンスター1体）でしか打たない。
 * 見えるかどうかは、CPU のほかのところと同じ [CpuSight.knows] で尋ねる（既定の K0 では mayKnow そのもの：上のとおり）。
 * 知ってよいことの段階 K1〜K3（a2。実験だけのもので、画面からは選べない）では、写しの盤面でも、その段階が知ってよい相手の
 * カードは本物のまま残る：K1 は見せられて覚えているカード、K2 はそれに場の裏側のモンスターと伏せたカード、K3 は手札も。
 * 読みの中の相手の答え手は相手の席の段階で尋ねる（人の席は、いつも K0）。出しそうなモンスターの見込みは、相手の手札の代わりの
 * カードから作るので、K3（手札がみな本物）では作らない。読みの終わりの点数は、K1 以上ならその写しの盤面の数え上げで打つ
 * （CpuJudge.score）。写しの盤面の中では、どの席の段階も覚えも変えない（CpuKnowledge.kt の [CpuSight.observe]）。
 *
 * 重さ：1つの判断で深い読みに使う「もしも」の数は [decisionSims]、1ターンでは [turnSims] まで。読みの手間（読みの中で盤面の
 * 状態を読んだ回数）は、1つの判断で [decisionWork]、1ターンで [turnWork] まで。どれも時間ではなく数（同じ盤面なら同じ値）。
 * 読みの途中で上限に届いた・エンジンが例外を出した・答え手が待った読みは使わず、その判断はいまの CPU の手にする。手間の上限に
 * 届いた読みは、その場で打つのをやめる（読み1本も、上限をエンジンの1つの処理の分しか超えない）。
 *
 * [plies] が 0（既定）なら、深く読まない：いまの CPU とまったく同じに打つ（同じ種なら同じ対戦）。
 */
data class CpuDepth(
    /** 0：深く読まない。1：自分のターンの終わりまで。2：相手の次のターンの終わり（自分の次のドロー）まで。 */
    val plies: Int = 0,
    /** 1つの判断で深く読む手の数（1手先読みの点数の高いものから。「やめる」は別に読む）。 */
    val width: Int = 3,
    /** 1つの判断で、深い読み（その中の CPU の「もしも」も含む）に使ってよい「もしも」の数。 */
    val decisionSims: Int = 240,
    /** 1ターンで、深い読みに使ってよい「もしも」の数。使い切ったら、そのターンの残りはいまの CPU の打ち方。 */
    val turnSims: Int = 1500,
    /**
     * 1つの判断・1ターンで、深い読みに使ってよい手間：読みの中で盤面の状態（Compose の状態）を読んだ回数（読みの中の「もしも」の
     * 中の読みも入る。[DeepBudget]）。効果の多い盤面では読み1本が重くなるので、数だけでなく手間でも止める（レビュー d1 の D1-R2）。
     * 既定は上限なし（決めた設定 [LIGHT]・[BATTLE]・[STRONG] は上限を持つ）。
     */
    val decisionWork: Long = Long.MAX_VALUE,
    val turnWork: Long = Long.MAX_VALUE,
    /** 深い読みの点数が、いまの CPU の選ぶ手の点数をこれだけ上回らなければ、手を替えない（ライフのポイントと同じ単位）。 */
    val margin: Double = 50.0,
    /** 深い読みの中で、残りの手を打つ CPU が1つの判断で試す手の数（いまの CPU は [MAX_SIMS_PER_DECISION]）。 */
    val policySims: Int = MAX_SIMS_PER_DECISION,
    /** バトルフェイズの攻撃も深く読むか。 */
    val battle: Boolean = true,
    /** メインフェイズの手も深く読むか（false なら、深く読むのは攻撃だけ）。 */
    val main: Boolean = true,
    /**
     * [plies] が 2 のとき、相手の次のターンを打つ CPU が1つの判断で試す手の数。0 なら相手はメインフェイズの手を試さず、
     * 出しそうなモンスター（[CpuStandIns.guessedMonster]）を出して、攻撃できるもので攻撃する。
     */
    val replySims: Int = 0
) {
    companion object {
        /** 深く読まない（いまの CPU）。 */
        val OFF = CpuDepth()

        /**
         * 決めた設定の、1つの判断・1ターンの深い読みの手間の上限（状態を読んだ回数。[decisionWork]・[turnWork]）。
         * d1 の調べ（開発の種、ライブラリ6つ × 32 局）で、攻撃だけの読み（[BATTLE]）の1つの判断の 99 % 点は 36 万〜480 万回、
         * 1ターンは 50 万〜480 万回。この机の上（負荷 4〜8、JIT が温まったあと）で、読み1回は 0.02〜0.1 µs ほどなので、上限の
         * 判断は 0.04〜0.2 秒、ターンは 0.1〜0.6 秒ほど（レビュー d1 の D1-R2：上限が無く、重い盤面で1ターン 7〜25 秒になっていた）。
         */
        const val PRESET_DECISION_WORK = 2_000_000L
        const val PRESET_TURN_WORK = 6_000_000L

        /**
         * 軽い読み：自分のターンの終わりまで。最初の手のあとは、メインフェイズの手を試さず、攻撃と伏せだけを打って読む
         * （「もしも」の中の「もしも」が無いので軽い）。読みは1つの判断で多くて5本（[width] 手と、1手先読みの手と、「やめる」）
         * なので「もしも」は1つの判断で 8、1ターンで 80 まで（どちらも、ふつうは届かない）。手間は [PRESET_DECISION_WORK]・
         * [PRESET_TURN_WORK] まで。
         */
        val LIGHT = CpuDepth(plies = 1, policySims = 0, decisionSims = 8, turnSims = 80,
            decisionWork = PRESET_DECISION_WORK, turnWork = PRESET_TURN_WORK)

        /**
         * 攻撃だけの軽い読み：[LIGHT] の読みを、バトルフェイズの攻撃だけに使う（メインフェイズの手はいまの CPU のまま）。
         * d1 の勧めは、深い CPU を出すならこれ（[LIGHT] と強さは変わらず、考える時間は半分ほど）で、版 1.2・1.3 の設定
         * 「攻撃を先まで読む」の中身だった。d2 からの設定の3つの段は、どれもこれを使わない（[CpuProduct.READING_FAST] など）。
         */
        val BATTLE = LIGHT.copy(main = false)

        /**
         * 重い読み：自分のターンの終わりまで、最初の手のあともいまの CPU のやり方（1つの判断で2手まで試す）で打って読む。
         * 1つの判断で「もしも」40、1ターンで 160 まで。手間は [LIGHT] と同じ上限。いつも読む深さ（[CpuTuning.depth]）としては、
         * [LIGHT] より強くなく、重かった（d1）ので、そのままでは出さない（この値の上限は柔らかいまま）。設定の「じっくり」は、
         * この深さを山場の読み（[CpuFocus.turning]）として、迷う判断だけに、固い上限で使う（d2：CpuReadingPlans.S、
         * [CpuProduct.READING_DEEP]）。
         */
        val STRONG = CpuDepth(plies = 1, policySims = 2, decisionSims = 40, turnSims = 160,
            decisionWork = PRESET_DECISION_WORK, turnWork = PRESET_TURN_WORK)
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
