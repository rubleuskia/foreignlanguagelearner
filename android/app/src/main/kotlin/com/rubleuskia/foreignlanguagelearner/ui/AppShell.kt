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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.reader.FittingText
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountHost
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountScreen
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountViewModel
import com.rubleuskia.foreignlanguagelearner.ui.account.ProfileContent
import com.rubleuskia.foreignlanguagelearner.ui.activity.ActivityScreen
import com.rubleuskia.foreignlanguagelearner.ui.book.BookDetailScreen
import com.rubleuskia.foreignlanguagelearner.ui.book.BookFilesScreen
import com.rubleuskia.foreignlanguagelearner.ui.book.BookOpeningViewModel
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
import com.rubleuskia.foreignlanguagelearner.ui.premium.BookGate
import com.rubleuskia.foreignlanguagelearner.ui.premium.LocalPremiumTerms
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumScreen
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumViewModel
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderScreen
import com.rubleuskia.foreignlanguagelearner.ui.settings.SettingsScreen
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpScreen
import com.rubleuskia.foreignlanguagelearner.ui.update.ServedVersionOnly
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

    /** `featured` lists Alicja w Krainie Czarów first with the tour caption (the empty-library entry). */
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

    /** The reader of a saved YouTube video: the iframe player over the item's transcript. */
    @Serializable
    data class YouTubeReader(val itemID: String)

    /**
     * "How to get translations" (`TranslationHelpView` on iOS): reached from the reader's toast and sheets, and
     * open to the dictionary card and a practice round for a phrase without a translation.
     */
    @Serializable
    data object TranslationHelp

    /** The argument both readers carry, for what does not depend on the kind of the book. */
    const val READER_ITEM_ID = "itemID"

    /** `ReaderView.swift`: a saved video opens the YouTube reader, every other item the book reader. */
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
    Route.CatalogGenre::class to R.string.catalog,
    Route.CatalogBook::class to R.string.catalog,
    Route.CatalogRequests::class to R.string.import_requests,
    Route.CloudAlignment::class to R.string.cloud_alignment,
    Route.CloudAlignmentJob::class to R.string.cloud_alignment,
    Route.TranslationHelp::class to R.string.how_to_get_translations,
)

/**
 * Screens that cover the tabs on iOS: the reader, a practice round and listening practice, where the bar (or rail)
 * would only take space from the text and the cards, and the import wizards, sheets that are left through their own
 * buttons because they may be checking or saving files.
 */
private val immersiveRoutes = listOf(
    Route.Reader::class,
    Route.YouTubeReader::class,
    Route.Practice::class,
    Route.Listening::class,
    Route.ImportWizard::class,
    Route.LegacyImport::class,
)

private fun chrome(currentTab: MainTab?, destination: NavDestination?): ScreenChrome = when {
    currentTab != null -> ScreenChrome(currentTab.title, isTab = true)
    destination == null -> ScreenChrome(R.string.library, isTab = true)
    else -> ScreenChrome(screenTitles.entries.firstOrNull { destination.hasRoute(it.key) }?.value ?: R.string.book)
}

@Composable
fun AppShell() {
    val accountViewModel: AccountViewModel = hiltViewModel()
    AccountHost(accountViewModel.account)
    ProfileContent { ProfileShell(it) }
}

/** The tabs and pages of the open profile, built anew for every change of account. */
@Composable
private fun ProfileShell(navController: NavHostController) {
    // Purchases the backend may have missed and Premium that has ended since: at launch, after a change of account
    // and on every return to the app.
    val premium: PremiumViewModel = hiltViewModel()
    LifecycleResumeEffect(premium) {
        premium.recover()
        onPauseOrDispose { }
    }
    val terms by premium.terms.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalPremiumTerms provides terms) { ProfilePages(navController) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePages(navController: NavHostController) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val currentTab = MainTab.entries.firstOrNull { tab -> destination?.hasRoute(tab.route::class) == true }
    // A page over a tab belongs to it; read again with every new entry on top.
    val openTab = remember(backStackEntry) { if (backStackEntry == null) MainTab.LIBRARY else navController.openTab() }
    val chrome = chrome(currentTab, destination)
    // The wizards and the reader draw their own top bars (the reader's carries the chapter button and the "Aa" menu).
    val inWizard = destination?.hasRoute(Route.ImportWizard::class) == true ||
        destination?.hasRoute(Route.LegacyImport::class) == true ||
        destination?.hasRoute(Route.Reader::class) == true ||
        destination?.hasRoute(Route.YouTubeReader::class) == true
    val immersive = immersiveRoutes.any { destination?.hasRoute(it) == true }

    NavigationSuiteScaffold(
        modifier = Modifier.ignoringTheSecondTapAcrossPages(navController),
        layoutType = if (immersive) {
            NavigationSuiteType.None
        } else {
            NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfo())
        },
        navigationSuiteItems = {
            MainTab.entries.forEach { tab ->
                item(
                    selected = tab == openTab,
                    onClick = { navController.selectTab(tab) },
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
                        title = {
                            FittingText(stringResource(chrome.title), style = MaterialTheme.typography.titleLarge)
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                        navigationIcon = {
                            if (!chrome.isTab) {
                                IconButton(
                                    onClick = { navController.closePage() },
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
                                    onClick = { navController.openPage(Route.Settings) },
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
                enterTransition = { pageEnter },
                exitTransition = { pageExit },
            ) {
                composable<Route.Library> { LibraryScreen(navController) }
                composable<Route.Dictionary> { DictionaryScreen(navController) }
                composable<Route.Catalog> {
                    ServedVersionOnly { CatalogScreen(navController) }
                }
                composable<Route.Activity> { ActivityScreen() }
                composable<Route.Settings> { SettingsScreen(navController) }
                composable<Route.Account> { AccountScreen() }
                composable<Route.Premium> { PremiumScreen() }
                composable<Route.Feedback> { FeedbackScreen() }
                composable<Route.QuickGuide> { OnboardingGuideScreen() }
                composable<Route.BookDetail> { BookDetailScreen(navController, it.toRoute<Route.BookDetail>().itemID) }
                composable<Route.BookFiles> { BookFilesScreen() }
                composable<Route.BuiltinLibrary> {
                    ServedVersionOnly { BuiltinLibraryScreen(navController) }
                }
                composable<Route.ImportWizard> { ImportWizardScreen(navController) }
                composable<Route.LegacyImport> { LegacyImportScreen(navController) }
                composable<Route.DictionaryEntry> { DictionaryEntryScreen(navController) }
                composable<Route.PhraseAudioEditor> { PhraseAudioEditorScreen(navController) }
                composable<Route.Practice> { LearningSessionScreen(navController) }
                composable<Route.Listening> { ListeningPracticeScreen(navController) }
                composable<Route.Reader> {
                    BookGate(onClose = { navController.popBackStack<Route.Reader>(inclusive = true) }) {
                        hiltViewModel<BookOpeningViewModel>()
                        ReaderScreen(navController)
                    }
                }
                composable<Route.YouTubeReader> {
                    BookGate(onClose = { navController.popBackStack<Route.YouTubeReader>(inclusive = true) }) {
                        hiltViewModel<BookOpeningViewModel>()
                        YouTubeReaderScreen(navController)
                    }
                }
                composable<Route.CatalogGenre> {
                    ServedVersionOnly { CatalogGenreScreen(navController, it.toRoute<Route.CatalogGenre>().id) }
                }
                composable<Route.CatalogBook> {
                    ServedVersionOnly { CatalogDetailScreen(navController, it.toRoute<Route.CatalogBook>().id) }
                }
                composable<Route.CatalogRequests> {
                    ServedVersionOnly { CatalogRequestsScreen(navController) }
                }
                composable<Route.CloudAlignment> { CloudAlignmentScreen(navController) }
                composable<Route.CloudAlignmentJob> { CloudAlignmentJobScreen(navController) }
                composable<Route.TranslationHelp> { TranslationHelpScreen(navController) }
            }
        }
    }
}
