package com.rubleuskia.foreignlanguagelearner.network.feedback

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.tokens
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackServiceTest {
    private val server = MockWebServer()
    private val draft = FeedbackDraft(1, "id", "Привет", SyncReport.Client("1.0", "Android 15", "Pixel", "ru_RU"))

    @After fun shutdown() = server.shutdown()

    private fun service(): FeedbackService {
        val credentials = AccountCredentials(
            "client",
            server.url("/").toString(),
            SignInProvider.GOOGLE, "s", null, null, false, "access", "refresh", System.currentTimeMillis() + 900_000,
        )
        val session = AccountTestSupport.session(
            server,
            MemoryAccountCredentialStore(credentials),
            HttpExchange.client(20),
        )
        return FeedbackService(session, server.url("/"), HttpExchange.client(20))
    }

    @Test fun listReadsAnswersAndCountsWaitingMessages() = runTest {
        server.enqueue(
            json(
                """{"schema_version":1,"pending_limit":1,"items":[{"id":"b","text":"two","status":"pending","created_at":7},""" +
                    """{"id":"a","text":"one","status":"answered","created_at":5,"answer":"ok","answered_at":6}]}""",
            ),
        )
        val list = service().list()
        assertTrue(list.limitReached)
        assertEquals(FeedbackMessage("a", "one", FeedbackStatus.ANSWERED, 5, "ok", 6), list.items[1])
        val request = server.takeRequest()
        assertEquals("GET /v1/feedback", "${request.method} ${request.path}")
        assertEquals("Bearer access", request.getHeader("Authorization"))
    }

    @Test fun sendPostsTheServerContractAndRepeatsItAfter401() = runTest {
        server.enqueue(json("{}", status = 401))
        server.enqueue(tokens())
        server.enqueue(json("""{"id":"id","text":"Привет","status":"pending","created_at":7}""", status = 201))
        assertEquals(FeedbackStatus.PENDING, service().send(draft).status)
        val body = server.takeRequest().body.readUtf8()
        assertEquals(
            """{"schema_version":1,"feedback_id":"id","text":"Привет",""" +
                """"client":{"app_version":"1.0","os":"Android 15","device":"Pixel","locale":"ru_RU"}}""",
            body,
        )
        server.takeRequest()
        assertEquals(body, server.takeRequest().body.readUtf8())
    }

    @Test fun refusalsAreExplained() = runTest {
        val service = service()
        server.enqueue(json("""{"error":{"code":"FEEDBACK_LIMIT"}}""", status = 409))
        assertTrue(runCatching { service.send(draft) }.exceptionOrNull() is FeedbackLimitException)
        server.enqueue(json("""{"error":{"code":"IDEMPOTENCY_CONFLICT"}}""", status = 409))
        assertEquals(
            "The message was not sent (409). Please try again.",
            runCatching { service.send(draft) }.exceptionOrNull()?.message,
        )
        server.enqueue(json("{}", status = 500))
        assertEquals(
            "Your messages could not be loaded (500). Please try again.",
            runCatching { service.list() }.exceptionOrNull()?.message,
        )
    }

    @Test fun cleanTrimsAndDropsControlCharacters() {
        assertEquals("a\n\tb", FeedbackDraft.clean("  a\u0000\n\tb \n"))
    }
}
