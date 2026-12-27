package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** A catalog failure; the UI shows [text] in the interface language. */
class BuiltinLibraryException(
    override val text: LocalizableMessage,
    cause: Throwable? = null,
) : IOException(text.toString(), cause), LocalizableFailure {
    constructor(key: String, cause: Throwable? = null) : this(LocalizableMessage(key), cause)
}

/**
 * The built-in library: the free catalog and a signed download per book for everyone, the whole catalog and its
 * downloads for an `operator` group member (`BuiltinLibraryService` on iOS). Without an [AccountSession] only the
 * anonymous routes are used.
 */
class BuiltinLibraryService(
    private val downloads: BookDownloadService,
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
    private val authentication: AccountSession? = null,
) {
    /** The books and whether they are the full operator catalog rather than the free shelf. */
    data class Listing(val books: List<LibraryBook>, val full: Boolean)

    private val baseUrl: HttpUrl = requireNotNull(baseUrl.toHttpUrlOrNull()) { "Invalid base URL $baseUrl" }
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Catalog(val books: List<LibraryBook>)

    /** Only an operator account gets the whole catalog; everyone else, signed in or not, gets the free books anonymously. */
    @Throws(BuiltinLibraryException::class, AccountSessionException::class)
    suspend fun listing(): Listing = if (isOperator()) {
        Listing(authorized("v1/library/books", Catalog.serializer()).books, full = true)
    } else {
        Listing(anonymous("v1/library/free-books", Catalog.serializer()).books, full = false)
    }

    @Throws(BuiltinLibraryException::class, AccountSessionException::class)
    suspend fun books(): List<LibraryBook> = listing().books

    @Throws(BuiltinLibraryException::class, BookDownloadException::class, AccountSessionException::class)
    suspend fun download(
        book: LibraryBook,
        progress: BookDownloadService.Progress = BookDownloadService.NO_PROGRESS,
    ): File = downloads.download(link(book), renewed = { link(book) }, progress)

    private suspend fun link(book: LibraryBook): BookDownload {
        val info = if (isOperator()) {
            authorized("v1/library/books/${book.id}/download", BookDownload.serializer())
        } else {
            anonymous("v1/library/free-books/${book.id}/download", BookDownload.serializer())
        }
        if (info.bytes != book.bytes || !info.sha256.equals(book.sha256, ignoreCase = true)) {
            throw BuiltinLibraryException(CATALOG_CHANGED)
        }
        return info
    }

    /**
     * Only an operator account gets the whole catalog. A saved session that cannot be read (a broken Keystore key, an
     * undecodable record) reads as a guest, because the free books need no account.
     */
    private suspend fun isOperator(): Boolean = try {
        authentication?.isOperator() == true
    } catch (@Suppress("SwallowedException") error: AccountSessionException) {
        false
    }

    private suspend fun <T> anonymous(path: String, deserializer: DeserializationStrategy<T>): T =
        decode(exchange(Request.Builder().url(url(path)).get().build()), deserializer)

    /** GET only; refresh and retry at most once after a rejected token. */
    private suspend fun <T> authorized(path: String, deserializer: DeserializationStrategy<T>): T {
        val session = checkNotNull(authentication)
        var lease = session.lease()
        var reply = exchange(Request.Builder().url(url(path)).header("Authorization", "Bearer ${lease.token}").build())
        session.validate(lease)
        if (reply.code == HTTP_UNAUTHORIZED) {
            lease = session.lease(rejected = lease)
            reply = exchange(Request.Builder().url(url(path)).header("Authorization", "Bearer ${lease.token}").build())
            session.validate(lease)
        }
        if (reply.code == HTTP_UNAUTHORIZED) throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
        if (reply.code == HTTP_FORBIDDEN) throw AccountSessionException(AccountSessionError.DENIED)
        return decode(reply, deserializer)
    }

    private fun url(path: String): HttpUrl = baseUrl.newBuilder().addEncodedPathSegments(path).build()

    /** No reply at all: the network failure text, as iOS shows the `URLError`; a cancelled coroutine stays cancelled. */
    private suspend fun exchange(request: Request): HttpReply = try {
        client.exchange(request)
    } catch (error: IOException) {
        val failure = HttpExchange.classify(error)
        if (failure == HttpFailure.CANCELLED) coroutineContext.ensureActive()
        throw BuiltinLibraryException(failure.userMessage, error)
    }

    private fun <T> decode(reply: HttpReply, deserializer: DeserializationStrategy<T>): T {
        if (reply.code != HTTP_OK) {
            throw BuiltinLibraryException(LocalizableMessage(UNAVAILABLE_WITH_STATUS, reply.code))
        }
        return try {
            json.decodeFromString(deserializer, reply.text)
        } catch (error: IllegalArgumentException) {
            throw BuiltinLibraryException(UNAVAILABLE, error)
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com"

        /** `BuiltinLibraryService.swift`: the status goes into the localized template. */
        const val UNAVAILABLE_WITH_STATUS = "Library unavailable (%d). Please try again."
        const val UNAVAILABLE = "Library unavailable. Please try again."
        const val CATALOG_CHANGED = "The catalog changed. Refresh the book list."
        private const val HTTP_OK = 200
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val TIMEOUT_SECONDS = 60L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}
