package com.rubleuskia.foreignlanguagelearner.catalog

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class DownloadProgress(val received: Long, val total: Long) {
    val fraction: Float get() = if (total > 0) (received.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
}

enum class BookActivity { DOWNLOADING, IMPORTING }

/** The one free book on its way into the library, and what went wrong with the last one. */
data class BuiltinDownloadState(
    /** The book being downloaded or added, and which of the two is happening. */
    val selected: String? = null,
    val activity: BookActivity = BookActivity.DOWNLOADING,
    val progress: DownloadProgress? = null,
    val error: LocalizableMessage? = null,
)

/**
 * Downloads a free book and adds it to the library in the [scope] of the profile: the learner may leave the screen
 * that asked for it, and the screen shows the same download on return. A closing profile cancels the work and waits
 * for it; the import puts its files back.
 */
class BuiltinDownloads(
    private val scope: CoroutineScope,
    private val fetch: suspend (LibraryBook, BookDownloadService.Progress) -> File,
    private val add: suspend (File, LibraryBook) -> LearningItemEntity,
    private val keeper: DownloadKeeper,
) {
    private val _state = MutableStateFlow(BuiltinDownloadState())
    val state: StateFlow<BuiltinDownloadState> = _state.asStateFlow()

    private val _finished = MutableSharedFlow<LearningItemEntity>(extraBufferCapacity = 1)

    /** A book as it enters the library, for the screen on display only: nobody is taken to a book added earlier. */
    val finished: SharedFlow<LearningItemEntity> = _finished.asSharedFlow()

    private var job: Job? = null

    /** The account must not change while a book is on its way. */
    val busy: Boolean get() = _state.value.selected != null

    /** Downloads, verifies and adds the book; ignored while another one is on its way. */
    fun start(book: LibraryBook) {
        if (busy) return
        _state.value = BuiltinDownloadState(selected = book.id, progress = DownloadProgress(0, book.bytes))
        job = scope.launch {
            keeper.begin()
            var file: File? = null
            try {
                file = fetch(book) { received, total ->
                    _state.update { it.copy(progress = DownloadProgress(received, if (total > 0) total else book.bytes)) }
                }
                _state.update { it.copy(activity = BookActivity.IMPORTING, progress = null) }
                _finished.tryEmit(add(file, book))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                _state.update { it.copy(error = failure.localizableMessage) }
            } finally {
                file?.delete()
                keeper.end()
            }
        }.also { job ->
            // Not in the coroutine: one cancelled before its first line never gets to a `finally`.
            job.invokeOnCompletion { _state.update { BuiltinDownloadState(error = it.error) } }
        }
    }

    /** Cancel stops a download; an import in progress finishes, as on iOS. */
    fun cancel() {
        if (_state.value.activity == BookActivity.DOWNLOADING) job?.cancel()
    }

    fun clearError() = _state.update { it.copy(error = null) }
}
