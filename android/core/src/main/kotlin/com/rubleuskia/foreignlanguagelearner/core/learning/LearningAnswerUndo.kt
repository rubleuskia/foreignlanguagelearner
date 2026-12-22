package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityEventStore
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityHistory
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant
import java.util.UUID

/** Reverts the last answer while the undo is fresh and nothing else has changed since. */
data class LearningAnswerUndo(
    val entryID: UUID,
    val previousLevel: Int,
    val savedLevel: Int,
    val previousRound: LearningRoundState,
    val answeredRound: LearningRoundState,
    val expiresAt: Instant,
    val previousLevelChangedAt: Instant? = null,
    val savedLevelChangedAt: Instant? = null,
    val id: UUID = UUID.randomUUID(),
) {
    /**
     * Restores the entry and returns the round to resume from, or `null` when the undo expired or
     * no longer matches. A failed save restores the answered state and rethrows.
     */
    fun restore(
        entry: LearningEntry,
        round: LearningRoundState,
        now: Instant = Instant.now(),
        activity: ActivityEventStore? = null,
        save: () -> Unit,
    ): LearningRoundState? {
        val sameLanguage = round.sourceLanguage == null ||
            SourceLanguage.canonical(entry.sourceLanguageCode) == round.sourceLanguage
        if (now >= expiresAt || entry.id != entryID || entry.learningLevel != savedLevel ||
            (savedLevelChangedAt != null && entry.levelChangedAt != savedLevelChangedAt) ||
            !sameLanguage || round != answeredRound
        ) {
            return null
        }
        val savedDate = entry.levelChangedAt
        val record = if (previousLevel != savedLevel) {
            ActivityHistory.event(
                entry,
                savedLevelChangedAt,
                activity,
            )
        } else {
            null
        }
        if (record != null) activity?.setReverted(record.id, true)
        entry.learningLevel = previousLevel
        entry.levelChangedAt = previousLevelChangedAt
        var saved = false
        try {
            save()
            saved = true
        } finally {
            if (!saved) {
                if (record != null) activity?.setReverted(record.id, false)
                entry.learningLevel = savedLevel
                entry.levelChangedAt = savedDate
            }
        }
        return previousRound.renewPresentation()
    }
}
