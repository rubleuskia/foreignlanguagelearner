package com.rubleuskia.foreignlanguagelearner.ui.builtin

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.library.BuiltinLibraryIdentity
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class DownloadProgress(val received: Long, val total: Long) {
    val fraction: Float get() = if (total > 0) (received.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
}

data class BuiltinLibraryUiState(
    val loading: Boolean = true,
    val books: List<LibraryBook> = emptyList(),
    val items: List<LearningItemEntity> = emptyList(),
    val downloading: String? = null,
    val progress: DownloadProgress? = null,
    val error: String? = null,
    /** The downloaded archive, handed to the wizard as soon as the screen sees it. */
    val downloaded: Pair<LibraryBook, File>? = null,
) {
    fun existing(book: LibraryBook): LearningItemEntity? = BuiltinLibraryIdentity.existing(book.id, items)
}

/** The free catalog (`BuiltinLibraryView`): list, download with progress, open an already imported book. */
@HiltViewModel
class BuiltinLibraryViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: ProfileServices,
    private val service: BuiltinLibraryService,
) : ViewModel() {
    val featured: Boolean = handle.toRoute<Route.BuiltinLibrary>().featured
    private val local = MutableStateFlow(BuiltinLibraryUiState())
    private var download: Job? = null

    val state: StateFlow<BuiltinLibraryUiState> = combine(
        local,
        services.entry.libraryRepository().observeItems(),
    ) { state, items ->
        state.copy(items = items)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), BuiltinLibraryUiState())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            local.update { it.copy(loading = true, error = null) }
            try {
                val books = if (UiTestFixtures.isUiTesting && UiTestFixtures.BUILTIN_LIBRARY in UiTestFixtures.active) {
                    fixtureBooks()
                } else {
                    service.books()
                }
                // The empty-library entry lists the tour book first; the toolbar entry keeps the catalog order, as on iOS.
                val ordered = if (featured) books.sortedByDescending { it.id == TOUR_BOOK_ID } else books
                local.update { it.copy(loading = false, books = ordered) }
                val repository = services.entry.libraryRepository()
                BuiltinLibraryIdentity.reconcile(
                    services.entry.database(),
                    ordered.associate { it.id to it.contentFingerprint },
                    repository::bookDirectory,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(loading = false, error = error.message ?: error.toString()) }
            }
        }
    }

    fun download(book: LibraryBook) {
        if (local.value.downloading != null) return
        download = viewModelScope.launch {
            local.update { it.copy(downloading = book.id, progress = DownloadProgress(0, book.bytes), error = null) }
            try {
                val file = service.download(
                    book,
                    BookDownloadService.Progress { received, total ->
                        local.update { it.copy(progress = DownloadProgress(received, if (total > 0) total else book.bytes)) }
                    },
                )
                local.update { it.copy(downloading = null, progress = null, downloaded = book to file) }
            } catch (error: CancellationException) {
                local.update { it.copy(downloading = null, progress = null) }
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(downloading = null, progress = null, error = error.message ?: error.toString()) }
            }
        }
    }

    fun cancelDownload() {
        download?.cancel()
        download = null
    }

    /** The screen navigated to the wizard with the archive: nothing to hand over anymore. */
    fun consumeDownloaded() = local.update { it.copy(downloaded = null) }

    fun clearError() = local.update { it.copy(error = null) }

    private fun fixtureBooks(): List<LibraryBook> = UiTestFixtures.builtinBooks.map {
        LibraryBook(id = it.id, title = it.title, language = "pl", bytes = it.bytes, sha256 = "fixture")
    }

    companion object {
        const val TOUR_BOOK_ID = UiTestFixtures.TUTORIAL_BOOK_ID
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
