package com.rubleuskia.foreignlanguagelearner.network.cloud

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
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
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

/** A refused alignment or catalog call: the backend's error code and the English key the UI localizes. */
class CloudAlignmentException(
    val code: String,
    message: String = CloudAlignmentClient.message(code),
) : IOException(message)

/**
 * The operator routes of cloud alignment (`/v1/book-alignments…`) and of the catalog (`/v1/catalog/books…`), the
 * `CloudAlignmentService` and `CatalogService` of iOS. Every call carries the account's bearer token and is retried once
 * after a rejected token.
 */
class CloudAlignmentClient(
    private val authentication: AccountSession,
    private val baseUrl: HttpUrl = authentication.apiUrl,
    client: OkHttpClient = HttpExchange.client(REQUEST_TIMEOUT_SECONDS),
    private val downloads: BookDownloadService,
    private val allowedUpload: (HttpUrl) -> Boolean = S3ArtifactUrl::isAllowed,
) {
    private val client = client.withCallTimeout(REQUEST_TIMEOUT_SECONDS)
    private val uploads = client.newBuilder()
        .callTimeout(UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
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

    /** One request to the operator API. */
    data class ApiCall(
        val path: String,
        val method: String = "GET",
        val body: ByteArray? = null,
        val key: String? = null,
        val cursor: String? = null,
    )

    /**
     * One authorized call: a 401 after the refresh means sign-in, a 403 the missing operator role, other failures carry
     * the server code.
     */
    @Throws(AccountSessionException::class, CloudAlignmentException::class, IOException::class)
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
        if (reply.code == HTTP_FORBIDDEN) throw AccountSessionException(AccountSessionError.DENIED)
        if (reply.code != HTTP_OK) {
            val code = runCatching {
                json.decodeFromString(
                    ErrorBody.serializer(),
                    reply.text,
                )
            }.getOrNull()?.error?.code
            throw CloudAlignmentException(code ?: "HTTP_${reply.code}")
        }
        return try {
            json.decodeFromString(deserializer, reply.text)
        } catch (error: IllegalArgumentException) {
            throw CloudAlignmentException(INVALID_RESPONSE, message(INVALID_RESPONSE)).apply { initCause(error) }
        }
    }

    private suspend fun send(call: ApiCall, token: String): HttpReply {
        val url = baseUrl.newBuilder().addPathSegments(call.path)
            .apply { if (call.cursor != null) addQueryParameter("cursor", call.cursor) }
            .build()
        val body = call.body ?: if (call.method == "GET") null else ByteArray(0)
        val builder = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .method(call.method, body?.toOneShotBody(JSON_TYPE))
        if (call.key != null) builder.header("Idempotency-Key", call.key)
        return client.exchange(builder.build())
    }

    // Alignment

    /** Every page of the operator's alignments, newest first. */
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

    /** Asks for the presigned PUT, uploads the package with exactly the signed headers and marks the upload complete. */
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
        val reply = uploads.exchange(put.build())
        if (reply.code != HTTP_OK) throw CloudAlignmentException(UPLOAD_FAILED, "Upload failed. Try uploading again.")
        return complete(id)
    }

    /** The aligned book package of a finished job, downloaded and verified like a library book. */
    suspend fun download(id: String, progress: BookDownloadService.Progress = BookDownloadService.NO_PROGRESS): File {
        val info = request(ApiCall("v1/book-alignments/$id/result"), BookDownload.serializer())
        return downloads.download(info, progress)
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

    suspend fun importCatalogBook(id: String): CloudAlignmentJob =
        request(ApiCall("v1/catalog/books/$id/import", "POST"), CloudAlignmentJob.serializer())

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
                    "Invalid catalog cursor.",
                )
            }
        } while (cursor != null)
        return collected
    }

    companion object {
        const val REQUEST_TIMEOUT_SECONDS = 25L
        const val UPLOAD_TIMEOUT_SECONDS = 3600L
        const val INVALID_CURSOR = "INVALID_CURSOR"
        const val INVALID_RESPONSE = "INVALID_RESPONSE"
        const val UPLOAD_FAILED = "UPLOAD_FAILED"
        private const val HTTP_OK = 200
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        /** The user-facing text of a backend error code (`CloudAlignmentService.message(for:)`). */
        fun message(code: String): String = when (code) {
            "INPUT_TOO_LARGE" -> "The prepared ZIP exceeds 100 MB. Choose smaller files."
            "TRACK_LIMIT_EXCEEDED" -> "This book exceeds the current limit of 100 chapters."
            "SOURCE_CHANGED" -> "The source book changed. Refresh the catalog before trying again."
            "SOURCE_UNAVAILABLE" -> "The source file is unavailable. Try again later."
            "CHECKSUM_MISMATCH" -> "The uploaded file failed verification. Upload it again."
            "RESULT_EXPIRED" -> "The result has expired. Create a new alignment."
            "INVALID_TEXT" -> "Could not read the book text. Use matching UTF-8 TXT or EPUB."
            "INVALID_AUDIO" -> "Could not decode the audio. Use valid MP3, M4A or WAV tracks."
            "INVALID_ARCHIVE" -> "The audio archive is invalid or damaged. Choose another ZIP."
            "ALIGNMENT_FAILED", "INVALID_TIMINGS" -> "Could not align this book. Check that the narration matches the complete text."
            "UPLOAD_NOT_FOUND" -> "The upload is incomplete. Upload the artifacts again."
            "STATE_CHANGED", "INVALID_STATE" -> "The request changed. Refresh its status."
            else -> "Cloud alignment is temporarily unavailable. Please try again."
        }
    }
}
