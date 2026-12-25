package com.rubleuskia.foreignlanguagelearner.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * One media file (or a clip of it) on a Media3 [Player]; the port of `PlaybackController.swift`.
 *
 * Every method runs on the player's application thread (the main thread), as AVPlayer's did on the main actor. The
 * play intent (`wantsToPlay`) is set at once; sound starts after the audio session activates, at the latest rate
 * chosen meanwhile. A clip `[start, end)` stops 30 ms before `end` (the player also clips at `end`) and the next
 * `play` restarts from `start`. One controller is the "now playing" owner: starting another pauses it, and the media
 * session, audio-focus loss and headphone removal act on the owner through [performRemote].
 *
 * The [scope] belongs to the controller: [release] cancels it together with the player.
 */
class PlaybackController(
    val player: Player,
    private val audioSession: PlaybackAudioSession,
    private val scope: CoroutineScope,
) {
    /** What the UI and the media session show; one object so observers see consistent values. */
    data class State(
        val position: Double = 0.0,
        val isPlaying: Boolean = false,
        val wantsToPlay: Boolean = false,
        val rate: PlaybackRate = PlaybackRate.NORMAL,
        val errorMessage: LocalizableMessage? = null,
        val hasItem: Boolean = false,
        val range: ClosedFloatingPointRange<Double>? = null,
        val mediaDuration: Double? = null,
        val mediaTitle: String = DEFAULT_TITLE,
        val mediaSubtitle: String = "",
        /** Whether the player actually outputs sound now (`timeControlStatus == .playing`). */
        val isOutputPlaying: Boolean = false,
    ) {
        val clipStart: Double get() = range?.start ?: 0.0

        /** Seconds since the clip start, what the lock screen shows as elapsed time. */
        val elapsed: Double get() = max(0.0, position - clipStart)

        /** Length of the clip, or of the whole file once known. */
        val duration: Double? get() = (range?.endInclusive ?: mediaDuration)?.let { max(0.0, it - clipStart) }
    }

    sealed interface RemoteAction {
        data object Play : RemoteAction

        data object Pause : RemoteAction

        data object Toggle : RemoteAction

        /** Seconds relative to the clip start, as the system seek bar reports them. */
        data class Seek(val relative: Double) : RemoteAction

        data class Skip(val interval: Double) : RemoteAction
    }

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    val position: Double get() = state.value.position
    val isPlaying: Boolean get() = state.value.isPlaying
    val wantsToPlay: Boolean get() = state.value.wantsToPlay
    val selectedRate: PlaybackRate get() = state.value.rate
    val errorMessage: LocalizableMessage? get() = state.value.errorMessage
    val hasItem: Boolean get() = state.value.hasItem

    var mediaTitle: String
        get() = state.value.mediaTitle
        set(value) = mutableState.update { it.copy(mediaTitle = value) }

    var mediaSubtitle: String
        get() = state.value.mediaSubtitle
        set(value) = mutableState.update { it.copy(mediaSubtitle = value) }

    /** Called once when the clip or the file ends; cleared by [close]. */
    var didReachEnd: (() -> Unit)? = null

    /** Owners such as the book controller route the system commands through their own logic. */
    var remotePlay: (() -> Unit)? = null
    var remotePause: (() -> Unit)? = null
    var remoteSeek: ((Double) -> Unit)? = null

    private var playbackRange: ClosedFloatingPointRange<Double>? = null
    private var currentItem: MediaItem? = null
    private var activationJob: Job? = null
    private var activationGeneration = 0
    private var sessionReady = false
    private var tickJob: Job? = null
    private var observationGeneration = 0
    private var seekGeneration = 0
    private var seekInProgress = false
    private var pendingSeekCompletion: ((Boolean) -> Unit)? = null
    private var reachedEnd = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            refreshDuration()
            // Events are queued: read the live state so an end queued for a replaced item cannot finish the new one.
            if (player.playbackState == Player.STATE_ENDED) finishPlayback(observationGeneration)
            completeSeekIfSettled()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            refreshDuration()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableState.update { it.copy(isOutputPlaying = isPlaying) }
            updateScreenAwake()
        }

        override fun onPlayerError(error: PlaybackException) {
            mutableState.update {
                it.copy(
                    errorMessage = error.interfaceMessage,
                    wantsToPlay = false,
                    isPlaying = false,
                )
            }
            completeSeekIfSettled()
            updateScreenAwake()
        }
    }

    init {
        activeControllers.add(this)
        player.addListener(listener)
    }

    /**
     * Load [uri] at [position]; [range] limits playback to a clip. [completion] reports whether the initial seek
     * settled (`false` when the item was replaced or failed meanwhile), as the iOS completion did.
     *
     * The "now playing" owner stays the owner and never shows an empty state between two files: the media session would
     * drop its notification and leave the foreground, and an app in the background cannot get there again, so a book
     * would fall silent a minute after its next chapter began.
     */
    fun open(
        uri: Uri,
        position: Double,
        range: ClosedFloatingPointRange<Double>? = null,
        completion: ((Boolean) -> Unit)? = null,
    ) {
        unload()?.invoke(false)
        val validRange = validRange(range)
        playbackRange = validRange
        val item = MediaItem.Builder()
            .setUri(uri)
            .apply {
                if (validRange != null) {
                    setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionMs(validRange.endInclusive.toMillis())
                            .build(),
                    )
                }
            }
            .build()
        currentItem = item
        val start = clamped(position)
        mutableState.update {
            State(
                position = start,
                rate = it.rate,
                hasItem = true,
                range = validRange,
                mediaTitle = uri.lastPathSegment?.substringBeforeLast('.')?.takeIf(String::isNotEmpty) ?: DEFAULT_TITLE,
                mediaSubtitle = "",
            )
        }
        updateScreenAwake()
        reachedEnd = false
        player.setMediaItem(item, start.toMillis())
        player.prepare()
        observationGeneration += 1
        startTicker(observationGeneration)
        seek(start, completion)
    }

    fun setRate(rate: PlaybackRate) {
        mutableState.update { it.copy(rate = rate) }
        if (wantsToPlay && sessionReady && !seekInProgress) playImmediately(rate)
    }

    fun play() {
        if (!hasItem || activationJob != null) return
        sessionReady = false
        val previous = owner.value
        if (previous != null && previous !== this) {
            previous.remotePause?.invoke() ?: previous.pause()
        }
        owner.value = this
        mutableState.update { it.copy(wantsToPlay = true, isPlaying = true, errorMessage = null) }
        activationGeneration += 1
        val generation = activationGeneration
        val job = scope.launch { activate(generation) }
        // On an immediate dispatcher the job may have finished inline; a finished job must not block the next play.
        if (!job.isCompleted) activationJob = job
    }

    private suspend fun activate(generation: Int) {
        try {
            audioSession.activate()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (
            @Suppress("TooGenericExceptionCaught") error: Exception,
        ) {
            if (activationGeneration != generation) return
            activationJob = null
            mutableState.update {
                it.copy(wantsToPlay = false, isPlaying = false, errorMessage = error.localizableMessage)
            }
            updateScreenAwake()
            return
        }
        if (activationGeneration != generation || !wantsToPlay) return
        activationJob = null
        sessionReady = true
        if (reachedEnd || isAtEnd) {
            reachedEnd = false
            seek(playbackRange?.start ?: 0.0)
        } else if (!seekInProgress) {
            playImmediately(selectedRate)
        }
    }

    fun pause() {
        activationGeneration += 1
        activationJob?.cancel()
        activationJob = null
        sessionReady = false
        mutableState.update { it.copy(wantsToPlay = false, isPlaying = false) }
        player.pause()
        updateScreenAwake()
    }

    fun toggle() {
        if (wantsToPlay) pause() else play()
    }

    /** Exact seek; [completion] gets `false` when a later seek, [close] or an error supersedes this one. */
    fun seek(seconds: Double, completion: ((Boolean) -> Unit)? = null) {
        if (!hasItem || !seconds.isFinite()) {
            completion?.invoke(false)
            return
        }
        val target = clamped(seconds)
        mutableState.update { it.copy(position = target) }
        reachedEnd = false
        seekGeneration += 1
        val superseded = pendingSeekCompletion
        pendingSeekCompletion = completion
        seekInProgress = true
        superseded?.invoke(false)
        player.seekTo(target.toMillis())
        completeSeekIfSettled()
    }

    /** After an error: prepare the same item again at the current position and play. */
    fun retry() {
        if (!hasItem) return
        mutableState.update { it.copy(errorMessage = null) }
        player.prepare()
        seek(position)
        play()
    }

    fun dismissError() {
        mutableState.update { it.copy(errorMessage = null) }
    }

    fun close() {
        val hadAudio = hasItem || activationJob != null
        val superseded = unload()
        mutableState.update { State(rate = it.rate, mediaTitle = it.mediaTitle, mediaSubtitle = it.mediaSubtitle) }
        updateScreenAwake()
        if (owner.value === this) owner.value = null
        superseded?.invoke(false)
        if (hadAudio && owner.value == null) {
            scope.launch(start = CoroutineStart.ATOMIC) {
                withContext(NonCancellable) { audioSession.deactivate() }
            }
        }
    }

    /** Takes the file away from the player; returns the completion of the seek that will not settle any more. */
    private fun unload(): ((Boolean) -> Unit)? {
        activationGeneration += 1
        activationJob?.cancel()
        activationJob = null
        sessionReady = false
        seekGeneration += 1
        observationGeneration += 1
        seekInProgress = false
        reachedEnd = false
        tickJob?.cancel()
        tickJob = null
        val superseded = pendingSeekCompletion
        pendingSeekCompletion = null
        player.stop()
        player.clearMediaItems()
        currentItem = null
        playbackRange = null
        didReachEnd = null
        return superseded
    }

    /** Close, release the player and cancel the scope; the controller cannot be used afterwards. */
    fun release() {
        close()
        player.removeListener(listener)
        player.release()
        activeControllers.remove(this)
        updateScreenAwake()
        scope.cancel()
    }

    private fun playImmediately(rate: PlaybackRate) {
        player.playbackParameters = PlaybackParameters(rate.value)
        player.play()
    }

    private fun startTicker(generation: Int) {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MILLIS)
                tick(generation)
            }
        }
    }

    private fun tick(generation: Int) {
        if (observationGeneration != generation || !isCurrentItem() || seekInProgress) return
        val seconds = player.currentPosition.toSeconds()
        mutableState.update { it.copy(position = clamped(seconds), mediaDuration = durationSeconds()) }
        val end = playbackRange?.endInclusive ?: return
        if (wantsToPlay && position >= end - END_TOLERANCE) finishPlayback(generation)
    }

    private fun completeSeekIfSettled() {
        if (!seekInProgress) return
        val finished = when (player.playbackState) {
            Player.STATE_READY, Player.STATE_ENDED -> true
            Player.STATE_IDLE -> if (player.playerError != null) false else return
            else -> return
        }
        seekInProgress = false
        val actual = player.currentPosition.toSeconds()
        mutableState.update { it.copy(position = clamped(actual)) }
        if (wantsToPlay && sessionReady) playImmediately(selectedRate)
        val completion = pendingSeekCompletion
        pendingSeekCompletion = null
        completion?.invoke(finished)
    }

    private fun finishPlayback(generation: Int) {
        if (observationGeneration != generation || !isCurrentItem()) return
        player.pause()
        reachedEnd = true
        val end = playbackRange?.endInclusive ?: clamped(player.currentPosition.toSeconds())
        mutableState.update { it.copy(wantsToPlay = false, isPlaying = false, position = end) }
        updateScreenAwake()
        didReachEnd?.invoke()
    }

    private fun refreshDuration() {
        if (!hasItem) return
        mutableState.update { it.copy(mediaDuration = durationSeconds()) }
    }

    private fun durationSeconds(): Double? = player.duration.takeIf { it != C.TIME_UNSET }?.toSeconds()

    private fun isCurrentItem(): Boolean = currentItem != null && player.currentMediaItem == currentItem

    private val isAtEnd: Boolean
        get() {
            val end = playbackRange?.endInclusive ?: state.value.mediaDuration ?: return false
            return position >= end - END_TOLERANCE
        }

    private fun clamped(seconds: Double): Double {
        val range = playbackRange
        return when {
            !seconds.isFinite() -> range?.start ?: 0.0
            range == null -> max(0.0, seconds)
            else -> seconds.coerceIn(range.start, range.endInclusive)
        }
    }

    companion object {
        const val DEFAULT_TITLE = "Language Learner"
        const val SKIP_INTERVAL = 10.0
        private const val TICK_MILLIS = 200L
        private const val END_TOLERANCE = 0.03
        private const val MILLIS_PER_SECOND = 1000.0

        private val owner = MutableStateFlow<PlaybackController?>(null)
        private val screenAwake = MutableStateFlow(false)
        private val activeControllers: MutableSet<PlaybackController> =
            Collections.newSetFromMap(IdentityHashMap())

        /** The controller the system media surfaces mirror; `null` when nothing has been started. */
        val nowPlaying: StateFlow<PlaybackController?> = owner.asStateFlow()

        /** True while an owner outputs sound: the UI keeps the screen on, as `isIdleTimerDisabled` did. */
        val keepScreenOn: StateFlow<Boolean> = screenAwake.asStateFlow()

        /** A system command (notification, lock screen, Bluetooth, focus loss) for the "now playing" owner. */
        fun performRemote(action: RemoteAction) {
            val target = owner.value ?: return
            when (action) {
                RemoteAction.Play -> target.remotePlay?.invoke() ?: target.play()
                RemoteAction.Pause -> target.remotePause?.invoke() ?: target.pause()
                RemoteAction.Toggle -> performRemote(if (target.wantsToPlay) RemoteAction.Pause else RemoteAction.Play)
                is RemoteAction.Seek -> target.remoteSeekTo(action.relative + target.state.value.clipStart)
                is RemoteAction.Skip -> target.remoteSeekTo(target.clamped(target.position + action.interval))
            }
        }

        private fun PlaybackController.remoteSeekTo(seconds: Double) {
            remoteSeek?.invoke(seconds) ?: seek(seconds)
        }

        private fun updateScreenAwake() {
            screenAwake.value = activeControllers.any { it.wantsToPlay && it.player.isPlaying }
        }

        private fun validRange(range: ClosedFloatingPointRange<Double>?): ClosedFloatingPointRange<Double>? {
            if (range == null || !range.start.isFinite() || !range.endInclusive.isFinite()) return null
            if (range.start < 0 || range.endInclusive <= range.start) return null
            return range
        }

        private fun Double.toMillis(): Long = (this * MILLIS_PER_SECOND).roundToLong()

        private fun Long.toSeconds(): Double = this / MILLIS_PER_SECOND
    }
}
