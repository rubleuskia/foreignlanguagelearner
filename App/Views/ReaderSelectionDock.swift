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
            .sheet(isPresented: $model.offersSignIn) {
                SignInSheet(title: "Sign in to ask about sentences",
                            message: "Questions about grammar, words and meaning are answered for signed-in learners. The first 100 requests are free.")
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
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Query private var sourceItems: [LearningItem]
    let model: ReaderSelectionModel
    let selection: ReaderTextSelection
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
    /// As in the player it covers: any larger, five actions would take the page away from the text.
    private static let largestControl = DynamicTypeSize.accessibility1

    /// An iPad is read from farther away: larger text in the middle of the card.
    private let pad = UIDevice.current.userInterfaceIdiom == .pad
    private enum MissingTranslation { case languages, unavailable }

    var body: some View {
        VStack(alignment: .leading, spacing: pad ? 16 : 8) {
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
            // A second row of cells would cover the selected line on a phone on its side.
            EqualColumns(spacing: 8) { actions }
                .dynamicTypeSize(...(lowScreen ? .xLarge : Self.largestControl))
        }
        .padding(.horizontal, pad ? 24 : 14)
        .padding(.top, pad ? 16 : 8)
        .padding(.bottom, pad ? 20 : 12)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
        .overlay(RoundedRectangle(cornerRadius: NativeDesign.cornerRadius).stroke(Theme.divider))
        .shadow(color: .black.opacity(0.25), radius: 12, y: 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.selection.dock")
        .task(id: selection) { await prepare() }
        .translationTask(onDevice.configuration, action: onDevice.perform(session:))
        .onChange(of: onDevice.result) { _, value in
            if let value, onDevice.text == selection.text, !inDictionary { quickTranslation = value; missing = nil }
        }
        .onChange(of: onDevice.failed) { _, failed in if failed, onDevice.text == selection.text { missing = .unavailable } }
        .onDisappear { stopAudio() }
    }

    /// A phone on its side with large text: the words too keep to the size of the controls, and the main action stands beside
    /// them where it fits, so that the dock leaves the selected line on the screen.
    private var lowScreen: Bool { verticalSizeClass == .compact && dynamicTypeSize.isAccessibilitySize }

    private var header: some View {
        VStack(alignment: .leading, spacing: pad ? 16 : 8) {
            if pad {
                texts.padding(.horizontal, 52).overlay(alignment: .topTrailing) { closeButton }
            } else {
                HStack(alignment: .top, spacing: 8) {
                    texts.frame(maxWidth: .infinity, alignment: .leading)
                    closeButton
                }
            }
            addButton
        }
    }

    /// A long sentence is shown whole: past the limit it scrolls inside the card, so the card leaves the page on the screen.
    private var texts: some View {
        ScrollView {
            textLines
                .multilineTextAlignment(pad ? .center : .leading)
                .frame(maxWidth: .infinity, alignment: pad ? .center : .leading)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { textHeight = $0 }
        }
        .frame(height: textHeight.map { min($0, verticalSizeClass == .compact ? 96 : pad ? 360 : 220) })
        .scrollBounceBehavior(.basedOnSize)
        .scrollIndicatorsFlash(onAppear: true)
    }

    private var textLines: some View {
        VStack(alignment: pad ? .center : .leading, spacing: pad ? 10 : 4) {
            Text(selection.text)
                .font(pad ? Theme.serif(.title) : .headline)
                .foregroundStyle(Theme.textPrimary)
                .accessibilityIdentifier("reader.selection.text")
            if let quickTranslation {
                Text(quickTranslation)
                    .font(pad ? .title2 : .title3)
                    .foregroundStyle(Theme.readingText)
                    .accessibilityIdentifier("reader.selection.translation")
            } else if let missing {
                Text(AppLanguage.text(missing == .languages
                    ? "To see a quick translation here, download the languages to this device."
                    : "There is no quick translation for this. Explain translates it with its context."))
                    .font(pad ? .body : .caption)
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
                    .font(pad ? .body : .caption)
                    .foregroundStyle(Theme.textSecondary)
                    .dynamicTypeSize(...Self.largestControl)
            }
            if let sentence = selection.sentence?.translation, sentence != quickTranslation {
                Text(sentence)
                    .font(pad ? .title3 : .callout)
                    .foregroundStyle(Theme.textSecondary)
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

    /// Which actions there are depends on the phrase: one without a recording has no Listen, one without a sentence no Ask.
    @ViewBuilder private var actions: some View {
        Button(action: explain) { Label("Explain", systemImage: "text.magnifyingglass") }
            .buttonStyle(SelectionActionStyle())
            .disabled(preview == nil)
            .accessibilityHint(Text("Translate in Context"))
            .accessibilityIdentifier("reader.selection.explain")
            .tourStep(.explain)
        if let audio {
            Button { toggleAudio(audio) } label: {
                Label(AppLanguage.text(playback.isPlaying ? "Pause" : "Listen"),
                      systemImage: playback.isPlaying ? "pause.fill" : "speaker.wave.2")
            }
            .buttonStyle(SelectionActionStyle())
            .accessibilityIdentifier("reader.selection.listen")
            .tourStep(.listen)
        }
        if let sentence = selection.sentence, sentence.translation != nil {
            Button { openSentence(sentence) } label: { Label("Sentence", systemImage: "text.quote") }
                .buttonStyle(SelectionActionStyle())
                .accessibilityLabel(Text("Sentence translation"))
                .accessibilityIdentifier("reader.selection.sentence")
                .tourStep(.sentence)
        }
        if let sentence = selection.sentence, sentence.canAsk {
            Button { ask(sentence) } label: { Label("Ask", systemImage: "questionmark.bubble") }
                .buttonStyle(SelectionActionStyle())
                .disabled(preview == nil)
                .accessibilityLabel(Text("Ask about the sentence"))
                .accessibilityIdentifier("reader.selection.ask")
        }
        Button { UIPasteboard.general.string = selection.text } label: { Label("Copy", systemImage: "doc.on.doc") }
            .buttonStyle(SelectionActionStyle())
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

    private var needsSetup: Bool { toast.coordinator?.failureCode?.needsSetup == true }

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
                        Text(AppLanguage.text(toast.coordinator?.failureCode?.userMessage ?? ""))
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
