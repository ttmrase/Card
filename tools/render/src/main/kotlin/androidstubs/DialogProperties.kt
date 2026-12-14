package androidx.compose.ui.window

/**
 * Android の DialogProperties にだけある引数（decorFitsSystemWindows）を受けるための置き換え。
 *
 * デスクトップ版の DialogProperties にはこの引数が無いので、アプリの `DialogProperties(…, decorFitsSystemWindows = false)`
 * はそのままではコンパイルできない。クラスと同じ名前・同じパッケージの関数で受けて、その引数だけを捨てる
 * （デスクトップの窓には上下のバーもキーボードも無いので、捨てても見た目は変わらない）。
 * アプリの側は、Android のコンストラクタをふつうに呼んでいるだけ。
 */
@Suppress("FunctionName", "UNUSED_PARAMETER")
fun DialogProperties(
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    decorFitsSystemWindows: Boolean
): DialogProperties = DialogProperties(dismissOnBackPress, dismissOnClickOutside, usePlatformDefaultWidth)
