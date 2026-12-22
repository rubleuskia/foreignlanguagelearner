package com.rubleuskia.foreignlanguagelearner.network.diagnostics

import android.util.Log
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * The bounded diagnostic log of the cloud requests (`Diagnostics/context-log.json`, the last 200 entries), the same
 * file and entry shape as `DiagnosticLog` on iOS. Only typed metadata is accepted: never tokens, selected text or responses.
 */
class DiagnosticLog(
    private val file: File,
    maximumEntries: Int = DEFAULT_MAXIMUM_ENTRIES,
) {
    @Serializable
    data class Entry(
        @Serializable(SecondsSince2001Serializer::class) val timestamp: Instant = Instant.now(),
        val event: String,
        val error: ContextAnalysisError? = null,
        @Serializable(UuidSerializer::class) val requestID: UUID? = null,
        val httpStatus: Int? = null,
        /** The backend's error code, such as `ADMISSION_UNAVAILABLE`. */
        val serverCode: String? = null,
    )

    private val maximumEntries = maxOf(1, maximumEntries)
    private val mutex = Mutex()

    suspend fun record(entry: Entry) = mutex.withLock {
        try {
            val entries = (readEntries() + entry).takeLast(maximumEntries)
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeBytes(encoded(entries))
            if (!temporary.renameTo(file)) {
                file.writeBytes(temporary.readBytes())
                temporary.delete()
            }
        } catch (error: IOException) {
            Log.e(TAG, "Could not persist diagnostic log: ${error.javaClass.simpleName}")
        }
    }

    suspend fun export(): ByteArray = mutex.withLock { encoded(readEntries()) }

    private fun readEntries(): List<Entry> {
        if (!file.isFile) return emptyList()
        // A log written by another build (for example with an error code that no longer exists) is diagnostic data only:
        // start a new one instead of losing every later entry.
        return runCatching { SwiftJson.decode(serializer, file.readBytes()) }.getOrDefault(emptyList())
    }

    private fun encoded(entries: List<Entry>): ByteArray = SwiftJson.encodeToBytes(serializer, entries, FORMAT)

    companion object {
        const val DEFAULT_MAXIMUM_ENTRIES = 200
        const val RELATIVE_PATH = "Diagnostics/context-log.json"
        private const val TAG = "Diagnostics"
        private val serializer = ListSerializer(Entry.serializer())

        /** `[.prettyPrinted, .sortedKeys]`. */
        private val FORMAT = SwiftJson.Format(prettyPrinted = true, sortedKeys = true, escapesSlashes = true)
    }
}
