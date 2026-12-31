import SwiftUI
import SwiftData

@main
struct ForeignLanguageLearnerApp: App {
    init() {
        // The account opens before the launch arguments below change the settings.
        _ = AccountModel.shared
        BookDownloadService.removeAbandonedDownloads()
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--auto-translation-fixture") {
            UserDefaults.standard.set(ReaderTextLayout.pages.rawValue, forKey: "reader.text-layout")
            UserDefaults.standard.set(true, forKey: "reader.highlight-new-words")
            // The parallel-text mode is remembered per book; every UI test starts from "Off".
            for key in UserDefaults.standard.dictionaryRepresentation().keys where key.hasPrefix("reader.parallel-text.") {
                UserDefaults.standard.removeObject(forKey: key)
            }
        }
        #endif
        #if DEBUG
        if CloudConsentUIFixture.enabled { ContextAnalysisSettings.forgetGuestConsent(in: .standard) }
        #endif
        if LaunchArguments.contains("--uitesting") {
            // UI tests start in the library, except those of the first screen.
            UserDefaults.standard.set(!LaunchArguments.contains("--welcome-fixture"), forKey: SignInWelcomeView.shownKey)
        }
        Theme.applyAppearance()
        if LaunchArguments.contains("--reset-interface-language") {
            UserDefaults.standard.set("ru", forKey: AppLanguage.key)
        }
    }

    /// Keep this type free of `@State`, `@AppStorage` and other observed values, and the closure `@Sendable`. Since the iOS 27 SDK
    /// `WindowGroup` keeps the closure and calls it again after a change, during an animation also on SwiftUI's renderer thread.
    /// A closure isolated to the main actor stops the app there. `RootView` holds everything that changes.
    var body: some Scene {
        WindowGroup { @Sendable in RootView() }
    }
}

/// The content of the window: the first screen or the open profile.
private struct RootView: View {
    @AppStorage(AppLanguage.key) private var selectedLanguage = AppLanguage.deviceDefault
    @AppStorage(SignInWelcomeView.shownKey) private var welcomeShown = false
    private var account: AccountModel { .shared }
    private static let liveContextAnalysisService = ContextAnalysisService()
    private var contextAnalysisService: any ContextAnalysisServing {
        #if DEBUG
        if let failing = FailingAnalysisUIFixture.current { return failing }
        if let consent = CloudConsentUIFixture.current { return consent }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--auto-translation-fixture") {
            if ProcessInfo.processInfo.arguments.contains("--chapter-texts-fixture") { return NumberedPagesUIFixture.shared }
            return AutoTranslationUIFixture(slow: ProcessInfo.processInfo.arguments.contains("--slow-auto-translation-fixture"))
        }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--slow-selection-translation-fixture") {
            return SelectionTranslationUIFixture(delay: .seconds(15))
        }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--selection-translation-fixture") {
            return SelectionTranslationUIFixture(delay: .milliseconds(100))
        }
        #endif
        return Self.liveContextAnalysisService
    }
    private var wordExplanationService: any WordExplanationServing {
        #if DEBUG
        if let failing = FailingAnalysisUIFixture.current { return failing }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--word-explanation-fixture") {
            return WordExplanationUIFixture()
        }
        #endif
        return Self.liveWordExplanationService
    }
    private static let liveWordExplanationService = WordExplanationService()
    private var sentenceQuestionService: any SentenceQuestionServing {
        #if DEBUG
        if let failing = FailingAnalysisUIFixture.current { return failing }
        if let consent = CloudConsentUIFixture.current { return consent }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--sentence-question-fixture") {
            return SentenceQuestionUIFixture()
        }
        #endif
        return Self.liveSentenceQuestionService
    }
    private static let liveSentenceQuestionService = SentenceQuestionService()

    nonisolated init() {}

    var body: some View {
        Group {
            if account.profile.isGuest && !welcomeShown { SignInWelcomeView { welcomeShown = true } }
            else { profileContent }
        }
            // Signing out later leads to the guest's library, not back to the first screen.
            .onChange(of: account.profile.isGuest, initial: true) { _, isGuest in if !isGuest { welcomeShown = true } }
            #if DEBUG
            .task { await account.openLiveTestSession() }
            #endif
            .task(id: account.profile.id) {
                PremiumModel.shared.forgetAccount()
                await PremiumModel.shared.recover()
            }
            .environment(\.locale, Locale(identifier:
            LaunchArguments.contains("--uitesting") &&
            !LaunchArguments.contains("--test-russian-ui")
                ? "en" : AppLanguage.resolved(selectedLanguage)))
    }

    /// One profile at a time: switching accounts rebuilds the whole tree on the new profile's store.
    @ViewBuilder private var profileContent: some View {
        if let session = account.session {
            ContentView()
                .id(session.profileID)
                .modelContainer(session.screenContainer)
                .environment(session.translationCoordinator)
                .environment(session.readingVocabulary)
                .environment(\.contextAnalysisService, contextAnalysisService)
                .environment(\.wordExplanationService, wordExplanationService)
                .environment(\.sentenceQuestionService, sentenceQuestionService)
                .task(id: session.profileID) { try? AnswerCache.removeExpired(in: session.container.mainContext) }
        } else if let error = account.openError {
            ContentUnavailableView(AppLanguage.text("Could not open the library"), systemImage: "exclamationmark.triangle",
                                   description: Text(error))
        } else {
            ProgressView(AppLanguage.text("Switching account…"))
        }
    }
}

#if DEBUG
/// The cloud analysis is on and every request fails: `--signed-out-fixture`, nobody is signed in or the session has ended;
/// `--trial-exhausted-fixture`, the free requests are used up.
private struct FailingAnalysisUIFixture: ContextAnalysisServing, WordExplanationServing, SentenceQuestionServing {
    let error: ContextAnalysisError
    static var current: Self? {
        guard LaunchArguments.contains("--uitesting") else { return nil }
        if LaunchArguments.contains("--signed-out-fixture") { return .init(error: .unauthorized) }
        return LaunchArguments.contains("--trial-exhausted-fixture") ? .init(error: .trialExhausted) : nil
    }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult { throw error }
    func explain(_ input: WordExplanationInput) async throws -> WordExplanation { throw error }
    func ask(_ input: SentenceQuestionInput) async throws -> SentenceQuestionAnswer { throw error }
    @MainActor var needsSignIn: Bool { error == .unauthorized }
}

/// `--cloud-consent-fixture`: an account that has not agreed yet; after the consent the requests succeed.
private struct CloudConsentUIFixture: ContextAnalysisServing, SentenceQuestionServing {
    static var enabled: Bool { LaunchArguments.contains("--uitesting") && LaunchArguments.contains("--cloud-consent-fixture") }
    static var current: Self? { enabled ? Self() : nil }
    private func requireConsent() throws {
        guard ContextAnalysisSettings.isCloudAnalysisEnabled() else { throw ContextAnalysisError.missingConfiguration }
    }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try requireConsent()
        return try await SelectionTranslationUIFixture(delay: .milliseconds(100)).analyze(request)
    }
    func ask(_ input: SentenceQuestionInput) async throws -> SentenceQuestionAnswer {
        try requireConsent()
        return try await SentenceQuestionUIFixture().ask(input)
    }
}

private struct AutoTranslationUIFixture: ContextAnalysisServing {
    let slow: Bool
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try await Task.sleep(for: .milliseconds(slow ? 60_000 : 100))
        return .init(directTranslation: "Кот и пёс читают книгу у окна.", contextExplanation: "")
    }
}

/// Every translation of a page names the number of its request, so a test sees whether a page nobody opened was paid for.
private actor NumberedPagesUIFixture: ContextAnalysisServing {
    static let shared = NumberedPagesUIFixture()
    private var pages = 0
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult { throw ContextAnalysisError.invalidContext }
    func translatePage(_ request: PageTranslationRequest) async throws -> [String] {
        pages += 1
        if ProcessInfo.processInfo.arguments.contains("--long-sentences-fixture") {
            // As long as the sentence, as a real translation is.
            return request.sentences.enumerated().map { index, sentence in
                "[\(index + 1)] " + sentence.split(separator: " ").map { _ in "перевод" }.joined(separator: " ") + "."
            }
        }
        return request.sentences.map { _ in "Запрос \(pages)" }
    }
}

private struct SentenceQuestionUIFixture: SentenceQuestionServing {
    func ask(_ input: SentenceQuestionInput) async throws -> SentenceQuestionAnswer {
        try await Task.sleep(for: .milliseconds(100))
        return .init(answer: "Здесь глагол стоит в **прошедшем времени**, потому что действие уже завершилось:\n- `czytał` — *читал*",
                     quota: .init(limit: 30, used: 1, remaining: 29))
    }
}

private struct WordExplanationUIFixture: WordExplanationServing {
    func explain(_ input: WordExplanationInput) async throws -> WordExplanation {
        try Task.checkCancellation()
        return .init(definition: "Часть суток, когда светло. В приветствии это слово входит в пожелание хорошего дня.",
                     meaningInContext: "Здесь человек вежливо здоровается.", examples: [
                        .init(phrase: "dzień dobry", translation: "добрый день"),
                        .init(phrase: "miłego dnia", translation: "хорошего дня")])
    }
}
#endif

#if DEBUG
private struct SelectionTranslationUIFixture: ContextAnalysisServing {
    let delay: Duration
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try await Task.sleep(for: delay)
        return .init(directTranslation: "Кот", contextExplanation: "Kot — kot — кот\n\nma — mieć — имеет\n\nważny — ważny — важный"
            + "\n\npowód — powód — причина\n\nten — ten — этот\n\nduży — duży — большой")
    }
    func analyzePrecisely(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        if ProcessInfo.processInfo.arguments.contains("--precise-exhausted-fixture") { throw ContextAnalysisError.monthlyLimitReached }
        let usual = try await analyze(request)
        return .init(directTranslation: "Котик", contextExplanation: usual.contextExplanation)
    }
    func translatePage(_ request: PageTranslationRequest) async throws -> [String] { request.sentences.map { _ in "Кот и кот." } }
}
#endif
