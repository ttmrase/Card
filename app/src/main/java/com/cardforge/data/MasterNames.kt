package com.cardforge.data

import java.text.Normalizer
import java.util.Locale

/**
 * 属性・種族・カテゴリ・カウンターの名前が「同じ」かを比べるための形。
 *
 * 決まり（画面の入力でも、ファイルの取り込みでも同じ）:
 * - 前後の空白は無視する（全角の空白も）。途中の空白は区別する（「ドラゴン 族」と「ドラゴン族」は別）。
 * - 全角と半角は同じ（Unicode の NFKC。「ＤＲＡＧＯＮ」＝「DRAGON」、半角の「ﾄﾞﾗｺﾞﾝ」＝「ドラゴン」）。
 * - 英字の大文字と小文字は同じ（「Dragon」＝「dragon」）。
 * - ひらがなとカタカナは別（「どらごん」と「ドラゴン」は別の名前として作れる）。
 */
fun masterNameKey(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

/** [a] と [b] が、上の決まりで同じ名前か。 */
fun sameMasterName(a: String, b: String): Boolean = masterNameKey(a) == masterNameKey(b)
