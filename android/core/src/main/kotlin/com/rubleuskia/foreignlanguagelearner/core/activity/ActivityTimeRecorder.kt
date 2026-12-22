package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/**
 * Reading time from wall-clock ticks, never media position: seeking and playback speed cannot
 * inflate activity. `uptime` is a monotonic clock in seconds (`SystemClock.elapsedRealtime` on
 * Android); a suspended process or clock adjustment is not evidence of time spent reading.
 */
class ActivityTimeRecorder {
    private var lastUptime: Double? = null
    private var lastDate: Instant? = null
    private var wasEligible = false
    private val pending = LinkedHashMap<Instant, Double>()
    private var elapsedSinceSave = 0.0
    private val savedEvents = HashMap<Instant, ActivityRecord>()

    /** The last save failure, as the caller's error message, until a save succeeds. */
    var error: String? = null
        private set

    val pendingSeconds: Map<Instant, Double> get() = pending.toMap()

    fun tick(eligible: Boolean, now: Instant, uptime: Double, calendar: ActivityCalendar) {
        val previous = lastUptime
        val start = lastDate
        val counted = eligible && wasEligible && previous != null && start != null
        lastUptime = uptime
        lastDate = now
        wasEligible = eligible
        if (!counted || previous == null || start == null) return
        val elapsed = uptime - previous
        val wall = secondsBetween(start, now)
        if (elapsed <= 0 || elapsed > MAXIMUM_TICK_SECONDS || abs(wall - elapsed) >= CLOCK_DIVERGENCE_SECONDS) return
        var cursor: Instant = start
        while (cursor < now) {
            val boundary = calendar.dayInterval(cursor).end
            val end = minOf(boundary, now)
            val day = calendar.startOfDay(cursor)
            pending[day] = (pending[day] ?: 0.0) + secondsBetween(cursor, end)
            cursor = end
        }
        elapsedSinceSave += elapsed
    }

    /** Writes pending seconds into one row per day; a failed save restores the rows and keeps the seconds pending. */
    fun flush(language: String, store: ActivityEventStore, force: Boolean = false, save: () -> Unit) {
        if (!(force || elapsedSinceSave >= FLUSH_INTERVAL_SECONDS) || pending.isEmpty()) return
        data class Staged(val date: Instant, val record: ActivityRecord, val oldSeconds: Double?)
        val staged = ArrayList<Staged>()
        for ((date, seconds) in pending) {
            val existing = savedEvents[date]
            if (existing != null) {
                val grown = existing.copy(seconds = existing.seconds + seconds)
                store.setSeconds(existing.id, grown.seconds)
                staged.add(Staged(date, grown, existing.seconds))
            } else {
                val record = ActivityRecord(
                    language = SourceLanguage.canonical(language),
                    date = date,
                    kind = ActivityRecord.KIND_TIME,
                    seconds = seconds,
                )
                store.insert(record)
                staged.add(Staged(date, record, null))
            }
        }
        try {
            save()
            for (item in staged) savedEvents[item.date] = item.record
            pending.clear()
            elapsedSinceSave = 0.0
            error = null
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
            for (item in staged) {
                val old = item.oldSeconds
                if (old != null) store.setSeconds(item.record.id, old) else store.delete(item.record.id)
            }
            error = failure.message ?: failure.toString()
        }
    }

    fun resetClock() {
        lastUptime = null
        lastDate = null
        wasEligible = false
    }

    private fun secondsBetween(start: Instant, end: Instant): Double =
        (end.epochSecond - start.epochSecond) + (end.nano - start.nano) / NANOS_PER_SECOND

    companion object {
        const val MAXIMUM_TICK_SECONDS = 5.0
        const val CLOCK_DIVERGENCE_SECONDS = 2.0
        const val FLUSH_INTERVAL_SECONDS = 15.0
        private const val NANOS_PER_SECOND = 1_000_000_000.0

        /** The id a session row gets; exposed for callers that persist rows themselves. */
        fun newID(): UUID = UUID.randomUUID()
    }
}
