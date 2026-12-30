package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    private lateinit var navController: NavHostController

    private fun showWizard(start: Any = Route.ImportWizard()) = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            navController = rememberNavController()
            NavHost(navController, startDestination = start) {
                composable<Route.Library> {}
                composable<Route.BookDetail> {}
                composable<Route.Reader> {}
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
                    ImportWizardScreen(navController, wizard) { _, _ -> }
                }
            }
        }
    }

    private fun await(tag: String) =
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    /** The word count of the text is over; asked through the semantics tree, so Robolectric's main looper idles. */
    private fun awaitCommit() = compose.waitUntil(TIMEOUT_MILLIS) {
        compose.onAllNodes(hasTestTag("import.commit") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    /** Chooses a TXT and checks it from the bottom of step 1, as a learner who scrolled to the button does. */
    private fun chooseAndCheck(name: String = "Lalka.txt") {
        val text = folder.newFile(name).apply { writeText("Ala ma kota. Kot ma Alę.") }
        wizard.pickText(compose.activity.contentResolver, Uri.fromFile(text))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.commit")
        awaitCommit()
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

    /** The second tap took the page of the first one away and opened it anew. */
    @Test
    fun aDoubleTapOnOpenBookOpensItOnce() = doubleTapOpensItOnce("import.open-book")

    @Test
    fun aDoubleTapOnStartReadingOpensItOnce() = doubleTapOpensItOnce("import.start-reading")

    private fun doubleTapOpensItOnce(button: String) {
        showWizard(start = Route.Library)
        compose.runOnUiThread { navController.navigate(Route.ImportWizard()) }
        await("import.check")
        chooseAndCheck()
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await(button)
        val opened = mutableListOf<NavDestination>()
        compose.runOnUiThread {
            navController.addOnDestinationChangedListener { _, page, _ -> if (!page.hasRoute<Route.Library>()) opened += page }
            opened.clear()
        }
        compose.onNodeWithTag(button).performScrollTo().performTouchInput {
            click()
            advanceEventTime(DOUBLE_TAP_PAUSE)
            click()
        }
        compose.waitForIdle()
        val pages = navController.currentBackStack.value.map { it.destination }.filter { it !is NavGraph }
        assertEquals("$pages", 2, pages.size)
        assertEquals("$opened", 1, opened.size)
        assertTrue("$pages", pages.first().hasRoute<Route.Library>())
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
        val book = textBook()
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

    /** R3-AND1-12: a book without audio has nothing to replace. */
    @Test
    fun addingTheFirstAudioDoesNotSpeakOfAReplacement() {
        val book = textBook()
        showWizard(Route.ImportWizard(itemID = book.id.toString(), action = "audio"))
        await("import.check")
        val warning = compose.activity.getString(R.string.this_replaces_the_entire_audio_track_set_book_text_and)
        compose.onNodeWithText(warning).assertDoesNotExist()
        val audio = folder.newFile("one.mp3").apply { writeBytes(ByteArray(AUDIO_BYTES) { 1 }) }
        wizard.pickAudio(compose.activity.contentResolver, Uri.fromFile(audio))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.commit")
        compose.onNodeWithText("Replace and save").assertDoesNotExist()
        compose.onNodeWithText("Save changes").assertExists()
    }

    @Test
    fun aFailedSaveKeepsTheReviewedBookAndCanBeRepeated() {
        showWizard()
        await("import.check")
        chooseAndCheck()
        review(title = "Moja Lalka", language = "it")
        val database = profile.database().openHelper.writableDatabase
        database.execSQL("CREATE TRIGGER refuse BEFORE INSERT ON learning_items BEGIN SELECT RAISE(ABORT, 'disk'); END")
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await("import.error")
        // The button stands above the message: without scrolling to it the failure looks like a dead button.
        compose.onNodeWithTag("import.check-again").assertIsDisplayed()
        compose.onNodeWithTag("import.commit").assertIsEnabled()
        database.execSQL("DROP TRIGGER refuse")
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { compose.hasError() || wizard.state.value.step == WizardStep.DONE }
        val added = checkNotNull(wizard.state.value.result) { wizard.state.value.error.toString() }
        assertEquals("Moja Lalka", added.title)
        assertEquals("it", added.sourceLanguageCode)
    }

    @Test
    fun checkingTheFilesAgainKeepsTheTitleAndTheLanguage() {
        showWizard()
        await("import.check")
        chooseAndCheck()
        review(title = "Moja Lalka", language = "it")
        compose.onNodeWithTag("import.back").performClick()
        await("import.check")
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.commit")
        assertEquals("Moja Lalka", wizard.state.value.title)
        assertEquals("it", wizard.state.value.language)
    }

    @Test
    fun aTitleTakenFromTheFileFollowsAnotherFile() {
        showWizard()
        await("import.check")
        chooseAndCheck()
        assertEquals("Lalka", wizard.state.value.title)
        compose.onNodeWithTag("import.back").performClick()
        await("import.check")
        chooseAndCheck("Potop.txt")
        assertEquals("Potop", wizard.state.value.title)
    }

    @Test
    fun anotherSourceStartsWithoutTheFilesOfThePreviousOne() {
        showWizard()
        await("import.check")
        wizard.pickText(compose.activity.contentResolver, Uri.fromFile(folder.newFile("Lalka.txt")))
        compose.onNodeWithTag("import.source.audio").performClick()
        compose.waitForIdle()
        assertEquals(null, wizard.state.value.text)
        assertEquals(false, wizard.state.value.canCheck)
        compose.onNodeWithTag("import.source.text").performClick()
        compose.waitForIdle()
        assertEquals(null, wizard.state.value.text)
        compose.onNodeWithText("Lalka.txt").assertDoesNotExist()
    }

    @Test
    fun aNewBookStartsFromTextOrAudioAndNeverFromAnArchive() {
        showWizard()
        await("import.check")
        compose.onNodeWithTag("import.source.text").assertExists()
        compose.onNodeWithTag("import.source.audio").assertExists()
        compose.onNodeWithTag("import.source.tracks").assertDoesNotExist()
        compose.onNodeWithTag("import.source.package").assertDoesNotExist()
        compose.onNodeWithText("ZIP", substring = true).assertDoesNotExist()
    }

    @Test
    fun theLanguageOfTheLastAddedBookIsOfferedForTheNextOne() {
        val key = stringPreferencesKey(SourceLanguage.IMPORT_KEY)
        runBlocking { profile.settings().store.edit { it[key] = "fr" } }
        showWizard()
        await("import.check")
        chooseAndCheck()
        assertEquals("fr", wizard.state.value.language)
        review(title = "Lalka", language = "it")
        assertEquals("fr", runBlocking { profile.settings().store.data.first()[key] })
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { compose.hasError() || wizard.state.value.step == WizardStep.DONE }
        assertEquals("it", runBlocking { profile.settings().store.data.first()[key] })
    }

    @Test
    fun synchronizationRefusesAnArchiveWithoutAManifestAndDropsItsFiles() {
        val book = textBook()
        showWizard(Route.ImportWizard(itemID = book.id.toString(), action = "synchronization"))
        await("import.source.package")
        val archive = folder.newFile("tracks.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("one.mp3"))
            zip.write(ByteArray(AUDIO_BYTES) { 1 })
            zip.closeEntry()
        }
        wizard.pickArchive(compose.activity.contentResolver, Uri.fromFile(archive))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        await("import.error")
        compose.onNodeWithText(
            "Synchronization requires a complete package with a manifest, text and audio.",
        ).assertExists()
        assertEquals(WizardStep.CHOOSE, wizard.state.value.step)
        assertEquals(emptyList<File>(), profile.paths.importStaging.listFiles().orEmpty().toList())
    }

    @Test
    fun openingAnUpdatedBookReturnsToThePageTheUpdateStartedFrom() {
        val book = textBook()
        val page = Route.BookDetail(book.id.toString())
        showWizard(start = Route.Library)
        compose.runOnUiThread {
            navController.navigate(page)
            navController.navigate(Route.ImportWizard(itemID = book.id.toString(), action = "text"))
        }
        await("import.check")
        chooseAndCheck()
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        await("import.replace")
        compose.onNodeWithTag("import.replace.confirm").performClick()
        await("import.open-book")
        compose.onNodeWithTag("import.open-book").performClick()
        compose.waitForIdle()
        assertEquals(page, navController.currentBackStackEntry?.toRoute<Route.BookDetail>())
        assertTrue(navController.previousBackStackEntry?.destination?.hasRoute<Route.Library>() == true)
    }

    private fun AndroidComposeTestRule<*, *>.hasError() =
        onAllNodes(hasTestTag("import.error")).fetchSemanticsNodes().isNotEmpty()

    private fun review(title: String, language: String) {
        compose.runOnUiThread {
            wizard.setTitle(title)
            wizard.setLanguage(language)
        }
        awaitCommit()
    }

    private fun textBook(): LearningItemEntity {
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
        return book
    }

    @Test
    fun aPackageShowsItsTracksInItsOwnOrder() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                TracksSection(ImportWizardUiState(step = WizardStep.REVIEW, preview = preview()))
            }
        }
        compose.onNodeWithText("1. one").assertExists()
        compose.onNodeWithText("2. two").assertExists()
    }

    private fun preview() = BookImportService.Preview(
        id = UUID.randomUUID(),
        itemID = UUID.randomUUID(),
        title = "Book",
        sourceLanguage = "pl",
        tracks = listOf("one", "two").map {
            BookImportService.PreviewTrack(it, it, "$it.m4a", "$it.m4a", null, 10.0, TrackAlignmentStatus.UNTIMED)
        },
        transcriptCandidates = emptyList(),
        selectedTranscript = null,
        isManifestPackage = true,
        ignoredFileCount = 0,
    )
}

private const val AUDIO_BYTES = 2048
private const val TIMEOUT_MILLIS = 15_000L
private const val DOUBLE_TAP_PAUSE = 60L
