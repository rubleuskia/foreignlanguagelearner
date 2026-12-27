package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The signed artifact a catalog route hands out: where the ZIP is and what it must hash to. */
@Serializable
data class BookDownload(val url: String, val bytes: Long, val sha256: String) {
    fun sameFile(other: BookDownload) = bytes == other.bytes && sha256.equals(other.sha256, ignoreCase = true)
}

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
 * by hand so an off-allowlist hop is refused instead of silently followed. A transfer that breaks off goes on from the
 * bytes already received, after each of [resumeDelays] in turn; when they run out the download fails.
 */
class BookDownloadService(
    private val client: OkHttpClient = defaultClient(),
    private val temporaryDirectory: File,
    private val resumeDelays: List<Duration> = RESUME_DELAYS,
    private val allowed: (HttpUrl) -> Boolean = S3ArtifactUrl::isAllowed,
) {
    fun interface Progress {
        fun report(received: Long, total: Long)
    }

    /** [renewed] asks for a new signed link to the same book, for a transfer that outlived the first one. */
    @Throws(IOException::class)
    suspend fun download(
        book: BookDownload,
        renewed: (suspend () -> BookDownload)? = null,
        progress: Progress = NO_PROGRESS,
    ): File {
        val destination = File(temporaryDirectory, "$ARCHIVE_PREFIX${UUID.randomUUID()}.zip")
        var delivered = false
        try {
            withContext(Dispatchers.IO) { download(book, renewed, destination, progress) }
            delivered = true
            return destination
        } finally {
            // Also when the caller was cancelled after the last byte: it never learns where the whole file is.
            if (!delivered) destination.delete()
        }
    }

    private suspend fun download(
        book: BookDownload,
        renewed: (suspend () -> BookDownload)?,
        destination: File,
        progress: Progress,
    ) = coroutineScope {
        val url = address(book)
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
            val archive = try {
                Archive(destination, book, progress)
            } catch (error: IOException) {
                throw BookDownloadException.DownloadFailed(error)
            }
            archive.use {
                transfer(url, it, renewed, call)
                it.verify()
            }
        } finally {
            interrupter.cancel()
        }
    }

    private fun address(book: BookDownload): HttpUrl {
        val url = book.url.toHttpUrlOrNull()?.takeIf(allowed) ?: throw BookDownloadException.InvalidAddress()
        if (book.bytes <= 0 || book.bytes > MAXIMUM_BYTES || !sha256Pattern.matches(book.sha256)) {
            throw BookDownloadException.InvalidMetadata()
        }
        return url
    }

    /**
     * Receives the body into [archive], resuming a transfer that broke off. One that broke before its first byte has
     * nothing to resume and fails at once, so a missing connection is reported without a wait.
     */
    private suspend fun transfer(
        start: HttpUrl,
        archive: Archive,
        renewed: (suspend () -> BookDownload)?,
        call: AtomicReference<Call>,
    ) {
        var url = start
        var renewal = renewed
        var breaks = 0
        while (true) {
            val whole = try {
                attempt(url, archive, call)
            } catch (error: BookDownloadException) {
                throw error
            } catch (error: IOException) {
                coroutineContext.ensureActive()
                if (archive.count == 0L || breaks == resumeDelays.size) {
                    throw BookDownloadException.DownloadFailed(error)
                }
                delay(resumeDelays[breaks++])
                continue
            }
            if (whole) return
            val renew = renewal ?: throw BookDownloadException.DownloadFailed()
            renewal = null
            val link = renew()
            url = address(link)
            if (!link.sameFile(archive.book)) throw BookDownloadException.InvalidMetadata()
        }
    }

    /** Asks for what [archive] lacks. `false` when S3 refused to go on, which is how it answers an expired link. */
    private suspend fun attempt(url: HttpUrl, archive: Archive, call: AtomicReference<Call>): Boolean =
        open(url, archive.count, call).use { response ->
            when {
                // Also the answer to a resumed request, when S3 sends the whole file again.
                response.code == HTTP_OK -> archive.restart()
                archive.count == 0L -> throw BookDownloadException.DownloadFailed()
                response.code == HTTP_FORBIDDEN -> return false
                response.code != HTTP_PARTIAL ||
                    response.header("Content-Range")?.startsWith("bytes ${archive.count}-") != true ->
                    throw BookDownloadException.DownloadFailed()
            }
            archive.receive(response.body?.byteStream() ?: throw BookDownloadException.DownloadFailed())
            true
        }

    /** The file on its way, with the checksum of the bytes received so far; it outlives a broken connection. */
    private class Archive(destination: File, val book: BookDownload, private val progress: Progress) : Closeable {
        private val output = FileOutputStream(destination)
        private val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
            private set

        fun restart() {
            output.channel.truncate(0)
            digest.reset()
            count = 0
        }

        /** Refuses a body that grows past the promised size. */
        suspend fun receive(source: InputStream) {
            val buffer = ByteArray(CHUNK_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                if (count + read > book.bytes) throw BookDownloadException.DamagedFile()
                try {
                    output.write(buffer, 0, read)
                } catch (error: IOException) {
                    // A full disk is not a broken connection: asking again would not help.
                    throw BookDownloadException.DownloadFailed(error)
                }
                digest.update(buffer, 0, read)
                count += read
                progress.report(count, book.bytes)
            }
        }

        fun verify() {
            val checksum = digest.digest().joinToString("") { "%02x".format(it) }
            if (count != book.bytes || !checksum.equals(book.sha256, ignoreCase = true)) {
                throw BookDownloadException.DamagedFile()
            }
        }

        override fun close() = output.close()
    }

    /**
     * Removes the books that a stopped app left in the cache, whole or half received: the screen that asked for them
     * is gone. Only for the start of the process, before a download of its own can exist.
     */
    fun removeAbandonedDownloads() {
        temporaryDirectory.listFiles { file -> file.name.startsWith(ARCHIVE_PREFIX) }?.forEach { it.delete() }
    }

    /** Follows at most [MAXIMUM_REDIRECTS] hops, each of which must pass the allowlist; asks for the bytes after the first [received]. */
    private suspend fun open(start: HttpUrl, received: Long, current: AtomicReference<Call>): okhttp3.Response {
        var url = start
        repeat(MAXIMUM_REDIRECTS + 1) {
            val request = Request.Builder().url(url).get()
            if (received > 0) request.header("Range", "bytes=$received-")
            val call = client.newCall(request.build())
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
        private const val HTTP_PARTIAL = 206
        private const val HTTP_FORBIDDEN = 403
        private val RESUME_DELAYS = listOf(1.seconds, 2.seconds, 4.seconds, 8.seconds, 16.seconds)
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
