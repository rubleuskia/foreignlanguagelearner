package com.rubleuskia.foreignlanguagelearner.playback.book

import com.rubleuskia.foreignlanguagelearner.core.library.BookTimeline
import com.rubleuskia.foreignlanguagelearner.core.library.BookTimelineException
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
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
import java.util.UUID

/**
 * A multi-track audiobook on one [PlaybackController]: the global timeline, automatic advance to the next track,
 * per-track and global position bookkeeping saved through [PlaybackPositionStore] every five seconds and on close.
 * The port of `BookPlaybackController.swift`; runs on the main thread like the controller it drives.
 *
 * A book that [access] refuses is not loaded, and the system's "play" (notification, lock screen, Bluetooth) does not
 * start it: the reader may have stayed open since the book was closed. What already plays goes on until it is paused.
 */
class BookPlaybackController(
    val playback: PlaybackController,
    private val mediaLocator: BookMediaLocator,
    private val positionStore: PlaybackPositionStore,
    private val scope: CoroutineScope,
    private val access: BookPlaybackAccess = BookPlaybackAccess.OPEN,
) {
    data class State(
        val activeTrackID: String? = null,
        val localPosition: Double = 0.0,
        val globalPosition: Double = 0.0,
        val totalDuration: Double = 0.0,
        val wantsToPlay: Boolean = false,
        val isPlaying: Boolean = false,
        val rate: PlaybackRate = PlaybackRate.NORMAL,
        val error: LocalizableMessage? = null,
    )

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    val activeTrackID: String? get() = state.value.activeTrackID
    val localPosition: Double get() = state.value.localPosition
    val globalPosition: Double get() = state.value.globalPosition
    val wantsToPlay: Boolean get() = state.value.wantsToPlay
    val isPlaying: Boolean get() = playback.isPlaying
    val errorMessage: String? get() = state.value.error?.toString()
    val totalDuration: Double get() = timeline?.total ?: 0.0
    val activeTrack: LearningTrack? get() = tracks.firstOrNull { it.id == activeTrackID }

    var timeline: BookTimeline? = null
        private set

    /** Called with the track id when its audio ends; cleared by [close]. */
    var didFinishTrack: ((String) -> Unit)? = null

    private var bookTitle = ""
    private var tracks: List<LearningTrack> = emptyList()
    private var itemID: UUID? = null
    private var generation = 0
    private var positionJob: Job? = null
    private var autosaveJob: Job? = null
    private var lastSaved: PlaybackPositionSnapshot? = null

    fun open(item: BookPlaybackItem) {
        close()
        val refusal = access.refusal(item.id)
        if (refusal != null) {
            // Nothing of the book that was open before stays behind either.
            itemID = null
            tracks = emptyList()
            mutableState.update { it.copy(error = refusal) }
            return
        }
        itemID = item.id
        bookTitle = item.title
        tracks = item.tracks
        try {
            val built = BookTimeline.ofTracks(tracks)
            timeline = built
            mutableState.update { it.copy(totalDuration = built.total) }
            val track = tracks.firstOrNull { it.id == item.lastTrackID } ?: tracks.first()
            openTrack(track.id, position = track.lastPosition, shouldPlay = false)
            observePosition()
            scheduleAutosave()
        } catch (error: BookTimelineException) {
            mutableState.update { it.copy(error = error.text) }
        }
    }

    fun toggle() {
        val timeline = timeline ?: return
        if (wantsToPlay) {
            pause()
            return
        }
        mutableState.update { it.copy(wantsToPlay = true) }
        val first = tracks.firstOrNull()
        if (globalPosition >= timeline.total - END_EPSILON && first != null) {
            openTrack(first.id, position = 0.0, shouldPlay = true)
        } else {
            playback.play()
        }
    }

    fun pause() {
        mutableState.update { it.copy(wantsToPlay = false) }
        playback.pause()
    }

    fun setRate(rate: PlaybackRate) = playback.setRate(rate)

    /** Jump on the global scale: picks the track and the local time, keeping the play intent. */
    fun seek(globalSeconds: Double) {
        val timeline = timeline ?: return
        val location = try {
            timeline.location(globalSeconds)
        } catch (_: BookTimelineException) {
            return
        }
        openTrack(location.trackID, position = location.localTime, shouldPlay = wantsToPlay)
    }

    /** Seek inside the active track, as the ±10 s buttons and the system seek bar do. */
    fun seekLocal(seconds: Double) {
        val track = activeTrack ?: return
        if (!seconds.isFinite()) return
        val currentGeneration = generation
        playback.seek(seconds.coerceIn(0.0, track.duration)) { valid ->
            if (!valid || generation != currentGeneration) return@seek
            refreshPosition()
            if (wantsToPlay) playback.play()
        }
    }

    fun skip(interval: Double) = seekLocal(localPosition + interval)

    fun selectTrack(id: String) {
        if (tracks.none { it.id == id }) return
        openTrack(id, position = 0.0, shouldPlay = wantsToPlay)
    }

    /** The positions to store; `null` before a track is open, so teardown cannot overwrite a live snapshot. */
    fun snapshot(): PlaybackPositionSnapshot? {
        val id = activeTrackID ?: return null
        val timeline = timeline ?: return null
        if (tracks.none { it.id == id }) return null
        val positions = tracks.associate { track ->
            val saved = if (track.id == id) localPosition else track.lastPosition
            track.id to saved.coerceIn(0.0, track.duration)
        }
        return PlaybackPositionSnapshot(
            lastTrackID = id,
            lastPosition = timeline.globalTime(id, localPosition),
            trackPositions = positions,
        )
    }

    /** Write the current snapshot now (on leaving the screen or going to the background). */
    fun save() {
        val itemID = itemID ?: return
        val snapshot = snapshot() ?: return
        if (snapshot == lastSaved) return
        lastSaved = snapshot
        scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) { positionStore.save(itemID, snapshot) }
        }
    }

    fun retry() {
        val id = activeTrackID ?: return
        openTrack(id, position = localPosition, shouldPlay = wantsToPlay)
    }

    fun dismissError() {
        mutableState.update { it.copy(error = null) }
        playback.dismissError()
    }

    fun close() {
        save()
        generation += 1
        positionJob?.cancel()
        positionJob = null
        autosaveJob?.cancel()
        autosaveJob = null
        playback.close()
        didFinishTrack = null
        timeline = null
        lastSaved = null
        mutableState.update { State(rate = it.rate) }
    }

    /** Close and release the player; the controller cannot be used afterwards. */
    fun release() {
        close()
        playback.release()
        scope.cancel()
    }

    private fun openTrack(id: String, position: Double, shouldPlay: Boolean) {
        val itemID = itemID ?: return
        val track = tracks.firstOrNull { it.id == id } ?: return
        generation += 1
        val currentGeneration = generation
        val previous = activeTrackID
        if (previous != null) {
            tracks = tracks.map { if (it.id == previous) it.copy(lastPosition = localPosition) else it }
        }
        val local = position.coerceIn(0.0, track.duration)
        mutableState.update { it.copy(activeTrackID = id, localPosition = local, error = null) }
        playback.open(mediaLocator.mediaUri(itemID, track.mediaFilename), local) { valid ->
            if (generation != currentGeneration || activeTrackID != id) return@open
            if (!valid) {
                val failure = LocalizableMessage("Could not open %@.", track.title)
                mutableState.update { it.copy(error = failure, wantsToPlay = false) }
                return@open
            }
            if (shouldPlay && wantsToPlay) playback.play()
        }
        playback.mediaTitle = track.title
        playback.mediaSubtitle = bookTitle
        playback.remotePlay = { if (!wantsToPlay) startRemotely(itemID) }
        playback.remotePause = { pause() }
        playback.remoteSeek = { seekLocal(it) }
        playback.didReachEnd = { handleEnd(currentGeneration, id) }
        refreshPosition()
    }

    /** "Play" of the system's media controls: the reader may be long off the screen, so the book is asked about. */
    private fun startRemotely(itemID: UUID) {
        val refusal = access.refusal(itemID)
        if (refusal == null) toggle() else mutableState.update { it.copy(error = refusal) }
    }

    private fun handleEnd(generation: Int, trackID: String) {
        if (generation != this.generation || activeTrackID != trackID) return
        val index = tracks.indexOfFirst { it.id == trackID }
        if (index < 0) return
        val duration = tracks[index].duration
        tracks = tracks.mapIndexed { i, track -> if (i == index) track.copy(lastPosition = duration) else track }
        mutableState.update { it.copy(localPosition = duration) }
        didFinishTrack?.invoke(trackID)
        if (index + 1 < tracks.size && wantsToPlay) {
            openTrack(tracks[index + 1].id, position = 0.0, shouldPlay = true)
            // "Continue" must open the chapter now playing, not the one just finished, even if the app dies before
            // the next autosave (`BookPlaybackController.snapshot(into:)` runs as soon as the item changes on iOS).
            save()
        } else {
            mutableState.update { it.copy(wantsToPlay = false) }
            refreshPosition()
        }
    }

    private fun observePosition() {
        positionJob?.cancel()
        positionJob = scope.launch {
            playback.state.collect { refreshPosition() }
        }
    }

    private fun scheduleAutosave() {
        autosaveJob?.cancel()
        autosaveJob = scope.launch {
            while (isActive) {
                delay(AUTOSAVE_MILLIS)
                save()
            }
        }
    }

    private fun refreshPosition() {
        val track = activeTrack ?: return
        val id = track.id
        val local = playback.position.coerceIn(0.0, track.duration)
        val global = try {
            timeline?.globalTime(id, local) ?: 0.0
        } catch (_: BookTimelineException) {
            0.0
        }
        val playbackState = playback.state.value
        val error = playbackState.errorMessage?.let { LocalizableMessage("%@: %@", listOf(track.title), reason = it) }
        mutableState.update {
            it.copy(
                localPosition = local,
                globalPosition = global,
                isPlaying = playbackState.isPlaying,
                rate = playbackState.rate,
                error = error ?: it.error,
            )
        }
    }

    private companion object {
        const val END_EPSILON = 0.001
        const val AUTOSAVE_MILLIS = 5_000L
    }
}
