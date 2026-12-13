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
//   自分のライフ        +1 / ポイント（4000 を超えた分は +0.5）
//   場のモンスター      ±(300 + 攻撃力と守備力×0.8 の大きいほう × 0.5)。見えない裏側は 1500/1500 とみなす
//   手札               ±350 / 枚。ただし自分のターンは、エンドフェイズに捨てることになる分（[handValue]）は 0
//   魔法・罠ゾーン      ±350 / 枚（伏せたカード・残る魔法も、手札と同じ1枚）
//   デッキから来たカード +40 / 枚：試した手で、自分のデッキから手札・場に来たカード（サーチ・ドロー・デッキからの特殊召喚）
//   受けそうな損        次の相手のターンに受けそうな損 × 0.5（[incoming]）。相手の見えている攻撃表示のモンスターと、
//                      相手が次のターンに出しそうなモンスター1体（攻撃力 1500 とみなす）から
//   このターンの打点     自分のターンでバトルの前なら、このターンにまだ与えられそうなダメージ × 0.8。相手のライフに届くなら +4000
//   デッキ切れ          自分のデッキが3枚より少なければ −800 / 足りない枚数
//   決着               勝ち +1,000,000、負け −1,000,000
//
// 「このターンの打点」があるので、メインフェイズ1にターンを終える・フェイズを飛ばす効果は、召喚や攻撃で勝てる盤面では
// 点数を下げる（メインフェイズ2に回る）。
//
// デッキに残っている枚数そのものには値を付けない（レビュー b6 の R2-1）。値を付けるのは、試した手で自分のデッキから手札・場へ
// 来たカード（[CpuSandbox.fromDeck]）だけ：1枚使って1枚持ってくるサーチも、少しは得になる。デッキから墓地・除外へ送る
// だけの効果（自分のデッキを削る）に点を付けると、何度でも打ってデッキを削り切ってしまう。
// ===========================================================================

internal object CpuJudge {
    const val WIN = 1_000_000.0
    const val LETHAL_BONUS = 4000.0
    const val HAND_CARD = CpuEffectSense.HAND_CARD
    const val ZONE_CARD = CpuEffectSense.HAND_CARD

    /** 試した手で、自分のデッキから手札・場に来たカード1枚の値（[CpuSandbox.fromDeck]）。 */
    const val DECK_CARD = 40.0

    /** エンドフェイズの手札の上限（GameEngine の runEndPhase：6枚を超えた分は捨てる）。 */
    const val HAND_LIMIT = 6

    /** 次の相手のターンに受けそうな損（[incoming]）の重み。相手が攻めないこともあり、自分が先に倒すこともある。 */
    const val INCOMING_WEIGHT = 0.5

    /** ライフの値。少ないほど1ポイントが重い（4000 を超えた分は半分）。 */
    fun lifeValue(life: Int): Double {
        val l = life.coerceAtLeast(0).toDouble()
        return min(l, 4000.0) + 0.5 * max(0.0, l - 4000.0)
    }

    /**
     * CPU（[me]）から見た、[engine]（写しのエンジン）の盤面の点数。[fromDeck] は、試した手で自分のデッキから手札・場に来た
     * カードの枚数（[CpuSandbox.fromDeck]。何もしない盤面を読むときは 0）。
     */
    fun score(engine: GameEngine, me: Int, fromDeck: Int = 0): Double {
        val state = engine.state
        if (state.finished) {
            return when (state.winnerIndex) {
                me -> WIN
                null -> -WIN / 2
                else -> -WIN
            }
        }
        val my = state.players[me]
        val opp = state.players[1 - me]
        val now = Reads(engine)
        var s = 0.0
        s -= opp.life
        s += lifeValue(my.life)
        for (m in my.monsters) s += now.worth(m)
        for (m in opp.monsters) s -= now.worth(m)
        s += handValue(engine, me) - HAND_CARD * opp.hand.size
        s += ZONE_CARD * (my.spellsAndTraps.size - opp.spellsAndTraps.size)
        s += DECK_CARD * fromDeck
        // 残りが少なければデッキ切れの損。
        if (my.deck.size < 3) s -= 800.0 * (3 - my.deck.size)
        val damage = turnDamage(engine, me, now)
        if (damage > 0) {
            s += 0.8 * min(damage, opp.life)
            if (damage >= opp.life) s += LETHAL_BONUS
        }
        // 次の相手のターンの見積もりは最後に（盤面を相手のターンに見立てて読み、読み終えたら戻す）。
        s -= INCOMING_WEIGHT * incoming(engine, me)
        return s
    }

    /**
     * 自分の手札の値（レビュー b6 の R2-1）。自分のターンなら、エンドフェイズに手札に残せる枚数（上限 [HAND_LIMIT] 枚と、
     * このターンに手札から出ていけそうな枚数：ターンの終わりに伏せる魔法・罠と、まだできる通常召喚）を超えた分は、
     * 捨てることになるので値を付けない。上限を超えてまで引く・サーチする手（ライフを払って引く、など）を打たない。
     * 相手のターンには、自分の手札は捨てないので全部を数える。
     */
    fun handValue(engine: GameEngine, me: Int): Double {
        val state = engine.state
        val my = state.players[me]
        val n = my.hand.size
        if (state.finished || state.turnPlayerIndex != me) return HAND_CARD * n
        val sets = min(my.hand.count { CpuHandRules.setsAtTurnEnd(it) }, my.freeSpellTrapZones().size)
        val summons = min(
            (my.normalSummonLimit - my.normalSummonsUsed).coerceAtLeast(0),
            my.hand.count { it.card.kind == CardKind.MONSTER && it.card.tributesRequired <= my.monsters.size }
        )
        return HAND_CARD * min(n, HAND_LIMIT + sets + summons)
    }

    /** 場のモンスターの値。見えない裏側（代わりのカード）は決まった値。 */
    fun worth(engine: GameEngine, m: CardInstance): Double = Reads(engine).worth(m)

    /**
     * 1つの見方（いまのターン、または次の相手のターン：[asNextTurn]）で読んだ、エンジンの答えの覚え。点数を1回打つ中で、
     * 同じモンスターの攻撃力・守備力・攻撃の決まりを何度も問い合わせない（問い合わせのたびにエンジンは永続効果を読み直す。
     * 効果を与える永続効果が多い盤面では、1回の問い合わせが数 ms になる。レビュー b6 の R2-6）。
     */
    private class Reads(val engine: GameEngine) {
        private val atk = java.util.IdentityHashMap<CardInstance, Int>()
        private val def = java.util.IdentityHashMap<CardInstance, Int>()
        private val rules = java.util.IdentityHashMap<CardInstance, Striker>()

        fun atk(m: CardInstance): Int = atk.getOrPut(m) { engine.atkOf(m) }
        fun def(m: CardInstance): Int = def.getOrPut(m) { engine.defOf(m) }
        fun worth(m: CardInstance): Double =
            if (CpuStandIns.isStandIn(m)) CpuEffectSense.GUESSED_MONSTER else CpuEffectSense.monsterWorth(atk(m), def(m))

        /** [owner] のモンスター [m] を、打点 [atk] の攻め手として読む（直接攻撃・戦闘ダメージの決まり）。 */
        fun striker(owner: PlayerState, m: CardInstance, atk: Int): Striker {
            val r = rules.getOrPut(m) {
                val mayDirect = engine.allowed(owner, RestrictionKind.DIRECT_ATTACK, m)
                Striker(
                    0,
                    alwaysDirect = mayDirect && engine.permitted(owner, PermissionKind.DIRECT_ATTACK, m),
                    mayDirect = mayDirect,
                    deals = engine.allowed(owner, RestrictionKind.DEAL_BATTLE_DAMAGE, m)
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
     * 攻め手は、相手の見えている表側攻撃表示のモンスターと、相手が次のターンに出しそうなモンスター1体（攻撃力
     * [CpuStandIns.GUESSED_STAT]。相手に手札か引くカードがあり、モンスターゾーンが空いているとき。レビュー b6 の R2-3：
     * 見えている攻め手だけを見ると、相手の場が空のとき攻撃力 0 の壁を攻撃表示で出しても損に見えない）。
     *
     * 決まり（レビュー b6 の R2-4）は次の相手のターンのもので読む（[asNextTurn]）：攻撃できない（制限・攻撃の封じ）攻め手は
     * 数えない。直接攻撃できない攻め手は自分の場が空でも直接攻撃しない。戦闘ダメージを与えられない攻め手は、モンスターは
     * 倒すがダメージは与えない。相手にモンスターがいても直接攻撃できる攻め手は、直接攻撃する。
     */
    fun incoming(engine: GameEngine, me: Int): Double = asNextTurn(engine, me) {
        val next = Reads(engine)
        val state = engine.state
        val opp = state.players[1 - me]
        val my = state.players[me]
        val attackers = ArrayList<Striker>()
        for (m in opp.monsters) {
            if (m.faceDown || m.position != Position.ATTACK || CpuStandIns.isStandIn(m)) continue
            if (!engine.allowed(opp, RestrictionKind.ATTACK, m) || engine.isAttackLocked(m)) continue
            attackers += next.striker(opp, m, next.atk(m))
        }
        guessedAttacker(engine, opp)?.let { attackers += it }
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
    private fun guessedAttacker(engine: GameEngine, opp: PlayerState): Striker? {
        if (opp.hand.isEmpty() && opp.deck.isEmpty()) return null
        if (opp.freeMonsterZones().isEmpty()) return null
        val guess = CardInstance("cpu-guessed-attacker", CpuStandIns.faceDownMonster).also { it.ownerIndex = opp.index }
        fun allowed(kind: RestrictionKind): Boolean = runCatching { engine.allowed(opp, kind, guess) }.getOrDefault(true)
        if (!allowed(RestrictionKind.NORMAL_SUMMON) || !allowed(RestrictionKind.ATTACK)) return null
        return Striker(
            CpuStandIns.GUESSED_STAT, alwaysDirect = false,
            mayDirect = allowed(RestrictionKind.DIRECT_ATTACK), deals = allowed(RestrictionKind.DEAL_BATTLE_DAMAGE)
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
     * いまの盤面から、このターンにまだ与えられそうな戦闘ダメージ。自分のターンのドロー・メインフェイズ1なら、攻撃表示の
     * モンスターと、まだ通常召喚できるならリリースの要らないいちばん強いモンスター。バトルフェイズなら、いま攻撃できる
     * モンスター。それ以外（メインフェイズ2・エンド・相手のターン）は 0。
     *
     * 相手のモンスターは、強い攻め手から順に、倒せるうちでいちばん値の大きいものを倒すとみなす（攻撃表示なら差がダメージ）。
     * 相手のモンスターがいなくなれば、残りは直接攻撃。見えない裏側は守備 1500 とみなす。
     *
     * 戦闘ダメージを与えられないモンスター（レビュー b6 の R2-4）は、相手のモンスターは倒すがダメージには数えない。
     * 直接攻撃できないモンスターは、相手の場が空でも直接攻撃しない。
     */
    fun turnDamage(engine: GameEngine, me: Int): Int = turnDamage(engine, me, Reads(engine))

    private fun turnDamage(engine: GameEngine, me: Int, now: Reads): Int {
        val state = engine.state
        if (state.finished || state.turnPlayerIndex != me || state.turn <= 1) return 0
        val beforeBattle = state.phase == Phase.DRAW || state.phase == Phase.MAIN1
        val inBattle = state.phase == Phase.BATTLE
        if (!beforeBattle && !inBattle) return 0
        val my = state.players[me]
        val strikers = ArrayList<Striker>()
        for (m in my.monsters) {
            val ready = if (inBattle) engine.canAttack(m) else {
                !m.faceDown && m.position == Position.ATTACK && !m.hasAttacked &&
                    !engine.isAttackLocked(m) && engine.allowed(my, RestrictionKind.ATTACK, m)
            }
            if (!ready) continue
            strikers += now.striker(my, m, now.atk(m))
        }
        // まだ通常召喚できる回数（効果で増えた分も）だけ、リリースの要らない強いモンスターを足す。
        val summonsLeft = min(my.normalSummonLimit - my.normalSummonsUsed, my.freeMonsterZones().size)
        if (beforeBattle && summonsLeft > 0) {
            my.hand
                .filter { it.card.kind == CardKind.MONSTER && it.card.tributesRequired == 0 && engine.canNormalSummon(it, my) }
                .map { now.striker(my, it, it.card.atk) }
                // 戦闘ダメージを与えられるモンスターから出す。
                .sortedByDescending { if (it.deals) it.atk else 0 }
                .take(summonsLeft)
                .forEach { strikers += it }
        }
        if (strikers.isEmpty()) return 0
        val guards = state.players[1 - me].monsters.map { m ->
            if (CpuStandIns.isStandIn(m) || m.faceDown) {
                Guard(false, CpuStandIns.GUESSED_STAT, CpuStandIns.GUESSED_STAT, CpuEffectSense.GUESSED_MONSTER)
            } else {
                Guard(m.position == Position.ATTACK, now.atk(m), now.def(m), now.worth(m))
            }
        }.toMutableList()
        var damage = 0
        for (s in strikers.sortedByDescending { it.atk }) {
            if (s.alwaysDirect || guards.isEmpty()) {
                if (s.mayDirect && s.deals) damage += s.atk
                continue
            }
            val target = guards
                .filter { g -> if (g.attackPosition) s.atk > g.atk else s.atk > g.def }
                .maxByOrNull { it.worth } ?: continue
            guards.remove(target)
            if (target.attackPosition && s.deals) damage += s.atk - target.atk
        }
        return damage
    }
}
