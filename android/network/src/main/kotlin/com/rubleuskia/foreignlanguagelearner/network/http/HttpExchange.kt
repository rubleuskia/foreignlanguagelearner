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

/** Why an exchange produced no reply to use: the three `URLError` cases the iOS clients distinguish and a refused version. */
enum class HttpFailure(
    /** The English key the UI localizes; iOS shows the system text of the `URLError` instead. */
    val userMessage: String,
) {
    TIMEOUT("The request timed out. Try again."),
    CANCELLED("The request was cancelled."),
    NETWORK("No network connection. Check the connection and try again."),

    /** The backend no longer serves this version of the app ([UpdateRequiredException]). */
    UPDATE_REQUIRED("This version of the app is no longer supported. Update the app to continue."),
}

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
        error is UpdateRequiredException -> HttpFailure.UPDATE_REQUIRED
        error is InterruptedIOException && error.message == TIMEOUT_MESSAGE -> HttpFailure.TIMEOUT
        error is InterruptedIOException -> HttpFailure.TIMEOUT
        error.message == "Canceled" -> HttpFailure.CANCELLED
        else -> HttpFailure.NETWORK
    }

    /** Establishing the connection gets its own, shorter limit, as `URLSession` does before the request timeout. */
    const val CONNECT_TIMEOUT_SECONDS = 15L

    /**
     * The ephemeral session of the iOS clients: no cookies, no cache, one call timeout for the whole exchange. The
     * socket read and write timeouts match it, because a model answer or an alignment reply may take longer than
     * OkHttp's default ten seconds of silence. OkHttp's own retry stays on: it covers a stale pooled connection and
     * the IPv6 → IPv4 fallback, never a request the server may have read (a lost response is retried once by the
     * callers, with the same idempotency key).
     */
    fun client(
        callTimeoutSeconds: Long,
    ): OkHttpClient = OkHttpClient.Builder().withCallTimeout(callTimeoutSeconds).build()

    fun OkHttpClient.withCallTimeout(seconds: Long): OkHttpClient = newBuilder().withCallTimeout(seconds).build()

    private fun OkHttpClient.Builder.withCallTimeout(seconds: Long): OkHttpClient.Builder = this
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(seconds, TimeUnit.SECONDS)
        .writeTimeout(seconds, TimeUnit.SECONDS)
        .callTimeout(seconds, TimeUnit.SECONDS)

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
