package com.rubleuskia.foreignlanguagelearner.network.http

import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A model answer or an alignment reply can stay silent longer than OkHttp's default ten seconds of read timeout: the
 * socket timeouts follow the call timeout, as `URLSession`'s request timeout does, and only the connection keeps a
 * short limit of its own.
 */
class HttpExchangeTest {
    @Test fun readAndWriteTimeoutsFollowTheCallTimeout() {
        val client = HttpExchange.client(90)
        assertEquals(90_000, client.callTimeoutMillis)
        assertEquals(90_000, client.readTimeoutMillis)
        assertEquals(90_000, client.writeTimeoutMillis)
        assertEquals(HttpExchange.CONNECT_TIMEOUT_SECONDS * 1_000, client.connectTimeoutMillis.toLong())
    }

    @Test fun aDerivedClientChangesEveryTimeoutTogether() {
        val client = HttpExchange.client(20).withCallTimeout(150)
        assertEquals(150_000, client.callTimeoutMillis)
        assertEquals(150_000, client.readTimeoutMillis)
        assertEquals(150_000, client.writeTimeoutMillis)
    }
}
