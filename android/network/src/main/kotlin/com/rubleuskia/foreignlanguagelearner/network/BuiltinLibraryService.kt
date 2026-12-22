package com.rubleuskia.foreignlanguagelearner.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A catalog failure shown as is; the message is the English key the UI localizes. */
class BuiltinLibraryException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The anonymous routes of the built-in library: the free catalog and a signed download per book. Operator routes
 * and accounts are not part of this phase. Mirrors the anonymous half of `BuiltinLibraryService`.
 */
class BuiltinLibraryService(
    private val downloads: BookDownloadService,
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
) {
    private val baseUrl: HttpUrl = requireNotNull(baseUrl.toHttpUrlOrNull()) { "Invalid base URL $baseUrl" }
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Catalog(val books: List<LibraryBook>)

    @Throws(BuiltinLibraryException::class)
    suspend fun books(): List<LibraryBook> = anonymous<Catalog>("v1/library/free-books").books

    @Throws(BuiltinLibraryException::class, BookDownloadException::class)
    suspend fun download(
        book: LibraryBook,
        progress: BookDownloadService.Progress = BookDownloadService.NO_PROGRESS,
    ): File {
        val info = anonymous<BookDownload>("v1/library/free-books/${book.id}/download")
        if (info.bytes != book.bytes || !info.sha256.equals(book.sha256, ignoreCase = true)) {
            throw BuiltinLibraryException("The catalog changed. Refresh the book list.")
        }
        return downloads.download(info, progress)
    }

    private suspend inline fun <reified T> anonymous(path: String): T = withContext(Dispatchers.IO) {
        val url = baseUrl.newBuilder().addEncodedPathSegments(path).build()
        val body = try {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (response.code != HTTP_OK) {
                    throw BuiltinLibraryException("Library unavailable (${response.code}). Please try again.")
                }
                response.body?.string() ?: ""
            }
        } catch (error: BuiltinLibraryException) {
            throw error
        } catch (error: IOException) {
            throw BuiltinLibraryException("Library unavailable. Please try again.", error)
        }
        try {
            json.decodeFromString<T>(body)
        } catch (error: IllegalArgumentException) {
            throw BuiltinLibraryException("Library unavailable. Please try again.", error)
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com"
        private const val HTTP_OK = 200
        private const val TIMEOUT_SECONDS = 60L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}
