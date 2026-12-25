package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.fixtures.FixturePremiumBackend
import com.rubleuskia.foreignlanguagelearner.fixtures.FixturePurchaseStore
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.FakePurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.RecordingPremiumBackend
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.library.LibraryShelf
import com.rubleuskia.foreignlanguagelearner.ui.library.LibraryViewModel
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The `premium-ended` fixture (`testACatalogBookClosesWhenPremiumEnds` on iOS) from the shelf to the reader's route: a catalog book that was added with Premium carries
 * a lock, opening it shows why it is closed, and buying Premium from the stand-in Google Play, or keeping the book for
 * free, opens it. The shelf, the gate at the reader's route, the limits page and the fixtures are the app's own; the
 * reader is a stand-in.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w411dp-h891dp")
class PremiumEndedFlowTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() {
            scope.cancel()
            profiles.close()
            // The fixtures are a state of the process, which other tests share.
            UiTestFixtures.end()
        }
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var profile: MemoryProfile
    private lateinit var profiles: ProfileScopeManager
    private lateinit var model: PremiumModel
    private lateinit var gate: CatalogBookGate
    private lateinit var book: LearningItemEntity
    private lateinit var navigation: NavHostController

    @Before
    fun setUp() {
        profile = MemoryProfile(folder.root)
        profiles = profile.open()
        val fixtures = arrayOf(UiTestFixtures.PROGRESSIVE_BOOKS, UiTestFixtures.PREMIUM, UiTestFixtures.PREMIUM_ENDED)
        val launch = Intent()
            .putExtra(UiTestFixtures.EXTRA_UI_TESTING, true)
            .putExtra(UiTestFixtures.EXTRA_FIXTURES, fixtures)
        runBlocking { assertTrue(UiTestFixtures.apply(launch, profile)) }
        val books = runBlocking { profile.database().learningItems().all() }
        book = books.single { it.builtinLibraryID == UiTestFixtures.PREMIUM_ENDED_BOOK }
        assertEquals("Text example", book.title)
        assertEquals(PROGRESSIVE_BOOKS, books.size)
        // The fixtures stand in for Google Play and the account backend; the real ones behind them are never asked.
        val backend = RecordingPremiumBackend(FixturePremiumBackend(FakePremiumBackend()), profiles)
        model = PremiumModel(FixturePurchaseStore(FakePurchaseStore()), backend, scope)
        gate = CatalogBookGate(backend, profiles)
    }

    private fun await(tag: String) =
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitGone(tag: String) = compose.waitUntil(TIMEOUT_MILLIS) {
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
    }

    private fun snapshot(): PremiumSnapshot? = runBlocking { profile.settings().premiumSnapshot.first() }

    private fun showLibrary() = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            val navController = rememberNavController().also { navigation = it }
            NavHost(navController, startDestination = Route.Library) {
                composable<Route.Library> {
                    val library: LibraryViewModel = viewModel(
                        factory = viewModelFactory {
                            initializer { LibraryViewModel(ProfileServices(profiles), LibraryStartup(profiles)) }
                        },
                    )
                    val state by library.state.collectAsStateWithLifecycle()
                    LibraryShelf(
                        state = state,
                        viewModel = library,
                        onOpenBook = {},
                        onResume = { navController.navigate(Route.reader(it)) },
                        onUpdate = { _, _ -> },
                        onFiles = {},
                    )
                }
                composable<Route.Reader> {
                    val close: () -> Unit = { navController.popBackStack<Route.Reader>(inclusive = true) }
                    BookGate(
                        onClose = close,
                        viewModel = viewModel(
                            factory = viewModelFactory {
                                initializer {
                                    BookGateViewModel(createSavedStateHandle(), ProfileServices(profiles), gate)
                                }
                            },
                        ),
                        sheet = { limit, catalogBook -> LimitSheet(limit, catalogBook, close) },
                    ) { Text(book.title, Modifier.testTag("reader.open")) }
                }
            }
        }
    }

    /** `LibraryLimitSheet` with the fixtures instead of the Hilt view model. */
    @Composable
    private fun LimitSheet(limit: LibraryLimit, catalogBook: String?, dismiss: () -> Unit) {
        LibraryLimitSheet(dismiss) {
            val state by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { model.load() }
            val activity = checkNotNull(LocalActivity.current)
            val actions = PremiumActions(
                buy = { model.buy(activity, it) },
                reload = {},
                restore = model::restore,
                retry = model::retry,
                manage = {},
                keepBook = catalogBook?.let { id -> { model.keepCatalogBook(id) } },
            )
            PremiumContent(state, limit, actions)
        }
    }

    private fun openTheClosedBook() {
        showLibrary()
        await("library.continue")
        // The lock is on the cover of "Continue reading" and on the book's row; the row reads it aloud.
        compose.onNodeWithTag("library.recent.locked", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("library.locked.${book.id}", useUnmergedTree = true).assertExists()
        val read = compose.onAllNodes(hasContentDescription("Needs Premium", substring = true))
        assertTrue(read.fetchSemanticsNodes().isNotEmpty())
        // The books that are the learner's own carry none.
        val locks = compose.onAllNodes(hasTestTagPrefix("library.locked."), useUnmergedTree = true)
        assertEquals(1, locks.fetchSemanticsNodes().size)
        compose.onNodeWithTag("library.continue").performClick()
        await("premium.limit")
        compose.onNodeWithTag("book.closed").assertExists()
        compose.onNodeWithTag("premium.limit")
            .assertTextEquals("This catalog book was added with Premium. Renew Premium to keep reading.")
        compose.onNodeWithTag("premium.kept").assertTextEquals("Your reading progress and words are kept.")
        compose.onNodeWithTag("reader.open").assertDoesNotExist()
    }

    @Test
    fun aBookAddedWithPremiumOpensAfterPremiumIsBoughtAgain() {
        openTheClosedBook()
        await("premium.buy.yearly")
        compose.onNodeWithTag("premium.buy.yearly").performScrollTo().performClick()
        await("reader.open")
        compose.onNodeWithTag("premium.limit").assertDoesNotExist()
        assertEquals(true, snapshot()?.premium)

        // Back on the shelf the lock is gone.
        compose.runOnUiThread { navigation.popBackStack() }
        await("library.continue")
        awaitGone("library.locked.${book.id}")
        compose.onNodeWithTag("library.recent.locked", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun keepingTheBookForFreeOpensItWithoutPremium() {
        openTheClosedBook()
        await("premium.keep")
        compose.onNodeWithTag("premium.keep").performScrollTo().performClick()
        await("reader.open")
        assertEquals(false, snapshot()?.premium)
        assertTrue(UiTestFixtures.PREMIUM_ENDED_BOOK in snapshot()!!.freeCatalogBooks)
    }

    @Test
    fun leavingTheLimitsPageLeavesTheBookClosedOnTheShelf() {
        openTheClosedBook()
        compose.onNodeWithTag("premium.done").performClick()
        await("library.continue")
        compose.onNodeWithTag("premium.limit").assertDoesNotExist()
        compose.onNodeWithTag("reader.open").assertDoesNotExist()
        compose.onNodeWithTag("library.locked.${book.id}", useUnmergedTree = true).assertExists()
        assertEquals(false, snapshot()?.premium)
    }

    private fun hasTestTagPrefix(prefix: String) = SemanticsMatcher("TestTag starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val PROGRESSIVE_BOOKS = 3
    }
}
