import SwiftData
import SwiftUI

/// "Ask about the sentence": the sentence with its audio, four fixed questions and a free one, the
/// answer from the app server, and one button that keeps it in the Dictionary with the phrase it is about.
struct SentenceQuestionView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(\.sentenceQuestionService) private var service
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(DictionaryTranslationCoordinator.self) private var translator
    @Query private var sourceItems: [LearningItem]
    let request: SentenceQuestionRequest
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
    @State private var saved = false
    @State private var saveError: String?
    @State private var task: Task<Void, Never>?

    enum Status: Equatable {
        case idle
        case thinking
        case answered(String)
        case failed(String, ContextAnalysisError)
    }

    private static let answerID = "ask.status"
    private var tooLong: Bool { question.utf16.count > SentenceQuestionInput.maximumQuestionUTF16 }

    var body: some View {
        NavigationStack {
            ScrollViewReader { scroll in Form {
                Section("Sentence") {
                    Text(request.sentence).font(Theme.serif(.body)).foregroundStyle(Theme.textPrimary).textSelection(.enabled)
                        .accessibilityIdentifier("ask.sentence")
                    if let translation = request.sentenceTranslation {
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
                    Button(action: save) {
                        Label(AppLanguage.text(saved ? "Saved in Dictionary" : "Add to Dictionary with answer"),
                              systemImage: saved ? "checkmark.circle.fill" : "text.badge.plus")
                    }
                    .disabled(saved || currentQuestion == nil)
                    .accessibilityIdentifier("ask.save")
                }.themeRows()
            }
            // The answer stands below the edge of the half-height sheet, so it is brought into view.
            .onChange(of: status) { _, status in
                saved = currentQuestion.map { entry()?.questions.contains($0) == true } ?? false
                guard status != .idle else { return }
                withAnimation { scroll.scrollTo(Self.answerID, anchor: .top) }
            } }
            .nativeForm()
            .navigationTitle("Ask about the sentence")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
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
        ResolvedPhraseAudio(request: request.audio(sourceItems)) { source in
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

    /// The question on the screen with its answer, as the dictionary keeps them.
    private var currentQuestion: SavedQuestion? {
        guard case .answered(let answer) = status, let kind else { return nil }
        return SavedQuestion(question: asked ?? AppLanguage.text(kind.title), answer: answer, sentence: request.sentence)
    }

    private func input(for kind: SentenceQuestionKind) -> SentenceQuestionInput {
        SentenceQuestionInput(sentence: request.sentence, selectedText: request.selectedText, questionKind: kind,
                              question: kind == .custom ? question.trimmingCharacters(in: .whitespacesAndNewlines) : nil,
                              sourceLanguage: request.sourceLanguage, targetLanguage: request.targetLanguage)
    }

    private func send(_ kind: SentenceQuestionKind) {
        task?.cancel()
        self.kind = kind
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

    private func entry() -> DictionaryEntry? {
        switch request.subject {
        case .entry(let entry): entry.modelContext == nil ? nil : entry
        case .selection(let selection): DictionaryEntry.find(selection.preview.selectedText, language: request.sourceLanguage, in: context)
        }
    }

    /// The phrase and the answer are saved at once; a translation the device does not have yet comes when it comes.
    private func save() {
        guard let question = currentQuestion else { return }
        var target = entry()
        if case .selection(let selection) = request.subject, target?.hasTranslation != true {
            // Pressing the button asks for the translation too, so one that failed before is requested again.
            if case .failed = selection.status { selection.retry(service: contextAnalysisService) }
            if let target {
                selection.fill(target, context: context, service: contextAnalysisService, translator: translator)
            } else {
                selection.saveToDictionary(context: context, service: contextAnalysisService, translator: translator)
                target = entry()
            }
        }
        guard let target else { saveError = ContextAnalysisError.persistence.userMessage; return }
        target.keep(question)
        do {
            try context.save()
            saved = true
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

struct QuestionSignInSheet: View {
    var body: some View {
        SignInSheet(title: "Sign in to ask about sentences",
                    message: "Questions about grammar, words and meaning are answered for signed-in learners.", namesFreeRequests: true)
    }
}
