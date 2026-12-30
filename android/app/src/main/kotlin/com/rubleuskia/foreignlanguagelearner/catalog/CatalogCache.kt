package com.rubleuskia.foreignlanguagelearner.catalog

import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/** What the catalog model asks of the network: the two catalogs, the import routes and the downloads. */
interface CatalogBrowsing {
    /** A page of the account's catalog, or of the open one for a guest. */
    suspend fun page(cursor: String?, signedIn: Boolean): CatalogPage

    suspend fun readyBooks(): List<LibraryBook>

    suspend fun detail(id: String, signedIn: Boolean): CatalogBook

    suspend fun startImport(id: String): CloudAlignmentJob

    suspend fun status(jobId: String): CloudAlignmentJob

    /** The aligned package of a finished import; the caller deletes the file. */
    suspend fun downloadResult(jobId: String): File

    /** The package of a ready built-in book; the caller deletes the file. */
    suspend fun downloadReady(book: LibraryBook): File
}

/** `CatalogBrowser`: the account and the open routes through [CloudAlignmentClient], the ready shelf through [BuiltinLibraryService]. */
class CatalogBrowser(
    private val service: CloudAlignmentClient,
    private val library: BuiltinLibraryService,
) : CatalogBrowsing {
    override suspend fun page(cursor: String?, signedIn: Boolean): CatalogPage =
        if (signedIn) service.catalogPage(cursor) else service.publicCatalogPage(cursor)

    override suspend fun readyBooks(): List<LibraryBook> = library.books()

    override suspend fun detail(id: String, signedIn: Boolean): CatalogBook =
        if (signedIn) service.catalogDetail(id) else service.publicCatalogDetail(id)

    override suspend fun startImport(id: String): CloudAlignmentJob = service.importCatalogBook(id)

    override suspend fun status(jobId: String): CloudAlignmentJob = service.status(jobId)

    override suspend fun downloadResult(jobId: String): File = service.download(jobId)

    override suspend fun downloadReady(book: LibraryBook): File = library.download(book)
}

/** The two catalogs and when each was last fetched completely; the JSON of `CatalogSnapshot` on iOS. */
@Serializable
data class CatalogSnapshot(
    val catalog: List<CatalogBook> = emptyList(),
    val ready: List<LibraryBook> = emptyList(),
    @Serializable(with = SecondsSince2001Serializer::class) val catalogDate: Instant? = null,
    @Serializable(with = SecondsSince2001Serializer::class) val readyDate: Instant? = null,
    /** Whose [catalog] it is: an account's, or the open one that a guest sees. */
    val catalogSignedIn: Boolean? = null,
) {
    companion object {
        const val FRESH_MILLIS = 3_600_000L

        /** Fetched less than an hour ago; a date in the future (a changed clock) is stale too. */
        fun isFresh(date: Instant?, now: Instant): Boolean {
            if (date == null) return false
            return (now.toEpochMilli() - date.toEpochMilli()) in 0 until FRESH_MILLIS
        }
    }
}

/**
 * `BookCatalog/metadata.json`: the completed metadata responses of one API, kept for an hour (`CatalogCache` on iOS).
 * Imports and signed URLs stay out of it. A cache written for another API or an unreadable file is ignored.
 */
class CatalogCache(directory: File, private val api: String = BuiltinLibraryService.DEFAULT_BASE_URL) {
    @Serializable
    private data class Stored(val version: Int, val api: String, val snapshot: CatalogSnapshot)

    private val file = File(directory, FILE_NAME)

    suspend fun load(): CatalogSnapshot? = withContext(Dispatchers.IO) {
        val stored = runCatching { json.decodeFromString(Stored.serializer(), file.readText()) }.getOrNull()
        stored?.takeIf { it.version == VERSION && it.api == api }?.snapshot
    }

    /** A failed write (eviction, full disk) must not turn a successful fetch into a failure. */
    suspend fun save(snapshot: CatalogSnapshot) = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, "$FILE_NAME.tmp")
            temporary.writeText(json.encodeToString(Stored.serializer(), Stored(VERSION, api, snapshot)))
            if (!temporary.renameTo(file)) {
                temporary.copyTo(file, overwrite = true)
                temporary.delete()
            }
        }
        Unit
    }

    companion object {
        const val DIRECTORY_NAME = "BookCatalog"
        const val FILE_NAME = "metadata.json"
        private const val VERSION = 1
        internal val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }
    }
}
