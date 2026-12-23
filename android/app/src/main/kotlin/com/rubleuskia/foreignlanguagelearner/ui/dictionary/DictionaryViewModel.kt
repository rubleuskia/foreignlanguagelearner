package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundPool
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryFilter
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryGroup
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryListing
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DueLabel
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NextReady
import com.rubleuskia.foreignlanguagelearner.data.dictionary.PendingDeletion
import com.rubleuskia.foreignlanguagelearner.data.dictionary.learningEntry
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** An unfinished practice round of the active language: answered and total phrases. */
data class RoundProgress(val answered: Int, val total: Int)

/** What the user controls on the Dictionary tab. */
data class DictionaryControls(
    val filter: DictionaryFilter = DictionaryFilter.ALL,
    val search: String = "",
    val groupByBook: Boolean = false,
    val error: String? = null,
)

/** Everything `DictionaryView` derives from the entries, already computed so the screen only draws. */
data class DictionaryUiState(
    val loaded: Boolean = false,
    val controls: DictionaryControls = DictionaryControls(),
    val languages: List<SourceLanguage> = emptyList(),
    val activeLanguage: String = SourceLanguage.polish.code,
    val total: Int = 0,
    val visible: List<DictionaryEntryEntity> = emptyList(),
    val groups: List<DictionaryGroup> = emptyList(),
    val levelCounts: Map<Int, Int> = emptyMap(),
    val filterCounts: Map<DictionaryFilter, Int> = emptyMap(),
    val dueLabels: Map<UUID, DueLabel> = emptyMap(),
    val roundAvailable: Int = 0,
    val unfinishedRound: RoundProgress? = null,
    val nextReady: NextReady = NextReady.AddPhrases,
    val pendingDeletion: PendingDeletion? = null,
) {
    val isEmpty: Boolean get() = loaded && total == 0
    val filter: DictionaryFilter get() = controls.filter
    val search: String get() = controls.search

    companion object {
        /** The pure derivation, shared with the unit test. */
        @Suppress("LongParameterList")
        fun build(
            entries: List<DictionaryEntryEntity>,
            items: List<LearningItemEntity>,
            storedLanguage: String?,
            controls: DictionaryControls,
            preferences: PreferenceStore,
            pendingDeletion: PendingDeletion? = null,
            now: Instant = Instant.now(),
        ): DictionaryUiState {
            val languages = SourceLanguage.filterGroups(
                items.map { it.sourceLanguageCode },
                entries.map { it.sourceLanguageCode },
            )
            val active = SourceLanguage.resolvedActive(storedLanguage ?: SourceLanguage.polish.code, languages)
            val inLanguage = DictionaryListing.inLanguage(entries, active)
            val hidden = pendingDeletion?.ids.orEmpty()
            val shown = inLanguage.filter { it.id !in hidden }
            val visible = DictionaryListing.visible(
                shown,
                controls.filter,
                controls.search,
                now = now,
                preferences = preferences,
            )
            val learning = shown.map { it.learningEntry() }
            val round = LearningRoundCheckpoint.peek(active, learning, preferences)
            return DictionaryUiState(
                loaded = true,
                controls = controls,
                languages = languages,
                activeLanguage = active,
                total = shown.size,
                visible = visible,
                groups = DictionaryListing.groups(visible),
                levelCounts = DictionaryListing.levelCounts(shown),
                filterCounts = DictionaryFilter.entries.associateWith { it.count(shown, now, preferences) },
                dueLabels = visible.associate { it.id to DictionaryListing.dueLabel(it, now, preferences) },
                roundAvailable = LearningRoundPool.availableCount(learning, now = now, preferences = preferences),
                unfinishedRound = round?.let {
                    RoundProgress(
                        it.selectedIDs.size - it.pendingIDs.size,
                        it.selectedIDs.size,
                    )
                },
                nextReady = DictionaryListing.nextReady(shown, now, preferences),
                pendingDeletion = pendingDeletion,
            )
        }
    }
}

@HiltViewModel
class DictionaryViewModel @Inject constructor(
    private val services: ProfileServices,
    private val translation: TranslationServices,
) : ViewModel() {
    private val store: DictionaryStore get() = translation.entry.dictionaryStore()
    private val settings get() = services.entry.settings().store
    private val controls = MutableStateFlow(DictionaryControls())

    val state: StateFlow<DictionaryUiState> = combine(
        controls,
        store.observeAll(),
        store.observeItems(),
        settings.data,
        store.pendingDeletion,
    ) { local, entries, items, preferences, deletion ->
        DictionaryUiState.build(
            entries = entries,
            items = items,
            storedLanguage = preferences[stringPreferencesKey(SourceLanguage.ACTIVE_KEY)],
            controls = local,
            preferences = PreferenceSnapshot.of(settings),
            pendingDeletion = deletion,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), DictionaryUiState())

    init {
        // What `DictionaryTranslationCoordinator.recover` does at profile start on iOS; once per profile.
        viewModelScope.launch { translation.entry.dictionaryTranslation().recover() }
    }

    fun setFilter(value: DictionaryFilter) = controls.update { it.copy(filter = value) }

    fun setSearch(value: String) = controls.update { it.copy(search = value) }

    fun setGroupByBook(value: Boolean) = controls.update { it.copy(groupByBook = value) }

    fun setActiveLanguage(code: String) {
        viewModelScope.launch {
            settings.edit { it[stringPreferencesKey(SourceLanguage.ACTIVE_KEY)] = SourceLanguage.canonical(code) }
        }
    }

    /** Swipe to delete: the row disappears and the "Deleted … · Undo" toast runs its window. */
    fun delete(entry: DictionaryEntryEntity) {
        viewModelScope.launch { store.scheduleDeletion(entry) }
    }

    fun undoDelete() {
        viewModelScope.launch { store.undoDeletion() }
    }

    fun clearError() = controls.update { it.copy(error = null) }

    /** Leaving the tab commits a deletion whose toast is still showing, as iOS does on disappear. */
    override fun onCleared() = store.commitPendingDeletionLater()

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
