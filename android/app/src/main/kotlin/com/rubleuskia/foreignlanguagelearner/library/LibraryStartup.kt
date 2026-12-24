package com.rubleuskia.foreignlanguagelearner.library

import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.data.db.dao.DictionaryEntryDao
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryLearningEntry
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.di.TranslationEntryPoint
import dagger.hilt.EntryPoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What `ContentView.task` does on iOS when the library appears: give dateless dictionary entries a level date
 * (`LearningCooldown.backfill`), finish journaled file transactions, recover the translation queue, load the
 * reading vocabulary, then keep the vocabulary index in step with the library. Runs once per opened profile.
 */
@Singleton
class LibraryStartup @Inject constructor(private val manager: ProfileScopeManager) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var startedFor: ProfileScopeManager.ActiveProfile? = null
    private val _error = MutableStateFlow<String?>(null)

    /** The recovery error, if any; shown once on the Library screen. */
    val error: StateFlow<String?> = _error

    fun start() {
        val active = manager.active.value ?: return
        if (startedFor === active) return
        startedFor = active
        job?.cancel()
        job = scope.launch { run(active) }
    }

    /** Forces the startup to run again for the current profile (after test fixtures replaced its data). */
    fun restart() {
        startedFor = null
        start()
    }

    /** Ends the startup of the current profile before its database and vocabulary index close (a profile switch). */
    fun stop() {
        job?.cancel()
        job = null
        startedFor = null
    }

    fun clearError() {
        _error.value = null
    }

    companion object {
        /** `LearningCooldown.backfill` at app start on iOS: entries saved before level dates existed get one now. */
        suspend fun backfillLevelDates(entries: DictionaryEntryDao, now: Instant = Instant.now()) {
            val learning = entries.all().map { DictionaryLearningEntry(it) }
            val missing = learning.filter { it.levelChangedAt == null }
            if (missing.isEmpty()) return
            LearningCooldown.backfill(learning, now) {}
            entries.upsert(
                missing.map { it.entity.copy(learningLevel = it.learningLevel, levelChangedAt = it.levelChangedAt) },
            )
        }
    }

    private suspend fun run(active: ProfileScopeManager.ActiveProfile) {
        val entry = active.entry
        val vocabulary = entry.vocabulary()
        try {
            backfillLevelDates(entry.database().dictionaryEntries())
            entry.recovery().recover()
            EntryPoints.get(active.component, TranslationEntryPoint::class.java).dictionaryTranslation().recover()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _error.value = error.message ?: error.toString()
        }
        vocabulary.start()
        val items = entry.database().learningItems().observeAll()
        combine(items, vocabulary.state.map { it.ready to it.revision }.distinctUntilChanged()) { list, _ -> list }
            .map { list -> list to list.joinToString(";") { ReadingVocabularyStore.catalogKey(it) } }
            .distinctUntilChanged { old, new -> old.second == new.second }
            .collect { (list, _) -> vocabulary.refreshLibrary(list) }
    }
}
