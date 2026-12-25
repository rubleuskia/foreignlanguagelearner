package com.rubleuskia.foreignlanguagelearner.network.feedback

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** A failed feedback call: the server's status, or null when there was no usable reply. */
open class FeedbackException(
    val status: Int?,
    override val text: LocalizableMessage,
    cause: Throwable? = null,
) : IOException(text.toString(), cause), LocalizableFailure

/** Every place for a message without an answer is taken; the UI localizes the message. */
class FeedbackLimitException : FeedbackException(HTTP_CONFLICT, LocalizableMessage(MESSAGE)) {
    companion object {
        const val MESSAGE =
            "Too many messages are waiting for an answer. You can write again after we answer one of them."
        private const val HTTP_CONFLICT = 409
    }
}

/** Sends feedback of the signed-in account and reads the answers (`FeedbackService.swift`). */
class FeedbackService(
    private val authentication: AccountSession,
    private val baseUrl: HttpUrl = authentication.apiUrl,
    client: OkHttpClient = HttpExchange.client(TIMEOUT_SECONDS),
) {
    private val client = client.withCallTimeout(TIMEOUT_SECONDS)

    @Serializable
    private data class ErrorBody(val error: Detail) {
        @Serializable
        data class Detail(val code: String)
    }

    @Throws(AccountSessionException::class, FeedbackException::class, IOException::class)
    suspend fun list(): FeedbackList {
        val reply = request(null)
        if (reply.code != HTTP_OK) throw FeedbackException(reply.code, LocalizableMessage(NOT_LOADED, reply.code))
        return decode(FeedbackList.serializer(), reply, NOT_LOADED)
    }

    @Throws(AccountSessionException::class, FeedbackException::class, IOException::class)
    suspend fun send(draft: FeedbackDraft): FeedbackMessage {
        val reply = request(json.encodeToString(FeedbackDraft.serializer(), draft).toByteArray())
        if (reply.code != HTTP_OK && reply.code != HTTP_CREATED) {
            val code = runCatching {
                json.decodeFromString(
                    ErrorBody.serializer(),
                    reply.text,
                )
            }.getOrNull()?.error?.code
            if (code == "FEEDBACK_LIMIT") throw FeedbackLimitException()
            throw FeedbackException(reply.code, LocalizableMessage(NOT_SENT, reply.code))
        }
        return decode(FeedbackMessage.serializer(), reply, NOT_SENT)
    }

    private fun <T> decode(type: DeserializationStrategy<T>, reply: HttpReply, message: String): T = try {
        json.decodeFromString(type, reply.text)
    } catch (error: IllegalArgumentException) {
        throw FeedbackException(reply.code, LocalizableMessage(message, reply.code), error)
    }

    /** A POST of [body], or a GET without one; retried once after a rejected token. */
    private suspend fun request(body: ByteArray?): HttpReply {
        var lease = authentication.lease()
        var reply = perform(lease.token, body)
        authentication.validate(lease)
        if (reply.code == HTTP_UNAUTHORIZED) {
            lease = authentication.lease(rejected = lease)
            reply = perform(lease.token, body)
            authentication.validate(lease)
        }
        return when (reply.code) {
            HTTP_UNAUTHORIZED -> throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
            HTTP_FORBIDDEN -> throw AccountSessionException(AccountSessionError.DENIED)
            else -> reply
        }
    }

    private suspend fun perform(token: String, body: ByteArray?): HttpReply = try {
        client.exchange(
            Request.Builder()
                .url(baseUrl.newBuilder().addPathSegments("v1/feedback").build())
                .header("Authorization", "Bearer $token")
                .method(if (body == null) "GET" else "POST", body?.toRequestBody(JSON_TYPE))
                .build(),
        )
    } catch (error: IOException) {
        val failure = HttpExchange.classify(error)
        if (failure == HttpFailure.CANCELLED) coroutineContext.ensureActive()
        throw FeedbackException(null, LocalizableMessage(failure.userMessage), error)
    }

    companion object {
        const val NOT_SENT = "The message was not sent (%d). Please try again."
        const val NOT_LOADED = "Your messages could not be loaded (%d). Please try again."
        private const val TIMEOUT_SECONDS = 60L
        private const val HTTP_OK = 200
        private const val HTTP_CREATED = 201
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
