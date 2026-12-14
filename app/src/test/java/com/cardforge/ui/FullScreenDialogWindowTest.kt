package com.cardforge.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全画面のダイアログ（FullScreenDialog）の窓の指定。
 *
 * 端末でしか見えない不具合の再発を防ぐための見張り: 窓が「上下のバーとキーボードの寸法を中身に渡す」指定に
 * なっていないと、キーボードが出たときに決定のボタンがキーボードの下に隠れる（レビュー r1-05）。
 * 描画ハーネス（デスクトップ）ではこの指定は意味を持たないので、ここで値そのものを確かめる。
 */
class FullScreenDialogWindowTest {

    @Test
    fun theWindowHandsInsetsToItsContent() {
        assertFalse(
            "decorFitsSystemWindows が true だと、imePadding・statusBarsPadding に 0 が届く",
            FullScreenDialogProperties.decorFitsSystemWindows
        )
    }

    @Test
    fun theWindowIsFullWidthAndCannotBeDismissedByATapOutside() {
        assertFalse(FullScreenDialogProperties.usePlatformDefaultWidth)
        assertFalse(FullScreenDialogProperties.dismissOnClickOutside)
        // 「戻る」はやめる（onCancel）として受ける。
        assertTrue(FullScreenDialogProperties.dismissOnBackPress)
    }
}
