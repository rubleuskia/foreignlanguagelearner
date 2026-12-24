package com.rubleuskia.foreignlanguagelearner.data.activity

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The Android driver around the core recorder: ticks, foreground gating, drift, midnight, 15 s and lifecycle saves. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ActivityTimeDriverTest {
    private lateinit var database: ProfileDatabase
    private lateinit var repository: ActivityHistoryRepository
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"))
    private val book = UUID.randomUUID()

    /** Wall time follows the virtual clock; `wallOffset` models a clock change, `uptimeOffset` a suspended process. */
    private var start = Instant.parse("2026-10-28T10:00:00Z")
    private var wallOffset = 0L
    private var uptimeOffset = 0.0

    private fun driver() = ActivityTimeDriver(
        history = repository,
        language = { "en" },
        parentScope = scope,
        dispatcher = dispatcher,
        calendar = { calendar },
        now = { start.plusMillis(scope.testScheduler.currentTime).plusSeconds(wallOffset) },
        uptime = { scope.testScheduler.currentTime / 1000.0 + uptimeOffset },
    )

    @Before
    fun open() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repository = ActivityHistoryRepository(database)
    }

    @After
    fun close() = database.close()

    private suspend fun seconds(): Double = repository.all().sumOf { it.seconds }

    /**
     * Runs every tick up to and including the one at the end of the span. The tests drive the scheduler by hand
     * from `runBlocking`: `runTest` would advance the virtual clock on its own while a Room read waits on its thread.
     */
    private fun advance(seconds: Int) {
        scope.testScheduler.advanceTimeBy(seconds * 1_000L)
        scope.testScheduler.runCurrent()
    }

    private fun runCurrent() = scope.testScheduler.runCurrent()

    @Test
    fun readingCountsInTheForegroundOnlyAndSavesWhenTheProcessStops() = runBlocking {
        val driver = driver()
        driver.setForeground(true)
        driver.startReading(book)
        advance(3) // ticks at 0, 1, 2 and 3 s: the first one only starts the clock
        assertEquals(0.0, seconds(), 0.0)
        driver.setForeground(false) // the forced save of 3 s, then the clock restarts
        runCurrent()
        assertEquals(3.0, seconds(), 0.01)
        assertEquals("en", repository.all().single().language)
        advance(5) // background reading does not count
        driver.setForeground(true)
        runCurrent()
        advance(3) // the first tick after the reset starts the clock again
        driver.stop()
        runCurrent()
        val rows = repository.all()
        assertEquals(1, rows.size)
        assertEquals(5.0, rows.single().seconds, 0.01)
        assertNull(driver.error.value)
        advance(10) // stopped: no ticks, nothing grows
        assertEquals(5.0, seconds(), 0.01)
    }

    /** R4-PAR-02: the reader is cleared and its profile closes at once; the last seconds are still saved. */
    @Test
    fun aProfileThatClosesWaitsForTheLastSeconds() = runBlocking {
        val driver = driver()
        driver.setForeground(true)
        driver.startReading(book)
        advance(3)
        driver.stop()
        scope.cancel()
        runCurrent()
        assertEquals(3.0, seconds(), 0.01)
    }

    @Test
    fun listeningCountsInTheBackgroundAndDiscardsClockDriftAndSuspension() = runBlocking {
        val driver = driver()
        driver.startListening(book)
        advance(4) // 4 s counted
        wallOffset = 100 // the wall clock jumps: that tick is not evidence of listening
        advance(1)
        wallOffset = 0 // and the jump back is discarded too
        advance(1)
        uptimeOffset = -60.0 // uptime behind the previous tick, as after a suspended process
        advance(1)
        uptimeOffset = 0.0 // the catch-up interval exceeds 5 s and is discarded
        advance(2) // then one ordinary second counts again
        driver.stop()
        runCurrent()
        assertEquals(5.0, seconds(), 0.01)
    }

    @Test
    fun savesEveryFifteenSecondsOfCountedTimeAndSplitsMidnight() = runBlocking {
        start = Instant.parse("2026-10-27T22:59:50Z") // 23:59:50 Warsaw
        val driver = driver()
        driver.setForeground(true)
        driver.startReading(book)
        advance(14)
        assertEquals(0.0, seconds(), 0.0)
        advance(3)
        assertEquals("15 s of counted time are saved without stopping", 15.0, seconds(), 0.01)
        val rows = repository.all()
        assertEquals(2, rows.size)
        assertEquals(2, rows.map { calendar.startOfDay(it.date) }.toSet().size)
        assertEquals(10.0, rows.first { calendar.localDate(it.date).dayOfMonth == 27 }.seconds, 0.01)
        driver.stop()
        runCurrent()
        assertEquals(17.0, seconds(), 0.01)
    }
}
