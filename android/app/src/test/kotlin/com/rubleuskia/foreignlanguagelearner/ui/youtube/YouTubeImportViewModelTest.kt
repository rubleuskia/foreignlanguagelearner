package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeCoverService
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImportService
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeTranscriptUpdateService
import com.rubleuskia.foreignlanguagelearner.di.YouTubeEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.YouTubeServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/** The import view model over an in-memory profile, fed the JSON a capture would return. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class YouTubeImportViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var database: ProfileDatabase
    private lateinit var services: YouTubeServices
    private val capture = """{"id":"00000000-0000-4000-8000-000000000001","videoID":"jNQXAC9IVRw","title":"Sample",
        "language":"pl-PL","duration":19,"cues":[{"start":1.2,"end":3.36,"text":"Pierwszy"},{"start":5.3,"end":7.9,"text":"Drugi"}]}"""

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        val roots = ProfileStorage.Roots(File(folder.root, "files"), File(folder.root, "caches"))
        val paths = LibraryPaths(ProfileStorage(roots), AccountProfile.GUEST_ID)
        val entry = object : YouTubeEntryPoint {
            override fun database() = this@YouTubeImportViewModelTest.database
            override fun libraryRepository() = LibraryRepository(this@YouTubeImportViewModelTest.database, paths)
            override fun libraryPaths() = paths
            override fun imports() = YouTubeImportService(
                this@YouTubeImportViewModelTest.database,
                paths,
                YouTubeCoverService { YouTubeCoverService.Download(404, null) },
            )
            override fun transcriptUpdates() = YouTubeTranscriptUpdateService(this@YouTubeImportViewModelTest.database)
        }
        services = object : YouTubeServices {
            override val entry = entry
        }
    }

    @After fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    private fun viewModel(route: Route.YouTubeImport = Route.YouTubeImport()): YouTubeImportViewModel {
        val handle = SavedStateHandle(mapOf("url" to route.url, "replacingItemID" to route.replacingItemID))
        return YouTubeImportViewModel(handle, services)
    }

    @Test fun onlyValidLinksOpenTheBrowser() {
        val model = viewModel()
        model.setLink("https://example.com/watch?v=jNQXAC9IVRw")
        model.open()
        assertEquals("Enter a valid HTTPS YouTube video link.", model.state.value.error)
        assertEquals(YouTubeImportStage.Link, model.state.value.stage)
        model.setLink("https://youtu.be/jNQXAC9IVRw")
        model.open()
        assertNull(model.state.value.error)
        assertEquals(YouTubeImportStage.Browser("jNQXAC9IVRw"), model.state.value.stage)
        model.browse()
        assertEquals(YouTubeImportStage.Browser(null), model.state.value.stage)
    }

    @Test fun aSharedLinkOpensTheBrowserOnItsVideo() {
        val model = viewModel(Route.YouTubeImport(url = "https://www.youtube.com/watch?v=jNQXAC9IVRw"))
        assertEquals(YouTubeImportStage.Browser("jNQXAC9IVRw"), model.state.value.stage)
    }

    @Test fun aCaptureIsReviewedAndSavedAsAYouTubeItem() = runBlocking {
        val model = viewModel()
        model.browse()
        model.captureStarted()
        assertTrue(model.state.value.busy)
        model.captureFinished(capture)
        val reviewed = model.state.value
        assertFalse(reviewed.busy)
        assertEquals("pl", reviewed.language)
        assertEquals("Sample", reviewed.payload?.title)
        assertEquals(2, reviewed.payload?.cues?.size)
        assertTrue(reviewed.canSave)
        model.save()
        withTimeout(5_000) { model.state.first { it.done } }
        val item = database.learningItems().get(UUID.fromString("00000000-0000-4000-8000-000000000001"))!!
        assertEquals("youtube", item.mediaKind)
        assertEquals("pl", item.sourceLanguageCode)
        assertEquals("jNQXAC9IVRw", item.youtubeVideoID)
        assertEquals(
            listOf(TranscriptSegment(1.2, 3.36, "Pierwszy"), TranscriptSegment(5.3, 7.9, "Drugi")),
            item.segments,
        )
    }

    @Test fun scriptErrorsAndUnsupportedLanguagesAreShown() {
        val model = viewModel()
        model.browse()
        model.captureFinished("""{"error":"No timed subtitles were found. Enable subtitles and try again."}""")
        assertEquals("No timed subtitles were found. Enable subtitles and try again.", model.state.value.error)
        assertEquals(YouTubeImportStage.Browser(null), model.state.value.stage)
        model.captureFinished(capture.replace("pl-PL", "ja"))
        assertEquals(
            "This subtitle language is not supported. Choose another subtitle language in YouTube.",
            model.state.value.error,
        )
        assertFalse(model.state.value.canSave)
        model.chooseDifferent()
        assertEquals(YouTubeImportStage.Browser("jNQXAC9IVRw"), model.state.value.stage)
        assertNull(model.state.value.error)
    }

    @Test fun replacementOpensTheOriginalVideoAndRefusesAnotherOne() = runBlocking {
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Video",
            mediaKind = "youtube",
            mediaFilename = "",
            transcriptFilename = "",
            duration = 19.0,
            segments = listOf(TranscriptSegment(0.0, 10.0, "Polski")),
            sourceLanguageCode = "pl",
            youtubeVideoID = "lmaZWix9h6M",
            resourceRevision = "R1",
        )
        database.learningItems().upsert(item)
        val model = viewModel(Route.YouTubeImport(replacingItemID = item.id.toString()))
        withTimeout(5_000) { model.state.first { it.stage == YouTubeImportStage.Browser("lmaZWix9h6M") } }
        model.captureFinished(capture)
        model.save()
        withTimeout(5_000) { model.state.first { it.error != null } }
        assertEquals("Open the original YouTube video to replace its subtitles.", model.state.value.error)
        assertFalse(model.state.value.done)
        model.captureFinished(capture.replace("jNQXAC9IVRw", "lmaZWix9h6M"))
        model.save()
        withTimeout(5_000) { model.state.first { it.done } }
        val updated = database.learningItems().get(item.id)!!
        assertEquals("Pierwszy", updated.segments.first().text)
        assertTrue(updated.resourceRevision != "R1")
    }
}
