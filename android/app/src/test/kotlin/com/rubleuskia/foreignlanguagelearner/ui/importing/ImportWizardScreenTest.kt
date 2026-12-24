package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.util.UUID

/**
 * The review step of the book wizard on a real view model over an in-memory profile: Back keeps the chosen files,
 * each step scrolls on its own, a replacement asks for confirmation, the text and track sections follow iOS.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w411dp-h600dp")
class ImportWizardScreenTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    /** Outside the activity rule: the wizard removes its draft from the profile when the activity is destroyed. */
    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() = profiles.close()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakePremiumBackend().apply { premium = true }
    private lateinit var profile: MemoryProfile
    private lateinit var profiles: ProfileScopeManager
    private lateinit var wizard: ImportWizardViewModel

    @Before
    fun setUp() {
        profile = MemoryProfile(folder.root)
        profiles = profile.open()
    }

    private fun showWizard(route: Route.ImportWizard = Route.ImportWizard()) = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(navController, startDestination = route) {
                composable<Route.ImportWizard> {
                    wizard = viewModel(
                        factory = viewModelFactory {
                            initializer {
                                ImportWizardViewModel(createSavedStateHandle(), ProfileServices(profiles), PersonalBookGate(backend))
                            }
                        },
                    )
                    ImportWizardScreen(navController, wizard) { _, _ -> }
                }
            }
        }
    }

    private fun await(tag: String) =
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    /** Chooses a TXT and checks it from the bottom of step 1, as a learner who scrolled to the button does. */
    private fun chooseAndCheck() {
        val text = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota. Kot ma Alę.") }
        wizard.pickText(compose.activity.contentResolver, Uri.fromFile(text))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.commit")
        compose.waitUntil(TIMEOUT_MILLIS) { wizard.state.value.canCommit }
    }

    @Test
    fun backOnTheReviewStepKeepsTheChosenFileAndTheReviewStepOpensAtItsTop() {
        showWizard()
        await("import.check")
        chooseAndCheck()
        compose.onNodeWithTag("import.title").assertIsDisplayed()
        compose.onNodeWithTag("import.back").performClick()
        await("import.check")
        assertEquals(WizardStep.CHOOSE, wizard.state.value.step)
        assertEquals("Lalka.txt", wizard.state.value.text?.displayName)
        compose.onNodeWithText("Lalka.txt").assertExists()
        compose.onNodeWithTag("import.check").assertIsEnabled()
    }

    @Test
    fun systemBackOnTheReviewStepReturnsToTheChosenFiles() {
        showWizard()
        await("import.check")
        chooseAndCheck()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        await("import.check")
        assertEquals(WizardStep.CHOOSE, wizard.state.value.step)
        assertNotNull(wizard.state.value.text)
    }

    @Test
    fun replacingTheTextAsksForConfirmationBeforeSaving() {
        val book = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Text example",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
            segments = listOf(TranscriptSegment(text = "A new day begins.")),
            sourceLanguageCode = "en",
            readingVocabularyMigrationVersion = 1,
        )
        runBlocking {
            profile.paths.bookDirectory(book.id).mkdirs()
            File(profile.paths.bookDirectory(book.id), "text.txt").writeText("A new day begins.")
            profile.database().learningItems().upsert(book)
        }
        showWizard(Route.ImportWizard(itemID = book.id.toString(), action = "text"))
        await("import.check")
        chooseAndCheck()
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await("import.replace")
        compose.onNodeWithText("Replace existing files?").assertExists()
        compose.onNodeWithTag("import.replace.cancel").performClick()
        assertEquals(WizardStep.REVIEW, wizard.state.value.step)
        compose.onNodeWithTag("import.replace").assertDoesNotExist()
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await("import.replace")
        compose.onNodeWithTag("import.replace.confirm").performClick()
        // Wait through the semantics tree: a plain state poll never idles Robolectric's main looper, so the
        // commit's IO-to-main resumption would never run.
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasText("Book updated")).fetchSemanticsNodes().isNotEmpty() || wizard.state.value.error != null
        }
        assertEquals(null, wizard.state.value.error)
        compose.onNodeWithText("Book updated").assertExists()
    }

    @Test
    fun aSeparateTxtHidesTheArchiveCandidatesAndNamesTheText() {
        val preview = preview(manifest = false, candidates = listOf("book.txt"))
        val external = ImportSource.of(folder.newFile("story.txt"))
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                TextSection(
                    preview,
                    ImportWizardUiState(step = WizardStep.REVIEW, preview = preview, externalTranscript = external),
                    onSelectCandidate = {},
                    onPickExternal = {},
                    onAddLater = {},
                )
            }
        }
        compose.onNodeWithTag("import.text.external").assertExists()
        compose.onNodeWithText("Text: story.txt").assertExists()
        compose.onNodeWithTag("import.text.book.txt").assertDoesNotExist()
    }

    @Test
    fun archiveCandidatesAreListedWhenNoSeparateTxtIsChosen() {
        val preview = preview(manifest = false, candidates = listOf("book.txt"))
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                TextSection(
                    preview,
                    ImportWizardUiState(step = WizardStep.REVIEW, preview = preview, transcriptPath = "book.txt"),
                    onSelectCandidate = {},
                    onPickExternal = {},
                    onAddLater = {},
                )
            }
        }
        compose.onNodeWithTag("import.text.book.txt").assertExists()
        compose.onNodeWithTag("import.text.external").assertDoesNotExist()
    }

    @Test
    fun manifestPackageTracksShowNeitherTheOrderHintNorTheArrows() {
        val preview = preview(manifest = true, candidates = emptyList())
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                TracksSection(
                    preview,
                    ImportWizardUiState(step = WizardStep.REVIEW, preview = preview, orderedTracks = preview.tracks),
                    onMove = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("import.track.one").assertExists()
        compose.onNodeWithTag("import.track.one.down").assertDoesNotExist()
        compose.onNodeWithText("Check the track order", substring = true).assertDoesNotExist()
    }

    @Test
    fun rawArchiveTracksShowTheArrowHintAndTheArrows() {
        val preview = preview(manifest = false, candidates = emptyList())
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                TracksSection(
                    preview,
                    ImportWizardUiState(step = WizardStep.REVIEW, preview = preview, orderedTracks = preview.tracks),
                    onMove = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("import.track.one.down").assertExists()
        compose.onNodeWithText("Check the track order. The Move up and Move down arrows change it.").assertExists()
    }

    private fun preview(manifest: Boolean, candidates: List<String>) = BookImportService.Preview(
        id = UUID.randomUUID(),
        itemID = UUID.randomUUID(),
        title = "Book",
        sourceLanguage = "pl",
        tracks = listOf("one", "two").map {
            BookImportService.PreviewTrack(it, it, "$it.m4a", "$it.m4a", null, 10.0, TrackAlignmentStatus.UNTIMED)
        },
        transcriptCandidates = candidates,
        selectedTranscript = candidates.firstOrNull(),
        isManifestPackage = manifest,
        ignoredFileCount = 0,
    )
}

private const val TIMEOUT_MILLIS = 15_000L
