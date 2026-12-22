package com.rubleuskia.foreignlanguagelearner.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.screens.ActivityScreen
import com.rubleuskia.foreignlanguagelearner.ui.screens.CatalogScreen
import com.rubleuskia.foreignlanguagelearner.ui.screens.DictionaryScreen
import com.rubleuskia.foreignlanguagelearner.ui.screens.LibraryScreen
import com.rubleuskia.foreignlanguagelearner.ui.settings.SettingsScreen
import kotlinx.serialization.Serializable

/** The four tabs of `ContentView.swift`; Exams stay out, as on iOS. */
enum class MainTab(val route: Any, @StringRes val title: Int, val icon: ImageVector) {
    LIBRARY(Route.Library, R.string.library, Icons.Filled.AutoStories),
    CATALOG(Route.Catalog, R.string.catalog, Icons.Filled.Storefront),
    DICTIONARY(Route.Dictionary, R.string.dictionary, Icons.Filled.Translate),
    ACTIVITY(Route.Activity, R.string.activity, Icons.Filled.Insights),
}

object Route {
    @Serializable
    data object Library

    @Serializable
    data object Catalog

    @Serializable
    data object Dictionary

    @Serializable
    data object Activity

    @Serializable
    data object Settings
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppShell() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val currentTab = MainTab.entries.firstOrNull { tab -> destination?.hasRoute(tab.route::class) == true }
    val inSettings = destination?.hasRoute(Route.Settings::class) == true

    NavigationSuiteScaffold(
        navigationSuiteItems = {
            MainTab.entries.forEach { tab ->
                item(
                    selected = tab == currentTab,
                    onClick = {
                        navController.navigate(tab.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    icon = { Icon(tab.icon, contentDescription = null) },
                    label = { Text(stringResource(tab.title)) },
                )
            }
        },
        navigationSuiteColors = NavigationSuiteDefaults.colors(
            navigationBarContainerColor = MaterialTheme.colorScheme.surface,
            navigationRailContainerColor = MaterialTheme.colorScheme.surface,
        ),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        val title = if (inSettings) R.string.settings else currentTab?.title ?: R.string.library
                        Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    actions = {
                        if (!inSettings) {
                            IconButton(
                                onClick = { navController.navigate(Route.Settings) { launchSingleTop = true } },
                            ) {
                                Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                            }
                        }
                    },
                )
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = Route.Library,
                modifier = Modifier.padding(padding),
            ) {
                composable<Route.Library> { LibraryScreen() }
                composable<Route.Catalog> { CatalogScreen() }
                composable<Route.Dictionary> { DictionaryScreen() }
                composable<Route.Activity> { ActivityScreen() }
                composable<Route.Settings> { SettingsScreen() }
            }
        }
    }
}
