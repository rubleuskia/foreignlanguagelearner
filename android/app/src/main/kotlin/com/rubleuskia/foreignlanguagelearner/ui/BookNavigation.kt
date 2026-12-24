package com.rubleuskia.foreignlanguagelearner.ui

import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import java.util.UUID

/** Shows the page of a book, staying on it when an update was started from that page: Back then leads to the shelf. */
fun NavController.showBook(id: UUID) {
    val page = Route.BookDetail(id.toString())
    val current = currentBackStackEntry?.takeIf { it.destination.hasRoute<Route.BookDetail>() }
    if (current?.toRoute<Route.BookDetail>() != page) navigate(page)
}
