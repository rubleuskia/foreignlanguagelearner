package com.rubleuskia.foreignlanguagelearner.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.rubleuskia.foreignlanguagelearner.ui.common.ignoringTheSecondTap

/**
 * Whether the page on top is shown whole. It is not while it comes in or goes out, and a tap that arrives then is the
 * second one of a double tap: the first one has already chosen the page.
 */
internal val NavController.showsItsPage: Boolean
    get() = currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED

/** A page takes taps once it is shown whole, so it comes in no longer than a double tap may last. */
private const val PAGE_FADE_MILLIS = 300
internal val pageEnter: EnterTransition = fadeIn(tween(PAGE_FADE_MILLIS))
internal val pageExit: ExitTransition = fadeOut(tween(PAGE_FADE_MILLIS))

/** What a tap does with pages goes through [openPage], [closePage], [replacePage] and `selectTab`: a double tap counts once. */
fun NavController.openPage(route: Any) {
    if (showsItsPage) navigate(route)
}

/** One page back; the first page has nothing below it and stays. */
fun NavController.closePage() {
    if (showsItsPage && previousBackStackEntry != null) popBackStack()
}

/** The page gives its place to the one that [open] shows, as the finished import wizard does to the book. */
fun NavController.replacePage(open: NavController.() -> Unit) {
    if (!showsItsPage) return
    popBackStack()
    open()
}

/** The same for a page that shows at once, as without animations: the second tap does not press what lies on it. */
@Composable
internal fun Modifier.ignoringTheSecondTapAcrossPages(navController: NavController): Modifier {
    val entry by navController.currentBackStackEntryAsState()
    return ignoringTheSecondTap(entry?.id)
}
