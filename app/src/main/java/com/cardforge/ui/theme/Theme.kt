package com.cardforge.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

// 色は Color.kt、文字は Type.kt、形は Shape.kt、余白と動きは Dimens.kt にある。

/**
 * M3 の全ての役割を埋めた配色。
 *
 * 1つでも空けておくと、その部品だけ M3 の既定の灰色になる
 * （以前はダイアログ・メニュー・FAB・区切り線が紫の画面の中で灰色だった）。
 */
private val Scheme = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    primaryContainer = AccentContainer,
    onPrimaryContainer = OnAccentContainer,
    inversePrimary = AccentDeep,
    secondary = Gold,
    onSecondary = OnGold,
    secondaryContainer = GoldContainer,
    onSecondaryContainer = OnGoldContainer,
    tertiary = Boost,
    onTertiary = Color(0xFF06281B),
    tertiaryContainer = BoostContainer,
    onTertiaryContainer = OnBoostContainer,
    // error は主に文字とアイコンの色として使われるので、読みやすい方の赤にする。
    error = DangerText,
    onError = OnDanger,
    errorContainer = DangerContainer,
    onErrorContainer = OnDangerContainer,
    background = Ink,
    onBackground = OnSurface,
    surface = Surface1,
    onSurface = OnSurface,
    surfaceVariant = Surface2,
    onSurfaceVariant = OnSurfaceVariant,
    surfaceDim = Ink,
    surfaceBright = Surface3,
    surfaceContainerLowest = Ink0,
    surfaceContainerLow = Surface1,
    surfaceContainer = Surface2,
    surfaceContainerHigh = Surface2,
    surfaceContainerHighest = Surface3,
    surfaceTint = Accent,
    outline = Outline,
    outlineVariant = OutlineVariant,
    inverseSurface = OnSurface,
    inverseOnSurface = Surface1,
    scrim = Color.Black
)

@Composable
fun CardForgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = AppTypography, shapes = AppShapes) {
        // 高さによる色の上乗せ（tonal elevation）は使わない。段差は Surface1〜3 の色で付ける。
        // 上乗せを許すと、決めた色のどれでもない半端な色（以前の上のバー）が出てくる。
        CompositionLocalProvider(
            LocalTonalElevationEnabled provides false,
            // 色を指定していないアイコンと文字、押した跡の色。M3 の既定は黒で、Surface の外に直接置いたもの
            // （デュエルの上のバーの「戻る」「設定」「デュエルログ」）が、暗い地に黒で描かれて見えなくなる。
            LocalContentColor provides OnSurface,
            content = content
        )
    }
}
