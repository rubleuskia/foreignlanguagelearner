package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.app.Activity
import android.content.Context
import android.webkit.WebView
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTracking
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.YouTubeEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.YouTubeServices
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.ui.reader.NoDictionary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.util.UUID

/** R3-AND2-02: the video of one visit lives in the view model, so a rotation neither moves nor starts it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class YouTubeReaderViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = ProfileDatabase.inMemory(context)
    private val itemID = UUID.randomUUID()
    private val sessions = mutableListOf<String>()
    private val store = ViewModelStore()
    private val models = mutableListOf<YouTubeReaderViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking {
            database.learningItems().upsert(
                LearningItemEntity(
                    id = itemID,
                    title = "Video",
                    mediaKind = "youtube",
                    mediaFilename = "",
                    transcriptFilename = "",
                    duration = 300.0,
                    sourceLanguageCode = "pl",
                    lastPosition = SAVED,
                    youtubeVideoID = VIDEO,
                ),
            )
        }
    }

    @After
    fun tearDown() {
        store.clear()
        // The queries under way end before the database goes.
        runBlocking { models.forEach { it.viewModelScope.coroutineContext.job.join() } }
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun aRotationShowsTheSamePlayerAndLeavesAPausedVideoAlone() = runBlocking {
        val model = viewModel()
        val player = model.player()!!
        val view = show(player)
        player.playback.receive("""{"playing":false,"time":70}""")
        rotate(model, player, view)
        assertEquals("The video stays paused", null, shadowOf(view).lastEvaluatedJavascript)
        assertEquals(70.0, player.playback.state.value.position, 0.0)
        assertEquals("reading", sessions.last())
    }

    @Test
    fun aVideoThatPlayedGoesOnAfterARotation() = runBlocking {
        val model = viewModel()
        val player = model.player()!!
        val view = show(player)
        player.playback.receive("""{"playing":true,"time":70}""")
        rotate(model, player, view)
        assertEquals("player?.playVideo()", shadowOf(view).lastEvaluatedJavascript)
        player.playback.receive("""{"playing":false,"time":71}""")
        view.evaluateJavascript("0", null)
        rotate(model, player, view)
        assertEquals("Paused since, it stays so", "0", shadowOf(view).lastEvaluatedJavascript)
    }

    @Test
    fun leavingTheScreenPausesTheVideoAndSavesItsPlace() = runBlocking {
        val model = viewModel()
        val player = model.player()!!
        val view = player.attach(context) as WebView
        player.playback.receive("""{"playing":true,"time":47}""")
        await("The video does not play") { sessions.lastOrNull() == "listening" }
        model.stopReading(returns = false)
        ShadowLooper.idleMainLooper()
        assertEquals("player?.pauseVideo()", shadowOf(view).lastEvaluatedJavascript)
        assertEquals("stop", sessions.last())
        await("The place is not saved") { database.learningItems().get(itemID)!!.lastPosition == 47.0 }
        assertFalse(shadowOf(view).wasDestroyCalled())
        store.clear()
        assertTrue(shadowOf(view).wasDestroyCalled())
    }

    /** R5-AND2-07: the sheet of "Explain" reads the speed of the phrase player, which a video does not have. */
    @Test
    fun aVideoHasNoPhrasePlayerForTheSheetOfExplain() = runBlocking {
        val selection = viewModel().selection
        assertEquals(PlaybackRate.NORMAL, selection.phraseRate.first())
        assertNull(selection.explanationAudio.first())
        selection.setPhraseRate(PlaybackRate.entries.last())
        selection.listenExplanation()
        assertEquals(PlaybackRate.NORMAL, selection.phraseRate.first())
    }

    private fun show(player: YouTubePlayer): WebView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = player.attach(activity) as WebView
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        return view
    }

    private suspend fun rotate(model: YouTubeReaderViewModel, player: YouTubePlayer, view: WebView) {
        val page = shadowOf(view).lastLoadDataWithBaseURL
        // Both the stop of the activity and the end of the composition report it, the second when YouTube has paused.
        model.stopReading(returns = true)
        val played = player.playback.state.value
        player.playback.receive("""{"playing":false,"time":${played.position}}""")
        model.stopReading(returns = true)
        player.detach()
        assertSame(player, model.player())
        model.startReading()
        assertSame("The page is not loaded again", view, show(player))
        assertSame(page, shadowOf(view).lastLoadDataWithBaseURL)
    }

    private suspend fun await(otherwise: String, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { otherwise }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun viewModel(): YouTubeReaderViewModel {
        val storage = ProfileStorage(ProfileStorage.Roots(folder.newFolder("files"), folder.newFolder("caches")))
        val paths = LibraryPaths(storage, "test")
        val entry = object : YouTubeEntryPoint {
            override fun database() = this@YouTubeReaderViewModelTest.database

            override fun libraryRepository() = LibraryRepository(database, paths)

            override fun libraryPaths() = paths
        }
        val tracking = object : ActivityTracking {
            override fun startReading(itemID: UUID) {
                sessions += "reading"
            }

            override fun startListening(itemID: UUID) {
                sessions += "listening"
            }

            override fun stop() {
                sessions += "stop"
            }
        }
        val model = YouTubeReaderViewModel(
            handle = SavedStateHandle(mapOf("itemID" to itemID.toString())),
            services = object : YouTubeServices {
                override val entry: YouTubeEntryPoint = entry
            },
            tracking = tracking,
            dictionary = NoDictionary(),
            context = context,
        )
        store.put("reader", model)
        models += model
        return model
    }

    private companion object {
        const val SAVED = 45.0
        const val VIDEO = "arj7oStGLkU"
        const val TIMEOUT_MILLIS = 5_000L
        const val POLL_MILLIS = 20L
    }
}
