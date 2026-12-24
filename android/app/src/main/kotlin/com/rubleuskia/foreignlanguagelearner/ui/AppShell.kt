package com.rubleuskia.foreignlanguagelearner.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.reader.FittingText
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountHost
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountScreen
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountViewModel
import com.rubleuskia.foreignlanguagelearner.ui.activity.ActivityScreen
import com.rubleuskia.foreignlanguagelearner.ui.book.BookDetailScreen
import com.rubleuskia.foreignlanguagelearner.ui.book.BookFilesScreen
import com.rubleuskia.foreignlanguagelearner.ui.builtin.BuiltinLibraryScreen
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogDetailScreen
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogGenreScreen
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogRequestsScreen
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogScreen
import com.rubleuskia.foreignlanguagelearner.ui.cloud.CloudAlignmentJobScreen
import com.rubleuskia.foreignlanguagelearner.ui.cloud.CloudAlignmentScreen
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.DictionaryEntryScreen
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.DictionaryScreen
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.PhraseAudioEditorScreen
import com.rubleuskia.foreignlanguagelearner.ui.feedback.FeedbackScreen
import com.rubleuskia.foreignlanguagelearner.ui.importing.ImportWizardScreen
import com.rubleuskia.foreignlanguagelearner.ui.importing.LegacyImportScreen
import com.rubleuskia.foreignlanguagelearner.ui.library.LibraryScreen
import com.rubleuskia.foreignlanguagelearner.ui.library.LibraryTopBarActions
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingGuideScreen
import com.rubleuskia.foreignlanguagelearner.ui.practice.LearningSessionScreen
import com.rubleuskia.foreignlanguagelearner.ui.practice.ListeningPracticeScreen
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumScreen
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumViewModel
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderScreen
import com.rubleuskia.foreignlanguagelearner.ui.settings.SettingsScreen
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpScreen
import com.rubleuskia.foreignlanguagelearner.ui.youtube.YouTubeImportScreen
import com.rubleuskia.foreignlanguagelearner.ui.youtube.YouTubeIncomingLinkViewModel
import com.rubleuskia.foreignlanguagelearner.ui.youtube.YouTubeReaderScreen
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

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

    /** The account page reached from the account row of Settings. */
    @Serializable
    data object Account

    /** The used free limits and the subscription, reached from Settings. */
    @Serializable
    data object Premium

    /** "Send feedback": the message form and the answers, reached from Settings. */
    @Serializable
    data object Feedback

    /** "Quick guide", the onboarding page reached from "Help and tutorial" in Settings. */
    @Serializable
    data object QuickGuide

    @Serializable
    data class BookDetail(val itemID: String)

    @Serializable
    data class BookFiles(val itemID: String)

    /** `featured` lists Mały Książę first with the tour caption (the empty-library entry). */
    @Serializable
    data class BuiltinLibrary(val featured: Boolean = false)

    /** The book wizard: a new book, or a resource update of [itemID] with [action]. */
    @Serializable
    data class ImportWizard(val itemID: String? = null, val action: String? = null)

    @Serializable
    data object LegacyImport

    /** The catalog pages: a genre shelf, a book with its import state, and the import queue. */
    @Serializable
    data class CatalogGenre(val id: String)

    @Serializable
    data class CatalogBook(val id: String)

    @Serializable
    data object CatalogRequests

    /** The cloud alignment wizard and one request of its list (opened from the library's menu). */
    @Serializable
    data object CloudAlignment

    @Serializable
    data class CloudAlignmentJob(val id: String)

    /** Phase 3 replaces this with the reader; until then the destination shows the book title. */
    @Serializable
    data class Reader(val itemID: String)

    /** The phrase page of a dictionary entry. */
    @Serializable
    data class DictionaryEntry(val entryID: String)

    /** The audio boundary editor of an entry; [mode] is a `PhraseAudioMode` name. */
    @Serializable
    data class PhraseAudioEditor(val entryID: String, val mode: String)

    /** The practice round; [resume] continues the unfinished round. */
    @Serializable
    data class Practice(val resume: Boolean = false)

    /** Listening practice. */
    @Serializable
    data object Listening

    /** The YouTube import: a shared or pasted [url], or the subtitle replacement of [replacingItemID]. */
    @Serializable
    data class YouTubeImport(val url: String? = null, val replacingItemID: String? = null)

    /** The YouTube reader: the iframe player over the item's captured transcript. */
    @Serializable
    data class YouTubeReader(val itemID: String)

    /**
     * "How to get translations" (`TranslationHelpView` on iOS): reached from the reader's toast and sheets, and
     * open to the dictionary card and a practice round for a phrase without a translation.
     */
    @Serializable
    data object TranslationHelp

    /** `ReaderView.swift`: a captured video opens the YouTube reader, every other item the book reader. */
    fun reader(item: LearningItemEntity): Any =
        if (item.youtubeVideoID != null) YouTubeReader(item.id.toString()) else Reader(item.id.toString())
}

/** The screens that are not tabs: their titles and whether a back arrow replaces the tab bar's context. */
private data class ScreenChrome(@StringRes val title: Int, val isTab: Boolean = false)

/** Titles of the pushed screens; a route outside the table is a reader screen. */
private val screenTitles: Map<KClass<*>, Int> = mapOf(
    Route.Settings::class to R.string.settings,
    Route.Account::class to R.string.account,
    Route.Premium::class to R.string.premium_and_free_books,
    Route.Feedback::class to R.string.send_feedback,
    Route.QuickGuide::class to R.string.quick_guide,
    Route.BookDetail::class to R.string.about_book,
    Route.BookFiles::class to R.string.book_files,
    Route.BuiltinLibrary::class to R.string.built_in_library,
    Route.ImportWizard::class to R.string.add_book,
    Route.LegacyImport::class to R.string.add_material,
    Route.DictionaryEntry::class to R.string.phrase,
    Route.PhraseAudioEditor::class to R.string.edit_audio,
    Route.Practice::class to R.string.repeat_phrases,
    Route.Listening::class to R.string.listening_practice,
    Route.YouTubeImport::class to R.string.import_youtube,
    Route.CatalogGenre::class to R.string.catalog,
    Route.CatalogBook::class to R.string.catalog,
    Route.CatalogRequests::class to R.string.import_requests,
    Route.CloudAlignment::class to R.string.cloud_alignment,
    Route.CloudAlignmentJob::class to R.string.cloud_alignment,
    Route.TranslationHelp::class to R.string.how_to_get_translations,
)

/**
 * Screens pushed over the tabs on iOS with the tab bar hidden: the reader, a practice round, listening practice
 * and the YouTube import. The bar (or rail) would only take space from the text and the cards.
 */
private val immersiveRoutes = listOf(
    Route.Reader::class,
    Route.YouTubeReader::class,
    Route.Practice::class,
    Route.Listening::class,
    Route.YouTubeImport::class,
)

private fun chrome(currentTab: MainTab?, destination: NavDestination?): ScreenChrome = when {
    currentTab != null -> ScreenChrome(currentTab.title, isTab = true)
    destination == null -> ScreenChrome(R.string.library, isTab = true)
    else -> ScreenChrome(screenTitles.entries.firstOrNull { destination.hasRoute(it.key) }?.value ?: R.string.book)
}

/** A shared video takes the place of the one an open import shows: that screen reads its link only once. */
internal fun NavController.openYouTubeImport(url: String) =
    navigate(Route.YouTubeImport(url = url)) { popUpTo<Route.YouTubeImport> { inclusive = true } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppShell() {
    // A closed sign-in tab cancels the sign-in; a completed profile switch rebuilds the activity on the new profile.
    val accountViewModel: AccountViewModel = hiltViewModel()
    val account by accountViewModel.account.state.collectAsStateWithLifecycle()
    AccountHost(accountViewModel.account, account.profileGeneration)
    // Purchases the backend may have missed: at launch, after a change of account and on every return to the app.
    val premium: PremiumViewModel = hiltViewModel()
    LifecycleResumeEffect(premium) {
        premium.recover()
        onPauseOrDispose { }
    }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val currentTab = MainTab.entries.firstOrNull { tab -> destination?.hasRoute(tab.route::class) == true }
    val chrome = chrome(currentTab, destination)
    // The wizards and the reader draw their own top bars (the reader's carries the chapter button and the "Aa" menu).
    val inWizard = destination?.hasRoute(Route.ImportWizard::class) == true ||
        destination?.hasRoute(Route.LegacyImport::class) == true ||
        destination?.hasRoute(Route.Reader::class) == true ||
        destination?.hasRoute(Route.YouTubeReader::class) == true
    val immersive = immersiveRoutes.any { destination?.hasRoute(it) == true }
    // A YouTube link shared to the app opens the import screen on it (plan 4.2).
    val incomingLinks = hiltViewModel<YouTubeIncomingLinkViewModel>().links
    val incomingLink by incomingLinks.pending.collectAsStateWithLifecycle()
    LaunchedEffect(incomingLink) {
        val url = incomingLink ?: return@LaunchedEffect
        incomingLinks.clear()
        navController.openYouTubeImport(url)
    }

    NavigationSuiteScaffold(
        layoutType = if (immersive) {
            NavigationSuiteType.None
        } else {
            NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfo())
        },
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
                    label = { FittingText(stringResource(tab.title)) },
                    modifier = Modifier.testTag("tab.${tab.name.lowercase()}"),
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
                // The wizard draws its own bar: Cancel, Back and Done belong to its steps.
                if (!inWizard) {
                    TopAppBar(
                        title = { Text(stringResource(chrome.title), style = MaterialTheme.typography.titleLarge) },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                        navigationIcon = {
                            if (!chrome.isTab) {
                                IconButton(
                                    onClick = { navController.popBackStack() },
                                    modifier = Modifier.testTag("nav.back"),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.back),
                                    )
                                }
                            }
                        },
                        actions = {
                            if (currentTab == MainTab.LIBRARY) LibraryTopBarActions(navController)
                            if (chrome.isTab) {
                                IconButton(
                                    onClick = { navController.navigate(Route.Settings) { launchSingleTop = true } },
                                    modifier = Modifier.testTag("library.settings"),
                                ) {
                                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                                }
                            }
                        },
                    )
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = Route.Library,
                modifier = Modifier.padding(padding),
            ) {
                composable<Route.Library> { LibraryScreen(navController) }
                composable<Route.Dictionary> { DictionaryScreen(navController) }
                composable<Route.Catalog> { CatalogScreen(navController) }
                composable<Route.Activity> { ActivityScreen() }
                composable<Route.Settings> { SettingsScreen(navController) }
                composable<Route.Account> { AccountScreen() }
                composable<Route.Premium> { PremiumScreen() }
                composable<Route.Feedback> { FeedbackScreen() }
                composable<Route.QuickGuide> { OnboardingGuideScreen() }
                composable<Route.BookDetail> { BookDetailScreen(navController, it.toRoute<Route.BookDetail>().itemID) }
                composable<Route.BookFiles> { BookFilesScreen() }
                composable<Route.BuiltinLibrary> { BuiltinLibraryScreen(navController) }
                composable<Route.ImportWizard> { ImportWizardScreen(navController) }
                composable<Route.LegacyImport> { LegacyImportScreen(navController) }
                composable<Route.DictionaryEntry> { DictionaryEntryScreen(navController) }
                composable<Route.PhraseAudioEditor> { PhraseAudioEditorScreen(navController) }
                composable<Route.Practice> { LearningSessionScreen(navController) }
                composable<Route.Listening> { ListeningPracticeScreen(navController) }
                composable<Route.Reader> { ReaderScreen(navController) }
                composable<Route.YouTubeImport> { YouTubeImportScreen(navController) }
                composable<Route.YouTubeReader> { YouTubeReaderScreen(navController) }
                composable<Route.CatalogGenre> {
                    CatalogGenreScreen(
                        navController,
                        it.toRoute<Route.CatalogGenre>().id,
                    )
                }
                composable<Route.CatalogBook> { CatalogDetailScreen(navController, it.toRoute<Route.CatalogBook>().id) }
                composable<Route.CatalogRequests> { CatalogRequestsScreen(navController) }
                composable<Route.CloudAlignment> { CloudAlignmentScreen(navController) }
                composable<Route.CloudAlignmentJob> { CloudAlignmentJobScreen(navController) }
                composable<Route.TranslationHelp> { TranslationHelpScreen(navController) }
            }
        }
    }
}
