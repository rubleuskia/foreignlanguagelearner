package com.rubleuskia.foreignlanguagelearner.data.youtube

import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.data.importing.readBytesLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * The cover of a YouTube item: the `maxresdefault` thumbnail from `i.ytimg.com`, else `hqdefault`, re-encoded by
 * [BookCoverService]. Thumbnail downloads are optional: captions can still be saved when the CDN is unavailable
 * (`YouTubeCoverService` on iOS). [download] is the seam the tests replace.
 */
class YouTubeCoverService(private val download: suspend (url: String) -> Download = ::httpDownload) {
    /** An HTTP reply: the status and at most 16 MiB of body (null when the body is larger). */
    data class Download(val status: Int, val body: ByteArray?)

    suspend fun fetch(videoID: String): ByteArray? {
        if (YouTubeImport.videoID(YouTubeImport.watchURL(videoID)) != videoID) return null
        for (url in thumbnailURLs(videoID)) {
            coroutineContext.ensureActive()
            val attempt = runCatching {
                val reply = download(url)
                val body = reply.body
                if (reply.status != HttpURLConnection.HTTP_OK || body == null) null else BookCoverService.jpeg(body)
            }
            attempt.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            // Higher-resolution thumbnails are not available for every video; try the standard cover.
            attempt.getOrNull()?.let { return it }
        }
        return null
    }

    companion object {
        private const val TIMEOUT_MILLIS = 6_000
        private val names = listOf("maxresdefault", "hqdefault")

        /** The candidate thumbnails in the order they are tried. */
        fun thumbnailURLs(videoID: String): List<String> = names.map { "https://i.ytimg.com/vi/$videoID/$it.jpg" }

        private suspend fun httpDownload(url: String): Download = withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MILLIS
                connection.readTimeout = TIMEOUT_MILLIS
                connection.instanceFollowRedirects = false
                val status = connection.responseCode
                val body = if (status == HttpURLConnection.HTTP_OK) {
                    connection.inputStream.use { it.readBytesLimited(BookCoverService.MAXIMUM_BYTES.toLong()) }
                } else {
                    null
                }
                Download(status, body)
            } finally {
                connection.disconnect()
            }
        }
    }
}
