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
    /// The words of the same sentence beside the selection.
    var previousWord: ReaderNeighbour? = nil
    var nextWord: ReaderNeighbour? = nil
}

/// A word the selection can be extended with.
struct ReaderNeighbour: Equatable {
    let text: String
    /// The selection together with this word.
    let extended: NSRange
}

/// A selection the card asks the text views to make.
struct ReaderSelectionRequest: Equatable {
    let generation: Int
    let range: NSRange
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
        let coordinator: SelectionTranslationCoordinator
    }

    private(set) var selection: ReaderTextSelection?
    /// Incremented to tell the text views to drop their selection.
    private(set) var clearGeneration = 0
    private(set) var request: ReaderSelectionRequest?
    var question: SentenceQuestionRequest?
    var toast: Toast?
    var showsTranslationSettings = false
    /// A guest tapped Ask.
    var offersSignIn = false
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

    func extend(with word: ReaderNeighbour) {
        request = .init(generation: (request?.generation ?? 0) + 1, range: word.extended)
    }

    func reset() {
        clear()
        question = nil
        translationCache = SelectionTranslationCache()
    }
}

extension View {
    /// Hosts the selection dock over this view's bottom edge (the player bar, so
    /// the paused player and the actions share one place in the thumb zone), the
    /// "Added" toast above it, and the sheets of its actions.
    func readerSelectionDock(_ model: ReaderSelectionModel,
                             makePreview: @escaping (ReaderTextSelection) -> SelectionTranslationPreview?) -> some View {
        modifier(ReaderSelectionDockModifier(model: model, makePreview: makePreview))
    }
}

private struct ReaderSelectionDockModifier: ViewModifier {
    @Bindable var model: ReaderSelectionModel
    let makePreview: (ReaderTextSelection) -> SelectionTranslationPreview?
    /// Where the card stands, from the top of the window.
    @State private var bottom: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).maxY } action: { bottom = $0 }
            // The paused player under the dock is not reachable while it is covered.
            .accessibilityHidden(model.selection != nil)
            .overlay(alignment: .bottom) {
                if let selection = model.selection {
                    // As tall as it needs: the player underneath only marks the edge to stand on.
                    ReaderSelectionDock(model: model, selection: selection, bottom: bottom, makePreview: makePreview)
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
            .sheet(item: $model.question) { SentenceQuestionView(request: $0, model: model) }
            .sheet(isPresented: $model.offersSignIn) {
                SignInSheet(title: "Sign in to ask about sentences",
                            message: "Questions about grammar, words and meaning are answered for signed-in learners.", namesFreeRequests: true)
            }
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
    @Environment(\.sentenceQuestionService) private var sentenceQuestionService
    @Environment(DictionaryTranslationCoordinator.self) private var translator
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Query private var sourceItems: [LearningItem]
    let model: ReaderSelectionModel
    let selection: ReaderTextSelection
    let bottom: CGFloat
    let makePreview: (ReaderTextSelection) -> SelectionTranslationPreview?
    @State private var preview: SelectionTranslationPreview?
    @State private var quickTranslation: String?
    /// Why there is no translation on the card.
    @State private var missing: MissingTranslation?
    @State private var inDictionary = false
    @State private var textHeight: CGFloat?
    @State private var audio: PhraseAudioSource?
    @State private var playback = PlaybackController()
    @State private var openedAudio: PhraseAudioSource.Identity?
    @State private var onDevice = OnDeviceQuickTranslation()
    /// Set while the card is open upwards with the explanation in context.
    @State private var explanation: SelectionTranslationCoordinator?
    @State private var saveError: String?
    private static let explanationID = "explanation"
    /// As in the player it covers: any larger, five actions would take the page away from the text.
    private static let largestControl = DynamicTypeSize.accessibility1

    /// An iPad is read from farther away: larger text in the middle of the card.
    private let pad = UIDevice.current.userInterfaceIdiom == .pad
    private enum MissingTranslation { case languages, unavailable }

    var body: some View {
        card
            .frame(maxWidth: pad ? 640 : .infinity)
            .fixedSize(horizontal: false, vertical: explanation == nil)
            // Open, the card grows upwards as far as its text needs and stops under the navigation bar.
            .frame(height: explanation == nil ? nil : max(240, bottom - (lowScreen ? 80 : 124)), alignment: .bottom)
            .animation(reduceMotion ? nil : .snappy(duration: 0.3), value: explanation == nil)
            .task(id: selection) { await prepare() }
            .translationTask(onDevice.configuration, action: onDevice.perform(session:))
            .onChange(of: onDevice.result) { _, value in
                if let value, onDevice.text == selection.text, !inDictionary { quickTranslation = value; missing = nil }
            }
            .onChange(of: onDevice.failed) { _, failed in if failed, onDevice.text == selection.text { missing = .unavailable } }
            .onDisappear { stopAudio(); leaveExplanation() }
            .alert("Could not save or play", isPresented: Binding(
                get: { saveError != nil || playback.errorMessage != nil },
                set: { if !$0 { saveError = nil; playback.errorMessage = nil } }
            )) { Button("OK") {} } message: { Text(AppLanguage.text(saveError ?? playback.errorMessage ?? "")) }
    }

    private var card: some View {
        VStack(spacing: pad ? 16 : 10) {
            if lowScreen {
                HStack(alignment: .top, spacing: 8) {
                    texts.frame(maxWidth: .infinity)
                    wordButtons
                    closeButton
                }
                .dynamicTypeSize(...Self.largestControl)
                // One row, with names where they fit: another row would cover the selected line.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        addButton.fixedSize()
                        explainButton.buttonStyle(SelectionActionStyle())
                        sentenceActions.buttonStyle(SelectionActionStyle())
                    }
                    HStack(spacing: 8) {
                        addButton
                        explainButton.buttonStyle(SelectionIconStyle())
                        sentenceActions.buttonStyle(SelectionIconStyle())
                    }
                }
                .dynamicTypeSize(...DynamicTypeSize.xLarge)
            } else {
                topRow
                texts
                explainButton
                    .font(pad ? .title3.weight(.medium) : .body.weight(.medium))
                    .buttonStyle(.plain)
                    .foregroundStyle(Theme.accent)
                    .dynamicTypeSize(...Self.largestControl)
                addButton
                EqualColumns(spacing: 8) { sentenceActions.buttonStyle(SelectionActionStyle()) }
                    .dynamicTypeSize(...Self.largestControl)
            }
        }
        .padding(.horizontal, pad ? 24 : 14)
        .padding(.top, pad ? 12 : 8)
        .padding(.bottom, pad ? 20 : 12)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
        .overlay(RoundedRectangle(cornerRadius: NativeDesign.cornerRadius).stroke(Theme.divider))
        .shadow(color: .black.opacity(0.25), radius: 12, y: 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.selection.dock")
    }

    /// A phone on its side: the card is two rows, so that it leaves the selected line on the screen.
    private var lowScreen: Bool { verticalSizeClass == .compact }

    /// What is done with the phrase itself, and the handle the card is drawn open and closed by.
    private var topRow: some View {
        HStack(spacing: 8) {
            wordButtons
            Spacer(minLength: 0)
            closeButton
        }
        .overlay(alignment: .top) {
            Capsule().fill(Theme.textSecondary.opacity(0.5)).frame(width: 36, height: 5).accessibilityHidden(true)
        }
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 20).onEnded { drag in
            if drag.translation.height < -30, explanation == nil { explain() }
            if drag.translation.height > 30, explanation != nil { leaveExplanation() }
        })
        .dynamicTypeSize(...Self.largestControl)
    }

    /// A phrase without a recording has no Listen.
    @ViewBuilder private var wordButtons: some View {
        if let audio {
            Button { toggleAudio(audio) } label: {
                Label(AppLanguage.text(playback.isPlaying ? "Pause" : "Listen"),
                      systemImage: playback.isPlaying ? "pause.fill" : "speaker.wave.2")
            }
            .buttonStyle(SelectionIconStyle())
            .accessibilityIdentifier("reader.selection.listen")
            .tourStep(.listen)
        }
        Button { UIPasteboard.general.string = selection.text } label: { Label("Copy", systemImage: "doc.on.doc") }
            .buttonStyle(SelectionIconStyle())
            .accessibilityIdentifier("reader.selection.copy")
            .tourStep(.copy)
        if explanation != nil, audio != nil { PlaybackRateMenu(playback: playback) }
    }

    /// Long text scrolls inside the card, so the card leaves the page on the screen.
    private var texts: some View {
        ScrollViewReader { reader in
            ScrollView {
                VStack(spacing: 16) {
                    textLines.multilineTextAlignment(.center).frame(maxWidth: .infinity)
                    if let explanation {
                        ReaderSelectionExplanation(coordinator: explanation, sentenceTranslation: selection.sentence?.translation)
                            .font(.body)
                            .id(Self.explanationID)
                    }
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { textHeight = $0 }
            }
            .onChange(of: explanation == nil) { _, closed in
                // A long phrase fills the open card by itself and would leave the explanation below its edge.
                if !closed, selection.text.count > 160 || lowScreen { reader.scrollTo(Self.explanationID, anchor: .top) }
            }
        }
        .frame(height: explanation == nil ? textHeight.map { min($0, lowScreen ? 80 : pad ? 360 : 220) } : nil)
        .frame(maxHeight: explanation == nil ? nil : textHeight)
        .scrollBounceBehavior(.basedOnSize)
        .scrollIndicatorsFlash(onAppear: true)
    }

    private var translation: String? { explanation?.selectedTranslation ?? quickTranslation }

    private var textLines: some View {
        VStack(spacing: pad ? 10 : 6) {
            phrase
            if let translation {
                Text(translation)
                    .font(pad ? .title2 : .title3)
                    .foregroundStyle(Theme.readingText)
                    .textSelection(.enabled)
                    .accessibilityIdentifier("reader.selection.translation")
            } else if explanation != nil {
                // The explanation below says what is going on.
            } else if let missing {
                Text(AppLanguage.text(missing == .languages
                    ? "To see a quick translation here, download the languages to this device."
                    : "There is no quick translation for this. Explain translates it with its context."))
                    .font(pad ? .body : .subheadline)
                    .foregroundStyle(Theme.textSecondary)
                    .dynamicTypeSize(...Self.largestControl)
                    .accessibilityIdentifier("reader.selection.no-translation")
                if missing == .languages {
                    Button("Download languages", systemImage: "arrow.down.circle", action: downloadLanguages)
                        .font(pad ? .body : .subheadline).frame(minHeight: 44)
                        .dynamicTypeSize(...Self.largestControl)
                        .accessibilityIdentifier("reader.selection.download-languages")
                }
            } else {
                Text("Tap a neighbouring word or drag a handle to extend.")
                    .font(pad ? .body : .subheadline)
                    .foregroundStyle(Theme.textSecondary)
                    .dynamicTypeSize(...Self.largestControl)
            }
            if explanation == nil, let sentence = selection.sentence?.translation, sentence != translation {
                Text(sentence)
                    .font(pad ? .title3 : .callout)
                    .foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("reader.selection.sentence-translation")
            }
        }
    }

    /// The phrase between the words it can be extended with, where all three fit in one line.
    private var phrase: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                neighbour(selection.previousWord, .trailing, "reader.selection.previous-word")
                phraseText.fixedSize()
                neighbour(selection.nextWord, .leading, "reader.selection.next-word")
            }
            phraseText
        }
    }

    private var phraseText: some View {
        Text(selection.text)
            .font(lowScreen ? Theme.serif(.title3) : Theme.phraseSerif(selection.text, prominent: true))
            .foregroundStyle(Theme.textPrimary)
            .accessibilityIdentifier("reader.selection.text")
    }

    @ViewBuilder private func neighbour(_ word: ReaderNeighbour?, _ alignment: Alignment, _ identifier: String) -> some View {
        if let word {
            Button { model.extend(with: word) } label: {
                Text(word.text).font(Theme.serif(pad ? .title3 : .body)).underline(pattern: .dot).fixedSize()
                    .frame(minWidth: 44, minHeight: 44, alignment: alignment)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .foregroundStyle(Theme.textSecondary)
            .accessibilityHint(Text("Add this word to the selection"))
            .accessibilityIdentifier(identifier)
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
                .font(pad ? .title3.weight(.semibold) : .body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .frame(maxWidth: .infinity, minHeight: pad ? 44 : 36)
                .dynamicTypeSize(...Self.largestControl)
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.capsule)
        .disabled(inDictionary || preview == nil)
        .accessibilityIdentifier("reader.selection.add")
        .tourStep(.add)
    }

    private var explainButton: some View {
        Button { if explanation == nil { explain() } else { leaveExplanation() } } label: {
            Label(AppLanguage.text(explanation == nil ? "Explain in context" : "Hide the breakdown"),
                  systemImage: explanation != nil ? "chevron.down" : lowScreen ? "text.magnifyingglass" : "chevron.up")
                .frame(minHeight: lowScreen ? nil : 44)
                .contentShape(Rectangle())
        }
        .disabled(preview == nil)
        .accessibilityIdentifier("reader.selection.explain")
        .tourStep(.explain)
    }

    /// A selection outside any sentence has neither, and too long a sentence cannot be asked about.
    @ViewBuilder private var sentenceActions: some View {
        if let sentence = selection.sentence {
            Button { UIPasteboard.general.string = sentence.text } label: { Label("Copy the sentence", systemImage: "text.quote") }
                .accessibilityIdentifier("reader.selection.copy-sentence")
            if sentence.canAsk {
                Button { ask(sentence) } label: { Label("Ask about the sentence", systemImage: "questionmark.bubble") }
                    .disabled(preview == nil)
                    .accessibilityIdentifier("reader.selection.ask")
                    .tourStep(.ask)
            }
        }
    }

    /// Everything here is local and free: an existing dictionary entry, then
    /// on-device Apple Translation when its languages are already installed.
    /// The paid contextual service is only called by an explicit action.
    private func prepare() async {
        stopAudio()
        // Another selection closes the explanation: only the learner asks for a paid one.
        leaveExplanation()
        let next = makePreview(selection)
        preview = next
        quickTranslation = nil
        missing = nil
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
        let status = await LanguageAvailability().status(from: source, to: target)
        guard !Task.isCancelled else { return }
        switch status {
        case .installed: onDevice.request(selection.text, source: next.sourceLanguageCode, target: next.targetLanguageCode)
        case .supported: missing = .languages
        default: missing = .unavailable
        }
    }

    /// iOS asks about the download when a translation needs languages that are not there.
    private func downloadLanguages() {
        guard let preview else { return }
        onDevice.request(selection.text, source: preview.sourceLanguageCode, target: preview.targetLanguageCode, asked: true)
    }

    private func add() {
        guard let preview else { return }
        stopAudio()
        let coordinator = model.translationCache.coordinator(for: preview)
        coordinator.saveToDictionary(context: context, service: contextAnalysisService, translator: translator)
        guard coordinator.savedEntryID != nil else {
            saveError = coordinator.errorMessage ?? ContextAnalysisError.persistence.userMessage
            coordinator.errorMessage = nil
            return
        }
        // The explanation being read stays open; the button says that the phrase is saved.
        if explanation != nil { inDictionary = true; return }
        model.toast = .init(coordinator: coordinator)
        model.clear()
    }

    private func explain() {
        guard let preview else { return }
        let coordinator = model.translationCache.coordinator(for: preview)
        explanation = coordinator
        coordinator.start(service: contextAnalysisService, context: context)
    }

    /// A request under way goes on, since it is paid for; a failed one is made again the next time.
    private func leaveExplanation() {
        if case .failed = explanation?.status { explanation?.dismiss() }
        explanation = nil
    }

    private func ask(_ sentence: ReaderSentence) {
        guard var preview = makePreview(sentence.selection) else { return }
        stopAudio()
        guard !sentenceQuestionService.needsSignIn else { model.offersSignIn = true; return }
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

/// A round button with a symbol alone; its name is for VoiceOver.
private struct SelectionIconStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.labelStyle(.iconOnly)
            .font(.body.weight(.medium)).foregroundStyle(Theme.accent)
            .frame(width: 44, height: 44)
            .background(Theme.accent.opacity(configuration.isPressed ? 0.25 : 0.12), in: Circle())
            .contentShape(Circle())
    }
}

/// The symbol stands over its name, so equal cells hold names of any length.
private struct SelectionActionStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .labelStyle(SelectionActionLabel(beside: verticalSizeClass == .compact))
            .foregroundStyle(Theme.accent)
            .padding(.horizontal, 6).padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 44, maxHeight: .infinity)
            .background(Theme.accent.opacity(configuration.isPressed ? 0.25 : 0.12), in: RoundedRectangle(cornerRadius: 12))
            .contentShape(RoundedRectangle(cornerRadius: 12))
            .opacity(isEnabled ? 1 : 0.4)
    }
}

private struct SelectionActionLabel: LabelStyle {
    /// A phone on its side is low and wide.
    let beside: Bool
    private let pad = UIDevice.current.userInterfaceIdiom == .pad

    init(beside: Bool) { self.beside = beside }

    func makeBody(configuration: Configuration) -> some View {
        let layout = beside ? AnyLayout(HStackLayout(spacing: 6)) : AnyLayout(VStackLayout(spacing: 4))
        layout {
            configuration.icon.font(pad ? .title3.weight(.medium) : .body.weight(.medium)).frame(minHeight: 22)
            configuration.title.font(pad ? .body.weight(.medium) : .caption.weight(.medium)).lineLimit(1)
        }
    }
}

/// Cells of one size in as few rows as the widest of them allows, and as even as possible: five that do not fit in one row
/// stand three and two, not four and one.
struct EqualColumns: Layout {
    var spacing: CGFloat = 8

    static func columns(count: Int, cellWidth: CGFloat, spacing: CGFloat, width: CGFloat) -> Int {
        guard count > 1 else { return 1 }
        let fitting = Int(((width + spacing) / (cellWidth + spacing)).rounded(.down))
        let rows = (count + min(max(fitting, 1), count) - 1) / min(max(fitting, 1), count)
        return (count + rows - 1) / rows
    }

    private func cell(_ subviews: Subviews) -> CGSize {
        subviews.map { $0.sizeThatFits(.unspecified) }.reduce(.zero) { .init(width: max($0.width, $1.width), height: max($0.height, $1.height)) }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard !subviews.isEmpty else { return .zero }
        let cell = cell(subviews), all = CGFloat(subviews.count)
        let width = proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? cell.width * all + spacing * (all - 1)
        let columns = Self.columns(count: subviews.count, cellWidth: cell.width, spacing: spacing, width: width)
        let rows = CGFloat((subviews.count + columns - 1) / columns)
        return .init(width: width, height: cell.height * rows + spacing * (rows - 1))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard !subviews.isEmpty else { return }
        let cell = cell(subviews)
        let columns = Self.columns(count: subviews.count, cellWidth: cell.width, spacing: spacing, width: bounds.width)
        let width = (bounds.width - spacing * CGFloat(columns - 1)) / CGFloat(columns)
        for (index, subview) in subviews.enumerated() {
            subview.place(at: .init(x: bounds.minX + CGFloat(index % columns) * (width + spacing),
                                    y: bounds.minY + CGFloat(index / columns) * (cell.height + spacing)),
                          proposal: .init(width: width, height: cell.height))
        }
    }
}

/// Apple Translation for the dock, used only when the language pair is
/// already installed or the learner asked to download it, so selecting never triggers the prompt.
@MainActor @Observable private final class OnDeviceQuickTranslation {
    private(set) var configuration: TranslationSession.Configuration?
    private(set) var text = ""
    private(set) var result: String?
    /// The languages are there and the phrase was not translated.
    private(set) var failed = false
    private var asked = false

    func request(_ text: String, source: String, target: String, asked: Bool = false) {
        self.text = text
        self.asked = asked
        result = nil
        failed = false
        configuration = TranslationConfiguration.next(previous: configuration, source: source, target: target)
    }

    nonisolated func perform(session: TranslationSession) async {
        let text = await self.text
        guard !text.isEmpty else { return }
        guard let response = try? await session.translate(text) else { await fail(text); return }
        let value = response.targetText.trimmingCharacters(in: .whitespacesAndNewlines)
        await finish(text, value)
    }

    private func fail(_ requested: String) {
        // A download the learner put off keeps its button.
        if requested == text, !asked, !Task.isCancelled { failed = true }
    }

    private func finish(_ requested: String, _ value: String) {
        guard requested == text, !value.isEmpty else { return }
        result = value
    }
}

private struct ReaderDictionaryToast: View {
    let model: ReaderSelectionModel
    let toast: ReaderSelectionModel.Toast

    private var needsSetup: Bool { toast.coordinator.failureCode?.needsSetup == true }

    /// Two buttons beside a two-line message leave the text a narrow column; with the setup
    /// hint the buttons go under the text instead.
    var body: some View {
        let layout = needsSetup ? AnyLayout(VStackLayout(alignment: .trailing, spacing: 0)) : AnyLayout(HStackLayout(spacing: 10))
        layout {
            HStack(spacing: 10) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(Theme.accent)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(AppLanguage.text("Added to Dictionary"))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .accessibilityIdentifier("reader.toast.title")
                    if needsSetup {
                        Text(AppLanguage.text(toast.coordinator.failureCode?.userMessage ?? ""))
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
                Button("Undo") {
                    toast.coordinator.undoSave()
                    model.toast = nil
                }
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)
                .accessibilityIdentifier("reader.toast.undo")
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
