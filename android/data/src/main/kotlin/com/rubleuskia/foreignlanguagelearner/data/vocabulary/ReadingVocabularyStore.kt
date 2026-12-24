package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

data class VocabularyStatistics(val total: Int, val new: Int)

/** What the UI shows about the reading vocabulary: readiness, errors and per-book counts. */
data class ReadingVocabularyState(
    val revision: Int = 0,
    val ready: Boolean = false,
    val errorMessage: LocalizableMessage? = null,
    val bookSummaries: Map<UUID, BookVocabularySummary> = emptyMap(),
    val bookErrors: Map<UUID, String> = emptyMap(),
    val summariesUpdating: Boolean = false,
)

/**
 * Known words of the profile plus the disposable projection over the library.
 * Room is the sole owner of knowledge; the index is reconciled from it before counts are published.
 * The state machine copies `ReadingVocabularyStore` on iOS.
 */
class ReadingVocabularyStore(
    private val database: ProfileDatabase,
    private val bookDirectory: (UUID) -> File,
    val index: VocabularyIndex,
) {
    private val _state = MutableStateFlow(ReadingVocabularyState())
    val state: StateFlow<ReadingVocabularyState> = _state
    private val mutation = Mutex()
    private var known: Map<String, Set<String>> = emptyMap()
    private var starting = false
    private var indexedKnowledgeRevision = -1
    private val pendingKnowledge = HashMap<String, MutableSet<String>>()
    private val indexedCatalog = HashMap<UUID, String>()
    private var needsReconcile = true
    private var refreshGeneration = 0

    val ready: Boolean get() = _state.value.ready
    val revision: Int get() = _state.value.revision

    fun forms(language: String): Set<String> {
        val group = runCatching { VocabularyTokenizer.groupLanguage(language) }.getOrNull() ?: return emptySet()
        return known[group] ?: emptySet()
    }

    fun statistics(words: Set<String>, language: String): VocabularyStatistics {
        val knownForms = forms(language)
        return VocabularyStatistics(words.size, words.count { it !in knownForms })
    }

    suspend fun reload() {
        known = ReadingKnowledge.forms(database.readingVocabulary())
        needsReconcile = true
        _state.update { it.copy(revision = it.revision + 1, summariesUpdating = true) }
    }

    /** Loads knowledge and migrates pre-vocabulary completions (`readingVocabularyMigrationVersion < 1`). */
    suspend fun start() {
        if (starting) return
        starting = true
        _state.update { it.copy(ready = false, errorMessage = null) }
        var migrationTitle: String? = null
        try {
            known = ReadingKnowledge.forms(database.readingVocabulary())
            needsReconcile = true
            _state.update { it.copy(revision = it.revision + 1) }
            for (item in database.learningItems().all().filter { it.readingVocabularyMigrationVersion < 1 }) {
                migrationTitle = item.title
                migrate(item)
            }
            needsReconcile = true
            _state.update { it.copy(revision = it.revision + 1, ready = true) }
        } catch (error: CancellationException) {
            _state.update {
                it.copy(
                    errorMessage = LocalizableMessage("Updating reading vocabulary was interrupted. Retry."),
                )
            }
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            val message = LocalizableMessage(
                key = if (migrationTitle == null) {
                    "Could not update reading vocabulary: %@"
                } else {
                    "Could not update reading vocabulary for %@: %@"
                },
                arguments = listOfNotNull(migrationTitle),
                reason = error.localizableMessage,
            )
            _state.update { it.copy(errorMessage = message) }
        } finally {
            starting = false
        }
    }

    private suspend fun migrate(item: LearningItemEntity) {
        val directory = bookDirectory(item.id)
        val sources = when {
            item.isBookCompleted -> ReadingCompletionService.sources(item, directory, ReadingScope.Book)
            else -> item.tracks.filter {
                it.isCompleted
            }.flatMap { ReadingCompletionService.sources(item, directory, ReadingScope.Track(it.id)) } +
                item.parts.filter {
                    it.isCompleted
                }.flatMap { ReadingCompletionService.sources(item, directory, ReadingScope.Part(it.id)) }
        }
        val language = if (sources.isEmpty()) "" else VocabularyTokenizer.groupLanguage(item.sourceLanguageCode)
        val result = index.analyze(sources, language)
        val current = database.learningItems().get(item.id) ?: return
        val delta = result.words - forms(language)
        val blobs = ReadingKnowledge.encode(delta)
        database.withTransaction {
            ReadingKnowledge.insert(database.readingVocabulary(), blobs, language)
            database.learningItems().upsert(current.copy(readingVocabularyMigrationVersion = 1))
        }
        known = known + (language to (known[language].orEmpty() + result.words))
    }

    @Suppress("ThrowsCount")
    suspend fun prepare(item: LearningItemEntity, scope: ReadingScope): ReadingCompletionProposal {
        if (!ready) throw ReadingVocabularyException(ReadingVocabularyError.NOT_READY)
        val language = VocabularyTokenizer.groupLanguage(item.sourceLanguageCode)
        val directory = bookDirectory(item.id)
        val sources = ReadingCompletionService.sources(item, directory, scope)
        val result = index.analyze(sources, language)
        val fresh = database.learningItems().get(item.id) ?: throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        if (VocabularyTokenizer.groupLanguage(fresh.sourceLanguageCode) != language ||
            ReadingCompletionService.sources(fresh, directory, scope) != sources
        ) {
            throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        }
        return ReadingCompletionProposal(
            item.id,
            language,
            scope,
            result.words,
            result.fingerprint,
            statistics(result.words, language).new,
            sources.isNotEmpty(),
        )
    }

    /**
     * Re-checks the proposal against the current text and knowledge, then saves completion and words together.
     * The completion flags are written onto the row as it is inside the transaction, not onto the copy read before
     * the slow re-check: the playback position (`lastTrackID`, `lastPosition`) saved meanwhile must survive.
     */
    suspend fun complete(proposal: ReadingCompletionProposal) = mutation.withLock {
        if (!ready) throw ReadingVocabularyException(ReadingVocabularyError.NOT_READY)
        val item = database.learningItems().get(proposal.itemID) ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
        if (ReadingCompletionService.completed(item, proposal.scope)) return
        val fresh = prepare(item, proposal.scope)
        if (fresh.language != proposal.language || fresh.fingerprint != proposal.fingerprint || fresh.added != proposal.added ||
            statistics(fresh.words, fresh.language).new != proposal.added
        ) {
            throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        }
        val delta = fresh.words - forms(fresh.language)
        val blobs = ReadingKnowledge.encode(delta)
        database.withTransaction {
            val stored = database.learningItems().get(proposal.itemID)
                ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
            ReadingKnowledge.insert(database.readingVocabulary(), blobs, fresh.language)
            database.learningItems().upsert(completed(stored, fresh.scope).copy(readingVocabularyMigrationVersion = 1))
        }
        recordLearned(fresh.language, delta)
    }

    /** The item with the scope marked read; the scope's track or part must still exist. */
    private fun completed(item: LearningItemEntity, scope: ReadingScope): LearningItemEntity = when (scope) {
        ReadingScope.Book -> item.copy(
            isBookCompleted = true,
            tracks = item.tracks.map { it.copy(isCompleted = true) },
            parts = item.parts.map { it.copy(isCompleted = true) },
        )
        is ReadingScope.Track -> {
            if (item.tracks.none { it.id == scope.id }) {
                throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
            }
            item.copy(tracks = item.tracks.map { if (it.id == scope.id) it.copy(isCompleted = true) else it })
        }
        is ReadingScope.Part -> {
            if (item.parts.none { it.id == scope.id }) {
                throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
            }
            item.copy(parts = item.parts.map { if (it.id == scope.id) it.copy(isCompleted = true) else it })
        }
    }

    /** Commits words learned from a translation together with the caller's write, without completing anything. */
    suspend fun learnTranslated(forms: Set<String>, language: String, write: suspend () -> Unit) = mutation.withLock {
        if (!ready) throw ReadingVocabularyException(ReadingVocabularyError.NOT_READY)
        val group = VocabularyTokenizer.groupLanguage(language)
        val delta = forms - (known[group] ?: emptySet())
        val blobs = ReadingKnowledge.encode(delta)
        database.withTransaction {
            write()
            ReadingKnowledge.insert(database.readingVocabulary(), blobs, group)
        }
        if (delta.isNotEmpty()) recordLearned(group, delta)
    }

    private fun recordLearned(language: String, delta: Set<String>) {
        known = known + (language to (known[language].orEmpty() + delta))
        pendingKnowledge.getOrPut(language) { HashSet() } += delta
        _state.update { it.copy(revision = it.revision + 1, summariesUpdating = true) }
    }

    /**
     * Keeps the projection in step with the library for as long as the caller collects: [refreshLibrary] runs
     * after the store becomes ready and whenever the items' catalog keys or the knowledge [revision] change
     * (`vocabularyIndexIdentity` on iOS). A refresh superseded by a knowledge change mid-way returns early with
     * [ReadingVocabularyState.summariesUpdating] still set; the changed revision starts the refresh that clears it.
     */
    suspend fun follow(items: Flow<List<LearningItemEntity>>) {
        val passes = combine(items, _state) { list, state ->
            Pass(list, state.ready, state.revision, list.joinToString(";") { catalogKey(it) })
        }
        passes.distinctUntilChanged { old, new -> old.sameTrigger(new) }.collect { pass -> refreshLibrary(pass.items) }
    }

    private class Pass(val items: List<LearningItemEntity>, val ready: Boolean, val revision: Int, val catalog: String) {
        fun sameTrigger(other: Pass): Boolean =
            ready == other.ready && revision == other.revision && catalog == other.catalog
    }

    /** Brings the projection up to date with knowledge and the given items, then publishes per-book counts. */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    suspend fun refreshLibrary(items: List<LearningItemEntity>) {
        if (!ready) return
        refreshGeneration += 1
        val generation = refreshGeneration
        val expectedRevision = revision
        val knowledge = known
        val pending = pendingKnowledge.mapValues { it.value.toSet() }
        _state.update { it.copy(summariesUpdating = true) }
        try {
            if (indexedKnowledgeRevision != expectedRevision) {
                if (needsReconcile) {
                    index.reconcile(knowledge)
                } else {
                    for ((language, delta) in pending) if (delta.isNotEmpty()) index.learn(delta, language)
                }
                val summaries = index.summaries()
                if (revision != expectedRevision || generation != refreshGeneration) return
                _state.update { it.copy(bookSummaries = summaries) }
                indexedKnowledgeRevision = expectedRevision
                for ((language, forms) in pending) pendingKnowledge[language]?.removeAll(forms)
                needsReconcile = false
            }
            val ids = items.mapTo(HashSet()) { it.id }
            _state.update { state ->
                state.copy(
                    bookSummaries = state.bookSummaries.filterKeys {
                        it in ids
                    },
                    bookErrors = state.bookErrors.filterKeys { it in ids },
                )
            }
            for (item in items) {
                val id = item.id
                val catalogKey = catalogKey(item)
                val current = _state.value
                if (indexedCatalog[id] == catalogKey && current.bookSummaries[id] != null && current.bookErrors[id] == null) continue
                try {
                    val sources = ReadingCompletionService.sources(item, bookDirectory(id), ReadingScope.Book)
                    val summary = index.indexBook(
                        id,
                        VocabularyTokenizer.groupLanguage(item.sourceLanguageCode),
                        sources,
                    )
                    if (revision != expectedRevision || generation != refreshGeneration) return
                    _state.update {
                        it.copy(
                            bookSummaries = it.bookSummaries + (id to summary),
                            bookErrors = it.bookErrors - id,
                        )
                    }
                    indexedCatalog[id] = catalogKey
                } catch (error: CancellationException) {
                    throw error
                } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                    if (generation != refreshGeneration) return
                    _state.update {
                        it.copy(
                            bookErrors = it.bookErrors + (id to (error.message ?: "error")),
                            bookSummaries = it.bookSummaries - id,
                        )
                    }
                }
            }
            if (revision != expectedRevision || generation != refreshGeneration) return
            index.retainBooks(ids)
            if (revision == expectedRevision && generation == refreshGeneration) {
                _state.update {
                    it.copy(summariesUpdating = false)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            if (generation != refreshGeneration) return
            _state.update { state -> state.copy(bookErrors = items.associate { it.id to (error.message ?: "error") }) }
        }
    }

    suspend fun rebuildLibrary(items: List<LearningItemEntity>) {
        refreshGeneration += 1
        _state.update { it.copy(summariesUpdating = true) }
        try {
            index.reset()
            indexedKnowledgeRevision = -1
            indexedCatalog.clear()
            needsReconcile = true
            _state.update { it.copy(bookSummaries = emptyMap(), bookErrors = emptyMap()) }
            refreshLibrary(items)
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { state -> state.copy(bookErrors = items.associate { it.id to (error.message ?: "error") }) }
        }
    }

    companion object {
        fun catalogKey(item: LearningItemEntity): String =
            "${item.id}:${item.sourceLanguageCode}:${item.transcriptFilename}:" +
                item.tracks.joinToString("|") { "${it.id}:${it.subtitleFilename ?: ""}" }
    }
}
