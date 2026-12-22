package com.rubleuskia.foreignlanguagelearner.playback.session

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController.RemoteAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

/**
 * The player behind the media session: a mirror of the "now playing" owner's state, not a decoder. The
 * counterpart of `MPNowPlayingInfoCenter` plus `MPRemoteCommandCenter`: positions are relative to the clip, the
 * duration is the clip's, and every command goes to [PlaybackController.performRemote]. One instance serves all
 * controllers, so the notification follows whichever screen plays.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class NowPlayingPlayer(scope: CoroutineScope) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var mirrored: PlaybackController.State? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mirror = scope.launch {
        PlaybackController.nowPlaying
            .flatMapLatest { controller -> controller?.state ?: flowOf(null) }
            .collect { state ->
                mirrored = state
                invalidateState()
            }
    }

    override fun getState(): State {
        val state = mirrored?.takeIf { it.hasItem } ?: return State.Builder().build()
        val metadata = MediaMetadata.Builder()
            .setTitle(state.mediaTitle)
            .setArtist(state.mediaSubtitle)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
            .build()
        val item = MediaItemData.Builder(ITEM_UID)
            .setMediaItem(MediaItem.Builder().setMediaId(ITEM_UID).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(state.duration?.toMicros() ?: C.TIME_UNSET)
            .setIsSeekable(true)
            .build()
        val elapsedMs = state.elapsed.toMillis()
        val position = if (state.isOutputPlaying) {
            PositionSupplier.getExtrapolating(elapsedMs, state.rate.value)
        } else {
            PositionSupplier.getConstant(elapsedMs)
        }
        return State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaylist(listOf(item))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(state.wantsToPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(position)
            .setPlaybackParameters(PlaybackParameters(state.rate.value))
            .setSeekBackIncrementMs(SKIP_MILLIS)
            .setSeekForwardIncrementMs(SKIP_MILLIS)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        PlaybackController.performRemote(if (playWhenReady) RemoteAction.Play else RemoteAction.Pause)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        PlaybackController.performRemote(RemoteAction.Pause)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val action = when (seekCommand) {
            Player.COMMAND_SEEK_BACK -> RemoteAction.Skip(-PlaybackController.SKIP_INTERVAL)
            Player.COMMAND_SEEK_FORWARD -> RemoteAction.Skip(PlaybackController.SKIP_INTERVAL)
            else -> RemoteAction.Seek(positionMs / MILLIS_PER_SECOND)
        }
        PlaybackController.performRemote(action)
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        mirror.cancel()
        return Futures.immediateVoidFuture()
    }

    private fun Double.toMillis(): Long = (this * MILLIS_PER_SECOND).roundToLong()

    private fun Double.toMicros(): Long = (this * MICROS_PER_SECOND).roundToLong()

    private companion object {
        const val ITEM_UID = "now-playing"
        const val SKIP_MILLIS = 10_000L
        const val MILLIS_PER_SECOND = 1000.0
        const val MICROS_PER_SECOND = 1_000_000.0
        val COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
            )
            .build()
    }
}
