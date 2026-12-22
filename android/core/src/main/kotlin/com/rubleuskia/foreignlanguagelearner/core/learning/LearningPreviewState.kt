package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityEventStore
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityHistory
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant
import java.util.UUID

enum class LearningPreviewAction { START_LEARNING, MOVE_TO_NEXT_LEVEL, MARK_AS_KNOWN, SKIP }

/** A pass over new phrases before a round: the user decides which ones to learn now. */
data class LearningPreviewState(
    val sourceLanguage: String? = null,
    val selection: LearningRoundSelection,
    val selectedIDs: List<UUID>,
    val pendingIDs: List<UUID>,
    val learningIDs: List<UUID> = emptyList(),
    val currentPresentationID: UUID,
) {
    val currentID: UUID? get() = pendingIDs.firstOrNull()
    val isComplete: Boolean get() = pendingIDs.isEmpty()
    val reviewedCount: Int get() = selectedIDs.size - pendingIDs.size

    fun advance(entryID: UUID, presentationID: UUID, learn: Boolean): LearningPreviewState? {
        if (currentID != entryID || currentPresentationID != presentationID) return null
        return copy(
            pendingIDs = pendingIDs.drop(1),
            learningIDs = if (learn) learningIDs + entryID else learningIDs,
            currentPresentationID = UUID.randomUUID(),
        )
    }

    companion object {
        fun start(
            selection: LearningRoundSelection,
            selectedIDs: List<UUID>,
            presentationID: UUID = UUID.randomUUID(),
            sourceLanguage: String? = null,
        ): LearningPreviewState {
            val unique = selectedIDs.distinct()
            return LearningPreviewState(
                sourceLanguage = sourceLanguage?.let(SourceLanguage::canonical),
                selection = selection,
                selectedIDs = unique,
                pendingIDs = unique,
                currentPresentationID = presentationID,
            )
        }
    }
}

object LearningPreviewTransaction {
    /**
     * Applies a preview action. Only level changes save; a failed save restores the entry and
     * rethrows. Returns the advanced preview, or `null` for a stale presentation or ineligible entry.
     */
    fun apply(
        entry: LearningEntry,
        preview: LearningPreviewState,
        presentationID: UUID,
        action: LearningPreviewAction,
        now: Instant = Instant.now(),
        activity: ActivityEventStore? = null,
        save: () -> Unit,
    ): LearningPreviewState? {
        val sameLanguage = preview.sourceLanguage == null ||
            SourceLanguage.canonical(entry.sourceLanguageCode) == preview.sourceLanguage
        if (preview.currentID != entry.id || preview.currentPresentationID != presentationID ||
            !entry.isReviewEligible || !sameLanguage
        ) {
            return null
        }
        val oldLevel = entry.learningLevel
        val oldDate = entry.levelChangedAt
        when (action) {
            LearningPreviewAction.START_LEARNING, LearningPreviewAction.SKIP -> Unit
            LearningPreviewAction.MOVE_TO_NEXT_LEVEL -> entry.learningLevel = LearningLevel.adjusted(oldLevel, correct = true)
            LearningPreviewAction.MARK_AS_KNOWN -> entry.learningLevel = LearningLevel.LEARNT
        }
        if (entry.learningLevel != oldLevel) entry.levelChangedAt = now
        val record = ActivityHistory.levelChange(entry, oldLevel, "preview", activity, now)
        var saved = false
        try {
            if (entry.learningLevel != oldLevel) save()
            saved = true
        } finally {
            if (!saved) {
                if (record != null) activity?.delete(record.id)
                entry.learningLevel = oldLevel
                entry.levelChangedAt = oldDate
            }
        }
        return checkNotNull(
            preview.advance(entry.id, presentationID, learn = action == LearningPreviewAction.START_LEARNING),
        )
    }
}
