package com.rubleuskia.foreignlanguagelearner.playback.book

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.playback.FakePlayer
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackTestHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class BookPlaybackControllerTest {
    private val harness = PlaybackTestHarness()
    private val player = FakePlayer()
    private val store = InMemoryPlaybackPositionStore()
    private val locator = BookMediaLocator { itemID, filename -> Uri.parse("file:///library/$itemID/$filename") }
    private val book = BookPlaybackController(harness.controller(player), locator, store, harness.scope())
    private val itemID = UUID.randomUUID()
    private val item = BookPlaybackItem(
        id = itemID,
        title = "Mały Książę",
        tracks = listOf(
            LearningTrack(id = "t1", title = "Chapter 1", mediaFilename = "01.mp3", duration = 10.0),
            LearningTrack(id = "t2", title = "Chapter 2", mediaFilename = "02.mp3", duration = 20.0),
        ),
    )

    @After
    fun tearDown() {
        book.release()
        harness.settle()
    }

    private fun openAndSettle(item: BookPlaybackItem) {
        book.open(item)
        harness.settle()
        player.finishSeek()
        harness.settle()
    }

    private fun startPlaying() {
        book.toggle()
        harness.settle()
        harness.session.complete()
        harness.settle()
    }

    @Test
    fun openRestoresTheLastTrackAndPositionOnTheGlobalScale() {
        openAndSettle(item.copy(lastTrackID = "t2", lastPosition = 15.0).withTrackPosition("t2", 5.0))
        assertEquals("t2", book.activeTrackID)
        assertEquals(5.0, book.localPosition, 0.0)
        assertEquals(15.0, book.globalPosition, 0.0)
        assertEquals(30.0, book.totalDuration, 0.0)
        assertFalse(book.wantsToPlay)
        assertEquals("file:///library/$itemID/02.mp3", player.currentUri)
        assertEquals("Chapter 2", book.playback.mediaTitle)
        assertEquals("Mały Książę", book.playback.mediaSubtitle)
    }

    @Test
    fun endOfTrackAdvancesToTheNextOneAndKeepsPlaying() {
        openAndSettle(item)
        val finished = mutableListOf<String>()
        book.didFinishTrack = { finished += it }
        startPlaying()
        assertTrue(player.playWhenReady)

        player.advance(10.0)
        player.end()
        harness.settle()
        assertEquals(listOf("t1"), finished)
        assertEquals("t2", book.activeTrackID)
        assertEquals("file:///library/$itemID/02.mp3", player.currentUri)
        assertTrue(book.wantsToPlay)
        player.finishSeek()
        harness.settle()
        assertFalse("The next track waits for its own activation", player.playWhenReady)
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)
        assertEquals(0.0, book.localPosition, 0.0)
        assertEquals(10.0, book.globalPosition, 0.0)

        val snapshot = checkNotNull(book.snapshot())
        assertEquals("t2", snapshot.lastTrackID)
        assertEquals(10.0, snapshot.trackPositions.getValue("t1"), 0.0)
        assertEquals(10.0, snapshot.lastPosition, 0.0)
        // Saved at once, so "Continue" opens the next chapter even if the app dies before the autosave.
        assertEquals(snapshot, store.saved[itemID])
    }

    /**
     * R5-AND2-01: an empty media session between two chapters lost its notification and the foreground, and Android
     * silenced the book a minute later. The session mirrors every state of the owner, so none of them may be empty.
     */
    @Test
    fun theNextTrackLeavesNoGapInWhatTheMediaSessionShows() {
        openAndSettle(item)
        startPlaying()
        val seen = mutableListOf<PlaybackController.State?>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch {
            PlaybackController.nowPlaying.flatMapLatest { it?.state ?: flowOf(null) }.collect { seen += it }
        }
        player.advance(10.0)
        player.end()
        harness.settle()
        player.finishSeek()
        harness.settle()
        harness.session.complete()
        harness.settle()
        watching.cancel()
        assertEquals("t2", book.activeTrackID)
        assertTrue(book.playback.wantsToPlay)
        assertTrue(seen.toString(), seen.size > 1 && seen.all { it?.hasItem == true })
        assertEquals("Chapter 2", seen.last()?.mediaTitle)

        book.close()
        harness.settle()
        assertNull("A closed book leaves the media session", PlaybackController.nowPlaying.value)
        assertEquals(1, harness.session.deactivations)
    }

    @Test
    fun endOfLastTrackStopsAndClearsThePlayIntent() {
        openAndSettle(item.copy(lastTrackID = "t2"))
        val finished = mutableListOf<String>()
        book.didFinishTrack = { finished += it }
        startPlaying()
        player.advance(20.0)
        player.end()
        harness.settle()
        assertEquals(listOf("t2"), finished)
        assertFalse(book.wantsToPlay)
        assertEquals(20.0, book.localPosition, 0.0)
        assertEquals(30.0, book.globalPosition, 0.0)

        // Playing again from the end restarts the book from its first track.
        book.toggle()
        harness.settle()
        assertEquals("t1", book.activeTrackID)
        assertEquals("file:///library/$itemID/01.mp3", player.currentUri)
    }

    @Test
    fun seekingAcrossTracksKeepsEveryTrackPositionAndSavesOnClose() {
        openAndSettle(item.withTrackPosition("t1", 3.0))
        book.seek(15.0)
        harness.settle()
        player.finishSeek()
        harness.settle()
        assertEquals("t2", book.activeTrackID)
        assertEquals(5.0, book.localPosition, 0.0)
        assertEquals(15.0, book.globalPosition, 0.0)

        val snapshot = checkNotNull(book.snapshot())
        assertEquals(mapOf("t1" to 3.0, "t2" to 5.0), snapshot.trackPositions)
        assertEquals(15.0, snapshot.lastPosition, 0.0)

        book.close()
        harness.settle()
        assertEquals(snapshot, store.saved[itemID])
        assertNull(book.activeTrackID)
        assertNull(book.snapshot())
    }

    @Test
    fun positionsAutosaveEveryFiveSeconds() {
        openAndSettle(item)
        startPlaying()
        player.advance(4.0)
        harness.advanceTime(5_100)
        assertEquals(4.0, store.saved.getValue(itemID).trackPositions.getValue("t1"), 0.0)
        assertEquals(4.0, store.saved.getValue(itemID).lastPosition, 0.0)
    }

    @Test
    fun seekLocalClampsToTheTrackAndResumesWhenPlaying() {
        openAndSettle(item)
        startPlaying()
        book.seekLocal(25.0)
        harness.settle()
        assertEquals(10_000L, player.seekRequests.last())
        player.finishSeek()
        harness.settle()
        assertEquals(10.0, book.localPosition, 0.0)
        assertTrue(player.playWhenReady)

        book.skip(-10.0)
        harness.settle()
        assertEquals(0L, player.seekRequests.last())
    }

    @Test
    fun selectTrackStartsItFromTheBeginning() {
        openAndSettle(item.withTrackPosition("t1", 3.0))
        book.selectTrack("t2")
        harness.settle()
        assertEquals("t2", book.activeTrackID)
        assertEquals(0.0, book.localPosition, 0.0)
        assertEquals(3.0, checkNotNull(book.snapshot()).trackPositions.getValue("t1"), 0.0)
    }

    @Test
    fun playerErrorIsReportedWithTheTrackTitleAndRetryReopens() {
        openAndSettle(item)
        startPlaying()
        player.fail("decoder failed")
        harness.settle()
        assertEquals(
            "Chapter 1: Something went wrong. Please try again. (ERROR_CODE_IO_UNSPECIFIED)",
            book.errorMessage,
        )
        assertFalse(book.isPlaying)

        book.retry()
        harness.settle()
        assertNull(book.errorMessage)
        assertEquals("t1", book.activeTrackID)
    }

    private fun BookPlaybackItem.withTrackPosition(id: String, position: Double): BookPlaybackItem =
        copy(tracks = tracks.map { if (it.id == id) it.copy(lastPosition = position) else it })

    /** R2-PAR-11: the screen translates the message by its key, so the track must stay a value apart from it. */
    @Test
    fun aTrackWithoutADurationIsReportedWithAKeyOfTheTranslations() {
        openAndSettle(item.copy(tracks = item.tracks.map { it.copy(duration = 0.0) }))
        assertEquals(LocalizableMessage("Track %@ has an invalid duration.", "t1"), book.state.value.error)
    }
}
