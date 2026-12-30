package com.rubleuskia.foreignlanguagelearner.ui

import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.toRoute

/**
 * The tab whose pages are open. The library is the start of the graph, so it lies below the pages of any other tab
 * and owns only what no other tab does.
 */
fun NavController.openTab(): MainTab =
    MainTab.entries.firstOrNull { it != MainTab.LIBRARY && holds(it) } ?: MainTab.LIBRARY

private fun NavController.holds(tab: MainTab): Boolean = runCatching { getBackStackEntry(tab.route) }.isSuccess

/** A tap on a tab: another tab opens where it was left, the open one returns to its first page, as on iOS. */
fun NavController.selectTab(tab: MainTab) {
    if (!showsItsPage) return
    if (tab == openTab()) {
        popBackStack(tab.route, inclusive = false)
        return
    }
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The open pages that mean the same in every profile, in the order they open from each other. The learner changed the
 * account on one of them, or above it, and returns there; a page of a book in the library belongs to the profile that
 * is closing.
 */
private val profileFreePages: List<Any> = MainTab.entries.map { it.route }.filter { it != Route.Library } +
    listOf(Route.TranslationHelp, Route.Settings, Route.Premium, Route.Feedback, Route.Account)

fun NavController.openPlaces(): List<Any> =
    profileFreePages.filter { route -> runCatching { getBackStackEntry(route) }.isSuccess } +
        listOfNotNull(openCatalogBook())

/** The book of the catalog a guest signed in for, on the Premium page over it. */
private fun NavController.openCatalogBook(): Route.CatalogBook? =
    currentBackStackEntry?.takeIf { it.destination.hasRoute<Route.CatalogBook>() }?.toRoute()
