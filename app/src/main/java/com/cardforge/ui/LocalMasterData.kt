package com.cardforge.ui

import androidx.compose.runtime.compositionLocalOf
import com.cardforge.model.MasterData

/**
 * 属性・種族・カテゴリの名前を、画面のどこからでも引けるようにする。
 *
 * AppRoot が現在のマスターデータを入れる。入っていない場所（プレビューなど）では null。
 */
val LocalMasterData = compositionLocalOf<MasterData?> { null }
