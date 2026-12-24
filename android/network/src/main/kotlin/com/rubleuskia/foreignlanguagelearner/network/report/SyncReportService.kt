package com.rubleuskia.foreignlanguagelearner.network.report

import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import com.rubleuskia.foreignlanguagelearner.network.http.MessageFormatter
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * A report that did not arrive: the server's status, or null when there was no reply. The message is already in
 * the interface language (`SyncReportService.swift` formats it the same way).
 */
class SyncReportException(val status: Int?, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Sends sync reports to the operator API; the same report can be resent safely after a network error. */
class SyncReportService(
    private val authentication: AccountSession,
    private val baseUrl: HttpUrl = authentication.apiUrl,
    client: OkHttpClient = HttpExchange.client(TIMEOUT_SECONDS),
    private val formatter: MessageFormatter = MessageFormatter.ENGLISH,
) {
    private val client = client.withCallTimeout(TIMEOUT_SECONDS)

    @Throws(AccountSessionException::class, SyncReportException::class, IOException::class)
    suspend fun send(report: SyncReport) {
        val body = report.encoded()
        var lease = authentication.lease()
        var reply = post(lease.token, body)
        authentication.validate(lease)
        if (reply.code == HTTP_UNAUTHORIZED) {
            // The report id makes the retry idempotent.
            lease = authentication.lease(rejected = lease)
            reply = post(lease.token, body)
            authentication.validate(lease)
        }
        when (reply.code) {
            HTTP_OK, HTTP_CREATED -> return
            HTTP_UNAUTHORIZED -> throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
            HTTP_FORBIDDEN -> throw AccountSessionException(AccountSessionError.DENIED)
            else -> throw SyncReportException(reply.code, formatter.format(NOT_SENT_WITH_STATUS, reply.code))
        }
    }

    private suspend fun post(token: String, body: ByteArray): HttpReply = try {
        client.exchange(
            Request.Builder()
                .url(baseUrl.newBuilder().addPathSegments("v1/sync-reports").build())
                .post(body.toRequestBody(JSON_TYPE))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer $token")
                .build(),
        )
    } catch (error: IOException) {
        val failure = HttpExchange.classify(error)
        if (failure == HttpFailure.CANCELLED) coroutineContext.ensureActive()
        throw SyncReportException(null, failure.userMessage, error)
    }

    companion object {
        /** `SyncReportService.swift`: the status goes into the localized template. */
        const val NOT_SENT_WITH_STATUS = "The report was not sent (%d). Please try again."
        private const val TIMEOUT_SECONDS = 60L
        private const val HTTP_OK = 200
        private const val HTTP_CREATED = 201
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val JSON_TYPE = "application/json".toMediaType()
    }
}
