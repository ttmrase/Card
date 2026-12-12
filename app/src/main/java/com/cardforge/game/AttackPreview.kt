package com.cardforge.game

// ===========================================================================
// 攻撃の見通し（duel-ux-05）
//
// 攻撃する相手を選んでいる間に、「この相手を攻撃したら、誰も応答しなければどうなるか」を見せるためのもの。
// 計算は GameEngine.previewAttack が、戦闘の処理（declareAttackInner）と同じ判定で行う。
// 当たった瞬間の合図（STRIKE）に付ける BattleResult と同じものを、攻撃の前に作る。
// ===========================================================================

/**
 * 攻撃の見通し。[GameEngine.previewAttack] が返す。
 *
 * どの種類も [text] に、そのまま画面に出せる短い文（1〜3文）を持つ。
 * 見る人に見えない裏側のモンスターが相手なら [Unknown] になり、その中身から決まる値は何も持たない（決定14）。
 */
sealed interface AttackPreview {
    /** 攻撃するモンスター。 */
    val attacker: CardInstance

    /** 攻撃されるモンスター。直接攻撃なら null。 */
    val defender: CardInstance?

    /** 画面に出せる文。「「岩石の門番」が破壊される。CPUに500ダメージ。」など。 */
    val text: String

    /** そもそも攻撃できない（バトルフェイズではない、もう攻撃した、など）。[reason] がその理由。 */
    data class CannotAttack(
        override val attacker: CardInstance,
        override val defender: CardInstance?,
        val reason: ActionRefusal
    ) : AttackPreview {
        override val text: String get() = reason.text
    }

    /**
     * 相手が裏側のモンスターで、見る人には中身が分からない。結果は言えない。
     * [attack] は攻撃するモンスターのいまの攻撃力（盤面に出ている値）。
     */
    data class Unknown(
        override val attacker: CardInstance,
        override val defender: CardInstance,
        val attack: Int
    ) : AttackPreview {
        override val text: String get() = "裏側のモンスターなので、結果は分からない。"
    }

    /**
     * 攻撃は宣言できるが、戦闘にならずに終わる（攻撃対象にできない相手、直接攻撃できない、など）。
     * 宣言はするので、そのモンスターはこのターンもう攻撃できない。
     */
    data class NoBattle(
        override val attacker: CardInstance,
        override val defender: CardInstance?,
        override val text: String
    ) : AttackPreview

    /**
     * 戦闘になる。[result] は当たった瞬間の合図（[BoardSignalKind.STRIKE]）に付くものと同じ。
     * [lethal] は、この戦闘ダメージでライフが0になり決着がつくか。
     */
    data class Battle(
        val result: BattleResult,
        val lethal: Boolean,
        override val text: String
    ) : AttackPreview {
        override val attacker: CardInstance get() = result.attacker
        override val defender: CardInstance? get() = result.defender
    }
}
