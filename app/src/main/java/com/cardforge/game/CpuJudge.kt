package com.cardforge.game

import com.cardforge.model.CardKind
import com.cardforge.model.PermissionKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import com.cardforge.model.RestrictionKind
import kotlin.math.max
import kotlin.math.min

// ===========================================================================
// CPU の盤面の点数（レビュー b6 の CPU-3〜CPU-7、CPU-9）
//
// 「もしも」の盤面（CpuSandbox.kt）で1手を試したあと、この点数を打つ前と比べ、上がる手だけを打つ。点数はライフ1ポイントを1と
// した「CPU にとっての良さ」。読むのは写しの盤面なので、相手の見えないカードは中身の無い代わりのカード（CpuStandIns）になって
// いる：点数は CPU の席が知ってよいことだけで決まる。
//
//   相手のライフ        −1 / ポイント
//   自分のライフ        +1 / ポイント（4000 を超えた分は +0.5、初めのライフの2倍を超えた分は 0）
//   場のモンスター      ±(300 + 攻撃力と守備力×0.8 の大きいほう × 0.5)。見えない裏側は 1500/1500 とみなす
//   手札               ±350 / 枚。ただし自分のターンは、エンドフェイズに捨てることになる分（[handValue]）は 0
//   魔法・罠ゾーン      ±350 / 枚（伏せたカード・残る魔法も、手札と同じ1枚）
//   デッキから来たカード ±40 / 枚：試した手で、デッキから手札・場に来たカード（サーチ・ドロー・デッキからの特殊召喚）。
//                      自分の分は +40（エンドフェイズに捨てることになる分は 0）、相手の分は −40
//   受けそうな損        次の相手のターンに受けそうな損 × 0.5（[incoming]）。相手の表のモンスター（守備表示でも、次のターンに
//                      攻撃表示にできるもの）、裏側のモンスター（攻撃力 1500 とみなす）、相手が次のターンに出しそうな
//                      モンスター1体（攻撃力 1500 とみなす）から。このターンに相手のライフを0にできる盤面なら × 0.1
//   このターンの打点     自分のターンでバトルの前なら、このターンにまだ与えられそうなダメージ × 0.8（[turnDamage]）。
//                      場のモンスターの分は全部、手札から通常召喚できるモンスターの分は半分。場のモンスターだけで相手の
//                      ライフに届くなら +4000（手札のモンスターを足して届くなら +2000）と、届いて余る分 × 0.3
//   デッキ切れ          自分のデッキが3枚より少なければ −800 / 足りない枚数
//   決着               勝ち +1,000,000、負け −1,000,000
//
// 「このターンの打点」があるので、メインフェイズ1にターンを終える・フェイズを飛ばす効果は、召喚や攻撃で勝てる盤面では
// 点数を下げる（メインフェイズ2に回る）。
//
// 手札のモンスターの打点を半分にしか数えないのは（レビュー b7 の A）、まだ出していないモンスターの分まで「何もしない」
// 盤面に数えると、出す手そのものの得が見えなくなるため。全部を数えていたころは、「何もしない」盤面がもう相手のライフに
// 届いていて、小さなモンスターを出す手は点数が下がり（出したモンスターが次のターンに倒されそうな分）、数えた打点を
// 与えないままターンを終えていた。届いて余る分にも値を付けるのは、相手のライフを回復させる手（「お互いのライフを回復」）を、
// 届くうちは得に見せないため。
//
// デッキに残っている枚数そのものには値を付けない（レビュー b6 の R2-1）。値を付けるのは、試した手で自分のデッキから手札・場へ
// 来たカード（[CpuSandbox.flow]）だけ：1枚使って1枚持ってくるサーチも、少しは得になる。デッキから墓地・除外へ送る
// だけの効果（自分のデッキを削る）に点を付けると、何度でも打ってデッキを削り切ってしまう。
// ===========================================================================

/**
 * 点数（[CpuJudge.score]）がエンジンに尋ねた手間（レビュー b7 の RF-1）。[reads] は尋ねた回数、[units] は1回ごとに盤面の
 * 重さ（[CpuJudge.boardWeight]）の2乗を足したもの。メインフェイズの判断が、試すのをやめる目安にする
 * （[SCORE_WORK_PER_DECISION]。時間ではなく数なので、同じ盤面なら同じ手）。
 *
 * 2乗にするのは、計った時間に合わせたため：生成カードの 240 局（判断 6,500 回）で、問い合わせ1回の時間は重さとともに
 * 2乗ほどで増えた（効果を与える永続効果が盤面のカードごとに範囲を読み直すので、与えるカード × カードの数 × カードの数）。
 * 重さ 300 の盤面では1回 1 ms ほど、重さ 20 なら 1 回 0.05 ms 以下。
 */
internal class CpuReadMeter {
    var reads = 0L
        private set
    var units = 0L
        private set

    fun count(weight: Int) {
        reads++
        units += weight.toLong() * weight
    }
}

internal object CpuJudge {
    const val WIN = 1_000_000.0
    const val LETHAL_BONUS = 4000.0
    const val HAND_CARD = CpuEffectSense.HAND_CARD
    const val ZONE_CARD = CpuEffectSense.HAND_CARD

    /** 試した手で、自分のデッキから手札・場に来たカード1枚の値（[CpuSandbox.flow]）。 */
    const val DECK_CARD = 40.0

    /** エンドフェイズの手札の上限（GameEngine の runEndPhase：6枚を超えた分は捨てる）。 */
    const val HAND_LIMIT = 6

    /** 次の相手のターンに受けそうな損（[incoming]）の重み。相手が攻めないこともあり、自分が先に倒すこともある。 */
    const val INCOMING_WEIGHT = 0.5

    /**
     * このターンに相手のライフを0にできそうな盤面で、その攻撃が通る見込み（このターンの打点の重み 0.8 と同じ）。
     * 通れば相手の次のターンは来ないので、そのときの [incoming] は、通らなかったときの分（1 − これ）だけ数える。
     */
    const val LETHAL_CHANCE = 0.8

    /** 手札のモンスター（まだ通常召喚していない）の打点を、場のモンスターの打点に比べてどれだけ数えるか（レビュー b7 の A）。 */
    const val HAND_STRIKE_WEIGHT = 0.5

    /** このターンの打点が相手のライフを超えて余る分（相手が守りの手を持っていても届く幅）の重み（レビュー b7 の A）。 */
    const val LETHAL_MARGIN_WEIGHT = 0.3

    /** これより多い自分のライフには値を付けない（初めのライフの2倍。レビュー b7 の H：回復を何度でも繰り返していた）。 */
    const val LIFE_CEILING = 2 * com.cardforge.model.DeckRules.STARTING_LIFE

    /** ライフの値。少ないほど1ポイントが重い（4000 を超えた分は半分、[LIFE_CEILING] を超えた分は 0）。 */
    fun lifeValue(life: Int): Double {
        val l = life.coerceAtLeast(0).toDouble()
        return min(l, 4000.0) + 0.5 * (min(l, LIFE_CEILING.toDouble()) - 4000.0).coerceAtLeast(0.0)
    }

    /**
     * CPU（[me]）から見た、[engine]（写しのエンジン）の盤面の点数。[flow] は、試した手でデッキから手札・場に来たカードの
     * 枚数（[CpuSandbox.flow]。何もしない盤面を読むときは空）。[idle] のモンスターは、このターンの打点に数えない
     * （攻撃表示にしても、得になる攻撃が無いと分かったモンスター。[AiController] が渡す）。
     */
    fun score(
        engine: GameEngine,
        me: Int,
        flow: CpuSandbox.DeckFlow = CpuSandbox.DeckFlow.NONE,
        idle: Set<CardInstance> = emptySet(),
        meter: CpuReadMeter? = null,
        /** 重みと学んだカードの値（a1）。既定はいまの定数そのまま。 */
        tuning: CpuTuning = CpuTuning.NEUTRAL,
        /** デッキの残りの差（[deckRace]）を数える盤面か。1つの判断の、判断の前の盤面で決めたもの（[RaceGate]）。 */
        race: RaceGate? = null
    ): Double {
        val state = engine.state
        // 知ってよいことの段階（a2）が K1 以上なら、見込みの値をこの盤面の数え上げに替える。K0 なら tuning そのもの。
        @Suppress("NAME_SHADOWING") val tuning = CpuSight.onBoard(tuning, state, me)
        if (state.finished) {
            return when (state.winnerIndex) {
                me -> WIN
                null -> -WIN / 2
                else -> -WIN
            }
        }
        val my = state.players[me]
        val opp = state.players[1 - me]
        val weight = meter?.let { boardWeight(state) } ?: 0
        val now = Reads(engine, meter, weight, tuning, me)
        // 重み（a1）は掛け算・置き換えで入れる。既定の重みは定数と同じ値（1.0 を掛けても数値は変わらない）なので、
        // 学んだことが無ければ点数はいままでと1ビットも違わない。
        val w = tuning.weights
        var s = 0.0
        s -= w.oppLife * opp.life
        s += w.ownLife * lifeValue(my.life)
        for (m in my.monsters) s += w.monster * now.worth(m)
        for (m in opp.monsters) s -= w.monster * now.worth(m)
        s += handValue(engine, me, w.handCard) - w.handCard * opp.hand.size
        s += w.zoneCard * (my.spellsAndTraps.size - opp.spellsAndTraps.size)
        // 学んだカードの値（a1）：自分の手札（知っているカード）と、魔法・罠ゾーンの知ってよいカード。場のモンスターの分は
        // [Reads.worth] に入っている。学んだ値が無ければ足さない（足す 0 も無い）。
        if (!tuning.noCards) {
            for (c in my.hand) s += tuning.handValue(c, state, me)
            for (c in my.spellsAndTraps) s += tuning.fieldValue(c, state, me)
            for (c in opp.spellsAndTraps) s -= tuning.fieldValue(c, state, me)
        }
        // デッキから来たカード（レビュー b7 の G）：自分の分は、エンドフェイズに捨てることになる分を除く。相手の分は損。
        val discarded = (my.hand.size - keepable(engine, me)).coerceAtLeast(0)
        s += w.deckCard * (flow.toMyField + (flow.toMyHand - discarded).coerceAtLeast(0))
        s -= w.deckCard * flow.toOpponent
        // 残りが少なければデッキ切れの損。
        if (my.deck.size < 3) s -= w.lowDeck * (3 - my.deck.size)
        val strikes = turnDamage(engine, me, now, idle)
        val life = opp.life
        val lethal = strikes.ready >= life
        if (lethal) {
            s += w.turnDamage * life + w.lethalBonus + w.lethalMargin * min(strikes.ready - life, life)
        } else {
            val reach = strikes.ready + w.handStrike * (strikes.withHand - strikes.ready)
            s += w.turnDamage * min(reach, life.toDouble())
            if (strikes.withHand >= life) s += w.handStrike * w.lethalBonus
        }
        // 次の相手のターンの見積もりは最後に（盤面を相手のターンに見立てて読み、読み終えたら戻す）。
        val hurt = incoming(engine, me, meter, weight, tuning)
        s -= w.incoming * (if (lethal) 1.0 - LETHAL_CHANCE else 1.0) * hurt
        // デッキの残りの差（t1 の T1。スイッチが入っているときだけ。数を比べるだけで、エンジンには尋ねない）。数えるのは、どちらの
        // 打点も無い、固まった盤面だけ：判断の前の盤面で1度だけ決め、同じ判断の候補の手は全部それを使う（[RaceGate]）。
        val raceWeight = tuning.focus.deckRace
        if (raceWeight > 0.0) {
            val locked = race?.locked ?: (strikes.withHand <= 0 && hurt <= 0.0).also { race?.locked = it }
            if (locked) s += deckRace(state, me, raceWeight)
        }
        return s
    }

    /**
     * 1つの判断で、デッキの残りの差（[deckRace]）を数えるか。判断の前の盤面の点数が1度だけ決め（[locked]：このターンに自分の
     * 打点が無く、次の相手のターンに受けそうな損も無い）、同じ判断の候補の手の点数（深い読みなら、読みの終わりの点数も）は全部
     * それを使う。候補ごとに決め直していたころは、盤面を開く手・閉じる手（表示形式の変更・召喚・攻撃）でこの項が現れたり消えたり
     * して、デッキを動かさない手の点数が最大 1,300 ほど動いた：負けている側が壁を攻撃表示にし、勝っている側が攻撃しなかった
     * （p2 の2つの独立の確かめ）。
     * メインフェイズ2の判断では、このターンの打点はもう無いので、受けそうな損だけで決まる。
     */
    class RaceGate(var locked: Boolean? = null)

    /** デッキの残りの差の項（[deckRace]）を数える、少ないほうのデッキの枚数の上限（これ以上なら 0）。 */
    const val RACE_HORIZON = 10

    /** [deckRace] の差を数える上限（枚）。 */
    const val RACE_CAP = 3.0

    /**
     * デッキの残りの差の項（t1 の T1）：どちらが先にデッキ切れで負けるか。読むのはデッキの枚数とターンの番だけ（どちらの席も
     * 知ってよい）。自分のターン（引いたあと）なら次に引くのは相手なので、相手の残りが自分の残り以下なら相手が先に尽きる。
     * 相手のターンなら次に引くのは自分。差 lead（1 以上なら自分が先に尽きない）から 0.5 を引いて ±[RACE_CAP] 枚に切り、少ない
     * ほうのデッキが [RACE_HORIZON] 枚より少ないときだけ、近さ（0〜1）と重さ [weight]（差1枚の値）を掛ける。
     *
     * 数えるのは、固まった盤面の判断だけ（[RaceGate]）。攻撃で決まりそうな盤面で数えると、1枚を1枚に替えるサーチ・ドローを断って
     * 弱くなった（p2：20 枚のデッキで −1.3 点）。1つの判断の中では、デッキを動かさない手どうしの比べ方を変えない。変わるのは、
     * 自分・相手のデッキの枚数を動かす手（ドロー・サーチ・デッキからの特殊召喚・デッキを削る・デッキに戻す）の値だけ。
     *
     * 自分のデッキが3枚より少ないときの損（[CpuWeights.lowDeck]）は、この項とは別に、いつも引く（いまの CPU のまま）。固まった
     * 盤面で負けているときは2つが重なるが、向きは同じ。強さは、2つを一緒に入れたまま測った（p2）。
     */
    fun deckRace(state: GameState, me: Int, weight: Double): Double {
        val mine = state.players[me].deck.size
        val theirs = state.players[1 - me].deck.size
        val near = min(mine, theirs)
        if (near >= RACE_HORIZON) return 0.0
        val lead = mine - theirs + (if (state.turnPlayerIndex == me) 1 else 0)
        val closeness = (RACE_HORIZON - near).toDouble() / RACE_HORIZON
        val edge = (lead - 0.5).coerceIn(-RACE_CAP, RACE_CAP)
        return weight * closeness * edge
    }

    /**
     * 自分の手札の値（レビュー b6 の R2-1）。自分のターンなら、エンドフェイズに手札に残せる枚数（[keepable]）を超えた分は、
     * 捨てることになるので値を付けない。上限を超えてまで引く・サーチする手（ライフを払って引く、など）を打たない。
     * 相手のターンには、自分の手札は捨てないので全部を数える。
     */
    fun handValue(engine: GameEngine, me: Int, handCard: Double = HAND_CARD): Double =
        handCard * min(engine.state.players[me].hand.size, keepable(engine, me))

    /**
     * 自分のターンのエンドフェイズに手札に残せる枚数：上限 [HAND_LIMIT] 枚と、このターンに手札から出ていけそうな枚数
     * （ターンの終わりに伏せる魔法・罠と、まだできる通常召喚）。相手のターン・決着のあとは上限なし。
     */
    fun keepable(engine: GameEngine, me: Int): Int {
        val state = engine.state
        val my = state.players[me]
        if (state.finished || state.turnPlayerIndex != me) return Int.MAX_VALUE
        val sets = min(my.hand.count { CpuHandRules.setsAtTurnEnd(it) }, my.freeSpellTrapZones().size)
        val summons = min(
            (my.normalSummonLimit - my.normalSummonsUsed).coerceAtLeast(0),
            my.hand.count { it.card.kind == CardKind.MONSTER && it.card.tributesRequired <= my.monsters.size }
        )
        return HAND_LIMIT + sets + summons
    }

    /** 場のモンスターの値。見えない裏側（代わりのカード）は決まった値。 */
    fun worth(engine: GameEngine, m: CardInstance, tuning: CpuTuning = CpuTuning.NEUTRAL, viewer: Int = -1): Double =
        Reads(engine, tuning = tuning, viewer = viewer).worth(m)

    /**
     * 盤面の永続効果の重さ（レビュー b7 の RF-1）：エンジンへの問い合わせ1回（攻撃力・「〜できない」など）の手間の見積もり。
     * エンジンは問い合わせのたびに、働いている永続効果を全部集め直し（GameEngine activeContinuous）、効果を与える永続効果が
     * あれば、カードごとに与えられた効果を探す（grantsFor）。そこで、永続の効果を持つカードの数と、効果を与えるカードの数 ×
     * 盤面のカードの数で数える。時間ではなく盤面だけで決まるので、同じ盤面なら同じ値になる。
     */
    fun boardWeight(state: GameState): Int {
        var sources = 0
        var grants = 0
        var cards = 0
        for (player in state.players) {
            fun scan(list: List<CardInstance?>, fieldZone: Boolean) {
                for (inst in list) {
                    if (inst == null) continue
                    cards++
                    if (fieldZone && inst.faceDown) continue
                    val effect = inst.card.effect ?: continue
                    val continuous = effect.clauses.filter { it.mode.isContinuous }
                    if (continuous.isEmpty()) continue
                    sources++
                    if (continuous.any { c -> c.actions.any { it is com.cardforge.model.GrantEffectAction } }) grants++
                }
            }
            scan(player.monsterZones, true)
            scan(player.spellTrapZones, true)
            scan(player.graveyard, false)
            scan(player.hand, false)
            scan(player.banished, false)
        }
        return 1 + sources * SOURCE_WEIGHT + grants * cards * GRANT_WEIGHT
    }

    /** [boardWeight] の、永続の効果を持つカード1枚の重さ。 */
    const val SOURCE_WEIGHT = 1

    /** [boardWeight] の、効果を与えるカード1枚 × 盤面のカード1枚の重さ。 */
    const val GRANT_WEIGHT = 1

    /**
     * 1つの見方（いまのターン、または次の相手のターン：[asNextTurn]）で読んだ、エンジンの答えの覚え。点数を1回打つ中で、
     * 同じモンスターの攻撃力・守備力・攻撃の決まりを何度も問い合わせない（問い合わせのたびにエンジンは永続効果を読み直す。
     * 効果を与える永続効果が多い盤面では、1回の問い合わせが数 ms になる。レビュー b6 の R2-6）。
     */
    private class Reads(
        val engine: GameEngine,
        private val meter: CpuReadMeter? = null,
        private val weight: Int = 0,
        /** 学んだカードの値（a1）と、それを読む席。値は [viewer] が知ってよいカードにだけ付く。 */
        val tuning: CpuTuning = CpuTuning.NEUTRAL,
        private val viewer: Int = -1
    ) {
        private val atk = java.util.IdentityHashMap<CardInstance, Int>()
        private val def = java.util.IdentityHashMap<CardInstance, Int>()
        private val rules = java.util.IdentityHashMap<CardInstance, Striker>()

        /** エンジンへの問い合わせ1回（[meter] が数える）。 */
        fun <T> ask(block: GameEngine.() -> T): T {
            meter?.count(weight)
            return engine.block()
        }

        fun atk(m: CardInstance): Int = atk.getOrPut(m) { ask { atkOf(m) } }
        fun def(m: CardInstance): Int = def.getOrPut(m) { ask { defOf(m) } }
        fun worth(m: CardInstance): Double =
            if (CpuStandIns.isStandIn(m)) (tuning.guess?.let { CpuEffectSense.monsterWorth(it.atk, it.def) } ?: CpuEffectSense.GUESSED_MONSTER)
                .let { w -> tuning.unseen?.let { w + it.monsterValue } ?: w }
            else if (tuning.noCards || viewer < 0) CpuEffectSense.monsterWorth(atk(m), def(m))
            else CpuEffectSense.monsterWorth(atk(m), def(m)) + tuning.fieldValue(m, engine.state, viewer)

        /**
         * [owner] のモンスター [m] を、打点 [atk] の攻め手として読む（直接攻撃・戦闘ダメージの決まり）。戦闘ダメージは、
         * 攻める側の「戦闘ダメージを与えられない」と、守る側の「戦闘ダメージを受けない」の両方を見る（エンジンの戦闘と同じ。
         * レビュー b7 の B：守る側を見ず、ダメージの入らない攻撃のために守備表示のモンスターを攻撃表示にしていた）。
         */
        fun striker(owner: PlayerState, m: CardInstance, atk: Int): Striker {
            val r = rules.getOrPut(m) {
                val mayDirect = ask { allowed(owner, RestrictionKind.DIRECT_ATTACK, m) }
                val defender = engine.state.players[1 - owner.index]
                Striker(
                    0,
                    alwaysDirect = mayDirect && ask { permitted(owner, PermissionKind.DIRECT_ATTACK, m) },
                    mayDirect = mayDirect,
                    deals = ask { allowed(owner, RestrictionKind.DEAL_BATTLE_DAMAGE, m) } &&
                        ask { allowed(defender, RestrictionKind.TAKE_BATTLE_DAMAGE, m) }
                )
            }
            return Striker(atk, r.alwaysDirect, r.mayDirect, r.deals)
        }
    }

    /**
     * 次の相手のターンに受けそうな損：倒される自分のモンスターの値と、受ける戦闘ダメージ（ライフの値で。ライフが尽きるなら
     * [LETHAL_BONUS] も）。相手の攻め手は強いものから順に、倒せる自分のモンスターのうち損の大きいものを攻撃し、自分の場が
     * 空なら直接攻撃するとみなす。倒せる相手がいなければ攻撃しない（壁で止まる）。
     *
     * 攻め手は、相手の場のモンスターと、相手が次のターンに出しそうなモンスター1体（攻撃力 [CpuStandIns.GUESSED_STAT]。
     * 相手に手札か引くカードがあり、モンスターゾーンが空いているとき。レビュー b6 の R2-3：見えている攻め手だけを見ると、
     * 相手の場が空のとき攻撃力 0 の壁を攻撃表示で出しても損に見えない）。相手の場のモンスターは、表側攻撃表示のものに加えて、
     * 次のターンに攻撃表示にできるもの（レビュー b7 の C）：表側守備表示のモンスターはその攻撃力で、裏側のモンスター
     * （中身は見えない）は攻撃力 [CpuStandIns.GUESSED_STAT] で数える（表示形式を変えられない決まりが掛かっていれば数えない）。
     *
     * 決まり（レビュー b6 の R2-4）は次の相手のターンのもので読む（[asNextTurn]）：攻撃できない（制限・攻撃の封じ）攻め手は
     * 数えない。直接攻撃できない攻め手は自分の場が空でも直接攻撃しない。戦闘ダメージを与えられない（自分が受けない）攻め手は、
     * モンスターは倒すがダメージは与えない。相手にモンスターがいても直接攻撃できる攻め手は、直接攻撃する。
     */
    fun incoming(
        engine: GameEngine,
        me: Int,
        meter: CpuReadMeter? = null,
        weight: Int = 0,
        tuning: CpuTuning = CpuTuning.NEUTRAL
    ): Double = asNextTurn(engine, me) {
        val next = Reads(engine, meter, weight, tuning, me)
        val state = engine.state
        val opp = state.players[1 - me]
        val my = state.players[me]
        val attackers = ArrayList<Striker>()
        for (m in opp.monsters) {
            val attackPosition = !m.faceDown && m.position == Position.ATTACK
            if (!attackPosition && !next.ask { allowed(opp, RestrictionKind.CHANGE_POSITION, m) }) continue
            if (!next.ask { allowed(opp, RestrictionKind.ATTACK, m) } || next.ask { isAttackLocked(m) }) continue
            val atk = if (CpuSight.blindFaceDown(state, m, me) || CpuStandIns.isStandIn(m)) tuning.guess?.atk ?: CpuStandIns.GUESSED_STAT else next.atk(m)
            attackers += next.striker(opp, m, atk)
        }
        guessedAttacker(next, opp, my)?.let { attackers += it }
        if (attackers.isEmpty()) return@asNextTurn 0.0
        val guards = my.monsters.map { m ->
            Guard(!m.faceDown && m.position == Position.ATTACK, next.atk(m), next.def(m), next.worth(m))
        }.toMutableList()
        var damage = 0
        var lost = 0.0
        for (a in attackers.sortedByDescending { it.atk }) {
            if (a.alwaysDirect || guards.isEmpty()) {
                if (a.mayDirect && a.deals) damage += a.atk
                continue
            }
            val target = guards
                .filter { g -> if (g.attackPosition) a.atk > g.atk else a.atk > g.def }
                .maxByOrNull { g -> g.worth + if (g.attackPosition && a.deals) a.atk - g.atk else 0 } ?: continue
            guards.remove(target)
            lost += target.worth
            if (target.attackPosition && a.deals) damage += a.atk - target.atk
        }
        val life = my.life
        val hurt = if (damage >= life) LETHAL_BONUS + lifeValue(life) else lifeValue(life) - lifeValue(life - damage)
        lost + hurt
    }

    /**
     * 相手が次のターンに出しそうな攻め手（攻撃力 [CpuStandIns.GUESSED_STAT]）。中身は分からないので、どのカードにも
     * 掛かる決まり（「相手は召喚できない」「相手モンスターは攻撃できない」など）だけを、中身の無い代わりのモンスターで読む。
     * 相手に手札も引くカードも無い、またはモンスターゾーンが空いていなければ null。
     */
    private fun guessedAttacker(reads: Reads, opp: PlayerState, my: PlayerState): Striker? {
        if (opp.hand.isEmpty() && opp.deck.isEmpty()) return null
        if (opp.freeMonsterZones().isEmpty()) return null
        val guess = CardInstance("cpu-guessed-attacker", CpuStandIns.faceDownMonster).also { it.ownerIndex = opp.index }
        fun allowed(who: PlayerState, kind: RestrictionKind): Boolean =
            runCatching { reads.ask { allowed(who, kind, guess) } }.getOrDefault(true)
        if (!allowed(opp, RestrictionKind.NORMAL_SUMMON) || !allowed(opp, RestrictionKind.ATTACK)) return null
        return Striker(
            reads.tuning.guess?.attacker ?: CpuStandIns.GUESSED_STAT, alwaysDirect = false,
            mayDirect = allowed(opp, RestrictionKind.DIRECT_ATTACK),
            deals = allowed(opp, RestrictionKind.DEAL_BATTLE_DAMAGE) && allowed(my, RestrictionKind.TAKE_BATTLE_DAMAGE)
        )
    }

    /**
     * 写しの盤面を、次の相手のターンのバトルフェイズに見立てて [block] を読む。読み終えたら元に戻す（写しの盤面なので、
     * どのみち捨てるが、読む順に左右されないように）。このターンだけの制限・攻撃の封じ（[CardInstance.attackLockedThisTurn]）は
     * 次のターンには残らないので外して読み、相手のターンの間に働く永続効果は相手のターンとして読む。
     */
    private fun <R> asNextTurn(engine: GameEngine, me: Int, block: () -> R): R {
        val state = engine.state
        if (state.finished) return block()
        val turn = state.turn
        val turnPlayer = state.turnPlayerIndex
        val phase = state.phase
        val locked = state.players[1 - me].monsters.filter { it.attackLockedThisTurn }
        try {
            state.turn = turn + 1
            state.turnPlayerIndex = 1 - me
            state.phase = Phase.BATTLE
            locked.forEach { it.attackLockedThisTurn = false }
            return block()
        } finally {
            state.turn = turn
            state.turnPlayerIndex = turnPlayer
            state.phase = phase
            locked.forEach { it.attackLockedThisTurn = true }
        }
    }

    /**
     * 攻撃するモンスター1体：打点、相手にモンスターがいても直接攻撃できるか（[alwaysDirect]）、直接攻撃できるか
     * （[mayDirect]：相手の場が空のとき）、戦闘ダメージを与えられるか（[deals]）。
     */
    private class Striker(val atk: Int, val alwaysDirect: Boolean, val mayDirect: Boolean, val deals: Boolean)

    /** 守るモンスター1体。 */
    private class Guard(val attackPosition: Boolean, val atk: Int, val def: Int, val worth: Double)

    /**
     * このターンにまだ与えられそうな戦闘ダメージ（[turnDamage]）。[ready] は場のモンスターだけで、[withHand] はそれに
     * 手札から通常召喚できるモンスターを足したもの。
     */
    class Strikes(val ready: Int, val withHand: Int)

    /**
     * いまの盤面から、このターンにまだ与えられそうな戦闘ダメージ。自分のターンのドロー・メインフェイズ1なら、攻撃表示の
     * モンスター（[Strikes.ready]）と、それにまだ通常召喚できる回数だけリリースの要らない強いモンスターを足したもの
     * （[Strikes.withHand]）。バトルフェイズなら、いま攻撃できるモンスター。それ以外（メインフェイズ2・エンド・相手のターン）は 0。
     * [idle] のモンスターは数えない。
     *
     * 相手のモンスターは、強い攻め手から順に、倒せるうちでいちばん値の大きいものを倒すとみなす（攻撃表示なら差がダメージ）。
     * 相手のモンスターがいなくなれば、残りは直接攻撃。見えない裏側は守備 1500 とみなす。
     *
     * 戦闘ダメージを与えられない（相手が受けない）モンスター（レビュー b6 の R2-4、b7 の B）は、相手のモンスターは倒すが
     * ダメージには数えない。直接攻撃できないモンスターは、相手の場が空でも直接攻撃しない。
     */
    fun turnDamage(engine: GameEngine, me: Int): Strikes = turnDamage(engine, me, Reads(engine), emptySet())

    private val NO_STRIKES = Strikes(0, 0)

    private fun turnDamage(engine: GameEngine, me: Int, now: Reads, idle: Set<CardInstance>): Strikes {
        val state = engine.state
        if (state.finished || state.turnPlayerIndex != me || state.turn <= 1) return NO_STRIKES
        val beforeBattle = state.phase == Phase.DRAW || state.phase == Phase.MAIN1
        val inBattle = state.phase == Phase.BATTLE
        if (!beforeBattle && !inBattle) return NO_STRIKES
        val my = state.players[me]
        val strikers = ArrayList<Striker>()
        for (m in my.monsters) {
            if (m in idle) continue
            val ready = if (inBattle) now.ask { canAttack(m) } else {
                !m.faceDown && m.position == Position.ATTACK && !m.hasAttacked &&
                    !now.ask { isAttackLocked(m) } && now.ask { allowed(my, RestrictionKind.ATTACK, m) }
            }
            if (!ready) continue
            strikers += now.striker(my, m, now.atk(m))
        }
        // まだ通常召喚できる回数（効果で増えた分も）だけ、リリースの要らない強いモンスターを足す。
        val summonsLeft = min(my.normalSummonLimit - my.normalSummonsUsed, my.freeMonsterZones().size)
        val fromHand = if (beforeBattle && summonsLeft > 0) {
            my.hand
                .filter { it.card.kind == CardKind.MONSTER && it.card.tributesRequired == 0 && now.ask { canNormalSummon(it, my) } }
                .map { now.striker(my, it, it.card.atk) }
                // 戦闘ダメージを与えられるモンスターから出す。
                .sortedByDescending { if (it.deals) it.atk else 0 }
                .take(summonsLeft)
        } else emptyList()
        if (strikers.isEmpty() && fromHand.isEmpty()) return NO_STRIKES
        val guards = state.players[1 - me].monsters.map { m ->
            if (CpuStandIns.isStandIn(m) || CpuSight.blindFaceDown(state, m, me)) {
                now.tuning.guess?.let { Guard(false, it.atk, it.def, CpuEffectSense.monsterWorth(it.atk, it.def)) }
                    ?: Guard(false, CpuStandIns.GUESSED_STAT, CpuStandIns.GUESSED_STAT, CpuEffectSense.GUESSED_MONSTER)
            } else {
                Guard(m.position == Position.ATTACK, now.atk(m), now.def(m), now.worth(m))
            }
        }
        val ready = battleDamage(strikers, guards)
        return Strikes(ready, if (fromHand.isEmpty()) ready else max(ready, battleDamage(strikers + fromHand, guards)))
    }

    /** 攻め手 [strikers] が守り手 [guards] を相手に与えそうな戦闘ダメージ（[turnDamage] の決まり）。 */
    private fun battleDamage(strikers: List<Striker>, guards: List<Guard>): Int {
        if (strikers.isEmpty()) return 0
        val left = guards.toMutableList()
        var damage = 0
        for (s in strikers.sortedByDescending { it.atk }) {
            if (s.alwaysDirect || left.isEmpty()) {
                if (s.mayDirect && s.deals) damage += s.atk
                continue
            }
            val target = left
                .filter { g -> if (g.attackPosition) s.atk > g.atk else s.atk > g.def }
                .maxByOrNull { it.worth } ?: continue
            left.remove(target)
            if (target.attackPosition && s.deals) damage += s.atk - target.atk
        }
        return damage
    }
}
