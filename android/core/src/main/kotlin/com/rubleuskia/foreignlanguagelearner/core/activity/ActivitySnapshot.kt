package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
enum class ActivityPeriod(val rawValue: String) {
    @SerialName("Day")
    DAY("Day"),

    @SerialName("Week")
    WEEK("Week"),

    @SerialName("Month")
    MONTH("Month"),
    ;

    fun interval(containing: Instant, calendar: ActivityCalendar): ActivityInterval = when (this) {
        DAY -> calendar.dayInterval(containing)
        WEEK -> calendar.weekInterval(containing)
        MONTH -> calendar.monthInterval(containing)
    }

    /** `calendar.date(byAdding: component, value:)` for this period's component. */
    fun adding(value: Long, to: Instant, calendar: ActivityCalendar): Instant = when (this) {
        DAY -> calendar.addingDays(to, value)
        WEEK -> calendar.addingWeeks(to, value)
        MONTH -> calendar.addingMonths(to, value)
    }
}

/** Reading words first met on one date in one language, compacted by date. */
@Serializable
data class ActivityWord(
    val language: String,
    @Serializable(with = SecondsSince2001Serializer::class) val date: Instant,
    @Required val count: Int = 1,
)

data class ActivitySummary(
    val words: Int,
    val phrases: List<ActivityRecord>,
    val promotions: Int,
    val learned: Int,
    val seconds: Double,
)

@Serializable
data class ActivitySnapshot(
    @Required val words: List<ActivityWord> = emptyList(),
    @Required val events: List<ActivityRecord> = emptyList(),
    @Required val languageCodes: List<String> = emptyList(),
) {
    fun wordCount(language: String, interval: ActivityInterval, now: Instant): Int {
        val code = SourceLanguage.canonical(language)
        return words.filter { it.language == code && it.date >= interval.start && it.date < interval.end && it.date <= now }
            .sumOf { it.count }
    }

    fun summary(language: String, interval: ActivityInterval, now: Instant): ActivitySummary {
        val code = SourceLanguage.canonical(language)
        fun includes(date: Instant) = date >= interval.start && date < interval.end && date <= now
        val scoped = events.filter { it.language == code && !it.reverted && includes(it.date) }
        val promotions = scoped.filter { it.isPromotion }
        // One phrase may be promoted more than once. Lanes show its highest attained level.
        val highest = promotions.groupBy { checkNotNull(it.entryID) }.values.mapNotNull { records ->
            records.maxWithOrNull(compareBy<ActivityRecord> { it.toLevel }.thenBy { it.date })
        }.sortedByDescending { it.date }
        return ActivitySummary(
            words = wordCount(code, interval, now),
            phrases = highest,
            promotions = promotions.size,
            learned = promotions.filter { it.toLevel == LEARNT_LEVEL }.mapNotNull { it.entryID }.toSet().size,
            seconds = scoped.filter { it.kind == ActivityRecord.KIND_TIME }.sumOf { it.seconds },
        )
    }

    fun activeDays(language: String, now: Instant, calendar: ActivityCalendar): Set<Instant> {
        val code = SourceLanguage.canonical(language)
        val fromWords = words.filter { it.language == code && it.date <= now }.map { calendar.startOfDay(it.date) }
        val fromEvents = events.filter {
            it.language == code && !it.reverted && it.date <= now && (it.kind == ActivityRecord.KIND_LEVEL || it.seconds > 0)
        }.map { calendar.startOfDay(it.date) }
        return (fromWords + fromEvents).toSet()
    }

    fun streak(language: String, now: Instant, calendar: ActivityCalendar): Int =
        streak(activeDays(language, now, calendar), now, calendar)

    companion object {
        private const val LEARNT_LEVEL = 4

        /** Today may still be unfinished: the streak counts back from today or from yesterday. */
        fun streak(days: Set<Instant>, now: Instant, calendar: ActivityCalendar): Int {
            var cursor = calendar.startOfDay(now)
            if (cursor !in days) cursor = calendar.addingDays(cursor, -1)
            var count = 0
            while (cursor in days) {
                count += 1
                cursor = calendar.addingDays(cursor, -1)
            }
            return count
        }
    }
}

/**
 * Builds the words part of a snapshot from reading vocabulary rows and batches. Portable imports can
 * overlap; each language/form keeps its earliest known date once, then forms are compacted by date.
 */
class ActivityWordsBuilder {
    private data class Identity(val language: String, val form: String)

    private val first = HashMap<Identity, Instant>()
    private val canonicalCodes = HashMap<String, String>()

    fun remember(language: String, form: String, date: Instant) {
        val code = canonicalCodes.getOrPut(language) { SourceLanguage.canonical(language) }
        val key = Identity(code, form)
        val known = first[key]
        if (known != null && known <= date) return
        first[key] = date
    }

    fun build(): List<ActivityWord> {
        val counts = LinkedHashMap<ActivityWord, Int>()
        for ((identity, date) in first) {
            val word = ActivityWord(identity.language, date)
            counts[word] = (counts[word] ?: 0) + 1
        }
        return counts.map { (word, count) -> word.copy(count = count) }
    }
}
