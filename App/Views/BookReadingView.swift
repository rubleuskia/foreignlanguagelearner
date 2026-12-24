import SwiftData
import SwiftUI

/// The reader of a book, whatever the book is made of. Every screen opens a book through this view, so each of them moves
/// the book to "Continue reading".
struct BookReadingView: View {
    let item: LearningItem
    @Environment(\.modelContext) private var context

    var body: some View {
        Group {
            if item.tracks.isEmpty { ReaderView(item: item).id(item.resourceRevision) }
            else { BookReaderView(item: item).id(item.resourceRevision) }
        }
        .onAppear {
            // Play alone is not enough: a book without audio, or one read in silence, never reaches it.
            item.lastPlayedAt = .now
            try? context.save()
        }
    }
}
