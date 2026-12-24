package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityEventStore
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityHistory
import com.rubleuskia.foreignlanguagelearner.core.json.UuidIntMapSerializer
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

@Serializable
enum class LearningRoundSelection(val rawValue: String, val title: String) {
    @SerialName("five")
    FIVE("five", "5"),

    @SerialName("ten")
    TEN("ten", "10"),

    @SerialName("twenty")
    TWENTY("twenty", "20"),

    @SerialName("all")
    ALL("all", "All"),
    ;

    fun count(available: Int): Int = when (this) {
        FIVE -> minOf(FIVE_COUNT, available)
        TEN -> minOf(TEN_COUNT, available)
        TWENTY -> minOf(TWENTY_COUNT, available)
        ALL -> available
    }

    private companion object {
        const val FIVE_COUNT = 5
        const val TEN_COUNT = 10
        const val TWENTY_COUNT = 20
    }
}

/**
 * The fixed partition of a practice round: every selected phrase is pending, completed or skipped.
 * Immutable: every change returns the next state, or `null` when the answer belongs to a stale
 * presentation. Encoded like the Swift struct so an unfinished round survives an update.
 */
@Serializable
data class LearningRoundState(
    val sourceLanguage: String? = null,
    @Serializable(with = UuidIntMapSerializer::class) val initialLevels: Map<UUID, Int>? = null,
    @Serializable(with = UuidIntMapSerializer::class) val wrongAttemptsByEntry: Map<UUID, Int>? = null,
    val selection: LearningRoundSelection,
    val selectedIDs: List<
        @Serializable(with = UuidSerializer::class)
        UUID,
        >,
    val pendingIDs: List<
        @Serializable(with = UuidSerializer::class)
        UUID,
        >,
    val completedIDs: List<
        @Serializable(with = UuidSerializer::class)
        UUID,
        >,
    val skippedIDs: List<
        @Serializable(with = UuidSerializer::class)
        UUID,
        >,
    val wrongAttemptCount: Int,
    @Serializable(with = UuidSerializer::class) val currentPresentationID: UUID,
) {
    val hasAnswers: Boolean get() = rightAttemptCount > 0 || wrongAttemptCount > 0
    val canResume: Boolean get() = hasAnswers && !isComplete && hasValidPartition
    val totalSelectedCount: Int get() = selectedIDs.size
    val rightAttemptCount: Int get() = completedIDs.size
    val isComplete: Boolean get() = selectedIDs.isNotEmpty() && pendingIDs.isEmpty()
    val currentID: UUID? get() = pendingIDs.firstOrNull()

    fun recordAnswer(
        entryID: UUID,
        presentationID: UUID,
        right: Boolean,
        nextPresentationID: UUID = UUID.randomUUID(),
    ): LearningRoundState? {
        if (currentID != entryID || currentPresentationID != presentationID) return null
        val remaining = pendingIDs.drop(1)
        return if (right) {
            copy(
                pendingIDs = remaining,
                completedIDs = completedIDs + entryID,
                currentPresentationID = nextPresentationID,
            )
        } else {
            val attempts = (wrongAttemptsByEntry ?: emptyMap()).toMutableMap()
            attempts[entryID] = (attempts[entryID] ?: 0) + 1
            copy(
                wrongAttemptsByEntry = attempts,
                pendingIDs = remaining + entryID,
                wrongAttemptCount = wrongAttemptCount + 1,
                currentPresentationID = nextPresentationID,
            )
        }
    }

    fun skip(entryID: UUID, presentationID: UUID, nextPresentationID: UUID = UUID.randomUUID()): LearningRoundState? {
        if (currentID != entryID || currentPresentationID != presentationID) return null
        return copy(
            pendingIDs = pendingIDs.drop(1),
            skippedIDs = skippedIDs + entryID,
            currentPresentationID = nextPresentationID,
        )
    }

    /**
     * The round without the phrases outside [kept], which are gone from the dictionary, and without their answers.
     * A card that was waiting for its answer keeps its presentation; the one after a removed card gets a new one.
     */
    fun keeping(kept: Set<UUID>): LearningRoundState {
        if (kept.containsAll(selectedIDs)) return this
        val removedAttempts = wrongAttemptsByEntry.orEmpty().filterKeys { it !in kept }.values.sum()
        return copy(
            initialLevels = initialLevels?.filterKeys { it in kept },
            wrongAttemptsByEntry = wrongAttemptsByEntry?.filterKeys { it in kept },
            selectedIDs = selectedIDs.filter { it in kept },
            pendingIDs = pendingIDs.filter { it in kept },
            completedIDs = completedIDs.filter { it in kept },
            skippedIDs = skippedIDs.filter { it in kept },
            wrongAttemptCount = maxOf(0, wrongAttemptCount - removedAttempts),
            currentPresentationID = if (currentID in kept) currentPresentationID else UUID.randomUUID(),
        )
    }

    fun renewPresentation(): LearningRoundState = copy(currentPresentationID = UUID.randomUUID())

    val hasValidPartition: Boolean
        get() {
            val selected = selectedIDs.toSet()
            val pending = pendingIDs.toSet()
            val completed = completedIDs.toSet()
            val skipped = skippedIDs.toSet()
            return selected.size == selectedIDs.size &&
                pending.size == pendingIDs.size &&
                completed.size == completedIDs.size &&
                skipped.size == skippedIDs.size &&
                pending.none { it in completed } &&
                pending.none { it in skipped } &&
                completed.none { it in skipped } &&
                pending + completed + skipped == selected
        }

    companion object {
        fun start(
            selection: LearningRoundSelection,
            selectedIDs: List<UUID>,
            presentationID: UUID = UUID.randomUUID(),
            sourceLanguage: String? = null,
        ): LearningRoundState {
            val unique = selectedIDs.distinct()
            return LearningRoundState(
                sourceLanguage = sourceLanguage?.let(SourceLanguage::canonical),
                selection = selection,
                selectedIDs = unique,
                pendingIDs = unique,
                completedIDs = emptyList(),
                skippedIDs = emptyList(),
                wrongAttemptCount = 0,
                currentPresentationID = presentationID,
            )
        }
    }
}

object LearningAnswerTransaction {
    /** Four wrong attempts in one round block the promotion of that phrase until the next round. */
    const val PROMOTION_BLOCK_ATTEMPTS = 4

    /**
     * Applies an answer: updates the entry's level, saves, then advances the round. Returns the new
     * round state, or `null` when the answer is stale or the entry is not eligible. A failed save
     * restores the entry and rethrows; the round is unchanged.
     */
    fun apply(
        entry: LearningEntry,
        round: LearningRoundState,
        expectedEntryID: UUID,
        presentationID: UUID,
        right: Boolean,
        now: Instant = Instant.now(),
        activity: ActivityEventStore? = null,
        save: () -> Unit,
    ): LearningRoundState? {
        val sameLanguage = round.sourceLanguage == null ||
            SourceLanguage.canonical(entry.sourceLanguageCode) == round.sourceLanguage
        if (round.currentID != expectedEntryID || round.currentPresentationID != presentationID ||
            entry.id != expectedEntryID || !entry.isReviewEligible || !sameLanguage
        ) {
            return null
        }
        val previousLevel = entry.learningLevel
        val previousDate = entry.levelChangedAt
        val promotionBlocked = right && (round.wrongAttemptsByEntry?.get(entry.id) ?: 0) >= PROMOTION_BLOCK_ATTEMPTS
        entry.learningLevel = if (promotionBlocked) previousLevel else LearningLevel.adjusted(previousLevel, right)
        // A learnt phrase that is remembered stays learnt; its date restarts the 30-day check.
        if (entry.learningLevel != previousLevel || previousLevel == LearningLevel.LEARNT) entry.levelChangedAt = now
        val record = ActivityHistory.levelChange(entry, previousLevel, "practice", activity, now)
        var saved = false
        try {
            save()
            saved = true
        } finally {
            if (!saved) {
                if (record != null) activity?.delete(record.id)
                entry.learningLevel = previousLevel
                entry.levelChangedAt = previousDate
            }
        }
        return checkNotNull(round.recordAnswer(expectedEntryID, presentationID, right))
    }
}

object LearningCompletion {
    /** Learnt phrases with a usable translation, newest first; ties by UUID string. */
    fun <T : LearningEntry> learntEntries(entries: List<T>): List<T> = entries.filter {
        it.learningLevel == LearningLevel.LEARNT && it.targetLanguageCode == "ru" && it.translationStatus.rawValue == "ready" &&
            it.hasTranslation
    }.sortedWith(compareByDescending<T> { it.createdAt }.thenBy { UuidSerializer.format(it.id) })
}
