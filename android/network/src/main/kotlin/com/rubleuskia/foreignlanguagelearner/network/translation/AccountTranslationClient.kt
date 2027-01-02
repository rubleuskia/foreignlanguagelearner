package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.context.ListeningChoices
import com.rubleuskia.foreignlanguagelearner.core.context.MarkdownText
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.context.QuestionQuota
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionLimits
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.toOneShotBody
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * LLM requests through the shared backend, authorized by the Google sign-in ([AccountSession]). The server chooses the
 * model and prompts. Every request carries an idempotency key: a retry with the same key never pays for the model twice.
 */
class AccountTranslationClient(
    private val session: AccountSession,
    private val baseUrl: HttpUrl = session.apiUrl,
    client: OkHttpClient = HttpExchange.client(REQUEST_TIMEOUT_SECONDS),
    private val log: DiagnosticLog? = null,
    /** The longest time spent waiting for a running request; the server reports a request running longer as `outcome_unknown`. */
    private val pollingBudgetMillis: Long = DEFAULT_POLLING_BUDGET_MILLIS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** [quota] is `question_quota`, carried by the envelopes of sentence questions only. */
    class Reply<Result>(val requestID: String, val result: Result, val quota: QuestionQuota? = null)

    @Serializable
    private data class Envelope<Result>(
        @SerialName("schema_version") val schemaVersion: Int,
        @SerialName("request_id") val requestID: String,
        val state: String,
        val result: Result? = null,
        @SerialName("question_quota") val questionQuota: QuotaBody? = null,
    )

    @Serializable
    private data class QuotaBody(val limit: Int, val used: Int, val remaining: Int) {
        fun toQuota() = QuestionQuota(limit = limit, used = used, remaining = remaining)
    }

    @Serializable
    private data class AnswerValue(val answer: String)

    @Serializable
    private data class ErrorBody(val error: Detail) {
        @Serializable
        data class Detail(val code: String)
    }

    @Serializable
    private data class ListeningValue(val distractors: List<String>)

    @Serializable
    private data class PageValue(val translations: List<String>)

    private val client = client.withCallTimeout(REQUEST_TIMEOUT_SECONDS)

    @Throws(ContextAnalysisException::class)
    suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult {
        val payload = TranslationPayload(request)
        payload.validate(TranslationPayload.KIND_CONTEXT)
        val reply =
            run(
                "v1/context-analyses",
                encode(TranslationPayload.serializer(), payload),
                ContextAnalysisReply.Value.serializer(),
            )
        return ContextAnalysisReply.result(
            reply.result.phraseTranslation,
            reply.result.wordExplanations,
            request,
            reply.requestID,
        )
    }

    @Throws(ContextAnalysisException::class)
    suspend fun explain(input: WordExplanationInput): WordExplanation {
        val payload = TranslationPayload(input)
        payload.validate(TranslationPayload.KIND_WORD)
        return run(
            "v1/word-explanations",
            encode(TranslationPayload.serializer(), payload),
            WordExplanation.serializer(),
        )
            .result.validated()
    }

    @Throws(ContextAnalysisException::class)
    suspend fun listeningChoices(input: ListeningInput): ListeningChoices {
        val payload = ListeningPayload(input)
        payload.validate()
        val reply =
            run("v1/listening-choices", encode(ListeningPayload.serializer(), payload), ListeningValue.serializer())
        // The dictionary translation stays the correct answer whatever the model returned.
        return ListeningChoices(input.dictionaryTranslation, reply.result.distractors).validated()
    }

    /**
     * `POST /v1/page-translations` (`docs/PARALLEL_TEXT.md` §6): the sentences of one page translated together, one
     * translation for each in the same order. A request costs one unit for every few sentences begun, where a sentence
     * sent alone costs a whole one.
     */
    @Throws(ContextAnalysisException::class)
    suspend fun translatePage(request: PageTranslationRequest): List<String> {
        val payload = PageTranslationPayload(request)
        payload.validate()
        val reply =
            run("v1/page-translations", encode(PageTranslationPayload.serializer(), payload), PageValue.serializer())
        val translations = reply.result.translations
        if (translations.size != request.sentences.size) {
            throw ContextAnalysisException(
                ContextAnalysisError.INVALID_OUTPUT,
            )
        }
        return translations
    }

    /** `POST /v1/sentence-questions` (`docs/PARALLEL_TEXT.md` §4): the answer and the day's remaining quota. */
    @Throws(ContextAnalysisException::class)
    suspend fun askSentence(request: SentenceQuestionRequest): SentenceQuestionAnswer {
        val payload = SentenceQuestionPayload(request)
        payload.validate()
        // The contract wants every field, `selected_text` and `question` as `null` when absent.
        val body = SwiftJson.encodeToBytes(
            SentenceQuestionPayload.serializer(),
            payload,
            SwiftJson.Format(sortedKeys = true, escapesSlashes = false, explicitNulls = true),
        )
        val reply = run("v1/sentence-questions", body, AnswerValue.serializer())
        // What is on the screen is what the note of the dictionary keeps.
        val answer = MarkdownText.plain(reply.result.answer)
        if (answer.isEmpty() || answer.length > SentenceQuestionLimits.MAXIMUM_ANSWER_UTF16) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        }
        return SentenceQuestionAnswer(answer, reply.quota)
    }

    /**
     * Submits a request and waits for its result. `key` is fixed for every retry of this request: a lost response, an expired
     * access token or a too-close Lambda deadline resend the same key, so the server returns the original request.
     */
    @Throws(ContextAnalysisException::class)
    suspend fun <Result> run(
        path: String,
        body: ByteArray,
        resultSerializer: KSerializer<Result>,
        key: UUID = UUID.randomUUID(),
    ): Reply<Result> {
        val keyText = key.toString().lowercase(Locale.ROOT)
        val serializer = Envelope.serializer(resultSerializer)
        try {
            var envelope = send(ApiCall(path, METHOD_POST, body, keyText), key, serializer)
            val started = System.nanoTime()
            var delayMillis = INITIAL_POLL_MILLIS
            while (true) {
                when (envelope.state) {
                    STATE_SUCCEEDED -> {
                        val result = envelope.result
                        if (envelope.schemaVersion != SCHEMA_VERSION || result == null) {
                            throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
                        }
                        return Reply(envelope.requestID, result, envelope.questionQuota?.toQuota())
                    }
                    STATE_FAILED -> throw ContextAnalysisException(ContextAnalysisError.SERVER_ERROR)
                    STATE_OUTCOME_UNKNOWN -> throw ContextAnalysisException(ContextAnalysisError.CLOUD_OUTCOME_UNKNOWN)
                    STATE_RUNNING -> Unit
                    else -> throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
                }
                val elapsedMillis = (System.nanoTime() - started) / NANOS_PER_MILLI
                if (elapsedMillis + delayMillis > pollingBudgetMillis) {
                    throw ContextAnalysisException(
                        ContextAnalysisError.TIMEOUT,
                    )
                }
                sleep(delayMillis)
                coroutineContext.ensureActive()
                delayMillis = minOf(delayMillis * 2, MAXIMUM_POLL_MILLIS)
                envelope = send(ApiCall("v1/requests/by-key/$keyText", METHOD_GET, null, null), key, serializer)
            }
        } catch (error: AccountSessionException) {
            throw ContextAnalysisException(map(error.error))
        }
    }

    /** One request of the contract: the route, the method, the body and the idempotency key it carries. */
    private class ApiCall(val path: String, val method: String, val body: ByteArray?, val key: String?)

    /** What was already retried for one logical call. */
    private class Retries {
        var refreshed = false
        var network = false
        var deadline = 0
    }

    /**
     * One logical call: refreshes a rejected access token once, retries a transient network failure once and a too-close
     * server deadline twice, always with the same idempotency key.
     */
    private suspend fun <Result> send(
        call: ApiCall,
        requestID: UUID,
        serializer: KSerializer<Envelope<Result>>,
    ): Envelope<Result> {
        var lease = session.lease()
        val retries = Retries()
        while (true) {
            coroutineContext.ensureActive()
            val reply = exchange(call, lease.token, retries) ?: continue
            session.validate(lease)
            val code = serverCode(reply)
            when {
                reply.code == HTTP_OK || reply.code == HTTP_ACCEPTED -> {
                    return runCatching { json.decodeFromString(serializer, reply.text) }.getOrNull()
                        ?: throw ContextAnalysisException(ContextAnalysisError.DECODING_FAILURE)
                }
                reply.code == HTTP_UNAUTHORIZED && !retries.refreshed -> {
                    retries.refreshed = true
                    lease = session.lease(rejected = lease)
                }
                reply.code == HTTP_UNAVAILABLE && code == DEADLINE_TOO_CLOSE && retries.deadline < MAXIMUM_DEADLINE_RETRIES -> {
                    retries.deadline += 1
                }
                else -> {
                    val mapped = map(reply.code, code)
                    log?.record(
                        DiagnosticLog.Entry(
                            event = "account_request_failed",
                            error = mapped,
                            requestID = requestID,
                            httpStatus = reply.code,
                            serverCode = code,
                        ),
                    )
                    throw ContextAnalysisException(mapped)
                }
            }
        }
    }

    private fun serverCode(reply: HttpReply): String? =
        runCatching { json.decodeFromString(ErrorBody.serializer(), reply.text) }.getOrNull()?.error?.code

    /** The reply, or null when a transient network failure was absorbed by the single retry. */
    private suspend fun exchange(call: ApiCall, token: String, retries: Retries): HttpReply? {
        val builder = Request.Builder()
            .url(baseUrl.newBuilder().addPathSegments(call.path).build())
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .method(call.method, call.body?.toOneShotBody(JSON_TYPE))
        if (call.key != null) builder.header("Idempotency-Key", call.key)
        return try {
            client.exchange(builder.build())
        } catch (error: IOException) {
            val mapped = map(error)
            if (mapped == ContextAnalysisError.CANCELLED) coroutineContext.ensureActive()
            val transient = mapped == ContextAnalysisError.NETWORK_UNAVAILABLE || mapped == ContextAnalysisError.TIMEOUT
            if (retries.network || !transient) throw ContextAnalysisException(mapped)
            retries.network = true
            null
        }
    }

    companion object {
        const val REQUEST_TIMEOUT_SECONDS = 45L
        const val DEFAULT_POLLING_BUDGET_MILLIS = 30_000L
        private const val INITIAL_POLL_MILLIS = 500L
        private const val MAXIMUM_POLL_MILLIS = 4_000L
        private const val MAXIMUM_DEADLINE_RETRIES = 2
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val SCHEMA_VERSION = 1
        private const val METHOD_POST = "POST"
        private const val METHOD_GET = "GET"
        private const val STATE_SUCCEEDED = "succeeded"
        private const val STATE_FAILED = "failed"
        private const val STATE_OUTCOME_UNKNOWN = "outcome_unknown"
        private const val STATE_RUNNING = "running"
        private const val DEADLINE_TOO_CLOSE = "DEADLINE_TOO_CLOSE"
        private const val TRIAL_EXHAUSTED = "TRIAL_EXHAUSTED"
        private const val INVALID_LANGUAGE = "INVALID_LANGUAGE"
        private const val QUESTION_LIMIT_REACHED = "QUESTION_LIMIT_REACHED"
        private const val MONTHLY_LIMIT_REACHED = "MONTHLY_LIMIT_REACHED"
        private const val DAILY_ATTEMPTS_REACHED = "DAILY_ATTEMPTS_REACHED"
        private const val HTTP_OK = 200
        private const val HTTP_ACCEPTED = 202
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_REQUEST_TIMEOUT = 408
        private const val HTTP_CONFLICT = 409
        private const val HTTP_GONE = 410
        private const val HTTP_TOO_LARGE = 413
        private const val HTTP_TOO_MANY = 429
        private const val HTTP_UNAVAILABLE = 503
        private const val HTTP_GATEWAY_TIMEOUT = 504
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        /** `[.sortedKeys, .withoutEscapingSlashes]`, so the body bytes equal the iOS client's. */
        fun <T> encode(serializer: SerializationStrategy<T>, value: T): ByteArray =
            SwiftJson.encodeToBytes(serializer, value, SwiftJson.Format(sortedKeys = true, escapesSlashes = false))

        fun map(status: Int, code: String?): ContextAnalysisError = when (status) {
            HTTP_UNAUTHORIZED -> ContextAnalysisError.UNAUTHORIZED
            // TRIAL_EXHAUSTED is the lifetime free trial of a user without the operator role.
            HTTP_FORBIDDEN -> if (code == TRIAL_EXHAUSTED) ContextAnalysisError.TRIAL_EXHAUSTED else ContextAnalysisError.FORBIDDEN
            HTTP_TOO_MANY -> usedUp(code)
            // IDEMPOTENCY_CONFLICT: the key was reused for another body, an app defect.
            HTTP_CONFLICT -> ContextAnalysisError.INVALID_OUTPUT
            HTTP_GONE -> ContextAnalysisError.CLOUD_RESULT_EXPIRED
            HTTP_TOO_LARGE -> ContextAnalysisError.INPUT_TOO_LARGE
            HTTP_BAD_REQUEST -> if (code == INVALID_LANGUAGE) {
                ContextAnalysisError.INVALID_LANGUAGE
            } else {
                ContextAnalysisError.INVALID_CONTEXT
            }
            HTTP_REQUEST_TIMEOUT, HTTP_GATEWAY_TIMEOUT -> ContextAnalysisError.TIMEOUT
            else -> ContextAnalysisError.SERVER_ERROR
        }

        /**
         * The daily question quota of `v1/sentence-questions`, the calendar month of Premium, the person's attempts of
         * the day, else the daily model limit (ADMISSION_UNAVAILABLE) or API Gateway throttling.
         */
        private fun usedUp(code: String?): ContextAnalysisError = when (code) {
            QUESTION_LIMIT_REACHED -> ContextAnalysisError.QUESTION_LIMIT_REACHED
            MONTHLY_LIMIT_REACHED -> ContextAnalysisError.MONTHLY_LIMIT_REACHED
            DAILY_ATTEMPTS_REACHED -> ContextAnalysisError.DAILY_ATTEMPTS_REACHED
            else -> ContextAnalysisError.RATE_LIMITED
        }

        fun map(error: IOException): ContextAnalysisError = when (HttpExchange.classify(error)) {
            HttpFailure.CANCELLED -> ContextAnalysisError.CANCELLED
            HttpFailure.TIMEOUT -> ContextAnalysisError.TIMEOUT
            HttpFailure.NETWORK -> ContextAnalysisError.NETWORK_UNAVAILABLE
            HttpFailure.UPDATE_REQUIRED -> ContextAnalysisError.UPDATE_REQUIRED
        }

        fun map(error: AccountSessionError): ContextAnalysisError = when (error) {
            AccountSessionError.SIGN_IN_REQUIRED -> ContextAnalysisError.UNAUTHORIZED
            AccountSessionError.DENIED -> ContextAnalysisError.FORBIDDEN
            AccountSessionError.UNAVAILABLE -> ContextAnalysisError.SERVER_ERROR
            AccountSessionError.STORAGE -> ContextAnalysisError.PERSISTENCE
            AccountSessionError.CHANGED -> ContextAnalysisError.CANCELLED
            AccountSessionError.NOT_DELETED -> ContextAnalysisError.SERVER_ERROR
        }
    }
}
