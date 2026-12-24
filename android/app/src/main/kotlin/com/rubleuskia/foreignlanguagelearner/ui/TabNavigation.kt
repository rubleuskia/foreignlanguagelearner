package com.rubleuskia.foreignlanguagelearner.ui

import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination

/**
 * The tab whose pages are open. The library is the start of the graph, so it lies below the pages of any other tab
 * and owns only what no other tab does.
 */
fun NavController.openTab(): MainTab =
    MainTab.entries.firstOrNull { it != MainTab.LIBRARY && holds(it) } ?: MainTab.LIBRARY

private fun NavController.holds(tab: MainTab): Boolean = runCatching { getBackStackEntry(tab.route) }.isSuccess

/** A tap on a tab: another tab opens where it was left, the open one returns to its first page, as on iOS. */
fun NavController.selectTab(tab: MainTab) {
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
