import SwiftData
import SwiftUI

struct SelectionTranslationView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(DictionaryTranslationCoordinator.self) private var translator
    @Query private var sourceItems: [LearningItem]
    private var preview: SelectionTranslationPreview { coordinator.preview }
    @State private var coordinator: SelectionTranslationCoordinator
    @State private var playback = PlaybackController()
    @State private var openedAudioIdentity: PhraseAudioSource.Identity?

    init(coordinator: SelectionTranslationCoordinator) {
        _coordinator = State(initialValue: coordinator)
    }

    private var saved: Bool { coordinator.savedEntryID != nil }

    var body: some View {
        NavigationStack {
            Form {
                Section("Original") {
                    CopyableContentRow(value: preview.selectedText, label: "Copy original",
                                       identifier: "preview.copy-original") {
                        Text(preview.selectedText).font(Theme.serif(.title2)).foregroundStyle(Theme.textPrimary)
                            .textSelection(.enabled)
                    }
                    audioContent
                }.themeRows()
                Section(preview.cachedTranslation == nil ? "Context explanation" : "Translation") {
                    analysisContent
                }.themeRows()
                if preview.cachedTranslation == nil, let sentence = coordinator.sourceSentence {
                    Section("Source sentence") {
                        CopyableContentRow(value: sentence, label: "Copy source sentence",
                                           identifier: "preview.copy-source-sentence") {
                            Text(sentence).font(Theme.serif(.body)).foregroundStyle(Theme.readingText)
                                .textSelection(.enabled)
                        }
                    }.themeRows()
                } else if coordinator.contextUnavailable {
                    Section("Source context") {
                        Label("Context is unavailable", systemImage: "text.badge.xmark")
                            .foregroundStyle(Theme.textSecondary)
                    }.themeRows()
                }
                Section("Source") { Text(preview.sourceTitle).font(Theme.serif(.body)) }.themeRows()
            }
            .nativeForm()
            .navigationTitle(saved ? "Added to Dictionary" : "Translate in Context")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
            .safeAreaInset(edge: .bottom) { addButton }
            .task { coordinator.start(service: contextAnalysisService) }
            .onDisappear {
                coordinator.dismiss()
                playback.close()
                openedAudioIdentity = nil
            }
            // Translation failures are shown inline once; only saving or playback
            // problems need an alert.
            .alert("Could not save or play", isPresented: Binding(
                get: { coordinator.errorMessage != nil || playback.errorMessage != nil },
                set: { if !$0 { coordinator.errorMessage = nil; playback.errorMessage = nil } }
            )) { Button("OK") {} } message: { Text(AppLanguage.text(coordinator.errorMessage ?? playback.errorMessage ?? "")) }
        }
        .presentationDetents([.medium, .large])
    }

    /// Pinned under the form so it is reachable at the medium detent.
    private var addButton: some View {
        Button {
            coordinator.saveToDictionary(context: context, service: contextAnalysisService, translator: translator)
        } label: {
            Label(AppLanguage.text(saved ? "Added to Dictionary" : "Add to Dictionary"),
                  systemImage: saved ? "checkmark.circle.fill" : "text.badge.plus")
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .nativePrimaryAction()
        .disabled(saved)
        .accessibilityIdentifier("preview.add-to-dictionary")
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.bar)
    }

    @ViewBuilder private var analysisContent: some View {
        switch coordinator.status {
        case .idle, .preparing:
            HStack { ProgressView(); Text("Preparing translation…") }
        case .translating:
            HStack { ProgressView(); Text("Translating phrase…") }
        case .ready:
            if let explanation = coordinator.contextExplanation,
               let translation = coordinator.selectedTranslation {
                if !explanation.isEmpty {
                    CopyableContentRow(value: explanation, label: "Copy word explanations",
                                       identifier: "preview.copy-word-explanations") {
                        ContextWordExplanationView(explanation: explanation, selectedText: preview.selectedText,
                            context: preview.context, sourceLanguage: preview.sourceLanguageCode,
                            targetLanguage: preview.targetLanguageCode)
                    }
                }
                CopyableContentRow(value: translation, label: "Copy phrase translation",
                                   identifier: "preview.copy-translation") {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Overall translation")
                            .font(.caption)
                            .foregroundStyle(Theme.textSecondary)
                        Text(translation).textSelection(.enabled)
                    }
                }
            }
        case .failed(let message):
            Text(AppLanguage.text(message)).foregroundStyle(Theme.textSecondary)
            if saved {
                Text("The phrase is saved. Its translation will be added later.")
                    .font(.footnote).foregroundStyle(Theme.textSecondary)
            }
            if coordinator.failureCode == .missingConfiguration {
                NavigationLink {
                    TranslationHelpView()
                } label: {
                    Label("How to get translations", systemImage: "questionmark.circle")
                }
                .accessibilityIdentifier("preview.translation-settings")
            } else {
                Button("Retry", systemImage: "arrow.clockwise") {
                    coordinator.retry(service: contextAnalysisService)
                }
            }
        }
    }

    @ViewBuilder private var audioContent: some View {
        ResolvedPhraseAudio(request: .init(preview: preview, items: sourceItems)) { source in
            if let source {
                HStack {
                    Button {
                        toggleAudio(source)
                    } label: {
                        Label(AppLanguage.text(playback.isPlaying ? source.pauseLabel : source.playLabel),
                              systemImage: playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    }
                    .accessibilityIdentifier("preview.play-audio")
                    Spacer()
                    PlaybackRateMenu(playback: playback)
                }
            } else {
                Label("Audio unavailable on this device", systemImage: "speaker.slash")
                    .font(.footnote).foregroundStyle(Theme.textSecondary)
            }
        }
    }

    private func toggleAudio(_ source: PhraseAudioSource) {
        if openedAudioIdentity != source.identity {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound,
                          range: source.identity.range)
            playback.mediaTitle = source.itemTitle
            playback.mediaSubtitle = AppLanguage.text("Phrase audio")
            openedAudioIdentity = source.identity
            playback.play()
        } else {
            playback.toggle()
        }
    }
}
