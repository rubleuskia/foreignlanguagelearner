package com.rubleuskia.foreignlanguagelearner.network

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class BookDownloadServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val payload = ByteArray(3 * 1024 * 1024 + 17) { (it % 251).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val service by lazy {
        BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName }
    }

    @After fun shutdown() = server.shutdown()

    private fun book(bytes: Long = payload.size.toLong(), hash: String = sha256, path: String = "/book.zip") =
        BookDownload(server.url(path).toString(), bytes, hash)

    @Test fun streamsVerifiesAndReportsProgress() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val progress = mutableListOf<Long>()
        val file = service.download(book()) { received, total ->
            progress += received
            assertEquals(payload.size.toLong(), total)
        }
        assertTrue(file.readBytes().contentEquals(payload))
        assertEquals(payload.size.toLong(), progress.last())
        assertTrue(file.name.startsWith("book-download-") && file.name.endsWith(".zip"))
    }

    @Test fun createsTheTemporaryDirectoryOfAFreshInstall() = runTest {
        val missing = File(folder.root, "downloads")
        val fresh = BookDownloadService(BookDownloadService.defaultClient(), missing) { it.host == server.hostName }
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val file = fresh.download(book())
        assertEquals(missing, file.parentFile)
        assertTrue(file.readBytes().contentEquals(payload))
    }

    @Test fun followsAllowedRedirectsOnlyAndInsistsOn200() = runTest {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/moved.zip")))
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertTrue(service.download(book()).exists())

        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example/book.zip"))
        assertTrue(runCatching { service.download(book()) }.exceptionOrNull() is BookDownloadException.InvalidAddress)

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(runCatching { service.download(book()) }.exceptionOrNull() is BookDownloadException.DownloadFailed)
    }

    @Test fun damagedAndOversizedBodiesLeaveNoFile() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertTrue(
            runCatching {
                service.download(
                    book(hash = "0".repeat(64)),
                )
            }.exceptionOrNull() is BookDownloadException.DamagedFile,
        )
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertTrue(
            runCatching { service.download(book(bytes = 10)) }.exceptionOrNull() is BookDownloadException.DamagedFile,
        )
        assertFalse(folder.root.listFiles().orEmpty().any { it.name.endsWith(".zip") })
    }

    @Test fun refusesBadMetadataAndAddressesBeforeConnecting() = runTest {
        fun failure(download: BookDownload): Throwable? {
            return runCatching { runBlocking { service.download(download) } }.exceptionOrNull()
        }
        assertTrue(failure(book(hash = "xyz")) is BookDownloadException.InvalidMetadata)
        assertTrue(failure(book(bytes = 0)) is BookDownloadException.InvalidMetadata)
        val elsewhere = BookDownload("https://evil.example/book.zip", 1, sha256)
        assertTrue(failure(elsewhere) is BookDownloadException.InvalidAddress)
        assertEquals(0, server.requestCount)
    }

    /** R3-AND1-05: an app stopped during a download never deletes the file itself. */
    @Test fun theStartOfTheAppRemovesTheArchivesOfAStoppedOne() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val abandoned = service.download(book())
        val other = folder.newFile("other.zip")
        service.removeAbandonedDownloads()
        assertFalse(abandoned.exists())
        assertTrue(other.exists())
        BookDownloadService(BookDownloadService.defaultClient(), File(folder.root, "none")).removeAbandonedDownloads()
    }
}
