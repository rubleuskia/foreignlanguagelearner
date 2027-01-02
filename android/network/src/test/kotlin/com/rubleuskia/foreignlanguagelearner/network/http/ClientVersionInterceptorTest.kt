package com.rubleuskia.foreignlanguagelearner.network.http

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.translation.AccountTranslationClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

class ClientVersionInterceptorTest {
    @get:Rule val server = MockWebServer()

    private val gate = AppUpdateGate()

    private fun client(host: String = server.hostName): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(ClientVersionInterceptor(host, ClientVersion("1.2.0", 7, debug = false), gate)).build()

    private fun request() = Request.Builder().url(server.url("/v1/me")).build()
    private fun refusal(status: Int = 426) =
        MockResponse().setResponseCode(status).setBody("""{"schema_version":1,"error":{"code":"UPDATE_REQUIRED"}}""")

    @Test fun onlyTheBackendLearnsTheVersion() = runTest {
        repeat(2) { server.enqueue(MockResponse()) }
        client().exchange(request())
        client(host = "api.example.invalid").exchange(request())
        assertEquals("android/1.2.0/7/release", server.takeRequest().getHeader("X-Client"))
        assertNull(server.takeRequest().getHeader("X-Client"))
        assertEquals("android/0.0.1/1/debug", ClientVersion("0.0.1", 1, debug = true).header)
    }

    @Test fun aRefusedVersionAsksForAnUpdate() = runTest {
        server.enqueue(refusal())
        try {
            client().exchange(request())
            fail("The refusal passed as an answer")
        } catch (error: UpdateRequiredException) {
            assertEquals(HttpFailure.UPDATE_REQUIRED, HttpExchange.classify(error))
            assertEquals(ContextAnalysisError.UPDATE_REQUIRED, AccountTranslationClient.map(error))
        }
        assertTrue(gate.required.value)
    }

    @Test fun otherAnswersPassUnchanged() = runTest {
        val upgrade = MockResponse().setResponseCode(426)
        val answers = listOf(refusal(status = 403), upgrade.clone().setBody("{}"), upgrade)
        answers.forEach(server::enqueue)
        assertEquals(listOf(403, 426, 426), answers.map { client().exchange(request()).code })
        server.enqueue(refusal())
        assertEquals(426, client(host = "api.example.invalid").exchange(request()).code)
        assertFalse(gate.required.value)
    }
}
