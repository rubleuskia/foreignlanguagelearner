package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.ListeningChoices
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class AccountTranslationClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val http = HttpExchange.client(45)

    @After fun shutdown() = server.shutdown()

    // Context analysis

    @Test fun contextBodyIsExactContractWithLowercaseIdempotencyKey() = runTest {
        server.enqueue(json(succeeded(context())))
        val result = client().analyze(request())
        assertEquals("Он вёл предвыборную агитацию.", result.directTranslation)
        assertEquals("agitację — agitacja — агитация\n\nwyborczą — wyborczy — предвыборный", result.contextExplanation)
        assertEquals("request-1", result.diagnostics?.providerRequestID)
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/context-analyses", sent.path)
        assertEquals("Bearer access", sent.getHeader("Authorization"))
        assertEquals("application/json", sent.getHeader("Content-Type"))
        assertEquals("application/json", sent.getHeader("Accept"))
        val key = sent.getHeader("Idempotency-Key")!!
        assertEquals("The server requires Guid.ToString(\"D\")", UUID.fromString(key).toString().lowercase(), key)
        val body = jsonBody(sent)
        assertEquals(
            setOf(
                "schema_version",
                "selected_text",
                "context",
                "selection_location_utf16",
                "selection_length_utf16",
                "source_language",
                "target_language",
                "words_to_explain",
            ),
            body.keys,
        )
        assertEquals(1, body["schema_version"]!!.jsonPrimitive.content.toInt())
        assertEquals(
            listOf("agitację", "wyborczą"),
            body["words_to_explain"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("pl", body["source_language"]!!.jsonPrimitive.content)
        assertEquals("ru", body["target_language"]!!.jsonPrimitive.content)
    }

    @Test fun runningRequestIsPolledByTheSameKeyUntilItSucceeds() = runTest {
        val sleeps = ArrayList<Long>()
        server.enqueue(json(state("running"), status = 202))
        server.enqueue(json(state("running")))
        server.enqueue(json(succeeded(context())))
        client(sleep = { sleeps += it }).analyze(request())
        assertEquals(3, server.requestCount)
        val first = server.takeRequest()
        val key = first.getHeader("Idempotency-Key")!!
        repeat(2) {
            val poll = server.takeRequest()
            assertEquals("GET", poll.method)
            assertEquals("/v1/requests/by-key/$key", poll.path)
            assertEquals(0, poll.bodySize)
            assertEquals("Bearer access", poll.getHeader("Authorization"))
            assertNull(poll.getHeader("Idempotency-Key"))
        }
        assertEquals(listOf(500L, 1_000L), sleeps)
    }

    @Test fun pollingGivesUpAfterItsBudget() = runTest {
        server.enqueue(json(state("running"), status = 202))
        server.enqueue(json(state("running")))
        server.enqueue(json(state("running")))
        assertError(ContextAnalysisError.TIMEOUT) { client(pollingBudgetMillis = 1_600).analyze(request()) }
        assertEquals(
            3,
            server.requestCount,
        ) // The POST and two polls (0.5 s + 1 s fit the budget; the next 2 s wait does not).
    }

    @Test fun failedAndUnknownOutcomesAreNotResults() = runTest {
        for ((value, expected) in listOf(
            "failed" to ContextAnalysisError.SERVER_ERROR,
            "outcome_unknown" to ContextAnalysisError.CLOUD_OUTCOME_UNKNOWN,
        )) {
            server.enqueue(json(state(value), status = 202))
            assertError(expected) { client().analyze(request()) }
        }
        server.enqueue(json(state("dancing")))
        assertError(ContextAnalysisError.INVALID_OUTPUT) { client().analyze(request()) }
        server.enqueue(json("""{"schema_version":2,"request_id":"r","state":"succeeded","result":${context()}}"""))
        assertError(ContextAnalysisError.INVALID_OUTPUT) { client().analyze(request()) }
        server.enqueue(MockResponse().setBody("not json"))
        assertError(ContextAnalysisError.DECODING_FAILURE) { client().analyze(request()) }
    }

    @Test fun mismatchedWordBreakdownIsRejected() = runTest {
        server.enqueue(
            json(
                succeeded(
                    """{"phrase_translation":"Агитация",""" +
                        """"word_explanations":[{"source_word":"other","lemma":"other","meaning":"другое"}]}""",
                ),
            ),
        )
        assertError(ContextAnalysisError.INVALID_OUTPUT) { client().analyze(request()) }
    }

    // Authorization, limits and retries

    @Test fun rejectedTokenIsRefreshedOnceAndResentWithTheSameKey() = runTest {
        server.enqueue(json(error("UNAUTHORIZED"), status = 401))
        server.enqueue(json(tokens))
        server.enqueue(json(succeeded(context())))
        client().analyze(request())
        val requests = (0 until 3).map { server.takeRequest() }
        assertEquals(listOf("/v1/context-analyses", "/oauth2/token", "/v1/context-analyses"), requests.map { it.path })
        assertEquals("Bearer new-access", requests[2].getHeader("Authorization"))
        assertEquals(requests[0].getHeader("Idempotency-Key"), requests[2].getHeader("Idempotency-Key"))
        assertEquals(requests[0].body.readUtf8(), requests[2].body.readUtf8())
    }

    @Test fun secondRejectionIsUnauthorized() = runTest {
        server.enqueue(json(error("UNAUTHORIZED"), status = 401))
        server.enqueue(json(tokens))
        server.enqueue(json(error("UNAUTHORIZED"), status = 401))
        assertError(ContextAnalysisError.UNAUTHORIZED) { client().analyze(request()) }
        assertEquals(3, server.requestCount)
    }

    @Test fun signedOutAccountSendsNothing() = runTest {
        assertError(ContextAnalysisError.UNAUTHORIZED) { client(credentials = null).analyze(request()) }
        assertEquals(0, server.requestCount)
    }

    @Test fun forbiddenAndLimitResponsesMapToTheirErrorsAndAreLogged() = runTest {
        val log = DiagnosticLog(folder.newFile("log.json"))
        val cases = listOf(
            Triple(403, "OPERATOR_REQUIRED", ContextAnalysisError.FORBIDDEN),
            Triple(403, "TRIAL_EXHAUSTED", ContextAnalysisError.TRIAL_EXHAUSTED),
            Triple(429, "MONTHLY_LIMIT_REACHED", ContextAnalysisError.MONTHLY_LIMIT_REACHED),
            Triple(429, "DAILY_ATTEMPTS_REACHED", ContextAnalysisError.DAILY_ATTEMPTS_REACHED),
            Triple(429, "ADMISSION_UNAVAILABLE", ContextAnalysisError.RATE_LIMITED),
            Triple(429, "", ContextAnalysisError.RATE_LIMITED),
            Triple(409, "IDEMPOTENCY_CONFLICT", ContextAnalysisError.INVALID_OUTPUT),
            Triple(400, "INVALID_LANGUAGE", ContextAnalysisError.INVALID_LANGUAGE),
            Triple(400, "INVALID_SELECTION", ContextAnalysisError.INVALID_CONTEXT),
            Triple(400, "INVALID_REQUEST", ContextAnalysisError.INVALID_CONTEXT),
            Triple(413, "BODY_TOO_LARGE", ContextAnalysisError.INPUT_TOO_LARGE),
            Triple(410, "RESULT_EXPIRED", ContextAnalysisError.CLOUD_RESULT_EXPIRED),
            Triple(408, "", ContextAnalysisError.TIMEOUT), Triple(504, "", ContextAnalysisError.TIMEOUT),
            Triple(500, "INFRASTRUCTURE_FAILURE", ContextAnalysisError.SERVER_ERROR),
            Triple(503, "", ContextAnalysisError.SERVER_ERROR),
        )
        for ((status, code, expected) in cases) {
            val before = server.requestCount
            server.enqueue(
                json(if (code.isEmpty()) """{"message":"Too Many Requests"}""" else error(code), status = status),
            )
            assertError(expected, "$status $code") { client(log = log).analyze(request()) }
            assertEquals("$status $code must not be retried", 1, server.requestCount - before)
            server.takeRequest()
        }
        val entries = Json.parseToJsonElement(log.export().toString(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
        assertEquals(cases.size, entries.size)
        assertEquals("account_request_failed", entries[0]["event"]!!.jsonPrimitive.content)
        assertEquals("forbidden", entries[0]["error"]!!.jsonPrimitive.content)
        assertEquals("OPERATOR_REQUIRED", entries[0]["serverCode"]!!.jsonPrimitive.content)
        assertEquals(403, entries[0]["httpStatus"]!!.jsonPrimitive.content.toInt())
        assertNull(entries[5]["serverCode"])
    }

    @Test fun tooCloseDeadlineAndLostResponseAreResentWithTheSameKey() = runTest {
        server.enqueue(json(error("DEADLINE_TOO_CLOSE"), status = 503))
        server.enqueue(json("{}").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(json(succeeded(context())))
        client().analyze(request())
        val keys = (0 until 3).map { server.takeRequest().getHeader("Idempotency-Key") }
        assertEquals(3, keys.size)
        assertEquals(1, keys.toSet().size)
    }

    @Test fun thirdTooCloseDeadlineIsAServerError() = runTest {
        repeat(3) { server.enqueue(json(error("DEADLINE_TOO_CLOSE"), status = 503)) }
        assertError(ContextAnalysisError.SERVER_ERROR) { client().analyze(request()) }
        assertEquals(3, server.requestCount)
    }

    @Test fun repeatedNetworkFailureIsReported() = runTest {
        server.enqueue(json("{}").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(json("{}").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertError(ContextAnalysisError.NETWORK_UNAVAILABLE) { client().analyze(request()) }
        assertEquals(2, server.requestCount)
    }

    // Word explanation

    @Test fun wordExplanationContractAndValidation() = runTest {
        val value = """{"definition":"Действия, убеждающие поддержать идею.","meaningInContext":"Здесь речь о выборах.",""" +
            """"examples":[{"phrase":"Studenci prowadzili agitację na kampusie.","translation":"Студенты вели агитацию в кампусе."}]}"""
        server.enqueue(json(succeeded(value)))
        val result = client().explain(word())
        assertEquals("Здесь речь о выборах.", result.meaningInContext)
        val sent = server.takeRequest()
        assertEquals("/v1/word-explanations", sent.path)
        val body = jsonBody(sent)
        assertEquals(
            setOf(
                "schema_version",
                "selected_text",
                "context",
                "selection_location_utf16",
                "selection_length_utf16",
                "source_language",
                "target_language",
                "lemma",
            ),
            body.keys,
        )
        assertEquals("agitacja", body["lemma"]!!.jsonPrimitive.content)
        val invalid = """{"definition":"Valid","meaningInContext":"Valid","examples":[]}"""
        server.enqueue(json(succeeded(invalid)))
        assertError(ContextAnalysisError.INVALID_OUTPUT) { client().explain(word()) }
    }

    @Test fun invalidWordSelectionSendsNothing() = runTest {
        val bad = WordExplanationInput("agitację", "agitacja", "word", 0, 8, "pl", "ru")
        val error = runCatching { client().explain(bad) }.exceptionOrNull()
        assertTrue(error is ContextAnalysisException)
        assertEquals(0, server.requestCount)
    }

    // Listening

    @Test fun listeningKeepsDictionaryAnswerAndSendsExactContract() = runTest {
        val distractors = listOf("Он отказался.", "Он предложил.", "Он признался.", "Он попросил.")
        server.enqueue(json(succeeded("""{"distractors":${distractors.joinToString(",", "[", "]") { "\"$it\"" }}}""")))
        val input = ListeningInput("He agreed.", "Он согласился.", "en", "ru")
        val choices = client().listeningChoices(input)
        assertEquals(ListeningChoices("Он согласился.", distractors), choices)
        val sent = server.takeRequest()
        assertEquals("/v1/listening-choices", sent.path)
        val body = jsonBody(sent)
        assertEquals(
            setOf("schema_version", "phrase", "dictionary_translation", "source_language", "target_language"),
            body.keys,
        )
        assertEquals("Он согласился.", body["dictionary_translation"]!!.jsonPrimitive.content)
    }

    @Test fun listeningRejectsDistractorMatchingTheAnswer() = runTest {
        server.enqueue(
            json(succeeded("""{"distractors":[" он согласился. ","Он предложил.","Он признался.","Он попросил."]}""")),
        )
        assertError(
            ContextAnalysisError.INVALID_OUTPUT,
        ) { client().listeningChoices(ListeningInput("He agreed.", "Он согласился.", "en", "ru")) }
    }

    @Test fun listeningOutsideServedLanguagesOrLimitsSendsNothing() = runTest {
        val other = ListeningInput("He agreed.", "Il a accepté.", "en", "fr")
        assertTrue(!ListeningPayload(other).isSupported)
        assertError(ContextAnalysisError.INVALID_LANGUAGE) { client().listeningChoices(other) }
        val long = ListeningInput("a".repeat(1_401), "да", "en", "ru")
        assertError(ContextAnalysisError.INPUT_TOO_LARGE) { client().listeningChoices(long) }
        assertEquals(0, server.requestCount)
    }

    // Sentence questions

    @Test fun sentenceQuestionBodyIsExactContractAndTheReplyCarriesTheQuota() = runTest {
        server.enqueue(
            json(
                """{"schema_version":1,"request_id":"request-1","state":"succeeded","result":{"answer":"Это дательный падеж."},""" +
                    """"question_quota":{"limit":20,"used":3,"remaining":17}}""",
            ),
        )
        val result = client().askSentence(question(SentenceQuestionKind.WHY_THIS_FORM, selected = "agitację"))
        assertEquals("Это дательный падеж.", result.answer)
        assertEquals(20, result.quota?.limit)
        assertEquals(3, result.quota?.used)
        assertEquals(17, result.quota?.remaining)
        val sent = server.takeRequest()
        assertEquals("/v1/sentence-questions", sent.path)
        val body = jsonBody(sent)
        assertEquals(
            setOf(
                "schema_version",
                "sentence",
                "selected_text",
                "question_kind",
                "question",
                "source_language",
                "target_language",
            ),
            body.keys,
        )
        assertEquals(1, body["schema_version"]!!.jsonPrimitive.content.toInt())
        assertEquals("Prowadził agitację wyborczą.", body["sentence"]!!.jsonPrimitive.content)
        assertEquals("agitację", body["selected_text"]!!.jsonPrimitive.content)
        assertEquals("why_this_form", body["question_kind"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, body["question"])
        assertEquals("pl", body["source_language"]!!.jsonPrimitive.content)
        assertEquals("ru", body["target_language"]!!.jsonPrimitive.content)

        server.enqueue(json(succeeded("""{"answer":"Проще: он агитировал."}""")))
        val custom = client().askSentence(question(SentenceQuestionKind.CUSTOM, question = "Как сказать проще?"))
        assertEquals("Проще: он агитировал.", custom.answer)
        assertNull(custom.quota)
        val customBody = jsonBody(server.takeRequest())
        assertEquals(JsonNull, customBody["selected_text"])
        assertEquals("custom", customBody["question_kind"]!!.jsonPrimitive.content)
        assertEquals("Как сказать проще?", customBody["question"]!!.jsonPrimitive.content)
    }

    /** LIVE-02: one text for the screen, the cache and the saved note. */
    @Test fun theAnswerHasNoMarksOfMarkdown() = runTest {
        server.enqueue(json(succeeded("""{"answer":"Здесь **na świecie**:\n- *w świecie nauki*"}""")))
        assertEquals(
            "Здесь na świecie:\n• w świecie nauki",
            client().askSentence(question(SentenceQuestionKind.GRAMMAR)).answer,
        )
        server.enqueue(json(succeeded("""{"answer":"---"}""")))
        assertError(
            ContextAnalysisError.INVALID_OUTPUT,
        ) { client().askSentence(question(SentenceQuestionKind.GRAMMAR)) }
    }

    @Test fun theDailyQuestionLimitMapsToQuestionLimitReached() = runTest {
        server.enqueue(json(error("QUESTION_LIMIT_REACHED"), status = 429))
        assertError(ContextAnalysisError.QUESTION_LIMIT_REACHED) {
            client().askSentence(question(SentenceQuestionKind.GRAMMAR))
        }
        assertEquals(
            "You have used today's questions. More tomorrow.",
            ContextAnalysisError.QUESTION_LIMIT_REACHED.userMessage,
        )
        assertEquals(1, server.requestCount)
        server.takeRequest()
        server.enqueue(json(error("ADMISSION_UNAVAILABLE"), status = 429))
        assertError(ContextAnalysisError.RATE_LIMITED) { client().askSentence(question(SentenceQuestionKind.GRAMMAR)) }
    }

    @Test fun invalidSentenceQuestionsAreRejectedBeforeAnyRequest() = runTest {
        assertError(ContextAnalysisError.INPUT_TOO_LARGE, "long question") {
            client().askSentence(question(SentenceQuestionKind.CUSTOM, question = "a".repeat(301)))
        }
        assertError(ContextAnalysisError.INVALID_CONTEXT, "why_this_form needs a selection") {
            client().askSentence(question(SentenceQuestionKind.WHY_THIS_FORM))
        }
        assertError(ContextAnalysisError.INVALID_CONTEXT, "selection outside the sentence") {
            client().askSentence(question(SentenceQuestionKind.OTHER_MEANINGS, selected = "kot"))
        }
        assertError(ContextAnalysisError.INVALID_CONTEXT, "question with a chip kind") {
            client().askSentence(question(SentenceQuestionKind.GRAMMAR, question = "Dlaczego?"))
        }
        assertError(ContextAnalysisError.INVALID_CONTEXT, "custom without a question") {
            client().askSentence(question(SentenceQuestionKind.CUSTOM))
        }
        assertError(ContextAnalysisError.INPUT_TOO_LARGE, "long sentence") {
            client().askSentence(question(SentenceQuestionKind.SIMPLER).copy(sentence = "a".repeat(1_401)))
        }
        assertError(ContextAnalysisError.INVALID_LANGUAGE) {
            client().askSentence(question(SentenceQuestionKind.SIMPLER).copy(sourceLanguage = "xx"))
        }
        assertEquals(0, server.requestCount)
    }

    // Page translation

    @Test fun pageBodyIsExactContractAndTheAnswerKeepsTheOrder() = runTest {
        server.enqueue(json(succeeded("""{"translations":["Кот спит.","Собака бегает."]}""")))
        val translations = client().translatePage(page("Kot śpi.", "Pies biega."))
        assertEquals(listOf("Кот спит.", "Собака бегает."), translations)
        val sent = server.takeRequest()
        assertEquals("POST /v1/page-translations", "${sent.method} ${sent.path}")
        val key = sent.getHeader("Idempotency-Key")!!
        assertEquals(key.lowercase(), key)
        val body = jsonBody(sent)
        assertEquals(setOf("schema_version", "sentences", "source_language", "target_language"), body.keys)
        assertEquals(1, body["schema_version"]!!.jsonPrimitive.content.toInt())
        assertEquals(listOf("Kot śpi.", "Pies biega."), body["sentences"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("pl", body["source_language"]!!.jsonPrimitive.content)
        assertEquals("ru", body["target_language"]!!.jsonPrimitive.content)
    }

    /** A page that is still being translated is asked about by the same key, like every model request. */
    @Test fun aRunningPageIsPolledByTheSameKey() = runTest {
        server.enqueue(json(state("running"), status = 202))
        server.enqueue(json(succeeded("""{"translations":["Кот спит."]}""")))
        assertEquals(listOf("Кот спит."), client().translatePage(page("Kot śpi.")))
        val key = server.takeRequest().getHeader("Idempotency-Key")!!
        val poll = server.takeRequest()
        assertEquals("GET /v1/requests/by-key/$key", "${poll.method} ${poll.path}")
    }

    @Test fun aPageAnswerWithAnotherNumberOfSentencesIsNoAnswer() = runTest {
        server.enqueue(json(succeeded("""{"translations":["Кот спит."]}""")))
        assertError(ContextAnalysisError.INVALID_OUTPUT) { client().translatePage(page("Kot śpi.", "Pies biega.")) }
    }

    @Test fun theLimitsOfAPageRequestMapToTheirErrors() = runTest {
        val cases = listOf(
            Triple(403, "TRIAL_EXHAUSTED", ContextAnalysisError.TRIAL_EXHAUSTED),
            Triple(429, "MONTHLY_LIMIT_REACHED", ContextAnalysisError.MONTHLY_LIMIT_REACHED),
            Triple(429, "DAILY_ATTEMPTS_REACHED", ContextAnalysisError.DAILY_ATTEMPTS_REACHED),
            Triple(400, "INVALID_SENTENCES", ContextAnalysisError.INVALID_CONTEXT),
        )
        for ((status, code, expected) in cases) {
            server.enqueue(json(error(code), status = status))
            assertError(expected, code) { client().translatePage(page("Kot śpi.")) }
        }
        assertEquals(cases.size, server.requestCount)
        assertTrue(cases.take(3).all { it.third.stopsAutomaticTranslation && !it.third.allowsRetry })
        assertEquals(
            "Too many requests today. Try again tomorrow.",
            ContextAnalysisError.DAILY_ATTEMPTS_REACHED.userMessage,
        )
        assertEquals(
            listOf(ContextAnalysisError.TRIAL_EXHAUSTED),
            ContextAnalysisError.entries.filter { it.needsPremium },
        )
    }

    @Test fun pagesTheServerWouldRefuseAreNotSent() = runTest {
        assertError(ContextAnalysisError.INVALID_CONTEXT, "no sentence") { client().translatePage(page()) }
        assertError(
            ContextAnalysisError.INVALID_CONTEXT,
            "a blank sentence",
        ) { client().translatePage(page("Kot.", " ")) }
        assertError(ContextAnalysisError.INPUT_TOO_LARGE, "25 sentences") {
            client().translatePage(page(*Array(25) { "Kot śpi." }))
        }
        assertError(ContextAnalysisError.INPUT_TOO_LARGE, "more than 2000 units together") {
            client().translatePage(page("a".repeat(1_000), "b".repeat(1_001)))
        }
        assertError(ContextAnalysisError.INPUT_TOO_LARGE, "a sentence of more than 1400 units") {
            client().translatePage(page("a".repeat(1_401)))
        }
        assertError(ContextAnalysisError.INVALID_LANGUAGE) {
            client().translatePage(page("Kot śpi.").copy(sourceLanguage = "xx"))
        }
        assertEquals(0, server.requestCount)
        // The largest page that fits goes out.
        val sentences = Array(24) { "a".repeat(83) }
        server.enqueue(json(succeeded("""{"translations":[${sentences.joinToString(",") { "\"а\"" }}]}""")))
        assertEquals(24, client().translatePage(page(*sentences)).size)
    }

    private fun page(vararg sentences: String) = PageTranslationRequest(sentences.toList(), "pl", "ru")

    private fun question(
        kind: SentenceQuestionKind,
        selected: String? = null,
        question: String? = null,
    ) = SentenceQuestionRequest(
        sentence = "Prowadził agitację wyborczą.",
        selectedText = selected,
        kind = kind,
        question = question,
        sourceLanguage = "pl",
        targetLanguage = "ru",
    )

    // Helpers

    private fun session(credentials: AccountCredentials?): AccountSession =
        AccountTestSupport.session(server, MemoryAccountCredentialStore(credentials), http)

    private fun client(
        credentials: AccountCredentials? = AccountCredentials(
            clientID = "client",
            apiURL = server.url(
                "/",
            ).toString(),
            provider = SignInProvider.GOOGLE,
            subject = "subject", email = "user@example.com", name = null,
            isOperator = true, accessToken = "access", refreshToken = "refresh", expiresAt = System.currentTimeMillis() + 900_000,
        ),
        log: DiagnosticLog? = null,
        pollingBudgetMillis: Long = 30_000,
        sleep: suspend (Long) -> Unit = {},
    ): AccountTranslationClient = AccountTranslationClient(
        session(credentials),
        server.url("/"),
        http,
        log,
        pollingBudgetMillis,
        sleep,
    )

    private fun request(): ContextAnalysisRequest {
        val text = "Prowadził agitację wyborczą."
        return ContextAnalysisRequestBuilder.build(
            ContextAnalysisRequestBuilder.Input(
                subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
                revision = 1,
                expectedSelectedText = "agitację wyborczą",
                context = SelectionContext(text, Utf16Range(10, 17)),
                sourceLanguage = "pl",
                targetLanguage = "ru",
            ),
        )
    }

    private fun word() = WordExplanationInput("agitację", "agitacja", "Prowadził agitację wyborczą.", 10, 8, "pl", "ru")

    private fun context(): String = """{"phrase_translation":"Он вёл предвыборную агитацию.","word_explanations":[""" +
        """{"source_word":"agitację","lemma":"agitacja","meaning":"агитация"},""" +
        """{"source_word":"wyborczą","lemma":"wyborczy","meaning":"предвыборный"}]}"""

    private fun state(value: String): String = """{"schema_version":1,"request_id":"request-1","state":"$value"}"""

    private fun succeeded(result: String): String = """{"schema_version":1,"request_id":"request-1","state":"succeeded","result":$result}"""

    private fun error(code: String): String = """{"error":{"code":"$code"}}"""

    private val tokens = """{"access_token":"new-access","expires_in":900}"""

    /** The wire shape under test: the only place the tests look at untyped JSON. */
    private fun jsonBody(request: RecordedRequest): JsonObject = Json.parseToJsonElement(
        request.body.readUtf8(),
    ).jsonObject

    private suspend fun assertError(expected: ContextAnalysisError, message: String = "", body: suspend () -> Unit) {
        val error = runCatching { body() }.exceptionOrNull()
        assertEquals("Expected $expected $message, got $error", expected, (error as? ContextAnalysisException)?.error)
    }
}
