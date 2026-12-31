import SwiftUI

/// The explanation in context inside the selection card: the sentence of the book with the phrase marked in it, then the
/// meaning of each word. The translation itself stands above, under the phrase.
struct ReaderSelectionExplanation: View {
    @Environment(\.contextAnalysisService) private var service
    @Environment(\.modelContext) private var context
    @State private var premium = PremiumModel.shared
    let coordinator: SelectionTranslationCoordinator
    /// The translation of the sentence the page already has.
    let sentenceTranslation: String?
    let ask: (() -> Void)?

    private var preview: SelectionTranslationPreview { coordinator.preview }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Divider()
            state
            if let sentence = coordinator.sourceSentence {
                section("Source sentence") {
                    HStack(alignment: .top, spacing: 12) {
                        Text(Self.marking(preview.selectedText, in: sentence))
                            .font(Theme.serif(.body)).foregroundStyle(Theme.readingText)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("reader.explanation.sentence")
                        if let ask { AskAboutSentenceButton(identifier: "reader.selection.ask", action: ask) }
                    }
                    if let sentenceTranslation {
                        Text(sentenceTranslation).font(.subheadline).foregroundStyle(Theme.textSecondary)
                            .textSelection(.enabled)
                            .accessibilityIdentifier("reader.selection.sentence-translation")
                    }
                }
            } else if coordinator.contextUnavailable {
                Label("Context is unavailable", systemImage: "text.badge.xmark").foregroundStyle(Theme.textSecondary)
            }
            if let explanation = coordinator.contextExplanation, !explanation.isEmpty {
                section("Context explanation") {
                    ContextWordExplanationView(explanation: explanation, selectedText: preview.selectedText,
                        context: preview.context, sourceLanguage: preview.sourceLanguageCode,
                        targetLanguage: preview.targetLanguageCode)
                }
            }
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .cloudConsentQuestion(when: coordinator.failureCode?.needsConsent == true) { coordinator.retry(service: service) }
    }

    @ViewBuilder private var state: some View {
        switch coordinator.status {
        case .idle, .preparing: HStack { ProgressView(); Text("Preparing translation…") }
        case .translating: HStack { ProgressView(); Text("Translating phrase…") }
        case .ready: precise
        case .failed(let message):
            VStack(alignment: .leading, spacing: 8) {
                Text(AppLanguage.text(message)).foregroundStyle(Theme.textSecondary)
                if coordinator.failureCode?.needsSetup == true {
                    TranslationSetupButton(error: coordinator.failureCode, identifier: "preview.translation-help") { coordinator.retry(service: service) }
                } else if coordinator.failureCode?.needsPremium == true {
                    PremiumOfferButton(identifier: "preview.premium") { coordinator.retry(service: service) }
                } else if coordinator.failureCode?.allowsRetry != false {
                    Button("Retry", systemImage: "arrow.clockwise") { coordinator.retry(service: service) }
                        .frame(minHeight: 44)
                }
            }
        }
    }

    /// The dearer model on request: for verse and old texts the usual one does not understand.
    @ViewBuilder private var precise: some View {
        if coordinator.isPrecise {
            Label(AppLanguage.text("Precise translation"), systemImage: "checkmark.seal")
                .font(.subheadline).foregroundStyle(Theme.textSecondary)
                .accessibilityIdentifier("reader.explanation.is-precise")
        } else if coordinator.preciseStatus == .translating {
            HStack { ProgressView(); Text(AppLanguage.text("Translating more precisely…")) }
        } else {
            VStack(alignment: .leading, spacing: 8) {
                if case .failed(let error) = coordinator.preciseStatus {
                    Text(preciseFailure(error)).foregroundStyle(Theme.textSecondary)
                        .accessibilityIdentifier("reader.explanation.precise-failure")
                    if error.needsPremium { PremiumOfferButton(identifier: "reader.explanation.premium", retry: translatePrecisely) }
                }
                if allowsPrecise {
                    Button(action: translatePrecisely) {
                        Label(AppLanguage.format("More precise · %d requests", premium.preciseTranslationRequests), systemImage: "sparkles")
                            .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain).foregroundStyle(Theme.accent)
                    .accessibilityIdentifier("reader.explanation.precise")
                }
            }
        }
    }

    private var allowsPrecise: Bool {
        guard case .failed(let error) = coordinator.preciseStatus else { return true }
        return error.allowsRetry
    }

    private func translatePrecisely() { coordinator.translatePrecisely(service: service, context: context) }

    /// The plan may still have requests for everything else, so the usual "all used" would be wrong.
    private func preciseFailure(_ error: ContextAnalysisError) -> String {
        error == .trialExhausted || error == .monthlyLimitReached
            ? AppLanguage.format("A precise translation takes %d requests, and you have fewer left.", premium.preciseTranslationRequests)
            : AppLanguage.text(error.userMessage)
    }

    private func section(_ title: LocalizedStringKey, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.footnote.weight(.semibold)).foregroundStyle(Theme.textSecondary)
                .accessibilityAddTraits(.isHeader)
            content()
        }
    }

    static func marking(_ phrase: String, in sentence: String) -> AttributedString {
        var result = AttributedString(sentence)
        if let range = result.range(of: phrase) { result[range].backgroundColor = Theme.selection }
        return result
    }
}

/// Stands beside the sentence it asks about, in the reader and in the dictionary.
struct AskAboutSentenceButton: View {
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) { Label("Ask about the sentence", systemImage: "questionmark.bubble") }
            .buttonStyle(SelectionIconStyle())
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .accessibilityIdentifier(identifier)
    }
}
