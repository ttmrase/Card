package com.cardforge.game

// ===========================================================================
// ターン終了の前の確認（duel-ux-07 と批評の注記）
//
// 「ターン終了」を押したときに、まだできることを飛ばしてしまわないかを、エンジン自身の判定
// （canStartAttack・canNormalSummon）で調べる。確認を出すのは、攻撃できるモンスターが残っているときだけ
// （設定の説明「攻撃できるモンスターが残っているときに、確かめます。」と批評の注記どおり）。
// 発動できるカードは数えない。いつでも何かしら発動できるので、毎ターン聞くことになるため。
// ===========================================================================

/**
 * いまターンを終えると逃すもの。[GameEngine.endTurnCheck] が返す。
 *
 * [attackers] はこのターンにまだ攻撃できるモンスター（バトルフェイズの前なら、バトルフェイズに入れば攻撃できるもの）。
 * [canNormalSummon] はまだ通常召喚（セット）できる手札のモンスターがあるか（この先にメインフェイズがあるときだけ）。
 * 先のフェイズに、入ると聞かずに起きる【強制】の効果があるときは、そのフェイズの分は空（false）にする
 * （その効果で攻撃できなくなることがあり、前もっては分からない）。
 */
data class EndTurnCheck(
    val attackers: List<CardInstance> = emptyList(),
    val canNormalSummon: Boolean = false
) {
    /** 確認を出すべきか。攻撃できるモンスターが残っているときだけ。 */
    val needsConfirmation: Boolean get() = attackers.isNotEmpty()

    /**
     * 確認に出す短い文。確認が要らなければ null。
     * 「「竜」はまだ攻撃できる。」「「竜」「騎士」はまだ攻撃できる。まだ通常召喚もできる。」
     */
    val sentence: String?
        get() {
            if (!needsConfirmation) return null
            val names = attackers.joinToString("") { "「${it.card.name}」" }
            return "${names}はまだ攻撃できる。" + if (canNormalSummon) "まだ通常召喚もできる。" else ""
        }
}
