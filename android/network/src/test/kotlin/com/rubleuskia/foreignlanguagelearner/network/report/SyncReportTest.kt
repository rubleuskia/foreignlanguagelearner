package com.rubleuskia.foreignlanguagelearner.network.report

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptWordTiming
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.tokens
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

class SyncReportTest {
    private val server = MockWebServer()

    @After fun shutdown() = server.shutdown()

    @Test fun captureTakesTheActiveCueWithNeighboursAndEncodesTheServerContract() {
        val track = LearningTrack(
            id = "t1",
            title = "Rozdział 1",
            mediaFilename = "a.m4a",
            subtitleFilename = "a.vtt",
            duration = 100.0,
            alignmentStatus = TrackAlignmentStatus.REVIEW_REQUIRED,
            wordTimingsFilename = "w.json",
        )
        val item = SyncReportSource("Lalka", null, "pl", "", listOf(track))
        val segments = (0 until 10).map { index -> TranscriptSegment(index * 10.0, index * 10.0 + 9, "Fraza $index") }
        val words = (0 until 60).map { TranscriptWordTiming(Utf16Range(0, 5), it.toDouble(), it + 0.5, true) }
        val document = TranscriptDocument(segments, wordTimings = words)
        val client = SyncReport.Client("1.0 (1)", "Android 15", "Pixel", "ru_RU")
        val playback = SyncReport.PlaybackState(52.0, 1.25, true, "track")
        val report = SyncReport.capture(item, track, document, playback, client, Instant.EPOCH)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8), report.segments.map { it.index })
        assertEquals(listOf(5), report.segments.filter { it.active }.map { it.index })
        assertEquals(40, report.words.size)
        assertEquals("review-required", report.track.alignmentStatus)
        assertEquals("1970-01-01T00:00:00Z", report.reportedAt)
        assertNotNull(UUID.fromString(report.reportId))
        // The wire shape under test: the only place the test looks at untyped JSON.
        val json = Json.parseToJsonElement(report.encoded().toString(Charsets.UTF_8)).jsonObject
        assertEquals(
            setOf("schema_version", "report_id", "kind", "reported_at", "book", "track", "playback", "segments", "words", "client"),
            json.keys,
        )
        assertEquals(1.25, json["playback"]!!.jsonObject["rate"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("true", json["track"]!!.jsonObject["has_word_timings"]!!.jsonPrimitive.content)
        assertEquals("1", json["book"]!!.jsonObject["track_count"]!!.jsonPrimitive.content)
        assertNull(json["book"]!!.jsonObject["library_id"]) // `encodeIfPresent`: an absent optional is no key.
        assertTrue(
            report.encoded().toString(Charsets.UTF_8)
                .startsWith(
                    """{"book":{"language":"pl","resource_revision":"","title":"Lalka","track_count":1},""" +
                        """"client":{"app_version":"1.0 (1)",""",
                ),
        )
    }

    @Test fun captureInAGapKeepsTheLastStartedCueWithoutMarkingItActive() {
        val track =
            LearningTrack(
                id = "t",
                title = "T",
                mediaFilename = "a.m4a",
                duration = 30.0,
                alignmentStatus = TrackAlignmentStatus.ALIGNED,
            )
        val item = SyncReportSource("Book", null, "pl", "", listOf(track))
        val document = TranscriptDocument(listOf(TranscriptSegment(0.0, 5.0, "A"), TranscriptSegment(20.0, 25.0, "B")))
        val client = SyncReport.Client("1", "Android", "x", "en")
        val playback = SyncReport.PlaybackState(10.0, 1.0, false, "track")
        val report = SyncReport.capture(item, track, document, playback, client)
        assertEquals(listOf(0, 1), report.segments.map { it.index })
        assertTrue(report.segments.none { it.active })
        assertTrue(report.words.isEmpty())
    }

    @Test fun clipDropsControlCharactersAndCountsGraphemes() {
        assertEquals("a\tb\nc", SyncReport.clip("a\tb\u0007\nc", 40))
        assertEquals("👨‍👩‍👧x", SyncReport.clip("👨‍👩‍👧xyz", 2))
        assertEquals(40, SyncReport.clip("x".repeat(100), SyncReport.CLIENT_FIELD_LIMIT).length)
    }

    @Test fun reportIsPostedWithTheBearerTokenAndRetriedOnceAfter401() = runTest {
        val credentials = AccountCredentials(
            "client",
            server.url(
                "/",
            ).toString(),
            SignInProvider.GOOGLE, "s", null, null, true, "access", "refresh", System.currentTimeMillis() + 900_000,
        )
        val session = AccountTestSupport.session(
            server,
            MemoryAccountCredentialStore(credentials),
            HttpExchange.client(20),
        )
        val service = SyncReportService(session, server.url("/"), HttpExchange.client(20))
        val report = report()
        server.enqueue(json("{}", status = 401))
        server.enqueue(tokens())
        server.enqueue(json("{}", status = 201))
        service.send(report)
        val first = server.takeRequest()
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals("POST", first.method)
        assertEquals("/v1/sync-reports", first.path)
        assertEquals("application/json", first.getHeader("Content-Type"))
        assertEquals("Bearer access", first.getHeader("Authorization"))
        assertEquals("Bearer new-access", second.getHeader("Authorization"))
        assertEquals(report.encoded().toString(Charsets.UTF_8), second.body.readUtf8())

        server.enqueue(json("{}", status = 403))
        val denied = runCatching { service.send(report) }.exceptionOrNull()
        assertEquals(AccountSessionError.DENIED, (denied as AccountSessionException).error)
        server.enqueue(json("{}", status = 500))
        val failed = runCatching { service.send(report) }.exceptionOrNull()
        assertEquals("The report was not sent (500). Please try again.", (failed as SyncReportException).message)
        assertEquals(500, failed.status)

        server.enqueue(json("{\"ok\":true}").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val dropped = runCatching { service.send(report) }.exceptionOrNull()
        assertEquals(HttpFailure.NETWORK.userMessage, (dropped as SyncReportException).message)
        assertEquals(null, dropped.status)
    }

    /** iOS has no local size limit: a long report goes to the server, which answers 413 like any other status. */
    @Test fun aLargeReportIsSentAndTheServersRefusalIsShown() = runTest {
        val credentials = AccountCredentials(
            "client",
            server.url("/").toString(),
            SignInProvider.GOOGLE, "s", null, null, true, "access", "refresh", System.currentTimeMillis() + 900_000,
        )
        val session = AccountTestSupport.session(
            server,
            MemoryAccountCredentialStore(credentials),
            HttpExchange.client(20),
        )
        val service = SyncReportService(session, server.url("/"), HttpExchange.client(20))
        val report = report().copy(comment = "x".repeat(40_000))
        server.enqueue(json("{}", status = 413))
        val refused = runCatching { service.send(report) }.exceptionOrNull()
        assertEquals("The report was not sent (413). Please try again.", (refused as SyncReportException).message)
        assertTrue(server.takeRequest().bodySize > 16 * 1024)
    }

    private fun report(): SyncReport {
        val track = LearningTrack(id = "t", title = "T", mediaFilename = "a.m4a", duration = 30.0)
        val document = TranscriptDocument(listOf(TranscriptSegment(0.0, 5.0, "A")))
        return SyncReport.capture(
            SyncReportSource("Book", "lalka", "pl", "r1", listOf(track)),
            track,
            document,
            SyncReport.PlaybackState(1.0, 1.0, true, "track"),
            SyncReport.Client("1", "Android 15", "x", "en"),
        )
    }
}
