package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.core.learning.isReadyForReview
import com.rubleuskia.foreignlanguagelearner.core.learning.isReviewEligible
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import java.time.Instant
import java.util.UUID
import kotlin.math.ceil

/** `DictionaryFilter` of `DictionaryView.swift`. */
enum class DictionaryFilter {
    ALL,
    LEARNING,
    READY,
    LEARNT,
    ;

    fun includes(entry: DictionaryEntryEntity, now: Instant = Instant.now(), preferences: PreferenceStore? = null): Boolean =
        when (this) {
            ALL -> true
            LEARNING -> entry.learningLevel < LearningLevel.LEARNT
            READY -> entry.learningEntry().isReadyForReview(now, preferences)
            LEARNT -> entry.learningLevel == LearningLevel.LEARNT
        }

    fun count(entries: List<DictionaryEntryEntity>, now: Instant = Instant.now(), preferences: PreferenceStore? = null): Int =
        entries.count { includes(it, now, preferences) }
}

/** A book's phrases in the list, in order of their latest saved phrase. */
data class DictionaryGroup(val title: String, val entries: List<DictionaryEntryEntity>)

/** The short due label of a row ("new", "in 2 d", "to repeat", "learnt"); the UI turns it into words. */
sealed interface DueLabel {
    data object None : DueLabel

    data object New : DueLabel

    data object Learnt : DueLabel

    data object CheckDue : DueLabel

    data object ToRepeat : DueLabel

    data class In(val seconds: Double) : DueLabel
}

/** "%d d", "%d h" or "%d min", rounded up (`DueText.short` on iOS). */
data class ShortDuration(val unit: Unit, val value: Int) {
    enum class Unit { DAYS, HOURS, MINUTES }

    companion object {
        private const val MINUTES_PER_HOUR = 60.0
        private const val MINUTES_PER_DAY = 1440.0

        fun of(seconds: Double): ShortDuration {
            val minutes = ceil(maxOf(0.0, seconds) / MINUTES_PER_HOUR).toInt()
            return when {
                minutes >= MINUTES_PER_DAY -> ShortDuration(Unit.DAYS, ceil(minutes / MINUTES_PER_DAY).toInt())
                minutes >= MINUTES_PER_HOUR -> ShortDuration(Unit.HOURS, ceil(minutes / MINUTES_PER_HOUR).toInt())
                else -> ShortDuration(Unit.MINUTES, maxOf(1, minutes))
            }
        }
    }
}

/** Why the Repeat button is idle: the next phrase's wait, phrases without a translation, or an empty dictionary. */
sealed interface NextReady {
    data class In(val seconds: Double) : NextReady

    data object WaitingForTranslation : NextReady

    data object AddPhrases : NextReady
}

/** The list logic of `DictionaryView`: language, search, filter, grouping, level counters, due labels. */
object DictionaryListing {
    fun inLanguage(entries: List<DictionaryEntryEntity>, language: String): List<DictionaryEntryEntity> {
        val code = SourceLanguage.canonical(language)
        return entries.filter { SourceLanguage.canonical(it.sourceLanguageCode) == code }
    }

    /** Search matches the phrase, the translation and the note, case-insensitively; blank queries match all. */
    fun visible(
        entries: List<DictionaryEntryEntity>,
        filter: DictionaryFilter,
        search: String,
        hidden: Set<UUID> = emptySet(),
        now: Instant = Instant.now(),
        preferences: PreferenceStore? = null,
    ): List<DictionaryEntryEntity> {
        val query = SwiftText.trimWhitespaceAndNewlines(search)
        return entries.filter { entry ->
            if (entry.id in hidden || !filter.includes(entry, now, preferences)) return@filter false
            if (query.isEmpty()) return@filter true
            entry.text.contains(query, ignoreCase = true) ||
                entry.translationText?.contains(query, ignoreCase = true) == true ||
                entry.userNote?.contains(query, ignoreCase = true) == true
        }
    }

    fun groups(entries: List<DictionaryEntryEntity>): List<DictionaryGroup> {
        val order = LinkedHashMap<String, MutableList<DictionaryEntryEntity>>()
        for (entry in entries) order.getOrPut(entry.sourceTitle) { mutableListOf() }.add(entry)
        return order.map { (title, list) -> DictionaryGroup(title, list) }
    }

    /** Phrases on each of the four levels. */
    fun levelCounts(entries: List<DictionaryEntryEntity>): Map<Int, Int> =
        (LearningLevel.NEW..LearningLevel.LEARNT).associateWith { level -> entries.count { it.learningLevel == level } }

    fun countsByLanguage(entries: List<DictionaryEntryEntity>): Map<String, Int> =
        entries.groupingBy { SourceLanguage.canonical(it.sourceLanguageCode) }.eachCount()

    fun nextReady(
        entries: List<DictionaryEntryEntity>,
        now: Instant = Instant.now(),
        preferences: PreferenceStore? = null,
    ): NextReady {
        val waits = entries.map { it.learningEntry() }.filter { it.isReviewEligible }
            .mapNotNull { LearningCooldown.remainingTime(it, now, preferences) }.filter { it > 0 }
        waits.minOrNull()?.let { return NextReady.In(it) }
        if (entries.any { !it.hasTranslation }) return NextReady.WaitingForTranslation
        return NextReady.AddPhrases
    }

    /** `DueText.label(for:)`. */
    fun dueLabel(entry: DictionaryEntryEntity, now: Instant = Instant.now(), preferences: PreferenceStore? = null): DueLabel {
        val learning = entry.learningEntry()
        if (!learning.isReviewEligible) return if (entry.learningLevel == LearningLevel.NEW) DueLabel.New else DueLabel.None
        val remaining = LearningCooldown.remainingTime(learning, now, preferences) ?: return DueLabel.None
        if (entry.learningLevel == LearningLevel.LEARNT) return if (remaining > 0) DueLabel.Learnt else DueLabel.CheckDue
        return if (remaining > 0) DueLabel.In(remaining) else DueLabel.ToRepeat
    }

    /** `TranslationStatusLabel` on iOS keys its text by status; a ready status without text is "No translation yet". */
    fun showsTranslation(entry: DictionaryEntryEntity): Boolean =
        entry.hasTranslation && entry.translationStatus == TranslationStatus.READY
}
