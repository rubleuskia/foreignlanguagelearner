import SwiftData
import SwiftUI

/// "Ask about the sentence": the sentence with its audio, four fixed questions and a free one, the
/// answer from the app server, and two ways to keep it — the sentence in the Dictionary (with audio)
/// and the answer in that entry's note.
struct SentenceQuestionView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(\.sentenceQuestionService) private var service
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(DictionaryTranslationCoordinator.self) private var translator
    @Query private var sourceItems: [LearningItem]
    let request: SentenceQuestionRequest
    let model: ReaderSelectionModel
    @State private var kind: SentenceQuestionKind?
    @State private var question = ""
    /// The question the shown answer belongs to: the field may be edited after it was sent.
    @State private var asked: String?
    @FocusState private var editing: Bool
    @State private var status = Status.idle
    @State private var answers: [SentenceQuestionInput: SentenceQuestionAnswer] = [:]
    @State private var quota: SentenceQuestionQuota?
    @State private var playback = PlaybackController()
    @State private var openedAudio: PhraseAudioSource.Identity?
    @State private var inDictionary = false
    @State private var answerSaved = false
    @State private var saveError: String?
    @State private var task: Task<Void, Never>?

    enum Status: Equatable {
        case idle
        case thinking
        case answered(String)
        case failed(String, ContextAnalysisError)
    }

    private static let answerID = "ask.status"
    private var sentence: ReaderSentence { request.sentence }
    private var tooLong: Bool { question.utf16.count > SentenceQuestionInput.maximumQuestionUTF16 }

    var body: some View {
        NavigationStack {
            ScrollViewReader { scroll in Form {
                Section("Sentence") {
                    Text(sentence.text).font(Theme.serif(.body)).foregroundStyle(Theme.textPrimary).textSelection(.enabled)
                        .accessibilityIdentifier("ask.sentence")
                    if let translation = sentence.translation {
                        Text(translation).font(.subheadline).foregroundStyle(Theme.textSecondary)
                    }
                    if let selected = request.selectedText {
                        Text(AppLanguage.format("Selected: %@", selected)).font(.caption).foregroundStyle(Theme.textSecondary)
                            .accessibilityIdentifier("ask.selected")
                    }
                    audioContent
                }.themeRows()
                Section {
                    chips
                    HStack(alignment: .firstTextBaseline) {
                        TextField(AppLanguage.text("Your question about this sentence"), text: $question, axis: .vertical)
                            .lineLimit(1...4)
                            .focused($editing)
                            .accessibilityIdentifier("ask.question")
                        Button("Send", systemImage: "paperplane.fill") { send(.custom) }
                            .labelStyle(.iconOnly)
                            .disabled(question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || tooLong || status == .thinking)
                            .accessibilityIdentifier("ask.send")
                    }
                    if tooLong {
                        Text("Shorten the question.").font(.caption).foregroundStyle(Theme.Answer.negativeText)
                    }
                }.themeRows()
                Section {
                    answerContent
                }.themeRows()
                Section {
                    Button { addToDictionary() } label: {
                        Label(AppLanguage.text(inDictionary ? "In Dictionary" : "Add to Dictionary with audio"),
                              systemImage: inDictionary ? "checkmark.circle.fill" : "text.badge.plus")
                    }
                    .disabled(inDictionary)
                    .accessibilityIdentifier("ask.add")
                    Button(action: saveAnswer) {
                        Label(AppLanguage.text(answerSaved ? "Answer saved" : "Save answer"),
                              systemImage: answerSaved ? "checkmark.circle.fill" : "note.text.badge.plus")
                    }
                    .disabled(answerSaved || currentAnswer == nil)
                    .accessibilityIdentifier("ask.save-answer")
                }.themeRows()
            }
            // The answer stands below the edge of the half-height sheet, so it is brought into view.
            .onChange(of: status) { _, status in
                guard status != .idle else { return }
                withAnimation { scroll.scrollTo(Self.answerID, anchor: .top) }
            } }
            .nativeForm()
            .navigationTitle("Ask about the sentence")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .task { refreshDictionaryState() }
            .firstPremiumOffer(when: needsPremium) { if let kind { send(kind) } }
            .cloudConsentQuestion(when: needsConsent) { if let kind { send(kind) } }
            .onDisappear { task?.cancel(); playback.close(); openedAudio = nil }
            .alert("Could not save or play", isPresented: Binding(
                get: { saveError != nil || playback.errorMessage != nil },
                set: { if !$0 { saveError = nil; playback.errorMessage = nil } }
            )) { Button("OK") {} } message: { Text(AppLanguage.text(saveError ?? playback.errorMessage ?? "")) }
        }
        .answerSheet(page: true)
    }

    private var chips: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { chipButtons }
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) { chipButtons(SentenceQuestionKind.chips.prefix(2)) }
                HStack(spacing: 8) { chipButtons(SentenceQuestionKind.chips.suffix(2)) }
            }
        }
    }

    @ViewBuilder private var chipButtons: some View { chipButtons(SentenceQuestionKind.chips[...]) }

    @ViewBuilder private func chipButtons(_ kinds: ArraySlice<SentenceQuestionKind>) -> some View {
        ForEach(kinds, id: \.self) { chip in
            if !chip.needsSelection || request.selectedText != nil {
                Button(AppLanguage.text(chip.title)) { send(chip) }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .tint(kind == chip ? Theme.accent : Theme.textSecondary)
                    .disabled(status == .thinking)
                    .accessibilityIdentifier("ask.chip.\(chip.rawValue)")
            }
        }
    }

    @ViewBuilder private var answerContent: some View {
        switch status {
        case .idle:
            Text(verbatim: "…").foregroundStyle(Theme.textSecondary).accessibilityHidden(true)
        case .thinking:
            HStack { ProgressView(); Text("Thinking…") }.accessibilityIdentifier("ask.thinking").id(Self.answerID)
        case .answered(let answer):
            Text(answer).textSelection(.enabled).accessibilityIdentifier("ask.answer").id(Self.answerID)
            footer
        case .failed(let message, let code):
            Text(AppLanguage.text(message)).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("ask.error").id(Self.answerID)
            if code.needsSetup {
                TranslationSetupButton(error: code, identifier: "ask.translation-help") { if let kind { send(kind) } }
            } else if code.needsPremium {
                PremiumOfferButton(identifier: "ask.premium") { if let kind { send(kind) } }
            } else if code.allowsRetry, let kind {
                Button("Retry", systemImage: "arrow.clockwise") { send(kind) }.accessibilityIdentifier("ask.retry")
            }
        }
    }

    private var footer: some View {
        // One text, so a narrow screen wraps it as a sentence and not as two columns.
        Text(verbatim: ([AppLanguage.text("Answered by the app server")]
            + (quota.map { [AppLanguage.format("%d of %d questions left today", $0.remaining, $0.limit)] } ?? [])).joined(separator: " · "))
        .font(.caption).foregroundStyle(Theme.textSecondary)
        .accessibilityIdentifier("ask.footer")
    }

    @ViewBuilder private var audioContent: some View {
        ResolvedPhraseAudio(request: .init(preview: request.preview, items: sourceItems)) { source in
            if let source {
                Button {
                    toggleAudio(source)
                } label: {
                    Label(AppLanguage.text(playback.isPlaying ? "Pause" : "Listen"),
                          systemImage: playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                }
                .accessibilityIdentifier("ask.listen")
            }
        }
    }

    private var needsPremium: Bool {
        if case .failed(_, let code) = status { return code.needsPremium }
        return false
    }

    private var needsConsent: Bool {
        if case .failed(_, let code) = status { return code.needsConsent }
        return false
    }

    private var currentAnswer: String? {
        if case .answered(let answer) = status { return answer }
        return nil
    }

    private func input(for kind: SentenceQuestionKind) -> SentenceQuestionInput {
        SentenceQuestionInput(sentence: sentence.text, selectedText: request.selectedText, questionKind: kind,
                              question: kind == .custom ? question.trimmingCharacters(in: .whitespacesAndNewlines) : nil,
                              sourceLanguage: request.preview.sourceLanguageCode, targetLanguage: request.preview.targetLanguageCode)
    }

    private func send(_ kind: SentenceQuestionKind) {
        task?.cancel()
        self.kind = kind
        answerSaved = false
        editing = false
        let input = input(for: kind)
        asked = input.question
        if let known = answers[input] {
            status = .answered(known.answer)
            return
        }
        if let kept = SentenceAnswer.find(input, in: context) {
            status = .answered(kept)
            return
        }
        status = .thinking
        task = Task {
            do {
                let answer = try await service.ask(input)
                // Paid for, so it is kept even when the sheet has been closed meanwhile.
                SentenceAnswer.keep(answer.answer, for: input, in: context)
                guard !Task.isCancelled else { return }
                answers[input] = answer
                if let value = answer.quota { quota = value }
                status = .answered(answer.answer)
            } catch is CancellationError {
            } catch let error as ContextAnalysisError {
                guard !Task.isCancelled, error != .cancelled else { return }
                status = .failed(error.userMessage, error)
            } catch {
                guard !Task.isCancelled else { return }
                status = .failed(ContextAnalysisError.unknown.userMessage, .unknown)
            }
        }
    }

    private func refreshDictionaryState() {
        inDictionary = existingEntry() != nil
    }

    private func existingEntry() -> DictionaryEntry? {
        let text = DictionaryEntry.normalized(sentence.text)
        let language = request.preview.sourceLanguageCode
        var descriptor = FetchDescriptor<DictionaryEntry>(predicate: #Predicate { $0.text == text && $0.sourceLanguageCode == language })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first
    }

    /// The sentence goes into the Dictionary like any selection: with its audio range and the saved
    /// translation when there is one; without `translates` no request is spent on it.
    @discardableResult private func addToDictionary(translates: Bool = true) -> DictionaryEntry? {
        if let entry = existingEntry() { inDictionary = true; return entry }
        let coordinator = model.translationCache.coordinator(for: request.preview)
        coordinator.saveToDictionary(context: context, service: contextAnalysisService, translator: translator, requests: translates)
        guard coordinator.savedEntryID != nil else {
            saveError = coordinator.errorMessage ?? ContextAnalysisError.persistence.userMessage
            return nil
        }
        inDictionary = true
        return existingEntry()
    }

    /// The question and answer are appended to the entry's note, so they travel with the sentence.
    private func saveAnswer() {
        guard let answer = currentAnswer, let kind, let entry = addToDictionary(translates: false) else { return }
        let asked = asked ?? AppLanguage.text(kind.title)
        let block = "Q: \(asked)\nA: \(answer)"
        let existing = entry.userNote?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        entry.userNote = existing.isEmpty ? block : existing + "\n\n" + block
        do {
            try context.save()
            answerSaved = true
        } catch {
            context.rollback()
            saveError = ContextAnalysisError.persistence.userMessage
        }
    }

    private func toggleAudio(_ source: PhraseAudioSource) {
        if openedAudio != source.identity {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound, range: source.identity.range)
            playback.mediaTitle = source.itemTitle
            playback.mediaSubtitle = AppLanguage.text("Phrase audio")
            openedAudio = source.identity
            playback.play()
        } else {
            playback.toggle()
        }
    }
}
