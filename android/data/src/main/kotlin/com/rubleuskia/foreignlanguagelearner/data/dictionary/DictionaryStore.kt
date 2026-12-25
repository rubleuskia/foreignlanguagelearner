package com.rubleuskia.foreignlanguagelearner.data.dictionary

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryText
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.di.launchToTheEnd
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/** A dictionary write that could not be applied; `error` is the `core` code the screens localise. */
class DictionaryStoreException(val error: ContextAnalysisError) :
    Exception(error.userMessage),
    LocalizableFailure {
    override val text = LocalizableMessage(error.userMessage)
}

/** The rows hidden by the "Deleted “…” · Undo" toast until it commits (`DictionaryDeletion` on iOS). */
data class PendingDeletion(val id: UUID = UUID.randomUUID(), val ids: Set<UUID>, val title: String)

/**
 * Every write to `dictionary_entries` the screens make, over the Room DAO: adding a selection, deleting with an
 * undo window, levels, translations, notes, preferred sense and manual audio bounds. Queries that filter and group
 * the list are the pure functions of [DictionaryListing]; the translation queue is the coordinators' business.
 */
class DictionaryStore(
    private val database: ProfileDatabase,
    private val settings: ProfileSettings?,
    private val levelChanges: LevelChangeSink,
    private val scope: CoroutineScope,
) {
    private val entries get() = database.dictionaryEntries()
    private val deletion = MutableStateFlow<PendingDeletion?>(null)
    private val deletionLock = Mutex()
    private var deletionTimer: Job? = null

    /** The deletion waiting for its undo window to pass. */
    val pendingDeletion: StateFlow<PendingDeletion?> = deletion.asStateFlow()

    fun observeAll(): Flow<List<DictionaryEntryEntity>> = entries.observeAll()

    fun observe(id: UUID): Flow<DictionaryEntryEntity?> = entries.observe(id)

    suspend fun get(id: UUID): DictionaryEntryEntity? = entries.get(id)

    suspend fun all(): List<DictionaryEntryEntity> = entries.all()

    fun observeItems(): Flow<List<LearningItemEntity>> = database.learningItems().observeAll()

    suspend fun items(): List<LearningItemEntity> = database.learningItems().all()

    /** The saved phrase with the same normalized text and language (`ReaderSelectionDock.prepare`), if any. */
    suspend fun existing(text: String, sourceLanguageCode: String): DictionaryEntryEntity? {
        val normalized = DictionaryText.normalized(text)
        val language = SourceLanguage.canonical(sourceLanguageCode)
        return entries.all().firstOrNull {
            it.text == normalized && SourceLanguage.canonical(it.sourceLanguageCode) == language
        }
    }

    /**
     * `DictionaryEntry(text:item:segmentIndex:context:audioStart:audioEnd:sourceTrackID:)` from a reader selection:
     * the phrase, its UTF-16 context selection, the audio ranges and the track. Translation starts `pending`.
     */
    suspend fun addFromSelection(preview: SelectionTranslationPreview): DictionaryEntryEntity {
        val item = database.learningItems().get(preview.sourceItemID)
            ?: throw DictionaryStoreException(ContextAnalysisError.INVALID_CONTEXT)
        val record = DictionaryEntryRecord.new(
            text = preview.selectedText,
            sourceItemID = item.id,
            sourceTitle = item.title,
            sourceLanguageCode = preview.sourceLanguageCode,
            segmentIndex = preview.segmentIndex,
            contextText = preview.context?.text,
            contextSelectionLocation = preview.context?.selection?.location,
            contextSelectionLength = preview.context?.selection?.length,
            audioStart = preview.audioRange?.start,
            audioEnd = preview.audioRange?.endInclusive,
            sourceTrackID = preview.sourceTrackID,
        ).copy(
            targetLanguageCode = preview.targetLanguageCode,
            phraseAudioStart = preview.phraseAudioRange?.start,
            phraseAudioEnd = preview.phraseAudioRange?.endInclusive,
        )
        val entity = record.toEntity()
        entries.upsert(entity)
        return entity
    }

    suspend fun insert(entry: DictionaryEntryEntity) = entries.upsert(entry)

    /** Re-reads the entry and stores [change] of it; `null` when the entry is gone. */
    suspend fun update(id: UUID, change: (DictionaryEntryEntity) -> DictionaryEntryEntity): DictionaryEntryEntity? {
        val entry = entries.get(id) ?: return null
        val updated = change(entry)
        if (updated != entry) entries.upsert(updated)
        return updated
    }

    /** Deletes now: the row and its listening miss (`DictionaryEntryPage.delete`). */
    suspend fun delete(id: UUID) = deleteAll(setOf(id))

    suspend fun deleteAll(ids: Collection<UUID>) {
        database.withTransaction { ids.forEach { entries.deleteById(it) } }
        val store = settings?.store ?: return
        val snapshot = PreferenceSnapshot.of(store)
        ids.forEach { ListeningMisses.remove(it, snapshot) }
        snapshot.commit(store)
    }

    /** Hides the entry and deletes it after [UNDO_WINDOW_MILLIS] unless [undoDeletion] runs; commits a previous one. */
    suspend fun scheduleDeletion(entry: DictionaryEntryEntity) {
        deletionLock.withLock {
            deletion.value?.let { commit(it) }
            val pending = PendingDeletion(ids = setOf(entry.id), title = entry.text)
            deletion.value = pending
            deletionTimer = scope.launch {
                delay(UNDO_WINDOW_MILLIS)
                deletionLock.withLock { commit(pending) }
            }
        }
    }

    suspend fun undoDeletion() = deletionLock.withLock {
        deletionTimer?.cancel()
        deletionTimer = null
        deletion.value = null
    }

    /** Deletes the pending entries now (the screen leaves, the profile closes). */
    suspend fun commitPendingDeletion() = deletionLock.withLock { deletion.value?.let { commit(it) } }

    /** [commitPendingDeletion] from a scope that is closing, such as a view model's `onCleared`; a closing profile waits. */
    fun commitPendingDeletionLater() {
        if (deletion.value != null) scope.launchToTheEnd { commitPendingDeletion() }
    }

    private suspend fun commit(pending: PendingDeletion) {
        if (deletion.value?.id != pending.id) return
        // The timer commits itself: cancelling it here would abort the delete that follows.
        deletionTimer?.takeIf { it !== currentCoroutineContext()[Job] }?.cancel()
        deletionTimer = null
        // The rows are deleted before they stop being hidden, so the list never shows them again for a frame.
        deleteAll(pending.ids)
        deletion.value = null
    }

    /** `saveLevel`: level 1–4 with a fresh `levelChangedAt`, recorded through the [LevelChangeSink]. */
    suspend fun setLevel(id: UUID, level: Int, origin: String = ORIGIN_MANUAL): DictionaryEntryEntity? {
        if (level !in LearningLevel.NEW..LearningLevel.LEARNT) return entries.get(id)
        val entry = entries.get(id) ?: return null
        if (entry.learningLevel == level) return entry
        val updated = entry.copy(learningLevel = level, levelChangedAt = Instant.now())
        entries.upsert(updated)
        levelChanges.levelChanged(updated, from = entry.learningLevel, origin = origin)
        return updated
    }

    suspend fun promote(id: UUID, origin: String = ORIGIN_MANUAL): DictionaryEntryEntity? {
        val entry = entries.get(id) ?: return null
        return setLevel(id, LearningLevel.adjusted(entry.learningLevel, correct = true), origin)
    }

    suspend fun demote(id: UUID, origin: String = ORIGIN_MANUAL): DictionaryEntryEntity? {
        val entry = entries.get(id) ?: return null
        return setLevel(id, LearningLevel.adjusted(entry.learningLevel, correct = false), origin)
    }

    /** A translation typed by the user: origin `manual`, a new revision so a running job cannot overwrite it. */
    suspend fun saveTranslation(id: UUID, text: String): DictionaryEntryEntity? {
        val value = SwiftText.trimWhitespaceAndNewlines(text)
        if (value.isEmpty()) return entries.get(id)
        return update(id) {
            it.copy(
                translationRevision = it.translationRevision + 1,
                translationText = value,
                translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
                translationUpdatedAt = Instant.now(),
                translationStatusRaw = TranslationStatus.READY.rawValue,
                translationErrorCode = null,
            )
        }
    }

    /** The preferred sense and the note; blank values clear the fields (`saveInterpretation`). */
    suspend fun saveInterpretation(id: UUID, sense: String?, note: String?): DictionaryEntryEntity? = update(id) {
        it.copy(
            selectedSenseText = sense?.let(SwiftText::trimWhitespaceAndNewlines)?.takeIf(String::isNotEmpty),
            userNote = note?.let(SwiftText::trimWhitespaceAndNewlines)?.takeIf(String::isNotEmpty),
        )
    }

    /** Manual bounds of the selection or the whole phrase; `null` bounds restore the automatic ones. */
    suspend fun saveManualAudioBounds(
        id: UUID,
        mode: PhraseAudioMode,
        bounds: PhraseAudioBoundaryRules.Bounds?,
    ): DictionaryEntryEntity? = update(id) {
        if (mode == PhraseAudioMode.SENTENCE) {
            it.copy(manualPhraseAudioStart = bounds?.start, manualPhraseAudioEnd = bounds?.end)
        } else {
            it.copy(manualAudioStart = bounds?.start, manualAudioEnd = bounds?.end)
        }
    }

    companion object {
        const val UNDO_WINDOW_MILLIS = 4_000L
        const val ORIGIN_MANUAL = "manual"
    }
}
