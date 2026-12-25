package com.rubleuskia.foreignlanguagelearner.playback

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.unknownFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The scenarios of `Tests/Unit/PlaybackControllerTests.swift` on the fake player. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackControllerTest {
    private val harness = PlaybackTestHarness()
    private val player = FakePlayer()
    private val playback = harness.controller(player)
    private val clip = Uri.parse("file:///books/item/clip.wav")

    @After
    fun tearDown() {
        playback.release()
        harness.settle()
    }

    private fun open(controller: PlaybackController = playback, fake: FakePlayer = player) {
        var finished: Boolean? = null
        controller.open(clip, position = 1.0, range = 1.0..3.0) { finished = it }
        harness.settle()
        assertNull("The seek must wait for the player", finished)
        fake.finishSeek()
        harness.settle()
        assertEquals(true, finished)
        assertEquals("clip", controller.mediaTitle)
    }

    @Test
    fun pauseWhileActivationWaitsKeepsUILiveAndRejectsLateStart() {
        open()
        playback.play()
        harness.settle()
        assertEquals(1, harness.session.activations)
        assertTrue(playback.wantsToPlay)
        assertTrue(playback.isPlaying)
        playback.setRate(PlaybackRate.DOUBLE)
        playback.pause()
        harness.session.complete()
        harness.settle()
        assertFalse(playback.wantsToPlay)
        assertFalse(playback.isPlaying)
        assertFalse(player.playWhenReady)
        assertNull(playback.errorMessage)
        assertEquals(PlaybackRate.DOUBLE, playback.selectedRate)
    }

    @Test
    fun closeAndReopenRejectsOldActivationFailure() {
        open()
        playback.play()
        harness.settle()
        assertEquals(1, harness.session.activations)
        playback.close()
        open()
        harness.session.complete(failing = true)
        harness.settle()
        assertFalse(playback.wantsToPlay)
        assertFalse(player.playWhenReady)
        assertNull(playback.errorMessage)
    }

    @Test
    fun seekAndRateWaitForActivationThenStartAtLatestRate() {
        open()
        var seekFinished: Boolean? = null
        playback.seek(1.5) { seekFinished = it }
        harness.settle()
        player.finishSeek()
        harness.settle()
        assertEquals(true, seekFinished)
        assertEquals(1.5, playback.position, 0.0)

        playback.play()
        harness.settle()
        assertEquals(1, harness.session.activations)
        playback.setRate(PlaybackRate.DOUBLE)
        assertFalse("Rate changes must not bypass pending activation", player.playWhenReady)
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)
        assertEquals(2f, player.speed)

        player.pause() // A system interruption without clearing the play intent.
        harness.settle()
        assertTrue(playback.wantsToPlay)
        playback.play()
        harness.settle()
        assertEquals(2, harness.session.activations)
        playback.setRate(PlaybackRate.HALF)
        assertFalse(player.playWhenReady)
        assertEquals(2f, player.speed)
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)
        assertEquals(0.5f, player.speed)
    }

    /** R4-IOS1-04: the text of the player is English and about its classes. */
    @Test
    fun aMissingOrDamagedRecordingIsNamedAsSuch() {
        open()
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )) {
            player.fail("Source error", code)
            harness.settle()
            assertEquals(
                LocalizableMessage("The recording could not be played. Add its file again or download the book again."),
                playback.errorMessage,
            )
            playback.retry()
            harness.settle()
        }
    }

    @Test
    fun activationFailureStopsPlayIntentAndCanRetry() {
        open()
        playback.play()
        harness.settle()
        harness.session.complete(failing = true)
        harness.settle()
        assertNotNull(playback.errorMessage)
        assertFalse(playback.isPlaying)
        assertFalse(playback.wantsToPlay)
        playback.play()
        harness.settle()
        assertEquals(2, harness.session.activations)
        assertNull(playback.errorMessage)
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)
    }

    @Test
    fun clipStopsThirtyMillisecondsBeforeEndAndReplaysFromStart() {
        open()
        var reachedEnd = 0
        playback.didReachEnd = { reachedEnd += 1 }
        playback.play()
        harness.settle()
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)

        player.advance(2.5)
        harness.tick()
        assertEquals(2.5, playback.position, 0.0)
        assertTrue(player.playWhenReady)

        player.advance(2.975)
        harness.tick()
        assertFalse(player.playWhenReady)
        assertFalse(playback.wantsToPlay)
        assertFalse(playback.isPlaying)
        assertEquals(3.0, playback.position, 0.0)
        assertEquals(1, reachedEnd)

        playback.play()
        harness.settle()
        harness.session.complete()
        harness.settle()
        assertEquals(1000L, player.seekRequests.last())
        assertFalse("Playback waits for the seek to the clip start", player.playWhenReady)
        player.finishSeek()
        harness.settle()
        assertTrue(player.playWhenReady)
        assertEquals(1.0, playback.position, 0.0)
        assertEquals(1, reachedEnd)
    }

    @Test
    fun startingAnotherControllerPausesTheNowPlayingOwner() {
        val otherPlayer = FakePlayer()
        val other = harness.controller(otherPlayer)
        try {
            open()
            open(other, otherPlayer)
            playback.play()
            harness.settle()
            harness.session.complete()
            harness.settle()
            assertSame(playback, PlaybackController.nowPlaying.value)
            assertTrue(player.playWhenReady)

            other.play()
            harness.settle()
            assertSame(other, PlaybackController.nowPlaying.value)
            assertFalse(playback.wantsToPlay)
            assertFalse(player.playWhenReady)
            assertTrue(other.wantsToPlay)
            harness.session.complete()
            harness.settle()
            assertTrue(otherPlayer.playWhenReady)

            other.close()
            harness.settle()
            assertNull(PlaybackController.nowPlaying.value)
            assertEquals(1, harness.session.deactivations)
        } finally {
            other.release()
        }
    }

    @Test
    fun remotePauseGoesThroughTheOwnerHookAndClearsIntent() {
        open()
        var remotePauses = 0
        playback.remotePause = {
            remotePauses += 1
            playback.pause()
        }
        playback.play()
        harness.settle()
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)
        assertTrue(PlaybackController.keepScreenOn.value)

        PlaybackController.performRemote(PlaybackController.RemoteAction.Pause)
        harness.settle()
        assertEquals(1, remotePauses)
        assertFalse(playback.wantsToPlay)
        assertFalse(player.playWhenReady)
        assertFalse(PlaybackController.keepScreenOn.value)

        PlaybackController.performRemote(PlaybackController.RemoteAction.Skip(0.5))
        harness.settle()
        assertEquals(1500L, player.seekRequests.last())
        PlaybackController.performRemote(PlaybackController.RemoteAction.Seek(0.25))
        harness.settle()
        assertEquals("Remote seeks are relative to the clip start", 1250L, player.seekRequests.last())
    }

    @Test
    fun playerErrorClearsIntentAndRetryReopensTheItem() {
        open()
        playback.play()
        harness.settle()
        harness.session.complete()
        harness.settle()
        player.fail("decoder failed")
        harness.settle()
        assertEquals(unknownFailure("ERROR_CODE_IO_UNSPECIFIED"), playback.errorMessage)
        assertFalse(playback.wantsToPlay)
        assertFalse(playback.isPlaying)

        val preparesBefore = player.prepareCount
        playback.retry()
        harness.settle()
        assertNull(playback.errorMessage)
        assertEquals(preparesBefore + 1, player.prepareCount)
        assertTrue(playback.wantsToPlay)
        harness.session.complete()
        harness.settle()
        player.finishSeek()
        harness.settle()
        assertTrue(player.playWhenReady)
    }

    @Test
    fun releaseStopsTheTickerAndReleasesThePlayer() {
        open()
        playback.release()
        harness.settle()
        assertTrue(player.released)
        assertFalse(playback.hasItem)
        harness.tick()
        assertEquals(0.0, playback.position, 0.0)
    }
}
