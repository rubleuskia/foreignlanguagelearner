package com.rubleuskia.foreignlanguagelearner.network.report

import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** A report the server refused; the message is the English key the UI localizes with the status substituted. */
class SyncReportException(val status: Int) : IOException("The report was not sent ($status). Please try again.")

/** Sends sync reports to the operator API; the same report can be resent safely after a network error. */
class SyncReportService(
    private val authentication: AccountSession,
    private val baseUrl: HttpUrl = authentication.apiUrl,
    client: OkHttpClient = HttpExchange.client(TIMEOUT_SECONDS),
) {
    private val client = client.withCallTimeout(TIMEOUT_SECONDS)

    @Throws(AccountSessionException::class, SyncReportException::class, IOException::class)
    suspend fun send(report: SyncReport) {
        val body = report.encoded()
        if (body.size > SyncReport.MAXIMUM_BODY_BYTES) throw SyncReportException(HTTP_TOO_LARGE)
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
            else -> throw SyncReportException(reply.code)
        }
    }

    private suspend fun post(token: String, body: ByteArray): HttpReply = client.exchange(
        Request.Builder()
            .url(baseUrl.newBuilder().addPathSegments("v1/sync-reports").build())
            .post(body.toRequestBody(JSON_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $token")
            .build(),
    )

    private companion object {
        const val TIMEOUT_SECONDS = 60L
        const val HTTP_OK = 200
        const val HTTP_CREATED = 201
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_LARGE = 413
        val JSON_TYPE = "application/json".toMediaType()
    }
}
