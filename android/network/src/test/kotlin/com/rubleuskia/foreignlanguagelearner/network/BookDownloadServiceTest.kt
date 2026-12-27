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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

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

    private val resuming by lazy {
        BookDownloadService(BookDownloadService.defaultClient(), folder.root, List(2) { Duration.ZERO }) {
            it.host == server.hostName
        }
    }

    /** The whole file is promised and the connection ends halfway. */
    private fun broken(from: Int = 0) = part(from).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)

    private fun part(from: Int) = MockResponse().setBody(Buffer().write(payload, from, payload.size - from)).apply {
        if (from > 0) {
            setResponseCode(206)
            setHeader("Content-Range", "bytes $from-${payload.size - 1}/${payload.size}")
        }
    }

    /** Breaks every request of [breaks] in turn, then sends the rest; the offsets that were asked for are in [offsets]. */
    private fun serve(breaks: Int, offsets: MutableList<Int>, rest: (Int) -> MockResponse = ::part) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.getHeader("Range")?.removeSurrounding("bytes=", "-")?.toInt() ?: 0
                offsets += from
                return if (offsets.size <= breaks) broken(from) else rest(from)
            }
        }
    }

    @Test fun aBrokenTransferGoesOnFromTheReceivedBytes() = runTest {
        val offsets = CopyOnWriteArrayList<Int>()
        serve(breaks = 2, offsets)
        val file = resuming.download(book())
        assertTrue(file.readBytes().contentEquals(payload))
        assertEquals(3, offsets.size)
        assertTrue("$offsets", offsets[0] == 0 && offsets[1] > 0 && offsets[2] > offsets[1])
    }

    @Test fun aServerThatSendsTheWholeFileAgainStartsItOver() = runTest {
        val offsets = CopyOnWriteArrayList<Int>()
        serve(breaks = 1, offsets) { part(0) }
        assertTrue(resuming.download(book()).readBytes().contentEquals(payload))
        assertEquals(2, offsets.size)
    }

    @Test fun theDownloadFailsWhenTheAttemptsRunOut() = runTest {
        val offsets = CopyOnWriteArrayList<Int>()
        serve(breaks = Int.MAX_VALUE, offsets)
        assertTrue(runCatching { resuming.download(book()) }.exceptionOrNull() is BookDownloadException.DownloadFailed)
        assertEquals(3, offsets.size)
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun aTransferThatNeverBeganIsNotRepeated() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertTrue(runCatching { resuming.download(book()) }.exceptionOrNull() is BookDownloadException.DownloadFailed)
        assertEquals(1, server.requestCount)
    }

    @Test fun anExpiredLinkIsRenewedOnceAndKeepsTheReceivedBytes() = runTest {
        val offsets = CopyOnWriteArrayList<Int>()
        val expired = MockResponse().setResponseCode(403)
        serve(breaks = 1, offsets) { from -> if (offsets.size == 2) expired else part(from) }
        var renewals = 0
        val file = resuming.download(book(), renewed = { book(path = "/fresh.zip").also { renewals++ } })
        assertTrue(file.readBytes().contentEquals(payload))
        assertEquals(1, renewals)
        assertTrue("$offsets", offsets[1] > 0 && offsets[2] == offsets[1])

        offsets.clear()
        serve(breaks = 1, offsets) { MockResponse().setResponseCode(403) }
        val refused = runCatching { resuming.download(book(), renewed = { book() }) }.exceptionOrNull()
        assertTrue(refused is BookDownloadException.DownloadFailed)
        assertEquals(3, offsets.size)
    }

    @Test fun aRenewedLinkMustLeadToTheSameFileAtAnAllowedPlace() = runTest {
        val elsewhere = BookDownload("https://evil.example/book.zip", payload.size.toLong(), sha256)
        val links = listOf(
            book(bytes = 5) to BookDownloadException.InvalidMetadata::class,
            elsewhere to BookDownloadException.InvalidAddress::class,
        )
        for ((link, expected) in links) {
            val offsets = CopyOnWriteArrayList<Int>()
            serve(breaks = 1, offsets) { MockResponse().setResponseCode(403) }
            val failure = runCatching { resuming.download(book(), renewed = { link }) }.exceptionOrNull()
            assertEquals(expected, failure!!::class)
            assertEquals(2, offsets.size)
        }
    }

    @Test fun cancellingStopsTheWaitBeforeTheNextAttempt() = runBlocking {
        val offsets = CopyOnWriteArrayList<Int>()
        serve(breaks = Int.MAX_VALUE, offsets)
        val patient = BookDownloadService(BookDownloadService.defaultClient(), folder.root, listOf(1.hours)) {
            it.host == server.hostName
        }
        val download = async(Dispatchers.IO) { patient.download(book()) }
        while (offsets.isEmpty()) delay(20)
        delay(500)
        download.cancel()
        withTimeout(5_000) { download.join() }
        assertTrue(download.getCompletionExceptionOrNull() is CancellationException)
        assertEquals(1, offsets.size)
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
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
