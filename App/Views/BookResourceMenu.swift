import SwiftUI

/// "⋮" of a book. The files of an own book can be changed; a book of the catalog has only the tutorial, which needs an open
/// reader, so on the shelf and on its page it has no menu at all.
struct BookResourceMenu: View {
    let item: LearningItem
    var beforeUpdate: () -> Void = {}
    /// Only a reader has the controls that the tutorial points at.
    var showTutorial: (() -> Void)? = nil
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
        let isOwn: Bool
        let hasText: Bool
        let hasAudio: Bool
    }

    var body: some View {
        if item.isOwnBook || showTutorial != nil { menu }
    }

    private var menu: some View {
        StableMenu(shown: Shown(isOwn: item.isOwnBook, hasText: item.hasText, hasAudio: item.hasAudio)) { shown in
            if shown.isOwn {
                Button(AppLanguage.text(shown.hasText ? "Replace text" : "Add text"), systemImage: "doc.text") { open(.text) }
                Button(AppLanguage.text(shown.hasAudio ? "Replace audio" : "Add audio"), systemImage: "headphones") { open(.audio) }
                Button("Book files", systemImage: "folder") { showingFiles = true }
            } else if let showTutorial {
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
