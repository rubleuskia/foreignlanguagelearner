package com.rubleuskia.foreignlanguagelearner.data.activity

import android.os.SystemClock
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityTimeRecorder
import com.rubleuskia.foreignlanguagelearner.data.di.launchToTheEnd
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * Drives `core`'s [ActivityTimeRecorder] on Android, the counterpart of `ReadingActivityModifier`: a tick every
 * second while a session is open (so an interval never exceeds the recorder's 5 s limit), wall-clock time compared
 * with `SystemClock.elapsedRealtime` so a suspended process or a clock change is discarded, a save every 15 s of
 * counted time and a forced save with a clock reset when the session ends or the process leaves or enters the
 * foreground. Every call is queued on one sequential dispatcher, so the recorder is never touched concurrently and
 * the blocking Room writes stay off the main thread. Unsaved seconds survive a failed save (`error`) until the next.
 */
class ActivityTimeDriver(
    private val history: ActivityHistoryRepository,
    private val language: suspend (itemID: UUID) -> String,
    parentScope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val calendar: () -> ActivityCalendar = { ActivityCalendar.systemDefault },
    private val now: () -> Instant = Instant::now,
    private val uptime: () -> Double = { SystemClock.elapsedRealtime() / MILLIS_PER_SECOND },
    private val tickMillis: Long = TICK_MILLIS,
) : ActivityTracking {
    private enum class Mode { IDLE, READING, LISTENING }

    private val scope = CoroutineScope(parentScope.coroutineContext + dispatcher)
    private val recorder = ActivityTimeRecorder()
    private var mode = Mode.IDLE
    private var foreground = false
    private var itemID: UUID? = null
    private var languageCode: String? = null
    private var ticker: Job? = null
    private val errors = MutableStateFlow<String?>(null)

    /** The last save failure, for the "Activity could not be saved" alert; `null` once a save succeeds. */
    val error: StateFlow<String?> = errors

    override fun startReading(itemID: UUID) = begin(Mode.READING, itemID)

    override fun startListening(itemID: UUID) = begin(Mode.LISTENING, itemID)

    override fun stop() {
        scope.launchToTheEnd { end() }
    }

    /** The process entered or left the foreground (`scenePhase`): pending seconds are saved and the clock restarts. */
    fun setForeground(value: Boolean) {
        scope.launch {
            if (foreground == value) return@launch
            foreground = value
            flush(force = true)
            recorder.resetClock()
        }
    }

    /** Saves pending seconds now, for example before the profile closes. */
    suspend fun flushNow() {
        val job = scope.launch { flush(force = true) }
        job.join()
    }

    private fun begin(target: Mode, item: UUID) {
        scope.launch {
            if (mode != Mode.IDLE && item != itemID) {
                // Another book may be in another language: its seconds are saved under the old one first.
                flush(force = true)
                recorder.resetClock()
            }
            mode = target
            itemID = item
            languageCode = language(item)
            if (ticker == null) ticker = launch { tickLoop() }
        }
    }

    private fun end() {
        flush(force = true)
        recorder.resetClock()
        mode = Mode.IDLE
        itemID = null
        ticker?.cancel()
        ticker = null
    }

    private suspend fun tickLoop() {
        while (scope.isActive) {
            recorder.tick(eligible = eligible, now = now(), uptime = uptime(), calendar = calendar())
            flush(force = false)
            delay(tickMillis)
        }
    }

    private val eligible: Boolean
        get() = when (mode) {
            Mode.IDLE -> false
            Mode.READING -> foreground
            Mode.LISTENING -> true
        }

    private fun flush(force: Boolean) {
        val code = languageCode ?: return
        try {
            recorder.flush(code, history.store, force) {}
            errors.value = recorder.error
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
            // A failed row write leaves the seconds pending; the next flush retries them.
            errors.value = failure.message ?: failure.toString()
        }
    }

    private companion object {
        const val TICK_MILLIS = 1_000L
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
