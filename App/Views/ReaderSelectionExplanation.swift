import SwiftUI

/// The explanation in context inside the selection card: the sentence of the book with the phrase marked in it, then the
/// meaning of each word. The translation itself stands above, under the phrase.
struct ReaderSelectionExplanation: View {
    @Environment(\.contextAnalysisService) private var service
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
        case .ready: EmptyView()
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
