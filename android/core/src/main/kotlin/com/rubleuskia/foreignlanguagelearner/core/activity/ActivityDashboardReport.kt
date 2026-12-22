package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant

/** A dashboard query; the anchor snaps to the start of its period. */
data class ActivityReportRequest private constructor(
    val language: String,
    val period: ActivityPeriod,
    val anchor: Instant,
    val calendar: ActivityCalendar,
) {
    companion object {
        operator fun invoke(language: String, period: ActivityPeriod, anchor: Instant, calendar: ActivityCalendar) =
            ActivityReportRequest(
                language = SourceLanguage.canonical(language),
                period = period,
                anchor = period.interval(anchor, calendar).start,
                calendar = calendar,
            )
    }
}

/** Only ready-to-display, bounded values cross back to the UI. */
data class ActivityDashboardReport(
    val language: String,
    val updatedAt: Instant,
    val words: Int,
    val phraseCount: Int,
    val promotions: Int,
    val learned: Int,
    val seconds: Double,
    val levelCounts: Map<Int, Int>,
    val recentPhrases: List<ActivityRecord>,
    val previousWords: Int,
    val buckets: List<Bucket>,
    val chartMaximum: Int,
    val activeDays: Set<Instant>,
    val streak: Int,
) {
    data class Bucket(val start: Instant, val end: Instant, val value: Int, val future: Boolean)

    companion object {
        const val RECENT_PHRASES = 10
        const val MINIMUM_CHART_MAXIMUM = 5

        val empty = ActivityDashboardReport(
            language = "pl",
            updatedAt = SwiftDate.DISTANT_PAST,
            words = 0,
            phraseCount = 0,
            promotions = 0,
            learned = 0,
            seconds = 0.0,
            levelCounts = emptyMap(),
            recentPhrases = emptyList(),
            previousWords = 0,
            buckets = emptyList(),
            chartMaximum = MINIMUM_CHART_MAXIMUM,
            activeDays = emptySet(),
            streak = 0,
        )

        fun build(snapshot: ActivitySnapshot, request: ActivityReportRequest, updatedAt: Instant): ActivityDashboardReport {
            val calendar = request.calendar
            val interval = request.period.interval(request.anchor, calendar)
            val summary = snapshot.summary(request.language, interval, updatedAt)
            val previousStart = request.period.adding(-1, interval.start, calendar)
            val cutoff = maxOf(interval.start, minOf(updatedAt, interval.end))
            val previousEnd = request.period.adding(-1, cutoff, calendar)
            val previousWords = snapshot.wordCount(
                request.language,
                ActivityInterval(previousStart, maxOf(previousStart, previousEnd)),
                updatedAt,
            )
            val buckets = ArrayList<Bucket>()
            var cursor = interval.start
            while (cursor < interval.end) {
                val next = if (request.period == ActivityPeriod.DAY) {
                    calendar.addingHours(
                        cursor,
                        1,
                    )
                } else {
                    calendar.addingDays(cursor, 1)
                }
                val end = minOf(next, interval.end)
                val count = snapshot.wordCount(request.language, ActivityInterval(cursor, end), updatedAt)
                buckets.add(Bucket(cursor, end, count, future = cursor > updatedAt))
                cursor = end
            }
            val activeDays = snapshot.activeDays(request.language, updatedAt, calendar)
            return ActivityDashboardReport(
                language = request.language,
                updatedAt = updatedAt,
                words = summary.words,
                phraseCount = summary.phrases.size,
                promotions = summary.promotions,
                learned = summary.learned,
                seconds = summary.seconds,
                levelCounts = summary.phrases.groupingBy { it.toLevel }.eachCount(),
                recentPhrases = summary.phrases.take(RECENT_PHRASES),
                previousWords = previousWords,
                buckets = buckets,
                chartMaximum = maxOf(MINIMUM_CHART_MAXIMUM, buckets.maxOfOrNull { it.value } ?: 0),
                activeDays = activeDays,
                // Reuse the already computed day set rather than scanning history a second time.
                streak = ActivitySnapshot.streak(activeDays, updatedAt, calendar),
            )
        }
    }
}
