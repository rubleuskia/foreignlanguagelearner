package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.Context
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
import com.rubleuskia.foreignlanguagelearner.ui.reader.DockState
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderDictionaryActions
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderMessage
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderSelectionActions
import com.rubleuskia.foreignlanguagelearner.ui.reader.SelectionSource
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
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
 * leave), of `lastPlayedAt` when playing starts, and of the reading offset. The dock goes through [selection],
 * the same [ReaderDictionaryActions] as the book reader; a video has no phrase audio, so "Listen" never appears.
 */
@HiltViewModel
class YouTubeReaderViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: YouTubeServices,
    private val tracking: ActivityTracking,
    dictionary: ReaderDictionaryActions,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val route = handle.toRoute<Route.YouTubeReader>()
    val itemID: UUID = UUID.fromString(route.itemID)
    private val repository: LibraryRepository get() = services.entry.libraryRepository()
    private var player: YouTubePlayer? = null
    private var shownRevision: String? = null
    private val mutableMessage = MutableStateFlow<ReaderMessage?>(null)

    /** A rejected dock action ("The transcript changed…"), shown in an alert. */
    val message: StateFlow<ReaderMessage?> = mutableMessage

    val selection = ReaderSelectionActions(
        scope = viewModelScope,
        dictionary = dictionary,
        phrasePlayer = { error("The YouTube reader has no phrase audio") },
        bookDirectory = { services.entry.libraryPaths().bookDirectory(it) },
        source = { content.value?.let { SelectionSource(it.item, it.document, track = null, timed = false) } },
        onMessage = { mutableMessage.value = it },
    )

    val dock: StateFlow<DockState> get() = selection.dock

    val content: StateFlow<YouTubeReaderContent?> = repository.observeItem(itemID)
        .distinctUntilChanged { old, new -> old?.resourceRevision == new?.resourceRevision }
        .onEach { item ->
            val revision = item?.resourceRevision
            if (shownRevision != null && shownRevision != revision) {
                // New subtitles: the selection and the place belonged to the old text.
                selection.clear()
                readingOffset = null
            }
            shownRevision = revision
        }
        .map { item ->
            item?.let {
                val document = TranscriptDocument(it.segments)
                YouTubeReaderContent(it, document, ReaderText.of(document))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** The player of this visit: created on the saved position once the item is known; `null` for another kind of item. */
    suspend fun player(): YouTubePlayer? {
        val item = content.first { it != null }!!.item
        player?.let { return it }
        val videoID = item.youtubeVideoID ?: return null
        return YouTubePlayer(context, videoID, item.lastPosition).also {
            player = it
            observe(it.playback)
        }
    }

    fun dismissMessage() {
        mutableMessage.value = null
    }

    /** The screen is shown; after a rotation the video may still be playing. */
    fun startReading() {
        if (player?.playback?.state?.value?.isPlaying == true) {
            tracking.startListening(itemID)
        } else {
            tracking.startReading(itemID)
        }
    }

    /** The screen is hidden, or [returns] at once in another configuration: a place the player reported is saved. */
    fun stopReading(returns: Boolean) {
        tracking.stop()
        val player = player ?: return
        player.leave(returns)
        viewModelScope.launch { savePosition(player.playback.state.value, force = true) }
    }

    /** The place on the screen in this visit, for a screen built again (a rotation); `null` until the text moved. */
    var readingOffset: Int? = null
        private set

    /** The text moved; only a place the reader went to on their own is saved, the audio's place is the position. */
    fun onReadingOffsetChanged(offset: Int, following: Boolean) {
        readingOffset = offset
        if (following) return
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

    override fun onCleared() {
        selection.release()
        player?.release()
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
