package com.cardforge

import com.cardforge.ui.NavStack
import com.cardforge.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面の重なり（[NavStack]）の決まりごと。
 *
 * 切り替えの動きの間は前の画面もまだ残っているので、そこからの二度押しで
 * 段が余分に積まれたり外れたりしないことを確かめる。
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
}
