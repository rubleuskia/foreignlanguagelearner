import SwiftData
import SwiftUI

struct LearningSessionView: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var sourceLanguage: String
    let launch: LearningLaunch
    init(sourceLanguage: String = UserDefaults.standard.string(forKey: SourceLanguage.activeKey) ?? "pl",
         launch: LearningLaunch = .new(.ten, includeResting: false)) {
        _sourceLanguage = State(initialValue: SourceLanguage.canonical(sourceLanguage))
        self.launch = launch
        if case .new(let selection, let resting) = launch {
            _selection = State(initialValue: selection)
            _ignoreCooldown = State(initialValue: resting)
        }
    }
    @State private var didLaunch = false
    @State private var startedAt = Date.now
    /// Phrases that skip the preview and go straight into the round (everything above level 1).
    @State private var directIDs: [UUID] = []
    @State private var initialLevels: [UUID: Int] = [:]
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(DictionaryTranslationCoordinator.self) private var translationCoordinator
    @Query private var storedEntries: [DictionaryEntry]
    private var allEntries: [DictionaryEntry] {
        SourceLanguage.entries(storedEntries, language: sourceLanguage)
    }
    @Query private var sourceItems: [LearningItem]
    @State private var contextual = ContextualTranslationCoordinator()
    @State private var ignoreCooldown = false
    @State private var selection: LearningRoundSelection = .ten
    @State private var round: LearningRoundState?
    @State private var previewRound: LearningPreviewState?
    @State private var recoveryMessage: String?
    @State private var revealed = false
    @State private var pendingUndo: LearningAnswerUndo?
    @State private var errorMessage: String?
    @State private var detailEntry: DictionaryEntry?
    @State private var playback = PlaybackController()
    @State private var audioMode: PhraseAudioMode = .selection
    @State private var openedAudioIdentity: PhraseAudioSource.Identity?
    @AppStorage(LearningSwipeHint.shownCountKey) private var swipeHintShownCount = 0
    @State private var swipeHintPresentationID: UUID?
    /// The card whose saved passage is shown in full; other cards show three lines.
    @State private var expandedContextID: UUID?
    @State private var showingTranslationHelp = false

    private var eligibleEntries: [DictionaryEntry] { LearningRoundPool.entries(from: allEntries, ignoreCooldown: ignoreCooldown) }
    private var roundPool: [DictionaryEntry] {
        LearningRoundPool.entries(from: allEntries, limit: selection.count(available: eligibleEntries.count), ignoreCooldown: ignoreCooldown)
    }
    private var current: DictionaryEntry? {
        guard let id = previewRound?.currentID ?? round?.currentID else { return nil }
        return allEntries.first { $0.id == id }
    }

    var body: some View {
        NavigationStack {
            Group {
                if let previewRound {
                    if let current, current.isReviewEligible {
                        questionView(current, round: nil, preview: previewRound)
                    } else if let missingID = previewRound.currentID {
                        ProgressView().task(id: previewRound.currentPresentationID) {
                            skipPreview(id: missingID, presentationID: previewRound.currentPresentationID)
                        }
                    }
                } else if let round, round.isComplete || round.selectedIDs.isEmpty {
                    completionView(round)
                } else if let round {
                    if let current, current.isReviewEligible {
                        questionView(current, round: round)
                    } else if let missingID = round.currentID {
                        ProgressView().task(id: round.currentPresentationID) {
                            skipCurrent(id: missingID, presentationID: round.currentPresentationID)
                        }
                    }
                } else if didLaunch {
                    emptyView
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let pendingUndo {
                    HStack(spacing: 12) {
                        Text(answerStatus(pendingUndo))
                            .font(.subheadline)
                            .foregroundStyle(Theme.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("learn.answer-status")
                        Button("Undo", systemImage: "arrow.uturn.backward", action: undoAnswer)
                            .font(.subheadline.weight(.semibold))
                            .tint(Theme.accent)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("learn.undo")
                    }
                    .padding(.horizontal, 16)
                    .nativeFloatingSurface()
                    .padding(.horizontal, 16)
                    .padding(.bottom, 4)
                        .task(id: pendingUndo.id) {
                            do {
                                try await Task.sleep(for: .seconds(max(0, pendingUndo.expiresAt.timeIntervalSinceNow)))
                                if self.pendingUndo?.id == pendingUndo.id { self.pendingUndo = nil }
                            } catch { }
                        }
                }
            }
            .background(NativeDesign.page)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // Progress is saved after every answer, so closing needs no confirmation.
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { closeAndDismiss() }
                        .accessibilityIdentifier("learn.close")
                }
                ToolbarItem(placement: .principal) { progressHeader }
                if let previewRound, let current {
                    ToolbarItem(placement: .primaryAction) {
                        Menu {
                            Button("Move to next level", systemImage: "arrow.up") {
                                previewAction(current, preview: previewRound, action: .moveToNextLevel)
                            }
                            .accessibilityIdentifier("learn.preview-next-level")
                            Button("Skip", systemImage: "forward") {
                                previewAction(current, preview: previewRound, action: .skip)
                            }
                            .accessibilityIdentifier("learn.preview-skip")
                        } label: { Label(AppLanguage.text("More"), systemImage: "ellipsis") }
                        .accessibilityIdentifier("learn.preview-more")
                    }
                }
            }
            .alert("Could not save progress", isPresented: Binding(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) { Button("OK") {} } message: { Text(AppLanguage.text(errorMessage ?? "")) }
        }
        .task {
            guard !didLaunch else { return }
            let saved = LearningRoundCheckpoint.load(language: sourceLanguage, entries: storedEntries)
            recoveryMessage = UserDefaults.standard.string(forKey: LearningRoundCheckpoint.recoveryKey)
            UserDefaults.standard.removeObject(forKey: LearningRoundCheckpoint.recoveryKey)
            do { try LearningCooldown.backfill(allEntries, save: { try context.save() }) }
            catch { errorMessage = error.localizedDescription }
            didLaunch = true
            startedAt = .now
            if launch == .resume, let saved {
                selection = saved.selection
                round = saved
                revealed = false
            } else if launch != .resume, !eligibleEntries.isEmpty {
                startRound()
            }
        }
        .interactiveDismissDisabled()
        .sheet(item: $detailEntry) { entry in DictionaryEntryDetailView(entry: entry) }
        .sheet(isPresented: $showingTranslationHelp) {
            NavigationStack {
                TranslationHelpView()
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { showingTranslationHelp = false } } }
            }
        }
        .onChange(of: previewRound?.currentPresentationID ?? round?.currentPresentationID) { _, _ in contextual.cancelCurrentRequest() }
        .onChange(of: revealed) { _, isRevealed in
            guard isRevealed, previewRound == nil, let id = round?.currentPresentationID,
                  swipeHintPresentationID != id, swipeHintShownCount < LearningSwipeHint.limit else { return }
            swipeHintPresentationID = id
            swipeHintShownCount += 1
        }
        .onDisappear {
            pendingUndo = nil
            closeAudio()
            contextual.cancelCurrentRequest()
        }
    }

    private var emptyView: some View {
        ContentUnavailableView {
            Label(AppLanguage.text("Nothing to repeat now"), systemImage: "checkmark.circle")
        } description: {
            Text(AppLanguage.text(recoveryMessage ?? "Every phrase is resting. Come back later or add resting phrases when you start a round."))
        } actions: {
            Button("Close") { closeAndDismiss() }.nativePrimaryAction()
        }
        .accessibilityIdentifier("learn.empty")
    }

    /// The count in the title; the progress line itself runs the full width under the toolbar.
    @ViewBuilder private var progressHeader: some View {
        if let previewRound {
            Text(AppLanguage.format("new %d of %d", previewRound.reviewedCount + 1, previewRound.selectedIDs.count))
                .font(.footnote.monospacedDigit())
                .foregroundStyle(Theme.textSecondary)
                .accessibilityIdentifier("learn.preview-progress")
        } else if let round, !round.isComplete {
            Text(AppLanguage.format("%d of %d", round.rightAttemptCount, round.totalSelectedCount))
                .font(.footnote.monospacedDigit())
                .foregroundStyle(Theme.textSecondary)
                .accessibilityValue(AppLanguage.format("Wrong attempts: %d", round.wrongAttemptCount))
                .accessibilityIdentifier("learn.completed")
        }
    }

    private var progressValue: Double? {
        if let previewRound { return Double(previewRound.reviewedCount) / Double(max(1, previewRound.selectedIDs.count)) }
        if let round, !round.isComplete { return Double(round.rightAttemptCount) / Double(max(1, round.totalSelectedCount)) }
        return nil
    }

    /// Full-width progress under the toolbar, so the round's length is visible at a glance.
    @ViewBuilder private var progressLine: some View {
        if let progressValue {
            BookProgressBar(value: progressValue, color: Theme.accent)
                .padding(.horizontal, 20).padding(.top, 6).padding(.bottom, 8)
                .background(NativeDesign.page)
        }
    }

    /// What the answer did to the phrase: the level it moved to and when it comes back.
    private func answerStatus(_ undo: LearningAnswerUndo) -> String {
        var parts = [AppLanguage.text(undo.right ? "Right" : "Wrong")]
        parts.append(undo.savedLevel == undo.previousLevel
                     ? AppLanguage.format("level %d", undo.savedLevel)
                     : AppLanguage.format("level %d → %d", undo.previousLevel, undo.savedLevel))
        if let entry = allEntries.first(where: { $0.id == undo.entryID }),
           let wait = LearningCooldown.remainingTime(entry), wait > 0 {
            parts.append(AppLanguage.format("repeat in %@", DueText.short(seconds: wait)))
        }
        return parts.joined(separator: " · ")
    }

    private func questionView(_ entry: DictionaryEntry, round: LearningRoundState?,
                              preview: LearningPreviewState? = nil) -> some View {
        ScrollView {
            VStack(spacing: 24) {
                if preview != nil {
                    Text("New phrase · remember it")
                        .themeEyebrow()
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("learn.preview-label")
                } else if !revealed {
                    // The task, said plainly: recall the original from the translation, then check.
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Recall the original").themeEyebrow()
                        Text("How is this said in the book? Say it to yourself, then press Check.")
                            .font(.subheadline).foregroundStyle(Theme.textSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("learn.recall-prompt")
                } else {
                    Text("Did you remember it?")
                        .themeEyebrow()
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                if preview == nil, revealed, let round, showsSwipeHint(for: round) {
                    ViewThatFits(in: .horizontal) {
                        HStack {
                            Label("Swipe left: Wrong", systemImage: "arrow.left")
                            Spacer(minLength: 8)
                            Label("Swipe right: Right", systemImage: "arrow.right")
                        }
                        VStack(alignment: .leading, spacing: 6) {
                            Label("Swipe left: Wrong", systemImage: "arrow.left")
                            Label("Swipe right: Right", systemImage: "arrow.right")
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("learn.swipe-hint")
                }

                HStack(alignment: .center, spacing: 16) {
                    Text(entry.translationText ?? "")
                        .font(Theme.phraseSerif(entry.translationText ?? "", prominent: true))
                        .foregroundStyle(Theme.textPrimary)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("learn.translation")
                        .contentShape(Rectangle())
                        .onTapGesture { revealed.toggle() }
                        .accessibilityAddTraits(.isButton)
                        .accessibilityHint(AppLanguage.text("Tap to flip the card"))
                        .accessibilityAction { revealed.toggle() }
                    LearningTranslationEditButton(entry: entry, beforeEditing: {
                        if openedAudioIdentity != nil { closeAudio() }
                    }) { value in
                        try saveTranslation(entry, value: value)
                    }
                }

                if revealed || preview != nil {
                    Divider().overlay(Theme.divider)
                    HStack(alignment: .center, spacing: 16) {
                        Text(entry.text)
                            .font(Theme.phraseSerif(entry.text, prominent: false))
                            .foregroundStyle(Theme.textPrimary)
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("learn.original")
                        CopyButton(value: entry.text, label: "Copy original",
                                   identifier: "learn.copy-original")
                    }
                    phraseAudio(for: entry)
                    if let contextText = entry.contextText {
                        // Three lines by default: a long saved passage must not push the answer off the screen.
                        let presentationID = preview?.currentPresentationID ?? round?.currentPresentationID
                        let expanded = expandedContextID == presentationID || contextText.count <= 140
                        VStack(alignment: .leading, spacing: 6) {
                            Text(highlightedContext(contextText, entry: entry))
                                .font(Theme.serif(.body))
                                .lineSpacing(4)
                                .multilineTextAlignment(.leading)
                                .lineLimit(expanded ? nil : 3)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .textSelection(.enabled)
                                .accessibilityIdentifier("learn.source-context")
                            if !expanded {
                                Button("Show the whole passage") { expandedContextID = presentationID }
                                    .font(.subheadline)
                                    .accessibilityIdentifier("learn.context-more")
                            }
                        }
                    }
                    contextTranslation(for: entry)
                }
                if preview == nil, !revealed {
                    // The hidden half of the card: where the original will appear, and what to do meanwhile.
                    VStack(spacing: 8) {
                        Image(systemName: "questionmark").font(.title2.weight(.semibold))
                        Text("The original is hidden until you check.")
                            .font(.subheadline).multilineTextAlignment(.center)
                    }
                    .foregroundStyle(Theme.accent)
                    .frame(maxWidth: .infinity, minHeight: 110)
                    .background(Theme.accentWash, in: RoundedRectangle(cornerRadius: 16))
                    .accessibilityHidden(true)
                }
                if let preview, dynamicTypeSize.isAccessibilitySize {
                    previewActions(entry, preview: preview)
                }
            }
            .frame(maxWidth: 620)
            .padding(24)
            .background(NativeDesign.surface, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
            .overlay(RoundedRectangle(cornerRadius: NativeDesign.cornerRadius).stroke(Theme.divider))
            .contentShape(RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
            .onTapGesture { if !revealed { revealed = true } }
            .padding(20)
            .frame(maxWidth: .infinity)
        }
        .background(NativeDesign.page)
        .safeAreaInset(edge: .top, spacing: 0) { progressLine }
        // A tap anywhere on the page, not only on the card, reveals the answer.
        .contentShape(Rectangle())
        .onTapGesture { if !revealed { revealed = true } }
        .modifier(LearningSwipeModifier(enabled: preview == nil && revealed && round != nil) { right in
            guard let round else { return }
            answer(entry, presentationID: round.currentPresentationID, right: right)
        })
        .id(preview?.currentPresentationID ?? round?.currentPresentationID)
        .safeAreaInset(edge: .bottom) {
            if let preview {
                if !dynamicTypeSize.isAccessibilitySize { previewActions(entry, preview: preview) }
            } else if !revealed {
                Button { revealed = true } label: {
                    Label("Check", systemImage: "eye")
                        .font(.headline)
                        .frame(maxWidth: .infinity, minHeight: 64)
                }
                .nativePrimaryAction()
                .accessibilityIdentifier("learn.check")
                .bottomActionBar()
            } else if let round {
                answerActions(entry, round: round)
            }
        }
    }

    /// Equal-weight answers whose sides match the swipe directions: left is Wrong, right is Right.
    private func answerActions(_ entry: DictionaryEntry, round: LearningRoundState) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            answerButton("Wrong", systemImage: "xmark", positive: false, identifier: "learn.wrong") {
                answer(entry, presentationID: round.currentPresentationID, right: false)
            }
            answerButton("Right", systemImage: "checkmark", positive: true, identifier: "learn.right") {
                answer(entry, presentationID: round.currentPresentationID, right: true)
            }
        }
        .bottomActionBar()
    }

    /// Muted warm fills of equal weight, so neither answer looks like the expected one.
    private func answerButton(_ title: LocalizedStringKey, systemImage: String, positive: Bool,
                              identifier: String, action: @escaping () -> Void) -> some View {
        let shape = RoundedRectangle(cornerRadius: 20)
        return Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.headline)
                .foregroundStyle(positive ? Theme.Answer.positiveText : Theme.Answer.negativeText)
                .frame(maxWidth: .infinity, minHeight: 64)
                .background(positive ? Theme.Answer.positiveFill : Theme.Answer.negativeFill, in: shape)
                .overlay(shape.stroke(positive ? Theme.Answer.positiveBorder : Theme.Answer.negativeBorder))
                .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
    }

    private func showsSwipeHint(for round: LearningRoundState) -> Bool {
        ProcessInfo.processInfo.arguments.contains("--uitesting")
            || swipeHintPresentationID == round.currentPresentationID
    }

    /// Two answers for a new phrase. Moving it up a level and skipping live in the "•••" menu.
    private func previewActions(_ entry: DictionaryEntry, preview: LearningPreviewState) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Button { previewAction(entry, preview: preview, action: .markAsKnown) } label: {
                Text("I know it").frame(maxWidth: .infinity, minHeight: 44)
            }
            .nativeSecondaryAction()
            .accessibilityIdentifier("learn.preview-known")
            Button { previewAction(entry, preview: preview, action: .startLearning) } label: {
                Text("Learn").frame(maxWidth: .infinity, minHeight: 44)
            }
            .nativePrimaryAction()
            .accessibilityIdentifier("learn.preview-learn")
        }
        .bottomActionBar()
    }

    private func contextTranslation(for entry: DictionaryEntry) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Meaning in context").font(.headline)
            if let explanation = entry.contextTranslationText, !explanation.isEmpty {
                Text("Word explanations").font(.caption).foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("learn.context-words")
                ContextWordExplanationView(explanation: explanation, selectedText: entry.text,
                    context: entry.contextText.flatMap { text in
                        guard let location = entry.contextSelectionLocation,
                              let length = entry.contextSelectionLength else { return nil }
                        return SelectionContext(text: text, selection: NSRange(location: location, length: length))
                    }, sourceLanguage: entry.sourceLanguageCode, targetLanguage: entry.targetLanguageCode)
            }
            if let candidate = entry.contextSelectedTranslationText, !candidate.isEmpty {
                Divider()
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Overall translation").font(.caption).foregroundStyle(Theme.textSecondary)
                        Text(candidate)
                            .textSelection(.enabled)
                            .accessibilityIdentifier("learn.context-translation")
                    }
                    Spacer()
                    if candidate != entry.translationText {
                        Button("Use this as translation") {
                            do { try saveTranslation(entry, value: candidate) }
                            catch { errorMessage = error.localizedDescription }
                        }
                        .nativeSecondaryAction()
                        .accessibilityIdentifier("learn.use-context-translation")
                    }
                }
            }
            if contextual.status == .translatingContext {
            HStack { ProgressView(); Text("Generating context translation…") }
            } else {
                if contextual.needsSetup {
                    Text("Contextual translation needs a signed-in account.")
                        .font(.subheadline).foregroundStyle(Theme.textSecondary)
                    Button("How to get translations", systemImage: "questionmark.circle") { showingTranslationHelp = true }
                        .accessibilityIdentifier("learn.translation-help")
                } else if case .failed(let message) = contextual.status {
                    Text(AppLanguage.text(message)).foregroundStyle(.red)
                }
                if !contextual.needsSetup, entry.contextTranslationText == nil || entry.contextSelectedTranslationText == nil
                    || contextual.status != .idle {
                    Button("Generate context translation", systemImage: "character.book.closed") {
                        contextual.translateContext(for: entry, context: context,
                                                    service: contextAnalysisService,
                                                    allowPhraseFallback: true)
                    }
                    .accessibilityIdentifier("learn.generate-context")
                    if ContextSentenceExtractor.sentence(for: entry) == nil {
                        Text("No source context is saved. The analysis will use the phrase itself.")
                            .font(.caption).foregroundStyle(Theme.textSecondary)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(NativeDesign.surface, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
    }

    /// The result in one sentence, when to come back, then what to return to and what moved up.
    private func completionView(_ round: LearningRoundState) -> some View {
        let levels = round.initialLevels ?? [:]
        let resultIDs = Set(round.selectedIDs).union(levels.keys)
        let results = allEntries.filter { resultIDs.contains($0.id) }
        let missed = Set((round.wrongAttemptsByEntry ?? [:]).filter { $0.value > 0 }.keys)
        let again = results.filter { missed.contains($0.id) || ($0.learningLevel < (levels[$0.id] ?? $0.learningLevel)) }
        let progressed = results.filter { entry in !again.contains(where: { $0.id == entry.id }) }
        let firstTry = round.completedIDs.count(where: { !missed.contains($0) })
        let minutes = max(1, Int((Date.now.timeIntervalSince(startedAt) / 60).rounded()))
        return ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(AppLanguage.text(round.selectedIDs.isEmpty ? "Preview complete"
                     : (round.skippedIDs.isEmpty ? "Round complete" : "Round finished")))
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Theme.textSecondary)
                Text(round.selectedIDs.isEmpty
                     ? AppLanguage.text("No phrases selected for learning. Your level changes have been saved.")
                     : AppLanguage.format("%d of %d remembered on the first try", firstTry, round.totalSelectedCount))
                    .font(Theme.serif(.largeTitle))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 8)
                    .accessibilityIdentifier("learn.completion.summary")
                Text(nextReviewText(minutes: minutes, hadAnswers: !round.selectedIDs.isEmpty))
                    .font(.body)
                    .foregroundStyle(Theme.readingText)
                    .padding(.top, 10)
                    .accessibilityIdentifier("learn.completion.next")
                if !again.isEmpty {
                    completionSection(AppLanguage.format("Back to these · %d", again.count), entries: again, levels: levels)
                }
                if !progressed.isEmpty {
                    completionSection(AppLanguage.format("Moved on · %d", progressed.count), entries: progressed, levels: levels)
                }
            }
            .frame(maxWidth: 620, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .safeAreaInset(edge: .bottom) {
            HStack(spacing: 12) {
                Button {
                    selection = .five
                    startRound()
                } label: { Text("5 more phrases").frame(maxWidth: .infinity, minHeight: 44) }
                .nativeSecondaryAction()
                .disabled(eligibleEntries.isEmpty)
                .accessibilityIdentifier("learn.more")
                Button { closeAndDismiss() } label: { Text("Done").frame(maxWidth: .infinity, minHeight: 44) }
                    .nativePrimaryAction()
                    .accessibilityIdentifier("learn.finish")
            }
            .bottomActionBar()
        }
    }

    private func completionSection(_ title: String, entries: [DictionaryEntry], levels: [UUID: Int]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).themeEyebrow().padding(.bottom, 6)
            ForEach(entries) { entry in
                Button {
                    closeAudio()
                    detailEntry = entry
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(entry.text)
                                .font(Theme.serif(.title3))
                                .foregroundStyle(Theme.textPrimary)
                                .accessibilityIdentifier("learn.completion.original")
                            Text(entry.translationText ?? "")
                                .font(.subheadline)
                                .foregroundStyle(Theme.textSecondary)
                                .accessibilityIdentifier("learn.completion.translation")
                        }
                        Spacer()
                        if let previous = levels[entry.id] {
                            VStack(alignment: .trailing, spacing: 4) {
                                LevelDots(level: entry.learningLevel)
                                Text("\(previous) → \(entry.learningLevel)")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(previous == entry.learningLevel ? Theme.textSecondary
                                        : entry.learningLevel > previous ? Theme.Answer.positiveText : Theme.Answer.negativeText)
                                    .accessibilityLabel(AppLanguage.format("Level %d to %d", previous, entry.learningLevel))
                                    .accessibilityIdentifier("learn.completion.level-transition")
                            }
                        }
                    }
                    .frame(minHeight: 56)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .themeHairline(.bottom)
            }
        }
        .padding(.top, 26)
    }

    private func nextReviewText(minutes: Int, hadAnswers: Bool) -> String {
        let duration = hadAnswers ? AppLanguage.format("%d min. ", minutes) : ""
        let ready = LearningRoundPool.availableCount(from: allEntries)
        if ready > 0 { return duration + AppLanguage.format("%d more phrases are ready now.", ready) }
        let waits = allEntries.filter(\.isLearningEligible).compactMap { LearningCooldown.remainingTime($0) }.filter { $0 > 0 }
        guard let next = waits.min() else { return duration + AppLanguage.text("Save new phrases while reading to keep practising.") }
        return duration + AppLanguage.format("Next repeat in %@.", DueText.short(seconds: next))
    }

    private func phraseAudio(for entry: DictionaryEntry) -> some View {
        let mode: PhraseAudioMode = entry.phraseAudioStart == nil ? .selection : audioMode
        return ResolvedPhraseAudio(request: .init(entry: entry, items: sourceItems, mode: mode)) { source in
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("Audio").font(.caption.weight(.medium)).foregroundStyle(Theme.textSecondary)
                    Spacer()
                    if let source {
                        PhraseAudioEditButton(entry: entry, items: sourceItems, source: source,
                                              stopPlayback: { playback.pause() }, mode: mode)
                            .font(.subheadline.weight(.medium))
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("learn.edit-audio")
                    }
                }
                HStack(alignment: .center, spacing: 12) {
                    if let source {
                        Button { toggleAudio(source) } label: {
                            Image(systemName: playback.isPlaying ? "pause.fill" : "play.fill")
                                .font(.title3.weight(.semibold))
                                .frame(width: 44, height: 44)
                                .background(Theme.accentWash, in: Circle())
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(Theme.accent)
                        .accessibilityLabel(AppLanguage.text(playback.isPlaying ? source.pauseLabel : source.playLabel))
                        .accessibilityIdentifier("learn.play-audio")
                    }
                    if entry.phraseAudioStart != nil {
                        Menu {
                            Picker("Audio fragment", selection: $audioMode) {
                                ForEach(PhraseAudioMode.allCases) { mode in Text(AppLanguage.text(mode.title)).tag(mode) }
                            }
                        } label: {
                            HStack(spacing: 6) {
                                Text(AppLanguage.text(audioMode.title)).multilineTextAlignment(.leading)
                                Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
                            }
                            .frame(minHeight: 44)
                        }
                        .buttonStyle(.borderless)
                        .font(.subheadline.weight(.medium))
                        .accessibilityLabel("Audio fragment")
                        .accessibilityValue(AppLanguage.text(audioMode.title))
                        .accessibilityIdentifier("learn.audio-mode")
                        .onChange(of: audioMode) { _, _ in closeAudio() }
                    } else if source != nil {
                        Text("Phrase audio").font(.subheadline).foregroundStyle(Theme.textSecondary)
                    }
                    Spacer(minLength: 0)
                    if source != nil { PlaybackRateMenu(playback: playback, compact: true) }
                }
                if source == nil {
                    Label("Audio unavailable on this device", systemImage: "speaker.slash")
                        .font(.subheadline).foregroundStyle(Theme.textSecondary)
                }
            }
            .padding(12)
            .background(Theme.divider.opacity(0.35), in: RoundedRectangle(cornerRadius: 18))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("learn.audio-panel")
        }
    }

    private func startRound() {
        LearningRoundCheckpoint.save(nil, language: sourceLanguage)
        closeAudio()
        pendingUndo = nil
        let pool = roundPool
        initialLevels = Dictionary(uniqueKeysWithValues: pool.map { ($0.id, $0.learningLevel) })
        // Only new phrases are introduced first; familiar ones go straight to recall.
        directIDs = pool.filter { $0.learningLevel > 1 }.map(\.id)
        let newIDs = pool.filter { $0.learningLevel == 1 }.map(\.id)
        round = nil
        startedAt = .now
        updatePreview(LearningPreviewState(selection: selection,
                                           selectedIDs: newIDs, sourceLanguage: sourceLanguage))
        revealed = false
    }

    private func previewAction(_ entry: DictionaryEntry, preview: LearningPreviewState,
                               action: LearningPreviewAction) {
        guard var updated = previewRound else { return }
        closeAudio()
        do {
            guard try LearningPreviewTransaction.apply(entry: entry, preview: &updated,
                presentationID: preview.currentPresentationID, action: action,
                save: { try context.save() }) else { return }
            updatePreview(updated)
        } catch { errorMessage = error.localizedDescription }
    }

    private func skipPreview(id: UUID, presentationID: UUID) {
        guard var updated = previewRound else { return }
        closeAudio()
        guard updated.advance(entryID: id, presentationID: presentationID, learn: false) else { return }
        updatePreview(updated)
    }

    private func updatePreview(_ updated: LearningPreviewState) {
        contextual.cancelCurrentRequest()
        revealed = false
        if updated.isComplete {
            let learning = Set(updated.learningIDs)
            // Keep the pool order: reviews first, then the new phrases chosen for learning.
            let ordered = directIDs + updated.selectedIDs.filter { learning.contains($0) }
            round = LearningRoundState(selection: updated.selection, selectedIDs: ordered, sourceLanguage: sourceLanguage)
            round?.initialLevels = initialLevels
            previewRound = nil
        } else {
            previewRound = updated
        }
    }

    private func answer(_ entry: DictionaryEntry, presentationID: UUID, right: Bool) {
        guard previewRound == nil, revealed, var updatedRound = round else { return }
        closeAudio()
        guard entry.isReviewEligible else {
            skipCurrent(id: entry.id, presentationID: presentationID)
            return
        }
        let previousRound = updatedRound
        let previousLevel = entry.learningLevel
        let previousDate = entry.levelChangedAt
        do {
            let accepted = try LearningAnswerTransaction.apply(
                entry: entry, round: &updatedRound,
                expectedEntryID: entry.id, presentationID: presentationID,
                right: right, save: { try context.save() }
            )
            guard accepted else { return }
            ListeningMisses.remove(entry.id)
            pendingUndo = LearningAnswerUndo(entryID: entry.id, previousLevel: previousLevel,
                savedLevel: entry.learningLevel, previousRound: previousRound,
                answeredRound: updatedRound, expiresAt: .now.addingTimeInterval(3),
                previousLevelChangedAt: previousDate, savedLevelChangedAt: entry.levelChangedAt, right: right)
            round = updatedRound
            LearningRoundCheckpoint.save(updatedRound)
            revealed = false
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func undoAnswer() {
        guard let undo = pendingUndo, var restored = round,
              let entry = allEntries.first(where: { $0.id == undo.entryID }) else {
            pendingUndo = nil
            return
        }
        do {
            guard try undo.restore(entry: entry, round: &restored,
                                   save: { try context.save() }) else {
                pendingUndo = nil
                return
            }
            closeAudio()
            contextual.cancelCurrentRequest()
            round = restored
            LearningRoundCheckpoint.save(restored)
            revealed = true
            pendingUndo = nil
        } catch { errorMessage = error.localizedDescription }
    }

    private func skipCurrent(id: UUID, presentationID: UUID) {
        guard var updated = round else { return }
        closeAudio()
        guard updated.skip(entryID: id, presentationID: presentationID) else { return }
        pendingUndo = nil
        round = updated
        LearningRoundCheckpoint.save(updated)
        revealed = false
    }

    private func toggleAudio(_ source: PhraseAudioSource) {
        if openedAudioIdentity == source.identity {
            playback.toggle()
        } else {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound,
                          range: source.identity.range)
            playback.mediaTitle = source.itemTitle
            playback.mediaSubtitle = AppLanguage.text("Phrase audio")
            openedAudioIdentity = source.identity
            playback.play()
        }
    }

    private func closeAudio() {
        playback.close()
        openedAudioIdentity = nil
    }

    private func closeAndDismiss() {
        closeAudio()
        dismiss()
    }

    private func highlightedContext(_ text: String, entry: DictionaryEntry) -> AttributedString {
        var result = AttributedString(text)
        result.foregroundColor = Theme.readingText
        guard let location = entry.contextSelectionLocation,
              let length = entry.contextSelectionLength,
              let stringRange = Range(NSRange(location: location, length: length), in: text),
              let range = Range(stringRange, in: result) else { return result }
        result[range].underlineStyle = Text.LineStyle(pattern: .solid, color: Theme.accent)
        result[range].foregroundColor = Theme.textPrimary
        return result
    }

    private func saveTranslation(_ entry: DictionaryEntry, value: String) throws {
        let value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        let previousText = entry.translationText
        let previousOrigin = entry.translationOrigin
        let previousRevision = entry.translationRevision
        let previousUpdatedAt = entry.translationUpdatedAt
        let previousStatus = entry.translationStatus
        translationCoordinator.cancel(entry.id)
        entry.translationText = value
        entry.translationOrigin = .manual
        entry.translationRevision += 1
        entry.translationUpdatedAt = .now
        entry.translationStatus = .ready
        do {
            try context.save()
        } catch {
            entry.translationText = previousText
            entry.translationOrigin = previousOrigin
            entry.translationRevision = previousRevision
            entry.translationUpdatedAt = previousUpdatedAt
            entry.translationStatus = previousStatus
            throw error
        }
    }
}

/// Own presentation here so opening the editor does not invalidate the practice card.
private struct LearningTranslationEditButton: View {
    let entry: DictionaryEntry
    let beforeEditing: () -> Void
    let save: (String) throws -> Void
    @State private var isPresented = false

    var body: some View {
        Button {
            beforeEditing()
            isPresented = true
        } label: {
            Image(systemName: "pencil")
                .font(.title2.weight(.medium))
                .frame(width: 48, height: 48)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("Edit translation")
        .accessibilityIdentifier("learn.edit")
        .sheet(isPresented: $isPresented) {
            LearningTranslationEditor(original: entry.text, translation: entry.translationText ?? "", save: save)
        }
    }
}

/// Keep keystrokes local: the card resolves audio/transcript data when its body updates.
private struct LearningTranslationEditor: View {
    @Environment(\.dismiss) private var dismiss
    let original: String
    let save: (String) throws -> Void
    @State private var draft: String
    @State private var errorMessage: String?

    init(original: String, translation: String, save: @escaping (String) throws -> Void) {
        self.original = original
        self.save = save
        _draft = State(initialValue: translation)
    }

    var body: some View {
        NavigationStack {
            Form { Group {
                Section("Original") { Text(original) }
                Section("Russian translation") {
                    TextEditor(text: $draft)
                        .frame(minHeight: 120)
                        .accessibilityIdentifier("learn.translation-editor")
                }
            }.themeRows() }
            .navigationTitle("Edit translation")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        do {
                            try save(draft)
                            dismiss()
                        } catch { errorMessage = error.localizedDescription }
                    }
                    .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .alert("Could not save progress", isPresented: Binding(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) { Button("OK") {} } message: { Text(AppLanguage.text(errorMessage ?? "")) }
        }
        .presentationDetents([.medium, .large])
    }
}

/// The training swipe hint is shown on the first few revealed cards only.
enum LearningSwipeHint {
    static let shownCountKey = "learning.swipe-hint.shown-count"
    static let limit = 3
}

private extension View {
    /// Actions pinned above the bottom safe area, in the thumb zone.
    func bottomActionBar() -> some View {
        frame(maxWidth: .infinity)
            .padding(16)
            .nativeFloatingSurface()
            .padding(.horizontal, 16)
            .padding(.bottom, 8)
    }
}
