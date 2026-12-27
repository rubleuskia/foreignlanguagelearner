package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.repository.BookChapter
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BookVocabularySummary
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingCompletionService
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingScope
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyState
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** `provenance.json` of a catalog book, shown as "Source and license" (`CatalogSourceInfoView`). */
@Serializable
data class ProvenanceInfo(
    val provider: String,
    val url: String,
    val originalNotices: String? = null,
    val narration: List<Narration> = emptyList(),
) {
    @Serializable
    data class Narration(val artist: String, val director: String)

    val artists: String get() = narration.map { it.artist }.filter { it.isNotEmpty() }.toSortedSet().joinToString(", ")
    val directors: String get() = narration.map { it.director }.filter { it.isNotEmpty() }.toSortedSet().joinToString(
        ", ",
    )
    val isWolneLektury: Boolean get() = url.startsWith("https://wolnelektury.pl/")
}

/** The read/unread word counts of a book: "Read words: N" needs an analysis of the completed scopes. */
data class ReadWords(val count: Int?, val failed: Boolean)

data class BookDetailUiState(
    val item: LearningItemEntity? = null,
    val missing: Boolean = false,
    val vocabulary: ReadingVocabularyState = ReadingVocabularyState(),
    val summary: BookVocabularySummary? = null,
    val phrases: Int = 0,
    val phraseTotal: Int = 0,
    val readWords: ReadWords = ReadWords(null, failed = false),
    val provenance: ProvenanceInfo? = null,
    val unreadFirst: Boolean = false,
    val chapters: List<BookChapter> = emptyList(),
    val error: LocalizableMessage? = null,
) {
    val orderedChapters: List<BookChapter>
        get() = if (unreadFirst) chapters.filter { !it.completed } + chapters.filter { it.completed } else chapters
}

@HiltViewModel(assistedFactory = BookDetailViewModel.Factory::class)
class BookDetailViewModel @AssistedInject constructor(
    @Assisted val itemID: UUID,
    private val services: ProfileServices,
    private val gate: CatalogBookGate,
) : ViewModel() {
    /** The item comes from the caller, not the route: the wide library hosts the page beside the shelf. */
    @AssistedFactory
    interface Factory {
        fun create(itemID: UUID): BookDetailViewModel
    }

    private val repository: LibraryRepository get() = services.entry.libraryRepository()
    private val vocabulary: ReadingVocabularyStore get() = services.entry.vocabulary()
    private val local = MutableStateFlow(BookDetailUiState())
    private var analysisKey: String? = null

    val state: StateFlow<BookDetailUiState> = combine(
        local,
        repository.observeItem(itemID),
        services.entry.database().dictionaryEntries().observeAll(),
        vocabulary.state,
    ) { current, item, entries, vocabularyState ->
        val language = item?.sourceLanguageCode?.let(::canonical)
        current.copy(
            item = item,
            missing = item == null,
            vocabulary = vocabularyState,
            summary = item?.let { vocabularyState.bookSummaries[it.id] },
            phrases = entries.count { it.sourceItemID == itemID },
            phraseTotal = entries.count { language != null && canonical(it.sourceLanguageCode) == language },
            chapters = item?.let(repository::chapters).orEmpty(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), BookDetailUiState())

    init {
        viewModelScope.launch {
            state.map { it.item }.distinctUntilChanged { old, new -> old?.resourceRevision == new?.resourceRevision }
                .collect { item -> loadProvenance(item) }
        }
        viewModelScope.launch {
            combine(state.map { it.item }, vocabulary.state.map { it.revision }) { item, revision -> item to revision }
                .distinctUntilChanged()
                .collect { (item, revision) -> if (item != null) countReadWords(item, revision) }
        }
    }

    fun bookDirectory(): File = repository.bookDirectory(itemID)

    fun setUnreadFirst(value: Boolean) = local.update { it.copy(unreadFirst = value) }

    fun retryReadWords() {
        analysisKey = null
        val item = state.value.item ?: return
        viewModelScope.launch { countReadWords(item, vocabulary.revision) }
    }

    /**
     * Saves the chapter as the current position, then [onOpened] navigates to the reader. A closed catalog book keeps
     * its position: the reader's route shows the Premium page instead of the chapter.
     */
    fun openChapter(chapter: BookChapter, onOpened: () -> Unit) {
        val item = state.value.item ?: return
        viewModelScope.launch {
            try {
                val access = gate.stored(item.builtinLibraryID)
                if (access == CatalogBookAccess.State.OPEN) repository.openChapter(item, chapter)
                onOpened()
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    fun clearError() = local.update { it.copy(error = null) }

    private suspend fun loadProvenance(item: LearningItemEntity?) {
        val info = withContext(Dispatchers.IO) {
            val file = item?.let { File(repository.bookDirectory(it.id), "provenance.json") }
            if (file == null || !file.isFile || file.length() > PROVENANCE_LIMIT) return@withContext null
            runCatching { json.decodeFromString<ProvenanceInfo>(file.readText()) }.getOrNull()
        }
        local.update { it.copy(provenance = info) }
    }

    private suspend fun countReadWords(item: LearningItemEntity, revision: Int) {
        val key = "${item.resourceRevision}:$revision:${item.isBookCompleted}:" +
            item.tracks.joinToString { "${it.id}:${it.isCompleted}" } + item.parts.joinToString { "${it.id}:${it.isCompleted}" }
        if (key == analysisKey) return
        analysisKey = key
        local.update { it.copy(readWords = ReadWords(null, failed = false)) }
        try {
            val scopes: List<ReadingScope> = if (item.isBookCompleted) {
                listOf(ReadingScope.Book)
            } else {
                item.tracks.filter { it.isCompleted }.map { ReadingScope.Track(it.id) } +
                    item.parts.filter { it.isCompleted }.map { ReadingScope.Part(it.id) }
            }
            val directory = repository.bookDirectory(item.id)
            val sources = scopes.flatMap { ReadingCompletionService.sources(item, directory, it) }
            val result = vocabulary.index.analyze(sources, canonical(item.sourceLanguageCode))
            if (analysisKey == key) local.update { it.copy(readWords = ReadWords(result.words.size, failed = false)) }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            // The word count is a decoration of the detail screen: "Retry word count" takes the place of an alert.
            if (analysisKey == key) local.update { it.copy(readWords = ReadWords(null, failed = true)) }
        }
    }

    private fun canonical(code: String): String = com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage.canonical(
        code,
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val PROVENANCE_LIMIT = 2_000_000L
        val json = Json { ignoreUnknownKeys = true }
    }
}
