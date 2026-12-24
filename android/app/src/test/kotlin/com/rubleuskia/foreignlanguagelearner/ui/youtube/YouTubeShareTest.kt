package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.openYouTubeImport
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** R2-AND2-13: a video shared while the import of another one is open replaces it. */
@RunWith(RobolectricTestRunner::class)
class YouTubeShareTest {
    @get:Rule val compose = createComposeRule()

    /** Reads the link of its route once, as `YouTubeImportViewModel` does. */
    private class Import(val url: String?) : ViewModel()

    @Test
    fun aSecondSharedVideoOpensInsteadOfTheFirst() {
        lateinit var navController: NavHostController
        compose.setContent {
            navController = rememberNavController()
            NavHost(navController, startDestination = Route.Library) {
                composable<Route.Library> { Text("library") }
                composable<Route.YouTubeImport> {
                    val screen = viewModel { Import(createSavedStateHandle().toRoute<Route.YouTubeImport>().url) }
                    Text(screen.url.orEmpty())
                }
            }
        }
        compose.runOnIdle { navController.openYouTubeImport("first") }
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.runOnIdle { navController.openYouTubeImport("second") }
        compose.onNodeWithText("second").assertIsDisplayed()
        compose.runOnIdle { navController.popBackStack() }
        compose.onNodeWithText("library").assertIsDisplayed()
    }
}
