package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * DB reads, decoding, indexing, report preparation and disk IO stay off the UI thread.
 * Existing snapshots stay unchanged until an explicit refresh succeeds; concurrent requests share
 * one load. The disk cache (`statistics-v1.json`) lets a new instance skip the database.
 */
class ActivityStatisticsCache(
    private val cacheFile: (() -> File?)? = null,
    private val loader: suspend () -> ActivitySnapshot,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val now: () -> Instant = Instant::now,
) {
    @Serializable
    data class Stored(
        val version: Int,
        @Serializable(with = SecondsSince2001Serializer::class) val updatedAt: Instant,
        val snapshot: ActivitySnapshot,
    )

    private class Flight(val id: UUID, val force: Boolean, val task: Deferred<Stored>)

    private val lock = Mutex()
    private var stored: Stored? = null
    private var flight: Flight? = null
    private val reports = HashMap<ActivityReportRequest, ActivityDashboardReport>()

    suspend fun report(request: ActivityReportRequest, refresh: Boolean = false): ActivityDashboardReport {
        val loaded = data(force = refresh)
        return lock.withLock {
            val current = stored ?: loaded
            val language = resolvedLanguage(request.language, current.snapshot)
            val key = ActivityReportRequest(language, request.period, request.anchor, request.calendar)
            reports[key]?.let { return it }
            val report = ActivityDashboardReport.build(current.snapshot, key, current.updatedAt)
            // Navigation can visit arbitrary dates, but the in-memory report cache stays bounded.
            if (reports.size >= MAXIMUM_REPORTS) reports.clear()
            reports[key] = report
            report
        }
    }

    /** Forgets the previous profile's statistics; a late in-flight result is ignored. */
    suspend fun reset() {
        lock.withLock {
            flight?.task?.cancel()
            flight = null
            stored = null
            reports.clear()
        }
    }

    private fun resolvedLanguage(requested: String, snapshot: ActivitySnapshot): String {
        val codes = snapshot.languageCodes
        if (codes.isEmpty() || requested in codes) return requested
        return SourceLanguage.supportedCodes.firstOrNull { it in codes } ?: codes.sorted().firstOrNull() ?: "pl"
    }

    private suspend fun data(force: Boolean): Stored {
        val existing: Flight
        lock.withLock {
            if (!force) stored?.let { return it }
            val current = flight
            if (current == null) {
                val started = Flight(UUID.randomUUID(), force, scope.async { load(force) })
                flight = started
                existing = started
            } else {
                existing = current
            }
        }
        val value = finish(existing)
        // An explicit refresh must not be satisfied by an in-flight read of yesterday's disk cache.
        return if (force && !existing.force) data(force = true) else value
    }

    private suspend fun load(force: Boolean): Stored {
        val file = cacheFile?.invoke()
        if (!force && file != null) {
            readCache(file)?.let { return it }
        }
        val snapshot = loader()
        coroutineContext.ensureActive()
        val value = Stored(version = VERSION, updatedAt = now(), snapshot = snapshot)
        if (file != null) writeCache(file, value)
        return value
    }

    private suspend fun finish(work: Flight): Stored {
        var value: Stored? = null
        try {
            value = work.task.await()
        } finally {
            lock.withLock {
                if (flight?.id == work.id) {
                    flight = null
                    if (value != null) {
                        stored = value
                        reports.clear()
                    }
                }
            }
        }
        return value
    }

    private fun readCache(file: File): Stored? = runCatching {
        if (!file.isFile) return null
        SwiftJson.decode(Stored.serializer(), file.readBytes()).takeIf { it.version == VERSION }
    }.getOrNull()

    /** A derived-cache write failure must not discard otherwise valid statistics. */
    private fun writeCache(file: File, value: Stored) {
        runCatching {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeBytes(SwiftJson.encodeToBytes(Stored.serializer(), value, SwiftJson.Format.compact))
            if (!temporary.renameTo(file)) {
                file.writeBytes(temporary.readBytes())
                temporary.delete()
            }
        }
    }

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "statistics-v1.json"
        private const val MAXIMUM_REPORTS = 96
    }
}
