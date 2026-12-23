package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponentBuilder
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileLibraryModule
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaInfo
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaProbe
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryRecoveryService
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.FakePurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseOutcome
import com.rubleuskia.foreignlanguagelearner.premium.TEST_ACCOUNT
import com.rubleuskia.foreignlanguagelearner.premium.testPurchase
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.importing.ImportWizardScreen
import com.rubleuskia.foreignlanguagelearner.ui.importing.ImportWizardViewModel
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import dagger.hilt.internal.GeneratedComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.inject.Provider

/**
 * The whole path of a learner who used the free own books: the import wizard stops them, they buy Premium from a
 * stand-in Google Play and the same wizard adds the book (`testBuyingPremiumLiftsTheOwnBookLimit` on iOS).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class PremiumFlowTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    /** Outside the activity rule: the wizard removes its draft from the profile when the activity is destroyed. */
    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() {
            scope.cancel()
            profiles.close()
        }
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = FakePurchaseStore()
    private val backend = FakePremiumBackend()
    private lateinit var model: PremiumModel
    private lateinit var profile: MemoryProfile
    private lateinit var profiles: ProfileScopeManager
    private lateinit var wizard: ImportWizardViewModel

    /** A profile over an in-memory database, opened the way the app opens a real one. */
    private class MemoryProfile(root: File) : ProfileComponent, ProfileEntryPoint, GeneratedComponent {
        private val modules = ProfileLibraryModule
        private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        private val paths = LibraryPaths(
            ProfileStorage(ProfileStorage.Roots(File(root, "files"), File(root, "caches"))),
            AccountProfile.GUEST_ID,
        )
        private val probe = object : MediaProbe {
            override suspend fun probe(file: File): MediaInfo = error("the test book has no audio")
        }
        private val books = modules.bookImportService(paths, probe)
        private val words = modules.vocabularyStore(database, paths, modules.vocabularyIndex(paths))

        override fun profile(): AccountProfile = AccountProfile.guest
        override fun database(): ProfileDatabase = database
        override fun settings(): ProfileSettings = error("unused")
        override fun libraryPaths(): LibraryPaths = paths
        override fun libraryRepository(): LibraryRepository =
            modules.libraryRepository(database, paths, modules.fileTransactions(paths))
        override fun recovery(): LibraryRecoveryService = error("unused")
        override fun vocabulary(): ReadingVocabularyStore = words
        override fun bookImport(): BookImportService = books
        override fun importer(): LibraryBookImporter = modules.importer(
            database,
            paths,
            books,
            modules.mediaImportService(paths, probe),
            modules.resourceUpdates(database, paths),
        )
        override fun backup(): LibraryBackupService = error("unused")
    }

    @Before
    fun setUp() {
        model = PremiumModel(store, backend, scope)
        profile = MemoryProfile(folder.root)
        profiles = ProfileScopeManager(
            Provider {
                object : ProfileComponentBuilder {
                    override fun profile(profile: AccountProfile) = this
                    override fun scope(scope: CoroutineScope) = this
                    override fun build(): ProfileComponent = profile
                }
            },
        )
        profiles.open(AccountProfile.guest)
    }

    private fun await(tag: String) =
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun books() = runBlocking { profile.database().learningItems().all() }

    private fun showWizard() = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(navController, startDestination = Route.ImportWizard()) {
                composable<Route.ImportWizard> {
                    wizard = viewModel(
                        factory = viewModelFactory {
                            initializer {
                                ImportWizardViewModel(
                                    createSavedStateHandle(),
                                    ProfileServices(profiles),
                                    PersonalBookGate(backend),
                                )
                            }
                        },
                    )
                    ImportWizardScreen(navController, wizard) { limit, dismiss -> LimitSheet(limit, dismiss) }
                }
            }
        }
    }

    /** `LibraryLimitSheet` with the stand-ins instead of the Hilt view model. */
    @Composable
    private fun LimitSheet(limit: LibraryLimit?, dismiss: () -> Unit) {
        if (limit == null) return
        LibraryLimitSheet(dismiss) {
            val state by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { model.load() }
            val activity = checkNotNull(LocalActivity.current)
            PremiumContent(state, limit, PremiumActions({ model.buy(activity, it) }, model::restore, model::retry, {}))
        }
    }

    private fun chooseAndCommit() {
        val text = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota. Kot ma Alę.") }
        wizard.pickText(compose.activity.contentResolver, Uri.fromFile(text))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.commit")
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.canCommit }
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
    }

    @Test
    fun buyingPremiumLiftsTheOwnBookLimit() {
        store.outcome = Result.success(PurchaseOutcome.Bought(listOf(testPurchase("token"))))
        showWizard()
        await("premium.limit")
        compose.onNodeWithTag("premium.limit").assertExists()
        await("premium.buy.yearly")
        compose.onNodeWithTag("premium.buy.monthly").assertExists()
        compose.onNodeWithText("$39.99", substring = true).assertExists()
        compose.onNodeWithTag("premium.buy.yearly").performScrollTo().performClick()
        await("premium.active")
        compose.onNodeWithTag("premium.limit").assertDoesNotExist()
        compose.onNodeWithTag("premium.buy.yearly").assertDoesNotExist()
        assertEquals(listOf(TEST_ACCOUNT), store.boughtFor)
        compose.onNodeWithTag("premium.done").performClick()
        chooseAndCommit()
        await("import.open-book")
        assertEquals(listOf("Lalka"), books().map { it.title })
        assertEquals(1, backend.claimed.size)
    }

    @Test
    fun withoutPremiumTheBookIsNotAdded() {
        showWizard()
        await("premium.buy.yearly")
        // Google's sheet is closed without paying.
        compose.onNodeWithTag("premium.buy.yearly").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("premium.active").assertDoesNotExist()
        compose.onNodeWithTag("premium.done").performClick()
        chooseAndCommit()
        await("premium.limit")
        assertEquals(emptyList<String>(), books().map { it.title })
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
    }
}
