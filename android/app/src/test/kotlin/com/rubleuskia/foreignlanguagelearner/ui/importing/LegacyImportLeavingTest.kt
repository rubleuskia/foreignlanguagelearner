package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CompletableDeferred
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

/** "Add material" while it imports: like the iOS sheet, it can be neither left nor changed until the import is over. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w411dp-h891dp")
class LegacyImportLeavingTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() = profiles.close()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The files are chosen: the next question about Premium is the one before the book enters the library. */
    @Volatile private var chosen = false

    @Volatile private var claiming = false
    private val claimed = CompletableDeferred<Unit>()
    private val fake = FakePremiumBackend().apply { premium = true }
    private val backend = object : PremiumBackend by fake {
        override suspend fun allowance(): LibraryAllowance? {
            if (chosen) {
                claiming = true
                claimed.await()
            }
            return fake.allowance()
        }
    }
    private lateinit var profile: MemoryProfile
    private lateinit var next: MemoryProfile
    private lateinit var profiles: ProfileScopeManager
    private lateinit var importer: LegacyImportViewModel

    @Before
    fun setUp() {
        profile = MemoryProfile(folder.newFolder("guest"))
        next = MemoryProfile(folder.newFolder("next"))
        profiles = profile.open(next)
        lateinit var controller: NavHostController
        compose.setContent {
            controller = rememberNavController()
            ForeignLanguageLearnerTheme(darkTheme = false) {
                NavHost(controller, startDestination = Route.Library) {
                    composable<Route.Library> { Text("library") }
                    composable<Route.BookDetail> { Text("book") }
                    composable<Route.LegacyImport> {
                        importer = viewModel { LegacyImportViewModel(ProfileServices(profiles), PersonalBookGate(backend, fake)) }
                        LegacyImportScreen(controller, importer)
                    }
                }
            }
        }
        compose.runOnUiThread { controller.navigate(Route.LegacyImport) }
        await("the page") { shows(hasTestTag("import.media")) }
        importer.pickMedia(compose.activity.contentResolver, Uri.fromFile(file("voice.mp3", "sound")))
        importer.pickTranscript(compose.activity.contentResolver, Uri.fromFile(file("text.txt", "Ala ma kota.")))
        await("the words") { shows(hasTestTag("import.commit") and isEnabled()) }
        chosen = true
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await("the import") { claiming }
    }

    private fun file(name: String, text: String): File = folder.newFile(name).apply { writeText(text) }

    private fun shows(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun await(what: String, condition: () -> Boolean) = compose.waitUntil(what, TIMEOUT_MILLIS) {
        // The view model works on the main thread, which only runs while the rule is idling.
        compose.waitForIdle()
        condition()
    }

    private fun titles(of: MemoryProfile) = runBlocking { of.database().learningItems().all().map { it.title } }

    @Test
    fun backWaitsUntilTheRecordingIsImported() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        claimed.complete(Unit)
        await("the book page") { shows(hasText("book")) }
        assertEquals(listOf("voice"), titles(profile))
    }

    @Test
    fun nothingCanBeChangedDuringTheImport() {
        for (tag in listOf("import.cancel", "import.media", "import.transcript", "import.language", "import.split")) {
            compose.onNodeWithTag(tag).assertIsNotEnabled()
        }
        // The media disappears, so the import fails and the page is the learner's again.
        File(folder.root, "voice.mp3").delete()
        claimed.complete(Unit)
        await("the error") { shows(hasTestTag("import.error")) }
        compose.onNodeWithTag("import.cancel").assertIsEnabled()
        compose.onNodeWithTag("import.media").assertIsEnabled()
    }

    @Test
    fun anImportNeverReachesTheProfileOpenedMeanwhile() {
        val asked = fake.asked
        profiles.close()
        profiles.open(AccountProfile.guest)
        claimed.complete(Unit)
        compose.waitForIdle()
        await("the claim") { fake.asked > asked }
        Thread.sleep(SETTLE_MILLIS)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), titles(next))
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L

        /** Longer than the import of two tiny files into an in-memory profile takes. */
        const val SETTLE_MILLIS = 1_000L
    }
}
