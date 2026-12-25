package com.cardforge.game

import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.ZoneType

// ===========================================================================
// CPU が知ってよいことの段階（a2：情報を増やした CPU で、学習が伸びるかの実験）
//
//   K0 いまのまま。CPU の席が知ってよいのは [GameState.mayKnow] が許すものだけ。既定（画面の CPU はいつもこれ）。
//   K1 人と同じ。K0 に加えて、両方のデッキの一覧と、数え上げ：知らないカード1枚ごとに、そのカードが「相手のデッキの一覧から、
//      どこにあるかを知っているカードを引いた残り」（場所で絞る：裏側のモンスターはモンスター、伏せた魔法・罠は魔法か罠）の
//      どれかだと知っている。どれがどれかは知らない。見せられたカードは、動くまで覚えている（[CpuKnowledge.observe]）。
//   K2 K1 に加えて、相手の場の裏側のカード（裏側のモンスター・伏せた魔法罠）が何かを知っている。
//   K3 K2 に加えて、相手の手札も知っている。
//   どの段階でも、デッキの並びは知らない（自分のも相手のも）。
//
// CPU のコードで「CPU はこのカードを知ってよいか」を尋ねるところは、どこもこのファイルの [CpuSight.knows] を通す。K0 なら
// [GameState.mayKnow] そのもので、CPU の手はいままでと1つも変わらない（同じ種なら同じ対戦：CpuKnowledgeNeutralTest）。
//
// 段階は CPU の調整値（[CpuTuning.knowledge]）に入れて AiController・AiInteraction に渡す。2つは作られたときに、盤面と席ごとに
// 段階を覚えさせる（[CpuSight.register]）ので、調整値を受け取らない読み（CpuEffectSense・「もしも」の盤面）も同じ段階で読む。
// K1〜K3 は実験のためのもので、画面からは選べない。
//
// 深い読み（d1：CpuTuning.kt の CpuDepth）も、同じ問いで読む。写しの盤面で本物のまま残る相手のカードは、その段階が知ってよい
// カード（CpuSandbox の blindOut）。写しの盤面の中では、どの席の段階も覚えも変えない（[CpuSight.register]・[CpuSight.observe]）。
// ===========================================================================

/** CPU が知ってよいことの段階。上はこのファイルの頭の表。 */
enum class CpuKnowledgeLevel { K0, K1, K2, K3 }

/**
 * 1つの対戦の、1つの席の CPU が知ってよいこと。[opponentDeck] は相手のデッキの一覧（K1 以上で使う。カードの中身の並び、
 * 何枚入っているかも数える。並びは id の順で、デッキの並びではない）。見せられたカードの覚え（[observe]）を持つので、
 * 対戦ごと・席ごとに作る（[CpuKnowledge.forDuel]）。
 */
class CpuKnowledge(val level: CpuKnowledgeLevel, opponentDeck: List<CardDef> = emptyList()) {

    val opponentDeck: List<CardDef> = opponentDeck.sortedBy { it.id }

    /** 覚えているカード：知ってよかったときの [CardInstance.timesMoved] と、そのとき誰にでも見える場所にあったか。 */
    private class Seen(var moves: Int, var public: Boolean)

    private val memory = java.util.IdentityHashMap<CardInstance, Seen>()

    /** 覚えていて、それから動いていないカード（K1 以上）。 */
    internal fun remembers(card: CardInstance): Boolean = memory[card]?.let { it.moves == card.timesMoved } ?: false

    /**
     * いまの盤面を見て、覚えを改める（K1 以上。[seat] の CPU が自分で考える前に呼ぶ。「もしも」の盤面では呼ばない）。
     * 知ってよいカードは覚える。覚えていたカードは、動いていなければ覚えたまま。誰にでも見える場所（表側の場・墓地・除外）から
     * 1回だけ動いて手札に来たカード（手札に戻した・墓地から加えた）も覚えたまま（動くところを見ている）。ほかは忘れる。
     */
    internal fun observe(state: GameState, seat: Int) {
        if (level == CpuKnowledgeLevel.K0) return
        val unknown = state.unknownTo(seat)
        for (player in state.players) {
            if (player.index == seat) continue
            fun scan(cards: List<CardInstance?>, zone: ZoneType) {
                for (c in cards) {
                    if (c == null || c.card.isToken || CpuStandIns.isStandIn(c)) continue
                    val public = zone == ZoneType.GRAVEYARD || zone == ZoneType.BANISHED ||
                        ((zone == ZoneType.MONSTER_ZONE || zone == ZoneType.SPELL_TRAP_ZONE) && !c.faceDown)
                    if (c !in unknown) {
                        val e = memory[c]
                        if (e == null) memory[c] = Seen(c.timesMoved, public) else { e.moves = c.timesMoved; e.public = public }
                        continue
                    }
                    val e = memory[c] ?: continue
                    when {
                        e.moves == c.timesMoved -> {}
                        e.moves + 1 == c.timesMoved && e.public && zone == ZoneType.HAND -> { e.moves = c.timesMoved; e.public = false }
                        else -> memory.remove(c)
                    }
                }
            }
            scan(player.hand, ZoneType.HAND)
            scan(player.deck, ZoneType.DECK)
            scan(player.monsterZones, ZoneType.MONSTER_ZONE)
            scan(player.spellTrapZones, ZoneType.SPELL_TRAP_ZONE)
            scan(player.graveyard, ZoneType.GRAVEYARD)
            scan(player.banished, ZoneType.BANISHED)
        }
    }

    companion object {
        /** いまのまま（K0）。 */
        val STRICT = CpuKnowledge(CpuKnowledgeLevel.K0)

        /**
         * 対戦 [state] の初めに、席 [seat] の CPU に [level] の知ってよいことを渡す。相手のデッキの一覧は、相手が持ち主の
         * カード全部（トークンを除く）から作る（対戦の初めなら、相手のデッキそのもの。デッキを組んだのはユーザーなので、
         * 人はこれを知っている）。
         */
        fun forDuel(level: CpuKnowledgeLevel, state: GameState, seat: Int): CpuKnowledge {
            if (level == CpuKnowledgeLevel.K0) return STRICT
            val list = ArrayList<CardDef>()
            for (player in state.players) {
                for (c in player.hand + player.deck + player.graveyard + player.banished +
                    player.monsterZones.filterNotNull() + player.spellTrapZones.filterNotNull()) {
                    if (c.ownerIndex == 1 - seat && !c.card.isToken) list += c.card
                }
            }
            return CpuKnowledge(level, list)
        }
    }
}

/**
 * K1 以上で、盤面から数えた「知らないカードの山」の見込み（[CpuSight.unseen]）。[guess] は見えない裏側のモンスターの攻撃力・
 * 守備力（山のモンスターの平均）と、相手が次のターンに出しそうなモンスターの攻撃力（手札の知らないカードと次に引く1枚が山から
 * 来るとしたときの、リリースの要らないモンスターのいちばん高い攻撃力の見込み）。[monsterValue]・[setValue] は、見えない裏側の
 * モンスター・伏せた魔法罠の、学んだ場の値の見込み（山の平均。学んだ値が無ければ 0）。[monsters] は裏側のモンスターの山。
 */
class CpuUnseen(
    val guess: CpuGuess,
    val monsterValue: Double,
    val setValue: Double,
    val monsters: List<CardDef>
)

/** 「CPU はこのカードを知ってよいか」の、ただ1つの答え口（このファイルの頭）。 */
internal object CpuSight {

    /** 盤面ごと・席ごとの段階（K0 は入れない）。盤面を捨てれば消える。 */
    private val seats = java.util.WeakHashMap<GameState, Array<CpuKnowledge?>>()

    /** K1 以上の段階が1度でも入ったか。入っていなければ、どの問いも K0 の答えをすぐ返す。 */
    @Volatile
    private var any = false

    /**
     * 盤面 [state] の席 [seat] の CPU の段階を [knowledge] にする（AiController・AiInteraction が作られたときに呼ぶ）。K0 は何も
     * しない：同じ盤面・同じ席で、すでに入っている段階を消さない（ほかの席の問い合わせに答える K0 の答え手が作られても変わらない）。
     * 「もしも」の盤面の中（[CpuSandbox.inside]：深い読みの中の CPU と答え手が作られるところ）でも何もしない：写しの盤面は本物と
     * 同じ物なので、ここで入れると写しを捨てたあとも残る。段階は、写しの外で入れたものをそのまま使う。
     */
    fun register(state: GameState, seat: Int, knowledge: CpuKnowledge) {
        if (knowledge.level == CpuKnowledgeLevel.K0 || seat !in 0..1 || CpuSandbox.inside) return
        synchronized(seats) {
            seats.getOrPut(state) { arrayOfNulls(2) }[seat] = knowledge
            any = true
        }
    }

    /** 盤面 [state] の席 [seat] の CPU の知ってよいこと。入っていなければ K0。 */
    fun of(state: GameState, seat: Int): CpuKnowledge {
        if (!any || seat !in 0..1) return CpuKnowledge.STRICT
        return synchronized(seats) { seats[state]?.get(seat) } ?: CpuKnowledge.STRICT
    }

    /**
     * 席 [seat] の CPU が [card] が何のカードかを知ってよいか。K0 なら [GameState.mayKnow] そのもの。K1 は、それに見せられて
     * 覚えているカード。K2 は相手の場のカード全部、K3 は相手の手札も。デッキのカードは（見せられていなければ）どの段階でも知らない。
     */
    fun knows(state: GameState, card: CardInstance, seat: Int): Boolean =
        state.mayKnow(card, seat) || (any && grants(of(state, seat), state, card, seat))

    /** K0 の答え（[GameState.mayKnow]）に、段階が足すもの。 */
    private fun grants(k: CpuKnowledge, state: GameState, card: CardInstance, seat: Int): Boolean {
        if (k.level == CpuKnowledgeLevel.K0 || CpuStandIns.isStandIn(card)) return false
        if (k.remembers(card)) return true
        if (k.level < CpuKnowledgeLevel.K2) return false
        val loc = state.locationOf(card) ?: return false
        if (loc.player.index == seat) return false
        return when (loc.zone) {
            ZoneType.MONSTER_ZONE, ZoneType.SPELL_TRAP_ZONE -> true
            ZoneType.HAND -> k.level >= CpuKnowledgeLevel.K3
            else -> false
        }
    }

    /**
     * 裏側の [card] を「中身の見えない裏側」として読むか（攻守を見込みの値で読むところ）。K0 なら裏側かどうかそのもの
     * （見せられている裏側も見込みの値で読む、いままでの読み）。K1 以上は、裏側で、知ってよくないとき。
     */
    fun blindFaceDown(state: GameState, card: CardInstance, seat: Int): Boolean {
        if (!card.faceDown) return false
        if (!any || of(state, seat).level == CpuKnowledgeLevel.K0) return true
        return !knows(state, card, seat)
    }

    /**
     * 問い合わせの候補 [card] を、中身の見えないカードとして並べるか（[PromptInfo.hides]：エンジンが、尋ねた人に見えないと
     * 添えたもの）。K0 ならエンジンの添えたとおり。K2・K3 は、その段階で知ってよいカードなら見えるものとして並べる。
     */
    fun hides(state: GameState, card: CardInstance, seat: Int, info: PromptInfo): Boolean {
        if (!info.hides(card)) return false
        if (!any || of(state, seat).level == CpuKnowledgeLevel.K0) return true
        return !knows(state, card, seat)
    }

    /**
     * 攻撃の見通しを尋ねる見る人（[GameEngine.previewAttack] の viewer）。ふつうは CPU の席。段階で知ってよくなった裏側の
     * モンスターが相手のときだけ null（中身のとおりの見通し）。K0 ではいつも CPU の席。
     */
    fun viewerFor(state: GameState, target: CardInstance?, seat: Int): Int? =
        if (target != null && any && !state.mayKnow(target, seat) && knows(state, target, seat)) null else seat

    /**
     * 覚えを改める（K1 以上。[CpuKnowledge.observe]）。「もしも」の盤面の中（[CpuSandbox.inside]）では何もしない：深い読み（d1）は
     * 写しの盤面で CPU にターンの残り（と相手の次のターン）を打たせ、その CPU も手の前に覚えを改めようとする。写しの中で
     * 動いたカードは写しを捨てると元に戻るが、覚え（動いた回数）はスナップショットの外なので、写しの動きを覚えたままになる
     * （たとえば、写しで手札に戻ったカードが、本物ではデッキに戻ったときに、デッキのどこにあるかを覚えてしまう）。
     * 写しの中の相手の席の覚えも、同じわけで変えない。そのため写しの中では、写しの中で動いたカードの覚えは使えない（K1 の
     * 「動くまで覚えている」が写しの中の動きで切れる。知ってよいことが増えることはなく、減るだけ）。
     */
    fun observe(state: GameState, seat: Int) {
        if (!any || CpuSandbox.inside) return
        of(state, seat).observe(state, seat)
    }

    // ---- K1：数え上げ ----------------------------------------------------------------------------------------

    /**
     * 席 [seat] の CPU から見た、相手の知らないカードの山（K1 以上。K0、またはデッキの一覧が無ければ null）。相手のデッキの
     * 一覧から、相手が持ち主のカードのうち CPU が知ってよいもの（どこにあっても）を引いた残り。[cards] は学んだカードの値
     * （山の平均の見込みに使う）。
     */
    fun unseen(state: GameState, seat: Int, cards: Map<String, CpuCardValue> = emptyMap()): CpuUnseen? {
        if (!any) return null
        val k = of(state, seat)
        if (k.level == CpuKnowledgeLevel.K0 || k.opponentDeck.isEmpty()) return null
        val opp = 1 - seat
        val left = HashMap<String, Int>()
        for (d in k.opponentDeck) left[d.id] = (left[d.id] ?: 0) + 1
        val unknown = state.unknownTo(seat)
        var unknownInHand = 0
        var knownHandBest = 0
        for (player in state.players) {
            for (c in player.hand + player.deck + player.graveyard + player.banished +
                player.monsterZones.filterNotNull() + player.spellTrapZones.filterNotNull()) {
                if (c.card.isToken) continue
                val known = !CpuStandIns.isStandIn(c) && (c !in unknown || grants(k, state, c, seat))
                val inOppHand = player.index == opp && player.hand.any { it === c }
                if (!known) {
                    if (inOppHand) unknownInHand++
                    continue
                }
                if (c.ownerIndex != opp) continue
                left[c.card.id]?.let { n -> if (n > 0) left[c.card.id] = n - 1 }
                if (inOppHand) knownHandBest = maxOf(knownHandBest, summonableAtk(c.card))
            }
        }
        val pool = ArrayList<CardDef>()
        for (d in k.opponentDeck) {
            val n = left[d.id] ?: 0
            if (n > 0) { pool += d; left[d.id] = n - 1 }
        }
        val monsters = pool.filter { it.kind == CardKind.MONSTER }
        val sets = pool.filter { it.kind != CardKind.MONSTER }
        val atk = if (monsters.isEmpty()) CpuStandIns.GUESSED_STAT else monsters.map { it.atk.coerceIn(0, 100_000) }.average().toInt()
        val def = if (monsters.isEmpty()) CpuStandIns.GUESSED_STAT else monsters.map { it.def.coerceIn(0, 100_000) }.average().toInt()
        val draws = unknownInHand + if (state.players[opp].deck.isNotEmpty()) 1 else 0
        val attacker = expectedMax(pool.map { summonableAtk(it) }, draws, knownHandBest).toInt()
        fun mean(list: List<CardDef>) = if (cards.isEmpty() || list.isEmpty()) 0.0 else list.sumOf { cards[it.id]?.field ?: 0.0 } / list.size
        return CpuUnseen(CpuGuess(atk, def, attacker), mean(monsters), mean(sets), monsters)
    }

    /** 次のターンに通常召喚して攻め手になる攻撃力（リリースの要らないモンスターだけ。ほかは 0）。 */
    private fun summonableAtk(d: CardDef): Int =
        if (d.kind == CardKind.MONSTER && !d.isToken && d.tributesRequired == 0) d.atk.coerceIn(0, 100_000) else 0

    /**
     * [values] から [n] 枚を戻さずに引いたときの、引いた値のいちばん大きいものと [floor] の大きいほうの見込み。
     * 小さい順に並べた k 番目（1から）がいちばん大きい見込みは C(k−1, n−1) / C(N, n)。
     */
    fun expectedMax(values: List<Int>, n: Int, floor: Int = 0): Double {
        val v = values.sorted()
        val size = v.size
        if (n <= 0 || size == 0) return floor.toDouble()
        if (n >= size) return maxOf(floor, v.last()).toDouble()
        var p = n.toDouble() / size // k = size
        var e = 0.0
        var k = size
        while (k >= n) {
            e += p * maxOf(floor, v[k - 1])
            // C(k−2, n−1) / C(k−1, n−1) = (k − n) / (k − 1)
            p = if (k > 1) p * (k - n) / (k - 1) else 0.0
            k--
        }
        return e
    }

    /**
     * K1 以上で、中身の見えない裏側のモンスターを打点 [attack] で攻撃する値の見込み（山のモンスターの平均）：倒せれば
     * そのモンスターの値（と学んだ場の値）、守備力が上なら受けるダメージ（ライフの値で）、同じなら 0。K0、または山に
     * モンスターが無ければ null（いままでの決まりで読む）。
     */
    fun unseenStrikeValue(state: GameState, seat: Int, attack: Int, cards: Map<String, CpuCardValue>): Double? {
        val u = unseen(state, seat, cards) ?: return null
        if (u.monsters.isEmpty()) return null
        val life = state.players[seat].life
        return u.monsters.sumOf { m ->
            val def = m.def.coerceIn(0, 100_000)
            when {
                attack > def -> CpuEffectSense.monsterWorth(m.atk, m.def) + (cards[m.id]?.field ?: 0.0)
                attack < def -> -(CpuJudge.lifeValue(life) - CpuJudge.lifeValue(life - (def - attack)))
                else -> 0.0
            }
        } / u.monsters.size
    }

    /**
     * K1 以上で、中身の見えないカード [card] の値の見込み（問い合わせの候補を並べるとき）：裏側のモンスターなら山の
     * モンスターの値の平均。ほか（手札・伏せた魔法罠）は K0 と同じ（null）。
     */
    fun unseenWorth(state: GameState, card: CardInstance, seat: Int): Double? {
        if (!any || state.locationOf(card)?.zone != ZoneType.MONSTER_ZONE) return null
        val u = unseen(state, seat) ?: return null
        if (u.monsters.isEmpty()) return null
        return u.monsters.sumOf { CpuEffectSense.monsterWorth(it.atk, it.def) } / u.monsters.size
    }

    /**
     * 点数（CpuJudge.score）を打つ盤面での調整値。K0 なら [tuning] そのもの。K1 以上は、見込みの値（[CpuTuning.guess]）を
     * その盤面の数え上げ（[unseen]）に替えたもの。
     */
    fun onBoard(tuning: CpuTuning, state: GameState, seat: Int): CpuTuning {
        if (!any) return tuning
        val u = unseen(state, seat, tuning.cards) ?: return tuning
        return tuning.seeing(u)
    }
}
