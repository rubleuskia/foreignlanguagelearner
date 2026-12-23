package com.rubleuskia.foreignlanguagelearner.library

import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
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
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What `ContentView.task` does on iOS when the library appears: finish journaled file transactions, load the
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

    private suspend fun run(active: ProfileScopeManager.ActiveProfile) {
        val entry = active.entry
        val vocabulary = entry.vocabulary()
        try {
            entry.recovery().recover()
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
