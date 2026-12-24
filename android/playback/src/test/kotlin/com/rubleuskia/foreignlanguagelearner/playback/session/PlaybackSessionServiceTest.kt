package com.rubleuskia.foreignlanguagelearner.playback.session

import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import com.rubleuskia.foreignlanguagelearner.playback.FakePlayer
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackTestHarness
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The media session service as the system sees it: a registered session, a typed foreground notification while
 * playing. On API 34, where the system checks the foreground service type.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SERVICE_TEST_SDK])
class PlaybackSessionServiceTest {
    private val harness = PlaybackTestHarness()
    private val player = FakePlayer()
    private val playback = harness.controller(player)
    private var controller: ServiceController<PlaybackSessionService>? = null

    @After
    fun tearDown() {
        controller?.destroy()
        playback.release()
        harness.settle()
    }

    @Test
    fun aPlayingOwnerPutsTheServiceInTheForegroundWithPlayPauseAndSkipControls() {
        playback.open(Uri.parse("file:///books/item/01.mp3"), position = 0.0) {}
        harness.settle()
        player.finishSeek()
        harness.settle()
        playback.play()
        harness.settle()
        assertTrue(playback.wantsToPlay)

        val service = Robolectric.buildService(PlaybackSessionService::class.java).create().startCommand(0, 1)
            .also { controller = it }
            .get()
        val session = checkNotNull(service.session)
        assertTrue("The session must be registered for Media3 to run the notification", service.isSessionAdded(session))
        val mirrored = session.player
        assertTrue(mirrored.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
        assertTrue(mirrored.isCommandAvailable(Player.COMMAND_SEEK_BACK))
        assertTrue(mirrored.isCommandAvailable(Player.COMMAND_SEEK_FORWARD))
        assertTrue(mirrored.playWhenReady)
        assertEquals(Player.STATE_READY, mirrored.playbackState)

        val shadow = shadowOf(service)
        awaitMainLooper { shadow.lastForegroundNotification != null }
        assertNotNull(shadow.lastForegroundNotification)
        assertFalse(shadow.isForegroundStopped)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType)
    }

    /**
     * R2-AND2-07: since Android 13 the shade and the lock screen draw the custom actions of the session, and Media3
     * makes one only of a button with a session command. The commands must reach the player too.
     */
    @Test
    fun theSkipButtonsAreSessionCommandsThatMoveTheAudio() {
        playback.open(Uri.parse("file:///books/item/01.mp3"), position = 30.0) {}
        harness.settle()
        player.finishSeek()
        harness.settle()
        playback.play()
        harness.settle()
        val service = Robolectric.buildService(PlaybackSessionService::class.java).create().startCommand(0, 1)
            .also { controller = it }
            .get()
        val session = checkNotNull(service.session)
        val connecting = MediaController.Builder(service, session.token).buildAsync()
        awaitMainLooper { connecting.isDone }
        val remote = connecting.get()
        val commands = remote.mediaButtonPreferences.map { it.sessionCommand }
        assertEquals(2, commands.size)
        for ((command, target) in commands.zip(listOf(20_000L, 30_000L))) {
            assertNotNull("The system shows only buttons with a session command", command)
            assertTrue(remote.isSessionCommandAvailable(checkNotNull(command)))
            val sent = remote.sendCustomCommand(command, Bundle.EMPTY)
            awaitMainLooper { sent.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, sent.get().resultCode)
            harness.settle()
            assertEquals(target, player.seekRequests.last())
            player.finishSeek()
            harness.settle()
        }
        remote.release()
    }

    /** Media3 connects its own controller through the main looper; run it until the condition holds. */
    private fun awaitMainLooper(condition: () -> Boolean) {
        repeat(ROUNDS) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ROUND_MILLIS))
            harness.settle()
        }
        check(condition()) { "Condition not met within ${ROUNDS * ROUND_MILLIS} ms of looper time" }
    }

    private companion object {
        const val ROUNDS = 50
        const val ROUND_MILLIS = 100L
    }
}

private const val SERVICE_TEST_SDK = 34
