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
//   手札               ±350 / 枚
//   魔法・罠ゾーン      ±350 / 枚（伏せたカード・残る魔法も、手札と同じ1枚）
//   自分のデッキ        −40 / 枚（デッキから引き出すほど得）
//   受けそうな損        次の相手のターンに、相手の見えている攻撃表示のモンスターから受けそうな損 × 0.5（[incoming]）
//   このターンの打点     自分のターンでバトルの前なら、このターンにまだ与えられそうなダメージ × 0.8。相手のライフに届くなら +4000
//   デッキ切れ          自分のデッキが3枚より少なければ −800 / 足りない枚数
//   決着               勝ち +1,000,000、負け −1,000,000
//
// 「このターンの打点」があるので、メインフェイズ1にターンを終える・フェイズを飛ばす効果は、召喚や攻撃で勝てる盤面では
// 点数を下げる（メインフェイズ2に回る）。
// ===========================================================================

internal object CpuJudge {
    const val WIN = 1_000_000.0
    const val LETHAL_BONUS = 4000.0
    const val HAND_CARD = CpuEffectSense.HAND_CARD
    const val ZONE_CARD = CpuEffectSense.HAND_CARD

    /** デッキに残っている自分のカード1枚の値（引き出すほど得）。 */
    const val DECK_CARD = 40.0

    /** 次の相手のターンに受けそうな損（[incoming]）の重み。相手が攻めないこともあり、自分が先に倒すこともある。 */
    const val INCOMING_WEIGHT = 0.5

    /** ライフの値。少ないほど1ポイントが重い（4000 を超えた分は半分）。 */
    fun lifeValue(life: Int): Double {
        val l = life.coerceAtLeast(0).toDouble()
        return min(l, 4000.0) + 0.5 * max(0.0, l - 4000.0)
    }

    /** CPU（[me]）から見た、[engine]（写しのエンジン）の盤面の点数。 */
    fun score(engine: GameEngine, me: Int): Double {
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
        var s = 0.0
        s -= opp.life
        s += lifeValue(my.life)
        for (m in my.monsters) s += worth(engine, m)
        for (m in opp.monsters) s -= worth(engine, m)
        s += HAND_CARD * (my.hand.size - opp.hand.size)
        s += ZONE_CARD * (my.spellsAndTraps.size - opp.spellsAndTraps.size)
        s -= INCOMING_WEIGHT * incoming(engine, me)
        // デッキから引き出したカードの分だけ得（サーチ・デッキからのセットや特殊召喚）。残りが少なければデッキ切れの損。
        s -= DECK_CARD * my.deck.size
        if (my.deck.size < 3) s -= 800.0 * (3 - my.deck.size)
        val damage = turnDamage(engine, me)
        if (damage > 0) {
            s += 0.8 * min(damage, opp.life)
            if (damage >= opp.life) s += LETHAL_BONUS
        }
        return s
    }

    /** 場のモンスターの値。見えない裏側（代わりのカード）は決まった値。 */
    fun worth(engine: GameEngine, m: CardInstance): Double =
        if (CpuStandIns.isStandIn(m)) CpuEffectSense.GUESSED_MONSTER
        else CpuEffectSense.monsterWorth(engine.atkOf(m), engine.defOf(m))

    /** 相手の見えている攻撃表示のいちばん強いモンスター（の攻撃力）。いなければ null。 */
    fun visibleThreat(engine: GameEngine, me: Int): Int? =
        engine.state.players[1 - me].monsters
            .filter { !it.faceDown && it.position == Position.ATTACK && !CpuStandIns.isStandIn(it) }
            .maxOfOrNull { engine.atkOf(it) }

    /**
     * 次の相手のターンに、相手の見えている攻撃表示のモンスターから受けそうな損：倒される自分のモンスターの値と、
     * 受ける戦闘ダメージ（ライフの値で。ライフが尽きるなら [LETHAL_BONUS] も）。相手の攻め手は強いものから順に、
     * 倒せる自分のモンスターのうち損の大きいものを攻撃し、自分の場が空なら直接攻撃するとみなす。倒せる相手がいなければ
     * 攻撃しない（壁で止まる）。
     */
    fun incoming(engine: GameEngine, me: Int): Double {
        val state = engine.state
        val attackers = state.players[1 - me].monsters
            .filter { !it.faceDown && it.position == Position.ATTACK && !CpuStandIns.isStandIn(it) }
            .map { engine.atkOf(it) }
            .sortedDescending()
        if (attackers.isEmpty()) return 0.0
        val my = state.players[me]
        val guards = my.monsters.map { m ->
            Guard(!m.faceDown && m.position == Position.ATTACK, engine.atkOf(m), engine.defOf(m), worth(engine, m))
        }.toMutableList()
        var damage = 0
        var lost = 0.0
        for (atk in attackers) {
            if (guards.isEmpty()) {
                damage += atk
                continue
            }
            val target = guards
                .filter { g -> if (g.attackPosition) atk > g.atk else atk > g.def }
                .maxByOrNull { g -> g.worth + if (g.attackPosition) atk - g.atk else 0 } ?: continue
            guards.remove(target)
            lost += target.worth
            if (target.attackPosition) damage += atk - target.atk
        }
        val life = my.life
        val hurt = if (damage >= life) LETHAL_BONUS + lifeValue(life) else lifeValue(life) - lifeValue(life - damage)
        return lost + hurt
    }

    /** 攻撃するモンスター1体（打点と、相手にモンスターがいても直接攻撃できるか）。 */
    private class Striker(val atk: Int, val direct: Boolean)

    /** 守るモンスター1体。 */
    private class Guard(val attackPosition: Boolean, val atk: Int, val def: Int, val worth: Double)

    /**
     * いまの盤面から、このターンにまだ与えられそうな戦闘ダメージ。自分のターンのドロー・メインフェイズ1なら、攻撃表示の
     * モンスターと、まだ通常召喚できるならリリースの要らないいちばん強いモンスター。バトルフェイズなら、いま攻撃できる
     * モンスター。それ以外（メインフェイズ2・エンド・相手のターン）は 0。
     *
     * 相手のモンスターは、強い攻め手から順に、倒せるうちでいちばん値の大きいものを倒すとみなす（攻撃表示なら差がダメージ）。
     * 相手のモンスターがいなくなれば、残りは直接攻撃。見えない裏側は守備 1500 とみなす。
     */
    fun turnDamage(engine: GameEngine, me: Int): Int {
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
            val direct = engine.allowed(my, RestrictionKind.DIRECT_ATTACK, m) &&
                engine.permitted(my, PermissionKind.DIRECT_ATTACK, m)
            strikers += Striker(engine.atkOf(m), direct)
        }
        // まだ通常召喚できる回数（効果で増えた分も）だけ、リリースの要らない強いモンスターを足す。
        val summonsLeft = min(my.normalSummonLimit - my.normalSummonsUsed, my.freeMonsterZones().size)
        if (beforeBattle && summonsLeft > 0) {
            my.hand
                .filter { it.card.kind == CardKind.MONSTER && it.card.tributesRequired == 0 && engine.canNormalSummon(it, my) }
                .map { it.card.atk }
                .sortedDescending()
                .take(summonsLeft)
                .forEach { strikers += Striker(it, false) }
        }
        if (strikers.isEmpty()) return 0
        val guards = state.players[1 - me].monsters.map { m ->
            if (CpuStandIns.isStandIn(m) || m.faceDown) {
                Guard(false, CpuStandIns.GUESSED_STAT, CpuStandIns.GUESSED_STAT, CpuEffectSense.GUESSED_MONSTER)
            } else {
                Guard(m.position == Position.ATTACK, engine.atkOf(m), engine.defOf(m), worth(engine, m))
            }
        }.toMutableList()
        var damage = 0
        for (s in strikers.sortedByDescending { it.atk }) {
            if (s.direct || guards.isEmpty()) {
                damage += s.atk
                continue
            }
            val target = guards
                .filter { g -> if (g.attackPosition) s.atk > g.atk else s.atk > g.def }
                .maxByOrNull { it.worth } ?: continue
            guards.remove(target)
            if (target.attackPosition) damage += s.atk - target.atk
        }
        return damage
    }
}
