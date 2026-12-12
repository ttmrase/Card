package com.cardforge

import com.cardforge.model.*
import kotlin.random.Random

// 効果の編集と文の組み立てのテストで使う、乱数で作る効果テキスト。

/** 乱数で効果テキストを作る。同じ種なら同じものができる。 */
internal class EffectGen(seed: Long) {
    val r = Random(seed)
    private var marker = 0

    fun action(): Action = when (r.nextInt(4)) {
        0 -> DrawAction(PlayerRef.SELF, ++marker)
        1 -> DamageAction(PlayerRef.OPPONENT, 100 * ++marker)
        2 -> DestroyAction(CardScope(count = ++marker))
        else -> RecoverAction(PlayerRef.SELF, ++marker)
    }

    /** 0 until [n] から適当に選んだ番号を、適当な順に並べる。 */
    fun indices(n: Int, from: Int = 0): List<Int> =
        if (n <= from) emptyList() else (from until n).filter { r.nextInt(3) == 0 }.shuffled(r)

    fun stepFlags(n: Int): Pair<List<Int>, List<Int>> {
        // 「一体」は 1 番から。たまに意味の無い 0 番の印も混ぜる（以前の削除で残りうる）。
        val linked = indices(n, 1) + if (n > 0 && r.nextInt(8) == 0) listOf(0) else emptyList()
        return indices(n) to linked.shuffled(r)
    }

    fun branch(): EffectBranch {
        val n = r.nextInt(4)
        val (optional, linked) = stepFlags(n)
        return EffectBranch(actions = List(n) { action() }, optionalSteps = optional, linkedSteps = linked)
    }

    fun clause(clauseCount: Int): EffectClause {
        val n = r.nextInt(5)
        val (optional, linked) = stepFlags(n)
        val ownLimits = if (r.nextInt(4) == 0) listOf(UsageLimit(clauseIndices = indices(clauseCount))) else emptyList()
        return EffectClause(
            actions = List(n) { action() },
            optionalSteps = optional,
            linkedSteps = linked,
            branches = List(if (r.nextInt(3) == 0) r.nextInt(1, 3) else 0) { branch() },
            limits = ownLimits
        )
    }

    fun effect(): EffectText {
        val n = r.nextInt(0, 6)
        return EffectText(
            clauses = List(n) { clause(n) },
            limits = List(r.nextInt(0, 4)) {
                UsageLimit(
                    times = r.nextInt(1, 3),
                    clauseIndices = indices(n),
                    applies = LimitApplies.entries[r.nextInt(LimitApplies.entries.size)]
                )
            }
        )
    }
}
