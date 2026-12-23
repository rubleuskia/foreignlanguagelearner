package com.rubleuskia.foreignlanguagelearner.data.activity

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityReportRequest
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityStatisticsCache
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The profile's dashboard statistics: `core`'s [ActivityStatisticsCache] over the Room store, persisted at
 * `<caches>/Activity/statistics-v1.json` in the iOS format so a restart skips the database. iOS refreshes only on
 * pull-to-refresh; here every write through [ActivityHistoryRepository] also calls [invalidate], so the next
 * [report] reloads before answering. A failed reload keeps the previous snapshot and the stale mark.
 */
class ActivityStatistics(
    database: ProfileDatabase,
    cacheFile: File,
    scope: CoroutineScope,
    now: () -> Instant = Instant::now,
) {
    private val cache = ActivityStatisticsCache(
        cacheFile = { cacheFile },
        loader = { ActivitySnapshotLoader.load(database) },
        scope = scope,
        now = now,
    )
    private val stale = AtomicBoolean(false)

    suspend fun report(request: ActivityReportRequest, refresh: Boolean = false): ActivityDashboardReport {
        val invalidated = stale.getAndSet(false)
        try {
            return cache.report(request, refresh = refresh || invalidated)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
            if (invalidated) stale.set(true)
            throw failure
        }
    }

    /** Marks the loaded snapshot out of date; called after every activity write. */
    fun invalidate() {
        stale.set(true)
    }

    suspend fun reset() {
        stale.set(false)
        cache.reset()
    }

    companion object {
        /** `ProfileStorage.url(.activity)/statistics-v1.json`, the same file name as on iOS. */
        fun cacheFile(storage: ProfileStorage, profileId: String): File =
            File(storage.file(ProfileStorage.CacheItem.ACTIVITY, profileId), ActivityStatisticsCache.FILE_NAME)
    }
}
