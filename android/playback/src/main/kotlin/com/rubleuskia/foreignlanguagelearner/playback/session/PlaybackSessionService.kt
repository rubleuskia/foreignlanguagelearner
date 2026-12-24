package com.rubleuskia.foreignlanguagelearner.playback.session

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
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
            .setMediaButtonPreferences(
                listOf(
                    CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                        .setDisplayName(SKIP_BACK_NAME)
                        .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                        .build(),
                    CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
                        .setDisplayName(SKIP_FORWARD_NAME)
                        .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                        .build(),
                ),
            )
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

    private companion object {
        const val SKIP_BACK_NAME = "−10 s"
        const val SKIP_FORWARD_NAME = "+10 s"
    }
}
