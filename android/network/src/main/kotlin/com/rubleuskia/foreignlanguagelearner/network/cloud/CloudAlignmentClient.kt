package com.rubleuskia.foreignlanguagelearner.network.cloud

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.BookDownload
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadException
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.S3ArtifactUrl
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.toOneShotBody
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** A refused alignment or catalog call: the backend's error code and the English key the UI localizes. */
class CloudAlignmentException(
    val code: String,
    message: String = CloudAlignmentClient.message(code),
) : IOException(message),
    LocalizableFailure {
    override val text = LocalizableMessage(message)
}

/**
 * The account's routes of cloud alignment (`/v1/book-alignments…`), of the catalog (`/v1/catalog/books…`) and of
 * Premium (`/v1/me`, `/v1/purchases…`), the `CloudAlignmentService` and `CatalogService` of iOS. Every call carries the
 * account's bearer token and is retried once after a rejected token; only a guest's view of the catalog
 * (`/v1/catalog/public-books…`) needs no account.
 */
class CloudAlignmentClient(
    private val authentication: AccountSession,
    private val baseUrl: HttpUrl = authentication.apiUrl,
    client: OkHttpClient = HttpExchange.client(REQUEST_TIMEOUT_SECONDS),
    private val downloads: BookDownloadService,
    private val allowedUpload: (HttpUrl) -> Boolean = S3ArtifactUrl::isAllowed,
) {
    private val client = client.withCallTimeout(REQUEST_TIMEOUT_SECONDS)

    /**
     * The client of the one presigned PUT. The package may be 2 GB, so the whole call gets hours, while a write or the
     * wait for the storage's answer that makes no progress for [UPLOAD_STALL_TIMEOUT_SECONDS] ends it.
     */
    internal val uploads: OkHttpClient = client.newBuilder()
        .callTimeout(UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(UPLOAD_STALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(UPLOAD_STALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Serializable
    private data class CreateBody(
        val title: String,
        val language: String,
        @SerialName("size_bytes") val sizeBytes: Long,
        val sha256: String,
    )

    @Serializable
    private data class ErrorBody(val error: Detail) {
        @Serializable
        data class Detail(val code: String)
    }

    @Serializable
    private data class Profile(val library: LibraryAllowance? = null)

    @Serializable
    private data class GooglePurchase(@SerialName("purchase_token") val purchaseToken: String)

    @Serializable
    private data class Activated(val library: LibraryAllowance)

    @Serializable
    private data class RecognitionBody(@SerialName("audio_sha256") val audioSha256: List<String>)

    @Serializable
    private data class Recognition(val book: CatalogBook? = null)

    @Serializable
    private data class Deleted(val deleted: Boolean)

    /** One request to the account API. */
    data class ApiCall(
        val path: String,
        val method: String = "GET",
        val body: ByteArray? = null,
        val key: String? = null,
        val cursor: String? = null,
    )

    /**
     * One authorized call: a 401 after the refresh means sign-in, a used up limit or missing Premium is a
     * [LibraryLimitException], a refused purchase a [PurchaseProblemException], any other 403 a missing role; other
     * failures carry the server code.
     */
    @Throws(
        AccountSessionException::class,
        LibraryLimitException::class,
        PurchaseProblemException::class,
        CloudAlignmentException::class,
        IOException::class,
    )
    suspend fun <T> request(call: ApiCall, deserializer: DeserializationStrategy<T>): T {
        var lease = authentication.lease()
        var reply = send(call, lease.token)
        authentication.validate(lease)
        if (reply.code == HTTP_UNAUTHORIZED) {
            lease = authentication.lease(rejected = lease)
            reply = send(call, lease.token)
            authentication.validate(lease)
        }
        if (reply.code == HTTP_UNAUTHORIZED) throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
        return decode(reply, deserializer)
    }

    private fun <T> decode(reply: HttpReply, deserializer: DeserializationStrategy<T>): T {
        if (reply.code != HTTP_OK) throw failure(reply)
        return try {
            json.decodeFromString(deserializer, reply.text)
        } catch (error: IllegalArgumentException) {
            throw CloudAlignmentException(INVALID_RESPONSE, message(INVALID_RESPONSE)).apply { initCause(error) }
        }
    }

    private fun failure(reply: HttpReply): Exception {
        val code = runCatching { json.decodeFromString(ErrorBody.serializer(), reply.text) }.getOrNull()?.error?.code
            ?: "HTTP_${reply.code}"
        LibraryLimit.fromCode(code)?.let { return LibraryLimitException(it) }
        PurchaseProblem.fromCode(code)?.let { return PurchaseProblemException(it) }
        // A full storage is refused like a missing role, but the person can do something about it.
        if (reply.code == HTTP_FORBIDDEN && code != STORAGE_LIMIT_REACHED) {
            return AccountSessionException(AccountSessionError.DENIED)
        }
        return CloudAlignmentException(code)
    }

    private suspend fun send(call: ApiCall, token: String?): HttpReply {
        val url = baseUrl.newBuilder().addPathSegments(call.path)
            .apply { if (call.cursor != null) addQueryParameter("cursor", call.cursor) }
            .build()
        val body = call.body ?: if (call.method == "GET" || call.method == "DELETE") null else ByteArray(0)
        val builder = Request.Builder().url(url)
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .header("Content-Type", "application/json")
            .method(call.method, body?.toOneShotBody(JSON_TYPE))
        if (call.key != null) builder.header("Idempotency-Key", call.key)
        return exchange(client, builder.build())
    }

    /** No reply at all: the network failure text, as iOS shows the `URLError`; a cancelled coroutine stays cancelled. */
    private suspend fun exchange(client: OkHttpClient, request: Request): HttpReply = try {
        client.exchange(request)
    } catch (error: IOException) {
        val failure = HttpExchange.classify(error)
        if (failure == HttpFailure.CANCELLED) coroutineContext.ensureActive()
        throw CloudAlignmentException(failure.name, failure.userMessage).apply { initCause(error) }
    }

    // Premium

    /** Null for operators, who have no limits. */
    suspend fun libraryAllowance(): LibraryAllowance? = request(ApiCall("v1/me"), Profile.serializer()).library

    /** Reports a purchase from Google Play, which the backend checks with Google. Repeating it is harmless. */
    suspend fun activatePurchase(token: String): LibraryAllowance {
        val body = json.encodeToString(GooglePurchase.serializer(), GooglePurchase(token)).toByteArray()
        return request(ApiCall("v1/purchases/google", "POST", body), Activated.serializer()).library
    }

    // Alignment

    /** Every page of the account's alignments, newest first. */
    suspend fun jobs(): List<CloudAlignmentJob> {
        val jobs = ArrayList<CloudAlignmentJob>()
        var cursor: String? = null
        do {
            val page = request(ApiCall("v1/book-alignments", cursor = cursor), CloudAlignmentJobs.serializer())
            jobs += page.jobs
            cursor = page.cursor
        } while (cursor != null)
        return jobs.sortedWith(compareByDescending<CloudAlignmentJob> { it.createdAt ?: 0 }.thenByDescending { it.id })
    }

    suspend fun status(id: String): CloudAlignmentJob = request(
        ApiCall("v1/book-alignments/$id"),
        CloudAlignmentJob.serializer(),
    )

    suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String): CloudAlignmentJob {
        val body = json.encodeToString(
            CreateBody.serializer(),
            CreateBody(title, language, sizeBytes, sha256),
        ).toByteArray()
        return request(ApiCall("v1/book-alignments", "POST", body, key), CloudAlignmentJob.serializer())
    }

    suspend fun complete(id: String): CloudAlignmentJob =
        request(ApiCall("v1/book-alignments/$id/complete", "POST"), CloudAlignmentJob.serializer())

    suspend fun start(id: String): CloudAlignmentJob =
        request(ApiCall("v1/book-alignments/$id/start", "POST"), CloudAlignmentJob.serializer())

    /**
     * Asks for the presigned PUT, uploads the package with exactly the signed headers and marks the upload complete.
     * The body is streamed from [file], which is never read into memory.
     */
    @Throws(
        AccountSessionException::class,
        CloudAlignmentException::class,
        BookDownloadException::class,
        IOException::class,
    )
    suspend fun upload(id: String, file: File): CloudAlignmentJob {
        val info = request(ApiCall("v1/book-alignments/$id/upload", "POST"), CloudAlignmentUpload.serializer())
        val url = info.url.toHttpUrlOrNull()?.takeIf(allowedUpload) ?: throw BookDownloadException.InvalidAddress()
        val put = Request.Builder().url(url).put(file.asRequestBody(null))
        for ((name, value) in info.headers) put.header(name, value)
        val reply = exchange(uploads, put.build())
        if (reply.code != HTTP_OK) throw CloudAlignmentException(UPLOAD_FAILED, "Upload failed. Try uploading again.")
        return complete(id)
    }

    /** What the person has used of the hours, the books of the day and the cloud storage. */
    suspend fun usage(): CloudAlignmentUsage =
        request(ApiCall("v1/book-alignments/usage"), CloudAlignmentUsage.serializer())

    /**
     * Removes the job and every version of its files from the cloud, which frees the storage; it needs no Premium. The
     * book on this device stays. A job that is being synchronized is refused.
     */
    suspend fun delete(id: String) {
        val answer = try {
            request(ApiCall("v1/book-alignments/$id", "DELETE"), Deleted.serializer())
        } catch (error: CloudAlignmentException) {
            if (error.code != ALIGNMENT_IN_PROGRESS) throw error
            throw CloudAlignmentException(error.code, DELETE_IN_PROGRESS).apply { initCause(error) }
        }
        if (!answer.deleted) throw CloudAlignmentException(INVALID_RESPONSE)
    }

    /**
     * The aligned book package of a finished job, own or of the catalog, downloaded and verified like a library book.
     * The backend counts its bytes against the account's downloads of the day for every link and refuses with `DOWNLOAD_LIMIT_REACHED`.
     */
    suspend fun download(id: String, progress: BookDownloadService.Progress = BookDownloadService.NO_PROGRESS): File {
        val link = suspend { request(ApiCall("v1/book-alignments/$id/result"), BookDownload.serializer()) }
        return downloads.download(link(), link, progress)
    }

    // Catalog

    suspend fun catalogPage(cursor: String?): CatalogPage = request(
        ApiCall("v1/catalog/books", cursor = cursor),
        CatalogPage.serializer(),
    )

    suspend fun catalogDetail(id: String): CatalogBook = request(
        ApiCall("v1/catalog/books/$id"),
        CatalogBook.serializer(),
    )

    /** The catalog as a guest sees it, without an account, with the paging of [catalogPage]. */
    suspend fun publicCatalogPage(cursor: String?): CatalogPage = decode(
        send(ApiCall("v1/catalog/public-books", cursor = cursor), token = null),
        CatalogPage.serializer(),
    )

    suspend fun publicCatalogDetail(id: String): CatalogBook = decode(
        send(ApiCall("v1/catalog/public-books/$id"), token = null),
        CatalogBook.serializer(),
    )

    suspend fun importCatalogBook(id: String): CloudAlignmentJob =
        request(ApiCall("v1/catalog/books/$id/import", "POST"), CloudAlignmentJob.serializer())

    /**
     * The prepared catalog book that the audio files with these lower-case SHA-256 are, or null. The provider's
     * recordings can be downloaded from its site and brought as own files: asked before anything is packed or uploaded.
     */
    suspend fun recognize(audioSha256: List<String>): CatalogBook? {
        val body = json.encodeToString(RecognitionBody.serializer(), RecognitionBody(audioSha256)).toByteArray()
        return request(ApiCall("v1/catalog/recognize", "POST", body), Recognition.serializer()).book
    }

    /**
     * Every page of the catalog, following the cursor until the server returns none; a cursor seen twice would loop
     * forever and is refused. `onPage` sees the books collected so far after each page (the first-load display).
     */
    suspend fun catalog(onPage: (List<CatalogBook>) -> Unit = {}): List<CatalogBook> {
        val collected = ArrayList<CatalogBook>()
        val seen = HashSet<String>()
        var cursor: String? = null
        do {
            val page = catalogPage(cursor)
            collected += page.books
            onPage(collected.toList())
            cursor = page.cursor
            if (cursor != null && !seen.add(cursor)) {
                throw CloudAlignmentException(
                    INVALID_CURSOR,
                    INVALID_CURSOR_MESSAGE,
                )
            }
        } while (cursor != null)
        return collected
    }

    companion object {
        const val REQUEST_TIMEOUT_SECONDS = 25L

        /** Six hours for the PUT: 2 GB at about 0.75 Mbit/s, the slowest upload still worth finishing. */
        const val UPLOAD_TIMEOUT_SECONDS = 6 * 3600L

        /** No byte sent, or no answer after the last one, for this long: the connection is taken as lost. */
        const val UPLOAD_STALL_TIMEOUT_SECONDS = 120L
        const val INVALID_CURSOR = "INVALID_CURSOR"
        const val INVALID_CURSOR_MESSAGE = "Invalid catalog cursor."
        const val INVALID_RESPONSE = "INVALID_RESPONSE"
        const val UPLOAD_FAILED = "UPLOAD_FAILED"

        /** `403` at create: the uploads and results the person keeps in the cloud leave no room for this one. */
        const val STORAGE_LIMIT_REACHED = "STORAGE_LIMIT_REACHED"
        const val ALIGNMENT_IN_PROGRESS = "ALIGNMENT_IN_PROGRESS"

        /** `409 ALIGNMENT_IN_PROGRESS` of a deletion; the same code refuses a second start with another text. */
        const val DELETE_IN_PROGRESS = "A book that is being synchronized cannot be deleted yet."
        private const val HTTP_OK = 200
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        /** The user-facing text of a backend error code (`CloudAlignmentService.message(for:)`). */
        fun message(code: String): String = messages[code] ?: UNAVAILABLE

        /** For an import from the catalog: the learner chooses no files, and the limits are the worker's. */
        fun catalogMessage(code: String): String = if (code == "INPUT_TOO_LARGE") CATALOG_TOO_LARGE else message(code)

        const val CATALOG_TOO_LARGE = "This book is too large to import."

        const val UNAVAILABLE = "Cloud alignment is temporarily unavailable. Please try again."

        internal val messages = mapOf(
            "INPUT_TOO_LARGE" to "Audio and text together exceed 2 GB. Choose smaller files.",
            "TRACK_LIMIT_EXCEEDED" to
                "This book has more than 500 audio files, which is the current limit.",
            ALIGNMENT_IN_PROGRESS to "Another book is being synchronized. Start this one when it is finished.",
            STORAGE_LIMIT_REACHED to
                "Your cloud storage is full. Delete a book from the cloud to upload a new one.",
            "ALIGNMENT_DAILY_LIMIT" to "Too many synchronization requests today. Try again tomorrow.",
            // As the error of a job: the audio, measured after decoding, is longer than the Premium hours left. A
            // request refused with the same code means the month's hours are used up (LibraryLimit.ALIGNMENT_HOURS).
            "ALIGNMENT_HOURS_LIMIT" to
                "This book is longer than the synchronization hours left this month. New hours start on the 1st.",
            "DOWNLOAD_LIMIT_REACHED" to "You have reached today's download limit. Try again tomorrow.",
            "BOOK_NOT_PREPARED" to "This book is not ready yet. Refresh the catalog and choose another one.",
            "SOURCE_CHANGED" to "The source book changed. Refresh the catalog before trying again.",
            "SOURCE_UNAVAILABLE" to "The source file is unavailable. Try again later.",
            "CHECKSUM_MISMATCH" to "The uploaded file failed verification. Upload it again.",
            "RESULT_EXPIRED" to "The result has expired. Create a new alignment.",
            "INVALID_TEXT" to "Could not read the book text. Use matching UTF-8 TXT or EPUB.",
            "INVALID_AUDIO" to "Could not decode the audio. Use valid MP3, M4A or WAV tracks.",
            "INVALID_ARCHIVE" to "The uploaded files are damaged. Choose them again.",
            "ALIGNMENT_FAILED" to "Could not align this book. Check that the narration matches the complete text.",
            "INVALID_TIMINGS" to "Could not align this book. Check that the narration matches the complete text.",
            "UPLOAD_NOT_FOUND" to "The upload is incomplete. Upload the artifacts again.",
            "STATE_CHANGED" to "The request changed. Refresh its status.",
            "INVALID_STATE" to "The request changed. Refresh its status.",
        )
    }
}
