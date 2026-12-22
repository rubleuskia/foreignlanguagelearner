package com.rubleuskia.foreignlanguagelearner.core.activity

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ActivityStatisticsCacheTests {
    private class ActivityCacheProbe {
        @Volatile var value = ActivitySnapshot()
        val reads = AtomicInteger()

        @Volatile var shouldFail = false

        @Volatile var delay = false

        fun set(snapshot: ActivitySnapshot, fail: Boolean = false, delay: Boolean = false) {
            value = snapshot
            shouldFail = fail
            this.delay = delay
        }

        suspend fun load(): ActivitySnapshot {
            reads.incrementAndGet()
            if (delay) delay(80)
            if (shouldFail) throw IOException("fileReadUnknown")
            return value
        }
    }

    private val calendar = ActivityCalendar(ZoneId.systemDefault(), DayOfWeek.MONDAY)
    private val request: ActivityReportRequest
        get() = ActivityReportRequest("pl", ActivityPeriod.DAY, Instant.now(), calendar)

    private fun snapshot(words: Int): ActivitySnapshot =
        ActivitySnapshot(
            words = listOf(ActivityWord("pl", Instant.now().minusSeconds(1), words)),
            languageCodes = listOf("pl"),
        )

    @Test
    fun testDataStaysFrozenAcrossNavigationUntilExplicitRefresh() = runBlocking {
        val probe = ActivityCacheProbe()
        probe.set(snapshot(18))
        val cache = ActivityStatisticsCache(loader = { probe.load() })
        val first = cache.report(request)
        assertEquals(18, first.words)
        probe.set(snapshot(99))
        val same = cache.report(request)
        val month = ActivityReportRequest(request.language, ActivityPeriod.MONTH, request.anchor, request.calendar)
        val otherPeriod = cache.report(month)
        assertEquals(18, same.words)
        assertEquals(18, otherPeriod.words)
        assertEquals(1, probe.reads.get())
        val refreshed = cache.report(request, refresh = true)
        assertEquals(99, refreshed.words)
        val monthRefreshed = cache.report(month)
        assertEquals(99, monthRefreshed.words)
        assertEquals(2, probe.reads.get())
    }

    @Test
    fun testDiskCacheSurvivesNewCacheInstanceWithoutReadingDatabase(
        @TempDir root: File,
    ) = runBlocking {
        val probe = ActivityCacheProbe()
        val file = File(root, "activity.json")
        probe.set(snapshot(24))
        val first = ActivityStatisticsCache(cacheFile = { file }, loader = { probe.load() })
        first.report(request)
        probe.set(snapshot(80), fail = true)
        val restarted = ActivityStatisticsCache(cacheFile = { file }, loader = { probe.load() })
        val cached = restarted.report(request)
        assertEquals(24, cached.words)
        assertEquals(1, probe.reads.get())
        assertThrows(IOException::class.java) { runBlocking { restarted.report(request, refresh = true) } }
        val retained = restarted.report(request)
        assertEquals(24, retained.words)
        probe.set(snapshot(80))
        val fresh = restarted.report(request, refresh = true)
        assertEquals(80, fresh.words)
    }

    @Test
    fun testCorruptCacheRebuildsOnceAndConcurrentRequestsCoalesce(
        @TempDir root: File,
    ) = runBlocking {
        val probe = ActivityCacheProbe()
        val file = File(root, UUID.randomUUID().toString())
        file.writeText("corrupt")
        probe.set(snapshot(12), delay = true)
        val cache = ActivityStatisticsCache(cacheFile = { file }, loader = { probe.load() })
        val selection = request
        val initial = listOf(async { cache.report(selection) }, async { cache.report(selection) }).awaitAll()
        assertEquals(listOf(12, 12), initial.map { it.words })
        assertEquals(1, probe.reads.get())
        listOf(
            async { cache.report(selection, refresh = true) },
            async { cache.report(selection, refresh = true) },
        ).awaitAll()
        assertEquals(2, probe.reads.get())
    }

    @Test
    fun testExplicitRefreshDuringDiskLoadStillLoadsFreshData() = runBlocking {
        val probe = ActivityCacheProbe()
        probe.set(snapshot(8), delay = true)
        val cache = ActivityStatisticsCache(loader = { probe.load() })
        val selection = request
        val initial = async { cache.report(selection) }
        delay(10)
        val explicit = async { cache.report(selection, refresh = true) }
        awaitAll(initial, explicit)
        assertEquals(2, probe.reads.get())
    }

    @Test
    fun testPreparedReportHasBoundedPhrasesAndCorrectCounts() = runBlocking {
        val selection = request
        val date = Instant.now().minusSeconds(1)
        val events = (0 until 100).map { index ->
            ActivityRecord(
                language = "pl",
                date = date,
                kind = "level",
                entryID = UUID.randomUUID(),
                phrase = "Phrase $index",
                fromLevel = 1,
                toLevel = if (index % 2 == 0) 2 else 4,
            )
        }
        val source =
            ActivitySnapshot(
                words = listOf(ActivityWord("pl", date, 300)),
                events = events,
                languageCodes = listOf("pl", "en"),
            )
        val cache = ActivityStatisticsCache(loader = { source })
        val report = cache.report(selection)
        assertEquals(300, report.words)
        assertEquals(100, report.phraseCount)
        assertEquals(10, report.recentPhrases.size)
        assertEquals(100, report.promotions)
        assertEquals(50, report.levelCounts[2])
        assertEquals(50, report.learned)
        assertEquals(300, report.buckets.sumOf { it.value })
        assertTrue(report.buckets.size in 23..25)
        assertEquals(1, report.activeDays.size)
        assertEquals(1, report.streak)
        val foreign = ActivityReportRequest("en", selection.period, selection.anchor, selection.calendar)
        val english = cache.report(foreign)
        assertEquals(0, english.words)
        assertEquals(0, english.phraseCount)
    }

    @Test
    fun testWarmLargeHistoryReportsUsePreparedCache() = runBlocking {
        val selection = request
        val date = Instant.now().minusSeconds(1)
        val source = ActivitySnapshot(
            words = listOf(ActivityWord("pl", date, 500_000)),
            events = List(30_000) {
                ActivityRecord(
                    language = "pl",
                    date = date,
                    kind = "level",
                    entryID = UUID.randomUUID(),
                    fromLevel = 1,
                    toLevel = 2,
                )
            },
            languageCodes = listOf("pl"),
        )
        val cache = ActivityStatisticsCache(loader = { source })
        val initial = cache.report(selection)
        assertEquals(30_000, initial.phraseCount)
        val start = System.nanoTime()
        repeat(100) {
            val cached = cache.report(selection)
            assertEquals(30_000, cached.phraseCount)
        }
        val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
        // A generous budget still catches accidentally re-aggregating 30k events on each UI read.
        assertTrue(elapsed < 1.0, "100 warm reads took $elapsed s")
    }

    @Test
    fun testStoredSnapshotRoundTripsThroughTheDiskFormat(
        @TempDir root: File,
    ) = runBlocking {
        val file = File(root, ActivityStatisticsCache.FILE_NAME)
        val date = Instant.parse("2026-10-28T10:00:00.250Z")
        val source = ActivitySnapshot(
            words = listOf(ActivityWord("pl", date, 3)),
            events = listOf(ActivityRecord(language = "pl", date = date, kind = "time", seconds = 90.5)),
            languageCodes = listOf("pl"),
        )
        val first = ActivityStatisticsCache(cacheFile = { file }, loader = { source }, now = { date })
        first.report(request)
        val restarted = ActivityStatisticsCache(cacheFile = { file }, loader = { error("must read the disk cache") })
        val report = restarted.report(ActivityReportRequest("pl", ActivityPeriod.MONTH, date, calendar))
        assertEquals(3, report.words)
        assertEquals(90.5, report.seconds)
        assertEquals(date, report.updatedAt)
    }
}
