package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/** The signed artifact a catalog route hands out: where the ZIP is and what it must hash to. */
@Serializable
data class BookDownload(val url: String, val bytes: Long, val sha256: String)

/** The four user-facing failures of a download; the messages are the English keys the UI localizes. */
sealed class BookDownloadException(message: String) :
    IOException(message),
    LocalizableFailure {
    override val text = LocalizableMessage(message)

    class InvalidAddress : BookDownloadException("Invalid artifact address.")
    class InvalidMetadata : BookDownloadException("The catalog changed. Refresh the book list.")
    class DownloadFailed(cause: Throwable? = null) : BookDownloadException(
        "Could not download the book. Please try again.",
    ) {
        init {
            cause?.let(::initCause)
        }
    }
    class DamagedFile : BookDownloadException("The file is damaged. Download the book again.")
}

/**
 * Downloads a book ZIP from S3 into a temporary file, checking every hop against the allowlist, the size while it
 * streams and the SHA-256 at the end. Mirrors `BookDownloadService` and `S3RedirectPolicy`; redirects are followed
 * by hand so an off-allowlist hop is refused instead of silently followed.
 */
class BookDownloadService(
    private val client: OkHttpClient = defaultClient(),
    private val temporaryDirectory: File,
    private val allowed: (HttpUrl) -> Boolean = S3ArtifactUrl::isAllowed,
) {
    fun interface Progress {
        fun report(received: Long, total: Long)
    }

    @Throws(BookDownloadException::class)
    suspend fun download(book: BookDownload, progress: Progress = NO_PROGRESS): File {
        val destination = File(temporaryDirectory, "$ARCHIVE_PREFIX${UUID.randomUUID()}.zip")
        var delivered = false
        try {
            withContext(Dispatchers.IO) { download(book, destination, progress) }
            delivered = true
            return destination
        } finally {
            // Also when the caller was cancelled after the last byte: it never learns where the whole file is.
            if (!delivered) destination.delete()
        }
    }

    private suspend fun download(book: BookDownload, destination: File, progress: Progress) = coroutineScope {
        val url = book.url.toHttpUrlOrNull()?.takeIf(allowed) ?: throw BookDownloadException.InvalidAddress()
        if (book.bytes <= 0 || book.bytes > MAXIMUM_BYTES || !sha256Pattern.matches(book.sha256)) {
            throw BookDownloadException.InvalidMetadata()
        }
        val call = AtomicReference<Call>()
        // OkHttp blocks its thread: a cancelled download would otherwise hold its caller until the network answers.
        val interrupter = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.get()?.cancel()
            }
        }
        try {
            // The cache subfolder is not created by the app's installation: on a fresh install the first
            // download failed with "Could not download the book" before a single byte was requested.
            temporaryDirectory.mkdirs()
            open(url, call).use { response -> receive(response, book, destination, progress) }
        } catch (error: BookDownloadException) {
            throw error
        } catch (error: IOException) {
            ensureActive()
            throw BookDownloadException.DownloadFailed(error)
        } finally {
            interrupter.cancel()
        }
    }

    /**
     * Removes the books that a stopped app left in the cache, whole or half received: the screen that asked for them
     * is gone. Only for the start of the process, before a download of its own can exist.
     */
    fun removeAbandonedDownloads() {
        temporaryDirectory.listFiles { file -> file.name.startsWith(ARCHIVE_PREFIX) }?.forEach { it.delete() }
    }

    /** Streams the body into [destination], refusing a body that grows past the promised size or hashes differently. */
    private suspend fun receive(response: okhttp3.Response, book: BookDownload, destination: File, progress: Progress) {
        val source = response.body?.byteStream() ?: throw BookDownloadException.DownloadFailed()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE)
        var count = 0L
        destination.outputStream().use { output ->
            while (true) {
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                count += read
                if (count > book.bytes) throw BookDownloadException.DamagedFile()
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                progress.report(count, book.bytes)
            }
        }
        val checksum = digest.digest().joinToString("") { "%02x".format(it) }
        if (count != book.bytes || checksum != book.sha256.lowercase()) throw BookDownloadException.DamagedFile()
    }

    /** Follows at most [MAXIMUM_REDIRECTS] hops, each of which must pass the allowlist, and insists on 200. */
    private suspend fun open(start: HttpUrl, current: AtomicReference<Call>): okhttp3.Response {
        var url = start
        repeat(MAXIMUM_REDIRECTS + 1) {
            val call = client.newCall(Request.Builder().url(url).get().build())
            current.set(call)
            // A cancellation that came before the line above has found no call to stop.
            coroutineContext.ensureActive()
            val response = call.execute()
            if (response.isRedirect) {
                val location = response.header("Location")?.let { url.resolve(it) }
                response.close()
                url = location?.takeIf(allowed) ?: throw BookDownloadException.InvalidAddress()
                return@repeat
            }
            if (response.code != HTTP_OK) {
                response.close()
                throw BookDownloadException.DownloadFailed()
            }
            return response
        }
        throw BookDownloadException.DownloadFailed()
    }

    companion object {
        val NO_PROGRESS: Progress = Progress { _, _ -> }
        const val MAXIMUM_BYTES: Long = 4L * 1024 * 1024 * 1024
        private const val ARCHIVE_PREFIX = "book-download-"
        private const val CHUNK_SIZE = 1024 * 1024
        private const val MAXIMUM_REDIRECTS = 5
        private const val HTTP_OK = 200
        private const val RESOURCE_TIMEOUT_SECONDS = 3600L
        private const val READ_TIMEOUT_SECONDS = 60L
        private val sha256Pattern = Regex("^[0-9a-fA-F]{64}$")

        /** No cookies, no credentials, no automatic redirects: every hop goes through the allowlist above. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(RESOURCE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}
