import SwiftUI
import SwiftData

@main
struct ForeignLanguageLearnerApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage(AppLanguage.key) private var selectedLanguage = "ru"
    @State private var account = AccountModel.shared
    private let liveContextAnalysisService = ContextAnalysisService()
    private var contextAnalysisService: any ContextAnalysisServing {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--auto-translation-fixture") {
            return AutoTranslationUIFixture(slow: ProcessInfo.processInfo.arguments.contains("--slow-auto-translation-fixture"))
        }
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--slow-selection-translation-fixture") {
            return SlowSelectionTranslationUIFixture()
        }
        #endif
        return liveContextAnalysisService
    }
    private var wordExplanationService: any WordExplanationServing {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--word-explanation-fixture") {
            return WordExplanationUIFixture()
        }
        #endif
        return liveWordExplanationService
    }
    private let liveWordExplanationService = WordExplanationService()

    init() {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           ProcessInfo.processInfo.arguments.contains("--auto-translation-fixture") {
            UserDefaults.standard.set(ReaderTextLayout.pages.rawValue, forKey: "reader.text-layout")
            UserDefaults.standard.set(true, forKey: "reader.highlight-new-words")
        }
        #endif
        Theme.applyAppearance()
        if ProcessInfo.processInfo.arguments.contains("--reset-interface-language") {
            UserDefaults.standard.set("ru", forKey: AppLanguage.key)
        }
    }

    var body: some Scene {
        WindowGroup {
            profileContent.task { CloudAccountModel.shared.start() }.onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await CloudAccountModel.shared.checkIdentity() } }
            }.environment(\.locale, Locale(identifier:
                ProcessInfo.processInfo.arguments.contains("--uitesting") &&
                !ProcessInfo.processInfo.arguments.contains("--test-russian-ui")
                    ? "en" : AppLanguage.resolved(selectedLanguage)))
        }
    }

    /// One profile at a time: switching accounts rebuilds the whole tree on the new profile's store.
    @ViewBuilder private var profileContent: some View {
        if let session = account.session {
            ContentView()
                .id(session.profileID)
                .modelContainer(session.container)
                .environment(session.translationCoordinator)
                .environment(session.readingVocabulary)
                .environment(\.contextAnalysisService, contextAnalysisService)
                .environment(\.wordExplanationService, wordExplanationService)
        } else if let error = account.openError {
            ContentUnavailableView(AppLanguage.text("Could not open the library"), systemImage: "exclamationmark.triangle",
                                   description: Text(error))
        } else {
            ProgressView(AppLanguage.text("Switching account…"))
        }
    }
}

#if DEBUG
private struct AutoTranslationUIFixture: ContextAnalysisServing {
    let slow: Bool
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try await Task.sleep(for: .milliseconds(slow ? 60_000 : 100))
        return .init(directTranslation: "Кот и пёс читают книгу у окна.", contextExplanation: "")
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
private struct SlowSelectionTranslationUIFixture: ContextAnalysisServing {
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try await Task.sleep(for: .seconds(15))
        return .init(directTranslation: "Кот", contextExplanation: "Kot — kot — кот")
    }
}
#endif
