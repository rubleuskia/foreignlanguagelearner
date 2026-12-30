package com.rubleuskia.foreignlanguagelearner.ui.builtin

import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.catalog.BookActivity
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.Gate
import com.rubleuskia.foreignlanguagelearner.catalog.RecordingKeeper
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadException
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** R4-AND1-02: a free book on its way into the library belongs to the profile, not to the screen that asked for it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class BuiltinDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val compose = createComposeRule()

    private val book = LibraryBook("antek", "Antek", "pl", 100, "a")
    private val fetching = Gate()
    private val adding = Gate()
    private val keeper = RecordingKeeper()
    private var failure: Exception? = null
    private var dispatcher: CoroutineDispatcher = Dispatchers.IO
    private val profile by lazy { MemoryProfile(folder.newFolder("profile")) }
    private val profiles: ProfileScopeManager by lazy { profile.open() }
    private val downloads by lazy {
        BuiltinDownloads(
            scope = CoroutineScope(profiles.requireActive().scope.coroutineContext + dispatcher),
            fetch = { _, progress ->
                progress.report(40, 100)
                fetching.enter()
                failure?.let { throw it }
                File(folder.root, ARCHIVE).apply { writeText("zip") }
            },
            add = { _, added ->
                adding.enter()
                LearningItemEntity(
                    id = UUID.randomUUID(),
                    title = added.title,
                    mediaKind = "text",
                    mediaFilename = "",
                    transcriptFilename = "text.txt",
                    duration = 0.0,
                    builtinLibraryID = added.id,
                ).also { profile.database().learningItems().upsert(it) }
            },
            keeper = keeper,
        )
    }

    private val viewModels = mutableListOf<BuiltinLibraryViewModel>()

    /** The view models end first: their state goes on reading the database for a while after its last collector. */
    @After
    fun close() {
        val scopes = viewModels.map { it.viewModelScope.coroutineContext.job }
        scopes.forEach { it.cancel() }
        await("the view models end") { scopes.all { it.isCompleted } }
        profiles.close()
    }

    /** The list of the free shelf without a server. */
    private val service by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(CATALOG.toResponseBody())
                .build()
        }.build()
        BuiltinLibraryService(BookDownloadService(temporaryDirectory = folder.root), client)
    }

    private fun viewModel(): BuiltinLibraryViewModel = BuiltinLibraryViewModel(
        SavedStateHandle(mapOf("featured" to false)),
        ProfileServices(profiles),
        service,
        object : CatalogServices {
            override val entry = object : CatalogEntryPoint {
                override fun catalog(): CatalogModel = error("unused")
                override fun builtinDownloads() = downloads
                override fun cloudAlignment(): CloudAlignmentModel = error("unused")
                override fun cloudImporter(): CloudAlignmentImporter = error("unused")
                override fun libraryRepository(): LibraryRepository = profile.libraryRepository()
            }
        },
    ).also { viewModels += it }

    /** A screen as the navigation leaves it: its view model is cleared. */
    private fun leaveDuringTheDownload() = runBlocking {
        val store = ViewModelStore()
        val left = viewModel().also { store.put("screen", it) }
        left.download(book)
        fetching.waitUntilEntered()
        store.clear()
    }

    private fun await(what: String, condition: () -> Boolean) =
        compose.waitUntil("$what: ${downloads.state.value}", TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    /** The state as a screen collects it; its scope runs on the main thread, which the rule keeps going. */
    private fun awaitState(
        viewModel: BuiltinLibraryViewModel,
        condition: (BuiltinLibraryUiState) -> Boolean,
    ): BuiltinLibraryUiState {
        val collection = viewModel.viewModelScope.launch { viewModel.state.collect {} }
        await("the state") { condition(viewModel.state.value) }
        collection.cancel()
        return viewModel.state.value
    }

    private fun awaitIdle() = await("the download ends") { !downloads.busy }

    private fun shows(tag: String) =
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The free shelf over a stand-in library and reader. */
    private fun show(): NavHostController {
        // An effect of a composition under test runs on the thread that woke it, and navigation needs the main one.
        dispatcher = Dispatchers.Main
        lateinit var controller: NavHostController
        compose.setContent {
            controller = rememberNavController()
            ForeignLanguageLearnerTheme {
                NavHost(controller, startDestination = Route.Library) {
                    composable<Route.Library> { Text("library") }
                    composable<Route.BuiltinLibrary> {
                        BuiltinLibraryScreen(controller, androidx.lifecycle.viewmodel.compose.viewModel { viewModel() })
                    }
                    composable<Route.Reader> { Text("reader") }
                }
            }
        }
        openTheShelf(controller)
        return controller
    }

    private fun openTheShelf(controller: NavHostController) {
        compose.runOnUiThread { controller.navigate(Route.BuiltinLibrary()) }
        await("the shelf") { shows("builtin.book.antek") }
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test
    fun theBookIsAddedAfterItsScreenIsLeft() = runBlocking {
        leaveDuringTheDownload()
        val state = awaitState(viewModel()) { it.books.isNotEmpty() && it.download.selected != null }
        assertEquals("antek", state.download.selected)
        assertEquals(BookActivity.DOWNLOADING, state.download.activity)
        assertEquals(40L, state.download.progress?.received)

        fetching.release()
        adding.waitUntilEntered()
        assertEquals(BookActivity.IMPORTING, downloads.state.value.activity)
        adding.release()
        awaitIdle()

        assertEquals(listOf("antek"), profile.database().learningItems().all().map { it.builtinLibraryID })
        assertFalse(File(folder.root, ARCHIVE).exists())
        assertNull(downloads.state.value.error)
    }

    @Test
    fun aFailureWaitsForTheScreenToReturn() = runBlocking {
        failure = BookDownloadException.DownloadFailed()
        leaveDuringTheDownload()
        fetching.release()
        awaitIdle()
        val again = viewModel()
        assertEquals(
            LocalizableMessage("Could not download the book. Please try again."),
            awaitState(again) { it.error != null }.error,
        )
        again.clearError()
        assertNull(downloads.state.value.error)
    }

    @Test
    fun cancelStopsADownloadButNotAnImport() = runBlocking {
        val screen = viewModel()
        screen.download(book)
        fetching.waitUntilEntered()
        assertTrue(downloads.busy)
        assertEquals("The app is kept running with the screen off", 1, keeper.active)
        screen.cancelDownload()
        awaitIdle()
        assertEquals(0, keeper.active)
        assertNull(downloads.state.value.error)
        assertTrue(profile.database().learningItems().all().isEmpty())

        fetching.release()
        screen.download(book)
        adding.waitUntilEntered()
        screen.cancelDownload()
        assertTrue(downloads.busy)
        assertEquals(1, keeper.active)
        adding.release()
        awaitIdle()
        assertEquals(0, keeper.active)
        assertEquals(1, profile.database().learningItems().all().size)
    }

    @Test
    fun aClosingProfileEndsTheDownloadAndKeepsNoFile() = runBlocking {
        fetching.release()
        viewModel().download(book)
        adding.waitUntilEntered()
        assertTrue(File(folder.root, ARCHIVE).exists())
        profiles.close()
        assertFalse(downloads.busy)
        assertFalse(File(folder.root, ARCHIVE).exists())
    }

    @Test
    fun theScreenOnDisplayOpensTheReaderOfTheAddedBook() {
        show()
        compose.onNodeWithTag("builtin.download.antek").performClick()
        await("cancel is offered") { shows("builtin.cancel.antek") }
        fetching.release()
        adding.release()
        await("the reader") { texts("reader") == 1 }
    }

    @Test
    fun theReturningScreenShowsTheDownloadAndThenTheBook() {
        val controller = show()
        compose.onNodeWithTag("builtin.download.antek").performClick()
        await("cancel is offered") { shows("builtin.cancel.antek") }
        compose.runOnUiThread { controller.popBackStack() }
        await("the library") { texts("library") == 1 && !shows("builtin.screen") }
        openTheShelf(controller)
        await("the same download") { shows("builtin.cancel.antek") }

        compose.runOnUiThread { controller.popBackStack() }
        await("the library") { texts("library") == 1 && !shows("builtin.screen") }
        fetching.release()
        adding.release()
        awaitIdle()
        compose.waitForIdle()
        assertEquals("nobody is taken away from the library", 1, texts("library"))
        openTheShelf(controller)
        await("the book is there") { shows("builtin.open.antek") }
        assertTrue(shows("builtin.screen"))
    }

    private companion object {
        const val ARCHIVE = "antek.zip"
        const val TIMEOUT_MILLIS = 10_000L
    }
}

private const val CATALOG =
    """{"books":[{"id":"antek","title":"Antek","language":"pl","bytes":100,"sha256":"a"}]}"""
