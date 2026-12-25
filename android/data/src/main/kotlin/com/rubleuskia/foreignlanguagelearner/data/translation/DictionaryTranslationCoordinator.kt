package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.dao.DictionaryEntryDao
import com.rubleuskia.foreignlanguagelearner.data.db.dao.LearningItemDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/**
 * The port of `DictionaryTranslationCoordinator.swift` on [OnDeviceTranslator]: one entry at a time from a FIFO
 * queue, statuses `pending → translating → ready | failed | needsDownload | unsupported`, a revision fence so an
 * edit made while a job runs is never overwritten, and `manual`/`imported` translations that no job touches.
 * One instance per open profile; the worker runs in the profile scope.
 *
 * Unlike iOS, a missing language pack never triggers a system download: the entry stays `needsDownload` until the
 * user downloads the pack from the Dictionary ([LanguageModelDownloads]); [languagePackInstalled] then queues every
 * entry of the pair still without a translation, as the pending entries on iOS translate once the pack is there.
 *
 * `needsDownload` and `unsupported` are what this device answered the last time it was asked. A profile restored from
 * another device, or a newer version of the engine, may answer otherwise, so [recover] asks again.
 */
class DictionaryTranslationCoordinator(
    private val entries: DictionaryEntryDao,
    private val items: LearningItemDao,
    private val translator: OnDeviceTranslator,
    private val scope: CoroutineScope,
) {
    data class Job(val id: UUID, val text: String, val source: String, val target: String, val revision: Int)

    private val lock = Mutex()
    private val queued = ArrayDeque<UUID>()
    private val current = MutableStateFlow<Job?>(null)
    private var draining = false
    private var recoveredFor: Any? = null

    /** The job being translated, for screens that show "Translating now". */
    val currentJob: StateFlow<Job?> = current.asStateFlow()

    /** The ids waiting behind the current job, in order. */
    suspend fun queuedIDs(): List<UUID> = lock.withLock { queued.toList() }

    suspend fun enqueue(entry: DictionaryEntryEntity) {
        if (entry.hasTranslation || entry.translationStatus == TranslationStatus.UNSUPPORTED) return
        lock.withLock {
            val active = current.value
            val activeIsCurrentRevision = active?.id == entry.id && active.revision == entry.translationRevision
            if (!activeIsCurrentRevision && entry.id !in queued) queued.addLast(entry.id)
            startDraining()
        }
    }

    suspend fun enqueue(id: UUID) {
        entries.get(id)?.let { enqueue(it) }
    }

    /** `retry`: a new revision, back to `pending`, and the entry joins the queue again. */
    suspend fun retry(entry: DictionaryEntryEntity) {
        val updated = entry.copy(
            translationRevision = entry.translationRevision + 1,
            translationErrorCode = null,
            translationStatusRaw = TranslationStatus.PENDING.rawValue,
        )
        entries.upsert(updated)
        enqueue(updated)
    }

    /** `force`: drops the stored translation and puts the entry at the head of the queue ("Translate again"). */
    suspend fun force(entry: DictionaryEntryEntity) {
        val updated = entry.copy(
            translationText = null,
            translationOriginRaw = null,
            translationStatusRaw = TranslationStatus.TRANSLATING.rawValue,
            translationErrorCode = null,
            translationUpdatedAt = null,
            translationRevision = entry.translationRevision + 1,
        )
        entries.upsert(updated)
        lock.withLock {
            queued.remove(entry.id)
            queued.addFirst(entry.id)
            // A running job for the old revision fails its fence at the next write and finishes on its own.
            startDraining()
        }
    }

    /**
     * What `recover` does when a profile opens: entries from local books get their `localSourceItemID`, jobs cut
     * off by a process death go back to `pending`, and the entries that wait for a pack or for an engine that knows
     * the pair are queued when the pack is installed or marked `needsDownload`/`unsupported` otherwise. A `failed`
     * entry waits for its "Retry". Runs once per [token] (the profile).
     */
    suspend fun recover(token: Any = this) {
        if (recoveredFor === token) return
        recoveredFor = token
        repairStoredEntries()
        for (stored in entries.all().filter { it.isWaiting }) checkAgain(stored.id)
    }

    private suspend fun repairStoredEntries() {
        val localItemIDs = items.all().map { it.id }.toSet()
        for (entry in entries.all()) {
            var updated = entry
            if (updated.localSourceItemID == null && updated.sourceItemID in localItemIDs) {
                updated = updated.copy(localSourceItemID = updated.sourceItemID)
            }
            if (updated.translationStatus == TranslationStatus.TRANSLATING) {
                updated = updated.copy(translationStatusRaw = TranslationStatus.PENDING.rawValue)
            }
            if (updated != entry) entries.upsert(updated)
        }
    }

    private suspend fun checkAgain(id: UUID) {
        val stored = entries.get(id) ?: return
        val availability = availabilityOrNull(stored.sourceLanguageCode, stored.targetLanguageCode)
        val entry = entries.get(id) ?: return
        if (!entry.isWaiting) return
        val (status, code) = when (availability) {
            LanguageAvailability.INSTALLED -> TranslationStatus.PENDING to null
            LanguageAvailability.UNSUPPORTED ->
                TranslationStatus.UNSUPPORTED to TranslationUnavailable.Reason.UNSUPPORTED_PAIR.code
            LanguageAvailability.SUPPORTED, null -> TranslationStatus.NEEDS_DOWNLOAD to null
        }
        val checked = entry.copy(translationStatusRaw = status.rawValue, translationErrorCode = code)
        if (checked != entry) entries.upsert(checked)
        if (status == TranslationStatus.PENDING) enqueue(checked)
    }

    /**
     * A pack for the pair arrived: every entry of the pair still without a translation is retried, not only the one
     * whose page started the download. What the entry says (`unsupported`, `failed`) dates from before the pack.
     */
    suspend fun languagePackInstalled(sourceLanguage: String, targetLanguage: String) {
        val source = SourceLanguage.canonical(sourceLanguage)
        val target = SourceLanguage.canonical(targetLanguage)
        val waiting = entries.all().filter {
            !it.hasTranslation &&
                it.translationStatus != TranslationStatus.TRANSLATING &&
                SourceLanguage.canonical(it.sourceLanguageCode) == source &&
                SourceLanguage.canonical(it.targetLanguageCode) == target
        }
        waiting.forEach { retry(it) }
    }

    suspend fun cancel(id: UUID) {
        lock.withLock { queued.remove(id) }
    }

    private fun startDraining() {
        if (draining) return
        draining = true
        scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val job = lock.withLock { nextJob().also { if (it == null) draining = false } } ?: return
            try {
                perform(job)
            } finally {
                lock.withLock { if (current.value == job) current.value = null }
            }
        }
    }

    private suspend fun nextJob(): Job? {
        while (queued.isNotEmpty()) {
            val id = queued.removeFirst()
            val entry = entries.get(id) ?: continue
            if (entry.hasTranslation || entry.translationStatus == TranslationStatus.UNSUPPORTED) continue
            return Job(
                id = id,
                text = entry.text,
                source = entry.sourceLanguageCode,
                target = entry.targetLanguageCode,
                revision = entry.translationRevision,
            ).also { current.value = it }
        }
        return null
    }

    private suspend fun perform(job: Job) {
        val availability = try {
            translator.availability(job.source, job.target)
        } catch (error: TranslationUnavailable) {
            fail(job, error.reason)
            return
        }
        when (availability) {
            LanguageAvailability.UNSUPPORTED -> update(job) {
                it.copy(
                    translationStatusRaw = TranslationStatus.UNSUPPORTED.rawValue,
                    translationErrorCode = TranslationUnavailable.Reason.UNSUPPORTED_PAIR.code,
                )
            }
            LanguageAvailability.SUPPORTED -> update(job) {
                it.copy(translationStatusRaw = TranslationStatus.NEEDS_DOWNLOAD.rawValue)
            }
            LanguageAvailability.INSTALLED -> translate(job)
        }
    }

    private suspend fun translate(job: Job) {
        val marked = update(job, protectUserTranslation = true) {
            it.copy(translationStatusRaw = TranslationStatus.TRANSLATING.rawValue)
        }
        if (!marked) return
        try {
            val translated = translator.translate(job.text, job.source, job.target)
            update(job, protectUserTranslation = true) {
                it.copy(
                    translationText = translated,
                    translationOriginRaw = TranslationOrigin.APPLE.rawValue,
                    translationUpdatedAt = Instant.now(),
                    translationErrorCode = null,
                    translationStatusRaw = TranslationStatus.READY.rawValue,
                )
            }
        } catch (error: CancellationException) {
            update(job) { it.copy(translationStatusRaw = TranslationStatus.PENDING.rawValue) }
            throw error
        } catch (error: TranslationUnavailable) {
            fail(job, error.reason)
        }
    }

    private suspend fun fail(job: Job, reason: TranslationUnavailable.Reason) {
        val status = when (reason) {
            TranslationUnavailable.Reason.MODEL_MISSING -> TranslationStatus.NEEDS_DOWNLOAD
            TranslationUnavailable.Reason.UNSUPPORTED_PAIR -> TranslationStatus.UNSUPPORTED
            else -> TranslationStatus.FAILED
        }
        update(job) { it.copy(translationStatusRaw = status.rawValue, translationErrorCode = reason.code) }
    }

    /**
     * Writes the change when the job is still current, the entry still exists at the job's revision and, for
     * [protectUserTranslation], nobody typed or imported a translation meanwhile. Returns whether it was written.
     */
    private suspend fun update(
        job: Job,
        protectUserTranslation: Boolean = false,
        change: (DictionaryEntryEntity) -> DictionaryEntryEntity,
    ): Boolean = lock.withLock {
        if (current.value != job) return false
        val entry = entries.get(job.id) ?: return false
        if (entry.translationRevision != job.revision) return false
        if (protectUserTranslation && entry.translationOrigin.isUserOwned) return false
        entries.upsert(change(entry))
        true
    }

    private suspend fun availabilityOrNull(source: String, target: String): LanguageAvailability? =
        try {
            translator.availability(source, target)
        } catch (error: TranslationUnavailable) {
            if (error.reason == TranslationUnavailable.Reason.UNSUPPORTED_PAIR) LanguageAvailability.UNSUPPORTED else null
        }

    private companion object {
        /** Nothing but this device's last answer keeps the entry without a translation. */
        val DictionaryEntryEntity.isWaiting: Boolean
            get() = !hasTranslation && translationStatus in WAITING

        val WAITING = setOf(TranslationStatus.PENDING, TranslationStatus.NEEDS_DOWNLOAD, TranslationStatus.UNSUPPORTED)

        val TranslationOrigin?.isUserOwned: Boolean
            get() = this == TranslationOrigin.MANUAL || this == TranslationOrigin.IMPORTED
    }
}
