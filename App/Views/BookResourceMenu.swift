import SwiftUI

struct BookResourceMenu: View {
    let item: LearningItem
    var beforeUpdate: () -> Void = {}
    var onUpdatePhraseAudio: (() -> Void)? = nil
    var isUpdatingPhraseAudio = false
    var showsReadingControls = true
    /// Only a reader has the controls that the tutorial points at.
    var showTutorial: (() -> Void)? = nil
    @AppStorage("reader.highlight-new-words") private var highlightsNewWords = true
    @AppStorage("reader.text-layout") private var textLayout = ReaderTextLayout.pages.rawValue
    @State private var action: BookResourceAction?
    /// Own files come with Premium; what they were wanted for opens after a purchase.
    @State private var limit: LibraryLimit?
    @State private var wanted: BookResourceAction?
    @State private var showingFiles = false
    /// Presents the update wizard in place of this menu's own sheet. A `List` row re-identifies the sheet
    /// content it presents on every presentation change (the sheet's own appearance, a confirmation dialog),
    /// which resets the wizard's state, so the shelf presents the wizard from the list itself.
    var present: ((BookResourceAction) -> Void)? = nil

    /// Opens the reader of the updated book. A reader has nothing to do: closing the wizard shows it, with the new files.
    var openReader: () -> Void = {}

    private struct Shown: Equatable {
        let hasText: Bool
        let hasAudio: Bool
        let synchronizes: Bool
        let hasSubtitles: Bool
        let updatesPhraseAudio: Bool
        let isUpdatingPhraseAudio: Bool
        let textLayout: String
        let highlightsNewWords: Bool
    }

    var body: some View {
        StableMenu(shown: Shown(hasText: item.hasText, hasAudio: item.hasAudio, synchronizes: item.hasAudio && item.mediaKind != "video",
                                hasSubtitles: item.tracks.contains { $0.subtitleFilename != nil },
                                updatesPhraseAudio: onUpdatePhraseAudio != nil, isUpdatingPhraseAudio: isUpdatingPhraseAudio,
                                textLayout: textLayout, highlightsNewWords: highlightsNewWords)) { shown in
            if shown.hasText && showsReadingControls {
                Picker("Text layout", selection: $textLayout) {
                    ForEach(ReaderTextLayout.allCases, id: \.rawValue) { layout in
                        Text(AppLanguage.text(layout.title)).tag(layout.rawValue)
                            .accessibilityIdentifier("reader.layout.\(layout.rawValue)")
                    }
                }
                Toggle("New words", isOn: $highlightsNewWords)
                    .accessibilityIdentifier("reader.new-words")
                Divider()
            }
            Button(AppLanguage.text(shown.hasText ? "Replace text" : "Add text"), systemImage: "doc.text") { open(.text) }
            Button(AppLanguage.text(shown.hasAudio ? "Replace audio" : "Add audio"), systemImage: "headphones") { open(.audio) }
            if shown.synchronizes {
                Button(AppLanguage.text(shown.hasSubtitles ? "Update synchronization" : "Add synchronization"),
                       systemImage: "text.line.first.and.arrowtriangle.forward") { open(.synchronization) }
            }
            if let onUpdatePhraseAudio {
                Button("Update phrase audio", systemImage: "waveform.badge.plus", action: onUpdatePhraseAudio)
                    .disabled(shown.isUpdatingPhraseAudio)
                    .accessibilityIdentifier("reader.update-phrase-audio")
            }
            Button("Book files", systemImage: "folder") { showingFiles = true }
            if let showTutorial {
                Divider()
                Button("Show tutorial", systemImage: "lightbulb", action: showTutorial)
                    .accessibilityIdentifier("reader.show-tutorial")
            }
        } title: {
            Image(systemName: "ellipsis").rotationEffect(.degrees(90)).frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("Book actions")
        .accessibilityIdentifier("book.resources")
        .sheet(item: $action) {
            BookImportView(item: item, action: $0).environment(\.openImportedBook) { _ in action = nil; openReader() }
        }
        .premiumOfferSheet($limit) { action = wanted }
        .sheet(isPresented: $showingFiles) { BookFilesView(item: item) }
    }

    private func open(_ value: BookResourceAction) {
        beforeUpdate()
        if let present { present(value); return }
        Task {
            if let stop = await PersonalBookGate.live.knownObstacle() { wanted = value; limit = stop } else { action = value }
        }
    }
}

/// A book and the resource to update on it, for a wizard presented away from the row that asked.
struct BookResourceRequest: Identifiable {
    let item: LearningItem
    let action: BookResourceAction
    var id: String { "\(item.id):\(action.rawValue)" }
}

private struct BookFilesView: View {
    let item: LearningItem
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            List {
                Section(item.title) {
                    Text(AppLanguage.text(item.resourceStatus))
                    Text(AppLanguage.format("Language: %@", SourceLanguage.name(for: item.sourceLanguageCode)))
                    LabeledContent("Book text", value: item.transcriptFilename.isEmpty ? AppLanguage.text("Not added") : URL(fileURLWithPath: item.transcriptFilename).lastPathComponent)
                }
                if !item.mediaFilename.isEmpty { Section("Media") { Text(URL(fileURLWithPath: item.mediaFilename).lastPathComponent) } }
                ForEach(item.tracks) { track in
                    Section(track.title) {
                        Text(AppLanguage.format("Audio: %@", URL(fileURLWithPath: track.mediaFilename).lastPathComponent))
                        Text(AppLanguage.text(track.subtitleFilename == nil ? "Without synchronization" : track.alignmentStatus == .reviewRequired ? "Synchronization needs review" : "Synchronized"))
                        Text(AppLanguage.text(track.wordTimingsFilename == nil ? "No word timings" : "Word timings included"))
                    }
                }
            }
            .navigationTitle("Book files")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}
