package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class BuiltinLibraryServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val payload = "zip".toByteArray()
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val service by lazy {
        val downloads =
            BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName }
        BuiltinLibraryService(downloads, BuiltinLibraryService.defaultClient(), server.url("/").toString())
    }

    @After fun shutdown() = server.shutdown()

    @Test fun listsFreeBooksAnonymouslyWithBundledMetadata() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"books":[{"id":"carroll-alicja-w-krainie-czarow","title":"Alicja","language":"pl","bytes":3,"sha256":"$sha256"},
                    {"id":"unknown","title":"X","language":"pl","bytes":1,"sha256":"$sha256","author":"Someone","extra":1}]}""",
            ),
        )
        val books = service.books()
        assertEquals("/v1/library/free-books", server.takeRequest().path)
        assertEquals(listOf("carroll-alicja-w-krainie-czarow", "unknown"), books.map { it.id })
        assertEquals("Lewis Carroll", books[0].metadata.author)
        assertEquals("cover-yellow", books[0].metadata.coverName)
        assertEquals(12, books[0].metadata.chapterCount)
        assertTrue(books[0].metadata.biography("ru")!!.startsWith("Английский"))
        assertEquals("Someone", books[1].metadata.author)
        assertNull(books[1].metadata.coverName)
    }

    @Test fun downloadsThroughTheSignedRouteAndChecksTheCatalog() = runTest {
        val book = LibraryBook("lalka", "Lalka", "pl", payload.size.toLong(), sha256)
        server.enqueue(
            MockResponse().setBody("""{"url":"${server.url("/artifact.zip")}","bytes":3,"sha256":"$sha256"}"""),
        )
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val file = service.download(book)
        assertEquals("/v1/library/free-books/lalka/download", server.takeRequest().path)
        assertTrue(file.readBytes().contentEquals(payload))

        server.enqueue(
            MockResponse().setBody("""{"url":"${server.url("/artifact.zip")}","bytes":4,"sha256":"$sha256"}"""),
        )
        val error = runCatching { service.download(book) }.exceptionOrNull()
        assertTrue(error is BuiltinLibraryException)
        assertEquals("The catalog changed. Refresh the book list.", error!!.message)

        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(
            "Library unavailable (503). Please try again.",
            runCatching { service.books() }.exceptionOrNull()?.message,
        )
    }

    /** No reply at all: the network text the UI localizes, never the socket's own message. */
    @Test fun anUnreadableSessionReadsTheFreeBooksAsAGuest() = runTest {
        val broken = object : AccountCredentialStore {
            override fun load(): AccountCredentials? = throw AccountSessionException(AccountSessionError.STORAGE)

            override fun save(value: AccountCredentials?) = Unit
        }
        val guest = BuiltinLibraryService(
            BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName },
            BuiltinLibraryService.defaultClient(),
            server.url("/").toString(),
            AccountTestSupport.session(server, broken),
        )
        server.enqueue(MockResponse().setBody("""{"books":[]}"""))
        assertEquals(false, guest.listing().full)
        assertEquals("/v1/library/free-books", server.takeRequest().path)
    }

    @Test fun aDroppedConnectionIsReportedAsANetworkFailure() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"books":[]}""").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val error = runCatching { service.books() }.exceptionOrNull()
        assertTrue(error is BuiltinLibraryException)
        assertEquals(HttpFailure.NETWORK.userMessage, error!!.message)
    }

    /** The status is substituted by the formatter, which is the localized template in the app. */
    @Test fun theStatusGoesThroughTheMessageFormatter() = runTest {
        val formatted = mutableListOf<String>()
        val downloads =
            BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName }
        val localized = BuiltinLibraryService(
            downloads,
            BuiltinLibraryService.defaultClient(),
            server.url("/").toString(),
            formatter = { key, arguments ->
                formatted.add(key)
                "Библиотека недоступна (${arguments[0]})."
            },
        )
        server.enqueue(MockResponse().setResponseCode(502))
        assertEquals("Библиотека недоступна (502).", runCatching { localized.books() }.exceptionOrNull()?.message)
        assertEquals(listOf(BuiltinLibraryService.UNAVAILABLE_WITH_STATUS), formatted)
    }
}
