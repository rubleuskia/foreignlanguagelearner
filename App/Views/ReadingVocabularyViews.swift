import SwiftUI
import SwiftData

/// Keep confirmation state on the menu itself: transient menu rows cannot
/// present an alert reliably after the system dismisses the menu.
struct ReadingActionsMenu: View {
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    let item: LearningItem
    let chapterScope: ReadingScope?
    @State private var proposal: ReadingCompletionProposal?
    @State private var selectedScope: ReadingScope = .book
    @State private var working = false
    @State private var error: String?

    private var isBook: Bool { selectedScope == .book }

    private struct Shown: Equatable {
        /// The chapter the first row marks as read.
        let chapterScope: ReadingScope?
        /// nil where the text has no chapters.
        let chapterCompleted: Bool?
        let bookCompleted: Bool
        let available: Bool
    }

    var body: some View {
        // The place in the book is saved into its chapters every few seconds, so the rows get only what they show.
        StableMenu(shown: Shown(chapterScope: chapterScope,
                                chapterCompleted: chapterScope.map { ReadingVocabularyStore.completed(item, scope: $0) },
                                bookCompleted: ReadingVocabularyStore.completed(item, scope: .book),
                                available: !working && vocabulary.ready)) { shown in
            if let chapterCompleted = shown.chapterCompleted, let chapterScope = shown.chapterScope {
                completionAction(chapterScope, completed: chapterCompleted, available: shown.available)
            }
            completionAction(.book, completed: shown.bookCompleted, available: shown.available)
        } title: {
            Label("Complete", systemImage: "checkmark.circle")
        }
        .accessibilityIdentifier("reader.actions")
        .alert(isBook ? "Mark whole book read?" : "Mark chapter read?",
               isPresented: Binding(get: { proposal != nil }, set: { if !$0 { proposal = nil } }),
               presenting: proposal) { value in
            Button("Cancel", role: .cancel) { proposal = nil }
            Button("Mark read") {
                proposal = nil; working = true
                Task {
                    defer { working = false }
                    do { try await vocabulary.complete(value, context: context) }
                    catch { self.error = error.interfaceText }
                }
            }
            .accessibilityIdentifier("reader.confirm-completion")
        } message: { proposal in
            Text(proposal.hasText
                 ? AppLanguage.format("%d new unique words will become studied. %@This cannot be undone. The source language will be locked.",
                                      proposal.added, isBook ? AppLanguage.text("All chapters will be marked read; full text and available subtitles are included. ") : "")
                 : AppLanguage.text("No text is attached to this selection. Completion will be saved without adding studied words. Adding text later will not mark the new text read. This cannot be undone. The source language will be locked."))
        }
        .alert("Could not mark read", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(AppLanguage.text(error ?? "")) }
    }

    private func completionAction(_ scope: ReadingScope, completed: Bool, available: Bool) -> some View {
        let book = scope == .book
        return Button(AppLanguage.text(completed ? (book ? "Book read" : "Read") : (book ? "Mark whole book read" : "Mark chapter read")),
                      systemImage: completed ? "checkmark.circle.fill" : "circle") {
            selectedScope = scope
            working = true
            Task {
                defer { working = false }
                do { proposal = try await vocabulary.prepare(item: item, scope: scope) }
                catch { self.error = error.interfaceText }
            }
        }
        .disabled(completed || !available)
        .accessibilityIdentifier(book ? "reader.complete-book" : "reader.complete-chapter")
    }
}

struct ReadingVocabularyStatus: View {
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    var body: some View {
        if !vocabulary.ready {
            if let error = vocabulary.errorMessage {
                VStack { Text(AppLanguage.text(error)).foregroundStyle(.red); Button("Retry vocabulary update") { Task { await vocabulary.start(context: context) } } }
            } else { ProgressView("Updating reading vocabulary…") }
        }
    }
}

struct VocabularyStatisticsView: View {
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    let words: Set<String>?
    let language: String
    var error: String? = nil
    var showsBars = false
    @State private var stats: VocabularyStatistics?
    @State private var totalStudied = 0

    private func update() {
        stats = vocabulary.ready ? words.map { vocabulary.statistics($0, language: language) } : nil
        totalStudied = vocabulary.forms(for: language).count
    }

    var body: some View {
        Group {
            if let error { Text(AppLanguage.text(error)).foregroundStyle(Theme.textSecondary) }
            else if vocabulary.ready, let stats, words != nil {
                if showsBars {
                    VStack(alignment: .leading, spacing: 16) {
                        BookStatisticBar(title: "New words", count: stats.new, total: stats.total, color: .blue)
                        BookStatisticBar(title: "Saved phrases", count: 0, total: 0, color: .teal)
                        BookStatisticBar(title: "Studied words", count: stats.known, total: stats.total, color: .white)
                        Text(AppLanguage.format("%d unique words", stats.total)).font(.caption).foregroundStyle(Theme.textSecondary)
                    }
                    .accessibilityIdentifier("vocabulary.statistics")
                } else {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(AppLanguage.format("Unique words: %d · New: %d · Studied: %d", stats.total, stats.new, stats.known))
                            .accessibilityIdentifier("vocabulary.statistics")
                        Text(AppLanguage.format("Studied from read texts (%@): %d", language, totalStudied))
                            .accessibilityIdentifier("vocabulary.total")
                    }
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                }
            } else { ProgressView("Counting words…").font(.caption) }
        }
        .onAppear { update() }
        .onChange(of: words) { _, _ in update() }
        .onChange(of: language) { _, _ in update() }
        .onChange(of: vocabulary.revision) { _, _ in update() }
        .onChange(of: vocabulary.ready) { _, _ in update() }
    }
}

/// Tokenization is tied to document text, not playback ticks or vocabulary revisions.
struct VocabularyTranscriptView: View {
    @AppStorage("reader.font-scale") private var fontScale = 1.0
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.modelContext) private var context
    @Environment(\.contextAnalysisService) private var contextAnalysisService
    @Environment(\.accessibilityDifferentiateWithoutColor) private var differentiateWithoutColor
    let document: TranscriptDocument
    let language: String
    let activeSegment: Int?
    let audioSegment: Int?
    @Binding var following: Bool
    let followGeneration: Int
    let onSelectionBegan: () -> Void
    var onFollowAudio: (() -> Void)? = nil
    /// The place the person left away from the audio; without one a timed text opens at the audio.
    var readingPlace: Int? = nil
    var onReadingPlaceChanged: ((Int) -> Void)? = nil
    var item: LearningItem? = nil
    var sourceScope = "main"
    /// Asked when a page reports itself visible: a text about to be replaced must not have its page translated and paid for.
    var isShown: () -> Bool = { true }
    var autoTranslation: BookAutoTranslationCoordinator? = nil
    let selection: ReaderSelectionModel
    @State private var textIndex: VocabularyTextIndex?
    @State private var indexedText: String?
    @State private var error: String?
    @AppStorage("reader.highlight-new-words") private var enabled = true

    var body: some View {
        VStack(spacing: 0) {
            ReadingVocabularyStatus()
            ReaderLayoutView(reader: TranscriptTextView(document: document, activeSegment: activeSegment, audioSegment: audioSegment, following: $following,
                               followGeneration: followGeneration, onSelectionBegan: onSelectionBegan,
                               fontScale: fontScale,
                               wordStyleRevision: vocabulary.revision,
                               differentiateWithoutColor: differentiateWithoutColor,
                               vocabularyIndex: indexedText == document.text && enabled && vocabulary.ready ? textIndex : nil,
                               knownForms: vocabulary.forms(for: language), wordStyleLanguage: language,
                               readingPlace: readingPlace, onReadingPlaceChanged: onReadingPlaceChanged,
                               translatedSentences: autoTranslation?.translations ?? [],
                               autoTranslation: autoTranslation,
                               onPageVisible: { range, newVisit, lookahead in
                                   if let item, isShown() {
                                       autoTranslation?.pageVisible(range, document: document, item: item, scope: sourceScope,
                                           vocabulary: vocabulary, context: context, service: contextAnalysisService, newVisit: newVisit,
                                           lookahead: lookahead)
                                   }
                               },
                               onSelectionChange: { selection.update($0.map(withSentence)) },
                               selectionClearGeneration: selection.clearGeneration, selectionRequest: selection.request), onFollowAudio: onFollowAudio,
                             followCovered: selection.selection != nil)
                .id(ReaderSourceIdentity(text: document.text, scope: sourceScope, language: language))
        }
        // A selection belongs to one document: chapter, mode and layout changes drop it.
        .onAppear {
            selection.clear()
            selection.sentenceTranslated = { [weak autoTranslation] in autoTranslation?.replaceTranslation(at: $0.range, with: $1) }
        }
        .onDisappear { selection.clear() }
        .onChange(of: document.text) { _, _ in selection.clear() }
        .onChange(of: selection.selection == nil) { _, closed in if closed { autoTranslation?.settleLayout() } }
        .onChange(of: vocabulary.revision) { _, _ in autoTranslation?.refresh() }
        .task(id: document.text) {
            let text = document.text
            if let item {
                autoTranslation?.pageVisible(NSRange(location: 0, length: 0), document: document,
                    item: item, scope: sourceScope, vocabulary: vocabulary, context: context, service: contextAnalysisService)
                if UserDefaults.standard.string(forKey: "reader.text-layout") == ReaderTextLayout.vertical.rawValue {
                    autoTranslation?.leavePages()
                }
            }
            error = nil
            let task = Task.detached(priority: .userInitiated) { try VocabularyTextIndex.load(text: text) }
            do {
                let result = try await withTaskCancellationHandler(operation: { try await task.value }, onCancel: { task.cancel() })
                try Task.checkCancellation()
                textIndex = result; indexedText = text
            } catch is CancellationError { }
            catch { self.error = AppLanguage.format("Could not count words: %@", error.interfaceText) }
        }
    }
}

extension VocabularyTranscriptView {
    /// Attach the surrounding sentence and the words beside the selection, so the dock can offer its saved auto-translation and
    /// questions about it without a tap-to-open gesture competing with tap-to-select.
    private func withSentence(_ value: ReaderTextSelection) -> ReaderTextSelection {
        let sentences = BookSentenceRanges.ranges(in: document)
        // A phrase over two sentences is asked about with both: the server requires the phrase to be in the sentence.
        guard let range = BookSentenceRanges.union(of: sentences, touching: value.range) else { return value }
        var result = value
        let segment = document.ranges.firstIndex { NSIntersectionRange($0, range).length > 0 }
        result.sentence = ReaderSentence(
            text: BookText.inOneLine((document.text as NSString).substring(with: range)), range: range, segment: segment,
            context: SelectionContext.around(range, in: document.text, sentences: sentences),
            translation: autoTranslation?.translation(at: range)?.translation)
        result.previousWord = CrossPageSelection.neighbour(of: value.range, forward: false, within: range, text: document.text, language: language)
        result.nextWord = CrossPageSelection.neighbour(of: value.range, forward: true, within: range, text: document.text, language: language)
        return result
    }
}

private struct ReaderSourceIdentity: Hashable {
    let text: String
    let scope: String
    let language: String
}

struct BookVocabularyBadge: View {
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.modelContext) private var context
    let item: LearningItem

    var body: some View {
        Group {
            if let error = vocabulary.bookErrors[item.id] {
                Button("Could not count words · Retry") {
                    Task { await vocabulary.rebuildLibrary((try? context.fetch(FetchDescriptor<LearningItem>())) ?? []) }
                }
                .buttonStyle(.borderless)
                .accessibilityHint(error)
            } else if let summary = vocabulary.bookSummaries[item.id] {
                HStack(spacing: 4) {
                    WholeWords(item.isBookCompleted
                         ? AppLanguage.format("Words: %d", summary.total)
                         : AppLanguage.format("New words: %d", summary.new))
                    if vocabulary.summariesUpdating { Text("· Updating…") }
                }
                .accessibilityLabel(item.isBookCompleted
                    ? AppLanguage.format("Unique word forms: %d", summary.total)
                    : AppLanguage.format("New unique word forms: %d", summary.new))
            } else {
                Text("Counting words…")
            }
        }
        .font(.caption)
        .foregroundStyle(Theme.textSecondary)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("library.vocabulary.\(item.id)")
    }
}
