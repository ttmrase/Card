package com.cardforge.learn

import com.cardforge.data.noUsableDeckHint
import com.cardforge.model.Library

/**
 * 「CPUを鍛える」が画面に出す文（そのまま出せる、やさしい日本語）。画面はここの文を使い、言い方をそろえる。
 * 強くなったとは、確かめで「強い」と出たときしか言わない。
 */
object TrainingTexts {
    const val FILE_DAMAGED = "保存された鍛えた記録が壊れていて読めません。対戦では学ぶ前の CPU を使います。「忘れる」で消すと、また鍛えられます。"
    const val FILE_UNREADABLE = "鍛えた記録のファイルを読めませんでした。対戦では学ぶ前の CPU を使います。"
    const val FILE_NEWER = "新しい版のアプリで保存された鍛えた記録なので、この版では使えません。対戦では学ぶ前の CPU を使います。"
    const val FILE_OUT_OF_RANGE = "保存された鍛えた記録に、ありえない値が入っていました。安全のため使いません。「忘れる」で消すと、また鍛えられます。"
    const val FILE_TOO_LARGE = "鍛えた記録のファイルが大きすぎるので読みません。「忘れる」で消すと、また鍛えられます。"

    const val BUSY = "いま別の画面で鍛えている途中です。終わってからもう一度始めてください。"
    const val FORGOTTEN = "鍛えた記録を忘れたので、鍛えるのをやめました。"
    const val STOPPED = "止めました。ここまでに鍛えたことは残っています。続きは次に鍛えるときに続けます。"
    const val STOPPED_WHILE_CHECKING = "確かめの途中で止めたので、この回の確かめは数えません（強くなったかの判定は、時間いっぱいまで打った確かめだけで出します）。ここまでに鍛えたことは残っています。"
    const val BUG = "思わぬ不具合で止まりました。止まる前までに鍛えたことは残っています。"
    const val WORKERS_LOST = "カードの処理が終わらない対戦が続いたので、鍛えるのをやめました。止まる前までに鍛えたことは残っています。"
    const val SAVE_FAILED = "鍛えた記録を保存できませんでした（端末の空きが足りないかもしれません）。"

    fun tooManyVoids(played: Int, voids: Int) =
        "このカードでは、最後まで進まない対戦が多すぎました（${played}回のうち${voids}回）。鍛えるのをやめました。止まる前までに鍛えたことは残っています。"

    /** 使えるデッキが無いときの文（デッキの確かめの文をそのまま添える）。 */
    fun noDeck(library: Library): String = "鍛えるには、デュエルに使えるデッキが1つ以上要ります。\n" + library.noUsableDeckHint()

    const val ONE_DECK = "使えるデッキが1つなので、同じデッキどうしの対戦だけで鍛えます。"
}
