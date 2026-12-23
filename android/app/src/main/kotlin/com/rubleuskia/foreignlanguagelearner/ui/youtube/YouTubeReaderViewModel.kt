package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTracking
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.YouTubeServices
import com.rubleuskia.foreignlanguagelearner.reader.ReaderText
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

/** The item with its transcript prepared for the reader; rebuilt when the resource revision changes. */
data class YouTubeReaderContent(val item: LearningItemEntity, val document: TranscriptDocument, val text: ReaderText)

/**
 * `YouTubeReaderView`: the item, the player state and the saving of the position (every 5 s of progress and on
 * leave), of `lastPlayedAt` when playing starts, and of the reading offset.
 */
@HiltViewModel
class YouTubeReaderViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: YouTubeServices,
    private val tracking: ActivityTracking,
    val dictionary: YouTubeDictionaryActions,
) : ViewModel() {
    private val route = handle.toRoute<Route.YouTubeReader>()
    val itemID: UUID = UUID.fromString(route.itemID)
    private val repository: LibraryRepository get() = services.entry.libraryRepository()
    private var playback: YouTubePlayback? = null

    val content: StateFlow<YouTubeReaderContent?> = repository.observeItem(itemID)
        .distinctUntilChanged { old, new -> old?.resourceRevision == new?.resourceRevision }
        .map { item ->
            item?.let {
                val document = TranscriptDocument(it.segments)
                YouTubeReaderContent(it, document, ReaderText.of(document))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** The player state for this visit: created on the saved position once the item is known. */
    suspend fun playback(): YouTubePlayback {
        playback?.let { return it }
        val item = content.first { it != null }!!.item
        return YouTubePlayback(item.lastPosition).also {
            playback = it
            observe(it)
        }
    }

    fun startReading() = tracking.startReading(itemID)

    fun stopReading() = tracking.stop()

    /** Leaving the screen: the position is saved when the player reported one, and the video pauses. */
    fun leave() {
        val current = playback ?: return
        current.pause()
        viewModelScope.launch { savePosition(current.state.value, force = true) }
    }

    fun saveReadingOffset(offset: Int) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val item = repository.item(itemID) ?: return@withContext
                services.entry.database().learningItems().upsert(item.copy(readingCharacterOffset = offset))
            }
        }
    }

    private fun observe(playback: YouTubePlayback) {
        viewModelScope.launch {
            playback.state.map { it.isPlaying }.distinctUntilChanged().collect { playing ->
                if (playing) {
                    repository.markPlayed(itemID)
                    tracking.startListening(itemID)
                } else {
                    tracking.startReading(itemID)
                }
            }
        }
        viewModelScope.launch {
            playback.state.collect { state -> savePosition(state, force = false) }
        }
    }

    private suspend fun savePosition(state: YouTubePlayback.State, force: Boolean) {
        if (!state.hasReceivedPosition) return
        withContext(Dispatchers.IO) {
            val item = repository.item(itemID) ?: return@withContext
            if (!force && abs(item.lastPosition - state.position) < SAVE_STEP_SECONDS) return@withContext
            services.entry.database().learningItems().upsert(
                item.copy(lastPosition = minOf(item.duration, state.position)),
            )
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SAVE_STEP_SECONDS = 5.0
    }
}
