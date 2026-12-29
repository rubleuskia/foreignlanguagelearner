package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.FakePurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseOutcome
import com.rubleuskia.foreignlanguagelearner.premium.TEST_ACCOUNT
import com.rubleuskia.foreignlanguagelearner.premium.testPurchase
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.importing.ImportWizardScreen
import com.rubleuskia.foreignlanguagelearner.ui.importing.ImportWizardViewModel
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * The whole path of a learner without Premium: the import wizard stops them, they buy Premium from a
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

    @Before
    fun setUp() {
        model = PremiumModel(store, backend, scope)
        profile = MemoryProfile(folder.root)
        profiles = profile.open()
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
                                    PersonalBookGate(backend, backend),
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
            val actions = PremiumActions({ model.buy(activity, it) }, {}, model::restore, model::retry, {})
            PremiumContent(state, limit, actions)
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
        compose.onNodeWithText("$39.99 a year").assertExists()
        compose.onNodeWithTag("premium.buy.yearly").performScrollTo().performClick()
        await("premium.active")
        compose.onNodeWithTag("premium.limit").assertDoesNotExist()
        compose.onNodeWithTag("premium.buy.yearly").assertDoesNotExist()
        assertEquals(listOf(TEST_ACCOUNT), store.boughtFor)
        compose.onNodeWithTag("premium.done").performClick()
        chooseAndCommit()
        await("import.open-book")
        assertEquals(listOf("Lalka"), books().map { it.title })
    }

    /** The page is closed without a purchase: choosing a file shows it again instead of the file picker. */
    @Test
    fun aBookWithoutPremiumDoesNotLetFilesBeChosen() {
        showWizard()
        await("premium.limit")
        compose.onNodeWithTag("premium.done").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.limit == null }
        compose.onNodeWithTag("import.pick.text").performScrollTo().performClick()
        await("premium.limit")
        backend.premium = true
        compose.onNodeWithTag("premium.done").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.limit == null }
        compose.waitForIdle()
        assertTrue(wizard.mayChooseFiles())
    }

    /** The page is closed without a purchase: choosing a file shows it again instead of the file picker. */
    @Test
    fun aBookWithoutAPlaceDoesNotLetFilesBeChosen() {
        showWizard()
        await("premium.limit")
        compose.onNodeWithTag("premium.done").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.limit == null }
        compose.onNodeWithTag("import.pick.text").performScrollTo().performClick()
        await("premium.limit")
        backend.premium = true
        compose.onNodeWithTag("premium.done").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.limit == null }
        compose.waitForIdle()
        assertTrue(wizard.mayChooseFiles())
    }

    /** LIVE-06: the first answer after a pause takes seconds, and the page looked complete without the limits. */
    @Test
    fun theLimitsAreLoadingUntilTheBackendAnswers() {
        val answer = CompletableDeferred<Unit>()
        val slow = object : PremiumBackend by backend {
            override suspend fun allowance(): LibraryAllowance? {
                answer.await()
                return backend.allowance()
            }
        }
        model = PremiumModel(store, slow, scope)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                val state by model.state.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { model.load() }
                PremiumContent(state, limit = null, PremiumActions({}, {}, {}, {}, {}))
            }
        }
        await("premium.loading")
        compose.onNodeWithText("Loading…").assertIsDisplayed()
        compose.onNodeWithText("Free limits used").assertDoesNotExist()

        answer.complete(Unit)
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasText("Free limits used")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("premium.loading").assertDoesNotExist()
    }

    /** The cloud alignment stops a learner without Premium with this page: the reason, the offer and no free synchronization. */
    @Test
    fun synchronizingOwnFilesIsOfferedWithPremium() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { LimitSheet(LibraryLimit.PREMIUM_REQUIRED) {} }
        }
        await("premium.buy.yearly")
        compose.onNodeWithTag(
            "premium.limit",
        ).assertTextEquals("Synchronizing your own audio and text is part of Premium.")
        compose.onNodeWithText(
            "The whole catalog, any number of own books and 20 hours of audio synchronization a month.",
        )
            .assertExists()
        compose.onNodeWithText("5000 contextual translations, explanations and questions a month.").assertExists()
        compose.onNodeWithText("Own books with audio and text are synchronized for you.").assertDoesNotExist()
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
