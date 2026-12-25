package com.rubleuskia.foreignlanguagelearner.playback.book

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.playback.FakePlayer
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController.RemoteAction
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackTestHarness
import com.rubleuskia.foreignlanguagelearner.playback.session.PlaybackSessionService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * A catalog book that was added with Premium is closed once it has ended: its audio is not loaded, and the system's
 * media controls do not start it in a reader that stayed open.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ACCESS_TEST_SDK])
class BookPlaybackAccessTest {
    private val harness = PlaybackTestHarness()
    private val player = FakePlayer()
    private val store = InMemoryPlaybackPositionStore()
    private val locator = BookMediaLocator { itemID, filename -> Uri.parse("file:///library/$itemID/$filename") }
    private val closed = HashSet<UUID>()
    private val reason = LocalizableMessage("This catalog book was added with Premium. Renew Premium to keep reading.")
    private val book = BookPlaybackController(
        harness.controller(player),
        locator,
        store,
        harness.scope(),
        access = { id -> reason.takeIf { id in closed } },
    )
    private val item = BookPlaybackItem(
        id = UUID.randomUUID(),
        title = "Lalka",
        tracks = listOf(LearningTrack(id = "t1", title = "Chapter 1", mediaFilename = "01.mp3", duration = 10.0)),
    )
    private var service: ServiceController<PlaybackSessionService>? = null

    @After
    fun tearDown() {
        service?.destroy()
        book.release()
        harness.settle()
    }

    private fun openAndSettle() {
        book.open(item)
        harness.settle()
        player.finishSeek()
        harness.settle()
    }

    private fun activate() {
        harness.settle()
        harness.session.complete()
        harness.settle()
    }

    @Test
    fun aClosedBookIsNotLoaded() {
        closed += item.id
        openAndSettle()
        assertNull(player.currentUri)
        assertNull(book.activeTrackID)
        assertEquals(reason, book.state.value.error)

        book.toggle()
        activate()
        assertFalse(book.wantsToPlay)
        assertFalse(player.playWhenReady)
        assertEquals(0, harness.session.activations)
        assertNull("A closed book never reaches the media session", PlaybackController.nowPlaying.value)
    }

    @Test
    fun anOpenBookPlaysAndIsLoadedAgainAfterItWasClosed() {
        openAndSettle()
        assertEquals("file:///library/${item.id}/01.mp3", player.currentUri)
        book.toggle()
        activate()
        assertTrue(player.playWhenReady)

        // The reader loads the book again, for example after its files were replaced: it has been closed meanwhile.
        closed += item.id
        book.open(item)
        harness.settle()
        assertNull(player.currentUri)
        assertNull(book.activeTrackID)
        assertNull(book.activeTrack)
        assertFalse(book.wantsToPlay)
        assertEquals(reason, book.state.value.error)
        assertNull("A closed book leaves the media session", PlaybackController.nowPlaying.value)
        book.retry()
        book.toggle()
        activate()
        assertNull(player.currentUri)
        assertFalse(book.wantsToPlay)
    }

    /** Premium ended while the reader stayed open: the headset's "play" must not start the book again. */
    @Test
    fun theSystemPlayButtonDoesNotStartABookClosedSinceItWasOpened() {
        openAndSettle()
        book.toggle()
        activate()
        assertTrue(player.playWhenReady)
        PlaybackController.performRemote(RemoteAction.Pause)
        harness.settle()
        assertFalse(player.playWhenReady)

        closed += item.id
        PlaybackController.performRemote(RemoteAction.Play)
        activate()
        assertFalse(book.wantsToPlay)
        assertFalse(player.playWhenReady)
        assertEquals(reason, book.state.value.error)
        PlaybackController.performRemote(RemoteAction.Toggle)
        activate()
        assertFalse(player.playWhenReady)

        // Premium is back, or the book took a free place.
        closed -= item.id
        PlaybackController.performRemote(RemoteAction.Play)
        activate()
        assertTrue(book.wantsToPlay)
        assertTrue(player.playWhenReady)
    }

    /** The same through the media session, as the notification, the lock screen and a Bluetooth button send it. */
    @Test
    fun thePlaybackServiceRefusesAClosedBook() {
        openAndSettle()
        book.toggle()
        activate()
        val running = Robolectric.buildService(PlaybackSessionService::class.java).create().startCommand(0, 1)
            .also { service = it }
            .get()
        val mirrored = checkNotNull(running.session).player
        harness.settle()
        assertTrue(mirrored.playWhenReady)
        mirrored.pause()
        harness.settle()
        assertFalse(player.playWhenReady)

        closed += item.id
        mirrored.play()
        activate()
        assertFalse(player.playWhenReady)
        assertFalse(mirrored.playWhenReady)
        assertEquals(reason, book.state.value.error)

        // What plays goes on: the book closes for a new start, not under the listener.
        closed -= item.id
        mirrored.play()
        activate()
        assertTrue(player.playWhenReady)
        closed += item.id
        harness.tick()
        assertTrue(player.playWhenReady)
    }
}

private const val ACCESS_TEST_SDK = 34
