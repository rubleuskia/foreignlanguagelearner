package com.rubleuskia.foreignlanguagelearner.network.http

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A finished HTTP exchange: the status, the whole body and the headers, the Kotlin form of `(Data, HTTPURLResponse)`. */
class HttpReply(val code: Int, val body: ByteArray, val headers: Headers) {
    val text: String get() = body.toString(Charsets.UTF_8)
}

/** Why an exchange produced no reply: the three `URLError` cases the iOS clients distinguish. */
enum class HttpFailure { TIMEOUT, CANCELLED, NETWORK }

object HttpExchange {
    private const val TIMEOUT_MESSAGE = "timeout"

    /** Runs the call on OkHttp's dispatcher, reads the body to the end and cancels the call when the coroutine is cancelled. */
    suspend fun OkHttpClient.exchange(request: Request): HttpReply = suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use { HttpReply(it.code, it.body?.bytes() ?: ByteArray(0), it.headers) }
                    } catch (error: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                        return
                    }
                    if (continuation.isActive) continuation.resume(reply)
                }
            },
        )
    }

    /** `URLError.code` of an OkHttp failure: call and socket timeouts, an explicit cancel, anything else is the network. */
    fun classify(error: IOException): HttpFailure = when {
        error is InterruptedIOException && error.message == TIMEOUT_MESSAGE -> HttpFailure.TIMEOUT
        error is InterruptedIOException -> HttpFailure.TIMEOUT
        error.message == "Canceled" -> HttpFailure.CANCELLED
        else -> HttpFailure.NETWORK
    }

    /**
     * The ephemeral session of the iOS clients: no cookies, no cache, one call timeout for the whole exchange. OkHttp's
     * own retry stays on: it covers a stale pooled connection and the IPv6 → IPv4 fallback, never a request the server
     * may have read (a lost response is retried once by the callers, with the same idempotency key).
     */
    fun client(callTimeoutSeconds: Long): OkHttpClient = OkHttpClient.Builder()
        .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
        .build()

    fun OkHttpClient.withCallTimeout(seconds: Long): OkHttpClient =
        newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build()

    /**
     * A body OkHttp sends once: like `URLSession`, a request the server may have read is never re-sent silently (no
     * retry of a 408 or of a connection lost after the body went out). The callers retry with the same idempotency key.
     */
    fun ByteArray.toOneShotBody(type: MediaType?): RequestBody = object : RequestBody() {
        override fun contentType(): MediaType? = type
        override fun contentLength(): Long = size.toLong()
        override fun isOneShot(): Boolean = true
        override fun writeTo(sink: BufferedSink) {
            sink.write(this@toOneShotBody)
        }
    }
}
