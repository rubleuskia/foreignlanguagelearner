import SwiftUI

/// "Books in the cloud": the person's own books the service keeps, largest first, each with "Delete from cloud". Deleting frees
/// cloud storage and never touches the book on this device. The sheet is the same with and without Premium.
struct CloudStorageView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var model = CloudStorageModel()
    @State private var confirming: CloudAlignmentJob?

    var body: some View {
        NavigationStack {
            Form { Group {
                if let usage = model.usage {
                    Section {
                        Text(AppLanguage.format("Your books in the cloud: %@ of %@", AlignmentUsage.size(usage.storageBytes.used), AlignmentUsage.size(usage.storageBytes.limit)))
                            .accessibilityIdentifier("storage.used")
                    }
                }
                if let message = model.message {
                    Section { Text(message).foregroundStyle(.red).accessibilityIdentifier("storage.error") }
                }
                if !model.loaded, model.message == nil {
                    Section { HStack { ProgressView(); Text(AppLanguage.text("Loading…")) }.foregroundStyle(Theme.textSecondary) }
                } else if model.loaded, model.books.isEmpty {
                    Section { Text(AppLanguage.text("You have no books in the cloud.")).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("storage.empty") }
                }
                ForEach(model.books) { book in
                    Section {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(book.title)
                            if let bytes = book.stored_bytes { Text(AlignmentUsage.size(bytes)).font(.caption).foregroundStyle(Theme.textSecondary) }
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("storage.book.\(book.id)")
                        Button(AppLanguage.text("Delete from cloud"), role: .destructive) { confirming = book }
                            .disabled(model.deleting != nil)
                            .accessibilityIdentifier("storage.delete.\(book.id)")
                    }
                }
            }.themeRows() }
            .nativeForm()
            .announcesError(model.message)
            .navigationTitle(AppLanguage.text("Books in the cloud"))
            .navigationBarTitleDisplayMode(.inline)
            .overlay { if model.deleting != nil { ProgressView() } }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(AppLanguage.text("Done")) { dismiss() }.accessibilityIdentifier("storage.done")
                }
            }
            .confirmationDialog(AppLanguage.text("Delete this book from the cloud?"), isPresented: Binding(get: { confirming != nil }, set: { if !$0 { confirming = nil } }),
                                titleVisibility: .visible, presenting: confirming) { book in
                Button(AppLanguage.text("Delete from cloud"), role: .destructive) { Task { await model.delete(book) } }
                    .accessibilityIdentifier("storage.confirm-delete")
            } message: { _ in
                Text(AppLanguage.text("The book stays on this device. It can no longer be downloaded to another device, and the hours used for it are not returned."))
            }
            .task { await model.load() }
        }
        .answerSheet(page: true, wholeAtOnce: true)
    }
}
