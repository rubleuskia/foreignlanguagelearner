package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.text.SearchQuery
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyState
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.Collator
import java.util.UUID
import javax.inject.Inject

enum class LibraryFilter { ALL, IN_PROGRESS, READ }

/** A pending "Delete “…”?" alert: the books and how many dictionary phrases go with them. */
data class PendingDeletion(val items: List<LearningItemEntity>, val phraseCount: Int)

data class LibraryUiState(
    val loaded: Boolean = false,
    val items: List<LearningItemEntity> = emptyList(),
    val phraseCounts: Map<UUID, Int> = emptyMap(),
    /** Catalog books that were added with Premium and do not open now that it has ended: the shelf marks them. */
    val locked: Set<UUID> = emptySet(),
    val vocabulary: ReadingVocabularyState = ReadingVocabularyState(),
    val recent: LearningItemEntity? = null,
    val search: String = "",
    val filter: LibraryFilter = LibraryFilter.ALL,
    val sortByTitle: Boolean = false,
    val pendingDeletion: PendingDeletion? = null,
    val error: LocalizableMessage? = null,
) {
    val isEmpty: Boolean get() = loaded && items.isEmpty()

    /** The shelf after search, filter and sort (`BookLibraryShelfContent.filtered`). */
    val filtered: List<LearningItemEntity>
        get() {
            val collator = Collator.getInstance()
            val query = SearchQuery(search)
            val values = items.filter { item ->
                if (!query.matches(item.title)) return@filter false
                val completed = item.isBookCompleted || item.readingProgress >= 1
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.IN_PROGRESS -> item.isInProgress
                    LibraryFilter.READ -> completed
                }
            }
            return if (sortByTitle) values.sortedWith { a, b -> collator.compare(a.title, b.title) } else values
        }

    val showsContinueReading: Boolean
        get() = SearchQuery(search).isEmpty && filter != LibraryFilter.READ && recent != null
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val services: ProfileServices,
    private val startup: LibraryStartup,
) : ViewModel() {
    private val repository: LibraryRepository get() = services.entry.libraryRepository()
    private val controls = MutableStateFlow(LibraryUiState())

    val state: StateFlow<LibraryUiState> = combine(
        controls,
        repository.observeItems(),
        repository.observePhraseCounts(),
        services.entry.vocabulary().state,
        startup.error,
    ) { local, items, counts, vocabulary, startupError ->
        val sorted = items.sortedByDescending { it.createdAt }
        local.copy(
            loaded = true,
            items = sorted,
            phraseCounts = counts,
            vocabulary = vocabulary,
            recent = LearningItemEntity.continueReading(sorted),
            error = local.error ?: startupError,
        )
    }.combine(services.entry.catalogBookLocks().closed) { state, closed -> state.copy(locked = closed.keys) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), LibraryUiState())

    fun bookDirectory(id: UUID): File = repository.bookDirectory(id)

    fun setSearch(value: String) = controls.update { it.copy(search = value) }

    fun setFilter(value: LibraryFilter) = controls.update { it.copy(filter = value) }

    fun setSortByTitle(value: Boolean) = controls.update { it.copy(sortByTitle = value) }

    fun requestDeletion(items: List<LearningItemEntity>) {
        viewModelScope.launch {
            val count = repository.deletedPhraseCount(items.map { it.id })
            controls.update { it.copy(pendingDeletion = PendingDeletion(items, count)) }
        }
    }

    fun cancelDeletion() = controls.update { it.copy(pendingDeletion = null) }

    fun confirmDeletion() {
        val pending = controls.value.pendingDeletion ?: return
        controls.update { it.copy(pendingDeletion = null) }
        viewModelScope.launch {
            try {
                repository.delete(pending.items.map { it.id })
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                controls.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    /** The "Could not count words · Retry" badge rebuilds the whole index. */
    fun rebuildVocabulary() {
        viewModelScope.launch { services.entry.vocabulary().rebuildLibrary(repository.items()) }
    }

    fun retryVocabulary() {
        viewModelScope.launch { services.entry.vocabulary().start() }
    }

    fun clearError() {
        controls.update { it.copy(error = null) }
        startup.clearError()
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
