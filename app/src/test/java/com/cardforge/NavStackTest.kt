package com.cardforge

import com.cardforge.game.BoardSignalKind
import com.cardforge.game.GameState
import com.cardforge.game.PlayerState
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelFx
import com.cardforge.ui.HelpTopic
import com.cardforge.ui.NavStack
import com.cardforge.ui.Screen
import com.cardforge.ui.decodeScreen
import com.cardforge.ui.encodeScreen
import com.cardforge.ui.holdsWorkInProgress
import com.cardforge.ui.incomingZIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 画面の重なり（[NavStack]）の決まりごと。
 *
 * - 切り替えの動きの間は前の画面もまだ残っているので、そこからの二度押しで
 *   段が余分に積まれたり外れたりしないこと。
 * - 保存して作り直しても同じ重なりに戻ること。デュエルだけは「デュエル準備」に戻ること。
 */
class NavStackTest {

    @Test
    fun startsAtHomeAndCannotPopIt() {
        val stack = NavStack()
        assertEquals(Screen.Home, stack.top.screen)
        assertEquals(0, stack.top.depth)
        assertFalse(stack.canPop)
        assertFalse(stack.pop())
        assertEquals(1, stack.size)
    }

    @Test
    fun pushAndPopMoveTheTopAndKeepDepthsInOrder() {
        val stack = NavStack()
        assertTrue(stack.push(Screen.CardList))
        assertTrue(stack.push(Screen.CardEdit("c1")))
        assertEquals(listOf(0, 1, 2), stack.snapshot.map { it.depth })
        assertEquals(Screen.CardEdit("c1"), stack.top.screen)

        assertTrue(stack.pop())
        assertEquals(Screen.CardList, stack.top.screen)
        assertTrue(stack.canPop)
    }

    @Test
    fun everyEntryGetsItsOwnKeyEvenForTheSameScreen() {
        val stack = NavStack()
        stack.push(Screen.CardEdit("c1"))
        val first = stack.top
        stack.pop()
        stack.push(Screen.CardEdit("c1"))
        val second = stack.top

        assertEquals(first.screen, second.screen)
        assertNotEquals(first.key, second.key)
        assertFalse(stack.contains(first.key))
        assertTrue(stack.contains(second.key))
    }

    @Test
    fun aSecondTapOnTheSameRowOpensOnlyOneScreen() {
        val stack = NavStack()
        stack.push(Screen.CardList)
        val list = stack.top

        // 一覧の行を、切り替えの動きの間にもう一度押した。
        assertTrue(stack.push(Screen.CardEdit("c1"), from = list))
        assertFalse(stack.push(Screen.CardEdit("c1"), from = list))

        assertEquals(3, stack.size)
    }

    @Test
    fun aSecondBackFromAScreenThatAlreadyLeftDoesNothing() {
        val stack = NavStack()
        stack.push(Screen.CardList)
        stack.push(Screen.CardEdit("c1"))
        val editor = stack.top

        // 編集画面の「戻る」を、消えていく間にもう一度押した。
        assertTrue(stack.pop(from = editor))
        assertFalse(stack.pop(from = editor))

        assertEquals(Screen.CardList, stack.top.screen)
    }

    // ---- 保存と復元 ---------------------------------------------------------

    private fun config() = DuelConfig("deckA", "deckB", "あなた", "CPU", versusAi = true)

    @Test
    fun aSavedStackComesBackWithTheSameScreensAndKeys() {
        val stack = NavStack()
        stack.push(Screen.CardList)
        stack.push(Screen.CardEdit("card-1"))
        val saved = stack.save()
        // 保存するのは文字だけ。Android が持ち越せる形であること。
        assertTrue(saved.all { it is String })

        val restored = NavStack.restore(saved)
        assertEquals(stack.snapshot, restored.snapshot)
        assertTrue(restored.takeDroppedKeys().isEmpty())

        // 復元のあとに開いた画面の名前が、残っている段と重ならない。
        restored.push(Screen.MasterData)
        assertEquals(restored.snapshot.size, restored.snapshot.map { it.key }.toSet().size)
    }

    @Test
    fun everyScreenSurvivesSavingExceptTheDuelItself() {
        val screens = listOf(
            Screen.Home, Screen.CardList, Screen.CardEdit("a:b|c"), Screen.CardEdit(null), Screen.MasterData,
            Screen.DeckList, Screen.DeckEdit("d-1"), Screen.DeckEdit(null), Screen.DuelSetup,
            Screen.Help(HelpTopic.RULES), Screen.Help(HelpTopic.DUEL_SCREEN), Screen.Help(HelpTopic.EFFECT_TEXT),
            Screen.SavedEffects, Screen.CpuTraining
        )
        screens.forEach { screen ->
            assertEquals(screen, decodeScreen(encodeScreen(screen)))
        }
        // デュエルは中身を持ち越さない。
        assertTrue(decodeScreen(encodeScreen(Screen.Duel(config()))) is Screen.Duel)
        assertNotEquals(Screen.Duel(config()), decodeScreen(encodeScreen(Screen.Duel(config()))))
        assertEquals(null, decodeScreen("something-new"))
    }

    @Test
    fun aHelpScreenWithAnUnknownChapterStillOpensHelp() {
        // 章の名前が変わったあとに古い保存を読んでも、遊び方は開く（最初の章から）。
        assertEquals(Screen.Help(HelpTopic.RULES), decodeScreen("help:SOMETHING_OLD"))
    }

    @Test
    fun helpComesBackOnTopOfTheScreenItWasOpenedFrom() {
        val stack = NavStack()
        stack.push(Screen.CardList)
        stack.push(Screen.CardEdit("c1"))
        stack.push(Screen.Help(HelpTopic.EFFECT_TEXT))

        val restored = NavStack.restore(stack.save())

        assertEquals(stack.snapshot, restored.snapshot)
        assertEquals(Screen.Help(HelpTopic.EFFECT_TEXT), restored.top.screen)
    }

    @Test
    fun aRestoredDuelGoesBackToTheSetupScreenUnderIt() {
        val stack = NavStack()
        stack.push(Screen.DuelSetup)
        val setup = stack.top
        stack.push(Screen.Duel(config()))
        val duel = stack.top

        val restored = NavStack.restore(stack.save())

        assertEquals(listOf(Screen.Home, Screen.DuelSetup), restored.snapshot.map { it.screen })
        // 準備の画面は元の段のまま（選んでいたデッキなどの状態を引き継げる）。
        assertEquals(setup.key, restored.top.key)
        // デュエルの段の状態は捨てる対象になる。
        assertEquals(listOf(duel.key), restored.takeDroppedKeys())
        assertTrue(restored.takeDroppedKeys().isEmpty())
    }

    @Test
    fun aRestoredDuelWithoutASetupScreenUnderItBecomesOne() {
        // いまの画面の流れでは起きないが、起きても迷子にしない。
        val restored = NavStack.restore(listOf("5", "n0", "home", "n4", "duel"))

        assertEquals(listOf(Screen.Home, Screen.DuelSetup), restored.snapshot.map { it.screen })
        assertEquals(listOf(0, 1), restored.snapshot.map { it.depth })
        assertNotEquals("n4", restored.top.key)
        assertEquals(listOf("n4"), restored.takeDroppedKeys())
    }

    @Test
    fun unreadableSavedDataFallsBackToHome() {
        listOf(
            emptyList(),
            listOf("x"),
            listOf("3", "n0"),
            listOf("3", "n1", "cards", "n2", "card:c1"),
            listOf("2", "n0", "unknown-screen")
        ).forEach { saved ->
            val restored = NavStack.restore(saved)
            assertEquals("for $saved", Screen.Home, restored.snapshot.first().screen)
            assertEquals("for $saved", 1, restored.size)
            assertFalse(restored.canPop)
        }
    }

    @Test
    fun anUnknownScreenInTheMiddleIsSkippedAndDepthsStayInOrder() {
        val restored = NavStack.restore(listOf("9", "n0", "home", "n3", "from-a-newer-version", "n7", "decks"))

        assertEquals(listOf(Screen.Home, Screen.DeckList), restored.snapshot.map { it.screen })
        assertEquals(listOf(0, 1), restored.snapshot.map { it.depth })
        assertEquals(listOf("n3"), restored.takeDroppedKeys())
        restored.push(Screen.DeckEdit(null))
        assertEquals("n9", restored.top.key)
    }

    @Test
    fun aScreenUnderneathCannotPushOrPop() {
        val stack = NavStack()
        stack.push(Screen.DeckList)
        val list = stack.top
        stack.push(Screen.DeckEdit(null))

        assertFalse(stack.pop(from = list))
        assertFalse(stack.push(Screen.DeckEdit("d1"), from = list))
        assertEquals(Screen.DeckEdit(null), stack.top.screen)
        assertEquals(3, stack.size)
    }

    @Test
    fun screensThatHoldUnsavedWorkGetTheGuideOnTopInsteadOfBeingReplaced() {
        // 盤面・書きかけ・選びかけを持っている画面。遊び方は上に重ねる（画面を外すと中身が消える）。
        val duel = Screen.Duel(DuelConfig("a", "b", "A", "B", versusAi = true))
        // 「CPUを鍛える」は、鍛えている回と「画面を点けたままにする」を、画面が出ている間だけ持っている。
        listOf(duel, Screen.CardEdit(null), Screen.CardEdit("c1"), Screen.DeckEdit(null), Screen.DeckEdit("d1"), Screen.DuelSetup,
            Screen.CpuTraining)
            .forEach { assertTrue("$it", holdsWorkInProgress(it)) }
        // 何も抱えていない画面。遊び方はふつうの画面として開く。
        listOf(Screen.Home, Screen.CardList, Screen.DeckList, Screen.MasterData, Screen.SavedEffects, Screen.Help(HelpTopic.RULES))
            .forEach { assertFalse("$it", holdsWorkInProgress(it)) }
    }

    @Test
    fun aDuelCoveredByTheGuideAsksNothingUntilTheGuideCloses() {
        // デュエルの上に遊び方を重ねている間に来た問い合わせは、遊び方の上に窓を出さない。
        // 以前は窓が遊び方の上に出て、遊び方を閉じようとした「戻る」で「いいえ」と答えてしまった。
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
        val fx = DuelFx(state)
        assertTrue("an idle board is settled", fx.settled)
        fx.covered = true
        assertFalse("a covered board must not be settled, so no question is shown over the guide", fx.settled)
        assertTrue("covering does not hold the effects back", fx.idle)
        fx.covered = false
        assertTrue(fx.settled)
        // 演出が残っていれば、覆いを外しても演出の区切りを待つのは前と同じ。
        state.signal(BoardSignalKind.DRAW, "d", playerIndex = 0, amount = 1)
        assertFalse(fx.settled)
    }

    @Test
    fun noSettingChangeRecreatesTheActivityAndLosesTheDuel() {
        // 作り直されると、デュエルは「デュエル準備」に戻る（盤面は保存していない）。端末の設定を変えて戻っただけで
        // 対戦が消えないよう、Compose がその場で描き直せる変更は、すべてアプリ側で受ける。
        // 以前は Android 12 からの「太字テキスト」（fontWeightAdjustment）が抜けていた。
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        val value = Regex("""android:configChanges="([^"]*)"""").find(manifest.readText())?.groupValues?.get(1)
        val flags = value.orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val needed = setOf(
            "orientation", "screenSize", "smallestScreenSize", "screenLayout", "density", "fontScale",
            "fontWeightAdjustment", "locale", "layoutDirection", "keyboard", "keyboardHidden", "navigation", "uiMode"
        )
        assertTrue("missing: ${needed - flags}", flags.containsAll(needed))
        // 名前を1字でも違えると、ビルドが通らないか（aapt）、その変更でまた作り直される。
        // android-34 の attrs_manifest.xml にある名前。
        val known = setOf(
            "mcc", "mnc", "locale", "touchscreen", "keyboard", "keyboardHidden", "navigation", "orientation",
            "screenLayout", "uiMode", "screenSize", "smallestScreenSize", "density", "layoutDirection", "colorMode",
            "grammaticalGender", "fontScale", "fontWeightAdjustment"
        )
        assertTrue("not a configChanges value: ${flags - known}", known.containsAll(flags))
    }

    @Test
    fun theScreenAChangeLeadsToIsDrawnAboveTheScreenItLeaves() {
        // 戻るときも、戻った先の画面を手前に描く。以前は去る画面（全面で操作を受け付けない）が手前に残り、
        // 消える動きの間（約 220ms）、もう見えている一覧を押しても何も起きなかった。
        val stack = NavStack()
        val home = stack.incomingZIndex()
        stack.push(Screen.CardList)
        val list = stack.incomingZIndex()
        stack.push(Screen.CardEdit("c1"))
        val editor = stack.incomingZIndex()
        assertTrue(list > home && editor > list)
        stack.pop()
        val backToList = stack.incomingZIndex()
        assertTrue("the list returned to ($backToList) must be above the leaving editor ($editor)", backToList > editor)
        stack.pop()
        assertTrue(stack.incomingZIndex() > backToList)
        // 何も動かなかったら、高さも変わらない。
        val before = stack.incomingZIndex()
        assertFalse(stack.pop())
        assertEquals(before, stack.incomingZIndex(), 0f)
    }

    @Test
    fun poppedEntriesAreHandedOverForCleanupEvenTwoInOneFrame() {
        // 同じコマで2段外すと、間の段は二度と画面に出ないので、画面が消えたときの片付けでは捨てられない。
        // 外した段の名前を渡し、土台がその状態を捨てる（以前は保存される状態に残り続けた）。
        val stack = NavStack()
        stack.push(Screen.CardList)
        val list = stack.top.key
        stack.push(Screen.CardEdit("c1"))
        val editor = stack.top.key
        assertTrue(stack.takeDroppedKeys().isEmpty())
        stack.pop()
        stack.pop()
        assertEquals(listOf(editor, list), stack.takeDroppedKeys())
        assertTrue("handed over once", stack.takeDroppedKeys().isEmpty())
        // 外せなかった「戻る」は何も渡さない。
        stack.pop()
        assertTrue(stack.takeDroppedKeys().isEmpty())
    }
}
