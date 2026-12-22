package com.rubleuskia.foreignlanguagelearner.core.activity

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** A half-open `[start, end)` interval, like Foundation's `DateInterval` as the activity code uses it. */
data class ActivityInterval(val start: Instant, val end: Instant) {
    /** Seconds between the bounds. */
    val duration: Double get() = (end.toEpochMilli() - start.toEpochMilli()) / MILLIS_PER_SECOND

    /** Foundation's `DateInterval.contains` is inclusive of the end. */
    fun contains(date: Instant): Boolean = date >= start && date <= end

    private companion object {
        const val MILLIS_PER_SECOND = 1000.0
    }
}

/** The calendar settings the activity dashboard depends on: time zone and the first day of the week. */
data class ActivityCalendar(
    val zone: ZoneId,
    val firstDayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
) {
    fun startOfDay(date: Instant): Instant = localDate(date).atStartOfDay(zone).toInstant()

    fun localDate(date: Instant): LocalDate = date.atZone(zone).toLocalDate()

    fun instant(date: LocalDate): Instant = date.atStartOfDay(zone).toInstant()

    fun addingDays(date: Instant, days: Long): Instant = shift(date) { it.plusDays(days) }

    fun addingHours(date: Instant, hours: Long): Instant = date.atZone(zone).plusHours(hours).toInstant()

    fun addingMonths(date: Instant, months: Long): Instant = shift(date) { it.plusMonths(months) }

    fun addingWeeks(date: Instant, weeks: Long): Instant = shift(date) { it.plusWeeks(weeks) }

    fun dayInterval(date: Instant): ActivityInterval {
        val day = localDate(date)
        return ActivityInterval(instant(day), instant(day.plusDays(1)))
    }

    fun weekInterval(date: Instant): ActivityInterval {
        val day = localDate(date).with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        return ActivityInterval(instant(day), instant(day.plusWeeks(1)))
    }

    fun monthInterval(date: Instant): ActivityInterval {
        val first = localDate(date).withDayOfMonth(1)
        return ActivityInterval(instant(first), instant(first.plusMonths(1)))
    }

    fun dayOfWeek(date: Instant): DayOfWeek = localDate(date).dayOfWeek

    private fun shift(date: Instant, change: (ZonedDateTime) -> ZonedDateTime): Instant =
        change(date.atZone(zone)).toInstant()

    companion object {
        val systemDefault: ActivityCalendar get() = ActivityCalendar(ZoneId.systemDefault())

        fun hoursBetween(start: Instant, end: Instant): Long = ChronoUnit.HOURS.between(start, end)
    }
}
