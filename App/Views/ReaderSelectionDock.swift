import SwiftData
import SwiftUI
import Translation

/// A word-aligned selection in the displayed document's UTF-16 offsets.
struct ReaderTextSelection: Equatable {
    let text: String
    let range: NSRange
    let segment: Int?
    let context: SelectionContext?
    /// The sentence around the selection, with its automatic translation when one is saved.
    var sentence: ReaderSentence? = nil
}

struct ReaderSentence: Equatable {
    let text: String
    let range: NSRange
    let segment: Int?
    let context: SelectionContext?
    let translation: String?

    var selection: ReaderTextSelection {
        ReaderTextSelection(text: text, range: range, segment: segment, context: context)
    }

    /// Questions go to the server with the sentence; an oversized one cannot be asked about.
    var canAsk: Bool { text.utf16.count <= SentenceQuestionInput.maximumSentenceUTF16 }
}

/// A sentence the reader wants to ask about, with the phrase they had selected in it.
struct SentenceQuestionRequest: Identifiable {
    let id = UUID()
    let sentence: ReaderSentence
    /// `nil` when the selection is the whole sentence.
    let selectedText: String?
    let preview: SelectionTranslationPreview
}

/// Selection state shared by the transcript (which selects) and the dock
/// (which acts). Selecting never opens anything; only a dock button acts.
@MainActor @Observable final class ReaderSelectionModel {
    struct Toast: Identifiable {
        let id = UUID()
        let coordinator: SelectionTranslationCoordinator?
        let message: String?
    }

    private(set) var selection: ReaderTextSelection?
    /// Incremented to tell the text views to drop their selection.
    private(set) var clearGeneration = 0
    var sheetPreview: SelectionTranslationPreview?
    var question: SentenceQuestionRequest?
    var toast: Toast?
    var showsTranslationSettings = false
    var translationCache = SelectionTranslationCache()

    func update(_ selection: ReaderTextSelection?) {
        // A new selection supersedes the previous "Added · Undo" toast.
        if selection != nil { toast = nil }
        self.selection = selection
    }

    func clear() {
        selection = nil
        clearGeneration += 1
    }

    func reset() {
        clear()
        sheetPreview = nil
        question = nil
        translationCache = SelectionTranslationCache()
    }
}

extension View {
    /// Hosts the selection dock over this view's bottom edge (the player bar, so
    /// the paused player and the actions share one place in the thumb zone), the
    /// "Added" toast above it, and the translation sheet.
    func readerSelectionDock(_ model: ReaderSelectionModel,
                             makePreview: @escaping (ReaderTextSelection) -> SelectionTranslationPreview?) -> some View {
        modifier(ReaderSelectionDockModifier(model: model, makePreview: makePreview))
    }
}

private struct ReaderSelectionDockModifier: ViewModifier {
    @Bindable var model: ReaderSelectionModel
    let makePreview: (ReaderTextSelection) -> SelectionTranslationPreview?

    func body(content: Content) -> some View {
        content
            // The paused player under the dock is not reachable while it is covered.
            .accessibilityHidden(model.selection != nil)
            .overlay(alignment: .bottom) {
                if let selection = model.selection {
                    // As tall as it needs: the player underneath only marks the edge to stand on.
                    ReaderSelectionDock(model: model, selection: selection, makePreview: makePreview)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .overlay(alignment: .top) {
                // Sits above the player, so playback stays usable while it shows.
                VStack(spacing: 0) {
                    if model.selection == nil, let toast = model.toast {
                        ReaderDictionaryToast(model: model, toast: toast)
                            .padding(.horizontal, 16)
                            .transition(.opacity)
                    }
                }
                .alignmentGuide(.top) { $0[.bottom] + 8 }
            }
            .animation(.snappy(duration: 0.2), value: model.selection == nil)
            .sheet(item: $model.sheetPreview) {
                SelectionTranslationView(coordinator: model.translationCache.coordinator(for: $0))
            }
            .sheet(item: $model.question) { SentenceQuestionView(request: $0, model: model) }
            .sheet(isPresented: $model.showsTranslationSettings) {
                NavigationStack {
                    TranslationHelpView()
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Close") { model.showsTranslationSettings = false }
                            }
                        }
                }
            }
    }
}

private struct ReaderSelectionDock: View {
    @Environment(\.modelContext) private var context
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(DictionaryTranslationCoordinator.self) private var translator
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Query private var sourceItems: [LearningItem]
    let model: ReaderSelectionModel
    let selection: ReaderTextSelection
    let makePreview: (ReaderTextSelection) -> SelectionTranslationPreview?
    @State private var preview: SelectionTranslationPreview?
    @State private var quickTranslation: String?
    @State private var inDictionary = false
    @State private var audio: PhraseAudioSource?
    @State private var playback = PlaybackController()
    @State private var openedAudio: PhraseAudioSource.Identity?
    @State private var onDevice = OnDeviceQuickTranslation()
    /// As in the player it covers: any larger, five actions would take the page away from the text.
    private static let largestControl = DynamicTypeSize.accessibility1

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if lowScreen {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .top, spacing: 8) {
                        texts.frame(minWidth: 220, idealWidth: 220, maxWidth: .infinity, alignment: .leading)
                        addButton.fixedSize()
                        closeButton
                    }
                    header
                }
                .dynamicTypeSize(...Self.largestControl)
            } else { header }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { translationActions; sentenceActions; copyAction }
                // Two rows: what the selection does, then what its sentence does.
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) { translationActions }
                    HStack(spacing: 8) { sentenceActions; copyAction }
                }
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) { translationActions }
                    sentenceActions
                    copyAction
                }
            }
            .dynamicTypeSize(...Self.largestControl)
        }
        .padding(.horizontal, 14)
        .padding(.top, 8)
        .padding(.bottom, 12)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
        .overlay(RoundedRectangle(cornerRadius: NativeDesign.cornerRadius).stroke(Theme.divider))
        .shadow(color: .black.opacity(0.25), radius: 12, y: 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.selection.dock")
        .task(id: selection) { await prepare() }
        .translationTask(onDevice.configuration, action: onDevice.perform(session:))
        .onChange(of: onDevice.result) { _, value in
            if let value, onDevice.text == selection.text, !inDictionary { quickTranslation = value }
        }
        .onDisappear { stopAudio() }
    }

    /// A phone on its side with large text: the words too keep to the size of the controls, and the main action stands beside
    /// them where it fits, so that the dock leaves the selected line on the screen.
    private var lowScreen: Bool { verticalSizeClass == .compact && dynamicTypeSize.isAccessibilitySize }

    private var header: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 8) {
                texts.frame(maxWidth: .infinity, alignment: .leading)
                closeButton
            }
            addButton
        }
    }

    private var texts: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(selection.text)
                .font(.headline)
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .accessibilityIdentifier("reader.selection.text")
            if let quickTranslation {
                Text(quickTranslation)
                    .font(.subheadline)
                    .foregroundStyle(Theme.readingText)
                    .lineLimit(2)
                    .accessibilityIdentifier("reader.selection.translation")
            } else {
                Text("Tap a neighbouring word or drag a handle to extend.")
                    .font(.caption)
                    .foregroundStyle(Theme.textSecondary)
                    .dynamicTypeSize(...Self.largestControl)
            }
            if let sentence = selection.sentence?.translation, sentence != quickTranslation {
                Text(sentence)
                    .font(.caption)
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(2)
                    .accessibilityIdentifier("reader.selection.sentence-translation")
            }
        }
    }

    private var closeButton: some View {
        Button {
            stopAudio()
            model.clear()
        } label: {
            Image(systemName: "xmark")
                .font(.body.weight(.semibold))
                .frame(width: 44, height: 44)
        }
        .buttonStyle(.plain)
        .foregroundStyle(Theme.textSecondary)
        .accessibilityLabel(Text("Clear selection"))
        .accessibilityIdentifier("reader.selection.close")
        .tourStep(.close)
    }

    private var addButton: some View {
        Button(action: add) {
            Label(AppLanguage.text(inDictionary ? "In Dictionary" : "Add to Dictionary"),
                  systemImage: inDictionary ? "checkmark.circle.fill" : "text.badge.plus")
                .font(.body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .frame(maxWidth: .infinity, minHeight: 36)
                .dynamicTypeSize(...Self.largestControl)
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.capsule)
        .disabled(inDictionary || preview == nil)
        .accessibilityIdentifier("reader.selection.add")
        .tourStep(.add)
    }

    @ViewBuilder private var translationActions: some View {
        Button(action: explain) {
            Label("Explain", systemImage: "text.magnifyingglass").lineLimit(1)
        }
        .nativeSecondaryAction()
        .disabled(preview == nil)
        .accessibilityHint(Text("Translate in Context"))
        .accessibilityIdentifier("reader.selection.explain")
            .tourStep(.explain)
        if let audio {
            Button { toggleAudio(audio) } label: {
                Label(AppLanguage.text(playback.isPlaying ? "Pause" : "Listen"),
                      systemImage: playback.isPlaying ? "pause.fill" : "speaker.wave.2").lineLimit(1)
            }
            .nativeSecondaryAction()
            .accessibilityIdentifier("reader.selection.listen")
            .tourStep(.listen)
        }
    }

    @ViewBuilder private var sentenceActions: some View {
        if let sentence = selection.sentence, sentence.translation != nil {
            Button { openSentence(sentence) } label: {
                Label("Sentence", systemImage: "text.quote").lineLimit(1)
            }
            .nativeSecondaryAction()
            .accessibilityLabel(Text("Sentence translation"))
            .accessibilityIdentifier("reader.selection.sentence")
            .tourStep(.sentence)
        }
        if let sentence = selection.sentence, sentence.canAsk {
            Button { ask(sentence) } label: {
                Label("Ask", systemImage: "questionmark.bubble").lineLimit(1)
            }
            .nativeSecondaryAction()
            .disabled(preview == nil)
            .accessibilityLabel(Text("Ask about the sentence"))
            .accessibilityIdentifier("reader.selection.ask")
        }
    }

    private var copyAction: some View {
        Button {
            UIPasteboard.general.string = selection.text
        } label: {
            Image(systemName: "doc.on.doc").frame(minWidth: 28)
        }
        .nativeSecondaryAction()
        .accessibilityLabel(Text("Copy"))
        .accessibilityIdentifier("reader.selection.copy")
            .tourStep(.copy)
    }

    /// Everything here is local and free: an existing dictionary entry, then
    /// on-device Apple Translation when its languages are already installed.
    /// The paid contextual service is only called by an explicit action.
    private func prepare() async {
        stopAudio()
        let next = makePreview(selection)
        preview = next
        quickTranslation = nil
        inDictionary = false
        audio = nil
        guard let next else { return }
        let text = DictionaryEntry.normalized(next.selectedText)
        let language = next.sourceLanguageCode
        var descriptor = FetchDescriptor<DictionaryEntry>(predicate: #Predicate {
            $0.text == text && $0.sourceLanguageCode == language
        })
        descriptor.fetchLimit = 1
        if let entry = try? context.fetch(descriptor).first {
            inDictionary = true
            quickTranslation = entry.hasTranslation ? entry.translationText : nil
        }
        let request = PhraseAudioRequest(preview: next, items: sourceItems)
        let resolved = await Task.detached(priority: .userInitiated) { request.resolve() }.value
        guard !Task.isCancelled else { return }
        audio = resolved
        guard !inDictionary else { return }
        try? await Task.sleep(for: .milliseconds(250))
        guard !Task.isCancelled else { return }
        let source = Locale.Language(identifier: next.sourceLanguageCode)
        let target = Locale.Language(identifier: next.targetLanguageCode)
        guard await LanguageAvailability().status(from: source, to: target) == .installed,
              !Task.isCancelled else { return }
        onDevice.request(selection.text, source: next.sourceLanguageCode, target: next.targetLanguageCode)
    }

    private func add() {
        guard let preview else { return }
        stopAudio()
        let coordinator = model.translationCache.coordinator(for: preview)
        coordinator.saveToDictionary(context: context, service: contextAnalysisService, translator: translator)
        if coordinator.savedEntryID != nil {
            model.toast = .init(coordinator: coordinator, message: nil)
            model.clear()
        } else {
            model.toast = .init(coordinator: nil, message: coordinator.errorMessage
                ?? ContextAnalysisError.persistence.userMessage)
        }
    }

    private func explain() {
        guard let preview else { return }
        stopAudio()
        model.sheetPreview = preview
    }

    private func openSentence(_ sentence: ReaderSentence) {
        guard var preview = makePreview(sentence.selection) else { return }
        stopAudio()
        preview.cachedTranslation = sentence.translation
        model.sheetPreview = preview
    }

    private func ask(_ sentence: ReaderSentence) {
        guard var preview = makePreview(sentence.selection) else { return }
        stopAudio()
        preview.cachedTranslation = sentence.translation
        let whole = selection.range == sentence.range
        model.question = SentenceQuestionRequest(sentence: sentence, selectedText: whole ? nil : selection.text, preview: preview)
    }

    private func toggleAudio(_ source: PhraseAudioSource) {
        if openedAudio != source.identity {
            playback.open(url: source.identity.url, position: source.identity.range.lowerBound,
                          range: source.identity.range)
            playback.mediaTitle = source.itemTitle
            playback.mediaSubtitle = AppLanguage.text("Phrase audio")
            openedAudio = source.identity
            playback.play()
        } else {
            playback.toggle()
        }
    }

    private func stopAudio() {
        guard openedAudio != nil else { return }
        playback.close()
        openedAudio = nil
    }
}

/// Apple Translation for the dock, used only when the language pair is
/// already installed, so selecting never triggers a download prompt.
@MainActor @Observable private final class OnDeviceQuickTranslation {
    private(set) var configuration: TranslationSession.Configuration?
    private(set) var text = ""
    private(set) var result: String?

    func request(_ text: String, source: String, target: String) {
        self.text = text
        result = nil
        configuration = TranslationConfiguration.next(previous: configuration, source: source, target: target)
    }

    nonisolated func perform(session: TranslationSession) async {
        let text = await self.text
        guard !text.isEmpty, let response = try? await session.translate(text) else { return }
        let value = response.targetText.trimmingCharacters(in: .whitespacesAndNewlines)
        await finish(text, value)
    }

    private func finish(_ requested: String, _ value: String) {
        guard requested == text, !value.isEmpty else { return }
        result = value
    }
}

private struct ReaderDictionaryToast: View {
    let model: ReaderSelectionModel
    let toast: ReaderSelectionModel.Toast

    private var needsSetup: Bool { toast.coordinator?.failureCode == .missingConfiguration }

    /// Two buttons beside a two-line message leave the text a narrow column; with the setup
    /// hint the buttons go under the text instead.
    var body: some View {
        let layout = needsSetup ? AnyLayout(VStackLayout(alignment: .trailing, spacing: 0)) : AnyLayout(HStackLayout(spacing: 10))
        layout {
            HStack(spacing: 10) {
                Image(systemName: toast.coordinator == nil ? "exclamationmark.triangle" : "checkmark.circle.fill")
                    .foregroundStyle(toast.coordinator == nil ? Theme.Answer.negativeText : Theme.accent)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(AppLanguage.text(toast.message ?? "Added to Dictionary"))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .accessibilityIdentifier("reader.toast.title")
                    if needsSetup {
                        Text("Contextual translation is not set up.")
                            .font(.caption)
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(spacing: 10) {
                if needsSetup {
                    Button("Learn how") {
                        model.toast = nil
                        model.showsTranslationSettings = true
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("reader.toast.settings")
                }
                if let coordinator = toast.coordinator {
                    Button("Undo") {
                        coordinator.undoSave()
                        model.toast = nil
                    }
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("reader.toast.undo")
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(Theme.accent.opacity(0.4)))
        .shadow(color: .black.opacity(0.2), radius: 10, y: 3)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.toast")
        .task(id: toast.id) {
            try? await Task.sleep(for: .seconds(4))
            if needsSetup { try? await Task.sleep(for: .seconds(4)) }
            guard !Task.isCancelled, model.toast?.id == toast.id else { return }
            model.toast = nil
        }
    }
}
