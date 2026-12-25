package com.cardforge.learn

import com.cardforge.game.CpuCardPrint
import com.cardforge.game.CpuCardValue
import com.cardforge.game.CpuGuess
import com.cardforge.game.CpuTuning
import com.cardforge.game.CpuWeights
import com.cardforge.model.Library
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// ===========================================================================
// CPU が学んだこと（a1）。保存の形と、対戦で使う調整値（CpuTuning）への変換。
//
// 保存はライブラリとは別のファイル（例：cpu-learning.json）。ライブラリ・カードの書き出しの形は変えない。
// 重みは名前で持つ（知らない名前は読み飛ばし、無い名前は既定値）。カードの値は「カードの id ＋ 中身の指紋」で持ち、
// カードを直したり消したりしたら、その値は使わない（ファイルからは消さない：直し戻せばまた使える）。
// ===========================================================================

/** 学んだカード1種の値。[print] はそのときのカードの中身の指紋（[CpuCardPrint]）。[seen] は学びに使った局面の数。 */
@Serializable
data class LearnedCard(
    val id: String,
    val print: String,
    val field: Double = 0.0,
    val hand: Double = 0.0,
    val seen: Int = 0
)

/**
 * CPU が学んだこと。[weights] は点数の重み・判断の境目のうち既定から変えたもの（名前は [WeightSpace] の名前）、
 * [cards] はカードの値、[games] は学びに使った対戦の数。
 */
@Serializable
data class LearnedCpu(
    val format: Int = FORMAT,
    val weights: Map<String, Double> = emptyMap(),
    val cards: List<LearnedCard> = emptyList(),
    val games: Int = 0,
    /** 相手のデッキの見込み（[CpuGuess]。「デッキを知っている」型のときだけ）。 */
    val guess: LearnedGuess? = null
) {
    /** 何も学んでいない（使っても、いまの CPU と同じ手）。 */
    val isEmpty: Boolean get() = weights.isEmpty() && guess == null && cards.all { it.field == 0.0 && it.hand == 0.0 }

    /**
     * [library] の対戦で使う調整値。カードの値は、ライブラリにいまある同じ id のカードの指紋が合うものだけ（直した・
     * 消したカードの値は使わない）。何も学んでいなければ [CpuTuning.NEUTRAL]。
     */
    fun tuningFor(library: Library): CpuTuning {
        if (isEmpty) return CpuTuning.NEUTRAL
        val prints = HashMap<String, String>()
        val values = HashMap<String, CpuCardValue>()
        for (c in cards) {
            if (c.field == 0.0 && c.hand == 0.0) continue
            val def = library.card(c.id) ?: continue
            val print = prints.getOrPut(c.id) { CpuCardPrint.of(def) }
            if (print != c.print) continue
            values[c.id] = CpuCardValue(c.field, c.hand)
        }
        val w = WeightSpace.apply(CpuWeights(), weights)
        // 使える値が1つも残らなければ（直した・消したカードの値だけ、知らない重みの名前だけ）、学んだことの無い CPU と同じもの。
        val g = guess?.let { CpuGuess(it.atk, it.def, it.attacker) }
        if (values.isEmpty() && w == CpuWeights() && g == null) return CpuTuning.NEUTRAL
        return CpuTuning(weights = w, cards = values, guess = g)
    }

    companion object {
        /** 保存の形の版。形を変えたら上げ、古い版は読み替える（いまは 1 だけ）。 */
        const val FORMAT = 1

        val EMPTY = LearnedCpu()

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun encode(model: LearnedCpu): String = json.encodeToString(serializer(), model)

        /** 読めない・新しすぎる版のファイルは、何も学んでいないものとして読む（CPU はいまのまま打つ）。 */
        fun decode(text: String): LearnedCpu =
            runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.format <= FORMAT } ?: EMPTY
    }
}

/** 相手のデッキの見込みの保存の形（[CpuGuess]）。 */
@Serializable
data class LearnedGuess(val atk: Int, val def: Int, val attacker: Int) {
    companion object {
        /**
         * デッキの中身（[decks] のカードの一覧。何枚入っているかも数える）からの見込み：モンスターの攻撃力・守備力の平均と、
         * リリースの要らないモンスターの攻撃力の平均。モンスターが無ければ null。
         */
        fun fromDecks(library: Library, decks: List<com.cardforge.model.Deck>): LearnedGuess? {
            val monsters = decks.flatMap { it.cardIds }.mapNotNull { library.card(it) }
                .filter { it.kind == com.cardforge.model.CardKind.MONSTER && !it.isToken }
            if (monsters.isEmpty()) return null
            val plain = monsters.filter { it.tributesRequired == 0 }.ifEmpty { monsters }
            return LearnedGuess(
                monsters.map { it.atk.coerceIn(0, 10_000) }.average().toInt(),
                monsters.map { it.def.coerceIn(0, 10_000) }.average().toInt(),
                plain.map { it.atk.coerceIn(0, 10_000) }.average().toInt()
            )
        }
    }
}

/**
 * 学習が動かす重みの名前・既定値・動かす幅。名前は保存に使うので変えない（足すのはよい）。
 * 幅は、1回の試しで動かす大きさの目安（[CpuTrainer] は、値を「既定値 ＋ 幅 × x」の x で動かす）。
 */
object WeightSpace {
    class Def(val name: String, val scale: Double, val get: (CpuWeights) -> Double, val set: (CpuWeights, Double) -> CpuWeights)

    val ALL: List<Def> = listOf(
        Def("oppLife", 0.15, { it.oppLife }) { w, v -> w.copy(oppLife = v) },
        Def("ownLife", 0.15, { it.ownLife }) { w, v -> w.copy(ownLife = v) },
        Def("monster", 0.15, { it.monster }) { w, v -> w.copy(monster = v) },
        Def("handCard", 70.0, { it.handCard }) { w, v -> w.copy(handCard = v) },
        Def("zoneCard", 70.0, { it.zoneCard }) { w, v -> w.copy(zoneCard = v) },
        Def("incoming", 0.1, { it.incoming }) { w, v -> w.copy(incoming = v) },
        Def("turnDamage", 0.15, { it.turnDamage }) { w, v -> w.copy(turnDamage = v) },
        Def("lethalBonus", 800.0, { it.lethalBonus }) { w, v -> w.copy(lethalBonus = v) },
        Def("minGain", 40.0, { it.minGain }) { w, v -> w.copy(minGain = v) },
        Def("trapHold", 200.0, { it.trapHold }) { w, v -> w.copy(trapHold = v) },
        Def("negateAt", 150.0, { it.negateAt }) { w, v -> w.copy(negateAt = v) },
        Def("otherResponseAt", 150.0, { it.otherResponseAt }) { w, v -> w.copy(otherResponseAt = v) },
        Def("phaseActivationAt", 100.0, { it.phaseActivationAt }) { w, v -> w.copy(phaseActivationAt = v) }
    )

    private val byName = ALL.associateBy { it.name }

    /** 名前の重み（知らない名前なら null）。 */
    fun byName(name: String): Def? = byName[name]

    /** [base] に、名前で持った値 [values] を入れる（知らない名前は読み飛ばす）。 */
    fun apply(base: CpuWeights, values: Map<String, Double>): CpuWeights {
        var w = base
        for ((name, v) in values) {
            val def = byName[name] ?: continue
            if (!v.isFinite()) continue
            w = def.set(w, v)
        }
        return w
    }
}
