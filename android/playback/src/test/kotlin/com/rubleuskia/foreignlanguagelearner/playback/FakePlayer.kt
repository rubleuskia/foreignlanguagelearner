package com.rubleuskia.foreignlanguagelearner.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * A [Player] whose state the test drives: seeks stay pending until [finishSeek], the position moves with
 * [advance], the file ends with [end] and fails with [fail]. Listener events go through the main looper, so tests
 * idle it after each step.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var items: List<MediaItem> = emptyList()
    private var fakeState = Player.STATE_IDLE
    private var fakePlayWhenReady = false
    private var error: PlaybackException? = null
    var positionMs = 0L
        private set
    var speed = 1f
        private set
    var durationMs = 30_000L
    var released = false
        private set
    val seekRequests = mutableListOf<Long>()
    val prepareCount: Int get() = prepares
    private var prepares = 0

    val currentUri: String? get() = items.firstOrNull()?.localConfiguration?.uri?.toString()

    override fun getState(): State {
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(fakePlayWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setPlayerError(error)
        if (items.isEmpty()) return builder.setPlaybackState(Player.STATE_IDLE).build()
        return builder
            .setPlaylist(
                items.map {
                    MediaItemData.Builder(it)
                        .setMediaItem(it)
                        .setDurationUs(durationMs * MICROS_PER_MILLI)
                        .setIsSeekable(true)
                        .build()
                },
            )
            .setPlaybackState(fakeState)
            .setContentPositionMs(positionMs)
            .build()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        items = mediaItems.toList()
        positionMs = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        fakeState = Player.STATE_IDLE
        error = null
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        items = emptyList()
        fakeState = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        prepares += 1
        error = null
        fakeState = if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        fakePlayWhenReady = playWhenReady
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        seekRequests += positionMs
        this.positionMs = positionMs.coerceIn(0, durationMs)
        if (fakeState != Player.STATE_IDLE) fakeState = Player.STATE_BUFFERING
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        fakeState = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        released = true
        return Futures.immediateVoidFuture()
    }

    /** The pending seek lands: the player is ready at the requested position. */
    fun finishSeek() {
        if (fakeState == Player.STATE_BUFFERING) fakeState = Player.STATE_READY
        invalidateState()
    }

    /** Playback progressed to [seconds]. */
    fun advance(seconds: Double) {
        positionMs = (seconds * MILLIS_PER_SECOND).toLong().coerceIn(0, durationMs)
        invalidateState()
    }

    /** The file played to its end. */
    fun end() {
        positionMs = durationMs
        fakeState = Player.STATE_ENDED
        invalidateState()
    }

    fun fail(message: String, code: Int = PlaybackException.ERROR_CODE_IO_UNSPECIFIED) {
        error = PlaybackException(message, null, code)
        fakeState = Player.STATE_IDLE
        fakePlayWhenReady = false
        invalidateState()
    }

    private companion object {
        const val MICROS_PER_MILLI = 1000L
        const val MILLIS_PER_SECOND = 1000.0
        val COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_RELEASE,
            )
            .build()
    }
}
