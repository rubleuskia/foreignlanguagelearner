package com.rubleuskia.foreignlanguagelearner.playback.session

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The foreground `mediaPlayback` service that owns the [MediaSession]: the MediaStyle notification, the lock screen
 * and Bluetooth controls with title, book, clip-relative elapsed time and duration, play/pause, seek and ±10 s.
 * Started by the audio session when a controller plays. The session is registered with [addSession] as soon as it
 * is built: Media3 only registers a session on its own when a controller binds or a media button starts the
 * service, and only a registered session gets the notification manager that posts the notification and moves the
 * service to the foreground while the mirrored owner plays (and drops the notification when nothing is open).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackSessionService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var session: MediaSession? = null
        private set

    override fun onCreate() {
        super.onCreate()
        val builder = MediaSession.Builder(this, NowPlayingPlayer(scope))
            .setCallback(SkipCommands)
            .setMediaButtonPreferences(SkipCommands.buttons)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    launch,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
        session = builder.build().also(::addSession)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * ±10 s of the shade and the lock screen. Since Android 13 the system draws those controls from the session's own
 * custom actions, and Media3 makes such an action only of a button with a session command; a button that names a
 * player command (`COMMAND_SEEK_BACK`) is dropped.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object SkipCommands : MediaSession.Callback {
    private val back = SessionCommand("com.rubleuskia.foreignlanguagelearner.SKIP_BACK", Bundle.EMPTY)
    private val forward = SessionCommand("com.rubleuskia.foreignlanguagelearner.SKIP_FORWARD", Bundle.EMPTY)

    val buttons: List<CommandButton> = listOf(
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
            .setDisplayName("−10 s")
            .setSessionCommand(back)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
            .setDisplayName("+10 s")
            .setSessionCommand(forward)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): ConnectionResult =
        ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(
                ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(back).add(forward).build(),
            )
            .build()

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        when (customCommand) {
            back -> session.player.seekBack()
            forward -> session.player.seekForward()
            else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }
}
