import SwiftData
import SwiftUI

/// The reader of a book, whatever the book is made of. Every screen opens a book through this view, so each of them moves
/// the book to "Continue reading", and none of them opens a catalog book that came with Premium after Premium has ended
/// (`CatalogBookLock`): that book shows the Premium page instead of its text and player.
struct BookReadingView: View {
    let item: LearningItem
    private let lock: CatalogBookLock
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    /// The book that was let in, decided when it is opened. A book that is open stays open until it is closed, whatever is
    /// learnt meanwhile; the decision is never carried over to another book shown in the same place.
    @State private var opened: UUID?
    @State private var limit: LibraryLimit?
    private var admitted: Bool { opened == item.id }

    init(item: LearningItem, lock: CatalogBookLock = .shared) {
        self.item = item; self.lock = lock
        _opened = State(initialValue: lock.state(of: item.builtinLibraryID) == .open ? item.id : nil)
    }

    var body: some View {
        Group {
            if admitted {
                Group {
                    if item.tracks.isEmpty { ReaderView(item: item).id(item.resourceRevision) }
                    else { BookReaderView(item: item).id(item.resourceRevision) }
                }
                .onAppear {
                    // Play alone is not enough: a book without audio, or one read in silence, never reaches it.
                    item.lastPlayedAt = .now
                    try? context.save()
                }
            } else { closed }
        }
        .task(id: item.id) {
            let id = item.id, state = await lock.admit(item.builtinLibraryID)
            guard !admitted, id == item.id else { return }
            if let limit = state.limit { self.limit = limit } else { opened = id }
        }
        .libraryLimitSheet($limit, book: item.builtinLibraryID)
        .onChange(of: limit) { shown, value in
            // The page has closed: after a purchase, or with a free place taken, the book opens; otherwise it stays closed.
            guard shown != nil, value == nil else { return }
            if lock.state(of: item.builtinLibraryID) == .open { opened = item.id } else { dismiss() }
        }
    }

    /// Under the Premium page, and while the backend is asked whether Premium was renewed.
    private var closed: some View {
        VStack(spacing: 16) {
            Image(systemName: "lock.fill").font(.largeTitle).foregroundStyle(Theme.textSecondary).accessibilityHidden(true)
            Text(AppLanguage.text("Needs Premium")).font(.headline).foregroundStyle(Theme.textPrimary)
            if limit == nil { ProgressView() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .navigationTitle(item.title).navigationBarTitleDisplayMode(.inline)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("book.closed")
    }
}
