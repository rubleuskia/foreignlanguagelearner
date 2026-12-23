package com.rubleuskia.foreignlanguagelearner.ui.reader

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackAudioSession
import kotlinx.coroutines.test.TestDispatcher
import org.robolectric.Shadows.shadowOf

/**
 * The playback module's `FakePlayer` reduced to what the reader tests drive: seeks land with [finishSeek], the
 * position moves with [advance] and the file ends with [end]. Listener events go through the main looper.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ReaderFakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var items: List<MediaItem> = emptyList()
    private var fakeState = Player.STATE_IDLE
    private var fakePlayWhenReady = false
    private var speed = 1f
    var positionMs = 0L
        private set
    var durationMs = 10_000L

    val currentUri: String? get() = items.firstOrNull()?.localConfiguration?.uri?.toString()

    override fun getState(): State {
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(fakePlayWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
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
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        items = emptyList()
        fakeState = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        fakeState = if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        fakePlayWhenReady = playWhenReady
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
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

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    fun finishSeek() {
        if (fakeState == Player.STATE_BUFFERING) fakeState = Player.STATE_READY
        invalidateState()
    }

    fun advance(seconds: Double) {
        positionMs = (seconds * MILLIS_PER_SECOND).toLong().coerceIn(0, durationMs)
        invalidateState()
    }

    fun end() {
        positionMs = durationMs
        fakeState = Player.STATE_ENDED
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

/** An audio session that activates at once; focus is not what the reader tests are about. */
class ImmediateAudioSession : PlaybackAudioSession {
    override suspend fun activate() = Unit

    override suspend fun deactivate() = Unit
}

/** Run the coroutines due on [dispatcher] and the player events queued on the Robolectric main looper. */
fun settle(dispatcher: TestDispatcher, rounds: Int = 4) {
    repeat(rounds) {
        dispatcher.scheduler.runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
    }
}

/**
 * Room's `withTransaction` finishes on its own executor thread, so the store's writes land outside the virtual
 * clock: poll [condition] while settling, for up to [timeoutMillis] of wall time.
 */
fun awaitUntil(dispatcher: TestDispatcher, timeoutMillis: Long = 5_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (!condition()) {
        check(System.currentTimeMillis() < deadline) { "Condition not met within $timeoutMillis ms" }
        settle(dispatcher)
        Thread.sleep(SLEEP_MILLIS)
    }
}

private const val SLEEP_MILLIS = 10L
