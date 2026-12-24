import SwiftUI
import SwiftData

struct BuiltinLibraryView: View {
    private enum Activity: Equatable { case downloading, importing }
    @Environment(\.modelContext) private var context
    @Query private var items: [LearningItem]
    @State private var service = BuiltinLibraryService()
    @State private var books: [LibraryBook] = []
    @State private var selected: LibraryBook?
    @State private var activity: Activity = .downloading
    @State private var loading = false
    @State private var error: String?
    @State private var openingBook: LearningItem?
    @State private var openingReader: LearningItem?
    /// The first-run book: listed first and marked as the place to start the tutorial.
    var featuredBookID: String? = nil
    private var ordered: [LibraryBook] {
        books.filter { $0.id == featuredBookID } + books.filter { $0.id != featuredBookID }
    }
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
                            DisclosureGroup("About the author") {
                                Text(biography).font(.caption).foregroundStyle(.secondary)
                                // Without a style of its own a link takes the taps of the whole list row.
                                if let url = book.metadata.sourceURL { Link("Source", destination: url).font(.caption).buttonStyle(.borderless) }
                            }.font(.caption)
                        }
                        if let credits = book.metadata.credits {
                            DisclosureGroup("Source and license") { BookCreditsView(credits: credits).padding(.top, 4) }.font(.caption)
                        }
                        if let existing = BuiltinLibraryIdentity.existing(bookID: book.id, items: items) {
                            Label("Already in library", systemImage: "checkmark.circle.fill").font(.caption).foregroundStyle(.green)
                            Button("Open book") { openingBook = existing }
                                .buttonStyle(.borderless)
                                .accessibilityIdentifier("builtin.open.\(book.id)")
                        } else if selected?.id == book.id {
                            ProgressView(AppLanguage.text(activity == .downloading ? "Downloading and verifying…" : "Adding to library…"))
                            if activity == .downloading {
                                Button("Cancel", role: .cancel) { selected = nil }.buttonStyle(.borderless)
                            }
                        } else {
                            Button("Download", systemImage: "arrow.down.circle") { selected = book }
                                .buttonStyle(.borderless)
                                .disabled(selected != nil)
                                .accessibilityIdentifier("builtin.download.\(book.id)")
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.padding(.vertical, 8).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationDestination(item: $openingBook) { BookDetailView(item: $0) }
        .navigationDestination(item: $openingReader) { item in
            if item.tracks.isEmpty { ReaderView(item: item).id(item.resourceRevision) }
            else { BookReaderView(item: item).id(item.resourceRevision) }
        }
        .navigationTitle("Built-in library")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await reload() } }.disabled(loading || selected != nil) }
        .task { await reload() }
        .task(id: selected?.id) {
            guard let book = selected else { return }
            error = nil; activity = .downloading
            do {
                let url = try await service.download(book)
                defer { try? FileManager.default.removeItem(at: url) }
                guard !Task.isCancelled else { return }
                // The free book goes straight into the library, as the catalog does: the wizard is for the learner's own files.
                activity = .importing
                let item = try await CatalogImporter.commit(url, book: .ready(book), context: context)
                selected = nil
                openingReader = item
            } catch is CancellationError { }
            catch {
                if !Task.isCancelled { self.error = error.localizedDescription; selected = nil }
            }
        }
        .onDisappear { if activity == .downloading { selected = nil } }
    }
    private func reload() async {
        loading = true; error = nil
        defer { loading = false }
        do {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--uitesting"),
               ProcessInfo.processInfo.arguments.contains("--builtin-library-fixture") {
                items.first?.builtinLibraryID = "lalka"
                books = [.init(id: "lalka", title: "Lalka", language: "pl", bytes: 600_000_000, sha256: "fixture"),
                         .init(id: "carroll-alicja-w-krainie-czarow", title: "Alicja w Krainie Czarów", language: "pl", bytes: 90_000_000, sha256: "fixture"),
                         .init(id: GuidedTour.bookID, title: "Mały Książę", language: "pl", bytes: 60_000_000, sha256: "fixture")]
                return
            }
            #endif
            books = try await service.books().books
            try await BuiltinLibraryIdentity.reconcile(books: books, items: items, context: context)
        }
        catch { self.error = error.localizedDescription }
    }
    private func metadata(_ book: LibraryBook) -> String {
        var values = [SourceLanguage.name(for: book.language)]
        if let chapters = book.metadata.chapterCount { values.append(AppLanguage.format("%d chapters", chapters)) }
        values.append(ByteCountFormatter.string(fromByteCount: book.bytes, countStyle: .file))
        return values.joined(separator: " · ")
    }
}
