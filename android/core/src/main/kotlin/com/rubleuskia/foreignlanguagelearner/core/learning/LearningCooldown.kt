package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import java.time.Instant
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Cooldown applies when selecting a new round, never to retries inside an active round. */
object LearningCooldown {
    /** Learnt phrases come back for a check once a month. */
    const val LEARNT_HOURS: Double = 30.0 * 24

    private const val SECONDS_PER_HOUR = 3600.0
    private const val MINUTES_PER_DAY = 1440.0
    private const val NANOS_PER_SECOND = 1_000_000_000.0

    fun settingKey(level: Int): String = "learning.cooldown.level.$level"

    fun hours(level: Int, preferences: PreferenceStore? = null): Double {
        val fallback = when (level) {
            1 -> 24.0
            2 -> 72.0
            else -> 96.0
        }
        if (level >= LearningLevel.LEARNT) return LEARNT_HOURS
        val value = preferences?.double(settingKey(level)) ?: return fallback
        return if (value.isFinite() && value >= 0) value else fallback
    }

    /** Seconds until the entry is ready, `0.0` when ready, `null` without a level date. */
    fun remainingTime(
        entry: LearningEntry,
        now: Instant = Instant.now(),
        preferences: PreferenceStore? = null,
    ): Double? {
        val changed = entry.levelChangedAt ?: return null
        // Double seconds like Foundation, so `Date.distantPast` / `distantFuture` never overflow.
        val sinceChange = (now.epochSecond - changed.epochSecond).toDouble() + (now.nano - changed.nano) / NANOS_PER_SECOND
        val cooldown = hours(entry.learningLevel, preferences) * SECONDS_PER_HOUR
        return maxOf(0.0, cooldown - sinceChange)
    }

    fun isReady(entry: LearningEntry, now: Instant = Instant.now(), preferences: PreferenceStore? = null): Boolean =
        remainingTime(entry, now, preferences) == 0.0

    /** `"%dd %dh %dm"`, rounded up so a phrase never displays zero minutes before it is ready. */
    fun remainingDescription(seconds: Double): String {
        val minutes = ceil(maxOf(0.0, seconds) / 60)
        val days = floor(minutes / MINUTES_PER_DAY)
        val hours = floor((minutes % MINUTES_PER_DAY) / 60)
        val rest = minutes % 60
        return String.format(Locale.ROOT, "%dd %dh %dm", days.toLong(), hours.toLong(), rest.toLong())
    }

    /** Gives entries without a level date the current date; a failed save restores them. */
    fun backfill(entries: List<LearningEntry>, now: Instant = Instant.now(), save: () -> Unit) {
        val missing = entries.filter { it.levelChangedAt == null }
        if (missing.isEmpty()) return
        missing.forEach { it.levelChangedAt = now }
        var saved = false
        try {
            save()
            saved = true
        } finally {
            if (!saved) missing.forEach { it.levelChangedAt = null }
        }
    }
}

/** Shared by dictionary counts, filtering and the quick-start pool. */
fun LearningEntry.isReadyForReview(now: Instant = Instant.now(), preferences: PreferenceStore? = null): Boolean =
    isLearningEligible && LearningCooldown.isReady(this, now, preferences)

/** A learnt phrase whose monthly check is due. */
fun LearningEntry.isLearntCheckDue(now: Instant = Instant.now(), preferences: PreferenceStore? = null): Boolean =
    isReviewEligible && learningLevel == LearningLevel.LEARNT && LearningCooldown.isReady(this, now, preferences)
