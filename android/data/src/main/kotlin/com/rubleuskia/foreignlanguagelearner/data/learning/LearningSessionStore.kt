package com.rubleuskia.foreignlanguagelearner.data.learning

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerUndo
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningEntry
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewState
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundPool
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.core.learning.isLearningEligible
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryLearningEntry
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryListing
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.learningEntry
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.random.Random

/** How a practice session opens: a new round of a chosen size, or the saved unfinished round (`LearningLaunch`). */
sealed interface LearningLaunch {
    data class New(val selection: LearningRoundSelection, val includeResting: Boolean) : LearningLaunch

    data object Resume : LearningLaunch
}

/** What `RoundStartSheet` derives for a language, a size and the "add resting phrases" switch. */
data class RoundStartSummary(
    val hasEntries: Boolean,
    val hasLearningEligible: Boolean,
    /** Phrases ready now, cooldowns respected. */
    val readyCount: Int,
    /** Phrases a round could hold with the resting ones added. */
    val restingCount: Int,
    /** The pool size with the switch applied: the number behind "All". */
    val availableCount: Int,
    val roundCount: Int,
    /** Level-1 phrases among the first [roundCount] of the pool. */
    val newCount: Int,
    val unfinished: LearningRoundState?,
)

/** A new round before its preview pass: the pool order, the levels at the start and the new phrases to preview. */
data class RoundSetup(
    val selection: LearningRoundSelection,
    val sourceLanguage: String,
    val initialLevels: Map<UUID, Int>,
    /** Phrases above level 1: they skip the preview and go straight into the round, in pool order. */
    val directIDs: List<UUID>,
    val preview: LearningPreviewState,
) {
    /** The round after the preview: reviews first, then the new phrases chosen for learning (`updatePreview`). */
    fun round(completed: LearningPreviewState): LearningRoundState {
        val learning = completed.learningIDs.toSet()
        val ordered = directIDs + completed.selectedIDs.filter { it in learning }
        return LearningRoundState.start(
            selection,
            ordered,
            sourceLanguage = sourceLanguage,
        ).copy(initialLevels = initialLevels)
    }
}

sealed interface LaunchOutcome {
    data class Resumed(val round: LearningRoundState) : LaunchOutcome

    data class Started(val setup: RoundSetup) : LaunchOutcome

    /** Nothing to repeat; [recoveryMessage] is the checkpoint repair notice, an English key the screen localises. */
    data class Empty(val recoveryMessage: String?) : LaunchOutcome
}

/** An accepted answer: the advanced round, the saved entry and the undo that is valid for three seconds. */
data class AnswerOutcome(
    val round: LearningRoundState,
    val entry: DictionaryEntryEntity,
    val undo: LearningAnswerUndo,
    val right: Boolean,
)

/** What the completion screen says about the next round (`LearningSessionView.nextReviewText`). */
sealed interface NextReview {
    data class ReadyNow(val count: Int) : NextReview

    data class In(val seconds: Double) : NextReview

    data object SaveMore : NextReview
}

/**
 * The practice round of one profile over the Room database and the profile DataStore: the port of the state
 * handling in `LearningSessionView.swift` and `RoundStartSheet.swift`. The pool, cooldowns, checkpoint, undo and the
 * answer transaction are the `core` objects; this class gives them the stored entries, the `ProfileDefaults` keys
 * (so a restored backup resumes its round) and the activity history, and writes every answer as one Room
 * transaction: the level row and its activity event commit together or not at all.
 *
 * Every instant the store stamps is truncated to milliseconds, the precision Room keeps (`Converters`): the undo
 * compares the level date and looks the activity event up by the date it remembers, and both must equal what is
 * read back from the database.
 */
class LearningSessionStore(
    private val database: ProfileDatabase,
    private val dictionary: DictionaryStore,
    private val settings: ProfileSettings,
    private val history: ActivityHistoryRepository,
    private val clock: () -> Instant = Instant::now,
    private val random: Random = Random.Default,
) {
    private val entries get() = database.dictionaryEntries()

    /** [clock] at the persisted precision. */
    private fun now(): Instant = clock().truncatedTo(ChronoUnit.MILLIS)

    fun observeEntries(language: String): Flow<List<DictionaryEntryEntity>> =
        dictionary.observeAll().map { DictionaryListing.inLanguage(it, language) }

    suspend fun entries(language: String): List<DictionaryEntryEntity> = DictionaryListing.inLanguage(
        dictionary.all(),
        language,
    )

    suspend fun preferences(): PreferenceSnapshot = PreferenceSnapshot.of(settings.store)

    /** The unfinished round of the language, without repairing the checkpoint (`LearningRoundCheckpoint.peek`). */
    suspend fun unfinishedRound(language: String): LearningRoundState? =
        LearningRoundCheckpoint.peek(language, entries(language).map { it.learningEntry() }, preferences())

    suspend fun summary(language: String, selection: LearningRoundSelection, includeResting: Boolean): RoundStartSummary {
        val stored = entries(language)
        val learning = stored.map { it.learningEntry() }
        val preferences = preferences()
        val current = now()
        val available = LearningRoundPool.entries(
            learning,
            ignoreCooldown = includeResting,
            now = current,
            preferences = preferences,
        )
        val ready = LearningRoundPool.availableCount(learning, now = current, preferences = preferences)
        val resting = LearningRoundPool.availableCount(learning, ignoreCooldown = true, now = current, preferences = preferences) - ready
        val roundCount = selection.count(available.size)
        return RoundStartSummary(
            hasEntries = stored.isNotEmpty(),
            hasLearningEligible = learning.any { it.isLearningEligible },
            readyCount = ready,
            restingCount = resting,
            availableCount = available.size,
            roundCount = roundCount,
            newCount = available.take(roundCount).count { it.learningLevel == LearningLevel.NEW },
            unfinished = LearningRoundCheckpoint.peek(language, learning, preferences),
        )
    }

    /**
     * Opens the session as `LearningSessionView.task` does: repairs the checkpoint, takes the recovery notice,
     * gives dateless entries a level date, then resumes the saved round or starts a new one.
     */
    suspend fun launch(language: String, launch: LearningLaunch): LaunchOutcome {
        val code = SourceLanguage.canonical(language)
        val stored = entries(code)
        val preferences = preferences()
        val saved = LearningRoundCheckpoint.load(code, stored.map { it.learningEntry() }, preferences)
        val recovery = preferences.string(LearningRoundCheckpoint.RECOVERY_KEY)
        preferences.remove(LearningRoundCheckpoint.RECOVERY_KEY)
        preferences.commit(settings.store)
        backfillLevelDates(stored)
        return when (launch) {
            LearningLaunch.Resume -> saved?.let(LaunchOutcome::Resumed) ?: LaunchOutcome.Empty(recovery)
            is LearningLaunch.New -> {
                val setup = startRound(code, launch.selection, launch.includeResting)
                if (setup.initialLevels.isEmpty()) LaunchOutcome.Empty(recovery) else LaunchOutcome.Started(setup)
            }
        }
    }

    /** Clears the language's checkpoint and splits the pool into direct phrases and the new ones to preview. */
    suspend fun startRound(language: String, selection: LearningRoundSelection, ignoreCooldown: Boolean): RoundSetup {
        val code = SourceLanguage.canonical(language)
        val preferences = preferences()
        LearningRoundCheckpoint.save(null, code, preferences)
        preferences.commit(settings.store)
        val learning = entries(code).map { it.learningEntry() }
        val current = now()
        val eligible = LearningRoundPool.entries(
            learning,
            ignoreCooldown = ignoreCooldown,
            now = current,
            preferences = preferences,
        )
        val pool = LearningRoundPool.entries(
            learning,
            limit = selection.count(eligible.size),
            ignoreCooldown = ignoreCooldown,
            now = current,
            preferences = preferences,
            random = random,
        )
        return RoundSetup(
            selection = selection,
            sourceLanguage = code,
            initialLevels = pool.associate { it.id to it.learningLevel },
            directIDs = pool.filter { it.learningLevel > LearningLevel.NEW }.map { it.id },
            preview = LearningPreviewState.start(
                selection,
                pool.filter { it.learningLevel == LearningLevel.NEW }.map { it.id },
                sourceLanguage = code,
            ),
        )
    }

    /** A preview decision; only "Move to next level" and "I know it" write (`LearningPreviewTransaction`). */
    suspend fun applyPreview(
        entry: DictionaryEntryEntity,
        preview: LearningPreviewState,
        presentationID: UUID,
        action: LearningPreviewAction,
    ): LearningPreviewState? = database.withTransaction {
        val stored = entries.get(entry.id) ?: return@withTransaction null
        val learning = DictionaryLearningEntry(stored)
        val advanced = LearningPreviewTransaction.apply(
            learning,
            preview,
            presentationID,
            action,
            now(),
            history.store,
        ) {}
        if (advanced != null && learning.learningLevel != stored.learningLevel) entries.upsert(stored.updated(learning))
        advanced
    }

    /**
     * Applies an answer in one transaction: the level and its date on the row, the activity event, then the
     * checkpoint and the listening-miss cleanup in the profile settings. `null` for a stale presentation.
     *
     * The row is read again: the screen may still show it as it was before an undo or before its translation came,
     * and writing that copy back would save a wrong level or lose the translation.
     */
    suspend fun answer(
        entry: DictionaryEntryEntity,
        round: LearningRoundState,
        presentationID: UUID,
        right: Boolean,
    ): AnswerOutcome? {
        val current = now()
        val (before, after, saved) = database.withTransaction {
            val stored = entries.get(entry.id) ?: return@withTransaction null
            val learning = DictionaryLearningEntry(stored)
            val advanced = LearningAnswerTransaction.apply(
                learning,
                round,
                expectedEntryID = stored.id,
                presentationID = presentationID,
                right = right,
                now = current,
                activity = history.store,
            ) {}
            advanced?.let { round ->
                val answered = stored.updated(learning)
                entries.upsert(answered)
                Triple(stored, answered, round)
            }
        } ?: return null
        val preferences = preferences()
        ListeningMisses.remove(entry.id, preferences)
        LearningRoundCheckpoint.save(saved, preferences = preferences)
        preferences.commit(settings.store)
        return AnswerOutcome(
            round = saved,
            entry = after,
            undo = LearningAnswerUndo(
                entryID = entry.id,
                previousLevel = before.learningLevel,
                savedLevel = after.learningLevel,
                previousRound = round,
                answeredRound = saved,
                expiresAt = current.plusMillis(UNDO_WINDOW_MILLIS),
                previousLevelChangedAt = before.levelChangedAt,
                savedLevelChangedAt = after.levelChangedAt,
            ),
            right = right,
        )
    }

    /** Reverts the last answer while its window is open: the row, the reverted mark and the checkpoint. */
    suspend fun undo(undo: LearningAnswerUndo, round: LearningRoundState): LearningRoundState? {
        val entry = entries.get(undo.entryID) ?: return null
        val learning = DictionaryLearningEntry(entry)
        val restored = database.withTransaction {
            val previous = undo.restore(learning, round, now(), history.store) {}
            previous?.let { entries.upsert(entry.updated(learning)) }
            previous
        } ?: return null
        saveCheckpoint(restored)
        return restored
    }

    /** Drops a phrase that is no longer eligible; the round moves on without an answer (`skipCurrent`). */
    suspend fun skip(round: LearningRoundState, entryID: UUID, presentationID: UUID): LearningRoundState? {
        val updated = round.skip(entryID, presentationID) ?: return null
        saveCheckpoint(updated)
        return updated
    }

    suspend fun saveCheckpoint(round: LearningRoundState) {
        val preferences = preferences()
        LearningRoundCheckpoint.save(round, preferences = preferences)
        preferences.commit(settings.store)
    }

    suspend fun saveTranslation(entryID: UUID, text: String): DictionaryEntryEntity? = dictionary.saveTranslation(
        entryID,
        text,
    )

    /** `LearningSessionView.nextReviewText` without the duration prefix. */
    suspend fun nextReview(language: String): NextReview =
        nextReview(entries(language).map { it.learningEntry() }, preferences(), now())

    private suspend fun backfillLevelDates(stored: List<DictionaryEntryEntity>) {
        val learning = stored.map { DictionaryLearningEntry(it) }
        val missing = learning.filter { it.levelChangedAt == null }
        if (missing.isEmpty()) return
        LearningCooldown.backfill(learning, now()) {}
        entries.upsert(missing.map { it.entity.updated(it) })
    }

    companion object {
        /** Undo stays available for three seconds after an answer. */
        const val UNDO_WINDOW_MILLIS = 3_000L

        fun nextReview(entries: List<LearningEntry>, preferences: PreferenceStore, now: Instant): NextReview {
            val ready = LearningRoundPool.availableCount(entries, now = now, preferences = preferences)
            if (ready > 0) return NextReview.ReadyNow(ready)
            val waits = entries.filter { it.isLearningEligible }
                .mapNotNull { LearningCooldown.remainingTime(it, now, preferences) }
                .filter { it > 0 }
            return waits.minOrNull()?.let(NextReview::In) ?: NextReview.SaveMore
        }

        private fun DictionaryEntryEntity.updated(learning: LearningEntry): DictionaryEntryEntity =
            copy(learningLevel = learning.learningLevel, levelChangedAt = learning.levelChangedAt)
    }
}
