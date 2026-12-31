import SwiftUI

/// Listening round: hear a phrase, choose its meaning. It never changes dictionary levels,
/// checkpoints or activity history; a wrong answer only puts the phrase at the start of the
/// next practice round (`ListeningMisses`).
struct ListeningPracticeView: View {
    let entries: [DictionaryEntry]
    let books: [LearningItem]
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @State private var cards: [Card] = []
    @State private var prepared = false
    @State private var index = 0
    @State private var options: [String] = []
    @State private var correct: String?
    @State private var selected: String?
    @State private var error: String?
    @State private var loading = false
    @State private var revision = 0
    @State private var rightCount = 0
    @State private var playback = PlaybackController()
    @State private var openedAudio = false

    private struct Card: Sendable {
        let entryID: UUID
        let input: ListeningInput
        let audio: PhraseAudioSource
        /// Translations of other dictionary phrases: offline answer options.
        let localDistractors: [String]
    }

    var body: some View {
        NavigationStack {
            Group {
                if !prepared {
                    ProgressView()
                } else if cards.isEmpty {
                    ContentUnavailableView(AppLanguage.text("Nothing to listen to"), systemImage: "speaker.slash",
                        description: Text("No dictionary phrases with available audio and a saved translation."))
                } else if index >= cards.count {
                    finished
                } else {
                    question(cards[index])
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(NativeDesign.page)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .principal) {
                    if prepared, !cards.isEmpty, index < cards.count {
                        HStack(spacing: 10) {
                            BookProgressBar(value: Double(index) / Double(cards.count)).frame(width: 120)
                            Text(AppLanguage.format("%d of %d", index + 1, cards.count))
                                .font(.footnote.monospacedDigit())
                                .foregroundStyle(Theme.textSecondary)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("listening.progress")
                    }
                }
            }
        }
        .task {
            guard !prepared else { return }
            let translations = entries.compactMap { entry -> (UUID, String)? in
                guard entry.hasTranslation, let text = entry.translationText else { return nil }
                return (entry.id, text.trimmingCharacters(in: .whitespacesAndNewlines))
            }
            let candidates = entries.filter { $0.hasTranslation }.shuffled().map { entry in
                let others = translations.filter { $0.0 != entry.id }.map(\.1)
                return (entry.id,
                        ListeningInput(phrase: entry.text, dictionaryTranslation: entry.translationText ?? "",
                                       sourceLanguage: entry.sourceLanguageCode, targetLanguage: entry.targetLanguageCode),
                        PhraseAudioRequest(entry: entry, items: books), others)
            }
            let worker = Task.detached(priority: .userInitiated) {
                var result: [Card] = []
                for (id, input, request, others) in candidates {
                    guard !Task.isCancelled else { break }
                    if let audio = request.resolve() {
                        result.append(Card(entryID: id, input: input, audio: audio,
                                           localDistractors: ListeningLocalChoices.distractors(for: input.dictionaryTranslation, from: others)))
                    }
                    if result.count == 10 { break }
                }
                return result
            }
            let result = await withTaskCancellationHandler(operation: { await worker.value }, onCancel: { worker.cancel() })
            guard !Task.isCancelled else { return }
            cards = result
            prepared = true
        }
        .task(id: "\(prepared)-\(index)-\(revision)") { await generate() }
        .onDisappear { playback.close() }
    }

    private func question(_ card: Card) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text("By ear").themeEyebrow()
                HStack(alignment: .center, spacing: 16) {
                    Button(action: play) {
                        Image(systemName: playback.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title2)
                            .foregroundStyle(Theme.onAccent)
                            .frame(width: 72, height: 72)
                            .background(Theme.accent, in: Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(AppLanguage.text(playback.isPlaying ? "Pause" : "Play"))
                    .accessibilityIdentifier("listening.play")
                    VStack(alignment: .leading, spacing: 4) {
                        if selected != nil {
                            Text(card.input.phrase)
                                .font(Theme.serif(.title2))
                                .foregroundStyle(Theme.textPrimary)
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("listening.phrase")
                        } else {
                            Text("Listen and choose the meaning")
                                .font(.body)
                                .foregroundStyle(Theme.readingText)
                        }
                        PlaybackRateMenu(playback: playback, compact: true)
                            .tint(Theme.accent)
                    }
                }
                .padding(.top, 14)
                if let message = playback.errorMessage {
                    Text(AppLanguage.text(message)).font(.subheadline).foregroundStyle(Theme.Answer.negativeText).padding(.top, 8)
                }
                Text("What does the phrase mean?")
                    .font(.subheadline)
                    .foregroundStyle(Theme.textSecondary)
                    .padding(.top, 24)
                if loading { ProgressView().padding(.top, 16) }
                if let error {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(error).foregroundStyle(Theme.Answer.negativeText)
                        HStack {
                            Button("Retry") { revision += 1 }
                            Button("Skip") { advance() }
                        }
                        .tint(Theme.accent)
                    }
                    .padding(.top, 12)
                }
                VStack(spacing: 10) {
                    ForEach(options, id: \.self) { option in optionButton(option) }
                }
                .padding(.top, 10)
                if let selected {
                    Text(AppLanguage.text(selected == correct ? "Right" : "The phrase comes back at the start of your next repeat."))
                        .font(.subheadline)
                        .foregroundStyle(Theme.readingText)
                        .padding(.top, 14)
                        .accessibilityIdentifier("listening.result")
                }
            }
            .frame(maxWidth: 620, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .safeAreaInset(edge: .bottom) {
            if selected != nil {
                Button(index + 1 == cards.count ? "Finish" : "Next") { advance() }
                    .font(.headline)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .nativePrimaryAction()
                    .padding(.horizontal, 24)
                    .padding(.bottom, 8)
                    .accessibilityIdentifier("listening.next")
            }
        }
    }

    /// Warm answer colours with a word and a mark, never colour alone.
    private func optionButton(_ option: String) -> some View {
        let isCorrect = selected != nil && option == correct
        let isWrongChoice = selected == option && option != correct
        let shape = RoundedRectangle(cornerRadius: 16)
        return Button {
            guard selected == nil else { return }
            choose(option)
        } label: {
            HStack(spacing: 10) {
                Text(option).multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                if isCorrect {
                    Image(systemName: "checkmark").accessibilityLabel(AppLanguage.text("Correct answer"))
                } else if isWrongChoice {
                    Text("your answer").font(.footnote)
                }
            }
            .font(.body)
            .foregroundStyle(isCorrect ? Theme.Answer.positiveText : isWrongChoice ? Theme.Answer.negativeText : Theme.readingText)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
            .background(isCorrect ? Theme.Answer.positiveFill : isWrongChoice ? Theme.Answer.negativeFill : Color.clear, in: shape)
            .overlay(shape.stroke(isCorrect ? Theme.Answer.positiveBorder : isWrongChoice ? Theme.Answer.negativeBorder : Theme.divider))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .disabled(selected != nil && !isCorrect && !isWrongChoice)
        .accessibilityIdentifier("listening.option")
    }

    private var finished: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Listening practice complete").themeEyebrow()
            Text(AppLanguage.format("%d of %d understood by ear", rightCount, cards.count))
                .font(Theme.serif(.largeTitle))
                .foregroundStyle(Theme.textPrimary)
            Text(AppLanguage.text(rightCount == cards.count ? "Phrase levels are unchanged."
                 : "Phrases you missed open your next repeat. Phrase levels are unchanged."))
                .foregroundStyle(Theme.readingText)
            Spacer()
            Button { dismiss() } label: { Text("Finish").frame(maxWidth: .infinity, minHeight: 44) }
                .nativePrimaryAction()
                .accessibilityIdentifier("listening.finish")
        }
        .padding(24)
        .frame(maxWidth: 620, maxHeight: .infinity, alignment: .topLeading)
    }

    private func choose(_ option: String) {
        selected = option
        guard index < cards.count else { return }
        if option == correct { rightCount += 1 }
        else { ListeningMisses.add(cards[index].entryID) }
    }

    /// The generated choices when contextual analysis is configured; otherwise, or when the
    /// request fails, translations of other dictionary phrases so the round works offline.
    private func generate() async {
        guard prepared, index < cards.count else { return }
        let card = cards[index]
        error = nil
        if let kept = ListeningAnswer.find(card.input, in: context) {
            correct = kept.correct
            options = ([kept.correct] + kept.distractors).shuffled()
            return
        }
        if Self.usesAccountChoices(for: card.input) {
            loading = true
            do {
                let result = try await AccountTranslationClient.shared.listeningChoices(card.input)
                // Paid for, so they are kept even when the card has been left meanwhile.
                ListeningAnswer.keep(result, for: card.input, in: context)
                try Task.checkCancellation()
                correct = result.correct
                options = ([result.correct] + result.distractors).shuffled()
                loading = false
                return
            } catch {
                guard !Task.isCancelled else { return }
                loading = false
            }
        }
        if card.localDistractors.count >= ListeningLocalChoices.count {
            correct = card.input.dictionaryTranslation
            options = ([card.input.dictionaryTranslation] + card.localDistractors).shuffled()
        } else {
            error = AppLanguage.text("Save a few more translated phrases to listen offline, or set up contextual translation.")
        }
    }

    /// Generated choices come from the account backend; an unsupported language pair keeps the offline choices.
    private static func usesAccountChoices(for input: ListeningInput) -> Bool {
        ContextAnalysisSettings.isCloudAnalysisEnabled() && ListeningPayload(input).isSupported
    }

    private func advance() {
        playback.close()
        loading = false
        openedAudio = false
        selected = nil
        correct = nil
        options = []
        error = nil
        index += 1
    }

    private func play() {
        let source = cards[index].audio
        if openedAudio { playback.toggle() }
        else {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound, range: source.identity.range)
            // Keep the hidden source phrase out of system playback metadata too.
            playback.mediaTitle = AppLanguage.text("Listening practice")
            playback.mediaSubtitle = ""
            openedAudio = true
            playback.play()
        }
    }
}

/// Offline answer options: three translations of other phrases that differ from the answer.
enum ListeningLocalChoices {
    static let count = 3

    static func distractors(for answer: String, from translations: [String]) -> [String] {
        func key(_ value: String) -> String {
            value.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
                .components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
        }
        var seen: Set<String> = [key(answer)]
        var result: [String] = []
        for value in translations.shuffled() {
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, seen.insert(key(trimmed)).inserted else { continue }
            result.append(trimmed)
            if result.count == count { break }
        }
        return result
    }
}
