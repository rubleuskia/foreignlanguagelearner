package com.rubleuskia.foreignlanguagelearner.catalog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Covers of the catalog by their address (`CatalogCoverLoader` on iOS). The site forbids HTTP caching, so they are kept
 * here: decoded in memory, and as files in the caches directory.
 */
class CatalogCoverLoader(
    private val directory: File,
    private val pauseMillis: Long = PAUSE_MILLIS,
    private val fetch: suspend (String) -> ByteArray = ::download,
) {
    private val bitmaps = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cached(url: String): Bitmap? = bitmaps.get(url)

    /** The picture, or null after [ATTEMPTS] failures. A cancelled request leaves nothing behind: the next one starts anew. */
    suspend fun bitmap(url: String): Bitmap? = cached(url) ?: withContext(Dispatchers.IO) {
        data(url)?.let(::decode)?.also { bitmaps.put(url, it) }
    }

    /** The downloaded picture as it came, for the library. */
    suspend fun data(url: String): ByteArray? = withContext(Dispatchers.IO) {
        if (isCover(url)) saved(url) ?: downloaded(url)?.also { save(url, it) } else null
    }

    private suspend fun downloaded(url: String): ByteArray? {
        for (attempt in 1..ATTEMPTS) {
            val data = try {
                fetch(url)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
                null
            }
            if (data != null && decode(data) != null) return data
            if (attempt < ATTEMPTS) delay(pauseMillis * attempt)
        }
        return null
    }

    private fun file(url: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(directory, hash.joinToString("") { "%02x".format(it) })
    }

    private fun saved(url: String): ByteArray? = try {
        file(url).takeIf(File::isFile)?.readBytes()
    } catch (@Suppress("SwallowedException") error: IOException) {
        null
    }

    /** A cover that cannot be kept is still shown. */
    private fun save(url: String, data: ByteArray) {
        try {
            directory.mkdirs()
            val temporary = File.createTempFile("cover", null, directory)
            temporary.writeBytes(data)
            if (!temporary.renameTo(file(url))) temporary.delete()
        } catch (@Suppress("SwallowedException") error: IOException) {
            // The caches directory is full or was taken away.
        }
    }

    companion object {
        const val DIRECTORY_NAME = "CatalogCovers"
        const val ATTEMPTS = 3
        private const val HOST = "wolnelektury.pl"
        private const val PAUSE_MILLIS = 1_000L
        private const val HTTP_OK = 200
        private const val TIMEOUT_SECONDS = 20L
        private const val CACHE_BYTES = 48 * 1024 * 1024
        private const val MAXIMUM_PIXELS = 720
        private val client by lazy { HttpExchange.client(TIMEOUT_SECONDS) }

        @Volatile
        private var shared: CatalogCoverLoader? = null

        /** The one loader of the process: the lists and the import use the same covers. */
        fun of(context: Context): CatalogCoverLoader = shared ?: synchronized(this) {
            shared ?: CatalogCoverLoader(File(context.applicationContext.cacheDir, DIRECTORY_NAME)).also { shared = it }
        }

        /** Only the site of the catalog is asked for pictures. */
        fun isCover(url: String?): Boolean {
            val parsed = url?.toHttpUrlOrNull() ?: return false
            return parsed.scheme == "https" && parsed.host == HOST
        }

        private suspend fun download(url: String): ByteArray {
            val reply = client.exchange(Request.Builder().url(url).build())
            if (reply.code != HTTP_OK || reply.body.size > BookCoverService.MAXIMUM_BYTES) {
                throw IOException("No cover: ${reply.code}")
            }
            return reply.body
        }

        private fun decode(data: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAXIMUM_PIXELS) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(data, 0, data.size, options)
        }
    }
}
