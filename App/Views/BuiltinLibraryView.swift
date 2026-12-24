import SwiftUI
import SwiftData

struct BuiltinLibraryView: View {
    @Environment(\.modelContext) private var context
    @Query private var items: [LearningItem]
    @State private var service = BuiltinLibraryService()
    @State private var books: [LibraryBook] = []
    /// Shared with the catalog, so a download goes on in another tab and both screens show it.
    @State private var model = CatalogModel.shared
    @State private var onScreen = false
    @State private var loading = false
    @State private var error: String?
    @State private var openingBook: LearningItem?
    @State private var openingReader: LearningItem?
    /// The first-run book: listed first and marked as the place to start the tutorial.
    var featuredBookID: String? = nil
    private var ordered: [LibraryBook] {
        books.filter { $0.id == featuredBookID } + books.filter { $0.id != featuredBookID }
    }
    /// One book at a time, as the finished one opens its reader.
    private var downloading: Bool { books.contains { model.downloads[$0.id] != nil } }
    var body: some View {
        List {
            if loading { ProgressView("Loading catalog…").frame(maxWidth: .infinity) }
            if let error { Text(error).foregroundStyle(.red) }
            if !loading && books.isEmpty { Text("No books available. Please try again later.") }
            ForEach(ordered) { book in
                HStack(alignment: .top, spacing: 14) {
                    BookCoverImage(bundledName: book.metadata.coverName ?? "cover-books")
                        .frame(width: 76, height: 96).clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 8) {
                        if book.id == featuredBookID {
                            Label("Start here: a guided tour of every button", systemImage: "sparkles")
                                .font(.caption.weight(.semibold)).foregroundStyle(Theme.accent)
                                .accessibilityIdentifier("builtin.featured")
                        }
                        Text(book.title).font(Theme.serif(.headline)).foregroundStyle(Theme.textPrimary)
                        if let author = book.metadata.author { Text(author).font(.subheadline).foregroundStyle(.secondary) }
                        Text(metadata(book)).font(.caption).foregroundStyle(.secondary)
                        if let biography = book.metadata.biography {
                            RowDisclosure(title: AppLanguage.text("About the author")) {
                                Text(biography).font(.caption).foregroundStyle(.secondary)
                                if let url = book.metadata.sourceURL { RowLink(title: AppLanguage.text("Source"), url: url).font(.caption) }
                            }.font(.caption)
                        }
                        if let credits = book.metadata.credits {
                            RowDisclosure(title: AppLanguage.text("Source and license")) { BookCreditsView(credits: credits) }.font(.caption)
                        }
                        if let existing = BuiltinLibraryIdentity.existing(bookID: book.id, items: items) {
                            Label("Already in library", systemImage: "checkmark.circle.fill").font(.caption).foregroundStyle(.green)
                            Button("Open book") { openingBook = existing }
                                .buttonStyle(.borderless)
                                .accessibilityIdentifier("builtin.open.\(book.id)")
                        } else if let stage = model.downloads[book.id] {
                            ProgressView(AppLanguage.text(stage == .downloading ? "Downloading and verifying…" : "Adding to library…"))
                            if stage == .downloading {
                                Button("Cancel", role: .cancel) { model.cancelDownload(book.id) }.buttonStyle(.borderless)
                            }
                        } else {
                            // Beside the button that was pressed: the top of the list may be out of sight.
                            if let error = model.downloadErrors[book.id] {
                                Text(error).font(.caption).foregroundStyle(.red).accessibilityIdentifier("builtin.error.\(book.id)")
                            }
                            Button("Download", systemImage: "arrow.down.circle") { download(book) }
                                .buttonStyle(.borderless)
                                .disabled(downloading)
                                .accessibilityIdentifier("builtin.download.\(book.id)")
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.padding(.vertical, 8).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationDestination(item: $openingBook) { BookDetailView(item: $0) }
        .navigationDestination(item: $openingReader) { BookReadingView(item: $0) }
        .interfaceTitle("Built-in library")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await reload() } }.disabled(loading || downloading) }
        .task { await reload() }
        .announcesError(books.lazy.compactMap { model.downloadErrors[$0.id] }.first)
        .onAppear { onScreen = true }
        .onDisappear { onScreen = false }
    }
    /// The free book goes straight into the library, as the catalog does: the wizard is for the learner's own files. The
    /// reader opens only over this screen; elsewhere the learner is busy with something else.
    private func download(_ book: LibraryBook) {
        Task {
            if let item = await model.download(.ready(book), context: context), onScreen { openingReader = item }
        }
    }
    private func reload() async {
        loading = true; error = nil
        defer { loading = false }
        do {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--uitesting"),
               ProcessInfo.processInfo.arguments.contains("--builtin-library-fixture") {
                if !items.contains(where: { $0.builtinLibraryID == "lalka" }) { items.first?.builtinLibraryID = "lalka" }
                books = [.init(id: "lalka", title: "Lalka", language: "pl", bytes: 600_000_000, sha256: "fixture"),
                         .init(id: "carroll-alicja-w-krainie-czarow", title: "Alicja w Krainie Czarów", language: "pl", bytes: 90_000_000, sha256: "fixture"),
                         .init(id: GuidedTour.bookID, title: "Mały Książę", language: "pl", bytes: 60_000_000, sha256: "fixture")]
                return
            }
            #endif
            books = try await service.books().books
            try await BuiltinLibraryIdentity.reconcile(books: books, items: items, context: context)
        }
        catch { self.error = error.interfaceText }
    }
    private func metadata(_ book: LibraryBook) -> String {
        var values = [SourceLanguage.name(for: book.language)]
        if let chapters = book.metadata.chapterCount { values.append(AppLanguage.format("%d chapters", chapters)) }
        values.append(ByteCountFormatter.string(fromByteCount: book.bytes, countStyle: .file))
        return values.joined(separator: " · ")
    }
}
