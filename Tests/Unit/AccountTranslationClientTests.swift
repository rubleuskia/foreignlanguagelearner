import XCTest
@testable import ForeignLanguageLearner

final class AccountTranslationClientTests: XCTestCase {
    private let api = URL(string: "https://account.example.invalid")!

    // MARK: Context analysis

    func testContextBodyIsExactContractWithLowercaseIdempotencyKey() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(context()))])
        let result = try await client(http).analyze(try request())
        XCTAssertEqual(result.directTranslation, "Он вёл предвыборную агитацию.")
        XCTAssertEqual(result.contextExplanation, "agitację — agitacja — агитация\n\nwyborczą — wyborczy — предвыборный")
        XCTAssertEqual(result.diagnostics?.providerRequestID, "request-1")
        let sentRequests = await http.requests
        let sent = try XCTUnwrap(sentRequests.first)
        XCTAssertEqual(sent.httpMethod, "POST")
        XCTAssertEqual(sent.url, api.appending(path: "v1/context-analyses"))
        XCTAssertEqual(sent.value(forHTTPHeaderField: "Authorization"), "Bearer access")
        XCTAssertEqual(sent.value(forHTTPHeaderField: "Content-Type"), "application/json")
        let key = try XCTUnwrap(sent.value(forHTTPHeaderField: "Idempotency-Key"))
        XCTAssertEqual(UUID(uuidString: key)?.uuidString.lowercased(), key, "The server requires Guid.ToString(\"D\")")
        let body = try json(sent)
        XCTAssertEqual(Set(body.keys), ["schema_version", "selected_text", "context", "selection_location_utf16",
            "selection_length_utf16", "source_language", "target_language", "words_to_explain"])
        XCTAssertEqual(body["schema_version"] as? Int, 1)
        XCTAssertEqual(body["words_to_explain"] as? [String], ["agitację", "wyborczą"])
        XCTAssertEqual(body["source_language"] as? String, "pl")
        XCTAssertEqual(body["target_language"] as? String, "ru")
    }

    func testAPreciseTranslationIsTheSameRequestToItsOwnRoute() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(context())), .reply(200, succeeded(context()))]), client = client(http)
        let usual = try await client.analyze(try request()), precise = try await client.analyze(try request(), precise: true)
        XCTAssertEqual(usual.directTranslation, precise.directTranslation)
        let sent = await http.requests
        XCTAssertEqual(sent.map { $0.url?.path }, ["/v1/context-analyses", "/v1/precise-translations"])
        XCTAssertEqual(sent[0].httpBody, sent[1].httpBody)
        XCTAssertNotEqual(sent[0].value(forHTTPHeaderField: "Idempotency-Key"), sent[1].value(forHTTPHeaderField: "Idempotency-Key"))
    }

    func testRunningRequestIsPolledByTheSameKeyUntilItSucceeds() async throws {
        let sleeps = SleepRecorder()
        let http = AccountTestHTTP([.reply(202, state("running")), .reply(200, state("running")), .reply(200, succeeded(context()))])
        let client = AccountTranslationClient(session: session(http), baseURL: api, client: http,
                                              sleep: { await sleeps.record($0) })
        _ = try await client.analyze(try request())
        let requests = await http.requests
        XCTAssertEqual(requests.count, 3)
        let key = try XCTUnwrap(requests[0].value(forHTTPHeaderField: "Idempotency-Key"))
        for poll in requests.dropFirst() {
            XCTAssertEqual(poll.httpMethod, "GET")
            XCTAssertEqual(poll.url, api.appending(path: "v1/requests/by-key/\(key)"))
            XCTAssertNil(poll.httpBody)
            XCTAssertEqual(poll.value(forHTTPHeaderField: "Authorization"), "Bearer access")
        }
        let delays = await sleeps.values
        XCTAssertEqual(delays, [.milliseconds(500), .seconds(1)])
    }

    func testPollingGivesUpAfterItsBudget() async throws {
        let http = AccountTestHTTP([.reply(202, state("running")), .reply(200, state("running")), .reply(200, state("running"))])
        let client = AccountTranslationClient(session: session(http), baseURL: api, client: http,
                                              pollingBudget: .milliseconds(1_600), sleep: { _ in })
        await assertError(.timeout) { _ = try await client.analyze(try self.request()) }
        let count = await http.requests.count
        XCTAssertEqual(count, 3) // The POST and two polls (0.5 s + 1 s fit the budget; the next 2 s wait does not).
    }

    func testFailedAndUnknownOutcomesAreNotResults() async throws {
        for (value, expected) in [("failed", ContextAnalysisError.serverError), ("outcome_unknown", .cloudOutcomeUnknown)] {
            let http = AccountTestHTTP([.reply(202, state(value))])
            await assertError(expected) { _ = try await self.client(http).analyze(try self.request()) }
        }
    }

    func testMismatchedWordBreakdownIsRejected() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(["phrase_translation": "Агитация",
            "word_explanations": [["source_word": "other", "lemma": "other", "meaning": "другое"]]]))])
        await assertError(.invalidOutput) { _ = try await self.client(http).analyze(try self.request()) }
    }

    // MARK: One charge for a request whose answer was lost

    private func pending(now: @escaping @Sendable () -> Date = { .now }) -> (PendingModelRequests, UserDefaults) {
        let defaults = UserDefaults(suiteName: "pending-\(UUID().uuidString)")!
        return (PendingModelRequests(defaults: defaults, now: now), defaults)
    }
    private func client(_ http: AccountTestHTTP, pending: PendingModelRequests) -> AccountTranslationClient {
        AccountTranslationClient(session: session(http), baseURL: api, client: http, pending: pending, sleep: { _ in })
    }
    private func keys(_ http: AccountTestHTTP) async -> [String?] {
        await http.requests.map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
    }

    /// The app was closed or lost the network after the backend had charged: opened again, it asks with the same key.
    func testARequestWithoutAnOutcomeIsRepeatedWithItsKeyAfterARestart() async throws {
        let (pending, defaults) = pending()
        let lost = AccountTestHTTP([.failure(URLError(.networkConnectionLost)), .failure(URLError(.networkConnectionLost))])
        await assertError(.networkUnavailable) { _ = try await self.client(lost, pending: pending).analyze(try self.request()) }
        XCTAssertFalse(defaults.dictionaryRepresentation().values.contains { ($0 as? Data).map { String(decoding: $0, as: UTF8.self).contains("agitac") } ?? false },
                       "The text of the learner is not written there")
        let restarted = AccountTestHTTP([.reply(200, succeeded(context())), .reply(200, succeeded(context()))])
        let client = client(restarted, pending: PendingModelRequests(defaults: defaults))
        _ = try await client.analyze(try request())
        _ = try await client.analyze(try request())
        let first = await keys(lost), then = await keys(restarted)
        XCTAssertEqual(first[0], first[1])
        XCTAssertEqual(then[0], first[0])
        XCTAssertNotEqual(then[1], first[0], "An answered request is over")
    }

    func testAnotherRequestHasItsOwnKey() async throws {
        let (pending, _) = pending()
        let lost = AccountTestHTTP([.failure(URLError(.timedOut)), .failure(URLError(.timedOut))])
        await assertError(.timeout) { _ = try await self.client(lost, pending: pending).analyze(try self.request()) }
        let http = AccountTestHTTP([.reply(403, error("TRIAL_EXHAUSTED"))])
        await assertError(.trialExhausted) { _ = try await self.client(http, pending: pending).explain(self.word()) }
        let first = await keys(lost), other = await keys(http)
        XCTAssertNotEqual(first[0], other[0])
    }

    /// The backend gives a failed request back, so the learner sees the answer to a new one, not an old failure.
    func testAnEarlierRequestThatFailedIsAskedAnew() async throws {
        for ending in [AccountTestHTTP.Step.reply(202, state("failed")), .reply(202, state("outcome_unknown")), .reply(410, error("RESULT_EXPIRED"))] {
            let (pending, _) = pending()
            let lost = AccountTestHTTP([.failure(URLError(.timedOut)), .failure(URLError(.timedOut))])
            await assertError(.timeout) { _ = try await self.client(lost, pending: pending).analyze(try self.request()) }
            let http = AccountTestHTTP([ending, .reply(200, succeeded(context()))])
            _ = try await client(http, pending: pending).analyze(try request())
            let first = await keys(lost), then = await keys(http)
            XCTAssertEqual(then[0], first[0])
            XCTAssertNotEqual(then[1], first[0])
        }
    }

    func testKeysAreForgottenBeforeTheBackendForgetsTheRequest() {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let (early, defaults) = pending { start }
        early.remember(UUID(), for: "request")
        XCTAssertNotNil(early.key(for: "request"))
        XCTAssertNil(PendingModelRequests(defaults: defaults, now: { start + 24 * 3600 }).key(for: "request"))
        for index in 0..<80 { early.remember(UUID(), for: "\(index)") }
        XCTAssertLessThanOrEqual((0..<80).filter { early.key(for: "\($0)") != nil }.count, PendingModelRequests.limit)
    }

    // MARK: Authorization, limits and retries

    func testRejectedTokenIsRefreshedOnceAndResentWithTheSameKey() async throws {
        let http = AccountTestHTTP([.reply(401, error("UNAUTHORIZED")), .reply(200, tokens()), .reply(200, succeeded(context()))])
        _ = try await client(http).analyze(try request())
        let requests = await http.requests
        XCTAssertEqual(requests.map { $0.url?.path }, ["/v1/context-analyses", "/oauth2/token", "/v1/context-analyses"])
        XCTAssertEqual(requests[2].value(forHTTPHeaderField: "Authorization"), "Bearer new-access")
        XCTAssertEqual(requests[0].value(forHTTPHeaderField: "Idempotency-Key"), requests[2].value(forHTTPHeaderField: "Idempotency-Key"))
        XCTAssertEqual(requests[0].httpBody, requests[2].httpBody)
    }

    func testSecondRejectionIsUnauthorized() async throws {
        let http = AccountTestHTTP([.reply(401, error("UNAUTHORIZED")), .reply(200, tokens()), .reply(401, error("UNAUTHORIZED"))])
        await assertError(.unauthorized) { _ = try await self.client(http).analyze(try self.request()) }
        let count = await http.requests.count
        XCTAssertEqual(count, 3)
    }

    func testSignedOutAccountSendsNothing() async throws {
        let http = AccountTestHTTP([])
        let client = AccountTranslationClient(session: session(http, credentials: .some(nil)), baseURL: api, client: http, sleep: { _ in })
        await assertError(.unauthorized) { _ = try await client.analyze(try self.request()) }
        await assertError(.unauthorized) { _ = try await client.explain(self.word()) }
        await assertError(.unauthorized) {
            _ = try await client.askSentence(.init(sentence: "Kot śpi.", selectedText: "śpi", questionKind: .whyThisForm, question: nil,
                                                   sourceLanguage: "pl"))
        }
        let count = await http.requests.count
        XCTAssertEqual(count, 0)
    }

    /// The screens offer the sign-in and the setting where another attempt cannot help, and an attempt everywhere else.
    func testOnlyAnAccountOrTheSettingFixesTheseFailures() {
        let others: [ContextAnalysisError] = [.invalidContext, .invalidLanguage, .inputTooLarge, .forbidden, .rateLimited, .networkUnavailable,
            .timeout, .serverError, .cancelled, .busy, .decodingFailure, .invalidOutput, .persistence, .unknown, .cloudOutcomeUnknown,
            .cloudResultExpired, .trialExhausted, .questionLimitReached, .monthlyLimitReached, .dailyAttemptsReached, .updateRequired]
        XCTAssertTrue(ContextAnalysisError.missingConfiguration.needsSetup)
        XCTAssertTrue(ContextAnalysisError.unauthorized.needsSetup)
        XCTAssertEqual(others.filter(\.needsSetup), [])
        XCTAssertEqual(others.filter(\.needsPremium), [.trialExhausted])
        XCTAssertEqual(others.filter { !$0.allowsRetry }, [.trialExhausted, .questionLimitReached, .monthlyLimitReached, .dailyAttemptsReached,
            .updateRequired])
        XCTAssertEqual(others.filter(\.stopsAutomaticTranslation), [.trialExhausted, .monthlyLimitReached, .dailyAttemptsReached, .updateRequired],
                       "A day's questions do not stop the pages")
    }

    /// The attempts of a day are a limit like the month's: the same text everywhere, and no "Retry".
    func testTheAttemptsOfADayAreALimitInEveryFeature() async throws {
        useInterfaceLanguage("en")
        let refusal = AccountTestHTTP.Step.reply(429, error("DAILY_ATTEMPTS_REACHED"))
        await assertError(.dailyAttemptsReached) { _ = try await self.client(AccountTestHTTP([refusal])).analyze(try self.request()) }
        await assertError(.dailyAttemptsReached) { _ = try await self.client(AccountTestHTTP([refusal])).explain(self.word()) }
        await assertError(.dailyAttemptsReached) {
            _ = try await self.client(AccountTestHTTP([refusal])).askSentence(.init(sentence: "Kot śpi.", selectedText: "śpi",
                questionKind: .whyThisForm, question: nil, sourceLanguage: "pl"))
        }
        await assertError(.dailyAttemptsReached) {
            _ = try await self.client(AccountTestHTTP([refusal])).translatePage(.init(sentences: ["Kot śpi."], sourceLanguage: "pl"))
        }
        XCTAssertEqual(ContextAnalysisError.dailyAttemptsReached.interfaceText, "Too many requests today. Try again tomorrow.")
        XCTAssertFalse(ContextAnalysisError.dailyAttemptsReached.needsPremium)
    }

    // MARK: Page translation

    func testAPageIsOneRequestWithTheExactBody() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(["translations": [" Кот спит. ", "Пёс лает."]]))])
        let translations = try await client(http).translatePage(.init(sentences: ["Kot śpi.", "Pies szczeka."], sourceLanguage: "pl"))
        XCTAssertEqual(translations, ["Кот спит.", "Пёс лает."], "One for each sentence, in order")
        let requests = await http.requests
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests[0].httpMethod, "POST")
        XCTAssertEqual(requests[0].url, api.appending(path: "v1/page-translations"))
        let key = try XCTUnwrap(requests[0].value(forHTTPHeaderField: "Idempotency-Key"))
        XCTAssertEqual(UUID(uuidString: key)?.uuidString.lowercased(), key)
        let body = try json(requests[0])
        XCTAssertEqual(Set(body.keys), ["schema_version", "sentences", "source_language", "target_language"])
        XCTAssertEqual(body["schema_version"] as? Int, 1)
        XCTAssertEqual(body["sentences"] as? [String], ["Kot śpi.", "Pies szczeka."])
        XCTAssertEqual(body["source_language"] as? String, "pl")
        XCTAssertEqual(body["target_language"] as? String, "ru")
    }

    func testAPageAnsweredWithAnotherNumberOfTranslationsIsNotAResult() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(["translations": ["Кот спит."]]))])
        await assertError(.invalidOutput) {
            _ = try await self.client(http).translatePage(.init(sentences: ["Kot śpi.", "Pies szczeka."], sourceLanguage: "pl"))
        }
    }

    func testAPageOverTheLimitsOfTheRouteIsNotSent() async throws {
        let http = AccountTestHTTP([])
        let long = String(repeating: "a", count: 1_401)
        let pages: [([String], ContextAnalysisError)] = [
            ([], .invalidContext), (["Kot.", "  "], .invalidContext), ([long], .inputTooLarge),
            (Array(repeating: "Kot.", count: 25), .inputTooLarge),
            ([String(repeating: "a", count: 1_400), String(repeating: "b", count: 601)], .inputTooLarge)]
        for (sentences, expected) in pages {
            await assertError(expected, "\(sentences.count)") {
                _ = try await self.client(http).translatePage(.init(sentences: sentences, sourceLanguage: "pl"))
            }
        }
        await assertError(.invalidLanguage) { _ = try await self.client(http).translatePage(.init(sentences: ["Kot."], sourceLanguage: "xx")) }
        let count = await http.requests.count
        XCTAssertEqual(count, 0)
        XCTAssertTrue(PageTranslationRequest.fits(Array(repeating: "Kot.", count: 24)))
        XCTAssertTrue(PageTranslationRequest.fits([String(repeating: "a", count: 1_400), String(repeating: "b", count: 600)]))
    }

    /// A longer page is cut where the cut costs nothing: at a whole number of units.
    func testALongPageIsCutAtAWholeNumberOfUnits() {
        let short = Array(repeating: 10, count: 30)
        XCTAssertEqual(PageTranslationRequest.count(lengths: short, sentencesPerUnit: 3), 24, "The sentences of one request")
        XCTAssertEqual(PageTranslationRequest.count(lengths: Array(short.prefix(7)), sentencesPerUnit: 3), 7, "The whole page fits")
        XCTAssertEqual(PageTranslationRequest.count(lengths: Array(repeating: 300, count: 9), sentencesPerUnit: 3), 6, "2000 units hold six")
        XCTAssertEqual(PageTranslationRequest.count(lengths: Array(repeating: 280, count: 9), sentencesPerUnit: 3), 6, "Seven fit; six cost the same")
        XCTAssertEqual(PageTranslationRequest.count(lengths: Array(repeating: 280, count: 9), sentencesPerUnit: nil), 7, "The number is not known")
        XCTAssertEqual(PageTranslationRequest.count(lengths: [1_400, 1_400, 10], sentencesPerUnit: 3), 1)
        XCTAssertEqual(PageTranslationRequest.count(lengths: [900, 900, 900], sentencesPerUnit: 3), 2, "Under a unit nothing is cut")
        XCTAssertEqual(PageTranslationRequest.count(lengths: short, sentencesPerUnit: 3, most: 6), 6, "What the requests left pay for")
        XCTAssertEqual(PageTranslationRequest.count(lengths: short, sentencesPerUnit: 3, most: 0), 1)
        XCTAssertEqual(PageTranslationRequest.count(lengths: [], sentencesPerUnit: 3), 0)
    }

    func testForbiddenAndLimitResponsesMapToTheirErrors() async throws {
        let cases: [(Int, String, ContextAnalysisError)] = [
            (403, "OPERATOR_REQUIRED", .forbidden), (403, "TRIAL_EXHAUSTED", .trialExhausted), (429, "ADMISSION_UNAVAILABLE", .rateLimited), (429, "MONTHLY_LIMIT_REACHED", .monthlyLimitReached), (429, "DAILY_ATTEMPTS_REACHED", .dailyAttemptsReached), (429, "", .rateLimited),
            (409, "IDEMPOTENCY_CONFLICT", .invalidOutput), (400, "INVALID_LANGUAGE", .invalidLanguage),
            (400, "INVALID_SELECTION", .invalidContext), (400, "INVALID_REQUEST", .invalidContext), (413, "BODY_TOO_LARGE", .inputTooLarge),
            (500, "INFRASTRUCTURE_FAILURE", .serverError), (503, "", .serverError)]
        for (status, code, expected) in cases {
            let http = AccountTestHTTP([.reply(status, code.isEmpty ? Data("{\"message\":\"Too Many Requests\"}".utf8) : error(code))])
            await assertError(expected, "\(status) \(code)") { _ = try await self.client(http).analyze(try self.request()) }
            let count = await http.requests.count
            XCTAssertEqual(count, 1, "\(status) \(code) must not be retried")
        }
    }

    func testTooCloseDeadlineAndLostResponseAreResentWithTheSameKey() async throws {
        let http = AccountTestHTTP([.reply(503, error("DEADLINE_TOO_CLOSE")), .failure(URLError(.networkConnectionLost)),
                                    .reply(200, succeeded(context()))])
        _ = try await client(http).analyze(try request())
        let keys = await http.requests.map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
        XCTAssertEqual(keys.count, 3)
        XCTAssertEqual(Set(keys).count, 1)
    }

    func testRepeatedNetworkFailureIsReported() async throws {
        let http = AccountTestHTTP([.failure(URLError(.notConnectedToInternet)), .failure(URLError(.notConnectedToInternet))])
        await assertError(.networkUnavailable) { _ = try await self.client(http).analyze(try self.request()) }
    }

    // MARK: Word explanation

    func testWordExplanationContractAndValidation() async throws {
        let value: [String: Any] = ["definition": "Действия, убеждающие поддержать идею.", "meaningInContext": "Здесь речь о выборах.",
            "examples": [["phrase": "Studenci prowadzili agitację na kampusie.", "translation": "Студенты вели агитацию в кампусе."]]]
        let http = AccountTestHTTP([.reply(200, succeeded(value))])
        let result = try await client(http).explain(word())
        XCTAssertEqual(result.meaningInContext, "Здесь речь о выборах.")
        let sentRequests = await http.requests
        let sent = try XCTUnwrap(sentRequests.first)
        XCTAssertEqual(sent.url, api.appending(path: "v1/word-explanations"))
        let body = try json(sent)
        XCTAssertEqual(Set(body.keys), ["schema_version", "selected_text", "context", "selection_location_utf16",
            "selection_length_utf16", "source_language", "target_language", "lemma"])
        XCTAssertEqual(body["lemma"] as? String, "agitacja")

        var invalid = value; invalid["examples"] = [[String: String]]()
        await assertError(.invalidOutput) {
            _ = try await self.client(AccountTestHTTP([.reply(200, self.succeeded(invalid))])).explain(self.word())
        }
    }

    func testInvalidWordSelectionSendsNothing() async throws {
        let http = AccountTestHTTP([])
        let bad = WordExplanationInput(sourceWord: "agitację", lemma: "agitacja", context: "word",
            selectionLocationUTF16: 0, selectionLengthUTF16: 8, sourceLanguage: "pl", targetLanguage: "ru")
        do { _ = try await client(http).explain(bad); XCTFail("Expected a local validation error") }
        catch { XCTAssertTrue(error is ContextAnalysisError) }
        let count = await http.requests.count
        XCTAssertEqual(count, 0)
    }

    // MARK: Listening

    func testListeningKeepsDictionaryAnswerAndSendsExactContract() async throws {
        let distractors = ["Он отказался.", "Он предложил.", "Он признался.", "Он попросил."]
        let http = AccountTestHTTP([.reply(200, succeeded(["distractors": distractors]))])
        let input = ListeningInput(phrase: "He agreed.", dictionaryTranslation: "Он согласился.", sourceLanguage: "en", targetLanguage: "ru")
        let choices = try await client(http).listeningChoices(input)
        XCTAssertEqual(choices, ListeningChoices(correct: "Он согласился.", distractors: distractors))
        let sentRequests = await http.requests
        let sent = try XCTUnwrap(sentRequests.first)
        XCTAssertEqual(sent.url, api.appending(path: "v1/listening-choices"))
        let body = try json(sent)
        XCTAssertEqual(Set(body.keys), ["schema_version", "phrase", "dictionary_translation", "source_language", "target_language"])
        XCTAssertEqual(body["dictionary_translation"] as? String, "Он согласился.")
    }

    func testListeningRejectsDistractorMatchingTheAnswer() async throws {
        let http = AccountTestHTTP([.reply(200, succeeded(["distractors": [" он согласился. ", "Он предложил.", "Он признался.", "Он попросил."]]))])
        let input = ListeningInput(phrase: "He agreed.", dictionaryTranslation: "Он согласился.", sourceLanguage: "en", targetLanguage: "ru")
        await assertError(.invalidOutput) { _ = try await self.client(http).listeningChoices(input) }
    }

    func testListeningOutsideServedLanguagesOrLimitsSendsNothing() async throws {
        let http = AccountTestHTTP([])
        let other = ListeningInput(phrase: "He agreed.", dictionaryTranslation: "Il a accepté.", sourceLanguage: "en", targetLanguage: "fr")
        XCTAssertFalse(ListeningPayload(other).isSupported)
        await assertError(.invalidLanguage) { _ = try await self.client(http).listeningChoices(other) }
        let long = ListeningInput(phrase: String(repeating: "a", count: 1_401), dictionaryTranslation: "да",
                                  sourceLanguage: "en", targetLanguage: "ru")
        await assertError(.inputTooLarge) { _ = try await self.client(http).listeningChoices(long) }
        let count = await http.requests.count
        XCTAssertEqual(count, 0)
    }

    // MARK: Sentence questions

    func testRepeatedSentenceQuestionIsFreeAndKeepsTheNewestCount() async throws {
        let enabled = ContextAnalysisSettings.isCloudAnalysisEnabled()
        ContextAnalysisSettings.setCloudAnalysisEnabled(true)
        defer { ContextAnalysisSettings.setCloudAnalysisEnabled(enabled) }
        func reply(_ answer: String, used: Int) -> Data {
            bytes(["schema_version": 1, "request_id": "request-\(used)", "state": "succeeded", "result": ["answer": answer],
                   "question_quota": ["limit": 30, "used": used, "remaining": 30 - used]])
        }
        let http = AccountTestHTTP([.reply(200, reply("Первый", used: 1)), .reply(200, reply("Второй", used: 2))])
        let service = SentenceQuestionService(client: client(http))
        let first = SentenceQuestionInput(sentence: "Kot śpi.", selectedText: nil, questionKind: .grammar, question: nil, sourceLanguage: "pl")
        let second = SentenceQuestionInput(sentence: "Kot śpi.", selectedText: nil, questionKind: .simpler, question: nil, sourceLanguage: "pl")
        _ = try await service.ask(first)
        _ = try await service.ask(second)
        let repeated = try await service.ask(first)
        XCTAssertEqual(repeated, SentenceQuestionAnswer(answer: "Первый", quota: .init(limit: 30, used: 2, remaining: 28)))
        let requests = await http.requests
        XCTAssertEqual(requests.count, 2)
    }

    func testSentenceQuestionSendsExactContractAndReadsTheQuota() async throws {
        let http = AccountTestHTTP([.reply(200, bytes(["schema_version": 1, "request_id": "request-1", "state": "succeeded",
            "result": ["answer": "Это форма прошедшего времени."], "question_quota": ["limit": 30, "used": 3, "remaining": 27]]))])
        let input = SentenceQuestionInput(sentence: "Prowadził agitację wyborczą.", selectedText: "agitację",
                                          questionKind: .whyThisForm, question: nil, sourceLanguage: "pl")
        let answer = try await client(http).askSentence(input)
        XCTAssertEqual(answer, SentenceQuestionAnswer(answer: "Это форма прошедшего времени.", quota: .init(limit: 30, used: 3, remaining: 27)))
        let sentRequests = await http.requests
        let sent = try XCTUnwrap(sentRequests.first)
        XCTAssertEqual(sent.url, api.appending(path: "v1/sentence-questions"))
        let body = try json(sent)
        XCTAssertEqual(Set(body.keys), ["schema_version", "sentence", "selected_text", "question_kind", "question",
                                        "source_language", "target_language"])
        XCTAssertEqual(body["question_kind"] as? String, "why_this_form")
        XCTAssertEqual(body["selected_text"] as? String, "agitację")
        XCTAssertTrue(body["question"] is NSNull, "A fixed question sends question as null")
        XCTAssertEqual(body["target_language"] as? String, "ru")
    }

    func testSentenceQuestionLimitAndValidationErrors() async throws {
        let http = AccountTestHTTP([.reply(429, error("QUESTION_LIMIT_REACHED"))])
        let input = SentenceQuestionInput(sentence: "He agreed.", selectedText: nil, questionKind: .grammar, question: nil, sourceLanguage: "en")
        await assertError(.questionLimitReached) { _ = try await self.client(http).askSentence(input) }
        let silent = AccountTestHTTP([])
        await assertError(.invalidContext, "why_this_form needs a selection") {
            _ = try await self.client(silent).askSentence(.init(sentence: "He agreed.", selectedText: nil, questionKind: .whyThisForm,
                                                                 question: nil, sourceLanguage: "en"))
        }
        await assertError(.invalidContext, "the selection must be in the sentence") {
            _ = try await self.client(silent).askSentence(.init(sentence: "He agreed.", selectedText: "refused", questionKind: .otherMeanings,
                                                                 question: nil, sourceLanguage: "en"))
        }
        await assertError(.invalidContext, "custom needs a question") {
            _ = try await self.client(silent).askSentence(.init(sentence: "He agreed.", selectedText: nil, questionKind: .custom,
                                                                 question: "  ", sourceLanguage: "en"))
        }
        await assertError(.invalidContext, "a fixed kind carries no question") {
            _ = try await self.client(silent).askSentence(.init(sentence: "He agreed.", selectedText: nil, questionKind: .simpler,
                                                                 question: "Why?", sourceLanguage: "en"))
        }
        await assertError(.inputTooLarge) {
            _ = try await self.client(silent).askSentence(.init(sentence: "He agreed.", selectedText: nil, questionKind: .custom,
                                                                 question: String(repeating: "w", count: 301), sourceLanguage: "en"))
        }
        await assertError(.inputTooLarge) {
            _ = try await self.client(silent).askSentence(.init(sentence: String(repeating: "a", count: 1_401), selectedText: nil,
                                                                 questionKind: .grammar, question: nil, sourceLanguage: "en"))
        }
        let count = await silent.requests.count
        XCTAssertEqual(count, 0)
    }

    // MARK: Helpers

    private func session(_ http: AccountTestHTTP, credentials: AccountCredentials?? = .none) -> AccountSession {
        let saved = credentials ?? AccountCredentials(clientID: "client", apiURL: BuiltinLibraryService.baseURL,
            subject: "subject", email: "user@example.com", name: nil, isOperator: true, accessToken: "access", refreshToken: "refresh",
            expiresAt: Date().addingTimeInterval(900))
        return AccountSession(clientID: "client", store: AccountMemoryStore(saved), client: http)
    }
    private func client(_ http: AccountTestHTTP) -> AccountTranslationClient {
        AccountTranslationClient(session: session(http), baseURL: api, client: http, sleep: { _ in })
    }
    private func request() throws -> ContextAnalysisRequest {
        let text = "Prowadził agitację wyborczą."
        return try ContextAnalysisRequestBuilder.build(.init(subject: .preview(UUID()), revision: 1,
            expectedSelectedText: "agitację wyborczą", context: .init(text: text, selection: NSRange(location: 10, length: 17)),
            sourceLanguage: "pl", targetLanguage: "ru"))
    }
    private func word() -> WordExplanationInput {
        .init(sourceWord: "agitację", lemma: "agitacja", context: "Prowadził agitację wyborczą.",
              selectionLocationUTF16: 10, selectionLengthUTF16: 8, sourceLanguage: "pl", targetLanguage: "ru")
    }
    private func context() -> [String: Any] {
        ["phrase_translation": "Он вёл предвыборную агитацию.", "word_explanations": [
            ["source_word": "agitację", "lemma": "agitacja", "meaning": "агитация"],
            ["source_word": "wyborczą", "lemma": "wyborczy", "meaning": "предвыборный"]]]
    }
    private func state(_ value: String) -> Data {
        bytes(["schema_version": 1, "request_id": "request-1", "state": value])
    }
    private func succeeded(_ result: [String: Any]) -> Data {
        bytes(["schema_version": 1, "request_id": "request-1", "state": "succeeded", "result": result])
    }
    private func error(_ code: String) -> Data { bytes(["error": ["code": code]]) }
    private func tokens() -> Data { bytes(["access_token": "new-access", "expires_in": 900]) }
    private func bytes(_ value: [String: Any]) -> Data { try! JSONSerialization.data(withJSONObject: value) }
    private func json(_ request: URLRequest) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: try XCTUnwrap(request.httpBody)) as? [String: Any])
    }
    private func assertError(_ expected: ContextAnalysisError, _ message: String = "", file: StaticString = #filePath,
                             line: UInt = #line, _ body: () async throws -> Void) async {
        do { try await body(); XCTFail("Expected \(expected) \(message)", file: file, line: line) }
        catch { XCTAssertEqual(error as? ContextAnalysisError, expected, message, file: file, line: line) }
    }
}

private actor SleepRecorder {
    var values: [Duration] = []
    func record(_ value: Duration) { values.append(value) }
}

private final class AccountMemoryStore: AccountCredentialStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: AccountCredentials?
    init(_ value: AccountCredentials?) { stored = value }
    func load() throws -> AccountCredentials? { lock.withLock { stored } }
    func save(_ value: AccountCredentials?) throws { lock.withLock { stored = value } }
}

private actor AccountTestHTTP: ContextAnalysisHTTPClient {
    enum Step: Sendable { case reply(Int, Data), failure(URLError) }
    private(set) var requests: [URLRequest] = []
    private var script: [Step]
    init(_ script: [Step]) { self.script = script }
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        requests.append(request)
        guard !script.isEmpty else { throw URLError(.badServerResponse) }
        switch script.removeFirst() {
        case .reply(let status, let data):
            return (data, HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!)
        case .failure(let error): throw error
        }
    }
}
