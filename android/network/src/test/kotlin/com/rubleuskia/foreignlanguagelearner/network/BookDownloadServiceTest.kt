package com.rubleuskia.foreignlanguagelearner.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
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

    /** R4-AND1-02: "Cancel" and a closing profile wait for the download to stop, not for the network. */
    /** R4-PAR-07: the caller left between the last byte and the answer, so nobody knows where the file is. */
    @Test fun aWholeFileWhoseCallerLeftIsDeleted() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        // The caller's dispatcher stands still while the download ends on its own thread.
        val download = launch(StandardTestDispatcher(testScheduler)) { service.download(book()) }
        testScheduler.runCurrent()
        val whole = { folder.root.listFiles().orEmpty().any { it.length() == payload.size.toLong() } }
        while (!whole()) Thread.sleep(20)
        Thread.sleep(300)
        assertTrue(whole())
        download.cancel()
        testScheduler.runCurrent()
        assertTrue(download.isCompleted)
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun cancellingEndsADownloadThatWaitsForTheNetwork() = runBlocking {
        val stalled = listOf(
            MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE),
            // The rest of the promised body never comes.
            MockResponse().setBody(Buffer().write(payload, 0, 1000)).setHeader("Content-Length", payload.size),
        )
        for (response in stalled) {
            server.enqueue(response)
            val download = async(Dispatchers.IO) { service.download(book()) }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            delay(300)
            download.cancel()
            withTimeout(5_000) { download.join() }
            assertTrue(download.getCompletionExceptionOrNull() is CancellationException)
            assertTrue(folder.root.listFiles().orEmpty().isEmpty())
        }
    }
}
