package com.rubleuskia.foreignlanguagelearner.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** R3-AND1-08: a tap on the tab of an open page did nothing. */
@RunWith(RobolectricTestRunner::class)
class TabNavigationTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var navigation: NavHostController

    @Before
    fun setUp() = compose.setContent {
        navigation = rememberNavController()
        NavHost(navigation, startDestination = Route.Library) {
            composable<Route.Library> {}
            composable<Route.Catalog> {}
            composable<Route.Dictionary> {}
            composable<Route.Activity> {}
            composable<Route.Settings> {}
            composable<Route.Account> {}
            composable<Route.CatalogBook> {}
        }
    }

    private fun open(vararg routes: Any) = compose.runOnUiThread { routes.forEach { navigation.navigate(it) } }

    /** A tap on a page that is shown whole; [doubleTap] has no such pause. */
    private fun tap(tab: MainTab) = compose.runOnIdle { navigation.selectTab(tab) }

    private fun doubleTap(tab: MainTab) = compose.runOnIdle {
        navigation.selectTab(tab)
        navigation.selectTab(tab)
    }

    private inline fun <reified T : Any> assertShows() = compose.runOnIdle {
        val destination = navigation.currentDestination
        assertTrue("$destination", destination?.hasRoute<T>() == true)
    }

    private fun assertOpen(tab: MainTab) = compose.runOnIdle { assertEquals(tab, navigation.openTab()) }

    @Test
    fun theOpenTabReturnsToItsFirstPage() {
        open(Route.Settings, Route.Account)
        assertOpen(MainTab.LIBRARY)
        tap(MainTab.LIBRARY)
        assertShows<Route.Library>()

        tap(MainTab.CATALOG)
        open(Route.CatalogBook("lalka"))
        assertOpen(MainTab.CATALOG)
        tap(MainTab.CATALOG)
        assertShows<Route.Catalog>()
    }

    /** A guest who signs in on the Premium page of a book returns to the book; a book under another page is left. */
    @Test
    fun theBookOfTheCatalogOnScreenIsOpenedAgainForTheNextAccount() {
        open(Route.Catalog, Route.CatalogBook("lalka"))
        compose.runOnIdle { assertEquals(Route.CatalogBook("lalka"), navigation.openPlaces().last()) }
        open(Route.Settings)
        compose.runOnIdle { assertTrue(navigation.openPlaces().none { it is Route.CatalogBook }) }
    }

    @Test
    fun anotherTabOpensWhereItWasLeft() {
        tap(MainTab.CATALOG)
        open(Route.CatalogBook("lalka"))
        tap(MainTab.DICTIONARY)
        assertShows<Route.Dictionary>()
        assertOpen(MainTab.DICTIONARY)
        tap(MainTab.CATALOG)
        assertShows<Route.CatalogBook>()
        assertOpen(MainTab.CATALOG)
        tap(MainTab.LIBRARY)
        assertShows<Route.Library>()
        assertOpen(MainTab.LIBRARY)
    }

    /** R4-AND2-01: the second tap was one on the open tab and closed the page the first one had returned to. */
    @Test
    fun aDoubleTapOnAnotherTabKeepsItsPage() {
        tap(MainTab.CATALOG)
        open(Route.CatalogBook("lalka"))
        tap(MainTab.DICTIONARY)
        doubleTap(MainTab.CATALOG)
        assertShows<Route.CatalogBook>()
    }

    @Test
    fun aTapOnTheFirstPageStaysThere() {
        for (tab in MainTab.entries) {
            tap(tab)
            tap(tab)
            assertOpen(tab)
        }
        assertShows<Route.Activity>()
    }
}
