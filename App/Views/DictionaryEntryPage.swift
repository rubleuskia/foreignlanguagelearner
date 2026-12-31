import SwiftUI
import SwiftData
import Translation

/// A saved phrase as a page: phrase and sound, translation edited in place, the quote it came
/// from, a folded context breakdown, notes that save themselves and the learning progress.
/// Rare and service actions live in the "•••" menu.
struct DictionaryEntryPage: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.modelContext) private var context
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(\.sentenceQuestionService) private var sentenceQuestionService
    @Environment(DictionaryTranslationCoordinator.self) private var coordinator
    @Query private var sourceItems: [LearningItem]
    @Bindable var entry: DictionaryEntry
    var showsBookLink = true
    var autoStartContext = false

    @State private var playback = PlaybackController()
    @State private var openedAudioIdentity: PhraseAudioSource.Identity?
    @State private var audioMode: PhraseAudioMode = .selection
    @State private var editing = false
    @State private var draft = ""
    @State private var senseDraft = ""
    @State private var noteDraft = ""
    @State private var showsBreakdown = false
    @State private var contextual = ContextualTranslationCoordinator()
    @State private var hasAutoStarted = false
    @State private var confirmingReplacement = false
    @State private var confirmingDeletion = false
    @State private var openedBook: LearningItem?
    @State private var deleting = false
    @State private var errorMessage: String?
    @State private var showingTranslationHelp = false
    @State private var premiumLimit: LibraryLimit?
    @State private var question: SentenceQuestionRequest?
    @State private var offersSignIn = false
    @FocusState private var focusedField: Field?

    private enum Field { case translation, sense, note }

    /// Two things side by side; at accessibility sizes one under the other, so that words are neither broken nor cut.
    private func row(alignment: VerticalAlignment = .center, spacing: CGFloat? = nil,
                     @ViewBuilder content: () -> some View) -> some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: alignment, spacing: spacing))
        return layout { content() }
    }

    private var sourceItem: LearningItem? {
        let id = entry.localSourceItemID ?? entry.sourceItemID
        return sourceItems.first { $0.id == id }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                WholeWords("\(AppLanguage.text("Phrase")) · \(entry.sourceTitle)").themeEyebrow()
                    .lineLimit(typeSize.isAccessibilitySize ? nil : 1)
                phrase.padding(.top, 8)
                translation.padding(.top, 4)
                quote
                breakdown
                questions
                notes
                progress.padding(.top, 24)
            }
            .frame(maxWidth: 620, alignment: .leading)
            .padding(.horizontal, 24)
            .padding(.vertical, 16)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(NativeDesign.page)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) { moreMenu }
        }
        .navigationDestination(item: $openedBook) { item in
            BookReadingView(item: item)
        }
        .task {
            senseDraft = entry.selectedSenseText ?? ""
            noteDraft = entry.userNote ?? ""
            if autoStartContext, !hasAutoStarted {
                hasAutoStarted = true
                showsBreakdown = true
                contextual.translateContext(for: entry, context: context, service: contextAnalysisService)
            } else {
                contextual.refreshIfNeeded(entry, context: context, service: contextAnalysisService)
            }
        }
        .onChange(of: focusedField) { previous, _ in
            if previous == .sense || previous == .note { saveInterpretation() }
        }
        .onDisappear {
            if deleting { delete(); return }
            saveInterpretation()
            playback.close()
            openedAudioIdentity = nil
            contextual.cancelCurrentRequest()
            coordinator.forgetFailedReplacement(entry.id)
            if !entry.hasTranslation, entry.translationStatus == .pending {
                coordinator.enqueue(entry, context: context)
            }
        }
        .alert("Could not save", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK") {}
        } message: { Text(AppLanguage.text(errorMessage ?? "")) }
        .translationTask(coordinator.configuration, action: coordinator.perform(session:))
        .sheet(isPresented: $showingTranslationHelp) {
            NavigationStack {
                TranslationHelpView(onEnterManually: { showingTranslationHelp = false; beginEditing() })
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { showingTranslationHelp = false } } }
            }
        }
        .sheet(item: $question) { SentenceQuestionView(request: $0) }
        .sheet(isPresented: $offersSignIn) { QuestionSignInSheet() }
        .premiumOfferSheet($premiumLimit) {
            contextual.translateContext(for: entry, context: context, service: contextAnalysisService)
        }
        .cloudConsentAlert(Binding(get: { asksConsent }, set: { if !$0, asksConsent { contextual.clearError() } })) {
            contextual.translateContext(for: entry, context: context, service: contextAnalysisService)
        }
        .alert("Context translation failed", isPresented: Binding(
            get: { if case .failed = contextual.status { !asksConsent } else { false } },
            set: { if !$0 { contextual.clearError() } }
        )) {
            if contextual.needsSetup {
                Button("How to get translations") { contextual.clearError(); showingTranslationHelp = true }
            } else if contextual.needsPremium, PremiumModel.shared.onSale {
                Button("Get Premium") { contextual.clearError(); premiumLimit = .modelRequests }
            }
            Button("OK", role: .cancel) { contextual.clearError() }
        } message: {
            if case .failed(let message) = contextual.status { Text(AppLanguage.text(message)) }
        }
    }

    /// The learner asked for the translation with a tap, so the question comes every time and not once.
    private var asksConsent: Bool { contextual.needsSetup && contextual.failureCode?.needsConsent == true }

    // MARK: Phrase and audio

    private var audioRequestMode: PhraseAudioMode { entry.phraseAudioStart == nil ? .selection : audioMode }

    private var phrase: some View {
        ResolvedPhraseAudio(request: .init(entry: entry, items: sourceItems, mode: audioRequestMode)) { source in
            VStack(alignment: .leading, spacing: 10) {
                row(alignment: .top, spacing: 12) {
                    WholeWords(entry.text)
                        .font(Theme.phraseSerif(entry.text, prominent: true))
                        .foregroundStyle(Theme.textPrimary)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("dictionary.original")
                    if let source {
                        Button { toggleAudio(source) } label: {
                            Image(systemName: playback.isPlaying ? "pause.fill" : "play.fill")
                                .font(.body)
                                .foregroundStyle(Theme.accent)
                                .frame(width: 48, height: 48)
                                .background(Theme.surface, in: Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(AppLanguage.text(playback.isPlaying ? source.pauseLabel : source.playLabel))
                        .accessibilityIdentifier("dictionary.play-audio")
                        .modifier(PhraseAudioEditing(entry: entry, items: sourceItems, source: source,
                                                     stopPlayback: { playback.pause() }, mode: audioRequestMode))
                    }
                }
                if entry.phraseAudioStart != nil {
                    Picker("Audio", selection: $audioMode) {
                        ForEach(PhraseAudioMode.allCases) { mode in Text(AppLanguage.text(mode.title)).tag(mode) }
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: audioMode) { _, _ in playback.close(); openedAudioIdentity = nil }
                }
            }
        }
    }

    // MARK: Translation

    @ViewBuilder private var translation: some View {
        if editing {
            VStack(alignment: .leading, spacing: 10) {
                TextEditor(text: $draft)
                    .focused($focusedField, equals: .translation)
                    .scrollContentBackground(.hidden)
                    .padding(8)
                    .frame(minHeight: 88)
                    .background(Theme.surface, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityIdentifier("dictionary.translation-editor")
                HStack {
                    Button("Cancel") { editing = false }
                        .frame(minHeight: 44)
                    Spacer()
                    Button("Save") { saveTranslation() }
                        .fontWeight(.semibold)
                        .frame(minHeight: 44)
                        .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("dictionary.save-translation")
                }
                .tint(Theme.accent)
            }
            .padding(.top, 8)
        } else if let value = entry.translationText?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !value.isEmpty, entry.translationStatus == .ready {
            row(spacing: 4) {
                WholeWords(value)
                    .font(.title3)
                    .foregroundStyle(Theme.readingText)
                    .fixedSize(horizontal: false, vertical: true)
                    .onTapGesture(perform: beginEditing)
                    .accessibilityIdentifier("dictionary.detail-translation")
                Button(action: beginEditing) {
                    Image(systemName: "pencil")
                        .font(.subheadline)
                        .foregroundStyle(Theme.textSecondary)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(AppLanguage.text("Edit translation"))
                .accessibilityIdentifier("dictionary.edit-translation")
                if !typeSize.isAccessibilitySize { Spacer(minLength: 0) }
                CopyButton(value: value, label: "Copy translation", identifier: "dictionary.copy-translation")
            }
            if let replacement = coordinator.replacements[entry.id] {
                WholeWords(AppLanguage.text(explanation(of: replacement)))
                    .font(.subheadline)
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("dictionary.replacement-status")
            }
        } else {
            pendingTranslation.padding(.top, 10)
        }
    }

    private var pendingTranslation: some View {
        VStack(alignment: .leading, spacing: 10) {
            TranslationStatusLabel(entry: entry)
            WholeWords(AppLanguage.text(explanation(of: entry.translationStatus)))
                .font(.subheadline)
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            row(spacing: 10) {
                if entry.translationStatus == .unsupported {
                    // Retrying an unsupported pair cannot help; show where translations come from instead.
                    Button { showingTranslationHelp = true } label: {
                        WholeWords(AppLanguage.text("How to get translations")).frame(maxWidth: .infinity)
                    }
                    .nativePrimaryAction()
                    .accessibilityIdentifier("dictionary.translation-help")
                } else {
                    Button {
                        if entry.translationStatus == .failed || entry.translationStatus == .needsDownload {
                            coordinator.retry(entry, context: context)
                        } else { forceTranslation() }
                    } label: {
                        WholeWords(AppLanguage.text("Translate now")).frame(maxWidth: .infinity)
                    }
                    .nativePrimaryAction()
                    .disabled(entry.translationStatus == .translating)
                    .accessibilityIdentifier("dictionary.translate-now")
                }
                Button(action: beginEditing) {
                    WholeWords(AppLanguage.text("Enter my own")).frame(maxWidth: .infinity)
                }
                .nativeSecondaryAction()
                .accessibilityIdentifier("dictionary.enter-translation")
            }
            if entry.translationStatus != .unsupported {
                Button("How to get translations") { showingTranslationHelp = true }
                    .font(.subheadline)
                    .accessibilityIdentifier("dictionary.translation-help")
            }
        }
        .padding(16)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(Theme.divider))
    }

    private func explanation(of status: TranslationStatus) -> String {
        switch status {
        case .translating: "Translating now — this may take a moment."
        case .needsDownload: "Download the language in Settings → Translate, or enter your own translation."
        case .failed: "The automatic translation did not work. Try again or enter your own."
        case .unsupported: "Apple Translate has no pack for this language pair on this device. See how to get translations or enter your own."
        default: "The phrase is saved. It joins practice once it has a translation."
        }
    }

    // MARK: Quote and breakdown

    @ViewBuilder private var quote: some View {
        if let contextText = entry.contextText {
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .top, spacing: 12) {
                    Text(highlightedContext(contextText))
                        .font(Theme.serif(.body))
                        .lineSpacing(5)
                        .foregroundStyle(Theme.readingText)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("dictionary.source-context")
                    if let sentence = ContextSentenceExtractor.sentence(for: entry)?.text,
                       SentenceQuestionRequest.canAsk(about: sentence) {
                        AskAboutSentenceButton(identifier: "dictionary.ask") { ask(about: sentence) }
                    }
                }
                row {
                    WholeWords(entry.sourceTitle).font(.footnote).foregroundStyle(Theme.textSecondary)
                        .lineLimit(typeSize.isAccessibilitySize ? nil : 1)
                        .accessibilityIdentifier("dictionary.source-title")
                    if !typeSize.isAccessibilitySize { Spacer() }
                    if showsBookLink, let sourceItem {
                        Button { openedBook = sourceItem } label: { WholeWords(AppLanguage.text("Open the book")) }
                            .font(.subheadline)
                            .tint(Theme.accent)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("dictionary.open-book")
                    }
                }
            }
            .padding(.top, 16)
            .themeHairline()
            .padding(.top, 16)
        }
    }

    @ViewBuilder private var breakdown: some View {
        if ContextSentenceExtractor.sentence(for: entry) != nil {
            VStack(alignment: .leading, spacing: 12) {
                Button { withAnimation { showsBreakdown.toggle() } } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            WholeWords(AppLanguage.text("Context breakdown")).foregroundStyle(Theme.textPrimary)
                            WholeWords(AppLanguage.text(breakdownSummary))
                                .font(.subheadline).foregroundStyle(Theme.textSecondary)
                                .lineLimit(typeSize.isAccessibilitySize ? nil : 1)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .rotationEffect(.degrees(showsBreakdown ? 90 : 0))
                            .foregroundStyle(Theme.textSecondary)
                            .accessibilityHidden(true)
                    }
                    .frame(minHeight: 56)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("dictionary.breakdown")
                if showsBreakdown { breakdownContent.padding(.bottom, 12) }
            }
            .themeHairline()
            .padding(.top, 8)
        }
    }

    private var breakdownSummary: String {
        if contextual.status == .translatingContext { return "Translating selection and sentence…" }
        if let candidate = entry.contextSelectedTranslationText?.trimmingCharacters(in: .whitespacesAndNewlines),
           !candidate.isEmpty { return candidate }
        return entry.contextTranslationText == nil ? "Explain each word in this sentence" : "Word explanations"
    }

    @ViewBuilder private var breakdownContent: some View {
        if let explanation = entry.contextTranslationText?.trimmingCharacters(in: .whitespacesAndNewlines),
           !explanation.isEmpty {
            Text("Word explanations").font(.caption).foregroundStyle(Theme.textSecondary)
                .accessibilityIdentifier("dictionary.context-words")
            ContextWordExplanationView(explanation: explanation, selectedText: entry.text,
                context: entry.contextText.flatMap { text in
                    guard let location = entry.contextSelectionLocation,
                          let length = entry.contextSelectionLength else { return nil }
                    return SelectionContext(text: text, selection: NSRange(location: location, length: length))
                }, sourceLanguage: entry.sourceLanguageCode, targetLanguage: entry.targetLanguageCode)
        }
        if let candidate = entry.contextSelectedTranslationText {
            VStack(alignment: .leading, spacing: 6) {
                Text("Overall translation").font(.caption).foregroundStyle(Theme.textSecondary)
                Text(candidate.trimmingCharacters(in: .whitespacesAndNewlines))
                    .textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityIdentifier("dictionary.context-overall")
            if candidate != entry.translationText {
                Button("Use as Saved Translation", systemImage: "checkmark.circle") { useContextTranslation(candidate) }
                    .tint(Theme.accent)
                    .frame(minHeight: 44)
            }
        }
        if contextual.status == .translatingContext {
            HStack { ProgressView(); Text("Translating selection and sentence…") }
        } else {
            Button(AppLanguage.text(entry.contextTranslationText == nil ? "Translate in Context" : "Refresh Context Translation"),
                   systemImage: "character.book.closed") {
                // "Refresh" asks the model again; the first translation may already be on the device.
                contextual.translateContext(for: entry, context: context, service: contextAnalysisService,
                                            fresh: entry.contextTranslationText != nil)
            }
            .tint(Theme.accent)
            .frame(minHeight: 44)
            .accessibilityIdentifier("dictionary.context-translate")
        }
    }

    // MARK: Questions, notes and progress

    @ViewBuilder private var questions: some View {
        if !entry.questions.isEmpty {
            let own = ContextSentenceExtractor.sentence(for: entry)?.text
            VStack(alignment: .leading, spacing: 16) {
                Text("Questions and answers").themeEyebrow().accessibilityAddTraits(.isHeader)
                ForEach(entry.questions, id: \.self) { item in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(item.question).font(.body.weight(.semibold)).foregroundStyle(Theme.textPrimary)
                                .textSelection(.enabled)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .accessibilityIdentifier("dictionary.question")
                            Menu {
                                Button("Delete", systemImage: "trash", role: .destructive) { forget(item) }
                            } label: {
                                Image(systemName: "ellipsis").foregroundStyle(Theme.textSecondary)
                                    .frame(width: 44, height: 28).contentShape(Rectangle())
                            }
                            .accessibilityLabel(Text("More"))
                            .accessibilityIdentifier("dictionary.question-more")
                        }
                        // The same word may have been asked about in another place of the book.
                        if item.sentence != own {
                            Text(item.sentence).font(Theme.serif(.subheadline)).foregroundStyle(Theme.textSecondary)
                        }
                        Text(item.answer).foregroundStyle(Theme.readingText)
                            .textSelection(.enabled)
                            .accessibilityIdentifier("dictionary.answer")
                    }
                    .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.vertical, 16)
            .themeHairline()
        }
    }

    @ViewBuilder private var notes: some View {
        VStack(alignment: .leading, spacing: 0) {
            if ContextSentenceExtractor.sentence(for: entry) != nil {
                TextField(AppLanguage.text("Preferred meaning"), text: $senseDraft)
                    .focused($focusedField, equals: .sense)
                    .submitLabel(.done)
                    .onSubmit(saveInterpretation)
                    .frame(minHeight: 52)
                    .themeHairline()
                    .accessibilityIdentifier("dictionary.meaning-editor")
            }
            // The field cuts its own prompt to one line, so at accessibility sizes the prompt is a text that wraps.
            let wrapsPrompt = typeSize.isAccessibilitySize
            ZStack(alignment: .topLeading) {
                if wrapsPrompt, noteDraft.isEmpty {
                    WholeWords(AppLanguage.text("Add a note"))
                        .foregroundStyle(.tertiary).allowsHitTesting(false).accessibilityHidden(true)
                }
                TextField(AppLanguage.text("Add a note"), text: $noteDraft, prompt: wrapsPrompt ? Text(verbatim: "") : nil,
                          axis: .vertical)
                    .lineLimit(1...5)
                    .focused($focusedField, equals: .note)
                    .accessibilityLabel(Text(AppLanguage.text("Add a note")))
                    .accessibilityIdentifier("dictionary.note-editor")
            }
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .topLeading)
            .contentShape(Rectangle())
            .onTapGesture { focusedField = .note }
            .themeHairline()
            .themeHairline(.bottom)
        }
        .padding(.top, 8)
    }

    private var progress: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Progress").themeEyebrow()
            HStack(spacing: 6) {
                ForEach(1...4, id: \.self) { index in
                    Capsule()
                        .fill(index <= entry.learningLevel ? Theme.accent : Theme.divider)
                        .frame(height: 4)
                }
            }
            .accessibilityHidden(true)
            row {
                WholeWords("\(AppLanguage.text(LearningLevel.title(entry.learningLevel))) · \(LearningLevel.progress(entry.learningLevel))")
                    .foregroundStyle(Theme.textPrimary)
                    .accessibilityIdentifier("dictionary.level")
                if !typeSize.isAccessibilitySize { Spacer() }
                WholeWords(progressDue).foregroundStyle(Theme.textSecondary)
            }
            .font(.subheadline)
            .accessibilityElement(children: .combine)
        }
    }

    private var progressDue: String {
        guard entry.isReviewEligible else { return AppLanguage.text("waits for a translation") }
        guard let remaining = LearningCooldown.remainingTime(entry) else { return "" }
        if entry.learningLevel == 4 {
            return remaining > 0 ? AppLanguage.format("check in %@", DueText.short(seconds: remaining)) : AppLanguage.text("check is due")
        }
        return remaining > 0 ? AppLanguage.format("repeat in %@", DueText.short(seconds: remaining)) : AppLanguage.text("ready to repeat")
    }

    private var moreMenu: some View {
        Menu {
            Section(AppLanguage.text("Translation")) {
                if entry.hasTranslation {
                    Button("Translate Again", systemImage: "character.book.closed") { confirmingReplacement = true }
                    Button(AppLanguage.text("Edit translation"), systemImage: "pencil", action: beginEditing)
                }
                if entry.translationStatus == .failed || entry.translationStatus == .needsDownload {
                    Button("Retry Translation", systemImage: "arrow.clockwise") { coordinator.retry(entry, context: context) }
                }
            }
            Section(AppLanguage.text("Progress")) {
                Picker(AppLanguage.text("Level"), selection: Binding(get: { entry.learningLevel }, set: { saveLevel($0) })) {
                    ForEach(1...4, id: \.self) { level in
                        Text("\(level) · \(AppLanguage.text(LearningLevel.title(level)))").tag(level)
                    }
                }
                .accessibilityIdentifier("dictionary.level-picker")
                if entry.learningLevel < 4 {
                    Button(AppLanguage.text("Mark as learnt"), systemImage: "checkmark.seal") { saveLevel(4) }
                }
                if entry.learningLevel > 1 {
                    Button(AppLanguage.text("Start learning again"), systemImage: "arrow.counterclockwise") { saveLevel(1) }
                }
            }
            Section {
                ShareLink(item: shareText) { Label(AppLanguage.text("Share"), systemImage: "square.and.arrow.up") }
                Button(AppLanguage.text("Delete from dictionary"), systemImage: "trash", role: .destructive) { confirmingDeletion = true }
            }
        } label: {
            Label(AppLanguage.text("More"), systemImage: "ellipsis")
        }
        .accessibilityIdentifier("dictionary.more")
        // The questions of this menu point at its button.
        .confirmationDialog("Replace saved translation?", isPresented: $confirmingReplacement, titleVisibility: .visible) {
            Button("Translate Again", role: .destructive) { forceTranslation() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The current translation will be replaced with a new automatic translation.")
        }
        .confirmationDialog(AppLanguage.format("Delete “%@”?", entry.text), isPresented: $confirmingDeletion, titleVisibility: .visible) {
            Button(AppLanguage.text("Delete from dictionary"), role: .destructive) {
                // Leave the page first: the deleted model must not be read by this view again.
                deleting = true
                dismiss()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(AppLanguage.text("Its learning progress is deleted too."))
        }
    }

    private var shareText: String {
        [entry.text, entry.translationText].compactMap { $0 }.joined(separator: " — ")
    }

    // MARK: Actions

    private func ask(about sentence: String) {
        playback.close()
        openedAudioIdentity = nil
        guard !sentenceQuestionService.needsSignIn else { offersSignIn = true; return }
        let entry = entry
        question = SentenceQuestionRequest(
            sentence: sentence, selectedText: SentenceQuestionRequest.isWhole(entry.text, of: sentence) ? nil : entry.text,
            sourceLanguage: entry.sourceLanguageCode, targetLanguage: entry.targetLanguageCode, subject: .entry(entry),
            audio: { PhraseAudioRequest(entry: entry, items: $0, mode: entry.phraseAudioStart == nil ? .selection : .sentence) })
    }

    private func forget(_ question: SavedQuestion) {
        entry.questions.removeAll { $0 == question }
        do { try context.save() } catch { context.rollback(); errorMessage = error.interfaceText }
    }

    private func beginEditing() {
        playback.close()
        openedAudioIdentity = nil
        draft = entry.translationText ?? ""
        editing = true
        focusedField = .translation
    }

    private func toggleAudio(_ source: PhraseAudioSource) {
        if openedAudioIdentity == source.identity {
            playback.toggle()
        } else {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound,
                          range: source.identity.range)
            playback.mediaTitle = entry.text
            playback.mediaSubtitle = source.itemTitle
            openedAudioIdentity = source.identity
            playback.play()
        }
    }

    private func highlightedContext(_ text: String) -> AttributedString {
        var result = AttributedString(text)
        guard let location = entry.contextSelectionLocation,
              let length = entry.contextSelectionLength,
              let stringRange = Range(NSRange(location: location, length: length), in: text),
              let range = Range(stringRange, in: result) else { return result }
        result[range].underlineStyle = Text.LineStyle(pattern: .solid, color: Theme.accent)
        result[range].foregroundColor = Theme.textPrimary
        return result
    }

    private func saveTranslation() {
        let value = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        apply(translation: value)
        editing = false
    }

    private func useContextTranslation(_ value: String) { apply(translation: value) }

    private func apply(translation value: String) {
        coordinator.cancel(entry.id)
        entry.translationRevision += 1
        entry.translationText = value
        entry.translationOrigin = .manual
        entry.translationUpdatedAt = .now
        entry.translationStatus = .ready
        do { try context.save() } catch { context.rollback(); errorMessage = error.interfaceText }
    }

    private func forceTranslation() {
        do { try coordinator.force(entry, context: context) }
        catch { errorMessage = error.interfaceText }
    }

    private func saveLevel(_ level: Int) {
        guard (1...4).contains(level), level != entry.learningLevel else { return }
        let previousLevel = entry.learningLevel
        let previousDate = entry.levelChangedAt
        entry.learningLevel = level
        entry.levelChangedAt = .now
        let activity = ActivityHistory.levelChange(entry: entry, from: previousLevel, origin: "manual")
        do { try context.save() }
        catch {
            if let activity { context.delete(activity) }
            entry.learningLevel = previousLevel
            entry.levelChangedAt = previousDate
            errorMessage = error.interfaceText
        }
    }

    private func saveInterpretation() {
        let sense = senseDraft.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
        let note = noteDraft.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
        guard entry.modelContext != nil, sense != entry.selectedSenseText || note != entry.userNote else { return }
        entry.selectedSenseText = sense
        entry.userNote = note
        do { try context.save() } catch { context.rollback(); errorMessage = error.interfaceText }
    }

    private func delete() {
        coordinator.cancel(entry.id)
        ListeningMisses.remove(entry.id)
        playback.close()
        contextual.cancelCurrentRequest()
        context.delete(entry)
        do { try context.save() } catch { context.rollback() }
    }
}

/// The phrase page in its own sheet, for places outside the dictionary such as round results.
struct DictionaryEntryDetailView: View {
    @Environment(\.dismiss) private var dismiss
    let entry: DictionaryEntry
    var autoStartContext = false

    var body: some View {
        NavigationStack {
            DictionaryEntryPage(entry: entry, showsBookLink: false, autoStartContext: autoStartContext)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                }
        }
        .answerSheet()
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
