package com.rubleuskia.foreignlanguagelearner.data.activity

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityReportRequest
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityStatisticsCache
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** `ActivityStatisticsCacheTests.swift` against the Room loader, plus the invalidation on write Android adds. */
@RunWith(RobolectricTestRunner::class)
class ActivityStatisticsTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var database: ProfileDatabase
    private lateinit var storage: ProfileStorage
    private val request: ActivityReportRequest
        get() = ActivityReportRequest("pl", ActivityPeriod.DAY, Instant.now(), ActivityCalendar(ZoneId.systemDefault()))

    @Before
    fun open() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        storage = ProfileStorage(ProfileStorage.Roots(files = folder.newFolder("files"), caches = folder.newFolder("caches")))
    }

    @After
    fun close() = database.close()

    private fun levelChange() = ActivityRecord(
        language = "pl",
        date = Instant.now().minusSeconds(1),
        kind = "level",
        entryID = UUID.randomUUID(),
        fromLevel = 1,
        toLevel = 2,
    )

    @Test
    fun explicitRefreshOrARepositoryWriteReadsNewPersistedActivity() = runTest {
        val statistics = ActivityStatistics(database, ActivityStatistics.cacheFile(storage, "guest"), backgroundScope)
        val repository = ActivityHistoryRepository(database, statistics::invalidate)
        assertEquals(0, statistics.report(request).phraseCount)
        // A write around the repository (a backup restore) stays invisible until an explicit refresh, as on iOS.
        database.userActivityEvents().upsert(listOf(levelChange().toEntity()))
        assertEquals(0, statistics.report(request).phraseCount)
        assertEquals(1, statistics.report(request, refresh = true).phraseCount)
        // A write through the repository invalidates the snapshot: the next report sees it without a refresh.
        repository.insert(levelChange())
        assertEquals(2, statistics.report(request).phraseCount)
        assertEquals(2, statistics.report(request.copy(period = ActivityPeriod.MONTH)).phraseCount)
    }

    @Test
    fun diskCacheLivesInTheProfileCachesRootInTheIosFormatAndSkipsTheDatabase() = runTest {
        val file = ActivityStatistics.cacheFile(storage, "guest")
        assertEquals(File(storage.roots.caches, "Activity/statistics-v1.json"), file)
        val first = ActivityStatistics(database, file, backgroundScope)
        database.userActivityEvents().upsert(listOf(levelChange().toEntity()))
        assertEquals(1, first.report(request).phraseCount)
        val stored = SwiftJson.decode(ActivityStatisticsCache.Stored.serializer(), file.readBytes())
        assertEquals(ActivityStatisticsCache.VERSION, stored.version)
        assertEquals(1, stored.snapshot.events.size)
        assertEquals(listOf("pl"), stored.snapshot.languageCodes)
        database.userActivityEvents().upsert(listOf(levelChange().toEntity()))
        val restarted = ActivityStatistics(database, file, backgroundScope)
        assertEquals(1, restarted.report(request).phraseCount)
        assertEquals(2, restarted.report(request, refresh = true).phraseCount)
        assertTrue(file.length() > 0)
    }
}
