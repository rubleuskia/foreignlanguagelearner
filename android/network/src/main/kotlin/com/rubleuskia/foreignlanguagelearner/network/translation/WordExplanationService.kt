package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * The 200-record explanation cache in `Caches/WordExplanations-v1.json` (`WordExplanationCache` on iOS); the file
 * format and the key are `WordExplanationRecords` in `core`. A purgeable, derived cache: disk failure never hides a
 * successful explanation.
 */
class WordExplanationCache(directory: File?) {
    private val file: File? = directory?.let { File(it, WordExplanationRecords.FILE_NAME) }
    private val mutex = Mutex()
    private var records: List<WordExplanationRecord> =
        runCatching { WordExplanationRecords.backupRecords(file) }.getOrDefault(emptyList())

    suspend fun value(key: String): WordExplanation? = mutex.withLock {
        // Restore can replace the file while the service is already alive.
        reload()
        records.firstOrNull { it.key == key }?.value
    }

    @Throws(ContextAnalysisException::class)
    suspend fun store(value: WordExplanation, key: String) = mutex.withLock {
        reload()
        records = WordExplanationRecords.storing(records, value, key)
        val target = file ?: return@withLock
        runCatching { WordExplanationRecords.restoreRecords(records, target) }
    }

    private fun reload() {
        val target = file ?: return
        runCatching { WordExplanationRecords.backupRecords(target) }.onSuccess { records = it }
    }

    companion object {
        fun key(input: WordExplanationInput): String = WordExplanationRecords.key(input)
    }
}

/** Explains one word of a saved phrase through the backend, serving repeats from the cache (`WordExplanationService`). */
@Singleton
class WordExplanationService @Inject constructor(
    private val cache: WordExplanationCache,
    private val client: AccountTranslationClient,
    private val availability: CloudAnalysisAvailability,
) {
    @Throws(ContextAnalysisException::class)
    suspend fun explain(input: WordExplanationInput): WordExplanation {
        val key = WordExplanationCache.key(input)
        coroutineContext.ensureActive()
        cache.value(key)?.let { return it }
        if (!availability.isEnabled()) throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        val result = client.explain(input)
        coroutineContext.ensureActive()
        cache.store(result, key)
        return result
    }
}
