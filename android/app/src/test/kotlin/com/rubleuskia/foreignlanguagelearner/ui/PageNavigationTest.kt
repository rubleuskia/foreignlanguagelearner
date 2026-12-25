package com.rubleuskia.foreignlanguagelearner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** R4-AND2-01: a double tap opened a page twice, and a double tap on Back went two pages back. */
@RunWith(RobolectricTestRunner::class)
class PageNavigationTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var navigation: NavHostController

    private fun show() = compose.setContent {
        navigation = rememberNavController()
        Box(Modifier.fillMaxSize().ignoringTheSecondTapAcrossPages(navigation)) {
            NavHost(
                navigation,
                startDestination = Route.Library,
                enterTransition = { pageEnter },
                exitTransition = { pageExit },
            ) {
                composable<Route.Library> { Page("library") { navigation.openPage(BOOK) } }
                composable<Route.BookDetail> { Page("book") { navigation.openPage(READER) } }
                composable<Route.Reader> { Page("reader") {} }
                composable<Route.Dictionary> { MenuPage() }
            }
            Box(Modifier.size(BACK).testTag("back").clickable { navigation.closePage() })
        }
    }

    /** The whole page is its button, so the second tap finds something to press on whatever page it lands. */
    @Composable
    private fun Page(tag: String, onClick: () -> Unit) =
        Box(Modifier.fillMaxSize().testTag(tag).clickable(onClick = onClick))

    /** A menu is a window of its own, where the shell does not see the taps. */
    @Composable
    private fun MenuPage() {
        var expanded by remember { mutableStateOf(true) }
        DropdownMenu(expanded, onDismissRequest = {}) {
            DropdownMenuItem(
                text = { Text("Open") },
                onClick = {
                    expanded = false
                    navigation.openPage(BOOK)
                },
                modifier = Modifier.testTag("menu.open"),
            )
        }
    }

    private fun pages(): Int = compose.runOnIdle { depth() }

    private fun depth(): Int = navigation.currentBackStack.value.count { it.destination !is androidx.navigation.NavGraph }

    /** Both taps come in one gesture block or [pause] apart; the frames in between are drawn, as on a phone. */
    private fun doubleTap(pause: Long, position: Offset) {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { click(position) }
        if (pause > 0) compose.mainClock.advanceTimeBy(pause)
        compose.onRoot().performTouchInput { click(position) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun center(tag: String): Offset {
        compose.waitForIdle()
        return compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center
    }

    @Test
    fun aDoubleTapOpensOnePage() {
        show()
        for (pause in PAUSES) {
            doubleTap(pause, center("library"))
            assertEquals("after $pause ms", 2, pages())
            doubleTap(pause, center("book"))
            assertEquals("after $pause ms", 3, pages())
            compose.runOnUiThread { navigation.popBackStack(Route.Library, inclusive = false) }
        }
    }

    @Test
    fun aDoubleTapOnBackGoesOnePageBack() {
        show()
        for (pause in PAUSES) {
            compose.runOnUiThread {
                navigation.navigate(BOOK)
                navigation.navigate(READER)
            }
            doubleTap(pause, center("back"))
            assertEquals("after $pause ms", 2, pages())
            doubleTap(pause, center("back"))
            assertEquals("after $pause ms", 1, pages())
        }
    }

    @Test
    fun backOnTheFirstPageLeavesItThere() {
        show()
        compose.onNodeWithTag("back").performTouchInput { click() }
        assertEquals(1, pages())
        compose.onNodeWithTag("library").assertExists()
    }

    @Test
    fun aDoubleTapInAMenuOpensOnePage() {
        show()
        compose.runOnUiThread { navigation.navigate(Route.Dictionary) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("menu.open").performTouchInput {
            click()
            advanceEventTime(SHORT_PAUSE)
            click()
        }
        compose.mainClock.autoAdvance = true
        assertEquals(3, pages())
    }

    /** The pause of a double tap over, the page answers: nobody has to wait or press again. */
    @Test
    fun aPageTakesTheNextTapAsSoonAsItIsShown() {
        show()
        val middle = center("library")
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { click(middle) }
        compose.mainClock.advanceTimeBy(NEXT_TAP)
        compose.onRoot().performTouchInput { click(middle) }
        compose.mainClock.autoAdvance = true
        assertEquals(3, pages())
    }

    private companion object {
        val BOOK = Route.BookDetail("book")
        val READER = Route.Reader("book")
        val BACK = 48.dp
        const val SHORT_PAUSE = 60L

        /** From two taps in one frame to the longest pause the system still takes for a double tap. */
        val PAUSES = listOf(0L, 100L, 250L)
        const val NEXT_TAP = 450L
    }
}
